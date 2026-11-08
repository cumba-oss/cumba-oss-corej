package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import net.cumba.corej.core.gen.DefineXMLProvider;
import org.junit.jupiter.api.Test;

/**
 * The in-core adapter from a direct {@link DefineXMLProvider} to the engine's
 * {@code MetadataProvider} define level: verifies the provider-key mapping
 * ({@code dataType}&rarr;{@code simpleDatatype}, {@code orderNumber}&rarr;{@code ordinal}) and that
 * the list-valued {@code codelist_coded_codes} is carried through unchanged.
 */
class DefineXmlMetadataProviderTest
{

    /** A minimal {@link DefineXMLProvider} stub exposing one DM variable with a codelist. */
    private static DefineXMLProvider stub()
    {
        return new DefineXMLProvider()
        {

            @Override
            public Map<String, String> getDatasetMetadata(String datasetName)
            {
                return Map.of("name", datasetName, "label", "Demographics");
            }


            @Override
            public List<Map<String, String>> getVariables(String datasetName)
            {
                return List.of(Map.of("name", "DOMAIN", "label", "Domain Abbreviation", "dataType",
                        "Char", "role", "Identifier", "orderNumber", "1", "codelist", "CL.DOMAIN",
                        "ccode", "C66734", "codelist_coded_codes", "[\"DM\",\"AE\"]",
                        "has_value_list", "true"));
            }


            @Override
            public List<Map<String, String>> getCodelistTerms(String codelistOID)
            {
                return List.of(Map.of("codedValue", "DM", "decode", "Demographics"),
                        Map.of("codedValue", "AE", "decode", "Adverse Events"));
            }


            @Override
            public List<String> getDatasetNames()
            {
                return List.of("DM");
            }


            @Override
            public List<String> getKeyVariables(String datasetName)
            {
                return List.of();
            }
        };
    }


    @Test
    void variableMetadata_mapsKeysToProviderChannel()
    {
        DefineXmlMetadataProvider provider = new DefineXmlMetadataProvider(stub(), null);
        Map<String, String> meta = provider.getVariableMetadata("DM", "DOMAIN");

        assertEquals("DOMAIN", meta.get("name"));
        assertEquals("Char", meta.get("simpleDatatype"), "dataType -> simpleDatatype");
        assertEquals("Identifier", meta.get("role"));
        assertEquals("1", meta.get("ordinal"), "orderNumber -> ordinal");
        assertEquals("C66734", meta.get("ccode"));
        assertEquals("[\"DM\",\"AE\"]", meta.get("codelist_coded_codes"),
                "coded codes carried JSON-encoded");
        // runbook W1b DV: the def:ValueListRef presence flag backing var_has_value_list("DEFINE")
        assertEquals("true", meta.get("has_value_list"), "has_value_list carried through");
    }


    @Test
    void variableMetadata_forwardsE2DefineAccessors()
    {
        DefineXMLProvider e2Stub = new DefineXMLProvider()
        {

            @Override
            public Map<String, String> getDatasetMetadata(String datasetName)
            {
                return Map.of("name", datasetName);
            }


            @Override
            public List<Map<String, String>> getVariables(String datasetName)
            {
                Map<String, String> v = new java.util.LinkedHashMap<>();
                v.put("name", "SEX");
                v.put("origin_type", "Derived");
                v.put("has_comment", "true");
                v.put("has_method", "false");
                v.put("vlm_has_method", "true");
                v.put("vlm_has_comment", "false");
                v.put("vlm_has_origin", "true");
                v.put("vlm_origin_types", "[\"Collected\",\"CRF\"]");
                v.put("vlm_origin_types_without_method", "[\"CRF\"]");
                v.put("external_dictionary", "MEDDRA");
                v.put("external_dictionary_version", "25.0");
                return List.of(v);
            }


            @Override
            public List<Map<String, String>> getCodelistTerms(String codelistOID)
            {
                return List.of();
            }


            @Override
            public List<String> getDatasetNames()
            {
                return List.of("DM");
            }


            @Override
            public List<String> getKeyVariables(String datasetName)
            {
                return List.of();
            }
        };
        Map<String, String> meta = new DefineXmlMetadataProvider(e2Stub, null)
                .getVariableMetadata("DM", "SEX");
        assertEquals("Derived", meta.get("origin_type"));
        assertEquals("true", meta.get("has_comment"));
        assertEquals("false", meta.get("has_method"));
        // PLAN-stopped-rule-engine-fixes SR1: the value-level coverage flags are carried through
        // under their function suffixes (var_vlm_has_method -> vlm_has_method)
        assertEquals("true", meta.get("vlm_has_method"));
        assertEquals("false", meta.get("vlm_has_comment"));
        assertEquals("true", meta.get("vlm_has_origin"));
        // PLAN-vlm-origin-value-accessor VO1: the value-level origin types, a list attribute
        assertEquals("[\"Collected\",\"CRF\"]", meta.get("vlm_origin_types"));
        // PLAN-vlm-unmethoded-origin-accessor VU1: the types of the entries without a method
        assertEquals("[\"CRF\"]", meta.get("vlm_origin_types_without_method"));
        assertEquals("MEDDRA", meta.get("external_dictionary"));
        assertEquals("25.0", meta.get("external_dictionary_version"));
    }


