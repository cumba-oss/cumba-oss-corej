package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import net.cumba.corej.core.exec.InventoryWalkLoadCountTest.CountingInventory;
import net.cumba.corej.core.exec.InventoryWalkLoadCountTest.Fixture;
import net.cumba.datatable.DataTableColumnMeta;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-oss-corej-cli-memory-thrash} MT-4: the facts memo ({@link InventoryMemberFacts})
 * changes which members the inventory walks <em>load</em>, never what they <em>answer</em>. One
 * script of every walk's reader runs twice over the same fixture — memo on, and memo off through
 * the seam (the code paths before the memo) — and the two traces must be equal: resolutions
 * (tables, member order, {@code Invalid} messages), member lists, {@code variable_count},
 * {@code availableDomains}, {@code domainOfDataset} (every listed name, case variants, unlisted
 * names, a resolver without an inventory), {@code split_sibling_length_mismatch},
 * {@code cross_dataset_variable_metadata(…, "*")} for each field, and, where a reader throws, the
 * exception's class and message. Every step runs first on a fresh inventory of its own (so its own
 * record-on-first-load path answers), then every reader runs twice on one inventory (so the later
 * ones answer from facts recorded by the others). Over fixtures A, B and C of
 * {@link InventoryWalkLoadCountTest} and each in reverse inventory order. Plus retention: no
 * {@link IDataTable} is reachable from a recorded fact.
 */
class InventoryMemberFactsOracleTest
{

    private static final List<String> FIELDS = List.of("label", "data_type", "length", "format");

    @AfterEach
    void memoOn()
    {
        // the seam is static and Pitest reuses worker JVMs: a seam left off would blind every
        // later test (the SplitSuppFamilyResolutionTest precedent)
        InventoryMemberFacts.disabledForTests(false);
    }


    @Test
    void fixtureAAnswersTheSameWithAndWithoutTheMemo()
    {
        assertSameTrace(InventoryWalkLoadCountTest.fixtureA());
    }


    @Test
    void fixtureBAnswersTheSameWithAndWithoutTheMemo()
    {
        assertSameTrace(InventoryWalkLoadCountTest.fixtureB());
    }


    @Test
    void fixtureCAnswersTheSameWithAndWithoutTheMemo()
    {
        assertSameTrace(InventoryWalkLoadCountTest.fixtureC());
    }


    @Test
    void aPermutedInventoryAnswersTheSameWithAndWithoutTheMemo()
    {
        assertSameTrace(InventoryWalkLoadCountTest.fixtureA().reversed());
        assertSameTrace(InventoryWalkLoadCountTest.fixtureB().reversed());
        assertSameTrace(InventoryWalkLoadCountTest.fixtureC().reversed());
    }


    /** Retention: a recorded fact reaches strings, column metadata and flags — never a table. */
    @Test
    void noTableIsReachableFromARecordedFact()
    {
        Fixture a = InventoryWalkLoadCountTest.fixtureA();
        CountingInventory inv = a.inventory();
        SplitDomainResolution.resolve(inv, "BE", null);
        int recorded = 0;
        for (String name : a.suppliers().keySet())
        {
            InventoryMemberFacts.Facts facts = InventoryMemberFacts.memo(inv).recorded(name);
            if (name.equals(InventoryWalkLoadCountTest.NULL_MEMBER))
            {
                assertEquals(null, facts, "a null resolve records nothing");
                continue;
            }
            assertNotNull(facts, name + " is recorded by the walk");
            recorded++;
            assertNoTableReachable(facts, name);
        }
        assertEquals(a.tables().size(), recorded);
    }

    // ------------------------------------------------------------------------------ the script


    private static void assertSameTrace(Fixture fixture)
    {
        InventoryMemberFacts.disabledForTests(true);
        List<String> off = trace(fixture);
        InventoryMemberFacts.disabledForTests(false);
        List<String> on = trace(fixture);
        assertEquals(off.size(), on.size());
        for (int i = 0; i < off.size(); i++)
        {
            assertEquals(off.get(i), on.get(i), "step " + i);
        }
        assertTrue(off.size() > 100, "the script ran: " + off.size() + " steps");
    }

