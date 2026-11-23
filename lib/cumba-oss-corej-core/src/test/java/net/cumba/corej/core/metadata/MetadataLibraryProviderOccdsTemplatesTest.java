package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.cumba.cdisc.metadata.store.MetadataStore;
import net.cumba.cdisc.metadata.store.RealCorpusLocator;
import net.cumba.cdisc.metadata.store.standards.AdamDataStructureDetector;
import net.cumba.cdisc.metadata.store.standards.AdamSubclassDetector;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.metadata.store.RealCorpusStores;
import net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-engine-gap-occds-domain-templates} (EG-CG-AR8-4) E1–E7 — the structure-keyed Library
 * read of an ADaM OCCDS dataset expands the {@code --} templates ADaMIG-OCCDS 1.0 / 1.1 and the TIG
 * publish to the dataset's source domains, derived from its occurrence columns
 * ({@code AdamSourceDomain.domainClassesOf}, never the dataset name — OT-D1). Before, the read
 * passed no domain, so {@code AESEV}, {@code AESER}, {@code AEACN} at ADaMIG 1.3 (OCCDS 1.1) and
 * {@code AETERM} at 1.1 (OCCDS 1.0) resolved to nothing and every {@code var_*("LIBRARY")} reader
 * of them was inert.
 *
 * <p>
 * Our metadata store seeded from the real corpus's standards pickle and two CT packages (the
 * {@code AdamStoredCodelistRealStoreTest} shape); skipped, with the named reason, only where the
 * corpus is absent everywhere.
 * </p>
 */
class MetadataLibraryProviderOccdsTemplatesTest
{

    private static final String ADAMCT = "adamct-2025-09-26";

    private static final String SDTMCT = "sdtmct-2025-09-26";

    private static final String IG13 = "standards/adam/adamig-1-3";

    private static final String IG11 = "standards/adam/adamig-1-1";

    private static final String MD = "standards/adam/adam-md-1-0";

    private static final String TIG_ADAM = "standards/tig/1-0/adam";

    private static final List<String> OCCDS = List.of(AdamDataStructureDetector.OCCDS);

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


    private static MetadataProvider adam(String aVersion, List<String> aProducts)
    {
        return Objects.requireNonNull(factory)
                .forAdam("adamig", aVersion, aProducts, List.of(ADAMCT), List.of(SDTMCT))
                .orElseThrow();
    }


    private static IDataTable table(String aName, String... aColumns)
    {
        MockTable b = MockTable.of();
        for (String column : aColumns)
        {
            b.col(column, "x");
        }
        return b.name(aName).build();
    }


    private static Map<String, String> read(MetadataProvider aProvider, @Nullable IDataTable aTable,
            List<String> aStructures, List<String> aSubclasses, String aVariable)
    {
        String name = aTable == null ? "ADAE" : aTable.getMetaData().getName();
        return aProvider.getVariableMetadata(aTable, aStructures, aSubclasses, name, aVariable);
    }


    private static Map<String, String> read(MetadataProvider aProvider, IDataTable aTable,
            String aVariable)
    {
        return read(aProvider, aTable, OCCDS, List.of(), aVariable);
    }


    private static List<String> values(Map<String, String> aRead)
    {
        String encoded = aRead.get("codelist_coded_values");
        return encoded == null ? List.of() : DefineMetadataListCodec.decode(encoded);
    }


    private static void assertTemplate(Map<String, String> aRead, String aTemplate,
            String aCodelist, String aWhat)
    {
        assertEquals(aTemplate, aRead.get("name"), aWhat + ": " + aRead);
        assertEquals("Char", aRead.get("simpleDatatype"), aWhat);
        assertEquals(aCodelist, aRead.get("codelist"), aWhat);
        assertFalse(aRead.containsKey("label"), aWhat + ": OT-D13 no generic label");
        assertFalse(aRead.containsKey("label_template"), aWhat + ": OT-D13 no label template");
        assertFalse(aRead.containsKey("description"), aWhat + ": no generic description");
    }


