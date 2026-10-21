package net.cumba.corej.core.exec;

import static net.cumba.corej.core.NoCheckAssertions.NEUTRAL_CHECK;
import static net.cumba.corej.core.NoCheckAssertions.assertNoCheck;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * PACK I E2 (PI-C3), narrowed by {@code PLAN-set-operator-computed-operand}: the set operators'
 * fixed operands — the contains family's source and required operand, the ordered-subset family's
 * name and value — take a column, a {@code $}-binding, a list-valued {@code var_*} accessor <b>or
 * any other dataset-level expression written in place</b> (SO-C1 / SO-C2 / SO-C3), judged alike
 * bound and inline (D3 / D16). What stays a load error is ONE predicate
 * ({@code ExprCompiler.setSourceRefusal}) shared by the compiler and the armed stage-A kind
 * {@code COMPUTED_SET_OPERAND} — the <em>shape</em> refusals: a quoted name or a scalar literal as
 * a source / name / value, a number as the required operand, a non-list {@code keys=}, an accessor
 * source with {@code keys=} alone. A per-row operand is {@code ListOperandLevel}'s level refusal
 * and a scalar-typed one stage A's type refusal, each for both spellings
 * ({@code SetOperatorInlineOperandTest}). Until E2 a refused shape loaded silently and ERRORed at
 * run; until this plan the inline computed operand was refused with the advice to bind it.
 */
class ComputedSetOperandGateTest
{

    private static Rule load(String check) throws java.io.IOException
    {
        String body = "{\"Core\":{\"Id\":\"CSO-1\"},\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}},"
                + "\"Bindings\":[{\"name\":\"$x\",\"expression\":\"[\\\"A\\\", \\\"B\\\"]\"},"
                + "{\"name\":\"$y\",\"expression\":\"[\\\"A\\\"]\"},"
                + "{\"name\":\"$src\",\"expression\":\"upper(var_codelist_coded_values(\\\"LIBRARY\\\"))\"}],"
                + "\"Check\":{\"expression\":\"" + check.replace("\"", "\\\"")
                + "\"},\"Outcome\":{\"Message\":\"m\"}}";
        return RulePackageLoader.loadFromString("{\"rules\":{\"CSO-1\":" + body + "}}").getRules()
                .get("CSO-1");
    }


    @Test
    @DisplayName("a computed dataset-level operand is admitted in place; a per-row one is the level refusal")
    void aComputedOperandIsAdmittedAPerRowOneRefused() throws Exception
    {
        // PLAN-set-operator-computed-operand: the shapes E2 refused with "bind it first" load
        // and compile — the binding's expression written in place (SO-C1 / SO-C2 / SO-C3 a)
        for (String check : List.of("contains_all(upper($x), $y)",
                "not contains_all(upper(var_codelist_coded_values(\"LIBRARY\")), $y)",
                "not_contains_all(upper($x), $y)", "is_ordered_subset_of(upper($x), $y)",
                "is_ordered_subset_of($x, upper($y))", "is_not_ordered_subset_of(upper($x), $y)"))
        {
            Rule r = load(check);
            assertNull(r.getLoadError(), check + ": " + r.getLoadError());
            assertNotNull(r.getCheckExpr(), check + " must install a checkExpr");
        }
        // a per-row source stays a load error (SO-Q1 ⓐ), now the level refusal with its own
        // sentence (SO-C4), not the shape kind
        Rule r = load("not contains_all(split_by(AETERM, \";\"), $y)");
        assertNotNull(r.getLoadError(), "a per-row source must fail to load");
        assertTrue(r.getLoadError().contains("OPERATION_READS_CURSOR_BINDING"), r.getLoadError());
        assertTrue(r.getLoadError().contains("cannot read the per-row source operand"),
                r.getLoadError());
        assertFalse(r.getLoadError().contains("bind it first"), r.getLoadError());
        assertNull(r.getCheckExpr(), "must not install a checkExpr");
    }


