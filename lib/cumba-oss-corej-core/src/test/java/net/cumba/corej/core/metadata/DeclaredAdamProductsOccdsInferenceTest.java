package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import net.cumba.corej.core.metadata.MetadataLibraryProvider.DeclaredAdamProduct;
import net.cumba.corej.core.metadata.store.StoredDataStructure;
import net.cumba.corej.core.metadata.store.StoredProduct;
import net.cumba.corej.core.metadata.store.StoredVariable;
import net.cumba.corej.core.metadata.store.StoredVariableSet;
import net.cumba.datatable.testkit.LoggerCapture;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-library-template-label-resolution} D10 — the OCCDS product inferred from the ADaMIG's
 * generation inside {@link DeclaredAdamProducts#assemble}, the single construction site.
 */
class DeclaredAdamProductsOccdsInferenceTest
{

    private static final String IG10 = "standards/adam/adamig-1-0";

    private static final String IG11 = "standards/adam/adamig-1-1";

    private static final String IG12 = "standards/adam/adamig-1-2";

    private static final String IG13 = "standards/adam/adamig-1-3";

    private static final String OCCDS10 = "standards/adam/adam-occds-1-0";

    private static final String OCCDS11 = "standards/adam/adam-occds-1-1";

    private static final String ADAE = "standards/adam/adam-adae-1-0";

    private static final String TIG = "standards/tig/1-0/adam";

    private static StoredProduct product(String key, String structureName, String className)
    {
        StoredVariable v = StoredVariable.builder().name("USUBJID")
                .label("Unique Subject Identifier").ordinal("1").core("Req").simpleDatatype("Char")
                .build();
        return StoredProduct.builder().key(key).name(key).version("x")
                .dataStructures(
                        List.of(new StoredDataStructure(structureName, structureName, "1",
                                className, null, List.of(new StoredVariableSet("Identifier",
                                        "Identifier Variables", "1", List.of(v), null)),
                                null)))
                .build();
    }

    private static final Map<String, StoredProduct> STORE = Map.of(//
            IG10, product(IG10, "ADSL", "ADSL"), //
            IG11, product(IG11, "ADSL", "ADSL"), //
            IG12, product(IG12, "ADSL", "ADSL"), //
            IG13, product(IG13, "ADSL", "SUBJECT LEVEL ANALYSIS DATASET"), //
            OCCDS10, product(OCCDS10, "OCCDS", "OCCDS"), //
            OCCDS11, product(OCCDS11, "OCCDS", "OCCURRENCE DATA STRUCTURE"), //
            ADAE, product(ADAE, "ADAE", "ADAE"), //
            TIG, product(TIG, "ADSL", "SUBJECT LEVEL ANALYSIS DATASET"));

    private static StoredProduct fetch(String key) throws IOException
    {
        StoredProduct p = STORE.get(key);
        if (p == null)
        {
            throw new IOException("no product " + key);
        }
        return p;
    }


    private static List<String> keys(List<DeclaredAdamProduct> declared)
    {
        return declared.stream().map(DeclaredAdamProduct::cacheKey).toList();
    }


    @Test
    void theOccdsOfTheAdamigsGenerationIsAppendedLast() throws IOException
    {
        assertEquals(List.of(IG11, OCCDS10), keys(DeclaredAdamProducts.assemble("adamig", "1-1",
                List.of(IG11), DeclaredAdamProductsOccdsInferenceTest::fetch)));
        assertEquals(List.of(IG12, OCCDS11), keys(DeclaredAdamProducts.assemble("adamig", "1-2",
                List.of(IG12), DeclaredAdamProductsOccdsInferenceTest::fetch)));
        assertEquals(List.of(IG13, OCCDS11), keys(DeclaredAdamProducts.assemble("adamig", "1-3",
                List.of(IG13), DeclaredAdamProductsOccdsInferenceTest::fetch)));
        // the -s/-v fallback (nothing ADaM-shaped declared) infers too
        assertEquals(List.of(IG11, OCCDS10), keys(DeclaredAdamProducts.assemble("adamig", "1-1",
                List.of(), DeclaredAdamProductsOccdsInferenceTest::fetch)));
    }


    @Test
    void anExplicitOccurrenceProductWinsWhateverItsVersion() throws IOException
    {
        assertEquals(List.of(IG13, OCCDS10),
                keys(DeclaredAdamProducts.assemble("adamig", "1-3", List.of(IG13, OCCDS10),
                        DeclaredAdamProductsOccdsInferenceTest::fetch)),
                "a declared OCCDS 1.0 under ADaMIG 1.3 is the user's choice");
        assertEquals(List.of(OCCDS11, IG11), keys(DeclaredAdamProducts.assemble("adamig", "1-1",
                List.of(OCCDS11, IG11), DeclaredAdamProductsOccdsInferenceTest::fetch)));
        assertEquals(List.of(IG11, ADAE),
                keys(DeclaredAdamProducts.assemble("adamig", "1-1", List.of(IG11, ADAE),
                        DeclaredAdamProductsOccdsInferenceTest::fetch)),
                "adam-adae-1-0 publishes an occurrence structure: explicit, nothing inferred");
    }


    /**
     * CJ-2 W5 (BOOLRET): the inference source is the first declared ADaMIG, not the first declared
     * ADaM product — a non-occurrence supplement declared ahead of ADaMIG 1.1 neither names a
     * generation nor suppresses the inference.
     */
    @Test
    void theInferenceSourceIsTheFirstAdamigNotTheFirstAdamProduct() throws IOException
    {
        String tte = "standards/adam/adam-tte-1-0";
        StoredProduct tteProduct = product(tte, "ADTTE", "BDS");
        assertEquals(List.of(tte, IG11, OCCDS10), keys(DeclaredAdamProducts.assemble("adamig",
                "1-1", List.of(tte, IG11), key -> tte.equals(key) ? tteProduct : fetch(key))));
    }


    @Test
    void nothingIsInferredForAdamig10OrATigLeg() throws IOException
    {
        assertEquals(List.of(IG10), keys(DeclaredAdamProducts.assemble("adamig", "1-0",
                List.of(IG10), DeclaredAdamProductsOccdsInferenceTest::fetch)));
        assertEquals(List.of(TIG), keys(DeclaredAdamProducts.assemble("tig", "1-0", List.of(TIG),
                DeclaredAdamProductsOccdsInferenceTest::fetch)));
    }


    @Test
    void anInferredProductTheSourceLacksIsSkippedNotADegradedRun() throws IOException
    {
        assertEquals(List.of(IG11),
                keys(DeclaredAdamProducts.assemble("adamig", "1-1", List.of(IG11), key ->
                {
                    if (OCCDS10.equals(key))
                    {
                        throw new IOException("store has no " + key);
                    }
                    return fetch(key);
                })));
        // the declared product itself still throws, as before
        assertThrows(IOException.class,
                () -> DeclaredAdamProducts.assemble("adamig", "1-1",
                        List.of("standards/adam/adamig-7-7"),
                        DeclaredAdamProductsOccdsInferenceTest::fetch));
    }


    /**
     * §6b, the assembly's last step (Pack CJ-2 W3, {@code validateDeclaredStructures}): a declared
     * product none of whose structures maps to an ADaM structure token is refused — declaring it
     * would be a silent no-op — while the IG beside it assembles as before.
     */
    @Test
    void aDeclaredProductWithNoAddressableStructureIsRefused() throws IOException
    {
        String foo = "standards/adam/adam-foo-1-0";
        StoredProduct unmapped = product(foo, "FOO", "NOT A DATA STRUCTURE");
        UnmappedMetadataProductException e = assertThrows(UnmappedMetadataProductException.class,
                () -> DeclaredAdamProducts.assemble("adamig", "1-1", List.of(IG11, foo),
                        key -> foo.equals(key) ? unmapped : fetch(key)));
        assertEquals(new UnmappedMetadataProductException(foo, List.of("FOO")).getMessage(),
                e.getMessage());
    }

    // ------------------------------------------------------------------
    // Pack CJ-2 W4 — what the assembly announces: each disposition's level and its arguments
    // ------------------------------------------------------------------

    /** One captured record: its level and its parameters. */
    private record Logged(Level level, List<Object> parameters)
    {
    }


    private interface Assembly
    {

        List<DeclaredAdamProduct> run() throws IOException;
    }

    private static List<Logged> logged(Assembly aAssembly) throws IOException
    {
        try (LoggerCapture log = LoggerCapture.attach(DeclaredAdamProducts.class.getName()))
        {
            aAssembly.run();
            List<Logged> out = new java.util.ArrayList<>();
            List<LogRecord> records = log.records();
            for (int i = 0; i < records.size(); i++)
            {
                out.add(new Logged(records.get(i).getLevel(), List.of(log.parametersOf(i))));
            }
            return out;
        }
    }


    @Test
    void theDeclaredListAndTheInferredOccdsAreAnnouncedAtInfo() throws IOException
    {
        assertEquals(
                List.of(new Logged(Level.INFO, List.of(1, List.of(IG11))),
                        new Logged(Level.INFO, List.of(IG11, OCCDS10))),
                logged(() -> DeclaredAdamProducts.assemble("adamig", "1-1", List.of(IG11),
                        DeclaredAdamProductsOccdsInferenceTest::fetch)));
        // the -s/-v fallback declares nothing, so only the inference is announced
        assertEquals(List.of(new Logged(Level.INFO, List.of(IG11, OCCDS10))),
                logged(() -> DeclaredAdamProducts.assemble("adamig", "1-1", List.of(),
                        DeclaredAdamProductsOccdsInferenceTest::fetch)));
    }


    @Test
    void aNonAdamKeyIsAnnouncedAndDoesNotContribute() throws IOException
    {
        String sdtm = "standards/sdtmig/3-4";
        assertEquals(
                List.of(new Logged(Level.INFO, List.of(sdtm)),
                        new Logged(Level.INFO, List.of(IG11, OCCDS10))),
                logged(() -> DeclaredAdamProducts.assemble("adamig", "1-1", List.of(sdtm),
                        DeclaredAdamProductsOccdsInferenceTest::fetch)));
    }


    @Test
    void noInferenceForATigLegOrAdamig10IsSaidAtInfo() throws IOException
    {
        assertEquals(
                List.of(new Logged(Level.INFO, List.of(1, List.of(TIG))),
                        new Logged(Level.INFO, List.of(TIG))),
                logged(() -> DeclaredAdamProducts.assemble("tig", "1-0", List.of(TIG),
                        DeclaredAdamProductsOccdsInferenceTest::fetch)));
        assertEquals(
                List.of(new Logged(Level.INFO, List.of(1, List.of(IG10))),
                        new Logged(Level.INFO, List.of(IG10, "1-0"))),
                logged(() -> DeclaredAdamProducts.assemble("adamig", "1-0", List.of(IG10),
                        DeclaredAdamProductsOccdsInferenceTest::fetch)));
    }


    @Test
    void anInferredProductTheSourceLacksIsAWarningNamingItsSourceAndCause() throws IOException
    {
        assertEquals(
                List.of(new Logged(Level.INFO, List.of(1, List.of(IG11))),
                        new Logged(Level.WARNING,
                                List.of(OCCDS10, IG11, "store has no " + OCCDS10))),
                logged(() -> DeclaredAdamProducts.assemble("adamig", "1-1", List.of(IG11), key ->
                {
                    if (OCCDS10.equals(key))
                    {
                        throw new IOException("store has no " + key);
                    }
                    return fetch(key);
                })));
    }


    /**
     * §6b's other half: a declared product of which only SOME structures map is assembled, with a
     * WARNING naming the unmapped structures and how many map.
     */
    @Test
    void aPartlyUnmappedProductIsAssembledWithAWarning() throws IOException
    {
        String mixed = "standards/adam/adam-mixed-1-0";
        StoredProduct adsl = product(mixed, "ADSL", "ADSL");
        StoredProduct partly = StoredProduct.builder().key(mixed).name(mixed).version("x")
                .dataStructures(List.of(adsl.dataStructures().get(0),
                        product(mixed, "FOO", "NOT A DATA STRUCTURE").dataStructures().get(0)))
                .build();
        List<Logged> logged = logged(() -> DeclaredAdamProducts.assemble("adamig", "1-1",
                List.of(IG11, mixed), key -> mixed.equals(key) ? partly : fetch(key)));
        assertEquals(new Logged(Level.WARNING, List.of(mixed, 1, List.of("FOO"), 1)),
                logged.get(logged.size() - 1), logged.toString());
    }
}
