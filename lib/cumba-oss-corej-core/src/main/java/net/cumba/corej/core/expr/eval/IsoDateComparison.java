package net.cumba.corej.core.expr.eval;

import java.util.concurrent.atomic.LongAdder;
import net.cumba.corej.core.exec.ScalarSemantics;
import org.jspecify.annotations.Nullable;

/**
 * Q16 — the {@code date_*} comparison family, evaluated over the <b>hull</b> a possibly-incomplete
 * ISO-8601 value denotes rather than over its raw text.
 *
 * <p>
 * ⭐ <b>Phase 3b of {@code PLAN-typed-expression-engine}: this class IS the {@code date} type's
 * comparison operator</b> (SPEC §5.2 / D71a). Its three branches are re-homed, not retired — the
 * {@link Side}'s common-precision normalisation is §5.2(1), the complete-vs-complete point compare
 * §5.2(2), the ∀-over-clipped-hulls rule §5.2(3), and the unbounded-hull all-false verdict §5.2(4).
 * The compiler reaches it through the {@code date()} conversion's family routing
 * ({@code ExprCompiler.compileDate} → {@link Primitives#dateComparison}), and {@code date_overlaps}
 * is defined as the negation of its {@code !=} ({@code TemporalPredicates}).
 * {@link IsoTimeComparison} is the {@code time} type's mirror.
 * </p>
 *
 * <h2>The rule</h2>
 * <p>
 * A partial date denotes a <b>range</b>, and a comparison quantifies over it: <b>{@code A op B}
 * means "A op <i>every</i> candidate of B"</b> — uniform &forall; for all six operators, two-valued
 * (there is deliberately no INDETERMINATE). Written over the bounds:
 * </p>
 * <table border="1">
 * <caption>The &forall; test per operator</caption>
 * <tr>
 * <th>operator</th>
 * <th>test</th>
 * </tr>
 * <tr>
 * <td>{@code A < B}</td>
 * <td>{@code upper(A) < lower(B)}</td>
 * </tr>
 * <tr>
 * <td>{@code A > B}</td>
 * <td>{@code lower(A) > upper(B)}</td>
 * </tr>
 * <tr>
 * <td>{@code A <= B}</td>
 * <td>{@code upper(A) <= lower(B)}</td>
 * </tr>
 * <tr>
 * <td>{@code A >= B}</td>
 * <td>{@code lower(A) >= upper(B)}</td>
 * </tr>
 * <tr>
 * <td>{@code A == B}</td>
 * <td>both hulls are points <b>and</b> equal</td>
 * </tr>
 * <tr>
 * <td>{@code A != B}</td>
 * <td>the hulls are <b>disjoint</b></td>
 * </tr>
 * </table>
 *
 * <h2>&#9873;&#9873; Why complete-vs-complete does not go through the hulls</h2>
 * <p>
 * {@link IsoDateBounds} renders every bound at <b>second</b> precision, so a day-precision value's
 * hull is {@code [T00:00:00, T23:59:59]} — a span, not a point. That is exactly right for EC-46's
 * extreme selection, which only ever compares a lower against a lower or an upper against an upper
 * (the padding suffix cancels). The &forall; rule above does the opposite: it mixes a
 * <em>lower</em> against an <em>upper</em>, and there the suffix no longer cancels. Applied naively
 * it would make {@code 2026-01-17 >= 2026-01-17} <b>false</b> ({@code T00:00:00 >= T23:59:59}),
 * silencing every {@code date_greater_than_or_equal_to} rule on equal dates.
 * </p>
 * <p>
 * &#8658; When <b>both</b> operands are calendar-complete dates
 * ({@link CalendarDates#isCompleteDate}, i.e. day precision or finer) <b>and both cores are
 * readable</b> ({@link IsoDateBounds#isReadableCore}) the comparison is delegated to
 * {@link ScalarSemantics#compareIso} + {@link ScalarSemantics#matchCmp} over the operands'
 * <b>cores</b> ({@link IsoDateBounds#core} — trailing blanks dropped, a value led by a blank
 * refused, normalised to UTC, fractional seconds stripped; {@code Fix #250}). A value's precision
 * is its <b>uncertainty</b> only when it is incomplete; a complete date is a known point at its own
 * granularity, and two complete dates are compared at the coarser of the two core precisions — the
 * owner's 2026-08-13 ruling: <i>"if the date is complete in both and none is partial, we take the
 * minimal precision of both values and use fast path compare (no interval). We only take the
 * interval if one of the values has a definitive partial."</i>
 * </p>
 *
 * <h2>&#9873;&#9873; The readability conjunct ({@code Fix #229}) — why it is not redundant</h2>
 * <p>
 * {@link IsoDateBounds#core} strips <b>one</b> decoration; {@link CalendarDates#isCompleteDate}
 * normalises its argument and therefore strips a <b>second</b> time. On a <i>stacked</i> tail the
 * two disagree, and the fast path then compared the <b>raw</b> operands: {@code 2012-06-15ZZ <
 * 2012-06-16ZZ} answered {@code true} for two values whose hulls are both {@code null} and which
 * {@link CalendarDates#isValidDate} calls invalid dates. Asking
 * {@link IsoDateBounds#isReadableCore} — the <b>same</b> predicate {@code IsoDateBounds.halfBound}
 * and {@link IsoDateBounds#isDetermined} ask, deliberately not a copy — sends such an operand to
 * the hull path instead, where its {@code null} bound answers {@code false} for all six operators.
 * &#9888; The conjuncts stay load-bearing now that the <b>cores</b> are compared:
 * {@code compareIso} strips a trailing decoration itself, so without them
 * {@code core("2012-06-15ZZ")} = {@code "2012-06-15Z"} would read as a date again — measured,
 * dropping them reopens all 2 565 moved pairs.
 * </p>
 * <p>
 * &#9888; {@code Fix #229} is strictly a <b>narrowing</b>: measured differentially over the whole
 * {@code IsoDateCorpus} <b>pair</b> space, 2 565 ordered pairs / 7 695 verdicts move and every one
 * of them moves {@code true} &rarr; {@code false}, always with an operand
 * {@link CalendarDates#isValidDate} already rejects. So that fix moved no comparison between two
 * valid dates.
 * </p>
 * <p>
 * &#9888;&#9888; <b>What {@code Fix #229} did NOT close — and {@code Fix #250} then did.</b> The
 * conjuncts gate on the <b>cores</b>, and the branch used to compare the <b>raw</b> operands — the
 * pre-Q16 path verbatim. {@code compareIso} normalises differently from {@link IsoDateBounds#core}
 * (no trim, no fractional-second strip, and its {@link ScalarSemantics#detectIsoPrecision} tier is
 * a <i>length</i> bucket), so {@code "2012-06-15.000" < "2012-06-15T10:30:45"} answered
 * {@code true}: the first read as hour precision and {@code '.' < 'T'}. Measured over
 * {@code IsoDateCorpus}: <b>260</b> ordered <i>valid/valid</i> readable-core pairs / 1 040 verdicts
 * read differently raw than through their cores — every moved pair carries a {@code '.'}-tail on at
 * least one side, and every one flips to <i>equal</i> under the core reading (520 verdicts
 * {@code false} &rarr; {@code true}, 520 the other way). {@code Fix #250} hands the cores to
 * {@code compareIso}, closing the family with zero residue (the core reading is idempotent,
 * measured). The unmeasured sibling — a <b>leading-space</b> operand, which
 * {@code Primitives.dateComparison} passes through untrimmed — briefly compared through a trimmed
 * core; since PF-cumba-corej round 3 (GS4 (b) applied to the date shapes by precedent) a value led
 * by a blank has no core and no hull, so {@code fires(" 2012-06-15", "2012-06-15", ==)} is
 * {@code false} and the {@code !=} of it fires (one side unbounded).
 * {@code IsoDateComparisonReadableCoreTest} pins both.
 * </p>
 * <p>
 * Otherwise — at least one operand is a truncated partial, a masked form, blank or junk — the hull
 * rule applies, with both hulls clipped to a common precision of at least {@link #DAY_PRECISION}
 * characters (see {@link Side}), so a day-precision operand is a <b>point</b> and the mixed
 * lower/upper test is sound.
 * </p>
 *
 * <h2>Saturating bounds — "every PREDICATE false" is emergent, and {@code negate} then flips
 * it</h2>
 * <p>
 * A blank, a junk token ({@code UNKNOWN}), a calendar-impossible date ({@code 2026-02-30}) and a
 * <b>year-masked</b> value ({@code ----06-15}) alike have an <b>unbounded</b> hull:
 * {@link IsoDateBounds#lower} / {@link IsoDateBounds#upper} return {@code null} for all of them.
 * Every one of the six tests above is then false, with no per-operator guard clause to forget.
 * </p>
 * <p>
 * ⭐⭐ <b>H1b (owner, 2026-09-17): the unbounded verdict answers {@code negate}, not a bare
 * {@code false}</b> — <i>"an unpositionable RIGHT operand must answer like an unpositionable LEFT
 * one … I would state this is correct when it fires."</i> So the five plain operators still answer
 * {@code false} ({@code negate} is only ever set by {@code date_not_equal_to}) and
 * {@code date_not_equal_to} <b>fires</b>.
 * </p>
 * <p>
 * ⚠⚠ <b>The defect this closes was an ASYMMETRY, and the left side was only half-right.</b>
 * {@code Primitives.compareCells} short-circuits a {@code ScalarSemantics.isMissing} LEFT cell to
 * {@code negate} before any hull is built — so a <em>blank</em> left operand already fired under
 * {@code !=} — while an unpositionable RIGHT operand resolves to {@code ""}, misses that
 * short-circuit, reaches this class and was silent. ⚑ But {@code isMissing} is
 * missing-<em>or-empty</em>, so it never covered a <b>masked</b> or <b>junk</b> LEFT operand
 * either: {@code date(----06-15) != X} was silent too, while {@code date(BLANK) != X} fired. Both
 * asymmetries — left/right, and blank/masked within the left — close here rather than at the
 * short-circuit, because this is the one place that knows a hull is unbounded.
 * </p>
 * <p>
 * ⚑ A genuine {@link net.cumba.datatable.values.MissingValue} never reaches this class: D96c sends
 * it to {@code Primitives.missingVerdict} and D34 #5's total order instead. This clause is about
 * positionally-unreadable <b>strings</b> only.
 * </p>
 * <p>
 * &#9888; Unbounded is represented <b>out of band</b> (a {@code null} bound), never as an in-band
 * {@code 0000-01-01} / {@code 9999-12-31}: {@code 9999} is a real clinical "ongoing" sentinel and a
 * study literally carrying {@code 9999-12-31} would otherwise make {@code A >= upper("")} fire.
 * </p>
 * <p>
 * &#9888; Complementarity is broken for such operands in the four ORDER operators, deliberately:
 * {@code A < junk} and {@code A >= junk} are <b>both</b> false — <i>you cannot compare against a
 * value you do not have.</i> ⚠ It used to be broken for the equality pair as well ({@code A == ""}
 * and {@code A != ""} both false); H1b restored that half, so {@code A != junk} now fires while
 * {@code A == junk} stays false.
 * </p>
 *
 * <h2>&#9888;&#9888; The boundary with EC-46 / Fix #142 — deliberately NOT unified</h2>
 * <p>
 * Saturation belongs to this class only. {@code min_date} / {@code max_date} keep EC-46's rule that
 * an unpositionable value <i>wins every extreme</i> (the extreme becomes no value). Under
 * saturation {@code max{2012-06-15, ----06-15}} would answer {@code 9999-06-15} — a
 * confident-looking answer that is false. {@link IsoDateBounds} therefore still returns
 * {@code null} rather than a saturated bound, and this class is the only place that reads that
 * {@code null} as "spans everything".
 * </p>
 */
