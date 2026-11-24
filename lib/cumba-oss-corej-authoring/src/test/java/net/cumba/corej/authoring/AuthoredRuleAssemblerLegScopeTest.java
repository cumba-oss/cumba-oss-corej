package net.cumba.corej.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.authoring.AuthoredRuleAssembler.StandardVersion;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.StandardRef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The leg {@code Scope}: one rule id, a {@code Scope} per package ({@code
 * PLAN-bugfix-corej-rule-per-domain-copies} section 3.11, Part B phase B0). The SDTM
 * {@code --REASND} pilot's shape: the SDTMIG 3.2 package leaves MH out, the 3.3 package keeps it.
 */
class AuthoredRuleAssemblerLegScopeTest
{

    /** Default scope AE, CM, MH; the SDTMIG 3.2 leg carries its own AE, CM. */
    static final String CHECK = """
            Core:
              Id: "CDISC-XX0002"
              Status: "Published"
              Version: "1"
            Description: "AESEV and AESER agree"
            Executability: "Fully Executable"
            Scope:
              Domains:
                Include:
                - "AE"
                - "CM"
                - "MH"
            Check:
              expression: 'AESEV == "MILD" and AESER == "Y"'
            Outcome:
              Message: "a mild serious event"
            Standards:
            - Organization: "CDISC"
              Standards:
              - Name: "SDTMIG"
                Version: "3.2"
                Scope:
                  Domains:
                    Include:
                    - "AE"
                    - "CM"
                References:
                - Origin: "SDTM and SDTMIG Conformance Rules"
                  Rule_Identifier:
                    Id: "XX0002"
                    Version: "1"
                  Version: "2.0"
              - Name: "SDTMIG"
                Version: "3.3"
                References:
                - Origin: "SDTM and SDTMIG Conformance Rules"
                  Rule_Identifier:
                    Id: "XX0002"
                    Version: "1"
                  Version: "2.0"
            """;

    static final List<StandardRef> STANDARDS = List
            .of(new StandardRef("sdtmig-3-3", StandardRef.Role.PRIMARY));

    private static final StandardVersion V32 = new StandardVersion("SDTMIG", "3.2");

    private static final StandardVersion V33 = new StandardVersion("SDTMIG", "3.3");

    private static JsonNode check(String aText) throws Exception
    {
        return AuthoredRuleAssembler.readYamlTree(aText);
    }


    private static List<String> includes(JsonNode aRuleNode)
    {
        List<String> out = new ArrayList<>();
        aRuleNode.at("/Scope/Domains/Include").forEach(n -> out.add(n.asText()));
        return out;
    }


    @Test
    void eachPackageCarriesItsLegsScope() throws Exception
    {
        JsonNode check = check(CHECK);
        assertEquals(List.of("AE", "CM"),
                includes(AuthoredRuleAssembler.rebuildRule(check, null, "SDTMIG", "3.2")),
                "the 3.2 package carries the leg's own Scope: MH is out");
        assertEquals(List.of("AE", "CM", "MH"),
                includes(AuthoredRuleAssembler.rebuildRule(check, null, "SDTMIG", "3.3")),
                "the 3.3 leg has no Scope of its own: the rule's, MH in");
    }


    @Test
    void theLegScopeNeverReachesAuthorities() throws Exception
    {
        JsonNode check = check(CHECK);
        JsonNode v32 = AuthoredRuleAssembler.rebuildRule(check, null, "SDTMIG", "3.2");
        JsonNode v33 = AuthoredRuleAssembler.rebuildRule(check, null, "SDTMIG", "3.3");
        for (JsonNode node : List.of(v32, v33))
        {
            assertTrue(node.at("/Authorities/0/Standards/0/Scope").isMissingNode(), node::toString);
            assertEquals("3.2", node.at("/Authorities/0/Standards/0/Version").asText());
        }
        assertEquals(v32.get("Authorities"), v33.get("Authorities"),
                "the Authorities do not depend on the package");
        assertTrue(AuthoredRuleAssembler.buildAuthorities(check.get("Standards"), null)
                .findValues("Scope").isEmpty());
    }


