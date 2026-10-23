package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Map;
import net.cumba.datatable.DataTableColumnMeta;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.impl.CachedDataTableColumn;
import net.cumba.datatable.impl.ColumnCachedDataTable;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * {@link VariableMetadataResult} — the {@code "*"} scan's first-match order and the rendering. Real
 * tables ({@link RealTables}) only.
 */
class VariableMetadataResultTest
{

    /**
     * CJ-2 W5 (SIDEFX): the {@code "*"} scan visits the datasets shortest name first, then
     * alphabetically, whatever order the inventory lists them in — so the SDTM copy of a shared
     * variable ({@code AE.AESEQ}) wins over its ADaM counterpart ({@code ADAE.AESEQ}), and of two
     * names of one length the alphabetically first wins.
     */
    @Test
    void theWildcardScanVisitsShortestNameFirstThenAlphabetically()
    {
        IDataTable adae = RealTables.of("ADAE").lng("AESEQ", 1L).build();
        IDataTable lb = RealTables.of("LB").lng("LBTEST", 1L).build();
        IDataTable ae = RealTables.of("AE").str("AESEQ", "1").str("LBTEST", "y").build();
        // the inventory order is the reverse of the scan order
        DatasetResolver.WithInventory inventory = RealTables.inventoryOf(adae, lb, ae);

        VariableMetadataResult types = VariableMetadataResult.build(inventory, "*", "data_type",
                null);

        assertEquals("Char", types.getForVariable("AESEQ"), "AE (2 letters) before ADAE (4)");
        assertEquals("Char", types.getForVariable("LBTEST"),
                "AE before LB: one length, alphabetical");
    }


    /** The primary dataset is skipped by the scan, so the next one in scan order answers. */
    @Test
    void theWildcardScanSkipsThePrimaryDataset()
    {
        IDataTable adae = RealTables.of("ADAE").lng("AESEQ", 1L).build();
        IDataTable ae = RealTables.of("AE").str("AESEQ", "1").build();

        VariableMetadataResult types = VariableMetadataResult
                .build(RealTables.inventoryOf(ae, adae), "*", "data_type", "ae");

        assertEquals("Num", types.getForVariable("AESEQ"));
        assertNull(types.getForVariable("NOPE"));
    }


    /** CJ-2 W5 (EQ): the rendering names the variable count. */
    @Test
    void toStringNamesTheVariableCount()
    {
        assertEquals("VariableMetadataResult[2 variables]",
                new VariableMetadataResult(Map.of("AETERM", "Term", "AESEV", "Severity"))
                        .toString());
        assertEquals("VariableMetadataResult[0 variables]",
                new VariableMetadataResult(Map.of(), "label").toString());
        assertEquals("VariableMetadataResult[1 variables]",
                VariableMetadataResult.build(
                        RealTables.inventoryOf(RealTables.of("DM")
                                .typed("ARM", DataValueType.STRING, "A").build()),
                        "DM", "label", null).toString());
    }


    /**
     * CJ-2 W5 (RETVAL): no resolver, no dataset name, or a {@code "*"} scan over a resolver that
     * cannot enumerate datasets answers the EMPTY result for the attribute asked — never no result:
     * every variable then reads the attribute's typed default.
     */
    @Test
    void anUnanswerableRequestIsTheEmptyResultOfItsAttribute()
    {
        IDataTable dm = RealTables.of("DM").str("ARM", "A").build();
        DatasetResolver exactOnly = name -> "DM".equals(name) ? dm : null;
        for (VariableMetadataResult empty : java.util.List.of(
                VariableMetadataResult.build(null, "DM", "length", null),
                VariableMetadataResult.build(RealTables.inventoryOf(dm), null, "length", null),
                VariableMetadataResult.build(exactOnly, "*", "length", null)))
        {
            assertNull(empty.getForVariable("ARM"));
            assertEquals("VariableMetadataResult[0 variables]", empty.toString());
            assertEquals(new VariableMetadataResult(Map.of(), "length").defaultValue(),
                    empty.defaultValue(), "the length attribute's default, not the label's");
        }
        assertEquals("ARM",
                VariableMetadataResult.build(exactOnly, "DM", "label", null).getForVariable("ARM"),
                "the control: the concrete name resolves");
    }


    /**
     * CJ-2 W7 (BOUND): a declared length is answered as its text, and a length of 0 (none declared)
     * is no answer at all — never the text {@code "0"}.
     */
    @Test
    void aZeroLengthIsNoLength()
    {
        CachedDataTableColumn term = new CachedDataTableColumn(0, DataValueType.STRING);
        term.addElement("x");
        term.complete();
        CachedDataTableColumn decod = new CachedDataTableColumn(1, DataValueType.STRING);
        decod.addElement("y");
        decod.complete();
        DataTableColumnMeta[] metas =
        {
                DataTableColumnMeta.builder().index(0).name("AETERM").label("AETERM")
                        .type(DataValueType.STRING).length(8).build(),
                DataTableColumnMeta.builder().index(1).name("AEDECOD").label("AEDECOD")
                        .type(DataValueType.STRING).length(0).build()
        };
        IDataTable ae = new ColumnCachedDataTable(DataTableMeta.builder().name("AE").label("AE")
                .columns(metas).rowCount(1).totalRowCount(1).build(), new CachedDataTableColumn[]
        {
                term, decod
        });
        VariableMetadataResult lengths = VariableMetadataResult.build(RealTables.inventoryOf(ae),
                "AE", "length", null);
        assertEquals("8", lengths.getForVariable("AETERM"));
        assertNull(lengths.getForVariable("AEDECOD"), "a zero length is none");
    }
}
