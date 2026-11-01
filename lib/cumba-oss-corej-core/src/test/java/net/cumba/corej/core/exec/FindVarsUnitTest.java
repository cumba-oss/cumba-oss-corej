package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.NativeExprEvaluator;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-dynamic-column-functions} §2.4 at the unit: {@link FindVars} against the
 * {@code Requirements.Variables} matcher on the same table (the cross-surface assertion — one
 * parser, one matcher), the dataset-level evaluation count of a literal entry, and the load-time
 * entry checks.
 */
class FindVarsUnitTest
{

    private static IDataTable primary()
    {
        return RealTables.of("ADAE").str("USUBJID", "S1", "S1", "S2").str("TRT01P", "X", "X", "X")
                .str("TRT02P", "Y", "Y", "Y").str("TRT1P", "Z", "Z", "Z").str("TRTPG1", "", "", "")
                .str("TRTSEQP", "", "", "").build();
    }


    /**
     * ⭐ The cross-surface assertion: for every entry form, {@code find_vars(e)} returns exactly the
     * columns entry {@code e} matches in {@code Requirements.Variables} on the same table (the
     * Requirements side upper-cases; the table's names are upper-case already).
     */
    @Test
    void findVarsSelectsExactlyWhatTheRequirementsEntrySelects()
    {
        IDataTable t = primary();
        EvaluationContext ctx = EvaluationContext.builder().table(t).build();
        for (String entry : List.of("TRTxxP", "TRTPGy", "TRT*P", "TRT?P", "/TRT[0-9]+P/", "TRT01P",
                "TRT09P", "trtxxp", "TRTwP", "TRTSEQP"))
        {
            List<String> viaFindVars = FindVars.names(ctx, entry, true).stream()
                    .map(n -> n.toUpperCase(Locale.ROOT)).toList();
            List<String> viaRequirements = List.copyOf(
                    ScopeMatcher.resolveEntryNames(entry, t.getMetaData(), "AE", null).names());
            assertEquals(viaRequirements, viaFindVars.stream().sorted().toList(), entry);
        }
        assertEquals(List.of("TRT01P", "TRT02P"), FindVars.names(ctx, "TRTxxP", true),
                "and find_vars keeps the dataset's column order");
    }


    /** Level: a literal entry is one dataset-level evaluation — measured, not assumed. */
    @Test
    void aLiteralEntryIsMatchedOncePerExecution()
    {
        EvaluationContext ctx = EvaluationContext.builder().table(primary()).build();
        assertEquals(3, NativeExprEvaluator
                .evaluate(CheckExpressionParser
                        .parse("not empty(USUBJID) and count(find_vars(\"TRTxxP\")) == 2"), ctx)
                .cardinality());
        assertEquals(1, ctx.getWildcardColumns().computeCount(),
                "one column match for three rows: the literal entry is broadcast, not per row");
        // ⚠ The count alone cannot tell a broadcast from a per-row call served by the cache
        // (review round 1, lane B L1): assert the SHAPE too — a literal entry yields ONE
        // broadcast list (a ConstVector), a per-row entry a per-row vector.
        EvalRun run = EvalRun.fullRange(ctx);
        Vector literal = FindVars.evaluate(run, ConstVector.of("TRTxxP"), true);
        assertTrue(literal instanceof ConstVector, "a literal entry is one dataset-level list");
        assertEquals(List.of("TRT01P", "TRT02P"), literal.value(0).resolved());
        Vector perRow = FindVars.evaluate(run,
                new ComputedVector(3, DataValueType.STRING, row -> row == 2 ? "TRT1P" : "TRTxxP"),
                false);
        assertFalse(perRow instanceof ConstVector, "a computed entry is read per row");
        // Review round 2 (L3): and through the COMPILER, as a rule reaches it — the compiled
        // find_vars("TRTxxP") is one broadcast list, a column entry a per-row vector.
        assertTrue(net.cumba.corej.core.expr.eval.ExprCompiler.evaluateValueExpression(
                CheckExpressionParser.parse("find_vars(\"TRTxxP\")"), ctx) instanceof ConstVector,
                "the compiled literal entry is a ConstVector");
        assertFalse(net.cumba.corej.core.expr.eval.ExprCompiler.evaluateValueExpression(
                CheckExpressionParser.parse("find_vars(USUBJID)"), ctx) instanceof ConstVector,
                "the compiled column entry is read per row");
        assertEquals(List.of("TRT01P", "TRT02P"), perRow.value(0).resolved());
        assertEquals(List.of("TRT1P"), perRow.value(2).resolved());
    }


