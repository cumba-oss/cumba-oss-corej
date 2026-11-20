package net.cumba.corej.core.report.xlsx;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import net.cumba.corej.core.model.Authority;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.corej.core.report.ReportAssembler;
import net.cumba.corej.core.report.ReportSections;
import net.cumba.datatable.report.FindingKind;
import net.cumba.datatable.report.RowFindingSlab;
import net.cumba.datatable.report.Severity;
import net.cumba.datatable.report.ValidationFinding;
import net.cumba.datatable.report.ValidationReport;
import net.cumba.datatable.report.ValidationReportMember;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

class XlsxReportWriterTest
{

    private static final String CORE_001 = "CORE-001";

    private static final String CORE_002 = "CORE-002";

    // ------------------------------------------------------------------
    // Structure: sheet names/order + template header rows survive
    // ------------------------------------------------------------------

    @Test
    void sheetNamesAndOrderMatchTemplate() throws Exception
    {
        // Five template sheets plus the programmatically appended Skipped Rules sheet.
        try (XSSFWorkbook wb = render(sampleSections(), 10_000))
        {
            assertEquals(6, wb.getNumberOfSheets());
            assertEquals("Conformance Details", wb.getSheetName(0));
            assertEquals("Dataset Details", wb.getSheetName(1));
            assertEquals("Issue Summary", wb.getSheetName(2));
            assertEquals("Issue Details", wb.getSheetName(3));
            assertEquals("Rules Report", wb.getSheetName(4));
            assertEquals("Skipped Rules", wb.getSheetName(5));
        }
    }


    @Test
    void templateHeaderRowsArePreserved() throws Exception
    {
        try (XSSFWorkbook wb = render(sampleSections(), 10_000))
        {
            assertEquals("Conformance Details", string(wb.getSheet("Conformance Details"), 0, 0));
            // Dataset Details header (row 1).
            Sheet ds = wb.getSheet("Dataset Details");
            assertEquals("Dataset", string(ds, 0, 0));
            assertEquals("Label", string(ds, 0, 1));
            assertEquals("Location", string(ds, 0, 2));
            assertEquals("Number of Records", string(ds, 0, 5));
            // Issue Details header.
            Sheet det = wb.getSheet("Issue Details");
            assertEquals("CORE-ID", string(det, 0, 0));
            assertEquals("Value(s)", string(det, 0, 8));
        }
    }

    // ------------------------------------------------------------------
    // Conformance Details
    // ------------------------------------------------------------------


    // "0.5.0.0" is a CORE engine version string, not an IP address.
    @SuppressWarnings("PMD.AvoidUsingHardCodedIP")
    @Test
    void conformanceValuesLandInColumnBAtMappedRows() throws Exception
    {
        try (XSSFWorkbook wb = render(sampleSections(), 10_000))
        {
            Sheet c = wb.getSheet("Conformance Details");
            assertEquals("1.50 seconds", string(c, 2, 1)); // row 3 Total Runtime
            assertEquals("0.5.0.0", string(c, 3, 1)); // row 4 CORE Engine Version
            assertEquals("None", string(c, 4, 1)); // row 5 Issue Limit per Rule
            assertEquals("None", string(c, 5, 1)); // row 6 Issue Limit per Dataset
            assertEquals("SDTMIG", string(c, 8, 1)); // row 9 Standard
            assertEquals("V3.4", string(c, 10, 1)); // row 11 Version
            assertEquals("sdtmct-2024-09-27", string(c, 12, 1)); // row 13 CT Version
        }
    }


    @Test
    void issueLimitPerSheetShowsEffectiveLimit() throws Exception
    {
        try (XSSFWorkbook wb = render(sampleSections(), 10_000))
        {
            // Row 7 (0-based 6), column B — the XLSX shows the effective limit (JSON emits null).
            assertEquals("10000", string(wb.getSheet("Conformance Details"), 6, 1));
        }
    }


    @Test
    void unlimitedLimitShowsNone() throws Exception
    {
        try (XSSFWorkbook wb = render(sampleSections(), null))
        {
            assertEquals("None", string(wb.getSheet("Conformance Details"), 6, 1));
        }
    }


    @Test
    void absentOptionalConformanceRowsKeepTemplateDefaults() throws Exception
    {
        // No Sub-Standard / TIG Use Case / dictionary versions supplied → template defaults
        // survive.
        try (XSSFWorkbook wb = render(sampleSections(), 10_000))
        {
            Sheet c = wb.getSheet("Conformance Details");
            assertEquals("Sub-Standard", string(c, 9, 0)); // label preserved (col A)
            assertEquals("NAP", string(c, 9, 1)); // template default preserved (col B)
            assertEquals("not configured", string(c, 14, 1)); // UNII Version default
        }
    }


