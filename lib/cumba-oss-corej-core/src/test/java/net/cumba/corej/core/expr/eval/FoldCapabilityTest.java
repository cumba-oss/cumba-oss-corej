package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.stream.Stream;
import net.cumba.corej.core.ExprNesting;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.RuleSpecialiser;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ExpressionPrinter;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.typed.TypeExpectations;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * {@link FoldCapability} — {@code PLAN-message-folded-corpus-alignment} rows 1 and 6: the P2 load
 * gate per shape (accept / refuse), {@code mayAbsentFold} against the gate, the moved R2 classifier
 * and {@code Keep_Row_Findings} check, the walks, and the P5 census — per shape, with enumerated
 * dataset-constant leaves, and as a property over random Kleene trees: the fold's verdict on
 * <em>every</em> subset of absent columns is bounded by the all-absent census.
 */
class FoldCapabilityTest
{

    private static Rule load(String members) throws IOException
    {
        String json = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"T-FC\"}," + members + "}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("x");
        assertNotNull(rule, "the fixture must bind");
        return rule;
    }


    /**
     * A Record rule on AE with the given Check, Requirements block (or empty) and Outcome extras.
     */
    private static Rule record(String check, String requirements, String outcomeExtra)
        throws IOException
    {
        return load("\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}},"
                + (requirements.isEmpty() ? ""
                        : "\"Requirements\":{\"Variables\":" + requirements + "},")
                + "\"Check\":{\"expression\":\"" + check + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"AETERM\"]" + outcomeExtra
                + "}");
    }

    private static final String FOLDED = ",\"Message_Folded\":\"folded\"";

    // ---- P2: the load gate -------------------------------------------------------------------

    @Test
    void anAbsentOnlyRuleWithAnUngatedReadIsAccepted() throws IOException
    {
        Rule rule = record("AEBDSYCD != \\\"X\\\"", "", FOLDED);
        assertNull(rule.getLoadError(), rule.getLoadError());
        assertTrue(FoldCapability.mayAbsentFold(rule));
        assertFalse(FoldCapability.collapsible(rule), "no empty-family leaf: fold only (V5)");
        assertEquals(List.of(), FoldCapability.refusals(rule));
    }


    @Test
    void anAbsentOnlyRuleWhoseEveryReadIsGatedIsRefused() throws IOException
    {
        Rule rule = record("AEBDSYCD != \\\"X\\\" and --TERM == \\\"y\\\"",
                "{\"All\":[\"aebdsycd\",\"--TERM\"]}", FOLDED);
        String error = rule.getLoadError();
        assertNotNull(error, "every read column is required present: nothing can be absent");
        assertTrue(error.contains("can never fold or collapse")
                && error.contains("required present by Requirements.Variables"), error);
        assertFalse(FoldCapability.mayAbsentFold(rule));
    }


    @Test
    void aOneMemberAnyGroupGuaranteesPresenceButALargerOneDoesNot() throws IOException
    {
        Rule one = record("AEBDSYCD != \\\"X\\\"", "{\"Any\":[[\"AEBDSYCD\"]]}", "");
        assertFalse(FoldCapability.mayAbsentFold(one), "Any with one member is All");
        Rule two = record("AEBDSYCD != \\\"X\\\"", "{\"Any\":[\"AEBDSYCD\",\"AETERM\"]}", "");
        assertTrue(FoldCapability.mayAbsentFold(two), "either may be absent");
        assertEquals(Set.of("AEBDSYCD"), FoldCapability.guaranteedPresent(one, null));
        assertEquals(Set.of(), FoldCapability.guaranteedPresent(two, null));
        Rule templated = record("empty(--BDSYCD)", "{\"All\":[\"--BDSYCD\"]}", "");
        assertEquals(Set.of("--BDSYCD"), FoldCapability.guaranteedPresent(templated, null));
        assertEquals(Set.of("AEBDSYCD"), FoldCapability.guaranteedPresent(templated, "AE"));
    }


    /**
     * {@code PLAN-bugfix-engine-leftovers} EB3 (G-25): a typed gate entry guarantees its COLUMN —
     * {@code AEBDSYCD:N} demands {@code AEBDSYCD} present and numeric, so the column the Check
     * reads is guaranteed and nothing can be absent. Until EB3 the tag stayed on the guaranteed
     * name, so the typed twin of {@link #anAbsentOnlyRuleWhoseEveryReadIsGatedIsRefused} loaded
     * with a {@code Message_Folded} that can never apply.
     */
    @Test
    void aTypedGateEntryGuaranteesItsColumnWithoutTheTag() throws IOException
    {
        Rule typed = record("AEBDSYCD != \\\"X\\\" and --TERM == \\\"y\\\"",
                "{\"All\":[\"AEBDSYCD:N\",\"--TERM:C\"]}", FOLDED);
        assertEquals(Set.of("AEBDSYCD", "--TERM"), FoldCapability.guaranteedPresent(typed, null));
        assertEquals(Set.of("AEBDSYCD", "AETERM"), FoldCapability.guaranteedPresent(typed, "AE"));
        assertFalse(FoldCapability.mayAbsentFold(typed), "both read columns are gated, typed");
        String error = typed.getLoadError();
        assertNotNull(error, "a typed gate guarantees presence as an untyped one does");
        assertTrue(error.contains("can never fold or collapse"), error);
        // the long tag spellings, an Any one-member group, a qualified entry and a spaced tag
        Rule spelled = record("AEBDSYCD != \\\"X\\\"", "{\"Any\":[[\"AEBDSYCD :Num\"]]}", "");
        assertEquals(Set.of("AEBDSYCD"), FoldCapability.guaranteedPresent(spelled, null));
        assertFalse(FoldCapability.mayAbsentFold(spelled));
        Rule qualified = record("AEBDSYCD != \\\"X\\\"", "{\"All\":[\"AEBDSYCD\",\"DM.ARM:Char\"]}",
                "");
        assertEquals(Set.of("AEBDSYCD", "DM.ARM"),
                FoldCapability.guaranteedPresent(qualified, null));
    }


    @Test
    void aPresencePredicateArgumentIsNotARead() throws IOException
    {
        Rule rule = record("var_exists(AEBDSYCD) and empty(--TERM)", "{\"All\":[\"--TERM\"]}", "");
        assertFalse(FoldCapability.mayAbsentFold(rule),
                "var_exists names AEBDSYCD, it does not read it; --TERM is gated");
        Expr check = ((CheckConditionExpression) rule.getCheck()).expr();
        assertEquals(Set.of("--TERM"), FoldCapability.readColumnNames(check));
        assertEquals(Set.of("AEBDSYCD", "--TERM"), FoldCapability.referencedColumnNames(check));
    }

