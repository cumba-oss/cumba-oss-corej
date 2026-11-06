package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.datatable.values.DataValueDouble;
import net.cumba.datatable.values.DataValueMissing;
import net.cumba.datatable.values.DataValueString;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The uniform typed value carrier (phase 3, channels retyped in phase 3d): construction per source,
 * the D85a missing-identity decode, and the typed comparison reads
 * ({@code Primitives.targetAsDouble} / {@code targetString}) that replaced the retired
 * {@code comparisonOperand()} derivation.
 */
class TypedValueTest
{

    // -------------------------------------------------------------------
    // D85a — the carrier-boundary decode
    // -------------------------------------------------------------------

    @Test
    @DisplayName("a MissingValue-carrying cell decodes to that identity, not a generic MIS")
    void missingObjectKeepsIdentity()
    {
        IDataValue cell = new DataValueMissing(MissingValue.MIS_A);
        assertSame(MissingValue.MIS_A, TypedValue.missingIdentityOf(cell));

        TypedValue tv = TypedValue.column(DataValueType.DOUBLE, cell);
        assertTrue(tv.isMissing());
        assertSame(MissingValue.MIS_A, tv.missing());
        assertSame(cell, tv.cell(), "the cell travels verbatim");
        assertThrows(IllegalStateException.class, tv::present,
                "present() refuses a missing carrier");
    }


    @Test
    @DisplayName("a payload NaN double decodes its marker byte; a plain NaN is MIS")
    void nanPayloadDecodes()
    {
        double encodedA = MissingValue.MIS_A.asDouble();
        assertSame(MissingValue.MIS_A, TypedValue.missingIdentityOf(new DataValueDouble(encodedA)),
                "the quiet-NaN mantissa carries the marker byte (D85a)");
        assertSame(MissingValue.MIS, TypedValue.missingIdentityOf(new DataValueDouble(Double.NaN)),
                "a payload-less NaN is the generic numeric missing");
        // ruling BNM N1 (owner 2026-09-25, the decode in computed values: corej half of review
        // RB1 L7): a NaN whose payload no marker encodes is MIS_UNKNOWN, an unexpected state —
        // never the ordinary MIS. Red-first: at ad2ddcaf it decoded to MIS.
        double unrecognised = Double.longBitsToDouble(0x7FF8_0000_0000_0123L);
        assertSame(MissingValue.forNaN(unrecognised), MissingValue.MIS_UNKNOWN,
                "the datatable's own decode of the payload");
        assertSame(MissingValue.MIS_UNKNOWN,
                TypedValue.missingIdentityOf(new DataValueDouble(unrecognised)));
    }


    @Test
    @DisplayName("a present value has no missing identity")
    void presentValuesAreNotMissing()
    {
        assertNull(TypedValue.missingIdentityOf(new DataValueString("abc")));
        assertNull(TypedValue.missingIdentityOf(new DataValueString("")),
                "\"\" is a value, not a MissingValue (D34 #1)");
        assertNull(TypedValue.missingIdentityOf(new DataValueDouble(5.0)));
    }

    // -------------------------------------------------------------------
    // The column source — legacy ColumnVector channels
    // -------------------------------------------------------------------


    @Test
    @DisplayName("column: a present numeric cell is read exactly through the typed channel (D84)")
    void columnNumericTypedReadIsExact()
    {
        IDataValue cell = new DataValueDouble(10000000000001.0);
        TypedValue tv = TypedValue.column(DataValueType.DOUBLE, cell);
        assertSame(cell, tv.sourceCell(), "the cell travels verbatim on the typed channel");
        assertEquals(10000000000001.0, Primitives.targetAsDouble(tv),
                "the exact value, never the getAsDoubleCleaned text round-trip (phase 3d)");
        assertEquals(cell.getValueAsString(), tv.present(),
                "the untyped transport keeps the legacy text form");
    }


    @Test
    @DisplayName("column: a character cell resolves to its text, and compares as text")
    void columnCharacterResolvesText()
    {
        TypedValue tv = TypedValue.column(DataValueType.STRING, new DataValueString("abc"));
        assertEquals("abc", tv.present());
        assertEquals("abc", Primitives.targetString(tv),
                "a character cell folds to its text; its numeric read is null");
        assertNull(Primitives.targetAsDouble(tv));
        assertFalse(tv.isMissing());
        assertEquals(DataValueType.STRING, tv.type());
    }


