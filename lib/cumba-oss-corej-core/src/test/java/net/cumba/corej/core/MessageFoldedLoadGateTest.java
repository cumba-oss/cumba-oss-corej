package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import net.cumba.corej.core.model.Rule;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-present-empty-column-fold} §4.3 load-time checks, each with a planted fixture that
 * must red it (pre-go finding 7): R2 (a) no foldable leaf — widened by
 * {@code PLAN-message-folded-corpus-alignment} P2 to "can never fold OR collapse" —, (b) a
 * non-Record Sensitivity ({@code Dataset} / {@code Group} / {@code Study}), (c) a variable-cursor
 * domain; an unread {@code Keep_Row_Findings} entry; and D10's load error with a hint for the
 * retired {@code var_is_null} (and, runbook W4 MA6, a retired metadata alias). A clean opted-in
 * rule is the positive control.
 */
class MessageFoldedLoadGateTest
{

    private static Rule load(String members) throws IOException
    {
        String json = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"T-MF\"}," + members + "}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("x");
        assertNotNull(rule, "the fixture must bind");
        return rule;
    }


    private static String record(String check, String outcomeExtra)
    {
        return "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}},"
                + "\"Check\":{\"expression\":\"" + check + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"AEBDSYCD\"]"
                + outcomeExtra + "}";
    }

    private static final String FOLDED = ",\"Message_Folded\":\"folded\"";

    @Test
    void anOptedInRecordRuleWithAPlainEmptyLeafLoadsClean() throws IOException
    {
        Rule rule = load(record("not empty(AEBODSYS) and empty(--BDSYCD)",
                FOLDED + ",\"Keep_Row_Findings\":[\"--BDSYCD\"]"));
        assertNull(rule.getLoadError(), rule.getLoadError());
        assertNull(load(record("empty(AEBDSYCD)", "")).getLoadError(),
                "no key, no gate (positive control)");
        assertNull(
                load(record("empty(AEBDSYCD)", ",\"Keep_Row_Findings\":[\"AEBDSYCD\"]"))
                        .getLoadError(),
                "Keep_Row_Findings without Message_Folded is inert, not an error");
    }


    @Test
    void r2aWidenedToP2ARuleThatCanNeverFoldOrCollapseIsALoadError() throws IOException
    {
        // PLAN-message-folded-corpus-alignment P2 (V5): an absent-only rule whose read column is
        // ungated CAN fold on an absent column — accepted (C7's R2 (a) refused it).
        assertNull(load(record("AEBDSYCD != \\\"X\\\"", FOLDED)).getLoadError(),
                "ungated AEBDSYCD may be absent: the absent fold can decide the rule");
        // Gated everywhere and no collapsible leaf: nothing can fold or collapse.
        String error = load(
                "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}},"
                        + "\"Requirements\":{\"Variables\":{\"All\":[\"AEBDSYCD\"]}},"
                        + "\"Check\":{\"expression\":\"AEBDSYCD != \\\"X\\\"\"},"
                        + "\"Outcome\":{\"Message\":\"m\"" + FOLDED + "}").getLoadError();
        assertNotNull(error);
        assertTrue(error.contains("[T-MF]") && error.contains("Message_Folded")
                && error.contains("can never fold or collapse")
                && error.contains("no empty-family leaf"), error);
        String excluded = load(
                "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}},"
                        + "\"Requirements\":{\"Variables\":{\"All\":[\"AEBDSYCD\"]}},"
                        + "\"Check\":{\"expression\":\"empty(AEBDSYCD)\"},"
                        + "\"Outcome\":{\"Message\":\"m\"" + FOLDED
                        + ",\"Keep_Row_Findings\":[\"AEBDSYCD\"]}").getLoadError();
        assertNotNull(excluded);
        assertTrue(excluded.contains("outside Keep_Row_Findings"), excluded);
        assertNull(
                load(record("empty(AEBDSYCD)", FOLDED + ",\"Keep_Row_Findings\":[\"AEBDSYCD\"]"))
                        .getLoadError(),
                "the same rule ungated folds on an absent AEBDSYCD: accepted");
    }


