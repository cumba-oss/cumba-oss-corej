package net.cumba.corej.core.metadata;

import static net.cumba.datatable.testkit.TestMetadataFixtures.column;
import static net.cumba.datatable.testkit.TestMetadataFixtures.lib;
import static net.cumba.datatable.testkit.TestMetadataFixtures.table;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredCodelist;
import net.cumba.cdisc.metadata.store.StoredCtPackage;
import net.cumba.cdisc.metadata.store.StoredDataStructure;
import net.cumba.cdisc.metadata.store.StoredDataset;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredTerm;
import net.cumba.cdisc.metadata.store.StoredVariable;
import net.cumba.cdisc.metadata.store.StoredVariableSet;
import net.cumba.cdisc.metadata.store.standards.AdamDataStructureDetector;
import net.cumba.cdisc.metadata.store.standards.DeclaredAdamProduct;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.IColumnMetadata;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * Pack CJ-2 W5 — the returned CONTENT of {@link MetadataLibraryProvider} reads whose survivors
 * showed that only size, emptiness or one happy path was asserted: the core filters, the ordinal
 * sort (including the absent / empty / non-numeric ordinal that sorts last), the FINDINGS ABOUT
 * merge without a {@code --TEST}, the ADaM detailed rows and their description, the column map's
 * format / mandatory, the CT attribute lists, the declared class, the curated class map's family,
 * and the two metadata-value readers. Synthetic stored products only (no CDISC Library content).
 */
class MetadataLibraryProviderResultContentTest
{

    private static StoredVariable var(String aName, String aOrdinal, String aCore)
    {
        return StoredVariable.builder().name(aName).label(aName + " label").ordinal(aOrdinal)
                .role("Topic").simpleDatatype("Char").core(aCore).build();
    }


    private static StoredClass klass(String aName, List<StoredVariable> aClassVariables,
            List<StoredDataset> aDatasets)
    {
        return new StoredClass(aName, aName, "1", aClassVariables, aDatasets, null, List.of(),
                List.of(), List.of());
    }


    private static StoredDataset dataset(String aName, List<StoredVariable> aVariables)
    {
        return new StoredDataset(aName, aName + " dataset", "1", "", aVariables, null, null);
    }


    private static MetadataLibraryProvider sdtm(StoredProduct aProduct)
    {
        return MetadataLibraryProvider.forStoredSdtm(lib("study").build(), aProduct, null, "sdtmig",
                "3-4", null, null, null);
    }


    /**
     * A non-detectable-class IG dataset, its variables given out of ordinal order: numeric ordinals
     * 2 / 1 / 3, and three that sort LAST in input order — an absent, a non-numeric and an empty
     * ordinal.
     */
    private static StoredProduct trialDesignProduct()
    {
        StoredDataset ta = dataset("TA",
                List.of(var("ARM", "2", "Req"), var("TANOORD", null, "Perm"),
                        var("ARMCD", "1", "Req"), var("TABAD", "x", "Exp"), var("ETCD", "3", "Exp"),
                        var("TAEMPTY", "", "Perm")));
        return StoredProduct.builder().key("standards/sdtmig/3-4").name("SDTMIG").version("3-4")
                .classes(List.of(klass("Trial Design", List.of(), List.of(ta)))).build();
    }


    @Test
    void productBackedColumnOrderSortsByOrdinalWithUnorderableOrdinalsLast()
    {
        assertEquals(List.of("ARMCD", "ARM", "ETCD", "TANOORD", "TABAD", "TAEMPTY"),
                sdtm(trialDesignProduct()).getColumnOrder("TA"));
    }


    @Test
    void productBackedCoreFiltersKeepExactlyTheirCores()
    {
        MetadataLibraryProvider provider = sdtm(trialDesignProduct());

        assertEquals(List.of("ARMCD", "ARM"), provider.getRequiredVariables("TA"));
        assertEquals(List.of("ARMCD", "ARM", "ETCD", "TABAD"), provider.getExpectedVariables("TA"),
                "Req and Exp, never Perm");
    }


