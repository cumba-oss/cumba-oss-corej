package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import net.cumba.cdisc.metadata.store.MetadataStoreWriter;
import net.cumba.cdisc.metadata.store.Presence;
import net.cumba.cdisc.metadata.store.StoredDataStructure;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredVariable;
import net.cumba.cdisc.metadata.store.StoredVariableSet;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Tests for the {@link ScenarioLibraryResolver} availability gate — since cache P4 that gate is the
 * unified metadata store ({@code CDISC_METADATA_STORE} / {@code cdisc.metadata.store}), not a CDISC
 * Library API key. Hermetic in both directions: the "configured" path runs against a synthetic
 * fixture store instead of self-skipping on credential-less CI.
 */
class ScenarioLibraryResolverTest
{

    @AfterEach
    void clearConfiguredStore()
    {
        System.clearProperty(StoreMetadataProviderFactory.STORE_PROPERTY);
    }


    private static LibraryRef adamRef()
    {
        return LibraryRef.builder().standard("adamig").version("1-3").build();
    }


    /** A store holding only the ADaMIG 1.3 product, no CT package at all. */
    private static Path writeAdamStore(Path aTemp) throws IOException
    {
        Path store = aTemp.resolve("adam-store.zip");
        StoredProduct adam = StoredProduct.builder().key("standards/adam/adamig-1-3").version("1-3")
                .dataStructures(
                        List.of(new StoredDataStructure("ADSL", null, "1",
                                "SUBJECT LEVEL ANALYSIS DATASET", null,
                                List.of(new StoredVariableSet("Identifier", null, "1",
                                        List.of(StoredVariable.builder().name("USUBJID")
                                                .ordinal("1").core("Req").build()),
                                        null)),
                                null)))
                .build();
        new MetadataStoreWriter().addProduct(adam).publishedCtPackages(List.of())
                .productCatalogue(List.of("standards/adam/adamig-1-3")).write(store);
        return store;
    }


    /**
     * The explicit-factory overload (LAC review round 1, L3): it resolves against the store it is
     * handed and reads no ambient setting. The ambient property is pointed at a file that is not a
     * store — the ambient overload would answer empty for it — and the explicit overload must still
     * resolve, and leave the property exactly as it found it.
     */
    @Test
    void resolveWithFactory_ignoresTheAmbientStoreAndLeavesItUntouched(@TempDir Path aTemp)
        throws IOException
    {
        StoreMetadataProviderFactory factory = StoreMetadataProviderFactory
                .open(writeAdamStore(aTemp));
        Path bogus = aTemp.resolve("not-a-store.zip");
        Files.writeString(bogus, "not a store");
        System.setProperty(StoreMetadataProviderFactory.STORE_PROPERTY, bogus.toString());

        Optional<MetadataProvider> provider = ScenarioLibraryResolver.resolve(adamRef(), factory);

        assertTrue(provider.isPresent(),
                "the store handed in holds the product => the overload must return a provider");
        assertTrue(provider.orElseThrow().supportsStructureKeyedVariables(),
                "the ADaM ref must resolve to the structure-keyed ADaM provider");
        assertEquals(bogus.toString(),
                System.getProperty(StoreMetadataProviderFactory.STORE_PROPERTY),
                "the explicit overload must not write the global store property");
    }


    @Test
    void resolveWithFactory_storeLacksTheProduct_returnsEmpty(@TempDir Path aTemp)
        throws IOException
    {
        Path store = aTemp.resolve("empty-store.zip");
        new MetadataStoreWriter().publishedCtPackages(List.of()).productCatalogue(List.of())
                .write(store);

        assertTrue(
                ScenarioLibraryResolver.resolve(adamRef(), StoreMetadataProviderFactory.open(store))
                        .isEmpty(),
                "a store without the referenced product => unavailable (scenario skips)");
    }


    /**
     * Pins the documented CT disposition: a pinned {@code ct=} package the store lacks does NOT
     * empty the result — the provider is built over an empty substitute. A caller for which that is
     * a vacuous pass must check {@link StoreMetadataProviderFactory#presence} itself, which is why
     * the presence answer is asserted here too.
     */
    @Test
    void resolveWithFactory_pinnedCtPackageAbsent_stillResolves(@TempDir Path aTemp)
        throws IOException
    {
        StoreMetadataProviderFactory factory = StoreMetadataProviderFactory
                .open(writeAdamStore(aTemp));
        String pinned = "adamct-2025-09-26";
        LibraryRef ref = adamRef().toBuilder().ctPackage(pinned).build();

        assertEquals(Presence.ABSENT, factory.presence(pinned),
                "precondition: the store must not hold the pinned package");
        assertTrue(ScenarioLibraryResolver.resolve(ref, factory).isPresent(),
                "a missing pinned CT package is substituted empty, not a reason for empty");
    }


