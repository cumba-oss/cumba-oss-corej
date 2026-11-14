package net.cumba.corej.core.expr.eval;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import net.cumba.corej.core.exec.ScalarSemantics;
import org.jspecify.annotations.Nullable;

/**
 * The hull of an ISO-8601 <b>duration</b> in seconds — the {@code duration}-type sibling of
 * {@link IsoDateBounds} / {@link IsoTimeBounds} ({@code PLAN-engine-gap-dur-order} §5, runbook W1b
 * DO; owner rulings §6.1 Q1 / Q2, 2026-10-07).
 *
 * <p>
 * A duration carries no calendar, so its exact designators have one length each: {@code W} = 7 d,
 * {@code D} = 86 400 s (no DST), {@code H} = 3 600 s, {@code M} after {@code T} = 60 s, {@code S} =
 * 1 s, a fractional lowest component as written. <b>Months and years are ranges</b> (Q1 — the only
 * reading consistent with the date family's "definitely" rule): {@code PnM} = [n × 28 d, n × 31 d],
 * {@code PnY} = [n × 365 d, n × 366 d], a conservative envelope. So {@code PT90M}, {@code PT1H30M}
 * and {@code P0.0625D} are the same point, {@code P1W} is {@code P7D}, and {@code P1M} against
 * {@code P30D} is not decided either way. A leading {@code -} negates the hull (the signed grammar
 * {@code is_valid_duration(x, negative=true)} admits).
 * </p>
 *
 * <p>
 * ⭐ <b>One parser.</b> The text is read by {@link ScalarSemantics#parseDuration} — the same call
 * the validity predicates answer through — so a value is positionable here <b>iff</b>
 * {@code is_valid_duration} says it is a duration (pinned by {@code IsoDurationBoundsTest}).
 * Everything else — blank, junk, {@code P}, a date — is <b>unpositionable</b>: {@link #hull}
 * answers {@code null}, and {@link IsoDurationComparison} reads that as SPEC §5.2(4)'s unbounded
 * hull. Unbounded is out of band ({@code null}), never an in-band saturated sentinel.
 * </p>
 *
 * <p>
 * <b>The engine's own carrier form.</b> {@code duration_between(start, end)} answers a range of
 * durations (each instant is its own hull), which ISO 8601 cannot spell. It is rendered as
 * {@code lower/upper}, two point durations ({@link #renderHull}: {@code P14DT1S/P45DT23H59M59S}),
 * which {@link #hull(String, boolean)} reads back as that range <b>only</b> where the compiler
 * knows the operand is {@code duration_between}'s own result (written, inside a {@code duration(…)}
 * marker, or through a binding holding it). It is <em>not</em> a valid ISO duration for the
 * validity predicates, so a DATA cell spelled {@code PT1H/PT2H} is unpositionable like any other
 * invalid duration (plan §5; runbook W1b fold, R5 B-L1) — the carrier is the family's internal
 * spelling, legible in a report.
 * </p>
 *
 * <p>
 * &#9873; <b>An anchored duration is another matter</b> ({@code PLAN-iso-duration-interval-bounds},
 * {@link #farthest}): in an interval with a duration half ({@code 2003-12-15T10:00/PT2H}, SDTMIG
 * 3.4 &sect;4.4.3.2) the date half <i>does</i> supply a calendar, so a month there is the anchor's
 * month (DI-Q1 (a)) and not Q1's envelope — which stays the reading of a duration on its own. The
 * date portion of a duration before an end ({@code PT2H/2003-12-15T10:00},
 * {@code PLAN-corej-iso-forms-date-portion} DP-Q1 (b)) reads both ends of its computed start:
 * {@link #earliestStart} from the end's lower bound gives the earliest, {@link #latestStart} from
 * its upper bound the latest; the earliest after the latest is a value no start reaches.
 * </p>
 */
public final class IsoDurationBounds
{

    /**
     * A hull in seconds, {@code lower <= upper}; a point when they are equal.
     *
     * @param lower
     *            the shortest duration the value could denote, in seconds
     * @param upper
     *            the longest, in seconds
     */
    public record Hull(double lower, double upper)
    {

        /** Whether the value denotes exactly one duration. */
        public boolean isPoint()
        {
            return lower == upper;
        }
    }

    private static final BigDecimal SECONDS_PER_MINUTE = BigDecimal.valueOf(60);

