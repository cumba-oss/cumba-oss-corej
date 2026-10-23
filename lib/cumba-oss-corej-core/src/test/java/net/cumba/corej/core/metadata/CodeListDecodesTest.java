package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.cumba.cdisc.define.CodeList;
import net.cumba.cdisc.define.Decode;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.cdisc.define.TranslatedText;
import org.junit.jupiter.api.Test;

/**
 * {@link CodeListDecodes#decodeText}: a decode with no translated text has NO text — {@code null},
 * never an empty string, which a code/decode comparison would read as a declared blank decode (Pack
 * CJ-2 W4).
 */
class CodeListDecodesTest
{

    private static TranslatedText text(String aValue)
    {
        TranslatedText tt = new TranslatedText();
        tt.setLang("en");
        tt.setValue(aValue);
        return tt;
    }


    @Test
    void anAbsentOrEmptyDecodeHasNoText()
    {
        assertNull(CodeListDecodes.decodeText(null));
        assertNull(CodeListDecodes.decodeText(new Decode()), "no TranslatedText list");
        Decode empty = new Decode();
        empty.setTranslatedTexts(List.of());
        assertNull(CodeListDecodes.decodeText(empty), "an empty TranslatedText list");
        Decode nullFirst = new Decode();
        List<TranslatedText> texts = new ArrayList<>();
        texts.add(null);
        nullFirst.setTranslatedTexts(texts);
        assertNull(CodeListDecodes.decodeText(nullFirst), "a null first translation");
    }


    @Test
    void theFirstTranslationIsTheText()
    {
        Decode decode = new Decode();
        decode.setTranslatedTexts(List.of(text("Male"), text("Masculin")));
        assertEquals("Male", CodeListDecodes.decodeText(decode));
    }


    /** The codelists of a minimal parsed Define-XML document, in document order. */
    private static List<CodeList> parsedCodelists() throws IOException
    {
        String xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <ODM ODMVersion="1.3.2" FileType="Snapshot" FileOID="DEF.CLD"
                     CreationDateTime="2026-01-01T00:00:00">
                  <Study OID="S1">
                    <MetaDataVersion OID="MDV.1" Name="Decodes" DefineVersion="2.0.0">
                      <CodeList OID="CL.PARAMCD" Name="Parameter Code" DataType="text">
                        <CodeListItem CodedValue="ALB">
                          <Decode><TranslatedText xml:lang="en">Albumin</TranslatedText></Decode>
                        </CodeListItem>
                        <CodeListItem CodedValue="NODECODE"/>
                        <CodeListItem CodedValue="BILI">
                          <Decode><TranslatedText xml:lang="en">Bilirubin</TranslatedText></Decode>
                        </CodeListItem>
                      </CodeList>
                      <CodeList OID="CL.PARAM" Name="Parameter" DataType="text">
                        <EnumeratedItem CodedValue="Albumin"/>
                      </CodeList>
                    </MetaDataVersion>
                  </Study>
                </ODM>
                """;
        try (InputStream in = new ByteArrayInputStream(
                xml.strip().getBytes(StandardCharsets.UTF_8)))
        {
            return new DefineXmlParser().parse(in).getStudies().get(0).getMetaDataVersions().get(0)
                    .getCodeLists();
        }
    }


    /**
     * CJ-2 W5 (RETVAL): {@link CodeListDecodes#codeDecodeMap} is exactly the decode-carrying items
     * in document order — an item without a decode is skipped; an EnumeratedItem-only codelist and
     * a {@code null} codelist give an empty map.
     */
    @Test
    void codeDecodeMapIsExactlyTheDecodeCarryingItems() throws IOException
    {
        List<CodeList> codelists = parsedCodelists();

        Map<String, String> paramcd = CodeListDecodes.codeDecodeMap(codelists.get(0));
        assertEquals(Map.of("ALB", "Albumin", "BILI", "Bilirubin"), paramcd);
        assertEquals(List.of("ALB", "BILI"), List.copyOf(paramcd.keySet()), "document order");
        assertEquals(Map.of(), CodeListDecodes.codeDecodeMap(codelists.get(1)));
        assertEquals(Map.of(), CodeListDecodes.codeDecodeMap(null));
    }
}
