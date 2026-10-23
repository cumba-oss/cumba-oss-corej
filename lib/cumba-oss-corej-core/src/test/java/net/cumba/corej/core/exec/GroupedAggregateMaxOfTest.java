package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.BitSet;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 W6 (NULL / LOGIC / NC-BRANCH): {@link GroupedAggregate#maxOf}'s ranking answered cell by
 * cell — a numeric tie keeps the first cell, two longs past 2^53 rank exactly, a block turning
 * textual re-ranks its earlier (kept) numbers as text, and an all-missing block answers its first
 * KEPT missing — plus the grouped readers' {@code domain=}-only refusals and a filter reading two
 * bindings.
 */
class GroupedAggregateMaxOfTest
{

    private static IDataValue[] cells(IDataTable t, int column)
    {
        IDataValue[] out = new IDataValue[(int) t.getRowCount()];
        for (int r = 0; r < out.length; r++)
        {
            out[r] = t.getDataValue(r, column);
        }
        return out;
    }


    private static int[] rows(int n)
    {
        int[] out = new int[n];
        for (int i = 0; i < n; i++)
        {
            out[i] = i;
        }
        return out;
    }


    private static BitSet keep(int n, int... dropped)
    {
        BitSet keep = new BitSet();
        keep.set(0, n);
        for (int d : dropped)
        {
            keep.clear(d);
        }
        return keep;
    }


    @Test
    void aNumericTieKeepsTheFirstCell()
    {
        IDataValue five = RealTables.of("N").lng("N", 5L).build().getDataValue(0, 0);
        IDataValue fiveDouble = RealTables.of("D").dbl("D", 5.0).build().getDataValue(0, 0);
        IDataValue[] tied =
        {
                five, fiveDouble
        };
        assertSame(five, GroupedAggregate.maxOf(r -> tied[r], rows(2), null));
    }


    @Test
    void twoLongsPastTheDoublePrecisionRankExactly()
    {
        IDataValue[] big = cells(
                RealTables.of("T").lng("N", 9007199254740992L, 9007199254740993L).build(), 0);
        assertSame(big[1], GroupedAggregate.maxOf(r -> big[r], rows(2), null));
    }


    /**
     * A number seen before the block's first text joins the text ranking by its own text: max of
     * {@code 9} then {@code "1"} is the {@code 9} cell ({@code "9" > "1"}); a number the filter
     * dropped does not join it.
     */
    @Test
    void anEarlierKeptNumberJoinsTheTextRanking()
    {
        IDataValue n95 = RealTables.of("N").lng("N", 95L).build().getDataValue(0, 0);
        IDataValue n9 = RealTables.of("N").lng("N", 9L).build().getDataValue(0, 0);
        IDataValue text1 = RealTables.of("S").str("S", "1").build().getDataValue(0, 0);
        IDataValue[] mixed =
        {
                n9, text1
        };
        assertSame(n9, GroupedAggregate.maxOf(r -> mixed[r], rows(2), null));
        IDataValue[] filtered =
        {
                n95, n9, text1
        };
        assertSame(n9, GroupedAggregate.maxOf(r -> filtered[r], rows(3), keep(3, 0)),
                "the dropped 95 is no candidate");
    }


    @Test
    void anAllMissingBlockAnswersItsFirstKeptMissing()
    {
        IDataValue[] missing =
        {
                new net.cumba.datatable.values.DataValueMissing(MissingValue.MIS_A),
                new net.cumba.datatable.values.DataValueMissing(MissingValue.MIS_A)
        };
        IDataValue answer = GroupedAggregate.maxOf(r -> missing[r], rows(2), keep(2, 0));
        assertSame(missing[1], answer);
        assertEquals(MissingValue.MIS_A,
                net.cumba.corej.core.expr.eval.TypedValue.missingIdentityOf(answer));
    }


    private static EvaluationContext ae(Map<String, Object> variables)
    {
        IDataTable t = RealTables.of("AE").str("USUBJID", "S1", "S1", "S2")
                .str("AETERM", "a", "b", "a").lng("AESEQ", 1L, 2L, 3L).build();
        return EvaluationContext.builder().table(t).variables(variables).build();
    }


    /**
     * The {@code --} refusal of a spliced group member is a {@code domain=} refusal: without
     * {@code domain=} a {@code $}-spliced {@code --TERM} groups the evaluated dataset by its own
     * {@code AETERM}.
     */
    @Test
    void aSplicedDashDashGroupMemberGroupsTheEvaluatedDataset()
    {
        EvaluationContext ctx = ae(Map.of("$k", List.of("--TERM")));
        ctx = ctx.toBuilder().domainPrefix("AE").build();
        Vector max = ExprCompiler
                .evaluateValueExpression(CheckExpressionParser.parse("max(AESEQ, group=$k)"), ctx);
        assertEquals(List.of("3", "2", "3"), List.of(max.value(0).cell().getValueAsString(),
                max.value(1).cell().getValueAsString(), max.value(2).cell().getValueAsString()));
    }


    /** A filter reading two different dataset-level bindings sees both. */
    @Test
    void aFilterReadsEveryBindingItNames()
    {
        EvaluationContext ctx = ae(Map.of("$a", "a", "$b", "b"));
        Vector max = ExprCompiler.evaluateValueExpression(CheckExpressionParser
                .parse("max(AESEQ, group=[USUBJID], filter=(AETERM == $a or AETERM == $b))"), ctx);
        assertEquals("2", max.value(0).cell().getValueAsString());
        assertEquals("3", max.value(2).cell().getValueAsString());
    }
}
