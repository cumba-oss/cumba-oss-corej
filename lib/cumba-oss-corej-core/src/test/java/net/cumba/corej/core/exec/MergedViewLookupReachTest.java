package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.merge.MergeKind;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 W6 (NC-METHOD / LOGIC): {@link MergedViewLookup}'s reads that only a joined provider-level
 * metadata read and the row-shift plant reach — the joined part names its SOURCE dataset to the
 * Define provider, and a planted shift reads the record one merged row on, exactly.
 */
class MergedViewLookupReachTest
{

    @AfterEach
    void hooksOff()
    {
        MergedEvaluation.plantForTests(null);
    }


    /**
     * A qualified {@code DEFINE}-level accessor reads the JOINED dataset's declaration: the part
     * names its source ({@code getDatasetName}) and the Define answers that dataset's variable.
     */
    @Test
    void aJoinedDefineLevelReadAsksTheDefineForThePartnersDataset()
    {
        IDataTable ae = ae();
        StubMetadataProvider define = new StubMetadataProvider().variable("DM",
                Map.of("name", "AGE", "label", "Age in Years"));
        RuleExecutionResult on = RuleRunnerCalls.execute(
                keyedRule("var_label(\\\"DM.AGE\\\", \\\"DEFINE\\\") == \\\"Age in Years\\\""), ae,
                resolver(ae, dm()), "AE", null, null, define);
        assertEquals(RuleExecutionStatus.EXECUTED, on.getStatus(), on.getStatusMessage());
        assertEquals(List.of(Violation.NO_ROW), rows(on),
                "DM's label is read: the row-free verdict is one dataset-level finding");
        RuleExecutionResult other = RuleRunnerCalls.execute(
                keyedRule("var_label(\\\"DM.AGE\\\", \\\"DEFINE\\\") == \\\"Age in Years\\\""), ae,
                resolver(ae, dm()), "AE", null, null, new StubMetadataProvider().variable("AE",
                        Map.of("name", "AGE", "label", "Age in Years")));
        assertEquals(List.of(), rows(other), "the primary's declaration is not the partner's");
    }


    /**
     * The keyed plant reads each record one merged row on: {@code DM.AGE > 60} over AE 01/1, 01/2,
     * 02/1 joined to DM (01: 54, 02: 61) fires on the third record unplanted and on the second
     * planted — the shifted reader still answers the supplied cells, never their type default.
     */
    @Test
    void thePlantedShiftReadsTheNextMergedRowsSuppliedValue()
    {
        IDataTable ae = ae();
        DatasetResolver r = resolver(ae, dm());
        Rule rule = keyedRule("DM.AGE > 60");
        assertEquals(List.of(2L), rows(RuleRunnerCalls.execute(rule, ae, r)));
        MergedEvaluation.plantForTests(MergeKind.KEYED);
        assertEquals(List.of(1L), rows(RuleRunnerCalls.execute(rule, ae, r)));
        assertEquals(List.of(0L, 2L),
                rows(RuleRunnerCalls.execute(keyedRule("DM.AGE == 54"), ae, r)));
    }


    /**
     * The plant reaches the joined-column READER too ({@code columnReader}, the one a grouped read
     * of a qualified member goes through): {@code record_count(group=[DM.AGE])} groups AGE 54, 54,
     * 61 unplanted and 54, 61, 54 planted — the shifted reader still answers the supplied cells.
     */
    @Test
    void thePlantedShiftReachesTheGroupedJoinedColumnReader()
    {
        IDataTable ae = ae();
        DatasetResolver r = resolver(ae, dm());
        Rule rule = keyedRule("record_count(group=[DM.AGE]) > 1");
        assertEquals(List.of(0L, 1L), rows(RuleRunnerCalls.execute(rule, ae, r)));
        MergedEvaluation.plantForTests(MergeKind.KEYED);
        assertEquals(List.of(0L, 2L), rows(RuleRunnerCalls.execute(rule, ae, r)));
    }


    /**
     * CJ-2 W7 (IDX): the partner's FIRST column (index 0 of the source table) is judged like any
     * other — an all-blank one is blank — and a column the partner lacks reads the absent default
     * through {@code lookupValue}, never the flagged-column error (only a code below -1 is
     * flagged).
     */
    @Test
    void thePartnersFirstColumnIsJudgedAndAnAbsentColumnLooksUpTheAbsentDefault()
    {
        IDataTable lb = RealTables.of("LB").str("USUBJID", "P1", "P2").build();
        IDataTable dm = RealTables.of("DM").str("ARM", "", "").str("USUBJID", "P1", "P3")
                .str("SEX", "F", "M").build();
        MatchDataset md = new MatchDataset();
        md.setName("DM");
        md.setKeys(List.of("USUBJID"));
        md.setJoinType("left");
        MergedEvaluation.Built built = ExecCalls.expand(lb, List.of(md),
                name -> "DM".equals(name) ? dm : null, "R");
        assertNotNull(built);
        JoinLookup lookup = built.lookups().get("DM");
        assertNotNull(lookup);
        assertTrue(lookup.sourceColumnIsBlank("ARM"), "the all-blank column 0 of the partner");
        assertFalse(lookup.sourceColumnIsBlank("SEX"));
        assertEquals("", lookup.lookupValue(lb, 0, "NOPE", false).getValueAsString(),
                "a column DM lacks: the absent default");
        assertEquals("F", lookup.lookupValue(lb, 0, "SEX", false).getValueAsString(),
                "control: a matched cell");
    }

    // ------------------------------------------------------------------ fixtures


    private static IDataTable ae()
    {
        return RealTableFixture.of("AE").str("STUDYID", "S1", "S1", "S1")
                .str("DOMAIN", "AE", "AE", "AE").str("USUBJID", "01", "01", "02")
                .lng("AESEQ", 1L, 2L, 1L).str("AETERM", "A", "B", "C").build();
    }


    private static IDataTable dm()
    {
        return RealTableFixture.of("DM").str("STUDYID", "S1", "S1").str("USUBJID", "01", "02")
                .lng("AGE", 54L, 61L).build();
    }


    private static Rule keyedRule(String check)
    {
        String json = "{\"rules\":{\"X-1\":{\"Core\":{\"Id\":\"X-1\"},\"Sensitivity\":\"Record\","
                + "\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"STUDYID\",\"USUBJID\"],"
                + "\"Join_Type\":\"left\"}],\"Check\":{\"expression\":\"" + check + "\"},"
                + "\"Outcome\":{\"Message\":\"m\"}}}}";
        try
        {
            Rule rule = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(json))
                    .getRules().get("X-1");
            assertNull(rule.getLoadError(), "fixture must load: " + rule.getLoadError());
            return rule;
        }
        catch (Exception e)
        {
            throw new IllegalArgumentException(json, e);
        }
    }


    private static DatasetResolver resolver(IDataTable... tables)
    {
        return new DatasetResolver.WithInventory()
        {

            @Override
            public @Nullable IDataTable resolve(String name)
            {
                for (IDataTable t : tables)
                {
                    if (t.getMetaData().getName().equalsIgnoreCase(name))
                    {
                        return t;
                    }
                }
                return null;
            }


            @Override
            public java.util.Set<String> availableDatasets()
            {
                java.util.Set<String> out = new java.util.LinkedHashSet<>();
                for (IDataTable t : tables)
                {
                    out.add(t.getMetaData().getName());
                }
                return out;
            }
        };
    }


    private static List<Long> rows(RuleExecutionResult result)
    {
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        return result.getViolations().stream().map(Violation::getRow).toList();
    }
}
