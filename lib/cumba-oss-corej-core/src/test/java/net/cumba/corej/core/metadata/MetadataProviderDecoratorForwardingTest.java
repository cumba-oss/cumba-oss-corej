package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.gen.DefineXMLProvider;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.ICodeList;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * The two production {@link MetadataProvider} decorators answer every forwarded accessor with the
 * wrapped provider's own answer, for the same arguments — behaviourally, beside the source-text
 * {@code MetadataProviderDecoratorDelegationGuardTest} (CJ-2 W6 lane V, NC-SPI).
 *
 * <p>
 * {@link DefineXmlMetadataProvider}'s delegation policy ({@code PLAN-bugfix-engine-define} DX, BD5
 * (a)): every accessor the ODM does not answer goes to the {@code fallback}, and only with no
 * fallback does the interface default answer. Both sides are asserted per accessor: a tagged
 * fallback's exact answer, and the "cannot answer" default (empty / {@code null} / {@code false})
 * without one. {@link CompanionDomainsProvider} forwards everything but the two companion reads to
 * its base.
 * </p>
 */
class MetadataProviderDecoratorForwardingTest
{

    private static final DatasetResolver NO_DATASETS = aName -> null;

    private static final IDataTable AE = MockTable.of().col("AETERM", "HEADACHE").name("AE")
            .build();

