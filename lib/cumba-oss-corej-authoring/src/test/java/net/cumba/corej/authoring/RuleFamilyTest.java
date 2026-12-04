package net.cumba.corej.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RuleFamilyTest
{

    @Test
    void of_takesLeadingAlphaRun()
    {
        assertEquals("CORE", RuleFamily.of("CORE-000351"));
        assertEquals("CORE", RuleFamily.of("CORE-DRAFT-900003"));
        assertEquals("FDA", RuleFamily.of("FDA-SD0001"));
        assertEquals("PMDA", RuleFamily.of("PMDA-AD0001"));
    }


    @Test
    void of_collapsesEverySubPrefixToTheFamilyToken()
    {
        // The CDISC family spans SDTM (CG), SEND, and ADaM (AD) after the ADAMCR->CDISC merge.
        assertEquals("CDISC", RuleFamily.of("CDISC-CG0001"));
        assertEquals("CDISC", RuleFamily.of("CDISC-SEND-0001"));
        assertEquals("CDISC", RuleFamily.of("CDISC-AD0059"));
    }


    @Test
    void of_returnsOtherForNonAlphaLead()
    {
        assertEquals("OTHER", RuleFamily.of("123"));
        assertEquals("OTHER", RuleFamily.of("-X"));
    }


    @Test
    void of_handlesAllLetters()
    {
        assertEquals("ABC", RuleFamily.of("ABC"));
    }


    @Test
    void fileToken_isLowerCased()
    {
        assertEquals("core", RuleFamily.fileToken("CORE-000351"));
        assertEquals("cdisc", RuleFamily.fileToken("CDISC-AD0059"));
        assertEquals("pmda", RuleFamily.fileToken("PMDA-SD0001"));
    }


    /**
     * {@code PLAN-feature-rule-editor-packaging} PK-C2: the family rosters the release split reads
     * (moved from the corpus's {@code CorpusPaths}): disjoint, DRAFT the one unreleased family.
     */
    @Test
    void theRostersAreDisjointAndDraftIsUnreleased()
    {
        assertEquals(List.of("CDISC", "COREJ", "FDA", "PMDA"), RuleFamily.RELEASED);
        assertEquals(List.of("DRAFT"), RuleFamily.UNRELEASED);
        Set<String> both = new HashSet<>(RuleFamily.RELEASED);
        both.retainAll(RuleFamily.UNRELEASED);
        assertTrue(both.isEmpty(), "a family is released or not, never both: " + both);
        assertEquals("DRAFT", RuleFamily.of("DRAFT-000001"));
        assertEquals("COREJ", RuleFamily.of("COREJ-SDTM-0001"));
    }
}
