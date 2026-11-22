package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.JoinLookup;
import net.cumba.corej.core.exec.RuleSpecialiser;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * Engine gap EG-CG-W5R-2: the fold census ({@link FoldCapability#absentTrueCapable} on
 * {@link FoldCapability#censusContext}) counts a GATED qualified column of a joined dataset
 * ({@code Requirements.Variables.All: DS.DSUSCHFL:C}) as present — exactly as
 * {@link FoldCapability#mayAbsentFold} and the load-time {@link FoldCapability#refusals} do — and
 * an UNGATED qualified column, of that dataset or of another, as absent. Before the fix the census
 * context carried no join, so the level calculus read every qualified name absent and the census
 * demanded a {@code Message_Folded} key the loader refuses ({@code COREJ-SEND-0962}'s released
 * shape, {@code DS.DSUSCHFL != "Y"} under a {@code DS.DSUSCHFL} gate).
 *
 * <p>
 * The census table is built as the corpus coverage lint builds it: the bare gated columns only
 * ({@code MessageFoldedCoverageLintTest.classify}) — the qualified ones come from the context.
 * </p>
 */
class FoldCapabilityJoinedGateTest
{

    /** The census prefix and the anchor column no rule reads (as the corpus lint uses them). */
    private static final String PREFIX = "DD";

    private static final String ANCHOR = "ZZZCENSUS";

    private static final String FOLDED = ",\"Message_Folded\":\"folded\"";

    /**
     * A Record rule on DD joining DS and DM by USUBJID (each key declared), its gate
     * {@code USUBJID} plus {@code gated} qualified entries (JSON strings, comma-separated), the
     * given Check and Outcome extras.
     */
    private static Rule rule(String gated, String check, String outcomeExtra) throws IOException
    {
        String json = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"T-FCJ\"},"
                + "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"DD\"]}},"
                + "\"Requirements\":{\"Variables\":{\"All\":[\"USUBJID\"" + gated + "],"
                + "\"All_Or_None\":[[\"USUBJID\",\"DS.USUBJID\"],[\"USUBJID\",\"DM.USUBJID\"]]}},"
                + "\"Match_Datasets\":[{\"Name\":\"DS\",\"Keys\":[\"USUBJID\"]},"
                + "{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"]}]," + "\"Check\":{\"expression\":\""
                + check + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]" + outcomeExtra
                + "}}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("x");
        assertNotNull(rule, "the fixture must bind");
        return rule;
    }


    /**
     * A Record rule on {@code domain} with the given Requirements and Match_Datasets JSON members
     * (each ending in a comma, or empty) and Check — the free-form fixture of the RV-FOLD cases.
     */
    private static Rule ruleOf(String domain, String requirements, String matches, String check)
        throws IOException
    {
        String json = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"T-FCJ\"},"
                + "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"" + domain
                + "\"]}}," + requirements + matches + "\"Check\":{\"expression\":\"" + check
                + "\"}," + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("x");
        assertNotNull(rule, "the fixture must bind");
        return rule;
    }


    private static Rule specialised(Rule rule)
    {
        return Objects.requireNonNull(RuleSpecialiser.specialise(rule, null, PREFIX));
    }


    /** The census context exactly as the corpus lint builds it: bare gated columns only. */
    private static EvaluationContext census(Rule spec)
    {
        MockTable table = MockTable.of().name(PREFIX).col(ANCHOR, "v");
        for (String gated : FoldCapability.guaranteedPresent(spec, PREFIX))
        {
            if (!gated.equalsIgnoreCase(ANCHOR) && gated.indexOf('.') < 0)
            {
                table.col(gated, "v");
            }
        }
        return FoldCapability.censusContext(spec, table.build(), PREFIX);
    }


    private static FoldCapability.AbsentFoldCensus censusOf(Rule rule)
    {
        Rule spec = specialised(rule);
        return FoldCapability.absentTrueCapable(spec, census(spec));
    }


    @Test
    void aGatedQualifiedColumnIsPresentInTheCensusAsTheLoaderCountsIt() throws IOException
    {
        // COREJ-SEND-0962's released shape (W5-SEND-R B5): the DSDECOD guard gone
        Rule rule = rule(",\"DS.DSUSCHFL:C\"", "DS.DSUSCHFL != \\\"Y\\\"", "");
        assertNull(rule.getLoadError(), rule.getLoadError());
        assertFalse(FoldCapability.mayAbsentFold(rule), "the gate guarantees DS.DSUSCHFL");
        FoldCapability.AbsentFoldCensus c = censusOf(rule);
        assertFalse(c.capable(), "the census must not fold a column the gate guarantees: " + c);
        assertEquals(Set.of(), c.absentLeafColumns());
        // the loader's side of the same question: the key is refused (a)
        Rule keyed = rule(",\"DS.DSUSCHFL:C\"", "DS.DSUSCHFL != \\\"Y\\\"", FOLDED);
        String error = keyed.getLoadError();
        assertNotNull(error, "the loader refuses Message_Folded on this rule");
        assertTrue(error.contains("can never fold or collapse"), error);
    }


    @Test
    void anUngatedQualifiedColumnOfTheGatedDatasetStillFolds() throws IOException
    {
        // the twin: DS carries a gated column, yet DSXFL is not gated — absent, decided TRUE
        Rule rule = rule(",\"DS.DSUSCHFL:C\"", "DS.DSXFL != \\\"Y\\\"", FOLDED);
        assertNull(rule.getLoadError(), rule.getLoadError());
        assertTrue(FoldCapability.mayAbsentFold(rule));
        FoldCapability.AbsentFoldCensus c = censusOf(rule);
        assertTrue(c.capable(), "an ungated column of a gated dataset is absent: " + c);
        assertEquals(Set.of("DS.DSXFL"), c.absentLeafColumns());
        // both together: the absent one decides the Or alone
        FoldCapability.AbsentFoldCensus or = censusOf(rule(",\"DS.DSUSCHFL:C\"",
                "DS.DSUSCHFL != \\\"Y\\\" or DS.DSXFL != \\\"Y\\\"", ""));
        assertTrue(or.capable(), or.toString());
        assertEquals(Set.of("DS.DSXFL"), or.absentLeafColumns());
        // and the And: the gated read stays undecided, so no absent fold TRUE
        FoldCapability.AbsentFoldCensus and = censusOf(rule(",\"DS.DSUSCHFL:C\"",
                "DS.DSUSCHFL != \\\"Y\\\" and DS.DSXFL != \\\"Y\\\"", ""));
        assertFalse(and.capable(), and.toString());
    }


    @Test
    void aQualifiedColumnOfADatasetWithNoGatedColumnStillFolds() throws IOException
    {
        // DM is joined but nothing of it is gated: no part, its columns absent as before
        Rule rule = rule(",\"DS.DSUSCHFL:C\"", "DM.ARMNRS != \\\"X\\\"", FOLDED);
        assertNull(rule.getLoadError(), rule.getLoadError());
        FoldCapability.AbsentFoldCensus c = censusOf(rule);
        assertTrue(c.capable(), c.toString());
        assertEquals(Set.of("DM.ARMNRS"), c.absentLeafColumns());
        // and with no qualified gate at all the census is the one it always was
        FoldCapability.AbsentFoldCensus plain = censusOf(rule("", "DS.DSUSCHFL != \\\"Y\\\"", ""));
        assertTrue(plain.capable(), "an ungated qualified column folds: " + plain);
    }


    @Test
    void theCensusContextServesExactlyTheGatedColumnsIgnoringCase() throws IOException
    {
        Rule spec = specialised(
                rule(",\"DS.DSUSCHFL:C\",\"ds.dsstresc\"", "DS.DSUSCHFL != \\\"Y\\\"", ""));
        EvaluationContext ctx = census(spec);
        assertEquals(Set.of("DS"), Set.copyOf(ctx.joins().keySet()));
        JoinLookup ds = Objects.requireNonNull(ctx.joins().get("ds"), "matched ignoring case");
        assertFalse(ds.lacksColumnOnEveryRow("DSUSCHFL"));
        assertFalse(ds.lacksColumnOnEveryRow("DSSTRESC"), "the gate's spelling is not the read's");
        assertTrue(ds.lacksColumnOnEveryRow("DSXFL"));
        assertEquals(BroadcastFold.BindColumnLevel.ROW,
                BroadcastFold.bindColumnLevel("DS.DSUSCHFL", ctx));
        assertEquals(BroadcastFold.BindColumnLevel.ROW,
                BroadcastFold.bindColumnLevel("Ds.dsUschfl", ctx));
        assertEquals(BroadcastFold.BindColumnLevel.DATASET_ABSENT,
                BroadcastFold.bindColumnLevel("DS.DSXFL", ctx));
        assertEquals(BroadcastFold.BindColumnLevel.DATASET_ABSENT,
                BroadcastFold.bindColumnLevel("DM.ARMNRS", ctx));
        // the presence facts read the same parts: decided, not enumerated
        assertEquals(BroadcastFold.Verdict.TRUE, BroadcastFold
                .fold(CheckExpressionParser.parse("var_exists(DS.DSUSCHFL)"), ctx, false));
        assertEquals(BroadcastFold.Verdict.FALSE, BroadcastFold
                .fold(CheckExpressionParser.parse("var_exists(DS.DSXFL)"), ctx, false));
        // an absent column of a part answers the rule-expected default, as the merged view does
        IDataValue absent = ds.lookupValue(ctx.getTable(), 0, "DSXFL", false);
        assertEquals("", absent.getValueAsString());
        assertFalse(absent.isMissingOrInvalid());
        assertEquals(MissingValue.MIS, ds.lookupValue(ctx.getTable(), 0, "DSXFL", true).getValue());
        // a value or the metadata of a gated column is never the census's to invent
        assertThrows(UnsupportedOperationException.class,
                () -> ds.lookupValue(ctx.getTable(), 0, "DSUSCHFL", false));
        assertThrows(UnsupportedOperationException.class, () -> ds.columnMeta("DSUSCHFL"));
        assertNull(ds.columnMeta("DSXFL"));
        assertTrue(ds.hasColumn(ctx.getTable(), 0, "dsuschfl"));
        assertFalse(ds.hasColumn(ctx.getTable(), 0, "DSXFL"));
        assertEquals("DS", ds.getDatasetName());
        // a bare name still binds from the primary alone: no SUPP qualifier is served
        assertNull(ctx.suppQualifier("DSUSCHFL"));
        assertEquals(BroadcastFold.BindColumnLevel.DATASET_ABSENT,
                BroadcastFold.bindColumnLevel("DSUSCHFL", ctx));
    }


    @Test
    void aGatedQualifierNoMatchDatasetsEntryDeclaresGetsNoPart() throws IOException
    {
        // RV-FOLD MED-1: TA is gated and required as a dataset, never joined — at run time
        // TA.TAETORD has no join and reads the not-supplied marker, so the census keeps it absent
        // (the direction that demands the key)
        Rule rule = ruleOf("SE",
                "\"Requirements\":{\"Variables\":{\"All\":[\"USUBJID\",\"TA.TAETORD\"]},"
                        + "\"Datasets\":[\"TA\"]},",
                "", "TA.TAETORD != \\\"1\\\"");
        Rule spec = specialised(rule);
        EvaluationContext ctx = census(spec);
        assertEquals(List.of(), List.copyOf(ctx.joins().keySet()), "no part for an undeclared TA");
        assertEquals(BroadcastFold.BindColumnLevel.DATASET_ABSENT,
                BroadcastFold.bindColumnLevel("TA.TAETORD", ctx));
        FoldCapability.AbsentFoldCensus c = FoldCapability.absentTrueCapable(spec, ctx);
        assertTrue(c.capable(), "an undeclared qualifier's gated column stays absent: " + c);
        assertEquals(Set.of("TA.TAETORD"), c.absentLeafColumns());
    }


    @Test
    void aQualifiedFindVarsOverAPartIsUndecidedNotThrown() throws IOException
    {
        // RV-FOLD LOW-1: a part knows only its gated columns, so enumerating ADSL's columns is
        // data — the leaf is undecided, never evaluated against the part's column list
        Rule rule = ruleOf("ADAE",
                "\"Requirements\":{\"Variables\":{\"All\":[\"USUBJID\",\"ADSL.TRTSEQP\"],"
                        + "\"All_Or_None\":[[\"USUBJID\",\"ADSL.USUBJID\"]]}},",
                "\"Match_Datasets\":[{\"Name\":\"ADSL\",\"Keys\":[\"USUBJID\"]}],",
                "count(find_vars(\\\"ADSL.TRTxxP\\\")) > APERIOD");
        assertNull(rule.getLoadError(), rule.getLoadError());
        Rule spec = specialised(rule);
        EvaluationContext ctx = census(spec);
        assertEquals(Set.of("ADSL"), Set.copyOf(ctx.joins().keySet()));
        FoldCapability.AbsentFoldCensus c = FoldCapability.absentTrueCapable(spec, ctx);
        assertFalse(c.capable(), "the enumeration over ADSL's part is undecided: " + c);
    }


    @Test
    void aRuleWithNoQualifiedGateGetsNoJoin() throws IOException
    {
        Rule spec = specialised(rule("", "DS.DSUSCHFL != \\\"Y\\\"", ""));
        EvaluationContext ctx = census(spec);
        assertEquals(List.of(), List.copyOf(ctx.joins().keySet()));
        assertNull(ctx.getMergedView(), "no part, no view");
    }
}
