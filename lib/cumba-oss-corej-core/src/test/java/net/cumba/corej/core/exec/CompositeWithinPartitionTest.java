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
 * {@code PLAN-engine-corpus-unowned-gaps} UG-1 (UG-Q1 (a), owner 2026-11-04 <i>"build it
 * agreed"</i>; UG-D1 = ENG-D27 / G-401): the partition slots of {@code is_sorted_by}
 * ({@code within=}), {@code present_on_multiple_rows_within} ({@code within=}) and
 * {@code empty_within_except_last_row} (the positional {@code group}) take one column or a list,
 * and the list is ONE composite partition key, as {@code has_next_corresponding_record}'s
 * {@code within=} since G-401 ({@link NextCorrespondingRecordCompositeWithinTest}). A member absent
 * from the dataset drops out of the key (EC-44; all absent = one group); the operator's own
 * {@code GroupKeyPolicy} applies to the composite — {@code is_sorted_by} keeps
 * {@code FOLD_BLANK_KEYS} (each blank kind its own bucket), the other two
 * {@code DROP_MISSING_KEYS}; with {@code keep_missings=true} distinct markers are distinct keys; an
 * empty list is a load error on every path.
 *
 * <p>
 * Every fixture is one subject over two visits, built so that the one-column partition
 * ({@code USUBJID}) and the composite ({@code [USUBJID, VISITNUM]}) answer differently — a
 * composite collapsed to its first member fails each {@code ...ByEveryMember} case.
 * </p>
 */
class CompositeWithinPartitionTest
{

    /** SEQ ascends within each visit, not across the subject. */
    private static IDataTable sortedPerVisit(Double aVisit3, Double aVisit4, long aSeq3, long aSeq4)
    {
        return RealTables.of("SE").str("USUBJID", "S1", "S1", "S1", "S1")
                .dbl("VISITNUM", 1.0, 1.0, aVisit3, aVisit4).lng("ORD", 1L, 2L, 3L, 4L)
                .lng("SEQ", 1L, 2L, aSeq3, aSeq4).build();
    }


    /** A repeats across the visits ("x" on rows 1 and 3), never within one. */
    private static IDataTable repeatsAcrossVisits(Double aVisit3, Double aVisit4, String aA3,
            String aA4)
    {
        return RealTables.of("AE").str("USUBJID", "S1", "S1", "S1", "S1")
                .dbl("VISITNUM", 1.0, 1.0, aVisit3, aVisit4).str("A", "x", "y", aA3, aA4).build();
    }


    /** A is empty on row 2: the subject's non-last row, but visit 1's last. */
    private static IDataTable emptyAtVisitEnd(Double aVisit3, Double aVisit4, String aA3)
    {
        return RealTables.of("AE").str("USUBJID", "S1", "S1", "S1", "S1")
                .dbl("VISITNUM", 1.0, 1.0, aVisit3, aVisit4).lng("ORD", 1L, 2L, 3L, 4L)
                .str("A", "v", "", aA3, "v").build();
    }


    private static Rule load(String aCheck) throws Exception
    {
        String pkg = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"UG1\"},\"Sensitivity\":\"Record\","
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
        assertTrue(!result.isSkipped() && !result.isError(), aCheck + ": " + result);
        List<Long> rows = new ArrayList<>();
        result.getViolations().forEach(v -> rows.add(v.getRowNumber()));
        return rows;
    }


    private static String sorted(String aWithin)
    {
        return "not is_sorted_by(SEQ, by=[asc(ORD)], within=" + aWithin + ")";
    }


    private static String multiple(String aWithin)
    {
        return "present_on_multiple_rows_within(A, within=" + aWithin + ")";
    }


    private static String empty(String aGroup)
    {
        return "empty_within_except_last_row(A, " + aGroup + ", by=ORD)";
    }

    // --- is_sorted_by ---------------------------------------------------------------------------


    @Test
    void isSortedByPartitionsByEveryMember() throws Exception
    {
        IDataTable se = sortedPerVisit(2.0, 2.0, 1L, 2L);
        // the one-column regression shape of the nine shipped rules: the subject is one group
        assertEquals(List.of(1L, 2L, 3L, 4L), firing(sorted("USUBJID"), se));
        assertEquals(List.of(1L, 2L, 3L, 4L), firing(sorted("[USUBJID]"), se));
        // the composite: each visit ascends on its own
        assertEquals(List.of(), firing(sorted("[USUBJID, VISITNUM]"), se));
        // within= stays optional: absent, the whole table is one group
        assertEquals(List.of(1L, 2L, 3L, 4L), firing("not is_sorted_by(SEQ, by=[asc(ORD)])", se));
    }


    @Test
    void isSortedByDropsAnAbsentMember() throws Exception
    {
        IDataTable se = sortedPerVisit(2.0, 2.0, 1L, 2L);
        assertEquals(List.of(), firing(sorted("[USUBJID, VISITNUM, SEGRPID]"), se));
        assertEquals(List.of(1L, 2L, 3L, 4L), firing(sorted("[NOPE, SEGRPID]"), se));
    }


    @Test
    void isSortedByFoldsEachBlankKindIntoItsOwnBucketPerComponent() throws Exception
    {
        // rows 3 and 4 descend; their VISITNUM is a missing marker
        double a = MissingValue.MIS_A.asDouble();
        double b = MissingValue.MIS_B.asDouble();
        // FOLD_BLANK_KEYS (the shipped default): one marker is one bucket, rows 3 and 4 compared
        assertEquals(List.of(3L, 4L),
                firing(sorted("[USUBJID, VISITNUM]"), sortedPerVisit(a, a, 2L, 1L)));
        // distinct markers are distinct buckets: two groups of one
        assertEquals(List.of(),
                firing(sorted("[USUBJID, VISITNUM]"), sortedPerVisit(a, b, 2L, 1L)));
        // keep_missings=false: a missing member drops the row from every group
        assertEquals(List.of(),
                firing("not is_sorted_by(SEQ, by=[asc(ORD)],"
                        + " within=[USUBJID, VISITNUM], keep_missings=false)",
                        sortedPerVisit(a, a, 2L, 1L)));
    }

    // --- present_on_multiple_rows_within --------------------------------------------------------


    @Test
    void presentOnMultipleRowsWithinPartitionsByEveryMember() throws Exception
    {
        IDataTable ae = repeatsAcrossVisits(2.0, 2.0, "x", "z");
        assertEquals(List.of(1L, 3L), firing(multiple("USUBJID"), ae));
        assertEquals(List.of(1L, 3L), firing(multiple("[USUBJID]"), ae));
        assertEquals(List.of(), firing(multiple("[USUBJID, VISITNUM]"), ae));
        // the not_… surface reads the same composite key
        assertEquals(List.of(2L, 4L),
                firing("not present_on_multiple_rows_within(A, within=[USUBJID])", ae));
        assertEquals(List.of(1L, 2L, 3L, 4L),
                firing("not present_on_multiple_rows_within(A, within=[USUBJID, VISITNUM])", ae));
    }


    @Test
    void presentOnMultipleRowsWithinDropsAnAbsentMember() throws Exception
    {
        IDataTable ae = repeatsAcrossVisits(2.0, 2.0, "x", "z");
        assertEquals(List.of(), firing(multiple("[USUBJID, VISITNUM, AEGRPID]"), ae));
        // every member absent: the key falls back to A alone
        assertEquals(List.of(1L, 3L), firing(multiple("[NOPE, AEGRPID]"), ae));
    }


    @Test
    void presentOnMultipleRowsWithinFollowsItsPolicyOnAMissingMember() throws Exception
    {
        double a = MissingValue.MIS_A.asDouble();
        double b = MissingValue.MIS_B.asDouble();
        // rows 3 and 4 share A = "q"; their VISITNUM is a missing marker
        IDataTable same = repeatsAcrossVisits(a, a, "q", "q");
        // DROP_MISSING_KEYS (the default): a missing member drops the row from every group
        assertEquals(List.of(), firing(multiple("[USUBJID, VISITNUM]"), same));
        assertEquals(List.of(3L, 4L), firing(
                "present_on_multiple_rows_within(A, within=[USUBJID, VISITNUM], keep_missings=true)",
                same));
        assertEquals(List.of(), firing(
                "present_on_multiple_rows_within(A, within=[USUBJID, VISITNUM], keep_missings=true)",
                repeatsAcrossVisits(a, b, "q", "q")));
    }

    // --- empty_within_except_last_row -----------------------------------------------------------


    @Test
    void emptyWithinExceptLastRowPartitionsByEveryMember() throws Exception
    {
        IDataTable ae = emptyAtVisitEnd(2.0, 2.0, "v");
        // the subject is one group: row 2 is empty and not its last
        assertEquals(List.of(2L), firing(empty("USUBJID"), ae));
        assertEquals(List.of(2L), firing(empty("[USUBJID]"), ae));
        // the composite: row 2 is visit 1's last row
        assertEquals(List.of(), firing(empty("[USUBJID, VISITNUM]"), ae));
    }


    @Test
    void emptyWithinExceptLastRowDropsAnAbsentMember() throws Exception
    {
        IDataTable ae = emptyAtVisitEnd(2.0, 2.0, "v");
        assertEquals(List.of(), firing(empty("[USUBJID, VISITNUM, AEGRPID]"), ae));
        assertEquals(List.of(2L), firing(empty("[NOPE, AEGRPID]"), ae));
    }


    @Test
    void emptyWithinExceptLastRowFollowsItsPolicyOnAMissingMember() throws Exception
    {
        double a = MissingValue.MIS_A.asDouble();
        double b = MissingValue.MIS_B.asDouble();
        // row 3 empty and visit 2's first; VISITNUM a missing marker on rows 3 and 4
        IDataTable same = emptyAtVisitEnd(a, a, "");
        assertEquals(List.of(), firing(empty("[USUBJID, VISITNUM]"), same));
        assertEquals(List.of(3L), firing(
                "empty_within_except_last_row(A, [USUBJID, VISITNUM], by=ORD, keep_missings=true)",
                same));
        assertEquals(List.of(), firing(
                "empty_within_except_last_row(A, [USUBJID, VISITNUM], by=ORD, keep_missings=true)",
                emptyAtVisitEnd(a, b, "")));
    }

    // --- load errors ----------------------------------------------------------------------------


    @Test
    void anEmptyListIsALoadErrorOnEveryPartitionSlot() throws Exception
    {
        for (String check : List.of(sorted("[]"), multiple("[]"), empty("[]"),
                "not present_on_multiple_rows_within(A, within=[])",
                "not has_next_corresponding_record(A, B, by=ORD, within=[])"))
        {
            Rule rule = load(check);
            assertNotNull(rule.getLoadError(), check + " must not load");
            assertTrue(rule.getLoadError().contains("at least one"), rule.getLoadError());
        }
    }


    @Test
    void aListLoadsInlineOnEveryPartitionSlot() throws Exception
    {
        for (String check : List.of(sorted("[USUBJID, VISITNUM]"), multiple("[USUBJID, VISITNUM]"),
                empty("[USUBJID, VISITNUM]")))
        {
            assertNull(load(check).getLoadError(), check);
        }
    }
}
