package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Parser / writer coverage for the {@code #library-ref} directive — the declarative reference to a
 * real CDISC Library. Pure text round-trips; no network or Library access.
 */
class RuleTestCdtLibraryRefTest
{

    private static final String DATASET = """
            dataset ADSL
            col STUDYID type=Char
            col USUBJID type=Char
            col AGE type=Char
            ---
            CDISCPILOT01 | 01-701-1015 | 56
            ---
            """;

    private static String scenario(String aRefBlock)
    {
        return "#!RuleTest\n#test CDISC-AD0200 expect=violation domain=ADSL\n" + aRefBlock
                + DATASET;
    }

    // ---- parse --------------------------------------------------------------------


    @Test
    void parse_minimal_setsStandardAndVersion()
    {
        RuleTestScenario s = RuleTestCdt
                .parse(scenario("#library-ref standard=adamig version=1-3\n"), "t", null);
        LibraryRef ref = s.getLibraryRef();
        assertNotNull(ref);
        assertEquals("adamig", ref.getStandard());
        assertEquals("1-3", ref.getVersion());
        assertTrue(ref.getCtPackages().isEmpty());
        assertNull(ref.getSubstandard());
        // A ref scenario carries no inline synthetic provider.
        assertNull(s.getLibrary());
    }


    /**
     * {@code PLAN-corej-engine-followups-0e} D11: {@code companion=none} opts out of the host's
     * packaging-declared companion; any other value is a parse error (the companion comes from the
     * packaging, never from the scenario); the line round-trips.
     */
    @Test
    void parse_companionNone_isTheOnlyCompanionValue()
    {
        RuleTestScenario s = RuleTestCdt.parse(
                scenario("#library-ref standard=adamig version=1-3 companion=none\n"), "t", null);
        LibraryRef ref = s.getLibraryRef();
        assertNotNull(ref);
        assertEquals("none", ref.getCompanion());
        assertTrue(ref.declinesCompanion());
        assertFalse(
                RuleTestCdt.parse(scenario("#library-ref standard=adamig version=1-3\n"), "t", null)
                        .getLibraryRef().declinesCompanion(),
                "absent: the host decides");
        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> RuleTestCdt.parse(
                        scenario("#library-ref standard=adamig version=1-3 companion=sdtmig/3-4\n"),
                        "t", null));
        assertTrue(ex.getMessage().contains("companion=none"), ex.getMessage());
        String out = RuleTestCdt.toString(s);
        assertTrue(out.contains("#library-ref standard=adamig version=1-3 companion=none"), out);
        assertTrue(RuleTestCdt.parse(out, "rt", null).getLibraryRef().declinesCompanion(),
                "the opt-out round-trips");
    }


    /**
     * Re-pinned by {@code PLAN-engine-tig-standard-runs} TX-D9: {@code substandard=} is the TIG
     * leg, so the all-fields line is a TIG ref (it was {@code standard=sdtmig … substandard=sdtm},
     * the javadoc example, where the key was parsed and ignored — now a parse error, pinned in
     * {@code TigLibraryRefTest}).
     */
    @Test
    void parse_allFields_singleLine()
    {
        RuleTestScenario s = RuleTestCdt.parse(scenario(
                "#library-ref standard=tig version=1-0 ct=sdtmct-2024-09-27 substandard=SDTM\n"),
                "t", null);
        LibraryRef ref = s.getLibraryRef();
        assertNotNull(ref);
        assertEquals("tig", ref.getStandard());
        assertEquals("1-0", ref.getVersion());
        assertEquals(List.of("sdtmct-2024-09-27"), ref.getCtPackages());
        assertEquals("sdtm", ref.getSubstandard(), "the leg, lower-cased");
    }


    @Test
    void parse_multiLine_accumulatesCtAndOverridesScalars()
    {
        RuleTestScenario s = RuleTestCdt.parse(scenario("""
                #library-ref standard=adamig version=1-2 ct=adamct-2024-03-29
                #library-ref version=1-3 ct=adamct-2024-09-27
                """), "t", null);
        LibraryRef ref = s.getLibraryRef();
        assertNotNull(ref);
        assertEquals("adamig", ref.getStandard());
        // Later line overrides the scalar version.
        assertEquals("1-3", ref.getVersion());
        // ct= accumulates across lines, in order.
        assertEquals(List.of("adamct-2024-03-29", "adamct-2024-09-27"), ref.getCtPackages());
    }


    @Test
    void parse_noRef_leavesLibraryRefNull()
    {
        RuleTestScenario s = RuleTestCdt.parse(scenario(""), "t", null);
        assertNull(s.getLibraryRef());
    }

    // ---- rejection ----------------------------------------------------------------


    @Test
    void parse_missingStandard_rejected()
    {
        RuleTestCdtException ex = assertThrows(RuleTestCdtException.class,
                () -> RuleTestCdt.parse(scenario("#library-ref version=1-3\n"), "t", null));
        assertTrue(ex.getMessage().contains("missing required standard"), ex.getMessage());
    }


    @Test
    void parse_missingVersion_rejected()
    {
        RuleTestCdtException ex = assertThrows(RuleTestCdtException.class,
                () -> RuleTestCdt.parse(scenario("#library-ref standard=adamig\n"), "t", null));
        assertTrue(ex.getMessage().contains("missing required version"), ex.getMessage());
    }


    @Test
    void parse_unknownKey_rejected()
    {
        RuleTestCdtException ex = assertThrows(RuleTestCdtException.class,
                () -> RuleTestCdt.parse(
                        scenario("#library-ref standard=adamig version=1-3 useCase=tig\n"), "t",
                        null));
        assertTrue(ex.getMessage().contains("unknown key 'useCase'"), ex.getMessage());
    }


    @Test
    void parse_defineVersionKey_rejected()
    {
        RuleTestCdtException ex = assertThrows(RuleTestCdtException.class,
                () -> RuleTestCdt.parse(
                        scenario("#library-ref standard=adamig version=1-3 defineVersion=2-1\n"),
                        "t", null));
        assertTrue(ex.getMessage().contains("unknown key 'defineVersion'"), ex.getMessage());
    }


    @Test
    void parse_tokenWithoutEquals_rejected()
    {
        RuleTestCdtException ex = assertThrows(RuleTestCdtException.class, () -> RuleTestCdt
                .parse(scenario("#library-ref standard=adamig version=1-3 oops\n"), "t", null));
        assertTrue(ex.getMessage().contains("expected key=value"), ex.getMessage());
    }


    @Test
    void parse_refPlusInlineLibrary_rejected()
    {
        RuleTestCdtException ex = assertThrows(RuleTestCdtException.class,
                () -> RuleTestCdt.parse(scenario("""
                        #library-ref standard=adamig version=1-3
                        #library standard=adamig version=1-3
                        """), "t", null));
        assertTrue(ex.getMessage().contains("cannot be combined"), ex.getMessage());
    }


    @Test
    void parse_refPlusLibraryInclude_rejected()
    {
        RuleTestCdtException ex = assertThrows(RuleTestCdtException.class,
                () -> RuleTestCdt.parse(scenario("""
                        #library-ref standard=adamig version=1-3
                        #library-include some.yaml
                        """), "t", null));
        assertTrue(ex.getMessage().contains("cannot be combined"), ex.getMessage());
    }

    // ---- round-trip ---------------------------------------------------------------


    @Test
    void roundTrip_reEmitsLibraryRefLine()
    {
        // a TIG ref since TX-D9 (substandard= names the TIG leg; see parse_allFields_singleLine)
        RuleTestScenario original = RuleTestCdt.parse(scenario(
                "#library-ref standard=tig version=1-0 ct=sdtmct-2024-09-27 substandard=sdtm\n"),
                "orig", null);

        String out = RuleTestCdt.toString(original);
        assertTrue(out.contains("#library-ref standard=tig version=1-0"), out);

        LibraryRef rt = RuleTestCdt.parse(out, "rt", null).getLibraryRef();
        assertNotNull(rt);
        assertEquals("tig", rt.getStandard());
        assertEquals("1-0", rt.getVersion());
        assertEquals(List.of("sdtmct-2024-09-27"), rt.getCtPackages());
        assertEquals("sdtm", rt.getSubstandard());
    }


    @Test
    void roundTrip_multipleCtPackages_preserved()
    {
        RuleTestScenario original = RuleTestCdt.parse(scenario("""
                #library-ref standard=adamig version=1-3 ct=adamct-2024-03-29 ct=adamct-2024-09-27
                """), "orig", null);

        LibraryRef rt = RuleTestCdt.parse(RuleTestCdt.toString(original), "rt", null)
                .getLibraryRef();
        assertNotNull(rt);
        assertEquals(List.of("adamct-2024-03-29", "adamct-2024-09-27"), rt.getCtPackages());
        assertNull(rt.getSubstandard());
    }

    // ---- product= (PLAN-feature-cdt-multi-product-library-ref C5) ------------------------


    /**
     * MP-Q1 (b) / MP-Q3 (a) / T1: {@code product=} names an extra ADaM metadata product; the bare
     * id, the {@code standards/} form and any case canonicalise to {@code adam/<id>}; repeated over
     * lines, the extras accumulate in written order.
     */
    @Test
    void parse_product_canonicalisesAndAccumulatesInOrder()
    {
        for (String spelling : List.of("adam/adam-adae-1-0", "adam-adae-1-0",
                "standards/adam/adam-adae-1-0", "ADAM/ADAM-ADAE-1-0", "Adam-Adae-1-0"))
        {
            LibraryRef ref = RuleTestCdt.parse(
                    scenario("#library-ref standard=adamig version=1-1 product=" + spelling + "\n"),
                    "t", null).getLibraryRef();
            assertNotNull(ref);
            assertEquals(List.of("adam/adam-adae-1-0"), ref.getProducts(), spelling);
        }
        LibraryRef two = RuleTestCdt.parse(scenario("""
                #library-ref standard=adamig version=1-3 product=adam-tte-1-0
                #library-ref product=adam/adam-nca-1-0
                """), "t", null).getLibraryRef();
        assertNotNull(two);
        assertEquals(List.of("adam/adam-tte-1-0", "adam/adam-nca-1-0"), two.getProducts());
        assertEquals(List.of(),
                RuleTestCdt.parse(scenario("#library-ref standard=adamig version=1-3\n"), "t", null)
                        .getLibraryRef().getProducts(),
                "no product= — no extras");
    }


    /**
     * C5: the writer emits one {@code product=} per extra, after the {@code ct=} loop; it
     * round-trips.
     */
    @Test
    void roundTrip_products_writtenCanonicalAfterCt()
    {
        RuleTestScenario original = RuleTestCdt
                .parse(scenario("#library-ref standard=adamig version=1-3 ct=adamct-2024-09-27"
                        + " product=adam-adae-1-0 product=adam/adam-tte-1-0\n"), "orig", null);
        String out = RuleTestCdt.toString(original);
        assertTrue(out.contains("#library-ref standard=adamig version=1-3 ct=adamct-2024-09-27"
                + " product=adam/adam-adae-1-0 product=adam/adam-tte-1-0"), out);
        LibraryRef rt = RuleTestCdt.parse(out, "rt", null).getLibraryRef();
        assertEquals(original.getLibraryRef(), rt);
    }


    /**
     * MP-Q4 (a) / T1 / T2: each refusal is a parse error naming the line — {@code product=} on a
     * non-ADaM ref (even when {@code standard=} comes on a later line), a non-ADaM-family key, a
     * bare id not starting with {@code adam}, an {@code adam…} id naming no ADaM product (a CT
     * package), the primary product itself, the same key twice.
     */
    @Test
    void parse_product_refusalsNameTheLine()
    {
        assertRefused(
                "#library-ref product=adam-adae-1-0\n#library-ref standard=sdtmig version=3-4\n",
                "t:3:", "ADaM");
        assertRefused("#library-ref standard=adamig version=1-3 product=sdtmig/3-4\n", "t:3:",
                "sdtmig/3-4");
        assertRefused("#library-ref standard=adamig version=1-3 product=sdtmig-3-4\n", "t:3:",
                "sdtmig-3-4");
        assertRefused("#library-ref standard=adamig version=1-3 product=adam/adamig-1-3\n", "t:3:",
                "primary");
        assertRefused("#library-ref standard=adamig version=1-3 product=adam-tte-1-0\n"
                + "#library-ref product=ADAM/adam-tte-1-0\n", "t:4:", "twice");
        // a CT package id starts with adam too: refused at parse, never a silently skipped
        // product (review LOW, cdt-multi)
        assertRefused("#library-ref standard=adamig version=1-3 product=adamct-2025-09-26\n",
                "t:3:", "names no ADaM product");
        assertRefused("#library-ref standard=adamig version=1-3 product=adam/adamct-2025-09-26\n",
                "t:3:", "a CT package goes in ct=");
        RuntimeException unknown = assertThrows(RuntimeException.class,
                () -> RuleTestCdt.parse(
                        scenario("#library-ref standard=adamig version=1-3 products=x\n"), "t",
                        null));
        assertTrue(unknown.getMessage().contains("unknown key 'products'")
                && unknown.getMessage().contains("ct, product,"), unknown.getMessage());
    }


    private static void assertRefused(String aRefBlock, String aLinePrefix, String aToken)
    {
        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> RuleTestCdt.parse(scenario(aRefBlock), "t", null), aRefBlock);
        assertTrue(ex.getMessage().startsWith(aLinePrefix) && ex.getMessage().contains(aToken),
                ex.getMessage());
    }
}
