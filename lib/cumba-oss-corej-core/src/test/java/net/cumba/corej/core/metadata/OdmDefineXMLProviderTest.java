package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.cdisc.define.ODM;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Direct reads of the parsed Define-XML ODM by {@link OdmDefineXMLProvider}: variable metadata
 * (role, ccode, coded codes from {@code CodeList}/{@code Alias}), dataset metadata, codelist terms,
 * and the empty-result contracts for value-level / where-clause / key reads.
 */
class OdmDefineXMLProviderTest
{

    private static OdmDefineXMLProvider provider;

    @BeforeAll
    static void parse() throws IOException
    {
        ODM odm;
        try (InputStream in = OdmDefineXMLProviderTest.class
                .getResourceAsStream("/define/define-itemmeta-e2e.xml"))
        {
            odm = new DefineXmlParser().parse(in);
        }
        provider = new OdmDefineXMLProvider(odm);
    }


    @Test
    void variables_carryRoleCcodeAndCodedCodes()
    {
        List<Map<String, String>> vars = provider.getVariables("DM");
        assertEquals(2, vars.size());

        Map<String, String> age = vars.get(0);
        assertEquals("AGE", age.get("name"));
        assertEquals("Topic", age.get("role"));
        assertEquals("", age.get("ccode"), "AGE has no codelist");
        assertEquals("[]", age.get("codelist_coded_codes"));

        Map<String, String> sex = vars.get(1);
        assertEquals("SEX", sex.get("name"));
        assertEquals("C66731", sex.get("ccode"));
        assertEquals(List.of("C20197", "C16576"),
                DefineMetadataListCodec.decode(sex.get("codelist_coded_codes")));
        // GLOB-CT-005 variant: only the def:ExtendedValue="Yes" item (F) is an extension.
        assertEquals(List.of("F"),
                DefineMetadataListCodec.decode(sex.get("codelist_extended_values")));
        assertEquals("[]", vars.get(0).get("codelist_extended_values"),
                "no codelist -> empty extended list");
    }


    /**
     * T2 E-L3 ({@code PLAN-corej-engine-pack-l-gaps}): the variables of a dataset are built once
     * per provider (one run) — every per-variable define read walks them, and each walk rebuilt
     * every variable's map — and the shared answer is unmodifiable, so no reader can change
     * another's.
     */
    @Test
    void variables_areBuiltOncePerDatasetAndUnmodifiable()
    {
        List<Map<String, String>> first = provider.getVariables("DM");
        assertSame(first, provider.getVariables("DM"), "the same answer, not a rebuilt one");
        assertThrows(UnsupportedOperationException.class, () -> first.add(Map.of()));
        assertThrows(UnsupportedOperationException.class, () -> first.get(0).put("name", "X"));
        assertEquals("AGE", provider.getVariables("DM").get(0).get("name"));
        assertSame(provider.getVariables("NOPE"), provider.getVariables("NOPE"));
    }


    /**
     * An ItemDef without a Description carries no {@code label} entry at all — never an empty
     * label, which a label check would read as a declared blank (Pack CJ-2 W4).
     */
    @Test
    void variables_withoutADescriptionCarryNoLabel() throws IOException
    {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <ODM xmlns:def="http://www.cdisc.org/ns/def/v2.0" ODMVersion="1.3.2"
                     FileType="Snapshot" FileOID="DEF.NOLABEL" CreationDateTime="2026-01-01T00:00:00">
                  <Study OID="S1">
                    <MetaDataVersion OID="MDV.1" Name="No label" DefineVersion="2.0.0"
                                     StandardName="SDTM-IG" StandardVersion="3.4">
                      <ItemGroupDef OID="IG.DM" Name="DM" Domain="DM" Repeating="No"
                                    Purpose="Tabulation" SASDatasetName="DM">
                        <ItemRef ItemOID="IT.DM.AGE" OrderNumber="1" Mandatory="No"/>
                      </ItemGroupDef>
                      <ItemDef OID="IT.DM.AGE" Name="AGE" DataType="integer" Length="8"/>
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
        Map<String, String> age = new OdmDefineXMLProvider(odm).getVariables("DM").get(0);
        assertEquals("AGE", age.get("name"));
        assertFalse(age.containsKey("label"), age.toString());
        // the control: a described ItemDef carries its first TranslatedText
        assertEquals("Age", provider.getVariables("DM").get(0).get("label"));
    }


