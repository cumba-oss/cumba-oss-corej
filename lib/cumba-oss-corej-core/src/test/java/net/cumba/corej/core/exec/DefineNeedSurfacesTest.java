package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.model.Rule;
import org.junit.jupiter.api.Test;

/**
 * The {@link DefineNeed} surfaces {@code DefineNeedTest} leaves unexercised: a Define read in the
 * Precondition, in a binding no condition reaches, in a call's keyword argument, inside a list
 * literal, and as a bare {@code define_*} operand — each one an unguarded read.
 */
class DefineNeedSurfacesTest
{

    private static final DefineNeed UNGUARDED = new DefineNeed(true, true);

    private static DefineNeed of(String expression)
    {
        return DefineNeed.ofExpr(CheckExpressionParser.parse(expression));
    }


    private static Rule rule(String members) throws IOException
    {
        return RulePackageLoader.loadFromString("{\"rules\":{\"DN\":{\"Core\":{\"Id\":\"DN\"},"
                + "\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}}," + members
                + ",\"Outcome\":{\"Message\":\"m\"}}}}").getRules().get("DN");
    }


    /** A Precondition reading the Define needs it though the Check does not. */
    @Test
    void aPreconditionReadIsANeed() throws IOException
    {
        Rule r = rule("\"Precondition\":{\"expression\":\"var_label(\\\"AESER\\\", "
                + "\\\"DEFINE\\\") == \\\"x\\\"\"},\"Check\":{\"expression\":\"AESER == \\\"Y\\\"\"}");
        assertEquals(UNGUARDED, DefineNeed.of(r));
    }


    /** A binding no condition reaches is still evaluated: its Define read is an unguarded need. */
    @Test
    void anUnreachedBindingsReadIsANeed() throws IOException
    {
        Rule r = rule("\"Bindings\":[{\"name\":\"$cl\",\"expression\":"
                + "\"var_codelist_coded_values(\\\"AESER\\\", \\\"DEFINE\\\")\"}],"
                + "\"Check\":{\"expression\":\"define_available() and AESER == \\\"Y\\\"\"}");
        assertEquals(UNGUARDED, DefineNeed.of(r));
    }


    /** A read in a keyword argument counts, and the guard reaches it like any argument. */
    @Test
    void aKeywordArgumentsReadIsANeed()
    {
        assertEquals(UNGUARDED, of("count(AESER, domain=var_label(\"AESER\", \"DEFINE\")) > 0"));
        assertEquals(new DefineNeed(true, false), of(
                "define_available() and count(AESER, domain=var_label(\"AESER\", \"DEFINE\")) > 0"));
    }


    /** A read inside a list literal counts. */
    @Test
    void aListItemsReadIsANeed()
    {
        assertEquals(UNGUARDED, of("AESER in [var_label(\"AESER\", \"DEFINE\")]"));
        assertEquals(new DefineNeed(true, false),
                of("define_available() and AESER in [var_label(\"AESER\", \"DEFINE\")]"));
    }


    /** A bare {@code define_*} operand reads the Define. */
    @Test
    void aBareDefineOperandIsANeed()
    {
        assertEquals(UNGUARDED, of("define_variable_label == \"x\""));
        assertEquals(new DefineNeed(true, false),
                of("define_available() and define_variable_label == \"x\""));
    }

}
