package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.expr.eval.Primitives;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * {@link CellOrder}'s {@code num(COL)} sort key (EL1): a cell's converted value, the key over
 * converted values with the cell's own text as the tie, and the key read straight from a column.
 */
class CellOrderNumericKeyTest
{

    /**
     * Under {@code num()} a missing cell keeps its own marker (D85c), a cell that does not convert
     * is the computed {@code MIS}, and a number-like text is its number.
     */
    @Test
    void aCellsNumericValueIsItsNumberItsMarkerOrTheComputedMissing()
    {
        IDataTable table = MockTable.of().col("X", "10", null, "UNS", "", "-0.5").build();
        IDataTableColumn column = table.getColumn(0);
        assertEquals(10.0, CellOrder.numericValueOf(column.getDataValue(0)));
        assertEquals(new Primitives.MissingMember(MissingValue.MIS),
                CellOrder.numericValueOf(column.getDataValue(1)));
        assertEquals(new Primitives.MissingMember(MissingValue.MIS),
                CellOrder.numericValueOf(column.getDataValue(2)));
        assertEquals(new Primitives.MissingMember(MissingValue.MIS),
                CellOrder.numericValueOf(column.getDataValue(3)));
        assertEquals(-0.5, CellOrder.numericValueOf(column.getDataValue(4)));
    }


    /**
     * EL1-P3: a key over converted values orders by the number, breaks an equal-number tie by the
     * cell's own text ({@code "5"} before {@code "5.0"}), and is a numeric key.
     */
    @Test
    void aConvertedKeyOrdersByNumberThenByTheCellsOwnText()
    {
        List<Object> converted = List.of(5.0, 5.0, 3.0);
        List<String> text = List.of("5.0", "5", "3");
        CellOrder.Key key = CellOrder.key(converted, text::get);
        assertTrue(key.numeric());
        assertTrue(key.compare(2, 0) < 0, "3 before 5");
        assertTrue(key.compare(1, 0) < 0, "\"5\" before \"5.0\"");
        assertTrue(key.compare(0, 1) > 0);
    }


    /**
     * The {@code num(COL)} key read from a column: by value ({@code "9"} before {@code "10"}, not
     * by text), the cells that do not convert with the missings, after every number.
     */
    @Test
    void theNumericKeyOfAColumnOrdersByValueWithTheUnconvertedLast()
    {
        IDataTable table = MockTable.of().col("X", "10", "UNS", "9", null, "-1").build();
        int[] rows =
        {
                0, 1, 2, 3, 4
        };
        CellOrder.Key key = CellOrder.numericKey(table.getColumn(0), rows);
        List<Integer> order = new ArrayList<>(List.of(0, 1, 2, 3, 4));
        order.sort(key::compare);
        assertEquals(List.of(4, 2, 0), order.subList(0, 3));
        assertTrue(order.subList(3, 5).containsAll(List.of(1, 3)), order.toString());
    }
}
