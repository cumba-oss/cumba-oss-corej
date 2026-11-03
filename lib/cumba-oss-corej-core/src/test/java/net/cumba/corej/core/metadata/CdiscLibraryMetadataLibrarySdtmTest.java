package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.cumba.cdisc.library.api.model.ct.CtPackage;
import net.cumba.cdisc.library.api.model.sdtm.SdtmProduct;
import net.cumba.cdisc.metadata.store.CtPackageRef;
import net.cumba.datatable.study.CdiscLibraryMetadataLibrary;
import net.cumba.web.api.dev.MapResource;
import org.junit.jupiter.api.Test;

class CdiscLibraryMetadataLibrarySdtmTest
{

    // ------------------------------------------------------------------
    // Test fixture builders — mimic what the CDISC Library JSON API returns
    // ------------------------------------------------------------------

    private static Map<String, Object> mkVariable(String name, String label, String ordinal,
            String dtype, String core, String role, String codelistConceptId)
    {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("name", name);
        v.put("label", label);
        v.put("ordinal", ordinal);
        v.put("simpleDatatype", dtype);
        v.put("core", core);
        v.put("role", role);
        if (codelistConceptId != null)
        {
            Map<String, Object> links = new LinkedHashMap<>();
            Map<String, Object> codelist = new LinkedHashMap<>();
            codelist.put("href", "/mdr/ct/packages/sdtmct-test/codelists/" + codelistConceptId);
            codelist.put("title", codelistConceptId);
            links.put("codelist", codelist);
            v.put("_links", links);
        }
        return v;
    }


    private static Map<String, Object> mkDataset(String name, String label, String structure,
            List<Map<String, Object>> variables)
    {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("name", name);
        d.put("label", label);
        d.put("datasetStructure", structure);
        d.put("datasetVariables", variables);
        return d;
    }


    private static Map<String, Object> mkClass(String name, String label,
            List<Map<String, Object>> classVariables, List<Map<String, Object>> datasets)
    {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("name", name);
        c.put("label", label);
        c.put("classVariables", classVariables);
        c.put("datasets", datasets);
        return c;
    }


    private static SdtmProduct mkProduct(String name, String version,
            List<Map<String, Object>> classes)
    {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", name);
        p.put("version", version);
        p.put("classes", classes);
        return MapResource.of(p, SdtmProduct.class);
    }


    private static Map<String, Object> mkTerm(String submissionValue, String preferredTerm)
    {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("submissionValue", submissionValue);
        t.put("preferredTerm", preferredTerm);
        return t;
    }


    private static Map<String, Object> mkTerm(String submissionValue, String preferredTerm,
            String conceptId)
    {
        Map<String, Object> t = mkTerm(submissionValue, preferredTerm);
        t.put("conceptId", conceptId);
        return t;
    }


    private static Map<String, Object> mkCodelist(String conceptId, String submissionValue,
            boolean extensible, List<Map<String, Object>> terms)
    {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("conceptId", conceptId);
        c.put("submissionValue", submissionValue);
        c.put("extensible", extensible);
        c.put("terms", terms);
        return c;
    }


    /**
     * Builds a CT package as the CDISC Library actually serialises it: {@code name} is the display
     * <em>label</em> ({@code "SDTM CT 2024-03-29"}), never the package id. The id is supplied
     * separately via {@link CtPackageRef}, mirroring how the runtime learns it (from the request).
     */
    private static CtPackageRef mkCtPackage(String id, String label,
            List<Map<String, Object>> codelists)
    {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", label);
        p.put("codelists", codelists);
        return new CtPackageRef(id, MapResource.of(p, CtPackage.class));
    }

    // ------------------------------------------------------------------
    // Fixture — a minimal SDTMIG 3-4 with Events class and AE dataset
    // ------------------------------------------------------------------


    private static SdtmProduct sdtmFixture()
    {
        List<Map<String, Object>> classVars = new ArrayList<>();
        classVars.add(
                mkVariable("STUDYID", "Study Identifier", "1", "Char", "Req", "Identifier", null));
        classVars.add(mkVariable("DOMAIN", "Domain Abbreviation", "2", "Char", "Req", "Identifier",
                null));
        classVars.add(mkVariable("USUBJID", "Unique Subject Identifier", "3", "Char", "Req",
                "Identifier", null));

        List<Map<String, Object>> aeVars = new ArrayList<>();
        aeVars.add(
                mkVariable("STUDYID", "Study Identifier", "1", "Char", "Req", "Identifier", null));
        aeVars.add(mkVariable("DOMAIN", "Domain Abbreviation", "2", "Char", "Req", "Identifier",
                null));
        aeVars.add(mkVariable("USUBJID", "Unique Subject Identifier", "3", "Char", "Req",
                "Identifier", null));
        aeVars.add(mkVariable("AESEQ", "Sequence Number", "4", "Num", "Req", "Identifier", null));
        aeVars.add(mkVariable("AETERM", "Reported Term for the Adverse Event", "5", "Char", "Req",
                "Topic", null));
        aeVars.add(mkVariable("AESEV", "Severity/Intensity", "6", "Char", "Perm",
                "Record Qualifier", "C66769"));

        Map<String, Object> aeDataset = mkDataset("AE", "Adverse Events",
                "One record per adverse event per subject", aeVars);

        Map<String, Object> dmVars = mkDataset("DM", "Demographics", "One record per subject",
                new ArrayList<>(classVars));

        Map<String, Object> eventsClass = mkClass("Events", "Events", classVars,
                List.of(aeDataset));
        Map<String, Object> specialPurposeClass = mkClass("Special-Purpose", "Special Purpose",
                List.of(), List.of(dmVars));

        return mkProduct("SDTMIG", "3-4", List.of(eventsClass, specialPurposeClass));
    }