public final class IsoDateComparison
{

    /** {@code YYYY-MM-DD} — the coarsest precision the hull rule ever compares at. */
    private static final int DAY_PRECISION = 10;

    /** Second precision — the width {@link IsoDateBounds} renders its bounds at. */
    private static final int MAX_PRECISION = 19;

    /** The number of precision tiers {@link #readOrderBounds} reports ({@code 0..3}). */
    public static final int ORDER_TIERS = 4;

    /**
     * Per precision tier, the divisor that truncates a packed bound ({@link #readOrderBounds}) to
     * the tier's digits — exactly {@link #fires}' clip of the rendered bound to 10 / 13 / 16 / 19
     * characters: {@code yyyyMMdd}, {@code …HH}, {@code …HHmm}, {@code …HHmmss}.
     */
    private static final long[] TIER_DIVISORS =
    {
            1_000_000L, 10_000L, 100L, 1L
    };

    private IsoDateComparison()
    {
    }


    /**
     * The per-row verdict of a {@code date_*} comparison between two ISO-8601 strings.
     *
     * @param a
     *            the left operand's string form.
     * @param b
     *            the right operand's string form.
     * @param direction
     *            {@code 0} = equality, {@code 1} = greater, {@code -1} = less — the
     *            {@link ScalarSemantics#matchCmp} convention.
     * @param orEqual
     *            whether the operator admits equality ({@code >=} / {@code <=}; also set for
     *            {@code ==} / {@code !=}).
     * @param negate
     *            whether the operator is the negated form. Only {@code date_not_equal_to} sets it,
     *            and it always arrives with {@code direction == 0}; for a hypothetical negated
     *            inequality the plain complement is returned, which is <i>"not definitely X"</i>
     *            and over-reports — no such expression exists in the corpus. ⭐ H1b: it is also the
     *            answer for an <b>unbounded</b> hull on either side, so the negated operator fires
     *            there instead of going silent.
     * @return {@code true} iff the leaf fires for this row.
     */
    public static boolean fires(String a, String b, int direction, boolean orEqual, boolean negate)
    {
        return fires(new Side(a, false), new Side(b, false), direction, orEqual, negate);
    }