    /**
     * A {@link DefineXMLProvider} stub exposing exactly one DM variable, built from {@code var}.
     */
    private static DefineXMLProvider oneVariable(Map<String, String> var)
    {
        return new DefineXMLProvider()
        {

            @Override
            public Map<String, String> getDatasetMetadata(String datasetName)
            {
                return Map.of("name", datasetName);
            }


            @Override
            public List<Map<String, String>> getVariables(String datasetName)
            {
                return List.of(var);
            }


            @Override
            public List<Map<String, String>> getCodelistTerms(String codelistOID)
            {
                return List.of();
            }


            @Override
            public List<String> getDatasetNames()
            {
                return List.of("DM");
            }


            @Override
            public List<String> getKeyVariables(String datasetName)
            {
                return List.of();
            }
        };
    }


    /**
     * `Fix #263`: the sponsor-extended terms {@code OdmDefineXMLProvider} emits from
     * {@code def:ExtendedValue="Yes"} must reach the provider-key channel, otherwise
     * {@code var_codelist_extended_values("DEFINE")} resolves empty on every real Define-XML and
     * the rules reading it can never fire. Pinned both ways: the value round-trips, and an ItemDef
     * without extended values reads as the empty list rather than absent.
     */
    @Test
    void variableMetadata_forwardsCodelistExtendedValues()
    {
        DefineXmlMetadataProvider provider = new DefineXmlMetadataProvider(oneVariable(
                Map.of("name", "VSPOS", "codelist_extended_values", "[\"BOGUS\",\"OTHER\"]")),
                null);
        Map<String, String> meta = provider.getVariableMetadata("DM", "VSPOS");

        assertEquals("[\"BOGUS\",\"OTHER\"]", meta.get("codelist_extended_values"),
                "extended values carried JSON-encoded");
        assertEquals("[\"BOGUS\",\"OTHER\"]",
                provider.getDomainVariables("DM").get(0).get("codelist_extended_values"),
                "same mapping on the domain-variable (define ItemDef) channel");
    }


    @Test
    void variableMetadata_extendedValuesDefaultToEmptyList()
    {
        DefineXmlMetadataProvider provider = new DefineXmlMetadataProvider(stub(), null);
        assertEquals("[]",
                provider.getVariableMetadata("DM", "DOMAIN").get("codelist_extended_values"),
                "an ItemDef with no extended terms reads as the empty list, like coded values");
    }


    @Test
    void domainVariablesAndColumnOrder()
    {
        DefineXmlMetadataProvider provider = new DefineXmlMetadataProvider(stub(), null);
        assertEquals(1, provider.getDomainVariables("DM").size());
        assertEquals(List.of("DOMAIN"), provider.getColumnOrder("DM"));
    }


    @Test
    void codelistTerms_returnsCodedValues()
    {
        DefineXmlMetadataProvider provider = new DefineXmlMetadataProvider(stub(), null);
        assertEquals(List.of("DM", "AE"), provider.getCodelistTerms("CL.DOMAIN"));
    }


    @Test
    void unknownVariable_returnsEmpty()
    {
        DefineXmlMetadataProvider provider = new DefineXmlMetadataProvider(stub(), null);
        assertTrue(provider.getVariableMetadata("DM", "NOPE").isEmpty());
    }


    /** A datatable-style define fallback exposing keys the ODM omits, plus dataset metadata. */
    private static net.cumba.corej.core.exec.MetadataProvider fallback()
    {
        return new net.cumba.corej.core.exec.StubMetadataProvider()
                .variable("DM",
                        Map.of("name", "DOMAIN", "role", "STALE", "length", "8", "format", "$2."))
                .variable("DM", Map.of("name", "STUDYID", "role", "Identifier", "length", "20"));
    }


