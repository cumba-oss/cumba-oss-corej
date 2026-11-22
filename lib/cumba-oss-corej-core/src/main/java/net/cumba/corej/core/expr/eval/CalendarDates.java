package net.cumba.corej.core.expr.eval;

import java.time.Month;
import java.time.Year;

import net.cumba.corej.core.exec.IsoDateComponents;
import net.cumba.corej.core.exec.IsoDatePart;
import net.cumba.corej.core.exec.ScalarSemantics;

/**
 * Calendar-validating ISO-8601 date predicates — the native enhancement over the legacy
 * structural-only checks (decision #4, three-predicate model). On top of the structural shape check
 * ({@link ScalarSemantics#isoComponents(String)}, the structural decoder: lengths 4/7/10/13/16/19
 * with the right separators and ASCII digits, plus the SDTM masked shapes), these additionally
 * reject calendar-impossible values: month outside 1–12, an impossible day-of-month (leap-year
 * aware, exactly {@code LocalDate.of}'s acceptance: {@link #isValidIsoDate}), and out-of-range
 * hour/minute/second. So {@code 2024-13}, {@code 2023-02-29} and {@code 2024-01-01T25:00} are
 * <i>invalid</i> here even though the legacy structural validators accept them — an intentional,
 * parity-whitelisted divergence (Phase 5).
 *
 * <p>
 * &#9873;&#9873; <b>{@code Fix #215} made these mask-aware.</b> An SDTM masked value
 * ({@code 2012-06--}, {@code 2012---15}, {@code ----06-15}) is a <em>legal</em> partial date, so it
 * is now <b>valid</b> here rather than reported by {@code not is_valid_date}. A masked component is
 * <em>unknown</em>, not absent: the calendar checks below still apply to every component the value
 * <b>does</b> carry, so {@code 2012---32} and {@code ----13-01} remain invalid. &#9888; This
 * diverges from the Python {@code date_regex} oracle by design — filed {@code java-only-accepted}
 * under the Java-first policy, not ported.
 * </p>
 *
 * <p>
 * &#9873; <b>{@code PLAN-invalid-date-iso-forms} (2026-10-24) made validity follow the IGs on two
 * further forms</b>, each printed as correct ISO 8601 by SDTMIG 3.2 / 3.3 / 3.4 and SENDIG 3.1 /
 * 3.1.1: the <b>interval with a duration half</b> ({@code 2003-12-15T10:00/PT2H},
 * {@code PT2H/2003-12-15T10:00}; SDTMIG 3.4 &sect;4.4.3.2 p. 41 — IV1, see {@link #isValidDate})
 * and every <b>omitted component</b> written as a single hyphen with its delimiters kept
 * ({@code 2003-12-15T-:15}, {@code 2003-12-15T13:-:17}, {@code -----T07:15}; SDTMIG 3.4 &sect;4.4.3
 * p. 40 — IV2, decoded by {@link ScalarSemantics#isoComponents}). Both are valid and
 * <em>partial</em>. Since {@code PLAN-iso-masked-date-bounds} an omitted-component value with a
 * known year has the hull of its possible instants ({@link IsoDateBounds}; {@code 2003-12-15T-:15}
 * lies within {@code 00:15} … {@code 23:15:59}), and since
 * {@code PLAN-iso-duration-interval-bounds} so has a duration interval whose date half has a year
 * ({@code 2003-12-15T10:00/PT2H} lies within {@code 10:00} … {@code 12:00:59}); the unknown date
 * still has none (IV3 (a)). Neither hull moves a validity answer of a duration interval: its IV1
 * arm returns before any ordering test. &#9888; The masked hull reaches this class: the interval
 * arm's ordering conjunct ({@link IsoDateBounds#intervalDefinitelyInverted}) now applies to a
 * masked-time half too, so {@code 2003-12-15T13:-:17/2003-12-15T12:30} is a backwards — invalid —
 * interval (MB10).
 * </p>
 *
 * <p>
 * Three predicates (all require the value to be calendar-valid ISO at its precision):
 * </p>
 * <ul>
 * <li>{@link #isValidDate(String)} — umbrella: valid at any precision.</li>
 * <li>{@link #isCompleteDate(String)} — valid and all date components present (length
 * 10/16/19).</li>
 * <li>{@link #isPartialDate(String)} — valid but missing components (year- or month-precision, a
 * masked or omitted component, a truncated time, an interval — including, since IV2, a time whose
 * date is the unknown {@code -----}).</li>
 * </ul>
 *
 * <p>
 * A fourth predicate, {@link #isCompleteDatePart(String)} (Fix #157), asks only about the <em>date
 * portion</em> and ignores the time entirely — see its javadoc.
 * </p>
 */
