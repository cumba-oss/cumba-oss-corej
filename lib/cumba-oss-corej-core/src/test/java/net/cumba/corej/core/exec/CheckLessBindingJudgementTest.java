package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.Rule;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * N3 (owner 2026-10-21: <i>"yes they should. They might be used in output variables for
 * example"</i>): the bindings of a rule <b>without</b> a Check are compiled and judged exactly as
 * the bindings beside a Check — the same binding compile ({@code installCompiledBindings}) and the
 * same stage A, on one path. Before, a Check-less rule's bindings met neither, so
 * {@code $m: is_sorted_by(AETERM, by=[asc(AESEQ)])} and {@code $m: upper(AETERM) + 1} loaded
 * Check-less while each is a load error beside a Check.
 *
 * <p>
 * The Check beside the bindings ({@code AETERM == "x"}) reads none of them and is itself clean, so
 * every word of the load error beside it is the bindings' — which is what makes "the same message"
 * a comparison of the bindings' judgement alone.
 * </p>
 */
class CheckLessBindingJudgementTest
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

    /** The shapes the same judges admit — the controls: they load in both rules. */
    private static final List<List<String>> ADMITTED = List.of(List.of("$m", "upper(AETERM)"),
            List.of("$m", "AESEQ + 1"), List.of("$b", "AETERM", "$a", "upper($b)"),
            List.of("$m", "not is_sorted_by(AETERM, by=[asc(AESEQ)])"),
            List.of("$m", "len(AETERM) > 1"));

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


    @Test
    @DisplayName("N3 (a): every binding refused beside a Check is refused Check-less, with the same message")
    void everyRefusalBesideACheckRefusesCheckLessWithTheSameMessage()
    {
        List<String> diverging = new ArrayList<>();
        for (List<String> bindings : REFUSED)
        {
            String beside = load(NEUTRAL_CHECK, List.of("USUBJID"), bindings).getLoadError();
            assertNotNull(beside, label(bindings) + " must be refused beside a Check");
            String checkLess = load(null, List.of("USUBJID"), bindings).getLoadError();
            if (!beside.equals(checkLess))
            {
                diverging.add(label(bindings) + "\n    beside a Check: " + beside
                        + "\n    Check-less:     " + checkLess);
            }
        }
        assertEquals(List.of(), diverging);
    }


    @Test
    @DisplayName("N3 (a) controls: the admitted shapes load beside a Check and Check-less")
    void theAdmittedShapesLoadInBoth()
    {
        for (List<String> bindings : ADMITTED)
        {
            assertNull(load(NEUTRAL_CHECK, List.of("USUBJID"), bindings).getLoadError(),
                    label(bindings) + " beside a Check");
            assertNull(load(null, List.of("USUBJID"), bindings).getLoadError(),
                    label(bindings) + " Check-less");
        }
    }


    @Test
    @DisplayName("N3 (b): a Check-less rule installs the binding Output_Variables reads as a rule with a Check does")
    void aCheckLessRuleInstallsTheReportedBindingAsBesideACheck()
    {
        // $s reads the bare-column binding $c: the name-slot inlining, the canonicalisation and
        // the domain derivation all act on it, so an uninstalled binding differs in each
        List<String> bindings = List.of("$c", "AETERM", "$s", "upper($c)", "$n",
                "count(distinct(AETERM))");
        List<String> reported = List.of("USUBJID", "$s", "$n");
        Rule withCheck = load("$s == \"A\"", reported, bindings);
        Rule checkLess = load(null, reported, bindings);
        assertNull(withCheck.getLoadError());
        assertNull(checkLess.getLoadError());
        List<CompiledBinding> expected = withCheck.getCompiledBindings();
        List<CompiledBinding> actual = checkLess.getCompiledBindings();
        assertNotNull(expected);
        assertNotNull(actual);
        assertEquals(expected.size(), actual.size());
        for (int i = 0; i < expected.size(); i++)
        {
            CompiledBinding e = expected.get(i);
            CompiledBinding a = actual.get(i);
            assertEquals(e.name(), a.name());
            assertEquals(e.expression(), a.expression(), e.name() + " expression");
            assertNotNull(e.domain(), e.name() + " domain beside a Check");
            assertEquals(e.domain(), a.domain(), e.name() + " domain");
        }
        assertEquals(withCheck.staticBindingTypes(), checkLess.staticBindingTypes());
    }
}
