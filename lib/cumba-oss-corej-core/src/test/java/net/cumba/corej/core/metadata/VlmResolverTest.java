package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import net.cumba.cdisc.define.Alias;
import net.cumba.cdisc.define.CheckValue;
import net.cumba.cdisc.define.CodeList;
import net.cumba.cdisc.define.CodeListItem;
import net.cumba.cdisc.define.CodeListRef;
import net.cumba.cdisc.define.Decode;
import net.cumba.cdisc.define.EnumeratedItem;
import net.cumba.cdisc.define.ItemDef;
import net.cumba.cdisc.define.ItemGroupDef;
import net.cumba.cdisc.define.ItemRef;
import net.cumba.cdisc.define.MetaDataVersion;
import net.cumba.cdisc.define.Origin;
import net.cumba.cdisc.define.RangeCheck;
import net.cumba.cdisc.define.TranslatedText;
import net.cumba.cdisc.define.ValueListDef;
import net.cumba.cdisc.define.ValueListRef;
import net.cumba.cdisc.define.WhereClauseDef;
import net.cumba.cdisc.define.WhereClauseRef;
import net.cumba.datatable.ValueLevelCell;
import net.cumba.datatable.ValueLevelReader;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link VlmResolver}: single- and compound-WhereClause matching (AND semantics),
 * several WhereClauseRefs on one ItemRef as OR-ed slices, comparator coverage,
 * first-ItemRef-by-OrderNumber selection, no-match/null propagation, and structural-integrity
 * warnings. The Define-XML model is built programmatically so the test is independent of any
 * fixture file.
 */
class VlmResolverTest
{

    private static CheckValue cv(@Nullable String value)
    {
        CheckValue c = new CheckValue();
        c.setValue(value);
        return c;
    }


    /**
     * Reads a value map as the resolver's per-row cell accessor: a present text per entry, an
     * absent column for any other name.
     */
    private static ValueLevelReader row(Map<String, String> cells)
    {
        return new ValueLevelReader()
        {

            @Override
            public ValueLevelCell cell(String aVariable, int aRow)
            {
                return cells.containsKey(aVariable) ? ValueLevelCell.State.TEXT
                        : ValueLevelCell.State.ABSENT;
            }


            @Override
            public String text(String aVariable, int aRow)
            {
                return cells.getOrDefault(aVariable, "");
            }
        };
    }