    /**
     * One reader of the script: its steps, appended to {@code out}. Each step takes its inventory
     * from {@code invs} once — the one shared inventory in the combined script, a fresh one in the
     * first-on-a-fresh-inventory pass.
     */
    @FunctionalInterface
    private interface Reader
    {

        void run(Fixture fixture, Supplier<CountingInventory> invs, List<String> out);
    }

    /** The readers, in the order the combined script runs them. */
    private static final List<Reader> READERS = List.of(InventoryMemberFactsOracleTest::resolutions,
            (_, invs, out) -> memberLists(invs, out), (_, invs, out) -> familyMembers(invs, out),
            (_, invs, out) -> familyLoadFailures(invs, out), (fixture, invs, out) ->
            {
                CountingInventory inv = invs.get();
                out.add(step("availableDomains", () -> String.valueOf(inv.availableDomains())));
            }, (fixture, invs, out) ->
            {
                CountingInventory inv = invs.get();
                out.add(step("study_domains", () -> String
                        .valueOf(InventoryWalkLoadCountTest.value(InventoryLists.studyDomains(
                                InventoryWalkLoadCountTest.run(fixture.tables().get("AE"), inv),
                                List.of())))));
            }, InventoryMemberFactsOracleTest::domainsOfDatasets,
            InventoryMemberFactsOracleTest::variableCounts,
            InventoryMemberFactsOracleTest::lengthMismatches,
            InventoryMemberFactsOracleTest::crossDatasetMetadata);

    /**
     * The script: every step of every reader first on a fresh inventory of its own (its own memo
     * scope — the step's record-on-first-load path answers), then every reader twice on one fresh
     * inventory (an order that makes later readers read recorded facts).
     */
    static List<String> trace(Fixture fixture)
    {
        List<String> out = new ArrayList<>();
        for (Reader reader : READERS)
        {
            List<String> first = new ArrayList<>();
            reader.run(fixture, fixture::inventory, first);
            for (String line : first)
            {
                out.add("fresh: " + line);
            }
        }
        CountingInventory shared = fixture.inventory();
        for (int round = 0; round < 2; round++)
        {
            for (Reader reader : READERS)
            {
                reader.run(fixture, () -> shared, out);
            }
        }
        return out;
    }


    private static void resolutions(Fixture fixture, Supplier<CountingInventory> invs,
            List<String> out)
    {
        Map<String, IDataTable> tables = fixture.tables();
        for (String name : List.of("BE", "QS", "LB", "LX", "FA", "XF", "CU", "TI", "EX", "DS", "AE",
                "MH", "NU", "SUPPQS", "SUPPAE", "SQAPMH", "SUPPCM", "SUPPLB", "SUPPEG", "APMH",
                "ae", "qs", "ds", "lbch", "LBCH", "SuppAe", "suppae", "SuppEg"))
        {
            CountingInventory inv = invs.get();
            out.add(step("resolve " + name,
                    () -> describe(SplitDomainResolution.resolve(inv, name, "ORACLE"), tables)));
        }
    }


    private static void memberLists(Supplier<CountingInventory> invs, List<String> out)
    {
        for (String domain : List.of("QS", "qs", "LB", "LX", "FA", "XF", "CU", "TI", "EX", "DS",
                "APMH", "AE", "SUPPEG", "ZZ", ""))
        {
            CountingInventory inv = invs.get();
            out.add(step("membersOf " + domain,
                    () -> names(SplitDomainResolution.membersOf(inv, domain, "ORACLE"))));
        }
    }


    private static void familyMembers(Supplier<CountingInventory> invs, List<String> out)
    {
        for (String family : List.of("SUPPQS", "SUPPAE", "SQAPMH", "SUPPCM", "SuppAe", "SUPPLB",
                "SUPPEG"))
        {
            CountingInventory inv = invs.get();
            out.add(step("suppFamilyMembers " + family,
                    () -> names(SplitDomainResolution.suppFamilyMembers(inv, family, "ORACLE"))));
        }
    }


