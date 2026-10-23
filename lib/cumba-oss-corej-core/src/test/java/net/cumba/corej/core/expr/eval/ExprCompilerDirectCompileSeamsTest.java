package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.RealTables;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.RuleDefinitionException;
import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;

/**
 * The compiler's own refusals for a call compiled OUTSIDE the loader's seam pass — a
 * {@code Match_Datasets} Filter at run time, a hand-built expression (Pack CJ-2 W1: the survivors
 * in {@link ExprCompiler} whose every test went through the loader, which refuses first). Each case
 * compiles the parsed expression directly ({@link NativeExprEvaluator#evaluate}, over a table with
 * no row, so only a compile-time refusal can throw) and asserts the compiler's own text.
 */
class ExprCompilerDirectCompileSeamsTest
{

    private static EvaluationContext noRows()
    {
        return EvaluationContext.builder().table(RealTables.of("AE").str("USUBJID").build())
                .build();
    }


    private static String compileError(String text)
    {
        Expr e = CheckExpressionParser.parse(text);
        ExpressionException error = assertThrows(ExpressionException.class,
                () -> NativeExprEvaluator.evaluate(e, noRows()), text);
        return String.valueOf(error.getMessage());
    }


    /**
     * {@code rejectRetiredOrdering}: the retired {@code ordering=} of the single-key readers is the
     * loader's hint here too, on both compiler arms that read a sort key.
     */
    @Test
    void theRetiredOrderingIsRefusedWithItsHint()
    {
        for (String[] pair : List.of(new String[]
        {
                "is_last_in_group(ordering=AESEQ, group=[USUBJID])", "is_last_in_group"
        }, new String[]
        {
                "empty_within_except_last_row(AEENDTC, USUBJID, ordering=AESEQ)",
                "empty_within_except_last_row"
        }))
        {
            String error = compileError(pair[0]);
            assertTrue(error.contains(pair[1] + ": ordering= is retired — write by=AESEQ (the same"
                    + " one ascending key)"), error);
        }
    }


    /**
     * {@code rejectKeepMissingsWithoutWithin} / {@code rejectIsSortedByWithinSize} on the compiler
     * arms (Pack CJ-2 W3): the loader refuses the same calls first (its inline-call-shape pass), so
     * only a direct compile reaches the compiler's twin — a {@code keep_missings=} with no
     * {@code within=} on both grouped readers, and an {@code is_sorted_by} {@code within=} of two
     * columns.
     */
    @Test
    void keepMissingsWithoutWithinAndATwoColumnWithinAreRefusedByTheCompiler()
    {
        for (String[] pair : List.of(new String[]
        {
                "has_multiple_values_for(A, K, keep_missings=true)", "has_multiple_values_for"
        }, new String[]
        {
                "not is_sorted_by(A, keep_missings=true)", "is_sorted_by"
        }))
        {
            String error = compileError(pair[0]);
            assertTrue(
                    error.contains("`keep_missings` on " + pair[1]
                            + " requires `within=`; with no grouping key it would have no effect"),
                    error);
        }
        String within = compileError("not is_sorted_by(A, within=[B, C])");
        assertTrue(
                within.contains(
                        "is_sorted_by's within= takes one column (or a one-element list), not "),
                within);
    }


    /**
     * {@code rejectPositionalKeywordOnly}: the keyword spelling it names prints a literal as its
     * value and anything else — a list literal, a column — as written.
     */
    @Test
    void aPositionalKeywordOnlyArgumentIsNamedAsWritten()
    {
        String literal = compileError("has_multiple_values_for(A, K, \"W\")");
        assertTrue(
                literal.contains("`within` on has_multiple_values_for is read by keyword only —"
                        + " write within=W; a positional within was bound and then ignored"),
                literal);
        String list = compileError("has_multiple_values_for(A, K, W, [true])");
        assertTrue(list.contains("`within`, `keep_missings` on has_multiple_values_for are read by"
                + " keyword only — write within=W, keep_missings=[true];"), list);
    }


    /**
     * {@code rejectLiteralColumnArguments}: a quoted name at a trailing collector of column
     * references ({@code tuple}'s {@code columns}) is refused as at the leading slots.
     */
    @Test
    void aQuotedNameAtAColumnCollectorIsRefused()
    {
        String error = compileError("tuple(A, B, \"C\") == \"x\"");
        assertTrue(error.contains("argument 'columns' of 'tuple' takes a column reference, not the"
                + " literal C — a quoted name is a string, never a column"), error);
    }


