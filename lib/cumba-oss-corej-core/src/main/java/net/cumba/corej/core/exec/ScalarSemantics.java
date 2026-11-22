package net.cumba.corej.core.exec;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import net.cumba.corej.core.expr.eval.CalendarDates;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.values.DataValueSupport;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.NumberText;
import org.jspecify.annotations.Nullable;

/**
 * Shared, single-sourced scalar semantics for per-row operators.
 *
 * <p>
 * These are the pure, side-effect-free helpers that encode the subtle null/missing handling, the
 * ISO-vs-SAS date comparison rules (timezone normalization, precision truncation, {@code 1e-9}
 * epsilon), the structural ISO-8601 date-prefix validators, the integer check and the ISO-8601
 * duration grammar. They exist so that every caller answers the same scalar question the same way:
 * the native expression evaluator (package {@code net.cumba.corej.core.expr.eval}, chiefly
 * {@code Primitives}), the {@code Operations}/{@code Bindings} pre-pass in the registry functions,
 * the lookup and merge machinery ({@code MergedViewLookup}, {@code ValueResolver},
 * {@code GroupSemantics}) and {@link OperatorRegistry}'s name-existence probes. The
 * {@code ScalarSemantics*Test} suites — plus {@code NumericToleranceTest} and
 * {@code IsoDateLayoutDifferentialTest} — pin these primitives directly.
 * </p>
 *
 * <p>
 * ⚠ Corrected 2026-09-18: this paragraph used to say the helpers were extracted from
 * {@link OperatorRegistry} so that "both the legacy operator engine and the native expression
 * evaluator" compute over the same code, and that the {@code OperatorRegistry*Test} suites "double
 * as the parity proof" for them. Both halves are stale. The legacy per-row operator engine is gone
 * — removed once every shipped rule compiled to a native {@code Expr}, see {@link OperatorRegistry}
 * (whose own name is likewise historical) — so there is one engine and no two-backend parity to
 * prove; and no {@code OperatorRegistry*Test} class exists any more.
 * </p>
 *
 * <p>
 * <b>Timezone contract (an intentional divergence from the Python CORE engine, like
 * {@code expr.eval.CalendarDates}).</b> Where Python plainly strips a trailing offset before
 * comparing, {@link #normalizeToUtc(String)} applies the offset instant-preserving and renders the
 * value in UTC at the input's precision: {@code 2024-03-15T13:30+02:00} equals
 * {@code 2024-03-15T11:30Z} — and does <i>not</i> equal {@code 2024-03-15T13:30Z}. Values without
 * an offset are assumed to already be UTC and compare byte-identically to the legacy behaviour;
 * unparseable offset-bearing values fall back to the legacy strip.
 * </p>
 *
 * <p>
 * This class is stateless and thread-safe; every method is a pure function of its arguments.
 * </p>
 */
public final class ScalarSemantics
{

    private static final System.Logger LOGGER = System.getLogger(ScalarSemantics.class.getName());

    /**
     * System property overriding {@link #DEFAULT_TOLERANCE_DIGITS} (decision <b>D12</b>).
     *
     * <p>
     * ⛔ There is deliberately <b>no per-rule tolerance</b>. If one is ever wanted it arrives as an
     * explicit function family taking ε as an argument, never as configuration, so the tolerance
     * stays a property of the <em>run</em> — reproducible, and reported under <b>D13</b> — rather
     * than something a corpus can silently encode.
     * </p>
     */
    public static final String TOLERANCE_DIGITS_PROPERTY = "corej.numeric.tolerance.digits";

    /**
     * Significant digits at which two numbers are considered equal (decision <b>D12</b>).
     *
     * <p>
     * ⭐ 12 matches {@code DataValueSupport.getAsDoubleCleaned}'s own precision, so the default is
     * not a change from what the engine already treated as the significant part of a value — only
     * from its previously <em>asymmetric</em> application, which rounded one operand and not the
     * other.
     * </p>
     */
    public static final int DEFAULT_TOLERANCE_DIGITS = 12;

    /** The effective significant-digit setting for this JVM; reported under D13. */
    private static final int TOLERANCE_DIGITS = resolveToleranceDigits();

    /**
     * {@code 10^(TOLERANCE_DIGITS - 1)}, the divisor of {@link #tolerance}. Exact: digits are
     * 1..17, and every power of ten up to {@code 10^22} is a double.
     */
    private static final double TOLERANCE_DIVISOR = exactPowerOfTen(TOLERANCE_DIGITS - 1);

    private static int resolveToleranceDigits()
    {
        return parseToleranceDigits(System.getProperty(TOLERANCE_DIGITS_PROPERTY));
    }


    /**
     * Parses the {@link #TOLERANCE_DIGITS_PROPERTY} value, falling back to
     * {@link #DEFAULT_TOLERANCE_DIGITS}.
     *
     * <p>
     * ⚑ Package-private and taking the raw text rather than reading the property itself, so the
     * parsing is <b>testable</b>. {@link #TOLERANCE_DIGITS} is a {@code static final} resolved at
     * class initialisation, which makes the effective setting impossible to exercise from a test
     * without JVM games — review finding F6 noted that D12's override therefore shipped with
     * nothing able to cover {@code N != 12}.
     * </p>
     *
     * <p>
     * ⚠⚠ An unusable value <b>warns</b> rather than falling back in silence. A silent fallback is
     * the reason {@code -Dcorej.numeric.tolerance.digits=l2} (letter ell) ran at 12 and reported
     * 12, which is indistinguishable from not having set it at all.
     * </p>
     *
     * @param raw
     *            the property's raw value, or {@code null} when unset.
     * @return the configured digits, or {@link #DEFAULT_TOLERANCE_DIGITS}.
     */
    static int parseToleranceDigits(@Nullable String raw)
    {
        if (raw == null || raw.isBlank())
        {
            return DEFAULT_TOLERANCE_DIGITS;
        }
        int n;
        try
        {
            n = Integer.parseInt(raw.trim());
        }
        catch (NumberFormatException _)
        {
            LOGGER.log(System.Logger.Level.WARNING,
                    "{0}=\"{1}\" is not an integer — using the default of {2} significant digits",
                    TOLERANCE_DIGITS_PROPERTY, raw, DEFAULT_TOLERANCE_DIGITS);
            return DEFAULT_TOLERANCE_DIGITS;
        }
        // 1..17: below 1 there are no significant digits to compare, and a double carries at most
        // 17, beyond which the tolerance is narrower than the representation.
        if (n < 1 || n > 17)
        {
            LOGGER.log(System.Logger.Level.WARNING,
                    "{0}={1} is outside 1..17 — using the default of {2} significant digits",
                    TOLERANCE_DIGITS_PROPERTY, n, DEFAULT_TOLERANCE_DIGITS);
            return DEFAULT_TOLERANCE_DIGITS;
        }
        return n;
    }


    /**
     * The effective numeric-comparison tolerance in significant digits (D12/D13).
     *
     * @return the configured or default digit count.
     */
    public static int toleranceDigits()
    {
        return TOLERANCE_DIGITS;
    }


    /**
     * {@code 10^n} as the exact double, by repeated multiplication — each step is exact while the
     * result stays a double ({@code n <= 22}). Never {@code Math.pow}: it may be 1 ulp off, and by
     * how much depends on the platform's intrinsic.
     *
     * @param n
     *            the exponent, {@code 0..22}.
     * @return {@code 10^n}.
     */
    static double exactPowerOfTen(int n)
    {
        double p = 1.0d;
        for (int i = 0; i < n; i++)
        {
            p *= 10.0d;
        }
        return p;
    }


    /**
     * The tolerance ε for comparing {@code a} and {@code b} — <b>purely relative</b>, with no
     * absolute floor (decision <b>D8</b>).
     *
     * <p>
     * ⭐ A consequence worth stating plainly: <b>nothing is approximately zero except zero.</b>
     * {@code |x - 0| = |x|} can never be {@code <= |x| * 10^-(N-1)} unless {@code x} is {@code 0},
     * so {@code x == 0} holds only for an exact zero. That is the desirable reading for shipped
     * data — a genuine lab value of {@code 1e-15} correctly satisfies {@code > 0}, which an
     * absolute floor would have broken by calling it equal to zero.
     * </p>
     *
     * <p>
     * ⚠ The residual, accepted: after <em>arithmetic</em>, catastrophic cancellation can leave a
     * value that should be {@code 0} sitting at {@code 1e-18}, and a relative ε calls that
     * non-zero. The engine mostly compares <em>stored</em> data; the residual is bounded to
     * computed operands.
     * </p>
     *
     * <p>
     * ⚑ The scale is {@code max(|a|,|b|)}, never {@code |a|}: an asymmetric scale would let
     * {@code a > b} and {@code b < a} disagree. ε underflows to {@code 0} at denormal scale, which
     * degrades gracefully to exact comparison.
     * </p>
     *
     * <p>
     * ⚑ ε is the correctly rounded quotient {@code max(|a|,|b|) / 10^(N-1)} by an exact divisor, so
     * it is the same double on every platform. Never {@code max * Math.pow(10, -(N-1))}:
     * {@code Math.pow} is platform dependent within 1 ulp (macOS/aarch64 and Linux/x86_64 disagreed
     * on {@code 10^-11}), which moved the {@code |a-b| <= ε} boundary between platforms.
     * </p>
     *
     * @param a
     *            the left value.
     * @param b
     *            the right value.
     * @return the tolerance, or {@code 0} when either value is not finite.
     */
    public static double tolerance(double a, double b)
    {
        if (!Double.isFinite(a) || !Double.isFinite(b))
        {
            return 0.0d;
        }
        return Math.max(Math.abs(a), Math.abs(b)) / TOLERANCE_DIVISOR;
    }


    /**
     * Tolerant numeric equality (Step C): {@code |a-b| <= ε}.
     *
     * @param a
     *            the left value.
     * @param b
     *            the right value.
     * @return whether the two are equal within the configured tolerance.
     */
    public static boolean numericEquals(double a, double b)
    {
        return a == b || Math.abs(a - b) <= tolerance(a, b);
    }


    /**
     * Tolerant numeric ordering (Step C), mirroring {@link #matchNumeric}'s shape so all five
     * relations move together.
     *
     * <p>
     * ⛔ They must: with ε applied to equality alone, {@code a == b} and {@code a < b} could both be
     * true. Here exactly one of {@code <}, {@code ==}, {@code >} holds for any pair, and {@code <=}
     * is {@code (< or ==)} by construction.
     * </p>
     *
     * @param a
     *            the left value.
     * @param b
     *            the right value.
     * @param direction
     *            positive for greater-than, negative for less-than.
     * @param orEqual
     *            whether the relation includes equality.
     * @return the tolerant verdict.
     */
    public static boolean compareNumericTolerant(double a, double b, int direction, boolean orEqual)
    {
        // ⚠⚠ Every relation is derived from ONE difference, never from a shifted operand.
        // `fl(a + eps) < b` is NOT the complement of `|a-b| <= eps`: the shift rounds while the
        // difference does not, so when b-a exceeds eps by less than half an ulp of a+eps, the sum
        // rounds up to exactly b and BOTH answer false. Measured: a = 5.002294452894392,
        // b = 5.002294452944415 was neither <, nor ==, nor > — while <= and >= were both true, so
        // <= was not (< or ==). A randomised sweep of 400 000 near-boundary pairs found ~22 000
        // such pairs. Deriving from d makes trichotomy exact by construction, because the same d
        // and eps decide all three.
        if (Double.isNaN(a) || Double.isNaN(b))
        {
            // Pre-existing convention, preserved: a NaN operand answers false on all five, so only
            // `!=` fires. Deriving `<=` as `!gt` without this guard would flip it to true.
            return false;
        }
        double d = a - b;
        double eps = tolerance(a, b);
        boolean greater = d > eps;
        boolean less = d < -eps;
        if (direction > 0)
        {
            return orEqual ? !less : greater;
        }
        return orEqual ? !greater : less;
    }

    /**
     * Floating-point tolerance for numeric date/datetime comparisons. {@code 1e-9} is well below
     * millisecond precision (1ms = 1e-3 in *DTM seconds), and well above the resolution of
     * {@code double} for typical SAS reference dates.
     */
    public static final double DATE_EPSILON = 1e-9;

    /**
     * The largest UTC offset ISO 8601 (and {@link ZoneOffset}) admits, {@code ±18:00}, in minutes.
     * {@code IsoParts.offsetMinutes} draws the same line for {@code CellOrder}.
     */
    private static final int MAX_OFFSET_MINUTES = 18 * 60;

    /**
     * UTC renderer at millisecond precision (the finest tier of {@link #detectIsoPrecision});
     * {@link #normalizeToUtc} substring-truncates its output back to the input's tier, counted from
     * the year's end: {@code uuuu} writes a year outside 0000-9999 in ISO 8601's expanded form
     * ({@code +10000}, {@code -0001}), and {@link #expandedYearExtra} measures the extra width.
     */
    private static final DateTimeFormatter UTC_RENDER = DateTimeFormatter
            .ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS", Locale.ROOT);