    @Test
    void resolve_noStoreConfigured_returnsEmpty()
    {
        Assumptions.assumeTrue(System.getenv(StoreMetadataProviderFactory.STORE_ENV) == null,
                "a metadata store is configured in this environment");

        assertTrue(ScenarioLibraryResolver.resolve(adamRef()).isEmpty(),
                "no store configured => resolver must signal unavailable (scenario skips)");
    }


    @Test
    void resolve_storeConfigured_returnsProvider(@TempDir Path aTemp) throws IOException
    {
        Path store = aTemp.resolve("store.zip");
        StoredProduct adam = StoredProduct.builder().key("standards/adam/adamig-1-3").version("1-3")
                .dataStructures(
                        List.of(new StoredDataStructure("ADSL", null, "1",
                                "SUBJECT LEVEL ANALYSIS DATASET", null,
                                List.of(new StoredVariableSet("Identifier", null, "1",
                                        List.of(StoredVariable.builder().name("USUBJID")
                                                .ordinal("1").core("Req").build()),
                                        null)),
                                null)))
                .build();
        new MetadataStoreWriter().addProduct(adam).publishedCtPackages(List.of())
                .productCatalogue(List.of("standards/adam/adamig-1-3")).write(store);
        System.setProperty(StoreMetadataProviderFactory.STORE_PROPERTY, store.toString());

        Optional<MetadataProvider> provider = ScenarioLibraryResolver.resolve(adamRef());

        assertTrue(provider.isPresent(),
                "store configured and product held => resolver must return a provider");
        assertTrue(provider.orElseThrow().supportsStructureKeyedVariables(),
                "the ADaM ref must resolve to the structure-keyed ADaM provider");
    }


    @Test
    void resolve_storeLacksTheProduct_returnsEmpty(@TempDir Path aTemp) throws IOException
    {
        Path store = aTemp.resolve("store.zip");
        new MetadataStoreWriter().publishedCtPackages(List.of()).productCatalogue(List.of())
                .write(store);
        System.setProperty(StoreMetadataProviderFactory.STORE_PROPERTY, store.toString());

        assertTrue(ScenarioLibraryResolver.resolve(adamRef()).isEmpty(),
                "a store without the referenced product => unavailable (scenario skips)");
    }


