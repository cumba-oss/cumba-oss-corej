package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.RuleExecutionStatus;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.DomainScope;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.corej.core.model.RulePackage;
import net.cumba.corej.core.model.Scope;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.corej.core.run.DatasetExecutionSummary;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.report.ValidationFinding;
import net.cumba.datatable.report.ValidationReport;
import net.cumba.datatable.report.ValidationReportMember;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import net.cumba.datatable.values.DataValueType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * What {@link LibraryValidator} hands back, asserted as content: the generated rules and the
 * variable each was expanded for, the per-dataset finding counts (summary and live listener), the
 * rule set the builder ends with, the parallel rule path's results, the runtime audit of a rule
 * scoped out of a dataset, and the CDISC domain code a member-named dataset is specialised under.
 */
class LibraryValidatorResultContentTest
{

    private static net.cumba.corej.core.model.CheckConditionExpression expr(String source)
    {
        return new net.cumba.corej.core.model.CheckConditionExpression(
                net.cumba.corej.core.expr.CheckExpressionParser.parse(source), source);
    }


    private static MetadataProvider provider()
    {
        IMetadataLibrary lib = TestMetadataFixtures.lib("study")
                .meta(MetadataKeys.STANDARD_NAME, "sdtmig")
                .meta(MetadataKeys.STANDARD_VERSION, "3-4")
                .table(TestMetadataFixtures.table("DM").label("Demographics")
                        .className("Special-Purpose").structure("One record per subject")
                        .column(TestMetadataFixtures.column("STUDYID", 0, DataValueType.STRING)
                                .label("Study Identifier").core("Req").role("Identifier").build())
                        .column(TestMetadataFixtures.column("USUBJID", 1, DataValueType.STRING)
                                .label("Unique Subject Identifier").core("Req").role("Identifier")
                                .build())
                        .build())
                .build();
        return new MetadataLibraryProvider(lib);
    }


    /** A record rule that fires on every row ({@code USUBJID} is always populated). */
    private static Rule firing(String aCoreId, @Nullable String aStatus)
    {
        Rule rule = new Rule();
        rule.setId("uuid-" + aCoreId);
        RuleCore core = new RuleCore();
        core.setId(aCoreId);
        core.setStatus(aStatus);
        rule.setCore(core);
        rule.setSensitivity(Sensitivity.RECORD);
        rule.setCheck(expr("not empty(USUBJID)"));
        Outcome outcome = new Outcome();
        outcome.setMessage(aCoreId + " fired");
        rule.setOutcome(outcome);
        return rule;
    }


    private static RulePackage packageOf(Rule... aRules)
    {
        RulePackage pkg = new RulePackage();
        Map<String, Rule> rules = new java.util.LinkedHashMap<>();
        for (Rule r : aRules)
        {
            rules.put(r.effectiveId(), r);
        }
        pkg.setRules(rules);
        return pkg;
    }


    private static IDataTable dm()
    {
        return MockTable.of().name("DM").col("STUDYID", "STUDY1", "STUDY1")
                .col("USUBJID", "SUBJ-001", "SUBJ-002").build();
    }


    private static Set<String> ruleIdsOf(ValidationReport aReport)
    {
        return aReport.getMembers().stream().flatMap(m -> m.getFindings().stream())
                .map(ValidationFinding::getRuleId).collect(Collectors.toSet());
    }


