package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Boundaries of {@link RuleTestCdt}'s parser the other directive tests leave open: a
 * {@code product=} value that is not a bare id because of a leading {@code /}, the exact
 * {@code substandard=} diagnostic for a missing and for an unknown TIG leg, a
 * {@code #collected-dates} token with an empty key, and the scope of the TIG leg-agreement check.
 */
class RuleTestCdtBoundaryEdgesTest
{

    private static final String DATASET = """
            dataset ADSL
            col USUBJID type=Char
            ---
            01
            ---
            """;

    private static RuleTestScenario parse(String aDirectives)
    {
        return RuleTestCdt.parse("#!RuleTest\n#test CDISC-XX0001 expect=violation domain=ADSL\n"
                + aDirectives + DATASET, "t", null);
    }


    private static String refusal(String aDirectives)
    {
        return assertThrows(RuleTestCdtException.class, () -> parse(aDirectives)).getMessage();
    }


    /**
     * A {@code product=} value whose {@code /} is its FIRST character is not a bare id (a bare id
     * has no {@code /} at all): it is refused as no ADaM-family key, never with the bare-id
     * diagnostic that tells the author to start the id with {@code adam}.
     */
    @Test
    void aLeadingSlashProductIsNoBareId()
    {
        String message = refusal(
                "#library-ref standard=adamig version=1-3 product=/adam-tte-1-0\n");
        assertTrue(message.startsWith("t:3:"), message);
        assertTrue(message.contains("product=/adam-tte-1-0 is not an ADaM-family metadata product"),
                message);
        assertFalse(message.contains("bare id"), message);
    }


    /**
     * {@code standard=tig} without {@code substandard=} says it got {@code none}; an unknown leg is
     * quoted as written.
     */
    @Test
    void aTigRefNamesTheLegItGot()
    {
        assertTrue(refusal("#library-ref standard=tig version=1-0\n")
                .contains("(sdtm, send, cdash or adam), got none — "));
        assertTrue(refusal("#library-ref standard=tig version=1-0 substandard=Pk\n")
                .contains("(sdtm, send, cdash or adam), got 'Pk' — "));
    }


    /**
     * A {@code #collected-dates} token whose {@code =} is its first character has an empty key: it
     * is the directive's own {@code key=value} refusal, not an unknown-key error from the engine.
     */
    @Test
    void aCollectedDatesTokenWithAnEmptyKeyIsNoKeyValue()
    {
        assertEquals("t:3: #collected-dates: expected key=value, got '=DD.MM.YYYY'",
                refusal("#collected-dates =DD.MM.YYYY\n"));
    }


    /**
     * The TIG leg-agreement check binds only a {@code standard=tig} ref, the one that names a leg
     * (its javadoc: "a scenario naming its TIG leg twice"): an SDTMIG ref has no leg to disagree
     * with a TIG run product's, so the pair parses and keeps both declarations.
     */
    @Test
    void theLegAgreementCheckBindsOnlyATigRef()
    {
        RuleTestScenario s = parse(
                "#library-ref standard=sdtmig version=3-4\n#run-product tig/1-0/sdtm\n");
        assertEquals("tig/1-0/sdtm", s.getRunProduct());
        assertFalse(s.getLibraryRef().isTig());
        assertNull(s.getLibraryRef().getSubstandard());
    }

}
