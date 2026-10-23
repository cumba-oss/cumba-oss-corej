package net.cumba.corej.core.expr.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.LoggerCapture;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * Stage B's one log line (Pack CJ-2 W4, the LOG survivors of {@link StageBChecker}): observe-only
 * findings are logged at DEBUG with the rule, the dataset and the findings; a run without any logs
 * nothing.
 */
class StageBCheckerLogTest
{

    private static final String ID = "T-STAGEB";

    private static Rule rule(String expression)
    {
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId(ID);
        rule.setCore(core);
        rule.setCheckExpr(CheckExpressionParser.parse(expression));
        rule.setEffectiveOutputVariables(List.of());
        rule.setExcludedOutputVariables(Set.of());
        return rule;
    }


    private static List<LogRecord> applied(String expression, IDataTable table)
    {
        try (LoggerCapture log = LoggerCapture.attach(StageBChecker.class.getName()))
        {
            StageBChecker.runAndApply(rule(expression), table, true, null, Set.of());
            return log.records();
        }
    }


    @Test
    void anObserveOnlyFindingIsLoggedAtDebugNamingTheRuleAndTheDataset()
    {
        // a number comparison over a character column: stage B's observe-only type finding
        List<LogRecord> records = applied("AESEQ > 5",
                MockTable.of().name("AE").col("AESEQ", "1").build());
        assertEquals(1, records.size(), records::toString);
        LogRecord debug = records.getFirst();
        assertEquals(Level.FINE, debug.getLevel(), "System.Logger DEBUG is JUL FINE");
        assertEquals(ID, debug.getParameters()[0]);
        assertEquals("AE", debug.getParameters()[1]);
        assertEquals(1, ((List<?>) debug.getParameters()[2]).size(),
                debug.getParameters()[2]::toString);
    }


    @Test
    void aRunWithoutObserveOnlyFindingsLogsNothing()
    {
        assertEquals(List.of(),
                applied("AETERM == \"x\"", MockTable.of().name("AE").col("AETERM", "x").build()));
    }
}
