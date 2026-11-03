package net.cumba.corej.core.metadata.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.cumba.cdisc.metadata.store.RealCorpusLocator;
import net.cumba.cdisc.metadata.store.pickle.LocalPickleSource;
import net.cumba.cdisc.metadata.store.seed.PickleStoreSeeder;
import net.cumba.cdisc.metadata.store.seed.StoreSeedOptions;
import net.cumba.cdisc.metadata.store.standards.AdamDataStructureDetector;
import net.cumba.cdisc.metadata.store.standards.AdamSubclassDetector;
import net.cumba.cdisc.metadata.store.standards.UnmappedMetadataProductException;
import net.cumba.corej.core.exec.MetadataProvider;
import net.razorvine.pickle.Pickler;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Phase 7a of {@code plans/done/PLAN-metadata-product-selection.md}, carried onto the store path
 * (cache 8g — this file is the migrated {@code PickleMetadataProviderFactoryAdamTest}, its subject
 * deleted with the pickle read path): {@link StoreMetadataProviderFactory#forAdam} over stores
 * seeded from the same hermetic pickle fixtures, so ADaM runs work offline and the ordered
 * declared-product list goes through the <b>same</b> construction site
 * ({@code DeclaredAdamProducts.assemble}) the old paths shared.
 *
 * <h2>Why the two-product test is the load-bearing one</h2>
 *
 * <p>
 * A store ADaM path that constructed its provider directly would bypass
 * {@code DeclaredAdamProducts.assemble} and the multi-product feature would be silently inert
 * offline — every single-product test green, ruling 1 unreachable. The only thing that proves the
 * wiring is a two-product store-backed build resolving <em>differently</em> from a one-product one:
 * the store mirror of Phase 3's {@code CMTRT} evidence.
 * </p>
 *
 * <p>
 * Hermetic fixtures are pickled at runtime with {@link Pickler} (the {@code PickleCacheKeysTest}
 * pattern) and seeded through the REAL {@code PickleStoreSeeder}, so every probe here also
 * exercises the seed projection. The environment-gated tests run the same probes over a store
 * seeded from the <b>real</b> corpus.
 * </p>
 */
class StoreMetadataProviderFactoryAdamTest
{

    private static final String ADAMIG_KEY = "standards/adam/adamig-9-9";

    private static final String OCCDS_KEY = "standards/adam/adam-occds-9-9";

    private static final String TIG_ADAM_KEY = "standards/tig/9-9/adam";

    private static final String OCCDS_TOKEN = AdamDataStructureDetector.OCCDS;

    private static final String ADVERSE_EVENT = AdamSubclassDetector.ADVERSE_EVENT;

    // ------------------------------------------------------------------
    // Fixtures (raw maps — the exact shape the pickle cache holds)
    // ------------------------------------------------------------------

    private static Map<String, Object> adamVar(String name, String ordinal, String core)
    {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("name", name);
        v.put("ordinal", ordinal);
        v.put("simpleDatatype", "Char");
        v.put("core", core);
        return v;
    }


    private static Map<String, Object> structure(String name, @Nullable String className,
            @Nullable String subClass, List<Map<String, Object>> vars)
    {
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("name", "Variables");
        set.put("ordinal", "1");
        set.put("analysisVariables", vars);
        Map<String, Object> ds = new LinkedHashMap<>();
        ds.put("name", name);
        if (className != null)
        {
            ds.put("class", className);
        }
        if (subClass != null)
        {
            ds.put("subClass", subClass);
        }
        ds.put("analysisVariableSets", List.of(set));
        return ds;
    }


    @SafeVarargs
    @SuppressWarnings("varargs") // passes its own varargs array to List.of
    private static Map<String, Object> product(String name, Map<String, Object>... structures)
    {
        Map<String, Object> product = new LinkedHashMap<>();
        product.put("name", name);
        product.put("version", "9-9");
        product.put("dataStructures", List.of(structures));
        return product;
    }


    /** {@code adamig-9-9}: ADSL only — it publishes no occurrence structure at all. */
    private static Map<String, Object> adamig()
    {
        return product("adamig", structure("ADSL", "SUBJECT LEVEL ANALYSIS DATASET", null,
                List.of(adamVar("USUBJID", "1", "Req"))));
    }


    /** {@code adam-occds-9-9}: a base OCCDS and an AE specialisation that disagree on --SEQ. */
    private static Map<String, Object> occds()
    {
        return product("adam-occds",
                structure("OCCDS", "OCCURRENCE DATA STRUCTURE", null,
                        List.of(adamVar("USUBJID", "1", "Req"), adamVar("--SEQ", "2", "Cond"),
                                adamVar("CMTRT", "3", "Req"))),
                structure("AE", "OCCURRENCE DATA STRUCTURE", ADVERSE_EVENT,
                        List.of(adamVar("USUBJID", "1", "Req"), adamVar("--SEQ", "2", "Req"))));
    }


    private static StoreMetadataProviderFactory factory(Path dir,
            Map<String, Map<String, Object>> standards)
        throws IOException
    {
        Files.write(dir.resolve("standards_details.pkl"),
                new Pickler().dumps(new LinkedHashMap<>(standards)));
        Path store = dir.resolve("store.zip");
        new PickleStoreSeeder(new LocalPickleSource(dir)).seed(StoreSeedOptions.of(store));
        return StoreMetadataProviderFactory.open(store);
    }


    private static Map<String, Map<String, Object>> bothProducts()
    {
        Map<String, Map<String, Object>> standards = new LinkedHashMap<>();
        standards.put(ADAMIG_KEY, adamig());
        standards.put(OCCDS_KEY, occds());
        return standards;
    }

    // ------------------------------------------------------------------
    // ⭐ The demonstration — the pickle mirror of Phase 3's CMTRT evidence
    // ------------------------------------------------------------------


    @Test
    void aTwoProductPickleRunResolvesDifferentlyFromAOneProductOne(@TempDir Path dir)
        throws IOException
    {
        StoreMetadataProviderFactory factory = factory(dir, bothProducts());

        // (a) One product — today's run. adamig publishes no occurrence structure, so an
        // occurrence dataset cannot resolve at all: null, i.e. the loud SKIP.
        MetadataProvider one = factory
                .forAdam("adamig", "9-9", List.of(ADAMIG_KEY), List.of(), List.of()).orElseThrow();
        assertNull(one.getRequiredVariablesForStructure(OCCDS_TOKEN, List.of(ADVERSE_EVENT)));
        assertEquals(List.of(ADAMIG_KEY), one.declaredStructureKeyedProducts());

        // (b) Two products, the supplement first: the token resolves from the supplement, the AE
        // structure governs --SEQ (Req), and CMTRT — published only by the base OCCDS behind it —
        // still resolves. Byte-for-byte the API path's answer for the same declaration.
        MetadataProvider two = factory
                .forAdam("adamig", "9-9", List.of(OCCDS_KEY, ADAMIG_KEY), List.of(), List.of())
                .orElseThrow();
        assertEquals(List.of("USUBJID", "--SEQ", "CMTRT"),
                two.getRequiredVariablesForStructure(OCCDS_TOKEN, List.of(ADVERSE_EVENT)));
        assertEquals(List.of("USUBJID", "CMTRT"),
                two.getRequiredVariablesForStructure(OCCDS_TOKEN, List.of()));
        assertEquals(List.of(OCCDS_KEY, ADAMIG_KEY), two.declaredStructureKeyedProducts());

        assertNotEquals(one.getRequiredVariablesForStructure(OCCDS_TOKEN, List.of(ADVERSE_EVENT)),
                two.getRequiredVariablesForStructure(OCCDS_TOKEN, List.of(ADVERSE_EVENT)),
                "if these agree, the store path never carried the declared product list — the "
                        + "multi-product feature is inert offline");
    }


    @Test
    void theSingleProductDefaultUsesTheDerivedKey(@TempDir Path dir) throws IOException
    {
        // §1b′ / no -mp: the params default arrives as the single -s/-v key; the store path
        // resolves it exactly as the deleted legacy paths did.
        StoreMetadataProviderFactory factory = factory(dir, bothProducts());
        MetadataProvider p = factory
                .forAdam("adamig", "9-9", List.of(ADAMIG_KEY), List.of(), List.of()).orElseThrow();
        assertTrue(p.supportsStructureKeyedVariables());
        assertEquals(List.of("USUBJID"),
                p.getRequiredVariablesForStructure(AdamDataStructureDetector.ADSL, List.of()));
    }


    /** A pickled CT package: one codelist {@code name} holding {@code terms}. */
    private static void writeCt(Path dir, String id, String name, String... terms)
        throws IOException
    {
        List<Map<String, Object>> termList = new java.util.ArrayList<>();
        for (String t : terms)
        {
            Map<String, Object> term = new LinkedHashMap<>();
            term.put("submissionValue", t);
            term.put("conceptId", "C-" + t);
            termList.add(term);
        }
        Map<String, Object> codelist = new LinkedHashMap<>();
        codelist.put("submissionValue", name);
        codelist.put("conceptId", "C-" + name);
        codelist.put("extensible", "false");
        codelist.put("terms", termList);
        Map<String, Object> ct = new LinkedHashMap<>();
        ct.put("package", id);
        ct.put("codelists", List.of(codelist));
        Files.write(dir.resolve(id + ".pkl"), new Pickler().dumps(ct));
    }


    /**
     * The forSdtm parity: the configured ADaM and SDTM CT package ids, seeded from the corpus
     * directory, feed {@code CdiscLibraryMetadataLibrary.fromStoredAdam} — the ADaM CT answers its
     * own codelist and the SDTM CT behind it answers as the fallback (CJ-2 CB5: the test used to
     * write its CT pickles AFTER the store was seeded and asserted only structure keys, so no CT
     * ever flowed and nothing could see it).
     */
    @Test
    void ctPackagesFlowIntoTheStoreAdamProvider(@TempDir Path dir) throws IOException
    {
        writeCt(dir, "adamct-9999-01-01", "PARAMCD", "TEMP");
        writeCt(dir, "sdtmct-9999-01-01", "SEX", "F", "M");
        StoreMetadataProviderFactory factory = factory(dir, bothProducts());

        MetadataProvider p = factory.forAdam("adamig", "9-9", List.of(OCCDS_KEY),
                List.of("adamct-9999-01-01"), List.of("sdtmct-9999-01-01")).orElseThrow();

        assertEquals(List.of("TEMP"), p.getCodelistTerms("PARAMCD"), "the ADaM CT itself");
        assertEquals(List.of("F", "M"), p.getCodelistTerms("SEX"), "the SDTM CT fallback");
        assertEquals(List.of(OCCDS_KEY), p.declaredStructureKeyedProducts());
        assertEquals(List.of("USUBJID", "CMTRT"),
                p.getRequiredVariablesForStructure(OCCDS_TOKEN, List.of()));
        // control: the same store with no package declared answers no CT
        MetadataProvider none = factory
                .forAdam("adamig", "9-9", List.of(OCCDS_KEY), List.of(), List.of()).orElseThrow();
        assertEquals(List.of(), none.getCodelistTerms("PARAMCD"));
    }

    // ------------------------------------------------------------------
    // §7-2 — the TIG ADaM leg enters the ordered list
    // ------------------------------------------------------------------


    @Test
    void aDeclaredTigAdamLegLoadsFromTheStore(@TempDir Path dir) throws IOException
    {
        Map<String, Map<String, Object>> standards = bothProducts();
        standards.put(TIG_ADAM_KEY, product("tig-adam", structure("REFERENDS",
                "REFERENCE DATA STRUCTURE", null, List.of(adamVar("INPRM", "1", "Req")))));
        StoreMetadataProviderFactory factory = factory(dir, standards);

        MetadataProvider p = factory
                .forAdam("tig", "9-9", List.of(TIG_ADAM_KEY, OCCDS_KEY), List.of(), List.of())
                .orElseThrow();

        assertEquals(List.of(TIG_ADAM_KEY, OCCDS_KEY), p.declaredStructureKeyedProducts());
        assertEquals(List.of("INPRM"), p.getRequiredVariablesForStructure(
                AdamDataStructureDetector.REFERENCE_DATA_STRUCTURE, List.of()));
    }

    // ------------------------------------------------------------------
    // Fallback and failure dispositions
    // ------------------------------------------------------------------


    @Test
    void anAbsentDeclaredProductMakesTheSourceDecline(@TempDir Path dir) throws IOException
    {
        // A declared product the store cannot deliver: the whole source declines (empty), the
        // caller degrades the run. Never a silently shortened list (ruling 1).
        StoreMetadataProviderFactory factory = factory(dir, bothProducts());
        assertEquals(Optional.empty(), factory.forAdam("adamig", "9-9",
                List.of("standards/adam/adam-nope-1-0", OCCDS_KEY), List.of(), List.of()));
    }


    @Test
    void anAbsentDefaultProductMakesTheSourceDecline(@TempDir Path dir) throws IOException
    {
        // Nothing ADaM-shaped declared (an SDTM-only -mp) falls back to the -s/-v product; when
        // even that is not in the store, the source declines.
        StoreMetadataProviderFactory factory = factory(dir, bothProducts());
        assertEquals(Optional.empty(), factory.forAdam("adamig", "8-8",
                List.of("standards/sdtmig/3-4"), List.of(), List.of()));
    }


    @Test
    void aWhollyUnmappableDeclaredProductFailsLoudlyOnTheStorePathToo(@TempDir Path dir)
        throws IOException
    {
        // §6b runs at the shared choke point, so the store path fails the same bad declaration
        // the legacy paths failed — never Optional.empty (a bad declaration must reach the user,
        // not degrade the run around it).
        Map<String, Map<String, Object>> standards = bothProducts();
        standards.put("standards/adam/adam-future-1-0", product("adam-future", structure("FUTURE",
                "A CLASS THIS ENGINE DOES NOT KNOW", null, List.of(adamVar("X", "1", "Req")))));
        StoreMetadataProviderFactory factory = factory(dir, standards);

        assertThrows(UnmappedMetadataProductException.class, () -> factory.forAdam("adamig", "9-9",
                List.of("standards/adam/adam-future-1-0", OCCDS_KEY), List.of(), List.of()));
    }

    // ------------------------------------------------------------------
    // Integration — a store seeded from the REAL corpus (skipped when not configured)
    // ------------------------------------------------------------------

    private static @Nullable StoreMetadataProviderFactory realStore;

    private static synchronized @Nullable StoreMetadataProviderFactory realStoreFactory()
        throws IOException
    {
        // ⭐ F5 (final cross-plan review): resolved through RealCorpusLocator — the SAME
        // resolution StoreSeederRealDataConformanceTest uses — instead of the environment
        // variable alone, which silently skipped these two tests on every machine that carries
        // the corpus at the well-known path. A named-but-broken corpus now fails loudly in the
        // locator; only a corpus absent everywhere still skips (named message).
        Optional<Path> dir = RealCorpusLocator.locate();
        if (dir.isEmpty())
        {
            return null;
        }
        if (realStore == null)
        {
            Path store = Files.createTempDirectory("corej-real-store").resolve("store.zip");
            new PickleStoreSeeder(new LocalPickleSource(dir.get()))
                    .seed(StoreSeedOptions.of(store));
            realStore = StoreMetadataProviderFactory.open(store);
        }
        return realStore;
    }


    @Test
    void everyRealCachedAdamFamilyProductResolvesOffline() throws IOException
    {
        StoreMetadataProviderFactory factory = realStoreFactory();
        assumeTrue(factory != null, RealCorpusLocator.ABSENT_MESSAGE);
        // The 11 standards/adam products plus the TIG ADaM leg — §7a's "15 ADaM/TIG products"
        // minus the three non-ADaM TIG legs, which are not this provider's to load.
        List<String> keys = List.of("standards/adam/adamig-1-0", "standards/adam/adamig-1-1",
                "standards/adam/adamig-1-2", "standards/adam/adamig-1-3",
                "standards/adam/adam-adae-1-0", "standards/adam/adam-md-1-0",
                "standards/adam/adam-nca-1-0", "standards/adam/adam-occds-1-0",
                "standards/adam/adam-occds-1-1", "standards/adam/adam-poppk-1-0",
                "standards/adam/adam-tte-1-0", "standards/tig/1-0/adam");
        // PLAN-library-template-label-resolution D10: an ADaMIG declared without an OCCDS product
        // gets the OCCDS of its own generation appended (1.1 → OCCDS 1.0; 1.2 / 1.3 → OCCDS 1.1);
        // ADaMIG 1.0, the TIG leg and every other product declare exactly what they resolve.
        Map<String, List<String>> inferred = Map.of("standards/adam/adamig-1-1",
                List.of("standards/adam/adamig-1-1", "standards/adam/adam-occds-1-0"),
                "standards/adam/adamig-1-2",
                List.of("standards/adam/adamig-1-2", "standards/adam/adam-occds-1-1"),
                "standards/adam/adamig-1-3",
                List.of("standards/adam/adamig-1-3", "standards/adam/adam-occds-1-1"));
        for (String key : keys)
        {
            Optional<MetadataProvider> p = factory.forAdam("adamig", "1-3", List.of(key), List.of(),
                    List.of());
            assertTrue(p.isPresent(), () -> key + " did not resolve offline");
            assertTrue(p.get().supportsStructureKeyedVariables(), key);
            assertEquals(inferred.getOrDefault(key, List.of(key)),
                    p.get().declaredStructureKeyedProducts(), key);
        }
    }


    @Test
    void theRealCacheTwoProductRunMirrorsThePhase3Evidence() throws IOException
    {
        // Phase 3's CMTRT evidence (run A vs run B), replayed offline: adamig-1-3 alone cannot
        // answer the occurrence token; declaring adam-occds-1-1 first resolves it, the AE
        // specialisation governs, and CMTRT (base OCCDS: Req; AE: Not Used) is correctly NOT
        // demanded of an adverse-event dataset — while the base-only answer still carries it.
        StoreMetadataProviderFactory factory = realStoreFactory();
        assumeTrue(factory != null, RealCorpusLocator.ABSENT_MESSAGE);

        // PLAN-library-template-label-resolution D10: ADaMIG 1.3 alone now carries the inferred
        // OCCDS 1.1 at lowest precedence, so the "one product" arm of the evidence is ADaMIG 1.0,
        // which has no OCCDS generation and infers nothing.
        MetadataProvider none = factory.forAdam("adamig", "1-0",
                List.of("standards/adam/adamig-1-0"), List.of(), List.of()).orElseThrow();
        assertNull(none.getRequiredVariablesForStructure(OCCDS_TOKEN, List.of(ADVERSE_EVENT)));
        MetadataProvider one = factory.forAdam("adamig", "1-3",
                List.of("standards/adam/adamig-1-3"), List.of(), List.of()).orElseThrow();
        List<String> inferredAe = one.getRequiredVariablesForStructure(OCCDS_TOKEN,
                List.of(ADVERSE_EVENT));
        assertTrue(inferredAe != null && inferredAe.contains("--DECOD")
                && !inferredAe.contains("CMTRT"), () -> "D10: " + inferredAe);

        MetadataProvider two = factory.forAdam("adamig", "1-3",
                List.of("standards/adam/adam-occds-1-1", "standards/adam/adamig-1-3"), List.of(),
                List.of()).orElseThrow();
        List<String> ae = two.getRequiredVariablesForStructure(OCCDS_TOKEN, List.of(ADVERSE_EVENT));
        assertTrue(ae != null && ae.contains("--SEQ") && ae.contains("--DECOD"),
                () -> String.valueOf(ae));
        assertFalse(ae.contains("CMTRT"),
                "AE governs: the Concomitant-Medication variable must not be demanded of ADAE");
        List<String> base = two.getRequiredVariablesForStructure(OCCDS_TOKEN, List.of());
        assertTrue(base != null && base.contains("CMTRT"), () -> String.valueOf(base));
    }
}
