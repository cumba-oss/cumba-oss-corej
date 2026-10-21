package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Unit NC (owner 2026-10-21: <i>"N3: a rule with no check is a load error, agree?"</i> — agreed; it
 * supersedes N3's <i>"They might be used in output variables"</i>): a rule that declares no Check —
 * neither {@code Check:} nor any {@code Check.<LEVEL>} severity level — fails to load, keyed like
 * the other Check errors ({@code [id] Check: …}), whatever its bindings hold. N3's single binding
 * path stays: the bindings beside a Check are compiled and judged by the same binding compile and
 * stage A as before.
 *
 * <p>
 * The Check beside the bindings ({@code AETERM == "x"}) reads none of them and is itself clean, so
 * every word of the load error beside it is the bindings'.
 * </p>
 */
class NoCheckIsALoadErrorTest
{

    /** A Check that reads no binding and draws no finding of its own. */
    private static final String NEUTRAL_CHECK = "AETERM == \"x\"";

    /**
     * Bindings each refused beside a Check, by different judges: the binding compile (no plan, no
     * native function, an unknown parameter), stage A (an arithmetic or comparison type, a forward
     * or cyclic reference, a string function over a number), and the loader's own seams.
     */
    private static final List<List<String>> REFUSED = List.of(
            List.of("$m", "is_sorted_by(AETERM, by=[asc(AESEQ)])"), List.of("$m", "not AETERM"),
            List.of("$m", "no_such_function(AETERM)"),
            List.of("$m",
                    "has_next_corresponding_record(AETERM, by=[asc(AESEQ)], group=[USUBJID])"),
            List.of("$m", "upper(AETERM) + 1"), List.of("$m", "len(AESEQ) > \"a\""),
            List.of("$m", "concat(AETERM, 1) == 2"), List.of("$a", "upper($b)", "$b", "AETERM"),
            List.of("$a", "$b", "$b", "$a"), List.of("$m", "contains_all(AETERM, \"A\")"));

    /** The shapes the same judges admit — the controls: they load beside a Check. */
    private static final List<List<String>> ADMITTED = List.of(List.of("$m", "upper(AETERM)"),
            List.of("$m", "AESEQ + 1"), List.of("$b", "AETERM", "$a", "upper($b)"),
            List.of("$m", "not is_sorted_by(AETERM, by=[asc(AESEQ)])"),
            List.of("$m", "len(AETERM) > 1"));

    /**
     * Loads one AE rule with {@code check} (or none), the reported variables and the bindings
     * (name, expression pairs) — the loader every bare-word and binding test here reads.
     */
    static Rule load(@Nullable String check, List<String> outputVariables, List<String> bindings)
    {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i + 1 < bindings.size(); i += 2)
        {
            b.append(b.isEmpty() ? "" : ",").append("{\"name\":\"").append(bindings.get(i))
                    .append("\",\"expression\":\"")
                    .append(SequenceFunctionTest.esc(bindings.get(i + 1))).append("\"}");
        }
        StringBuilder out = new StringBuilder();
        for (String v : outputVariables)
        {
            out.append(out.isEmpty() ? "" : ",").append('"').append(v).append('"');
        }
        String body = "{\"Core\":{\"Id\":\"R\"},\"Sensitivity\":\"Record\","
                + "\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}},\"Bindings\":[" + b + "],"
                + (check == null ? ""
                        : "\"Check\":{\"expression\":\"" + SequenceFunctionTest.esc(check) + "\"},")
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[" + out + "]}}";
        try
        {
            Rule r = RulePackageLoader.loadFromString("{\"rules\":{\"R\":" + body + "}}").getRules()
                    .get("R");
            assertNotNull(r);
            return r;
        }
        catch (java.io.IOException e)
        {
            throw new java.io.UncheckedIOException(e);
        }
    }


    private static String label(List<String> bindings)
    {
        return String.join(" ", bindings);
    }


    private static void assertNoCheckError(@Nullable String error, String label)
    {
        assertNotNull(error, label + " must not load without a Check");
        // the keyed refusal, beside whatever an earlier load pass filed on the same rule
        assertTrue(error.contains("[R] Check: the rule has no Check")
                && error.contains("a rule needs a Check"), label + " => " + error);
    }


    @Test
    @DisplayName("NC: a rule without a Check is a load error — with no bindings, admitted bindings or refused ones")
    void aRuleWithoutACheckIsALoadError()
    {
        assertNoCheckError(load(null, List.of("USUBJID"), List.of()).getLoadError(),
                "no Check, no bindings");
        List<List<String>> every = new ArrayList<>(ADMITTED);
        every.addAll(REFUSED);
        for (List<String> bindings : every)
        {
            assertNoCheckError(load(null, List.of("USUBJID"), bindings).getLoadError(),
                    label(bindings));
        }
    }


    @Test
    @DisplayName("NC controls: a plain Check and a Check level map load")
    void aCheckOrACheckLevelLoads() throws Exception
    {
        assertNull(load(NEUTRAL_CHECK, List.of("USUBJID"), List.of()).getLoadError());
        String levels = "{\"rules\":{\"R\":{\"Core\":{\"Id\":\"R\"},\"Sensitivity\":\"Record\","
                + "\"Severity\":\"Warning\",\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}},"
                + "\"Check\":{\"WARNING\":{\"expression\":\"AETERM == \\\"x\\\"\"}},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        Rule r = RulePackageLoader.loadFromString(levels).getRules().get("R");
        assertNotNull(r);
        assertNull(r.getLoadError());
    }


    @Test
    @DisplayName("N3 kept: every binding refused beside a Check is still refused; the admitted shapes load")
    void theBindingsBesideACheckAreStillJudged()
    {
        for (List<String> bindings : REFUSED)
        {
            String beside = load(NEUTRAL_CHECK, List.of("USUBJID"), bindings).getLoadError();
            assertNotNull(beside, label(bindings) + " must be refused beside a Check");
            assertTrue(!beside.contains("has no Check"), label(bindings) + " => " + beside);
        }
        for (List<String> bindings : ADMITTED)
        {
            assertNull(load(NEUTRAL_CHECK, List.of("USUBJID"), bindings).getLoadError(),
                    label(bindings) + " beside a Check");
        }
    }
}
