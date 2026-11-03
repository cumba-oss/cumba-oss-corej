package net.cumba.corej.core.report;

import static net.cumba.datatable.testkit.TestMetadataFixtures.column;
import static net.cumba.datatable.testkit.TestMetadataFixtures.lib;
import static net.cumba.datatable.testkit.TestMetadataFixtures.table;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.RealTables;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleRunnerCalls;
import net.cumba.corej.core.exec.Violation;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.report.ValidationFinding;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-corej-engine-sdtm-increment-gaps} D-ROW0, review REV-A M3: a finding about a
 * <b>variable</b> — the per-variable metadata path ({@code {VAR}} leaf scope) and the Define
 * ItemDef universe — names no data row, whatever the rule's {@code Sensitivity}. The two sites
 * carried row 0 (DATASET) or the column / ItemDef index (RECORD); a column index is a real row on
 * any dataset with more records than columns, so the report printed "row 2" for the second column
 * and the data browser filtered that record. Both now carry {@link Violation#NO_ROW}.
 */
class VariableVerdictCarriesNoRowTest
{

    /** More records than columns: a column index is an in-range row here. */
    private static final IDataTable AE = RealTables.of("AE").str("STUDYID", "S", "S", "S", "S", "S")
            .str("AETERM", "a", "b", "c", "d", "e").str("AESER", "Y", "N", "Y", "N", "Y").build();

    private static Rule load(String aSensitivity, String aCheck) throws Exception
    {
        Rule rule = RulePackageLoader
                .loadFromString("{\"rules\":{\"T\":{\"Core\":{\"Id\":\"VAR-ROW\"},"
                        + "\"Sensitivity\":\"" + aSensitivity + "\",\"Check\":{\"expression\":\""
                        + aCheck
                        + "\"},\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"variable_name\"]}}}}")
                .getRules().get("T");
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private static List<Long> rows(RuleExecutionResult aResult)
    {
        return aResult.getViolations().stream().map(Violation::getRow).toList();
    }


    @Test
    void aRecordVariableFindingCarriesNoRowNotItsColumnIndex() throws Exception
    {
        Rule rule = load("Record", "varname() == \\\"AETERM\\\" or varname() == \\\"AESER\\\"");
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, AE);
        assertEquals(List.of(Violation.NO_ROW, Violation.NO_ROW), rows(result), result.toString());
        assertEquals(List.of("AETERM", "AESER"), result.getViolations().stream()
                .map(v -> v.getValues().get("variable_name")).toList());
        List<ValidationFinding> findings = new ValidationReportBuilder()
                .add("AE", "ae.xpt", rule, result).build().getMembers().get(0).getFindings();
        assertFalse(findings.isEmpty());
        findings.forEach(f -> assertFalse(f.hasRows(), f.toString()));
    }


    @Test
    void aDatasetVariableFindingCarriesNoRowNotRowZero() throws Exception
    {
        RuleExecutionResult result = RuleRunnerCalls
                .execute(load("Dataset", "varname() == \\\"AESER\\\""), AE);
        assertEquals(List.of(Violation.NO_ROW), rows(result), result.toString());
    }


    @Test
    void aDefineItemDefFindingCarriesNoRow() throws Exception
    {
        // the Define universe iterates the ItemDefs; the second one (AESER) fires
        Rule rule = load("Record", "varname() == \\\"AESER\\\"");
        rule.setVariableUniverse(net.cumba.corej.core.model.VariableUniverse.DEFINE);
        MetadataProvider define = MetadataLibraryProvider
                .forDefine(lib("d")
                        .table(table("AE").column(column("AETERM", 0, DataValueType.STRING).build())
                                .column(column("AESER", 1, DataValueType.STRING).build()).build())
                        .build());
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, AE, _ -> null, "AE", null, null,
                define);
        assertEquals(List.of(Violation.NO_ROW), rows(result), result.toString());
    }
}
