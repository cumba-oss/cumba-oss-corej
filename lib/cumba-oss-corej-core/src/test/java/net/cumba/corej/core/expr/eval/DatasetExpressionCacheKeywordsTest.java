package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.cumba.corej.core.expr.CheckExpressionParser;
import org.junit.jupiter.api.Test;

/**
 * {@link DatasetExpressionCache#isPure}'s keyword rule ({@code PLAN-corej-case-insensitive-compare}
 * CI-Q6 (a)): a pure function stays a cache candidate with a literal boolean
 * {@code case_sensitive=} — part of its canonical text — and with no other keyword, nor with a
 * {@code case_sensitive=} that is not a boolean literal.
 */
class DatasetExpressionCacheKeywordsTest
{

    private static boolean pure(String text)
    {
        return DatasetExpressionCache.isPure(CheckExpressionParser.parse(text));
    }


    /** A literal boolean {@code case_sensitive=} keeps the call a candidate, either value. */
    @Test
    void aLiteralCaseSensitiveFlagIsPure()
    {
        assertTrue(pure("contains(AETERM, \"x\")"), "the control");
        assertTrue(pure("contains(AETERM, \"x\", case_sensitive=false)"));
        assertTrue(pure("starts_with(AETERM, \"x\", case_sensitive=true)"));
    }


    /**
     * Another keyword, or a {@code case_sensitive=} reading a column or holding a non-boolean
     * literal, is no candidate.
     */
    @Test
    void anyOtherKeywordOrFlagValueIsImpure()
    {
        assertFalse(pure("contains(AETERM, \"x\", other=false)"));
        assertFalse(pure("contains(AETERM, \"x\", case_sensitive=AESEV)"));
        assertFalse(pure("contains(AETERM, \"x\", case_sensitive=\"false\")"));
    }
}
