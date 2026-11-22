package net.cumba.corej.core.expr.eval;

import java.time.YearMonth;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.cumba.corej.core.exec.IsoDateComponents;
import net.cumba.corej.core.exec.IsoDatePart;
import net.cumba.corej.core.exec.ScalarSemantics;
import org.jspecify.annotations.Nullable;

/**
 * EC-46 — the interval a possibly-incomplete ISO-8601 value denotes, for date-extreme selection.
 *
 * <p>
 * SDTM/SEND {@code --DTC} variables permit <b>partial</b> dates ({@code 2012}, {@code 2012-06}),
 * <b>masked</b> components ({@code 2012-06--}, {@code 2012---15}, {@code ----06-15}) and <b>UTC
 * offsets</b>. Such a value does not denote a point in time but a <i>set</i> of candidate instants;
 * this class supplies that set's <b>hull</b> — its earliest and latest possible completion.
 * </p>
 *
 * <p>
 * <b>This class defines no ordering.</b> There is deliberately no {@code compare} method: EC-46's
 * selection rule never orders two incomplete values against each other, it only asks whether some
 * <i>determined</i> candidate dominates every candidate's bound. A comparator here would create a
 * third date policy alongside {@link ScalarSemantics#compareIso} (truncate-to-common-precision) and
 * raw lexicographic ordering — which the EC forbids.
 * </p>
 *
 * <h2>The hull, by shape</h2>
 * <table border="1">
 * <caption>Bounds by input shape</caption>
 * <tr>
 * <th>input</th>
 * <th>lower</th>
 * <th>upper</th>
 * </tr>
 * <tr>
 * <td>{@code 2012-06-15}</td>
 * <td>{@code 2012-06-15T00:00:00}</td>
 * <td>{@code 2012-06-15T23:59:59}</td>
 * </tr>
 * <tr>
 * <td>{@code 2012}</td>
 * <td>{@code 2012-01-01T00:00:00}</td>
 * <td>{@code 2012-12-31T23:59:59}</td>
 * </tr>
 * <tr>
 * <td>{@code 2012-06}</td>
 * <td>{@code 2012-06-01T00:00:00}</td>
 * <td>{@code 2012-06-30T23:59:59}</td>
 * </tr>
 * <tr>
 * <td>{@code 2012-02}</td>
 * <td>{@code 2012-02-01T00:00:00}</td>
 * <td>{@code 2012-02-29T23:59:59} (leap)</td>
 * </tr>
 * <tr>
 * <td>{@code 2012-06--}</td>
 * <td>{@code 2012-06-01T00:00:00}</td>
 * <td>{@code 2012-06-30T23:59:59}</td>
 * </tr>
 * <tr>
 * <td>{@code 2012---15}</td>
 * <td>{@code 2012-01-15T00:00:00}</td>
 * <td>{@code 2012-12-15T23:59:59}</td>
 * </tr>
 * <tr>
 * <td>{@code ----06-15}</td>
 * <td colspan="2"><i>null — cannot be positioned</i></td>
 * </tr>
 * <tr>
 * <td>{@code 2003-12-15T-:15} (an omitted hour, IV2)</td>
 * <td>{@code 2003-12-15T00:15:00}</td>
 * <td>{@code 2003-12-15T23:15:59}</td>
 * </tr>
 * <tr>
 * <td>{@code 2003-12-15T13:-:17} (an omitted minute)</td>
 * <td>{@code 2003-12-15T13:00:17}</td>
 * <td>{@code 2003-12-15T13:59:17}</td>
 * </tr>
 * <tr>
 * <td>{@code 2003-12-15T-:15+05:30} (an offset shifts both ends, MB3)</td>
 * <td>{@code 2003-12-14T18:45:00}</td>
 * <td>{@code 2003-12-15T17:45:59}</td>
 * </tr>
 * <tr>
 * <td>{@code -----T07:15}, {@code --12-15T07:15} (no year)</td>
 * <td colspan="2"><i>null — cannot be positioned (D26)</i></td>
 * </tr>
 * <tr>
 * <td>{@code 2003-12-15T10:00/PT2H} (a duration half, IV1; start + duration)</td>
 * <td>{@code 2003-12-15T10:00:00}</td>
 * <td>{@code 2003-12-15T12:00:59}</td>
 * </tr>
 * <tr>
 * <td>{@code PT2H/2003-12-15T10:00} (duration + end)</td>
 * <td>{@code 2003-12-15T08:00:00}</td>
 * <td>{@code 2003-12-15T10:00:59}</td>
 * </tr>
 * <tr>
 * <td>{@code -----T07:15/PT2H}, {@code R5/PT2H} (no year, no date half)</td>
 * <td colspan="2"><i>null — DI-2 below</i></td>
 * </tr>
 * </table>
 *
 * <p>
 * A month-masked value denotes a <b>non-contiguous</b> set ({@code 2012---15} is twelve dates, not
 * a range); the hull is the bounding interval, which is all the selection rule needs.
 * </p>
 *
 * <p>
 * &#9873; <b>The omitted components ({@code PLAN-iso-masked-date-bounds}).</b> SDTMIG 3.4
 * &sect;4.4.2 p. 40 calls a value with an omitted component an <i>"uncertainty interval"</i>, and
 * omission is bounded exactly as right truncation is: every unknown component — a single-hyphen
 * placeholder or a truncated tail — at its minimum for the lower bound and its maximum for the
 * upper (MB1, {@link #maskedBound}); no year, no hull (MB2, D26); a UTC offset shifts both ends of
 * a masked time (MB3, the EB1 rule); the value's precision is its finest present component (MB4,
 * {@link #maskedPrecision}); a masked time of a complete calendar day is determined, as an hour is
 * (MB5, PI-Q4 (ii)). Valid since {@code PLAN-invalid-date-iso-forms} (IV2), placed since this plan;
 * IV3 (a)'s null hull stayed for the duration interval until
 * {@code PLAN-iso-duration-interval-bounds} placed it too (below).
 * </p>
 *
 * <h2>The ISO interval of uncertainty (Fix #212)</h2>
 * <p>
 * SDTMIG v3.4 &sect;4.4.2 / SENDIG v3.1.1 &sect;4.4.2 <b>recommend</b> that an imprecise date be
 * recorded as two date/time values separated by a solidus — {@code 2003-01-01/2003-02-15}. Such a
 * value denotes <i>one</i> instant known to lie between the two components, so its hull is the
 * union of the halves' hulls: {@code lower} is the earliest either half could start and
 * {@code upper} the latest either could end (D1 + D3). Each half is normalised <b>independently</b>
 * — {@link ScalarSemantics#normalizeToUtc} only sees a <i>trailing</i> offset, so normalising the
 * whole string would leave a left-hand offset embedded (D2).
 * </p>
 * <p>
 * &#9888; {@link #intervalHalves} is deliberately <b>stricter</b> than
 * {@link CalendarDates#isValidDate}: SDTMIG defines exactly two components, so {@code a/b/c} and an
 * empty half yield {@code null} bounds (D6, D8), and either half being unpositionable makes
 * <b>both</b> bounds {@code null} rather than half an answer (D7). The two methods answer different
 * questions — "can this be placed on the calendar" versus "is this a well-formed value" — and this
 * divergence is intentional, not drift.
 * </p>
 * <p>
 * &#9873; <b>The duration interval</b> ({@code PLAN-iso-duration-interval-bounds}). SDTMIG 3.4
 * &sect;4.4.3.2 p. 41 (<i>"Interval with Uncertainty"</i>) records a start and the time elapsed
 * after it, {@code 2003-12-15T10:00/PT2H}, or a duration before an end,
 * {@code PT2H/2003-12-15T10:00} — valid since {@code PLAN-invalid-date-iso-forms} IV1. D1 decides
 * its hull once its second component is computed (DI-1): {@code [lower(start), upper(start) + d]}
 * and {@code [lower(end) − d, upper(end)]}, the duration added by
 * {@link IsoDurationBounds#farthest} — calendar months in the date half's own offset with the
 * month-end clamp (DI-Q1 (a), owner 2026-11-03; backward, the exact earliest start whose addition
 * reaches the end, {@code PLAN-corej-iso-forms-date-portion} DP-C12, and for an end day in the
 * clamp gap, which no start reaches, the shipped placement, RV-O23-M M-2 (b)), fixed seconds
 * rounded outward (DI-4), {@code null} outside 0000–9999 (DI-5). The duration half is the text
 * {@link ScalarSemantics#parseDuration} reads unsigned — the one parser behind
 * {@code is_valid_date} (DI-11); two durations, a signed, malformed or empty duration, or a date
 * half without a position (no year: DI-2, D26) keep D7's {@code null} on both bounds. It never runs
 * backwards ({@link #intervalInverted}) and is never determined (D5); its precision tier is the
 * date half's ({@code IsoDateComparison}, DI-3).
 * </p>
 *
 * <h2>Invariants</h2>
 * <ol>
 * <li><b>Both bounds order complete same-tier values exactly as their raw text does.</b> Every
 * value gets the same {@code T00:00:00} / {@code T23:59:59} suffix, so the suffix cancels — which
 * is what makes the all-complete path (every group in {@code /data/testdata}) byte-identical to the
 * pre-EC-46 engine. Note this is deliberately <i>not</i> {@code lower == upper}: a day-precision
 * value spans a day, and that span is exactly what makes {@code max{2012-06, 2012-06-30}} resolve
 * to {@code 2012-06-30} rather than to no value.</li>
 * <li><b>Normalisation precedes bounding.</b> {@code 2012-06-15T10:00+02:00} is the instant
 * {@code 2012-06-15T08:00Z}; bounding before applying the offset would give the wrong hull.</li>
 * </ol>
 */
