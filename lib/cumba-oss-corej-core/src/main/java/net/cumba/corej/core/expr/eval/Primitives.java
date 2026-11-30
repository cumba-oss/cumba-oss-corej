package net.cumba.corej.core.expr.eval;

import java.util.BitSet;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.cumba.corej.core.exec.ScalarSemantics;
import net.cumba.datatable.IColumnReader;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.GroupKeyPolicy;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import net.cumba.datatable.values.NumberText;
import org.jspecify.annotations.Nullable;

/**
 * Vectorized, per-row scalar predicates producing violation {@link BitSet}s over a row range
 * {@code [0, rowCount)}. Each method implements one operator family <i>exactly</i> by delegating
 * the scalar semantics to {@link ScalarSemantics}, the one home of those semantics.
 *
 * <p>
 * Both operands resolve through {@link Vector#value(int)} to one {@link TypedValue}. The scalar
 * numeric/equality comparisons (phase 3d) read the carrier's typed channels directly — the LHS its
 * typed cell ({@link TypedValue#cell()}), the RHS via {@link #targetAsDouble} /
 * {@link #targetString}, which consume {@link TypedValue#sourceCell()} for a cell-backed operand
 * (exact value, never a text round-trip — D84) and the resolved payload only for literals/computed
 * values. The temporal families deliberately keep the {@link TypedValue#present()} string read (3b:
 * a temporal value's runtime carrier is its ISO-8601 string). Every LHS row loop runs through
 * {@link #scan}, which tests each row's scalar cell ({@link Vector#cell(int)}, the carrier's
 * {@code cell()} without the carrier for a column). ⚠ Until 2026-09-21 an unqualified foreign
 * reference ({@code JoinedCandidatesVector}, REMOVED 2026-09-21) voted with ANY-MATCH over the
 * row's joined candidate values — the legacy {@code forEachJoinedValue} contract (B2,
 * {@code plans/done/PLAN-native-engine-residuals.md}). These primitives evaluate the full range;
 * candidate-mask short-circuiting and chunked ranges are layered on by the evaluator (Phase 3), not
 * here.
 * </p>
 */
public final class Primitives
{

    private Primitives()
    {
    }

    /** Per-row test: does the (typed) value at {@code row} fire? */
    @FunctionalInterface
    interface RowTest
    {

        // A production row predicate (the functional method of RowTest), not a unit test.
        @SuppressWarnings("PMD.UnitTestShouldUseTestAnnotation")
        boolean test(IDataValue dv, int row);
    }

    /**
     * Runs {@code test} per row over {@code v} and collects the firing rows — the native sibling of
     * the row loop. ⚠ It was candidate-aware until 2026-09-21: when {@code v} was a
     * {@code JoinedCandidatesVector} (an unqualified foreign reference carried by a
     * {@code Match_Datasets} join), each row votes with <b>ANY-MATCH</b> over all of its joined
     * candidate values: a row with matches fires when ANY candidate satisfies the test; a row of
     * the live lookup with NO matches votes once with a missing-value probe (so {@code empty},
     * {@code not_equal_to}-vs-concrete etc. still get a vote); and when no lookup matched anywhere
     * the row casts no vote at all (the legacy empty-BitSet contract).
     */
    static BitSet scan(Vector v, int rowCount, RowTest test)
    {
        // every row of v is read once, in row order: a lazy computed v freezes as it is read
        // instead of memoising every row (PLAN-corej-memory-footprint-followups unit 2)
        ComputedVector.prepareFullScan(v, rowCount);
        BitSet result = new BitSet(rowCount);
        // ⭐⭐ REMOVED 2026-09-21 by PLAN-unqualified-name-primary-only's closure sweep. Its only
        // producer was ExprCompiler.joinedColumnVector, which resolved an UNQUALIFIED name out of a
        // Match_Datasets join -- the behaviour the owner's uniformity ruling abolished. With that
        // gone
        // nothing can construct a JoinedCandidatesVector, so this branch was unreachable.
        // ⚠ Found by review round 1, not by the compiler: unreachable code behind an `instanceof`
        // pattern is not a warning, and the class stayed alive only because its own mapped() called
        // its constructor.
        // MP-T5 (a), owner 2026-11-02: the row's cell, exactly value(r).cell() - a column vector
        // hands its column's cell over without a carrier per row (Vector.cell, VectorCellTest)
        for (int r = 0; r < rowCount; r++)
        {
            if (test.test(v.cell(r), r))
            {
                result.set(r);
            }
        }
        return result;
    }


    /**
     * Generic per-row string predicate: tests {@code test} against the string form of every
     * non-missing cell, setting a violation bit where it holds. Missing rows never fire. Used by
     * the SPI date/duration predicates whose row logic is "non-missing AND some test of the value".
     */
    public static BitSet stringPredicate(Vector v, int rowCount,
            java.util.function.Predicate<String> test)
    {
        return scan(v, rowCount,
                (dv, _) -> !ScalarSemantics.isMissing(dv) && test.test(dv.getValueAsString()));
    }


    /**
     * {@link #stringPredicate} for the date predicates over a value the collected-date reader may
     * have produced ({@code PLAN-corej-engine-cdash-dates-scenarios} DS-D1): a
     * {@link CollectedDate} answers {@code collected} BEFORE any read of its text — the text of an
     * unreadable value may itself be ISO ({@code 2020-01-15} off a {@code DD-MON-YYYY} format,
     * DS-Q4 (i-a)) — and every other cell is {@link #stringPredicate}'s.
     *
     * @param v
     *            the values
     * @param rowCount
     *            the row count
     * @param iso
     *            the predicate over ISO text
     * @param collected
     *            the predicate over a collected value without ISO text
     * @return the rows where the predicate holds
     */
    public static BitSet collectedDatePredicate(Vector v, int rowCount,
            java.util.function.Predicate<String> iso,
            java.util.function.Predicate<CollectedDate> collected)
    {
        return scan(v, rowCount, (dv, _) ->
        {
            CollectedDate c = CollectedDate.of(dv);
            if (c != null)
            {
                return collected.test(c);
            }
            return !ScalarSemantics.isMissing(dv) && iso.test(dv.getValueAsString());
        });
    }

    // -------------------------------------------------------------------------
    // Equality (equal_to / not_equal_to / *_case_insensitive)
    // -------------------------------------------------------------------------


    /**
     * {@code caseInsensitive} folds case (and forces the type-insensitive string path);
     * {@code typeInsensitive} forces a string compare without case folding.
     *
     * <p>
     * The comparison is <em>literal</em>: a missing cell or missing target folds to {@code ""}, so
     * {@code equal_to} with both operands empty is a match (fires). Numeric mode (Phase 8) is
     * entered when the comparison is neither case- nor type-insensitive and either
     * {@code forceNumeric} (the {@code num()} marker), the LHS cell is numeric-typed, or the target
     * is a resolved {@link Number} payload; both sides are then read/parsed and compared
     * numerically under the Step C tolerance, falling back to the literal fold when either side
     * does not parse.
     * </p>
     *
     * <p>
     * ⭐ Phase 3d: the target is consumed from the typed carrier ({@link #targetAsDouble} /
     * {@link #targetString}) instead of the retired {@code TypedValue.comparisonOperand()}
     * derivation. ⚑ The decision tree used to be pinned branch-for-branch against
     * {@code ScalarSemantics.equalsNumericAware} by {@code TypedComparisonChannelParityTest}; both
     * went with D121 (terminal review, 2026-09-17) — {@code equalsNumericAware} was the legacy
     * operator engine's anchor, had no production caller after phase 7, and the test pinned this
     * method to it. This method is now the single equality anchor.
     * </p>
     *
     * <p>
     * ⭐ {@code PLAN-merged-table-scan-operators} T1: a {@link ConstVector} target is the same
     * carrier on every row, so it is decoded <b>once per call</b> ({@link ConstTarget}) — its
     * identity, number-payload flag, double and text — and the verdict per row is
     * {@link #equalsTypedAware}'s tree over that decode. Over a {@link ColumnVector} whose
     * {@link IColumnReader} is {@code DIRECT} with a typed read the call's mode covers
     * ({@link ConstTarget#readsTyped}) the rows are read from the reader without a value box
     * ({@link #equalityRows}); every other operand keeps the boxed scan. Proven row by row, verdict
     * and route, by {@code EqualityRouteEquivalenceTest}.
     * </p>
     */
    public static BitSet equality(Vector lhs, Vector rhs, int rowCount, boolean negate,
            boolean caseInsensitive, boolean typeInsensitive, boolean forceNumeric)
    {
        // both sides are read once per row, in row order: a lazy computed side freezes as it is
        // read instead of memoising every row (PLAN-corej-memory-footprint-followups unit 2)
        ComputedVector.prepareFullScan(lhs, rowCount);
        ComputedVector.prepareFullScan(rhs, rowCount);
        if (rhs instanceof ConstVector constant)
        {
            return equality(lhs, new ConstTarget(constant.typed(), caseInsensitive, typeInsensitive,
                    forceNumeric), rowCount, negate);
        }
        return scan(lhs, rowCount, (dv, r) ->
        {
            TypedValue target = rhs.value(r);
            boolean dvMissing = ScalarSemantics.isMissing(dv);
            return negate != equalsTypedAware(dv, dvMissing, target, caseInsensitive,
                    typeInsensitive, forceNumeric);
        });
    }


    /**
     * {@link #equality} against a constant, decoded once ({@link ConstTarget}): the reader route
     * ({@link #equalityRows}) over a {@code DIRECT} reader whose type the call's mode covers, else
     * the boxed scan. Package-private so a test can hand in the target and read what the call
     * decoded ({@link ConstTarget#isDecoded}).
     *
     * @param lhs
     *            the probed vector
     * @param target
     *            the constant side, local to this call (ST-11)
     * @param rowCount
     *            the row count
     * @param negate
     *            {@code !=}
     * @return the firing rows
     */
    static BitSet equality(Vector lhs, ConstTarget target, int rowCount, boolean negate)
    {
        if (lhs instanceof ColumnVector column)
        {
            IColumnReader reader = column.column().reader();
            if (reader.kind() == IColumnReader.Kind.DIRECT && target.readsTyped(reader.type()))
            {
                return equalityRows(reader, target, rowCount, negate);
            }
        }
        return scan(lhs, rowCount, (dv, _) -> negate != target.equalsCell(dv));
    }


    /**
     * {@link #equality} against a {@link ConstTarget} over a {@code DIRECT} reader whose type the
     * call's mode covers ({@link ConstTarget#readsTyped}): {@link ConstTarget#equalsRow} per row.
     *
     * @param reader
     *            the column's reader, {@code DIRECT}
     * @param target
     *            the target, decoded once
     * @param rowCount
     *            the row count
     * @param negate
     *            {@code !=}
     * @return the firing rows
     */
    private static BitSet equalityRows(IColumnReader reader, ConstTarget target, int rowCount,
            boolean negate)
    {
        DataValueType type = reader.type();
        BitSet result = new BitSet(rowCount);
        for (int r = 0; r < rowCount; r++)
        {
            if (negate != target.equalsRow(reader, type, r))
            {
                result.set(r);
            }
        }
        return result;
    }

    /**
     * The constant side of one {@link #equality} call, decoded once
     * ({@code PLAN-merged-table-scan-operators} T1, SO-2 (b)): exactly the values
     * {@link #equalsTypedAware} derives from the carrier on every row —
     * {@link TypedValue#missing()}, {@link #isNumberPayload}, {@link #targetAsDouble},
     * {@link #targetString} — which for a {@link ConstVector} is the same carrier on every row, so
     * each per-row derivation was the same value every time. The double is decoded only when a row
     * needs it ({@link #targetDouble}, review L1): a target text that does not parse costs a
     * {@code NumberFormatException}, which a STRING column's call never needs. ⚠ Local to one call
     * (ST-11): never a field of a compiled plan, never shared between rules or threads.
     */
    static final class ConstTarget
    {

        private final TypedValue target;

        private final @Nullable MissingValue identity;

        private final boolean numberPayload;

        private final String asString;

        private final boolean caseInsensitive;

        private final boolean typeInsensitive;

        private final boolean forceNumeric;

        /** Whether {@link #asDouble} / {@link #numeric} hold the decode ({@link #targetDouble}). */
        private boolean decoded;

        private @Nullable Double asDouble;

        /** {@link #asDouble} unboxed, NaN where it is {@code null}. */
        private double numeric = Double.NaN;

        ConstTarget(TypedValue target, boolean caseInsensitive, boolean typeInsensitive,
                boolean forceNumeric)
        {
            this.target = target;
            this.identity = target.missing();
            this.numberPayload = isNumberPayload(target);
            this.asString = targetString(target);
            this.caseInsensitive = caseInsensitive;
            this.typeInsensitive = typeInsensitive;
            this.forceNumeric = forceNumeric;
        }


        /**
         * {@link #targetAsDouble} of the target, decoded on the first call (review L1) and kept,
         * with {@link #numeric} set alongside.
         *
         * @return the target's double, or {@code null} when it has none
         */
        private @Nullable Double targetDouble()
        {
            if (!decoded)
            {
                Double d = targetAsDouble(target);
                asDouble = d;
                numeric = d != null ? d : Double.NaN;
                decoded = true;
            }
            return asDouble;
        }


        /**
         * Whether this call has decoded the target's double — a STRING column's call never does
         * (review L1).
         *
         * @return whether {@link #targetDouble} ran
         */
        boolean isDecoded()
        {
            return decoded;
        }


        /**
         * Whether the call's mode lets {@link #equalsRow} judge a {@code DIRECT} reader of
         * {@code type} from its typed reads (ST-3: decided once per call; otherwise the call keeps
         * the boxed scan).
         * <ul>
         * <li>a missing target: every present cell is unequal (D12) and a missing one is judged by
         * its identity alone, whatever the mode — any typed read;</li>
         * <li>STRING: the literal fold over the cell's text, unless numeric mode can be entered
         * ({@code forceNumeric} or a number payload, neither case- nor type-insensitive);</li>
         * <li>DOUBLE / LONG, neither case- nor type-insensitive: a present numeric cell enters
         * numeric mode — against a target that has a double, {@code numericEquals}; against one
         * that has none (review L2, an exact extension of ST-3), the literal fold of the cell's
         * rendering against the target's text, which is false on every such row: every rendering of
         * a present number parses ({@code DataValueSupport.toCleanText}, {@code Long.toString} —
         * {@code InLowersIntoEqualityTest.everyNumericRenderingParses}), and a target without a
         * double is one whose text does not ({@link #targetAsDouble} parses exactly
         * {@link #targetString}'s text when the carrier holds no double; a {@link Number} payload
         * always has one), so the two texts differ;</li>
         * <li>DOUBLE / LONG, case- or type-insensitive: the literal fold over a number's rendering
         * stays boxed — ⚠ under the case fold a rendering CAN equal a text that does not parse
         * ({@code +Infinity} renders {@code "Infinity"}, which folds equal to
         * {@code "INFINITY"}).</li>
         * </ul>
         *
         * @param type
         *            the reader's type
         * @return whether the reader route answers the call
         */
        boolean readsTyped(DataValueType type)
        {
            if (!hasTypedRead(type))
            {
                return false;
            }
            if (identity != null)
            {
                return true;
            }
            boolean numericMode = !caseInsensitive && !typeInsensitive;
            if (type == DataValueType.STRING)
            {
                return !(numericMode && (forceNumeric || numberPayload));
            }
            return numericMode;
        }


        /**
         * {@link #equalsTypedAware}'s verdict for one cell against this decoded target — the same
         * tree, branch for branch.
         *
         * @param dv
         *            the cell
         * @return whether the cell equals the target
         */
        boolean equalsCell(IDataValue dv)
        {
            MissingValue dvIdentity = TypedValue.missingIdentityOf(dv);
            if (dvIdentity != null || identity != null)
            {
                return equalsWithMissing(dvIdentity, identity);
            }
            boolean dvMissing = ScalarSemantics.isMissing(dv);
            if (!caseInsensitive && !typeInsensitive && !dvMissing
                    && (forceNumeric || isNumericTypedCell(dv) || numberPayload))
            {
                double lhsD = dv.getValueAsDouble();
                if (!Double.isNaN(lhsD) && targetDouble() != null)
                {
                    return ScalarSemantics.numericEquals(lhsD, numeric);
                }
            }
            String a = dvMissing ? "" : dv.getValueAsString();
            return caseInsensitive ? CaseFold.equalsFolded(a, asString, true) : a.equals(asString);
        }


        /**
         * {@link #equalsCell} of row {@code row}'s box, read from a {@code DIRECT} reader of a type
         * {@link #readsTyped} admits, without the box wherever the reader proves the verdict (ST-3)
         * — exact by the reader's contract ({@code IColumnReader}, MP-T3) and the datatable's value
         * classes:
         * <ul>
         * <li>{@code isMissing(row)} is the box's {@code isMissingOrInvalid()}, so the box has a
         * missing identity ({@link TypedValue#missingIdentityOf}): unequal to a present target with
         * no decode; against a missing target {@code missingValue(row)} is that identity (the
         * carried marker, or {@code forNaN} of a NaN) — except {@code MIS_UNKNOWN}, which the
         * reader also answers for a box with neither and {@code missingIdentityOf} reads as
         * {@code MIS} (F6): that row decodes its box;</li>
         * <li>a present cell's typed read answers the box's raw value of the reader's type, or
         * throws where the box contradicts it: such a box has no missing identity, and the value
         * classes of that type answer the tree's reads from the raw value alone — a STRING box's
         * text is the string and its double is NaN (numeric mode, which {@link #readsTyped}
         * excludes, could not decide); a DOUBLE / LONG box is numeric-typed, its double is the raw
         * value and its text a rendering that parses (so never empty), so numeric mode decides:
         * {@code numericEquals} against the target's double, or — the target having none — the
         * literal fold, false ({@link #readsTyped}, review L2);</li>
         * <li>a contradicting box (the typed read's {@link IllegalStateException}), and a present
         * NaN no value class holds, are judged from {@code value(row)} — exactly the box — by
         * {@link #equalsCell}.</li>
         * </ul>
         *
         * @param reader
         *            the reader
         * @param type
         *            its type, one {@link #readsTyped} admits
         * @param row
         *            the row
         * @return whether the row's cell equals the target
         */
        boolean equalsRow(IColumnReader reader, DataValueType type, int row)
        {
            if (reader.isMissing(row))
            {
                if (identity == null)
                {
                    return false; // a missing equals no present value (D12)
                }
                MissingValue cellIdentity = reader.missingValue(row);
                if (cellIdentity == MissingValue.MIS_UNKNOWN)
                {
                    cellIdentity = TypedValue.missingIdentityOf(reader.value(row));
                }
                return equalsWithMissing(cellIdentity, identity);
            }
            double d;
            try
            {
                if (type == DataValueType.STRING)
                {
                    String s = reader.stringValue(row);
                    if (identity != null)
                    {
                        return false;
                    }
                    return caseInsensitive ? CaseFold.equalsFolded(s, asString, true)
                            : s.equals(asString);
                }
                d = type == DataValueType.DOUBLE ? reader.doubleValue(row)
                        : (double) reader.longValue(row);
            }
            catch (IllegalStateException contradiction)
            {
                // a box of another type than the reader's: judged as the boxed scan judges it
                return equalsCell(reader.value(row));
            }
            if (Double.isNaN(d))
            {
                return equalsCell(reader.value(row)); // a present NaN, which no value class holds
            }
            // a target without a double: the rendering's literal fold, false (review L2)
            return identity == null && targetDouble() != null
                    && ScalarSemantics.numericEquals(d, numeric);
        }
    }

    /**
     * The per-cell equality verdict, consuming the carrier's typed channels (phase 3d). Verdict
     * tree: numeric mode when neither case- nor type-insensitive, the LHS is present and either
     * {@code forceNumeric}, the LHS cell is numeric-typed, or the target is a resolved
     * {@link Number}; both sides numeric ⇒ Step C tolerant equality; otherwise the literal textual
     * fold (missing folds to {@code ""}).
     *
     * <p>
     * ⭐⭐ <b>D34 #5-2's EQUALITY half, and with it D12 and D13's equality site</b> (terminal review
     * M2/M3; landed once {@code ExprCompiler.nameRefPlan} applied D76 — D131a). A genuine
     * {@link MissingValue} on either side settles the verdict through {@link #equalsWithMissing} —
     * the SAME {@link #compareWithMissing} the four order operators read — so the trichotomy is
     * structural rather than asserted: {@code MIS_A == MIS_B} is now <b>false</b> where
     * {@code MIS_A < MIS_B} is true, instead of both being true. Three consequences, all ruled
     * rather than incidental: a missing equals no present value, {@code ""} included (<b>D12</b>:
     * {@code VAR == ""} is true for an empty string and false for a {@code MissingValue}); two
     * missings are equal iff they are the same missing (#5-1); and because <b>D81</b> makes
     * {@code in} a disjunction of {@code ==}, {@link #isMember} takes the identical arm
     * (<b>D13</b>'s membership limb) instead of a second rule written twice.
     * </p>
     *
     * <p>
     * ⚠ <b>Only a genuine {@code MissingValue} takes it — a blank character cell does not</b> (D34
     * #1/#3, the {@link #equalsWithMissing} boundary). That is what keeps the EC-43
     * absent-equals-blank contract intact: an absent char column is all-{@code ""} (D76), a present
     * value, so {@code ABSENT == ""} stays true and {@code ABSENT != ABSENT} stays false. Before
     * D131a the NAME position minted {@code ALL_MISSING} for exactly that column while the VALUE
     * position applied D76, so this arm would have made the two sides of one comparison disagree —
     * which is why it was blocked on H1 and on nothing in this method.
     *
     * <p>
     * ⚠⚠ <b>The M3 survey measured this arm's population too narrowly, and the real one is written
     * down here</b> (R2 / L1-3b). It reported D12 as <em>"{@code == ""} / {@code != ""}: 0
     * sites"</em> — i.e. it counted only the {@code ""}-LITERAL shape. The arm moves three row
     * shapes, not one: a {@code ""} literal against a {@code MissingValue} (the counted shape), two
     * {@code MissingValue}s of different identity, and — the one the survey did not cover — a
     * <b>blank column compared for inequality against a genuine missing</b>, which was silent
     * before and now FIRES. Re-walked afterwards over every {@code $}-ref equality site in
     * {@code rules-src}: each either guards with {@code not empty(...)} or has a numeric column on
     * the blank side, so this is a <b>measurement gap, not a live defect</b> — but the next reader
     * must inherit the wider population, not the narrower one.
     * </p>
     */
    private static boolean equalsTypedAware(IDataValue dv, boolean dvMissing, TypedValue target,
            boolean caseInsensitive, boolean typeInsensitive, boolean forceNumeric)
    {
        MissingValue dvIdentity = TypedValue.missingIdentityOf(dv);
        MissingValue targetIdentity = target.missing();
        if (dvIdentity != null || targetIdentity != null)
        {
            return equalsWithMissing(dvIdentity, targetIdentity);
        }
        if (!caseInsensitive && !typeInsensitive && !dvMissing
                && (forceNumeric || isNumericTypedCell(dv) || isNumberPayload(target)))
        {
            double lhsD = dv.getValueAsDouble();
            Double rhsD = targetAsDouble(target);
            if (!Double.isNaN(lhsD) && rhsD != null)
            {
                return ScalarSemantics.numericEquals(lhsD, rhsD);
            }
        }
        String a = dvMissing ? "" : dv.getValueAsString();
        String b = targetString(target);
        // CI-Q2 (a) (PLAN-corej-case-insensitive-compare, owner 2026-10-24): the case-insensitive
        // arm folds as upper() does — String.equalsIgnoreCase missed the 102 one-to-many upper
        // mappings (straße / STRASSE) and matched 18 pairs upper() keeps apart (İ / i, K / k, …)
        return caseInsensitive ? CaseFold.equalsFolded(a, b, true) : a.equals(b);
    }