    /**
     * One row of {@link #foreignReaderReads}: a Check, the columns it reads on the evaluated
     * dataset ({@code readColumnNames}) and every column it names ({@code referencedColumnNames},
     * D-F2: unchanged by the foreign-part skip).
     */
    record ForeignRead(String check, Set<String> reads, Set<String> referenced)
    {

        @Override
        public String toString()
        {
            return check;
        }
    }

    /**
     * {@code PLAN-fold-lint-foreign-filter-columns} D-F1: a foreign reader's own columns are no
     * read of the evaluated dataset — every argument of a {@code domain=} call but {@code group=};
     * {@code referenced_record_count}'s {@code filter=}; {@code referenced_key_is_unique}'s keys,
     * keyword or positional. The rows without {@code domain=} and the primary arguments of the
     * referenced readers guard against skipping the whole call.
     */
    static Stream<ForeignRead> foreignReaderReads()
    {
        return Stream.of(
                new ForeignRead("record_count(domain=SP, filter=empty(SPDEVID)) > 0", Set.of(),
                        Set.of("SP", "SPDEVID")),
                new ForeignRead(
                        "read_value(TSVAL, domain=TS, filter=(TSPARMCD == \"SSTDTC\"),"
                                + " mode=\"FIRST\") == \"X\"",
                        Set.of(), Set.of("TSVAL", "TS", "TSPARMCD")),
                new ForeignRead("record_count(domain=AE, group=[USUBJID], filter=(AESER == \"Y\"))"
                        + " == 0", Set.of("USUBJID"), Set.of("AE", "USUBJID", "AESER")),
                new ForeignRead("distinct(AETERM, domain=AE, group=[USUBJID]) == \"X\"",
                        Set.of("USUBJID"), Set.of("AETERM", "AE", "USUBJID")),
                new ForeignRead(
                        "referenced_record_count(SRCDOM, SRCSEQ, key_variable=[\"ASEQ\"],"
                                + " keys=[USUBJID], filter=(empty(SPDEVID))) == 0",
                        Set.of("SRCDOM", "SRCSEQ", "USUBJID"),
                        Set.of("SRCDOM", "SRCSEQ", "USUBJID", "SPDEVID")),
                new ForeignRead(
                        "referenced_key_is_unique(RDOMAIN, keep_missings=false,"
                                + " key_variable=IDVAR, keys=[USUBJID]) == false",
                        Set.of("RDOMAIN", "IDVAR"), Set.of("RDOMAIN", "IDVAR", "USUBJID")),
                new ForeignRead("referenced_key_is_unique(RDOMAIN, IDVAR, [USUBJID]) == false",
                        Set.of("RDOMAIN", "IDVAR"), Set.of("RDOMAIN", "IDVAR", "USUBJID")),
                // a SIDED group= member: its left side is read on the evaluated dataset, its
                // right side is the grouped (foreign) dataset's column (review LOW, 2026-10-31:
                // the sided literal read as no column at all)
                new ForeignRead(
                        "record_count(domain=\"TA\", group=[{left: ACTARMCD, right: ARMCD}]) == 0",
                        Set.of("ACTARMCD"), Set.of("ACTARMCD", "ARMCD")),
                new ForeignRead(
                        "sequence(ETCD, domain=\"TA\", group=[{left: ACTARMCD, right:"
                                + " ARMCD}, USUBJID], by=[asc(TAETORD)]) == \"X\"",
                        Set.of("ACTARMCD", "USUBJID"),
                        Set.of("ETCD", "ACTARMCD", "ARMCD", "USUBJID", "TAETORD")),
                // ✓ guards (green before and after): no domain=, so the filter reads the
                // evaluated dataset
                new ForeignRead("record_count(filter=(AESER == \"Y\")) == 0", Set.of("AESER"),
                        Set.of("AESER")),
                new ForeignRead("distinct(AETERM, group=[USUBJID]) == \"X\"",
                        Set.of("AETERM", "USUBJID"), Set.of("AETERM", "USUBJID")));
    }


    @ParameterizedTest
    @MethodSource("foreignReaderReads")
    void aForeignReadersOwnColumnsAreNoReadOfTheEvaluatedDataset(ForeignRead row)
    {
        Expr e = CheckExpressionParser.parse(row.check());
        assertEquals(row.reads(), FoldCapability.readColumnNames(e), "reads");
        assertEquals(row.referenced(), FoldCapability.referencedColumnNames(e),
                "referencedColumnNames is unchanged (D-F2)");
    }


    @Test
    void aCollapsibleRuleIsAcceptedWhateverItsGate() throws IOException
    {
        Rule rule = record("empty(AEBDSYCD)", "{\"All\":[\"AEBDSYCD\"]}", FOLDED);
        assertNull(rule.getLoadError(), rule.getLoadError());
        assertTrue(FoldCapability.collapsible(rule));
        assertFalse(FoldCapability.mayAbsentFold(rule));
    }


    @Test
    void nonRecordAndVariableCursorStayRefused() throws IOException
    {
        Rule dataset = load(
                "\"Sensitivity\":\"Dataset\",\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}},"
                        + "\"Check\":{\"expression\":\"AEBDSYCD != \\\"X\\\"\"},"
                        + "\"Outcome\":{\"Message\":\"m\"" + FOLDED + "}");
        assertNotNull(dataset.getLoadError());
        assertTrue(dataset.getLoadError().contains("RECORD-level"), dataset.getLoadError());
        Rule cursor = record("AEBDSYCD != \\\"X\\\" and varname() == \\\"AETERM\\\"", "", FOLDED);
        assertNotNull(cursor.getLoadError());
        assertTrue(cursor.getLoadError().contains("variable cursor"), cursor.getLoadError());
    }


    @Test
    void keepRowFindingsMustNameAColumnTheCheckReads() throws IOException
    {
        Rule rule = record("empty(AEBDSYCD)", "", FOLDED + ",\"Keep_Row_Findings\":[\"AETERM\"]");
        List<String> errors = FoldCapability.keepRowFindingsErrors(rule);
        assertEquals(1, errors.size(), errors.toString());
        assertTrue(errors.getFirst().contains("'AETERM'"), errors.getFirst());
        assertTrue(
                FoldCapability
                        .keepRowFindingsErrors(record("empty(--BDSYCD) and DM.ARMCD == \\\"x\\\"",
                                "", FOLDED + ",\"Keep_Row_Findings\":[\"--bdsycd\",\"DM.ARMCD\"]"))
                        .isEmpty(),
                "compared as written, case-insensitively, dotted included");
    }


