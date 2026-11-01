package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.datatable.testkit.SyntheticDataTable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-feature-engine-language} EL2-pre (EL2-P0): the fold's level walk declines
 * ({@code ROW}) EVERY call that reads another table — the one predicate
 * {@code EmptyColumnCollapse.readsAnotherTable} ({@code read_value}, {@code record_count},
 * {@code distinct}, {@code sequence}, {@code max} / {@code max_date} / {@code min_date},
 * {@code referenced_record_count}, any {@code domain=} call) — where
 * {@code BroadcastFold.callLevel} used to decline only {@code record_count} / {@code distinct} /
 * {@code sequence} / {@code referenced_record_count} and so let
 * {@code read_value(…, domain="TS", group=[ABSENT])} join its arguments' levels and read
 * {@code DATASET_WITH_ABSENT}. ⚠ The named behaviour change: a same-table grouped aggregate
 * ({@code max(X, group=[G])}) is {@code ROW} too, so it no longer absent-folds when {@code X} or
 * {@code G} is an absent primary column.
 */
class BroadcastFoldForeignReadLevelTest
{

    /** AE: USUBJID and AESEQ present; ABSENT and NOSUCH are no columns. */
    private static EvaluationContext ctx()
    {
        SyntheticDataTable ae = new SyntheticDataTable("AE", List.of("USUBJID", "AESEQ"),
                new String[]
                {
                        "S1"
                }, 1);
        return EvaluationContext.builder().table(ae).build();
    }


    private static BroadcastFold.AbsentLeafLevel level(String source)
    {
        return BroadcastFold.absentColumnLeafLevel(CheckExpressionParser.parse(source), ctx());
    }


    @Test
    void everyCallThatReadsAnotherTableIsRowLevel()
    {
        for (String leaf : List.of(
                "read_value(TSVAL, domain=\"TS\", mode=\"FIRST\", group=[ABSENT]) == \"x\"",
                "max(EXDOSE, domain=\"EX\", group=[ABSENT]) == 5",
                "max(NOSUCH, group=[USUBJID]) == 5", "max(AESEQ, group=[ABSENT]) == 5",
                "max_date(NOSUCH, group=[USUBJID]) == \"2020-01-01\""))
        {
            assertEquals(BroadcastFold.AbsentLeafLevel.ROW, level(leaf), leaf);
        }
    }


    /**
     * The controls: an absent primary column outside such a call still folds; the existing declines
     * stand.
     */
    @Test
    void theOtherArmsAreUnchanged()
    {
        assertEquals(BroadcastFold.AbsentLeafLevel.DATASET_WITH_ABSENT, level("NOSUCH == \"x\""));
        assertEquals(BroadcastFold.AbsentLeafLevel.ROW,
                level("record_count(domain=\"EX\", filter=(empty(NOSUCH))) == 0"));
        assertEquals(BroadcastFold.AbsentLeafLevel.ROW, level("AESEQ == 1"));
    }
}