    /**
     * A FINDINGS ABOUT class whose FINDINGS class carries no {@code --TEST}: the FINDINGS class
     * variables (ordinal-sorted) are simply followed by the FINDINGS ABOUT ones.
     */
    @Test
    void findingsAboutWithoutATestVariableConcatenatesTheFindingsClassVariables()
    {
        StoredVariable obj = StoredVariable.builder().name("--OBJ").label("Object").ordinal("1")
                .role("Synonym Qualifier").simpleDatatype("Char").core("Req").build();
        StoredVariable orres = StoredVariable.builder().name("--ORRES").label("Result").ordinal("2")
                .role("Result Qualifier").simpleDatatype("Char").core("Exp").build();
        StoredVariable testcd = StoredVariable.builder().name("--TESTCD").label("Short Name")
                .ordinal("1").role("Topic").simpleDatatype("Char").core("Req").build();
        StoredProduct product = StoredProduct.builder().key("standards/sdtmig/3-4").name("SDTMIG")
                .version("3-4")
                .classes(List.of(klass("Findings", List.of(orres, testcd), List.of()),
                        klass("Findings About", List.of(obj), List.of(dataset("FA", List.of())))))
                .build();

        assertEquals(List.of("FATESTCD", "FAORRES", "FAOBJ"), sdtm(product).getColumnOrder("FA"));
    }

    private static final String ADAMIG = "standards/adam/adamig-1-3";

    private static StoredProduct adslProduct()
    {
        StoredVariable trtp = StoredVariable.builder().name("TRTP").label("Planned Treatment")
                .ordinal("2").simpleDatatype("Char").core("Req").description("ADaM description")
                .build();
        StoredVariable studyid = StoredVariable.builder().name("STUDYID").label("Study Identifier")
                .ordinal("1").simpleDatatype("Char").core("Req").build();
        return StoredProduct
                .builder().key(ADAMIG).name("ADaMIG").version(
                        "1-3")
                .dataStructures(List.of(new StoredDataStructure("ADSL", "Subject Level", "1",
                        "ADSL", null, List.of(new StoredVariableSet("Identifiers", "Identifiers",
                                "1", List.of(trtp, studyid), null)),
                        null)))
                .build();
    }


    private static MetadataLibraryProvider adam(IMetadataLibrary aLibrary)
    {
        return new MetadataLibraryProvider(aLibrary,
                List.of(new DeclaredAdamProduct(ADAMIG, adslProduct())), "adamig", "1-3");
    }


    @Test
    void adamStandardVariablesDetailedAreTheStructuresRowsInOrdinalOrder()
    {
        IDataTable adsl = MockTable.of().col("STUDYID", "S1").name("ADSL").build();

        assertEquals(List.of(
                Map.of("name", "STUDYID", "core", "Req", "simpleDatatype", "Char", "label",
                        "Study Identifier", "ordinal", "1"),
                Map.of("name", "TRTP", "core", "Req", "simpleDatatype", "Char", "label",
                        "Planned Treatment", "ordinal", "2", "description", "ADaM description")),
                adam(lib("study").build()).getStandardVariablesDetailed(adsl, null));
    }


    /**
     * The first declared product's structure is served from the library view, whose columns carry
     * no description: the stored variable's description is laid onto the view row.
     */
    @Test
    void structureKeyedReadFromTheLibraryViewCarriesTheStoredDescription()
    {
        IMetadataLibrary view = lib("adamig")
                .table(table("ADSL").column(column("TRTP", 0, DataValueType.STRING)
                        .label("Planned Treatment").core("Req").build()).build())
                .build();
        IDataTable adsl = MockTable.of().col("TRTP", "A").name("ADSL").build();

        Map<String, String> trtp = adam(view).getVariableMetadata(adsl,
                List.of(AdamDataStructureDetector.ADSL), List.of(), "ADSL", "TRTP");

        assertEquals("ADaM description", trtp.get("description"));
        assertEquals("Planned Treatment", trtp.get("label"));
    }

    /** A column whose display format the fixture builder cannot set. */
    private record FormattedColumn(IColumnMetadata base, String format) implements IColumnMetadata
    {

        @Override
        public String getName()
        {
            return base.getName();
        }


        @Override
        public String getLabel()
        {
            return base.getLabel();
        }


        @Override
        public String getDisplayFormat()
        {
            return format;
        }


        @Override
        public int getIndex()
        {
            return base.getIndex();
        }


        @Override
        public DataValueType getType()
        {
            return base.getType();
        }


        @Override
        public int getLength()
        {
            return base.getLength();
        }


        @Override
        public String getNativeType()
        {
            return base.getNativeType();
        }


        @Override
        public int getKeySequence()
        {
            return base.getKeySequence();
        }


        @Override
        public boolean isByGroup()
        {
            return base.isByGroup();
        }


        @Override
        public Set<String> getMetaKeys()
        {
            return base.getMetaKeys();
        }


        @Override
        public Optional<Object> getMetaValue(String aKey)
        {
            return base.getMetaValue(aKey);
        }
    }