    /**
     * Bare time-of-day shape after offset stripping (review F7): optional leading {@code 'T'}, then
     * {@code HH:MM}, {@code HH:MM:SS} or {@code HH:MM:SS.fff} — no date part. Matched anchored
     * ({@code matches()}).
     */
    private static final Pattern BARE_TIME_SHAPE = Pattern
            .compile("T?\\d{2}:\\d{2}(?::\\d{2}(?:\\.\\d{1,3})?)?");

    /**
     * UTC renderer for bare times at millisecond precision; {@link #normalizeBareTimeToUtc}
     * substring-truncates its output back to the input's precision.
     */
    private static final DateTimeFormatter UTC_TIME_RENDER = DateTimeFormatter
            .ofPattern("HH:mm:ss.SSS", Locale.ROOT);

    // Ported verbatim from Python's is_valid_duration (helpers.py:78-113) — two branches that
    // differ only in the leading `[-]?`. Keep byte-for-byte parity with the Python oracle.
    private static final Pattern ISO_8601_DURATION_POSITIVE = Pattern
            .compile("^P(?!$)(?:(?:(\\d+(?:[.,]\\d*)?Y)?[,]?(\\d+(?:[.,]\\d*)?M)?[,]?"
                    + "(\\d+(?:[.,]\\d*)?D)?[,]?(T(?=\\d)(?:(\\d+(?:[.,]\\d*)?H)?[,]?"
                    + "(\\d+(?:[.,]\\d*)?M)?[,]?(\\d+(?:[.,]\\d*)?S)?)?)?)|(\\d+(?:[.,]\\d*)?W))$");

    private static final Pattern ISO_8601_DURATION_WITH_NEGATIVE = Pattern
            .compile("^[-]?P(?!$)(?:(?:(\\d+(?:[.,]\\d*)?Y)?[,]?(\\d+(?:[.,]\\d*)?M)?[,]?"
                    + "(\\d+(?:[.,]\\d*)?D)?[,]?(T(?=\\d)(?:(\\d+(?:[.,]\\d*)?H)?[,]?"
                    + "(\\d+(?:[.,]\\d*)?M)?[,]?(\\d+(?:[.,]\\d*)?S)?)?)?)|(\\d+(?:[.,]\\d*)?W))$");

    private ScalarSemantics()
    {
    }

    // -------------------------------------------------------------------------
    // Missing / empty
    // -------------------------------------------------------------------------


    /**
     * Returns {@code true} if the data value is missing, invalid, null, or an empty string. In
     * clinical data (especially SAS), character variables cannot be null — they are represented as
     * empty strings instead; a Dataset-JSON or Parquet character column, by contrast, <em>can</em>
     * carry a source {@code null}, which the loaders represent as a {@code MissingValue}. Both are
     * blank here, so a rule cannot tell them apart.
     * <p>
     * The predicate itself now lives on the datatable layer as
     * {@link IDataValue#isEmptyOrMissing()} (so {@code DataValueSupport} and the column
     * implementations can reach it, which they cannot do for a {@code corej-core} class); this
     * method is the engine's wrapper of it — its argument is a cell, never {@code null} (NF §1).
     * </p>
     * <p>
     * ⚠ When you have the column and the row rather than an {@link IDataValue}, call
     * {@link net.cumba.datatable.IDataTableColumn#isEmptyOrMissing(long)} instead — it answers from
     * the raw stored value and allocates nothing.
     * </p>
     */
    public static boolean isMissing(IDataValue dv)
    {
        // ⚠ Deliberately DataValueSupport.isEmptyOrMissing(dv) and not dv.isEmptyOrMissing():
        // the latter is a default method on an interface the test suite mocks widely, and a
        // Mockito mock answers false to an unstubbed default instead of running it. See that
        // method's javadoc — routing at the default reddened several suites that have nothing to
        // do with blank cells.
        return DataValueSupport.isEmptyOrMissing(dv);
    }


    /**
     * ⭐⭐ <b>THE VALUE CONTRACT OF THE EXPRESSION ENGINE — the cell a producer hands back when it
     * has no value.</b>
     *
     * <h4>⭐ The value rule — an ENGINE FACT since 2026-11-01 ({@code NF §1}, {@code NF §6})</h4>
     *
     * <p>
     * <b>The rule (owner, 2026-09-18):</b> a variable value is either a real value (a string or a
     * number) or a {@link net.cumba.datatable.values.MissingValue}; a <b>function result</b>, an
     * <b>expression result</b> and a <b>parameter passed into</b> a function or operator are
     * likewise each either a real value or a {@code MissingValue} — and so are a join lookup, a
     * foreign read and a broadcast ({@code NV1} (a)). <b>Never {@code null}</b>, in any of those
     * channels. There is no third state: {@code null} is not a value the engine may hold, produce,
     * pass or propagate, and it was never defined nor allowed as one.
     * </p>
     *
     * <p>
     * ⭐ <b>A value is a real value or a {@code MissingValue}, never {@code null} — enforced by
     * NullAway at {@code ERROR} under {@code -Werror} and the producer backstop</b>
     * ({@code PLAN-feature-null-free-value-channel-target}): every signature in the value channels
     * carries a non-null type — the typed cell
     * ({@link net.cumba.corej.core.expr.eval.TypedValue#typedCell}, {@code ComputedVector.typed},
     * {@link JoinLookup#lookupValue}), the untyped producer ({@code ComputedVector.Producer}, a
     * dedicated functional interface so NullAway checks every producer lambda), the payload entry
     * points ({@code TypedValue.resolved}, {@code ConstVector.of}, {@code DataValues.of}, which
     * refuse {@code null} and a cell at run time too) — and a missing broadcast is a cell
     * ({@code ConstVector.computedMissing()} / {@code ConstVector.ofCell}). The backstop is a
     * row-read refusal, naming the producer, for a producer outside NullAway's reach; it is never
     * the answer — the answer is this method, a cell's own identity, or the type default.
     * {@code ScalarSemanticsComputedMissingTest} pins the signatures (a {@code @Nullable} coming
     * back reds), {@code NullFreeChannelBoundaryTest} every former {@code null} site on its
     * carrier, and {@code TargetInvariantMarkerCensusTest} keeps the retired target marker from
     * coming back.
     * </p>
     *
     * <p>
     * ⚑ <b>No {@code null} remains in the value channel.</b> The untyped transport projection that
     * answered {@code null} for a missing carrier ({@code TypedValue.resolved()},
     * {@code ConstVector.value}, {@code memberValue()}) is retired ({@code
     * PLAN-retire-untyped-resolved-view}, owner {@code NV10} (a)): a consumer reads the carrier's
     * {@code cell()} or {@code present()}, which refuses a missing one, and
     * {@code UntypedProjectionConsumerCensusTest} keeps the projection banned and the
     * {@code present()} readers on an exact roster. An operand that does not exist at all is a load
     * error, never a position-dependent answer ({@code NV11}, PACK K):
     * {@code ExprCompiler.ValuePlan} never answers "no vector". Only plumbing keeps one: a registry
     * function's argument list holds a {@code null} entry for an absent optional parameter. ⛔ Never
     * buy a green by re-adding {@code @Nullable}, by {@code @SuppressWarnings}, or by a
     * {@code requireNonNull} that throws where a {@code MissingValue} is the right answer — a throw
     * is not an improvement on a null.
     * </p>
     *
     * <h4>How the types enforce it</h4>
     * <ul>
     * <li>✅ <b>The typed-cell channel</b> (2026-09-18).
     * {@link net.cumba.corej.core.expr.eval.ComputedVector#typed}'s producer,
     * {@link net.cumba.corej.core.expr.eval.TypedValue#typedCell}, {@link JoinLookup#lookupValue}
     * and the three private row functions of {@code ExprCompiler} ({@code arithmeticCell},
     * {@code substitutedScalarCell}, {@code firstJoinedCell (removed 2026-09-21)}) had their
     * {@code @Nullable} removed; NullAway then reported exactly <b>11</b> producers returning
     * {@code null}, all in this module, and all now return a value. A new violation there fails the
     * compile.
     * <p>
     * ⚠ <b>Returning a value is not the same as returning the RIGHT value.</b> Eight of the eleven
     * were genuinely computed non-results and this method is their correct answer. The other
     * <b>three</b> — all in {@code substitutedScalarCell} — owed a present cell's own missing
     * identity or an absent column's default value, and returned the behaviour-preserving computed
     * {@code MIS} instead.
     * </p>
     * <p>
     * ⭐ <b>All three have since been corrected</b> ({@code PLAN-null-free-value-channel} phases 2,
     * 3 and 5): the present-column arm hands its own cell through, the absent-from-primary arm
     * takes the D76 default, and the dotted not-supplied arm reads the rule's expectation — as does
     * the AUTHORED dotted form {@code dottedVector}, fixed in the same pass because the substituted
     * and authored spellings of one operand must not diverge. What pins those arms is
     * {@code SubstitutedScalarValueChannelTest} and {@code DottedNotSuppliedDefaultTest}. ⚠ The
     * verdict movement this javadoc recorded as unmeasurable from this repo was then
     * <b>measured</b> — an ordered install plus the rule corpus with
     * {@code -Dcorej.findingsSnapshot=true} moved <b>zero</b> findings. That says no rule exercises
     * those paths with the affected shapes; it is <b>not</b> evidence the code is inert.
     * </p>
     * </li>
     * <li>✅ <b>The untyped result channel and the payloads</b> (2026-11-01,
     * {@code PLAN-feature-null-free-value-channel-target} P1): the plain
     * {@code ComputedVector(int, DataValueType, Producer)} producer — which every VALUE builtin in
     * {@code BuiltinFunctions} uses — was the JDK's {@code IntFunction<Object>}, whose lambda
     * returns NullAway does not check; as the dedicated {@code ComputedVector.Producer} it is
     * checked, and NullAway then listed the per-row {@code null} producers (the {@code vlm_*}
     * fields, the decode / code-pair rows, {@code codelist_decode}, a non-foldable value-position
     * bareword), which now answer this method. The 22 {@code ConstVector.of(null)} broadcasts and
     * every nullable payload went the same way ({@code NullFreeChannelBoundaryTest}).</li>
     * </ul>
     *
     * <h4>⚑ Which non-value to produce is a THREE-way choice, not one</h4>
     * <p>
     * Getting it wrong swaps one defect for another, so classify the site before picking:
     * </p>
     * <ul>
     * <li><b>A present column whose cell is missing</b> ⇒ hand <em>that cell</em> through, identity
     * and all ({@code .A} stays {@code .A} — D11/D12/D85c). ⛔ Never this method: minting a fresh
     * {@link net.cumba.datatable.values.MissingValue#MIS} here <em>destroys</em> a supplied
     * identity.</li>
     * <li><b>An absent column</b> ⇒ its type-derived constant, because an absent column is a
     * CONSTANT-VALUE column whose value is known up front for every row: character ⇒ {@code ""} (a
     * present empty string), numeric ⇒ {@code MissingValue.MIS}. That is
     * {@link net.cumba.datatable.values.DataValueSupport#defaultForType}, and D76 supplies the
     * expectation when the column is absent and so has no declared type of its own.</li>
     * <li><b>A genuinely COMPUTED non-result</b> — {@code num("abc")}, division by zero, an
     * unresolvable {@code ${…}} substitution ⇒ <b>this method</b>: {@code MissingValue.MIS}, the
     * computed-missing identity (D36 #8).</li>
     * </ul>
     *
     * <h4>⛔⛔ Three claims sit side by side above. They MUST NOT be collapsed into one</h4>
     * <p>
     * ⚠⚠ <b>This is how the rule failed while being on file.</b> It was recorded on
     * <b>2026-08-04</b> and restated in a plan's own <em>title</em>, quoted twice in the session it
     * was then broken in. What defeated all of that was a single table row carrying <i>"missing =
     * empty (synonyms)"</i> in the SAME cell as <i>"{@code null} is mapped to missing"</i> — two
     * true-sounding halves a reader can read as one claim, arriving at <i>"a missing character cell
     * is an empty string"</i>. So they are set out here as three separate facts, and the separation
     * is the point:
     * </p>
     * <ol>
     * <li>an <b>ABSENT character column</b> is {@code ""} — it has no cells at all, so its value is
     * a per-type constant, the same one for every row;</li>
     * <li>a <b>PRESENT column's MISSING cell</b> is <b>that cell's own</b>
     * {@link net.cumba.datatable.values.MissingValue} — ⛔ <b>NOT</b> {@code ""}, and ⛔ not a
     * freshly minted {@code MIS} either. Owner, 2026-09-18: <i>"an absent column gets empty string.
     * A present column can be missing, and <b>missing is not empty string</b>"</i>, retiring
     * <i>"the engine treats a missing character cell exactly like an empty string"</i>;</li>
     * <li>a genuinely <b>STORED</b> empty string is {@code ""} and is a <b>present value</b>, not a
     * blank (D34 #1 — a tautology, and still true).</li>
     * </ol>
     * <p>
     * ⇒ {@code ""} and a {@code MissingValue} are <b>different values</b>, and which one a
     * character cell holds is decided by <b>whether the COLUMN exists</b> — never by the type, and
     * never by the two being interchangeable. ⛔ A citation of D34 #1 does not license (2): the ~11
     * javadocs in this module that cite it cite a true claim, several of them as a deliberate
     * control on this very boundary, so re-labelling them would pin the retired reading while
     * looking corrected.
     * </p>
     * <p>
     * ⛔⛔ <b>These three are the RULE, not a description of today's engine.</b> Sites that still
     * answer otherwise — {@link #isMissing} and, behind it, {@code Primitives.empty} /
     * {@code not empty}, which fold {@code null}, a {@code MissingValue} <em>and</em> {@code ""}
     * into one "blank"; {@link #resolvedString}'s {@code null} for a blank cell; every per-operator
     * note that a missing cell folds to {@code ""} — are instances of the violation under repair,
     * and are pinned as deliberately unchanged so that changing them is an act rather than drift. ⛔
     * Do not flip such a note to the answer above: that writes the target as fact, which is the
     * shape this whole section exists to prevent. Whether the {@link #isMissing} fold must also
     * stop being blind to the difference is a <b>separate owner question, open as of 2026-09-18</b>
     * — see {@link #resolvedString}.
     * </p>
     *
     * <p>
     * ⚠⚠ <b>Why prose alone is not enough here, measured.</b> Two tests pinned this class's
     * {@link #resolvedString} <b>{@code String}</b> contract and <b>nothing pinned the
     * {@code IDataValue} one</b>, so every gate stayed green over a channel that produced
     * {@code null} values. Any statement of this rule must therefore travel with something that
     * FAILS when it is violated — the removed {@code @Nullable}s above for the typed channel, and
     * {@code ScalarSemanticsComputedMissingTest} for this method's own contract.
     * </p>
     *
     * @return a cell carrying {@link net.cumba.datatable.values.MissingValue#MIS} — the
     *         computed-missing identity
     */
    public static IDataValue computedMissing()
    {
        // Byte-identical to the sentinel TypedValue.typedCell used to mint for a null cell
        // (DataValueSupport.getAsDataValue(null, MISSING)): both answer new
        // DataValueMissing(MissingValue.MIS). Routed through defaultForType so the engine has ONE
        // spelling of "no value" rather than two that must be kept in step.
        return DataValueSupport.defaultForType(DataValueType.MISSING);
    }