    /**
     * ⭐ {@code upper(X) ==|!= other} / {@code lower(X) ==|!= other} <b>recognised</b>
     * ({@code PLAN-corej-case-insensitive-compare} CI-Q1 (a)): {@code x} is the fold's RAW
     * argument, compared per cell through {@link CaseFold} — no folded vector, no folded text below
     * the fast limit. Verdict for verdict the {@link #equality} of the folded vectors: a fold's
     * missing identity is its input cell's ({@link CaseFold#foldedIdentity}, D36), and a missing on
     * either side settles the row through {@link #equalsWithMissing}; a present value is its cell's
     * text, folded; numeric mode never applies (the fold is a STRING vector), and the column-type
     * gate stays out of it as it does for a computed fold (no gated name).
     *
     * @param x
     *            the fold's argument, raw
     * @param other
     *            the other side: a second fold's raw argument ({@code otherRaw}), or a value
     *            compared as written (a literal, an already folded vector)
     * @param otherRaw
     *            whether {@code other} is folded here too
     * @param upper
     *            the upper fold ({@code false}: the lower fold)
     * @param rowCount
     *            the run's row count
     * @param negate
     *            {@code !=}
     * @return the firing rows
     */
    public static BitSet foldEquality(Vector x, Vector other, boolean otherRaw, boolean upper,
            int rowCount, boolean negate)
    {
        // both sides are read once per row, in row order (unit 2, as equality): CDISC-CG0413's
        // upper(prefix(ds_name(), 2)) held a 13.5 M-carrier memo of one value on FT
        ComputedVector.prepareFullScan(x, rowCount);
        ComputedVector.prepareFullScan(other, rowCount);
        BitSet result = new BitSet(rowCount);
        for (int r = 0; r < rowCount; r++)
        {
            TypedValue xv = x.value(r);
            TypedValue ov = other.value(r);
            MissingValue xi = CaseFold.foldedIdentity(xv);
            MissingValue oi = otherRaw ? CaseFold.foldedIdentity(ov) : ov.missing();
            boolean equal;
            if (xi != null || oi != null)
            {
                equal = equalsWithMissing(xi, oi);
            }
            else
            {
                String a = xv.cell().getValueAsString();
                equal = otherRaw ? CaseFold.equalsFolded(a, ov.cell().getValueAsString(), upper)
                        : CaseFold.foldedEquals(a, targetString(ov), upper);
            }
            if (negate != equal)
            {
                result.set(r);
            }
        }
        return result;
    }


    /**
     * ⭐ {@code upper(X) [not] in members} <b>recognised</b> (CI-Q1 (a)): the fold's raw argument
     * probed against a {@link CaseFold.Members} set — the {@link #membership} of the folded vector,
     * member for member, without the folded vector.
     *
     * @param x
     *            the fold's argument, raw
     * @param members
     *            the members as written
     * @param rowCount
     *            the run's row count
     * @param negate
     *            {@code not in}
     * @return the firing rows
     */
    public static BitSet foldMembership(Vector x, CaseFold.Members members, int rowCount,
            boolean negate)
    {
        BitSet result = new BitSet(rowCount);
        for (int r = 0; r < rowCount; r++)
        {
            if (negate != members.contains(x.value(r)))
            {
                result.set(r);
            }
        }
        return result;
    }


    /**
     * ⭐ {@code upper(X) [not] in upper(L)} <b>recognised</b> (CI-Q1 (a)): the member vector is the
     * right side's own ({@code upper(L)}, folded once per run as before), the probe the raw
     * argument — {@code ExprCompiler.boundMembership} for a scalar probe, without the folded probe:
     * a {@link ConstVector} is one set for the run, any other vector one set per row (the most
     * recent list instance's kept in one slot).
     *
     * @param x
     *            the fold's argument, raw
     * @param bound
     *            the member vector
     * @param upper
     *            the probe's fold
     * @param rowCount
     *            the run's row count
     * @param negate
     *            {@code not in}
     * @return the firing rows
     */
    public static BitSet foldMembership(Vector x, Vector bound, boolean upper, int rowCount,
            boolean negate)
    {
        if (bound instanceof ConstVector constant)
        {
            TypedValue only = constant.typed();
            // a missing constant is no member set (the empty set)
            return foldMembership(x,
                    CaseFold.Members.of(only.missing() != null ? List.of() : only.present(), upper),
                    rowCount, negate);
        }
        Object lastList = null;
        CaseFold.Members lastSet = null;
        BitSet out = new BitSet(rowCount);
        for (int r = 0; r < rowCount; r++)
        {
            TypedValue row = bound.value(r);
            CaseFold.Members set;
            if (row.missing() != null)
            {
                // a missing row is no member set (the empty set)
                set = CaseFold.Members.of(List.of(), upper);
            }
            else
            {
                Object cell = row.present();
                if (cell instanceof Collection<?> && cell == lastList && lastSet != null)
                {
                    set = lastSet;
                }
                else
                {
                    set = CaseFold.Members.of(cell, upper);
                    if (cell instanceof Collection<?>)
                    {
                        lastList = cell;
                        lastSet = set;
                    }
                }
            }
            if (negate != set.contains(x.value(r)))
            {
                out.set(r);
            }
        }
        return out;
    }


    /**
     * Whether the cell's declared type is numeric ({@code LONG}/{@code DOUBLE}) — the numeric-mode
     * trigger, distinct from {@link #isNumericCell}, which asks whether the cell's <em>content</em>
     * is a finite number.
     */
    private static boolean isNumericTypedCell(IDataValue dv)
    {
        var t = dv.getType();
        return t == DataValueType.LONG || t == DataValueType.DOUBLE;
    }


    /** Whether the target is a present resolved {@link Number} payload (a numeric literal). */
    private static boolean isNumberPayload(TypedValue target)
    {
        return !target.isMissing() && target.sourceCell() == null
                && target.present() instanceof Number;
    }


    /**
     * The comparison target as a {@code Double}, read from the typed carrier (phase 3d): a missing
     * value ⇒ {@code null}; a cell-backed value reads its {@link IDataValue#getValueAsDouble()}
     * <em>exactly</em> — never through the {@code getAsDoubleCleaned} text round-trip (D84) —
     * parsing the string form only when the raw read is the carrier {@code NaN} (a character cell);
     * a resolved payload converts directly ({@link Number}) or parses its text.
     */
    static @Nullable Double targetAsDouble(TypedValue target)
    {
        if (target.isMissing())
        {
            return null;
        }
        IDataValue cell = target.sourceCell();
        if (cell != null)
        {
            // a cell-backed value carries missingIdentityOf(cell), non-null for every
            // isMissingOrInvalid() cell, so isMissing() has already answered (CJ-2 C83)
            double d = cell.getValueAsDouble();
            if (!Double.isNaN(d))
            {
                return d;
            }
            return parseOrNull(cell.getValueAsString());
        }
        // no source cell and not missing: a present payload
        Object payload = target.present();
        if (payload instanceof Number n)
        {
            return n.doubleValue();
        }
        return parseOrNull(payload.toString());
    }


    /**
     * The comparison target's literal fold (phase 3d): {@code ""} for a missing value, the cell's
     * string form for a cell-backed value, a resolved payload's {@code canonicalNumberText} when it
     * is a {@link Number} (plain, as a cell spells) and its {@code toString()} otherwise.
     */
    static String targetString(TypedValue target)
    {
        if (target.isMissing())
        {
            return "";
        }
        IDataValue cell = target.sourceCell();
        if (cell != null)
        {
            return cell.getValueAsString();
        }
        // no source cell and not missing: a present payload
        Object payload = target.present();
        if (payload instanceof Number n)
        {
            // as canonicalNeedle does: a numeric payload spells like a cell, plain
            return ExprCompiler.canonicalNumberText(n);
        }
        return payload.toString();
    }


    /** {@code Double.parseDouble}, or {@code null} when the text is not a number. */
    private static @Nullable Double parseOrNull(String text)
    {
        if (NumberText.cannotBeJavaDouble(text))
        {
            return null;
        }
        try
        {
            return Double.parseDouble(text);
        }
        catch (NumberFormatException _)
        {
            return null;
        }
    }

    // -------------------------------------------------------------------------
    // Numeric comparison (less_than / greater_than / *_or_equal_to)
    // -------------------------------------------------------------------------


    /**
     * ⭐ <b>D34 #5 — the order of a {@link MissingValue} against everything else, and what makes an
     * order comparison TOTAL</b> (phase 6c, D117). Every {@code MissingValue} sorts <b>below</b>
     * every non-missing value (#5); two of them sort by their {@linkplain MissingValue#getValue()
     * value byte} (#5-1); therefore a comparison in which either operand is a {@code MissingValue}
     * answers <b>true or false, never "no violation by default"</b> (#5-2).
     *
     * <p>
     * ⚠⚠ <b>Only a genuine {@code MissingValue} is low — a blank character cell is not.</b> That is
     * D96c's boundary, and it is the whole reason this method asks
     * {@link TypedValue#missingIdentityOf(IDataValue)} rather than
     * {@link ScalarSemantics#isMissing(IDataValue)}: the latter is the missing-<em>or</em>-empty
     * fold, and under D34 #1/#3 an empty string is a present value that happens to be positionally
     * unreadable. A present operand that simply will not read as a number keeps the shipped "no
     * violation" answer, unchanged.
     * </p>
     *
     * @param direction
     *            {@code > 0} for greater-than, {@code < 0} for less-than
     * @param orEqual
     *            whether equality satisfies the comparison
     * @return the firing rows
     */
    public static BitSet comparison(Vector lhs, Vector rhs, int rowCount, int direction,
            boolean orEqual)
    {
        return scan(lhs, rowCount, (dv, r) ->
        {
            TypedValue target = rhs.value(r);
            MissingValue lhsMissing = TypedValue.missingIdentityOf(dv);
            MissingValue rhsMissing = target.missing();
            if (lhsMissing != null || rhsMissing != null)
            {
                return orderWithMissing(lhsMissing, rhsMissing, direction, orEqual);
            }
            Double dvVal = ScalarSemantics.comparisonLhsAsDouble(dv);
            if (dvVal == null)
            {
                return false;
            }
            Double targetVal = targetAsDouble(target);
            // Step C: the four order operators carry the same tolerance as equality, or a pair
            // could be both "equal" and "less than" at once.
            return targetVal != null
                    && ScalarSemantics.compareNumericTolerant(dvVal, targetVal, direction, orEqual);
        });
    }


    /**
     * The verdict of one of the four <b>order</b> operators when at least one operand is a genuine
     * {@link MissingValue} (D34 #5/#5-1/#5-2, phase 6c). Shared by the plain, {@code date} and
     * {@code time} order families so they cannot drift — the one place the total order is written
     * down.
     *
     * <p>
     * ⛔ <b>Deliberately NOT reached by {@link #compareCells}' other consumer</b>, the
     * {@code relation=} neighbour relation of {@code has_next_corresponding_record}. EC-87's D-1
     * rules that a relation may only <em>widen</em> what "corresponds", and its D-3 that a missing
     * or blank cell keeps exactly its identity disposition <em>because</em> the comparison arm
     * answers {@code false} on it. Making that arm total would widen correspondence and suppress
     * findings — the opposite direction from D34 #5, and a population no review classified.
     * </p>
     *
     * @param lhs
     *            the left operand's missing identity, or {@code null} when it is present
     * @param rhs
     *            the right operand's missing identity, or {@code null} when it is present
     * @param direction
     *            {@code > 0} for greater-than, {@code < 0} for less-than
     * @param orEqual
     *            whether equality satisfies the comparison
     * @return the verdict — total, by construction
     */
    static boolean orderWithMissing(@Nullable MissingValue lhs, @Nullable MissingValue rhs,
            int direction, boolean orEqual)
    {
        int cmp = compareWithMissing(lhs, rhs);
        if (cmp == 0)
        {
            return orEqual;
        }
        return direction < 0 ? cmp < 0 : cmp > 0;
    }


    /**
     * ⭐ <b>The total order itself, written down ONCE</b> (D34 #5/#5-1) — the single place the
     * engine decides where a {@link MissingValue} sits relative to another operand. It delegates to
     * {@link MissingValue#compareTotal}, the one statement the engine shares with the value-level
     * where-clause matcher ({@code ValueLevelMatch}). Every consumer of the missing boundary
     * derives from this: {@link #orderWithMissing} for the four order operators,
     * {@link #equalsWithMissing} for {@code ==}/{@code !=}, membership and the length operators.
     * Trichotomy is therefore structural rather than asserted — the order and equality families
     * cannot answer contradictory things about one pair, which is exactly what they did between
     * phase 6c and this fix ({@code X == Y} true while {@code X < Y} was also true).
     *
     * @param lhs
     *            the left operand's missing identity, or {@code null} when it is present
     * @param rhs
     *            the right operand's missing identity, or {@code null} when it is present
     * @return negative / zero / positive, as {@link Integer#compare}
     */
    private static int compareWithMissing(@Nullable MissingValue lhs, @Nullable MissingValue rhs)
    {
        // #5 — every missing is below every non-missing value; #5-1 — two missings sort by their
        // value byte, and are equal iff they are the same missing. The statement itself lives in
        // MissingValue.compareTotal, shared with the value-level where-clause matcher below the
        // engine (PLAN-bugfix-vlm-matcher-missing-ne BF-C15); every caller here guards that at
        // least one side is a missing, its precondition.
        return MissingValue.compareTotal(lhs, rhs);
    }


    /**
     * ⭐ <b>D34 #5-2's EQUALITY half, and D12/D13's first site</b>: the verdict of {@code ==} when
     * at least one operand is a genuine {@link MissingValue}. Two missings are equal <b>iff they
     * are the same missing</b>; a missing equals <b>no</b> present value — the empty string
     * included (D12), in a comparison or a membership list (D13).
     *
     * <p>
     * ⚠⚠ <b>Only a genuine {@code MissingValue} reaches here — a blank character cell does not.</b>
     * Same boundary as {@link #orderWithMissing} (D96c, D120f): under D34 #1/#3 an empty string is
     * a present value, so {@code BLANK == ""} stays <b>true</b> and only a carried or computed
     * {@code MissingValue} takes this arm. That is what makes D12's *"`VAR == ""` is true for an
     * empty string and false for a `MissingValue`"* one rule rather than two.
     * </p>
     *
     * @param lhs
     *            the left operand's missing identity, or {@code null} when it is present
     * @param rhs
     *            the right operand's missing identity, or {@code null} when it is present
     * @return whether the two operands are equal under the total order
     */
    static boolean equalsWithMissing(@Nullable MissingValue lhs, @Nullable MissingValue rhs)
    {
        return compareWithMissing(lhs, rhs) == 0;
    }


    /**
     * The verdict of one <b>polymorphic temporal</b> operator ({@code date_*} / {@code time}) when
     * at least one operand is a genuine {@link MissingValue}, for all six operators at once:
     * {@code direction == 0} is the equality family ({@link #equalsWithMissing}, inverted by
     * {@code negate} for {@code date_not_equal_to}), everything else the order family
     * ({@link #orderWithMissing}).
     *
     * <p>
     * ⚠ The equality arm is the M2 half phase 6c did not carry over. Only ONE row shape moves: two
     * operands that are the <b>same</b> missing now compare <b>equal</b>, where the pre-fix path
     * answered {@code negate} (i.e. "not equal") for every missing pair. Missing-vs-present and two
     * <em>different</em> missings answered "not equal" before and still do — so the fix is the
     * trichotomy, not a widening.
     * </p>
     *
     * @param lhs
     *            the left operand's missing identity, or {@code null} when it is present
     * @param rhs
     *            the right operand's missing identity, or {@code null} when it is present
     * @param direction
     *            0 = equality, {@code > 0} greater, {@code < 0} less
     * @param orEqual
     *            whether equality satisfies a directional comparison
     * @param negate
     *            whether the equality verdict is inverted ({@code date_not_equal_to})
     * @return the verdict — total, by construction
     */
    private static boolean missingVerdict(@Nullable MissingValue lhs, @Nullable MissingValue rhs,
            int direction, boolean orEqual, boolean negate)
    {
        return direction == 0 ? negate != equalsWithMissing(lhs, rhs)
                : orderWithMissing(lhs, rhs, direction, orEqual);
    }

    // -------------------------------------------------------------------------
    // Polymorphic date comparison (date_* family)
    // -------------------------------------------------------------------------


    /**
     * Dispatches on the per-cell type: numeric↔numeric uses the {@code 1e-9} epsilon; string↔string
     * uses {@link IsoDateComparison}'s hull semantics (Q16); a numeric/ISO mix fires for every
     * direction. Missing on either side ⇒ {@code negate} — <b>except</b> under the four order
     * operators, where a genuine {@link MissingValue} takes {@link #orderWithMissing} instead.
     *
     * <p>
     * ⚠ The two missing short-circuits are the <b>absent-column contract</b> and are deliberately
     * left alone by Q16: a blank <em>left</em> operand still yields {@code negate}, so a
     * {@code date_not_equal_to} still fires on it. Q16 changes only what happens once a value
     * actually reaches the comparison — including a right operand that resolves to {@code ""}
     * rather than to {@code null}, which is the shape a merged/joined column already produces.
     * </p>
     *
     * <p>
     * ⭐ <b>Phase 6c (D117) carves exactly one case out of them.</b> Under {@code <}/{@code <=}/
     * {@code >}/{@code >=} a genuine {@code MissingValue} on either side is <em>low</em> (D34 #5)
     * and the verdict is total (#5-2). A blank or masked character cell is <b>not</b> a
     * {@code MissingValue} (D34 #1/#3, D26) — its hull is unbounded, so it keeps SPEC §5.2(4)'s
     * "false for all six" and reaches none of this. That boundary is D96c, and it is why 41 of
     * Review 1b's 60 date-ordering sites needed no guard while 19 did.
     * </p>
     *
     * <p>
     * ⚠⚠ <b>H1b (owner, 2026-09-17) narrows that last sentence for ONE operator.</b> §5.2(4)'s
     * "false for all six" is the verdict of the six <b>predicates</b>; {@code date_not_equal_to}
     * arrives as {@code direction == 0, negate == true}, and an unbounded hull now answers
     * {@code negate} in {@link IsoDateComparison#fires} — so it <b>fires</b>. That is exactly what
     * the LEFT-hand short-circuit two lines below has always done for a blank left cell, and the
     * ruling is that the two positions must agree. The four order operators and {@code ==} are
     * unchanged, so the 41 no-guard sites of Review 1b keep their verdict unless they use
     * {@code date_not_equal_to}.
     * </p>
     *
     * @param direction
     *            0 = equality, 1 = greater, -1 = less
     */
    public static BitSet dateComparison(Vector lhs, Vector rhs, int rowCount, int direction,
            boolean orEqual, boolean negate)
    {
        // HS-3 (PLAN-corej-sdtm-big-hotspots): the operand memos live for this call only — never
        // in a compiled plan, which datasets validated in parallel share
        IsoDateComparison.SideMemo left = new IsoDateComparison.SideMemo();
        IsoDateComparison.SideMemo right = new IsoDateComparison.SideMemo();
        BitSet out = dateComparison(lhs, rhs, rowCount, direction, orEqual, negate, left, right);
        IsoDateComparison.recordMemo(left);
        IsoDateComparison.recordMemo(right);
        return out;
    }


    /**
     * {@link #dateComparison(Vector, Vector, int, int, boolean, boolean)} reading its ISO operands
     * through the given per-call memos (HS-3).
     */
    static BitSet dateComparison(Vector lhs, Vector rhs, int rowCount, int direction,
            boolean orEqual, boolean negate, IsoDateComparison.SideMemo aLeft,
            IsoDateComparison.SideMemo aRight)
    {
        // The missing-LHS short-circuit stays HERE as well as inside compareCells: the right
        // operand must not be resolved for a blank left cell (a ComputedVector recomputes on every
        // call and may throw), exactly as the pre-extraction lambda ordered it. ⚠ Phase 6c widens
        // that by exactly one row shape — a left cell that is a GENUINE MissingValue under an
        // ORDER operator, where D34 #5's total order needs the right operand to answer at all.
        return scan(lhs, rowCount, (dv, r) ->
        {
            MissingValue lhsMissing = TypedValue.missingIdentityOf(dv);
            if (lhsMissing == null && ScalarSemantics.isMissing(dv))
            {
                return negate;
            }
            TypedValue target = rhs.value(r);
            MissingValue rhsMissing = target.missing();
            if (lhsMissing != null || rhsMissing != null)
            {
                return missingVerdict(lhsMissing, rhsMissing, direction, orEqual, negate);
            }
            return compareCells(dv, comparand(target), direction, orEqual, negate, true, aLeft,
                    aRight);
        });
    }