    /**
     * Fold 1 of {@code PLAN-corej-landing-engine-gaps} (review R-ENG L1): a rule whose only
     * {@code empty}-family leaf sits inside {@code referenced_record_count}'s {@code filter=} has
     * no collapsible leaf — the filter reads the REFERENCED dataset — and, with every column the
     * evaluated row reads gated, nothing can fold either: the R2 (a) / P2 load error. Red-first:
     * before the fold the filter's leaf counted as a collapsible primary leaf and the rule loaded
     * clean. {@code SPDEVID} stays ungated: since {@code PLAN-fold-lint-foreign-filter-columns}
     * (D-F1) the filter's columns are no read of the evaluated dataset, so they cannot carry P2
     * either (red before that change: the ungated foreign {@code SPDEVID} let the rule load).
     */
    @Test
    void aLeafInsideAReferencedRecordCountFilterIsNoCollapsibleLeaf() throws IOException
    {
        String error = load(
                "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"ADDEV\"]}},"
                        + "\"Requirements\":{\"Variables\":{\"All\":[\"USUBJID\",\"SRCDOM\",\"SRCSEQ\"]}},"
                        + "\"Check\":{\"expression\":\"referenced_record_count(SRCDOM, SRCSEQ,"
                        + " key_variable=[\\\"ASEQ\\\"], keys=[USUBJID], filter=(empty(SPDEVID))) == 0\"},"
                        + "\"Outcome\":{\"Message\":\"m\"" + FOLDED + "}").getLoadError();
        assertNotNull(error, "the filter's SPDEVID is a column of the REFERENCED dataset: neither"
                + " a collapsible leaf nor a read P2 can fold on");
        assertTrue(error.contains("can never fold or collapse")
                && error.contains("no empty-family leaf"), error);
    }


    /**
     * The sibling of {@link #aLeafInsideAReferencedRecordCountFilterIsNoCollapsibleLeaf}
     * ({@code PLAN-fold-lint-foreign-filter-columns}): skipping a foreign reader's filter does not
     * blind P2 to the evaluated row's own reads — an ungated primary column in a leaf beside it
     * ({@code AVAL}) may be absent, so the absent fold can decide the rule and it loads clean.
     */
    @Test
    void anUngatedPrimaryReadBesideAForeignFilterStillCarriesP2() throws IOException
    {
        Rule rule = load(
                "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"ADDEV\"]}},"
                        + "\"Requirements\":{\"Variables\":{\"All\":[\"USUBJID\",\"SRCDOM\",\"SRCSEQ\"]}},"
                        + "\"Check\":{\"expression\":\"referenced_record_count(SRCDOM, SRCSEQ,"
                        + " key_variable=[\\\"ASEQ\\\"], keys=[USUBJID], filter=(empty(SPDEVID))) == 0"
                        + " and AVAL > 0\"}," + "\"Outcome\":{\"Message\":\"m\"" + FOLDED + "}");
        assertNull(rule.getLoadError(), rule.getLoadError());
    }


    /**
     * Review LOW (2026-10-31, taken by precedent into {@code PLAN-engine-limits-unowned}): the left
     * side of a sided {@code group=} member is a read of the evaluated dataset. An ungated
     * {@code ACTARMCD} may be absent, so the absent fold can decide the rule and it loads clean.
     * Red before the fix: the sided literal read as no column, so P2 saw no ungated read and the
     * rule was refused as never folding.
     */
    @Test
    void aSidedGroupMembersLeftSideCarriesP2() throws IOException
    {
        Rule rule = load(
                "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"DM\"]}},"
                        + "\"Check\":{\"expression\":\"record_count(domain=\\\"TA\\\","
                        + " group=[{left: ACTARMCD, right: ARMCD}]) == 0\"},"
                        + "\"Outcome\":{\"Message\":\"m\"" + FOLDED + "}");
        assertNull(rule.getLoadError(), rule.getLoadError());
    }


