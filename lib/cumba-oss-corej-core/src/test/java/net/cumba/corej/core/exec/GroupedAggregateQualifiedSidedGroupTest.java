package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ExpressionPrinter;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.merge.KeyDropWarning;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-engine-two-hop-sided-group-key} (engine gap G-413): a sided {@code group=} member
 * whose LEFT side is a qualified {@code J.X} of a declared {@code Match_Datasets} entry —
 * {@code group=[USUBJID, {left: RELSPEC.PARENT, right: BEREFID}]} keys each BE record by the
 * {@code PARENT} of its joined RELSPEC record against BE's own {@code BEREFID}: a key that reaches
 * through a second dataset (SK-D1).
 *
 * <p>
 * The fixture is SDTMIG 3.4 BE Example 2's shape: specimen {@code S1} collected, {@code S2} derived
 * from {@code S1}, {@code S3} from {@code S2}, {@code S4} from {@code S3}; one BE record each, and
 * {@code S3} carrying a LATER {@code BEDTC} than the others. The subject-wide maximum is therefore
 * {@code S3}'s value, so the decode-order defect (SK-D6, PC1: the encoded {@code RELSPEC.PARENT->
 * BEREFID} read as a qualified name, both of its sides absent, the key degraded to {@code USUBJID})
 * answers {@code S3}'s value for every record and reds distinguishably. The rows of the plan's
 * section 4 are named in each test's javadoc.
 * </p>
 */
class GroupedAggregateQualifiedSidedGroupTest
{

    private static final String COLLECTED = "2005-03-19";

    private static final String LATER = "2005-03-25";

    /** The two-hop key: this BE record's parent, read from its joined RELSPEC record. */
    private static final String KEY = "domain=\"BE\","
            + " group=[USUBJID, {left: RELSPEC.PARENT, right: BEREFID}]";

    private static final String READ_MAX = "read_value(BEDTC, " + KEY + ", mode=\"MAX\")";

    /** BE: one record per specimen {@code S1}–{@code S4}, {@code S3}'s BEDTC later. */
    private static IDataTable be()
    {
        return RealTables.of("BE").str("USUBJID", "P1", "P1", "P1", "P1")
                .str("BEREFID", "S1", "S2", "S3", "S4").lng("BESEQ", 1L, 2L, 3L, 4L)
                .str("BEDTC", COLLECTED, COLLECTED, LATER, COLLECTED).build();
    }


    /** RELSPEC: {@code S1} collected (empty PARENT), then S1 → S2 → S3 → S4. */
    private static IDataTable relspec()
    {
        return relspec("", "S1", "S2", "S3");
    }


    private static IDataTable relspec(String... parents)
    {
        return RealTables.of("RELSPEC").str("USUBJID", "P1", "P1", "P1", "P1")
                .str("REFID", "S1", "S2", "S3", "S4").str("PARENT", parents).build();
    }

    private static final String RELSPEC_ENTRY = "[{\"Name\":\"RELSPEC\",\"Keys\":[\"USUBJID\","
            + "{\"left\":\"BEREFID\",\"right\":\"REFID\"}]}]";

    private static final String RELSPEC_LEFT_ENTRY = "[{\"Name\":\"RELSPEC\",\"Keys\":[\"USUBJID\","
            + "{\"left\":\"BEREFID\",\"right\":\"REFID\"}],\"Join_Type\":\"left\"}]";

    private static final String RELSPEC_REQUIREMENTS = "{\"All\":[\"USUBJID\",\"BEREFID\"],"
            + "\"All_Or_None\":[[\"USUBJID\",\"RELSPEC.USUBJID\"],[\"BEREFID\",\"RELSPEC.REFID\"]]}";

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


    private static String esc(String s)
    {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }


