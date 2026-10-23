package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;
import net.cumba.cdisc.define.Decode;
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
}
