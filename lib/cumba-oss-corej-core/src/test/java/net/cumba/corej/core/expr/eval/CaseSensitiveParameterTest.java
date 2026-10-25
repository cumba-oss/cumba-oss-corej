package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-corej-case-insensitive-compare}: CI-Q2 (a) — {@code equalsIgnoreCase} folds as
 * {@code upper()} does; CI-Q5 (a) / CI-Q6 (a) / CI-Q9 (a) — {@code case_sensitive=false} on
 * {@code contains}, {@code starts_with}, {@code ends_with}, {@code contains_any} and
 * {@code contains_all}, the answer {@code f(upper(x), upper(v))} gives, without a folded copy.
 */
class CaseSensitiveParameterTest
{

    private static BitSet eval(String expression, IDataTable t)
    {
        return eval(expression, t, Map.of());
    }


    private static BitSet eval(String expression, IDataTable t, Map<String, Object> variables)
    {
        return NativeExprEvaluator.evaluate(CheckExpressionParser.parse(expression),
                EvaluationContext.builder().table(t).variables(new LinkedHashMap<>(variables))
                        .build());
    }


    private static BitSet bits(int... rows)
    {
        BitSet bs = new BitSet();
        for (int r : rows)
        {
            bs.set(r);
        }
        return bs;
    }


    private static Rule load(String check) throws java.io.IOException
    {
        String body = "{\"Core\":{\"Id\":\"CI-1\"},\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}},"
                + "\"Bindings\":[{\"name\":\"$set\",\"expression\":\"[\\\"A\\\", \\\"B\\\"]\"},"
                + "{\"name\":\"$u\",\"expression\":\"upper($set)\"},"
                + "{\"name\":\"$b\",\"expression\":\"\\\"A\\\"\"}],"
                + "\"Check\":{\"expression\":\"" + check.replace("\"", "\\\"")
                + "\"},\"Outcome\":{\"Message\":\"m\"}}";
        return RulePackageLoader.loadFromString("{\"rules\":{\"CI-1\":" + body + "}}").getRules()
                .get("CI-1");
    }

    // ---------------------------------------------------------------- CI-Q2 (a)


    @Test
    @DisplayName("CI-Q2 (a): equalsIgnoreCase answers upper(a) == upper(b) on the 1:n and odd pairs")
    void equalsIgnoreCaseFoldsAsUpperDoes()
    {
        // rows: ß/SS (1:n — equalsIgnoreCase missed it), İ/i, Kelvin K/k, Ångström Å/å, Ohm Ω/ω,
        // ϴ/θ, ẞ/ß (each matched by String.equalsIgnoreCase, kept apart by upper()), an ASCII pair
        IDataTable t = MissingCellTables.of("AE")
                .str("X", "straße", "İ", "K", "Å", "Ω", "ϴ", "ẞ", "mild")
                .str("Y", "STRASSE", "i", "k", "å", "ω", "θ", "ß", "MILD").build();
        assertEquals(bits(0, 7), eval("equalsIgnoreCase(X, Y)", t));
        assertEquals(bits(1, 2, 3, 4, 5, 6), eval("not equalsIgnoreCase(X, Y)", t));
        assertEquals(bits(0, 7), eval("equalsIgnoreCase(X, Y) == true", t), "the registry arm");
        assertEquals(eval("upper(X) == upper(Y)", t), eval("equalsIgnoreCase(X, Y)", t),
                "one fold for both spellings");
    }

    // ---------------------------------------------------------------- CI-Q6 (a)

    private static final IDataTable SUBJECTS = MissingCellTables
            .of("AE").str("X", "Unscheduled visit", "UNSCHEDULED", "unsched", "Fuß", "ﬁle",
                    "İstanbul", "Kelvin", "", MissingValue.MIS, MissingValue.MIS_A, "visit")
            .build();

    @Test
    @DisplayName("CI-Q6: case_sensitive=false is f(upper(x), upper(v)) for each comparing function")
    void caseSensitiveFalseIsTheFoldOnBothSides()
    {
        String[][] pairs =
        {
                {
                        "contains(X, \"UNSCHED\"", "contains(upper(X), upper(\"UNSCHED\")"
                },
                {
                        "contains(X, \"sched\"", "contains(upper(X), upper(\"sched\")"
                },
                {
                        "contains(X, \"FI\"", "contains(upper(X), upper(\"FI\")"
                },
                {
                        "contains(X, \"\"", "contains(upper(X), upper(\"\")"
                },
                {
                        "starts_with(X, \"unsch\"", "starts_with(upper(X), upper(\"unsch\")"
                },
                {
                        "starts_with(X, \"I\"", "starts_with(upper(X), upper(\"I\")"
                },
                {
                        "ends_with(X, \"SS\"", "ends_with(upper(X), upper(\"SS\")"
                },
                {
                        "ends_with(X, \"VISIT\"", "ends_with(upper(X), upper(\"VISIT\")"
                },
                {
                        "ends_with(X, \"kelvin\"", "ends_with(upper(X), upper(\"kelvin\")"
                },
                {
                        "contains_any(X, [\"sched\", \"FI\"]",
                        "contains_any(upper(X), upper([\"sched\", \"FI\"])"
                },
                {
                        "contains_any(X, [\"zz\", \"ss\"]",
                        "contains_any(upper(X), upper([\"zz\", \"ss\"])"
                }
        };
        for (String[] pair : pairs)
        {
            String folded = pair[0] + ", case_sensitive=false)";
            BitSet expected = eval(pair[1] + ")", SUBJECTS);
            assertEquals(expected, eval(folded, SUBJECTS), folded);
            assertEquals(eval("not " + pair[1] + ")", SUBJECTS), eval("not " + folded, SUBJECTS),
                    "not " + folded);
            assertEquals(eval(pair[0] + ")", SUBJECTS),
                    eval(pair[0] + ", case_sensitive=true)", SUBJECTS),
                    "case_sensitive=true is the default");
        }
        // a few verdicts spelled out: the 1:n mapping, a missing subject never matches
        assertEquals(bits(3), eval("ends_with(X, \"ss\", case_sensitive=false)", SUBJECTS));
        assertEquals(bits(0, 1, 2),
                eval("contains(X, \"UNSCHED\", case_sensitive=false)", SUBJECTS));
        assertEquals(bits(1), eval("contains(X, \"UNSCHED\")", SUBJECTS),
                "the control: as written, only the upper-case row");
    }


