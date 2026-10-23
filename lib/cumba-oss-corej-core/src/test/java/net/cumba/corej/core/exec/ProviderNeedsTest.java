package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.stream.Stream;
import net.cumba.corej.core.ExprNesting;
import net.cumba.corej.core.NoCheckAssertions;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.FunctionDescriptor;
import net.cumba.corej.core.expr.eval.FunctionKind;
import net.cumba.corej.core.expr.eval.Parameter;
import net.cumba.corej.core.expr.eval.ProviderNeed;
import net.cumba.corej.core.expr.eval.RegistryTestSeam;
import net.cumba.corej.core.expr.typed.ExprType;
import net.cumba.corej.core.expr.typed.ExprType.Primitive;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The provider capability's ONE reader ({@code PLAN-binding-expressions} §5.2, M2) on the arms wave
 * 0 ships no function for — DEFINE, and DICTIONARY with its type argument (W1's D-W1-3 reuses
 * exactly this). The routing predicate and the operation-side {@code $}-read census this class also
 * pinned went with the operation carrier in runbook W8.
 */
class ProviderNeedsTest
{

    private static FunctionDescriptor probe(String name, ProviderNeed need)
    {
        return new FunctionDescriptor(name,
                List.of(Parameter.required("x", ExprType.Unknown.UNKNOWN),
                        Parameter.optional("external_dictionary_type", Primitive.STRING)),
                FunctionKind.VALUE, (run, args) -> ConstVector.of("v")).withProvider(need);
    }


    private static ProviderNeeds needsOf(String expression)
    {
        return ProviderNeeds.ofExpr(CheckExpressionParser.parse(expression));
    }


    @Test
    void aDictionaryCallContributesItsStaticTypeInEitherSpelling()
    {
        try (var _ = RegistryTestSeam.register(
                probe("__w0_dict__", ProviderNeed.dictionary("external_dictionary_type"))))
        {
            ProviderNeeds keyword = needsOf(
                    "__w0_dict__(AETERM, external_dictionary_type=\"MedDRA\") == \"x\"");
            assertTrue(keyword.dictionary());
            assertFalse(keyword.library() || keyword.define());
            assertEquals(List.of("MedDRA"), List.copyOf(keyword.dictionaryTypes()));

            ProviderNeeds positional = needsOf("__w0_dict__(AETERM, \"WHODD\") == \"x\"");
            assertEquals(List.of("WHODD"), List.copyOf(positional.dictionaryTypes()));

            // A typeless call (no argument, or a non-literal one) still needs a dictionary; it
            // just names no type — the R8 load gate's business, not this reader's.
            ProviderNeeds typeless = needsOf("__w0_dict__(AETERM) == \"x\" or"
                    + " not (__w0_dict__(AETERM, external_dictionary_type=AEDECOD) == \"y\")");
            assertTrue(typeless.dictionary());
            assertTrue(typeless.dictionaryTypes().isEmpty(), typeless.toString());

            // An argument list the descriptor cannot bind names no type either.
            ProviderNeeds unbindable = needsOf("__w0_dict__(AETERM, \"A\", \"B\") == \"x\"");
            assertTrue(unbindable.dictionary());
            assertTrue(unbindable.dictionaryTypes().isEmpty());
        }
    }


    @Test
    void theUnionKeepsFirstSeenTypeOrderAndEveryKind()
    {
        try (var _ = RegistryTestSeam.register(
                probe("__w0_dict2__", ProviderNeed.dictionary("external_dictionary_type")));
                var _ = RegistryTestSeam.register(probe("__w0_def__", ProviderNeed.DEFINE)))
        {
            ProviderNeeds needs = needsOf(
                    "__w0_dict2__(X, \"B\") == \"1\" and __w0_def__(X) == \"2\""
                            + " and __w0_dict2__(Y, \"A\") == \"3\" and __w0_dict2__(Z, \"B\") == \"4\"");
            assertTrue(needs.define() && needs.dictionary());
            assertFalse(needs.library());
            assertEquals(List.of("B", "A"), List.copyOf(needs.dictionaryTypes()));
            assertFalse(needs.isEmpty());
        }
    }


    @Test
    void aCallNeedingNothingAndAnUnknownNameNeedNothing()
    {
        assertTrue(needsOf("upper(AETERM) == \"X\"").isEmpty());
        assertTrue(needsOf("__w0_no_such_function__(AETERM) == \"X\"").isEmpty());
        assertTrue(ProviderNeeds.NONE.union(ProviderNeeds.NONE).isEmpty());
    }


    /** CJ-2 W5 (RETVAL): an absent condition (no Precondition, no level) needs nothing. */
    @Test
    void anAbsentConditionNeedsNothing()
    {
        assertSame(ProviderNeeds.NONE, ProviderNeeds.ofCondition(null));
    }


