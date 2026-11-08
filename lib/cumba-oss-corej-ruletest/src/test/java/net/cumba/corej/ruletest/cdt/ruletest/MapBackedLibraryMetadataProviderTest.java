package net.cumba.corej.ruletest.cdt.ruletest;

import static net.cumba.corej.ruletest.cdt.ruletest.MapBackedLibraryMetadataProvider.var;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.MetadataProvider.PublishedVariable;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.ruletest.cdt.CdtLoader;
import net.cumba.datatable.metadata.ICodeList;
import net.cumba.datatable.metadata.ICodelistEntry;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Covers {@link MapBackedLibraryMetadataProvider} and its fluent
 * {@link MapBackedLibraryMetadataProvider.Builder}. Verifies the empty defaults of every
 * {@link MetadataProvider} method, case-folding of domain/codelist keys, round-trip through the
 * introspection getters, and the static {@code var(…)} helpers.
 */
class MapBackedLibraryMetadataProviderTest
{

    @Nested
    class EmptyDefaults
    {

        @Test
        void empty_returnsBlankProvider()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.empty();

            assertEquals("test", p.getStandard());
            assertEquals("1", p.getVersion());
            assertTrue(p.isEmpty());
        }


        @Test
        void allListGetters_returnEmptyListForUnknownDomain()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.empty();