    @Test
    void theLoadTimeEntryChecksNameTheRightSpelling()
    {
        assertNull(FindVars.literalEntryError("ADSL.TRTxxA"));
        assertNull(FindVars.literalEntryError("ADSL./TRT[0-9]+A/"));
        assertNull(FindVars.literalEntryError("/^TRT.+A$/"), "an anchored regex is fine");
        String dotted = FindVars.literalEntryError("/ADSL.TRT01A/");
        assertNotNull(dotted);
        assertTrue(dotted.contains("\"ADSL./TRT01A/\""), dotted);
        String escaped = FindVars.literalEntryError("/ADSL\\.TRT01A/");
        assertNotNull(escaped);
        assertTrue(escaped.contains("\"ADSL./TRT01A/\""), escaped);
        assertNotNull(FindVars.literalEntryError("TRTxxP:N"));
        assertNotNull(FindVars.literalEntryError("ADSL.--SEQ"));
        assertNotNull(FindVars.literalEntryError("/TRT[/"));
        assertTrue(FindVars.isRegexEntry("/^--.*SEQ$/"));
        assertTrue(FindVars.isRegexEntry("ADSL./TRT0[12]A/"));
        assertFalse(FindVars.isRegexEntry("TRTxxP"));
    }


    @Test
    void anOutputVariablePatternIsRecognisedByShapeOnly()
    {
        assertTrue(FindVars.isOutputVariablePattern("ADSL.TRTxxA"));
        assertTrue(FindVars.isOutputVariablePattern("TRT*P"));
        assertTrue(FindVars.isOutputVariablePattern("ADSL./TRT0[12]N/"));
        // Review round 2 (CIT §1, templates too): a lower-case qualifier or glob is a pattern
        // entry as it is in Requirements.Variables — the matcher decides, not the first letter.
        assertTrue(FindVars.isOutputVariablePattern("adsl.TRTxxA"));
        assertTrue(FindVars.isOutputVariablePattern("trt0?p"));
        for (String kept : List.of("USUBJID", "ADSL.TRT01A", "$b", "!AESEV", "variable_name",
                "ADSL.AP${*}SDT", "library_variable_label", "*DTM", "*GRyN", "RELREC.**TERM"))
        {
            assertFalse(FindVars.isOutputVariablePattern(kept), kept);
        }
    }


    /**
     * A pattern-shaped entry that is itself the name of a column IS that column — kept verbatim
     * ({@code FindVars.namesAColumn}: the rulespec harness's template-named fixture columns stand
     * for the expanded member, review round 1 F5).
     */
    @Test
    void anOutputVariableThatNamesAColumnIsKept()
    {
        IDataTable t = RealTables.of("ADSL").str("USUBJID", "S1").str("TRTxxP", "Placebo")
                .str("TRT01P", "A").build();
        EvaluationContext ctx = EvaluationContext.builder().table(t).build();
        assertEquals(List.of("USUBJID", "TRTxxP"),
                FindVars.expandOutputVariables(List.of("USUBJID", "TRTxxP"), ctx));
        assertEquals(List.of("TRT01P"), FindVars.expandOutputVariables(List.of("TRT0?P"), ctx),
                "a glob that names no column expands to the columns it matches");
    }

    /**
     * Entry texts no other test has asked about: {@code entryNames} and
     * {@code isOutputVariablePattern} memoise per entry text JVM-wide, so a classification is
     * computed — not served from an earlier answer — only for a text seen for the first time.
     */
    private static final java.util.concurrent.atomic.AtomicInteger FRESH = new java.util.concurrent.atomic.AtomicInteger();

