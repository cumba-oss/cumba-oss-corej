package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import org.junit.jupiter.api.Test;

/**
 * {@link DataValues#number}'s cell (Pack CJ-2 W5, the EQ / RETVAL survivors of {@code NumberCell}):
 * it carries the number it was built from, and it is equal by its canonical text — {@code 3L} and
 * {@code 3.0} are one number, {@code 3} and {@code 4} two, and a text cell spelling the same digits
 * is no number cell.
 */
class DataValuesTest
{

    @Test
    void aNumberCellCarriesItsNumberAndIsEqualByItsCanonicalText()
    {
        IDataValue three = DataValues.number(3L);
        assertEquals(3L, three.getValue());
        assertEquals(2.5, DataValues.number(2.5).getValue());
        assertEquals("3", three.getValueAsString());
        assertEquals(DataValueType.DOUBLE, three.getType());
        assertEquals(three, DataValues.number(3.0));
        assertEquals(three.hashCode(), DataValues.number(3.0).hashCode());
        assertNotEquals(three, DataValues.number(4L));
        assertNotEquals(three, DataValues.of("3"));
        assertNotEquals(three, "3");
    }
}
