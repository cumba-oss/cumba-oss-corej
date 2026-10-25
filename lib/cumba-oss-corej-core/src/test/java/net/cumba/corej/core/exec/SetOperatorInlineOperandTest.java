package net.cumba.corej.core.exec;

import static net.cumba.corej.core.NoCheckAssertions.NEUTRAL_CHECK;
import static net.cumba.corej.core.NoCheckAssertions.assertNoCheck;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.cdisc.define.ODM;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.metadata.DefineXmlMetadataProvider;
import net.cumba.corej.core.metadata.OdmDefineXMLProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-set-operator-computed-operand} T1 / T2 (D3 / D16, SO-Q1 ⓐ): the four set operators
 * take a <b>dataset-level</b> expression in place of a {@code $}-binding at their fixed slots — the
 * contains source and required operand, the ordered-subset name and value — and the two spellings
 * load and answer <b>alike</b>; a per-row operand is the same level refusal for both spellings
 * ({@code OPERATION_READS_CURSOR_BINDING}, SO-C4), a scalar-typed one the same type refusal
 * (SO-C5), the contains required operand's branch is chosen by level, never by syntax (SO-C3 b),
 * and a list literal is admitted at the required slot (SO-C3 c).
 *
 * <p>
 * Written red-first: at the pack's start HEAD ({@code cumba-corej} {@code 92de61a9}) the inline
 * spellings were the PACK I E2 load error, a bound per-row operand loaded clean and flagged every
 * row (P0 M-2), {@code $r: upper("a")} flagged every row where the inline {@code upper("a")}
 * flagged none (P0 M-3), and the list literal was a load error (P0 M-4).
 * </p>
 */
class SetOperatorInlineOperandTest
{

    private static MetadataProvider define;

    @BeforeAll
    static void loadDefine() throws Exception
    {
        ODM odm;
        try (InputStream in = SetOperatorInlineOperandTest.class
                .getResourceAsStream("/define/define-vlm-coverage.xml"))
        {
            assertNotNull(in, "fixture");
            odm = new DefineXmlParser().parse(in);
        }
        define = new DefineXmlMetadataProvider(new OdmDefineXMLProvider(odm), null);
    }

    // ------------------------------------------------------------------ fixtures


    /** A rule over AE; {@code check} may be {@code null} for a Check-less rule. */
    private static Rule load(@Nullable String check, String... bindings) throws Exception
    {
        return loadIn("AE", null, check, bindings);
    }


