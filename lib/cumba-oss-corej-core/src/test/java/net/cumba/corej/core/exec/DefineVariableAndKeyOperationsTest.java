package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.cdisc.define.ODM;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.metadata.DefineXmlMetadataProvider;
import net.cumba.corej.core.metadata.OdmDefineXMLProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * T2-residual — the two Define-XML set operations, {@code define_variable_names()} and
 * {@code define_key_variables()}, bound by hand-written rules and run end to end against a real
 * define.xml parsed to ODM ({@link OdmDefineXMLProvider} &rarr; {@link DefineXmlMetadataProvider}).
 *
 * <ul>
 * <li>{@code define_variable_names()} answers the variables the Define declares for the current
 * domain, in ItemRef order.</li>
 * <li>{@code define_key_variables()} answers the key variables in {@code KeySequence} order.</li>
 * <li>A dataset the Define <b>declares</b> without a {@code KeySequence} answers the <b>empty</b>
 * list ({@code PLAN-corej-engine-gaps-send} G-204, 2026-10-24: a declared, keyless dataset is a
 * fact, register NNL); the rule that reads it guards the M4 hazard itself ({@code PMDA-SD1152}:
 * {@code not empty($define_key_variables) and …}), so an empty key never collapses a uniqueness
 * check to its constant anchor. Until G-204 the empty key set SKIPped.</li>
 * <li>A dataset the Define does <b>not</b> declare SKIPS the rule — there is nothing to answer, not
 * an empty answer; the declaration is read by {@code Name} <em>or</em> {@code Domain}, so a split
 * {@code LBCH} with {@code Domain="LB"} declares {@code LB}.</li>
 * <li>With no Define-XML at all both operations SKIP the rule — never PASS/FAIL.</li>
 * </ul>
 *
 * <p>
 * Each rule projects the bound value, so the assertions read what the operation answered, not
 * merely that something fired.
 * </p>
 */
class DefineVariableAndKeyOperationsTest
{

    /** Fires once per dataset and projects the Define's declared variable names. */
    private static final String VARIABLE_NAMES_RULE = """
            {"rules":{"V1":{"Core":{"Id":"T-DEFINE-VARS"},"Sensitivity":"Dataset",
             "Scope":{"Domains":{"Include":["ALL"]}},
             "Bindings":[{"name":"$declared","expression":"define_variable_names()"}],
             "Check":{"expression":"not empty($declared)"},
             "Outcome":{"Message":"m","Output_Variables":["$declared"]}}}}""";

    /**
     * The COREJ-SEND-3026 shape (G-204): fires once per dataset the Define declares WITHOUT key
     * variables — readable only since {@code define_key_variables()} answers {@code []} there.
     */
    private static final String NO_KEYS_RULE = """
            {"rules":{"N1":{"Core":{"Id":"T-DEFINE-NO-KEYS"},"Sensitivity":"Dataset",
             "Scope":{"Domains":{"Include":["ALL"]}},
             "Bindings":[{"name":"$keys","expression":"define_key_variables()"}],
             "Check":{"expression":"not empty(ds_name(\\"DEFINE\\")) and empty($keys)"},
             "Outcome":{"Message":"m","Output_Variables":["$keys"]}}}}""";

    /** Fires once per dataset and projects the Define's key variables. */
    private static final String KEY_VARIABLES_RULE = """
            {"rules":{"K1":{"Core":{"Id":"T-DEFINE-KEYS"},"Sensitivity":"Dataset",
             "Scope":{"Domains":{"Include":["ALL"]}},
             "Bindings":[{"name":"$keys","expression":"define_key_variables()"}],
             "Check":{"expression":"not empty($keys)"},
             "Outcome":{"Message":"m","Output_Variables":["$keys"]}}}}""";

    private static MetadataProvider dmDefine;

    private static MetadataProvider lbDefine;

    /** LB declared, no ItemRef carries a KeySequence (G-204). */
    private static MetadataProvider lbNoKeysDefine;

    /** Only the split LBCH (Domain LB) declared, without a KeySequence (G-204, review M1). */
    private static MetadataProvider lbchSplitDefine;

    @BeforeAll
    static void load() throws IOException
    {
        dmDefine = new DefineXmlMetadataProvider(
                new OdmDefineXMLProvider(parse("/define/define-itemmeta-e2e.xml")), null);
        lbDefine = new DefineXmlMetadataProvider(
                new OdmDefineXMLProvider(parse("/define/define-keys-e2e.xml")), null);
        lbNoKeysDefine = new DefineXmlMetadataProvider(
                new OdmDefineXMLProvider(parse("/define/define-keys-none-e2e.xml")), null);
        lbchSplitDefine = new DefineXmlMetadataProvider(
                new OdmDefineXMLProvider(parse("/define/define-keys-split-e2e.xml")), null);
    }


