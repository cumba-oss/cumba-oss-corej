package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.cumba.datatable.report.PartnerRowSlab;
import org.junit.jupiter.api.Test;

/**
 * {@link ViolationPartners} — the engine-side partner rows of an execution's violations
 * ({@code PLAN-feature-finding-merge-view} FMV-D15): the row-major layout, the filler of a
 * violation that is no record-level occurrence, and the hand-over into a finding's
 * {@link PartnerRowSlab}.
 */
class ViolationPartnersTest
{

    /** Two parts, three violations: a record, a filler, a record whose second part has none. */
    private static ViolationPartners sample()
    {
        int[] rows = new int[6];
        rows[0] = 7;
        rows[1] = 3;
        ViolationPartners.fill(rows, 2, 2);
        rows[4] = 0;
        rows[5] = PartnerRowSlab.NONE;
        return new ViolationPartners(2, rows);
    }


    @Test
    void theEntriesAreRowMajorPerViolation()
    {
        ViolationPartners partners = sample();
        assertEquals(2, partners.partCount());
        assertEquals(3, partners.size());
        assertEquals(7, partners.rowAt(0, 0));
        assertEquals(3, partners.rowAt(0, 1));
        assertEquals(0, partners.rowAt(2, 0), "row 0 is a record, not 'none'");
        assertEquals(PartnerRowSlab.NONE, partners.rowAt(2, 1));
        assertTrue(partners.isRecorded(0));
        assertTrue(partners.isRecorded(2), "a recorded occurrence may lack a partner");
    }


    @Test
    void aFillerIsNoOccurrenceAndReadsAsNone()
    {
        ViolationPartners partners = sample();
        assertFalse(partners.isRecorded(1));
        assertEquals(PartnerRowSlab.NONE, partners.rowAt(1, 0), "the marker never leaks out");
        assertEquals(PartnerRowSlab.NONE, partners.rowAt(1, 1));
        assertThrows(IllegalStateException.class,
                () -> partners.addTo(PartnerRowSlab.builder(2), 5, 1));
    }


    @Test
    void aRecordedViolationIsHandedToAFindingsSlabUnderItsRowIndex()
    {
        ViolationPartners partners = sample();
        PartnerRowSlab.Builder builder = PartnerRowSlab.builder(2);
        // added out of row order: the slab sorts by the row index, as the finding's row slab does
        partners.addTo(builder, 9, 2);
        partners.addTo(builder, 4, 0);
        PartnerRowSlab slab = builder.build();
        assertEquals(2, slab.occurrenceCount());
        assertEquals(7, slab.rowAt(0, 0));
        assertEquals(3, slab.rowAt(0, 1));
        assertEquals(0, slab.rowAt(1, 0));
        assertEquals(PartnerRowSlab.NONE, slab.rowAt(1, 1));
    }


    @Test
    void copyToCarriesAViolationsEntriesFillerIncluded()
    {
        ViolationPartners partners = sample();
        int[] into = new int[4];
        partners.copyTo(1, into, 0);
        partners.copyTo(0, into, 2);
        ViolationPartners copied = new ViolationPartners(2, into);
        assertFalse(copied.isRecorded(0), "the filler stays a filler");
        assertEquals(7, copied.rowAt(1, 0));
        assertEquals(3, copied.rowAt(1, 1));
    }


    @Test
    void invalidShapesAndIndicesAreRefused()
    {
        assertThrows(IllegalArgumentException.class, () -> new ViolationPartners(0, new int[0]));
        assertThrows(IllegalArgumentException.class, () -> new ViolationPartners(2, new int[3]));
        ViolationPartners partners = sample();
        assertThrows(IndexOutOfBoundsException.class, () -> partners.rowAt(3, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> partners.rowAt(-1, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> partners.rowAt(0, 2));
        assertThrows(IndexOutOfBoundsException.class, () -> partners.rowAt(0, -1));
        assertThrows(IndexOutOfBoundsException.class, () -> partners.isRecorded(3));
    }


    @Test
    void equalityIsByContent()
    {
        ViolationPartners partners = sample();
        assertEquals(partners, sample());
        assertEquals(partners.hashCode(), sample().hashCode());
        assertEquals(partners, partners);
        assertNotEquals(partners, new ViolationPartners(1, new int[]
        {
                7, 3
        }));
        assertNotEquals(partners, new ViolationPartners(2, new int[]
        {
                7, 3
        }));
        assertNotEquals(partners, "partners");
        assertEquals("ViolationPartners(violations=3, parts=2)", partners.toString());
    }
}