    @Test
    void plainColumnLeafNamesTakeOnlyEmptyFamilyLeavesOverPlainReferences()
    {
        Set<String> names = FoldCapability.plainColumnLeafNames(CheckExpressionParser.parse(
                "not empty(A) and is_missing(--B) and not empty(DM.C) and not empty($d) and E != \"\""
                        + " and not empty(F) and any(joined(empty(G)))"));
        assertEquals(Set.of("A", "--B", "F"), names, names.toString());
    }

    // ---- P5: the census ----------------------------------------------------------------------


    /** The census of a Record rule on AE: specialised with prefix AE, the gated columns present. */
    private static FoldCapability.AbsentFoldCensus census(Rule rule)
    {
        Rule spec = Objects.requireNonNull(RuleSpecialiser.specialise(rule, null, "AE"));
        // The anchor column: a table needs one, and no rule reads this name.
        MockTable table = MockTable.of().name("AE").col("ZZZCENSUS", "v");
        for (String gated : FoldCapability.guaranteedPresent(spec, "AE"))
        {
            table.col(gated, "v");
        }
        return FoldCapability.absentTrueCapable(spec,
                FoldCapability.censusContext(spec, table.build(), "AE"));
    }


    @Test
    void censusPerShape() throws IOException
    {
        assertTrue(census(record("AEBDSYCD != \\\"X\\\"", "", "")).capable(), "T1: != on absent");
        assertFalse(census(record("AEBDSYCD == \\\"X\\\"", "", "")).capable(),
                "== on absent: FALSE");
        assertTrue(census(record("empty(--BDSYCD)", "", "")).capable(), "empty on absent: TRUE");
        assertFalse(census(record("empty(AEBDSYCD)", "{\"All\":[\"AEBDSYCD\"]}", "")).capable(),
                "gated: present in the census table, the leaf is per row");
        assertFalse(census(record("not empty(AEBDSYCD)", "", "")).capable(), "FALSE on absent");
        FoldCapability.AbsentFoldCensus residual = census(
                record("empty(AEBDSYCD) and AETERM == \\\"x\\\"", "{\"All\":[\"AETERM\"]}", ""));
        assertFalse(residual.capable(),
                "a per-row residual leaves the conjunction UNKNOWN (S2: collapse, not fold)");
        assertTrue(residual.collapsibleByAbsence(), "…which the P3 collapse reports once");
        assertEquals(Set.of("AEBDSYCD"), residual.absentLeafColumns());
        FoldCapability.AbsentFoldCensus neverFires = census(record(
                "AEBDSYCD == \\\"X\\\" and AETERM == \\\"x\\\"", "{\"All\":[\"AETERM\"]}", ""));
        assertFalse(neverFires.capable());
        assertFalse(neverFires.collapsibleByAbsence(), "FALSE on absence: no row ever fires");
        assertFalse(neverFires.demandsKey());
        assertFalse(
                census(record("AEBDSYCD != \\\"X\\\" and AETERM == \\\"x\\\"",
                        "{\"All\":[\"AETERM\"]}", "")).collapsibleByAbsence(),
                "P3 narrowed to the empty family: a != absent leaf stays per row (D111)");
        assertTrue(census(
                record("empty(AEBDSYCD) or AETERM == \\\"x\\\"", "{\"All\":[\"AETERM\"]}", ""))
                        .capable(),
                "any[TRUE, …] decides TRUE");
        FoldCapability.AbsentFoldCensus numeric = census(record("num(AEDUR) > 5", "", ""));
        assertFalse(numeric.capable(), "MIS > 5 is FALSE");
        assertTrue(census(record("not (num(AEDUR) > 5)", "", "")).capable(),
                "not (MIS > 5) is TRUE");
    }


    /**
     * LE13 review A MED-1 in the census: a call that reads the row beyond its operands is per row
     * whatever they hold, as the run-time fold reads it since the fold — CDISC-CG0262's
     * {@code inconsistent_enumerated_columns(TSVAL)} with TSVAL absent was enumerated over both
     * truth values once the fold stopped evaluating it, and the corpus' Message_Folded lint
     * demanded a key for a rule the absent fold can never decide (fold gate, corpus 8aa18434e); a
     * registered row reader over an absent operand likewise.
     */
    @Test
    void aCallThatReadsTheRowIsUndecidedInTheCensus() throws IOException
    {
        FoldCapability.AbsentFoldCensus enumerated = census(
                record("inconsistent_enumerated_columns(AEBDSYCD)", "", ""));
        assertFalse(enumerated.capable(), "never absent-TRUE: the fold reads it per row");
        assertFalse(enumerated.collapsibleByAbsence(), "and no empty-family leaf to collapse");
        assertFalse(enumerated.demandsKey());
        assertFalse(census(record("colref(concat(AEBDSYCD, \\\"X\\\")) == \\\"x\\\"", "", ""))
                .capable(), "a registered row reader over an absent operand");
        assertTrue(census(record("empty(--BDSYCD)", "", "")).capable(),
                "control: an operand-only leaf over an absent column still decides");
    }


    @Test
    void datasetConstantLeavesAreEnumerated() throws IOException
    {
        FoldCapability.AbsentFoldCensus c = census(
                record("var_exists(AESEV) and AEBDSYCD != \\\"X\\\"", "", ""));
        assertTrue(c.capable(), "var_exists may be TRUE on some dataset");
        assertFalse(
                census(record("not var_exists(AESEV) or AEBDSYCD == \\\"X\\\"", "", "")).capable(),
                "TRUE only through the presence fact (TRUE absent-blind too): a"
                        + " dataset-constant verdict reports under Message, no key demanded (P4)");
        assertEquals(1, c.enumeratedLeaves());
        assertFalse(c.capped());
        FoldCapability.AbsentFoldCensus facts = census(record(
                "ds_name(\\\"DATA\\\") == \\\"AE\\\" and record_count() > 0 and AEBDSYCD == \\\"X\\\"",
                "", ""));
        assertFalse(facts.capable(), "the absent leaf is FALSE whatever the facts are");
        assertEquals(2, facts.enumeratedLeaves());
        FoldCapability.AbsentFoldCensus both = census(record(
                "var_exists(AESEV) and var_exists(AETOXGR) and AEBDSYCD != \\\"X\\\"", "", ""));
        assertTrue(both.capable(),
                "TRUE only under the assignment that sets BOTH leaves: every one is enumerated");
        assertEquals(2, both.enumeratedLeaves());
        FoldCapability.AbsentFoldCensus binding = census(
                record("AEBDSYCD != $expected", "", ",\"Operations\":[]"));
        assertTrue(binding.capable(), "a $-reference may be a scalar at run time: enumerated");
    }