    private static ODM parse(String resource) throws IOException
    {
        try (InputStream in = DefineVariableAndKeyOperationsTest.class
                .getResourceAsStream(resource))
        {
            return new DefineXmlParser().parse(in);
        }
    }


    private static Rule rule(String json, String key) throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get(key);
        assertNull(rule.getLoadError(), "the hand-written rule must load: " + rule.getLoadError());
        return rule;
    }


    /**
     * DM declares AGE then SEX; the data carries only AGE — the answer is the Define's, not the
     * data's.
     */
    @Test
    void defineVariableNames_answersTheDeclaredVariablesInItemRefOrder() throws IOException
    {
        IDataTable dm = MockTable.of().name("DM").col("AGE", "56").build();

        RuleExecutionResult r = RuleRunnerCalls.execute(rule(VARIABLE_NAMES_RULE, "V1"), dm,
                _ -> null, "DM", null, null, dmDefine);
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus());
        assertEquals(1, r.getViolationCount());
        assertEquals("[AGE, SEX]", r.getViolations().get(0).getValues().get("$declared"));
    }


    @Test
    void defineVariableNames_skipsWithoutADefine() throws IOException
    {
        IDataTable dm = MockTable.of().name("DM").col("AGE", "56").build();

        RuleExecutionResult r = RuleRunnerCalls.execute(rule(VARIABLE_NAMES_RULE, "V1"), dm,
                _ -> null, "DM", null, null, null);
        assertTrue(r.isSkipped(), "no Define-XML -> rule SKIPPED");
        assertFalse(r.hasViolations(), "a SKIPPED rule reports no violations");
    }


    /**
     * LB declares USUBJID (KeySequence 1), LBDTC (2) and LBTESTCD (3); STUDYID and LBORRES are not
     * keys. LBDTC is the LAST ItemRef, so ItemRef order would answer
     * {@code [USUBJID, LBTESTCD, LBDTC]} — only a KeySequence sort answers the expected order.
     */
    @Test
    void defineKeyVariables_answersTheKeysInKeySequenceOrder() throws IOException
    {
        IDataTable lb = MockTable.of().name("LB").col("STUDYID", "S1").col("USUBJID", "S1-001")
                .col("LBTESTCD", "ALB").col("LBORRES", "40").col("LBDTC", "2026-01-01").build();

        RuleExecutionResult r = RuleRunnerCalls.execute(rule(KEY_VARIABLES_RULE, "K1"), lb,
                _ -> null, "LB", null, null, lbDefine);
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus());
        assertEquals(1, r.getViolationCount());
        assertEquals("[USUBJID, LBDTC, LBTESTCD]",
                r.getViolations().get(0).getValues().get("$keys"));
    }


    /**
     * G-204, the "undeclared ⇒ SKIP" arm: a Define that does not declare the dataset at all cannot
     * answer its key variables — the rule SKIPs, as it did before G-204. (Until 2026-10-24 this
     * test read "declares ZERO key variables ⇒ SKIP" over the same stub; the stub declares no
     * dataset, so it always was the undeclared case — the declared, keyless case is the next test.)
     */
    @Test
    void defineKeyVariables_skipsWhenTheDefineDoesNotDeclareTheDataset() throws IOException
    {
        IDataTable lb = MockTable.of().name("LB").col("STUDYID", "S1").col("USUBJID", "S1-001")
                .build();

        // StubMetadataProvider serves the MetadataProvider defaults: no dataset declared, no keys.
        StubMetadataProvider undeclaring = new StubMetadataProvider();
        assertFalse(undeclaring.declaresDataset("LB"), "the stub declares no dataset");
        RuleExecutionResult r = RuleRunnerCalls.execute(rule(KEY_VARIABLES_RULE, "K1"), lb,
                _ -> null, "LB", null, null, undeclaring);
        assertTrue(r.isSkipped(), "undeclared dataset -> rule SKIPPED");
        // Wave 4 (D-W4-8): the function's DEFINE arm — the message names the function.
        assertEquals("Rule skipped — Define-XML returned no data for define_key_variables",
                r.getStatusMessage());
        assertFalse(r.hasViolations(), "a SKIPPED rule reports no violations");
        // A real Define that declares another dataset only is the same case.
        RuleExecutionResult other = RuleRunnerCalls.execute(rule(KEY_VARIABLES_RULE, "K1"), lb,
                _ -> null, "LB", null, null, dmDefine);
        assertTrue(other.isSkipped(), "LB is not in a DM-only Define -> rule SKIPPED");
    }


    /**
     * G-204: a Define that DECLARES the dataset but gives no ItemRef a KeySequence answers the
     * empty list — the rule executes, {@code not empty($keys)} is false, nothing fires. Red before
     * G-204 (the rule SKIPped).
     */
    @Test
    void defineKeyVariables_answersTheEmptyListForADeclaredDatasetWithoutKeys() throws IOException
    {
        IDataTable lb = MockTable.of().name("LB").col("STUDYID", "S1").col("USUBJID", "S1-001")
                .col("LBTESTCD", "ALB").build();

        assertTrue(lbNoKeysDefine.declaresDataset("LB"));
        assertTrue(lbNoKeysDefine.getKeyVariables("LB").isEmpty());
        RuleExecutionResult r = RuleRunnerCalls.execute(rule(KEY_VARIABLES_RULE, "K1"), lb,
                _ -> null, "LB", null, null, lbNoKeysDefine);
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
        assertFalse(r.hasViolations(), "not empty([]) is false -> silent, not skipped");

        // The 3026 shape reads the empty answer as its finding.
        RuleExecutionResult noKeys = RuleRunnerCalls.execute(rule(NO_KEYS_RULE, "N1"), lb,
                _ -> null, "LB", null, null, lbNoKeysDefine);
        assertEquals(RuleExecutionStatus.EXECUTED, noKeys.getStatus(), noKeys.getStatusMessage());
        assertEquals(1, noKeys.getViolationCount(), "a declared dataset without keys is reported");
        assertEquals("[]", noKeys.getViolations().get(0).getValues().get("$keys"));
        // … and stays silent where keys are declared.
        RuleExecutionResult keyed = RuleRunnerCalls.execute(rule(NO_KEYS_RULE, "N1"), lb, _ -> null,
                "LB", null, null, lbDefine);
        assertEquals(RuleExecutionStatus.EXECUTED, keyed.getStatus(), keyed.getStatusMessage());
        assertFalse(keyed.hasViolations());
    }


    /**
     * G-204, review M1: the declaration is read by Name OR Domain (the resolution
     * {@code getKeyVariables} uses). A dataset evaluated as domain LB whose only declaration is the
     * split {@code LBCH} ({@code Domain="LB"}) without keys answers {@code []}, not SKIP.
     */
    @Test
    void defineKeyVariables_aSplitDatasetDeclaredByDomainWithoutKeysAnswersTheEmptyList()
        throws IOException
    {
        IDataTable lbch = MockTable.of().name("LBCH").col("STUDYID", "S1").col("DOMAIN", "LB")
                .col("USUBJID", "S1-001").build();

        assertTrue(lbchSplitDefine.declaresDataset("LB"), "declared through Domain=\"LB\"");
        assertTrue(lbchSplitDefine.declaresDataset("LBCH"), "declared by Name");
        assertFalse(lbchSplitDefine.declaresDataset("DM"));
        RuleExecutionResult r = RuleRunnerCalls.execute(rule(NO_KEYS_RULE, "N1"), lbch, _ -> null,
                "LB", null, null, lbchSplitDefine);
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
        assertEquals(1, r.getViolationCount(), "LBCH is declared (by Domain) without keys");
    }


    /**
     * J-a fold R4 LOW: the split datasets of one domain each have their own ItemGroupDef (QSCG and
     * QSMM, both {@code Domain="QS"}); a QSMM table is asked about by its OWN name first and reads
     * QSMM's key variables and declared variables — asking by the domain alone handed it the first
     * QS group's (QSCG's). The domain stays the fallback for a dataset declared only by Domain.
     */
    @Test
    void defineKeyVariables_aSplitDatasetReadsItsOwnItemGroupBeforeTheDomains() throws IOException
    {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <ODM xmlns:def="http://www.cdisc.org/ns/def/v2.0" ODMVersion="1.3.2"
                     FileType="Snapshot" FileOID="DEF.SPLITQS" CreationDateTime="2026-01-01T00:00:00">
                  <Study OID="S1">
                    <MetaDataVersion OID="MDV.1" Name="Split QS" DefineVersion="2.0.0"
                                     StandardName="SDTM-IG" StandardVersion="3.4">
                      <ItemGroupDef OID="IG.QSCG" Name="QSCG" Domain="QS" Repeating="Yes"
                                    Purpose="Tabulation" SASDatasetName="QSCG">
                        <ItemRef ItemOID="IT.QS.USUBJID" OrderNumber="1" Mandatory="Yes" KeySequence="1"/>
                        <ItemRef ItemOID="IT.QS.QSCAT" OrderNumber="2" Mandatory="Yes" KeySequence="2"/>
                      </ItemGroupDef>
                      <ItemGroupDef OID="IG.QSMM" Name="QSMM" Domain="QS" Repeating="Yes"
                                    Purpose="Tabulation" SASDatasetName="QSMM">
                        <ItemRef ItemOID="IT.QS.USUBJID" OrderNumber="1" Mandatory="Yes" KeySequence="1"/>
                        <ItemRef ItemOID="IT.QS.QSTESTCD" OrderNumber="2" Mandatory="Yes" KeySequence="2"/>
                        <ItemRef ItemOID="IT.QS.QSDTC" OrderNumber="3" Mandatory="Yes" KeySequence="3"/>
                      </ItemGroupDef>
                      <ItemDef OID="IT.QS.USUBJID" Name="USUBJID" DataType="text" Length="20"/>
                      <ItemDef OID="IT.QS.QSCAT" Name="QSCAT" DataType="text" Length="40"/>
                      <ItemDef OID="IT.QS.QSTESTCD" Name="QSTESTCD" DataType="text" Length="8"/>
                      <ItemDef OID="IT.QS.QSDTC" Name="QSDTC" DataType="text" Length="19"/>
                    </MetaDataVersion>
                  </Study>
                </ODM>
                """;
        ODM odm;
        try (InputStream in = new java.io.ByteArrayInputStream(
                xml.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
        {
            odm = new DefineXmlParser().parse(in);
        }
        MetadataProvider splitQs = new DefineXmlMetadataProvider(new OdmDefineXMLProvider(odm),
                null);
        IDataTable qsmm = MockTable.of().name("QSMM").col("STUDYID", "S1").col("DOMAIN", "QS")
                .col("USUBJID", "S1-001").col("QSTESTCD", "MMSE01").build();
        RuleExecutionResult keys = RuleRunnerCalls.execute(rule(KEY_VARIABLES_RULE, "K1"), qsmm,
                _ -> null, "QS", null, null, splitQs);
        assertEquals(RuleExecutionStatus.EXECUTED, keys.getStatus(), keys.getStatusMessage());
        assertEquals("[USUBJID, QSTESTCD, QSDTC]",
                keys.getViolations().get(0).getValues().get("$keys"),
                "QSMM's own key variables, not QSCG's [USUBJID, QSCAT]");
        RuleExecutionResult names = RuleRunnerCalls.execute(rule(VARIABLE_NAMES_RULE, "V1"), qsmm,
                _ -> null, "QS", null, null, splitQs);
        assertEquals("[USUBJID, QSTESTCD, QSDTC]",
                names.getViolations().get(0).getValues().get("$declared"));
        // the domain fallback: a table named like no ItemGroupDef is read through its domain
        IDataTable qs = MockTable.of().name("QSXX").col("STUDYID", "S1").col("DOMAIN", "QS")
                .col("USUBJID", "S1-001").build();
        RuleExecutionResult fallback = RuleRunnerCalls.execute(rule(KEY_VARIABLES_RULE, "K1"), qs,
                _ -> null, "QS", null, null, splitQs);
        assertEquals("[USUBJID, QSCAT]", fallback.getViolations().get(0).getValues().get("$keys"),
                "the first ItemGroupDef of domain QS");
    }


    /** G-204: the declaration answers through every provider shape the engine wires. */
    @Test
    void declaresDataset_answersThroughTheProviderShapes()
    {
        // The direct ODM provider, Name or Domain.
        assertTrue(lbDefine.declaresDataset("LB"));
        assertFalse(lbDefine.declaresDataset("AE"));
        // The ODM-first adapter with a fallback that knows nothing: the ODM's answer.
        MetadataProvider withStubFallback = new DefineXmlMetadataProvider(
                new OdmDefineXMLProvider(odm("/define/define-keys-e2e.xml")),
                new StubMetadataProvider());
        assertTrue(withStubFallback.declaresDataset("LB"));
        assertFalse(withStubFallback.declaresDataset("AE"));
        // The companion decorator delegates (the guard test demands it; this measures it).
        MetadataProvider companion = new net.cumba.corej.core.metadata.CompanionDomainsProvider(
                lbDefine, new StubMetadataProvider());
        assertTrue(companion.declaresDataset("LB"));
        assertFalse(companion.declaresDataset("AE"));
        // A Library / datatable provider is no Define: the interface default, false.
        assertFalse(new StubMetadataProvider().declaresDataset("LB"));
    }


    private static ODM odm(String resource)
    {
        try
        {
            return parse(resource);
        }
        catch (IOException e)
        {
            throw new java.io.UncheckedIOException(e);
        }
    }


    @Test
    void defineKeyVariables_skipsWithoutADefine() throws IOException
    {
        IDataTable lb = MockTable.of().name("LB").col("STUDYID", "S1").build();

        RuleExecutionResult r = RuleRunnerCalls.execute(rule(KEY_VARIABLES_RULE, "K1"), lb,
                _ -> null, "LB", null, null, null);
        assertTrue(r.isSkipped(), "no Define-XML -> rule SKIPPED");
        assertFalse(r.hasViolations(), "a SKIPPED rule reports no violations");
    }
}
