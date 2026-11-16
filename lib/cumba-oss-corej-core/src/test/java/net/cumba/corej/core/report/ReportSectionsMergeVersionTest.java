package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * FMV-R5 / FMV-R11: a v2 document read back through {@link ReportSections#fromExportDocument} is
 * {@code Report_Version "2.1"} when a finding carries its merge OR any of its rows carries partner
 * records — read off the document itself — and {@code "2.0"} otherwise.
 */
class ReportSectionsMergeVersionTest
{

    private static String version(Map<String, Object> aFinding)
    {
        return String
                .valueOf(ReportSections.fromExportDocument(Map.of("Findings", List.of(aFinding)))
                        .toCombinedExportDocument().get("Report_Version"));
    }


    @Test
    void aPartnerRowAloneMakesTheDocumentVersion21()
    {
        assertEquals("2.1", version(Map.of("core_id", "X", "rows", List.of(Map.of("row", 1),
                Map.of("row", 2, ReportAssembler.FIELD_PARTNERS, List.of(3))))));
    }


    @Test
    void aMergeMakesTheDocumentVersion21()
    {
        assertEquals("2.1", version(
                Map.of("core_id", "X", ReportAssembler.FIELD_MERGE, Map.of(), "rows", List.of())));
    }


    @Test
    void neitherKeepsTheDocumentVersion20()
    {
        assertEquals("2.0", version(
                Map.of("core_id", "X", "rows", List.of(Map.of("row", 1, "values", List.of("A"))))));
        assertEquals("2.0", version(Map.of("core_id", "X", "rows", "not a list")));
        assertEquals("2.0", version(Map.of("core_id", "X", "rows", List.of("not a row"))));
    }
}
