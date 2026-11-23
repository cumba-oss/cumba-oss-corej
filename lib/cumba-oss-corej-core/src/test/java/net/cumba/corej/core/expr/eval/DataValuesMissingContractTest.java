package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import net.cumba.corej.core.exec.ScalarSemantics;
import net.cumba.datatable.values.DataValueMissing;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-bugfix-datavalues-missing-contract} T1 (DM-D1, DM-D2, DM-D9): a {@link MissingValue}
 * is a cell, never a present payload.
 *
 * <p>
 * {@code DataValues.of(MIS_A)} used to be a cell whose {@code getValue()} was {@code MIS_A} while
 * its {@code isMissingOrInvalid()} answered {@code false} — breaking {@link IDataValue}'s own
 * contract — and {@code TypedValue.resolved(t, MIS_A)} / {@code ConstVector.of(MIS_A)} a PRESENT
 * carrier ({@code missing() == null}). All three entry points share
 * {@code TypedValue.requirePayload}, which now refuses a {@code MissingValue} as it refuses
 * {@code null} and a cell; the identity-carrying cell is {@link DataValues#missing}.
 * </p>
 */
class DataValuesMissingContractTest
{

    /** (a) The three entry points refuse every constant, naming the right spelling. */
    @Test
    void everyEntryPointRefusesAMissingValuePayload()
    {
        for (MissingValue m : MissingValue.values())
        {
            List<Supplier<Object>> entries = List.of(() -> DataValues.of(m),
                    () -> TypedValue.resolved(DataValueType.STRING, m),
                    () -> TypedValue.resolved(DataValueType.DOUBLE, m), () -> ConstVector.of(m),
                    () -> ConstVector.of(m, () -> "a producer"));
            for (Supplier<Object> entry : entries)
            {
                IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                        entry::get, m::name);
                assertTrue(e.getMessage().contains("DataValues.missing"), e::getMessage);
                assertTrue(e.getMessage().contains(m.name()), e::getMessage);
            }
        }
    }


    /**
     * (a') An untyped producer answering a bare {@code MissingValue} is refused at the producer,
     * the message naming it (RV-P61 LOW-1), not at {@code TypedValue.resolved}.
     */
    @Test
    void anUntypedProducerAnsweringAMissingValueIsRefusedByName()
    {
        ComputedVector v = new ComputedVector(2, DataValueType.STRING,
                row -> row == 0 ? "x" : MissingValue.MIS_A);
        assertEquals("x", v.value(0).present());
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> v.value(1));
        assertTrue(e.getMessage().contains(DataValuesMissingContractTest.class.getName()),
                e::getMessage);
        assertTrue(e.getMessage().contains("MIS_A"), e::getMessage);
        assertTrue(e.getMessage().contains("DataValues.missing"), e::getMessage);
    }


    /**
     * (a'') The member wrapper of a missing ({@link Primitives.MissingMember}, the {@code distinct}
     * / {@code tuple} component) is refused at the same five entry points and from an untyped
     * producer (RV-P61T2a NIT-1): it prints as the notation, so boxed as a payload it would be the
     * present text {@code ".A"} — the defect this plan closed.
     */
    @Test
    void everyEntryPointRefusesAMissingMemberPayload()
    {
        for (MissingValue m : MissingValue.values())
        {
            Primitives.MissingMember mm = new Primitives.MissingMember(m);
            List<Supplier<Object>> entries = List.of(() -> DataValues.of(mm),
                    () -> TypedValue.resolved(DataValueType.STRING, mm),
                    () -> TypedValue.resolved(DataValueType.DOUBLE, mm), () -> ConstVector.of(mm),
                    () -> ConstVector.of(mm, () -> "a producer"));
            for (Supplier<Object> entry : entries)
            {
                IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                        entry::get, m::name);
                assertTrue(e.getMessage().contains("DataValues.missing"), e::getMessage);
                assertTrue(e.getMessage().contains(m.name()), e::getMessage);
            }
        }
        ComputedVector v = new ComputedVector(2, DataValueType.STRING,
                row -> row == 0 ? "x" : new Primitives.MissingMember(MissingValue.MIS_B));
        assertEquals("x", v.value(0).present());
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> v.value(1));
        assertTrue(e.getMessage().contains(DataValuesMissingContractTest.class.getName()),
                e::getMessage);
        assertTrue(e.getMessage().contains("MIS_B"), e::getMessage);
        assertTrue(e.getMessage().contains("DataValues.missing"), e::getMessage);
    }


    /** (b) {@code DataValues.missing(m)} is the missing cell of identity {@code m}. */
    @Test
    void theMissingFactoryIsAMissingCellOfItsIdentity()
    {
        for (MissingValue m : MissingValue.values())
        {
            IDataValue cell = DataValues.missing(m);
            assertTrue(cell.isMissingOrInvalid(), m::name);
            assertEquals(DataValueType.MISSING, cell.getType(), m::name);
            assertSame(m, cell.getValue(), m::name);
            assertSame(m, TypedValue.missingIdentityOf(cell), m::name);
            assertEquals(m.toString(), cell.getValueAsString(), m::name);
            assertTrue(Double.isNaN(cell.getValueAsDouble()), m::name);
            assertEquals(new DataValueMissing(m), cell, "equal by value");
            assertSame(m, TypedValue.typedCell(DataValueType.STRING, cell).missing(), m::name);
        }
        assertEquals(ScalarSemantics.computedMissing(), DataValues.missing(MissingValue.MIS),
                "the engine's one spelling of 'no value'");
    }


    /**
     * (c) Every {@link DataValues} factory over every payload kind it admits keeps the contract
     * {@code getValue() instanceof MissingValue ⇒ isMissingOrInvalid()} — and the present ones
     * answer present.
     */
    @Test
    void everyFactoryCellKeepsTheContract()
    {
        List<IDataValue> present = new ArrayList<>();
        present.add(DataValues.of("x"));
        present.add(DataValues.of(""));
        present.add(DataValues.of(".A"));
        present.add(DataValues.of("NA"));
        present.add(DataValues.of(7L));
        present.add(DataValues.of(1.5));
        present.add(DataValues.of(true));
        present.add(DataValues.of(List.of("a", MissingValue.MIS_A)));
        present.add(DataValues.number(3L));
        present.add(DataValues.number(2.5));
        present.add(DataValues.rendered(4.0, "4"));
        for (IDataValue v : present)
        {
            assertFalse(v.getValue() instanceof MissingValue, v::toString);
            assertFalse(v.isMissingOrInvalid(), v::toString);
            assertEquals(null, TypedValue.missingIdentityOf(v), v::toString);
        }
        for (MissingValue m : MissingValue.values())
        {
            IDataValue v = DataValues.missing(m);
            assertTrue(!(v.getValue() instanceof MissingValue) || v.isMissingOrInvalid(), m::name);
        }
    }


    /** A present text spelled like a marker stays a present text — never a missing. */
    @Test
    void aNotationTextIsAPresentValue()
    {
        IDataValue text = DataValues.of(".A");
        assertEquals(DataValueType.STRING, text.getType());
        assertEquals(".A", text.getValue());
        assertEquals(null, TypedValue.resolved(DataValueType.STRING, ".A").missing());
    }
}
