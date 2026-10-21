package net.cumba.corej.core.expr.eval;

import static net.cumba.corej.core.NoCheckAssertions.NEUTRAL_CHECK;
import static net.cumba.corej.core.NoCheckAssertions.assertNoCheck;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.TreeSet;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleExecutionStatus;
import net.cumba.corej.core.exec.RuleRunnerCalls;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-binding-substitutability-e6-gaps} G3 (BF-C3; BF-Q1 ⓐ, BF-Q3 ⓐ owner 2026-10-18 "keep
 * the narrow gate"): a bare {@code $v} in condition position — a Check root, an {@code and} /
 * {@code or} / {@code not} operand, in the Check, the Precondition and a binding expression alike —
 * is a condition <b>iff</b> its expression, followed through aliases, is condition-shaped exactly
 * as {@code compileBool} accepts it inline ({@code ExprCompiler.isConditionExpr}); the two
 * spellings load and answer alike. A binding holding a column or a literal keeps the inline
 * refusal's own sentence ({@code not DTHFL} / {@code not true} are refusals), filed by the loader's
 * seam and by stage A. Red-first (BF P0 step 3): at the pack's start HEAD every bare {@code $v} in
 * condition position was "bare reference '$v' is not a boolean condition" (E6).
 *
 * <p>
 * ⚑ D37 (a missing boolean in a logical context is false) is unreachable for a condition-shaped
 * binding: comparisons are total (D34 #5 / #5-2), so a missing cell compares {@code false}, never a
 * missing boolean — the missing-cell row below is the D34-total alike row (confirmation look F10).
 * The join-match flag binding ({@code $v: AE._matched_}, D88) needs a joined fixture and is covered
 * by the compiler's {@code MATCHED_FLAG} arm, unchanged here.
 * </p>
 */
class BooleanBindingConditionTest
{

    private static Rule load(@Nullable String check, @Nullable String precondition,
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
        String body = "{\"Core\":{\"Id\":\"BF3-1\"},\"Sensitivity\":\"Record\","
                + "\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}},\"Bindings\":[" + b + "],"
                + (check == null ? ""
                        : "\"Check\":{\"expression\":\"" + check.replace("\"", "\\\"") + "\"},")
                + (precondition == null ? ""
                        : "\"Precondition\":{\"expression\":\"" + precondition.replace("\"", "\\\"")
                                + "\"},")
                + "\"Outcome\":{\"Message\":\"m\"}}";
        return RulePackageLoader.loadFromString("{\"rules\":{\"BF3-1\":" + body + "}}").getRules()
                .get("BF3-1");
    }


    private static IDataTable ae()
    {
        return MockTable.of().name("AE").col("USUBJID", "S1", "S2", "S3")
                .colLong("AESEQ", 1L, 2L, 3L).col("AETERM", "X", "Y", "X")
                .col("AEDECOD", "Y", "", "N").col("DTHFL", "Y", "N", "").build();
    }


    private static Set<Long> rows(Rule r)
    {
        assertNull(r.getLoadError(), r.getLoadError());
        assertNotNull(r.getCheckExpr(), "a checkExpr must compile");
        RuleExecutionResult result = RuleRunnerCalls.execute(r, ae(), _ -> null, "AE", null, null,
                null);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        Set<Long> rows = new TreeSet<>();
        result.getViolations().forEach(v -> rows.add(v.getRowNumber()));
        return rows;
    }

    /** The bound-vs-inline comparisons made so far (each matrix test asserts its count). */
    private int comparisons;

    private void alike(String boundCheck, String inlineCheck, Set<Long> expected,
            String... bindings)
        throws Exception
    {
        comparisons++;
        Set<Long> bound = rows(load(boundCheck, null, bindings));
        Set<Long> inline = rows(load(inlineCheck, null));
        assertEquals(bound, inline, boundCheck + " must answer as " + inlineCheck);
        assertEquals(expected, bound, boundCheck);
    }


    @Test
    @DisplayName("T3 a condition-shaped binding is a condition: bare, under not, and, or — as its expression")
    void aConditionShapedBindingIsACondition() throws Exception
    {
        String v = "(AETERM == \"X\")";
        alike("$v", "AETERM == \"X\"", Set.of(1L, 3L), "$v", v);
        alike("not $v", "not (AETERM == \"X\")", Set.of(2L), "$v", v);
        alike("$v and AESEQ == 1", "AETERM == \"X\" and AESEQ == 1", Set.of(1L), "$v", v);
        alike("$v or AESEQ == 2", "AETERM == \"X\" or AESEQ == 2", Set.of(1L, 2L, 3L), "$v", v);
        alike("not $v and AESEQ != 2", "not (AETERM == \"X\") and AESEQ != 2", Set.of(), "$v", v);
        // an alias of a condition binding
        alike("not $a", "not (AETERM == \"X\")", Set.of(2L), "$v", v, "$a", "$v");
        // a boolean call as the binding's expression
        alike("not $e", "not empty(AEDECOD)", Set.of(1L, 3L), "$e", "empty(AEDECOD)");
        // a binding read inside another binding's condition (F4), read in the Check as $w
        alike("$w", "not (AETERM == \"X\") or AESEQ == 1", Set.of(1L, 2L), "$v", v, "$w",
                "not $v or AESEQ == 1");
        assertEquals(8, comparisons, "every row of the matrix was compared, bound and inline");
    }


    @Test
    @DisplayName("T3 a missing cell compares false (D34-total): not $v fires on it as the inline form does")
    void aMissingCellComparesFalseAlike() throws Exception
    {
        // AEDECOD is missing on row 2: the comparison is total, so `not $v` fires on rows 2 and 3
        alike("not $v", "not (AEDECOD == \"Y\")", Set.of(2L, 3L), "$v", "(AEDECOD == \"Y\")");
        alike("$v and AESEQ > 0", "AEDECOD == \"Y\" and AESEQ > 0", Set.of(1L), "$v",
                "(AEDECOD == \"Y\")");
        // an absent column inside the binding (review L4): the same leaf level both spellings
        alike("not $v", "not (AEXX == \"Y\")", rows(load("not (AEXX == \"Y\")", null)), "$v",
                "(AEXX == \"Y\")");
        assertEquals(3, comparisons, "every row of the matrix was compared, bound and inline");
    }


    private static String loadError(@Nullable String check, @Nullable String precondition,
            String... bindings)
        throws Exception
    {
        Rule r = load(check, precondition, bindings);
        assertNotNull(r.getLoadError(), (check == null ? "(Check-less)" : check) + " must refuse");
        return r.getLoadError();
    }


    @Test
    @DisplayName("T3 negative controls: a column, a literal and a value binding are not conditions — the inline refusal, both spellings")
    void aColumnOrLiteralBindingIsNotACondition() throws Exception
    {
        String column = loadError("not $v", null, "$v", "DTHFL");
        assertTrue(column.contains("bare reference '$v' is not a boolean condition"), column);
        String columnInline = loadError("not DTHFL", null);
        assertTrue(columnInline.contains("bare reference 'DTHFL' is not a boolean condition"),
                columnInline);
        String literal = loadError("not $v", null, "$v", "true");
        assertTrue(literal.contains("a literal is not a boolean condition"), literal);
        String literalInline = loadError("not true", null);
        assertTrue(literalInline.contains("a literal is not a boolean condition"), literalInline);
        String value = loadError("not $v", null, "$v", "upper(AETERM)");
        assertTrue(value.contains("is not a boolean condition"), value);
        // the bare $ inside a BINDING expression (F4), read by the Check or beside a Check that
        // reads none of it alike: one judgement (N3); without a Check the rule is a load error
        // (unit NC, owner 2026-10-21)
        String nested = loadError("$w == true", null, "$v", "DTHFL", "$w", "not $v");
        assertTrue(nested.contains("bare reference '$v' is not a boolean condition"), nested);
        String neutral = loadError(NEUTRAL_CHECK, null, "$v", "DTHFL", "$w", "not $v");
        assertTrue(neutral.contains("bare reference '$v' is not a boolean condition"), neutral);
        assertNoCheck(loadError(null, null, "$v", "DTHFL", "$w", "not $v"));
        // (the Precondition is an engine-internal channel, not authorable: no row for it)
        // an undeclared reference stays its own refusal
        String undeclared = loadError("not $nope", null);
        assertNotNull(undeclared);
    }


    @Test
    @DisplayName("T3 a value alias is a value: $w: $v with $v: DTHFL loads as $w: DTHFL, beside a Check and under one")
    void aValueAliasBindingIsAValue() throws Exception
    {
        // review r2 M1: a binding's ROOT is a value position (a binding returns any type), so the
        // loader must not judge it as a condition — beside a Check that reads none of them the
        // rule loads the alias as it loads the inline spelling (without a Check it is a load
        // error, unit NC)
        Rule alias = load(NEUTRAL_CHECK, null, "$v", "DTHFL", "$w", "$v");
        assertNull(alias.getLoadError(), alias.getLoadError());
        Rule inline = load(NEUTRAL_CHECK, null, "$w", "DTHFL");
        assertNull(inline.getLoadError(), inline.getLoadError());
        // a longer alias chain, and an alias of a computed value
        Rule chain = load(NEUTRAL_CHECK, null, "$v", "DTHFL", "$w", "$v", "$u", "$w");
        assertNull(chain.getLoadError(), chain.getLoadError());
        Rule computed = load(NEUTRAL_CHECK, null, "$v", "upper(AETERM)", "$w", "$v");
        assertNull(computed.getLoadError(), computed.getLoadError());
        // under a Check that reads the alias as a value: bound and inline answer alike
        alike("$w == \"Y\"", "DTHFL == \"Y\"", Set.of(1L), "$v", "DTHFL", "$w", "$v");
        alike("$w != \"Y\"", "DTHFL != \"Y\"", Set.of(2L, 3L), "$v", "DTHFL", "$w", "$v");
        assertEquals(2, comparisons, "every row of the matrix was compared, bound and inline");
        // the control: the alias read at a CONDITION position keeps the inline refusal
        String asCondition = loadError("not $w", null, "$v", "DTHFL", "$w", "$v");
        assertTrue(asCondition.contains("is not a boolean condition"), asCondition);
        String nestedCondition = loadError(NEUTRAL_CHECK, null, "$v", "DTHFL", "$w", "$v", "$u",
                "not $w");
        assertTrue(nestedCondition.contains("bare reference '$w' is not a boolean condition"),
                nestedCondition);
    }


    @Test
    @DisplayName("T3 an element-wise predicate binding read as a condition is the EB4 hint")
    void aListValuedPredicateBindingKeepsTheEb4Hint() throws Exception
    {
        String eb4 = loadError("not $b", null, "$l", "[\"2020-01-01\", \"x\"]", "$b",
                "is_valid_date($l)");
        assertTrue(eb4.contains(BoolListVector.bindingHint("$b")), eb4);
    }


    @Test
    @DisplayName("T4 the non-goal control: a comparison in a value slot stays unsupported")
    void aComparisonInAValueSlotStaysUnsupported() throws Exception
    {
        String nested = loadError("AETERM == (AEDECOD == AETERM)", null);
        assertTrue(nested.contains("unsupported operand Binary"), nested);
    }
}