    @Test
    void aboveTheCapTheRuleCountsAsCapable() throws IOException
    {
        StringBuilder check = new StringBuilder("AEBDSYCD == \\\"X\\\"");
        for (int i = 0; i <= FoldCapability.ENUMERATION_CAP; i++)
        {
            check.append(" and var_exists(C").append(i).append(")");
        }
        FoldCapability.AbsentFoldCensus c = census(record(check.toString(), "", ""));
        assertTrue(c.capped());
        assertTrue(c.capable(), "capped ⇒ capable by policy (the key is demanded)");
        assertEquals(FoldCapability.ENUMERATION_CAP + 1, c.enumeratedLeaves());
        // …unless no leaf can be decided by an absent column at all (PMDA-AD0221's shape: presence
        // facts around a per-row predicate): then the policy has nothing to be cautious about.
        StringBuilder noAbsent = new StringBuilder("len(AETERM) > 1");
        for (int i = 0; i <= FoldCapability.ENUMERATION_CAP; i++)
        {
            noAbsent.append(" and var_exists(C").append(i).append(")");
        }
        FoldCapability.AbsentFoldCensus n = census(
                record(noAbsent.toString(), "{\"All\":[\"AETERM\"]}", ""));
        assertTrue(n.capped());
        assertFalse(n.capable());
        assertFalse(n.collapsibleByAbsence());
    }


    @Test
    void aLeafOverTheCursorIsUndecidedAndAQuantifierLeafFollowsTheRuntimeFold() throws IOException
    {
        // ⚑ A quantifier leaf whose inner condition reads only an absent primary column is
        // classified DATASET_WITH_ABSENT by BroadcastFold.callLevel (the quantifier names are not
        // in its exclusion list), so the runtime fold evaluates it — and the census mirrors the
        // runtime fold exactly, whatever one thinks of that classification (the level calculus is
        // read, never changed here; reported to the coordinator as drift to look at).
        Rule quantified = record("any(joined(AEBDSYCD != \\\"X\\\"))", "", "");
        Rule qspec = Objects.requireNonNull(RuleSpecialiser.specialise(quantified, null, "AE"));
        EvaluationContext qctx = FoldCapability.censusContext(qspec,
                MockTable.of().name("AE").col("ZZZCENSUS", "v").build(), "AE");
        // (no Match_Datasets declared: the loader refuses the join, so the authored tree is the
        // one both the runtime fold and the census read)
        Expr qexpr = qspec.getCheckExpr() != null ? qspec.getCheckExpr()
                : ((CheckConditionExpression) qspec.getCheck()).expr();
        boolean runtimeTrue = BroadcastFold.fold(qexpr, qctx, false) == BroadcastFold.Verdict.TRUE;
        assertEquals(runtimeTrue, census(quantified).capable(),
                "the census answers what the runtime fold answers");
        Rule cursor = record("len(value()) > 1", "", "");
        Rule spec = Objects.requireNonNull(RuleSpecialiser.specialise(cursor, null, "AE"));
        assertFalse(census(cursor).capable(), "loadError=" + cursor.getLoadError() + " checkExpr="
                + spec.getCheckExpr() + " domain=" + spec.getEvaluationDomain());
    }

    // ---- the per-column triggers (what the collapse can report) ------------------------------


    private static FoldCapability.Triggers triggers(Rule rule)
    {
        Rule spec = Objects.requireNonNull(RuleSpecialiser.specialise(rule, null, "AE"));
        MockTable table = MockTable.of().name("AE").col("ZZZCENSUS", "v");
        for (String gated : FoldCapability.guaranteedPresent(spec, "AE"))
        {
            table.col(gated, "v");
        }
        EvaluationContext ctx = FoldCapability.censusContext(spec, table.build(), "AE");
        return FoldCapability.triggers(spec, ctx,
                EmptyColumnCollapse.resolveKeepRowFindings(spec.getOutcome(), ctx));
    }


    @Test
    void aGuardColumnIsNeverATriggerAndTheEmptySideIs() throws IOException
    {
        // The reviewers' finding (phase 2): `not empty(X) and X not in [...]` can never print a
        // folded message — X blank everywhere makes the Check FALSE.
        FoldCapability.Triggers guard = triggers(
                record("not empty(AETERM) and AETERM not in [\\\"Y\\\", \\\"N\\\"]",
                        "{\"All\":[\"AETERM\"]}", ""));
        assertFalse(guard.any(), guard.toString());
        // `not empty(X) and empty(Y)`: Y blank everywhere reports iff some record has X populated.
        FoldCapability.Triggers pair = triggers(
                record("not empty(AETERM) and empty(AEBDSYCD)", "{\"All\":[\"AETERM\"]}", ""));
        assertEquals(Map.of("AEBDSYCD", BroadcastFold.Verdict.UNKNOWN), pair.blank());
        // A lone `empty(X)`: TRUE, no residual.
        assertEquals(Map.of("AEBDSYCD", BroadcastFold.Verdict.TRUE),
                triggers(record("empty(AEBDSYCD)", "", "")).blank());
        // Either of two blank columns reports (an Or): both are triggers.
        FoldCapability.Triggers either = triggers(record("empty(AEBDSYCD) or empty(AETERM)",
                "{\"All\":[\"AETERM\",\"AEBDSYCD\"]}", ""));
        assertEquals(Set.of("AEBDSYCD", "AETERM"), either.blank().keySet());
        // Keep_Row_Findings removes the trigger; a != absent leaf is no trigger (empty family
        // only).
        assertFalse(triggers(record("empty(AEBDSYCD)", "{\"All\":[\"AEBDSYCD\"]}",
                ",\"Keep_Row_Findings\":[\"AEBDSYCD\"]")).any());
        // HIGH-1 (polarity): a leaf constant FALSE over a blank column decides nothing — the
        // negated family in an Or is no trigger; negated through a Not of the leaf it is TRUE.
        assertEquals(Set.of("AEBDSYCD"), triggers(record("empty(AEBDSYCD) or not empty(AETERM)",
                "{\"All\":[\"AETERM\",\"AEBDSYCD\"]}", "")).blank().keySet());
        assertEquals(Map.of("AEBDSYCD", BroadcastFold.Verdict.TRUE),
                triggers(record("empty(AEBDSYCD)", "", "")).blank());
    }


