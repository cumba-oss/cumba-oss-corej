package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import net.cumba.corej.core.expr.eval.ColumnVector;
import net.cumba.corej.core.expr.eval.Primitives;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.values.DataValueSupport;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-feature-merged-table-performance} P2, first site — the proof before the switch: the
 * engine's {@code empty()} verdict over a column ({@link Primitives#empty} reading
 * {@code ColumnVector.value(row).cell()}, one box and one carrier per row) against the
 * allocation-free column read {@link IDataTableColumn#isEmptyOrMissing(long)} and against
 * {@link DataValueSupport#isEmptyOrMissing}, for every declared type, every representative raw cell
 * (including a NaN and a missing identity, an empty and a non-empty collection) and both layouts a
 * table of this datatable holds: the buffer-backed cached column ({@code build()}) and the raw
 * overlay ({@code buildRaw()}, the interface default). Byte-identical in both engine twins, so each
 * runs it over its own datatable's buffers. The roster of disagreements is exact: a switch may only
 * take the column read where this test proves it equal.
 */
class ColumnEmptinessEquivalenceTest
{

    private static final List<Object> CELLS = Arrays.asList(null, "", "A", " ", 0L, 7L, 0.0, 1.5,
            Double.NaN, MissingValue.MIS, MissingValue.MIS__, true, List.of(), List.of("x"));

    private static String spell(Object cell)
    {
        return cell == null ? "null"
                : cell instanceof Double d && d.isNaN() ? "NaN"
                        : cell.getClass().getSimpleName() + "(" + cell + ")";
    }


    @Test
    void theColumnEmptinessReadAgreesWithTheEngineVerdictExactlyWhereThisRosterSays()
    {
        TreeSet<String> engineVsColumn = new TreeSet<>();
        TreeSet<String> engineVsSupport = new TreeSet<>();
        List<String> refused = new ArrayList<>();
        int compared = 0;
        for (DataValueType type : DataValueType.values())
        {
            for (Object cell : CELLS)
            {
                for (boolean raw : new boolean[]
                {
                        false, true
                })
                {
                    String where = type + "/" + (raw ? "raw" : "buffer") + "/" + spell(cell);
                    IDataTable table;
                    try
                    {
                        RealTables b = RealTables.of("T").typed("C", type, cell);
                        table = raw ? b.buildRaw() : b.build();
                        table.getColumn(0).getDataValue(0);
                    }
                    catch (RuntimeException refusedCell)
                    {
                        refused.add(where);
                        continue;
                    }
                    IDataTableColumn column = table.getColumn(0);
                    boolean engine = Primitives.empty(new ColumnVector("C", column, type), 1)
                            .get(0);
                    if (engine != column.isEmptyOrMissing(0))
                    {
                        engineVsColumn.add(where + " engine=" + engine);
                    }
                    if (engine != DataValueSupport.isEmptyOrMissing(column.getDataValue(0)))
                    {
                        engineVsSupport.add(where + " engine=" + engine);
                    }
                    compared++;
                }
            }
        }
        // The switch's domain: a STRING-declared column, either layout, every cell. Outside it
        // the column read is NOT the engine's verdict (measured 2026-11-02 over the internal
        // datatable: an empty collection anywhere, a NaN in a raw DOUBLE column - the interface
        // default has no NaN arm -, a "" stored in a LONG buffer, a BOOLEAN / COMPLEX buffer
        // decoding a foreign cell to missing, a raw MISSING-typed column holding a number), so a
        // site may not take it there.
        assertEquals(List.of(),
                engineVsColumn.stream().filter(m -> m.startsWith("STRING/")).toList(),
                "engine empty() vs column.isEmptyOrMissing over STRING columns (compared "
                        + compared + ", refused " + refused + ", all disagreements "
                        + engineVsColumn + ")");
        assertEquals(List.of(),
                engineVsSupport.stream().filter(m -> m.startsWith("STRING/")).toList(),
                "engine empty() vs DataValueSupport.isEmptyOrMissing over STRING columns (all "
                        + engineVsSupport + ")");
    }
}