    @Test
    @DisplayName("column: a missing numeric cell resolves and compares as null")
    void columnMissingNumeric()
    {
        TypedValue tv = TypedValue.column(DataValueType.DOUBLE, new DataValueDouble(Double.NaN));
        assertTrue(tv.isMissing());
        assertThrows(IllegalStateException.class, tv::present,
                "present() refuses a missing carrier");
        assertNull(Primitives.targetAsDouble(tv), "a missing target has no numeric read");
        assertEquals("", Primitives.targetString(tv), "a missing target folds to \"\"");
    }

    // -------------------------------------------------------------------
    // The typed-producer source — legacy ComputedVector.typed channels
    // -------------------------------------------------------------------


    @Test
    @DisplayName("typedCell: any present cell is the typed source cell, whatever the type")
    void typedCellSourceCell()
    {
        IDataValue cell = new DataValueString("SCREENING");
        TypedValue tv = TypedValue.typedCell(DataValueType.STRING, cell);
        assertSame(cell, tv.sourceCell());
        assertEquals("SCREENING", Primitives.targetString(tv));
        assertEquals("SCREENING", tv.present());
    }


    /**
     * ⭐ RE-BASED 2026-09-18: this used to call {@code typedCell(type, null)} and so pinned that a
     * {@code null} cell was an accepted input. It is not: a value is a real value or a
     * {@link MissingValue}, never {@code null} (see {@code ScalarSemantics.computedMissing}), and
     * the parameter's {@code @Nullable} is gone so NullAway rejects the {@code null} at compile
     * time. The carrier's behaviour for a computed missing is unchanged and is what is pinned here
     * — only the way the caller expresses "no result" moved, from {@code null} to the MIS cell.
     */
    @Test
    @DisplayName("typedCell(computedMissing()): a computed missing is MIS")
    void typedCellNullIsComputedMis()
    {
        TypedValue tv = TypedValue.typedCell(DataValueType.DOUBLE,
                net.cumba.corej.core.exec.ScalarSemantics.computedMissing());
        assertTrue(tv.isMissing());
        assertSame(MissingValue.MIS, tv.missing(), "a computed missing is always MIS (D36 #8)");
        assertTrue(tv.cell().isMissingOrInvalid());
        assertThrows(IllegalStateException.class, tv::present,
                "present() refuses a missing carrier");
        assertNull(Primitives.targetAsDouble(tv));
    }


    @Test
    @DisplayName("typedCell: a carried MissingValue keeps its identity (D75a case 4 shape)")
    void typedCellCarriedIdentitySurvives()
    {
        IDataValue cell = new DataValueMissing(MissingValue.MIS_B);
        TypedValue tv = TypedValue.typedCell(DataValueType.DOUBLE, cell);
        assertSame(MissingValue.MIS_B, tv.missing(), "carried, not created — identity preserved");
        assertSame(cell, tv.cell());
        assertTrue(tv.isMissing());
    }

    // -------------------------------------------------------------------
    // The resolved source — legacy ConstVector / untyped ComputedVector channels
    // -------------------------------------------------------------------


    @Test
    @DisplayName("resolved: the payload is the operand on every legacy channel")
    void resolvedPayloadChannels()
    {
        TypedValue tv = TypedValue.resolved(DataValueType.LONG, 30L);
        assertEquals(30L, tv.present());
        assertNull(tv.sourceCell(), "a resolved payload has no source cell");
        assertEquals(30.0, Primitives.targetAsDouble(tv),
                "a Number payload converts directly (the numeric-mode trigger case)");
        assertEquals(30.0, tv.cell().getValueAsDouble());
        assertFalse(tv.isMissing());
    }


    @Test
    @DisplayName("resolved: a list payload passes through untouched")
    void resolvedListPayload()
    {
        List<String> list = List.of("A", "B");
        TypedValue tv = TypedValue.resolved(DataValueType.STRING, list);
        assertSame(list, tv.present(), "the untyped transport carries collections until 6b");
    }