    /**
     * <b>The engine-facing string form of a cell — the one place that decides how a blank cell
     * resolves.</b>
     *
     * <p>
     * A populated cell yields its string form; a blank cell yields {@code null}. This is exactly
     * the semantics every call site had inline before ({@code isMissingOrInvalid() ? null :
     * getValueAsString()}), gathered into one named, greppable place and given an allocation-free
     * fast path for the overwhelmingly common case of a populated character cell.
     * </p>
     *
     * <h4>⛔ RETIRED (owner, 2026-09-18): a missing character cell does NOT resolve to
     * {@code ""}</h4>
     * <p>
     * ⭐⭐ <b>Owner ruling, 2026-09-18:</b> <i>"'the engine treats a missing character cell exactly
     * like an empty string' is not required anymore and now even dangerous. An <b>absent column</b>
     * gets empty string. A <b>present column can be missing</b>, and <b>missing is not empty
     * string</b>."</i>
     * </p>
     * <p>
     * ⇒ The step this javadoc used to carry as PARKED behind an owner decision (Q5 — resolve a
     * blank character cell to {@code ""} so the engine could not tell a source {@code null} from an
     * empty string) is <b>retired, not pending</b>. The {@code null} answer below is the contract,
     * and the <em>distinction</em> it preserves is now the valuable property: on a column that
     * exists, a cell that is <em>missing</em> answers {@code null}, and only a genuinely stored
     * empty string answers {@code ""}. The two must stay tellable apart in this text channel —
     * pinned by {@code ScalarSemanticsResolvedStringTest.missingAndEmptyStringStayDistinguishable},
     * which asserts both directions.
     * </p>
     * <p>
     * ⚠ The <em>absent-column</em> half of the ruling is served elsewhere and is unaffected by
     * anything below — but ⭐ it is <b>type-DEPENDENT</b>, and this paragraph used to describe it as
     * if it were not. An absent column folds to its {@code D76} type default <em>for the type the
     * expression expects</em>: <b>numeric-expected → {@code MissingValue.MIS}</b>, otherwise
     * {@code ""}. The {@code ""} is the <em>char</em> case alone, never the whole rule.
     * </p>
     * <p>
     * ⛔ Reading {@code ""} off here as <em>the</em> absent-column answer is the mistake the old
     * wording invited, and the dangerous kind: the claim is <b>true for char</b>, so a reader
     * checks it, finds it correct, and carries away a type-independent rule that is false. See
     * {@link MergedViewLookup#lookupValue}'s absent-column arm — it takes the expectation from
     * {@code JoinLookup.lookupValue(IDataTable, long, String, boolean)}, <b>the method whose
     * {@code numericExpected} flag IS that channel</b> (its former 3-arg form, which answered as if
     * nothing numeric were expected, is retired — U14 of
     * {@code PLAN-retire-dead-multi-match-lookup}). The reason the arm is type-dependent is the
     * dotted-parity ruling (owner, 2026-09-18): a joined variable and a primary variable differ in
     * <b>exactly one</b> respect — the dotted access form — and in every other respect,
     * <b>available or absent</b>, they behave identically.
     * </p>
     * <p>
     * ⚑ None of this moves {@code resolvedString}: it is only ever reached with a column that
     * <em>exists</em>, so it never sees the absent case, and its own contract below is unchanged.
     * </p>
     * <p>
     * ⛔⛔ <b>What the ruling does NOT decide, and what must therefore not drift:</b> whether
     * {@link #isMissing} — and through it {@code Primitives.empty} / {@code not empty}, which fold
     * {@code null}, a {@code MissingValue} <em>and</em> {@code ""} into one "blank" answer — must
     * also stop being blind to the difference. That is a <b>separate owner question, open as of
     * 2026-09-18</b>. {@code isMissing}'s behaviour is deliberately unchanged, and it is pinned as
     * unchanged by {@code ScalarSemanticsResolvedStringTest.theBlankFoldBehindEmptyIsUnchanged} so
     * that a later ruling on it is a deliberate act rather than drift.
     * </p>
     * <p>
     * ⚠ History, kept because the stale form of this comment misled a ruling once. It used to claim
     * that {@code Primitives.dateComparison} runs the ISO comparison on a {@code ""} comparand and
     * that {@link #compareIso}'s min-precision truncation then makes <em>every</em>
     * {@code date_*_or_equal_to} against a blank fire. Neither half is true today.
     * {@code Primitives.dateComparison} short-circuits its <em>left</em> operand on
     * {@link #isMissing}, which treats {@code ""} as missing
     * ({@code DataValueSupport.isEmptyOrMissing}); and against a <em>non-numeric</em> left operand
     * a {@code ""} <em>comparand</em> reaches
     * {@link net.cumba.corej.core.expr.eval.IsoDateComparison#fires}, where
     * {@code IsoDateBounds.core("")} is {@code null}, the hull is unbounded, and all six operators
     * answer {@code false}. (Against a numeric-typed left operand a {@code ""} comparand parses to
     * no number and takes the mixed-numeric/ISO branch instead — <b>{@code true} for all six
     * operators</b>, the malformed-shape verdict.) {@code compareIso} no longer sees a raw operand
     * at all — since {@code Fix #250} the complete/complete fast path hands it the <b>cores</b>,
     * and nothing else reaches it.
     * </p>
     * <p>
     * ⚑ What the retired flip <em>would</em> have moved, kept as the record of why it was never the
     * free rename it looked like: a {@code null} comparand returns {@code negate} (the
     * absent-column contract — {@code date_not_equal_to} FIRES on it), while a {@code ""} comparand
     * saturates to {@code false} on character leaves — and flips to <b>all six operators
     * {@code true}</b> on numeric-typed leaves (the mixed-shape branch above). Resolving blanks to
     * {@code ""} would have moved {@code date_not_equal_to} verdicts on character leaves and every
     * operator on numeric ones, in merged/joined columns too (the retired
     * {@code PolymorphicMergedColumn.getDataValue} mapped a blank parent cell to the missing
     * sentinel whatever the column's type).
     * </p>
     *
     * <p>
     * ⚠ This is <b>not</b> for grouping-key components. There a {@code MissingValue} and a
     * {@code ""} are <em>distinct keys</em> with a shared disposition, so folding them would be
     * wrong — see {@link net.cumba.datatable.values.GroupKeyPolicy}.
     * </p>
     *
     * @param aColumn
     *            the column to read.
     * @param aDeclaredType
     *            the column's declared type, from its {@code DataTableColumnMeta}. ⛔ <b>Not
     *            consulted — and, the 2026-09-18 ruling having retired the step it was threaded
     *            for, no longer expected to be.</b> Deliberately kept: dropping it is a public-API
     *            change to a method called from across the engine, and the table-addressed overload
     *            below would have to change with it. Both overloads' contracts are now
     *            type-independent, which is the ruling's own principle — whether a cell is missing
     *            cannot depend on the column's type.
     * @param aRow
     *            the 0-based row index.
     * @return the cell's string form, or {@code null} when the cell is missing/invalid.
     */
    public static @Nullable String resolvedString(IDataTableColumn aColumn,
            DataValueType aDeclaredType, long aRow)
    {
        Object raw = aColumn.getValue(aRow);
        if (raw instanceof String s)
        {
            // A present character value — the common case, and the reason this reads the raw
            // stored object first: no IDataValue is allocated and no toString() runs.
            return s;
        }
        IDataValue dv = aColumn.getDataValue(aRow);
        if (dv.isMissingOrInvalid())
        {
            return null;
        }
        return dv.getValueAsString();
    }


    /**
     * {@link #resolvedString(IDataTableColumn, DataValueType, long)} for a column addressed by
     * index on a table, taking the declared type from the table's metadata.
     *
     * @param aTable
     *            the table to read.
     * @param aColumnIndex
     *            the 0-based column index; must be valid.
     * @param aRow
     *            the 0-based row index.
     * @return the cell's string form, or {@code null} for a blank cell in a non-character column.
     */
    public static @Nullable String resolvedString(IDataTable aTable, int aColumnIndex, long aRow)
    {
        return resolvedString(aTable.getColumn(aColumnIndex),
                aTable.getMetaData().getColumn(aColumnIndex).getType(), aRow);
    }

    // -------------------------------------------------------------------------
    // Equality
    // -------------------------------------------------------------------------


    /**
     * Numeric-membership verdict (Phase 9b, decision D2). The probe {@code dv} is a member of an
     * <b>all-numeric</b> membership list iff its content parses to a finite number ({@code ==})
     * equal to one of the {@code numericMembers}. A missing / empty / non-numeric probe parses to
     * {@code NaN} and is therefore <b>never</b> a member — so a numeric {@code not in} list fires
     * on a blank exactly as the textual path fires on a blank not present in the set (a numeric set
     * can never contain {@code ""}). The members were parsed once via the same
     * {@link IDataValue#getValueAsDouble()} / {@code Double.parseDouble} path, and the comparison
     * is exact {@code ==} on the parsed doubles — consistent with {@code Primitives.equality} — so
     * {@code "1.0"}, {@code "01"} and {@code "1"} all match the member {@code 1}.
     *
     * <p>
     * This is the single anchor for numeric membership: the native evaluator
     * ({@code Primitives.numericMembership}) and the membership operators both route through it, so
     * they cannot drift. {@code numericMembers} is a {@code Set<Double>}; {@code Double.equals}
     * coincides with {@code ==} for the finite, non-{@code -0.0} members that arise from numeric
     * literals, and the probe is excluded up front when it is {@code NaN}.
     * </p>
     *
     * @return {@code true} when the probe parses to a number equal to a member
     */
    public static boolean isNumericMember(IDataValue dv, java.util.Set<Double> numericMembers)
    {
        if (dv == null)
        {
            return false;
        }
        double probe = dv.getValueAsDouble();
        if (Double.isNaN(probe))
        {
            return false;
        }
        // D9: `in` is "equals one of the following", so it carries the SAME tolerance as `==`.
        // Without this, `AGE == 17` and `AGE in [17]` disagree for AGE = 16.99999999997 -- the same
        // operand giving two answers, which is exactly what the ruling exists to prevent.
        // ⚑ The exact `contains` stays as the fast path: an exact member hits the hash lookup and
        // never pays for the scan.
        if (numericMembers.contains(probe))
        {
            return true;
        }
        for (Double member : numericMembers)
        {
            if (numericEquals(probe, member))
            {
                return true;
            }
        }
        return false;
    }

    // -------------------------------------------------------------------------
    // Numeric coercion for the polymorphic date comparison (type-gated LHS)
    // -------------------------------------------------------------------------


    /**
     * Returns the LHS as a {@code Double} only when the value's declared type is
     * {@link DataValueType#LONG} or {@link DataValueType#DOUBLE}. A {@code STRING} cell is never
     * coerced — even if its content parses as a number — because the column's declared type is the
     * authoritative signal that the rule is operating on numeric SAS dates rather than ISO strings.
     */
    public static @Nullable Double tryNumericLhs(IDataValue dv)
    {
        DataValueType t = dv.getType();
        if (t == DataValueType.LONG || t == DataValueType.DOUBLE)
        {
            double d = dv.getValueAsDouble();
            return Double.isNaN(d) ? null : d;
        }
        return null;
    }


