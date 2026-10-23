package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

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


    private static DataTableMeta adsl()
    {
        return RealTables.of("ADSL").str("STUDYID", "S1").str("USUBJID", "01").build()
                .getMetaData();
    }


    private static AdamStructureContext.Detected expected(DataTableMeta meta,
            MetadataProvider define, MetadataProvider library)
    {
        List<String> structures = AdamStructureContext.detectAll(meta, define, library);
        return new AdamStructureContext.Detected(structures,
                AdamStructureContext.detectSubclasses(meta, define, library, structures));
    }


    /**
     * CJ-2 W6 (PERF / NULL): a thread that never asked holds no memo — its first question is
     * computed, not read from another thread's entry.
     */
    @Test
    void aFreshThreadComputesItsFirstAnswer() throws Exception
    {
        DataTableMeta meta = adlbc();
        MetadataProvider declaring = new StubMetadataProvider().declares("ADLBC",
                "BASIC DATA STRUCTURE", "TIME-TO-EVENT");
        java.util.concurrent.atomic.AtomicReference<Object> answer = new java.util.concurrent.atomic.AtomicReference<>();
        Thread fresh = new Thread(() ->
        {
            try
            {
                answer.set(AdamStructureContext.detectMemoised(meta, null, declaring));
            }
            catch (RuntimeException e)
            {
                answer.set(e);
            }
        });
        fresh.start();
        fresh.join();
        assertEquals(expected(meta, null, declaring), answer.get());
    }


    /**
     * CJ-2 W6 (NULL / LOGIC): the same question asked twice is answered from the memo — the very
     * instance — for every provider shape, a missing provider on either side included.
     */
    @Test
    void theSameQuestionIsAnsweredFromTheMemo()
    {
        DataTableMeta meta = adlbc();
        MetadataProvider define = new StubMetadataProvider().declares("ADLBC",
                "BASIC DATA STRUCTURE");
        MetadataProvider library = new StubMetadataProvider();
        MetadataProvider[][] shapes =
        {
                {
                        null, null
                },
                {
                        define, null
                },
                {
                        null, library
                },
                {
                        define, library
                }
        };
        for (MetadataProvider[] shape : shapes)
        {
            AdamStructureContext.Detected first = AdamStructureContext.detectMemoised(meta,
                    shape[0], shape[1]);
            assertSame(first, AdamStructureContext.detectMemoised(meta, shape[0], shape[1]),
                    () -> "define " + shape[0] + ", library " + shape[1]);
        }
    }


    /**
     * CJ-2 W6 (LOGIC): the memo never answers for another dataset, for a library provider added or
     * dropped, or for a define provider added — each is a question of its own.
     */
    @Test
    void aChangedQuestionIsNeverAnsweredFromTheMemo()
    {
        DataTableMeta bds = adlbc();
        DataTableMeta subject = adsl();
        assertNotEquals(expected(bds, null, null), expected(subject, null, null),
                "premise: the two datasets answer differently");
        AdamStructureContext.detectMemoised(bds, null, null);
        assertEquals(expected(subject, null, null),
                AdamStructureContext.detectMemoised(subject, null, null));

        MetadataProvider declaring = new StubMetadataProvider().declares("ADLBC",
                "BASIC DATA STRUCTURE", "TIME-TO-EVENT");
        assertNotEquals(expected(bds, null, null), expected(bds, null, declaring),
                "premise: the declaring provider answers differently");
        AdamStructureContext.detectMemoised(bds, null, null);
        assertEquals(expected(bds, null, declaring),
                AdamStructureContext.detectMemoised(bds, null, declaring), "a library added");
        assertEquals(expected(bds, null, null),
                AdamStructureContext.detectMemoised(bds, null, null), "a library dropped");
        assertEquals(expected(bds, declaring, null),
                AdamStructureContext.detectMemoised(bds, declaring, null), "a define added");
    }


    /**
     * CJ-2 W6 (LOGIC): the {@code corej.defineFirst} preference is part of the question — after it
     * flips, the memo of the other preference is not served.
     */
    @Test
    void aFlippedDefineFirstPreferenceIsANewQuestion()
    {
        String property = net.cumba.corej.core.metadata.AdamDataStructureDetector.DEFINE_FIRST_PROPERTY;
        String saved = System.getProperty(property);
        try
        {
            DataTableMeta meta = adlbc();
            MetadataProvider define = new StubMetadataProvider().declares("ADLBC",
                    "OCCURRENCE DATA STRUCTURE");
            System.setProperty(property, "false");
            AdamStructureContext.Detected columnsFirst = expected(meta, define, null);
            System.clearProperty(property);
            AdamStructureContext.Detected defineFirst = expected(meta, define, null);
            assertNotEquals(columnsFirst, defineFirst, "premise: the preference decides");
            System.setProperty(property, "false");
            assertEquals(columnsFirst, AdamStructureContext.detectMemoised(meta, define, null));
            System.clearProperty(property);
            assertEquals(defineFirst, AdamStructureContext.detectMemoised(meta, define, null));
        }
        finally
        {
            if (saved == null)
            {
                System.clearProperty(property);
            }
            else
            {
                System.setProperty(property, saved);
            }
        }
    }


    /** CJ-2 W6 (NULLEMPTY): a dataset without a name declares no class. */
    @Test
    void aNamelessDatasetDeclaresNoClass()
    {
        MetadataProvider declaring = new StubMetadataProvider().declares("ADLBC",
                "BASIC DATA STRUCTURE");
        assertNull(AdamStructureContext.declaredClassOf(null, declaring, declaring));
        assertEquals("BASIC DATA STRUCTURE",
                AdamStructureContext.declaredClassOf("ADLBC", null, declaring),
                "the control: a named dataset reads the library's declaration");
    }
}
