package net.cumba.corej.core.expr.eval;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The unknown-part tokens of a validation run's collected dates — one set per part, matched
 * case-insensitively ({@code PLAN-corej-engine-cdash-dates-scenarios} DS-Q1 (a), owner 2026-11-04).
 *
 * <p>
 * ⭐ <b>A house convention, documented as such.</b> CDASHIG 2.3 p. 23 item 9 leaves a partial date
 * to <i>"a consistent method or convention"</i>; {@code UN} / {@code UNK} appear in no CDASHIG
 * text. The defaults are therefore lenient — day {@code {UN, UNK}}, month {@code {UN, UNK}}, year
 * {@code {UNK, UNKN}} — and a run states its own sponsor convention through
 * {@code StudyValidationParams.collectedDateTokens} (the CLI's {@code --date-unknown-token}).
 * </p>
 *
 * <p>
 * ⛔ <b>A per-run fact, read at evaluation.</b> The compiled plans are memoised JVM-wide by their
 * expression ({@code NativeExprEvaluator.CACHE}), so the sets are never compiled into a plan and
 * never held in a static: the reader takes them from {@code run.ctx().getCollectedDateTokens()},
 * and every fresh {@code EvaluationContext} a run builds copies them (DS-D13).
 * </p>
 *
 * @param day
 *            the day tokens, upper case
 * @param month
 *            the month tokens, upper case
 * @param year
 *            the year tokens, upper case
 */
public record CollectedDateTokens(Set<String> day, Set<String> month, Set<String> year)
{

    /** The lenient defaults of DS-Q1 (a). */
    public static final CollectedDateTokens DEFAULT = new CollectedDateTokens(Set.of("UN", "UNK"),
            Set.of("UN", "UNK"), Set.of("UNK", "UNKN"));

    /** The parts a token belongs to, as the CLI and the parameters spell them. */
    public static final List<String> PARTS = List.of("day", "month", "year");

    /**
     * @param day
     *            the day tokens
     * @param month
     *            the month tokens
     * @param year
     *            the year tokens
     */
    public CollectedDateTokens
    {
        day = normalised("day", day);
        month = normalised("month", month);
        year = normalised("year", year);
    }


    /**
     * These tokens with one part's set replaced.
     *
     * @param part
     *            {@code day}, {@code month} or {@code year}
     * @param tokens
     *            the part's tokens
     * @return the new token sets
     * @throws IllegalArgumentException
     *             for another part name or an unusable token
     */
    public CollectedDateTokens with(String part, Set<String> tokens)
    {
        return switch (part.toLowerCase(Locale.ROOT))
        {
        case "day" -> new CollectedDateTokens(tokens, month, year);
        case "month" -> new CollectedDateTokens(day, tokens, year);
        case "year" -> new CollectedDateTokens(day, month, tokens);
        default -> throw new IllegalArgumentException(
                "unknown date part '" + part + "' — one of " + PARTS);
        };
    }


    /**
     * A part's tokens: upper case, and each a word the scanner can delimit — never blank, never
     * holding a separator of the collected format ({@code -}, a space, {@code :}). An empty set is
     * allowed: that part then has no unknown token.
     */
    private static Set<String> normalised(String part, Set<String> tokens)
    {
        Set<String> out = new LinkedHashSet<>();
        for (String t : tokens)
        {
            String token = t.strip();
            if (token.isEmpty() || token.indexOf('-') >= 0 || token.indexOf(' ') >= 0
                    || token.indexOf(':') >= 0)
            {
                throw new IllegalArgumentException("unusable " + part + " token '" + t
                        + "' — a token is a non-blank word without '-', ' ' or ':'");
            }
            out.add(token.toUpperCase(Locale.ROOT));
        }
        return Set.copyOf(out);
    }


    /**
     * Whether {@code s[from, to)} is one of {@code tokens}, case-insensitively, without allocating.
     */
    static boolean matches(Set<String> tokens, String s, int from, int to)
    {
        int len = to - from;
        for (String token : tokens)
        {
            if (token.length() == len && s.regionMatches(true, from, token, 0, len))
            {
                return true;
            }
        }
        return false;
    }

}
