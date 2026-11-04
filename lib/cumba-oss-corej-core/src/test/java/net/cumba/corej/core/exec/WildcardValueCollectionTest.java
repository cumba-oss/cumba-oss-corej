package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.IDataValue;
import org.junit.jupiter.api.Test;

/**
 * Covers {@link ValueResolver#resolveWildcardValues} — the one piece of value-position resolution
 * the compiled native plan still delegates, because it must enumerate matching columns against the
 * row's driver values.
 *
 * <p>
 * Previously reached only through the legacy {@code is_(not_)contained_by} leaves; with those gone
 * the local-table and foreign-dataset branches (and both failure modes) need direct coverage.
 * </p>
 */
class WildcardValueCollectionTest
{

    private static OperandSubstitutor.Wildcard wildcard(String operand)
    {
        OperandSubstitutor.ParsedOperand parsed = OperandSubstitutor.parse(operand);
        assertTrue(parsed instanceof OperandSubstitutor.Wildcard,
                operand + " must parse as a wildcard operand");
        return (OperandSubstitutor.Wildcard) parsed;
    }


    private static EvaluationContext ctx(IDataTable table, Map<String, IDataTable> datasets,
            Map<String, JoinLookup> joins)
    {
        return EvaluationContext.builder().table(table)
                .datasetResolver(name -> name == null ? null : datasets.get(name))
                .mergedView(ExecCalls.joinsView(joins)).variables(new LinkedHashMap<>()).build();
    }


