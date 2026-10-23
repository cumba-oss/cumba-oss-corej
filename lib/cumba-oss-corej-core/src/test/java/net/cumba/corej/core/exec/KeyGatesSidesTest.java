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
}
