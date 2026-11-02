package net.cumba.corej.core.expr.convert;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ExpressionPrinter;
import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;

/**
 * {@link BindingInliner#inline(Expr, Map)} and {@link BindingInliner#inlineNameSlotBindings} on the
 * shapes their node-kind gates select (Pack CJ-2 W3, the KIND survivors): a list literal whose
 * member changes is rebuilt, and a condition binding compared to a boolean literal reads as the
 * condition (or its negation) under {@code ==} / {@code !=} only — any other operator inlines the
 * condition as an operand.
 */
class BindingInlinerTest
{

    private static final Map<String, Expr> COMPILED = Map.of("$b",
            CheckExpressionParser.parse("AETERM == \"x\""), "$v",
            CheckExpressionParser.parse("upper(AETERM)"));

    private static String inlined(String text)
    {
        return ExpressionPrinter
                .print(BindingInliner.inline(CheckExpressionParser.parse(text), COMPILED));
    }


    private static String printed(String text)
    {
        return ExpressionPrinter.print(CheckExpressionParser.parse(text));
    }


    @Test
    void aListLiteralWhoseMemberIsABindingIsRebuiltInlined()
    {
        assertEquals(printed("AESEV in [upper(AETERM), \"b\"]"), inlined("AESEV in [$v, \"b\"]"));
        assertEquals(printed("AESEV in [\"a\", \"b\"]"), inlined("AESEV in [\"a\", \"b\"]"),
                "nothing to inline: the list as written");
    }


    @Test
    void aConditionBindingAgainstABooleanLiteralReadsAsTheConditionUnderEqualityOnly()
    {
        String condition = printed("AETERM == \"x\"");
        String negation = ExpressionPrinter
                .print(new Expr.Not(CheckExpressionParser.parse("AETERM == \"x\"")));
        assertEquals(condition, inlined("$b == true"), "== true");
        assertEquals(condition, inlined("$b != false"), "!= false");
        assertEquals(negation, inlined("$b == false"), "== false");
        assertEquals(negation, inlined("true != $b"), "the literal on the left");
        assertEquals(
                ExpressionPrinter.print(new Expr.Binary(Expr.BinOp.LT,
                        CheckExpressionParser.parse("AETERM == \"x\""),
                        new Expr.Lit(Expr.LitKind.BOOL, true))),
                inlined("$b < true"), "another operator: the condition is an operand");
    }


    /**
     * A sort descriptor at a strict column slot (Pack CJ-2 W5, the RETVAL survivors of
     * {@code boundColumn} / {@code boundSortKey}): {@code asc($c)} / {@code desc($c)} with a column
     * binding takes the bound column as its key — written alone or as a list member — and a
     * descriptor over a computed binding is left as written.
     */
    @Test
    void aSortDescriptorAtAStrictSlotTakesTheBoundColumn()
    {
        Map<String, Expr> bound = Map.of("$c", CheckExpressionParser.parse("SESTDTC"), "$u",
                CheckExpressionParser.parse("upper(SESTDTC)"));
        assertEquals(printed("not is_sorted_by(SESEQ, by=[asc(SESTDTC)], within=USUBJID)"),
                ExpressionPrinter.print(BindingInliner.inlineNameSlotBindings(CheckExpressionParser
                        .parse("not is_sorted_by(SESEQ, by=[asc($c)], within=USUBJID)"), bound)));
        assertEquals(printed("not is_sorted_by(SESEQ, by=desc(SESTDTC), within=USUBJID)"),
                ExpressionPrinter.print(BindingInliner.inlineNameSlotBindings(CheckExpressionParser
                        .parse("not is_sorted_by(SESEQ, by=desc($c), within=USUBJID)"), bound)));
        assertEquals(printed("not is_sorted_by(SESEQ, by=desc($u), within=USUBJID)"),
                ExpressionPrinter
                        .print(BindingInliner.inlineNameSlotBindings(
                                CheckExpressionParser.parse(
                                        "not is_sorted_by(SESEQ, by=desc($u), within=USUBJID)"),
                                bound)),
                "a computed binding is not moved");
    }


    @Test
    void aNameSlotInsideAListLiteralTakesTheBoundName()
    {
        Map<String, Expr> bound = Map.of("$c", new Expr.Lit(Expr.LitKind.STRING, "AETERM"));
        assertEquals(printed("AESEV in [colref(\"AETERM\"), \"y\"]"),
                ExpressionPrinter.print(BindingInliner.inlineNameSlotBindings(
                        CheckExpressionParser.parse("AESEV in [colref($c), \"y\"]"), bound)));
    }


    /**
     * A binding read ONLY under a keyword argument is inlined too: the call is rebuilt although
     * none of its positional arguments changed; a call whose keyword arguments read no binding is
     * kept as it was (CJ-2 W6).
     */
    @Test
    void aBindingUnderAKeywordArgumentOnlyIsInlined()
    {
        assertEquals(printed("record_count(group=[USUBJID], filter=(upper(AETERM) == \"X\")) > 1"),
                inlined("record_count(group=[USUBJID], filter=($v == \"X\")) > 1"));
        assertEquals(printed("is_unique(AETERM, by=upper(AETERM))"),
                inlined("is_unique(AETERM, by=$v)"));
        assertEquals(printed("is_unique(AETERM, by=AESEV)"),
                inlined("is_unique(AETERM, by=AESEV)"));
    }


    /**
     * Engine-language terminal review A L3: the sort-key-list inliner declines a list literal whose
     * members are not expressions (a synthetic literal holding raw strings) — it cast each member
     * blind and threw a {@code ClassCastException}; a list of expressions it still reads.
     */
    @Test
    void theSortKeyListInlinerDeclinesAListOfRawValues()
    {
        Map<String, Expr> bound = Map.of("$order", CheckExpressionParser.parse("[asc(USUBJID)]"));
        org.junit.jupiter.api.Assertions.assertNull(BindingInliner.sortKeyListInline(
                new Expr.Lit(Expr.LitKind.LIST, java.util.List.of("USUBJID")), bound));
        assertEquals(printed("[asc(USUBJID), asc(ORD)]"),
                ExpressionPrinter
                        .print(java.util.Objects.requireNonNull(BindingInliner.sortKeyListInline(
                                CheckExpressionParser.parse("[$order, asc(ORD)]"), bound))),
                "control: a member binding is flattened");
    }
}
