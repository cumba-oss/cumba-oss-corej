package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@code #absent DS [DS ...]} at parse time ({@code PLAN-feature-engine-absent-dataset-record}
 * D-AR-8, C7–C9): the directive needs {@code expect=skipped} with {@code #expect-skip-reason}, may
 * not name a dataset the fixture holds, and round-trips through the writer. The verdict itself is
 * {@code ScenarioRunnerAbsentTest}'s.
 */
class RuleTestCdtAbsentTest
{

    private static final String DM = """
            dataset DM
            col STUDYID type=Char
            col USUBJID type=Char
            ---
            S1 | 01
            ---
            """;

    private static final String EX = """
            dataset EX
            col STUDYID type=Char
            ---
            S1
            ---
            """;

    private static RuleTestScenario parse(String aPrelude, String aBody)
    {
        return RuleTestCdt.parse("#!RuleTest\n" + aPrelude + aBody, "absent.cdt", null);
    }


    private static String refusal(String aPrelude, String aBody)
    {
        RuleTestCdtException e = assertThrows(RuleTestCdtException.class,
                () -> parse(aPrelude, aBody));
        return e.getMessage();
    }


    @Test
    void theDirectiveIsAcceptedUpperCasedInFileOrderAndRoundTrips()
    {
        RuleTestScenario s = parse("""
                #test T-1 expect=skipped domain=DM
                #absent ex tx
                #expect-skip-reason "is not in the study"
                """, DM);
        assertEquals(List.of("EX", "TX"), s.getAbsentDatasets());
        assertTrue(RuleTestCdt.DIRECTIVES.contains("absent"));
        RuleTestScenario back = RuleTestCdt.parse(RuleTestCdt.toString(s), "back.cdt", null);
        assertEquals(List.of("EX", "TX"), back.getAbsentDatasets());
    }


    @Test
    void c7AnyVerdictButSkippedIsRefused()
    {
        String m = refusal("""
                #test T-1 expect=noViolation domain=DM
                #absent EX
                """, DM);
        assertTrue(m.contains("#absent requires expect=skipped"), m);
        String v = refusal("""
                #test T-1 expect=violation domain=DM
                #absent EX
                """, DM);
        assertTrue(v.contains("#absent requires expect=skipped"), v);
    }


    @Test
    void c8SkippedWithoutASkipReasonIsRefused()
    {
        String m = refusal("""
                #test T-1 expect=skipped domain=DM
                #absent EX
                """, DM);
        assertTrue(m.contains("#absent requires #expect-skip-reason"), m);
    }


    @Test
    void c9ADatasetTheFixtureHoldsIsRefused()
    {
        String m = refusal("""
                #test T-1 expect=skipped domain=DM
                #absent EX
                #expect-skip-reason "dataset EX is not in the study"
                """, DM + EX);
        assertTrue(m.contains("#absent EX: the fixture holds EX"), m);
    }


    @Test
    void anEmptyListADuplicateNameAndASecondDirectiveAreRefused()
    {
        String prelude = "#test T-1 expect=skipped domain=DM\n#expect-skip-reason \"x\"\n";
        assertTrue(refusal(prelude + "#absent\n", DM)
                .contains("#absent expects one or more dataset names"));
        assertTrue(
                refusal(prelude + "#absent EX ex\n", DM).contains("#absent: duplicate dataset EX"));
        assertTrue(refusal(prelude + "#absent EX\n#absent TX\n", DM)
                .contains("duplicate #absent directive"));
    }
}
