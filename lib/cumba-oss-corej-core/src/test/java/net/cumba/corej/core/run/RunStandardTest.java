package net.cumba.corej.core.run;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.corej.core.model.StandardRef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * {@link RunStandard} — what a run IS, derived from its packages' declared primaries now that
 * {@code -s} / {@code -v} / {@code -f} are gone (Plan 2, R5/R7/R8).
 */
class RunStandardTest
{

    private static StandardRef primary(String id)
    {
        return new StandardRef(id, StandardRef.Role.PRIMARY);
    }


    private static StandardRef companion(String id)
    {
        return new StandardRef(id, StandardRef.Role.COMPANION);
    }


    @Test
    void sdtmigKeySplitsIntoGroupStandardAndVersion()
    {
        RunStandard r = RunStandard.of("sdtmig/3-4");
        assertEquals("sdtmig", r.group());
        assertEquals("sdtmig", r.standard());
        assertEquals("3-4", r.version());
    }


    /**
     * ⚑ A SENDIG sub-standard's version IS the dashed remainder — {@code dart-1-1}, not
     * {@code 1-1}. That is how the library names it, and reassembling it any other way is the
     * guesswork R1/R6 exist to remove.
     */
    @Test
    void sendigSubStandardKeepsItsCompoundVersion()
    {
        RunStandard r = RunStandard.of("sendig/dart-1-1");
        assertEquals("sendig", r.group());
        assertEquals("sendig", r.standard());
        assertEquals("dart-1-1", r.version());
    }


    /** An ADaM product id splits on its trailing version segment: {@code adamig-1-3}. */
    @Test
    void adamProductIdSplitsOnTheTrailingVersion()
    {
        RunStandard r = RunStandard.of("adam/adamig-1-3");
        assertEquals("adam", r.group());
        assertEquals("adamig", r.standard());
        assertEquals("1-3", r.version());
    }


    /** ... including a multi-dash product id, where a naive first-dash split would be wrong. */
    @Test
    void adamMultiDashProductIdSplitsOnTheVersionNotTheFirstDash()
    {
        RunStandard r = RunStandard.of("adam/adam-occds-1-1");
        assertEquals("adam-occds", r.standard(),
                "the version tail is 1-1, so the id is adam-occds");
        assertEquals("1-1", r.version());
    }


    /** A TIG key is {@code tig/<version>/<leg>}; the version is the FIRST segment, not the leg. */
    @Test
    void tigKeyTakesTheVersionBeforeTheLeg()
    {
        RunStandard r = RunStandard.of("tig/1-0/adam");
        assertEquals("tig", r.group());
        assertEquals("tig", r.standard());
        assertEquals("1-0", r.version());
    }


    @Test
    void theStandardsPrefixIsOptionalAndCaseIsNormalised()
    {
        assertEquals(RunStandard.of("sdtmig/3-4"), RunStandard.of("standards/SDTMIG/3-4"));
    }


    @Test
    void derivesFromTheFirstPrimaryIgnoringCompanions()
    {
        RunStandard r = RunStandard
                .from(List.of(primary("adam/adamig-1-3"), companion("sdtmig/3-4")));
        assertEquals("adam", r.group());
        assertEquals("adamig", r.standard(), "a companion must not become the run's standard");
    }


    @Test
    void noPrimaryYieldsNull()
    {
        assertNull(RunStandard.from(List.of(companion("sdtmig/3-4"))));
        assertNull(RunStandard.from(List.of()));
    }


    /**
     * ⭐ <b>R8, "refined B".</b> Several primaries are fine while they share ONE library group and
     * ONE product line at one version — a publisher and a COREJ package of SENDIG 3.1.1, or of
     * SENDIG-DART 1.1 (owner SEND (a), 2026-11-28, narrowed V3's two-line case).
     */
    @Test
    void severalPrimariesInOneGroupAreAllowed()
    {
        RunStandard r = RunStandard.from(List.of(primary("sendig/3-1-1"), primary("sendig/3-1-1")));
        assertEquals("sendig", r.group());
        assertEquals("dart-1-1", RunStandard
                .from(List.of(primary("sendig/dart-1-1"), primary("sendig/dart-1-1"))).version());
    }


