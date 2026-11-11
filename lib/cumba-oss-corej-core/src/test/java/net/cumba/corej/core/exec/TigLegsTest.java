package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-engine-tig-standard-runs} X-17 (TX-D2, TX-D5, TX-D6) — the one table the family
 * readers below the kind decide a TIG leg by.
 */
class TigLegsTest
{

    @Test
    void eachLegReadsAsItsFamilysIg()
    {
        assertEquals("sdtmig", TigLegs.familyOfLeg("sdtm"));
        assertEquals("sendig", TigLegs.familyOfLeg("send"));
        assertEquals("cdashig", TigLegs.familyOfLeg("cdash"));
        assertEquals("adamig", TigLegs.familyOfLeg("ADaM"), "case-insensitive");
        assertNull(TigLegs.familyOfLeg("other"), "an unknown leg has no family (fail closed)");
        assertNull(TigLegs.familyOfLeg(null));
    }


    @Test
    void theLegIsTheTailOfTheLegQualifiedVersion()
    {
        assertEquals("send", TigLegs.legOf("1-0/send"));
        assertEquals("cdash", TigLegs.legOf(" 1-0/CDASH "));
        assertNull(TigLegs.legOf("1-0"), "a bare version names no leg");
        assertNull(TigLegs.legOf("1-0/"), "an empty leg segment names none");
        assertNull(TigLegs.legOf(null));
    }


    @Test
    void familyOfReadsTheLegOnlyForATigProvider()
    {
        assertEquals("sendig", TigLegs.familyOf("tig", "1-0/send"));
        assertEquals("adamig", TigLegs.familyOf("TIG", "1-0/adam"));
        assertNull(TigLegs.familyOf("tig", "1-0"), "a tig provider without a leg has no family");
        // every other standard passes through unchanged — the non-TIG answers stay as they were
        assertEquals("sdtmig", TigLegs.familyOf("sdtmig", "3-4"));
        assertEquals("sendig", TigLegs.familyOf("sendig", "dart-1-1/send"),
                "a non-tig version is never read for a leg");
        assertNull(TigLegs.familyOf(null, "1-0/sdtm"));
    }


    @Test
    void theLegQualifiedVersionIsTheStoreKeysTail()
    {
        assertEquals("1-0/send", TigLegs.legQualified("1-0", "SEND"));
        assertEquals("1-0", TigLegs.legQualified("1-0", null));
        assertEquals("1-0", TigLegs.legQualified("1-0", " "));
        assertTrue(TigLegs.isTig(" Tig "));
        assertFalse(TigLegs.isTig("tig-sdtm"), "a package standard token is no run standard");
        assertFalse(TigLegs.isTig(null));
    }
}