    @Test
    void aLeafInABranchAGatedPresenceFactKillsIsNoTrigger() throws IOException
    {
        // PACK 4 confirmation MED-1, the census side: a presence fact about a GATED column holds in
        // every dataset the rule runs on, so a branch it kills is dead everywhere — its leaves are
        // no trigger (the key would be inert there).
        assertFalse(triggers(record("not var_exists(\\\"AETERM\\\") and empty(AEBDSYCD)",
                "{\"All\":[\"AETERM\"]}", "")).any(), "And with a FALSE sibling");
        assertFalse(triggers(record("var_exists(\\\"AETERM\\\") or empty(AEBDSYCD)",
                "{\"All\":[\"AETERM\"]}", "")).any(), "Or with a TRUE sibling");
        // A presence fact about an UNGATED column differs from dataset to dataset: the census
        // keeps the leaf a trigger (live wherever the column is absent) — the CG0655 / SD1017
        // shape keeps its key for the SVPRESP-absent study.
        assertEquals(Set.of("AEBDSYCD"), triggers(record(
                "var_exists(\\\"AESEV\\\") and AESEV == \\\"Y\\\" or not var_exists(\\\"AESEV\\\")"
                        + " and empty(AEBDSYCD)",
                "", "")).blank().keySet());
    }


    /**
     * {@code PLAN-corej-engine-followups-0e} EF4 (b) (D14 / D18, catalog Q159): a root's triggers
     * stand only if the Check folded with EVERY live leaf's column blank is not FALSE — the runtime
     * collapse (owner refinement 2026-10-07) folds only when every live leaf is decided, so a Check
     * that is FALSE with all of them blank can never report, whatever a single column alone leaves
     * varying. The D14 shape — the two blank tests on the two columns of one pair — has no trigger;
     * a single-leaf rule keeps its; a lone {@code empty(X)} beside a guard keeps its (X alone is
     * every live leaf).
     */
    @Test
    void aPairWhoseJointBlankFoldIsFalseHasNoTrigger() throws IOException
    {
        FoldCapability.Triggers pair = triggers(record(
                "not empty(AETERM) and empty(AEBDSYCD) or empty(AETERM) and not empty(AEBDSYCD)",
                "", ""));
        assertFalse(pair.any(), "both columns blank makes the Check FALSE: " + pair);
        // the catalog's COREJ-ADAM-0011 shape, guarded by a presence fact about a pattern
        FoldCapability.Triggers guarded = triggers(
                record("var_exists(\\\"AETERM\\\") and (not empty(AETERM) and empty(AEBDSYCD)"
                        + " or empty(AETERM) and not empty(AEBDSYCD))", "", ""));
        assertFalse(guarded.any(), guarded.toString());
        assertEquals(Map.of("AEBDSYCD", BroadcastFold.Verdict.TRUE),
                triggers(record("empty(AEBDSYCD)", "", "")).blank(), "a single leaf: unchanged");
        assertEquals(Map.of("AEBDSYCD", BroadcastFold.Verdict.UNKNOWN),
                triggers(record("not empty(AETERM) and empty(AEBDSYCD)", "{\"All\":[\"AETERM\"]}",
                        "")).blank(),
                "the LB 0772 / 1195 shape: the one live leaf blank leaves the guard varying");
    }


    /**
     * The conservative rule of EF4 (b): the census does not know which branch dies at run time on a
     * presence fact about an UNGATED column, and a dead branch shrinks the live set — fewer columns
     * to decide, so a collapse may become possible. The branch-killing facts are enumerated both
     * ways and the triggers stand when SOME assignment leaves the joint fold not FALSE: the pair
     * whose second arm dies when {@code AESEV} is absent keeps {@code AEBDSYCD}. Above the cap
     * nothing is enumerated and the triggers stand (the demand side errs toward demanding).
     */
    @Test
    void aPairWhoseOtherArmDiesOnAPresenceFactKeepsItsTrigger() throws IOException
    {
        FoldCapability.Triggers kept = triggers(
                record("var_exists(\\\"AESEV\\\") and (not empty(AETERM) and empty(AEBDSYCD)"
                        + " or empty(AETERM) and not empty(AEBDSYCD))"
                        + " or not var_exists(\\\"AESEV\\\") and empty(AEBDSYCD)", "", ""));
        assertTrue(kept.blank().containsKey("AEBDSYCD"),
                "with AESEV absent only empty(AEBDSYCD) is live, and blank it reports: " + kept);
        StringBuilder facts = new StringBuilder();
        for (int i = 1; i <= FoldCapability.TRIGGER_ENUMERATION_CAP + 1; i++)
        {
            facts.append(i > 1 ? " or " : "").append("var_exists(\\\"Z").append(i).append("\\\")");
        }
        FoldCapability.Triggers capped = triggers(record("(" + facts
                + ") and (not empty(AETERM) and empty(AEBDSYCD) or empty(AETERM) and not empty(AEBDSYCD))",
                "", ""));
        assertTrue(capped.any(), "over the cap the triggers stand: " + capped);
        // under the trigger gate's cap the same pair IS judged (here with 11 killers, more than
        // the 10 the gate enumerated before the J-a fold): both leaves blank fold the Check FALSE
        // under every assignment, so no trigger
        StringBuilder fewer = new StringBuilder();
        for (int i = 1; i <= 11; i++)
        {
            fewer.append(i > 1 ? " or " : "").append("var_exists(\\\"Z").append(i).append("\\\")");
        }
        FoldCapability.Triggers judged = triggers(record("(" + fewer
                + ") and (not empty(AETERM) and empty(AEBDSYCD) or empty(AETERM) and not empty(AEBDSYCD))",
                "", ""));
        assertFalse(judged.any(), "under the gate's cap it enumerates: " + judged);
    }