    @Test
    void withFallback_mergesOdmOverDatatableBase()
    {
        DefineXmlMetadataProvider provider = new DefineXmlMetadataProvider(stub(), fallback());
        Map<String, String> meta = provider.getVariableMetadata("DM", "DOMAIN");

        // ODM wins for role + adds ccode/coded codes; datatable-only keys survive.
        assertEquals("Identifier", meta.get("role"), "ODM role overrides fallback's STALE");
        assertEquals("C66734", meta.get("ccode"));
        assertEquals("[\"DM\",\"AE\"]", meta.get("codelist_coded_codes"));
        assertEquals("8", meta.get("length"), "datatable-only length preserved");
        assertEquals("$2.", meta.get("format"), "datatable-only format preserved");
    }


    @Test
    void withFallback_defineOnlyVariableDefersToFallback()
    {
        DefineXmlMetadataProvider provider = new DefineXmlMetadataProvider(stub(), fallback());
        // STUDYID is in the fallback but not the ODM stub -> served entirely by the fallback.
        Map<String, String> meta = provider.getVariableMetadata("DM", "STUDYID");
        assertEquals("Identifier", meta.get("role"));
        assertEquals("20", meta.get("length"));
    }


    @Test
    void declaredStructureKeyedProducts_delegatesToFallbackAndDefaultsEmpty()
    {
        // Provenance (log-only) follows the structure-keyed fallback when one is wired...
        net.cumba.corej.core.exec.MetadataProvider fb = org.mockito.Mockito
                .mock(net.cumba.corej.core.exec.MetadataProvider.class);
        org.mockito.Mockito.when(fb.declaredStructureKeyedProducts())
                .thenReturn(List.of("standards/adam/adamig-1-3"));
        assertEquals(List.of("standards/adam/adamig-1-3"),
                new DefineXmlMetadataProvider(stub(), fb).declaredStructureKeyedProducts());
        // ...and is empty for a define-only provider (nothing product-backed to cite).
        assertEquals(List.of(),
                new DefineXmlMetadataProvider(stub(), null).declaredStructureKeyedProducts());
    }


    @Test
    void structureKeyedAccessors_forwardTheSubclassToTheFallback()
    {
        // ⚠⚠ Phase 3 of PLAN-metadata-product-selection. This decorator wraps the run provider on
        // every ADaM run that carries a define.xml. Forwarding only the one-arg convenience would
        // strip the dataset's subclass, so the governing structure would never be selected and
        // every list would come from the base — with no exception and no log line.
        net.cumba.corej.core.exec.MetadataProvider fb = org.mockito.Mockito
                .mock(net.cumba.corej.core.exec.MetadataProvider.class);
        List<String> subclasses = List.of("ADVERSE EVENT");
        org.mockito.Mockito
                .when(fb.getRequiredVariablesForStructure("OCCURRENCE DATA STRUCTURE", subclasses))
                .thenReturn(List.of("AEDECOD"));
        org.mockito.Mockito
                .when(fb.getExpectedVariablesForStructure("OCCURRENCE DATA STRUCTURE", subclasses))
                .thenReturn(List.of("AEDECOD", "AESEQ"));

        DefineXmlMetadataProvider wrapped = new DefineXmlMetadataProvider(stub(), fb);
        assertEquals(List.of("AEDECOD"),
                wrapped.getRequiredVariablesForStructure("OCCURRENCE DATA STRUCTURE", subclasses));
        assertEquals(List.of("AEDECOD", "AESEQ"),
                wrapped.getExpectedVariablesForStructure("OCCURRENCE DATA STRUCTURE", subclasses));

        // With no fallback there is no CDISC Library behind this provider: null, i.e. "cannot
        // answer" — never an empty list, which would read as "requires nothing".
        DefineXmlMetadataProvider defineOnly = new DefineXmlMetadataProvider(stub(), null);
        org.junit.jupiter.api.Assertions.assertNull(defineOnly
                .getRequiredVariablesForStructure("OCCURRENCE DATA STRUCTURE", subclasses));
        org.junit.jupiter.api.Assertions.assertNull(defineOnly
                .getExpectedVariablesForStructure("OCCURRENCE DATA STRUCTURE", subclasses));
    }


