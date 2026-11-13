package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.cumba.cdisc.library.api.model.ct.CtPackage;
import net.cumba.cdisc.library.api.model.sdtm.SdtmProduct;
import net.cumba.cdisc.metadata.store.CtPackageRef;
import net.cumba.corej.core.exec.MetadataProvider.PublishedVariable;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.study.CdiscLibraryMetadataLibrary;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import net.cumba.web.api.dev.MapResource;
import org.junit.jupiter.api.Test;

/**
 * {@link MetadataLibraryProvider} accessors and branches no other core test reaches (CJ-2 W6 lane
 * V: NC-SPI / NC-METHOD / NC-BRANCH rows), each asserted through the public read it serves.
 */
class MetadataLibraryProviderReachTest
{

    private static Map<String, Object> var(String name, String label, String ordinal, String role)
    {
        Map<String, Object> v = new LinkedHashMap<>();
        if (name != null)
        {
            v.put("name", name);
        }
        v.put("label", label);
        v.put("ordinal", ordinal);
        v.put("simpleDatatype", "Char");
        v.put("role", role);
        v.put("core", "Req");
        return v;
    }


    private static Map<String, Object> dataset(String name, List<Map<String, Object>> vars)
    {
        Map<String, Object> d = new LinkedHashMap<>();
        if (name != null)
        {
            d.put("name", name);
        }
        d.put("label", name + " label");
        d.put("datasetStructure", "One record per something");
        d.put("datasetVariables", vars);
        return d;
    }


    private static Map<String, Object> sdtmClass(String name, List<Map<String, Object>> classVars,
            List<Map<String, Object>> datasets)
    {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("name", name);
        c.put("classVariables", classVars);
        c.put("datasets", datasets);
        return c;
    }


    private static SdtmProduct product(List<Map<String, Object>> classes)
    {
        Map<String, Object> product = new LinkedHashMap<>();
        product.put("name", "SDTMIG");
        product.put("version", "3-4");
        product.put("classes", classes);
        return MapResource.of(product, SdtmProduct.class);
    }


    /** Events (AE) + Special Purpose (DM): STUDYID is published by both datasets. */
    private static SdtmProduct twoDomains()
    {
        Map<String, Object> events = sdtmClass("Events",
                List.of(var("STUDYID", "Study Identifier", "1", "Identifier")),
                List.of(dataset("AE", List.of(var("STUDYID", "Study Identifier", "1", "Identifier"),
                        var("AETERM", "Reported Term", "2", "Topic")))));
        Map<String, Object> specialPurpose = sdtmClass("Special Purpose", List.of(),
                List.of(dataset("DM",
                        List.of(var("STUDYID", "Study Identifier (DM)", "1", "Identifier"),
                                var("SUBJID", "Subject Identifier for the Study", "2", "Topic")))));
        return product(List.of(events, specialPurpose));
    }


    private static MetadataLibraryProvider provider(SdtmProduct aProduct)
    {
        IMetadataLibrary study = TestMetadataFixtures.lib("study").build();
        return ApiModelLibraries.provider(study, aProduct, "sdtmig", "3-4");
    }


    private static MetadataLibraryProvider degraded()
    {
        return MetadataLibraryProvider.degraded(TestMetadataFixtures.lib("study").build(),
                new IllegalStateException("library fetch failed"));
    }


    private static MetadataLibraryProvider productless()
    {
        return new MetadataLibraryProvider(TestMetadataFixtures.lib("study").build());
    }

    // ------------------------------------------------------------------
    // getStandardVariableNames / getStandardDatasetNames (EC-13 / EC-14)
    // ------------------------------------------------------------------


    @Test
    void standardVariableNames_areTheOrderPreservingUnionOverEveryIgDataset()
    {
        assertEquals(List.of("STUDYID", "AETERM", "SUBJID"),
                provider(twoDomains()).getStandardVariableNames());
    }


    @Test
    void standardVariableNames_skipANamelessIgVariable()
    {
        SdtmProduct p = product(List.of(sdtmClass("Events", List.of(),
                List.of(dataset("AE", List.of(var(null, "No name", "1", "Identifier"),
                        var("AETERM", "Reported Term", "2", "Topic")))))));
        assertEquals(List.of("AETERM"), provider(p).getStandardVariableNames());
    }


    @Test
    void standardNames_areNullWithoutAnIgProductOrWhenTheLibraryFailed()
    {
        assertNull(productless().getStandardVariableNames());
        assertNull(degraded().getStandardVariableNames());
        assertNull(productless().getStandardDatasetNames());
        assertNull(degraded().getStandardDatasetNames());
    }


    @Test
    void standardDatasetNames_skipANamelessIgDataset()
    {
        SdtmProduct p = product(List.of(sdtmClass("Events", List.of(),
                List.of(dataset(null, List.of(var("XXTERM", "Term", "1", "Topic"))),
                        dataset("AE", List.of(var("AETERM", "Reported Term", "1", "Topic")))))));
        assertEquals(List.of("AE"), provider(p).getStandardDatasetNames());
    }


