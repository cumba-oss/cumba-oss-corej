package net.cumba.corej.core.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.exec.FindingKeyMode;
import net.cumba.corej.core.expr.eval.CollectedDateTokens;
import org.junit.jupiter.api.Test;

/**
 * {@link StudyValidationParams} edges its alias tests leave open: the finding-key mode and the
 * collected-date convention travel from the builder to the parameters (a {@code null} convention
 * restores the default), the declared-scenario declarations keep their key and split at the first
 * {@code :}, and a declaration that starts with {@code =} is refused naming an EMPTY name and the
 * rest as the value.
 */
class StudyValidationParamsEdgesTest
{

    private static StudyValidationParams.Builder builder()
    {
        return StudyValidationParams.builder()
                .manager(StudyValidationServiceLogTest.Fake.manager());
    }


    /** The run's finding-key mode is the one given, {@code null} (follow the global) by default. */
    @Test
    void theFindingKeyModeTravelsToTheParameters()
    {
        StudyValidationParams.Builder b = builder();
        assertSame(b, b.findingKeyMode(FindingKeyMode.FULL), "the builder chains");
        assertEquals(FindingKeyMode.FULL, b.build().findingKeyMode());
        assertNull(builder().build().findingKeyMode());
    }


    /** G-511: the declared convention travels; {@code null} restores the lenient default. */
    @Test
    void theCollectedDateConventionTravelsAndNullRestoresTheDefault()
    {
        CollectedDateTokens tokens = new CollectedDateTokens(Set.of("XX"), Set.of("XXX"),
                Set.of("XXXX"));
        StudyValidationParams.Builder b = builder();
        assertSame(b, b.collectedDateTokens(tokens), "the builder chains");
        assertSame(tokens, b.build().collectedDateTokens());
        assertSame(b, b.collectedDateTokens(null));
        assertSame(CollectedDateTokens.DEFAULT, b.build().collectedDateTokens());
        assertSame(CollectedDateTokens.DEFAULT, builder().build().collectedDateTokens());
    }


    /** The CLI's repeatable declarations: key kept (upper-cased), value split at the first ':'. */
    @Test
    void scenarioDeclarationsAreKeyedAndSplitAtTheFirstColon()
    {
        StudyValidationParams.Builder b = builder();
        assertSame(b, b.datasetCdashScenarioDeclarations(
                List.of("vs.xpt=vs:VS - Implementation Options: HorizontalGeneric")));
        assertEquals(
                Map.of("VS.XPT",
                        new StudyValidationParams.DeclaredScenario("VS",
                                "VS - Implementation Options: HorizontalGeneric")),
                b.build().datasetCdashScenarios());
    }


    /**
     * A declaration starting with {@code =} has an empty name and the rest as its value: refused,
     * and the message names exactly those two parts.
     */
    @Test
    void aDeclarationStartingWithEqualsIsRefusedNamingAnEmptyName()
    {
        IllegalArgumentException alias = assertThrows(IllegalArgumentException.class,
                () -> builder().datasetDomainAliasDeclarations(List.of("=AE")));
        assertTrue(alias.getMessage().endsWith("(got \"\"=\"AE\")"), alias.getMessage());
        IllegalArgumentException scenario = assertThrows(IllegalArgumentException.class,
                () -> builder().datasetCdashScenarioDeclarations(List.of("=DM:Single")));
        assertTrue(scenario.getMessage().endsWith("(got \"\"=\"DM:Single\")"),
                scenario.getMessage());
        IllegalArgumentException noEquals = assertThrows(IllegalArgumentException.class,
                () -> builder().datasetDomainAliasDeclarations(List.of("AE_EXPORT")));
        assertTrue(noEquals.getMessage().endsWith("(got \"AE_EXPORT\"=\"\")"),
                noEquals.getMessage());
    }
}
