package net.cumba.corej.core.metadata;

import static net.cumba.datatable.testkit.TestMetadataFixtures.column;
import static net.cumba.datatable.testkit.TestMetadataFixtures.lib;
import static net.cumba.datatable.testkit.TestMetadataFixtures.table;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.cumba.cdisc.library.api.model.adam.AdamProduct;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.web.api.dev.MapResource;
import org.junit.jupiter.api.Test;

/**
 * {@link MetadataLibraryProvider}'s ADaM walk reads a dataset's class from the study's metadata
 * library: {@code ADXX}, no structure of its own name, is walked through the structure its declared
 * class {@code OCCURRENCE DATA STRUCTURE} resolves to; the same dataset without a declared class
 * resolves to no structure.
 */
class MetadataLibraryProviderAdamClassTest
{

    private static Map<String, Object> adamVar(String name, String ordinal)
    {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("name", name);
        v.put("label", name);
        v.put("ordinal", ordinal);
        v.put("simpleDatatype", "Char");
        v.put("core", "Req");
        return v;
    }


    private static MetadataLibraryProvider provider(boolean aDeclaredClass)
    {
        Map<String, Object> set = new LinkedHashMap<>();
        set.put("name", "Variables");
        set.put("ordinal", "1");
        set.put("analysisVariables", List.of(adamVar("USUBJID", "1"), adamVar("CMTRT", "2")));
        Map<String, Object> ds = new LinkedHashMap<>();
        ds.put("name", "OCCDS");
        ds.put("label", "OCCDS");
        ds.put("class", "OCCURRENCE DATA STRUCTURE");
        ds.put("analysisVariableSets", List.of(set));
        Map<String, Object> product = new LinkedHashMap<>();
        product.put("name", "adam-occds");
        product.put("version", "1-1");
        product.put("dataStructures", List.of(ds));
        AdamProduct adam = MapResource.of(product, AdamProduct.class);
        var adxx = table("ADXX").column(column("USUBJID", 0, DataValueType.STRING).build());
        if (aDeclaredClass)
        {
            adxx = adxx.className("OCCURRENCE DATA STRUCTURE");
        }
        return new MetadataLibraryProvider(lib("study").table(adxx.build()).build(),
                List.of(ApiModelLibraries.declared("standards/adam/adam-occds-1-1", adam)),
                "adamig", "1-3");
    }


    @Test
    void theDeclaredClassGovernsTheAdamWalk()
    {
        IDataTable data = MockTable.of().name("ADXX").col("USUBJID", "S1").build();
        assertEquals(List.of("USUBJID", "CMTRT"),
                provider(true).getStandardModelVariables(data, null));
        assertEquals(List.of(), provider(false).getStandardModelVariables(data, null));
    }
}