public final class CalendarDates
{

    private CalendarDates()
    {
    }


    /**
     * {@code true} iff {@code s} is a calendar-real ISO-8601 value at any precision.
     *
     * <p>
     * An <b>interval</b> {@code a/b} has <b>exactly two</b> components and is valid in two shapes:
     * </p>
     * <ul>
     * <li>the <b>interval of uncertainty</b> (SDTMIG &sect;4.4.2), two calendar-valid date/times
     * that run forward — {@code 2003-12-10/2003-12-01} is rejected (Fix #212, EC-73; Python accepts
     * it). The ordering test is {@link IsoDateBounds#intervalDefinitelyInverted}, which is
     * conservative twice over: it fires only when no completion of either half is consistent with
     * the other, and only when the pair is backwards <i>as written</i> as well as <i>as
     * instants</i>. So {@code 2003-12-15/2003-12} (Dec 15 lies inside December) and
     * {@code 2012-06-15T10/2012-06-15T10+01:00} (backwards only under the offset-less-means-UTC
     * convention) both stay valid;</li>
     * <li>the <b>interval with a duration half</b> (SDTMIG 3.4 &sect;4.4.3.2, p. 41: <i>"the
     * correct ISO 8601 usage to represent this interval is
     * {@code YYYY-MM-DDThh:mm:ss/PnYnMnDTnHnMnS}"</i>, and
     * {@code PnYnMnDTnHnMnS/YYYY-MM-DDThh:mm:ss} for a duration measured before an end) — one
     * calendar-valid date/time and one <b>unsigned</b> ISO-8601 duration
     * ({@code PLAN-invalid-date-iso-forms} IV1; &sect;4.4.3.1 allows {@code [n]} to be zero or
     * positive only, so {@code 2003-12-15/-P1D} is rejected). Never two durations, and a bare
     * duration is a {@code --DUR} value, not a date. There is no ordering to test: the duration
     * half fixes the other end.</li>
     * </ul>
     * <p>
     * &#9888; Validity, not placement: this arm reads no hull. Since
     * {@code PLAN-iso-duration-interval-bounds} a duration interval with a year-bearing date half
     * is placed by {@link IsoDateBounds} ({@code start + PT2H}, DI-1), but that changes no answer
     * here — the IV1 branch returns before {@link IsoDateBounds#intervalDefinitelyInverted}, and a
     * duration never runs backwards (DI-7).
     * </p>
     */
    public static boolean isValidDate(String s)
    {
        if (s == null)
        {
            return false;
        }
        // ISO interval "a/b" (SDTMIG v3.4 §4.4.2 / SENDIG v3.1.1 §4.4.2 — an interval of
        // uncertainty is RECOMMENDED for an imprecise --DTC, not merely tolerated): valid iff both
        // halves are calendar-valid AND the pair runs forward — or (IV1, SDTMIG 3.4 §4.4.3.2) one
        // half is a calendar-valid date/time and the other an unsigned duration.
        // ⚠ Fix #212 / EC-73 — the ordering conjunct is a coreJ-only divergence. The IG frames the
        // two components as the interval's start and end, so a
        // backwards pair is a wrong data value; Python's date_regex is purely syntactic and
        // accepts it. Reported through not is_valid_date (D9) rather than a new rule, because no
        // conformance sheet carries a row to author one from.
        // ⚠ Cycle note: intervalInverted calls back into isValidDate — but only on a HALF, which
        // carries no solidus, so the recursion terminates in one step. Both classes live in
        // net.cumba.corej.core.expr.eval; the cycle is intra-package and deliberate.
        int slash = s.indexOf('/');
        if (slash >= 0)
        {
            // D6 — SDTMIG defines EXACTLY two components. ⚠ This arm used to recurse on the tail,
            // which accepted a/b/c. Two things were wrong with that, both found by the Fix #212
            // review: (1) it is NOT Python parity — the fork's date_regex
            // (check_operators/helpers.py) is $-anchored with exactly one optional half, so
            // "2003/2004/2005" is False there and was true here; (2) the ordering conjunct below
            // was silently skipped for the FIRST pair, because intervalHalves rejects a
            // three-component value, so "2005/2003" was invalid while "2005/2003/2004" was valid.
            // Rejecting outright fixes both, aligns isValidDate with IsoDateBounds.intervalHalves,
            // and removes an unbounded recursion.
            if (s.indexOf('/', slash + 1) >= 0)
            {
                return false;
            }
            String start = s.substring(0, slash);
            String end = s.substring(slash + 1);
            boolean startIsDuration = isUnsignedDuration(start);
            boolean endIsDuration = isUnsignedDuration(end);
            if (startIsDuration || endIsDuration)
            {
                // IV1 — §4.4.3.2's two shapes; never duration/duration. A duration half cannot be
                // a date (it starts with 'P'), so the two readings never overlap.
                return !(startIsDuration && endIsDuration)
                        && isValidDate(startIsDuration ? end : start);
            }
            return isValidDate(start) && isValidDate(end)
                    && !IsoDateBounds.intervalDefinitelyInverted(s);
        }
        // Reduce to the date/time core (drop a trailing timezone then fractional seconds), then
        // decode that core into its components. The decoder both gates and reads, so — unlike the
        // superseded "structural boolean + charAt at fixed offsets" shape — the calendar checks
        // below cannot index a position the gate never inspected. See IsoDateComponents.
        String core = ScalarSemantics.stripFractionalSeconds(ScalarSemantics.stripTimezone(s));
        IsoDateComponents c = ScalarSemantics.isoComponents(core);
        if (c == null)
        {
            return false;
        }
        // Validate every component the value CARRIES and skip the ones it does not. Every decoded
        // field is 0..99 by construction, so only the ranges below can reject.
        //
        // ⚠⚠ Fix #215 — this used to RETURN at the first ABSENT component, which was sound only
        // while absence was always a trailing run. It is not: a masked value replaces a MIDDLE
        // component, so 2012---15 carries an absent month and a present day, and ----06-15 an
        // absent year with a present month and day. Returning early there would have accepted
        // 2012---32 and ----13-01. See IsoDateComponents.
        if (c.month() != IsoDateComponents.ABSENT && (c.month() < 1 || c.month() > 12))
        {
            return false;
        }
        if (c.day() != IsoDateComponents.ABSENT && !dayIsPossible(c))
        {
            return false;
        }
        if (c.hour() != IsoDateComponents.ABSENT && c.hour() > 23)
        {
            return false;
        }
        if (c.minute() != IsoDateComponents.ABSENT && c.minute() > 59)
        {
            return false;
        }
        return c.second() == IsoDateComponents.ABSENT || c.second() <= 59;
    }


