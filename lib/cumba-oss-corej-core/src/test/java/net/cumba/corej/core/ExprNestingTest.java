package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;

/**
 * The walker-test helper places the hit where each placement's name says, and nowhere else: a
 * placement that silently put the hit at the top level would make every walker test built on it
 * vacuous.
 */
class ExprNestingTest
{

    private static final String HIT = "AETERM == \"HIT\"";

    private static final String NEUTRAL = NoCheckAssertions.NEUTRAL_CHECK;

    /** The path of composite steps from the root to the (first) node equal to {@code hit}. */
    private static List<String> pathTo(Expr root, Expr hit)
    {
        List<String> path = new ArrayList<>();
        assertTrue(find(root, hit, path), "the hit must occur in " + root);
        return path;
    }


    private static boolean find(Expr e, Expr hit, List<String> path)
    {
        if (e.equals(hit))
        {
            return true;
        }
        List<Map.Entry<String, Expr>> children = switch (e)
        {
        case Expr.Not n -> List.of(Map.entry("not", n.inner()));
        case Expr.And a -> indexed("and", a.parts());
        case Expr.Or o -> indexed("or", o.parts());
        case Expr.Binary b -> List.of(Map.entry("left", b.left()), Map.entry("right", b.right()));
        case Expr.Call c -> callChildren(c);
        case Expr.Lit l when l.kind() == Expr.LitKind.LIST -> indexed("item",
                ((List<?>) l.value()).stream().map(Expr.class::cast).toList());
        default -> List.of();
        };
        for (Map.Entry<String, Expr> child : children)
        {
            path.add(child.getKey());
            if (find(child.getValue(), hit, path))
            {
                return true;
            }
            path.removeLast();
        }
        return false;
    }


    /** A call's arguments as {@code arg0, arg1, …} and its keyword arguments as {@code kwarg:k}. */
    private static List<Map.Entry<String, Expr>> callChildren(Expr.Call c)
    {
        List<Map.Entry<String, Expr>> out = new ArrayList<>();
        for (int i = 0; i < c.args().size(); i++)
        {
            out.add(Map.entry("arg" + i, c.args().get(i)));
        }
        c.kwargs().forEach((k, v) -> out.add(Map.entry("kwarg:" + k, v)));
        return out;
    }


    private static List<Map.Entry<String, Expr>> indexed(String name, List<Expr> parts)
    {
        List<Map.Entry<String, Expr>> out = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++)
        {
            out.add(Map.entry(
                    name + (i == parts.size() - 1 ? "-last" : i == 0 ? "-first" : "-" + i),
                    parts.get(i)));
        }
        return out;
    }


    private static Map<String, String> paths(List<ExprNesting.Placed> placed, Expr hit)
    {
        return placed.stream()
                .collect(Collectors.toMap(ExprNesting.Placed::position,
                        p -> String.join("/", pathTo(CheckExpressionParser.parse(p.text()), hit)),
                        (a, b) -> a, java.util.LinkedHashMap::new));
    }


    @Test
    void eachConditionPlacementPutsTheHitWhereItsNameSays()
    {
        Expr hit = CheckExpressionParser.parse(HIT);
        assertEquals(Map.of("top", "", "not", "not", "and-first", "and-first", "and-last",
                "and-last", "or-first", "or-first", "or-last", "or-last", "deep",
                "not/or-last/and-last"), paths(ExprNesting.condition(HIT, NEUTRAL), hit));
    }


    @Test
    void eachOperandPlacementPutsTheHitWhereItsNameSays()
    {
        Expr hit = CheckExpressionParser.parse("$v");
        // the expected path of every one of the 4 x 7 placements, composed from two literal
        // tables: where the operand sits inside its comparison, and where that comparison sits
        Map<String, String> operandPath = new java.util.LinkedHashMap<>();
        operandPath.put("left", "left");
        operandPath.put("right", "right");
        operandPath.put("list-first", "right/item-first");
        operandPath.put("list-last", "right/item-last");
        Map<String, String> conditionPath = new java.util.LinkedHashMap<>();
        conditionPath.put("top", "");
        conditionPath.put("not", "not");
        conditionPath.put("and-first", "and-first");
        conditionPath.put("and-last", "and-last");
        conditionPath.put("or-first", "or-first");
        conditionPath.put("or-last", "or-last");
        conditionPath.put("deep", "not/or-last/and-last");
        Map<String, String> expected = new java.util.LinkedHashMap<>();
        operandPath.forEach((o, op) -> conditionPath
                .forEach((c, cp) -> expected.put(o + "/" + c, cp.isEmpty() ? op : cp + "/" + op)));
        assertEquals(expected, paths(ExprNesting.operand("$v", "AETERM", NEUTRAL), hit));
    }


    @Test
    void eachCallPlacementPutsTheHitWhereItsNameSays()
    {
        Expr hit = CheckExpressionParser.parse("$v");
        assertEquals(Map.of("call-arg", "left/arg0", "call-arg-last", "left/arg1", "call-kwarg",
                "left/kwarg:k"), paths(ExprNesting.call("$v", "AETERM"), hit));
        // operandAndCall is operand() followed by call(), nothing dropped and nothing added
        List<String> names = ExprNesting.operandAndCall("$v", "AETERM", NEUTRAL)
                .map(ExprNesting.Placed::position).toList();
        List<String> expected = new ArrayList<>(ExprNesting.operand("$v", "AETERM", NEUTRAL)
                .stream().map(ExprNesting.Placed::position).toList());
        expected.addAll(List.of("call-arg", "call-arg-last", "call-kwarg"));
        assertEquals(expected, names);
    }


    @Test
    void eachCheckTreePlacementPutsTheHitWhereItsNameSays() throws Exception
    {
        ObjectMapper json = new ObjectMapper();
        List<String> found = new ArrayList<>();
        for (ExprNesting.Placed p : ExprNesting.checkTree(HIT, NEUTRAL))
        {
            JsonNode tree = json.readTree(p.text());
            found.add(p.position() + "=" + treePath(tree));
        }
        assertEquals(List.of("expression=", "not=not", "all-first=all[0]", "all-last=all[1]",
                "any-first=any[0]", "any-last=any[1]", "deep=not/any[1]/all[1]"), found);
    }


    /** The composite path to the leaf whose expression is {@link #HIT}, or "?" if none. */
    private static String treePath(JsonNode node)
    {
        if (node.has("expression"))
        {
            return HIT.equals(node.get("expression").asText()) ? "" : "?";
        }
        if (node.has("not"))
        {
            return join("not", treePath(node.get("not")));
        }
        String key = node.has("all") ? "all" : "any";
        JsonNode members = node.get(key);
        for (int i = 0; i < members.size(); i++)
        {
            String sub = treePath(members.get(i));
            if (!"?".equals(sub))
            {
                return join(key + "[" + i + "]", sub);
            }
        }
        return "?";
    }


    private static String join(String step, String rest)
    {
        if ("?".equals(rest))
        {
            return "?";
        }
        return rest.isEmpty() ? step : step + "/" + rest;
    }


    @Test
    void theJsonEscapeHandlesQuotesAndBackslashes()
    {
        assertEquals("{\"expression\":\"A == \\\"x\\\\y\\\"\"}",
                ExprNesting.expression("A == \"x\\y\""));
        assertEquals("", ExprNesting.json(""));
    }
}
