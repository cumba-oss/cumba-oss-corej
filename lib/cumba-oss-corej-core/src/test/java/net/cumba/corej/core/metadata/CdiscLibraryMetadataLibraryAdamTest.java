package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.cumba.cdisc.library.api.model.adam.AdamProduct;
import net.cumba.cdisc.library.api.model.ct.CtPackage;
import net.cumba.cdisc.metadata.store.CtPackageRef;
import net.cumba.datatable.study.CdiscLibraryMetadataLibrary;
import net.cumba.web.api.dev.MapResource;
import org.junit.jupiter.api.Test;

class CdiscLibraryMetadataLibraryAdamTest
{

    // ------------------------------------------------------------------
    // Fixture builders
    // ------------------------------------------------------------------

    private static Map<String, Object> mkVariable(String name, String label, String ordinal,
            String dtype, String core, String codelistConceptId)
    {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("name", name);
        v.put("label", label);
        v.put("ordinal", ordinal);
        v.put("simpleDatatype", dtype);
        v.put("core", core);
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


    private static Map<String, Object> mkVariableSet(String name, String label,
            List<Map<String, Object>> variables)
    {
        Map<String, Object> vs = new LinkedHashMap<>();
        vs.put("name", name);
        vs.put("label", label);
        vs.put("analysisVariables", variables);
        return vs;
    }


    private static Map<String, Object> mkDataStructure(String name, String label, String className,
            List<Map<String, Object>> variableSets)
    {
        Map<String, Object> ds = new LinkedHashMap<>();
        ds.put("name", name);
        ds.put("label", label);
        ds.put("class", className);
        ds.put("analysisVariableSets", variableSets);
        return ds;
    }


    private static AdamProduct mkProduct(String name, String version,
            List<Map<String, Object>> dataStructures)
    {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", name);
        p.put("version", version);
        p.put("dataStructures", dataStructures);
        return MapResource.of(p, AdamProduct.class);
    }


    private static Map<String, Object> mkTerm(String submissionValue, String preferredTerm)
    {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("submissionValue", submissionValue);
        t.put("preferredTerm", preferredTerm);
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
     * Builds a CT package as the CDISC Library serialises it: {@code name} is the display
     * <em>label</em>, never the package id. The id travels separately via {@link CtPackageRef}.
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
    // Fixtures — ADSL with a couple of variable sets, referencing SEX
    // (which is defined in SDTM CT, not ADaM CT)
    // ------------------------------------------------------------------


    private static AdamProduct adamFixture()
    {
        List<Map<String, Object>> idVars = new ArrayList<>();
        idVars.add(mkVariable("STUDYID", "Study Identifier", "1", "Char", "Req", null));
        idVars.add(mkVariable("USUBJID", "Unique Subject Identifier", "2", "Char", "Req", null));
        idVars.add(
                mkVariable("SUBJID", "Subject Identifier for the Study", "3", "Char", "Req", null));

        List<Map<String, Object>> demoVars = new ArrayList<>();
        demoVars.add(mkVariable("AGE", "Age", "10", "Num", "Perm", null));
        // SEX references the SDTM CT codelist C66731
        demoVars.add(mkVariable("SEX", "Sex", "11", "Char", "Req", "C66731"));
        demoVars.add(mkVariable("RACE", "Race", "12", "Char", "Perm", null));

        Map<String, Object> idSet = mkVariableSet("Identifiers", "Identifiers", idVars);
        Map<String, Object> demoSet = mkVariableSet("Demographics", "Demographics", demoVars);

        Map<String, Object> adsl = mkDataStructure("ADSL", "Subject Level Analysis Dataset",
                "SUBJECT LEVEL ANALYSIS DATASET", List.of(idSet, demoSet));

        return mkProduct("ADaMIG", "1-3", List.of(adsl));
    }


    private static CtPackageRef adamCtFixture()
    {
        // ADaM-specific codelists — e.g. ANLzzFL parameter categories
        List<Map<String, Object>> paramTerms = List.of(mkTerm("Y", "Yes"), mkTerm("N", "No"));
        Map<String, Object> yn = mkCodelist("C99999", "YN", false, paramTerms);
        return mkCtPackage("adamct-2024-03-29", "ADaM CT 2024-03-29", List.of(yn));
    }


    private static CtPackageRef sdtmCtFixture()
    {
        // SDTM CT contains SEX, referenced by ADSL.SEX
        List<Map<String, Object>> sexTerms = List.of(mkTerm("M", "Male"), mkTerm("F", "Female"),
                mkTerm("U", "Unknown"));
        Map<String, Object> sex = mkCodelist("C66731", "SEX", false, sexTerms);
        return mkCtPackage("sdtmct-2024-03-29", "SDTM CT 2024-03-29", List.of(sex));
    }

    // ------------------------------------------------------------------
    // Tests
    // ------------------------------------------------------------------


    @Test
    void integratesWithMetadataLibraryProvider()
    {
        CdiscLibraryMetadataLibrary lib = ApiModelLibraries.fromAdam("adamig", "1-3", adamFixture(),
                adamCtFixture(), sdtmCtFixture());
        MetadataLibraryProvider provider = new MetadataLibraryProvider(lib);

        assertEquals("adamig", provider.getStandard());
        assertEquals("1-3", provider.getVersion());

        List<String> required = provider.getRequiredVariables("ADSL");
        assertTrue(required.contains("STUDYID"));
        assertTrue(required.contains("USUBJID"));
        assertTrue(required.contains("SEX"));
        assertFalse(required.contains("AGE"));

        // Codelist lookup via SDTM CT fallback
        assertEquals(List.of("M", "F", "U"), provider.getCodelistTerms("SEX"));
        // Also via concept id
        assertEquals(List.of("M", "F", "U"), provider.getCodelistTerms("C66731"));

        // SEX column metadata round-trip
        Map<String, String> sexMeta = provider.getVariableMetadata("ADSL", "SEX");
        assertEquals("SEX", sexMeta.get("codelist"));
        assertEquals("Char", sexMeta.get("simpleDatatype"));
        assertEquals("Req", sexMeta.get("core"));
        assertNotNull(sexMeta.get("ordinal"));

        assertFalse(provider.isDomainCustom("ADSL"));
    }

}
