package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import net.cumba.cdisc.define.DefineXmlParser;
import org.junit.jupiter.api.Test;

/**
 * {@link OdmDefineXMLProvider} edges its tests leave open: the declared {@code @Domain} of a data
 * set found by its exact Name first, else by the first Name equal ignoring case; an
 * {@code EnumeratedItem}-only codelist's blank value and term C-codes; and the value-level coverage
 * flags, which hold only when EVERY value-level entry is documented.
 */
class OdmDefineXMLProviderEdgesTest
{

    private static final String DEFINE = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ODM xmlns="http://www.cdisc.org/ns/odm/v1.3" xmlns:def="http://www.cdisc.org/ns/def/v2.1"
                 xmlns:nci="http://ncicb.nci.nih.gov/xml/odm/EVS/CDISC" ODMVersion="1.3.2"
                 FileType="Snapshot" FileOID="DEF.EDGES" CreationDateTime="2026-01-01T00:00:00">
              <Study OID="S1">
                <MetaDataVersion OID="MDV.1" Name="EDGES" DefineVersion="2.1.0">
                  <ItemGroupDef OID="IG.ae" Name="ae" Domain="XX" Repeating="Yes"
                                Purpose="Tabulation">
                    <ItemRef ItemOID="IT.X" Mandatory="No"/>
                  </ItemGroupDef>
                  <ItemGroupDef OID="IG.AE" Name="AE" Domain="AE" Repeating="Yes"
                                Purpose="Tabulation">
                    <ItemRef ItemOID="IT.AESEV" Mandatory="No"/>
                    <ItemRef ItemOID="IT.AEBLK" Mandatory="No"/>
                    <ItemRef ItemOID="IT.PART" Mandatory="No"/>
                    <ItemRef ItemOID="IT.FULL" Mandatory="No"/>
                    <ItemRef ItemOID="IT.UNRES" Mandatory="No"/>
                  </ItemGroupDef>
                  <ItemGroupDef OID="IG.CM" Name="CM" Domain=" " Repeating="Yes"
                                Purpose="Tabulation">
                    <ItemRef ItemOID="IT.X" Mandatory="No"/>
                  </ItemGroupDef>
                  <ItemDef OID="IT.X" Name="X" DataType="text"/>
                  <ItemDef OID="IT.AESEV" Name="AESEV" DataType="text">
                    <CodeListRef CodeListOID="CL.SEV"/>
                  </ItemDef>
                  <ItemDef OID="IT.AEBLK" Name="AEBLK" DataType="text">
                    <CodeListRef CodeListOID="CL.BLANK"/>
                  </ItemDef>
                  <ItemDef OID="IT.PART" Name="PART" DataType="text">
                    <def:ValueListRef ValueListOID="VL.PART"/>
                  </ItemDef>
                  <ItemDef OID="IT.FULL" Name="FULL" DataType="text">
                    <def:ValueListRef ValueListOID="VL.FULL"/>
                  </ItemDef>
                  <ItemDef OID="IT.UNRES" Name="UNRES" DataType="text">
                    <def:ValueListRef ValueListOID="VL.UNRES"/>
                  </ItemDef>
                  <ItemDef OID="IT.V.DOC" Name="VDOC" DataType="text" def:CommentOID="COM.1">
                    <def:Origin Type="Collected"/>
                  </ItemDef>
                  <ItemDef OID="IT.V.BARE" Name="VBARE" DataType="text"/>
                  <def:ValueListDef OID="VL.PART">
                    <ItemRef ItemOID="IT.V.DOC" Mandatory="No" MethodOID="MT.1"/>
                    <ItemRef ItemOID="IT.V.BARE" Mandatory="No"/>
                  </def:ValueListDef>
                  <def:ValueListDef OID="VL.FULL">
                    <ItemRef ItemOID="IT.V.DOC" Mandatory="No" MethodOID="MT.1"/>
                  </def:ValueListDef>
                  <def:ValueListDef OID="VL.UNRES">
                    <ItemRef ItemOID="IT.V.DOC" Mandatory="No" MethodOID="MT.1"/>
                    <ItemRef ItemOID="IT.V.MISSING" Mandatory="No" MethodOID="MT.1"/>
                  </def:ValueListDef>
                  <CodeList OID="CL.SEV" Name="Severity" DataType="text">
                    <EnumeratedItem CodedValue="MILD">
                      <Alias Context="nci:ExtCodeID" Name="C41338"/>
                    </EnumeratedItem>
                    <EnumeratedItem CodedValue="SEVERE"/>
                  </CodeList>
                  <CodeList OID="CL.BLANK" Name="Blank" DataType="text">
                    <EnumeratedItem CodedValue="Y"/>
                    <EnumeratedItem CodedValue=" "/>
                  </CodeList>
                </MetaDataVersion>
              </Study>
            </ODM>
            """;

    private static OdmDefineXMLProvider provider() throws IOException
    {
        try (ByteArrayInputStream in = new ByteArrayInputStream(
                DEFINE.strip().getBytes(StandardCharsets.UTF_8)))
        {
            return new OdmDefineXMLProvider(new DefineXmlParser().parse(in));
        }
    }


    private static Map<String, String> variable(OdmDefineXMLProvider aProvider, String aName)
    {
        return aProvider.getVariables("AE").stream().filter(v -> aName.equals(v.get("name")))
                .findFirst().orElseThrow(() -> new AssertionError(aName));
    }


    /**
     * EB2: the exact Name wins over an earlier Name equal ignoring case; failing an exact Name the
     * first one equal ignoring case is taken; a blank {@code @Domain} or an unknown data set
     * declares nothing.
     */
    @Test
    void theDeclaredDomainIsTheExactNamesElseTheFirstCaseBlindOne() throws IOException
    {
        OdmDefineXMLProvider p = provider();
        assertEquals("AE", p.getDeclaredDomain("AE"));
        assertEquals("XX", p.getDeclaredDomain("ae"));
        assertEquals("XX", p.getDeclaredDomain("Ae"), "the first case-blind match");
        assertNull(p.getDeclaredDomain("CM"), "a blank @Domain declares nothing");
        assertNull(p.getDeclaredDomain("LB"));
        assertNull(p.getDeclaredDomain(null));
    }


    /** G-205: a blank CodedValue of an EnumeratedItem-only codelist is visible as the flag. */
    @Test
    void aBlankEnumeratedValueIsFlagged() throws IOException
    {
        OdmDefineXMLProvider p = provider();
        assertEquals("true", variable(p, "AEBLK").get("codelist_has_blank_value"));
        assertEquals("false", variable(p, "AESEV").get("codelist_has_blank_value"));
    }


    /** EG-FSC-03: an EnumeratedItem's nci:ExtCodeID alias is its term C-code. */
    @Test
    void anEnumeratedItemsAliasIsItsTermCode() throws IOException
    {
        assertEquals(DefineMetadataListCodec.encodeStringMap(Map.of("MILD", "C41338")),
                variable(provider(), "AESEV").get("codelist_term_codes"));
    }


    /**
     * SR1: a value list is method-, comment- and origin-documented only when every entry is; one
     * bare entry, or one whose ItemDef does not resolve, clears all three.
     */
    @Test
    void theValueLevelFlagsHoldOnlyWhenEveryEntryIsDocumented() throws IOException
    {
        OdmDefineXMLProvider p = provider();
        for (String flag : List.of("vlm_has_method", "vlm_has_comment", "vlm_has_origin"))
        {
            assertEquals("true", variable(p, "FULL").get(flag), "FULL " + flag);
            assertEquals("false", variable(p, "PART").get(flag), "PART " + flag);
            assertEquals("false", variable(p, "UNRES").get(flag), "UNRES " + flag);
        }
    }
}
