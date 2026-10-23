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

    // ------------------------------------------------------------------ CJ-2 W6: the value member


    /**
     * A rule with three bindings, its Check reading none of them: {@code $p} per row (one value,
     * {@code FLAG}), {@code $l} per row and a list ({@code split_by}), {@code $names} a
     * dataset-level name list.
     */
    private static Rule valueMemberRule() throws IOException
    {
        String json = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"T-LOL\"},\"Bindings\":["
                + "{\"name\":\"$p\",\"expression\":\"FLAG\"},"
                + "{\"name\":\"$l\",\"expression\":\"" + ExprNesting.json("split_by(FLAG, \",\")")
                + "\"},{\"name\":\"$names\",\"expression\":\"[USUBJID, AESEQ]\"}],"
                + "\"Check\":{\"expression\":\"" + ExprNesting.json(NEUTRAL_CHECK) + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[]}}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("x");
        assertNotNull(rule, "the fixture must bind");
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    /** {@code is_unique_set}'s members around one value member, as the seam walks the call. */
    private static String uniqueSetRefusal(String member, Rule rule)
    {
        return ListOperandLevel.firstRefusal(parse("is_unique_set([USUBJID, " + member + "])"),
                rule, WHERE);
    }


    /**
     * A per-row LIST member of {@code is_unique_set} is the loader's list refusal on every shape
     * the load can see (Pack CJ-2 W6, the NC rows of {@code staticallyList} and the value arm of
     * {@code spliceRefusals}): a call declared to answer a list, a {@code $} binding holding one,
     * an element-wise lift over one ({@code upper}, eight lifts deep included) and {@code colref}'s
     * list form.
     */
    @Test
    void aPerRowListMemberOfAUniqueSetIsTheListRefusal() throws IOException
    {
        Rule rule = valueMemberRule();
        for (String member : List.of("split_by(FLAG, \",\")", "$l", "upper(split_by(FLAG, \",\"))",
                "upper($l)", "colref([\"AETERM\", \"AEDECOD\"])",
                "upper(upper(upper(upper(upper(upper(upper(upper(split_by(FLAG, \",\")))))))))"))
        {
            assertEquals(ListOperandLevel.valueMemberListRefusal("is_unique_set", "members", WHERE,
                    parse(member)), uniqueSetRefusal(member, rule), member);
        }
    }


    /**
     * A per-row ONE-value member of {@code is_unique_set} is a value key component, admitted — a
     * {@code $} binding holding a column read, an element-wise lift over a column — and is refused
     * only beside {@code regex=}, which normalises column members only; written as a splice of
     * {@code record_count}'s {@code group=} the same member is the splice refusal (Pack CJ-2 W6).
     */
    @Test
    void aPerRowValueMemberIsAdmittedAtAUniqueSetAndRefusedAsASplice() throws IOException
    {
        Rule rule = valueMemberRule();
        assertNull(uniqueSetRefusal("$p", rule));
        assertNull(uniqueSetRefusal("upper(FLAG)", rule));
        assertNull(uniqueSetRefusal("$names", rule), "a dataset-level name list splices");
        assertEquals(
                ListOperandLevel.valueMemberRegexRefusal("is_unique_set", WHERE,
                        parse("upper(FLAG)")),
                ListOperandLevel.firstRefusal(
                        parse("is_unique_set([USUBJID, upper(FLAG)], regex=\"^x\")"), rule, WHERE));
        assertEquals(ListOperandLevel.spliceRefusal("record_count", "group", WHERE, parse("$p")),
                ListOperandLevel.firstRefusal(parse("record_count(group=[USUBJID, $p]) > 0"), rule,
                        WHERE));
    }


    /**
     * A sort-key descriptor outside a {@code by=} list is the descriptor refusal, before the member
     * it wraps is judged for its level (Pack CJ-2 W6, the NC row of {@code spliceRefusals}' first
     * arm); inside {@code by=} the slot unwraps it and the column it orders is a plain name.
     */
    @Test
    void aSortKeyDescriptorOutsideBySlotIsTheDescriptorRefusal() throws IOException
    {
        Rule rule = valueMemberRule();
        assertEquals(
                net.cumba.corej.core.exec.SortKeys.descriptorOutsideSortKey("record_count", "group",
                        WHERE, parse("asc(USUBJID)")),
                ListOperandLevel.firstRefusal(parse("record_count(group=[asc(USUBJID)]) > 0"), rule,
                        WHERE));
        assertNull(ListOperandLevel.firstRefusal(
                parse("is_last_in_group(group=[USUBJID], by=[desc(AESEQ)])"), rule, WHERE));
    }


    /**
     * A spliced {@code $} member's level without an installed domain (Pack CJ-2 W6, the NULL rows
     * of {@code readsRowCursor}): a reference no binding defines reads nothing per row (the
     * dangling reference is the loader's own refusal, not this seam's), and a binding whose domain
     * is not installed yet ({@code CompiledBinding.domain} is {@code null} until the loader
     * installs it) is judged by the domain its expression derives — {@code $p} reads {@code FLAG}
     * per row either way.
     */
    @Test
    void aSplicedReferenceWithoutAnInstalledDomainIsJudgedByItsExpression() throws IOException
    {
        Rule rule = rule();
        assertNull(ListOperandLevel.firstRefusal(parse("record_count(group=[USUBJID, $nope]) > 0"),
                rule, WHERE));
        String installed = ListOperandLevel
                .firstRefusal(parse("record_count(group=[USUBJID, $p]) > 0"), rule, WHERE);
        assertEquals(ListOperandLevel.spliceRefusal("record_count", "group", WHERE, parse("$p")),
                installed);
        rule.setCompiledBindings(rule.bindingOrder().stream()
                .map(b -> new net.cumba.corej.core.model.CompiledBinding(b.name(), b.expression(),
                        b.predecessors(), null))
                .toList());
        assertNull(rule.compiledBinding("$p").domain(), "the fixture strips the domain");
        assertEquals(installed, ListOperandLevel
                .firstRefusal(parse("record_count(group=[USUBJID, $p]) > 0"), rule, WHERE));
    }


    /**
     * A positional argument beyond the function's parameters is the binder's arity error, not this
     * seam's (Pack CJ-2 W7, the BOUND rows of {@code refusals}' two parameter loops): the set
     * operator's and the per-call parameter's refusals are those of the call without the extra
     * argument — nothing past the last parameter is judged.
     */
    @Test
    void aPositionalPastTheLastParameterIsNotJudged() throws IOException
    {
        Rule rule = rule();
        List<String> set = ListOperandLevel.refusals(
                (Expr.Call) parse("is_ordered_subset_of(split_by(FLAG, \",\"), [\"a\"], [\"b\"])"),
                rule, WHERE);
        assertEquals(1, set.size(), set::toString);
        assertEquals(ListOperandLevel.refusals(
                (Expr.Call) parse("is_ordered_subset_of(split_by(FLAG, \",\"), [\"a\"])"), rule,
                WHERE), set);
        List<String> perCall = ListOperandLevel
                .refusals((Expr.Call) parse("variable_count($p, \"x\", \"y\")"), rule, WHERE);
        assertEquals(1, perCall.size(), perCall::toString);
        assertEquals(ListOperandLevel.refusals((Expr.Call) parse("variable_count($p, \"x\")"), rule,
                WHERE), perCall);
    }
}