public final class IsoDateBounds
{

    /** Rendered at second precision so bounds of mixed tiers compare as plain strings. */
    private static final String LOW_TIME = "T00:00:00";

    private static final String HIGH_TIME = "T23:59:59";

    /** {@code 2012-06--} / {@code 2012-06-} — year and month known, day masked. */
    private static final Pattern DAY_MASKED = Pattern.compile("^(\\d{4})-(\\d{2})-{1,2}$");

    /** {@code 2012---15} / {@code 2012--15} — year and day known, month masked. */
    private static final Pattern MONTH_MASKED = Pattern.compile("^(\\d{4})-{2,3}(\\d{2})$");

    /** &#9873; SDTMIG &sect;4.4.2 — the interval of uncertainty's separator. Exactly two halves. */
    private static final char SOLIDUS = '/';

    private IsoDateBounds()
    {
    }


    /**
     * {@code true} iff {@code s} can be placed on the calendar at all, i.e. has a bounded hull.
     *
     * <p>
     * False for a <b>year-masked</b> value ({@code ----06-15}), an <b>unparseable token</b>
     * ({@code UNK}, {@code NOT DONE}) and a <b>structurally-invalid</b> date ({@code 2012-13-45})
     * alike — one predicate, no taxonomy at the call site. EC-46 OQ6/OQ7 rule that the reason does
     * not matter: the extreme cannot be determined in such a value's presence.
     * </p>
     */
    public static boolean canPosition(@Nullable String s)
    {
        return lower(s) != null;
    }


    /**
     * {@code true} iff {@code s} denotes a single known date (or instant) — the eligibility test
     * for <i>winning</i> an extreme. Day precision counts as determined: these are date extremes,
     * and {@code 2012-06-15} is a determinate calendar day — and so, since PACK I E5 (PI-Q4 (ii)),
     * does hour precision ({@code 2012-06-15T10}): one hour lies within one day
     * ({@link #isDeterminedCore}) — and, since {@code PLAN-iso-masked-date-bounds} MB5, a masked
     * time of a complete day ({@code 2012-06-15T-:15}), for the same reason.
     *
     * <p>
     * &#9873; <b>An interval of uncertainty is never determined</b> (D5) — uncertainty is what it
     * denotes.
     * </p>
     *
     * <p>
     * &#9888;&#9888; <b>This short-circuit is DEFENSIVE, and measurably changes nothing today.</b>
     * Measured 2026-08-11 over the whole differential corpus: <b>zero</b> solidus-bearing inputs
     * take a different answer with it than without. The reason is stronger than the "length
     * coincidence" the plan cites — {@link ScalarSemantics#isCompleteDate} requires {@code '-'} at
     * indices 4 and 7 (and {@code 'T'} / {@code ':'} at 10/13/16 at the longer tiers) with digits
     * everywhere else, so <b>no</b> string containing a solidus can satisfy it at length 10, 16 or
     * 19, whatever its halves are.
     * </p>
     *
     * <p>
     * &#8658; It is kept because it states the intent where a reader will look, and because the
     * property it relies on lives in a <i>different class</i>: widening
     * {@code ScalarSemantics.isCompleteDate}'s separator checks would silently make an interval
     * "determined" and let it win a date extreme. ⚠ <b>Do not claim a neuter test for it</b> — one
     * cannot exist while that structural argument holds. {@code IsoDateBoundsTest} records the
     * measurement instead.
     * </p>
     *
     * <p>
     * &#9873;&#9873; <b>{@code isDetermined ⇒ canPosition} — an invariant, and it is why the
     * {@link #isReadableCore} call is here ({@code Fix #226}).</b> This predicate gates on
     * {@link CalendarDates#isCompleteDate}, which <i>strips a second time</i> — the same
     * double-strip {@code Fix #220} removed from the bound path. Without the guard
     * {@code 2012-06-15ZZ} answered {@code true} here (its twice-stripped form is a complete date)
     * while both its bounds were {@code null}, because {@link #halfBound} reads the
     * <i>once</i>-stripped core and cannot decode it. {@code Fix #220} left <b>15</b> corpus inputs
     * in that state and pinned them; sharing the one guard closes the set. The invariant is
     * asserted over the whole differential corpus by
     * {@code IsoDateBoundsTest.Determinacy.isDeterminedImpliesCanPositionEverywhereInTheCorpus},
     * and the 15 are kept as a named regression record in
     * {@code IsoDateBoundsDispatchTest.MovedByFix220}.
     * </p>
     *
     * <p>
     * &#9888; <b>The guard must be the <i>same</i> call, not a second copy.</b> The
     * <b>invariant</b> holds only while the two ask the identical readability question of the
     * identical core; a hand-written duplicate here would drift from {@link #halfBound}'s and
     * reopen the break silently. &#9873; Note the two predicates are <i>not</i> equivalent and must
     * not become so — {@code canPosition} does <b>not</b> imply {@code isDetermined} ({@code 2012}
     * has a hull and is no determinate day), which {@code IsoDateBoundsTest.Determinacy} pins in
     * both directions.
     * </p>
     */
    public static boolean isDetermined(@Nullable String s)
    {
        if (s != null && s.indexOf(SOLIDUS) >= 0)
        {
            return false;
        }
        String core = core(s);
        // L-E18 review H1: a masked time whose UTC shift leaves the four-digit year has no hull
        // (maskedHalfBound), so it is not determined either (isDetermined ⇒ canPosition)
        return core != null && isReadableCore(core) && CalendarDates.isValidDate(core)
                && isDeterminedCore(core) && (!ScalarSemantics.isMaskedDate(core)
                        || maskedHalfBound(Objects.requireNonNull(s).trim(), core, false) != null);
    }


    /**
     * The determinability of a readable, calendar-valid, non-interval core — the ONE predicate
     * {@link #isDetermined} and {@link #hullOf} share: a complete date ({@code ScalarSemantics
     * .isCompleteDate}: day, minute, second) or, since PACK I E5 (PI-Q4 (ii), owner 2026-10-17),
     * <b>hour precision</b> ({@code yyyy-MM-ddTHH}, the 13 tier). An hour's hull lies within one
     * calendar day a fortiori, which is the engine's own reason for "day is determined"; the 13-gap
     * was inherited from the retired Python oracle's {@code is_complete_date}, not from an
     * authority. ⚠ Local to the extreme path by design: {@code ScalarSemantics.isCompleteDate} and
     * {@code is_complete_date} keep rejecting {@code …T10} (Fix #157), and
     * {@link IsoDateComparison}'s fast path keeps its own gate.
     */
    private static boolean isDeterminedCore(String core)
    {
        return ScalarSemantics.isCompleteDate(core) || isHourPrecision(core)
                || isMaskedTimeOfACompleteDay(core);
    }


