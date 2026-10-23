package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Covers {@link SplitDatasetUtil} — the shared helper for unsplit-name canonicalization (Fix #1
 * dedup, Fix #12 letter-suffix recognition); a name is a split exactly when the result is shorter.
 */
class SplitDatasetUtilTest
{

    // ---- Digit-suffix splits ----

    @Test
    void digitSuffix_regular()
    {
        assertEquals("LB", SplitDatasetUtil.unsplitName("LB1"));
        assertEquals("AE", SplitDatasetUtil.unsplitName("AE2"));
        assertEquals("LB", SplitDatasetUtil.unsplitName("LB10"));
    }


    @Test
    void digitSuffix_supp()
    {
        assertEquals("SUPPDM", SplitDatasetUtil.unsplitName("SUPPDM1"));
    }


    @Test
    void digitSuffix_ap()
    {
        assertEquals("APMH", SplitDatasetUtil.unsplitName("APMH1"));
    }

    // ---- Letter-suffix SUPP/AP splits (Fix #12) ----


    @Test
    void letterSuffix_supp()
    {
        assertEquals("SUPPLBH", SplitDatasetUtil.unsplitName("SUPPLBHM"));
        assertEquals("SUPPFAC", SplitDatasetUtil.unsplitName("SUPPFACM"));
        assertEquals("SUPPAE", SplitDatasetUtil.unsplitName("SUPPAEX"));
    }


    @Test
    void letterSuffix_ap()
    {
        assertEquals("APFA", SplitDatasetUtil.unsplitName("APFAC"));
        assertEquals("APFAC", SplitDatasetUtil.unsplitName("APFACM"));
    }

    // ---- Non-splits ----


    @Test
    void nonSplits_plainDomains()
    {
        assertEquals("AE", SplitDatasetUtil.unsplitName("AE"));
        assertEquals("SUPPLB", SplitDatasetUtil.unsplitName("SUPPLB"));
        assertEquals("APFA", SplitDatasetUtil.unsplitName("APFA"));
    }


    /**
     * {@code SUPPQUAL} is the generic supplemental-qualifier dataset (SDTMIG §8.4), not a split of
     * a {@code SUPPQUA} parent: it has the letter-split shape ({@code SUPP} + 3 letters + 1 letter)
     * and was cut to {@code SUPPQUA} (runbook table B, CL; coordinator D8 — a recorded correction).
     */
    @Test
    void nonSplits_suppqualIsNotALetterSplit()
    {
        assertEquals("SUPPQUAL", SplitDatasetUtil.unsplitName("SUPPQUAL"));
        assertEquals("SUPPQUAL", SplitDatasetUtil.unsplitName("SUPPQUAL1"),
                "a digit split of SUPPQUAL unsplits to SUPPQUAL");
        assertEquals("SUPPQUA", SplitDatasetUtil.unsplitName("SUPPQUAX"),
                "the letter-split shape beside it stays a split");
    }


    @Test
    void nullAndEdgeCases()
    {
        // Names with leading digits or mixed case are not splits
        assertEquals(null, SplitDatasetUtil.unsplitName(null));
        assertEquals("", SplitDatasetUtil.unsplitName(""));
    }


    /**
     * CJ-2 W2 (SCAN) — the trailing-digit scan runs to the name's first character: a name that is
     * all digits has no letter base and is no split; a one-letter base or three digits are none
     * either.
     */
    @ParameterizedTest
    @CsvSource(
    {
            "7, 7", "12, 12", "123, 123", "L1, L1", "LB123, LB123", "LB, LB", "LB01, LB",
            "1LB2, 1LB2"
    })
    void aNameWithoutALetterBaseOfTwoIsNoDigitSplit(String name, String unsplit)
    {
        assertEquals(unsplit, SplitDatasetUtil.unsplitName(name));
    }


    /**
     * CJ-2 W7 (BOUND): the letter-split shapes at their upper length bounds — an 11-character SUPP
     * name and a 7-character AP name are splits, one character more is none — and {@code Z} is an
     * uppercase letter of a split name.
     */
    @ParameterizedTest
    @CsvSource(
    {
            "SUPPABCDEFX, SUPPABCDEF", "SUPPABCDEFGX, SUPPABCDEFGX", "APFACMX, APFACM",
            "APFACMXY, APFACMXY", "SUPPAEZ, SUPPAE", "APZZ1, APZZ"
    })
    void theLetterSplitLengthBoundsAndTheLetterZ(String name, String unsplit)
    {
        assertEquals(unsplit, SplitDatasetUtil.unsplitName(name));
    }
}
