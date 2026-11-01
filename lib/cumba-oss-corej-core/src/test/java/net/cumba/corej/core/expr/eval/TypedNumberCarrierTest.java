package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-corej-typed-number-carriers} T6 (C86 residue, PACK K): every producer the P0-C census
 * ({@code plans/findings/CENSUS-value-producers.md}) classifies as <i>computing-numeric</i> or
 * <i>selector</i> hands back a carrier whose cell kind matches what it computes or selects, and
 * reports that kind as its {@link Vector#definiteKind()} — the one input the run-time column-type
 * check reads, once per (rule, dataset) ({@code D35}, TN-3).
 *
 * <p>
 * ⭐ The roster is a {@code List.of} of producer names and its size is asserted against the census
 * count, so a producer dropped from the roster (or a case silently not run) reds the test instead
 * of shrinking the population unseen (memories {@code count-pin-blind-to-rekey},
 * {@code silent-disarming-guards}).
 * </p>
 */
class TypedNumberCarrierTest
{

    /**
     * The census count of classified producers (P0-C §"P1 change list", roster C: 30) plus the
     * dataset-level {@code read_value} — the census's K2 site
     * ({@code GroupedAggregate.constantCell}), a producer of its own carrier shape (a constant),
     * added by the terminal review (LOW-1).
     */
    private static final int CENSUS_ROSTER_SIZE = 31;

    /**
     * The census producers that need a context the plain fixture lacks (a VLM resolver, table
     * metadata) — asserted by {@link #contextBoundNumericProducersReportNumeric()}.
     */
    private static final List<String> CONTEXT_BOUND = List.of("vlm_length", "vlm_value_length",
            "extract_metadata");

    private static final ColumnTypeGate.Kind NUMERIC = ColumnTypeGate.Kind.NUMERIC;

    private static final ColumnTypeGate.Kind CHARACTER = ColumnTypeGate.Kind.CHARACTER;

    /**
     * NUMCOL / NUM2 Num; CHARCOL Char (a blank row); ALLBLANK Char, blank in every row; D1 / D2 ISO
     * dates (Char); NAMECOL names a Num column on row 0 and a Char column on row 1.
     */
    private static IDataTable table()
    {
        return MockTable.of().name("AE").col("USUBJID", "S1", "S1", "S2")
                .colLong("NUMCOL", 3L, 7L, null).colLong("NUM2", 4L, 1L, 9L)
                .col("CHARCOL", "a", "", "c").col("ALLBLANK", "", "", "")
                .col("TXTNUM", "1", "2.5", "x").col("D1", "2020-01-02", "2021-03-04", "2019-05-06")
                .col("D2", "2020-01-05", "2021-03-01", "2019-05-06")
                .col("NAMECOL", "NUMCOL", "CHARCOL", "NUMCOL").col("RDOMAIN", "AE", "AE", "AE")
                .col("IDVAR", "USUBJID", "USUBJID", "USUBJID").col("IDVARVAL", "S1", "S2", "S9")
                .build();
    }


    private static EvaluationContext ctx()
    {
        IDataTable t = table();
        return EvaluationContext.builder().table(t).datasetResolver(new Study(t)).build();
    }

    /** The one-dataset study {@code AE}, with an inventory ({@code variable_count}). */
    private record Study(IDataTable ae) implements DatasetResolver.WithInventory
    {

        @Override
        public @Nullable IDataTable resolve(String name)
        {
            return "AE".equalsIgnoreCase(name) ? ae : null;
        }


        @Override
        public Set<String> availableDatasets()
        {
            return Set.of("AE");
        }
    }

    private static Vector value(String expression)
    {
        Vector v = ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse(expression),
                ctx());
        assertNotNull(v, expression + " compiles to a value vector");
        return v;
    }


    /** The kind of the first present, non-blank row's cell, or {@code null} when none is. */
    private static ColumnTypeGate.@Nullable Kind cellKind(Vector v, int rows)
    {
        int r = 0;
        while (r < rows
                && (v.value(r).isMissing() || v.value(r).cell().getValueAsString().isEmpty()))
        {
            r++;
        }
        return r < rows ? ColumnTypeGate.kindOf(v.value(r).cell().getType()) : null;
    }

    /** One roster row: the producer's name, an expression calling it, the expected kind. */
    private record Case(String producer, String expression, ColumnTypeGate.Kind kind)
    {
    }

    /** The census roster: one case per classified producer (selectors first). */
    private static final List<Case> ROSTER = List.of(
            // selectors — the selected operand's own cell, the kind its operands agree on
            new Case("coalesce", "coalesce(NUMCOL, 7)", NUMERIC),
            new Case("colref", "colref(\"NUMCOL\")", NUMERIC),
            new Case("max", "max(NUMCOL, group=[USUBJID])", NUMERIC),
            new Case("row_max", "row_max(name_pattern=\"^NUM[0-9A-Z]*$\")", NUMERIC),
            new Case("read_value", "read_value(NUMCOL, domain=AE, mode=\"MAX\", group=[USUBJID])",
                    NUMERIC),
            new Case("read_value/dataset-level", "read_value(NUMCOL, domain=AE, mode=\"MAX\")",
                    NUMERIC),
            new Case("min_date", "min_date(D1, group=[USUBJID])", CHARACTER),
            new Case("max_date", "max_date(D1, group=[USUBJID])", CHARACTER),
            new Case("earliest_date", "earliest_date(D1, D2)", CHARACTER),
            new Case("latest_date", "latest_date(D1, D2)", CHARACTER),
            // computing-numeric — a numeric payload, declared LONG / DOUBLE
            new Case("len", "len(CHARCOL)", NUMERIC), new Case("count", "count(CHARCOL)", NUMERIC),
            new Case("char", "char(CHARCOL)", NUMERIC), new Case("abs", "abs(NUMCOL)", NUMERIC),
            new Case("round", "round(NUMCOL)", NUMERIC),
            new Case("floor", "floor(NUMCOL)", NUMERIC), new Case("ceil", "ceil(NUMCOL)", NUMERIC),
            new Case("year", "year(D1)", NUMERIC), new Case("month", "month(D1)", NUMERIC),
            new Case("day", "day(D1)", NUMERIC), new Case("num", "num(TXTNUM)", NUMERIC),
            new Case("max_value_length", "max_value_length(CHARCOL)", NUMERIC),
            new Case("record_count", "record_count()", NUMERIC),
            new Case("date_diff_days", "date_diff_days(D2, D1)", NUMERIC),
            new Case("dy", "dy(D2, D1)", NUMERIC), new Case("arithmetic", "NUMCOL + NUM2", NUMERIC),
            new Case("variable_count", "variable_count(\"NUMCOL\")", NUMERIC),
            new Case("referenced_record_count",
                    "referenced_record_count(RDOMAIN, IDVARVAL, key_variable=IDVAR, keys=[USUBJID])",
                    NUMERIC));

    @Test
    @DisplayName("the roster covers the census population: one case per producer, none twice")
    void rosterMatchesTheCensus()
    {
        Set<String> names = new LinkedHashSet<>();
        for (Case c : ROSTER)
        {
            assertTrue(names.add(c.producer()), "producer listed twice: " + c.producer());
        }
        for (String producer : CONTEXT_BOUND)
        {
            assertTrue(names.add(producer), "producer listed twice: " + producer);
        }
        assertEquals(CENSUS_ROSTER_SIZE, names.size(),
                "the roster's size is the census count — re-derive the census before changing it");
    }


    @Test
    @DisplayName("every classified producer reports its definite kind, and its cells carry it")
    void classifiedProducersReportTheirDefiniteKind()
    {
        List<org.junit.jupiter.api.function.Executable> checks = new ArrayList<>();
        int run = 0;
        for (Case c : ROSTER)
        {
            run++;
            checks.add(() ->
            {
                Vector v = value(c.expression());
                assertEquals(c.kind(), v.definiteKind(), c + ": definiteKind()");
                assertEquals(c.kind(), cellKind(v, 3), c + ": the cells' kind");
            });
        }
        assertEquals(ROSTER.size(), run, "every roster case ran");
        assertAll(checks);
    }


    @Test
    @DisplayName("the census producers outside the plain fixture: vlm_length, vlm_value_length, dataset_size")
    void contextBoundNumericProducersReportNumeric() throws java.io.IOException
    {
        net.cumba.cdisc.define.ODM odm;
        try (java.io.InputStream in = TypedNumberCarrierTest.class
                .getResourceAsStream("/define/define-vlm-method.xml"))
        {
            assertNotNull(in, "fixture");
            odm = new net.cumba.cdisc.define.DefineXmlParser().parse(in);
        }
        var provider = new net.cumba.corej.core.metadata.OdmDefineXMLProvider(odm);
        var vlm = net.cumba.corej.core.metadata.VlmResolver.from(provider.metaDataVersion());
        assertNotNull(vlm, "the fixture carries value-level metadata");
        IDataTable lb = MockTable.of().name("LB").col("LBTESTCD", "GLUC", "HGB")
                .col("LBSTRESC", "5.1", "14").build();
        EvaluationContext c = EvaluationContext.builder().table(lb).datasetResolver(_ -> null)
                .domainName("LB").vlmResolver(vlm)
                .defineProvider(
                        new net.cumba.corej.core.metadata.DefineXmlMetadataProvider(provider, null))
                .variables(java.util.Map.of("variable_name", "LBSTRESC")).build();
        for (String e : List.of("vlm_length(varname())", "vlm_value_length(varname())"))
        {
            Vector v = ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse(e), c);
            assertNotNull(v, e);
            assertEquals(NUMERIC, v.definiteKind(), e);
        }
        net.cumba.datatable.view.OverlayDataTable bw = net.cumba.datatable.view.OverlayDataTable
                .empty("BW", "Body Weight", 1);
        bw.addColumn("STUDYID", DataValueType.STRING, "Study Identifier");
        bw.setValue(0, 0, "S");
        bw.setTableMetaData("dataset_size", 6_000_000_000L);
        Vector size = ExprCompiler.evaluateValueExpression(
                CheckExpressionParser.parse("extract_metadata(\"dataset_size\")"),
                EvaluationContext.builder().table(bw).build());
        assertNotNull(size);
        assertEquals(NUMERIC, size.definiteKind(), "dataset_size is a broadcast number (K1)");
    }


    @Test
    @DisplayName("M1: max_value_length (chars and bytes) is a number cell, not its text")
    void maxValueLengthIsANumber()
    {
        for (String e : List.of("max_value_length(CHARCOL)",
                "max_value_length(CHARCOL, unit=\"bytes\", encoding=\"UTF-8\")",
                "max_value_length(\"CHARCOL\")"))
        {
            Vector v = value(e);
            IDataValue cell = v.value(0).cell();
            assertEquals(DataValueType.DOUBLE, cell.getType(), e);
            assertEquals("1", cell.getValueAsString(), e + ": the canonical number text");
            assertEquals(1L, v.value(0).resolved(), e + ": a Long payload");
            assertEquals(NUMERIC, v.definiteKind(), e);
        }
    }


    @Test
    @DisplayName("M2/M3: coalesce hands back the selected cell; text stays text; identity survives")
    void coalesceHandsBackTheSelectedCell()
    {
        Vector numeric = value("coalesce(NUMCOL, 7)");
        assertEquals(NUMERIC, ColumnTypeGate.kindOf(numeric.declaredType()),
                "the operands' common (numeric) type");
        assertEquals(NUMERIC, ColumnTypeGate.kindOf(numeric.value(0).cell().getType()),
                "the column's own number cell");
        assertEquals("3", numeric.value(0).cell().getValueAsString());
        assertInstanceOf(Number.class, numeric.value(2).resolved(),
                "the literal's own number payload, not a derived cell's text (census H-1)");
        Vector text = value("coalesce(CHARCOL, \"x\")");
        assertEquals(DataValueType.STRING, text.declaredType());
        assertEquals(CHARACTER, text.definiteKind());
        assertEquals("x", text.value(1).resolved(), "\"\" is skipped");
        assertEquals("a", text.value(0).resolved());
        IDataTable withA = net.cumba.corej.core.exec.RealTables.of("AE")
                .dbl("N", MissingValue.MIS_A.asDouble()).dbl("M", MissingValue.MIS_A.asDouble())
                .build();
        Vector carried = ExprCompiler.evaluateValueExpression(
                CheckExpressionParser.parse("coalesce(N, M)"),
                EvaluationContext.builder().table(withA).build());
        assertNotNull(carried);
        assertSame(MissingValue.MIS_A, carried.value(0).missing(), ".A stays .A");
    }


    @Test
    @DisplayName("M4: colref over a literal name declares the column; a per-row name declares none")
    void colrefLiteralNameDeclaresTheColumn()
    {
        Vector num = value("colref(\"NUMCOL\")");
        assertEquals(NUMERIC, ColumnTypeGate.kindOf(num.declaredType()), "the column's type");
        assertEquals(NUMERIC, num.definiteKind());
        assertFalse(num.isBlank());
        Vector chr = value("colref(\"CHARCOL\")");
        assertEquals(CHARACTER, chr.definiteKind());
        assertFalse(chr.isBlank());
        Vector blank = value("colref(\"ALLBLANK\")");
        assertEquals(CHARACTER, blank.definiteKind());
        assertTrue(blank.isBlank(), "ECT-Q5: the named column's blankness");
        Vector perRow = value("colref(NAMECOL)");
        assertEquals(DataValueType.STRING, perRow.declaredType());
        assertNull(perRow.definiteKind(), "a per-row name states no kind");
    }


    @Test
    @DisplayName("no definite kind: mixed selectors, per-row colref, text producers, unclassified constants")
    void unclassifiedProducersStateNoKind()
    {
        assertAll(() -> assertNull(value("coalesce(NUMCOL, CHARCOL)").definiteKind(), "mixed"),
                () -> assertNull(value("colref(concat(\"\", NAMECOL))").definiteKind(),
                        "per-row name"),
                () -> assertNull(value("upper(CHARCOL)").definiteKind(), "a text producer"),
                () -> assertNull(ConstVector.of("x").definiteKind(), "an unclassified constant"),
                () -> assertNull(ConstVector.computedMissing().definiteKind(),
                        "the computed-missing broadcast"));
    }


    @Test
    @DisplayName("the definite kind survives the store form (frozen and materialised) and a remap")
    void definiteKindSurvivesStoreAndRemap()
    {
        // review LOW-1: six rows — two levels freeze (the cap is rows / 2 = 3), six distinct
        // values exceed it and materialise; the 3-row fixture never reached the frozen form
        IDataTable six = MockTable.of().name("AE").colLong("TWO", 1L, 2L, 1L, 2L, 1L, null)
                .colLong("SIX", 1L, 2L, 3L, 4L, 5L, 6L).build();
        EvaluationContext c = EvaluationContext.builder().table(six).build();
        for (String e : List.of("coalesce(TWO, 2)", "coalesce(SIX, 7)"))
        {
            ComputedVector cv = (ComputedVector) ExprCompiler
                    .evaluateValueExpression(CheckExpressionParser.parse(e), c);
            assertNotNull(cv, e);
            ComputedVector.Stored stored = ComputedVector.storeForm(cv);
            ComputedVector form = (ComputedVector) stored.vector();
            assertTrue(form.isStored(), e + ": " + stored.form());
            assertEquals(e.contains("TWO"), form.isFrozen(), e + ": " + stored.form());
            assertEquals(NUMERIC, form.definiteKind(), e + ": " + stored.form());
            assertEquals(NUMERIC, ComputedVector.remapped(cv, 6, r -> r).definiteKind(), e);
        }
    }


    /**
     * Review LOW-1 — census negatives that fix the kind decision of the two selectors with a type
     * rule of their own: {@code earliest_date} over operands of different types states none (the
     * {@code ScalarDateExtremes} kind condition, not a constant), and {@code row_max} over both
     * kinds with values in both ERRORs while one all-blank kind leaves the live one.
     */
    @Test
    @DisplayName("negatives: earliest_date over mixed types states no kind; row_max over mixed kinds")
    void mixedTypeSelectorsStateNoKindOrError()
    {
        assertNull(value("earliest_date(D1, NUMCOL)").definiteKind(), "a Char and a Num operand");
        assertNull(value("latest_date(NUMCOL, D2)").definiteKind(), "a Num and a Char operand");
        assertThrows(ColumnTypeMismatchException.class,
                () -> value("row_max(name_pattern=\"^(NUMCOL|CHARCOL)$\")"),
                "both kinds carry values: no common order");
        assertEquals(NUMERIC, value("row_max(name_pattern=\"^(NUMCOL|ALLBLANK)$\")").definiteKind(),
                "the blank Char column takes no part: the live kind decides");
    }


    @Test
    @DisplayName("a broadcast number is NUMERIC; a constant is blank iff its value is missing or \"\"")
    void constantKindsAndBlankness()
    {
        assertEquals(NUMERIC, ConstVector.of(3L).definiteKind());
        assertEquals(NUMERIC, ConstVector.of(2.5).definiteKind());
        assertTrue(ConstVector.computedMissing().isBlank());
        assertTrue(ConstVector.of("").isBlank());
        assertFalse(ConstVector.of("x").isBlank());
        assertFalse(ConstVector.of(0L).isBlank());
    }

}
