package net.cumba.corej.core.metadata.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import net.cumba.cdisc.metadata.store.CodetableFixtures;
import net.cumba.cdisc.metadata.store.CodetableRole;
import net.cumba.cdisc.metadata.store.MetadataStoreFixtures;
import net.cumba.corej.core.exec.CodetableAnswer;
import net.cumba.corej.core.exec.LibraryRead;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.metadata.CompanionDomainsProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-corej-engine-cdash-metadata} C-6 / C-7 / C-8 / C-8b —
 * {@link StoreMetadataProviderFactory#forCdash} over the store module's synthetic CDASH products
 * ({@link MetadataStoreFixtures#cdashigProduct()}, {@code cdashig21Product()}): the CDASH arm of
 * every provider read family, CE-Q1's {@code core=} read, the per-call refusals, the two CT roots
 * and the codetable edition following the {@code sdtmct} head (CE-D5). The run-level evidence is
 * {@code CdashStoreRunTest}; the real store's rows are the rules repository's.
 */
class StoreMetadataProviderFactoryCdashTest
{

    @TempDir
    Path temp;

    private StoreMetadataProviderFactory factory;

    @BeforeEach
    void openFixtureStore() throws IOException
    {
        Path file = temp.resolve("store.zip");
        MetadataStoreFixtures.populatedWriterWithCdash().write(file);
        factory = StoreMetadataProviderFactory.open(file);
    }


    private MetadataProvider cdash23()
    {
        return factory.forCdash("cdashig", "2-3", List.of(MetadataStoreFixtures.PKG_CDASH),
                List.of(MetadataStoreFixtures.PKG_SDTM_1)).orElseThrow();
    }


    @Test
    void theSdtmRouteNoLongerServesTheCdashIg_theCdashRouteDoes()
    {
        // C-3b at the engine's entry point: before P2 forSdtm("cdashig", "2-3") returned a
        // provider serving the CDASH product as an SDTM IG (probe 9907-ref's route)
        assertTrue(factory.forSdtm("cdashig", "2-3", List.of()).isEmpty());
        assertTrue(factory.forCdash("cdashig", "2-3", List.of(), List.of()).isPresent());
        assertTrue(factory.forCdash("cdashig", "1-1-1", List.of(), List.of()).isEmpty(),
                "a CDASH version the store lacks: no provider (the run degrades, R2)");
        assertTrue(factory.forSdtm("sdtmig", "3-4", List.of()).isPresent(), "SDTM is unchanged");
    }


    @Test
    void theFieldOrderIsTheIgsOrdinalOrder_andCoreSelectsVerbatim()
    {
        MetadataProvider p = cdash23();
        assertEquals(List.of("STUDYID", "SITEID", "SUBJID", "AEYN", "AETERM", "AESEV"),
                p.getColumnOrder("AE"));
        // CE-Q1: the IG's fields by its own core, never intersected with any dataset
        assertEquals(List.of("STUDYID", "SITEID", "SUBJID", "AETERM"),
                p.getColumnOrderOfCores("AE", Set.of("HR")));
        assertEquals(List.of("AESEV"), p.getColumnOrderOfCores("AE", Set.of("R/C")));
        assertEquals(List.of("AEYN", "AESEV"), p.getColumnOrderOfCores("AE", Set.of("O", "R/C")));
        assertEquals(List.of(), p.getColumnOrderOfCores("AE", Set.of("Req")),
                "an SDTM core is no CDASH core: compared verbatim");
    }


    @Test
    void theLibraryVariableReadsAnswerFromTheCdashIg()
    {
        MetadataProvider p = cdash23();
        var aeyn = p.getVariableMetadata("AE", "AEYN");
        assertEquals("O", aeyn.get("core"));
        assertEquals("NY", aeyn.get("codelist"), "2.3 prints the short name");
        assertEquals("Any Adverse Event", aeyn.get("label"));
        assertEquals("Events", p.getDatasetClass("AE"));
        assertFalse(p.isDomainCustom("AE"));
        assertFalse(p.isDomainCustom("DM"), "a scenario-only domain is a standard domain");
        assertTrue(p.isDomainCustom("XX"));
        assertEquals(List.of("AE", "DM"), p.getStandardDatasetNames());
        assertTrue(p.getStandardVariableNames().containsAll(List.of("AETERM", "BRTHDAT")));
        assertFalse(p.isLibraryUnavailable(), "the provider answers: the refusals are per call");
    }


    @Test
    void aCcodeOnlyCodelistOf21ResolvesThroughTheBoundSdtmct()
    {
        MetadataProvider p = factory
                .forCdash("cdashig", "2-1", List.of(), List.of(MetadataStoreFixtures.PKG_SDTM_1))
                .orElseThrow();
        assertEquals("NY", p.getVariableMetadata("AE", "AEYN").get("codelist"));
    }


    @Test
    void theTwoCtRootsAreBound_cdashctFirst()
    {
        MetadataProvider p = cdash23();
        assertTrue(p.getCodelist("CDASHONLY").isPresent(), "the cdashct codelist");
        assertTrue(p.getCodelist("NY").isPresent(), "the sdtmct codelist");
        assertEquals(List.of("ALPHA"), p.getCodelistTerms("CDASHONLY"));
    }


    @Test
    void theRefusalsArePerRead_andNameTheirReason()
    {
        MetadataProvider p = cdash23();
        String core = p.libraryReadRefusal(LibraryRead.CORE_OBLIGATIONS, "AE");
        assertNotNull(core);
        assertTrue(core.contains("CDASHIG 2-3 states no Req / Exp core"), core);
        assertNull(p.libraryReadRefusal(LibraryRead.DOMAIN_FIELDS, "AE"), "AE has a field table");
        String dm = p.libraryReadRefusal(LibraryRead.DOMAIN_FIELDS, "DM");
        assertNotNull(dm);
        assertTrue(dm.contains("publishes no domain-level field table for DM"), dm);
        String xx = p.libraryReadRefusal(LibraryRead.DOMAIN_FIELDS, "XX");
        assertNotNull(xx);
        assertTrue(xx.contains("defines no domain XX"), xx);
        assertNotNull(p.libraryReadRefusal(LibraryRead.MODEL, "AE"));
        // the refused reads answer nothing, and the scenario-only domain no field
        assertEquals(List.of(), p.getRequiredVariables("AE"));
        assertEquals(List.of(), p.getColumnOrder("DM"));
        assertNull(p.getStandardModelVariables(
                net.cumba.datatable.testkit.MockTable.of().name("AE").col("STUDYID", "S1").build(),
                _ -> null), "no model walk");
    }


    @Test
    void anSdtmProviderRefusesNothing()
    {
        MetadataProvider sdtm = factory.forSdtm("sdtmig", "3-4", List.of()).orElseThrow();
        for (LibraryRead read : LibraryRead.values())
        {
            assertNull(sdtm.libraryReadRefusal(read, "DM"), read.name());
        }
        // CE-Q1 on SDTM: the merged IG list by the SDTM core, verbatim
        assertEquals(List.of("STUDYID"), sdtm.getColumnOrderOfCores("DM", Set.of("Req")));
        assertEquals(List.of("SEX"), sdtm.getColumnOrderOfCores("DM", Set.of("Exp")));
    }


    @Test
    void aDecoratorForwardsTheRefusalAndTheCoreRead()
    {
        MetadataProvider base = cdash23();
        MetadataProvider wrapped = new CompanionDomainsProvider(base,
                factory.forSdtm("sdtmig", "3-4", List.of()).orElseThrow());
        assertEquals(base.libraryReadRefusal(LibraryRead.CORE_OBLIGATIONS, "AE"),
                wrapped.libraryReadRefusal(LibraryRead.CORE_OBLIGATIONS, "AE"));
        assertEquals(List.of("STUDYID", "SITEID", "SUBJID", "AETERM"),
                wrapped.getColumnOrderOfCores("AE", Set.of("HR")));
    }


    @Test
    void theCodetableEditionFollowsTheSdtmctHead_neverTheLaterCdashct()
    {
        // ONCOLOGY's only edition is 2026-09-25: in force under the cdashct head (2026-12-19), not
        // under the bound sdtmct head (2023-06-30) — the edition must follow sdtmct (CE-D5)
        MetadataProvider p = factory.withCodetables(CodetableFixtures.seeded())
                .forCdash("cdashig", "2-3", List.of(MetadataStoreFixtures.PKG_CDASH),
                        List.of(MetadataStoreFixtures.PKG_SDTM_1))
                .orElseThrow();
        CodetableAnswer answer = p.getCodetableTerms("ONCOLOGY", "RS", List.of("RSCAT", "RSTESTCD"),
                CodetableRole.RESULT);
        CodetableAnswer.Unservable unservable = assertInstanceOf(CodetableAnswer.Unservable.class,
                answer);
        assertTrue(unservable.reason().contains("bound CT " + MetadataStoreFixtures.PKG_SDTM_1),
                unservable.reason());
        // and with no sdtmct bound, no edition is in force at all, whatever the cdashct
        MetadataProvider noSdtm = factory.withCodetables(CodetableFixtures.seeded())
                .forCdash("cdashig", "2-3", List.of(MetadataStoreFixtures.PKG_CDASH), List.of())
                .orElseThrow();
        CodetableAnswer none = noSdtm.getCodetableTerms("DD", "DD", List.of("DDTESTCD"),
                CodetableRole.RESULT);
        assertTrue(assertInstanceOf(CodetableAnswer.Unservable.class, none).reason()
                .contains("no SDTM CT package is bound"), none.toString());
    }


    @Test
    void aDomainWithNeitherFieldsNorScenariosIsNotSaidToHaveScenarios() throws IOException
    {
        // E9 T2 review L4: CDASHIG 1.1.1 publishes CO with no field table AND no scenario; its
        // refusal must not send the author to a scenario that does not exist
        net.cumba.cdisc.metadata.store.StoredProduct v111 = net.cumba.cdisc.metadata.store.StoredProduct
                .builder().key("standards/cdashig/1-1-1").name("CDASHIG v1.1.1").version("1-1-1")
                .classes(
                        List.of(new net.cumba.cdisc.metadata.store.StoredClass("Special-Purpose",
                                "Special-Purpose", "1", List.of(), List.of(), null,
                                List.of(new net.cumba.cdisc.metadata.store.StoredDomain("CO",
                                        "Comments", "1", null, List.of())),
                                List.of(), List.of())))
                .build();
        Path file = temp.resolve("store-111.zip");
        MetadataStoreFixtures.populatedWriterWithCdash().addProduct(v111).write(file);
        MetadataProvider p = StoreMetadataProviderFactory.open(file)
                .forCdash("cdashig", "1-1-1", List.of(), List.of()).orElseThrow();
        String co = p.libraryReadRefusal(LibraryRead.DOMAIN_FIELDS, "CO");
        assertNotNull(co);
        assertTrue(co.contains("publishes no field for CO") && !co.contains("placed in no scenario")
                && !co.contains("exist only in scenarios"), co);
        // the scenario-only domain keeps its sentence
        String dm = cdash23().libraryReadRefusal(LibraryRead.DOMAIN_FIELDS, "DM");
        assertTrue(dm != null && dm.contains("placed in no scenario"), dm);
    }
}
