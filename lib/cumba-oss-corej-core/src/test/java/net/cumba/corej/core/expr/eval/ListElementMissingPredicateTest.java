package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-bugfix-datavalues-missing-contract} T2b (DM-D4, F7b): a lifted boolean predicate over
 * a list answers on a missing ELEMENT as it answers on a missing cell — the kernels' own contract,
 * <i>"a missing/"" cell does not fire"</i>.
 *
 * <p>
 * The element adapter used to hand a missing element over as {@code DataValues.of(m)}, a cell whose
 * {@code isMissingOrInvalid()} answered {@code false}; the predicates read it through
 * {@code Primitives.stringPredicate} ({@code !ScalarSemantics.isMissing(dv) && test(text)}) as its
 * notation text, so {@code has_alpha} was true on every letter marker ({@code .A}, {@code NA}),
 * {@code is_valid_testcd} on {@code NA} / {@code NaN} / {@code Inf}, {@code is_valid_name} on
 * {@code NA}. {@code is_integer} and {@code is_valid_date} never moved (no marker is an integer or
 * an ISO date) and are pinned beside them.
 * </p>
 */
class ListElementMissingPredicateTest
{

    /** {@code N} row 1 is a missing numeric cell of identity {@code NA}. */
    private static final IDataTable T = MockTable.of().col("X", "a", "b")
            .colDouble("N", 1.0, MissingValue.NA.asDouble()).build();

    private static final BitSet ALL = bits(0, 1);

    private static final BitSet NONE = new BitSet();

    private static BitSet bits(int... set)
    {
        BitSet out = new BitSet();
        for (int i : set)
        {
            out.set(i);
        }
        return out;
    }


    private static BitSet evaluate(String expression, Map<String, Object> variables)
    {
        return ExprCompiler.compile(CheckExpressionParser.parse(expression))
                .evaluate(EvalRun.fullRange(EvaluationContext.builder().table(T)
                        .variables(new LinkedHashMap<>(variables)).evaluationDomain(Domain.ROW)
                        .build()));
    }


    /** The two spellings of a missing list element of identity {@code m}. */
    private static List<Object> spellings(MissingValue m)
    {
        return List.of(new Primitives.MissingMember(m), m);
    }


    /**
     * {@code fn} over {@code [m]} and {@code ["A", m]} (a present element that passes): the missing
     * element does not fire, so {@code any([m])} is false, {@code none([m])} true and
     * {@code all(["A", m])} false.
     */
    private static void assertMissingElementDoesNotFire(String fn, MissingValue m)
    {
        for (Object missing : spellings(m))
        {
            String why = fn + " on " + m + " (" + missing.getClass().getSimpleName() + ")";
            Map<String, Object> alone = Map.of("$p", List.of(missing));
            assertEquals(NONE, evaluate("any(" + fn + "($p))", alone), "any: " + why);
            assertEquals(ALL, evaluate("none(" + fn + "($p))", alone), "none: " + why);
            Map<String, Object> beside = Map.of("$p", List.of("A", missing));
            assertEquals(ALL, evaluate("any(" + fn + "($p))", beside), "the present A: " + why);
            assertEquals(NONE, evaluate("all(" + fn + "($p))", beside), "all: " + why);
        }
    }


    @Test
    void hasAlphaDoesNotFireOnALetterMarker()
    {
        for (MissingValue m : List.of(MissingValue.MIS_A, MissingValue.MIS_Z, MissingValue.NA,
                MissingValue.NAN, MissingValue.POS_INF, MissingValue.MIS_UNKNOWN,
                MissingValue.MIS_ERROR, MissingValue.PD_NA))
        {
            assertMissingElementDoesNotFire("has_alpha", m);
        }
    }


    @Test
    void isValidTestcdDoesNotFireOnAMarkerSpelledAsAName()
    {
        for (MissingValue m : List.of(MissingValue.NA, MissingValue.NAN, MissingValue.POS_INF))
        {
            assertMissingElementDoesNotFire("is_valid_testcd", m);
        }
    }


    @Test
    void isValidNameDoesNotFireOnNa()
    {
        assertMissingElementDoesNotFire("is_valid_name", MissingValue.NA);
    }


    /** Pinned, unchanged: no marker is an integer or an ISO date, before the fix or after it. */
    @Test
    void isIntegerAndIsValidDateNeverFiredOnAMarker()
    {
        for (MissingValue m : List.of(MissingValue.MIS_A, MissingValue.NA, MissingValue.NAN,
                MissingValue.POS_INF, MissingValue.MIS))
        {
            for (Object missing : spellings(m))
            {
                Map<String, Object> alone = Map.of("$p", List.of(missing));
                assertEquals(NONE, evaluate("any(is_integer($p))", alone), "is_integer " + m);
                assertEquals(NONE, evaluate("any(is_valid_date($p))", alone), "is_valid_date " + m);
            }
        }
        assertEquals(ALL, evaluate("any(is_integer($p))", Map.of("$p", List.of("7"))),
                "the sensitivity row: a present integer element fires");
    }


    /** The scalar call on a missing cell answers what the lifted element answers. */
    @Test
    void theScalarCallOnAMissingCellAgrees()
    {
        Map<String, Object> none = Map.of();
        assertEquals(NONE, evaluate("has_alpha(N)", none), "1 has no letter; NA is missing");
        assertEquals(NONE, evaluate("is_valid_testcd(N)", none));
        assertEquals(NONE, evaluate("is_valid_name(N)", none));
        assertEquals(NONE, evaluate("any(has_alpha($p))",
                Map.of("$p", List.of(new Primitives.MissingMember(MissingValue.NA)))));
    }
}
