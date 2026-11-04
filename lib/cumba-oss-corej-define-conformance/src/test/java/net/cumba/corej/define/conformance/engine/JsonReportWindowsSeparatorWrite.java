package net.cumba.corej.define.conformance.engine;

import com.fasterxml.jackson.core.util.DefaultIndenter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import net.cumba.corej.define.conformance.report.Category;
import net.cumba.corej.define.conformance.report.ConformanceFinding;
import net.cumba.corej.define.conformance.report.ExecutionStatus;
import net.cumba.corej.define.conformance.report.RuleExecution;
import net.cumba.corej.define.conformance.report.Severity;

/**
 * Entry point for {@link JsonReportLineEndingTest}'s forked write ({@code PLAN-engine-lf-output}
 * S4): writes the fixed report of {@link #report()} through {@link JsonReportWriter#write} into
 * {@code args[0]}/{@value #REPORT}, plus {@value #SEPARATOR_FILE} recording the separator this JVM
 * really ran on. Launched with {@code -Dline.separator=\r\n}: the separator is fixed at JVM start
 * and Jackson's default indenter reads it once, so an in-process switch is unsound.
 */
public final class JsonReportWindowsSeparatorWrite
{

    /** The anti-vacuity record. */
    static final String SEPARATOR_FILE = "separator.txt";

    /** The report file. */
    static final String REPORT = "report.json";

    private JsonReportWindowsSeparatorWrite()
    {
    }


    /** A fixed report: two findings, two executions, a fixed {@code generatedAt}. */
    static DefineConformanceReport report()
    {
        ConformanceFinding schema = ConformanceFinding.builder().ruleId("DEFINE-XML-0004")
                .element("ItemDef").xpath("/ODM/Study/MetaDataVersion/ItemDef[@OID='IT.AE']")
                .message("missing description").category(Category.SCHEMA).severity(Severity.ERROR)
                .build();
        ConformanceFinding xsd = ConformanceFinding.builder().ruleId("PMDA-DD0004")
                .message("attribute not allowed").line(26).column(12).category(Category.XSD)
                .severity(Severity.WARNING).build();
        return new DefineConformanceReport("/tmp/define.xml", "2.1",
                Instant.parse("2026-07-03T12:00:00Z"), List.of(schema, xsd),
                List.of(new RuleExecution("DEFINE-XML-0004", ExecutionStatus.EXECUTED, 1),
                        new RuleExecution("DEFINE-XML-0065", ExecutionStatus.SKIPPED_MISSING_CT,
                                0)));
    }


    /** Escapes CR and LF so the record reads the same on any host. */
    static String escaped(String aText)
    {
        return aText.replace("\r", "\\r").replace("\n", "\\n");
    }


    /**
     * Writes the report and the separator record into the given directory.
     *
     * @param aArgs
     *            {@code aArgs[0]}: the output directory (exists).
     * @throws IOException
     *             if a write fails; the forked JVM then exits non-zero.
     */
    public static void main(String[] aArgs) throws IOException
    {
        Path dir = Path.of(aArgs[0]);
        JsonReportWriter.write(report(), dir.resolve(REPORT));
        Files.writeString(dir.resolve(SEPARATOR_FILE),
                "line.separator=" + escaped(System.lineSeparator()) + "\nindenter="
                        + escaped(DefaultIndenter.SYSTEM_LINEFEED_INSTANCE.getEol()) + "\n",
                StandardCharsets.UTF_8);
    }
}