    /**
     * EC-87 — the per-pair verdict of a {@code date_*}-family comparison, extracted verbatim from
     * {@link #dateComparison}'s scan lambda so the neighbouring-record relation
     * ({@code GroupSemantics.NeighbourRelation}, the {@code relation=} kwarg of
     * {@code has_next_corresponding_record}) and the row-level comparison cannot drift apart.
     * Numeric-first ({@link ScalarSemantics#matchNumeric}), then ISO via
     * {@link IsoDateComparison#fires}; a missing left cell or a {@code null} right operand answers
     * {@code negate}; a mixed numeric/ISO shape is a violation regardless of direction.
     *
     * <p>
     * ⛔ <b>Its {@code negate}-on-missing contract is unchanged by phase 6c, on purpose.</b> The
     * order family now settles a genuine {@code MissingValue} in {@link #dateComparison} before
     * reaching here, so what is left of this path's missing answer serves the equality family and
     * the {@code relation=} neighbour relation — where EC-87's D-1/D-3 want exactly the
     * {@code false} it gives (see {@link #orderWithMissing}).
     * </p>
     *
     * <p>
     * ⚠ <b>H1b did NOT change this method</b>, deliberately. The left short-circuit above is the
     * behaviour the owner ruled <i>correct</i> (<i>"I would state this is correct when it
     * fires"</i>); what was wrong was that an unpositionable RIGHT operand — which arrives as
     * {@code ""} rather than as {@code null} and therefore misses the {@code aRhs == null} arm —
     * answered differently. The fix is one line in {@link IsoDateComparison#fires}, where a hull is
     * actually known to be unbounded. ⚑ The EC-87 {@code relation=} consumer is <b>untouched by
     * it</b>, checked rather than assumed: {@code ExprCompiler} passes {@code negate == false}
     * there, and {@code negate} is what the unbounded branch now returns — so an unpositionable
     * neighbour still answers {@code false} ("does not correspond by relation"), exactly as before.
     * ⚑ Since {@code SVY OQ9} (B5 S9, 2026-10-16) the {@code relation=} consumer no longer reaches
     * this per-pair dispatch at all: {@code ExprCompiler.neighbourRelation} chooses the arm once
     * per run from the operand columns' declared kinds (Num/Num numeric, Char/Char
     * {@link IsoDateComparison#fires}, mixed ⇒ the rule's ERROR); the {@code date_*} operators keep
     * this per-pair dispatch, which the ruling does not name.
     * </p>
     *
     * @param aLhs
     *            the left cell
     * @param aRhs
     *            the resolved right operand — a present carrier's {@link TypedValue#present()}: a
     *            {@link String} (the cell's string form, {@code ""} for a blank character cell), a
     *            {@link Number}; or {@code null} for a missing cell, written out by the caller
     * @param aDirection
     *            0 = equality, 1 = greater, -1 = less
     * @param aOrEqual
     *            whether equality satisfies a directional comparison
     * @param aNegate
     *            whether the verdict is inverted ({@code date_not_equal_to})
     * @param aMixedVerdict
     *            the answer for a malformed mixed numeric/ISO pair. The {@code date_*} operators
     *            pass {@code true} ("the row is a finding regardless of direction"); the
     *            neighbouring-record relation, whose {@code true} means "corresponds — do NOT
     *            fire", passes {@code false} so a malformed pair is still reported (review of
     *            EC-87, finding 1: reading the Check-operator verdict backwards would have turned
     *            the always-report fallback into an always-suppress one)
     * @return {@code true} when the predicate holds for the pair
     */
    public static boolean compareCells(IDataValue aLhs, @Nullable Object aRhs, int aDirection,
            boolean aOrEqual, boolean aNegate, boolean aMixedVerdict)
    {
        return compareCells(aLhs, aRhs, aDirection, aOrEqual, aNegate, aMixedVerdict, null, null);
    }


    /**
     * {@link #compareCells(IDataValue, Object, int, boolean, boolean, boolean)} reading the ISO
     * operands through per-call memos when both are given (HS-3, {@link #dateComparison}); without
     * them each operand is read afresh, exactly as
     * {@link IsoDateComparison#fires(String, String, int, boolean, boolean)} reads it.
     */
    static boolean compareCells(IDataValue aLhs, @Nullable Object aRhs, int aDirection,
            boolean aOrEqual, boolean aNegate, boolean aMixedVerdict,
            IsoDateComparison.@Nullable SideMemo aLeft, IsoDateComparison.@Nullable SideMemo aRight)
    {
        if (ScalarSemantics.isMissing(aLhs))
        {
            return aNegate;
        }
        if (aRhs == null)
        {
            return aNegate;
        }
        if (CollectedDate.of(aLhs) != null || aRhs instanceof CollectedDate)
        {
            // DS-D1: a collected value with no ISO text has an unbounded hull — the six predicates
            // false, != fires (SPEC §5.2(4), H1b) — decided before its text, which may read as ISO
            return aNegate;
        }
        Double lhsD = ScalarSemantics.tryNumericLhs(aLhs);
        Double rhsD = ScalarSemantics.tryNumericRhs(aRhs);
        if (lhsD != null && rhsD != null)
        {
            return aNegate != ScalarSemantics.matchNumeric(lhsD, rhsD, aDirection, aOrEqual);
        }
        if (lhsD == null && (rhsD == null || isIsoText(aRhs)))
        {
            String a = aLhs.getValueAsString();
            String b = aRhs.toString();
            if (aLeft == null || aRight == null)
            {
                return IsoDateComparison.fires(a, b, aDirection, aOrEqual, aNegate);
            }
            return IsoDateComparison.fires(aLeft.side(a), aRight.side(b), aDirection, aOrEqual,
                    aNegate);
        }
        // Mixed numeric/ISO — the data shape is malformed; the caller says what that means
        // (a violation regardless of operator direction for the date_* family).
        return aMixedVerdict;
    }


    /**
     * The {@code time}-type operator (SPEC §5.2 applied to time-of-day, phase 3b): dispatches
     * exactly like {@link #dateComparison} — numeric↔numeric compares numerically (a SAS
     * seconds-of-day pair) under {@code DATE_EPSILON}; string↔string goes to
     * {@link IsoTimeComparison}'s hull semantics; a mixed numeric/ISO pair fires for every
     * direction; missing on either side ⇒ {@code negate}, save for the phase-6c order carve-out
     * ({@link #orderWithMissing}, D34 #5). New surface with zero corpus users until phase 3c — the
     * {@code time()} conversion is how a comparison reaches it.
     *
     * @param direction
     *            0 = equality, 1 = greater, -1 = less
     */
    public static BitSet timeComparison(Vector lhs, Vector rhs, int rowCount, int direction,
            boolean orEqual, boolean negate)
    {
        return scan(lhs, rowCount, (dv, r) ->
        {
            MissingValue lhsMissing = TypedValue.missingIdentityOf(dv);
            if (lhsMissing == null && ScalarSemantics.isMissing(dv))
            {
                return negate;
            }
            TypedValue target = rhs.value(r);
            MissingValue rhsMissing = target.missing();
            if (lhsMissing != null || rhsMissing != null)
            {
                return missingVerdict(lhsMissing, rhsMissing, direction, orEqual, negate);
            }
            return compareTimeCells(dv, comparand(target), direction, orEqual, negate, true);
        });
    }


    /**
     * The per-pair verdict of a {@code time}-operator comparison — {@link #compareCells}' contract
     * mirrored onto the time type (same missing short-circuits, same mixed-shape fallthrough).
     */
    static boolean compareTimeCells(IDataValue aLhs, @Nullable Object aRhs, int aDirection,
            boolean aOrEqual, boolean aNegate, boolean aMixedVerdict)
    {
        if (ScalarSemantics.isMissing(aLhs))
        {
            return aNegate;
        }
        if (aRhs == null)
        {
            return aNegate;
        }
        if (CollectedDate.of(aLhs) != null || aRhs instanceof CollectedDate)
        {
            // DS-D1, as compareCells: an unreadable collected time is unpositionable
            return aNegate;
        }
        Double lhsD = ScalarSemantics.tryNumericLhs(aLhs);
        Double rhsD = ScalarSemantics.tryNumericRhs(aRhs);
        if (lhsD != null && rhsD != null)
        {
            return aNegate != ScalarSemantics.matchNumeric(lhsD, rhsD, aDirection, aOrEqual);
        }
        if (lhsD == null && (rhsD == null || isTimeText(aRhs)))
        {
            return IsoTimeComparison.fires(aLhs.getValueAsString(), aRhs.toString(), aDirection,
                    aOrEqual, aNegate);
        }
        // Mixed numeric/ISO — the data shape is malformed. ⭐ The verdict is the CALLER's, exactly
        // as {@link #compareCells}' has always been: the time OPERATOR passes {@code true} ("a
        // violation regardless of direction", the date operator's rule, SPEC §5.4). Membership
        // reads the pair in TemporalMembers, not here: a member for `in` (the disjunction of ==,
        // TN-R1), and `not in` fires on it too, as != does (EC-87 finding 1, review B MED-1).
        return aMixedVerdict;
    }


    /**
     * The {@code duration}-type operator ({@code PLAN-engine-gap-dur-order} §5, runbook W1b DO):
     * each side's cell read as a duration hull ({@link IsoDurationBounds}) and compared by
     * {@link IsoDurationComparison}'s rule — a value no duration positions (blank, junk, a date, a
     * numeric-looking {@code "5"}) is unpositionable, so all six predicates are false and
     * {@code !=} fires, from either side (runbook W1b fold, R5 B-M1: the operator has no numeric
     * arm — one made {@code "5"} against {@code P1D} fire every operator, and {@code A > B}
     * disagree with {@code B < A}); a missing on either side ⇒ {@code negate} save for the order
     * carve-out ({@link #orderWithMissing}). Reached only through the {@code duration(…)} marker or
     * the {@code duration_between} hull operand (the family is selected at compile time, never by a
     * cell's content — §6.1 Q3).
     *
     * @param direction
     *            0 = equality, 1 = greater, -1 = less
     * @param lhsCarrier
     *            whether the left side is {@code duration_between}'s own result, so its
     *            {@code lower/upper} carrier positions (R5 B-L1; a data cell never does)
     * @param rhsCarrier
     *            the same for the right side
     */
    public static BitSet durationComparison(Vector lhs, Vector rhs, int rowCount, int direction,
            boolean orEqual, boolean negate, boolean lhsCarrier, boolean rhsCarrier)
    {
        // R5 B-L6: a literal side is read once per run, not once per row
        HullSide left = HullSide.of(lhs, lhsCarrier);
        HullSide right = HullSide.of(rhs, rhsCarrier);
        return scan(lhs, rowCount, (dv, r) ->
        {
            MissingValue lhsMissing = TypedValue.missingIdentityOf(dv);
            if (lhsMissing == null && ScalarSemantics.isMissing(dv))
            {
                return negate;
            }
            TypedValue target = rhs.value(r);
            MissingValue rhsMissing = target.missing();
            if (lhsMissing != null || rhsMissing != null)
            {
                return missingVerdict(lhsMissing, rhsMissing, direction, orEqual, negate);
            }
            // present: both missing cases are answered above (CJ-2 C71) — the text reads the cell
            return IsoDurationComparison.fires(left.hull(dv.getValueAsString()),
                    right.hull(target.cell().getValueAsString()), direction, orEqual, negate);
        });
    }

    /**
     * One side of a duration comparison: a literal's hull read once ({@link ConstVector}), any
     * other side's per row — with the carrier reading of {@code duration_between}'s own result.
     */
    private static final class HullSide
    {

        private final boolean carrier;

        private final boolean constant;

        private final IsoDurationBounds.@Nullable Hull constantHull;

        private HullSide(boolean aCarrier, boolean aConstant,
                IsoDurationBounds.@Nullable Hull aConstantHull)
        {
            carrier = aCarrier;
            constant = aConstant;
            constantHull = aConstantHull;
        }


        static HullSide of(Vector v, boolean carrier)
        {
            if (v instanceof ConstVector c)
            {
                TypedValue only = c.value(0);
                return new HullSide(carrier, true, only.missing() != null ? null
                        : IsoDurationBounds.hull(only.cell().getValueAsString(), carrier));
            }
            return new HullSide(carrier, false, null);
        }


        IsoDurationBounds.@Nullable Hull hull(String text)
        {
            return constant ? constantHull : IsoDurationBounds.hull(text, carrier);
        }
    }

    /**
     * The right operand of a temporal comparison as its comparand
     * ({@code PLAN-retire-untyped-resolved-view} F3, the shape rule of its P0): a cell-sourced
     * value's cell TEXT — the ISO text is the temporal carrier (D102), and a numeric cell compares
     * through its cleaned text, never its raw double — and a resolved literal / computed value's
     * payload itself, so a {@link Number} stays a number ({@link #isIsoText} / {@link #isTimeText}
     * read a number's type, not its digits). ⛔ Only for a present carrier: every caller answers the
     * missing case first, and {@link TypedValue#present()} refuses one — for a cell-sourced carrier
     * too, which answers its cell's text through it (T2 fold M2: the former {@code sourceCell()}
     * branch read a missing cell's marker text silently).
     */
    private static Object comparand(TypedValue target)
    {
        return target.present();
    }


    /**
     * The time twin of {@link #isIsoText}: an hour-only comparand ({@code "10"}) parses as a
     * number, and without this reroute the mixed-shape branch would fire every operator on every
     * row. A string that positions as a time-of-day takes the hull reading instead.
     */
    private static boolean isTimeText(Object target)
    {
        return target instanceof String s && IsoTimeBounds.lower(s) != null;
    }


    /**
     * Q16 — whether a right operand that {@link ScalarSemantics#tryNumericRhs} parsed as a number
     * is in fact a calendar-valid ISO date, in which case the ISO reading wins.
     *
     * <p>
     * ⚠⚠ Without this, a <b>year-precision</b> comparand is hijacked by the numeric branch:
     * {@code Double.parseDouble("2026")} succeeds, the character left operand stays non-numeric,
     * and the "mixed shape ⇒ violation" fallthrough fires <b>every operator on every row</b> —
     * measured: {@code 2026-01-17} against {@code 2026} answered TRUE for all six, including
     * {@code ==} and {@code !=} simultaneously. A year is a legal partial date and must reach the
     * hull rule instead.
     * </p>
     * <p>
     * The test is deliberately narrow — only a string that is calendar-valid ISO at some precision
     * is re-routed, so a bare {@code 20260117} or a genuine SAS numeric day count still takes the
     * mixed-shape branch exactly as before.
     * </p>
     */
    private static boolean isIsoText(Object target)
    {
        return target instanceof String s && CalendarDates.isValidDate(s);
    }

    // -------------------------------------------------------------------------
    // Cross-precision part comparison (date_part_* / time_part_*)
    // -------------------------------------------------------------------------


    /**
     * Compares only the date or time part of an ISO value — of an interval, its start half's, and
     * of a duration before an end, its computed start's date ({@link #isoPart},
     * {@code PLAN-corej-iso-forms-date-portion} DP-C5). A side without the part answers as a
     * missing operand: {@code ==} silent, {@code !=} fires.
     */
    public static BitSet datePartComparison(Vector lhs, Vector rhs, int rowCount,
            boolean isTimePart, boolean negate)
    {
        return scan(lhs, rowCount, (dv, r) ->
        {
            if (ScalarSemantics.isMissing(dv))
            {
                return negate;
            }
            TypedValue rhsValue = rhs.value(r);
            if (rhsValue.missing() != null)
            {
                return negate;
            }
            Object target = comparand(rhsValue);
            Double lhsD = ScalarSemantics.tryNumericLhs(dv);
            Double rhsD = ScalarSemantics.tryNumericRhs(target);
            int code = datePartCode(dv, target, lhsD, rhsD, isTimePart, negate);
            // code: FIRE -> violation; UNDEFINED (e.g. *DTM date-only for a time-part query) ⇒
            // treat as missing, so a negated operator still fires.
            return code == FIRE || (code == UNDEFINED && negate);
        });
    }

    private static final int NO_FIRE = 0;

    private static final int FIRE = 1;

    private static final int UNDEFINED = -1;

    private static int code(boolean fires)
    {
        return fires ? FIRE : NO_FIRE;
    }


    private static int datePartCode(IDataValue dv, Object target, @Nullable Double lhsD,
            @Nullable Double rhsD, boolean isTimePart, boolean negate)
    {
        if (lhsD != null && rhsD != null)
        {
            boolean match;
            if (isTimePart)
            {
                double timePart = ((lhsD % 86_400.0) + 86_400.0) % 86_400.0;
                match = Math.abs(timePart - rhsD) < ScalarSemantics.DATE_EPSILON;
            }
            else
            {
                match = Math.floor(lhsD / 86_400.0) == Math.floor(rhsD);
            }
            return code(negate != match);
        }
        if (lhsD == null && rhsD == null)
        {
            return datePartIsoCode(dv.getValueAsString(), target.toString(), isTimePart, negate);
        }
        // Mixed — fire every direction.
        return FIRE;
    }


    private static int datePartIsoCode(String a, String b, boolean isTimePart, boolean negate)
    {
        String aPart = isoPart(a, isTimePart, true);
        String bPart = aPart == null ? null : isoPart(b, isTimePart, false);
        if (aPart == null || bPart == null)
        {
            return UNDEFINED;
        }
        return code(negate != aPart.equals(bPart));
    }


    /**
     * The date or time part of one operand of a {@code date_part} / {@code time_part} comparison,
     * or {@code null} when it has none ({@link #UNDEFINED}).
     *
     * <p>
     * Timezone-correct parts (Phase 5): a trailing offset is applied instant-preserving and the
     * value rendered in UTC <i>before</i> the {@code 'T'} split — a {@code +02:00} value's date
     * part may shift a day, and a bare time part no longer keeps the offset glued on (the
     * pre-existing {@code "13:30:00+02:00" != "13:30:00"} gap).
     * </p>
     * <p>
     * &#9873; <b>An interval is read by its start half</b>
     * ({@code PLAN-corej-iso-forms-date-portion} DP-C3 / DP-C5): the half is split off first
     * ({@link IsoDateBounds#intervalHalves}) and normalised alone, as each half of an interval is
     * (Fix #212 D2) — so {@code date_part("2003-12-15/PT2H")} is {@code 2003-12-15}, not the text
     * up to the duration's {@code T}, and {@code time_part("2003-12-15/2003-12-15T12:00")} has no
     * part (the start has no time), never the end's. A duration before an end
     * ({@code PT2H/2003-12-15T10:00}) writes no start: its date part is the computed start's
     * <b>UTC</b> day when every consistent start falls on it (DP-Q1 (b), owner 2026-11-14;
     * {@link IsoDatePortion#startBounds}), never a partial text, and it has no time part. A
     * malformed interval ({@code a/b/c}, an empty half) keeps the whole-text reading, and so does a
     * text whose first half is neither a duration nor a value the calendar places
     * ({@link IsoDateBounds#halfBound}): {@code 12/2003} is no interval of the IG's, and its part
     * stays {@code 12/2003} (RV-O23-M L-3), never {@code 12}.
     * </p>
     * <p>
     * The left operand without a time has no time part; the right one is then read as a bare time
     * ({@code time_part(X) == "12:00"}).
     * </p>
     */
    private static @Nullable String isoPart(String s, boolean isTimePart, boolean left)
    {
        String half = s;
        String @Nullable [] halves = s.indexOf('/') < 0 ? null : IsoDateBounds.intervalHalves(s);
        if (halves != null)
        {
            if (IsoDateBounds.isDurationHalf(halves[0]))
            {
                return isTimePart ? null : IsoDatePortion.startDate(s, true);
            }
            if (IsoDateBounds.halfBound(halves[0], false) != null)
            {
                half = halves[0];
            }
        }
        String utc = ScalarSemantics.normalizeToUtc(half);
        int t = utc.indexOf('T');
        if (isTimePart)
        {
            if (t >= 0)
            {
                return utc.substring(t + 1);
            }
            return left ? null : utc;
        }
        String part = t >= 0 ? utc.substring(0, t) : utc;
        return part.isEmpty() ? null : part;
    }

    // -------------------------------------------------------------------------
    // Presence (empty / not empty)
    // -------------------------------------------------------------------------


    /**
     * Missing (null/invalid/empty) ⇒ violation.
     *
     * <p>
     * ⭐ {@code PLAN-feature-merged-table-performance} P2: over a {@link ColumnVector} whose column
     * answers a {@link IColumnReader.Kind#DIRECT} reader of a STRING, DOUBLE or LONG column the
     * rows are read through that reader ({@link #emptyRows}) — no value box and no carrier per row,
     * the measured sdtm-big site ({@code empty} held 18.6 % of a run's allocation, all of it the
     * per-row carrier and the DOUBLE box). The answer is the boxed verdict ({@link #isEmptyValue}
     * of the column's own {@code getDataValue(row)}) on every row; every other vector and reader
     * keeps the boxed scan, which reads one box per row (a {@code SLOW} reader boxes on every read,
     * and a type without a typed read would box per present cell).
     * </p>
     */
    public static BitSet empty(Vector v, int rowCount)
    {
        if (v instanceof ColumnVector column)
        {
            IColumnReader reader = column.column().reader();
            if (reader.kind() == IColumnReader.Kind.DIRECT && hasTypedRead(reader.type()))
            {
                return emptyRows(reader, rowCount);
            }
        }
        return scan(v, rowCount, (dv, _) -> isEmptyValue(dv));
    }


    /** The types an {@link IColumnReader} reads present cells of without a box. */
    private static boolean hasTypedRead(DataValueType type)
    {
        return type == DataValueType.STRING || type == DataValueType.DOUBLE
                || type == DataValueType.LONG;
    }


