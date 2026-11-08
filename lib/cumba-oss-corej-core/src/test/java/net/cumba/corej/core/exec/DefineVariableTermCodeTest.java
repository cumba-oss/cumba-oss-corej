package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.MetadataExprScan;
import net.cumba.corej.core.expr.eval.MetadataLevel;
import net.cumba.corej.core.metadata.DefineXmlMetadataProvider;
import net.cumba.corej.core.metadata.OdmDefineXMLProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * {@code define_variable_term_code([name])} — {@code PLAN-corej-engine-pack-l-gaps} P5, EG-FSC-03
 * (EP-D6): per record, the NCI C-code of the record's value of {@code name} through the codelist
 * the <b>study's define</b> binds to the variable — the {@code CodeListItem} /
 * {@code EnumeratedItem}'s {@code nci:ExtCodeID} alias, else the term looked up in the bound CT
 * codelist the define codelist's own {@code nci:ExtCodeID} alias names. Missing when the value is
 * empty, is not a term of the define's codelist (the define governs; an out-of-codelist value is
 * another rule's concern), when the define binds no codelist to the variable, and when neither leg
 * knows a code. Never the Library's variable codelist, which the store does not bind for the CT2003
 * target variables (EP-D6, §10.2). Consumer: {@code PMDA-CT2003-A} (P10), the ADaM tab of PMDA
 * CT2003 — paired code / decode values carrying the same CDISC CT code.
 */
class DefineVariableTermCodeTest
{

