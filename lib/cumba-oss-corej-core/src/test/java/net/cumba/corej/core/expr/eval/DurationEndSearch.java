package net.cumba.corej.core.expr.eval;

import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.cumba.corej.core.exec.ScalarSemantics;
import org.jspecify.annotations.Nullable;

/**
 * {@code PLAN-corej-iso-forms-date-portion} — the brute-force oracle of a duration before an end
 * ({@code PT2H/2003-12-15T10:00}, SDTMIG 3.4 &sect;4.4.3.2): every candidate start day around
 * {@code end − d}, each instant moved by {@code + d} with {@code java.time} (DI-Q1 (a): the months
 * in the end's own offset with the month-end clamp, then the fixed time, exact to the nanosecond),
 * kept when it lands inside the end's hull. It answers the consistent start days and the earliest
 * and latest consistent second (a second stands for every instant in it, as a bound second does)
 * without any of the engine's backward arithmetic, so {@code IsoDatePortionTest} checks
 * {@link IsoDatePortion#startBounds} against it in both clocks and
 * {@code DatePortionReadersAgreeTest} takes {@code date_part}'s expected day from it (RV-O23-M M-1,
 * L-1).
 *
 * <p>
 * The clock is the hull's: local bounds with {@link ZoneOffset#UTC} for the local reading, UTC
 * bounds with the end's written offset for the UTC one — the starts are then UTC instants whose
 * calendar months are added in that offset. The scan walks the days of the <b>offset's</b> clock:
 * within one such day the addition is continuous and monotone, and it jumps (past a clamp gap) only
 * at its midnight — a UTC day under a non-zero offset holds that midnight, so a per-UTC-day test
 * would let a jump straddle the hull and report a start that does not exist. The consistent starts
 * form one interval (the addition is monotone), so their UTC days are the days of its two ends,
 * shifted back by the offset.
 * </p>
 */
public final class DurationEndSearch
{

    private static final long NANOS_PER_SECOND = 1_000_000_000L;

    private static final long LAST_NANO = NANOS_PER_SECOND - 1;

    private static final long SECONDS_PER_DAY = 86_400;

    /**
     * Beyond {@code end − d} on either side: the month-end clamp admits up to three more days, the
     * offset one, the order of the month and day subtraction up to three — six is ample.
     */
    private static final int WINDOW_DAYS = 6;

    private static final int MAX_YEAR = 9999;

    /** A trailing {@code Z} or {@code ±hh[[:]mm]} of a value with a time, read here on purpose. */
    private static final Pattern OFFSET = Pattern.compile("T.*?(Z|[+-]\\d{2}(?::?\\d{2})?)$");

    /** The first consistent start day, or {@code null} when no start reaches the end. */
    public @Nullable LocalDate first;

    /** The last consistent start day, or {@code null} when no start reaches the end. */
    public @Nullable LocalDate last;

    /** The earliest consistent second, or {@code null} when no start reaches the end. */
    public @Nullable LocalDateTime earliest;

    /** The latest consistent second, or {@code null} when no start reaches the end. */
    public @Nullable LocalDateTime latest;

    private final LocalDateTime lower;

    private final LocalDateTime upperExclusive;

    private final ZoneOffset offset;

    private final long months;

    private final long fixedNanos;

    private DurationEndSearch(LocalDateTime aLower, LocalDateTime upper,
            ScalarSemantics.IsoDuration d, ZoneOffset anOffset)
    {
        // the scan runs in the offset's clock (see the class javadoc)
        this.lower = toOffset(aLower, anOffset);
        this.upperExclusive = toOffset(upper, anOffset).plusSeconds(1);
        this.offset = anOffset;
        this.months = Math.addExact(Math.multiplyExact(whole(d.years()), 12), whole(d.months()));
        BigDecimal seconds = scaled(d.weeks(), 604_800).add(scaled(d.days(), SECONDS_PER_DAY))
                .add(scaled(d.hours(), 3_600)).add(scaled(d.minutes(), 60))
                .add(d.seconds() == null ? BigDecimal.ZERO : d.seconds());
        this.fixedNanos = seconds.movePointRight(9).longValueExact();
    }


    /**
     * The search over a hull {@code [lower, upper]} (each {@code yyyy-MM-ddTHH:mm:ss} at its last
     * second inclusive), the months added in {@code offset}.
     *
     * @param lower
     *            the end's lower bound
     * @param upper
     *            the end's upper bound
     * @param d
     *            the duration, whole years and months (a fraction has no search, DP-C11)
     * @param offset
     *            the clock the months are added in, relative to the bounds' clock
     * @return the finished search
     */
    public static DurationEndSearch of(LocalDateTime lower, LocalDateTime upper,
            ScalarSemantics.IsoDuration d, ZoneOffset offset)
    {
        DurationEndSearch s = new DurationEndSearch(lower, upper, d, offset);
        s.run();
        return s;
    }