    /**
     * {@code validateRegistryCall} on a path stage A never walks ({@code stageAJudged = false}): a
     * bare-name list at an elementwise function's lifted parameter is stage A's hint; stage A's own
     * path leaves it to stage A.
     */
    @Test
    void aBareNameListAtTheLiftedParameterIsTheHintWhereStageADoesNotJudge()
    {
        Expr.Call call = (Expr.Call) CheckExpressionParser.parse("upper([A, B])");
        RuleDefinitionException error = assertThrows(RuleDefinitionException.class,
                () -> ExprCompiler.validateRegistryCall(call, false));
        assertEquals("[A, B] is a list of column names; to read their values write values([A, B])",
                error.getMessage());
        ExprCompiler.validateRegistryCall(call, true);
        ExprCompiler.validateRegistryCall((Expr.Call) CheckExpressionParser.parse("upper(A)"),
                false);
    }

    // ------------------------------------------------------------------
    // Pack CJ-2 W4 — the compiler's message texts on the direct-compile seam
    // ------------------------------------------------------------------


    /**
     * {@code keyVariablePlan}: a non-string member of the {@code key_variable=} candidate list is
     * named as the literal it is, never as the AST node's {@code toString}.
     */
    @Test
    void aNonStringKeyVariableCandidateIsNamedAsTheLiteral()
    {
        String error = compileError(
                "referenced_key_is_unique(RDOMAIN, key_variable=[\"ASEQ\", 1]) == false");
        // the number is matched as either spelling: today the literal renders as 1.0, which is
        // cj2-main-bugs.md C38 (lit.value() bypasses canonicalNumberText) - not pinned
        assertTrue(java.util.regex.Pattern.compile(".*argument 'key_variable' of"
                + " 'referenced_key_is_unique' takes a column name or a list of candidate names as"
                + " strings, not the literal 1(\\.0)? at a member").matcher(error).matches(),
                error);
    }


    /** {@code compileCodelistDecode}: a qualified name is refused naming its bare spelling. */
    @Test
    void aQualifiedCodelistDecodeNameIsRefusedNamingTheBareSpelling()
    {
        RuleDefinitionException error = assertThrows(RuleDefinitionException.class,
                () -> NativeExprEvaluator.evaluate(
                        CheckExpressionParser.parse("codelist_decode(\"DM.SEX\") == \"Male\""),
                        noRows()));
        assertEquals("codelist_decode(DM.SEX) reads the Define-XML codelist of a column of the"
                + " dataset under evaluation: write it bare (SEX), never qualified — a joined"
                + " dataset's define metadata is not served", error.getMessage());
    }


    /**
     * {@code boundConditionPlan}: a raw variable read as a condition that holds a value of another
     * type is the rule's ERROR naming the type and the 1-based row.
     */
    @Test
    void aBoundConditionHoldingANonBooleanNamesItsTypeAndRow()
    {
        EvaluationContext ctx = EvaluationContext.builder()
                .table(RealTables.of("AE").str("USUBJID", "S1", "S2").build())
                .variables(java.util.Map.of("$b", "x")).build();
        ExpressionException error = assertThrows(ExpressionException.class,
                () -> NativeExprEvaluator.evaluate(CheckExpressionParser.parse("$b"), ctx));
        assertTrue(
                error.getMessage().endsWith(
                        "the binding $b is read as a boolean condition but holds String at row 1"),
                error.getMessage());
    }


    /**
     * {@code resolveDomainPrefixForName}: an unresolved {@code --} name at evaluation names the
     * rule, or {@code ?} when the context carries none (D77b).
     */
    @Test
    void anUnresolvedDomainPrefixNameNamesTheRuleOrAQuestionMark()
    {
        EvaluationContext named = EvaluationContext.builder()
                .table(RealTables.of("AE").str("USUBJID").build()).ruleId("CORE-000001").build();
        String tail = "] unresolved '--' name '--TERM' reached the evaluator — the bind-time"
                + " specialisation stage (RuleSpecialiser) must resolve every domain-prefix"
                + " wildcard (D77b)";
        ExpressionException withId = assertThrows(ExpressionException.class,
                () -> ExprCompiler.resolveDomainPrefixForName("--TERM", named));
        assertEquals("[CORE-000001" + tail, withId.getMessage());
        ExpressionException withoutId = assertThrows(ExpressionException.class,
                () -> ExprCompiler.resolveDomainPrefixForName("--TERM", noRows()));
        assertEquals("[?" + tail, withoutId.getMessage());
        assertEquals("AETERM", ExprCompiler.resolveDomainPrefixForName("AETERM", noRows()));
    }


    /**
     * A dotted {@code SUPP--.X} with a column half is the unresolved {@code --} name (D77b). The
     * trailing-dot spelling {@code SUPP--.} is deliberately not asserted: no ruling decides it yet
     * (CJ-2 W7 review H2), so the MATH row of {@code isDottedDomainPrefixReference} stays LEFT.
     */
    @Test
    void aDottedDomainPrefixWithAColumnHalfIsTheUnresolvedName()
    {
        assertThrows(ExpressionException.class,
                () -> ExprCompiler.resolveDomainPrefixForName("SUPP--.QVAL", noRows()),
                "the D77b shape");
    }
}
