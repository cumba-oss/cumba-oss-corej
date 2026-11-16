package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.JoinType;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.report.Severity;
import org.junit.jupiter.api.Test;

/**
 * {@code RuleRunner.LevelPartners} ({@code PLAN-feature-finding-merge-view} FMV-D15) on the shapes
 * {@code RuleCheckLevelsExecutionTest} leaves out: a merged view of SEVERAL parts (every offset is
 * a multiple of the part count, so a one-part view cannot tell {@code *} from {@code /}), and a
 * partner-less dataset-verdict level that comes AFTER a level which recorded partner rows.
 */
class LevelPartnersEdgesTest
{

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());

    /** A record-level rule over DM joined on USUBJID to every named dataset, with the levels. */
    private static Rule joined(List<String> aParts, String aCheckBody) throws IOException
    {
        StringBuilder match = new StringBuilder("Match_Datasets:\n");
        for (String part : aParts)
        {
            match.append("  - Name: \"").append(part).append("\"\n")
                    .append("    Keys: [\"USUBJID\"]\n");
        }
        Rule rule = YAML.readValue("""
                Core:
                  Id: "T-LP"
                Description: "Raise an error when something is wrong."
                """ + match + aCheckBody, Rule.class);
        rule.setSensitivity(Sensitivity.RECORD);
        for (MatchDataset md : rule.getMatchDatasets())
        {
            if (JoinType.isAbsent(md.getJoinType()))
            {
                md.setJoinType(JoinType.LEFT.getJsonValue());
            }
        }
        Outcome outcome = new Outcome();
        outcome.setMessage("the rule message");
        outcome.setOutputVariables(List.of("USUBJID"));
        rule.setOutcome(outcome);
        assertNull(rule.getRawCheckLevels(), "fixture must parse clean");
        RulePackageLoader.installNativeExpr(rule);
        assertNull(rule.getLoadError(), "fixture must load clean");
        return rule;
    }


    /**
     * DM P1/P2; each part dataset one record per subject, stored in REVERSE subject order (record 0
     * = P2, record 1 = P1), carrying the flag column {@code <PART>FL}: P1 "Y", P2 "N".
     */
    private static RuleExecutionResult run(Rule aRule, List<String> aParts)
    {
        Map<String, IDataTable> tables = new HashMap<>();
        for (String part : aParts)
        {
            tables.put(part, RealTables.of(part).str("USUBJID", "P2", "P1")
                    .str(part + "FL", "N", "Y").build());
        }
        IDataTable dm = RealTables.of("DM").str("USUBJID", "P1", "P2").build();
        return RuleRunnerCalls.execute(aRule, dm, tables::get, "DM", null, null, null,
                Integer.MAX_VALUE, null, null, null, Set.of(), Set.of(), Severity.INFO);
    }


    /** Each violation as {@code LEVEL primaryRow->part records}; {@code *} for a filler. */
    private static List<String> partners(RuleExecutionResult aResult, int aParts)
    {
        ViolationPartners partners = aResult.getPartnerRows();
        assertNotNull(partners, "a levelled merge rule keeps its partner rows: " + aResult);
        assertEquals(aResult.getViolations().size(), partners.size(),
                "aligned with the merged violation list");
        List<String> out = new ArrayList<>();
        for (int i = 0; i < partners.size(); i++)
        {
            Violation v = aResult.getViolations().get(i);
            StringBuilder line = new StringBuilder().append(v.getLevel()).append(' ')
                    .append(v.getRow()).append("->");
            if (!partners.isRecorded(i))
            {
                line.append('*');
            }
            else
            {
                for (int p = 0; p < aParts; p++)
                {
                    line.append(p == 0 ? "" : ",").append(partners.rowAt(i, p));
                }
            }
            out.add(line.toString());
        }
        return out;
    }


    /**
     * Two parts, two record levels: every finding's partner entries sit at its own offset
     * ({@code position × partCount}) and the built partners cover every finding
     * ({@code size × partCount}). ERROR claims P1 (both partners record 1), INFO P2 (record 0).
     */
    @Test
    void aTwoPartViewKeepsEachFindingsPartnersAtItsOwnOffset() throws IOException
    {
        List<String> parts = List.of("AE", "EX");
        RuleExecutionResult r = run(joined(parts, """
                Check:
                  ERROR:
                    expression: >-
                      AE.AEFL == "Y"
                  INFO:
                    expression: >-
                      EX.EXFL == "N"
                """), parts);
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
        assertEquals(List.of("ERROR 0->1,1", "INFO 1->0,0"), partners(r, 2));
    }


    /**
     * A dataset-verdict level AFTER a level that recorded partner rows holds a filler at its own
     * position — it neither inherits a stale entry nor trips the part-count consistency check
     * (which only a level WITH partner rows can violate).
     */
    @Test
    void aDatasetVerdictLevelAfterARecordLevelHoldsAFiller() throws IOException
    {
        List<String> parts = List.of("AE");
        RuleExecutionResult r = run(joined(parts, """
                Check:
                  ERROR:
                    expression: >-
                      AE.AEFL == "Y"
                  INFO:
                    expression: >-
                      record_count() > 0
                """), parts);
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
        assertEquals(List.of("ERROR 0->1", "INFO " + Violation.NO_ROW + "->*"), partners(r, 1));
    }


    /**
     * A dataset-verdict level BEFORE the first level with partner rows, on a five-part view: the
     * first allocation must hold the earlier findings' fillers ({@code max(16, position + 1) ×
     * partCount} entries) — five parts is where a slab of {@code 16 / partCount} entries can no
     * longer hold even one filler.
     */
    @Test
    void aFivePartViewFillsTheLeadingDatasetVerdictBeforeTheFirstPartnerLevel() throws IOException
    {
        List<String> parts = List.of("AE", "EX", "CM", "MH", "VS");
        RuleExecutionResult r = run(joined(parts, """
                Check:
                  ERROR:
                    expression: >-
                      record_count() > 0
                  INFO:
                    expression: >-
                      AE.AEFL == "Y"
                """), parts);
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
        assertEquals(List.of("ERROR " + Violation.NO_ROW + "->*", "INFO 0->1,1,1,1,1"),
                partners(r, 5));
    }
}
