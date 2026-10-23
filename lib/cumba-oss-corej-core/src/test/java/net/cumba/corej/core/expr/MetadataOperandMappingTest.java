package net.cumba.corej.core.expr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;

/** Phase 4 — operand to {@code var_*}/{@code ds_*} migration (forward + reverse round-trip). */
class MetadataOperandMappingTest
{

    @Test
    void forwardMapsOperandsToAccessors()
    {
        assertEquals(CheckExpressionParser.parse("var_role(variable_name, \"LIBRARY\")"),
                MetadataOperandMapping.forwardOperand("library_variable_role"));
        assertEquals(CheckExpressionParser.parse("var_type(variable_name, \"DATA\")"),
                MetadataOperandMapping.forwardOperand("variable_data_type"));
        assertEquals(CheckExpressionParser.parse("ds_class(\"DEFINE\")"),
                MetadataOperandMapping.forwardOperand("define_dataset_class"));
    }


    @Test
    void forwardKeepsNonMigratableOperands()
    {
        assertNull(MetadataOperandMapping.forwardOperand("variable_name"));
        assertNull(MetadataOperandMapping.forwardOperand("variable_value"));
        assertNull(MetadataOperandMapping.forwardOperand("dataset_metadata"));
        assertNull(MetadataOperandMapping.forwardOperand("AETERM")); // a plain column
    }


    @Test
    void forwardMapsFormerTierBOperands()
    {
        // R-P3 (PLAN-native-engine-residuals): the Tier-B define operands now map to their
        // accessors (CDISC-CG0001).
        assertEquals(CheckExpressionParser.parse("var_ccode(variable_name, \"DEFINE\")"),
                MetadataOperandMapping.forwardOperand("define_variable_ccode"));
        assertEquals(
                CheckExpressionParser.parse("var_codelist_coded_codes(variable_name, \"DEFINE\")"),
                MetadataOperandMapping.forwardOperand("define_variable_codelist_coded_codes"));
    }


    /**
     * The explicitly mapped operands without a {@code var_*} cousin (Pack CJ-2 W5): a VLM operand,
     * the library code/decode pair match and the define variable decode match each lower to the
     * {@code variable_name}-anchored call of the mapped name.
     */
    @Test
    void forwardMapsTheExplicitlyMappedOperandsToTheirAnchoredCalls()
    {
        assertEquals(CheckExpressionParser.parse("vlm_value_length(variable_name)"),
                MetadataOperandMapping.forwardOperand("variable_value_length"));
        assertEquals(CheckExpressionParser.parse("vlm_codelist_coded_codes(variable_name)"),
                MetadataOperandMapping.forwardOperand("define_vlm_codelist_coded_codes"));
        assertEquals(
                CheckExpressionParser.parse("library_variable_code_pair_matches(variable_name)"),
                MetadataOperandMapping.forwardOperand("library_variable_code_pair_matches"));
        assertEquals(CheckExpressionParser.parse("define_variable_decode_matches(variable_name)"),
                MetadataOperandMapping.forwardOperand("define_variable_decode_matches"));
    }


    @Test
    void reverseIsTheInverseForAnchoredForms()
    {
        for (String operand : new String[]
        {
                "library_variable_role", "define_variable_core", "variable_data_type",
                "variable_label", "library_variable_length", "dataset_name",
                "library_dataset_label", "define_dataset_class"
        })
        {
            Expr call = MetadataOperandMapping.forwardOperand(operand);
            assertEquals(operand, MetadataOperandMapping.reverseToOperand(call),
                    "round-trip operand <-> accessor for " + operand);
        }
    }


    @Test
    void reverseAcceptsLevelOnlyAndVarnameAnchoredVariableForms()
    {
        // change #6: the level-only overload var_<attr>(level) and the varname()-anchored form
        // reverse to the SAME operand as var_<attr>(variable_name, level), so #6 round-trips.
        assertEquals("variable_label", MetadataOperandMapping
                .reverseToOperand(CheckExpressionParser.parse("var_label(\"DATA\")")));
        assertEquals("define_variable_core", MetadataOperandMapping
                .reverseToOperand(CheckExpressionParser.parse("var_core(\"DEFINE\")")));
        assertEquals("variable_label", MetadataOperandMapping
                .reverseToOperand(CheckExpressionParser.parse("var_label(varname(), \"DATA\")")));
    }


