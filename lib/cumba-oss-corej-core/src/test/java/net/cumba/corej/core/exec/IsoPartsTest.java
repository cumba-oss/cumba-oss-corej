package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * {@link IsoParts#pack} — the hand scanner behind {@link CellOrder}'s ISO class — read as a table
 * of input → exact packed parts. The expected value is built here from the layout the class javadoc
 * documents (each part {@code value + 1}, {@code 0} missing; month and day as themselves), never
 * from the class's output, so a row states the parts the text denotes: the precision read, the
 * masked part left missing, the offset applied (UTC-normalised, the calendar rolled across a day,
 * month and year boundary, leap-aware), or {@link IsoParts#NONE}. Two row groups rest on a rule the
 * class states only in its code, and say so where they stand: the minute a half-hour offset makes
 * present ({@code IsoParts.java:244-245}) and the 0000-9999 range of a shifted year
 * ({@code IsoParts.java:240}). Because every row pins the bit layout,
 * {@link #chronologicalOrderIsPackedOrder} also states the contract at the level of order, so a
 * layout change that keeps the order reds the tables but not that test.
 *
 * <p>
 * The tables cover every precision, every prefix of a full value (a truncated input at every
 * position), the first and last legal value of each field and one past it, every offset form and
 * the masked shapes. An expected row is written {@code year month day hour minute second milli},
 * {@code _} for a missing part.
 * </p>
 *
 * <p>
 * Left out on purpose: {@code T24:00} / {@code T24:00:00} and a {@code :60} leap second (ISO 8601
 * admits them in some editions; the class refuses them, and which is right is not this test's to
 * say), a decimal sign without a digit ({@code …:45.}) and an out-of-range offset ({@code +01:60},
 * {@code +18:01}) — the hand parser refuses those and the value is then placed by
 * {@code IsoDateBounds}' lower bound, which strips them leniently (lane E report).
 * </p>
 */
class IsoPartsTest
{

    private static final String NONE = "NONE";

    /** The documented layout: year 15 bits at 36, month 4 at 32, day 5 at 27, … milli 10 at 0. */
    private static long layout(String expected)
    {
        if (NONE.equals(expected))
        {
            return IsoParts.NONE;
        }
        String[] p = expected.split(" ", -1);
        assertEquals(7, p.length, "an expected row has seven parts: " + expected);
        return (plusOne(p[0]) << 36) | (asIs(p[1]) << 32) | (asIs(p[2]) << 27)
                | (plusOne(p[3]) << 22) | (plusOne(p[4]) << 16) | (plusOne(p[5]) << 10)
                | plusOne(p[6]);
    }


    private static long plusOne(String part)
    {
        return "_".equals(part) ? 0L : Long.parseLong(part) + 1;
    }


    private static long asIs(String part)
    {
        return "_".equals(part) ? 0L : Long.parseLong(part);
    }


    private static void assertPacked(String input, String expected)
    {
        long actual = IsoParts.pack(input);
        assertEquals(layout(expected), actual, () -> "pack(\"" + input + "\")");
        assertTrue(actual == IsoParts.NONE || actual >= 0, "never negative but NONE");
    }


    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiterString = "=>", textBlock = """
            # every prefix of 2012-06-15T10:30:45.123+01:00 (the prefix ending in '.' is left out,
            # see the class javadoc)
            2                             => NONE
            20                            => NONE
            201                           => NONE
            2012                          => 2012 _ _ _ _ _ _
            2012-                         => NONE
            2012-0                        => NONE
            2012-06                       => 2012 6 _ _ _ _ _
            2012-06-                      => 2012 6 _ _ _ _ _
            2012-06-1                     => NONE
            2012-06-15                    => 2012 6 15 _ _ _ _
            2012-06-15T                   => NONE
            2012-06-15T1                  => NONE
            2012-06-15T10                 => 2012 6 15 10 _ _ _
            2012-06-15T10:                => NONE
            2012-06-15T10:3               => NONE
            2012-06-15T10:30              => 2012 6 15 10 30 _ _
            2012-06-15T10:30:             => NONE
            2012-06-15T10:30:4            => NONE
            2012-06-15T10:30:45           => 2012 6 15 10 30 45 _
            2012-06-15T10:30:45.1         => 2012 6 15 10 30 45 100
            2012-06-15T10:30:45.12        => 2012 6 15 10 30 45 120
            2012-06-15T10:30:45.123       => 2012 6 15 10 30 45 123
            2012-06-15T10:30:45.123+      => NONE
            2012-06-15T10:30:45.123+0     => NONE
            2012-06-15T10:30:45.123+01    => 2012 6 15 9 30 45 123
            2012-06-15T10:30:45.123+01:   => NONE
            2012-06-15T10:30:45.123+01:0  => NONE
            2012-06-15T10:30:45.123+01:00 => 2012 6 15 9 30 45 123
            """)
    void everyPrefixOfAFullValue(String input, String expected)
    {
        assertPacked(input, expected);
    }


    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiterString = "=>", textBlock = """
            # the fraction: the first three digits are the millisecond, '.' or ','
            2012-06-15T10:30:45.5         => 2012 6 15 10 30 45 500
            2012-06-15T10:30:45,5         => 2012 6 15 10 30 45 500
            2012-06-15T10:30:45.05        => 2012 6 15 10 30 45 50
            2012-06-15T10:30:45.999       => 2012 6 15 10 30 45 999
            2012-06-15T10:30:45.000       => 2012 6 15 10 30 45 0
            2012-06-15T10:30:45.1239      => 2012 6 15 10 30 45 123
            2012-06-15T10:30:45.5Z        => 2012 6 15 10 30 45 500
            2012-06-15T10:30:45.1+01      => 2012 6 15 9 30 45 100
            2012-06-15T10:30:45.12+01:00  => 2012 6 15 9 30 45 120
            2012-06-15T10:30:45,          => NONE
            2012-06-15T10:30:45.5X        => NONE
            2012-06-15T10:30:45;5         => NONE
            # a separator or digit out of place
            2012x                         => NONE
            20121                         => NONE
            2012-6                        => NONE
            2012-x-15                     => NONE
            2012-06x15                    => NONE
            2012-06-1x                    => NONE
            2012-06---                    => NONE
            2012-06-15T1.                 => NONE
            2012-06-15T-5                 => NONE
            2012-06-15T10x30              => NONE
            2012-06-15T10:3.              => NONE
            2012-06-15T10:30x45           => NONE
            2012-06-15T10:30:4.           => NONE
            2012-06-15T10:30:4.Z          => NONE
            2012-06-15 10:30              => NONE
            2015-UN-UN                    => NONE
            UNK                           => NONE
            # surrounding whitespace is ignored
            ' 2012 '                      => 2012 _ _ _ _ _ _
            ' 2012-06-15T10:30 '          => 2012 6 15 10 30 _ _
            """)
    void fractionsAndSeparators(String input, String expected)
    {
        assertPacked(input, expected);
    }


    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiterString = "=>", textBlock = """
            # month 1 / 12, one past each
            2012-01-01                    => 2012 1 1 _ _ _ _
            2012-12-31                    => 2012 12 31 _ _ _ _
            2012-00-10                    => NONE
            2012-13-01                    => NONE
            # day 1 / last of the month, one past each
            2012-06-00                    => NONE
            2012-01-31                    => 2012 1 31 _ _ _ _
            2012-01-32                    => NONE
            2012-04-30                    => 2012 4 30 _ _ _ _
            2012-04-31                    => NONE
            2012-06-30                    => 2012 6 30 _ _ _ _
            2012-06-31                    => NONE
            2012-09-30                    => 2012 9 30 _ _ _ _
            2012-09-31                    => NONE
            2012-11-30                    => 2012 11 30 _ _ _ _
            2012-11-31                    => NONE
            # February, leap-aware (proleptic Gregorian)
            2012-02-29                    => 2012 2 29 _ _ _ _
            2012-02-30                    => NONE
            2011-02-28                    => 2011 2 28 _ _ _ _
            2011-02-29                    => NONE
            1900-02-28                    => 1900 2 28 _ _ _ _
            1900-02-29                    => NONE
            2000-02-29                    => 2000 2 29 _ _ _ _
            2100-02-29                    => NONE
            2400-02-29                    => 2400 2 29 _ _ _ _
            # the year's extremes
            0000-01-01                    => 0 1 1 _ _ _ _
            9999-12-31                    => 9999 12 31 _ _ _ _
            # hour 0 / 23, minute 0 / 59, second 0 / 59, one past each (24 and :60 left out,
            # see the class javadoc)
            2012-06-15T00:00:00           => 2012 6 15 0 0 0 _
            2012-06-15T23:59:59           => 2012 6 15 23 59 59 _
            2012-06-15T25                 => NONE
            2012-06-15T10:59              => 2012 6 15 10 59 _ _
            2012-06-15T10:60              => NONE
            2012-06-15T10:30:61           => NONE
            """)
    void firstAndLastOfEveryField(String input, String expected)
    {
        assertPacked(input, expected);
    }


    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiterString = "=>", textBlock = """
            # Z, and an offset where there is no time to shift (ignored)
            2012-06-15T10:30Z             => 2012 6 15 10 30 _ _
            2012-06-15T10:30:45Z          => 2012 6 15 10 30 45 _
            2012-06-15Z                   => 2012 6 15 _ _ _ _
            2012-06-15+01:00              => 2012 6 15 _ _ _ _
            2012-06-15ZZ                  => NONE
            2012-06-15T10ZZ               => NONE
            2012-06-15T10:30:45ZZ         => NONE
            2012-06-15T10:30Z1            => NONE
            # +hh, +hhmm, +hh:mm, -hh:mm
            2012-06-15T10+01              => 2012 6 15 9 _ _ _
            2012-06-15T10+0100            => 2012 6 15 9 _ _ _
            2012-06-15T10+01:00           => 2012 6 15 9 _ _ _
            2012-06-15T10+00              => 2012 6 15 10 _ _ _
            2012-06-15T10:30+01:00        => 2012 6 15 9 30 _ _
            2012-06-15T10:30-01:00        => 2012 6 15 11 30 _ _
            2012-06-15T10:30:45-00:30     => 2012 6 15 11 0 45 _
            # a half-hour offset makes a missing minute present, a whole-hour one keeps it missing
            # (the class's own rule, IsoParts.java:244-245; no javadoc or ISO text states it)
            2012-06-15T10+05:30           => 2012 6 15 4 30 _ _
            2012-06-15T10-05:30           => 2012 6 15 15 30 _ _
            2012-06-15T10:30+05:30        => 2012 6 15 5 0 _ _
            # offset minutes 59, offset 18:00 either way (one past each left out, see the javadoc)
            2012-06-15T10:30+01:59        => 2012 6 15 8 31 _ _
            2012-06-15T10:30:45+01:59     => 2012 6 15 8 31 45 _
            2012-06-15T10:30+18:00        => 2012 6 14 16 30 _ _
            2012-06-15T10:30-18:00        => 2012 6 16 4 30 _ _
            2012-06-15T10+18:00           => 2012 6 14 16 _ _ _
            2012-06-15T10-18:00           => 2012 6 16 4 _ _ _
            2012-06-15T10+19              => NONE
            # malformed offsets, truncated at every position
            2012-06-15T10+                => NONE
            2012-06-15T10+0               => NONE
            2012-06-15T10+1.              => NONE
            2012-06-15T10+01:             => NONE
            2012-06-15T10+01:0            => NONE
            2012-06-15T10+01:0x           => NONE
            2012-06-15T10+010             => NONE
            2012-06-15T10+01:000          => NONE
            2012-06-15T10+01;00           => NONE
            2012-06-15T10+1.:00           => NONE
            2012-06-15T10+0.:30           => NONE
            2012-06-15T10:30*01:00        => NONE
            2012-06-15T10:30+0a:00        => NONE
            """)
    void offsets(String input, String expected)
    {
        assertPacked(input, expected);
    }


    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiterString = "=>", textBlock = """
            # back across midnight: to exactly 00:00 (no roll), a day, a month, a year
            2012-06-15T01:00+01:00        => 2012 6 15 0 0 _ _
            2012-06-15T00:59+01:00        => 2012 6 14 23 59 _ _
            2012-06-15T00:00+00:30        => 2012 6 14 23 30 _ _
            2012-06-02T00:00+01:00        => 2012 6 1 23 0 _ _
            2012-06-01T00:00+01:00        => 2012 5 31 23 0 _ _
            2012-02-01T00:30+01:00        => 2012 1 31 23 30 _ _
            2012-01-01T00:00+01:00        => 2011 12 31 23 0 _ _
            2012-03-01T00:00+01:00        => 2012 2 29 23 0 _ _
            2011-03-01T00:00+01:00        => 2011 2 28 23 0 _ _
            1900-03-01T00:30+01:00        => 1900 2 28 23 30 _ _
            2000-03-01T00:00+01:00        => 2000 2 29 23 0 _ _
            # forward across midnight: to 23:59 (no roll), a day, a month, a year
            2012-06-15T22:59-01:00        => 2012 6 15 23 59 _ _
            2012-06-15T23:00-01:00        => 2012 6 16 0 0 _ _
            2012-06-29T23:00-01:00        => 2012 6 30 0 0 _ _
            2012-06-30T23:00-01:00        => 2012 7 1 0 0 _ _
            2012-11-30T23:00-01:00        => 2012 12 1 0 0 _ _
            2012-12-31T23:00-01:00        => 2013 1 1 0 0 _ _
            2012-02-28T23:00-01:00        => 2012 2 29 0 0 _ _
            2011-02-28T23:00-01:00        => 2011 3 1 0 0 _ _
            2100-02-28T23:00-01:00        => 2100 3 1 0 0 _ _
            2000-02-28T23:00-01:00        => 2000 2 29 0 0 _ _
            # the shifted year must stay within 0000-9999
            # (IsoParts.java:240: the four-digit YYYY shape and the 15-bit year field)
            0000-01-01T00:00+01:00        => NONE
            0000-01-01T00:00-01:00        => 0 1 1 1 0 _ _
            0000-06-15T10:00+01:00        => 0 6 15 9 0 _ _
            9999-06-15T10:00+01:00        => 9999 6 15 9 0 _ _
            9999-12-31T22:00-01:00        => 9999 12 31 23 0 _ _
            9999-12-31T23:00-01:00        => NONE
            """)
    void offsetsRollTheCalendar(String input, String expected)
    {
        assertPacked(input, expected);
    }


    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiterString = "=>", textBlock = """
            # YYYY--DD / YYYY---DD: the month missing, day 1..31 (any month may hold it)
            2012--15                      => 2012 _ 15 _ _ _ _
            2012---15                     => 2012 _ 15 _ _ _ _
            2012--01                      => 2012 _ 1 _ _ _ _
            2012---01                     => 2012 _ 1 _ _ _ _
            2012--31                      => 2012 _ 31 _ _ _ _
            2012---31                     => 2012 _ 31 _ _ _ _
            2012--00                      => NONE
            2012--32                      => NONE
            2012---32                     => NONE
            2012--1                       => NONE
            2012--1x                      => NONE
            2012---1x                     => NONE
            2012--+15                     => NONE
            2012--015                     => NONE
            2012---015                    => NONE
            2012----15                    => NONE
            # --MM-DD / ----MM-DD: the year missing, the day checked in a leap year
            --06-15                       => _ 6 15 _ _ _ _
            ----06-15                     => _ 6 15 _ _ _ _
            --01-01                       => _ 1 1 _ _ _ _
            ----01-01                     => _ 1 1 _ _ _ _
            --12-31                       => _ 12 31 _ _ _ _
            ----12-31                     => _ 12 31 _ _ _ _
            --02-29                       => _ 2 29 _ _ _ _
            ----02-29                     => _ 2 29 _ _ _ _
            --02-30                       => NONE
            --04-30                       => _ 4 30 _ _ _ _
            --04-31                       => NONE
            --13-01                       => NONE
            ----13-01                     => NONE
            --00-10                       => NONE
            --06-00                       => NONE
            ----06-00                     => NONE
            --1.-15                       => NONE
            ----1.-15                     => NONE
            --x6-15                       => NONE
            --06x15                       => NONE
            ----06x15                     => NONE
            --06+15                       => NONE
            ----06+15                     => NONE
            --06-1.                       => NONE
            ----06-1.                     => NONE
            --0615                        => NONE
            ---06-15                      => NONE
            --x-06-15                     => NONE
            ---x06-15                     => NONE
            -x-06-15                      => NONE
            --06-15T10                    => NONE
            """)
    void maskedForms(String input, String expected)
    {
        assertPacked(input, expected);
    }


    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiterString = "=>", textBlock = """
            # an interval of uncertainty, placed by its start
            2012-06-15/2012-06-20         => 2012 6 15 _ _ _ _
            2012-06-15T10:00/2012-06-20   => 2012 6 15 10 0 _ _
            2012-06-15T10:30:45.5/2013    => 2012 6 15 10 30 45 500
            2012-06/2012-07               => 2012 6 _ _ _ _ _
            # not one interval: three halves, an empty half, an unplaceable start
            2012/2013/2014                => NONE
            /2012                         => NONE
            2012/                         => NONE
            2012-06-1/2012-06-20          => NONE
            UN-UN-2012/2013               => NONE
            """)
    void intervals(String input, String expected)
    {
        assertPacked(input, expected);
    }


    /**
     * The contract at the level of order (review LOW-2 of CJ-2 W2): values in chronological order
     * pack ascending, a missing part below any present one (owner O24: part by part, a missing part
     * lowest), and two spellings of one instant pack equal.
     */
    @Test
    void chronologicalOrderIsPackedOrder()
    {
        List<String> ascending = List.of("2011-12-31T23:59:59.999", "2012", "2012-01", "2012-01-01",
                "2012-01-01T00", "2012-01-01T00:00", "2012-01-01T00:00:00",
                "2012-01-01T00:00:00.000", "2012-01-01T00:00:00.001", "2012-01-01T00:00:01",
                "2012-01-01T00:01", "2012-01-01T01", "2012-01-02", "2012-02", "2013");
        for (int i = 1; i < ascending.size(); i++)
        {
            long before = IsoParts.pack(ascending.get(i - 1));
            long after = IsoParts.pack(ascending.get(i));
            assertTrue(before != IsoParts.NONE && after != IsoParts.NONE,
                    ascending.get(i - 1) + " / " + ascending.get(i));
            assertTrue(before < after,
                    ascending.get(i - 1) + " must pack below " + ascending.get(i));
        }
        assertEquals(IsoParts.pack("2012-06-15T09:30Z"), IsoParts.pack("2012-06-15T10:30+01:00"));
        assertEquals(IsoParts.pack("2012-06-15T09:30"), IsoParts.pack("2012-06-15T10:30+01:00"));
    }
}
