package net.cumba.corej.core.metadata.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import net.cumba.cdisc.metadata.store.MetadataStore;
import net.cumba.cdisc.metadata.store.RealCorpusLocator;
import net.cumba.cdisc.metadata.store.pickle.LocalPickleSource;
import net.cumba.cdisc.metadata.store.seed.PickleStoreSeeder;
import net.cumba.cdisc.metadata.store.seed.StoreSeedOptions;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.PkNormalization;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.datatable.metadata.ICodeList;
import net.cumba.datatable.metadata.ICodelistEntry;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * U4 ({@code PLAN-corej-engine-pack-l-gaps} P8, EP-Q2 (a)) — the two CT conventions
 * {@code pk_normalization} and {@code pk_unit_terms} read, on OUR metadata store seeded from the
 * real pickles of <b>two</b> SDTM CT packages: the newest, and the last one before the PK unit
 * sub-codelists existed. ⚠ Both are <b>measured CT naming conventions</b>, so this test pins them
 * as rosters, for these two packages only:
 * <ul>
 * <li>every {@code PKPARMCD} term has exactly one {@code PKPARM} partner by concept id, and its
 * test name falls in exactly one class (the per-class counts are this test's two packages; the
 * census over all 43 SDTM CT packages the store holds — 0 unresolved, 0 in two — is P0.6's one-off
 * measurement, not re-run here);</li>
 * <li>the PK unit codelists the preferred terms class are exactly {@code PKUNIT} (none),
 * {@code PKUDMG} / {@code PKUDUG} (dose) and {@code PKUWG} / {@code PKUWKG} (weight) — the
 * codelists SDTMIG 3.3 / 3.4 bind to {@code PPORRESU} / {@code PPSTRESU} and name in PP assumption
 * 3 — the old package holds {@code PKUNIT} only, and neither holds a PK unit codelist of no class
 * (T2 E-L4: such a codelist SKIPs {@code pk_unit_terms}, so this roster is its reach today).</li>
 * </ul>
 * A later CT package that breaks either convention reds here only once it is added to this test; at
 * run time the engine's own arms keep it visible (an unclassable term or unit codelist SKIPs,
 * naming it — T2 E-L4).
 *
 * <p>
 * Skipped only where the corpus is absent everywhere; where it exists the test runs.
 * </p>
 */
class PkNormalizationRealStoreTest
{

    private static final String NEWEST = "sdtmct-2026-03-27";

    private static final String BEFORE_SUBSETS = "sdtmct-2016-06-24";

    @TempDir
    private static Path sharedTemp;

    private static @Nullable MetadataStore store;

    private static @Nullable StoreMetadataProviderFactory factory;

    @BeforeAll
    static void seedTheProductsAndTwoCtPackages() throws IOException
    {
        assumeTrue(RealCorpusLocator.locate().isPresent(), RealCorpusLocator.ABSENT_MESSAGE);
        Path corpus = RealCorpusLocator.locate().orElseThrow();
        Path source = Files.createDirectories(sharedTemp.resolve("products-and-ct"));
        for (String file : List.of("standards_details.pkl", "standards_models.pkl", NEWEST + ".pkl",
                BEFORE_SUBSETS + ".pkl"))
        {
            Files.copy(corpus.resolve(file), source.resolve(file));
        }
        Path target = sharedTemp.resolve("store.zip");
        new PickleStoreSeeder(new LocalPickleSource(source)).seed(StoreSeedOptions.of(target));
        store = MetadataStore.open(target);
        factory = new StoreMetadataProviderFactory(store);
    }


    @AfterAll
    static void closeStore()
    {
        if (store != null)
        {
            store.close();
        }
    }


    @Test
    void everyParameterOfTheNewestCtFallsInExactlyOneClass()
    {
        assertEquals(Map.of("none", 172, "dose", 63, "weight", 51, "other", 102),
                classCounts(provider(NEWEST)), NEWEST);
    }


    @Test
    void everyParameterOfTheOldCtFallsInExactlyOneClass()
    {
        assertEquals(Map.of("none", 103, "dose", 42, "weight", 50, "other", 100),
                classCounts(provider(BEFORE_SUBSETS)), BEFORE_SUBSETS);
    }


    @Test
    void thePreferredTermsClassExactlyTheFivePkUnitCodelists()
    {
        assertEquals(Map.of("none", List.of("PKUNIT"), "dose", List.of("PKUDMG", "PKUDUG"),
                "weight", List.of("PKUWG", "PKUWKG")), unitCodelists(provider(NEWEST)), NEWEST);
        assertEquals(Map.of("none", List.of("PKUNIT")), unitCodelists(provider(BEFORE_SUBSETS)),
                BEFORE_SUBSETS + " holds PKUNIT only");
    }


    private static MetadataProvider provider(String aCt)
    {
        return Objects.requireNonNull(factory).forSdtm("sdtmig", "3-4", List.of(aCt)).orElseThrow();
    }


    /** Per class, how many PKPARMCD terms it holds; a term without one partner or class reds. */
    private static Map<String, Integer> classCounts(MetadataProvider aProvider)
    {
        ICodeList codes = aProvider.getCodelist("PKPARMCD").orElseThrow();
        ICodeList names = aProvider.getCodelist("PKPARM").orElseThrow();
        Map<String, List<String>> byConcept = new HashMap<>();
        names.getEntries().forEach(e -> byConcept
                .computeIfAbsent(e.getConceptId(), _ -> new ArrayList<>()).add(e.getCodeValue()));
        Map<String, Integer> counts = new TreeMap<>();
        List<String> unresolved = new ArrayList<>();
        for (ICodelistEntry code : codes.getEntries())
        {
            List<String> partners = byConcept.getOrDefault(code.getConceptId(), List.of());
            if (partners.size() != 1)
            {
                unresolved.add(code.getCodeValue() + " partners " + partners);
                continue;
            }
            PkNormalization.classOfTestName(partners.get(0)).ifPresentOrElse(
                    c -> counts.merge(c, 1, Integer::sum),
                    () -> unresolved.add(code.getCodeValue() + " " + partners.get(0)));
        }
        assertEquals(List.of(), unresolved, "no term in no class, in two, or without one partner");
        assertTrue(counts.size() == PkNormalization.CLASSES.size(), counts.toString());
        return counts;
    }


    /** Per class, the submission values of the bound CT's PK unit codelists of that class. */
    private static Map<String, List<String>> unitCodelists(MetadataProvider aProvider)
    {
        Map<String, TreeSet<String>> byClass = new TreeMap<>();
        List<String> unclassed = new ArrayList<>();
        for (ICodeList cl : aProvider.getBoundCtCodelists())
        {
            Object pref = cl.getMetaValue(MetadataKeys.CODELIST_PREFERRED_TERM).orElse(null);
            String preferred = pref == null ? null : pref.toString();
            PkNormalization.classOfUnitCodelist(preferred).ifPresentOrElse(
                    c -> byClass.computeIfAbsent(c, _ -> new TreeSet<>()).add(cl.getName()), () ->
                    {
                        if (PkNormalization.namesUnitCodelist(preferred))
                        {
                            unclassed.add(cl.getName() + " " + preferred);
                        }
                    });
        }
        assertEquals(List.of(), unclassed, "no PK unit codelist of no class (T2 E-L4)");
        Map<String, List<String>> out = new TreeMap<>();
        byClass.forEach((k, v) -> out.put(k, List.copyOf(v)));
        return out;
    }
}
