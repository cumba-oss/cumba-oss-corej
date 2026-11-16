package net.cumba.corej.core.expr.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.report.Severity;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@link StageAChecker} on shapes its other tests do not write: the fold-probe sentence for each
 * fold, a lifted temporal call over a value of unknown shape, an ill-formed {@code num(…)} sort key
 * at each place a {@code by=} slot holds one, the condition-taking keywords, a leading-dot
 * {@code colref} name in a Filter, the {@code colref} / {@code find_vars} name walk, and the
 * Precondition pass's own claim ledger.
 */
class StageACheckerEdgesTest
{

    private static StageAReport check(Rule aRule, String aExpression)
    {
        SequencedMap<Severity, Expr> levels = new LinkedHashMap<>();
        levels.put(Severity.ERROR, CheckExpressionParser.parse(aExpression));
        return StageAChecker.check(aRule, levels);
    }


    private static StageAReport check(String aExpression)
    {
        return check(new Rule(), aExpression);
    }


    private static List<String> messages(StageAReport aReport)
    {
        return aReport.findings().stream().map(StageAFinding::message).toList();
    }


    private static List<StageAErrorKind> kinds(StageAReport aReport)
    {
        return aReport.findings().stream().map(StageAFinding::kind).distinct().toList();
    }


    private static Rule joining(String aName, String aJoinType, @Nullable String aFilter)
    {
        Rule rule = new Rule();
        MatchDataset match = new MatchDataset();
        match.setName(aName);
        match.setKeys(List.of("USUBJID"));
        match.setJoinType(aJoinType);
        if (aFilter != null)
        {
            match.setFilter(aFilter);
        }
        rule.setMatchDatasets(List.of(match));
        return rule;
    }

    // -----------------------------------------------------------------------
    // foldProbeOtherSide: the sentence names the probe's own fold
    // -----------------------------------------------------------------------


    /**
     * CI-Q7: the fold-probe finding names the probe's own case — "upper-case" for an
     * {@code upper(…)} probe, "lower-case" for a {@code lower(…)} one — both for the opposite fold
     * and for an unfolded other side.
     */
    @Test
    void theFoldProbeSentenceNamesTheProbesOwnCase()
    {
        assertEquals(List.of("the upper(…) probe is compared with the opposite fold lower(…), which"
                + " never matches upper-case text — fold both sides: upper(X) == upper(Y) (CI-Q7)"
                + " (upper(AETERM) == lower(AEDECOD))"),
                messages(check("upper(AETERM) == lower(AEDECOD)")));
        assertEquals(List.of("the lower(…) probe is compared with the opposite fold upper(…), which"
                + " never matches lower-case text — fold both sides: lower(X) == lower(Y) (CI-Q7)"
                + " (lower(AETERM) == upper(AEDECOD))"),
                messages(check("lower(AETERM) == upper(AEDECOD)")));
        assertEquals(
                List.of("the upper(…) probe is compared with AEDECOD, which is not upper-case"
                        + " by construction — fold both sides: upper(X) == upper(Y) (CI-Q7)"
                        + " (upper(AETERM) == AEDECOD)"),
                messages(check("upper(AETERM) == AEDECOD")));
        assertEquals(
                List.of("the lower(…) probe is compared with AEDECOD, which is not lower-case"
                        + " by construction — fold both sides: lower(X) == lower(Y) (CI-Q7)"
                        + " (lower(AETERM) == AEDECOD)"),
                messages(check("lower(AETERM) == AEDECOD")));
    }

    // -----------------------------------------------------------------------
    // temporalCall: a lifted call over a value of unknown shape
    // -----------------------------------------------------------------------


    /**
     * W2 E5: a lifted temporal call over a {@code $} value of unknown shape (a list or a scalar,
     * decided at evaluation) is typed unknown, as every lifted call over one is — never the scalar
     * result.
     */
    @Test
    void aLiftedTemporalCallOverAnUnknownShapeIsUnknown()
    {
        for (String call : List.of("date($x)", "earliest_possible($x)", "time($x)"))
        {
            StageAReport report = check(call + " == AESTDTC");
            assertEquals(List.of(), report.findings(), call);
            TypedExpr root = report.typedLevels().get(Severity.ERROR);
            assertNotNull(root, call);
            TypedExpr typedCall = root.children().get(0);
            assertEquals(call, net.cumba.corej.core.expr.ExpressionPrinter.print(typedCall.node()));
            assertEquals(ExprType.Unknown.UNKNOWN, typedCall.type(), call);
        }
    }