    /**
     * Returns the resolved RHS as a {@code Double}: directly for {@link Number}, parsed for
     * {@link String}s that parse cleanly ({@link #parseDoubleOrNull}), {@code null} otherwise.
     */
    public static @Nullable Double tryNumericRhs(@Nullable Object value)
    {
        if (value instanceof Number n)
        {
            return n.doubleValue();
        }
        if (value instanceof String s)
        {
            return parseDoubleOrNull(s);
        }
        return null;
    }


    /**
     * {@code Double.parseDouble(s)}, or {@code null} where it throws — without throwing for text
     * {@link #cannotBeJavaDouble} certainly rejects ({@code PLAN-corej-sdtm-big-hotspots} HS-2: an
     * ISO date compared by a {@code date_*} operator threw and caught one
     * {@code NumberFormatException} per row and operand). Everything else still goes through the
     * same parse and its catch, so the answer is the plain parse's by construction where the reject
     * predicate is sound; {@code NumericTextProbeEquivalenceTest} proves that against a verbatim
     * copy of the plain parse.
     *
     * @param s
     *            the text
     * @return the parsed value, or {@code null}
     */
    static @Nullable Double parseDoubleOrNull(String s)
    {
        if (cannotBeJavaDouble(s))
        {
            return null;
        }
        try
        {
            return Double.parseDouble(s);
        }
        catch (NumberFormatException _)
        {
            return null;
        }
    }


    /**
     * Whether {@code Double.parseDouble(s)} throws &mdash; EXACT: {@code true} exactly where it
     * throws. A delegate of {@code cumba-datatable}'s {@link NumberText#cannotBeJavaDouble}, the
     * one probe below the engine (PLAN-engine-exceptions-as-control-flow EX-Q2 / EX-C6; HS-2's own
     * grammar, which let letters through, was its first form). It reads the JDK's whole double
     * grammar ({@link Double#valueOf(String)}, JDK 25's {@code FloatingDecimal}): characters up to
     * U+0020 trimmed around the number, an optional sign, then the whole word {@code NaN} or
     * {@code Infinity}, or a decimal significand with an optional exponent, or a hexadecimal
     * significand after {@code 0x} with its mandatory binary exponent {@code p}; at most one type
     * suffix {@code f} / {@code F} / {@code d} / {@code D}; then the end. Anything else (a blank, a
     * letter, an ISO date's {@code -}) is a reject; a {@code false} means the JDK reads the text.
     * {@code NumericTextProbeEquivalenceTest} proves the engine's two parses against their verbatim
     * HEAD copies; {@code NumberTextDifferentialTest} (datatable) proves the grammar on the build's
     * JDK.
     *
     * @param s
     *            the text
     * @return {@code true} exactly where the JDK parse throws
     */
    static boolean cannotBeJavaDouble(String s)
    {
        return NumberText.cannotBeJavaDouble(s);
    }


    /**
     * Coerces the <b>LHS cell</b> of a numeric comparison ({@code less_than}/{@code greater_than}
     * family) to a {@code Double} — the RHS is coerced by {@link #tryNumericRhs}, so the two
     * operands are treated symmetrically. A missing cell ⇒ {@code null} (no violation). A
     * numeric-typed cell returns its double directly; a Character cell holding numeric text (the
     * {@code --ORNRHI}/{@code --ORNRLO} reference-range case, where the SDTM variable is
     * {@code Char} but carries a number and the rule guards with {@code is_numeric}) is parsed from
     * its string form — matching the Python oracle, which parses both sides. A non-numeric cell ⇒
     * {@code null} (no violation), so genuinely textual data is unaffected. Used by the native
     * comparison path ({@code Primitives.comparison}).
     */
    public static @Nullable Double comparisonLhsAsDouble(IDataValue dv)
    {
        if (isMissing(dv))
        {
            return null;
        }
        double d = dv.getValueAsDouble();
        if (!Double.isNaN(d))
        {
            return d;
        }
        return parseDoubleOrNull(dv.getValueAsString());
    }

    // -------------------------------------------------------------------------
    // ISO date string comparison
    // -------------------------------------------------------------------------


    /**
     * Strips a trailing {@code Z} / {@code ±HH:MM} / {@code ±HHMM} / {@code ±HH} offset, if
     * present.
     *
     * <p>
     * &#9873; <b>Only an offset ISO 8601 admits is an offset</b>
     * ({@code PLAN-invalid-date-iso-forms} unit IV7, C13, owner 2026-10-23): minutes {@code 00–59}
     * and a magnitude of at most {@code 18:00}. {@code 2012-06-15T10:30+01:60} and {@code …+18:01}
     * therefore keep their tail and are malformed to every reader — {@code not is_valid_date}
     * fires, the bounds are {@code null} — exactly like any other malformed value. The pre-IV7
     * pattern {@code [+-]\d{2}:?\d{2}} accepted them, and {@link #normalizeToUtc} then kept the
     * value as <em>local</em> time.
     * </p>
     *
     * <p>
     * &#9873; <b>The hours-only form {@code ±HH} is an offset too</b> (J-a fold, R1 LOW, by C13's
     * own words "an offset ISO admits"; {@code IsoParts.offsetMinutes} read it already) — but only
     * <em>after a time component</em>, a {@code 'T'} or {@code ':'} before the sign. ISO 8601
     * places an offset after a time, and the tail of a bare date is indistinguishable from the
     * short form: {@code 2012-06-15} ends in {@code -15} and must stay the day, never become June
     * 2012 at UTC−15. So {@code 2012-06-15T10:30+05} is 05:30Z, while {@code 2012-06-15+05} carries
     * no offset at all (the colon and compact forms on a bare date keep their O24 reading).
     * </p>
     */
    public static String stripTimezone(String s)
    {
        if (s == null || s.isEmpty())
        {
            return s;
        }
        int at = offsetStart(s);
        return at < 0 ? s : s.substring(0, at);
    }


    /**
     * The index at which {@code s}'s trailing UTC offset starts — {@code Z}, {@code ±HH:MM},
     * {@code ±HHMM} or (after a time component) {@code ±HH}, minutes {@code 00–59}, magnitude at
     * most {@link #MAX_OFFSET_MINUTES} — or {@code -1} when it carries none. An out-of-range tail
     * is <em>not</em> an offset (C13), so a stacked tail ({@code …+01:00+01:00}) yields only its
     * last six characters, exactly as before. Hand-rolled: this runs once per cell on every ISO
     * path.
     *
     * <p>
     * Public since the J-a fold (R1): {@code IsoDateBounds} asks it where the offset of an
     * hour-precision value starts, to build that value's hull in <i>local</i> time and shift both
     * ends — the same offset reading {@link #normalizeToUtc} applies, never a second copy.
     * </p>
     */
    public static int offsetStart(String s)
    {
        int len = s.length();
        if (s.charAt(len - 1) == 'Z')
        {
            return len - 1;
        }
        // ±HH:MM first, then ±HHMM, then ±HH. No two can match at once: a colon form's fifth-last
        // and third-last characters are a digit and a colon, a compact form's third-last a digit.
        int colon = offsetAt(s, len - 6, true);
        if (colon >= 0)
        {
            return colon;
        }
        int compact = offsetAt(s, len - 5, false);
        return compact >= 0 ? compact : hoursOnlyOffsetAt(s);
    }


    /**
     * {@code at} iff an in-range hours-only offset {@code ±HH} ends {@code s} <em>after a time
     * component</em> (a {@code 'T'} or {@code ':'} somewhere before the sign), else {@code -1} —
     * see {@link #stripTimezone}: without a time before it the tail of {@code 2012-06-15} would
     * read as an offset.
     */
    private static int hoursOnlyOffsetAt(String s)
    {
        int len = s.length();
        int at = len - 3;
        if (at < 1 || (s.charAt(at) != '+' && s.charAt(at) != '-') || !allDigits(s, at + 1, len))
        {
            return -1;
        }
        if (s.lastIndexOf('T', at - 1) < 0 && s.lastIndexOf(':', at - 1) < 0)
        {
            return -1; // no time component: a date separator, not an offset
        }
        return decimal(s, at + 1, len) * 60 <= MAX_OFFSET_MINUTES ? at : -1;
    }


    /**
     * {@code at} iff an in-range offset {@code ±HH:MM} ({@code colon}) or {@code ±HHMM} runs from
     * index {@code at} to the end of {@code s}, else {@code -1}.
     */
    private static int offsetAt(String s, int at, boolean colon)
    {
        int len = s.length();
        if (at < 0 || (s.charAt(at) != '+' && s.charAt(at) != '-'))
        {
            return -1;
        }
        int minutesAt = colon ? at + 4 : at + 3;
        if (colon && s.charAt(at + 3) != ':')
        {
            return -1;
        }
        if (!allDigits(s, at + 1, at + 3) || !allDigits(s, minutesAt, len))
        {
            return -1;
        }
        int minutes = decimal(s, minutesAt, len);
        int total = decimal(s, at + 1, at + 3) * 60 + minutes;
        return minutes <= 59 && total <= MAX_OFFSET_MINUTES ? at : -1;
    }


    /**
     * Strips a trailing fractional-seconds group ({@code .<digits>}) from an ISO-8601 value, after
     * any timezone has already been removed. A {@code '.'} not followed by <b>one or more</b>
     * digits and nothing else is left intact — it is not a fractional-seconds tail. &#9873; The
     * "one or more" is unit IV7's C14 (by the C13 precedent): ISO 8601 needs at least one digit
     * after the decimal sign, so {@code 2012-06-15T10:30:45.} keeps its sign and is malformed to
     * every reader, where it used to lose it and pass as a second-precision value.
     *
     * <p>
     * &#9873; <b>A fraction follows a time field</b> (J-a fold, R1 LOW, beside C14): ISO 8601
     * allows a decimal fraction on the smallest <em>time</em> component only — hour, minute or
     * second, so the sign is preceded by {@code 'T'} or {@code ':'} and two digits — never on a
     * date component. {@code 2012-06-15.5} and {@code 2012-06.000} keep their tail and are
     * malformed to every reader, where they used to lose it and pass as a day and a month. A
     * fractional hour ({@code …T10.5}, the bare {@code 10.30} of {@code IsoTimeBounds}) or minute
     * is stripped as before; a leading sign ({@code .123}) has no time field before it and stays.
     * </p>
     */
    public static String stripFractionalSeconds(String s)
    {
        if (s == null || s.isEmpty())
        {
            return s;
        }
        int dot = s.indexOf('.');
        if (dot < 0 || dot == s.length() - 1)
        {
            return s;
        }
        if (dot < 2 || !isAsciiDigit(s.charAt(dot - 2)) || !isAsciiDigit(s.charAt(dot - 1))
                || (dot > 2 && s.charAt(dot - 3) != 'T' && s.charAt(dot - 3) != ':'))
        {
            // not after a time field (two digits opening the value — a bare hour, "10.30" — or
            // preceded by 'T' / ':'): a date component's tail, left for its reader
            return s;
        }
        for (int i = dot + 1; i < s.length(); i++)
        {
            if (!isAsciiDigit(s.charAt(i)))
            {
                return s;
            }
        }
        return s.substring(0, dot);
    }