    /**
     * {@code PLAN-iso-masked-date-bounds} MB5 — a masked <b>time</b> whose date part is a complete
     * calendar day ({@code 2003-12-15T-:15}, {@code 2003-12-15T13:-:17}) lies within that day, the
     * PI-Q4 (ii) reason an hour is determined. The core must decode <b>as written</b>
     * ({@link ScalarSemantics#isoComponents}, no re-strip) — the same reading {@link #maskedBound}
     * bounds by, so a stacked decoration ({@code 2003-12-15T-:15Z} as a core) is never determined
     * while it has no hull ({@code isDetermined ⇒ canPosition}, Fix #226). A masked date
     * ({@code 2003---15T07:15}) spans months and is not. The date part is the ten-character reading
     * {@link IsoDatePart#isComplete}, never the date-portion reader {@link IsoDatePortion} (the
     * hull family reads no date portion, {@code PLAN-corej-iso-forms-date-portion} DP-C8).
     */
    private static boolean isMaskedTimeOfACompleteDay(String core)
    {
        return core.length() > DATE_PART && core.charAt(DATE_PART) == 'T'
                && ScalarSemantics.isMaskedDate(core) && ScalarSemantics.isoComponents(core) != null
                && IsoDatePart.isComplete(core);
    }

    /** The length of {@code yyyy-MM-dd}, and the index of a time designator after it. */
    private static final int DATE_PART = 10;

    /**
     * Exactly {@code yyyy-MM-ddTHH}: a complete calendar date, {@code 'T'}, a two-digit hour
     * {@code 00}–{@code 23} — never a masked form or junk that merely has 13 characters (the
     * {@code isDetermined ⇒ canPosition} invariant, Fix #226).
     */
    private static boolean isHourPrecision(String core)
    {
        if (core.length() != HOUR_PRECISION || core.charAt(10) != 'T'
                || ScalarSemantics.isMaskedDate(core) || !IsoDatePart.isComplete(core))
        {
            return false;
        }
        char h1 = core.charAt(11);
        char h2 = core.charAt(12);
        if (h1 < '0' || h1 > '9' || h2 < '0' || h2 > '9')
        {
            return false;
        }
        int hour = (h1 - '0') * 10 + h2 - '0';
        return hour <= 23;
    }

    /** {@link ScalarSemantics#detectIsoPrecision}'s hour tier: {@code yyyy-MM-ddTHH}. */
    private static final int HOUR_PRECISION = 13;

    /**
     * {@code Fix #220}'s <b>readability</b> guard, extracted by {@code Fix #226} and widened to
     * package-private by {@code Fix #229} so all three call sites — {@link #halfBound},
     * {@link #isDetermined} and {@link IsoDateComparison#fires} — share <b>one</b> copy:
     * {@code true} iff {@code core} is a string this class can actually <i>read</i>, as opposed to
     * one a normalising validator would accept after stripping it again.
     *
     * <p>
     * &#9888;&#9888; <b>Why a shared predicate rather than two call sites that happen to agree.</b>
     * {@link #core} applies each strip <b>at most once</b> — one trailing offset, then one
     * fractional-seconds tail — and never repeats them. Both {@link CalendarDates#isValidDate}
     * (behind {@link #truncatedBound}) and {@link CalendarDates#isCompleteDate} (behind
     * {@link #isDetermined}) normalise their own argument and therefore judge a <i>further</i>
     * -stripped string, while the readers here index the once-stripped one. On a <b>stacked</b>
     * tail ({@code 2012-06-15ZZ}, {@code 2012.000ZZ}, {@code 2012-06-15+01:00+01:00}) the two
     * disagree. Asking "can the core be decoded exactly as written?" first is what makes every
     * downstream read safe — for the bound path (which used to render {@code 2012Z-12-31T23:59:59}
     * or throw), for the determinacy verdict (which used to claim a determinate calendar day for a
     * value with no hull) and for the <b>comparison</b> fast path (which used to answer
     * {@code "2012-06-15ZZ" < "2012-06-16ZZ"} &rarr; {@code true} for two values with no hull at
     * all) alike.
     * </p>
     *
     * <p>
     * &#9873;&#9873; <b>The third caller, and the one that moves findings ({@code Fix #229}).</b>
     * {@link IsoDateComparison#fires} used to open with the same shape — {@code core} gated by
     * {@link CalendarDates#isCompleteDate}, no readability guard — and its fast path then compared
     * the <i>raw</i> operands, so two undecodable-but-twice-strippable values got a verdict there.
     * Found by the {@code Fix #226} review and left open on purpose, because unlike
     * {@link #isDetermined} (shielded by {@code DateExtreme.add}'s {@code null}-bound return) that
     * one <b>does</b> move leaf verdicts and so needed its own authorisation. It has it:
     * {@code plans/done/PLAN-isodatecomparison-readable-core.md}. Measured differentially over the
     * whole {@code IsoDateCorpus} <b>pair</b> space, the close moves <b>2 565</b> ordered pairs /
     * <b>7 695</b> verdicts, <b>every one of them {@code true} &rarr; {@code false}</b> and every
     * one of them with at least one operand {@link CalendarDates#isValidDate} already rejects.
     * {@code IsoDateComparisonReadableCoreTest} asserts the invariant that keeps it closed.
     * </p>
     *
     * <p>
     * &#9888;&#9888; <b>Say exactly what is closed, and no more.</b> What the three readability
     * fixes close is the <b>once-vs-twice-strip readability</b> disagreement: no caller in this
     * package now reads a core its own {@link #core} cannot decode. The <i>second</i> family that
     * used to live one layer down — {@link IsoDateComparison#fires}'s fast path handed the
     * <b>raw</b> operands to {@link ScalarSemantics#compareIso}, whose normalisation differs from
     * {@link #core}'s (no trim, no fractional-second strip, a <i>length</i>-bucket precision tier),
     * measured at <b>260</b> ordered <i>valid</i>/<i>valid</i> readable-core pairs / 1 040 verdicts
     * (e.g. {@code "2012-06-15.000" < "2012-06-15T10:30:45"} was {@code true} because
     * {@code detectIsoPrecision} called the first hour-precision and {@code '.' < 'T'}) — was
     * closed by {@code Fix #250}, which hands the <b>cores</b> to {@code compareIso} on the owner's
     * 2026-08-13 ruling. &#9888; Even so, <b>do not read this as the package having a single date
     * normalisation</b>: {@code compareIso} itself still neither trims nor strips fractional
     * seconds, and any <i>new</i> caller that passes it raw text re-enters the same trap; inside
     * this package it is now reached only with cores.
     * </p>
     *
     * <p>
     * &#9873; The {@code isMaskedDate} disjunct changes no verdict on <b>any</b> of the three paths
     * and is kept for <b>intent</b> — see {@link #halfBound}'s javadoc for the containment
     * argument, and &#9888; <b>do not write a test claiming to catch its removal</b>. A masked core
     * can never be {@link ScalarSemantics#isCompleteDate} either: both predicates reduce their
     * argument the same way ({@code stripFractionalSeconds(stripTimezone(·))}) before matching, and
     * after that reduction a masked value is 7–9 characters while completeness demands 10/16/19 —
     * disjoint. &#9888; The <i>core</i> itself may be longer ({@code isMaskedDate("2012-06--Z")} is
     * {@code true}); it is the reduced form the lengths describe. So the disjunct is a no-op for
     * {@link #isDetermined} — and, by the identical argument, for {@link IsoDateComparison#fires}'s
     * fast path, which gates on the same {@link CalendarDates#isCompleteDate} — for a second,
     * independent reason.
     * </p>
     *
     * <p>
     * &#9873; It is a <b>guard, not a route</b>: every caller's arms are "yield the unpositionable
     * / indeterminate answer" or "proceed", never "branch A instead of branch B", so it cannot
     * reintroduce the {@code Fix #209} hazard of a validator's verdict deciding a dispatch.
     * Widening {@link ScalarSemantics#isoComponents} can only admit <i>more</i> values.
     * </p>
     */
    static boolean isReadableCore(String core)
    {
        return ScalarSemantics.isMaskedDate(core) || ScalarSemantics.isoComponents(core) != null;
    }


