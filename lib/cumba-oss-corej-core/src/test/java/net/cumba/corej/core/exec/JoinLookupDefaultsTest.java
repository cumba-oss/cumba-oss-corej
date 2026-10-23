package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.DataValueType;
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
            public String lookup(IDataTable primaryTable, long row, String columnName)
            {
                return "";
            }


            @Override
            public String getDatasetName()
            {
                return "XX";
            }
        };
        assertEquals(DataValueType.MISSING, bare.declaredTypeOf("VAL"));
    }
}
