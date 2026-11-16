package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import net.cumba.cdisc.metadata.store.StoredField;
import org.junit.jupiter.api.Test;

/**
 * CDASH edges: on a run binding no CDASHIG every scenario membership is
 * {@link CdashPlacement.Membership#UNKNOWN}, with the reason saying so; a scenario names its fields
 * in source order; and a CDASH Model drops blank field names and keeps a bare {@code --} from being
 * a root.
 */
class CdashUnboundEdgesTest
{

    private static CdashScenarioRoster.Scenario central()
    {
        return new CdashScenarioRoster.Scenario("LB", "Central",
                List.of(StoredField.builder().name("LBDAT").build(),
                        StoredField.builder().name("LBREFID").build()),
                List.of());
    }


    @Test
    void anUnboundRunPlacesNoScenario()
    {
        CdashPlacement placement = CdashPlacement.undeclared("LB");
        assertEquals(CdashPlacement.Membership.UNKNOWN, placement.membership(central()));
        assertEquals("the run binds no CDASHIG, so no scenario can be placed",
                placement.unknownReason(central()));
    }


    @Test
    void aScenarioNamesItsFieldsInSourceOrder()
    {
        assertEquals(List.of("LBDAT", "LBREFID"), central().fieldNames());
    }


    @Test
    void aModelDropsBlankFieldNamesAndABarePlaceholderIsNoRoot()
    {
        CdashModel model = CdashModel.of("CDASH Model 1-3",
                Map.of("Findings", Arrays.asList("--ORRES", " ", null, "--", "VISDAT")));
        assertEquals(List.of("LBORRES", "LB", "VISDAT"), model.fieldsFor("FINDINGS", "LB"));
        assertEquals(List.of("ORRES"), model.roots("Findings"));
    }
}
