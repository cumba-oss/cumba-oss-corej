package net.cumba.corej.core.expr.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.cumba.corej.core.expr.typed.ExprType.ListOf;
import net.cumba.corej.core.expr.typed.ExprType.Primitive;
import org.junit.jupiter.api.Test;

/**
 * {@link ExprType}'s slot predicates: which known scalar pairs stage A accepts as compatible, and
 * which declared parameter types name columns or sort keys.
 */
class ExprTypeTest
{

    /**
     * EL1-Q2 (a): a column reference and a sort key are assignable to each other, in either order;
     * neither is compatible with any other known scalar, in either order.
     */
    @Test
    void aSortKeyAndAColumnReferenceAreCompatibleWithEachOtherOnly()
    {
        assertTrue(ExprType.compatible(Primitive.SORT_KEY, Primitive.COLUMN_REFERENCE));
        assertTrue(ExprType.compatible(Primitive.COLUMN_REFERENCE, Primitive.SORT_KEY));
        assertFalse(ExprType.compatible(Primitive.SORT_KEY, Primitive.STRING));
        assertFalse(ExprType.compatible(Primitive.STRING, Primitive.SORT_KEY));
        assertFalse(ExprType.compatible(Primitive.COLUMN_REFERENCE, Primitive.STRING));
        assertFalse(ExprType.compatible(Primitive.STRING, Primitive.COLUMN_REFERENCE));
        assertTrue(ExprType.compatible(Primitive.SORT_KEY, Primitive.SORT_KEY), "equal scalars");
        assertFalse(ExprType.compatible(Primitive.SORT_KEY, new ListOf(Primitive.COLUMN_REFERENCE)),
                "a scalar is never compatible with a collection");
    }


    /** The column-naming slots are exactly the three the javadoc lists. */
    @Test
    void onlyColumnSlotsNameColumns()
    {
        assertTrue(ExprType.namesColumns(Primitive.COLUMN_REFERENCE));
        assertTrue(ExprType.namesColumns(new ListOf(Primitive.COLUMN_REFERENCE)));
        assertTrue(ExprType.namesColumns(new ListOf(Primitive.SORT_KEY)));
        assertFalse(ExprType.namesColumns(Primitive.STRING));
        assertFalse(ExprType.namesColumns(Primitive.SORT_KEY), "a scalar sort key is no list");
        assertFalse(ExprType.namesColumns(new ListOf(Primitive.STRING)));
    }


    /** Only {@code list<sort-key>} is a sort-key ({@code by=}) slot. */
    @Test
    void onlyAListOfSortKeysIsASortKeySlot()
    {
        assertTrue(ExprType.isSortKeySlot(new ListOf(Primitive.SORT_KEY)));
        assertFalse(ExprType.isSortKeySlot(new ListOf(Primitive.COLUMN_REFERENCE)));
        assertFalse(ExprType.isSortKeySlot(Primitive.SORT_KEY));
        assertEquals(new ListOf(Primitive.SORT_KEY), new ListOf(Primitive.SORT_KEY),
                "the predicate compares by value");
    }
}
