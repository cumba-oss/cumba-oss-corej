package net.cumba.corej.core.expr.eval;

import static net.cumba.corej.core.NoCheckAssertions.NEUTRAL_CHECK;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.stream.Stream;
import net.cumba.corej.core.ExprNesting;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.model.Rule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * {@link ListOperandLevel}'s two walks judge a per-row operand wherever it stands (Pack CJ-2 W1,
 * the WALK survivors of {@code firstRefusal} and {@code filterReferences}): the loader's level seam
 * ({@link ListOperandLevel#firstRefusal}) finds a per-row set-function operand under every
 * composite and inside a list literal, and a {@code $}-reference inside a {@code filter=} is judged
 * under every composite, as either operand of a comparison, as a list item, as a call argument and
 * as a keyword argument. Each test asserts the SAME refusal for every placement
 * ({@link ExprNesting}) as for the construct written alone.
 */
class ListOperandLevelTest
{

    private static final String WHERE = "the Check";

    /** A per-row operand of a set function: {@code $p} reads {@code FLAG} per row. */
    private static final String PER_ROW_MINUS = "minus($p, [\"A\"])";

    /** The neutral condition inside a {@code filter=}: the target table's column, no {@code $}. */
    private static final String FILTER_NEUTRAL = "TSVAL == \"x\"";

    /**
     * A rule whose binding {@code $p} is per row ({@code FLAG}); its Check reads none of the walked
     * expressions — the walks are asked directly.
     */
    private static Rule rule() throws IOException
    {
        String json = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"T-LOL\"},"
                + "\"Bindings\":[{\"name\":\"$p\",\"expression\":\"FLAG\"}],"
                + "\"Check\":{\"expression\":\"" + ExprNesting.json(NEUTRAL_CHECK) + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[]}}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("x");
        assertNotNull(rule, "the fixture must bind");
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private static Expr parse(String text)
    {
        return CheckExpressionParser.parse(text);
    }


    static Stream<ExprNesting.Placed> setOperandPlacements()
    {
        return ExprNesting.operand(PER_ROW_MINUS, "AETERM", NEUTRAL_CHECK).stream();
    }


    /**
     * The control: written alone, the per-row operand is the set function's level refusal.
     */
    @Test
    void aPerRowSetOperandAloneIsTheLevelRefusal() throws IOException
    {
        assertEquals(ListOperandLevel.refusal("minus", WHERE, parse("$p")),
                ListOperandLevel.firstRefusal(parse(PER_ROW_MINUS), rule(), WHERE));
    }


    /**
     * The loader's twin of stage A's walk descends into every composite and into a list literal's
     * items ({@code firstRefusal}'s {@code LIST} arm).
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("setOperandPlacements")
    void aPerRowSetOperandIsRefusedWhereverItStands(ExprNesting.Placed placed) throws IOException
    {
        Rule rule = rule();
        assertEquals(ListOperandLevel.firstRefusal(parse(PER_ROW_MINUS), rule, WHERE),
                ListOperandLevel.firstRefusal(parse(placed.text()), rule, WHERE),
                placed.position());
    }


    static Stream<ExprNesting.Placed> filterPlacements()
    {
        List<ExprNesting.Placed> extra = List.of(
                // a call argument and a keyword argument inside the filter (ExprNesting places
                // neither)
                new ExprNesting.Placed("call-arg", "upper($p) == TSVAL"),
                new ExprNesting.Placed("kwarg", "lpad(TSVAL, 3, fill=$p) == \"x\""));
        return Stream
                .of(ExprNesting.condition("TSVAL == $p", FILTER_NEUTRAL).stream(),
                        ExprNesting.operand("$p", "TSVAL", FILTER_NEUTRAL).stream(), extra.stream())
                .flatMap(s -> s).map(p -> new ExprNesting.Placed(p.position(),
                        "record_count(domain=TS, filter=(" + p.text() + ")) > 0"));
    }


    /**
     * A per-row {@code $}-reference inside {@code filter=} is the filter refusal at every position
     * of the filter expression ({@code filterReferences}).
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("filterPlacements")
    void aPerRowReferenceInsideAFilterIsRefusedWhereverItStands(ExprNesting.Placed placed)
        throws IOException
    {
        assertEquals(ListOperandLevel.filterRefusal("record_count", WHERE, parse("$p")),
                ListOperandLevel.firstRefusal(parse(placed.text()), rule(), WHERE),
                placed.position());
    }


    /**
     * {@code setOperation} names each set function's operation (Pack CJ-2 W3): the two broadcast
     * set functions an intersection, {@code union} a union, any other (the difference
     * {@code minus}) a difference.
     */
    @Test
    void eachSetFunctionNamesItsOperation()
    {
        assertEquals("a set intersection", ListOperandLevel.setOperation("shares_elements_with"));
        assertEquals("a set intersection",
                ListOperandLevel.setOperation("shares_no_elements_with"));
        assertEquals("a set union", ListOperandLevel.setOperation("union"));
        assertEquals("a set difference", ListOperandLevel.setOperation("minus"));
    }


    /**
     * A set operator's fixed slot is judged written as a keyword too (Pack CJ-2 W5, the SIDEFX row
     * of {@code refusals}' keyword loop): a per-row computed {@code source=} is the same refusal as
     * the positional one; and {@code isSetOperatorFixedSlot} answers only the four operators' own
     * slots.
     */
    @Test
    void aPerRowFixedSlotOperandIsRefusedAsAKeywordAsPositionally() throws IOException
    {
        Rule rule = rule();
        List<String> positional = ListOperandLevel.refusals(
                (Expr.Call) parse("contains_all(split_by(FLAG, \",\"), [\"a\"])"), rule, WHERE);
        assertEquals(1, positional.size(), positional::toString);
        assertEquals(positional, ListOperandLevel.refusals(
                (Expr.Call) parse("contains_all(source=split_by(FLAG, \",\"), required=[\"a\"])"),
                rule, WHERE));
        assertTrue(ListOperandLevel.isSetOperatorFixedSlot("contains_all", "required"));
        assertTrue(ListOperandLevel.isSetOperatorFixedSlot("is_ordered_subset_of", "value"));
        assertFalse(ListOperandLevel.isSetOperatorFixedSlot("contains_all", "name"));
        assertFalse(ListOperandLevel.isSetOperatorFixedSlot("upper", "x"));
    }


    /**
     * {@code spliceRefusals}' name-list arm (Pack CJ-2 W3): a {@code $} name list holding a
     * {@code --} member spliced into a {@code domain=} reader is the loader's refusal, asked
     * directly of the seam (stage A files the same finding first on a walked Check); the same
     * splice without {@code domain=}, and the member written as a column, are not.
     */
    @Test
    void aDoubleDashNameListSplicedUnderDomainIsRefused() throws IOException
    {
        String json = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"T-LOL\"},"
                + "\"Bindings\":[{\"name\":\"$keys\",\"expression\":\"[USUBJID, --SEQ]\"}],"
                + "\"Check\":{\"expression\":\"" + ExprNesting.json(NEUTRAL_CHECK) + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[]}}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("x");
        assertNotNull(rule, "the fixture must bind");
        assertNull(rule.getLoadError(), rule.getLoadError());
        assertEquals(
                WHERE + ": record_count does not resolve `--` (--SEQ, spliced from $keys)"
                        + " under domain=: name the column of the dataset explicitly",
                ListOperandLevel.firstRefusal(parse("record_count(domain=DM, group=$keys) > 0"),
                        rule, WHERE));
        assertNull(
                ListOperandLevel.firstRefusal(parse("record_count(group=$keys) > 0"), rule, WHERE),
                "without domain= the splice resolves against the evaluated dataset");
    }


    /**
     * The three refusal texts, with and without the place the call is written (Pack CJ-2 W4): the
     * caller that names the place itself passes {@code null} and gets no " in …" clause.
     */
    @Test
    void theRefusalTextsNameThePlaceOnlyWhenGivenOne()
    {
        Expr member = CheckExpressionParser.parse("upper(A)");
        assertEquals("argument 'regex' of 'is_unique_set' in Check applies to column members only"
                + " and cannot normalise the value member `upper(A)` — write the normalisation as"
                + " the member (substring(…), prefix(…))",
                ListOperandLevel.valueMemberRegexRefusal("is_unique_set", "Check", member));
        assertEquals("argument 'regex' of 'is_unique_set' applies to column members only and"
                + " cannot normalise the value member `upper(A)` — write the normalisation as the"
                + " member (substring(…), prefix(…))",
                ListOperandLevel.valueMemberRegexRefusal("is_unique_set", null, member));

        assertEquals("argument 'group' of 'is_unique_set' in Check reads the per-row member"
                + " `upper(A)` as a value key component, but a list is not a key component — key"
                + " on one value per row",
                ListOperandLevel.valueMemberListRefusal("is_unique_set", "group", "Check", member));
        assertEquals("argument 'group' of 'is_unique_set' reads the per-row member `upper(A)` as"
                + " a value key component, but a list is not a key component — key on one value"
                + " per row",
                ListOperandLevel.valueMemberListRefusal("is_unique_set", "group", null, member));

        assertEquals("argument 'group' of 'record_count' in Check cannot splice the per-row member"
                + " `upper(A)` — only a dataset-level list of column names (a binding or the"
                + " expression it holds) can be spliced: at evaluation a per-row value hands over"
                + " its vector, which the splice refuses",
                ListOperandLevel.spliceRefusal("record_count", "group", "Check", member));
        assertEquals("argument 'group' of 'record_count' cannot splice the per-row member"
                + " `upper(A)` — only a dataset-level list of column names (a binding or the"
                + " expression it holds) can be spliced: at evaluation a per-row value hands over"
                + " its vector, which the splice refuses",
                ListOperandLevel.spliceRefusal("record_count", "group", null, member));
    }
}