    /** An ADaM ADLB define: PARAMCD / PARAM bound to sponsor copies of LBTESTCD / LBTEST. */
    private static final String DEFINE = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ODM xmlns="http://www.cdisc.org/ns/odm/v1.3" xmlns:def="http://www.cdisc.org/ns/def/v2.1"
                 ODMVersion="1.3.2" FileType="Snapshot" FileOID="DEF.TC"
                 CreationDateTime="2026-01-01T00:00:00">
              <Study OID="S1">
                <MetaDataVersion OID="MDV.1" Name="Term codes" def:DefineVersion="2.1.0">
                  <ItemGroupDef OID="IG.ADLB" Name="ADLB" Repeating="Yes" Purpose="Analysis">
                    <ItemRef ItemOID="IT.PARAMCD" Mandatory="Yes" OrderNumber="1"/>
                    <ItemRef ItemOID="IT.PARAM" Mandatory="Yes" OrderNumber="2"/>
                    <ItemRef ItemOID="IT.DTYPE" Mandatory="No" OrderNumber="3"/>
                    <ItemRef ItemOID="IT.AVALC" Mandatory="No" OrderNumber="4"/>
                  </ItemGroupDef>
                  <ItemDef OID="IT.PARAMCD" Name="PARAMCD" DataType="text" Length="8">
                    <CodeListRef CodeListOID="CL.PARAMCD"/>
                  </ItemDef>
                  <ItemDef OID="IT.PARAM" Name="PARAM" DataType="text" Length="40">
                    <CodeListRef CodeListOID="CL.PARAM"/>
                  </ItemDef>
                  <ItemDef OID="IT.DTYPE" Name="DTYPE" DataType="text" Length="8">
                    <CodeListRef CodeListOID="CL.DTYPE"/>
                  </ItemDef>
                  <ItemDef OID="IT.AVALC" Name="AVALC" DataType="text" Length="8"/>
                  <CodeList OID="CL.PARAMCD" Name="Parameter Code" DataType="text">
                    <CodeListItem CodedValue="ALB">
                      <Decode><TranslatedText xml:lang="en">Albumin</TranslatedText></Decode>
                      <Alias Context="nci:ExtCodeID" Name="C64431"/>
                    </CodeListItem>
                    <CodeListItem CodedValue="GLUC">
                      <Decode><TranslatedText xml:lang="en">Glucose</TranslatedText></Decode>
                    </CodeListItem>
                    <CodeListItem CodedValue="SPONS">
                      <Decode><TranslatedText xml:lang="en">Sponsor Param</TranslatedText></Decode>
                    </CodeListItem>
                    <Alias Context="nci:ExtCodeID" Name="C65047"/>
                  </CodeList>
                  <CodeList OID="CL.PARAM" Name="Parameter" DataType="text">
                    <EnumeratedItem CodedValue="Albumin">
                      <Alias Context="nci:ExtCodeID" Name="C64431"/>
                    </EnumeratedItem>
                    <EnumeratedItem CodedValue="Glucose">
                      <Alias Context="nci:ExtCodeID" Name="C105585"/>
                    </EnumeratedItem>
                    <EnumeratedItem CodedValue="Sponsor Param"/>
                  </CodeList>
                  <CodeList OID="CL.DTYPE" Name="Derivation Type" DataType="text">
                    <EnumeratedItem CodedValue="LOCF">
                      <Alias Context="nci:ExtCodeID" Name="C122284"/>
                    </EnumeratedItem>
                  </CodeList>
                </MetaDataVersion>
              </Study>
            </ODM>
            """;

    private static MetadataProvider define;

    /**
     * The bound CT's LBTESTCD (C65047): GLUC's code, and an XYZ term the define's codelist does not
     * hold (the define governs: XYZ stays missing).
     */
    private static final MetadataProvider LIBRARY = new StubMetadataProvider().codelistTermCcodes(
            "C65047", Map.of("ALB", "C64431", "GLUC", "C105585", "XYZ", "C99999"));

    @BeforeAll
    static void load() throws IOException
    {
        try (InputStream in = new ByteArrayInputStream(DEFINE.getBytes(StandardCharsets.UTF_8)))
        {
            define = new DefineXmlMetadataProvider(
                    new OdmDefineXMLProvider(new DefineXmlParser().parse(in)), null);
        }
    }


    /**
     * Rows: 0 ALB / Albumin (both item aliases), 1 GLUC / Glucose (GLUC through the bound CT), 2
     * GLUC / Albumin (a mismatch), 3 SPONS / Sponsor Param (no code anywhere), 4 an empty code, 5
     * XYZ (not a term of the define's codelist, though the CT holds it).
     */
    private static IDataTable adlb()
    {
        return MockTable.of().name("ADLB").col("PARAMCD", "ALB", "GLUC", "GLUC", "SPONS", "", "XYZ")
                .col("PARAM", "Albumin", "Glucose", "Albumin", "Sponsor Param", "", "Albumin")
                .col("DTYPE", "LOCF", "", "", "", "", "").col("AVALC", "1", "2", "3", "4", "5", "6")
                .build();
    }


    private static Rule rule(String expression) throws IOException
    {
        String json = "{\"Core\":{\"Id\":\"T-TC\"},\"Sensitivity\":\"Record\","
                + "\"Scope\":{\"Domains\":{\"Include\":[\"ADLB\"]}},\"Check\":{\"expression\":\""
                + expression.replace("\"", "\\\"") + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"PARAMCD\"]}}";
        Rule r = RulePackageLoader.loadFromString("{\"rules\":{\"T-TC\":" + json + "}}").getRules()
                .get("T-TC");
        assertNotNull(r);
        assertNull(r.getLoadError(), r.getLoadError());
        return r;
    }


    private static RuleExecutionResult run(String expression, @Nullable MetadataProvider library,
            @Nullable MetadataProvider def)
        throws IOException
    {
        return RuleRunnerCalls.execute(rule(expression), adlb(), _ -> null, "ADLB", library, null,
                def);
    }


    /** The rows a record-level verdict fired on. */
    private static Set<Long> rows(RuleExecutionResult result)
    {
        assertFalse(result.isSkipped(), String.valueOf(result.getStatusMessage()));
        Set<Long> rows = new TreeSet<>();
        for (Violation v : result.getViolations())
        {
            assertFalse(v.getValues().containsKey("__error__"), v.toString());
            rows.add(v.getRow());
        }
        return rows;
    }


    @Test
    void theItemAliasAnswersFirstAndTheBoundCtFillsTheRest() throws IOException
    {
        assertEquals(Set.of(0L),
                rows(run("define_variable_term_code(PARAMCD) == \"C64431\"", LIBRARY, define)),
                "ALB: the CodeListItem alias");
        assertEquals(Set.of(1L, 2L),
                rows(run("define_variable_term_code(PARAMCD) == \"C105585\"", LIBRARY, define)),
                "GLUC: no item alias, the bound CT codelist C65047 holds it");
        assertEquals(Set.of(1L),
                rows(run("define_variable_term_code(PARAM) == \"C105585\"", LIBRARY, define)),
                "an EnumeratedItem alias");
    }


    @Test
    void missingForAnEmptyValueAnUncodedTermAndATermTheDefineDoesNotHold() throws IOException
    {
        assertEquals(Set.of(3L, 4L, 5L),
                rows(run("empty(define_variable_term_code(PARAMCD))", LIBRARY, define)),
                "SPONS has no code, row 4 is empty, XYZ is not a term of the define's codelist");
        assertEquals(Set.of(0L, 1L, 2L, 3L, 4L, 5L),
                rows(run("empty(define_variable_term_code(AVALC))", LIBRARY, define)),
                "a variable the define binds no codelist to");
    }


    /** Bound CT only (memory "bound CT only"): no library, the CT leg is inert, the alias stays. */
    @Test
    void withoutALibraryOnlyTheDefineAliasesAnswer() throws IOException
    {
        assertEquals(Set.of(0L),
                rows(run("define_variable_term_code(PARAMCD) == \"C64431\"", null, define)));
        assertEquals(Set.of(),
                rows(run("define_variable_term_code(PARAMCD) == \"C105585\"", null, define)),
                "GLUC needs the bound CT");
        assertEquals(Set.of(1L, 2L, 3L, 4L, 5L),
                rows(run("empty(define_variable_term_code(PARAMCD))", null, define)));
    }


    /** The PMDA-CT2003-A shape: paired code / decode values whose CT codes differ. */
    @Test
    void theCodePairShapeFiresOnTheMismatchOnly() throws IOException
    {
        String check = "not empty(define_variable_term_code(PARAMCD))"
                + " and not empty(define_variable_term_code(PARAM))"
                + " and define_variable_term_code(PARAMCD) != define_variable_term_code(PARAM)";
        assertEquals(Set.of(2L), rows(run(check, LIBRARY, define)), "GLUC / Albumin");
    }


    @Test
    void theNameFormsReadTheSameVariable() throws IOException
    {
        assertEquals(Set.of(0L),
                rows(run("define_variable_term_code(\"DTYPE\") == \"C122284\"", LIBRARY, define)),
                "a string literal names the column");
        assertEquals(Set.of(0L),
                rows(run("define_variable_term_code(DTYPE) == \"C122284\"", LIBRARY, define)));
        assertEquals(Set.of(0L),
                rows(run("define_variable_term_code(varname()) == \"C122284\"", LIBRARY, define)),
                "the cursor form: only DTYPE's LOCF carries the code");
    }


    @Test
    void itNeedsTheDefineAndSkipsWithoutOne() throws IOException
    {
        assertEquals(Set.of(MetadataLevel.DEFINE),
                MetadataExprScan.providerLevelsUsed(
                        CheckExpressionParser.parse("empty(define_variable_term_code(PARAMCD))")),
                "define_variable_term_code needs the DEFINE provider");
        assertTrue(
                run("define_variable_term_code(PARAMCD) == \"C64431\"", LIBRARY, null).isSkipped(),
                "no Define-XML -> SKIPPED");
    }


    @Test
    void aQualifiedNameIsRefused() throws IOException
    {
        RuleExecutionResult result = RuleRunnerCalls.execute(
                RulePackageLoader.loadFromString("{\"rules\":{\"T-TC\":{\"Core\":{\"Id\":\"T-TC\"},"
                        + "\"Scope\":{\"Domains\":{\"Include\":[\"ADLB\"]}},\"Check\":{"
                        + "\"expression\":\"define_variable_term_code(\\\"DM.SEX\\\") == \\\"x\\\"\"},"
                        + "\"Outcome\":{\"Message\":\"m\"}}}}").getRules().get("T-TC"),
                adlb(), _ -> null, "ADLB", LIBRARY, null, define);
        List<String> errors = result.getViolations().stream()
                .map(v -> String.valueOf(v.getValues().get("__error__"))).toList();
        assertFalse(errors.isEmpty(), "a qualified name is a rule error, never an answer");
        assertTrue(errors.get(0).contains("never qualified"), errors.get(0));
    }
}
