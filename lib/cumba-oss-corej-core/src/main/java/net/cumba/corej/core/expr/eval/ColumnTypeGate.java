package net.cumba.corej.core.expr.eval;

import java.util.Objects;
import net.cumba.datatable.values.DataValueType;
import org.jspecify.annotations.Nullable;

/**
 * The column-type mismatch gate (PLAN-column-type-conformance Phase 3; rulings R4/R5/R8/R9/R12):
 * raises {@link ColumnTypeMismatchException} when a rule reads a resolved dataset column against
 * its declared type without an explicit conversion. The <b>data's</b> declared type is
 * authoritative (R5) — no CDISC Library lookup is involved.
 *
 * <p>
 * ⭐ <b>Since phase 4 of {@code PLAN-typed-expression-engine.md} this gate IS stage B's armed
 * column-type check (D15)</b> — the typed engine absorbed it rather than growing a second gate: a
 * raise here, per (rule, dataset) through {@code RuleRunner}'s single catch site (D74a), stays the
 * one erroring path, while {@code expr.typed.StageBChecker} adds the per-binding <em>reporting</em>
 * the throw-on-first-mismatch shape cannot (D41) and reuses this gate's expectation notions for the
 * absent-column default (D76/D76a) — the one case this gate deliberately skips.
 * </p>
 *
 * <p>
 * <b>Eligibility (§10 F9, widened by J7 of {@code PLAN-joined-column-typing}):</b> a vector is
 * gated when it reports a {@link Vector#gatedName()} — an authored column name that resolved to a
 * real, typed column. ⭐ That now includes a <b>dotted joined reference</b> ({@code DM.AGE}), which
 * was previously invisible to the gate because it is a {@link ComputedVector}: its declared type
 * said {@code Char} whatever the foreign column really was, so the gate reasoned about a type the
 * data did not have. ⚠ A {@code ${…}}-substituted operand stays OUT: it resolves its column name
 * per row, so no single declared type is correct. Everything else passes untouched: an absent
 * column (folded to an all-missing constant — EC-38), a {@code $}-reference, a literal, a computed
 * value, a {@code num(...)} conversion (which publishes {@link DataValueType#DOUBLE} and thereby
 * <em>satisfies</em> the numeric direction), and the {@code value()} cursor read of a per-variable
 * rule (a {@code ColumnVector} with a {@code null} name — the operand is not an authored column
 * name, and erroring it would make every generic wildcard rule unusable on the other type).
 * </p>
 *
 * <p>
 * <b>Deliberately not gated</b> (recorded so absence is not mistaken for coverage): the
 * {@code str()==str()} type-insensitive surface and the {@code upper}/{@code lower} folds the
 * author writes on both sides ({@code upper(X) in upper($v)}, SVY OQ6 — explicit string modes); the
 * {@code date}/{@code date_part}/ {@code time_part} families (their polymorphic numeric-vs-ISO
 * dispatch is type-directed by design); character-function <em>subjects</em>
 * ({@code len}/{@code prefix}/{@code substring}/… over a Num column — 0 corpus instances measured
 * 2026-09-13, and gating them would need a coercion semantics with no demand); and dynamic
 * membership sets ({@code $}-lists, accessors, grouped results — their member types are not
 * statically known).
 * </p>
 *
 * <p>
 * <b>An all-empty column is not gated</b> ({@code ECT-Q5} ⓐ, owner 2026-10-16; built as B5 S12 /
 * T14): a gated column whose every cell is {@code ""} or missing ({@link Vector#isBlank()},
 * {@code ColumnContent.isBlank()}) is exempt from all three checks — a CSV provider types such a
 * column Char, an XLSX provider Num, so its declared type is a property of the transport, not of
 * the data, and the ERROR hid the (rule, dataset)'s other findings. The exemption sits at each
 * throw point, after the kinds already disagree, so the common path costs nothing; a joined column
 * answers from its SOURCE column (never the merged cells, D72a-1); a remapped vector from its inner
 * one. The same predicate exempts the key-kind checks ({@code SVY OQ11}) and {@code RowMax}.
 * </p>
 */
public final class ColumnTypeGate
{

    /**
     * The two authored kinds the gate compares. Public since phase 4 of
     * {@code PLAN-typed-expression-engine.md}: this gate <b>is</b> stage B's armed column-type
     * check (D15 — the typed engine absorbs it rather than growing a second gate), and the stage-B
     * checker ({@code expr.typed.StageBChecker}) classifies through the gate's own kind vocabulary
     * so the two layers cannot hold different ideas of Char/Num.
     */
    public enum Kind
    {
        NUMERIC, CHARACTER
    }

    private ColumnTypeGate()
    {
    }