    @Test
    void columnMapCarriesTheDisplayFormatAndMandatory()
    {
        IColumnMetadata studyid = new FormattedColumn(column("STUDYID", 0, DataValueType.STRING)
                .label("Study Identifier").meta("Mandatory", "Yes").build(), "$12.");
        MetadataLibraryProvider provider = new MetadataLibraryProvider(
                lib("study").table(table("DM").column(studyid).build()).build());

        assertEquals(
                List.of(Map.of("name", "STUDYID", "label", "Study Identifier", "simpleDatatype",
                        "Char", "ordinal", "0", "format", "$12.", "mandatory", "Yes")),
                provider.getDomainVariables("DM"));
    }


    @Test
    void modelVariablesAreTheTablesMapEntriesStringified()
    {
        IMetadataLibrary library = lib("study")
                .table(table("AE")
                        .meta(MetadataKeys.MODEL_VARIABLES,
                                List.of(Map.of("name", "AETERM", "ordinal", 0), "not a map"))
                        .build())
                .build();

        assertEquals(List.of(Map.of("name", "AETERM", "ordinal", "0")),
                new MetadataLibraryProvider(library).getModelVariables("AE"));
    }


    @Test
    void ctAttributeListsAreDistinctAndDropAbsentAndEmptyValues()
    {
        StoredCodelist sev = new StoredCodelist("AESEV", "C66769", "Severity", "Severity", null,
                null, Boolean.FALSE,
                List.of(new StoredTerm("MILD", "C1", "Mild", null, null),
                        new StoredTerm("SEVERE", "C2", "Severe", null, null),
                        new StoredTerm("SLIGHT", "C3", "Mild", null, null),
                        new StoredTerm("", "C4", "", null, null),
                        new StoredTerm("NONE", "C5", null, null, null)));
        MetadataLibraryProvider provider = MetadataLibraryProvider.forStoredSdtm(
                lib("study").build(), null, null, "sdtmig", "3-4", "sdtmct-x",
                new StoredCtPackage("sdtmct-x", List.of(sev)), null);

        assertEquals(List.of("Mild", "Severe"),
                provider.getCodelistAttribute("sdtmct-x", "Term Preferred Term"));
        assertEquals(List.of("MILD", "SEVERE", "SLIGHT", "NONE"),
                provider.getCodelistAttribute("sdtmct-x", "Term Submission Value"));
    }


    @Test
    void declaredDatasetClassIsTheNonEmptyDeclaredClass()
    {
        MetadataLibraryProvider provider = new MetadataLibraryProvider(
                lib("define").table(table("AE").className("EVENTS").build())
                        .table(table("CM").className("").build()).build());

        assertEquals("EVENTS", provider.getDeclaredDatasetClass("AE"));
        assertNull(provider.getDeclaredDatasetClass("CM"), "an empty declared class is none");
        assertNull(provider.getDeclaredDatasetClass("XX"));
    }


    /**
     * The curated class map is read in the provider's own standard family only: under SDTM a
     * SEND-only domain ({@code BW}) has no curated class, under SEND an SDTM-only one ({@code AE})
     * has none — while each family answers its own.
     */
    @Test
    void curatedClassFallbackIsReadInTheStandardsOwnFamily()
    {
        MetadataLibraryProvider sdtmig = new MetadataLibraryProvider(
                lib("study").meta(MetadataKeys.STANDARD_NAME, "sdtmig").build());
        MetadataLibraryProvider sendig = new MetadataLibraryProvider(
                lib("study").meta(MetadataKeys.STANDARD_NAME, "sendig").build());

        assertNull(sdtmig.getDatasetClass("BW"), "BW is SEND-only");
        assertEquals("EVENTS", sdtmig.getDatasetClass("AE"));
        assertNull(sendig.getDatasetClass("AE"), "AE is SDTM-only");
        assertEquals("FINDINGS", sendig.getDatasetClass("BW"));
    }


    @Test
    void anEmptyStandardNameIsNoStandard()
    {
        assertNull(new MetadataLibraryProvider(
                lib("study").meta(MetadataKeys.STANDARD_NAME, "").build()).getStandard());
    }


    @Test
    void aStringCustomDomainFlagIsReadBothWays()
    {
        MetadataLibraryProvider provider = new MetadataLibraryProvider(lib("study")
                .table(table("XA").meta(MetadataKeys.IS_CUSTOM_DOMAIN, "true").build())
                .table(table("XB").meta(MetadataKeys.IS_CUSTOM_DOMAIN, "false").build()).build());

        assertTrue(provider.isDomainCustom("XA"));
        assertFalse(provider.isDomainCustom("XB"));
    }
}
