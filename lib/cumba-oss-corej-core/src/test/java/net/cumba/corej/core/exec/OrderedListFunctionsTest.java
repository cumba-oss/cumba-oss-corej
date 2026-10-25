package net.cumba.corej.core.exec;

import static net.cumba.corej.core.exec.SequenceFunctionTest.fired;
import static net.cumba.corej.core.exec.SequenceFunctionTest.rows;
import static net.cumba.corej.core.exec.SequenceFunctionTest.se;
import static net.cumba.corej.core.exec.SequenceFunctionTest.ta;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.corej.core.expr.eval.spi.CompilerDispatchedCalls;
import org.junit.jupiter.api.Test;

/**
 * Runbook W1b RO ({@code PLAN-engine-gap-row-ordinal} §5 R2 / R4, §6.2 R6; coordinator D11): the
 * list predicates {@code is_prefix_of(a, b)} (its false negation {@code is_not_prefix_of} is
 * retired, {@code PLAN-language-retirements} F14), {@code is_increasing(list)} (strict) and the
 * list transform {@code collapse_runs(list)} — ordinary registry functions over vectors, so they
 * read per-row lists ({@code sequence}'s output) and dataset-level lists alike. Element identity is
 * the set-operation element's (text exact, a missing by identity). {@code is_increasing} compares
 * numerically iff every element is numeric, else as text; an empty or one-element list is
 * increasing; a list holding a missing element answers true (D22, runbook W1b P5a: the ruled
 * "missing, so no finding" of a two-valued predicate).
 */
class OrderedListFunctionsTest
{

    private static final String AB = "minus([\"A\", \"B\", \"X\"], subtract=[\"X\"])";

    private static final String ABC = "minus([\"A\", \"B\", \"C\", \"X\"], subtract=[\"X\"])";

    private static final String EMPTY = "minus([\"X\"], subtract=[\"X\"])";

    /** The rows a dataset-level verdict fires on, row-guarded so every row is judged. */
    private static int all(String check, String... bindings)
    {
        return fired(se(), "not empty(USUBJID) and (" + check + ")", bindings).size();
    }


    @Test
    void isPrefixOfOverDatasetLevelLists()
    {
        assertEquals(7, all("is_prefix_of($a, $b)", "$a", AB, "$b", ABC));
        assertEquals(0, all("is_prefix_of($b, $a)", "$a", AB, "$b", ABC));
        assertEquals(7, all("is_prefix_of($a, $a)", "$a", AB), "a list is its own prefix");
        assertEquals(7, all("is_prefix_of($e, $a)", "$a", AB, "$e", EMPTY),
                "the empty list is a prefix of every list");
        assertEquals(0, all("is_prefix_of($a, $e)", "$a", AB, "$e", EMPTY));
        assertEquals(7, all("not is_prefix_of($b, $a)", "$a", AB, "$b", ABC));
        assertEquals(0, all("is_prefix_of($a, $n)", "$a", AB, "$n", "[\"a\", \"b\"]"),
                "text exact: no case folding");
    }


    @Test
    void isPrefixOfOverPerRowLists()
    {
        // each row's own-group sequence against the dataset-level TA order of arm A1
        String seq = "sequence(ETCD, group=[USUBJID], by=[asc(SESTDTC)])";
        String a1 = "sequence(ETCD, domain=\"TA\", by=[asc(TAETORD)], filter=(ARMCD == \"A1\"))";
        assertEquals(List.of(), fired(se(), "not is_prefix_of($s, $t)", "$s", seq, "$t", a1),
                "S1 and S2 walked SCRN, TRT, FU; S3 SCRN — all prefixes of A1's plan");
        String a2 = "sequence(ETCD, domain=\"TA\", by=[asc(TAETORD)], filter=(ARMCD == \"A2\"))";
        assertEquals(List.of(1L, 2L, 3L, 4L, 5L, 6L),
                fired(se(), "not is_prefix_of($s, $t)", "$s", seq, "$t", a2));
    }