    /**
     * Renders an ISO-8601 value in UTC for comparison: a trailing offset ({@code Z} /
     * {@code ±HH:MM} / {@code ±HHMM}, in range — see {@link #stripTimezone}) is applied
     * <i>instant-preserving</i> and removed, keeping the input's precision tier
     * ({@code 2024-03-15T13+02:00} → {@code 2024-03-15T11}); offset-less input is returned
     * unchanged — the value is assumed to already be UTC, byte-identical to the legacy strip-only
     * behaviour. A BARE TIME with an offset ({@code 13:30:00+02:00}, optionally with a leading
     * {@code 'T'}) is likewise normalized to UTC at its precision (review F7), so {@code time_part}
     * comparisons stay consistent with the datetime path.
     *
     * <p>
     * &#9873; <b>An offset with minutes on an hour-precision value introduces a minute</b> (unit
     * IV7, EB1): {@code 2003-12-15T08+05:30} is {@code 2003-12-15T02:30}, rendered at minute
     * precision, not {@code …T02} — the input's tier would have dropped the half hour and shifted
     * the hull by 30 minutes. {@code IsoParts} reads it the same way ("a half-hour one makes it
     * present"). ⚠ This rendering is a <em>minute</em>; the value is an <em>hour</em>. Its hull is
     * therefore not derived from this output by precision but built in local time with both ends
     * shifted ({@code IsoDateBounds.subHourOffsetAt}, J-a fold R1), and the comparison keeps it off
     * the complete fast path; {@link #compareIso} sees this rendering as before.
     * </p>
     *
     * <p>
     * &#9888; <b>What the remaining strip-only arms are, and are not.</b> A value whose offset is
     * well-formed but whose core is not a UTC-shiftable date-time — a bare date ({@code 2024-03-15
     * +05:00}: nothing to shift, the IsoParts O24 reading), a masked hour ({@code 2003-12-15T-:15
     * +05:30}), a calendar-invalid time, garbage — comes back with the offset removed and the core
     * as written, for its reader to judge: {@code CalendarDates} validates it,
     * {@code IsoDateBounds} refuses or routes it by shape. ⛔ They are <em>not</em> the pre-IV7
     * "legacy fallback" that kept an out-of-range offset's value as local time: such a value has no
     * offset at all now and is returned unchanged, tail included.
     * </p>
     *
     * <p>
     * &#9873; <b>A shift across year 9999 or 0000 renders the expanded year in full</b> (P10 item
     * 4, owner ruling 2026-11-22, option (a)): {@code 9999-12-31T23:00-05:00} is
     * {@code +10000-01-01T04:00} and {@code 0000-01-01T00:00+05:00} is {@code -0001-12-31T19:00},
     * ISO 8601's expanded form at the input's tier, the tier counted from the year's end (for a
     * signed expanded input year as well). Placement is unchanged: such a value still has no hull
     * ({@code IsoDateBounds} reads a four-digit year only), so comparisons answer as before;
     * {@code date_part} / {@code time_part} read the true UTC parts.
     * </p>
     */
    public static String normalizeToUtc(String s)
    {
        if (s == null || s.isEmpty())
        {
            return s;
        }
        int at = offsetStart(s);
        if (at < 0)
        {
            return s; // no offset: assume UTC
        }
        String stripped = s.substring(0, at);
        String offset = s.substring(at);
        // J-a fold 2 (LOW): a fraction on the HOUR or MINUTE ("10:30.5", "08.5") is no shape
        // ISO_OFFSET_DATE_TIME parses, so the catch arm handed the local core back and the offset
        // was lost. The engine never honours such a fraction (stripFractionalSeconds truncates it
        // for every reader), so it is truncated here first and the offset applied to the result;
        // a fraction on the SECOND parses and is rendered as before (a bare time's millisecond
        // precision included: normalizeBareTimeToUtc keeps it).
        String truncated = stripFractionalSeconds(stripped);
        int t = truncated.length();
        if (t != stripped.length() && (t == 13 || t == 16 || t == 5 || t == 6))
        {
            stripped = truncated; // yyyy-MM-ddTHH, yyyy-MM-ddTHH:mm, HH:mm, THH:mm
        }
        // P10 item 4 (owner 2026-11-22, (a)): the tier is counted from the year's end, so a signed
        // expanded input year ("+12020-…", "-2020-…") keeps the precision it was written at.
        int yearExtra = expandedYearExtra(stripped);
        int tier = detectIsoPrecision(yearExtra == 0 ? stripped : stripped.substring(yearExtra));
        if (tier < 13)
        {
            // Review F7: a BARE TIME with an offset ("13:30:00+02:00", "T13:30+0200") denotes
            // an instant-of-day just like a full datetime's time part — apply the offset and
            // render in UTC so a time_part comparison against a UTC-normalized datetime LHS
            // stays consistent. Every other sub-hour-precision shape (a bare date — nothing to
            // shift — or garbage) is handed back as written, offset removed.
            String time = normalizeBareTimeToUtc(stripped, offset);
            return time != null ? time : stripped;
        }
        if (offset.length() == 5)
        {
            // ±HHMM — ISO_OFFSET_DATE_TIME only accepts the colon form ±HH:MM.
            offset = offset.substring(0, 3) + ":" + offset.substring(3);
        }
        else if (offset.length() == 3)
        {
            offset = offset + ":00"; // ±HH — likewise
        }
        // ISO_OFFSET_DATE_TIME needs at least minute precision — pad an hour-only value.
        String dateTime = tier == 13 ? stripped + ":00" : stripped;
        // EB1 — an offset carrying minutes makes the minute present (tier 16) on an hour value.
        int rendered = tier == 13 && offset.length() == 6 && !"00".equals(offset.substring(4)) ? 16
                : tier;
        if (cannotBeIsoOffsetDateTime(dateTime, offset))
        {
            return stripped; // what the catch below answers, without its exception (EX-A7)
        }
        try
        {
            OffsetDateTime odt = OffsetDateTime.parse(dateTime + offset,
                    DateTimeFormatter.ISO_OFFSET_DATE_TIME);
            OffsetDateTime utc = odt.withOffsetSameInstant(ZoneOffset.UTC);
            String full = UTC_RENDER.format(utc);
            // P10 item 4: a shift across year 9999 / 0000 renders the expanded year in full
            // ("+10000-01-01T04:00", "-0001-12-31T19:00"), never cut mid-field.
            return full.substring(0, rendered + expandedYearExtra(full));
        }
        catch (DateTimeParseException _)
        {
            // The offset is well-formed but the core is not a UTC-shiftable date-time: the core as
            // written, for its reader to judge. Since the predicate above is exact on an unsigned
            // year, only a signed year it leaves to the parse ("-0000-…") still lands here.
            return stripped;
        }
    }


    /**
     * The characters a signed ISO 8601 expanded year writes beyond a four-digit year (P10 item 4):
     * {@code 1} for {@code -0001-…} or {@code -2020-…}, {@code 2} for {@code +10000-…}; {@code 0}
     * for anything else, an unsigned year included (a bare time, garbage, {@code 12020-…}).
     *
     * @param s
     *            a date-time text or a UTC rendering
     * @return the extra width of its signed year, at least four digits followed by {@code '-'}
     */
    static int expandedYearExtra(String s)
    {
        if (s.isEmpty() || (s.charAt(0) != '+' && s.charAt(0) != '-'))
        {
            return 0;
        }
        int i = 1;
        while (i < s.length() && isAsciiDigit(s.charAt(i)))
        {
            i++;
        }
        int digits = i - 1;
        return digits >= 4 && i < s.length() && s.charAt(i) == '-' ? digits - 3 : 0;
    }


    /**
     * Review F7 — applies {@code offset} to a bare time-of-day value (optional leading {@code 'T'},
     * then {@code HH:MM}, {@code HH:MM:SS} or {@code HH:MM:SS.fff} — no date part) and re-renders
     * it in UTC at the input's precision, preserving the leading {@code 'T'}. Returns {@code null}
     * when {@code stripped} is not a bare time shape or does not parse (out-of-range fields), so
     * the caller falls back to the legacy offset strip.
     */
    private static @Nullable String normalizeBareTimeToUtc(String stripped, String offset)
    {
        if (!BARE_TIME_SHAPE.matcher(stripped).matches())
        {
            return null;
        }
        boolean leadingT = stripped.charAt(0) == 'T';
        String time = leadingT ? stripped.substring(1) : stripped;
        // ±HHMM — OffsetTime's ISO parser only accepts Z / the colon form ±HH:MM.
        String colonOffset = offset.length() == 5
                ? offset.substring(0, 3) + ":" + offset.substring(3)
                : offset.length() == 3 ? offset + ":00" : offset;
        // Pad a minute-only value for parsing, mirroring the datetime path's :00 pad.
        String padded = time.length() == 5 ? time + ":00" : time;
        if (cannotBeIsoOffsetTime(padded, colonOffset))
        {
            return null; // what the catch below answers, without its exception (EX-A7)
        }
        try
        {
            OffsetTime utc = OffsetTime.parse(padded + colonOffset)
                    .withOffsetSameInstant(ZoneOffset.UTC);
            String rendered = UTC_TIME_RENDER.format(utc).substring(0, time.length());
            return leadingT ? "T" + rendered : rendered;
        }
        catch (DateTimeParseException _)
        {
            return null;
        }
    }


    /**
     * Whether {@code OffsetDateTime.parse(dateTime + offset, ISO_OFFSET_DATE_TIME)} certainly
     * throws &mdash; a sound reject (PLAN-engine-exceptions-as-control-flow EX-A7, section 4.4):
     * {@code true} only where the parse throws, so {@link #normalizeToUtc} answers what its catch
     * answered without the exception; {@code false} hands the text to the unchanged parse. Reads
     * the concatenation without building it and allocates nothing.
     *
     * <p>
     * It walks the frame {@code yyyy-MM-ddTHH:mm[:ss[.f{0,9}]]} and then the offset as the
     * formatter does, and claims a throw at the first certain one: a character off the frame (the
     * masked hour {@code 2003-12-15T-:15:00}, a non-ASCII digit, a five-digit unsigned year), a
     * field out of range (the month, the day by {@link CalendarDates#isValidIsoDate}, the hour past
     * 23, the minute or second past 59), a tenth fraction digit, and anything after the time that
     * is not exactly one offset to the end of the text ({@link #cannotBeOffsetToTheEnd}, lenient:
     * the stacked {@code +01:00+01:00} and {@code Z+01:00}, {@code ZZ}, an interval's {@code /…}, a
     * fraction on the minute, an offset past 18:00). On an unsigned year it is therefore EXACT
     * &mdash; no such text reaches the parse only to be refused. A signed year ({@code -2020-…},
     * ISO 8601's expanded form, outside the CDISC profile) is checked for its first four digits and
     * otherwise left to the parse. The shapes the JDK accepts off the canonical frame are never
     * claimed (soundness pins in {@code IsoOffsetPredicatePinsTest}): a lower-case {@code t} and
     * {@code z}, {@code +18:00}, {@code -00:00}, an empty fraction ({@code :00.Z}), the hours-only
     * offset {@code +05}, an offset with seconds ({@code +05:30:15}), a signed year.
     * {@code NormalizeToUtcDifferentialTest} proves it sound, and exact on the unsigned year,
     * against the JDK.
     * </p>
     *
     * @param dateTime
     *            the date-time core, as {@link #normalizeToUtc} hands it to the parse
     * @param offset
     *            the offset it appends
     * @return {@code true} only if the parse throws
     */
    static boolean cannotBeIsoOffsetDateTime(String dateTime, String offset)
    {
        int first = concatCharAt(dateTime, offset, 0);
        if (first == '+' || first == '-')
        {
            // A signed year needs at least four digits after its sign (strict EXCEEDS_PAD); what
            // parses after them, and the negative zero year the JDK refuses, is the JDK's to
            // decide.
            return !concatDigits(dateTime, offset, 1, 5);
        }
        // An unsigned year is exactly four digits: a fifth digit at index 4 throws (a longer year
        // needs its '+'), so does anything but the '-'. Every field after it is fixed-width, so the
        // frame below sits at fixed indices.
        if (!concatDigits(dateTime, offset, 0, 4) || concatCharAt(dateTime, offset, 4) != '-'
                || !concatDigits(dateTime, offset, 5, 7) || concatCharAt(dateTime, offset, 7) != '-'
                || !concatDigits(dateTime, offset, 8, 10))
        {
            return true;
        }
        int t = concatCharAt(dateTime, offset, 10);
        if (t != 'T' && t != 't')
        {
            return true; // the formatter parses case-insensitively: 't' is a 'T'
        }
        // A calendar-impossible date is resolved strictly: a parse that gets this far still throws.
        return !CalendarDates.isValidIsoDate(concatNumber(dateTime, offset, 0, 4),
                concatNumber(dateTime, offset, 5, 7), concatNumber(dateTime, offset, 8, 10))
                || cannotBeIsoTimeAndOffset(dateTime, offset, 11, true);
    }


    /**
     * Whether {@code OffsetTime.parse(time + offset)} ({@code ISO_OFFSET_TIME}) certainly throws
     * &mdash; the sound reject in front of {@link #normalizeBareTimeToUtc}'s parse, by the time and
     * offset rules of {@link #cannotBeIsoOffsetDateTime} from index 0 (EX-A7), EXACT on every text.
     * &#9888; Not one offset reading with the date-time's: {@code ISO_OFFSET_TIME} parses its
     * offset strictly and refuses the hours-only {@code +05} that {@code ISO_OFFSET_DATE_TIME}
     * accepts, so this predicate claims that shape and the date-time one does not.
     *
     * @param time
     *            the time, as {@link #normalizeBareTimeToUtc} hands it to the parse
     * @param offset
     *            the offset it appends
     * @return {@code true} only if the parse throws
     */
    static boolean cannotBeIsoOffsetTime(String time, String offset)
    {
        return cannotBeIsoTimeAndOffset(time, offset, 0, false);
    }


    /**
     * The time and offset half of {@link #cannotBeIsoOffsetDateTime} and
     * {@link #cannotBeIsoOffsetTime}, from index {@code at} of {@code a + b}: {@code HH:mm}, then
     * an optional {@code :ss} with an optional fraction of at most nine digits after a {@code '.'},
     * then exactly one offset to the end, read leniently ({@code ISO_OFFSET_DATE_TIME}) or strictly
     * ({@code ISO_OFFSET_TIME}). Exact from {@code at} on: {@code true} iff the parse throws there.
     */
    private static boolean cannotBeIsoTimeAndOffset(String a, String b, int at,
            boolean lenientOffset)
    {
        if (!concatDigits(a, b, at, at + 2) || concatCharAt(a, b, at + 2) != ':'
                || !concatDigits(a, b, at + 3, at + 5))
        {
            return true;
        }
        int hour = concatNumber(a, b, at, at + 2);
        int minute = concatNumber(a, b, at + 3, at + 5);
        int second = 0;
        int end = at + 5;
        if (concatCharAt(a, b, end) == ':')
        {
            if (!concatDigits(a, b, end + 1, end + 3))
            {
                // the optional seconds roll back, and the offset cannot start with ':'
                return true;
            }
            second = concatNumber(a, b, end + 1, end + 3);
            end += 3;
            if (concatCharAt(a, b, end) == '.')
            {
                int digits = 0;
                while (digits < 10 && isConcatDigit(concatCharAt(a, b, end + 1 + digits)))
                {
                    digits++;
                }
                if (digits == 10)
                {
                    return true; // nine digits are the most a fraction takes; the tenth meets the
                                 // offset
                }
                end += 1 + digits;
            }
        }
        if (hour > 23 || minute > 59 || second > 59)
        {
            return true; // resolved strictly: 24:00 and a leap second throw
        }
        return cannotBeOffsetToTheEnd(a, b, end, lenientOffset);
    }