    /**
     * J-a fold R4 LOW: two ItemGroupDefs of the same Domain (the split QS datasets QSCG and QSMM)
     * resolve by their own {@code Name} first; the {@code Domain} match is the fallback for a name
     * no ItemGroupDef carries. Before the fold the first ItemGroupDef whose Domain matched won, so
     * QSMM read QSCG's key variables.
     */
    @Test
    void itemGroup_resolvesByExactNameBeforeDomain() throws IOException
    {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <ODM xmlns:def="http://www.cdisc.org/ns/def/v2.0" ODMVersion="1.3.2"
                     FileType="Snapshot" FileOID="DEF.SPLIT" CreationDateTime="2026-01-01T00:00:00">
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
        OdmDefineXMLProvider split = new OdmDefineXMLProvider(odm);
        assertEquals(List.of("USUBJID", "QSTESTCD", "QSDTC"), split.getKeyVariables("QSMM"),
                "QSMM's own ItemGroupDef, not the first one whose Domain is QS");
        assertEquals(List.of("USUBJID", "QSCAT"), split.getKeyVariables("QSCG"));
        assertEquals(List.of("USUBJID", "QSCAT"), split.getKeyVariables("QS"),
                "the Domain fallback: the first ItemGroupDef of the domain");
        assertTrue(split.declaresDataset("QSMM"));
        assertTrue(split.declaresDataset("QS"));
        assertFalse(split.declaresDataset("QSXX"));
    }


    @Test
    void enumeratedItems_carryExtendedValues() throws IOException
    {
        // GLOB-CT-005 variant, EnumeratedItem leg: def:ExtendedValue="Yes" on an EnumeratedItem
        // (the -B twin of the CodeListItem case) is collected the same way; coded values carry
        // both items, extended values only the flagged one. Exact "Yes" match (the Define-XML
        // enumeration; mirrors the Python reader's == "Yes").
        ODM odm;
        try (InputStream in = OdmDefineXMLProviderTest.class
                .getResourceAsStream("/define/define-extended-enum.xml"))
        {
            odm = new DefineXmlParser().parse(in);
        }
        List<Map<String, String>> vars = new OdmDefineXMLProvider(odm).getVariables("VS");
        assertEquals(1, vars.size());
        Map<String, String> vspos = vars.get(0);
        assertEquals(List.of("SUPINE", "HEADSTAND"),
                DefineMetadataListCodec.decode(vspos.get("codelist_coded_values")));
        assertEquals(List.of("HEADSTAND"),
                DefineMetadataListCodec.decode(vspos.get("codelist_extended_values")));
    }