    /**
     * The sibling: with the left side gated by {@code Requirements.Variables}, nothing the Check
     * reads can be absent and there is no {@code empty}-family leaf — the P2 load error stands; the
     * right side ({@code ARMCD}, the grouped dataset's) is no read and needs no gate.
     */
    @Test
    void aGatedSidedLeftSideLeavesNothingToFold() throws IOException
    {
        String error = load(
                "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"DM\"]}},"
                        + "\"Requirements\":{\"Variables\":{\"All\":[\"ACTARMCD\"]}},"
                        + "\"Check\":{\"expression\":\"record_count(domain=\\\"TA\\\","
                        + " group=[{left: ACTARMCD, right: ARMCD}]) == 0\"},"
                        + "\"Outcome\":{\"Message\":\"m\"" + FOLDED + "}").getLoadError();
        assertNotNull(error, "ACTARMCD is gated and ARMCD is the grouped dataset's: nothing folds");
        assertTrue(error.contains("can never fold or collapse"), error);
    }


    @Test
    void r2bNonRecordSensitivityIsALoadError() throws IOException
    {
        String dataset = load(
                "\"Sensitivity\":\"Dataset\"," + "\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}},"
                        + "\"Check\":{\"expression\":\"empty(AEBDSYCD)\"},"
                        + "\"Outcome\":{\"Message\":\"m\"" + FOLDED + "}").getLoadError();
        assertNotNull(dataset);
        assertTrue(dataset.contains("RECORD-level") && dataset.contains("Dataset"), dataset);

        String group = load("\"Sensitivity\":\"Group\",\"Grouping\":{\"Variables\":[\"USUBJID\"]},"
                + "\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}},"
                + "\"Check\":{\"expression\":\"empty(AEBDSYCD)\"},"
                + "\"Outcome\":{\"Message\":\"m\"" + FOLDED + "}").getLoadError();
        assertNotNull(group);
        assertTrue(group.contains("RECORD-level") && group.contains("Group"), group);

        String study = load(
                "\"Sensitivity\":\"Study\"," + "\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
                        + "\"Check\":{\"expression\":\"empty(AEBDSYCD)\"},"
                        + "\"Outcome\":{\"Message\":\"m\"" + FOLDED + "}").getLoadError();
        assertNotNull(study);
        assertTrue(study.contains("RECORD-level") && study.contains("Study"), study);
    }


    @Test
    void r2cAVariableCursorCheckIsALoadError() throws IOException
    {
        String error = load(record("empty(AEBDSYCD) and varname() == \\\"AEBDSYCD\\\"", FOLDED))
                .getLoadError();
        assertNotNull(error);
        assertTrue(error.contains("variable cursor"), error);
    }


    @Test
    void anUnreadKeepRowFindingsEntryIsALoadError() throws IOException
    {
        String error = load(
                record("empty(AEBDSYCD)", FOLDED + ",\"Keep_Row_Findings\":[\"AETERM\"]"))
                        .getLoadError();
        assertNotNull(error);
        assertTrue(error.contains("Keep_Row_Findings") && error.contains("'AETERM'")
                && error.contains("does not read"), error);
    }


    @Test
    void theRetiredVarIsNullIsALoadErrorWithAHint() throws IOException
    {
        String error = load(record("var_is_null(AEBDSYCD)", "")).getLoadError();
        assertNotNull(error, "D10: no alias");
        assertTrue(error.contains("retired function 'var_is_null': renamed to var_is_empty"),
                error);
        assertNull(load(record("var_is_empty(AEBDSYCD)", "")).getLoadError(),
                "the new name loads (control)");
    }


    /**
     * Runbook W4 MA6: the reference twin of the retired call name — a metadata alias in a Check is
     * the rule's load error with its accessor spelling, through the same per-rule channel.
     */
    @Test
    void aRetiredMetadataAliasIsALoadErrorWithAHint() throws IOException
    {
        String error = load(record("dataset_name == \\\"AE\\\"", "")).getLoadError();
        assertNotNull(error, "MA6: no alias in an expression");
        assertTrue(error.contains("retired operand 'dataset_name'")
                && error.contains("write ds_name() (same value)"), error);
        assertNull(load(record("ds_name() == \\\"AE\\\"", "")).getLoadError(),
                "the accessor spelling loads (control)");
    }
}