    /**
     * The earliest instant {@code s} could denote, or {@code null} when it cannot be positioned.
     *
     * <p>
     * Rendered as {@code yyyy-MM-ddTHH:mm:ss} so that values of differing precision are directly
     * string-comparable.
     * </p>
     */
    public static @Nullable String lower(@Nullable String s)
    {
        return bound(s, false);
    }


    /** The latest instant {@code s} could denote, or {@code null} when it cannot be positioned. */
    public static @Nullable String upper(@Nullable String s)
    {
        return bound(s, true);
    }

    /**
     * One value's hull and determinacy, read from <b>one</b> {@link #core} computation
     * ({@code PLAN-date-extreme-precision-tie} T10) — what {@link #lower}, {@link #upper} and
     * {@link #isDetermined} answer for the same value, each of which recomputes the core (trim, the
     * offset normalisation, the fraction strip).
     *
     * @param lower
     *            the earliest instant the value could denote ({@link #lower})
     * @param upper
     *            the latest instant the value could denote ({@link #upper})
     * @param determined
     *            {@link #isDetermined}
     */
    public record Hull(String lower, String upper, boolean determined)
    {
    }

    /**
     * {@link #lower}, {@link #upper} and {@link #isDetermined} of {@code s} in one pass over its
     * core — the date extremes' per-candidate read ({@code Extremes.DateExtreme}), which needs both
     * bounds of a determined candidate to break a tie.
     *
     * <p>
     * &#9873; The two bounds are {@code null} together or not at all (an interval: D7; a scalar:
     * both read the one core through the one readability guard and the one calendar check — a
     * masked hull fills its unknown component with a value every month / year holds), so one
     * {@code null} answer covers "unpositionable". {@code IsoDateBoundsTest} pins the agreement
     * with the three single-purpose methods over the shape set.
     * </p>
     *
     * @param s
     *            the raw value
     * @return the hull and determinacy, or {@code null} when {@code s} cannot be positioned
     */
    public static @Nullable Hull hullOf(@Nullable String s)
    {
        if (s != null && s.indexOf(SOLIDUS) >= 0)
        {
            // An interval is never determined (D5); its bounds keep their own (D1 / D3 / D7) path,
            // a duration half included (DI-1).
            String lo = bound(s, false);
            String hi = bound(s, true);
            return lo == null || hi == null ? null : new Hull(lo, hi, false);
        }
        String core = core(s);
        if (core == null || !isReadableCore(core))
        {
            return null;
        }
        if (ScalarSemantics.isMaskedDate(core))
        {
            // masked: never a complete date (isReadableCore's javadoc: disjoint lengths); a masked
            // time of a complete day is determined (MB5) — the one predicate isDetermined asks
            String trimmed = Objects.requireNonNull(s).trim(); // core != null proves s != null
            String lo = maskedHalfBound(trimmed, core, false);
            String hi = maskedHalfBound(trimmed, core, true);
            return lo == null || hi == null ? null : new Hull(lo, hi, isDeterminedCore(core));
        }
        if (!CalendarDates.isValidDate(core))
        {
            return null;
        }
        String trimmed = Objects.requireNonNull(s).trim(); // core != null proves s != null
        int subHour = subHourOffsetAt(trimmed);
        if (subHour >= 0)
        {
            // EB1 (R1 HIGH): the whole local hour, both ends shifted — determined like any hour
            // (its core is a complete minute, so isDeterminedCore agrees; see shiftedHourBound)
            return new Hull(shiftedHourBound(trimmed, subHour, false),
                    shiftedHourBound(trimmed, subHour, true), true);
        }
        int precision = ScalarSemantics.detectIsoPrecision(core);
        // isDetermined(s) == isValidDate(core) && isDeterminedCore(core) for a non-interval; the
        // first conjunct holds here
        return new Hull(truncatedAt(core, precision, false), truncatedAt(core, precision, true),
                isDeterminedCore(core));
    }


    /**
     * EB1, corrected at the J-a fold (R1 HIGH): the index at which {@code trimmed}'s offset starts
     * when the value is an <b>hour-precision local time with a sub-hour offset</b> —
     * {@code yyyy-MM-ddTHH} followed by an in-range {@code ±HH:MM} / {@code ±HHMM} whose minutes
     * are not {@code 00} ({@code 2003-12-15T08+05:30}) — else {@code -1}.
     *
     * <p>
     * &#9873; <b>Why this shape, and only this shape, needs its own hull.</b> {@link #core} renders
     * the value in UTC through {@link ScalarSemantics#normalizeToUtc}, which keeps the minute the
     * offset introduces ({@code 2003-12-15T02:30}, tier 16 — rendering it at the hour tier put the
     * hull 30 minutes early, the original EB1 defect). But a hull derived from <i>that</i> core by
     * precision is the one <b>minute</b> {@code [02:30:00, 02:30:59]}, when the value denotes the
     * whole local hour 08:00–08:59, i.e. {@code [02:30:00, 03:29:59]} UTC. Every other tier is
     * unaffected: a whole-hour offset keeps the hour tier (the shifted hour <i>is</i> the hull),
     * and from the minute tier down the offset introduces no component the core did not already
     * carry. So the hull is built in <b>local</b> time and both ends are shifted
     * ({@link #shiftedHourBound}), which is what "apply the offset instant-preserving before
     * bounding" (invariant 2) means for a value whose tier the offset refines.
     * </p>
     *
     * <p>
     * &#9873; The same shape is kept <b>off {@link IsoDateComparison}'s complete fast path</b>
     * ({@code Side}): its core passes {@link CalendarDates#isCompleteDate} (a minute), yet it is
     * sixty candidates at that precision, not a point — the fast path answered {@code < 03:00} and
     * {@code == 02:30} {@code true} for it. {@link ScalarSemantics#compareIso} itself is untouched:
     * it is the string operators' truncate-to-common-precision policy, and it sees the UTC core as
     * before.
     * </p>
     *
     * <p>
     * &#9873; <b>Determinacy is unchanged</b>: one hour, PI-Q4 (ii). The reviewer's case
     * {@code 2003-12-15T00+00:30} renders into two UTC calendar days ({@code [2003-12-14T23:30:00,
     * 2003-12-15T00:29:59]}) and is determined all the same — determinacy is the width of the hull,
     * not the UTC day it lands in; a complete {@code …T00:10:00+00:30} crosses the same midnight
     * and is a determined point. {@link #isDetermined} agrees by construction: the core is a
     * complete minute.
     * </p>
     *
     * <p>
     * A fraction on the hour ({@code …T08.5+05:30}) <b>is</b> the shape (J-a fold 2): the engine
     * truncates a fractional time component for every reader, so its head is read without the
     * fraction ({@link #localHour}) and the value bounds as the whole local hour 08, exactly as
     * {@code …T08+05:30} does. A fraction on a minute or a second is not: from the minute tier down
     * the offset refines nothing.
     * </p>
     *
     * <p>
     * Cheap on the per-cell path: {@link ScalarSemantics#offsetStart} is a handful of character
     * tests, and the head is cut only when the offset starts at index {@value #HOUR_PRECISION} or a
     * fraction opens there — the only two ways the head can be an hour; a minute or a second beside
     * a sub-hour offset ({@code …T10:30+05:30}) is answered by those two character tests, with no
     * substring.
     * </p>
     */
    static int subHourOffsetAt(String trimmed)
    {
        if (trimmed.length() < HOUR_PRECISION + 5)
        {
            return -1; // shorter than yyyy-MM-ddTHH±HHMM: not the shape, and no scan needed
        }
        int at = ScalarSemantics.offsetStart(trimmed);
        if (at < HOUR_PRECISION || trimmed.charAt(at) == 'Z')
        {
            return -1;
        }
        int len = trimmed.length();
        if (trimmed.charAt(len - 2) == '0' && trimmed.charAt(len - 1) == '0')
        {
            return -1; // a whole-hour offset: the shifted hour is the hull already
        }
        if (at != HOUR_PRECISION && trimmed.charAt(HOUR_PRECISION) != '.')
        {
            // J-a fold 3 (LOW, perf): neither an offset right after the hour nor a fraction on it —
            // a minute or a second, whose head can never be the hour; no substring for it
            return -1;
        }
        // J-a fold 2 (LOW): a fractional hour ("…T08.5+05:30") IS the hour — the engine truncates
        // the fraction for every reader — so the head is read without it (localHour)
        String head = localHour(trimmed, at);
        return head.length() == HOUR_PRECISION && isHourPrecision(head) ? at : -1;
    }


