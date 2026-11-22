package net.cumba.corej.core.exec;

import static net.cumba.corej.core.testsupport.RejectPathCost.assertProbeRefusesWithoutThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import org.junit.jupiter.api.Test;

/**
 * The pins of the ISO offset predicates (PLAN-engine-exceptions-as-control-flow EX-A7, sections 4.4
 * and 4.7): every claim branch of {@link ScalarSemantics#cannotBeIsoOffsetDateTime} and
 * {@link ScalarSemantics#cannotBeIsoOffsetTime} by a completeness pin, every shape the JDK accepts
 * off the canonical frame by a soundness pin (each checked against the JDK too), and the
 * reject-path pins of {@code normalizeToUtc}'s two parses. They kill the predicates' mutants; the
 * large differential ({@code NormalizeToUtcDifferentialTest}) stays out of the mutation tester. The
 * tail after the time is read exactly ({@link #theOffsetTail}): the shapes the PM census found
 * still reaching the parse (a stacked offset, a stacked {@code Z}, an interval, a fraction on the
 * minute) are claimed.
 */
class IsoOffsetPredicatePinsTest
{

    private static final int CALLS = 500;

    /** The section 4.4 soundness pins: shapes off the canonical frame that both parse. */
    @Test
    void acceptedShapesAreNeverClaimed()
    {
        assertDateTimeParses("2020-01-01T10:00", "Z");
        assertDateTimeParses("2020-01-01t10:00", "z");
        assertDateTimeParses("2020-01-01T10:00", "+18:00");
        assertDateTimeParses("2020-01-01T10:00", "-18:00");
        assertDateTimeParses("2020-01-01T10:00", "-00:00");
        assertDateTimeParses("2020-01-01T10:00:00.", "Z");
        assertDateTimeParses("2020-01-01T10:00:00.123456789", "+05:30");
        assertDateTimeParses("2020-01-01T10:00", "+05");
        assertDateTimeParses("2020-01-01T10:00", "+05:30:15");
        assertDateTimeParses("-2020-01-01T10:00", "Z");
        assertDateTimeParses("+12020-01-01T10:00", "Z");
        assertDateTimeParses("0000-02-29T23:59:59", "Z");
        assertDateTimeParses("2024-02-29T23:59:59", "+01:00");
        assertDateTimeParses("2020-01-01T10:00", "+05:59");
        assertTimeParses("10:00:00", "Z");
        assertTimeParses("10:00:00", "z");
        assertTimeParses("10:00:00", "+18:00");
        assertTimeParses("10:00:00", "-00:00");
        assertTimeParses("10:00:00.", "Z");
        assertTimeParses("23:59:59.123456789", "+05:30");
        assertTimeParses("10:00", "+05:30");
        assertTimeParses("10:00", "+05:30:15");
        assertTimeParses("10:00:00.5", "-18:00:00");
        assertDateTimeParses("2020-01-01T10:00:00.5", "z");
        assertDateTimeParses("2020-01-01T10:00", "+17:59:59");
        assertDateTimeParses("2020-01-01T10:00", "-18:00:00");
    }


    /**
     * The only shapes left to the JDK although it refuses them: a signed year after its first four
     * digits (ISO 8601's expanded form, outside the CDISC profile) &mdash; its negative zero, a bad
     * tail behind it.
     */
    @Test
    void refusedShapesLeftToTheJdk()
    {
        assertFalse(ScalarSemantics.cannotBeIsoOffsetDateTime("-0000-01-01T10:00", "Z"));
        assertTrue(dateTimeThrows("-0000-01-01T10:00", "Z"));
        assertFalse(ScalarSemantics.cannotBeIsoOffsetDateTime("-2020-01-01T10:00Z", "Z"));
        assertTrue(dateTimeThrows("-2020-01-01T10:00Z", "Z"));
    }