    /**
     * A rule carrying the {@code Generated} marker is an expansion: the segment after the last
     * {@code -} of its id is the variable it was expanded for, and it is surfaced by
     * {@link LibraryValidator#getGeneratedRules()}. A {@code Generated} id with no such segment
     * names no variable and is not surfaced; a plain rule is neither.
     */
    @Test
    void generatedRulesAreSurfacedWithTheVariableTheyWereExpandedFor()
    {
        Rule expanded = firing("CG0001-AGE", "Generated");
        Rule noSegment = firing("CG0002", "Generated");
        Rule plain = firing("CORE-3", null);
        LibraryValidator validator = LibraryValidator.builder().provider(provider())
                .rules(packageOf(expanded, noSegment, plain)).targetDataset("DM", "dm.xpt", dm())
                .build();

        validator.validate();

        assertEquals(Set.of("CG0001-AGE"), validator.getGeneratedRules().keySet());
        assertEquals("CG0001-AGE", validator.getGeneratedRules().get("CG0001-AGE").effectiveId());
        Map<String, DatasetExecutionSummary.RuleExecution> byId = validator.getExecutionSummaries()
                .get(0).ruleExecutions().stream()
                .collect(Collectors.toMap(DatasetExecutionSummary.RuleExecution::coreId, e -> e));
        assertEquals("AGE", byId.get("CG0001-AGE").expandedFor());
        assertNull(byId.get("CG0002").expandedFor());
        assertNull(byId.get("CORE-3").expandedFor());
    }


    /**
     * The per-dataset finding counts: the execution summary reads the member's findings back from
     * the report, and the live dataset listener reports the dataset's violating rows.
     */
    @Test
    void theDatasetCountsAreTheDatasetsFindings()
    {
        List<Integer> live = new CopyOnWriteArrayList<>();
        LibraryValidator validator = LibraryValidator.builder().provider(provider())
                .rules(packageOf(firing("CORE-1", null), firing("CORE-2", null)))
                .targetDataset("DM", "dm.xpt", dm())
                .datasetListener((processed, total, domain, findings) -> live.add(findings))
                .sequential(true).build();

        ValidationReport report = validator.validate();

        ValidationReportMember member = report.getMembers().get(0);
        assertEquals(2, member.getFindingsCount(), "one finding per rule");
        assertEquals(List.of(2), validator.getExecutionSummaries().stream()
                .map(DatasetExecutionSummary::findings).toList());
        assertEquals(List.of(4), live, "two rules x two violating rows");
    }


    /** The parallel rule path (two rule threads, two rules) reports every rule's result. */
    @Test
    void theParallelRulePathReportsEveryRule()
    {
        ValidationReport report = LibraryValidator.builder().provider(provider())
                .rules(packageOf(firing("CORE-1", null), firing("CORE-2", null)))
                .targetDataset("DM", "dm.xpt", dm()).ruleThreads(2).validate();

        assertEquals(Set.of("CORE-1", "CORE-2"), ruleIdsOf(report));
    }


    /** A second {@code rules(...)} call REPLACES the selection, in both overloads. */
    @Test
    void aLaterRulesCallReplacesTheSelection()
    {
        ValidationReport fromPackages = LibraryValidator.builder().provider(provider())
                .rules(packageOf(firing("CORE-1", null))).rules(packageOf(firing("CORE-2", null)))
                .targetDataset("DM", "dm.xpt", dm()).validate();
        ValidationReport fromLists = LibraryValidator.builder().provider(provider())
                .rules(List.of(firing("CORE-1", null))).rules(List.of(firing("CORE-2", null)))
                .targetDataset("DM", "dm.xpt", dm()).validate();

        assertEquals(Set.of("CORE-2"), ruleIdsOf(fromPackages));
        assertEquals(Set.of("CORE-2"), ruleIdsOf(fromLists));
    }


    /**
     * A rule whose scope does not reach the dataset is still one runtime audit entry for it:
     * SKIPPED, with no time and no violations, against the dataset's shape.
     */
    @Test
    void aRuleScopedOutOfTheDatasetIsAuditedAsSkipped()
    {
        Rule aeOnly = firing("CORE-AE", null);
        Scope scope = new Scope();
        DomainScope domains = new DomainScope();
        domains.setInclude(List.of("AE"));
        scope.setDomains(domains);
        aeOnly.setScope(scope);
        List<LibraryValidator.RuntimeEntry> entries = new ArrayList<>();

        LibraryValidator.builder().provider(provider()).rules(packageOf(aeOnly))
                .targetDataset("DM", "dm.xpt", dm()).runtimeListener(entries::add).validate();

        assertEquals(List.of(new LibraryValidator.RuntimeEntry("DM", "dm.xpt", 2, 2, "CORE-AE", 0L,
                RuleExecutionStatus.SKIPPED, 0)), entries);
    }


