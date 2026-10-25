package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.CheckConditionAll;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.corej.core.model.Scope;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.merge.KeyDropWarning;
import org.junit.jupiter.api.Test;

/**
 * End-to-end tests for the {@code Match_Datasets} split-domain union (Fix #358,
 * {@code plans/done/PLAN-match-datasets-split-union.md}), measured through
 * {@link RuleRunner#execute}:
 *
 * <ul>
 * <li>the CDISC-AD0898 mechanism — a key join naming a split {@code LB} reaches rows of
 * <em>either</em> member, and the Check-side dotted {@code var_exists} sees the union (before the
 * fix it short-circuited to {@code false} and the rule was a silent no-op);</li>
 * <li>the exact-name path stays byte-identical (a {@code DM} join over a submission that also
 * splits LB);</li>
 * <li>the §3.1 semantics-fork guard — {@link KeyMatchRowExpander} and
 * {@code RuleRunner.buildJoinedDatasets} bind the same joined rows for the same entry;</li>
 * <li>ruling 1 — a split whose members clash on a column type reports
 * {@link RuleExecutionStatus#ERROR} with the {@code __error__} sentinel, on the key path, the Child
 * path and the joined single-leaf equality shape alike.</li>
 * </ul>
 */
class RuleRunnerSplitJoinTest
{

    private static net.cumba.corej.core.model.CheckConditionExpression expr(String source)
    {
        return new net.cumba.corej.core.model.CheckConditionExpression(
                net.cumba.corej.core.expr.CheckExpressionParser.parse(source), source);
    }

    // ------------------------------------------------------------------------------ fixtures


    private static IDataTable lbch()
    {
        return RealTables.of("lbch").str("DOMAIN", "LB").str("USUBJID", "U1", "U1")
                .str("LBSEQ", "1", "2").str("LBORRES", "res-ch-1", "res-ch-2").build();
    }


    private static IDataTable lbhe()
    {
        return RealTables.of("lbhe").str("DOMAIN", "LB").str("USUBJID", "U2").str("LBSEQ", "9")
                .str("LBORRES", "res-he-9").build();
    }


    private static IDataTable lbchClash()
    {
        return RealTables.of("lbch").str("DOMAIN", "LB").str("USUBJID", "U1").lng("LBSTRESN", 1L)
                .str("LBSEQ", "1").build();
    }


    private static IDataTable lbheClash()
    {
        return RealTables.of("lbhe").str("DOMAIN", "LB").str("USUBJID", "U2")
                .str("LBSTRESN", "high").str("LBSEQ", "9").build();
    }


    /** ADaM-BDS-like primary: one row per (USUBJID, LBSEQ) claim against the parent LB. */
    private static IDataTable adlb()
    {
        return RealTables.of("ADLB").str("USUBJID", "U1", "U2", "U3").str("LBSEQ", "1", "9", "7")
                .build();
    }


    private static MatchDataset md(String name, String joinType, String... keys)
    {
        MatchDataset m = new MatchDataset();
        m.setName(name);
        m.setKeys(List.of(keys));
        m.setJoinType(joinType);
        return m;
    }


    /**
     * The concretised CDISC-AD0898 shape: {@code var_exists(`<dom>.<seq>`) and
     * empty(`<dom>.<seq>`)} behind a left key join on {@code [USUBJID, <seq>]}.
     */
    private static Rule ad0898Like(String dom, String seqVar)
    {
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("TEST-AD0898-" + dom);
        rule.setCore(core);
        rule.setScope(new Scope());
        rule.setSensitivity(Sensitivity.RECORD);
        Outcome outcome = new Outcome();
        outcome.setMessage("The ADaM --SEQ value is not present in the parent SDTM domain.");
        outcome.setOutputVariables(List.of("USUBJID", seqVar));
        rule.setOutcome(outcome);
        rule.setMatchDatasets(List.of(md(dom, "left", "USUBJID", seqVar)));
        String dotted = dom + "." + seqVar;
        rule.setCheck(new CheckConditionAll(
                List.of(expr("var_exists(" + dotted + ")"), expr("empty(" + dotted + ")"))));
        RulePackageLoader.installNativeExpr(rule);
        return rule;
    }


    private static List<Long> rows(RuleExecutionResult result)
    {
        return result.getViolations().stream().map(Violation::getRow).sorted().toList();
    }

    // ------------------------------------------------- the AD0898 mechanism (2b + 2f together)


