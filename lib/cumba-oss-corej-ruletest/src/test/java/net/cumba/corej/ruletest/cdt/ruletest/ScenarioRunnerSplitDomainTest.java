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
import java.util.Set;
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
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.ScenarioEvaluation;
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

    /**
     * The column the run on {@code aScenario}'s primary reads the sequence from — what the factory
     * hands the back-fill from {@code EvalOutcome.sequenceColumn()} (SRI-D12).
     */
    private static ViolationLocationCheck.SequenceColumn sequenceColumn(RuleTestScenario aScenario)
    {
        return aScenario.primaryTable() == null ? ViolationLocationCheck.SequenceColumn.NONE
                : ScenarioRunner.sequenceColumnOf(aScenario.primaryTable(),
                        ScenarioRunner.engineDomainOf(aScenario));
    }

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
            // PLAN-bugfix-split-member-row-identity SRI-T4: the finding carries its QSSEQ now,
            // so the pin is there; red before: absent (the engine read QSCGSEQ, seq null)
            assertEquals("1", at.getConstraints().get("QSSEQ"), at.getConstraints().toString());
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

        ScenarioLocationBackfill.run(f, s, List.of(v), 1, false, true, sequenceColumn(s));

        String out = Files.readString(f, StandardCharsets.UTF_8);
        // red before the fix: QSCGSEQ=1, a column the fixture does not carry
        assertTrue(out.contains("QSSEQ=1"), out);
        assertFalse(out.contains("QSCGSEQ"), out);
    }


    /** Fires on every row, unscoped, so a capture on any primary reproduces. */
    private static Rule everyRow() throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString("""
                {"rules":{"COREJ-XX0064":{"Core":{"Id":"COREJ-XX0064","Status":"Published",
                "Version":"1"},"Executability":"Fully Executable",
                "Check":{"expression":"not empty(USUBJID)"},
                "Outcome":{"Message":"probe"}}}}
                """).getRules().get("COREJ-XX0064");
        assertNotNull(rule);
        return rule;
    }

    private static final String APMH = """
            dataset APMH label="Associated Persons Medical History"
            col STUDYID type=Char
            col DOMAIN type=Char
            col APID type=Char
            col RSUBJID type=Char
            col USUBJID type=Char
            col MHSEQ type=Num
            col MHTERM type=Char
            ---
            S1 | APMH | AP-1 | S1-01 | S1-01 | 3 | ASTHMA
            ---
            """;

    /**
     * SRI-T4: an Associated Persons capture pins {@code MHSEQ=} (SDTMIG-AP 1.0: {@code APMH}
     * carries {@code MHSEQ}), never {@code APMHSEQ=}, and the pin verifies on the same fixture. Red
     * before the fix: no {@code SEQ} pin (the engine read {@code APMHSEQ}, seq null).
     */
    @Test
    void anAssociatedPersonsCapturePinsItsParentSequence() throws IOException
    {
        RuleTestScenario s = scenario("#test COREJ-XX0064 expect=violation domain=APMH\n", APMH);
        OverlayDataTable primary = s.primaryTable();
        assertNotNull(primary);
        ViolationLocationCheck.Expectations e = ScenarioCapture.locationExpectations(everyRow(),
                RuleTestScenario.Verdict.VIOLATION, primary, "APMH", s.getDatasets(), null);
        assertNotNull(e);
        assertEquals(1, e.ats().size());
        Map<String, String> pins = e.ats().get(0).getConstraints();
        assertEquals("3", pins.get("MHSEQ"), pins.toString());
        assertFalse(pins.keySet().stream().anyMatch(k -> k.startsWith("APMH")), pins.toString());
        RuleTestScenario pinned = s.toBuilder().expectViolationCount(e.count())
                .clearExpectedViolations().expectedViolations(e.ats()).build();
        ScenarioEvaluation ev = ScenarioRunner.evaluate(everyRow(), pinned, primary, null,
                new RunEnvironment(NO_STORE, null, null), null);
        assertNotNull(ev.outcome());
        assertEquals("MHSEQ", ev.outcome().sequenceColumn().name());
        assertTrue(
                ViolationLocationCheck.verify(pinned, ev.outcome().violations(),
                        ev.outcome().totalCount(), false, primary).pass(),
                "the MHSEQ pin verifies");
    }


    /**
     * SRI-T4 (RV-P64 LOW-1): an ADaM capture pins {@code ASEQ=}, the column the run read — red
     * before the fix: {@code ADAESEQ=}, a column the fixture does not carry.
     */
    @Test
    void anAdamCapturePinsAseq() throws IOException
    {
        RuleTestScenario s = scenario("#test COREJ-XX0064 expect=violation domain=ADAE\n", """
                dataset ADAE label="Adverse Events Analysis"
                col STUDYID type=Char
                col USUBJID type=Char
                col AESEQ type=Num
                col ASEQ type=Num
                ---
                S1 | S1-01 | 11 | 1
                ---
                """);
        OverlayDataTable primary = s.primaryTable();
        assertNotNull(primary);
        ViolationLocationCheck.Expectations e = ScenarioCapture.locationExpectations(everyRow(),
                RuleTestScenario.Verdict.VIOLATION, primary, "ADAE", s.getDatasets(), null);
        assertNotNull(e);
        Map<String, String> pins = e.ats().get(0).getConstraints();
        assertEquals("1", pins.get("ASEQ"), pins.toString());
        assertFalse(pins.containsKey("ADAESEQ"), pins.toString());
        assertFalse(pins.containsKey("AESEQ"), "the SDTM traceability copy is no pin: " + pins);
    }

    private static final String DOMAINLESS_LBCH = """
            dataset LBCH label="Laboratory Test Results - Chemistry"
            col STUDYID type=Char
            col USUBJID type=Char
            col LBSEQ type=Num
            col LBTESTCD type=Char
            ---
            S1 | S1-01 | 4 | GLUC
            ---
            """;

    private static final String LBCH_DEFINE = DEFINE.replace("IG.FACE", "IG.LBCH")
            .replace("Name=\"FACE\" Domain=\"FA\"", "Name=\"LBCH\" Domain=\"LB\"")
            .replace("SASDatasetName=\"FACE\"", "SASDatasetName=\"LBCH\"");

    /**
     * SRI-T4 (RV-P64 M3): a back-fill on a {@code DOMAIN}-less {@code LBCH} that only its
     * {@code #define-xml} sidecar declares {@code LB} pins {@code LBSEQ=} — driven through
     * {@link ScenarioRunner#evaluate} to the outcome's sequence column, as the factory hands it.
     * Red before the fix: no {@code SEQ} pin (seq null; and a column derived without the sidecar
     * would be {@code LBCHSEQ}, absent).
     */
    @Test
    void aSidecarDeclaredMemberIsBackfilledWithItsDeclaredSequence(@TempDir Path aDir)
        throws IOException
    {
        assertTrue(LBCH_DEFINE.contains("Name=\"LBCH\" Domain=\"LB\""), LBCH_DEFINE);
        Files.writeString(aDir.resolve("define.xml"), LBCH_DEFINE, StandardCharsets.UTF_8);
        RunEnvironment env = new RunEnvironment(NO_STORE, null, SidecarResolver.rootedAt(aDir));
        String text = "#!RuleTest\n#test COREJ-XX0064 expect=violation domain=LBCH\n"
                + "#define-xml define.xml\n" + DOMAINLESS_LBCH;
        Path f = aDir.resolve("s.cdt");
        Files.writeString(f, text, StandardCharsets.UTF_8);
        RuleTestScenario s = RuleTestCdt.parse(text, f.toString(), null);
        OverlayDataTable primary = s.primaryTable();
        assertNotNull(primary);
        ScenarioEvaluation ev = ScenarioRunner.evaluate(everyRow(), s, primary, f, env, null);
        assertNotNull(ev.outcome(), String.valueOf(ev.stop()));
        assertEquals("LBSEQ", ev.outcome().sequenceColumn().name());
        ScenarioLocationBackfill.run(f, s, ev.outcome().violations(), ev.outcome().totalCount(),
                ev.outcome().truncated(), true, ev.outcome().sequenceColumn());
        String out = Files.readString(f, StandardCharsets.UTF_8);
        assertTrue(out.contains("LBSEQ=4"), out);
        assertFalse(out.contains("LBCHSEQ"), out);
    }


    /**
     * SRI-T4 (CL-P64 LOW-1): an {@code Expansion} / wildcard rule takes the expanded yield; its
     * outcome still carries the run's sequence column, so its pins keep {@code AESEQ=}. Red under
     * planted control (h) (the expanded yield on the {@code NONE} overload): no pin.
     */
    @Test
    void anExpandedRuleKeepsItsSequencePin() throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString("""
                {"rules":{"COREJ-XX0065":{"Core":{"Id":"COREJ-XX0065","Status":"Published",
                "Version":"1"},"Executability":"Fully Executable","Sensitivity":"Record",
                "wildcards":{"xx":{"min":1,"max":9}},
                "Check":{"expression":"AEFLxx == \\"Y\\""},
                "Outcome":{"Message":"m"}}}}
                """).getRules().get("COREJ-XX0065");
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        RuleTestScenario s = scenario("#test COREJ-XX0065 expect=violation domain=AE\n", """
                dataset AE
                col STUDYID type=Char
                col DOMAIN type=Char
                col USUBJID type=Char
                col AESEQ type=Num
                col AEFL01 type=Char
                col AEFL02 type=Char
                ---
                S1 | AE | S1-01 | 5 | Y | N
                ---
                """);
        OverlayDataTable primary = s.primaryTable();
        assertNotNull(primary);
        List<net.cumba.corej.core.exec.RuleExecutionResult> results = new java.util.ArrayList<>();
        ScenarioRunner.EvalOutcome o = ScenarioRunner.evaluate(rule, primary, s.resolver(), "AE",
                null, null, null, null, null, Set.of(), null, results);
        assertEquals(2, results.size(), "one engine run per expansion: the expanded yield");
        assertEquals("AESEQ", o.sequenceColumn().name());
        ViolationLocationCheck.Expectations e = ViolationLocationCheck.toExpectations(
                o.violations(), o.totalCount(), o.truncated(), true, o.sequenceColumn());
        assertEquals("5", e.ats().get(0).getConstraints().get("AESEQ"));
    }
}
