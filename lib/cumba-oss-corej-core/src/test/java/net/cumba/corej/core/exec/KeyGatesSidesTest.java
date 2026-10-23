package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 W6 (LOGIC): {@link KeyGates#sides} judges a sided key component's partner side by its RIGHT
 * name — {@code {left: AESEQ, right: CMSEQ}} is on the partner when the partner carries
 * {@code CMSEQ}, whatever it lacks of {@code AESEQ}.
 */
class KeyGatesSidesTest
{

    @Test
    void aSidedComponentIsLookedUpOnThePartnerByItsRightName() throws Exception
    {
        MatchDataset md = new com.fasterxml.jackson.databind.ObjectMapper().readValue(
                "{\"Name\":\"CM\",\"Keys\":[\"USUBJID\",{\"left\":\"AESEQ\",\"right\":\"CMSEQ\"}]}",
                MatchDataset.class);
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1").str("AESEQ", "1").build();
        IDataTable cm = RealTables.of("CM").str("USUBJID", "S1").str("CMSEQ", "1").build();
        assertEquals(List.of(new KeyGates.KeySide(true, true, "AE"),
                new KeyGates.KeySide(true, true, "AE")), KeyGates.sides(ae, cm, md));
    }


    /**
     * CJ-2 W7 (BOUND): a key element that names its left side only leaves the right list SHORTER
     * (sidedKeys skips it); the component past its end is looked up on the partner by its left
     * name, as the merged view's key reads it.
     */
    @Test
    void aComponentPastTheRightListIsLookedUpByItsLeftName() throws Exception
    {
        MatchDataset md = new com.fasterxml.jackson.databind.ObjectMapper().readValue(
                "{\"Name\":\"CM\",\"Keys\":[\"USUBJID\",{\"left\":\"AESEQ\"}]}",
                MatchDataset.class);
        assertEquals(List.of("USUBJID"), md.getRightKeys(), "premise: the right list is shorter");
        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1").str("AESEQ", "1").build();
        IDataTable cm = RealTables.of("CM").str("USUBJID", "S1").str("AESEQ", "1").build();
        assertEquals(List.of(new KeyGates.KeySide(true, true, "AE"),
                new KeyGates.KeySide(true, true, "AE")), KeyGates.sides(ae, cm, md));
    }


    /**
     * CJ-2 W7 (IDX): a qualified component's record side is the source entry's column wherever it
     * stands — at the source dataset's first position too, {@code DM.RPATHCD} is on both sides.
     */
    @Test
    void aQualifiedSourceColumnAtTheFirstPositionIsOnTheRecordSide() throws Exception
    {
        com.fasterxml.jackson.databind.ObjectMapper json = new com.fasterxml.jackson.databind.ObjectMapper();
        MatchDataset dm = json.readValue(
                "{\"Name\":\"DM\",\"Keys\":[\"USUBJID\"]," + "\"Join_Type\":\"inner\"}",
                MatchDataset.class);
        MatchDataset tp = json.readValue("{\"Name\":\"TP\",\"Keys\":[\"DM.RPATHCD\",\"RPHASE\"],"
                + "\"Join_Type\":\"inner\"}", MatchDataset.class);
        IDataTable bw = RealTables.of("BW").str("USUBJID", "S1").str("RPHASE", "P1").build();
        IDataTable dmTable = RealTables.of("DM").str("RPATHCD", "A").str("USUBJID", "S1").build();
        IDataTable tpTable = RealTables.of("TP").str("RPATHCD", "A").str("RPHASE", "P1").build();
        java.util.IdentityHashMap<MatchDataset, IDataTable> resolved = new java.util.IdentityHashMap<>();
        resolved.put(dm, dmTable);
        assertEquals(
                List.of(new KeyGates.KeySide(true, true, "DM"),
                        new KeyGates.KeySide(true, true, "BW")),
                KeyGates.check(bw, tpTable, tp, List.of(dm, tp), resolved));
    }
}
