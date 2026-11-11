package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.impl.databuffer.DataBufferFactory;
import net.cumba.datatable.impl.databuffer.IDataBufferNumeric;
import net.cumba.datatable.impl.view.DataTableViewBuffer;
import net.cumba.datatable.impl.view.ViewDataTable;
import net.cumba.datatable.merge.Cardinality;
import net.cumba.datatable.merge.JoinType;
import net.cumba.datatable.merge.KeyColumn;
import net.cumba.datatable.merge.MergeKind;
import net.cumba.datatable.merge.MergedTable;
import net.cumba.datatable.report.FindingMerge;
import net.cumba.datatable.report.FindingMergePart;
import net.cumba.datatable.report.PartnerRowSlab;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-feature-finding-merge-view} P2 (FMV-T6, FMV-T7): a finding of an execution on a
 * merged evaluation view names the merge it was evaluated on ({@link FindingMerge}, the engine's
 * merge signature serialised — FMV-D1) and, per record-level occurrence, the partner record of
 * every part (FMV-R4) — read where the view's row maps live, never from the reported values.
 *
 * <p>
 * Every expected partner row is the <b>record</b> of the partner (its real row), stated by hand
 * from the fixture; the fixtures keep the partner's rows in another order than the primary's, so a
 * position, the primary's row or an off-by-one all read differently.
 * </p>
 */
class MergedEvaluationFindingMergeTest
{

    private static final ObjectMapper JSON = new ObjectMapper();

