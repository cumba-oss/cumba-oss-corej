package net.cumba.corej.core.metadata;

import static net.cumba.corej.core.metadata.AdamDataStructureDetector.OCCDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.datatable.testkit.LoggerCapture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 W7 (lane F): the dropped-declaration warning of {@link AdamSubclassDetector} is bounded at
 * {@code WARN_CAP} (1024) distinct {@code (dataset, token)} cases per JVM — the 1024th distinct
 * case still warns, the 1025th is silent. The latch is JVM-global, so it is re-armed before and
 * after.
 */
class AdamSubclassDetectorWarnCapTest
{

    private static final int WARN_CAP = 1024;

    @BeforeEach
    @AfterEach
    void rearm()
    {
        AdamSubclassDetector.resetDeclarationWarnings();
    }


    /** An OCCDS dataset declaring TIME-TO-EVENT, whose precondition is a BDS: dropped, warned. */
    private static List<String> misdeclared(String aDatasetName)
    {
        return AdamSubclassDetector.resolve(aDatasetName, List.of(OCCDS), List.of(),
                List.of("TIME-TO-EVENT"), true);
    }


    @Test
    void theCapthDistinctCaseWarnsAndTheNextIsSilent()
    {
        for (int i = 0; i < WARN_CAP - 1; i++)
        {
            assertEquals(List.of(), misdeclared("ADX" + i));
        }
        try (LoggerCapture log = LoggerCapture.attach(AdamSubclassDetector.class.getName()))
        {
            misdeclared("ADLAST");
            assertTrue(log.containsMessageContaining("declares subclass"), () -> "the " + WARN_CAP
                    + "th distinct case is still reported; got " + log.messages());
            assertEquals(1, log.records().size(), log.messages()::toString);
            assertEquals("ADLAST", log.parametersOf(0)[0]);
            assertEquals("TIME-TO-EVENT", log.parametersOf(0)[1]);

            log.clear();
            misdeclared("ADOVER");
            assertEquals(List.of(), log.messages(), "past the cap the drop is silent");
        }
    }
}
