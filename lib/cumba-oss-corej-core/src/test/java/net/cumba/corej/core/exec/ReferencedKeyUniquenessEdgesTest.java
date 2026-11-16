package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.datatable.IDataTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@link ReferencedKeyUniqueness} edges: a pointer or key column standing FIRST in the referenced
 * dataset (column index 0) is present, never the absent constant; the loader's strict reader
 * refuses a qualified key; and {@link ReferencedKeyUniqueness#withoutKeys} never reads past the
 * parts it is handed.
 */
class ReferencedKeyUniquenessEdgesTest
{

    private static final String DROP = "referenced_key_is_unique(RDOMAIN, key_variable=IDVAR,"
            + " keys=[USUBJID], keep_missings=false)";

    private static List<@Nullable Boolean> rows(String call, IDataTable primary,
            IDataTable... others)
    {
        List<IDataTable> all = new ArrayList<>();
        all.add(primary);
        all.addAll(List.of(others));
        EvaluationContext ctx = EvaluationContext.builder().table(primary)
                .datasetResolver(
                        new ReferencedRecordCountTest.Inventory(all.toArray(IDataTable[]::new)))
                .build();
        Vector v = ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse(call), ctx);
        assertNotNull(v);
        List<@Nullable Boolean> out = new ArrayList<>();
        for (int row = 0; row < ctx.rowCount(); row++)
        {
            out.add(v.value(row).cell().isMissingOrInvalid() ? null
                    : (Boolean) v.value(row).present());
        }
        return out;
    }


    private static IDataTable pointer()
    {
        return RealTableFixture.of("RELREC").str("RDOMAIN", "AE").str("USUBJID", "")
                .str("IDVAR", "AESPID").build();
    }


    /**
     * The pointer column as the referenced dataset's first column is judged: A carries AESPID 1
     * twice under the dropping policy too (an absent pointer would drop every record: unique).
     */
    @Test
    void aPointerColumnAtIndexZeroIsPresent()
    {
        IDataTable ae = RealTableFixture.of("AE").str("AESPID", "1", "1").str("USUBJID", "A", "A")
                .build();
        assertEquals(List.of(false), rows(DROP, pointer(), ae));
    }


    /** The same for a key column standing first. */
    @Test
    void aKeyColumnAtIndexZeroIsPresent()
    {
        IDataTable ae = RealTableFixture.of("AE").str("USUBJID", "A", "A").str("AESPID", "1", "1")
                .build();
        assertEquals(List.of(false), rows(DROP, pointer(), ae));
    }


    /** The strict reader refuses a qualified key, as {@code referenced_record_count}'s does. */
    @Test
    void theStrictReaderRefusesAQualifiedKey()
    {
        Expr.Call call = (Expr.Call) CheckExpressionParser
                .parse("referenced_key_is_unique(RDOMAIN, key_variable=IDVAR, keys=[DM.USUBJID])");
        ExpressionException refused = assertThrows(ExpressionException.class,
                () -> ReferencedKeyUniqueness.checkCall(call));
        assertEquals(ReferencedRecordCount.qualifiedKeyRefusal(ReferencedKeyUniqueness.NAME,
                "DM.USUBJID"), refused.getMessage());
    }


    /**
     * Fewer parts than the call has operands: the positional walk stops at the last part, never
     * reading past it.
     */
    @Test
    void withoutKeysStopsAtTheLastPositionalPart()
    {
        Expr.Call call = (Expr.Call) CheckExpressionParser
                .parse("referenced_key_is_unique(RDOMAIN, IDVAR, [USUBJID], false)");
        assertEquals(List.of("a", "b"),
                ReferencedKeyUniqueness.withoutKeys(call, List.of("a", "b", "c")));
        assertEquals(List.of("a", "b", "d"),
                ReferencedKeyUniqueness.withoutKeys(call, List.of("a", "b", "c", "d")),
                "control: aligned parts drop the keys slot only");
    }


    /** The same for the keyword walk. */
    @Test
    void withoutKeysStopsAtTheLastKeywordPart()
    {
        Expr.Call call = (Expr.Call) CheckExpressionParser
                .parse("referenced_key_is_unique(RDOMAIN, key_variable=IDVAR, keys=[USUBJID],"
                        + " keep_missings=false)");
        assertEquals(List.of("a", "b"),
                ReferencedKeyUniqueness.withoutKeys(call, List.of("a", "b", "c")));
        assertEquals(List.of("a", "b", "d"),
                ReferencedKeyUniqueness.withoutKeys(call, List.of("a", "b", "c", "d")),
                "control: aligned parts drop the keys= value only");
    }
}
