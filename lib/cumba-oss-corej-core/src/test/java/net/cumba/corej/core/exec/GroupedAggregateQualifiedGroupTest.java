package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import net.cumba.corej.core.ExprNesting;
import net.cumba.corej.core.NoCheckAssertions;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * C2 of {@code PLAN-rprfdy-offset-tp-join}: a <b>qualified</b> member of a grouped function's
 * {@code group=}.
 *
 * <p>
 * Owner, 2026-09-29: <i>"I would like to have the possibility to use qualified variables in a group
 * key. I don't want this group=[{left: DM.RPATHCD, right: RPATHCD}, RPHASE] but only a single
 * group=[DM.RPATHCD, RPHASE] as it is clear that DM.RPATHCD joins to RPATHCD."</i>
 * </p>
 *
 * <p>
 * {@code read_value(RPRFDY, domain="TP", group=[DM.RPATHCD, RPHASE], mode="MAX")} groups TP by its
 * own {@code [RPATHCD, RPHASE]} and keys each record of the evaluated dataset by the
 * {@code RPATHCD} of its bound DM record and its own {@code RPHASE}. Every fixture carries two
 * paths sharing one {@code RPHASE} value, so the EC-44 trap — the grouped side dropping the absent
 * {@code DM.RPATHCD} and grouping TP by {@code RPHASE} alone, a MAX over ALL paths — reds
 * distinguishably (§2.1, phase 2).
 * </p>
 */
class GroupedAggregateQualifiedGroupTest
{

    private static IDataTable bw(String... usubjidPhase)
    {
        String[] usubjid = new String[usubjidPhase.length];
        String[] phase = new String[usubjidPhase.length];
        String[] seq = new String[usubjidPhase.length];
        for (int i = 0; i < usubjidPhase.length; i++)
        {
            String[] parts = usubjidPhase[i].split("/", -1);
            usubjid[i] = parts[0];
            phase[i] = parts[1];
            seq[i] = String.valueOf(i + 1);
        }
        return RealTables.of("BW").str("USUBJID", usubjid).str("BWSEQ", seq).str("RPHASE", phase)
                .build();
    }


    private static IDataTable dm(String... usubjidPath)
    {
        String[] usubjid = new String[usubjidPath.length];
        String[] path = new String[usubjidPath.length];
        for (int i = 0; i < usubjidPath.length; i++)
        {
            String[] parts = usubjidPath[i].split("/", -1);
            usubjid[i] = parts[0];
            path[i] = parts[1];
        }
        return RealTables.of("DM").str("USUBJID", usubjid).str("RPATHCD", path).build();
    }


    /** TP rows {@code RPATHCD/TPSTGORD/RPHASE/RPRFDY/TPDTC} — numeric {@code RPRFDY}. */
    private static IDataTable tp(String... rows)
    {
        String[] path = new String[rows.length];
        String[] ord = new String[rows.length];
        String[] phase = new String[rows.length];
        Long[] rprfdy = new Long[rows.length];
        String[] dtc = new String[rows.length];
        for (int i = 0; i < rows.length; i++)
        {
            String[] parts = rows[i].split("/", -1);
            path[i] = parts[0];
            ord[i] = parts[1];
            phase[i] = parts[2];
            rprfdy[i] = parts[3].isEmpty() ? null : Long.valueOf(parts[3]);
            dtc[i] = parts.length > 4 ? parts[4] : "";
        }
        return RealTables.of("TP").str("RPATHCD", path).str("TPSTGORD", ord).str("RPHASE", phase)
                .lng("RPRFDY", rprfdy).str("TPDTC", dtc).build();
    }