    /**
     * The gate-relevant kind of a declared column type: {@code STRING} → CHARACTER, {@code LONG}/
     * {@code DOUBLE} → NUMERIC, anything else (BOOLEAN, MISSING, dates) → {@code null} (not gated).
     */
    public static @Nullable Kind kindOf(DataValueType t)
    {
        if (t == DataValueType.STRING)
        {
            return Kind.CHARACTER;
        }
        if (t == DataValueType.LONG || t == DataValueType.DOUBLE)
        {
            return Kind.NUMERIC;
        }
        return null;
    }


    /**
     * The kind an <b>operand</b> of a selector or a kind-propagating producer contributes
     * ({@code PLAN-corej-typed-number-carriers} TN-2, terminal review H1): its
     * {@link Vector#definiteKind()} when it states one; else its declared type's kind
     * ({@link #kindOf}) — but <b>only</b> for a vector whose declared type is a real one: a column
     * read ({@link ColumnVector}), a gated vector (an authored column name that resolved to a typed
     * column, {@link Vector#gatedName()}) or a broadcast constant ({@link ConstVector}, its type
     * derived from its value). Every other vector declares {@code STRING} because its type is
     * <em>unknown</em> — a per-row {@code colref} name, a mixed selector, a provider string — and
     * reading that {@code STRING} as {@code CHARACTER} made a selector over it claim a text kind
     * its rows do not have, a false ERROR on correct data. Such an operand contributes
     * {@code null}.
     *
     * @param v
     *            the operand
     * @return its kind, or {@code null} when it states none
     */
    public static @Nullable Kind operandKind(Vector v)
    {
        Kind definite = v.definiteKind();
        if (definite != null)
        {
            return definite;
        }
        return v instanceof ColumnVector || v.gatedName() != null || v instanceof ConstVector
                ? kindOf(v.declaredType())
                : null;
    }


    /**
     * The gated operand behind {@code v}: any vector that names an authored column and carries a
     * real declared type, else {@code null}.
     *
     * <p>
     * <b>J7</b> ({@code PLAN-joined-column-typing}): this used to require a named
     * {@link ColumnVector}, which left every <em>joined</em> reference un-gated however wrong its
     * type was — a dotted {@code DM.AGE} is a {@link ComputedVector}. Eligibility is now "an
     * authored column name that resolved to a real, typed column", expressed through
     * {@link Vector#gatedName()}, so a vector opts in by naming itself rather than by its class.
     * </p>
     */
    private static @Nullable Vector gatedColumn(@Nullable Vector v)
    {
        return v != null && v.gatedName() != null ? v : null;
    }


    /**
     * Whether {@code v} is blank in every row ({@code ECT-Q5} ⓐ), asked only of a vector class that
     * defines the answer — a {@link ColumnVector}, {@link ComputedVector} or {@link ConstVector};
     * any other vector (a list) is never blank. {@link Vector#isBlank()}'s default throws, so a
     * caller that holds an arbitrary vector asks through here
     * ({@code PLAN-corej-typed-number-carriers} T4).
     *
     * @param v
     *            the vector
     * @return whether every row of {@code v} is missing or {@code ""}
     */
    public static boolean isBlankVector(Vector v)
    {
        return (v instanceof ColumnVector || v instanceof ComputedVector
                || v instanceof ConstVector) && v.isBlank();
    }


    /**
     * ⭐ The run-time check of a <b>computed</b> comparison operand ({@code CTC R4}, C86 residue,
     * {@code PLAN-corej-typed-number-carriers} TN-3): when exactly one side has a statically-known
     * kind (a literal, a {@code num(...)} conversion, arithmetic) and the other is a computed
     * vector — not a column read, not a gated vector — whose {@link Vector#definiteKind()}
     * disagrees, the comparison is a type mismatch without a conversion and raises
     * {@link ColumnTypeMismatchException}, the rule's ERROR for the (rule, dataset).
     *
     * <p>
     * Judged <b>once per (rule, dataset), by the declared kind</b> — never per cell ({@code D35}: a
     * per-cell check would make the ERROR depend on which row is read first). A computed operand
     * with no definite kind (a selector over mixed kinds, a per-row {@code colref} name, an
     * unclassified producer) is not checked. A blank side is never checked either: a {@code ""} or
     * missing constant on the static side (a blank comparison), and a computed operand blank in
     * every row ({@code ECT-Q5} ⓐ, as {@link #requireAgreedEquality} exempts a blank column) —
     * asked only after the kinds disagree, so the common path costs nothing.
     * </p>
     *
     * @param lv
     *            the left operand
     * @param rv
     *            the right operand
     * @param lStatic
     *            the left side's statically-known kind, or {@code null}
     * @param rStatic
     *            the right side's statically-known kind, or {@code null}
     */
    public static void requireAgreedComputedKind(Vector lv, Vector rv, @Nullable Kind lStatic,
            @Nullable Kind rStatic)
    {
        if ((lStatic == null) == (rStatic == null))
        {
            return; // both sides static (the load-time gate's) or neither (nothing to judge by)
        }
        boolean leftComputed = lStatic == null;
        Vector computed = leftComputed ? lv : rv;
        Kind expected = Objects.requireNonNull(leftComputed ? rStatic : lStatic);
        if (computed instanceof ColumnVector || computed.gatedName() != null)
        {
            return; // a column read: requireAgreedEquality's, or the value() cursor (§10 F9)
        }
        Kind actual = computed.definiteKind();
        if (actual == null || actual == expected)
        {
            return;
        }
        if (isBlankVector(leftComputed ? rv : lv) || isBlankVector(computed))
        {
            return; // a blank comparison, or a computed operand with no value in any row
        }
        throw computedMismatch(actual);
    }


