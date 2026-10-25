package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Phase 5 — timezone-correct ISO comparison. Unit tests for
 * {@link ScalarSemantics#normalizeToUtc(String)} and its wiring into
 * {@link ScalarSemantics#compareIso(String, String)}: a trailing offset is applied
 * instant-preserving and the value rendered in UTC at the input's precision tier; offset-less
 * values are assumed UTC and behave byte-identically to the legacy strip-only code; unparseable
 * offset-bearing values fall back to the legacy strip.
 */
class ScalarSemanticsTimezoneTest
{

    // ---- normalizeToUtc: rendering ------------------------------------------

    @Test
    void normalize_secondPrecision_positiveColonOffset()
    {
        assertEquals("2024-01-15T11:30:00",
                ScalarSemantics.normalizeToUtc("2024-01-15T13:30:00+02:00"));
    }


    @Test
    void normalize_secondPrecision_zSuffix()
    {
        assertEquals("2024-01-15T11:30:00", ScalarSemantics.normalizeToUtc("2024-01-15T11:30:00Z"));
    }


    @Test
    void normalize_fourDigitOffsetWithoutColon()
    {
        assertEquals("2024-01-15T11:30:00",
                ScalarSemantics.normalizeToUtc("2024-01-15T13:30:00+0200"));
    }


    @Test
    void normalize_negativeOffsets_colonAndCompactForms()
    {
        assertEquals("2024-01-15T11:30:00",
                ScalarSemantics.normalizeToUtc("2024-01-15T06:30:00-05:00"));
        assertEquals("2024-01-15T11:30:00",
                ScalarSemantics.normalizeToUtc("2024-01-15T06:30:00-0500"));
    }


    @Test
    void normalize_hourOnlyPrecisionPreserved()
    {
        // Tier 13 — ISO_OFFSET_DATE_TIME needs the :00 minute pad, output stays hour-only.
        assertEquals("2024-03-15T11", ScalarSemantics.normalizeToUtc("2024-03-15T13+02:00"));
    }


    @Test
    void normalize_minutePrecisionPreserved()
    {
        assertEquals("2024-03-15T11:30", ScalarSemantics.normalizeToUtc("2024-03-15T13:30+02:00"));
    }


    @Test
    void normalize_millisecondPrecisionPreserved()
    {
        assertEquals("2024-01-15T11:30:00.250",
                ScalarSemantics.normalizeToUtc("2024-01-15T13:30:00.250+02:00"));
    }


    @Test
    void normalize_offsetShiftsAcrossMidnight()
    {
        assertEquals("2024-03-15T23:30", ScalarSemantics.normalizeToUtc("2024-03-16T01:30+02:00"));
    }

    // ---- normalizeToUtc: offset-less input is byte-identical ----------------


    @Test
    void normalize_offsetlessInputsUnchanged()
    {
        assertEquals("2024-01-15T13:30:00", ScalarSemantics.normalizeToUtc("2024-01-15T13:30:00"));
        assertEquals("2024-01-15", ScalarSemantics.normalizeToUtc("2024-01-15"));
        assertEquals("2024-01", ScalarSemantics.normalizeToUtc("2024-01"));
        assertEquals("2024", ScalarSemantics.normalizeToUtc("2024"));
        assertEquals("13:30:00", ScalarSemantics.normalizeToUtc("13:30:00"));
    }


    @Test
    void normalize_nullAndEmpty()
    {
        assertNull(ScalarSemantics.normalizeToUtc(null));
        assertEquals("", ScalarSemantics.normalizeToUtc(""));
    }

    // ---- normalizeToUtc: legacy strip fallback -------------------------------


    @Test
    void normalize_garbageWithOffsetTail_fallsBackToStrip()
    {
        assertEquals("FOO", ScalarSemantics.normalizeToUtc("FOO+02:00"));
    }


    @Test
    void normalize_dateOnlyWithOffset_fallsBackToStrip()
    {
        // Sub-hour precision with an offset glued on is not a parseable ISO date-time.
        assertEquals("2024-03-15", ScalarSemantics.normalizeToUtc("2024-03-15+05:00"));
    }

    // ---- normalizeToUtc: bare times with offsets (review F7) -----------------


    @Test
    void normalize_bareTimeWithOffset_appliedInstantPreserving()
    {
        // Review F7: a bare time with an offset is normalized to UTC like a full datetime —
        // not stripped — so time_part comparisons stay consistent with the datetime path.
        assertEquals("11:30:00", ScalarSemantics.normalizeToUtc("13:30:00+02:00"));
        assertEquals("18:30:00", ScalarSemantics.normalizeToUtc("13:30:00-05:00"));
    }


    @Test
    void normalize_bareTimeWithCompactOffset()
    {
        assertEquals("11:30:00", ScalarSemantics.normalizeToUtc("13:30:00+0200"));
        assertEquals("18:30:00", ScalarSemantics.normalizeToUtc("13:30:00-0500"));
    }


    @Test
    void normalize_bareTimeLeadingT_preserved()
    {
        assertEquals("T11:30:00", ScalarSemantics.normalizeToUtc("T13:30:00+02:00"));
        assertEquals("T11:30", ScalarSemantics.normalizeToUtc("T13:30+02:00"));
    }


    @Test
    void normalize_bareTimeMinuteAndMillisecondPrecisionPreserved()
    {
        assertEquals("11:30", ScalarSemantics.normalizeToUtc("13:30+02:00"));
        assertEquals("11:30:00.250", ScalarSemantics.normalizeToUtc("13:30:00.250+02:00"));
    }


    @Test
    void normalize_bareTimeZSuffix_identity()
    {
        assertEquals("13:30:00", ScalarSemantics.normalizeToUtc("13:30:00Z"));
    }


    @Test
    void normalize_malformedBareTimeWithOffset_fallsBackToStrip()
    {
        // Time-shaped but out of range — OffsetTime.parse fails, legacy strip applies.
        assertEquals("99:99:99", ScalarSemantics.normalizeToUtc("99:99:99+02:00"));
        // Not a bare time shape at all (single-digit hour) — legacy strip too.
        assertEquals("9:30", ScalarSemantics.normalizeToUtc("9:30+02:00"));
    }


    @Test
    void normalize_calendarInvalidDateTimeWithOffset_fallsBackToStrip()
    {
        // Tier 16 shape, but unparseable — exercises the DateTimeParseException fallback.
        assertEquals("2024-13-45T99:99", ScalarSemantics.normalizeToUtc("2024-13-45T99:99+02:00"));
    }

    // ---- PLAN-invalid-date-iso-forms unit IV7: C13 + EB1 + C14 ----------------


    /**
     * C13 (owner 2026-10-23): an out-of-range UTC offset — minutes past 59, or more than 18 hours
     * either way — is <b>not an offset</b>, so the value is malformed everywhere: neither
     * {@code stripTimezone} nor {@code normalizeToUtc} peels it off, and the legacy "keep it as
     * local time" fallback is gone. {@code +18:00} and {@code -18:00} are the ISO 8601 limits and
     * stay offsets; {@code IsoParts.offsetMinutes} draws the same line.
     */
    @Test
    void offset_outOfRangeIsNotAnOffset_C13()
    {
        for (String bad : new String[]
        {
                "2012-06-15T10:30+01:60", "2012-06-15T10:30+18:01", "2012-06-15T10:30-18:01",
                "2012-06-15T10:30-99:99", "2012-06-15T10:30+0160", "2012-06-15T10+01:60",
                "2012-06-15+01:60", "2012+99:99", "13:30:00+01:60"
        })
        {
            assertEquals(bad, ScalarSemantics.stripTimezone(bad), "not an offset: " + bad);
            assertEquals(bad, ScalarSemantics.normalizeToUtc(bad), "not an offset: " + bad);
        }
        // the limits are offsets
        assertEquals("2012-06-15T10:30", ScalarSemantics.stripTimezone("2012-06-15T10:30+18:00"));
        assertEquals("2012-06-15T10:30", ScalarSemantics.stripTimezone("2012-06-15T10:30-18:00"));
        assertEquals("2012-06-15T10:30", ScalarSemantics.stripTimezone("2012-06-15T10:30+00:59"));
        assertEquals("2012-06-14T16:30", ScalarSemantics.normalizeToUtc("2012-06-15T10:30+18:00"));
        assertEquals("2012-06-16T04:30", ScalarSemantics.normalizeToUtc("2012-06-15T10:30-1800"));
    }


    /**
     * EB1 ({@code PLAN-date-extreme-precision-tie} &sect;11, noticed 2026-10-16): an hour-precision
     * value with a half-hour offset used to lose the half hour — {@code …T08+05:30} re-rendered at
     * the input's tier as {@code …T02}, shifting the hull by 30 minutes. The UTC rendering now
     * keeps the minute the offset introduces, exactly as {@code IsoParts} does ("a half-hour one
     * makes it present").
     */
    @Test
    void normalize_halfHourOffsetAtHourPrecisionKeepsTheMinute_EB1()
    {
        assertEquals("2003-12-15T02:30", ScalarSemantics.normalizeToUtc("2003-12-15T08+05:30"));
        assertEquals("2003-12-15T02:30", ScalarSemantics.normalizeToUtc("2003-12-15T08+0530"));
        assertEquals("2003-12-15T13:30", ScalarSemantics.normalizeToUtc("2003-12-15T08-05:30"));
        assertEquals("2003-12-15T07:15", ScalarSemantics.normalizeToUtc("2003-12-15T08+00:45"));
        // across midnight
        assertEquals("2003-12-14T19:30", ScalarSemantics.normalizeToUtc("2003-12-15T01+05:30"));
        // a whole-hour offset keeps the hour tier
        assertEquals("2003-12-15T03", ScalarSemantics.normalizeToUtc("2003-12-15T08+05:00"));
        // finer tiers already carried the minute
        assertEquals("2003-12-15T02:30", ScalarSemantics.normalizeToUtc("2003-12-15T08:00+05:30"));
    }


    /**
     * C14 (by the C13 precedent): a decimal sign with no digit after it is malformed — ISO 8601
     * needs at least one digit — so it is <b>not</b> a fractional-seconds tail and is left on the
     * value for every reader to refuse ({@code IsoParts} refuses it the same way).
     */
    @Test
    void stripFractionalSeconds_decimalSignWithoutDigitIsNotAFraction_C14()
    {
        for (String bad : new String[]
        {
                "2012-06-15T10:30:45.", "2012-06-15T10:30.", "2012-06-15T10.", "2012-06-15.",
                "2012.", "."
        })
        {
            assertEquals(bad, ScalarSemantics.stripFractionalSeconds(bad),
                    "not a fraction: " + bad);
        }
        assertEquals("2012-06-15T10:30:45",
                ScalarSemantics.stripFractionalSeconds("2012-06-15T10:30:45.5"));
        // "…45.Z": the Z is an offset and is stripped first; the bare sign then stays
        assertEquals("2012-06-15T10:30:45.", ScalarSemantics
                .stripFractionalSeconds(ScalarSemantics.stripTimezone("2012-06-15T10:30:45.Z")));
    }


    /**
     * J-a fold, R1 LOW (C13's own words: "an offset ISO admits"): the hours-only offset {@code ±hh}
     * is an ISO 8601 offset, and {@code IsoParts.offsetMinutes} already read it. It is recognised
     * only <b>after a time component</b> — a {@code 'T'} or {@code ':'} before the sign — because
     * ISO 8601 places an offset after a time and because the tail of a bare date is
     * indistinguishable from it: {@code 2012-06-15} ends in {@code -15} and must stay a day, never
     * become June 2012 at UTC−15. The C13 range line ({@code |hh| ≤ 18}) holds for the short form.
     */
    @Test
    void offset_hoursOnlyFormIsAnOffsetAfterATimeComponent()
    {
        assertEquals("2012-06-15T10:30", ScalarSemantics.stripTimezone("2012-06-15T10:30+05"));
        assertEquals("2012-06-15T05:30", ScalarSemantics.normalizeToUtc("2012-06-15T10:30+05"));
        assertEquals("2012-06-15T15", ScalarSemantics.normalizeToUtc("2012-06-15T10-05"));
        assertEquals("2012-06-15T10:30:45",
                ScalarSemantics.stripTimezone("2012-06-15T10:30:45-18"));
        assertEquals("2012-06-16T04:30:45",
                ScalarSemantics.normalizeToUtc("2012-06-15T10:30:45-18"));
        assertEquals("11:30", ScalarSemantics.normalizeToUtc("13:30+02"), "a bare time too");
        assertEquals("2003-12-15T-:15", ScalarSemantics.stripTimezone("2003-12-15T-:15+05"),
                "a masked hour keeps its IG form");
        assertEquals("2012-06-15T10:30+19", ScalarSemantics.stripTimezone("2012-06-15T10:30+19"),
                "C13: past 18 hours is not an offset in the short form either");
        for (String date : new String[]
        {
                "2012-06-15", "2012-06", "2012-06-15+05", "2012-06-15-05", "2012+05", "2012-15"
        })
        {
            assertEquals(date, ScalarSemantics.stripTimezone(date), "no time, no ±hh: " + date);
            assertEquals(date, ScalarSemantics.normalizeToUtc(date), "no time, no ±hh: " + date);
        }
    }


    /**
     * J-a fold 2 (LOW): a fraction on the hour or minute of a value WITH an offset lost the offset
     * — {@code ISO_OFFSET_DATE_TIME} refuses {@code 10:30.5}, the catch arm handed back the local
     * core and the fraction strip then read it as UTC. The fraction is truncated first (the engine
     * never honours a fractional hour / minute), then the offset is applied; a fractional second
     * parsed already and is unchanged.
     */
    @Test
    void normalize_aFractionOnTheHourOrMinuteKeepsTheOffset()
    {
        assertEquals("2012-06-15T05:00",
                ScalarSemantics.normalizeToUtc("2012-06-15T10:30.5+05:30"));
        assertEquals("2012-06-15T15", ScalarSemantics.normalizeToUtc("2012-06-15T10.5-05"));
        assertEquals("2012-06-15T02:30", ScalarSemantics.normalizeToUtc("2012-06-15T08.5+05:30"),
                "a fractional hour with a half-hour offset is the EB1 rendering");
        assertEquals("2012-06-15T05:00:45",
                ScalarSemantics.normalizeToUtc("2012-06-15T10:30:45.5+05:30"));
    }


    /**
     * J-a fold, R1 LOW (beside C14): ISO 8601 allows a decimal fraction on the smallest <b>time</b>
     * component only — never on a date component — so a {@code '.'} is a fractional tail only when
     * it follows a time field ({@code 'T'} or {@code ':'}, then two digits). {@code 2003-12-15.5}
     * used to lose its tail and pass as a valid day; it is malformed. A fractional hour or minute
     * stays stripped, as before.
     */
    @Test
    void stripFractionalSeconds_onlyAfterATimeField()
    {
        assertEquals("2012-06-15T10", ScalarSemantics.stripFractionalSeconds("2012-06-15T10.5"));
        assertEquals("2012-06-15T10:30",
                ScalarSemantics.stripFractionalSeconds("2012-06-15T10:30.25"));
        assertEquals("13:30:00", ScalarSemantics.stripFractionalSeconds("13:30:00.5"));
        assertEquals("2003-12-15T-:15",
                ScalarSemantics.stripFractionalSeconds("2003-12-15T-:15.5"));
        for (String date : new String[]
        {
                "2012-06-15.5", "2012-06-15.000", "2012-06.5", "2012.5", "2012.000",
                "2012-06-15.000Z"
        })
        {
            assertEquals(date, ScalarSemantics.stripFractionalSeconds(date),
                    "a fraction on a date component is not a fraction: " + date);
        }
    }

    // ---- compareIso: equality and ordering across offsets -------------------


    @Test
    void compareIso_instantEqualAcrossOffsets()
    {
        assertEquals(0,
                ScalarSemantics.compareIso("2024-01-15T13:30:00+02:00", "2024-01-15T11:30:00Z"));
    }


    @Test
    void compareIso_sameWallClockDifferentOffsets_notEqual()
    {
        // 13:30+02:00 is 11:30 UTC — earlier than 13:30Z.
        assertTrue(ScalarSemantics.compareIso("2024-01-15T13:30:00+02:00",
                "2024-01-15T13:30:00Z") < 0);
    }


    @Test
    void compareIso_orderingAcrossOffsets()
    {
        // 13:30+02:00 = 11:30Z < 12:00Z; and the reverse direction.
        assertTrue(ScalarSemantics.compareIso("2024-01-15T13:30:00+02:00",
                "2024-01-15T12:00:00Z") < 0);
        assertTrue(ScalarSemantics.compareIso("2024-01-15T12:00:00Z",
                "2024-01-15T13:30:00+02:00") > 0);
    }


    @Test
    void compareIso_midnightShift_dayPrecision()
    {
        // 2024-03-16T01:30+02:00 is 2024-03-15T23:30 UTC.
        assertTrue(ScalarSemantics.compareIso("2024-03-16T01:30+02:00", "2024-03-16") < 0);
        assertEquals(0, ScalarSemantics.compareIso("2024-03-16T01:30+02:00", "2024-03-15"));
    }

    // ---- compareIso: offset-less behaviour pinned (legacy regression) -------


    @Test
    void compareIso_offsetless_dayVsSecond_precisionAutoTruncation()
    {
        assertEquals(0, ScalarSemantics.compareIso("2024-01-15", "2024-01-15T13:30:00"));
    }


    @Test
    void compareIso_offsetless_yearOnly()
    {
        assertTrue(ScalarSemantics.compareIso("2024", "2025-06-01") < 0);
        assertEquals(0, ScalarSemantics.compareIso("2024", "2024-06-01"));
    }


    @Test
    void compareIso_offsetless_plainInequality()
    {
        assertTrue(ScalarSemantics.compareIso("2024-01-16", "2024-01-15") > 0);
        assertTrue(ScalarSemantics.compareIso("2024-01-15T13:30", "2024-01-15T14:00") < 0);
    }


    @Test
    void compareIso_malformed_sameVerdictAsLegacyStrip()
    {
        // Both sides fall back to the plain strip — verdict unchanged vs the old code.
        assertEquals(0, ScalarSemantics.compareIso("FOO+02:00", "FOO"));
        assertEquals(0, ScalarSemantics.compareIso("2024-03-15+05:00", "2024-03-15"));
    }
}
