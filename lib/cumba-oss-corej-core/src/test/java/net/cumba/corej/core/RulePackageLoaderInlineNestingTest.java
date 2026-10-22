package net.cumba.corej.core;

import static net.cumba.corej.core.NoCheckAssertions.NEUTRAL_CHECK;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import net.cumba.corej.core.model.Rule;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The inline-surface validators of {@code RulePackageLoader.validateMissingValuesPolarity} judge a
 * construct wherever it stands — under the Check tree's {@code all} / {@code any} / {@code not},
 * under an expression's {@code not}, {@code and} / {@code or} parts, a comparison operand, a list
 * item, a call argument — and inside a compiled binding (Pack CJ-2 W1, the WALK / WALKV survivors
 * of {@code validateInlineMissingValues}, {@code validateRetiredFunctionNames},
 * {@code validateSidedKeys}, {@code rejectInlinePerVariableCalls},
 * {@code validateTupleCorrespondence} and the polarity walk {@code collectSilencingConsumers} /
 * {@code collectSilencingExpr} / {@code inlineCompiledBindings}). Each test asserts the SAME
 * refusal for every placement ({@link ExprNesting}); the tests before this one put the construct at
 * the top level only, so a walker that stopped descending anywhere passed them.
 */
class RulePackageLoaderInlineNestingTest
{

    private static final String RETIRED = "var_is_null(AETERM)";

    private static final String RETIRED_REFUSAL = "retired function 'var_is_null': var_is_null was"
            + " renamed to var_is_empty (same semantics)";

    private static final String SIDED = "{left: ACTARMCD, right: ARMCD}";

    private static final String SIDED_REFUSAL = "is legal only as a group= member of a domain="
            + " grouped call";

    private static final String PER_VARIABLE = "cross_dataset_variable_metadata(\"label\","
            + " domain=\"ADSL\") == AAA";

    private static final String PER_VARIABLE_REFUSAL = "cross_dataset_variable_metadata answers one"
            + " value per variable and is read only through a binding";

    private static final String TUPLE = "tuple(ARMCD, ARM) not in $set";

    private static final String TUPLE_SET = "{\"name\":\"$set\",\"expression\":\""
            + ExprNesting.json("distinct([ARM, ARMCD], domain=\"TA\")") + "\"}";

    private static final String INDETERMINATE = "min_date(EXSTDTC, group=[USUBJID],"
            + " missing_values=\"indeterminate\")";

    /** A positive-polarity consumer: silencing where no {@code not} encloses it. */
    private static final String SILENCING = INDETERMINATE + " > EXSTDTC";

    /** A negative consumer: silencing exactly where a {@code not} encloses it. */
    private static final String SILENCING_UNDER_NOT = INDETERMINATE + " != EXSTDTC";

    /** A binding the Check never reads: it turns the polarity walk's binding inlining on. */
    private static final String UNREAD_BINDING = "{\"name\":\"$u\",\"expression\":\"AETERM\"}";

    /** Loads one rule with {@code check} (the Check's JSON) and optional {@code Bindings}. */
    private static Rule load(String check, @Nullable String bindings) throws IOException
    {
        String json = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"T-NEST\"},\"Check\":" + check
                + (bindings == null ? "" : ",\"Bindings\":[" + bindings + "]") + "}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("x");
        assertNotNull(rule, json);
        return rule;
    }


    private static void assertRefused(Rule rule, String fragment, String position)
    {
        String error = rule.getLoadError();
        assertNotNull(error, position + ": expected a load error naming `" + fragment + "`");
        assertTrue(error.contains(fragment), position + ": " + error);
    }


    /** Every expression placement as a one-leaf Check. */
    private static Stream<ExprNesting.Placed> asCheck(List<ExprNesting.Placed> placed)
    {
        return placed.stream()
                .map(p -> new ExprNesting.Placed(p.position(), ExprNesting.expression(p.text())));
    }

    // -----------------------------------------------------------------------
    // validateInlineMissingValues (the Check tree) and validateRetiredFunctionNames
    // -----------------------------------------------------------------------