    /**
     * {@link #requireAgreedComputedKind} for a <b>membership</b> probe against a static list
     * literal (typed-number terminal review M3, precedent {@code D81}: {@code x in [a, b]} IS
     * {@code x == a or x == b}, so it errors exactly where the disjunction does): a computed probe
     * — not a column read, not a gated vector, those are {@link #requireNumericRead} /
     * {@link #requireCharacterRead}'s — whose definite kind disagrees with the list's raises the
     * rule's ERROR, once per (rule, dataset). The caller passes only a list with a non-blank member
     * (a list of {@code ""} alone is a blank comparison, never checked); a probe blank in every row
     * is exempt ({@code ECT-Q5} ⓐ).
     *
     * @param probe
     *            the membership probe
     * @param listKind
     *            the kind the list literal states ({@code NUMERIC} for an all-number list,
     *            {@code CHARACTER} for an all-string one)
     */
    public static void requireComputedMemberKind(Vector probe, Kind listKind)
    {
        if (probe instanceof ColumnVector || probe.gatedName() != null)
        {
            return;
        }
        Kind actual = probe.definiteKind();
        if (actual == null || actual == listKind || isBlankVector(probe))
        {
            return;
        }
        throw computedMismatch(actual);
    }


    private static ColumnTypeMismatchException computedMismatch(Kind actual)
    {
        return new ColumnTypeMismatchException(actual == Kind.CHARACTER
                ? "column-type mismatch: a computed text value is compared with a number — a text"
                        + " and a number do not compare without a conversion; author num(...) around"
                        + " the text operand if the rule means a numeric comparison"
                : "column-type mismatch: a computed number is compared with a text value — a"
                        + " number's text form depends on formatting, so this rule cannot be"
                        + " evaluated as authored");
    }


    private static String describe(Vector cv)
    {
        return cv.gatedName() + " is declared "
                + (kindOf(cv.declaredType()) == Kind.CHARACTER ? "Char" : "Num") + " ("
                + cv.declaredType() + ")";
    }


    /**
     * Numeric-expected position (an order comparison operand, a numeric function argument, a
     * numeric-literal membership probe, an arithmetic operand): a resolved {@code Char} column
     * errors — the author must write {@code num(X)} (R3).
     */
    public static void requireNumericRead(@Nullable Vector v, String context)
    {
        Vector cv = gatedColumn(v);
        if (cv != null && kindOf(cv.declaredType()) == Kind.CHARACTER && !cv.isBlank())
        {
            throw new ColumnTypeMismatchException("column-type mismatch: " + describe(cv) + " but "
                    + context + " expects a numeric value — author num(" + cv.gatedName()
                    + ") if the rule means a numeric read of its content");
        }
    }


    /**
     * Character-expected position (a regex subject, a string-literal membership probe): a resolved
     * {@code Num} column errors — a number's text form is formatting-dependent (R9), and per R12
     * there is no {@code char()} conversion, so the rule is defective as authored.
     */
    public static void requireCharacterRead(@Nullable Vector v, String context)
    {
        Vector cv = gatedColumn(v);
        if (cv != null && kindOf(cv.declaredType()) == Kind.NUMERIC && !cv.isBlank())
        {
            throw new ColumnTypeMismatchException(
                    "column-type mismatch: " + describe(cv) + " but " + context
                            + " expects a character value — a numeric column's text form depends on"
                            + " formatting, so this rule cannot be evaluated as authored");
        }
    }


