package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.cdisc.metadata.store.standards.LibraryTemplates;
import net.cumba.corej.core.expr.BuiltinRegistry;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.MetadataOperandMapping;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.DatasetExpressionCache;
import net.cumba.corej.core.expr.eval.FunctionDescriptor;
import net.cumba.corej.core.expr.eval.FunctionRegistry;
import net.cumba.corej.core.expr.eval.MetadataAttribute;
import net.cumba.corej.core.expr.eval.MetadataLevel;
import net.cumba.corej.core.expr.eval.Parameter;
import net.cumba.corej.core.expr.typed.ExprType.Primitive;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-library-template-label-resolution} D6 (b) / D7 / D8 / D11 — the label-template
 * grammar, and the plumbing that makes the pair visible to a rule and to a finding.
 */
class LabelTemplateMatchTest
{

    @Test
    void fixedTextMatchesExactlyLetterCaseIncluded()
    {
        assertTrue(LabelTemplateMatch.matches("Study Identifier", "Study Identifier"));
        assertFalse(LabelTemplateMatch.matches("Study identifier", "Study Identifier"));
        assertFalse(LabelTemplateMatch.matches("Study Identifier ", "Study Identifier"),
                "no trimming: the exact-label rules compare exactly");
        assertFalse(LabelTemplateMatch.matches("Planned Treatment for Period 1",
                "Planned Treatment for Period 01"));
        assertTrue(LabelTemplateMatch.matches("", ""));
    }


    /**
     * CJ-2 W7 (lane F): only the whitespace BESIDE an ellipsis is optional. The template's outer
     * ends are fixed text like any other, so a leading space before the first part and a trailing
     * space after the last part are compared exactly.
     */
    @Test
    void theOuterWhitespaceOfATemplateWithAnEllipsisIsFixedText()
    {
        assertTrue(LabelTemplateMatch.matches(" Analysis Category 1", " Analysis Category ..."));
        assertFalse(LabelTemplateMatch.matches("Analysis Category 1", " Analysis Category ..."));
        assertTrue(LabelTemplateMatch.matches("Primary Flag ", "... Flag "));
        assertFalse(LabelTemplateMatch.matches("Primary Flag", "... Flag "));
    }


    @Test
    void anEllipsisIsAnyTextIncludingNoneWithOptionalWhitespace()
    {
        // D8 as D11: the descriptive tail of a y / zz name
        assertTrue(LabelTemplateMatch.matches("Analysis Category 1", "Analysis Category 1 ..."));
        assertTrue(LabelTemplateMatch.matches("Analysis Category 1 (Low/Normal/High)",
                "Analysis Category 1 ..."));
        assertFalse(LabelTemplateMatch.matches("Category 1 Analysis", "Analysis Category 1 ..."));
        // D11: the IG's own ellipsis, ADaMIG 1.0 stems and OCCDS AOCCzzFL
        assertTrue(LabelTemplateMatch.matches("Start Date of First Dose", "Start Date of ..."));
        assertTrue(LabelTemplateMatch.matches("Start Date of", "Start Date of ..."));
        assertFalse(LabelTemplateMatch.matches("First Dose Start Date", "Start Date of ..."));
        assertTrue(LabelTemplateMatch.matches("1st Occurrence of Any AE Flag",
                "1st Occurrence of ..."));
        // fixed text after the ellipsis binds too
        assertTrue(LabelTemplateMatch.matches("Pooled Site Group 1 Code",
                "Pooled Site Group ... Code"));
        assertFalse(
                LabelTemplateMatch.matches("Pooled Site Group 1", "Pooled Site Group ... Code"));
    }


    /**
     * T2 review M1 / L5: free text glued to a letter or digit of the fixed text is not free text —
     * it changes the word or the index the fixed text ends in. {@code Analysis Value Category 12}
     * is AVALCAT12's label, not AVALCAT1's with a descriptive tail (D8: the IG allows descriptive
     * text AT THE END of the label, i.e. after it).
     */
    @Test
    void anEllipsisBesideALetterOrDigitNeedsABoundary()
    {
        assertFalse(LabelTemplateMatch.matches("Analysis Value Category 12",
                "Analysis Value Category 1 ..."), "a glued digit is another index");
        assertFalse(LabelTemplateMatch.matches("Analysis Flag 012", "Analysis Flag 01 ..."));
        assertFalse(LabelTemplateMatch.matches("Analysis Flag 01a", "Analysis Flag 01 ..."),
                "a glued letter too");
        assertFalse(LabelTemplateMatch.matches("Start Date ofFirst Dose", "Start Date of ..."));
        // the boundary is any non-alphanumeric character, not only a space
        assertTrue(LabelTemplateMatch.matches("Analysis Value Category 1",
                "Analysis Value Category 1 ..."));
        assertTrue(LabelTemplateMatch.matches("Analysis Value Category 1 (Low/High)",
                "Analysis Value Category 1 ..."));
        assertTrue(LabelTemplateMatch.matches("Analysis Flag 01, Primary", "Analysis Flag 01 ..."));
        assertTrue(LabelTemplateMatch.matches("Analysis Flag 01-Primary", "Analysis Flag 01 ..."));
        // an inner ellipsis between two alphanumerics: separated on both sides, never glued
        assertFalse(LabelTemplateMatch.matches("Pooled Site Group1 Code",
                "Pooled Site Group ... Code"));
        assertFalse(LabelTemplateMatch.matches("Pooled Site Group 1Code",
                "Pooled Site Group ... Code"));
        assertFalse(
                LabelTemplateMatch.matches("Pooled Site GroupCode", "Pooled Site Group ... Code"));
        assertTrue(
                LabelTemplateMatch.matches("Pooled Site Group Code", "Pooled Site Group ... Code"),
                "the empty free text, its two separators collapsed into one");
        // a leading ellipsis before an alphanumeric
        assertFalse(LabelTemplateMatch.matches("XFlag", "... Flag"));
        assertTrue(LabelTemplateMatch.matches("Any Flag", "... Flag"));
        assertTrue(LabelTemplateMatch.matches("Flag", "... Flag"));
        // fixed text that ends in a non-alphanumeric needs no extra boundary
        assertTrue(LabelTemplateMatch.matches("Duration (N)x", "Duration (N) ..."));
    }