    /** A define declaring nothing at all. */
    private static DefineXMLProvider emptyDefine()
    {
        return new DefineXMLProvider()
        {

            @Override
            public Map<String, String> getDatasetMetadata(String datasetName)
            {
                return Map.of();
            }


            @Override
            public List<Map<String, String>> getVariables(String datasetName)
            {
                return List.of();
            }


            @Override
            public List<Map<String, String>> getCodelistTerms(String codelistOID)
            {
                return List.of();
            }


            @Override
            public List<String> getDatasetNames()
            {
                return List.of();
            }


            @Override
            public List<String> getKeyVariables(String datasetName)
            {
                return List.of();
            }
        };
    }

    /**
     * A small fake whose only answers are the two structure-keyed reads — so a forward that does
     * not reach them is visible, and a fall back to the domain-keyed read answers nothing.
     */
    private static final class StructureKeyedFake
            implements
            net.cumba.corej.core.exec.MetadataProvider
    {

        @Override
        public Map<String, String> getVariableMetadata(net.cumba.datatable.IDataTable aTable,
                List<String> aStructures, List<String> aSubclasses, String aDomain,
                String aVariable)
        {
            return Map.of("name", "TRTxxP", "length", "40", "via", aStructures + "|" + aSubclasses);
        }


        @Override
        public List<String> getColumnOrderForStructures(List<String> aStructures,
                List<String> aSubclasses, String aDomain)
        {
            return List.of("BY", "STRUCTURE");
        }


        @Override
        public List<String> getRequiredVariables(String domain)
        {
            return List.of();
        }


        @Override
        public List<String> getExpectedVariables(String domain)
        {
            return List.of();
        }


        @Override
        public List<String> getColumnOrder(String domain)
        {
            return List.of();
        }


        @Override
        public boolean isDomainCustom(String domain)
        {
            return false;
        }


        @Override
        public List<String> getCodelistTerms(String codelistCode)
        {
            return List.of();
        }


        @Override
        public Map<String, String> getVariableMetadata(String domain, String variable)
        {
            return Map.of();
        }


        @Override
        public List<Map<String, String>> getDomainVariables(String domain)
        {
            return List.of();
        }


        @Override
        public Map<String, String> getDatasetMetadata(String domain)
        {
            return Map.of();
        }


        @Override
        public java.util.Optional<Boolean> isCodelistExtensible(String codelistName)
        {
            return java.util.Optional.empty();
        }


        @Override
        public String getStandard()
        {
            return "adamig";
        }
    }

    /**
     * {@code PLAN-library-template-label-resolution}, T2 review L1: the structure-keyed variable
     * read and column order are forwarded to the fallback, the ODM overlaying a declared variable
     * as the domain-keyed read does. Inherited, they answered by member name: nothing at all from a
     * structure-keyed fallback.
     */
    @Test
    void structureKeyedReads_forwardToTheFallbackWithTheOdmOverlaid()
    {
        DefineXmlMetadataProvider provider = new DefineXmlMetadataProvider(stub(),
                new StructureKeyedFake());
        net.cumba.datatable.IDataTable adlb = net.cumba.datatable.testkit.MockTable.of()
                .col("TRT01P", "A").name("ADLB").build();
        Map<String, String> undeclared = provider.getVariableMetadata(adlb, List.of("BDS"),
                List.of("SUB"), "ADLB", "TRT01P");
        assertEquals("[BDS]|[SUB]", undeclared.get("via"), "forwarded with its tokens");
        assertEquals("TRTxxP", undeclared.get("name"));
        Map<String, String> declared = provider.getVariableMetadata(adlb, List.of("BDS"), List.of(),
                "DM", "DOMAIN");
        assertEquals("Identifier", declared.get("role"), "the ODM overlays the fallback");
        assertEquals("40", declared.get("length"), "the fallback's structure-keyed base survives");
        assertEquals(List.of("BY", "STRUCTURE"),
                new DefineXmlMetadataProvider(emptyDefine(), new StructureKeyedFake())
                        .getColumnOrderForStructures(List.of("BDS"), List.of(), "ADLB"),
                "no ODM order: the fallback's structure order");
        assertEquals(List.of("DOMAIN"),
                provider.getColumnOrderForStructures(List.of("BDS"), List.of(), "DM"),
                "the ODM's declared order wins");
    }


