package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import org.junit.jupiter.api.Test;

/**
 * Runbook W8 ({@code PLAN-retire-operation-surface} D-W8-6 / D-W8-7): R1 on the pre-existing
 * compiler-dispatched readers. Until W8 {@code ExprCompiler.groupOperandName} read a quoted
 * {@code "X"} as the column {@code X} — the one place on the function surface where a string
 * literal was still a name (runbook §7) — and the {@code is_sorted_by} sort-key descriptor
 * <em>required</em> the quoted form ({@code asc("X")}). A quoted name is a string, never a column
 * (R1, owner 2026-09-22: no compatibility arm), so both now fail to load naming the bare spelling.
 * And the optional {@code within} of {@code has_multiple_values_for} was bound positionally and
 * silently ignored (the same shape as L-12's positional {@code keep_missings}); it is a load error
 * naming the keyword.
 */
class StrictColumnOperandTest
{

    @Test
    void aQuotedSortKeyIsALoadErrorNamingTheBareSpelling() throws Exception
    {
        Rule rule = load("not is_sorted_by(SEQ, by=[asc(\\\"STDTC\\\")], within=USUBJID)");
        assertNotNull(rule.getLoadError(),
                "asc(\"STDTC\") must not load: a quoted name is a string");
        assertTrue(rule.getLoadError().contains("asc(STDTC)"), rule.getLoadError());
    }


    @Test
    void aQuotedGroupOperandIsALoadErrorNamingTheBareSpelling() throws Exception
    {
        for (String check : List.of("has_same_values(\\\"AESEV\\\")",
                "has_multiple_values_for(\\\"COHORTN\\\", COHORT)",
                "has_multiple_values_for(COHORTN, COHORT, within=[\\\"USUBJID\\\"])",
                "is_inconsistent_across_dataset(AESEV, keys=[\\\"USUBJID\\\"])",
                "present_on_multiple_rows_within(AETERM, within=\\\"USUBJID\\\")"))
        {
            Rule rule = load(check);
            assertNotNull(rule.getLoadError(), check + " must not load: a quoted name is a string");
            assertTrue(rule.getLoadError().contains("a quoted name is a string, never a column"),
                    check + " → " + rule.getLoadError());
        }
    }


    @Test
    void aPositionalWithinOnHasMultipleValuesForIsALoadError() throws Exception
    {
        // The second spelling is the combined review's W8 M1: a keyword keep_missings= used to
        // skip the positional check (it ran only when keep_missings= was absent), so the call
        // loaded and ran UNGROUPED.
        for (String check : List.of("has_multiple_values_for(COHORTN, COHORT, USUBJID)",
                "has_multiple_values_for(COHORTN, COHORT, USUBJID, keep_missings=true)"))
        {
            Rule rule = load(check);
            assertNotNull(rule.getLoadError(),
                    check + " must not load: its within would be bound and silently ignored");
            assertTrue(rule.getLoadError().contains(
                    "`within` on has_multiple_values_for is read by keyword only — write within=USUBJID"),
                    check + " → " + rule.getLoadError());
        }
    }


    @Test
    void aMultiColumnWithinOnIsSortedByIsALoadError() throws Exception
    {
        // Combined review of runbook W2–W8, round 2 (corpus M4): the plan reads ONE within
        // column, and a multi-element list used to compile to within=null — the call loaded and
        // ran UNGROUPED, chaining one subject's last row to the next subject's first.
        Rule rule = load("not is_sorted_by(SEQ, by=[asc(STDTC)], within=[STUDYID, USUBJID])");
        assertNotNull(rule.getLoadError(), "a two-column within= must not load");
        assertTrue(rule.getLoadError().contains("is_sorted_by's within= takes one column"),
                rule.getLoadError());
    }


    @Test
    void anEmptyWithinOnIsSortedByIsALoadError() throws Exception
    {
        // Combined review of runbook W2–W8, confirmation look L-b: `within=[]` compiled to no
        // within — the call loaded and ran UNGROUPED — where the two other single-column readers
        // (present_on_multiple_rows_within, has_next_corresponding_record) refuse size() != 1.
        Rule rule = load("not is_sorted_by(SEQ, by=[asc(STDTC)], within=[])");
        assertNotNull(rule.getLoadError(), "an empty within= must not load");
        assertTrue(rule.getLoadError().contains("is_sorted_by's within= takes one column"),
                rule.getLoadError());
    }