    /**
     * PLAN-dictionary-seeder Phase 6a — the run-level {@code Dictionary_Basis} line reaches the
     * XLSX (template row 21), alongside {@code Neoplasm_Version} (row 22 — seven types, seven
     * fields now) and {@code Library_Metadata_Basis} (row 23 — the {@code Fix #369} field that
     * previously reached the JSON and nothing else).
     */
    @Test
    void dictionaryBasisNeoplasmVersionAndLibraryBasisLandAtRows21To23() throws Exception
    {
        ReportSections degraded = new ReportAssembler()
                .report(ValidationReport.builder().members(List.of()).build())
                .conformance(ReportAssembler.Conformance.builder().standard("sdtmig")
                        .dictionaryBasis("external dictionaries degraded: 0 of 98 …")
                        .neoplasmVersion("2026-03-27")
                        .libraryMetadataBasis("unavailable — the CDISC Library …").build())
                .sections();
        try (XSSFWorkbook wb = render(degraded, 10_000))
        {
            Sheet c = wb.getSheet("Conformance Details");
            assertEquals("Dictionary Basis", string(c, 20, 0));
            assertEquals("external dictionaries degraded: 0 of 98 …", string(c, 20, 1));
            assertEquals("Neoplasm Version", string(c, 21, 0));
            assertEquals("2026-03-27", string(c, 21, 1));
            assertEquals("Library Metadata Basis", string(c, 22, 0));
            assertEquals("unavailable — the CDISC Library …", string(c, 22, 1));
        }
    }


    /**
     * {@code PLAN-corej-engine-sdtm-increment-gaps} G-355: {@code HGNC_Version} lands on row 26,
     * past the template's last row, with its label; a run without the HGNC dictionary leaves no row
     * 26 at all.
     */
    @Test
    void hgncVersionLandsOnACreatedRow26WithItsLabel() throws Exception
    {
        ReportSections withHgnc = new ReportAssembler()
                .report(ValidationReport.builder().members(List.of()).build())
                .conformance(ReportAssembler.Conformance.builder().standard("sdtmig")
                        .hgncVersion("2026-10-30").build())
                .sections();
        try (XSSFWorkbook wb = render(withHgnc, 10_000))
        {
            Sheet c = wb.getSheet("Conformance Details");
            assertEquals("HGNC Version", string(c, 25, 0));
            assertEquals("2026-10-30", string(c, 25, 1));
        }
        try (XSSFWorkbook wb = render(sampleSections(), 10_000))
        {
            assertEquals(null, wb.getSheet("Conformance Details").getRow(25),
                    "no HGNC dictionary, no row");
        }
    }


    /**
     * {@code PLAN-corej-engine-sdtm-increment-gaps} G-350 V3: the {@code Codetables} header entry
     * lands on row 27, created with its label like row 26; a run without it leaves no row 27.
     */
    @Test
    void codetablesStateLandsOnACreatedRow27WithItsLabel() throws Exception
    {
        ReportSections withState = new ReportAssembler()
                .report(ValidationReport.builder().members(List.of())
                        .skippedRules(List.of(net.cumba.datatable.report.SkippedRuleEntry.builder()
                                .coreId("CORE-1").dataset("DD")
                                .reason("Rule skipped — codetable_terms: "
                                        + net.cumba.corej.core.exec.CodetableAnswer.NOT_SEEDED)
                                .build()))
                        .build())
                .conformance(ReportAssembler.Conformance.builder().standard("sdtmig").build())
                .sections();
        try (XSSFWorkbook wb = render(withState, 10_000))
        {
            Sheet c = wb.getSheet("Conformance Details");
            assertEquals("Codetables", string(c, 26, 0));
            assertEquals(net.cumba.corej.core.exec.CodetableAnswer.NOT_SEEDED, string(c, 26, 1));
        }
        try (XSSFWorkbook wb = render(sampleSections(), 10_000))
        {
            assertEquals(null, wb.getSheet("Conformance Details").getRow(26),
                    "no codetable SKIP, no row");
        }
    }


    /**
     * On a healthy run the two basis keys are absent by design, and their template cells are
     * deliberately blank — "not configured" would misread absence (= healthy) as a problem — while
     * {@code Neoplasm Version} defaults like its six version siblings.
     */
    @Test
    void healthyRunLeavesTheBasisRowsBlank() throws Exception
    {
        try (XSSFWorkbook wb = render(sampleSections(), 10_000))
        {
            Sheet c = wb.getSheet("Conformance Details");
            assertNull(string(c, 20, 1), "Dictionary Basis stays blank on a healthy run");
            assertEquals("not configured", string(c, 21, 1)); // Neoplasm Version default
            assertNull(string(c, 22, 1), "Library Metadata Basis stays blank on a healthy run");
            // P12: the two rows appended by PLAN-report-conformance-fields stay blank too.
            assertNull(string(c, 23, 1), "CT Declaration Mismatch stays blank on a healthy run");
            assertNull(string(c, 24, 1), "Define Metadata Basis stays blank on a healthy run");
        }
    }