    /** The local head of the value before its offset at {@code at}, a fractional hour truncated. */
    private static String localHour(String trimmed, int at)
    {
        return ScalarSemantics.stripFractionalSeconds(trimmed.substring(0, at));
    }


    /**
     * The bound of an hour-precision value with a sub-hour offset ({@link #subHourOffsetAt}): the
     * local hour's first ({@code :00:00}) or last ({@code :59:59}) second, shifted to UTC by
     * {@link ScalarSemantics#normalizeToUtc} — the one offset arithmetic, applied to a complete
     * local instant so it renders at second precision like every other bound.
     */
    private static String shiftedHourBound(String trimmed, int at, boolean high)
    {
        String local = localHour(trimmed, at) + (high ? ":59:59" : ":00:00")
                + trimmed.substring(at);
        return ScalarSemantics.normalizeToUtc(local);
    }


    /**
     * Invariant 2 — apply any offset instant-preserving BEFORE deriving the hull, reusing the
     * existing helper rather than re-implementing offset arithmetic. Returns {@code null} for a
     * blank input, one led by a blank (any char up to U+0020), or one whose offset cannot be
     * applied. A leading blank is not part of an ISO 8601 shape (GS4 (b), owner 2026-10-25: "a
     * leading blank stays non-numeric" — a numeric-parse ruling, applied to the date shapes by
     * precedent, coordinator 2026-11-16), so {@code lower(" 2003-12-15")} is missing like
     * {@code year(" 2003-12-15")}; trailing blanks are dropped by {@link String#trim()}'s set, as
     * before, and as a loaded string arrives right-trimmed anyway.
     *
     * <p>
     * Package-private rather than private so {@link IsoDateComparison} can classify an operand
     * against the <b>same</b> normalisation the bounds are derived from — the alternative was a
     * second copy of this two-call composition, which is exactly the drift this class exists to
     * avoid.
     * </p>
     */
    static @Nullable String core(@Nullable String s)
    {
        if (s == null)
        {
            return null;
        }
        // a leading blank (any char <= U+0020) is no shape; a trailing one is stripped by trim()'s
        // own set, exactly as before round 3 and as every raw-text reader of this value
        // (subHourOffsetAt, maskedHalfBound, maskedPrecision) strips it (RV-PF3 MED-1)
        if (s.isEmpty() || s.charAt(0) <= ' ')
        {
            return null;
        }
        String trimmed = s.trim();
        return ScalarSemantics.stripFractionalSeconds(ScalarSemantics.normalizeToUtc(trimmed));
    }


    /**
     * The two components of an ISO interval of uncertainty, or {@code null} when {@code s} is not
     * one. Package-private so {@link IsoDateComparison} can derive an interval's precision from its
     * halves (D4) instead of from the whole string's length.
     *
     * <p>
     * &#9888; <b>Deliberately NOT clamped.</b> {@link #lower} / {@link #upper} take the min/max
     * across both halves (D3) so {@code lower <= upper} holds by construction — which makes an
     * inverted interval <i>unobservable</i> through the public bounds. {@link #intervalInverted}
     * therefore reads THIS, not the public bounds; if it read the public ones it could never fire.
     * See {@code PLAN-iso-interval-of-uncertainty.md} &sect;3.
     * </p>
     */
    static String @Nullable [] intervalHalves(@Nullable String s)
    {
        // GS4 (b) for the interval as a whole, as core applies it per half: a value led by a
        // blank is no shape (a half led by one is refused by core) — RV-PF3 LOW-1
        if (s == null || s.isEmpty() || s.charAt(0) <= ' ')
        {
            return null;
        }
        String t = s.trim();
        int cut = t.indexOf(SOLIDUS);
        if (cut < 0)
        {
            return null;
        }
        String left = t.substring(0, cut);
        String right = t.substring(cut + 1);
        // D6 — SDTMIG defines exactly two components; a third is a shape no standard describes.
        // D8 — an empty half anchors nothing.
        if (right.indexOf(SOLIDUS) >= 0 || left.isEmpty() || right.isEmpty())
        {
            return null;
        }
        return new String[]
        {
                left, right
        };
    }


    /**
     * &#9873; SDTMIG &sect;4.4.2 — {@code true} iff {@code s} is an interval of uncertainty whose
     * start is <b>definitely</b> after its end, i.e. no completion of either half is consistent
     * with the other.
     *
     * <p>
     * Conservative by construction: the test is {@code lower(start) > upper(end)}, so a coarser end
     * that could still contain the start does not fire. {@code 2003-12-15/2003-12} is satisfiable
     * (Dec 15 lies inside December) and answers {@code false}; {@code 2003-12/2003-11-15} answers
     * {@code true}. Equal endpoints are a degenerate point, not an error, and an unpositionable
     * half is not <i>definitely</i> anything.
     * </p>
     *
     * <p>
     * Reads the <b>raw per-half</b> bounds — see {@link #intervalHalves}. This is the
     * <b>instant</b> reading, and it is what {@link #bound} uses to decide whether the D1 hull is
     * safe. &#9888; It is <b>not</b> what {@code not is_valid_date} reports on — see
     * {@link #intervalDefinitelyInverted}.
     * </p>
     */
    static boolean intervalInverted(@Nullable String s)
    {
        String @Nullable [] halves = intervalHalves(s);
        if (halves == null || isDurationHalf(halves[0]) || isDurationHalf(halves[1]))
        {
            // DI-7: a non-negative duration cannot run backwards — the duration half fixes the
            // other end on the right side of the date half (and has no bound of its own to compare)
            return false;
        }
        String lo = halfBound(halves[0], false);
        String hi = halfBound(halves[1], true);
        return lo != null && hi != null && lo.compareTo(hi) > 0;
    }


    /**
     * The predicate {@link CalendarDates#isValidDate} reports on (D9 / EC-73): {@code true} iff the
     * interval runs backwards under <b>both</b> readings — as instants <i>and</i> as written.
     *
     * <p>
     * &#9888;&#9888; <b>Why the second conjunct exists.</b> {@link #intervalInverted} normalises
     * through {@link ScalarSemantics#normalizeToUtc}, which <i>assumes an offset-less value is
     * already UTC</i>. That convention is fine for <b>comparing</b> two cells, and the engine uses
     * it everywhere. It is not fine as the sole basis for <b>reporting a conformance violation on
     * one cell</b>: when only one half carries an offset, it is the convention rather than the data
     * that makes the pair backwards. {@code 2012-06-15T10/2012-06-15T10+01:00} has two halves whose
     * text is identical bar the offset, and a sponsor who omitted the offset on one side would get
     * a false {@code not is_valid_date} from FDA-SD0003 (<code>*DTC</code> &times; Domains ALL) —
     * the exact failure the design exists to avoid.
     * </p>
     *
     * <p>
     * &#9873; A verdict needs certainty; a comparison does not. Requiring both readings keeps the
     * <i>"fires only when no completion is consistent"</i> promise honest, and it is strictly a
     * <b>narrowing</b>: it can only remove reports, never add one. Symmetric offsets shift both
     * halves equally, so a genuinely backwards interval still fires under either reading.
     * </p>
     */
    static boolean intervalDefinitelyInverted(@Nullable String s)
    {
        String @Nullable [] halves = intervalHalves(s);
        if (halves == null || !intervalInverted(s))
        {
            return false;
        }
        return intervalInverted(ScalarSemantics.stripTimezone(halves[0]) + SOLIDUS
                + ScalarSemantics.stripTimezone(halves[1]));
    }


