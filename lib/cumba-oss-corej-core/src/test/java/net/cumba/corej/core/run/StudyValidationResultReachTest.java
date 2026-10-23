package net.cumba.corej.core.run;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.corej.core.report.ReportAssembler;
import net.cumba.corej.core.report.ValidationReportBuilder;
import net.cumba.datatable.report.ValidationReport;
import org.junit.jupiter.api.Test;

/**
 * Both sides of {@link StudyValidationResult}'s guards no other test separates: the bundled CORE
 * ids kept as given (and an absent set read as empty), and a rule that ran in 0 ms counted with a
 * real runtime of 0 rather than as unmeasured.
 */
class StudyValidationResultReachTest
{

    private static final ValidationReport REPORT = new ValidationReportBuilder().build();

    private static final ReportAssembler.Conformance CONFORMANCE = ReportAssembler.Conformance
            .builder().standard("custom").version("1-0").coreEngineVersion("0.0.0-test").build();

    private static Rule rule(String aCoreId)
    {
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId(aCoreId);
        rule.setCore(core);
        return rule;
    }


    private static DatasetExecutionSummary.RuleExecution execution(String aCoreId, String aStatus,
            long aRuntimeMillis)
    {
        return new DatasetExecutionSummary.RuleExecution(aCoreId, aCoreId, aStatus, 0,
                aRuntimeMillis, null, null, null, null);
    }


    @Test
    void theBundledCoreIdsAreKeptAndAnAbsentSetIsEmpty()
    {
        StudyValidationResult given = new StudyValidationResult(REPORT, CONFORMANCE, List.of(),
                List.of(), 0, 0.0, List.of(), Map.of(), Set.of("CORE-1", "CORE-2"));
        StudyValidationResult absent = new StudyValidationResult(REPORT, CONFORMANCE, List.of(),
                List.of(), 0, 0.0, List.of(), Map.of(), null);

        assertEquals(Set.of("CORE-1", "CORE-2"), given.bundledCoreIds());
        assertEquals(Set.of(), absent.bundledCoreIds());
    }


    /**
     * {@code Rules_Report.runtime_ms}: a rule measured at 0 ms reports 0; a rule whose only entry
     * is unmeasured ({@code -1}, a skip) reports the unmeasured {@code -1}.
     */
    @Test
    void aZeroMillisecondRuntimeIsAMeasuredRuntime()
    {
        DatasetExecutionSummary dm = new DatasetExecutionSummary("DM", "dm.xpt", 1, 2, 0, 5,
                List.of(), List.of(execution("CORE-FAST", "EXECUTED", 0),
                        execution("CORE-SKIP", "SKIPPED", -1)));
        StudyValidationResult result = new StudyValidationResult(REPORT, CONFORMANCE, List.of(),
                List.of(rule("CORE-FAST"), rule("CORE-SKIP")), 0, 0.0, List.of(dm), Map.of(),
                Set.of());

        Map<Object, Object> runtimes = new java.util.LinkedHashMap<>();
        for (Map<String, Object> row : result.rulesReport())
        {
            runtimes.put(row.get("core_id"), row.get("runtime_ms"));
        }

        assertEquals(Map.of("CORE-FAST", 0L, "CORE-SKIP", -1L), runtimes);
    }
}
