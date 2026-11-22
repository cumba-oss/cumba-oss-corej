package net.cumba.corej.core.exec;

import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The oracle of {@code NormalizeToUtcDifferentialTest} (PLAN-engine-exceptions-as-control-flow
 * EX-A7, EX-C5): a verbatim copy of {@link ScalarSemantics#normalizeToUtc} and its private
 * {@code normalizeBareTimeToUtc} at {@code cumba-corej} {@code face3592}, the last commit before
 * the offset predicates went in front of their parses &mdash; every refused text still reaches the
 * JDK parse and its catch here. The helpers it calls ({@code offsetStart},
 * {@code stripFractionalSeconds}, {@code detectIsoPrecision}) are public and unchanged; the
 * constants are copied with the methods. Permanent: a later edit of the predicates keeps a
 * differential that reds.
 *
 * <p>
 * &#9873; One deliberate departure from the verbatim copy: the year-edge rendering of item 4 (owner
 * ruling 2026-11-22, option (a); {@code NormalizeToUtcYearEdgeTest}) is applied here as in
 * {@link ScalarSemantics#normalizeToUtc} &mdash; the tier counted from the year's end
 * ({@code ScalarSemantics.expandedYearExtra}) &mdash; so the differential keeps isolating the
 * predicates.
 * </p>
 */
final class OldNormalizeToUtc
{

    private static final DateTimeFormatter UTC_RENDER = DateTimeFormatter
            .ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS", Locale.ROOT);

    private static final Pattern BARE_TIME_SHAPE = Pattern
            .compile("T?\\d{2}:\\d{2}(?::\\d{2}(?:\\.\\d{1,3})?)?");

    private static final DateTimeFormatter UTC_TIME_RENDER = DateTimeFormatter
            .ofPattern("HH:mm:ss.SSS", Locale.ROOT);

    private OldNormalizeToUtc()
    {
    }


    static String normalizeToUtc(String s)
    {
        if (s == null || s.isEmpty())
        {
            return s;
        }
        int at = ScalarSemantics.offsetStart(s);
        if (at < 0)
        {
            return s; // no offset: assume UTC
        }
        String stripped = s.substring(0, at);
        String offset = s.substring(at);
        // J-a fold 2 (LOW): a fraction on the HOUR or MINUTE ("10:30.5", "08.5") is no shape
        // ISO_OFFSET_DATE_TIME parses, so the catch arm handed the local core back and the offset
        // was lost. The engine never honours such a fraction (stripFractionalSeconds truncates it
        // for every reader), so it is truncated here first and the offset applied to the result;
        // a fraction on the SECOND parses and is rendered as before (a bare time's millisecond
        // precision included: normalizeBareTimeToUtc keeps it).
        String truncated = ScalarSemantics.stripFractionalSeconds(stripped);
        int t = truncated.length();
        if (t != stripped.length() && (t == 13 || t == 16 || t == 5 || t == 6))
        {
            stripped = truncated; // yyyy-MM-ddTHH, yyyy-MM-ddTHH:mm, HH:mm, THH:mm
        }
        int yearExtra = ScalarSemantics.expandedYearExtra(stripped);
        int tier = ScalarSemantics
                .detectIsoPrecision(yearExtra == 0 ? stripped : stripped.substring(yearExtra));
        if (tier < 13)
        {
            // Review F7: a BARE TIME with an offset ("13:30:00+02:00", "T13:30+0200") denotes
            // an instant-of-day just like a full datetime's time part — apply the offset and
            // render in UTC so a time_part comparison against a UTC-normalized datetime LHS
            // stays consistent. Every other sub-hour-precision shape (a bare date — nothing to
            // shift — or garbage) is handed back as written, offset removed.
            String time = normalizeBareTimeToUtc(stripped, offset);
            return time != null ? time : stripped;
        }
        if (offset.length() == 5)
        {
            // ±HHMM — ISO_OFFSET_DATE_TIME only accepts the colon form ±HH:MM.
            offset = offset.substring(0, 3) + ":" + offset.substring(3);
        }
        else if (offset.length() == 3)
        {
            offset = offset + ":00"; // ±HH — likewise
        }
        // ISO_OFFSET_DATE_TIME needs at least minute precision — pad an hour-only value.
        String dateTime = tier == 13 ? stripped + ":00" : stripped;
        // EB1 — an offset carrying minutes makes the minute present (tier 16) on an hour value.
        int rendered = tier == 13 && offset.length() == 6 && !"00".equals(offset.substring(4)) ? 16
                : tier;
        try
        {
            OffsetDateTime odt = OffsetDateTime.parse(dateTime + offset,
                    DateTimeFormatter.ISO_OFFSET_DATE_TIME);
            OffsetDateTime utc = odt.withOffsetSameInstant(ZoneOffset.UTC);
            String full = UTC_RENDER.format(utc);
            return full.substring(0, rendered + ScalarSemantics.expandedYearExtra(full));
        }
        catch (DateTimeParseException _)
        {
            // The offset is well-formed but the core is not a UTC-shiftable date-time (a masked
            // hour, an impossible time): the core as written, for its reader to judge.
            return stripped;
        }
    }


    /**
     * Review F7 — applies {@code offset} to a bare time-of-day value (optional leading {@code 'T'},
     * then {@code HH:MM}, {@code HH:MM:SS} or {@code HH:MM:SS.fff} — no date part) and re-renders
     * it in UTC at the input's precision, preserving the leading {@code 'T'}. Returns {@code null}
     * when {@code stripped} is not a bare time shape or does not parse (out-of-range fields), so
     * the caller falls back to the legacy offset strip.
     */
    private static @Nullable String normalizeBareTimeToUtc(String stripped, String offset)
    {
        if (!BARE_TIME_SHAPE.matcher(stripped).matches())
        {
            return null;
        }
        boolean leadingT = stripped.charAt(0) == 'T';
        String time = leadingT ? stripped.substring(1) : stripped;
        // ±HHMM — OffsetTime's ISO parser only accepts Z / the colon form ±HH:MM.
        String colonOffset = offset.length() == 5
                ? offset.substring(0, 3) + ":" + offset.substring(3)
                : offset.length() == 3 ? offset + ":00" : offset;
        // Pad a minute-only value for parsing, mirroring the datetime path's :00 pad.
        String padded = time.length() == 5 ? time + ":00" : time;
        try
        {
            OffsetTime utc = OffsetTime.parse(padded + colonOffset)
                    .withOffsetSameInstant(ZoneOffset.UTC);
            String rendered = UTC_TIME_RENDER.format(utc).substring(0, time.length());
            return leadingT ? "T" + rendered : rendered;
        }
        catch (DateTimeParseException _)
        {
            return null;
        }
    }
}