    private static final BigDecimal SECONDS_PER_HOUR = BigDecimal.valueOf(3_600);

    private static final BigDecimal SECONDS_PER_DAY = BigDecimal.valueOf(86_400);

    private static final BigDecimal SECONDS_PER_WEEK = SECONDS_PER_DAY
            .multiply(BigDecimal.valueOf(7));

    /** The shortest calendar month, in seconds (Q1's envelope). */
    private static final BigDecimal MONTH_LOWER = SECONDS_PER_DAY.multiply(BigDecimal.valueOf(28));

    /** The longest calendar month, in seconds. */
    private static final BigDecimal MONTH_UPPER = SECONDS_PER_DAY.multiply(BigDecimal.valueOf(31));

    /** The shortest calendar year, in seconds. */
    private static final BigDecimal YEAR_LOWER = SECONDS_PER_DAY.multiply(BigDecimal.valueOf(365));

    /**
     * Calendar months in a year, for an anchored duration's {@code 12·Y + M} ({@link #farthest}).
     */
    private static final long MONTHS_PER_YEAR = 12;

    /** The last year a rendered bound can carry (four digits, DI-5). */
    private static final int MAX_YEAR = 9999;

    /** A bound's rendering, {@code yyyy-MM-ddTHH:mm:ss}, locale-free digits. */
    private static final DateTimeFormatter SECOND = DateTimeFormatter
            .ofPattern("uuuu-MM-dd'T'HH:mm:ss", Locale.ROOT);

    /** The last second of a day, the latest start on a day whose every instant is consistent. */
    private static final LocalTime LAST_SECOND = LocalTime.of(23, 59, 59);

    /** The longest calendar year, in seconds. */
    private static final BigDecimal YEAR_UPPER = SECONDS_PER_DAY.multiply(BigDecimal.valueOf(366));

    /** The separator of the engine's own {@code lower/upper} carrier form. */
    private static final char SOLIDUS = '/';

    private IsoDurationBounds()
    {
    }


    /**
     * The hull of a value, or {@code null} when it is not a duration — an ISO-8601 duration
     * (signed). A {@code lower/upper} text is unpositionable here: the carrier is read only by
     * {@link #hull(String, boolean)} for {@code duration_between}'s own result.
     *
     * @param s
     *            the text
     * @return the hull, or {@code null} when unpositionable
     */
    public static @Nullable Hull hull(@Nullable String s)
    {
        return hull(s, false);
    }


    /**
     * The hull of {@code s}, or {@code null} when unpositionable — an ISO-8601 duration (signed),
     * and, where {@code carrier} is set ({@code duration_between}'s own result), also the
     * {@code lower/upper} carrier of two point durations written lower first.
     *
     * @param s
     *            the text
     * @param carrier
     *            whether the text is {@code duration_between}'s own result, so its
     *            {@code lower/upper} carrier positions
     * @return the hull, or {@code null} when unpositionable
     */
    public static @Nullable Hull hull(@Nullable String s, boolean carrier)
    {
        if (s == null)
        {
            return null;
        }
        String t = s.trim();
        int slash = t.indexOf(SOLIDUS);
        if (slash < 0)
        {
            return single(t);
        }
        if (!carrier)
        {
            return null;
        }
        Hull lower = single(t.substring(0, slash));
        Hull upper = single(t.substring(slash + 1));
        if (lower == null || upper == null || !lower.isPoint() || !upper.isPoint()
                || lower.lower() > upper.lower())
        {
            return null;
        }
        return new Hull(lower.lower(), upper.lower());
    }


    private static @Nullable Hull single(String s)
    {
        ScalarSemantics.IsoDuration d = ScalarSemantics.parseDuration(s, true);
        if (d == null)
        {
            return null;
        }
        BigDecimal lower = BigDecimal.ZERO;
        BigDecimal upper = BigDecimal.ZERO;
        BigDecimal exact = BigDecimal.ZERO;
        exact = exact.add(scaled(d.weeks(), SECONDS_PER_WEEK))
                .add(scaled(d.days(), SECONDS_PER_DAY)).add(scaled(d.hours(), SECONDS_PER_HOUR))
                .add(scaled(d.minutes(), SECONDS_PER_MINUTE))
                .add(d.seconds() == null ? BigDecimal.ZERO : d.seconds());
        lower = lower.add(exact).add(scaled(d.months(), MONTH_LOWER))
                .add(scaled(d.years(), YEAR_LOWER));
        upper = upper.add(exact).add(scaled(d.months(), MONTH_UPPER))
                .add(scaled(d.years(), YEAR_UPPER));
        if (d.negative())
        {
            // the bounds swap; `+ 0.0` keeps a zero positive so a record compares as the
            // positive spelling's does
            return new Hull(-upper.doubleValue() + 0.0, -lower.doubleValue() + 0.0);
        }
        return new Hull(lower.doubleValue(), upper.doubleValue());
    }