    @Test
    void splitDomainKeyJoin_firesOnlyWhereNoMemberMatches()
    {
        DatasetResolver.WithInventory inv = RealTables.inventoryOf(adlb(), lbch(), lbhe());
        RuleExecutionResult res = RuleRunnerCalls.execute(ad0898Like("LB", "LBSEQ"), adlb(), inv,
                null, null);
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus());
        // U1/1 matches lbch, U2/9 matches lbhe, U3/7 matches neither — the ONLY finding.
        assertEquals(List.of(2L), rows(res));
    }


    @Test
    void splitDomainKeyJoin_withoutTheUnion_wasASilentNoOp()
    {
        // Control for the mechanism: a resolver that cannot enumerate the inventory (the pre-fix
        // observable state for a split submission) leaves var_exists false — zero findings even
        // for the orphan row. This is exactly the CDISC-AD0898 silent no-op of plan §1.
        Map<String, IDataTable> tables = Map.of("LBCH", lbch(), "LBHE", lbhe());
        DatasetResolver plain = name -> name == null ? null : tables.get(name);
        RuleExecutionResult res = RuleRunnerCalls.execute(ad0898Like("LB", "LBSEQ"), adlb(), plain,
                null, null);
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus());
        assertEquals(List.of(), rows(res), "without an inventory the rule stays a no-op");
    }

    // ------------------------------- SVY OQ8 ⓑ: a member-absent char cell of a split partner


    /** Member 1 stores {@code LBSPEC = ""}; member 2 lacks the column. */
    private static IDataTable lbspecCh()
    {
        return RealTables.of("lbch").str("DOMAIN", "LB").str("USUBJID", "U1").str("LBSEQ", "1")
                .str("LBSPEC", "").build();
    }


    private static IDataTable lbspecHe()
    {
        return RealTables.of("lbhe").str("DOMAIN", "LB").str("USUBJID", "U2").str("LBSEQ", "9")
                .build();
    }


    /** Primary rows joined to member 1 (row 0) and to member 2 (row 1). */
    private static IDataTable adlbBoth()
    {
        return RealTables.of("ADLB").str("USUBJID", "U1", "U2").str("LBSEQ", "1", "9").build();
    }


    private static Rule onSplitPartner(String aId, String aCheck)
    {
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId(aId);
        rule.setCore(core);
        rule.setScope(new Scope());
        rule.setSensitivity(Sensitivity.RECORD);
        Outcome outcome = new Outcome();
        outcome.setMessage("split partner probe");
        outcome.setOutputVariables(List.of("USUBJID", "LBSEQ"));
        rule.setOutcome(outcome);
        rule.setMatchDatasets(List.of(md("LB", "left", "USUBJID", "LBSEQ")));
        rule.setCheck(new CheckConditionAll(List.of(expr(aCheck))));
        RulePackageLoader.installNativeExpr(rule);
        return rule;
    }


    private static List<Long> firedOnSplitPartner(String aCheck)
    {
        DatasetResolver.WithInventory inv = RealTables.inventoryOf(adlbBoth(), lbspecCh(),
                lbspecHe());
        RuleExecutionResult res = RuleRunnerCalls.execute(onSplitPartner("TEST-OQ8", aCheck),
                adlbBoth(), inv, null, null);
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(), aCheck);
        return rows(res);
    }


    /**
     * The engine-verdict sensitivity instrument of U15 (PLAN-bugfix-datatable-readers-views; owner
     * ruling {@code SVY OQ8} ⓑ, 2026-10-16): over a split-domain merge partner ({@code LB} =
     * {@code lbch} + {@code lbhe}, {@code lbhe} lacking the char column {@code LBSPEC}), a row
     * joined to the {@code lbhe} member reads the absent-column default {@code ""}. So
     * {@code LB.LBSPEC == ""} holds on BOTH joined rows (before the ruling the absent cell read
     * {@code MIS} and only row 0 fired: {@code MIS == ""} is false) and {@code is_missing} holds on
     * neither (it is true only for a genuine missing value, {@code Primitives.isMissing}).
     * {@code empty()} is blank-insensitive ({@code ScalarSemantics.isMissing} &rarr;
     * {@code DataValueSupport.isEmptyOrMissing}: true for {@code MIS} and {@code ""} alike), so it
     * fires on both rows before and after &mdash; the control that the join itself is unchanged.
     */
    @Test
    void aSplitPartnersMemberAbsentCharCellReadsTheEmptyString()
    {
        assertEquals(List.of(0L, 1L), firedOnSplitPartner("LB.LBSPEC == \"\""));
        assertEquals(List.of(), firedOnSplitPartner("LB.LBSPEC != \"\""));
        assertEquals(List.of(), firedOnSplitPartner("is_missing(LB.LBSPEC)"));
        assertEquals(List.of(0L, 1L), firedOnSplitPartner("empty(LB.LBSPEC)"));
    }


    private static List<Long> firedOnSplitPartner(String aCheck, IDataTable... aMembers)
    {
        IDataTable[] all = new IDataTable[aMembers.length + 1];
        all[0] = adlbBoth();
        System.arraycopy(aMembers, 0, all, 1, aMembers.length);
        RuleExecutionResult res = RuleRunnerCalls.execute(onSplitPartner("TEST-U4", aCheck),
                adlbBoth(), RealTables.inventoryOf(all), null, null);
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(), aCheck);
        return rows(res);
    }


    private static IDataTable lbMember(String aName, String aSubject, String aSeq,
            @org.jspecify.annotations.Nullable String aEncoding)
    {
        net.cumba.datatable.testkit.MockTable t = net.cumba.datatable.testkit.MockTable.of()
                .name(aName).col("DOMAIN", "LB").col("USUBJID", aSubject).col("LBSEQ", aSeq)
                .col("LBORRES", "µ");
        // the pair the union agrees on: Encoding + EncodingSource (DataTableMetaSupport
        // .putAgreedEncoding reads both; a member without the pair declares none)
        return (aEncoding == null ? t
                : t.metaValue("Encoding", aEncoding).metaValue("EncodingSource", "DECLARED"))
                        .build();
    }


    /**
     * B2 ① review L2 — U4 ({@code PLAN-bugfix-datatable-readers-views}, owner B2-Q4 ⓐ): the
     * split-domain union carries its members' AGREED {@code Encoding}, so a byte count over a split
     * partner's column — {@code J.X} measures J's bytes in J's declared charset (JB T14) — counts
     * in the members' charset ({@code µ}: 1 windows-1252 byte, 2 UTF-8 bytes); members declaring
     * different charsets give {@code MIXED}, a member declaring none gives none, and both are a
     * missing byte count. RED on a datatable jar before U4 (the union carried no {@code Encoding}):
     * every arm answered missing.
     */
    @Test
    void aSplitPartnersByteLengthCountsInTheMembersAgreedEncoding()
    {
        String counted = "max_value_length(LB.LBORRES, unit=\"bytes\") == 1"
                + " and len(LB.LBORRES, unit=\"bytes\") == 1";
        String missing = "empty(max_value_length(LB.LBORRES, unit=\"bytes\"))"
                + " and empty(len(LB.LBORRES, unit=\"bytes\"))";
        assertEquals(List.of(0L, 1L),
                firedOnSplitPartner(counted, lbMember("lbch", "U1", "1", "windows-1252"),
                        lbMember("lbhe", "U2", "9", "windows-1252")),
                "agreed windows-1252: 1 byte");
        assertEquals(List.of(0L, 1L),
                firedOnSplitPartner(missing, lbMember("lbch", "U1", "1", "windows-1252"),
                        lbMember("lbhe", "U2", "9", "UTF-8")),
                "differing charsets: MIXED, no byte count");
        assertEquals(List.of(0L, 1L),
                firedOnSplitPartner(missing, lbMember("lbch", "U1", "1", "windows-1252"),
                        lbMember("lbhe", "U2", "9", null)),
                "a member without an Encoding: none agreed, no byte count");
        // a written encoding= answers regardless of the members' declarations
        assertEquals(List.of(0L, 1L),
                firedOnSplitPartner("len(LB.LBORRES, unit=\"bytes\", encoding=\"UTF-8\") == 2",
                        lbMember("lbch", "U1", "1", "windows-1252"),
                        lbMember("lbhe", "U2", "9", null)));
    }

    // --------------------------------------------------------------- exact path byte-identical


    @Test
    void exactNameJoin_isUnchangedOnASplitSubmission()
    {
        IDataTable dm = RealTables.of("DM").str("DOMAIN", "DM").str("USUBJID", "U1").str("ARM", "A")
                .build();
        IDataTable ae = RealTables.of("AE").str("DOMAIN", "AE").str("USUBJID", "U1", "U2")
                .str("AETERM", "H", "F").build();
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("TEST-DM-EXACT");
        rule.setCore(core);
        rule.setScope(new Scope());
        rule.setSensitivity(Sensitivity.RECORD);
        Outcome outcome = new Outcome();
        outcome.setMessage("subject not in DM");
        outcome.setOutputVariables(List.of("USUBJID"));
        rule.setOutcome(outcome);
        rule.setMatchDatasets(List.of(md("DM", "left", "USUBJID")));
        rule.setCheck(
                new CheckConditionAll(List.of(expr("var_exists(DM.ARM)"), expr("empty(DM.ARM)"))));
        RulePackageLoader.installNativeExpr(rule);
        // Same rule, same primary — once through the WithInventory resolver of a submission that
        // also splits LB, once through a plain exact-name lambda. Identical findings = the exact
        // path is untouched by the union fallback.
        RuleExecutionResult viaInventory = RuleRunnerCalls.execute(rule, ae,
                RealTables.inventoryOf(ae, dm, lbch(), lbhe()), null, null);
        Map<String, IDataTable> flat = Map.of("DM", dm, "AE", ae);
        RuleExecutionResult viaLambda = RuleRunnerCalls.execute(rule, ae,
                name -> name == null ? null : flat.get(name), null, null);
        assertEquals(rows(viaLambda), rows(viaInventory));
        assertEquals(viaLambda.getStatus(), viaInventory.getStatus());
    }

    // ------------------------------------------------- the split union through the merged view


    @Test
    void theMergedViewBindsTheSplitUnionsJoinedRows()
    {
        DatasetResolver.WithInventory inv = RealTables.inventoryOf(lbch(), lbhe());
        IDataTable primary = adlb();
        MatchDataset entry = md("LB", "left", "USUBJID", "LBSEQ");

        // The merged view's keyed part (until W6 of PLAN-merged-evaluation-table this compared
        // the row expander with the fallback key join, both retired).
        MergedEvaluation.Built expansion = ExecCalls.expand(primary, List.of(entry), inv, "R");
        assertNotNull(expansion);
        List<String> viaExpander = new ArrayList<>();
        IDataTable expanded = expansion.table();
        JoinLookup boundLookup = expansion.lookups().get("LB");
        for (long i = 0; i < expanded.getRowCount(); i++)
        {
            viaExpander.add(expanded.getRealRowIndex(i) + ":"
                    + boundLookup.lookupValue(expanded, i, "LBORRES", false).getValueAsString());
        }

        // Unique keys, left join ⇒ one row per primary record, the union's bound values.
        assertEquals(List.of("0:res-ch-1", "1:res-he-9", "2:"), viaExpander);
    }


    @Test
    void sidedKeysJoin_resolvesTheSplitUnion() throws Exception
    {
        // No shipped rule uses sided keys yet; pin that the sided branch resolves the union too.
        MatchDataset sided = new ObjectMapper().readValue(
                "{\"Name\":\"LB\",\"Keys\":[{\"left\":\"SUBJ\",\"right\":\"USUBJID\"}]}",
                MatchDataset.class);
        assertTrue(sided.hasSidedKeys());
        IDataTable primary = RealTables.of("ADLB").str("SUBJ", "U1", "U2").build();
        MergedEvaluation.Built view = ExecCalls.expand(primary, List.of(sided),
                RealTables.inventoryOf(lbch(), lbhe()), "R");
        assertNotNull(view, "the sided key must resolve the split domain");
        JoinLookup lookup = view.lookups().get("LB");
        assertNotNull(lookup, "the sided key must resolve the split domain");
        assertEquals("res-ch-1",
                lookup.lookupValue(primary, 0, "LBORRES", false).getValueAsString());
        assertEquals("res-he-9",
                lookup.lookupValue(primary, 1, "LBORRES", false).getValueAsString());
    }

    // --------------------------------------------------------------- ruling 1: the ERROR shape


    @Test
    void typeClashAcrossMembers_reportsRuleError_keyPath()
    {
        DatasetResolver.WithInventory inv = RealTables.inventoryOf(adlb(), lbchClash(),
                lbheClash());
        RuleExecutionResult res = RuleRunnerCalls.execute(ad0898Like("LB", "LBSEQ"), adlb(), inv,
                null, null);
        assertEquals(RuleExecutionStatus.ERROR, res.getStatus());
        assertEquals(1, res.getViolations().size());
        String sentinel = res.getViolations().get(0).getValues().get("__error__");
        assertNotNull(sentinel);
        assertTrue(sentinel.contains("LBSTRESN"), sentinel);
        assertTrue(sentinel.contains("lbch"), sentinel);
        assertTrue(sentinel.contains("lbhe"), sentinel);
        assertTrue(sentinel.contains("cannot be joined"), sentinel);
        assertEquals(sentinel, res.getStatusMessage());
    }


    @Test
    void typeClashAcrossMembers_reportsRuleError_childPath()
    {
        IDataTable supplbch = RealTables.of("SUPPLBCH").str("RDOMAIN", "LB").str("USUBJID", "U1")
                .str("IDVAR", "LBSEQ").str("IDVARVAL", "1").build();
        MatchDataset child = new MatchDataset();
        child.setName("SUPP--");
        child.setChild(true);
        child.setKeys(List.of("USUBJID", "IDVAR", "IDVARVAL"));

        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("TEST-000206");
        rule.setCore(core);
        rule.setScope(new Scope());
        rule.setSensitivity(Sensitivity.RECORD);
        Outcome outcome = new Outcome();
        outcome.setMessage("orphan SUPP row");
        outcome.setOutputVariables(List.of("USUBJID"));
        rule.setOutcome(outcome);
        rule.setMatchDatasets(List.of(child));
        rule.setCheck(new CheckConditionAll(List.of(expr("not empty(IDVARVAL)"))));
        RulePackageLoader.installNativeExpr(rule);

        RuleExecutionResult res = RuleRunnerCalls.execute(rule, supplbch,
                RealTables.inventoryOf(supplbch, lbchClash(), lbheClash()), null, null);
        assertEquals(RuleExecutionStatus.ERROR, res.getStatus());
        String sentinel = res.getViolations().get(0).getValues().get("__error__");
        assertNotNull(sentinel);
        assertTrue(sentinel.contains("LBSTRESN"), sentinel);
    }


    /**
     * ⭐ {@code PLAN-hashed-join-arm-absent-columns} P7 (option A): a Child entry is joined only
     * through its pointer, so the dataset its {@code Name} names is never resolved for it. A split,
     * type-clashing {@code CO} beside a {@code CO} Child entry therefore no longer ERRORs a rule
     * running on SUPPAE — until 2026-09-25 the direct lookup resolved {@code CO} and raised
     * {@code InvalidJoinedDomainException} for a dataset the rule never read. The parent-side ERROR
     * (the test above) is the pre-merge's and is untouched.
     */
    @Test
    void typeClashOnTheEntryNamedDataset_noLongerErrorsAChildRule()
    {
        IDataTable suppae = RealTables.of("SUPPAE").str("RDOMAIN", "AE").str("USUBJID", "U1")
                .str("IDVAR", "AESEQ").str("IDVARVAL", "1").build();
        IDataTable ae = RealTables.of("AE").str("USUBJID", "U1").lng("AESEQ", 1L).build();
        IDataTable co1 = RealTables.of("co1").str("DOMAIN", "CO").str("USUBJID", "U1")
                .lng("COSEQ", 1L).build();
        IDataTable co2 = RealTables.of("co2").str("DOMAIN", "CO").str("USUBJID", "U2")
                .str("COSEQ", "x").build();
        MatchDataset co = new MatchDataset();
        co.setName("CO");
        co.setChild(true);
        co.setKeys(List.of("USUBJID", "IDVAR", "IDVARVAL"));

        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("TEST-CO-CLASH");
        rule.setCore(core);
        rule.setScope(new Scope());
        rule.setSensitivity(Sensitivity.RECORD);
        Outcome outcome = new Outcome();
        outcome.setMessage("orphan SUPP row");
        outcome.setOutputVariables(List.of("USUBJID"));
        rule.setOutcome(outcome);
        rule.setMatchDatasets(List.of(co));
        rule.setCheck(new CheckConditionAll(List.of(expr("not empty(IDVARVAL)"))));
        RulePackageLoader.installNativeExpr(rule);

        DatasetResolver.WithInventory inv = RealTables.inventoryOf(suppae, ae, co1, co2);
        // control: the CO split really is un-unionable
        assertTrue(org.junit.jupiter.api.Assertions
                .assertThrows(InvalidJoinedDomainException.class,
                        () -> SplitDomainResolution.resolveTableOrThrow(inv, "CO", "ctl"))
                .getMessage().contains("COSEQ"));
        RuleExecutionResult res = RuleRunnerCalls.execute(rule, suppae, inv, null, null);
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(),
                "ERROR would mean the entry-named CO was resolved for the Child entry again: "
                        + res.getStatusMessage());
        assertEquals(1, res.getViolations().size());
    }


    /**
     * The joined single-leaf equality shape — {@code <col> != LB.<col>} over a key-based
     * {@code Match_Datasets} — maps {@code InvalidJoinedDomainException} to that rule's own ERROR,
     * with the same sentinel shape as the Child path above.
     *
     * <p>
     * ⚑ This was a <em>cohort</em> test: it pinned that the exception produced one ERROR per member
     * rather than one for the whole cohort (the hazard {@code ColumnTypeMismatchException}'s
     * javadoc describes). With the cohort runner retired ({@code PLAN-retire-cohort-runner.md})
     * per-rule is structural, so what survives is the shape's own ERROR mapping — which the
     * Child-path test beside it does not cover.
     * </p>
     */
    @Test
    void typeClashOnJoinedEqualityShape_reportsRuleErrorPerRule()
    {
        Rule a = joinedEqualityRule("TEST-CH-A", "LBSEQ");
        Rule b = joinedEqualityRule("TEST-CH-B", "USUBJID");

        IDataTable primary = adlb();
        DatasetResolver resolver = RealTables.inventoryOf(primary, lbchClash(), lbheClash());
        for (Rule rule : List.of(a, b))
        {
            RuleExecutionResult res = RuleRunnerCalls.execute(rule, primary, resolver, null, null);
            assertEquals(RuleExecutionStatus.ERROR, res.getStatus(), rule.effectiveId());
            String sentinel = res.getViolations().get(0).getValues().get("__error__");
            assertNotNull(sentinel);
            assertTrue(sentinel.contains("LBSTRESN"), sentinel);
        }
    }


    /**
     * T2 confirmation look (LOW-2): a key-drop WARNING already collected for an earlier entry is
     * still logged when a later entry's split domain cannot be unioned. {@code SV} keyed
     * {@code [USUBJID, VISITNUM]} over an ADLB without {@code VISITNUM} drops VISITNUM; then
     * {@code LB}'s type-clashing split raises {@code InvalidJoinedDomainException}, which no
     * specific catch around the view build names — the rule ERRORs, and the WARNING for the key it
     * would have ignored must not be lost on the way.
     */
    @Test
    void aKeyDropWarningSurvivesALaterInvalidSplitDomain()
    {
        Rule r = new Rule();
        r.setId("TEST-JK-INV");
        RuleCore core = new RuleCore();
        core.setId("TEST-JK-INV");
        r.setCore(core);
        Outcome outcome = new Outcome();
        outcome.setMessage("m");
        outcome.setOutputVariables(List.of("USUBJID"));
        r.setOutcome(outcome);
        r.setCheck(new CheckConditionAll(List.of(expr("not empty(USUBJID)"))));
        r.setMatchDatasets(
                List.of(md("SV", "left", "USUBJID", "VISITNUM"), md("LB", "left", "USUBJID")));
        r.setSensitivity(Sensitivity.RECORD);
        RulePackageLoader.installNativeExpr(r);
        IDataTable sv = RealTables.of("SV").str("USUBJID", "U1").lng("VISITNUM", 1L).build();
        IDataTable primary = adlb();
        DatasetResolver resolver = RealTables.inventoryOf(primary, sv, lbchClash(), lbheClash());
        List<RuleExecutionResult> res = new ArrayList<>(1);
        List<String> warnings = JoinKeyDropWarningTest
                .warnings(() -> res.add(RuleRunnerCalls.execute(r, primary, resolver, null, null)));
        assertEquals(RuleExecutionStatus.ERROR, res.get(0).getStatus(),
                String.valueOf(res.get(0).getStatusMessage()));
        assertTrue(String.valueOf(res.get(0).getStatusMessage()).contains("LBSTRESN"),
                "the LB split's union refusal: " + res.get(0).getStatusMessage());
        assertEquals(
                List.of("[TEST-JK-INV] Match_Datasets SV: "
                        + KeyDropWarning.format("SV", "VISITNUM", "SV")),
                warnings.stream().filter(w -> w.contains("Match_Datasets")).toList(),
                "the key-drop WARNING beside the rule's ERROR log line: " + warnings);
    }


    /** Single-leaf equality vs a foreign dataset over a key-based join. */
    private static Rule joinedEqualityRule(String id, String var)
    {
        Rule r = new Rule();
        r.setId(id);
        RuleCore core = new RuleCore();
        core.setId(id);
        r.setCore(core);
        Outcome outcome = new Outcome();
        outcome.setMessage("m " + id);
        outcome.setOutputVariables(List.of("USUBJID", var));
        r.setOutcome(outcome);
        r.setCheck(new CheckConditionAll(List.of(expr(var + " != LB." + var))));
        MatchDataset m = new MatchDataset();
        m.setName("LB");
        m.setKeys(List.of("USUBJID"));
        r.setMatchDatasets(List.of(m));
        r.setSensitivity(Sensitivity.RECORD);
        RulePackageLoader.installNativeExpr(r);
        return r;
    }

    // -------------------------------------------------------- 2f unit probes (dotted / ds_exists)


    @Test
    void dottedVarExists_seesTheSplitUnion()
    {
        EvaluationContext ctx = EvaluationContext.builder().table(adlb())
                .datasetResolver(RealTables.inventoryOf(lbch(), lbhe())).build();
        assertTrue(OperatorRegistry.existsAsVariable(ctx, "LB.LBSEQ"),
                "the AD0898 mechanism: dotted var_exists must union a split domain");
        assertFalse(OperatorRegistry.existsAsVariable(ctx, "LB.NOSUCH"));
        assertFalse(OperatorRegistry.existsAsVariable(ctx, "ZZ.LBSEQ"));
    }


    /**
     * {@code PLAN-split-supp-resolution}: a split supplemental family resolves like a split domain
     * — a keyed join on {@code SUPPAE} reads the union of {@code SUPPAE1} + {@code SUPPAE2}, and
     * the dotted {@code var_exists} sees its columns; the {@code supplbch}-primary case above
     * stays.
     */
    @Test
    void keyedAndDottedReadsOfASplitSuppFamily_resolveTheUnion()
    {
        IDataTable adae = RealTables.of("ADAE").str("USUBJID", "U1", "U2", "U3").build();
        IDataTable suppae1 = RealTables.of("SUPPAE1").str("RDOMAIN", "AE").str("USUBJID", "U1")
                .str("QNAM", "AETRTEM").str("QVAL", "Y").build();
        IDataTable suppae2 = RealTables.of("SUPPAE2").str("RDOMAIN", "AE").str("USUBJID", "U2")
                .str("QNAM", "AETRTEM").str("QVAL", "N").build();
        DatasetResolver.WithInventory inv = RealTables.inventoryOf(adae, suppae1, suppae2);

        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("TEST-SPLIT-SUPP-JOIN");
        rule.setCore(core);
        rule.setScope(new Scope());
        rule.setSensitivity(Sensitivity.RECORD);
        Outcome outcome = new Outcome();
        outcome.setMessage("no SUPPAE row");
        outcome.setOutputVariables(List.of("USUBJID", "SUPPAE.QVAL"));
        rule.setOutcome(outcome);
        rule.setMatchDatasets(List.of(md("SUPPAE", "left", "USUBJID")));
        rule.setCheck(new CheckConditionAll(List.of(expr("not SUPPAE._matched_"))));
        RulePackageLoader.installNativeExpr(rule);

        RuleExecutionResult res = RuleRunnerCalls.execute(rule, adae, inv, null, null);
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(), res.getStatusMessage());
        assertEquals(1, res.getViolations().size(), "U1 ← SUPPAE1, U2 ← SUPPAE2; only U3 fires");
        assertEquals(3L, res.getViolations().get(0).getRowNumber(), "the third row, 1-based");

        EvaluationContext ctx = EvaluationContext.builder().table(adae).datasetResolver(inv)
                .build();
        assertTrue(OperatorRegistry.existsAsVariable(ctx, "SUPPAE.QNAM"),
                "dotted var_exists unions the split SUPP family");
        assertTrue(OperatorRegistry.existsAsDataset(ctx, "SUPPAE"), "ds_exists sees the family");
        assertFalse(OperatorRegistry.existsAsDataset(ctx, "SUPPAE1X"), "a typo walks nothing");
    }


    @Test
    void dsExists_countsASplitDomainAsPresent_boundedToDomainCodes()
    {
        IDataTable adsl = RealTables.of("adsl2").str("DOMAIN", "ADSL").str("TRT01P", "A").build();
        EvaluationContext ctx = EvaluationContext.builder().table(adlb())
                .datasetResolver(RealTables.inventoryOf(lbch(), lbhe(), adsl)).build();
        assertTrue(OperatorRegistry.existsAsDataset(ctx, "LB"),
                "D7 widen-both: a split LB is part of the submission");
        assertFalse(OperatorRegistry.existsAsDataset(ctx, "ZZ"));
        assertFalse(OperatorRegistry.existsAsDataset(ctx, "ADSL"),
                "the two-character bound: no domain fallback for a 4-character name");
    }


    @Test
    void outputVariableWildcard_expandsAgainstTheSplitUnion()
    {
        // Site 11: an Output_Variables ${*} wildcard (digits — the TRT01PN shape) over a split
        // foreign domain expands against the union's column set instead of being dropped
        // entirely (pre-fix: the foreign table resolved null and every LB.* output was omitted).
        IDataTable primary = RealTables.of("ADLB").str("USUBJID", "U1").str("LBSEQ", "1").build();
        IDataTable member1 = RealTables.of("lbch").str("DOMAIN", "LB").str("USUBJID", "U1")
                .str("LBSEQ", "1").str("TRT01PN", "d1").build();
        IDataTable member2 = RealTables.of("lbhe").str("DOMAIN", "LB").str("USUBJID", "U2")
                .str("LBSEQ", "9").str("TRT02PN", "d2").build();

        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("TEST-OV-WILDCARD");
        rule.setCore(core);
        rule.setScope(new Scope());
        rule.setSensitivity(Sensitivity.RECORD);
        Outcome outcome = new Outcome();
        outcome.setMessage("fires everywhere");
        outcome.setOutputVariables(List.of("USUBJID", "LB.TRT${*}PN"));
        rule.setOutcome(outcome);
        rule.setMatchDatasets(List.of(md("LB", "left", "USUBJID", "LBSEQ")));
        rule.setCheck(new CheckConditionAll(List.of(expr("not empty(USUBJID)"))));
        RulePackageLoader.installNativeExpr(rule);

        RuleExecutionResult res = RuleRunnerCalls.execute(rule, primary,
                RealTables.inventoryOf(primary, member1, member2), null, null);
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus());
        assertEquals(1, res.getViolations().size());
        Map<String, String> values = res.getViolations().get(0).getValues();
        assertEquals("d1", values.get("LB.TRT01PN"),
                "the wildcard must expand against the union's columns and read the matched"
                        + " member's value: " + values);
    }


    @Test
    void unqualifiedJoinedColumnReference_doesNOTseeTheSplitUnion()
    {
        // ⚠ The paragraph that stood here described `joinedColumnVector` re-resolving the join by
        // name. That method is DELETED (2026-09-21) and the method name above was inverted with the
        // assertion: an unqualified name does NOT see the union, because it means the primary.
        IDataTable primary = RealTables.of("ADLB").str("USUBJID", "U1", "U3").str("LBSEQ", "1", "7")
                .build();
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("TEST-UNQUALIFIED");
        rule.setCore(core);
        rule.setScope(new Scope());
        rule.setSensitivity(Sensitivity.RECORD);
        Outcome outcome = new Outcome();
        outcome.setMessage("joined LBORRES is empty");
        // Q6 (PLAN-message-folded-corpus-alignment): the absent-column fold is opt-in — the
        // rule declares Message_Folded, so the DATASET-level granularity asserted below holds.
        outcome.setMessageFolded("LBORRES is absent");
        outcome.setOutputVariables(List.of("USUBJID"));
        rule.setOutcome(outcome);
        rule.setMatchDatasets(List.of(md("LB", "left", "USUBJID", "LBSEQ")));
        rule.setCheck(new CheckConditionAll(List.of(expr("empty(LBORRES)"))));
        RulePackageLoader.installNativeExpr(rule);

        RuleExecutionResult res = RuleRunnerCalls.execute(rule, primary,
                RealTables.inventoryOf(primary, lbch(), lbhe()), null, null);
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus());
        // ⭐⭐ INVERTED 2026-09-21 (D3 of PLAN-unqualified-name-primary-only). This asserted
        // List.of(1L) with the message "the unqualified joined-column read must see the union, not
        // fold to ALL_MISSING" -- the ruling's negation, added by an earlier review as a
        // requirement. Under the owner's ruling the rule in this fixture is itself a RULE ERROR:
        // `empty(LBORRES)` where only the joined LB carries LBORRES means the PRIMARY's LBORRES,
        // which ADLB does not have.
        // ⇒ LBORRES folds to the absent-column constant "" (D34 #3) on every row, and `empty("")`
        // is true, so BOTH rows fire. Derived from the contract; the split union is irrelevant to a
        // name that never reaches it.
        // ⭐⭐ AND THE GRANULARITY CHANGES, which is site S4's doing and is the half my own
        // contract derivation first got wrong: I predicted [0, 1] (both rows firing record-level)
        // from the VALUE contract alone. The level calculus now answers DATASET_ABSENT for a bare
        // name the primary lacks, so the leaf folds once for the dataset instead of per row, and a
        // single finding replaces N. ⇒ ONE entry, not two.
        // ⚑ Recorded because it is the plan's "granularity" attribution category observed in the
        // wild: S4 does not change what a leaf reads, it changes how many findings a rule emits.
        assertEquals(1, rows(res).size(),
                "an unqualified name means the PRIMARY's column, absent here, so the leaf folds at"
                        + " DATASET level and the rule emits one finding, not one per row");
    }


    /**
     * ⭐ THE MECHANISM, not just the verdict — review round 1 of the plan required this. The test
     * above would also pass if the bare name merely failed to resolve (the unresolved-operand
     * channel, where {@code empty} takes its all-rows branch). That is the wrong reason for the
     * right answer, so this pins that the QUALIFIED form still reads the split union: if the join
     * had silently stopped working, this test fails while the one above still passes.
     */
    @Test
    void theQualifiedFormStillReadsTheSplitUnion()
    {
        IDataTable primary = RealTables.of("ADLB").str("USUBJID", "U1", "U3").str("LBSEQ", "1", "7")
                .build();
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("TEST-QUALIFIED");
        rule.setCore(core);
        rule.setScope(new Scope());
        rule.setSensitivity(Sensitivity.RECORD);
        Outcome outcome = new Outcome();
        outcome.setMessage("joined LB.LBORRES is empty");
        outcome.setOutputVariables(List.of("USUBJID"));
        rule.setOutcome(outcome);
        rule.setMatchDatasets(List.of(md("LB", "left", "USUBJID", "LBSEQ")));
        rule.setCheck(new CheckConditionAll(List.of(expr("empty(LB.LBORRES)"))));
        RulePackageLoader.installNativeExpr(rule);

        RuleExecutionResult res = RuleRunnerCalls.execute(rule, primary,
                RealTables.inventoryOf(primary, lbch(), lbhe()), null, null);
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus());
        // U1/1 binds lbch's res-ch-1 (non-empty); U3/7 binds no member -> missing -> fires.
        assertEquals(List.of(1L), rows(res),
                "the QUALIFIED read still sees the union -- that path is deliberately unchanged");
    }


    @Test
    void invalidJoinedDomainException_carriesDomainAndMessage()
    {
        InvalidJoinedDomainException e = new InvalidJoinedDomainException("LB", "boom");
        assertEquals("LB", e.domain());
        assertEquals("boom", e.getMessage());
        assertNull(e.getCause());
    }

}
