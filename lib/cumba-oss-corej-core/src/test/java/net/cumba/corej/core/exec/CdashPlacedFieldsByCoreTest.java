package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-corej-engine-cdash-scenarios} DS-D14 / CE-Q1 — the fields by core of a scenario-only
 * domain placed in ONE scenario are that scenario's fields of the asked cores, in its order: DM
 * carrying {@code BRTHDAT} is placed in the single-date scenario (STUDYID {@code HR}, BRTHDAT
 * {@code R/C}).
 */
class CdashPlacedFieldsByCoreTest
{

    @TempDir
    Path temp;

    @Test
    void aPlacedScenariosFieldsAreSelectedByCore() throws IOException
    {
        MetadataProvider cdash = CdashScenarioFixtures
                .provider(CdashScenarioFixtures.factory(temp));
        IDataTable dm = MockTable.of().name("DM").col("STUDYID", "S1").col("BRTHDAT", "1970")
                .build();
        CdashPlacement placement = CdashPlacement.of(dm, "DM", cdash.cdashScenarioRoster());
        assertEquals(List.of(CdashScenarioFixtures.DM_SINGLE),
                placement.placed().stream().map(CdashScenarioRoster.Scenario::name).toList(),
                "premise: placed in the single-date scenario only");

        assertEquals(List.of("STUDYID"),
                cdash.getColumnOrderOfCores("DM", Set.of("HR"), placement));
        assertEquals(List.of("BRTHDAT"),
                cdash.getColumnOrderOfCores("DM", Set.of("R/C"), placement));
        assertEquals(List.of("STUDYID", "BRTHDAT"),
                cdash.getColumnOrderOfCores("DM", Set.of("HR", "R/C"), placement));
        assertEquals(List.of(), cdash.getColumnOrderOfCores("DM", Set.of("O"), placement));
    }
}