    /**
     * {@link #empty} over a {@code DIRECT} reader of a STRING, DOUBLE or LONG column — the boxed
     * verdict {@link #isEmptyValue}{@code (getDataValue(row))} without the box, exact by the
     * reader's contract ({@code IColumnReader}, MP-T3) and the datatable's value classes alone, so
     * for any implementation of either twin:
     * <ul>
     * <li>{@code isMissing(row)} is the box's {@code isMissingOrInvalid()}, and a box that says so
     * carries a {@code MissingValue} or a NaN double (the only {@code isMissingOrInvalid()} answers
     * of the value classes), never a collection: the verdict is {@code true};</li>
     * <li>a present cell's typed read answers the box's raw value exactly or throws where the box
     * contradicts the reader's type: a STRING read is the box's text (a {@code String}'s
     * {@code getValueAsString()} is itself), so the verdict is its emptiness; a DOUBLE / LONG read
     * proves the raw a {@code Double} / {@code Long}, whose text is never empty
     * ({@code DataValueSupport.toCleanText}, {@code Long.toString}): the verdict is
     * {@code false};</li>
     * <li>a contradicting box — the typed read's {@link IllegalStateException} — is judged from
     * {@code value(row)}, exactly the box, as the boxed scan judges it
     * ({@link #presentIsEmpty}).</li>
     * </ul>
     * A row the column does not have throws {@link IndexOutOfBoundsException} where the boxed read
     * did. Proven by {@code ColumnEmptinessEquivalenceTest} over both twins' buffers.
     */
    private static BitSet emptyRows(IColumnReader reader, int rowCount)
    {
        DataValueType type = reader.type();
        BitSet result = new BitSet(rowCount);
        for (int r = 0; r < rowCount; r++)
        {
            if (reader.isMissing(r) || presentIsEmpty(reader, type, r))
            {
                result.set(r);
            }
        }
        return result;
    }


    /** {@link #emptyRows}'s verdict for a cell {@code reader} calls present. */
    private static boolean presentIsEmpty(IColumnReader reader, DataValueType type, int row)
    {
        try
        {
            if (type == DataValueType.STRING)
            {
                return reader.stringValue(row).isEmpty();
            }
            if (type == DataValueType.DOUBLE)
            {
                reader.doubleValue(row);
            }
            else
            {
                reader.longValue(row);
            }
            // the typed read answered: the raw value is a Double / Long, whose text is not empty
            return false;
        }
        catch (IllegalStateException contradiction)
        {
            // the box contradicts the reader's type: judged as the boxed scan judges it
            return isEmptyValue(reader.value(row));
        }
    }


    /**
     * {@code is_missing(x)} — true <b>only</b> for a genuine {@code MissingValue} (any identity:
     * {@code MIS}, the special missings), never for {@code ""} (a present value, D34 #1) nor for an
     * empty collection. Register D50 (owner 2026-10-05: <i>"is_missing() is for misisng and empty()
     * is for missing or \"\""</i>); until then it was {@link #empty}'s alias. An absent column
     * reads its type default (D34 #3/#4, D76a): {@code ""} ⇒ {@code false}, {@code MIS} ⇒
     * {@code true}. Reads the value's own missing identity ({@link TypedValue#isMissing}) — the
     * same decode every comparison primitive uses.
     */
    public static BitSet isMissing(Vector v, int rowCount)
    {
        BitSet result = new BitSet(rowCount);
        for (int r = 0; r < rowCount; r++)
        {
            if (v.value(r).isMissing())
            {
                result.set(r);
            }
        }
        return result;
    }


    /**
     * Emptiness for {@code empty()} (and so {@code not empty()}): a collection-valued operand (a
     * list metadata accessor such as {@code var_codelist_extended_values}, or any
     * {@code $}-list/set operation result) is empty iff it has no elements — cardinality, not the
     * string form — matching the Python engine's collection-aware {@code check_empty}
     * (set/list/dict). This resolved the NRI-008 review's F2 divergence, where the Java gate tested
     * the never-empty {@code toString()}. Scalar cells keep the {@link ScalarSemantics#isMissing}
     * contract. Reads the raw object off the already materialised {@code dv} (no second vector
     * read).
     */
    private static boolean isEmptyValue(IDataValue dv)
    {
        if (dv != null && dv.getValue() instanceof Collection<?> collection)
        {
            return collection.isEmpty();
        }
        return ScalarSemantics.isMissing(dv);
    }

    // -------------------------------------------------------------------------
    // Regex (matches_regex / not_matches_regex — unanchored .find())
    // -------------------------------------------------------------------------


    /**
     * Unanchored {@code find()}. A <b>blank</b> cell folds to {@code ""} and the pattern is
     * evaluated against it, so {@code =~ /^$/} fires on a blank (D34 #1 — an empty string is an
     * empty string).
     *
     * <p>
     * ⭐ <b>D13 / SPEC §4(4), the regex limb</b>: a genuine {@link MissingValue} is <b>not a
     * string</b> and matches <b>no</b> pattern, {@code /^$/} included — so it answers
     * {@code negate} outright instead of being probed as {@code ""}. Same D96c boundary as
     * {@link #orderWithMissing} and {@link #equalsWithMissing}: blank is present, missing is not. ⚑
     * Free on the shipped corpus — of <b>237</b> {@code =~}/{@code !~} sites exactly <b>one</b>
     * carries a pattern that matches the empty string ({@code CDISC-CG0112},
     * {@code /^\d*\.?\d*$/}), and it is already guarded by {@code not empty(--DOSTXT)}. <b>The
     * method, so the figure can be re-derived</b> — run from the rules repository:
     * {@code grep -roh '=~\|!~' rules-src/checks --include=*.yaml | wc -l}. It counts occurrences
     * of the operator token, not lines and not files (153 files carry at least one). ⚑ Re-measured
     * 2026-09-19 for the CORE-family retirement: <b>254</b> before it (17 of them under
     * {@code rules-src/checks/CORE}) and <b>237</b> after — exactly the pre-retirement non-CORE
     * total, so no surviving site moved. ⚠ The figure standing here before was <b>253</b> and did
     * <em>not</em> reproduce: the method above measures 254 on the pre-deletion tree, so the
     * paragraph understated its own point by one. The M3 survey and its commit message both said
     * 247.
     * </p>
     *
     * <p>
     * ⚠ A parenthetical "115 distinct patterns, exactly one of them empty-matching" stood here and
     * was <b>removed</b> in review round 3: three independent re-derivations of it produced 107,
     * 115 and 132, because "distinct pattern" has no settled spelling (de-escaped or not? per
     * operator or pooled? per file or per corpus?). The <b>site</b> count above reproduces under a
     * stated method, and it is the one the conclusion rests on — but only under that method: it was
     * recorded here as 253 without one and came back 254. A number that cannot be re-derived does
     * not belong in a javadoc that exists to correct a number, and neither does one whose method is
     * not written down beside it.
     * </p>
     */
    public static BitSet regexFind(Vector v, Pattern pattern, int rowCount, boolean negate)
    {
        // PLAN-merged-table-scan-operators T4: one Matcher per call, reset per row - local to the
        // call (ST-11); a DIRECT typed column read without a value box
        Matcher matcher = pattern.matcher("");
        if (v instanceof ColumnVector column)
        {
            IColumnReader reader = column.column().reader();
            if (reader.kind() == IColumnReader.Kind.DIRECT && hasTypedRead(reader.type()))
            {
                return regexRows(reader, matcher, rowCount, negate);
            }
        }
        return scan(v, rowCount, (dv, _) -> regexCell(dv, matcher, negate));
    }


    /**
     * {@link #regexFind}'s verdict for one cell: a missing cell matches no pattern, {@code /^$/}
     * included (D13, regex limb — see {@link #regexFind}'s javadoc); any other cell is searched in
     * its text, {@code ""} for an empty one. {@code matcher} is reset to the text, which is what a
     * fresh {@code pattern.matcher(text)} would be.
     *
     * @param dv
     *            the cell
     * @param matcher
     *            the call's matcher
     * @param negate
     *            {@code !~}
     * @return whether the row fires
     */
    private static boolean regexCell(IDataValue dv, Matcher matcher, boolean negate)
    {
        if (TypedValue.missingIdentityOf(dv) != null)
        {
            return negate; // D13, regex limb — see regexFind's javadoc
        }
        String s = ScalarSemantics.isMissing(dv) ? "" : dv.getValueAsString();
        return negate != matcher.reset(s).find();
    }


    /**
     * {@link #regexFind} over a {@code DIRECT} reader of a STRING, DOUBLE or LONG column — the
     * verdict of {@link #regexCell} on the row's box, without the box where the reader proves it
     * (ST-3), exact by the reader's contract and the value classes: {@code isMissing(row)} is the
     * box's {@code isMissingOrInvalid()}, and such a box has a missing identity, so the row answers
     * {@code negate} with no decode (D13); a present STRING read is the box's text (and an empty
     * text is the {@code ""} the boxed path searches); a present DOUBLE / LONG cell, and a box that
     * contradicts the reader's type, are judged from {@code value(row)} — exactly the box.
     *
     * @param reader
     *            the column's reader, {@code DIRECT}
     * @param matcher
     *            the call's matcher
     * @param rowCount
     *            the row count
     * @param negate
     *            {@code !~}
     * @return the firing rows
     */
    private static BitSet regexRows(IColumnReader reader, Matcher matcher, int rowCount,
            boolean negate)
    {
        boolean string = reader.type() == DataValueType.STRING;
        BitSet result = new BitSet(rowCount);
        for (int r = 0; r < rowCount; r++)
        {
            boolean fires;
            if (reader.isMissing(r))
            {
                fires = negate;
            }
            else if (string)
            {
                fires = regexString(reader, matcher, r, negate);
            }
            else
            {
                fires = regexCell(reader.value(r), matcher, negate);
            }
            if (fires)
            {
                result.set(r);
            }
        }
        return result;
    }


    /** {@link #regexRows}'s present STRING row: its text, or its box where that contradicts. */
    private static boolean regexString(IColumnReader reader, Matcher matcher, int row,
            boolean negate)
    {
        String s;
        try
        {
            s = reader.stringValue(row);
        }
        catch (IllegalStateException contradiction)
        {
            // a box of another type than the reader's: judged as the boxed scan judges it
            return regexCell(reader.value(row), matcher, negate);
        }
        return negate != matcher.reset(s).find();
    }

    // -------------------------------------------------------------------------
    // Affix regex (prefix_/suffix_matches_regex — anchored .matches() on a substring)
    // -------------------------------------------------------------------------


    /**
     * The {@code num(X)} conversion (R2/R10, PLAN-column-type-conformance §10): reads {@code v} as
     * a number, per cell, publishing {@link DataValueType#DOUBLE} — the type the column-type gate
     * interrogates, which is how an explicit {@code num()} satisfies the numeric direction.
     * Per-cell semantics are exactly {@link ScalarSemantics#comparisonLhsAsDouble} for a present
     * cell (a missing one is handed through first): a cell whose content does not parse (or a
     * present {@code ""}) yields the computed <b>missing</b>, {@code MIS} — never an error (§4b F1:
     * a mixed-content column such as {@code --STRESC} legitimately holds free text on some rows,
     * and {@code num()} must tolerate exactly those rows) and never {@code null}. So does
     * <b>text</b> whose parse is not finite — {@code "1e400"} (overflows to {@code +Infinity}),
     * {@code "Infinity"}, {@code "NaN"}: not a number the engine can hold, and the same text
     * {@link #isNumericCell is_numeric} answers {@code false} for ({@code SVY OQ3}, owner
     * 2026-10-16: <i>"agree to a: MIS"</i>; until then {@code num("1e400")} was {@code +Infinity}).
     * A <b>numeric</b> cell is handed through as its value, a {@code ±Infinity} payload included (a
     * Parquet / RDS / Delta cell: the ruling exempts a numeric cell). A <b>missing</b> cell yields
     * that missing — its own cell, identity kept (D85c,
     * {@code PLAN-missing-identity-nonstring-functions}): {@code num(.A)} is {@code .A}, so
     * {@code abs(num(X))} keeps {@code X}'s {@code .A} too.
     */
    public static Vector numConversion(Vector v, int rowCount)
    {
        return ComputedVector.ofKind(rowCount, DataValueType.DOUBLE, ColumnTypeGate.Kind.NUMERIC,
                null, row ->
                {
                    TypedValue tv = v.value(row);
                    if (tv.missing() != null)
                    {
                        return tv.cell();
                    }
                    return numValueOfPresent(tv.cell());
                });
    }


    /**
     * {@code num()} of one PRESENT cell — the per-row arm of {@link #numConversion}, shared with
     * the {@code num(COL)} sort key ({@code PLAN-feature-engine-language} EL1, {@code CellOrder}
     * and {@code GroupedPredicates}): the number it reads as, or the computed {@code MIS}
     * ({@link ScalarSemantics#computedMissing()}) for a cell that does not convert ({@code ""},
     * {@code "UNS"}, a text {@code ±Infinity}). A missing cell is the caller's (it keeps its own
     * identity, D85c).
     *
     * @param cell
     *            a present cell
     * @return a {@link Double}, or the computed missing cell
     */
    public static Object numValueOfPresent(IDataValue cell)
    {
        Double d = ScalarSemantics.comparisonLhsAsDouble(cell);
        if (d == null || (!Double.isFinite(d) && isTextCell(cell)))
        {
            return ScalarSemantics.computedMissing();
        }
        return d;
    }


    /**
     * Whether a present cell is a <em>text</em> cell — one whose own {@code getValueAsDouble()} is
     * the hard {@code NaN} a {@code DataValueString} answers by contract (R1), so any number read
     * from it came from parsing its string form. Not {@link #isNumericCell}, which asks whether the
     * cell's <em>content</em> parses ({@code is_numeric}); this asks what the cell <em>is</em>.
     */
    private static boolean isTextCell(IDataValue cell)
    {
        return Double.isNaN(cell.getValueAsDouble());
    }


    /**
     * The first {@code prefixLen} characters of {@code value}; the whole string when the length is
     * {@code null}, non-positive, or longer than the value (mirrors the whole string).
     */
    public static String extractPrefix(String value, @Nullable Integer prefixLen)
    {
        if (prefixLen == null || prefixLen <= 0 || value.length() < prefixLen)
        {
            return value;
        }
        return value.substring(0, prefixLen);
    }


    /**
     * The last {@code suffixLen} characters of {@code value}; the whole string when the length is
     * {@code null}, non-positive, or longer than the value (mirrors the whole string).
     */
    public static String extractSuffix(String value, @Nullable Integer suffixLen)
    {
        if (suffixLen == null || suffixLen <= 0 || value.length() < suffixLen)
        {
            return value;
        }
        return value.substring(value.length() - suffixLen);
    }

    // -------------------------------------------------------------------------
    // Substring containment (contains / starts_with / ends_with)
    // -------------------------------------------------------------------------

    private enum SubstringMode
    {
        CONTAINS, STARTS_WITH, ENDS_WITH
    }

    /**
     * Per-row needle from {@code targets.value(row)}.
     *
     * <p>
     * ⛔ <b>The retired "decision #1" fold</b>: a null/missing needle used to fold to {@code ""}, so
     * {@code s.contains("")} held and {@code contains(X, MISSINGCOL)} fired on <b>every</b> row.
     * R2-20 replaced it — a genuinely-missing needle now answers {@code false} outright. See
     * {@link #substring(Vector, Vector, int, SubstringMode, boolean)} for the ruling and its
     * consequences.
     * </p>
     */
    public static BitSet contains(Vector v, Vector targets, int rowCount)
    {
        return contains(v, targets, rowCount, false);
    }


    /**
     * {@link #contains(Vector, Vector, int)}, case-insensitively when {@code caseInsensitive}
     * ({@code contains(…, case_sensitive=false)}, CI-Q6 (a)): both sides under the upper fold,
     * through {@link CaseFold} — the answer {@code contains(upper(x), upper(needle))} gives.
     */
    public static BitSet contains(Vector v, Vector targets, int rowCount, boolean caseInsensitive)
    {
        return substring(v, targets, rowCount, SubstringMode.CONTAINS, caseInsensitive);
    }


    /**
     * {@code matches_label_template(label, template)} —
     * {@code PLAN-library-template-label-resolution} D6 (b): per row, whether the label conforms to
     * the resolved library label template
     * ({@link net.cumba.corej.core.metadata.LabelTemplateMatch#matches}). A genuine
     * {@code MissingValue} in <b>either</b> operand answers {@code false} — the substring limb's
     * contract (D13 / R2-20), so a column without a template is judged by the rule's own
     * {@code not empty(label_template(…))} guard, never by this function. A blank cell is a present
     * {@code ""} (D34 #3) and is matched as text.
     */
    public static BitSet matchesLabelTemplate(Vector labels, Vector templates, int rowCount)
    {
        // T2 review M2: the template is the same on every row of a column, so its regex is
        // compiled once per scan, not once per row.
        net.cumba.corej.core.metadata.LabelTemplateMatch.TemplateMatcher matcher = new net.cumba.corej.core.metadata.LabelTemplateMatch.TemplateMatcher();
        return scan(labels, rowCount, (dv, r) ->
        {
            TypedValue template = templates.value(r);
            if (TypedValue.missingIdentityOf(dv) != null || template.missing() != null)
            {
                return false;
            }
            Object raw = template.present();
            String label = ScalarSemantics.isMissing(dv) ? "" : dv.getValueAsString();
            return matcher.matches(label, String.valueOf(raw));
        });
    }


    /**
     * {@code starts_with} with a per-row needle: fires where the cell starts with the row's target.
     */
    public static BitSet startsWith(Vector v, Vector targets, int rowCount)
    {
        return startsWith(v, targets, rowCount, false);
    }


    /** {@link #startsWith(Vector, Vector, int)}, case-insensitively when asked (CI-Q6 (a)). */
    public static BitSet startsWith(Vector v, Vector targets, int rowCount, boolean caseInsensitive)
    {
        return substring(v, targets, rowCount, SubstringMode.STARTS_WITH, caseInsensitive);
    }


    /** {@code ends_with} with a per-row needle: fires where the cell ends with the row's target. */
    public static BitSet endsWith(Vector v, Vector targets, int rowCount)
    {
        return endsWith(v, targets, rowCount, false);
    }


    /** {@link #endsWith(Vector, Vector, int)}, case-insensitively when asked (CI-Q6 (a)). */
    public static BitSet endsWith(Vector v, Vector targets, int rowCount, boolean caseInsensitive)
    {
        return substring(v, targets, rowCount, SubstringMode.ENDS_WITH, caseInsensitive);
    }


    /**
     * Canonical string form of a resolved needle in a STRING position. A {@link Number} (a
     * numeric-literal needle, D5) renders via the canonical {@code numberText} converter so
     * {@code 100.0} probes {@code "100"} rather than {@code "100.0"}; anything else (the normal
     * String case) uses {@code toString()} verbatim.
     *
     * <p>
     * ⚑ It no longer takes a {@code null}: the retired projection {@code resolved()} answered
     * {@code null} <b>iff</b> the carrier was a genuine missing, and R2-20's arm settles that row
     * before the needle is ever rendered ({@link TypedValue#present()} refuses a missing). The
     * {@code null} branch that used to stand here — the {@code ""}-fold of "decision #1" — was
     * therefore not merely retired but unreachable.
     * </p>
     */
    private static String canonicalNeedle(Object raw)
    {
        if (raw instanceof Number n)
        {
            return ExprCompiler.canonicalNumberText(n);
        }
        return raw.toString();
    }


    /**
     * ⭐⭐ <b>R2-20 / D13, the substring limb</b> (owner, 2026-09-17): <i>"all three return false
     * once one (or more) parameter is missing."</i> {@code contains} / {@code starts_with} /
     * {@code ends_with} are the fifth, sixth and seventh sites of D13's principle — <b>a
     * {@link MissingValue} is not a string</b> — joining {@link #regexFind}, {@link #isMember} and
     * the {@code len()} builtin ({@code BuiltinFunctions}, D13's len limb). A genuine missing in
     * <b>either</b> operand answers <b>false</b> outright, and its negation {@code not contains(…)}
     * therefore fires.
     *
     * <p>
     * ⚠⚠ <b>The boundary is {@link TypedValue#missingIdentityOf} / {@link TypedValue#missing()},
     * never {@link ScalarSemantics#isMissing}</b> — that is D96c, and it is load-bearing. A
     * blank/empty character cell is <b>not</b> missing: it is the empty string (D34 #1/#3), and
     * {@code "".contains("")} is legitimately <b>true</b>. The {@code isMissing} fold below is the
     * <em>blank</em> fold and survives untouched; this arm sits in front of it and keys on the
     * genuine identity only. Widening it to {@code isMissing} reds the blank controls in
     * {@code SubstringMissingLimbTest} — <b>both</b> overloads' subject halves and the needle half,
     * each measured as a sabotage. ⚠ The vector-needle subject row had to be ADDED for that: with
     * only the literal-needle rows present the widening was GREEN, which is a failed experiment,
     * not a passing one.
     * </p>
     *
     * <p>
     * ⚠ <b>The consequence, stated so nobody rediscovers it</b>: {@code not contains(X, MISSING)}
     * now fires on <b>every</b> row, where before the ruling the <em>un</em>-negated
     * {@code contains(X, MISSING)} did (the retired "decision #1" {@code ""}-fold made
     * {@code s.contains("")} hold everywhere). The owner accepted this: the gain is consistency
     * with D13's other four sites, not removal of the fire-on-every-row shape, and
     * {@code not empty(...)} remains the author's guard either way. Of 148 substring sites in
     * {@code rules-src/checks}, <b>54</b> are negated — but the change is free on the corpus
     * (below), so none of them moves.
     * </p>
     *
     * <p>
     * ⚑ <b>Corpus exposure: zero, re-derived 2026-09-17.</b> Of those 148 sites <b>0</b> carry an
     * empty-string needle and <b>0</b> carry a needle that can be missing — the 20 whose needle is
     * not a bare literal are all {@code upper("<literal>")}. ⚠ So "0 non-literal needles" as
     * originally filed is wrong as written and right in its conclusion: what matters is that no
     * needle reads a column or a {@code $}-operation. Note also that a missing <em>subject</em>
     * moves only when the needle is {@code ""}: for a non-empty needle the old {@code ""}-fold
     * already answered {@code negate} by a different route ({@code "".contains("ABC")} is false).
     * </p>
     *
     * <p>
     * ⛔ <b>(a) The collection branch takes the same rule</b>: a genuinely-missing needle answers
     * {@code negate} before {@link #membershipOperand} is consulted, so the {@code $}-operation
     * membership arm cannot disagree with the scalar one. <b>(b) A missing ELEMENT inside the
     * collection is a different position and is deliberately OUT OF SCOPE</b> (owner): it simply
     * does not match the needle — {@link #containsElement} compares each present element's own text
     * and never a missing element's display string ({@code D34 #5-2}), and no element is
     * {@code null} (register {@code NNL §1}) — and it does not make the whole call false.
     * </p>
     */
    private static BitSet substring(Vector v, Vector targets, int rowCount, SubstringMode mode,
            boolean caseInsensitive)
    {
        // PLAN-engine-operand-carrier-allocation CC-3: only a CONTAINS probe of an operand that
        // can hold a collection reads the row a second time (membershipOperand); a vector that
        // carries cells answers its cell's text there, never a collection, so its row is read once
        boolean collectionCapable = mode == SubstringMode.CONTAINS && !v.carriesCells();
        return scan(v, rowCount, (dv, r) ->
        {
            TypedValue needleValue = targets.value(r);
            if (TypedValue.missingIdentityOf(dv) != null || needleValue.missing() != null)
            {
                // R2-20 / D13, the substring limb — see this method's javadoc, above. Both
                // operands are tested on the GENUINE-missing boundary (D96c); a blank cell is a
                // present "" and falls through to the literal probe below.
                return false;
            }
            // present: the missing row returned above
            Object raw = needleValue.present();
            // runbook W4 E6b: the needle is ONE value — a list there (known only at run time;
            // stage A refuses the typed one at load) is the rule's ERROR with stage A's sentence,
            // never its rendering probed as text ("[a, b]": silently false before)
            // (an inline instanceof, no capturing lambda per row - W4 fold R5 P2-L3)
            if (raw instanceof Collection<?>)
            {
                throw new net.cumba.corej.core.expr.RuleDefinitionException(
                        ListArgument.needle(needleFunction(mode), "a list"));
            }
            // D5: a numeric-literal needle resolves to a boxed Number; render it canonically so
            // contains(CODE, 100) probes "100" (not "100.0"). A String needle (column / quoted
            // literal) is unchanged — canonicalNeedle returns it verbatim.
            String needle = canonicalNeedle(raw);
            Collection<?> asCollection = collectionCapable ? membershipOperand(v, r) : null;
            if (asCollection != null)
            {
                return containsElement(asCollection, needle, caseInsensitive);
            }
            String s = ScalarSemantics.isMissing(dv) ? "" : dv.getValueAsString();
            if (caseInsensitive)
            {
                // CI-Q6 (a): the upper fold on both sides, without a folded copy below the limit
                return switch (mode)
                {
                case CONTAINS -> CaseFold.contains(s, needle);
                case STARTS_WITH -> CaseFold.startsWith(s, needle);
                case ENDS_WITH -> CaseFold.endsWith(s, needle);
                };
            }
            return switch (mode)
            {
            case CONTAINS -> s.contains(needle);
            case STARTS_WITH -> s.startsWith(needle);
            case ENDS_WITH -> s.endsWith(needle);
            };
        });
    }


