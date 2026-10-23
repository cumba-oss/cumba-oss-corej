package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.cdisc.define.ODM;
import org.junit.jupiter.api.Test;

/**
 * {@link OdmDefineXMLProvider} reads no other core test reaches (CJ-2 W6 lane V): the declared
 * {@code def:Class} / {@code def:SubClass} tier (Fix #119) that {@code DefineXmlMetadataProvider}
 * serves to the Data_Structures / Subclasses scope gate.
 */
class OdmDefineXMLProviderReachTest
{

    private static final String DEFINE = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ODM xmlns="http://www.cdisc.org/ns/odm/v1.3" xmlns:def="http://www.cdisc.org/ns/def/v2.1"
                 ODMVersion="1.3.2" FileType="Snapshot" FileOID="DEF.REACH"
                 CreationDateTime="2026-01-01T00:00:00">
              <Study OID="S1">
                <MetaDataVersion OID="MDV.1" Name="Reach" def:DefineVersion="2.1.0">
                  <ItemGroupDef OID="IG.ADTTE" Name="ADTTE" Repeating="Yes" Purpose="Analysis"
                                SASDatasetName="ADTTE">
                    <ItemRef ItemOID="IT.ADTTE.PARAMCD" OrderNumber="1" Mandatory="Yes"/>
                    <def:Class Name="BASIC DATA STRUCTURE">
                      <def:SubClass Name="TIME-TO-EVENT" ParentClass="BASIC DATA STRUCTURE"/>
                    </def:Class>
                  </ItemGroupDef>
                  <ItemGroupDef OID="IG.ADSL" Name="ADSL" Repeating="No" Purpose="Analysis"
                                SASDatasetName="ADSL">
                    <ItemRef ItemOID="IT.ADSL.SEX" OrderNumber="1" Mandatory="Yes"/>
                    <def:Class Name="SUBJECT LEVEL ANALYSIS DATASET"/>
                  </ItemGroupDef>
                  <ItemDef OID="IT.ADTTE.PARAMCD" Name="PARAMCD" DataType="text" Length="8"/>
                  <ItemDef OID="IT.ADSL.SEX" Name="SEX" DataType="text" Length="1">
                    <CodeListRef CodeListOID="CL.SEX"/>
                  </ItemDef>
                  <CodeList OID="CL.SEX" Name="Sex" DataType="text">
                    <CodeListItem CodedValue="F"><Decode><TranslatedText>Female</TranslatedText></Decode></CodeListItem>
                    <Alias Context="SponsorAlias" Name="SPONSOR-SEX"/>
                  </CodeList>
                </MetaDataVersion>
              </Study>
            </ODM>
            """;

    private static OdmDefineXMLProvider provider() throws IOException
    {
        try (InputStream in = new ByteArrayInputStream(DEFINE.getBytes(StandardCharsets.UTF_8)))
        {
            ODM odm = new DefineXmlParser().parse(in);
            return new OdmDefineXMLProvider(odm);
        }
    }


    @Test
    void declaredClassIsTheItemGroupsDefClassAndNullForAnUndeclaredDataset() throws IOException
    {
        OdmDefineXMLProvider p = provider();
        assertEquals("BASIC DATA STRUCTURE", p.getDeclaredClass("ADTTE"));
        assertEquals("SUBJECT LEVEL ANALYSIS DATASET", p.getDeclaredClass("ADSL"));
        assertNull(p.getDeclaredClass("ADAE"));
    }


    @Test
    void declaredSubClassesAreTheClassElementsSubClassesAndEmptyForAnUndeclaredDataset()
        throws IOException
    {
        OdmDefineXMLProvider p = provider();
        assertEquals(List.of("TIME-TO-EVENT"), p.getDeclaredSubClasses("ADTTE"));
        assertEquals(List.of(), p.getDeclaredSubClasses("ADSL"));
        assertEquals(List.of(), p.getDeclaredSubClasses("ADAE"));
    }
}
