package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.merge.MergeStandard;
import net.cumba.datatable.report.PartnerRowSlab;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@code PLAN-feature-finding-merge-function-partners} FP-D6, review RV-P24a L3: recording a keyed
 * {@code RECORD} call's partner rows costs <b>no pass over the dataset</b> beyond the ones the
 * value itself takes — the recordable site asks one fused aggregator for the value and its row
 * together, never the value aggregator and then a second scan for the row.
 *
 * <p>
 * The instrument is a counting {@code EX}: its target column counts every cell read. Each call is
 * evaluated twice on fresh contexts (fresh memos) — once plain, once as a reached site of a rule
 * with its partners recorded — and the two must read <b>exactly as many cells</b> and answer the
 * same values. Every subject's winning row is the <b>last</b> row of its block, so a selector that
 * re-scanned the block after the aggregate (the shape before this review) reads at least one more
 * block per subject and the counts differ.
 * </p>
 */
class FunctionPartnersPassCountTest
{

    /**
     * EX: subjects 01 (rows 0-2), 02 (rows 3-5), 03 (row 6); each block's winner is its last row.
     */
    private static IDataTable ex()
    {
        return RealTables.of("EX").str("STUDYID", "S1", "S1", "S1", "S1", "S1", "S1", "S1")
                .str("DOMAIN", "EX", "EX", "EX", "EX", "EX", "EX", "EX")
                .str("USUBJID", "01", "01", "01", "02", "02", "02", "03")
                .str("EXSTDTC", "2020-01-01", "2020-01-02", "2020-01-09", "2020-02-01",
                        "2020-02-02", "2020-02-07", "2020-03-01")
                .lng("EXDOSE", 1L, 2L, 9L, 4L, 5L, 8L, 6L).build();
    }


    /** DM: subjects 01, 02, 03 in order — the primary. */
    private static IDataTable dm()
    {
        return RealTables.of("DM").str("STUDYID", "S1", "S1", "S1").str("DOMAIN", "DM", "DM", "DM")
                .str("USUBJID", "01", "02", "03").build();
    }


    /**
     * {@code aReal} with its column {@code aColumn} counting every cell read; every other answer is
     * the real table's (a {@link Proxy}: no Mockito).
     */
    private static IDataTable counting(IDataTable aReal, String aColumn,
            List<ScanRouteFixtures.CountingColumn> aOut)
    {
        int at = aReal.getMetaData().getColumnIndex(aColumn);
        IDataTableColumn real = aReal.getColumn(at);
        ScanRouteFixtures.CountingColumn column = new ScanRouteFixtures.CountingColumn(real,
                real.reader(), null);
        aOut.add(column);
        InvocationHandler handler = (proxy, method, args) ->
        {
            if ("getColumn".equals(method.getName()) && args != null && args.length == 1
                    && args[0] instanceof Integer i && i == at)
            {
                return column;
            }
            if ("getDataValue".equals(method.getName()) && args != null && args.length == 2
                    && args[1] instanceof Integer c && c == at)
            {
                return column.getDataValue(((Number) args[0]).longValue());
            }
            try
            {
                return method.invoke(aReal, args);
            }
            catch (InvocationTargetException e)
            {
                throw e.getCause();
            }
        };
        return (IDataTable) Proxy.newProxyInstance(IDataTable.class.getClassLoader(), new Class<?>[]
        {
                IDataTable.class
        }, handler);
    }


    private static int reads(ScanRouteFixtures.CountingColumn aColumn)
    {
        int n = 0;
        for (int r : aColumn.boxReads())
        {
            n += r;
        }
        return n;
    }


    private static Rule rule(String aCall)
    {
        String json = "{\"rules\":{\"X-1\":{\"Core\":{\"Id\":\"X-1\"},\"Sensitivity\":\"Record\","
                + "\"Bindings\":[{\"name\":\"$v\",\"expression\":\"" + aCall.replace("\"", "\\\"")
                + "\"}],\"Check\":{\"expression\":\"not empty($v)\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        try
        {
            Rule rule = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(json))
                    .getRules().get("X-1");
            assertNotNull(rule);
            assertNull(rule.getLoadError(), "fixture must load: " + rule.getLoadError());
            return rule;
        }
        catch (Exception e)
        {
            throw new IllegalArgumentException("bad test fixture: " + json, e);
        }
    }


    private static List<String> values(Vector aVector, int aRows)
    {
        List<String> out = new ArrayList<>();
        for (int r = 0; r < aRows; r++)
        {
            out.add(String.valueOf(aVector.value(r).cell().getValue()));
        }
        return out;
    }


    @ParameterizedTest(name = "{0}")
    @ValueSource(strings =
    {
            "read_value(EXDOSE, domain=EX, group=[USUBJID], mode=\"MAX\")",
            "read_value(EXSTDTC, domain=EX, group=[USUBJID], mode=\"MAX\")",
            "read_value(EXDOSE, domain=EX, group=[USUBJID], mode=\"FIRST\")",
            "max(EXDOSE, domain=EX, group=[USUBJID])",
            "max_date(EXSTDTC, domain=EX, group=[USUBJID])"
    })
    void recordingReadsNoMoreCellsThanTheValue(String aCall)
    {
        String column = aCall.contains("EXDOSE") ? "EXDOSE" : "EXSTDTC";
        IDataTable dm = dm();
        List<ScanRouteFixtures.CountingColumn> columns = new ArrayList<>();
        IDataTable plainEx = counting(ex(), column, columns);
        IDataTable recordedEx = counting(ex(), column, columns);

        Vector plain = ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse(aCall),
                EvaluationContext.builder().table(dm)
                        .datasetResolver(RealTables.inventoryOf(dm, plainEx)).domainPrefix("DM")
                        .build());
        FunctionPartners.Execution partners = FunctionPartners.forExecution(rule(aCall), dm,
                () -> null, MergeStandard.UNKNOWN, "DM");
        assertNotNull(partners);
        Vector recorded = ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse(aCall),
                EvaluationContext.builder().table(dm)
                        .datasetResolver(RealTables.inventoryOf(dm, recordedEx)).domainPrefix("DM")
                        .functionPartners(partners).build());

        assertEquals(values(plain, 3), values(recorded, 3), "the same answer for every subject");
        assertEquals(1, partners.recordingsHandedIn(), "the site recorded its partner rows");
        FunctionPartners.Recording recording = partners.recordingOf(0);
        assertNotNull(recording);
        boolean first = aCall.contains("FIRST");
        // FIRST reads each subject's first row, every other call its last (the block's winner)
        assertEquals(List.of(first ? 0 : 2, first ? 3 : 5, 6),
                List.of(recording.rowOf(dm, 0), recording.rowOf(dm, 1), recording.rowOf(dm, 2)),
                "each subject's partner row");
        assertNotEquals(PartnerRowSlab.NONE, recording.rowOf(dm, 0));
        int plainReads = reads(columns.get(0));
        assertTrue(plainReads > 0, "the instrument counts: " + plainReads);
        assertEquals(plainReads, reads(columns.get(1)),
                "recording the rows reads exactly the cells the value reads: no second scan");
    }
}