    /** The registered name of a substring probe ({@link #substring}'s mode). */
    private static String needleFunction(SubstringMode mode)
    {
        return switch (mode)
        {
        case CONTAINS -> "contains";
        case STARTS_WITH -> "starts_with";
        case ENDS_WITH -> "ends_with";
        };
    }


    /**
     * EC-28(a) / Fix #131 — the COLLECTION operand of a {@code contains} probe, or {@code null}.
     * membership, not a substring probe.
     *
     * <p>
     * This mirrors the Python reference engine, whose {@code contains} routes through
     * {@code is_in(needle, cell)} = Python's polymorphic {@code in}
     * ({@code check_operators/helpers.py:275-283}): against a {@code str} cell that is a substring
     * test, against a {@code list}/{@code set} cell it is membership. Java previously rendered the
     * collection with {@code getValueAsString()} and probed the resulting {@code "[Y, N]"} text, so
     * {@code not contains "Y"} was silenced by any embedding element ({@code "YES"}) —
     * under-reporting, plus a silent parity divergence.
     * </p>
     *
     * <p>
     * Deliberately CONTAINS-only: {@code starts_with} / {@code ends_with} have no list branch in
     * the Python operator either, so they keep the rendered-string behaviour. A collection reaches
     * this path from a {@code $}-operation reference materialised by
     * {@code ExprCompiler.variableVector}; a case-insensitive comparison is written by the author
     * on both sides ({@code upper(X) in upper($v)}, SVY OQ6), each fold applied element-wise by
     * {@code BuiltinFunctions.caseFold} before the values meet here, so a plain {@code equals}
     * against the needle is the whole comparison.
     * </p>
     *
     * <p>
     * {@link #substring} asks only when {@code v} can hold a collection: a vector that
     * {@linkplain Vector#carriesCells() carries cells} has a cell carrier on every row, whose
     * {@code present()} is the cell's text — a {@code String}, never a {@code Collection} — so this
     * answered {@code null} for it after reading the row a second time
     * ({@code PLAN-engine-operand-carrier-allocation} CC-3).
     * </p>
     *
     * <p>
     * The CONTAINS-only restriction is the caller's: {@link #substring} asks only for a
     * {@code CONTAINS} probe ({@code collectionCapable}), so this method takes no mode.
     * </p>
     *
     * @return the collection to test membership against, or {@code null} when this row's operand is
     *         not a collection — the caller then runs the ordinary substring logic.
     */
    private static @Nullable Collection<?> membershipOperand(Vector v, int row)
    {
        TypedValue value = v.value(row);
        return value.missing() == null && value.present() instanceof Collection<?> col ? col : null;
    }


    /**
     * Exact membership of the <b>present</b> {@code needle} in {@code col}: a present element by
     * its own text; a missing element ({@link MemberSet#missingIdentityOfMember}) never matches — a
     * present needle is not a missing ({@code D34 #5-2}: two values are equal iff the same missing
     * or the same present value; {@code D81}: membership is a disjunction of that equality). No
     * element is {@code null}: the collection is an operation result that passed the list's
     * birth-site {@code ListValueGuard} (register {@code NNL §1}).
     *
     * <p>
     * ⚠ Corrected by {@code PLAN-no-null-list-elements} review round 1 (M-1,
     * {@code FINDINGS-unowned-residuals} §E): this compared {@code needle.equals(item.toString())}
     * for every element, and {@code MissingValue.MIS.toString()} is {@code "."} — so a present
     * {@code "."} needle matched a {@code MIS} element, contradicting (b) of {@link #substring}'s
     * javadoc (<i>"it simply does not match the needle"</i>).
     * </p>
     */
    private static boolean containsElement(Collection<?> col, String needle,
            boolean caseInsensitive)
    {
        for (Object item : net.cumba.corej.core.exec.ListValueGuard.elements(col))
        {
            if (MemberSet.missingIdentityOfMember(item) == null
                    && (caseInsensitive ? CaseFold.equalsFolded(needle, item.toString(), true)
                            : needle.equals(item.toString())))
            {
                return true;
            }
        }
        return false;
    }


    /**
     * {@code contains_any(x, list)} ({@code PLAN-engine-gap-list-elementwise} §6.1 Q1 (b), runbook
     * W1b LE1′): per row, whether {@code x} contains <b>any</b> element of {@code list} as a
     * substring — the {@link #substring} kernel's {@code CONTAINS} arm once per element. The edges
     * (runbook R2, coordinator D5) are each {@code contains}' own: a genuinely missing {@code x} or
     * a missing {@code list} answers {@code false} (R2-20 / D13); a missing element never matches
     * and does not make the call false ({@link #substring}'s (b), NNL §1); {@code []} answers
     * {@code false}; an element {@code ""} matches every present {@code x} (D34 #1); a numeric
     * element renders as {@link #canonicalNeedle} renders a numeric needle; no case folding
     * ({@code upper()} on both sides). A blank {@code x} is a present {@code ""} (D96c).
     *
     * <p>
     * ⛔ {@code x} is a string: a list there is <b>not</b> {@code contains}' membership arm
     * ({@link #membershipOperand}) but the rule's ERROR, as a scalar {@code list} is — stage A
     * refuses both at load wherever it types the operand; this is the run-time twin for an operand
     * it cannot type (D35 "written wrong").
     * </p>
     *
     * <p>
     * The rendered needles of a list are computed once per list <b>object</b> and reused while the
     * next row hands the same object — a dataset-level list ({@link ConstVector}) is rendered once
     * per evaluation, a per-row list once per row.
     * </p>
     *
     * @param x
     *            the per-row subject
     * @param list
     *            the list operand, dataset-level or per row
     * @param rowCount
     *            the run's row count
     * @return the rows on which {@code x} contains an element
     * @throws net.cumba.corej.core.expr.RuleDefinitionException
     *             for a list at {@code x} or a present non-list at {@code list}
     */
    public static BitSet containsAny(Vector x, Vector list, int rowCount)
    {
        return containsAny(x, list, rowCount, false);
    }


    /**
     * {@link #containsAny(Vector, Vector, int)}, case-insensitively when {@code caseInsensitive}
     * ({@code contains_any(…, case_sensitive=false)}, CI-Q6 (a)): each element under
     * {@link CaseFold#contains}, the upper fold on both sides.
     */
    public static BitSet containsAny(Vector x, Vector list, int rowCount, boolean caseInsensitive)
    {
        NeedleCache needles = new NeedleCache();
        return scan(x, rowCount, (dv, r) ->
        {
            TypedValue xValue = x.value(r);
            if (xValue.missing() == null && xValue.present() instanceof Collection<?>)
            {
                throw new net.cumba.corej.core.expr.RuleDefinitionException(CONTAINS_ANY
                        + "(x, list) takes a string at x, not a list — a list at x is no"
                        + " membership test here");
            }
            TypedValue listValue = list.value(r);
            if (TypedValue.missingIdentityOf(dv) != null || listValue.missing() != null)
            {
                // R2-20 / D13: a genuine missing in either operand answers false (D96c boundary)
                return false;
            }
            String[] probes = needles.of(listValue.present());
            String s = ScalarSemantics.isMissing(dv) ? "" : dv.getValueAsString();
            for (String needle : probes)
            {
                if (caseInsensitive ? CaseFold.contains(s, needle) : s.contains(needle))
                {
                    return true;
                }
            }
            return false;
        });
    }

    /** The registered name of {@link #containsAny}, for its messages. */
    private static final String CONTAINS_ANY = "contains_any";

    /**
     * The rendered present elements of the last list {@code contains_any} read, keyed by the list
     * object's identity (one evaluation's scan only — never shared across runs).
     */
    private static final class NeedleCache
    {

        private @Nullable Object list;

        private String[] needles = new String[0];

        String[] of(@Nullable Object resolved)
        {
            if (resolved == list)
            {
                return needles;
            }
            if (!(resolved instanceof Collection<?> col))
            {
                throw new net.cumba.corej.core.expr.RuleDefinitionException(
                        CONTAINS_ANY + "(x, list) takes a list at list, not the scalar " + resolved
                                + " — write a one-element list [\"…\"], or contains(x, value)");
            }
            List<String> out = new java.util.ArrayList<>(col.size());
            for (Object item : net.cumba.corej.core.exec.ListValueGuard.elements(col))
            {
                TypedValue element = ElementwiseLift.element(item, DataValueType.STRING);
                if (element.missing() == null)
                {
                    out.add(canonicalNeedle(element.present()));
                }
            }
            list = resolved;
            needles = out.toArray(new String[0]);
            return needles;
        }
    }

    // -------------------------------------------------------------------------
    // Membership (is_contained_by / is_not_contained_by [/ case-insensitive])
    // -------------------------------------------------------------------------

    /**
     * ⭐ Phase 6b — <b>D81: {@code in} IS a disjunction of {@code ==}</b>, so this probe routes
     * through {@link #isMember}, the same per-member decision tree the equality operator runs
     * ({@link #equalsTypedAware}'s two arms, vectorised over the member set). Everything ruled for
     * {@code ==} reaches membership by construction: the Step C tolerance (D64, via the numeric arm
     * — D81c's linear scan, since tolerant equality is not hashable), the missing-fold semantics,
     * numeric-vs-character handling. {@code Primitives} thereby loses its second comparison path
     * (D81a/D81e): the old probe was a bare {@code set.contains(getValueAsString())} that never
     * entered numeric mode, so a numeric-typed cell could disagree with {@code ==} against the very
     * same member.
     *
     * <p>
     * A case-insensitive membership is the author's (D81d(ii) after SVY OQ6): a fold written on
     * both sides, {@code upper(X) in upper($v)}, each a plain function evaluated before the values
     * meet here — the comparison itself is exact (B5 review ② L3 retired the dead
     * {@code caseInsensitive} flag every caller passed as {@code false}).
     * </p>
     *
     * <p>
     * ⛔ The two shapes D81d EXCLUDES from this desugaring stay their own operations:
     * <b>collection-LHS membership</b> — {@link #listMembership} (the accessor-list LHS,
     * {@code CDISC-CG0001}) and {@code ExprCompiler.compileTupleMembership} (the composite-key LHS,
     * {@code FDA/PMDA-SD0065}, {@code FDA/PMDA-SD1023}, {@code FDA-SE2259}, {@code PMDA-SD1143},
     * {@code CDISC-SEND-0224/-0333}) — a well-typed operation over a {@code list<T>} left operand,
     * not sugar for {@code ==}.
     * </p>
     *
     * <p>
     * ⭐ <b>The right-hand side is a {@link MemberSet}, never a {@code Set<String>}</b>
     * ({@code PLAN-member-set-identity-hardening}, owner 2026-09-25: <i>"route all four"</i>). A
     * string set is a <b>rendering</b>, and a rendering of a {@link MissingValue} member
     * ({@code "."}) collides with a present {@code "."} cell — the {@code JKM R5} class. Taking a
     * {@link MemberSet} here makes identity a property of the <b>type</b>: no caller can hand this
     * method a rendered member set, so "no set can contain a missing today" is no longer the
     * argument that keeps membership correct.
     * </p>
     *
     * <p>
     * ⭐ {@code PLAN-merged-table-scan-operators} T3: the members are prepared once per call
     * ({@link MemberProbe}: the numeric arm's texts parsed once into a {@code double[]} when the
     * first probe enters that arm, no parse per row and member), and over a {@link ColumnVector}
     * whose {@link IColumnReader} is {@code DIRECT} with a typed read the rows are read without a
     * value box ({@link MemberProbe#memberRow}); every other operand keeps the boxed scan over the
     * prepared members ({@link #isMember(IDataValue, MemberProbe)}). Proven row by row, verdict and
     * route, against the unchanged {@link #isMember(IDataValue, MemberSet)} by
     * {@code MembershipRouteEquivalenceTest}.
     * </p>
     */
    public static BitSet membership(Vector v, MemberSet set, int rowCount, boolean negate)
    {
        // PLAN-merged-table-scan-operators T3: the members prepared once per call (no parse per
        // row and member), a DIRECT typed column read without a value box
        return membership(v, new MemberProbe(set), rowCount, negate);
    }


    /**
     * {@link #membership} against members prepared for this call ({@link MemberProbe}): the reader
     * route ({@link #membershipRows}) over a {@code DIRECT} STRING, DOUBLE or LONG reader, else the
     * boxed scan. Package-private so a test can hand in the probe and read what the call prepared
     * ({@link MemberProbe#isPrepared}).
     *
     * @param v
     *            the probed vector
     * @param probe
     *            the members, local to this call (ST-11)
     * @param rowCount
     *            the row count
     * @param negate
     *            {@code not in}
     * @return the firing rows
     */
    static BitSet membership(Vector v, MemberProbe probe, int rowCount, boolean negate)
    {
        if (v instanceof ColumnVector column)
        {
            IColumnReader reader = column.column().reader();
            if (reader.kind() == IColumnReader.Kind.DIRECT && hasTypedRead(reader.type()))
            {
                return membershipRows(reader, probe, rowCount, negate);
            }
        }
        return scan(v, rowCount, (dv, _) -> negate != isMember(dv, probe));
    }


    /**
     * {@link #membership} over a {@code DIRECT} reader of a STRING, DOUBLE or LONG column:
     * {@link MemberProbe#memberRow} per row.
     *
     * @param reader
     *            the column's reader, {@code DIRECT}
     * @param probe
     *            the members, prepared once
     * @param rowCount
     *            the row count
     * @param negate
     *            {@code not in}
     * @return the firing rows
     */
    private static BitSet membershipRows(IColumnReader reader, MemberProbe probe, int rowCount,
            boolean negate)
    {
        DataValueType type = reader.type();
        BitSet result = new BitSet(rowCount);
        for (int r = 0; r < rowCount; r++)
        {
            if (negate != probe.memberRow(reader, type, r))
            {
                result.set(r);
            }
        }
        return result;
    }

    /**
     * A {@link MissingValue} standing as a <b>component</b> of a composite value — an element of a
     * {@code tuple(…)} key or its reference set, a {@code not contains_all} source / required /
     * token member, a group-unit stamp component — kept as an <b>identity</b>, never as a string.
     *
     * <p>
     * ⭐ {@code PLAN-member-set-identity-hardening} (review round 2, M1). The first identity fix
     * rendered a missing component as a control-character token string; the string then leaked into
     * report text when such a set is an {@code Output_Variables} {@code $}-reference, and a token
     * is still a <b>string</b>, which a present value could in principle spell. This record cannot
     * collide with any present value (a present component is a {@code String}), compares equal only
     * to the same marker ({@code D11}, {@code D34 #5-2}; {@code MIS} ≠ {@code MIS_A}), and renders
     * as the marker the report prints ({@code "."}, {@code ".A"}, …) — so a {@code $}-tuple set
     * prints {@code [W1, .]}.
     * </p>
     *
     * @param marker
     *            the component's missing identity
     */
    public record MissingMember(MissingValue marker)
    {

        /** The marker, exactly as a report prints a missing cell. */
        @Override
        public String toString()
        {
            return marker.toString();
        }
    }


    /**
     * A present <b>numeric</b> cell standing as a member of a {@code distinct} value set or as a
     * component of a tuple key — kept as its <b>exact</b> value, never as its rendering.
     *
     * <p>
     * ⭐ {@code PLAN-in-cell-member-exact-value} P1b, CM-1 (b′) (owner 2026-11-03: <i>"(b′) exact
     * key identity" is agreed</i>; re-ruled 2026-11-05: <i>"CM-1: agreed to (b′) and str(AESEQ) in
     * a rule."</i>). A numeric cell used to become its text ({@code getValueAsString()}, the
     * cleaned rendering), so {@code 4.9999999999994} and {@code 5} were one tuple key and a member
     * {@code 5e-14} (rendered {@code "0"}) met the probe {@code 0.0}, where {@code ==} says no.
     * Equality is the cell's {@code GroupKey} identity ({@link GroupKeyPolicy#keyIdentity}): exact
     * (register {@code D64h}), {@code -0.0} and {@code 0.0} one key ({@code D84}), a {@code LONG 2}
     * and a {@code DOUBLE 2.0} one key ({@code D99b}), a {@code long} beyond 2^53 its exact
     * {@code Long}. A {@code NumberMember} never equals a {@code String}: a numeric key component
     * and a character one do not meet (char ≠ num, {@code D4-R1}) — a rule reading a numeric
     * {@code --SEQ} against the character {@code IDVARVAL} writes the conversion,
     * {@code str(AESEQ)}.
     * </p>
     *
     * <p>
     * {@link #toString()} is the cell's text exactly as the member rendered before (its
     * {@code getValueAsString()}), so every <b>text</b> reader — the report's rendering of a set,
     * {@link #keyComponent} and the set operations, {@code contains}, a STRING probe, the
     * case-folded members — sees what it saw before. Two readers read the number: the classifier of
     * {@link MemberSet#of} (the exact double into {@link CellNumbers}, so a single-column
     * {@code in} answers as {@code ==}, D81) and {@link #tupleComponent} (the identity, so a tuple
     * key is exact).
     * </p>
     */
    public static final class NumberMember
    {

        private final Object identity;

        private final double value;

        private final String text;

        private NumberMember(Object identity, double value, String text)
        {
            this.identity = identity;
            this.value = value;
            this.text = text;
        }


        /**
         * The member a present numeric cell stands as, or {@code null} for any other cell (a
         * missing one, a character one).
         *
         * @param cell
         *            the cell
         * @return the member, or {@code null}
         */
        public static @Nullable NumberMember of(IDataValue cell)
        {
            if (TypedValue.missingIdentityOf(cell) != null || !(cell.getValue() instanceof Number))
            {
                return null;
            }
            Object identity = GroupKeyPolicy.FOLD_BLANK_KEYS.keyIdentity(cell);
            if (!(identity instanceof Double) && !(identity instanceof Long))
            {
                return null;
            }
            String text = cell.getValueAsString();
            return new NumberMember(identity, cell.getValueAsDouble(), text == null ? "" : text);
        }


        /**
         * The cell's exact value, as {@code ==} reads a cell-backed target.
         *
         * @return the value
         */
        public double value()
        {
            return value;
        }


        @Override
        public boolean equals(@Nullable Object other)
        {
            return this == other
                    || (other instanceof NumberMember member && identity.equals(member.identity));
        }


        @Override
        public int hashCode()
        {
            return identity.hashCode();
        }


        /**
         * The member as a cell for a reader that computes on it (a lifted kernel, T2 fold L4): its
         * exact number (the identity: a {@code Double}, or a {@code Long} beyond 2^53 kept exactly)
         * with the member's text — never the cleaned text read back as a number.
         *
         * @return the cell
         */
        IDataValue cell()
        {
            return DataValues.rendered((Number) identity, text);
        }


        /** The cell's text, exactly as the member rendered before — never its identity. */
        @Override
        public String toString()
        {
            return text;
        }
    }

    /**
     * The tuple-key component of a raw member ({@code tuple(…) [not] in …}, site 4 of
     * {@code PLAN-in-cell-member-exact-value}): a {@link NumberMember} as itself — compared by its
     * exact identity, never its text (CM-1 (b′)) — a {@link List} component by component, any other
     * member as its {@linkplain #keyComponent key component}.
     *
     * @param item
     *            a raw member, never {@code null} (register {@code NNL §1})
     * @return the component — a {@link NumberMember}, a {@link MissingMember}, a {@code String} or
     *         a list of them
     */
    public static Object tupleComponent(Object item)
    {
        if (item instanceof NumberMember)
        {
            return item;
        }
        if (item instanceof List<?> tuple)
        {
            List<Object> components = new java.util.ArrayList<>(tuple.size());
            for (Object component : net.cumba.corej.core.exec.ListValueGuard.elements(tuple))
            {
                components.add(tupleComponent(component));
            }
            return java.util.Collections.unmodifiableList(components);
        }
        return keyComponent(item);
    }