    /**
     * T1-10 (a) / S17, PLAN-define-ct-evaluation: an OLD-FORMAT store must NOT degrade to "empty" —
     * {@code ScenarioLibrarySupport.resolveOrSkip} turns empty into a skipped scenario, so under a
     * stale store every {@code #library-ref} scenario would skip and the corpus gate stay green.
     * The resolver throws instead, naming the store and the re-seed. A store that is not a store at
     * all keeps the no-throw contract (below): that is a per-machine accident, not a format bump.
     */
    @Test
    void resolve_oldFormatStore_throwsInsteadOfSkipping(@TempDir Path aTemp) throws IOException
    {
        Path store = aTemp.resolve("store.zip");
        new MetadataStoreWriter().publishedCtPackages(List.of()).productCatalogue(List.of())
                .write(store);
        // The relabel trick MetadataStoreCorruptionTest uses: the current writer's store with its
        // manifest's formatVersion rewritten to 1, which no reader has known since 2026-09-08.
        java.util.Map<String, byte[]> entries = new java.util.LinkedHashMap<>();
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(store.toFile()))
        {
            java.util.Enumeration<? extends java.util.zip.ZipEntry> names = zip.entries();
            while (names.hasMoreElements())
            {
                java.util.zip.ZipEntry entry = names.nextElement();
                entries.put(entry.getName(), zip.getInputStream(entry).readAllBytes());
            }
        }
        String manifest = new String(entries.get("manifest.json"),
                java.nio.charset.StandardCharsets.UTF_8);
        String relabelled = manifest.replaceFirst("\"formatVersion\" : \\d+",
                "\"formatVersion\" : 1");
        assertTrue(!relabelled.equals(manifest), "the relabel must have changed the manifest");
        entries.put("manifest.json", relabelled.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Path old = aTemp.resolve("format-1.zip");
        try (java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(
                Files.newOutputStream(old)))
        {
            for (java.util.Map.Entry<String, byte[]> entry : entries.entrySet())
            {
                zip.putNextEntry(new java.util.zip.ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        System.setProperty(StoreMetadataProviderFactory.STORE_PROPERTY, old.toString());

        RuntimeException thrown = org.junit.jupiter.api.Assertions.assertThrows(
                RuntimeException.class, () -> ScenarioLibraryResolver.resolve(adamRef()),
                "an old-format store must FAIL the resolver, never return empty (= a skipped"
                        + " scenario and a green gate over a stale store)");
        assertTrue(thrown.getMessage().contains(old.toString()), thrown.getMessage());
        assertTrue(thrown.getMessage().contains("re-seed"), thrown.getMessage());
    }


    @Test
    void resolve_unreadableStore_returnsEmptyInsteadOfThrowing(@TempDir Path aTemp)
        throws IOException
    {
        Path bogus = aTemp.resolve("store.zip");
        Files.writeString(bogus, "not a store");
        System.setProperty(StoreMetadataProviderFactory.STORE_PROPERTY, bogus.toString());

        assertTrue(ScenarioLibraryResolver.resolve(adamRef()).isEmpty(),
                "an unreadable store must degrade to unavailable, preserving no-throw");
    }

    // ---- CJ-2 ruletest: the CT precedence handed to the store, and the open-failure log --------


    private static net.cumba.cdisc.metadata.store.StoredCtPackage ct(String aId, String aTerm)
    {
        return new net.cumba.cdisc.metadata.store.StoredCtPackage(aId,
                List.of(new net.cumba.cdisc.metadata.store.StoredCodelist("NY", "C66742",
                        "No Yes Response", null, null, null, Boolean.FALSE,
                        List.of(new net.cumba.cdisc.metadata.store.StoredTerm(aTerm, null, aTerm,
                                null, null)))));
    }


    private static StoredProduct ig(String aStandard, String aVersion)
    {
        StoredVariable usubjid = StoredVariable.builder().name("USUBJID").ordinal("1").core("Req")
                .simpleDatatype("Char").build();
        return StoredProduct.builder().key("standards/" + aStandard + "/" + aVersion)
                .version(aVersion)
                .classes(List.of(new net.cumba.cdisc.metadata.store.StoredClass("SpecialPurpose",
                        null, "1", List.of(),
                        List.of(new net.cumba.cdisc.metadata.store.StoredDataset("DM",
                                "Demographics", "1", null, List.of(usubjid), null, null)),
                        null, List.of(), List.of(), List.of())))
                .build();
    }


    /**
     * Three packages each serving codelist NY with one distinguishing term, so the term a provider
     * answers names the package at the head of the precedence it was handed.
     */
    private static StoreMetadataProviderFactory ctStore(Path aTemp) throws IOException
    {
        Path store = aTemp.resolve("ct-store.zip");
        new MetadataStoreWriter().addProduct(ig("sdtmig", "3-4")).addProduct(ig("sendig", "3-1-1"))
                .addCtPackage(ct("sdtmct-2023-12-15", "OLD"))
                .addCtPackage(ct("sdtmct-2024-09-27", "NEW"))
                .addCtPackage(ct("sendct-2024-06-28", "SEND"))
                .publishedCtPackages(
                        List.of("sdtmct-2023-12-15", "sdtmct-2024-09-27", "sendct-2024-06-28"))
                .productCatalogue(List.of("standards/sdtmig/3-4", "standards/sendig/3-1-1"))
                .write(store);
        return StoreMetadataProviderFactory.open(store);
    }


    private static List<String> nyTerms(LibraryRef aRef, StoreMetadataProviderFactory aFactory)
    {
        return ScenarioLibraryResolver.resolve(aRef, aFactory).orElseThrow()
                .getCodelistTerms("C66742");
    }


    @Test
    void sdtmCtIsHandedOverNewestFirstAndOnlyByItsOwnPrefix(@TempDir Path aTemp) throws IOException
    {
        StoreMetadataProviderFactory factory = ctStore(aTemp);
        LibraryRef both = LibraryRef.builder().standard("sdtmig").version("3-4")
                .ctPackage("sdtmct-2023-12-15").ctPackage("sendct-2024-06-28")
                .ctPackage("sdtmct-2024-09-27").build();
        assertEquals(List.of("NEW"), nyTerms(both, factory),
                "the newest sdtmct package heads the precedence; an SDTM ref ignores sendct");
        LibraryRef old = LibraryRef.builder().standard("sdtmig").version("3-4")
                .ctPackage("sdtmct-2023-12-15").build();
        assertEquals(List.of("OLD"), nyTerms(old, factory));
        LibraryRef none = LibraryRef.builder().standard("sdtmig").version("3-4")
                .ctPackage("sendct-2024-06-28").build();
        assertEquals(List.of(), nyTerms(none, factory), "no sdtmct id: no CT at all");
    }


    @Test
    void aSendRefPutsItsOwnCtRootBeforeTheSdtmFallback(@TempDir Path aTemp) throws IOException
    {
        StoreMetadataProviderFactory factory = ctStore(aTemp);
        LibraryRef send = LibraryRef.builder().standard("sendig").version("3-1-1")
                .ctPackage("sdtmct-2024-09-27").ctPackage("sendct-2024-06-28").build();
        assertEquals(List.of("SEND"), nyTerms(send, factory));
        LibraryRef fallback = LibraryRef.builder().standard("sendig").version("3-1-1")
                .ctPackage("sdtmct-2024-09-27").build();
        assertEquals(List.of("NEW"), nyTerms(fallback, factory));
    }

    // ---- PLAN-corej-engine-followups-0e D11: the packaging-declared companion ----------------


    /** A store holding ADaMIG 1.3 and SDTMIG 3.4 (one domain, DM). */
    private static StoreMetadataProviderFactory adamWithSdtmStore(Path aTemp) throws IOException
    {
        Path store = aTemp.resolve("adam-sdtm-store.zip");
        StoredProduct adam = StoredProduct.builder().key("standards/adam/adamig-1-3").version("1-3")
                .dataStructures(
                        List.of(new StoredDataStructure("ADSL", null, "1",
                                "SUBJECT LEVEL ANALYSIS DATASET", null,
                                List.of(new StoredVariableSet("Identifier", null, "1",
                                        List.of(StoredVariable.builder().name("USUBJID")
                                                .ordinal("1").core("Req").build()),
                                        null)),
                                null)))
                .build();
        new MetadataStoreWriter().addProduct(adam).addProduct(ig("sdtmig", "3-4"))
                .publishedCtPackages(List.of())
                .productCatalogue(List.of("standards/adam/adamig-1-3", "standards/sdtmig/3-4"))
                .write(store);
        return StoreMetadataProviderFactory.open(store);
    }

    /**
     * The packaging's ADaMIG 1.3 → SDTMIG 3.4 companion, as PackageStandardsMap would hand it in.
     */
    private static final CompanionProducts PACKAGING = (standard,
            version) -> "adamig".equalsIgnoreCase(standard) && "1-3".equals(version)
                    ? List.of("standards/sdtmig/3-4")
                    : List.of();

    /**
     * An ADaM ref runs as its package does in production: the packaging's companion SDTM product is
     * wrapped in ({@code CompanionDomainsProvider}), so {@code standard_domains} and the
     * carried-over variable lookup answer from the companion — the COREJ-ADAM-0071 shape the bare
     * product never evaluated.
     */
    @Test
    void thePackagingsCompanionIsWrappedIntoAnAdamRef(@TempDir Path aTemp) throws IOException
    {
        StoreMetadataProviderFactory factory = adamWithSdtmStore(aTemp);
        MetadataProvider wrapped = ScenarioLibraryResolver.resolve(adamRef(), factory, PACKAGING)
                .orElseThrow();
        assertTrue(wrapped instanceof net.cumba.corej.core.metadata.CompanionDomainsProvider,
                wrapped.getClass().getName());
        assertEquals(List.of("DM"), wrapped.getStandardDatasetNames(),
                "standard_domains answers from the companion SDTMIG 3.4");
        assertTrue(wrapped.supportsStructureKeyedVariables(),
                "everything else is still the ADaM provider's");
        // the companion lookup R11 forwards: USUBJID is published by the companion's DM
        assertFalse(wrapped.getPublishedVariablesByName("USUBJID").isEmpty(),
                "getPublishedVariablesByName answers from the companion");
    }


    @Test
    void companionNoneAndAHostWithoutPackagingStayOnTheBareProduct(@TempDir Path aTemp)
        throws IOException
    {
        StoreMetadataProviderFactory factory = adamWithSdtmStore(aTemp);
        MetadataProvider declined = ScenarioLibraryResolver
                .resolve(adamRef().toBuilder().companion(LibraryRef.COMPANION_NONE).build(),
                        factory, PACKAGING)
                .orElseThrow();
        assertFalse(declined instanceof net.cumba.corej.core.metadata.CompanionDomainsProvider,
                "companion=none: the R10 no-companion path");
        assertNull(declined.getStandardDatasetNames());
        MetadataProvider noPackaging = ScenarioLibraryResolver.resolve(adamRef(), factory, null)
                .orElseThrow();
        assertFalse(noPackaging instanceof net.cumba.corej.core.metadata.CompanionDomainsProvider);
        MetadataProvider twoArg = ScenarioLibraryResolver.resolve(adamRef(), factory).orElseThrow();
        assertFalse(twoArg instanceof net.cumba.corej.core.metadata.CompanionDomainsProvider,
                "the two-argument overload is the no-packaging form");
    }


    /**
     * The bare-product path says at INFO, in the scenario's words, why no companion is wrapped:
     * each of its three causes is named, with the ref's standard and version.
     */
    @Test
    void theNoCompanionInfoNamesItsCause(@TempDir Path aTemp) throws IOException
    {
        StoreMetadataProviderFactory factory = adamWithSdtmStore(aTemp);
        LibraryRef declines = adamRef().toBuilder().companion(LibraryRef.COMPANION_NONE).build();
        assertEquals(List.of(List.of("adamig", "1-3", "the scenario declines it")),
                noCompanionInfos(
                        () -> ScenarioLibraryResolver.resolve(declines, factory, PACKAGING)));
        assertEquals(List.of(List.of("adamig", "1-3", "the host has no packaging data")),
                noCompanionInfos(() -> ScenarioLibraryResolver.resolve(adamRef(), factory, null)));
        assertEquals(List.of(List.of("adamig", "1-3", "the package declares none")),
                noCompanionInfos(() -> ScenarioLibraryResolver.resolve(adamRef(), factory,
                        (standard, version) -> List.of())));
        assertEquals(List.of(),
                noCompanionInfos(
                        () -> ScenarioLibraryResolver.resolve(adamRef(), factory, PACKAGING)),
                "a wrapped companion logs no such line");
    }


    /** The parameters of every no-companion INFO line {@code aBody} logs. */
    private static List<List<Object>> noCompanionInfos(Runnable aBody)
    {
        java.util.logging.Logger jul = java.util.logging.Logger
                .getLogger(ScenarioLibraryResolver.class.getName());
        List<List<Object>> infos = new java.util.ArrayList<>();
        java.util.logging.Handler handler = new java.util.logging.Handler()
        {

            @Override
            public void publish(java.util.logging.LogRecord aRecord)
            {
                if (aRecord.getLevel() == java.util.logging.Level.INFO
                        && aRecord.getMessage().equals("#library-ref {0} {1}: no companion SDTM"
                                + " product ({2}); standard_domains rules SKIP"))
                {
                    infos.add(List.of(aRecord.getParameters()));
                }
            }


            @Override
            public void flush()
            {
                // nothing buffered
            }


            @Override
            public void close()
            {
                // nothing held
            }
        };
        java.util.logging.Level previous = jul.getLevel();
        jul.addHandler(handler);
        jul.setLevel(java.util.logging.Level.ALL);
        try
        {
            aBody.run();
        }
        finally
        {
            jul.removeHandler(handler);
            jul.setLevel(previous);
        }
        return infos;
    }


    /** A companion the store lacks is logged and not wrapped — never a reason for empty. */
    @Test
    void aCompanionTheStoreLacksLeavesTheProviderUnwrapped(@TempDir Path aTemp) throws IOException
    {
        StoreMetadataProviderFactory factory = StoreMetadataProviderFactory
                .open(writeAdamStore(aTemp));
        Optional<MetadataProvider> provider = ScenarioLibraryResolver.resolve(adamRef(), factory,
                PACKAGING);
        assertTrue(provider.isPresent(), "the ADaM product is served; the companion is optional");
        assertFalse(provider
                .orElseThrow() instanceof net.cumba.corej.core.metadata.CompanionDomainsProvider);
    }


    /** An SDTM ref is never wrapped: the companion is an ADaM-family concept. */
    @Test
    void anSdtmRefIgnoresTheCompanions(@TempDir Path aTemp) throws IOException
    {
        StoreMetadataProviderFactory factory = ctStore(aTemp);
        MetadataProvider sdtm = ScenarioLibraryResolver
                .resolve(LibraryRef.builder().standard("sdtmig").version("3-4").build(), factory,
                        (standard, version) -> List.of("standards/sendig/3-1-1"))
                .orElseThrow();
        assertFalse(sdtm instanceof net.cumba.corej.core.metadata.CompanionDomainsProvider);
    }


    @Test
    void anUnopenableStoreIsLoggedWithItsPathAndReason(@TempDir Path aTemp) throws IOException
    {
        Path bogus = aTemp.resolve("store.zip");
        Files.writeString(bogus, "not a store");
        System.setProperty(StoreMetadataProviderFactory.STORE_PROPERTY, bogus.toString());
        java.util.logging.Logger jul = java.util.logging.Logger
                .getLogger(ScenarioLibraryResolver.class.getName());
        List<java.util.logging.LogRecord> records = new java.util.ArrayList<>();
        java.util.logging.Handler handler = new java.util.logging.Handler()
        {

            @Override
            public void publish(java.util.logging.LogRecord aRecord)
            {
                records.add(aRecord);
            }


            @Override
            public void flush()
            {
                // nothing buffered
            }


            @Override
            public void close()
            {
                // nothing held
            }
        };
        jul.addHandler(handler);
        try
        {
            assertTrue(ScenarioLibraryResolver.resolve(adamRef()).isEmpty());
        }
        finally
        {
            jul.removeHandler(handler);
        }
        assertEquals(1, records.size(), records.toString());
        java.util.logging.LogRecord r = records.get(0);
        assertEquals(java.util.logging.Level.WARNING, r.getLevel());
        assertEquals("Configured metadata store {0} cannot be opened for a #library-ref scenario"
                + " ({1}); the scenario will be skipped.", r.getMessage());
        assertEquals(bogus, r.getParameters()[0]);
    }

    // ---- PLAN-feature-cdt-multi-product-library-ref C6: product= extras ----------------------


    /**
     * ADaMIG 1.3 (ADSL only, no occurrence structure), adam-adae-1-0's single {@code ADAE}
     * structure (class {@code ADAE}, no subclass — the metadata store's {@code AdamStructures}
     * tables {@code ADAM_CLASS_ALIASES} / {@code SUBCLASS_OVERRIDES} make it the ADVERSE EVENT
     * occurrence structure) publishing {@code AETERM} Req, and SDTMIG 3.4. The store holds no OCCDS
     * product.
     */
    private static StoreMetadataProviderFactory adamWithAdaeStore(Path aTemp) throws IOException
    {
        Path store = aTemp.resolve("adam-adae-store.zip");
        StoredProduct adam = StoredProduct.builder().key("standards/adam/adamig-1-3").version("1-3")
                .dataStructures(
                        List.of(new StoredDataStructure("ADSL", null, "1",
                                "SUBJECT LEVEL ANALYSIS DATASET", null,
                                List.of(new StoredVariableSet("Identifier", null, "1",
                                        List.of(StoredVariable.builder().name("USUBJID")
                                                .ordinal("1").core("Req").build()),
                                        null)),
                                null)))
                .build();
        StoredProduct adae = StoredProduct.builder().key("standards/adam/adam-adae-1-0")
                .version("1-0")
                .dataStructures(
                        List.of(new StoredDataStructure(
                                "ADAE", null, "1", "ADAE", null, List
                                        .of(new StoredVariableSet("Analysis Event", null, "1",
                                                List.of(StoredVariable.builder().name("AETERM")
                                                        .ordinal("1").core("Req").build()),
                                                null)),
                                null)))
                .build();
        new MetadataStoreWriter().addProduct(adam).addProduct(adae).addProduct(ig("sdtmig", "3-4"))
                .publishedCtPackages(List.of())
                .productCatalogue(List.of("standards/adam/adamig-1-3",
                        "standards/adam/adam-adae-1-0", "standards/sdtmig/3-4"))
                .write(store);
        return StoreMetadataProviderFactory.open(store);
    }


    private static LibraryRef withAdae(LibraryRef aRef)
    {
        return aRef.toBuilder().product("adam/adam-adae-1-0").build();
    }


    private static @org.jspecify.annotations.Nullable List<String> requiredAe(
            MetadataProvider aProvider)
    {
        return aProvider.getRequiredVariablesForStructure(
                net.cumba.cdisc.metadata.store.standards.AdamDataStructureDetector.OCCDS,
                List.of(net.cumba.cdisc.metadata.store.standards.AdamSubclassDetector.ADVERSE_EVENT));
    }


    /**
     * C6 (i), the verdict-differs proof at unit level (T5): without {@code product=} the occurrence
     * structure is not in the provider — the D10 inference names adam-occds-1-1, which this store
     * lacks, so nothing is appended (pinned: {@code null}, "not in the product"); with
     * {@code product=adam/adam-adae-1-0} the extra is consulted and the ADVERSE EVENT occurrence
     * dataset requires {@code AETERM}.
     */
    @Test
    void aDeclaredExtraProductIsConsulted(@TempDir Path aTemp) throws IOException
    {
        StoreMetadataProviderFactory factory = adamWithAdaeStore(aTemp);
        MetadataProvider bare = ScenarioLibraryResolver.resolve(adamRef(), factory, null)
                .orElseThrow();
        assertNull(requiredAe(bare), "no occurrence structure without the extra");
        assertEquals(List.of("standards/adam/adamig-1-3"), bare.declaredStructureKeyedProducts());
        MetadataProvider extra = ScenarioLibraryResolver.resolve(withAdae(adamRef()), factory, null)
                .orElseThrow();
        assertEquals(List.of("AETERM"), requiredAe(extra));
        assertEquals(List.of("standards/adam/adamig-1-3", "standards/adam/adam-adae-1-0"),
                extra.declaredStructureKeyedProducts(), "primary first, then the extra");
    }


    /**
     * C6 (ii): with the packaging's companion the declared list is primary, extra, companion — the
     * companion still wraps, and the ADaM products keep the primary-then-extra order.
     */
    @Test
    void anExtraProductKeepsTheCompanionWrap(@TempDir Path aTemp) throws IOException
    {
        StoreMetadataProviderFactory factory = adamWithAdaeStore(aTemp);
        MetadataProvider wrapped = ScenarioLibraryResolver
                .resolve(withAdae(adamRef()), factory, PACKAGING).orElseThrow();
        assertTrue(wrapped instanceof net.cumba.corej.core.metadata.CompanionDomainsProvider,
                wrapped.getClass().getName());
        assertEquals(List.of("DM"), wrapped.getStandardDatasetNames());
        assertEquals(List.of("standards/adam/adamig-1-3", "standards/adam/adam-adae-1-0"),
                wrapped.declaredStructureKeyedProducts());
        assertEquals(List.of("AETERM"), requiredAe(wrapped));
        assertEquals(List.of(), noCompanionInfos(
                () -> ScenarioLibraryResolver.resolve(withAdae(adamRef()), factory, PACKAGING)),
                "a wrapped companion logs no no-companion line");
    }


    /**
     * C6 (iii): {@code companion=none} with an extra stays unwrapped — the extra alone neither
     * triggers the companion wrap nor suppresses the no-companion INFO line — and the extra is
     * still consulted.
     */
    @Test
    void companionNoneWithAnExtraStaysUnwrappedAndConsultsTheExtra(@TempDir Path aTemp)
        throws IOException
    {
        StoreMetadataProviderFactory factory = adamWithAdaeStore(aTemp);
        LibraryRef declines = withAdae(
                adamRef().toBuilder().companion(LibraryRef.COMPANION_NONE).build());
        MetadataProvider bare = ScenarioLibraryResolver.resolve(declines, factory, PACKAGING)
                .orElseThrow();
        assertFalse(bare instanceof net.cumba.corej.core.metadata.CompanionDomainsProvider);
        assertEquals(List.of("AETERM"), requiredAe(bare));
        assertEquals(List.of(List.of("adamig", "1-3", "the scenario declines it")),
                noCompanionInfos(
                        () -> ScenarioLibraryResolver.resolve(declines, factory, PACKAGING)));
        assertEquals(List.of(List.of("adamig", "1-3", "the host has no packaging data")),
                noCompanionInfos(
                        () -> ScenarioLibraryResolver.resolve(withAdae(adamRef()), factory, null)),
                "an extra is no companion: the no-packaging line still says so");
    }
}