    private static @Nullable String bound(@Nullable String s, boolean high)
    {
        if (s != null && s.indexOf(SOLIDUS) >= 0)
        {
            // The interval arm. Note it also swallows the shapes intervalHalves REJECTS (a/b/c,
            // an empty half): those get null bounds here rather than falling through to the
            // scalar path, which — measured pre-Fix-#212 — handed detectIsoPrecision a string it
            // cannot read and threw a DateTimeException out of the evaluator. Since Fix #220 the
            // scalar path's own readability guard would also refuse them, so this is now
            // defence in depth; it stays because D6/D8 are a deliberate SHAPE verdict of this
            // class ("exactly two components"), not a consequence of what halfBound can decode.
            String @Nullable [] halves = intervalHalves(s);
            return halves == null ? null : intervalBound(halves, high);
        }
        return halfBound(s, high);
    }


    /**
     * <b>D1</b> — the hull an interval actually denotes: the earliest its <i>start</i> could be and
     * the latest its <i>end</i> could be. <b>D3</b> — but never an inverted hull: when the data
     * runs backwards the min/max across both halves is used instead, so {@code lower <= upper}
     * holds by construction and no consumer can be handed one.
     *
     * <p>
     * &#9873; Taking min/max <i>unconditionally</i> would satisfy D3 but break D1: for the
     * satisfiable {@code 2003-12-15/2003-12} it answers {@code 2003-12-01}, when the earliest the
     * value can denote is {@code 2003-12-15}. That is invisible to {@link IsoDateComparison#fires}
     * (a wider hull can only make a leaf under-fire) but wrong for {@link IsoDateComparison#bound},
     * which backs the {@code earliest_possible} / {@code latest_possible} <b>value</b> builtins and
     * is read by rule authors.
     * </p>
     *
     * <p>
     * D7: if <i>any</i> half-bound is unpositionable both public bounds are {@code null}, because
     * {@link IsoDateComparison#fires} discards the pair on a single null anyway — half an answer
     * buys nothing and misleads. A duration half is not unpositionable: it is the arithmetic that
     * computes the other component ({@link #durationIntervalBound}); D7 then applies to the date
     * half and to the computed bound alike.
     * </p>
     */
    private static @Nullable String intervalBound(String[] halves, boolean high)
    {
        boolean leftDuration = isDurationHalf(halves[0]);
        boolean rightDuration = isDurationHalf(halves[1]);
        if (leftDuration || rightDuration)
        {
            return leftDuration && rightDuration ? null
                    : durationIntervalBound(halves, leftDuration, high);
        }
        String loLeft = halfBound(halves[0], false);
        String hiLeft = halfBound(halves[0], true);
        String loRight = halfBound(halves[1], false);
        String hiRight = halfBound(halves[1], true);
        if (loLeft == null || hiLeft == null || loRight == null || hiRight == null)
        {
            return null;
        }
        // Plain compareTo: every bound is rendered at second precision by construction.
        if (loLeft.compareTo(hiRight) <= 0)
        {
            return high ? hiRight : loLeft; // D1 — and lower <= upper follows from the test above.
        }
        // D3 — the data runs backwards; widen to the union so the hull is still well-formed.
        if (high)
        {
            return hiLeft.compareTo(hiRight) >= 0 ? hiLeft : hiRight;
        }
        return loLeft.compareTo(loRight) <= 0 ? loLeft : loRight;
    }


    /**
     * Whether an interval half is written as a duration — the one-character test that keeps the
     * date / date path free of the duration parser (a date half never starts with {@code P}); the
     * text is then read by {@link ScalarSemantics#parseDuration}, so {@code PT2h} or {@code P} is a
     * duration half that does not parse, and a signed {@code -P1D} is no duration half at all —
     * both unpositionable (DI-11).
     */
    static boolean isDurationHalf(String half)
    {
        return !half.isEmpty() && half.charAt(0) == 'P';
    }


    /**
     * DI-1 — one bound of an interval with exactly one duration half:
     * {@code [lower(start), upper(start) + d]} for {@code start/duration} and
     * {@code [lower(end) − d, upper(end)]} for {@code duration/end}, the duration added by
     * {@link IsoDurationBounds#farthest} (its longest reading — D1 reads the earliest start and the
     * latest end). Both bounds are computed for either answer, so they are {@code null} together:
     * an unsigned duration the parser rejects, an unpositionable date half (no year: DI-2, D26) or
     * a computed bound outside 0000–9999 (DI-5) gives {@code null} on both (D7).
     */
    private static @Nullable String durationIntervalBound(String[] halves, boolean leftDuration,
            boolean high)
    {
        ScalarSemantics.IsoDuration d = ScalarSemantics
                .parseDuration(leftDuration ? halves[0] : halves[1], false);
        String date = leftDuration ? halves[1] : halves[0];
        String lo = halfBound(date, false);
        String hi = halfBound(date, true);
        if (d == null || lo == null || hi == null)
        {
            return null;
        }
        // start/duration moves the start's latest instant forward, duration/end the end's earliest
        // instant back; the anchor's other bound is the hull's other end
        String moved = leftDuration ? IsoDurationBounds.farthest(date, lo, d, false)
                : IsoDurationBounds.farthest(date, hi, d, true);
        if (moved == null)
        {
            return null;
        }
        if (leftDuration)
        {
            return high ? hi : moved;
        }
        return high ? moved : lo;
    }