    /** ... and all four TIG legs are one group, which is what lets a TIG package declare them. */
    @Test
    void allFourTigLegsAreOneGroup()
    {
        RunStandard r = RunStandard.from(List.of(primary("tig/1-0/adam"), primary("tig/1-0/cdash"),
                primary("tig/1-0/sdtm"), primary("tig/1-0/send")));
        assertEquals("tig", r.group());
    }


    /**
     * ⛔ <b>R8 — primaries from two groups are REFUSED.</b> Routing, {@code hasSdtmProduct()} and
     * the companion decorator are all per-run, so a mixed run would answer from the wrong provider
     * on a shared dataset. The message must name both groups so the user can split the run.
     */
    @Test
    void primariesFromTwoGroupsAreRefusedNamingBoth()
    {
        StudyValidationException ex = assertThrows(StudyValidationException.class,
                () -> RunStandard.from(List.of(primary("adam/adamig-1-3"), primary("sdtmig/3-4"))));
        assertTrue(ex.getMessage().contains("adam") && ex.getMessage().contains("sdtmig"),
                "both offending groups must be named: " + ex.getMessage());
    }


    /**
     * ⛔⛔ <b>Review finding R-3 / ruling V3.</b> Two versions of ONE standard share a group, so the
     * group check passed them — and {@code from()} then returned {@code of(primaries.get(0))},
     * letting the order the packages were TYPED decide the library product in silence. The report
     * header named one version while the other's rules executed, and reversing the two tokens
     * flipped it with nothing logged.
     */
    @Test
    void sameStandardAtTwoVersionsIsRefused()
    {
        StudyValidationException e = assertThrows(StudyValidationException.class, () -> RunStandard
                .from(List.of(primary("adam/adamig-1-1"), primary("adam/adamig-1-3"))));
        assertTrue(e.getMessage().contains("two different versions"), e.getMessage());
        assertTrue(e.getMessage().contains("adamig-1-1") && e.getMessage().contains("adamig-1-3"),
                "the message must name BOTH conflicting products: " + e.getMessage());

        // Order must not change the verdict — the defect was that it changed the OUTCOME.
        assertThrows(StudyValidationException.class, () -> RunStandard
                .from(List.of(primary("adam/adamig-1-3"), primary("adam/adamig-1-1"))));

        // A bare version line collides with itself too.
        assertThrows(StudyValidationException.class,
                () -> RunStandard.from(List.of(primary("sendig/3-1-1"), primary("sendig/3-2"))));
    }


    /**
     * ⛔⛔ <b>Owner ruling SEND (a), 2026-11-28</b> — supersedes V3's "sendig/3-1-1 + sendig/dart-1-1
     * is legal". A SEND run binds ONE product, and the store composes a companion guide with its
     * base only when the companion is bound, so a base SENDIG beside a companion guide (or two
     * companions) misread one half in either order (lane MD-W2's SEND probe). It is refused in
     * either order, naming both products and the separate runs. The product line is still the
     * version's alphabetic prefix ({@code dart} vs {@code ""}).
     */
    @ParameterizedTest
    @CsvSource(
    {
            "sendig/3-1-1, sendig/ar-1-0", "sendig/ar-1-0, sendig/3-1-1",
            "sendig/dart-1-1, sendig/3-1-1", "sendig/3-1-1, sendig/dart-1-1",
            "sendig/genetox-1-0, sendig/3-1-1", "sendig/3-1, sendig/dart-1-2",
            "sendig/dart-1-1, sendig/genetox-1-0", "standards/SENDIG/3-1-1, sendig/ar-1-0"
    })
    void aBaseSendigBesideACompanionGuideIsRefusedNamingTheSeparateRuns(String first, String second)
    {
        StudyValidationException e = assertThrows(StudyValidationException.class,
                () -> RunStandard.from(List.of(primary(first), primary(second))));
        assertTrue(
                e.getMessage()
                        .startsWith("The selected rule packages declare two different "
                                + "SEND products — '" + first + "' and '" + second
                                + "': a base SENDIG beside a " + "companion guide"),
                e.getMessage());
        assertTrue(e.getMessage().endsWith("Validate them in separate runs: one run for '" + first
                + "', another for '" + second + "'."), e.getMessage());
    }


