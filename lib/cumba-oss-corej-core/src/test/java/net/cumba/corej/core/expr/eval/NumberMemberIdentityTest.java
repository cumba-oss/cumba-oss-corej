package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import net.cumba.datatable.values.DataValueSupport;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * {@link Primitives.NumberMember} — a numeric cell as a {@code distinct} member or tuple-key
 * component ({@code PLAN-in-cell-member-exact-value} P1b, CM-1 (b′)) — is keyed exactly as a
 * {@code GroupKey} keys the cell: exact ({@code D64h}), {@code -0.0} and {@code 0.0} one key
 * ({@code D84}), a {@code LONG} and its {@code DOUBLE} one key ({@code D99b}), a {@code long}
 * beyond 2^53 its own key; never equal to a text; rendered as the cell's text.
 */
class NumberMemberIdentityTest
{

    private static Primitives.NumberMember member(Object value, DataValueType type)
    {
        IDataValue cell = DataValueSupport.getAsDataValue(value, type);
        Primitives.NumberMember member = Primitives.NumberMember.of(cell);
        assertNotNull(member, () -> "a present numeric cell is a member: " + value);
        return member;
    }


    @Test
    void minusZeroAndZeroAreOneMember()
    {
        IDataValue negative = DataValueSupport.getAsDataValue(-0.0, DataValueType.DOUBLE);
        assertEquals(Double.doubleToRawLongBits(-0.0),
                Double.doubleToRawLongBits(negative.getValueAsDouble()),
                "the cell holds a real -0.0, or this test proves nothing");
        Primitives.NumberMember minusZero = member(-0.0, DataValueType.DOUBLE);
        Primitives.NumberMember zero = member(0.0, DataValueType.DOUBLE);
        assertEquals(zero, minusZero, "-0 and 0 are one key (D84)");
        assertEquals(zero.hashCode(), minusZero.hashCode());
    }


    @Test
    void identityIsExactAndTypedAsAGroupKey()
    {
        assertNotEquals(member(5.0, DataValueType.DOUBLE),
                member(4.9999999999994, DataValueType.DOUBLE),
                "two values that render alike are two keys (D64h)");
        assertEquals("5", member(4.9999999999994, DataValueType.DOUBLE).toString(),
                "rendered as the cell's text, exactly as before");
        assertEquals(member(2L, DataValueType.LONG), member(2.0, DataValueType.DOUBLE),
                "a LONG 2 and a DOUBLE 2.0 are one key (D99b)");
        assertNotEquals(member(9007199254740993L, DataValueType.LONG),
                member(9007199254740992L, DataValueType.LONG),
                "a long beyond 2^53 keeps its exact value");
        assertFalse(member(5.0, DataValueType.DOUBLE).equals("5"), "a number never equals a text");
        assertEquals(0.00000000000005, member(5e-14, DataValueType.DOUBLE).value());
        assertEquals("0", member(5e-14, DataValueType.DOUBLE).toString());
    }


    @Test
    void aMissingOrCharacterCellIsNoNumberMember()
    {
        assertNull(Primitives.NumberMember
                .of(DataValueSupport.getAsDataValue("5", DataValueType.STRING)));
        assertNull(Primitives.NumberMember
                .of(DataValueSupport.getAsDataValue(MissingValue.MIS, DataValueType.MISSING)));
        assertNull(
                Primitives.NumberMember
                        .of(DataValueSupport.getAsDataValue(Double.NaN, DataValueType.DOUBLE)),
                "a NaN cell is a missing");
    }
}