    /**
     * The bound of a single solidus-free value — the whole of the pre-Fix-#212 {@code bound()},
     * extracted so each half of an interval is normalised <b>independently</b> (D2), plus
     * ({@code Fix #220}) the <b>readability</b> guard that used to sit on the interval arm alone —
     * {@link #isReadableCore}, which {@code Fix #226} extracted so {@link #isDetermined} asks the
     * identical question. It is therefore both the scalar path and the interval arm's per-half
     * worker — and, package-private since {@code PLAN-corej-iso-forms-date-portion} (DP-C8),
     * {@link IsoDatePortion}'s worker for the end half of a {@code duration/end} value.
     *
     * <p>
     * &#9888;&#9888; <b>Why the guard is here.</b> {@link #truncatedBound} gates on
     * {@link CalendarDates#isValidDate}, which <i>normalises its own argument</i>, and then reads
     * {@code core} itself with {@link ScalarSemantics#detectIsoPrecision} and fixed substrings.
     * {@link #core} strips only ONE decoration, so for a <b>stacked</b> tail ({@code 2012.000ZZ},
     * {@code 2012Z+01:00}) the two disagree — the validator judges a further-normalised string
     * while the reader indexes the raw one. Measured over {@code IsoDateCorpus} immediately before
     * {@code Fix #220}: <b>25</b> solidus-free inputs rendered a string that is not a date
     * ({@code 2012Z-12-31T23:59:59}, {@code 2012-06Z-01T00:00:00}) and one of them
     * ({@code 2012.000ZZ}) threw {@code YearMonth.of(2012, 0)} out of the evaluator. Asking whether
     * the core is readable at all closes both classes; the ids are enumerated in
     * {@code IsoDateBoundsDispatchTest.MovedByFix220}.
     * </p>
     *
     * <p>
     * &#9888;&#9888; <b>And a third class that neither number counts.</b> Five further inputs
     * ({@code 2012-06-15T10:30:45ZZ} and its four siblings) came out of {@link #truncatedBound}'s
     * {@code default} arm — {@code core.substring(0, 19)} — as the perfectly well-formed
     * {@code 2012-06-15T10:30:45}, with the unread residue silently <b>discarded</b>. A census of
     * "is the output a date" cannot find those, which is why the moved set is <b>30</b> and not 25.
     * They are the reason this guard is a <i>precondition</i> on the input rather than a sanity
     * check on the output.
     * </p>
     *
     * <p>
     * &#9873; This is the same defect {@code Fix #209} removed from {@link CalendarDates} — gate
     * with a normalising validator, then read at fixed offsets — which had survived one class over.
     * {@code Fix #212} wrote the guard for the interval arm and its javadoc recorded that the
     * scalar path still lacked it; {@code Fix #220} moved it here, after which both paths are
     * immune by construction and the interval arm needs no wrapper of its own. {@code Fix #226}
     * then found the <i>same</i> defect one method over — {@link #isDetermined} gates on
     * {@link CalendarDates#isCompleteDate}, which strips again too — and closed it by
     * <b>sharing</b> this guard rather than copying it; {@code Fix #229} closed the third and last
     * instance, {@link IsoDateComparison#fires}'s fast path, the same way. See
     * {@link #isReadableCore}.
     * </p>
     *
     * <p>
     * &#9873; It is a <b>guard, not a route</b> — see {@link #isReadableCore}, which also carries
     * the "widening {@link ScalarSemantics#isoComponents} can only admit more values" argument.
     * </p>
     *
     * <p>
     * &#9888; <b>The {@code isMaskedDate} disjunct changes no verdict, and is kept for intent
     * only.</b> {@code isMaskedDate} strips a trailing decoration before matching its shapes and
     * {@code isoComponents} deliberately does not, so 35 corpus inputs ({@code 2012-06--ZZ},
     * {@code 2012---15Z+01:00}, &hellip;) are masked-shaped yet undecodable exactly as written —
     * the disjunct is what lets those through the guard. It is <b>provably</b> a no-op all the
     * same: {@link #maskedBound}'s anchored patterns can only answer for an <i>undecorated</i>
     * masked core, which {@code isoComponents} already decodes, so all 35 reach {@code null} either
     * way. &#9888;&#9888; <b>Do not describe it as load-bearing and do not write a test claiming to
     * catch its removal</b> — none can exist while that containment holds. It is kept so the guard
     * reads as a <i>readability</i> test rather than as a second, weaker copy of the shape
     * dispatch, and so that widening the masked family cannot make it start rejecting.
     * </p>
     *
     * <p>
     * &#9888; It belongs here and <b>not</b> inside {@link #truncatedBound}: that method is
     * package-private precisely so a test can call the branch the dispatch did <i>not</i> take
     * ({@code IsoDateBoundsDispatchTest.Disjoint}), and guarding it there would silence the hazard
     * those tests exist to demonstrate. The two placements are otherwise indistinguishable through
     * the public API, because the masked branch is only ever reached when
     * {@code isMaskedDate(core)} — which the guard admits unconditionally.
     * </p>
     */
    static @Nullable String halfBound(@Nullable String s, boolean high)
    {
        String core = core(s);
        if (core == null || !isReadableCore(core))
        {
            return null;
        }
        // ⚠ Dispatch on the value's SHAPE, and only on its shape. This used to run truncatedBound
        // first and treat its null as "not right-truncated, try the masks" — which was true only
        // because CalendarDates.isValidDate rejects every masked form. That made a validator's
        // verdict load-bearing for routing: the moment isValidDate accepts masked forms
        // (PLAN-is-partial-date-masked-forms.md Phase 3) the fallback stops being reached and
        // 2012-06-- would be bounded as a right-truncated value — detectIsoPrecision reads it as
        // month precision (length 9 → tier 7) and would emit the nonsense "2012-06---01T00:00:00".
        // Asking isMaskedDate up front makes the two branches disjoint by construction, so
        // widening the validator cannot reroute anything.
        String trimmed = Objects.requireNonNull(s).trim(); // core != null proves s != null
        if (ScalarSemantics.isMaskedDate(core))
        {
            return maskedHalfBound(trimmed, core, high);
        }
        // EB1 (R1 HIGH): an hour whose offset refines its tier is bounded in local time, both
        // ends shifted — see subHourOffsetAt. The raw value is asked, not the core: the core has
        // already lost the hour tier.
        int subHour = subHourOffsetAt(trimmed);
        return subHour >= 0 ? shiftedHourBound(trimmed, subHour, high) : truncatedBound(core, high);
    }


    /**
     * Right-truncated (or complete) values: {@code 2012}, {@code 2012-06}, {@code 2012-06-15},
     * {@code …Thh}, {@code …Thh:mm}, {@code …Thh:mm:ss}.
     *
     * <p>
     * &#9888; Only ever reached for a value {@link ScalarSemantics#isMaskedDate} rejects — see
     * {@link #bound}. Package-private so a test can pin that routing by calling both branches
     * directly instead of inferring it from the public result.
     * </p>
     */
    static @Nullable String truncatedBound(String core, boolean high)
    {
        if (!CalendarDates.isValidDate(core))
        {
            return null;
        }
        return truncatedAt(core, ScalarSemantics.detectIsoPrecision(core), high);
    }


    /** {@link #truncatedBound} after its calendar check, at the core's detected precision. */
    private static String truncatedAt(String core, int precision, boolean high)
    {
        return switch (precision)
        {
        case 4 -> core + (high ? "-12-31" + HIGH_TIME : "-01-01" + LOW_TIME);
        case 7 -> core + (high ? "-" + lastDayOfMonth(core) + HIGH_TIME : "-01" + LOW_TIME);
        case 10 -> core + (high ? HIGH_TIME : LOW_TIME);
        case 13 -> core + (high ? ":59:59" : ":00:00");
        case 16 -> core + (high ? ":59" : ":00");
        // Second precision or finer — already a point (fractional seconds were stripped).
        default -> core.substring(0, Math.min(core.length(), 19));
        };
    }


    /**
     * SDTM masked forms — the branch {@link #bound} routes every
     * {@link ScalarSemantics#isMaskedDate} value to, whatever the calendar validator makes of it.
     *
     * <p>
     * A <b>year</b>-masked value ({@code ----06-15}, {@code --06-15}) is unpositionable and yields
     * {@code null}: nothing anchors it on the calendar, so its hull is unbounded (EC-46 OQ6). So is
     * any shape not matched here — junk is unpositionable, which is the safe verdict.
     * </p>
     *
     * <p>
     * &#9873; <b>The omitted-component shapes</b> {@code isMaskedDate} also accepts since
     * {@code PLAN-invalid-date-iso-forms} IV2 ({@code 2003-12-15T-:15}, {@code 2003-12-15T13:-:17},
     * {@code 2003---15T07:15}, {@code 2003----T07}, …) are bounded by their decoded components
     * since {@code PLAN-iso-masked-date-bounds} MB1 ({@link #componentBound}): every unknown
     * component at its extreme, exactly as {@link #hull} fills a masked month or day. A shape with
     * no year ({@code -----T07:15}, {@code --12-15T07:15}, {@code ----15}) stays {@code null}
     * (MB2). The dispatch — not a validator's verdict — is still what keeps them out of
     * {@link #truncatedBound}, which would append a suffix by length and return the non-date
     * {@code 2003-12-15T-:15:00:00} (review H1 of {@code PLAN-invalid-date-iso-forms}).
     * </p>
     *
     * <p>
     * &#9873; {@link #DAY_MASKED} and {@link #MONTH_MASKED} answer first and are unchanged, so the
     * SDTM masked dates keep their pre-plan hull by construction; the component arm is reached only
     * by a shape they reject, all of which answered {@code null} before. It decodes the core <b>as
     * written</b> ({@link ScalarSemantics#isoComponents} does not re-strip), so a doubly-decorated
     * masked value ({@code 2003-12-15T-:15ZZ}) keeps its {@code null}.
     * </p>
     */
    static @Nullable String maskedBound(String core, boolean high)
    {
        Matcher day = DAY_MASKED.matcher(core);
        if (day.matches())
        {
            return hull(day.group(1), day.group(2), null, high);
        }
        Matcher month = MONTH_MASKED.matcher(core);
        if (month.matches())
        {
            return hull(month.group(1), null, month.group(2), high);
        }
        if (!ScalarSemantics.isMaskedDate(core))
        {
            return null; // a right truncation decodes too; it is truncatedBound's (the dispatch
                         // pin)
        }
        IsoDateComponents c = ScalarSemantics.isoComponents(core);
        return c == null ? null : componentBound(c, high);
    }


