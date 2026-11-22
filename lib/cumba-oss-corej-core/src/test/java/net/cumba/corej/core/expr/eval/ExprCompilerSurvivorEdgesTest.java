package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.cdisc.define.ODM;
import net.cumba.corej.core.exec.BindingValue;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.ExpressionResultCache;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.RuleDefinitionException;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.metadata.OdmDefineXMLProvider;
import net.cumba.corej.core.metadata.VlmResolver;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * Edge pins for {@link ExprCompiler} branches no other test decides: each test names the compiler
 * site whose behaviour it pins, so a mutant there moves an asserted verdict.
 */
class ExprCompilerSurvivorEdgesTest
{

    private static BitSet eval(String aExpr, EvaluationContext aCtx)
    {
        return NativeExprEvaluator.evaluate(CheckExpressionParser.parse(aExpr), aCtx);
    }


    private static BitSet bits(int... aSet)
    {
        BitSet b = new BitSet();
        for (int i : aSet)
        {
            b.set(i);
        }
        return b;
    }


    private static EvaluationContext ctxOf(IDataTable aTable)
    {
        return EvaluationContext.builder().table(aTable).build();
    }

    // ---- isCaseInsensitiveEqualityCall: the negated equalsIgnoreCase surface ---------------


    /**
     * {@code not equalsIgnoreCase(…)} takes the negated case-insensitive arm only for the exact
     * two-positional, no-keyword shape: a third positional or a keyword argument is the reader's
     * own arity refusal, never a silently dropped operand.
     */
    @Test
    void negatedEqualsIgnoreCaseWithAnExtraOperandIsRefused()
    {
        IDataTable t = MockTable.of().name("DS").col("CD", "a", "B").build();
        EvaluationContext c = ctxOf(t);
        assertEquals(bits(1), eval("not equalsIgnoreCase(CD, \"A\")", c),
                "control: the two-operand form is the negated case-insensitive equality");
        assertThrows(RuntimeException.class,
                () -> eval("not equalsIgnoreCase(CD, \"A\", \"B\")", c),
                "a third positional is refused, not dropped");
        assertThrows(RuntimeException.class,
                () -> eval("not equalsIgnoreCase(CD, \"A\", other=\"B\")", c),
                "a keyword argument is refused, not dropped");
    }

    // ---- compileMembership's dynamic probe: RunShared.release ------------------------------


    /**
     * The dynamic membership probe's one-run slot is emptied when the run's decision is taken: a
     * compiled program is shared JVM-wide, so a slot left holding the run would keep that run's
     * context — its table and every vector — reachable for as long as the program lives.
     */
    @Test
    // GC is the subject: the test proves what the collector can reclaim through a weak reference
    @SuppressWarnings("PMD.DoNotCallGarbageCollectionExplicitly")
    void aDynamicProbeDoesNotRetainTheRun() throws InterruptedException
    {
        Expr e = CheckExpressionParser.parse("lower($ref) in [\"a\"]");
        WeakReference<EvaluationContext> ref = runOnce(e);
        for (int i = 0; i < 10 && ref.get() != null; i++)
        {
            System.gc();
            Thread.sleep(5);
        }
        assertNull(ref.get(), "the evaluated run's context must be collectable after the run");
        // the program is still cached and still answers a new run correctly
        assertEquals(bits(0, 1), NativeExprEvaluator.evaluate(e, dynamicCtx()),
                "a later run recomputes its own probe");
    }


    private static EvaluationContext dynamicCtx()
    {
        IDataTable t = MockTable.of().name("DS").col("CD", "A", "B").build();
        return EvaluationContext.builder().table(t).variables(Map.of("$ref", List.of("A", "C")))
                .build();
    }


    private static WeakReference<EvaluationContext> runOnce(Expr aExpr)
    {
        EvaluationContext c = dynamicCtx();
        assertEquals(bits(0, 1), NativeExprEvaluator.evaluate(aExpr, c),
                "the list holds A: every row's lowered probe list has a member");
        return new WeakReference<>(c);
    }

    // ---- compileTupleMembership: a context variable named without $ ----------------------


