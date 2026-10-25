package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-language-retirements} phase 2 (F13, Q1 / Q10): {@code is_valid_duration} gains
 * {@code negative=} — default {@code false}, its fixed reading until now, so its shipped callers
 * keep their meaning (Q10 (a)); a literal or a dataset-level condition written in place, as every
 * per-call boolean flag takes one (Q10 (ii), {@code PLAN-binding-substitutability-e6-gaps} BF-Q1
 * (a)). {@code not is_valid_duration(x, negative=B)} is then exactly the retired
 * {@code invalid_duration(x, negative=B)} at both values — a missing or {@code ""} cell is no valid
 * duration either way — and {@code invalid_duration(x)} (default {@code true}) was
 * {@code not is_valid_duration(x, negative=true)}. Since phase 3b {@code invalid_duration} is
 * retired (a load error with the hint naming this spelling).
 */
class IsValidDurationNegativeTest
{

    /** Rows: unsigned, signed, blank, missing, malformed, a signed week. */
    private static final IDataTable T = MockTable.of().name("EX")
            .col("X", "PT1H", "-PT30M", "", null, "P1X", "-P2W").build();

    private static final EvaluationContext CTX = EvaluationContext.builder().table(T).build();

    private static BitSet eval(String expression)
    {
        return NativeExprEvaluator.evaluate(CheckExpressionParser.parse(expression), CTX);
    }


    @Test
    void theDefaultIsTheUnsignedGrammarAndNegativeTrueAdmitsTheSign()
    {
        assertEquals("{0}", eval("is_valid_duration(X)").toString());
        assertEquals("{0}", eval("is_valid_duration(X, negative=false)").toString());
        assertEquals("{0, 1, 5}", eval("is_valid_duration(X, negative=true)").toString());
        assertEquals("{0, 1, 5}", eval("is_valid_duration(X, true)").toString(),
                "positional, as every parameter binds");
    }


    /**
     * The F13 differential, pinned: phase 2 ran both spellings side by side while both loaded and
     * found the negation of the new parameter equal to the retired {@code invalid_duration} at both
     * values and at its default ({@code true}) on every planted row (signed, unsigned, blank,
     * missing, malformed) and on an absent column; phase 3b retired {@code invalid_duration}, so
     * its answers live on here as the oracle.
     */
    @Test
    void theNegationAnswersAsTheRetiredInvalidDurationDidAtBothValues()
    {
        // invalid_duration(X, negative=true) and its default: blank, missing, malformed
        assertEquals("{2, 3, 4}", eval("not is_valid_duration(X, negative=true)").toString());
        // invalid_duration(X, negative=false): the two signed values too
        assertEquals("{1, 2, 3, 4, 5}",
                eval("not is_valid_duration(X, negative=false)").toString());
        for (String negative : List.of("true", "false"))
        {
            assertEquals("{0, 1, 2, 3, 4, 5}",
                    eval("not is_valid_duration(ZZ, negative=" + negative + ")").toString(),
                    "an absent column is blank on every row: negative=" + negative);
        }
    }


    @Test
    void aMissingOrBlankCellIsNoValidDurationAtBothValues()
    {
        for (String negative : List.of("true", "false"))
        {
            BitSet valid = eval("is_valid_duration(X, negative=" + negative + ")");
            assertTrue(!valid.get(2) && !valid.get(3), negative + ": " + valid);
            BitSet absent = eval("is_valid_duration(ZZ, negative=" + negative + ")");
            assertEquals("{}", absent.toString(), "an absent column is blank on every row");
        }
    }


    @Test
    void aDatasetLevelConditionIsTheFlagAsItsValueIs()
    {
        assertEquals(eval("is_valid_duration(X, negative=true)"),
                eval("is_valid_duration(X, negative=(1 == 1))"));
        assertEquals(eval("is_valid_duration(X, negative=false)"),
                eval("is_valid_duration(X, negative=(1 == 2))"));
    }


    @Test
    void aPerRowConditionIsALoadError() throws IOException
    {
        String error = load("is_valid_duration(X, negative=(X == \"A\"))");
        assertNotNull(error, "a per-row flag has no one value per run");
        assertTrue(error.contains("negative"), error);
        assertNull(load("is_valid_duration(X, negative=(1 == 1))"));
        assertNull(load("is_valid_duration(X, negative=true)"));
    }


    private static String load(String check) throws IOException
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "T-IVD"));
        rule.put("Check", Map.of("expression", check));
        rule.put("Outcome", Map.of("Message", "m"));
        return RulePackageLoader
                .loadFromString(
                        new ObjectMapper().writeValueAsString(Map.of("rules", Map.of("x", rule))))
                .getRules().get("x").getLoadError();
    }
}
