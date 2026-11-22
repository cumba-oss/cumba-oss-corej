package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.cumba.cdisc.define.DefineSupport;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.cdisc.define.ODM;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.provider.define.metadata.DefineMetadataLibrary;
import org.junit.jupiter.api.Test;

/**
 * {@code var_type("DEFINE")} end to end over the datatable define library: the define the engine
 * reads through {@link MetadataLibraryProvider#forDefine} over a real {@link DefineMetadataLibrary}
 * (the datatable fallback of {@code StudyValidationService}, the data browser's define library).
 * Define-XML 2.1 §4.3.1 maps every date / time data type to Char, so a character variable declared
 * {@code time} or {@code intervalDatetime} reads as {@code Char} there, exactly as on the parsed
 * define (PLAN-engine-gap-define-interval-datetime, G-606; RV-P43 LOW-2: the committed pins were
 * the two unit links, {@code DefineMetadataLibrary.mapDataType} and {@code MetadataNormalizer}, and
 * nothing joined them).
 *
 * <p>
 * The integer {@code VSSEQ} is the control that the rule reads the define at all: it, and only it,
 * is not {@code Char}. Before P43 the {@code time} and {@code intervalDatetime} columns answered no
 * type on this path and fired as well. Mockito-free: the real parser, the real define library, real
 * tables.
 * </p>
 */
class DefineLibraryDateTimeTypeTest
{

    private static final String DEFINE = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ODM xmlns:def="http://www.cdisc.org/ns/def/v2.1" ODMVersion="1.3.2"
                 FileType="Snapshot" FileOID="DEF.P43" CreationDateTime="2026-11-22T00:00:00">
              <Study OID="S1">
                <MetaDataVersion OID="MDV.1" Name="P43 end to end" def:DefineVersion="2.1.0">
                  <ItemGroupDef OID="IG.VS" Name="VS" Domain="VS" Repeating="Yes"
                                Purpose="Tabulation" SASDatasetName="VS">
                    <Description><TranslatedText xml:lang="en">Vital Signs</TranslatedText></Description>
                    <def:Class Name="FINDINGS"/>
                    <ItemRef ItemOID="IT.VS.VSSEQ" OrderNumber="1" Mandatory="Yes"/>
                    <ItemRef ItemOID="IT.VS.VSORRES" OrderNumber="2" Mandatory="No"/>
                    <ItemRef ItemOID="IT.VS.VSTIM" OrderNumber="3" Mandatory="No"/>
                    <ItemRef ItemOID="IT.VS.VSDTC" OrderNumber="4" Mandatory="No"/>
                  </ItemGroupDef>
                  <ItemDef OID="IT.VS.VSSEQ" Name="VSSEQ" DataType="integer" Length="8"/>
                  <ItemDef OID="IT.VS.VSORRES" Name="VSORRES" DataType="text" Length="200"/>
                  <ItemDef OID="IT.VS.VSTIM" Name="VSTIM" DataType="time"/>
                  <ItemDef OID="IT.VS.VSDTC" Name="VSDTC" DataType="intervalDatetime"/>
                </MetaDataVersion>
              </Study>
            </ODM>
            """;

    private static MetadataProvider defineLibrary() throws IOException
    {
        ODM odm;
        try (InputStream in = new ByteArrayInputStream(
                DEFINE.strip().getBytes(StandardCharsets.UTF_8)))
        {
            odm = new DefineXmlParser().parse(in);
        }
        return MetadataLibraryProvider.forDefine(DefineMetadataLibrary
                .from(new DefineSupport(URI.create("memory:/define.xml"), odm)));
    }


    private static Rule notCharRule() throws IOException
    {
        String json = "{\"Core\":{\"Id\":\"P43-E2E\"},\"Sensitivity\":\"Record\",\"Check\":"
                + "{\"expression\": \"var_type(\\\"DEFINE\\\") != \\\"Char\\\"\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"variable_name\"]}}";
        Rule r = RulePackageLoader.loadFromString("{\"rules\":{\"P43-E2E\":" + json + "}}")
                .getRules().get("P43-E2E");
        assertNotNull(r);
        assertNull(r.getLoadError(), r.getLoadError());
        return r;
    }


    @Test
    void timeAndIntervalDatetimeReadAsCharThroughTheDefineLibrary() throws IOException
    {
        MetadataProvider define = defineLibrary();
        assertEquals("Char", define.getVariableMetadata("VS", "VSTIM").get("simpleDatatype"),
                "time");
        assertEquals("Char", define.getVariableMetadata("VS", "VSDTC").get("simpleDatatype"),
                "intervalDatetime");

        IDataTable vs = RealTables.of("VS").str("VSSEQ", "1").str("VSORRES", "120")
                .str("VSTIM", "10:15").str("VSDTC", "2020-01-01/2020-01-05").build();
        RuleExecutionResult result = RuleRunnerCalls.execute(notCharRule(), vs, _ -> null, "VS",
                null, null, define, null);
        assertFalse(result.isSkipped(), result.getStatusMessage());
        List<String> fired = result.getViolations().stream()
                .map(v -> v.getValues().get("variable_name")).toList();
        assertEquals(List.of("VSSEQ"), fired,
                "only the integer control is not Char; time and intervalDatetime are Char");
    }

}
