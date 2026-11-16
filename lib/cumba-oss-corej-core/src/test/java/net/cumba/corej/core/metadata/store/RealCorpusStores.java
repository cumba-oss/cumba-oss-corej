package net.cumba.corej.core.metadata.store;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.cumba.cdisc.metadata.store.RealCorpusLocator;
import net.cumba.cdisc.metadata.store.pickle.LocalPickleSource;
import net.cumba.cdisc.metadata.store.seed.PickleStoreSeeder;
import net.cumba.cdisc.metadata.store.seed.StoreSeedOptions;
import net.cumba.cdisc.metadata.store.seed.StoreSeedReport;

/**
 * Metadata stores seeded from a selection of the real CDISC pickle corpus, seeded once per JVM per
 * selection and shared by the real-store tests.
 *
 * <p>
 * The tests seed in a class-level {@code @BeforeAll}. A mutation tester runs every test on its own,
 * and so runs a class's {@code @BeforeAll} again for each of its tests it runs, for every mutant
 * that reaches them, and counts that time in no test's measured time (its time limit for the test
 * is derived from the test alone). Seeding was most of the time of those runs. The seeding code and
 * its input are the metadata store module's and the corpus's, never this engine's, so a store
 * seeded once is the store every later seed would write: sharing it hides nothing from a mutant of
 * the engine. What the engine builds over the store — opening it, the providers and factories — is
 * still built by each test class.
 * </p>
 *
 * <p>
 * The files live in a temporary directory of the JVM, deleted when it exits.
 * </p>
 */
public final class RealCorpusStores
{

    /** A seeded store and the seed's own report. */
    public record Seeded(Path store, StoreSeedReport report)
    {
    }

    private static final Map<List<String>, Seeded> SEEDED = new HashMap<>();

    private RealCorpusStores()
    {
    }


    /**
     * The store seeded from exactly these files of the real corpus, seeded on the first request of
     * this JVM for the selection; the caller has assumed the corpus present.
     *
     * @param aPickles
     *            the pickle files of the corpus to seed from
     * @return the store file and the seed's report
     * @throws IOException
     *             if the corpus cannot be read or the store cannot be written
     */
    public static synchronized Seeded seeded(List<String> aPickles) throws IOException
    {
        List<String> key = List.copyOf(aPickles);
        Seeded cached = SEEDED.get(key);
        if (cached != null)
        {
            return cached;
        }
        Path corpus = RealCorpusLocator.locate().orElseThrow();
        Path dir = Files.createTempDirectory("corej-real-corpus-store-");
        Runtime.getRuntime().addShutdownHook(new Thread(() -> deleteTree(dir)));
        Path source = Files.createDirectories(dir.resolve("pickles"));
        for (String file : key)
        {
            Files.copy(corpus.resolve(file), source.resolve(file));
        }
        Path store = dir.resolve("store.zip");
        StoreSeedReport report = new PickleStoreSeeder(new LocalPickleSource(source))
                .seed(StoreSeedOptions.of(store));
        Seeded seeded = new Seeded(store, report);
        SEEDED.put(key, seeded);
        return seeded;
    }


    private static void deleteTree(Path aDir)
    {
        try (Stream<Path> paths = Files.walk(aDir))
        {
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList())
            {
                Files.deleteIfExists(p);
            }
        }
        catch (IOException e)
        {
            throw new UncheckedIOException(e);
        }
    }
}