    // -----------------------------------------------------------------------
    // judgeNumericSortKey: an ill-formed num(…) key wherever a by= slot holds one
    // -----------------------------------------------------------------------


    /**
     * EL1: a {@code num(…)} sort key takes one written column; an ill-formed one is the
     * {@code PARAMETER_TYPE} finding with the one sentence — bare in the slot, as a list member,
     * inside a descriptor and inside a nested descriptor of a list member — and a well-formed one
     * is clean in every place.
     */
    @Test
    void anIllFormedNumericSortKeyIsRefusedWhereverTheSlotHoldsIt()
    {
        String[][] cases =
        {
                {
                        "by=num(upper(X))", "num(upper(X))"
                },
                {
                        "by=[num(upper(X))]", "num(upper(X))"
                },
                {
                        "by=asc(num(upper(X)))", "asc(num(upper(X)))"
                },
                {
                        "by=[asc(num(upper(X)))]", "asc(num(upper(X)))"
                },
                {
                        "by=[asc(asc(num(upper(X))))]", "asc(num(upper(X)))"
                },
                {
                        "by=[desc(num($c))]", "desc(num($c))"
                }
        };
        for (String[] c : cases)
        {
            String expression = "is_sorted_by(ORD, " + c[0] + ", within=USUBJID)";
            assertEquals(List.of(new StageAFinding(StageAErrorKind.PARAMETER_TYPE,
                    "Check (ERROR): is_sorted_by sort key " + c[1]
                            + " takes one written column — write num(COL) (" + expression + ")")),
                    check(expression).findings(), c[0]);
        }
        for (String clean : List.of("by=num(ORD)", "by=[num(ORD)]", "by=[asc(num(ORD))]",
                "by=[asc(asc(num(ORD)))]"))
        {
            assertEquals(List.of(),
                    check("is_sorted_by(ORD, " + clean + ", within=USUBJID)").findings(), clean);
        }
    }

    // -----------------------------------------------------------------------
    // isBooleanKeyword: a BOOLEAN-declared keyword takes the bare flag
    // -----------------------------------------------------------------------


    /**
     * CJ-2 C3 (D88b): a bare join-match flag at a keyword whose parameter the registry declares
     * BOOLEAN ({@code keep_missings=}) stands where a boolean is expected; at a keyword of another
     * type ({@code within=}) it is a value read, the {@code MATCHED_FLAG_INVALID} finding.
     */
    @Test
    void aBareFlagIsABooleanOnlyAtABooleanDeclaredKeyword()
    {
        Rule rule = joining("AE", "left", null);
        assertEquals(List.of(), kinds(
                check(rule, "record_count(group=[USUBJID], keep_missings=AE._matched_) > 0")));
        assertEquals(List.of(StageAErrorKind.MATCHED_FLAG_INVALID),
                kinds(check(rule, "is_sorted_by(ORD, by=[USUBJID], within=AE._matched_)")));
    }

    // -----------------------------------------------------------------------
    // checkWrittenColrefInFilter: a qualifier is text BEFORE a first dot
    // -----------------------------------------------------------------------


    /**
     * A written dotted {@code colref} name in a Filter is the left-side reference; a name whose
     * only dot is its first character carries no qualifier and is no left-side reference.
     */
    @Test
    void aLeadingDotColrefNameInAFilterIsNoLeftSideReference()
    {
        assertEquals(List.of(StageAErrorKind.FILTER_LEFT_REFERENCE),
                kinds(check(joining("AE", "left", "colref(\"DM.AETERM\") == \"x\""),
                        "not empty(AE.AETERM)")));
        assertEquals(List.of(), kinds(check(joining("AE", "left", "colref(\".AETERM\") == \"x\""),
                "not empty(AE.AETERM)")));
        assertEquals(List.of(),
                kinds(check(joining("AE", "left", "colref([\".AETERM\", \"AESEV\"]) == \"x\""),
                        "not empty(AE.AETERM)")));
    }