    /**
     * The duration half of a &sect;4.4.3.2 interval: a valid ISO-8601 duration <b>without</b> a
     * sign. {@code is_valid_duration(x, negative=true)} accepts a leading {@code -} (EC-20); the
     * IG's {@code [n]} is zero or positive only, and a signed half would make the interval's
     * direction ambiguous, so the unsigned grammar is the one asked here (IV1, review M4).
     */
    private static boolean isUnsignedDuration(String half)
    {
        return !ScalarSemantics.isInvalidDuration(half, false);
    }


    /**
     * Whether {@code c}'s day-of-month is possible — {@code c.day()} is known to be present, and
     * {@code c.month()} has already been range-checked when it is present.
     *
     * <p>
     * &#9873; A masked component is <b>unknown, not absent from the calendar</b>: the value denotes
     * some real date, so the day is possible exactly when <em>some</em> completion of the unknown
     * components admits it. That is the same "interval of uncertainty" reading
     * {@code IsoDateBounds.hull} uses when it clamps {@code 2012---31} to December rather than
     * rejecting it, and the two must not disagree about which masked values exist.
     * </p>
     */
    private static boolean dayIsPossible(IsoDateComponents c)
    {
        int day = c.day();
        if (day < 1)
        {
            return false;
        }
        if (c.month() == IsoDateComponents.ABSENT)
        {
            // Month unknown (2012---15): possible iff some month can hold the day. Every year has
            // a 31-day month, so this is the plain 1..31 range and the year cannot narrow it.
            return day <= 31;
        }
        if (c.year() == IsoDateComponents.ABSENT)
        {
            // Year unknown (----02-29): possible iff some year's copy of that month can hold the
            // day — February's 29 in a leap year, every other month's fixed length.
            return day <= Month.of(c.month()).maxLength();
        }
        // Leap-aware, exactly LocalDate.of's acceptance (2023-02-29 and 2024-04-31 are refused),
        // without the exception it throws for them.
        return isValidIsoDate(c.year(), c.month(), day);
    }