    /**
     * The tail after the time must be exactly one offset to the end of the text. The PM census
     * shapes (a stacked offset, a stacked {@code Z}, an interval, a fraction on the minute, an
     * out-of-range offset in front of a valid one), the near misses of each offset group, and the
     * hours-only offset the strict {@code ISO_OFFSET_TIME} refuses (the one place the two
     * predicates differ) are all claimed.
     */
    @Test
    void theOffsetTail()
    {
        assertDateTimeClaimed("2012-06-15T10:30:45+01:00", "+01:00");
        assertDateTimeClaimed("2012-06-15T10:30Z", "+01:00");
        assertDateTimeClaimed("2012-06-15T10:30:45Z", "Z");
        assertDateTimeClaimed("2012-06-15T10:30ZZ", "Z");
        assertDateTimeClaimed("2012-06-15T10:30:45.000Z", "Z");
        assertDateTimeClaimed("2012-06-15T10:30.000Z", "Z");
        assertDateTimeClaimed("2012-06-15T10:30:45/2012-06-15T10:30:45", "+05:30");
        assertDateTimeClaimed("2012-06-15T10:30/2012-06-15T10:30", "Z");
        assertDateTimeClaimed("2012-06-15T10:30:45-99:99", "+01:00");
        assertDateTimeClaimed("2020-01-01T10:00:00.5x", "+01:00");
        assertDateTimeClaimed("2020-01-01T10:00", "+0530");
        assertDateTimeClaimed("2020-01-01T10:00", "");
        assertDateTimeClaimed("2020-01-01T10:00", " Z");
        assertDateTimeClaimed("2020-01-01T10:00", "Zz");
        assertDateTimeClaimed("2020-01-01T10:00", "+");
        assertDateTimeClaimed("2020-01-01T10:00", "+5:30");
        assertDateTimeClaimed("2020-01-01T10:00", "+05:");
        assertDateTimeClaimed("2020-01-01T10:00", "+05:3");
        assertDateTimeClaimed("2020-01-01T10:00", "+05Z");
        assertDateTimeClaimed("2020-01-01T10:00", "+05:30:");
        assertDateTimeClaimed("2020-01-01T10:00", "+05:30:5");
        assertDateTimeClaimed("2020-01-01T10:00", "+05:30:60");
        assertDateTimeClaimed("2020-01-01T10:00", "+05:30:15Z");
        assertDateTimeClaimed("2020-01-01T10:00", "+18:00:01");
        assertDateTimeClaimed("2020-01-01T10:00", "+24");
        assertTimeClaimed("10:00:00", "+05");
        assertTimeClaimed("10:00", "+05Z");
        assertTimeClaimed("10:00:00", "ZZ");
        assertTimeClaimed("10:00:00", "+01:00+01:00");
        assertTimeClaimed("10:00:00.5x", "Z");
        assertTimeClaimed("10:00", ".5Z");
        assertTimeClaimed("10:00:00", "");
        assertTimeClaimed("10:00:00", "+05:30:60");
        assertTimeClaimed("10:00:00", "-18:00:01");
    }


    @Test
    void theYearFrame()
    {
        assertDateTimeClaimed("", "");
        assertDateTimeClaimed("x020-01-01T10:00", "Z");
        assertDateTimeClaimed("2x20-01-01T10:00", "Z");
        assertDateTimeClaimed("20x0-01-01T10:00", "Z");
        assertDateTimeClaimed("202x-01-01T10:00", "Z");
        assertDateTimeClaimed("12020-01-01T10:00", "Z");
        assertDateTimeClaimed("2020/01-01T10:00", "Z");
        assertDateTimeClaimed("-202-01-01T10:00", "Z");
        assertDateTimeClaimed("+x020-01-01T10:00", "Z");
        assertDateTimeClaimed("--12-15T10:00:00", "Z");
        assertDateTimeClaimed("-20x0-01-01T10:00", "Z");
        assertDateTimeClaimed("+202", "");
    }