    /**
     * A small LB define: LBSTRESC has a ValueListDef with two conditions — a simple one (LBTESTCD
     * EQ GLUC ⇒ float/len3/codelist) and a compound one (LBTESTCD IN (SODIUM,POTASSIUM) AND LBSPEC
     * EQ URINE ⇒ text).
     */
    private static MetaDataVersion sampleMdv()
    {
        // Condition variables.
        ItemDef lbtestcd = ItemDef.builder().oid("IT.LBTESTCD").name("LBTESTCD").dataType("text")
                .build();
        ItemDef lbspec = ItemDef.builder().oid("IT.LBSPEC").name("LBSPEC").dataType("text").build();
        // The parent variable, pointing at its ValueListDef.
        ItemDef lbstresc = ItemDef.builder().oid("IT.LBSTRESC").name("LBSTRESC").dataType("text")
                .valueListRef(ValueListRef.builder().valueListOID("VL.LBSTRESC").build()).build();
        // Value-level ItemDefs (the per-condition metadata).
        CodeList glucCl = CodeList.builder().oid("CL.GLUCU")
                .codeListItems(List.of(
                        CodeListItem.builder().codedValue("mg/dL")
                                .aliases(List.of(Alias.builder().context("nci:ExtCodeID").name("C1")
                                        .build()))
                                .build(),
                        // Two items that name no term — a blank CodedValue and none at all — are
                        // skipped by the coded-values read (register NNL §1;
                        // PLAN-no-null-list-elements review round 2, MEDIUM-1), so the assertion
                        // below still sees exactly the two coded units.
                        CodeListItem.builder().codedValue("").build(),
                        CodeListItem.builder().build(),
                        CodeListItem.builder().codedValue("mmol/L").build()))
                .aliases(List.of(Alias.builder().context("nci:ExtCodeID").name("C67").build()))
                .build();
        ItemDef vlGluc = ItemDef.builder().oid("IT.LBSTRESC.GLUC").name("SET_GLUC")
                .dataType("float").length(3)
                .codeListRef(CodeListRef.builder().codeListOID("CL.GLUCU").build()).build();
        ItemDef vlNak = ItemDef.builder().oid("IT.LBSTRESC.NAK").name("SET_NAK").dataType("text")
                .length(8).build();

        WhereClauseDef wcGluc = WhereClauseDef.builder().oid("WC.GLUC")
                .rangeChecks(List.of(RangeCheck.builder().comparator("EQ").itemOID("IT.LBTESTCD")
                        .checkValues(List.of(cv("GLUC"))).build()))
                .build();
        // Compound: LBTESTCD IN (SODIUM, POTASSIUM) AND LBSPEC EQ URINE.
        WhereClauseDef wcNak = WhereClauseDef.builder().oid("WC.NAK")
                .rangeChecks(List.of(
                        RangeCheck.builder().comparator("IN").itemOID("IT.LBTESTCD")
                                .checkValues(List.of(cv("SODIUM"), cv("POTASSIUM"))).build(),
                        RangeCheck.builder().comparator("EQ").itemOID("IT.LBSPEC")
                                .checkValues(List.of(cv("URINE"))).build()))
                .build();

        ValueListDef vl = ValueListDef.builder().oid("VL.LBSTRESC")
                .itemRefs(List.of(
                        ItemRef.builder().itemOID("IT.LBSTRESC.GLUC").orderNumber(1)
                                .mandatory("Yes")
                                .whereClauseRefs(List.of(
                                        WhereClauseRef.builder().whereClauseOID("WC.GLUC").build()))
                                .build(),
                        ItemRef.builder().itemOID("IT.LBSTRESC.NAK").orderNumber(2).mandatory("No")
                                .whereClauseRefs(List.of(
                                        WhereClauseRef.builder().whereClauseOID("WC.NAK").build()))
                                .build()))
                .build();

        ItemGroupDef lb = ItemGroupDef.builder().oid("IG.LB").name("LB").domain("LB")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.LBSTRESC").build(),
                        ItemRef.builder().itemOID("IT.LBTESTCD").build(),
                        ItemRef.builder().itemOID("IT.LBSPEC").build()))
                .build();

        return MetaDataVersion.builder().itemGroupDefs(List.of(lb))
                .itemDefs(List.of(lbstresc, lbtestcd, lbspec, vlGluc, vlNak))
                .valueListDefs(List.of(vl)).whereClauseDefs(List.of(wcGluc, wcNak))
                .codeLists(List.of(glucCl)).build();
    }


    @Test
    void resolvesSimpleWhereClauseAndSurfacesItemDefMetadata()
    {
        VlmResolver r = VlmResolver.from(sampleMdv());
        assertNotNull(r);
        VlmResolver.VlmMatch m = r.resolve("LB", "LBSTRESC", row(Map.of("LBTESTCD", "GLUC")), 0);
        assertNotNull(m, "LBTESTCD=GLUC must match the GLUC value-level ItemDef");
        assertEquals("float", m.dataType());
        assertEquals(3, m.length());
        assertEquals("Yes", m.mandatory());
        assertEquals(List.of("mg/dL", "mmol/L"), m.codedValues());
        assertEquals("C67", m.codelistCCode());
    }


    @Test
    void compoundWhereClauseRequiresAllRangeChecks()
    {
        VlmResolver r = VlmResolver.from(sampleMdv());
        assertNotNull(r);
        // Both predicates hold -> match the NAK condition.
        VlmResolver.VlmMatch hit = r.resolve("LB", "LBSTRESC",
                row(Map.of("LBTESTCD", "SODIUM", "LBSPEC", "URINE")), 0);
        assertNotNull(hit);
        assertEquals("text", hit.dataType());
        assertEquals(8, hit.length());
        // First predicate holds but the second (LBSPEC=URINE) does not -> NO match (parity guard:
        // Python previously ignored the second RangeCheck; both engines now AND all).
        assertNull(r.resolve("LB", "LBSTRESC", row(Map.of("LBTESTCD", "SODIUM", "LBSPEC", "BLOOD")),
                0), "compound WhereClause must require every RangeCheck");
    }


    @Test
    void unmatchedRowYieldsNull()
    {
        VlmResolver r = VlmResolver.from(sampleMdv());
        assertNotNull(r);
        assertNull(r.resolve("LB", "LBSTRESC", row(Map.of("LBTESTCD", "HGB")), 0));
        assertNull(r.resolve("LB", "LBSTRESC", row(Map.of()), 0),
                "an absent condition column reads \"\" (BF-Q1 (i)), which no EQ / IN slice names");
        assertNull(r.resolve("LB", "AGE", row(Map.of("LBTESTCD", "GLUC")), 0),
                "variable with no VLM");
        assertNull(r.resolve("XX", "LBSTRESC", row(Map.of("LBTESTCD", "GLUC")), 0),
                "unknown domain");
    }


    @Test
    void nullResolverWhenNoValueLevelMetadata()
    {
        MetaDataVersion empty = MetaDataVersion.builder().itemGroupDefs(List.of())
                .itemDefs(List.of()).build();
        assertNull(VlmResolver.from(empty), "no ValueListDef -> null resolver -> VLM rules SKIP");
        assertNull(VlmResolver.from(null));
    }


    @Test
    void firstItemRefByOrderNumberWinsOnOverlap()
    {
        // Two ItemRefs whose where-clauses both match LBTESTCD=X; OrderNumber picks the first.
        WhereClauseDef wc = WhereClauseDef.builder().oid("WC.X").rangeChecks(List.of(RangeCheck
                .builder().comparator("EQ").itemOID("IT.T").checkValues(List.of(cv("X"))).build()))
                .build();
        ItemDef t = ItemDef.builder().oid("IT.T").name("T").dataType("text").build();
        ItemDef parent = ItemDef.builder().oid("IT.P").name("P").dataType("text")
                .valueListRef(ValueListRef.builder().valueListOID("VL.P").build()).build();
        ItemDef a = ItemDef.builder().oid("IT.A").name("A").dataType("integer").build();
        ItemDef b = ItemDef.builder().oid("IT.B").name("B").dataType("float").build();
        ValueListDef vl = ValueListDef.builder().oid("VL.P")
                .itemRefs(List.of(
                        ItemRef.builder().itemOID("IT.B").orderNumber(2)
                                .whereClauseRefs(List.of(
                                        WhereClauseRef.builder().whereClauseOID("WC.X").build()))
                                .build(),
                        ItemRef.builder().itemOID("IT.A").orderNumber(1)
                                .whereClauseRefs(List.of(
                                        WhereClauseRef.builder().whereClauseOID("WC.X").build()))
                                .build()))
                .build();
        ItemGroupDef ig = ItemGroupDef.builder().oid("IG.D").name("D").domain("D")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.P").build(),
                        ItemRef.builder().itemOID("IT.T").build()))
                .build();
        MetaDataVersion mdv = MetaDataVersion.builder().itemGroupDefs(List.of(ig))
                .itemDefs(List.of(parent, t, a, b)).valueListDefs(List.of(vl))
                .whereClauseDefs(List.of(wc)).build();
        VlmResolver r = VlmResolver.from(mdv);
        assertNotNull(r);
        VlmResolver.VlmMatch m = r.resolve("D", "P", row(Map.of("T", "X")), 0);
        assertNotNull(m);
        assertEquals("integer", m.dataType(), "OrderNumber 1 (IT.A) must win over OrderNumber 2");
    }


    @Test
    void comparatorCoverage()
    {
        assertMatch("EQ", "5", List.of("5"), true);
        assertMatch("EQ", "5", List.of("6"), false);
        assertMatch("NE", "5", List.of("6"), true);
        assertMatch("NE", "5", List.of("5"), false);
        assertMatch("IN", "B", List.of("A", "B"), true);
        assertMatch("IN", "C", List.of("A", "B"), false);
        assertMatch("NOTIN", "C", List.of("A", "B"), true);
        assertMatch("NOTIN", "A", List.of("A", "B"), false);
        // numeric-aware
        assertMatch("LT", "3", List.of("5"), true);
        assertMatch("LT", "5", List.of("5"), false);
        assertMatch("LE", "5", List.of("5"), true);
        assertMatch("GT", "7", List.of("5"), true);
        assertMatch("GE", "5", List.of("5"), true);
        assertMatch("GT", "5", List.of("7"), false);
        // lexical fallback for non-numeric operands
        assertMatch("GT", "B", List.of("A"), true);
        // CJ-2 W7 (lane F): an equal value is no strict GT / LT; LE / GE fail past the bound
        assertMatch("GT", "5", List.of("5"), false);
        assertMatch("LE", "7", List.of("5"), false);
        assertMatch("GE", "3", List.of("5"), false);
    }


    /**
     * CJ-2 W6 (NULL rows of {@code numericAware} / {@code parseDouble}): an ordering comparator
     * compares NUMERICALLY when both sides parse ({@code 10 > 9}, where the lexical order says
     * {@code "10" < "9"}), and a blank cell is no number — it never satisfies {@code GT -5} as if
     * it were zero.
     */
    @Test
    void orderingComparatorsCompareNumbersNumericallyAndABlankIsNoNumber()
    {
        assertMatch("GT", "10", List.of("9"), true);
        assertMatch("LT", "9", List.of("10"), true);
        assertMatch("LT", "10", List.of("9"), false);
        assertMatch("GT", "", List.of("-5"), false);
    }


    /**
     * PLAN-bugfix-vlm-matcher-missing-ne R4 (the owner's BF-Q4 (b), the SAS order: <i>"missing is
     * lower than all non missing values"</i>), which <b>supersedes</b> CJ-2 C125 for value-level
     * where clauses: a blank cell orders below every non-blank bound — it satisfies every LT / LE
     * and no GT / GE (C125 had it satisfy none). The equality family compares it as "" as before.
     */
    @Test
    void aBlankCellOrdersBelowEveryNonBlankBound()
    {
        for (String bound : List.of("5", "-5", "A"))
        {
            assertMatch("LT", "", List.of(bound), true);
            assertMatch("LE", "", List.of(bound), true);
            assertMatch("GT", "", List.of(bound), false);
            assertMatch("GE", "", List.of(bound), false);
        }
        assertMatch("EQ", "", List.of(""), true);
        assertMatch("IN", "", List.of("", "X"), true);
        assertMatch("NE", "", List.of("X"), true);
        assertMatch("NOTIN", "", List.of(""), false);
    }


    /**
     * PLAN-bugfix-vlm-matcher-missing-ne R0 / R2 / R4: a missing cell is a value — NE / NOTIN match
     * it, a blank check value (a text-less {@code CheckValue}, BF-C7) equals it, and it orders
     * below every non-blank bound.
     */
    @Test
    void aMissingCellIsAValue()
    {
        ValueLevelCell mis = ValueLevelCell.missing(MissingValue.MIS);
        assertMatchCell("NE", mis, List.of("X"), true);
        assertMatchCell("NOTIN", mis, List.of("X", "Y"), true);
        assertMatchCell("EQ", mis, List.of("X"), false);
        assertMatchCell("EQ", mis, Arrays.asList((String) null), true);
        assertMatchCell("NE", mis, Arrays.asList((String) null), false);
        assertMatchCell("LT", mis, List.of("-5"), true);
        assertMatchCell("GE", mis, List.of("-5"), false);
        assertMatchCell("NE", ValueLevelCell.State.UNREAD, List.of("X"), false);
        // a text-less CheckValue reads "" (BF-C7): it equals a stored "" too
        assertMatch("EQ", "", Arrays.asList((String) null), true);
        assertMatch("NE", "X", Arrays.asList((String) null), true);
    }


    /**
     * PLAN-bugfix-vlm-matcher-missing-ne BF-C13 / BF-Q1 (ii): a check naming a variable only
     * another group references compiles qualified ({@code DM.ARMCD}) and never holds — even when
     * the evaluated row happens to carry a column of that name, and where an unqualified reading of
     * the absent column would hold ({@code "" NE X}).
     */
    @Test
    void aForeignCheckVariableNeverHolds()
    {
        WhereClauseDef wc = WhereClauseDef.builder().oid("WC")
                .rangeChecks(List.of(RangeCheck.builder().comparator("NE").itemOID("IT.ARMCD")
                        .checkValues(List.of(cv("X"))).build()))
                .build();
        ItemDef armcd = ItemDef.builder().oid("IT.ARMCD").name("ARMCD").dataType("text").build();
        ItemDef parent = ItemDef.builder().oid("IT.P").name("P").dataType("text")
                .valueListRef(ValueListRef.builder().valueListOID("VL.P").build()).build();
        ItemDef v = ItemDef.builder().oid("IT.V").name("V").dataType("float").build();
        ValueListDef vl = ValueListDef.builder().oid("VL.P")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.V").orderNumber(1)
                        .whereClauseRefs(
                                List.of(WhereClauseRef.builder().whereClauseOID("WC").build()))
                        .build()))
                .build();
        ItemGroupDef dm = ItemGroupDef.builder().oid("IG.DM").name("DM").domain("DM")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.ARMCD").build())).build();
        ItemGroupDef d = ItemGroupDef.builder().oid("IG.D").name("D").domain("D")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.P").build())).build();
        VlmResolver r = VlmResolver.from(MetaDataVersion.builder().itemGroupDefs(List.of(dm, d))
                .itemDefs(List.of(armcd, parent, v)).valueListDefs(List.of(vl))
                .whereClauseDefs(List.of(wc)).build());
        assertNotNull(r);
        assertEquals("DM.ARMCD", r.compiled("D", "P").get(0).slices().get(0).get(0).variable());
        assertNull(r.resolve("D", "P", row(Map.of("ARMCD", "Y")), 0));
        assertNull(r.resolve("D", "P", row(Map.of()), 0));
    }


    /**
     * CJ-2 W6 (NULLEMPTY rows of {@code extCodeId}): a value-level codelist's C-code is its
     * {@code nci:ExtCodeID} alias; a codelist with no alias, or with only another context's alias,
     * has none — {@code null}, which {@code vlm_codelist_extensible} reads as "unknown,
     * extensible", never {@code ""}, which it would send to the library as a code.
     */
    @Test
    void aCodelistWithoutAnNciAliasHasNoCcode()
    {
        assertNull(cCodeOf(CodeList.builder().oid("CL.U")
                .codeListItems(List.of(CodeListItem.builder().codedValue("mg/dL").build()))
                .build()));
        assertNull(cCodeOf(CodeList.builder().oid("CL.U")
                .codeListItems(List.of(CodeListItem.builder().codedValue("mg/dL").build()))
                .aliases(List.of(Alias.builder().context("SponsorAlias").name("UNITS").build()))
                .build()));
        assertEquals("C67", cCodeOf(CodeList.builder().oid("CL.U")
                .codeListItems(List.of(CodeListItem.builder().codedValue("mg/dL").build()))
                .aliases(List.of(Alias.builder().context("SponsorAlias").name("UNITS").build(),
                        Alias.builder().context("nci:ExtCodeID").name("C67").build()))
                .build()));
    }


    /**
     * The C-code of the one value-level entry of {@code P} whose ItemDef binds {@code aCodelist}.
     */
    private static String cCodeOf(CodeList aCodelist)
    {
        WhereClauseDef wc = WhereClauseDef.builder().oid("WC").rangeChecks(List.of(RangeCheck
                .builder().comparator("EQ").itemOID("IT.T").checkValues(List.of(cv("X"))).build()))
                .build();
        ItemDef t = ItemDef.builder().oid("IT.T").name("T").dataType("text").build();
        ItemDef parent = ItemDef.builder().oid("IT.P").name("P").dataType("text")
                .valueListRef(ValueListRef.builder().valueListOID("VL.P").build()).build();
        ItemDef v = ItemDef.builder().oid("IT.V").name("V").dataType("text")
                .codeListRef(CodeListRef.builder().codeListOID(aCodelist.getOid()).build()).build();
        ValueListDef vl = ValueListDef.builder().oid("VL.P")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.V").orderNumber(1)
                        .whereClauseRefs(
                                List.of(WhereClauseRef.builder().whereClauseOID("WC").build()))
                        .build()))
                .build();
        ItemGroupDef ig = ItemGroupDef.builder().oid("IG.D").name("D").domain("D")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.P").build(),
                        ItemRef.builder().itemOID("IT.T").build()))
                .build();
        MetaDataVersion mdv = MetaDataVersion.builder().itemGroupDefs(List.of(ig))
                .itemDefs(List.of(parent, t, v)).valueListDefs(List.of(vl))
                .whereClauseDefs(List.of(wc)).codeLists(List.of(aCodelist)).build();
        VlmResolver r = VlmResolver.from(mdv);
        assertNotNull(r);
        VlmResolver.VlmMatch m = r.resolve("D", "P", row(Map.of("T", "X")), 0);
        assertNotNull(m);
        return m.codelistCCode();
    }


    /** Builds a one-condition ValueListDef using {@code comparator} and asserts match/no-match. */
    private static void assertMatch(String comparator, String actual, List<String> bounds,
            boolean expectMatch)
    {
        assertMatchRead(comparator, ValueLevelCell.State.TEXT, actual, bounds, expectMatch);
    }


    /**
     * {@link #assertMatch} over a cell that is not a present value (a missing or unread one).
     */
    private static void assertMatchCell(String comparator, ValueLevelCell actual,
            List<String> bounds, boolean expectMatch)
    {
        assertMatchRead(comparator, actual, "", bounds, expectMatch);
    }


    /**
     * {@link #assertMatch} over a cell's state and, for a present value, its text; a {@code null}
     * bound is a text-less {@code CheckValue}.
     */
    private static void assertMatchRead(String comparator, ValueLevelCell actual, String text,
            List<String> bounds, boolean expectMatch)
    {
        List<CheckValue> cvs = bounds.stream().map(VlmResolverTest::cv).toList();
        WhereClauseDef wc = WhereClauseDef.builder().oid("WC").rangeChecks(List.of(RangeCheck
                .builder().comparator(comparator).itemOID("IT.T").checkValues(cvs).build()))
                .build();
        ItemDef t = ItemDef.builder().oid("IT.T").name("T").dataType("text").build();
        ItemDef parent = ItemDef.builder().oid("IT.P").name("P").dataType("text")
                .valueListRef(ValueListRef.builder().valueListOID("VL.P").build()).build();
        ItemDef v = ItemDef.builder().oid("IT.V").name("V").dataType("float").build();
        ValueListDef vl = ValueListDef.builder().oid("VL.P")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.V").orderNumber(1)
                        .whereClauseRefs(
                                List.of(WhereClauseRef.builder().whereClauseOID("WC").build()))
                        .build()))
                .build();
        ItemGroupDef ig = ItemGroupDef.builder().oid("IG.D").name("D").domain("D")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.P").build(),
                        ItemRef.builder().itemOID("IT.T").build()))
                .build();
        MetaDataVersion mdv = MetaDataVersion.builder().itemGroupDefs(List.of(ig))
                .itemDefs(List.of(parent, t, v)).valueListDefs(List.of(vl))
                .whereClauseDefs(List.of(wc)).build();
        VlmResolver r = VlmResolver.from(mdv);
        assertNotNull(r);
        ValueLevelReader cells = new ValueLevelReader()
        {

            @Override
            public ValueLevelCell cell(String aVariable, int aRow)
            {
                return "T".equals(aVariable) ? actual : ValueLevelCell.State.ABSENT;
            }


            @Override
            public String text(String aVariable, int aRow)
            {
                return text;
            }
        };
        VlmResolver.VlmMatch m = r.resolve("D", "P", cells, 0);
        String shown = actual == ValueLevelCell.State.TEXT ? "\"" + text + "\"" : actual.toString();
        assertEquals(expectMatch, m != null, comparator + "(" + shown + " vs " + bounds + ")");
    }

    // ------------------------------------------------------------------
    // Several WhereClauseRefs on one ItemRef are OR-ed slices (Define-XML 2.1 section 5.3.9.2.1
    // combines them with OR; 2.0 section 5.3.8.2 lets one value list cover several slices; review
    // LO-FU2 L7, aligned with cumba-datatable-cdisc's DefineValueLevel)
    // ------------------------------------------------------------------


    /** T EQ {@code value}: one where clause on the condition variable T. */
    private static WhereClauseDef whereT(String oid, String value)
    {
        return WhereClauseDef.builder().oid(oid).rangeChecks(List.of(RangeCheck.builder()
                .comparator("EQ").itemOID("IT.T").checkValues(List.of(cv(value))).build())).build();
    }


    /** A value-level ItemRef to {@code itemOid} at {@code order} with the named where clauses. */
    private static ItemRef slicesRef(String itemOid, int order, String... whereClauseOids)
    {
        return ItemRef.builder().itemOID(itemOid).orderNumber(order)
                .whereClauseRefs(Arrays.stream(whereClauseOids)
                        .map(oid -> WhereClauseRef.builder().whereClauseOID(oid).build()).toList())
                .build();
    }


    /**
     * Domain D, variable P with a ValueListDef of {@code refs}; condition variable T; value-level
     * ItemDefs IT.A (integer) and IT.B (float).
     */
    private static VlmResolver sliceResolver(List<ItemRef> refs, List<WhereClauseDef> clauses)
    {
        ItemDef t = ItemDef.builder().oid("IT.T").name("T").dataType("text").build();
        ItemDef parent = ItemDef.builder().oid("IT.P").name("P").dataType("text")
                .valueListRef(ValueListRef.builder().valueListOID("VL.P").build()).build();
        ItemDef a = ItemDef.builder().oid("IT.A").name("A").dataType("integer").build();
        ItemDef b = ItemDef.builder().oid("IT.B").name("B").dataType("float").build();
        ItemGroupDef ig = ItemGroupDef.builder().oid("IG.D").name("D").domain("D")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.P").build(),
                        ItemRef.builder().itemOID("IT.T").build()))
                .build();
        VlmResolver r = VlmResolver.from(MetaDataVersion.builder().itemGroupDefs(List.of(ig))
                .itemDefs(List.of(parent, t, a, b))
                .valueListDefs(List.of(ValueListDef.builder().oid("VL.P").itemRefs(refs).build()))
                .whereClauseDefs(clauses).build());
        assertNotNull(r);
        return r;
    }


    private static String dataTypeAt(VlmResolver r, String t)
    {
        VlmResolver.VlmMatch m = r.resolve("D", "P", row(Map.of("T", t)), 0);
        return m == null ? "no match" : String.valueOf(m.dataType());
    }


    @Test
    void severalWhereClausesOnOneItemRefAreAlternativeSlices()
    {
        VlmResolver r = sliceResolver(List.of(slicesRef("IT.A", 1, "WC.X", "WC.Y")),
                List.of(whereT("WC.X", "X"), whereT("WC.Y", "Y")));
        assertEquals("integer", dataTypeAt(r, "X"), "the first slice holds");
        assertEquals("integer", dataTypeAt(r, "Y"), "the second slice holds");
        assertEquals("no match", dataTypeAt(r, "Z"), "no slice holds");
        assertTrue(r.structuralWarnings().isEmpty(), r.structuralWarnings().toString());
    }


    @Test
    void anOverlapAcrossItemRefsKeepsTheFirstByOrderNumber()
    {
        // IT.A (order 2) is sliced X OR Y, IT.B (order 1) is sliced Y: on Y both ItemRefs hold and
        // the first by OrderNumber wins; on X only IT.A's first slice holds.
        VlmResolver r = sliceResolver(
                List.of(slicesRef("IT.A", 2, "WC.X", "WC.Y"), slicesRef("IT.B", 1, "WC.Y")),
                List.of(whereT("WC.X", "X"), whereT("WC.Y", "Y")));
        assertEquals("float", dataTypeAt(r, "Y"), "OrderNumber 1 (IT.B) wins the overlap");
        assertEquals("integer", dataTypeAt(r, "X"), "IT.A's other slice still selects it");
    }


    @Test
    void aDanglingWhereClauseIsSkippedAndAloneNeverMatches()
    {
        VlmResolver r = sliceResolver(List.of(slicesRef("IT.B", 1, "WC.DANGLING"),
                slicesRef("IT.A", 2, "WC.DANGLING", "WC.X")), List.of(whereT("WC.X", "X")));
        assertEquals("integer", dataTypeAt(r, "X"),
                "the dangling ref is skipped, the defined slice beside it holds");
        assertEquals("no match", dataTypeAt(r, "Y"));
        assertTrue(r.structuralWarnings().stream().anyMatch(w -> w.contains("WC.DANGLING")),
                r.structuralWarnings().toString());
    }


    @Test
    void aWhereClauseWithoutRangeCheckSelectsNothing()
    {
        // Define-XML 2.1 section 5.3.10.1: each def:WhereClauseDef must have at least one
        // RangeCheck. A clause with none (an empty list built here, an absent one as parsed) is
        // no slice: it neither holds for every row nor blocks a defined slice beside it.
        WhereClauseDef empty = WhereClauseDef.builder().oid("WC.EMPTY").rangeChecks(List.of())
                .build();
        WhereClauseDef absent = WhereClauseDef.builder().oid("WC.ABSENT").build();
        VlmResolver r = sliceResolver(
                List.of(slicesRef("IT.A", 1, "WC.EMPTY"), slicesRef("IT.A", 2, "WC.ABSENT"),
                        slicesRef("IT.B", 3, "WC.EMPTY", "WC.ABSENT", "WC.X")),
                List.of(empty, absent, whereT("WC.X", "X")));
        assertEquals("float", dataTypeAt(r, "X"),
                "the empty clauses select nothing; IT.B's defined slice holds");
        assertEquals("no match", dataTypeAt(r, "Y"),
                "an ItemRef whose clauses are all empty never matches");
        for (String oid : List.of("WC.EMPTY", "WC.ABSENT"))
        {
            assertTrue(
                    r.structuralWarnings().stream()
                            .anyMatch(w -> w.contains(oid) && w.contains("no RangeCheck")),
                    oid + ": " + r.structuralWarnings());
        }
    }


    @Test
    void structuralWarningsForDanglingRefs()
    {
        // ItemRef with a dangling WhereClauseRef and a range check with a dangling ItemOID.
        WhereClauseDef wc = WhereClauseDef.builder().oid("WC.OK")
                .rangeChecks(List.of(RangeCheck.builder().comparator("EQ").itemOID("IT.MISSING")
                        .checkValues(List.of(cv("X"))).build()))
                .build();
        ItemDef parent = ItemDef.builder().oid("IT.P").name("P").dataType("text")
                .valueListRef(ValueListRef.builder().valueListOID("VL.P").build()).build();
        ItemDef v = ItemDef.builder().oid("IT.V").name("V").dataType("text").build();
        ValueListDef vl = ValueListDef.builder().oid("VL.P")
                .itemRefs(List.of(
                        ItemRef.builder().itemOID("IT.V").orderNumber(1)
                                .whereClauseRefs(List.of(WhereClauseRef.builder()
                                        .whereClauseOID("WC.DANGLING").build()))
                                .build(),
                        ItemRef.builder().itemOID("IT.V").orderNumber(2)
                                .whereClauseRefs(List.of(
                                        WhereClauseRef.builder().whereClauseOID("WC.OK").build()))
                                .build()))
                .build();
        ItemGroupDef ig = ItemGroupDef.builder().oid("IG.D").name("D").domain("D")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.P").build())).build();
        MetaDataVersion mdv = MetaDataVersion.builder().itemGroupDefs(List.of(ig))
                .itemDefs(List.of(parent, v)).valueListDefs(List.of(vl))
                .whereClauseDefs(List.of(wc)).build();
        VlmResolver r = VlmResolver.from(mdv);
        assertNotNull(r);
        List<String> warnings = r.structuralWarnings();
        assertFalse(warnings.isEmpty(), "dangling refs must be reported");
        assertTrue(warnings.stream().anyMatch(w -> w.contains("WC.DANGLING")),
                "dangling WhereClauseRef warning");
        assertTrue(warnings.stream().anyMatch(w -> w.contains("IT.MISSING")),
                "dangling RangeCheck ItemOID warning");
    }

    // ------------------------------------------------------------------
    // UT-C6-5 (PLAN-databrowser-ui-test-campaign): one structural line per kind, not per ItemRef
    // ------------------------------------------------------------------


    /**
     * A define of the given {@code def:DefineVersion} whose one value list (VL.P, on D.P) has
     * {@code noWhere} ItemRefs without a WhereClauseRef (IT.N1 … IT.Nn) and, when {@code dangling},
     * one more ItemRef whose WhereClauseRef names no WhereClauseDef.
     */
    private static VlmResolver noWhereResolver(@Nullable String defineVersion, int noWhere,
            boolean dangling)
    {
        ItemDef parent = ItemDef.builder().oid("IT.P").name("P").dataType("text")
                .valueListRef(ValueListRef.builder().valueListOID("VL.P").build()).build();
        List<ItemRef> refs = new ArrayList<>();
        for (int i = 1; i <= noWhere; i++)
        {
            refs.add(ItemRef.builder().itemOID("IT.N" + i).orderNumber(i).build());
        }
        if (dangling)
        {
            refs.add(slicesRef("IT.A", noWhere + 1, "WC.DANGLING"));
        }
        ItemGroupDef ig = ItemGroupDef.builder().oid("IG.D").name("D").domain("D")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.P").build())).build();
        VlmResolver r = VlmResolver.from(MetaDataVersion.builder().defineVersion(defineVersion)
                .itemGroupDefs(List.of(ig)).itemDefs(List.of(parent))
                .valueListDefs(List.of(ValueListDef.builder().oid("VL.P").itemRefs(refs).build()))
                .build());
        assertNotNull(r);
        return r;
    }


    @Test
    void aDefine10ValueListGivesOneLineNotOnePerItemRef()
    {
        // A Define-XML 1.0 ValueListDef has no WhereClauseRef by construction: one line says so
        // for the whole define, instead of one "can never match a record" warning per ItemRef.
        VlmResolver r = noWhereResolver("1.0.0", 3, false);
        List<String> warnings = r.structuralWarnings();
        assertTrue(warnings.size() <= 1, warnings.toString());
        assertEquals(List.of("Define-XML 1.0 defines no where clauses (1 value list, 3 items);"
                + " vlm_* reads find no entry"), warnings);
        assertNull(r.resolve("D", "P", row(Map.of()), 0),
                "a 1.0 value list still matches no record");
    }


    @Test
    void aDefine21ItemRefWithoutWhereClauseIsStillWarned()
    {
        // control: in Define-XML 2.x a missing WhereClauseRef is a defect of the define and stays
        // visible
        VlmResolver r = noWhereResolver("2.1.0", 1, false);
        assertEquals(List.of("no WhereClauseRef on 1 ItemRef; such an ItemRef can never match a"
                + " record: ValueListDef VL.P ItemRef IT.N1"), r.structuralWarnings());
    }


    @Test
    void define2StructuralWarningsAggregateOneLinePerKindWithTheFirstFive()
    {
        VlmResolver r = noWhereResolver("2.1.0", 7, true);
        assertEquals(
                List.of("no WhereClauseRef on 7 ItemRefs; such an ItemRef can never match a record:"
                        + " ValueListDef VL.P ItemRef IT.N1, ValueListDef VL.P ItemRef IT.N2,"
                        + " ValueListDef VL.P ItemRef IT.N3, ValueListDef VL.P ItemRef IT.N4,"
                        + " ValueListDef VL.P ItemRef IT.N5 and 2 more",
                        "1 dangling WhereClauseRef: WC.DANGLING in ValueListDef VL.P"),
                r.structuralWarnings());
    }


    @Test
    void aDefineWithoutVersionIsCheckedAsDefine2()
    {
        // no def:DefineVersion: nothing says the define is 1.0, so a missing clause is reported
        assertEquals(1, noWhereResolver(null, 2, false).structuralWarnings().size());
        assertTrue(noWhereResolver(null, 2, false).structuralWarnings().get(0)
                .startsWith("no WhereClauseRef on 2 ItemRefs"));
    }

    // ------------------------------------------------------------------
    // Runbook W1b DV (PLAN-engine-gap-define-vlm-method §4.1): hasMethod / hasComment / originType
    // ------------------------------------------------------------------


    /**
     * LBSTRESC per LBTESTCD: GLUC's value-level ItemRef carries a MethodOID and its ItemDef a
     * def:Origin element; HGB's ItemDef carries a CommentOID and the v1.0 @Origin attribute;
     * SODIUM's carries nothing. The parent ItemRef and ItemDef carry a method AND a comment — which
     * must never leak into the value-level answer.
     */
    private static MetaDataVersion methodMdv()
    {
        ItemDef lbtestcd = ItemDef.builder().oid("IT.LBTESTCD").name("LBTESTCD").dataType("text")
                .build();
        ItemDef lbstresc = ItemDef.builder().oid("IT.LBSTRESC").name("LBSTRESC").dataType("text")
                .commentOID("COM.PARENT")
                .valueListRef(ValueListRef.builder().valueListOID("VL.LBSTRESC").build()).build();
        ItemDef gluc = ItemDef.builder().oid("IT.LBSTRESC.GLUC").name("SET_GLUC").dataType("float")
                .originElement(Origin.builder().type("Derived").build()).build();
        ItemDef hgb = ItemDef.builder().oid("IT.LBSTRESC.HGB").name("SET_HGB").dataType("float")
                .commentOID("COM.HGB").origin("Collected").build();
        ItemDef sodium = ItemDef.builder().oid("IT.LBSTRESC.SODIUM").name("SET_SODIUM")
                .dataType("float").build();
        WhereClauseDef wcGluc = where("WC.GLUC", "GLUC");
        WhereClauseDef wcHgb = where("WC.HGB", "HGB");
        WhereClauseDef wcSodium = where("WC.SODIUM", "SODIUM");
        ValueListDef vl = ValueListDef.builder().oid("VL.LBSTRESC")
                .itemRefs(List.of(
                        ItemRef.builder().itemOID("IT.LBSTRESC.GLUC").orderNumber(1)
                                .methodOID("MT.GLUC")
                                .whereClauseRefs(List.of(
                                        WhereClauseRef.builder().whereClauseOID("WC.GLUC").build()))
                                .build(),
                        ItemRef.builder().itemOID("IT.LBSTRESC.HGB").orderNumber(2)
                                .whereClauseRefs(List.of(
                                        WhereClauseRef.builder().whereClauseOID("WC.HGB").build()))
                                .build(),
                        ItemRef.builder().itemOID("IT.LBSTRESC.SODIUM").orderNumber(3)
                                .whereClauseRefs(List.of(WhereClauseRef.builder()
                                        .whereClauseOID("WC.SODIUM").build()))
                                .build()))
                .build();
        ItemGroupDef lb = ItemGroupDef.builder().oid("IG.LB").name("LB").domain("LB")
                .itemRefs(List.of(
                        ItemRef.builder().itemOID("IT.LBSTRESC").methodOID("MT.PARENT").build(),
                        ItemRef.builder().itemOID("IT.LBTESTCD").build()))
                .build();
        return MetaDataVersion.builder().itemGroupDefs(List.of(lb))
                .itemDefs(List.of(lbstresc, lbtestcd, gluc, hgb, sodium)).valueListDefs(List.of(vl))
                .whereClauseDefs(List.of(wcGluc, wcHgb, wcSodium)).codeLists(List.of()).build();
    }


    private static WhereClauseDef where(String oid, String testcd)
    {
        return WhereClauseDef.builder().oid(oid).rangeChecks(List.of(RangeCheck.builder()
                .comparator("EQ").itemOID("IT.LBTESTCD").checkValues(List.of(cv(testcd))).build()))
                .build();
    }


    @Test
    void hasMethodReadsTheValueLevelItemRefNotTheParentOrTheItemDef()
    {
        VlmResolver r = VlmResolver.from(methodMdv());
        assertNotNull(r);
        VlmResolver.VlmMatch gluc = r.resolve("LB", "LBSTRESC", row(Map.of("LBTESTCD", "GLUC")), 0);
        VlmResolver.VlmMatch hgb = r.resolve("LB", "LBSTRESC", row(Map.of("LBTESTCD", "HGB")), 0);
        VlmResolver.VlmMatch sodium = r.resolve("LB", "LBSTRESC", row(Map.of("LBTESTCD", "SODIUM")),
                0);
        assertNotNull(gluc);
        assertNotNull(hgb);
        assertNotNull(sodium);
        assertTrue(gluc.hasMethod(), "ItemRef/@MethodOID on the value-level ItemRef");
        assertFalse(hgb.hasMethod(), "the parent ItemRef's MethodOID does not count (Q3 (b))");
        assertFalse(sodium.hasMethod());
        assertNull(r.resolve("LB", "LBSTRESC", row(Map.of("LBTESTCD", "XXX")), 0),
                "an unmatched record has no entry: the accessors answer missing");
    }


    @Test
    void hasCommentReadsTheValueLevelItemDefsCommentOid()
    {
        VlmResolver r = VlmResolver.from(methodMdv());
        assertNotNull(r);
        assertFalse(r.resolve("LB", "LBSTRESC", row(Map.of("LBTESTCD", "GLUC")), 0).hasComment(),
                "the parent ItemDef's CommentOID does not count");
        assertTrue(r.resolve("LB", "LBSTRESC", row(Map.of("LBTESTCD", "HGB")), 0).hasComment(),
                "ItemDef/@def:CommentOID on the value-level ItemDef, read as var_has_comment"
                        + " reads it");
        assertFalse(r.resolve("LB", "LBSTRESC", row(Map.of("LBTESTCD", "SODIUM")), 0).hasComment());
    }


    @Test
    void originTypeFollowsTheVariableLevelRuleElementFirstThenTheV10Attribute()
    {
        VlmResolver r = VlmResolver.from(methodMdv());
        assertNotNull(r);
        assertEquals("Derived",
                r.resolve("LB", "LBSTRESC", row(Map.of("LBTESTCD", "GLUC")), 0).originType(),
                "def:Origin/@Type");
        assertEquals("Collected",
                r.resolve("LB", "LBSTRESC", row(Map.of("LBTESTCD", "HGB")), 0).originType(),
                "the v1.0 ItemDef/@Origin fallback");
        assertEquals("",
                r.resolve("LB", "LBSTRESC", row(Map.of("LBTESTCD", "SODIUM")), 0).originType(),
                "no origin on a matched entry is the empty string, as var_origin_type (D14)");
    }


    /**
     * CJ-2 W5 (SIDEFX / RETVAL / NC-BRANCH/BOOLRET): a value list resolves under BOTH the dataset
     * NAME and its DOMAIN; a value-level ItemRef without a where-clause, and one whose where-clause
     * is not defined, never match (they come first by OrderNumber and must be passed over); the
     * match's coded codes are the Alias names of every CodeListItem AND EnumeratedItem, in order.
     */
    @Test
    void nameAndDomainKeysUnmatchableRefsSkippedAndCodedCodesFromBothItemKinds()
    {
        ItemDef t = ItemDef.builder().oid("IT.T").name("LBTESTCD").dataType("text").build();
        ItemDef parent = ItemDef.builder().oid("IT.P").name("LBSTRESC").dataType("text")
                .valueListRef(ValueListRef.builder().valueListOID("VL.P").build()).build();
        ItemDef noClause = ItemDef.builder().oid("IT.NOWC").name("NOWC").dataType("integer")
                .build();
        ItemDef dangling = ItemDef.builder().oid("IT.DANGLE").name("DANGLE").dataType("datetime")
                .build();
        CodeList cl = CodeList.builder().oid("CL.G")
                .codeListItems(List.of(CodeListItem.builder().codedValue("mg/dL")
                        .aliases(List
                                .of(Alias.builder().context("nci:ExtCodeID").name("C1").build()))
                        .build()))
                .enumeratedItems(List.of(
                        EnumeratedItem.builder().codedValue("mmol/L")
                                .aliases(List.of(Alias.builder().context("nci:ExtCodeID").name("C2")
                                        .build()))
                                .build(),
                        // name no term: skipped by the coded-values read (register NNL §1)
                        EnumeratedItem.builder().codedValue(" ").build(),
                        EnumeratedItem.builder().build()))
                .build();
        ItemDef gluc = ItemDef.builder().oid("IT.GLUC").name("GLUC").dataType("float")
                .codeListRef(CodeListRef.builder().codeListOID("CL.G").build()).build();
        WhereClauseDef wc = WhereClauseDef.builder().oid("WC.GLUC")
                .rangeChecks(List.of(RangeCheck.builder().comparator("EQ").itemOID("IT.T")
                        .checkValues(List.of(cv("GLUC"))).build()))
                .build();
        ValueListDef vl = ValueListDef.builder().oid("VL.P").itemRefs(List.of(
                ItemRef.builder().itemOID("IT.NOWC").orderNumber(1).build(),
                ItemRef.builder().itemOID("IT.DANGLE").orderNumber(2)
                        .whereClauseRefs(List.of(
                                WhereClauseRef.builder().whereClauseOID("WC.UNDEFINED").build()))
                        .build(),
                ItemRef.builder().itemOID("IT.GLUC").orderNumber(3)
                        .whereClauseRefs(
                                List.of(WhereClauseRef.builder().whereClauseOID("WC.GLUC").build()))
                        .build()))
                .build();
        ItemGroupDef ig = ItemGroupDef.builder().oid("IG.LB").name("LBCH").domain("LB")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.P").build(),
                        ItemRef.builder().itemOID("IT.T").build()))
                .build();
        VlmResolver r = VlmResolver.from(MetaDataVersion.builder().itemGroupDefs(List.of(ig))
                .itemDefs(List.of(parent, t, noClause, dangling, gluc)).valueListDefs(List.of(vl))
                .whereClauseDefs(List.of(wc)).codeLists(List.of(cl)).build());
        assertNotNull(r);

        for (String key : List.of("LBCH", "LB"))
        {
            VlmResolver.VlmMatch m = r.resolve(key, "LBSTRESC", row(Map.of("LBTESTCD", "GLUC")), 0);
            assertNotNull(m, key);
            assertEquals("float", m.dataType(),
                    key + ": the where-clause-less and dangling refs" + " never match");
            assertEquals(List.of("C1", "C2"), m.codedCodes(), key);
            assertEquals(List.of("mg/dL", "mmol/L"), m.codedValues(), key);
        }
    }


    /**
     * PLAN-vlm-matcher-shared T10 (VM-3 (a)): the match of an ItemRef is built once, at
     * {@link VlmResolver#from}, not per record — two records selecting the same ItemRef get the
     * same instance, through either entry point. A proxy for the per-record allocation the compiled
     * index removes; it also freezes that design.
     */
    @Test
    void aMatchIsBuiltOncePerItemRef()
    {
        VlmResolver r = VlmResolver.from(sampleMdv());
        assertNotNull(r);
        VlmResolver.VlmMatch first = r.resolve("LB", "LBSTRESC", row(Map.of("LBTESTCD", "GLUC")),
                0);
        VlmResolver.VlmMatch second = r.resolve("LB", "LBSTRESC",
                row(Map.of("LBTESTCD", "GLUC", "LBSPEC", "SERUM")), 0);
        assertNotNull(first);
        assertSame(first, second);
        assertSame(first, VlmResolver.resolve(r.lookup("LB", "LBSTRESC"),
                row(Map.of("LBTESTCD", "GLUC")), 0));
    }


    /** A CodeListItem with {@code coded} and a one-language Decode {@code decode}. */
    private static CodeListItem decoded(String coded, String decode)
    {
        TranslatedText tt = new TranslatedText();
        tt.setValue(decode);
        Decode d = new Decode();
        d.setTranslatedTexts(List.of(tt));
        return CodeListItem.builder().codedValue(coded).decode(d).build();
    }


    /**
     * PLAN-vlm-matcher-shared VM-3 (a) amended (review T2 L2): the codelist collections of a match
     * are built once per CodeList and shared by every match naming it, so the heap stays
     * O(codelists + ItemRefs), not O(ItemRefs x codelist size). Two value-level ItemDefs name one
     * CodeList; their matches are distinct but carry the same collection instances.
     */
    @Test
    void theCodelistCollectionsAreSharedPerCodeList()
    {
        ItemDef t = ItemDef.builder().oid("IT.T").name("T").dataType("text").build();
        ItemDef parent = ItemDef.builder().oid("IT.P").name("P").dataType("text")
                .valueListRef(ValueListRef.builder().valueListOID("VL.P").build()).build();
        CodeListRef unit = CodeListRef.builder().codeListOID("CL.U").build();
        ItemDef a = ItemDef.builder().oid("IT.A").name("A").dataType("integer").codeListRef(unit)
                .build();
        ItemDef b = ItemDef.builder().oid("IT.B").name("B").dataType("float").codeListRef(unit)
                .build();
        CodeList cl = CodeList.builder().oid("CL.U")
                .codeListItems(List.of(decoded("mg/dL", "Milligram per Deciliter"),
                        decoded("mmol/L", "Millimole per Liter")))
                .build();
        ItemGroupDef ig = ItemGroupDef.builder().oid("IG.D").name("D").domain("D")
                .itemRefs(List.of(ItemRef.builder().itemOID("IT.P").build(),
                        ItemRef.builder().itemOID("IT.T").build()))
                .build();
        VlmResolver r = VlmResolver
                .from(MetaDataVersion.builder().itemGroupDefs(List.of(ig))
                        .itemDefs(List.of(parent, t, a, b))
                        .valueListDefs(List.of(ValueListDef.builder().oid("VL.P")
                                .itemRefs(List.of(slicesRef("IT.A", 1, "WC.X"),
                                        slicesRef("IT.B", 2, "WC.Y")))
                                .build()))
                        .whereClauseDefs(List.of(whereT("WC.X", "X"), whereT("WC.Y", "Y")))
                        .codeLists(List.of(cl)).build());
        assertNotNull(r);

        VlmResolver.VlmMatch m1 = r.resolve("D", "P", row(Map.of("T", "X")), 0);
        VlmResolver.VlmMatch m2 = r.resolve("D", "P", row(Map.of("T", "Y")), 0);
        assertNotNull(m1);
        assertNotNull(m2);
        assertEquals("integer", m1.dataType());
        assertEquals("float", m2.dataType(), "two ItemRefs, two matches");
        assertEquals(List.of("mg/dL", "mmol/L"), m1.codedValues());
        assertEquals(Map.of("mg/dL", "Milligram per Deciliter", "mmol/L", "Millimole per Liter"),
                m1.codeDecodeMap());
        assertSame(m1.codedValues(), m2.codedValues(), "coded values shared per CodeList");
        assertSame(m1.codeDecodeMap(), m2.codeDecodeMap(), "code/decode map shared per CodeList");
    }
}
