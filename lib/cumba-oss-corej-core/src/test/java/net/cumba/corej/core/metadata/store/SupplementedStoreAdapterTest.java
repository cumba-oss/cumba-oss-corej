package net.cumba.corej.core.metadata.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.cumba.cdisc.metadata.store.MetadataStore;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredVariable;
import net.cumba.cdisc.metadata.store.pickle.LocalPickleSource;
import net.cumba.cdisc.metadata.store.seed.PickleStoreSeeder;
import net.cumba.cdisc.metadata.store.seed.SeedFixtures;
import net.cumba.cdisc.metadata.store.seed.StoreSeedOptions;
import net.cumba.cdisc.metadata.store.seed.StoreSeedReport;
import net.cumba.cdisc.metadata.store.standards.ProductKeyResolver;
import net.cumba.corej.core.exec.MetadataProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The E14 seed supplement as the engine's adapters read it (PLAN-seed-sendig-dart-1-2 D3, Q1 (c)):
 * the two cases of {@code SeedRunSupplementTest} that read a supplemented store through
 * {@link StoreLibraryProvider}, {@link StoreMetadataProviderFactory} and
 * {@link ProductKeyResolver}. They stay with the adapters while the seed run's own cases moved with
 * the store to {@code cumba-cdisc-metadata-store} (PLAN-metadata-store-split D2); the supplements
 * provenance line is pinned there ({@code SeedRunErrataTest}).
 */
class SupplementedStoreAdapterTest
{

    private static final String DART_12 = SeedFixtures.DART_12_KEY;

    @TempDir
    private Path temp;

    private Path pickleDir;

    private Path target;

    @BeforeEach
    void writeSource() throws IOException
    {
        pickleDir = Files.createDirectories(temp.resolve("pickles"));
        target = temp.resolve("store").resolve("metadata-cache.zip");
        SeedFixtures.writePickleDir(pickleDir);
    }


    private StoreSeedReport pickleSeed(Path aTarget) throws IOException
    {
        return new PickleStoreSeeder(new LocalPickleSource(pickleDir))
                .seed(StoreSeedOptions.of(aTarget));
    }


    /**
     * The read side, red on a build without the supplement: a source that lacks
     * {@code sendig/dart-1-2} still yields a store that holds it, catalogues it, resolves the
     * packages' declaration and answers the DART 1.2 FX specification ({@code FXRESCAT} is Exp).
     */
    @Test
    void aSourceWithoutDart12YieldsAStoreThatServesIt() throws IOException
    {
        StoreSeedReport report = pickleSeed(target);

        assertEquals(List.of(DART_12), report.supplemented());
        assertEquals(List.of(), report.supplementSkipped());
        assertEquals(5, report.productsSeeded(), "D9: productsSeeded counts the source only");
        assertTrue(report.summary().contains(", 1 supplemented, "), report.summary());
        try (MetadataStore store = MetadataStore.open(target))
        {
            assertTrue(store.product(DART_12).isPresent(), "the supplement is a stored product");
            assertTrue(store.productCatalogue().contains(DART_12),
                    store.productCatalogue().toString());
            assertEquals(new ProductKeyResolver.Result.Resolved(DART_12),
                    ProductKeyResolver.resolve("sendig/dart-1-2",
                            Set.copyOf(store.productCatalogue())),
                    "the packages' declaration resolves on a supplemented store");

            StoreLibraryProvider library = StoreLibraryProvider.over(store);
            assertEquals(Optional.of("Exp"),
                    library.variableCoreDesignation("SENDIG-DART", "1.2", "FX", "FXRESCAT"));
            // PLAN-bugfix-engine-define SV: the DART product itself is no miss; its base SENDIG
            // 3.1.1 is absent from this five-product fixture, and a missing base IS recorded
            // (D-14: the basis line names it, the product answers as stored).
            assertEquals(List.of("standards/sendig/3-1-1"), library.missedProducts(),
                    "no DART 1.2 miss is recorded — only its absent base SENDIG 3.1.1");
            assertTrue(library.publishedStandardVersions("SENDIG-DART").contains("1.2"),
                    library.publishedStandardVersions("SENDIG-DART").toString());

            MetadataProvider dart = new StoreMetadataProviderFactory(store)
                    .forSdtm("sendig", "dart-1-2", List.of()).orElseThrow();
            assertTrue(dart.getExpectedVariables("FX").contains("FXRESCAT"),
                    dart.getExpectedVariables("FX").toString());
        }
    }


    /**
     * Q1 (c): the supplement ships no variable description, so a DART 1.2 description read answers
     * ABSENT — never an empty string — while the variable itself is there. (The control, a SENDIG
     * 3.1.1 description that answers its text, needs the real corpus:
     * {@code StoreSeederRealDataConformanceTest}.)
     */
    @Test
    void aDart12VariableDescriptionReadsAbsent() throws IOException
    {
        pickleSeed(target);
        try (MetadataStore store = MetadataStore.open(target))
        {
            StoreLibraryProvider library = StoreLibraryProvider.over(store);
            assertEquals(Optional.empty(),
                    library.variableDescription("SENDIG-DART", "1.2", "FX", "FXRESCAT"));
            assertEquals(Optional.of("Result Category"),
                    library.variableLabel("SENDIG-DART", "1.2", "FX", "FXRESCAT"),
                    "the variable is held - only its description is absent");
            StoredProduct dart = store.product(DART_12).orElseThrow();
            List<StoredVariable> variables = dart.classes().stream()
                    .flatMap(c -> c.datasets().stream()).flatMap(d -> d.variables().stream())
                    .toList();
            assertEquals(670, variables.size(), "the P1 extract's 670 variables");
            assertTrue(variables.stream().allMatch(v -> v.description() == null),
                    "no DART 1.2 variable carries a description, not even an empty one");
        }
    }
}
