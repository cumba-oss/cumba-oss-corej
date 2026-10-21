package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.jspecify.annotations.Nullable;

/**
 * Unit NC (owner 2026-10-21: <i>"N3: a rule with no check is a load error, agree?"</i> — agreed):
 * the assertion the tests that used to load a rule without a Check make now — its load error is the
 * keyed {@code [id] Check: the rule has no Check} refusal, whatever else it carries. The bindings
 * such a test judged are judged beside a Check that reads none of them.
 */
public final class NoCheckAssertions
{

    /** A Check that reads no binding and draws no finding of its own, for a binding's judgement. */
    public static final String NEUTRAL_CHECK = "USUBJID == \"x\"";

    private NoCheckAssertions()
    {
    }


    /**
     * Asserts that {@code loadError} is the no-Check refusal.
     *
     * @param loadError
     *            the rule's load error
     */
    public static void assertNoCheck(@Nullable String loadError)
    {
        assertTrue(loadError != null && loadError.contains("Check: the rule has no Check")
                && loadError.contains("a rule needs a Check"), String.valueOf(loadError));
    }
}