    /**
     * CJ-2 W5 (SIDEFX): one ItemDef carrying every scalar attribute maps to EXACTLY these provider
     * keys — each present attribute under its channel name, the list/map attributes defaulted.
     */
    @Test
    void variableMetadata_mapsEveryScalarAttributeToItsChannelKey()
    {
        Map<String, String> itemDef = Map.ofEntries(Map.entry("name", "AESEV"),
                Map.entry("label", "Severity"), Map.entry("dataType", "text"),
                Map.entry("length", "8"), Map.entry("role", "Record Qualifier"),
                Map.entry("codelist", "CL.AESEV"), Map.entry("mandatory", "No"),
                Map.entry("orderNumber", "6"), Map.entry("ccode", "C66769"));
        Map<String, String> expected = Map.ofEntries(Map.entry("name", "AESEV"),
                Map.entry("label", "Severity"), Map.entry("simpleDatatype", "text"),
                Map.entry("length", "8"), Map.entry("role", "Record Qualifier"),
                Map.entry("codelist", "CL.AESEV"), Map.entry("mandatory", "No"),
                Map.entry("ordinal", "6"), Map.entry("ccode", "C66769"),
                Map.entry("codelist_coded_codes", "[]"), Map.entry("codelist_coded_values", "[]"),
                Map.entry("codelist_extended_values", "[]"),
                Map.entry("codelist_code_decode", "{}"), Map.entry("codelist_term_codes", "{}"));
        DefineXmlMetadataProvider provider = new DefineXmlMetadataProvider(oneVariable(itemDef),
                null);

        assertEquals(expected, provider.getDomainVariables("AE").get(0));
        assertEquals(expected, provider.getVariableMetadata("AE", "AESEV"));
    }


    /**
     * CJ-2 W5 (NC-BRANCH/RETVAL): with no fallback, the structure-keyed variable read answers the
     * ODM's own declaration — the domain-keyed read — not an empty map.
     */
    @Test
    void structureKeyedVariableRead_withoutFallbackIsTheOdmDeclaration()
    {
        DefineXmlMetadataProvider provider = new DefineXmlMetadataProvider(stub(), null);
        net.cumba.datatable.IDataTable dm = net.cumba.datatable.testkit.MockTable.of()
                .col("DOMAIN", "DM").name("DM").build();

        assertEquals(provider.getVariableMetadata("DM", "DOMAIN"),
                provider.getVariableMetadata(dm, List.of("BDS"), List.of(), "DM", "DOMAIN"));
        assertEquals("Identifier", provider
                .getVariableMetadata(dm, List.of("BDS"), List.of(), "DM", "DOMAIN").get("role"));
    }


    /**
     * CJ-2 W5 (NC-BRANCH/RETVAL): an ODM that declares no column order, no dataset, no key and no
     * term defers each of the four list reads to the fallback's exact answer.
     */
    @Test
    void emptyOdmListReadsDeferToTheFallbacksAnswer()
    {
        DefineXmlMetadataProvider provider = new DefineXmlMetadataProvider(emptyDefine(),
                new ListsFallback());

        assertEquals(List.of("FB-COL-AE"), provider.getColumnOrder("AE"));
        assertEquals(List.of("FB-DS"), provider.getDatasetNames());
        assertEquals(List.of("FB-KEY-AE"), provider.getKeyVariables("AE"));
        assertEquals(List.of("FB-TERM-CL.X"), provider.getCodelistTerms("CL.X"));
    }

    /** A fallback answering four tagged lists, inert otherwise. */
    private static final class ListsFallback implements net.cumba.corej.core.exec.MetadataProvider
    {

        @Override
        public List<String> getColumnOrder(String domain)
        {
            return List.of("FB-COL-" + domain);
        }


        @Override
        public List<String> getDatasetNames()
        {
            return List.of("FB-DS");
        }


        @Override
        public List<String> getKeyVariables(String domain)
        {
            return List.of("FB-KEY-" + domain);
        }


        @Override
        public List<String> getCodelistTerms(String codelistCode)
        {
            return List.of("FB-TERM-" + codelistCode);
        }


        @Override
        public List<String> getRequiredVariables(String domain)
        {
            return List.of();
        }


        @Override
        public List<String> getExpectedVariables(String domain)
        {
            return List.of();
        }


        @Override
        public boolean isDomainCustom(String domain)
        {
            return false;
        }


        @Override
        public Map<String, String> getVariableMetadata(String domain, String variable)
        {
            return Map.of();
        }


        @Override
        public List<Map<String, String>> getDomainVariables(String domain)
        {
            return List.of();
        }


        @Override
        public Map<String, String> getDatasetMetadata(String domain)
        {
            return Map.of();
        }


        @Override
        public java.util.Optional<Boolean> isCodelistExtensible(String codelistName)
        {
            return java.util.Optional.empty();
        }


        @Override
        public String getStandard()
        {
            return "FB";
        }
    }
}