    /**
     * Review L6: a list-valued accessor as the source with {@code keys=} instead of a second
     * operand is the shape the compiler's {@code args.size() >= 2} arm refuses — a load error too.
     */
    @Test
    @DisplayName("a list accessor source without a second operand (keys=) is a load error")
    void aListAccessorSourceWithKeysIsALoadError() throws Exception
    {
        Rule r = load("contains_all(var_codelist_coded_values(\"LIBRARY\"), keys=[\"A\"])");
        assertNotNull(r.getLoadError(), "must fail to load");
        assertTrue(r.getLoadError().contains("contains_all's source list"), r.getLoadError());
        assertTrue(r.getLoadError().contains("second operand"), r.getLoadError());
    }


    @Test
    @DisplayName("the supported shapes load and compile")
    void theSupportedShapesLoad() throws Exception
    {
        for (String check : List.of("not contains_all(var_codelist_coded_values(\"LIBRARY\"), $y)",
                "contains_all($x, $y)", "contains_all(AETERM, $y)",
                "contains_all(AETERM, keys=[\"A\"])",
                // CDISC-SEND-0049's shape: a per-row token producer as the REQUIRED side
                "not contains_all(var_codelist_coded_values(\"LIBRARY\"), split_by(value(), \";\"))",
                // review fold H1: the accessor-source arm, keyword-spelled, binds the same way
                "not_contains_all(source=var_codelist_coded_values(\"LIBRARY\"), required=$y)",
                // the bound route and its inline twin (SO-C1 / SO-C2)
                "contains_all($src, $y)",
                "contains_all(upper(var_codelist_coded_values(\"LIBRARY\")), $y)",
                "is_ordered_subset_of($x, $y)", "is_not_ordered_subset_of($x, [\"A\"])",
                // SO-C3 c: a list literal as the required operand, both branches
                "contains_all(AETERM, [\"A\", \"B\"])",
                "not_contains_all(source=AETERM, required=[\"A\"])",
                "contains_all(var_codelist_coded_values(\"LIBRARY\"), [\"A\"])",
                // PI-C3: the membership over a computed list compiles natively
                "upper(value()) in upper(var_codelist_coded_values(\"LIBRARY\"))"))
        {
            Rule r = load(check);
            assertNull(r.getLoadError(), check + ": " + r.getLoadError());
            assertNotNull(r.getCheckExpr(), check + " must install a checkExpr");
        }
    }

    // ------------------------------------------------------------------
    // PACK I review fold — H1: keyword, mixed and positional spellings are one call
    // ------------------------------------------------------------------