    /**
     * CJ-2 W6 (LOGIC, {@code union}): the union carries each capability whichever side holds it —
     * the full truth table over the three flags, both orders.
     */
    @Test
    void aUnionCarriesEachCapabilityFromEitherSide()
    {
        List<ProviderNeeds> singles = List.of(needs(true, false, false), needs(false, true, false),
                needs(false, false, true));
        for (ProviderNeeds a : singles)
        {
            for (ProviderNeeds b : singles)
            {
                ProviderNeeds u = a.union(b);
                String pair = a + " | " + b;
                assertEquals(a.library() || b.library(), u.library(), pair);
                assertEquals(a.define() || b.define(), u.define(), pair);
                assertEquals(a.dictionary() || b.dictionary(), u.dictionary(), pair);
            }
        }
    }


    /**
     * CJ-2 W6 (NULL, {@code ofConditions}): an {@code all} / {@code any} block needs what its
     * conditions need.
     */
    @Test
    void aCompositeConditionNeedsWhatItsConditionsNeed()
    {
        String source = "not domain_is_custom()";
        net.cumba.corej.core.model.CheckCondition leaf = new net.cumba.corej.core.model.CheckConditionExpression(
                CheckExpressionParser.parse(source), source);
        assertTrue(ProviderNeeds
                .ofCondition(new net.cumba.corej.core.model.CheckConditionAll(List.of(leaf)))
                .library());
        assertTrue(ProviderNeeds
                .ofCondition(new net.cumba.corej.core.model.CheckConditionAny(List.of(leaf)))
                .library());
    }


    private static ProviderNeeds needs(boolean library, boolean define, boolean dictionary)
    {
        return new ProviderNeeds(library, define, dictionary, new java.util.LinkedHashSet<>());
    }


    @Test
    void aFunctionCallNeedsItsDescriptorsCapability()
    {
        // Review round 1, T3 pinned that a malformed LIBRARY-dependent operation call reported no
        // need. Since wave 4b (PLAN-scalar-metadata-functions) no operation needs a provider at
        // all — domain_is_custom, the vehicle, is a registry function whose need is its
        // descriptor's LIBRARY capability, whatever its arguments (the compiler raises the arity
        // error itself).
        assertTrue(needsOf("not domain_is_custom()").library(), "the function's capability");
        assertTrue(needsOf("not domain_is_custom(bogus=1)").library(),
                "the capability is the descriptor's, not the call's shape");
        assertTrue(needsOf("distinct(USUBJID, domain=\"DM\") == 1").isEmpty(),
                "a function without a capability needs nothing (distinct since runbook W7)");
    }


    @Test
    void onlyADictionaryNeedNamesATypeParameter()
    {
        assertThrows(IllegalArgumentException.class,
                () -> new ProviderNeed(ProviderNeed.Kind.LIBRARY, "t"));
        assertThrows(IllegalArgumentException.class,
                () -> new ProviderNeed(ProviderNeed.Kind.DICTIONARY, null));
    }

    /** The typeless dictionary probe of the nesting tests: binds, names no type. */
    private static final String TYPELESS_HIT = "__w1_dict__(AETERM)";

    static Stream<ExprNesting.Placed> libraryCallPlacements()
    {
        return ExprNesting.operandAndCall("domain_is_custom()", "\"x\"",
                NoCheckAssertions.NEUTRAL_CHECK);
    }


    static Stream<ExprNesting.Placed> typelessCallPlacements()
    {
        return ExprNesting.operandAndCall(TYPELESS_HIT, "\"x\"", NoCheckAssertions.NEUTRAL_CHECK);
    }


    /**
     * CJ-2 W1: the needs reader descends into every composite position — a comparison's right
     * operand, a list item, a call's positional and keyword arguments — so a LIBRARY call nested
     * anywhere needs the Library exactly as it does at the top.
     */
    @ParameterizedTest
    @MethodSource("libraryCallPlacements")
    void aNestedProviderCallIsNeededAtEveryPosition(ExprNesting.Placed placed)
    {
        ProviderNeeds needs = needsOf(placed.text());
        assertEquals(new ProviderNeeds(true, false, false, new java.util.LinkedHashSet<>()), needs,
                placed.text());
    }


    /**
     * CJ-2 W1: the typeless-dictionary view walks the same positions, so a typeless call nested
     * anywhere is found once, as itself — the loader's D-W1-3 load error must not depend on where
     * the call stands.
     */
    @ParameterizedTest
    @MethodSource("typelessCallPlacements")
    void aNestedTypelessDictionaryCallIsFoundAtEveryPosition(ExprNesting.Placed placed)
    {
        try (var _ = RegistryTestSeam.register(
                probe("__w1_dict__", ProviderNeed.dictionary("external_dictionary_type"))))
        {
            assertEquals(
                    List.of(CheckExpressionParser.parse(TYPELESS_HIT)), ProviderNeeds
                            .typelessDictionaryCalls(CheckExpressionParser.parse(placed.text())),
                    placed.text());
        }
    }

}