    /**
     * A dataset registered under its member name ({@code XX}) whose DOMAIN column says {@code DM}
     * is specialised under the CDISC code: {@code --DTC} is {@code DMDTC}, so only the row with an
     * empty date fires. (Under the member name it would read an absent {@code XXDTC}, empty on
     * every row.)
     */
    @Test
    void aMemberNamedDatasetIsSpecialisedUnderItsCdiscDomainCode()
    {
        Rule dashed = firing("CORE-DTC", null);
        dashed.setCheck(expr("empty(--DTC)"));
        IDataTable xx = MockTable.of().name("XX").col("DOMAIN", "DM", "DM")
                .col("USUBJID", "SUBJ-001", "SUBJ-002").col("DMDTC", "2024-01-01", "").build();

        ValidationReport report = LibraryValidator.builder().provider(provider())
                .rules(packageOf(dashed)).targetDataset("XX", "xx.xpt", xx).validate();

        ValidationFinding finding = report.getMembers().get(0).getFindings().get(0);
        assertEquals(1, report.getMembers().get(0).getFindings().size());
        assertEquals(List.of("DMDTC", "USUBJID"), finding.getVariableNames());
        assertEquals(List.of(1), finding.rowIndices().boxed().toList());
    }


    /**
     * CJ-2 W7 (lane F): the expanded variable is the segment after the LAST dash — when that dash
     * is the id's first character the rest is the variable; when it is the last there is none.
     */
    @Test
    void theExpandedVariableIsTheNonEmptySegmentAfterTheLastDash()
    {
        LibraryValidator validator = LibraryValidator.builder().provider(provider())
                .rules(packageOf(firing("-AGE", "Generated"), firing("CG0003-", "Generated")))
                .targetDataset("DM", "dm.xpt", dm()).build();

        validator.validate();

        Map<String, DatasetExecutionSummary.RuleExecution> byId = validator.getExecutionSummaries()
                .get(0).ruleExecutions().stream()
                .collect(Collectors.toMap(DatasetExecutionSummary.RuleExecution::coreId, e -> e));
        assertEquals("AGE", byId.get("-AGE").expandedFor());
        assertNull(byId.get("CG0003-").expandedFor());
        assertEquals(Set.of("-AGE"), validator.getGeneratedRules().keySet());
    }


    /**
     * CJ-2 W7 (lane F): rule threads are documented as "1 = every rule on the calling thread" and
     * "&gt; 1 = platform worker threads"; a dataset with a single rule has nothing to fan out.
     */
    @Test
    void ruleThreadsDecideWhereTheRulesRun()
    {
        String caller = Thread.currentThread().getName();

        assertEquals(List.of(caller, caller),
                ruleThreadNames(1, firing("CORE-1", null), firing("CORE-2", null)),
                "one rule thread: the calling thread");
        org.junit.jupiter.api.Assumptions.assumeTrue(
                Runtime.getRuntime().availableProcessors() >= 2,
                "two rule threads need two processors (the builder clamps)");
        assertEquals(List.of(caller), ruleThreadNames(2, firing("CORE-1", null)),
                "a single rule is not fanned out");
        List<String> fanned = ruleThreadNames(2, firing("CORE-1", null), firing("CORE-2", null));
        assertEquals(2, fanned.size());
        assertTrue(fanned.stream().allMatch(t -> t.startsWith("cdisc-rule-DM")), fanned::toString);
    }


    private static List<String> ruleThreadNames(int aThreads, Rule... aRules)
    {
        List<String> threads = new CopyOnWriteArrayList<>();
        LibraryValidator.builder().provider(provider()).rules(packageOf(aRules))
                .targetDataset("DM", "dm.xpt", dm()).sequential(true).ruleThreads(aThreads)
                .runtimeListener(e -> threads.add(Thread.currentThread().getName())).build()
                .validate();
        return List.copyOf(threads);
    }
}