    private static String fresh(String stem)
    {
        // letters only: a digit would change the shape the matcher classifies
        StringBuilder out = new StringBuilder(stem).append('Q');
        String.valueOf(FRESH.incrementAndGet()).chars()
                .forEach(c -> out.append((char) ('A' + c - '0')));
        return out.toString();
    }


    /**
     * CJ-2 W5 (RETVAL): a per-row entry hands a missing entry's own cell through (its identity
     * kept), a non-text entry reads the computed missing, a text entry its names; a broadcast
     * missing entry is that missing on every row.
     */
    @Test
    void aMissingEntryAnswersItsOwnMissingPerRowAndBroadcast()
    {
        EvaluationContext ctx = EvaluationContext.builder().table(primary()).build();
        EvalRun run = EvalRun.fullRange(ctx);
        Vector perRow = FindVars.evaluate(run,
                new ComputedVector(3, DataValueType.STRING,
                        row -> row == 0
                                ? new net.cumba.datatable.values.DataValueMissing(
                                        net.cumba.datatable.values.MissingValue.MIS_A)
                                : row == 1 ? 5L : "TRTxxP"),
                false);
        assertEquals(net.cumba.datatable.values.MissingValue.MIS_A, perRow.value(0).missing());
        assertEquals(net.cumba.datatable.values.MissingValue.MIS, perRow.value(1).missing());
        assertEquals(List.of("TRT01P", "TRT02P"), perRow.value(2).resolved());
        // a broadcast entry carries no cell identity: its missing is the payload-less MIS
        Vector broadcast = FindVars.evaluate(run, ConstVector.computedMissing(), true);
        for (int row = 0; row < 3; row++)
        {
            assertEquals(net.cumba.datatable.values.MissingValue.MIS,
                    broadcast.value(row).missing(), "row " + row);
        }
    }


    /**
     * CJ-2 W5 (BOOLRET / RETVAL): {@code entryNames}' truth table — the same name ignoring case, a
     * {@code --} entry over any variable prefix, an unqualified pattern entry through the
     * {@code find_vars} matcher; a qualified pattern, a different literal and a non-matching name
     * are not.
     */
    @Test
    void anEntryNamesExactlyTheNamesItResolvesTo()
    {
        assertTrue(FindVars.entryNames("AETERM", "aeterm"));
        assertFalse(FindVars.entryNames("AETERM", "AEDECOD"));
        String dash = fresh("--ZT");
        String tail = dash.substring(2);
        assertTrue(FindVars.entryNames(dash, "AE" + tail));
        assertTrue(FindVars.entryNames(dash, tail), "a SUPP's empty prefix");
        assertFalse(FindVars.entryNames(dash, "AE" + tail + "X"));
        assertTrue(FindVars.entryNames("TRTxxP", "TRT01P"));
        assertFalse(FindVars.entryNames("TRTxxP", "TRT01A"));
        assertFalse(FindVars.entryNames("ADSL.TRTxxP", "TRT01P"), "a qualified pattern");
    }


    /**
     * CJ-2 W5 (BOOLRET): {@code isOutputVariablePattern} on texts never classified before — every
     * excluded spelling answers {@code false} on its first classification, a literal name too, and
     * a template / glob answers {@code true}.
     */
    @Test
    void aFreshEntryIsClassifiedByItsShape()
    {
        assertFalse(FindVars.isOutputVariablePattern(null));
        assertFalse(FindVars.isOutputVariablePattern(""));
        for (String excluded : List.of(fresh("$zb"), fresh("!TRTxxP"), fresh("*DTM"),
                "AP${*}SDT" + fresh(""), "RELREC.**TERM" + fresh("")))
        {
            assertFalse(FindVars.isOutputVariablePattern(excluded), excluded);
        }
        assertFalse(FindVars.isOutputVariablePattern(fresh("ZQLITERAL")), "a literal name");
        assertTrue(FindVars.isOutputVariablePattern(fresh("ZQ") + "xxP"), "a template");
    }


