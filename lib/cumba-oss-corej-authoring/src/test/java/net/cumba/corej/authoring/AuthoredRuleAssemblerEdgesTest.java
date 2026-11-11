package net.cumba.corej.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import java.util.List;
import net.cumba.corej.authoring.AuthoredRuleAssembler.ShapeProblem;
import net.cumba.corej.authoring.RuleDiagnostic.TextRange;
import net.cumba.corej.authoring.RuleDiagnostic.YamlPath;
import net.cumba.corej.core.expr.ExpressionException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@link AuthoredRuleAssembler}'s edges beyond {@code AuthoredRuleAssemblerTest}: the load-failure
 * diagnostic's path, range and message for every reference-chain and cause shape, the docs
 * sidecar's missing {@code Core}, each {@code Standards} shape refusal, the Sensitivity gate and
 * the join / package writers.
 */
class AuthoredRuleAssemblerEdgesTest
{

    private static final String ID = "CDISC-XX0001";

    private static final String PACKAGED = """
            Core:
              Id: "CDISC-XX0001"
            Bindings:
            - name: "$a"
              expression: 'max(AESEQ)'
            - name: "$b"
              expression: 'x'
            - name: "$c"
              expression: 'min(AESEQ)'
            Check:
              expression: 'AESEQ > 0'
            """;

    private static final YamlLocations LOCATIONS = YamlLocations.index(PACKAGED);

    /**
     * A bind failure whose reference chain is {@code aChain}: a {@code String} is a field name, an
     * {@code Integer} an index, {@code null} a reference naming neither.
     */
    private static JsonMappingException bindFailure(@Nullable Throwable aCause, Object... aChain)
    {
        JsonMappingException e = JsonMappingException.from((JsonParser) null, "bind failed",
                aCause);
        for (int i = aChain.length - 1; i >= 0; i--)
        {
            Object r = aChain[i];
            e.prependPath(r == null ? new JsonMappingException.Reference(null)
                    : r instanceof Integer n ? new JsonMappingException.Reference(null, n)
                            : new JsonMappingException.Reference(null, (String) r));
        }
        return e;
    }


    private static void assertDiagnostic(String aCode, String aMessage, @Nullable String aPath,
            @Nullable TextRange aRange, RuleDiagnostic aActual)
    {
        assertEquals(aCode, aActual.code(), aActual.toString());
        assertEquals(RuleDiagnostic.Severity.ERROR, aActual.severity());
        assertEquals("the packaged rule could not be loaded: " + aMessage, aActual.message());
        assertEquals(aPath, aActual.path() == null ? null : aActual.path().toString());
        assertEquals(aRange, aActual.range());
    }


    /** The chain reaches the expression itself: the position maps into that value. */
    @Test
    void anExpressionErrorAtOffsetZeroIsLocatedOnItsFirstCharacter()
    {
        RuleDiagnostic d = AuthoredRuleAssembler
                .loadFailure(bindFailure(new ExpressionException("bad", 0), "rules", ID, null,
                        "Bindings", 0, "expression"), ID, LOCATIONS);
        assertDiagnostic(AuthoredRuleAssembler.EXPRESSION_SYNTAX, "bad (at position 0)",
                "/Bindings/0/expression", TextRange.at(5, 16, 1), d);
    }


    /** The chain stops at the element: its {@code expression} child is the leaf. */
    @Test
    void anExpressionErrorUnderAnElementIsLocatedInItsExpression()
    {
        RuleDiagnostic d = AuthoredRuleAssembler.loadFailure(
                bindFailure(new ExpressionException("bad", 1), "rules", ID, "Bindings", 2), ID,
                LOCATIONS);
        assertDiagnostic(AuthoredRuleAssembler.EXPRESSION_SYNTAX, "bad (at position 1)",
                "/Bindings/2", TextRange.at(9, 17, 1), d);
    }


    @Test
    void thePathStartsAfterTheRulesKeyAndOnlyWhenSomethingFollowsIt()
    {
        JsonMappingException atField = bindFailure(null, ID, "Check");
        assertDiagnostic("PACKAGE_LOAD", atField.getMessage(), "/Check", TextRange.at(10, 1, 5),
                AuthoredRuleAssembler.loadFailure(atField, ID, LOCATIONS));
        JsonMappingException atRule = bindFailure(null, "rules", ID);
        assertDiagnostic("PACKAGE_LOAD", atRule.getMessage(), null, null,
                AuthoredRuleAssembler.loadFailure(atRule, ID, LOCATIONS));
        JsonMappingException elsewhere = bindFailure(null, "rules", "CDISC-XX0002", "Check");
        assertDiagnostic("PACKAGE_LOAD", elsewhere.getMessage(), null, null,
                AuthoredRuleAssembler.loadFailure(elsewhere, ID, LOCATIONS));
    }


