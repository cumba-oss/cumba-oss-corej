package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.cumba.datatable.DataTableColumnMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import org.junit.jupiter.api.Test;

/**
 * {@link FindVars#names}: a LITERAL entry's pattern is memoised JVM-wide (a bounded, authored
 * population), a COMPUTED entry's never — per-row data must not grow a JVM-wide map — for a bare
 * entry and for one qualified by a joined dataset alike.
 */
class FindVarsPatternMemoTest
{

    private static final AtomicInteger FRESH = new AtomicInteger();

    /** An entry text no other test has used (letters only), so the memo has not seen it. */
    private static String fresh(String stem)
    {
        StringBuilder out = new StringBuilder(stem).append('Q');
        String.valueOf(FRESH.incrementAndGet()).chars()
                .forEach(c -> out.append((char) ('A' + c - '0')));
        out.append(Long.toString(System.nanoTime(), 26).toUpperCase(java.util.Locale.ROOT)
                .replaceAll("[^A-Z]", ""));
        return out.toString();
    }


    @SuppressWarnings("unchecked")
    private static Map<String, ?> memo() throws ReflectiveOperationException
    {
        java.lang.reflect.Field f = FindVars.class.getDeclaredField("PATTERNS");
        f.setAccessible(true);
        return (ConcurrentHashMap<String, ?>) f.get(null);
    }


    private static JoinLookup joinOf(String name, String... columns)
    {
        List<String> names = List.of(columns);
        return new JoinLookup()
        {

            @Override
            public IDataValue lookupValue(IDataTable primaryTable, long row, String columnName,
                    boolean numericExpected)
            {
                return TextJoinLookups.cell("");
            }


            @Override
            public String getDatasetName()
            {
                return name;
            }


            @Override
            public boolean lacksColumnOnEveryRow(String columnName)
            {
                return !names.contains(columnName);
            }


            @Override
            public List<DataTableColumnMeta> columns()
            {
                List<DataTableColumnMeta> out = new ArrayList<>();
                for (String c : names)
                {
                    out.add(DataTableColumnMeta.builder().index(out.size()).name(c).label(c)
                            .type(DataValueType.STRING).build());
                }
                return out;
            }
        };
    }


    @Test
    void aBareLiteralEntryIsMemoisedAndAComputedOneIsNot() throws ReflectiveOperationException
    {
        IDataTable t = RealTables.of("AE").str("AETERM", "a").build();
        EvaluationContext ctx = EvaluationContext.builder().table(t).build();
        String literal = fresh("LIT");
        assertEquals(List.of(), FindVars.names(ctx, literal, true));
        assertTrue(memo().containsKey(literal), "the literal entry's pattern is memoised");
        String computed = fresh("CMP");
        assertEquals(List.of(), FindVars.names(ctx, computed, false));
        assertFalse(memo().containsKey(computed), "a computed entry grows no JVM-wide map");
        assertEquals(List.of("AETERM"), FindVars.names(ctx, "AETERM", false),
                "control: a computed name still selects its column");
    }


    @Test
    void aQualifiedLiteralEntryIsMemoisedAndAComputedOneIsNot() throws ReflectiveOperationException
    {
        IDataTable t = RealTables.of("AE").str("USUBJID", "S1").build();
        EvaluationContext ctx = EvaluationContext.builder().table(t)
                .mergedView(ExecCalls.joinsView(Map.of("ADSL", joinOf("ADSL", "TRT01A")))).build();
        String literal = fresh("LIT");
        assertEquals(List.of(), FindVars.names(ctx, "ADSL." + literal, true));
        assertTrue(memo().containsKey(literal), "the literal entry's pattern is memoised");
        String computed = fresh("CMP");
        assertEquals(List.of(), FindVars.names(ctx, "ADSL." + computed, false));
        assertFalse(memo().containsKey(computed), "a computed entry grows no JVM-wide map");
        assertEquals(List.of("ADSL.TRT01A"), FindVars.names(ctx, "ADSL.TRT01A", false),
                "control: a computed qualified name still selects the joined column");
    }
}