    /**
     * CJ-2 W6 (null vs MIS): the computed missing a non-text entry answers is a real
     * {@code DataValueMissing} cell on both channels — per row, and broadcast for a constant entry
     * — never an anonymous wrapper of {@code null} that only the identity channel reads as MIS.
     */
    @Test
    void aNonTextEntryAnswersARealMissingCellPerRowAndBroadcast()
    {
        EvaluationContext ctx = EvaluationContext.builder().table(primary()).build();
        EvalRun run = EvalRun.fullRange(ctx);
        Vector perRow = FindVars.evaluate(run,
                new ComputedVector(3, DataValueType.STRING, row -> row == 1 ? 5L : "TRTxxP"),
                false);
        assertTrue(perRow.value(1).cell() instanceof net.cumba.datatable.values.DataValueMissing,
                () -> "per row: " + perRow.value(1).cell().getClass());
        assertEquals(net.cumba.datatable.values.MissingValue.MIS, perRow.value(1).missing());
        Vector broadcast = FindVars.evaluate(run, ConstVector.of(5L), true);
        for (int row = 0; row < 3; row++)
        {
            int r = row;
            assertTrue(
                    broadcast.value(row)
                            .cell() instanceof net.cumba.datatable.values.DataValueMissing,
                    () -> "broadcast row " + r + ": " + broadcast.value(r).cell().getClass());
            assertEquals(net.cumba.datatable.values.MissingValue.MIS,
                    broadcast.value(row).missing());
        }
    }


    /**
     * CJ-2 W6 (LOGIC): a {@code --} entry with a stem before the marker reads the stem first and
     * the variable prefix where the {@code --} stands — never a prefix in front of the stem.
     */
    @Test
    void aStemBeforeTheWildcardIsMatchedInPlace()
    {
        String tail = fresh("T");
        String entry = "ZQ--" + tail;
        assertTrue(FindVars.entryNames(entry, "ZQAE" + tail));
        assertTrue(FindVars.entryNames(entry, "ZQ" + tail), "an empty prefix");
        assertFalse(FindVars.entryNames(entry, "AEZQ" + tail), "the prefix stands at the --");
    }


    /** A joined dataset listing {@code columns}, lacking every other column on every row. */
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
            public List<net.cumba.datatable.DataTableColumnMeta> columns()
            {
                List<net.cumba.datatable.DataTableColumnMeta> out = new java.util.ArrayList<>();
                for (String c : names)
                {
                    out.add(net.cumba.datatable.DataTableColumnMeta.builder().index(out.size())
                            .name(c).label(c).type(DataValueType.STRING).build());
                }
                return out;
            }
        };
    }


    /**
     * CJ-2 W6 (NULL): a qualified pattern entry that is also a column of its joined dataset is that
     * column, kept verbatim; one the join lacks is expanded to the join's matching columns.
     */
    @Test
    void aQualifiedPatternNamingAJoinedColumnIsKept()
    {
        IDataTable t = RealTables.of("AE").str("USUBJID", "S1").build();
        EvaluationContext named = EvaluationContext.builder().table(t)
                .mergedView(ExecCalls
                        .joinsView(java.util.Map.of("ADSL", joinOf("ADSL", "TRTxxA", "TRT01A"))))
                .build();
        assertEquals(List.of("ADSL.TRTxxA"),
                FindVars.expandOutputVariables(List.of("ADSL.TRTxxA"), named));
        EvaluationContext lacking = EvaluationContext.builder().table(t)
                .mergedView(ExecCalls.joinsView(java.util.Map.of("ADSL", joinOf("ADSL", "TRT01A"))))
                .build();
        assertEquals(List.of("ADSL.TRT01A"),
                FindVars.expandOutputVariables(List.of("ADSL.TRTxxA"), lacking));
    }


    /**
     * CJ-2 W7 (IDX): a pattern-shaped output variable naming the table's FIRST column is that
     * column too — kept verbatim, not expanded to the members it would match.
     */
    @Test
    void anOutputVariableNamingTheFirstColumnIsKept()
    {
        IDataTable t = RealTables.of("ADSL").str("TRTxxP", "Placebo").str("TRT01P", "A").build();
        EvaluationContext ctx = EvaluationContext.builder().table(t).build();
        assertEquals(List.of("TRTxxP"), FindVars.expandOutputVariables(List.of("TRTxxP"), ctx));
    }
}
