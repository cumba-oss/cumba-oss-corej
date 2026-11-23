package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.DatasetIdentity;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.metadata.CdiscDomainResolver;
import net.cumba.corej.core.metadata.DefineXmlMetadataProvider;
import net.cumba.corej.core.metadata.OdmDefineXMLProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.ruletest.cdt.ruletest.RunEnvironment.StoreAvailability;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.Outcome;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.ScenarioRunResult;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.view.OverlayDataTable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-bugfix-define-declared-domain-reads} (P70) DDR-T7 / DDR-T8: in the {@code .cdt}
 * harness (and so in the rule editor, which runs through {@link ScenarioRunner#runText}) a scenario
 * table its {@code #define-xml} sidecar declares is read as the declared domain by the evaluated
 * rule's one-argument domain reads too, through a per-evaluation view (DDR-D8) — the parsed
 * scenario is never mutated, a table whose reads agree is passed as the parsed object, and the
 * scope gate's answer on the raw primary equals the view's (RV-P70 LOW-5: the corpus factory reads
 * {@link ScenarioRunner#declaredResolver} with the raw primary).
 */
class ScenarioDefineDeclaredDomainTest
{

    private static final StoreAvailability NO_STORE = StoreAvailability.unavailable("no store",
            "no CDISC metadata store in this test", false);

    /**
     * A split FA member with rows and a blank DOMAIN on each (RV-P70 LOW-2: a zero-row member would
     * let a row-reading probe pass before the fix). The inline library calls FACE a custom domain,
     * FA not.
     */
    private static final String FACE_BLANK = """
            #library custom-domain FACE
            dataset FACE label="Findings About - CE"
            col STUDYID type=Char
            col DOMAIN type=Char
            col USUBJID type=Char
            col FATESTCD type=Char
            ---
            S1 | "" | S1-01 | SEV
            S1 | "" | S1-02 | OCCUR
            ---
            """;

    private static final String FACE_FA = """
            #library custom-domain FACE
            dataset FACE label="Findings About - CE"
            col STUDYID type=Char
            col DOMAIN type=Char
            col USUBJID type=Char
            ---
            S1 | FA | S1-01
            ---
            """;

    private static String define(String aMember, String aDomain)
    {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <ODM ODMVersion="1.3.2" FileType="Snapshot" FileOID="DEF.P70"
                     CreationDateTime="2026-11-23T00:00:00">
                  <Study OID="S1">
                    <MetaDataVersion OID="MDV.1" Name="P70" DefineVersion="2.1.0">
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


    /** Flags a data set whose domain the library calls custom (a constant: one finding). */
    private static Rule customProbe() throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString("""
                {"rules":{"COREJ-XX0070":{"Core":{"Id":"COREJ-XX0070","Status":"Published",
                "Version":"1"},"Executability":"Fully Executable",
                "Scope":{"Domains":{"Include":["ALL"]}},
                "Check":{"expression":"domain_is_custom() == true"},
                "Outcome":{"Message":"probe"}}}}
                """).getRules().get("COREJ-XX0070");
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private static RunEnvironment env(Path aDir) throws IOException
    {
        return new RunEnvironment(NO_STORE, null, SidecarResolver.rootedAt(aDir));
    }


    private static ScenarioRunResult run(Path aDir, String aTest, String aData) throws IOException
    {
        return ScenarioRunner.runText(customProbe(), "#!RuleTest\n" + aTest + aData,
                aDir.resolve("s.cdt"), env(aDir), null);
    }


    /**
     * DDR-T7: the sidecar declares the blank-DOMAIN {@code FACE} {@code FA}, so
     * {@code domain_is_custom()} reads FA — not custom. Red before P70: FACE, custom.
     */
    @Test
    void aSidecarDeclaredMemberIsItsDeclaredDomainInTheRulesReads(@TempDir Path aDir)
        throws IOException
    {
        Files.writeString(aDir.resolve("define.xml"), define("FACE", "FA"), StandardCharsets.UTF_8);
        ScenarioRunResult declared = run(aDir,
                "#test COREJ-XX0070 expect=noViolation domain=FACE\n#define-xml define.xml\n",
                FACE_BLANK);
        assertEquals(Outcome.PASS, declared.outcome(), declared.code() + " " + declared.detail());

        // control: without the sidecar FACE is what its name says, a custom domain
        ScenarioRunResult undeclared = run(aDir,
                "#test COREJ-XX0070 expect=violation domain=FACE\n#expectViolationCount 1\n",
                FACE_BLANK);
        assertEquals(Outcome.PASS, undeclared.outcome(),
                undeclared.code() + " " + undeclared.detail());
    }


    /**
     * DDR-T7: the evaluation does not mutate the parsed scenario, and the scope gate's reads on the
     * raw primary equal the view's (LOW-5).
     */
    @Test
    void theParsedScenarioIsNeverMutated(@TempDir Path aDir) throws IOException
    {
        Files.writeString(aDir.resolve("define.xml"), define("FACE", "FA"), StandardCharsets.UTF_8);
        Path file = aDir.resolve("s.cdt");
        RuleTestScenario s = RuleTestCdt.parse("#!RuleTest\n"
                + "#test COREJ-XX0070 expect=noViolation domain=FACE\n#define-xml define.xml\n"
                + FACE_BLANK, "s.cdt", null);
        OverlayDataTable raw = s.primaryTable();
        assertNotNull(raw);

        ScenarioRunner.ScenarioEvaluation evaluation = ScenarioRunner.evaluate(customProbe(), s,
                raw, file, env(aDir), null);
        assertNull(evaluation.stop(), String.valueOf(evaluation.stop()));
        assertNotNull(evaluation.outcome());
        for (OverlayDataTable t : s.getDatasets())
        {
            assertNull(t.getMetaData().getMetaData(CdiscDomainResolver.DECLARED_DOMAIN_KEY),
                    t.getMetaData().getName());
        }
        assertEquals("FACE", CdiscDomainResolver.cdiscDomainOf(raw));

        DatasetResolver.WithInventory declared = ScenarioRunner.declaredResolver(s, file,
                env(aDir));
        IDataTable view = declared.resolve("FACE");
        assertNotNull(view);
        assertNotSame(raw, view, "a mover is read through a view");
        assertEquals("FA", CdiscDomainResolver.cdiscDomainOf(view));
        assertEquals(CdiscDomainResolver.cdiscDomainOf(raw, declared),
                CdiscDomainResolver.cdiscDomainOf(view, declared));
        assertEquals(DatasetIdentity.scopeBase(raw, declared),
                DatasetIdentity.scopeBase(view, declared));

        // DDR-D8 identity (RV-P70T2a LOW-1): the run evaluates the very object the views' resolver
        // resolves for the primary (core compares the evaluated table by ==), not a fresh view
        DefineXmlMetadataProvider provider;
        try (InputStream in = Files.newInputStream(aDir.resolve("define.xml")))
        {
            provider = new DefineXmlMetadataProvider(
                    new OdmDefineXMLProvider(new DefineXmlParser().parse(in)), null);
        }
        ScenarioRunner.DeclaredViews views = ScenarioRunner.declaredViews(s, provider);
        IDataTable resolved = views.resolver().resolve("FACE");
        assertNotSame(raw, resolved, "premise: the primary is a mover");
        assertSame(resolved, views.viewOf(s, raw));
    }


    /** DDR-T8: a primary with a DOMAIN cell is the parsed object itself (no view). */
    @Test
    void aPrimaryWithADomainCellIsTheParsedObject(@TempDir Path aDir) throws IOException
    {
        Files.writeString(aDir.resolve("define.xml"), define("FACE", "FA"), StandardCharsets.UTF_8);
        Path file = aDir.resolve("s.cdt");
        RuleTestScenario s = RuleTestCdt.parse("#!RuleTest\n"
                + "#test COREJ-XX0070 expect=noViolation domain=FACE\n#define-xml define.xml\n"
                + FACE_FA, "s.cdt", null);
        OverlayDataTable raw = s.primaryTable();
        assertNotNull(raw);
        assertSame(raw, ScenarioRunner.declaredResolver(s, file, env(aDir)).resolve("FACE"));
        assertSame(raw, ScenarioRunner.declaredViews(s, null).viewOf(s, raw), "no Define");
        // and the cell decides the rule's reads: FA, not custom
        ScenarioRunResult r = run(aDir,
                "#test COREJ-XX0070 expect=noViolation domain=FACE\n#define-xml define.xml\n",
                FACE_FA);
        assertEquals(Outcome.PASS, r.outcome(), r.code() + " " + r.detail());
    }
}