    /**
     * A tuple membership's right side that is a context variable named without {@code $} reads that
     * variable's tuple set, exactly as the {@code $} spelling does.
     */
    @Test
    void tupleMembershipReadsAPlainNamedContextVariable()
    {
        IDataTable t = MockTable.of().name("SV").col("VISIT", "W1", "W1", "W2")
                .col("VISITNUM", "1", "2", "1").build();
        EvaluationContext c = EvaluationContext.builder().table(t)
                .variables(Map.of("TUPS", Set.of(List.of("W1", "1"), List.of("W2", "2")))).build();
        assertEquals(bits(0), eval("tuple(VISIT, VISITNUM) in TUPS", c),
                "only the exact pair (W1,1) is a member");
        assertEquals(bits(1, 2), eval("tuple(VISIT, VISITNUM) not in TUPS", c),
                "not in is the exact complement");
    }

    // ---- boundMembership: a list probe against a per-row scalar binding --------------------


    /**
     * A list-valued probe against a per-row binding whose row holds a scalar takes the scalar as
     * the one-member set and asks whether ANY element of the row's list is that member — the
     * one-member {@code ==} shortcut is for a scalar probe only.
     */
    @Test
    void aListProbeAgainstAPerRowScalarMemberIsElementWise()
    {
        List<List<String>> lists = List.of(List.of("A", "B"), List.of("C"), List.of("B"));
        Vector probe = new ComputedVector(3, DataValueType.STRING, lists::get);
        List<String> members = List.of("B", "B", "Z");
        Vector bound = new ComputedVector(3, DataValueType.STRING, members::get);
        assertEquals(bits(0), ExprCompiler.boundMembership(probe, bound, 3, false, true),
                "row 0's list holds B; row 1's does not; row 2's B is not Z");
        assertEquals(bits(1, 2), ExprCompiler.boundMembership(probe, bound, 3, true, true),
                "not in is the exact complement");
    }

    // ---- compileFoldEquality: the operands are read in written order -----------------------


    /**
     * {@code upper(A) == upper(B)} reads its operands in the order written, as the plain comparison
     * of the two folded vectors does: when both are unreadable the error names the LEFT one.
     */
    @Test
    void aFoldEqualityReadsTheLeftOperandFirst()
    {
        IDataTable t = MockTable.of().name("DS").col("CD", "a").build();
        EvaluationContext c = ctxOf(t);
        RuntimeException e = assertThrows(RuntimeException.class,
                () -> eval("upper(AE._matched_) == upper(DM._matched_)", c));
        assertTrue(String.valueOf(e.getMessage()).startsWith("AE._matched_"), e::getMessage);
    }

    // ---- admitsCollectedProbe ------------------------------------------------------------

    /** The recommended collected-date format. */
    private static final String F = "format=\"DD-MON-YYYY\"";

    /**
     * A collected-date probe is admitted against a value-read member source ({@code $}): it is read
     * through its collected value, exactly as against the literal list.
     */
    @Test
    void aCollectedProbeIsAdmittedAgainstADollarMemberSet()
    {
        IDataTable t = MockTable.of().name("EG").col("EGDAT", "15-JAN-2020", "02-FEB-2020", "")
                .build();
        EvaluationContext c = EvaluationContext.builder().table(t)
                .variables(Map.of("$ref", List.of("2020-01-15"))).build();
        assertEquals(bits(0), eval("date(EGDAT, " + F + ") in $ref", c),
                "15-JAN-2020 is the member 2020-01-15");
        assertEquals(bits(1, 2), eval("date(EGDAT, " + F + ") not in $ref", c),
                "not in is the complement");
    }


    /**
     * A collected-date probe against an all-numeric list is no temporal membership: it is the load
     * error of a collected value outside the consumers that read it.
     */
    @Test
    void aCollectedProbeAgainstANumericListIsRefused()
    {
        IDataTable t = MockTable.of().name("EG").col("EGDAT", "15-JAN-2020").build();
        EvaluationContext c = ctxOf(t);
        RuntimeException e = assertThrows(RuntimeException.class,
                () -> eval("date(EGDAT, " + F + ") in [1, 2]", c));
        assertTrue(String.valueOf(e.getMessage()).contains("format="), e::getMessage);
    }

