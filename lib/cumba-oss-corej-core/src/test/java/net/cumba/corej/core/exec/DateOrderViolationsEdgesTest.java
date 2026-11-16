package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * {@link DateOrderViolations} edges {@code DateOrderViolationsTest} leaves open: the load-time
 * reading of the call by its two public entry points, the key's column inventory over every
 * expression shape, the key / date slot forms, the evaluation's run bounds, and the kernel's
 * per-group state — one kernel serves every group of a run, so each group must start clean. Every
 * evaluation that reaches the sweep's binary search is bounded.
 */
class DateOrderViolationsEdgesTest
{

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final Duration BOUND = Duration.ofSeconds(2);

    private static Expr.Call call(String aSource)
    {
        return (Expr.Call) CheckExpressionParser.parse(aSource);
    }


    private static DateOrderViolations.Spec spec(String aSource)
    {
        return DateOrderViolations.spec(call(aSource));
    }


    private static String specError(String aSource)
    {
        return assertThrows(ExpressionException.class, () -> spec(aSource)).getMessage();
    }

    // ------------------------------------------------------------------ the call, read at load


    /**
     * {@code spec} itself refuses {@code keep_missings=} without a group — the reading a caller
     * that never ran the loader's separate keyword check gets.
     */
    @Test
    void theSpecRefusesKeepMissingsWithoutAGroup()
    {
        String message = specError("is_increasing_by_date(SEQ, date=DT, keep_missings=false)");
        assertTrue(message.contains(
                "`keep_missings` on `is_increasing_by_date` requires a" + " non-empty `group=`"),
                message);
        assertEquals(List.of(),
                spec("is_increasing_by_date(SEQ, date=DT, group=[USUBJID],"
                        + " keep_missings=false)").filter() == null ? List.of()
                                : List.of("filter"));
    }


    /** The loader's keyword check refuses the same, on the call as authored; other calls pass. */
    @Test
    void theKeywordCheckRefusesKeepMissingsWithoutAGroup()
    {
        ExpressionException e = assertThrows(ExpressionException.class,
                () -> DateOrderViolations.rejectKeepMissingsWithoutGroup(
                        call("is_increasing_by_date(SEQ, date=DT, group=[], keep_missings=true)")));
        assertTrue(e.getMessage().contains("requires a non-empty `group=`"), e.getMessage());
        DateOrderViolations.rejectKeepMissingsWithoutGroup(
                call("is_increasing_by_date(SEQ, date=DT, group=[USUBJID], keep_missings=true)"));
        DateOrderViolations
                .rejectKeepMissingsWithoutGroup(call("is_sorted_by(SEQ, keep_missings=true)"));
    }


    /**
     * The key's column inventory (an absent one flags no row): every column reference of the key
     * expression, once each, in order — through a binary operator, a call's positional and keyword
     * arguments, a list literal, {@code and} / {@code or} / {@code not}; a {@code --} wildcard and
     * a dotted name count, a {@code $}-reference does not.
     */
    @Test
    void theKeyColumnsAreEveryColumnTheKeyReads()
    {
        assertEquals(List.of("A", "B"), keyColumns("A + B + A"));
        assertEquals(List.of("A", "B"), keyColumns("index_of(A, values=B)"));
        assertEquals(List.of("A", "B", "C"), keyColumns("index_of(A, values=[B, C])"));
        assertEquals(List.of("A", "B"), keyColumns("(A == \"x\" and B == \"y\")"));
        assertEquals(List.of("A", "B"), keyColumns("(A == \"x\" or B == \"y\")"));
        assertEquals(List.of("A"), keyColumns("(not (A == \"x\"))"));
        assertEquals(List.of("--SEQ"), keyColumns("--SEQ"));
        assertEquals(List.of("AE.AESEQ"), keyColumns("AE.AESEQ"));
        assertEquals(List.of(), keyColumns("$n"));
    }


    private static List<String> keyColumns(String aKey)
    {
        return spec("is_increasing_by_date(" + aKey + ", date=DT)").keyColumns();
    }


    /** A {@code --} wildcard key and a {@code --} wildcard date are columns. */
    @Test
    void aWildcardKeyAndAWildcardDateAreColumns()
    {
        DateOrderViolations.Spec wildcard = spec("is_increasing_by_date(--SEQ, date=--DTC)");
        assertEquals("--DTC", wildcard.date());
        assertTrue(wildcard.key() instanceof Expr.Ref, String.valueOf(wildcard.key()));
    }


