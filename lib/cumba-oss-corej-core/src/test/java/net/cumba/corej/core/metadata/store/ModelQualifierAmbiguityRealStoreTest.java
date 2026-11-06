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
import java.util.Set;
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
import net.cumba.corej.core.exec.QualifierName;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code model_qualifier_label} on OUR metadata store seeded from the real corpus's two standards
 * pickles ({@code PLAN-corej-engine-sdtm-increment-gaps} G-400, ENG-D7 / ENG-D8, review M1 and
 * confirmation look N1). Per SDTMIG version the store holds:
 *
 * <ul>
 * <li><b>The ambiguity roster</b>: the fragments whose Events and Interventions roots carry
 * different labels — which the engine answers as not-a-qualifier (a MissingValue), while
 * {@code StoreLabels.qualifierVariableLabel} answers the first class's — pinned as a
 * {@code List.of} roster per version (memory {@code count-pin-blind-to-rekey}: a roster, not a
 * count).</li>
 * <li><b>The agreement</b>: for every other fragment of the model's two class roots the engine's
 * own walk and {@code StoreLabels} — the Define-XML DD0116 path — give the same answer (the drift
 * guard), except the Topic variables, which the walk skips ({@code TOPIC},
 * {@code PLAN-engine-model-qualifier-fragment} FQ-D16).</li>
 * <li><b>The reverse</b> ({@code model_qualifier_name}, G-414): no label names two qualifiers, and
 * every class variable's label answers what the forward implies; and the class variables' roles are
 * pinned per version.</li>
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

    /**
     * The Topic variables per SDTMIG version ({@code PLAN-engine-model-qualifier-fragment} FQ-D16,
     * P0 census 2026-11-06): {@code --TERM} (Events) and {@code --TRT} (Interventions) in every
     * model, which the engine answers as not-a-qualifier while {@code StoreLabels} — the Define-XML
     * DD0116 path, where a Topic variable's label is in scope — answers their label.
     */
    private static final Map<String, List<String>> TOPIC = Map.ofEntries(
            Map.entry("3-1-2", List.of("TERM", "TRT")), Map.entry("3-1-3", List.of("TERM", "TRT")),
            Map.entry("3-2", List.of("TERM", "TRT")), Map.entry("3-3", List.of("TERM", "TRT")),
            Map.entry("3-4", List.of("TERM", "TRT")), Map.entry("ap-1-0", List.of("TERM", "TRT")),
            Map.entry("md-1-0", List.of("TERM", "TRT")),
            Map.entry("md-1-1", List.of("TERM", "TRT")));

    /**
     * The labels two or more names carry per SDTMIG version ({@code PLAN-engine-model-qualifier-
     * fragment} G-414, P0 census 2026-11-06): none in any model the store holds, so the reverse's
     * "two qualifiers, one label" arm is a contract pinned only on fixtures — a roster per version,
     * not a count (memory {@code count-pin-blind-to-rekey}).
     */
    private static final Map<String, List<String>> NO_LABEL_NAMES_TWO = Map.ofEntries(
            Map.entry("3-1-2", List.of()), Map.entry("3-1-3", List.of()),
            Map.entry("3-2", List.of()), Map.entry("3-3", List.of()), Map.entry("3-4", List.of()),
            Map.entry("ap-1-0", List.of()), Map.entry("md-1-0", List.of()),
            Map.entry("md-1-1", List.of()));

    /** The roles of the Events and Interventions class variables, in every model held. */
    private static final Set<String> ROLES = Set.of("Topic", "Record Qualifier",
            "Variable Qualifier", "Synonym Qualifier", "Grouping Qualifier");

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
        Map<String, List<String>> topic = new TreeMap<>();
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
            List<String> topicRoster = new ArrayList<>();
            Set<String> topics = topicFragments(model(key));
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
                case QualifierLabel.NotAQualifier _ -> first.ifPresent(_ ->
                {
                    if (topics.contains(fragment))
                    {
                        topicRoster.add(fragment);
                    }
                    else
                    {
                        roster.add(fragment);
                    }
                });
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
            topic.put(version, topicRoster);
        }
        assertTrue(served > 0, "no fragment was served: the agreement is vacuous");
        assertEquals(List.of(), disagreements, "the engine walk drifted from StoreLabels");
        assertEquals(AMBIGUOUS, ambiguous, "the two-class ambiguity roster per SDTMIG version");
        assertEquals(TOPIC, topic, "the Topic roster per SDTMIG version: the deliberate"
                + " disagreement with StoreLabels (FQ-D16)");
    }


    /**
     * {@code PLAN-engine-model-qualifier-fragment} G-414 — {@code model_qualifier_name} on the real
     * store, per SDTMIG version held: (1) the roster of labels that two or more names carry, in the
     * raw population of the model's Events and Interventions class variables (a superset of what
     * the walk reads), is pinned empty per version — a store model gaining such a label turns it
     * red with the label named; (2) every class variable's label answers the reverse the forward
     * implies: a qualifier's own label its name, each class label of a two-class name that name, a
     * Topic label and a label FA may not borrow no name (the drift guard between the directions).
     */
    @Test
    void theReverseAnswersEveryLabelTheForwardImpliesAndNoLabelNamesTwoQualifiers()
    {
        Map<String, List<String>> multiNamed = new TreeMap<>();
        List<String> disagreements = new ArrayList<>();
        int named = 0;
        for (String key : held().productCatalogue())
        {
            if (!key.startsWith("standards/sdtmig/"))
            {
                continue;
            }
            String version = key.substring(key.lastIndexOf('/') + 1);
            MetadataProvider p = java.util.Objects.requireNonNull(factory)
                    .forSdtm("sdtmig", version, List.of()).orElseThrow();
            StoredProduct model = model(key);
            Map<String, Set<String>> namesByLabel = new TreeMap<>();
            for (StoredVariable v : qualifierVariables(model))
            {
                namesByLabel.computeIfAbsent(v.label(), _ -> new TreeSet<>())
                        .add(v.name().substring(2));
            }
            multiNamed.put(version, namesByLabel.entrySet().stream()
                    .filter(e -> e.getValue().size() > 1).map(Map.Entry::getKey).toList());
            Set<String> topics = topicFragments(model);
            List<String> twoClass = AMBIGUOUS.getOrDefault(version, List.of());
            for (StoredVariable v : qualifierVariables(model))
            {
                String fragment = v.name().substring(2);
                String label = v.label();
                QualifierLabel forward = p.getModelQualifierLabel(fragment);
                QualifierName expected = topics.contains(fragment)
                        || !(forward.equals(new QualifierLabel.Label(label))
                                || twoClass.contains(fragment))
                                        ? QualifierName.NOT_A_QUALIFIER_LABEL
                                        : new QualifierName.Name(fragment);
                QualifierName reverse = p.getModelQualifierName(label);
                if (reverse instanceof QualifierName.Name)
                {
                    named++;
                }
                if (!expected.equals(reverse))
                {
                    disagreements.add(version + " " + fragment + " \"" + label + "\": forward "
                            + forward + ", reverse " + reverse + ", expected " + expected);
                }
            }
        }
        assertTrue(named > 0, "no label was named: the round trip is vacuous");
        assertEquals(List.of(), disagreements, "the reverse drifted from the forward");
        assertEquals(NO_LABEL_NAMES_TWO, multiNamed,
                "the labels two or more names carry, per SDTMIG version");
    }


    /**
     * {@code PLAN-engine-model-qualifier-fragment} FQ-D16, T2 (c): the roles of the Events and
     * Interventions class variables per SDTMIG version held. The walk drops only the {@code Topic}
     * role; a new non-qualifier role (an Identifier or Timing role, say) would be kept by both
     * directions and agree with itself, so it is pinned here instead.
     */
    @Test
    void theClassVariableRolesAreTheTopicAndTheFourQualifierRoles()
    {
        Map<String, Set<String>> roles = new TreeMap<>();
        for (String key : held().productCatalogue())
        {
            if (key.startsWith("standards/sdtmig/"))
            {
                Set<String> found = new TreeSet<>();
                qualifierVariables(model(key)).forEach(v -> found.add(String.valueOf(v.role())));
                roles.put(key.substring(key.lastIndexOf('/') + 1), found);
            }
        }
        Map<String, Set<String>> expected = new TreeMap<>();
        AMBIGUOUS.keySet().forEach(version -> expected.put(version, ROLES));
        assertEquals(expected, roles, "the class-variable roles per SDTMIG version");
    }


    /**
     * The seeded store; a field read, so no local resource is left unclosed (PMD CloseResource).
     */
    private static MetadataStore held()
    {
        return java.util.Objects.requireNonNull(store);
    }


    /** The SDTM model an SDTMIG product names by its {@code modelHref}. */
    private static StoredProduct model(String aIgKey)
    {
        return held().product(aIgKey).map(StoredProduct::modelHref)
                .flatMap(MetadataProductKeys::modelKeyOf).flatMap(k -> held().product(k))
                .orElseThrow(() -> new AssertionError("no SDTM model for " + aIgKey));
    }


    /**
     * A model's Events and Interventions class variables named {@code --X} with a non-blank label,
     * unfiltered (the raw population of the plan's census).
     */
    private static List<StoredVariable> qualifierVariables(StoredProduct aModel)
    {
        List<StoredVariable> out = new ArrayList<>();
        for (StoredClass c : aModel.classes())
        {
            if (c.name() != null && (c.name().equalsIgnoreCase("Events")
                    || c.name().equalsIgnoreCase("Interventions")))
            {
                for (StoredVariable v : c.classVariables())
                {
                    if (v.name() != null && v.name().startsWith("--") && v.name().length() > 2
                            && v.label() != null && !v.label().isBlank())
                    {
                        out.add(v);
                    }
                }
            }
        }
        return out;
    }


    /** The fragments of a model's Events and Interventions Topic variables. */
    private static Set<String> topicFragments(StoredProduct aModel)
    {
        Set<String> out = new TreeSet<>();
        qualifierVariables(aModel).stream().filter(v -> "Topic".equalsIgnoreCase(v.role()))
                .forEach(v -> out.add(v.name().substring(2)));
        return out;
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
