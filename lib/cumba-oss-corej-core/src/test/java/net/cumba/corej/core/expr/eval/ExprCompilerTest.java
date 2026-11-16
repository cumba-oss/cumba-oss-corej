package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.BitSet;
import java.util.concurrent.TimeUnit;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * {@link ExprCompiler}'s compiled arms whose scan loops are hand-written, every test bounded:
 * Pitest runs a mutant's covering tests with this class ({@code <MutatedClass>Test}) first, so an
 * endless-loop mutant of a covered loop fails here (KILLED) before an unbounded test elsewhere can
 * hang on it (TIMED_OUT).
 */
@Timeout(value = 3, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ExprCompilerTest
{

    /**
     * Within each {@code within=} group a key mapping to two values fires its rows, and only those
     * (the per-group scan must terminate).
     */
    @Test
    void hasMultipleValuesForFiresPerWithinGroup()
    {
        IDataTable t = MockTable.of().name("DS").col("G", "g1", "g1", "g1", "g2", "g2")
                .col("K", "k", "k", "j", "k", "k").col("X", "a", "b", "c", "a", "a").build();
        EvaluationContext c = EvaluationContext.builder().table(t).build();
        BitSet fired = NativeExprEvaluator.evaluate(
                CheckExpressionParser.parse("has_multiple_values_for(X, K, within=G)"), c);
        BitSet expected = new BitSet();
        expected.set(0, 2);
        assertEquals(expected, fired, "g1's key k maps to a and b; g2's k maps to a only");
    }
}