    private static Rule load(String aBody)
    {
        String json = "{\"rules\":{\"X-1\":{\"Core\":{\"Id\":\"X-1\"},\"Sensitivity\":\"Record\","
                + aBody + "}}}";
        try
        {
            Rule rule = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(json))
                    .getRules().get("X-1");
            assertNotNull(rule);
            assertNull(rule.getLoadError(), "fixture must load: " + rule.getLoadError());
            return rule;
        }
        catch (Exception e)
        {
            throw new IllegalArgumentException("bad test fixture: " + json, e);
        }
    }


    /** A rule on AE joined with DM by STUDYID, USUBJID; {@code aEntryExtra}: further entry keys. */
    private static Rule aeWithDm(String aEntryExtra, String aCheck, String aOutput)
    {
        return load("\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"STUDYID\",\"USUBJID\"]"
                + aEntryExtra + "}],\"Check\":{\"expression\":\"" + aCheck + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[" + aOutput + "]}");
    }


    /** AE: subjects 01, 01, 02, 04 — the last has no DM record. */
    private static IDataTable ae()
    {
        return RealTables.of("AE").str("STUDYID", "S1", "S1", "S1", "S1")
                .str("DOMAIN", "AE", "AE", "AE", "AE").str("USUBJID", "01", "01", "02", "04")
                .lng("AESEQ", 1L, 2L, 1L, 1L).str("AESTDTC", "2013-01", "2013-02", "2013-03", "")
                .build();
    }


    /** DM in another order than AE's subjects: 03, 02, 01 — the records 0, 1, 2. */
    private static IDataTable dm()
    {
        return RealTables.of("DM").str("STUDYID", "S1", "S1", "S1").str("USUBJID", "03", "02", "01")
                .str("RFSTDTC", "2013-05-03", "2013-05-02", "2013-05-01").build();
    }


    /** {@code aBase}'s rows in reverse order: a sorted view, whose position is not its record. */
    private static IDataTable reversed(IDataTable aBase)
    {
        int n = Math.toIntExact(aBase.getRowCount());
        IDataBufferNumeric map = DataBufferFactory.get().createForRange(0, Math.max(0, n - 1L));
        map.setExpectedSize(n);
        for (int i = n - 1; i >= 0; i--)
        {
            map.addValue(i);
        }
        return new ViewDataTable(aBase, new DataTableViewBuffer(map), null);
    }


    private static RuleExecutionResult run(Rule aRule, IDataTable aPrimary, IDataTable... aOthers)
    {
        IDataTable[] all = new IDataTable[aOthers.length + 1];
        all[0] = aPrimary;
        System.arraycopy(aOthers, 0, all, 1, aOthers.length);
        RuleExecutionResult result = RuleRunnerCalls.execute(aRule, aPrimary,
                RealTables.inventoryOf(all));
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), String.valueOf(result));
        return result;
    }


    /** Each violation as {@code primary row -> partner row of every part}, in list order. */
    private static List<String> occurrences(RuleExecutionResult aResult)
    {
        ViolationPartners partners = aResult.getPartnerRows();
        assertNotNull(partners, "a record-level finding on a merge records its partner rows");
        assertEquals(aResult.getViolations().size(), partners.size(),
                "one entry per materialised violation");
        List<String> out = new ArrayList<>();
        for (int i = 0; i < partners.size(); i++)
        {
            StringBuilder sb = new StringBuilder().append(aResult.getViolations().get(i).getRow())
                    .append("->");
            for (int p = 0; p < partners.partCount(); p++)
            {
                sb.append(p == 0 ? "" : ",").append(partners.rowAt(i, p));
            }
            assertTrue(partners.isRecorded(i), "violation " + i + " is a record-level occurrence");
            out.add(sb.toString());
        }
        return out;
    }


    private static FindingMerge mergeOf(RuleExecutionResult aResult)
    {
        FindingMerge merge = aResult.getMerge();
        assertNotNull(merge, "a finding of a merge rule names its merge");
        return merge;
    }

    // ------------------------------------------------------------------ keyed (FMV-T6)


    @Test
    @DisplayName("FMV-T6: an AE + DM finding names the merge and the DM record it was paired with")
    void aKeyedFindingNamesItsMergeAndThePartnerRecord()
    {
        RuleExecutionResult result = run(aeWithDm(",\"Cardinality\":\"n:1\"",
                "DM.RFSTDTC != AESTDTC", "\"AESTDTC\",\"DM.RFSTDTC\""), ae(), dm());

        FindingMerge merge = mergeOf(result);
        assertEquals(1, merge.getStages().size(), "an unchained key is one stage");
        assertEquals(1, merge.getParts().size(), "DM is the one part");
        FindingMergePart part = merge.getParts().get(0);
        assertEquals(MergeKind.KEYED, part.getKind());
        assertEquals("DM", part.getQualifier());
        assertEquals("DM", part.getSource());
        assertEquals("DM", part.getDataset());
        assertEquals(List.of("DM"), part.getMembers());
        assertEquals(List.of(KeyColumn.of("STUDYID"), KeyColumn.of("USUBJID")), part.getKeys());
        assertEquals(JoinType.INNER, part.getJoinType(), "the loader's default join type");
        assertEquals(Cardinality.MANY_TO_ONE, part.getCardinality());
        assertTrue(part.isPartnerRecorded());
        assertFalse(part.isPrimarySupp());
        assertTrue(merge.isReplayable());

        // AE rows 0, 1 (subject 01) pair with DM record 2, AE row 2 (subject 02) with record 1;
        // AE row 3 has no DM record and the inner join drops it
        assertEquals(List.of("0->2", "1->2", "2->1"), occurrences(result));
    }


    @Test
    @DisplayName("FMV-T6: on a sorted DM partner the recorded row is the record, not the position")
    void aSortedPartnerRecordsTheRecordNotThePosition()
    {
        // the resolver hands out DM reversed: position 0 is record 2 (subject 01), 1 is record 1
        // (subject 02), 2 is record 0 — the records AE pairs with are the same as unsorted
        RuleExecutionResult result = run(
                aeWithDm("", "DM.RFSTDTC != AESTDTC", "\"AESTDTC\",\"DM.RFSTDTC\""), ae(),
                reversed(dm()));
        assertEquals(List.of("0->2", "1->2", "2->1"), occurrences(result));
    }


    @Test
    @DisplayName("a sorted primary keeps its own record and the partner's")
    void aSortedPrimaryKeepsBothRecords()
    {
        // AE reversed: its real rows come 3, 2, 1, 0; row 3 is dropped (no DM record)
        IDataTable sorted = reversed(ae());
        RuleExecutionResult result = RuleRunnerCalls.execute(
                aeWithDm("", "DM.RFSTDTC != AESTDTC", "\"AESTDTC\",\"DM.RFSTDTC\""), sorted,
                RealTables.inventoryOf(ae(), dm()));
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), String.valueOf(result));
        assertEquals(List.of("2->1", "1->2", "0->2"), occurrences(result));
    }


    @Test
    @DisplayName("a left join's record without a partner records none for the part")
    void aLeftJoinWithoutAPartnerRecordsNone()
    {
        RuleExecutionResult result = run(aeWithDm(",\"Join_Type\":\"left\"", "not DM._matched_",
                "\"AESTDTC\",\"DM.RFSTDTC\""), ae(), dm());
        assertEquals(JoinType.LEFT, mergeOf(result).getParts().get(0).getJoinType());
        assertEquals(List.of("3->" + PartnerRowSlab.NONE), occurrences(result),
                "subject 04 has no DM record: a recorded occurrence whose part supplies none");
    }


    @Test
    @DisplayName("FMV-T7: an expansion firing twice on one record gives two occurrences, each its partner")
    void anExpansionGivesTwoOccurrencesWithTheirOwnPartnerRows()
    {
        // one DM record, two AE records of the subject that differ in EVERY reported partner cell
        // (review L2: occurrences printing equal values are one finding and would prove nothing)
        IDataTable dmOne = RealTables.of("DM").str("USUBJID", "01").str("ARM", "A").build();
        IDataTable aeTwo = RealTables.of("AE").str("USUBJID", "02", "01", "01")
                .str("AETERM", "X", "RASH", "COUGH").str("AESEV", "MILD", "SEVERE", "MODERATE")
                .build();
        Rule rule = load("\"Match_Datasets\":[{\"Name\":\"AE\",\"Keys\":[\"USUBJID\"]}],"
                + "\"Check\":{\"expression\":\"not empty(AE.AETERM)\"},\"Outcome\":{"
                + "\"Message\":\"m\",\"Output_Variables\":[\"AE.AETERM\",\"AE.AESEV\"]}");
        RuleExecutionResult result = run(rule, dmOne, aeTwo);
        assertEquals(List.of("0->1", "0->2"), occurrences(result),
                "the one DM record on two merged rows, each with its own AE record");
        assertEquals(Cardinality.MANY_TO_MANY, mergeOf(result).getParts().get(0).getCardinality(),
                "an entry without a Cardinality expands n:m");
    }

    // ------------------------------------------------------------------ chained (FMV-D17)


    private static MatchDataset entry(String aJson)
    {
        try
        {
            return JSON.readValue(aJson, MatchDataset.class);
        }
        catch (java.io.IOException e)
        {
            throw new IllegalArgumentException(e);
        }
    }


    /** BW → DM by USUBJID, then TP by [DM.RPATHCD, RPHASE]: a two-stage view. */
    private static MergedEvaluation.Built chained()
    {
        IDataTable bw = RealTables.of("BW").str("USUBJID", "S1", "S2", "S3")
                .str("RPHASE", "P1", "P1", "P2").build();
        // DM in another order than BW: records 0 = S3, 1 = S1, 2 = S2
        IDataTable dmPaths = RealTables.of("DM").str("USUBJID", "S3", "S1", "S2")
                .str("RPATHCD", "A", "A", "B").build();
        // path A has TWO stages in phase P1, so S1 expands: the final table's rows are no longer
        // the base stage's rows
        IDataTable tp = RealTables.of("TP").str("RPATHCD", "B", "A", "A", "A")
                .str("TPSTGORD", "1", "1", "2", "3").str("RPHASE", "P1", "P1", "P1", "P2").build();
        Rule rule = new Rule();
        rule.setMatchDatasets(
                List.of(entry("{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"],\"Join_Type\":\"inner\"}"),
                        entry("{\"Name\":\"TP\",\"Keys\":[\"DM.RPATHCD\",\"RPHASE\"],"
                                + "\"Join_Type\":\"inner\"}")));
        MergedEvaluation.Built built = MergedEvaluation.build(rule, bw, bw,
                RealTables.inventoryOf(bw, dmPaths, tp), null, "R", "BW");
        assertNotNull(built);
        return built;
    }


    private static List<String> partnerRows(MergedEvaluation.Built aBuilt)
    {
        List<String> out = new ArrayList<>();
        int[] into = new int[aBuilt.partCount()];
        for (long r = 0; r < aBuilt.table().getRowCount(); r++)
        {
            aBuilt.partnerRows(r, into, 0);
            StringBuilder sb = new StringBuilder().append(aBuilt.table().getRealRowIndex(r))
                    .append("->");
            for (int p = 0; p < into.length; p++)
            {
                sb.append(p == 0 ? "" : ",").append(into[p]);
            }
            out.add(sb.toString());
        }
        return out;
    }


    @Test
    @DisplayName("FMV-T6 / FMV-D17: a chained key records the partner of each stage")
    void aChainedKeyRecordsEachStagesPartner()
    {
        MergedEvaluation.Built built = chained();
        FindingMerge merge = built.findingMerge();
        assertNotNull(merge);
        assertEquals(2, merge.getStages().size(), "the qualified key opens a second stage");
        assertEquals(List.of("DM", "TP"),
                merge.getParts().stream().map(FindingMergePart::getQualifier).toList());
        assertEquals(List.of(KeyColumn.sided("DM.RPATHCD", "RPATHCD"), KeyColumn.of("RPHASE")),
                merge.getStages().get(1).get(0).getKeys(),
                "the chained component keys the stage's primary column DM.RPATHCD");
        assertTrue(built.recordsPartners());
        // BW S1 (row 0) -> DM record 1, path A, phase P1 -> TP records 1 and 2 (two rows);
        // BW S2 (row 1) -> DM record 2, path B -> TP record 0; BW S3 (row 2) -> DM record 0,
        // path A, phase P2 -> TP record 3. The DM part belongs to the BASE stage: its row is read
        // there, at the row the second stage's primary part maps the evaluation row to.
        assertEquals(List.of("0->1,1", "0->1,2", "1->2,0", "2->0,3"), partnerRows(built));
    }


    @Test
    @DisplayName("FMV-T6: a finding of a chained-key rule carries both stages' partner records")
    void aChainedKeyFindingCarriesBothStagesPartners()
    {
        // the fixture of chained(), through the loader and the runner
        IDataTable bw = RealTables.of("BW").str("USUBJID", "S1", "S2", "S3")
                .str("RPHASE", "P1", "P1", "P2").build();
        IDataTable dmPaths = RealTables.of("DM").str("USUBJID", "S3", "S1", "S2")
                .str("RPATHCD", "A", "A", "B").build();
        IDataTable tp = RealTables.of("TP").str("RPATHCD", "B", "A", "A", "A")
                .str("TPSTGORD", "1", "1", "2", "3").str("RPHASE", "P1", "P1", "P1", "P2").build();
        // the key declaration by hand: the fixture helper does not spell a chained key's group
        String json = "{\"rules\":{\"X-1\":{\"Core\":{\"Id\":\"X-1\"},\"Sensitivity\":\"Record\","
                + "\"Requirements\":{\"Variables\":{\"All\":[\"USUBJID\",\"DM.RPATHCD\"],\"All_Or_None\":["
                + "[\"USUBJID\",\"DM.USUBJID\"],[\"DM.RPATHCD\",\"TP.RPATHCD\"],"
                + "[\"RPHASE\",\"TP.RPHASE\"]]}},"
                + "\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"]},"
                + "{\"Name\":\"TP\",\"Keys\":[\"DM.RPATHCD\",\"RPHASE\"]}],"
                + "\"Check\":{\"expression\":\"not empty(TP.TPSTGORD)\"},\"Outcome\":{"
                + "\"Message\":\"m\",\"Output_Variables\":[\"DM.RPATHCD\",\"TP.TPSTGORD\"]}}}}";
        Rule rule;
        try
        {
            rule = RulePackageLoader.loadFromString(json).getRules().get("X-1");
        }
        catch (java.io.IOException e)
        {
            throw new IllegalArgumentException(json, e);
        }
        assertNull(rule.getLoadError(), "fixture must load: " + rule.getLoadError());
        RuleExecutionResult result = run(rule, bw, dmPaths, tp);
        assertEquals(2, mergeOf(result).getStages().size());
        assertEquals(List.of("0->1,1", "0->1,2", "1->2,0", "2->0,3"), occurrences(result));
    }

    // ------------------------------------------------------------------ not recorded


    @Test
    @DisplayName("FMV-T6 / FMV-D16: a split (union) partner is named by its members and records no row")
    void aSplitPartnerIsNotRecorded()
    {
        IDataTable xx = RealTables.of("XX").str("USUBJID", "U1", "U2").str("XXTERM", "a", "b")
                .build();
        IDataTable lbch = RealTables.of("lbch").str("DOMAIN", "LB").str("USUBJID", "U1")
                .str("LBTESTCD", "ALT").build();
        IDataTable lbhe = RealTables.of("lbhe").str("DOMAIN", "LB").str("USUBJID", "U2")
                .str("LBTESTCD", "HGB").build();
        IDataTable dmTwo = RealTables.of("DM").str("USUBJID", "U2", "U1").str("ARM", "B", "A")
                .build();
        Rule rule = load("\"Match_Datasets\":[{\"Name\":\"LB\",\"Keys\":[\"USUBJID\"]},"
                + "{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"]}],"
                + "\"Check\":{\"expression\":\"not empty(LB.LBTESTCD)\"},\"Outcome\":{"
                + "\"Message\":\"m\",\"Output_Variables\":[\"LB.LBTESTCD\",\"DM.ARM\"]}");
        RuleExecutionResult result = run(rule, xx, lbch, lbhe, dmTwo);

        FindingMerge merge = mergeOf(result);
        FindingMergePart lb = merge.getParts().get(0);
        assertEquals("LB", lb.getQualifier());
        assertEquals("LB", lb.getDataset(), "the name the merge asked for");
        assertEquals(List.of("lbch", "lbhe"), lb.getMembers(), "every member of the union");
        assertFalse(lb.isPartnerRecorded(), "a union position is no member record (FMV-D16)");
        FindingMergePart dmPart = merge.getParts().get(1);
        assertEquals(List.of("DM"), dmPart.getMembers());
        assertTrue(dmPart.isPartnerRecorded());
        assertEquals(
                List.of("0->" + PartnerRowSlab.NONE + ",1", "1->" + PartnerRowSlab.NONE + ",0"),
                occurrences(result), "the union part holds no row, the DM part its record");
    }


    /** SUPPAE rows as USUBJID|IDVARVAL|QNAM|QVAL, keyed on AESEQ. */
    private static IDataTable suppae(String... aRows)
    {
        int n = aRows.length;
        String[][] c = new String[4][n];
        String[] studyid = new String[n];
        String[] rdomain = new String[n];
        String[] idvar = new String[n];
        for (int i = 0; i < n; i++)
        {
            String[] f = aRows[i].split("\\|", -1);
            for (int k = 0; k < 4; k++)
            {
                c[k][i] = f[k];
            }
            studyid[i] = "S1";
            rdomain[i] = "AE";
            idvar[i] = "AESEQ";
        }
        return RealTables.of("SUPPAE").str("STUDYID", studyid).str("RDOMAIN", rdomain)
                .str("USUBJID", c[0]).str("IDVAR", idvar).str("IDVARVAL", c[1]).str("QNAM", c[2])
                .str("QVAL", c[3]).build();
    }


    private static Rule plain(String aCheck, String aOutput)
    {
        return load("\"Check\":{\"expression\":\"" + aCheck + "\"},\"Outcome\":{"
                + "\"Message\":\"m\",\"Output_Variables\":[" + aOutput + "]}");
    }


    @Test
    @DisplayName("a view of supplemental qualifiers alone is the rule's merge only when the rule names one")
    void aQualifierOnlyViewIsTheRulesMergeOnlyWhenTheRuleNamesAQualifier()
    {
        IDataTable supp = suppae("01|1|AETRTEM|Y", "02|1|AETRTEM|N");
        // Supp_Merge is on by default, so BOTH rules run on the view AE + SUPPAE; only the second
        // reads a qualifier of it
        RuleExecutionResult unrelated = run(plain("AESEQ == 1", "\"AESEQ\""), ae(), supp);
        assertEquals(3, unrelated.getViolations().size());
        assertNull(unrelated.getMerge(),
                "a rule that names no qualifier was not evaluated on merged data");
        assertNull(unrelated.getPartnerRows());

        RuleExecutionResult reads = run(plain("AETRTEM == \\\"Y\\\"", "\"AETRTEM\""), ae(), supp);
        assertEquals(1, reads.getViolations().size());
        FindingMerge merge = mergeOf(reads);
        assertEquals(1, merge.getParts().size());
        FindingMergePart part = merge.getParts().get(0);
        assertEquals(MergeKind.SUPP, part.getKind());
        assertTrue(part.isPrimarySupp(), "the primary's own SUPP--");
        assertEquals(List.of("SUPPAE"), part.getMembers(), "the supplemental datasets asked for");
        assertNull(part.getKeys(), "the IG's key, none authored");
        assertFalse(part.isPartnerRecorded(), "one row per QNAM column: no partner row (FMV-R10)");
        assertNull(reads.getPartnerRows(),
                "no part of the merge is recorded, so nothing is collected");
    }


    @Test
    @DisplayName("a keyed partner's own SUPP part follows the primary's and neither records a row")
    void aPartnersSuppPartIsNotThePrimarys()
    {
        IDataTable supp = suppae("01|1|AETRTEM|Y");
        IDataTable suppdm = RealTables.of("SUPPDM").str("STUDYID", "S1").str("RDOMAIN", "DM")
                .str("USUBJID", "01").str("IDVAR", "").str("IDVARVAL", "").str("QNAM", "RACE1")
                .str("QVAL", "ASIAN").build();
        RuleExecutionResult result = run(
                aeWithDm("", "DM.RFSTDTC != AESTDTC", "\"AESTDTC\",\"DM.RFSTDTC\""), ae(), dm(),
                supp, suppdm);
        List<FindingMergePart> parts = mergeOf(result).getParts();
        assertEquals(List.of("KEYED DM false", "SUPP AE true", "SUPP DM false"), parts.stream()
                .map(p -> p.getKind() + " " + p.getQualifier() + " " + p.isPrimarySupp()).toList(),
                "column order: the keyed part, the primary's SUPP, the partner's SUPP");
        assertEquals(List.of("SUPPDM"), parts.get(2).getMembers());
        assertEquals(List.of("0->2,-1,-1", "1->2,-1,-1", "2->1,-1,-1"), occurrences(result));
    }


    @Test
    @DisplayName("a partner the rule filters before the match makes the merge non-replayable")
    void aFilteredPartnerIsNotReplayable()
    {
        RuleExecutionResult result = run(aeWithDm(",\"Filter\":\"RFSTDTC != \\\"2013-05-02\\\"\"",
                "DM.RFSTDTC != AESTDTC", "\"AESTDTC\",\"DM.RFSTDTC\""), ae(), dm());
        assertFalse(mergeOf(result).isReplayable(), "a Filter needs the engine (FMV-G3)");
        assertEquals(List.of("0->2", "1->2"), occurrences(result),
                "the partner rows are still the records the filtered merge paired");
    }

    // ------------------------------------------------------------------ Child, RELREC


    @Test
    @DisplayName("a Child merge names the parent domain's part and the parent record")
    void aChildMergeRecordsTheParentRecord()
    {
        IDataTable supp = suppae("02|1|AESOSP|x", "01|2|AESOSP|y");
        Rule rule = load("\"Requirements\":{\"Variables\":{\"All\":[\"USUBJID\",\"IDVAR\","
                + "\"IDVARVAL\"]}},\"Match_Datasets\":[{\"Name\":\"AE\",\"Child\":true,"
                + "\"Keys\":[\"USUBJID\",\"IDVAR\",\"IDVARVAL\"]}],"
                + "\"Check\":{\"expression\":\"QNAM == \\\"AESOSP\\\" and AE._matched_\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"QNAM\",\"AE.AESTDTC\"]}");
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, supp,
                RealTables.inventoryOf(supp, ae()));
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), String.valueOf(result));
        FindingMergePart part = mergeOf(result).getParts().get(0);
        assertEquals(MergeKind.CHILD, part.getKind());
        assertEquals("AE", part.getQualifier());
        assertEquals(List.of("AE"), part.getMembers());
        assertEquals(List.of("USUBJID"), part.getSubjectKeys());
        assertTrue(part.isPartnerRecorded());
        // SUPPAE row 0 points at AE 02/1 (record 2), row 1 at AE 01/2 (record 1)
        assertEquals(List.of("0->2", "1->1"), occurrences(result));
    }


    @Test
    @DisplayName("a RELREC merge names each related domain; the entry's own flag part records nothing")
    void aRelrecMergeRecordsEachRelatedRecord()
    {
        IDataTable aeTwo = RealTables.of("AE").str("STUDYID", "S1", "S1").str("DOMAIN", "AE", "AE")
                .str("USUBJID", "01", "01").lng("AESEQ", 1L, 2L).str("AETERM", "HEADACHE", "RASH")
                .build();
        IDataTable cm = RealTables.of("CM").str("STUDYID", "S1", "S1", "S1")
                .str("DOMAIN", "CM", "CM", "CM").str("USUBJID", "01", "01", "01")
                .lng("CMSEQ", 1L, 2L, 3L).str("CMTRT", "ASPIRIN", "IBUPROFEN", "OMEPRAZOLE")
                .build();
        IDataTable relrec = RealTables.of("RELREC").str("STUDYID", "S1", "S1", "S1")
                .str("RDOMAIN", "AE", "CM", "CM").str("USUBJID", "01", "01", "01")
                .str("IDVAR", "AESEQ", "CMSEQ", "CMSEQ").str("IDVARVAL", "2", "3", "1")
                .str("RELID", "R1", "R1", "R1").build();
        Rule rule = load("\"Requirements\":{\"Variables\":{\"All\":[\"AETERM\"]}},"
                + "\"Match_Datasets\":[{\"Name\":\"RELREC\"}],"
                + "\"Check\":{\"expression\":\"not empty(CM.CMTRT)\"},\"Outcome\":{"
                + "\"Message\":\"m\",\"Output_Variables\":[\"AETERM\",\"CM.CMTRT\"]}");
        RuleExecutionResult result = run(rule, aeTwo, cm, relrec);
        List<FindingMergePart> parts = mergeOf(result).getParts();
        assertEquals(List.of("RELREC CM true", "RELREC RELREC false"),
                parts.stream().map(
                        p -> p.getKind() + " " + p.getQualifier() + " " + p.isPartnerRecorded())
                        .toList(),
                "the related domain, then the entry's own _matched_ flag part");
        assertEquals("RELREC", parts.get(0).getDataset(), "the RELREC dataset the merge read");
        // AE seq 2 (record 1) is related to CM seq 3 (record 2) and CM seq 1 (record 0)
        assertEquals(List.of("1->0,-1", "1->2,-1"), occurrences(result).stream().sorted().toList());
    }

    // ------------------------------------------------------------------ what is not record-level


    @Test
    @DisplayName("FMV-D5: a dataset verdict of a merge rule carries the merge and no partner row")
    void aDatasetVerdictCarriesTheMergeOnly()
    {
        Rule rule = load("\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"STUDYID\","
                + "\"USUBJID\"]}],\"Check\":{\"expression\":\"DM.RFSTDTC != AESTDTC\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"AESTDTC\"]}");
        rule.setSensitivity(net.cumba.corej.core.model.Sensitivity.DATASET);
        RuleExecutionResult result = run(rule, ae(), dm());
        assertEquals(1, result.getViolations().size(), "one finding for the dataset");
        assertNotNull(result.getMerge(), "the rule ran on the merged view");
        assertNull(result.getPartnerRows(), "a dataset verdict names no partner record");
    }


    @Test
    @DisplayName("a rule on a dataset that merges nothing carries neither")
    void anExecutionWithoutAMergeCarriesNothing()
    {
        RuleExecutionResult result = run(plain("AESEQ == 1", "\"AESEQ\""), ae());
        assertEquals(3, result.getViolations().size());
        assertNull(result.getMerge());
        assertNull(result.getPartnerRows());
    }

    // ------------------------------------------------------------------ the replay


    /** Every cell of a table, row by row, as text — the view as a reader sees it. */
    private static List<String> cells(IDataTable aTable)
    {
        List<String> out = new ArrayList<>();
        StringBuilder header = new StringBuilder();
        for (int c = 0; c < aTable.getColumnCount(); c++)
        {
            header.append(c == 0 ? "" : "|").append(aTable.getMetaData().getColumn(c).getName());
        }
        out.add(header.toString());
        for (long r = 0; r < aTable.getRowCount(); r++)
        {
            StringBuilder row = new StringBuilder();
            for (int c = 0; c < aTable.getColumnCount(); c++)
            {
                row.append(c == 0 ? "" : "|").append(aTable.getDataValue(r, c).getValueAsString());
            }
            out.add(row.toString());
        }
        return out;
    }


    private static void assertReplays(MergedEvaluation.@Nullable Built aBuilt, IDataTable aPrimary,
            IDataTable... aMembers)
    {
        assertNotNull(aBuilt);
        FindingMerge merge = aBuilt.findingMerge();
        assertNotNull(merge);
        // the JSON form is what a report carries: replay what a reader gets back
        FindingMerge read;
        try
        {
            read = JSON.readValue(JSON.writeValueAsString(merge), FindingMerge.class);
        }
        catch (java.io.IOException e)
        {
            throw new IllegalStateException(e);
        }
        assertEquals(merge, read, "the descriptor survives its JSON form");
        // a resolver over the library's members by name, as a manager has: the descriptor names
        // every dataset the merge asks for
        List<MergedTable> stages = read.replay(aPrimary, name ->
        {
            for (IDataTable member : aMembers)
            {
                if (String.valueOf(member.getMetaData().getName()).equalsIgnoreCase(name))
                {
                    return member;
                }
            }
            return null;
        });
        MergedTable replayed = stages.get(stages.size() - 1);
        assertEquals(cells(aBuilt.view()), cells(replayed),
                "the replay without the engine shows the engine's merged view");
    }


    @Test
    @DisplayName("FMV-D1: the recorded merge replays the engine's view without the engine")
    void theRecordedMergeReplaysTheEnginesView()
    {
        IDataTable ae = ae();
        IDataTable dm = dm();
        IDataTable supp = suppae("01|1|AETRTEM|Y", "02|1|AETRTEM|N");
        IDataTable suppdm = RealTables.of("SUPPDM").str("STUDYID", "S1").str("RDOMAIN", "DM")
                .str("USUBJID", "01").str("IDVAR", "").str("IDVARVAL", "").str("QNAM", "RACE1")
                .str("QVAL", "ASIAN").build();
        Rule keyed = aeWithDm(",\"Join_Type\":\"left\"", "DM.RFSTDTC != AESTDTC", "\"AESTDTC\"");
        assertReplays(MergedEvaluation.build(keyed, ae, ae,
                RealTables.inventoryOf(ae, dm, supp, suppdm), null, "X-1", "AE"), ae, dm, supp,
                suppdm);

        MergedEvaluation.Built chained = chained();
        IDataTable bw = chained.view().primary();
        while (bw instanceof MergedTable stage)
        {
            bw = stage.primary();
        }
        assertReplays(chained, bw,
                RealTables.of("DM").str("USUBJID", "S3", "S1", "S2").str("RPATHCD", "A", "A", "B")
                        .build(),
                RealTables.of("TP").str("RPATHCD", "B", "A", "A", "A")
                        .str("TPSTGORD", "1", "1", "2", "3").str("RPHASE", "P1", "P1", "P1", "P2")
                        .build());
    }


    @Test
    @DisplayName("FMV-D1: a Child and a RELREC merge replay the engine's view too")
    void theChildAndRelrecMergesReplay()
    {
        IDataTable ae = ae();
        IDataTable supp = suppae("02|1|AESOSP|x", "01|2|AESOSP|y", "09|7|AESOSP|z");
        Rule child = load("\"Requirements\":{\"Variables\":{\"All\":[\"USUBJID\",\"IDVAR\","
                + "\"IDVARVAL\"]}},\"Match_Datasets\":[{\"Name\":\"AE\",\"Child\":true,"
                + "\"Keys\":[\"USUBJID\",\"IDVAR\",\"IDVARVAL\"],\"Join_Type\":\"left\"}],"
                + "\"Check\":{\"expression\":\"QNAM == \\\"AESOSP\\\"\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"QNAM\"]}");
        assertReplays(MergedEvaluation.build(child, supp, supp, RealTables.inventoryOf(supp, ae),
                null, "X-1", "SUPPAE"), supp, ae);

        IDataTable aeTwo = RealTables.of("AE").str("STUDYID", "S1", "S1").str("DOMAIN", "AE", "AE")
                .str("USUBJID", "01", "01").lng("AESEQ", 1L, 2L).str("AETERM", "HEADACHE", "RASH")
                .build();
        IDataTable cm = RealTables.of("CM").str("STUDYID", "S1", "S1", "S1")
                .str("DOMAIN", "CM", "CM", "CM").str("USUBJID", "01", "01", "01")
                .lng("CMSEQ", 1L, 2L, 3L).str("CMTRT", "ASPIRIN", "IBUPROFEN", "OMEPRAZOLE")
                .build();
        IDataTable relrec = RealTables.of("RELREC").str("STUDYID", "S1", "S1", "S1")
                .str("RDOMAIN", "AE", "CM", "CM").str("USUBJID", "01", "01", "01")
                .str("IDVAR", "AESEQ", "CMSEQ", "CMSEQ").str("IDVARVAL", "2", "3", "1")
                .str("RELID", "R1", "R1", "R1").build();
        Rule related = load("\"Requirements\":{\"Variables\":{\"All\":[\"AETERM\"]}},"
                + "\"Match_Datasets\":[{\"Name\":\"RELREC\"}],"
                + "\"Check\":{\"expression\":\"not empty(CM.CMTRT)\"},\"Outcome\":{"
                + "\"Message\":\"m\",\"Output_Variables\":[\"AETERM\",\"CM.CMTRT\"]}");
        assertReplays(
                MergedEvaluation.build(related, aeTwo, aeTwo,
                        RealTables.inventoryOf(aeTwo, cm, relrec), null, "X-1", "AE"),
                aeTwo, cm, relrec);
    }
}