    /**
     * Two rows, AETERM distinct = {A, B}; the bindings are {@code $x = [A, B]}, {@code $y = [A]}.
     */
    private static int violations(String check) throws Exception
    {
        Rule r = load(check);
        assertNull(r.getLoadError(), check + ": " + r.getLoadError());
        assertNotNull(r.getCheckExpr(), check + " must install a checkExpr");
        IDataTable ae = MockTable.of().name("AE").col("USUBJID", "S1", "S2").col("AETERM", "A", "B")
                .build();
        RuleExecutionResult result = RuleRunnerCalls.execute(r, ae);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(),
                check + ": " + result.getStatusMessage());
        return result.getViolationCount();
    }


    /**
     * Review fold H1: the compile read {@code c.args()} positionally while the gate bound the
     * keywords, so {@code contains_all(source=AETERM, required=$y)} loaded clean with no
     * {@code checkExpr} (ERROR every run) and the mixed {@code contains_all(AETERM, required=$y)}
     * dropped {@code required=} (a wrong verdict). Now the compile normalises the call to its bound
     * positional form once, through the same binding stage A uses: the three spellings of all four
     * operators compile and give the SAME verdict on one fixture, {@code keys=} included.
     */
    @Test
    @DisplayName("keyword, mixed and positional spellings compile and give the same verdict")
    void everySpellingCompilesToTheSameVerdict() throws Exception
    {
        // contains family: {A, B} contains every member of [A] ⇒ contains_all fires (one
        // dataset-level finding: the rule declares no Sensitivity), the negation does not
        int containsAll = violations("contains_all(AETERM, $y)");
        assertEquals(1, containsAll, "the fixture's contains_all verdict fires");
        assertEquals(containsAll, violations("contains_all(source=AETERM, required=$y)"));
        assertEquals(containsAll, violations("contains_all(AETERM, required=$y)"));
        assertEquals(containsAll, violations("contains_all(AETERM, keys=[\"A\"])"));
        assertEquals(containsAll, violations("contains_all(source=AETERM, keys=[\"A\"])"));
        int notContainsAll = violations("not_contains_all(AETERM, $y)");
        assertEquals(0, notContainsAll, "the negated operator is the complement");
        assertEquals(notContainsAll, violations("not_contains_all(source=AETERM, required=$y)"));
        assertEquals(notContainsAll, violations("not_contains_all(AETERM, required=$y)"));
        assertEquals(notContainsAll, violations("not_contains_all(source=AETERM, keys=[\"A\"])"));
        // ordered-subset family: [A, B] is not an ordered subset of [A]
        int ordered = violations("is_ordered_subset_of($x, $y)");
        assertEquals(0, ordered, "the fixture's is_ordered_subset_of verdict flags no row");
        assertEquals(ordered, violations("is_ordered_subset_of(name=$x, value=$y)"));
        assertEquals(ordered, violations("is_ordered_subset_of($x, value=$y)"));
        int notOrdered = violations("is_not_ordered_subset_of($x, $y)");
        assertEquals(1, notOrdered, "the negated operator is the complement");
        assertEquals(notOrdered, violations("is_not_ordered_subset_of(name=$x, value=$y)"));
        assertEquals(notOrdered, violations("is_not_ordered_subset_of($x, value=$y)"));
    }

    // ------------------------------------------------------------------
    // PACK I review fold — M1: every shape the compile refuses is a load error
    // ------------------------------------------------------------------


    /**
     * Review fold M1: the predicate covered only the first-level operand kinds; a number as the
     * required operand, a quoted name as the source ({@code groupOperandName}) or a non-list
     * {@code keys=} were refused by the compile and loaded silently. The compile's operand
     * validations are the one classification the gate calls, so each is a load error naming what
     * was refused, and no {@code checkExpr} is installed. (A list literal, refused here until
     * {@code PLAN-set-operator-computed-operand}, is admitted — SO-C3 c.)
     */
    @Test
    @DisplayName("the deeper operand refusals of the compile are load errors too")
    void theDeeperCompileRefusalsAreLoadErrors() throws Exception
    {
        Map<String, String> refused = new LinkedHashMap<>();
        // a number is no list of values (a positional list literal is admitted since
        // PLAN-set-operator-computed-operand SO-C3 c — theSupportedShapesLoad)
        refused.put("contains_all(AETERM, 1)", "required operand must be a list of values, not 1");
        refused.put("contains_all(AETERM, keys=\"A\")", "keys= must be a list of values");
        // a quoted name is a string literal, never a column (W8 R1): refused as the source kind
        refused.put("contains_all(\"AETERM\", $y)", "source list must be a column");
        refused.put("not contains_all(\"AETERM\", split_by(AETERM, \";\"))", "not \"AETERM\"");
        // a quoted value is no list, and the bare word the W8 R1 hint used to advise is a column
        // (review r2 M2) — the advice is the list
        refused.put("is_ordered_subset_of($x, \"a\")",
                "value operand must be a list, not \"a\" — a quoted value is no list: write the"
                        + " list [\"a\"]");
        // review r2 M2: a column is no list — it resolved to nothing, a silent constant
        refused.put("is_not_ordered_subset_of(AETERM, $y)",
                "name operand must be a list, not the column AETERM");
        refused.put("is_ordered_subset_of($x, AETERM)",
                "value operand must be a list, not the column AETERM");
        // F14 (owner 2026-10-21): a bare word names a column and the required operand is a list;
        // a quoted value is no list either — both used to be read as value text
        refused.put("contains_all(AETERM, AEDECOD)",
                "required operand must be a list of values, not the column AEDECOD");
        refused.put("not_contains_all(source=$x, required=--TERM)",
                "required operand must be a list of values, not the column --TERM");
        refused.put("contains_all(AETERM, \"A\")",
                "required operand must be a list of values, not \"A\" — a quoted value is no list:"
                        + " write the list [\"A\"]");
        refused.put("not contains_all($x, required=\"A\")",
                "required operand must be a list of values, not \"A\"");
        for (Map.Entry<String, String> e : refused.entrySet())
        {
            Rule r = load(e.getKey());
            assertNotNull(r.getLoadError(), e.getKey() + " must fail to load");
            assertTrue(r.getLoadError().contains(e.getValue()),
                    e.getKey() + ": " + r.getLoadError());
            assertNull(r.getCheckExpr(), e.getKey() + " must not install a checkExpr");
        }
        // review fold L4 / SO-C3 a: the ordered-subset value operand is a $-binding or any
        // dataset-level expression — the computed one loads
        Rule r = load("is_ordered_subset_of($x, upper($y))");
        assertNull(r.getLoadError(), r.getLoadError());
    }

    // ------------------------------------------------------------------
    // r2fix N2: a binding beside a Check that reads none of it meets the same shape refusals
    // ------------------------------------------------------------------


    private static Rule loadWith(@Nullable String check, String binding) throws Exception
    {
        String body = "{\"Core\":{\"Id\":\"CSO-3\"},\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}},"
                + "\"Bindings\":[{\"name\":\"$v\",\"expression\":\"[\\\"A\\\"]\"},"
                + "{\"name\":\"$c\",\"expression\":\"AETERM\"},"
                + "{\"name\":\"$m\",\"expression\":\"" + binding.replace("\"", "\\\"") + "\"}],"
                + (check == null ? ""
                        : "\"Check\":{\"expression\":\"" + check.replace("\"", "\\\"") + "\"},")
                + "\"Outcome\":{\"Message\":\"m\"}}";
        return RulePackageLoader.loadFromString("{\"rules\":{\"CSO-3\":" + body + "}}").getRules()
                .get("CSO-3");
    }


    /**
     * r2fix N2: the set operators' shape refusals are the binding compile's, and a Check-less rule
     * compiles no binding (and runs no stage A) — so every one of them, the W8 R1 quoted name
     * included, loaded clean in a Check-less rule's binding while the same binding beside a Check
     * is a load error. Since N3 a Check-less rule's bindings take the same binding compile and the
     * same stage A as beside a Check (an earlier bare-column binding written in place, nested calls
     * walked). Red-first (N2): every Check-less row loaded. Since unit NC (owner 2026-10-21) a rule
     * without a Check is a load error of its own, so the binding is judged beside a Check that
     * reads none of it — the refusal is the one the Check reading it meets.
     */
    @Test
    @DisplayName("N2 a binding beside a Check that reads none of it meets the set operators' shape refusals")
    void aCheckLessBindingMeetsTheShapeRefusals() throws Exception
    {
        Map<String, String> refused = new LinkedHashMap<>();
        refused.put("is_not_ordered_subset_of($v, \"a\")", "a quoted value is no list");
        refused.put("not contains_all(\"AETERM\", $v)", "source list must be a column");
        refused.put("not contains_all(5, $v)", "source list must be a column");
        refused.put("not contains_all($v, 5)", "required operand must be a list of values, not 5");
        refused.put("not contains_all($v, keys=AETERM)", "keys= must be a list of values");
        refused.put("not contains_all(var_codelist_coded_values(\"LIBRARY\"), keys=[\"A\"])",
                "needs the required list as the second operand");
        refused.put("is_not_ordered_subset_of(AETERM, $v)", "not the column AETERM");
        refused.put("is_not_ordered_subset_of($c, $v)", "not the column AETERM");
        refused.put("not contains_all($v, AETERM)", "not the column AETERM");
        refused.put("not contains_all($v, \"Q\")", "a quoted value is no list");
        refused.put("not contains_all()", "has no source list operand");
        refused.put("not empty(AETERM) and not contains_all(\"AETERM\", $v)",
                "source list must be a column");
        for (Map.Entry<String, String> e : refused.entrySet())
        {
            Rule neutral = loadWith(NEUTRAL_CHECK, e.getKey());
            Rule beside = loadWith("$m", e.getKey());
            assertNotNull(beside.getLoadError(), e.getKey() + " beside a Check must fail to load");
            assertNotNull(neutral.getLoadError(), e.getKey() + " beside a neutral Check must fail");
            assertTrue(neutral.getLoadError().contains(e.getValue()),
                    e.getKey() + ": " + neutral.getLoadError());
            assertNoCheck(loadWith(null, e.getKey()).getLoadError());
        }
        // the controls: the shapes the compiler takes still load beside a neutral Check
        for (String ok : List.of("not contains_all($v, [\"Q\"])",
                "not contains_all($v, keys=[\"Q\"])", "is_ordered_subset_of($v, $v)",
                "not contains_all(AETERM, $v)", "not empty(AETERM) and contains_all($v)"))
        {
            assertNull(loadWith(NEUTRAL_CHECK, ok).getLoadError(), ok);
        }
    }

    // ------------------------------------------------------------------
    // the advised route, executed (review L8)
    // ------------------------------------------------------------------


    private static Rule variableRule(String check) throws Exception
    {
        String json = "{\"Core\":{\"Id\":\"CSO-2\"},\"Sensitivity\":\"Dataset\","
                + "\"Bindings\":[{\"name\":\"$req\",\"expression\":\"[\\\"SUPINE\\\"]\"},"
                + "{\"name\":\"$src\",\"expression\":\"upper(var_codelist_coded_values(\\\"LIBRARY\\\"))\"}],"
                + "\"Check\":{\"expression\":\"" + check.replace("\"", "\\\"") + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"variable_name\"]}}";
        Rule r = RulePackageLoader.loadFromString("{\"rules\":{\"CSO-2\":" + json + "}}").getRules()
                .get("CSO-2");
        assertNull(r.getLoadError(), check + ": " + r.getLoadError());
        assertNotNull(r.getCheckExpr(), check + " must compile");
        return r;
    }


    /** Library provider: VS.VSPOS carries a lower-case spelled codelist. */
    private static MetadataProvider library()
    {
        return new StubMetadataProvider().variable("VS",
                Map.of("name", "VSPOS", "codelist_coded_values", "[\"supine\",\"standing\"]"));
    }


    private static RuleExecutionResult run(Rule rule)
    {
        IDataTable vs = MockTable.of().name("VS").col("VSPOS", "SUPINE").col("VSTEST", "Height")
                .build();
        return RuleRunnerCalls.execute(rule, vs, _ -> null, "VS", library(), null, null);
    }


    /**
     * The route the load error advises, executed on a variable-scoped accessor: the binding
     * {@code $src: upper(var_codelist_coded_values("LIBRARY"))} resolves per variable under
     * iteration like the inline accessor would, so {@code contains_all($src, $req)} answers what
     * the refused {@code contains_all(upper(var_codelist_coded_values("LIBRARY")), $req)} intends —
     * VSPOS's upper-cased codelist contains {@code SUPINE}, the rule fires for VSPOS and for no
     * other variable. The inline control (no fold) pins the baseline the route is measured against.
     */
    @Test
    @DisplayName("the bound $src route and its inline twin answer the intent on a variable-scoped accessor")
    void theAdvisedBindingRouteExecutes() throws Exception
    {
        for (String check : List.of("contains_all($src, $req)",
                // SO-C2: the same expression written in place is read per variable alike
                "contains_all(upper(var_codelist_coded_values(\"LIBRARY\")), $req)"))
        {
            RuleExecutionResult route = run(variableRule(check));
            assertEquals(RuleExecutionStatus.EXECUTED, route.getStatus(), route.getStatusMessage());
            assertTrue(route.hasViolations(), check + ": VSPOS's folded codelist contains SUPINE");
            assertEquals(1, route.getViolations().size(), route.getViolations().toString());
            assertTrue(route.getViolations().getFirst().toString().contains("VSPOS"),
                    route.getViolations().getFirst().toString());
        }

        // control: without the fold the lower-case codelist does not contain "SUPINE"
        RuleExecutionResult inline = run(
                variableRule("contains_all(var_codelist_coded_values(\"LIBRARY\"), $req)"));
        assertEquals(RuleExecutionStatus.EXECUTED, inline.getStatus(), inline.getStatusMessage());
        assertFalse(inline.hasViolations(), inline.getViolations().toString());
    }
}
