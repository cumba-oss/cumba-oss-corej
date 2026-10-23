package net.cumba.corej.core.expr.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link StageAReport} and {@link StageBReport} split their findings by the kind's arming: the
 * armed half files an error, the observe-only half is logged. Each half holds exactly its own
 * findings, in report order.
 */
class StageReportPartitionTest
{

    @Test
    void stageAFindingsSplitByArming()
    {
        StageAFinding armed = new StageAFinding(StageAErrorKind.ARITY, "a");
        StageAFinding observed = new StageAFinding(StageAErrorKind.QUALIFIER_CASE, "b");
        StageAFinding armed2 = new StageAFinding(StageAErrorKind.PARAMETER_TYPE, "c");
        StageAFinding observed2 = new StageAFinding(StageAErrorKind.CHECKER_FAILURE, "d");
        StageAReport report = new StageAReport(new LinkedHashMap<>(),
                List.of(armed, observed, armed2, observed2));
        assertEquals(List.of(armed, armed2), report.armedFindings());
        assertEquals(List.of(observed, observed2), report.observedFindings());
    }


    @Test
    void stageBFindingsSplitByArming()
    {
        StageBFinding armed = new StageBFinding(StageBErrorKind.UNRESOLVED_WILDCARD, "--SEQ", "a");
        StageBFinding observed = new StageBFinding(StageBErrorKind.COLUMN_TYPE_MISMATCH, "AGE",
                "b");
        StageBFinding observed2 = new StageBFinding(StageBErrorKind.ABSENT_COLUMN, "X", "c");
        StageBReport report = new StageBReport(List.of(observed, armed, observed2), List.of());
        assertEquals(List.of(armed), report.armedFindings());
        assertEquals(List.of(observed, observed2), report.observedFindings());
    }
}
