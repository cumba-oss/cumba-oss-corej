package net.cumba.corej.core.report.xlsx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.report.ReportSections;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * The xlsx side of {@code PLAN-feature-rule-view-source-docs.md} RSD-C17: the corpus provenance
 * rows of {@code Conformance Details} and the {@code Rule Hash} column of {@code Rules Report} are
 * written when the sections carry them, and the sheets are unchanged when they do not (the byte
 * goldens stay as they are).
 */
class XlsxRuleProvenanceTest
{

    private static final String HASH = "a".repeat(64);

    private static ReportSections sections(boolean aProvenance)
    {
        Map<String, @Nullable Object> details = new LinkedHashMap<>();
        details.put("Standard", "SDTMIG");
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("core_id", "CORE-1");
        rule.put("version", "2");
        rule.put("message", "m");
        rule.put("status", "SUCCESS");
        if (aProvenance)
        {
            details.put(ReportSections.RULES_CORPUS_COMMIT, "0123abc");
            details.put(ReportSections.RULES_CORPUS_VERSION, "0.1.0-SNAPSHOT");
            details.put(ReportSections.RULES_CORPUS_DIRTY, true);
            rule.put(ReportSections.RULE_HASH, HASH);
        }
        return new ReportSections(details, List.of(), List.of(), List.of(), List.of(rule),
                List.of(), List.of());
    }


    private static XSSFWorkbook render(ReportSections aSections) throws Exception
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new XlsxReportWriter(null).write(aSections, out);
        return new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()));
    }


    private static @Nullable String cell(Sheet aSheet, int aRow, int aCol)
    {
        Row row = aSheet.getRow(aRow);
        Cell cell = row == null ? null : row.getCell(aCol);
        return cell == null ? null : cell.getStringCellValue();
    }


    private static boolean blank(@Nullable String aText)
    {
        return aText == null || aText.isEmpty();
    }


    @Test
    void theProvenanceRowsAndTheHashColumnAreWrittenWhenPresent() throws Exception
    {
        try (XSSFWorkbook wb = render(sections(true)))
        {
            Sheet conf = wb.getSheet("Conformance Details");
            assertEquals("Rules Corpus Commit", cell(conf, 27, 0));
            assertEquals("0123abc", cell(conf, 27, 1));
            assertEquals("Rules Corpus Version", cell(conf, 28, 0));
            assertEquals("0.1.0-SNAPSHOT", cell(conf, 28, 1));
            assertEquals("Rules Corpus Dirty", cell(conf, 29, 0));
            assertEquals("true", cell(conf, 29, 1));

            Sheet rules = wb.getSheet("Rules Report");
            assertEquals(XlsxReportWriter.RULE_HASH_HEADER, cell(rules, 0, 12));
            assertEquals(HASH, cell(rules, 1, 12));
            assertEquals("Severity", cell(rules, 0, 11), "after the v2-only columns");
        }
    }


    @Test
    void withoutThemNeitherRowNorColumnAppears() throws Exception
    {
        try (XSSFWorkbook wb = render(sections(false)))
        {
            Sheet conf = wb.getSheet("Conformance Details");
            assertTrue(blank(cell(conf, 27, 0)), "no row 28: " + cell(conf, 27, 0));
            Sheet rules = wb.getSheet("Rules Report");
            assertTrue(blank(cell(rules, 0, 12)), "no Rule Hash header: " + cell(rules, 0, 12));
            assertTrue(blank(cell(rules, 1, 12)), "no hash cell: " + cell(rules, 1, 12));
        }
    }
}