    /** An ODM declaring nothing but, optionally, one dataset's def:Class / def:SubClass. */
    private static DefineXMLProvider odm(@Nullable String aDeclaredClass,
            List<String> aDeclaredSubClasses)
    {
        return new DefineXMLProvider()
        {

            @Override
            public Map<String, String> getDatasetMetadata(String datasetName)
            {
                return Map.of();
            }


            @Override
            public @Nullable String getDeclaredClass(String datasetName)
            {
                return aDeclaredClass;
            }


            @Override
            public List<String> getDeclaredSubClasses(String datasetName)
            {
                return aDeclaredSubClasses;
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


    /** The {@code Tagged} provider's codetable answer: every argument echoed, in order (G-350). */
    private static net.cumba.corej.core.exec.CodetableAnswer codetableAnswer(String aTag)
    {
        return new net.cumba.corej.core.exec.CodetableAnswer.Pairings(
                Map.of(List.of(aTag, "ONCOLOGY", "RS", "UNIT"), List.of("RSCAT", "RSTESTCD")));
    }


    private static DefineXmlMetadataProvider wrapped(MetadataProvider aFallback)
    {
        return new DefineXmlMetadataProvider(odm(null, List.of()), aFallback);
    }


    private static DefineXmlMetadataProvider defineOnly()
    {
        return new DefineXmlMetadataProvider(odm(null, List.of()), null);
    }


    @Test
    void defineProvider_forwardsTheLibraryFlavouredListReadsWithTheirArguments()
    {
        DefineXmlMetadataProvider p = wrapped(new Tagged("FB", true));

        assertEquals(List.of(new MetadataProvider.PublishedVariable("FB:label/AETERM", "Char")),
                p.getPublishedVariablesByName("AETERM"));
        assertEquals(List.of("FB:required/AE"), p.getRequiredVariables("AE"));
        assertEquals(List.of("FB:expected/AE"), p.getExpectedVariables("AE"));
        assertEquals(List.of("FB:ct-packages"), p.getPublishedCtPackages());
        assertEquals(List.of("FB:attr/sdtmct-2024-09-27/Term CCODE"),
                p.getCodelistAttribute("sdtmct-2024-09-27", "Term CCODE"));
        assertEquals(List.of("FB:standard-variables"), p.getStandardVariableNames());
        assertEquals(List.of("FB:standard-datasets"), p.getStandardDatasetNames());
        assertEquals(List.of(Map.of("name", "FB:model-variables/AE")), p.getModelVariables("AE"));
        assertEquals(List.of(Map.of("name", "FB:class-variables/EVENTS")),
                p.getModelVariablesForClass("EVENTS"));
        assertEquals(Map.of("FB", "AE.AESEV"), p.getCodelistCodeMap("AE", "AESEV"));
    }


    @Test
    void defineProvider_forwardsTheScalarAndCodelistReads()
    {
        DefineXmlMetadataProvider p = wrapped(new Tagged("FB", true));

        assertEquals("FB:class/AE", p.getDatasetClass("AE"));
        assertEquals("FB:define-version", p.getDefineVersion());
        // PLAN-engine-gap-define-version-accessor (EGV-D2): no parsed MetaDataVersion here, so the
        // bound version is the fallback's own bound answer
        assertEquals("FB:bound-define-version", p.getBoundDefineVersion());
        assertEquals("FB:standard", p.getStandard());
        assertEquals(Optional.of(Boolean.FALSE), p.isCodelistExtensible("C66769"));
        assertEquals("FB:C66769", p.getCodelist("C66769").map(ICodeList::getName).orElseThrow());
        // G-513 (P3): the fallback's CDASH Model
        assertEquals("FB", p.cdashModel().name());
        // G-516 (§10.1 M-b): the union read reaches the fallback with the caller's list
        assertEquals(Optional.of(Boolean.TRUE), p.isCodelistListExtensible(List.of("FB", "X")));
        assertEquals(List.of("FB:QRS/Instrument"), p.getCodelistsOfClass("QRS", "Instrument")
                .stream().map(ICodeList::getName).toList());
        // U4 (P8): the bound CT's codelists are the fallback's
        assertEquals(List.of("FB:bound"),
                p.getBoundCtCodelists().stream().map(ICodeList::getName).toList());
        // PLAN-corej-engine-sdtm-increment-gaps G-351 / G-400
        assertEquals(List.of("FB:QRS/Test Code/PHQ-9"),
                p.getCodelistsOfInstrument("QRS", "Test Code", "PHQ-9").stream()
                        .map(ICodeList::getName).toList());
        assertEquals(new net.cumba.corej.core.exec.QualifierLabel.Label("FB:SEV"),
                p.getModelQualifierLabel("SEV"));
        // PLAN-engine-model-qualifier-fragment G-414
        assertEquals(new net.cumba.corej.core.exec.QualifierName.Name("FB:Dose"),
                p.getModelQualifierName("Dose"));
        assertEquals(codetableAnswer("FB"), p.getCodetableTerms("ONCOLOGY", "RS",
                List.of("RSCAT", "RSTESTCD"), net.cumba.cdisc.metadata.store.CodetableRole.UNIT));
        // PLAN-feature-store-iso3166-countries ISO-D7: the reference lists are the fallback's
        assertEquals(net.cumba.corej.core.exec.ReferenceTermsAnswer.served(List.of("FB", "LIST")),
                p.getReferenceTerms("LIST"));
    }


    @Test
    void defineProvider_forwardsTheTableKeyedModelReads()
    {
        DefineXmlMetadataProvider p = wrapped(new Tagged("FB", true));

        assertEquals(List.of("FB:model-names/AE"), p.getStandardModelVariables(AE, NO_DATASETS));
        assertEquals(List.of(Map.of("name", "FB:model-detailed/AE")),
                p.getStandardModelVariablesDetailed(AE, NO_DATASETS));
        assertEquals(List.of(Map.of("name", "FB:model-for-class/AE/EVENTS")),
                p.getStandardModelVariablesForClass(AE, NO_DATASETS, "EVENTS"));
        assertEquals(List.of(Map.of("name", "FB:standard-detailed/AE")),
                p.getStandardVariablesDetailed(AE, NO_DATASETS));
    }


    /**
     * {@code fallback != null && fallback.x()}: the fallback's TRUE and its FALSE both come
     * through, and no fallback is FALSE.
     */
    @Test
    void defineProvider_booleanCapabilitiesAreTheFallbacksAnswerBothWays()
    {
        assertTrue(wrapped(new Tagged("FB", true)).supportsStructureKeyedVariables());
        assertFalse(wrapped(new Tagged("FB", false)).supportsStructureKeyedVariables());
        assertFalse(defineOnly().supportsStructureKeyedVariables());

        DefineXmlMetadataProvider p = wrapped(new Tagged("FB", true));
        assertTrue(p.isDomainCustom(Tagged.CUSTOM_DOMAIN));
        assertFalse(p.isDomainCustom("AE"));
        assertFalse(defineOnly().isDomainCustom(Tagged.CUSTOM_DOMAIN));
    }


    /** Without a fallback every forwarded accessor answers the "cannot answer" default. */
    @Test
    void defineProvider_withoutFallbackAnswersTheInterfaceDefaults()
    {
        DefineXmlMetadataProvider p = defineOnly();

        assertEquals(List.of(), p.getPublishedVariablesByName("AETERM"));
        assertEquals(List.of(), p.getRequiredVariables("AE"));
        assertEquals(List.of(), p.getExpectedVariables("AE"));
        assertEquals(List.of(), p.getPublishedCtPackages());
        assertEquals(List.of(), p.getCodelistAttribute("sdtmct-2024-09-27", "Term CCODE"));
        assertEquals(List.of(), p.getModelVariables("AE"));
        assertEquals(List.of(), p.getModelVariablesForClass("EVENTS"));
        assertEquals(List.of(), p.getCodelistsOfClass("QRS", "Instrument"));
        assertEquals(List.of(), p.getCodelistsOfInstrument("QRS", "Test Code", "PHQ-9"));
        assertEquals(List.of(), p.getBoundCtCodelists(), "no fallback: no bound CT");
        assertEquals(net.cumba.corej.core.exec.QualifierLabel.UNSERVABLE,
                p.getModelQualifierLabel("SEV"), "a Define-XML carries no model labels");
        assertEquals(net.cumba.corej.core.exec.QualifierName.UNSERVABLE,
                p.getModelQualifierName("Dose"), "nor their names");
        assertEquals(net.cumba.corej.core.exec.CodetableAnswer.NO_LOOKUP,
                p.getCodetableTerms("ONCOLOGY", "RS", List.of("RSCAT", "RSTESTCD"),
                        net.cumba.cdisc.metadata.store.CodetableRole.UNIT),
                "a Define-XML carries no codetables");
        assertEquals(net.cumba.corej.core.exec.ReferenceTermsAnswer.NO_STORE,
                p.getReferenceTerms("ISO3166-1-ALPHA3"), "nor reference lists");
        assertEquals(Map.of(), p.getCodelistCodeMap("AE", "AESEV"));
        assertEquals(Optional.empty(), p.getCodelist("C66769"));
        assertEquals(Optional.empty(), p.isCodelistExtensible("C66769"));
        assertEquals(Optional.empty(), p.isCodelistListExtensible(List.of("C66769")));
        assertEquals(net.cumba.corej.core.exec.CdashModel.NONE, p.cdashModel());
        // null, never an empty list or "": "no library behind this provider", not "publishes
        // nothing"
        assertNull(p.getStandardVariableNames());
        assertNull(p.getStandardDatasetNames());
        assertNull(p.getDatasetClass("AE"));
        assertNull(p.getDefineVersion());
        assertNull(p.getBoundDefineVersion(), "no ODM version and no fallback: nothing is known");
        assertNull(p.getStandard());
        assertNull(p.getStandardModelVariables(AE, NO_DATASETS));
        assertNull(p.getStandardModelVariablesDetailed(AE, NO_DATASETS));
        assertNull(p.getStandardModelVariablesForClass(AE, NO_DATASETS, "EVENTS"));
        assertNull(p.getStandardVariablesDetailed(AE, NO_DATASETS));
    }


    /**
     * Fix #119: the ODM's def:Class wins; an absent or EMPTY declaration defers to the fallback;
     * with neither the answer is {@code null}.
     */
    @Test
    void defineProvider_declaredClassIsTheOdmsThenTheFallbacks()
    {
        Tagged fb = new Tagged("FB", true);

        assertEquals("BASIC DATA STRUCTURE",
                new DefineXmlMetadataProvider(odm("BASIC DATA STRUCTURE", List.of()), fb)
                        .getDeclaredDatasetClass("ADLB"));
        assertEquals("BASIC DATA STRUCTURE",
                new DefineXmlMetadataProvider(odm("BASIC DATA STRUCTURE", List.of()), null)
                        .getDeclaredDatasetClass("ADLB"));
        assertEquals("FB:declared/ADLB", new DefineXmlMetadataProvider(odm("", List.of()), fb)
                .getDeclaredDatasetClass("ADLB"));
        assertEquals("FB:declared/ADLB", new DefineXmlMetadataProvider(odm(null, List.of()), fb)
                .getDeclaredDatasetClass("ADLB"));
        assertNull(new DefineXmlMetadataProvider(odm(null, List.of()), null)
                .getDeclaredDatasetClass("ADLB"));
        assertNull(new DefineXmlMetadataProvider(odm("", List.of()), null)
                .getDeclaredDatasetClass("ADLB"));
    }


    /** Fix #119: declared def:SubClass names from the ODM, else the fallback's, else empty. */
    @Test
    void defineProvider_declaredSubClassesAreTheOdmsThenTheFallbacks()
    {
        Tagged fb = new Tagged("FB", true);

        assertEquals(List.of("TIME TO EVENT"),
                new DefineXmlMetadataProvider(odm(null, List.of("TIME TO EVENT")), fb)
                        .getDeclaredSubClasses("ADTTE"));
        assertEquals(List.of("FB:subclasses/ADTTE"),
                new DefineXmlMetadataProvider(odm(null, List.of()), fb)
                        .getDeclaredSubClasses("ADTTE"));
        assertEquals(List.of(), new DefineXmlMetadataProvider(odm(null, List.of()), null)
                .getDeclaredSubClasses("ADTTE"));
    }


    /** The base answers every read the companion is not named for, with the call's arguments. */
    @Test
    void companionProvider_forwardsToTheBaseNotTheCompanion()
    {
        CompanionDomainsProvider p = new CompanionDomainsProvider(new Tagged("BASE", true),
                new Tagged("COMP", true));

        assertEquals("BASE:C66769", p.getCodelist("C66769").map(ICodeList::getName).orElseThrow());
        assertEquals(Optional.of(Boolean.TRUE), p.isCodelistListExtensible(List.of("BASE", "X")));
        assertEquals(Optional.of(Boolean.FALSE), p.isCodelistListExtensible(List.of("COMP")),
                "forwarded to the base, never answered by the companion");
        assertEquals("BASE", p.cdashModel().name(), "the base's CDASH Model");
        assertEquals(List.of("BASE:attr/sdtmct-2024-09-27/Codelist Value"),
                p.getCodelistAttribute("sdtmct-2024-09-27", "Codelist Value"));
        assertEquals(Map.of("BASE", "AE.AESEV"), p.getCodelistCodeMap("AE", "AESEV"));
        assertEquals(List.of("BASE:QRS/Instrument"), p.getCodelistsOfClass("QRS", "Instrument")
                .stream().map(ICodeList::getName).toList());
        assertEquals(List.of("BASE:bound"),
                p.getBoundCtCodelists().stream().map(ICodeList::getName).toList(),
                "U4 (P8): forwarded to the base");
        assertEquals(List.of("BASE:QRS/Test Code/PHQ-9"),
                p.getCodelistsOfInstrument("QRS", "Test Code", "PHQ-9").stream()
                        .map(ICodeList::getName).toList());
        assertEquals(new net.cumba.corej.core.exec.QualifierLabel.Label("BASE:SEV"),
                p.getModelQualifierLabel("SEV"));
        assertEquals(new net.cumba.corej.core.exec.QualifierName.Name("BASE:Dose"),
                p.getModelQualifierName("Dose"));
        assertEquals(codetableAnswer("BASE"), p.getCodetableTerms("ONCOLOGY", "RS",
                List.of("RSCAT", "RSTESTCD"), net.cumba.cdisc.metadata.store.CodetableRole.UNIT));
        assertEquals(net.cumba.corej.core.exec.ReferenceTermsAnswer.served(List.of("BASE", "LIST")),
                p.getReferenceTerms("LIST"), "ISO-D7: the reference lists are the base's");
        assertEquals("BASE:define-version", p.getDefineVersion());
        assertEquals("BASE:bound-define-version", p.getBoundDefineVersion(),
                "PLAN-engine-gap-define-version-accessor: the bound define's version, the base's");
        assertEquals(List.of("BASE:keys/AE"), p.getKeyVariables("AE"));
        assertEquals(List.of("BASE:no-data-datasets"), p.getNoDataDatasetNames(),
                "PLAN-engine-gap-define-has-no-data: the def:HasNoData definitions, the base's");
        assertEquals(List.of(Map.of("name", "BASE:model-variables/AE")), p.getModelVariables("AE"));
        assertEquals(List.of("BASE:ct-packages"), p.getPublishedCtPackages());
        assertEquals(List.of("BASE:standard-variables"), p.getStandardVariableNames());
        // ...while the two companion reads stay the companion's
        assertEquals(List.of("COMP:standard-datasets"), p.getStandardDatasetNames());
        assertEquals(List.of(new MetadataProvider.PublishedVariable("COMP:label/AETERM", "Char")),
                p.getPublishedVariablesByName("AETERM"));
    }


    /**
     * G-514 ({@code PLAN-corej-engine-cdash-codelist-synonyms} section 4 row 12, T7): the variable
     * map — the two term-list keys with the rest of the codelist family — reaches the caller whole
     * through the decorator; no {@code MetadataProvider} method was added for them, so a decorator
     * that copied only the keys it knew would drop them silently. Green at HEAD (whole-map
     * forwarding), a pin; PC6 proves it bites.
     */
    @Test
    void companionProvider_forwardsTheWholeVariableMapIncludingTheTermLists()
    {
        Map<String, String> attrs = Map.of("name", "AESEV", "codelist", "AESEV",
                "codelist_coded_values", "[\"MILD\"]", "codelist_extensible", "false",
                "codelist_term_synonyms", "[\"1\",\"Grade 1\"]", "codelist_term_pref_terms",
                "[\"Mild Adverse Event\"]");
        CompanionDomainsProvider p = new CompanionDomainsProvider(
                new net.cumba.corej.core.exec.StubMetadataProvider().variable("AE", attrs),
                new Tagged("COMP", true));
        assertEquals(attrs, p.getVariableMetadata("AE", "AESEV"));
    }

    static final class Tagged implements MetadataProvider
    {

        private final String tag;

        private final boolean structureKeyed;

        /** The one domain {@link #isDomainCustom} answers {@code true} for. */
        static final String CUSTOM_DOMAIN = "XX";

        Tagged(String aTag, boolean aStructureKeyed)
        {
            tag = aTag;
            structureKeyed = aStructureKeyed;
        }


        private List<String> list(String aWhat, Object... aArgs)
        {
            StringBuilder sb = new StringBuilder(tag).append(':').append(aWhat);
            for (Object a : aArgs)
            {
                sb.append('/').append(a);
            }
            return List.of(sb.toString());
        }


        private List<Map<String, String>> rows(String aWhat, Object... aArgs)
        {
            return List.of(Map.of("name", list(aWhat, aArgs).get(0)));
        }


        private static String nameOf(IDataTable aTable)
        {
            return aTable.getMetaData().getName();
        }


        /** The codelist this provider serves under {@code aName}, named after the tag. */
        ICodeList codelist(String aName)
        {
            return TestMetadataFixtures.codelist(tag + ":" + aName).build();
        }


        @Override
        public List<PublishedVariable> getPublishedVariablesByName(String variableName)
        {
            return List.of(new PublishedVariable(tag + ":label/" + variableName, "Char"));
        }


        @Override
        public Optional<ICodeList> getCodelist(String aCodelistName)
        {
            return Optional.of(codelist(aCodelistName));
        }


        @Override
        public List<String> getCodelistAttribute(String aCtPackageId, String aCtAttribute)
        {
            return list("attr", aCtPackageId, aCtAttribute);
        }


        @Override
        public Map<String, String> getCodelistCodeMap(String domain, String variable)
        {
            return Map.of(tag, domain + "." + variable);
        }


        @Override
        public List<ICodeList> getCodelistsOfClass(String aQrsClass, String aRole)
        {
            return List.of(codelist(aQrsClass + "/" + aRole));
        }


        @Override
        public List<ICodeList> getBoundCtCodelists()
        {
            return List.of(codelist("bound"));
        }


        @Override
        public List<ICodeList> getCodelistsOfInstrument(String aQrsClass, String aRole,
                String aCategoryValue)
        {
            return List.of(codelist(aQrsClass + "/" + aRole + "/" + aCategoryValue));
        }


        @Override
        public net.cumba.corej.core.exec.QualifierLabel getModelQualifierLabel(String aFragment)
        {
            return new net.cumba.corej.core.exec.QualifierLabel.Label(tag + ":" + aFragment);
        }


        @Override
        public net.cumba.corej.core.exec.QualifierName getModelQualifierName(String aLabel)
        {
            return new net.cumba.corej.core.exec.QualifierName.Name(tag + ":" + aLabel);
        }


        @Override
        public net.cumba.corej.core.exec.CodetableAnswer getCodetableTerms(String aCodetable,
                String aDomain, List<String> aKeyVariables,
                net.cumba.cdisc.metadata.store.CodetableRole aRole)
        {
            return new net.cumba.corej.core.exec.CodetableAnswer.Pairings(Map.of(
                    List.of(tag, aCodetable, aDomain, aRole.name()), List.copyOf(aKeyVariables)));
        }


        @Override
        public net.cumba.corej.core.exec.ReferenceTermsAnswer getReferenceTerms(String aList)
        {
            return net.cumba.corej.core.exec.ReferenceTermsAnswer.served(List.of(tag, aList));
        }


        @Override
        public String getDatasetClass(String aDomain)
        {
            return tag + ":class/" + aDomain;
        }


        @Override
        public String getDeclaredDatasetClass(String datasetName)
        {
            return tag + ":declared/" + datasetName;
        }


        @Override
        public List<String> getDeclaredSubClasses(String datasetName)
        {
            return list("subclasses", datasetName);
        }


        @Override
        public String getDefineVersion()
        {
            return tag + ":define-version";
        }


        @Override
        public String getBoundDefineVersion()
        {
            return tag + ":bound-define-version";
        }


        @Override
        public List<String> getRequiredVariables(String domain)
        {
            return list("required", domain);
        }


        @Override
        public List<String> getExpectedVariables(String domain)
        {
            return list("expected", domain);
        }


        @Override
        public boolean supportsStructureKeyedVariables()
        {
            return structureKeyed;
        }


        @Override
        public List<String> getColumnOrder(String domain)
        {
            return list("order", domain);
        }


        @Override
        public List<String> getKeyVariables(String domain)
        {
            return list("keys", domain);
        }


        @Override
        public List<String> getDatasetNames()
        {
            return list("datasets");
        }


        @Override
        public List<String> getNoDataDatasetNames()
        {
            return list("no-data-datasets");
        }


        @Override
        public List<String> getStandardVariableNames()
        {
            return list("standard-variables");
        }


        @Override
        public List<String> getStandardDatasetNames()
        {
            return list("standard-datasets");
        }


        @Override
        public boolean isDomainCustom(String domain)
        {
            return CUSTOM_DOMAIN.equals(domain);
        }


        @Override
        public List<String> getCodelistTerms(String codelistCode)
        {
            return list("terms", codelistCode);
        }


        @Override
        public Map<String, String> getVariableMetadata(String domain, String variable)
        {
            return Map.of("label", tag + ":" + domain + "." + variable);
        }


        @Override
        public List<Map<String, String>> getDomainVariables(String domain)
        {
            return rows("domain-variables", domain);
        }


        @Override
        public List<Map<String, String>> getModelVariables(String domain)
        {
            return rows("model-variables", domain);
        }


        @Override
        public List<Map<String, String>> getModelVariablesForClass(String aModelClass)
        {
            return rows("class-variables", aModelClass);
        }


        @Override
        public List<String> getPublishedCtPackages()
        {
            return list("ct-packages");
        }


        @Override
        public Map<String, String> getDatasetMetadata(String domain)
        {
            return Map.of("label", tag + ":" + domain);
        }


        @Override
        public Optional<Boolean> isCodelistExtensible(String codelistName)
        {
            return Optional.of(Boolean.FALSE);
        }


        /** A CDASH Model named by this provider's tag. */
        @Override
        public net.cumba.corej.core.exec.CdashModel cdashModel()
        {
            return net.cumba.corej.core.exec.CdashModel.of(tag, Map.of());
        }


        /** Answers {@code true} only for a list headed by this provider's own tag. */
        @Override
        public Optional<Boolean> isCodelistListExtensible(List<String> codelistNames)
        {
            return Optional.of(!codelistNames.isEmpty() && tag.equals(codelistNames.get(0)));
        }


        @Override
        public String getStandard()
        {
            return tag + ":standard";
        }


        @Override
        public List<String> getStandardModelVariables(IDataTable aTable, DatasetResolver aResolver)
        {
            return list("model-names", nameOf(aTable));
        }


        @Override
        public List<Map<String, String>> getStandardModelVariablesDetailed(IDataTable aTable,
                DatasetResolver aResolver)
        {
            return rows("model-detailed", nameOf(aTable));
        }


        @Override
        public List<Map<String, String>> getStandardModelVariablesForClass(IDataTable aTable,
                DatasetResolver aResolver, String aModelClass)
        {
            return rows("model-for-class", nameOf(aTable), aModelClass);
        }


        @Override
        public List<Map<String, String>> getStandardVariablesDetailed(IDataTable aTable,
                DatasetResolver aResolver)
        {
            return rows("standard-detailed", nameOf(aTable));
        }
    }
}