    /**
     * Whether the offset the formatter reads at index {@code at} of {@code a + b} certainly fails
     * to end the text there &mdash; exact: {@code true} iff its parse throws. The formatter reads
     * ONE offset ({@code appendOffsetId}, pattern {@code +HH:MM:ss}) and then needs the end of the
     * text: {@code Z} (compared case-insensitively, so {@code z}), or a sign, a two-digit hour,
     * then {@code :mm} &mdash; optional when lenient ({@code ISO_OFFSET_DATE_TIME} reads
     * {@code +05}), mandatory when strict ({@code ISO_OFFSET_TIME}) &mdash; and an optional
     * {@code :ss}; each group two ASCII digits of at most 59, the whole at most 18:00 &mdash; a
     * bound that also covers the hour (an hour past 23 is past 18:00), so the hour has no test of
     * its own. What follows a complete offset is unparsed text: {@code +01:00+01:00},
     * {@code Z+01:00}, {@code ZZ}, an interval's {@code /…}. Nothing at all, or any other first
     * character ({@code .} after a minute, {@code /}, a space), is no offset.
     */
    private static boolean cannotBeOffsetToTheEnd(String a, String b, int at, boolean lenient)
    {
        int length = a.length() + b.length();
        int sign = concatCharAt(a, b, at);
        if (sign == 'Z' || sign == 'z')
        {
            return at + 1 != length;
        }
        if ((sign != '+' && sign != '-') || !concatDigits(a, b, at + 1, at + 3))
        {
            return true;
        }
        int hours = concatNumber(a, b, at + 1, at + 3);
        int end = at + 3;
        int minutes = offsetGroup(a, b, end);
        int seconds = 0;
        if (minutes >= 0)
        {
            end += 3;
            int group = offsetGroup(a, b, end);
            if (group >= 0)
            {
                seconds = group;
                end += 3;
            }
        }
        else if (lenient)
        {
            minutes = 0;
        }
        else
        {
            return true;
        }
        return end != length || (hours * 60 + minutes) * 60 + seconds > MAX_OFFSET_MINUTES * 60;
    }


    /**
     * The value of an offset group {@code :dd} at index {@code at} of {@code a + b} &mdash; two
     * ASCII digits of at most 59 after a colon &mdash; or {@code -1} where none is (the formatter
     * then reads the offset without it).
     */
    private static int offsetGroup(String a, String b, int at)
    {
        if (concatCharAt(a, b, at) != ':' || !concatDigits(a, b, at + 1, at + 3))
        {
            return -1;
        }
        int value = concatNumber(a, b, at + 1, at + 3);
        return value <= 59 ? value : -1;
    }


    /**
     * The character at {@code i} of {@code a + b}, without building it; {@code -1} past its end.
     */
    private static int concatCharAt(String a, String b, int i)
    {
        int n = a.length();
        if (i < n)
        {
            return a.charAt(i);
        }
        return i - n < b.length() ? b.charAt(i - n) : -1;
    }


    /** Whether {@code a + b} holds an ASCII digit at every index in {@code [from, to)}. */
    private static boolean concatDigits(String a, String b, int from, int to)
    {
        for (int i = from; i < to; i++)
        {
            if (!isConcatDigit(concatCharAt(a, b, i)))
            {
                return false;
            }
        }
        return true;
    }


    /** The value of the ASCII digits at {@code [from, to)} of {@code a + b}. */
    private static int concatNumber(String a, String b, int from, int to)
    {
        int value = 0;
        for (int i = from; i < to; i++)
        {
            value = value * 10 + concatCharAt(a, b, i) - '0';
        }
        return value;
    }


    /** Whether {@code c} (a {@link #concatCharAt} answer) is an ASCII digit. */
    private static boolean isConcatDigit(int c)
    {
        return c >= '0' && c <= '9';
    }


    /**
     * Detects the precision tier of an ISO-8601 string by length, after timezone stripping. Tiers:
     * 4 (year), 7 (month), 10 (day), 13 (hour), 16 (minute), 19 (second), 23 (millisecond).
     */
    public static int detectIsoPrecision(String s)
    {
        if (s == null)
        {
            return 0;
        }
        int n = s.length();
        if (n >= 23)
        {
            return 23;
        }
        if (n >= 19)
        {
            return 19;
        }
        if (n >= 16)
        {
            return 16;
        }
        if (n >= 13)
        {
            return 13;
        }
        if (n >= 10)
        {
            return 10;
        }
        if (n >= 7)
        {
            return 7;
        }
        if (n >= 4)
        {
            return 4;
        }
        return n;
    }


    /**
     * Compares two ISO-8601 strings with precision-auto truncation. Both sides are normalized to
     * UTC ({@link #normalizeToUtc}: a trailing offset is applied instant-preserving, an offset-less
     * value is assumed UTC), then truncated to {@code min(precA, precB)} before a plain
     * lexicographic {@code compareTo}. The truncation runs on the UTC-rendered strings, so an
     * offset that shifts the value across midnight correctly changes the date part.
     */
    public static int compareIso(String a, String b)
    {
        String aStripped = normalizeToUtc(a);
        String bStripped = normalizeToUtc(b);
        if (aStripped == null)
        {
            aStripped = "";
        }
        if (bStripped == null)
        {
            bStripped = "";
        }
        int precA = detectIsoPrecision(aStripped);
        int precB = detectIsoPrecision(bStripped);
        int prec = Math.min(precA, precB);
        String aTrunc = aStripped.length() > prec ? aStripped.substring(0, prec) : aStripped;
        String bTrunc = bStripped.length() > prec ? bStripped.substring(0, prec) : bStripped;
        return aTrunc.compareTo(bTrunc);
    }


    /** Numeric date comparator with {@link #DATE_EPSILON} tolerance. */
    public static boolean matchNumeric(double lhs, double rhs, int direction, boolean orEqual)
    {
        if (direction == 0)
        {
            return Math.abs(lhs - rhs) < DATE_EPSILON;
        }
        if (direction > 0)
        {
            return orEqual ? lhs + DATE_EPSILON >= rhs : lhs - DATE_EPSILON > rhs;
        }
        return orEqual ? lhs <= rhs + DATE_EPSILON : lhs + DATE_EPSILON < rhs;
    }


    /** Lexicographic comparator for the ISO path. */
    public static boolean matchCmp(int cmp, int direction, boolean orEqual)
    {
        if (direction == 0)
        {
            return cmp == 0;
        }
        if (direction > 0)
        {
            return orEqual ? cmp >= 0 : cmp > 0;
        }
        return orEqual ? cmp <= 0 : cmp < 0;
    }

    // -------------------------------------------------------------------------
    // Structural ISO date-prefix validators (legacy: no calendar validation)
    // -------------------------------------------------------------------------


    /**
     * Hand-rolled validator for complete ISO-8601 date prefixes (lengths 10, 16, 19). No calendar
     * validation — matches the legacy structural-only contract.
     */
    public static boolean isCompleteDate(String s)
    {
        if (s == null)
        {
            return false;
        }
        // Match the Python is_complete_date oracle (datetime.fromisoformat, with a Z->+00:00
        // fallback): a day-precision-or-finer value carrying a timezone or fractional seconds is
        // still "complete". Strip those decorations before the structural length gate. An interval
        // is never complete, so — unlike CalendarDates.isValidDate — there is no "/" handling
        // here.
        s = stripFractionalSeconds(stripTimezone(s));
        int len = s.length();
        if (len != 10 && len != 16 && len != 19)
        {
            return false;
        }
        if (!isAsciiDigit(s.charAt(0)) || !isAsciiDigit(s.charAt(1)) || !isAsciiDigit(s.charAt(2))
                || !isAsciiDigit(s.charAt(3)))
        {
            return false;
        }
        if (s.charAt(4) != '-')
        {
            return false;
        }
        if (!isAsciiDigit(s.charAt(5)) || !isAsciiDigit(s.charAt(6)))
        {
            return false;
        }
        if (s.charAt(7) != '-')
        {
            return false;
        }
        if (!isAsciiDigit(s.charAt(8)) || !isAsciiDigit(s.charAt(9)))
        {
            return false;
        }
        if (len == 10)
        {
            return true;
        }
        if (s.charAt(10) != 'T')
        {
            return false;
        }
        if (!isAsciiDigit(s.charAt(11)) || !isAsciiDigit(s.charAt(12)))
        {
            return false;
        }
        if (s.charAt(13) != ':')
        {
            return false;
        }
        if (!isAsciiDigit(s.charAt(14)) || !isAsciiDigit(s.charAt(15)))
        {
            return false;
        }
        if (len == 16)
        {
            return true;
        }
        if (s.charAt(16) != ':')
        {
            return false;
        }
        return isAsciiDigit(s.charAt(17)) && isAsciiDigit(s.charAt(18));
    }


    /**
     * Decodes {@code s} as a partial ISO-8601 date and returns the components it carries, or
     * {@code null} when it is not one. This is the engine's structural partial-date contract (no
     * calendar validation — {@code CalendarDates.isValidDate} builds on it): a <b>right-truncation
     * prefix</b> — length 4, 7, 10, 13, 16 or 19, ASCII digits in the component positions and
     * {@code -} / {@code T} / {@code :} separators between them — or one of the <b>masked</b>
     * shapes {@link #isMaskedDate} accepts: the SDTM masked dates, and (since
     * {@code PLAN-invalid-date-iso-forms} IV2) every shape of the IG's <b>omitted-component
     * rule</b> — SDTMIG 3.4 &sect;4.4.3, p. 40: an unknown intermediate component is written as a
     * single hyphen in its place, the delimiters kept, alongside ISO 8601 right truncation — so
     * {@code 2003-12-15T-:15} (unknown hour), {@code 2003-12-15T13:-:17} (unknown minute) and
     * {@code -----T07:15} (unknown date) decode, see {@link #omittedComponentLayout}. No calendar
     * validation: {@code 2026-02-30}, {@code 2012---32} and {@code 2003-12-15T-:60} all decode
     * happily and are {@code CalendarDates}' business to reject.
     *
     * <p>
     * &#9888; <b>{@code s} must already be normalised</b>: no {@code a/b} interval, and any
     * timezone offset and fractional-seconds tail already stripped. This method does <b>not</b>
     * re-normalise, so the components it returns are always positions of the string it was handed —
     * a caller can never read a component out of a string the gate did not actually inspect.
     * {@code CalendarDates.isValidDate} performs that normalisation (and splits an interval) before
     * delegating here.
     * </p>
     *
     * <p>
     * Components the value does not carry are {@link IsoDateComponents#ABSENT}. &#9873;&#9873;
     * <b>Since {@code Fix #215} that is no longer always a trailing run.</b> A right-truncation
     * prefix drops components from the right, so its absences are a suffix; a masked value replaces
     * a <em>middle</em> component and keeps the ones after it, so {@code 2012---15} decodes to an
     * absent month with a <b>present</b> day, and {@code ----06-15} to an absent <b>year</b> with a
     * present month and day. &#9888;&#9888; <b>A consumer must therefore validate every component
     * the layout carries and skip the absent ones — never stop at the first {@code ABSENT}</b>,
     * which was the pre-{@code Fix #215} shape and would have silently accepted {@code 2012---32}.
     * </p>
     *
     * <p>
     * &#9873; <b>The masked set decoded here is exactly {@link #isMaskedDate}'s</b>, and that
     * containment is load-bearing rather than incidental: {@code IsoDateBounds.bound} dispatches on
     * {@code isMaskedDate} and routes everything else to {@code truncatedBound}, which appends a
     * suffix by length. A shape accepted here but rejected by {@code isMaskedDate} would reach that
     * reader as a value it cannot decode — for {@code 2003-12-15T-:15} it would render the non-date
     * {@code 2003-12-15T-:15:00:00} where the value's hull is {@code 00:15} … {@code 23:15:59}
     * ({@code PLAN-iso-masked-date-bounds}; review H1 of {@code PLAN-invalid-date-iso-forms}). Both
     * predicates therefore read the <em>same</em> walk, {@link #omittedComponentLayout}; pinned by
     * {@code IsoDateLayoutDifferentialTest.maskedAcceptanceIsExactlyIsMaskedDate}.
     * </p>
     *
     * @param s
     *            a normalised candidate, or {@code null}
     * @return the decoded components, or {@code null} when {@code s} is not a partial date
     */
    public static @Nullable IsoDateComponents isoComponents(@Nullable String s)
    {
        if (s == null)
        {
            return null;
        }
        int len = s.length();
        // The SDTM masked dates have lengths 7/8/9. The two spellings the single-hyphen rule
        // also produces (2012---15, --06-15) decode identically on both paths; the two it does
        // not (a trailing hyphen for the day, four hyphens for the year) only here — see
        // maskedComponents.
        if (len >= 7 && len <= 9)
        {
            IsoDateComponents masked = maskedComponents(s, len);
            if (masked != null)
            {
                return masked;
            }
        }
        long layout = omittedComponentLayout(s);
        if (layout == NOT_A_LAYOUT)
        {
            return null;
        }
        return new IsoDateComponents(component(layout, 0), component(layout, 1),
                component(layout, 2), component(layout, 3), component(layout, 4),
                component(layout, 5));
    }

