package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import net.cumba.cdisc.define.DefineSupport;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.cdisc.define.ODM;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleExecutionStatus;
import net.cumba.corej.core.exec.RuleRunnerCalls;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.provider.define.metadata.DefineMetadataLibrary;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-corej-engine-gaps-send} G-203: the direct (ODM) Define-XML provider serves a
 * dataset's {@code label}, {@code className} and {@code datasetStructure} — the keys
 * {@code ds_label} / {@code ds_class} / {@code ds_structure} read at {@code DEFINE} — and not only
 * {@code name} / {@code domain}. Until 2026-10-24 those three keys came from the datatable-backed
 * fallback alone, so the {@code .cdt} harness ({@code DefineXmlMetadataProvider(parsed, null)}) and
 * a production run whose manager serves no metadata library read nothing at the dataset level.
 *
 * <p>
 * Production keeps the fallback's answer ({@code DefineXmlMetadataProvider.getDatasetMetadata}
 * prefers it), so "production answers do not move" is true only if the direct and the datatable
 * answers agree. The parity rows below measure that on the divergence points the plan names — a
 * {@code Description} with several {@code TranslatedText}s, the Define-XML 1.0 {@code Label}
 * attribute, the 2.0 {@code def:Class} attribute against the 2.1 {@code <def:Class>} element — with
 * the real datatable define library ({@link DefineMetadataLibrary}) as the other side.
 * </p>
 */
class OdmDefineXMLProviderDatasetMetadataTest
{

    /** Define-XML 2.0: the class is the {@code def:Class} attribute; two translated texts. */
    private static final String DEFINE_20 = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ODM xmlns:def="http://www.cdisc.org/ns/def/v2.0" ODMVersion="1.3.2"
                 FileType="Snapshot" FileOID="DEF.G203.20" CreationDateTime="2026-01-01T00:00:00">
              <Study OID="S1">
                <MetaDataVersion OID="MDV.1" Name="G-203 2.0" def:DefineVersion="2.0.0"
                                 def:StandardName="SDTM-IG" def:StandardVersion="3.4">
                  <ItemGroupDef OID="IG.AE" Name="AE" Domain="AE" Repeating="Yes" Purpose="Tabulation"
                                SASDatasetName="AE" def:Class="EVENTS"
                                def:Structure="One record per adverse event per subject">
                    <Description>
                      <TranslatedText xml:lang="en">Adverse Events</TranslatedText>
                      <TranslatedText xml:lang="de">Unerwuenschte Ereignisse</TranslatedText>
                    </Description>
                    <ItemRef ItemOID="IT.AE.AETERM" OrderNumber="1" Mandatory="Yes"/>
                  </ItemGroupDef>
                  <ItemGroupDef OID="IG.LBCH" Name="LBCH" Domain="LB" Repeating="Yes"
                                Purpose="Tabulation" SASDatasetName="LBCH" def:Class="FINDINGS"
                                def:Structure="">
                    <Description><TranslatedText xml:lang="en">Laboratory (Chemistry)</TranslatedText></Description>
                    <ItemRef ItemOID="IT.AE.AETERM" OrderNumber="1" Mandatory="Yes"/>
                  </ItemGroupDef>
                  <ItemGroupDef OID="IG.XX" Name="XX" Domain="XX" Repeating="Yes" Purpose="Tabulation"
                                SASDatasetName="XX">
                    <ItemRef ItemOID="IT.AE.AETERM" OrderNumber="1" Mandatory="Yes"/>
                  </ItemGroupDef>
                  <ItemDef OID="IT.AE.AETERM" Name="AETERM" DataType="text" Length="200">
                    <Description><TranslatedText xml:lang="en">Reported Term</TranslatedText></Description>
                  </ItemDef>
                </MetaDataVersion>
              </Study>
            </ODM>
            """;

    /** Define-XML 2.1: the class is the {@code <def:Class>} element; a 1.0-style Label too. */
    private static final String DEFINE_21 = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ODM xmlns:def="http://www.cdisc.org/ns/def/v2.1" ODMVersion="1.3.2"
                 FileType="Snapshot" FileOID="DEF.G203.21" CreationDateTime="2026-01-01T00:00:00">
              <Study OID="S1">
                <MetaDataVersion OID="MDV.1" Name="G-203 2.1" def:DefineVersion="2.1.0">
                  <ItemGroupDef OID="IG.ADTTE" Name="ADTTE" Repeating="Yes" Purpose="Analysis"
                                def:Structure="One record per subject per parameter">
                    <Description><TranslatedText xml:lang="en">Time to Event Analysis</TranslatedText></Description>
                    <def:Class Name="BASIC DATA STRUCTURE">
                      <def:SubClass Name="TIME-TO-EVENT"/>
                    </def:Class>
                    <ItemRef ItemOID="IT.X" OrderNumber="1" Mandatory="Yes"/>
                  </ItemGroupDef>
                  <ItemGroupDef OID="IG.ADSL" Name="ADSL" Repeating="No" Purpose="Analysis"
                                Label="Subject-Level Analysis Dataset"
                                def:Structure="One record per subject">
                    <Description><TranslatedText xml:lang="en">Subject Level (description)</TranslatedText></Description>
                    <def:Class Name="SUBJECT LEVEL ANALYSIS DATASET"/>
                    <ItemRef ItemOID="IT.X" OrderNumber="1" Mandatory="Yes"/>
                  </ItemGroupDef>
                  <ItemDef OID="IT.X" Name="USUBJID" DataType="text" Length="20"/>
                </MetaDataVersion>
              </Study>
            </ODM>
            """;