    @Test
    void variables_carryE2DefineAccessors() throws IOException
    {
        ODM odm;
        try (InputStream in = OdmDefineXMLProviderTest.class
                .getResourceAsStream("/define/define-e2-accessors.xml"))
        {
            odm = new DefineXmlParser().parse(in);
        }
        List<Map<String, String>> vars = new OdmDefineXMLProvider(odm).getVariables("DM");
        assertEquals(2, vars.size());

        // AGE: v2.0 ItemDef/@Origin attribute, ItemDef CommentOID, ItemRef MethodOID, no
        // external codelist.
        Map<String, String> age = vars.get(0);
        assertEquals("AGE", age.get("name"));
        assertEquals("Derived", age.get("origin_type"), "ItemDef/@Origin attribute");
        assertEquals("true", age.get("has_comment"), "CommentOID present -> has_comment");
        assertEquals("true", age.get("has_method"), "ItemRef MethodOID present -> has_method");
        // PLAN-stopped-rule-engine-fixes SR1: no def:ValueListRef -> every value-level coverage
        // flag is a real false (the per-variable accessors read them; VarVlmCoverageAccessorTest
        // covers the documented shapes on define-vlm-coverage.xml)
        assertEquals("false", age.get("vlm_has_method"), "no value list -> vlm_has_method false");
        assertEquals("false", age.get("vlm_has_comment"));
        assertEquals("false", age.get("vlm_has_origin"));
        // PLAN-vlm-origin-value-accessor VO1: no value list -> the origin types are the empty list
        assertEquals("[]", age.get("vlm_origin_types"), "no value list -> vlm_origin_types []");
        // PLAN-vlm-unmethoded-origin-accessor VU1: and so are the types without a method
        assertEquals("[]", age.get("vlm_origin_types_without_method"),
                "no value list -> vlm_origin_types_without_method []");
        assertEquals("", age.get("external_dictionary"));
        assertEquals("", age.get("external_dictionary_version"));

        // SEX: no Origin/Comment/Method, bound codelist declares an external dictionary.
        Map<String, String> sex = vars.get(1);
        assertEquals("SEX", sex.get("name"));
        assertEquals("", sex.get("origin_type"), "no Origin -> empty");
        assertEquals("false", sex.get("has_comment"));
        assertEquals("false", sex.get("has_method"));
        assertEquals("MEDDRA", sex.get("external_dictionary"));
        assertEquals("25.0", sex.get("external_dictionary_version"));
    }


    @Test
    void variables_carryVariableLevelCodelistGuardAndCodedValues() throws IOException
    {
        // EC-19: has_codelist true iff the ItemDef binds a CodeListRef; codelist_coded_values is
        // the
        // codelist's enumerated submission values (JSON-encoded), defaulting to [] when no
        // codelist.
        ODM odm;
        try (InputStream in = OdmDefineXMLProviderTest.class
                .getResourceAsStream("/define/define-varcodelist-e2e.xml"))
        {
            odm = new DefineXmlParser().parse(in);
        }
        List<Map<String, String>> vars = new OdmDefineXMLProvider(odm).getVariables("DM");
        assertEquals(2, vars.size());

        Map<String, String> sex = vars.get(0);
        assertEquals("SEX", sex.get("name"));
        assertEquals("true", sex.get("has_codelist"),
                "ItemDef CodeListRef present -> has_codelist");
        assertEquals(List.of("M", "F"),
                DefineMetadataListCodec.decode(sex.get("codelist_coded_values")));

        Map<String, String> age = vars.get(1);
        assertEquals("AGE", age.get("name"));
        assertEquals("false", age.get("has_codelist"), "no CodeListRef -> has_codelist false");
        assertEquals("[]", age.get("codelist_coded_values"));
    }


    @Test
    void datasetMetadataAndNames()
    {
        assertEquals(List.of("DM"), provider.getDatasetNames());
        Map<String, String> dm = provider.getDatasetMetadata("DM");
        assertEquals("DM", dm.get("name"));
        assertEquals("DM", dm.get("domain"));
    }


    @Test
    void codelistTerms_returnsCodedValues()
    {
        List<String> coded = provider.getCodelistTerms("CL.SEX").stream()
                .map(t -> t.get("codedValue")).toList();
        assertEquals(List.of("M", "F"), coded);
    }


    @Test
    void emptyContracts()
    {
        assertTrue(provider.getVariables("NOPE").isEmpty(), "unknown domain -> no variables");
        assertTrue(provider.getKeyVariables("DM").isEmpty());
        assertTrue(provider.getCodelistTerms("CL.UNKNOWN").isEmpty());
        assertTrue(provider.getDatasetMetadata("NOPE").isEmpty());
    }


