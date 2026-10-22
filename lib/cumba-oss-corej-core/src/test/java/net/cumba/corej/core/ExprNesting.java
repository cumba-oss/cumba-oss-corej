package net.cumba.corej.core;

import java.util.List;
import java.util.stream.Stream;

/**
 * Places one sub-expression — the <em>hit</em> a walker looks for — at every composite position of
 * the rule language, so a walker test can assert that the walker gives the same answer wherever the
 * hit stands (Pack CJ-2 W1).
 *
 * <p>
 * ⭐ Why: the engine's recursive collectors and validators (over {@code Expr}, the {@code Check}
 * tree and the bindings) were tested with the interesting node at the top level only. A walker that
 * stopped descending into a {@code Not}, an {@code or} part, a comparison's right operand, a list
 * item or a call's keyword argument still passed every test — Pitest's WALK and WALKV survivor
 * groups. Each placement here is one such descent; a parameterised test over all of them fails as
 * soon as the walker skips one.
 * </p>
 *
 * <p>
 * Two layers, because the language has two: {@link #condition}, {@link #operand} and {@link #call}
 * nest inside one expression's text, {@link #checkTree} nests an expression inside the
 * {@code Check} tree's {@code all} / {@code any} / {@code not} composites (the JSON the loader
 * reads). The neutral parts the placements add are the caller's: they must load cleanly in the
 * caller's rule and carry no hit of their own ({@link NoCheckAssertions#NEUTRAL_CHECK} is the usual
 * neutral condition).
 * </p>
 */
public final class ExprNesting
{

    private ExprNesting()
    {
    }

    /**
     * One placement of the hit.
     *
     * @param position
     *            the composite position, the parameterised test's display name
     * @param text
     *            the hit placed at that position: expression text for {@link #condition} /
     *            {@link #operand}, the {@code Check} tree's JSON for {@link #checkTree}
     */
    public record Placed(String position, String text)
    {

        @Override
        public String toString()
        {
            return position;
        }
    }

    /**
     * A boolean expression placed at every position a condition takes inside one expression: alone,
     * under {@code not}, as the first and the last part of {@code and} and of {@code or}, and three
     * levels deep.
     *
     * @param hit
     *            the condition the walker looks for, as expression text
     * @param neutral
     *            a condition with no hit of its own, for the other parts
     * @return the placements, {@code top} first
     */
    public static List<Placed> condition(String hit, String neutral)
    {
        String h = "(" + hit + ")";
        String n = "(" + neutral + ")";
        return List.of(new Placed("top", hit), new Placed("not", "not " + h),
                new Placed("and-first", h + " and " + n), new Placed("and-last", n + " and " + h),
                new Placed("or-first", h + " or " + n), new Placed("or-last", n + " or " + h),
                new Placed("deep", "not (" + n + " or (" + n + " and " + h + "))"));
    }


    /**
     * A value operand placed at every operand position of a comparison and a list literal, each
     * then also nested as a condition ({@link #condition}) — the comparison's left and right
     * operand, the first and the last item of a list literal on the right of {@code in}.
     *
     * @param hit
     *            the operand the walker looks for, as expression text
     * @param partner
     *            the operand it is compared with (a column or literal of a type the hit compares
     *            against cleanly)
     * @param neutral
     *            a condition with no hit of its own, for the composite parts
     * @return the placements; each name is the operand position, then the condition position
     */
    public static List<Placed> operand(String hit, String partner, String neutral)
    {
        String h = "(" + hit + ")";
        List<Placed> operandPositions = List.of(new Placed("left", h + " == " + partner),
                new Placed("right", partner + " == " + h),
                new Placed("list-first", partner + " in [" + hit + ", " + partner + "]"),
                new Placed("list-last", partner + " in [" + partner + ", " + hit + "]"));
        return operandPositions.stream()
                .flatMap(o -> condition(o.text(), neutral).stream()
                        .map(c -> new Placed(o.position() + "/" + c.position(), c.text())))
                .toList();
    }


    /**
     * A value operand placed as a call's argument — the first positional argument
     * ({@code upper(H) == partner}), the last positional argument ({@code coalesce("c", H) ==
     * partner}) and a keyword argument ({@code upper("c", k=H) == partner}) — for the walkers that
     * descend into {@code Expr.Call}.
     *
     * <p>
     * ⚠ <b>Parse-only carriers:</b> the outer calls are chosen for their shape, not their meaning
     * ({@code upper} takes no {@code k=}), so these texts are meant for walkers called on the
     * parsed {@code Expr}; they never go through the loader, which would refuse them. A walker that
     * is judged at load or at run time needs a carrier the loader accepts (e.g.
     * {@code record_count(filter=(H)) > 0} for a keyword argument).
     * </p>
     *
     * @param hit
     *            the operand the walker looks for, as expression text
     * @param partner
     *            the operand the call is compared with
     * @return the three placements: {@code call-arg}, {@code call-arg-last}, {@code call-kwarg}
     */
    public static List<Placed> call(String hit, String partner)
    {
        String h = "(" + hit + ")";
        return List.of(new Placed("call-arg", "upper(" + h + ") == " + partner),
                new Placed("call-arg-last", "coalesce(\"c\", " + h + ") == " + partner),
                new Placed("call-kwarg", "upper(\"c\", k=" + h + ") == " + partner));
    }


    /**
     * {@link #operand} followed by {@link #call}: every operand position of a comparison and a list
     * literal under every condition position, then every call-argument position. The call-argument
     * texts are parse-only carriers (see {@link #call}).
     *
     * @param hit
     *            the operand the walker looks for, as expression text
     * @param partner
     *            the operand it is compared with
     * @param neutral
     *            a condition with no hit of its own, for the composite parts
     * @return every placement
     */
    public static Stream<Placed> operandAndCall(String hit, String partner, String neutral)
    {
        return Stream.concat(operand(hit, partner, neutral).stream(), call(hit, partner).stream());
    }


    /**
     * An expression placed at every position of the {@code Check} tree: alone, under {@code not},
     * as the first and the last member of {@code all} and of {@code any}, and three levels deep.
     * The texts are the JSON value of {@code Check} (or of a level, or of {@code Precondition}).
     *
     * @param hit
     *            the expression the walker looks for, as expression text (unescaped)
     * @param neutral
     *            an expression with no hit of its own, for the other members
     * @return the placements, {@code expression} first
     */
    public static List<Placed> checkTree(String hit, String neutral)
    {
        String h = expression(hit);
        String n = expression(neutral);
        return List.of(new Placed("expression", h), new Placed("not", "{\"not\":" + h + "}"),
                new Placed("all-first", "{\"all\":[" + h + "," + n + "]}"),
                new Placed("all-last", "{\"all\":[" + n + "," + h + "]}"),
                new Placed("any-first", "{\"any\":[" + h + "," + n + "]}"),
                new Placed("any-last", "{\"any\":[" + n + "," + h + "]}"), new Placed("deep",
                        "{\"not\":{\"any\":[" + n + ",{\"all\":[" + n + "," + h + "]}]}}"));
    }


    /**
     * A leaf of the {@code Check} tree.
     *
     * @param text
     *            the expression, unescaped
     * @return {@code {"expression": "<text>"}} with the text JSON-escaped
     */
    public static String expression(String text)
    {
        return "{\"expression\":\"" + json(text) + "\"}";
    }


    /**
     * Escapes text for a JSON string literal (backslash and double quote; the rule language has no
     * control characters in these tests).
     *
     * @param text
     *            the raw text
     * @return the escaped text, without the surrounding quotes
     */
    public static String json(String text)
    {
        return text.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
