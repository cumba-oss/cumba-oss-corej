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


    /**
     * Rule round 2026-11-SA, lane INT-1d (owner ruling 2026-11-28, labels compare exactly; loaded
     * strings are right-trimmed): a variable or dataset label keeps a LEADING blank - a difference
     * an exact label rule must see - and loses its trailing blanks, as a loaded string does. A
     * whitespace-only label is missing, as every empty metadata value is (D4).
     */
    @Test
    void aLabelIsRightTrimmedOnly()
    {
        for (MetadataAttribute label : new MetadataAttribute[]
        {
                MetadataAttribute.VAR_LABEL, MetadataAttribute.DS_LABEL
        })
        {
            assertEquals(" Reported Term for the Adverse Event",
                    label.normalize(" Reported Term for the Adverse Event"), label.name());
            assertEquals("Reported Name of Drug, Med, or Therapy",
                    label.normalize("Reported Name of Drug, Med, or Therapy  "), label.name());
            assertEquals(" Inner  Spacing", label.normalize(" Inner  Spacing \t"), label.name());
            assertNull(label.normalize("   "), label.name());
            assertNull(label.normalize(""), label.name());
        }
    }


    /**
     * The token-like attributes keep the full trim: names, classes and codes are matched as tokens.
     */
    @Test
    void aTokenAttributeIsStillTrimmedAtBothEnds()
    {
        assertEquals("AETERM", MetadataAttribute.VAR_NAME.normalize(" AETERM "));
        assertEquals("EVENTS", MetadataAttribute.DS_CLASS.normalize(" EVENTS "));
        assertEquals("C66731", MetadataAttribute.VAR_CODELIST.normalize(" C66731"));
    }
}