    /**
     * RV-SEND L-4: the SEND refusal's whole text — true for a companion beside its own base and for
     * two companions alike (the guide that is not bound reads another guide's metadata) — with the
     * remedy naming both products. (Every companion the STORE knows is walked against its base by
     * the corpus test {@code SendCompanionRefusalStoreTest}, over the seeded store's catalogue; the
     * engine has no seeded store.)
     */
    @Test
    void theSendRefusalTextIsPinned()
    {
        StudyValidationException e = assertThrows(StudyValidationException.class,
                () -> RunStandard.from(List.of(primary("sendig/3-1-1"), primary("sendig/ar-1-0"))));
        assertEquals("The selected rule packages declare two different SEND products — "
                + "'sendig/3-1-1' and 'sendig/ar-1-0': a base SENDIG beside a companion guide (such "
                + "as SENDIG-AR, SENDIG-DART or SENDIG-GENETOX), or two companion guides. A SEND run "
                + "binds ONE library product for every dataset, so the rules of the guide that is "
                + "not bound would read another guide's metadata, and the result would depend on the "
                + "order the packages were named. Validate them in separate runs: one run for "
                + "'sendig/3-1-1', another for 'sendig/ar-1-0'.", e.getMessage());
    }


    /** RV-SEND L-4: the metadata-product refusal's whole text, the typed product named. */
    @Test
    void theMetadataProductRefusalTextIsPinned()
    {
        StudyValidationException e = assertThrows(StudyValidationException.class,
                () -> RunStandard.requireOneSdtmProductLine(
                        List.of("standards/sdtmig/3-4", "standards/sdtmig/md-1-1"),
                        List.of("standards/sdtmig/3-4")));
        assertEquals("The run's metadata products (Metadata Products / --metadata-products, then "
                + "the selected rule packages' declared standards) name two different SDTM-family "
                + "products — 'standards/sdtmig/3-4' and 'standards/sdtmig/md-1-1': a base "
                + "implementation guide beside a companion guide (such as SDTMIG-MD, SENDIG-AR, "
                + "SENDIG-DART or SENDIG-GENETOX), two companion guides, or two SDTM-family guides "
                + "(an SDTMIG beside a SENDIG or a TIG leg). An SDTM-family run binds ONE library "
                + "product for every dataset, so the rules of the product that is not bound would "
                + "read another product's metadata, or none, and the result would depend on the "
                + "order they were named. 'standards/sdtmig/3-4' comes from Metadata Products / "
                + "--metadata-products: remove it there, or validate them in separate runs: one run "
                + "for 'standards/sdtmig/3-4', another for 'standards/sdtmig/md-1-1'.",
                e.getMessage());
    }


    /**
     * ⚑ TIG legs must not be caught by the version check: {@code tig/1-0/adam} and
     * {@code tig/1-0/cdash} both derive version {@code 1-0}, so they share a line at the SAME
     * version. The two shipped TIG packages declare four such legs each.
     */
    @Test
    void tigLegsShareOneVersionAndAreNotAConflict()
    {
        RunStandard rs = RunStandard.from(List.of(primary("tig/1-0/adam"), primary("tig/1-0/cdash"),
                primary("tig/1-0/sdtm"), primary("tig/1-0/send")));

        assertNotNull(rs);
        assertEquals("tig", rs.group());
        assertEquals("1-0", rs.version());
    }