    // ---- temporalListMembership: the mixed numeric/ISO pair --------------------------------


    /**
     * A list probe's element against a numeric non-ISO member is the malformed mixed pair whose
     * {@code ==} AND {@code !=} fire, so both {@code in} and {@code not in} fire on it, whichever
     * member source holds it: a literal, an unbound {@code $} list, a dataset-level call, a per-row
     * call.
     */
    @Test
    void aListProbeFiresBothPolaritiesOnTheMixedPair()
    {
        IDataTable t = MockTable.of().name("DS").col("S", "2020-01-15,2020-01-16", "2020-01-17")
                .col("M", "17", "17").build();
        EvaluationContext c = EvaluationContext.builder().table(t)
                .variables(Map.of("$s", List.of("17"))).build();
        for (String members : List.of("[\"17\"]", "$s", "split_by(\"17\", \",\")",
                "split_by(M, \",\")", "distinct(M)", "upper($s)"))
        {
            String probe = "date(split_by(S, \",\"))";
            assertEquals(bits(0, 1), eval(probe + " in " + members, c), "in: " + members);
            assertEquals(bits(0, 1), eval(probe + " not in " + members, c), "not in: " + members);
        }
    }

    // ---- compileFoldMembership: plainStringMembers ---------------------------------------


    /**
     * A folded probe against an empty list or a list holding a non-string member is not the literal
     * fold arm: it takes the plain membership, with that plan's own verdict / refusal.
     */
    @Test
    void aFoldMembershipTakesTheLiteralArmOnlyForStringMembers()
    {
        IDataTable t = MockTable.of().name("DS").col("CD", "a", "B", "").build();
        EvaluationContext c = ctxOf(t);
        assertThrows(RuntimeException.class, () -> eval("upper(CD) in [\"A\", 1]", c),
                "a mixed string / number list is the load error");
        assertEquals(bits(), eval("upper(CD) in []", c), "the empty list holds nothing");
        assertEquals(bits(0, 1, 2), eval("upper(CD) not in []", c),
                "not in the empty list fires every row, the blank one included");
    }

    // ---- isDurationCarrier: the bounded binding-chain walk -------------------------------


    /** A context whose {@code $b0 … $b<n-1>} rename one another down to a duration_between. */
    private static EvaluationContext durationChain(int aLength)
    {
        Map<String, Object> vars = new java.util.HashMap<>();
        for (int i = 0; i < aLength; i++)
        {
            String text = i == aLength - 1 ? "duration_between(A, B)" : "$b" + (i + 1);
            vars.put("$b" + i, new BindingValue(new CompiledBinding("$b" + i,
                    CheckExpressionParser.parse(text), List.of(), Domain.ROW)));
        }
        IDataTable t = MockTable.of().name("DS").col("A", "P1D").col("B", "P2D").build();
        return EvaluationContext.builder().table(t).variables(vars).build();
    }


    /**
     * The walk through {@code $} renames to a {@code duration_between} is bounded at 64 hops (a
     * forward or cyclic binding is stage A's load error): a carrier reached within the bound is
     * one, a chain one hop longer is not followed.
     */
    @Test
    void theDurationCarrierWalkIsBoundedAtSixtyFourHops()
    {
        Expr head = CheckExpressionParser.parse("$b0");
        assertTrue(ExprCompiler.isDurationCarrier(head, durationChain(63)),
                "63 renames: the carrier is reached at the 64th step");
        assertFalse(ExprCompiler.isDurationCarrier(head, durationChain(64)),
                "64 renames: the walk stops before the carrier");
    }

    // ---- registryAnswerPlan: the collected readers' format= ------------------------------


    /**
     * A collected-date reader's direct {@code format=} is a literal of the vocabulary, refused when
     * the rule is COMPILED — never first at evaluation.
     */
    @Test
    void aCollectedReadersFormatIsRefusedAtCompile()
    {
        for (String fn : List.of("is_valid_date", "is_complete_date", "is_partial_date"))
        {
            Expr e = CheckExpressionParser.parse(fn + "(EGDAT, format=\"YYYY-MM-DD\")");
            RuntimeException ex = assertThrows(RuntimeException.class,
                    () -> ExprCompiler.compile(e), fn);
            assertTrue(String.valueOf(ex.getMessage()).contains("YYYY-MM-DD"), ex::getMessage);
        }
    }

