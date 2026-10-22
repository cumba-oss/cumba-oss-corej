package net.cumba.corej.core.report.xlsx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.function.Function;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

/**
 * When the appended headers of the {@code Rules Report} and {@code Issue Details} sheets count as
 * present: only a cell holding non-blank TEXT does — a numeric or blank-text placeholder is
 * overwritten, a real header is kept as the template wrote it.
 */
class XlsxHeaderPresenceTest
{

    /** The header the method appends first, at the column it appends it to. */
    private record Appended(String sheet, int column, String header)
    {
    }

    private static Appended appended(String aSheet, Function<XSSFWorkbook, Sheet> aMethod)
        throws IOException
    {
        try (XSSFWorkbook wb = new XSSFWorkbook())
        {
            wb.createSheet(aSheet);
            Row header = aMethod.apply(wb).getRow(0);
            int last = header.getLastCellNum() - 1;
            // the rules sheet appends six headers, the details sheet one: find the first appended
            int first = "Rules Report".equals(aSheet) ? last - 5 : last;
            return new Appended(aSheet, first, header.getCell(first).getStringCellValue());
        }
    }


    private static String headerAfter(Appended aAt, Function<XSSFWorkbook, Sheet> aMethod,
            java.util.function.Consumer<Cell> aPlaceholder)
        throws IOException
    {
        try (XSSFWorkbook wb = new XSSFWorkbook())
        {
            Sheet sheet = wb.createSheet(aAt.sheet());
            aPlaceholder.accept(sheet.createRow(0).createCell(aAt.column()));
            return aMethod.apply(wb).getRow(0).getCell(aAt.column()).getStringCellValue();
        }
    }


    private static void judge(String aSheet, Function<XSSFWorkbook, Sheet> aMethod)
        throws IOException
    {
        Appended at = appended(aSheet, aMethod);
        assertTrue(at.column() > 0, at.toString());
        assertEquals(at.header(), headerAfter(at, aMethod, c -> c.setCellValue(1.0)),
                "a numeric placeholder is overwritten");
        assertEquals(at.header(), headerAfter(at, aMethod, c -> c.setCellValue("  ")),
                "a blank-text placeholder is overwritten");
        assertEquals("Custom", headerAfter(at, aMethod, c -> c.setCellValue("Custom")),
                "a template's own header is kept");
    }


    @Test
    void theRulesReportHeadersArePresentOnlyAsNonBlankText() throws IOException
    {
        judge("Rules Report", XlsxReportWriter::rulesReportSheet);
        assertEquals("Executed",
                appended("Rules Report", XlsxReportWriter::rulesReportSheet).header());
    }


    @Test
    void theIssueDetailsHeaderIsPresentOnlyAsNonBlankText() throws IOException
    {
        judge("Issue Details", XlsxReportWriter::issueDetailsSheet);
        assertEquals(XlsxReportWriter.DETAIL_COLUMNS_HEADER,
                appended("Issue Details", XlsxReportWriter::issueDetailsSheet).header());
    }
}
