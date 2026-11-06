package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.eval.Domain;
import net.cumba.corej.core.expr.eval.FunctionDescriptor;
import net.cumba.corej.core.expr.eval.FunctionRegistry;
import net.cumba.corej.core.expr.eval.Parameter;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.report.Severity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * ⭐ {@code PLAN-structural-group-key-check} §7 — {@link GroupKeyPrepass}: the QK16 group-key ERROR
 * ({@code REG-Q4} QK16 (b), owner 2026-10-11 <i>"B the rule errors."</i>) is decided from the
 * datasets' columns before any row is judged (QK19 (b), SG-1 (b): every path), never from which
 * rows happen to reach the grouped call. Each case runs a full {@code RuleRunner.execute} over a
 * small rule and real tables ({@link RealTables}); the WARNINGs are captured on
 * {@code GroupedAggregate}'s logger as {@link DomainGroupKeyDropTest} captures them.
 *
 * <p>
 * The degenerate shape throughout: the evaluated dataset {@code P} carries {@code USUBJID}, the
 * {@code domain=} dataset {@code D} does not, and the call keys {@code group=[USUBJID]} — the one
 * member is on one side only, so no member is left on both sides.
 * </p>
 */
class GroupKeyPrepassTest
{

    private static final String RULE_ID = "T-GK";

    /** The seven families, each as a degenerate {@code domain="D"} call over the key USUBJID. */
    private static final Map<String, String> DEGENERATE = Map.of("max",
            "max(VAL, domain=\"D\", group=[USUBJID])", "max_date",
            "max_date(DTC, domain=\"D\", group=[USUBJID])", "min_date",
            "min_date(DTC, domain=\"D\", group=[USUBJID])", "read_value",
            "read_value(VAL, domain=\"D\", group=[USUBJID], mode=\"MIN\")", "distinct",
            "distinct(VAL, domain=\"D\", group=[USUBJID])", "sequence",
            "sequence(VAL, domain=\"D\", group=[USUBJID], by=[desc(VAL)])", "record_count",
            "record_count(domain=\"D\", group=[USUBJID])");

    // ------------------------------------------------------------------------------ fixtures

    private static String esc(String s)
    {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }


