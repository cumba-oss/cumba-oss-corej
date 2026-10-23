package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.List;
import net.cumba.datatable.DataTableMeta;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 W5 (BOOLRET): {@link AdamStructureContext#detectMemoised}'s one-entry memo answers only for
 * the very providers it was computed with — a second provider instance declaring something else is
 * a miss, and its own declaration answers.
 */
class AdamStructureContextMemoTest
{

    private static DataTableMeta adlbc()
    {
        return RealTables.of("ADLBC").str("STUDYID", "S1").str("USUBJID", "01").str("PARAMCD", "P1")
                .str("AVAL", "1").build().getMetaData();
    }


    @Test
    void anotherLibraryProviderIsAMemoMiss()
    {
        DataTableMeta meta = adlbc();
        MetadataProvider declaring = new StubMetadataProvider().declares("ADLBC",
                "BASIC DATA STRUCTURE", "TIME-TO-EVENT");
        MetadataProvider silent = new StubMetadataProvider();
        List<String> structures = AdamStructureContext.detectAll(meta, null, silent);
        AdamStructureContext.Detected expected = new AdamStructureContext.Detected(structures,
                AdamStructureContext.detectSubclasses(meta, null, silent, structures));
        AdamStructureContext.Detected first = AdamStructureContext.detectMemoised(meta, null,
                declaring);
        assertNotEquals(expected, first, "premise: the two providers answer differently");
        assertEquals(expected, AdamStructureContext.detectMemoised(meta, null, silent));
        assertEquals(first, AdamStructureContext.detectMemoised(meta, null, declaring),
                "and back: the memo holds the last provider only");
    }


    @Test
    void anotherDefineProviderIsAMemoMissToo()
    {
        DataTableMeta meta = adlbc();
        MetadataProvider declaring = new StubMetadataProvider().declares("ADLBC",
                "BASIC DATA STRUCTURE", "TIME-TO-EVENT");
        AdamStructureContext.Detected withDefine = AdamStructureContext.detectMemoised(meta,
                declaring, null);
        AdamStructureContext.Detected without = AdamStructureContext.detectMemoised(meta, null,
                null);
        List<String> structures = AdamStructureContext.detectAll(meta, null, null);
        assertEquals(
                new AdamStructureContext.Detected(structures,
                        AdamStructureContext.detectSubclasses(meta, null, null, structures)),
                without);
        assertNotEquals(withDefine, without, "a dropped define is a different question");
    }
}
