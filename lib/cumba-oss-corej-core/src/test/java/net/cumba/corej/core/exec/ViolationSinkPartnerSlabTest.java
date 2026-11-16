package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * The partner slab of a {@link ViolationSink} over a TWO-part view ({@code ViolationSinkTest}'s one
 * part makes every {@code * parts} and {@code / parts} the same): fillers before the first record,
 * fillers between records through both {@code store} and {@code add}, growth of the slab at the
 * exact boundaries, and a slab that grows only when full.
 */
class ViolationSinkPartnerSlabTest
{

    private static final int N = 30;

    private static Violation v(long row)
    {
        return new Violation(row, Map.of());
    }


    /**
     * XX (subjects S0..S29) left-joined with DM (same order: subject i is record i) and SV
     * (reversed: subject i is record 29 - i): two parts, partners {@code [i, 29 - i]} of row i.
     */
    private static MergedEvaluation.Built twoPartView()
    {
        String[] subjects = new String[N];
        String[] reversed = new String[N];
        for (int i = 0; i < N; i++)
        {
            subjects[i] = "S" + i;
            reversed[N - 1 - i] = "S" + i;
        }
        IDataTable xx = RealTables.of("XX").str("USUBJID", subjects).build();
        IDataTable dm = RealTables.of("DM").str("USUBJID", subjects).build();
        IDataTable sv = RealTables.of("SV").str("USUBJID", reversed).build();
        Rule rule = new Rule();
        rule.setMatchDatasets(List.of(entry("DM"), entry("SV")));
        MergedEvaluation.Built built = MergedEvaluation.build(rule, xx, xx,
                RealTables.inventoryOf(xx, dm, sv), null, "R", "XX");
        assertNotNull(built);
        assertTrue(built.recordsPartners());
        assertEquals(2, built.partCount(), "the fixture records two parts");
        return built;
    }


    private static MatchDataset entry(String aName)
    {
        MatchDataset entry = new MatchDataset();
        entry.setName(aName);
        entry.setKeys(List.of("USUBJID"));
        entry.setJoinType("left");
        return entry;
    }


    /** Each stored finding's slab entry: {@code -} for a filler, else its two partner rows. */
    private static List<String> entries(ViolationSink aSink)
    {
        ViolationPartners partners = aSink.partners();
        assertNotNull(partners);
        assertEquals(aSink.stored().size(), partners.size(), "one entry per stored finding");
        List<String> out = new ArrayList<>();
        for (int i = 0; i < partners.size(); i++)
        {
            out.add(partners.isRecorded(i) ? partners.rowAt(i, 0) + "," + partners.rowAt(i, 1)
                    : "-");
        }
        return out;
    }


    /**
     * Cap 3 sizes the first slab for three findings (six entries): a filler through {@code add}, a
     * filler through {@code store} exactly at the full slab (it must grow), then records up to and
     * past the next growth — every entry stays at its finding.
     */
    @Test
    void fillersBetweenRecordsStayAlignedAcrossGrowth()
    {
        MergedEvaluation.Built view = twoPartView();
        ViolationSink sink = new ViolationSink(3);
        assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
        {
            sink.store(v(0), view, 0);
            sink.add(v(Violation.NO_ROW));
            sink.store(v(1), view, 1);
            sink.store(v(Violation.NO_ROW));
            sink.store(v(2), view, 2);
            sink.store(v(3), view, 3);
            sink.store(v(4), view, 4);
        });
        assertEquals(List.of("0,29", "-", "1,28", "-", "2,27", "3,26", "4,25"), entries(sink));
        assertEquals(7, sink.total());
    }


    /**
     * Two findings without a record stored before the first record (past a cap of 1): the first
     * slab covers them as fillers and the record's own entry.
     */
    @Test
    void theFirstRecordPadsEveryEarlierFinding()
    {
        MergedEvaluation.Built view = twoPartView();
        ViolationSink sink = new ViolationSink(1);
        sink.store(v(Violation.NO_ROW));
        sink.store(v(Violation.NO_ROW));
        sink.store(v(5), view, 5);
        assertEquals(List.of("-", "-", "5,24"), entries(sink));
    }


    /**
     * The slab grows geometrically only when full: after 20 recorded findings of two parts (40
     * entries) it holds at most twice the entries needed — never a doubling per record.
     */
    @Test
    void theSlabGrowsOnlyWhenFull() throws ReflectiveOperationException
    {
        MergedEvaluation.Built view = twoPartView();
        ViolationSink sink = new ViolationSink(3);
        assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
        {
            for (int r = 0; r < 20; r++)
            {
                sink.store(v(r), view, r);
            }
        });
        java.lang.reflect.Field field = ViolationSink.class.getDeclaredField("partners");
        field.setAccessible(true);
        int[] slab = (int[]) field.get(sink);
        assertTrue(slab.length >= 40 && slab.length <= 80, "slab of " + slab.length);
        List<String> entries = entries(sink);
        assertEquals("19,10", entries.get(19));
        assertFalse(entries.contains("-"));
    }


    /**
     * Fillers grow the slab the same way: one record then 20 findings without one (42 entries)
     * leave at most twice the entries needed — never a doubling per filler.
     */
    @Test
    void fillersGrowTheSlabOnlyWhenFull() throws ReflectiveOperationException
    {
        MergedEvaluation.Built view = twoPartView();
        ViolationSink sink = new ViolationSink(3);
        assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
        {
            sink.store(v(0), view, 0);
            for (int i = 0; i < 20; i++)
            {
                sink.store(v(Violation.NO_ROW));
            }
        });
        java.lang.reflect.Field field = ViolationSink.class.getDeclaredField("partners");
        field.setAccessible(true);
        int[] slab = (int[]) field.get(sink);
        assertTrue(slab.length >= 42 && slab.length <= 84, "slab of " + slab.length);
        List<String> entries = entries(sink);
        assertEquals("0,29", entries.get(0));
        assertEquals("-", entries.get(20));
    }

}