    /**
     * ⚠ <b>D55, OBSERVE-ONLY — deliberately not armed in phase 3b</b> (the E2 escalation of
     * {@code FINDINGS-review0-date-equality.md}, measured 2026-09-16): a {@code date()} /
     * {@code time()} conversion over a resolved <b>numeric</b> column is the {@code date(NUM)}
     * shape D55 makes a bind error — but the ruled rewrite ({@code date_from_sas_days} /
     * {@code date_from_sas_datetime}) exists <b>nowhere</b> yet (not in the engine, not in the
     * corpus), the four shape-4 ADaM rules' phase-3c rewrite will put {@code date()} over
     * {@code *DT}/{@code *DTM} columns that are <b>numeric in real ADaM</b> while all eight of
     * their {@code .cdt} fixtures declare {@code type=Char} (no numeric acceptance coverage), and
     * every one of the corpus' 119 {@code date(…)} sites today wraps an SDTM/SEND {@code *DTC} /
     * {@code *TPT} text column. Arming now would set a trap 3c walks into with every gate green.
     * The observation logs at DEBUG and notifies the measurement observer, and is pinned by a test
     * so it cannot erode silently. D55 is observed at three sites: the {@code date()} /
     * {@code time()} conversion plan in {@code ExprCompiler}, its static twin
     * {@code StageBErrorKind.DATE_CONVERSION_OVER_NUMERIC}, and {@code ScalarDateExtremes}, which
     * observes a numeric column passed as an {@code earliest_date} / {@code latest_date} argument
     * ({@code PLAN-scalar-date-extremes}) by calling this hook, so arming the hook arms it too.
     */
    public static void observeIsoConversionRead(@Nullable Vector v, String context)
    {
        Vector cv = gatedColumn(v);
        if (cv != null && kindOf(cv.declaredType()) == Kind.NUMERIC)
        {
            String message = "column-type mismatch (D55, observe-only): " + describe(cv) + " but "
                    + context + " reads an ISO-8601 text value — date_from_sas_days(...) / "
                    + "date_from_sas_datetime(...) is the ruled rewrite once those functions "
                    + "exist";
            LOGGER.log(System.Logger.Level.DEBUG, message);
            java.util.function.Consumer<String> observer = ISO_OBSERVER.get();
            if (observer != null)
            {
                observer.accept(message);
            }
        }
    }

    private static final System.Logger LOGGER = System.getLogger(ColumnTypeGate.class.getName());

    /** Measurement hook for {@link #observeIsoConversionRead}; test / measurement use only. */
    private static final java.util.concurrent.atomic.AtomicReference<java.util.function.@Nullable Consumer<String>> ISO_OBSERVER = new java.util.concurrent.atomic.AtomicReference<>();

    /** Sets (or clears) the D55 observation hook. Test / measurement use only. */
    public static void setIsoConversionObserver(
            java.util.function.@Nullable Consumer<String> observer)
    {
        ISO_OBSERVER.set(observer);
    }


    /**
     * Plain (non-case-, non-type-insensitive) {@code ==}/{@code !=}: the two operands' kinds must
     * agree wherever both are known. A side's kind is its resolved column's declared type when the
     * side is a named {@link ColumnVector}; otherwise the statically-known kind the compiler passed
     * ({@code NUMERIC} for a numeric literal or a {@code num(...)} conversion, {@code CHARACTER}
     * for a string literal, {@code null} for everything else — a {@code $}-ref, a computed value,
     * an absent-column fold never set an expectation).
     */
    public static void requireAgreedEquality(@Nullable Vector lv, @Nullable Vector rv,
            @Nullable Kind lStatic, @Nullable Kind rStatic)
    {
        Vector lc = gatedColumn(lv);
        Vector rc = gatedColumn(rv);
        Kind lk = lc != null ? kindOf(lc.declaredType()) : lStatic;
        Kind rk = rc != null ? kindOf(rc.declaredType()) : rStatic;
        if (lk == null || rk == null || lk == rk || (lc == null && rc == null))
        {
            return;
        }
        if ((lc != null && lc.isBlank()) || (rc != null && rc.isBlank()))
        {
            return; // ECT-Q5 ⓐ: an all-empty column on either side has no type to disagree with
        }
        StringBuilder sb = new StringBuilder("column-type mismatch: ");
        sb.append(lc != null ? describe(lc)
                : "the left operand is " + (lk == Kind.NUMERIC ? "numeric" : "character"));
        sb.append(" and ");
        sb.append(rc != null ? describe(rc)
                : "the right operand is " + (rk == Kind.NUMERIC ? "numeric" : "character"));
        Vector charSide = lk == Kind.CHARACTER ? lc : rc;
        if (charSide != null)
        {
            sb.append(" — author num(").append(charSide.gatedName())
                    .append(") if the rule means a numeric comparison of its content");
        }
        else
        {
            sb.append(" — a numeric column's text form depends on formatting, so this rule cannot"
                    + " be evaluated as authored");
        }
        throw new ColumnTypeMismatchException(sb.toString());
    }

}