    static Stream<ExprNesting.Placed> retiredCallPlacements()
    {
        return Stream.concat(
                ExprNesting.checkTree(RETIRED, NEUTRAL_CHECK).stream()
                        .map(p -> new ExprNesting.Placed("check/" + p.position(), p.text())),
                asCheck(ExprNesting.condition(RETIRED, NEUTRAL_CHECK))
                        .map(p -> new ExprNesting.Placed("expr/" + p.position(), p.text())));
    }


    /**
     * The retired-name refusal reaches a call under every Check-tree composite (the inline
     * validator's {@code any} / {@code not} arms) and under every expression composite (the
     * retired-name walk's descent into children).
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("retiredCallPlacements")
    void aRetiredFunctionNameIsRefusedWhereverItStands(ExprNesting.Placed placed) throws IOException
    {
        assertRefused(load(placed.text(), null), RETIRED_REFUSAL, placed.position());
    }

    // -----------------------------------------------------------------------
    // validateSidedKeys
    // -----------------------------------------------------------------------


    static Stream<ExprNesting.Placed> sidedKeyPlacements()
    {
        List<ExprNesting.Placed> placed = new ArrayList<>(
                ExprNesting.operand(SIDED, "\"A1\"", NEUTRAL_CHECK));
        // a call's positional argument and a keyword argument other than a domain= call's group=
        placed.add(new ExprNesting.Placed("call-arg", "not empty(" + SIDED + ")"));
        placed.add(new ExprNesting.Placed("kwarg",
                "record_count(domain=\"TA\", filter=(" + SIDED + " == \"A1\")) > 0"));
        // a group= member of a domain= call that is not itself a sided key, holding one
        placed.add(new ExprNesting.Placed("group-member-list",
                "max(TAETORD, domain=\"TA\", group=[USUBJID, [" + SIDED + "]]) == 3"));
        return asCheck(placed);
    }


    /**
     * A sided key anywhere but a {@code group=} member of a {@code domain=} grouped call is refused
     * — as an operand, a list item, a call argument, a keyword argument and inside a group member.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("sidedKeyPlacements")
    void aSidedKeyOutsideADomainGroupIsRefusedWhereverItStands(ExprNesting.Placed placed)
        throws IOException
    {
        assertRefused(load(placed.text(), null), SIDED_REFUSAL, placed.position());
    }

    // -----------------------------------------------------------------------
    // rejectInlinePerVariableCalls
    // -----------------------------------------------------------------------


    static Stream<ExprNesting.Placed> perVariableCheckPlacements()
    {
        return ExprNesting.checkTree(PER_VARIABLE, NEUTRAL_CHECK).stream();
    }


    /** An inline per-variable call is refused under every Check-tree composite. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("perVariableCheckPlacements")
    void anInlinePerVariableCallIsRefusedUnderEveryCheckComposite(ExprNesting.Placed placed)
        throws IOException
    {
        assertRefused(load(placed.text(), null), PER_VARIABLE_REFUSAL, placed.position());
    }


    static Stream<ExprNesting.Placed> perVariableBindingPlacements()
    {
        return ExprNesting.condition(PER_VARIABLE, NEUTRAL_CHECK).stream();
    }


    /**
     * Inside a compiled binding the call is legal only as the binding's whole expression; nested
     * anywhere in it — the binding the Check never reads included — it is refused.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("perVariableBindingPlacements")
    void aPerVariableCallNestedInABindingIsRefused(ExprNesting.Placed placed) throws IOException
    {
        String binding = "{\"name\":\"$b\",\"expression\":\"" + ExprNesting.json(placed.text())
                + "\"}";
        assertRefused(load(ExprNesting.expression(NEUTRAL_CHECK), binding), PER_VARIABLE_REFUSAL,
                placed.position());
    }

    // -----------------------------------------------------------------------
    // validateTupleCorrespondence (the Check tree)
    // -----------------------------------------------------------------------


    static Stream<ExprNesting.Placed> tuplePlacements()
    {
        return ExprNesting.checkTree(TUPLE, NEUTRAL_CHECK).stream();
    }


    /** A permuted tuple probe is refused under every Check-tree composite. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("tuplePlacements")
    void aPermutedTupleIsRefusedUnderEveryCheckComposite(ExprNesting.Placed placed)
        throws IOException
    {
        assertRefused(load(placed.text(), TUPLE_SET), "different order", placed.position());
    }

    // -----------------------------------------------------------------------
    // collectSilencingConsumers / collectSilencingExpr / inlineCompiledBindings
    // -----------------------------------------------------------------------

    /** A placement with the operator the refusal must name. */
    record Polarised(ExprNesting.Placed placed, String operator, boolean withBinding)
    {