    @Test
    void thePackageViewOfAssembleLoadsTheLegsScope()
    {
        AssembledRule v32 = AuthoredRuleAssembler.assemble(CHECK, null, STANDARDS, V32);
        AssembledRule v33 = AuthoredRuleAssembler.assemble(CHECK, null, STANDARDS, V33);
        assertEquals(List.of(), v32.diagnostics());
        assertEquals(List.of(), v33.diagnostics());
        Rule r32 = v32.rule();
        Rule r33 = v33.rule();
        assertNotNull(r32);
        assertNotNull(r33);
        assertEquals(List.of("AE", "CM"), r32.getScope().getDomains().getInclude());
        assertEquals(List.of("AE", "CM", "MH"), r33.getScope().getDomains().getInclude());
        assertEquals(List.of("AE", "CM"), includes(v32.packagedNode()));
        assertEquals(List.of("AE", "CM"), includes(v32.canonicalNode()));
    }


    @Test
    void theRulesOwnViewKeepsTheDefaultScopeAndRaisesNothing() throws Exception
    {
        AssembledRule own = AuthoredRuleAssembler.assemble(CHECK, null, STANDARDS);
        assertEquals(List.of(), own.diagnostics());
        assertEquals(List.of("AE", "CM", "MH"), includes(own.canonicalNode()));
        // a package the rule is no member of (a scenario may declare one) is the rule's own view
        AssembledRule other = AuthoredRuleAssembler.assemble(CHECK, null, STANDARDS,
                new StandardVersion("SDTMIG", "3.4"));
        assertEquals(own.canonicalNode(), other.canonicalNode());
        assertTrue(AuthoredRuleAssembler.hasLegScope(check(CHECK)));
        assertFalse(AuthoredRuleAssembler.hasLegScope(check(AuthoredRuleAssemblerTest.CHECK)));
    }