    /**
     * ⛔⛔ <b>G-615, fix shape 2</b> (owner ruling MD-Q4 (a), 2026-11-28). An SDTM run binds ONE
     * library product, so a full SDTMIG beside a companion IG (SDTMIG-MD, SDTMIG-AP) — or two
     * companions — used to be accepted and the order the packages were named decided which half
     * read nothing (probe 4, meta {@code PLAN-corej-sdtm-companion-igs}). It is refused in either
     * order, naming both products and the separate run.
     */
    @ParameterizedTest
    @CsvSource(
    {
            "sdtmig/3-4, sdtmig/md-1-1", "sdtmig/md-1-1, sdtmig/3-4", "sdtmig/3-2, sdtmig/md-1-0",
            "sdtmig/md-1-0, sdtmig/3-3", "sdtmig/3-4, sdtmig/ap-1-0",
            "sdtmig/md-1-1, sdtmig/ap-1-0", "standards/sdtmig/3-4, standards/sdtmig/md-1-1"
    })
    void aFullSdtmigBesideACompanionIgIsRefusedNamingTheSeparateRun(String first, String second)
    {
        StudyValidationException e = assertThrows(StudyValidationException.class,
                () -> RunStandard.from(List.of(primary(first), primary(second))));
        assertTrue(
                e.getMessage()
                        .startsWith("The selected rule packages declare two different "
                                + "SDTM-family products — '" + first + "' and '" + second + "'"),
                e.getMessage());
        assertTrue(
                e.getMessage()
                        .endsWith("Validate them in separate runs: one run for '" + first
                                + "', another for '" + second + "'."),
                "the remedy must name the two products actually selected (RV-MD L1): "
                        + e.getMessage());
    }


    /**
     * ⛔⛔ <b>G-615 fix shape 2, the metadata-product arm</b> (review RV-MD M2). The SDTM provider
     * binds the first {@code sdtmig} product of the EFFECTIVE list, which puts the user's
     * {@code --metadata-products} first, so a companion IG reached through it is refused like a
     * package one, naming both keys and the separate run.
     */
    @Test
    void aCompanionIgAmongTheEffectiveMetadataProductsIsRefused()
    {
        StudyValidationException e = assertThrows(StudyValidationException.class,
                () -> RunStandard.requireOneSdtmProductLine(
                        List.of("standards/sdtmig/3-4", "standards/sdtmig/md-1-1"), List.of()));
        assertTrue(e.getMessage().startsWith("The run's metadata products (Metadata Products / "
                + "--metadata-products, then the selected rule packages' declared standards) name "
                + "two different SDTM-family products — 'standards/sdtmig/3-4' and "
                + "'standards/sdtmig/md-1-1'"), e.getMessage());
        assertTrue(
                e.getMessage()
                        .endsWith(". Validate them in separate runs: one run for "
                                + "'standards/sdtmig/3-4', another for 'standards/sdtmig/md-1-1'."),
                e.getMessage());
    }


    /**
     * CL-MD L-1: when a clashing key is one the user typed in Metadata Products /
     * {@code --metadata-products}, the remedy says so and says to remove it — whether it is the
     * first key or the second (spelling-insensitive).
     */
    @Test
    void theRemedyNamesTheMetadataProductTheUserTyped()
    {
        StudyValidationException first = assertThrows(StudyValidationException.class,
                () -> RunStandard.requireOneSdtmProductLine(
                        List.of("standards/sdtmig/3-4", "standards/sdtmig/md-1-1"),
                        List.of("SDTMIG/3-4")));
        assertTrue(first.getMessage().endsWith(". 'standards/sdtmig/3-4' comes from Metadata "
                + "Products / --metadata-products: remove it there, or validate them in separate "
                + "runs: one run for 'standards/sdtmig/3-4', another for 'standards/sdtmig/md-1-1'."),
                first.getMessage());
        StudyValidationException second = assertThrows(StudyValidationException.class,
                () -> RunStandard.requireOneSdtmProductLine(
                        List.of("standards/sdtmig/md-1-1", "standards/sdtmig/3-4"),
                        List.of("standards/sdtmig/3-4")));
        assertTrue(second.getMessage().endsWith(". 'standards/sdtmig/3-4' comes from Metadata "
                + "Products / --metadata-products: remove it there, or validate them in separate "
                + "runs: one run for 'standards/sdtmig/md-1-1', another for 'standards/sdtmig/3-4'."),
                second.getMessage());
    }