    /**
     * NF §1 ({@code PLAN-feature-null-free-value-channel-target} E1): a resolved payload is a
     * present value — {@code null} is refused (it used to fold to {@code MIS}, which is what let a
     * {@code null} pass for a value), and so is a cell, which would be boxed as a present text
     * (pre-go review H2). A computed missing is a cell, carried as one.
     */
    @Test
    @DisplayName("resolved(): a null or a cell payload is refused; a computed missing is a cell")
    void resolvedRefusesNullAndACellAndAComputedMissingIsACell()
    {
        IllegalArgumentException nullPayload = assertThrows(IllegalArgumentException.class,
                () -> TypedValue.resolved(DataValueType.MISSING, null));
        assertTrue(nullPayload.getMessage().contains("never carries null"),
                nullPayload.getMessage());
        IllegalArgumentException cell = assertThrows(IllegalArgumentException.class,
                () -> TypedValue.resolved(DataValueType.STRING,
                        net.cumba.corej.core.exec.ScalarSemantics.computedMissing()));
        assertTrue(cell.getMessage().contains("a cell"), cell.getMessage());
        TypedValue tv = TypedValue.typedCell(DataValueType.MISSING,
                net.cumba.corej.core.exec.ScalarSemantics.computedMissing());
        assertTrue(tv.isMissing());
        assertSame(MissingValue.MIS, tv.missing());
        assertThrows(IllegalStateException.class, tv::present,
                "present() refuses a missing carrier");
        assertTrue(tv.cell().isMissingOrInvalid());
        assertEquals(DataValueType.MISSING, tv.cell().getType(), "never a present STRING");
    }

    // -------------------------------------------------------------------
    // present() — PLAN-retire-untyped-resolved-view (RV-Q1 (c))
    // -------------------------------------------------------------------


    @Test
    @DisplayName("the untyped null projections are retired (PLAN-retire-untyped-resolved-view P7)")
    void theUntypedNullProjectionsAreRetired()
    {
        assertThrows(NoSuchMethodException.class,
                () -> TypedValue.class.getDeclaredMethod("resolved"));
        assertThrows(NoSuchMethodException.class,
                () -> ConstVector.class.getDeclaredMethod("memberValue"));
        assertThrows(NoSuchMethodException.class,
                () -> ConstVector.class.getDeclaredMethod("value"));
        assertEquals(List.of("declaredType", "typed", "definiteKind"),
                java.util.Arrays.stream(ConstVector.class.getRecordComponents())
                        .map(java.lang.reflect.RecordComponent::getName).toList(),
                "the broadcast record is its carrier: no untyped value component");
        assertThrows(NoSuchMethodException.class, () -> net.cumba.corej.core.exec.Minus.class
                .getDeclaredMethod("rawOperand", Vector.class, int.class));
    }


    @Test
    @DisplayName("present(): what resolved() answers for every present shape; a missing is refused")
    void presentAnswersThePresentPayloadAndRefusesAMissing()
    {
        // a cell-sourced number is its TEXT (the cleaned 12-digit form), never its double
        TypedValue number = TypedValue.column(DataValueType.DOUBLE,
                new DataValueDouble(42.000000000001));
        assertEquals("42", number.present());
        assertEquals("abc",
                TypedValue.column(DataValueType.STRING, new DataValueString("abc")).present());
        assertEquals("", TypedValue.column(DataValueType.STRING, new DataValueString("")).present(),
                "a present blank is a value (D34 #1)");
        // a payload is the payload itself — a Number stays a Number, a list a list
        assertEquals(42.0, TypedValue.resolved(DataValueType.DOUBLE, 42.0).present());
        assertEquals(true, TypedValue.resolved(DataValueType.BOOLEAN, true).present());
        assertEquals(List.of("a"),
                TypedValue.resolved(DataValueType.STRING, List.of("a")).present());
        for (IDataValue missing : List.of(new DataValueMissing(MissingValue.MIS_A),
                new DataValueDouble(Double.NaN), new DataValueMissing(MissingValue.MIS)))
        {
            TypedValue tv = TypedValue.typedCell(DataValueType.DOUBLE, missing);
            IllegalStateException refused = assertThrows(IllegalStateException.class, tv::present,
                    "a missing carrier never reaches present() silently");
            assertTrue(refused.getMessage().contains("read missing() first"), refused.getMessage());
        }
    }

}