    /**
     * A BE rule joining RELSPEC by {@code matchDatasets}; {@code bindings} name / expression pairs,
     * every binding reported beside {@code USUBJID} and {@code BEREFID}.
     */
    private static String ruleJson(String matchDatasets, String check, String... bindings)
    {
        StringBuilder b = new StringBuilder();
        StringBuilder out = new StringBuilder("\"USUBJID\",\"BEREFID\"");
        for (int i = 0; i < bindings.length; i += 2)
        {
            b.append(i == 0 ? "" : ",").append("{\"name\":\"").append(bindings[i])
                    .append("\",\"expression\":\"").append(esc(bindings[i + 1])).append("\"}");
            out.append(",\"").append(bindings[i]).append('"');
        }
        return "{\"rules\":{\"T\":{\"Core\":{\"Id\":\"T-QS\"},\"Sensitivity\":\"Record\","
                + "\"Requirements\":{\"Variables\":" + RELSPEC_REQUIREMENTS + "},"
                + "\"Match_Datasets\":" + matchDatasets + ",\"Bindings\":[" + b + "],"
                + "\"Check\":{\"expression\":\"" + esc(check) + "\"},\"Outcome\":{\"Message\":"
                + "\"m\",\"Output_Variables\":[" + out + "]}}}}";
    }


    private static Rule loadClean(String matchDatasets, String check, String... bindings)
    {
        Rule rule = load(ruleJson(matchDatasets, check, bindings));
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    /** {@code $v} bound to {@code call}, reported on every BE record. */
    private static Rule reading(String call)
    {
        return loadClean(RELSPEC_ENTRY, "not empty(BEREFID)", "$v", call);
    }


    private static String loadError(String call)
    {
        String error = load(ruleJson(RELSPEC_ENTRY, "not empty($v)", "$v", call)).getLoadError();
        assertNotNull(error, "expected a load error: " + call);
        return error;
    }


    private static RuleExecutionResult run(Rule rule, IDataTable primary, IDataTable... others)
    {
        IDataTable[] all = new IDataTable[others.length + 1];
        System.arraycopy(others, 0, all, 0, others.length);
        all[others.length] = primary;
        return RuleRunnerCalls.execute(rule, primary, RealTables.inventoryOf(all));
    }


    /** The firing records, sorted, as {@code BEREFID=<outputs…>}. */
    private static List<String> fired(RuleExecutionResult res, String... outputs)
    {
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(), res.getStatusMessage());
        List<String> out = new ArrayList<>();
        for (Violation v : res.getViolations())
        {
            StringBuilder line = new StringBuilder(v.getValues().get("BEREFID")).append('=');
            for (int i = 0; i < outputs.length; i++)
            {
                line.append(i == 0 ? "" : "/").append(v.getValues().get(outputs[i]));
            }
            out.add(line.toString());
        }
        out.sort(null);
        return out;
    }


    /** {@link #fired} of {@code $v} for {@code call}, on the default fixture. */
    private static List<String> values(String call)
    {
        return fired(run(reading(call), be(), relspec()), "$v");
    }

    // -----------------------------------------------------------------------
    // SK-D6: the key decision decodes a sided member BEFORE asking for its qualifier
    // -----------------------------------------------------------------------


    /**
     * E2, the direct unit test of the package-private key decision (review round 1 L6): no rule
     * carries the qualified left here, so the test needs no loader change. The encoded member
     * {@code RELSPEC.PARENT->BEREFID} keys the grouped side by {@code BEREFID} and reads the record
     * side's {@code RELSPEC.PARENT}, the merged column of the row's bound RELSPEC record. Decoded
     * after {@code qualifierOf} (the latent defect) its grouped side is {@code PARENT->BEREFID} and
     * its record side {@code RELSPEC.PARENT->BEREFID}: both absent, so it stays in the key as
     * {@code ""} on both sides and the key degrades to {@code USUBJID} silently.
     */
    @Test
    void theKeyDecisionDecodesTheSidedMemberBeforeItsQualifier()
    {
        Rule rule = loadClean(RELSPEC_ENTRY, "not empty(BEREFID)");
        IDataTable be = be();
        EvaluationContext ctx = ExecCalls
                .viewContext(rule, be, RealTables.inventoryOf(be, relspec()), null).ruleId("T-QS")
                .build();
        List<String> warnings = new ArrayList<>();
        GroupedAggregate.SidedKey key = GroupedAggregate.sidedKey(ctx, "read_value", be,
                List.of("USUBJID", "RELSPEC.PARENT->BEREFID"), warnings::add);
        assertEquals(List.of("USUBJID", "BEREFID"), key.groupedNames());
        assertEquals(List.of(), warnings);
        IDataTable record = key.recordTable();
        int parent = key.recordColumns()[1];
        List<String> parents = new ArrayList<>();
        for (long row = 0; row < record.getRowCount(); row++)
        {
            parents.add(record.getDataValue(row, parent).getValueAsString());
        }
        assertEquals(List.of("", "S1", "S2", "S3"), parents,
                "each BE record reads the PARENT of its own RELSPEC record");
    }