    private static Rule loadIn(String domain, @Nullable String sensitivity, @Nullable String check,
            String... bindings)
        throws Exception
    {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i + 1 < bindings.length; i += 2)
        {
            if (b.length() > 0)
            {
                b.append(',');
            }
            b.append("{\"name\":\"").append(bindings[i]).append("\",\"expression\":\"")
                    .append(bindings[i + 1].replace("\"", "\\\"")).append("\"}");
        }
        String body = "{\"Core\":{\"Id\":\"SOI-1\"},\"Scope\":{\"Domains\":{\"Include\":[\""
                + domain + "\"]}},"
                + (sensitivity == null ? "" : "\"Sensitivity\":\"" + sensitivity + "\",")
                + "\"Bindings\":[" + b + "],"
                + (check == null ? ""
                        : "\"Check\":{\"expression\":\"" + check.replace("\"", "\\\"") + "\"},")
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"variable_name\"]}}";
        return RulePackageLoader.loadFromString("{\"rules\":{\"SOI-1\":" + body + "}}").getRules()
                .get("SOI-1");
    }


    private static IDataTable ae()
    {
        return MockTable.of().name("AE").col("USUBJID", "S1", "S2", "S3")
                .colLong("AESEQ", 1L, 2L, 3L).col("AETERM", "A", "B", "AETERM").build();
    }


    private static RuleExecutionResult run(Rule r, IDataTable table, String domain,
            @Nullable MetadataProvider lib, @Nullable MetadataProvider defineProvider)
    {
        assertNull(r.getLoadError(), r.getLoadError());
        assertNotNull(r.getCheckExpr(), "a checkExpr must be installed");
        return RuleRunnerCalls.execute(r, table, _ -> null, domain, lib, null, defineProvider);
    }


    /** The fired rows (dataset-level verdicts fire row 0 once), for comparing two spellings. */
    private static Set<Long> rows(RuleExecutionResult result)
    {
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        Set<Long> rows = new TreeSet<>();
        for (Violation v : result.getViolations())
        {
            rows.add(v.getRowNumber());
        }
        return rows;
    }


    /**
     * Inline and bound run on the same table and must answer the same rows; {@code mustFire} says
     * what the data demands of the bound form (non-vacuity: the fixture violates or does not).
     */
    private static Set<Long> alike(String inlineCheck, String boundCheck, IDataTable table,
            boolean mustFire, @Nullable MetadataProvider lib, String... bindings)
        throws Exception
    {
        return alikeIn(null, inlineCheck, boundCheck, table, mustFire, lib, bindings);
    }


    private static Set<Long> alikeIn(@Nullable String sensitivity, String inlineCheck,
            String boundCheck, IDataTable table, boolean mustFire, @Nullable MetadataProvider lib,
            String... bindings)
        throws Exception
    {
        Set<Long> bound = rows(
                run(loadIn("AE", sensitivity, boundCheck, bindings), table, "AE", lib, null));
        Set<Long> inline = rows(
                run(loadIn("AE", sensitivity, inlineCheck, bindings), table, "AE", lib, null));
        assertEquals(bound, inline, inlineCheck + " must answer as " + boundCheck);
        assertEquals(mustFire, !bound.isEmpty(), boundCheck + " on the fixture: " + bound);
        return bound;
    }

    // ------------------------------------------------------------------ T1: contains source


    @Test
    @DisplayName("T1 contains source: a computed dataset-level list answers as its binding")
    void aComputedContainsSourceAnswersAsItsBinding() throws Exception
    {
        // upper(get_column_order_from_dataset()) — AD9704 / CG0014 / SD0054… shape
        alikeIn("Dataset", "not contains_all(upper(get_column_order_from_dataset()), $req)",
                "not contains_all($u, $req)", ae(), false, null, "$u",
                "upper(get_column_order_from_dataset())", "$req", "[\"USUBJID\", \"AETERM\"]");
        alikeIn("Dataset", "not contains_all(upper(get_column_order_from_dataset()), $req)",
                "not contains_all($u, $req)", ae(), true, null, "$u",
                "upper(get_column_order_from_dataset())", "$req", "[\"USUBJID\", \"AEDECOD\"]");
        // minus(upper(…), subtract=…) — the CG0330 / SEND-0048 family's source
        alikeIn("Dataset",
                "not contains_all(minus(upper(get_column_order_from_dataset()), subtract=[\"AETERM\"]), $req)",
                "not contains_all($m, $req)", ae(), true, null, "$m",
                "minus(upper(get_column_order_from_dataset()), subtract=[\"AETERM\"])", "$req",
                "[\"AETERM\"]");
        // distinct(X) — PMDA-AD0253's shape, over the column's values
        alikeIn("Dataset", "not contains_all(distinct(AETERM), $req)", "not contains_all($d, $req)",
                ae(), false, null, "$d", "distinct(AETERM)", "$req", "[\"A\", \"B\"]");
        alikeIn("Dataset", "not contains_all(distinct(AETERM), $req)", "not contains_all($d, $req)",
                ae(), true, null, "$d", "distinct(AETERM)", "$req", "[\"A\", \"C\"]");
        // a list literal — SEND-0111 / -0129.1's source
        alikeIn("Dataset", "not contains_all([\"A\", \"B\"], $req)", "not contains_all($x, $req)",
                ae(), true, null, "$x", "[\"A\", \"B\"]", "$req", "[\"C\"]");
        // codelist_terms(…) — SEND-0056 / -0057 / -0282's source (library fixture)
        MetadataProvider lib = new StubMetadataProvider().codelist("SPEC", List.of("A", "B"));
        alikeIn("Dataset",
                "not contains_all(codelist_terms(codelists=[\"SPEC\"], level=\"term\", returntype=\"value\"), $req)",
                "not contains_all($c, $req)", ae(), true, lib, "$c",
                "codelist_terms(codelists=[\"SPEC\"], level=\"term\", returntype=\"value\")",
                "$req", "[\"A\", \"Z\"]");
        // an empty source: nothing contains a required value
        alikeIn("Dataset", "not contains_all([], $req)", "not contains_all($e, $req)", ae(), true,
                null, "$e", "[]", "$req", "[\"A\"]");
        // an absent operand: no define ⇒ define_dataset_names() answers as the bound form does
        // (the rule is SKIPPED for want of a define, with one message for both spellings)
        Rule boundAbsent = loadIn("AE", "Dataset", "not contains_all($n, $req)", "$n",
                "define_dataset_names()", "$req", "[\"AE\"]");
        Rule inlineAbsent = loadIn("AE", "Dataset",
                "not contains_all(define_dataset_names(), $req)", "$req", "[\"AE\"]");
        RuleExecutionResult boundRun = run(boundAbsent, ae(), "AE", null, null);
        RuleExecutionResult inlineRun = run(inlineAbsent, ae(), "AE", null, null);
        assertEquals(RuleExecutionStatus.SKIPPED, boundRun.getStatus(),
                boundRun.getStatusMessage());
        assertEquals(boundRun.getStatus(), inlineRun.getStatus(), inlineRun.getStatusMessage());
        // Both spellings SKIP with the one no-Define text since PLAN-bugfix-engine-leftovers EB4 /
        // EB5 (1): the DefineNeed gate reads the binding and the inline call alike, before the
        // inline call's machine-emitted availability precondition is reached (until then the
        // binding said "requires define_* operations" and the Check read "precondition not met").
        assertEquals(DefineNeed.SKIP_MESSAGE, boundRun.getStatusMessage());
        assertEquals(DefineNeed.SKIP_MESSAGE, inlineRun.getStatusMessage());
        // D34 #5-2: a missing member is never satisfied by a present "."
        IDataTable withMissing = MockTable.of().name("AE").col("USUBJID", "S1", "S2")
                .col("AETERM", "A", "").build();
        alikeIn("Dataset", "not contains_all(distinct(AETERM), $req)", "not contains_all($d, $req)",
                withMissing, true, null, "$d", "distinct(AETERM)", "$req", "[\"A\", \".\"]");
        // an empty dataset
        IDataTable empty = MockTable.of().name("AE").col("USUBJID").col("AETERM").build();
        assertEquals(0L, empty.getRowCount(), "the fixture is empty");
        alikeIn("Dataset", "not contains_all(upper(get_column_order_from_dataset()), $req)",
                "not contains_all($u, $req)", empty, false, null, "$u",
                "upper(get_column_order_from_dataset())", "$req", "[\"USUBJID\"]");
    }


    /** Library provider: VS.VSPOS carries a lower-case spelled codelist; VSTEST none. */
    private static MetadataProvider vsLibrary()
    {
        return new StubMetadataProvider().variable("VS",
                Map.of("name", "VSPOS", "codelist_coded_values", "[\"supine\",\"standing\"]"));
    }


    private static Set<String> firedVariables(String check) throws Exception
    {
        Rule r = loadIn("VS", "Dataset", check, "$req", "[\"SUPINE\"]", "$src",
                "upper(var_codelist_coded_values(\"LIBRARY\"))");
        IDataTable vs = MockTable.of().name("VS").col("VSPOS", "SUPINE").col("VSTEST", "Height")
                .build();
        RuleExecutionResult result = run(r, vs, "VS", vsLibrary(), null);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        Set<String> names = new TreeSet<>();
        for (Violation v : result.getViolations())
        {
            names.add(v.getValues().get("variable_name"));
        }
        return names;
    }


    /**
     * SO-C2: a per-variable source is read once per variable under iteration, inline exactly as
     * bound (SEND-9449's shape) — VSPOS fires, no other variable does.
     */
    @Test
    @DisplayName("T1 contains source: a per-variable accessor expression is read per variable, inline as bound")
    void aPerVariableSourceIsReadPerVariableInlineAsBound() throws Exception
    {
        assertEquals(Set.of("VSPOS"), firedVariables("contains_all($src, $req)"));
        assertEquals(Set.of("VSPOS"), firedVariables(
                "contains_all(upper(var_codelist_coded_values(\"LIBRARY\")), $req)"));
        // control: without the fold the lower-case codelist does not contain "SUPINE"
        assertEquals(Set.of(),
                firedVariables("contains_all(var_codelist_coded_values(\"LIBRARY\"), $req)"));
    }

    // ------------------------------------------------------------------ T1: contains required


    @Test
    @DisplayName("T1 contains required: a computed list, a list literal and a per-row producer answer alike")
    void aComputedRequiredOperandAnswersAsItsBinding() throws Exception
    {
        // upper($r), list-valued — AD9704's required side inlined
        alike("contains_all(AETERM, upper($r))", "contains_all(AETERM, $ru)", ae(), true, null,
                "$r", "[\"a\"]", "$ru", "upper($r)");
        alike("contains_all(AETERM, upper($r))", "contains_all(AETERM, $ru)", ae(), false, null,
                "$r", "[\"z\"]", "$ru", "upper($r)");
        // a list literal against a column source (SO-C3 c)
        alike("contains_all(AETERM, [\"A\"])", "contains_all(AETERM, $y)", ae(), true, null, "$y",
                "[\"A\"]");
        alike("not_contains_all(source=AETERM, required=[\"A\", \"Q\"])",
                "not_contains_all(source=AETERM, required=$y)", ae(), true, null, "$y",
                "[\"A\", \"Q\"]");
        // F2: a numeric list and a -- member are listLiteralValues in both spellings
        Set<Long> numeric = alike("contains_all(AESEQ, [1, 2])", "contains_all(AESEQ, $y)", ae(),
                true, null, "$y", "[1, 2]");
        assertEquals(1, numeric.size(), "the dataset-level verdict fires once: " + numeric);
        alike("contains_all(AETERM, [\"--TERM\"])", "contains_all(AETERM, $y)", ae(), false, null,
                "$y", "[\"--TERM\"]");
        // SO-C3 b: a per-row token producer is the per-row branch for BOTH spellings (red-first:
        // the bound $t flagged every row through the distinct-values branch)
        IDataTable tokens = MockTable.of().name("AE").col("USUBJID", "S1", "S2", "S3")
                .col("AETERM", "A;B", "A;C", "").build();
        Set<Long> perRow = alike("not contains_all($allowed, split_by(AETERM, \";\"))",
                "not contains_all($allowed, $t)", tokens, true, null, "$allowed", "[\"A\", \"B\"]",
                "$t", "split_by(AETERM, \";\")");
        // record 2 carries the out-of-set token C; record 3's empty cell splits to one missing
        // token, which no present value satisfies (D34 #5-2) — the shipped carriers guard with
        // `not empty(X)`. Per record since SO-X1 (before it the rule folded to one dataset finding)
        assertEquals(Set.of(2L, 3L), perRow, "records 2 and 3 fire, record 1 does not");
    }


    /** SEND-0112.1's accessor source with its list literal required, inline ↔ bound. */
    private static Set<String> firedVlm(String check, String... bindings) throws Exception
    {
        List<String> vars = List.of("LBORNRHI", "LBSTRESN", "LBSTRESU", "LBORRESU", "LBSTREFN");
        StringBuilder sel = new StringBuilder("upper(varname()) in [");
        for (int i = 0; i < vars.size(); i++)
        {
            sel.append(i == 0 ? "" : ", ").append('"').append(vars.get(i)).append('"');
        }
        Rule r = loadIn("LB", "Record", sel.append("] and ").append(check).toString(), bindings);
        MockTable b = MockTable.of().name("LB");
        for (String v : vars)
        {
            b.col(v, "x", "y");
        }
        RuleExecutionResult result = run(r, b.build(), "LB", null, define);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        Set<String> names = new TreeSet<>();
        for (Violation v : result.getViolations())
        {
            names.add(v.getValues().get("variable_name"));
        }
        return names;
    }


    @Test
    @DisplayName("T1 contains required: SEND-0112.1's list literal against the accessor source, and a per-variable accessor required")
    void aListLiteralAgainstAnAccessorSourceAnswersAsItsBinding() throws Exception
    {
        Set<String> bound = firedVlm(
                "contains_all(var_vlm_origin_types_without_method(\"DEFINE\"), $derived)",
                "$derived", "[\"Derived\"]");
        assertEquals(Set.of("LBSTRESU", "LBORRESU", "LBSTREFN"), bound,
                "the entries without a method carrying Derived (define-vlm-coverage.xml)");
        assertEquals(bound, firedVlm(
                "contains_all(var_vlm_origin_types_without_method(\"DEFINE\"), [\"Derived\"])"));
        // SEND-0111 / -0129.1's shape: a per-variable accessor as the required operand, read as a
        // dataset-level list per variable — inline (as shipped) and through a binding alike
        Set<String> accessor = firedVlm(
                "not contains_all($ok, var_vlm_origin_types_without_method(\"DEFINE\"))", "$ok",
                "[\"Collected\", \"\"]");
        assertEquals(Set.of("LBSTRESU", "LBORRESU", "LBSTREFN"), accessor,
                "a required list with Derived / Assigned outside [Collected, \"\"] fires");
        assertEquals(accessor, firedVlm("not contains_all($ok, $v)", "$ok", "[\"Collected\", \"\"]",
                "$v", "var_vlm_origin_types_without_method(\"DEFINE\")"));
    }

    // ------------------------------------------------------------------ T1: ordered name / value


    @Test
    @DisplayName("T1 ordered name and value: computed operands answer as their bindings")
    void computedOrderedOperandsAnswerAsTheirBindings() throws Exception
    {
        // CG0330's shape: name = minus(upper(get_column_order_from_dataset()), subtract=…)
        String name = "minus(upper(get_column_order_from_dataset()), subtract=[\"AETERM\"])";
        alikeIn("Dataset", "not is_ordered_subset_of(" + name + ", [\"USUBJID\", \"AESEQ\"])",
                "not is_ordered_subset_of($n, $v)", ae(), false, null, "$n", name, "$v",
                "[\"USUBJID\", \"AESEQ\"]");
        alikeIn("Dataset",
                "not is_ordered_subset_of(" + name + ", upper([\"aeseq\", \"usubjid\"]))",
                "not is_ordered_subset_of($n, $v)", ae(), true, null, "$n", name, "$v",
                "upper([\"aeseq\", \"usubjid\"])");
        alikeIn("Dataset", "is_not_ordered_subset_of($n, upper([\"usubjid\", \"aeseq\"]))",
                "is_not_ordered_subset_of($n, $v)", ae(), false, null, "$n", name, "$v",
                "upper([\"usubjid\", \"aeseq\"])");
        // a column is no list (review r2 M2): the shape refusal at either slot, beside a computed
        // operand too — it used to load, resolve to nothing and flag no row
        Rule column = loadIn("AE", "Dataset", "is_not_ordered_subset_of(AETERM, $v)", "$v",
                "[\"A\"]");
        assertTrue(
                String.valueOf(column.getLoadError())
                        .contains("name operand must be a list, not the column AETERM"),
                String.valueOf(column.getLoadError()));
        Rule columnValue = loadIn("AE", "Dataset", "is_not_ordered_subset_of(" + name + ", AETERM)",
                "$n", name);
        assertTrue(
                String.valueOf(columnValue.getLoadError())
                        .contains("value operand must be a list, not the column AETERM"),
                String.valueOf(columnValue.getLoadError()));
    }

    // ------------------------------------------------------------------ T2: refusals


    private static String loadError(@Nullable String check, String... bindings) throws Exception
    {
        Rule r = load(check, bindings);
        assertNotNull(r.getLoadError(), (check == null ? "(Check-less)" : check) + " must refuse");
        assertNull(r.getCheckExpr(), "no checkExpr on a refused rule");
        return r.getLoadError();
    }


    /**
     * SO-C4: a bound per-row operand is the level refusal, with the inline spelling's sentence —
     * red-first: it loaded clean and flagged every row (P0 M-2).
     */
    @Test
    @DisplayName("T2 a per-row operand at a fixed slot is the level refusal, bound and inline alike")
    void aPerRowOperandIsTheLevelRefusalBoundAndInline() throws Exception
    {
        String perRow = "split_by(AETERM, \";\")";
        for (String[] pair : List.of(new String[]
        {
                "not contains_all($t, $y)", "not contains_all(" + perRow + ", $y)"
        }, new String[]
        {
                "not is_ordered_subset_of($t, $y)", "not is_ordered_subset_of(" + perRow + ", $y)"
        }, new String[]
        {
                "not is_ordered_subset_of($y, $t)", "not is_ordered_subset_of($y, " + perRow + ")"
        }, new String[]
        {
                "is_not_ordered_subset_of($t, $y)", "is_not_ordered_subset_of(" + perRow + ", $y)"
        }))
        {
            String bound = loadError(pair[0], "$t", perRow, "$y", "[\"A\"]");
            String inline = loadError(pair[1], "$t", perRow, "$y", "[\"A\"]");
            assertTrue(bound.contains("OPERATION_READS_CURSOR_BINDING"), bound);
            assertTrue(bound.contains("cannot read the per-row"), bound);
            assertFalse(bound.contains("per-row or per-variable"),
                    "the four operators admit a per-variable operand (F8): " + bound);
            assertEquals(bound.replace("$t", perRow), inline,
                    "one sentence for both spellings: " + pair[0]);
        }
        // unit NC (owner 2026-10-21): a rule without a Check is a load error of its own, so the
        // binding is judged beside a Check that reads none of it
        assertNoCheck(
                loadError(null, "$t", perRow, "$y", "[\"A\"]", "$z", "not contains_all($t, $y)"));
        String neutral = loadError(NEUTRAL_CHECK, "$t", perRow, "$y", "[\"A\"]", "$z",
                "not contains_all($t, $y)");
        assertTrue(neutral.contains("cannot read the per-row"), neutral);
        assertTrue(neutral.contains("the binding $z"), neutral);
        // SO-Q1 ⓐ: a row-dependent computed operand stays a load error, both spellings
        String value = loadError("contains_all(upper(value()), $y)", "$y", "[\"A\"]");
        assertTrue(value.contains("cannot read the per-row"), value);
        String boundValue = loadError("contains_all($v, $y)", "$v", "upper(value())", "$y",
                "[\"A\"]");
        assertTrue(boundValue.contains("cannot read the per-row"), boundValue);
        String ordered = loadError("is_ordered_subset_of($y, upper(value()))", "$y", "[\"A\"]");
        assertTrue(ordered.contains("cannot read the per-row"), ordered);
    }


    /**
     * SO-C5 (F1) and SO-C3 b: a scalar-typed operand is the stage-A type refusal with one sentence
     * for both spellings — red-first: the bound {@code $s: upper("x")} source loaded clean and
     * flagged every row, the bound {@code $r: upper("a")} required flagged every row where the
     * inline one flagged none (P0 M-3 / C5).
     */
    @Test
    @DisplayName("T2 a scalar-typed operand at a fixed slot is the type refusal, bound and inline alike")
    void aScalarTypedOperandIsTheTypeRefusalBoundAndInline() throws Exception
    {
        String bound = loadError("not contains_all($s, $y)", "$s", "upper(\"x\")", "$y", "[\"A\"]");
        String inline = loadError("not contains_all(upper(\"x\"), $y)", "$y", "[\"A\"]");
        for (String e : List.of(bound, inline))
        {
            assertTrue(e.contains("PARAMETER_TYPE"), e);
            assertTrue(e.contains("contains_all's source operand must be a list, not string"), e);
        }
        assertEquals(bound.replace("$s", "upper(\"x\")"), inline,
                "one sentence for both spellings");
        // the required operand (SO-C3 b)
        String boundRequired = loadError("not contains_all($src, $r)", "$src", "[\"B\"]", "$r",
                "upper(\"a\")");
        String inlineRequired = loadError("not contains_all($src, upper(\"a\"))", "$src",
                "[\"B\"]");
        for (String e : List.of(boundRequired, inlineRequired))
        {
            assertTrue(e.contains("contains_all's required operand must be a list, not string"), e);
        }
        assertEquals(boundRequired.replace("$r", "upper(\"a\")"), inlineRequired);
        // the ordered name and value
        String name = loadError("is_ordered_subset_of($s, $y)", "$s", "upper(\"x\")", "$y",
                "[\"A\"]");
        assertTrue(name.contains("is_ordered_subset_of's name operand must be a list, not string"),
                name);
        String valueOperand = loadError("is_not_ordered_subset_of($y, 1 + 1)", "$y", "[\"A\"]");
        assertTrue(
                valueOperand.contains(
                        "is_not_ordered_subset_of's value operand must be a list, not number"),
                valueOperand);
        // a boolean-typed accessor is a scalar too
        String bool = loadError("contains_all(var_codelist_extensible(\"LIBRARY\"), $y)", "$y",
                "[\"A\"]");
        assertTrue(bool.contains("contains_all's source operand must be a list, not boolean"),
                bool);
    }


    /**
     * The shape refusals SO-C1 keeps (the {@code ComputedSetOperandGateTest} rows, re-asserted as
     * the control that the narrowing admitted nothing it should not).
     */
    @Test
    @DisplayName("T2 the shape refusals stay: a quoted name, a scalar literal, a non-list keys=, an accessor with keys= alone")
    void theShapeRefusalsStay() throws Exception
    {
        String quoted = loadError("contains_all(\"AETERM\", $y)", "$y", "[\"A\"]");
        assertTrue(quoted.contains("COMPUTED_SET_OPERAND"), quoted);
        assertTrue(quoted.contains("source list must be a column"), quoted);
        assertTrue(quoted.contains("a quoted name is a string"), quoted);
        String quotedPerRow = loadError("not contains_all(\"AETERM\", split_by(AETERM, \";\"))");
        assertTrue(quotedPerRow.contains("not \"AETERM\""), quotedPerRow);
        String number = loadError("contains_all(AETERM, 1)");
        assertTrue(number.contains("COMPUTED_SET_OPERAND"), number);
        assertTrue(number.contains("required operand must be a list"), number);
        String keys = loadError("contains_all(AETERM, keys=\"A\")");
        assertTrue(keys.contains("keys= must be a list of values"), keys);
        String accessorKeys = loadError(
                "contains_all(var_codelist_coded_values(\"LIBRARY\"), keys=[\"A\"])");
        assertTrue(accessorKeys.contains("second operand"), accessorKeys);
        String orderedLiteral = loadError("is_ordered_subset_of($y, \"a\")", "$y", "[\"A\"]");
        assertTrue(orderedLiteral.contains("value operand must be a list"), orderedLiteral);
        assertTrue(orderedLiteral.contains("not \"a\""), orderedLiteral);
    }
}