    private static Map<String, IDataTable> map(Object... pairs)
    {
        Map<String, IDataTable> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2)
        {
            m.put((String) pairs[i], (IDataTable) pairs[i + 1]);
        }
        return m;
    }


    /**
     * A {@link JoinLookup} that answers from a fixed column-name -> value map, enumerating
     * {@code source}'s columns (the merged schema's part — T2 L4: every lookup a wildcard
     * enumerates answers its own column set; the inventory fallback is retired).
     */
    private static JoinLookup joinReturning(Map<String, String> byColumn, IDataTable source)
    {
        return new JoinLookup()
        {

            @Override
            public List<net.cumba.datatable.DataTableColumnMeta> columns()
            {
                return List.of(source.getMetaData().getColumns());
            }


            @Override
            public IDataValue lookupValue(IDataTable primaryTable, long row, String columnName,
                    boolean numericExpected)
            {
                return TextJoinLookups.cell(byColumn.get(columnName));
            }


            // ⚠ This stub models a per-COLUMN value, not a per-ROW match: a column absent from
            // the map has no value, but the row is still matched. Saying so is what lets it
            // exercise the MATCHED-but-missing arm — the one the terminal review found unpinned.
            @Override
            public boolean matchedRow(IDataTable primaryTable, long row)
            {
                return true;
            }


            @Override
            public String getDatasetName()
            {
                return "ADSL";
            }
        };
    }


    @Test
    void localTableWildcardCollectsMatchingColumnValues()
    {
        IDataTable t = MockTable.of().col("TRT01PN", "1", "2").col("TRT02PN", "3", "4")
                .col("OTHER", "x", "y").build();
        EvaluationContext c = ctx(t, map(), Map.of());
        List<Object> row0 = ValueResolver.resolveWildcardValues(wildcard("TRT${*}PN"), null, c, 0);
        assertEquals(List.of("1", "3"), row0, "both TRT..PN columns match, in schema order");
        List<Object> row1 = ValueResolver.resolveWildcardValues(wildcard("TRT${*}PN"), null, c, 1);
        assertEquals(List.of("2", "4"), row1);
    }


    /**
     * Owner ruling 2026-09-28 ({@code PLAN-case-insensitive-templates}, register {@code CIT §1}): a
     * {@code ${*}} column-name pattern matches in any letter case, like every other column-name
     * surface.
     */
    @Test
    void localTableWildcardMatchesColumnsInAnyLetterCase()
    {
        IDataTable t = MockTable.of().col("trt01pn", "1", "2").col("Trt02PN", "3", "4")
                .col("OTHER", "x", "y").build();
        EvaluationContext c = ctx(t, map(), Map.of());
        List<Object> row0 = ValueResolver.resolveWildcardValues(wildcard("TRT${*}PN"), null, c, 0);
        assertEquals(List.of("1", "3"), row0, "both lowercase/mixed-case TRT..PN columns match");
    }


    @Test
    void localTableWildcardSkipsBlankCells()
    {
        // A MISSING cell contributes no value, whatever the column type — and since the owner
        // ruling of 2026-09-18 that is the SETTLED contract for a character column too, not an
        // interim state. ⛔ This comment used to call the "a blank char cell contributes ''"
        // variant a pending blindness step blocked on a date_* defect; that step is retired.
        // ⚑ A stored "" is a different cell: a PRESENT value, and it does contribute "".
        IDataTable chars = MockTable.of().col("TRT01PN", "1").col("TRT02PN", (String) null).build();
        assertEquals(List.of("1"),
                ValueResolver.resolveWildcardValues(wildcard("TRT${*}PN"), null,
                        ctx(chars, map(), Map.of()), 0),
                "a blank character cell contributes no value");

        IDataTable nums = MockTable.of().col("TRT01PN", "1").colLong("TRT02PN", (Long) null)
                .build();
        assertEquals(List.of("1"),
                ValueResolver.resolveWildcardValues(wildcard("TRT${*}PN"), null,
                        ctx(nums, map(), Map.of()), 0),
                "a blank numeric cell contributes no value");
    }


    /**
     * {@code PLAN-in-cell-member-exact-value} (site 2): a present NUMERIC cell is handed over as
     * the cell, so {@code Primitives.MemberSet} keeps its exact value beside its text — on the
     * local arm and on the joined arm; a character cell stays its raw text (the fast path).
     */
    @Test
    void aPresentNumericCellIsHandedOverAsTheCell()
    {
        IDataTable local = MockTable.of().colDouble("TRT01PN", 5e-14).col("TRT02PN", "x").build();
        List<Object> row0 = ValueResolver.resolveWildcardValues(wildcard("TRT${*}PN"), null,
                ctx(local, map(), Map.of()), 0);
        assertEquals(2, row0.size(), "both columns match");
        assertTrue(
                row0.stream().anyMatch(
                        v -> v instanceof IDataValue cell && cell.getValueAsDouble() == 5e-14),
                "the local numeric cell, exact: " + row0);
        assertTrue(row0.contains("x"), "a character cell stays its text: " + row0);

        IDataTable primary = MockTable.of().name("ADAE").col("USUBJID", "S1").build();
        IDataTable adsl = MockTable.of().name("ADSL").colDouble("TRT01PN", 5e-14).build();
        JoinLookup numeric = new JoinLookup()
        {

            @Override
            public List<net.cumba.datatable.DataTableColumnMeta> columns()
            {
                return List.of(adsl.getMetaData().getColumns());
            }


            @Override
            public IDataValue lookupValue(IDataTable primaryTable, long row, String columnName,
                    boolean numericExpected)
            {
                return adsl.getColumn(0).getDataValue(0);
            }


            @Override
            public boolean matchedRow(IDataTable primaryTable, long row)
            {
                return true;
            }


            @Override
            public String getDatasetName()
            {
                return "ADSL";
            }
        };
        List<Object> joined = ValueResolver.resolveWildcardValues(wildcard("ADSL.TRT${*}PN"), null,
                ctx(primary, map(), Map.of("ADSL", numeric)), 0);
        assertEquals(1, joined.size());
        assertTrue(joined.get(0) instanceof IDataValue cell && cell.getValueAsDouble() == 5e-14,
                "the joined numeric cell, exact: " + joined);
    }


    @Test
    void localTableWildcardWithNoMatchingColumnIsEmpty()
    {
        IDataTable t = MockTable.of().col("OTHER", "x").build();
        EvaluationContext c = ctx(t, map(), Map.of());
        assertEquals(List.of(),
                ValueResolver.resolveWildcardValues(wildcard("TRT${*}PN"), null, c, 0));
    }


    @Test
    void foreignDatasetWildcardPullsValuesThroughTheJoinLookup()
    {
        IDataTable primary = MockTable.of().name("ADAE").col("USUBJID", "S1").build();
        IDataTable adsl = MockTable.of().name("ADSL").col("TRT01PN", "7").col("TRT02PN", "9")
                .build();
        // A join that returns the foreign column's value regardless of key.
        JoinLookup lookup = joinReturning(Map.of("TRT01PN", "7", "TRT02PN", "9"), adsl);
        EvaluationContext c = ctx(primary, map(), Map.of("ADSL", lookup));
        assertEquals(List.of("7", "9"),
                ValueResolver.resolveWildcardValues(wildcard("ADSL.TRT${*}PN"), null, c, 0));
    }


    /**
     * ⭐⭐ <b>A MATCHED row whose joined cell yields no value contributes NOTHING</b> — the behaviour
     * the terminal review found this change had silently altered (HIGH-1), and the reason
     * {@code ValueResolver} consults {@code matchedRow} rather than reading the value alone.
     *
     * <p>
     * ⛔ Read the fixture before the name: {@link #joinReturning} models a per-COLUMN value, so
     * {@code TRT02PN}'s absence from the map means <i>"this column has no value on a matched
     * row"</i>, NOT <i>"the row is unmatched"</i>. ⇒ this case pins the matched-missing DROP, which
     * {@code ScalarSemantics.resolvedString} has always done on both wildcard arms. §2a's
     * <b>unmatched</b> case is a different shape and needs a real lookup — see
     * {@link #foreignDatasetWildcardContributesTheCharacterDefaultThroughARealLookup()}.
     * </p>
     *
     * <p>
     * ⚠ An earlier version of this test expected {@code List.of("7", MissingValue.MIS)}, i.e. the
     * matched missing contributing a member. That was the defect, not the contract: a finding would
     * disappear for a subject that DOES match its ADSL row but whose {@code TRT02P} is blank, and
     * no ruling covers that shape.
     * </p>
     */
    @Test
    void foreignDatasetWildcardDropsAMatchedButValuelessColumn()
    {
        IDataTable primary = MockTable.of().name("ADAE").col("USUBJID", "S1").build();
        IDataTable adsl = MockTable.of().name("ADSL").col("TRT01PN", "7").col("TRT02PN", "9")
                .build();
        JoinLookup lookup = joinReturning(Map.of("TRT01PN", "7"), adsl);
        EvaluationContext c = ctx(primary, map(), Map.of("ADSL", lookup));
        assertEquals(List.of("7"),
                ValueResolver.resolveWildcardValues(wildcard("ADSL.TRT${*}PN"), null, c, 0),
                "a MATCHED row whose cell is missing contributes nothing — a MissingValue in this list"
                        + " means the matched-missing drop was lost");
    }


    /**
     * ⭐ The production path, and the case §2a is really about: a <b>real</b> {@link DatasetLookup}
     * over a character column answers {@code ""} for an unmatched row, so the wildcard contributes
     * {@code ""} — which is what makes {@code TRTP not in ADSL.TRT${*}P} stop firing for a subject
     * whose own value is a stored blank.
     */
    @Test
    void foreignDatasetWildcardContributesTheCharacterDefaultThroughARealLookup()
    {
        IDataTable primary = MockTable.of().name("ADAE").col("USUBJID", "S9").build();
        // ADSL has no S9 row, so every primary row is unmatched.
        IDataTable adsl = MockTable.of().name("ADSL").col("USUBJID", "S1").col("TRT01P", "DRUG A")
                .col("TRT02P", "DRUG B").build();
        JoinLookup real = ExecCalls.viewLookup(primary, "ADSL", adsl, List.of("USUBJID"));
        EvaluationContext c = ctx(primary, map("ADSL", adsl), Map.of("ADSL", real));
        assertEquals(List.of("", ""),
                ValueResolver.resolveWildcardValues(wildcard("ADSL.TRT${*}P"), null, c, 0),
                "D72/D72a-1 + §2a: an unmatched row yields each CHARACTER column's type default, so"
                        + " the set is {\"\"} — the owner's own words. An empty list here is the"
                        + " retired drop; a MissingValue here would mean the typed lookup was"
                        + " bypassed");
    }


    @Test
    void foreignDatasetWildcardWithoutAJoinLookupRaises()
    {
        IDataTable primary = MockTable.of().name("ADAE").col("USUBJID", "S1").build();
        IDataTable adsl = MockTable.of().name("ADSL").col("TRT01PN", "7").build();
        EvaluationContext c = ctx(primary, map("ADSL", adsl), Map.of());
        OperandSubstitutor.SubstitutionException e = assertThrows(
                OperandSubstitutor.SubstitutionException.class,
                () -> ValueResolver.resolveWildcardValues(wildcard("ADSL.TRT${*}PN"), null, c, 0));
        assertTrue(e.getMessage().contains("Match_Datasets"),
                "the message must point at the missing Match_Datasets declaration: "
                        + e.getMessage());
    }


    /**
     * Fix #358, site 10: a foreign wildcard over a domain that ships <b>split</b> enumerates the
     * member union. Since T2 L4 the union is the merged view's business — the keyed part resolves
     * the split domain ({@code SplitDomainResolution}) and its column set is the union's; the
     * reader's inventory fallback (the site this test pinned before) is retired. Real member tables
     * + a {@code WithInventory} resolver ({@link RealTables}), read through the real view.
     */
    @Test
    void foreignWildcardOverASplitDomainResolvesTheUnion()
    {
        // ${*} matches DIGITS (\d+), so the members carry TRT01PN-shaped columns — one per
        // member, proving the enumeration runs over the UNION's column set (TRT02PN exists only
        // in lbhe). A member that lacks a matched char column contributes its absent-column
        // default "" (owner ruling SVY OQ8 ⓑ, 2026-10-16; before it the union read MIS there and
        // the value list skipped it), exactly as an unmatched row contributes the type default
        // (§2a, D72/D72a-1).
        IDataTable primary = RealTables.of("ADLB").str("USUBJID", "S1", "S2").build();
        IDataTable lbch = RealTables.of("lbch").str("DOMAIN", "LB").str("USUBJID", "S1")
                .str("TRT01PN", "7").build();
        IDataTable lbhe = RealTables.of("lbhe").str("DOMAIN", "LB").str("USUBJID", "S2")
                .str("TRT02PN", "9").build();
        net.cumba.corej.core.model.MatchDataset lb = new net.cumba.corej.core.model.MatchDataset();
        lb.setName("LB");
        lb.setKeys(List.of("USUBJID"));
        lb.setJoinType("left");
        DatasetResolver inventory = RealTables.inventoryOf(lbch, lbhe);
        MergedEvaluation.Built built = java.util.Objects
                .requireNonNull(ExecCalls.expand(primary, List.of(lb), inventory, "X-1"));
        EvaluationContext c = EvaluationContext.builder().table(built.table())
                .datasetResolver(inventory).mergedView(built).variables(new LinkedHashMap<>())
                .build();
        assertEquals(List.of("7", ""),
                ValueResolver.resolveWildcardValues(wildcard("LB.TRT${*}PN"), null, c, 0));
        assertEquals(List.of("", "9"),
                ValueResolver.resolveWildcardValues(wildcard("LB.TRT${*}PN"), null, c, 1),
                "the union's column set must drive the wildcard enumeration");
    }


    @Test
    void aCachedPatternIsUsedInsteadOfRecompiling()
    {
        IDataTable t = MockTable.of().col("TRT01PN", "1").col("ZZZ", "2").build();
        EvaluationContext c = ctx(t, map(), Map.of());
        // Deliberately pass a pattern that matches a DIFFERENT column than the operand would:
        // if the cached pattern is honoured, the ZZZ value comes back.
        java.util.regex.Pattern cached = java.util.regex.Pattern.compile("ZZZ");
        assertEquals(List.of("2"),
                ValueResolver.resolveWildcardValues(wildcard("TRT${*}PN"), cached, c, 0),
                "the pre-compiled pattern must win over re-deriving it from the operand");
    }
}