    /**
     * A rule over the evaluated dataset: {@code head} its extra top-level members, {@code bindings}
     * name / expression pairs, {@code outputs} its Output_Variables beside USUBJID.
     */
    private static Rule rule(String head, List<String> bindings, String check, String... outputs)
    {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < bindings.size(); i += 2)
        {
            b.append(i == 0 ? "" : ",").append("{\"name\":\"").append(bindings.get(i))
                    .append("\",\"expression\":\"").append(esc(bindings.get(i + 1))).append("\"}");
        }
        StringBuilder out = new StringBuilder("\"USUBJID\"");
        for (String o : outputs)
        {
            out.append(",\"").append(o).append('"');
        }
        String json = "{\"rules\":{\"T\":{\"Core\":{\"Id\":\"" + RULE_ID + "\"},"
                + (head.isEmpty() ? "\"Sensitivity\":\"Record\"," : head + ",")
                + "\"Match_Datasets\":[],\"Bindings\":[" + b + "],\"Check\":{\"expression\":\""
                + esc(check) + "\"},\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[" + out
                + "]}}}}";
        try
        {
            Rule rule = RulePackageLoader.loadFromString(json).getRules().get("T");
            assertNull(rule.getLoadError(), rule.getLoadError());
            return rule;
        }
        catch (java.io.IOException e)
        {
            throw new IllegalArgumentException(e);
        }
    }


    /**
     * The rule with a Precondition that folds FALSE. A Precondition is an engine-internal channel
     * (the loader refuses an authored one), so it is installed as the loader installs its gates.
     */
    private static Rule preconditionFalse(Rule rule)
    {
        net.cumba.corej.core.expr.ast.Expr no = net.cumba.corej.core.expr.CheckExpressionParser
                .parse("record_count() > 100");
        rule.setPrecondition(new CheckConditionExpression(no, "record_count() > 100"));
        rule.setPreconditionExpr(no);
        return rule;
    }


    private static Rule unread(String call)
    {
        // a Check that fires on no row: no finding projects the binding, so nothing reads it
        return rule("", List.of("$v", call), "empty(USUBJID)");
    }


    private static IDataTable p()
    {
        return RealTables.of("P").str("USUBJID", "S1", "S2").str("VISIT", "1", "1").build();
    }


    /** The {@code domain=} dataset without USUBJID: the degenerate key. */
    private static IDataTable dNoKey()
    {
        return RealTables.of("D").str("SUBJ", "S1", "S2").lng("VAL", 10L, 20L)
                .str("DTC", "2020-01-10", "2020-01-20").build();
    }


    private static IDataTable dWithKey()
    {
        return RealTables.of("D").str("USUBJID", "S1", "S2").lng("VAL", 10L, 20L)
                .str("DTC", "2020-01-10", "2020-01-20").build();
    }

    private record Run(RuleExecutionResult result, List<String> warnings)
    {

        RuleExecutionStatus status()
        {
            return result.getStatus();
        }


        String error()
        {
            assertEquals(RuleExecutionStatus.ERROR, result.getStatus(), result.getStatusMessage());
            return String.valueOf(result.getStatusMessage());
        }


        void assertExecuted()
        {
            assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(),
                    result.getStatusMessage());
        }
    }

    private static Run run(Rule rule, IDataTable primary, IDataTable... others)
    {
        return run(rule, Set.of(), primary, others);
    }


    /** {@link #run} in a run that already reports the absence of {@code reported} (K5). */
    private static Run run(Rule rule, Set<String> reported, IDataTable primary,
            IDataTable... others)
    {
        IDataTable[] all = new IDataTable[others.length + 1];
        all[0] = primary;
        System.arraycopy(others, 0, all, 1, others.length);
        List<RuleExecutionResult> res = new ArrayList<>();
        List<String> warnings = JoinKeyDropWarningTest.warnings(GroupedAggregate.class,
                () -> res.add(RuleRunnerCalls.execute(rule, primary, RealTables.inventoryOf(all),
                        null, null, null, null, Integer.MAX_VALUE, null, null, null, reported)));
        return new Run(res.get(0), warnings);
    }


    private static void assertDegenerate(Run run, String fn, String dataset)
    {
        String msg = run.error();
        assertTrue(msg.contains(fn + " group= over '" + dataset + "' has no usable key"), msg);
    }

    // ------------------------------------------------------------------------ §7 case 1 / 2


    private static Rule screenFailures()
    {
        return rule("\"Sensitivity\":\"Group\",\"Grouping\":{\"Variables\":[\"USUBJID\"]}",
                List.of(),
                "ARMCD == \"SCRNFAIL\" and record_count(domain=\"IE\", group=[USUBJID]) < 1");
    }


    /** The FDA-SD1032 shape on the grouped path: no row reaches the read, the key still ERRORs. */
    @Test
    void groupedPathNoRowReachesTheReadStillErrors()
    {
        IDataTable dm = RealTables.of("DM").str("USUBJID", "S1", "S2").str("ARMCD", "A", "B")
                .build();
        IDataTable ie = RealTables.of("IE").str("IETESTCD", "IN01").build();
        assertDegenerate(run(screenFailures(), dm, ie), "record_count", "IE");
    }


    @Test
    void groupedPathWithARowReachingTheReadErrorsAsBefore()
    {
        IDataTable dm = RealTables.of("DM").str("USUBJID", "S1", "S2").str("ARMCD", "SCRNFAIL", "B")
                .build();
        IDataTable ie = RealTables.of("IE").str("IETESTCD", "IN01").build();
        assertDegenerate(run(screenFailures(), dm, ie), "record_count", "IE");
    }

    // ------------------------------------------------------------------------------ case 3


    /** SG-1 (b): the FDA-SD0080 shape — an absent column folds the first conjunct FALSE. */
    @Test
    void ungroupedPathBehindAnAbsentArmFalseErrors()
    {
        Rule rule = rule("",
                List.of("$max_ds", "max_date(DSSTDTC, domain=\"DS\", group=[USUBJID])"),
                "not empty(AESTDTC) and not empty($max_ds)");
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1").build();
        IDataTable ds = RealTables.of("DS").str("DSSTDTC", "2020-01-01").build();
        assertDegenerate(run(rule, ae, ds), "max_date", "DS");
    }

    // ------------------------------------------------------------------------------ case 4


    /** Not degenerate: a member absent on both sides is EC-44's, no ERROR, no WARNING. */
    @ParameterizedTest
    @MethodSource("families")
    void aMemberAbsentOnBothSidesIsNoError(String fn)
    {
        String call = DEGENERATE.get(fn).replace("group=[USUBJID]", "group=[USUBJID, NOPE]");
        Run r = run(unread(call), p(), dWithKey());
        r.assertExecuted();
        assertEquals(List.of(), r.warnings(), fn);
    }


    /** Not degenerate: a one-side member beside a joining one is dropped with one WARNING. */
    @ParameterizedTest
    @MethodSource("families")
    void aOneSideMemberBesideAJoiningOneDropsWithOneWarning(String fn)
    {
        String call = DEGENERATE.get(fn).replace("group=[USUBJID]", "group=[USUBJID, VISIT]");
        Run r = run(unread(call), p(), dWithKey());
        r.assertExecuted();
        assertEquals(1, r.warnings().size(), fn + ": " + r.warnings());
        assertTrue(r.warnings().get(0).startsWith("[" + RULE_ID + "] " + fn + " group=: "),
                r.warnings().get(0));
    }


    /** SG-4: an absent domain= dataset forms no group, so the key is never judged. */
    @ParameterizedTest
    @MethodSource("families")
    void anAbsentDomainDatasetIsNoError(String fn)
    {
        run(unread(DEGENERATE.get(fn)), p()).assertExecuted();
    }


    /**
     * SG-4: an absent COLUMN target — no group for the target groupings (A1), but a constant that
     * reaches the key for {@code distinct} and {@code sequence}.
     */
    @Test
    void anAbsentColumnTargetMirrorsEachFamilysExit()
    {
        for (String fn : List.of("max", "read_value"))
        {
            run(unread(DEGENERATE.get(fn).replace("(VAL,", "(NOPE,")), p(), dNoKey())
                    .assertExecuted();
        }
        for (String fn : List.of("max_date", "min_date"))
        {
            run(unread(DEGENERATE.get(fn).replace("(DTC,", "(NOPE,")), p(), dNoKey())
                    .assertExecuted();
        }
        assertDegenerate(
                run(unread("distinct(NOPE, domain=\"D\", group=[USUBJID])"), p(), dNoKey()),
                "distinct", "D");
        assertDegenerate(
                run(unread("sequence(NOPE, domain=\"D\", group=[USUBJID], by=[desc(VAL)])"), p(),
                        dNoKey()),
                "sequence", "D");
    }


    @Test
    void anEmptySpliceKeysNothing()
    {
        Rule spliced = rule("", List.of("$names", "minus([\"USUBJID\"], subtract=[\"USUBJID\"])",
                "$v", "record_count(domain=\"D\", group=$names)"), "not empty(USUBJID)");
        run(spliced, p(), dNoKey()).assertExecuted();
    }


    /** SG-4: a split domain= family resolves as the call does — even when the call is unread. */
    @Test
    void aSplitDomainResolvesAsTheCallDoes()
    {
        IDataTable lbch = RealTables.of("lbch").str("DOMAIN", "LB").str("USUBJID", "S1")
                .lng("LBSTRESN", 1L).build();
        IDataTable lbhe = RealTables.of("lbhe").str("DOMAIN", "LB").str("USUBJID", "S2")
                .str("LBSTRESN", "x").build();
        Rule unreadLb = unread("max(LBSTRESN, domain=\"LB\", group=[USUBJID])");
        String msg = run(unreadLb, p(), lbch, lbhe).error();
        assertTrue(msg.contains("LBSTRESN"), "an un-unionable split ERRORs unread: " + msg);
        IDataTable lbheNum = RealTables.of("lbhe").str("DOMAIN", "LB").str("USUBJID", "S2")
                .lng("LBSTRESN", 2L).build();
        run(unreadLb, p(), lbch, lbheNum).assertExecuted();
        IDataTable lbchNoKey = RealTables.of("lbch").str("DOMAIN", "LB").lng("LBSTRESN", 1L)
                .build();
        IDataTable lbheNoKey = RealTables.of("lbhe").str("DOMAIN", "LB").lng("LBSTRESN", 2L)
                .build();
        assertTrue(run(unreadLb, p(), lbchNoKey, lbheNoKey).error().contains("has no usable key"),
                "the key is judged on the union");
    }

    // ------------------------------------------------------------------------------ case 5


    /** SG-5: structure is columns, not rows — a 0-row side still ERRORs. */
    @Test
    void zeroRowSidesStillError()
    {
        Rule rule = rule("", List.of("$n", "record_count(domain=\"D\", group=[USUBJID])"),
                "$n < 1");
        IDataTable emptyP = RealTables.of("P").str("USUBJID").build();
        assertDegenerate(run(rule, emptyP, dNoKey()), "record_count", "D");
        IDataTable emptyD = RealTables.of("D").str("SUBJ").build();
        assertDegenerate(run(rule, p(), emptyD), "record_count", "D");
        Rule grouped = rule("\"Sensitivity\":\"Group\",\"Grouping\":{\"Variables\":[\"USUBJID\"]}",
                List.of("$n", "record_count(domain=\"D\", group=[USUBJID])"), "$n < 1");
        assertDegenerate(run(grouped, emptyP, dNoKey()), "record_count", "D");
    }

    // ------------------------------------------------------------------------------ case 6


    static Stream<String> families()
    {
        return GroupKeyPrepass.FAMILIES.stream();
    }


    /** SG-3: a binding nothing reads still has its key decided, every family. */
    @ParameterizedTest
    @MethodSource("families")
    void anUnreadBindingWithADegenerateKeyErrors(String fn)
    {
        assertDegenerate(run(unread(DEGENERATE.get(fn)), p(), dNoKey()), fn, "D");
    }


    /**
     * The roster: the dispatch, the parameterized population and the fixture map are the registry's
     * functions with both a {@code domain} and a {@code group} parameter (memory
     * {@code count-pin-blind-to-rekey}; a parameterized population is unchecked otherwise).
     */
    @Test
    void siteRosterCoversEveryGroupedFamily()
    {
        Set<String> registry = new TreeSet<>();
        for (FunctionDescriptor d : FunctionRegistry.all())
        {
            Set<String> params = new TreeSet<>();
            for (Parameter p : d.parameters())
            {
                params.add(p.name());
            }
            if (params.contains(GroupedAggregate.DOMAIN_PARAMETER)
                    && params.contains(GroupedAggregate.GROUP_PARAMETER))
            {
                registry.add(d.name());
            }
        }
        assertEquals(registry, new TreeSet<>(GroupKeyPrepass.FAMILIES));
        assertEquals(registry, new TreeSet<>(DEGENERATE.keySet()));
        assertEquals(7, GroupKeyPrepass.FAMILIES.size());
    }


    /** SG-3: a degenerate call only in a non-runnable level is no site. */
    @Test
    void aCallOnlyInANonRunnableLevelIsNoSite()
    {
        Rule rule = rule("", List.of(), DEGENERATE.get("record_count") + " < 1");
        net.cumba.corej.core.expr.ast.Expr degenerate = java.util.Objects
                .requireNonNull(rule.getCheckExpr());
        EvaluationContext ctx = EvaluationContext.builder().table(p()).ruleId(RULE_ID).build();
        CheckLevelPlan collapsed = new CheckLevelPlan(Severity.ERROR,
                new CheckConditionExpression(degenerate, "degenerate"), degenerate, true,
                new Domain(false, false), List.of(), null);
        CheckLevelPlan skipped = new CheckLevelPlan(Severity.ERROR,
                new CheckConditionExpression(degenerate, "degenerate"), degenerate, false,
                new Domain(false, false), List.of(), "no dictionary");
        CheckLevelPlan runnable = new CheckLevelPlan(Severity.ERROR,
                new CheckConditionExpression(degenerate, "degenerate"), degenerate, false,
                new Domain(false, false), List.of(), null);
        assertEquals(List.of(), GroupKeyPrepass.sites(rule, ctx, List.of(collapsed, skipped)));
        assertEquals(1, GroupKeyPrepass.sites(rule, ctx, List.of(runnable)).size());
    }

    // ------------------------------------------------------------------------------ case 7


    /**
     * SG-3: sites come from the EFFECTIVE Check — a branch {@code Fix #222} suppressed for an
     * absent, reported dataset contributes no finding and no site; unsuppressed, it is a site.
     */
    @Test
    void sitesComeFromTheEffectiveCheck()
    {
        Rule rule = rule("", List.of("$grp", DEGENERATE.get("record_count"), "$ts",
                "record_count(domain=\"TS\")"), "($ts > 0 and $grp < 1) or empty(USUBJID)");
        net.cumba.corej.core.expr.ast.Expr suppressed = AbsentDatasetSkip.suppress(
                java.util.Objects.requireNonNull(rule.getCheckExpr()), rule, Set.of("TS"));
        EvaluationContext eff = EvaluationContext.builder().table(p()).ruleId(RULE_ID)
                .checkExprOverride(suppressed).build();
        EvaluationContext raw = EvaluationContext.builder().table(p()).ruleId(RULE_ID).build();
        assertEquals(List.of(), GroupKeyPrepass.sites(rule, eff, null),
                "suppressed: " + suppressed);
        assertEquals(1, GroupKeyPrepass.sites(rule, raw, null).size());
        // TS present but empty: `$ts > 0` folds FALSE, so no row reaches `$grp` — the key ERRORs
        IDataTable ts = RealTables.of("TS").str("TSPARMCD").build();
        assertDegenerate(run(rule, p(), dNoKey(), ts), "record_count", "D");
    }

    // ------------------------------------------------------------------------------ case 8


    @Test
    void oneWarningPerCallWithThePrepassInFront()
    {
        String oneSide = "record_count(domain=\"D\", group=[USUBJID, VISIT])";
        Run read = run(rule("", List.of("$n", oneSide), "$n < 1"), p(), dWithKey());
        read.assertExecuted();
        assertEquals(1, read.warnings().size(), read.warnings().toString());
        Run twoFilters = run(
                rule("", List.of("$a", oneSide.replace(")", ", filter=(VAL > 1))"), "$b",
                        oneSide.replace(")", ", filter=(VAL > 2))")), "$a < 1 and $b < 1"),
                p(), dWithKey());
        twoFilters.assertExecuted();
        assertEquals(2, twoFilters.warnings().size(), twoFilters.warnings().toString());
        Run unreadCall = run(unread(oneSide), p(), dWithKey());
        unreadCall.assertExecuted();
        assertEquals(1, unreadCall.warnings().size(), unreadCall.warnings().toString());
        Run skipped = run(preconditionFalse(rule("", List.of("$n", oneSide), "$n < 1")), p(),
                dWithKey());
        assertEquals(RuleExecutionStatus.SKIPPED, skipped.status(),
                skipped.result().getStatusMessage());
        assertEquals(List.of(), skipped.warnings());
    }

    // ------------------------------------------------------------------------------ case 9


    @Test
    void sidedAndSplicedMembersAreJudgedOnTheRightTable()
    {
        String sided = "record_count(domain=\"D\", group=[{left: USUBJID, right: SUBJ}])";
        run(unread(sided), p(), dNoKey()).assertExecuted();
        assertDegenerate(run(unread(sided), p(), dWithKey()), "record_count", "D");
        Rule spliced = rule("",
                List.of("$names", "[USUBJID]", "$v", "record_count(domain=\"D\", group=$names)"),
                "not empty(USUBJID)");
        assertDegenerate(run(spliced, p(), dNoKey()), "record_count", "D");
        run(spliced, p(), dWithKey()).assertExecuted();
    }


    /**
     * A BE rule joining RELSPEC on {@code [USUBJID, {left: BEREFID, right: REFID}]} whose binding
     * {@code $v} holds {@code call}, under a Check that fires on no row (nothing reads it).
     */
    private static Rule unreadOverRelspec(String call)
    {
        String json = "{\"rules\":{\"T\":{\"Core\":{\"Id\":\"" + RULE_ID + "\"},"
                + "\"Sensitivity\":\"Record\",\"Requirements\":{\"Variables\":{\"All\":"
                + "[\"USUBJID\",\"BEREFID\"],\"All_Or_None\":[[\"USUBJID\",\"RELSPEC.USUBJID\"],"
                + "[\"BEREFID\",\"RELSPEC.REFID\"]]}},\"Match_Datasets\":[{\"Name\":\"RELSPEC\","
                + "\"Keys\":[\"USUBJID\",{\"left\":\"BEREFID\",\"right\":\"REFID\"}]}],"
                + "\"Bindings\":[{\"name\":\"$v\",\"expression\":\"" + esc(call) + "\"}],"
                + "\"Check\":{\"expression\":\"empty(USUBJID)\"},\"Outcome\":{\"Message\":\"m\","
                + "\"Output_Variables\":[\"USUBJID\"]}}}}";
        try
        {
            Rule rule = RulePackageLoader.loadFromString(json).getRules().get("T");
            assertNull(rule.getLoadError(), rule.getLoadError());
            return rule;
        }
        catch (java.io.IOException e)
        {
            throw new IllegalArgumentException(e);
        }
    }


    /**
     * {@code PLAN-engine-two-hop-sided-group-key} T4: the prepass decides a sided member's
     * QUALIFIED left once (SK-D5, QK14 / QK16) — RELSPEC without PARENT drops the member with one
     * WARNING though nothing reads the call; with USUBJID dropped too (the {@code domain=} table
     * {@code XB} lacks it) no member is left and the rule ERRORs.
     */
    @Test
    void aSidedQualifiedLeftIsDecidedByThePrepass()
    {
        IDataTable be = RealTables.of("BE").str("USUBJID", "P1", "P1").str("BEREFID", "S1", "S2")
                .build();
        IDataTable relspecNoParent = RealTables.of("RELSPEC").str("USUBJID", "P1", "P1")
                .str("REFID", "S1", "S2").build();
        IDataTable relspec = RealTables.of("RELSPEC").str("USUBJID", "P1", "P1")
                .str("REFID", "S1", "S2").str("PARENT", "", "S1").build();
        String overBe = "record_count(domain=\"BE\", group=[USUBJID, {left: RELSPEC.PARENT,"
                + " right: BEREFID}])";
        Run dropped = run(unreadOverRelspec(overBe), be, relspecNoParent);
        dropped.assertExecuted();
        assertEquals(1, dropped.warnings().size(), dropped.warnings().toString());
        assertTrue(dropped.warnings().get(0).contains("RELSPEC.PARENT/BEREFID"),
                dropped.warnings().get(0));
        run(unreadOverRelspec(overBe), be, relspec).assertExecuted();
        IDataTable xb = RealTables.of("XB").str("BEREFID", "S1", "S2").build();
        String overXb = "record_count(domain=\"XB\", group=[USUBJID, {left: RELSPEC.PARENT,"
                + " right: BEREFID}])";
        assertDegenerate(run(unreadOverRelspec(overXb), be, relspecNoParent, xb), "record_count",
                "XB");
        // CONTROL: the parent present, the qualified left joins and only USUBJID is dropped
        Run joins = run(unreadOverRelspec(overXb), be, relspec, xb);
        joins.assertExecuted();
        assertEquals(1, joins.warnings().size(), joins.warnings().toString());
    }


    /** A nested pool reader: the inner key is decided first, gated by the outer dataset. */
    @Test
    void aNestedCallIsDecidedOnTheOuterTargetTable()
    {
        Rule rule = rule("", List.of("$first",
                "min_date(min_date(EXSTDTC, domain=\"EX\", group=[POOLID, SETCD]), domain=\"POOLDEF\","
                        + " group=[USUBJID])"),
                "not empty($first)");
        IDataTable pooldef = RealTables.of("POOLDEF").str("USUBJID", "S1").str("POOLID", "P1")
                .str("SETCD", "A").build();
        IDataTable exNoPool = RealTables.of("EX").str("EXSTDTC", "2020-01-01").build();
        assertDegenerate(run(rule, p(), pooldef, exNoPool), "min_date", "EX");
        run(rule, p(), exNoPool).assertExecuted();
        IDataTable exPool = RealTables.of("EX").str("POOLID", "P1").str("EXSTDTC", "2020-01-01")
                .build();
        Run ok = run(rule, p(), pooldef, exPool);
        ok.assertExecuted();
        assertEquals(1, ok.warnings().size(),
                "the inner SETCD drop, logged once by the read: " + ok.warnings());
        assertTrue(ok.warnings().get(0).contains("SETCD"), ok.warnings().get(0));
    }


    /**
     * T2 fold M1: an outer dataset named BARE ({@code domain=POOLDEF}, the form ten shipped rules
     * use) gates and places the inner site as the quoted name does. The pass read it as no dataset:
     * the inner key was decided against the evaluated dataset {@code P} (no {@code POOLID}) and the
     * outer-absent gate was lost — a false ERROR where the read is valid, and where it never runs.
     */
    @Test
    void aNestedCallUnderABareOuterDatasetIsDecidedOnTheOuterTargetTable()
    {
        Rule rule = rule("",
                List.of("$first",
                        "min_date(min_date(EXSTDTC, domain=EX, group=[POOLID]), domain=POOLDEF,"
                                + " group=[USUBJID])"),
                "not empty($first)");
        IDataTable pooldef = RealTables.of("POOLDEF").str("USUBJID", "S1").str("POOLID", "P1")
                .build();
        IDataTable exPool = RealTables.of("EX").str("POOLID", "P1").str("EXSTDTC", "2020-01-01")
                .build();
        IDataTable exNoPool = RealTables.of("EX").str("EXSTDTC", "2020-01-01").build();
        run(rule, p(), pooldef, exPool).assertExecuted();
        run(rule, p(), exPool).assertExecuted();
        assertDegenerate(run(rule, p(), pooldef, exNoPool), "min_date", "EX");
    }


    /**
     * T2 fold M1, the same root: a site is gated by EVERY enclosing {@code domain=} call (the read
     * reaches it only when each finds its dataset) and placed on the nearest one's table. Three
     * levels: {@code X} absent, so the read never reaches the innermost call over {@code Z}; the
     * pass judged it on {@code Y}'s table (its nearest outer was present) and ERRORed.
     */
    @Test
    void aThreeLevelNestedCallIsGatedByEveryEnclosingDataset()
    {
        Rule rule = rule("", List.of("$v",
                "max(max(max(VAL, domain=\"Z\", group=[K]), domain=\"Y\", group=[K]), domain=\"X\","
                        + " group=[USUBJID])"),
                "not empty($v)");
        IDataTable x = RealTables.of("X").str("USUBJID", "S1").lng("VAL", 1L).build();
        IDataTable y = RealTables.of("Y").str("K", "k1").lng("VAL", 2L).build();
        IDataTable zNoKey = RealTables.of("Z").lng("VAL", 3L).build();
        run(rule, p(), y, zNoKey).assertExecuted();
        assertDegenerate(run(rule, p(), x, y, zNoKey), "max", "Z");
    }


    /**
     * T2 fold M1, the same root: a site in the arguments of a {@code domain=} call WITHOUT
     * {@code group=} (no site itself) is read on that call's table and gated by its dataset. The
     * pass took it for a top-level site and judged it against the evaluated dataset {@code P}.
     */
    @Test
    void aSiteUnderAnUngroupedDomainCallIsReadOnItsTable()
    {
        Rule rule = rule("",
                List.of("$v", "distinct(max(VAL, domain=\"Z\", group=[K]), domain=\"X\")"),
                "not empty($v)");
        IDataTable xWithKey = RealTables.of("X").str("K", "k1").build();
        IDataTable z = RealTables.of("Z").str("K", "k1").lng("VAL", 3L).build();
        run(rule, p(), xWithKey, z).assertExecuted();
        run(rule, p(), z).assertExecuted();
        IDataTable xNoKey = RealTables.of("X").str("OTHER", "o").build();
        assertDegenerate(run(rule, p(), xNoKey, z), "max", "Z");
    }


    /**
     * T2 fold L3 (SG-8, D40): a rule whose every level is collapsed or provider-skipped reports
     * SKIPPED, so not even a binding nothing references is a site — a declared skip beats a
     * structural refusal. While a level runs, the unreferenced binding is one (case 6).
     */
    @Test
    void noRunnableLevelLeavesNoSiteNotEvenAnUnreferencedBinding()
    {
        Rule rule = rule("", List.of("$v", DEGENERATE.get("record_count")), "empty(USUBJID)");
        net.cumba.corej.core.expr.ast.Expr check = java.util.Objects
                .requireNonNull(rule.getCheckExpr());
        EvaluationContext ctx = EvaluationContext.builder().table(p()).ruleId(RULE_ID).build();
        CheckLevelPlan collapsed = new CheckLevelPlan(Severity.ERROR,
                new CheckConditionExpression(check, "c"), check, true, new Domain(false, false),
                List.of(), null);
        CheckLevelPlan skipped = new CheckLevelPlan(Severity.ERROR,
                new CheckConditionExpression(check, "c"), check, false, new Domain(false, false),
                List.of(), "no dictionary");
        CheckLevelPlan runnable = new CheckLevelPlan(Severity.ERROR,
                new CheckConditionExpression(check, "c"), check, false, new Domain(false, false),
                List.of(), null);
        assertEquals(List.of(), GroupKeyPrepass.sites(rule, ctx, List.of(collapsed, skipped)));
        assertEquals(1, GroupKeyPrepass.sites(rule, ctx, List.of(collapsed, runnable)).size());
    }


    /**
     * T2 fold L4 (§7 case 9): a plain qualified {@code DM.X} member is judged on its two tables —
     * the joined {@code DM} on the record side, the {@code domain=} dataset on the other.
     */
    @Test
    void aQualifiedMemberIsJudgedOnTheJoinedAndTheDomainTables()
    {
        String json = "{\"rules\":{\"T\":{\"Core\":{\"Id\":\"" + RULE_ID + "\"},"
                + "\"Sensitivity\":\"Record\",\"Requirements\":{\"Variables\":{\"All\":"
                + "[\"USUBJID\"],\"All_Or_None\":[[\"USUBJID\",\"DM.USUBJID\"]]}},"
                + "\"Match_Datasets\":[{\"Name\":\"DM\","
                + "\"Keys\":[\"USUBJID\"]}],\"Bindings\":[{\"name\":\"$v\",\"expression\":\""
                + esc("record_count(domain=\"D\", group=[DM.ARMCD])") + "\"}],"
                + "\"Check\":{\"expression\":\"empty(USUBJID)\"},\"Outcome\":{\"Message\":\"m\","
                + "\"Output_Variables\":[\"USUBJID\"]}}}}";
        Rule rule;
        try
        {
            rule = RulePackageLoader.loadFromString(json).getRules().get("T");
        }
        catch (java.io.IOException e)
        {
            throw new IllegalArgumentException(e);
        }
        assertNull(rule.getLoadError(), rule.getLoadError());
        IDataTable dm = RealTables.of("DM").str("USUBJID", "S1", "S2").str("ARMCD", "A", "B")
                .build();
        IDataTable dArm = RealTables.of("D").str("ARMCD", "A").lng("VAL", 1L).build();
        run(rule, p(), dm, dArm).assertExecuted();
        assertDegenerate(run(rule, p(), dm, dNoKey()), "record_count", "D");
    }


    /**
     * T2 fold L4 (§7 case 7, end to end): TS absent and its absence reported by the run (K5), the
     * {@code Fix #222} suppression drops the branch that reads {@code $grp}, so the degenerate key
     * is no site and the rule runs. Unreported, the branch stays and the key ERRORs (no row reaches
     * {@code $grp}: TS counts 0); TS present but empty, likewise.
     */
    @Test
    void anAbsentReportedDatasetSuppressesItsBranchEndToEnd()
    {
        Rule rule = rule("", List.of("$grp", DEGENERATE.get("record_count"), "$ts",
                "record_count(domain=\"TS\")"), "($ts > 0 and $grp < 1) or empty(USUBJID)");
        run(rule, Set.of("TS"), p(), dNoKey()).assertExecuted();
        assertDegenerate(run(rule, p(), dNoKey()), "record_count", "D");
        IDataTable ts = RealTables.of("TS").str("TSPARMCD").build();
        assertDegenerate(run(rule, Set.of("TS"), p(), dNoKey(), ts), "record_count", "D");
    }

    // ----------------------------------------------------------------------------- case 10


    /** SG-8: a declared skip beats the structural refusal (D40). */
    @Test
    void aPreconditionOrProviderSkipBeatsADegenerateKey()
    {
        Run pre = run(
                preconditionFalse(
                        rule("", List.of("$n", DEGENERATE.get("record_count")), "$n < 1")),
                p(), dNoKey());
        assertEquals(RuleExecutionStatus.SKIPPED, pre.status(), pre.result().getStatusMessage());
        Run provider = run(
                rule("", List.of("$req", "required_variables()", "$n",
                        DEGENERATE.get("record_count")), "$n < 1 and not empty($req)"),
                p(), dNoKey());
        assertEquals(RuleExecutionStatus.SKIPPED, provider.status(),
                provider.result().getStatusMessage());
    }
}
