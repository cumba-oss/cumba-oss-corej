package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.DatasetIdentity;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.ruletest.cdt.ruletest.RunEnvironment.StoreAvailability;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.Outcome;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.ScenarioRunResult;
import net.cumba.datatable.view.OverlayDataTable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-bugfix-split-member-row-identity} SRI-T5: the {@code .cdt} scope gate makes the
 * product's call — the Domains axis on {@code DatasetIdentity.scopeBase(table, resolver)} and the
 * {@code Scope.Scenarios} axis on {@code cdiscDomainOf(table, resolver)}, on the resolver with the
 * scenario's Define declarations ({@code #define-xml} included), as {@code DatasetRuleResolver}
 * judges a study's member. Before, the gate read no Define: a {@code DOMAIN}-less {@code FACE} its
 * sidecar declares {@code FA} was <i>"not in Include [FA]"</i> in the harness and in scope in the
 * product. And the define axis is judged first (SRI-D6): an unreadable sidecar fails every verdict.
 */
class ScenarioScopeGateDeclaredDomainTest
{

    private static final StoreAvailability NO_STORE = StoreAvailability.unavailable("no store",
            "no CDISC metadata store in this test", false);

    private static final String FACE = """
            dataset FACE label="Findings About - CE"
            col STUDYID type=Char
            col USUBJID type=Char
            col FASEQ type=Num
            col FATESTCD type=Char
            ---
            S1 | S1-01 | 1 | SEV
            ---
            """;