    /**
     * A second positional argument is refused naming the keyword spelling of the date; only a THIRD
     * positional argument adds the hint for the remaining keywords.
     */
    @Test
    void aPositionalDateIsRefusedWithTheHintTheCallNeeds()
    {
        String two = specError("is_increasing_by_date(SEQ, DT)");
        assertTrue(two.endsWith("the date is read by keyword only: write date=DT"), two);
        String three = specError("is_increasing_by_date(SEQ, DT, [USUBJID])");
        assertTrue(three.endsWith("write date=DT (and group=, filter=, keep_missings= by keyword)"),
                three);
    }


    /** The {@code date=} refusals name the form written: a non-string literal, a binding. */
    @Test
    void theDateRefusalNamesTheFormWritten()
    {
        String number = specError("is_increasing_by_date(SEQ, date=1)");
        assertTrue(number.endsWith("takes one column reference, not the literal 1"), number);
        String binding = specError("is_increasing_by_date(SEQ, date=$d)");
        assertTrue(binding.endsWith(
                "takes one column reference, not the binding $d, which does not hold a bare column"),
                binding);
    }

    // ------------------------------------------------------------------ the evaluation


    private static Rule load(String aCheck, Map<String, String> aBindings) throws IOException
    {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("Core", Map.of("Id", "EL5-EDGE"));
        body.put("Sensitivity", "Record");
        if (!aBindings.isEmpty())
        {
            List<Map<String, String>> list = new ArrayList<>();
            aBindings.forEach((n, e) -> list.add(Map.of("name", n, "expression", e)));
            body.put("Bindings", list);
        }
        body.put("Check", Map.of("expression", aCheck));
        body.put("Outcome", Map.of("Message", "m"));
        Rule rule = RulePackageLoader
                .loadFromString(JSON.writeValueAsString(Map.of("rules", Map.of("x", body))))
                .getRules().get("x");
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    /** The 1-based rows the rule flags, bounded. */
    private static Set<Long> fired(String aCheck, Map<String, String> aBindings, IDataTable aTable)
        throws IOException
    {
        Rule rule = load(aCheck, aBindings);
        RuleExecutionResult result = assertTimeoutPreemptively(BOUND,
                () -> RuleRunnerCalls.execute(rule, aTable));
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(),
                () -> String.valueOf(result.getStatusMessage()));
        return result.getViolations().stream().map(Violation::getRowNumber)
                .collect(Collectors.toSet());
    }


    private static Set<Long> fired(String aCheck, IDataTable aTable) throws IOException
    {
        return fired(aCheck, Map.of(), aTable);
    }


    /**
     * An ungrouped key reading two columns, and an ungrouped key reading none (a {@code $}-binding
     * key) — both evaluate: row 1 (key 1) is dated after row 2 (key 2).
     */
    @Test
    void anUngroupedKeyOfManyColumnsOrOfNoneEvaluates() throws IOException
    {
        IDataTable t = MockTable.of().name("XX").colLong("SEQ", 1L, 2L).colLong("SEQ2", 0L, 0L)
                .col("DT", "2020-02-01", "2020-01-01").build();
        assertEquals(Set.of(1L), fired("not is_increasing_by_date(SEQ + SEQ2, date=DT)", t));
        assertEquals(Set.of(1L),
                fired("not is_increasing_by_date($n, date=DT)", Map.of("$n", "SEQ + SEQ2"), t));
    }


    /** The {@code date=} column found at index 0 of the table is a present column. */
    @Test
    void aDateColumnInTheFirstPositionIsPresent() throws IOException
    {
        IDataTable t = MockTable.of().name("XX").col("DT", "2020-02-01", "2020-01-01")
                .colLong("SEQ", 1L, 2L).build();
        assertEquals(Set.of(1L), fired("not is_increasing_by_date(SEQ, date=DT)", t));
    }


    private static EvaluationContext ctx(IDataTable aTable)
    {
        return EvaluationContext.builder().table(aTable).build();
    }


    /** A key that does not evaluate (no vector) flags no row — an empty set, never null. */
    @Test
    void aKeyWithoutAVectorFlagsNoRow()
    {
        IDataTable t = MockTable.of().name("XX").colLong("SEQ", 1L, 1L)
                .col("DT", "2020-02-01", "2020-01-01").build();
        BitSet out = DateOrderViolations.evaluate(ctx(t),
                spec("is_increasing_by_date(SEQ, date=DT)"), 2, () -> null, null);
        assertEquals(new BitSet(), out);
    }