    /** {@link #omittedComponentLayout}'s answer for a string that is not a layout. */
    private static final long NOT_A_LAYOUT = -1L;

    /**
     * The bit {@link #omittedComponentLayout} sets when at least one component is a hyphen
     * placeholder — what makes a decodable value <b>masked</b> rather than right-truncated.
     */
    private static final long PLACEHOLDER_BIT = 1L << 56;

    /** Every component absent: the layout {@link #omittedComponentLayout} starts from. */
    private static final long ALL_ABSENT = PLACEHOLDER_BIT - 1;

    /** The delimiter that precedes component {@code i} ({@code i ≥ 1}). */
    private static final char[] DELIMITERS =
    {
            '-', '-', 'T', ':', ':'
    };

    /** The digit width of component {@code i}. */
    private static final int[] WIDTHS =
    {
            4, 2, 2, 2, 2, 2
    };

    /**
     * The one structural walk behind {@link #isoComponents} and {@link #isMaskedDate}: reads
     * {@code s} as {@code YYYY-MM-DDThh:mm:ss} in which each component is either its digits or a
     * <b>single hyphen</b> standing for an omitted component (SDTMIG 3.4 &sect;4.4.3 p. 40 — the
     * rule, not its example table), with every delimiter kept and any right truncation. A
     * right-truncated value without a placeholder is the pre-IV2 truncation layout; one with a
     * placeholder is a masked value. Two spellings are refused on purpose, because the IG spells
     * them as truncations: a placeholder as the <em>last</em> component written
     * ({@code 2003-12-15T13:-} is {@code 2003-12-15T13}) and a value with no component at all
     * ({@code -----}).
     *
     * <p>
     * Allocation-free — this runs once per cell. The answer packs the six components (the year in
     * 16 bits, the rest in 8, all ones for an absent one) and {@link #PLACEHOLDER_BIT};
     * {@link #component} unpacks one.
     * </p>
     *
     * @param s
     *            the normalised candidate
     * @return the packed layout, or {@link #NOT_A_LAYOUT}
     */
    private static long omittedComponentLayout(String s)
    {
        int len = s.length();
        int pos = 0;
        long layout = ALL_ABSENT;
        boolean lastWrittenIsPresent = false;
        for (int i = 0; i < WIDTHS.length; i++)
        {
            if (i > 0)
            {
                if (pos == len)
                {
                    break; // right truncation: every later component is absent
                }
                if (s.charAt(pos) != DELIMITERS[i - 1])
                {
                    return NOT_A_LAYOUT;
                }
                pos++;
            }
            if (pos < len && s.charAt(pos) == '-')
            {
                pos++;
                layout |= PLACEHOLDER_BIT;
                lastWrittenIsPresent = false;
                continue; // the component stays absent
            }
            int end = pos + WIDTHS[i];
            if (end > len || !allDigits(s, pos, end))
            {
                return NOT_A_LAYOUT;
            }
            layout = withComponent(layout, i, decimal(s, pos, end));
            pos = end;
            lastWrittenIsPresent = true;
        }
        return pos == len && lastWrittenIsPresent ? layout : NOT_A_LAYOUT;
    }


    private static int shift(int i)
    {
        return i == 0 ? 0 : 8 + 8 * i;
    }


    private static long mask(int i)
    {
        return i == 0 ? 0xFFFFL : 0xFFL;
    }


    private static long withComponent(long layout, int i, int value)
    {
        return (layout & ~(mask(i) << shift(i))) | ((long) value << shift(i));
    }


    /** Component {@code i} of a packed layout, {@link IsoDateComponents#ABSENT} when absent. */
    private static int component(long layout, int i)
    {
        long field = (layout >>> shift(i)) & mask(i);
        return field == mask(i) ? IsoDateComponents.ABSENT : (int) field;
    }


    /**
     * {@code Fix #215} — decodes the SDTM masked shapes for {@link #isoComponents(String)}, or
     * {@code null} when {@code s} is not one. The three shape tests are
     * {@link #isMaskedDate(String)}'s own, so the set decoded here is <b>exactly</b> the set that
     * predicate accepts; only the component extraction is new.
     *
     * <p>
     * &#9888; The shapes are mutually exclusive, so the order of the three tests does not matter: a
     * day-masked value has digits at 5–6 where a month-masked one has hyphens, and a year-masked
     * one has no leading digits at all. &#9888; Unlike {@link #isMaskedDate(String)} this does
     * <b>not</b> trim — {@link #isoComponents(String)} reads the string it was handed, which is the
     * contract that keeps the gate and the reader from drifting apart.
     * </p>
     *
     * @param s
     *            the candidate, already known to be 7–9 characters long
     * @param len
     *            {@code s.length()}, since every branch needs it
     */
    private static @Nullable IsoDateComponents maskedComponents(String s, int len)
    {
        int absent = IsoDateComponents.ABSENT;
        if (isDayMasked(s))
        {
            // 2012-06- / 2012-06-- — year and month known, day (and everything finer) unknown.
            return new IsoDateComponents(decimal(s, 0, 4), decimal(s, 5, 7), absent, absent, absent,
                    absent);
        }
        if (isMonthMasked(s))
        {
            // 2012--15 / 2012---15 — an INTERIOR absence: the day is known, the month is not.
            return new IsoDateComponents(decimal(s, 0, 4), absent, decimal(s, len - 2, len), absent,
                    absent, absent);
        }
        if (isYearMasked(s))
        {
            // --06-15 / ----06-15 — the year is unknown, so the value is unpositionable; the month
            // and day are still known and still have to be calendar-checkable.
            return new IsoDateComponents(absent, decimal(s, len - 5, len - 3),
                    decimal(s, len - 2, len), absent, absent, absent);
        }
        return null;
    }


    /**
     * The decimal value of {@code [from, to)}, which the caller has already checked is all ASCII
     * digits. Hand-rolled rather than {@code Integer.parseInt(substring(…))} to avoid allocating on
     * the per-cell path.
     */
    private static int decimal(String s, int from, int to)
    {
        int value = 0;
        for (int i = from; i < to; i++)
        {
            value = value * 10 + s.charAt(i) - '0';
        }
        return value;
    }


    /**
     * {@code true} iff {@code s} is a <b>masked</b> ISO-8601 value — a date-shaped value in which a
     * whole component has been replaced by a hyphen placeholder so the components after it keep
     * their position: the SDTM masked dates, and every shape of the IG's omitted-component rule
     * ({@code PLAN-invalid-date-iso-forms} IV2; the rule is quoted on {@link #isoComponents}).
     *
     * <table border="1">
     * <caption>The masked forms</caption>
     * <tr>
     * <th>form</th>
     * <th>example</th>
     * <th>meaning</th>
     * <th>hull ({@code IsoDateBounds})</th>
     * </tr>
     * <tr>
     * <td>day masked</td>
     * <td>{@code 2012-06--}, {@code 2012-06-}</td>
     * <td>some day in June 2012</td>
     * <td>the month</td>
     * </tr>
     * <tr>
     * <td>month masked</td>
     * <td>{@code 2012---15}, {@code 2012--15}</td>
     * <td>the 15th of some month in 2012</td>
     * <td>Jan 15 – Dec 15</td>
     * </tr>
     * <tr>
     * <td>year masked</td>
     * <td>{@code ----06-15}, {@code --06-15}</td>
     * <td>15 June of some year</td>
     * <td>none ({@code null})</td>
     * </tr>
     * <tr>
     * <td>omitted time component (SDTMIG 3.4 &sect;4.4.3 p. 40 rows 2, 3)</td>
     * <td>{@code 2003-12-15T-:15}, {@code 2003-12-15T13:-:17}, {@code 2003-12-15T-:-:17}</td>
     * <td>unknown hour / minute, the rest known</td>
     * <td>the span of its candidates — {@code 2003-12-15T00:15:00} … {@code 23:15:59}
     * ({@code PLAN-iso-masked-date-bounds} MB1)</td>
     * </tr>
     * <tr>
     * <td>unknown date (row 6)</td>
     * <td>{@code -----T07:15}, {@code -----T07}</td>
     * <td>07:15 of some unknown day</td>
     * <td>none ({@code null})</td>
     * </tr>
     * <tr>
     * <td>any other single-hyphen omission</td>
     * <td>{@code 2003---15T07:15}, {@code 2003-12--T07:15}, {@code --12-15T07:15},
     * {@code ----15}</td>
     * <td>a masked date carrying a time; a day of an unknown month and year</td>
     * <td>with a year the span of its candidates ({@code 2003---15T07:15}: Jan 15 07:15 … Dec 15
     * 07:15:59); without one none ({@code null}, MB2)</td>
     * </tr>
     * </table>
     *
     * <p>
     * &#9873; <b>Why this is still a separate predicate from the structural partial-date gate</b>
     * ({@link #isoComponents} over the normalised value — the gate
     * {@code CalendarDates.isValidDate} applies; the standalone {@code isPartialDate(String)} that
     * also wrapped it had no production caller and was removed by the fixpoint pass of
     * {@code PLAN-retire-dead-multi-match-lookup}). It used to be the <em>only</em> one that
     * accepted these shapes: the structural gate modelled ISO-8601 <b>truncation</b> — dropping
     * <em>trailing</em> components ({@code 2012}, {@code 2012-06}) — and rejected a hyphen
     * placeholder for a <em>middle</em> unknown as a different convention. {@code Fix #215} widened
     * it, so <b>a value {@code isMaskedDate} accepts now decodes structurally</b> and the two are
     * no longer opposites. Neither trims: <b>a value padded with whitespace is not masked</b> (GS4
     * (b), owner 2026-10-25: a leading blank stays non-numeric — a shape check does not accept
     * surrounding blanks; until PF-cumba-corej round 2 this predicate trimmed, so
     * {@code " --06-15"} was masked here yet decoded to nothing). {@code IsoDateBounds.core}
     * refuses a value led by a blank as well (round 3), and drops trailing blanks. What this one
     * still answers alone is <em>which</em> of the two conventions a value uses — the question
     * {@code IsoDateBounds.bound} dispatches on, because a masked value's hull is a non-contiguous
     * set rather than a right-open interval.
     * {@code plans/done/PLAN-partial-date-extreme-selection.md} records that {@code --DTC}
     * variables <b>legally</b> carry masked components, which is why widening was the right call.
     * </p>
     * <p>
     * &#9888; A hyphen is legal only as a <b>whole</b> component: {@code 2012---15} yes,
     * {@code 2012-0--15} no. Structural only — no calendar validation, exactly like
     * {@link #isoComponents}, so {@code 2012---32} is masked-shaped here and is separately rejected
     * by {@code CalendarDates} / {@code IsoDateBounds}.
     * </p>
     * <p>
     * &#9873; <b>This predicate does not answer "can it be positioned".</b> A year-masked value is
     * masked but <em>unbounded</em> — nothing anchors it on the calendar. That question already has
     * an answer: {@code IsoDateBounds.canPosition}, which is true for complete, truncated-partial
     * and bounded-masked values and false for year-masked, blank and invalid ones.
     * </p>
     */
    public static boolean isMaskedDate(String s)
    {
        if (s == null)
        {
            return false;
        }
        // ⚠⚠ Fix #215 — strip a trailing timezone / fractional-seconds tail before matching the
        // shape, exactly as CalendarDates.isValidDate and isCompleteDate do. This is NOT cosmetic
        // symmetry:
        // IsoDateBounds.bound dispatches on this predicate and sends everything it rejects to
        // truncatedBound, which reads fixed substrings of the string it was handed. Its own core()
        // strips only ONE decoration, so a doubly-decorated masked value ("2012-06--ZZ") arrived
        // as "2012-06--Z" — shape-rejected here, yet accepted by CalendarDates.isValidDate, which
        // strips again. Measured: without this strip, 22 such inputs produced a garbage bound and
        // 4 of them ("2012--15ZZ", "2012--15Z+01:00", "--06-15ZZ", "--06-15Z+01:00") threw an
        // UNCAUGHT NumberFormatException / DateTimeException out of the evaluator. Accepting them
        // here routes them to maskedBound, whose anchored patterns do not match a decorated value,
        // so they answer null — the pre-Fix-#215 verdict, restored exactly.
        String t = s;
        if (t.length() < 4)
        {
            // The shortest masked form is --09 (an omitted year, right-truncated after the month:
            // 4), and stripping only shortens. Answering here keeps the offset scan in
            // stripTimezone off the per-cell path for blank and short cells. ⚠ Measured
            // 2026-10-24: with the pre-IV2 floor of 7 this predicate refused "--09" while the
            // decoder accepted it, and the value reached truncatedBound as "--09-01-01T00:00:00"
            // — the exact disagreement maskedAcceptanceIsExactlyIsMaskedDate exists to catch.
            return false;
        }
        String v = stripFractionalSeconds(stripTimezone(t));
        if (isDayMasked(v) || isMonthMasked(v) || isYearMasked(v))
        {
            return true;
        }
        // IV2 — a decodable value with a hyphen placeholder. ⚠ The same walk isoComponents reads,
        // so the set accepted here is exactly the decoder's masked set (pinned by
        // IsoDateLayoutDifferentialTest.maskedAcceptanceIsExactlyIsMaskedDate), which is what
        // keeps IsoDateBounds.halfBound's shape dispatch from ever handing a newly decodable
        // value to truncatedBound.
        long layout = omittedComponentLayout(v);
        return layout != NOT_A_LAYOUT && (layout & PLACEHOLDER_BIT) != 0;
    }