    /**
     * {@link #fires(String, String, int, boolean, boolean)} over two operands already read
     * ({@link Side}) — the one implementation; the string form reads both operands here.
     */
    static boolean fires(Side a, Side b, int direction, boolean orEqual, boolean negate)
    {
        String coreA = a.core;
        String coreB = b.core;
        if (coreA != null && coreB != null && a.complete && b.complete)
        {
            // Fix #229 — the readability conjuncts are NOT redundant with isCompleteDate: core()
            // strips once and isCompleteDate strips again. Without them "2012-06-15ZZ" <
            // "2012-06-16ZZ" answered true for two values with null hulls — and they still gate
            // this branch now that the CORES are compared, because compareIso strips a trailing
            // decoration itself: core("2012-06-15ZZ") is "2012-06-15Z", which compareIso would
            // read as a date again (measured: dropping the conjuncts reopens all 2 565 moved
            // pairs). Shared with IsoDateBounds.halfBound/isDetermined, never copied.
            //
            // Fix #250 — the comparison runs on the CORES. The pre-Q16 path classified on the
            // cores and then compared the raw operands, so a fractional-second tail reached
            // compareIso unstripped (it shifts detectIsoPrecision's length bucket, and '.' sorts
            // before 'T': "2012-06-15.000" < "2012-06-15T10:30:45" answered true) and a
            // leading-space operand never compared equal to its trimmed twin. Two complete dates
            // are points at their own granularity, compared at the coarser of the two CORE
            // precisions.
            return negate != ScalarSemantics.matchCmp(ScalarSemantics.compareIso(coreA, coreB),
                    direction, orEqual);
        }
        int prec = Math.max(a.precision(), b.precision());
        String loA = clip(a.lower(), prec);
        String hiA = clip(a.upper(), prec);
        String loB = clip(b.lower(), prec);
        String hiB = clip(b.upper(), prec);
        if (loA == null || hiA == null || loB == null || hiB == null)
        {
            // H1b — unbounded on at least one side: every one of the six PREDICATES is false, and
            // negate flips it, exactly as an unpositionable LEFT operand already answered through
            // compareCells' missing short-circuit. So date_not_equal_to FIRES here and the other
            // five stay silent. See this class' "Saturating bounds" javadoc for the asymmetry this
            // closes (right vs left, AND masked vs blank within the left).
            return negate;
        }
        // J-a fold 2 (MED): the EB1 shape is a point at its OWN grain, the local hour — two equal
        // hulls that are each one unit of their tier are the same value (T08+05:30 == T08+05:30,
        // == T13+10:30), exactly as the clip at the hour tier makes T08 == T08 a point; the
        // sub-hour shape spans two UTC hour buckets, so the clip cannot say it. A minute inside
        // the hour stays indeterminate both ways.
        boolean sameUnit = a.unitHull && b.unitHull && loA.equals(loB) && hiA.equals(hiB);
        if (direction == 0)
        {
            // != stays `disjoint` (equal hulls are not disjoint)
            return negate ? disjoint(loA, hiA, loB, hiB)
                    : sameUnit || samePoint(loA, hiA, loB, hiB);
        }
        boolean verdict = direction > 0 ? orEqual ? loA.compareTo(hiB) >= 0 : loA.compareTo(hiB) > 0
                : orEqual ? hiA.compareTo(loB) <= 0 : hiA.compareTo(loB) < 0;
        // J-a fold 3 (MED): the same point admits <= and >= (as T08 <= T08 does); the strict < / >
        // stay false for it — a point is never before or after itself
        return negate != ((orEqual && sameUnit) || verdict);
    }