    private static CtPackageRef sdtmCtFixture()
    {
        List<Map<String, Object>> severityTerms = List.of(mkTerm("MILD", "Mild"),
                mkTerm("MODERATE", "Moderate"), mkTerm("SEVERE", "Severe"));
        Map<String, Object> severity = mkCodelist("C66769", "AESEV", false, severityTerms);

        List<Map<String, Object>> nyTerms = List.of(mkTerm("N", "No"), mkTerm("Y", "Yes"));
        Map<String, Object> ny = mkCodelist("C66742", "NY", false, nyTerms);

        return mkCtPackage("sdtmct-2024-03-29", "SDTM CT 2024-03-29", List.of(severity, ny));
    }

    // ------------------------------------------------------------------
    // Tests
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    // Integration: feed the result through MetadataLibraryProvider
    // ------------------------------------------------------------------


    @Test
    void integratesWithMetadataLibraryProvider()
    {
        CdiscLibraryMetadataLibrary lib = ApiModelLibraries.fromSdtm("sdtmig", "3-4", sdtmFixture(),
                sdtmCtFixture());
        MetadataLibraryProvider provider = new MetadataLibraryProvider(lib);

        assertEquals("sdtmig", provider.getStandard());
        assertEquals("3-4", provider.getVersion());

        // Required variables for AE
        List<String> required = provider.getRequiredVariables("AE");
        assertTrue(required.contains("STUDYID"));
        assertTrue(required.contains("USUBJID"));
        assertTrue(required.contains("AESEQ"));
        assertTrue(required.contains("AETERM"));
        assertFalse(required.contains("AESEV"));

        // Codelist lookup by name
        assertEquals(List.of("MILD", "MODERATE", "SEVERE"), provider.getCodelistTerms("AESEV"));
        // Codelist lookup by concept id
        assertEquals(List.of("MILD", "MODERATE", "SEVERE"), provider.getCodelistTerms("C66769"));

        // Not custom
        assertFalse(provider.isDomainCustom("AE"));

        // Codelist extensibility
        assertEquals(java.util.Optional.of(Boolean.FALSE), provider.isCodelistExtensible("AESEV"));
        // Unknown codelist is absent (F-corej-ct-02) — never a defaulted true
        assertEquals(java.util.Optional.empty(), provider.isCodelistExtensible("UNKNOWN"));

        // Dataset-level metadata
        Map<String, String> dsMeta = provider.getDatasetMetadata("AE");
        assertEquals("AE", dsMeta.get("name"));
        assertEquals("Adverse Events", dsMeta.get("label"));
        assertEquals("Events", dsMeta.get("className"));
        assertNotNull(dsMeta.get("datasetStructure"));
    }


    /**
     * The codelist accessors backing the {@code Value Check against Library Metadata} rule type
     * (NRI-008): {@code codelist_coded_values} (term submission values),
     * {@code codelist_coded_codes} (term concept ids — the ADaM code accessor), and
     * {@code codelist_extensible}. AESEV is bound to the non-extensible codelist C66769; a
     * non-codelist variable carries none of the keys.
     */
    @Test
    void codelistAccessorsArePopulatedForBoundVariable()
    {
        List<Map<String, Object>> terms = List.of(mkTerm("MILD", "Mild", "C100001"),
                mkTerm("MODERATE", "Moderate", "C100002"), mkTerm("SEVERE", "Severe", "C100003"));
        CtPackageRef ct = mkCtPackage("sdtmct-2024-03-29", "SDTM CT 2024-03-29",
                List.of(mkCodelist("C66769", "AESEV", false, terms)));
        CdiscLibraryMetadataLibrary lib = ApiModelLibraries.fromSdtm("sdtmig", "3-4", sdtmFixture(),
                ct);
        MetadataLibraryProvider provider = new MetadataLibraryProvider(lib);

        Map<String, String> aesev = provider.getVariableMetadata("AE", "AESEV");
        assertEquals(DefineMetadataListCodec.encode(List.of("MILD", "MODERATE", "SEVERE")),
                aesev.get("codelist_coded_values"));
        assertEquals(DefineMetadataListCodec.encode(List.of("C100001", "C100002", "C100003")),
                aesev.get("codelist_coded_codes"));
        assertEquals("false", aesev.get("codelist_extensible"));

        // A variable with no library codelist carries none of the accessor keys (rule no-fires).
        Map<String, String> aeterm = provider.getVariableMetadata("AE", "AETERM");
        assertFalse(aeterm.containsKey("codelist_coded_values"));
        assertFalse(aeterm.containsKey("codelist_coded_codes"));
        assertFalse(aeterm.containsKey("codelist_extensible"));
    }

}
