package net.cumba.corej.core.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * {@link MatchDataset#qualifierOf}: a bare key is qualified when it carries exactly one {@code .}
 * with text on BOTH sides. Each refusal below is one edge of that definition.
 */
class MatchDatasetQualifierOfTest
{

    @Test
    void oneDotWithTextOnBothSidesIsQualified()
    {
        assertEquals("DM", MatchDataset.qualifierOf("DM.RPATHCD"));
        assertEquals("D", MatchDataset.qualifierOf("D.X"), "one character either side suffices");
    }


    @Test
    void anythingElseIsUnqualified()
    {
        assertNull(MatchDataset.qualifierOf("USUBJID"), "no dot");
        assertNull(MatchDataset.qualifierOf(".RPATHCD"), "no text before the dot");
        assertNull(MatchDataset.qualifierOf("DM."), "no text after the dot");
        assertNull(MatchDataset.qualifierOf("."), "a dot alone");
        assertNull(MatchDataset.qualifierOf("DM.SUPP.QVAL"), "a second dot");
    }


    /**
     * {@link MatchDataset#keyQualifiers}: index-aligned with the declared keys — a sided element
     * holds its position with a {@code null}, so the qualifier after it stays at its own index.
     */
    @Test
    void theQualifiersStayIndexAlignedAcrossASidedElement() throws IOException
    {
        MatchDataset md = new ObjectMapper().readValue(
                "{\"Name\":\"DM\",\"Keys\":[\"DM.USUBJID\","
                        + "{\"left\":\"AESEQ\",\"right\":\"DMSEQ\"},\"STUDYID\",\"DM.RPATHCD\"]}",
                MatchDataset.class);
        assertEquals(Arrays.asList("DM", null, null, "DM"), md.keyQualifiers());
    }


    /**
     * CJ-2 C137: a sided element without a textual {@code left} contributes no key to
     * {@link MatchDataset#getKeys()}, so it contributes no qualifier either — the two lists stay
     * aligned for a malformed list too, and the qualified key after it is judged under its own name
     * ({@code checkSidedKeys} refuses the element itself).
     */
    @Test
    void aSidedElementWithoutALeftKeepsTheListsAligned() throws IOException
    {
        MatchDataset md = new ObjectMapper().readValue(
                "{\"Name\":\"TP\",\"Keys\":[{\"right\":\"TPSEQ\"},\"DM.RPATHCD\",\"STUDYID\"]}",
                MatchDataset.class);
        assertEquals(Arrays.asList("DM.RPATHCD", "STUDYID"), md.getKeys());
        assertEquals(Arrays.asList("DM", null), md.keyQualifiers());
    }
}