    /** The root cause's message is used when it has one, the failure's own otherwise. */
    @Test
    void theMessageIsTheRootCausesWhenItHasOne()
    {
        JsonMappingException silent = bindFailure(new IllegalArgumentException((String) null),
                "rules", ID, "Check");
        assertDiagnostic("PACKAGE_LOAD", silent.getMessage(), "/Check", TextRange.at(10, 1, 5),
                AuthoredRuleAssembler.loadFailure(silent, ID, LOCATIONS));
        JsonMappingException worded = bindFailure(new IllegalArgumentException("the cause"),
                "rules", ID, "Check");
        assertDiagnostic("PACKAGE_LOAD", "the cause", "/Check", TextRange.at(10, 1, 5),
                AuthoredRuleAssembler.loadFailure(worded, ID, LOCATIONS));
        assertDiagnostic("PACKAGE_LOAD", "plain", null, null, AuthoredRuleAssembler
                .loadFailure(new IllegalStateException("plain"), ID, LOCATIONS));
    }


    @Test
    void aDocsSidecarWithoutCoreSaysItIsMissing()
    {
        String doc = AuthoredRuleAssemblerTest.DOC.replace("Core: \"CDISC-XX0001\"\n", "");
        RuleDiagnostic missing = AuthoredRuleAssembler
                .assemble(AuthoredRuleAssemblerTest.CHECK, doc, AuthoredRuleAssemblerTest.STANDARDS)
                .errors().getFirst();
        assertEquals(AuthoredRuleAssembler.DOC_CORE_MISMATCH, missing.code());
        assertEquals(
                "the docs sidecar's Core is missing, not this rule's CDISC-XX0001"
                        + " — the corpus joins a sidecar to the rule its Core names",
                missing.message());
        assertNull(missing.range());
        RuleDiagnostic other = AuthoredRuleAssembler.assemble(AuthoredRuleAssemblerTest.CHECK,
                AuthoredRuleAssemblerTest.DOC.replace("CDISC-XX0001", "CDISC-XX0002"),
                AuthoredRuleAssemblerTest.STANDARDS).errors().getFirst();
        assertEquals(
                "the docs sidecar's Core is \"CDISC-XX0002\", not this rule's CDISC-XX0001"
                        + " — the corpus joins a sidecar to the rule its Core names",
                other.message());
    }


    private static @Nullable ShapeProblem shape(String aYaml) throws Exception
    {
        return AuthoredRuleAssembler
                .standardsShapeProblem(AuthoredRuleAssembler.readYamlTree(aYaml));
    }


    @Test
    void everyStandardsShapeRefusalNamesItsNode() throws Exception
    {
        assertEquals(new ShapeProblem(YamlPath.of("Standards"),
                "Standards must be a sequence of authorities"), shape("Standards: x\n"));
        assertEquals(
                new ShapeProblem(YamlPath.of("Standards/0"),
                        "Standards[0].Standards must be a sequence of standards"),
                shape("Standards:\n- Organization: CDISC\n"));
        assertEquals(
                new ShapeProblem(YamlPath.of("Standards/0/Standards"),
                        "Standards[0].Standards must be a sequence of standards"),
                shape("Standards:\n- Organization: CDISC\n  Standards: x\n"));
        assertEquals(
                new ShapeProblem(YamlPath.of("Standards/0/Standards/0/References"),
                        "Standards[0].Standards[0].References must be a sequence"),
                shape("Standards:\n- Organization: CDISC\n  Standards:\n  - Name: S\n"
                        + "    References: x\n"));
    }


