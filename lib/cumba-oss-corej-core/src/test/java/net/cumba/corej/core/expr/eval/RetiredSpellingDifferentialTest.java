package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-language-retirements} phase 1 — the replacement spelling of every retired name,
 * pinned to the answer the RETIRED spelling gave on the same planted rows (a present value, a
 * {@code ""} cell, a genuine missing, a numeric cell, an absent column, a missing / zero / negative
 * / non-integral {@code n}). The pins were recorded by this class's pre-removal form (commit
 * "Retired-spelling differential, run on the engine BEFORE the removal"), which evaluated both
 * spellings side by side and asserted them equal; the removal deleted the old spellings, so the old
 * answers live on here as the oracle. The documented differences — the hint names them instead of
 * claiming "same meaning" — are pinned on both sides as measured then.
 */
class RetiredSpellingDifferentialTest
{

    /** Text rows: present, present-other, blank, genuine missing, numeric-looking, mixed case. */
    private static final IDataTable TEXT = MockTable.of().name("AE")
            .col("X", "abc", "ABD", "", null, "12", "aBc").col("Y", "b", "z", "", "b", null, "B")
            .col("D", "2020-01-01", "2020-01", "", null, "2020-13-01", "2020-01-01T10")
            .colLong("N", 1L, 2L, null, 3L, 12L, 1L).colDouble("F", 1.0, 1.5, null, 2.0, 12.0, -3.0)
            .col("I", "1", "1.5", "", null, "a", "-2").colLong("L", 2L, 3L, null, 0L, -1L, 2L)
            .build();

    private static final EvaluationContext CTX = EvaluationContext.builder().table(TEXT).build();

    private static BitSet eval(String expression, EvaluationContext c)
    {
        return NativeExprEvaluator.evaluate(CheckExpressionParser.parse(expression), c);
    }


    private static void assertPinned(String[][] pins, EvaluationContext c)
    {
        for (String[] pin : pins)
        {
            assertEquals(pin[1], eval(pin[0], c).toString(), pin[0]);
        }
    }


