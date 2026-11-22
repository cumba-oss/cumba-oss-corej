package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.metadata.CdiscDomainResolver;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.study.SplitDatasets;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-oss-corej-cli-memory-thrash} P1: the engine's six inventory walks load a member only
 * to record its facts ({@link InventoryMemberFacts}) — once per run — and afterwards only the
 * members they return. Counted on a fake inventory whose suppliers count every load.
 *
 * <p>
 * <b>Fixture A</b> (no throwing member) takes every arm of the five fact functions at least once
 * ({@link #fixtureATakesEveryArmOfTheFactFunctions}); <b>fixture B</b> = A + two members whose
 * supplier throws ({@code BROKEN}, and {@code SUPPQS1}, a plausible member of the {@code SUPPQS}
 * family); <b>fixture C</b> = A + {@code SuppEg}, a member that resolves but whose {@code RDOMAIN}
 * cell cannot be read — a read some walks never made. The fixtures are shared with
 * {@code InventoryMemberFactsOracleTest}.
 * </p>
 */
class InventoryWalkLoadCountTest
{

    /** The member whose supplier answers {@code null}: re-asked on every walk (MT-4). */
    static final String NULL_MEMBER = "NULLX";

    /** The fixture-B members whose supplier throws: retried on every walk (MT-4). */
    static final List<String> THROWING = List.of("BROKEN", "SUPPQS1");

    /**
     * The fixture-C member that resolves but whose {@code RDOMAIN} cell read throws: never
     * recorded, read as before the memo by every walk.
     */
    static final String UNREADABLE = "SuppEg";

    @AfterEach
    void memoOn()
    {
        InventoryMemberFacts.disabledForTests(false);
    }

    // ------------------------------------------------------------------------------ fixtures

    /**
     * A fake inventory: listed names in order, an exact-case (or, opt-in, case-insensitive)
     * {@code resolve}, the Define's declarations, and a load counter per member (one count per
     * supplier call — a {@code null} or throwing supplier counts too).
     */
    static final class CountingInventory implements DatasetResolver.WithInventory
    {

        private final Map<String, Supplier<@Nullable IDataTable>> suppliers;

        private final Map<String, String> declared;

        private final boolean ignoreCase;

        private final Map<String, Integer> loads = Collections
                .synchronizedMap(new LinkedHashMap<>());

        CountingInventory(Map<String, Supplier<@Nullable IDataTable>> aSuppliers,
                Map<String, String> aDeclared, boolean aIgnoreCase)
        {
            suppliers = aSuppliers;
            declared = aDeclared;
            ignoreCase = aIgnoreCase;
        }


        @Override
        public @Nullable IDataTable resolve(String domainName)
        {
            String key = domainName;
            if (!suppliers.containsKey(key) && ignoreCase)
            {
                key = suppliers.keySet().stream().filter(domainName::equalsIgnoreCase).findFirst()
                        .orElse(domainName);
            }
            Supplier<@Nullable IDataTable> s = suppliers.get(key);
            if (s == null)
            {
                return null;
            }
            loads.merge(key, 1, Integer::sum);
            return s.get();
        }


        @Override
        public Set<String> availableDatasets()
        {
            return Collections.unmodifiableSet(suppliers.keySet());
        }


        @Override
        public @Nullable String declaredDomainOf(String memberName)
        {
            return declared.get(memberName);
        }


        /** The loads per member so far, every listed member present (0 when never loaded). */
        Map<String, Integer> loads()
        {
            Map<String, Integer> out = new LinkedHashMap<>();
            for (String name : suppliers.keySet())
            {
                out.put(name, loads.getOrDefault(name, 0));
            }
            return out;
        }
    }


    /**
     * A fixture: the listed members in inventory order (the suppliers return the same table
     * instance every time, so two inventories over one fixture answer identical tables) and the
     * Define's declarations.
     */
    record Fixture(Map<String, Supplier<@Nullable IDataTable>> suppliers,
            Map<String, String> declared)
    {

        /** A fresh inventory (its own memo scope and its own counters), case-exact. */
        CountingInventory inventory()
        {
            return new CountingInventory(suppliers, declared, false);
        }


        /** The member tables that resolve, by listed name. */
        Map<String, IDataTable> tables()
        {
            Map<String, IDataTable> out = new LinkedHashMap<>();
            suppliers.forEach((name, s) ->
            {
                // a throwing member has no table
                IDataTable t = THROWING.contains(name) ? null : s.get();
                if (t != null)
                {
                    out.put(name, t);
                }
            });
            return out;
        }


        /** The same fixture with the inventory listed in reverse order. */
        Fixture reversed()
        {
            List<String> names = new ArrayList<>(suppliers.keySet());
            Collections.reverse(names);
            Map<String, Supplier<@Nullable IDataTable>> out = new LinkedHashMap<>();
            for (String n : names)
            {
                out.put(n, suppliers.get(n));
            }
            return new Fixture(out, declared);
        }
    }

    /**
     * Fixture A — every member a walk can meet, no throwing one:
     * <ul>
     * <li>{@code AE}: a two-letter member, {@code DOMAIN=AE};</li>
     * <li>{@code QSPH} / {@code QSSL}: the split family {@code QS}, {@code QSORRES} lengths 20 /
     * 40;</li>
     * <li>{@code FACE}: zero rows; the Define declares {@code FA}, its own alias says {@code XF}
     * and its name {@code FACE} — so the two-argument {@code cdiscDomainOf} ({@code FA}) and the
     * one-argument one ({@code XF}) disagree, and it carries {@code XFLNKID};</li>
     * <li>{@code CUST1}: an alias ({@code CU}) and no {@code DOMAIN} column;</li>
     * <li>{@code TI}: neither {@code DOMAIN} nor an alias (the name arm);</li>
     * <li>{@code SUPPQS} ({@code RDOMAIN=QS}); {@code SuppAe}, the exactly-named member of family
     * {@code SUPPAE} spelled in mixed case (so the case-exact {@code byName} misses it and the
     * family loop's exact-name path takes it), whose {@code RDOMAIN=CM} names another family;
     * {@code SQAPMH} ({@code RDOMAIN=APMH});</li>
     * <li>{@code APMH}: {@code APID}, {@code DOMAIN=APMH} (the AP suffix arm,
     * {@code MHLNKID});</li>
     * <li>{@code RELREC};</li>
     * <li>{@code NULLX}: its supplier answers {@code null};</li>
     * <li>the case-exact pair {@code lbch} ({@code DOMAIN=LB}) / {@code LBCH} ({@code DOMAIN=LX},
     * {@code LXLNKID}) — they differ in every fact the oracle reads;</li>
     * <li>{@code EX}: {@code DOMAIN=EX} with the mixed-case column {@code ExLnkId} on a
     * case-sensitive meta ({@code MockTable}'s default) — its {@code --LNKID} is {@code EXLNKID},
     * absent by exact spelling;</li>
     * <li>{@code DS}: {@code DOMAIN=DS} with the lower-case column {@code dslnkid} on a
     * case-<em>insensitive</em> meta — its {@code --LNKID} {@code DSLNKID} is present.</li>
     * </ul>
     */
    static Fixture fixtureA()
    {
        Map<String, IDataTable> t = new LinkedHashMap<>();
        t.put("AE",
                MockTable.of().name("AE").col("STUDYID", "S1").col("DOMAIN", "AE").col("AESEQ", "1")
                        .col("AELNKID", "L1").colMeta("STUDYID", "Study Identifier", 12, null)
                        .colMeta("AELNKID", "Link ID", 8, "$8.").build());
        t.put("QSPH", MockTable.of().name("QSPH").col("STUDYID", "S1").col("DOMAIN", "QS")
                .col("QSORRES", "x").col("QSLNKID", "L1").colMeta("QSORRES", "Result QS", 20, null)
                .colMeta("STUDYID", "Study Id (QS)", 10, null).build());
        t.put("QSSL", MockTable.of().name("QSSL").col("STUDYID", "S1").col("DOMAIN", "QS")
                .col("QSORRES", "y").col("QSLNKID", "L2").colMeta("QSORRES", "Result QS", 40, null)
                .colMeta("STUDYID", "Study Id (QS)", 10, null).build());
        t.put("FACE", MockTable.of().name("FACE").col("STUDYID").col("DOMAIN").col("XFLNKID")
                .metaValue(CdiscDomainResolver.DECLARED_DOMAIN_KEY, "XF").build());
        t.put("CUST1", MockTable.of().name("CUST1").col("STUDYID", "S1").col("CULNKGRP", "G1")
                .metaValue(CdiscDomainResolver.DECLARED_DOMAIN_KEY, "CU").build());
        t.put("TI", MockTable.of().name("TI").col("STUDYID", "S1").col("IETEST", "t").build());
        t.put("SUPPQS", MockTable.of().name("SUPPQS").col("STUDYID", "S1").col("RDOMAIN", "QS")
                .col("QNAM", "Q1").col("QVAL", "v").build());
        t.put("SuppAe", MockTable.of().name("SuppAe").col("STUDYID", "S1").col("RDOMAIN", "CM")
                .col("QNAM", "Q2").col("QVAL", "w").build());
        t.put("SQAPMH", MockTable.of().name("SQAPMH").col("STUDYID", "S1").col("RDOMAIN", "APMH")
                .col("QNAM", "Q3").build());
        t.put("APMH", MockTable.of().name("APMH").col("STUDYID", "S1").col("DOMAIN", "APMH")
                .col("APID", "A1").col("MHTERM", "t").col("MHLNKID", "L3").build());
        t.put("RELREC", MockTable.of().name("RELREC").col("STUDYID", "S1").col("RDOMAIN", "AE")
                .col("USUBJID", "U1").col("RELID", "R1").build());
        t.put("lbch", MockTable.of().name("lbch").col("STUDYID", "S1").col("DOMAIN", "LB")
                .col("LBORRES", "1").build());
        t.put("LBCH", MockTable.of().name("LBCH").col("STUDYID", "S1").col("DOMAIN", "LX")
                .col("LXLNKID", "L4").build());
        t.put("EX", MockTable.of().name("EX").col("STUDYID", "S1").col("DOMAIN", "EX")
                .col("ExLnkId", "L5").build());
        t.put("DS", MockTable.of().name("DS").caseInsensitiveColumnNames().col("STUDYID", "S1")
                .col("DOMAIN", "DS").col("dslnkid", "L6").build());
        Map<String, Supplier<@Nullable IDataTable>> suppliers = new LinkedHashMap<>();
        t.forEach((name, table) -> suppliers.put(name, () -> table));
        suppliers.put(NULL_MEMBER, () -> null);
        return new Fixture(Collections.unmodifiableMap(suppliers), Map.of("FACE", "FA"));
    }


    /** Fixture B: fixture A + {@code BROKEN} and {@code SUPPQS1}, whose suppliers throw. */
    static Fixture fixtureB()
    {
        Fixture a = fixtureA();
        Map<String, Supplier<@Nullable IDataTable>> suppliers = new LinkedHashMap<>(a.suppliers());
        for (String name : THROWING)
        {
            suppliers.put(name, () ->
            {
                throw new IllegalStateException(name + " cannot be read");
            });
        }
        return new Fixture(Collections.unmodifiableMap(suppliers), a.declared());
    }


    /**
     * Fixture C: fixture A + {@link #UNREADABLE}, a supplemental member ({@code RDOMAIN=EG}, named
     * after its family {@code SUPPEG} in mixed case, so the case-exact {@code byName} misses it)
     * that resolves, but whose {@code RDOMAIN} cell read throws. Its {@code DOMAIN}-less name
     * decides its CDISC domain and its columns read fine, so the member walk and
     * {@code cross_dataset_variable_metadata(…, "*")} never read the cell, and the family walk
     * takes it as the exactly-named entry without reading it; its family key and unsplit name read
     * it, so {@code variable_count} and the other families' walks throw, as before.
     */
    static Fixture fixtureC()
    {
        Fixture a = fixtureA();
        Map<String, Supplier<@Nullable IDataTable>> suppliers = new LinkedHashMap<>(a.suppliers());
        IDataTable unreadable = new UnreadableCellTable(MockTable.of().name(UNREADABLE)
                .col("STUDYID", "S1").col("RDOMAIN", "EG").col("QNAM", "Q4").build(), "RDOMAIN");
        suppliers.put(UNREADABLE, () -> unreadable);
        return new Fixture(Collections.unmodifiableMap(suppliers), a.declared());
    }

    /**
     * A table whose cells of one column cannot be read (every cell accessor of that column throws);
     * its meta, row count and every other column read as the wrapped table's.
     */
    static final class UnreadableCellTable implements IDataTable
    {

        private final IDataTable table;

        private final int column;

        UnreadableCellTable(IDataTable aTable, String aColumn)
        {
            table = aTable;
            column = aTable.getMetaData().getColumnIndex(aColumn);
            assertTrue(column >= 0, aColumn);
        }


        private void check(int aColumn)
        {
            if (aColumn == column)
            {
                throw new IllegalStateException(table.getMetaData().getName() + " "
                        + table.getMetaData().getColumn(column).getName() + " cannot be read");
            }
        }


        @Override
        public DataTableMeta getMetaData()
        {
            return table.getMetaData();
        }


        @Override
        public long getRowCount()
        {
            return table.getRowCount();
        }


        @Override
        public @Nullable Object getValue(long aRow, int aColumn)
        {
            check(aColumn);
            return table.getValue(aRow, aColumn);
        }


        @Override
        public IDataValue getDataValue(long aRow, int aColumn)
        {
            check(aColumn);
            return table.getDataValue(aRow, aColumn);
        }


        @Override
        public IDataTableColumn getColumn(int aColumn)
        {
            check(aColumn);
            return table.getColumn(aColumn);
        }
    }

    // ------------------------------------------------------------------------------ helpers

    static EvalRun run(IDataTable table, DatasetResolver resolver)
    {
        return EvalRun.fullRange(EvaluationContext.builder().table(table).ruleId("MT-P1")
                .datasetResolver(resolver).build());
    }


    static List<@Nullable Vector> args(@Nullable Object... statics)
    {
        List<@Nullable Vector> out = new ArrayList<>();
        for (Object s : statics)
        {
            out.add(s == null ? null : ConstVector.of(s));
        }
        return out;
    }


    static @Nullable Object value(Vector v)
    {
        assertInstanceOf(ConstVector.class, v, "a dataset-level value is one broadcast constant");
        net.cumba.corej.core.expr.eval.TypedValue first = v.value(0);
        return first.isMissing() ? null : first.present();
    }


    /** The members loaded since {@code before}, by name, with how often. */
    private static Map<String, Integer> delta(Map<String, Integer> before, CountingInventory inv)
    {
        Map<String, Integer> out = new LinkedHashMap<>();
        inv.loads().forEach((name, n) ->
        {
            int d = n - before.getOrDefault(name, 0);
            if (d != 0)
            {
                out.put(name, d);
            }
        });
        return out;
    }


    /** Every listed member once. */
    private static Map<String, Integer> everyMemberOnce(Fixture f)
    {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String name : f.suppliers().keySet())
        {
            out.put(name, 1);
        }
        return out;
    }


    /** Only the null member's supplier call (and, on fixture B, the throwing members'). */
    private static Map<String, Integer> unrecordedOnly(Fixture f)
    {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String name : f.suppliers().keySet())
        {
            if (name.equals(NULL_MEMBER) || THROWING.contains(name))
            {
                out.put(name, 1);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------------------ cases


    /** (precondition) The fixtures take every arm of the five fact functions at least once. */
    @Test
    void fixtureATakesEveryArmOfTheFactFunctions()
    {
        Fixture a = fixtureA();
        CountingInventory inv = a.inventory();
        Map<String, IDataTable> t = a.tables();
        // cdiscDomainOf, two-argument: cell / Define / alias / name — the cell arm on QSPH, whose
        // name would say QSPH
        assertEquals("QSPH", SplitDatasets.unsplitName("QSPH"));
        assertEquals("QS", CdiscDomainResolver.cdiscDomainOf(t.get("QSPH"), inv));
        assertEquals("FA", CdiscDomainResolver.cdiscDomainOf(t.get("FACE"), inv));
        assertEquals("CU", CdiscDomainResolver.cdiscDomainOf(t.get("CUST1"), inv));
        assertEquals("TI", CdiscDomainResolver.cdiscDomainOf(t.get("TI"), inv));
        // one-argument: cell / alias / name — FACE's alias, not its Define
        assertEquals("QS", CdiscDomainResolver.cdiscDomainOf(t.get("QSPH")));
        assertEquals("XF", CdiscDomainResolver.cdiscDomainOf(t.get("FACE")));
        assertEquals("TI", CdiscDomainResolver.cdiscDomainOf(t.get("TI")));
        // unsplitNameFromData: cell / alias / RDOMAIN / name
        assertEquals("QS", DatasetIdentity.unsplitNameFromData(t.get("QSPH")));
        assertEquals("CU", DatasetIdentity.unsplitNameFromData(t.get("CUST1")));
        assertEquals("SUPPQS", DatasetIdentity.unsplitNameFromData(t.get("SUPPQS")));
        assertEquals("TI", DatasetIdentity.unsplitNameFromData(t.get("TI")));
        // suppFamilyKey: SUPP / SQ / null
        assertEquals("SUPPQS", DatasetIdentity.suppFamilyKey(t.get("SUPPQS")));
        assertEquals("SUPPCM", DatasetIdentity.suppFamilyKey(t.get("SuppAe")));
        assertEquals("SQAPMH", DatasetIdentity.suppFamilyKey(t.get("SQAPMH")));
        assertEquals(null, DatasetIdentity.suppFamilyKey(t.get("AE")));
        // variableWildcardPrefix: SUPP / SQ => "", the AP suffix, plain
        assertEquals("", prefixOf(t.get("SUPPQS")));
        assertEquals("", prefixOf(t.get("SQAPMH")));
        assertEquals("MH", prefixOf(t.get("APMH")));
        assertEquals("QS", prefixOf(t.get("QSPH")));
        assertEquals("XF", prefixOf(t.get("FACE")));
        // domainOfDataset: the no-load arms (SUPP / SQ / RELREC / AP) and the load arm
        Map<String, Integer> before = inv.loads();
        assertEquals(null, DatasetIdentity.domainOfDataset("SUPPQS", inv));
        assertEquals(null, DatasetIdentity.domainOfDataset("SQAPMH", inv));
        assertEquals(null, DatasetIdentity.domainOfDataset("RELREC", inv));
        assertEquals("APMH", DatasetIdentity.domainOfDataset("APMH", inv));
        assertEquals(Map.of(), delta(before, inv), "the no-load arms load nothing");
        assertEquals("FA", DatasetIdentity.domainOfDataset("FACE", inv));
        assertEquals("NU", DatasetIdentity.domainOfDataset(NULL_MEMBER, inv),
                "a null resolve falls back to the name prefix");
        assertEquals(Map.of("FACE", 1, NULL_MEMBER, 1), delta(before, inv));
        // the case-exact pair and the case-sensitive mixed-case column
        assertEquals("LB", CdiscDomainResolver.cdiscDomainOf(t.get("lbch"), inv));
        assertEquals("LX", CdiscDomainResolver.cdiscDomainOf(t.get("LBCH"), inv));
        assertTrue(t.get("EX").getMetaData().isColumnNameCaseSensitive());
        assertEquals(-1, t.get("EX").getMetaData().getColumnIndex("EXLNKID"));
        assertFalse(t.get("DS").getMetaData().isColumnNameCaseSensitive());
        assertTrue(t.get("DS").getMetaData().getColumnIndex("DSLNKID") >= 0);
        // the recorded facts are those values
        InventoryMemberFacts.Facts face = InventoryMemberFacts.of(t.get("FACE"), inv);
        assertEquals("FA", face.cdiscDomain());
        assertEquals("XF", face.wildcardPrefix());
        assertEquals("XF", face.unsplitName());
        assertTrue(face.hasColumn("XFLNKID"));
        InventoryMemberFacts.Facts ex = InventoryMemberFacts.of(t.get("EX"), inv);
        assertTrue(ex.hasColumn("ExLnkId"));
        assertTrue(!ex.hasColumn("EXLNKID"), "exact spelling on a case-sensitive meta");
        InventoryMemberFacts.Facts ds = InventoryMemberFacts.of(t.get("DS"), inv);
        assertTrue(ds.hasColumn("DSLNKID"), "any spelling on a case-insensitive meta");
        assertTrue(ds.hasColumn("dslnkid"));
        // fixture C: the unreadable member resolves, its domain, prefix and columns read, its
        // family key and unsplit name do not
        Fixture c = fixtureC();
        CountingInventory cInv = c.inventory();
        IDataTable unreadable = cInv.resolve(UNREADABLE);
        assertNotNull(unreadable);
        assertEquals(UNREADABLE, CdiscDomainResolver.cdiscDomainOf(unreadable, cInv));
        assertEquals("", prefixOf(unreadable));
        assertEquals(3, InventoryMemberFacts.columnsOf(unreadable.getMetaData()).size());
        assertThrows(IllegalStateException.class, () -> DatasetIdentity.suppFamilyKey(unreadable));
        assertThrows(IllegalStateException.class,
                () -> DatasetIdentity.unsplitNameFromData(unreadable));
    }


    private static @Nullable String prefixOf(IDataTable table)
    {
        return DatasetIdentity.variableWildcardPrefix(table, DatasetIdentity.domainPrefix(table));
    }


    /**
     * (1) On fixture B, two different absent two-letter names: the first walk resolves every
     * member, the second exactly the unrecorded ones (the throwing and the null member) — before
     * the memo, every member again.
     */
    @Test
    void theSecondMemberWalkLoadsOnlyTheUnrecordedMembers()
    {
        Fixture b = fixtureB();
        CountingInventory inv = b.inventory();
        Map<String, Integer> before = inv.loads();
        assertInstanceOf(DomainResolution.Absent.class,
                SplitDomainResolution.resolve(inv, "BE", null));
        assertEquals(everyMemberOnce(b), delta(before, inv), "the first walk loads every member");
        before = inv.loads();
        assertInstanceOf(DomainResolution.Absent.class,
                SplitDomainResolution.resolve(inv, "CE", null));
        assertEquals(unrecordedOnly(b), delta(before, inv),
                "the second walk loads only the members it could not record");
    }


    /**
     * (2) {@code variable_count("--LNKID")} in two dataset contexts on fixture A: the second loads
     * nothing but the null member's supplier call; on fixture B it throws, as before.
     */
    @Test
    void variableCountAnswersTheSecondContextFromTheFacts()
    {
        Fixture a = fixtureA();
        CountingInventory inv = a.inventory();
        Map<String, IDataTable> t = a.tables();
        Object first = value(ScalarMetadataFunctions.variableCount(run(t.get("AE"), inv),
                args("--LNKID", null)));
        // AELNKID, QS (QSPH / QSSL once), XFLNKID (FACE's one-argument prefix), MHLNKID (APMH),
        // LXLNKID (LBCH), DS's dslnkid on its case-insensitive meta; EX's ExLnkId is not EXLNKID
        // on its case-sensitive meta
        assertEquals(6L, first);
        Map<String, Integer> before = inv.loads();
        assertEquals(first, value(ScalarMetadataFunctions.variableCount(run(t.get("QSPH"), inv),
                args("--LNKID", null))));
        assertEquals(unrecordedOnly(a), delta(before, inv),
                "the second context loads nothing but the null member");
        Fixture b = fixtureB();
        CountingInventory broken = b.inventory();
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> ScalarMetadataFunctions.variableCount(run(t.get("AE"), broken),
                        args("--LNKID", null)));
        assertEquals("BROKEN cannot be read", thrown.getMessage(), "a throwing member propagates");
    }


    /**
     * (3) After one member walk on fixture A: {@code availableDomains}, {@code domainOfDataset} for
     * every listed name, {@code split_sibling_length_mismatch} and
     * {@code cross_dataset_variable_metadata(…, "*")} load nothing but the null member.
     */
    @Test
    void theInventoryReadersAnswerFromTheFactsAfterOneWalk()
    {
        Fixture a = fixtureA();
        CountingInventory inv = a.inventory();
        Map<String, IDataTable> t = a.tables();
        SplitDomainResolution.resolve(inv, "BE", null);
        Map<String, Integer> before = inv.loads();
        Set<String> domains = inv.availableDomains();
        assertEquals(Set.of("AE", "QS", "FA", "CU", "TI", "APMH", "NU", "LB", "LX", "EX", "DS", ""),
                domains);
        assertEquals(unrecordedOnly(a), delta(before, inv), "availableDomains");
        before = inv.loads();
        for (String name : a.suppliers().keySet())
        {
            DatasetIdentity.domainOfDataset(name, inv);
        }
        assertEquals(unrecordedOnly(a), delta(before, inv), "domainOfDataset of every listed name");
        before = inv.loads();
        assertEquals(List.of("QSORRES"), value(
                InventoryLists.splitSiblingLengthMismatch(run(t.get("QSPH"), inv), List.of())));
        assertEquals(unrecordedOnly(a), delta(before, inv), "split_sibling_length_mismatch");
        before = inv.loads();
        // the "*" scan's SDTM carriers are read for an ADaM dataset under evaluation (EGA-D2 of
        // PLAN-engine-gap-adam-products-codelists-domain-wildcard): an analysis primary outside
        // the inventory, so the walk itself is what is counted
        Object labels = value(ScalarMetadataFunctions
                .crossDatasetVariableMetadata(run(analysisPrimary(), inv), args("label", "*")));
        VariableMetadataResult result = assertInstanceOf(VariableMetadataResult.class, labels);
        assertEquals("Result QS", result.getForVariable("QSORRES"),
                "QSPH, the first carrier of QSORRES in name order, answers its label");
        assertEquals(unrecordedOnly(a), delta(before, inv), "cross_dataset_variable_metadata");
    }


    /**
     * (4) On fixture B a throwing member records nothing: every walk resolves it exactly once more,
     * whether the walk tolerates the failure (the member walk) or propagates it.
     */
    @Test
    void aThrowingMemberIsResolvedOncePerWalk()
    {
        Fixture b = fixtureB();
        CountingInventory inv = b.inventory();
        for (String absent : List.of("BE", "CE", "DE"))
        {
            Map<String, Integer> before = inv.loads();
            SplitDomainResolution.resolve(inv, absent, null);
            Map<String, Integer> d = delta(before, inv);
            for (String name : THROWING)
            {
                assertEquals(1, d.get(name), name + " in the walk for " + absent);
            }
        }
        Map<String, Integer> before = inv.loads();
        assertThrows(IllegalStateException.class, inv::availableDomains,
                "domainOfDataset propagates a throwing member, as before");
        assertEquals(1, delta(before, inv).get("BROKEN"));
    }


    /**
     * (7) The family walk after one member walk: {@code SUPPQS} loads its exactly-named entry and,
     * on fixture B, its throwing plausible member {@code SUPPQS1} — never {@code SuppAe} or
     * {@code SQAPMH}, whose recorded family keys are other families.
     */
    @Test
    void theFamilyWalkLoadsOnlyTheEntriesItCannotExclude()
    {
        Map<Fixture, Map<String, Integer>> expected = new LinkedHashMap<>();
        expected.put(fixtureA(), Map.of("SUPPQS", 1));
        expected.put(fixtureB(), Map.of("SUPPQS", 1, "SUPPQS1", 1));
        expected.forEach((fixture, loads) ->
        {
            CountingInventory inv = fixture.inventory();
            SplitDomainResolution.resolve(inv, "BE", null);
            Map<String, Integer> before = inv.loads();
            List<String> members = new ArrayList<>();
            for (IDataTable member : SplitDomainResolution.suppFamilyMembers(inv, "SUPPQS", null))
            {
                members.add(member.getMetaData().getName());
            }
            assertEquals(List.of("SUPPQS"), members);
            assertEquals(loads, delta(before, inv), "the family walk");
        });
    }


    /**
     * (8) On fixture C the member whose {@code RDOMAIN} cell cannot be read is never recorded, and
     * every walk reads it as before the memo: the walks that never read the cell still answer it
     * (the member walk and the family walk take it, {@code cross_dataset_variable_metadata(…,
     * "*")} reads its columns); each walk loads it once more.
     */
    @Test
    void aMemberWhoseFactReadThrowsIsReadAsBefore()
    {
        Fixture c = fixtureC();
        CountingInventory inv = c.inventory();
        Map<String, IDataTable> t = c.tables();
        SplitDomainResolution.resolve(inv, "BE", null);
        assertEquals(null, InventoryMemberFacts.memo(inv).recorded(UNREADABLE), "not recorded");
        Map<String, Integer> before = inv.loads();
        assertEquals(List.of(t.get(UNREADABLE)),
                SplitDomainResolution.membersOf(inv, UNREADABLE.toUpperCase(Locale.ROOT), null),
                "the member walk never read RDOMAIN");
        assertEquals(Map.of(NULL_MEMBER, 1, UNREADABLE, 1), delta(before, inv), "membersOf");
        before = inv.loads();
        assertEquals(List.of(t.get(UNREADABLE)),
                SplitDomainResolution.suppFamilyMembers(inv, "SUPPEG", null),
                "the exactly-named entry is a member unread");
        assertEquals(null, SplitDomainResolution.suppFamilyLoadFailure(inv, "EG", null));
        assertEquals(Map.of(UNREADABLE, 1), delta(before, inv), "suppFamilyMembers");
        before = inv.loads();
        VariableMetadataResult labels = assertInstanceOf(VariableMetadataResult.class,
                value(ScalarMetadataFunctions.crossDatasetVariableMetadata(
                        run(analysisPrimary(), inv), args("label", "*"))));
        assertEquals("Result QS", labels.getForVariable("QSORRES"));
        assertEquals(Map.of(NULL_MEMBER, 1, UNREADABLE, 1), delta(before, inv),
                "cross_dataset_variable_metadata reads its columns");
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> ScalarMetadataFunctions.variableCount(run(t.get("AE"), inv),
                        args("--LNKID", null)));
        assertEquals("SuppEg RDOMAIN cannot be read", thrown.getMessage(),
                "variable_count reads its unsplit name and propagates, as before");
    }


    /** (5) The memo is per run: a second resolver instance walks every member again. */
    @Test
    void aSecondResolverInstanceWalksAgain()
    {
        Fixture a = fixtureA();
        CountingInventory first = a.inventory();
        SplitDomainResolution.resolve(first, "BE", null);
        SplitDomainResolution.resolve(first, "CE", null);
        CountingInventory second = a.inventory();
        SplitDomainResolution.resolve(second, "BE", null);
        assertEquals(everyMemberOnce(a), second.loads(), "a new run records afresh");
    }


    /**
     * (6) {@code domainOfDataset} keeps the path it took before the memo for a case variant of a
     * listed name, a name the inventory does not list, and a resolver without an inventory: it
     * resolves every time, even when the listed spelling is recorded.
     */
    @Test
    void domainOfDatasetConsultsTheMemoForAnExactlyListedNameOnly()
    {
        Fixture a = fixtureA();
        IDataTable ae = a.tables().get("AE");
        assertNotNull(ae);
        Map<String, Supplier<@Nullable IDataTable>> one = new LinkedHashMap<>();
        one.put("AE", () -> ae);
        CountingInventory inv = new CountingInventory(one, Map.of(), true);
        SplitDomainResolution.resolve(inv, "BE", null); // a walk: AE is recorded
        assertEquals(Map.of("AE", 1), inv.loads());
        assertEquals("AE", DatasetIdentity.domainOfDataset("ae", inv));
        assertEquals("AE", DatasetIdentity.domainOfDataset("ae", inv));
        assertEquals(Map.of("AE", 3), inv.loads(), "a case variant resolves every time");
        assertEquals("ZZ", DatasetIdentity.domainOfDataset("ZZ", inv), "unlisted: the prefix");
        int[] plainLoads =
        {
                0
        };
        DatasetResolver plain = name ->
        {
            plainLoads[0]++;
            return "AE".equals(name) ? ae : null;
        };
        assertEquals("AE", DatasetIdentity.domainOfDataset("AE", plain));
        assertEquals("AE", DatasetIdentity.domainOfDataset("AE", plain));
        assertEquals(2, plainLoads[0], "a resolver without an inventory resolves every time");
    }


    /**
     * An ADaM dataset under evaluation that is no member of the inventory: the
     * {@code cross_dataset_variable_metadata(…, "*")} walk reads the SDTM carriers only for an
     * analysis primary (EGA-D2), and a primary outside the inventory is neither loaded nor
     * excluded.
     */
    private static IDataTable analysisPrimary()
    {
        return MockTable.of().name("ADXX").col("STUDYID", "S1").build();
    }
}
