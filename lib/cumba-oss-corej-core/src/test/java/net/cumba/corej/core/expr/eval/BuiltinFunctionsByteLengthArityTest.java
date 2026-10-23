package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * {@code len} counted in bytes reads its encoding from the THIRD argument; a call that hands it
 * only two (the value and {@code unit="bytes"}, no encoding operand) has no charset and answers
 * missing on every row (Pack CJ-2 W7, the argument-count bound of the {@code len} kernel). The
 * registry's apply takes an absent trailing optional as a shorter argument list, as
 * {@code ListCardinalityFunctionsTest} applies {@code len} with its value alone.
 */
class BuiltinFunctionsByteLengthArityTest
{

    private static Vector cells(Object... values)
    {
        return new ComputedVector(values.length, DataValueType.STRING, row -> values[row]);
    }


    @Test
    void aByteLengthWithNoEncodingArgumentIsMissing()
    {
        Vector out = (Vector) FunctionRegistryCalls.resolve("len").apply(EvalRun.ofRowCount(2),
                List.of(cells("abc", "d"), ConstVector.of("bytes")));
        ConstVector constant = assertInstanceOf(ConstVector.class, out);
        assertSame(MissingValue.MIS, constant.value(0).missing());
        // the control: the value alone counts characters
        Vector chars = (Vector) FunctionRegistryCalls.resolve("len").apply(EvalRun.ofRowCount(1),
                List.of(cells("abc")));
        assertEquals(3L, ((Number) chars.value(0).resolved()).longValue());
    }
}
