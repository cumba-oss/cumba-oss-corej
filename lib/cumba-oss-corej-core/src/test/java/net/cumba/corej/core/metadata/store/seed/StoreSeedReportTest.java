package net.cumba.corej.core.metadata.store.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link StoreSeedReport#details()}: one line per stale erratum, ignored supplement, replaced
 * supplement and footnoted label, in that order — the seed's per-entry account the summary only
 * counts (Pack CJ-2 W4).
 */
class StoreSeedReportTest
{

    private static StoreSeedReport report(List<String> aStale, List<String> aSkipped,
            List<String> aReplaced, List<String> aFootnotes)
    {
        return new StoreSeedReport(1, 0, 0, 0, List.of(), List.of(), null, Path.of("store.zip"), 0L,
                StoreSeedReport.Normalisations.NONE, List.of(), aStale, List.of(), List.of(),
                aFootnotes, List.of(), aSkipped, aReplaced);
    }


    @Test
    void everyCategoryContributesOneLinePerEntryInOrder()
    {
        assertEquals(
                List.of("errata entry stale, reported and NOT applied: E1: why",
                        "seed supplement IGNORED: S1",
                        "seed supplement REPLACED the existing" + " store's copy: S2",
                        "label ends in a footnote marker: standards/x/1-0 DM.AGE 'Age 1'",
                        "label ends in a footnote marker: standards/x/1-0 DM.SEX 'Sex 2'"),
                report(List.of("E1: why"), List.of("S1"), List.of("S2"),
                        List.of("standards/x/1-0 DM.AGE 'Age 1'", "standards/x/1-0 DM.SEX 'Sex 2'"))
                                .details());
    }


    @Test
    void aConformingSeedHasNoDetail()
    {
        assertEquals(List.of(), report(List.of(), List.of(), List.of(), List.of()).details());
        assertEquals(List.of("label ends in a footnote marker: F"),
                report(List.of(), List.of(), List.of(), List.of("F")).details(),
                "a footnote alone is a detail line");
    }


    /** CJ-2 W5 (RETVAL): the normalisation total is the sum of its three counters. */
    @Test
    void theNormalisationTotalSumsTheThreeKinds()
    {
        assertEquals(7, new StoreSeedReport.Normalisations(1, 2, 4).total());
        assertEquals(0, StoreSeedReport.Normalisations.NONE.total());
    }
}
