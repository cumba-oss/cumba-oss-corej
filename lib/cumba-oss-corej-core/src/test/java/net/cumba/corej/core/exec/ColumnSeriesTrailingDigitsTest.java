package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code column_series_metadata} reads a member's suffix as its whole trailing run of the digits
 * {@code 0}–{@code 9} — the boundary digits included: {@code COVAL8 … COVAL11} is one contiguous
 * series (8, 9, 10, 11), so it is not incomplete.
 */
class ColumnSeriesTrailingDigitsTest
{

    private static @Nullable Object columnSeries(IDataTable co)
    {
        return ScalarMetadataFunctions.columnSeriesMetadata(
                EvalRun.fullRange(EvaluationContext.builder().table(co).build()),
                Arrays.asList(ConstVector.of("COVAL"), ConstVector.of("^COVAL[0-9]+$"), null))
                .value(0).present();
    }


    @Test
    void theBoundaryDigitsAreTrailingDigits()
    {
        IDataTable co = MockTable.of().name("CO").col("COVAL8", "a").col("COVAL9", "b")
                .col("COVAL10", "c").col("COVAL11", "d").build();
        assertEquals(false, columnSeries(co), "8, 9, 10, 11: contiguous");
        IDataTable gap = MockTable.of().name("CO").col("COVAL8", "a").col("COVAL10", "c").build();
        assertEquals(true, columnSeries(gap), "control: 8, 10 is a gap");
    }
}