    /**
     * The composite-key component of a raw member: a missing member (see
     * {@link MemberSet#missingIdentityOfMember}) as its {@link MissingMember}, a {@link List} (a
     * tuple) as the list of its components' key components (structural, runbook W7 — I6), any other
     * member as {@code toString()} — a {@link NumberMember} as its text: the set operations compare
     * texts, only a tuple key reads the identity ({@link #tupleComponent}). A member is never
     * {@code null} (register {@code NNL §1}: the list it came from passed the
     * {@code ListValueGuard} at its birth site).
     *
     * @param item
     *            a raw member
     * @return the component — a {@link MissingMember} or a {@code String}
     */
    public static Object keyComponent(Object item)
    {
        MissingValue missing = MemberSet.missingIdentityOfMember(item);
        if (missing != null)
        {
            return new MissingMember(missing);
        }
        if (item instanceof List<?> tuple)
        {
            // Runbook W7 (PLAN-distinct-function D-W7-11, residual I6): a tuple element — a
            // distinct([A, B]) composite, a tuple(…) value carried into a $-list — is the list of
            // its components' key components, compared structurally by List.equals; never its
            // rendering, under which [S1, MIS] and [S1, "."] were one member and ["A, B", "C"]
            // met ["A", "B, C"]. Minus.setElement applies the same rule to a set operation.
            List<Object> components = new java.util.ArrayList<>(tuple.size());
            for (Object component : net.cumba.corej.core.exec.ListValueGuard.elements(tuple))
            {
                components.add(keyComponent(component));
            }
            return java.util.Collections.unmodifiableList(components);
        }
        return item.toString();
    }

    /**
     * A membership right-hand side that keeps a {@link MissingValue}'s <b>identity</b> instead of
     * rendering it into a string.
     *
     * <p>
     * ⭐⭐ <b>Why identity and not a rendering</b> ({@code PLAN-joined-value-accessor} §2b, owner
     * 2026-09-21: <i>"A MissingValue is a value and can be in a list, therefore the check if a
     * MissingValue is in a list is a valid check"</i>). Every set-builder for a data-derived
     * membership right-hand side used {@code item.toString()}, and {@code MissingValue.toString()}
     * renders its display string — so a {@code MIS} member would have become {@code "."}, and a
     * <b>present</b> text cell holding a literal {@code "."} would have matched it. That is the
     * collision class {@code JKM R5} eliminated from join keys; this type keeps it out of member
     * sets for the same reason: a sealed identity <b>cannot</b> collide, a rendering merely is
     * unlikely to.
     * </p>
     *
     * <p>
     * ⭐ <b>Every membership right-hand side is built through this type</b>
     * ({@code PLAN-member-set-identity-hardening}, owner 2026-09-25: <i>"route all four"</i>): the
     * {@code ${*}} wildcard, the list-valued metadata accessor, the per-row VLM accessor, the
     * per-row binding, and the {@code $}-reference result — and {@link #membership} /
     * {@link #listMembership} accept nothing else. The four non-wildcard builders used to render
     * {@code item.toString()} and were left so because <i>"none can receive a missing today"</i> —
     * a reachability argument, which is the shape that hid {@code isMember}'s blanket early return
     * for months. It is now a property of the type, pinned per builder by
     * {@code MemberSetBuilderIdentityTest}.
     * </p>
     *
     * <p>
     * ⭐ No member is ever {@code null} (register {@code NNL §1},
     * {@code PLAN-no-null-list-elements}): every list a builder classifies passed the
     * {@code ListValueGuard} at its birth site ({@code ConstVector.of} for a operation result,
     * {@code ConstVector.of} for a constant list) or was built null-free per row. A member is a
     * present value or a {@code MissingValue} — the fold of a {@code null} to {@code ""} that stood
     * here is gone with the {@code null}s.
     * </p>
     *
     * <p>
     * ⭐ <b>A numeric cell member keeps its exact value</b>
     * ({@code PLAN-in-cell-member-exact-value}, D81 / D84). {@code ==} compares a numeric probe
     * against a cell-backed target's exact double, never its rendering (the cleaned text:
     * {@code 5e-14} renders {@code "0"}). So a present numeric cell contributes its text to
     * {@link #present()} — every textual reader sees exactly what it saw before — <b>and</b> its
     * exact double to {@link #cellNumbers()}, whose {@linkplain CellNumbers#numericTexts numeric
     * view} is {@code present} <b>minus</b> the texts contributed only by numeric cells: the
     * numeric arm of {@link #isMember(IDataValue, MemberSet)} compares the probe against the cells'
     * values and the remaining texts, never against a cell's text (whose parse is the lossy
     * round-trip D84 forbids). A number PAYLOAD member is its canonical text, as {@code ==} renders
     * it; that text parses back to the same double.
     * </p>
     *
     * @param present
     *            the members that are real values, folded for case-insensitivity by the caller —
     *            every text, a numeric cell's rendering included
     * @param missing
     *            the members that are {@link MissingValue}s, by identity
     * @param cellNumbers
     *            the exact values of the numeric cell members and the numeric view of the texts
     *            ({@link CellNumbers#NONE} for a set without a numeric cell)
     */
    public record MemberSet(Set<String> present, Set<MissingValue> missing, CellNumbers cellNumbers)
    {

        /**
         * ⚠ Both components are copied to immutable sets: a record over a mutable collection is a
         * value in name only, and SpotBugs says so (`EI_EXPOSE_REP`/`EI_EXPOSE_REP2`, 4 findings on
         * the first version of this type — two per component, for storing it and for handing it
         * back).
         */
        public MemberSet
        {
            // Set.copyOf REJECTS a null element — consistent with NNL §1: no member is null, and
            // {@link #of} never produces one, so this is a future-caller guard, not a live path.
            present = Set.copyOf(present);
            missing = Set.copyOf(missing);
            java.util.Objects.requireNonNull(cellNumbers, "cellNumbers");
        }


        /**
         * A member set without numeric cell members (every present member a text).
         *
         * @param present
         *            the present members
         * @param missing
         *            the missing members, by identity
         */
        public MemberSet(Set<String> present, Set<MissingValue> missing)
        {
            this(present, missing, CellNumbers.NONE);
        }


        /**
         * Classifies a collection of raw member objects, keeping any {@link MissingValue} by
         * identity.
         *
         * @param items
         *            the raw members (an operation result, a resolved list, a grouped row's values)
         * @return the classified set
         */
        public static MemberSet of(Iterable<?> items)
        {
            // ⚠ Neither set keeps insertion order (present: a HashSet, not LinkedHashSet; missing:
            // an EnumSet): the canonical constructor copies both through Set.copyOf, which
            // discards insertion order anyway, and nothing here depends on it — `contains` and the
            // numeric linear scan are both order-free. The first version used LinkedHashSet out of
            // habit from the builders it replaced (terminal review, LOW-5).
            //
            // ⭐ CM-5 of PLAN-in-cell-member-exact-value: ONE classifier for every item. A present
            // cell is keyed by getValueAsString(), never toString() (DataValueString.toString()
            // renders QUOTED, DataValueFormatted.toString() appends its format); a present numeric
            // cell (DOUBLE / LONG) also hands its exact double to CellNumbers, its text marked
            // cell-only unless another member contributes the same text.
            Set<String> present = new java.util.HashSet<>();
            Set<MissingValue> missing = java.util.EnumSet.noneOf(MissingValue.class);
            List<Double> numbers = null;
            Set<String> cellTexts = null;
            Set<String> otherTexts = null;
            for (Object item : net.cumba.corej.core.exec.ListValueGuard.elements(items))
            {
                MissingValue mv = missingIdentityOfMember(item);
                if (mv != null)
                {
                    missing.add(mv);
                    continue;
                }
                // Never null (NNL §1) — the list passed the ListValueGuard at its birth site. A
                // number PAYLOAD (a $-list literal, a computed value) is its canonical text, as ==
                // renders it (ExprCompiler.canonicalNumberText: 1.0 is "1", 1e-5 "0.00001"), never
                // Double.toString's "1.0" / "1.0E-5" — D81 (T2 fold of
                // PLAN-in-subfloor-double-membership L4). The text parses back to the same double,
                // so a numeric probe's verdict does not move.
                String text = item instanceof IDataValue cell ? cell.getValueAsString()
                        : item instanceof Number number ? ExprCompiler.canonicalNumberText(number)
                                : item.toString();
                present.add(text);
                // P1b (CM-1 (b′)): a distinct member that is a numeric cell (NumberMember) is
                // classified as the cell itself is — its text (unchanged) and its exact value. A
                // present numeric value is never NaN (a NaN cell is a missing, classified above).
                double exact = item instanceof NumberMember number ? number.value()
                        : (item instanceof IDataValue cell && isNumericTypedCell(cell))
                                ? cell.getValueAsDouble()
                                : Double.NaN;
                if (!Double.isNaN(exact))
                {
                    if (numbers == null || cellTexts == null)
                    {
                        numbers = new java.util.ArrayList<>();
                        cellTexts = new java.util.HashSet<>();
                    }
                    numbers.add(exact);
                    cellTexts.add(text);
                }
                else
                {
                    if (otherTexts == null)
                    {
                        otherTexts = new java.util.HashSet<>();
                    }
                    otherTexts.add(text);
                }
            }
            if (numbers == null)
            {
                return new MemberSet(present, missing);
            }
            // the numeric view: every text but those ONLY numeric cells contributed (the "minus")
            Set<String> numericTexts = new java.util.HashSet<>(present);
            for (String text : java.util.Objects.requireNonNull(cellTexts))
            {
                if (otherTexts == null || !otherTexts.contains(text))
                {
                    numericTexts.remove(text);
                }
            }
            return new MemberSet(present, missing, CellNumbers.of(numbers, numericTexts));
        }


        /**
         * The missing identity a raw member carries, or {@code null} for a present member — the one
         * classification every member-set site shares: a {@link MissingValue} itself, or an
         * {@link IDataValue} that is missing ({@link TypedValue#missingIdentityOf}, so a
         * NaN-carrying numeric cell yields its marker too). An item is never {@code null} (register
         * {@code NNL §1}); a {@code null} here is not a missing identity and is not classified — it
         * would have thrown at the list's birth site.
         *
         * @param item
         *            a raw member
         * @return its missing identity, or {@code null} when it is a present member
         */
        public static @Nullable MissingValue missingIdentityOfMember(@Nullable Object item)
        {
            if (item instanceof MissingValue mv)
            {
                return mv;
            }
            if (item instanceof MissingMember mm)
            {
                return mm.marker();
            }
            if (item instanceof IDataValue dv)
            {
                return TypedValue.missingIdentityOf(dv);
            }
            return null;
        }


        /**
         * A member set whose members are all present strings, already folded by the caller — an
         * authored list literal, which has no spelling for a missing member.
         *
         * @param present
         *            the members
         * @return the set, with no missing members
         */
        public static MemberSet ofStrings(Set<String> present)
        {
            return new MemberSet(present, Set.of());
        }


        /**
         * This set as {@linkplain #keyComponent key components}: the present members as strings,
         * each missing member as its {@link MissingMember} — the element domain a
         * {@code not contains_all} verdict compares in.
         *
         * @return the members as components
         */
        public Set<Object> asComponents()
        {
            Set<Object> out = new java.util.HashSet<>(present);
            for (MissingValue m : missing)
            {
                out.add(new MissingMember(m));
            }
            return out;
        }

    }


    /**
     * The numeric cell members of a {@link MemberSet}, by their <b>exact</b> values
     * ({@code PLAN-in-cell-member-exact-value} CM-3), and the set's numeric view of its texts.
     *
     * <p>
     * A final class rather than a {@code double[]} record component: the array stays private (no
     * accessor, so no {@code EI_EXPOSE_REP} and no defensive clone on the per-row path), sorted and
     * de-duplicated once, and {@link #equals} / {@link #hashCode} compare by value
     * ({@link java.util.Arrays}), so a {@link MemberSet} stays a value.
     * </p>
     */
    public static final class CellNumbers
    {

        /** No numeric cell member: the numeric view is the whole {@code present} set. */
        public static final CellNumbers NONE = new CellNumbers(new double[0], Set.of());

        private final double[] values;

        private final Set<String> numericTexts;

        private CellNumbers(double[] values, Set<String> numericTexts)
        {
            this.values = values;
            this.numericTexts = Set.copyOf(numericTexts);
        }


        /**
         * The numeric cell members.
         *
         * @param values
         *            the cells' exact doubles (never {@code NaN}: a {@code NaN} cell is missing)
         * @param numericTexts
         *            the set's texts minus those only numeric cells contributed
         * @return the instance
         */
        static CellNumbers of(Collection<Double> values, Set<String> numericTexts)
        {
            // T2 fold L5: sorted and deduplicated in place, no boxed stream (distinct() boxed every
            // value into a LinkedHashSet); Double.compare keeps -0.0 and 0.0 apart as before
            double[] sorted = new double[values.size()];
            int n = 0;
            for (Double value : values)
            {
                sorted[n++] = value;
            }
            java.util.Arrays.sort(sorted);
            int kept = 0;
            for (int i = 0; i < n; i++)
            {
                if (kept == 0 || Double.compare(sorted[i], sorted[kept - 1]) != 0)
                {
                    sorted[kept++] = sorted[i];
                }
            }
            return new CellNumbers(kept == n ? sorted : java.util.Arrays.copyOf(sorted, kept),
                    numericTexts);
        }


        /**
         * Whether the set holds no numeric cell member.
         *
         * @return {@code true} for {@link #NONE}'s shape
         */
        public boolean isEmpty()
        {
            return values.length == 0;
        }


        /**
         * Whether some numeric cell member is {@code ==} the probe: {@code ==}'s numeric arm
         * against a cell-backed target ({@link ScalarSemantics#numericEquals} against the cell's
         * exact double, {@code targetAsDouble}), branch for branch.
         *
         * @param lhs
         *            the probe's double, not {@code NaN}
         * @return whether a member matches
         */
        public boolean matches(double lhs)
        {
            for (double value : values)
            {
                if (ScalarSemantics.numericEquals(lhs, value))
                {
                    return true;
                }
            }
            return false;
        }


        /**
         * The texts the numeric arm compares: {@code present} minus the texts contributed only by
         * numeric cells (an authored or STRING member's text stays).
         *
         * @return the numeric view
         */
        public Set<String> numericTexts()
        {
            return numericTexts;
        }


        @Override
        public boolean equals(@Nullable Object o)
        {
            return o instanceof CellNumbers other && java.util.Arrays.equals(values, other.values)
                    && numericTexts.equals(other.numericTexts);
        }


        @Override
        public int hashCode()
        {
            return 31 * java.util.Arrays.hashCode(values) + numericTexts.hashCode();
        }


        @Override
        public String toString()
        {
            return "CellNumbers" + java.util.Arrays.toString(values) + numericTexts;
        }
    }

    /**
     * {@code in} over the one-member set {@code {target}}: {@code ==} itself (D81: {@code in} IS a
     * disjunction of {@code ==}), with no member set built — the per-row arm of a bound membership
     * whose row is a scalar (T2 fold L5 of {@code PLAN-in-cell-member-exact-value}, CM-7).
     * Package-private for {@code ExprCompiler.boundMembership}.
     *
     * @param dv
     *            the probe
     * @param target
     *            the one member, present
     * @return whether the probe {@code ==} the member
     */
    static boolean isMemberOfOne(IDataValue dv, TypedValue target)
    {
        return equalsTypedAware(dv, ScalarSemantics.isMissing(dv), target, false, false, false);
    }


    /**
     * {@code in} over a member set that can contain a {@link MissingValue} — the ruled equality,
     * applied per member.
     *
     * <p>
     * ⭐ <b>{@code D81}: "`in` IS DEFINED AS A DISJUNCTION OF `==`"</b>, and the register's gloss
     * says everything ruled for {@code ==} reaches {@code in} <b>by construction</b> — <i>missing
     * semantics</i> included. ⇒ a genuine {@link MissingValue} probe is a member of a set that
     * contains <b>that same missing</b> ({@code D34 #5-2}: two missings are equal iff they are the
     * same missing) and of no other. It is <b>not</b> a member of {@code ""}
     * ({@code D11}/{@code D12}: a missing is not the empty string) nor of a present {@code "."}.
     * </p>
     *
     * @param dv
     *            the probe cell
     * @param set
     *            the classified member set
     * @return whether the probe is a member
     */
    public static boolean isMember(IDataValue dv, MemberSet set)
    {
        MissingValue identity = TypedValue.missingIdentityOf(dv);
        if (identity != null)
        {
            return set.missing().contains(identity);
        }
        CellNumbers cells = set.cellNumbers();
        if (!cells.isEmpty() && !ScalarSemantics.isMissing(dv) && isNumericTypedCell(dv))
        {
            double lhs = dv.getValueAsDouble();
            if (!Double.isNaN(lhs))
            {
                // PLAN-in-cell-member-exact-value: a numeric cell member by its exact value (as ==
                // compares a cell-backed target), every other member by the predecessor's rule
                // over the numeric view — never a cell's text, whose parse is the lossy round-trip
                return isNumericMember(lhs, dv.getValueAsString(), cells.numericTexts())
                        || cells.matches(lhs);
            }
        }
        return isMember(dv, set.present());
    }


    /**
     * D81's per-cell membership verdict: {@code ∃ member: cell == member}, with {@code ==}'s own
     * decision tree ({@link #equalsTypedAware}) applied per member.
     *
     * <ul>
     * <li>⭐ <b>D13's membership limb</b>: a genuine {@link MissingValue} is a member of NO list,
     * {@code ""} included. It is the same arm {@link #equalsTypedAware} takes, not a second rule —
     * D81 makes {@code in} a disjunction of {@code ==}, so the two cannot be implemented apart
     * without breaking the invariant {@code InLowersIntoEqualityTest} pins. ⚑ <b>Vacuous on the
     * authored corpus, and implemented anyway</b> because SPEC §4.4 requires it: no authored list
     * carries {@code ""} (D81b, re-measured 2026-09-17), so the only member a missing could ever
     * have matched is one nothing spells. A blank character cell is untouched — it is a present
     * {@code ""} (D34 #1) and still probes literally, which is what keeps the opt-out shape
     * described below true.</li>
     * <li><b>Textual arm</b> (the literal-fold branch): a missing cell folds to {@code ""} and is
     * probed literally — so {@code is_not_contained_by ["Y","N"]} fires on a blank while an opt-out
     * list {@code ["","Y","N"]} suppresses it (D81b: measured, no authored list carries
     * {@code ""}). Realised as the exact {@code set.contains} probe, which for a textual comparison
     * is the member-wise {@code equals} disjunction by identity.</li>
     * <li><b>Numeric arm</b> (the numeric-mode branch, {@link #isNumericMember}): a non-missing,
     * numeric-typed, non-{@code NaN} cell takes {@code ==}'s per-member rule — a member whose text
     * parses matches by number under the Step C tolerance ({@link ScalarSemantics#numericEquals})
     * <b>only</b>, any other member by text. A linear scan by necessity (D81c: {@code a ≈ b} does
     * not imply {@code hash(a) == hash(b)}); the textual hit stays the O(1) fast path, but only
     * once {@code numericEquals} confirms it.</li>
     * </ul>
     *
     * <p>
     * ⛔ A textual hit does <b>not</b> imply the numeric match for a DOUBLE probe: its rendering is
     * the <b>cleaned</b> value's ({@code DataValueSupport.toCleanText} — every {@code |v| < 1e-13}
     * renders {@code "0"}, {@code DataValueSupport.EPSILON}; other values round to 12 significant
     * digits), while {@code ==} compares the stored double with a purely relative tolerance (JCT
     * D8: nothing is approximately zero except zero). So {@code 5e-14} rendered {@code "0"} and was
     * a member of {@code {"0"}} though {@code 5e-14 == "0"} is false
     * ({@code PLAN-in-subfloor-double-membership}). The agreement with {@link #equality} is pinned
     * member by member and set by set by {@code InLowersIntoEqualityTest}, and under a raised
     * tolerance setting by {@code SubFloorMembershipDigitsTest}.
     * </p>
     */
    public static boolean isMember(IDataValue dv, Set<String> set)
    {
        if (TypedValue.missingIdentityOf(dv) != null)
        {
            // ⭐ A STRING member set cannot contain a MissingValue, so a missing probe is a member
            // of
            // nothing here — and that is D13's actual scope: "a MissingValue is not a string …
            // equals
            // no string LITERAL including "" inside a membership list".
            //
            // ⛔⛔ This early return used to carry the comment "a genuine MissingValue is a member of
            // no list, "" included. Same arm as equalsTypedAware's, which is what 'in IS a
            // disjunction of ==' requires." BOTH halves were wrong, and the owner caught it
            // (2026-09-21): it is NOT equalsTypedAware's arm — that one delegates to
            // {@link #equalsWithMissing}, where two missings are equal iff they are the SAME
            // missing
            // — and D13 never said a missing is a member of no list, only of no string literal.
            // What
            // hid the over-generalisation is that an authored list has no spelling for a missing
            // member, so the wrong case was unreachable: a reachability argument frozen as a
            // semantic.
            //
            // ⇒ where a member set CAN hold a missing, callers use
            // {@link #isMember(IDataValue, MemberSet)}, which applies the ruled equality.
            return false;
        }
        boolean missing = ScalarSemantics.isMissing(dv);
        String probe = missing ? "" : dv.getValueAsString();
        if (!missing && isNumericTypedCell(dv))
        {
            double lhs = dv.getValueAsDouble();
            if (!Double.isNaN(lhs))
            {
                return isNumericMember(lhs, probe, set);
            }
        }
        return set.contains(probe);
    }


    /**
     * {@code ==}'s numeric-mode rule per member, for a present numeric-typed probe: a member whose
     * text parses is compared by {@link ScalarSemantics#numericEquals} <b>only</b>, any other
     * member textually against the probe's rendering — {@link #equalsTypedAware} branch for branch.
     *
     * <p>
     * The textual hit stays the O(1) fast path, but only <b>confirmed</b>: the rendering is the
     * cleaned value's ({@code DataValueSupport.toCleanText}: every {@code |v| < 1e-13} renders
     * {@code "0"}, and the 12-digit rounding can move a value outside a raised tolerance), so the
     * rendered text hitting a member does not imply the number equals it. An unconfirmed hit falls
     * to the scan, which a miss pays today too.
     * </p>
     *
     * @param lhs
     *            the probe's double, not {@code NaN}
     * @param rendering
     *            the probe's rendering
     * @param set
     *            the members
     * @return whether some member is {@code ==} the probe
     */
    private static boolean isNumericMember(double lhs, String rendering, Set<String> set)
    {
        if (set.contains(rendering))
        {
            Double hit = parseOrNull(rendering);
            if (hit != null && ScalarSemantics.numericEquals(lhs, hit))
            {
                return true;
            }
        }
        for (String member : set)
        {
            Double d = parseOrNull(member);
            if (d != null ? ScalarSemantics.numericEquals(lhs, d) : member.equals(rendering))
            {
                return true;
            }
        }
        return false;
    }