    @Test
    void theBareSpellingsLoad() throws Exception
    {
        for (String check : List.of("not is_sorted_by(SEQ, by=[asc(STDTC)], within=USUBJID)",
                "not is_sorted_by(SEQ, by=[asc(STDTC)], within=[USUBJID])",
                "not is_sorted_by(--SEQ, by=[asc(--STDTC), desc(--ENDTC)], within=USUBJID)",
                "has_same_values(AESEV)", "has_multiple_values_for(COHORTN, COHORT)",
                "has_multiple_values_for(COHORTN, COHORT, within=USUBJID)",
                "has_multiple_values_for(COHORTN, COHORT, within=[USUBJID, [VISIT, VISITNUM]])",
                "is_inconsistent_across_dataset(AESEV, keys=[USUBJID])",
                "present_on_multiple_rows_within(AETERM, within=USUBJID)"))
        {
            Rule rule = load(check);
            assertNull(rule.getLoadError(), check + " → " + rule.getLoadError());
        }
    }


    /**
     * W4 review LOW-1 (PACK H fold): the two {@code within=} size refusals above reach an INLINE
     * Check too. Stage A compiles a binding and reports the compiler's refusal as the load error,
     * but an inline Check's compiler refusal only DEGRADES the rule, so until the fold
     * {@code is_sorted_by(…, within=[])} and a two-column {@code within=} loaded clean inline and
     * ran ungrouped; the tailored reader ({@code SortKeys.checkSortKeyCall}) now refuses them with
     * the compiler's message on every path.
     */
    @Test
    void anEmptyOrMultiColumnWithinOnIsSortedByIsALoadErrorInAnInlineCheck() throws Exception
    {
        for (String check : List.of("not is_sorted_by(SEQ, by=[asc(STDTC)], within=[])",
                "not is_sorted_by(SEQ, by=[asc(STDTC)], within=[STUDYID, USUBJID])"))
        {
            Rule rule = loadInline(check);
            assertNotNull(rule.getLoadError(), check + " must not load inline either");
            assertTrue(rule.getLoadError().contains("is_sorted_by's within= takes one column"),
                    rule.getLoadError());
        }
        // the control: the one-column spellings load inline as they do in a binding
        for (String check : List.of("not is_sorted_by(SEQ, by=[asc(STDTC)], within=USUBJID)",
                "not is_sorted_by(SEQ, by=[asc(STDTC)], within=[USUBJID])"))
        {
            assertNull(loadInline(check).getLoadError(), check);
        }
    }


    /**
     * W4 review LOW-1, the sibling measurement: the two other single-column {@code within=} readers
     * refuse a two-column list in the compiler only ({@code singleColumnMembers}); their tailored
     * reader ({@code SortKeys.checkSingleKeyCall}) reads {@code by=}. Measured here inline.
     */
    @Test
    void theSiblingSingleColumnWithinReadersRefuseAListInlineToo() throws Exception
    {
        Rule sibling = loadInline(
                "present_on_multiple_rows_within(AETERM, within=[STUDYID, USUBJID])");
        assertNotNull(sibling.getLoadError(), "present_on_multiple_rows_within must not load");
        assertTrue(sibling.getLoadError().contains("requires a single within column"),
                sibling.getLoadError());
        // G-401 (ENG-D27): has_next_corresponding_record's list is a composite key and loads;
        // only an empty list is refused
        assertNull(loadInline("not has_next_corresponding_record(AEENDTC, AESTDTC, by=AESEQ,"
                + " within=[STUDYID, USUBJID])").getLoadError());
        Rule empty = loadInline(
                "not has_next_corresponding_record(AEENDTC, AESTDTC, by=AESEQ, within=[])");
        assertNotNull(empty.getLoadError());
        assertTrue(empty.getLoadError().contains("requires at least one within column"),
                empty.getLoadError());
    }


    private static Rule loadInline(String check) throws Exception
    {
        String pkg = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"W8-STRICT\"},\"Sensitivity\":\"Record\","
                + "\"Check\":{\"expression\":\"" + check + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        Rule rule = RulePackageLoader.loadFromString(pkg).getRules().get("x");
        assertNotNull(rule, "the rule parses");
        return rule;
    }


    private static Rule load(String check) throws Exception
    {
        String pkg = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"W8-STRICT\"},"
                + "\"Bindings\":[{\"name\":\"$p\",\"expression\":\"" + check + "\"}],"
                + "\"Check\":{\"expression\":\"$p == true\"},"
                + "\"Outcome\":{\"Message\":\"m\"}}}}";
        Rule rule = RulePackageLoader.loadFromString(pkg).getRules().get("x");
        assertNotNull(rule, "the rule parses");
        return rule;
    }

}
