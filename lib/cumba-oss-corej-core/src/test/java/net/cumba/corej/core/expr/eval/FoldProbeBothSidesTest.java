package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-corej-case-insensitive-compare} CI-Q7 / CI-Q8 (a), owner 2026-10-24: <i>"Regarding
 * upper, agreed to the load error. Should be upper on both sides."</i> — a fold probe's other side
 * is an in-case literal or the same fold written explicitly, else a load error naming the fix
 * ("fold both sides"); the self-comparison {@code upper(E) ==|!= E}, a case test, is exempt.
 */
class FoldProbeBothSidesTest
{

    private static Rule load(String check) throws java.io.IOException
    {
        String body = "{\"Core\":{\"Id\":\"CI-1\"},\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}},"
                + "\"Bindings\":[{\"name\":\"$set\",\"expression\":\"[\\\"A\\\", \\\"B\\\"]\"},"
                + "{\"name\":\"$u\",\"expression\":\"upper($set)\"},"
                + "{\"name\":\"$b\",\"expression\":\"\\\"A\\\"\"}],"
                + "\"Check\":{\"expression\":\"" + check.replace("\"", "\\\"")
                + "\"},\"Outcome\":{\"Message\":\"m\"}}";
        return RulePackageLoader.loadFromString("{\"rules\":{\"CI-1\":" + body + "}}").getRules()
                .get("CI-1");
    }

    // ---------------------------------------------------------------- CI-Q7 / CI-Q8 (a)


    @Test
    @DisplayName("CI-Q7: a fold probe against a side not provably in its case is a load error")
    void anUnfoldedOtherSideIsALoadError() throws Exception
    {
        for (String check : List.of("upper(X) in $set", "upper(X) not in $u", "upper(X) == $b",
                "upper(X) == Y", "Y != upper(X)", "upper(X) == concat(upper(Y), \"LNKGRP\")",
                "upper(X) == lower(Y)", "upper(X) in lower($set)", "lower(X) not in upper($set)",
                "upper(X) in X", "upper(substring(X, 1, 2)) in $u"))
        {
            Rule r = load(check);
            assertNotNull(r.getLoadError(), check + " must fail to load");
            assertTrue(r.getLoadError().contains("fold both sides")
                    && r.getLoadError().contains("CI-Q7"), check + ": " + r.getLoadError());
        }
        assertTrue(load("upper(X) == lower(Y)").getLoadError().contains("opposite fold"));
        assertTrue(load("upper(X) in $set").getLoadError()
                .contains("fold both sides: upper(X) in upper($list)"));
    }


    @Test
    @DisplayName("CI-Q7 / CI-Q8: the same fold, an in-case literal and the self-comparison load")
    void theSameFoldALiteralAndTheSelfComparisonLoad() throws Exception
    {
        for (String check : List.of("upper(X) == upper(Y)", "upper(X) in upper($set)",
                "upper(X) not in upper($u)", "upper(X) == \"A\"", "\"A\" != upper(X)",
                "upper(X) == \"1\"", "lower(X) == lower(Y)", "lower(X) in lower($set)",
                "upper(X) == upper(concat(Y, \"LNKGRP\"))", "upper(X) in [\"A\", \"B\"]",
                // CI-Q8 (a): the case test "X is not upper-case"
                "X != upper(X)", "upper(X) != X", "value() != upper(value())"))
        {
            Rule r = load(check);
            assertNull(r.getLoadError(), check + ": " + r.getLoadError());
        }
    }
}