    // -----------------------------------------------------------------------
    // Rows 1, 2: every domain= reader keys through the parent
    // -----------------------------------------------------------------------


    /**
     * Row 1: each derived specimen reads its PARENT's BEDTC; the collected {@code S1} (empty
     * PARENT) the no-group answer, BEDTC's type default {@code ""} ({@code ReadValue}: char
     * {@code ""}, D13; the numeric and date readers report the missing marker). ⚠ Under PC1 every
     * record reads the subject-wide MAX, {@code S3}'s later date.
     */
    @Test
    void readValueReadsTheParentsValue()
    {
        assertEquals(List.of("S1=", "S2=" + COLLECTED, "S3=" + COLLECTED, "S4=" + LATER),
                values(READ_MAX));
    }


    /** Row 2, {@code max}: the parent's own {@code BESEQ}, never the subject's largest (4). */
    @Test
    void maxReadsTheParentsValue()
    {
        assertEquals(List.of("S1=.", "S2=1", "S3=2", "S4=3"), values("max(BESEQ, " + KEY + ")"));
    }


    /** Row 2, {@code max_date}. */
    @Test
    void maxDateReadsTheParentsValue()
    {
        assertEquals(List.of("S1=.", "S2=" + COLLECTED, "S3=" + COLLECTED, "S4=" + LATER),
                values("max_date(BEDTC, " + KEY + ")"));
    }


    /** Row 2, {@code min_date}: under PC1 {@code S4} would read the subject's earliest date. */
    @Test
    void minDateReadsTheParentsValue()
    {
        assertEquals(List.of("S1=.", "S2=" + COLLECTED, "S3=" + COLLECTED, "S4=" + LATER),
                values("min_date(BEDTC, " + KEY + ")"));
    }


    /** Row 2, {@code record_count}: one parent record per derived specimen, none for S1. */
    @Test
    void recordCountCountsTheParentsRecords()
    {
        assertEquals(List.of("S1=0", "S2=1", "S3=1", "S4=1"), values("record_count(" + KEY + ")"));
    }


    /** Row 2, {@code distinct}: only S3's parent is S2 (under PC1 every list holds S2). */
    @Test
    void distinctListsTheParentsValues()
    {
        Rule rule = loadClean(RELSPEC_ENTRY, "\"S2\" in $v", "$v",
                "distinct(BEREFID, " + KEY + ")");
        assertEquals(List.of("S3=[S2]"), fired(run(rule, be(), relspec()), "$v"));
    }


    /** Row 2, {@code sequence}. */
    @Test
    void sequenceListsTheParentsValues()
    {
        Rule rule = loadClean(RELSPEC_ENTRY, "\"S2\" in $v", "$v",
                "sequence(BEREFID, " + KEY + ", by=[asc(BEDTC)])");
        assertEquals(List.of("S3=[S2]"), fired(run(rule, be(), relspec()), "$v"));
    }

    // -----------------------------------------------------------------------
    // Rows 5, 6, 7, 15: the loader
    // -----------------------------------------------------------------------


    /** Row 5 (SK-D4): the qualifier of a sided left must name a declared entry. */
    @Test
    void aSidedLeftNamingNoEntryIsALoadError()
    {
        String error = loadError(
                "read_value(BEDTC, domain=\"BE\", group=[USUBJID, {left: XX.PARENT, right:"
                        + " BEREFID}], mode=\"MAX\")");
        assertTrue(error.contains("group= member XX.PARENT names no Match_Datasets entry XX"),
                error);
    }


