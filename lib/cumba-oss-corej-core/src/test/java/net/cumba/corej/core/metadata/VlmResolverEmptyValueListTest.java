package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;
import net.cumba.cdisc.define.ItemDef;
import net.cumba.cdisc.define.ItemGroupDef;
import net.cumba.cdisc.define.ItemRef;
import net.cumba.cdisc.define.MetaDataVersion;
import net.cumba.cdisc.define.ValueListDef;
import net.cumba.cdisc.define.ValueListRef;
import net.cumba.datatable.ValueLevelCell;
import net.cumba.datatable.ValueLevelReader;
import org.junit.jupiter.api.Test;

/**
 * {@link VlmResolver} over a column whose ValueListDef holds no ItemRef: the column HAS a value
 * list ({@link VlmResolver#lookup} answers it, empty), and no record matches it.
 */
class VlmResolverEmptyValueListTest
{

    @Test
    void aValueListWithoutItemRefsIsAnEmptyCompiledList()
    {
        ItemDef lbstresc = ItemDef.builder().oid("IT.LBSTRESC").name("LBSTRESC").dataType("text")
                .valueListRef(ValueListRef.builder().valueListOID("VL.LBSTRESC").build()).build();
        ValueListDef empty = ValueListDef.builder().oid("VL.LBSTRESC").build();
        ItemGroupDef lb = ItemGroupDef.builder().oid("IG.LB").name("LB").domain("LB")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.LBSTRESC").build())).build();
        MetaDataVersion mdv = MetaDataVersion.builder().itemGroupDefs(List.of(lb))
                .itemDefs(List.of(lbstresc)).valueListDefs(List.of(empty)).build();
        VlmResolver r = VlmResolver.from(mdv);
        assertNotNull(r);
        VlmResolver.CompiledValueList list = r.lookup("LB", "LBSTRESC");
        assertNotNull(list, "the column has a value list");
        assertEquals(List.of(), r.compiled("LB", "LBSTRESC"));
        assertNull(r.resolve("LB", "LBSTRESC", cells(Map.of("LBTESTCD", "GLUC")), 0));
        assertNull(r.lookup("LB", "LBTESTCD"), "a column without a value list has none");
    }


    /** A row of present texts as a value-level cell reader; any other name is an absent column. */
    private static ValueLevelReader cells(Map<String, String> aRow)
    {
        return new ValueLevelReader()
        {

            @Override
            public ValueLevelCell cell(String aVariable, int aIndex)
            {
                return aRow.containsKey(aVariable) ? ValueLevelCell.State.TEXT
                        : ValueLevelCell.State.ABSENT;
            }


            @Override
            public String text(String aVariable, int aIndex)
            {
                return aRow.getOrDefault(aVariable, "");
            }
        };
    }
}
