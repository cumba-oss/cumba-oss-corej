package net.cumba.corej.core.expr;

import java.util.List;
import java.util.Map;

import net.cumba.corej.core.expr.ast.Expr;
import org.jspecify.annotations.Nullable;

/**
 * The register of the rule language's retired spellings ({@code PLAN-language-retirements} section
 * 3.4, owner rulings 2026-10-24): a retired function name or parameter spelling is never an alias —
 * it is the rule's load error, raised per rule by the loader's seam pass on the RAW expression (a
 * Check level, a binding, a {@code Match_Datasets} Filter), whose message is the full hint written
 * here, printed verbatim.
 *
 * <p>
 * One hint per name, because the replacement differs in kind: a rename with the same semantics
 * ({@code upcase} is {@code upper}), a negation ({@code ds_not_exists(X)} is
 * {@code not ds_exists(X)}), a negation with a list caveat (an element-wise predicate), and a form
 * with <b>no</b> same-meaning replacement, whose hint names the difference instead of claiming a
 * rename (the two "false negations" {@code is_not_prefix_of} and {@code has_(not_)equal_length},
 * and the numeric reading of the regex near-duplicates), and a negation whose default moved
 * ({@code invalid_duration} defaulted to {@code negative=true}, {@code is_valid_duration} to
 * {@code false}). Each "same meaning" claim is a measured one
 * ({@code RetiredSpellingDifferentialTest}, run on the engine before the removal).
 * </p>
 */
public final class RetiredSpellings
{

    private static final String SAME = " (same meaning)";

    private static final String NO_REPLACEMENT = "there is no same-meaning replacement — ";

    private static final String NUMERIC = " — on a numeric x it read the number's text,"
            + " while =~ refuses a numeric column";

    private static final String CONTAINS_ALL_KEYS = "keys= on contains_all is retired — write"
            + " the values as the required operand or required=[…]" + SAME;

    private static final String SHARES_KEYS = "keys= on shares_elements_with is retired — write"
            + " the values as its value list: shares_elements_with(x, [\"A\", …])" + SAME;

    private static final String INCONSISTENT_POSITIONAL_KEY = "the positional key of"
            + " is_inconsistent_across_dataset is retired — write"
            + " is_inconsistent_across_dataset(N, keys=[K])" + SAME;

    private static final String UNIQUE_RELATIONSHIP_POSITIONAL_VALUE = "the positional value of"
            + " is_unique_relationship is retired — write is_unique_relationship(X, keys=[Y])"
            + SAME;

    private static final String MIN_COUNT = "min_count= on present_on_multiple_rows_within is"
            + " retired with no replacement — the function fires on more than one occurrence;"
            + " remove the argument";

    /** Retired function name to its full hint (the text after {@code retired function 'X': }). */
    private static final Map<String, String> FUNCTIONS = Map.ofEntries(
            renamed("var_is_null", "var_is_empty"), renamed("lowcase", "lower"),
            renamed("upcase", "upper"), renamed("length", "len"), renamed("size", "count"),
            renamed("is_incomplete_date", "is_partial_date"),
            Map.entry("is_unique_value", "write is_unique_set([X])" + SAME),
            useNot("not_contains_all", "contains_all"),
            useNot("shares_no_elements_with", "shares_elements_with"),
            useNot("is_not_ordered_subset_of", "is_ordered_subset_of"),
            Map.entry("is_not_unique_relationship",
                    "write not is_unique_relationship(X, keys=[Y])" + SAME),
            useNot("is_not_unique_set", "is_unique_set"),
            Map.entry("is_not_unique_value", "write not is_unique_set([X])" + SAME),
            useNot("ds_not_exists", "ds_exists"),
            Map.entry("var_not_exists", "write not var_exists(\u2026) (same meaning for a name"
                    + " written in place) \u2014 over a computed or ${\u2026} name it left a row"
                    + " whose name is missing unset, while not var_exists(\u2026) fires on it;"
                    + " guard the name (not empty(X) and \u2026) for that reading"),
            useNot("does_not_contain", "contains"), useNot("non_empty", "empty"),
            useNot("present", "empty"), useNot("is_present", "empty"),
            useNotOverAList("is_not_integer", "is_integer"),
            useNotOverAList("is_not_complete_date_part", "is_complete_date_part"),
            Map.entry("is_not_prefix_of", NO_REPLACEMENT
                    + "it answered false on a missing list both ways, while not is_prefix_of(a, b)"
                    + " fires on one; write the missing case explicitly"),
            lengthComparison("has_equal_length", "=="),
            lengthComparison("has_not_equal_length", "!="),
            Map.entry("imatches", "write x =~ /(?i)re/ (same meaning for a character x)" + NUMERIC),
            affixMatch("prefix_matches", "prefix"), affixMatch("suffix_matches", "suffix"),
            Map.entry("has_different_values", "write not has_same_values(…)"),
            Map.entry("invalid_date",
                    "write not is_valid_date(x) (same meaning; a missing value"
                            + " is not a valid date); over a list, not all(is_valid_date(L))"),
            Map.entry("invalid_duration", "write not is_valid_duration(x, negative=B)" + SAME
                    + " — invalid_duration defaulted to negative=true, is_valid_duration defaults"
                    + " to negative=false; write negative= explicitly; over a list,"
                    + " not all(is_valid_duration(L, negative=B))"));