    // ---- compileHasMultipleValuesFor ------------------------------------------------------


    /** A written empty {@code within=} (or an empty coalesce group) is refused at compile. */
    @Test
    void anEmptyWithinIsRefusedAtCompile()
    {
        for (String within : List.of("[]", "[[]]", "[USUBJID, []]"))
        {
            Expr e = CheckExpressionParser
                    .parse("has_multiple_values_for(X, K, within=" + within + ")");
            RuntimeException ex = assertThrows(RuntimeException.class,
                    () -> ExprCompiler.compile(e), within);
            assertTrue(String.valueOf(ex.getMessage()).contains("at least one"), ex::getMessage);
        }
    }

    // ---- predicateAnswerPlan: the collected readers' format= -----------------------------


    /**
     * A collected-date reader compiled outside the Check's registry tail (a quantifier's element, a
     * predicate binding) still refuses a format outside its vocabulary when the plan is built.
     */
    @Test
    void aPredicatePlanRefusesAnUnknownFormat()
    {
        Expr.Call call = (Expr.Call) CheckExpressionParser
                .parse("is_valid_date(EGDAT, format=\"YYYY-MM-DD\")");
        RuntimeException ex = assertThrows(RuntimeException.class,
                () -> ExprCompiler.predicateAnswerPlan(call));
        assertTrue(String.valueOf(ex.getMessage()).contains("format"), ex::getMessage);
    }

    // ---- compileComparison: the affix collected route --------------------------------------


    /**
     * {@code ==} over a collected date read from a prefix cut takes the collected route (only
     * {@code !=} over an affix compares text and refuses the collected value).
     */
    @Test
    void anAffixCollectedDateComparesUnderEquality()
    {
        IDataTable t = MockTable.of().name("EG").col("EGDAT", "15-JAN-2020", "16-JAN-2020x", "")
                .build();
        EvaluationContext c = ctxOf(t);
        assertEquals(bits(0),
                eval("date(prefix(EGDAT, 11), " + F + ") == date(\"2020-01-15\")", c));
        assertThrows(RuleDefinitionException.class,
                () -> eval("date(prefix(EGDAT, 11), " + F + ") != date(\"2020-01-15\")", c),
                "the affix != compares text: the collected value is refused there");
    }

    // ---- misplacedCollectedDate / childrenOf ---------------------------------------------


    private static @org.jspecify.annotations.Nullable String misplaced(String aExpr)
    {
        return ExprCompiler.misplacedCollectedDate(CheckExpressionParser.parse(aExpr));
    }


    /**
     * The load-time walk admits a collected producer exactly where the compiler reads it: a date /
     * time comparison operand (time and {@code !=} included), the {@code ==} over an affix cut, the
     * probe of {@code in} / {@code not in}, and a collected reader's {@code x} written by keyword.
     */
    @Test
    void theLoadWalkAdmitsEveryReadingPosition()
    {
        for (String e : List.of("time(PCTIM, format=\"HH:MM\") < time(\"11:00\")",
                "date(EGDAT, " + F + ") != date(\"2020-01-15\")",
                "date(prefix(EGDAT, 11), " + F + ") == date(\"2020-01-15\")",
                "date(EGDAT, " + F + ") in [date(\"2020-01-15\")]",
                "date(EGDAT, " + F + ") not in [date(\"2020-01-15\")]",
                "is_valid_date(x=date(EGDAT, " + F + "))"))
        {
            assertNull(misplaced(e), e);
        }
    }


    /**
     * The walk refuses a producer the compiler refuses: the {@code !=} over an affix cut, a member
     * of a list literal (also beside an admitted probe), and the member SOURCE beside an admitted
     * probe — only the probe of a membership is admitted.
     */
    @Test
    void theLoadWalkRefusesAProducerOutsideAReadingPosition()
    {
        for (String e : List.of("date(prefix(EGDAT, 11), " + F + ") != date(\"2020-01-15\")",
                "date(EGDAT, " + F + ") in [date(EGDAT, " + F + ")]",
                "date(EGDAT, " + F + ") in date(EGDAT, " + F + ")",
                "CD in [date(EGDAT, " + F + ")]"))
        {
            String refusal = misplaced(e);
            assertNotNull(refusal, e);
            assertTrue(refusal.contains("is read only as"), refusal);
        }
    }

