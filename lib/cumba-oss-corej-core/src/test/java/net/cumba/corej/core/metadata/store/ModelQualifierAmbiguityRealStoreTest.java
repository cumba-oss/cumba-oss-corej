package net.cumba.corej.core.metadata.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import net.cumba.cdisc.metadata.store.MetadataProductKeys;
import net.cumba.cdisc.metadata.store.MetadataStore;
import net.cumba.cdisc.metadata.store.RealCorpusLocator;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredVariable;
import net.cumba.cdisc.metadata.store.pickle.LocalPickleSource;
import net.cumba.cdisc.metadata.store.seed.PickleStoreSeeder;
import net.cumba.cdisc.metadata.store.seed.StoreSeedOptions;
import net.cumba.cdisc.metadata.store.standards.StoreCatalogue;
import net.cumba.cdisc.metadata.store.standards.StoreLabels;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.QualifierLabel;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code model_qualifier_label} on OUR metadata store seeded from the real corpus's two standards
 * pickles ({@code PLAN-corej-engine-sdtm-increment-gaps} G-400, ENG-D7 / ENG-D8, review M1 and
 * confirmation look N1). Two claims, per SDTMIG version the store holds:
 *
 * <ul>
 * <li><b>The ambiguity roster</b>: the fragments whose Events and Interventions roots carry
 * different labels — which the engine answers as not-a-qualifier (a MissingValue), while
 * {@code StoreLabels.qualifierVariableLabel} answers the first class's — pinned as a
 * {@code List.of} roster per version (memory {@code count-pin-blind-to-rekey}: a roster, not a
 * count).</li>
 * <li><b>The agreement</b>: for every other fragment of the model's two class roots the engine's
 * own walk and {@code StoreLabels} — the Define-XML DD0116 path — give the same answer (the drift
 * guard).</li>
 * </ul>
 *
 * <p>
 * Skipped, with the named reason, only where the corpus is absent everywhere; where it exists the
 * test runs and fails on any drift (review L3).
 * </p>
 */
class ModelQualifierAmbiguityRealStoreTest
{

    /**
     * The measured ambiguity roster per SDTM-family IG the fixture STORE holds (2026-11-03, read
     * from the seeded store, not the pickle). ⚠ SDTMIG 3.3's model adds {@code PRESP} to the three
     * the plan named, and so does SDTMIG-MD 1.1's: their Events and Interventions labels differ
     * only in capitalisation ({@code Pre-specified} / {@code Pre-Specified}); the comparison stays
     * exact, so it is not-a-qualifier too (coordinator ruling by precedent, plan ENG-D7 addendum:
     * choosing one spelling could create false findings).
     */
    private static final Map<String, List<String>> AMBIGUOUS = Map.ofEntries(
            Map.entry("3-1-2", List.of("DECOD", "LOC", "MODIFY")),
            Map.entry("3-1-3", List.of("DECOD", "LOC", "MODIFY")),
            Map.entry("3-2", List.of("DECOD", "LOC", "MODIFY")),
            Map.entry("3-3", List.of("DECOD", "LOC", "MODIFY", "PRESP")),
            Map.entry("3-4", List.of("DECOD", "LOC", "MODIFY")),
            Map.entry("ap-1-0", List.of("DECOD", "LOC", "MODIFY")),
            Map.entry("md-1-0", List.of("DECOD", "LOC", "MODIFY")),
            Map.entry("md-1-1", List.of("DECOD", "LOC", "MODIFY", "PRESP")));

    @TempDir
    private static Path sharedTemp;

    private static @Nullable MetadataStore store;

    private static @Nullable StoreMetadataProviderFactory factory;

    @BeforeAll
    static void seedProductsOnly() throws IOException
    {
        assumeTrue(RealCorpusLocator.locate().isPresent(), RealCorpusLocator.ABSENT_MESSAGE);
        Path corpus = RealCorpusLocator.locate().orElseThrow();
        Path source = Files.createDirectories(sharedTemp.resolve("products-only"));
        for (String file : List.of("standards_details.pkl", "standards_models.pkl"))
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
    void theAmbiguityRosterIsPinnedAndEveryOtherFragmentAgreesWithStoreLabels()
    {
        StoreLabels labels = new StoreCatalogue(held()).labels(_ ->
        {
        });
        TreeSet<String> fragments = new TreeSet<>();
        for (String key : held().productCatalogue())
        {
            if (key.startsWith("standards/sdtmig/"))
            {
                held().product(key).map(StoredProduct::modelHref)
                        .flatMap(MetadataProductKeys::modelKeyOf).flatMap(k -> held().product(k))
                        .ifPresent(m -> fragments.addAll(qualifierFragments(m)));
            }
        }
        assertFalse(fragments.isEmpty(),
                "the store holds no SDTM model: " + held().productCatalogue());
        Map<String, List<String>> ambiguous = new TreeMap<>();
        List<String> disagreements = new ArrayList<>();
        int served = 0;
        for (String key : held().productCatalogue())
        {
            if (!key.startsWith("standards/sdtmig/"))
            {
                continue;
            }
            String version = key.substring(key.lastIndexOf('/') + 1);
            MetadataProvider p = java.util.Objects.requireNonNull(factory)
                    .forSdtm("sdtmig", version, List.of()).orElseThrow();
            List<String> roster = new ArrayList<>();
            for (String fragment : fragments)
            {
                QualifierLabel walk = p.getModelQualifierLabel(fragment);
                Optional<String> first = labels.qualifierVariableLabel("sdtmig", version, fragment);
                switch (walk)
                {
                case QualifierLabel.Label label ->
                {
                    served++;
                    if (!first.equals(Optional.of(label.text())))
                    {
                        disagreements.add(version + " " + fragment + ": walk " + label.text()
                                + " / StoreLabels " + first);
                    }
                }
                case QualifierLabel.NotAQualifier _ -> first.ifPresent(_ -> roster.add(fragment));
                case QualifierLabel.Unservable _ ->
                {
                    if (first.isPresent())
                    {
                        disagreements.add(version + " " + fragment
                                + ": walk UNSERVABLE / StoreLabels " + first);
                    }
                }
                }
            }
            ambiguous.put(version, roster);
        }
        assertTrue(served > 0, "no fragment was served: the agreement is vacuous");
        assertEquals(List.of(), disagreements, "the engine walk drifted from StoreLabels");
        assertEquals(AMBIGUOUS, ambiguous, "the two-class ambiguity roster per SDTMIG version");
    }


    /**
     * The seeded store; a field read, so no local resource is left unclosed (PMD CloseResource).
     */
    private static MetadataStore held()
    {
        return java.util.Objects.requireNonNull(store);
    }


    /** The {@code --X} fragments of a model's Events and Interventions class variables. */
    private static List<String> qualifierFragments(StoredProduct aModel)
    {
        List<String> out = new ArrayList<>();
        for (StoredClass c : aModel.classes())
        {
            if (c.name() != null && (c.name().equalsIgnoreCase("Events")
                    || c.name().equalsIgnoreCase("Interventions")))
            {
                for (StoredVariable v : c.classVariables())
                {
                    if (v.name() != null && v.name().startsWith("--"))
                    {
                        out.add(v.name().substring(2));
                    }
                }
            }
        }
        return out;
    }
}
