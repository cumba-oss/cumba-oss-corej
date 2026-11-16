package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Edge pins for {@link DataValues#of}: a payload that is neither a number nor a text has no double
 * — {@code NaN}, never {@code 0} (the {@code IDataValue} contract for a non-numeric value).
 */
class DataValuesEdgesTest
{

    /** A boolean or a list payload reads as {@code NaN}; a number as itself. */
    @Test
    void nonNumericNonTextPayloadHasNoDouble()
    {
        assertTrue(Double.isNaN(DataValues.of(true).getValueAsDouble()));
        assertTrue(Double.isNaN(DataValues.of(List.of("A")).getValueAsDouble()));
        assertEquals(2.5, DataValues.of(2.5).getValueAsDouble());
    }
}
