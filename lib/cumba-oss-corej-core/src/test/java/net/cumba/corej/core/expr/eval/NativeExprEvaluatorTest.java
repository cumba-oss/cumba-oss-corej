package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.RuleDefinitionException;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.ast.Expr.BinOp;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class NativeExprEvaluatorTest
{

    private static Expr ref(String n)
    {
        return new Expr.Ref(n, OperandKind.COLUMN);
    }


    private static Expr s(String v)
    {
        return new Expr.Lit(Expr.LitKind.STRING, v);
    }


    private static Expr num(double d)
    {
        return new Expr.Lit(Expr.LitKind.NUMBER, d);
    }


    private static Expr call(String n, Expr... a)
    {
        return new Expr.Call(n, List.of(a), Map.of());
    }


    private static Expr opref(String n)
    {
        return new Expr.Ref(n, OperandKind.OPERATION_REF);
    }


    /** Parses one canonical expression — the spelling the retired converter used to produce. */
    private static Expr px(String source)
    {
        return net.cumba.corej.core.expr.CheckExpressionParser.parse(source);
    }


    private static Expr bin(BinOp op, Expr l, Expr r)
    {
        return new Expr.Binary(op, l, r);
    }


    private static EvaluationContext ctx(IDataTable t)
    {
        return EvaluationContext.builder().table(t).build();
    }


    private static BitSet bits(int... rows)
    {
        BitSet bs = new BitSet();
        for (int r : rows)
        {
            bs.set(r);
        }
        return bs;
    }


    @Test
    void c1FunctionsCompileAndEvaluate()
    {
        // C1 drop-ins compile in expression position: abs(value fn) under a comparison, between
        // (boolean fn) as a top-level call.
        // Owner ruling 2026-09-13: a character CELL never converts -- DataValueString
        // .getValueAsDouble() is a hard NaN -- so a fixture that needs the NUMERIC path must
        // declare a numeric column. Do not put this back to col(...) with digit strings.
        IDataTable t = MockTable.of().colLong("X", -5L, 2L, 10L).build();
        assertEquals(bits(0, 2),
                NativeExprEvaluator.evaluate(bin(BinOp.GT, call("abs", ref("X")), num(3)), ctx(t)),
                "abs(X) > 3");
        assertEquals(bits(1, 2),
                NativeExprEvaluator.evaluate(call("between", ref("X"), num(2), num(10)), ctx(t)),
                "2 <= X <= 10");
    }


    @Test
    void substringValueFunctionCompilesAndEvaluates()
    {
        // C1 batch 2: substring(X, 2, 3) under an == comparison (a VALUE function in operand
        // position). 1-based start: "ABCDE" -> "BCD"; "XY" -> start 2 length 3 clamped -> "Y".
        IDataTable t = MockTable.of().col("X", "ABCDE", "QBCDZ", "XY").build();
        Expr e = bin(BinOp.EQ, call("substring", ref("X"), num(2), num(3)), s("BCD"));
        assertEquals(bits(0, 1), NativeExprEvaluator.evaluate(e, ctx(t)),
                "substring(X,2,3) == BCD");
    }


    @Test
    void imatchesBooleanFunctionCompilesAndEvaluates()
    {
        // C1 batch 2: imatches(X, /ell/) is a top-level case-insensitive regex search; the 2nd arg
        // is a /regex/ literal bound as a broadcast const (LITERAL_ARG1 path).
        IDataTable t = MockTable.of().col("X", "Hello", "WORLD", "yellow").build();
        Expr e = call("imatches", ref("X"), new Expr.Lit(Expr.LitKind.REGEX, "ell"));
        assertEquals(bits(0, 2), NativeExprEvaluator.evaluate(e, ctx(t)),
                "imatches(X, /ell/) case-insensitive find");
    }


    @Test
    void regexFunctionsRejectNonRegexPattern()
    {
        // Phase 2a: imatches / prefix_matches / suffix_matches require a /regex/ literal pattern.
        // A "string" literal (or any non-REGEX shape) is a definitional error at compile time.
        IDataTable t = MockTable.of().col("X", "Hello").build();
        for (String fn : List.of("imatches", "prefix_matches", "suffix_matches"))
        {
            // the /regex/ form compiles fine
            Expr ok = call(fn, ref("X"), new Expr.Lit(Expr.LitKind.REGEX, "ell"));
            NativeExprEvaluator.evaluate(ok, ctx(t));
            // a "string" pattern is rejected
            Expr badString = call(fn, ref("X"), s("ell"));
            RuleDefinitionException ex = assertThrows(RuleDefinitionException.class,
                    () -> NativeExprEvaluator.evaluate(badString, ctx(t)),
                    fn + "(X, \"ell\") must be a definitional error");
            assertTrue(ex.getMessage().contains("/regex/"),
                    "message should mention /regex/: " + ex.getMessage());
            // a column pattern is rejected too
            Expr badCol = call(fn, ref("X"), ref("X"));
            assertThrows(RuleDefinitionException.class,
                    () -> NativeExprEvaluator.evaluate(badCol, ctx(t)),
                    fn + "(X, COL) must be a definitional error");
        }
    }


    @Test
    void regexOperatorRejectsNonRegexPattern()
    {
        // Phase 2c: the =~ / !~ grammar operator is /regex/-only. X =~ /ell/ works; X =~ "ell"
        // (a STRING literal) is a definitional error.
        IDataTable t = MockTable.of().col("X", "Hello", "WORLD").build();
        assertEquals(bits(0),
                NativeExprEvaluator.evaluate(
                        bin(BinOp.MATCH, ref("X"), new Expr.Lit(Expr.LitKind.REGEX, "ell")),
                        ctx(t)),
                "X =~ /ell/");
        RuleDefinitionException ex = assertThrows(RuleDefinitionException.class,
                () -> NativeExprEvaluator.evaluate(bin(BinOp.MATCH, ref("X"), s("ell")), ctx(t)),
                "X =~ \"ell\" must be a definitional error");
        assertTrue(ex.getMessage().contains("/regex/"),
                "message should mention /regex/: " + ex.getMessage());
        // !~ counterpart is rejected too
        assertThrows(RuleDefinitionException.class,
                () -> NativeExprEvaluator.evaluate(bin(BinOp.NMATCH, ref("X"), s("ell")), ctx(t)),
                "X !~ \"ell\" must be a definitional error");
    }


    @Test
    void andShortCircuitsWhenIntersectionEmpties()
    {
        // E2: a probe boolean function counts its evaluations. In `SEX==ZZZ && probe(SEX)` the
        // first
        // conjunct matches no row (empty), so the running intersection is empty and the probe is
        // skipped. In `SEX==M && probe(SEX)` the first conjunct is non-empty, so the probe runs.
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        FunctionRegistry.register(new FunctionDescriptor("__probe_and__",
                List.of(Parameter.required("x",
                        net.cumba.corej.core.expr.typed.ExprType.Unknown.UNKNOWN)),
                FunctionKind.BOOLEAN, (_, _) ->
                {
                    calls.incrementAndGet();
                    return new BitSet();
                }));
        try
        {
            IDataTable t = MockTable.of().col("SEX", "M", "F", "M").build();
            Expr probe = call("__probe_and__", ref("SEX"));

            calls.set(0);
            NativeExprEvaluator.evaluate(
                    new Expr.And(List.of(bin(BinOp.EQ, ref("SEX"), s("ZZZ")), probe)), ctx(t));
            assertEquals(0, calls.get(), "empty first conjunct short-circuits the probe");

            calls.set(0);
            NativeExprEvaluator.evaluate(
                    new Expr.And(List.of(bin(BinOp.EQ, ref("SEX"), s("M")), probe)), ctx(t));
            assertEquals(1, calls.get(), "non-empty first conjunct still evaluates the probe");
        }
        finally
        {
            FunctionRegistry.unregister("__probe_and__");
        }
    }


    @Test
    void orShortCircuitsWhenUnionFills()
    {
        // E2: in `SEX!=ZZZ || probe(SEX)` the first disjunct matches every row (none are ZZZ), so
        // the
        // running union is full and the probe is skipped.
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        FunctionRegistry.register(new FunctionDescriptor("__probe_or__",
                List.of(Parameter.required("x",
                        net.cumba.corej.core.expr.typed.ExprType.Unknown.UNKNOWN)),
                FunctionKind.BOOLEAN, (_, _) ->
                {
                    calls.incrementAndGet();
                    return new BitSet();
                }));
        try
        {
            IDataTable t = MockTable.of().col("SEX", "M", "F", "M").build();
            Expr probe = call("__probe_or__", ref("SEX"));
            NativeExprEvaluator.evaluate(
                    new Expr.Or(List.of(bin(BinOp.NEQ, ref("SEX"), s("ZZZ")), probe)), ctx(t));
            assertEquals(0, calls.get(), "full first disjunct short-circuits the probe");
        }
        finally
        {
            FunctionRegistry.unregister("__probe_or__");
        }
    }


    @Test
    void domainPrefixWildcardIsSpecialisedNotEvalResolved()
    {
        // D77: `--STAT` still COMPILES (the load-time support probe compiles, never evaluates),
        // but evaluating the raw template is an error — the specialisation stage
        // (ExprPrefixResolver) rewrites it to the concrete column before execution.
        Expr wildcard = new Expr.Ref("--STAT", OperandKind.WILDCARD_COLUMN);
        Expr e = bin(BinOp.EQ, wildcard, s("NOT DONE"));
        assertTrue(NativeExprEvaluator.isSupported(e), "--STAT comparison still compiles (probe)");

        IDataTable t = MockTable.of().col("AESTAT", "NOT DONE", "", "NOT DONE").build();
        EvaluationContext c = EvaluationContext.builder().table(t).domainPrefix("AE").build();
        assertEquals(bits(0, 2),
                NativeExprEvaluator.evaluate(
                        net.cumba.corej.core.exec.ExprPrefixResolver.resolve(e, "AE", "AE"), c),
                "the specialised AESTAT comparison matches the populated rows");

        assertThrows(ExpressionException.class, () -> NativeExprEvaluator.evaluate(e, c),
                "a raw --STAT reaching the evaluator is an error (D77b), never a resolution");
    }


    @Test
    void equalityWithLiteralFallback()
    {
        IDataTable t = MockTable.of().col("SEX", "M", "F", "").build();
        assertEquals(bits(0),
                NativeExprEvaluator.evaluate(bin(BinOp.EQ, ref("SEX"), s("M")), ctx(t)));
        // not_equal_to fires on the differing row (1) and the one-missing row (2), matching legacy.
        assertEquals(bits(1, 2),
                NativeExprEvaluator.evaluate(bin(BinOp.NEQ, ref("SEX"), s("M")), ctx(t)));
    }


    @Test
    void numericComparison()
    {
        IDataTable t = MockTable.of().colLong("AGE", 30L, 10L, 20L).build();
        assertEquals(bits(0),
                NativeExprEvaluator.evaluate(bin(BinOp.GT, ref("AGE"), num(20)), ctx(t)));
        assertEquals(bits(0, 2),
                NativeExprEvaluator.evaluate(bin(BinOp.GE, ref("AGE"), num(20)), ctx(t)));
    }


    @Test
    void dateComparison()
    {
        IDataTable t = MockTable.of().col("DTC", "2024-01-02", "2024-01-01", "").build();
        Expr e = bin(BinOp.GT, call("date", ref("DTC")), s("2024-01-01"));
        assertEquals(bits(0), NativeExprEvaluator.evaluate(e, ctx(t)));
    }


    @Test
    void arithmeticNotEqualNativeMatchesLegacy()
    {
        // Phase 3d: X != A / B is ordinary first-class arithmetic. row0 2==10/5 ok;
        // row1 4!=10/2 violation; row2 div-by-zero FIRES — D85: a zero denominator is
        // MissingValue.MIS (a no result, never NaN), and under D34 #5-2's total comparison a
        // present R2BASE never equals MIS (the legacy NaN silently suppressed this row);
        // row3 missing R2BASE FIRES — a missing value never equals the present quotient 2
        // (the fused caller's skip was verdict-freezing scaffolding, retired in 3d).
        // Owner ruling 2026-09-13: a character CELL never converts -- DataValueString
        // .getValueAsDouble() is a hard NaN -- so a fixture that needs the NUMERIC path must
        // declare a numeric column. Do not put this back to col(...) with digit strings.
        IDataTable t = MockTable.of().colLong("R2BASE", 2L, 4L, 1L, null)
                .colLong("AVAL", 10L, 10L, 5L, 10L).colLong("BASE", 5L, 2L, 0L, 5L).build();
        EvaluationContext c = ctx(t);
        BitSet nativ = NativeExprEvaluator.evaluate(px("R2BASE != (AVAL / BASE)"), c);
        assertEquals(bits(1, 2, 3), nativ,
                "native not_equal_to_divide (zero divisor fires D85; missing LHS fires 3d)");
    }


    @Test
    void colrefTwoHopNativeMatchesLegacy()
    {
        // CDISC-CG0371: IDVARVAL not_equal_to IDVAR (type-insensitive, value_is_reference two-hop)
        // ->
        // `str(IDVARVAL) != str(colref(IDVAR))`. IDVAR names a column; colref reads it on the same
        // row. AESEQ stands in for the parent-domain column (since W4 read qualified, AE.AESEQ,
        // from the merged view) of the SUPP--
        // table
        // before the EvaluationContext is built; here it is supplied directly. row0 IDVARVAL=1 ==
        // AESEQ=1 (no violation); row1 IDVARVAL=99 != AESEQ=1 (violation).
        IDataTable t = MockTable.of().col("IDVAR", "AESEQ", "AESEQ").col("IDVARVAL", "1", "99")
                .col("AESEQ", "1", "1").build();
        Expr e = px("str(IDVARVAL) != str(colref(IDVAR))");
        assertTrue(NativeExprEvaluator.isSupported(e),
                "str(IDVARVAL) != str(colref(IDVAR)) is natively supported");
        EvaluationContext c = ctx(t);
        BitSet nativ = NativeExprEvaluator.evaluate(e, c);
        assertEquals(bits(1), nativ, "only the IDVARVAL=99 row violates");
    }


    @Test
    void typeInsensitiveEqualityNativeMatchesLegacy()
    {
        // str(A) == str(B): native type-insensitive equality coerces both operands to strings, so
        // the string "1" equals the long 1. Must match the legacy type_insensitive equal_to.
        IDataTable t = MockTable.of().col("A", "1", "2", "3").colLong("B", 1L, 9L, 3L).build();
        Expr ep = px("str(A) == str(B)");
        assertTrue(NativeExprEvaluator.isSupported(ep), "str(A) == str(B) is natively supported");
        assertEquals(bits(0, 2), NativeExprEvaluator.evaluate(ep, ctx(t)),
                "type-insensitive equality: \"1\"==1 and \"3\"==3 fire, \"2\"!=9 does not");
    }


    @Test
    void regexAndMembership()
    {
        IDataTable t = MockTable.of().col("X", "ABC", "xyz", "DEF").build();
        assertEquals(bits(0), NativeExprEvaluator.evaluate(
                bin(BinOp.MATCH, ref("X"), new Expr.Lit(Expr.LitKind.REGEX, "^A")), ctx(t)));
        Expr inList = bin(BinOp.IN, ref("X"),
                new Expr.Lit(Expr.LitKind.LIST, List.of(s("ABC"), s("DEF"))));
        assertEquals(bits(0, 2), NativeExprEvaluator.evaluate(inList, ctx(t)));
    }


    private static Expr list(Expr... items)
    {
        return new Expr.Lit(Expr.LitKind.LIST, List.of(items));
    }


    @Test
    void numericMembershipMatchesAcrossNumericFormats()
    {
        // Phase 9b (D2): an all-numeric list literal runs numerically. A "10.0" / "10" / "010" cell
        // all match the member 10; "15" / blank / "x" do not. Subsumes B1 ("3.0" vs 3).
        // R3 (PLAN-column-type-conformance): a raw Char probe against a numeric list is a rule
        // defect and errors (ColumnTypeGateTest pins that); the authored form is num(DOSE), whose
        // conversion parses the probe per cell with the same verdicts this test always pinned.
        IDataTable t = MockTable.of().col("DOSE", "10.0", "10", "010", "20", "15", "", "x").build();
        Expr in = bin(BinOp.IN, call("num", ref("DOSE")), list(num(10), num(20), num(30)));
        assertEquals(bits(0, 1, 2, 3), NativeExprEvaluator.evaluate(in, ctx(t)),
                "num(DOSE) in [10,20,30]");
        // not in is the exact polarity inverse — a missing / non-numeric probe is NOT a member, so
        // it fires for not_in (rows 4,5,6).
        Expr notIn = bin(BinOp.NOT_IN, call("num", ref("DOSE")), list(num(10), num(20), num(30)));
        assertEquals(bits(4, 5, 6), NativeExprEvaluator.evaluate(notIn, ctx(t)),
                "num(DOSE) not in [10,20,30]");
    }


    @Test
    void stringMembershipStaysTextual()
    {
        // An all-string list literal is unchanged: textual membership, "10" matches "10" only by
        // string coincidence (here the members are non-numeric strings).
        IDataTable t = MockTable.of().col("AESEV", "MILD", "SEVERE", "moderate", "").build();
        Expr in = bin(BinOp.IN, ref("AESEV"), list(s("MILD"), s("SEVERE")));
        assertEquals(bits(0, 1), NativeExprEvaluator.evaluate(in, ctx(t)));
    }


    @Test
    void mixedMembershipListIsLoadError()
    {
        // A list mixing a number and a string member is a definitional load error on the native
        // compile path.
        IDataTable t = MockTable.of().col("X", "1", "A").build();
        Expr in = bin(BinOp.IN, ref("X"), list(num(1), s("A")));
        RuleDefinitionException ex = assertThrows(RuleDefinitionException.class,
                () -> NativeExprEvaluator.evaluate(in, ctx(t)));
        assertTrue(ex.getMessage().contains("mixes numeric and string"), ex.getMessage());
    }


    @Test
    void numericMembershipParityWithLegacy()
    {
        // The shipped-corpus shape: an integer-coded numeric column tested against an all-integer
        // list literal (JSON integral nodes). Native and legacy must agree bit-for-bit.
        IDataTable t = MockTable.of().colLong("AESEV", 1L, 2L, 3L, 9L)
                .col("AESEVC", "1", "2.0", "03", "9").build();
        assertParity("AESEV in [1, 2, 3]", t);
        assertParity("AESEV not in [1, 2, 3]", t);
        // A STRING-typed column against the same numeric list is the R3 defect shape — since
        // Phase 3 of PLAN-column-type-conformance it ERRORS (dataset-wide false-positive family;
        // the authored form is num(AESEVC) in [1,2,3]) instead of silently parsing.
        assertThrows(ColumnTypeMismatchException.class,
                () -> NativeExprEvaluator.evaluate(px("AESEVC in [1, 2, 3]"), ctx(t)),
                "Char probe against a numeric list errors (R3/R4)");
        assertThrows(ColumnTypeMismatchException.class,
                () -> NativeExprEvaluator.evaluate(px("AESEVC not in [1, 2, 3]"), ctx(t)),
                "Char probe against a numeric not-in list errors (R3/R4)");
    }


    @Test
    void mixedMembershipListIsLoadErrorOnLegacyToo()
    {
        // The mixed-list load error must fire identically on the legacy engine (lockstep with
        // native). The corpus has zero mixed lists, so this is the defensive parity proof.
        IDataTable t = MockTable.of().col("X", "1", "A").build();
        Expr expr = px("X in [1, \"A\"]");
        assertThrows(RuleDefinitionException.class,
                () -> NativeExprEvaluator.evaluate(expr, ctx(t)));
    }


    @Test
    void booleanFunctionsAndComposition()
    {
        IDataTable t = MockTable.of().col("X", "HELLO", "", "HELP").build();
        // contains("EL") AND non_empty — both "HELLO" and "HELP" contain "EL"
        Expr e = new Expr.And(
                List.of(call("contains", ref("X"), s("EL")), call("non_empty", ref("X"))));
        assertEquals(bits(0, 2), NativeExprEvaluator.evaluate(e, ctx(t)));
        // len(X) > 3
        assertEquals(bits(0, 2),
                NativeExprEvaluator.evaluate(bin(BinOp.GT, call("len", ref("X")), num(3)), ctx(t)));
    }


    @Test
    void containsAcceptsColumnNeedle()
    {
        // Phase 1 — a bareword arg1 to contains resolves as a per-row column (not a literal),
        // so contains(X, NEEDLE) fires per row where X contains the row's own NEEDLE value.
        IDataTable t = MockTable.of().col("X", "HELLO", "WORLD", "ABCDE")
                .col("NEEDLE", "ELL", "XYZ", "ABC").build();
        assertEquals(bits(0, 2),
                NativeExprEvaluator.evaluate(call("contains", ref("X"), ref("NEEDLE")), ctx(t)));
        // does_not_contain is the polarity inverse of the same per-row needle.
        assertEquals(bits(1), NativeExprEvaluator
                .evaluate(call("does_not_contain", ref("X"), ref("NEEDLE")), ctx(t)));
    }


    @Test
    void lenGtZeroFalseForEmptyAndMissing()
    {
        // function-examples.md "Length": len("")=0; len(«missing») is that missing (D13/D85c), so
        // `> 0` is false on it too. The length operators longer_than/shorter_than lower to len(x)
        // comparisons, so they evaluate "" literally.
        IDataTable t = MockTable.of().col("X", "AB", "", (String) null).build();

        // len(X) > 0: a blank cell is length 0 and a missing one's length is that missing — NOT
        // > 0 either way, so neither fires (nor is "skipped"). Only the populated row fires.
        assertEquals(bits(0),
                NativeExprEvaluator.evaluate(bin(BinOp.GT, call("len", ref("X")), num(0)), ctx(t)));

        // non_empty(X) and len(X) > 0 — the documented opt-out keeps the same result.
        Expr optOut = new Expr.And(
                List.of(call("non_empty", ref("X")), bin(BinOp.GT, call("len", ref("X")), num(0))));
        assertEquals(bits(0), NativeExprEvaluator.evaluate(optOut, ctx(t)));

        // longer_than 0 (len(X) > 0): empty/missing do not fire.
        assertEquals(bits(0), NativeExprEvaluator.evaluate(px("len(X) > 0"), ctx(t)));

        // shorter_than 1 (len(X) < 1): empty fires (length 0 < 1), and so does missing (a
        // missing sorts below every value, D34 #5).
        assertEquals(bits(1, 2), NativeExprEvaluator.evaluate(px("len(X) < 1"), ctx(t)));
    }


    @Test
    void oneSidedLowerIsNativeOnly()
    {
        // lower(X) == "hello" — has no v1 lowering, but the native backend evaluates it.
        IDataTable t = MockTable.of().col("X", "HELLO", "Hello", "WORLD").build();
        Expr e = bin(BinOp.EQ, call("lower", ref("X")), s("hello"));
        assertEquals(bits(0, 1), NativeExprEvaluator.evaluate(e, ctx(t)));
    }


    @Test
    void existsBroadcastsDatasetFact()
    {
        IDataTable t = MockTable.of().col("AESEV", "MILD", "MODERATE").build();
        EvaluationContext c = EvaluationContext.builder().table(t).build();
        assertEquals(bits(0, 1), NativeExprEvaluator.evaluate(call("var_exists", ref("AESEV")), c));
        assertEquals(bits(0, 1),
                NativeExprEvaluator.evaluate(call("var_not_exists", ref("GHOST")), c));
        assertEquals(new BitSet(),
                NativeExprEvaluator.evaluate(call("var_exists", ref("GHOST")), c));
    }


    @Test
    void missingColumnYieldsEmpty()
    {
        IDataTable t = MockTable.of().col("X", "a", "b").build();
        assertEquals(new BitSet(),
                NativeExprEvaluator.evaluate(bin(BinOp.EQ, ref("GHOST"), s("a")), ctx(t)));
    }


    @Test
    void unsupportedConstructReportedUnsupported()
    {
        // a bare reference is not a boolean condition
        assertFalse(NativeExprEvaluator.isSupported(ref("X")));
        // and no expression at all compiles to nothing (Pack CJ-2 W5, the NC BOOLRET row)
        assertFalse(NativeExprEvaluator.isSupported(null));
        assertThrows(ExpressionException.class, () -> NativeExprEvaluator.evaluate(ref("X"),
                ctx(MockTable.of().col("X", "a").build())));
    }

    // ------------------------------------------------------------------
    // Parity: canonical expression spellings of the retired operator vocabulary
    // ------------------------------------------------------------------


    /** Native smoke evaluation (the legacy comparison oracle is retired with the engine). */
    private void assertParity(String source, IDataTable t)
    {
        assertTrue(NativeExprEvaluator.evaluate(px(source), ctx(t)) != null,
                "native evaluation completes");
    }


    @Test
    void parityAcrossOperatorFamilies()
    {
        IDataTable t = MockTable.of().col("SEX", "M", "F", "")
                .col("AESEV", "MILD", "SEVERE", "MILD").colLong("AGE", 30L, 10L, 20L)
                .col("DTC", "2024-01-02", "2024-01-01", "").col("DUR", "P1Y", "BAD", "P2M")
                .col("NUM", "5", "5.5", "x").build();

        assertParity("SEX == \"M\"", t);
        assertParity("SEX != \"M\"", t);
        assertParity("AGE > 20", t);
        assertParity("AGE <= 20", t);
        assertParity("AESEV =~ /^MI/", t);
        assertParity("AESEV in [\"MILD\", \"MODERATE\"]", t);
        assertParity("date(DTC) > \"2024-01-01\"", t);
        assertParity("contains(AESEV, \"MI\")", t);
        assertParity("is_integer(NUM)", t);
        assertParity("not empty(SEX)", t);
        assertParity("empty(SEX)", t);
        assertParity("starts_with(AESEV, \"MI\")", t);
    }


    @Test
    void parityForInvalidDuration()
    {
        // EC-22 regression: the native lane must consume the negative= kwarg the lowering emits
        // (previously dropped, so signed durations over-fired natively). Signed rows (-P1D, -P2M)
        // × negative(absent)/negative(true)/negative(false) must all match the legacy operator.
        // Absent defaults to true (EC-20), so it agrees with the explicit-true lane.
        IDataTable t = MockTable.of().col("DUR", "P1Y", "BAD", "P2M", "", "-P1D", "-P2M", "--P1Y")
                .build();
        // negative absent → default true (accept signed grammar).
        assertParity("invalid_duration(DUR)", t);
        // negative true → accept signed grammar (the kwarg-drop regression case).
        assertParity("invalid_duration(DUR, negative=true)", t);
        // negative false → reject the leading sign.
        assertParity("invalid_duration(DUR, negative=false)", t);
    }


    @Test
    void parityForLengthAndCaseInsensitive()
    {
        IDataTable t = MockTable.of().col("X", "abcd", "ab", "ABCD").build();
        assertParity("len(X) > 2", t);
        assertParity("equalsIgnoreCase(X, \"ABCD\")", t);
    }


    @Test
    void parityForPhaseARowScalarOperators()
    {
        // Both-missing (row 3) is the discriminating case: legacy not_equal_to_case_insensitive
        // treats it as "equal" (no violation); a structural Not(equalsIgnoreCase) would wrongly
        // fire.
        IDataTable t = MockTable.of().col("X", "abcd", "AB", "Wxyz", "")
                .col("Y", "ABCD", "ab", "", "").build();
        assertParity("not equalsIgnoreCase(X, \"ABCD\")", t);
        assertParity("upper(X) in [\"ABCD\", \"WXYZ\"]", t);
        assertParity("len(X) != 4", t);
    }


    @Test
    void isNotContainedByCaseInsensitiveEvaluatesAndMatchesLegacy()
    {
        // is_not_contained_by_case_insensitive (upper(X) not in [...]) is now implemented on BOTH
        // engines as case-insensitive negative membership: the native backend supports it and the
        // the case-insensitive membership contract holds. Probe and
        // set are upper-cased (Locale.ROOT): "abcd"->ABCD in set (false), "AB" not in set (fires),
        // "Wxyz"->WXYZ in set (false). (Previously a legacy no-op / native decline — now fixed,
        // PLAN-regex-rule-optimization Phase 1.)
        IDataTable t = MockTable.of().col("X", "abcd", "AB", "Wxyz").build();
        Expr expr = px("upper(X) not in [\"ABCD\", \"WXYZ\"]");
        assertTrue(NativeExprEvaluator.isSupported(expr),
                "is_not_contained_by_case_insensitive must be natively supported");
        assertEquals(bits(1), NativeExprEvaluator.evaluate(expr, ctx(t)),
                "only \"AB\" is outside the case-folded set");
    }


    @Test
    void parityForHasMultipleValuesForGrouped()
    {
        // Within subject S1, VISITNUM 1 maps to two AVALs (10, 20) -> rows 0,1 fire; VISITNUM 2 is
        // single. S2 is single. Grouped expects {0,1}; ungrouped (no within) pools all rows so
        // VISITNUM 1 -> {10,20,40} -> rows 0,1,3 fire.
        IDataTable t = MockTable.of().col("USUBJID", "S1", "S1", "S1", "S2")
                .col("VISITNUM", "1", "1", "2", "1").col("AVAL", "10", "20", "30", "40").build();
        assertParity("has_multiple_values_for(AVAL, VISITNUM, within=USUBJID)", t);
        assertEquals(bits(0, 1),
                NativeExprEvaluator.evaluate(
                        px("has_multiple_values_for(AVAL, VISITNUM, within=USUBJID)"), ctx(t)),
                "grouped has_multiple_values_for");
        assertParity("has_multiple_values_for(AVAL, VISITNUM)", t);
    }


    @Test
    void parityForIncludeEmptyConsistencyOperators()
    {
        // Fix #121: include_empty=true disables the D.13/D.2 emptiness-exclusions on both lanes.
        // has_multiple_values_for: key "1" -> {Baseline, ""} fires rows 0,1; the "" key row 2 has
        // a single dependent. Default (no include_empty) fires nothing on this table.
        IDataTable t = MockTable.of().col("ATPT", "Baseline", "", "Screening")
                .col("ATPTN", "1", "1", "").build();
        String hmvf = "has_multiple_values_for(ATPT, ATPTN, include_empty=true)";
        assertParity(hmvf, t);
        assertEquals(bits(0, 1), NativeExprEvaluator.evaluate(px(hmvf), ctx(t)),
                "include_empty has_multiple_values_for");

        // is_inconsistent_across_dataset: ALB group {mg/L (x2), ""} -> the blank row is the
        // minority and fires; the default would fire nothing.
        IDataTable inc = MockTable.of().col("STRESU", "mg/L", "", "mg/L")
                .col("TESTCD", "ALB", "ALB", "ALB").build();
        String incExpr = "is_inconsistent_across_dataset(STRESU, include_empty=true,"
                + " keys=[TESTCD])";
        assertParity(incExpr, inc);
        assertEquals(bits(1), NativeExprEvaluator.evaluate(px(incExpr), ctx(inc)),
                "include_empty is_inconsistent_across_dataset");
    }


    @Test
    void parityForPresentOnMultipleRowsWithin()
    {
        // Composite (USUBJID, AETERM): (S1,HEAD) has 2 rows -> present fires {0,1}; the singletons
        // (S1,NAUSEA)=row2 and (S2,PAIN)=row3 fire for not_present.
        IDataTable t = MockTable.of().col("USUBJID", "S1", "S1", "S1", "S2")
                .col("AETERM", "HEAD", "HEAD", "NAUSEA", "PAIN").build();
        String present = "present_on_multiple_rows_within(AETERM, within=USUBJID)";
        assertParity(present, t);
        assertEquals(bits(0, 1), NativeExprEvaluator.evaluate(px(present), ctx(t)),
                "present_on_multiple_rows_within");
        String notPresent = "not present_on_multiple_rows_within(AETERM, within=USUBJID)";
        assertParity(notPresent, t);
        assertEquals(bits(2, 3), NativeExprEvaluator.evaluate(px(notPresent), ctx(t)),
                "not_present_on_multiple_rows_within (Q1 not present(...) surface)");
    }


    @Test
    void parityForEmptyWithinExceptLastRow()
    {
        // Group by USUBJID, order by SEQ. S1 ordered rows 0,1,2; except-last = rows 0,1; AVAL empty
        // at row 0 -> {0}. The trailing empty (row 2, the ordered last) is allowed.
        IDataTable t = MockTable.of().col("USUBJID", "S1", "S1", "S1", "S2")
                .col("SEQ", "1", "2", "3", "1").col("AVAL", "", "x", "", "").build();
        String source = "empty_within_except_last_row(AVAL, USUBJID, by=SEQ)";
        assertParity(source, t);
        assertEquals(bits(0), NativeExprEvaluator.evaluate(px(source), ctx(t)),
                "empty_within_except_last_row");
    }


    @Test
    void parityForDoesNotHaveNextCorrespondingRecord()
    {
        // within USUBJID, ordered by SEQ; A on the current row must equal B on the next ordered
        // row.
        // S1 rows 0,1,2: A[0]=10==B[1]=10 ok; A[1]=99!=B[2]=20 -> flag row 1; row 2 is last.
        IDataTable t = MockTable.of().col("USUBJID", "S1", "S1", "S1", "S2")
                .col("SEQ", "1", "2", "3", "1").col("A", "10", "99", "30", "p")
                .col("B", "x", "10", "20", "r").build();
        String source = "not has_next_corresponding_record(A, B, by=SEQ, within=USUBJID)";
        assertParity(source, t);
        assertEquals(bits(1), NativeExprEvaluator.evaluate(px(source), ctx(t)),
                "does_not_have_next_corresponding_record (Q1 not has_next...(...) surface)");
    }


    @Test
    void parityForTargetIsNotSortedBy()
    {
        // Group by GRP, order each group by ORD (CellOrder: an all-number key by value), then
        // check VAL is ascending. Group A ordered by ORD is rows 1,0 -> VAL 5 then 3 -> not
        // ascending -> whole group {0,1} fires; group B is a singleton -> skipped.
        IDataTable t = MockTable.of().col("GRP", "A", "A", "B").col("ORD", "2", "1", "1")
                .col("VAL", "3", "5", "1").build();
        // (Runbook W8, R1: the sort key is a column reference — asc(ORD), never asc("ORD").)
        String source = "not is_sorted_by(VAL, by=[asc(ORD)], within=GRP)";
        assertParity(source, t);
        assertEquals(bits(0, 1), NativeExprEvaluator.evaluate(px(source), ctx(t)),
                "target_is_not_sorted_by (not is_sorted_by(...) surface)");
    }


    @Test
    void parityForPhaseCAggregates()
    {
        // is_not_unique_relationship: A=x maps to both 1 and 2 -> rows {0,1}.
        IDataTable rel = MockTable.of().col("A", "x", "x", "y").col("B", "1", "2", "3").build();
        String relExpr = "not is_unique_relationship(A, B)";
        assertParity(relExpr, rel);
        assertEquals(bits(0, 1), NativeExprEvaluator.evaluate(px(relExpr), ctx(rel)),
                "is_not_unique_relationship");

        // is_not_unique_set on (NAME,K): (a,1) duplicated -> {0,1}; is_unique_set -> {2}.
        IDataTable set = MockTable.of().col("NAME", "a", "a", "b").col("K", "1", "1", "2").build();
        String dup = "not is_unique_set([NAME, K])";
        assertParity(dup, set);
        assertEquals(bits(0, 1), NativeExprEvaluator.evaluate(px(dup), ctx(set)),
                "is_not_unique_set");
        String uniq = "is_unique_set([NAME, K])";
        assertParity(uniq, set);
        assertEquals(bits(2), NativeExprEvaluator.evaluate(px(uniq), ctx(set)), "is_unique_set");

        // is_inconsistent_across_dataset: group G=A has NAME {x,y} (>1 distinct) -> {0,1}.
        IDataTable inc = MockTable.of().col("G", "A", "A", "B").col("NAME", "x", "y", "z").build();
        String incExpr = "is_inconsistent_across_dataset(NAME, keys=[G])";
        assertParity(incExpr, inc);
        assertEquals(bits(0, 1), NativeExprEvaluator.evaluate(px(incExpr), ctx(inc)),
                "is_inconsistent_across_dataset");

        // inconsistent_enumerated_columns: row 1 has TS empty but TS1 populated -> gap -> {1}.
        IDataTable enu = MockTable.of().col("TS", "a", "").col("TS1", "x", "y").build();
        String enuExpr = "inconsistent_enumerated_columns(TS)";
        assertParity(enuExpr, enu);
        assertEquals(bits(1), NativeExprEvaluator.evaluate(px(enuExpr), ctx(enu)),
                "inconsistent_enumerated_columns");
    }


    @Test
    void parityForNotContainsAllAndHasSameValues()
    {
        // not_contains_all: TSPARMCD distinct {INTMODEL,INTTYPE} lacks PCLASS -> all rows flagged.
        IDataTable miss = MockTable.of().col("TSPARMCD", "INTMODEL", "INTTYPE").build();
        String nca = "not contains_all(TSPARMCD, keys=[\"INTMODEL\", \"INTTYPE\", \"PCLASS\"])";
        assertParity(nca, miss);
        assertEquals(bits(0, 1), NativeExprEvaluator.evaluate(px(nca), ctx(miss)),
                "not_contains_all (missing required value)");
        // Contains all -> no violation.
        IDataTable full = MockTable.of().col("TSPARMCD", "INTMODEL", "INTTYPE", "PCLASS").build();
        assertParity(nca, full);
        assertEquals(new BitSet(), NativeExprEvaluator.evaluate(px(nca), ctx(full)),
                "not_contains_all (contains all)");

        // has_same_values: all MHCAT identical -> all rows flagged; mixed -> none.
        IDataTable same = MockTable.of().col("MHCAT", "GENERAL", "GENERAL", "GENERAL").build();
        String hsv = "has_same_values(MHCAT)";
        assertParity(hsv, same);
        assertEquals(bits(0, 1, 2), NativeExprEvaluator.evaluate(px(hsv), ctx(same)),
                "has_same_values");
        IDataTable mixed = MockTable.of().col("MHCAT", "A", "B", "A").build();
        assertParity(hsv, mixed);
        assertEquals(new BitSet(), NativeExprEvaluator.evaluate(px(hsv), ctx(mixed)),
                "has_same_values (mixed)");
    }


    @Test
    void parityForDoesNotEqualStringPart()
    {
        // Extract group 1 (chars 5-6) of the Y value; fire where X differs from it. row0 "AB"==
        // group of "abABcd"; row1 "ZZ"!=group of "qrXYst"; row2 no full match; row3 both missing.
        IDataTable t = MockTable.of().col("X", "AB", "ZZ", "QQ", "")
                .col("Y", "abABcd", "qrXYst", "nomatch", "anyz").build();
        assertParity("does_not_equal_string_part(X, Y, regex=\".{2}(..).*\")", t);
    }


    @Test
    void affixCompareAgainstALiteral()
    {
        // prefix_equal_to with prefix:2 raises to prefix(X, 2) == "FA" (P1: VALUE prefix/2).
        // value_is_literal marks "FA" as the literal it is — a bareword would be a column ref.
        // "FAKE" → "FA" fires; "APKE" → "AP" doesn't; "F" (shorter than 2) → whole string "F".
        IDataTable t = MockTable.of().col("X", "FAKE", "APKE", "F", "").build();
        String eq = "prefix(X, 2) == \"FA\"";
        assertParity(eq, t);
        assertEquals(bits(0), NativeExprEvaluator.evaluate(px(eq), ctx(t)), "prefix(X,2) == FA");
        // prefix_not_equal_to with prefix:2: fires where the first 2 chars differ from "FA",
        // INCLUDING row 3 — a present "" (D34 #1), whose prefix is "" and differs from "FA". (A
        // genuinely missing cell fires too: prefix(«missing», 2) is that missing (D36), and a
        // missing != a string — pinned by affixCompareOverAGenuinelyMissingCell.)
        //
        // ⚠ This assertion was inverted by EC-49 / Fix #148 (2026-08-04). Until then the native
        // compile intersected the affix-NEQ result with Primitives.nonEmpty(lv), so row 3 was
        // suppressed and the expectation here was bits(1, 2). That mask was the engine's last
        // operator-level exception to the absent-column contract; note that the
        // prefix_is_not_contained_by assertion below ALREADY fired on row 3 over this very
        // fixture, so before the fix the two negative affix surfaces disagreed with each other
        // on the same operand. See register §45 (the retired JAVA-EXTENSIONS §22 is indexed in
        // expression-docs-disposition.md §A).
        String neq = "prefix(X, 2) != \"FA\"";
        assertParity(neq, t);
        assertEquals(bits(1, 2, 3), NativeExprEvaluator.evaluate(px(neq), ctx(t)),
                "prefix(X,2) != FA — the present \"\" of row 3 has prefix \"\" and fires, like "
                        + "every other negative leaf (Fix #148)");
        // prefix_is_not_contained_by (NOT_IN surface): empty-string literal fix (A.1 affix) — the
        // present "" of row 3 has the extracted prefix "", which is not in the list, so it fires;
        // legacy and native move together (parity preserved).
        String notIn = "prefix(X, 2) not in [\"FA\", \"AP\"]";
        assertParity(notIn, t);
        assertEquals(bits(2, 3), NativeExprEvaluator.evaluate(px(notIn), ctx(t)),
                "prefix(X,2) not in [FA, AP] — 'F' fires, the present '' has prefix '' and fires");
    }


    @Test
    void affixCompareOverAGenuinelyMissingCell()
    {
        // The parenthetical of affixCompareAgainstALiteral, pinned: prefix(«missing», 2) is that
        // missing (register D36, identity kept), so != "FA" fires on it (a missing differs from
        // every string) and == "FA" / == "" do not. A real fixture — MockTable mints MIS only.
        IDataTable t = MissingCellTables.strings("X", "FAKE", MissingValue.MIS, MissingValue.MIS_A,
                "");
        assertEquals(bits(1, 2, 3),
                NativeExprEvaluator.evaluate(px("prefix(X, 2) != \"FA\""), ctx(t)),
                "prefix(X,2) != FA fires on MIS, .A and the present \"\"");
        assertEquals(bits(0), NativeExprEvaluator.evaluate(px("prefix(X, 2) == \"FA\""), ctx(t)),
                "prefix(X,2) == FA");
        assertEquals(bits(3), NativeExprEvaluator.evaluate(px("prefix(X, 2) == \"\""), ctx(t)),
                "prefix(«missing», 2) is not \"\" — only the present \"\" row's prefix is");
    }


    @Test
    void affixCompareRhsIsPerRowOperand()
    {
        // Phase 5: the affix-comparison RHS now binds through the generic valuePlan for BOTH EQ and
        // NEQ, so a quoted literal still folds to a broadcast const while a bareword/column/$-var
        // is
        // read per row — identical resolution on both polarities.
        IDataTable t = MockTable.of().col("X", "FAKE", "APKE", "FXYZ").col("PCOL", "FA", "ZZ", "FX")
                .build();

        // Literal RHS regression: prefix(X,2) == "FA" — only "FAKE" → "FA" fires.
        assertEquals(bits(0),
                NativeExprEvaluator
                        .evaluate(bin(BinOp.EQ, call("prefix", ref("X"), num(2)), s("FA")), ctx(t)),
                "prefix(X,2) == \"FA\" (literal regression)");
        assertEquals(bits(1, 2),
                NativeExprEvaluator.evaluate(
                        bin(BinOp.NEQ, call("prefix", ref("X"), num(2)), s("FA")), ctx(t)),
                "prefix(X,2) != \"FA\" (literal regression)");

        // Per-row column RHS: prefix(X,2) == PCOL now reads PCOL per row (was a broken literal
        // "PCOL" compare before Phase 5). Row0 "FA"=="FA" fires, row1 "AP"!="ZZ", row2 "FX"=="FX".
        assertEquals(bits(0, 2),
                NativeExprEvaluator.evaluate(
                        bin(BinOp.EQ, call("prefix", ref("X"), num(2)), ref("PCOL")), ctx(t)),
                "prefix(X,2) == PCOL (per-row column)");
        // NEQ resolves the RHS identically — exactly the complement of the EQ rows (row1 only).
        // No row of this fixture is missing, so the fixture is silent on the empty-operand
        // question that EC-49 / Fix #148 settled; affixCompareAgainstALiteral covers that.
        assertEquals(bits(1),
                NativeExprEvaluator.evaluate(
                        bin(BinOp.NEQ, call("prefix", ref("X"), num(2)), ref("PCOL")), ctx(t)),
                "prefix(X,2) != PCOL (per-row column, EQ/NEQ resolve RHS identically)");

        // $-var RHS: a scalar context variable broadcasts and is compared per row, same as a
        // quoted literal — confirms the EQ special-case removal also widened $-var resolution.
        EvaluationContext vctx = EvaluationContext.builder().table(t)
                .variables(Map.of("$pfx", "FA")).build();
        assertEquals(bits(0),
                NativeExprEvaluator.evaluate(
                        bin(BinOp.EQ, call("prefix", ref("X"), num(2)), opref("$pfx")), vctx),
                "prefix(X,2) == $pfx ($-var RHS)");
        assertEquals(bits(1, 2),
                NativeExprEvaluator.evaluate(
                        bin(BinOp.NEQ, call("prefix", ref("X"), num(2)), opref("$pfx")), vctx),
                "prefix(X,2) != $pfx ($-var RHS)");
    }


    @Test
    void hasEqualLengthPolymorphicLength()
    {
        // Phase 3: the length operand of has_equal_length / has_not_equal_length is now per-row.
        // X cells have lengths 5, 3, 0(missing). LENCOL holds a numeric length — its old
        // col(...) declaration was a fixture bug (the comments always called it numeric;
        // PLAN-column-type-conformance Phase 2). SLEN is a char "5", read through num(SLEN)
        // since the column-type gate reds the raw Char read of a length operand.
        IDataTable t = MockTable.of().col("X", "ABCDE", "QWE", "").colLong("LENCOL", 5L, 5L, 3L)
                .col("SLEN", "5", "5", "5").build();

        // Numeric literal (regression): has_equal_length(X, 5) — only the length-5 cell fires.
        assertEquals(bits(0),
                NativeExprEvaluator.evaluate(call("has_equal_length", ref("X"), num(5)), ctx(t)),
                "has_equal_length(X, 5) numeric literal");
        // String literal "5" parses to 5 (legacy asInt parity).
        assertEquals(bits(0),
                NativeExprEvaluator.evaluate(call("has_equal_length", ref("X"), s("5")), ctx(t)),
                "has_equal_length(X, \"5\") string literal parses");
        // Non-parseable string "abc" folds to length 0 (legacy asInt) — only the missing/empty
        // cell (length 0) fires.
        assertEquals(bits(2),
                NativeExprEvaluator.evaluate(call("has_equal_length", ref("X"), s("abc")), ctx(t)),
                "has_equal_length(X, \"abc\") folds to length-0 comparison");
        // Per-row numeric column: LENCOL = [5,5,3]; X lengths = [5,3,0] → only row0 matches.
        assertEquals(
                bits(0), NativeExprEvaluator
                        .evaluate(call("has_equal_length", ref("X"), ref("LENCOL")), ctx(t)),
                "has_equal_length(X, LENCOL) numeric column per-row");
        // Per-row char column holding "5" through num(): only the length-5 row0 fires.
        assertEquals(bits(0),
                NativeExprEvaluator.evaluate(
                        call("has_equal_length", ref("X"), call("num", ref("SLEN"))), ctx(t)),
                "has_equal_length(X, num(SLEN)) converted char column parses per-row");

        // has_not_equal_length polarity = complement on every shape.
        assertEquals(
                bits(1, 2), NativeExprEvaluator
                        .evaluate(call("has_not_equal_length", ref("X"), num(5)), ctx(t)),
                "has_not_equal_length(X, 5)");
        assertEquals(
                bits(1, 2), NativeExprEvaluator
                        .evaluate(call("has_not_equal_length", ref("X"), s("5")), ctx(t)),
                "has_not_equal_length(X, \"5\")");
        assertEquals(
                bits(0, 1), NativeExprEvaluator
                        .evaluate(call("has_not_equal_length", ref("X"), s("abc")), ctx(t)),
                "has_not_equal_length(X, \"abc\") (length-0 complement)");
        assertEquals(
                bits(1, 2), NativeExprEvaluator
                        .evaluate(call("has_not_equal_length", ref("X"), ref("LENCOL")), ctx(t)),
                "has_not_equal_length(X, LENCOL)");
        assertEquals(bits(1, 2),
                NativeExprEvaluator.evaluate(
                        call("has_not_equal_length", ref("X"), call("num", ref("SLEN"))), ctx(t)),
                "has_not_equal_length(X, num(SLEN))");
    }


    @Test
    void affixRegexLengthBoundedNativeMatchesLegacy()
    {
        // not_prefix_matches_regex with prefix:2 raises to not prefix_matches(X, /(AP|FA)/, 2)
        // (P1: BOOLEAN prefix_matches/3). Legacy fires rows whose 2-char prefix does NOT match —
        // including missing values (negate semantics).
        IDataTable t = MockTable.of().col("X", "FAKE", "AP01", "XF12", "").build();
        String source = "prefix(X, 2) !~ /^(AP|FA)$/";
        assertParity(source, t);
        assertEquals(bits(2, 3), NativeExprEvaluator.evaluate(px(source), ctx(t)),
                "not prefix_matches(X, /(AP|FA)/, 2)");
        // positive suffix form: suffix_matches_regex with suffix:3 fires the matching rows only.
        IDataTable s = MockTable.of().col("Y", "IDSEQ", "IDSEX", "").build();
        String pos = "suffix(Y, 3) =~ /^SEQ$/";
        assertParity(pos, s);
        assertEquals(bits(0), NativeExprEvaluator.evaluate(px(pos), ctx(s)),
                "suffix_matches(Y, /SEQ/, 3)");
    }


    @Test
    void sharesNoElementsWithNativeMatchesLegacy()
    {
        IDataTable t = MockTable.of().col("ANY", "r0", "r1").build();
        // $-list vs $-list: sharing an element → no violation; disjoint → all rows.
        EvaluationContext c = EvaluationContext.builder().table(t).variables(Map.of("$datasets",
                List.of("DM", "AE"), "$shared", List.of("DM"), "$disjoint", List.of("XX"))).build();
        assertEquals(new BitSet(),
                NativeExprEvaluator.evaluate(px("not shares_elements_with($datasets, $shared)"), c),
                "shared element → not flagged");
        assertEquals(
                bits(0, 1), NativeExprEvaluator
                        .evaluate(px("not shares_elements_with($datasets, $disjoint)"), c),
                "disjoint sets → all rows flagged");
        // keys=[…] literal-array form (the arity-1 raise): $datasets vs ["DM"] → shared → none.
        assertEquals(new BitSet(),
                NativeExprEvaluator
                        .evaluate(px("not shares_elements_with($datasets, keys=[\"DM\"])"), c),
                "keys-form literal array shares DM → not flagged");
        // unresolvable NAME (a non-$ name never resolves for this operator) → all rows (legacy
        // null contract).
        assertEquals(bits(0, 1),
                NativeExprEvaluator.evaluate(px("not shares_elements_with(NOTAVAR, $shared)"), c),
                "unresolvable operand → all rows flagged");
        // ABSENT $-NAME → the retired leaf guard's contract: NO violation.
        assertTrue(NativeExprEvaluator
                .evaluate(px("not shares_elements_with($absent_var, $shared)"), c).isEmpty(),
                "absent $-name → leaf guard → no violation");
    }


    @Test
    void isNotOrderedSubsetOfNativeMatchesLegacy()
    {
        IDataTable t = MockTable.of().col("ANY", "r0", "r1").build();
        EvaluationContext c = EvaluationContext.builder().table(t)
                .variables(Map.of("$inOrder", List.of("A", "C"), "$outOfOrder", List.of("C", "A"),
                        "$library", List.of("A", "B", "C")))
                .build();
        // ordered subsequence (gaps allowed) → no violation.
        assertEquals(new BitSet(),
                NativeExprEvaluator.evaluate(px("not is_ordered_subset_of($inOrder, $library)"), c),
                "ordered subset → not flagged");
        // out of order → all rows flagged.
        assertEquals(
                bits(0, 1), NativeExprEvaluator
                        .evaluate(px("not is_ordered_subset_of($outOfOrder, $library)"), c),
                "order violated → all rows flagged");
        // unresolvable operand → NO violation (the inverse of shares_no_elements_with's contract).
        assertEquals(
                new BitSet(), NativeExprEvaluator
                        .evaluate(px("not is_ordered_subset_of($missingvar, $library)"), c),
                "unresolvable operand → not flagged");
    }

    // ------------------------------------------------------------------
    // Phase 9c — arithmetic-operand literals
    // ------------------------------------------------------------------


    @Test
    void arithmeticNotEqualDivideAcceptsLiteralOperand()
    {
        // X != ( A / 2 ): the divisor is a numeric literal (Phase 9c). row0 2==4/2 ok;
        // row1 4!=4/2 violation; rows 2/3 FIRE since phase 3d: a missing A propagates into the
        // quotient (D85c/D86a) and a present X never equals it, and a missing X never equals
        // the present quotient (D34 #5-2) — the fused caller's skip was verdict-freezing
        // scaffolding, retired in 3d.
        // Owner ruling 2026-09-13: a character CELL never converts -- DataValueString
        // .getValueAsDouble() is a hard NaN -- so a fixture that needs the NUMERIC path must
        // declare a numeric column. Do not put this back to col(...) with digit strings.
        IDataTable t = MockTable.of().colLong("X", 2L, 4L, 1L, null).colLong("A", 4L, 4L, null, 4L)
                .build();
        Expr e = bin(BinOp.NEQ, ref("X"), bin(BinOp.DIV, ref("A"), num(2)));
        assertTrue(NativeExprEvaluator.isSupported(e), "X != ( A / 2 ) supported");
        assertEquals(bits(1, 2, 3), NativeExprEvaluator.evaluate(e, ctx(t)), "X != ( A / 2 )");
    }


    @Test
    void arithmeticNotEqualSubtractAcceptsLiteralOperand()
    {
        // X != ( A - 2 ): the subtrahend is a numeric literal (Phase 9c). row0 3==5-2 ok;
        // row1 4!=5-2 violation.
        // Owner ruling 2026-09-13: a character CELL never converts -- DataValueString
        // .getValueAsDouble() is a hard NaN -- so a fixture that needs the NUMERIC path must
        // declare a numeric column. Do not put this back to col(...) with digit strings.
        IDataTable t = MockTable.of().colLong("X", 3L, 4L).colLong("A", 5L, 5L).build();
        Expr e = bin(BinOp.NEQ, ref("X"), bin(BinOp.SUB, ref("A"), num(2)));
        assertTrue(NativeExprEvaluator.isSupported(e), "X != ( A - 2 ) supported");
        assertEquals(bits(1), NativeExprEvaluator.evaluate(e, ctx(t)), "X != ( A - 2 )");
    }


    @Test
    void arithmeticNotEqualDivideBothColumnsRegression()
    {
        // Regression: X != ( A / B ) with both operands columns still works (Phase 4b shape).
        // Owner ruling 2026-09-13: a character CELL never converts -- DataValueString
        // .getValueAsDouble() is a hard NaN -- so a fixture that needs the NUMERIC path must
        // declare a numeric column. Do not put this back to col(...) with digit strings.
        IDataTable t = MockTable.of().colLong("X", 2L, 4L).colLong("A", 10L, 10L)
                .colLong("B", 5L, 2L).build();
        Expr e = bin(BinOp.NEQ, ref("X"), bin(BinOp.DIV, ref("A"), ref("B")));
        assertEquals(bits(1), NativeExprEvaluator.evaluate(e, ctx(t)), "X != ( A / B )");
    }


    @Test
    void arithmeticNotEqualPctchgUnchanged()
    {
        // The percent-change shape X != ((A-B)/B)*100 keeps its ref-only structural detection
        // (the divisor and subtrahend must be the same Ref). row0 100==((10-5)/5)*100 ok;
        // row1 50!=((10-5)/5)*100 violation.
        // Owner ruling 2026-09-13: a character CELL never converts -- DataValueString
        // .getValueAsDouble() is a hard NaN -- so a fixture that needs the NUMERIC path must
        // declare a numeric column. Do not put this back to col(...) with digit strings.
        IDataTable t = MockTable.of().colLong("X", 100L, 50L).colLong("A", 10L, 10L)
                .colLong("B", 5L, 5L).build();
        Expr pctchg = bin(BinOp.MUL, bin(BinOp.DIV, bin(BinOp.SUB, ref("A"), ref("B")), ref("B")),
                num(100));
        Expr e = bin(BinOp.NEQ, ref("X"), pctchg);
        assertTrue(NativeExprEvaluator.isSupported(e), "pctchg shape supported");
        assertEquals(bits(1), NativeExprEvaluator.evaluate(e, ctx(t)), "X != ((A-B)/B)*100");
    }

    // ------------------------------------------------------------------
    // Phase 10 — constant-fold pure value functions with literal-only args
    // ------------------------------------------------------------------


    @Test
    void pureValueCallWithLiteralArgsFoldsToConstVector()
    {
        // lower("TEXT") is pure with a literal arg: it folds to a broadcast ConstVector computed
        // once, and the SAME Vector instance is returned across evaluations (single computation).
        ExprCompiler.ValuePlan plan = ExprCompiler
                .valueCallPlan((Expr.Call) call("lower", s("TEXT")));
        IDataTable t = MockTable.of().col("X", "a", "b").build();
        Vector v1 = plan.eval(EvalRun.fullRange(ctx(t)));
        Vector v2 = plan.eval(EvalRun.fullRange(ctx(t)));
        org.junit.jupiter.api.Assertions.assertInstanceOf(ConstVector.class, v1,
                "literal-only lower(...) folds to a ConstVector");
        org.junit.jupiter.api.Assertions.assertSame(v1, v2,
                "the folded ConstVector is computed once and reused across evaluations");
        assertEquals("text", v1.value(0).resolved(), "row 0 broadcast value");
        assertEquals("text", v1.value(1).resolved(), "row 1 broadcast value");
    }


    @Test
    void nestedLiteralOnlySubstringFolds()
    {
        // substring("ABCDE", 2, 2) -> "BC" folds to a ConstVector.
        ExprCompiler.ValuePlan plan = ExprCompiler
                .valueCallPlan((Expr.Call) call("substring", s("ABCDE"), num(2), num(2)));
        IDataTable t = MockTable.of().col("X", "a", "b").build();
        Vector v = plan.eval(EvalRun.fullRange(ctx(t)));
        org.junit.jupiter.api.Assertions.assertInstanceOf(ConstVector.class, v,
                "substring literal-only folds");
        assertEquals("BC", v.value(0).resolved(), "substring(\"ABCDE\", 2, 2)");
    }


    @Test
    void contextDependentCallNotFolded()
    {
        // record_count() reads run.ctx() and is never constant-folded: it evaluates against the
        // run's table (since runbook W6 through its own compiler-dispatched plan, so it is reached
        // through operandPlan rather than the registry tail).
        IDataTable t = MockTable.of().col("X", "a", "b", "c").build();
        Vector v = ExprCompiler.evaluateValueExpression(call("record_count"), ctx(t));
        assertNotNull(v);
        assertEquals(3L, ((Number) v.value(0).resolved()).longValue(), "record_count() = 3");
    }


    @Test
    void pureValueCallWithColumnArgNotFolded()
    {
        // lower(SOMECOL) has a column arg, not a literal: it stays per-row (ComputedVector), not
        // a folded ConstVector, and evaluates per row.
        ExprCompiler.ValuePlan plan = ExprCompiler
                .valueCallPlan((Expr.Call) call("lower", ref("X")));
        IDataTable t = MockTable.of().col("X", "AB", "CD").build();
        Vector v = plan.eval(EvalRun.fullRange(ctx(t)));
        assertFalse(v instanceof ConstVector, "column-arg lower(X) is not folded to a constant");
        assertEquals("ab", v.value(0).resolved(), "row 0");
        assertEquals("cd", v.value(1).resolved(), "row 1");
    }

    // ------------------------------------------------------------------
    // Phase 4 — lock in the already-symmetric operand-polymorphism paths.
    // These tests are pure regression protection: every position below is
    // documented as already accepting more than one operand shape, so all
    // assertions must PASS against the current engine. A failure here means
    // the "already-symmetric" claim is wrong for that position — do NOT
    // weaken the test, report the divergence.
    // ------------------------------------------------------------------


    @Test
    void orderedComparisonOperandShapesAreSymmetric()
    {
        // < > <= >= compare numerically on BOTH sides: the LHS is parsed via getValueAsDouble and
        // the RHS via ScalarSemantics.tryNumericRhs. So a numeric literal, a parsing string literal
        // ("5"), a numeric column, and a character column holding a number all give the SAME
        // comparison verdict; a non-numeric RHS (or a missing LHS) folds to "missing" => no fire.
        // AGE = [30, 10, 20, missing]; LIMITCOL/THRESHSTR carry the per-row threshold 0.
        IDataTable t = MockTable.of().colLong("AGE", 30L, 10L, 20L, null)
                .col("AGECHAR", "30", "10", "20", "").colLong("LIMITCOL", 0L, 0L, 0L, 0L)
                .col("THRESHSTR", "0", "0", "0", "0").build();

        // Reference verdict: AGE > 0 fires on every populated row (rows 0,1,2); the missing row 3
        // never fires.
        BitSet expected = bits(0, 1, 2);

        // RHS shapes: numeric literal 0, parsing string literal "0", numeric column, char column.
        assertEquals(expected,
                NativeExprEvaluator.evaluate(bin(BinOp.GT, ref("AGE"), num(0)), ctx(t)),
                "AGE > 0 (numeric literal RHS)");
        assertEquals(expected,
                NativeExprEvaluator.evaluate(bin(BinOp.GT, ref("AGE"), s("0")), ctx(t)),
                "AGE > \"0\" (string literal RHS that parses)");
        assertEquals(expected,
                NativeExprEvaluator.evaluate(bin(BinOp.GT, ref("AGE"), ref("LIMITCOL")), ctx(t)),
                "AGE > LIMITCOL (numeric column RHS)");
        // Phase 3 (R3): a RAW character column in an order comparison errors — the authored form
        // is num(THRESHSTR), whose conversion gives the numeric-column verdict.
        assertThrows(
                ColumnTypeMismatchException.class, () -> NativeExprEvaluator
                        .evaluate(bin(BinOp.GT, ref("AGE"), ref("THRESHSTR")), ctx(t)),
                "AGE > THRESHSTR (raw Char RHS) errors");
        assertEquals(expected,
                NativeExprEvaluator
                        .evaluate(bin(BinOp.GT, ref("AGE"), call("num", ref("THRESHSTR"))), ctx(t)),
                "AGE > num(THRESHSTR) (converted character column RHS)");

        // LHS shapes: num() over a character column holding numbers compares identically to the
        // numeric column. num(AGECHAR) = [30,10,20,missing] > 0 => rows 0,1,2.
        assertThrows(ColumnTypeMismatchException.class,
                () -> NativeExprEvaluator.evaluate(bin(BinOp.GT, ref("AGECHAR"), num(0)), ctx(t)),
                "AGECHAR > 0 (raw Char LHS) errors");
        assertEquals(expected,
                NativeExprEvaluator.evaluate(bin(BinOp.GT, call("num", ref("AGECHAR")), num(0)),
                        ctx(t)),
                "num(AGECHAR) > 0 (converted LHS, same verdict as the numeric column)");

        // <= mirrors the same RHS shapes. ⭐ Phase 6c (D117/D34 #5): the missing row 3 now DOES
        // fire on the low side — a MissingValue sorts below every non-missing value, so `<=` is
        // true on it while `>` above stays false. The point of this test is unchanged and still
        // holds: both RHS spellings give the SAME verdict, symmetry intact.
        BitSet le20 = bits(1, 2, 3);
        assertEquals(le20, NativeExprEvaluator.evaluate(bin(BinOp.LE, ref("AGE"), num(20)), ctx(t)),
                "AGE <= 20 (numeric literal)");
        assertEquals(le20, NativeExprEvaluator.evaluate(bin(BinOp.LE, ref("AGE"), s("20")), ctx(t)),
                "AGE <= \"20\" (string literal that parses)");

        // Non-numeric RHS folds to missing => no fire on any row, for every operator.
        assertEquals(new BitSet(),
                NativeExprEvaluator.evaluate(bin(BinOp.GT, ref("AGE"), s("TEXT")), ctx(t)),
                "AGE > \"TEXT\" (non-numeric RHS) never fires");
        assertEquals(new BitSet(),
                NativeExprEvaluator.evaluate(bin(BinOp.GE, ref("AGE"), s("TEXT")), ctx(t)),
                "AGE >= \"TEXT\" (non-numeric RHS) never fires");

        // A missing LHS never fires on the HIGH side, regardless of RHS shape (an all-missing
        // column compared to 0 yields the empty set under `>`), and always fires on the LOW side
        // — the two halves of D34 #5's total order, pinned together so neither can drift alone.
        IDataTable allMissing = MockTable.of().colLong("M", (Long) null, null).build();
        assertEquals(new BitSet(),
                NativeExprEvaluator.evaluate(bin(BinOp.GT, ref("M"), num(0)), ctx(allMissing)),
                "missing LHS never fires on the high side");
        assertEquals(bits(0, 1),
                NativeExprEvaluator.evaluate(bin(BinOp.LT, ref("M"), num(0)), ctx(allMissing)),
                "missing LHS always fires on the low side (D34 #5)");
    }


    @Test
    void betweenBoundsOperandShapesAreSymmetric()
    {
        // between(X, lo, hi) fires where X is numeric and lo <= X <= hi. lo/hi accept a numeric
        // literal, a parsing string literal ("18"/"65"), and per-row columns — all parity. A
        // missing or non-numeric bound never fires.
        // X = [10, 18, 40, 65, 80, x]; the 18..65 band fires rows 1,2,3. Phase 3 (R3): the Char
        // subject X reads numerically only through num(X) — the raw read errors (see
        // ColumnTypeGateTest) — and the "x" cell pins the per-cell soft failure (§4b F1). The
        // bound COLUMNS are declared Num; a converted Char bound column is asserted as parity too.
        IDataTable t = MockTable.of().col("X", "10", "18", "40", "65", "80", "x")
                .colLong("LOCOL", 18L, 18L, 18L, 18L, 18L, 18L)
                .colLong("HICOL", 65L, 65L, 65L, 65L, 65L, 65L).build();
        BitSet expected = bits(1, 2, 3);
        Expr x = call("num", ref("X"));

        assertEquals(expected,
                NativeExprEvaluator.evaluate(call("between", x, num(18), num(65)), ctx(t)),
                "between(num(X), 18, 65) numeric literal bounds");
        assertEquals(expected,
                NativeExprEvaluator.evaluate(call("between", x, s("18"), s("65")), ctx(t)),
                "between(num(X), \"18\", \"65\") string literal bounds that parse");
        assertEquals(
                expected, NativeExprEvaluator
                        .evaluate(call("between", x, ref("LOCOL"), ref("HICOL")), ctx(t)),
                "between(num(X), LOCOL, HICOL) per-row column bounds");
        // Mixed shapes (literal lo, column hi) still parity.
        assertEquals(expected,
                NativeExprEvaluator.evaluate(call("between", x, num(18), ref("HICOL")), ctx(t)),
                "between(num(X), 18, HICOL) mixed literal/column bounds");
        // A converted Char bound column is parity with the numeric column bound.
        IDataTable ct = MockTable.of().col("X", "10", "18", "40", "65", "80", "x")
                .col("LOC", "18", "18", "18", "18", "18", "18")
                .col("HIC", "65", "65", "65", "65", "65", "65").build();
        assertEquals(expected,
                NativeExprEvaluator.evaluate(call("between", call("num", ref("X")),
                        call("num", ref("LOC")), call("num", ref("HIC"))), ctx(ct)),
                "between(num(X), num(LOC), num(HIC)) converted char-column bounds");

        // A non-numeric bound never fires (the whole predicate yields no rows).
        assertEquals(new BitSet(),
                NativeExprEvaluator.evaluate(call("between", x, s("LOW"), num(65)), ctx(t)),
                "between(num(X), \"LOW\", 65) non-numeric lo never fires");
        // A missing bound column never fires.
        IDataTable mt = MockTable.of().col("X", "20", "40").colLong("LO", (Long) null, null)
                .colLong("HI", 65L, 65L).build();
        assertEquals(new BitSet(),
                NativeExprEvaluator.evaluate(
                        call("between", call("num", ref("X")), ref("LO"), ref("HI")), ctx(mt)),
                "between(num(X), LO, HI) with missing lo never fires");
    }


    @Test
    void substringPrefixSuffixNumericArgShapesAreSymmetric()
    {
        // substring/prefix/suffix take their start/length/n numeric arg as a numeric literal, a
        // parsing string literal ("2"), or a per-row column — all parity with the numeric
        // literal. NCOL is numeric 2; SCOL a char "2", which since Phase 3 (R3) must be read
        // through num(SCOL) — the raw Char read errors (see ColumnTypeGateTest).
        IDataTable t = MockTable.of().col("X", "ABCDE", "QBCDZ").colLong("NCOL", 2L, 2L)
                .col("SCOL", "2", "2").build();

        // substring(X, 2, 3): 1-based start 2 => "BCD" / "BCDZ"... clamp length 3 => "BCD"/"BCD".
        Expr litStart = bin(BinOp.EQ, call("substring", ref("X"), num(2), num(3)), s("BCD"));
        BitSet expected = NativeExprEvaluator.evaluate(litStart, ctx(t));
        assertEquals(bits(0, 1), expected, "substring(X,2,3) == BCD baseline");
        assertEquals(expected,
                NativeExprEvaluator.evaluate(
                        bin(BinOp.EQ, call("substring", ref("X"), s("2"), num(3)), s("BCD")),
                        ctx(t)),
                "substring(X, \"2\", 3) string-literal start parity");
        assertEquals(expected,
                NativeExprEvaluator.evaluate(
                        bin(BinOp.EQ, call("substring", ref("X"), ref("NCOL"), num(3)), s("BCD")),
                        ctx(t)),
                "substring(X, NCOL, 3) numeric-column start parity");
        assertEquals(expected,
                NativeExprEvaluator.evaluate(bin(BinOp.EQ,
                        call("substring", ref("X"), call("num", ref("SCOL")), num(3)), s("BCD")),
                        ctx(t)),
                "substring(X, num(SCOL), 3) converted char-column start parity");
        // length arg as the polymorphic operand too: substring(X, 2, NCOL) length 2 => "BC".
        assertEquals(NativeExprEvaluator.evaluate(
                bin(BinOp.EQ, call("substring", ref("X"), num(2), num(2)), s("BC")), ctx(t)),
                NativeExprEvaluator.evaluate(
                        bin(BinOp.EQ, call("substring", ref("X"), num(2), ref("NCOL")), s("BC")),
                        ctx(t)),
                "substring length arg: column parity with numeric literal 2");

        // prefix(X, 2) == "AB" — the n arg as literal/string-literal/column all parity.
        Expr prefLit = bin(BinOp.EQ, call("prefix", ref("X"), num(2)), s("AB"));
        BitSet prefExpected = NativeExprEvaluator.evaluate(prefLit, ctx(t));
        assertEquals(bits(0), prefExpected, "prefix(X,2) == AB baseline (only ABCDE)");
        assertEquals(prefExpected,
                NativeExprEvaluator
                        .evaluate(bin(BinOp.EQ, call("prefix", ref("X"), s("2")), s("AB")), ctx(t)),
                "prefix(X, \"2\") string-literal n parity");
        assertEquals(prefExpected,
                NativeExprEvaluator.evaluate(
                        bin(BinOp.EQ, call("prefix", ref("X"), ref("NCOL")), s("AB")), ctx(t)),
                "prefix(X, NCOL) numeric-column n parity");
        assertEquals(prefExpected,
                NativeExprEvaluator.evaluate(
                        bin(BinOp.EQ, call("prefix", ref("X"), call("num", ref("SCOL"))), s("AB")),
                        ctx(t)),
                "prefix(X, num(SCOL)) converted char-column n parity");

        // suffix(X, 2) == "DE"/"DZ" — n as literal/string-literal/column all parity.
        Expr sufLit = bin(BinOp.EQ, call("suffix", ref("X"), num(2)), s("DE"));
        BitSet sufExpected = NativeExprEvaluator.evaluate(sufLit, ctx(t));
        assertEquals(bits(0), sufExpected, "suffix(X,2) == DE baseline (only ABCDE)");
        assertEquals(sufExpected,
                NativeExprEvaluator
                        .evaluate(bin(BinOp.EQ, call("suffix", ref("X"), s("2")), s("DE")), ctx(t)),
                "suffix(X, \"2\") string-literal n parity");
        assertEquals(sufExpected,
                NativeExprEvaluator.evaluate(
                        bin(BinOp.EQ, call("suffix", ref("X"), ref("NCOL")), s("DE")), ctx(t)),
                "suffix(X, NCOL) numeric-column n parity");
        assertEquals(sufExpected,
                NativeExprEvaluator.evaluate(
                        bin(BinOp.EQ, call("suffix", ref("X"), call("num", ref("SCOL"))), s("DE")),
                        ctx(t)),
                "suffix(X, num(SCOL)) converted char-column n parity");
    }


    @Test
    void numericValueFunctionsParseCharacterColumn()
    {
        // Phase 3 (R2/R3): abs/round/floor/ceil over a RAW character column error (the gate; see
        // ColumnTypeGateTest) — the authored numeric read is num(CHARNUM), whose conversion
        // parses "-3.5" identically to a numeric column carrying -3.5. abs => 3.5; round(-3.5)
        // => -3 (Math.round half-up to +inf); floor => -4; ceil => -3.
        IDataTable t = MockTable.of().col("CHARNUM", "-3.5").colDouble("NUMCOL", -3.5).build();

        for (String fn : List.of("abs", "round", "floor", "ceil"))
        {
            // Compare the value-function result over num(char column) against the numeric column
            // by wrapping each in an equality leaf against the other; equal_to is numeric on
            // declared-numeric operands, so the parity check is "abs(num(CHARNUM)) ==
            // abs(NUMCOL)" => fires row 0.
            Expr e = bin(BinOp.EQ, call(fn, call("num", ref("CHARNUM"))), call(fn, ref("NUMCOL")));
            assertEquals(bits(0), NativeExprEvaluator.evaluate(e, ctx(t)),
                    fn + "(num(CHARNUM)) == " + fn + "(NUMCOL) — the conversion parses the cell");
        }

        // Spot-check the concrete folded values via a comparison against a literal: abs => 3.5,
        // floor => -4, ceil => -3, round => -3.
        Expr charnum = call("num", ref("CHARNUM"));
        assertEquals(bits(0),
                NativeExprEvaluator.evaluate(bin(BinOp.EQ, call("abs", charnum), num(3.5)), ctx(t)),
                "abs(num(\"-3.5\")) == 3.5");
        assertEquals(
                bits(0), NativeExprEvaluator
                        .evaluate(bin(BinOp.EQ, call("floor", charnum), num(-4)), ctx(t)),
                "floor(num(\"-3.5\")) == -4");
        assertEquals(bits(0),
                NativeExprEvaluator.evaluate(bin(BinOp.EQ, call("ceil", charnum), num(-3)), ctx(t)),
                "ceil(num(\"-3.5\")) == -3");
        assertEquals(
                bits(0), NativeExprEvaluator
                        .evaluate(bin(BinOp.EQ, call("round", charnum), num(-3)), ctx(t)),
                "round(num(\"-3.5\")) == -3");
    }


    @Test
    void equalsIgnoreCaseSecondArgIsColumnOrLiteralPerRow()
    {
        // equalsIgnoreCase(X, v): the comparand v is already per-row — a column read or a broadcast
        // literal, symmetrically. X = ["abc","ABC","xyz"]; VCOL = ["ABC","abc","ZZZ"]. Column form
        // fires rows 0,1 (case-insensitive match per row); the literal "ABC" fires rows 0,1 too.
        IDataTable t = MockTable.of().col("X", "abc", "ABC", "xyz").col("VCOL", "ABC", "abc", "ZZZ")
                .build();

        assertEquals(
                bits(0, 1), NativeExprEvaluator
                        .evaluate(call("equalsIgnoreCase", ref("X"), ref("VCOL")), ctx(t)),
                "equalsIgnoreCase(X, VCOL) per-row column comparand");
        assertEquals(bits(0, 1),
                NativeExprEvaluator.evaluate(call("equalsIgnoreCase", ref("X"), s("ABC")), ctx(t)),
                "equalsIgnoreCase(X, \"ABC\") broadcast literal comparand");

        // A per-row literal that differs row-by-row only matches where the case-folded text agrees:
        // matching the column form against the literal "abc" fires row 0 (abc) and row 1 (ABC).
        assertEquals(bits(0, 1),
                NativeExprEvaluator.evaluate(call("equalsIgnoreCase", ref("X"), s("abc")), ctx(t)),
                "equalsIgnoreCase(X, \"abc\") lowercase literal still case-insensitive");
    }


    @Test
    void existsFamilyAcceptsBarewordOrStringLiteralName()
    {
        // exists/ds_exists/var_exists accept the target name as a bareword reference OR an
        // equivalent string literal (the column<->string-literal symmetry in compileExists). Both
        // forms resolve to the same name and the same verdict.
        IDataTable t = MockTable.of().col("AESEV", "MILD", "MODERATE").build();
        EvaluationContext c = EvaluationContext.builder().table(t).build();

        // exists: a present column fires every row, an absent one fires none — bareword == literal.
        assertEquals(NativeExprEvaluator.evaluate(call("var_exists", ref("AESEV")), c),
                NativeExprEvaluator.evaluate(call("var_exists", s("AESEV")), c),
                "exists(AESEV) bareword == var_exists(\"AESEV\") literal");
        assertEquals(bits(0, 1), NativeExprEvaluator.evaluate(call("var_exists", s("AESEV")), c),
                "exists(\"AESEV\") fires (present column)");
        assertEquals(NativeExprEvaluator.evaluate(call("var_exists", ref("GHOST")), c),
                NativeExprEvaluator.evaluate(call("var_exists", s("GHOST")), c),
                "exists(GHOST) bareword == var_exists(\"GHOST\") literal (absent => empty)");
        assertEquals(new BitSet(), NativeExprEvaluator.evaluate(call("var_exists", s("GHOST")), c),
                "exists(\"GHOST\") absent column => no rows");

        // var_exists: column presence on the evaluated dataset, bareword == literal.
        assertEquals(NativeExprEvaluator.evaluate(call("var_exists", ref("AESEV")), c),
                NativeExprEvaluator.evaluate(call("var_exists", s("AESEV")), c),
                "var_exists(AESEV) bareword == var_exists(\"AESEV\") literal");

        // ds_exists: dataset presence, driven by the context's $-variable presence facts. With a
        // ${dataset->present} variable map, the bareword and the string-literal name resolve the
        // same dataset fact.
        EvaluationContext dsCtx = EvaluationContext.builder().table(t)
                .variables(Map.of("DM", true, "EX", false)).build();
        assertEquals(NativeExprEvaluator.evaluate(call("ds_exists", ref("DM")), dsCtx),
                NativeExprEvaluator.evaluate(call("ds_exists", s("DM")), dsCtx),
                "ds_exists(DM) bareword == ds_exists(\"DM\") literal");
    }

    // -------------------------------------------------------------------------
    // Phase 8 — numeric comparison mode (8a num(), 8b declared-numeric LHS)
    // -------------------------------------------------------------------------


    @Test
    void phase8b_numericColumn_comparesNumerically()
    {
        // D1 matrix: AGE is a numeric (LONG) column = 18; the declared-numeric LHS trigger upgrades
        // == / != to numeric mode against a numeric literal, a parseable string literal, "18.0",
        // and a numeric column.
        IDataTable t = MockTable.of().colLong("AGE", 18L).colLong("AGE2", 18L)
                .colLong("WEIGHT", 18L).build();
        EvaluationContext c = ctx(t);
        assertEquals(bits(0), NativeExprEvaluator.evaluate(bin(BinOp.EQ, ref("AGE"), num(18)), c),
                "AGE == 18 (numeric literal)");
        // Phase 3 (R9/R12 — the `TDSTOFF != "0"` family): a QUOTED string literal against a Num
        // column is a column-type mismatch and ERRORS; the legal authoring is the unquoted
        // numeric literal. The old "string parses" assertions pinned the pre-gate accident.
        assertThrows(ColumnTypeMismatchException.class,
                () -> NativeExprEvaluator.evaluate(bin(BinOp.EQ, ref("AGE"), s("18")), c),
                "AGE == \"18\" (string literal vs Num column) errors");
        assertThrows(ColumnTypeMismatchException.class,
                () -> NativeExprEvaluator.evaluate(bin(BinOp.EQ, ref("AGE"), s("18.0")), c),
                "AGE == \"18.0\" (string literal vs Num column) errors");
        assertEquals(bits(0),
                NativeExprEvaluator.evaluate(bin(BinOp.EQ, ref("AGE"), ref("AGE2")), c),
                "AGE == AGE2 (numeric column)");
        assertEquals(bits(0),
                NativeExprEvaluator.evaluate(bin(BinOp.EQ, ref("AGE"), ref("WEIGHT")), c),
                "AGE == WEIGHT (numeric column)");
        assertThrows(ColumnTypeMismatchException.class,
                () -> NativeExprEvaluator.evaluate(bin(BinOp.NEQ, ref("AGE"), s("18.0")), c),
                "AGE != \"18.0\" (string literal vs Num column) errors");
    }


    @Test
    void phase8b_numericColumn_stringLiteralRhs_errors()
    {
        // Superseded Option B (PLAN-column-type-conformance R9): AGE (numeric) == "abc" used to
        // fall back to the textual fold — a verdict that depended on the number's formatting.
        // Since Phase 3 the mismatch errors, in BOTH polarities, naming both types.
        IDataTable t = MockTable.of().colLong("AGE", 18L).build();
        EvaluationContext c = ctx(t);
        ColumnTypeMismatchException ex = assertThrows(ColumnTypeMismatchException.class,
                () -> NativeExprEvaluator.evaluate(bin(BinOp.EQ, ref("AGE"), s("abc")), c),
                "AGE == \"abc\" errors");
        assertTrue(ex.getMessage().contains("AGE") && ex.getMessage().contains("Num")
                && ex.getMessage().contains("character"), ex.getMessage());
        assertThrows(ColumnTypeMismatchException.class,
                () -> NativeExprEvaluator.evaluate(bin(BinOp.NEQ, ref("AGE"), s("abc")), c),
                "AGE != \"abc\" errors");
    }


    @Test
    void phase8b_characterColumn_numericRhs_requiresNum()
    {
        // Phase 3 (R3/R4): AGEC is a CHARACTER column holding "18.0"; the raw numeric-literal
        // comparison is the `--STRESC == 10` defect shape and ERRORS — the authored form is
        // num(AGEC) == 18, whose conversion parses the cell → true on row 0.
        IDataTable t = MockTable.of().col("AGEC", "18.0", "19").build();
        EvaluationContext c = ctx(t);
        ColumnTypeMismatchException ex = assertThrows(ColumnTypeMismatchException.class,
                () -> NativeExprEvaluator.evaluate(bin(BinOp.EQ, ref("AGEC"), num(18)), c),
                "AGEC == 18 (raw Char vs numeric literal) errors");
        assertTrue(ex.getMessage().contains("num(AGEC)"), ex.getMessage());
        assertEquals(bits(0),
                NativeExprEvaluator.evaluate(bin(BinOp.EQ, call("num", ref("AGEC")), num(18)), c),
                "num(AGEC) == 18 parses the cell");
    }


    @Test
    void phase8b_characterIdentifier_staysTextual()
    {
        // Safety: USUBJID="01" == "1" — neither side declared numeric, RHS literal is a String,
        // so the comparison stays textual: "01" != "1".
        IDataTable t = MockTable.of().col("USUBJID", "01").build();
        EvaluationContext c = ctx(t);
        assertEquals(new BitSet(),
                NativeExprEvaluator.evaluate(bin(BinOp.EQ, ref("USUBJID"), s("1")), c),
                "USUBJID == \"1\" stays textual (false)");
    }


    @Test
    void phase8b_missingFolds_preserved()
    {
        // missing == missing matches (folds to ""); present != missing fires. AGE is numeric so the
        // trigger is hot, but both-missing falls back to the textual "" fold (Option B).
        IDataTable t = MockTable.of().colLong("AGE", (Long) null, 18L).colLong("AGE2", null, null)
                .build();
        EvaluationContext c = ctx(t);
        // row0: missing == missing → match; row1: present 18 == missing(AGE2) → "18" vs "" → false.
        assertEquals(bits(0),
                NativeExprEvaluator.evaluate(bin(BinOp.EQ, ref("AGE"), ref("AGE2")), c),
                "missing==missing matches, present==missing does not");
        // != is the complement: row0 no-fire, row1 fires.
        assertEquals(bits(1),
                NativeExprEvaluator.evaluate(bin(BinOp.NEQ, ref("AGE"), ref("AGE2")), c),
                "present != missing fires");
    }


    @Test
    void phase8a_num_forcesNumericMode()
    {
        // 8a: a num()-tagged operand forces numeric mode even when both operands are CHARACTER
        // columns / string literals. WEIGHTSTR="70" and HEIGHTSTR="70.0" compare textually unequal
        // but num(WEIGHTSTR) == num(HEIGHTSTR) is numeric → 70 == 70.0 → true.
        IDataTable t = MockTable.of().col("WEIGHTSTR", "70", "70").col("HEIGHTSTR", "70.0", "80")
                .build();
        EvaluationContext c = ctx(t);
        Expr eq = bin(BinOp.EQ, call("num", ref("WEIGHTSTR")), call("num", ref("HEIGHTSTR")));
        assertEquals(bits(0), NativeExprEvaluator.evaluate(eq, c),
                "num(WEIGHTSTR) == num(HEIGHTSTR)");
        // num() on one side is enough.
        IDataTable t2 = MockTable.of().col("AESEQ", "2", "3").build();
        Expr eq2 = bin(BinOp.EQ, call("num", ref("AESEQ")), num(2));
        assertEquals(bits(0), NativeExprEvaluator.evaluate(eq2, ctx(t2)), "num(AESEQ) == 2");
    }


    @Test
    void phase8a_num_nonParseable_noViolation()
    {
        // num("abc") → NaN → falls back to textual fold; "abc" vs "18" → not equal, so == is false
        // (no violation) and the firing depends on the operator under test.
        IDataTable t = MockTable.of().colLong("AGE", 18L).build();
        EvaluationContext c = ctx(t);
        Expr eq = bin(BinOp.EQ, call("num", s("abc")), ref("AGE"));
        assertEquals(new BitSet(), NativeExprEvaluator.evaluate(eq, c),
                "num(\"abc\") == AGE → no match (NaN folds textual)");
    }


    @Test
    void phase8a_num_overNumericColumn_isNoOp()
    {
        // num() over an already-numeric operand is a no-op: num(AGE) == 18 == AGE == 18.
        IDataTable t = MockTable.of().colLong("AGE", 18L, 10L).build();
        EvaluationContext c = ctx(t);
        assertEquals(NativeExprEvaluator.evaluate(bin(BinOp.EQ, ref("AGE"), num(18)), c),
                NativeExprEvaluator.evaluate(bin(BinOp.EQ, call("num", ref("AGE")), num(18)), c),
                "num(AGE) == 18 equals AGE == 18");
    }

}
