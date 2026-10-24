package net.cumba.corej.core.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.corej.core.run.CompanionSdtmDefaults.Companion;
import org.junit.jupiter.api.Test;

/**
 * The companion-SDTM resolution contract after Plan 2 (R9/R10): <b>one tier</b> — the first
 * declared SDTM-family product — and <b>no house fallback</b>.
 *
 * <p>
 * ⛔ <b>What this file used to assert, and why those tests are gone.</b> It previously pinned three
 * further tiers: the {@code ADAMIG_TO_SDTMIG} table ({@code 1-0 → 3-1-2 … 1-3 → 3-4}), a
 * {@code DEFAULT_COMPANION_SDTMIG = "3-4"} guess for anything unmapped, and a TIG-ADaM derivation
 * that inferred the {@code sdtm} leg from the {@code adam} leg. R9 moved the table to packaging
 * data ({@code rules-src/package-standards.json}), R10 deleted the guess outright, and the
 * derivation became unnecessary once a TIG package declares all four legs. Those tests were
 * <b>deleted rather than adapted</b>: they pinned behaviour the plan deliberately removed, so
 * keeping them in any form would have re-asserted it.
 * </p>
 */
class CompanionSdtmDefaultsTest
{

    private static final List<String> ADAM_ONLY = List.of("standards/adam/adamig-1-3");

    // ------------------------------------------------------------------
    // The single surviving tier: a declared SDTM-family product
    // ------------------------------------------------------------------

    @Test
    void aDeclaredSdtmigProductResolves()
    {
        Companion c = CompanionSdtmDefaults
                .resolve(List.of("standards/adam/adamig-1-3", "standards/sdtmig/3-2"));
        assertNotNull(c);
        assertEquals("sdtmig", c.loaderStandard());
        assertEquals("3-2", c.loaderVersion());
    }


    @Test
    void aDeclaredSendigProductIsSdtmFamilyToo()
    {
        Companion c = CompanionSdtmDefaults
                .resolve(List.of("standards/adam/adamig-1-3", "standards/sendig/3-1-1"));
        assertNotNull(c);
        assertEquals("sendig", c.loaderStandard());
        assertEquals("3-1-1", c.loaderVersion());
    }


    @Test
    void aDeclaredTigSdtmLegIsSdtmFamily()
    {
        Companion c = CompanionSdtmDefaults
                .resolve(List.of("standards/tig/1-0/adam", "standards/tig/1-0/sdtm"));
        assertNotNull(c);
        assertEquals("tig", c.loaderStandard());
        assertEquals("1-0/sdtm", c.loaderVersion());
    }


    @Test
    void theFirstSdtmFamilyKeyInDeclarationOrderWins()
    {
        Companion c = CompanionSdtmDefaults.resolve(List.of("standards/adam/adamig-1-3",
                "standards/sdtmig/3-3", "standards/sdtmig/3-4"));
        assertNotNull(c);
        assertEquals("3-3", c.loaderVersion(), "first match wins, not last and not newest");
    }


    /**
     * ⛔ <b>R10, the load-bearing assertion.</b> An ADaM-only declaration used to fall through to
     * the house table and then to a {@code 3-4} guess. It must now resolve to NOTHING, so the
     * caller SKIPs {@code standard_domains} loudly instead of silently validating against a version
     * nobody chose.
     */
    @Test
    void anAdamOnlyDeclarationResolvesToNoCompanion()
    {
        assertNull(CompanionSdtmDefaults.resolve(ADAM_ONLY),
                "R10: no declared companion means NO companion — never a guessed SDTMIG");
    }


    /** ⛔ R9: the retired ADaMIG→SDTMIG version table must not answer from anywhere. */
    @Test
    void theRetiredAdamigVersionTableNoLongerAnswers()
    {
        for (String v : List.of("1-0", "1-1", "1-2", "1-3"))
        {
            assertNull(CompanionSdtmDefaults.resolve(List.of("standards/adam/adamig-" + v)),
                    "adamig " + v + " must no longer map to a companion in engine code");
        }
    }


    /**
     * ⛔ The TIG-ADaM derivation is retired: an {@code adam} leg alone no longer conjures the
     * {@code sdtm} leg. A TIG package declares all four legs, so the sdtm leg arrives declared.
     */
    @Test
    void aTigAdamLegAloneNoLongerDerivesTheSdtmLeg()
    {
        assertNull(CompanionSdtmDefaults.resolve(List.of("standards/tig/1-0/adam")),
                "the adam leg alone must not derive the sdtm leg any more");
    }


    @Test
    void anEmptyDeclarationResolvesToNoCompanion()
    {
        assertNull(CompanionSdtmDefaults.resolve(List.of()));
    }

    // ------------------------------------------------------------------
    // Surviving helpers — still used by the run header and the ADaM gate
    // ------------------------------------------------------------------


