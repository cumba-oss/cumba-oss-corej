package net.cumba.corej.core.metadata.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.cumba.cdisc.metadata.store.MetadataStore;
import net.cumba.cdisc.metadata.store.RealCorpusLocator;
import net.cumba.cdisc.metadata.store.pickle.LocalPickleSource;
import net.cumba.cdisc.metadata.store.seed.PickleStoreSeeder;
import net.cumba.cdisc.metadata.store.seed.StoreSeedOptions;
import net.cumba.cdisc.metadata.store.seed.StoreSeedReport;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The engine's reads of the E14-supplemented {@code standards/sendig/dart-1-2} on OUR metadata
 * store seeded from the real corpus (D7, PLAN-seed-sendig-dart-1-2; Q1 (c); review L3).
 *
 * <p>
 * The seed side — the pinned pickle lacks the key, so the supplement is APPLIED and its model
 * {@code models/sdtm/1-6} is held — is pinned with the store, in the metadata store module's
 * {@code StoreSeederRealDataConformanceTest}. These are the engine halves of that test, split off
 * when it moved to the store's repository (PACK N MOVE-STORE-TEST, 2026-11-12; owner rule: tests by
 * responsibility): {@link StoreLibraryProvider} and {@link StoreMetadataProviderFactory} are engine
 * classes, so their assertions stay beside them.
 * </p>
 *
 * <p>
 * The store is seeded from the corpus's two standards pickles only (as
 * {@code ModelQualifierAmbiguityRealStoreTest} does): every read here is a product read, and the CT
 * packages are the bulk of a full seed. Skipped, with the named reason, only where the corpus is
 * absent everywhere.
 * </p>
 */
class Dart12SupplementRealStoreTest
{

    @TempDir
    private Path temp;

    @Test
    void theEngineReadsTheSupplementedDart12() throws IOException
    {
        assumeTrue(RealCorpusLocator.locate().isPresent(), RealCorpusLocator.ABSENT_MESSAGE);
        Path corpus = RealCorpusLocator.locate().orElseThrow();
        Path source = Files.createDirectories(temp.resolve("products-only"));
        for (String file : List.of("standards_details.pkl", "standards_models.pkl"))
        {
            Files.copy(corpus.resolve(file), source.resolve(file));
        }
        Path target = temp.resolve("store.zip");
        StoreSeedReport report = new PickleStoreSeeder(new LocalPickleSource(source))
                .seed(StoreSeedOptions.of(target));
        // The precondition the reads below depend on: without it they would read a product the
        // pickle served, not the supplement. Membership, not the roster: the exact list of
        // supplements is the seed's claim, pinned with the store's real-corpus seed test, so a
        // further supplement is landed there and never reds the engine here.
        assertTrue(report.supplemented().contains("standards/sendig/dart-1-2"), report.summary());

        try (MetadataStore store = MetadataStore.open(target))
        {
            StoreLibraryProvider library = StoreLibraryProvider.over(store);
            assertEquals(Optional.of("Exp"),
                    library.variableCoreDesignation("SENDIG-DART", "1.2", "FX", "FXRESCAT"));
            assertEquals(Optional.empty(),
                    library.variableDescription("SENDIG-DART", "1.2", "LB", "LBTESTCD"),
                    "Q1 (c): no DART 1.2 variable description is shipped");
            assertTrue(
                    library.variableDescription("SENDIG", "3.1.1", "LB", "LBTESTCD")
                            .filter(d -> !d.isBlank()).isPresent(),
                    "the control: a SENDIG 3.1.1 variable still answers its CDISC Notes");
            assertEquals(List.of(), library.missedProducts());

            // Review L3, measured: the reachable rule path - get_dataset_filtered_variables(
            // key_name="description") - reads the IG-base + Model-merge rows. Under DART 1.2 no
            // row of an IG-LISTED variable carries the key (Q1 (c)); the rows that do are the
            // model-derived variables the IG dataset does not list, carrying the SDTM 1.6 MODEL's
            // description (the same algorithm-B shape as under every SENDIG) - never IG Notes.
            StoreMetadataProviderFactory providers = new StoreMetadataProviderFactory(store);
            List<Map<String, String>> dartRows = providers.forSdtm("sendig", "dart-1-2", List.of())
                    .orElseThrow().getStandardVariablesDetailed(lbTable(), null);
            assertNotNull(dartRows);
            Set<String> igListed = new LinkedHashSet<>();
            store.product("standards/sendig/dart-1-2").orElseThrow().classes().stream()
                    .flatMap(c -> c.datasets().stream()).filter(d -> "LB".equals(d.name()))
                    .flatMap(d -> d.variables().stream()).forEach(v -> igListed.add(v.name()));
            List<String> igRows = dartRows.stream().map(row -> row.get("name"))
                    .filter(igListed::contains).toList();
            assertFalse(igRows.isEmpty(), "the DART 1.2 LB rows are served: " + dartRows.size());
            List<String> describedIgRows = dartRows.stream().filter(
                    row -> igListed.contains(row.get("name")) && row.containsKey("description"))
                    .map(row -> row.get("name")).toList();
            assertEquals(List.of(), describedIgRows,
                    "Q1 (c): no IG-listed DART 1.2 row carries key_name=description");
            List<Map<String, String>> sendRows = providers.forSdtm("sendig", "3-1-1", List.of())
                    .orElseThrow().getStandardVariablesDetailed(lbTable(), null);
            assertTrue(
                    sendRows.stream()
                            .anyMatch(row -> "LBTESTCD".equals(row.get("name"))
                                    && row.containsKey("description")),
                    "the control: SENDIG 3.1.1's IG-listed LBTESTCD serves key_name=description");
        }
    }


    /** A one-column LB dataset, for the provider's dataset-scoped walks. */
    private static IDataTable lbTable()
    {
        return MockTable.of().name("LB").col("DOMAIN", "LB").build();
    }
}
