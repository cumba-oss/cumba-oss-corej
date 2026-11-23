package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.Violation;
import net.cumba.corej.core.metadata.CdiscDomainResolver;
import net.cumba.corej.core.metadata.DefineXmlMetadataProvider;
import net.cumba.corej.core.metadata.OdmDefineXMLProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.ruletest.cdt.ruletest.RunEnvironment.StoreAvailability;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.Outcome;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.ScenarioRunResult;
import net.cumba.datatable.view.OverlayDataTable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-engine-gap-split-domain-family-seq} SDF-T1 (FW-P1-1): the {@code .cdt} harness hands
 * the engine the product's domain code ({@code CdiscDomainResolver.cdiscDomainOf} on the declared
 * resolver, as {@code LibraryValidator.validateDataset} does), never the scenario's file name. On a
 * split {@code QSCG} with {@code DOMAIN = QS}, {@code --SEQ} is {@code QSSEQ} (SDTMIG <i>Splitting
 * Domains</i> rule 2: <i>"All variables that require a domain prefix ... must use the value of
 * DOMAIN as the prefix value"</i>); the file-name domain resolved {@code QSCGSEQ} and skipped the
 * rule.
 */
class ScenarioRunnerSplitDomainTest
{

    private static final String PACKAGE = """
            {"rules":{"COREJ-XX0001":{"Core":{"Id":"COREJ-XX0001","Status":"Published",
            "Version":"1"},"Executability":"Fully Executable",
            "Scope":{"Domains":{"Exclude":["TS"]}},
            "Requirements":{"Variables":{"All":["USUBJID","--SEQ"]}},
            "Check":{"expression":"not empty(USUBJID) and not is_unique_set([USUBJID, --SEQ])"},
            "Outcome":{"Message":"--SEQ is not unique within USUBJID"}}}}
            """;

    /** The W5YR-P1 probe shape: a within-file QSSEQ duplicate on the split member QSCG. */
    private static final String SPLIT_QS = """
            dataset QSCG label="Questionnaires"
            col STUDYID type=Char
            col DOMAIN type=Char
            col USUBJID type=Char
            col QSSEQ type=Num
            col QSTESTCD type=Char
            ---
            S1 | QS | S1-01 | 1 | Q1
            S1 | QS | S1-01 | 1 | Q2
            ---
            dataset QSHE label="Questionnaires"
            col STUDYID type=Char
            col DOMAIN type=Char
            col USUBJID type=Char
            col QSSEQ type=Num
            col QSTESTCD type=Char
            ---
            S1 | QS | S1-01 | 3 | Q3
            ---
            """;

    /** A DOMAIN-less split member: only the run's Define says it is FA. */
    private static final String DOMAINLESS_FACE = """
            dataset FACE label="Findings About - CE"
            col STUDYID type=Char
            col USUBJID type=Char
            col FASEQ type=Num
            col FATESTCD type=Char
            ---
            S1 | S1-01 | 1 | SEV
            S1 | S1-01 | 1 | OCCUR
            ---
            """;

    private static final String DEFINE = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ODM ODMVersion="1.3.2" FileType="Snapshot" FileOID="DEF.SDF"
                 CreationDateTime="2026-11-23T00:00:00">
              <Study OID="S1">
                <MetaDataVersion OID="MDV.1" Name="SDF" DefineVersion="2.1.0">
                  <ItemGroupDef OID="IG.FACE" Name="FACE" Domain="FA" Repeating="Yes"
                                Purpose="Tabulation" SASDatasetName="FACE">
                    <ItemRef ItemOID="IT.STUDYID" OrderNumber="1" Mandatory="Yes"/>
                  </ItemGroupDef>
                  <ItemDef OID="IT.STUDYID" Name="STUDYID" DataType="text" Length="20"/>
                </MetaDataVersion>
              </Study>
            </ODM>
            """;

    private static final StoreAvailability NO_STORE = StoreAvailability.unavailable("no store",
            "no CDISC metadata store in this test", false);

    private static Rule rule() throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString(PACKAGE).getRules().get("COREJ-XX0001");
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private static RuleTestScenario scenario(String aTest, String aData)
    {
        return RuleTestCdt.parse("#!RuleTest\n" + aTest + aData, "inline.cdt", null);
    }


    @Test
    void aSplitMemberResolvesDashDashSeqByItsDomainCell() throws IOException
    {
        RuleTestScenario s = scenario(
                "#test COREJ-XX0001 expect=violation domain=QSCG\n" + "#expectViolationCount 2\n",
                SPLIT_QS);
        ScenarioRunResult r = ScenarioRunner.run(rule(), s, null,
                new RunEnvironment(NO_STORE, null, null), null);
        // red before the fix: SKIPPED, "--SEQ (resolved QSCGSEQ) not present"
        assertEquals(Outcome.PASS, r.outcome(), r.detail());
        assertNotNull(r.evaluation());
        assertTrue(r.evaluation().executed(), "the rule ran on QSCG");
        assertEquals(2, r.evaluation().totalCount(), "both QSSEQ 1 rows of QSCG");
        OverlayDataTable primary = s.primaryTable();
        assertNotNull(primary);
        assertEquals("QS", ScenarioRunner.engineDomainOf(primary, s.resolver()));
        assertEquals(CdiscDomainResolver.cdiscDomainOf(primary, s.resolver()),
                ScenarioRunner.engineDomainOf(primary, s.resolver()));
    }


    @Test
    void aMemberWithoutDomainColumnKeepsTheNameRule()
    {
        RuleTestScenario s = scenario("#test COREJ-XX0001 expect=noViolation domain=FAMH1\n", """
                dataset FAMH1 label="Findings About - MH"
                col STUDYID type=Char
                col USUBJID type=Char
                ---
                S1 | S1-01
                ---
                """);
        OverlayDataTable primary = s.primaryTable();
        assertNotNull(primary);
        assertEquals("FAMH", ScenarioRunner.engineDomainOf(primary, s.resolver()),
                "the unsplit name, unchanged by the fix");
        assertEquals(CdiscDomainResolver.cdiscDomainOf(primary, s.resolver()),
                ScenarioRunner.engineDomainOf(primary, s.resolver()));
    }


    @Test
    void theDefinesDeclarationDecidesADomainlessMember(@TempDir Path aDir) throws IOException
    {
        Files.writeString(aDir.resolve("define.xml"), DEFINE, StandardCharsets.UTF_8);
        RunEnvironment env = new RunEnvironment(NO_STORE, null, SidecarResolver.rootedAt(aDir));
        ScenarioRunResult declared = ScenarioRunner.runText(rule(),
                "#!RuleTest\n#test COREJ-XX0001 expect=violation domain=FACE\n"
                        + "#expectViolationCount 2\n#define-xml define.xml\n" + DOMAINLESS_FACE,
                aDir.resolve("s.cdt"), env, null);
        // the declared resolver (withDeclaredDomains) is the one engineDomainOf reads: FA, so
        // --SEQ is FASEQ; red before the fix: FACESEQ, skipped
        assertEquals(Outcome.PASS, declared.outcome(), declared.detail());
        assertNotNull(declared.evaluation());
        assertEquals(2, declared.evaluation().totalCount());

        RuleTestScenario s = scenario("#test COREJ-XX0001 expect=violation domain=FACE\n",
                DOMAINLESS_FACE);
        OverlayDataTable primary = s.primaryTable();
        assertNotNull(primary);
        DefineXmlMetadataProvider define;
        try (InputStream in = Files.newInputStream(aDir.resolve("define.xml")))
        {
            define = new DefineXmlMetadataProvider(
                    new OdmDefineXMLProvider(new DefineXmlParser().parse(in)), null);
        }
        DatasetResolver.WithInventory withDefine = DatasetResolver.WithInventory
                .withDeclaredDomains(s.resolver(), define);
        assertEquals("FA", ScenarioRunner.engineDomainOf(primary, withDefine));
        assertEquals("FACE", ScenarioRunner.engineDomainOf(primary, s.resolver()),
                "without the Define the name is all there is");
    }


    @Test
    void theCapturedLocationPinNamesTheColumnTheRunReads() throws IOException
    {
        RuleTestScenario s = scenario("#test COREJ-XX0001 expect=violation domain=QSCG\n",
                SPLIT_QS);
        OverlayDataTable primary = s.primaryTable();
        assertNotNull(primary);
        ViolationLocationCheck.Expectations e = ScenarioCapture.locationExpectations(rule(),
                RuleTestScenario.Verdict.VIOLATION, primary, "QSCG", s.getDatasets(), null);
        // red before the fix: null (the capture's re-run resolved QSCGSEQ, the Requirements
        // gate skipped the rule, and a zero-count capture emits no location directives)
        assertNotNull(e, "the capture's re-run reproduces the two violations");
        assertEquals(2, e.count());
        assertEquals(2, e.ats().size());
        for (ExpectedViolation at : e.ats())
        {
            assertEquals("S1-01", at.getConstraints().get("USUBJID"));
            assertFalse(at.getConstraints().containsKey("QSCGSEQ"), at.getConstraints().toString());
        }
    }


    @Test
    void theBackfilledPinNamesTheDomainCellsColumn(@TempDir Path aDir) throws IOException
    {
        String text = "#!RuleTest\n#test COREJ-XX0001 expect=violation domain=QSCG\n" + SPLIT_QS;
        Path f = aDir.resolve("scenario.cdt");
        Files.writeString(f, text, StandardCharsets.UTF_8);
        RuleTestScenario s = RuleTestCdt.parse(text, f.toString(), null);
        Violation v = new Violation(0, Map.of(), "S1-01", "1", Map.of(), null, null);

        ScenarioLocationBackfill.run(f, s, List.of(v), 1, false, true);

        String out = Files.readString(f, StandardCharsets.UTF_8);
        // red before the fix: QSCGSEQ=1, a column the fixture does not carry
        assertTrue(out.contains("QSSEQ=1"), out);
        assertFalse(out.contains("QSCGSEQ"), out);
    }
}