    /**
     * EL4 ({@code relation="same_or_next_day"}): the number of calendar days by which every
     * candidate of {@code start} lies after every candidate of {@code end} — the calendar day of
     * {@code start}'s earliest instant minus the calendar day of {@code end}'s latest instant, both
     * read from the UTC-normalised hull ({@link IsoDateBounds#lower} / {@link IsoDateBounds#upper},
     * D25). {@code 2020-01-01 → 2020-01-03} is {@code 2} (a certain gap of two days),
     * {@code 2020-01-01T08:00 → 2020-01-02T20:00} is {@code 1}, {@code 2020-01 → 2020-03-05} is
     * {@code 34}; a value at or below {@code 1} leaves the pair open or adjacent.
     *
     * @param end
     *            the earlier record's value (the {@code name} cell)
     * @param start
     *            the next record's value
     * @return the day distance, or {@link Long#MIN_VALUE} when either hull is unbounded (an
     *         unpositionable value takes no part, SPEC §5.2(4))
     */
    static long certainGapDays(String end, String start)
    {
        return certainGapDays(Side.readOnce(end), Side.readOnce(start));
    }


    /**
     * EL4's whole day window on two character values: the pair corresponds when both hulls are
     * bounded, the certain gap is below two days ({@link #certainGapDays}) and D71a's strict
     * {@code end > start} does not fire. Each value is read <b>once</b> ({@link Side#readOnce}: one
     * {@link IsoDateBounds#hullOf} pass for both bounds) and the reading serves the gap and the
     * overlap test alike — the neighbour pair loop calls this per pair.
     *
     * @param end
     *            the earlier record's value
     * @param start
     *            the next record's value
     * @return whether the hulls leave the pair within the window
     */
    static boolean withinDayWindow(String end, String start)
    {
        Side e = Side.readOnce(end);
        Side s = Side.readOnce(start);
        long gap = certainGapDays(e, s);
        return gap != Long.MIN_VALUE && gap < 2 && !fires(e, s, 1, false, false);
    }