    /** The rebuild runs the Sensitivity gate; the gate judges the rule with its Bindings. */
    @Test
    void theSensitivityGateRunsOnTheMaterialisedRule() throws Exception
    {
        JsonNode noCheck = AuthoredRuleAssembler.readYamlTree(AuthoredRuleAssemblerTest.CHECK
                .replace("Check:\n  expression: 'AESEV == \"MILD\" and AESER == \"Y\"'\n", ""));
        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> AuthoredRuleAssembler.rebuildRule(noCheck, null));
        assertEquals("Rule CDISC-XX0001: Sensitivity is absent and cannot be derived (no Check"
                + " leaves to classify) — author it explicitly", refused.getMessage());
        // $x is a constant: once the binding is materialised the Check reads nothing; unbound,
        // $x would read as an unresolved per-record operation
        JsonNode constant = AuthoredRuleAssembler.readYamlTree("""
                Core:
                  Id: "CDISC-XX0005"
                Bindings:
                - name: "$x"
                  expression: '1'
                Check:
                  expression: '$x == 1'
                """);
        assertEquals("Rule CDISC-XX0005: Sensitivity is absent and cannot be derived (the Check"
                + " reads no column and uses no operation — nothing to attach a sensitivity to;"
                + " the field must be authored) — author it explicitly",
                assertThrows(IllegalStateException.class,
                        () -> AuthoredRuleAssembler.requireDerivableSensitivity(constant))
                                .getMessage());
    }


    /**
     * Every reference gets the citations filed under its own key; a standard's other fields are
     * kept and one without references gets an empty list.
     */
    @Test
    void theJoinFilesEachCitationUnderItsOwnReference() throws Exception
    {
        ObjectMapper json = new ObjectMapper();
        JsonNode standards = AuthoredRuleAssembler.readYamlTree("""
                - Organization: "CDISC"
                  Standards:
                  - Name: "SDTMIG"
                    Version: "3.4"
                    References:
                    - Rule_Identifier: {Id: "A1"}
                    - Rule_Identifier: {Id: "A2"}
                  - Name: "SDTMIG"
                    Version: "3.3"
                """);
        JsonNode citations = json.readTree("{\"CDISC|SDTMIG|3.4||A2|\": [{\"Section\": \"6\"}]}");
        assertEquals(json.readTree("""
                [{"Organization": "CDISC", "Standards": [
                  {"Name": "SDTMIG", "Version": "3.4", "References": [
                    {"Rule_Identifier": {"Id": "A1"}},
                    {"Rule_Identifier": {"Id": "A2"}, "Citations": [{"Section": "6"}]}]},
                  {"Name": "SDTMIG", "Version": "3.3", "References": []}]}]
                """), AuthoredRuleAssembler.buildAuthorities(standards, citations));
        assertEquals(json.createArrayNode(), AuthoredRuleAssembler.buildAuthorities(null, null));
        assertEquals(json.createArrayNode(),
                AuthoredRuleAssembler.buildAuthorities(TextNode.valueOf("x"), null));
        // no Standards block: no pairs, no references
        JsonNode bare = json.readTree("{\"Core\": {\"Id\": \"X\"}}");
        assertEquals(List.of(), AuthoredRuleAssembler.standardsOf(bare));
        assertEquals(List.of(), AuthoredRuleAssembler.walkReferences(null));
        assertEquals(List.of(), CorpusIndex.referencesOf(bare));
    }


    @Test
    void aPackageDeclaresItsStandardsOnlyWhenItHasSome() throws Exception
    {
        ObjectMapper json = new ObjectMapper();
        JsonNode rule = json.readTree("{\"Core\": {\"Id\": \"X\"}}");
        JsonNode none = json.readTree(AuthoredRuleAssembler.packageJson(rule, "X", List.of()));
        assertFalse(none.has("standards"), none.toString());
        assertEquals(rule, none.path("rules").get("X"));
        JsonNode some = json.readTree(
                AuthoredRuleAssembler.packageJson(rule, "X", AuthoredRuleAssemblerTest.STANDARDS));
        assertEquals(1, some.get("standards").size(), some.toString());
        assertEquals("sdtmig-3-4", some.get("standards").get(0).get("id").asText());
        List<String> names = new java.util.ArrayList<>();
        some.fieldNames().forEachRemaining(names::add);
        assertEquals(List.of("standards", "rules"), names);
    }


    /**
     * {@code PLAN-engine-tig-standard-runs} TX-D7 / PN-C11 (X-20): a TIG binding names its leg's
     * package {@code (TIG-<LEG>, version)} — never the all-legs {@code (TIG, version)} — so a TIG
     * rule {@code belongs} to its leg's package only; a TIG binding naming no leg, or an unknown
     * one, has no package and is listed as incomplete (TX-G6). Red before P3: the pair was
     * {@code (TIG, 1.0)} for every leg and a leg-less binding was a complete entry.
     */
    @Test
    void aTigBindingNamesItsLegsPackage_andALeglessOneIsIncomplete() throws Exception
    {
        JsonNode check = AuthoredRuleAssembler.readYamlTree("""
                Core:
                  Id: "DRAFT-900099"
                Check:
                  expression: 'AESEQ > 0'
                Standards:
                - Organization: "CDISC"
                  Standards:
                  - Name: "SDTMIG"
                    Version: "3.4"
                  - Name: "TIG"
                    Substandard: "SDTM"
                    Version: "1.0"
                  - Name: "tig"
                    Substandard: "ADaM"
                    Version: "1.0"
                  - Name: "TIG"
                    Version: "1.0"
                  - Name: "TIG"
                    Substandard: "XYZ"
                    Version: "1.0"
                """);
        assertEquals(
                List.of(new AuthoredRuleAssembler.StandardVersion("SDTMIG", "3.4"),
                        new AuthoredRuleAssembler.StandardVersion("TIG-SDTM", "1.0"),
                        new AuthoredRuleAssembler.StandardVersion("TIG-ADAM", "1.0")),
                AuthoredRuleAssembler.standardsOf(check));
        assertTrue(AuthoredRuleAssembler.belongs(check, "TIG-SDTM", "1.0"));
        assertTrue(AuthoredRuleAssembler.belongs(check, "TIG-ADAM", "1.0"));
        assertFalse(AuthoredRuleAssembler.belongs(check, "TIG-SEND", "1.0"), "another leg");
        assertFalse(AuthoredRuleAssembler.belongs(check, "TIG", "1.0"), "no all-legs package");
        assertEquals(
                List.of(new AuthoredRuleAssembler.IncompleteStandard(0, 3, "TIG", "1.0"),
                        new AuthoredRuleAssembler.IncompleteStandard(0, 4, "TIG", "1.0")),
                AuthoredRuleAssembler.incompleteStandards(check),
                "a TIG binding without a known leg has no package");
    }


    /**
     * EL2 (catalog G-4, ruling R2): {@code standardsOf} stays total and drops a half-specified
     * {@code Standards} entry; {@code incompleteStandards} lists every entry it dropped, so the
     * corpus packaging can refuse what the editor must tolerate.
     */
    @Test
    void incompleteStandardsListsEveryEntryStandardsOfDrops() throws Exception
    {
        JsonNode check = AuthoredRuleAssembler.readYamlTree("""
                Core:
                  Id: "CDISC-XX0001"
                Check:
                  expression: 'AESEQ > 0'
                Standards:
                - Organization: "CDISC"
                  Standards:
                  - Name: "SDTMIG"
                    Version: "3.4"
                  - Name: "SDTMIG"
                  - Version: "3.3"
                - Organization: "FDA"
                  Standards:
                  - References: []
                  - Name: "SENDIG"
                    Version: "3.1"
                """);
        assertEquals(
                List.of(new AuthoredRuleAssembler.StandardVersion("SDTMIG", "3.4"),
                        new AuthoredRuleAssembler.StandardVersion("SENDIG", "3.1")),
                AuthoredRuleAssembler.standardsOf(check), "standardsOf still drops them");
        assertEquals(
                List.of(new AuthoredRuleAssembler.IncompleteStandard(0, 1, "SDTMIG", null),
                        new AuthoredRuleAssembler.IncompleteStandard(0, 2, null, "3.3"),
                        new AuthoredRuleAssembler.IncompleteStandard(1, 0, null, null)),
                AuthoredRuleAssembler.incompleteStandards(check));
    }


    @Test
    void incompleteStandardsIsEmptyForACompleteOrAbsentBlock() throws Exception
    {
        JsonNode complete = AuthoredRuleAssembler.readYamlTree("""
                Core:
                  Id: "CDISC-XX0001"
                Standards:
                - Organization: "CDISC"
                  Standards:
                  - Name: "SDTMIG"
                    Version: "3.4"
                """);
        assertEquals(List.of(), AuthoredRuleAssembler.incompleteStandards(complete));
        JsonNode none = AuthoredRuleAssembler.readYamlTree("""
                Core:
                  Id: "CDISC-XX0001"
                """);
        assertEquals(List.of(), AuthoredRuleAssembler.incompleteStandards(none));
    }
}