            assertEquals(List.of(), p.getRequiredVariables("AE"));
            assertEquals(List.of(), p.getExpectedVariables("AE"));
            assertEquals(List.of(), p.getColumnOrder("AE"));
            assertEquals(List.of(), p.getCodelistTerms("C66731"));
            assertEquals(List.of(), p.getDomainVariables("AE"));
            assertEquals(List.of(), p.getModelVariables("AE"));
            assertEquals(List.of(), p.getPublishedCtPackages());
        }


        @Test
        void allMapGetters_returnEmptyMapForUnknownDomain()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.empty();

            assertEquals(Map.of(), p.getVariableMetadata("AE", "AEOCCUR"));
            assertEquals(Map.of(), p.getDatasetMetadata("AE"));
        }


        @Test
        void isDomainCustom_falseByDefault()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.empty();
            assertFalse(p.isDomainCustom("AE"));
        }


        @Test
        void isCodelistExtensible_absentByDefault()
        {
            // F-corej-ct-02: an unknown codelist is unresolvable — absent, never defaulted true.
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.empty();
            assertEquals(Optional.empty(), p.isCodelistExtensible("UnknownCodelist"));
        }


        @Test
        void nullDomain_caseFoldsToEmptyKey_andReturnsEmptyDefaults()
        {
            // up("null") returns "" — the getter should still return the default.
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.empty();
            assertEquals(List.of(), p.getRequiredVariables(null));
            assertEquals(Map.of(), p.getDatasetMetadata(null));
            assertFalse(p.isDomainCustom(null));
        }
    }


    @Nested
    class BuilderScalarFields
    {

        @Test
        void standardAndVersion_areSet()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .standard("sdtmig").version("3-4").build();

            assertEquals("sdtmig", p.getStandard());
            assertEquals("3-4", p.getVersion());
        }
    }


    @Nested
    class BuilderListMaps
    {

        @Test
        void requiredVariables_caseInsensitiveLookup()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .requiredVariables("dm", "STUDYID", "USUBJID").build();

            assertEquals(List.of("STUDYID", "USUBJID"), p.getRequiredVariables("DM"));
            assertEquals(List.of("STUDYID", "USUBJID"), p.getRequiredVariables("dm"));
            assertEquals(List.of("STUDYID", "USUBJID"), p.getRequiredVariables("Dm"));
            // Introspection getter stores the upper-cased key.
            assertTrue(p.getRequiredVariablesMap().containsKey("DM"));
        }


        @Test
        void expectedVariables_storedAndRetrieved()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .expectedVariables("AE", "AESEV", "AESER").build();

            assertEquals(List.of("AESEV", "AESER"), p.getExpectedVariables("AE"));
            assertEquals(Map.of("AE", List.of("AESEV", "AESER")), p.getExpectedVariablesMap());
        }


        @Test
        void columnOrder_storedAndRetrieved()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .columnOrder("AE", "STUDYID", "USUBJID", "AESEQ").build();

            assertEquals(List.of("STUDYID", "USUBJID", "AESEQ"), p.getColumnOrder("AE"));
            assertEquals(Map.of("AE", List.of("STUDYID", "USUBJID", "AESEQ")),
                    p.getColumnOrderMap());
        }


        @Test
        void modelColumnOrder_storedAndRetrieved()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .modelColumnOrder("AE", "STUDYID", "USUBJID").build();

            assertEquals(Map.of("AE", List.of("STUDYID", "USUBJID")), p.getModelColumnOrderMap());
        }


        @Test
        void codelistTerms_storedAndRetrieved()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .codelistTerms("c66731", "Y", "N").build();

            // case-folded codelist key
            assertEquals(List.of("Y", "N"), p.getCodelistTerms("C66731"));
            assertTrue(p.getCodelistTermsMap().containsKey("C66731"));
        }


        /**
         * CT2003 — the code map keys on (domain, variable), both case-folded, while the TERM keys
         * stay verbatim: the accessor looks them up with the submitted cell value, and decodes are
         * mixed case ("Albumin").
         */
        @Test
        void codelistCodes_storedCaseFoldedWithVerbatimTerms()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .codelistCodes("lb", "lbtestcd", Map.of("ALB", "C64431"))
                    .codelistCodes("LB", "LBTEST", Map.of("Albumin", "C64431")).build();

            assertEquals("C64431", p.getCodelistCodeMap("LB", "LBTESTCD").get("ALB"));
            assertEquals("C64431", p.getCodelistCodeMap("lb", "lbtestcd").get("ALB"));
            assertEquals("C64431", p.getCodelistCodeMap("LB", "LBTEST").get("Albumin"));
            // The term key is NOT folded — an upper-cased decode must not resolve.
            assertNull(p.getCodelistCodeMap("LB", "LBTEST").get("ALBUMIN"));
            assertFalse(p.isEmpty());
            assertTrue(p.getCodelistCodesMap().containsKey("LB"));
        }


        /** An undeclared domain or variable yields the interface default: an empty map. */
        @Test
        void codelistCodes_undeclared_isEmptyMap()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .codelistCodes("LB", "LBTESTCD", Map.of("ALB", "C64431")).build();

            assertTrue(p.getCodelistCodeMap("LB", "LBTEST").isEmpty());
            assertTrue(p.getCodelistCodeMap("AE", "AETERM").isEmpty());
            assertTrue(MapBackedLibraryMetadataProvider.empty().getCodelistCodeMap("LB", "LBTESTCD")
                    .isEmpty());
        }


        /** Declaring the same (domain, variable) twice REPLACES the map, like variable-metadata. */
        @Test
        void codelistCodes_redeclared_replaces()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .codelistCodes("LB", "LBTESTCD", Map.of("ALB", "C64431"))
                    .codelistCodes("LB", "LBTESTCD", Map.of("BILI", "C64433")).build();

            assertEquals(Map.of("BILI", "C64433"), p.getCodelistCodeMap("LB", "LBTESTCD"));
        }
    }


    @Nested
    class BuilderCustomDomains
    {

        @Test
        void customDomain_caseInsensitiveLookup()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .customDomain("xx").build();

            assertTrue(p.isDomainCustom("XX"));
            assertTrue(p.isDomainCustom("xx"));
            assertFalse(p.isDomainCustom("AE"));
            assertEquals(Set.of("XX"), p.getCustomDomainsSet());
        }
    }


    @Nested
    class BuilderCodelistFlags
    {

        @Test
        void codelistExtensible_overridesDefault()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .codelistExtensible("ny", false).build();

            assertEquals(Optional.of(Boolean.FALSE), p.isCodelistExtensible("NY"));
            // unknown codelists are absent (F-corej-ct-02)
            assertEquals(Optional.empty(), p.isCodelistExtensible("OTHER"));
        }


        @Test
        void codelistTermMappings_storedAndRetrieved()
        {
            Map<String, String> mappings = Map.of("Y", "Yes", "N", "No");
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .codelistTermMappings("ny", mappings).build();

            assertEquals(Map.of("NY", mappings), p.getCodelistTermMappingsMap());
        }


        @Test
        void codelistTermCcodes_reachTheGetCodelistTermConceptIds()
        {
            // The (term, code) shape of codelist_terms. The C-codes have no accessor of their
            // own — they exist only as ICodelistEntry.getConceptId() inside the getCodelist
            // view, so that is what has to be asserted.
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .codelistTerms("ny", "Y", "N")
                    .codelistTermCcodes("ny", Map.of("Y", "C49488", "N", "C49487")).build();

            ICodeList cl = p.getCodelist("NY").orElseThrow();
            assertEquals(List.of("Y", "N"),
                    cl.getEntries().stream().map(ICodelistEntry::getCodeValue).toList());
            assertEquals(List.of("C49488", "C49487"),
                    cl.getEntries().stream().map(ICodelistEntry::getConceptId).toList());
            // ⚠ A term with no declared ccode must stay null, not "" — the (term, code)
            // projection filters nulls out, so an undeclared C-code degrades to a SKIP.
            assertNull(MapBackedLibraryMetadataProvider.builder().codelistTerms("ny", "Y")
                    .codelistTermCcodes("ny", Map.of()).build().getCodelist("NY").orElseThrow()
                    .getEntries().get(0).getConceptId());
            assertTrue(p.getCodelist("OTHER").isEmpty());
        }


        @Test
        void codelistMeta_reachesTheCodelistLevelMetaKeys()
        {
            // The (codelist, code) / (codelist, pref_term) shapes. 'ccode' and 'pref' are the
            // .cdt/YAML spellings; MetadataKeys.* is what the engine reads.
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .codelistMeta("ny", Map.of("ccode", "C66742", "pref", "No Yes Response"))
                    .build();

            ICodeList cl = p.getCodelist("NY").orElseThrow();
            assertEquals("C66742", cl.getMetaValue(MetadataKeys.CODELIST_CONCEPT_ID).orElseThrow());
            assertEquals("No Yes Response",
                    cl.getMetaValue(MetadataKeys.CODELIST_PREFERRED_TERM).orElseThrow());
            // The codelist's own submission value is its key, always present.
            assertEquals("NY",
                    cl.getMetaValue(MetadataKeys.CODELIST_SUBMISSION_VALUE).orElseThrow());
            // An undeclared attribute stays absent rather than becoming "" — same honest
            // degradation as the term-level ccode above.
            assertTrue(MapBackedLibraryMetadataProvider.builder()
                    .codelistMeta("ny", Map.of("ccode", "C66742")).build().getCodelist("NY")
                    .orElseThrow().getMetaValue(MetadataKeys.CODELIST_PREFERRED_TERM).isEmpty());
        }


        @Test
        void codelistMetaAlone_declaresTheCodelist()
        {
            // ⚠ Both new channels are declaration channels in their own right: a scenario that
            // states only the codelist's own attributes must still get a getCodelist view, or
            // the (codelist, *) shapes would SKIP for want of a terms list they do not read.
            assertTrue(MapBackedLibraryMetadataProvider.builder()
                    .codelistMeta("ny", Map.of("ccode", "C66742")).build().getCodelist("NY")
                    .isPresent());
            assertTrue(MapBackedLibraryMetadataProvider.builder()
                    .codelistTermCcodes("ny", Map.of("Y", "C49488")).build().getCodelist("NY")
                    .isPresent());
        }
    }


    @Nested
    class BuilderVariableMetadata
    {

        @Test
        void variableMetadata_caseFoldedKeys()
        {
            Map<String, String> meta = new LinkedHashMap<>();
            meta.put("label", "Adverse Event Severity");
            meta.put("core", "Exp");
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .variableMetadata("ae", "aesev", meta).build();

            // A non-ADaM standard: the declared row is served as stored — the attributes given
            // plus the builder's own `name` (the row's spelling, as every store row carries one) —
            // with no template leg and so no label_template (T2 review L3; see
            // templateLeg_isAdamOnly).
            Map<String, String> expected = new LinkedHashMap<>(meta);
            expected.put("name", "aesev");
            Map<String, String> got = p.getVariableMetadata("AE", "AESEV");
            assertEquals(expected, got);
            assertEquals(expected, p.getVariableMetadata("ae", "Aesev"));
            // Other variable on the same (existing) domain returns empty.
            assertEquals(Map.of(), p.getVariableMetadata("AE", "UNKNOWN"));
            // Other domain entirely returns empty.
            assertEquals(Map.of(), p.getVariableMetadata("DM", "AESEV"));
        }


        /**
         * PLAN-library-template-label-resolution, T2 review L3. The product serves the template leg
         * (an index template, a stem, an ADSL copy, {@code label_template}) only on the ADaM
         * structure-keyed read; a scenario of any other standard must not be able to pass with a
         * feature the product never serves it. So the harness runs the leg for an ADaM standard
         * only, and reads every other standard's rows verbatim, by name.
         */
        @Test
        void templateLeg_isAdamOnly()
        {
            Map<String, String> trtxxp = new LinkedHashMap<>();
            trtxxp.put("name", "TRTxxP");
            trtxxp.put("label", "Planned Treatment for Period xx");
            Map<String, String> stem = Map.of("name", "*SDT", "label", "{Start Date}");
            Map<String, String> sdtmRow = Map.of("label", "Subject Identifier");

            MapBackedLibraryMetadataProvider adam = MapBackedLibraryMetadataProvider.builder()
                    .standard("adamig").variableMetadata("ADSL", "TRTxxP", trtxxp)
                    .variableMetadata("BDS", "*SDT", stem)
                    .variableMetadata("BDS", "SUBJID", sdtmRow).build();
            Map<String, String> resolved = adam.getVariableMetadata("ADSL", "TRT01P");
            assertEquals("TRTxxP", resolved.get("name"));
            assertEquals("Planned Treatment for Period 01", resolved.get("label"));
            assertEquals("Planned Treatment for Period 01", resolved.get("label_template"));
            assertEquals("*SDT", adam.getVariableMetadata("BDS", "XXSDT").get("name"));
            assertEquals("{Start Date}",
                    adam.getVariableMetadata("BDS", "XXSDT").get("label_template:*SDT"),
                    "R2-3: the stem-selecting form reads the stem's own key");
            assertEquals("Planned Treatment for Period 01",
                    adam.getVariableMetadata("BDS", "TRT01P").get("label"), "D9: the ADSL copy");

            MapBackedLibraryMetadataProvider sdtm = MapBackedLibraryMetadataProvider.builder()
                    .standard("sdtmig").variableMetadata("DM", "TRTxxP", trtxxp)
                    .variableMetadata("DM", "*SDT", stem)
                    .variableMetadata("ADSL", "SUBJID", sdtmRow).build();
            assertEquals(Map.of(), sdtm.getVariableMetadata("DM", "TRT01P"),
                    "no index template outside ADaM");
            assertEquals(Map.of(), sdtm.getVariableMetadata("DM", "XXSDT"), "no stem");
            assertEquals(Map.of(), sdtm.getVariableMetadata("DM", "SUBJID"), "no ADSL copy");
            assertEquals(trtxxp, sdtm.getVariableMetadata("DM", "TRTXXP"),
                    "the row itself, by name, verbatim: no label_template key");
        }
    }


    @Nested
    class BuilderDomainAndModelVariables
    {

        @Test
        void domainVariables_listForm_storedAndRetrieved()
        {
            List<Map<String, String>> vars = List.of(var("STUDYID", "Topic"),
                    var("USUBJID", "Topic", "label", "Unique Subject Identifier"));

            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .domainVariables("dm", vars).build();

            List<Map<String, String>> got = p.getDomainVariables("DM");
            assertEquals(2, got.size());
            assertEquals("STUDYID", got.get(0).get("name"));
            assertEquals("Unique Subject Identifier", got.get(1).get("label"));
            assertEquals(2, p.getDomainVariablesMap().get("DM").size());
        }


        @Test
        void domainVariable_appendForm_buildsList()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .domainVariable("AE", "STUDYID", "Topic")
                    .domainVariable("AE", "USUBJID", "Topic").build();

            List<Map<String, String>> vars = p.getDomainVariables("AE");
            assertEquals(2, vars.size());
            assertEquals("STUDYID", vars.get(0).get("name"));
            assertEquals("USUBJID", vars.get(1).get("name"));
        }


        @Test
        void modelVariables_listForm_storedAndRetrieved()
        {
            List<Map<String, String>> vars = List.of(var("AETERM", "Topic"));
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .modelVariables("ae", vars).build();

            assertEquals(1, p.getModelVariables("AE").size());
            assertEquals("AETERM", p.getModelVariables("AE").get(0).get("name"));
            assertEquals(1, p.getModelVariablesMap().get("AE").size());
        }


        @Test
        void modelVariable_appendForm_buildsList()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .modelVariable("AE", "AETERM", "Topic").modelVariable("AE", "AESEV", "Qual")
                    .build();

            List<Map<String, String>> vars = p.getModelVariables("AE");
            assertEquals(2, vars.size());
            assertEquals("AETERM", vars.get(0).get("name"));
            assertEquals("AESEV", vars.get(1).get("name"));
        }


        /** EC-85 — the class-keyed sibling of the two forms above. */
        @Test
        void modelClassVariables_bothForms_classKeyedAndCaseInsensitive()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .modelClassVariables("events", List.of(var("--TERM", "Topic")))
                    .modelClassVariable("Findings", "--TESTCD", "Topic")
                    .modelClassVariable("FINDINGS", "--ORRES", "Result Qualifier").build();

            assertEquals(1, p.getModelVariablesForClass("EVENTS").size());
            assertEquals("--TERM", p.getModelVariablesForClass("EVENTS").get(0).get("name"));
            List<Map<String, String>> findings = p.getModelVariablesForClass("findings");
            assertEquals(2, findings.size());
            assertEquals("--ORRES", findings.get(1).get("name"));
            assertTrue(p.getModelVariablesForClass("INTERVENTIONS").isEmpty());
            assertEquals(2, p.getModelClassVariablesMap().size());
            // Domain-keyed and class-keyed maps are independent.
            assertTrue(p.getModelVariables("EVENTS").isEmpty());
            assertTrue(p.getModelVariablesMap().isEmpty());
            // The production resolver entry point stays at the interface default (null) so the
            // executor takes the substituting fallback.
            assertNull(p.getStandardModelVariablesForClass(null, null, "EVENTS"));
        }
    }


    @Nested
    class BuilderDatasetMetadata
    {

        @Test
        void datasetClass_shorthand_setsClassName()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .datasetClass("adlbc", "BDS").build();

            Map<String, String> md = p.getDatasetMetadata("ADLBC");
            assertEquals("BDS", md.get("className"));
            assertEquals(1, md.size());
            assertTrue(p.getDatasetMetadataMap().containsKey("ADLBC"));
        }


        @Test
        void datasetMetadata_fullMap_storedAndRetrieved()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .datasetMetadata("ADAE",
                            Map.of("className", "OCCURRENCE", "label", "Adverse Events"))
                    .build();

            Map<String, String> md = p.getDatasetMetadata("ADAE");
            assertEquals("OCCURRENCE", md.get("className"));
            assertEquals("Adverse Events", md.get("label"));
        }
    }


    @Nested
    class BuilderPublishedCtPackages
    {

        @Test
        void publishedCtPackages_varargsForm()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .publishedCtPackages("sdtmct-2023-10-26", "sdtmct-2024-03-29").build();

            assertEquals(List.of("sdtmct-2023-10-26", "sdtmct-2024-03-29"),
                    p.getPublishedCtPackages());
            assertEquals(2, p.getPublishedCtPackagesList().size());
        }


        @Test
        void publishedCtPackages_listForm_overwritesPrevious()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .publishedCtPackages("OLD-1", "OLD-2").publishedCtPackages(List.of("NEW-1"))
                    .build();

            assertEquals(List.of("NEW-1"), p.getPublishedCtPackages());
        }
    }


    @Nested
    class VarHelpers
    {

        @Test
        void var_twoArg_buildsNameRoleMap()
        {
            Map<String, String> m = var("AETERM", "Topic");
            assertEquals(2, m.size());
            assertEquals("AETERM", m.get("name"));
            assertEquals("Topic", m.get("role"));
        }


        @Test
        void var_extras_appendKeyValuePairs()
        {
            Map<String, String> m = var("AETERM", "Topic", "label", "Reported Term", "core", "Req");
            assertEquals(4, m.size());
            assertEquals("Reported Term", m.get("label"));
            assertEquals("Req", m.get("core"));
        }


        @Test
        void var_oddExtras_throws()
        {
            assertThrows(IllegalArgumentException.class, () -> var("AETERM", "Topic", "label"));
        }
    }


    @Nested
    class IsEmpty
    {

        @Test
        void isEmpty_falseAfterAnyDeclaration()
        {
            assertFalse(MapBackedLibraryMetadataProvider.builder()
                    .requiredVariables("AE", "STUDYID").build().isEmpty());

            assertFalse(MapBackedLibraryMetadataProvider.builder().codelistExtensible("NY", false)
                    .build().isEmpty());

            assertFalse(MapBackedLibraryMetadataProvider.builder().publishedCtPackages("p").build()
                    .isEmpty());

            assertFalse(MapBackedLibraryMetadataProvider.builder().customDomain("XX").build()
                    .isEmpty());

            assertFalse(MapBackedLibraryMetadataProvider.builder().datasetClass("ADAE", "BDS")
                    .build().isEmpty());

            assertFalse(MapBackedLibraryMetadataProvider.builder()
                    .codelistTermMappings("NY", Map.of("Y", "Yes")).build().isEmpty());

            assertFalse(MapBackedLibraryMetadataProvider.builder()
                    .variableMetadata("AE", "X", Map.of("label", "v")).build().isEmpty());

            assertFalse(MapBackedLibraryMetadataProvider.builder()
                    .domainVariable("AE", "X", "Topic").build().isEmpty());

            assertFalse(MapBackedLibraryMetadataProvider.builder().modelVariable("AE", "X", "Topic")
                    .build().isEmpty());

            assertFalse(MapBackedLibraryMetadataProvider.builder()
                    .modelClassVariable("EVENTS", "--TERM", "Topic").build().isEmpty());

            assertFalse(MapBackedLibraryMetadataProvider.builder()
                    .codelistAttributes("sdtmct-2024-09-27", "Term CCODE", List.of("C49488"))
                    .build().isEmpty());
        }
    }


    /**
     * {@code PLAN-ct-class-exemption-data-rules} C6: the class rides on
     * {@code codelist-meta pref=}.
     */
    @Nested
    class CodelistsOfClass
    {

        @Test
        void aCodelistMatchesByThePreferredTermsClassAndRole()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .codelistTerms("HAMD1TC", "HAMD101", "HAMD102")
                    .codelistMeta("HAMD1TC",
                            Map.of("pref",
                                    "CDISC Clinical Classification HAMD 17 Test Code Terminology"))
                    .codelistTerms("HAMD1TN", "HAMD1-Depressed Mood")
                    .codelistMeta("HAMD1TN",
                            Map.of("pref",
                                    "CDISC Clinical Classification HAMD 17 Test Name Terminology"))
                    .codelistTerms("SEX", "M", "F")
                    .codelistMeta("SEX", Map.of("pref", "CDISC SDTM Sex Terminology"))
                    // terms but no pref=: never in a class
                    .codelistTerms("CGI01TC", "CGI0101").build();

            List<ICodeList> testCodes = p.getCodelistsOfClass("Clinical Classification",
                    "Test Code");
            assertEquals(List.of("HAMD1TC"), testCodes.stream().map(ICodeList::getName).toList());
            assertEquals(List.of("HAMD101", "HAMD102"), testCodes.get(0).getEntries().stream()
                    .map(ICodelistEntry::getCodeValue).toList());
            assertEquals(List.of("HAMD1TN"),
                    p.getCodelistsOfClass("Clinical Classification", "Test Name").stream()
                            .map(ICodeList::getName).toList());
            assertEquals(List.of(), p.getCodelistsOfClass("Questionnaire", "Test Code"));
            assertEquals(List.of(), p.getCodelistsOfClass("Clinical Classification", "Category"));
            assertEquals(List.of(), MapBackedLibraryMetadataProvider.empty()
                    .getCodelistsOfClass("Clinical Classification", "Test Code"));
        }
    }


    /**
     * The engine-facing reads no other test here reaches (CJ-2 ruletest): the structure-keyed trio,
     * the class-aware model order, the name-keyed carry-over lookup, the null-member class split,
     * the materialised codelist view, and the builder methods whose fluent return no test chained
     * through.
     */
    @Nested
    class EngineFacingReads
    {

        @Test
        void structureKeyedVariables_servedOnlyOnceDeclared()
        {
            assertFalse(MapBackedLibraryMetadataProvider.empty().supportsStructureKeyedVariables());

            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .requiredVariablesForStructure("basic data structure", "PARAM", "PARAMCD")
                    .requiredVariables("ADLB", "USUBJID").build();

            assertTrue(p.supportsStructureKeyedVariables());
            assertEquals(List.of("PARAM", "PARAMCD"),
                    p.getRequiredVariablesForStructure("BASIC DATA STRUCTURE", List.of("X")));
            assertEquals(List.of("PARAM", "PARAMCD"),
                    p.getExpectedVariablesForStructure("Basic Data Structure", List.of()));
            // Undeclared structure: null ("no such structure" => SKIP), not an empty list.
            assertNull(p.getRequiredVariablesForStructure("OCCURRENCE DATA STRUCTURE", List.of()));
            assertNull(p.getExpectedVariablesForStructure("OCCURRENCE DATA STRUCTURE", List.of()));
        }


        @Test
        void standardModelVariables_followTheTablesDomain()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .modelColumnOrder("ae", "STUDYID", "DOMAIN", "AETERM").modelColumnOrder("CM")
                    .build();

            assertEquals(List.of("STUDYID", "DOMAIN", "AETERM"),
                    p.getStandardModelVariables(CdtLoader.parse("""
                            dataset AE
                            col STUDYID type=Char
                            ---
                            S1
                            """, "ae.cdt"), null));
            // Declared but empty, and undeclared: both null (library-not-available SKIP).
            assertNull(p.getStandardModelVariables(CdtLoader.parse("""
                    dataset CM
                    col STUDYID type=Char
                    ---
                    S1
                    """, "cm.cdt"), null));
            assertNull(p.getStandardModelVariables(CdtLoader.parse("""
                    dataset LB
                    col STUDYID type=Char
                    ---
                    S1
                    """, "lb.cdt"), null));
        }


        @Test
        void publishedVariablesByName_scanEveryDeclaredDomain()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .variableMetadata("AE", "AETERM",
                            Map.of("label", "Reported Term", "simpleDatatype", "text"))
                    .variableMetadata("LB", "LBTESTCD", Map.of("label", "Test Code")).build();

            assertEquals(List.of(new PublishedVariable("Reported Term", "text")),
                    p.getPublishedVariablesByName("aeterm"));
            assertEquals(List.of(new PublishedVariable("Test Code", null)),
                    p.getPublishedVariablesByName("LBTESTCD"));
            assertEquals(List.of(), p.getPublishedVariablesByName("CMTRT"));
            assertEquals(List.of(), p.getPublishedVariablesByName(""));
            assertEquals(List.of(), p.getPublishedVariablesByName(null));
        }


        @Test
        void datasetClass_answersOnlyTheNullMemberCall()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .datasetClass("AE", "EVENTS").build();

            assertEquals("EVENTS", p.getDatasetClass(null, "AE"));
            assertEquals("EVENTS", p.getDatasetClass(null, "AE", Set.of("AETERM")));
            assertNull(p.getDatasetClass("AE", "AE"));
            assertNull(p.getDatasetClass("AE", "AE", Set.of("AETERM")));
            assertNull(p.getDatasetClass(null, "LB"));
        }


        @Test
        void codelist_materialisesTermsDecodesAndExtensibility()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .codelistTerms("NY", "Y", "N").codelistTermMappings("NY", Map.of("Y", "Yes"))
                    .codelistTermSynonyms("NY", "Y", List.of("YES", "TRUE"))
                    .codelistExtensible("NY", true).codelistTerms("SEX", "M")
                    .codelistExtensible("SEX", false).codelistTerms("RACE", "ASIAN").build();

            ICodeList ny = p.getCodelist("ny").orElseThrow();
            assertEquals(DataValueType.STRING, ny.getValueType());
            assertEquals(true, ny.isExtensible());
            assertEquals(Set.of(MetadataKeys.CODELIST_SUBMISSION_VALUE), ny.getMetaKeys());
            assertEquals(List.of("Yes", ""),
                    ny.getEntries().stream().map(ICodelistEntry::getDecodeValue).toList());
            assertEquals(Optional.of(List.of("YES", "TRUE")),
                    ny.getEntries().get(0).getMetaValue(MetadataKeys.TERM_SYNONYMS));

            assertEquals(false, p.getCodelist("SEX").orElseThrow().isExtensible());
            assertNull(p.getCodelist("RACE").orElseThrow().isExtensible());
        }


        @Test
        void builderMethods_returnTheBuilderForChaining()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .standardDatasetNames("DM", "AE").standardVariableNames("STUDYID")
                    .codelistTerms("NY", "Y").codelistTermSynonyms("NY", "Y", List.of("YES"))
                    .standard("SDTMIG").build();

            assertEquals(List.of("DM", "AE"), p.getStandardDatasetNames());
            assertEquals(List.of("STUDYID"), p.getStandardVariableNames());
            assertEquals("SDTMIG", p.getStandard());
            assertEquals(Map.of("NY", Map.of("Y", List.of("YES"))), p.getCodelistTermSynonymsMap());
        }


        @Test
        void publishedCtPackages_varargsForm_replacesAnEarlierDeclaration()
        {
            MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                    .publishedCtPackages("OLD-1", "OLD-2").publishedCtPackages("NEW-1").build();

            assertEquals(List.of("NEW-1"), p.getPublishedCtPackages());
        }
    }

    /**
     * G-516 ({@code PLAN-corej-engine-pack-l-gaps} EP-D3): the scenario library answers the union
     * read with the engine's G-515 rule. T2 E-L5: a member declared on any channel resolves and an
     * undeclared flag counts extensible, as production's store does; only an undeclared member
     * leaves the read unresolved.
     */
    @Test
    void codelistListExtensible_followsTheUnionRuleAndProductionsUnpublishedFlag()
    {
        MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                .codelistTerms("NE1", "X").codelistExtensible("NE1", false)
                .codelistTerms("NES", "X").codelistExtensible("NES", true)
                .codelistTerms("EXT", "X", "Y").codelistExtensible("EXT", true)
                .codelistTerms("NOFLAG", "Z").build();

        assertEquals(Optional.of(false), p.isCodelistListExtensible(List.of("NE1")));
        assertEquals(Optional.of(false), p.isCodelistListExtensible(List.of("NE1", "NES")),
                "NES holds only NE1's terms: NE1 governs");
        assertEquals(Optional.of(true), p.isCodelistListExtensible(List.of("NE1", "EXT")));
        // T2 E-L5: a codelist declared on any channel resolves, as the store's does, and its
        // unpublished flag counts extensible (CodelistUnionExtensibility.of) — production's answer
        assertEquals(Optional.of(true), p.isCodelistListExtensible(List.of("NE1", "NOFLAG")),
                "NOFLAG is declared (terms) with no flag: extensible, as in the store");
        assertEquals(Optional.of(true), p.isCodelistListExtensible(List.of("NOFLAG")));
        assertEquals(Optional.empty(), p.isCodelistListExtensible(List.of("NE1", "ZZZ")),
                "an undeclared member stays a miss (fail-closed)");
    }


    /**
     * T2fix2 ({@code PLAN-corej-engine-pack-l-gaps}, queued with E-L5): the single-name read
     * follows production ({@code MetadataLibraryProvider.isCodelistExtensible}) as the list read
     * does — a codelist declared on any channel resolves, its declared flag answers, and an
     * undeclared flag counts extensible ({@code CodelistUnionExtensibility.of}); only an undeclared
     * codelist misses. Before, a codelist declared by its terms alone answered empty, which
     * production never does for a codelist it holds.
     */
    @Test
    void codelistExtensible_followsProductionsUnpublishedFlag()
    {
        MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                .codelistTerms("NE1", "X").codelistExtensible("NE1", false)
                .codelistExtensible("FLAGONLY", true).codelistTerms("NOFLAG", "Z")
                .codelistMeta("METAONLY", Map.of("ccode", "C1")).build();

        assertEquals(Optional.of(false), p.isCodelistExtensible("ne1"));
        assertEquals(Optional.of(true), p.isCodelistExtensible("FLAGONLY"));
        assertEquals(Optional.of(true), p.isCodelistExtensible("NOFLAG"),
                "declared by its terms, no flag: extensible, as in the store");
        assertEquals(Optional.of(true), p.isCodelistExtensible("METAONLY"),
                "declared by its meta, no flag: extensible");
        assertEquals(Optional.empty(), p.isCodelistExtensible("ZZZ"),
                "an undeclared codelist stays a miss (F-corej-ct-02)");
        for (String name : List.of("NE1", "FLAGONLY", "NOFLAG", "METAONLY"))
        {
            assertEquals(p.isCodelistListExtensible(List.of(name)), p.isCodelistExtensible(name),
                    name + ": the single-name and the one-member list read agree");
        }
    }


    /**
     * U4 ({@code PLAN-corej-engine-pack-l-gaps} P8): the scenario's bound CT is every codelist it
     * declares on any channel, by name, each as {@code getCodelist} serves it — the preferred term
     * of {@code codelist-meta} rides along, so {@code pk_unit_terms} classes a scenario's unit
     * codelists as it classes the store's. A scenario that declares none enumerates none.
     */
    @Test
    void boundCtCodelists_areTheDeclaredCodelistsByName()
    {
        MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                .codelistTerms("PKUNIT", "h*ug/L", "L/h")
                .codelistMeta("PKUNIT",
                        Map.of("pref",
                                "CDISC SDTM Pharmacokinetic Parameter Unit of Measure Terminology"))
                .codelistTerms("PKPARMCD", "CMAX")
                .codelistTermCcodes("PKPARMCD", Map.of("CMAX", "C70918"))
                .codelistMeta("PKUDMG", Map.of("ccode", "C128685")).build();

        List<ICodeList> all = p.getBoundCtCodelists();
        assertEquals(List.of("PKPARMCD", "PKUDMG", "PKUNIT"),
                all.stream().map(ICodeList::getName).toList());
        assertEquals(List.of("h*ug/L", "L/h"),
                all.get(2).getEntries().stream().map(ICodelistEntry::getCodeValue).toList());
        assertEquals(
                Optional.of("CDISC SDTM Pharmacokinetic Parameter Unit of Measure Terminology"),
                all.get(2).getMetaValue(MetadataKeys.CODELIST_PREFERRED_TERM));
        assertEquals("C70918", all.get(0).getEntries().get(0).getConceptId());
        assertEquals(List.of(),
                MapBackedLibraryMetadataProvider.builder().build().getBoundCtCodelists());
    }
}
