package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.cumba.corej.core.expr.RuleDefinitionException;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * Edge pins for the collected-date reader ({@link CollectedDates}), its unknown-part tokens
 * ({@link CollectedDateTokens}) and layouts ({@link CollectedDateLayout}): the format vocabulary, a
 * literal converted once, trailing and leading blanks, the numeric month's range, the ISO digits of
 * the year, and {@code date_from_parts}' part ranges, omitted parts and unreadable text.
 */
class CollectedDatesEdgesTest
{

    private static final CollectedDates.Format DATE = CollectedDates.requireFormat("date",
            "DD-MON-YYYY");

    private static final CollectedDates.Format DATE_TIME = CollectedDates.requireFormat("date",
            "DD-MON-YYYY HH:MM");

    private static final CollectedDates.Format TIME = CollectedDates.requireFormat("time", "HH:MM");

    private static final CollectedDateTokens TOKENS = CollectedDateTokens.DEFAULT;

    private static TypedValue text(String s)
    {
        return TypedValue.resolved(DataValueType.STRING, s);
    }


    private static TypedValue num(long n)
    {
        return TypedValue.resolved(DataValueType.LONG, n);
    }


    private static TypedValue missing()
    {
        return ConstVector.computedMissing().value(0);
    }


    private static Object parts(TypedValue y, TypedValue m, TypedValue d)
    {
        return CollectedDates.fromParts(y, m, d, TOKENS);
    }


    private static CollectedDate unreadable(String original)
    {
        return new CollectedDate(original, CollectedDate.State.UNREADABLE);
    }

    // -------------------------------------------------------------------------
    // format=
    // -------------------------------------------------------------------------


    /** Each reader has its own vocabulary: {@code time}'s clocks, every other reader's dates. */
    @Test
    void vocabularyIsTheReadersOwn()
    {
        assertEquals(CollectedDates.TIME_FORMATS, CollectedDates.vocabulary("time"));
        assertEquals(CollectedDates.DATE_FORMATS, CollectedDates.vocabulary("date"));
    }


    /**
     * A vocabulary word is the format; a computed {@code format=} is the rule's load error naming
     * the vocabulary and "a computed value".
     */
    @Test
    void requireFormatReadsALiteralAndRefusesAComputedValue()
    {
        assertEquals(new CollectedDates.Format(true, 2), DATE_TIME);
        assertEquals(new CollectedDates.Format(false, 2), TIME);
        RuleDefinitionException e = assertThrows(RuleDefinitionException.class,
                () -> CollectedDates.requireFormat("date", null));
        assertTrue(e.getMessage().contains("not a computed value"), e.getMessage());
        assertTrue(e.getMessage().contains("DD-MON-YYYY HH:MM"), e.getMessage());
    }

    // -------------------------------------------------------------------------
    // convert / read
    // -------------------------------------------------------------------------


    /**
     * A literal is converted once, into a constant of its reading; a missing literal is handed back
     * as it is.
     */
    @Test
    void convertReadsALiteralOnceAndKeepsAMissingOne()
    {
        Vector converted = CollectedDates.convert(ConstVector.of("15-JAN-2020"), DATE, TOKENS, 3,
                "date");
        assertTrue(converted instanceof ConstVector, converted.getClass().getName());
        assertEquals("2020-01-15", converted.value(2).present());
        ConstVector absent = ConstVector.computedMissing();
        assertSame(absent, CollectedDates.convert(absent, DATE, TOKENS, 3, "date"));
    }


    /** A clock's trailing blanks are not part of its reading. */
    @Test
    void timeReadingDropsTrailingBlanks()
    {
        assertEquals("10:30", CollectedDates.read("10:30  ", TIME, TOKENS));
        assertEquals("10:30", CollectedDates.read("10:30", TIME, TOKENS));
    }


    /**
     * A date-only format reads a value that starts with a blank as UNREADABLE — the blank does not
     * split off an (empty) date part, which would read as blank.
     */
    @Test
    void leadingBlankOfADateOnlyValueIsUnreadable()
    {
        assertEquals(unreadable(" 15-JAN-2020"), CollectedDates.read(" 15-JAN-2020", DATE, TOKENS));
        assertEquals("2020-01-15T10:30",
                CollectedDates.read("15-JAN-2020 10:30", DATE_TIME, TOKENS));
    }