    /**
     * J-a fold, review R3 (MED + the LOW on the test above): the shape that <b>discriminates</b>
     * the enumeration from reading a branch-killer as UNKNOWN. Under UNKNOWN both arms fold FALSE
     * with every live leaf blank ({@code U ∧ T ∧ F} / {@code U ∧ F ∧ T}), so the triggers were
     * dropped; at run time the killer is decided and one arm dies, its column leaves the live set,
     * and the surviving arm with only its own leaf blank is UNKNOWN — the collapse can report it,
     * so the triggers must stand. The test above does not discriminate: its second arm is UNKNOWN
     * under the undecided killer already. The killer is every leaf the runtime fold decides as a
     * dataset constant — a presence fact about an ungated column, {@code ds_exists} (under
     * {@code not} too), a dataset fact, a {@code $}-reference, a library gate
     * ({@code BroadcastFold.isDatasetConstantLeaf}; here the census's own ENUMERATED class) — not
     * only the {@code var_*} presence facts the gate enumerated before the fold.
     */
    @Test
    void aTriggerLiveOnlyWhereABranchKillerDiesIsKeptForEveryKillerKind() throws IOException
    {
        String[][] killers =
        {
                {
                        "ds_exists(\\\"SUPPAE\\\")", "not ds_exists(\\\"SUPPAE\\\")"
                },
                {
                        "var_exists(\\\"Z\\\")", "not var_exists(\\\"Z\\\")"
                }
        };
        List<String> dropped = new java.util.ArrayList<>();
        for (String[] k : killers)
        {
            for (int order = 0; order < 2; order++)
            {
                String alive = k[order];
                String dead = k[1 - order];
                String check = alive + " and empty(AETERM) and not empty(AEBDSYCD) or " + dead
                        + " and not empty(AETERM) and empty(AEBDSYCD)";
                FoldCapability.Triggers t = triggers(record(check, "", ""));
                if (!t.blank().containsKey("AETERM") || !t.blank().containsKey("AEBDSYCD"))
                {
                    dropped.add(check + " -> " + t);
                }
            }
        }
        // every shape at once, so a planted no-enumeration run names all eight (the var_exists
        // pair included — the shape the test above could not tell from an UNKNOWN reading)
        assertEquals(List.of(), dropped, "each column is live alone once the other arm dies");
        // the control: without a killer the pair is FALSE under every reading — no trigger
        assertFalse(triggers(record(
                "empty(AETERM) and not empty(AEBDSYCD) or not empty(AETERM) and empty(AEBDSYCD)",
                "", "")).any());
    }


    @Test
    void theCensusFoldsTheCompiledCheckSoANestedFormKeepsItsNegation() throws IOException
    {
        // PACK 4 review LOW-2: `not(all[AEXX == "Y"])` with AEXX absent is TRUE on every row
        // (absent reads "", "" != "Y"); a census over the FLATTENED authored leaves saw only
        // `AEXX == "Y"` (FALSE) and called the rule not capable.
        Rule nested = load("\"Sensitivity\":\"Record\","
                + "\"Check\":{\"not\":{\"all\":[{\"expression\":\"AEXX == \\\"Y\\\"\"}]}},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[]}");
        assertTrue(census(nested).capable(), "the compiled Not(And(==)) folds TRUE on absent AEXX");
    }

    // ---- P5: the monotonicity property ------------------------------------------------------

    private static final String[] COLUMNS =
    {
            "A", "B", "C", "D", "E"
    };

    private static final String[] LEAVES =
    {
            "A != \\\"x\\\"", "B == \\\"y\\\"", "empty(C)", "not empty(D)", "len(E) > 1", "A == B",
            "upper(C) != \\\"Q\\\"", "D in [\\\"p\\\", \\\"q\\\"]", "var_exists(F)",
            "E not in [\\\"\\\"]"
    };

    private static String randomTree(Random random, int depth)
    {
        if (depth == 0 || random.nextInt(3) == 0)
        {
            return LEAVES[random.nextInt(LEAVES.length)];
        }
        return switch (random.nextInt(3))
        {
        case 0 -> "(" + randomTree(random, depth - 1) + " and " + randomTree(random, depth - 1)
                + ")";
        case 1 -> "(" + randomTree(random, depth - 1) + " or " + randomTree(random, depth - 1)
                + ")";
        default -> "not " + randomTree(random, depth - 1);
        };
    }


    /**
     * For random Kleene trees over ungated columns: whenever the run-time fold decides TRUE with
     * some subset of the columns absent, the census (every column absent, dataset-constant leaves
     * enumerated) is capable. The converse direction is not claimed (the census over-approximates).
     */
    @Test
    void theAllAbsentCensusBoundsEverySubsetOfAbsentColumns() throws IOException
    {
        Random random = new Random(20261007L);
        // One table per mask, built once and shared by every tree: a table depends only on its
        // mask, and nothing the fold reaches caches against a table across contexts — the
        // compiled-program cache is keyed by the Expr alone, and every per-table cache
        // (wildcard columns, aggregate memo) belongs to the EvaluationContext, built fresh per
        // (tree, mask) below. Building them per tree cost 60 x 32 Mockito tables.
        IDataTable[] tables = new IDataTable[1 << COLUMNS.length];
        for (int mask = 0; mask < tables.length; mask++)
        {
            MockTable table = MockTable.of().name("AE").col("ZZZCENSUS", "v", "w");
            for (int i = 0; i < COLUMNS.length; i++)
            {
                if ((mask & (1 << i)) != 0)
                {
                    table.col(COLUMNS[i], "x", "");
                }
            }
            tables[mask] = table.build();
        }
        int trueFolds = 0;
        for (int t = 0; t < 60; t++)
        {
            String check = randomTree(random, 3);
            Rule rule = record(check, "", "");
            assertNull(rule.getLoadError(), check + ": " + rule.getLoadError());
            boolean capable = census(rule).capable();
            Rule spec = Objects.requireNonNull(RuleSpecialiser.specialise(rule, null, "AE"));
            Expr expr = Objects.requireNonNull(spec.getCheckExpr());
            TypeExpectations expectations = TypeExpectations.forRule(spec);
            for (int mask = 0; mask < tables.length; mask++)
            {
                EvaluationContext ctx = EvaluationContext.builder().table(tables[mask])
                        .numericExpectedColumns(expectations.numericDefaultColumns())
                        .numericExpectedDynamicSites(expectations.numericDynamicSites())
                        .domainPrefix("AE").variableWildcardPrefix("AE").domainName("AE").build();
                BroadcastFold.Verdict v = BroadcastFold.fold(expr, ctx, false);
                if (v == BroadcastFold.Verdict.TRUE)
                {
                    trueFolds++;
                    assertTrue(capable, "fold TRUE with mask " + mask + " on " + check
                            + " but the census says not capable");
                }
            }
        }
        assertTrue(trueFolds > 20, "the property must be exercised: " + trueFolds + " TRUE folds");
    }


