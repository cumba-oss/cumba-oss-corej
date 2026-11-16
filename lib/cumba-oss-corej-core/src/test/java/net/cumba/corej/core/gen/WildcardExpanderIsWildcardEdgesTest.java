package net.cumba.corej.core.gen;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@link WildcardExpander#isWildcard} edges: a qualified name is judged by its variable half only
 * when it HAS one (W3d) — a name ending in its dot is judged whole, so its capture letters still
 * mark it a wildcard; a {@code /.../} regex is no wildcard template.
 */
class WildcardExpanderIsWildcardEdgesTest
{

    /** {@code TRTxxP.} has no variable half: judged whole, {@code xx} marks a wildcard. */
    @Test
    void aNameEndingInItsDotIsJudgedWhole()
    {
        assertTrue(WildcardExpander.isWildcard("TRTxxP."));
        assertTrue(WildcardExpander.isWildcard("j.TRTxxP"), "the variable half of j.TRTxxP");
        assertFalse(WildcardExpander.isWildcard("J.TRT01P"));
        assertFalse(WildcardExpander.isWildcard("AE."), "no marker in the whole name");
    }


    /** A regex is no template; the shortest {@code /x/} is a regex too. */
    @Test
    void aRegexIsNoWildcard()
    {
        assertFalse(WildcardExpander.isWildcard("/x/"));
        assertFalse(WildcardExpander.isWildcard("//"), "two slashes, no marker");
    }
}