    /**
     * Row 6 (SK-D3, {@code RPR C2}): a qualified left naming the right side's own column is the
     * bare qualified member's one spelling — refused naming it, in either letter case.
     */
    @Test
    void aQualifiedLeftNamingTheRightColumnIsRefusedNamingTheBareSpelling()
    {
        for (String left : List.of("RELSPEC.BEREFID", "RELSPEC.berefid"))
        {
            String error = loadError("read_value(BEDTC, domain=\"BE\", group=[USUBJID, {left: "
                    + left + ", right: BEREFID}], mode=\"MAX\")");
            assertTrue(error.contains("write the qualified member " + left + " bare"), error);
        }
    }


    /** Row 7 (SK-D2, SK-D7): every other side shape stays refused. */
    @Test
    void theOtherSideShapesStayRefused()
    {
        assertTrue(loadError(
                "record_count(domain=\"BE\", group=[{left: PARENT, right:" + " RELSPEC.REFID}])")
                        .contains("right side of"),
                "a qualified right side");
        for (String left : List.of("RELSPEC.--X", "$p", "RELSPEC._matched_"))
        {
            String error = loadError(
                    "record_count(domain=\"BE\", group=[{left: " + left + ", right: BEREFID}])");
            assertTrue(error.contains("left side of {left: " + left), left + ": " + error);
        }
    }


    /** Row 15 (SK-D7, round 1 L4): a {@code COLUMN} side carrying a dot is refused, either side. */
    @Test
    void aDottedColumnSideIsRefused()
    {
        assertTrue(loadError("record_count(domain=\"BE\", group=[{left: AE., right: BEREFID}])")
                .contains("left side of {left: AE."));
        assertTrue(loadError("record_count(domain=\"BE\", group=[{left: A.B.C, right: BEREFID}])")
                .contains("left side of {left: A.B.C"));
        assertTrue(loadError("record_count(domain=\"BE\", group=[{left: BEREFID, right: AE.}])")
                .contains("right side of {left: BEREFID, right: AE.}"));
    }

    // -----------------------------------------------------------------------
    // Rows 8–12: the ruled run-time semantics, unchanged (SK-D5)
    // -----------------------------------------------------------------------


    /**
     * Row 8 (QK14): RELSPEC without PARENT — the member leaves the key with one WARNING (its key
     * text names RELSPEC; BE is the side that carries BEREFID), USUBJID keys alone.
     */
    @Test
    void anAbsentSourceColumnDropsTheMemberWithOneWarning()
    {
        IDataTable noParent = RealTables.of("RELSPEC").str("USUBJID", "P1", "P1", "P1", "P1")
                .str("REFID", "S1", "S2", "S3", "S4").build();
        List<RuleExecutionResult> res = new ArrayList<>();
        List<String> warnings = JoinKeyDropWarningTest.warnings(GroupedAggregate.class,
                () -> res.add(run(reading(READ_MAX), be(), noParent)));
        assertEquals(List.of("S1=" + LATER, "S2=" + LATER, "S3=" + LATER, "S4=" + LATER),
                fired(res.get(0), "$v"), "USUBJID alone keys: the subject-wide MAX");
        assertEquals(List.of("[T-QS] read_value group=: "
                + KeyDropWarning.format("BE", "RELSPEC.PARENT/BEREFID", "BE")), warnings);
    }


    /** Row 9 (GKI Q2): the SOURCE column's kind is judged, named by its entry. */
    @Test
    void aNumericParentAgainstACharacterBerefidErrorsTheRule()
    {
        IDataTable numericParent = RealTables.of("RELSPEC").str("USUBJID", "P1", "P1")
                .str("REFID", "S1", "S2").dbl("PARENT", 0.0, 1.0).build();
        RuleExecutionResult res = run(reading(READ_MAX), be(), numericParent);
        assertEquals(RuleExecutionStatus.ERROR, res.getStatus(), res.getStatusMessage());
        String msg = String.valueOf(res.getStatusMessage());
        assertTrue(msg.contains("BEREFID is Character in BE"), msg);
        assertTrue(msg.contains("Numeric in RELSPEC"), msg);
    }