    private static long certainGapDays(Side end, Side start)
    {
        String endUpper = end.upper();
        String startLower = start.lower();
        if (endUpper == null || startLower == null || end.lower() == null || start.upper() == null)
        {
            return Long.MIN_VALUE;
        }
        return dayGap(endUpper, startLower);
    }


    /**
     * The calendar days from {@code endUpper}'s day to {@code startLower}'s, two bounds
     * {@link IsoDateBounds} rendered ({@code yyyy-MM-dd…}); {@link Long#MIN_VALUE} when either
     * reads no calendar day. That cannot happen for a bound of the documented shape — the catch
     * guards the promise {@link IsoDateBounds} makes, and positions nothing rather than fail a
     * whole run.
     *
     * @param endUpper
     *            the earlier record's upper bound
     * @param startLower
     *            the next record's lower bound
     * @return the day distance, or {@link Long#MIN_VALUE}
     */
    static long dayGap(String endUpper, String startLower)
    {
        try
        {
            return epochDay(startLower) - epochDay(endUpper);
        }
        catch (java.time.DateTimeException | IndexOutOfBoundsException e)
        {
            // a bound IsoDateBounds rendered but no calendar day reads: positions nothing
            return Long.MIN_VALUE;
        }
    }


    /** The epoch day of a rendered bound's calendar day ({@code yyyy-MM-dd…}). */
    private static long epochDay(String bound)
    {
        return java.time.LocalDate.parse(bound.substring(0, DAY_PRECISION)).toEpochDay();
    }


    /**
     * EL5 ({@code PLAN-engine-limits-unowned} §6b, {@code is_increasing_by_date}): one operand of
     * D71a's strict {@code <} ({@code fires(a, b, -1, false, false)}) as an order sweep reads it,
     * from the same {@link Side} reading {@link #fires} takes — the hull's lower and upper bound
     * packed as the fourteen digits of their second-precision rendering ({@code yyyyMMddHHmmss}:
     * numeric order is exactly the string order {@link #fires} compares), and the precision tier
     * the hull is clipped at ({@code 0..3} = day, hour, minute, second; {@link Side}'s floor at a
     * day and cap at a second).
     *
     * <p>
     * For two positionable operands {@code a}, {@code b} with tiers {@code ta}, {@code tb}:
     * {@code fires(a, b, -1, false, false)} is
     * {@code orderKey(upper(a), max(ta, tb)) < orderKey(lower(b), max(ta, tb))}
     * ({@link #orderKey}). On the hull branch that is {@link #fires}' own test by construction —
     * the clip precision is the pair's {@code max}, which no per-operand bound can reproduce alone
     * ({@code DateOrderViolationsDifferentialTest} holds the counter-example
     * {@code 2003-11-30/2003-12-01T05 < 2003-12-01T10/2003-12-15}: two intervals of mixed
     * precision, false at the day the pair clips to, true at full precision). On the fast branch
     * (two complete dates) the core compare at the coarser precision agrees with it because a
     * complete value's bounds are its core padded to its own tier — measured over the
     * {@code IsoDateCorpus} pair space by that differential, never assumed. An unbounded operand
     * answers {@code false} in either position, so it is reported as not positionable.
     * </p>
     *
     * @param value
     *            the operand's string form, or {@code null}
     * @param lower
     *            receives the packed lower bound at {@code at}
     * @param upper
     *            receives the packed upper bound at {@code at}
     * @param tier
     *            receives the precision tier at {@code at}
     * @param at
     *            the index to write
     * @return {@code false} (nothing written) when the operand has no bounded hull
     */
    public static boolean readOrderBounds(@Nullable String value, long[] lower, long[] upper,
            byte[] tier, int at)
    {
        if (value == null)
        {
            return false;
        }
        Side side = Side.readOnce(value);
        String lo = side.lower();
        String hi = side.upper();
        if (lo == null || hi == null)
        {
            return false;
        }
        lower[at] = packed(lo);
        upper[at] = packed(hi);
        tier[at] = (byte) switch (side.precision())
        {
        case DAY_PRECISION -> 0;
        case 13 -> 1;
        case 16 -> 2;
        case MAX_PRECISION -> 3;
        default -> throw new IllegalStateException(
                "a hull precision outside day / hour / minute / second: " + side.precision());
        };
        return true;
    }


