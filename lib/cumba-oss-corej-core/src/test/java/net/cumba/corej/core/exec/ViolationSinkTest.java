package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.report.PartnerRowSlab;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ViolationSinkTest
{

    private static Violation v(long row)
    {
        return new Violation(row, Map.of());
    }


    @Test
    void storesUpToCap_andCountsTrueTotalViaRecordSkipped()
    {
        ViolationSink sink = new ViolationSink(3);
        int card = 10;
        int taken = 0;
        for (int r = 0; r < card && sink.wantsMore(); r++)
        {
            sink.store(v(r));
            taken++;
        }
        sink.recordSkipped(card - taken);

        assertEquals(3, sink.stored().size());
        assertEquals(10, sink.total());
    }


    @Test
    void wantsMoreFlipsAtCap()
    {
        ViolationSink sink = new ViolationSink(2);
        assertTrue(sink.wantsMore());
        sink.store(v(0));
        assertTrue(sink.wantsMore());
        sink.store(v(1));
        assertFalse(sink.wantsMore());
    }


    @Test
    void notTruncated_whenUnderCap()
    {
        ViolationSink sink = new ViolationSink(5);
        sink.store(v(0));
        sink.store(v(1));
        sink.recordSkipped(0);

        assertEquals(2, sink.stored().size());
        assertEquals(2, sink.total());
    }


    @Test
    void addStoresWhenRoom_alwaysCounts()
    {
        ViolationSink sink = new ViolationSink(1);
        sink.add(v(0)); // stored + counted
        sink.add(v(1)); // counted only (full)
        sink.add(v(2)); // counted only (full)

        assertEquals(1, sink.stored().size());
        assertEquals(3, sink.total());
    }


    @Test
    void unlimitedCapStoresEverything()
    {
        ViolationSink sink = new ViolationSink(Integer.MAX_VALUE);
        for (int r = 0; r < 1000; r++)
        {
            if (sink.wantsMore())
            {
                sink.store(v(r));
            }
        }
        assertEquals(1000, sink.stored().size());
        assertEquals(1000, sink.total());
    }


    @Test
    void recordSkippedIgnoresNonPositive()
    {
        ViolationSink sink = new ViolationSink(5);
        sink.store(v(0));
        sink.recordSkipped(0);
        sink.recordSkipped(-3);
        assertEquals(1, sink.total());
    }

    // ------------------------------------------------------------------
    // PLAN-feature-finding-merge-view FMV-T24: the partner slab (FMV-D15)
    // ------------------------------------------------------------------


    /**
     * XX (100 records, subject i) left-joined with DM, whose record of subject i is row 99 - i —
     * and no record for subject 0. The view records one part.
     */
    private static MergedEvaluation.Built keyedView()
    {
        int n = 100;
        String[] subjects = new String[n];
        String[] reversed = new String[n - 1];
        for (int i = 0; i < n; i++)
        {
            subjects[i] = "S" + i;
            if (i > 0)
            {
                reversed[n - 1 - i] = "S" + i;
            }
        }
        IDataTable xx = RealTables.of("XX").str("USUBJID", subjects).build();
        IDataTable dm = RealTables.of("DM").str("USUBJID", reversed).build();
        MatchDataset entry = new MatchDataset();
        entry.setName("DM");
        entry.setKeys(List.of("USUBJID"));
        entry.setJoinType("left");
        Rule rule = new Rule();
        rule.setMatchDatasets(List.of(entry));
        MergedEvaluation.Built built = MergedEvaluation.build(rule, xx, xx,
                RealTables.inventoryOf(xx, dm), null, "R", "XX");
        assertNotNull(built);
        assertEquals(1, built.partCount());
        return built;
    }


    /** The DM record the fixture pairs XX row {@code row} with. */
    private static int partnerOf(long row)
    {
        return row == 0 ? PartnerRowSlab.NONE : Math.toIntExact(98 - (row - 1));
    }


    @Test
    @DisplayName("FMV-T24: an execution without a merge allocates no partner slab")
    void aSinkWithoutARecordedStoreHoldsNoPartners()
    {
        ViolationSink sink = new ViolationSink(5);
        sink.store(v(0));
        sink.add(v(1));
        assertNull(sink.partners());
    }


    @Test
    @DisplayName("FMV-T24: the partner slab stays aligned with stored() across fillers, claims, growth and the cap")
    void thePartnerSlabStaysAlignedWithStored()
    {
        MergedEvaluation.Built view = keyedView();
        int cap = 70;
        ViolationSink sink = new ViolationSink(cap);
        // a finding that is no record-level occurrence first: it gets a filler once a record
        // arrives
        sink.add(v(Violation.NO_ROW));
        // bounded: a slab that doubled on every store would grow past any heap
        long last = assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
        {
            long row = 99;
            while (sink.wantsMore() && row >= 0)
            {
                // rows 2k and 2k + 1 of the top 40 share an identity: the second of each pair
                // is a duplicate the claim drops — neither stored nor recorded
                if (row < 60 || sink.claim("pair " + row / 2))
                {
                    sink.store(v(row), view, row);
                }
                if (row == 50)
                {
                    sink.store(v(Violation.NO_ROW)); // a filler in the middle
                }
                row--;
            }
            return row;
        });
        sink.recordSkipped(last + 1);
        assertFalse(sink.wantsMore(), "the fixture reaches the cap");

        List<Violation> stored = sink.stored();
        ViolationPartners partners = sink.partners();
        assertNotNull(partners);
        assertEquals(cap, stored.size());
        assertEquals(cap, partners.size(), "one entry per stored finding, past the first 64 too");
        assertEquals(1, partners.partCount());
        int fillers = 0;
        for (int i = 0; i < stored.size(); i++)
        {
            long r = stored.get(i).getRow();
            if (r == Violation.NO_ROW)
            {
                fillers++;
                assertFalse(partners.isRecorded(i), "finding " + i + " names no record");
                assertEquals(PartnerRowSlab.NONE, partners.rowAt(i, 0));
            }
            else
            {
                assertTrue(partners.isRecorded(i), "finding " + i);
                assertEquals(partnerOf(r), partners.rowAt(i, 0),
                        "the DM record of XX row " + r + " at finding " + i);
            }
        }
        assertEquals(2, fillers);
        assertThrows(IllegalStateException.class,
                () -> partners.addTo(PartnerRowSlab.builder(1), 0, 0),
                "a filler is no occurrence a finding's slab may take");
    }


    @Test
    @DisplayName("an unmatched record is a recorded occurrence without a partner, not a filler")
    void anUnmatchedRecordIsRecorded()
    {
        MergedEvaluation.Built view = keyedView();
        ViolationSink sink = new ViolationSink(5);
        sink.store(v(0), view, 0);
        ViolationPartners partners = sink.partners();
        assertNotNull(partners);
        assertTrue(partners.isRecorded(0));
        assertEquals(PartnerRowSlab.NONE, partners.rowAt(0, 0));
        PartnerRowSlab slab = slabOf(partners);
        assertEquals(1, slab.occurrenceCount());
        assertEquals(PartnerRowSlab.NONE, slab.rowAt(0, 0));
    }


    private static PartnerRowSlab slabOf(ViolationPartners partners)
    {
        PartnerRowSlab.Builder builder = PartnerRowSlab.builder(partners.partCount());
        partners.addTo(builder, 0, 0);
        return builder.build();
    }
}