    @Test
    void isIncreasingIsStrictNumericIffAllNumericElseText()
    {
        assertEquals(7, all("is_increasing($l)", "$l", "[1, 2, 3]"));
        assertEquals(0, all("is_increasing($l)", "$l", "[1, 2, 2]"), "strict");
        assertEquals(0, all("is_increasing($l)", "$l", "[3, 2]"));
        assertEquals(7, all("is_increasing($l)", "$l", "[3]"), "one element");
        assertEquals(7, all("is_increasing($e)", "$e", EMPTY), "empty");
        assertEquals(7, all("is_increasing($l)", "$l", "[\"9\", \"10\"]"),
                "every element numeric: numeric order (text would say 9 > 10)");
        assertEquals(0, all("is_increasing($l)", "$l", "[\"10\", \"9\"]"));
        assertEquals(7, all("is_increasing($l)", "$l", "[\"9\", \"x\"]"),
                "one non-numeric element: text order");
        assertEquals(0, all("is_increasing($l)", "$l", "[\"b\", \"a\"]"));
    }


    @Test
    void isIncreasingOverPerRowListsAndAMissingElement()
    {
        // S2's SESEQ in date order is 1, 3, 2 — not increasing; S1's 1, 2, 3 is; S3's one is
        assertEquals(List.of(4L, 5L, 6L), fired(se(), "not is_increasing($s)", "$s",
                "sequence(SESEQ, group=[USUBJID], by=[asc(SESTDTC)])"));
        assertEquals(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L), fired(se(), "is_increasing($d)", "$d",
                "sequence(SEDY, group=[USUBJID], by=[asc(SESEQ)], filter=(not empty(SEDY)) )"),
                "filtered: S2 reads 1, 2 and S3 the empty list — increasing");
    }


    @Test
    void aMissingElementAnswersTrueSoTheNegatedFormGivesNoFinding()
    {
        // D22 (runbook W1b P5a; owner ruling, PLAN-engine-gap-row-ordinal §6.2: "a missing element
        // => the predicate answers missing, so no finding"): the two-valued BOOLEAN kind has no
        // missing, so a list holding a missing element answers TRUE — vacuously, as [] and a
        // one-element list do — and the authored `not is_increasing(...)` gives no finding. S2's
        // SEDY by SESEQ is 1, missing, 2; S3's is the one missing cell.
        assertEquals(List.of(), fired(se(), "not is_increasing($d)", "$d",
                "sequence(SEDY, group=[USUBJID], by=[asc(SESEQ)])"));
        assertEquals(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L), fired(se(), "is_increasing($d)", "$d",
                "sequence(SEDY, group=[USUBJID], by=[asc(SESEQ)])"));
        assertTrue(OrderedLists.isIncreasing(java.util.Arrays.asList(3L, null, 1L)),
                "a missing element: no finding, whatever its neighbours");
        assertTrue(OrderedLists.isIncreasing(java.util.Collections.singletonList(null)));
        assertEquals(false, OrderedLists.isIncreasing(List.of(3L, 1L)), "still strict");
    }


    @Test
    void aMissingListAnswersTrueSoTheNegatedFormGivesNoFinding()
    {
        // R5 A-L2, owner O22 (2026-10-08: "is_increasing when the whole list is missing: agree to
        // true"): a missing LIST is D22's missing element writ large — no finding. S3's SESTDTC
        // is blank, so its split is the missing list
        assertEquals(List.of(), fired(se(), "not is_increasing(split_by(SESTDTC, \";\"))"));
        assertEquals(List.of(),
                fired(se(), "not is_increasing($l)", "$l", "split_by(SESTDTC, \";\")"));
        assertEquals(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L),
                fired(se(), "is_increasing(split_by(SESTDTC, \";\"))"));
    }


    /**
     * CJ-2 W6 (NC-BRANCH, {@code listAt}): a missing LIST (the split of a missing cell) makes
     * {@code is_prefix_of} false, as {@code contains_any} answers — never the empty list, which is
     * a prefix of every list — so {@code not is_prefix_of} fires there (the retired
     * {@code is_not_prefix_of} answered false on it too: no same-meaning replacement, F14). The
     * present row's one date is no prefix of [].
     */
    @Test
    void aMissingListIsNoPrefixNotTheEmptyList()
    {
        net.cumba.datatable.IDataTable dates = RealTableFixture.of("SE").str("DOMAIN", "SE", "SE")
                .str("USUBJID", "S1", "S2").str("SESTDTC", "2020-01-01", null).build();
        assertEquals(List.of(),
                fired(dates, "is_prefix_of(split_by(SESTDTC, \";\"), $e)", "$e", EMPTY));
        assertEquals(List.of(1L, 2L),
                fired(dates, "not is_prefix_of(split_by(SESTDTC, \";\"), $e)", "$e", EMPTY));
    }


    @Test
    void collapseRunsCollapsesAdjacentDuplicatesOnly()
    {
        assertEquals(7,
                all("count(collapse_runs($l)) == 4", "$l", "[\"S\", \"T\", \"T\", \"F\", \"T\"]"));
        assertEquals(7, all("count(collapse_runs($e)) == 0", "$e", EMPTY));
        // row B: an EPOCH that is not one contiguous block in the arm's TAETORD order
        List<List<?>> runs = rows(
                "collapse_runs(sequence(EPOCH, group=[ARMCD], by=[asc(TAETORD)]))", ta());
        assertEquals(List.of("SCREENING", "TREATMENT", "FOLLOW-UP"), runs.get(0));
        assertEquals(List.of("SCREENING", "FOLLOW-UP"), runs.get(3));
        assertEquals(List.of(),
                fired(ta(),
                        "count(collapse_runs(sequence(EPOCH, group=[ARMCD], by=[asc(TAETORD)])))"
                                + " != count(distinct(EPOCH, group=[ARMCD]))"));
    }


    @Test
    void theRegistryFunctionsAreNotCompilerDispatched()
    {
        // D11: ordinary registry functions over vectors, not the $-names-only dispatch of
        // is_ordered_subset_of — the dispatch roster keeps its 23 names (34 with W1b SS1's
        // is_not_unique_member_set, -11 with PLAN-language-retirements)
        assertEquals(23, CompilerDispatchedCalls.booleanCallNames().size());
        for (String name : List.of("is_prefix_of", "is_increasing"))
        {
            assertTrue(!CompilerDispatchedCalls.booleanCallNames().contains(name), name);
        }
        // a scalar where a list is read is a rule-definition error, never a silent singleton
        net.cumba.corej.core.expr.RuleDefinitionException scalar = org.junit.jupiter.api.Assertions
                .assertThrows(net.cumba.corej.core.expr.RuleDefinitionException.class,
                        () -> SequenceFunctionTest.run(se(), "is_increasing(SESEQ)"));
        assertTrue(String.valueOf(scalar.getMessage()).contains("takes a list"),
                scalar.getMessage());
    }


    /**
     * CJ-2 W7 (MATH, the {@code &=} fold): ONE non-numeric element makes the whole list text, also
     * when the numeric reading would answer the other way — {@code ["9", "10x"]} is not increasing
     * as text ({@code "9" > "10x"}), where a numeric reading would rank the unparsable 10x last.
     */
    @Test
    void oneNonNumericElementMakesTheOrderTextual()
    {
        assertFalse(OrderedLists.isIncreasing(List.of("9", "10x")));
        assertTrue(OrderedLists.isIncreasing(List.of("10x", "9")), "text: 1 < 9");
        assertTrue(OrderedLists.isIncreasing(List.of("9", "10")), "control: numeric");
    }
}
