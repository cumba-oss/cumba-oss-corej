package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 W5 (RETVAL): the {@link JoinLookup} SPI default a hand-built lookup inherits — a lookup
 * without type knowledge declares {@code MISSING} ("unknown", never {@code STRING}), so the
 * column-type gate does not judge it.
 */
class JoinLookupDefaultsTest
{

    @Test
    void aLookupWithoutTypeKnowledgeDeclaresMissing()
    {
        JoinLookup bare = new JoinLookup()
        {

            @Override
            public IDataValue lookupValue(IDataTable primaryTable, long row, String columnName,
                    boolean numericExpected)
            {
                return TextJoinLookups.cell("");
            }


            @Override
            public String getDatasetName()
            {
                return "XX";
            }
        };
        assertEquals(DataValueType.MISSING, bare.declaredTypeOf("VAL"));
    }


    /**
     * CJ-2 W6 (NC-METHOD): the remaining SPI defaults a lookup without source knowledge inherits —
     * no declared encoding ({@code null}, never a blank charset name), a column reader that answers
     * exactly {@code lookupValue}, and a source column never claimed blank.
     */
    @Test
    void aLookupWithoutSourceKnowledgeInheritsTheNeutralDefaults()
    {
        JoinLookup bare = new JoinLookup()
        {

            @Override
            public IDataValue lookupValue(IDataTable primaryTable, long row, String columnName,
                    boolean numericExpected)
            {
                return TextJoinLookups.cell(columnName + row);
            }


            @Override
            public String getDatasetName()
            {
                return "XX";
            }
        };
        IDataTable primary = RealTables.of("AE").str("USUBJID", "S1", "S2").build();
        org.junit.jupiter.api.Assertions.assertNull(bare.declaredEncoding());
        java.util.function.LongFunction<net.cumba.datatable.values.IDataValue> reader = bare
                .columnReader(primary, "VAL", false);
        assertEquals("VAL1", reader.apply(1).getValueAsString());
        assertEquals(bare.lookupValue(primary, 0, "VAL", false).getValueAsString(),
                reader.apply(0).getValueAsString());
        org.junit.jupiter.api.Assertions.assertFalse(bare.sourceColumnIsBlank("VAL"));
    }
}