    /**
     * {@link #isMember(IDataValue, MemberSet)} against members prepared once per call
     * ({@code PLAN-merged-table-scan-operators} T3, SO-2 (b)) — the same verdict, branch for
     * branch: a missing probe by its identity; a present numeric-typed probe that is not NaN by the
     * numeric arm ({@link MemberProbe#numericMember}); any other present probe by its text. The two
     * public overloads stay unchanged: they are the oracle of
     * {@code MembershipRouteEquivalenceTest} (ST-4).
     *
     * @param dv
     *            the probe cell
     * @param probe
     *            the prepared members
     * @return whether the probe is a member
     */
    static boolean isMember(IDataValue dv, MemberProbe probe)
    {
        MissingValue identity = TypedValue.missingIdentityOf(dv);
        if (identity != null)
        {
            return probe.missing.contains(identity);
        }
        boolean missing = ScalarSemantics.isMissing(dv);
        if (!missing && isNumericTypedCell(dv))
        {
            double lhs = dv.getValueAsDouble();
            if (!Double.isNaN(lhs))
            {
                return probe.numericMember(lhs, dv);
            }
        }
        return probe.present.contains(missing ? "" : dv.getValueAsString());
    }

    /**
     * The members of one {@link #membership} call, prepared once ({@code PLAN-merged-table-scan-
     * operators} T3, SO-2 (b)): the texts the numeric arm compares — the set's present texts, or
     * with numeric cell members their numeric view ({@link CellNumbers#numericTexts}, as
     * {@link #isMember(IDataValue, MemberSet)} picks) — parsed <b>once</b> by the same
     * {@link #parseOrNull} into a primitive {@code double[]}, the texts that do not parse kept
     * apart for the textual comparison. {@link #isNumericMember}'s confirmed fast path is the
     * member-wise rule's own case (a hit whose parse equals the probe is that member's numeric
     * match), so the member-wise rule alone decides, without a parse per row and member. The texts
     * are parsed on the first probe that enters the numeric arm ({@link #prepare}, review M1): a
     * text that does not parse costs a {@code NumberFormatException}, which a STRING column's call
     * never needs. ⚠ Local to one call (ST-11): never a field of a compiled plan, never shared
     * between rules or threads.
     */
    static final class MemberProbe
    {

        private static final double[] NO_NUMBERS = {};

        private static final String[] NO_TEXTS = {};

        private final Set<String> present;

        private final Set<MissingValue> missing;

        private final CellNumbers cells;

        /** Whether {@link #numbers} / {@link #texts} hold the parse ({@link #prepare}). */
        private boolean prepared;

        /** The numeric arm's texts that parse, parsed (empty until {@link #prepare}). */
        private double[] numbers = NO_NUMBERS;

        /** The numeric arm's texts that do not parse (empty until {@link #prepare}). */
        private String[] texts = NO_TEXTS;

        MemberProbe(MemberSet set)
        {
            this.present = set.present();
            this.missing = set.missing();
            this.cells = set.cellNumbers();
        }


        /**
         * Whether this call has parsed the numeric arm's texts — a call whose probes never enter
         * the numeric arm (a STRING column's) never does (review M1).
         *
         * @return whether {@link #prepare} ran
         */
        boolean isPrepared()
        {
            return prepared;
        }


        /**
         * Parses the numeric arm's texts on the first probe that needs them, once per call (review
         * M1): a present, numeric-typed probe that is not NaN.
         */
        private void prepare()
        {
            if (prepared)
            {
                return;
            }
            prepared = true;
            Set<String> view = cells.isEmpty() ? present : cells.numericTexts();
            double[] parsed = new double[view.size()];
            List<String> unparsed = new java.util.ArrayList<>();
            int n = 0;
            for (String member : view)
            {
                Double d = parseOrNull(member);
                if (d != null)
                {
                    parsed[n++] = d;
                }
                else
                {
                    unparsed.add(member);
                }
            }
            this.numbers = java.util.Arrays.copyOf(parsed, n);
            this.texts = unparsed.toArray(new String[0]);
        }


        /**
         * The numeric arm for a present numeric-typed probe that is not NaN —
         * {@link #isMember(IDataValue, MemberSet)}'s, member for member: a member text that parses
         * matches by {@code numericEquals} only, one that does not by the probe's rendering (read
         * only when such a text exists), and a numeric cell member by its exact value.
         *
         * @param lhs
         *            the probe's double
         * @param dv
         *            the probe, for its rendering
         * @return whether some member is {@code ==} the probe
         */
        boolean numericMember(double lhs, IDataValue dv)
        {
            prepare();
            if (anyNumber(lhs))
            {
                return true;
            }
            if (texts.length > 0)
            {
                String rendering = dv.getValueAsString();
                for (String text : texts)
                {
                    if (text.equals(rendering))
                    {
                        return true;
                    }
                }
            }
            return cells.matches(lhs);
        }


        private boolean anyNumber(double lhs)
        {
            for (double member : numbers)
            {
                if (ScalarSemantics.numericEquals(lhs, member))
                {
                    return true;
                }
            }
            return false;
        }


        /**
         * {@link #isMember(IDataValue, MemberProbe)} of row {@code row}'s box, read from a
         * {@code DIRECT} reader of a STRING, DOUBLE or LONG column without the box wherever the
         * reader proves the verdict (ST-3) — exact by the reader's contract ({@code IColumnReader},
         * MP-T3) and the datatable's value classes:
         * <ul>
         * <li>{@code isMissing(row)}: the box has a missing identity, a member iff the set holds
         * that missing (D81 / D34 #5-2) — no decode when the set holds none; else
         * {@code missingValue(row)}, except {@code MIS_UNKNOWN} (F6), where the box decides;</li>
         * <li>a present STRING read: the box's text is the string and the box is not numeric-typed
         * — a member iff the set holds the text;</li>
         * <li>a present DOUBLE / LONG read: the box is numeric-typed and its double is the raw
         * value — {@code ==}'s numeric rule against the pre-parsed members and the cell members;
         * the rendering is never needed, because a numeric rendering always parses
         * ({@code InLowersIntoEqualityTest.everyNumericRenderingParses}) and so equals no text that
         * does not (ST-12: a textual hit is a parsed member's, confirmed by
         * {@code numericEquals});</li>
         * <li>a contradicting box (the typed read's {@link IllegalStateException}), and a present
         * NaN no value class holds, are judged from {@code value(row)} — exactly the box.</li>
         * </ul>
         *
         * @param reader
         *            the reader
         * @param type
         *            its type: STRING, DOUBLE or LONG
         * @param row
         *            the row
         * @return whether the row's cell is a member
         */
        boolean memberRow(IColumnReader reader, DataValueType type, int row)
        {
            if (reader.isMissing(row))
            {
                if (missing.isEmpty())
                {
                    return false;
                }
                MissingValue identity = reader.missingValue(row);
                if (identity == MissingValue.MIS_UNKNOWN)
                {
                    identity = TypedValue.missingIdentityOf(reader.value(row));
                }
                return missing.contains(identity);
            }
            double lhs;
            try
            {
                if (type == DataValueType.STRING)
                {
                    return present.contains(reader.stringValue(row));
                }
                lhs = type == DataValueType.DOUBLE ? reader.doubleValue(row)
                        : (double) reader.longValue(row);
            }
            catch (IllegalStateException contradiction)
            {
                // a box of another type than the reader's: judged as the boxed scan judges it
                return isMember(reader.value(row), this);
            }
            if (Double.isNaN(lhs))
            {
                return isMember(reader.value(row), this); // a present NaN no value class holds
            }
            prepare();
            return anyNumber(lhs) || cells.matches(lhs);
        }
    }

    /**
     * ⭐ <b>The TEMPORAL arm of D81's {@code in}-is-a-disjunction-of-{@code ==}</b>
     * ({@code plans/done/PLAN-membership-as-equality.md} phase 1a). {@link #isMember} has a textual
     * and a numeric arm and <b>no temporal one</b>: {@code ==} reaches the interval hull rule
     * through a separate compile path ({@code ExprCompiler.compileDate}), which membership —
     * selected on the {@code IN}/{@code NOT_IN} op before any temporal typing — could never enter.
     * So a date probe compared ISO text against ISO text, and {@code 2020-01} did not match
     * {@code 2020-01-15} where {@code date(A) == date(B)} three lines away said it did.
     *
     * <p>
     * This routes each member through {@link #compareCells} at {@code direction == 0} — the
     * <b>same</b> per-pair comparator {@link #dateComparison} runs — so everything ruled for the
     * temporal {@code ==} reaches membership by construction, the hull rule included.
     * </p>
     *
     * <p>
     * ⚠ <b>A linear scan by necessity</b>, exactly as D81c's numeric arm is: hull equality is not
     * an equivalence over a hashable key, so there is no {@code Set.contains} fast path to take
     * first. Since runbook W2 TM1 the members may be any set a value yields — a {@code distinct()}
     * result of thousands included — so each member is read ONCE per set ({@link TemporalMembers},
     * runbook W2 fold, R5 A-LOW-2): a caller that compares many probes with one set builds it once
     * and asks {@link TemporalMembers#contains}; this method is that for one probe.
     * </p>
     *
     * <p>
     * ⛔ <b>A malformed numeric/ISO pair is a member</b> (TN-R1, 2026-11-01): its {@code ==} fires
     * ("a violation regardless of direction", SPEC §5.4), and D81 makes {@code in} the disjunction
     * of {@code ==}. Until then membership read it as "not a member", which made
     * {@code X in [date(…)]} and {@code X == date(…)} answer opposite verdicts on every present
     * numeric row. ⚠ {@code not in} is NOT this method's negation on that pair: every operator
     * fires on it, {@code !=} included, so {@code not in} fires on it as well
     * ({@link TemporalMembers#fires}; EC-87 finding 1: the always-report mixed verdict is never
     * read through a negation; review B MED-1, 2026-11-02). D55's target (a numeric {@code date()}
     * read is a bind error) would retire the shape; it is not armed.
     * </p>
     *
     * <p>
     * ⚑ {@code members} are present values only, so a missing probe is a member of nothing here
     * (the D13 limb of {@link #isMember} over a set without missings). A classified set's MISSING
     * members are read by {@link TemporalMembers#of(MemberSet, boolean)}: there a missing probe is
     * a member of a set holding the same missing (D34 #5-2, MSI Q2; review B LOW-1).
     * </p>
     */
    public static boolean isTemporalMember(IDataValue dv, Set<String> members)
    {
        return TemporalMembers.of(members, false).contains(dv);
    }


    /**
     * ⛔⛔ <b>The TIME arm — added at review round 1, which found the first spelling routing a
     * {@code time()}-marked probe through the DATE comparator.</b> That was a live divergence from
     * {@code ==} of exactly the kind D81 forbids, in the change written to close it:
     * {@code time(AESTTM) == time("09:15")} answers <b>true</b> through {@link #timeComparison} →
     * {@code compareTimeCells} → {@code IsoTimeComparison}, while the membership probe reached
     * {@code IsoDateComparison}, whose {@code isoComponents} length gate rejects {@code "09:15"}
     * outright — so {@code in} answered <b>false for an exact match</b> and {@code not in} fired on
     * <b>every row</b>.
     *
     * <p>
     * ⚠ It is not enough to share {@link #compareCells}: the two families have different
     * comparators ({@code IsoDateComparison} vs {@code IsoTimeComparison}) and different reroutes —
     * {@code isTimeText} sends an hour-only {@code "10"} to the hull reading rather than letting it
     * parse as a number. Membership must take the SAME path its own family's comparison takes,
     * which is what this method exists to guarantee.
     * </p>
     */
    public static boolean isTimeMember(IDataValue dv, Set<String> members)
    {
        return TemporalMembers.of(members, true).contains(dv);
    }


    /**
     * Vectorised {@link #isTimeMember} — the time counterpart of {@link #temporalMembership}; the
     * members read once for the whole scan.
     */
    public static BitSet timeMembership(Vector v, Set<String> members, int rowCount, boolean negate)
    {
        TemporalMembers set = TemporalMembers.of(members, true);
        return scan(v, rowCount, (dv, _) -> set.fires(dv, negate));
    }


    /**
     * {@link #timeMembership(Vector, Set, int, boolean)} over a classified set: its missing members
     * are members too, by identity (review B LOW-1).
     */
    public static BitSet timeMembership(Vector v, MemberSet members, int rowCount, boolean negate)
    {
        TemporalMembers set = TemporalMembers.of(members, true);
        return scan(v, rowCount, (dv, _) -> set.fires(dv, negate));
    }


    /**
     * Vectorised {@link #isTemporalMember} — the temporal counterpart of {@link #membership}; the
     * members read once for the whole scan.
     */
    public static BitSet temporalMembership(Vector v, Set<String> members, int rowCount,
            boolean negate)
    {
        TemporalMembers set = TemporalMembers.of(members, false);
        return scan(v, rowCount, (dv, _) -> set.fires(dv, negate));
    }


    /**
     * {@link #temporalMembership(Vector, Set, int, boolean)} over a classified set: its missing
     * members are members too, by identity (review B LOW-1).
     */
    public static BitSet temporalMembership(Vector v, MemberSet members, int rowCount,
            boolean negate)
    {
        TemporalMembers set = TemporalMembers.of(members, false);
        return scan(v, rowCount, (dv, _) -> set.fires(dv, negate));
    }

    /**
     * ⭐ A temporal member set read ONCE (runbook W2 fold, R5 A-LOW-2): each member's number, its
     * ISO / time shape and its hull ({@link IsoDateComparison.Side} /
     * {@link IsoTimeComparison.Side}) taken when the set is built, so a probe compared with
     * {@code k} members parses itself once and no member at all — where the pairwise
     * {@link #compareCells} / {@link #compareTimeCells} loop parsed both sides of every pair, an
     * {@code n × k} parse over a {@code distinct()} set (TM1 widened the arm onto every set a value
     * yields).
     *
     * <p>
     * ⛔ {@link #contains} IS the pairwise comparator's decision tree at {@code direction == 0},
     * {@code orEqual} / {@code negate} {@code false} and {@code mixedVerdict} {@code true} — the
     * operator's own reading (D81: {@code in} is {@code ==}'s disjunction) — written over the
     * pre-read halves: a missing probe is a member of nothing; numeric↔numeric compares the
     * numbers; a non-numeric probe against a non-numeric or ISO-shaped member takes the hull rule;
     * any other (mixed numeric/ISO) pair IS a member, because its {@code ==} fires (SPEC §5.4,
     * TN-R1 — until 2026-11-01 membership passed {@code mixedVerdict = false} and answered "not a
     * member", so {@code X in [date(…)]} fired on no row where {@code X == date(…)} fired on every
     * one). {@code TemporalMembershipTest}'s differential pins it to the pairwise comparators over
     * a grid of probes and members. Immutable once built. (⚠ That is {@code in}: {@code not in}
     * fires on the mixed pair too, as {@code !=} does — {@link #fires}; review B MED-1.) A missing
     * probe is a member exactly of the same missing ({@link #of(MemberSet, boolean)}; review B
     * LOW-1).
     * </p>
     */
    public static final class TemporalMembers
    {

        private final boolean time;

        private final @Nullable Double[] numbers;

        private final boolean[] shaped;

        private final Object[] hulls;

        /**
         * The set's missing members by identity (D34 #5-2: a missing probe equals exactly the same
         * missing) — empty for a set read from present text only.
         */
        private final Set<MissingValue> missing;

        private TemporalMembers(boolean aTime, @Nullable Double[] aNumbers, boolean[] aShaped,
                Object[] aHulls, Set<MissingValue> aMissing)
        {
            time = aTime;
            numbers = aNumbers;
            shaped = aShaped;
            hulls = aHulls;
            missing = aMissing;
        }


        /**
         * Reads {@code members} once.
         *
         * @param members
         *            the present members, as text
         * @param time
         *            whether the probe is a {@code time()} value (the time comparator, never the
         *            date one — review round 1 of {@code PLAN-membership-as-equality})
         * @return the read set
         */
        public static TemporalMembers of(Collection<String> members, boolean time)
        {
            return of(members, Set.of(), time);
        }


        /**
         * Reads a classified set once: its present members as {@link #of(Collection, boolean)}
         * does, and its MISSING members by identity — a missing probe is a member of a set that
         * holds the same missing (review B LOW-1 of the engine-language terminal review: D81 makes
         * {@code in} the disjunction of {@code ==}, and D34 #5-2 / MSI Q2 make two missings equal
         * iff they are the same missing; the temporal arm used to drop the missing members).
         *
         * @param set
         *            the classified members
         * @param time
         *            whether the probe is a {@code time()} value
         * @return the read set
         */
        public static TemporalMembers of(MemberSet set, boolean time)
        {
            return of(set.present(), set.missing(), time);
        }


        private static TemporalMembers of(Collection<String> members, Set<MissingValue> missing,
                boolean time)
        {
            int k = members.size();
            @Nullable
            Double[] numbers = new Double[k];
            boolean[] shaped = new boolean[k];
            Object[] hulls = new Object[k];
            int i = 0;
            for (String member : members)
            {
                numbers[i] = ScalarSemantics.tryNumericRhs(member);
                shaped[i] = time ? isTimeText(member) : isIsoText(member);
                hulls[i] = time ? new IsoTimeComparison.Side(member, true)
                        : new IsoDateComparison.Side(member, true);
                i++;
            }
            return new TemporalMembers(time, numbers, shaped, hulls, Set.copyOf(missing));
        }


        /**
         * Whether {@code dv} equals some member under the temporal {@code ==} (the class javadoc's
         * decision tree) — the {@code in} reading, where a mixed numeric/ISO pair IS a member.
         *
         * @param dv
         *            the probe cell
         * @return {@code true} for a member
         */
        public boolean contains(IDataValue dv)
        {
            return contains(dv, true);
        }


        /**
         * {@code dv [not] in} the members: {@code in} is the disjunction of {@code ==} (D81) and
         * {@code not in} its negation — save on the malformed mixed numeric/ISO pair, where EVERY
         * operator fires, {@code !=} included (SPEC §5.4, "a violation regardless of direction";
         * EC-87 finding 1: the always-report mixed verdict is never read through a negation): it is
         * a member for {@code in}, and {@code not in} fires on it too. So {@code not in} is the
         * negation of {@link #contains(IDataValue, boolean)} with {@code mixedIsMember = false}
         * (review B MED-1 of the engine-language terminal review, coordinator ruling 2026-11-02). A
         * hull pair neither side of which positions the other (a partial date) is untouched:
         * neither {@code ==} nor {@code !=} fires there, and {@code not in} stays the negation.
         *
         * @param dv
         *            the probe cell
         * @param negate
         *            {@code not in}
         * @return whether the row fires
         */
        public boolean fires(IDataValue dv, boolean negate)
        {
            return negate != contains(dv, !negate);
        }