    /**
     * E1 — ADaMIG 1.3 (OCCDS 1.1 inferred, D10): an {@code ADAE} whose {@code AETERM} /
     * {@code AESEQ} name the AE domain reads {@code AESEV}, {@code AESER}, {@code AEACN} from the
     * {@code --} templates with their codelists; {@code --SEV} binds {@code [AESEV, SEVRS]}, and
     * SEVRS is extensible, so the field reads extensible (G-515 MC-D3; CL-P5859 M-2: an
     * off-codelist {@code AESEV} is {@code PMDA-CT2002}'s Warning at 1.3).
     */
    @Test
    void e1_theOccds11TemplatesResolveForAnAeDataset()
    {
        MetadataProvider p13 = adam("1-3", List.of(IG13));
        IDataTable adae = table("ADAE", "STUDYID", "USUBJID", "AESEQ", "AETERM", "AESEV", "AESER",
                "AEACN");
        Map<String, String> sev = read(p13, adae, "AESEV");
        assertTemplate(sev, "--SEV", "AESEV", "1.3 AESEV");
        assertEquals("true", sev.get("codelist_extensible"), "the [AESEV, SEVRS] field");
        assertTrue(values(sev).containsAll(List.of("MILD", "MODERATE", "SEVERE")), sev.toString());
        // L9 (LOW-2): a SEVRS-only term is a term of the field (the union, MC-D1) — MINOR, MAJOR,
        // MINIMAL and U are SEVRS's, not AESEV's (adamct / sdtmct 2025-09-26)
        assertTrue(values(sev).containsAll(List.of("MINOR", "MAJOR", "MINIMAL")), sev.toString());
        assertTemplate(read(p13, adae, "AESER"), "--SER", "NY", "1.3 AESER");
        assertTemplate(read(p13, adae, "AEACN"), "--ACN", "ACN", "1.3 AEACN");
        assertEquals(Map.of(), read(p13, null, OCCDS, List.of(), "AESEV"),
                "no dataset in hand, no domain: the read answers as before");
        // the AE subclass tier governs its base (L6 through the engine): --SER is Req there
        assertEquals("Req",
                read(p13, adae, OCCDS, List.of(AdamSubclassDetector.ADVERSE_EVENT), "AESER")
                        .get("core"));
        assertEquals("Perm", read(p13, adae, "AESER").get("core"), "the OCCDS base row");
    }


    /**
     * E2 — ADaMIG 1.1 (OCCDS 1.0): the literals {@code AESEV}, {@code AESER}, {@code AEACN} answer
     * exactly as the read without domains does (OT-D3: a literal keeps winning).
     */
    @Test
    void e2_theOccds10LiteralsAreUnchanged()
    {
        MetadataProvider p11 = adam("1-1", List.of(IG11));
        IDataTable adae = table("ADAE", "STUDYID", "USUBJID", "AESEQ", "AETERM", "AESEV", "AESER",
                "AEACN");
        for (String literal : List.of("AESEV", "AESER", "AEACN"))
        {
            Map<String, String> withDomains = read(p11, adae, literal);
            assertEquals(literal, withDomains.get("name"), literal);
            assertEquals(read(p11, null, OCCDS, List.of(), literal), withDomains, literal);
        }
    }


    /**
     * E2b — ADaMIG 1.1: OCCDS 1.0 publishes {@code --TERM} (Req, no codelist), so {@code AETERM}
     * now reads its type and core — no label (MED-1: the type / core readers move at 1.1 too).
     */
    @Test
    void e2b_anOccds10TemplateResolvesWithTypeAndCore()
    {
        MetadataProvider p11 = adam("1-1", List.of(IG11));
        Map<String, String> term = read(p11, table("ADAE", "USUBJID", "AESEQ", "AETERM"), "AETERM");
        assertEquals("--TERM", term.get("name"), term.toString());
        assertEquals("Char", term.get("simpleDatatype"));
        assertEquals("Req", term.get("core"));
        assertFalse(term.containsKey("label"));
        assertFalse(term.containsKey("codelist"), "no codelist at OCCDS 1.0");
    }