    @Test
    void aBracePhraseMustOccurSomewhereAndTheLabelIsOtherwiseFree()
    {
        assertTrue(LabelTemplateMatch.matches("Analysis Start Date", "{Start Date}"));
        assertTrue(LabelTemplateMatch.matches("Start Date of Rescue Med", "{Start Date}"),
                "ADaMIG 1.3's own example");
        assertTrue(LabelTemplateMatch.matches("Rescue Med Start Date", "{Start Date}"));
        assertFalse(LabelTemplateMatch.matches("Start of Rescue Med Date", "{Start Date}"),
                "the phrase, contiguous");
        assertFalse(LabelTemplateMatch.matches("start date", "{Start Date}"), "letter case");
        assertTrue(LabelTemplateMatch.matches("B then A", "{A} and {B}"),
                "every phrase, any order");
        assertFalse(LabelTemplateMatch.matches("only A", "{A} and {B}"));
        assertEquals(List.of("Start Date Imputation Flag"),
                LabelTemplateMatch.bracePhrases("{Start Date Imputation Flag} ..."));
    }


    @Test
    void imputIsImputationOnBothSidesAndNothingElseIsAbbreviated()
    {
        // D7: the IG itself publishes "Imput." (24 labels, metadata issue #97)
        assertTrue(LabelTemplateMatch.matches("Date of First Exposure Imputation Flag",
                "Date of First Exposure Imput. Flag"));
        assertTrue(LabelTemplateMatch.matches("Date of First Exposure Imput. Flag",
                "Date of First Exposure Imputation Flag"));
        assertTrue(LabelTemplateMatch.matches("Analysis Start Date Imput. Flag",
                "{Start Date Imputation Flag}"));
        assertFalse(LabelTemplateMatch.matches("Date of First Exposure Imp. Flag",
                "Date of First Exposure Imput. Flag"), "no other abbreviation");
        assertEquals("Imputation Flag", LabelTemplateMatch.normaliseImputation("Imput. Flag"));
    }


    @Test
    void theAccessorTheFunctionAndTheOperandAreWiredTogether()
    {
        MetadataAttribute attr = MetadataAttribute.fromFunction("label_template");
        assertNotNull(attr);
        assertEquals(LibraryTemplates.LABEL_TEMPLATE_KEY, attr.providerKey());
        assertTrue(attr.supports(MetadataLevel.LIBRARY));
        assertFalse(attr.supports(MetadataLevel.DATA));
        assertFalse(attr.supports(MetadataLevel.DEFINE));
        FunctionDescriptor matcher = FunctionRegistry.descriptor("matches_label_template");
        assertNotNull(matcher);
        assertEquals(List.of("label", "template"),
                matcher.parameters().stream().map(Parameter::name).toList());
        assertEquals(List.of(Primitive.STRING, Primitive.STRING),
                matcher.parameters().stream().map(Parameter::type).toList());
        assertTrue(BuiltinRegistry.isBuiltin("library_variable_label_template"),
                "D6 (b): the template is visible in Output_Variables");
        Expr forwarded = MetadataOperandMapping.forwardOperand("library_variable_label_template");
        assertEquals(CheckExpressionParser.parse("label_template(variable_name, \"LIBRARY\")"),
                forwarded, "the operand reads the accessor at LIBRARY");
        // and back: the classifier names the accessor's operand through this reverse mapping, so
        // a rule reading label_template stays a per-variable LIBRARY check. Stripping a var_
        // prefix the name does not have produced `library_variable_el_template` — unplaceable —
        // and every rewritten label rule executed with zero findings.
        assertEquals("library_variable_label_template", MetadataOperandMapping.reverseToOperand(
                CheckExpressionParser.parse("label_template(variable_name, \"LIBRARY\")")));
        assertEquals("library_variable_label_template", MetadataOperandMapping
                .reverseToOperand(CheckExpressionParser.parse("label_template(\"LIBRARY\")")));
        assertTrue(
                DatasetExpressionCache.isPure(
                        CheckExpressionParser.parse("matches_label_template(AELABEL, \"x\")")),
                "review L2: pure");
    }
}