    @Test
    void theMonthAndDayFrame()
    {
        assertDateTimeClaimed("2020-x1-01T10:00", "Z");
        assertDateTimeClaimed("2020-0x-01T10:00", "Z");
        assertDateTimeClaimed("2020-01/01T10:00", "Z");
        assertDateTimeClaimed("2020-01-x1T10:00", "Z");
        assertDateTimeClaimed("2020-01-0xT10:00", "Z");
        assertDateTimeClaimed("2020-01-01 10:00", "Z");
        assertDateTimeClaimed("2020-01-01", "Z");
        assertDateTimeClaimed("2020-١1-01T10:00", "Z");
    }


    @Test
    void theCalendar()
    {
        assertDateTimeClaimed("2020-00-01T10:00", "Z");
        assertDateTimeClaimed("2020-13-01T10:00", "Z");
        assertDateTimeClaimed("2020-01-00T10:00", "Z");
        assertDateTimeClaimed("2020-01-32T10:00", "Z");
        assertDateTimeClaimed("2023-02-29T10:00", "Z");
        assertDateTimeClaimed("2020-04-31T10:00", "Z");
        assertDateTimeParses("2020-12-31T10:00", "Z");
    }


    @Test
    void theTimeFrame()
    {
        assertDateTimeClaimed("2003-12-15T-:15:00", "+05:30");
        assertDateTimeClaimed("2020-01-01Tx0:00", "Z");
        assertDateTimeClaimed("2020-01-01T1x:00", "Z");
        assertDateTimeClaimed("2020-01-01T10-00", "Z");
        assertDateTimeClaimed("2020-01-01T10:x0", "Z");
        assertDateTimeClaimed("2020-01-01T10:0x", "Z");
        assertDateTimeClaimed("2020-01-01T10", "Z");
        assertDateTimeClaimed("2020-01-01T10:00:x0", "Z");
        assertDateTimeClaimed("2020-01-01T10:00:0x", "Z");
        assertDateTimeClaimed("2020-01-01T10:00:5", "Z");
        assertDateTimeClaimed("2020-01-01T10:00:", "");
        assertDateTimeClaimed("2020-01-01T10:00:00.1234567890", "Z");
        assertDateTimeClaimed("2020-01-01T10:00:00.123456789", "1");
        assertDateTimeClaimed("2020-01-01T١0:00", "Z");
        assertTimeClaimed("x0:00:00", "Z");
        assertTimeClaimed("1x:00:00", "Z");
        assertTimeClaimed("10-00:00", "Z");
        assertTimeClaimed("10:x0:00", "Z");
        assertTimeClaimed("10:0x:00", "Z");
        assertTimeClaimed("10:00:x0", "Z");
        assertTimeClaimed("10:00:0x", "Z");
        assertTimeClaimed("+1:00:00", "Z");
        assertTimeClaimed("10:00:00.1234567890", "Z");
        assertTimeClaimed("", "");
    }


    @Test
    void theTimeRanges()
    {
        assertDateTimeClaimed("2020-01-01T24:00", "Z");
        assertDateTimeParses("2020-01-01T23:59:59", "Z");
        assertDateTimeClaimed("2020-01-01T23:60", "Z");
        assertDateTimeClaimed("2020-01-01T23:59:60", "Z");
        assertTimeClaimed("24:00:00", "Z");
        assertTimeClaimed("23:60:00", "Z");
        assertTimeClaimed("23:59:60", "Z");
        assertTimeParses("23:59:59", "Z");
        assertTimeParses("00:00:00", "Z");
    }


    @Test
    void theOffsetRanges()
    {
        assertDateTimeClaimed("2020-01-01T10:00", "+18:01");
        assertDateTimeClaimed("2020-01-01T10:00", "-18:01");
        assertDateTimeClaimed("2020-01-01T10:00", "+19:00");
        assertDateTimeClaimed("2020-01-01T10:00", "+05:60");
        assertDateTimeClaimed("2020-01-01T10:00:00", "+00:60");
        assertDateTimeClaimed("2020-01-01T10:00:00.5", "+24:00");
        assertTimeClaimed("10:00:00", "+18:01");
        assertTimeClaimed("10:00:00", "-05:60");
        assertTimeClaimed("10:00", "+99:99");
        assertDateTimeParses("2020-01-01T10:00:00.5", "+17:59");
        assertTimeParses("10:00:00", "-17:59");
    }