    /**
     * ⛔ CL-MD L-2: every key the SDTM binder could bind is compared — a SENDIG and the TIG sdtm /
     * send legs as well as an SDTMIG — by the binder's own classifier
     * ({@code MetadataProductKeys.sdtmLoaderOf}). (The arm is called for an {@code sdtmig} and a
     * {@code sendig} run — owner SEND (a) — never for ADaM, TIG or CDASH.)
     */
    @Test
    void everyBindableSdtmFamilyKeyIsCompared()
    {
        for (List<String> keys : List.of(
                List.of("standards/sendig/3-1-1", "standards/sdtmig/md-1-1"),
                List.of("standards/sdtmig/3-4", "standards/sendig/3-1-1"),
                List.of("standards/tig/1-0/sdtm", "standards/sdtmig/md-1-1"),
                List.of("standards/sdtmig/3-4", "standards/tig/1-0/send"),
                List.of("standards/sendig/3-1-1", "standards/sendig/dart-1-1")))
        {
            assertThrows(StudyValidationException.class,
                    () -> RunStandard.requireOneSdtmProductLine(keys, List.of()), keys.toString());
        }
    }


    /**
     * G-615 / RV-MD M2 / CL-MD L-3: what the arm must NOT touch — one SDTM line (twice, at two
     * versions), a key the binder cannot bind (a bare id, an ADaM key, a TIG cdash / adam leg), and
     * an empty list (which kills the boundary mutant of the emptiness guard).
     */
    @Test
    void theMetadataProductArmPassesOneSdtmLineAndUnbindableKeys()
    {
        assertDoesNotThrow(() -> RunStandard.requireOneSdtmProductLine(
                List.of("standards/sdtmig/3-4", "sdtmig/md-1-1", "standards/sdtmig/3-3"),
                List.of()));
        assertDoesNotThrow(() -> RunStandard.requireOneSdtmProductLine(
                List.of("standards/adam/adamig-1-3", "standards/sdtmig/md-1-1"), List.of()));
        assertDoesNotThrow(
                () -> RunStandard.requireOneSdtmProductLine(List.of("standards/sdtmig/md-1-1",
                        "standards/tig/1-0/cdash", "standards/tig/1-0/adam"), List.of()));
        assertDoesNotThrow(() -> RunStandard.requireOneSdtmProductLine(
                List.of("standards/sdtmig/md-1-1"), List.of("standards/sdtmig/md-1-1")));
        assertDoesNotThrow(() -> RunStandard.requireOneSdtmProductLine(List.of(), List.of()));
    }


    /**
     * G-615: the refusal reads EVERY primary, not just the first two — a companion behind two
     * packages of one SDTMIG version (a COREJ and a regulator package) is still refused, and it is
     * the first primary and the first odd one out that the message names.
     */
    @Test
    void aCompanionIgBehindTwoPackagesOfOneSdtmigVersionIsRefused()
    {
        StudyValidationException e = assertThrows(StudyValidationException.class,
                () -> RunStandard.from(List.of(primary("sdtmig/3-4"), primary("sdtmig/3-4"),
                        primary("sdtmig/md-1-1"))));
        assertTrue(e.getMessage().contains("'sdtmig/3-4' and 'sdtmig/md-1-1'"), e.getMessage());
    }


    /**
     * G-615 / MD-Q4: two versions of the companion IG ({@code md-1-0} + {@code md-1-1}) are one
     * product line at two versions — refused by the R-3 / V3 check, which names the separate run
     * too. Pinned here because the owner's ruling names this selection.
     */
    @Test
    void twoVersionsOfTheCompanionIgAreRefusedNamingTheSeparateRun()
    {
        for (List<String> pair : List.of(List.of("sdtmig/md-1-0", "sdtmig/md-1-1"),
                List.of("sdtmig/md-1-1", "sdtmig/md-1-0")))
        {
            StudyValidationException e = assertThrows(StudyValidationException.class,
                    () -> RunStandard.from(List.of(primary(pair.get(0)), primary(pair.get(1)))));
            assertTrue(e.getMessage().contains(
                    "two different versions — '" + pair.get(0) + "' and '" + pair.get(1) + "'"),
                    e.getMessage());
            assertTrue(e.getMessage().contains("or run them separately"), e.getMessage());
        }
    }