    @Test
    void theCensusIsSensitiveToTheVerdict() throws IOException
    {
        // The planted control: the same shape flips with the operator, so a census answering a
        // constant would red one of the two.
        assertTrue(census(record("AEBDSYCD != \\\"X\\\"", "", "")).capable());
        assertFalse(census(record("AEBDSYCD == \\\"X\\\"", "", "")).capable());
    }

    // ---- CJ-2 W1: the walks descend into every composite position -------------------------

    /** A condition that reads no column and holds no empty-family leaf. */
    private static final String NO_COLUMN = "\"a\" == \"x\"";

    /**
     * Every placement of a VALUE hit the expression walks see: either comparison operand under
     * every condition position, a call argument and a keyword argument (the last two ExprNesting
     * does not place). The list-item positions included (CJ-2 C10, BF-Q1 (a)): both
     * {@code collectLeafNames} and {@code collectReferences} descend into a list literal.
     */
    private static Stream<ExprNesting.Placed> valuePlacements(String hit)
    {
        return Stream.concat(ExprNesting.operand(hit, "\"x\"", NO_COLUMN).stream(), Stream.of(
                new ExprNesting.Placed("call-arg", "upper(" + hit + ") == \"x\""),
                new ExprNesting.Placed("kwarg", "lpad(\"a\", 3, fill=" + hit + ") == \"x\"")));
    }


    static Stream<ExprNesting.Placed> emptyLeafPlacements()
    {
        return valuePlacements("empty(AETERM)");
    }


    @ParameterizedTest(name = "{0}")
    @MethodSource("emptyLeafPlacements")
    void anEmptyFamilyLeafIsCollectedWhereverItStands(ExprNesting.Placed placed)
    {
        assertEquals(Set.of("AETERM"),
                FoldCapability.plainColumnLeafNames(CheckExpressionParser.parse(placed.text())),
                placed.position());
    }


    static Stream<ExprNesting.Placed> columnReferencePlacements()
    {
        return valuePlacements("AETERM");
    }


    @ParameterizedTest(name = "{0}")
    @MethodSource("columnReferencePlacements")
    void aColumnReferenceIsReadWhereverItStands(ExprNesting.Placed placed)
    {
        Expr e = CheckExpressionParser.parse(placed.text());
        assertEquals(Set.of("AETERM"), FoldCapability.referencedColumnNames(e), placed.position());
        assertEquals(Set.of("AETERM"), FoldCapability.readColumnNames(e), placed.position());
    }


    static Stream<ExprNesting.Placed> checkTreePlacements()
    {
        return ExprNesting.checkTree("empty(AETERM)", "AESEQ == \"1\"").stream();
    }


    /** The authored leaves are collected under every all / any / not of the Check tree. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("checkTreePlacements")
    void anAuthoredLeafIsCollectedUnderEveryCheckComposite(ExprNesting.Placed placed)
        throws IOException
    {
        Rule rule = load("\"Sensitivity\":\"Record\",\"Check\":" + placed.text()
                + ",\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[]}");
        List<String> leaves = FoldCapability.authoredConditions(rule).stream()
                .map(ce -> ExpressionPrinter.print(ce.expr())).toList();
        // every leaf, in tree order: the hit and the neutral members where the placement put them
        String hit = "empty(AETERM)";
        String other = "AESEQ == \"1\"";
        List<String> expected = switch (placed.position())
        {
        case "expression", "not" -> List.of(hit);
        case "all-first", "any-first" -> List.of(hit, other);
        case "all-last", "any-last" -> List.of(other, hit);
        case "deep" -> List.of(other, other, hit);
        default -> throw new IllegalArgumentException("unknown placement " + placed.position());
        };
        assertEquals(expected, leaves, placed.position());
    }


    static Stream<ExprNesting.Placed> presentOperandPlacements()
    {
        // the column reference as a list item of a member list (a list of column references is a
        // load error inside a membership list — "a list of column names, never text" — so the
        // member list of is_unique_set is where a column stands as a list item), first and last,
        // under every condition position
        return Stream.of("[AETERM, AEBDSYCD]", "[AEBDSYCD, AETERM]").flatMap(list -> ExprNesting
                .condition("is_unique_set(" + list + ")", "AETERM == \"x\"").stream()
                .map(p -> new ExprNesting.Placed(
                        (list.startsWith("[AETERM") ? "list-first/" : "list-last/") + p.position(),
                        p.text())));
    }


    /**
     * A leaf reading the PRESENT column {@code AETERM} beside the absent {@code AEBDSYCD} is per
     * row (undecided) wherever {@code AETERM} stands in its member list ({@code Census
     * .readsPresentOrCursor}'s list arm): it is never enumerated, and never an absent-decided leaf.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("presentOperandPlacements")
    void aPresentColumnReadMakesTheLeafUndecidedWhereverItStands(ExprNesting.Placed placed)
        throws IOException
    {
        Rule rule = record(ExprNesting.json(placed.text()), "{\"All\":[\"AETERM\"]}", "");
        assertNull(rule.getLoadError(), rule.getLoadError());
        FoldCapability.AbsentFoldCensus c = census(rule);
        assertEquals(Set.of(), c.absentLeafColumns(), placed.position());
        assertEquals(0, c.enumeratedLeaves(), placed.position());
        assertFalse(c.capable(), placed.position());
        assertFalse(c.collapsibleByAbsence(), placed.position());
    }

    // ---- CJ-2 W6 -----------------------------------------------------------------------------


    /**
     * The columns an ENUMERATED leaf reads beside a {@code $}-reference are absent-decided columns
     * too (Pack CJ-2 W6, the LOGIC row of {@code absentTrueCapable}'s column collection):
     * {@code AEBDSYCD != $expected} is enumerated (the binding may be a scalar) and still names its
     * absent column.
     */
    @Test
    void anEnumeratedLeafBesideABindingNamesItsAbsentColumn() throws IOException
    {
        FoldCapability.AbsentFoldCensus binding = census(
                record("AEBDSYCD != $expected", "", ",\"Operations\":[]"));
        assertEquals(1, binding.enumeratedLeaves());
        assertEquals(Set.of("AEBDSYCD"), binding.absentLeafColumns());
    }