    private static BigDecimal scaled(@Nullable BigDecimal component, BigDecimal unit)
    {
        return component == null ? BigDecimal.ZERO : component.multiply(unit);
    }


    /**
     * &#9873; <b>An anchored duration</b> ({@code PLAN-iso-duration-interval-bounds}, DI-Q1 (a),
     * owner 2026-11-03): the computed component of an interval with a duration half (SDTMIG 3.4
     * &sect;4.4.3.2, {@code 2003-12-15T10:00/PT2H}) — the rendered UTC {@code bound} moved by the
     * duration {@code d}, forward ({@code start + d}) or backward ({@code end − d}). Unlike the
     * unanchored hull above, the date half supplies the calendar a duration lacks, so a month is
     * the anchor's month: the years and months are added as {@code 12·Y + M} calendar months in the
     * date half's <b>own offset</b> (DI-6; an offset-less or date-only half is UTC, as its bound
     * is), java.time's rule clamping the day-of-month to the month's last day
     * ({@code 2003-01-31/P1M} ends {@code 2003-02-28}); then weeks, days, hours, minutes and
     * seconds as fixed seconds ({@code D} = 86 400 s). A fractional year or month remainder (legal
     * only as the lowest component, {@code P1.5M}) adds Q1's <b>longest</b> length for the fraction
     * (0.5 × 31 d). The fixed seconds are rounded <b>outward</b> to whole seconds (DI-4): a bound
     * second stands for every instant in it, so a fraction moves the bound one second further.
     *
     * <p>
     * &#9873; <b>Backward, the earliest consistent start, exactly</b>
     * ({@code PLAN-corej-iso-forms-date-portion} DP-C12, coordinator call by the hull definition
     * DI-1, veto-able; it replaces PACK L's T2 fold L2, <i>"the earlier of the two orders"</i>):
     * the earliest start whose <b>forward</b> addition reaches {@code bound}, the end's lower bound
     * — the inverse of the addition, which adds the months first and the fixed seconds last. So the
     * fixed seconds come off {@code bound} first, and then the months are undone by the earliest
     * day whose month addition lands on the target's day: the day {@code 12·Y + M} months back,
     * advanced while the clamp still lands it on an earlier day (at most three days), at the
     * target's time of day. Neither plain order is this inverse. Months then time starts
     * {@code P1MT2H/2003-03-01T01:00} at {@code 2003-01-31T23:00}, three days late (every start
     * from {@code 2003-01-28T23:00} reaches it: {@code + P1M} clamps 28–31 January to 28 February),
     * and {@code P1MT2H/2003-12-31} at {@code 2003-11-29T22:00}, a day early (no start before
     * {@code 2003-11-30T22:00} reaches 31 December); the earlier of the two orders kept that early
     * bound, an impossible start in {@code earliest_possible} that also cost {@code IsoDatePortion}
     * the start's day.
     * </p>
     *
     * <p>
     * &#9873; <b>A target day no day's addition lands on keeps the shipped placement</b>
     * ({@code PLAN-corej-iso-forms-date-portion} RV-O23-M M-2 (b), coordinator call, veto-able): a
     * day in the clamp gap — {@code P1M/2003-03-30}, {@code P1M/2003-12-31}: no day plus a month is
     * 30 March or 31 December — is reached by no start, and no ruling decides where the hull of an
     * empty set of starts lies, so the bound stays where it shipped before DP-C12: the earlier of
     * months-then-time and time-then-months (PACK L L2), for a duration without a fixed part the
     * clamp day {@code targetDay − (12·Y + M)} months ({@code 2003-02-28}, {@code 2003-11-30}). It
     * lies before every start past the gap, so the hull still holds every consistent start and
     * stays ordered ({@code s + d >= s}); a shipped hull is not narrowed without a ruling. The
     * date-portion reader asks {@link #earliestStart} instead, which answers the first start past
     * the gap and so sees that no start is consistent.
     * </p>
     *
     * <p>
     * Package-private (DI-13): {@link IsoDateBounds}' interval arm is its caller (the date-portion
     * reader {@code IsoDatePortion} reads {@link #earliestStart} and {@link #latestStart} instead).
     * Only {@code d}'s longest reading matters there (Fix #212 D1 reads the earliest start and the
     * latest end), and with an anchor the duration has one length anyway.
     * </p>
     *
     * @param rawDateHalf
     *            the date half as written (its offset is read here: the bound has lost it)
     * @param bound
     *            the date half's own bound, {@code yyyy-MM-ddTHH:mm:ss} in UTC
     * @param d
     *            the duration half, unsigned ({@link ScalarSemantics#parseDuration})
     * @param forward
     *            {@code true} for {@code start + d}, {@code false} for {@code end − d}
     * @return the moved bound, {@code yyyy-MM-ddTHH:mm:ss} in UTC, or {@code null} when it leaves
     *         year 0000–9999 or a component is too large to add (DI-5)
     */
    static @Nullable String farthest(String rawDateHalf, String bound,
            ScalarSemantics.IsoDuration d, boolean forward)
    {
        try
        {
            BigDecimal years = d.years() == null ? BigDecimal.ZERO : d.years();
            BigDecimal months = d.months() == null ? BigDecimal.ZERO : d.months();
            BigDecimal wholeYears = years.setScale(0, RoundingMode.DOWN);
            BigDecimal wholeMonths = months.setScale(0, RoundingMode.DOWN);
            long calendarMonths = Math.addExact(
                    Math.multiplyExact(wholeYears.longValueExact(), MONTHS_PER_YEAR),
                    wholeMonths.longValueExact());
            BigDecimal seconds = scaled(d.weeks(), SECONDS_PER_WEEK)
                    .add(scaled(d.days(), SECONDS_PER_DAY)).add(scaled(d.hours(), SECONDS_PER_HOUR))
                    .add(scaled(d.minutes(), SECONDS_PER_MINUTE))
                    .add(d.seconds() == null ? BigDecimal.ZERO : d.seconds())
                    .add(years.subtract(wholeYears).multiply(YEAR_UPPER))
                    .add(months.subtract(wholeMonths).multiply(MONTH_UPPER));
            long fixed = seconds.setScale(0, RoundingMode.CEILING).longValueExact();
            LocalDateTime t = LocalDateTime.parse(bound);
            ZoneOffset offset = offsetOf(rawDateHalf);
            if (forward)
            {
                return inRange(plusMonths(t, calendarMonths, offset).plusSeconds(fixed));
            }
            LocalDateTime local = t.atOffset(ZoneOffset.UTC).withOffsetSameInstant(offset)
                    .toLocalDateTime();
            LocalDateTime target = local.minusSeconds(fixed);
            LocalDateTime start = earliestAfter(target, calendarMonths, false);
            if (start == null)
            {
                // M-2 (b): a target day in the clamp gap keeps the shipped placement
                LocalDateTime monthsFirst = local.minusMonths(calendarMonths).minusSeconds(fixed);
                LocalDateTime timeFirst = target.minusMonths(calendarMonths);
                start = timeFirst.isBefore(monthsFirst) ? timeFirst : monthsFirst;
            }
            return inRange(
                    start.atOffset(offset).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime());
        }
        catch (ArithmeticException | DateTimeException _)
        {
            return null;
        }
    }