    private RetiredSpellings()
    {
    }


    private static Map.Entry<String, String> renamed(String name, String replacement)
    {
        return Map.entry(name,
                "renamed to " + replacement + " (same semantics) — write " + replacement + "(…)");
    }


    private static Map.Entry<String, String> useNot(String name, String positive)
    {
        return Map.entry(name, "write not " + positive + "(…)" + SAME);
    }


    /** An element-wise predicate's negative twin: over a list, the negation moves outside. */
    private static Map.Entry<String, String> useNotOverAList(String name, String positive)
    {
        return Map.entry(name, "write not " + positive + "(x)" + SAME + "; over a list, not all("
                + positive + "(L))");
    }


    private static Map.Entry<String, String> lengthComparison(String name, String operator)
    {
        return Map.entry(name,
                NO_REPLACEMENT + "it read a missing value, and a missing, non-numeric or"
                        + " non-integral length, as 0, while len(x) " + operator + " n compares the"
                        + " numbers themselves; write len(x) " + operator + " n and those cases"
                        + " explicitly");
    }


    private static Map.Entry<String, String> affixMatch(String name, String affix)
    {
        return Map.entry(name, "write " + affix + "(x, n) =~ /^(?:re)$/" + SAME
                + "; without n, x =~ /^(?:re)$/ (the same for a character x)" + NUMERIC);
    }


    /**
     * The retired function names with their hints, read-only — the loader's refusal, the language
     * surface ({@code RuleLanguage}'s {@code retired:} section) and the compiler's direct-caller
     * message read the one register.
     *
     * @return the register (unmodifiable)
     */
    public static Map<String, String> functions()
    {
        // Map.copyOf hands back the unmodifiable register itself (no copy is made of an
        // immutable map), in the form SpotBugs reads as unmodifiable (MS_EXPOSE_REP)
        return Map.copyOf(FUNCTIONS);
    }


    /**
     * The load error of a call to a retired function name, or {@code null} for every other name.
     *
     * @param name
     *            the called name
     * @return {@code retired function 'name': <hint>}, or {@code null}
     */
    public static @Nullable String functionRefusal(String name)
    {
        String hint = FUNCTIONS.get(name);
        return hint == null ? null : "retired function '" + name + "': " + hint;
    }


    /**
     * The retired parameter spellings, each as the call it refuses and the hint — for the language
     * surface ({@code retired-parameters:}). The refusal itself is {@link #parameterRefusal}.
     *
     * @return {@code reader slot -> hint} lines, in a fixed order
     */
    public static List<String> parameterLines()
    {
        return List.of("contains_all keys= -> " + CONTAINS_ALL_KEYS,
                "is_inconsistent_across_dataset positional key -> " + INCONSISTENT_POSITIONAL_KEY,
                "is_unique_relationship positional value -> "
                        + UNIQUE_RELATIONSHIP_POSITIONAL_VALUE,
                "present_on_multiple_rows_within min_count= -> " + MIN_COUNT,
                "shares_elements_with keys= -> " + SHARES_KEYS);
    }


    /**
     * The load error of a call spelling a retired PARAMETER form, or {@code null}: {@code keys=} on
     * {@code contains_all} / {@code shares_elements_with} (P1 / P2), a positional (or
     * {@code key=}-named) key of {@code is_inconsistent_across_dataset} (P3), a positional (or
     * {@code value=}-named) value of {@code is_unique_relationship} (P4), {@code min_count=} on
     * {@code present_on_multiple_rows_within} (X1). Read from the WRITTEN call — the descriptor no
     * longer declares any of them, so the binder alone would only say the parameter does not exist.
     * ({@code is_last_in_group}'s positional sort key, P5, is refused with its siblings' text by
     * {@code SortKeys.checkSingleKeyCall}.)
     *
     * @param call
     *            the authored call
     * @return the hint, or {@code null}
     */
    public static @Nullable String parameterRefusal(Expr.Call call)
    {
        return switch (call.name())
        {
        case "contains_all" -> call.kwargs().containsKey("keys") ? CONTAINS_ALL_KEYS : null;
        case "shares_elements_with" -> call.kwargs().containsKey("keys") ? SHARES_KEYS : null;
        case "is_inconsistent_across_dataset" -> call.args().size() > 1
                || call.kwargs().containsKey("key") ? INCONSISTENT_POSITIONAL_KEY : null;
        case "is_unique_relationship" -> call.args().size() > 1
                || call.kwargs().containsKey("value") ? UNIQUE_RELATIONSHIP_POSITIONAL_VALUE : null;
        case "present_on_multiple_rows_within" -> call.kwargs().containsKey("min_count") ? MIN_COUNT
                : null;
        default -> null;
        };
    }
}
