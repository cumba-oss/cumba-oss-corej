package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-corej-engine-sdtm-increment-gaps} G-401 (ENG-D27, owner 2026-11-03 <i>"agreed extend
 * within to support multiple values"</i>): {@code has_next_corresponding_record}'s {@code within=}
 * takes one column or a list, and the list is ONE composite partition key — SDTMIG 3.4 CP: CPTPTNUM
 * ascends with CPELTM within USUBJID + VISITNUM + CPTPTREF. A member absent from the dataset drops
 * out of the key (EC-44, generalised); the function's {@code GroupKeyPolicy} applies to the
 * composite (default: any missing member drops the row from every group); with
 * {@code keep_missings=true} each member keeps its marker and distinct markers form distinct groups
 * (value-semantics D11 grouping half, GMK §4 point 4).
 *
 * <p>
 * The fixture: one subject, two visits, the order key ascending across both. Each visit's rows
 * correspond (row 1's A is row 2's B, row 3's A is row 4's B); row 2's A does not match row 3's B,
 * so only a partition that chains the two visits fires on row 2. The missing-member fixtures break
 * visit 2's own chain (row 4's B is {@code t}), so row 3 fires exactly when rows 3 and 4 share a
 * group.
 * </p>
 */
class NextCorrespondingRecordCompositeWithinTest
{

    private static final String COMPOSITE = "not has_next_corresponding_record(A, B, by=ORD,"
            + " within=[USUBJID, VISITNUM])";

    private static IDataTable twoVisits(Double aVisit3, Double aVisit4, String aB4)
    {
        return RealTables.of("CP").str("USUBJID", "S1", "S1", "S1", "S1")
                .dbl("VISITNUM", 1.0, 1.0, aVisit3, aVisit4).lng("ORD", 1L, 2L, 3L, 4L)
                .str("A", "p", "q", "s", "-").str("B", "-", "p", "z", aB4).build();
    }


    private static IDataTable twoVisits()
    {
        return twoVisits(2.0, 2.0, "s");
    }


    private static Rule load(String aCheck) throws Exception
    {
        String pkg = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"G401\"},\"Sensitivity\":\"Record\","
                + "\"Check\":{\"expression\":\"" + aCheck.replace("\"", "\\\"") + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        Rule rule = RulePackageLoader.loadFromString(pkg).getRules().get("x");
        assertNotNull(rule);
        return rule;
    }


    private static List<Long> firing(String aCheck, IDataTable aTable) throws Exception
    {
        Rule rule = load(aCheck);
        assertNull(rule.getLoadError(), aCheck + ": " + rule.getLoadError());
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, aTable);
        assertTrue(!result.isSkipped() && !result.isError(), result.toString());
        List<Long> rows = new ArrayList<>();
        result.getViolations().forEach(v -> rows.add(v.getRowNumber()));
        return rows;
    }


    @Test
    void aCompositeWithinPartitionsByEveryMemberNotByTheFirstOnly() throws Exception
    {
        IDataTable cp = twoVisits();
        // within=USUBJID chains visit 1's last row to visit 2's first: row 2 fires
        assertEquals(List.of(2L),
                firing("not has_next_corresponding_record(A, B, by=ORD," + " within=USUBJID)", cp));
        // the composite key ends each visit's chain at its own last row: nothing fires
        assertEquals(List.of(), firing(COMPOSITE, cp));
        // a one-element list is the single column
        assertEquals(List.of(2L), firing(
                "not has_next_corresponding_record(A, B, by=ORD," + " within=[USUBJID])", cp));
        // the CP authoring form (three members, relation=) loads and partitions too
        assertEquals(List.of(), firing("not has_next_corresponding_record(A, B, by=ORD,"
                + " relation=\"==\", within=[USUBJID, VISITNUM, USUBJID])", cp));
    }


    @Test
    void aMemberAbsentFromTheDatasetDropsOutOfTheKey() throws Exception
    {
        IDataTable cp = twoVisits();
        assertEquals(firing(COMPOSITE, cp), firing("not has_next_corresponding_record(A, B,"
                + " by=ORD, within=[USUBJID, VISITNUM, CPTPTREF])", cp));
        // every member absent: one group over the whole dataset, as a single absent within=
        assertEquals(List.of(2L), firing(
                "not has_next_corresponding_record(A, B, by=ORD," + " within=[NOPE, CPTPTREF])",
                cp));
    }


    @Test
    void aMissingMemberFollowsTheFunctionsPolicy() throws Exception
    {
        // visit 2's rows carry the same missing marker: by default (DROP_MISSING_KEYS) a missing
        // member drops the row from every group, so row 3 is never compared
        IDataTable sameMarker = twoVisits(MissingValue.MIS_A.asDouble(),
                MissingValue.MIS_A.asDouble(), "t");
        assertEquals(List.of(), firing(COMPOSITE, sameMarker));
        // keep_missings=true: the marker is a key value — rows 3 and 4 form one group, row 3 fires
        assertEquals(List.of(3L), firing("not has_next_corresponding_record(A, B, by=ORD,"
                + " within=[USUBJID, VISITNUM], keep_missings=true)", sameMarker));
    }


    @Test
    void distinctMarkersFormDistinctGroupsUnderKeepMissings() throws Exception
    {
        // review L5: MIS_A and MIS_B are different key values — rows 3 and 4 are two groups of
        // one, so nothing has a next record to compare with
        IDataTable distinct = twoVisits(MissingValue.MIS_A.asDouble(),
                MissingValue.MIS_B.asDouble(), "t");
        assertEquals(List.of(), firing("not has_next_corresponding_record(A, B, by=ORD,"
                + " within=[USUBJID, VISITNUM], keep_missings=true)", distinct));
    }


    @Test
    void theSiblingsKeepTheirOneColumnWithin() throws Exception
    {
        for (String check : List.of(
                "present_on_multiple_rows_within(A, within=[USUBJID, VISITNUM])",
                "not is_sorted_by(ORD, by=[asc(A)], within=[USUBJID, VISITNUM])",
                "not has_next_corresponding_record(A, B, by=ORD, within=[])"))
        {
            assertNotNull(load(check).getLoadError(), check + " must not load");
        }
    }
}
