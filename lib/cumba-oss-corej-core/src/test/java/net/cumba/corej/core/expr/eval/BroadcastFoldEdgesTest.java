package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.BroadcastFold.Verdict;
import net.cumba.datatable.testkit.SyntheticDataTable;
import org.junit.jupiter.api.Test;

/**
 * Edge pins for {@link BroadcastFold}'s absent-key {@code is_unique_set} fold: it concludes only
 * when EVERY key member names an absent column — a present column, a literal, a {@code $}-list
 * naming a present column, or a {@code $}-scalar keeps the leaf to the row path ({@code UNKNOWN});
 * and a name led by a dot is no dotted reference.
 */
class BroadcastFoldEdgesTest
{

    /** AE with AETERM / AESEV present over two rows; AEXX and AEYY are absent. */
    private static EvaluationContext ctx()
    {
        return EvaluationContext.builder()
                .table(new SyntheticDataTable("AE", List.of("AETERM", "AESEV"), new String[]
                {
                        "x"
                }, 2)).variables(Map.of("$mixed", List.of("AEXX", "AETERM"), "$absent",
                        List.of("AEXX", "AEYY"), "$one", "AEXX"))
                .domainPrefix("AE").build();
    }


    private static Verdict fold(String expression)
    {
        return BroadcastFold.fold(CheckExpressionParser.parse(expression), ctx(), false);
    }


    /** Every key absent — directly or through a $-list — folds: two rows are not unique. */
    @Test
    void allAbsentKeysFold()
    {
        assertEquals(Verdict.FALSE, fold("is_unique_set([AEXX, AEYY])"));
        assertEquals(Verdict.FALSE, fold("is_unique_set([$absent])"));
    }


    /** A present column or a literal among the keys keeps the leaf to the row path. */
    @Test
    void aPresentOrLiteralKeyDoesNotFold()
    {
        assertEquals(Verdict.UNKNOWN, fold("is_unique_set([AEXX, AETERM])"));
        assertEquals(Verdict.UNKNOWN, fold("is_unique_set([AEXX, \"x\"])"));
    }


    /** A $-list naming a present column, or a $-scalar, keeps the leaf to the row path. */
    @Test
    void aMixedListOrScalarBindingDoesNotFold()
    {
        assertEquals(Verdict.UNKNOWN, fold("is_unique_set([$mixed])"));
        assertEquals(Verdict.UNKNOWN, fold("is_unique_set([$one])"));
    }


    /** A name led by a dot names no dataset: a row-level read, never a dotted reference. */
    @Test
    void leadingDotIsNoDottedReference()
    {
        assertEquals(BroadcastFold.BindColumnLevel.ROW,
                BroadcastFold.bindColumnLevel(".AETERM", ctx()));
        assertEquals(BroadcastFold.BindColumnLevel.ROW,
                BroadcastFold.bindColumnLevel(".AEXX", ctx()));
    }
}
