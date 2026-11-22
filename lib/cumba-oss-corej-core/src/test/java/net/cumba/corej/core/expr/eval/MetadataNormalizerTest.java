package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Locale;
import net.cumba.corej.core.expr.eval.MetadataNormalizer.Normalization;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * {@link MetadataNormalizer}'s {@code ROLE} title case (Pack CJ-2 W7, the BOUND row of
 * {@code titleCase}): words are capitalised and joined by one space, and whitespace the plain
 * {@link String#trim()} leaves — an ideographic space {@code U+3000} — never becomes a leading or
 * trailing space either. Its {@code TYPE} fold reads a Define-XML {@code DataType} as the
 * submission data type the specification's own table gives it.
 */
class MetadataNormalizerTest
{

    @Test
    void aRoleIsTitleCasedWithEveryWhitespaceTrimmed()
    {
        assertEquals("Identifier", MetadataNormalizer.normalize(Normalization.ROLE, "　identifier"));
        assertEquals("Record Qualifier",
                MetadataNormalizer.normalize(Normalization.ROLE, "record　　QUALIFIER　"));
        assertEquals("Topic", MetadataNormalizer.normalize(Normalization.ROLE, "  topic  "));
        assertNull(MetadataNormalizer.normalize(Normalization.ROLE, " \t "));
    }


    /**
     * The Define-XML data type table as the oracle (Define-XML 2.1 §4.3.1, PLAN-engine-gap-define-
     * interval-datetime EIT-T1): each of the twelve values {@code DEFINE-XML-0140} allows at 2.1 —
     * which include the eleven {@code DEFINE-XML-0140-B} allows at 2.0 — folds to the class the
     * table states, in the specification's own spelling and upper-cased. {@code intervalDatetime}
     * (the one value only the 2.1 table lists) was surfaced as written, so a character variable
     * declared with it read as a data-type mismatch (G-606).
     */
    @ParameterizedTest
    @CsvSource(
    {
            "text,Char", "integer,Num", "float,Num", "datetime,Char", "date,Char", "time,Char",
            "partialDate,Char", "partialTime,Char", "partialDatetime,Char",
            "incompleteDatetime,Char", "durationDatetime,Char", "intervalDatetime,Char",
    })
    void everyDataTypeTheDefineXmlTablesListFoldsAsTheTableSays(String aDataType, String aClass)
    {
        assertEquals(aClass, MetadataNormalizer.normalize(Normalization.TYPE, aDataType));
        assertEquals(aClass, MetadataNormalizer.normalize(Normalization.TYPE,
                aDataType.toUpperCase(Locale.ROOT)));
    }


    /**
     * An ODM data type no Define-XML table lists is surfaced as written (EIT-D3): the define is
     * then non-conformant itself, and {@code DEFINE-XML-0140} / {@code 0140-B} report it.
     */
    @Test
    void anOdmOnlyDataTypeIsSurfacedAsWritten()
    {
        assertEquals("incompleteDate",
                MetadataNormalizer.normalize(Normalization.TYPE, "incompleteDate"));
    }
}