    /**
     * Tier 2.5 of the class ladder ({@code DomainClassMap.classFor}) has no class for an empty
     * CDISC domain code: the ladder falls through to "no class" ({@code null}), never a class named
     * {@code ""}.
     */
    @Test
    void datasetClass_ofAnEmptyDomainCodeIsNull()
    {
        assertNull(provider(twoDomains()).getDatasetClass(null, ""));
    }


    /**
     * EC-14: the standard domain names are the IG's datasets united with the SDTM Model's own
     * top-level datasets, in that order, each once; a nameless Model dataset names no domain.
     */
    @Test
    void standardDatasetNames_uniteTheModelsDatasetsAndSkipANamelessOne()
    {
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("name", "SDTM");
        model.put("version", "2-0");
        model.put("classes", List.of());
        model.put("datasets", List.of(dataset("DM", List.of()), dataset(null, List.of()),
                dataset("TS", List.of())));
        MetadataLibraryProvider p = ApiModelLibraries.provider(
                TestMetadataFixtures.lib("study").build(), twoDomains(),
                MapResource.of(model, SdtmProduct.class), "sdtmig", "3-4");

        assertEquals(List.of("AE", "DM", "TS"), p.getStandardDatasetNames());
    }

    // ------------------------------------------------------------------
    // getPublishedVariablesByName (R11)
    // ------------------------------------------------------------------


    @Test
    void publishedVariablesByName_isOneEntryPerPublishingDomainInDomainOrder()
    {
        assertEquals(
                List.of(new PublishedVariable("Study Identifier", "Char"),
                        new PublishedVariable("Study Identifier (DM)", "Char")),
                provider(twoDomains()).getPublishedVariablesByName("STUDYID"));
        assertEquals(List.of(new PublishedVariable("Subject Identifier for the Study", "Char")),
                provider(twoDomains()).getPublishedVariablesByName("SUBJID"));
    }


    @Test
    void publishedVariablesByName_isEmptyForNoNameAnUnpublishedNameOrNoLibrary()
    {
        MetadataLibraryProvider p = provider(twoDomains());
        assertEquals(List.of(), p.getPublishedVariablesByName("ZZNOPE"));
        assertEquals(List.of(), p.getPublishedVariablesByName(""));
        assertEquals(List.of(), p.getPublishedVariablesByName(null));
        assertEquals(List.of(), productless().getPublishedVariablesByName("STUDYID"));
        assertEquals(List.of(), degraded().getPublishedVariablesByName("STUDYID"));
        SdtmProduct noDatasets = product(List.of(sdtmClass("Events",
                List.of(var("STUDYID", "Study Identifier", "1", "Identifier")), List.of())));
        assertEquals(List.of(), provider(noDatasets).getPublishedVariablesByName("STUDYID"));
    }

    // ------------------------------------------------------------------
    // getStandardModelVariablesDetailed — the degraded / product-less signal
    // ------------------------------------------------------------------


    @Test
    void standardModelVariablesDetailed_isNullWhenTheLibraryFailedOrHasNoProduct()
    {
        IDataTable ae = MockTable.of().col("DOMAIN", "AE").name("AE").build();
        assertNull(degraded().getStandardModelVariablesDetailed(ae, aName -> null));
        assertNull(productless().getStandardModelVariablesDetailed(ae, aName -> null));
    }

    // ------------------------------------------------------------------
    // SQAP-- supplemental qualifiers: the ASSOCIATED PERSONS merge (Fix #61)
    // ------------------------------------------------------------------

    private static final List<String> RELATIONSHIP_FALLBACK = List.of("STUDYID", "RDOMAIN",
            "USUBJID", "POOLID", "SPDEVID", "IDVAR", "IDVARVAL", "QNAM", "QLABEL", "QVAL", "QORIG",
            "QEVAL");

    private static SdtmProduct withAssociatedPersons(List<Map<String, Object>> apVars)
    {
        Map<String, Object> events = sdtmClass("Events", List.of(),
                List.of(dataset("AE", List.of(var("AETERM", "Reported Term", "1", "Topic")))));
        return product(List.of(events, sdtmClass("Associated Persons", apVars, List.of())));
    }


    /**
     * The supplement gains the class's APID alone, after USUBJID — the SUPPQUAL structure of SDTM
     * Model 1.4–2.1 ({@code STUDYID, RDOMAIN, USUBJID, APID, POOLID, …}) and SDTMIG-AP 1.0's
     * {@code sqapae} example. RSUBJID is no SUPPQUAL variable (STORE-AP2).
     */
    @Test
    void sqapSupplemental_gainsTheAssociatedPersonsApidAfterUsubjid()
    {
        MetadataLibraryProvider p = provider(withAssociatedPersons(
                List.of(var("USUBJID", "AP Unique Subject Identifier", "0", "Identifier"),
                        var("APID", "Associated Persons Identifier", "3", "Identifier"),
                        var("RSUBJID", "Related Subject or Pool Identifier", "4", "Identifier"))));

        List<String> expected = new ArrayList<>(RELATIONSHIP_FALLBACK);
        expected.add(expected.indexOf("USUBJID") + 1, "APID");
        assertEquals(expected, p.getColumnOrder("SQAPAE"));
        // a plain supplemental takes no AP identifiers
        assertEquals(RELATIONSHIP_FALLBACK, p.getColumnOrder("SUPPAE"));
    }


