package net.cumba.corej.core.report.xlsx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import net.cumba.corej.core.report.ReportSections;
import org.apache.poi.ss.SpreadsheetVersion;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

/**
 * POI's 32 767-character cell limit ({@code PLAN-corej-memory-footprint} §2.1): a finding value
 * longer than the limit — a CDISC-CG0029 subject list on a big study — made the whole XLSX report
 * write throw. The writer now cuts the text so that the cell is exactly at the limit and ends with
 * the {@code … [truncated: n chars]} marker, logs a WARNING, and never splits a surrogate pair.
 */
class XlsxCellLengthTest
{

    private static final int LIMIT = SpreadsheetVersion.EXCEL2007.getMaxTextLength();

    @Test
    void aTextAtTheLimitIsKeptAsItIs()
    {
        String atLimit = "x".repeat(LIMIT);
        assertSame(atLimit, XlsxReportWriter.cellText(atLimit));
    }


    @Test
    void aTextOverTheLimitEndsWithTheMarkerAndIsExactlyAtTheLimit()
    {
        String over = "a".repeat(LIMIT + 1_000);
        String cut = XlsxReportWriter.cellText(over);
        String marker = "… [truncated: " + over.length() + " chars]";
        assertEquals(LIMIT, cut.length(), "the cut text fills the cell exactly");
        assertTrue(cut.endsWith(marker),
                () -> "ends with the marker: " + cut.substring(LIMIT - 40));
        assertEquals(over.substring(0, LIMIT - marker.length()),
                cut.substring(0, LIMIT - marker.length()), "the kept part is the text's prefix");
    }


    @Test
    void theCutNeverSplitsASurrogatePair()
    {
        String marker = "… [truncated: " + (LIMIT + 10) + " chars]";
        int cutAt = LIMIT - marker.length();
        // a high surrogate exactly at the last kept position, its low surrogate right after it
        StringBuilder sb = new StringBuilder("b".repeat(cutAt - 1));
        sb.append(Character.toChars(0x1F600)); // U+1F600, a pair straddling the cut
        while (sb.length() < LIMIT + 10)
        {
            sb.append('c');
        }
        String over = sb.toString();
        assertEquals(LIMIT + 10, over.length());
        String cut = XlsxReportWriter.cellText(over);
        String kept = cut.substring(0, cut.length() - marker.length());
        assertTrue(cut.endsWith(marker));
        assertFalse(Character.isHighSurrogate(kept.charAt(kept.length() - 1)),
                "the kept part must not end on half a pair");
        assertEquals(cutAt - 1, kept.length(), "the whole pair moves behind the cut");
        assertTrue(cut.length() <= LIMIT);
    }


    @Test
    void anOverLongFindingValueIsWrittenTruncatedWithAWarningInsteadOfThrowing() throws Exception
    {
        String subjects = "S".repeat(LIMIT + 5_000);
        List<String> warnings = new ArrayList<>();
        byte[] written = capturingWarnings(warnings, () -> render(sectionsWithValue(subjects)));
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(written)))
        {
            Sheet details = wb.getSheet("Issue Details");
            String found = null;
            for (Row row : details)
            {
                for (Cell cell : row)
                {
                    if (cell.getCellType() == org.apache.poi.ss.usermodel.CellType.STRING
                            && cell.getStringCellValue().startsWith("SSSS"))
                    {
                        found = cell.getStringCellValue();
                    }
                }
            }
            assertTrue(found != null, "the finding's value cell is written");
            assertEquals(LIMIT, found.length());
            assertTrue(found.endsWith("… [truncated: " + subjects.length() + " chars]"));
        }
        assertTrue(
                warnings.stream().anyMatch(
                        w -> w.startsWith("WARNING Cell text truncated from " + subjects.length())),
                () -> "a truncation WARNING is logged: " + warnings);
        // the WARNING names both lengths: the original, and the cut text's, which is the limit
        assertTrue(
                warnings.contains("WARNING Cell text truncated from " + subjects.length() + " to "
                        + LIMIT + " chars (Excel cell limit " + LIMIT + ")"),
                () -> "the WARNING names the original and the written length: " + warnings);
    }


    @Test
    void aShortValueLogsNothing() throws Exception
    {
        List<String> warnings = new ArrayList<>();
        capturingWarnings(warnings, () -> render(sectionsWithValue("short")));
        assertFalse(warnings.stream().anyMatch(w -> w.contains("truncated from")),
                warnings::toString);
    }

    // ------------------------------------------------------------------
    // Fixtures
    // ------------------------------------------------------------------


    private static byte[] render(ReportSections aSections)
    {
        try
        {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            new XlsxReportWriter(null).write(aSections, out);
            return out.toByteArray();
        }
        catch (java.io.IOException e)
        {
            throw new java.io.UncheckedIOException(e);
        }
    }


    private static ReportSections sectionsWithValue(String aValue)
    {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("row", 1);
        row.put("USUBJID", "S1");
        row.put("SEQ", "");
        row.put("values", List.of(aValue));
        Map<String, Object> finding = new LinkedHashMap<>();
        finding.put("core_id", "CORE-000100");
        finding.put("message", "a finding with a long value");
        finding.put("dataset", "DM");
        finding.put("domain", "DM");
        finding.put("variables", List.of("$dm_usubjid"));
        finding.put("rows", List.of(row));
        return new ReportSections(Map.of("Standard", "SDTMIG"), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(finding));
    }


    private static byte[] capturingWarnings(List<String> aSink,
            java.util.function.Supplier<byte[]> aBody)
    {
        Handler handler = new Handler()
        {

            @Override
            public void publish(LogRecord aRecord)
            {
                String msg = aRecord.getMessage();
                if (aRecord.getParameters() != null)
                {
                    msg = java.text.MessageFormat.format(msg, aRecord.getParameters());
                }
                aSink.add(aRecord.getLevel() + " " + msg);
            }


            @Override
            public void flush()
            {
                // nothing buffered
            }


            @Override
            public void close()
            {
                // nothing to release
            }
        };
        handler.setLevel(Level.ALL);
        Logger juli = Logger.getLogger(XlsxReportWriter.class.getName());
        Level previous = juli.getLevel();
        juli.addHandler(handler);
        juli.setLevel(Level.ALL);
        try
        {
            return aBody.get();
        }
        finally
        {
            juli.removeHandler(handler);
            juli.setLevel(previous);
        }
    }

}
