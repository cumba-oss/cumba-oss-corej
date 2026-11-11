package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.JoinType;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.corej.core.report.ValidationReportBuilder;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.report.Severity;
import net.cumba.datatable.report.ValidationFinding;
import net.cumba.datatable.testkit.LoggerCapture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Plan C phase 4 — per-level evaluation: first claim, ladder order, the run threshold, and the
 * per-level {@code Message} (§3.4 / §3.6).
 *
 * <p>
 * ⭐ Every rule here is <b>multi-level</b> on purpose. The single-level path is asserted by the
 * other 4 289 tests of this module and by the byte-identical findings snapshot; what needs pinning
 * is the behaviour that only exists once a rule declares a second rung.
 * </p>
 */
class RuleCheckLevelsExecutionTest
{

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());

    /** A four-row table whose single column separates the four ladder rungs. */
    private static IDataTable table()
    {
        return RealTables.of("AE").str("A", "a", "b", "c", "d").build();
    }


    private static Rule rule(String aBody) throws IOException
    {
        Rule rule = YAML.readValue("""
                Core:
                  Id: "T-LEVELS"
                Description: "Raise an error when something is wrong."
                """ + aBody, Rule.class);
        rule.setSensitivity(Sensitivity.RECORD);
        // KeyMatchRowExpander refuses an absent Join_Type since U15 of
        // PLAN-retire-dead-multi-match-lookup (the loader stamps `inner`; these hand-built
        // fixtures used to fall through to `left`). `left` keeps every assertion as it was.
        if (rule.getMatchDatasets() != null)
        {
            for (MatchDataset md : rule.getMatchDatasets())
            {
                if (JoinType.isAbsent(md.getJoinType()))
                {
                    md.setJoinType(JoinType.LEFT.getJsonValue());
                }
            }
        }
        Outcome outcome = rule.getOutcome();
        if (outcome == null)
        {
            outcome = new Outcome();
            outcome.setMessage("the rule message");
            rule.setOutcome(outcome);
        }
        outcome.setOutputVariables(List.of("A"));
        // The §3.3 grammar gates themselves are pinned by RuleCheckLevelsLoadTest; here the
        // assertion only guards the fixtures from a silent typo.
        assertNull(rule.getRawCheckLevels(), "fixture must parse clean");
        RulePackageLoader.installNativeExpr(rule);
        assertNull(rule.getLoadError(), "fixture must load clean");
        return rule;
    }


    private static RuleExecutionResult run(Rule aRule, Severity aThreshold)
    {
        return run(aRule, table(), aThreshold);
    }


    private static RuleExecutionResult run(Rule aRule, IDataTable aTable, Severity aThreshold)
    {
        return RuleRunnerCalls.execute(aRule, aTable, _ -> null, "AE", null, null, null,
                Integer.MAX_VALUE, null, null, null, Set.of(), Set.of(), aThreshold);
    }


    /** The rule of the worked example: ERROR is entailed by INFO, so first-claim decides. */
    private static Rule entailedPair() throws IOException
    {
        return rule("""
                Check:
                  ERROR:
                    expression: >-
                      A == "a"
                  INFO:
                    expression: >-
                      A == "a" or A == "b"
                """);
    }

    // ------------------------------------------------------------------ first claim


    @Test
    @DisplayName("a two-level rule fires ONCE per row, at the stricter level")
    void firstClaimWins() throws IOException
    {
        RuleExecutionResult r = run(entailedPair(), Severity.INFO);

        assertEquals(2, r.getViolationCount(),
                "row 'a' satisfies BOTH levels and must be reported once, not twice");
        assertEquals(List.of(0L, 1L), r.getViolations().stream().map(Violation::getRow).toList());
        assertEquals(Severity.ERROR, r.getViolations().get(0).getLevel(),
                "the stricter level claims the row it fires on");
        assertEquals(Severity.INFO, r.getViolations().get(1).getLevel(),
                "the weaker level keeps the rows the stricter one did not claim");
    }


    @Test
    @DisplayName("levels are tried REJECT → ERROR → WARNING → INFO, whatever the file order")
    void ladderOrderDecidesTheClaimant() throws IOException
    {
        // Authored weakest-first on purpose; each level's predicate subsumes the stricter ones, so
        // the level that claims each row is decided by the ladder alone.
        Rule rule = rule("""
                Severity: "Reject"
                Check:
                  INFO:
                    expression: >-
                      A == "a" or A == "b" or A == "c" or A == "d"
                  WARNING:
                    expression: >-
                      A == "a" or A == "b" or A == "c"
                  ERROR:
                    expression: >-
                      A == "a" or A == "b"
                  REJECT:
                    expression: >-
                      A == "a"
                """);
        RuleExecutionResult r = run(rule, Severity.INFO);

        assertEquals(4, r.getViolationCount(), "four rows, four findings — never sixteen");
        assertEquals(List.of(Severity.REJECT, Severity.ERROR, Severity.WARNING, Severity.INFO),
                r.getViolations().stream().map(Violation::getLevel).toList(),
                "the ladder, not the authored order");
    }

    // ------------------------------------------------------------------ the run threshold


    @Test
    @DisplayName("the DEFAULT threshold (Warning) evaluates REJECT+ERROR+WARNING and excludes INFO")
    void defaultThresholdExcludesInfo() throws IOException
    {
        RuleExecutionResult r = run(entailedPair(), EngineLimits.DEFAULT_SEVERITY_THRESHOLD);

        assertEquals(1, r.getViolationCount(),
                "the INFO level was not evaluated at all, so row 'b' is not reported");
        assertEquals(Severity.ERROR, r.getViolations().getFirst().getLevel());
    }


    @Test
    @DisplayName("a threshold above a rule's ONLY level SKIPs it with a reason — not EXECUTED/0")
    void thresholdAboveTheOnlyLevelSkipsWithAReason() throws IOException
    {
        Rule infoOnly = rule("""
                Severity: "Info"
                Check:
                  expression: >-
                    A == "a"
                """);
        RuleExecutionResult r;
        try (LoggerCapture log = RuleRunnerLogLines.capture())
        {
            r = run(infoOnly, EngineLimits.DEFAULT_SEVERITY_THRESHOLD);
            // CJ-2 W4: the skip is traced once (DEBUG), naming the rule and carrying the reason
            assertEquals(List.of(List.of("T-LEVELS", String.valueOf(r.getStatusMessage()))),
                    RuleRunnerLogLines.at(log, Level.FINE), log.messages()::toString);
        }

        assertEquals(RuleExecutionStatus.SKIPPED, r.getStatus(),
                "a rule that reports PASS when it was never evaluated is a false assurance");
        assertNotNull(r.getStatusMessage());
        assertTrue(r.getStatusMessage().contains("below the run severity threshold"),
                r.getStatusMessage());
        assertTrue(r.getStatusMessage().contains("Warning"),
                () -> "the reason names the threshold: " + r.getStatusMessage());
        assertFalse(r.hasViolations());

        assertEquals(RuleExecutionStatus.EXECUTED, run(infoOnly, Severity.INFO).getStatus(),
                "and it runs normally once the run asks for its rung");
    }


    @Test
    @DisplayName("a threshold BELOW a rule's declared levels changes nothing")
    void thresholdBelowEveryLevelIsANoOp() throws IOException
    {
        Rule errorOnly = rule("""
                Check:
                  expression: >-
                    A == "a"
                """);
        assertEquals(1, run(errorOnly, Severity.INFO).getViolationCount());
        assertEquals(1,
                run(errorOnly, EngineLimits.DEFAULT_SEVERITY_THRESHOLD).getViolationCount());
    }

    // ------------------------------------------------------------------ the per-level Message


    @Test
    @DisplayName("a level's own Message is reported; a level without one falls back to Outcome")
    void perLevelMessageIsResolvedFromTheClaimingLevel() throws IOException
    {
        Rule rule = rule("""
                Outcome:
                  Message: "the rule message"
                Check:
                  ERROR:
                    expression: >-
                      A == "a"
                    Message: "definitely wrong"
                  INFO:
                    expression: >-
                      A == "a" or A == "b"
                """);
        RuleExecutionResult result = run(rule, Severity.INFO);

        List<ValidationFinding> findings = new ValidationReportBuilder()
                .add("AE", "ae.xpt", rule, result).build().getMembers().getFirst().getFindings();

        assertEquals(2, findings.size(),
                "⛔ the LEVEL is part of the grouping key: two levels, two findings, even though "
                        + "both groups share the same collapsed schema");
        Map<Severity, String> byLevel = findings.stream().collect(java.util.stream.Collectors
                .toMap(ValidationFinding::getSeverity, ValidationFinding::getMessage));
        assertEquals("definitely wrong", byLevel.get(Severity.ERROR),
                "the claiming level's own Message");
        assertEquals("the rule message", byLevel.get(Severity.INFO),
                "a level that declares none falls back to Outcome.Message, resolved at report time");
    }


    @Test
    @DisplayName("the level rides on the finding's severity, not on the rule's")
    void findingSeverityIsTheClaimingLevel() throws IOException
    {
        Rule rule = rule("""
                Severity: "Reject"
                Check:
                  REJECT:
                    expression: >-
                      A == "a"
                  WARNING:
                    expression: >-
                      A == "a" or A == "b"
                """);
        RuleExecutionResult result = run(rule, Severity.INFO);
        List<ValidationFinding> findings = new ValidationReportBuilder()
                .add("AE", "ae.xpt", rule, result).build().getMembers().getFirst().getFindings();

        assertEquals(Set.of(Severity.REJECT, Severity.WARNING),
                findings.stream().map(ValidationFinding::getSeverity)
                        .collect(java.util.stream.Collectors.toSet()),
                "the rule's own Severity (Reject) does not label the WARNING row");
    }

    // ------------------------------------------------------------------ finding units (F1–F3)


    @Test
    @DisplayName("a grouped rule reports a failing group ONCE, even when the rungs flag different rows")
    void groupedRuleReportsTheGroupOnceAcrossLevels() throws IOException
    {
        Rule rule = rule("""
                Grouping: {Variables: ["G"]}
                Check:
                  ERROR:
                    expression: >-
                      A == "a"
                  INFO:
                    expression: >-
                      A == "a" or A == "x"
                """);
        rule.setSensitivity(Sensitivity.GROUP);
        // Group g1 = rows 0+1: the INFO rung's first flagged row is 0, the ERROR rung's is 1 —
        // two DIFFERENT anchor rows for the SAME group. Group g2 (row 2) fires nothing.
        IDataTable grouped = RealTables.of("AE").str("G", "g1", "g1", "g2").str("A", "x", "a", "n")
                .build();
        RuleExecutionResult r = run(rule, grouped, Severity.INFO);

        assertEquals(1, r.getViolationCount(),
                "⛔ one failing group is ONE finding — keyed on the group's identity, never on the "
                        + "per-level anchor row, which differs between the rungs here");
        assertEquals(Severity.ERROR, r.getViolations().getFirst().getLevel(),
                "and the stricter level claims it");
        assertEquals(1L, r.getViolations().getFirst().getRow(),
                "anchored at the claiming (ERROR) rung's first flagged row");
    }


    /**
     * {@code PLAN-grouping-key-identity}, family U: a group finding's unit is the group's key
     * IDENTITY. Two groups whose values merely render alike ({@code 4.9999999999994} and
     * {@code 5.0} both print "5") used to stamp one unit, so the weaker rung's finding on the
     * second group was dropped as a re-report of the stricter rung's finding on the first.
     */
    @Test
    @DisplayName("two noise-distinct groups firing at two levels are both reported")
    void twoNoiseDistinctGroupsAreTwoUnits() throws IOException
    {
        Rule rule = rule("""
                Grouping: {Variables: ["G"]}
                Check:
                  ERROR:
                    expression: >-
                      A == "a"
                  INFO:
                    expression: >-
                      A == "a" or A == "b"
                """);
        rule.setSensitivity(Sensitivity.GROUP);
        IDataTable grouped = RealTables.of("AE").dbl("G", 4.9999999999994, 5.0).str("A", "a", "b")
                .build();
        RuleExecutionResult r = run(rule, grouped, Severity.INFO);

        assertEquals(2, r.getViolationCount(), "two groups, two findings: "
                + r.getViolations().stream().map(v -> v.getLevel() + "@" + v.getRow()).toList());
        assertEquals(List.of(Severity.ERROR, Severity.INFO),
                r.getViolations().stream().map(Violation::getLevel).toList());
        assertEquals(List.of(0L, 1L), r.getViolations().stream().map(Violation::getRow).toList());
    }


    @Test
    @DisplayName("a broadcast rung and a row rung do not collide on a USUBJID-less domain")
    void broadcastAndRowRungsDoNotCollide() throws IOException
    {
        Rule rule = rule("""
                Check:
                  ERROR:
                    expression: >-
                      not var_exists(B)
                  INFO:
                    expression: >-
                      A == "a"
                """);
        // No USUBJID, no <DOMAIN>SEQ: the row rung's violation has null identity, and both rungs
        // project the same Output_Variables at row 0 — the materialised tuples are identical.
        IDataTable bare = RealTables.of("AE").str("A", "a").build();
        RuleExecutionResult r = run(rule, bare, Severity.INFO);

        assertEquals(2, r.getViolationCount(),
                "⛔ the dataset verdict (B is absent) and the row finding (row 0) are DIFFERENT "
                        + "units — on a USUBJID-less domain their materialised tuples collide and "
                        + "the genuine row-0 finding used to be silently lost");
        assertEquals(List.of(Severity.ERROR, Severity.INFO),
                r.getViolations().stream().map(Violation::getLevel).toList());
    }


    @Test
    @DisplayName("two columns firing on one row are two units: the column is part of the unit")
    void twoColumnsOnOneRowAreTwoUnits() throws IOException
    {
        Rule rule = rule("""
                Check:
                  ERROR:
                    expression: >-
                      value() == "x"
                  INFO:
                    expression: >-
                      value() == "x" or value() == "a"
                """);
        // Output_Variables is ["A"] (the rule() fixture); the per-variable projection adds
        // variable_name / variable_value beside it, so the values maps differ too — the claim
        // pinned here is the UNIT's: each finding is keyed on (column, row), so B and C on row 0
        // stay two findings whatever the projection prints (CJ-2 CB5: this comment used to say
        // variable_name was not projected and the maps were identical).
        IDataTable threeCols = RealTables.of("AE").str("A", "a").str("B", "x").str("C", "x")
                .build();
        RuleExecutionResult r = run(rule, threeCols, Severity.INFO);

        assertEquals(3, r.getViolationCount(),
                "⛔ ERROR on column B, ERROR on column C and INFO on column A are THREE findings — "
                        + "the column identity is part of the unit");
        assertEquals(List.of(Severity.ERROR, Severity.ERROR, Severity.INFO),
                r.getViolations().stream().map(Violation::getLevel).toList());
        assertEquals(List.of(new Violation.Unit.Column("B", 0, null),
                new Violation.Unit.Column("C", 0, null), new Violation.Unit.Column("A", 0, null)),
                r.getViolations().stream().map(Violation::getUnit).toList());
    }

    // ------------------------------------------------------------------ within-level claims (5b)


    /**
     * A one-primary-row key join that expands to <b>two</b> evaluation rows, both firing. Both
     * expanded rows map back to real row 0, so both violations carry the same
     * {@code Violation.Unit.Row(0)} stamp — the shape that first-claim must NOT deduplicate.
     */
    private static IDataTable joinPrimary()
    {
        return RealTables.of("DM").str("USUBJID", "P1", "P2").build();
    }


    private static DatasetResolver joinChild()
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "P1", "P1", "P2")
                .str("AESDTH", "Y", "Y", "N").build();
        return name -> "AE".equals(name) ? ae : null;
    }


    private static RuleExecutionResult runJoined(Rule aRule, Severity aThreshold)
    {
        return RuleRunnerCalls.execute(aRule, joinPrimary(), joinChild(), "DM", null, null, null,
                Integer.MAX_VALUE, null, null, null, Set.of(), Set.of(), aThreshold);
    }


    /** The joined fixture as a rule body: {@code Match_Datasets} plus the firing predicate. */
    private static Rule joinedRule(String aCheckBody) throws IOException
    {
        Rule rule = rule("""
                Match_Datasets:
                  - Name: "AE"
                    Keys: ["USUBJID"]
                """ + aCheckBody);
        Outcome outcome = rule.getOutcome();
        assertNotNull(outcome, "fixture must carry an Outcome");
        outcome.setOutputVariables(List.of("USUBJID"));
        return rule;
    }


    @Test
    @DisplayName("one level reports each distinct finding once — the emit site, not first-claim, decides")
    void oneLevelReportsEachDistinctFindingOnce() throws IOException
    {
        // A one-entry level map takes the per-level loop (there is no `levels.size() > 1` install
        // boundary), so this is the plain single-level semantics running through executeLevels.
        // ⚑ Re-pinned in W3e of PLAN-merged-evaluation-table (§3.8, MET #22): the two expanded
        // rows of primary row 0 print the same values (Output_Variables [USUBJID]) — they report
        // the same thing, so they are ONE finding, de-duplicated at the emit site. Until W3e this
        // pinned 2 ("first claim must never deduplicate a level against itself"); that half holds
        // still — first-claim only ever compares against FINISHED levels — and the next assertion
        // is its witness: findings that DIFFER on one primary row stay two.
        RuleExecutionResult levelled = runJoined(joinedRule("""
                Check:
                  ERROR:
                    expression: >-
                      AE.AESDTH == "Y"
                """), Severity.INFO);

        assertEquals(1, levelled.getViolationCount(),
                "two expanded join rows of ONE primary row that print the same values are ONE "
                        + "finding (MET #22)");
        assertEquals(List.of(0L),
                levelled.getViolations().stream().map(Violation::getRow).toList());
        assertEquals(List.of(Severity.ERROR),
                levelled.getViolations().stream().map(Violation::getLevel).toList());

        // ...and the pre-Plan-C path, which has no claimed set at all, agrees exactly. This is the
        // regression's oracle: a level map must not change what a rule reports.
        RuleExecutionResult plain = runJoined(joinedRule("""
                Check:
                  expression: >-
                    AE.AESDTH == "Y"
                """), Severity.INFO);
        assertEquals(plain.getViolationCount(), levelled.getViolationCount(),
                "the single-level path and a one-entry level map must report the same count");
        assertEquals(plain.getViolations().stream().map(Violation::getRow).toList(),
                levelled.getViolations().stream().map(Violation::getRow).toList());

        // ⛔ The within-level half of the old pin: two findings on ONE primary row that print
        // different related values are two findings, and the level loop keeps both.
        Rule distinct = joinedRule("""
                Check:
                  ERROR:
                    expression: >-
                      AE.AESDTH == "Y"
                """);
        Outcome outcome = distinct.getOutcome();
        assertNotNull(outcome);
        outcome.setOutputVariables(List.of("USUBJID", "AE.AESEQ"));
        RuleExecutionResult two = RuleRunnerCalls.execute(distinct, joinPrimary(), seqChild(), "DM",
                null, null, null, Integer.MAX_VALUE, null, null, null, Set.of(), Set.of(),
                Severity.INFO);
        assertEquals(List.of(0L, 0L), two.getViolations().stream().map(Violation::getRow).toList(),
                "⛔ a level must never deduplicate its own distinct findings");
    }


    /** {@link #joinChild()} with an {@code AESEQ} that tells P1's two AE records apart. */
    private static DatasetResolver seqChild()
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "P1", "P1", "P2")
                .str("AESEQ", "1", "2", "1").str("AESDTH", "Y", "Y", "N").build();
        return name -> "AE".equals(name) ? ae : null;
    }


    @Test
    @DisplayName("a weaker rung still does not re-report a unit a stricter rung claimed")
    void aWeakerRungStillDoesNotReReportAStricterRungsUnit() throws IOException
    {
        // Row 'a' satisfies both rungs; row 'b' only the weaker one. Cross-level suppression is
        // exactly what first-claim IS, and widening the within-level behaviour must not lose it.
        RuleExecutionResult r = run(entailedPair(), Severity.INFO);

        assertEquals(2, r.getViolationCount(),
                "row 'a' is claimed once (by ERROR) and row 'b' once (by INFO) — never three");
        assertEquals(List.of(0L, 1L), r.getViolations().stream().map(Violation::getRow).toList());
        assertEquals(List.of(Severity.ERROR, Severity.INFO),
                r.getViolations().stream().map(Violation::getLevel).toList(),
                "the stricter rung keeps row 'a'; the weaker rung must not report it a second time");
    }


    @Test
    @DisplayName("expanded join rows are ONE finding at the claiming rung, and the weaker rung adds none")
    void expandedJoinRowsAreOneFindingAtTheClaimingRungAndTheWeakerRungAddsNone() throws IOException
    {
        // ERROR fires on both expanded rows of primary row 0; INFO's predicate subsumes it, so it
        // re-derives the SAME unit. ⚑ Re-pinned in W3e (§3.8, MET #22): the two ERROR rows print
        // the same values (Output_Variables [USUBJID]), so they are one finding — it was 2 ERROR
        // and 3 in total. The cross-level half is unchanged: INFO adds nothing on row 0.
        RuleExecutionResult r = runJoined(joinedRule("""
                Check:
                  ERROR:
                    expression: >-
                      AE.AESDTH == "Y"
                  INFO:
                    expression: >-
                      AE.AESDTH == "Y" or AE.AESDTH == "N"
                """), Severity.INFO);

        List<Severity> levels = r.getViolations().stream().map(Violation::getLevel).toList();
        assertEquals(1, levels.stream().filter(l -> l == Severity.ERROR).count(),
                "the two expanded rows of primary row 0 report one ERROR finding: " + levels);
        assertEquals(0, infoOnRow(r, 0L),
                "the INFO rung must not re-report primary row 0 \u2014 ERROR claimed it: "
                        + levels);
        assertEquals(2, r.getViolationCount(),
                "one ERROR finding on primary row 0 plus the one INFO finding on primary row 1 "
                        + "(P2, AESDTH=N): " + levels);
    }


    @Test
    @DisplayName("P-5: a weaker rung keeps its finding on a DIFFERENT related record of a claimed row")
    void aWeakerRungKeepsAFindingOnADifferentRelatedRecord() throws IOException
    {
        // P1 has two AE records: AESEQ 1 fires ERROR, AESEQ 2 only INFO. Both sit on primary row
        // 0, so the unit used to be Row(0) for both and ERROR's claim swallowed INFO's finding on
        // the other AE record. On an expanded table the unit carries the merged row (P-5): a
        // different related record is a different finding.
        IDataTable ae = RealTables.of("AE").str("USUBJID", "P1", "P1").str("AESEQ", "1", "2")
                .str("AESDTH", "Y", "N").build();
        Rule rule = joinedRule("""
                Check:
                  ERROR:
                    expression: >-
                      AE.AESDTH == "Y"
                  INFO:
                    expression: >-
                      AE.AESDTH == "N"
                """);
        Outcome outcome = rule.getOutcome();
        assertNotNull(outcome);
        outcome.setOutputVariables(List.of("USUBJID", "AE.AESEQ"));
        RuleExecutionResult r = RuleRunnerCalls.execute(rule, joinPrimary(),
                name -> "AE".equals(name) ? ae : null, "DM", null, null, null, Integer.MAX_VALUE,
                null, null, null, Set.of(), Set.of(), Severity.INFO);
        assertEquals(List.of(Severity.ERROR, Severity.INFO),
                r.getViolations().stream().map(Violation::getLevel).toList(),
                "ERROR on AESEQ 1 and INFO on AESEQ 2 — both on primary row 0");
        assertEquals(List.of("1", "2"),
                r.getViolations().stream().map(v -> v.getValues().get("AE.AESEQ")).toList());
    }


    /**
     * T2 review MED-1 ({@code PLAN-merged-evaluation-table} §3.8, P-5): the cross-level unit is the
     * finding's §3.8 identity — the real row and the merged entries' cells — never the first merged
     * row that claimed it. With {@code Output_Variables [USUBJID]} (the Check's operands excluded,
     * E-2) the two AE records of P1 print the same thing, so ERROR (firing on both) and INFO
     * (firing on the second only) report ONE finding. RED before: the unit carried the claiming
     * merged row, so the answer depended on the related records' order (2 vs 1) and widening INFO
     * lowered the count (2 → 1).
     */
    @Test
    @DisplayName("P-5: the cross-level unit is the finding's identity, not the claiming merged row")
    void theCrossLevelUnitIsTheFindingIdentityNotTheClaimingRow() throws IOException
    {
        String narrow = """
                Check:
                  ERROR:
                    expression: >-
                      AE.AESEQ != ""
                  INFO:
                    expression: >-
                      AE.AESDTH == "N"
                """;
        String widened = """
                Check:
                  ERROR:
                    expression: >-
                      AE.AESEQ != ""
                  INFO:
                    expression: >-
                      AE.AESDTH == "N" or AE.AESDTH == "Y"
                """;
        IDataTable ae = RealTables.of("AE").str("USUBJID", "P1", "P1").str("AESEQ", "1", "2")
                .str("AESDTH", "Y", "N").build();
        IDataTable swapped = RealTables.of("AE").str("USUBJID", "P1", "P1").str("AESEQ", "2", "1")
                .str("AESDTH", "N", "Y").build();
        record Case(String name, String check, IDataTable child)
        {
        }
        for (Case c : List.of(new Case("as authored", narrow, ae),
                new Case("related records swapped", narrow, swapped),
                new Case("INFO widened", widened, ae)))
        {
            Rule rule = joinedRule(c.check());
            Outcome outcome = rule.getOutcome();
            assertNotNull(outcome);
            // the Check's operands excluded (E-2): the findings print [USUBJID] only
            outcome.setOutputVariables(List.of("USUBJID", "!AE.AESEQ", "!AE.AESDTH"));
            RuleExecutionResult r = RuleRunnerCalls.execute(rule, joinPrimary(),
                    name -> "AE".equals(name) ? c.child() : null, "DM", null, null, null,
                    Integer.MAX_VALUE, null, null, null, Set.of(), Set.of(), Severity.INFO);
            assertEquals(List.of(Severity.ERROR),
                    r.getViolations().stream().map(Violation::getLevel).toList(),
                    c.name() + ": ERROR claims P1's one finding and INFO re-reports nothing: "
                            + r.getViolations().stream().map(Violation::getValues).toList());
            assertEquals(1, r.getViolationCount(), c.name());
        }
    }


    /** INFO-stamped findings sitting on {@code aRow}. */
    private static long infoOnRow(RuleExecutionResult aResult, long aRow)
    {
        return aResult.getViolations().stream()
                .filter(v -> v.getLevel() == Severity.INFO && v.getRow() == aRow).count();
    }

    // ------------------------------------------------------------------ one-entry level maps (M2)


    @Test
    @DisplayName("a ONE-entry level map still runs the per-level machinery — its Message included")
    void oneEntryLevelMapKeepsItsMessage() throws IOException
    {
        Rule rule = rule("""
                Severity: "Warning"
                Outcome:
                  Message: "the rule message"
                Check:
                  WARNING:
                    expression: >-
                      A == "a"
                    Message: "the level message"
                """);
        RuleExecutionResult result = run(rule, EngineLimits.DEFAULT_SEVERITY_THRESHOLD);

        assertEquals(1, result.getViolationCount());
        assertEquals(Severity.WARNING, result.getViolations().getFirst().getLevel(),
                "the claiming level is stamped even when the map declares only one level");

        List<ValidationFinding> findings = new ValidationReportBuilder()
                .add("AE", "ae.xpt", rule, result).build().getMembers().getFirst().getFindings();
        assertEquals(1, findings.size());
        assertEquals("the level message", findings.getFirst().getMessage(),
                "⛔ a one-entry map's Message must not silently fall back to Outcome.Message — "
                        + "that was the `levels.size() > 1` install boundary");
        assertEquals(Severity.WARNING, findings.getFirst().getSeverity());
    }

    // ------------------------------------------------------------------ CJ-2 W5: the unit stamps


    /**
     * CJ-2 W5 (RETVAL): a fold and a plain dataset verdict of one rule are the SAME unit for the
     * first claim ({@code FindingUnit}: the dataset stamp's folded flag is normalised away) — the
     * ERROR rung's collapse (Message_Folded over the blank A) claims it, and the WARNING rung's
     * dataset verdict re-reports nothing. Their materialised tuples differ (the collapse lists A by
     * name), so only the stamps can tell.
     */
    @Test
    @DisplayName("a collapse and a dataset verdict of one rule are one unit across levels")
    void aCollapseAndADatasetVerdictAreOneUnitAcrossLevels() throws IOException
    {
        Rule rule = rule("""
                Check:
                  ERROR:
                    expression: >-
                      empty(A)
                  WARNING:
                    expression: >-
                      var_exists(B)
                """);
        Outcome outcome = rule.getOutcome();
        assertNotNull(outcome);
        outcome.setMessageFolded("A is not populated");
        IDataTable blank = RealTables.of("AE").str("A", "", "").str("B", "x", "y").build();
        RuleExecutionResult r = run(rule, blank, Severity.INFO);
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
        assertEquals(List.of(Severity.ERROR),
                r.getViolations().stream().map(Violation::getLevel).toList(),
                "one dataset finding, claimed by the stricter rung: " + r.getViolations());
    }


    /**
     * Output_Variables {@code [A]} with the derived cursor entries excluded (E-2): the findings of
     * two columns then print the same values, so only the unit stamp tells them apart.
     */
    private static void excludeTheCursorEntries(Rule aRule, String aDerived)
    {
        Outcome outcome = aRule.getOutcome();
        assertNotNull(outcome);
        outcome.setOutputVariables(List.of("A", "!variable_name", "!" + aDerived));
        RulePackageLoader.installNativeExpr(aRule);
        assertNull(aRule.getLoadError(), aRule.getLoadError());
    }


    /**
     * CJ-2 W5 (RETVAL): on the per-variable metadata path at Dataset sensitivity every finding sits
     * on the row-key convention 0, and with the cursor entries excluded the two levels' findings
     * materialise identical tuples — the (column, row) stamp keeps ERROR's B and INFO's C apart.
     */
    @Test
    @DisplayName("two columns' metadata findings at Dataset sensitivity are two units across levels")
    void twoColumnsMetadataFindingsAreTwoUnitsAtDatasetSensitivity() throws IOException
    {
        Rule rule = rule("""
                Check:
                  ERROR:
                    expression: >-
                      var_label("DATA") == "B"
                  INFO:
                    expression: >-
                      var_label("DATA") == "C"
                """);
        rule.setSensitivity(Sensitivity.DATASET);
        excludeTheCursorEntries(rule, "variable_label");
        IDataTable threeCols = RealTables.of("AE").str("A", "a").str("B", "x").str("C", "x")
                .build();
        RuleExecutionResult r = run(rule, threeCols, Severity.INFO);
        assertEquals(List.of(Severity.ERROR, Severity.INFO),
                r.getViolations().stream().map(Violation::getLevel).toList(),
                "ERROR on column B and INFO on column C are two findings: " + r.getViolations());
    }


    /**
     * CJ-2 W5 (RETVAL): on the per-(variable, row) path, a weaker rung keeps its finding on ANOTHER
     * column of a row the stricter rung claimed — the (column, row) stamp, not the materialised
     * tuple ({@code Output_Variables [A]}, the cursor entries excluded, prints the same values for
     * B and C).
     */
    @Test
    @DisplayName("a weaker rung keeps a finding on another column of a claimed row")
    void aWeakerRungKeepsAFindingOnAnotherColumnOfAClaimedRow() throws IOException
    {
        Rule rule = rule("""
                Check:
                  ERROR:
                    expression: >-
                      value() == "x" and varname() == "B"
                  INFO:
                    expression: >-
                      value() == "x"
                """);
        excludeTheCursorEntries(rule, "variable_value");
        IDataTable threeCols = RealTables.of("AE").str("A", "a").str("B", "x").str("C", "x")
                .build();
        RuleExecutionResult r = run(rule, threeCols, Severity.INFO);
        assertEquals(List.of(Severity.ERROR, Severity.INFO),
                r.getViolations().stream().map(Violation::getLevel).toList(),
                "ERROR on B; INFO re-derives B (claimed) and adds C: " + r.getViolations());
    }

    // ------------------------------------------------------------------ CJ-2 W6: unit stamps


    /**
     * CJ-2 W6 (NC-LAMBDA, the in-level stamps): under a level plan every producer stamps its
     * finding's unit — a Dataset rule's row-by-row verdict and a dataset verdict are the DATASET
     * unit, a per-variable finding its (column, row).
     */
    @Test
    void everyInLevelProducerStampsItsUnit() throws IOException
    {
        Rule dataset = rule("""
                Check:
                  ERROR:
                    expression: >-
                      A == "a"
                  INFO:
                    expression: >-
                      A == "b"
                """);
        dataset.setSensitivity(Sensitivity.DATASET);
        RuleExecutionResult d = run(dataset, Severity.INFO);
        assertEquals(List.of(Violation.Unit.DATASET),
                d.getViolations().stream().map(Violation::getUnit).distinct().toList(),
                d.getViolations()::toString);

        Rule broadcast = rule("""
                Check:
                  ERROR:
                    expression: >-
                      not var_exists(B)
                  INFO:
                    expression: >-
                      not var_exists(C)
                """);
        RuleExecutionResult b = run(broadcast, RealTables.of("AE").str("A", "a").build(),
                Severity.INFO);
        assertEquals(List.of(Violation.Unit.DATASET),
                b.getViolations().stream().map(Violation::getUnit).distinct().toList(),
                b.getViolations()::toString);

        Rule metadataVerdict = rule("""
                Check:
                  ERROR:
                    expression: >-
                      ds_label("DATA") != "zz"
                  INFO:
                    expression: >-
                      ds_label("DATA") != "yy"
                """);
        RuleExecutionResult mv = run(metadataVerdict, RealTables.of("AE").str("A", "a").build(),
                Severity.INFO);
        assertEquals(List.of(Violation.Unit.DATASET),
                mv.getViolations().stream().map(Violation::getUnit).distinct().toList(),
                mv.getViolations()::toString);

        Rule perVariable = rule("""
                Check:
                  ERROR:
                    expression: >-
                      value() == "x"
                  INFO:
                    expression: >-
                      value() == "y"
                """);
        RuleExecutionResult v = run(perVariable,
                RealTables.of("AE").str("A", "a").str("B", "x").str("C", "y").build(),
                Severity.INFO);
        assertEquals(List.of("B", "C"),
                v.getViolations().stream().map(
                        f -> ((Violation.Unit.Column) java.util.Objects.requireNonNull(f.getUnit()))
                                .column())
                        .toList(),
                v.getViolations()::toString);

        Rule metadata = rule("""
                Check:
                  ERROR:
                    expression: >-
                      var_label("DATA") == "B"
                  INFO:
                    expression: >-
                      var_label("DATA") == "C"
                """);
        metadata.setSensitivity(Sensitivity.DATASET);
        RuleExecutionResult m = run(metadata,
                RealTables.of("AE").str("A", "a").str("B", "x").str("C", "x").build(),
                Severity.INFO);
        assertEquals(List.of("B", "C"),
                m.getViolations().stream().map(
                        f -> ((Violation.Unit.Column) java.util.Objects.requireNonNull(f.getUnit()))
                                .column())
                        .toList(),
                m.getViolations()::toString);
    }

    // ------------------------------------------------------------------
    // PLAN-feature-finding-merge-view FMV-T24 (FMV-D15): the levels' merge re-aligns partner rows
    // ------------------------------------------------------------------


    /** AE in another order than DM's subjects: records 0 = P2 / N, 1 = P1 / Y, 2 = P1 / N. */
    private static IDataTable aeOutOfOrder()
    {
        return RealTables.of("AE").str("USUBJID", "P2", "P1", "P1").str("AESEQ", "1", "1", "2")
                .str("AESDTH", "N", "Y", "N").build();
    }


    private static RuleExecutionResult runOutOfOrder(Rule aRule, int aCap)
    {
        IDataTable ae = aeOutOfOrder();
        Outcome outcome = aRule.getOutcome();
        assertNotNull(outcome);
        outcome.setOutputVariables(List.of("USUBJID", "AE.AESEQ"));
        return RuleRunnerCalls.execute(aRule, joinPrimary(), name -> "AE".equals(name) ? ae : null,
                "DM", null, null, null, aCap, null, null, null, Set.of(), Set.of(), Severity.INFO);
    }


    /** Each violation as {@code LEVEL primaryRow->AE record}; {@code *} for a filler. */
    private static List<String> levelPartners(RuleExecutionResult aResult)
    {
        ViolationPartners partners = aResult.getPartnerRows();
        assertNotNull(partners, "a levelled merge rule keeps its partner rows");
        assertEquals(aResult.getViolations().size(), partners.size(),
                "aligned with the merged, capped violation list");
        List<String> out = new java.util.ArrayList<>();
        for (int i = 0; i < partners.size(); i++)
        {
            Violation v = aResult.getViolations().get(i);
            out.add(v.getLevel() + " " + v.getRow() + "->"
                    + (partners.isRecorded(i) ? String.valueOf(partners.rowAt(i, 0)) : "*"));
        }
        return out;
    }


    @Test
    @DisplayName("FMV-T24: a cross-level claim drops the finding and its partner row together")
    void theLevelsPartnerRowsFollowTheSurvivingFindings() throws IOException
    {
        // ERROR fires on P1's AE record 1; INFO fires on all three AE records and re-derives
        // ERROR's unit first — dropped — then keeps P1's record 2 and P2's record 0
        RuleExecutionResult r = runOutOfOrder(joinedRule("""
                Check:
                  ERROR:
                    expression: >-
                      AE.AESDTH == "Y"
                  INFO:
                    expression: >-
                      AE.AESDTH == "Y" or AE.AESDTH == "N"
                """), Integer.MAX_VALUE);
        assertNotNull(r.getMerge(), "the levelled result names the merge once");
        assertEquals(List.of("ERROR 0->1", "INFO 0->2", "INFO 1->0"), levelPartners(r));
    }


    @Test
    @DisplayName("FMV-T24: the per-rule cap trims the merged findings and their partner rows alike")
    void theCapTrimsThePartnerRowsWithTheFindings() throws IOException
    {
        RuleExecutionResult r = runOutOfOrder(joinedRule("""
                Check:
                  ERROR:
                    expression: >-
                      AE.AESDTH == "Y"
                  INFO:
                    expression: >-
                      AE.AESDTH == "N"
                """), 2);
        assertEquals(List.of("ERROR 0->1", "INFO 0->2"), levelPartners(r),
                "each level materialises at most the cap, the merged list is capped once");
    }


    @Test
    @DisplayName("FMV-D5: a level that reports a dataset verdict holds a filler beside the record level's rows")
    void aDatasetVerdictLevelHoldsAFiller() throws IOException
    {
        // ERROR is dataset-constant (one verdict, no row); INFO is per record
        RuleExecutionResult r = runOutOfOrder(joinedRule("""
                Check:
                  ERROR:
                    expression: >-
                      record_count() > 0
                  INFO:
                    expression: >-
                      AE.AESDTH == "N"
                """), Integer.MAX_VALUE);
        assertEquals(List.of("ERROR " + Violation.NO_ROW + "->*", "INFO 0->2", "INFO 1->0"),
                levelPartners(r));
    }


    @Test
    @DisplayName("FMV-T24: the merged partner rows grow with the findings, level after level")
    void theMergedPartnerRowsGrowWithTheFindings() throws IOException
    {
        // 40 subjects, each with one AE record stored in REVERSE subject order: subject i pairs
        // with AE record 39 - i. ERROR claims the even subjects, INFO the odd ones — past the
        // slab's first allocation, across two levels
        int n = 40;
        String[] subjects = new String[n];
        String[] aeSubjects = new String[n];
        String[] seq = new String[n];
        String[] death = new String[n];
        for (int i = 0; i < n; i++)
        {
            subjects[i] = "P" + i;
            aeSubjects[n - 1 - i] = "P" + i;
            seq[n - 1 - i] = String.valueOf(i);
            death[n - 1 - i] = i % 2 == 0 ? "Y" : "N";
        }
        IDataTable dm = RealTables.of("DM").str("USUBJID", subjects).build();
        IDataTable ae = RealTables.of("AE").str("USUBJID", aeSubjects).str("AESEQ", seq)
                .str("AESDTH", death).build();
        Rule rule = joinedRule("""
                Check:
                  ERROR:
                    expression: >-
                      AE.AESDTH == "Y"
                  INFO:
                    expression: >-
                      AE.AESDTH == "N"
                """);
        Outcome outcome = rule.getOutcome();
        assertNotNull(outcome);
        outcome.setOutputVariables(List.of("USUBJID", "AE.AESEQ"));
        RuleExecutionResult r = RuleRunnerCalls.execute(rule, dm,
                name -> "AE".equals(name) ? ae : null, "DM", null, null, null, Integer.MAX_VALUE,
                null, null, null, Set.of(), Set.of(), Severity.INFO);
        ViolationPartners partners = r.getPartnerRows();
        assertNotNull(partners);
        assertEquals(n, r.getViolations().size());
        assertEquals(n, partners.size());
        for (int i = 0; i < n; i++)
        {
            Violation v = r.getViolations().get(i);
            assertEquals(i < n / 2 ? Severity.ERROR : Severity.INFO, v.getLevel(), "finding " + i);
            assertEquals(n - 1 - v.getRow(), partners.rowAt(i, 0),
                    "the AE record of DM row " + v.getRow() + " at finding " + i);
        }
    }
}