    /**
     * A packed bound ({@link #readOrderBounds}) truncated to a precision tier — the numeric form of
     * {@link #fires}' clip of the rendered bound to that tier's width.
     *
     * @param packed
     *            a packed bound
     * @param tier
     *            the tier, {@code 0..3}
     * @return the bound's digits down to the tier
     */
    public static long orderKey(long packed, int tier)
    {
        return packed / TIER_DIVISORS[tier];
    }


    /**
     * The fourteen digits of a bound {@link IsoDateBounds} rendered as {@code yyyy-MM-ddTHH:mm:ss}
     * (its documented shape: every bound is rendered at second precision so bounds of mixed tiers
     * compare as plain strings). A bound of any other shape is an engine invariant broken, never
     * data — refused loudly rather than ordered wrongly.
     */
    static long packed(String bound)
    {
        if (bound.length() != MAX_PRECISION)
        {
            throw malformedBound(bound);
        }
        long v = 0;
        for (int i = 0; i < MAX_PRECISION; i++)
        {
            char ch = bound.charAt(i);
            char separator = switch (i)
            {
            case 4, 7 -> '-';
            case DAY_PRECISION -> 'T';
            case 13, 16 -> ':';
            default -> '\0';
            };
            if (separator != '\0')
            {
                if (ch != separator)
                {
                    throw malformedBound(bound);
                }
                continue;
            }
            if (ch < '0' || ch > '9')
            {
                throw malformedBound(bound);
            }
            v = v * 10 + ch - '0';
        }
        return v;
    }


    private static IllegalStateException malformedBound(String bound)
    {
        return new IllegalStateException(
                "IsoDateBounds rendered a bound outside yyyy-MM-ddTHH:mm:ss: '" + bound + "'");
    }


    /**
     * The earliest ({@code high == false}) or latest instant the cell could denote, rendered at the
     * value's own precision but never coarser than a day, or {@code null} when it cannot be
     * positioned. Backs the {@code earliest_possible} / {@code latest_possible} builtins.
     */
    public static @Nullable String bound(@Nullable String value, boolean high)
    {
        String core = IsoDateBounds.core(value);
        return clip(high ? IsoDateBounds.upper(value) : IsoDateBounds.lower(value),
                precisionOf(value, core));
    }

    /**
     * One operand of {@link #fires(Side, Side, int, boolean, boolean)}, read once (runbook W2 fold,
     * R5 A-LOW-2): its core and whether that core is a readable complete date — the fast path's
     * test, so the readability conjuncts of Fix #229 are taken here — and its hull bounds and
     * precision tier. The bounds are read at construction when the operand is not a complete date
     * (the hull branch needs them then) or when {@code preRead} asks for them (a membership set's
     * member, compared with many probes: {@code Primitives.TemporalMembers}); a complete date read
     * once for one comparison reads them only if the other side sends it down the hull branch,
     * exactly as the string comparison always did. Immutable, so a set's pre-read members are
     * shared across rows and threads.
     *
     * <p>
     * The precision both hulls are clipped to is the finer of the two operands' own tiers, floored
     * at a whole day. Flooring is what makes a day-precision operand a <b>point</b> — without it
     * {@code 2026-01-17 >= 2026-01} would compare {@code …T00:00:00} against {@code …T23:59:59} and
     * answer for the wrong reason.
     * </p>
     */
    static final class Side
    {

        private final String text;

        private final @Nullable String core;

        private final boolean complete;

        private final boolean read;

        private final @Nullable String lower;

        private final @Nullable String upper;

        private final int precision;

        /**
         * EB1: an hour-precision value with a sub-hour offset — its hull is exactly one hour of its
         * own tier, which the clip at the minute tier cannot express as a point (J-a fold 2).
         */
        private final boolean unitHull;

        /**
         * @param aText
         *            the operand's string form
         * @param aPreRead
         *            read the bounds and the precision now, whatever the operand's shape
         */
        Side(String aText, boolean aPreRead)
        {
            this(aText, aPreRead, false);
        }


        /**
         * An operand read in full whatever its shape, both bounds from one
         * {@link IsoDateBounds#hullOf} pass (one core computation instead of one per bound; the two
         * agree, {@code IsoDateBoundsTest}) — for a caller that needs the bounds anyway.
         */
        static Side readOnce(String aText)
        {
            return new Side(aText, true, true);
        }