    /**
     * P12 (PLAN-report-conformance-fields T1-2 a/b): {@code CT_Declaration_Mismatch} and
     * {@code Define_Metadata_Basis} were JSON-only. They now land in the two rows appended to the
     * template, 24 and 25, under their display labels — asserted with DISTINCT values so a
     * transposed mapping would be caught.
     */
    @Test
    void ctDeclarationMismatchAndDefineMetadataBasisLandAtRows24And25() throws Exception
    {
        ReportSections degraded = new ReportAssembler()
                .report(ValidationReport.builder().members(List.of()).build())
                .conformance(ReportAssembler.Conformance.builder().standard("sdtmig")
                        .ctDeclarationMismatch("define declares sdtmct-2023-12-15; run used none")
                        .defineMetadataBasis("degraded — the Define-XML could not be parsed …")
                        .build())
                .sections();
        try (XSSFWorkbook wb = render(degraded, 10_000))
        {
            Sheet c = wb.getSheet("Conformance Details");
            assertEquals("CT Declaration Mismatch", string(c, 23, 0));
            assertEquals("define declares sdtmct-2023-12-15; run used none", string(c, 23, 1));
            assertEquals("Define Metadata Basis", string(c, 24, 0));
            assertEquals("degraded — the Define-XML could not be parsed …", string(c, 24, 1));
            // Row 25 is the last one the template carries.
            assertEquals(24, c.getLastRowNum());
        }
    }


    /**
     * P7 (PLAN-report-conformance-fields): the writer passes the engine's stated cap and version
     * straight into rows 5, 6 and 4. The writer was never wrong here — this pins the mapping so the
     * corrected engine values cannot be silently re-routed.
     */
    @Test
    void appliedIssueLimitAndEngineVersionLandAtRows4To6() throws Exception
    {
        ReportSections capped = new ReportAssembler()
                .report(ValidationReport.builder().members(List.of()).build())
                .conformance(ReportAssembler.Conformance.builder().standard("sdtmig")
                        .coreEngineVersion("9.9.9-TEST").issueLimitPerRule(2).build())
                .sections();
        try (XSSFWorkbook wb = render(capped, 10_000))
        {
            Sheet c = wb.getSheet("Conformance Details");
            assertEquals("CORE Engine Version", string(c, 3, 0));
            assertEquals("9.9.9-TEST", string(c, 3, 1));
            assertEquals("Issue Limit per Rule", string(c, 4, 0));
            assertEquals("2", string(c, 4, 1));
            assertEquals("Issue Limit per Dataset", string(c, 5, 0));
            assertEquals("True", string(c, 5, 1));
        }
    }

    // ------------------------------------------------------------------
    // Dataset Details — numeric cells
    // ------------------------------------------------------------------


    @Test
    void datasetDetailsWritesValuesAndNumericCells() throws Exception
    {
        try (XSSFWorkbook wb = render(sampleSections(), 10_000))
        {
            Sheet ds = wb.getSheet("Dataset Details");
            Row r = ds.getRow(1);
            assertEquals("ae.xpt", r.getCell(0).getStringCellValue());
            assertEquals("Adverse Events", r.getCell(1).getStringCellValue());
            assertEquals("/study/sdtm", r.getCell(2).getStringCellValue());
            assertEquals(CellType.NUMERIC, r.getCell(4).getCellType());
            assertEquals(12.345, r.getCell(4).getNumericCellValue(), 1e-9);
            assertEquals(CellType.NUMERIC, r.getCell(5).getCellType());
            assertEquals(100.0, r.getCell(5).getNumericCellValue(), 1e-9);
        }
    }

    // ------------------------------------------------------------------
    // Issue Summary
    // ------------------------------------------------------------------


    @Test
    void issueSummaryRowsWritten() throws Exception
    {
        try (XSSFWorkbook wb = render(sampleSections(), 10_000))
        {
            Sheet s = wb.getSheet("Issue Summary");
            Row r0 = s.getRow(1);
            assertEquals("ae.xpt", r0.getCell(0).getStringCellValue());
            assertEquals(CORE_001, r0.getCell(1).getStringCellValue());
            assertEquals(CellType.NUMERIC, r0.getCell(3).getCellType());
            assertEquals(2.0, r0.getCell(3).getNumericCellValue(), 1e-9);
        }
    }

    // ------------------------------------------------------------------
    // Issue Details — list joining, numeric row
    // ------------------------------------------------------------------