    @Test
    void declaresTigAdamMatchesOnlyTheAdamLeg()
    {
        assertTrue(CompanionSdtmDefaults.declaresTigAdam(List.of("standards/tig/1-0/adam")));
        assertFalse(CompanionSdtmDefaults.declaresTigAdam(List.of("standards/tig/1-0/sdtm")));
        assertFalse(CompanionSdtmDefaults.declaresTigAdam(List.of("standards/sdtmig/3-4")));
    }


    @Test
    void tigLegReturnsTheFirstDeclaredLeg()
    {
        assertEquals("adam", CompanionSdtmDefaults
                .tigLeg(List.of("standards/tig/1-0/adam", "standards/tig/1-0/sdtm")));
        // ⛔⛔ RESTORED (review finding R-18). This reversed-order case was deleted when the class
        // was rewritten, and it is the ONLY assertion that discriminates "the FIRST declared leg
        // wins" from "prefer the adam leg". Without it, a mutation making tigLeg prefer `adam`
        // survives the whole suite — and that exact distinction is what finding R-2 turned on: the
        // shipped TIG packages declare `adam` first, so first-wins silently routed every TIG run
        // onto the ADaM leg.
        assertEquals("sdtm",
                CompanionSdtmDefaults
                        .tigLeg(List.of("standards/tig/1-0/sdtm", "standards/tig/1-0/adam")),
                "the FIRST declared leg wins — this is not a preference for adam");
        assertNull(CompanionSdtmDefaults.tigLeg(List.of("standards/sdtmig/3-4")));
        assertNull(CompanionSdtmDefaults.tigLeg(List.of()), "no products, no leg");
    }


    @Test
    void declaredCompanionIsNullWithoutAnSdtmFamilyKey()
    {
        assertNull(CompanionSdtmDefaults.declaredCompanion(ADAM_ONLY));
    }

    // ---- PLAN-corej-engine-followups-0e D11: the one wrap both callers use ----------------------


    /** A provider that answers only what the wrap forwards. */
    private static net.cumba.corej.core.exec.MetadataProvider provider(String aStandard,
            List<String> aDomains)
    {
        return new net.cumba.corej.core.exec.MetadataProvider()
        {

            @Override
            public List<String> getRequiredVariables(String domain)
            {
                return List.of();
            }


            @Override
            public List<String> getExpectedVariables(String domain)
            {
                return List.of();
            }


            @Override
            public List<String> getColumnOrder(String domain)
            {
                return List.of();
            }


            @Override
            public boolean isDomainCustom(String domain)
            {
                return false;
            }


            @Override
            public List<String> getCodelistTerms(String codelistCode)
            {
                return List.of();
            }


            @Override
            public java.util.Map<String, String> getVariableMetadata(String domain, String variable)
            {
                return java.util.Map.of();
            }


            @Override
            public List<java.util.Map<String, String>> getDomainVariables(String domain)
            {
                return List.of();
            }


            @Override
            public java.util.Map<String, String> getDatasetMetadata(String domain)
            {
                return java.util.Map.of();
            }


            @Override
            public java.util.Optional<Boolean> isCodelistExtensible(String codelistName)
            {
                return java.util.Optional.empty();
            }


            @Override
            public String getStandard()
            {
                return aStandard;
            }


            @Override
            public List<String> getStandardDatasetNames()
            {
                return aDomains;
            }
        };
    }


    @Test
    void wrapPutsTheDeclaredCompanionAroundTheBase()
    {
        net.cumba.corej.core.exec.MetadataProvider base = provider("adamig", null);
        net.cumba.corej.core.exec.MetadataProvider sdtm = provider("sdtmig", List.of("DM", "AE"));
        List<Companion> asked = new java.util.ArrayList<>();
        net.cumba.corej.core.exec.MetadataProvider wrapped = CompanionSdtmDefaults.wrap(base,
                List.of("standards/adam/adamig-1-3", "standards/sdtmig/3-4"), c ->
                {
                    asked.add(c);
                    return sdtm;
                });
        assertEquals(List.of(new Companion("sdtmig", "3-4", "sdtmig 3-4")), asked,
                "the first SDTM-family product is the one loaded");
        assertTrue(wrapped instanceof net.cumba.corej.core.metadata.CompanionDomainsProvider);
        assertEquals(List.of("DM", "AE"), wrapped.getStandardDatasetNames());
        assertEquals("adamig", wrapped.getStandard(), "everything else is the base's");
    }


    @Test
    void wrapAnswersTheBaseWithoutADeclaredOrServedCompanion()
    {
        net.cumba.corej.core.exec.MetadataProvider base = provider("adamig", null);
        assertSame(base, CompanionSdtmDefaults.wrap(base, List.of("standards/adam/adamig-1-3"),
                c -> provider("sdtmig", List.of("DM"))), "R10: nothing declared, no guess");
        assertSame(base,
                CompanionSdtmDefaults.wrap(base,
                        List.of("standards/adam/adamig-1-3", "standards/sdtmig/3-4"), c -> null),
                "the store cannot serve the companion: the base, unwrapped");
    }
}