    /**
     * &#9873; <b>The earliest start of a duration before an end</b>, exactly
     * ({@code PLAN-corej-iso-forms-date-portion} DP-C12 and RV-O23-M M-1): the earliest start
     * {@code s} whose forward addition — {@link #farthest}'s reading, {@code 12·Y + M} calendar
     * months in the end half's own offset with the month-end clamp, then the fixed seconds rounded
     * outward — reaches {@code lower}, the end's lower bound. It is {@link #farthest} backward
     * except in the clamp gap: where no day's addition lands on the target's day it answers the
     * first start past the gap ({@code P1M/2003-03-30}: {@code 2003-03-01T00:00}), where the hull
     * keeps its shipped placement (M-2 (b)). With {@link #latestStart} it brackets every start
     * consistent with {@code dur/end}; a bracket whose earliest start lies after its latest is a
     * value no start reaches. The date-portion reader {@code IsoDatePortion} is its one caller,
     * never a hull.
     *
     * @param rawEndHalf
     *            the end half as its bound was taken from (its offset is read here)
     * @param lower
     *            the end half's lower bound, {@code yyyy-MM-ddTHH:mm:ss} (UTC, or local for an
     *            offset-free half)
     * @param d
     *            the duration half, unsigned ({@link ScalarSemantics#parseDuration})
     * @return the earliest start, {@code yyyy-MM-ddTHH:mm:ss} in the bound's clock, or {@code null}
     *         when it leaves year 0000–9999, a component is too large, or the duration has a
     *         fractional year or month (DP-C11)
     */
    static @Nullable String earliestStart(String rawEndHalf, String lower,
            ScalarSemantics.IsoDuration d)
    {
        if (isFractional(d.years()) || isFractional(d.months()))
        {
            return null;
        }
        try
        {
            long fixed = fixedSeconds(d).setScale(0, RoundingMode.CEILING).longValueExact();
            ZoneOffset offset = offsetOf(rawEndHalf);
            LocalDateTime target = LocalDateTime.parse(lower).minusSeconds(fixed)
                    .atOffset(ZoneOffset.UTC).withOffsetSameInstant(offset).toLocalDateTime();
            LocalDateTime start = earliestAfter(target, calendarMonths(d), true);
            return start == null ? null
                    : inRange(start.atOffset(offset).withOffsetSameInstant(ZoneOffset.UTC)
                            .toLocalDateTime());
        }
        catch (ArithmeticException | DateTimeException _)
        {
            return null;
        }
    }