        /**
         * {@link #contains(IDataValue)} with the mixed pair's verdict chosen by the caller.
         *
         * @param dv
         *            the probe cell
         * @param mixedIsMember
         *            whether a mixed numeric/ISO pair counts as a member ({@code in}: yes;
         *            {@code not in}'s negated reading: no)
         * @return {@code true} for a member
         */
        public boolean contains(IDataValue dv, boolean mixedIsMember)
        {
            if (ScalarSemantics.isMissing(dv))
            {
                // a missing probe equals exactly the same missing member (D34 #5-2), nothing else
                MissingValue identity = TypedValue.missingIdentityOf(dv);
                return identity != null && missing.contains(identity);
            }
            if (CollectedDate.of(dv) != null)
            {
                // DS-D1: a collected value with no ISO text equals no member (record equality
                // never meets a String member; its hull is unbounded) — decided before its text
                return false;
            }
            Double lhsD = ScalarSemantics.tryNumericLhs(dv);
            Object probe = null;
            for (int i = 0; i < numbers.length; i++)
            {
                Double rhsD = numbers[i];
                if (lhsD != null && rhsD != null)
                {
                    if (ScalarSemantics.matchNumeric(lhsD, rhsD, 0, false))
                    {
                        return true;
                    }
                }
                else if (lhsD == null && (rhsD == null || shaped[i]))
                {
                    if (probe == null)
                    {
                        String text = dv.getValueAsString();
                        probe = time ? new IsoTimeComparison.Side(text, false)
                                : new IsoDateComparison.Side(text, false);
                    }
                    if (time ? IsoTimeComparison.fires((IsoTimeComparison.Side) probe,
                            (IsoTimeComparison.Side) hulls[i], 0, false, false)
                            : IsoDateComparison.fires((IsoDateComparison.Side) probe,
                                    (IsoDateComparison.Side) hulls[i], 0, false, false))
                    {
                        return true;
                    }
                }
                else if (mixedIsMember)
                {
                    // TN-R1 (D81, SPEC §5.4): a mixed numeric/ISO pair — the operator's
                    // "a violation regardless of direction" — is a member, because its == fires;
                    // for `not in` (mixedIsMember false) it is skipped, so its != fires
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * Numeric-membership variant (Phase 9b, decision D2) for an <b>all-numeric list literal</b>:
     * the probe is parsed to a number and tested against the numeric {@code members} via the shared
     * {@link ScalarSemantics#isNumericMember} parity anchor (the legacy the numeric membership
     * branch runs the identical helper). A missing / empty / non-numeric probe is never a member,
     * so {@code not in} fires on it — exactly as {@link #membership} fires on a blank not present
     * in the set. There is no case-insensitive numeric surface (numbers have no case), so this
     * never folds case.
     */
    public static BitSet numericMembership(Vector v, Set<Double> members, int rowCount,
            boolean negate)
    {
        return scan(v, rowCount, (dv, _) -> negate != ScalarSemantics.isNumericMember(dv, members));
    }


    /**
     * List-LHS membership — mirrors the Python reference engine's
     * {@code is_contained_by}/{@code is_not_contained_by} {@code is_column_of_iterables(target)}
     * branch ({@code any(is_in(item, comparator) for item in target_val)}). When the left operand
     * is a list value (e.g. a define codelist's coded codes, materialised as a {@code List<String>}
     * by the {@code var_codelist_coded_codes} accessor), the row's {@code anyInSet} verdict is
     * whether ANY element is contained in {@code set}; {@code is_contained_by} fires on it,
     * {@code is_not_contained_by} ({@code negate}) on its negation. An empty or absent list
     * contains nothing — so {@code is_not_contained_by} fires (Python: {@code any([])} is
     * {@code False}).
     */
    public static BitSet listMembership(Vector v, MemberSet set, int rowCount, boolean negate)
    {
        // ⭐ The member set arrives classified (PLAN-member-set-identity-hardening), and anyInSet
        // compares each left item by the same identity: a present item against the present members
        // (a string is never the same value as a MissingValue — D13 read from the member side), a
        // missing item against the missing members (D34 #5-2: two missings are equal iff they are
        // the same missing). Before, both sides rendered a missing to "." and matched a present
        // ".". ⚑ D81d still keeps this shape out of the == desugaring (any-of, not per-member ==);
        // only the identity of each comparison is the ruled one.
        BitSet result = new BitSet(rowCount);
        for (int r = 0; r < rowCount; r++)
        {
            TypedValue probe = v.value(r);
            if (negate != (probe.missing() == null && anyInSet(probe.present(), set)))
            {
                result.set(r);
            }
        }
        return result;
    }


    /**
     * Per-row {@code not contains_all(allowed, tokens)} verdict — the token-list form used by the
     * T9 delimiter-split membership rules
     * ({@code $codelist not contains_all split_by(--VAR, "…")}). For each row whose {@code tokens}
     * cell is a {@code List} (e.g. produced by the native {@code split_by} value function), the row
     * fires when <b>any</b> token is <b>not</b> a member of {@code allowed} — i.e. the allowed set
     * does not contain every token. This mirrors the Python reference engine's
     * {@code not contains_all} on two columns of iterables
     * ({@code ~all(is_in(item, allowed) for item in tokens)}, proven per-row by CoreIssue890): a
     * single valid token passes, one invalid token fires. A null / non-list / empty-list cell never
     * fires ({@code all([])} is {@code True} ⇒ contained ⇒ no violation). Matching is
     * case-sensitive (CT submission values are exact-case); no token is {@code null} (register
     * {@code NNL §1}). Each token is compared as a {@linkplain #keyComponent key component}: a
     * missing token is its {@link MissingMember} and is allowed only by the same missing, never by
     * a present {@code "."} ({@code D34 #5-2}; review round 2, L3 — the mirror of R4).
     */
    public static BitSet notContainsAllTokens(Vector tokens, Set<?> allowed, int rowCount)
    {
        return notContainsAllTokens(tokens, allowed, rowCount, false);
    }


    /**
     * {@link #notContainsAllTokens(Vector, Set, int)}, case-insensitively when
     * {@code caseInsensitive} ({@code contains_all(…, case_sensitive=false)}, CI-Q9 (a)):
     * {@code allowed} is then already folded ({@link CaseFold#foldComponents}), each token's
     * component folded before it is looked up.
     */
    public static BitSet notContainsAllTokens(Vector tokens, Set<?> allowed, int rowCount,
            boolean caseInsensitive)
    {
        BitSet result = new BitSet(rowCount);
        for (int r = 0; r < rowCount; r++)
        {
            List<?> list = presentList(tokens.value(r));
            if (list != null && anyTokenOutside(list, allowed, caseInsensitive))
            {
                result.set(r);
            }
        }
        return result;
    }


    /** A present list payload, or {@code null} for a missing or non-list value. */
    private static @Nullable List<?> presentList(TypedValue value)
    {
        return value.missing() == null && value.present() instanceof List<?> list ? list : null;
    }


    /**
     * Whether a token of {@code list} is not in {@code allowed}, each compared as a
     * {@linkplain #keyComponent key component}, folded first when {@code caseInsensitive}
     * ({@code allowed} is then already folded).
     */
    private static boolean anyTokenOutside(List<?> list, Set<?> allowed, boolean caseInsensitive)
    {
        for (Object item : net.cumba.corej.core.exec.ListValueGuard.elements(list))
        {
            Object component = keyComponent(item);
            if (!allowed.contains(caseInsensitive ? CaseFold.foldComponent(component) : component))
            {
                return true;
            }
        }
        return false;
    }


    /**
     * Per-record {@code contains_all} over a per-row token list
     * ({@code PLAN-engine-gap-per-record-list-membership}, G-630: {@code contains_all(
     * vlm_codelist_coded_values(varname()), split_by(value(), ";"))}). Row {@code r} is decided
     * when its {@code sources} cell is a non-empty list — the list of the value-level definition
     * the record meets — and its {@code tokens} cell is a list; it is set when every token is a
     * member of that list ({@code negate == false}) or when one is not ({@code negate == true}). An
     * undecided row (a missing, non-list or empty source cell: no definition matched, or one
     * without coded values; a missing or non-list token cell) is set in neither — PRL-Q3 (a), the
     * "no codelist constraint applies" reading of {@code ExprCompiler.vlmListMembership}. The
     * members are classified as that branch classifies them ({@link MemberSet}) and compared as key
     * components; under {@code caseInsensitive} both sides are folded.
     *
     * @param sources
     *            the per-row source lists
     * @param tokens
     *            the per-row required token lists
     * @param rowCount
     *            the row count
     * @param caseInsensitive
     *            {@code case_sensitive=false}
     * @param negate
     *            {@code true} for {@code not contains_all}
     * @return the rows the form is true on
     */
    public static BitSet containsAllPerRecordTokens(Vector sources, Vector tokens, int rowCount,
            boolean caseInsensitive, boolean negate)
    {
        BitSet result = new BitSet(rowCount);
        for (int r = 0; r < rowCount; r++)
        {
            List<?> list = presentList(tokens.value(r));
            if (list == null)
            {
                continue;
            }
            Set<Object> allowed = perRecordAllowed(sources.value(r), caseInsensitive);
            if (allowed != null && negate == anyTokenOutside(list, allowed, caseInsensitive))
            {
                result.set(r);
            }
        }
        return result;
    }


    /**
     * {@link #containsAllPerRecordTokens} with one required list for every row — a list literal or
     * a dataset-level list, read once per run and already a list of key components (folded when
     * {@code caseInsensitive}, {@code GroupSemantics.operationStringList}). A row is decided when
     * its source cell is a non-empty list.
     *
     * @param sources
     *            the per-row source lists
     * @param required
     *            the required members, as key components
     * @param rowCount
     *            the row count
     * @param caseInsensitive
     *            {@code case_sensitive=false}
     * @param negate
     *            {@code true} for {@code not contains_all}
     * @return the rows the form is true on
     */
    public static BitSet containsAllPerRecord(Vector sources, List<?> required, int rowCount,
            boolean caseInsensitive, boolean negate)
    {
        BitSet result = new BitSet(rowCount);
        for (int r = 0; r < rowCount; r++)
        {
            Set<Object> allowed = perRecordAllowed(sources.value(r), caseInsensitive);
            if (allowed != null && negate != allowed.containsAll(required))
            {
                result.set(r);
            }
        }
        return result;
    }


    /**
     * A record's allowed set: its source cell's list as key components ({@link MemberSet}, folded
     * when {@code caseInsensitive}), or {@code null} when the cell is missing, not a list or an
     * empty list — the record decides nothing.
     */
    private static @Nullable Set<Object> perRecordAllowed(TypedValue cell, boolean caseInsensitive)
    {
        List<?> list = presentList(cell);
        if (list == null || list.isEmpty())
        {
            return null;
        }
        Set<Object> components = MemberSet.of(list).asComponents();
        return caseInsensitive ? CaseFold.foldComponents(components) : components;
    }


    // Package-private (was private) for ExprCompiler.boundMembership's per-row list-LHS arm.
    static boolean anyInSet(@Nullable Object value, MemberSet set)
    {
        if (!(value instanceof List<?> list))
        {
            return false;
        }
        // No element is null (register NNL §1): the list passed the ListValueGuard at its birth
        // site.
        for (Object item : net.cumba.corej.core.exec.ListValueGuard.elements(list))
        {
            MissingValue identity = MemberSet.missingIdentityOfMember(item);
            if (identity != null)
            {
                if (set.missing().contains(identity))
                {
                    return true;
                }
                continue;
            }
            if (set.present().contains(item.toString()))
            {
                return true;
            }
        }
        return false;
    }

    // -------------------------------------------------------------------------
    // Integer (is_integer)
    // -------------------------------------------------------------------------


    /**
     * Mirrors {@code evalIsInteger}. Empty-string literal fix: a missing cell folds to {@code ""},
     * which is not an integer, so {@code is_integer} stays {@code false} and {@code not is_integer}
     * fires on a blank.
     */
    public static BitSet isInteger(Vector v, int rowCount)
    {
        return scan(v, rowCount, (dv, _) -> isIntegerCell(dv));
    }


    /**
     * Whether {@code dv} holds a finite whole number, <b>without</b> routing a numeric cell through
     * its string form.
     * <p>
     * ⚠ The obvious spelling — {@code isIntegerString(dv.getValueAsString())} — makes a numeric
     * cell take a full round trip: {@code DataValueDouble.getValueAsString()} allocates a
     * {@code String} and performs the whole-number test to decide its own format, then
     * {@code Double.parseDouble} parses it straight back, and the whole-number test runs a second
     * time. Once per row, per rule, across a corpus where 26 rules call {@code is_integer}.
     * </p>
     * <p>
     * ⭐ It also used to arrive at the right answer through a wrong intermediate: until
     * {@code PLAN-numeric-cleaning-and-key-text} that round trip formatted via
     * {@code String.valueOf((long) cleaned)}, which <b>saturated</b>, so {@code 1e20} became
     * {@code "9223372036854775807"} and the verdict survived only because every double ≥
     * 2<sup>53</sup> is necessarily whole. The text is plain and unsaturated now; reading the
     * double directly never had the hazard.
     * </p>
     * <p>
     * A character cell takes the string path, and so does a numeric cell holding {@code NaN}, which
     * the string path rejects. ⚠ "Character" is decided by the cell's TYPE, not by whether
     * {@code getValueAsDouble()} parses: a list element ({@code DataValues.of}, {@code split_by})
     * is STRING-typed yet its {@code getValueAsDouble()} parses, so routing by the parse let
     * {@code " 150"} through as a number ({@code PLAN-corej-engine-gaps-send} G-206, GS4 (b)).
     * </p>
     *
     * @param dv
     *            the cell.
     * @return {@code true} when the cell is a finite whole number.
     */
    private static boolean isIntegerCell(IDataValue dv)
    {
        if (ScalarSemantics.isMissing(dv))
        {
            return false;
        }
        if (!isStringTyped(dv))
        {
            double d = dv.getValueAsDouble();
            if (!Double.isNaN(d))
            {
                // Double.compare, not `==`: SpotBugs' FE_FLOATING_POINT_EQUALITY fires on the
                // latter, and integral() below already uses this idiom. Equivalent here — floor
                // preserves the sign of zero, so the two spellings cannot disagree once NaN is
                // excluded above.
                return !Double.isInfinite(d) && Double.compare(d, Math.floor(d)) == 0;
            }
        }
        // Text — a character cell or a STRING-typed list element (see isNumericCell) — is judged
        // by isIntegerString, the same guard is_numeric applies.
        return ScalarSemantics.isIntegerString(dv.getValueAsString());
    }

    // -------------------------------------------------------------------------
    // Numeric (is_numeric)
    // -------------------------------------------------------------------------


    /**
     * {@code is_numeric(x)} — fires where the cell holds a finite numeric value: a numeric-typed
     * cell always does, and a character cell does when its text parses as one. A missing cell folds
     * to {@code ""}, which is not numeric, so {@code is_numeric} stays {@code false} on a blank and
     * the {@code negate} (i.e. {@code not is_numeric}) form fires on it.
     *
     * <p>
     * ⚠⚠ <b>This javadoc described the pre-{@code ef60470} grammar until 2026-09-14</b>, three
     * lines above the {@link #isNumericCell} that had already replaced it — it still said a leading
     * {@code +}, a trailing dot ({@code 1.}) and scientific notation ({@code 1e5}) were
     * <em>rejected</em>, when all three are accepted. It is the javadoc a caller reads, and reading
     * it is enough to conclude the predicate is still narrow and to mis-diagnose a corpus scenario
     * on that basis. The accepted set is defined by {@link #isNumericCell} and stated there; do not
     * restate it here, where it can drift again.
     * </p>
     */
    public static BitSet isNumeric(Vector v, int rowCount, boolean negate)
    {
        return scan(v, rowCount, (dv, _) -> isNumericCell(dv) != negate);
    }


    /**
     * Whether {@code dv} holds a numeric value — the cell already being a number, or its text
     * parsing as one.
     * <p>
     * ⭐⭐ Owner ruling, 2026-09-14: <i>"for all numeric column types we do not need any check, as
     * the cell is numeric already. For char columns … even string values with exponents are numeric
     * values, so is_numeric should return true for all values that can be parsed to either Double
     * or long."</i>
     * </p>
     * <p>
     * ⛔ This <b>fixes a defect</b>, it is not only a fast path. The previous implementation asked a
     * hand-rolled scan that deliberately rejected exponents — but a numeric cell's text comes from
     * {@code String.valueOf(double)}, which <em>produces</em> exponents outside roughly
     * [10<sup>-3</sup>, 10<sup>7</sup>). So {@code is_numeric(NUMCOL)} answered <b>false</b> for a
     * genuinely numeric cell holding {@code 0.00000000012} (rendered {@code "1.2E-10"}) — the same
     * string-rendering-leaks-into-a-verdict shape that ruling R9 was made about, reached from the
     * other side. Lab results and {@code --STRESN} routinely sit in that range.
     * </p>
     * <p>
     * A non-finite value is not a numeric <em>value</em>: an infinity, and a cell whose text is
     * {@code "NaN"} or {@code "Infinity"}, answer {@code false} — consistent with
     * {@link #isIntegerCell}. A missing cell answers {@code false}, so {@code not is_numeric} still
     * fires on a blank.
     * </p>
     * ⚠ Widened deliberately, and the widening is real: {@code +5}, {@code 1e5}, {@code 1.} and
     * {@code .5} are numeric where the old scan rejected them. ⭐ Owner ruling GS4 (b), 2026-10-23
     * ({@code PLAN-corej-engine-gaps-send} G-206): the three things {@code Double.parseDouble}
     * accepts that nobody chose — surrounding whitespace ({@code " 150"}, {@code "150 "}), a Java
     * float/double suffix ({@code 5f}, {@code 5d}) and a hex-float literal ({@code 0x1p3}) — are
     * <b>rejected</b>, in this predicate and in {@link ScalarSemantics#isIntegerString} alike
     * ({@link ScalarSemantics#isJdkOnlyNumberForm}). Until then {@code is_numeric(" 150")} was true
     * and {@code is_numeric(split_by("100; 150", ";"))} accepted the second token (SEND catalog
     * {@code COREJ-SEND-0329} / {@code 1062}). {@code num()} keeps the plain parse — see the guard.
     *
     * @param dv
     *            the cell.
     * @return {@code true} when the cell holds a finite numeric value.
     */
    private static boolean isNumericCell(IDataValue dv)
    {
        if (ScalarSemantics.isMissing(dv))
        {
            return false;
        }
        if (!isStringTyped(dv))
        {
            double d = dv.getValueAsDouble();
            if (!Double.isNaN(d))
            {
                // A numeric-typed cell: already a number, no text involved.
                return !Double.isInfinite(d);
            }
        }
        // A character cell — DataValueString.getValueAsDouble() is a hard NaN by contract (R1), and
        // a list ELEMENT cell (DataValues.of, a split_by token or a values([...]) member) is typed
        // STRING though its getValueAsDouble parses: G-206 found is_numeric(split_by(…)) reading
        // " 150" through that parse as "already a number". The type decides the path, so text is
        // judged as text wherever it lives — or a numeric cell holding NaN, which the parse below
        // rejects exactly as before.
        return isParsableNumber(dv.getValueAsString());
    }


    /**
     * Whether the cell's own type is {@link DataValueType#STRING} — text, whatever its
     * {@code getValueAsDouble()} happens to answer (a {@code DataValueString} is a hard
     * {@code NaN}; a {@code DataValues.of} element cell parses). The predicates
     * {@link #isNumericCell} / {@link #isIntegerCell} route by this, never by the double.
     */
    private static boolean isStringTyped(IDataValue dv)
    {
        return dv.getType() == DataValueType.STRING;
    }


    /**
     * Whether {@code s} parses as a finite number, by the ruling above — minus the JDK-only forms
     * GS4 (b) rejects ({@link ScalarSemantics#isJdkOnlyNumberForm}).
     *
     * @param s
     *            the text form.
     * @return {@code true} when it parses to a finite {@code double}.
     */
    private static boolean isParsableNumber(String s)
    {
        // the one caller returns first on a missing (so an empty) cell, and parseDouble refuses
        // "" anyway (CJ-2 C72)
        if (ScalarSemantics.isJdkOnlyNumberForm(s) || NumberText.cannotBeJavaDouble(s))
        {
            return false;
        }
        try
        {
            double d = Double.parseDouble(s);
            return !Double.isNaN(d) && !Double.isInfinite(d);
        }
        catch (NumberFormatException _)
        {
            return false;
        }
    }

    // -------------------------------------------------------------------------
    // Valid test code / variable name (is_valid_testcd / is_valid_name)
    // -------------------------------------------------------------------------


    /**
     * {@code is_valid_testcd(x)} — fires where the cell's string form is a valid findings-domain
     * <b>test code</b>: a hand-rolled scan (no regex) of the legacy
     * {@code ^[a-zA-Z_][a-zA-Z0-9_]{0,7}$} charset — first char {@code [A-Za-z_]}, every remaining
     * char {@code [A-Za-z0-9_]}, total length 1..8 (mixed case allowed). A missing cell folds to
     * {@code ""} (length 0), which is not a valid test code, so the predicate does not fire on a
     * blank and the {@code not is_valid_testcd} form fires on it — matching the legacy
     * {@code not_matches_regex} on an empty cell.
     */
    public static BitSet isValidTestcd(Vector v, int rowCount)
    {
        return stringPredicate(v, rowCount, s -> isValidIdentifier(s, false));
    }


    /**
     * {@code is_valid_name(x)} — fires where the cell's string form is a valid SAS/CDISC
     * <b>variable (column) name</b>: a hand-rolled scan (no regex) of the legacy
     * {@code ^[A-Z_][A-Z0-9_]{0,7}$} charset — first char {@code [A-Z_]}, every remaining char
     * {@code [A-Z0-9_]}, total length 1..8 (<b>uppercase only</b>). Missing/empty behaviour mirrors
     * {@link #isValidTestcd}.
     */
    public static BitSet isValidName(Vector v, int rowCount)
    {
        return stringPredicate(v, rowCount, s -> isValidIdentifier(s, true));
    }


    /**
     * Hand-rolled identifier scan backing {@link #isValidTestcd}/{@link #isValidName}. When
     * {@code upperOnly} is {@code false} the charset is {@code [A-Za-z_]} (first) / {@code
     * [A-Za-z0-9_]} (rest); when {@code true} it is the uppercase-only {@code [A-Z_]} / {@code
     * [A-Z0-9_]}. Length must be 1..8 inclusive.
     */
    private static boolean isValidIdentifier(String s, boolean upperOnly)
    {
        int n = s.length();
        if (n < 1 || n > 8)
        {
            return false;
        }
        for (int i = 0; i < n; i++)
        {
            char c = s.charAt(i);
            boolean upper = c >= 'A' && c <= 'Z';
            boolean lower = !upperOnly && c >= 'a' && c <= 'z';
            boolean digit = i > 0 && c >= '0' && c <= '9';
            boolean underscore = c == '_';
            if (!(upper || lower || digit || underscore))
            {
                return false;
            }
        }
        return true;
    }

    // -------------------------------------------------------------------------
    // Has-letter / has-digit (has_alpha / has_digit)
    // -------------------------------------------------------------------------


    /**
     * {@code has_alpha(x)} — fires where the cell contains at least one ASCII letter
     * {@code [A-Za-z]}. Mirrors the legacy {@code matches_regex ".*[a-zA-Z].*"} (an unanchored find
     * for a letter). A missing cell folds to {@code ""}, which has no letter, so it does not fire.
     */
    public static BitSet hasAlpha(Vector v, int rowCount)
    {
        return stringPredicate(v, rowCount, Primitives::containsAlpha);
    }


    /**
     * {@code has_digit(x)} — fires where the cell contains at least one ASCII digit {@code [0-9]}.
     * Mirrors the legacy {@code matches_regex ".*[0-9].*"}. Missing/empty does not fire.
     */
    public static BitSet hasDigit(Vector v, int rowCount)
    {
        return stringPredicate(v, rowCount, Primitives::containsDigit);
    }


    private static boolean containsAlpha(String s)
    {
        for (int i = 0; i < s.length(); i++)
        {
            char c = s.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z'))
            {
                return true;
            }
        }
        return false;
    }


    private static boolean containsDigit(String s)
    {
        for (int i = 0; i < s.length(); i++)
        {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9')
            {
                return true;
            }
        }
        return false;
    }


    /**
     * {@code is_complete_date_part} — Fix #157. Empty-string literal fix, exactly as
     * {@link #isInteger(Vector, int)}: a missing cell folds to {@code ""}, whose date portion is
     * not complete, so the function stays {@code false} on a blank and its negation fires on it.
     * Under the EC-43 contract an absent column is all-missing, so
     * {@code not is_complete_date_part(X)} fires on every row of one — a negative leaf that needs a
     * guard exactly like {@code not is_integer}.
     *
     * @see CalendarDates#isCompleteDatePart(String)
     */
    public static BitSet isCompleteDatePart(Vector v, int rowCount)
    {
        return scan(v, rowCount, (dv, _) -> CalendarDates
                .isCompleteDatePart(ScalarSemantics.isMissing(dv) ? "" : dv.getValueAsString()));
    }

}