    private static void familyLoadFailures(Supplier<CountingInventory> invs, List<String> out)
    {
        for (String domain : List.of("QS", "AE", "APMH", "CM", "LB", "EG"))
        {
            CountingInventory inv = invs.get();
            out.add(step("suppFamilyLoadFailure " + domain, () -> String
                    .valueOf(SplitDomainResolution.suppFamilyLoadFailure(inv, domain, "ORACLE"))));
        }
    }


    private static void domainsOfDatasets(Fixture fixture, Supplier<CountingInventory> invs,
            List<String> out)
    {
        List<String> names = new ArrayList<>(fixture.suppliers().keySet());
        names.addAll(List.of("ae", "Ae", "lBcH", "suppqs", "ZZ", "Q", "", "SUPPXX", "APXX"));
        for (String name : names)
        {
            CountingInventory inv = invs.get();
            out.add(step("domainOfDataset " + name,
                    () -> String.valueOf(DatasetIdentity.domainOfDataset(name, inv))));
            out.add(step("domainOfDataset(plain) " + name,
                    () -> String.valueOf(DatasetIdentity.domainOfDataset(name, plain(fixture)))));
        }
    }


    private static void variableCounts(Fixture fixture, Supplier<CountingInventory> invs,
            List<String> out)
    {
        for (Map.Entry<String, IDataTable> e : fixture.tables().entrySet())
        {
            for (String template : List.of("--LNKID", "--LNKGRP", "STUDYID", "--SEQ", "QNAM",
                    "--TERM"))
            {
                CountingInventory inv = invs.get();
                out.add(step("variable_count " + template + " @" + e.getKey(),
                        () -> String.valueOf(InventoryWalkLoadCountTest
                                .value(ScalarMetadataFunctions.variableCount(
                                        InventoryWalkLoadCountTest.run(e.getValue(), inv),
                                        InventoryWalkLoadCountTest.args(template, null))))));
            }
        }
    }


    private static void lengthMismatches(Fixture fixture, Supplier<CountingInventory> invs,
            List<String> out)
    {
        for (Map.Entry<String, IDataTable> e : fixture.tables().entrySet())
        {
            CountingInventory inv = invs.get();
            out.add(step("split_sibling_length_mismatch @" + e.getKey(), () -> String.valueOf(
                    InventoryWalkLoadCountTest.value(InventoryLists.splitSiblingLengthMismatch(
                            InventoryWalkLoadCountTest.run(e.getValue(), inv), List.of())))));
        }
    }


    private static void crossDatasetMetadata(Fixture fixture, Supplier<CountingInventory> invs,
            List<String> out)
    {
        Map<String, IDataTable> tables = fixture.tables();
        for (Map.Entry<String, IDataTable> e : tables.entrySet())
        {
            for (String field : FIELDS)
            {
                CountingInventory inv = invs.get();
                out.add(step("cross_dataset_variable_metadata " + field + " @" + e.getKey(),
                        () -> describe(
                                InventoryWalkLoadCountTest
                                        .value(ScalarMetadataFunctions.crossDatasetVariableMetadata(
                                                InventoryWalkLoadCountTest.run(e.getValue(), inv),
                                                InventoryWalkLoadCountTest.args(field, "*"))),
                                tables)));
            }
        }
    }


    /** A resolver without an inventory over the same suppliers. */
    private static DatasetResolver plain(Fixture fixture)
    {
        return name ->
        {
            var s = fixture.suppliers().get(name);
            return s == null ? null : s.get();
        };
    }


    private static String step(String what, Supplier<String> body)
    {
        try
        {
            return what + " => " + body.get();
        }
        catch (RuntimeException e)
        {
            return what + " => threw " + e.getClass().getName() + ": " + e.getMessage();
        }
    }


    private static String describe(DomainResolution resolution, Map<String, IDataTable> tables)
    {
        return switch (resolution)
        {
        case DomainResolution.Table t -> "table " + describe(t.table(), tables);
        case DomainResolution.Absent _ -> "absent";
        case DomainResolution.Invalid inv -> "invalid " + inv.domain() + ": " + inv.message();
        };
    }


