package net.cumba.corej.core.expr.eval;

import java.math.BigDecimal;
import net.cumba.corej.core.exec.IsoDatePart;
import net.cumba.corej.core.exec.ScalarSemantics;
import org.jspecify.annotations.Nullable;

/**
 * The <b>date portion</b> of an ISO-8601 value (SDTMIG 3.4 &sect;4.4.4 p. 41–42: <i>"--DY = (date
 * portion of --DTC) - (date portion of RFSTDTC) + 1"</i>) — the one reader behind {@code dy},
 * {@code date_diff_days} and {@code is_complete_date_part}, and, through {@link #startBounds},
 * behind the accessors {@code year} / {@code month} / {@code day} and the {@code date_part}
 * comparison ({@code PLAN-corej-iso-forms-date-portion}).
 *
 * <p>
 * <b>A value, and an interval written from its start</b> ({@code 2003-12-15T10:00},
 * {@code 2003-12-15/2003-12-20}, {@code 2003-12-15T10:00/PT2H}): the date portion is the first ten
 * characters, read by {@link IsoDatePart} exactly as before — the start half always comes first, so
 * an interval is judged by its start (DP-C3; PACK I fold L1, the nine SEND rules' <i>"judged by its
 * start date"</i>). That path is a single {@code charAt} more than {@link IsoDatePart#epochDay} and
 * allocates nothing ({@code IsoDatePartAllocationTest}).
 * </p>
 *
 * <p>
 * <b>A duration before an end</b> ({@code PT2H/2003-12-15T10:00}, SDTMIG 3.4 &sect;4.4.3.2 p. 41:
 * <i>"where one knows the end date/time and the duration preceding that end date/time"</i>): the
 * start is not written, it is the end minus the duration. Its date portion is the computed start's
 * calendar day <b>when every start consistent with the value falls on that one day</b>, else there
 * is none (DP-Q1 (b), owner 2026-11-14: <i>"agree as recommended"</i>). The consistent starts lie
 * between two bounds: the earliest, {@link IsoDurationBounds#earliestStart} from the end's lower
 * bound (the exact inverse of the addition, DP-C12), and the latest,
 * {@link IsoDurationBounds#latestStart} from the end's upper bound. A value <b>no</b> start reaches
 * ({@code P1M/2003-03-30}: no day plus a month is 30 March) has its earliest bound after its latest
 * and no date portion in either clock — {@code dy}, {@code year} / {@code month} / {@code day} and
 * {@code date_part} all answer none (RV-O23-M M-1), wherever the hull places it (M-2 (b)). The day
 * is read in the end's <b>local</b> time (its offset stripped) for {@link #epochDay} — {@code dy}
 * and {@code date_diff_days} have always read the written local date — and in <b>UTC</b> for
 * {@code date_part}, which normalises every value to UTC (D25, DP-C5). A duration with a fractional
 * year or month has no date portion (DP-C11): the longest-length reading DI-Q1 rules for the hull's
 * outer bound says nothing of the shortest, and a date portion needs both. A value without a year
 * (DP-C2), a signed or malformed duration, two durations or a computed start outside 0000–9999 have
 * none either.
 * </p>
 *
 * <p>
 * &#9873; The arm runs only for a text whose first character is {@code P}: no date starts with one,
 * so every other value takes the unchanged path. It is <b>total</b>: a solidus-free {@code P…}
 * ({@code P}, {@code PT2H}, {@code P00000001DT12}) has no date portion.
 * </p>
 */
public final class IsoDatePortion
{

    /** The length of a {@code yyyy-MM-dd} prefix. */
    private static final int DATE_LENGTH = IsoDatePart.LENGTH;

    private IsoDatePortion()
    {
    }


    /**
     * The date portion of {@code s} as a <b>local</b> epoch day, or {@link IsoDatePart#NOT_A_DATE}
     * when it has none: {@link IsoDatePart#epochDay} for every text not starting with {@code P},
     * the computed start's determined local day for a {@code duration/end} value.
     *
     * @param s
     *            the text, never {@code null}
     * @return the epoch day, or {@link IsoDatePart#NOT_A_DATE}
     */
    public static long epochDay(String s)
    {
        if (s.isEmpty() || s.charAt(0) != 'P')
        {
            return IsoDatePart.epochDay(s);
        }
        String date = startDate(s, false);
        return date == null ? IsoDatePart.NOT_A_DATE : IsoDatePart.epochDay(date);
    }


    /**
     * The two bounds of the computed start of a {@code duration/end} value, earliest first, each
     * {@code yyyy-MM-ddTHH:mm:ss} — in the end's local time when {@code utc} is {@code false}, else
     * in UTC — or {@code null} when {@code s} is no such value, its start cannot be computed (see
     * the class javadoc), or <b>no</b> start is consistent with it (the earliest bound would lie
     * after the latest, RV-O23-M M-1). Every start consistent with the value lies between them.
     *
     * @param s
     *            the text, never {@code null}
     * @param utc
     *            {@code true} for UTC bounds ({@code date_part}), {@code false} for local ones
     * @return the earliest and the latest start, or {@code null}
     */
    public static String @Nullable [] startBounds(String s, boolean utc)
    {
        if (s.isEmpty() || s.charAt(0) != 'P')
        {
            return null;
        }
        String @Nullable [] halves = IsoDateBounds.intervalHalves(s);
        if (halves == null || IsoDateBounds.isDurationHalf(halves[1]))
        {
            return null;
        }
        ScalarSemantics.IsoDuration d = ScalarSemantics.parseDuration(halves[0], false);
        if (d == null || isFractional(d.years()) || isFractional(d.months()))
        {
            return null;
        }
        String end = utc ? halves[1] : ScalarSemantics.stripTimezone(halves[1].trim());
        String lower = IsoDateBounds.halfBound(end, false);
        String upper = IsoDateBounds.halfBound(end, true);
        if (lower == null || upper == null)
        {
            return null;
        }
        String earliest = IsoDurationBounds.earliestStart(end, lower, d);
        String latest = IsoDurationBounds.latestStart(end, upper, d);
        // both yyyy-MM-ddTHH:mm:ss in one clock, so the text orders as the instant
        if (earliest == null || latest == null || earliest.compareTo(latest) > 0)
        {
            return null;
        }
        return new String[]
        {
                earliest, latest
        };
    }


    /**
     * The computed start's day of a {@code duration/end} value as {@code yyyy-MM-dd}, or
     * {@code null} when its consistent starts do not all fall on one day ({@link #startBounds}).
     */
    static @Nullable String startDate(String s, boolean utc)
    {
        String @Nullable [] bounds = startBounds(s, utc);
        if (bounds == null || !bounds[0].regionMatches(0, bounds[1], 0, DATE_LENGTH))
        {
            return null;
        }
        return bounds[0].substring(0, DATE_LENGTH);
    }


    private static boolean isFractional(@Nullable BigDecimal component)
    {
        return component != null && component.stripTrailingZeros().scale() > 0;
    }
}