    /**
     * &#9873; <b>The latest start of a duration before an end</b>
     * ({@code PLAN-corej-iso-forms-date-portion} DP-Q1 (b), owner 2026-11-14): the latest start
     * {@code s} whose forward addition — {@link #farthest}'s DI-Q1 (a) reading, {@code 12·Y + M}
     * calendar months in the end half's own offset with the month-end clamp, then the fixed seconds
     * — does not pass {@code upper}, the end's upper bound. With {@link #earliestStart} from the
     * end's <i>lower</i> bound (the earliest consistent start) it brackets every start consistent
     * with {@code dur/end}; the date-portion reader {@code IsoDatePortion} is its one caller, never
     * a hull.
     *
     * <p>
     * &#9888; {@code farthest} cannot serve here: it reads the longest length, rounds outward and
     * inverts the addition from the end's lower bound — all three the wrong way for this bound.
     * This arm takes the fixed seconds rounded <b>inward</b> ({@code ⌊d⌋}: a bound second stands
     * for every instant in it, so the latest start stays a superset bound), subtracts them, and
     * then finds the latest instant whose month addition lands at or before the result
     * <b>exactly</b>: the day {@code months} back, advanced while the next day's addition still
     * lands within it — a month-end clamp admits up to three more days ({@code P1M/2003-02-28}:
     * every start from 28 to 31 January reaches 28 February) — at the target's time of day when
     * that day lands on the target day, else at {@code 23:59:59} (a target day the source month
     * lacks: {@code P1M/2003-03-30} admits the whole of 28 February). The caller excludes a
     * fractional year or month (DP-C11), which has no shortest reading in {@code java.time}; here
     * it answers {@code null}.
     * </p>
     *
     * @param rawEndHalf
     *            the end half as its bound was taken from (its offset is read here)
     * @param upper
     *            the end half's upper bound, {@code yyyy-MM-ddTHH:mm:ss} (UTC, or local for an
     *            offset-free half)
     * @param d
     *            the duration half, unsigned ({@link ScalarSemantics#parseDuration})
     * @return the latest start, {@code yyyy-MM-ddTHH:mm:ss} in the bound's clock, or {@code null}
     *         when it leaves year 0000–9999, a component is too large, or the duration has a
     *         fractional year or month
     */
    static @Nullable String latestStart(String rawEndHalf, String upper,
            ScalarSemantics.IsoDuration d)
    {
        try
        {
            if (isFractional(d.years()) || isFractional(d.months()))
            {
                return null;
            }
            long fixed = fixedSeconds(d).setScale(0, RoundingMode.FLOOR).longValueExact();
            ZoneOffset offset = offsetOf(rawEndHalf);
            LocalDateTime target = LocalDateTime.parse(upper).minusSeconds(fixed)
                    .atOffset(ZoneOffset.UTC).withOffsetSameInstant(offset).toLocalDateTime();
            return inRange(latestBefore(target, calendarMonths(d)).atOffset(offset)
                    .withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime());
        }
        catch (ArithmeticException | DateTimeException _)
        {
            return null;
        }
    }


