package net.cumba.corej.core.model;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * EC-87 — the admitted spellings of the {@code relation=} kwarg on
 * {@code has_next_corresponding_record} / {@code does_not_have_next_corresponding_record}, shared
 * by every surface that reads it ({@code ExprCompiler}, {@code RulePackageLoader}'s inline
 * validator) so the surfaces cannot drift apart.
 *
 * <p>
 * The relation is applied <b>in disjunction with</b> the shipped {@code KeyPart}-identity
 * correspondence, never instead of it: {@code "=="} is identical to omitting the kwarg, and
 * {@code "<="} / {@code ">="} only <em>widen</em> what corresponds. {@code "<"} / {@code ">"} are
 * deliberately not admitted — under the disjunction they would be behaviourally identical to
 * {@code "<="} / {@code ">="} — and {@code "!="} inverts the operator's own meaning (drop the
 * leading {@code not} instead). An unrecognised spelling is a LOAD error on the inline surface,
 * never a silent fallback to identity.
 * </p>
 *
 * <p>
 * <b>{@code "same_or_next_day"} is spelled as a word</b> because it is no operator: identity, or
 * the next start falls on the end's calendar day or the day after, decided on the two ISO 8601 date
 * hulls (EL4 of {@code PLAN-engine-limits-unowned}, owner EL-Q2 (a); D71). A pair the hulls leave
 * open corresponds; a certain overlap or a certain gap of two or more calendar days does not. It
 * compares character dates only: a numeric pair is the rule's ERROR, and the {@code duration(…)}
 * marker beside it is a load error (a duration has no calendar day).
 * </p>
 */
public enum NextRecordRelation
{

    /** The default — {@code KeyPart} identity only; identical to omitting the kwarg. */
    IDENTITY("==", 0),
    /** Identity, or the current cell is strictly earlier/less than the next record's cell. */
    AT_MOST("<=", -1),
    /** Identity, or the current cell is strictly later/greater than the next record's cell. */
    AT_LEAST(">=", 1),
    /**
     * Identity, or the next record's date starts on the current date's calendar day or the day
     * after — no certain overlap, no certain gap of two or more days (EL4).
     */
    SAME_OR_NEXT_DAY("same_or_next_day", 0);

    /** The Check operators (both Q1 twins) that consume {@code relation=}. */
    public static final Set<String> OPERATORS = Set.of("does_not_have_next_corresponding_record",
            "has_next_corresponding_record");

    /**
     * The load error of {@code relation="same_or_next_day"} beside the {@code duration(…)} marker,
     * shared by the loader's inline validator and the compiler's backstop.
     */
    public static final String DAY_WINDOW_DURATION_REFUSAL = "relation=\"same_or_next_day\""
            + " compares dates; a duration has no calendar day — drop duration(…) or use \"<=\""
            + " / \">=\"";

    /** The admitted spellings, in declaration order — for error messages. */
    public static final List<String> SPELLINGS = Arrays.stream(values())
            .map(NextRecordRelation::spelling).toList();

    private final String spelling;

    private final int direction;

    NextRecordRelation(String aSpelling, int aDirection)
    {
        spelling = aSpelling;
        direction = aDirection;
    }


    /**
     * The kwarg spelling ({@code "=="}, {@code "<="}, {@code ">="}, {@code "same_or_next_day"}).
     */
    public String spelling()
    {
        return spelling;
    }


    /**
     * The {@code Primitives.compareCells} direction of the comparison arm: {@code -1} = less,
     * {@code 1} = greater, {@code 0} for {@link #IDENTITY} (which has no comparison arm) and for
     * {@link #SAME_OR_NEXT_DAY} (whose arm is the day window, {@link #dayWindow()}).
     */
    public int direction()
    {
        return direction;
    }


    /**
     * Whether this is {@link #SAME_OR_NEXT_DAY}: the arm is the calendar-day window, not an order.
     */
    public boolean dayWindow()
    {
        return this == SAME_OR_NEXT_DAY;
    }


    /** The relation for a spelling, or {@code null} when the spelling is not admitted. */
    public static @Nullable NextRecordRelation fromSpelling(@Nullable String aSpelling)
    {
        for (NextRecordRelation r : values())
        {
            if (r.spelling.equals(aSpelling))
            {
                return r;
            }
        }
        return null;
    }
}