    private static final List<String> DATASET_KEYS = List.of("name", "label", "className",
            "datasetStructure");

    private static ODM parse(String xml) throws IOException
    {
        try (InputStream in = new ByteArrayInputStream(
                xml.strip().getBytes(StandardCharsets.UTF_8)))
        {
            return new DefineXmlParser().parse(in);
        }
    }


    /** The datatable-backed define provider over the same parsed model — production's fallback. */
    private static MetadataProvider datatable(ODM odm)
    {
        return MetadataLibraryProvider.forDefine(DefineMetadataLibrary
                .from(new DefineSupport(URI.create("memory:/define.xml"), odm)));
    }

    // ------------------------------------------------------------------ the direct reads


    @Test
    @DisplayName("2.0: label (first TranslatedText), className (def:Class attribute), structure")
    void defineTwoZero_servesTheThreeDatasetKeys() throws IOException
    {
        Map<String, String> ae = new OdmDefineXMLProvider(parse(DEFINE_20))
                .getDatasetMetadata("AE");
        assertEquals("AE", ae.get("name"));
        assertEquals("AE", ae.get("domain"));
        assertEquals("Adverse Events", ae.get("label"),
                "the first TranslatedText, as for an ItemDef");
        assertEquals("EVENTS", ae.get("className"));
        assertEquals("One record per adverse event per subject", ae.get("datasetStructure"));
    }


    @Test
    @DisplayName("2.1: className is the <def:Class> element; the Label attribute wins over the Description")
    void defineTwoOne_servesTheClassElementAndTheLabelAttribute() throws IOException
    {
        OdmDefineXMLProvider p = new OdmDefineXMLProvider(parse(DEFINE_21));
        Map<String, String> adtte = p.getDatasetMetadata("ADTTE");
        assertEquals("BASIC DATA STRUCTURE", adtte.get("className"));
        assertEquals("Time to Event Analysis", adtte.get("label"));
        assertEquals("One record per subject per parameter", adtte.get("datasetStructure"));
        // The 1.0-style Label attribute is the datatable library's first choice; mirrored here.
        assertEquals("Subject-Level Analysis Dataset", p.getDatasetMetadata("ADSL").get("label"));
        assertEquals("SUBJECT LEVEL ANALYSIS DATASET",
                p.getDatasetMetadata("ADSL").get("className"));
    }


    @Test
    @DisplayName("empty or absent values are omitted, as the datatable fallback omits them")
    void blankAndAbsentValuesAreOmitted() throws IOException
    {
        OdmDefineXMLProvider p = new OdmDefineXMLProvider(parse(DEFINE_20));
        Map<String, String> lbch = p.getDatasetMetadata("LBCH");
        assertFalse(lbch.containsKey("datasetStructure"), "an empty def:Structure is no answer");
        assertEquals("FINDINGS", lbch.get("className"));
        Map<String, String> xx = p.getDatasetMetadata("XX");
        assertEquals(Map.of("name", "XX", "domain", "XX"), xx,
                "no Description, no class, no structure -> only name and domain");
        assertTrue(p.getDatasetMetadata("NOPE").isEmpty(), "an undeclared dataset stays empty");
    }


