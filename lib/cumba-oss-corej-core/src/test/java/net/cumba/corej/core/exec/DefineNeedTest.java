package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.model.Rule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * {@code PLAN-bugfix-engine-leftovers} EB4 (EB-Q1 (c)): the {@code define_available()} guard
 * analysis behind {@link DefineNeed} — which Define reads a guard discharges, on every surface.
 */
class DefineNeedTest
{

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


    /** {@code (reads, unguarded)} per shape; the shipped carrier shapes first. */
    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|',
            textBlock = """
                    # CDISC-CG0387's two levels: every read behind the guard
                    not empty(AESER) and (AESER not in ["Y", "N", "U", "NA"] or define_available() and var_has_codelist("AESER", "DEFINE") == true and AESER not in var_codelist_coded_values("AESER", "DEFINE")) | true | false
                    not empty(AESER) and AESER in ["U", "NA"] and (not define_available() or var_has_codelist("AESER", "DEFINE") != true) | true | false
                    # unguarded: no guard, a read before its guard, a guard of the wrong polarity
                    not empty(AEPRESP) and AEPRESP not in var_codelist_coded_values("AEPRESP", "DEFINE") | true | true
                    var_has_codelist("AESER", "DEFINE") == true and define_available() | true | true
                    not define_available() and var_has_codelist("AESER", "DEFINE") == true | true | true
                    define_available() or var_has_codelist("AESER", "DEFINE") == true | true | true
                    # a guard reaches through nesting, negation, comparisons and arguments
                    define_available() and (AESER == "Q" or (AESEV == "X" and var_label("AESER", "DEFINE") == "L")) | true | false
                    not (not define_available() or var_has_codelist("AESER", "DEFINE") == true) | true | false
                    define_available() and AESER not in split_by(var_codelist_coded_values("AESER", "DEFINE"), ";") | true | false
                    # one unguarded read is enough
                    define_available() and var_label("AESER", "DEFINE") == "L" or var_role("AESER", "DEFINE") == "R" | true | true
                    # every surface: per-record, decode match, registry capability
                    define_available() and vlm_has_method(varname()) != true | true | false
                    vlm_has_method(varname()) != true | true | true
                    AETERM in define_variable_names() | true | true
                    define_available() and AETERM not in define_variable_names() | true | false
                    # no Define read at all — the guard alone needs nothing
                    not define_available() | false | false
                    AESER == "Y" and var_label("AESER", "LIBRARY") == "x" | false | false
                    """)
    void theGuardDischargesTheReadsItPrecedes(String expression, boolean reads, boolean unguarded)
    {
        DefineNeed need = of(expression);
        assertEquals(reads, need.reads(), "reads: " + expression);
        assertEquals(unguarded, need.unguarded(), "unguarded: " + expression);
    }


    @Test
    void aBindingIsReadUnderItsUseSitesGuard() throws IOException
    {
        // guarded at its one use site
        Rule guarded = rule("\"Bindings\":[{\"name\":\"$cl\",\"expression\":"
                + "\"var_codelist_coded_values(\\\"AESER\\\", \\\"DEFINE\\\")\"}],"
                + "\"Check\":{\"expression\":\"define_available() and AESER not in $cl\"}");
        assertEquals(new DefineNeed(true, false), DefineNeed.of(guarded));
        // the same binding read once more, unguarded
        Rule twice = rule("\"Bindings\":[{\"name\":\"$cl\",\"expression\":"
                + "\"var_codelist_coded_values(\\\"AESER\\\", \\\"DEFINE\\\")\"}],"
                + "\"Check\":{\"expression\":\"define_available() and AESER not in $cl or "
                + "AETERM in $cl\"}");
        assertEquals(new DefineNeed(true, true), DefineNeed.of(twice));
        // a binding of a binding inherits the guard
        Rule chained = rule("\"Bindings\":[{\"name\":\"$cl\",\"expression\":"
                + "\"var_codelist_coded_values(\\\"AESER\\\", \\\"DEFINE\\\")\"},"
                + "{\"name\":\"$n\",\"expression\":\"count($cl)\"}],"
                + "\"Check\":{\"expression\":\"define_available() and $n > 2\"}");
        assertEquals(new DefineNeed(true, false), DefineNeed.of(chained));
    }


    @Test
    void eachLevelIsReadAndTheDefineUniverseCannotBeGuarded() throws IOException
    {
        Rule levels = rule("\"Check\":{\"ERROR\":{\"expression\":\"define_available() and "
                + "var_label(\\\"AESER\\\", \\\"DEFINE\\\") == \\\"x\\\"\"},"
                + "\"WARNING\":{\"expression\":\"var_role(\\\"AESER\\\", \\\"DEFINE\\\") == "
                + "\\\"y\\\"\",\"Message\":\"w\"}}");
        assertEquals(new DefineNeed(true, true), DefineNeed.of(levels),
                "the WARNING level reads the Define unguarded");
        Rule universe = rule("\"Variable_Universe\":\"Define\","
                + "\"Check\":{\"expression\":\"not define_available() and var_exists(varname())"
                + " == false\"}");
        assertEquals(new DefineNeed(true, true), DefineNeed.of(universe),
                "the ItemDefs ARE the rows: no guard discharges them");
    }


    @Test
    void theSkipNeedsAMissingProviderAndAnUndischargedRead()
    {
        DefineNeed guarded = new DefineNeed(true, false);
        DefineNeed unguarded = new DefineNeed(true, true);
        DefineNeed none = new DefineNeed(false, false);
        for (DefinePresence p : DefinePresence.values())
        {
            assertFalse(unguarded.skips(true, p), "a provider answers: " + p);
            assertFalse(none.skips(false, p), "no read, no need: " + p);
            assertTrue(unguarded.skips(false, p), "an unguarded read without a provider: " + p);
        }
        assertFalse(guarded.skips(false, DefinePresence.ABSENT),
                "no Define supplied: the guard is false and the no-Define arm runs");
        assertTrue(guarded.skips(false, DefinePresence.UNPARSEABLE),
                "supplied, no provider: the guard is true and the read would answer nothing");
        assertTrue(guarded.skips(false, DefinePresence.PARSED),
                "a PARSED presence without a provider (a hand-built context) is the same");
    }
}