    /** {@code 2012-06--} (9) / {@code 2012-06-} (8) — {@code YYYY-MM} then one or two hyphens. */
    private static boolean isDayMasked(String v)
    {
        int len = v.length();
        return (len == 8 || len == 9) && allDigits(v, 0, 4) && v.charAt(4) == '-'
                && allDigits(v, 5, 7) && allHyphens(v, 7, len);
    }


    /** {@code 2012---15} (9) / {@code 2012--15} (8) — {@code YYYY}, hyphens, then {@code DD}. */
    private static boolean isMonthMasked(String v)
    {
        int len = v.length();
        int hyphens = len - 6;
        return (len == 8 || len == 9) && allDigits(v, 0, 4) && allHyphens(v, 4, 4 + hyphens)
                && allDigits(v, 4 + hyphens, len);
    }


    /** {@code ----06-15} / {@code --06-15} — leading hyphens, then {@code MM-DD}. */
    private static boolean isYearMasked(String v)
    {
        int len = v.length();
        int lead = len - 5;
        return (len == 7 || len == 9) && allHyphens(v, 0, lead) && allDigits(v, lead, lead + 2)
                && v.charAt(lead + 2) == '-' && allDigits(v, lead + 3, len);
    }


    /** Whether every character in {@code [from, to)} is an ASCII digit. */
    private static boolean allDigits(String v, int from, int to)
    {
        for (int i = from; i < to; i++)
        {
            if (!isAsciiDigit(v.charAt(i)))
            {
                return false;
            }
        }
        return from < to;
    }


    /** Whether every character in {@code [from, to)} is a hyphen. */
    private static boolean allHyphens(String v, int from, int to)
    {
        for (int i = from; i < to; i++)
        {
            if (v.charAt(i) != '-')
            {
                return false;
            }
        }
        return from < to;
    }


    private static boolean isAsciiDigit(char c)
    {
        return c >= '0' && c <= '9';
    }

    // -------------------------------------------------------------------------
    // String-part extraction (does_not_equal_string_part)
    // -------------------------------------------------------------------------


    /**
     * The {@code does_not_equal_string_part} per-row verdict for a present {@code value} / present
     * {@code target} pair: matches {@code pattern} against the whole {@code target}, extracts
     * capture group&nbsp;1, and reports whether {@code value} does <b>not</b> equal that extracted
     * part. A {@code target} that does not fully match, or a {@code pattern} without a
     * group&nbsp;1, is not a violation. An optional group&nbsp;1 that did not participate in the
     * match (a {@code null} from {@link Matcher#group(int)}) is treated as the empty string, so
     * {@code (\d*)?} and {@code (\d*)} yield the same verdict. Mirrors the legacy
     * {@code does_not_equal_string_part} operator; the missing-operand gate (missing value or
     * {@code null} target) is the caller's responsibility, exactly as in the legacy
     * {@code forEachValue} body.
     *
     * @param value
     *            the column cell's string form (LHS)
     * @param target
     *            the resolved value operand's string form (RHS)
     * @param pattern
     *            the capture-group regex applied to {@code target}
     * @return {@code true} when {@code value} differs from the extracted group&nbsp;1
     */
    public static boolean differsFromStringPart(String value, String target, Pattern pattern)
    {
        Matcher m = pattern.matcher(target);
        if (!m.matches() || m.groupCount() < 1)
        {
            return false;
        }
        String g = m.group(1);
        return !value.equals(g == null ? "" : g);
    }

    // -------------------------------------------------------------------------
    // Integer check
    // -------------------------------------------------------------------------


    /**
     * {@code true} iff {@code s} parses as a finite whole number — {@code Double.parseDouble}'s
     * grammar minus the forms only Java's literal syntax knows ({@link #isJdkOnlyNumberForm}):
     * {@code "3"}, {@code "3.0"}, {@code "-12"}, {@code "1e2"} are whole numbers; {@code " 5 "},
     * {@code "5f"}, {@code "0x1p3"}, {@code "3.5"}, {@code "abc"}, {@code ""} are not. The same
     * guard applies to {@code is_numeric} ({@code Primitives.isNumericCell}): the two predicates
     * reject the same text (owner ruling GS4 (b), 2026-10-23, {@code PLAN-corej-engine-gaps-send}
     * G-206).
     */
    public static boolean isIntegerString(String s)
    {
        if (s == null || s.isEmpty() || isJdkOnlyNumberForm(s) || NumberText.cannotBeJavaDouble(s))
        {
            return false;
        }
        try
        {
            double d = Double.parseDouble(s);
            return !Double.isInfinite(d) && !Double.isNaN(d) && d == Math.floor(d);
        }
        catch (NumberFormatException _)
        {
            return false;
        }
    }


    /**
     * Whether {@code s} is a text {@code Double.parseDouble} accepts only because it is Java's
     * literal grammar, not a number as data states it: <b>surrounding whitespace</b> ({@code " 5"},
     * {@code "5 "} — the parser trims), a <b>type suffix</b> ({@code 5f}, {@code 5d},
     * {@code 1.5F}), or a <b>hexadecimal floating literal</b> ({@code 0x1p3}). Owner ruling GS4 (b)
     * (2026-10-23, {@code PLAN-corej-engine-gaps-send} G-206): {@code is_numeric} and
     * {@code is_integer} reject all three; everything the 2026-09-14 ruling names — a sign, an
     * exponent, {@code 1.}, {@code .5} — stays numeric. Why it matters: loaded strings are
     * right-trimmed but not left-trimmed, and {@code split_by} keeps a token as written, so
     * {@code is_numeric(split_by("100; 150", ";"))} accepted {@code " 150"} and a cell
     * {@code " 150"} read as a number. Inner whitespace, {@code Infinity} and {@code NaN} need no
     * guard here: the parser rejects the first, and every caller tests finiteness.
     * <p>
     * ⚠ Only the predicates call this. {@code num()} and the comparison family's text coercion
     * ({@link #comparisonLhsAsDouble}, {@link #tryNumericRhs}) keep the JDK parse — the latter two
     * through {@link #parseDoubleOrNull}, still the JDK parse behind an exception-free reject of
     * text it certainly refuses ({@code PLAN-corej-sdtm-big-hotspots} HS-2): a conversion answers a
     * value where a predicate answers a judgement, and moving every numeric comparison on
     * {@code Char} text was not asked for (phase 0: the two sites share no parse routine — the
     * difference is stated in the rule guide, {@code functions.md} {@code num}).
     * </p>
     *
     * @param s
     *            the non-empty text
     * @return {@code true} when the text has one of the three JDK-only forms
     */
    public static boolean isJdkOnlyNumberForm(String s)
    {
        char first = s.charAt(0);
        char last = s.charAt(s.length() - 1);
        // <= ' ', not isWhitespace: Double.parseDouble trims every character up to U+0020 (the
        // String.trim definition), control characters included (J-a fold R4 LOW)
        if (first <= ' ' || last <= ' ')
        {
            return true;
        }
        if (last == 'f' || last == 'F' || last == 'd' || last == 'D')
        {
            return true;
        }
        return s.indexOf('x') >= 0 || s.indexOf('X') >= 0;
    }

    // -------------------------------------------------------------------------
    // ISO-8601 duration
    // -------------------------------------------------------------------------


    /**
     * Returns {@code true} when {@code s} is <b>not</b> a valid ISO-8601 duration (e.g.
     * {@code P1Y}, {@code P2M3D}, {@code PT24H}). When {@code allowNegative} is {@code true}, a
     * leading minus-sign variant (e.g. {@code -P1Y}) is also accepted as valid. The complement of
     * {@code is_valid_duration(x, negative=allowNegative)} on a present value. ⭐ One parser: the
     * verdict is {@link #parseDuration}'s, so the validity predicates and the {@code duration}
     * comparison family's hull ({@code IsoDurationBounds}, runbook W1b DO) can never disagree on
     * what is a duration.
     */
    public static boolean isInvalidDuration(String s, boolean allowNegative)
    {
        // R5 B-L6: the verdict is the match alone — the same matcher parseDuration reads, without
        // building its seven components only to null-test them
        return durationMatch(s, allowNegative) == null;
    }

    /**
     * The parsed components of a valid ISO-8601 duration ({@link #parseDuration}): each
     * designator's number as written ({@code null} where absent), a fraction only in the lowest
     * populated one, and the sign. {@code weeks} excludes every other component (the {@code PnW}
     * form).
     *
     * @param negative
     *            whether the duration carries the leading {@code -}
     * @param years
     *            the {@code Y} component
     * @param months
     *            the {@code M} component before {@code T}
     * @param weeks
     *            the {@code W} component
     * @param days
     *            the {@code D} component
     * @param hours
     *            the {@code H} component
     * @param minutes
     *            the {@code M} component after {@code T}
     * @param seconds
     *            the {@code S} component
     */
    public record IsoDuration(boolean negative, @Nullable BigDecimal years,
            @Nullable BigDecimal months, @Nullable BigDecimal weeks, @Nullable BigDecimal days,
            @Nullable BigDecimal hours, @Nullable BigDecimal minutes, @Nullable BigDecimal seconds)
    {
    }

    /**
     * Parses {@code s} as an ISO-8601 duration under the grammar of {@link #isInvalidDuration} —
     * the regex plus the post-match rules (a {@code T} needs one time component; a decimal point or
     * comma only in the smallest populated component) — or answers {@code null} where it is not
     * one. The one parser both the validity predicates and the duration hull read (runbook W1b DO).
     *
     * @param s
     *            the text
     * @param allowNegative
     *            whether a leading {@code -} is admitted
     * @return the components, or {@code null} for an invalid duration
     */
    public static @Nullable IsoDuration parseDuration(@Nullable String s, boolean allowNegative)
    {
        Matcher m = durationMatch(s, allowNegative);
        if (m == null)
        {
            return null;
        }
        return new IsoDuration(m.group().charAt(0) == '-', durationComponent(m.group(1)),
                durationComponent(m.group(2)), durationComponent(m.group(8)),
                durationComponent(m.group(3)), durationComponent(m.group(5)),
                durationComponent(m.group(6)), durationComponent(m.group(7)));
    }


    /**
     * The matcher of a valid ISO-8601 duration — the regex plus the post-match rules — or
     * {@code null}: the one validity test {@link #isInvalidDuration} and {@link #parseDuration}
     * share.
     */
    private static @Nullable Matcher durationMatch(@Nullable String s, boolean allowNegative)
    {
        if (s == null || s.isEmpty() || "P".equals(s) || "PT".equals(s))
        {
            return null;
        }
        Pattern pattern = allowNegative ? ISO_8601_DURATION_WITH_NEGATIVE
                : ISO_8601_DURATION_POSITIVE;
        Matcher m = pattern.matcher(s);
        return m.matches() && isValidDurationPostMatch(m) ? m : null;
    }


    /**
     * The number of a matched component ({@code "1,5D"} is {@code 1.5}), {@code null} if absent.
     */
    private static @Nullable BigDecimal durationComponent(@Nullable String matched)
    {
        if (matched == null)
        {
            return null;
        }
        String digits = matched.substring(0, matched.length() - 1).replace(',', '.');
        if (digits.endsWith("."))
        {
            digits = digits + "0";
        }
        return new BigDecimal(digits);
    }


    /**
     * Post-match validation mirroring Python's {@code is_valid_duration} tail (helpers.py:96-113).
     * Enforces two additional rules beyond the regex: (a) when the {@code T} designator is present,
     * at least one of H/M/S must be populated; (b) a decimal point or comma is allowed only in the
     * smallest populated component.
     */
    private static boolean isValidDurationPostMatch(Matcher m)
    {
        String years = m.group(1);
        String months = m.group(2);
        String days = m.group(3);
        // group 4, the T designator: the regex's T(?=\d) followed only by the H / M / S groups
        // cannot match a designator with all three empty (CJ-2 C61), so it needs no check here
        String hours = m.group(5);
        String minutes = m.group(6);
        String seconds = m.group(7);
        String weeks = m.group(8);

        // Python order: years, months, weeks, days, hours, minutes, seconds.
        List<String> components = new ArrayList<>(7);
        if (years != null)
        {
            components.add(years);
        }
        if (months != null)
        {
            components.add(months);
        }
        if (weeks != null)
        {
            components.add(weeks);
        }
        if (days != null)
        {
            components.add(days);
        }
        if (hours != null)
        {
            components.add(hours);
        }
        if (minutes != null)
        {
            components.add(minutes);
        }
        if (seconds != null)
        {
            components.add(seconds);
        }

        boolean decimalFound = false;
        for (int i = 0; i < components.size(); i++)
        {
            String component = components.get(i);
            if (component.indexOf('.') >= 0 || component.indexOf(',') >= 0)
            {
                if (decimalFound || i != components.size() - 1)
                {
                    return false;
                }
                decimalFound = true;
            }
        }
        return true;
    }

}
