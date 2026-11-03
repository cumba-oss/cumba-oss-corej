package net.cumba.corej.core.metadata.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.cumba.cdisc.metadata.store.MetadataStore;
import net.cumba.cdisc.metadata.store.RealCorpusLocator;
import net.cumba.cdisc.metadata.store.pickle.LocalPickleSource;
import net.cumba.cdisc.metadata.store.seed.PickleStoreSeeder;
import net.cumba.cdisc.metadata.store.seed.StoreSeedOptions;
import net.cumba.corej.core.exec.LibraryLists;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.datatable.metadata.ICodeList;
import net.cumba.datatable.metadata.ICodelistEntry;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The instrument convention of {@code ct_class_terms(…, instrument=)} on OUR metadata store seeded
 * from the real {@code sdtmct-2026-03-27} pickle ({@code PLAN-corej-engine-sdtm-increment-gaps}
 * G-351, ENG-D2 / ENG-D3). ⚠ The {@code --CAT} term → synonym → {@code <synonym>TC} /
 * {@code <synonym>TN} rule is a <b>measured CT convention, not a documented contract</b>, so this
 * test pins it as rosters: every Test Code and Test Name list of the three QRS classes is reached
 * from exactly one category term, except the named misses, and no category term reaches two lists
 * of one role. A later CT pin that breaks the convention reds here (plan §7).
 *
 * <p>
 * Skipped only where the corpus is absent everywhere; where it exists the test runs (review L3).
 * </p>
 */
class InstrumentCodelistRealStoreTest
{

    private static final String CT = "sdtmct-2026-03-27";

    /** ENG-D3: the lists no category term's synonym names, per class / role (a roster). */
    private static final Map<String, List<String>> MISSES = Map.of("Questionnaire/Test Code",
            List.of("FACT104TC"), "Questionnaire/Test Name", List.of("FACT104TN"));

    @TempDir
    private static Path sharedTemp;

    private static @Nullable MetadataStore store;

    private static @Nullable MetadataProvider provider;

    @BeforeAll
    static void seedTheProductsAndOneCtPackage() throws IOException
    {
        assumeTrue(RealCorpusLocator.locate().isPresent(), RealCorpusLocator.ABSENT_MESSAGE);
        Path corpus = RealCorpusLocator.locate().orElseThrow();
        Path source = Files.createDirectories(sharedTemp.resolve("products-and-ct"));
        for (String file : List.of("standards_details.pkl", "standards_models.pkl", CT + ".pkl"))
        {
            Files.copy(corpus.resolve(file), source.resolve(file));
        }
        Path target = sharedTemp.resolve("store.zip");
        new PickleStoreSeeder(new LocalPickleSource(source)).seed(StoreSeedOptions.of(target));
        store = MetadataStore.open(target);
        provider = new StoreMetadataProviderFactory(store).forSdtm("sdtmig", "3-4", List.of(CT))
                .orElseThrow();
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
    void everyInstrumentListIsReachedFromItsCategoryTermExceptTheNamedMisses()
    {
        MetadataProvider p = java.util.Objects.requireNonNull(provider);
        Map<String, List<String>> misses = new TreeMap<>();
        List<String> ambiguous = new ArrayList<>();
        for (String ctClass : LibraryLists.CT_CLASSES)
        {
            String categoryList = LibraryLists.INSTRUMENT_CATEGORY_CODELISTS.get(ctClass);
            ICodeList category = p.getCodelist(categoryList)
                    .orElseThrow(() -> new AssertionError(categoryList + " is not in " + CT));
            for (String role : LibraryLists.INSTRUMENT_ROLES)
            {
                Set<String> all = new LinkedHashSet<>();
                p.getCodelistsOfClass(ctClass, role).forEach(cl -> all.add(submissionValue(cl)));
                assertFalse(all.isEmpty(), ctClass + "/" + role + " has no list: vacuous");
                Set<String> reached = new LinkedHashSet<>();
                for (ICodelistEntry term : category.getEntries())
                {
                    List<ICodeList> lists = p.getCodelistsOfInstrument(ctClass, role,
                            term.getCodeValue());
                    if (lists.size() > 1)
                    {
                        ambiguous.add(ctClass + "/" + role + " " + term.getCodeValue() + " → "
                                + lists.stream()
                                        .map(InstrumentCodelistRealStoreTest::submissionValue)
                                        .toList());
                    }
                    lists.forEach(cl -> reached.add(submissionValue(cl)));
                }
                assertTrue(all.containsAll(reached), "only lists of the class and role");
                List<String> missed = all.stream().filter(cl -> !reached.contains(cl)).sorted()
                        .toList();
                if (!missed.isEmpty())
                {
                    misses.put(ctClass + "/" + role, missed);
                }
            }
        }
        assertEquals(List.of(), ambiguous, "ENG-D2: 0 ambiguous matches");
        assertEquals(new TreeMap<>(MISSES), misses, "ENG-D3: the miss roster");
    }


    private static String submissionValue(ICodeList aList)
    {
        return aList.getMetaValue(MetadataKeys.CODELIST_SUBMISSION_VALUE).map(Object::toString)
                .orElse(aList.getName());
    }
}