    @Test
    void thePackageBlindRebuildRefusesALegScopedRule() throws Exception
    {
        JsonNode check = check(CHECK);
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> AuthoredRuleAssembler.rebuildRule(check, null));
        assertTrue(e.getMessage().contains("carries its own Scope"), e.getMessage());
        assertTrue(e.getMessage().contains("CDISC-XX0002"), e.getMessage());
        // a rule without a leg Scope is unaffected, and its package view equals the blind one
        JsonNode plain = check(AuthoredRuleAssemblerTest.CHECK);
        assertEquals(AuthoredRuleAssembler.rebuildRule(plain, null),
                AuthoredRuleAssembler.rebuildRule(plain, null, "SDTMIG", "3.4"));
    }


    @Test
    void scopeOfAnswersPerPackageAndRefusesANonMember() throws Exception
    {
        JsonNode check = check(CHECK);
        assertEquals(check.at("/Standards/0/Standards/0/Scope"),
                AuthoredRuleAssembler.scopeOf(check, "SDTMIG", "3.2"));
        assertEquals(check.get("Scope"), AuthoredRuleAssembler.scopeOf(check, "SDTMIG", "3.3"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> AuthoredRuleAssembler.scopeOf(check, "SDTMIG", "3.4"));
        assertTrue(e.getMessage().contains("(SDTMIG, 3.4)"), e.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> AuthoredRuleAssembler.rebuildRule(check, null, "SENDIG", "3.1"));
    }


    @Test
    void aRuleWithoutADefaultScopeTakesTheLegsAndLosesItElsewhere() throws Exception
    {
        String noDefault = CHECK.replace("""
                Scope:
                  Domains:
                    Include:
                    - "AE"
                    - "CM"
                    - "MH"
                Check:""", "Check:");
        assertFalse(noDefault.equals(CHECK), "the mutation must land");
        JsonNode check = check(noDefault);
        assertEquals(List.of("AE", "CM"),
                includes(AuthoredRuleAssembler.rebuildRule(check, null, "SDTMIG", "3.2")));
        assertNull(AuthoredRuleAssembler.rebuildRule(check, null, "SDTMIG", "3.3").get("Scope"));
        assertNull(AuthoredRuleAssembler.scopeOf(check, "SDTMIG", "3.3"));
    }


    /**
     * {@link #CHECK} with the SDTMIG 3.2 leg's {@code Scope} replaced by {@code aValue} (the text
     * after {@code Scope:}). The leg's Scope sits four columns in (explicit strings: a text block's
     * indentation is relative and the formatter re-indents it).
     */
    private static String legScope(String aValue)
    {
        String out = CHECK.replace(
                "    Scope:\n      Domains:\n        Include:\n        - \"AE\"\n"
                        + "        - \"CM\"\n    References:",
                "    Scope:" + aValue + "\n    References:");
        assertFalse(out.equals(CHECK), "the mutation must land");
        return out;
    }


    /** A scalar, a sequence, a number: any value but a mapping or nothing is a shape error. */
    @ParameterizedTest
    @ValueSource(strings =
    {
            " \"AE\"", " []", " 0"
    })
    void aLegScopeThatIsNoMappingIsAShapeError(String aValue) throws Exception
    {
        String bad = legScope(aValue);
        AssembledRule r = AuthoredRuleAssembler.assemble(bad, null, STANDARDS);
        assertNull(r.canonicalNode());
        RuleDiagnostic d = r.errors().getFirst();
        assertEquals(AuthoredRuleAssembler.STANDARDS_SHAPE, d.code());
        assertEquals("/Standards/0/Standards/0/Scope", String.valueOf(d.path()));
        assertTrue(d.message().contains("must be a mapping"), d.message());
        assertNotNull(d.range());
        JsonNode node = check(bad);
        assertThrows(IllegalStateException.class,
                () -> AuthoredRuleAssembler.rebuildRule(node, null, "SDTMIG", "3.3"));
    }


    /**
     * A leg {@code Scope} written without a value — the empty leaf a template-born rule keeps until
     * it is filled or stripped — is absent, as every other empty template field (RV-SYNC3 item 5,
     * FX-TPL): no shape error, no leg Scope, every package carries the rule's {@code Scope}.
     */
    @ParameterizedTest
    @ValueSource(strings =
    {
            "", " ~", " null"
    })
    void anEmptyLegScopeIsAbsent(String aValue) throws Exception
    {
        String empty = legScope(aValue);
        JsonNode check = check(empty);
        assertTrue(check.at("/Standards/0/Standards/0").has("Scope"), "the key is written");
        assertFalse(AuthoredRuleAssembler.hasLegScope(check));
        AssembledRule own = AuthoredRuleAssembler.assemble(empty, null, STANDARDS);
        assertEquals(List.of(), own.diagnostics());
        assertNotNull(own.rule());
        AssembledRule v32 = AuthoredRuleAssembler.assemble(empty, null, STANDARDS, V32);
        assertEquals(List.of(), v32.diagnostics());
        Rule r32 = v32.rule();
        assertNotNull(r32);
        assertEquals(List.of("AE", "CM", "MH"), r32.getScope().getDomains().getInclude());
        assertEquals(check.get("Scope"), AuthoredRuleAssembler.scopeOf(check, "SDTMIG", "3.2"));
        // the package-blind form accepts it (there is no leg Scope), and every package's node is it
        ObjectNode blind = AuthoredRuleAssembler.rebuildRule(check, null);
        assertEquals(blind, AuthoredRuleAssembler.rebuildRule(check, null, "SDTMIG", "3.2"));
        assertEquals(blind, AuthoredRuleAssembler.rebuildRule(check, null, "SDTMIG", "3.3"));
        assertFalse(blind.at("/Authorities/0/Standards/0").has("Scope"),
                "never an Authorities field");
    }


    @Test
    void anEmptyLegScopeAgreesWithAnEntryWithoutOne()
    {
        // both entries name SDTMIG 3.3 and both carry the rule's Scope: the empty one replaces
        // nothing
        String twice = CHECK + """
                - Organization: "FDA"
                  Standards:
                  - Name: "SDTMIG"
                    Version: "3.3"
                    Scope:
                """;
        AssembledRule r = AuthoredRuleAssembler.assemble(twice, null, STANDARDS);
        assertEquals(List.of(), r.diagnostics());
    }


    @Test
    void twoEntriesNamingOnePackageMustAgreeOnItsScope() throws Exception
    {
        // FDA binds SDTMIG 3.2 too, without a leg Scope: its effective Scope is the rule's (with
        // MH), the CDISC entry's is AE, CM — one package cannot carry both
        String fdaEntry = """
                - Organization: "FDA"
                  Standards:
                  - Name: "SDTMIG"
                    Version: "%s"
                """;
        String conflicting = CHECK + fdaEntry.formatted("3.2");
        AssembledRule r = AuthoredRuleAssembler.assemble(conflicting, null, STANDARDS);
        RuleDiagnostic d = r.errors().getFirst();
        assertEquals(AuthoredRuleAssembler.STANDARDS_SHAPE, d.code());
        assertEquals("/Standards/1/Standards/0", String.valueOf(d.path()));
        assertTrue(d.message().contains("(SDTMIG, 3.2)")
                && d.message().contains("one package carries one Scope"), d.message());
        assertThrows(IllegalStateException.class,
                () -> AuthoredRuleAssembler.rebuildRule(check(conflicting), null, "SDTMIG", "3.3"));
        // the same package twice with the same effective Scope is fine
        AssembledRule agreeing = AuthoredRuleAssembler.assemble(CHECK + fdaEntry.formatted("3.3"),
                null, STANDARDS);
        assertEquals(List.of(), agreeing.diagnostics());
    }


    @Test
    void aTigLegScopeIsItsLegPackages() throws Exception
    {
        String tig = CHECK.replace("""
                  - Name: "SDTMIG"
                    Version: "3.2"
                """, """
                  - Name: "TIG"
                    Substandard: "SDTM"
                    Version: "1.0"
                """);
        assertFalse(tig.equals(CHECK), "the mutation must land");
        JsonNode check = check(tig);
        assertEquals(check.at("/Standards/0/Standards/0/Scope"),
                AuthoredRuleAssembler.scopeOf(check, "TIG-SDTM", "1.0"));
        assertEquals(List.of("AE", "CM"),
                includes(AuthoredRuleAssembler.rebuildRule(check, null, "TIG-SDTM", "1.0")));
    }


    @Test
    void aLegScopeTheLoaderRefusesIsADiagnosticAtTheLeg()
    {
        // the rule's own view loads cleanly; only the 3.2 package would refuse the misspelt key —
        // the editor must say so, as the corpus gate refuses that package
        String misspelt = CHECK.replace("    Scope:\n      Domains:\n",
                "    Scope:\n      Domainz:\n");
        assertFalse(misspelt.equals(CHECK), "the mutation must land");
        AssembledRule own = AuthoredRuleAssembler.assemble(misspelt, null, STANDARDS);
        assertNotNull(own.rule());
        assertNull(own.rule().getLoadError(), "the rule's own view is clean");
        RuleDiagnostic d = own.errors().getFirst();
        assertEquals(LoadErrorDiagnostics.LOAD_ERROR, d.code());
        assertEquals("/Standards/0/Standards/0/Scope", String.valueOf(d.path()));
        assertTrue(d.message().contains("Domainz"), d.message());
        assertNotNull(d.range());
        // the package view reports it on the rule itself, once
        AssembledRule v32 = AuthoredRuleAssembler.assemble(misspelt, null, STANDARDS, V32);
        assertEquals(1, v32.errors().size(), v32.diagnostics().toString());
        assertTrue(v32.errors().getFirst().message().contains("Domainz"));
    }
}
