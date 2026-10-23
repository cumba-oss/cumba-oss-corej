package net.cumba.corej.core.expr;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class OperandClassifierTest
{

    private static OperandKind kind(String t)
    {
        return OperandClassifier.classify(t, -1);
    }


    @Test
    void plainColumn()
    {
        assertSame(OperandKind.COLUMN, kind("DTHFL"));
        assertSame(OperandKind.COLUMN, kind("USUBJID"));
        assertSame(OperandKind.COLUMN, kind("ARMCD"));
    }


    @Test
    void wildcardColumns()
    {
        assertSame(OperandKind.WILDCARD_COLUMN, kind("--STDTC"));
        assertSame(OperandKind.WILDCARD_COLUMN, kind("*DT"));
        assertSame(OperandKind.WILDCARD_COLUMN, kind("RELREC.**TERM"));
    }


    @Test
    void adamCaptureLetterIsWildcardNotBuiltin()
    {
        // Contains a lowercase capture letter but must be a wildcard column, not a built-in.
        assertSame(OperandKind.WILDCARD_COLUMN, kind("AyIND"));
        assertSame(OperandKind.WILDCARD_COLUMN, kind("ANLzzFN"));
        assertSame(OperandKind.WILDCARD_COLUMN, kind("TRTxxP"));
    }


    @Test
    void operationReference()
    {
        assertSame(OperandKind.OPERATION_REF, kind("$tv_visitnum"));
        assertSame(OperandKind.OPERATION_REF, kind("$ae_aeout"));
    }


    @Test
    void dottedReference()
    {
        assertSame(OperandKind.DOTTED_REF, kind("DM.DTHDTC"));
        assertSame(OperandKind.DOTTED_REF, kind("SE.SEENDTC"));
        // QNU T2 r1 (engine 2): the COLUMN half in any case is the dotted reference the run time
        // reads (N3); the QUALIFIER half followed with P-19 (N2 ruled, below).
        assertSame(OperandKind.DOTTED_REF, kind("DM.arm"));
        assertSame(OperandKind.DOTTED_REF, kind("DM.Arm_1"));
        // P-19 / MET #6 (PLAN-merged-evaluation-table W3d): the qualifier half in any case too
        assertSame(OperandKind.DOTTED_REF, kind("dm.ARM"));
        assertSame(OperandKind.DOTTED_REF, kind("Dm.arm"));
    }


    @Test
    void matchedFlag()
    {
        // Spec §3.3 / D88 (phase 5b-J): DATASET._matched_ is the join-match flag.
        assertSame(OperandKind.MATCHED_FLAG, kind("AE._matched_"));
        assertSame(OperandKind.MATCHED_FLAG, kind("DM._matched_"));
        assertSame(OperandKind.MATCHED_FLAG, kind("SUPPAE._matched_"));
    }


    @Test
    void matchedFlagNeedsTheExactSuffixAndAQualifier()
    {
        // A bare or malformed spelling is NOT the flag — and, carrying underscores, it must be a
        // registered built-in, so the classifier throws rather than guessing.
        assertThrows(ExpressionException.class, () -> kind("_matched_"));
        assertThrows(ExpressionException.class, () -> kind("AE._matched"));
        assertThrows(ExpressionException.class, () -> kind("AE._matched_x"));
        assertSame(OperandKind.MATCHED_FLAG, kind("ae._matched_"), "P-19: the qualifier's case");
    }


    @Test
    void builtinReference()
    {
        assertSame(OperandKind.BUILTIN, kind("variable_name"));
        assertSame(OperandKind.BUILTIN, kind("variable_data_type"));
        assertSame(OperandKind.BUILTIN, kind("library_variable_role"));
        assertSame(OperandKind.BUILTIN, kind("dataset_name"));
    }


    @Test
    void unknownBuiltinShapeThrows()
    {
        // Lowercase-leading, not registered.
        assertThrows(ExpressionException.class, () -> kind("foo"));
        // Underscore-containing, not registered.
        assertThrows(ExpressionException.class, () -> kind("not_a_real_builtin"));
        // the last lowercase letter leads a built-in shape too (Pack CJ-2 W7, the 'z' bound)
        assertThrows(ExpressionException.class, () -> kind("zeta"));
        assertSame(OperandKind.COLUMN, kind("ZETA"));
    }


    @Test
    void emptyOrNullThrows()
    {
        assertThrows(ExpressionException.class, () -> kind(""));
        assertThrows(ExpressionException.class, () -> kind(null));
    }


    @Test
    void exceptionCarriesPosition()
    {
        ExpressionException ex = assertThrows(ExpressionException.class,
                () -> OperandClassifier.classify("mystery_token", 7));
        assertTrue(ex.getMessage().contains("(at position 7)"), ex.getMessage());
        assertTrue(ex.getMessage().contains("mystery_token"));
    }

}