    @Test
    @DisplayName("CI-Q9 (a): contains_all(…, case_sensitive=false) folds both member sets")
    void containsAllFoldsBothSides() throws Exception
    {
        IDataTable t = MissingCellTables.of("AE").str("X", "Mild", "severe", "Mild", "severe")
                .str("Y", "a,b", "a,c", "\u00DF", "B").build();
        Map<String, Object> v = Map.of("$s", List.of("MILD", MissingValue.MIS), "$r",
                List.of("mild"));
        // a column source, a list-literal required operand
        assertEquals(bits(), eval("contains_all(X, [\"MILD\"])", t), "the control: as written");
        assertEquals(bits(0, 1, 2, 3),
                eval("contains_all(X, [\"MILD\", \"Severe\"]," + " case_sensitive=false)", t));
        assertEquals(bits(), eval("not contains_all(X, [\"MILD\"], case_sensitive=false)", t));
        // a $ source, a $ required operand; a missing member is satisfied only by itself
        assertEquals(bits(0, 1, 2, 3), eval("contains_all($s, $r, case_sensitive=false)", t, v));
        assertEquals(bits(), eval("contains_all($s, $r)", t, v));
        assertEquals(bits(),
                eval("contains_all($s, [\"mild\", \".\"], case_sensitive=false)", t, v),
                "a present \".\" is no missing member");
        // per-row tokens: each token folded on its lookup — as splitting the folded text
        assertEquals(eval("contains_all([\"A\", \"B\", \"SS\"], split_by(upper(Y), \",\"))", t),
                eval("contains_all([\"A\", \"B\", \"SS\"], split_by(Y, \",\"),"
                        + " case_sensitive=false)", t));
        assertEquals(bits(0, 2, 3), eval("contains_all([\"A\", \"B\", \"SS\"], split_by(Y, \",\"),"
                + " case_sensitive=false)", t));
        assertEquals(bits(3), eval("contains_all([\"A\", \"B\", \"SS\"], split_by(Y, \",\"))", t));
        // the level and type gates hold the flag as they hold every per-call flag
        assertNotNull(load("contains_all($set, [\"A\"], case_sensitive=empty(Y))").getLoadError());
        assertNull(load("contains_all($set, [\"A\"], case_sensitive=false)").getLoadError());
    }


    @Test
    @DisplayName("CI-Q6: the collection arm, a missing element, a $ flag, a per-row flag, a wrong type")
    void theFlagsEdges() throws Exception
    {
        IDataTable one = MissingCellTables.of("AE").str("X", "a").build();
        Map<String, Object> v = Map.of("$l", List.of("MILD", MissingValue.MIS), "$no", false);
        assertEquals(bits(0), eval("contains($l, \"mild\", case_sensitive=false)", one, v),
                "a collection subject: element equality under the fold");
        assertEquals(bits(), eval("contains($l, \"mild\")", one, v));
        assertEquals(bits(), eval("contains($l, \".\", case_sensitive=false)", one, v),
                "a missing element never matches");
        assertEquals(bits(0, 1, 2),
                eval("contains(X, \"unsched\", case_sensitive=$no)", SUBJECTS, v),
                "a dataset-level $ flag");
        assertEquals(bits(0, 1, 2),
                eval("contains(X, \"unsched\", case_sensitive=(1 == 2))", SUBJECTS),
                "a condition written in place");
        assertThrows(RuntimeException.class,
                () -> eval("contains(X, \"a\", case_sensitive=1)", SUBJECTS), "a number");
        Rule perRow = load("contains(X, \"A\", case_sensitive=empty(Y))");
        assertNotNull(perRow.getLoadError(), "a per-row flag has no row to be read at");
        Rule typed = load("starts_with(X, \"A\", case_sensitive=\"no\")");
        assertNotNull(typed.getLoadError(), "a string flag");
        assertNull(load("contains_any(X, $set, case_sensitive=false)").getLoadError());
        assertNull(load("ends_with(X, \"A\", case_sensitive=false)").getLoadError());
    }
}
