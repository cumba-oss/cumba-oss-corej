package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.BroadcastFold.AbsentLeafLevel;
import net.cumba.corej.core.expr.eval.BroadcastFold.Verdict;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.SyntheticDataTable;
import org.junit.jupiter.api.Test;

/**
 * {@link BroadcastFold}'s level edges: an absent-key {@code is_unique_set} member that is neither a
 * column nor a {@code $} name list keeps the leaf on the row path; a call that reads the row beyond
 * its operands is ROW under the absent arm, alone and beside an absent column; and the single-value
 * arm never decides a leaf on a 0-row table (C5).
 */
class BroadcastFoldLevelEdgesTest
{

    /** AE with AETERM / AESEV present over two rows; AEXX and AEYY are absent. */
    private static EvaluationContext ctx()
    {
        return EvaluationContext.builder()
                .table(new SyntheticDataTable("AE", List.of("AETERM", "AESEV"), new String[]
                {
                        "x"
                }, 2)).variables(Map.of("$absent", List.of("AEXX", "AEYY"))).domainPrefix("AE")
                .build();
    }


    private static Verdict fold(String expression)
    {
        return BroadcastFold.fold(CheckExpressionParser.parse(expression), ctx(), false);
    }


    /**
     * A key member that is a join-match flag or a wildcard capture names no absent column: the leaf
     * stays on the row path, though every other member is absent.
     */
    @Test
    void aMatchFlagOrWildcardKeyMemberDoesNotFold()
    {
        assertEquals(Verdict.FALSE, fold("is_unique_set([AEXX, AEYY])"), "the control");
        assertEquals(Verdict.UNKNOWN, fold("is_unique_set([AEXX, DM._matched_])"));
        assertEquals(Verdict.UNKNOWN, fold("is_unique_set([AEXX, $absent, DM._matched_])"));
    }


    /**
     * A call that reads the row beyond its operands ({@code inconsistent_enumerated_columns}) is
     * ROW, alone and joined with an absent column, so the absent arm never evaluates it once.
     */
    @Test
    void aRowReadingCallIsRowEvenBesideAnAbsentColumn()
    {
        assertEquals(AbsentLeafLevel.DATASET_WITH_ABSENT, BroadcastFold.absentColumnLeafLevel(
                CheckExpressionParser.parse("AEXX == \"x\""), ctx()), "the control");
        assertEquals(AbsentLeafLevel.ROW, BroadcastFold.absentColumnLeafLevel(
                CheckExpressionParser.parse("inconsistent_enumerated_columns(AEXX)"), ctx()));
        assertEquals(AbsentLeafLevel.ROW, BroadcastFold.absentColumnLeafLevel(
                CheckExpressionParser.parse("inconsistent_enumerated_columns(AETERM) == AEXX"),
                ctx()));
    }


    /**
     * C5: on a 0-row table the single-value arm decides nothing — a present column is ROW there, as
     * on a table whose column varies; with one row the same column is single-valued.
     */
    @Test
    void theSingleValueArmNeverDecidesOnAZeroRowTable()
    {
        IDataTable none = MockTable.of().name("AE").col("AETERM").build();
        IDataTable one = MockTable.of().name("AE").col("AETERM", "x").build();
        EvaluationContext empty = EvaluationContext.builder().table(none).build();
        EvaluationContext single = EvaluationContext.builder().table(one).build();
        assertEquals(AbsentLeafLevel.DATASET_WITH_SINGLE_VALUE, BroadcastFold.absentColumnLeafLevel(
                CheckExpressionParser.parse("AETERM == \"x\""), single, Set.of()), "the control");
        assertEquals(AbsentLeafLevel.ROW, BroadcastFold.absentColumnLeafLevel(
                CheckExpressionParser.parse("AETERM == \"x\""), empty, Set.of()));
    }
}