    /**
     * Off the {@code +-HH:MM} shape is no longer "leave it to the parse": a seventh character, a
     * missing colon or a letter in a group is claimed as the parse refuses it.
     */
    @Test
    void offsetsOffTheShapeAreClaimed()
    {
        assertDateTimeClaimed("2020-01-01T10:00", "+18:011");
        assertDateTimeClaimed("2020-01-01T10:00", "+18011");
        assertDateTimeClaimed("2020-01-01T10:00", "x18:01");
        assertDateTimeClaimed("2020-01-01T10:00", "+x8:01");
        assertDateTimeClaimed("2020-01-01T10:00", "+1x:01");
        assertDateTimeClaimed("2020-01-01T10:00", "+18:x1");
        assertDateTimeClaimed("2020-01-01T10:00", "+18:0x");
        assertDateTimeClaimed("2020-01-01T10:00", "-18:0x");
        assertTimeClaimed("10:00:00", "+18:011");
        assertTimeClaimed("10:00:00", "+05:x0");
    }


    /** The answers of the two guarded readers are the catch's, on the refused texts. */
    @Test
    void normalizeToUtcAnswersTheCatchsAnswer()
    {
        assertEquals("2003-12-15T-:15", ScalarSemantics.normalizeToUtc("2003-12-15T-:15+05:30"));
        assertEquals("2020-01-01T25:00:00.55",
                ScalarSemantics.normalizeToUtc("2020-01-01T25:00:00.55+01:00"));
        assertEquals("2020-01-01T10:00:00.5x",
                ScalarSemantics.normalizeToUtc("2020-01-01T10:00:00.5x+01:00"));
        assertEquals("25:00:00", ScalarSemantics.normalizeToUtc("25:00:00+01:00"));
        assertEquals("T09:30", ScalarSemantics.normalizeToUtc("T10:30+01:00"));
        assertEquals("2020-01-01T09", ScalarSemantics.normalizeToUtc("2020-01-01T10+01:00"));
        assertEquals("2012-06-15T10:30:45+01:00",
                ScalarSemantics.normalizeToUtc("2012-06-15T10:30:45+01:00+01:00"));
        assertEquals("2012-06-15T10:30/2012-06-15T10:30",
                ScalarSemantics.normalizeToUtc("2012-06-15T10:30/2012-06-15T10:30+01:00"));
        assertEquals("2012-06-15T10:30:45.000Z",
                ScalarSemantics.normalizeToUtc("2012-06-15T10:30:45.000ZZ"));
        assertEquals("-0000-01-01T10:00:00.5",
                ScalarSemantics.normalizeToUtc("-0000-01-01T10:00:00.5+01:00"));
    }


    /**
     * {@code normalizeToUtc}'s date-time parse: an impossible hour is refused before it; a signed
     * year's negative zero (the same length, the same route; the only refusal the predicate leaves
     * to the parse) still reaches it and its catch.
     */
    @Test
    void normalizeToUtcRefusesAnImpossibleTimeWithoutAThrow()
    {
        String[] sink = new String[1];
        assertProbeRefusesWithoutThrow("ScalarSemantics.normalizeToUtc", CALLS, () -> callsOf(
                () -> sink[0] = ScalarSemantics.normalizeToUtc("2020-01-01T25:00:00.55+01:00")),
                () -> callsOf(() -> sink[0] = ScalarSemantics
                        .normalizeToUtc("-0000-01-01T10:00:00.5+01:00")));
    }