        @Override
        public String toString()
        {
            return placed.position() + (withBinding ? " (with a binding)" : "");
        }
    }

    /**
     * Whether a placement encloses the hit in an odd number of {@code not}s ({@code not} and
     * {@code deep} in both {@link ExprNesting#condition} and {@link ExprNesting#checkTree}).
     */
    private static boolean negated(String position)
    {
        return position.endsWith("not") || position.endsWith("deep");
    }


    private static List<ExprNesting.Placed> polarisedPlacements()
    {
        List<ExprNesting.Placed> out = new ArrayList<>();
        List<ExprNesting.Placed> positive = ExprNesting.checkTree(SILENCING, NEUTRAL_CHECK);
        List<ExprNesting.Placed> negative = ExprNesting.checkTree(SILENCING_UNDER_NOT,
                NEUTRAL_CHECK);
        for (int i = 0; i < positive.size(); i++)
        {
            String position = positive.get(i).position();
            out.add(new ExprNesting.Placed("check/" + position,
                    (negated(position) ? negative : positive).get(i).text()));
        }
        List<ExprNesting.Placed> positiveExpr = ExprNesting.condition(SILENCING, NEUTRAL_CHECK);
        List<ExprNesting.Placed> negativeExpr = ExprNesting.condition(SILENCING_UNDER_NOT,
                NEUTRAL_CHECK);
        for (int i = 0; i < positiveExpr.size(); i++)
        {
            String position = positiveExpr.get(i).position();
            out.add(new ExprNesting.Placed("expr/" + position, ExprNesting
                    .expression((negated(position) ? negativeExpr : positiveExpr).get(i).text())));
        }
        // a comparison inside a non-polar comparison's operand, and inside a list item
        out.add(new ExprNesting.Placed("expr/neq-operand",
                ExprNesting.expression("(" + SILENCING + ") != false")));
        out.add(new ExprNesting.Placed("expr/list-item",
                ExprNesting.expression("true in [(" + SILENCING + "), false]")));
        return out;
    }


    static Stream<Polarised> silencingPlacements()
    {
        return Stream.of(false, true)
                .flatMap(withBinding -> polarisedPlacements().stream().map(p -> new Polarised(p,
                        negated(p.position()) ? "not_equal_to" : "greater_than", withBinding)));
    }


    /**
     * The polarity gate finds a silencing consumer under every Check-tree and expression composite,
     * with its polarity flipped by each enclosing {@code not}; with a compiled binding present the
     * Check is walked through the binding inliner, which must keep every member of the tree.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("silencingPlacements")
    void aSilencingConsumerIsRefusedWhereverItStands(Polarised p) throws IOException
    {
        Rule rule = load(p.placed().text(), p.withBinding() ? UNREAD_BINDING : null);
        assertRefused(rule,
                "`missing_values: indeterminate` on `min_date(…) inline` is consumed by the"
                        + " positive-polarity leaf `" + p.operator() + "`",
                p.toString());
    }


    static Stream<ExprNesting.Placed> silencingBindingPlacements()
    {
        return ExprNesting.condition(SILENCING, NEUTRAL_CHECK).stream()
                .filter(p -> !negated(p.position()));
    }


    /** A silencing comparison inside a binding the Check never reads is refused too. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("silencingBindingPlacements")
    void aSilencingConsumerInAnUnreadBindingIsRefused(ExprNesting.Placed placed) throws IOException
    {
        String binding = "{\"name\":\"$b\",\"expression\":\"" + ExprNesting.json(placed.text())
                + "\"}";
        assertRefused(load(ExprNesting.expression(NEUTRAL_CHECK), binding),
                "is consumed by the positive-polarity leaf `greater_than`", placed.position());
    }
}
