package net.cumba.corej.core.metadata;

import static net.cumba.datatable.testkit.TestMetadataFixtures.column;
import static net.cumba.datatable.testkit.TestMetadataFixtures.lib;
import static net.cumba.datatable.testkit.TestMetadataFixtures.table;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.cumba.cdisc.library.api.model.adam.AdamProduct;
import net.cumba.cdisc.metadata.store.StoredDataStructure;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredVariable;
import net.cumba.cdisc.metadata.store.StoredVariableSet;
import net.cumba.cdisc.metadata.store.standards.AdamDataStructureDetector;
import net.cumba.cdisc.metadata.store.standards.AdamSubclassDetector;
import net.cumba.cdisc.metadata.store.standards.DeclaredAdamProducts;
import net.cumba.cdisc.metadata.store.standards.UnmappedMetadataProductException;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.web.api.dev.MapResource;
import org.junit.jupiter.api.Test;

/**
 * ADaM legs of {@link MetadataLibraryProvider} no other core test reaches with the subclass in play
 * (CJ-2 W6 lane V, NULL / NULLEMPTY rows of {@code governingStructures}, {@code adamCandidates} and
 * {@code canonicalStructureToken}): the dataset's subclass decides the governing structure of the
 * structure-keyed column order and variable read, and a structure published with a blank class maps
 * to no token.
 */
class MetadataLibraryProviderAdamReachTest
{

    private static final String OCCDS = AdamDataStructureDetector.OCCDS;

    private static final String AE = AdamSubclassDetector.ADVERSE_EVENT;

    private static Map<String, Object> adamVar(String name, String ordinal, String core)
    {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("name", name);
        v.put("label", name);
        v.put("ordinal", ordinal);
        v.put("simpleDatatype", "Char");
        v.put("core", core);
        return v;
    }


    private static Map<String, Object> structure(String name, String className, String subClass,
            List<Map<String, Object>> vars)
    {
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("name", "Variables");
        set.put("ordinal", "1");
        set.put("analysisVariables", vars);
        Map<String, Object> ds = new LinkedHashMap<>();
        ds.put("name", name);
        ds.put("label", name);
        ds.put("class", className);
        if (subClass != null)
        {
            ds.put("subClass", subClass);
        }
        ds.put("analysisVariableSets", List.of(set));
        return ds;
    }


    /** A base OCCDS and its AE specialisation, which orders and grades two names differently. */
    private static MetadataLibraryProvider occds()
    {
        Map<String, Object> product = new LinkedHashMap<>();
        product.put("name", "adam-occds");
        product.put("version", "1-1");
        product.put("dataStructures", List.of(
                structure("OCCDS", "OCCURRENCE DATA STRUCTURE", null,
                        List.of(adamVar("USUBJID", "1", "Req"), adamVar("CMTRT", "2", "Req"),
                                adamVar("ONTRTFL", "3", "Cond"))),
                structure("AE", "OCCURRENCE DATA STRUCTURE", AE,
                        List.of(adamVar("USUBJID", "1", "Req"), adamVar("ONTRTFL", "2", "Perm"),
                                adamVar("AEDECOD", "3", "Req")))));
        AdamProduct adam = MapResource.of(product, AdamProduct.class);
        return new MetadataLibraryProvider(
                lib("study")
                        .table(table("ADAE")
                                .column(column("USUBJID", 0, DataValueType.STRING).build()).build())
                        .build(),
                List.of(ApiModelLibraries.declared("standards/adam/adam-occds-1-1", adam)),
                "adamig", "1-3");
    }


    @Test
    void columnOrderForStructures_isGovernedByTheSubclassFirst()
    {
        MetadataLibraryProvider p = occds();
        assertEquals(List.of("USUBJID", "ONTRTFL", "AEDECOD", "CMTRT"),
                p.getColumnOrderForStructures(List.of(OCCDS), List.of(AE), "ADAE"));
        assertEquals(List.of("USUBJID", "CMTRT", "ONTRTFL"),
                p.getColumnOrderForStructures(List.of(OCCDS), List.of(), "ADAE"));
        assertEquals(List.of("USUBJID", "CMTRT", "ONTRTFL"),
                p.getColumnOrderForStructures(List.of(OCCDS), null, "ADAE"),
                "no subclass list is no subclass");
    }


    @Test
    void structureKeyedVariableRead_takesTheSubclassStructuresAnswer()
    {
        MetadataLibraryProvider p = occds();
        IDataTable adae = MockTable.of().col("USUBJID", "S1").col("ONTRTFL", "Y").name("ADAE")
                .build();
        assertEquals("Perm",
                p.getVariableMetadata(adae, List.of(OCCDS), List.of(AE), "ADAE", "ONTRTFL")
                        .get("core"));
        assertEquals("Cond",
                p.getVariableMetadata(adae, List.of(OCCDS), List.of(), "ADAE", "ONTRTFL")
                        .get("core"));
        assertEquals("Cond",
                p.getVariableMetadata(adae, List.of(OCCDS), null, "ADAE", "ONTRTFL").get("core"),
                "no subclass list is no subclass");
    }


    /** §6b: a structure whose published class is blank maps to no token, so it is unmapped. */
    @Test
    void aStructureWithABlankClassMapsToNoToken()
    {
        String key = "standards/adam/adam-blank-1-0";
        StoredVariable v = StoredVariable.builder().name("USUBJID")
                .label("Unique Subject Identifier").ordinal("1").core("Req").simpleDatatype("Char")
                .build();
        StoredProduct blank = StoredProduct
                .builder().key(key).name(key).version(
                        "x")
                .dataStructures(List.of(new StoredDataStructure("BLANK", "BLANK", "1", " ", null,
                        List.of(new StoredVariableSet("Identifier", "Identifier Variables", "1",
                                List.of(v), null)),
                        null)))
                .build();
        UnmappedMetadataProductException e = assertThrows(UnmappedMetadataProductException.class,
                () -> DeclaredAdamProducts.assemble("adamig", "1-3", List.of(key), _ -> blank));
        assertEquals(new UnmappedMetadataProductException(key, List.of("BLANK")).getMessage(),
                e.getMessage());
    }
}