    @Test
    void variables_carryCodeDecodeMap() throws IOException
    {
        // Fix #123: codelist_code_decode carries the ItemDef codelist's CodedValue -> Decode
        // mapping, and is "{}" wherever there is nothing to compare against.
        ODM odm;
        try (InputStream in = OdmDefineXMLProviderTest.class
                .getResourceAsStream("/define/define-vardecode-e2e.xml"))
        {
            odm = new DefineXmlParser().parse(in);
        }
        Map<String, Map<String, String>> byName = new java.util.HashMap<>();
        for (Map<String, String> v : new OdmDefineXMLProvider(odm).getVariables("XX"))
        {
            byName.put(v.get("name"), v);
        }
        // CodeListItem codelist -> populated, in document order.
        assertEquals("{\"ALB\":\"Albumin\",\"BILI\":\"Bilirubin\"}",
                byName.get("PARAMCD").get("codelist_code_decode"));
        // EnumeratedItem-only codelist -> coded values but no decodes.
        assertEquals("{}", byName.get("PARAM").get("codelist_code_decode"));
        // No CodeListRef at all.
        assertEquals("{}", byName.get("AGE").get("codelist_code_decode"));
    }


    /**
     * CJ-2 W5 (SIDEFX): the complete variable map of a codelisted ItemDef — every ItemRef attribute
     * (role, Mandatory, OrderNumber), the bound codelist's OID, and the coded codes read from the
     * Aliases of its CodeListItems.
     */
    @Test
    void variables_aCodelistedItemDefCarriesItsCompleteMap() throws IOException
    {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <ODM xmlns:def="http://www.cdisc.org/ns/def/v2.1" ODMVersion="1.3.2"
                     FileType="Snapshot" FileOID="DEF.FULL" CreationDateTime="2026-01-01T00:00:00">
                  <Study OID="S1">
                    <MetaDataVersion OID="MDV.1" Name="Full map" DefineVersion="2.1.0"
                                     StandardName="SDTM-IG" StandardVersion="3.4">
                      <ItemGroupDef OID="IG.DM" Name="DM" Domain="DM" Repeating="No"
                                    Purpose="Tabulation" SASDatasetName="DM">
                        <ItemRef ItemOID="IT.DM.SEX" OrderNumber="2" Mandatory="Yes"
                                 Role="Record Qualifier"/>
                      </ItemGroupDef>
                      <ItemDef OID="IT.DM.SEX" Name="SEX" DataType="text" Length="1">
                        <Description><TranslatedText xml:lang="en">Sex</TranslatedText></Description>
                        <CodeListRef CodeListOID="CL.SEX"/>
                        <def:Origin Type="Collected"/>
                      </ItemDef>
                      <CodeList OID="CL.SEX" Name="Sex" DataType="text">
                        <CodeListItem CodedValue="F">
                          <Decode><TranslatedText xml:lang="en">Female</TranslatedText></Decode>
                          <Alias Context="nci:ExtCodeID" Name="C16576"/>
                        </CodeListItem>
                        <CodeListItem CodedValue="M">
                          <Decode><TranslatedText xml:lang="en">Male</TranslatedText></Decode>
                          <Alias Context="nci:ExtCodeID" Name="C20197"/>
                        </CodeListItem>
                        <Alias Context="nci:ExtCodeID" Name="C66731"/>
                      </CodeList>
                    </MetaDataVersion>
                  </Study>
                </ODM>
                """;
        ODM odm;
        try (InputStream in = new java.io.ByteArrayInputStream(
                xml.strip().getBytes(java.nio.charset.StandardCharsets.UTF_8)))
        {
            odm = new DefineXmlParser().parse(in);
        }

        assertEquals(
                List.of(Map.ofEntries(Map.entry("name", "SEX"), Map.entry("label", "Sex"),
                        Map.entry("dataType", "text"), Map.entry("role", "Record Qualifier"),
                        Map.entry("mandatory", "Yes"), Map.entry("orderNumber", "2"),
                        Map.entry("codelist", "CL.SEX"), Map.entry("ccode", "C66731"),
                        Map.entry("codelist_coded_codes", "[\"C16576\",\"C20197\"]"),
                        Map.entry("has_codelist", "true"),
                        Map.entry("codelist_coded_values", "[\"F\",\"M\"]"),
                        Map.entry("codelist_has_blank_value", "false"),
                        Map.entry("codelist_extended_values", "[]"),
                        Map.entry("codelist_code_decode", "{\"F\":\"Female\",\"M\":\"Male\"}"),
                        // PLAN-corej-engine-pack-l-gaps P5 (EG-FSC-03): each term's own C-code
                        Map.entry("codelist_term_codes", "{\"F\":\"C16576\",\"M\":\"C20197\"}"),
                        Map.entry("origin_type", "Collected"), Map.entry("has_comment", "false"),
                        Map.entry("has_method", "false"), Map.entry("has_value_list", "false"),
                        Map.entry("vlm_has_method", "false"), Map.entry("vlm_has_comment", "false"),
                        Map.entry("vlm_has_origin", "false"), Map.entry("vlm_origin_types", "[]"),
                        Map.entry("vlm_origin_types_without_method", "[]"),
                        Map.entry("vlm_origin_types_unexplained", "[]"),
                        Map.entry("external_dictionary", ""),
                        Map.entry("external_dictionary_version", ""))),
                new OdmDefineXMLProvider(odm).getVariables("DM"));
    }


    /**
     * CJ-2 W5 (SIDEFX): an EnumeratedItem codelist's coded codes are its items' Alias names, in
     * document order.
     */
    @Test
    void variables_enumeratedItemAliasesAreTheCodedCodes() throws IOException
    {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <ODM xmlns:def="http://www.cdisc.org/ns/def/v2.1" ODMVersion="1.3.2"
                     FileType="Snapshot" FileOID="DEF.ENUM" CreationDateTime="2026-01-01T00:00:00">
                  <Study OID="S1">
                    <MetaDataVersion OID="MDV.1" Name="Enumerated" DefineVersion="2.1.0">
                      <ItemGroupDef OID="IG.LB" Name="LB" Domain="LB" Repeating="Yes"
                                    Purpose="Tabulation" SASDatasetName="LB">
                        <ItemRef ItemOID="IT.LB.LBTEST" OrderNumber="1" Mandatory="Yes"/>
                      </ItemGroupDef>
                      <ItemDef OID="IT.LB.LBTEST" Name="LBTEST" DataType="text" Length="40">
                        <CodeListRef CodeListOID="CL.LBTEST"/>
                      </ItemDef>
                      <CodeList OID="CL.LBTEST" Name="Lab Test" DataType="text">
                        <EnumeratedItem CodedValue="Albumin">
                          <Alias Context="nci:ExtCodeID" Name="C64431"/>
                        </EnumeratedItem>
                        <EnumeratedItem CodedValue="Bilirubin">
                          <Alias Context="nci:ExtCodeID" Name="C38037"/>
                        </EnumeratedItem>
                      </CodeList>
                    </MetaDataVersion>
                  </Study>
                </ODM>
                """;
        ODM odm;
        try (InputStream in = new java.io.ByteArrayInputStream(
                xml.strip().getBytes(java.nio.charset.StandardCharsets.UTF_8)))
        {
            odm = new DefineXmlParser().parse(in);
        }

        Map<String, String> lbtest = new OdmDefineXMLProvider(odm).getVariables("LB").get(0);
        assertEquals(List.of("C64431", "C38037"),
                DefineMetadataListCodec.decode(lbtest.get("codelist_coded_codes")));
        assertEquals(List.of("Albumin", "Bilirubin"),
                DefineMetadataListCodec.decode(lbtest.get("codelist_coded_values")));
    }
}
