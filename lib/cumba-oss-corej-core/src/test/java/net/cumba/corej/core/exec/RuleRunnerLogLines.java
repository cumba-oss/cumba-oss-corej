package net.cumba.corej.core.exec;

import java.util.Arrays;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import net.cumba.datatable.testkit.LoggerCapture;

/**
 * CJ-2 W4: reads the {@code "[{0}] {1}"} lines {@link RuleRunner} logs — the rule id and the text
 * that line carries (a skip reason, an ERROR message). Asserted as the record's LEVEL and its two
 * parameters, so a reworded pattern does not red a test, while a removed call, a wrong level or a
 * wrong rule id does.
 *
 * <p>
 * JUL levels: {@code System.Logger} DEBUG is {@link Level#FINE}, INFO {@link Level#INFO}, WARNING
 * {@link Level#WARNING}.
 * </p>
 */
final class RuleRunnerLogLines
{

    /** The pattern every rule-prefixed line of {@link RuleRunner} uses. */
    static final String RULE_LINE = "[{0}] {1}";

    private RuleRunnerLogLines()
    {
    }


    /** Starts capturing {@link RuleRunner}'s logger; close it (try-with-resources). */
    static LoggerCapture capture()
    {
        return LoggerCapture.attach(RuleRunner.class.getName());
    }


    /**
     * The parameters of every {@link #RULE_LINE} record logged at {@code level}, in order.
     *
     * @param log
     *            the capture
     * @param level
     *            the JUL level
     * @return one {@code [ruleId, text]} list per record
     */
    static List<List<Object>> at(LoggerCapture log, Level level)
    {
        return log.records().stream()
                .filter(r -> r.getLevel() == level && RULE_LINE.equals(r.getMessage()))
                .map(RuleRunnerLogLines::parameters).toList();
    }


    /**
     * The parameters of every record whose raw pattern is {@code pattern}, at {@code level}.
     *
     * @param log
     *            the capture
     * @param level
     *            the JUL level
     * @param pattern
     *            the raw message pattern
     * @return one parameter list per record
     */
    static List<List<Object>> at(LoggerCapture log, Level level, String pattern)
    {
        return log.records().stream()
                .filter(r -> r.getLevel() == level && pattern.equals(r.getMessage()))
                .map(RuleRunnerLogLines::parameters).toList();
    }


    private static List<Object> parameters(LogRecord aRecord)
    {
        Object[] params = aRecord.getParameters();
        return params == null ? List.of() : Arrays.asList(params);
    }
}