    @Test
    @DisplayName("a split dataset is found by its Domain, as getKeyVariables finds it")
    void aSplitDatasetResolvesByDomain() throws IOException
    {
        OdmDefineXMLProvider p = new OdmDefineXMLProvider(parse(DEFINE_20));
        assertEquals("Laboratory (Chemistry)", p.getDatasetMetadata("LB").get("label"));
        assertEquals("LBCH", p.getDatasetMetadata("LB").get("name"));
    }

    // ------------------------------------------------------------------ parity with the fallback


    @Test
    @DisplayName("parity: the direct answer equals the datatable fallback's on every divergence point")
    void directAndDatatableAnswersAgree() throws IOException
    {
        for (String xml : List.of(DEFINE_20, DEFINE_21))
        {
            ODM odm = parse(xml);
            OdmDefineXMLProvider direct = new OdmDefineXMLProvider(odm);
            MetadataProvider withFallback = new DefineXmlMetadataProvider(direct, datatable(odm));
            MetadataProvider withoutFallback = new DefineXmlMetadataProvider(direct, null);
            for (String dataset : direct.getDatasetNames())
            {
                Map<String, String> production = withFallback.getDatasetMetadata(dataset);
                Map<String, String> harness = withoutFallback.getDatasetMetadata(dataset);
                assertFalse(production.isEmpty(), dataset + ": the fallback knows the dataset");
                for (String key : DATASET_KEYS)
                {
                    assertEquals(production.get(key), harness.get(key),
                            dataset + "." + key + " — direct vs datatable define library");
                }
            }
        }
    }


    @Test
    @DisplayName("the fallback's precedence is unchanged: with one wired, its map is the answer")
    void theFallbackStillAnswersFirst() throws IOException
    {
        ODM odm = parse(DEFINE_20);
        MetadataProvider fallback = datatable(odm);
        MetadataProvider p = new DefineXmlMetadataProvider(new OdmDefineXMLProvider(odm), fallback);
        assertEquals(fallback.getDatasetMetadata("AE"), p.getDatasetMetadata("AE"));
        assertNull(p.getDatasetMetadata("AE").get("domain"),
                "the datatable map carries no domain key — proof the fallback answered");
    }

    // ------------------------------------------------------------------ through the engine

    /** FDA-SD1325's shape: the dataset label against the Define-XML's. */
    private static final String LABEL_RULE = """
            {"rules":{"L1":{"Core":{"Id":"T-DS-LABEL-DEFINE"},"Sensitivity":"Dataset",
             "Scope":{"Domains":{"Include":["ALL"]}},
             "Check":{"expression":"not empty(ds_label(\\"DEFINE\\")) and ds_label() != ds_label(\\"DEFINE\\")"},
             "Outcome":{"Message":"m","Output_Variables":["AETERM"]}}}}""";

    @Test
    @DisplayName("ds_label(\"DEFINE\") reads the direct provider when no fallback is wired (the harness)")
    void dsLabelAtDefineReadsTheDirectProviderWithoutAFallback() throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString(LABEL_RULE).getRules().get("L1");
        assertNull(rule.getLoadError(), rule.getLoadError());
        IDataTable ae = MockTable.of().name("AE").label("Adverse Event Data").col("AETERM", "x")
                .build();
        MetadataProvider define = new DefineXmlMetadataProvider(
                new OdmDefineXMLProvider(parse(DEFINE_20)), null);

        RuleExecutionResult r = RuleRunnerCalls.execute(rule, ae, _ -> null, "AE", null, null,
                define);
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
        assertEquals(1, r.getViolationCount(),
                "'Adverse Event Data' != the define's 'Adverse Events' -> one dataset finding");
        Map<String, String> reported = r.getViolations().get(0).getValues();
        assertTrue(reported.containsValue("Adverse Events"),
                "the define's label is a reported value: " + reported);

        // The control: a label that agrees with the define is silent.
        IDataTable agreeing = MockTable.of().name("AE").label("Adverse Events").col("AETERM", "x")
                .build();
        RuleExecutionResult silent = RuleRunnerCalls.execute(rule, agreeing, _ -> null, "AE", null,
                null, define);
        assertEquals(RuleExecutionStatus.EXECUTED, silent.getStatus(), silent.getStatusMessage());
        assertFalse(silent.hasViolations());
    }
}
