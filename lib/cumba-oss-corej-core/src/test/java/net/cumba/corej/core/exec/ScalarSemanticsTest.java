package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * CJ-2 W7 (BOUND): {@link ScalarSemantics}' tolerant numeric equality at its exact boundary.
 */
@Timeout(value = 1, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ScalarSemanticsTest
{

    /**
     * Step C's {@code |a-b| <= ε} includes ε itself: at the default 12 digits ε is
     * {@code max(|a|,|b|) / 10^11}, so {@code 1e12} and {@code 999999999990} (exactly ε = 10 apart)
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


    /** One step of the multiplication: {@code 10^1} is ten, {@code 10^2} a hundred. */
    @Test
    void theFirstPowersOfTenAreTheirProducts()
    {
        assertEquals(10.0d, ScalarSemantics.exactPowerOfTen(1));
        assertEquals(100.0d, ScalarSemantics.exactPowerOfTen(2));
    }


    /**
     * Every divisor the digits setting can select (10^0..10^16) is the exact power of ten.
     */
    @Test
    void everySelectablePowerOfTenIsExact()
    {
        for (int n = 0; n <= 16; n++)
        {
            assertEquals(BigDecimal.TEN.pow(n).doubleValue(), ScalarSemantics.exactPowerOfTen(n),
                    "10^" + n);
        }
    }


    /**
     * ε is the correctly rounded {@code max(|a|,|b|) / 10^(N-1)} at every magnitude, so it is the
     * same double on every platform. {@code max * Math.pow(10, -(N-1))} is not: {@code Math.pow}
     * may be 1 ulp off and is platform dependent (macOS/aarch64 gave {@code 10.000000000000002} for
     * the premise above, Linux/x86_64 {@code 10.0}), and even an exact {@code 1e-11} rounds the
     * product a second time.
     */
    // new BigDecimal(double) is the point: the exact binary value, divided exactly
    @SuppressWarnings("PMD.AvoidDecimalLiteralsInBigDecimalConstructor")
    @Test
    void toleranceIsTheCorrectlyRoundedQuotientAtEveryMagnitude()
    {
        BigDecimal divisor = BigDecimal.TEN.pow(ScalarSemantics.toleranceDigits() - 1);
        SplittableRandom random = new SplittableRandom(42);
        for (int i = 0; i < 10_000; i++)
        {
            double a = Math.scalb(1 + random.nextDouble(), random.nextInt(-1000, 1000));
            double b = a * random.nextDouble();
            double expected = new BigDecimal(a).divide(divisor).doubleValue();
            assertEquals(expected, ScalarSemantics.tolerance(a, b),
                    "tolerance(" + a + ", " + b + ")");
            assertEquals(expected, ScalarSemantics.tolerance(-b, -a),
                    "tolerance(" + -b + ", " + -a + ")");
        }
    }
}