    /**
     * Row 10 (D72a-1): under a {@code left} join a BE record without a RELSPEC record keys the type
     * default and reads the no-group answer; under the default {@code inner} join it is not judged
     * at all.
     */
    @Test
    void anUnmatchedLeftJoinRowReadsTheNoGroupAnswer()
    {
        IDataTable beWithOrphan = RealTables.of("BE").str("USUBJID", "P1", "P1", "P1", "P1", "P1")
                .str("BEREFID", "S1", "S2", "S3", "S4", "S5").lng("BESEQ", 1L, 2L, 3L, 4L, 5L)
                .str("BEDTC", COLLECTED, COLLECTED, LATER, COLLECTED, COLLECTED).build();
        Rule left = loadClean(RELSPEC_LEFT_ENTRY, "not empty(BEREFID)", "$v", READ_MAX);
        assertEquals(List.of("S1=", "S2=" + COLLECTED, "S3=" + COLLECTED, "S4=" + LATER, "S5="),
                fired(run(left, beWithOrphan, relspec()), "$v"));
        assertEquals(List.of("S1=", "S2=" + COLLECTED, "S3=" + COLLECTED, "S4=" + LATER),
                fired(run(reading(READ_MAX), beWithOrphan, relspec()), "$v"));
    }


    /**
     * Row 11 ({@code JKM R5}, GMK §4): identity is exact — a missing {@code PARENT} keys the BE
     * group whose {@code BEREFID} is missing, an empty one the group whose {@code BEREFID} is
     * {@code ""}, never each other's; under {@code keep_missings=false} neither forms a key.
     */
    @Test
    void aMissingParentKeysTheMissingGroupOnly()
    {
        IDataTable beWithBlanks = RealTables.of("BE")
                .str("USUBJID", "P1", "P1", "P1", "P1", "P1", "P1")
                .str("BEREFID", "S1", "S2", "S3", "S4", null, "")
                .lng("BESEQ", 1L, 2L, 3L, 4L, 5L, 6L)
                .str("BEDTC", COLLECTED, COLLECTED, LATER, COLLECTED, "2005-04-01", "2005-05-01")
                .build();
        IDataTable missingParent = relspec("", null, "S2", "S3");
        assertEquals(List.of("S1=2005-05-01", "S2=2005-04-01", "S3=" + COLLECTED, "S4=" + LATER),
                fired(run(reading(READ_MAX), beWithBlanks, missingParent), "$v"));
        Rule dropped = reading(
                READ_MAX.replace("mode=\"MAX\")", "mode=\"MAX\", keep_missings=false)"));
        assertEquals(List.of("S1=", "S2=", "S3=" + COLLECTED, "S4=" + LATER),
                fired(run(dropped, beWithBlanks, missingParent), "$v"));
    }


    /**
     * Row 12 (D-REGEX): {@code regex=} normalises the record side's {@code RELSPEC.PARENT} as the
     * grouped side's {@code BEREFID} — {@code S1x} pairs {@code S1}.
     */
    @Test
    void regexNormalisesTheQualifiedLeft()
    {
        IDataTable suffixed = relspec("", "S1x", "S2x", "S3x");
        assertEquals(List.of("S1=0", "S2=1", "S3=1", "S4=1"), fired(
                run(reading("record_count(" + KEY + ", regex=\"^..\")"), be(), suffixed), "$v"));
        assertEquals(List.of("S1=0", "S2=0", "S3=0", "S4=0"),
                fired(run(reading("record_count(" + KEY + ")"), be(), suffixed), "$v"),
                "control: without regex= no PARENT names a BEREFID");
    }