    /** E3 — the dataset name is not read (OT-D1): {@code ADXY} with {@code AETERM} is AE's. */
    @Test
    void e3_theDatasetNameIsNotRead()
    {
        MetadataProvider p13 = adam("1-3", List.of(IG13));
        assertTemplate(read(p13, table("ADXY", "USUBJID", "AETERM", "AESEV"), "AESEV"), "--SEV",
                "AESEV", "ADXY AESEV");
        assertEquals(Map.of(), read(p13, table("ADAE", "USUBJID", "XXTERM", "AESEV"), "AESEV"),
                "an ADAE whose occurrence columns name XX: AESEV is no XX variable");
    }


    /** E4 — no occurrence column, no domain (OT-D5, control). */
    @Test
    void e4_noOccurrenceColumnNoDomain()
    {
        MetadataProvider p13 = adam("1-3", List.of(IG13));
        assertEquals(Map.of(),
                read(p13, table("ADAE", "STUDYID", "USUBJID", "AESEV", "ASTDT"), "AESEV"));
    }


    /**
     * E5 — OT-D6: an Interventions {@code ADCM} ({@code CMSEQ}, {@code CMTRT}) is not asked for
     * {@code --TERM}, so the read of a {@code CMTERM} it does not carry resolves nothing (the name
     * a core-variable walk would not demand either); its own CM qualifiers ({@code --DOSE})
     * resolve. ⚠ Measured at P59 P1 (the plan's §3 row assumed otherwise): a dataset that CARRIES
     * both {@code CMTRT} and {@code CMTERM} has both topic columns as evidence, so its CM domain
     * has no class and both templates apply — BD8 (a)'s rule, the walks' answer for that case too
     * (the read and the walks agree, {@code PLAN-occds-source-domain-reader-agreement}).
     */
    @Test
    void e5_theTopicTemplateFollowsTheObservationClass()
    {
        MetadataProvider p13 = adam("1-3", List.of(IG13));
        IDataTable adcm = table("ADCM", "USUBJID", "CMSEQ", "CMTRT", "CMDOSE");
        assertEquals(Map.of(), read(p13, adcm, "CMTERM"));
        Map<String, String> dose = read(p13, adcm, "CMDOSE");
        assertEquals("--DOSE", dose.get("name"), dose.toString());
        assertEquals("--TERM",
                read(p13, table("ADCM", "USUBJID", "CMSEQ", "CMTERM"), "CMTERM").get("name"),
                "a CMSEQ-only CM has no class: both topic templates apply (BD8 (a))");
        assertEquals("--TERM",
                read(p13, table("ADCM", "USUBJID", "CMTRT", "CMTERM"), "CMTERM").get("name"),
                "both topic columns carried: no class, both apply (BD8 (a))");
    }


    /**
     * E6 — ADaMIG-MD: an MDOCCDS dataset of device events ({@code DETERM}, {@code DESEQ}) reads
     * {@code DEOCCUR} from OCCDS 1.1's {@code --OCCUR} through the MD product's parent layering
     * (the IM-P52 case).
     */
    @Test
    void e6_anMdoccdsDeviceEventReadsTheOccurTemplate()
    {
        MetadataProvider md = adam("1-3", List.of(IG13, MD));
        List<String> mdoccds = AdamDataStructureDetector
                .structureSet(AdamDataStructureDetector.MEDICAL_DEVICE_OCCDS);
        IDataTable adde = table("ADDE", "USUBJID", "SPDEVID", "DESEQ", "DETERM", "DEOCCUR");
        Map<String, String> occur = read(md, adde, mdoccds, List.of(), "DEOCCUR");
        assertTemplate(occur, "--OCCUR", "NY", "MDOCCDS DEOCCUR");
    }


    /** E7 — the TIG's OCCDS leg publishes {@code --} names too (MED-1). */
    @Test
    void e7_theTigOccdsLegResolvesATemplate()
    {
        MetadataProvider tig = Objects.requireNonNull(factory)
                .forAdam("tig", "1-0/adam", List.of(TIG_ADAM), List.of(ADAMCT), List.of(SDTMCT))
                .orElseThrow();
        Map<String, String> sev = read(tig, table("ADAE", "USUBJID", "AESEQ", "AETERM", "AESEV"),
                "AESEV");
        assertEquals("--SEV", sev.get("name"), sev.toString());
        assertFalse(sev.containsKey("label"));
    }
}