    /**
     * Only the run's rows take part: a run of row 0 alone flags nothing, though row 1 of the table
     * (key 2, dated before row 0's key 1) would flag row 0 in a run of both.
     */
    @Test
    void onlyTheRunsRowsTakePart()
    {
        IDataTable t = MockTable.of().name("XX").colLong("SEQ", 1L, 2L)
                .col("DT", "2020-02-01", "2020-01-01").build();
        EvaluationContext ctx = ctx(t);
        DateOrderViolations.Spec spec = spec("is_increasing_by_date(SEQ, date=DT)");
        BitSet both = assertTimeoutPreemptively(BOUND,
                () -> DateOrderViolations.evaluate(
                        ctx, spec, 2, () -> ExprCompiler
                                .evaluateValueExpression(call("upper(SEQ)").args().get(0), ctx),
                        null));
        assertEquals(BitSet.valueOf(new long[]
        {
                1L
        }), both, "control: the run of both rows flags row 0");
        BitSet first = assertTimeoutPreemptively(BOUND,
                () -> DateOrderViolations.evaluate(
                        ctx, spec, 1, () -> ExprCompiler
                                .evaluateValueExpression(call("upper(SEQ)").args().get(0), ctx),
                        null));
        assertEquals(new BitSet(), first);
    }

    // ------------------------------------------------------------------ the kernel

    private static final String GROUPED = "not is_increasing_by_date(SEQ, date=DT,"
            + " group=[USUBJID])";

    /**
     * A one-row group after a group whose rows fired does not inherit their verdict: the kernel's
     * flags are cleared for every group.
     */
    @Test
    void aOneRowGroupAfterAFiringGroupDoesNotFire() throws IOException
    {
        IDataTable t = MockTable.of().name("XX").col("USUBJID", "S1", "S1", "S2")
                .colLong("SEQ", 1L, 1L, 5L).col("DT", "2020-01-01", "2020-02-01", "2020-01-01")
                .build();
        assertEquals(Set.of(1L, 2L), fired(GROUPED, t));
    }


    /**
     * Each group counts its own keys: two groups carrying the SAME key values, each strictly
     * increasing with its dates, flag nothing — numeric keys and text keys alike.
     */
    @Test
    void eachGroupCountsItsOwnKeys() throws IOException
    {
        IDataTable numeric = MockTable.of().name("XX").col("USUBJID", "S1", "S1", "S2", "S2")
                .colLong("SEQ", 1L, 2L, 1L, 2L)
                .col("DT", "2020-01-01", "2020-02-01", "2020-01-01", "2020-02-01").build();
        assertEquals(Set.of(), fired(GROUPED, numeric));
        IDataTable text = MockTable.of().name("XX").col("USUBJID", "S1", "S1", "S2", "S2")
                .col("SEQ", "A", "B", "A", "B")
                .col("DT", "2020-01-01", "2020-02-01", "2020-01-01", "2020-02-01").build();
        assertEquals(Set.of(), fired(GROUPED, text));
    }


    /**
     * A text group compares its keys as text: {@code "01"} and {@code "1"} are two keys there (they
     * are one only in a numeric group), so ordered {@code "01" < "1" < "A"} by increasing dates
     * nothing fires.
     */
    @Test
    void aTextGroupKeepsNumberSpellingsApart() throws IOException
    {
        IDataTable t = MockTable.of().name("XX").col("USUBJID", "S", "S", "S")
                .col("SEQ", "01", "1", "A").col("DT", "2020-01-01", "2020-02-01", "2020-03-01")
                .build();
        assertEquals(Set.of(), fired(GROUPED, t));
    }


    /**
     * A numeric key beyond the exactly representable range of a double is still ranked: the
     * negative one, dated first, is the smaller key, so nothing fires.
     */
    @Test
    void aKeyBeyondTheExactDoubleRangeIsRanked() throws IOException
    {
        IDataTable t = MockTable.of().name("XX").col("USUBJID", "S", "S")
                .colLong("SEQ", -9_007_199_254_740_993L, 5L).col("DT", "2020-01-01", "2020-02-01")
                .build();
        assertEquals(Set.of(), fired(GROUPED, t));
        IDataTable reversed = MockTable.of().name("XX").col("USUBJID", "S", "S")
                .colLong("SEQ", -9_007_199_254_740_993L, 5L).col("DT", "2020-02-01", "2020-01-01")
                .build();
        assertEquals(Set.of(1L), fired(GROUPED, reversed),
                "control: dated after the larger key, the smaller key fires");
    }
}