    @Test
    void reverseRejectsArbitraryLiteralAndNamedForms()
    {
        // arbitrary-literal variable name has no operand (native-only)
        assertNull(MetadataOperandMapping.reverseToOperand(
                CheckExpressionParser.parse("var_label(\"AESTDTC\", \"DEFINE\")")));
        // named dataset (2-arg ds_*) has no operand
        assertNull(MetadataOperandMapping
                .reverseToOperand(CheckExpressionParser.parse("ds_class(\"AE\", \"DEFINE\")")));
    }


    /**
     * The level argument must be a STRING literal naming a level: a non-literal level and a string
     * that names no level have no operand, so the answer is {@code null} (never a blank operand
     * name, which {@code RuleClassifier.accessorOperand} would take as a hit).
     */
    @Test
    void reverseRejectsANonLiteralOrUnknownLevel()
    {
        assertNull(MetadataOperandMapping
                .reverseToOperand(CheckExpressionParser.parse("ds_label(DOMAIN)")));
        assertNull(MetadataOperandMapping
                .reverseToOperand(CheckExpressionParser.parse("var_label(varname(), 1)")));
        assertNull(
                MetadataOperandMapping
                        .reverseToOperand(CheckExpressionParser.parse("var_label(\"AETERM\")")),
                "a one-argument var_* reads its argument as the level, and AETERM is none");
        assertNull(MetadataOperandMapping
                .reverseToOperand(CheckExpressionParser.parse("ds_label(\"NOPE\")")));
    }


    /**
     * Unit BW (owner 2026-10-21: <i>"A bare word should never be treated as text. A text literal
     * should always be in quotation marks."</i>): the canonicaliser no longer raises a bare name
     * beside {@code varname()} to its text (PLAN-dead-code-followups F-5 / review round 1 L3 did,
     * on either side and in a membership list) — the tree keeps the bare word as written, and the
     * compiler refuses it naming the quoted spelling ({@code BareWordIsNeverTextTest}).
     */
    @Test
    void aBareNameBesideVarnameIsLeftAsWritten()
    {
        for (String text : List.of("varname() == AETERM", "varname() == DOMAIN",
                "DOMAIN == varname()", "varname() in [DOMAIN, AETERM, \"X\"]",
                "varname() not in [DOMAIN]", "AETERM in [DOMAIN]"))
        {
            assertEquals(CheckExpressionParser.parse(text), MetadataOperandMapping
                    .canonicalizeMetadataOperands(CheckExpressionParser.parse(text)), text);
        }
    }


    /**
     * {@code PLAN-metadata-accessor-default-level} P1 (runbook W1a MA-r1): a level-less accessor
     * call is filled with {@code "DATA"} at canonicalisation, and the filled call reverses to the
     * operand the explicit call reverses to.
     */
    @Test
    void aLevelLessAccessorIsFilledWithDataAndReversesLikeTheExplicitForm()
    {
        Expr filledDs = MetadataOperandMapping
                .canonicalizeMetadataOperands(CheckExpressionParser.parse("ds_name()"));
        Expr filledVar = MetadataOperandMapping.canonicalizeMetadataOperands(
                CheckExpressionParser.parse("var_label(variable_name)"));
        Expr filledLevelOnly = MetadataOperandMapping
                .canonicalizeMetadataOperands(CheckExpressionParser.parse("var_label()"));
        assertEquals(CheckExpressionParser.parse("ds_name(\"DATA\")"), filledDs);
        assertEquals(CheckExpressionParser.parse("var_label(variable_name, \"DATA\")"), filledVar);
        assertEquals(CheckExpressionParser.parse("var_label(\"DATA\")"), filledLevelOnly);
        assertEquals("dataset_name", MetadataOperandMapping.reverseToOperand(filledDs));
        assertEquals(
                MetadataOperandMapping
                        .reverseToOperand(CheckExpressionParser.parse("ds_name(\"DATA\")")),
                MetadataOperandMapping.reverseToOperand(filledDs));
        assertEquals("variable_label", MetadataOperandMapping.reverseToOperand(filledVar));
        assertEquals("variable_label", MetadataOperandMapping.reverseToOperand(filledLevelOnly));
        // the unfilled 0-arg call reverses to nothing — the fill is what makes it an operand
        assertNull(
                MetadataOperandMapping.reverseToOperand(CheckExpressionParser.parse("ds_name()")));
    }
}