    /** Row 13: two qualified lefts in one rule are two keys, two memo entries, two answers. */
    @Test
    void twoQualifiedLeftsInOneRuleKeepTheirOwnAnswers()
    {
        Rule rule = loadClean(RELSPEC_ENTRY, "not empty(BEREFID)", "$a", READ_MAX, "$b",
                "read_value(BEDTC, domain=\"BE\", group=[USUBJID, {left: RELSPEC.REFID, right:"
                        + " BEREFID}], mode=\"MAX\")");
        assertEquals(
                List.of("S1=/" + COLLECTED, "S2=" + COLLECTED + "/" + COLLECTED,
                        "S3=" + COLLECTED + "/" + LATER, "S4=" + LATER + "/" + COLLECTED),
                fired(run(rule, be(), relspec()), "$a", "$b"));
    }


    /** Row 14: the literal's round trip, printed canonically left, right. */
    @Test
    void theQualifiedLeftParsesAndPrintsRoundTrip()
    {
        String text = "record_count(domain=\"BE\", group=[USUBJID, {left: RELSPEC.PARENT, right:"
                + " BEREFID}])";
        Expr parsed = CheckExpressionParser.parse(text);
        assertEquals(text, ExpressionPrinter.print(parsed));
        assertEquals(parsed, CheckExpressionParser.parse(ExpressionPrinter.print(parsed)));
        assertEquals(text,
                ExpressionPrinter.print(CheckExpressionParser
                        .parse("record_count(domain=\"BE\", group=[USUBJID, {right: BEREFID, left:"
                                + " RELSPEC.PARENT}])")));
    }


    /**
     * Row 16 (E10-R1-Q1 option (i)'s witness): a count over the rule's own joined RELSPEC, keyed by
     * this record's parent against RELSPEC's {@code REFID} and filtered to a collected parent —
     * only {@code S2}'s parent {@code S1} is collected. ⚠ Under PC1 every record counts the
     * subject's one root.
     */
    @Test
    void theParentIsRootCountKeysRelspecByTheParent()
    {
        assertEquals(List.of("S1=0", "S2=1", "S3=0", "S4=0"),
                values("record_count(domain=\"RELSPEC\", filter=(empty(PARENT)), group=[USUBJID,"
                        + " {left: RELSPEC.PARENT, right: REFID}])"));
    }

    // -----------------------------------------------------------------------
    // Row 17: the walkers see the qualified left (E6, E7)
    // -----------------------------------------------------------------------


    /**
     * Row 17 (review round 1 L8): the static MERGE_ERROR gate's names, the K5b reader test and the
     * candidate datasets see a sided qualified left as a read of {@code RELSPEC.PARENT}. No failing
     * rule exists (the qualifier is a declared entry, SK-D4, so RELSPEC is referenced anyway):
     * these direct assertions are the instrument.
     */
    @Test
    void theWalkersSeeTheQualifiedLeft()
    {
        Rule rule = loadClean(RELSPEC_ENTRY, "not empty($v)", "$v", READ_MAX);
        assertTrue(RuleRunner.referencedNames(rule).contains("RELSPEC.PARENT"),
                RuleRunner.referencedNames(rule).toString());
        Expr call = CheckExpressionParser.parse(READ_MAX);
        assertTrue(AbsentDatasetSkip.readsAny(call, rule, Set.of("RELSPEC")));
        Expr plain = CheckExpressionParser
                .parse("read_value(BEDTC, domain=\"BE\", group=[USUBJID, {left: BEREFID, right:"
                        + " BEREFID}], mode=\"MAX\")");
        assertFalse(AbsentDatasetSkip.readsAny(plain, rule, Set.of("RELSPEC")),
                "control: a plain left reads no RELSPEC");
        Rule bare = load("{\"rules\":{\"T\":{\"Core\":{\"Id\":\"T-QS\"},"
                + "\"Check\":{\"expression\":\"not empty(BEREFID)\"},\"Outcome\":{"
                + "\"Message\":\"m\",\"Output_Variables\":[\"BEREFID\"]}}}}");
        assertNull(bare.getLoadError(), bare.getLoadError());
        assertTrue(AbsentDatasetSkip.referencedDatasets(bare, call).contains("RELSPEC"),
                AbsentDatasetSkip.referencedDatasets(bare, call).toString());
    }
}
