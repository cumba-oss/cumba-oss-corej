package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import java.util.Set;
import net.cumba.corej.core.exec.CdashPlacement;
import net.cumba.corej.core.exec.StubMetadataProvider;
import org.junit.jupiter.api.Test;

/**
 * {@link CompanionDomainsProvider} forwards the placed (DS-D14) reads, the scenario roster, the
 * declared dataset domain and the unavailable cause to its base — the companion answers only its
 * two companion reads. The base answers each placed read differently from its unplaced twin
 * ({@link DefineXmlMetadataProviderPlacedReadsTest.Fallback}), so a forward of the wrong overload
 * is seen too.
 */
class CompanionDomainsProviderPlacedReadsTest
{

    private static final CdashPlacement DM = CdashPlacement.undeclared("DM");

    private static CompanionDomainsProvider wrapped()
    {
        return new CompanionDomainsProvider(new DefineXmlMetadataProviderPlacedReadsTest.Fallback(),
                new StubMetadataProvider());
    }


    @Test
    void thePlacedReadsAreTheBasesPlacedReads()
    {
        assertEquals(List.of("PLACED_ORDER_AE_DM"), wrapped().getColumnOrder("AE", DM));
        assertEquals(List.of("PLACED_CORES_AE_1"),
                wrapped().getColumnOrderOfCores("AE", Set.of("Req"), DM));
        assertEquals("placed", wrapped().getVariableMetadata("AE", "AETERM", DM).get("source"));
        assertEquals("AETERM", wrapped().getVariableMetadata("AE", "AETERM", DM).get("variable"));
    }


    @Test
    void theRosterTheDeclaredDomainAndTheCauseAreTheBases()
    {
        assertSame(DefineXmlMetadataProviderPlacedReadsTest.ROSTER,
                wrapped().cdashScenarioRoster());
        assertEquals("FALLBACK_AE", wrapped().getDeclaredDatasetDomain("AE"));
        assertEquals("the store holds no SDTMIG 3.4", wrapped().libraryUnavailableCause());
        assertNull(
                new CompanionDomainsProvider(new StubMetadataProvider(), new StubMetadataProvider())
                        .libraryUnavailableCause(),
                "a base without a cause names none");
    }
}