    @Test
    void issueDetailsJoinsListsAndWritesNumericRow() throws Exception
    {
        try (XSSFWorkbook wb = render(sampleSections(), 10_000))
        {
            Sheet det = wb.getSheet("Issue Details");
            Row r = det.getRow(1); // first detail, sorted by (core_id, dataset)
            assertEquals(CORE_001, r.getCell(0).getStringCellValue());
            assertEquals("ae.xpt", r.getCell(3).getStringCellValue());
            assertEquals("CDISC001", r.getCell(4).getStringCellValue()); // USUBJID
            assertEquals(CellType.NUMERIC, r.getCell(5).getCellType()); // Record (row)
            assertEquals(2.0, r.getCell(5).getNumericCellValue(), 1e-9);
            assertEquals("1", r.getCell(6).getStringCellValue()); // SEQ
            assertEquals("AESTDY, DOMAIN", r.getCell(7).getStringCellValue()); // Variable(s)
            assertEquals("5, AE", r.getCell(8).getStringCellValue()); // Value(s)
        }
    }


    /**
     * PLAN-finding-values-record-level-only (owner Q-B, 2026-10-05): the sheet carries v2's exact
     * states — a column the finding lists by name without a value is a column of its own, told from
     * an empty value ({@code null} in {@code values}) and from a missing one ({@code .}).
     */
    @Test
    void issueDetailsRendersNameOnlyColumnsInTheirOwnAppendedColumn() throws Exception
    {
        ReportSections sections = new ReportSections(java.util.Map.of("Standard", "SDTMIG"),
                List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(java.util.Map.of("core_id", "CORE-DS", "message", "dataset verdict",
                        "executability", "fully executable", "dataset", "dm.xpt", "domain", "DM",
                        "variables", List.of("$count", "AGE"), "columns",
                        List.of("RANDFL", "ARMCD"), "rows", List.of(java.util.Map.of("row", 1,
                                "USUBJID", "", "SEQ", "", "values", List.of("3", "null"))))));
        try (XSSFWorkbook wb = render(sections, null))
        {
            Sheet det = wb.getSheet("Issue Details");
            Row header = det.getRow(0);
            assertEquals("Columns (name only)", header.getCell(9).getStringCellValue(),
                    "the tenth header is appended after the nine template columns");
            assertEquals(header.getCell(8).getCellStyle().getIndex(),
                    header.getCell(9).getCellStyle().getIndex(),
                    "the appended header reuses the last template header's style");
            Row r = det.getRow(1);
            assertEquals("$count, AGE", r.getCell(7).getStringCellValue());
            assertEquals("3, null", r.getCell(8).getStringCellValue(),
                    "an empty value keeps the token; the name-only columns are not in values");
            assertEquals("RANDFL, ARMCD", r.getCell(9).getStringCellValue());
            // Calling the sheet accessor again on the same workbook must not append twice.
            assertEquals(det, XlsxReportWriter.issueDetailsSheet(wb));
            assertEquals("Columns (name only)", det.getRow(0).getCell(9).getStringCellValue());
        }
    }


    @Test
    void issueDetailsLeavesTheColumnBlankForARecordFindingAndSkipsRowlessFindings() throws Exception
    {
        try (XSSFWorkbook wb = render(sampleSections(), 10_000))
        {
            Sheet det = wb.getSheet("Issue Details");
            assertEquals("Columns (name only)", det.getRow(0).getCell(9).getStringCellValue());
            assertNull(string(det, 1, 9), "a record finding lists nothing");
            // Three v2 rows in sampleSections (2 AE + 1 DM) — the v1 row set, as before.
            assertEquals(CORE_002, string(det, 3, 0));
            assertNull(string(det, 4, 0));
        }
    }