    /**
     * The whole years and months of {@code d} as {@code 12·Y + M} calendar months; a fraction is
     * the caller's to exclude ({@link #isFractional}).
     */
    private static long calendarMonths(ScalarSemantics.IsoDuration d)
    {
        return Math.addExact(
                Math.multiplyExact(orZero(d.years()).longValueExact(), MONTHS_PER_YEAR),
                orZero(d.months()).longValueExact());
    }


    /** The weeks, days, hours, minutes and seconds of {@code d} as seconds, unrounded. */
    private static BigDecimal fixedSeconds(ScalarSemantics.IsoDuration d)
    {
        return scaled(d.weeks(), SECONDS_PER_WEEK).add(scaled(d.days(), SECONDS_PER_DAY))
                .add(scaled(d.hours(), SECONDS_PER_HOUR))
                .add(scaled(d.minutes(), SECONDS_PER_MINUTE)).add(orZero(d.seconds()));
    }


    private static BigDecimal orZero(@Nullable BigDecimal component)
    {
        return component == null ? BigDecimal.ZERO : component;
    }


    /** Whether a year or month component has a fraction (DP-C11: no shortest reading). */
    private static boolean isFractional(@Nullable BigDecimal component)
    {
        return component != null && component.stripTrailingZeros().scale() > 0;
    }


    /** {@code t} rendered, or {@code null} outside year 0000–9999 (DI-5). */
    private static @Nullable String inRange(LocalDateTime t)
    {
        return t.getYear() < 0 || t.getYear() > MAX_YEAR ? null : t.format(SECOND);
    }


    /**
     * The earliest {@code s} with {@code s.plusMonths(months) >= target} — {@link #latestBefore}
     * mirrored ({@link #farthest} backward, DP-C12): the addition keeps the time of day and maps
     * days monotonically, so it is the earliest day whose addition is not short of {@code target}'s
     * day, at {@code target}'s time when that day lands on {@code target}'s day. The day
     * {@code months} back never lands after {@code target}'s day (the clamp only shortens) and
     * every earlier day lands before it, so the search runs forward only. When no day lands on
     * {@code target}'s day (the clamp gap) it answers the first second past the gap if
     * {@code pastTheGap}, else {@code null} (the hull's shipped placement, M-2 (b)).
     */
    private static @Nullable LocalDateTime earliestAfter(LocalDateTime target, long months,
            boolean pastTheGap)
    {
        if (months == 0)
        {
            return target;
        }
        LocalDate targetDay = target.toLocalDate();
        LocalDate day = targetDay.minusMonths(months);
        while (day.plusMonths(months).isBefore(targetDay))
        {
            day = day.plusDays(1);
        }
        if (day.plusMonths(months).isEqual(targetDay))
        {
            return day.atTime(target.toLocalTime());
        }
        return pastTheGap ? day.atStartOfDay() : null;
    }


    /**
     * The latest {@code s} with {@code s.plusMonths(months) <= target}: the addition keeps the time
     * of day and maps days monotonically, so it is the latest such day — at {@code target}'s time
     * when that day lands on {@code target}'s day, else at its last second.
     */
    private static LocalDateTime latestBefore(LocalDateTime target, long months)
    {
        if (months == 0)
        {
            return target;
        }
        LocalDate targetDay = target.toLocalDate();
        LocalDate day = targetDay.minusMonths(months);
        while (!day.plusDays(1).plusMonths(months).isAfter(targetDay))
        {
            day = day.plusDays(1);
        }
        return day.plusMonths(months).isEqual(targetDay) ? day.atTime(target.toLocalTime())
                : day.atTime(LAST_SECOND);
    }