    private static final String DM_ENTRY = "[{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"]}]";

    private static final String DM_REQUIREMENTS = "{\"All\":[\"USUBJID\"],"
            + "\"All_Or_None\":[[\"USUBJID\",\"DM.USUBJID\"]]}";

    private static String ruleJson(String matchDatasets, String requirements, String binding,
            String check)
    {
        return "{\"rules\":{\"T\":{\"Core\":{\"Id\":\"T-QG\"},\"Sensitivity\":\"Record\","
                + "\"Requirements\":{\"Variables\":" + requirements + "}," + "\"Match_Datasets\":"
                + matchDatasets + "," + "\"Bindings\":[{\"name\":\"$v\",\"expression\":\""
                + binding.replace("\"", "\\\"") + "\"}]," + "\"Check\":{\"expression\":\""
                + check.replace("\"", "\\\"") + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\",\"$v\"]}}}}";
    }


    private static Rule load(String json)
    {
        try
        {
            return RulePackageLoader.loadFromString(json).getRules().get("T");
        }
        catch (java.io.IOException e)
        {
            throw new IllegalArgumentException(e);
        }
    }


    private static Rule loadClean(String binding, String check)
    {
        Rule rule = load(ruleJson(DM_ENTRY, DM_REQUIREMENTS, binding, check));
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private static String loadError(String matchDatasets, String requirements, String binding)
    {
        String error = load(ruleJson(matchDatasets, requirements, binding, "not empty($v)"))
                .getLoadError();
        assertNotNull(error, "expected a load error");
        return error;
    }


    private static RuleExecutionResult run(Rule rule, IDataTable primary, IDataTable... others)
    {
        IDataTable[] all = new IDataTable[others.length + 1];
        System.arraycopy(others, 0, all, 0, others.length);
        all[others.length] = primary;
        return RuleRunnerCalls.execute(rule, primary, RealTables.inventoryOf(all));
    }


    /** The firing subjects, sorted, with the reported {@code $v}. */
    private static List<String> fired(RuleExecutionResult res)
    {
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(), res.getStatusMessage());
        List<String> out = new ArrayList<>();
        for (Violation v : res.getViolations())
        {
            out.add(v.getValues().get("USUBJID") + "=" + v.getValues().get("$v"));
        }
        out.sort(null);
        return out;
    }

    private static final String READ_MAX = "read_value(RPRFDY, domain=\"TP\","
            + " group=[DM.RPATHCD, RPHASE], mode=\"MAX\")";

    // -----------------------------------------------------------------------
    // Each grouped function keys the record side through the join
    // -----------------------------------------------------------------------

    /**
     * ⛔ The EC-44 trap: paths A and B share phase P1. Each record reads ITS path's phase value — S1
     * (A) 0, S2 (B) 1. Grouping TP by RPHASE alone would answer the MAX over both paths, 1, for
     * every record.
     */
    @Test
    void readValueKeysEachRecordByItsOwnPath()
    {
        Rule rule = loadClean(READ_MAX, "$v == 1");
        RuleExecutionResult res = run(rule, bw("S1/P1", "S2/P1"), dm("S1/A", "S2/B"),
                tp("A/1/P1/0", "A/2/P1/0", "B/1/P1/1"));
        assertEquals(List.of("S2=1"), fired(res));
    }


    @Test
    void maxKeysEachRecordByItsOwnPath()
    {
        Rule rule = loadClean("max(RPRFDY, domain=\"TP\", group=[DM.RPATHCD, RPHASE])", "$v == 1");
        RuleExecutionResult res = run(rule, bw("S1/P1", "S2/P1"), dm("S1/A", "S2/B"),
                tp("A/1/P1/0", "A/2/P1/0", "B/1/P1/1"));
        assertEquals(List.of("S2=1"), fired(res));
    }


    @Test
    void minDateKeysEachRecordByItsOwnPath()
    {
        Rule rule = loadClean("min_date(TPDTC, domain=\"TP\", group=[DM.RPATHCD, RPHASE])",
                "$v == \"2020-02-01\"");
        RuleExecutionResult res = run(rule, bw("S1/P1", "S2/P1"), dm("S1/A", "S2/B"),
                tp("A/1/P1/0/2020-01-05", "A/2/P1/0/2020-01-01", "B/1/P1/1/2020-02-01"));
        assertEquals(List.of("S2=2020-02-01"), fired(res));
    }


    @Test
    void recordCountKeysEachRecordByItsOwnPath()
    {
        Rule rule = loadClean("record_count(domain=\"TP\", group=[DM.RPATHCD, RPHASE])", "$v == 2");
        RuleExecutionResult res = run(rule, bw("S1/P1", "S2/P1"), dm("S1/A", "S2/B"),
                tp("A/1/P1/0", "A/2/P1/0", "B/1/P1/1"));
        // Path A has two stages in P1, path B one; grouped by RPHASE alone both would read 3.
        assertEquals(List.of("S1=2"), fired(res));
    }


    @Test
    void distinctKeysEachRecordByItsOwnPath()
    {
        Rule rule = loadClean("distinct(TPSTGORD, domain=\"TP\", group=[DM.RPATHCD, RPHASE])",
                "\"2\" in $v");
        RuleExecutionResult res = run(rule, bw("S1/P1", "S2/P1"), dm("S1/A", "S2/B"),
                tp("A/1/P1/0", "A/2/P1/0", "B/1/P1/1"));
        // Only path A has a stage 2; grouped by RPHASE alone both records would see it.
        assertEquals(1, res.getViolations().size(), res.getViolations().toString());
        assertEquals("S1", res.getViolations().get(0).getValues().get("USUBJID"));
    }


    /** A plain member beside the qualified one still keys: a stage in another phase is ignored. */
    @Test
    void thePlainMemberStillKeysBesideTheQualifiedOne()
    {
        Rule rule = loadClean(READ_MAX, "$v == 1");
        RuleExecutionResult res = run(rule, bw("S1/P1", "S1/P2"), dm("S1/A"),
                tp("A/1/P1/0", "A/2/P2/1"));
        assertEquals(List.of("S1=1"), fired(res));
    }

    // -----------------------------------------------------------------------
    // D-COPIES, a blank source value, the no-group answer
    // -----------------------------------------------------------------------


    /** D-COPIES: DM duplicating a USUBJID on two paths makes two copies, each reading its path. */
    @Test
    void eachCopyOfARecordReadsItsOwnPathsGroup()
    {
        Rule rule = loadClean(READ_MAX, "not empty($v)");
        RuleExecutionResult res = run(rule, bw("S1/P1"), dm("S1/A", "S1/B"),
                tp("A/1/P1/0", "B/1/P1/1"));
        assertEquals(List.of("S1=0", "S1=1"), fired(res));
    }


    /** §6.2 case 5: a blank DM.RPATHCD keys "" — no TP stage carries it, so the read is missing. */
    @Test
    void aBlankSourceValueReadsTheNoGroupAnswerWhenTpHasNoBlankPath()
    {
        Rule rule = loadClean(READ_MAX, "empty($v)");
        RuleExecutionResult res = run(rule, bw("S1/P1", "S2/P1"), dm("S1/", "S2/B"),
                tp("A/1/P1/0", "B/1/P1/1"));
        assertEquals(List.of("S1=."), fired(res)); // the missing reports its marker
    }


    /** §6.2 case 5, the nonconformant-TP arm: a blank-RPATHCD stage IS the blank key's group. */
    @Test
    void aBlankSourceValueReadsABlankPathsStageWhenTpCarriesOne()
    {
        Rule rule = loadClean(READ_MAX, "$v == 0");
        RuleExecutionResult res = run(rule, bw("S1/P1", "S2/P1"), dm("S1/", "S2/B"),
                tp("/1/P1/0", "B/1/P1/1"));
        assertEquals(List.of("S1=0"), fired(res));
    }


    /** A record whose (path, phase) has no TP row reads the no-group answer, not an error. */
    @Test
    void aRecordWithoutAGroupReadsTheNoGroupAnswer()
    {
        Rule rule = loadClean(READ_MAX, "empty($v)");
        RuleExecutionResult res = run(rule, bw("S1/P1", "S2/P1"), dm("S1/A", "S2/B"),
                tp("A/1/P1/0"));
        assertEquals(List.of("S2=."), fired(res)); // the missing reports its marker
    }

    // -----------------------------------------------------------------------
    // GKI Q2 against the SOURCE column; a member on one side only (REG-Q3 / QK14 / QK16)
    // -----------------------------------------------------------------------


    /** GKI Q2: the kind compared with TP's is DM.RPATHCD's, not the evaluated table's. */
    @Test
    void aKindMismatchBetweenTheSourceAndTheGroupedColumnErrors()
    {
        Rule rule = loadClean(READ_MAX, "$v == 1");
        IDataTable numericTp = RealTables.of("TP").lng("RPATHCD", 1L).str("RPHASE", "P1")
                .lng("RPRFDY", 0L).build();
        RuleExecutionResult res = run(rule, bw("S1/P1"), dm("S1/1"), numericTp);
        assertEquals(RuleExecutionStatus.ERROR, res.getStatus(), res.getStatusMessage());
        String msg = String.valueOf(res.getStatusMessage());
        assertTrue(msg.contains("RPATHCD is Numeric in TP"), msg);
        assertTrue(msg.contains("Character in DM"), msg);
    }


    /**
     * GKI Q2 judges the SOURCE column's DECLARED type (T2 review, lane 1 L2): a {@code DM.RPATHCD}
     * declared {@code MISSING} — the engine's spelling of <i>unknown</i>, which classifies as no
     * kind (D4-R6a) — is not judged against TP's numeric column, as a bare member on such a column
     * is not. The merged column the record side reads maps {@code MISSING} to {@code STRING}, so
     * judging that type would ERROR the rule with a Char/Num mismatch no column has.
     */
    @Test
    void aSourceColumnDeclaredMissingIsNotKindJudged()
    {
        Rule rule = loadClean(READ_MAX, "$v == 1");
        IDataTable numericTp = RealTables.of("TP").lng("RPATHCD", 1L).str("RPHASE", "P1")
                .lng("RPRFDY", 1L).build();
        IDataTable untypedDm = RealTables.of("DM").str("USUBJID", "S1")
                .typed("RPATHCD", DataValueType.MISSING, (Object) null).build();
        RuleExecutionResult res = run(rule, bw("S1/P1"), untypedDm, numericTp);
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(), res.getStatusMessage());
        // control: the same source column declared Character IS judged
        RuleExecutionResult control = run(rule, bw("S1/P1"), dm("S1/1"), numericTp);
        assertEquals(RuleExecutionStatus.ERROR, control.getStatus(), control.getStatusMessage());
    }


    /**
     * {@code SVY OQ11} on the grouped QUALIFIED path (B5 T7 / M2): an all-blank SOURCE column
     * ({@code DM.RPATHCD} with no value in any row) takes no part in the kind decision against TP's
     * numeric {@code RPATHCD} — and the question is put to the <b>source</b> column, never to the
     * merged column the record side reads: an unmatched row carries the type default there
     * (D72a-1), so a populated source with no matched row would read blank and be wrongly exempt.
     */
    @Test
    void anAllBlankSourceColumnIsExemptFromTheKindCheckButAnUnmatchedPopulatedOneIsNot()
    {
        Rule rule = loadClean(READ_MAX, "$v == 1");
        IDataTable numericTp = RealTables.of("TP").lng("RPATHCD", 1L).str("RPHASE", "P1")
                .lng("RPRFDY", 1L).build();
        // DM.RPATHCD declared Char, blank in every row ⇒ exempt, the rule EXECUTES
        RuleExecutionResult blank = run(rule, bw("S1/P1"), dm("S1/"), numericTp);
        assertEquals(RuleExecutionStatus.EXECUTED, blank.getStatus(), blank.getStatusMessage());
        // control (M2): DM.RPATHCD populated — for a subject BW does not carry, so NO row of the
        // merged column is matched and the merged cells are all type defaults — is NOT blank at
        // the source: the ERROR is still raised
        RuleExecutionResult unmatched = run(rule, bw("S1/P1"), dm("S9/A"), numericTp);
        assertEquals(RuleExecutionStatus.ERROR, unmatched.getStatus(),
                "a populated source column is judged even when no row matched");
        assertTrue(
                String.valueOf(unmatched.getStatusMessage()).contains("RPATHCD is Numeric in TP"),
                unmatched.getStatusMessage());
    }


    /** The rule as loaded, its declaration removed — the authoring gate would SKIP the study. */
    private static Rule ungated(String binding, String check)
    {
        Rule rule = loadClean(binding, check);
        rule.setRequirements(null);
        return rule;
    }


    private static String dropWarning(String aCarrier)
    {
        return "[T-QG] read_value group=: " + net.cumba.datatable.merge.KeyDropWarning.format("TP",
                "DM.RPATHCD/RPATHCD", aCarrier);
    }


    /**
     * The source entry's dataset absent from the study (QK2: its column absent on the record side)
     * — through the loaded rule the join-key declaration ({@code [USUBJID, DM.USUBJID]}) SKIPS it
     * first; with the declaration removed the member leaves the key with the WARNING and RPHASE
     * alone keys (REG-Q4 QK3 / QK14 — it used to ERROR, D-ABSENT).
     */
    @Test
    void theSourceDatasetAbsentFromTheStudyDropsTheMember()
    {
        RuleExecutionResult skipped = run(loadClean(READ_MAX, "$v == 1"), bw("S1/P1"),
                tp("A/1/P1/0", "B/1/P1/1"));
        assertEquals(RuleExecutionStatus.SKIPPED, skipped.getStatus(), skipped.getStatusMessage());
        List<RuleExecutionResult> res = new ArrayList<>();
        List<String> warnings = JoinKeyDropWarningTest.warnings(GroupedAggregate.class,
                () -> res.add(run(ungated(READ_MAX, "$v == 1"), bw("S1/P1"),
                        tp("A/1/P1/0", "B/1/P1/1", "C/1/P2/5"))));
        assertEquals(List.of("S1=1"), fired(res.get(0)),
                "RPHASE alone keys: the MAX over both P1 paths is 1 (not the P2 stage's 5)");
        assertEquals(List.of(dropWarning("TP")), warnings);
    }


    @Test
    void theSourceColumnAbsentFromTheSourceDatasetDropsTheMember()
    {
        IDataTable dmWithoutPath = RealTables.of("DM").str("USUBJID", "S1").build();
        List<RuleExecutionResult> res = new ArrayList<>();
        List<String> warnings = JoinKeyDropWarningTest.warnings(GroupedAggregate.class,
                () -> res.add(run(loadClean(READ_MAX, "$v == 1"), bw("S1/P1"), dmWithoutPath,
                        tp("A/1/P1/0", "B/1/P1/1", "C/1/P2/5"))));
        assertEquals(List.of("S1=1"), fired(res.get(0)));
        assertEquals(List.of(dropWarning("TP")), warnings,
                "one WARNING per dropped member, naming TP as the side that carries RPATHCD");
    }


    /** The unqualified variable absent from the grouped dataset: dropped, the WARNING names DM. */
    @Test
    void theUnqualifiedVariableAbsentFromTheGroupedDatasetDropsTheMember()
    {
        IDataTable tpWithoutPath = RealTables.of("TP").str("RPHASE", "P1", "P2")
                .lng("RPRFDY", 1L, 5L).build();
        List<RuleExecutionResult> res = new ArrayList<>();
        List<String> warnings = JoinKeyDropWarningTest.warnings(GroupedAggregate.class, () -> res
                .add(run(loadClean(READ_MAX, "$v == 1"), bw("S1/P1"), dm("S1/A"), tpWithoutPath)));
        assertEquals(List.of("S1=1"), fired(res.get(0)));
        assertEquals(List.of(dropWarning("DM")), warnings);
    }


    /**
     * {@code RPATHCD} absent on BOTH sides: {@code EC-44}'s silent "partitions nothing" (QK5 (a)),
     * unchanged — RPHASE keys, no WARNING.
     */
    @Test
    void aMemberAbsentFromBothSidesPartitionsNothingSilently()
    {
        IDataTable dmWithoutPath = RealTables.of("DM").str("USUBJID", "S1").build();
        IDataTable tpWithoutPath = RealTables.of("TP").str("RPHASE", "P1", "P2")
                .lng("RPRFDY", 1L, 5L).build();
        List<RuleExecutionResult> res = new ArrayList<>();
        List<String> warnings = JoinKeyDropWarningTest.warnings(GroupedAggregate.class,
                () -> res.add(run(loadClean(READ_MAX, "$v == 1"), bw("S1/P1"), dmWithoutPath,
                        tpWithoutPath)));
        assertEquals(List.of("S1=1"), fired(res.get(0)));
        assertEquals(List.of(), warnings);
    }

    // -----------------------------------------------------------------------
    // The loader // -----------------------------------------------------------------------
    // The loader — `--`, an undeclared qualifier, D-SRC (any declared entry), regex= (QK11)
    // -----------------------------------------------------------------------


    /**
     * ⭐ W3c of {@code PLAN-merged-evaluation-table} (N5 lifted per MQ8): WITHOUT {@code domain=} a
     * qualified member is no record-side key — the grouped dataset is the evaluated one, and
     * {@code DM.RPATHCD} is a column of its one evaluation table (read per row through the DM
     * join). Until W3c it was refused here ("requires domain="). The reading itself is measured by
     * {@code MergedColumnKeyReadersTest} (JOINED arm, KEYED plant).
     */
    @Test
    void aQualifiedMemberWithoutDomainIsAColumnOfTheOneTable()
    {
        assertNull(loadClean("max(BWSEQ, group=[DM.RPATHCD, RPHASE])", "not empty($v)")
                .getLoadError());
    }


    /**
     * {@code regex=} with a qualified member (REG-Q4 QK11; refused at load until then, D-REGEX):
     * the record side's merged cell is normalised by the pattern its grouped column takes — paths
     * A1 and A2 both read as {@code A}, so the record on path AX counts both P1 stages.
     */
    @Test
    void aQualifiedMemberWithRegexNormalisesTheRecordSideToo()
    {
        Rule rule = loadClean(
                "record_count(domain=\"TP\", group=[DM.RPATHCD, RPHASE], regex=\"^.\")", "$v == 2");
        RuleExecutionResult res = run(rule, bw("S1/P1", "S2/P1"), dm("S1/AX", "S2/BX"),
                tp("A1/1/P1/0", "A2/2/P1/0", "B1/1/P1/1"));
        assertEquals(List.of("S1=2"), fired(res),
                "AX normalises to A and pairs A1 + A2; BX to B, one stage");
    }


    @Test
    void aDomainWildcardInsideAQualifiedMemberIsRefused()
    {
        String error = loadError(DM_ENTRY, DM_REQUIREMENTS,
                "read_value(RPRFDY, domain=\"TP\", group=[DM.--SEQ, RPHASE], mode=\"MAX\")");
        assertTrue(error.contains("DM.--SEQ"), error);
    }


    /**
     * An undeclared qualifier is a load error of the loader's own gate: Stage A's
     * {@code DOTTED_REF_UNDECLARED} reaches a {@code group=} list member but is an UNARMED kind
     * (reported, never parking — measured 2026-09-30, phase 2 red-before: no load error at all).
     */
    @Test
    void anUndeclaredQualifierIsALoadError()
    {
        String error = loadError("[]", "{\"All\":[\"USUBJID\"]}", READ_MAX);
        assertTrue(error.contains("group= member DM.RPATHCD names no Match_Datasets entry DM"),
                error);
    }


    /**
     * REG-Q4 QK10 (owner 2026-10-09): a qualified {@code group=} member may name any declared entry
     * — a {@code left} one, a {@code Child} parent — the member reads the merged column like a bare
     * name (it used to be refused unless the entry was an ordinary keyed {@code inner} join,
     * D-SRC). A C1 join key keeps that restriction (QK15, {@code QualifiedMatchKeyTest}).
     */
    @Test
    void theSourceEntryMayBeAnyDeclaredEntry()
    {
        assertNull(load(
                ruleJson("[{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"],\"Join_Type\":" + "\"left\"}]",
                        DM_REQUIREMENTS, READ_MAX, "not empty($v)")).getLoadError());
        assertNull(load(ruleJson(
                "[{\"Name\":\"SUPPBW\",\"Child\":true,\"Keys\":[\"USUBJID\",\"IDVAR\","
                        + "\"IDVARVAL\"]}]",
                "{\"All\":[\"USUBJID\",\"IDVAR\",\"IDVARVAL\"]}",
                "read_value(RPRFDY, domain=\"TP\", group=[SUPPBW.RPATHCD, RPHASE], mode=\"MAX\")",
                "not empty($v)")).getLoadError());
    }


    /** A rule whose STRICTEST level is plain and whose WARNING level carries {@code check}. */
    private static String weakerLevelError(String matchDatasets, String check)
    {
        String error = load("{\"rules\":{\"T\":{\"Core\":{\"Id\":\"T-QG\"},"
                + "\"Sensitivity\":\"Record\",\"Requirements\":{\"Variables\":" + DM_REQUIREMENTS
                + "},\"Match_Datasets\":" + matchDatasets + ",\"Check\":{\"ERROR\":{"
                + "\"expression\":\"not empty(USUBJID)\"},\"WARNING\":{\"expression\":\""
                + check.replace("\"", "\\\"") + "\"}},\"Outcome\":{\"Message\":\"m\","
                + "\"Output_Variables\":[\"USUBJID\"]}}}}").getLoadError();
        assertNotNull(error, "expected a load error for the WARNING level " + check);
        return error;
    }


    /**
     * Review round 1 (lane 2 M1): D-SRC judges EVERY declared Check level, not only the strictest
     * ({@code Rule.effectiveCheckLevels}' warning). Before, a qualified member in a weaker level
     * loaded clean and an undeclared qualifier ERRORed at run time. (A {@code left} source is a
     * source like any since REG-Q4 QK10.)
     */
    @Test
    void aQualifiedMemberInAWeakerCheckLevelIsJudgedToo()
    {
        String undeclared = weakerLevelError(DM_ENTRY,
                "read_value(RPRFDY, domain=\"TP\", group=[EX.RPATHCD, RPHASE], mode=\"MAX\") == 1");
        assertTrue(undeclared.contains("group= member EX.RPATHCD names no Match_Datasets entry EX"),
                undeclared);
        // CONTROL: the same WARNING level over an inner DM entry loads clean.
        assertNull(load("{\"rules\":{\"T\":{\"Core\":{\"Id\":\"T-QG\"},"
                + "\"Sensitivity\":\"Record\",\"Requirements\":{\"Variables\":" + DM_REQUIREMENTS
                + "},\"Match_Datasets\":" + DM_ENTRY + ",\"Check\":{\"ERROR\":{"
                + "\"expression\":\"not empty(USUBJID)\"},\"WARNING\":{\"expression\":\""
                + (READ_MAX + " == 1").replace("\"", "\\\"") + "\"}},\"Outcome\":{"
                + "\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}").getLoadError());
    }

    /** The undeclared-qualifier read of {@link #aQualifiedMemberInAWeakerCheckLevelIsJudgedToo}. */
    private static final String READ_UNDECLARED = "read_value(RPRFDY, domain=\"TP\","
            + " group=[EX.RPATHCD, RPHASE], mode=\"MAX\")";

    static Stream<ExprNesting.Placed> undeclaredQualifierPlacements()
    {
        Stream<ExprNesting.Placed> tree = ExprNesting
                .checkTree(READ_UNDECLARED + " == 1", NoCheckAssertions.NEUTRAL_CHECK).stream()
                .map(p -> new ExprNesting.Placed("check/" + p.position(), p.text()));
        List<ExprNesting.Placed> expressions = new ArrayList<>(
                ExprNesting.operand(READ_UNDECLARED, "1", NoCheckAssertions.NEUTRAL_CHECK));
        // a call's positional argument and another call's keyword argument
        expressions.add(new ExprNesting.Placed("call-arg", "not empty(" + READ_UNDECLARED + ")"));
        expressions.add(new ExprNesting.Placed("kwarg",
                "record_count(filter=(" + READ_UNDECLARED + " == 1)) > 0"));
        return Stream.concat(tree,
                expressions.stream().map(p -> new ExprNesting.Placed("expr/" + p.position(),
                        ExprNesting.expression(p.text()))));
    }


    /**
     * Pack CJ-2 W1: the D-SRC gate finds a grouped call's qualified {@code group=} member wherever
     * the call stands — under the Check tree's {@code all} / {@code any} / {@code not}, an
     * expression's composites, either comparison operand, a list item, a call argument and a
     * keyword argument — and names it as a {@code group=} member.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("undeclaredQualifierPlacements")
    void anUndeclaredQualifierIsALoadErrorWhereverTheGroupedCallStands(ExprNesting.Placed placed)
    {
        String error = load("{\"rules\":{\"T\":{\"Core\":{\"Id\":\"T-QG\"},"
                + "\"Sensitivity\":\"Record\",\"Requirements\":{\"Variables\":" + DM_REQUIREMENTS
                + "},\"Match_Datasets\":" + DM_ENTRY + ",\"Check\":" + placed.text()
                + ",\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}")
                        .getLoadError();
        assertNotNull(error, placed.position());
        assertTrue(error.contains("group= member EX.RPATHCD names no Match_Datasets entry EX"),
                placed.position() + ": " + error);
    }


    /**
     * QK16 (b), owner 2026-10-11 (<i>"B the rule errors."</i>): a key with no member left on both
     * sides after a one-side drop is a rule ERROR, for every grouped function — and, as review
     * round 1 of {@code PLAN-rprfdy-offset-tp-join} (lane 2 L2) required of D-ABSENT, not
     * data-dependent: an empty TP ERRORs as a populated one would. The error names the FUNCTION,
     * not the call text.
     */
    @Test
    void aKeyLeftWithNoMemberAfterAOneSideDropErrorsEvenWhenTheGroupedSideFormsNoGroup()
    {
        IDataTable emptyTp = RealTables.of("TP").str("RPATHCD").str("TPSTGORD").str("RPHASE")
                .lng("RPRFDY").str("TPDTC").build();
        IDataTable dmWithoutPath = RealTables.of("DM").str("USUBJID", "S1").build();
        for (String call : List.of(
                "read_value(RPRFDY, domain=\"TP\", group=[DM.RPATHCD]," + " mode=\"MAX\")",
                "max(RPRFDY, domain=\"TP\", group=[DM.RPATHCD])",
                "record_count(domain=\"TP\", group=[DM.RPATHCD])",
                "distinct(RPRFDY, domain=\"TP\", group=[DM.RPATHCD])"))
        {
            String name = call.substring(0, call.indexOf('('));
            RuleExecutionResult res = run(loadClean(call, "not empty(USUBJID)"), bw("S1/P1"),
                    dmWithoutPath, emptyTp);
            assertEquals(RuleExecutionStatus.ERROR, res.getStatus(), call);
            String msg = String.valueOf(res.getStatusMessage());
            assertTrue(msg.contains(name + " group= over 'TP' has no usable key"),
                    call + " must name the function, not the call text: " + msg);
            assertTrue(msg.contains("DM.RPATHCD/RPATHCD present on one side only"), msg);
            assertEquals(msg, res.getViolations().get(0).getValues().get("__error__"));
        }
        // CONTROL: the same empty TP with a DM that carries RPATHCD runs, every row the default.
        RuleExecutionResult res = run(loadClean(READ_MAX, "not empty(USUBJID)"), bw("S1/P1"),
                dm("S1/A"), emptyTp);
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(), res.getStatusMessage());
    }


    /**
     * A compiler-dispatched group operator has no other side: a dotted {@code within=} is a column
     * of the one evaluation table (W3c, N5 lifted per MQ8 — refused until then, "write it bare").
     */
    @Test
    void aDottedWithinMemberOfAGroupOperatorLoads()
    {
        assertNull(
                // `not $v`: a condition-shaped binding is a condition (PLAN-binding-
                // substitutability-e6-gaps G3); PACK I E6 had folded it to `$v == false`
                loadClean("has_multiple_values_for(BWSEQ, RPHASE, within=[DM.RPATHCD])", "not $v")
                        .getLoadError());
    }

}