    @Test
    void aV1OnlyDocumentIsRefusedRatherThanRenderedFromTheNullToken()
    {
        ReportSections v1Only = new ReportSections(java.util.Map.of("Standard", "SDTMIG"),
                List.of(), List.of(),
                List.of(java.util.Map.of("core_id", "CORE-001", "message", "m", "dataset", "ae.xpt",
                        "domain", "AE", "variables", List.of("AETERM"), "values", List.of("null"))),
                List.of(), List.of(), List.of());
        IllegalArgumentException e = org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class, () -> XlsxReportWriter.issueDetailRows(v1Only));
        assertEquals(true, e.getMessage().contains("v1-only"), e.getMessage());
        // A document with neither section is simply empty, not an error.
        assertEquals(List.of(),
                XlsxReportWriter.issueDetailRows(new ReportSections(java.util.Map.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of())));
    }

    // ------------------------------------------------------------------
    // Rules Report
    // ------------------------------------------------------------------


    @Test
    void rulesReportRowsWritten() throws Exception
    {
        try (XSSFWorkbook wb = render(sampleSections(), 10_000))
        {
            Sheet rr = wb.getSheet("Rules Report");
            Row r = rr.getRow(1);
            assertEquals(CORE_001, r.getCell(0).getStringCellValue());
            assertEquals("1", r.getCell(1).getStringCellValue());
            assertEquals("ISSUE_REPORTED", r.getCell(5).getStringCellValue());
        }
    }


    /**
     * D65 — the three execution-count columns. The headers are appended programmatically (the
     * shipped template carries only the six Python headers, plus styled-but-EMPTY placeholder cells
     * beyond them — a non-null-cell presence check silently skipped the append once), and the
     * counts render as numeric cells.
     */
    @Test
    void rulesReportSheetCarriesTheThreeExecutionCountColumns() throws Exception
    {
        ValidationReport report = ValidationReport.builder().members(List.of())
                .skippedRules(List.of(net.cumba.datatable.report.SkippedRuleEntry.builder()
                        .coreId(CORE_001).dataset("VS").reason("out of scope").build()))
                .executedCoreIds(List.of(CORE_001, CORE_001)).build();
        try (XSSFWorkbook wb = render(
                new ReportAssembler().report(report).rules(List.of(rule(CORE_001))).sections(),
                10_000))
        {
            Sheet rr = wb.getSheet("Rules Report");
            Row header = rr.getRow(0);
            assertEquals("Executed", header.getCell(6).getStringCellValue());
            assertEquals("Skipped", header.getCell(7).getStringCellValue());
            assertEquals("Errored", header.getCell(8).getStringCellValue());
            assertEquals("RELREC Key", header.getCell(9).getStringCellValue());
            Row row = rr.getRow(1);
            assertEquals(2.0, row.getCell(6).getNumericCellValue());
            assertEquals(1.0, row.getCell(7).getNumericCellValue());
            assertEquals(0.0, row.getCell(8).getNumericCellValue());
            assertNull(string(rr, 1, 9), "no RELREC entry: the key cell stays blank");
        }
    }


    /**
     * OD-9 / {@code PLAN-merge-followups} FU-4 (a) — the v2 rule sheet's {@code RELREC Key} column:
     * a rule with a forward RELREC entry writes the key its merge paired on (by the run standard
     * the sections carry); a rule without one leaves the cell blank.
     */
    @Test
    void rulesReportSheetCarriesTheRelrecKeyColumn() throws Exception
    {
        ValidationReport report = ValidationReport.builder().members(List.of())
                .executedCoreIds(List.of(CORE_001, "CORE-002")).build();
        Rule relrec = rule(CORE_001);
        MatchDataset md = new MatchDataset();
        md.setName("RELREC");
        md.setJoinType("left");
        relrec.setMatchDatasets(List.of(md));
        try (XSSFWorkbook wb = render(new ReportAssembler().report(report)
                .conformance(ReportAssembler.Conformance.builder().standard("sendig")
                        .version("3-1-1").build())
                .rules(List.of(relrec, rule("CORE-002"))).sections(), 10_000))
        {
            Sheet rr = wb.getSheet("Rules Report");
            assertEquals("RELREC Key", string(rr, 0, 9));
            assertEquals(CORE_001, string(rr, 1, 0));
            assertEquals("STUDYID, RELID", string(rr, 1, 9), "SEND: the key the merge paired on");
            assertEquals("CORE-002", string(rr, 2, 0));
            assertNull(string(rr, 2, 9), "no forward RELREC entry: blank");
        }
    }


    /**
     * {@code PLAN-report-v2-rule-metadata} RM5 — the rule sheet carries the rule's PMDA ids and its
     * declared severity, appended after {@code RELREC Key} so no earlier column moves. A rule
     * without PMDA ids leaves the id cell blank; an orphan row (a finding of a rule the run did not
     * supply) has neither value, so both cells stay blank.
     */
    @Test
    void rulesReportSheetCarriesThePmdaIdsAndTheDeclaredSeverity() throws Exception
    {
        ValidationReport report = ValidationReport.builder()
                .members(List.of(ValidationReportMember.builder().domain("AE").fileName("ae.xpt")
                        .findings(List.of(ValidationFinding.builder().source("cumba.core")
                                .ruleId("CORE-999").kind(FindingKind.ENGINE_ERROR)
                                .severity(Severity.ERROR).message("boom").variableNames(List.of())
                                .rows(RowFindingSlab.EMPTY).build()))
                        .build()))
                .executedCoreIds(List.of(CORE_001, "CORE-002", "CORE-999")).build();
        Rule pmda = rule(CORE_001);
        Authority authority = new Authority();
        authority.setOrganization("PMDA");
        authority.setRuleIds(List.of("SD1002", "SD0058"));
        pmda.setAuthorities(List.of(authority));
        pmda.setSeverity(Severity.WARNING);
        try (XSSFWorkbook wb = render(new ReportAssembler().report(report)
                .rules(List.of(pmda, rule("CORE-002"))).sections(), 10_000))
        {
            Sheet rr = wb.getSheet("Rules Report");
            assertEquals("RELREC Key", string(rr, 0, 9), "the earlier appended columns stay put");
            assertEquals("PMDA Rule ID", string(rr, 0, 10));
            assertEquals("Severity", string(rr, 0, 11));
            assertEquals(CORE_001, string(rr, 1, 0));
            assertEquals("SD0058, SD1002", string(rr, 1, 10));
            assertEquals("Warning", string(rr, 1, 11), "the declared severity");
            assertEquals("CORE-002", string(rr, 2, 0));
            Cell noPmda = rr.getRow(2).getCell(10);
            assertNotNull(noPmda, "a rule without PMDA ids writes the cell");
            assertEquals(CellType.STRING, noPmda.getCellType(), "no PMDA ids: a STRING cell");
            assertEquals("", noPmda.getStringCellValue(), "no PMDA ids: the empty string");
            assertEquals("Error", string(rr, 2, 11), "an absent Severity is Error");
            assertEquals("CORE-999", string(rr, 3, 0));
            assertNoValue(rr, 3, 10, "an orphan row has no PMDA ids (not even \"\")");
            assertNoValue(rr, 3, 11, "an orphan row has no declared severity (not even \"\")");
        }
    }

    // ------------------------------------------------------------------
    // Skipped Rules (programmatically created sheet)
    // ------------------------------------------------------------------


    @Test
    void skippedRulesSheetCreatedWithHeaderWhenEmpty() throws Exception
    {
        // The template carries no Skipped Rules sheet — the writer appends it with its header
        // even when there are no skipped entries.
        try (XSSFWorkbook wb = render(sampleSections(), 10_000))
        {
            Sheet sk = wb.getSheet("Skipped Rules");
            assertEquals("Core ID", string(sk, 0, 0));
            assertEquals("Dataset", string(sk, 0, 1));
            assertEquals("Reason", string(sk, 0, 2));
            assertNull(string(sk, 1, 0), "no data rows without skipped entries");
        }
    }


    @Test
    void skippedRulesRowsWritten() throws Exception
    {
        try (XSSFWorkbook wb = render(sectionsWithSkippedRules(), 10_000))
        {
            Sheet sk = wb.getSheet("Skipped Rules");
            Row r1 = sk.getRow(1);
            assertEquals("CDISC-CG0040", r1.getCell(0).getStringCellValue());
            assertEquals("EX", r1.getCell(1).getStringCellValue());
            assertEquals("domain EX not in Scope.Domains.Include [AE]",
                    r1.getCell(2).getStringCellValue());
            Row r2 = sk.getRow(2);
            assertEquals(CORE_002, r2.getCell(0).getStringCellValue());
            assertEquals("DM", r2.getCell(1).getStringCellValue());
            assertEquals("Rule skipped — no Library access", r2.getCell(2).getStringCellValue());
        }
    }


    @Test
    void absentScopedDatasetRowWritten() throws Exception
    {
        // PLAN-feature-engine-absent-dataset-record: the third skip channel reaches the sheet as
        // an ordinary row of the existing three columns, naming the ABSENT dataset
        String reason = "dataset EX is not in the study; Scope.Domains.Include [EX] names it";
        ValidationReport report = new net.cumba.corej.core.report.ValidationReportBuilder()
                .absentScopedDataset("EX", rule("COREJ-SDTM-5000"), reason).build();
        try (XSSFWorkbook wb = render(new ReportAssembler().report(report)
                .rules(List.of(rule("COREJ-SDTM-5000"))).sections(), 10_000))
        {
            Row r1 = wb.getSheet("Skipped Rules").getRow(1);
            assertEquals("COREJ-SDTM-5000", r1.getCell(0).getStringCellValue());
            assertEquals("EX", r1.getCell(1).getStringCellValue());
            assertEquals(reason, r1.getCell(2).getStringCellValue());
        }
    }

    // ------------------------------------------------------------------
    // Truncation
    // ------------------------------------------------------------------


    @Test
    void listSheetsTruncatedToMaxRows() throws Exception
    {
        // The template ships pre-formatted empty placeholder rows below the header (matching
        // openpyxl), so truncation is asserted on the data written, not on row existence: with a
        // cap of 1, exactly one data row carries a core_id and rows beyond it stay blank.
        try (XSSFWorkbook wb = render(sampleSections(), 1))
        {
            Sheet det = wb.getSheet("Issue Details");
            assertEquals(CORE_001, string(det, 1, 0), "first (only) data row present");
            assertNull(string(det, 2, 0), "no data written beyond the cap");
            assertNull(string(det, 3, 0), "no data written beyond the cap");
        }
    }

    // ------------------------------------------------------------------
    // resolveMaxRows
    // ------------------------------------------------------------------


    @Test
    void resolveMaxRowsDefaultsTo10000WhenNothingSet()
    {
        assertEquals(10_000, XlsxReportWriter.resolveMaxRows(null));
    }


    @Test
    void resolveMaxRowsUsesArgWhenSet()
    {
        assertEquals(250, XlsxReportWriter.resolveMaxRows(250));
    }


    @Test
    void resolveMaxRowsZeroMeansUnlimited()
    {
        assertNull(XlsxReportWriter.resolveMaxRows(0));
    }


    @Test
    void resolveMaxRowsNegativeFallsBackToDefault()
    {
        assertEquals(10_000, XlsxReportWriter.resolveMaxRows(-5));
    }

    // ------------------------------------------------------------------
    // Relocated with the writer (Fix #224): these lived in corej-core, where they can no
    // longer reach the XLSX writer at all.
    // ------------------------------------------------------------------


    /**
     * From {@code RulesReportSkippedStatusTest} (C2): a rule that was skipped on every dataset must
     * surface as {@code SKIPPED} in the Rules Report sheet, and one that ran somewhere must not.
     * The status is derived in the engine's assembler; what is proved here is that the workbook
     * shows whatever the shared sections say.
     */
    @Test
    void rulesReportSheetShowsTheSkippedStatusFromTheSections() throws Exception
    {
        ValidationReport skippedEverywhere = ValidationReport.builder().members(List.of())
                .skippedRules(List.of(net.cumba.datatable.report.SkippedRuleEntry.builder()
                        .coreId(CORE_001).dataset("AE").reason("out of scope").build()))
                .executedCoreIds(List.of()).build();
        try (XSSFWorkbook wb = render(new ReportAssembler().report(skippedEverywhere)
                .rules(List.of(rule(CORE_001))).sections(), 10_000))
        {
            Row row = wb.getSheet("Rules Report").getRow(1);
            assertEquals(CORE_001, row.getCell(0).getStringCellValue());
            // RULES_COLUMNS = core_id, version, cdisc_rule_id, fda_rule_id, message, status
            assertEquals("SKIPPED", row.getCell(5).getStringCellValue());
        }

        ValidationReport partiallySkipped = ValidationReport.builder().members(List.of())
                .skippedRules(List.of(net.cumba.datatable.report.SkippedRuleEntry.builder()
                        .coreId(CORE_001).dataset("VS").reason("out of scope").build()))
                .executedCoreIds(List.of(CORE_001)).build();
        try (XSSFWorkbook wb = render(new ReportAssembler().report(partiallySkipped)
                .rules(List.of(rule(CORE_001))).sections(), 10_000))
        {
            assertEquals("SUCCESS",
                    wb.getSheet("Rules Report").getRow(1).getCell(5).getStringCellValue());
        }
    }


    /**
     * From {@code StudyPseudoDomainReportTest}: {@code STUDY} is a synthetic domain with no dataset
     * behind it, and the workbook must render its finding rows without tripping over the absent
     * {@code Dataset_Details} row.
     */
    @Test
    void rendersASyntheticStudyDomainRow() throws Exception
    {
        // The Issue Details sheet is fed from the v2 Findings (owner Q-B, 2026-10-05), so the
        // synthetic row is a v2 finding with one row; the v1 Issue_Details row rides beside it
        // as every assembled document carries both.
        ReportSections sections = new ReportSections(java.util.Map.of("Standard", "SDTMIG"),
                List.of(),
                List.of(java.util.Map.of("dataset", "STUDY", "core_id", "CORE-STUDY-REPORT",
                        "message", "study-level finding", "issues", 1)),
                List.of(java.util.Map.of("core_id", "CORE-STUDY-REPORT", "message",
                        "study-level finding", "dataset", "STUDY", "domain", "STUDY")),
                List.of(java.util.Map.of("core_id", "CORE-STUDY-REPORT", "status", "SUCCESS")),
                List.of(),
                List.of(java.util.Map.of("core_id", "CORE-STUDY-REPORT", "message",
                        "study-level finding", "dataset", "STUDY", "domain", "STUDY", "variables",
                        List.of(), "rows", List.of(java.util.Map.of("row", "", "USUBJID", "", "SEQ",
                                "", "values", List.of("null"))))));
        try (XSSFWorkbook wb = render(sections, null))
        {
            assertEquals("STUDY",
                    wb.getSheet("Issue Summary").getRow(1).getCell(0).getStringCellValue());
            assertEquals("CORE-STUDY-REPORT",
                    wb.getSheet("Issue Details").getRow(1).getCell(0).getStringCellValue());
            // Unlimited cap renders as the literal "None" in Conformance row 7.
            assertEquals("None",
                    wb.getSheet("Conformance Details").getRow(6).getCell(1).getStringCellValue());
        }
    }

    // ------------------------------------------------------------------
    // Fixtures
    // ------------------------------------------------------------------


    private static XSSFWorkbook render(ReportSections sections, Integer maxRows) throws Exception
    {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new XlsxReportWriter(maxRows).write(sections, out);
        return new XSSFWorkbook(new ByteArrayInputStream(out.toByteArray()));
    }


    // "0.5.0.0" is a CORE engine version string, not an IP address.
    @SuppressWarnings("PMD.AvoidUsingHardCodedIP")
    private static ReportSections sampleSections()
    {
        List<String> aeNames = List.of("USUBJID", "SEQ", "AESTDY", "DOMAIN");
        RowFindingSlab aeSlab = RowFindingSlab.builder(aeNames.size()).addRow(1, new String[]
        {
                "CDISC001", "1", "5", "AE"
        }).addRow(4, new String[]
        {
                "CDISC002", "3", "9", "AE"
        }).build();
        ValidationFinding ae001 = ValidationFinding.builder().source("cumba.core").ruleId(CORE_001)
                .severity(Severity.ERROR).kind(FindingKind.RULE_VIOLATION).message("AE issue")
                .variableNames(aeNames).rows(aeSlab).build();

        List<String> dmNames = List.of("USUBJID", "SEQ", "AGE");
        RowFindingSlab dmSlab = RowFindingSlab.builder(dmNames.size()).addRow(0, new String[]
        {
                "CDISC003", "1", "120"
        }).build();
        ValidationFinding dm002 = ValidationFinding.builder().source("cumba.core").ruleId(CORE_002)
                .severity(Severity.ERROR).kind(FindingKind.RULE_VIOLATION).message("DM issue")
                .variableNames(dmNames).rows(dmSlab).build();

        ValidationReport report = ValidationReport.builder()
                .members(List.of(
                        ValidationReportMember.builder().domain("AE").fileName("ae.xpt")
                                .findings(List.of(ae001)).build(),
                        ValidationReportMember.builder().domain("DM").fileName("dm.xpt")
                                .findings(List.of(dm002)).build()))
                .build();

        return new ReportAssembler().report(report)
                .conformance(ReportAssembler.Conformance.builder().standard("sdtmig").version("3-4")
                        .totalRuntimeSeconds(1.5).coreEngineVersion("0.5.0.0")
                        .ctVersion("sdtmct-2024-09-27").build())
                .datasets(List.of(new ReportAssembler.DatasetInfo("ae.xpt", "Adverse Events",
                        "/study/sdtm", "2026-04-01T00:00:00", 12.345, 100L, "AE", 30)))
                .rules(List.of(rule(CORE_001), rule(CORE_002))).sections();
    }


    private static ReportSections sectionsWithSkippedRules()
    {
        ValidationReport report = ValidationReport.builder().members(List.of())
                .skippedRules(List.of(
                        net.cumba.datatable.report.SkippedRuleEntry.builder().coreId("CDISC-CG0040")
                                .dataset("EX").reason("domain EX not in Scope.Domains.Include [AE]")
                                .build(),
                        net.cumba.datatable.report.SkippedRuleEntry.builder().coreId(CORE_002)
                                .dataset("DM").reason("Rule skipped — no Library access").build()))
                .build();
        return new ReportAssembler().report(report).sections();
    }


    private static Rule rule(String coreId)
    {
        Rule r = new Rule();
        RuleCore core = new RuleCore();
        core.setId(coreId);
        r.setCore(core);
        return r;
    }


    /**
     * Asserts the cell carries no value at all — missing or {@link CellType#BLANK}. Unlike
     * {@link #string}, a STRING cell holding {@code ""} fails: an orphan row omits the key, it does
     * not write it empty.
     */
    private static void assertNoValue(Sheet sheet, int rowIdx, int colIdx, String message)
    {
        Row row = sheet.getRow(rowIdx);
        Cell cell = row == null ? null : row.getCell(colIdx);
        assertTrue(cell == null || cell.getCellType() == CellType.BLANK,
                message + ": found " + (cell == null ? "" : cell.getCellType() + " cell"));
    }


    /**
     * Returns the string value at the cell, treating a missing row, missing cell, or blank/empty
     * cell uniformly as {@code null}. The template ships blank-but-styled placeholder cells, so "no
     * value" and "empty value" must read the same for the assertions above.
     */
    private static String string(Sheet sheet, int rowIdx, int colIdx)
    {
        Row row = sheet.getRow(rowIdx);
        if (row == null)
        {
            return null;
        }
        Cell cell = row.getCell(colIdx);
        if (cell == null || cell.getCellType() == CellType.BLANK)
        {
            return null;
        }
        String value = cell.getStringCellValue();
        return value == null || value.isEmpty() ? null : value;
    }
}
