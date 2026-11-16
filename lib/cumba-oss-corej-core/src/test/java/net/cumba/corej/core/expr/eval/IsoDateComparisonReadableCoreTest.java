package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import net.cumba.corej.core.ShallowStackExtension;
import net.cumba.corej.core.exec.IsoDateCorpus;
import net.cumba.corej.core.exec.ScalarSemantics;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * The fast path's two guarded normalisation fixes, pinned differentially against the raw pre-Q16
 * formula:
 *
 * <ul>
 * <li>{@code Fix #229} — {@link IsoDateComparison#fires}'s fast path requires a <b>readable</b>
 * core on both sides, sharing {@link IsoDateBounds#isReadableCore} with
 * {@code IsoDateBounds.halfBound} ({@code Fix #220}) and {@link IsoDateBounds#isDetermined}
 * ({@code Fix #226}) rather than carrying a third copy of the predicate;</li>
 * <li>{@code Fix #250} — the fast path compares the <b>cores</b>, not the raw operands, so the
 * classification and the comparison read the same string.</li>
 * </ul>
 *
 * <h2>The two defects</h2>
 * <p>
 * The fast path gated on {@code IsoDateBounds.core} (which strips <b>once</b>) followed by
 * {@link CalendarDates#isCompleteDate} (which strips <b>again</b>), and then compared the
 * <b>raw</b> operands through {@link ScalarSemantics#compareIso}. On a <i>stacked</i> tail the two
 * strips disagree, so {@code fires("2012-06-15ZZ", "2012-06-16ZZ", <)} answered {@code true} for
 * two values whose hulls are both {@code null} and which {@link CalendarDates#isValidDate} calls
 * invalid dates ({@code Fix #229}). And a <i>readable</i> pair still compared raw text whose
 * normalisation differs from the cores' — no trim, no fractional-second strip, a length-bucket
 * precision tier — so {@code fires("2012-06-15.000", "2012-06-15T10:30:45", <)} answered
 * {@code true} because {@code detectIsoPrecision} called the first hour-precision and
 * {@code '.' < 'T'} ({@code Fix #250}, the owner's 2026-08-13 ruling: two complete dates compare on
 * the fast path at the minimal precision of both <b>cores</b>; only a definitive partial takes the
 * interval).
 * </p>
 *
 * <h2>&#9873;&#9873; Why the population here is the PAIR space</h2>
 * <p>
 * {@code Fix #220}'s census measured the <b>mixed</b> case ({@code "2012-06-15ZZ"} against
 * {@code "2012-05"}), which <b>cannot reach the fast path at all</b> — the right operand is not
 * complete. A census over <i>one</i> operand is structurally blind to a defect gated on
 * <b>both</b>. Measured exhaustively here at the wave-33 lane-D merge: for a fixed unreadable left
 * operand, only <b>93</b> of the {@code 60 463} distinct corpus values are counterparts that can
 * move the verdict — <b>0.154%</b>. A single-operand census picking one arbitrary counterpart
 * therefore sees nothing 99.85% of the time, which is exactly what happened.
 * </p>
 *
 * <h2>&#9888;&#9888; Which tests catch what — MEASURED, not assumed</h2>
 * <p>
 * &#9888; The neuter matrix below is the {@code Fix #229}-era measurement, kept as the record of
 * why the class is shaped this way; the class was <b>redesigned as a two-family differential</b> at
 * {@code Fix #250} (the "before" side of every differential test is
 * {@link Operator#rawFastPathFormula}, computed live, so a zero-sized moved family fails its count
 * assertion rather than passing vacuously). Three of the {@code Fix #229}-era eight derived their
 * expectations <i>from</i> {@link IsoDateBounds#isReadableCore}, so neutering that predicate made
 * their "unreadable" arm <b>vacuous</b> rather than red. Run at the lane-D merge, three neuters
 * &times; the whole class (8 tests):
 * </p>
 * <table border="1">
 * <caption>Failures per neuter</caption>
 * <tr>
 * <th>neuter</th>
 * <th>fails</th>
 * <th>survives (i.e. does NOT catch it)</th>
 * </tr>
 * <tr>
 * <td><b>N1</b> — drop the two conjuncts from {@code fires}</td>
 * <td>4 / 8</td>
 * <td>{@code theMixedCaseCannotMove}, both of {@link Safety}, {@code theUnreadable…Fifteen} (all
 * four are statements about the <i>predicate</i>, which N1 leaves intact)</td>
 * </tr>
 * <tr>
 * <td><b>N2</b> — {@code isReadableCore} returns {@code true} unconditionally</td>
 * <td>5 / 8</td>
 * <td>{@code fastPathIsTakenExactly…} and both of {@link Safety} — vacuous, as above</td>
 * </tr>
 * <tr>
 * <td><b>N3</b> — <b>both</b> at once</td>
 * <td>5 / 8</td>
 * <td>the same three</td>
 * </tr>
 * </table>
 * <p>
 * &#9873; So the class as a whole does <b>not</b> go green under the double neuter that
 * {@code Fix #226}'s property test went green under — but three of its tests individually do, and
 * that is the limit to state. What carries N3 is
 * {@link TheMovedSet#theFifteenNeverTakeTheFastPath_literalAnchored}: it names the fifteen operands
 * and their expected verdicts as <b>literals</b> and consults no predicate at all, so no change to
 * {@code isReadableCore} can make it vacuous. {@link TheMovedSet#theWorkedExampleFromThePlan} does
 * the same with a pair neither of whose operands is in the corpus.
 * </p>
 * <p>
 * Outside this class, neutering {@code isReadableCore} is additionally caught by
 * {@code IsoDateBoundsDispatchTest.MovedByFix220.theMovedSetIsExactlyTheListedInputs} and
 * {@code IsoDateBoundsTest.Determinacy.isDeterminedImpliesCanPositionEverywhereInTheCorpus}, which
 * read the same predicate through the bound and determinacy paths.
 * </p>
 */
@ExtendWith(ShallowStackExtension.class)
@DisplayName("Fix #229 + #250 — the fast path requires readable cores and compares them")
class IsoDateComparisonReadableCoreTest
{

    /**
     * The six operators {@code ExprCompiler.compileDate} emits, in
     * {@code (direction, orEqual, negate)} form — see {@code ExprCompiler.dateDirection} /
     * {@code dateOrEqual}. There is no seventh: only {@code date_not_equal_to} sets {@code negate},
     * and it always arrives with {@code direction == 0}.
     */
    private static final List<Operator> OPERATORS = List.of(new Operator("==", 0, true, false),
            new Operator("!=", 0, true, true), new Operator(">", 1, false, false),
            new Operator(">=", 1, true, false), new Operator("<", -1, false, false),
            new Operator("<=", -1, true, false));

    /**
     * &#9888; <b>The moved set's operands, as literals.</b> Measured over {@link IsoDateCorpus} at
     * the wave-33 lane-D merge: exactly these fifteen distinct values are calendar-complete after
     * <i>two</i> strips yet undecodable after <i>one</i>, so exactly these fifteen used to reach
     * the fast path with no readable core. They are the same fifteen {@code Fix #226} recorded as
     * {@code IsoDateBoundsDispatchTest.MovedByFix220.THE_DETERMINED_BUT_UNPOSITIONABLE_SET} —
     * necessarily so, because both gates are {@code core != null && isCompleteDate(core)}.
     *
     * <p>
     * &#9873; The arithmetic: {@code Fix #220}'s thirty stacked-decoration inputs are six canonical
     * tiers &times; five stacked tails; only the three tiers whose stripped length is 10/16/19 can
     * satisfy {@code isCompleteDate}, so 3 &times; 5 = 15.
     * </p>
     *
     * <p>
     * &#9873; <b>Re-derived 2026-10-24, {@code PLAN-invalid-date-iso-forms} unit IV7 (C13):
     * twelve.</b> {@code -99:99} is no longer an offset, so the three {@code …-99:99+01:00}
     * operands are not calendar-complete after any number of strips — malformed outright — and
     * never reached the fast path's gate in the first place. The grid the differential lives in
     * moved with the corpus: 93 &rarr; 88 eligible operands (the six {@code -99:99} /
     * {@code -99:99+01:00} complete-tier values left; {@code +05:30} on the three complete tiers
     * and, by EB1, on the hour tier — rendered at minute precision — joined), so the readability
     * family is 12 &times; 88 &times; 2 &minus; 12&sup2; = 1 968 pairs / 5 904 verdicts, the
     * raw/core family 242 pairs / 968 verdicts, the union 2 210 / 6 872. Every figure below is the
     * re-derived one; the prose keeps the measured history.
     * </p>
     *
     * <p>
     * &#9873; <b>Re-derived 2026-10-25, the J-a fold (R1, the EB1 hull): 88 &rarr; 87.</b> The
     * hour-precision operand with the half-hour offset, {@code 2012-06-15T10+05:30}, left the
     * eligible set: its core {@code 2012-06-15T04:30} is a complete minute, but the value is the
     * whole local hour, so the shipped gate ({@code Side.complete}) sends it down the hull path and
     * {@link #fastPathEligible} says so too. Term by term: readability 12 &times; 87 &times; 2
     * &minus; 12&sup2; = 1 944 pairs / 5 832 verdicts (3 per pair, as before); raw/core 242 &rarr;
     * 236 — the six ordered pairs of that operand with the three day-tier {@code '.'}-tail values
     * ({@code 2012-06-15.000}, {@code 2012-06-15.5}, {@code 2012-06-15.000Z}), whose raw reading at
     * the common tier set {@code 2012-06-15.00} against {@code 2012-06-15T04} ({@code '.'} sorts
     * before {@code 'T'}) while the cores are the same day — 6 &times; 4 = 24 verdicts, 12 up and
     * 12 down, so 968 &rarr; 944; the union 2 180 / 6 776.
     * </p>
     *
     * <p>
     * &#9873; <b>Re-derived 2026-10-25, the J-a fold (R1 LOW: a fraction follows a TIME field): 87
     * &rarr; 82.</b> The five day-tier fraction operands ({@code 2012-06-15.000}, {@code .000Z},
     * {@code .000ZZ}, {@code .10}, {@code .5}) are malformed now and left the eligible set;
     * {@code 2012-06-15.000ZZ} was one of the twelve unreadable ones, so the readability family is
     * 11 &times; 82 &times; 2 &minus; 11&sup2; = 1 683 pairs / 5 049 verdicts. The raw/core family
     * shrank from 236 to <b>52</b>: the day-tier fraction values carried 184 of its pairs (each
     * compared raw as {@code 2012-06-15.00} against a {@code 'T'} value of the same day); what
     * remains is the <i>minute</i>-tier fraction trio {@code 2012-06-15T10:30.000} / {@code .000Z}
     * / {@code .45} against the eight second-tier values of that minute, both orders (48), plus
     * {@code .45} against {@code .000} / {@code .000Z} both orders (4) — 52 &times; 4 = 208
     * verdicts, 104 up and 104 down; the union 1 735 / 5 257.
     * </p>
     *
     * <p>
     * &#9873; <b>Re-derived 2026-10-25, the J-a fold 2 (a fraction on the hour / minute beside an
     * offset is truncated before the offset is applied): raw/core 52 &rarr; 34.</b> The raw formula
     * is computed live through {@code compareIso}, whose {@code normalizeToUtc} now reads
     * {@code 2012-06-15T10:30.000Z} as the minute {@code 2012-06-15T10:30} (before, the parse of
     * {@code 10:30.000} failed and the raw reading kept the fraction), so that operand's raw
     * reading agrees with its core and its 18 ordered pairs (the eight second-tier values of the
     * minute and {@code .45}, both orders) left the family: 34 &times; 4 = 136 verdicts, 68 up and
     * 68 down; the union 1 717 / 5 185. The readability family is unchanged.
     * </p>
     *
     * <p>
     * If this list needs editing, say why in
     * {@code plans/done/PLAN-isodatecomparison-readable-core.md} &sect; Results.
     * </p>
     */
    private static final List<String> UNREADABLE_FAST_PATH_OPERANDS = List.of(
            "2012-06-15+01:00+01:00", "2012-06-15T10:30+01:00+01:00", "2012-06-15T10:30.000ZZ",
            "2012-06-15T10:30:45+01:00+01:00", "2012-06-15T10:30:45.000ZZ",
            "2012-06-15T10:30:45Z+01:00", "2012-06-15T10:30:45ZZ", "2012-06-15T10:30Z+01:00",
            "2012-06-15T10:30ZZ", "2012-06-15Z+01:00", "2012-06-15ZZ");

    /**
     * The number of distinct corpus values that reach the fast-path gate at all — the grid the
     * whole differential lives inside. Recorded so a corpus change surfaces as a red here rather
     * than as a silently different census.
     */
    private static final int FAST_PATH_ELIGIBLE_OPERANDS = 82;

    /**
     * |U&times;F &cup; F&times;U| = 15 &times; 93 &times; 2 &minus; 15&sup2; — the ordered pairs
     * {@code Fix #229} moved (readability family), every verdict {@code true} &rarr; {@code false}.
     */
    private static final int READABILITY_MOVED_PAIRS = 1683;

    /** The readability family's moved verdicts — a strict narrowing, findings only removed. */
    private static final int READABILITY_MOVED_VERDICTS = 5049;

    /**
     * The raw/core family {@code Fix #250} moved: readable <i>valid/valid</i> pairs whose raw
     * reading disagrees with their cores' reading through {@link ScalarSemantics#compareIso}. Every
     * pair carries a {@code '.'}-tail on at least one side and flips to <i>equal</i> under the core
     * reading, so each moves exactly <b>4</b> verdicts — two up, two down.
     */
    private static final int RAW_CORE_MOVED_PAIRS = 34;

    /** The raw/core family's moved verdicts: 520 {@code false→true} + 520 {@code true→false}. */
    private static final int RAW_CORE_MOVED_VERDICTS = 136;

    /**
     * The complete differential against the raw pre-Q16 formula — the union of the two disjoint
     * families (2 565 + 260, 7 695 + 1 040).
     */
    private static final int MOVED_PAIRS = 1717;

    /** Union verdicts: 8 215 {@code true→false} + 520 {@code false→true}. */
    private static final int MOVED_VERDICTS = 5185;

    private record Operator(String symbol, int direction, boolean orEqual, boolean negate)
    {

        boolean fires(String a, String b)
        {
            return IsoDateComparison.fires(a, b, direction, orEqual, negate);
        }


        /**
         * The raw pre-Q16 fast-path answer — {@code negate != matchCmp(compareIso(a, b), …)} over
         * the <b>raw</b> operands, verbatim from the branch as it stood before {@code Fix #229}
         * guarded it and {@code Fix #250} re-read it through the cores. The differential's "before"
         * side for BOTH families, computed live so the assertions do not depend on an archived
         * build.
         */
        boolean rawFastPathFormula(String a, String b)
        {
            return negate != ScalarSemantics.matchCmp(ScalarSemantics.compareIso(a, b), direction,
                    orEqual);
        }


        /**
         * The {@code Fix #250} fast-path answer — the same formula over the operands' <b>cores</b>.
         * What the shipped branch now computes when both cores are readable and complete.
         */
        boolean coreFastPathFormula(String a, String b)
        {
            String ca = IsoDateBounds.core(a);
            String cb = IsoDateBounds.core(b);
            return negate != ScalarSemantics.matchCmp(
                    ScalarSemantics.compareIso(ca == null ? "" : ca, cb == null ? "" : cb),
                    direction, orEqual);
        }
    }

    /** Distinct corpus values, in corpus order. */
    private static List<String> corpus()
    {
        return List.copyOf(new LinkedHashSet<>(IsoDateCorpus.all()));
    }


    /**
     * {@code true} iff the operand clears the fast-path gate as it stood before {@code Fix #229} —
     * a complete core — and, since the J-a fold (R1, EB1), is not an hour-precision value with a
     * sub-hour offset: that shape's core is a complete minute, but the value is the whole local
     * hour and takes the hull path by design ({@code IsoDateBounds.subHourOffsetAt}). The
     * differential below measures Fix #229 / #250 inside the shipped gate's grid, so the gate's
     * third conjunct is taken here too (one corpus operand, {@code 2012-06-15T10+05:30}).
     */
    private static boolean fastPathEligible(String s)
    {
        String core = IsoDateBounds.core(s);
        return core != null && CalendarDates.isCompleteDate(core)
                && IsoDateBounds.subHourOffsetAt(s.trim()) < 0;
    }


    private static boolean readableCore(String s)
    {
        String core = IsoDateBounds.core(s);
        return core != null && IsoDateBounds.isReadableCore(core);
    }


    private static List<String> fastPathEligibleOperands()
    {
        List<String> out = new ArrayList<>();
        for (String s : corpus())
        {
            if (fastPathEligible(s))
            {
                out.add(s);
            }
        }
        return out;
    }

    @Nested
    @DisplayName("the invariant — the fast path is taken exactly when both cores are readable")
    class TheInvariant
    {

        /**
         * &#9873;&#9873; <b>The invariant, asserted rather than the id list.</b> "Took the fast
         * path" is not directly observable, so it is pinned by a <b>decisive witness</b>: on the
         * fast path {@code ==} and {@code !=} are exact complements ({@code negate != matchCmp(…)}
         * of the same comparison), so <i>exactly one</i> of them is true; on the hull path with an
         * unbounded operand <b>both</b> are false, which the fast path can never produce. So:
         *
         * <ul>
         * <li>both cores readable &rArr; every one of the six verdicts equals the {@code Fix #250}
         * <b>core</b> formula, i.e. the fast path <i>was</i> taken — and it read the cores, not the
         * raw text ({@code Fix #250} changed the formula asserted here from
         * {@link Operator#rawFastPathFormula} to {@link Operator#coreFastPathFormula}; the raw
         * formula disagrees with the shipped branch on exactly the {@code RAW_CORE_MOVED_PAIRS},
         * which {@link TheMovedSet} pins);</li>
         * <li>either core unreadable &rArr; {@code ==} and {@code !=} are both false, i.e. the fast
         * path was <i>not</i> taken.</li>
         * </ul>
         *
         * <p>
         * Exhaustive over the whole F &times; F grid — and that grid is the whole story: a pair can
         * only move if the old code took the fast path (both operands eligible) and the new code
         * does not (at least one unreadable) or reads the cores where the old code read raw text,
         * so every moving pair lies inside it. The grid is 93 &times; 93 = 8 649 pairs &times; 6
         * operators.
         * </p>
         */
        @Test
        void fastPathIsTakenExactlyWhenBothCoresAreReadable()
        {
            List<String> eligible = fastPathEligibleOperands();
            assertEquals(FAST_PATH_ELIGIBLE_OPERANDS, eligible.size(),
                    "the fast-path-eligible operand set changed size; re-run the census");
            for (String a : eligible)
            {
                for (String b : eligible)
                {
                    boolean bothReadable = readableCore(a) && readableCore(b);
                    for (Operator op : OPERATORS)
                    {
                        if (bothReadable)
                        {
                            assertEquals(op.coreFastPathFormula(a, b), op.fires(a, b),
                                    () -> "both cores readable, so the fast path must be taken "
                                            + "and must read the CORES: " + a + " " + op.symbol()
                                            + " " + b);
                        }
                    }
                    if (!bothReadable)
                    {
                        // ⭐ H1b (2026-09-17): the hull path's unbounded branch now answers
                        // `negate`, so == is false there and != is TRUE. Both halves still
                        // discriminate — the fast path for an equal-core pair answers == true /
                        // != false, i.e. the exact opposite of what the hull answers — so this
                        // remains a two-sided instrument rather than a one-sided one.
                        assertFalse(IsoDateComparison.fires(a, b, 0, true, false),
                                () -> "an unreadable core must not reach the fast path: " + a
                                        + " == " + b);
                        assertTrue(IsoDateComparison.fires(a, b, 0, true, true),
                                () -> "an unreadable core must answer the hull's negate: " + a
                                        + " != " + b);
                    }
                }
            }
        }


        /**
         * &#9873; <b>&sect;1.1 made checkable — the mixed case cannot move, and that is why a
         * single-operand census was blind.</b> Pair each of the fifteen unreadable operands with a
         * counterpart that is <i>not</i> fast-path-eligible and neither the old nor the new code
         * takes the fast path; both answer through the hull, which is unbounded on the unreadable
         * side, so all six verdicts are false in both directions.
         *
         * <p>
         * <b>Sampling rule.</b> The exhaustive form is 15 &times; 60 463 &times; 2 = 1 813 890
         * pairs and runs for ~53 s, too slow for the suite; it was run in full at the lane-D merge
         * and its result is recorded in {@code plans/done/PLAN-isodatecomparison-readable-core.md}
         * &sect; Results (1 395 movers per direction, <b>all</b> with a fast-path-eligible
         * counterpart, none in the mixed class). What runs here is a <b>seeded uniform sample of 3
         * 000 distinct corpus values</b> ({@code Random(20260811)}, sampled without replacement by
         * index), both operand orders — 90 000 pairs.
         * </p>
         */
        @Test
        void theMixedCaseCannotMove_theBlindSpotOfASingleOperandCensus()
        {
            List<String> all = corpus();
            Random rnd = new Random(20_260_811L);
            Set<Integer> picked = new LinkedHashSet<>();
            while (picked.size() < 3_000)
            {
                picked.add(rnd.nextInt(all.size()));
            }
            int mixedPairs = 0;
            for (int i : picked)
            {
                String other = all.get(i);
                if (fastPathEligible(other))
                {
                    continue;
                }
                mixedPairs++;
                for (String u : UNREADABLE_FAST_PATH_OPERANDS)
                {
                    for (Operator op : OPERATORS)
                    {
                        // H1b: "through the hull" is false for the five predicates and TRUE for
                        // !=, whose `negate` the unbounded branch now returns.
                        assertEquals(op.negate(), op.fires(u, other),
                                () -> "mixed pair must answer through the hull: " + u + " "
                                        + op.symbol() + " " + other);
                        assertEquals(op.negate(), op.fires(other, u),
                                () -> "mixed pair must answer through the hull: " + other + " "
                                        + op.symbol() + " " + u);
                    }
                }
            }
            assertTrue(mixedPairs > 2_900,
                    "the sample should be almost entirely mixed — fast-path-eligible values are "
                            + "0.154% of the corpus; got " + mixedPairs);
        }
    }


    @Nested
    @DisplayName("Fix #229 — the moved set, recorded")
    class TheMovedSet
    {

        /**
         * The operand half of the census: the unreadable-but-complete values are exactly the
         * fifteen recorded, no more and no fewer.
         */
        @Test
        void theUnreadableFastPathOperandsAreExactlyTheListedFifteen()
        {
            Set<String> found = new TreeSet<>();
            for (String s : corpus())
            {
                if (fastPathEligible(s) && !readableCore(s))
                {
                    found.add(s);
                }
            }
            assertEquals(new TreeSet<>(UNREADABLE_FAST_PATH_OPERANDS), found,
                    "Fix #229 moves a different operand set than the one recorded");
        }


        /**
         * The pair half, measured differentially against {@link Operator#rawFastPathFormula}: which
         * ordered pairs move, in which direction, and to which of the two disjoint families each
         * belongs.
         *
         * <p>
         * &#9873; <b>The readability family ({@code Fix #229}) narrows; the raw/core family
         * ({@code Fix #250}) flips to <i>equal</i>.</b> A pair with an unreadable core falls
         * through to the hull path, whose bounds are {@code null}, whose answer is {@code false}
         * for all six operators — every such verdict moves {@code true} &rarr; {@code false}.
         * &#9888; Since <b>H1b</b> (2026-09-17) that hull answer is {@code negate} rather than a
         * bare {@code false}, so the {@code !=} operator reads {@code true} there; the census
         * normalises that one flip away (see the loop body) so its four recorded constants keep
         * measuring Fix #229/#250 and nothing else. A readable pair moves exactly when its raw
         * reading disagrees with its cores' reading; both operands are then
         * {@link CalendarDates#isValidDate}-valid, at least one carries a {@code '.'}-tail, the
         * core comparison answers <i>equal</i>, and exactly <b>4</b> verdicts move —
         * {@code ==}/{@code >=}/{@code <=} gain two, {@code !=} and one strict inequality lose two.
         * <i>(Before {@code Fix #250} this test asserted every moved verdict was
         * {@code true → false}; the 260-pair raw/core family moves both directions, which is the
         * fix working — 520 up, 520 down.)</i>
         * </p>
         */
        @Test
        void theMovedSetSplitsIntoTheTwoFamilies()
        {
            List<String> eligible = fastPathEligibleOperands();
            int readabilityPairs = 0;
            int readabilityVerdicts = 0;
            int rawCorePairs = 0;
            int rawCoreVerdicts = 0;
            int rawCoreUp = 0;
            int rawCoreDown = 0;
            for (String a : eligible)
            {
                for (String b : eligible)
                {
                    boolean bothReadable = readableCore(a) && readableCore(b);
                    int moved = 0;
                    int up = 0;
                    for (Operator op : OPERATORS)
                    {
                        boolean before = op.rawFastPathFormula(a, b);
                        // ⭐⭐ H1b is NORMALISED OUT of this census, deliberately, and the four
                        // recorded constants below are therefore UNCHANGED by the ruling — which
                        // is a stronger statement than re-deriving them would have been: it says
                        // H1b moved nothing in this space except the one flip it was ruled to
                        // move. An unreadable core has a null hull bound, so since H1b the != of
                        // such a pair answers `negate` (true) instead of false; the two
                        // assertions here prove that shape pair-by-pair before undoing it, so the
                        // undo cannot hide a different change. Fix #229/#250's subject is the
                        // PREDICATE, and that is what the census measures.
                        boolean after = op.fires(a, b);
                        if (!bothReadable)
                        {
                            assertFalse(IsoDateComparison.fires(a, b, 0, true, false),
                                    () -> "H1b shape: == is false on an unbounded hull");
                            assertTrue(IsoDateComparison.fires(a, b, 0, true, true),
                                    () -> "H1b shape: != answers negate on an unbounded hull");
                            after = false;
                        }
                        if (before != after)
                        {
                            moved++;
                            if (after)
                            {
                                up++;
                            }
                            if (!bothReadable)
                            {
                                assertTrue(before,
                                        () -> "the readability family must narrow "
                                                + "(true -> false), never add a finding: " + a + " "
                                                + op.symbol() + " " + b);
                            }
                        }
                    }
                    if (moved == 0)
                    {
                        continue;
                    }
                    if (!bothReadable)
                    {
                        readabilityPairs++;
                        readabilityVerdicts += moved;
                        assertEquals(0, up,
                                () -> "readability family is a strict narrowing: " + a + " / " + b);
                    }
                    else
                    {
                        rawCorePairs++;
                        rawCoreVerdicts += moved;
                        rawCoreUp += up;
                        rawCoreDown += moved - up;
                        assertTrue(CalendarDates.isValidDate(a) && CalendarDates.isValidDate(b),
                                () -> "every raw/core mover is a valid/valid pair: " + a + " / "
                                        + b);
                        assertTrue(a.contains(".") || b.contains("."),
                                () -> "every raw/core mover carries a '.'-tail: " + a + " / " + b);
                        assertEquals(4, moved, () -> "a raw/core mover moves exactly 4 verdicts: "
                                + a + " / " + b);
                        String ca = IsoDateBounds.core(a);
                        String cb = IsoDateBounds.core(b);
                        assertEquals(0,
                                ScalarSemantics.compareIso(ca == null ? "" : ca,
                                        cb == null ? "" : cb),
                                () -> "a raw/core mover flips to EQUAL under the core reading: " + a
                                        + " / " + b);
                    }
                }
            }
            assertEquals(READABILITY_MOVED_PAIRS, readabilityPairs,
                    "the readability family's pair count changed");
            assertEquals(READABILITY_MOVED_VERDICTS, readabilityVerdicts,
                    "the readability family's verdict count changed");
            assertEquals(RAW_CORE_MOVED_PAIRS, rawCorePairs,
                    "the raw/core family's pair count changed");
            assertEquals(RAW_CORE_MOVED_VERDICTS, rawCoreVerdicts,
                    "the raw/core family's verdict count changed");
            assertEquals(RAW_CORE_MOVED_VERDICTS / 2, rawCoreUp,
                    "the raw/core family moves symmetrically: 520 false->true");
            assertEquals(RAW_CORE_MOVED_VERDICTS / 2, rawCoreDown,
                    "the raw/core family moves symmetrically: 520 true->false");
            assertEquals(MOVED_PAIRS, readabilityPairs + rawCorePairs,
                    "the union pair count changed");
            assertEquals(MOVED_VERDICTS, readabilityVerdicts + rawCoreVerdicts,
                    "the union verdict count changed");
        }


        /**
         * &#9873;&#9873; <b>The double-neuter catcher.</b> Literals only — no call to
         * {@link IsoDateBounds#isReadableCore}, no corpus derivation. Removing the guard from
         * {@code fires} reds it; neutering {@code isReadableCore} to a constant {@code true} reds
         * it too, because the fifteen would then take the fast path again and answer {@code true}
         * for {@code ==} against themselves.
         */
        @Test
        void theFifteenNeverTakeTheFastPath_literalAnchored()
        {
            for (String u : UNREADABLE_FAST_PATH_OPERANDS)
            {
                for (Operator op : OPERATORS)
                {
                    // H1b: the hull's unbounded branch answers `negate`, so != is true and the
                    // other five are false. The double-neuter property is unaffected: neutering
                    // isReadableCore sends these back to the fast path, where u == u answers TRUE
                    // and u != u answers FALSE — both the opposite of the line below.
                    assertEquals(op.negate(), op.fires(u, u), () -> u + " " + op.symbol() + " " + u
                            + " must answer through the hull");
                    assertEquals(op.negate(), op.fires(u, "2012-06-15"), () -> u + " " + op.symbol()
                            + " 2012-06-15 must answer through the hull");
                    assertEquals(op.negate(), op.fires("2012-06-15", u), () -> "2012-06-15 "
                            + op.symbol() + " " + u + " must answer through the hull");
                }
            }
        }


        /**
         * D2 — the plan's worked example, with a right operand that appears nowhere in
         * {@link IsoDateCorpus}, so the fix cannot be corpus-shaped. {@code true} before
         * {@code Fix #229}, {@code false} after.
         */
        @Test
        void theWorkedExampleFromThePlan()
        {
            assertFalse(IsoDateComparison.fires("2012-06-15ZZ", "2012-06-16ZZ", -1, false, false),
                    "two values with null hulls, both invalid dates, must not compare as dates");
            assertFalse(CalendarDates.isValidDate("2012-06-15ZZ"));
            assertFalse(CalendarDates.isValidDate("2012-06-16ZZ"));
        }
    }


    @Nested
    @DisplayName("Fix #250 — the fast path compares the CORES, literal-anchored")
    class TheCoreComparison
    {

        /**
         * The plan's worked example, as literals — no predicate, no corpus derivation, so no neuter
         * can make it vacuous. The plan wrote it with the day-tier {@code 2012-06-15.000}; since
         * the J-a fold (R1 LOW) a fraction follows a <i>time</i> field, so that value is malformed
         * and the example moved one tier down. Raw, {@code detectIsoPrecision("2012-06-15T10:30
         * .000")} is 19 (its length) and {@code '.' < ':'}, so {@code <} answered {@code true} and
         * {@code ==} answered {@code false}; through the cores the fractional minute is the minute
         * {@code 2012-06-15T10:30}, the second-tier operand truncates to it, and the pair compares
         * <i>equal</i>. The raw formula is computed live alongside, so the "before" side is
         * asserted rather than remembered. The day-tier value is pinned as what it is now: no date,
         * so {@code ==} and {@code <} are both {@code false} and {@code !=} answers the unbounded
         * hull's {@code negate} (H1b).
         */
        @Test
        void theFractionalTailWorkedExample()
        {
            Operator eq = OPERATORS.get(0);
            Operator lt = OPERATORS.get(4);
            assertFalse(eq.rawFastPathFormula("2012-06-15T10:30.000", "2012-06-15T10:30:45"),
                    "raw: the pair reads unequal — half of what makes this test non-vacuous");
            assertTrue(lt.rawFastPathFormula("2012-06-15T10:30.000", "2012-06-15T10:30:45"),
                    "raw: '.' < ':' really does order the pair — the other half");
            assertFalse(lt.fires("2012-06-15T10:30.000", "2012-06-15T10:30:45"),
                    "'<' no longer fires: the cores are the same minute");
            assertTrue(eq.fires("2012-06-15T10:30.000", "2012-06-15T10:30:45"),
                    "'==' fires: a minute-precision core equals the same minute at any finer precision");
            assertFalse(CalendarDates.isValidDate("2012-06-15.000"),
                    "the plan's original operand: a fraction on a day is not ISO 8601");
            assertFalse(eq.fires("2012-06-15.000", "2012-06-15T10:30:45"));
            assertFalse(lt.fires("2012-06-15.000", "2012-06-15T10:30:45"));
            assertTrue(OPERATORS.get(1).fires("2012-06-15.000", "2012-06-15T10:30:45"),
                    "!= answers negate on an unbounded hull (H1b)");
        }


        /**
         * The both-directions pin: {@code "2012-06-15T10:30.45"} vs {@code "2012-06-15T10:30.000"}
         * — raw, both read as second tier by length and {@code '4' > '0'} says <i>not equal</i>;
         * the cores are both the minute {@code 2012-06-15T10:30}. {@code ==} gains a finding
         * ({@code false → true}) and {@code !=} loses one ({@code true → false}) — the &sect;4
         * symmetry, one concrete pair. (Was the day-tier pair {@code .10} / {@code .000}, malformed
         * since the J-a fold.)
         */
        @Test
        void theMovedFamilyMovesBothDirections()
        {
            Operator eq = OPERATORS.get(0);
            Operator ne = OPERATORS.get(1);
            assertFalse(eq.rawFastPathFormula("2012-06-15T10:30.45", "2012-06-15T10:30.000"));
            assertTrue(eq.fires("2012-06-15T10:30.45", "2012-06-15T10:30.000"),
                    "== gains: false -> true");
            assertTrue(ne.rawFastPathFormula("2012-06-15T10:30.45", "2012-06-15T10:30.000"));
            assertFalse(ne.fires("2012-06-15T10:30.45", "2012-06-15T10:30.000"),
                    "!= loses: true -> false");
        }


        /**
         * &#9888; The family {@code IsoDateCorpus} cannot see (&sect;2 (ii)): {@code compareIso}
         * does not trim, and {@code Primitives.dateComparison} passes the resolved string through
         * untrimmed, so a <b>leading-space</b> operand never compared equal to its trimmed twin —
         * the corpus alphabet has no space, so this is pinned here as literals. Trailing space was
         * already eaten by the min-precision truncation (raw tier of {@code "2012-06-15 "} is still
         * 10... it is 11 characters, tier 10, truncated back to the date), asserted as the control
         * so the leading-space assertion is about the LEADING side specifically.
         */
        @Test
        void aLeadingSpaceOperandHasNoCore()
        {
            Operator eq = OPERATORS.get(0);
            assertFalse(eq.rawFastPathFormula(" 2012-06-15", "2012-06-15"),
                    "raw: the leading space keeps the pair unequal — the family is real");
            // GS4 (b) (PF-cumba-corej round 3): a leading blank is no ISO 8601 shape, so the
            // padded operand has no core and is not equal to the date (until then the core was
            // trimmed and the pair compared equal)
            assertFalse(eq.fires(" 2012-06-15", "2012-06-15"),
                    "a leading-blank operand has no core, so the pair does not compare equal");
            assertTrue(eq.rawFastPathFormula("2012-06-15 ", "2012-06-15"),
                    "control: TRAILING space was already equal raw (truncation eats it)");
            assertTrue(eq.fires("2012-06-15 ", "2012-06-15"), "and still is");
            // RV-PF3 LOW-2, the user-visible consequence: one side unbounded, so != FIRES on a
            // leading-blank date (it did not while the core was trimmed); every ordering is false
            Operator ne = OPERATORS.get(1);
            assertTrue(ne.fires(" 2012-06-15", "2012-06-15"),
                    "!= fires: a leading-blank operand has no hull");
            for (Operator op : OPERATORS.subList(2, OPERATORS.size()))
            {
                assertFalse(op.fires(" 2012-06-15", "2012-06-15"), op.symbol());
            }
        }


        /**
         * RV-PF3 MED-1: the trailing padding a core drops is {@link String#trim()}'s set (every
         * char up to U+0020), the same set the raw-text readers strip — a trailing NUL is dropped,
         * an ideographic space (U+3000) is not, and an hour with a sub-hour offset padded by one is
         * unpositionable rather than read as a determined minute (the hull of its unpadded twin is
         * the whole local hour).
         */
        @Test
        void trailingPaddingIsTrimsSetOnEveryReader()
        {
            Operator eq = OPERATORS.get(0);
            Operator ne = OPERATORS.get(1);
            assertTrue(eq.fires("2012-06-15\u0000", "2012-06-15"), "a trailing NUL is dropped");
            assertFalse(ne.fires("2012-06-15\u0000", "2012-06-15"));
            assertNull(IsoDateBounds.lower("2012-06-15\u3000"), "an ideographic space is kept");
            assertTrue(ne.fires("2012-06-15\u3000", "2012-06-15"));
            assertNull(IsoDateBounds.lower("2003-12-15T08+05:30\u3000"));
            assertNull(IsoDateBounds.upper("2003-12-15T08+05:30\u3000"));
            assertFalse(OPERATORS.get(OPERATORS.size() - 1).fires("2003-12-15T08+05:30\u3000",
                    "2003-12-15T02:45Z"), "no verdict from a wrong hull");
        }


        /**
         * &sect;3's central claim, spot-pinned: a pair with a definitive partial still takes the
         * interval path — {@code Fix #250} moves nothing there. (The exhaustive statement is
         * {@code DateComparisonPartialSemanticsTest}'s matrix; this pin just keeps the boundary
         * visible next to the fast-path tests.)
         */
        @Test
        void partialOperandsStillTakeTheIntervalPath()
        {
            for (Operator op : OPERATORS)
            {
                assertFalse(op.fires("2012-06", "2012-06-15"),
                        () -> "a month-precision operand cannot be ordered against a day inside "
                                + "it: " + op.symbol());
            }
            assertTrue(OPERATORS.get(2).fires("2012-07-01", "2012-06"),
                    "> : after the whole month — the interval path still orders what it can");
        }
    }


    @Nested
    @DisplayName("D5 — the guard rejects only isValidDate-rejects; valid/valid moves only raw/core")
    class Safety
    {

        /**
         * &#11088; <b>The safety property, asserted over the corpus rather than spot-checked.</b> A
         * singly-decorated <i>valid</i> value must never be pushed off the fast path: if the new
         * guard rejects an operand, {@link CalendarDates#isValidDate} must already reject it too.
         * Measured: all fifteen rejected operands are {@code isValidDate}-invalid, so the fix
         * removes findings only from rows a conformance run already reports as bad dates.
         */
        @Test
        void theGuardRejectsOnlyWhatIsValidDateAlreadyRejects()
        {
            for (String s : corpus())
            {
                if (fastPathEligible(s) && !readableCore(s))
                {
                    assertFalse(CalendarDates.isValidDate(s),
                            () -> "the guard rejected a value isValidDate accepts: " + s);
                }
            }
        }


        /**
         * The pair form, inverted by {@code Fix #250} into the positive control it used to forbid:
         * a valid/valid comparison moves away from the raw formula <b>exactly</b> when its raw
         * reading disagrees with its cores' reading — the 260-pair raw/core family — and nowhere
         * else. <i>(Before {@code Fix #250} this test asserted NO valid/valid comparison moved;
         * those 260 pairs moving is the fix working, so the assertion now pins the moved set's
         * boundary instead of its emptiness.)</i> Wherever raw and core readings agree, the shipped
         * verdict still equals the raw formula — nothing outside the family moved.
         */
        @Test
        void exactlyTheRawCoreFamilyMovedAmongValidValidPairs()
        {
            List<String> eligible = fastPathEligibleOperands();
            int movedPairs = 0;
            for (String a : eligible)
            {
                for (String b : eligible)
                {
                    if (!CalendarDates.isValidDate(a) || !CalendarDates.isValidDate(b))
                    {
                        continue;
                    }
                    if (!readableCore(a) || !readableCore(b))
                    {
                        continue;
                    }
                    boolean pairMoved = false;
                    for (Operator op : OPERATORS)
                    {
                        boolean raw = op.rawFastPathFormula(a, b);
                        boolean core = op.coreFastPathFormula(a, b);
                        assertEquals(core, op.fires(a, b),
                                () -> "a valid/valid readable pair must answer the CORE reading: "
                                        + a + " " + op.symbol() + " " + b);
                        if (raw != core)
                        {
                            pairMoved = true;
                        }
                        else
                        {
                            assertEquals(raw, op.fires(a, b),
                                    () -> "outside the raw/core family nothing may move: " + a + " "
                                            + op.symbol() + " " + b);
                        }
                    }
                    if (pairMoved)
                    {
                        movedPairs++;
                    }
                }
            }
            assertEquals(RAW_CORE_MOVED_PAIRS, movedPairs,
                    "the valid/valid moved set must be exactly the raw/core family");
        }
    }
}
