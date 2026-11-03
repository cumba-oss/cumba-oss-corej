package net.cumba.corej.core.metadata.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.cumba.cdisc.metadata.store.MetadataStoreFixtures;
import net.cumba.cdisc.metadata.store.MetadataStoreWriter;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredCodelist;
import net.cumba.cdisc.metadata.store.StoredCtPackage;
import net.cumba.cdisc.metadata.store.StoredDataStructure;
import net.cumba.cdisc.metadata.store.StoredDataset;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredTerm;
import net.cumba.cdisc.metadata.store.StoredVariable;
import net.cumba.cdisc.metadata.store.StoredVariableSet;
import net.cumba.corej.core.exec.MetadataProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link StoreMetadataProviderFactory} over the synthetic P1 fixture store — the always-on half of
 * the P3 gate. (Its other half, the retired {@code StoreVsPickleProviderEquivalenceTest}, compared
 * this factory against the pickle-backed one over the real corpus; the pickle factory is deleted —
 * cache 8g — so the real-corpus leg now lives in {@code StoreMetadataProviderFactoryAdamTest}'s
 * integration tests and, at run scale, in the rules repository's store-backed suites.)
 *
 * <p>
 * The load-bearing assertions are the two {@code PUBLISHED_CT_PACKAGES} ones: the store path must
 * answer the store's <b>whole</b> published enumeration — including a package the store does not
 * even hold, and on the ADaM family, where the retained api-model path still answers only the
 * requested ids (plan §1.1-1, the CDISC-CG0289 over-fire defect).
 * </p>
 */
class StoreMetadataProviderFactoryTest
{

    @TempDir
    private Path temp;

    private StoreMetadataProviderFactory factory;

    @BeforeEach
    void openFixtureStore() throws IOException
    {
        Path file = temp.resolve("store.zip");
        MetadataStoreFixtures.populatedWriter().write(file);
        factory = StoreMetadataProviderFactory.open(file);
    }


    @Test
    void sdtmProviderAnswersTheWholePublishedEnumerationNotTheRequestedIds()
    {
        MetadataProvider provider = factory
                .forSdtm("sdtmig", "3-4", List.of(MetadataStoreFixtures.PKG_SDTM_1)).orElseThrow();
        // One package was requested; the store publishes four, one of which it does not even
        // hold. The provider must answer all four — deriving the list from what the run loaded
        // is the exact defect the store exists to fix (plan §1.1-1).
        assertEquals(MetadataStoreFixtures.publishedCtPackages(),
                provider.getPublishedCtPackages());
    }


    @Test
    void adamProviderAnswersTheWholePublishedEnumerationNotTheRequestedIds()
    {
        MetadataProvider provider = factory
                .forAdam("adamig", "1-3", List.of(MetadataStoreFixtures.ADAM_KEY),
                        List.of(MetadataStoreFixtures.PKG_SDTM_1), List.of())
                .orElseThrow();
        // The api-model fromAdam derives PUBLISHED_CT_PACKAGES from the requested ids — this is
        // the first path on which the ADaM family carries the full enumeration.
        assertEquals(MetadataStoreFixtures.publishedCtPackages(),
                provider.getPublishedCtPackages());
    }


    @Test
    void sdtmProviderServesCodelistsFromTheStore()
    {
        MetadataProvider provider = factory
                .forSdtm("sdtmig", "3-4", List.of(MetadataStoreFixtures.PKG_SDTM_1)).orElseThrow();
        assertEquals(Set.of("N", "U"), Set.copyOf(provider.getCodelistTerms("NY")));
        assertEquals(Optional.of(Boolean.FALSE), provider.isCodelistExtensible("NY"));
        // The library tables come from the stored IG product.
        assertEquals(List.of("STUDYID", "SEX"),
                provider.getDomainVariables("DM").stream().map(m -> m.get("name")).toList());
        assertEquals(List.of("DM", "LB"), provider.getStandardDatasetNames());
    }


    @Test
    void nonConfiguredPackageResolvesThroughTheLoader()
    {
        MetadataProvider provider = factory
                .forSdtm("sdtmig", "3-4", List.of(MetadataStoreFixtures.PKG_SDTM_1)).orElseThrow();
        // PKG_SDTM_2 was not requested; getCodelistAttribute must reach it via the store loader.
        List<String> values = provider.getCodelistAttribute(MetadataStoreFixtures.PKG_SDTM_2,
                "Codelist Value");
        assertEquals(Set.of("NY", "YESONLY"), Set.copyOf(values));
    }


    @Test
    void malformedAndAbsentPackageIdsDegradeToEmptyInsteadOfThrowing()
    {
        MetadataProvider provider = factory
                .forSdtm("sdtmig", "3-4", List.of(MetadataStoreFixtures.PKG_SDTM_1)).orElseThrow();
        // Malformed (a data-row artefact) and well-formed-but-absent both answer empty so the
        // rule SKIPs; MetadataStore.ctPackage would throw on the former by contract.
        assertEquals(List.of(),
                provider.getCodelistAttribute("not a package id", "Codelist Value"));
        assertEquals(List.of(),
                provider.getCodelistAttribute("sdtmct-2099-01-01", "Codelist Value"));
    }


    @Test
    void absentProductAnswersEmptySoCallersFallThrough()
    {
        assertTrue(factory.forSdtm("sdtmig", "9-9", List.of()).isEmpty());
        assertTrue(factory.forAdam("adamig", "9-9", List.of("standards/adam/adamig-9-9"), List.of(),
                List.of()).isEmpty());
    }


    @Test
    void adamProviderResolvesStructureKeyedVariablesFromTheStoredProduct()
    {
        MetadataProvider provider = factory
                .forAdam("adamig", "1-3", List.of(MetadataStoreFixtures.ADAM_KEY),
                        List.of(MetadataStoreFixtures.PKG_SDTM_1), List.of())
                .orElseThrow();
        assertTrue(provider.supportsStructureKeyedVariables());
        assertEquals(List.of(MetadataStoreFixtures.ADAM_KEY),
                provider.declaredStructureKeyedProducts());
        // The fixture ADSL structure publishes subClass "ADSL SUBCLASS", so the governing chain
        // needs that detected token — with none, only a base tier could answer and there is none.
        List<String> required = provider.getRequiredVariablesForStructure(
                "SUBJECT LEVEL ANALYSIS DATASET", List.of("ADSL SUBCLASS"));
        assertNotNull(required);
        assertEquals(List.of("USUBJID"), required);
    }


    @Test
    void sdtmProviderResolvesTheModelProductThroughModelHref()
    {
        MetadataProvider provider = factory
                .forSdtm("sdtmig", "3-4", List.of(MetadataStoreFixtures.PKG_SDTM_1)).orElseThrow();
        // The fixture model publishes a class-less top-level DM dataset; its presence in
        // isDomainCustom's model leg proves the modelHref → models/sdtm/2-0 resolution worked.
        assertFalse(provider.isDomainCustom("DM"));
        // A domain in neither the IG nor the model is custom.
        assertTrue(provider.isDomainCustom("XX"));
    }


    /**
     * CJ-2 W7 (lane F): a model href whose version repeats the standard
     * ({@code /mdr/sdtm/sdtm-2-0}) resolves to the same model key ({@code models/sdtm/2-0}): the IG
     * below publishes no DM, so DM answers non-custom only through the model.
     */
    @Test
    void aModelHrefWhoseVersionRepeatsTheStandardResolvesTheSameModel() throws IOException
    {
        StoredVariable lbtestcd = StoredVariable.builder().name("LBTESTCD").ordinal("1").core("Req")
                .simpleDatatype("Char").build();
        StoredProduct ig = StoredProduct.builder().key("standards/sdtmig/9-9").name("SDTMIG v9.9")
                .version("9-9").modelHref("/mdr/sdtm/sdtm-2-0")
                .classes(List.of(new StoredClass("Findings", "Findings", "1", List.of(),
                        List.of(new StoredDataset("LB", "Laboratory Test Results", "1", null,
                                List.of(lbtestcd), null, null)),
                        null, List.of(), List.of(), List.of())))
                .build();
        Path file = temp.resolve("prefixed-model-href.zip");
        new MetadataStoreWriter().addProduct(ig).addProduct(MetadataStoreFixtures.modelProduct())
                .publishedCtPackages(List.of()).productCatalogue(List.of("standards/sdtmig/9-9"))
                .write(file);

        MetadataProvider provider = StoreMetadataProviderFactory.open(file)
                .forSdtm("sdtmig", "9-9", List.of()).orElseThrow();

        assertFalse(provider.isDomainCustom("LB"), "the IG's own domain");
        assertFalse(provider.isDomainCustom("DM"), "the model's DM, reached through the href");
        assertTrue(provider.isDomainCustom("XX"));
    }


    @Test
    void noConfiguredStoreResolvesToNull()
    {
        assertEquals(null, StoreMetadataProviderFactory
                .resolveConfiguredFile(temp.resolve("does-not-exist.zip").toString()));
    }

    // ------------------------------------------------------------------
    // resolveConfiguredFile precedence — the successors of the deleted
    // PickleMetadataProviderFactoryTest's resolveConfiguredDir tests (cache 8g)
    // ------------------------------------------------------------------


    @Test
    void explicitFileWins() throws IOException
    {
        Path file = temp.resolve("explicit-store.zip");
        MetadataStoreFixtures.populatedWriter().write(file);
        String prev = System.getProperty(StoreMetadataProviderFactory.STORE_PROPERTY);
        try
        {
            // Even with the property pointing elsewhere, the explicit argument wins.
            System.setProperty(StoreMetadataProviderFactory.STORE_PROPERTY,
                    temp.resolve("other.zip").toString());
            assertEquals(file, StoreMetadataProviderFactory.resolveConfiguredFile(file.toString()));
        }
        finally
        {
            restoreProperty(prev);
        }
    }


    @Test
    void blankExplicit_fallsBackToSystemProperty() throws IOException
    {
        // env can't be set portably in-test; cover the sysprop branch (lower precedence than env,
        // higher than nothing). Guard against an env var being set in the CI environment.
        org.junit.jupiter.api.Assumptions.assumeTrue(
                System.getenv(StoreMetadataProviderFactory.STORE_ENV) == null,
                "CDISC_METADATA_STORE set in environment");
        Path file = temp.resolve("prop-store.zip");
        MetadataStoreFixtures.populatedWriter().write(file);
        String prev = System.getProperty(StoreMetadataProviderFactory.STORE_PROPERTY);
        try
        {
            System.setProperty(StoreMetadataProviderFactory.STORE_PROPERTY, file.toString());
            assertEquals(file, StoreMetadataProviderFactory.resolveConfiguredFile("  "));
        }
        finally
        {
            restoreProperty(prev);
        }
    }


    @Test
    void nothingConfigured_returnsNull()
    {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                System.getenv(StoreMetadataProviderFactory.STORE_ENV) == null,
                "CDISC_METADATA_STORE set in environment");
        String prev = System.getProperty(StoreMetadataProviderFactory.STORE_PROPERTY);
        try
        {
            System.clearProperty(StoreMetadataProviderFactory.STORE_PROPERTY);
            assertEquals(null, StoreMetadataProviderFactory.resolveConfiguredFile(null));
        }
        finally
        {
            restoreProperty(prev);
        }
    }


    private static void restoreProperty(String aPrevious)
    {
        if (aPrevious == null)
        {
            System.clearProperty(StoreMetadataProviderFactory.STORE_PROPERTY);
        }
        else
        {
            System.setProperty(StoreMetadataProviderFactory.STORE_PROPERTY, aPrevious);
        }
    }


    /**
     * CJ-2 W5 (NC-BRANCH/SIDEFX): an SDTM CT fallback package the store holds is exposed to the
     * ADaM provider (an ADaM variable bound to SDTM terminology, e.g. {@code SEX}); one the store
     * lacks is dropped, never substituted. (Here, not in StoreMetadataProviderFactoryAdamTest,
     * which pitest excludes as a killer; this store is written directly, no seed pass.)
     */
    @Test
    void theSdtmCtFallbackPackageTheStoreHoldsIsExposed() throws IOException
    {
        StoredVariable usubjid = StoredVariable.builder().name("USUBJID").ordinal("1").core("Req")
                .simpleDatatype("Char").build();
        StoredProduct adsl = StoredProduct.builder().key("standards/adam/adamig-9-9").name("adamig")
                .version("9-9")
                .dataStructures(List.of(new StoredDataStructure("ADSL", "ADSL", "1",
                        net.cumba.cdisc.metadata.store.standards.AdamDataStructureDetector.ADSL,
                        null, List.of(new StoredVariableSet("Variables", "Variables", "1",
                                List.of(usubjid), null)),
                        null)))
                .build();
        StoredCodelist sex = new StoredCodelist("SEX", "C66731", "Sex", "Sex", null, null,
                Boolean.FALSE, List.of(new StoredTerm("F", "C16576", "Female", null, null),
                        new StoredTerm("M", "C20197", "Male", null, null)));
        StoredCodelist paramcd = new StoredCodelist("PARAMCD", "C1", "Parameter Code",
                "Parameter Code", null, null, Boolean.TRUE,
                List.of(new StoredTerm("TEMP", "C2", "Temperature", null, null)));
        Path file = temp.resolve("adam-sdtm-fallback.zip");
        new MetadataStoreWriter().addProduct(adsl)
                .addCtPackage(new StoredCtPackage("adamct-9999-01-01", List.of(paramcd)))
                .addCtPackage(new StoredCtPackage("sdtmct-9999-01-01", List.of(sex)))
                .publishedCtPackages(List.of("adamct-9999-01-01", "sdtmct-9999-01-01"))
                .productCatalogue(List.of("standards/adam/adamig-9-9")).write(file);

        MetadataProvider p = StoreMetadataProviderFactory.open(file)
                .forAdam("adamig", "9-9", List.of("standards/adam/adamig-9-9"),
                        List.of("adamct-9999-01-01"),
                        List.of("sdtmct-0000-01-01", "sdtmct-9999-01-01"))
                .orElseThrow();

        assertEquals(List.of("F", "M"), p.getCodelistTerms("SEX"), "the SDTM fallback");
        assertEquals(List.of("TEMP"), p.getCodelistTerms("PARAMCD"), "the ADaM CT itself");
    }
}
