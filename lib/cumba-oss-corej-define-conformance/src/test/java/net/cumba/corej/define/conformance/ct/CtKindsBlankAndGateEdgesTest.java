package net.cumba.corej.define.conformance.ct;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.cumba.cdisc.define.DefineDomIo;
import net.cumba.corej.define.conformance.eval.DocumentContext;
import net.cumba.corej.define.conformance.eval.RuleEvaluator;
import net.cumba.corej.define.conformance.rule.ConformanceRule;
import net.cumba.corej.define.conformance.rule.RuleRepository;
import net.cumba.corej.define.conformance.tree.ElementNode;
import net.cumba.corej.define.conformance.tree.ElementNodeBuilder;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * The CT kinds' blank-value guards where {@code CtBlankValueEdgesTest} could not reach them: a
 * blank CodedValue that carries a term alias, one in an EXTENSIBLE codelist, a blank CodeList Name
 * before a provider that knows every name, a blank CodedValue in a codelist that holds a blank term
 * — and a hand-built rule that skipped the {@code Requires: ct} gate.
 *
 * <p>
 * ⚠ The answering fakes pin the EVALUATOR side of the provider SPI ("a blank key is never looked
 * up"), not what any shipped provider answers: no shipped provider is known to answer a blank key.
 * </p>
 */
class CtKindsBlankAndGateEdgesTest
{

    private static DocumentContext context(String aBody, @Nullable CtProvider aProvider)
    {
        String xml = """
                <ODM xmlns="http://www.cdisc.org/ns/odm/v1.3"
                     xmlns:def="http://www.cdisc.org/ns/def/v2.1">
                """ + aBody + """
                </ODM>
                """;
        try
        {
            ElementNode root = ElementNodeBuilder
                    .build(DefineDomIo.parse(new ByteArrayInputStream(xml.getBytes(UTF_8))));
            return new DocumentContext(root, "2.1", aProvider, null);
        }
        catch (Exception e)
        {
            throw new IllegalStateException("cannot parse test XML", e);
        }
    }


    private static ConformanceRule rule(String aElement, String aCheckBody)
    {
        return RuleRepository.parse("""
                Rule_Id: "PMDA-BLANK02"
                Sheet_Rule_Identifier: "BLANK02"
                Rule_Set: "PMDA"
                Element: "%s"
                Applicable_Versions: ["2.1"]
                Severity: "Error"
                Requires: "ct"
                Plain_Text_Rule: "Test rule."
                Message: "Offending value [${value}]."
                Check:
                """.formatted(aElement) + aCheckBody.indent(2), "test");
    }


    private static List<String> values(ConformanceRule aRule, DocumentContext aContext)
    {
        return new RuleEvaluator().evaluate(aRule, aContext).findings().stream()
                .map(f -> f.getMessage().replace("Offending value [", "").replace("].", ""))
                .toList();
    }


    @Test
    void aBlankCodedValueWithATermAliasIsNotACodeToTermMismatch()
    {
        // C16576 stands for F in Sex: the item with value M is the mismatch, the blank one is not
        assertEquals(List.of("M"), values(rule("EnumeratedItem", """
                kind: "term_matches_nci_code"
                """), context("""
                <CodeList OID="CL.SEX" Name="Sex">
                  <Alias Context="nci:ExtCodeID" Name="C66731"/>
                  <EnumeratedItem CodedValue=" ">
                    <Alias Context="nci:ExtCodeID" Name="C16576"/>
                  </EnumeratedItem>
                  <EnumeratedItem CodedValue="M">
                    <Alias Context="nci:ExtCodeID" Name="C16576"/>
                  </EnumeratedItem>
                </CodeList>
                """, new StubCtProvider())));
    }


    @Test
    void aBlankCodedValueInAnExtensibleCodelistIsNotAnUnmarkedExtension()
    {
        assertEquals(List.of("ug"), values(rule("EnumeratedItem", """
                kind: "extended_value_marking"
                mode: "required"
                """), context("""
                <CodeList OID="CL.UNIT" Name="Unit">
                  <Alias Context="nci:ExtCodeID" Name="C71620"/>
                  <EnumeratedItem CodedValue=" "/>
                  <EnumeratedItem CodedValue="ug"/>
                  <EnumeratedItem CodedValue="mg"/>
                </CodeList>
                """, new StubCtProvider())));
    }

    /** Knows a codelist by every name, and C1 with a blank term beside A. */
    private static final CtProvider EVERY_NAME = new CtProvider()
    {

        private final CtCodelist c1 = new CtCodelist("C1", false, Map.of(" ", "C9", "A", "C8"));

        @Override
        public Optional<CtCodelist> codelistByCCode(String aCCode)
        {
            return "C1".equals(aCCode) ? Optional.of(c1) : Optional.empty();
        }


        @Override
        public Optional<CtCodelist> codelistByName(String aName)
        {
            return Optional.of(c1);
        }


        @Override
        public boolean hasNameLookup()
        {
            return true;
        }
    };

    @Test
    void aBlankCodelistNameIsNotLookedUp()
    {
        assertEquals(List.of("Anything"), values(rule("CodeList", """
                kind: "nci_alias_required"
                level: "codelist"
                """), context("""
                <CodeList OID="CL.A" Name="Anything"/>
                <CodeList OID="CL.B" Name=" "/>
                """, EVERY_NAME)));
    }


    @Test
    void aBlankCodedValueIsNotLookedUpEvenWhereTheCodelistHoldsABlankTerm()
    {
        assertEquals(List.of("A"), values(rule("EnumeratedItem", """
                kind: "nci_alias_required"
                level: "term"
                """), context("""
                <CodeList OID="CL.C1" Name="One">
                  <Alias Context="nci:ExtCodeID" Name="C1"/>
                  <EnumeratedItem CodedValue=" "/>
                  <EnumeratedItem CodedValue="A"/>
                </CodeList>
                """, EVERY_NAME)));
    }


    /** A hand-built rule that skipped {@code Requires: ct} cannot run without a provider. */
    @Test
    void aCtKindWithoutAProviderFailsLoudly()
    {
        ConformanceRule gated = rule("EnumeratedItem", """
                kind: "term_in_ct_codelist"
                """);
        ConformanceRule ungated = new ConformanceRule(gated.ruleId(), gated.sheetRuleIdentifier(),
                gated.ruleSet(), gated.element(), gated.attribute(), gated.applicableVersions(),
                gated.sourceType(), gated.severity(), null, gated.plainTextRule(), gated.message(),
                gated.check());
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> new RuleEvaluator().evaluate(ungated, context("""
                        <CodeList OID="CL.SEX" Name="Sex">
                          <EnumeratedItem CodedValue="F"/>
                        </CodeList>
                        """, null)));
        assertEquals("CT-backed check evaluated without a CtProvider - the rule must declare"
                + " 'Requires: ct'", e.getMessage());
    }
}