        private Side(String aText, boolean aPreRead, boolean aOneHull)
        {
            text = aText;
            core = IsoDateBounds.core(aText);
            // EB1 (J-a fold, R1 HIGH): an hour-precision value with a sub-hour offset has a
            // complete-looking core (2003-12-15T08+05:30 -> 2003-12-15T02:30) but denotes the
            // whole local hour; it is sixty candidates at minute precision, not a point, so it
            // takes the hull path. The shape test is IsoDateBounds' own, never a copy.
            // J-a fold 3 (LOW, perf): asked only of a readable core — the only place the shape
            // can apply: a scalar with an unreadable core has no hull (halfBound / hullOf refuse
            // it before the shape test) and no fast path, and an interval is never the shape
            if (core != null && IsoDateBounds.isReadableCore(core))
            {
                unitHull = IsoDateBounds.subHourOffsetAt(aText.trim()) >= 0;
                complete = !unitHull && CalendarDates.isCompleteDate(core);
            }
            else
            {
                unitHull = false;
                complete = false;
            }
            read = aPreRead || !complete;
            if (read && aOneHull)
            {
                IsoDateBounds.Hull hull = IsoDateBounds.hullOf(aText);
                lower = hull == null ? null : hull.lower();
                upper = hull == null ? null : hull.upper();
            }
            else
            {
                lower = read ? IsoDateBounds.lower(aText) : null;
                upper = read ? IsoDateBounds.upper(aText) : null;
            }
            precision = read ? precisionOf(aText, core) : 0;
        }


        private @Nullable String lower()
        {
            return read ? lower : IsoDateBounds.lower(text);
        }


        private @Nullable String upper()
        {
            return read ? upper : IsoDateBounds.upper(text);
        }


        private int precision()
        {
            return read ? precision : precisionOf(text, core);
        }
    }


    /**
     * HS-3 ({@code PLAN-corej-sdtm-big-hotspots}): one {@code date_*} comparison call's memo of the
     * operands it has read — direct-mapped, {@value #SLOTS} slots, a slot answering only for the
     * exact text ({@link String#equals}, never the hash alone). A {@link Side} is a pure function
     * of its text (every field final, derived by static methods of {@link IsoDateBounds} /
     * {@link CalendarDates}), so the memo returns the {@code Side} the unmemoised read would build
     * and the verdicts cannot move ({@code IsoDateComparisonMemoTest}). In a merged view an LB
     * row's SE partners are consecutive, so the left text repeats k times in a row and the right
     * cycles through the subject's k values.
     *
     * <p>
     * ⛔ <b>Per call, never shared:</b> {@code Primitives.dateComparison} creates two (left, right)
     * for one call and drops them with it — never stored in a compiled plan, which the datasets
     * validated in parallel on virtual threads share. Not thread-safe, on purpose.
     * </p>
     *
     * <p>
     * The build and lookup counters measure the hit rate (HS-T9): per memo, and as process-wide
     * totals a call adds once when it is done ({@link IsoDateComparison#recordMemo}).
     * </p>
     */
    static final class SideMemo
    {

        /** The slot count, a power of two. */
        static final int SLOTS = 64;

        private final @Nullable String[] texts = new String[SLOTS];

        private final @Nullable Side[] sides = new Side[SLOTS];

        private int builds;

        private int lookups;

        /**
         * The operand read for a text: the slot's {@link Side} when the slot holds exactly this
         * text, else a fresh read that takes the slot over.
         *
         * @param aText
         *            the operand's string form
         * @return its {@link Side}, read as {@link #fires(String, String, int, boolean, boolean)}
         *         reads it
         */
        Side side(String aText)
        {
            lookups++;
            int h = aText.hashCode();
            int slot = (h ^ (h >>> 16)) & (SLOTS - 1);
            Side cached = sides[slot];
            if (cached != null && aText.equals(texts[slot]))
            {
                return cached;
            }
            builds++;
            Side read = new Side(aText, false);
            texts[slot] = aText;
            sides[slot] = read;
            return read;
        }


        /** The {@link Side}s this memo has built. */
        int builds()
        {
            return builds;
        }


        /** The texts this memo has been asked for. */
        int lookups()
        {
            return lookups;
        }
    }

    /**
     * The {@link Side} builds of every recorded {@link SideMemo} — process-wide since class load,
     * never reset: a measurement takes the delta around its run (HS-T9's hit rate).
     */
    private static final LongAdder MEMO_BUILDS = new LongAdder();

    /** The lookups of every recorded {@link SideMemo}, process-wide since class load. */
    private static final LongAdder MEMO_LOOKUPS = new LongAdder();