    /**
     * Whether {@code LocalDate.of(year, month, day)} accepts the triple &mdash; exactly its
     * acceptance, without its exception (PLAN-engine-exceptions-as-control-flow EX-A8): the year
     * within {@link Year#MIN_VALUE} &hellip; {@link Year#MAX_VALUE}, the month 1&ndash;12 and the
     * day 1 &hellip; the month's length in the proleptic Gregorian calendar
     * ({@link IsoDatePart#lengthOfMonth}, the engine's one copy of the leap rule). Allocates
     * nothing and never throws.
     *
     * <p>
     * &#9873; Exact, not merely sound: it replaces the {@code LocalDate.of} call and its catch at
     * its callers instead of standing in front of them, so it must refuse every triple the JDK
     * refuses, and accept every other ({@code IsoCalendarValidityDifferentialTest}, exhaustive
     * against {@code LocalDate.of}).
     * </p>
     *
     * @param year
     *            the proleptic year
     * @param month
     *            the month of the year
     * @param day
     *            the day of the month
     * @return whether the triple is a date
     */
    public static boolean isValidIsoDate(int year, int month, int day)
    {
        return year >= Year.MIN_VALUE && year <= Year.MAX_VALUE && month >= 1 && month <= 12
                && day >= 1 && day <= IsoDatePart.lengthOfMonth(year, month);
    }


    /** {@code true} iff {@code s} is calendar-valid and structurally complete (length 10/16/19). */
    public static boolean isCompleteDate(String s)
    {
        return isValidDate(s) && ScalarSemantics.isCompleteDate(s);
    }


    /** {@code true} iff {@code s} is calendar-valid but missing components (not complete). */
    public static boolean isPartialDate(String s)
    {
        return isValidDate(s) && !ScalarSemantics.isCompleteDate(s);
    }


