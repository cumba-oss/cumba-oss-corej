package net.cumba.corej.core.metadata.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.cumba.cdisc.metadata.store.MetadataStore;
import net.cumba.cdisc.metadata.store.RealCorpusLocator;
import net.cumba.cdisc.metadata.store.standards.AdamDataStructureDetector;
import net.cumba.cdisc.metadata.store.standards.LibraryVariableAttributes;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.metadata.DefineMetadataListCodec;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-engine-gap-adam-products-codelists-domain-wildcard} EGA-T2 (EG-CG-AR8-2, EGA-D5 / D6
 * / D7): the structure-keyed Library read of a variable an OCCDS product (the D10-inferred one, or
 * a declared one) or any later declared ADaM product defines carries the codelist family — the same
 * keys, through the same code, as a structure the first declared product publishes. Before, those
 * entries came from the stored variables' scalar attributes alone, so {@code ASTDTF},
 * {@code ADURU}, {@code AETRTEM} … answered no {@code codelist} (no SKIP either: the CT rules were
 * silently inert there), and declaring a supplement first blanked ADSL's codelists.
 *
 * <p>
 * Our metadata store seeded from the real corpus's standards pickle and two CT packages (the
 * {@link MultiCodelistRealStoreTest} shape); skipped, with the named reason, only where the corpus
 * is absent everywhere.
 * </p>
 */
class AdamStoredCodelistRealStoreTest
{

    private static final String ADAMCT = "adamct-2025-09-26";

    private static final String SDTMCT = "sdtmct-2025-09-26";

    private static final String IG13 = "standards/adam/adamig-1-3";

    private static final String IG11 = "standards/adam/adamig-1-1";

    private static final String OCCDS11 = "standards/adam/adam-occds-1-1";

    private static final String MD = "standards/adam/adam-md-1-0";

    private static final List<String> OCCDS = List.of(AdamDataStructureDetector.OCCDS);

    private static final List<String> ADSL = List.of(AdamDataStructureDetector.ADSL);

    private static final List<String> BDS = List.of(AdamDataStructureDetector.BDS);

    private static @Nullable MetadataStore store;

    private static @Nullable StoreMetadataProviderFactory factory;

    @BeforeAll
    static void seed() throws IOException
    {
        assumeTrue(RealCorpusLocator.locate().isPresent(), RealCorpusLocator.ABSENT_MESSAGE);
        store = MetadataStore.open(RealCorpusStores.seeded(List.of("standards_details.pkl",
                "standards_models.pkl", ADAMCT + ".pkl", SDTMCT + ".pkl")).store());
        factory = new StoreMetadataProviderFactory(store);
    }


    @AfterAll
    static void close()
    {
        if (store != null)
        {
            store.close();
        }
    }


    private static MetadataProvider adam(String aVersion, List<String> aProducts,
            List<String> aAdamCt, List<String> aSdtmCt)
    {
        return Objects.requireNonNull(factory)
                .forAdam("adamig", aVersion, aProducts, aAdamCt, aSdtmCt).orElseThrow();
    }


    private static MetadataProvider adam(String aVersion, List<String> aProducts)
    {
        return adam(aVersion, aProducts, List.of(ADAMCT), List.of(SDTMCT));
    }


    private static Map<String, String> read(MetadataProvider aProvider, List<String> aTokens,
            String aDataset, String aVariable)
    {
        return aProvider.getVariableMetadata(null, aTokens, List.of(), aDataset, aVariable);
    }


    /**
     * The codelist family of a read, in {@link LibraryVariableAttributes#CODELIST_ATTRIBUTES}
     * order.
     */
    private static Map<String, @Nullable String> family(Map<String, String> aRead)
    {
        Map<String, @Nullable String> out = new LinkedHashMap<>();
        for (String key : LibraryVariableAttributes.CODELIST_ATTRIBUTES)
        {
            out.put(key, aRead.get(key));
        }
        return out;
    }


    private static void assertResolved(Map<String, String> aRead, String aCodelist,
            String aExtensible, String aTerm, String aWhat)
    {
        assertEquals(aCodelist, aRead.get("codelist"), aWhat + ": " + aRead);
        assertEquals(aExtensible, aRead.get("codelist_extensible"), aWhat);
        String values = aRead.get("codelist_coded_values");
        assertNotNull(values, aWhat + ": the coded values");
        assertTrue(DefineMetadataListCodec.decode(values).contains(aTerm),
                aWhat + ": " + aTerm + " in " + values);
        assertNotNull(aRead.get("ccode"), aWhat + ": the C-code");
    }


