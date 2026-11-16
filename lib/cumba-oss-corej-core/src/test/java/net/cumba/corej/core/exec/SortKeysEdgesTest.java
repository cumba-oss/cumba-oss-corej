package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * Edges of {@link SortKeys}: the single-key column sort's plain entry point, and a list literal
 * holding a raw value (no expression member) is no sort-key list.
 */
class SortKeysEdgesTest
{

    /** The one-column sort orders the given rows by the column's text, stably. */
    @Test
    void theColumnSortOrdersTheRowsByTheKey()
    {
        IDataTable t = RealTables.of("T").str("K", "B", "A", "C", "A").build();
        assertArrayEquals(new int[]
        {
                1, 3, 0, 2
        }, SortKeys.sortRowsByColumn(t.getColumn(0), new int[]
        {
                0, 1, 2, 3
        }));
    }


    /** A list whose member is a raw value, not an expression, is no sort-key list. */
    @Test
    void aRawValueListIsNoSortKeyList()
    {
        assertFalse(SortKeys.isSortKeyList(new Expr.Lit(Expr.LitKind.LIST, List.of("A"))));
    }

}