    /**
     * Which leaves the census leaves undecided (Pack CJ-2 W6, the LOGIC / EMPTY rows of
     * {@code Census.readsPresentOrCursor}): the NULLARY cursor calls read per row; a keyword
     * argument reading a present column makes a call per row even when its positional arguments
     * read only absent columns; a member list whose every member is absent reads nothing per row —
     * that leaf is enumerated, not undecided.
     */
    @Test
    void theCensusLeavesOnlyAPerRowReadUndecided() throws IOException
    {
        for (String cursor : List.of("len(value()) > 1", "len(varname()) > 1"))
        {
            FoldCapability.AbsentFoldCensus c = census(record(cursor, "", ""));
            assertEquals(0, c.enumeratedLeaves(), cursor);
            assertFalse(c.capable(), cursor);
        }
        FoldCapability.AbsentFoldCensus keyword = census(record(
                "lpad(AEBDSYCD, 3, fill=AETERM) == \\\"x\\\"", "{\"All\":[\"AETERM\"]}", ""));
        assertEquals(0, keyword.enumeratedLeaves(), "fill= reads the present AETERM per row");
        assertEquals(Set.of(), keyword.absentLeafColumns());
        Rule members = record("is_unique_set([AEBDSYCD, $k])", "", ",\"Operations\":[]");
        FoldCapability.AbsentFoldCensus absentMembers = census(members);
        assertEquals(1, absentMembers.enumeratedLeaves(),
                () -> "no member is read per row: the leaf is enumerated; load error "
                        + members.getLoadError() + ", columns "
                        + absentMembers.absentLeafColumns());
    }


    /**
     * The trigger fold's {@code or} (Pack CJ-2 W6, the LOGIC row of {@code foldWith}): a blank
     * column whose {@code empty} leaf is the FIRST part of an {@code or} beside a per-row part
     * decides the Check TRUE on every record — no residual; an {@code or} none of whose parts the
     * blank column decides stays UNKNOWN.
     */
    @Test
    void aBlankLeafFirstInAnOrDecidesItTrue() throws IOException
    {
        assertEquals(Map.of("AEBDSYCD", BroadcastFold.Verdict.TRUE), triggers(
                record("empty(AEBDSYCD) or AETERM == \\\"x\\\"", "{\"All\":[\"AETERM\"]}", ""))
                        .blank());
        assertEquals(Map.of("AEBDSYCD", BroadcastFold.Verdict.TRUE), triggers(
                record("AETERM == \\\"x\\\" or empty(AEBDSYCD)", "{\"All\":[\"AETERM\"]}", ""))
                        .blank());
        assertEquals(Map.of("AEBDSYCD", BroadcastFold.Verdict.UNKNOWN),
                triggers(record("empty(AEBDSYCD) and (AETERM == \\\"x\\\" or AESEV == \\\"y\\\")",
                        "{\"All\":[\"AETERM\",\"AESEV\"]}", "")).blank(),
                "an or of per-row parts stays UNKNOWN: a residual some record must meet");
    }


    /**
     * A presence fact over a pattern name is no gated fact, wherever the {@code *} stands (Pack
     * CJ-2 W6, the NULL row of {@code gatedPresenceFact}): the branch it guards stays live, in
     * either polarity.
     */
    @Test
    void aPresenceFactOverAPatternNeverKillsABranch() throws IOException
    {
        for (String fact : List.of("var_exists(\\\"*TERM\\\")", "not var_exists(\\\"*TERM\\\")",
                "var_exists(\\\"AE*\\\")", "not var_exists(\\\"AE*\\\")"))
        {
            Rule rule = record(fact + " and empty(AEBDSYCD)", "{\"All\":[\"AETERM\"]}", "");
            assertEquals(Set.of("AEBDSYCD"), triggers(rule).blank().keySet(), fact);
        }
    }

    // ---- CJ-2 W7 -----------------------------------------------------------------------------


    /**
     * The cap is exceeded only ABOVE {@link FoldCapability#ENUMERATION_CAP} (Pack CJ-2 W7, the
     * BOUND row of {@code absentTrueCapable}): exactly the cap's enumerated leaves are still
     * enumerated, so a Check FALSE on the absent column under every assignment is not capable.
     */
    @Test
    void atExactlyTheCapTheCensusStillEnumerates() throws IOException
    {
        StringBuilder check = new StringBuilder("AEBDSYCD == \\\"X\\\"");
        for (int i = 0; i < FoldCapability.ENUMERATION_CAP; i++)
        {
            check.append(" and var_exists(C").append(i).append(")");
        }
        FoldCapability.AbsentFoldCensus c = census(record(check.toString(), "", ""));
        assertEquals(FoldCapability.ENUMERATION_CAP, c.enumeratedLeaves());
        assertFalse(c.capped());
        assertFalse(c.capable(), "== on the absent column is FALSE under every assignment");
    }


    /**
     * A capped census still reports an {@code empty}-family leaf over an absent column as
     * collapsible (Pack CJ-2 W7, the MATH row of the capped arm's {@code collapsible |=}): above
     * the cap both verdicts are policy, and the collapse has a leaf to report.
     */
    @Test
    void aCappedCensusOfAnEmptyLeafIsCollapsible() throws IOException
    {
        StringBuilder check = new StringBuilder("empty(AEBDSYCD)");
        for (int i = 0; i <= FoldCapability.ENUMERATION_CAP; i++)
        {
            check.append(" and var_exists(C").append(i).append(")");
        }
        FoldCapability.AbsentFoldCensus c = census(record(check.toString(), "", ""));
        assertTrue(c.capped());
        assertTrue(c.capable());
        assertTrue(c.collapsibleByAbsence(), "an empty leaf over the absent AEBDSYCD");
    }


    /**
     * An enumerated leaf over an absent column reads its OWN bit of the assignment, wherever it
     * stands among the enumerated leaves (Pack CJ-2 W7, the MATH rows of {@code Census.fold}'s
     * {@code ENUMERATED_ABSENT} arm): {@code AEBDSYCD == $expected} next to a presence fact is TRUE
     * under the assignment that sets both, and absent-blind that assignment is UNKNOWN — so the
     * rule is capable whether the absent leaf is the first or the second bit.
     */
    @Test
    void anAbsentEnumeratedLeafReadsItsOwnBitInEitherPosition() throws IOException
    {
        FoldCapability.AbsentFoldCensus first = census(
                record("AEBDSYCD == $expected and var_exists(AESEV)", "", ",\"Operations\":[]"));
        assertEquals(2, first.enumeratedLeaves());
        assertEquals(Set.of("AEBDSYCD"), first.absentLeafColumns());
        assertTrue(first.capable(), "the absent leaf as bit 0");
        FoldCapability.AbsentFoldCensus second = census(
                record("var_exists(AESEV) and AEBDSYCD == $expected", "", ",\"Operations\":[]"));
        assertEquals(2, second.enumeratedLeaves());
        assertTrue(second.capable(), "the absent leaf as bit 1");
    }
}