    /** F7-F12, F20 (and F12's {@code invalid_date}, retired in phase 3). */
    @Test
    void negatedScalarTwinsAnswerAsNotPositive()
    {
        assertPinned(new String[][]
        {
                {
                        "not contains(X, \"b\")", "{1, 2, 3, 4, 5}"
                },
                {
                        "not contains(X, Y)", "{1, 3, 4}"
                },
                {
                        "not is_integer(X)", "{0, 1, 2, 3, 5}"
                },
                {
                        "not empty(X)", "{0, 1, 4, 5}"
                },
                {
                        "not var_exists(X)", "{}"
                },
                {
                        "not var_exists(\"X\")", "{}"
                },
                {
                        "not contains(Y, \"b\")", "{1, 2, 4, 5}"
                },
                {
                        "not contains(Y, Y)", "{4}"
                },
                {
                        "not is_integer(Y)", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not empty(Y)", "{0, 1, 3, 5}"
                },
                {
                        "not var_exists(Y)", "{}"
                },
                {
                        "not var_exists(\"Y\")", "{}"
                },
                {
                        "not contains(D, \"b\")", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not contains(D, Y)", "{0, 1, 3, 4, 5}"
                },
                {
                        "not is_integer(D)", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not empty(D)", "{0, 1, 4, 5}"
                },
                {
                        "not var_exists(D)", "{}"
                },
                {
                        "not var_exists(\"D\")", "{}"
                },
                {
                        "not contains(I, \"b\")", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not contains(I, Y)", "{0, 1, 3, 4, 5}"
                },
                {
                        "not is_integer(I)", "{1, 2, 3, 4}"
                },
                {
                        "not empty(I)", "{0, 1, 4, 5}"
                },
                {
                        "not var_exists(I)", "{}"
                },
                {
                        "not var_exists(\"I\")", "{}"
                },
                {
                        "not contains(N, \"b\")", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not contains(N, Y)", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not is_integer(N)", "{2}"
                },
                {
                        "not empty(N)", "{0, 1, 3, 4, 5}"
                },
                {
                        "not var_exists(N)", "{}"
                },
                {
                        "not var_exists(\"N\")", "{}"
                },
                {
                        "not contains(F, \"b\")", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not contains(F, Y)", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not is_integer(F)", "{1, 2}"
                },
                {
                        "not empty(F)", "{0, 1, 3, 4, 5}"
                },
                {
                        "not var_exists(F)", "{}"
                },
                {
                        "not var_exists(\"F\")", "{}"
                },
                {
                        "not contains(ZZ, \"b\")", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not contains(ZZ, Y)", "{0, 1, 3, 4, 5}"
                },
                {
                        "not is_integer(ZZ)", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not empty(ZZ)", "{}"
                },
                {
                        "not var_exists(ZZ)", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not var_exists(\"ZZ\")", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not is_complete_date_part(X)", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not is_valid_date(X)", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not is_complete_date_part(D)", "{1, 2, 3, 4}"
                },
                {
                        "not is_valid_date(D)", "{2, 3, 4}"
                },
                {
                        "not is_complete_date_part(ZZ)", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not is_valid_date(ZZ)", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not ds_exists(\"AE\")", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not ds_exists(\"DM\")", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not ds_exists(AE)", "{0, 1, 2, 3, 4, 5}"
                },
        }, CTX);
    }


    /** F10: over a list the negation moves outside the quantifier. */
    @Test
    void elementwiseIntegerOverAListIsNotAll()
    {
        IDataTable t = MockTable.of().name("AE").col("S", "1,2", "1,x", "", null).build();
        assertPinned(new String[][]
        {
                {
                        "not all(is_integer(split_by(S, \",\")))", "{1, 2, 3}"
                },
        }, EvaluationContext.builder().table(t).build());
    }


    /** F16-F19, F21. */
    @Test
    void spellingAliasesAnswerAsTheirPrimary()
    {
        assertPinned(new String[][]
        {
                {
                        "lower(X) == \"abc\"", "{0, 5}"
                },
                {
                        "upper(X) == \"ABC\"", "{0, 5}"
                },
                {
                        "len(X) == 3", "{0, 1, 5}"
                },
                {
                        "len(X, unit=\"bytes\") > 2", "{}"
                },
                {
                        "count(X) == 1", "{0, 1, 4, 5}"
                },
                {
                        "empty(lower(X))", "{2, 3}"
                },
                {
                        "lower(Y) == \"abc\"", "{}"
                },
                {
                        "upper(Y) == \"ABC\"", "{}"
                },
                {
                        "len(Y) == 3", "{}"
                },
                {
                        "len(Y, unit=\"bytes\") > 2", "{}"
                },
                {
                        "count(Y) == 1", "{0, 1, 3, 5}"
                },
                {
                        "empty(lower(Y))", "{2, 4}"
                },
                {
                        "lower(N) == \"abc\"", "{}"
                },
                {
                        "upper(N) == \"ABC\"", "{}"
                },
                {
                        "len(N) == 3", "{}"
                },
                {
                        "len(N, unit=\"bytes\") > 2", "{}"
                },
                {
                        "count(N) == 1", "{0, 1, 3, 4, 5}"
                },
                {
                        "empty(lower(N))", "{2}"
                },
                {
                        "lower(F) == \"abc\"", "{}"
                },
                {
                        "upper(F) == \"ABC\"", "{}"
                },
                {
                        "len(F) == 3", "{1}"
                },
                {
                        "len(F, unit=\"bytes\") > 2", "{}"
                },
                {
                        "count(F) == 1", "{0, 1, 3, 4, 5}"
                },
                {
                        "empty(lower(F))", "{2}"
                },
                {
                        "lower(ZZ) == \"abc\"", "{}"
                },
                {
                        "upper(ZZ) == \"ABC\"", "{}"
                },
                {
                        "len(ZZ) == 3", "{}"
                },
                {
                        "len(ZZ, unit=\"bytes\") > 2", "{}"
                },
                {
                        "count(ZZ) == 1", "{}"
                },
                {
                        "empty(lower(ZZ))", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "is_partial_date(D)", "{1, 5}"
                },
                {
                        "is_partial_date(X)", "{}"
                },
                {
                        "is_partial_date(ZZ)", "{}"
                },
        }, CTX);
    }


    /** F22-F24 on a character operand, and with {@code n} on any operand. */
    @Test
    void regexNearDuplicatesAnswerAsTheEqualsTildeFormOnACharacterOperand()
    {
        assertPinned(new String[][]
        {
                {
                        "X =~ /(?i)b/", "{0, 1, 5}"
                },
                {
                        "X =~ /(?i)^1/", "{4}"
                },
                {
                        "X =~ /^(?:a.*)$/", "{0, 5}"
                },
                {
                        "X =~ /^(?:a|1)$/", "{}"
                },
                {
                        "X =~ /^(?:.*c)$/", "{0, 5}"
                },
                {
                        "Y =~ /(?i)b/", "{0, 3, 5}"
                },
                {
                        "Y =~ /(?i)^1/", "{}"
                },
                {
                        "Y =~ /^(?:a.*)$/", "{}"
                },
                {
                        "Y =~ /^(?:a|1)$/", "{}"
                },
                {
                        "Y =~ /^(?:.*c)$/", "{}"
                },
                {
                        "I =~ /(?i)b/", "{}"
                },
                {
                        "I =~ /(?i)^1/", "{0, 1}"
                },
                {
                        "I =~ /^(?:a.*)$/", "{4}"
                },
                {
                        "I =~ /^(?:a|1)$/", "{0, 4}"
                },
                {
                        "I =~ /^(?:.*c)$/", "{}"
                },
                {
                        "D =~ /(?i)b/", "{}"
                },
                {
                        "D =~ /(?i)^1/", "{}"
                },
                {
                        "D =~ /^(?:a.*)$/", "{}"
                },
                {
                        "D =~ /^(?:a|1)$/", "{}"
                },
                {
                        "D =~ /^(?:.*c)$/", "{}"
                },
                {
                        "ZZ =~ /(?i)b/", "{}"
                },
                {
                        "ZZ =~ /(?i)^1/", "{}"
                },
                {
                        "ZZ =~ /^(?:a.*)$/", "{}"
                },
                {
                        "ZZ =~ /^(?:a|1)$/", "{}"
                },
                {
                        "ZZ =~ /^(?:.*c)$/", "{}"
                },
                {
                        "prefix(X, 2) =~ /^(?:ab)$/", "{0}"
                },
                {
                        "prefix(X, 1) =~ /^(?:1)$/", "{4}"
                },
                {
                        "suffix(X, 2) =~ /^(?:bc)$/", "{0}"
                },
                {
                        "prefix(X, L) =~ /^(?:ab)$/", "{0}"
                },
                {
                        "suffix(X, L) =~ /^(?:bd)$/", "{}"
                },
                {
                        "prefix(X, 1) =~ /^(?:a|b)$/", "{0, 5}"
                },
                {
                        "prefix(X, F) =~ /^(?:abc)$/", "{}"
                },
                {
                        "prefix(Y, 2) =~ /^(?:ab)$/", "{}"
                },
                {
                        "prefix(Y, 1) =~ /^(?:1)$/", "{}"
                },
                {
                        "suffix(Y, 2) =~ /^(?:bc)$/", "{}"
                },
                {
                        "prefix(Y, L) =~ /^(?:ab)$/", "{}"
                },
                {
                        "suffix(Y, L) =~ /^(?:bd)$/", "{}"
                },
                {
                        "prefix(Y, 1) =~ /^(?:a|b)$/", "{0, 3}"
                },
                {
                        "prefix(Y, F) =~ /^(?:abc)$/", "{}"
                },
                {
                        "prefix(N, 2) =~ /^(?:ab)$/", "{}"
                },
                {
                        "prefix(N, 1) =~ /^(?:1)$/", "{0, 4, 5}"
                },
                {
                        "suffix(N, 2) =~ /^(?:bc)$/", "{}"
                },
                {
                        "prefix(N, L) =~ /^(?:ab)$/", "{}"
                },
                {
                        "suffix(N, L) =~ /^(?:bd)$/", "{}"
                },
                {
                        "prefix(N, 1) =~ /^(?:a|b)$/", "{}"
                },
                {
                        "prefix(N, F) =~ /^(?:abc)$/", "{}"
                },
                {
                        "prefix(F, 2) =~ /^(?:ab)$/", "{}"
                },
                {
                        "prefix(F, 1) =~ /^(?:1)$/", "{0, 1, 4}"
                },
                {
                        "suffix(F, 2) =~ /^(?:bc)$/", "{}"
                },
                {
                        "prefix(F, L) =~ /^(?:ab)$/", "{}"
                },
                {
                        "suffix(F, L) =~ /^(?:bd)$/", "{}"
                },
                {
                        "prefix(F, 1) =~ /^(?:a|b)$/", "{}"
                },
                {
                        "prefix(F, F) =~ /^(?:abc)$/", "{}"
                },
                {
                        "prefix(I, 2) =~ /^(?:ab)$/", "{}"
                },
                {
                        "prefix(I, 1) =~ /^(?:1)$/", "{0, 1}"
                },
                {
                        "suffix(I, 2) =~ /^(?:bc)$/", "{}"
                },
                {
                        "prefix(I, L) =~ /^(?:ab)$/", "{}"
                },
                {
                        "suffix(I, L) =~ /^(?:bd)$/", "{}"
                },
                {
                        "prefix(I, 1) =~ /^(?:a|b)$/", "{4}"
                },
                {
                        "prefix(I, F) =~ /^(?:abc)$/", "{}"
                },
                {
                        "prefix(ZZ, 2) =~ /^(?:ab)$/", "{}"
                },
                {
                        "prefix(ZZ, 1) =~ /^(?:1)$/", "{}"
                },
                {
                        "suffix(ZZ, 2) =~ /^(?:bc)$/", "{}"
                },
                {
                        "prefix(ZZ, L) =~ /^(?:ab)$/", "{}"
                },
                {
                        "suffix(ZZ, L) =~ /^(?:bd)$/", "{}"
                },
                {
                        "prefix(ZZ, 1) =~ /^(?:a|b)$/", "{}"
                },
                {
                        "prefix(ZZ, F) =~ /^(?:abc)$/", "{}"
                },
        }, CTX);
    }


    /**
     * F22 / F23 / F24 (Q6): on a NUMERIC operand without {@code n} the retired functions read the
     * number's text ({@code imatches(N, /^1$/)}, {@code prefix_matches(N, /1/)} and
     * {@code suffix_matches(N, /1/)} all answered {@code {0, 5}}), while {@code =~} refuses a
     * numeric column — the one measured difference, which their hint names.
     */
    @Test
    void theEqualsTildeFormRefusesANumericOperand()
    {
        for (String replacement : List.of("N =~ /(?i)^1$/", "N =~ /^(?:1)$/"))
        {
            RuntimeException refused = assertThrows(RuntimeException.class,
                    () -> eval(replacement, CTX));
            assertTrue(String.valueOf(refused.getMessage())
                    .contains("regex match expects a character"), refused.getMessage());
        }
    }


    /** F1-F6 (F6: the Q3 differential), P1-P3. */
    @Test
    void groupTwinsAnswerAsNotPositive()
    {
        IDataTable t = MockTable.of().name("AE").col("A", "x", "x", "y", "", null, "z")
                .col("B", "1", "2", "3", "4", "4", null).col("C", "p", "p", "q", "", null, "q")
                .build();
        EvaluationContext c = EvaluationContext.builder().table(t)
                .variables(Map.of("$src", List.of("INTMODEL", "INTTYPE"), "$required",
                        List.of("INTMODEL", "INTTYPE", "PCLASS"), "$disjoint", List.of("XX"),
                        "$outOfOrder", List.of("C", "A"), "$library", List.of("A", "B", "C")))
                .build();
        assertPinned(new String[][]
        {
                {
                        "not is_unique_relationship(A, keys=[B])", "{0, 1}"
                },
                {
                        "not is_unique_relationship(A, keys=[B])", "{0, 1}"
                },
                {
                        "is_unique_relationship(A, keys=[B])", "{2, 3, 4, 5}"
                },
                {
                        "not is_unique_relationship(C, keys=[A])", "{2, 5}"
                },
                {
                        "not is_unique_set([A, C])", "{0, 1}"
                },
                {
                        "not is_unique_set([A])", "{0, 1}"
                },
                {
                        "not is_unique_set([A, C], keep_missings=true)", "{0, 1}"
                },
                {
                        "is_unique_set([A])", "{2, 3, 4, 5}"
                },
                {
                        "not is_unique_set([B])", "{3, 4}"
                },
                {
                        "is_unique_set([B])", "{0, 1, 2, 5}"
                },
                {
                        "not is_unique_set([C])", "{0, 1, 2, 5}"
                },
                {
                        "is_unique_set([C])", "{3, 4}"
                },
                {
                        "not contains_all($src, $required)", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not contains_all(A, [\"x\", \"y\"])", "{}"
                },
                {
                        "not contains_all(A, [\"x\", \"w\"])", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not shares_elements_with($src, $disjoint)", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not shares_elements_with(A, [\"x\"])", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not shares_elements_with(A, [\"w\"])", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not is_ordered_subset_of($outOfOrder, $library)", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "not is_ordered_subset_of($library, $library)", "{}"
                },
                {
                        "contains_all(A, [\"x\", \"y\"])", "{0, 1, 2, 3, 4, 5}"
                },
                {
                        "contains_all(A, [\"x\", \"w\"])", "{}"
                },
                {
                        "shares_elements_with(A, [\"x\"])", "{}"
                },
                {
                        "shares_elements_with(A, [\"w\"])", "{}"
                },
                {
                        "is_inconsistent_across_dataset(A, keys=[B])", "{}"
                },
                {
                        "is_inconsistent_across_dataset(C, keys=[A])", "{}"
                },
        }, c);
    }


    /** P5: the keyword sort key answers as the retired positional one. */
    @Test
    void isLastInGroupKeywordSortKey()
    {
        IDataTable t = MockTable.of().name("AE").col("USUBJID", "S1", "S1", "S2", "S2", null)
                .colLong("AESEQ", 2L, 1L, 1L, null, 3L).build();
        assertPinned(new String[][]
        {
                {
                        "is_last_in_group(by=AESEQ, group=[USUBJID])", "{0, 2}"
                },
                {
                        "is_last_in_group(by=[asc(AESEQ)], group=[USUBJID])", "{0, 2}"
                },
        }, EvaluationContext.builder().table(t).build());
    }


    /**
     * F14 / F15 (Q2): the two "false negations", measured before the removal.
     * {@code is_not_prefix_of(split_by(S, ","), ["a", "b"])} answered {@code {3, 4}} — false on the
     * missing list (row 1) — where {@code not is_prefix_of} fires there. The
     * {@code has_(not_)equal_length} pair answered as {@code len(x) == n} / {@code len(x) != n}
     * except that it read a missing value, and a missing or non-integral length, as 0:
     * {@code has_equal_length(E, LD)} answered {@code {0, 1, 2, 4}} and
     * {@code has_equal_length(ZZ, L)} {@code {3}}; {@code has_equal_length(X, 0)} fired on a
     * missing {@code X}.
     */
    @Test
    void theFalseNegationsDifferWhereTheirHintSays()
    {
        IDataTable t = MockTable.of().name("AE").col("S", "a,b", null, "a", "", "b,a")
                .col("X", "abc", null, "", "ab", "abcd").col("E", "", "", "abc", "ab", "")
                .colLong("L", 3L, 3L, 3L, null, 2L).colDouble("LD", 0.0, 2.5, 3.0, null, 0.5)
                .build();
        EvaluationContext c = EvaluationContext.builder().table(t).build();
        assertPinned(new String[][]
        {
                {
                        "len(X) == 3", "{0}"
                },
                {
                        "len(X) != 3", "{1, 2, 3, 4}"
                },
                {
                        "len(E) == 3", "{2}"
                },
                {
                        "len(E) != 3", "{0, 1, 3, 4}"
                },
                {
                        "len(ZZ) == 3", "{}"
                },
                {
                        "len(ZZ) != 3", "{0, 1, 2, 3, 4}"
                },
                {
                        "len(X) == L", "{0}"
                },
                {
                        "len(X) != L", "{1, 2, 3, 4}"
                },
                {
                        "not is_prefix_of(split_by(S, \",\"), [\"a\", \"b\"])", "{1, 3, 4}"
                },
                {
                        "len(E) == LD", "{0, 2}"
                },
                {
                        "len(ZZ) == L", "{}"
                },
                {
                        "len(X) == 0", "{2}"
                },
        }, c);
    }


    /**
     * F8: over a computed or {@code ${…}} name, {@code var_not_exists} left a row whose name is
     * missing unset ({@code var_not_exists(concat("AE", X))} and {@code var_not_exists("AE${X}")}
     * answered {@code {2, 3}}), while {@code not var_exists} fires on it — measured before the
     * removal; the hint names it.
     */
    @Test
    void notVarExistsOverAComputedNameFiresOnAMissingName()
    {
        IDataTable t = MockTable.of().name("AE").col("X", "TERM", null, "", "ZZZ")
                .col("AETERM", "a", "b", "c", "d").build();
        assertPinned(new String[][]
        {
                {
                        "not var_exists(concat(\"AE\", X))", "{1, 2, 3}"
                },
                {
                        "not var_exists(\"AE${X}\")", "{1, 2, 3}"
                },
                {
                        "not empty(X) and not var_exists(concat(\"AE\", X))", "{3}"
                },
        }, EvaluationContext.builder().table(t).build());
    }
}