    /**
     * The census residual of {@code normalizeToUtc}'s date-time parse: a stacked offset is refused
     * before it, against the same-length signed-year control that reaches it.
     */
    @Test
    void normalizeToUtcRefusesAStackedOffsetWithoutAThrow()
    {
        String[] sink = new String[1];
        assertProbeRefusesWithoutThrow("ScalarSemantics.normalizeToUtc (tail)", CALLS,
                () -> callsOf(() -> sink[0] = ScalarSemantics
                        .normalizeToUtc("2012-06-15T10:30:45.+01:00+01:00")),
                () -> callsOf(() -> sink[0] = ScalarSemantics
                        .normalizeToUtc("-0000-06-15T10:30:45+01:00+01:00")));
    }


    /**
     * {@code normalizeBareTimeToUtc}'s parse. Its input is canonical by construction (the bare-time
     * shape and {@code offsetStart} decide it), so the predicate is complete there and no text
     * reaches the parse only to be refused: the control is a text of the same length that leaves on
     * the same route at the shape check, plus one {@code OffsetTime.parse} throw of the kind the
     * catch took. Without the predicate the refused text throws as well, and the gap is about zero.
     */
    @Test
    void bareTimeRefusesAnImpossibleTimeWithoutAThrow()
    {
        assertEquals("25:00:0x", ScalarSemantics.normalizeToUtc("25:00:0x+01:00"));
        String[] sink = new String[1];
        boolean[] thrown = new boolean[1];
        assertProbeRefusesWithoutThrow("ScalarSemantics.normalizeBareTimeToUtc", CALLS,
                () -> callsOf(() -> sink[0] = ScalarSemantics.normalizeToUtc("25:00:00+01:00")),
                () -> callsOf(() ->
                {
                    sink[0] = ScalarSemantics.normalizeToUtc("25:00:0x+01:00");
                    thrown[0] ^= timeThrows("25:00:00", "+01:00");
                }));
    }


    private static void assertDateTimeParses(String aDateTime, String aOffset)
    {
        assertFalse(dateTimeThrows(aDateTime, aOffset),
                () -> "the pin itself: " + aDateTime + aOffset);
        assertFalse(ScalarSemantics.cannotBeIsoOffsetDateTime(aDateTime, aOffset),
                () -> aDateTime + aOffset);
    }


    private static void assertDateTimeClaimed(String aDateTime, String aOffset)
    {
        assertTrue(dateTimeThrows(aDateTime, aOffset),
                () -> "the pin itself: " + aDateTime + aOffset);
        assertTrue(ScalarSemantics.cannotBeIsoOffsetDateTime(aDateTime, aOffset),
                () -> aDateTime + aOffset);
    }


    private static void assertTimeParses(String aTime, String aOffset)
    {
        assertFalse(timeThrows(aTime, aOffset), () -> "the pin itself: " + aTime + aOffset);
        assertFalse(ScalarSemantics.cannotBeIsoOffsetTime(aTime, aOffset), () -> aTime + aOffset);
    }


    private static void assertTimeClaimed(String aTime, String aOffset)
    {
        assertTrue(timeThrows(aTime, aOffset), () -> "the pin itself: " + aTime + aOffset);
        assertTrue(ScalarSemantics.cannotBeIsoOffsetTime(aTime, aOffset), () -> aTime + aOffset);
    }


    static boolean dateTimeThrows(String aDateTime, String aOffset)
    {
        try
        {
            OffsetDateTime.parse(aDateTime + aOffset, DateTimeFormatter.ISO_OFFSET_DATE_TIME);
            return false;
        }
        catch (DateTimeParseException _)
        {
            return true;
        }
    }


    static boolean timeThrows(String aTime, String aOffset)
    {
        try
        {
            OffsetTime.parse(aTime + aOffset);
            return false;
        }
        catch (DateTimeParseException _)
        {
            return true;
        }
    }


    private static void callsOf(Runnable aCall)
    {
        for (int i = 0; i < CALLS; i++)
        {
            aCall.run();
        }
    }
}
