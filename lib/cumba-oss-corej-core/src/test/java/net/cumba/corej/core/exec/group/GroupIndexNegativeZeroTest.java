package net.cumba.corej.core.exec.group;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.impl.databuffer.DataBufferFactory;
import net.cumba.datatable.impl.databuffer.DataBufferObject;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.GroupKeyPolicy;
import org.junit.jupiter.api.Test;

/**
 * Review RB7b LOW 5 ({@code PLAN-corej-memory-footprint-followups} unit 7): a {@code -0.0} on the
 * DIRECT reader. The default buffers fold {@code -0.0} on store ({@code NZL O1}), so a table built
 * the normal way cannot carry one and the fast path's own zero fold was never reached by a
 * {@code -0.0}; here a test {@link DataBufferFactory} whose DOUBLE buffer stores what it is given
 * (installed with {@link DataBufferFactory#set}, restored in {@code finally}) builds a
 * {@code ColumnCachedDataTable} holding {@code 0.0} AND {@code -0.0} — and they are one group, as
 * {@code GroupKeyPolicy.numberKeyIdentity} makes them everywhere (register {@code D84}). The
 * fixture is checked to really hold the {@code -0.0} and to really read the direct way, else the
 * test would be vacuous.
 */
class GroupIndexNegativeZeroTest
{

    @Test
    void zeroAndNegativeZeroAreOneGroupOnTheDirectReader()
    {
        DataBufferFactory previous = DataBufferFactory.get();
        IDataTable t;
        try
        {
            DataBufferFactory.set(keepingDoubles(previous));
            t = GroupingFixtures.table("Z", new String[]
            {
                    "D"
            }, new DataValueType[]
            {
                    DataValueType.DOUBLE
            }, new Object[]
            {
                    0.0, -0.0, 1.5, -0.0, 0.0
            });
        }
        finally
        {
            DataBufferFactory.set(previous);
        }
        assertEquals(Double.doubleToRawLongBits(-0.0),
                Double.doubleToRawLongBits(t.getDataValue(1, 0).getValueAsDouble()),
                "the fixture holds a -0.0");
        assertEquals("direct", KeyColumns.kindOf(t.reader(0)), "and reads it the direct way");
        KeyColumn[] keys = KeyColumns.of(t, 5, new int[]
        {
                0
        }, null, "test");
        for (GroupKeyPolicy policy : List.of(GroupKeyPolicy.KEEP_MISSING_KEYS,
                GroupKeyPolicy.DROP_MISSING_KEYS))
        {
            GroupIndex index = GroupIndex.build(5, keys,
                    policy.keepMissings() ? null : r -> !KeyColumns.anyBlank(keys, r, policy));
            List<List<Integer>> groups = new ArrayList<>();
            for (int g = 0; g < index.groupCount(); g++)
            {
                List<Integer> rows = new ArrayList<>();
                for (int r : index.rowsOf(g))
                {
                    rows.add(r);
                }
                groups.add(rows);
            }
            assertEquals(List.of(List.of(0, 1, 3, 4), List.of(2)), groups,
                    "0.0 and -0.0 are one key under " + policy);
        }
    }


    /**
     * The installed factory, but a DOUBLE column's buffer stores every value as it is given and is
     * kept as it is at completion. A dynamic proxy rather than a class: the two twins' factory
     * interfaces declare different methods, and this test is byte-identical in both.
     */
    private static DataBufferFactory keepingDoubles(DataBufferFactory delegate)
    {
        return (DataBufferFactory) java.lang.reflect.Proxy
                .newProxyInstance(DataBufferFactory.class.getClassLoader(), new Class<?>[]
                {
                        DataBufferFactory.class
                }, (_, method, args) ->
                {
                    String name = method.getName();
                    if ("createColumnBuffer".equals(name) && args[0] == DataValueType.DOUBLE)
                    {
                        return new DataBufferObject();
                    }
                    if (("finalizeBuffer".equals(name) || "optimize".equals(name))
                            && args[0] instanceof DataBufferObject)
                    {
                        return args[0];
                    }
                    try
                    {
                        return method.invoke(delegate, args);
                    }
                    catch (java.lang.reflect.InvocationTargetException e)
                    {
                        throw e.getCause();
                    }
                });
    }
}