    /**
     * MB1 — the extreme candidate of a decoded masked layout: each unknown component at its minimum
     * ({@code high == false}) or maximum, the day's maximum the last day of the month it lands in;
     * {@code null} without a year (MB2) or for a calendar-impossible value. The candidates' order
     * is lexicographic by component and every unknown component ranges independently, so these two
     * completions are the earliest and the latest candidate — a masked month with a known day takes
     * January / December, which hold every day 1..31.
     */
    private static @Nullable String componentBound(IsoDateComponents c, boolean high)
    {
        int absent = IsoDateComponents.ABSENT;
        if (c.year() == absent)
        {
            return null;
        }
        int month = c.month() != absent ? c.month() : high ? 12 : 1;
        int hour = c.hour() != absent ? c.hour() : high ? 23 : 0;
        int minute = c.minute() != absent ? c.minute() : high ? 59 : 0;
        int second = c.second() != absent ? c.second() : high ? 59 : 0;
        if (month < 1 || month > 12 || hour > 23 || minute > 59 || second > 59)
        {
            return null;
        }
        int day = c.day() != absent ? c.day()
                : high ? YearMonth.of(c.year(), month).lengthOfMonth() : 1;
        if (!CalendarDates.isValidIsoDate(c.year(), month, day))
        {
            return null; // leap-aware; rejects 2003-02-30T-:15
        }
        return four(c.year()) + '-' + two(month) + '-' + two(day) + 'T' + two(hour) + ':'
                + two(minute) + ':' + two(second);
    }


    /**
     * MB3 — a masked bound in UTC: {@link #maskedBound} of the core, and for a masked <b>time</b>
     * the raw value's offset applied to it — both ends shifted, the EB1 rule, since a translation
     * maps the earliest / latest local candidate onto the earliest / latest instant. A date-only
     * masked value ignores an offset as every date-only value does ({@link #truncatedBound} of a
     * core {@code normalizeToUtc} left at its date). The offset is the raw value's own: the core
     * has lost it, because {@code normalizeToUtc} cannot parse a placeholder and strips it.
     */
    static @Nullable String maskedHalfBound(String trimmed, String core, boolean high)
    {
        String local = maskedBound(core, high);
        if (local == null || core.indexOf('T') < 0)
        {
            return local;
        }
        int at = ScalarSemantics.offsetStart(trimmed);
        if (at < 0)
        {
            return local;
        }
        String offset = trimmed.substring(at);
        String shifted = ScalarSemantics.normalizeToUtc(local + offset);
        // L-E18 review H1: a shift across year 9999 / 0000 renders "+10000-…" / "-0001-…", no
        // bound a reader can parse. The complete twin of such a value has no hull (core() fails its
        // readability guard), so neither has this one — and BOTH ends answer null, decided
        // together, so lower and upper stay null together.
        String other = ScalarSemantics
                .normalizeToUtc(Objects.requireNonNull(maskedBound(core, !high)) + offset);
        return isFourDigitYearBound(shifted) && isFourDigitYearBound(other) ? shifted : null;
    }


    /** A bound {@code yyyy-MM-ddTHH:mm:ss} with a four-digit year, as every reader parses it. */
    private static boolean isFourDigitYearBound(String bound)
    {
        return bound.length() == 19 && bound.charAt(0) >= '0' && bound.charAt(0) <= '9'
                && bound.charAt(4) == '-';
    }


    /**
     * MB4 — the precision tier of a masked value: its <b>finest present component</b> ({@code 4}
     * year … {@code 19} second), an hour with a sub-hour offset at the minute (the EB1 rendering of
     * {@code normalizeToUtc}); {@code -1} when {@code core} is not a decodable masked layout. The
     * length bucket {@link ScalarSemantics#detectIsoPrecision} equals the finest present component
     * only for a right truncation ({@code 2003-12-15T-:15} is 15 characters, the hour bucket, and
     * carries a minute); on every SDTM masked date the two agree once floored at a day.
     *
     * @param trimmed
     *            the raw value, trimmed (its offset is read, the core has lost it)
     * @param core
     *            {@link #core} of it
     * @return the tier, or {@code -1}
     */
    static int maskedPrecision(String trimmed, String core)
    {
        if (!ScalarSemantics.isMaskedDate(core))
        {
            return -1;
        }
        IsoDateComponents c = ScalarSemantics.isoComponents(core);
        if (c == null)
        {
            return -1;
        }
        int absent = IsoDateComponents.ABSENT;
        if (c.second() != absent)
        {
            return 19;
        }
        if (c.minute() != absent)
        {
            return 16;
        }
        if (c.hour() != absent)
        {
            return hasSubHourOffset(trimmed) ? 16 : HOUR_PRECISION;
        }
        return c.day() != absent ? DATE_PART : c.month() != absent ? 7 : 4;
    }


    /** Whether {@code trimmed} ends in an offset whose minutes are not {@code 00}. */
    private static boolean hasSubHourOffset(String trimmed)
    {
        int at = ScalarSemantics.offsetStart(trimmed);
        if (at < 0 || trimmed.charAt(at) == 'Z')
        {
            return false;
        }
        int len = trimmed.length() - at; // ±HH:MM 6, ±HHMM 5, ±HH 3
        return len >= 5 && !(trimmed.charAt(trimmed.length() - 2) == '0'
                && trimmed.charAt(trimmed.length() - 1) == '0');
    }


    /** Fills each unknown component with its extreme and validates the result on the calendar. */
    private static @Nullable String hull(String year, @Nullable String month, @Nullable String day,
            boolean high)
    {
        // year, month and day are DAY_MASKED / MONTH_MASKED groups of ASCII digits (\d), so the
        // parses cannot throw, and a year 0000-9999 with a month 1-12 is a YearMonth: the one
        // refusal the catch around them carried was LocalDate.of's, which
        // CalendarDates.isValidIsoDate answers exactly (PLAN-engine-exceptions-as-control-flow
        // EX-A8).
        int y = Integer.parseInt(year);
        int m = month != null ? Integer.parseInt(month) : high ? 12 : 1;
        if (m < 1 || m > 12)
        {
            return null;
        }
        int d = day != null ? Integer.parseInt(day) : high ? YearMonth.of(y, m).lengthOfMonth() : 1;
        // A masked month with a known day takes the default month (December high, January
        // low), which holds every day 1..31 — so no clamp is needed (2012---31 -> December),
        // and a day > 31 is refused below (CJ-2 C80: the former latestMonthHolding clamp
        // changed no answer).
        if (!CalendarDates.isValidIsoDate(y, m, d))
        {
            return null; // leap-aware; rejects 2012-02-30, 2012---32, …
        }
        // locale-free (L-E18 review L1: String.formatted renders Arabic-Indic digits under ar)
        return four(y) + '-' + two(m) + '-' + two(d) + (high ? HIGH_TIME : LOW_TIME);
    }


    /** Leap-aware last day of a {@code yyyy-MM} value, as a zero-padded two-digit string. */
    private static String lastDayOfMonth(String yearMonth)
    {
        int y = Integer.parseInt(yearMonth.substring(0, 4));
        int m = Integer.parseInt(yearMonth.substring(5, 7));
        return two(YearMonth.of(y, m).lengthOfMonth());
    }


    /** {@code n} (0..99) as two ASCII digits, whatever the default locale. */
    private static String two(int n)
    {
        return n < 10 ? "0" + n : Integer.toString(n);
    }


    /** {@code n} (0..9999) as four ASCII digits, whatever the default locale. */
    private static String four(int n)
    {
        String digits = Integer.toString(n);
        return "0000".substring(digits.length()) + digits;
    }

}