    /**
     * The expected UTC day of {@code date_part} for a {@code duration/end} value, or {@code null}
     * when it has none: no end hull (no year, DP-C2), a duration the parser rejects, a fractional
     * year or month (DP-C11, ruled, not searched), a consistent start outside 0000–9999 (DI-5), no
     * consistent start (RV-O23-M M-1), or consistent starts on more than one UTC day (DP-Q1 (b)).
     * The end's hull is the engine's own ({@link IsoDateBounds#halfBound}, pinned by its own
     * tests); the start is searched, never computed backward.
     *
     * @param value
     *            the {@code duration/end} text
     * @return the day as {@code yyyy-MM-dd}, or {@code null}
     */
    public static @Nullable String utcStartDay(String value)
    {
        String t = value.trim();
        int cut = t.indexOf('/');
        if (cut <= 0 || t.charAt(0) != 'P' || t.indexOf('/', cut + 1) >= 0)
        {
            return null;
        }
        String end = t.substring(cut + 1);
        ScalarSemantics.IsoDuration d = ScalarSemantics.parseDuration(t.substring(0, cut), false);
        if (end.isEmpty() || end.charAt(0) == 'P' || d == null || isFractional(d.years())
                || isFractional(d.months()))
        {
            return null;
        }
        String lo = IsoDateBounds.halfBound(end, false);
        String hi = IsoDateBounds.halfBound(end, true);
        if (lo == null || hi == null)
        {
            return null;
        }
        try
        {
            DurationEndSearch s = of(LocalDateTime.parse(lo), LocalDateTime.parse(hi), d,
                    offsetOf(end));
            if (s.leavesTheYearRange() || s.first == null || !s.first.equals(s.last))
            {
                return null;
            }
            return s.first.toString();
        }
        catch (ArithmeticException | DateTimeException _)
        {
            return null; // a component too large to add: no start in 0000–9999 (DI-5)
        }
    }


    /**
     * The offset the end's calendar months are added in: its trailing offset when it carries a
     * time, else UTC (a date-only value ignores an offset, as its bound does).
     *
     * @param end
     *            the end half as written
     * @return the offset
     */
    public static ZoneOffset offsetOf(String end)
    {
        Matcher m = OFFSET.matcher(end.trim());
        return m.find() ? ZoneOffset.of(m.group(1)) : ZoneOffset.UTC;
    }


    /**
     * Whether a consistent start lies outside 0000–9999, where the engine computes none (DI-5).
     *
     * @return {@code true} when one does
     */
    public boolean leavesTheYearRange()
    {
        return (first != null && first.getYear() < 0)
                || (last != null && last.getYear() > MAX_YEAR);
    }


    private void run()
    {
        long fixedDays = fixedNanos / NANOS_PER_SECOND / SECONDS_PER_DAY;
        LocalDate from = lower.toLocalDate().minusMonths(months).minusDays(fixedDays + WINDOW_DAYS);
        // no start after this day reaches the hull: its month addition alone passes the hull's end
        // (the clamp holds a day back at most three days, the offset at most one more)
        LocalDate to = upperExclusive.toLocalDate().minusDays(fixedDays).minusMonths(months)
                .plusDays(WINDOW_DAYS);
        if (to.isAfter(upperExclusive.toLocalDate()))
        {
            to = upperExclusive.toLocalDate();
        }
        for (LocalDate day = from; !day.isAfter(to); day = day.plusDays(1))
        {
            // the addition is monotone within a day: the day's instants reach the hull iff its
            // first lands before the hull's end and its last at or after the hull's start
            boolean reachesTheHull = moved(day.atStartOfDay()).isBefore(upperExclusive) && !moved(
                    day.atStartOfDay().plusSeconds(SECONDS_PER_DAY - 1).plusNanos(LAST_NANO))
                            .isBefore(lower);
            if (reachesTheHull)
            {
                if (first == null)
                {
                    first = day;
                }
                last = day;
            }
        }
        if (first != null && last != null)
        {
            // back to the bounds' clock; the starts are one interval, so its days are its ends'
            LocalDateTime e = fromOffset(earliestSecond(first));
            LocalDateTime l = fromOffset(latestSecond(last));
            earliest = e;
            latest = l;
            first = e.toLocalDate();
            last = l.toLocalDate();
        }
    }


    private static LocalDateTime toOffset(LocalDateTime t, ZoneOffset offset)
    {
        return t.atOffset(ZoneOffset.UTC).withOffsetSameInstant(offset).toLocalDateTime();
    }


    private LocalDateTime fromOffset(LocalDateTime t)
    {
        return t.atOffset(offset).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }


    /** The forward addition in the offset's clock: months (clamped), then the fixed time, exact. */
    private LocalDateTime moved(LocalDateTime start)
    {
        return start.plusMonths(months).plusNanos(fixedNanos);
    }


    /** The first second of {@code day} some instant of which lands at or after the hull. */
    private LocalDateTime earliestSecond(LocalDate day)
    {
        int lo = 0;
        int hi = (int) SECONDS_PER_DAY - 1;
        while (lo < hi)
        {
            int mid = (lo + hi) >>> 1;
            if (moved(day.atStartOfDay().plusSeconds(mid).plusNanos(LAST_NANO)).isBefore(lower))
            {
                lo = mid + 1;
            }
            else
            {
                hi = mid;
            }
        }
        return day.atStartOfDay().plusSeconds(lo);
    }


    /** The last second of {@code day} whose first instant lands before the hull's end. */
    private LocalDateTime latestSecond(LocalDate day)
    {
        int lo = 0;
        int hi = (int) SECONDS_PER_DAY - 1;
        while (lo < hi)
        {
            int mid = (lo + hi + 1) >>> 1;
            if (moved(day.atStartOfDay().plusSeconds(mid)).isBefore(upperExclusive))
            {
                lo = mid;
            }
            else
            {
                hi = mid - 1;
            }
        }
        return day.atStartOfDay().plusSeconds(lo);
    }


    private static boolean isFractional(@Nullable BigDecimal component)
    {
        return component != null && component.stripTrailingZeros().scale() > 0;
    }


    private static long whole(@Nullable BigDecimal component)
    {
        return component == null ? 0 : component.longValueExact();
    }


    private static BigDecimal scaled(@Nullable BigDecimal component, long unit)
    {
        return component == null ? BigDecimal.ZERO : component.multiply(BigDecimal.valueOf(unit));
    }
}