    @Test
    void sqapSupplemental_withoutAnApClassOrApIdentifiersIsTheSuppqualListAlone()
    {
        SdtmProduct noApClass = product(List.of(sdtmClass("Events", List.of(),
                List.of(dataset("AE", List.of(var("AETERM", "Reported Term", "1", "Topic")))))));
        assertEquals(RELATIONSHIP_FALLBACK, provider(noApClass).getColumnOrder("SQAPAE"));

        SdtmProduct onlyUsubjid = withAssociatedPersons(
                List.of(var("USUBJID", "AP Unique Subject Identifier", "0", "Identifier")));
        assertEquals(RELATIONSHIP_FALLBACK, provider(onlyUsubjid).getColumnOrder("SQAPAE"));
    }


    /**
     * An AP-- dataset of a non-detectable domain (DM, Special Purpose) answers the IG dataset's
     * variables plus the ASSOCIATED PERSONS identifiers, without USUBJID (SDTMIG-AP 1.0 §2.1: only
     * applicable to study subjects); the plain domain takes none of them and keeps USUBJID.
     */
    @Test
    void apOfANonDetectableDomain_addsTheApIdentifiersExceptUsubjid()
    {
        Map<String, Object> specialPurpose = sdtmClass("Special Purpose", List.of(),
                List.of(dataset("DM",
                        List.of(var("STUDYID", "Study Identifier", "1", "Identifier"),
                                var("USUBJID", "Unique Subject Identifier", "2", "Identifier"),
                                var("SUBJID", "Subject Identifier for the Study", "3", "Topic")))));
        Map<String, Object> ap = sdtmClass("Associated Persons",
                List.of(var("USUBJID", "AP Unique Subject Identifier", "0", "Identifier"),
                        var("APID", "Associated Persons Identifier", "4", "Identifier")),
                List.of());
        MetadataLibraryProvider p = provider(product(List.of(specialPurpose, ap)));

        // APID after DOMAIN (SDTMIG-AP 1.0 §2.1.1, SAP-F11) — with no DOMAIN here, after STUDYID
        assertEquals(List.of("STUDYID", "APID", "SUBJID"), p.getColumnOrder("APDM"));
        assertEquals(Map.of(), p.getVariableMetadata("APDM", "USUBJID"));
        assertEquals("Unique Subject Identifier",
                p.getVariableMetadata("DM", "USUBJID").get("label"));
        assertEquals(List.of("STUDYID", "USUBJID", "SUBJID"), p.getColumnOrder("DM"));
    }

    // ------------------------------------------------------------------
    // getModelVariables — the class's Model variable rows (Fix #3)
    // ------------------------------------------------------------------


    @Test
    void modelVariables_areTheOwningClassVariableRowsInOrdinalOrder()
    {
        Map<String, Object> events = sdtmClass("Events",
                List.of(var("--TERM", "Reported Term", "2", "Topic"),
                        var("STUDYID", "Study Identifier", "1", "Identifier")),
                List.of(dataset("AE", List.of(var("AETERM", "Reported Term", "1", "Topic")))));
        Map<String, Object> specialPurpose = sdtmClass("Special Purpose", List.of(),
                List.of(dataset("DM", List.of(var("SUBJID", "Subject Identifier", "1", "Topic")))));
        SdtmProduct p = product(List.of(events, specialPurpose));
        CdiscLibraryMetadataLibrary lib = ApiModelLibraries.fromSdtm("sdtmig", "3-4", p,
                CtPackageRef.anonymous(
                        MapResource.of(Map.of("codelists", List.of()), CtPackage.class)));
        MetadataLibraryProvider provider = ApiModelLibraries.provider(lib, p, "sdtmig", "3-4");

        assertEquals(
                List.of(Map.of("name", "STUDYID", "label", "Study Identifier", "simpleDatatype",
                        "Char", "core", "Req", "role", "Identifier", "ordinal", "0"),
                        Map.of("name", "--TERM", "label", "Reported Term", "simpleDatatype", "Char",
                                "core", "Req", "role", "Topic", "ordinal", "1")),
                provider.getModelVariables("AE"));
        // a class without class variables publishes no model rows; an unknown table has none
        assertEquals(List.of(), provider.getModelVariables("DM"));
        assertEquals(List.of(), provider.getModelVariables("ZZ"));
    }
}