    @Test
    void theInferredOccdsProductsVariablesCarryTheirCodelists()
    {
        MetadataProvider p13 = adam("1-3", List.of(IG13));
        assertResolved(read(p13, OCCDS, "ADAE", "ASTDTF"), "DATEFL", "false", "D", "1.3 ASTDTF");
        assertResolved(read(p13, OCCDS, "ADAE", "ADURU"), "UNIT", "true", "DAYS", "1.3 ADURU");
        assertResolved(read(p13, OCCDS, "ADAE", "AETRTEM"), "NY", "false", "Y", "1.3 AETRTEM");
        MetadataProvider p11 = adam("1-1", List.of(IG11));
        assertResolved(read(p11, OCCDS, "ADAE", "ASTDTF"), "DATEFL", "false", "D", "1.1 ASTDTF");
        assertResolved(read(p11, OCCDS, "ADAE", "AEACN"), "ACN", "false", "DOSE NOT CHANGED",
                "1.1 AEACN");
        assertFalse(
                DefineMetadataListCodec
                        .decode(read(p13, OCCDS, "ADAE", "ADURU").get("codelist_coded_values"))
                        .contains("DAY"),
                "UNIT holds DAYS, not DAY (the pilot ADAE's own off-CT cell, MED-2)");
    }


    @Test
    void theAnswerDoesNotDependOnTheDeclarationOrder()
    {
        MetadataProvider igOnly = adam("1-3", List.of(IG13));
        MetadataProvider occdsFirst = adam("1-3", List.of(OCCDS11, IG13));
        for (String v : List.of("SEX", "RACE", "AGEU"))
        {
            Map<String, String> before = read(igOnly, ADSL, "ADSL", v);
            assertNotNull(before.get("codelist"), "precondition, the view path: " + v);
            assertEquals(family(before), family(read(occdsFirst, ADSL, "ADSL", v)),
                    "ADSL " + v + " answers alike whichever product is declared first");
        }
        for (String v : List.of("ADTF", "DTYPE"))
        {
            assertEquals(family(read(igOnly, BDS, "ADLB", v)),
                    family(read(occdsFirst, BDS, "ADLB", v)), "BDS " + v);
        }
        assertEquals(family(read(igOnly, OCCDS, "ADAE", "ASTDTF")),
                family(read(occdsFirst, OCCDS, "ADAE", "ASTDTF")),
                "OCCDS ASTDTF: the store path (inferred) and the view path (declared first)");
    }


    @Test
    void aLaterDeclaredProductsVariablesCarryTheirCodelists()
    {
        Map<String, String> devafl = read(adam("1-3", List.of(IG13, MD)),
                List.of(AdamDataStructureDetector.DEVICE_LEVEL_ANALYSIS_DATASET), "ADDL", "DEVAFL");
        assertResolved(devafl, "NY", "false", "N", "ADDL DEVAFL");
    }


    @Test
    void anUnboundCodelistLeavesOnlyItsReference()
    {
        // NY is SDTM CT: with only the ADaM CT bound its id stays raw and the six derived keys
        // stay absent — the F-corej-ct-02 SKIP signature (EGA-D7), as on the view path
        Map<String, String> aetrtem = read(adam("1-3", List.of(IG13), List.of(ADAMCT), List.of()),
                OCCDS, "ADAE", "AETRTEM");
        assertEquals("C66742", aetrtem.get("codelist"), aetrtem.toString());
        assertNull(aetrtem.get("codelist_extensible"));
        assertNull(aetrtem.get("codelist_coded_values"));
        Map<String, String> sex = read(adam("1-3", List.of(IG13), List.of(ADAMCT), List.of()), ADSL,
                "ADSL", "SEX");
        assertEquals("C66731", sex.get("codelist"), "the view path answers the same shape: " + sex);
        assertNull(sex.get("codelist_extensible"));
        assertNull(sex.get("codelist_coded_values"));
    }


    @Test
    void aDeviceDatasetReadsItsParentStructureThroughTheEngine()
    {
        MetadataProvider md = adam("1-3", List.of(IG13, MD));
        List<String> mdoccds = AdamDataStructureDetector
                .structureSet(AdamDataStructureDetector.MEDICAL_DEVICE_OCCDS);
        List<String> mdbds = AdamDataStructureDetector
                .structureSet(AdamDataStructureDetector.MEDICAL_DEVICE_BDS);
        assertEquals("Num", read(md, mdoccds, "ADDE", "ASTDT").get("simpleDatatype"),
                "MDOCCDS ASTDT typed from OCCDS");
        assertEquals("Num", read(md, mdbds, "ADDV", "AVAL").get("simpleDatatype"),
                "MDBDS AVAL typed from BDS");
        assertResolved(read(md, mdoccds, "ADDE", "ASTDTF"), "DATEFL", "false", "D",
                "MDOCCDS ASTDTF from the OCCDS literal");
        assertResolved(read(md, mdbds, "ADDV", "DTYPE"), "DTYPE", "true", "AVERAGE",
                "MDBDS DTYPE from BDS");
        assertEquals("Cond", read(md, mdbds, "ADDV", "USUBJID").get("core"),
                "USUBJID governed by the MD table");
    }
}