    // -----------------------------------------------------------------------
    // collectDynamicNames: the colref / find_vars name walk
    // -----------------------------------------------------------------------


    /**
     * H2: a {@code colref} / {@code find_vars} name whose qualifier is statically known is judged
     * as the authored {@code DS.X} — a plain {@code find_vars} name included, a regex
     * {@code find_vars} name not — and a name with no static text (a computed {@code colref}) is
     * walked past without a finding.
     */
    @Test
    void theDynamicNameWalkJudgesStaticQualifiersOnly()
    {
        String undeclared = "the column name AE.AETERM (a colref / find_vars argument) references"
                + " no Match_Datasets entry named AE";
        StageAReport findVars = check("find_vars(\"AE.AETERM\") == [\"x\"]");
        assertEquals(List.of(StageAErrorKind.DOTTED_REF_UNDECLARED), kinds(findVars));
        assertTrue(messages(findVars).get(0).startsWith(undeclared), messages(findVars).get(0));
        StageAReport colref = check("colref(\"AE.AETERM\") == \"x\"");
        assertEquals(List.of(StageAErrorKind.DOTTED_REF_UNDECLARED), kinds(colref));
        assertEquals(List.of(), check("colref(upper(AETERM)) == \"x\"").findings());
        assertEquals(List.of(), check("colref(concat(AETERM, \".X\")) == \"x\"").findings());
        assertFalse(kinds(check("find_vars(\"/AE.AETERM/\") == [\"x\"]"))
                .contains(StageAErrorKind.DOTTED_REF_UNDECLARED));
    }

    // -----------------------------------------------------------------------
    // runAndApplyPrecondition: the Precondition pass claims its own nodes
    // -----------------------------------------------------------------------


    /**
     * r2 F1: the Precondition pass judges its own tree with a fresh claim ledger — a list literal a
     * binding's splice slot claimed at load, and the name-list reference inside it, are refused
     * when the Precondition reads the very same nodes in a value position, exactly as a freshly
     * written copy of them is.
     */
    @Test
    void thePreconditionPassClaimsOnlyItsOwnSpliceSlots() throws IOException
    {
        String json = "{\"rules\":{\"T\":{\"Core\":{\"Id\":\"T\"},\"Sensitivity\":\"Dataset\","
                + "\"Bindings\":[{\"name\":\"$k\",\"expression\":\"[STUDYID]\"},"
                + "{\"name\":\"$n\",\"expression\":\"record_count(group=[$k, USUBJID])\"}],"
                + "\"Check\":{\"expression\":\"$n > 0\"},\"Outcome\":{\"Message\":\"m\"}}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("T");
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        Expr.Call count = (Expr.Call) rule.compiledBinding("$n").expression();
        Expr shared = count.kwargs().get("group");
        assertTrue(shared instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST,
                String.valueOf(shared));
        Expr.Binary precondition = new Expr.Binary(Expr.BinOp.IN,
                new Expr.Ref("AETERM", OperandKind.COLUMN), shared);
        List<StageAErrorKind> sharedKinds = kinds(
                StageAChecker.runAndApplyPrecondition(rule, precondition));
        Rule fresh = RulePackageLoader.loadFromString(json).getRules().get("T");
        assertNotNull(fresh);
        List<StageAErrorKind> freshKinds = kinds(StageAChecker.runAndApplyPrecondition(fresh,
                CheckExpressionParser.parse("AETERM in [$k, USUBJID]")));
        assertTrue(freshKinds.contains(StageAErrorKind.HETEROGENEOUS_LIST),
                String.valueOf(freshKinds));
        assertTrue(freshKinds.contains(StageAErrorKind.PARAMETER_TYPE), String.valueOf(freshKinds));
        assertEquals(freshKinds, sharedKinds);
    }
}
