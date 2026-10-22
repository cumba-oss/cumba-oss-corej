package net.cumba.corej.core.exec;

import java.util.List;
import java.util.stream.Stream;
import net.cumba.corej.core.ExprNesting;

/**
 * The placements {@link ExprNesting} does not make, for the walkers of this package (Pack CJ-2 W1,
 * lane C): the hit as a call's positional argument (first and last) and as a keyword argument —
 * each a descent a walker over {@code Expr.Call} makes and a top-level test never exercises.
 * Syntactic only: the outer calls are not required to compile, so a walker that is judged at load
 * or at run time picks the placements it can carry. The other arguments are string literals, so the
 * carrier reads no column of its own.
 */
final class CallArgumentNesting
{

    private CallArgumentNesting()
    {
    }


    /**
     * The hit as a call's first positional argument, its last positional argument and a keyword
     * argument, each compared with {@code partner}.
     *
     * @param hit
     *            the operand the walker looks for, as expression text
     * @param partner
     *            the operand the call is compared with
     * @return the three placements
     */
    static List<ExprNesting.Placed> callPositions(String hit, String partner)
    {
        String h = "(" + hit + ")";
        return List.of(new ExprNesting.Placed("call-arg", "upper(" + h + ") == " + partner),
                new ExprNesting.Placed("call-arg-last", "coalesce(\"c\", " + h + ") == " + partner),
                new ExprNesting.Placed("call-kwarg", "upper(\"c\", k=" + h + ") == " + partner));
    }


    /**
     * {@link ExprNesting#operand} followed by {@link #callPositions}.
     *
     * @param hit
     *            the operand the walker looks for
     * @param partner
     *            the operand it is compared with
     * @param neutral
     *            a condition with no hit of its own
     * @return every placement
     */
    static Stream<ExprNesting.Placed> everyOperandPosition(String hit, String partner,
            String neutral)
    {
        return Stream.concat(ExprNesting.operand(hit, partner, neutral).stream(),
                callPositions(hit, partner).stream());
    }
}
