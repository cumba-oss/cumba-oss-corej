package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.exec.ExecCalls;
import net.cumba.corej.core.exec.RecordKeyResolver;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.Violation;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.datatable.help.CDT;
import net.cumba.datatable.report.ValidationFinding;
import org.junit.jupiter.api.Test;

/**
 * RD-29 ({@code PLAN-feature-finding-review-status}): a finding's key-variable names are the
 * app-global pool's instances ({@link CDT#intern}), whatever instances the violations carried, so
 * every finding of a keyed run shares one instance per key-variable name.
 */
class ValidationReportBuilderKeyInternTest
{

    // fresh String instances ARE the fixture: the test asserts identity with the intern pool
    @SuppressWarnings("PMD.StringInstantiation")
    @Test
    void theKeyNamesAreThePooledInstances()
    {
        String rdomain = new String("RDOMAIN");
        String qnam = new String("QNAM");
        assertNotSame(CDT.intern("RDOMAIN"), rdomain, "the fixture carries fresh instances");
        Map<String, String> values = new LinkedHashMap<>();
        values.put("QVAL", "Y");
        Map<String, String> keys = new LinkedHashMap<>();
        keys.put(rdomain, "AE");
        keys.put(qnam, "AESOSP");
        Violation v = ExecCalls.violation(6L, values, "STUDY-001-002", null, keys);

        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("CORE-INTERN-TEST");
        rule.setCore(core);
        Outcome outcome = new Outcome();
        outcome.setMessage("m");
        rule.setOutcome(outcome);
        RuleExecutionResult result = RuleExecutionResult.builder().ruleId("CORE-INTERN-TEST")
                .message("m").violations(List.of(v)).totalRows(10)
                .keySource(RecordKeyResolver.KeySource.STRUCTURAL).build();
        ValidationFinding f = new ValidationReportBuilder()
                .add("SUPPAE", "suppae.xpt", rule, result).build().getMembers().getFirst()
                .getFindings().getFirst();

        List<String> names = f.getLocation().getKeyVariableNames();
        assertEquals(List.of("RDOMAIN", "QNAM"), names);
        assertSame(CDT.intern("RDOMAIN"), names.get(0));
        assertSame(CDT.intern("QNAM"), names.get(1));
    }
}
