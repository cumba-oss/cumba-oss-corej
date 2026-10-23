package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.stream.Stream;
import net.cumba.corej.core.ExprNesting;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.NoCheckAssertions;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RulePackage;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.LoggerCapture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * {@code Fix #222} — step 3 of {@code plans/done/PLAN-absent-required-dataset-skip.md}: an absent
 * dataset whose absence the run already reports must SILENCE its dependants, not flood them.
 *
 * <p>
 * Every behavioural case runs through {@link RuleRunner#execute} (per {@code EC-45}: a probe that
 * does not run through {@code RuleRunner} proves nothing about shipped behaviour), and every one is
 * paired with its own control — the same rule, same data, with the dataset <em>not</em> covered by
 * a presence rule — so a test that passed with the mechanism removed would be visible immediately.
 * </p>
 */
class AbsentDatasetSkipTest
{

    // --------------------------------------------------------------------------------- fixtures

    private static IDataTable ds(String name, String... cols)
    {
        RealTables mt = RealTables.of(name);
        for (String c : cols)
        {
            mt.str(c, "1");
        }
        if (cols.length == 0)
        {
            mt.str("X", "1");
        }
        return mt.build();
    }


    private static DatasetResolver resolverOf(Map<String, IDataTable> inventory)
    {
        return inventory::get;
    }


    /** Loads one rule body as the sole rule of a package (so {@code checkExpr} is retained). */
    private static Rule load(String ruleBody) throws Exception
    {
        RulePackage pkg = RulePackageLoader.loadFromString(
                KeyedJoinFixtures.declared("{\"rules\":{\"R1\":" + ruleBody + "}}"));
        Rule rule = pkg.getRules().get("R1");
        assertNull(rule.getLoadError(), "rule must load cleanly: " + rule.getLoadError());
        return rule;
    }


    private static RuleExecutionResult run(Rule rule, IDataTable primary, DatasetResolver resolver,
            Set<String> reported)
    {
        return RuleRunnerCalls.execute(rule, primary, resolver, primary.getMetaData().getName(),
                null, null, null, Integer.MAX_VALUE, null, null, null, reported);
    }


    /** {@code not ds_exists("<D>")} — the shipped shape of every bare presence rule. */
    private static String presenceRule(String id, String dataset)
    {
        return "{\"Core\":{\"Id\":\"" + id + "\"},"
                + "\"Sensitivity\":\"Study\",\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
                + "\"Check\":{\"expression\":\"not ds_exists(\\\"" + dataset + "\\\")\"},"
                + "\"Outcome\":{\"Message\":\"" + dataset + " is not present\"}}";
    }

    // ----------------------------------------------------- K5: the precondition is DERIVED


    @Test
    void coverageIsDerivedFromTheRunsOwnRules() throws Exception
    {
        Rule dmPresence = load(presenceRule("CDISC-CG0368", "DM"));
        Rule tsPresence = load(presenceRule("CDISC-CG9667", "TS"));
        assertEquals(Set.of("DM", "TS"),
                AbsentDatasetSkip.reportedDatasets(List.of(dmPresence, tsPresence)));
        // ⚠ and it is a property of the RUN: drop the presence rule and the coverage goes with it,
        // so an --include-rules run can never silence a dependant nothing reports.
        assertEquals(Set.of("DM"), AbsentDatasetSkip.reportedDatasets(List.of(dmPresence)));
        assertEquals(Set.of(), AbsentDatasetSkip.reportedDatasets(List.of()));
    }


    @Test
    void polarityIsRespected_aProhibitionIsNotAPresenceRule() throws Exception
    {
        // CDISC-CG0647 shape: a bare ds_exists fires when the dataset IS present.
        // It reports nothing about absence; counting it would silence dependants on nothing.
        Rule prohibition = load("{\"Core\":{\"Id\":\"CDISC-CG0647\"},"
                + "\"Sensitivity\":\"Study\"," + "\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
                + "\"Check\":{\"expression\":\"ds_exists(\\\"TT\\\")\"},"
                + "\"Outcome\":{\"Message\":\"m\"}}");
        assertNull(AbsentDatasetSkip.barePresenceDataset(prohibition));
        assertEquals(Set.of(), AbsentDatasetSkip.reportedDatasets(List.of(prohibition)));
    }


    @Test
    void conditionalPresenceRulesDoNotCount() throws Exception
    {
        // CG0407 shape: "EX must exist, but only when TA exists". That does NOT guarantee the run
        // reports EX's absence, so it cannot satisfy the precondition.
        Rule conditional = load("{\"Core\":{\"Id\":\"CDISC-CG0407\"},"
                + "\"Sensitivity\":\"Study\"," + "\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
                + "\"Check\":{\"expression\":\"ds_exists(\\\"TA\\\") and not ds_exists(\\\"EX\\\")\"},"
                + "\"Outcome\":{\"Message\":\"m\"}}");
        assertNull(AbsentDatasetSkip.barePresenceDataset(conditional));
    }


    @Test
    void aScopedPresenceRuleDoesNotCount() throws Exception
    {
        // Scoped to one domain ⇒ it only runs when that domain exists ⇒ its verdict is not a
        // study-wide guarantee.
        Rule scoped = load("{\"Core\":{\"Id\":\"X\"},"
                + "\"Sensitivity\":\"Dataset\",\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}},"
                + "\"Check\":{\"expression\":\"not ds_exists(\\\"DM\\\")\"},"
                + "\"Outcome\":{\"Message\":\"m\"}}");
        assertNull(AbsentDatasetSkip.barePresenceDataset(scoped));
    }

    // ------------------------------------------- the headline: SKIPPED, never a silent pass

    /**
     * {@code PMDA-AD0204}'s shape — the unguarded twin that floods on an absent DM.
     * <p>
     * ⚑ Dotted-only (no {@code Match_Datasets}) since {@code PLAN-rule-unknown-keys-gate} §5.7: a
     * keyed join must declare its key, and a declared key makes the requirement gate SKIP the rule
     * on an absent joined dataset (ruled class P8 of {@code PLAN-join-key-authoring-gate}) before
     * this mechanism is reached — so the keyed shape can no longer show the flood this test's
     * subject silences. The dotted read is the legal shape the mechanism still serves.
     * </p>
     */
    private static final String DM_DEPENDENT = "{\"Core\":{\"Id\":\"R1\"},"
            + "\"Sensitivity\":\"Record\"," + "\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
            + "\"Check\":{\"expression\":\"not empty(AGE) and AGE != DM.AGE\"},"
            + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"AGE\"]}}";

    /** The same dependant as a declared keyed join, for the cases where DM IS present. */
    private static final String DM_DEPENDENT_KEYED = "{\"Core\":{\"Id\":\"R1\"},"
            + "\"Sensitivity\":\"Record\"," + "\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
            + "\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"]}],"
            + "\"Check\":{\"expression\":\"not empty(AGE) and AGE != DM.AGE\"},"
            + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"AGE\"]}}";

    @Test
    void absentAndReported_collapsesToSkipped_notToASilentPass() throws Exception
    {
        Rule rule = load(DM_DEPENDENT);
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1", "S2").str("AGE", "31", "32")
                .build();
        DatasetResolver noDm = resolverOf(Map.of("AE", ae));

        // CONTROL — DM absent and NOT reported by any presence rule: today's behaviour, a flood.
        RuleExecutionResult before = run(rule, ae, noDm, Set.of());
        assertEquals(RuleExecutionStatus.EXECUTED, before.getStatus());
        assertEquals(2, before.getViolations().size(),
                "control: an absent DM makes DM.AGE all-missing, so every row fires");

        // Fix #222 — DM's absence IS reported: the dependant is silenced, and it says so.
        RuleExecutionResult after;
        try (LoggerCapture log = RuleRunnerLogLines.capture())
        {
            after = run(rule, ae, noDm, Set.of("DM"));
            // CJ-2 W4: the collapse is traced once (DEBUG), naming the rule and carrying the reason
            assertEquals(List.of(List.of("R1", String.valueOf(after.getStatusMessage()))),
                    RuleRunnerLogLines.at(log, Level.FINE), log.messages()::toString);
        }
        assertEquals(RuleExecutionStatus.SKIPPED, after.getStatus());
        assertEquals(0, after.getViolations().size());
        assertNotNull(after.getStatusMessage());
        assertTrue(after.getStatusMessage().contains("DM"),
                "the skip reason must name the responsible dataset: " + after.getStatusMessage());
    }


    @Test
    void presentDataset_isNeverSuppressed() throws Exception
    {
        Rule rule = load(DM_DEPENDENT_KEYED);
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1").str("AGE", "31").build();
        IDataTable dm = RealTables.of("DM").str("USUBJID", "S1").str("AGE", "99").build();
        // DM is covered by a presence rule AND present ⇒ the rule evaluates exactly as before.
        // (An inventory-aware resolver: the declared key's All_Or_None group is decided against
        // the inventory, which a plain lambda cannot enumerate.)
        RuleExecutionResult r = run(rule, ae, RealTables.inventoryOf(ae, dm), Set.of("DM"));
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus());
        assertEquals(1, r.getViolations().size(), "31 != 99 is a genuine finding");
    }

    // ----------------------------------------------- K5b: scoped to the DEPENDENCY, not the rule

    /**
     * The {@code CDISC-CG0007} / {@code FDA-SD1085} shape:
     * {@code all[ any[ <local> , <reads DM> ] , <local> ]}. Rule-granular SKIP would delete the
     * purely-local finding — 25 rules / 27 (rule, dataset) pairs in Population B, 18 of the pairs
     * on DM.
     */
    private static final String LOCAL_SIBLING = "{\"Core\":{\"Id\":\"R1\"},"
            + "\"Sensitivity\":\"Record\"," + "\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
            // dotted-only, see DM_DEPENDENT
            + "\"Check\":{\"expression\":"
            + "\"(FLAG == \\\"X\\\" or empty(DM.RFSTDTC)) and not empty(DY)\"},"
            + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"DY\"]}}";

    @Test
    void siblingBranchThatDoesNotReadTheAbsentDatasetStillEvaluates() throws Exception
    {
        Rule rule = load(LOCAL_SIBLING);
        // row 0 fires on the LOCAL disjunct; rows 1/2 only ever fire through the DM disjunct.
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1", "S2", "S3")
                .str("FLAG", "X", "Z", "Z").str("DY", "1", "1", "").build();
        DatasetResolver noDm = resolverOf(Map.of("AE", ae));

        // CONTROL — uncovered DM: empty(DM.RFSTDTC) is true for every row, so the DM disjunct
        // floods rows 0 AND 1.
        RuleExecutionResult before = run(rule, ae, noDm, Set.of());
        assertEquals(List.of(0L, 1L), rows(before));

        // Fix #222 — only the DM disjunct is suppressed. The flood on row 1 goes; the local
        // finding on row 0 SURVIVES, and the rule is NOT skipped.
        RuleExecutionResult after;
        try (LoggerCapture log = RuleRunnerLogLines.capture())
        {
            after = run(rule, ae, noDm, Set.of("DM"));
            // CJ-2 W4: the partial suppression is traced (DEBUG), naming the rule and the dataset
            assertEquals(List.of(List.of("R1", List.of("DM"))),
                    RuleRunnerLogLines.at(log, Level.FINE,
                            "[{0}] readings of absent, already-reported dataset(s) {1} suppressed;"
                                    + " the remaining branches still evaluate"),
                    log.messages()::toString);
        }
        assertEquals(RuleExecutionStatus.EXECUTED, after.getStatus(),
                "a rule with a surviving local branch must not report SKIPPED");
        assertEquals(List.of(0L), rows(after),
                "the purely-local finding must survive — rule-granular SKIP would delete it");
    }


    private static List<Long> rows(RuleExecutionResult result)
    {
        // getRow() is the 0-based row index (getRowNumber() is its 1-based report form).
        return result.getViolations().stream().map(Violation::getRow).sorted().toList();
    }

    // ------------------------------------------------ Fix #358 (D7): split domains are PRESENT


    /**
     * {@link #lbJoinRule} reading LB through a dotted reference only — no {@code Match_Datasets}.
     */
    private static String lbDottedRule(String id)
    {
        return "{\"Core\":{\"Id\":\"" + id + "\"},"
                + "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
                + "\"Check\":{\"expression\":\"empty(LB.LBORRES)\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}";
    }


    /** A record rule whose whole Check depends on the joined LB — the SKIP candidate shape. */
    private static String lbJoinRule(String id)
    {
        return "{\"Core\":{\"Id\":\"" + id + "\"},"
                + "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
                + "\"Match_Datasets\":[{\"Name\":\"LB\",\"Keys\":[\"USUBJID\",\"LBSEQ\"],"
                + "\"Join_Type\":\"left\"}]," + "\"Check\":{\"expression\":\"empty(LB.LBORRES)\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}";
    }


    /**
     * A rule joining {@code LB} on a submission that ships LB <b>split</b> is NOT skipped: the join
     * now resolves the member union, so the dependency is satisfiable and silencing it would hide
     * real findings. ⚠ Built on a real {@code WithInventory} fixture ({@link RealTables}) — this
     * class's {@code resolverOf} is a plain lambda, through which the union branch is unreachable
     * and the case would be vacuous.
     */
    @Test
    void splitDomainCountsAsPresent_ruleIsNotSkipped() throws Exception
    {
        Rule rule = load(lbJoinRule("TEST-SPLIT-PRESENT"));
        IDataTable adlb = RealTables.of("ADLB").str("USUBJID", "U1", "U3").str("LBSEQ", "1", "7")
                .build();
        IDataTable lbch = RealTables.of("lbch").str("DOMAIN", "LB").str("USUBJID", "U1")
                .str("LBSEQ", "1").str("LBORRES", "res-ch").build();
        IDataTable lbhe = RealTables.of("lbhe").str("DOMAIN", "LB").str("USUBJID", "U2")
                .str("LBSEQ", "9").str("LBORRES", "res-he").build();

        RuleExecutionResult res = run(rule, adlb, RealTables.inventoryOf(adlb, lbch, lbhe),
                Set.of("LB"));
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(),
                "a split LB is present — the dependant must run against the union");
        // And it genuinely evaluated: U3's row has no LB match, so the empty() check fires there.
        assertEquals(List.of(1L), rows(res));
    }


    /**
     * {@code PLAN-split-supp-resolution} (Fix #358 lockstep): a split SUPP / SQAP family candidate
     * — {@code SUPPAE} shipped as {@code SUPPAE1} + {@code SUPPAE2} — counts as present, so the
     * dependant runs against the family union instead of being silenced.
     */
    @Test
    void splitSuppFamilyCountsAsPresent_ruleIsNotSkipped() throws Exception
    {
        Rule rule = load("{\"Core\":{\"Id\":\"TEST-SPLIT-SUPP-PRESENT\"},"
                + "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
                + "\"Match_Datasets\":[{\"Name\":\"SUPPAE\",\"Keys\":[\"USUBJID\"],"
                + "\"Join_Type\":\"left\"}],\"Check\":{\"expression\":\"empty(SUPPAE.QVAL)\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}");
        IDataTable ae = RealTables.of("AE").str("DOMAIN", "AE", "AE").str("USUBJID", "U1", "U3")
                .build();
        IDataTable suppae1 = RealTables.of("SUPPAE1").str("RDOMAIN", "AE").str("USUBJID", "U1")
                .str("QNAM", "AETRTEM").str("QVAL", "Y").build();
        IDataTable suppae2 = RealTables.of("SUPPAE2").str("RDOMAIN", "AE").str("USUBJID", "U2")
                .str("QNAM", "AETRTEM").str("QVAL", "N").build();

        RuleExecutionResult res = run(rule, ae, RealTables.inventoryOf(ae, suppae1, suppae2),
                Set.of("SUPPAE"));
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(),
                "a split SUPPAE family is present — the dependant must run against the union");
        assertEquals(List.of(1L), rows(res), "U3's row has no SUPPAE match and fires");
        RuleExecutionResult absent = run(rule, ae, RealTables.inventoryOf(ae), Set.of("SUPPAE"));
        assertEquals(RuleExecutionStatus.SKIPPED, absent.getStatus(),
                "control: without any member the dependency is silenced");
    }


    /**
     * Review F2: a rule that reads the split domain ONLY through a dotted Check reference (no
     * {@code Match_Datasets}) is runnable too — the dotted {@code var_exists} unions (Fix #358 site
     * 7) — so its presence test must be widened as well, or the rule would be silenced while the
     * (equally widened) presence rule no longer reports the domain at all.
     */
    @Test
    void dottedOnlyCandidate_onASplitDomain_isNotSkipped() throws Exception
    {
        Rule rule = load("{\"Core\":{\"Id\":\"TEST-DOTTED-SPLIT\"},"
                + "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
                + "\"Check\":{\"expression\":\"var_exists(LB.LBORRES) and empty(X)\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}");
        IDataTable primary = RealTables.of("ADLB").str("USUBJID", "U1", "U2").str("X", "v", "")
                .build();
        IDataTable lbch = RealTables.of("lbch").str("DOMAIN", "LB").str("USUBJID", "U1")
                .str("LBORRES", "res-ch").build();
        IDataTable lbhe = RealTables.of("lbhe").str("DOMAIN", "LB").str("USUBJID", "U2")
                .str("LBORRES", "res-he").build();

        RuleExecutionResult res = run(rule, primary, RealTables.inventoryOf(primary, lbch, lbhe),
                Set.of("LB"));
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(),
                "a dotted-only reader of a split domain must run, not be silenced: "
                        + res.getStatusMessage());
        assertEquals(List.of(1L), rows(res), "var_exists(LB.LBORRES) is true via the union");

        // Control: LB truly absent -> the covered dependant still SKIPs.
        IDataTable dm = RealTables.of("DM").str("DOMAIN", "DM").str("USUBJID", "U1").build();
        RuleExecutionResult absent = run(rule, primary, RealTables.inventoryOf(primary, dm),
                Set.of("LB"));
        assertEquals(RuleExecutionStatus.SKIPPED, absent.getStatus());
    }


    /**
     * Control: with no LB member at all, the covered dependant still SKIPs exactly as before —
     * through {@code isPresentAsDomain} answering "absent", which is the branch this control guards
     * (sabotaged to always-true, the rule RUNS and this reds). ⚑ Dotted-only (review round 4, H3):
     * the keyed shape now SKIPs by requirement (P8) before the presence test is consulted, so it
     * could no longer tell a sabotaged presence test from a working one.
     */
    @Test
    void trulyAbsentDomain_staysSkipped() throws Exception
    {
        Rule rule = load(lbDottedRule("TEST-SPLIT-ABSENT"));
        IDataTable adlb = RealTables.of("ADLB").str("USUBJID", "U1").str("LBSEQ", "1").build();
        IDataTable dm = RealTables.of("DM").str("DOMAIN", "DM").str("USUBJID", "U1").build();
        RuleExecutionResult res = run(rule, adlb, RealTables.inventoryOf(adlb, dm), Set.of("LB"));
        assertEquals(RuleExecutionStatus.SKIPPED, res.getStatus());
        assertTrue(res.getStatusMessage() != null && res.getStatusMessage().contains("LB"),
                String.valueOf(res.getStatusMessage()));
    }

    // ------------------------------------------------------------ K5c: the intent opt-out


    /**
     * {@code CDISC-SEND-0105}'s shape — <i>"SPECIES is empty in DM AND TS does not carry it"</i>.
     * TS's absence is one of the <b>disjuncts being tested</b>, not a precondition, so SKIP must
     * not apply however well-covered TS is.
     */
    private static String speciesRule(String id)
    {
        return "{\"Core\":{\"Id\":\"" + id + "\"},"
                + "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
                // dotted-only, see DM_DEPENDENT
                + "\"Check\":{\"expression\":\"empty(SPECIES) and empty(TS.TSVAL)\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"SPECIES\"]}}";
    }


    @Test
    void intentOptOutRulesAreNeverSilenced() throws Exception
    {
        IDataTable dm = RealTables.of("DM").str("STUDYID", "S").str("SPECIES", "").build();
        DatasetResolver noTs = resolverOf(Map.of("DM", dm));

        // A rule of the SAME SHAPE but outside the opt-out collapses, as it should.
        RuleExecutionResult other = run(load(speciesRule("SOME-OTHER-RULE")), dm, noTs,
                Set.of("TS"));
        assertEquals(RuleExecutionStatus.SKIPPED, other.getStatus());

        // ⚠ Each of the four opted-out ids keeps its finding.
        for (String id : AbsentDatasetSkip.INTENT_OPT_OUT_RULE_IDS)
        {
            RuleExecutionResult r = run(load(speciesRule(id)), dm, noTs, Set.of("TS"));
            assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), id + " must not be skipped");
            assertEquals(1, r.getViolations().size(),
                    id + " tests TS's absence — silencing it destroys the finding");
        }
    }


    /**
     * {@code FDA-SE1148}'s shape: a {@code read_value(TSVAL, domain=TS, …)} binding with the BARE
     * dataset spelling (D10: {@code domain=TS} and {@code domain="TS"} name one dataset), read by
     * the check.
     */
    private static String tsReaderRule(String id, String domainSpelling)
    {
        return "{\"Core\":{\"Id\":\"" + id + "\"},"
                + "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
                + "\"Bindings\":[{\"name\":\"$exp_start\",\"expression\":\"read_value(TSVAL, domain="
                + domainSpelling + ", filter=(TSPARMCD==\\\"EXPSTDTC\\\"), mode=\\\"FIRST\\\")\"}],"
                + "\"Check\":{\"expression\":\"not empty(EXSTDTC) and date(EXSTDTC) < date($exp_start)\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"EXSTDTC\"]}}";
    }


    /**
     * {@code OQ10} (owner 2026-10-16, ⓐ: <i>"treat the bare spelling as the quoted one"</i>): the
     * reader arm of the absent-dataset skip suppresses a {@code domain=TS} kwarg exactly as it
     * suppresses {@code domain="TS"} — the candidate collector already took both spellings (D10),
     * the reader arm only the quoted one, so {@code FDA-SE1148}–{@code SE1151} PASSED silently on
     * an unpositionable {@code date("")} where TS was absent and reported. Fix #222's ruling (a
     * reading of an absent, reported dataset yields no finding — SKIPPED) now applies to them.
     */
    @Test
    void aBareDomainSpellingIsSuppressedLikeTheQuotedOne() throws Exception
    {
        IDataTable ex = RealTables.of("EX").str("USUBJID", "S1").str("EXSTDTC", "2019-01-01")
                .build();
        DatasetResolver noTs = resolverOf(Map.of("EX", ex));

        RuleExecutionResult quoted = run(load(tsReaderRule("R1", "\\\"TS\\\"")), ex, noTs,
                Set.of("TS"));
        assertEquals(RuleExecutionStatus.SKIPPED, quoted.getStatus(),
                "control: the quoted spelling was always suppressed");

        RuleExecutionResult bare = run(load(tsReaderRule("R1", "TS")), ex, noTs, Set.of("TS"));
        assertEquals(RuleExecutionStatus.SKIPPED, bare.getStatus(),
                "OQ10: the bare spelling names the same absent, reported dataset — "
                        + bare.getStatusMessage());
        assertTrue(String.valueOf(bare.getStatusMessage()).contains("TS"),
                "the skip reason names TS: " + bare.getStatusMessage());

        // controls: TS absent but NOT reported ⇒ the rule evaluates (no finding: date("") never
        // positions); an opted-out id keeps evaluating however TS is spelled
        RuleExecutionResult unreported = run(load(tsReaderRule("R1", "TS")), ex, noTs, Set.of());
        assertEquals(RuleExecutionStatus.EXECUTED, unreported.getStatus());
        assertEquals(0, unreported.getViolations().size());
        RuleExecutionResult optedOut = run(load(tsReaderRule("CDISC-SEND-0105", "TS")), ex, noTs,
                Set.of("TS"));
        assertEquals(RuleExecutionStatus.EXECUTED, optedOut.getStatus(),
                "INTENT_OPT_OUT_RULE_IDS is untouched by OQ10");
    }


    @Test
    void theOptOutPopulationIsTheFourRulesStep1Derived()
    {
        // Pinned from Fix #207's derivation (documentation/derivation/intent-absence-opt-out.tsv).
        // Widening this set silently exempts rules nobody adjudicated, so it is asserted verbatim.
        assertEquals(Set.of("CDISC-SEND-0105", "CDISC-SEND-0105.1", "CDISC-SEND-0106",
                "CDISC-SEND-0106.1"), AbsentDatasetSkip.INTENT_OPT_OUT_RULE_IDS);
    }

    // -------------------------------------------------------- the mechanism cannot eat itself


    @Test
    void aPresenceRuleStillFiresOnItsOwnAbsentDataset() throws Exception
    {
        // ds_exists is the question, never a "reading" — suppressing it would make the guarantee
        // silence the very rule it rests on.
        Rule presence = load(presenceRule("CDISC-CG0368", "DM"));
        IDataTable ae = ds("AE");
        RuleExecutionResult r = run(presence, ae, resolverOf(Map.of("AE", ae)), Set.of("DM"));
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus());
        assertEquals(1, r.getViolations().size(), "the presence rule must still report DM absent");
    }


    @Test
    void aRuleNeverSuppressesReadingsOfTheDatasetItRunsAgainst() throws Exception
    {
        Rule rule = load("{\"Core\":{\"Id\":\"R1\"},"
                + "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
                + "\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"]}],"
                + "\"Check\":{\"expression\":\"not empty(AGE) and AGE != DM.AGE\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"AGE\"]}}");
        // The primary IS DM, so DM cannot be "absent" here whatever the resolver says.
        AbsentDatasetSkip.Decision d = ExecCalls.decide(rule, _ -> null, Set.of("DM"), "DM", "DM");
        assertFalse(d.applies());
    }


    @Test
    void aPresenceTestInsideABranchIsNeverSuppressedEither() throws Exception
    {
        // The narrower half of the same guard, and the one that needs a rule to reach the dataset
        // BOTH ways: `any[ ds_not_exists(EX) , <reads EX.EXDOSE> ]`. Suppressing the second
        // disjunct is right — it cannot be assessed. Suppressing the FIRST would invert the rule's
        // meaning, because ds_not_exists is the question, not a reading, and the whole rule would
        // collapse to SKIPPED on exactly the input it exists to report.
        Rule rule = load("{\"Core\":{\"Id\":\"R1\"},"
                + "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
                // dotted-only, see DM_DEPENDENT
                + "\"Check\":{\"expression\":"
                + "\"not ds_exists(\\\"EX\\\") or not empty(EX.EXDOSE)\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}");
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1").build();
        RuleExecutionResult r = run(rule, ae, resolverOf(Map.of("AE", ae)), Set.of("EX"));
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(),
                "the ds_not_exists disjunct survives, so the rule is not skipped");
        assertEquals(1, r.getViolations().size(), "and it still reports that EX is absent");
    }

    // ------------------------------------------------ the operation-domain arm (~80 % of deps)


    @Test
    void anOperationPinnedToAnAbsentReportedDomainIsSuppressed() throws Exception
    {
        Rule rule = load("{\"Core\":{\"Id\":\"R1\"},"
                + "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
                + "\"Bindings\":[{\"name\": \"$ta_armcd\", \"expression\": \"distinct(ARMCD, domain=\\\"TA\\\")\"}],"
                + "\"Check\":{\"expression\":\"ARMCD not in $ta_armcd\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"ARMCD\"]}}");
        IDataTable dm = RealTables.of("DM").str("ARMCD", "A", "B").build();
        DatasetResolver noTa = resolverOf(Map.of("DM", dm));

        // CONTROL — uncovered TA: the reference set is empty, so every row "does not match".
        assertEquals(2, run(rule, dm, noTa, Set.of()).getViolations().size());

        // Fix #222 — TA's absence is reported, so the mismatch nobody could assess is silenced.
        RuleExecutionResult after = run(rule, dm, noTa, Set.of("TA"));
        assertEquals(RuleExecutionStatus.SKIPPED, after.getStatus());
        assertTrue(after.getStatusMessage() != null && after.getStatusMessage().contains("TA"));
    }

    // ---------------------------------------------------------------- the rewrite, in isolation


    @Test
    void notIsOpaque_anUnevaluableNegationIsFalseNotTrue() throws Exception
    {
        // `not <reads DM>` must suppress to FALSE. Descending into the `not` and folding its
        // operand to false would invert it to TRUE — a fabricated finding on an absent dataset.
        // ⚑ Dotted-only (review round 4, H1): with a declared keyed join this class's plain-lambda
        // resolver made the rule SKIP as undecidable before the rewrite ran, and the case proved
        // nothing (a sabotaged rewrite stayed green). Sabotage control: suppress() descending into
        // `not` and inverting reds this with 2 fabricated findings.
        Rule rule = load("{\"Core\":{\"Id\":\"R1\"},"
                + "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
                + "\"Check\":{\"expression\":\"not empty(DM.RFSTDTC)\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}");
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1", "S2").build();
        RuleExecutionResult r = run(rule, ae, resolverOf(Map.of("AE", ae)), Set.of("DM"));
        assertEquals(RuleExecutionStatus.SKIPPED, r.getStatus());
        assertEquals(0, r.getViolations().size());
    }


    @Test
    void anUncoveredDatasetChangesNothingAtAll() throws Exception
    {
        // The precondition is the whole design: a dataset whose absence NOTHING reports must keep
        // today's behaviour, whatever it is. (§0.5 stratum C — every intent case sits here.)
        Rule rule = load(DM_DEPENDENT);
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1").str("AGE", "31").build();
        AbsentDatasetSkip.Decision d = ExecCalls.decide(rule, resolverOf(Map.of("AE", ae)),
                Set.of("TS", "EX"), "AE", "AE");
        assertFalse(d.applies());
        assertEquals(List.of(), d.suppressedDatasets());
    }


    @Test
    void declaredButUnreadDatasetsAreNotSuppressed() throws Exception
    {
        // A Match_Datasets entry the Check never dereferences names a dataset but reads nothing
        // from it — there is no leaf to silence, so the rule must run untouched even though DM is
        // absent AND reported. The subject is decide()'s `removeIf(!readsAny)` filter: delete it
        // and DM is "suppressed", d.applies() turns true and this reds. ⚑ The entry is KEYLESS
        // (review round 4, H2): a keyed entry would be declared (§5.7) and SKIP by requirement on
        // the absent DM before the filter is reached, and a present DM would pass on the presence
        // test instead of the filter. A keyless entry is legal, judged by no declaration gate, and
        // still makes DM a candidate.
        Rule rule = load("{\"Core\":{\"Id\":\"R1\"},"
                + "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
                + "\"Match_Datasets\":[{\"Name\":\"DM\"}],"
                + "\"Check\":{\"expression\":\"not empty(AGE)\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"AGE\"]}}");
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1").str("AGE", "31").build();
        AbsentDatasetSkip.Decision d = ExecCalls.decide(rule, resolverOf(Map.of("AE", ae)),
                Set.of("DM"), "AE", "AE");
        assertFalse(d.applies(), "DM is named but never read: " + d.suppressedDatasets());
        RuleExecutionResult r = run(rule, ae, resolverOf(Map.of("AE", ae)), Set.of("DM"));
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(),
                String.valueOf(r.getStatusMessage()));
        assertEquals(1, r.getViolations().size());
    }


    @Test
    void everySuppressedDatasetIsNamedInTheSkipReason() throws Exception
    {
        Rule rule = load("{\"Core\":{\"Id\":\"R1\"},"
                + "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
                // dotted-only, see DM_DEPENDENT
                + "\"Check\":{\"expression\":\"empty(DM.AGE) and empty(TS.TSVAL)\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}");
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1").str("STUDYID", "S").build();
        RuleExecutionResult r = run(rule, ae, resolverOf(Map.of("AE", ae)), Set.of("DM", "TS"));
        assertEquals(RuleExecutionStatus.SKIPPED, r.getStatus());
        String reason = r.getStatusMessage();
        assertNotNull(reason);
        assertTrue(reason.contains("DM") && reason.contains("TS"),
                "both responsible datasets must be named: " + reason);
    }


    @Test
    void anEmptyCoverageSetIsBehaviourIdenticalToThePreFixEngine() throws Exception
    {
        Rule rule = load(DM_DEPENDENT);
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1", "S2").str("AGE", "31", "32")
                .build();
        DatasetResolver noDm = resolverOf(Map.of("AE", ae));
        Map<Long, Map<String, String>> withCoverage = valuesOf(run(rule, ae, noDm, Set.of()));
        // The 11-argument overload (every pre-Fix #222 caller) must route to the same behaviour.
        Map<Long, Map<String, String>> legacyOverload = valuesOf(RuleRunnerCalls.execute(rule, ae,
                noDm, "AE", null, null, null, Integer.MAX_VALUE, null, null, null));
        assertEquals(legacyOverload, withCoverage);
        assertEquals(2, withCoverage.size());
    }


    private static Map<Long, Map<String, String>> valuesOf(RuleExecutionResult result)
    {
        Map<Long, Map<String, String>> out = new LinkedHashMap<>();
        for (Violation v : result.getViolations())
        {
            out.put(v.getRowNumber(), v.getValues());
        }
        return out;
    }

    // ------------------------------------------------- CJ-2 W1: the walkers at every position


    static Stream<ExprNesting.Placed> dottedReadPlacements()
    {
        return ExprNesting.operandAndCall("DM.ARMCD", "\"x\"", NoCheckAssertions.NEUTRAL_CHECK);
    }


    /**
     * CJ-2 W1: both walkers of the absent-dataset decision descend into every composite position —
     * the candidate collector ({@code referencedDatasets}) finds the dotted read of DM wherever it
     * stands, and the reader test ({@code readsAny}) answers that it reads DM and does not read LB.
     * The second half is what an {@code and} / {@code or} part that answered "reads" for every part
     * would get wrong.
     */
    @ParameterizedTest
    @MethodSource("dottedReadPlacements")
    void aNestedDottedReadIsSeenAtEveryPosition(ExprNesting.Placed placed)
    {
        Rule rule = new Rule();
        net.cumba.corej.core.expr.ast.Expr check = CheckExpressionParser.parse(placed.text());
        assertEquals(Set.of("DM"), AbsentDatasetSkip.referencedDatasets(rule, check),
                placed.text());
        assertTrue(AbsentDatasetSkip.readsAny(check, rule, Set.of("DM")), placed.text());
        assertFalse(AbsentDatasetSkip.readsAny(check, rule, Set.of("LB")), placed.text());
    }


    /**
     * CJ-2 W3: the candidate collector reads a dataset from exactly the two reference kinds that
     * dereference one — a dotted column ({@code DM.ARMCD}) and the join-match flag
     * ({@code DM._matched_}, D88: it reads the joined dataset as a dotted column does) — and from
     * no sibling kind: a bare column, a {@code --} template and a {@code $} reference name no
     * dataset.
     */
    @Test
    void onlyADottedReadAndAMatchedFlagNameACandidateDataset()
    {
        Map<String, Set<String>> expected = new LinkedHashMap<>();
        expected.put("DM.ARMCD == \"x\"", Set.of("DM"));
        expected.put("not DM._matched_", Set.of("DM"));
        expected.put("ARMCD == \"x\"", Set.of());
        expected.put("--ARMCD == \"x\"", Set.of());
        expected.put("$b == \"x\"", Set.of());
        expected.forEach((text, datasets) -> assertEquals(datasets,
                AbsentDatasetSkip.referencedDatasets(new Rule(), CheckExpressionParser.parse(text)),
                text));
    }

    // ------------------------------------------------- CJ-2 W5: the returned decision content


    private static Rule ruleWithId(String id)
    {
        Rule rule = new Rule();
        net.cumba.corej.core.model.RuleCore core = new net.cumba.corej.core.model.RuleCore();
        core.setId(id);
        rule.setCore(core);
        return rule;
    }


    private static net.cumba.corej.core.model.MatchDataset match(String name)
    {
        net.cumba.corej.core.model.MatchDataset md = new net.cumba.corej.core.model.MatchDataset();
        md.setName(name);
        return md;
    }


    /**
     * CJ-2 W5 (RETVAL): an intent opt-out rule is decided {@link AbsentDatasetSkip.Decision#NONE} —
     * the very constant, never a {@code null} — on data where a rule of the same shape outside the
     * opt-out collapses (the control).
     */
    @Test
    void anOptOutRuleIsDecidedTheNoneConstant()
    {
        net.cumba.corej.core.expr.ast.Expr check = CheckExpressionParser
                .parse("empty(SPECIES) and empty(TS.TSVAL)");
        DatasetResolver noTs = resolverOf(Map.of());
        AbsentDatasetSkip.Decision control = AbsentDatasetSkip.decide(ruleWithId("OTHER-1"), check,
                noTs, Set.of("TS"), Set.of(), "DM", "DM");
        assertEquals(List.of("TS"), control.suppressedDatasets(), "premise: the shape collapses");
        for (String id : AbsentDatasetSkip.INTENT_OPT_OUT_RULE_IDS)
        {
            assertSame(AbsentDatasetSkip.Decision.NONE, AbsentDatasetSkip.decide(ruleWithId(id),
                    check, noTs, Set.of("TS"), Set.of(), "DM", "DM"), id);
        }
        // and a level with no compiled expression is decided NONE too — through both overloads
        assertSame(AbsentDatasetSkip.Decision.NONE, AbsentDatasetSkip.decide(ruleWithId("OTHER-1"),
                null, noTs, Set.of("TS"), Set.of(), "DM", "DM"));
        assertSame(AbsentDatasetSkip.Decision.NONE, AbsentDatasetSkip.decide(ruleWithId("OTHER-1"),
                noTs, Set.of("TS"), Set.of(), "DM", "DM"));
    }


    /**
     * CJ-2 W5 (RETVAL): an {@code or} whose every part reads the absent dataset folds to the
     * literal {@code false} — the collapse marker the decision tests for.
     */
    @Test
    void anOrWhoseEveryPartReadsTheAbsentDatasetFoldsToFalse()
    {
        assertEquals(
                new net.cumba.corej.core.expr.ast.Expr.Lit(
                        net.cumba.corej.core.expr.ast.Expr.LitKind.BOOL, false),
                AbsentDatasetSkip.suppress(
                        CheckExpressionParser.parse("empty(LB.LBORRES) or LB.LBTESTCD == \"X\""),
                        new Rule(), Set.of("LB")));
        assertEquals(CheckExpressionParser.parse("empty(AETERM)"),
                AbsentDatasetSkip.suppress(
                        CheckExpressionParser.parse("empty(LB.LBORRES) or empty(AETERM)"),
                        new Rule(), Set.of("LB")),
                "the control: the surviving part is the rewrite");
    }


    /**
     * CJ-2 W5 (SIDEFX / RETVAL): a {@code Match_Datasets} name is a widened candidate on both
     * surfaces — with a Check and without one — so a requirement on a name the rule reaches only
     * through its join takes the widened predicate ({@code resolvesExactOnly} answers
     * {@code false}); a name reached only through a compiled binding's dotted read, with no Check
     * to widen it, is the exact-name case.
     */
    @Test
    void aJoinedNameIsWidenedWithAndWithoutACheck()
    {
        Rule withCheck = new Rule();
        withCheck.setMatchDatasets(List.of(match("LB")));
        withCheck.setCheckExpr(CheckExpressionParser.parse("USUBJID == \"x\""));
        assertEquals(Set.of("LB"),
                AbsentDatasetSkip.referencedDatasets(withCheck, withCheck.getCheckExpr()),
                "premise: the join names the candidate");
        assertFalse(AbsentDatasetSkip.resolvesExactOnly(withCheck, "LB"));

        Rule noCheck = new Rule();
        noCheck.setMatchDatasets(List.of(match("LB")));
        assertFalse(AbsentDatasetSkip.resolvesExactOnly(noCheck, "LB"));

        Rule bindingOnly = new Rule();
        bindingOnly.setCompiledBindings(List.of(new net.cumba.corej.core.model.CompiledBinding("$v",
                CheckExpressionParser.parse("LB.LBORRES"), List.of(), null)));
        assertTrue(AbsentDatasetSkip.resolvesExactOnly(bindingOnly, "LB"),
                "no Check: a binding's dotted read is not widened");
        assertFalse(AbsentDatasetSkip.resolvesExactOnly(bindingOnly, "DM"),
                "a name the rule never reaches answers the widened predicate");
    }


    /**
     * CJ-2 W5 (SIDEFX): a name-argument call spelling its column as a quoted {@code "D.X"} names
     * the dataset {@code D} — the string is never a dotted reference the walk would descend into.
     */
    @Test
    void aQuotedDottedNameArgumentNamesItsDataset()
    {
        assertEquals(Set.of("AE"), AbsentDatasetSkip.referencedDatasets(new Rule(),
                CheckExpressionParser.parse("var_exists(\"AE.AESMIE\")")));
        assertEquals(Set.of(),
                AbsentDatasetSkip.referencedDatasets(new Rule(),
                        CheckExpressionParser.parse("var_exists(\"AESMIE\")")),
                "an unqualified name names no dataset");
    }


    /**
     * CJ-2 W5 (BOOLRET): a binding read through a cycle (a hand-built rule — a loadable rule has
     * none) reads nothing on its second visit, so a cycle that never touches the dataset reads it
     * not; a cycle with a dotted read of it does.
     */
    @Test
    void aCyclicBindingReadsOnlyWhatItsExpressionsRead()
    {
        Rule rule = new Rule();
        rule.setCompiledBindings(List.of(
                new net.cumba.corej.core.model.CompiledBinding("$a",
                        CheckExpressionParser.parse("$b"), List.of(), null),
                new net.cumba.corej.core.model.CompiledBinding("$b",
                        CheckExpressionParser.parse("$a"), List.of(), null)));
        assertFalse(AbsentDatasetSkip.readsAny(CheckExpressionParser.parse("$a == \"x\""), rule,
                Set.of("LB")));
        Rule reading = new Rule();
        reading.setCompiledBindings(List.of(
                new net.cumba.corej.core.model.CompiledBinding("$a",
                        CheckExpressionParser.parse("$b"), List.of(), null),
                new net.cumba.corej.core.model.CompiledBinding("$b",
                        CheckExpressionParser.parse("concat($a, LB.LBORRES)"), List.of(), null)));
        assertTrue(AbsentDatasetSkip.readsAny(CheckExpressionParser.parse("$a == \"x\""), reading,
                Set.of("LB")), "the control: the cycle reads LB");
    }


    /**
     * CJ-2 W5 (RETVAL), Plan C: a level-keyed rule whose EVERY level collapses on a reported absent
     * dataset is SKIPPED, the reason naming the union of the responsible datasets across levels.
     */
    @Test
    void everyLevelCollapsedSkipsNamingEveryLevelsDataset() throws Exception
    {
        Rule rule = load("{\"Core\":{\"Id\":\"R1\"},\"Sensitivity\":\"Record\","
                + "\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
                + "\"Check\":{\"ERROR\":{\"expression\":\"empty(DM.AGE)\"},"
                + "\"WARNING\":{\"expression\":\"empty(TS.TSVAL)\"}},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}");
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1").str("STUDYID", "S").build();
        RuleExecutionResult r = run(rule, ae, resolverOf(Map.of("AE", ae)), Set.of("DM", "TS"));
        assertEquals(RuleExecutionStatus.SKIPPED, r.getStatus(), r.getStatusMessage());
        String reason = r.getStatusMessage();
        assertNotNull(reason, "the merged decision carries its reason");
        assertTrue(reason.contains("DM") && reason.contains("TS"),
                "both levels' datasets are named: " + reason);
    }


    /** A hand-built rule of unrestricted scope whose Check is {@code check}. */
    private static Rule checking(String check)
    {
        Rule rule = new Rule();
        rule.setCheckExpr(CheckExpressionParser.parse(check));
        return rule;
    }


    /**
     * CJ-2 W6 (NC-BRANCH / NULLEMPTY): a rule declaring a level map is no bare presence rule, and a
     * non-presence Check names no dataset — both answer {@code null}, never a blank name; an EMPTY
     * level map is no level map, so the plain presence Check still names its dataset.
     */
    @Test
    void onlyAPlainPresenceCheckNamesADataset() throws Exception
    {
        assertEquals("TA", AbsentDatasetSkip.barePresenceDataset(checking("not ds_exists(\"TA\")")),
                "premise: the bare shape names its dataset");
        Rule emptyLevels = checking("not ds_exists(\"TA\")");
        emptyLevels.setCheckLevels(new LinkedHashMap<>());
        assertEquals("TA", AbsentDatasetSkip.barePresenceDataset(emptyLevels));
        Rule leveled = load("{\"Core\":{\"Id\":\"R1\"},\"Sensitivity\":\"Study\","
                + "\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
                + "\"Check\":{\"ERROR\":{\"expression\":\"not ds_exists(\\\"TA\\\")\"}},"
                + "\"Outcome\":{\"Message\":\"TA is not present\"}}");
        assertNull(AbsentDatasetSkip.barePresenceDataset(leveled));
        assertNull(AbsentDatasetSkip.barePresenceDataset(checking("empty(AETERM)")));
        assertEquals(Set.of(),
                AbsentDatasetSkip.reportedDatasets(List.of(leveled, checking("empty(AETERM)"))));
    }


    /**
     * CJ-2 W6 (LOGIC): an {@code and} whose part was rewritten (not collapsed) keeps EVERY part —
     * the rewrite replaces the one part, never the conjunction.
     */
    @Test
    void anAndKeepsAllItsPartsWhenOneIsRewritten()
    {
        assertEquals(CheckExpressionParser.parse("empty(AETERM) and empty(AESEV)"),
                AbsentDatasetSkip.suppress(
                        CheckExpressionParser
                                .parse("(empty(LB.LBORRES) or empty(AETERM)) and empty(AESEV)"),
                        new Rule(), Set.of("LB")));
    }


    /**
     * CJ-2 W6 (EMPTY / LOGIC): only a name-argument call reads the dataset its quoted first
     * argument names, and only that dataset — a quoted dotted text in any other call is a value,
     * never a read.
     */
    @Test
    void aQuotedNameReadsItsDatasetOnlyInANameSlot()
    {
        Rule rule = new Rule();
        assertTrue(AbsentDatasetSkip.readsAny(
                CheckExpressionParser.parse("var_exists(\"AE.AESMIE\")"), rule, Set.of("AE")));
        assertFalse(
                AbsentDatasetSkip.readsAny(CheckExpressionParser.parse("var_exists(\"AE.AESMIE\")"),
                        rule, Set.of("LB")),
                "another dataset is not read");
        assertFalse(AbsentDatasetSkip.readsAny(
                CheckExpressionParser.parse("upper(\"AE.AESMIE\") == \"x\""), rule, Set.of("AE")),
                "a value argument names no dataset");
    }
}