    /**
     * G-615: what the refusal must NOT touch — each SDTM-family package alone, and several packages
     * of ONE product line at one version (a COREJ and a regulator package of SDTMIG-MD 1.1), still
     * derive their own run standard.
     */
    @Test
    void eachSdtmFamilyProductLineAloneStillRuns()
    {
        assertEquals(new RunStandard("sdtmig", "sdtmig", "3-4"),
                RunStandard.from(List.of(primary("sdtmig/3-4"))));
        assertEquals(new RunStandard("sdtmig", "sdtmig", "md-1-1"),
                RunStandard.from(List.of(primary("sdtmig/md-1-1"))));
        assertEquals(new RunStandard("sdtmig", "sdtmig", "md-1-0"),
                RunStandard.from(List.of(primary("sdtmig/md-1-0"))));
        assertEquals(new RunStandard("sdtmig", "sdtmig", "md-1-1"),
                RunStandard.from(List.of(primary("sdtmig/md-1-1"), primary("sdtmig/md-1-1"))));
        assertEquals(new RunStandard("sdtmig", "sdtmig", "3-4"),
                RunStandard.from(List.of(primary("sdtmig/3-4"), companion("sdtmig/md-1-1"))),
                "a declared companion is not a primary and is not refused");
    }


    /**
     * CJ-2 W2 (SCAN) — {@code alphaPrefix} reads the version's leading letters to its end: an
     * all-letter version ({@code dart}) is the whole product line, so it shares the line of
     * {@code dart-1-1} (refused, two versions) but not of a bare {@code 3-1-1} (a different line,
     * refused by the line check since owner SEND (a)). The outcome column names which check
     * refuses.
     */
    @ParameterizedTest
    @CsvSource(
    {
            "sendig/dart, sendig/3-1-1, LINE", "sendig/dart, sendig/dart-1-1, VERSION",
            "sendig/dart, sendig/dart, LEGAL", "sendig/dart, sendig/dartx, LINE",
            "sendig/x, sendig/x1, VERSION", "sendig/3-1-1, sendig/dart, LINE"
    })
    void anAllLetterOrEmptyVersionIsItsWholeProductLine(String first, String second, String outcome)
    {
        // LINE: two product lines, refused by the line check (owner SEND (a)); VERSION: one line at
        // two versions, refused by the version check (R-3 / V3); LEGAL: one line at one version
        List<StandardRef> declared = List.of(primary(first), primary(second));
        if ("LINE".equals(outcome))
        {
            StudyValidationException e = assertThrows(StudyValidationException.class,
                    () -> RunStandard.from(declared));
            assertTrue(
                    e.getMessage().contains(
                            "two different SEND products — '" + first + "' and '" + second + "'"),
                    e.getMessage());
        }
        else if ("LEGAL".equals(outcome))
        {
            RunStandard rs = RunStandard.from(declared);
            assertNotNull(rs);
            assertEquals(RunStandard.of(first), rs);
        }
        else
        {
            StudyValidationException e = assertThrows(StudyValidationException.class,
                    () -> RunStandard.from(declared));
            assertTrue(
                    e.getMessage().contains(
                            "two different versions — '" + first + "' and '" + second + "'"),
                    e.getMessage());
        }
    }


    /**
     * CJ-2 W7 (lane F): the library group is the FIRST segment after any {@code standards/} — for a
     * key whose first segment is empty (a doubled slash), that empty segment.
     */
    @Test
    void theGroupIsTheFirstSegmentEvenWhenItIsEmpty()
    {
        assertEquals("sdtmig", RunStandard.groupOf("standards/sdtmig/3-4"));
        assertEquals("sdtmig", RunStandard.groupOf("sdtmig"));
        assertEquals("", RunStandard.groupOf("standards//sdtmig/3-4"));
    }
}