    // ---- containsCollectedProducer --------------------------------------------------------


    /**
     * DS-D12 looks for a collected producer on both sides of an operator member: a producer at the
     * subject of a {@code ~} member is the DS-D12 refusal, and a member operator holding none is
     * not (it is the plain refusal of a member that is no literal or reference).
     */
    @Test
    void aMemberOperatorIsTheDsD12RefusalOnlyForACollectedProducer()
    {
        IDataTable t = MockTable.of().name("EG").col("CD", "b", "a").col("EGDAT", "", "").build();
        EvaluationContext c = ctxOf(t);
        RuleDefinitionException dsd12 = assertThrows(RuleDefinitionException.class,
                () -> eval("CD in [date(EGDAT, " + F + ") ~ /a/b/]", c));
        assertTrue(dsd12.getMessage().contains("holds a member read with format="),
                dsd12::getMessage);
        RuntimeException plain = assertThrows(RuntimeException.class,
                () -> eval("CD in [\"a\" ~ /a/b/]", c));
        assertTrue(String.valueOf(plain.getMessage())
                .contains("expected a literal or reference operand"), plain::getMessage);
    }

    // ---- materialised: a hoisted value is complete when published ----------------------


    /**
     * A pure value computed into the binding hoist is published with its per-row memo filled: every
     * reader of the shared memo meets a complete vector.
     */
    @Test
    void aHoistedComputedValueIsMaterialisedWhenPublished()
    {
        IDataTable t = MockTable.of().name("DS").col("X", "abc", "", "a").build();
        EvaluationContext c = EvaluationContext.builder().table(t)
                .bindingHoist(new ExpressionResultCache()).build();
        Vector v = ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse("upper(X)"), c);
        ComputedVector computed = (ComputedVector) v;
        assertTrue(computed.hasRowMemo(), "the memo is filled before any reader reads a row");
        assertEquals("ABC", computed.value(0).present());
    }

    // ---- isDottedDomainPrefixReference ----------------------------------------------------


    /**
     * A dotted {@code --} prefix reference needs a plain column half: an empty one ({@code SU--.})
     * or one led by a further dot ({@code SU--..X}) is no native operand.
     */
    @Test
    void aDottedPrefixReferenceNeedsAPlainColumnHalf()
    {
        for (String name : List.of("SU--.", "SU--..X"))
        {
            Expr e = CheckExpressionParser.parse(name + " == \"x\"");
            RuntimeException ex = assertThrows(RuntimeException.class,
                    () -> ExprCompiler.compile(e), name);
            assertTrue(String.valueOf(ex.getMessage()).contains("not native-supported"),
                    ex::getMessage);
        }
    }

    // ---- a name led by a dot is no qualified name ------------------------------------------


    /**
     * A literal column name led by a dot has no qualifier: it is the column of that name on the
     * primary — measured, read, looked up — never a joined read nor the qualified-name refusal.
     */
    @Test
    void aDotLedLiteralNameIsNoQualifiedName()
    {
        IDataTable t = MockTable.of().name("DS").col("X", "a", "b", "c").col(".X", "abc", "a", "")
                .col("._matched_", "x", "y", "").build();
        EvaluationContext c = ctxOf(t);
        assertEquals(bits(0, 1, 2), eval("max_value_length(\".X\") == 3", c),
                "the primary's .X column is measured");
        assertEquals(bits(0), eval("colref(\"._matched_\") == \"x\"", c),
                "._matched_ is a column name, not a join's match flag");
        assertEquals(bits(), eval("codelist_decode(\".X\") == \"Male\"", c),
                "no define: no decode, and no qualified-name refusal");
        assertEquals(bits(0, 1, 2), eval("empty(vlm_has_method(\".X\"))", c),
                "no value-level metadata: missing on every row, no qualified-name refusal");
        assertEquals(bits(0, 1, 2), eval("empty(var_label(\".X\"))", c),
                "no define: the variable label is missing");
    }

    // ---- caseSensitiveFlagPlan ------------------------------------------------------------


    /** A condition written as the case_sensitive flag is read as that condition's verdict. */
    @Test
    void aConditionFlagIsReadAsItsVerdict()
    {
        IDataTable t = MockTable.of().name("DS").col("X", "a", "aBc", "b").build();
        EvaluationContext c = ctxOf(t);
        assertEquals(bits(0, 1, 2), eval("contains_all(X, [\"ABC\"], case_sensitive=(1 == 2))", c),
                "a false condition folds: aBc holds ABC");
        assertEquals(bits(), eval("contains_all(X, [\"ABC\"], case_sensitive=(1 == 1))", c),
                "a true condition compares as written");
    }

    // ---- compileDefineVariableTermCode ----------------------------------------------------


    /** Without a define the term code is the computed missing on every row. */
    @Test
    void aTermCodeWithoutADefineIsMissing()
    {
        IDataTable t = MockTable.of().name("DS").col("X", "a", "b").build();
        assertEquals(bits(0, 1), eval("empty(define_variable_term_code(X))", ctxOf(t)));
    }

    // ---- value-level length -----------------------------------------------------------------


    private static VlmResolver vlm() throws IOException
    {
        return vlm("/define/define-vlm-method.xml");
    }


    private static VlmResolver vlm(String aResource) throws IOException
    {
        String xml;
        try (InputStream in = ExprCompilerSurvivorEdgesTest.class.getResourceAsStream(aResource))
        {
            assertNotNull(in, "fixture");
            xml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        ODM odm = new DefineXmlParser()
                .parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        VlmResolver r = VlmResolver.from(new OdmDefineXMLProvider(odm).metaDataVersion());
        assertNotNull(r, "the fixture carries value-level metadata");
        return r;
    }


    private static EvaluationContext vlmCtx(IDataTable aTable) throws IOException
    {
        return EvaluationContext.builder().table(aTable).datasetResolver(_ -> null).domainName("LB")
                .vlmResolver(vlm()).variables(Map.of("variable_name", "LBSTRESC")).build();
    }


    /**
     * A {@code float} value with no whole-number digits ({@code .5}) measures its decimal digits
     * only: 1, the point not counted.
     */
    @Test
    void aFloatWithNoWholeDigitsMeasuresItsDecimals() throws IOException
    {
        IDataTable t = MockTable.of().name("LB").col("LBTESTCD", "GLUC", "GLUC")
                .col("LBSTRESC", ".5", "5.1").build();
        Vector v = ExprCompiler.evaluateValueExpression(
                CheckExpressionParser.parse("vlm_value_length(varname())"), vlmCtx(t));
        assertNotNull(v);
        assertEquals(1L, v.value(0).present(), ".5 is one decimal digit");
        assertEquals(2L, v.value(1).present(), "control: 5.1 is two digits");
    }


    /**
     * The context over {@code define-vlm-length-types.xml}: {@code LBSTRESC} is declared
     * {@code integer} where {@code LBTESTCD} is {@code INT2} / {@code INT3}, {@code float} where it
     * is {@code FLT1} / {@code FLT3} and {@code text} where it is {@code TXT3}.
     */
    private static EvaluationContext lengthTypesCtx(IDataTable aTable) throws IOException
    {
        return EvaluationContext.builder().table(aTable).datasetResolver(_ -> null).domainName("LB")
                .vlmResolver(vlm("/define/define-vlm-length-types.xml"))
                .variables(Map.of("variable_name", "LBSTRESC")).build();
    }


    /**
     * G-605 (PLAN-engine-gap-vlm-value-length-nonconforming EVL-T1): a value that does not conform
     * to its {@code integer} / {@code float} type has no width in the Define-XML table's sense and
     * is not measured (the computed missing), so the length rule stays quiet and the data type rule
     * is its one reporter; a conforming value keeps its C18 measure, and {@code text} is measured
     * whatever it spells.
     */
    @Test
    void aValueThatBreaksItsNumericTypeIsNotMeasured() throws IOException
    {
        IDataTable t = MockTable.of().name("LB")
                .col("LBTESTCD", "INT3", "INT3", "INT3", "INT3", "FLT3", "FLT3", "FLT3", "TXT3")
                .col("LBSTRESC", "72.5", "+5", "-12", "007", "<5", "1e5", ".5", "72.5").build();
        Vector v = ExprCompiler.evaluateValueExpression(
                CheckExpressionParser.parse("vlm_value_length(varname())"), lengthTypesCtx(t));
        assertNotNull(v);
        assertTrue(v.isMissing(0), "72.5 is no whole number: unmeasured under integer");
        assertEquals(1L, v.value(1).present(), "+5: the plus sign is not counted");
        assertEquals(3L, v.value(2).present(), "-12: the minus sign is counted");
        assertEquals(1L, v.value(3).present(), "007: the leading zeros are not counted");
        assertTrue(v.isMissing(4), "<5 is no decimal number: unmeasured under float");
        assertTrue(v.isMissing(5), "1e5 is no decimal number (no exponent): unmeasured");
        assertEquals(1L, v.value(6).present(), ".5 is one decimal digit");
        assertEquals(4L, v.value(7).present(), "text measures every character of 72.5");
    }

    // ---- resolvePartner ---------------------------------------------------------------------


    /**
     * A code variable that IS a partner suffix ({@code CD}) has no stem: it proposes no partner,
     * not the column named by the empty stem.
     */
    @Test
    void aCodeVariableThatIsTheSuffixProposesNoPartner()
    {
        IDataTable t = MockTable.of().name("DS").col("CD", "a").col("", "b").build();
        assertNull(ExprCompiler.resolvePartner("CD", t.getMetaData(),
                _ -> ExprCompiler.PartnerVerdict.UNKNOWN));
    }

    // ---- unresolvedWordReason ----------------------------------------------------------------


    /**
     * A mixed-case word that resolves to nothing is the rule's error naming why: no column, SUPP
     * qualifier or variable matches it (not the per-variable built-in reason).
     */
    @Test
    void anUnresolvedMixedCaseWordNamesItsReason()
    {
        IDataTable t = MockTable.of().name("DS").col("A", "x").build();
        RuleDefinitionException ex = assertThrows(RuleDefinitionException.class,
                () -> eval("Abc == \"x\"", ctxOf(t)));
        assertTrue(
                ex.getMessage().contains(
                        "no column, SUPP qualifier or variable of this" + " evaluation matches it"),
                ex::getMessage);
    }

    // ---- substitutedScalarCell -------------------------------------------------------------


    /**
     * A {@code ${…}} substitution naming a column led by a dot reads that primary column: the name
     * has no qualifier, so it is no joined read.
     */
    @Test
    void aSubstitutedDotLedNameReadsThePrimaryColumn()
    {
        IDataTable t = MockTable.of().name("DS").col("V", ".Q", "B").col(".Q", "zz", "q")
                .col("B", "x", "zz").build();
        assertEquals(bits(0, 1), eval("${V} == \"zz\"", ctxOf(t)),
                "row 0 reads .Q (zz), row 1 reads B (zz)");
    }

    // ---- storedForm: the soft cache counts the forms it builds -------------------------------


    /**
     * A computed value stored in the soft cross-rule cache is counted by the form it was stored in,
     * for the per-dataset FINE log.
     */
    @Test
    void aStoredComputedValueCountsItsBuiltForm()
    {
        ExpressionResultCache cache = ExpressionResultCache.soft(1_000_000L);
        IDataTable t = MockTable.of().name("DS").col("X", "a", "b", "a").build();
        EvaluationContext c = EvaluationContext.builder().table(t).exprCache(cache)
                .evaluationDomain(Domain.ROW).build();
        Expr e = CheckExpressionParser.parse("concat(X, \"z\") == \"az\"");
        assertEquals(bits(0, 2), ExprCompiler.compile(e).evaluate(EvalRun.fullRange(c)));
        long built = cache.counters().entrySet().stream()
                .filter(entry -> entry.getKey().startsWith("built.")).mapToLong(Map.Entry::getValue)
                .sum();
        assertTrue(built >= 1, () -> "counters: " + cache.counters());
    }

}