    /**
     * Adds a memo's counts to the process-wide totals — once, when its call is done. The totals are
     * the only shared state of the memo machinery; the memo itself never leaves its call.
     *
     * @param aMemo
     *            the finished call's memo
     */
    static void recordMemo(SideMemo aMemo)
    {
        MEMO_BUILDS.add(aMemo.builds());
        MEMO_LOOKUPS.add(aMemo.lookups());
    }


    /** The {@link Side} builds of every recorded memo since class load (HS-T9; take a delta). */
    static long memoBuilds()
    {
        return MEMO_BUILDS.sum();
    }


    /** The lookups of every recorded memo since class load (take a delta). */
    static long memoLookups()
    {
        return MEMO_LOOKUPS.sum();
    }


    /**
     * The operand's own precision tier, floored at a day and capped at a second.
     *
     * <p>
     * &#9873; <b>An interval of uncertainty gets its precision from its halves</b> (Fix #212, D4).
     * {@link ScalarSemantics#detectIsoPrecision} buckets purely on <b>length</b>, so
     * {@code 2003-12/2003-12} — 15 characters — used to read as tier 13 and clip a month-precision
     * interval's hull to the <i>hour</i>. The halves say month, and the <b>coarser</b> of the two
     * is the safe reading (CDISC-SEND-0070 requires them equal, and does not always hold). &#9873;
     * <b>A duration half contributes no tier</b> ({@code PLAN-iso-duration-interval-bounds} DI-3):
     * the computed component is known to the date half's precision, so
     * {@code 2003-12-15T10:00/PT2H} is minute-tier. Read as text, {@code PT2H} would be the length
     * bucket's year, floored at the day — and the clip would make the interval a point on 15
     * December ({@code == 2003-12-15} true, {@code latest_possible} {@code 2003-12-15}).
     * </p>
     *
     * <p>
     * &#9873; <b>A masked value's precision is its finest present component</b>
     * ({@code PLAN-iso-masked-date-bounds} MB4, {@link IsoDateBounds#maskedPrecision}): the same
     * length bucket would read {@code 2003-12-15T-:15} (15 characters) as the hour and clip away
     * the known minute. Every SDTM masked date gets the same tier either way once floored at a day.
     * </p>
     */
    private static int precisionOf(@Nullable String text, @Nullable String core)
    {
        if (core == null || text == null)
        {
            return DAY_PRECISION;
        }
        // the RAW halves, each normalised by halfPrecision as IsoDateBounds bounds it (T2 fold L1):
        // the whole value's core normalises only its LAST offset, so an end half like
        // 2003-12-15T10+05:30 lost the minute an hour-and-a-half-hour offset is known to (EB1) and
        // read as the hour — in the duration branches and, the same root, the date/date one
        String @Nullable [] halves = IsoDateBounds.intervalHalves(text);
        int tier;
        if (halves == null)
        {
            tier = tierOf(text, core);
        }
        else if (IsoDateBounds.isDurationHalf(halves[0]))
        {
            tier = halfPrecision(halves[1]); // DI-3: duration/end is the end's tier
        }
        else if (IsoDateBounds.isDurationHalf(halves[1]))
        {
            tier = halfPrecision(halves[0]); // DI-3: start/duration is the start's tier
        }
        else
        {
            tier = Math.min(halfPrecision(halves[0]), halfPrecision(halves[1]));
        }
        return Math.min(MAX_PRECISION, Math.max(DAY_PRECISION, tier));
    }


    /**
     * One half's tier, normalised the same way {@link IsoDateBounds} normalises it before bounding
     * — otherwise an offset carried on one side only is read as extra precision.
     */
    private static int halfPrecision(String half)
    {
        String core = IsoDateBounds.core(half);
        return core == null ? DAY_PRECISION : tierOf(half, core);
    }


    /** A scalar's tier: a masked value's finest present component (MB4), else its length bucket. */
    private static int tierOf(String text, String core)
    {
        // a masked core without a time designator floors at a day under either reading (MB4)
        int masked = core.indexOf('T') > 0 ? IsoDateBounds.maskedPrecision(text.trim(), core) : -1;
        return masked >= 0 ? masked : ScalarSemantics.detectIsoPrecision(core);
    }


    private static @Nullable String clip(@Nullable String bound, int precision)
    {
        if (bound == null)
        {
            return null;
        }
        return bound.length() > precision ? bound.substring(0, precision) : bound;
    }


    /** {@code A != B} — the two candidate sets cannot overlap. */
    private static boolean disjoint(String loA, String hiA, String loB, String hiB)
    {
        return hiA.compareTo(loB) < 0 || loA.compareTo(hiB) > 0;
    }


    /** {@code A == B} — both operands are single candidates, and the same one. */
    private static boolean samePoint(String loA, String hiA, String loB, String hiB)
    {
        return loA.equals(hiA) && loB.equals(hiB) && loA.equals(loB);
    }

}
