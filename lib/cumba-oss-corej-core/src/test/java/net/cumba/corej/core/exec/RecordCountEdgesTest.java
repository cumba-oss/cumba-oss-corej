package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * {@code record_count(domain=…, group=[…], regex=…)} on the EVALUATED dataset's side (the record
 * side's normalised key, W5/W6 L1): under the default policy a blank key component of the record is
 * a real component and reads the blank bucket's count; under {@code keep_missings=false} it finds
 * no group (0), while a valued record still reads its normalised group's count.
 */
class RecordCountEdgesTest
{

    private static final String DATE = "regex=\"^\\\\d{4}-\\\\d{2}-\\\\d{2}\"";

    /** S1: three records of 2014-01-01 (two timed), one of 01-02; S2: UNK and a blank. */
    private static IDataTable vs()
    {
        return RealTableFixture.of("VS").str("DOMAIN", "VS", "VS", "VS", "VS", "VS", "VS")
                .str("USUBJID", "S1", "S1", "S1", "S1", "S2", "S2").str("VSDTC", "2014-01-01T08:00",
                        "2014-01-01T09:00", "2014-01-01", "2014-01-02", "UNK", "")
                .build();
    }


    /** The evaluated dataset: S1 timed on 2014-01-01, S2 blank. */
    private static IDataTable pr()
    {
        return RealTableFixture.of("PR").str("DOMAIN", "PR", "PR").str("USUBJID", "S1", "S2")
                .str("VSDTC", "2014-01-01T23:59", "").build();
    }


    private static List<Object> values(String call)
    {
        IDataTable pr = pr();
        IDataTable vs = vs();
        EvaluationContext ctx = EvaluationContext.builder().table(pr).datasetResolver(
                name -> "VS".equalsIgnoreCase(name) ? vs : "PR".equalsIgnoreCase(name) ? pr : null)
                .build();
        Vector v = ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse(call), ctx);
        assertNotNull(v);
        List<Object> out = new ArrayList<>();
        for (int row = 0; row < ctx.rowCount(); row++)
        {
            out.add(v.value(row).cell().getValue());
        }
        return out;
    }


    /**
     * The default: S1's timed record reads its date group (3); S2's blank reads the bucket UNK and
     * the blank fold into (2).
     */
    @Test
    void aBlankRecordComponentReadsTheBlankBucketByDefault()
    {
        assertEquals(List.of(3L, 2L),
                values("record_count(domain=VS, group=[USUBJID, VSDTC], " + DATE + ")"));
    }


    /**
     * {@code keep_missings=false}: S2's blank record finds no group (0); S1's valued record still
     * reads its date group (3).
     */
    @Test
    void aBlankRecordComponentFindsNoGroupUnderTheDroppingPolicy()
    {
        assertEquals(List.of(3L, 0L),
                values("record_count(domain=VS, group=[USUBJID, VSDTC], keep_missings=false, "
                        + DATE + ")"));
    }
}