    /**
     * {@code true} iff the <b>date portion</b> of {@code s} — its first {@value IsoDatePart#LENGTH}
     * characters — is a complete, calendar-valid {@code YYYY-MM-DD} date, <b>whatever follows
     * it</b> (Fix #157). Exactly equivalent to {@code isCompleteDate(prefix(s, 10))}, since
     * {@code prefix} yields the whole string when it is shorter than the requested length and no
     * string shorter than {@value IsoDatePart#LENGTH} can be a complete date.
     *
     * <p>
     * This is the predicate SDTMIG §4.4.4's study-day derivation actually needs (it compares the
     * <b>date portion</b> of the two date/time variables). It differs from the other three on
     * exactly one class of value: a complete date carrying a <b>truncated time</b>, e.g.
     * {@code 2020-01-01T10} (length 13), which {@link #isCompleteDate(String)} rejects and
     * {@link #isPartialDate(String)} accepts, but whose date portion is complete.
     * </p>
     *
     * <table>
     * <caption>Contract</caption>
     * <tr>
     * <th>{@code s}</th>
     * <th>result</th>
     * </tr>
     * <tr>
     * <td>{@code null} / {@code ""}</td>
     * <td>{@code false}</td>
     * </tr>
     * <tr>
     * <td>{@code "banana"}, {@code "2020-13-45"}, {@code "2020-02-30"}</td>
     * <td>{@code false}</td>
     * </tr>
     * <tr>
     * <td>{@code "2020"}, {@code "2020-01"}</td>
     * <td>{@code false}</td>
     * </tr>
     * <tr>
     * <td>{@code "2020-01-01"}</td>
     * <td>{@code true}</td>
     * </tr>
     * <tr>
     * <td>{@code "2020-01-01T10"}</td>
     * <td>{@code true}</td>
     * </tr>
     * <tr>
     * <td>{@code "2020-01-01T10:30:00"}</td>
     * <td>{@code true}</td>
     * </tr>
     * <tr>
     * <td>{@code "2020-01-01Tbanana"}</td>
     * <td>{@code true} — only the date portion is judged</td>
     * </tr>
     * <tr>
     * <td>{@code "2003-12-15/2003-12-20"}, {@code "2003-12-15T10:00/PT2H"}</td>
     * <td>{@code true} — an interval is judged by its start (DP-C3)</td>
     * </tr>
     * <tr>
     * <td>{@code "PT2H/2003-12-15T10:00"}, {@code "P2D/2003-12-15"}</td>
     * <td>{@code true} — every start consistent with the duration before the end falls on one day
     * (15 and 13 December)</td>
     * </tr>
     * <tr>
     * <td>{@code "PT2H/2003-12-15"}, {@code "P1M/2003-02-28"},
     * {@code "P0.5M/2003-12-15T10:00"}</td>
     * <td>{@code false} — the computed start spans two or more days, or the duration has a
     * fractional year or month (DP-C11)</td>
     * </tr>
     * </table>
     *
     * <p>
     * ⚠ The last row is deliberate, not an oversight: a structurally broken <em>time</em> is the
     * business of {@code is_valid_date}, which owns it in both engines. This predicate asserts one
     * thing only.
     * </p>
     * <p>
     * Read by {@link IsoDatePortion#epochDay(String)}: for every text not starting with {@code P}
     * that is {@link IsoDatePart#isComplete(String)} at fixed positions, without a
     * {@code substring} or a {@code LocalDate} ({@code PLAN-engine-date-parse-hotspots}) — its
     * language exactly {@code isCompleteDate} over the ten-character prefix, pinned by
     * {@code IsoDatePartDifferentialTest} against that unchanged public predicate. A
     * {@code duration/end} value ({@code PT2H/2003-12-15T10:00}, SDTMIG 3.4 &sect;4.4.3.2) has a
     * complete date portion iff its computed start's local day is determined
     * ({@code PLAN-corej-iso-forms-date-portion} DP-Q1 (b), owner 2026-11-14), the answer
     * {@code dy} and {@code date_diff_days} read too.
     * </p>
     */
    public static boolean isCompleteDatePart(String s)
    {
        return s != null && IsoDatePortion.epochDay(s) != IsoDatePart.NOT_A_DATE;
    }

}