    private static String define(String aMember, String aDomain)
    {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <ODM ODMVersion="1.3.2" FileType="Snapshot" FileOID="DEF.SRI"
                     CreationDateTime="2026-11-23T00:00:00">
                  <Study OID="S1">
                    <MetaDataVersion OID="MDV.1" Name="SRI" DefineVersion="2.1.0">
                      <ItemGroupDef OID="IG.%1$s" Name="%1$s" Domain="%2$s" Repeating="Yes"
                                    Purpose="Tabulation" SASDatasetName="%1$s">
                        <ItemRef ItemOID="IT.STUDYID" OrderNumber="1" Mandatory="Yes"/>
                      </ItemGroupDef>
                      <ItemDef OID="IT.STUDYID" Name="STUDYID" DataType="text" Length="20"/>
                    </MetaDataVersion>
                  </Study>
                </ODM>
                """.formatted(aMember, aDomain);
    }


    private static Rule rule(String aScope) throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString("""
                {"rules":{"COREJ-XX0066":{"Core":{"Id":"COREJ-XX0066","Status":"Published",
                "Version":"1"},"Executability":"Fully Executable",
                "Scope":%s,
                "Check":{"expression":"not empty(USUBJID)"},
                "Outcome":{"Message":"probe"}}}}
                """.formatted(aScope)).getRules().get("COREJ-XX0066");
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private static ScenarioRunResult run(Path aDir, Rule aRule, String aTest, String aData)
        throws IOException
    {
        RunEnvironment env = new RunEnvironment(NO_STORE, null, SidecarResolver.rootedAt(aDir));
        return ScenarioRunner.runText(aRule, "#!RuleTest\n" + aTest + aData, aDir.resolve("s.cdt"),
                env, null);
    }


    @Test
    void aDomainlessMemberTheSidecarDeclaresIsScopedUnderItsDeclaredDomain(@TempDir Path aDir)
        throws IOException
    {
        Files.writeString(aDir.resolve("define.xml"), define("FACE", "FA"), StandardCharsets.UTF_8);
        ScenarioRunResult r = run(aDir, rule("{\"Domains\":{\"Include\":[\"FA\"]}}"),
                "#test COREJ-XX0066 expect=violation domain=FACE\n#expectViolationCount 1\n"
                        + "#define-xml define.xml\n",
                FACE);
        // red before the fix: FAIL SCOPE "FACE not in Include [FA]"
        assertEquals(Outcome.PASS, r.outcome(), r.code() + " " + r.detail());
        assertTrue(r.scopeGate().inScope());
    }


    /**
     * SRI-T5's class case (RV-P64T2b MED-2): the class the gate judges is placed on the declared
     * resolver too — the sidecar's {@code Domain="FA"} makes the {@code DOMAIN}-less {@code FACE} a
     * FINDINGS ABOUT dataset (the built-in map's FA row), as {@code DatasetRuleResolver} places the
     * study's member, so a rule excluding that class skips it. On the scenario's own resolver the
     * ladder reads the name {@code FACE}, which no tier places (the member carries no
     * {@code FA}-prefixed column for the sniffer), and an undetermined class is admitted by a
     * {@code Classes.Exclude} rule (and by a non-ADaM {@code Include}, which is why P0 SRI-M5 found
     * no red on an Include case). Red under planted control (e):
     * {@code datasetClass(…, aScenario.resolver())} — the rule runs on the declared member.
     */
    @Test
    void theClassAxisPlacesADeclaredMemberUnderItsDeclaredDomainsClass(@TempDir Path aDir)
        throws IOException
    {
        Files.writeString(aDir.resolve("define.xml"), define("FACE", "FA"), StandardCharsets.UTF_8);
        String bare = """
                dataset FACE label="Findings About - CE"
                col STUDYID type=Char
                col USUBJID type=Char
                ---
                S1 | S1-01
                ---
                """;
        Rule excluding = rule("{\"Classes\":{\"Exclude\":[\"FINDINGS ABOUT\"]}}");
        ScenarioRunResult declared = run(aDir, excluding,
                "#test COREJ-XX0066 expect=skipped domain=FACE\n#define-xml define.xml\n", bare);
        assertEquals(Outcome.PASS, declared.outcome(), declared.code() + " " + declared.detail());
        assertTrue(!declared.scopeGate().inScope(), String.valueOf(declared.scopeGate()));
        assertTrue(String.valueOf(declared.scopeGate().mismatch()).contains("FINDINGS ABOUT"),
                String.valueOf(declared.scopeGate()));
        // control: without the declaration nothing places FACE; the undetermined class runs
        ScenarioRunResult undeclared = run(aDir, excluding,
                "#test COREJ-XX0066 expect=violation domain=FACE\n#expectViolationCount 1\n", bare);
        assertEquals(Outcome.PASS, undeclared.outcome(),
                undeclared.code() + " " + undeclared.detail());
        // pinned: the declared member is in scope of a rule including its class
        ScenarioRunResult included = run(aDir,
                rule("{\"Classes\":{\"Include\":[\"FINDINGS ABOUT\"]}}"),
                "#test COREJ-XX0066 expect=violation domain=FACE\n#expectViolationCount 1\n"
                        + "#define-xml define.xml\n",
                bare);
        assertEquals(Outcome.PASS, included.outcome(), included.code() + " " + included.detail());
    }


    @Test
    void withoutTheSidecarTheMemberStaysOutOfScope(@TempDir Path aDir) throws IOException
    {
        ScenarioRunResult r = run(aDir, rule("{\"Domains\":{\"Include\":[\"FA\"]}}"),
                "#test COREJ-XX0066 expect=skipped domain=FACE\n", FACE);
        assertEquals(Outcome.PASS, r.outcome(), r.code() + " " + r.detail());
        assertTrue(!r.scopeGate().inScope(), "no declaration: the name is all there is");
    }


    /**
     * SRI-D6: the define axis is judged before the scope gate — an out-of-scope
     * {@code expect=skipped} scenario over an unreadable sidecar fails {@code SIDECAR}. Red before:
     * it passed (the sidecar was read only in scope or for {@code #absent}).
     */
    @Test
    void anUnreadableSidecarFailsAnOutOfScopeSkippedScenario(@TempDir Path aDir) throws IOException
    {
        ScenarioRunResult r = run(aDir, rule("{\"Domains\":{\"Include\":[\"LB\"]}}"),
                "#test COREJ-XX0066 expect=skipped domain=FACE\n#define-xml missing.xml\n", FACE);
        assertEquals(Outcome.FAIL, r.outcome(), r.code() + " " + r.detail());
        assertEquals("SIDECAR", r.code(), r.detail());
    }


    /**
     * SRI-T5 (RV-P64 M2): the {@code Scope.Scenarios} axis places a {@code DOMAIN}-less CDASH
     * member under the domain its sidecar declares — production's {@code declaredBase}. Without a
     * roster the {@code cdash_scenario=} declaration is taken at its word, so only the domain
     * decides.
     */
    @Test
    void theScenariosAxisPlacesADeclaredMemberUnderItsDeclaredDomain(@TempDir Path aDir)
        throws IOException
    {
        Files.writeString(aDir.resolve("define.xml"), define("EGCH", "EG"), StandardCharsets.UTF_8);
        Rule scoped = rule(
                "{\"Scenarios\":[{\"Domain\":\"EG\",\"Scenario\":\"Central Reading\"}]}");
        String data = """
                dataset EGCH cdash_scenario="Central Reading"
                col STUDYID type=Char
                col USUBJID type=Char
                ---
                S1 | S1-01
                ---
                """;
        ScenarioRunResult declared = run(aDir, scoped,
                "#test COREJ-XX0066 expect=violation domain=EGCH\n#expectViolationCount 1\n"
                        + "#define-xml define.xml\n",
                data);
        assertEquals(Outcome.PASS, declared.outcome(), declared.code() + " " + declared.detail());

        RuleTestScenario s = RuleTestCdt.parse(
                "#!RuleTest\n" + "#test COREJ-XX0066 expect=violation domain=EGCH\n" + data,
                "s.cdt", null);
        OverlayDataTable primary = s.primaryTable();
        assertNotNull(primary);
        // the three-argument form keeps today's answer (no resolver: the name decides)
        assertEquals(ScenarioScopeGate.describeScenarioMismatch(scoped, primary, null),
                ScenarioScopeGate.describeScenarioMismatch(scoped, primary, null, null));
    }


    /**
     * The resolver-less overloads keep their answer: {@code scopeBase(t, null)} is
     * {@code unsplitNameFromData(t)}, so a gate handed no resolver judges as before.
     */
    @Test
    void theResolverlessOverloadsAnswerAsBefore()
    {
        for (String data : List.of(FACE, """
                dataset QSCG
                col DOMAIN type=Char
                col USUBJID type=Char
                ---
                QS | S1-01
                ---
                """, """
                dataset LBHE
                col DOMAIN type=Char
                ---
                ""
                ---
                """))
        {
            String name = data.strip().substring("dataset ".length()).strip().lines().findFirst()
                    .orElseThrow().replaceAll(" .*", "");
            RuleTestScenario s = RuleTestCdt.parse(
                    "#!RuleTest\n#test X expect=skipped domain=" + name + "\n" + data, "s.cdt",
                    null);
            OverlayDataTable t = s.getDatasets().get(0);
            assertEquals(DatasetIdentity.unsplitNameFromData(t), DatasetIdentity.scopeBase(t, null),
                    t.getMetaData().getName());
        }
    }
}