    /**
     * A fixture member by its listed name (identity); any other table — a union, built per
     * inventory — by name, rows and columns.
     */
    private static String describe(IDataTable table, Map<String, IDataTable> tables)
    {
        for (Map.Entry<String, IDataTable> e : tables.entrySet())
        {
            if (e.getValue() == table)
            {
                return "member " + e.getKey();
            }
        }
        List<String> columns = new ArrayList<>();
        for (DataTableColumnMeta c : InventoryMemberFacts.columnsOf(table.getMetaData()))
        {
            columns.add(c.getName());
        }
        return "built " + table.getMetaData().getName() + " rows=" + table.getRowCount() + " "
                + columns;
    }


    /**
     * A {@code cross_dataset_variable_metadata} result: its value for every column name of the
     * fixture, in three spellings.
     */
    private static String describe(Object result, Map<String, IDataTable> tables)
    {
        if (!(result instanceof VariableMetadataResult vmr))
        {
            return String.valueOf(result);
        }
        Set<String> names = new TreeSet<>();
        for (IDataTable t : tables.values())
        {
            for (DataTableColumnMeta c : InventoryMemberFacts.columnsOf(t.getMetaData()))
            {
                names.add(c.getName());
                names.add(c.getName().toUpperCase(java.util.Locale.ROOT));
                names.add(c.getName().toLowerCase(java.util.Locale.ROOT));
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String n : names)
        {
            sb.append(n).append('=').append(vmr.getForVariable(n)).append(';');
        }
        return sb.toString();
    }


    /**
     * Members by name, in order. Not by identity hash: a union is built per inventory, but the
     * members are the fixture's own tables.
     */
    private static String names(List<IDataTable> members)
    {
        List<String> out = new ArrayList<>();
        for (IDataTable t : members)
        {
            out.add(t.getMetaData().getName() + "#" + System.identityHashCode(t));
        }
        return out.toString();
    }

    // ------------------------------------------------------------------------------ retention


    /**
     * Walks the object graph of {@code root} (fields of our own classes, arrays, collections, maps)
     * and fails on the first {@link IDataTable} it reaches.
     */
    private static void assertNoTableReachable(Object root, String member)
    {
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Object> todo = new ArrayDeque<>();
        todo.push(root);
        int visited = 0;
        while (!todo.isEmpty())
        {
            Object o = todo.pop();
            if (!seen.add(o))
            {
                continue;
            }
            visited++;
            if (o instanceof IDataTable)
            {
                fail("a table is reachable from the facts of " + member + ": " + o);
            }
            Class<?> type = o.getClass();
            if (o instanceof String || o instanceof Number || o instanceof Boolean
                    || o instanceof Character || o instanceof Enum<?> || o instanceof Class<?>)
            {
                continue;
            }
            if (type.isArray())
            {
                if (!type.getComponentType().isPrimitive())
                {
                    for (int i = 0; i < Array.getLength(o); i++)
                    {
                        push(todo, Array.get(o, i));
                    }
                }
                continue;
            }
            if (o instanceof Collection<?> c)
            {
                c.forEach(e -> push(todo, e));
                continue;
            }
            if (o instanceof Map<?, ?> m)
            {
                m.forEach((k, v) ->
                {
                    push(todo, k);
                    push(todo, v);
                });
                continue;
            }
            assertFalse(type.getName().startsWith("java."),
                    "an unexpected JDK type in the facts of " + member + ": " + type);
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass())
            {
                for (Field f : c.getDeclaredFields())
                {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive())
                    {
                        continue;
                    }
                    f.setAccessible(true);
                    try
                    {
                        push(todo, f.get(o));
                    }
                    catch (IllegalAccessException e)
                    {
                        fail("cannot read " + f + ": " + e);
                    }
                }
            }
        }
        assertTrue(visited > 3, "the walk reached the column metadata: " + visited);
    }


    private static void push(Deque<Object> todo, Object o)
    {
        if (o != null)
        {
            todo.push(o);
        }
    }

}