    /**
     * {@code t} (UTC) moved by {@code months} calendar months in the date half's {@code offset}
     * (DI-6), java.time's rule clamping the day-of-month.
     */
    private static LocalDateTime plusMonths(LocalDateTime t, long months, ZoneOffset offset)
    {
        if (months == 0)
        {
            return t;
        }
        return t.atOffset(ZoneOffset.UTC).withOffsetSameInstant(offset).plusMonths(months)
                .withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }


    /**
     * The offset the date half's calendar is read in: its trailing {@code Z} / {@code ±hh[:mm]}
     * when it carries a time (the EB1 / MB3 reader, {@link ScalarSemantics#offsetStart}), else UTC
     * — a date-only value ignores an offset, as its bound does, and an offset-less one is UTC by
     * the engine's convention (D25).
     */
    private static ZoneOffset offsetOf(String rawDateHalf)
    {
        String trimmed = rawDateHalf.trim();
        if (trimmed.indexOf('T') < 0)
        {
            return ZoneOffset.UTC;
        }
        int at = ScalarSemantics.offsetStart(trimmed);
        return at < 0 ? ZoneOffset.UTC : ZoneOffset.of(trimmed.substring(at));
    }


    /**
     * The shortest duration {@code s} could denote, rendered as a point duration ({@link #render}),
     * or {@code null} when unpositionable — {@code earliest_possible} over a {@code duration(…)}
     * operand (Q6).
     */
    public static @Nullable String lower(@Nullable String s)
    {
        Hull h = hull(s);
        return h == null ? null : render(h.lower());
    }


    /** The longest duration {@code s} could denote, as {@link #lower}; {@code latest_possible}. */
    public static @Nullable String upper(@Nullable String s)
    {
        Hull h = hull(s);
        return h == null ? null : render(h.upper());
    }


    /**
     * The canonical point form of {@code seconds}: {@code P[nD][T[nH][nM][nS]]} with every
     * component below its unit's size ({@code PT1M30S}, never {@code PT90S}), a fraction on the
     * seconds only, a leading {@code -} for a negative duration, {@code PT0S} for zero. Every
     * rendering positions back to the same point.
     *
     * @param seconds
     *            the duration in seconds
     * @return the ISO-8601 text
     */
    public static String render(double seconds)
    {
        BigDecimal total = BigDecimal.valueOf(Math.abs(seconds));
        BigDecimal days = whole(total.divideToIntegralValue(SECONDS_PER_DAY));
        BigDecimal rest = total.subtract(days.multiply(SECONDS_PER_DAY));
        BigDecimal hours = whole(rest.divideToIntegralValue(SECONDS_PER_HOUR));
        rest = rest.subtract(hours.multiply(SECONDS_PER_HOUR));
        BigDecimal minutes = whole(rest.divideToIntegralValue(SECONDS_PER_MINUTE));
        BigDecimal secs = rest.subtract(minutes.multiply(SECONDS_PER_MINUTE));
        StringBuilder sb = new StringBuilder(24);
        if (seconds < 0)
        {
            sb.append('-');
        }
        sb.append('P');
        if (days.signum() != 0)
        {
            sb.append(days.toPlainString()).append('D');
        }
        boolean time = hours.signum() != 0 || minutes.signum() != 0 || secs.signum() != 0;
        if (time)
        {
            sb.append('T');
            if (hours.signum() != 0)
            {
                sb.append(hours.toPlainString()).append('H');
            }
            if (minutes.signum() != 0)
            {
                sb.append(minutes.toPlainString()).append('M');
            }
            if (secs.signum() != 0)
            {
                sb.append(secs.stripTrailingZeros().toPlainString()).append('S');
            }
        }
        else if (days.signum() == 0)
        {
            sb.append("T0S");
        }
        return sb.toString();
    }


    /** An integral quotient at scale 0, so it renders as {@code 31}, never {@code 31.0}. */
    private static BigDecimal whole(BigDecimal quotient)
    {
        return quotient.setScale(0, RoundingMode.DOWN);
    }


    /**
     * The carrier of a hull: {@link #render} of a point, else {@code lower/upper} — two point
     * durations, which {@link #hull} reads back as the range.
     *
     * @param lower
     *            the shortest duration, in seconds
     * @param upper
     *            the longest, in seconds
     * @return the text
     */
    public static String renderHull(double lower, double upper)
    {
        return lower == upper ? render(lower) : render(lower) + SOLIDUS + render(upper);
    }

}
