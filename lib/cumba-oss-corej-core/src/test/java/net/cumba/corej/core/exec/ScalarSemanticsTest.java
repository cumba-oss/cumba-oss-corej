package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * CJ-2 W7 (BOUND): {@link ScalarSemantics}' tolerant numeric equality at its exact boundary.
 */
class ScalarSemanticsTest
{

    /**
     * Step C's {@code |a-b| <= ε} includes ε itself: at the default 12 digits ε is
     * {@code max(|a|,|b|) * 1e-11}, so {@code 1e12} and {@code 999999999990} (exactly ε = 10 apart)
     * are equal, and one more unit apart they are not.
     */
    @Test
    void numericEqualityIncludesTheToleranceItself()
    {
        double a = 1e12;
        double b = 999_999_999_990.0;
        assertEquals(10.0, ScalarSemantics.tolerance(a, b), "premise: ε at the default 12 digits");
        assertEquals(ScalarSemantics.tolerance(a, b), Math.abs(a - b), "premise: exactly ε apart");
        assertTrue(ScalarSemantics.numericEquals(a, b));
        assertTrue(ScalarSemantics.numericEquals(b, a));
        assertFalse(ScalarSemantics.numericEquals(a, 999_999_999_989.0), "beyond ε");
    }
}