    /**
     * The year's four ISO digits are written digit by digit, the month and day as two each, in a
     * declared numeric layout the months 01 and 12 included (the month range's both ends).
     */
    @Test
    void numericMonthLayoutReadsTheRangesEnds()
    {
        CollectedDateTokens numeric = TOKENS.withLayout("DD-MM-YYYY");
        assertEquals("2019-01-05", CollectedDates.read("05-01-2019", DATE, numeric));
        assertEquals("1987-12-31", CollectedDates.read("31-12-1987", DATE, numeric));
        assertEquals(unreadable("31-13-1987"), CollectedDates.read("31-13-1987", DATE, numeric));
        assertEquals(unreadable("31-00-1987"), CollectedDates.read("31-00-1987", DATE, numeric));
    }

    // -------------------------------------------------------------------------
    // date_from_parts
    // -------------------------------------------------------------------------


    /** The year range 1000–9999 by number, both ends in, both neighbours out. */
    @Test
    void fromPartsYearRange()
    {
        assertEquals("1000-01-01", parts(num(1000), num(1), num(1)));
        assertEquals("9999-01-01", parts(num(9999), num(1), num(1)));
        assertEquals(unreadable("1-1-999"), parts(num(999), num(1), num(1)));
        assertEquals(unreadable("1-1-10000"), parts(num(10000), num(1), num(1)));
    }


    /** The month range 1–12 and the day range 0–99 (the calendar decides the rest). */
    @Test
    void fromPartsMonthAndDayRanges()
    {
        assertEquals("2020-01-15", parts(num(2020), num(1), num(15)));
        assertEquals("2020-12-15", parts(num(2020), num(12), num(15)));
        assertEquals(unreadable("15-13-2020"), parts(num(2020), num(13), num(15)));
        assertEquals("2020-01-00", parts(num(2020), num(1), num(0)));
        assertEquals("2020-01-99", parts(num(2020), num(1), num(99)));
        assertEquals(unreadable("100-1-2020"), parts(num(2020), num(1), num(100)));
    }


    /** A fractional number is no part: the date is unreadable. */
    @Test
    void fromPartsFractionalYearIsUnreadable()
    {
        assertEquals(unreadable("1-1-2020.5"),
                parts(TypedValue.resolved(DataValueType.DOUBLE, 2020.5), num(1), num(1)));
    }


    /**
     * A text part of another shape is unreadable, and the value object's text writes an omitted
     * (missing) part as nothing between its hyphens.
     */
    @Test
    void fromPartsUnreadableTextKeepsThePresentPartsText()
    {
        assertEquals(unreadable("-XX-2020"), parts(text("2020"), text("XX"), missing()));
        assertEquals(unreadable("1-1-20"), parts(text("20"), text("1"), text("1")));
    }


    /** A missing day is omitted: the year-month. */
    @Test
    void fromPartsMissingDayGivesTheYearMonth()
    {
        assertEquals("2020-03", parts(num(2020), num(3), missing()));
    }

    // -------------------------------------------------------------------------
    // CollectedDateTokens / CollectedDateLayout
    // -------------------------------------------------------------------------


    /** A token holding {@code '-'} or {@code ':'} — first character included — is refused. */
    @Test
    void tokenWithADelimiterAtItsStartIsRefused()
    {
        assertThrows(IllegalArgumentException.class, () -> TOKENS.with("day", Set.of("-UN")));
        assertThrows(IllegalArgumentException.class, () -> TOKENS.with("day", Set.of(":UN")));
    }


    /**
     * A token holding a declared layout's separator — its first or its second, at the token's start
     * included — is refused.
     */
    @Test
    void tokenStartingWithALayoutSeparatorIsRefused()
    {
        CollectedDateTokens slashFirst = TOKENS.with("day", Set.of("/X"));
        assertThrows(IllegalArgumentException.class, () -> slashFirst.withLayout("DD/MM.YYYY"));
        CollectedDateTokens slashSecond = TOKENS.with("day", Set.of("/Y"));
        assertThrows(IllegalArgumentException.class, () -> slashSecond.withLayout("DD.MM/YYYY"));
    }


    /** A month name that names two months is refused, the message naming both month numbers. */
    @Test
    void monthNameOfTwoMonthsNamesBoth()
    {
        List<String> names = new ArrayList<>(
                List.of("FEB", "QB", "QC", "QD", "QE", "QF", "QG", "QH", "QI", "QJ", "QK", "QL"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> TOKENS.withMonthNames(names));
        assertTrue(e.getMessage().contains("'FEB' names month 1 and month 2"), e.getMessage());
    }
}
