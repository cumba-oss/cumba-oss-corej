package net.cumba.corej.core.exec;

import static net.cumba.corej.core.NoCheckAssertions.NEUTRAL_CHECK;
import static net.cumba.corej.core.NoCheckAssertions.assertNoCheck;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-binding-substitutability-e6-gaps} G2 (BF-C2, BF-Q1 ⓐ): a {@code $}-binding that holds
 * a <b>bare column</b> (a {@code COLUMN}, a {@code --} wildcard column, a dotted reference, through
 * an alias) is accepted wherever the inline column is — at every strict column reader
 * ({@code has_mixed_emptiness_within_group}'s name / group / qualifying lists, the
 * {@code groupOperandName} readers, the positional keys, the set operators' fixed slots) and every
 * splice slot — by a <b>load-time name move</b> ({@code BindingInliner}, on the loader's path and
 * on stage A's per-call path alike), so the two spellings load and answer alike. A string, a list
 * or a computed binding is not moved and keeps its own refusal (W8 R1, W4-D3). Red-first (BF P0
 * step 3): at the pack's start HEAD the bound forms were the compiler's refusals ("must be a plain
 * column or --prefix reference"), a run ERROR at the splice slots ("holds ColumnVector") and, after
 * the set-operator plan, the level refusal at the set operators' slots.
 */
class BoundColumnSubstitutabilityTest
{

    private static Rule load(@Nullable String check, String... bindings) throws Exception
    {
        return loadIn(check, null, bindings);
    }


    /** {@link #load} with a declared {@code Match_Datasets} entry for {@code DM} (EB5 (2)). */
    private static Rule loadJoined(String check, String... bindings) throws Exception
    {
        return loadWith(
                "\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"]}],"
                        + "\"Requirements\":{\"Variables\":{\"All\":[\"USUBJID\"],"
                        + "\"All_Or_None\":[[\"USUBJID\",\"DM.USUBJID\"]]}},",
                check, null, bindings);
    }


    private static Rule loadIn(@Nullable String check, @Nullable String precondition,
            String... bindings)
        throws Exception
    {
        return loadWith("", check, precondition, bindings);
    }


    private static Rule loadWith(String extraMembers, @Nullable String check,
            @Nullable String precondition, String... bindings)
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
        String body = "{\"Core\":{\"Id\":\"BF2-1\"},\"Sensitivity\":\"Record\","
                + "\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}}," + extraMembers
                + "\"Bindings\":[" + b + "],"
                + (check == null ? ""
                        : "\"Check\":{\"expression\":\"" + check.replace("\"", "\\\"") + "\"},")
                + (precondition == null ? ""
                        : "\"Precondition\":{\"expression\":\"" + precondition.replace("\"", "\\\"")
                                + "\"},")
                + "\"Outcome\":{\"Message\":\"m\"}}";
        return RulePackageLoader.loadFromString("{\"rules\":{\"BF2-1\":" + body + "}}").getRules()
                .get("BF2-1");
    }


    /** S1 has a populated and an unpopulated AETERM (mixed), S2 does not. */
    private static IDataTable ae()
    {
        return MockTable.of().name("AE").col("USUBJID", "S1", "S1", "S2", "S2")
                .colLong("AESEQ", 1L, 2L, 1L, 2L).col("AETERM", "A", "", "B", "B")
                .col("AEDECOD", "X", "X", "Y", "Z").build();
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

    /** Bound vs inline: the same rows, and the data violates where {@code expected} says. */
    private void alike(String boundCheck, String inlineCheck, Set<Long> expected,
            String... bindings)
        throws Exception
    {
        comparisons++;
        Set<Long> bound = rows(load(boundCheck, bindings));
        Set<Long> inline = rows(load(inlineCheck, bindings));
        assertEquals(bound, inline, boundCheck + " must answer as " + inlineCheck);
        assertEquals(expected, bound, boundCheck);
    }


    @Test
    @DisplayName("T2 has_mixed_emptiness_within_group: a bound column, a wildcard, a dotted ref and an alias answer as the inline column")
    void aBoundColumnAtTheStrictReaderAnswersAsTheInlineColumn() throws Exception
    {
        String inline = "has_mixed_emptiness_within_group(AETERM, group=[USUBJID])";
        alike("has_mixed_emptiness_within_group($x, group=[USUBJID])", inline, Set.of(1L, 2L), "$x",
                "AETERM");
        // the group member bound
        alike("has_mixed_emptiness_within_group(AETERM, group=[$g])", inline, Set.of(1L, 2L), "$g",
                "USUBJID");
        alike("has_mixed_emptiness_within_group($x, group=[$g])", inline, Set.of(1L, 2L), "$x",
                "AETERM", "$g", "USUBJID");
        // a -- wildcard column resolves against the domain prefix as the inline one does
        alike("has_mixed_emptiness_within_group($x, group=[USUBJID])",
                "has_mixed_emptiness_within_group(--TERM, group=[USUBJID])", Set.of(1L, 2L), "$x",
                "--TERM");
        // an alias of a binding holding a column
        alike("has_mixed_emptiness_within_group($y, group=[USUBJID])", inline, Set.of(1L, 2L), "$x",
                "AETERM", "$y", "$x");
        // a dotted reference is moved as a dotted reference (its OperandKind kept), and the
        // loader's qualified-source seam judges it as the inline one: PLAN-bugfix-engine-leftovers
        // EB5 (2) — until then the seam read the AUTHORED Check operands only, so the unjoined
        // inline AE.AETERM was its load error while the binding-held one loaded (this test pinned
        // that gap with assertNull). The seam now reads the Check through its bindings.
        Rule dottedInline = load("has_mixed_emptiness_within_group(AE.AETERM, group=[USUBJID])");
        Rule dotted = load("has_mixed_emptiness_within_group($x, group=[USUBJID])", "$x",
                "AE.AETERM");
        assertNotNull(dottedInline.getLoadError(), "the unjoined inline AE.AETERM refuses");
        assertNotNull(dotted.getLoadError(), "the unjoined binding-held AE.AETERM refuses alike");
        assertTrue(
                dotted.getLoadError().contains("AE.AETERM")
                        && dotted.getLoadError().contains("names no Match_Datasets entry"),
                dotted.getLoadError());
        // …and both load once AE is a declared entry of the rule (the planted control: the
        // refusal is the source judgement, not the binding)
        assertNull(
                loadJoined("has_mixed_emptiness_within_group($x, group=[USUBJID])", "$x", "DM.ARM")
                        .getLoadError());
        assertNotNull(load("has_mixed_emptiness_within_group($x, group=[USUBJID])", "$x", "DM.ARM")
                .getLoadError(), "DM undeclared: refused");
        // qualifying_any_populated= members
        alike("has_mixed_emptiness_within_group(AETERM, group=[USUBJID], qualifying_any_populated=[$q])",
                "has_mixed_emptiness_within_group(AETERM, group=[USUBJID], qualifying_any_populated=[AEDECOD])",
                Set.of(1L, 2L), "$q", "AEDECOD");
        assertEquals(6, comparisons, "every row of the matrix was compared, bound and inline");
    }


    @Test
    @DisplayName("T2 the groupOperandName readers: positional name, key and target take a bound column")
    void theGroupOperandReadersTakeABoundColumn() throws Exception
    {
        // name: S1's AEDECOD X maps to AETERM A and "" (blank excluded) ⇒ no multiple values;
        // S2's Y / Z each map to one AETERM ⇒ nothing fires; with a key that maps to two values:
        alike("has_multiple_values_for($x, AEDECOD)", "has_multiple_values_for(AETERM, AEDECOD)",
                Set.of(), "$x", "AETERM");
        alike("has_multiple_values_for($x, USUBJID)", "has_multiple_values_for(AETERM, USUBJID)",
                Set.of(), "$x", "AETERM");
        alike("has_multiple_values_for(AEDECOD, $k)", "has_multiple_values_for(AEDECOD, USUBJID)",
                Set.of(3L, 4L), "$k", "USUBJID");
        // key (W4-D3's positional slot: a bare-column $k is moved in before the seam)
        alike("is_inconsistent_across_dataset(AETERM, $k)",
                "is_inconsistent_across_dataset(AETERM, AEDECOD)", Set.of(), "$k", "AEDECOD");
        alike("is_inconsistent_across_dataset($x, USUBJID)",
                "is_inconsistent_across_dataset(AEDECOD, USUBJID)", Set.of(3L, 4L), "$x",
                "AEDECOD");
        // target
        alike("has_same_values($x)", "has_same_values(AETERM)", Set.of(), "$x", "AETERM");
        alike("not has_same_values($x)", "not has_same_values(AETERM)", Set.of(1L), "$x", "AETERM"); // a
                                                                                                     // whole-column
                                                                                                     // verdict,
                                                                                                     // reported
                                                                                                     // once
        // relationship: value slot
        alike("not is_unique_relationship(USUBJID, $v)",
                "not is_unique_relationship(USUBJID, AEDECOD)", Set.of(3L, 4L), "$v", "AEDECOD");
        assertEquals(8, comparisons, "every row of the matrix was compared, bound and inline");
    }


    @Test
    @DisplayName("T2 the splice slots: group=, a list member, by= and the uniqueness members take a bound column")
    void theSpliceSlotsTakeABoundColumn() throws Exception
    {
        alike("record_count(group=$x) > 1", "record_count(group=USUBJID) > 1",
                Set.of(1L, 2L, 3L, 4L), "$x", "USUBJID");
        alike("record_count(group=[USUBJID, $x]) > 1", "record_count(group=[USUBJID, AEDECOD]) > 1",
                Set.of(1L, 2L), "$x", "AEDECOD");
        alike("is_last_in_group(by=$x, group=[USUBJID])",
                "is_last_in_group(by=AESEQ, group=[USUBJID])", Set.of(2L, 4L), "$x", "AESEQ");
        alike("not is_unique_set([USUBJID, $x])", "not is_unique_set([USUBJID, AEDECOD])",
                Set.of(1L, 2L), "$x", "AEDECOD");
        assertEquals(4, comparisons, "every row of the matrix was compared, bound and inline");
    }


    @Test
    @DisplayName("T2 the set operators' fixed slots: a bound column is moved in and answers as the inline column")
    void theSetOperatorSlotsTakeABoundColumn() throws Exception
    {
        alike("not contains_all($x, $y)", "not contains_all(AETERM, $y)", Set.of(), "$x", "AETERM",
                "$y", "[\"A\"]");
        alike("not contains_all($x, $y)", "not contains_all(AETERM, $y)", Set.of(1L), "$x",
                "AETERM", "$y", "[\"Q\"]"); // a whole-column verdict, reported once
        assertEquals(2, comparisons, "every row of the matrix was compared, bound and inline");
    }


    /**
     * Review r2 M2: the ordered family compares two LISTS, and a column is no list — the reference
     * resolved to nothing, so the call loaded and answered a constant (the negated forms never
     * fired, the positive ones fired on every row), inline and, once G2 moved the bound column in,
     * bound alike. It is the shape refusal now, one sentence for both spellings — red-first: both
     * spellings loaded clean and flagged no row.
     */
    @Test
    @DisplayName("T2 the ordered family: a column, inline or through a bare-column binding, is the shape refusal")
    void aColumnAtAnOrderedSlotIsTheShapeRefusal() throws Exception
    {
        for (String[] pair : List.of(new String[]
        {
                "is_not_ordered_subset_of($x, $v)", "is_not_ordered_subset_of(AETERM, $v)", "name"
        }, new String[]
        {
                "is_not_ordered_subset_of($v, $x)", "is_not_ordered_subset_of($v, AETERM)", "value"
        }, new String[]
        {
                "not is_ordered_subset_of($x, $v)", "not is_ordered_subset_of(AETERM, $v)", "name"
        }, new String[]
        {
                "is_ordered_subset_of($v, $x)", "is_ordered_subset_of($v, AETERM)", "value"
        }))
        {
            String bound = loadError(pair[0], "$x", "AETERM", "$v", "[\"A\"]");
            String inline = loadError(pair[1], "$x", "AETERM", "$v", "[\"A\"]");
            assertTrue(bound.contains(
                    "'s " + pair[2] + " operand must be a list, not the column" + " AETERM"),
                    bound);
            assertEquals(bound, inline, "one sentence for both spellings: " + pair[0]);
        }
        // a -- wildcard column and a dotted reference are columns too
        String wildcard = loadError("is_not_ordered_subset_of(--TERM, $v)", "$v", "[\"A\"]");
        assertTrue(wildcard.contains("not the column --TERM"), wildcard);
        String bareWildcard = loadError("is_not_ordered_subset_of($x, $v)", "$x", "--TERM", "$v",
                "[\"A\"]");
        assertTrue(bareWildcard.contains("not the column --TERM"), bareWildcard);
        // the control: a list binding and a list expression at both slots still load
        assertNull(load("is_not_ordered_subset_of($v, [\"A\", \"B\"])", "$v", "[\"A\"]")
                .getLoadError());
    }


    /**
     * Review r2 L2: a {@code $} holding a bare column as the contains family's {@code required}
     * operand is a per-row scalar, so its level sent it to the per-row-tokens branch, whose
     * non-list cells never fire — {@code not contains_all($src, $x)} loaded and never fired,
     * {@code contains_all($src, $x)} fired on every row. It is a load error now, at a Check, under
     * {@code not}, in the keyword spelling, through an alias and in a Check-less rule's binding —
     * red-first: each loaded clean. The inline bare word is the F14 refusal
     * ({@link #aBareWordAsTheRequiredOperandIsRefused}).
     */
    @Test
    @DisplayName("T2 a bare-column binding as contains_all's required operand is a load error")
    void aBareColumnBindingAsTheRequiredOperandIsRefused() throws Exception
    {
        for (String check : List.of("not contains_all($src, $x)", "contains_all($src, $x)",
                "not_contains_all($src, $x)", "not contains_all(source=$src, required=$x)",
                "not contains_all(AEDECOD, $x)"))
        {
            String error = loadError(check, "$src", "[\"A\"]", "$x", "AETERM");
            assertTrue(error.contains(
                    "cannot read `$x` as its required list: it holds the column" + " AETERM"),
                    check + " → " + error);
            assertTrue(error.contains("distinct(AETERM)"), error);
        }
        // through an alias, and a -- wildcard column
        String alias = loadError("not contains_all($src, $y)", "$src", "[\"A\"]", "$x", "AETERM",
                "$y", "$x");
        assertTrue(
                alias.contains(
                        "cannot read `$y` as its required list: it holds the column" + " AETERM"),
                alias);
        String wildcard = loadError("not contains_all($src, $x)", "$src", "[\"A\"]", "$x",
                "--TERM");
        assertTrue(wildcard.contains("it holds the column --TERM"), wildcard);
        // unit NC (owner 2026-10-21): a rule without a Check is a load error; the binding is
        // judged beside a Check that reads none of it
        String neutral = loadError(NEUTRAL_CHECK, "$src", "[\"A\"]", "$x", "AETERM", "$m",
                "not contains_all($src, $x)");
        assertTrue(neutral.contains("in the binding $m cannot read `$x` as its required list"),
                neutral);
        // the controls: a list binding, a per-row list producer (bound and inline) and a
        // dataset-level list of the column's values still load
        for (String[] ok : List.of(new String[]
        {
                "not contains_all($src, $r)", "$r", "[\"A\"]"
        }, new String[]
        {
                "not contains_all($src, $t)", "$t", "split_by(AETERM, \";\")"
        }, new String[]
        {
                "not contains_all($src, $d)", "$d", "distinct(AETERM)"
        }))
        {
            Rule r = load(ok[0], "$src", "[\"A\"]", ok[1], ok[2]);
            assertNull(r.getLoadError(), ok[0] + " with " + ok[1] + ": " + ok[2]);
        }
    }


    /**
     * F14 (owner, 2026-10-21: <i>"A bare word should always name a column. … I would expect
     * required to name a list, so I would agree to reject the writing in general and expect a list
     * at this parameter."</i>): a bare word at the contains family's {@code required} operand is a
     * column, and a column is no list — a load error written inline as it is held in a binding
     * (review r2 L2), positional and {@code required=} alike, in a Check and in a Check-less rule's
     * binding, each naming {@code distinct(X)}, {@code split_by(X, …)} and a list literal.
     * Red-first: the inline spellings loaded and read the text {@code "AETERM"} ({@code not
     * contains_all($src, AETERM)} fired on every row against {@code ["A"]}).
     */
    @Test
    @DisplayName("T2 F14 a bare word at contains_all's required operand is a load error, inline and bound alike")
    void aBareWordAsTheRequiredOperandIsRefused() throws Exception
    {
        for (String[] pair : List.of(new String[]
        {
                "not contains_all($src, AETERM)", "not contains_all($src, $x)"
        }, new String[]
        {
                "contains_all($src, AETERM)", "contains_all($src, $x)"
        }, new String[]
        {
                "not_contains_all($src, AETERM)", "not_contains_all($src, $x)"
        }, new String[]
        {
                "not contains_all($src, required=AETERM)", "not contains_all($src, required=$x)"
        }, new String[]
        {
                "not contains_all(source=$src, required=AETERM)",
                "not contains_all(source=$src, required=$x)"
        }, new String[]
        {
                "not contains_all(AEDECOD, AETERM)", "not contains_all(AEDECOD, $x)"
        }))
        {
            String inline = loadError(pair[0], "$src", "[\"A\"]");
            assertTrue(inline.contains(
                    "required operand must be a list of values, not the column" + " AETERM"),
                    pair[0] + " → " + inline);
            String bound = loadError(pair[1], "$src", "[\"A\"]", "$x", "AETERM");
            for (String advice : List.of("distinct(AETERM)", "split_by(AETERM, …)",
                    "a list literal of the values"))
            {
                assertTrue(inline.contains(advice), pair[0] + " → " + inline);
                assertTrue(bound.contains(advice), pair[1] + " → " + bound);
            }
        }
        String wildcard = loadError("not contains_all($src, --TERM)", "$src", "[\"A\"]");
        assertTrue(wildcard.contains("not the column --TERM"), wildcard);
        assertTrue(wildcard.contains("distinct(--TERM)"), wildcard);
        // a binding beside a Check that reads none of it: the same refusal as read by the Check
        // (r2fix N2); without a Check the rule is a load error (unit NC, owner 2026-10-21)
        String neutral = loadError(NEUTRAL_CHECK, "$src", "[\"A\"]", "$m",
                "not contains_all($src, AETERM)");
        assertEquals(loadError("$m", "$src", "[\"A\"]", "$m", "not contains_all($src, AETERM)"),
                neutral);
        assertTrue(neutral.contains("not the column AETERM"), neutral);
        assertNoCheck(loadError(null, "$src", "[\"A\"]", "$m", "not contains_all($src, AETERM)"));
        // the controls: the shapes the advice names load, inline
        for (String ok : List.of("not contains_all($src, distinct(AETERM))",
                "not contains_all($src, split_by(AETERM, \";\"))",
                "not contains_all($src, [\"AETERM\"])",
                "not contains_all($src, keys=[\"AETERM\"])"))
        {
            assertNull(load(ok, "$src", "[\"A\"]").getLoadError(), ok);
        }
        // BW (owner 2026-10-21): keys= takes values, and a bare word is never text
        String keysBare = loadError("not contains_all($src, keys=[AETERM])", "$src", "[\"A\"]");
        assertTrue(keysBare.contains("write keys=[\"AETERM\"]"), keysBare);
    }


    private static String loadError(@Nullable String check, String... bindings) throws Exception
    {
        Rule r = load(check, bindings);
        assertNotNull(r.getLoadError(), (check == null ? "(Check-less)" : check) + " must refuse");
        return r.getLoadError();
    }


    @Test
    @DisplayName("T2 negative controls: a string, a positional string key and a computed binding keep their refusals")
    void aStringOrAComputedBindingKeepsItsRefusal() throws Exception
    {
        String string = loadError("has_mixed_emptiness_within_group($x, group=[USUBJID])", "$x",
                "\"AETERM\"");
        assertTrue(string.contains("takes a column reference, not string"), string);
        String key = loadError("is_unique_relationship(AETERM, $k)", "$k", "\"AEDECOD\"");
        assertTrue(key.contains("takes a column, not the binding $k"), key);
        assertTrue(key.contains("spliced through keys=[$k]"), key);
        String computed = loadError("has_mixed_emptiness_within_group($x, group=[USUBJID])", "$x",
                "upper(AETERM)");
        assertTrue(computed.contains("takes a column reference, not string"), computed);
        String list = loadError("has_multiple_values_for($x, AEDECOD)", "$x", "[AETERM, AEDECOD]");
        assertTrue(list.contains("holds column names"), list);
    }


    @Test
    @DisplayName("T2 both paths: a binding beside a Check that reads none of it and stage A's per-call path move the name")
    void bothPathsMoveTheName() throws Exception
    {
        // a binding beside a Check that reads none of it, reading the strict reader (a rule
        // without a Check is a load error since unit NC, owner 2026-10-21)
        Rule neutral = load(NEUTRAL_CHECK, "$x", "AETERM", "$m",
                "has_mixed_emptiness_within_group($x, group=[USUBJID])");
        assertNull(neutral.getLoadError(), neutral.getLoadError());
        // review r2 fix N1: the level judgement of such a binding judges the moved form — a
        // bare-column $x as a set operator's source is the inline column there, not the per-row
        // level refusal (red-first: "cannot read the per-row source operand `$x`")
        Rule source = load(NEUTRAL_CHECK, "$x", "AETERM", "$y", "[\"A\"]", "$m",
                "not contains_all($x, $y)");
        assertNull(source.getLoadError(), source.getLoadError());
        assertNull(load(NEUTRAL_CHECK, "$y", "[\"A\"]", "$m", "not contains_all(AETERM, $y)")
                .getLoadError(), "the inline twin");
        // the stage-A-walked Check reading the same binding (per-call probe + loader)
        alike("$m == true", "has_mixed_emptiness_within_group(AETERM, group=[USUBJID])",
                Set.of(1L, 2L), "$x", "AETERM", "$m",
                "has_mixed_emptiness_within_group($x, group=[USUBJID])");
    }
}
