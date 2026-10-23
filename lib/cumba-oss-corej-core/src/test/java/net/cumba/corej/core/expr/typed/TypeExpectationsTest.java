package net.cumba.corej.core.expr.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ExpressionPrinter;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.typed.TypeExpectations.Expectation;
import org.junit.jupiter.api.Test;

/**
 * The node-kind and function-name gates of {@link TypeExpectations}, each against its sibling (CJ-2
 * W3 lane H): which membership probes state a kind, which {@code colref} is a list read, which call
 * states a kind across an equality, and which wrapper is read through.
 */
class TypeExpectationsTest
{

    /** The expectations of {@code check} under bindings given as {@code name, expression} pairs. */
    private static TypeExpectations of(String check, String... bindings)
    {
        Map<String, Expr> map = new LinkedHashMap<>();
        List<Expr> roots = new ArrayList<>();
        roots.add(CheckExpressionParser.parse(check));
        for (int i = 0; i < bindings.length; i += 2)
        {
            Expr root = CheckExpressionParser.parse(bindings[i + 1]);
            map.put(bindings[i], root);
            roots.add(root);
        }
        return TypeExpectations.of(roots, map);
    }


    private static Set<String> sites(TypeExpectations te)
    {
        return te.numericDynamicSites().stream().map(ExpressionPrinter::print)
                .collect(Collectors.toSet());
    }


    /**
     * {@code membership}: a {@code $} reference and a {@code coalesce} on the left of a
     * literal-list membership are probes — the list's kind reaches the binding's root and every
     * operand; a value call such as {@code upper} is not one.
     */
    @Test
    void aDollarReferenceAndACoalesceAreMembershipProbes()
    {
        TypeExpectations bound = of("$x in [1, 2]", "$x", "ZZ");
        assertEquals(Set.of(Expectation.NUMERIC), bound.expectationsOf("ZZ"));
        assertEquals(Set.of("$x"), bound.numericBindings());
        assertEquals(Set.of(Expectation.CHARACTER),
                of("$x in [\"a\"]", "$x", "ZZ").expectationsOf("ZZ"));
        TypeExpectations coalesce = of("coalesce(A, B) in [1, 2]");
        assertEquals(Set.of(Expectation.NUMERIC), coalesce.expectationsOf("A"));
        assertEquals(Set.of(Expectation.NUMERIC), coalesce.expectationsOf("B"));
        assertEquals(Set.of(), of("upper(A) in [1, 2]").expectationsOf("A"),
                "a value call is no probe");
    }


    /**
     * {@code listFormColref}: a {@code colref} over a list-valued call ({@code find_vars}) is a
     * list read and records nothing; over a scalar call ({@code upper}) it is a probe site.
     */
    @Test
    void aColrefOverAListValuedCallIsAListReadAndOverAScalarCallAProbe()
    {
        assertEquals(Set.of(), sites(of("colref(find_vars(\"A*\")) in [1, 2]")));
        assertEquals(Set.of("colref(upper(\"A\"))"), sites(of("colref(upper(\"A\")) in [1, 2]")));
    }


    /**
     * {@code staticKind}: {@code num(…)} states NUMERIC for the other side of an equality; another
     * call ({@code upper}) states nothing.
     */
    @Test
    void numStatesNumericAcrossAnEqualityAndAnotherCallNothing()
    {
        assertEquals(Set.of(Expectation.NUMERIC), of("A == num(B)").expectationsOf("A"));
        assertEquals(Set.of(), of("A == upper(B)").expectationsOf("A"));
    }


    /**
     * {@code stripStr}: {@code str(X)}'s position is recorded for {@code X}, both kinds; another
     * one-argument call ({@code upper}) is not read through.
     */
    @Test
    void strIsReadThroughAndAnotherOneArgumentCallIsNot()
    {
        assertEquals(Set.of(Expectation.CHARACTER), of("str(A) == \"Y\"").expectationsOf("A"));
        assertEquals(Set.of(Expectation.NUMERIC), of("str(A) == 5").expectationsOf("A"));
        assertEquals(Set.of(), of("upper(A) == \"Y\"").expectationsOf("A"));
    }


    /**
     * {@code binary}: an equality with an arithmetic side is the fused {@code X != A/B} shape — the
     * plain side is a numeric read whichever side it stands on (the arithmetic operands are numeric
     * through the arithmetic itself).
     */
    @Test
    void theFusedArithmeticEqualityReadsThePlainSideAsNumericOnEitherSide()
    {
        TypeExpectations left = of("X != A / B");
        assertEquals(Set.of(Expectation.NUMERIC), left.expectationsOf("X"));
        assertEquals(Set.of(Expectation.NUMERIC), left.expectationsOf("A"));
        TypeExpectations right = of("A * B == X");
        assertEquals(Set.of(Expectation.NUMERIC), right.expectationsOf("X"));
        assertEquals(Set.of(Expectation.NUMERIC), right.expectationsOf("B"));
        assertEquals(Set.of(), of("X == A").expectationsOf("X"), "no arithmetic, no numeric read");
    }
}
