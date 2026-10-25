package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.cdisc.define.ODM;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleExecutionStatus;
import net.cumba.corej.core.exec.RuleRunnerCalls;
import net.cumba.corej.core.metadata.DefineMetadataListCodec;
import net.cumba.corej.core.metadata.DefineXmlMetadataProvider;
import net.cumba.corej.core.metadata.OdmDefineXMLProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-corej-engine-gaps-send} G-205, owner ruling GS2 (b): one boolean {@code DEFINE}
 * attribute, {@code var_codelist_has_blank_value}, says whether the variable's Define-XML codelist
 * lists a blank {@code CodedValue}; every coded-value list keeps skipping such an item (register
 * NNL §1), so no shipped answer moves. Rows: a blank item ⇒ true, an item without the attribute ⇒
 * false, populated items only ⇒ false, no codelist ⇒ false, an {@code ExternalCodeList} ⇒ false —
 * and the lists unchanged beside each. Then the SEND {@code COREJ-SEND-3335} shape through
 * {@code RuleRunner}.
 */
class VarCodelistHasBlankValueAccessorTest
{

    private static final String DEFINE = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ODM xmlns:def="http://www.cdisc.org/ns/def/v2.1" ODMVersion="1.3.2"
                 FileType="Snapshot" FileOID="DEF.G205" CreationDateTime="2026-01-01T00:00:00">
              <Study OID="S1">
                <MetaDataVersion OID="MDV.1" Name="G-205" def:DefineVersion="2.1.0">
                  <ItemGroupDef OID="IG.LB" Name="LB" Domain="LB" Repeating="Yes" Purpose="Tabulation"
                                SASDatasetName="LB">
                    <ItemRef ItemOID="IT.LB.LBSTAT" OrderNumber="1" Mandatory="No"/>
                    <ItemRef ItemOID="IT.LB.LBNRIND" OrderNumber="2" Mandatory="No"/>
                    <ItemRef ItemOID="IT.LB.LBTESTCD" OrderNumber="3" Mandatory="Yes"/>
                    <ItemRef ItemOID="IT.LB.LBORRES" OrderNumber="4" Mandatory="No"/>
                    <ItemRef ItemOID="IT.LB.LBLOINC" OrderNumber="5" Mandatory="No"/>
                    <ItemRef ItemOID="IT.LB.LBSPEC" OrderNumber="6" Mandatory="No"/>
                  </ItemGroupDef>
                  <ItemDef OID="IT.LB.LBSTAT" Name="LBSTAT" DataType="text" Length="8">
                    <CodeListRef CodeListOID="CL.BLANK"/>
                  </ItemDef>
                  <ItemDef OID="IT.LB.LBNRIND" Name="LBNRIND" DataType="text" Length="8">
                    <CodeListRef CodeListOID="CL.NOATTR"/>
                  </ItemDef>
                  <ItemDef OID="IT.LB.LBTESTCD" Name="LBTESTCD" DataType="text" Length="8">
                    <CodeListRef CodeListOID="CL.FULL"/>
                  </ItemDef>
                  <ItemDef OID="IT.LB.LBORRES" Name="LBORRES" DataType="text" Length="20"/>
                  <ItemDef OID="IT.LB.LBLOINC" Name="LBLOINC" DataType="text" Length="10">
                    <CodeListRef CodeListOID="CL.EXT"/>
                  </ItemDef>
                  <ItemDef OID="IT.LB.LBSPEC" Name="LBSPEC" DataType="text" Length="8">
                    <CodeListRef CodeListOID="CL.WS"/>
                  </ItemDef>
                  <!-- a CodeListItem whose CodedValue is present and EMPTY, beside two real terms -->
                  <CodeList OID="CL.BLANK" Name="Status" DataType="text">
                    <CodeListItem CodedValue="NOT DONE"><Decode><TranslatedText>Not done</TranslatedText></Decode></CodeListItem>
                    <CodeListItem CodedValue=""><Decode><TranslatedText>Done</TranslatedText></Decode></CodeListItem>
                  </CodeList>
                  <!-- an EnumeratedItem WITHOUT a CodedValue attribute: names no term, is not blank -->
                  <CodeList OID="CL.NOATTR" Name="Indicator" DataType="text">
                    <EnumeratedItem CodedValue="NORMAL"/>
                    <EnumeratedItem/>
                  </CodeList>
                  <CodeList OID="CL.FULL" Name="Test code" DataType="text">
                    <EnumeratedItem CodedValue="ALB"/>
                    <EnumeratedItem CodedValue="GLUC"/>
                  </CodeList>
                  <CodeList OID="CL.EXT" Name="LOINC" DataType="text">
                    <ExternalCodeList Dictionary="LOINC" Version="2.73"/>
                  </CodeList>
                  <!-- a whitespace-only CodedValue is blank too -->
                  <CodeList OID="CL.WS" Name="Specimen" DataType="text">
                    <EnumeratedItem CodedValue="SERUM"/>
                    <EnumeratedItem CodedValue="  "/>
                  </CodeList>
                </MetaDataVersion>
              </Study>
            </ODM>
            """;

    private static OdmDefineXMLProvider odm;

    private static MetadataProvider define;

    @BeforeAll
    static void parse() throws IOException
    {
        try (InputStream in = new ByteArrayInputStream(
                DEFINE.strip().getBytes(StandardCharsets.UTF_8)))
        {
            ODM parsed = new DefineXmlParser().parse(in);
            odm = new OdmDefineXMLProvider(parsed);
        }
        define = new DefineXmlMetadataProvider(odm, null);
    }


    private static Map<String, String> variable(String name)
    {
        for (Map<String, String> v : odm.getVariables("LB"))
        {
            if (name.equals(v.get("name")))
            {
                return v;
            }
        }
        throw new AssertionError("no variable " + name);
    }

    // ------------------------------------------------------------------ the provider rows


    @Test
    @DisplayName("a CodeListItem with an empty CodedValue: true, and the lists still skip it")
    void aBlankCodedValueItemIsVisibleOnlyThroughTheFlag()
    {
        Map<String, String> v = variable("LBSTAT");
        assertEquals("true", v.get("codelist_has_blank_value"));
        assertEquals("true", v.get("has_codelist"));
        assertEquals(List.of("NOT DONE"),
                DefineMetadataListCodec.decode(v.get("codelist_coded_values")),
                "NNL §1: the coded-value list skips the blank item, as before");
        assertEquals(List.of(), DefineMetadataListCodec.decode(v.get("codelist_extended_values")));
        assertEquals(List.of("NOT DONE", ""),
                odm.getCodelistTerms("CL.BLANK").stream().map(t -> t.get("codedValue")).toList(),
                "the raw term read is unchanged too");
        // The attribute is served through the engine's define provider as a boolean.
        assertEquals("true", define.getVariableMetadata("LB", "LBSTAT")
                .get(MetadataAttribute.VAR_CODELIST_HAS_BLANK_VALUE.providerKey()));
    }


    @Test
    @DisplayName("a whitespace-only CodedValue is blank too")
    void aWhitespaceOnlyCodedValueIsBlank()
    {
        Map<String, String> v = variable("LBSPEC");
        assertEquals("true", v.get("codelist_has_blank_value"));
        assertEquals(List.of("SERUM"),
                DefineMetadataListCodec.decode(v.get("codelist_coded_values")));
    }


    @Test
    @DisplayName("an item without the CodedValue attribute names no term and is not a blank one: false")
    void anItemWithoutTheAttributeIsNotBlank()
    {
        Map<String, String> v = variable("LBNRIND");
        assertEquals("false", v.get("codelist_has_blank_value"));
        assertEquals(List.of("NORMAL"),
                DefineMetadataListCodec.decode(v.get("codelist_coded_values")));
    }


    @Test
    @DisplayName("populated items only, no codelist, an ExternalCodeList: false")
    void theNegativeArms()
    {
        assertEquals("false", variable("LBTESTCD").get("codelist_has_blank_value"));
        Map<String, String> noCodelist = variable("LBORRES");
        assertEquals("false", noCodelist.get("has_codelist"));
        assertEquals("false", noCodelist.get("codelist_has_blank_value"));
        Map<String, String> external = variable("LBLOINC");
        assertEquals("true", external.get("has_codelist"));
        assertEquals("false", external.get("codelist_has_blank_value"));
        assertEquals("LOINC", external.get("external_dictionary"));
    }


    @Test
    void theAttributeIsABooleanDefineOnlySiblingOfVarHasCodelist()
    {
        MetadataAttribute a = MetadataAttribute.VAR_CODELIST_HAS_BLANK_VALUE;
        assertEquals(MetadataAttribute.Scope.VARIABLE, a.scope());
        assertEquals(MetadataNormalizer.Normalization.BOOLEAN, a.normalization());
        assertEquals(List.of(MetadataLevel.DEFINE), a.supportedLevels());
        assertFalse(a.isList());
        assertEquals(a, MetadataAttribute.fromFunction("var_codelist_has_blank_value"));
    }

    // ------------------------------------------------------------------ through the engine

    /**
     * The COREJ-SEND-3335 shape on one named variable: the define's codelist lists a blank term.
     */
    private static final String RULE_3335 = """
            {"rules":{"B1":{"Core":{"Id":"T-3335"},"Sensitivity":"Dataset",
             "Scope":{"Domains":{"Include":["ALL"]}},
             "Check":{"expression":"var_has_codelist(\\"@V\\", \\"DEFINE\\") == true and var_codelist_has_blank_value(\\"@V\\", \\"DEFINE\\") == true"},
             "Outcome":{"Message":"m","Output_Variables":["LBTESTCD"]}}}}""";

    private static Rule rule3335(String variable) throws IOException
    {
        Rule r = RulePackageLoader.loadFromString(RULE_3335.replace("@V", variable)).getRules()
                .get("B1");
        assertNull(r.getLoadError(), r.getLoadError());
        return r;
    }


    @Test
    @DisplayName("the 3335 shape: fires on the variable whose codelist lists a blank term, silent elsewhere")
    void the3335ShapeFiresOnABlankCodedValue() throws IOException
    {
        IDataTable lb = MockTable.of().name("LB").col("LBTESTCD", "ALB", "GLUC")
                .col("LBSTAT", "", "NOT DONE").col("LBNRIND", "NORMAL", "NORMAL").build();

        RuleExecutionResult fires = RuleRunnerCalls.execute(rule3335("LBSTAT"), lb, _ -> null, "LB",
                null, null, define);
        assertEquals(RuleExecutionStatus.EXECUTED, fires.getStatus(), fires.getStatusMessage());
        assertEquals(1, fires.getViolationCount(), "LBSTAT's codelist lists a blank CodedValue");

        RuleExecutionResult silent = RuleRunnerCalls.execute(rule3335("LBNRIND"), lb, _ -> null,
                "LB", null, null, define);
        assertEquals(RuleExecutionStatus.EXECUTED, silent.getStatus(), silent.getStatusMessage());
        assertFalse(silent.hasViolations(), "an item without the attribute is not a blank term");

        RuleExecutionResult noDefine = RuleRunnerCalls.execute(rule3335("LBSTAT"), lb, _ -> null,
                "LB", null, null, null);
        assertTrue(noDefine.isSkipped(), "no Define-XML -> the DEFINE read SKIPs the rule");
    }
}
