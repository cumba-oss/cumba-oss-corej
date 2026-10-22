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

    /** Where {@code aMethod} appends {@code aHeader} on a fresh sheet, found by its text. */
    private static Appended appended(String aSheet, Function<XSSFWorkbook, Sheet> aMethod,
            String aHeader)
        throws IOException
    {
        try (XSSFWorkbook wb = new XSSFWorkbook())
        {
            wb.createSheet(aSheet);
            Row header = aMethod.apply(wb).getRow(0);
            for (Cell cell : header)
            {
                if (aHeader.equals(cell.getStringCellValue()))
                {
                    return new Appended(aSheet, cell.getColumnIndex(), aHeader);
                }
            }
            throw new AssertionError(aHeader + " was not appended to " + aSheet);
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


    private static Appended judge(String aSheet, Function<XSSFWorkbook, Sheet> aMethod,
            String aHeader)
        throws IOException
    {
        Appended at = appended(aSheet, aMethod, aHeader);
        assertTrue(at.column() > 0, at.toString());
        assertEquals(at.header(), headerAfter(at, aMethod, c -> c.setCellValue(1.0)),
                "a numeric placeholder is overwritten");
        assertEquals(at.header(), headerAfter(at, aMethod, c -> c.setCellValue("  ")),
                "a blank-text placeholder is overwritten");
        assertEquals("Custom", headerAfter(at, aMethod, c -> c.setCellValue("Custom")),
                "a template's own header is kept");
        return at;
    }


    @Test
    void theRulesReportHeadersArePresentOnlyAsNonBlankText() throws IOException
    {
        // the six appended headers start right after the six template columns
        assertEquals(6,
                judge("Rules Report", XlsxReportWriter::rulesReportSheet, "Executed").column());
    }


    @Test
    void theIssueDetailsHeaderIsPresentOnlyAsNonBlankText() throws IOException
    {
        Appended at = judge("Issue Details", XlsxReportWriter::issueDetailsSheet,
                XlsxReportWriter.DETAIL_COLUMNS_HEADER);
        assertEquals(XlsxReportWriter.DETAIL_COLUMNS_HEADER, at.header());
    }
}
