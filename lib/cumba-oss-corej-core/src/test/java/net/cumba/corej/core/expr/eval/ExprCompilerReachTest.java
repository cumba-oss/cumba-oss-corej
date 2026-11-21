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
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.cdisc.define.ODM;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.ExecCalls;
import net.cumba.corej.core.exec.ExpressionResultCache;
import net.cumba.corej.core.exec.JoinLookup;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.RealTables;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.RuleDefinitionException;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.metadata.OdmDefineXMLProvider;
import net.cumba.corej.core.metadata.VlmResolver;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * The REACH of {@link ExprCompiler}'s arms no earlier test entered, and the other side of its null
 * guards and domain conditions (Pack CJ-2 W6, the NC-* / NULL / LOGIC survivors): each test takes
 * the arm and asserts what it answers — a verdict, a value, a refusal's exact text — never a bare
 * call. Compiled directly ({@link NativeExprEvaluator#evaluate},
 * {@link ExprCompiler#evaluateValueExpression}) or through the package-private seams.
 */
class ExprCompilerReachTest
{

    private static Expr parse(String text)
    {
        return CheckExpressionParser.parse(text);
    }


    private static BitSet eval(String text, EvaluationContext ctx)
    {
        return NativeExprEvaluator.evaluate(parse(text), ctx);
    }


    private static Vector value(String text, EvaluationContext ctx)
    {
        return ExprCompiler.evaluateValueExpression(parse(text), ctx);
    }


    private static BitSet rows(int... set)
    {
        BitSet out = new BitSet();
        for (int r : set)
        {
            out.set(r);
        }
        return out;
    }


    private static EvaluationContext ctx(IDataTable table, Map<String, Object> variables)
    {
        return EvaluationContext.builder().table(table).domainName(table.getMetaData().getName())
                .variables(variables).build();
    }


    /** Three AE rows; {@code Xab} is never a foldable column name (mixed case). */
    private static IDataTable ae()
    {
        return RealTables.of("AE").str("USUBJID", "S1", "S1", "S2").str("X", "A", "", "b")
                .str("Y", "a", "", "c").str("D", "2020-01-01", "2020-01-02", "2020-01-03").build();
    }

    // ------------------------------------------------------------------
    // Condition-position reads and refusals
    // ------------------------------------------------------------------


    /**
     * {@code boundConditionPlan}: a {@code $} binding read as the condition sets every row on
     * {@code TRUE}, none on {@code FALSE} or a missing value, and a value of another type is the
     * rule's ERROR naming the type and the row.
     */
    @Test
    void aBindingReadAsAConditionIsItsBooleanOrTheRulesError()
    {
        assertEquals(rows(0, 1, 2), eval("$b", ctx(ae(), Map.of("$b", true))));
        assertEquals(new BitSet(), eval("$b", ctx(ae(), Map.of("$b", false))));
        Map<String, Object> missing = new HashMap<>();
        missing.put("$b", null);
        assertEquals(new BitSet(), eval("$b", ctx(ae(), missing)));
        ExpressionException error = assertThrows(ExpressionException.class,
                () -> eval("$b", ctx(ae(), Map.of("$b", "yes"))));
        assertEquals("the binding $b is read as a boolean condition but holds String at row 1",
                error.getMessage());
    }


    /**
     * {@code isCaseInsensitiveEqualityCall}: {@code not equalsIgnoreCase(X, Y)} is the negated
     * case-insensitive equality, compiled by its own arm. Every operand is a real value
     * ({@code NV11}), so the negation answers every row the positive does not: a {@code $} key with
     * no value is the computed missing, equal to no present value, and the negated form fires on
     * every row. A {@code $} that is no key does not exist and is the rule's error in either
     * polarity.
     */
    @Test
    void theNegatedCaseInsensitiveEqualityAnswersEveryRowThePositiveDoesNot()
    {
        IDataTable t = RealTables.of("AE").str("X", "A", "", "b", "A", "")
                .str("Y", "a", "", "c", "", "q").build();
        assertEquals(rows(0, 1), eval("equalsIgnoreCase(X, Y)", ctx(t, Map.of())),
                "A/a equal; two blanks equal");
        assertEquals(rows(2, 3, 4), eval("not equalsIgnoreCase(X, Y)", ctx(t, Map.of())));
        Map<String, Object> valueless = new HashMap<>();
        valueless.put("$k", null);
        assertEquals(new BitSet(), eval("equalsIgnoreCase($k, \"x\")", ctx(t, valueless)));
        assertEquals(rows(0, 1, 2, 3, 4),
                eval("not equalsIgnoreCase($k, \"x\")", ctx(t, valueless)));
        for (String e : List.of("equalsIgnoreCase($absent, \"x\")",
                "not equalsIgnoreCase($absent, \"x\")"))
        {
            RuleDefinitionException ex = assertThrows(RuleDefinitionException.class,
                    () -> eval(e, ctx(t, Map.of())), "NV11: " + e);
            assertTrue(String.valueOf(ex.getMessage()).contains("$absent"), ex::getMessage);
        }
    }


    /** {@code compileBinary}: a value-shaped root is refused with the shape's own sentence. */
    @Test
    void aValueRootIsNoConditionAndSaysWhichValue()
    {
        ExpressionException arith = assertThrows(ExpressionException.class,
                () -> eval("X + 1", ctx(ae(), Map.of())));
        assertTrue(arith.getMessage().contains("arithmetic is a value, not a boolean condition"),
                arith.getMessage());
        ExpressionException subst = assertThrows(ExpressionException.class,
                () -> eval("X ~ /a/b/", ctx(ae(), Map.of())));
        assertTrue(
                subst.getMessage()
                        .contains("a substitution (~) is a value, not a boolean" + " condition"),
                subst.getMessage());
    }


    /**
     * {@code varnameBareWordRefusal}: the refusal is found wherever the comparison sits — in the
     * left operand of an enclosing comparison, at a positional argument after a clean one, and at a
     * keyword argument.
     */
    @Test
    void theVarnameBareWordRefusalIsFoundAtEveryNestingPosition()
    {
        String own = ExprCompiler.varnameBareWordRefusal(parse("varname() == AETERM"));
        assertNotNull(own, "premise: the bare comparison is refused");
        assertTrue(own.endsWith("write varname() == \"AETERM\""), own);
        assertEquals(own,
                ExprCompiler.varnameBareWordRefusal(parse("(varname() == AETERM) == \"a\"")));
        assertEquals(own,
                ExprCompiler.varnameBareWordRefusal(parse("coalesce(X, (varname() == AETERM))")));
        assertEquals(own, ExprCompiler
                .varnameBareWordRefusal(parse("contains(X, value=(varname() == AETERM))")));
        assertNull(ExprCompiler.varnameBareWordRefusal(parse("coalesce(X, Y) == \"a\"")));
    }

    // ------------------------------------------------------------------
    // Membership arms
    // ------------------------------------------------------------------


    /**
     * A value probe the per-row decision evaluates: a planted element-wise function that throws
     * (the probe's evaluation fails before the shared slot holds anything).
     */
    private static FunctionDescriptor throwingProbe()
    {
        return new FunctionDescriptor("w6_throwing_probe",
                List.of(Parameter.required("x",
                        net.cumba.corej.core.expr.typed.ExprType.Unknown.UNKNOWN)),
                FunctionKind.VALUE, (run, args) ->
                {
                    throw new ExpressionException("w6 probe failed");
                }).liftingElementwise();
    }


    /**
     * {@code RunShared.release}: a dynamic probe whose evaluation throws releases nothing — the
     * probe's own error reaches the caller, never a failure of the release.
     */
    @Test
    void aFailingDynamicProbeKeepsItsOwnError()
    {
        try (RegistryTestSeam.Registration _ = RegistryTestSeam.register(throwingProbe()))
        {
            ExpressionException error = assertThrows(ExpressionException.class,
                    () -> eval("w6_throwing_probe($v) in [\"A\"]",
                            ctx(ae(), Map.of("$v", List.of("A")))));
            assertEquals("w6 probe failed", error.getMessage());
        }
    }


    /**
     * {@code toTupleKey}: a tuple cell is a list of key components; a value that is not a list is
     * no tuple ({@code null}), never an empty tuple.
     */
    @Test
    void aNonListIsNoTuple()
    {
        assertNull(ExprCompiler.toTupleKey("x"));
        assertNull(ExprCompiler.toTupleKey(null));
        assertEquals(List.of("a", "b"), ExprCompiler.toTupleKey(List.of("a", "b")));
    }


    /**
     * {@code temporalListMembership}, the {@code $}-name member source with no compiled binding:
     * the context variable's list is the member set.
     */
    @Test
    void aListProbeAgainstAContextListReadsTheVariable()
    {
        EvaluationContext c = ctx(ae(), Map.of("$s", List.of("2020-01-02", "2020-01-03")));
        assertEquals(rows(1, 2), eval("date(values([D])) in $s", c));
        assertEquals(rows(0), eval("date(values([D])) not in $s", c));
    }


    /**
     * {@code wildcardMembershipPlan}: a driver-bearing {@code ${*}} pattern is derived per row from
     * the row's driver cell — never compiled once without a context.
     */
    @Test
    void aDriverBearingWildcardIsDerivedPerRow()
    {
        IDataTable t = RealTables.of("AE").str("K", "A", "B", "A").str("X", "a1", "b1", "zz")
                .str("EA1", "a1", "x", "y").str("EA2", "a2", "x", "y").str("EB1", "q", "b1", "y")
                .build();
        assertEquals(rows(0, 1), eval("X in E${K}${*}", ctx(t, Map.of())));
        assertEquals(rows(2), eval("X not in E${K}${*}", ctx(t, Map.of())));
    }


    /**
     * {@code compileMembershipAsWritten}: a LIST probe against a list-valued accessor is compared
     * element-wise (any element a member, D81d) — never the scalar accessor arm, which would
     * compare the list as one value.
     */
    @Test
    void aListProbeAgainstAListAccessorIsElementWise()
    {
        FakeProvider define = new FakeProvider();
        define.vars.put("LB|LBTESTCD", Map.of("codelist_coded_values", "[\"GLUC\",\"HGB\"]"));
        IDataTable lb = RealTables.of("LB").str("LBTESTCD", "GLUC", "ZZZ", "ZZZ")
                .str("ALT", "ZZZ", "HGB", "YYY").build();
        EvaluationContext c = EvaluationContext.builder().table(lb).domainName("LB")
                .defineProvider(define).variables(Map.of("variable_name", "LBTESTCD")).build();
        assertEquals(rows(0, 1),
                eval("values([LBTESTCD, ALT]) in var_codelist_coded_values(\"DEFINE\")", c));
        assertEquals(rows(0), eval("LBTESTCD in var_codelist_coded_values(\"DEFINE\")", c));
    }


    /**
     * {@code sharedTemporalMemberMarker}: an unmarked probe against a list whose members are ALL
     * {@code date("…")} (or all {@code time("…")}) takes that family, as the marked probe does; a
     * list mixing {@code date} with {@code time} states no family and stays textual, in either
     * order.
     */
    @Test
    void anAllDateMemberListMakesTheProbeADate()
    {
        IDataTable t = RealTables.of("AE")
                .str("D", "2020-01-01T10:00", "10:00:00", "10:00", "2020-01-01").build();
        EvaluationContext c = ctx(t, Map.of());
        assertEquals(rows(3), eval("D in [\"2020-01-01\", \"2020-01-02\"]", c),
                "premise: the textual reading");
        assertEquals(rows(0, 3), eval("D in [date(\"2020-01-01\"), date(\"2020-01-02\")]", c));
        assertEquals(rows(0, 3),
                eval("date(D) in [date(\"2020-01-01\"), date(\"2020-01-02\")]", c));
        assertEquals(rows(1, 2), eval("D in [time(\"10:00\"), time(\"11:00\")]", c));
        assertEquals(rows(2), eval("D in [\"10:00\", \"11:00\"]", c), "premise: textual");
        assertEquals(rows(2, 3), eval("D in [date(\"2020-01-01\"), time(\"10:00\")]", c));
        assertEquals(rows(2, 3), eval("D in [time(\"10:00\"), date(\"2020-01-01\")]", c));
        assertEquals(rows(2, 3), eval("D in [\"2020-01-01\", \"10:00\"]", c),
                "the mixed lists read as the textual one");
    }

    // ------------------------------------------------------------------
    // Registry tail, quantifiers, group operators
    // ------------------------------------------------------------------


    /**
     * {@code registryAnswerPlan}: a provider-declared BOOLEAN predicate whose value parameter is
     * optional and absent reaches the registry tail without a value operand — the defect is named.
     */
    @Test
    void aPredicateWithoutItsValueOperandIsANamedDefect()
    {
        FunctionDescriptor optionalFirst = new FunctionDescriptor("w6_optional_first",
                List.of(Parameter.optional("x",
                        net.cumba.corej.core.expr.typed.ExprType.Unknown.UNKNOWN)),
                FunctionKind.BOOLEAN, (run, args) -> new BitSet());
        try (RegistryTestSeam.Registration _ = RegistryTestSeam.register(optionalFirst))
        {
            NullPointerException error = assertThrows(NullPointerException.class,
                    () -> eval("w6_optional_first()", ctx(ae(), Map.of())));
            assertEquals("'w6_optional_first' reached the registry tail without a value operand",
                    error.getMessage());
        }
    }


    /**
     * {@code nestedQuantifier}: a quantifier nested at a call's positional argument after a clean
     * one, or at a keyword argument, inside {@code joined(…)} is named in the refusal.
     */
    @Test
    void aQuantifierNestedInACallArgumentIsNamed()
    {
        for (String[] probe : List.of(new String[]
        {
                "any(joined(contains(X, none(joined(Y == \"b\")))))", "any", "none"
        }, new String[]
        {
                "all(joined(contains(X, value=any(joined(Y == \"b\")))))", "all", "any"
        }))
        {
            ExpressionException error = assertThrows(ExpressionException.class,
                    () -> eval(probe[0], ctx(ae(), Map.of())), probe[0]);
            assertTrue(error.getMessage()
                    .endsWith("a quantifier cannot nest inside joined(…): " + probe[1]
                            + "(joined(… " + probe[2] + "(…) …)) — one quantifier folds the"
                            + " record's rows, write the inner condition without " + probe[2]),
                    error.getMessage());
        }
    }


    /**
     * {@code spliceComponents}: a spliced {@code within=$w} of two names is two key components (as
     * the written {@code within=[A, B]}), never one EC-24 coalesce group.
     */
    @Test
    void aSplicedWithinOfTwoNamesIsTwoComponents()
    {
        IDataTable t = RealTables.of("AE").str("USUBJID", "S1", "S1", "S2", "S2")
                .str("GRP", "g1", "g2", "g1", "g1").str("K", "k", "k", "k", "k")
                .str("N", "n1", "n2", "n3", "n4").build();
        EvaluationContext c = ctx(t, Map.of("$w", List.of("USUBJID", "GRP")));
        BitSet written = eval("has_multiple_values_for(N, K, within=[USUBJID, GRP])", c);
        assertEquals(rows(2, 3), written, "premise: (S2, g1) holds n3 and n4");
        assertEquals(rows(0, 1, 2, 3),
                eval("has_multiple_values_for(N, K, within=[[USUBJID, GRP]])", c),
                "premise: the coalesce group reads USUBJID");
        assertEquals(written, eval("has_multiple_values_for(N, K, within=$w)", c));
    }


    /**
     * {@code compileExists}: {@code var_exists(variable_name)} tests the CURSOR variable's
     * presence, never a column literally named {@code variable_name}.
     */
    @Test
    void varExistsOverTheCursorOperandTestsTheCursorVariable()
    {
        assertEquals(rows(0, 1, 2),
                eval("var_exists(variable_name)", ctx(ae(), Map.of("variable_name", "X"))));
        assertEquals(new BitSet(),
                eval("var_exists(variable_name)", ctx(ae(), Map.of("variable_name", "NOPE"))));
        assertEquals(rows(0, 1, 2),
                eval("not var_exists(variable_name)", ctx(ae(), Map.of("variable_name", "NOPE"))));
    }

    // ------------------------------------------------------------------
    // Value reads
    // ------------------------------------------------------------------


    /**
     * {@code substitutedScalarCell}: a {@code ${V}} read of a NUMERIC column hands its cell through
     * (a number), a character column's text as a string.
     */
    @Test
    void aSubstitutedNumericReadIsTheNumericCell()
    {
        IDataTable t = RealTables.of("AE").str("V", "NL", "NL").str("W", "ND", "ND")
                .str("U", "S", "S").lng("NL", 9L, 12L).dbl("ND", 9.5, 12.0).str("S", "9", "x")
                .build();
        EvaluationContext c = ctx(t, Map.of());
        Vector longs = value("${V}", c);
        assertNotNull(longs);
        assertEquals(DataValueType.LONG, longs.value(0).cell().getType());
        assertEquals(9.0, longs.value(0).cell().getValueAsDouble());
        Vector doubles = value("${W}", c);
        assertNotNull(doubles);
        assertEquals(DataValueType.DOUBLE, doubles.value(1).cell().getType());
        assertEquals(12.0, doubles.value(1).cell().getValueAsDouble());
        Vector strings = value("${U}", c);
        assertNotNull(strings);
        assertEquals(DataValueType.STRING, strings.value(0).cell().getType());
        assertEquals(rows(0), eval("${V} < 10", c), "a numeric compare: 9 < 10, 12 is not");
    }


    /**
     * {@code valueRefPlan} / {@code nameRefPlan}: a context list holding a {@code null} element is
     * refused at its birth site, naming the variable.
     */
    @Test
    void aContextListWithANullElementIsRefusedNamingTheVariable()
    {
        Map<String, Object> vars = new HashMap<>();
        vars.put("$l", Arrays.asList("a", null));
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> eval("$l", ctx(ae(), vars)));
        assertTrue(
                error.getMessage()
                        .startsWith("variable $l produced a list with a null element at index 1"),
                error.getMessage());
    }


    /**
     * {@code valueCallPlan}: an all-literal byte count whose {@code encoding} is omitted reads the
     * evaluated table's Encoding — a context read, never constant-folded.
     */
    @Test
    void aLiteralByteCountReadsTheTablesEncoding()
    {
        IDataTable cp = MockTable.of().col("X", "a").metaValue("Encoding", "windows-1252").build();
        IDataTable utf8 = MockTable.of().col("X", "a").metaValue("Encoding", "UTF-8").build();
        assertEquals(rows(0), eval("len(\"é\", \"bytes\") == 1", ctx(cp, Map.of())));
        assertEquals(rows(0), eval("len(\"é\", \"bytes\") == 2", ctx(utf8, Map.of())));
    }


    /**
     * {@code isStaticallyScalar}: a lifted call written with its value as a keyword argument is
     * still a lifted call over that value.
     */
    @Test
    void aKeywordValueArgumentIsStillTheLiftedValue()
    {
        assertEquals(rows(0), eval("lower(upper(x=X)) == \"a\"", ctx(ae(), Map.of())));
    }


    /**
     * {@code materialised}: the binding-hoist memo publishes what the value plan answers — the
     * computed value over an absent column's type default, a broadcast vector as it is. An operand
     * that does not exist ({@code NV11}) publishes nothing: the read is the rule's error.
     */
    @Test
    void theBindingHoistPublishesComputedAndBroadcastVectorsAlike()
    {
        ExpressionResultCache hoist = new ExpressionResultCache();
        EvaluationContext c = EvaluationContext.builder().table(ae()).bindingHoist(hoist).build();
        RuleDefinitionException ex = assertThrows(RuleDefinitionException.class,
                () -> value("upper(Xab)", c), "NV11: an unresolved operand is the rule's error");
        assertTrue(String.valueOf(ex.getMessage()).contains("Xab"), ex::getMessage);
        Vector absent = value("upper(NOSUCHCOL)", c);
        assertNotNull(absent, "an absent column folds to its type default, a real value");
        assertEquals("", absent.value(2).present());
        assertEquals(new BitSet(), eval("upper(NOSUCHCOL) == \"A\"", c));
        Vector folded = value("upper(lower(\"Ab\"))", c);
        assertNotNull(folded);
        assertEquals("AB", folded.value(2).present());
    }

    // ------------------------------------------------------------------
    // Metadata accessors
    // ------------------------------------------------------------------

    /**
     * A {@link MetadataProvider} fake keyed by {@code "domain|variable"} (variable metadata and
     * codelist code maps) and by domain (dataset metadata); everything else is empty.
     */
    private static final class FakeProvider implements MetadataProvider
    {

        final Map<String, Map<String, String>> vars = new HashMap<>();

        final Map<String, Map<String, String>> codeMaps = new HashMap<>();

        final Map<String, Map<String, String>> datasets = new HashMap<>();

        @Override
        public List<String> getCodelistTerms(String codelistCode)
        {
            return List.of();
        }


        @Override
        public List<String> getRequiredVariables(String domain)
        {
            return List.of();
        }


        @Override
        public List<String> getExpectedVariables(String domain)
        {
            return List.of();
        }


        @Override
        public List<String> getColumnOrder(String domain)
        {
            return List.of();
        }


        @Override
        public boolean isDomainCustom(String domain)
        {
            return false;
        }


        @Override
        public Map<String, String> getVariableMetadata(String domain, String variable)
        {
            return vars.getOrDefault(domain + "|" + variable, Map.of());
        }


        @Override
        public List<Map<String, String>> getDomainVariables(String domain)
        {
            return List.of();
        }


        @Override
        public Map<String, String> getDatasetMetadata(String domain)
        {
            return datasets.getOrDefault(domain, Map.of());
        }


        @Override
        public Optional<Boolean> isCodelistExtensible(String codelistName)
        {
            return Optional.empty();
        }


        @Override
        public String getStandard()
        {
            return "sdtmig";
        }


        @Override
        public Map<String, String> getCodelistCodeMap(String domain, String variable)
        {
            return codeMaps.getOrDefault(domain + "|" + variable, Map.of());
        }
    }

    /** P (the primary) joined to J over ID; the resolver knows P, and J only when asked to. */
    private static EvaluationContext joined(@Nullable MetadataProvider define,
            @Nullable MetadataProvider library, boolean resolverKnowsJ)
    {
        IDataTable p = RealTables.of("P").str("ID", "1", "2").str("V", "a", "b").build();
        IDataTable j = RealTables.of("J").str("ID", "1", "3").str("X", "x", "y").build();
        Map<String, IDataTable> byName = new LinkedHashMap<>();
        byName.put("P", p);
        if (resolverKnowsJ)
        {
            byName.put("J", j);
        }
        DatasetResolver resolver = byName::get;
        Map<String, JoinLookup> joins = Map.of("J", ExecCalls.viewLookup(p, "J", j, List.of("ID")));
        return EvaluationContext.builder().table(p).datasetResolver(resolver)
                .mergedView(ExecCalls.joinsView(joins)).ruleId("W6").domainName("P")
                .defineProvider(define).libraryProvider(library).build();
    }


    private static FakeProvider labels(String label)
    {
        FakeProvider f = new FakeProvider();
        f.vars.put("J|X", Map.of("label", label));
        return f;
    }


    /**
     * {@code readJoinedMetadata} / {@code readProviderLevel}: a qualified {@code "J.X"} reads the
     * JOINED dataset's published metadata at the level asked — DEFINE from the define provider
     * (whether or not the study inventory resolves J), LIBRARY from the library, keyed on J's own
     * table, which must resolve.
     */
    @Test
    void aQualifiedAccessorReadsTheJoinedDatasetsMetadataAtItsLevel()
    {
        FakeProvider define = labels("Define X");
        FakeProvider library = labels("Library X");
        Vector d = value("var_label(\"J.X\", \"DEFINE\")", joined(define, library, false));
        assertNotNull(d);
        assertEquals("Define X", d.value(0).present());
        Vector l = value("var_label(\"J.X\", \"LIBRARY\")", joined(define, library, true));
        assertNotNull(l);
        assertEquals("Library X", l.value(0).present());
        Vector unresolved = value("var_label(\"J.X\", \"LIBRARY\")",
                joined(define, library, false));
        assertNotNull(unresolved);
        assertTrue(unresolved.value(0).isMissing(), "J not in the study: missing (D4)");
    }


    /**
     * A qualified LIST accessor ({@code var_codelist_coded_values("J.X")}) reads the joined
     * dataset's published list and answers it as one list value.
     */
    @Test
    void aQualifiedListAccessorAnswersTheJoinedList()
    {
        FakeProvider define = new FakeProvider();
        define.vars.put("J|X", Map.of("codelist_coded_values", "[\"A\",\"B\"]"));
        Vector v = value("var_codelist_coded_values(\"J.X\", \"DEFINE\")",
                joined(define, null, true));
        assertNotNull(v);
        assertEquals(List.of("A", "B"), v.value(0).present());
    }


    /**
     * A literal name led by a dot has no qualifier: {@code var_label(".X")} reads the variable
     * {@code .X} of the dataset under evaluation, never a joined dataset's.
     */
    @Test
    void aDotLedAccessorNameReadsThePrimarysVariable()
    {
        FakeProvider define = new FakeProvider();
        define.vars.put("P|.X", Map.of("label", "Dot X"));
        Vector v = value("var_label(\".X\", \"DEFINE\")", joined(define, null, true));
        assertNotNull(v);
        assertEquals("Dot X", v.value(0).present());
    }


    /**
     * The list accessors' birth-site guard: a provider list with a {@code null} element is refused
     * naming the accessor — on the qualified read and on the computed-name read alike.
     */
    @Test
    void aProviderListWithANullElementIsRefusedNamingTheAccessor()
    {
        FakeProvider define = new FakeProvider();
        define.vars.put("J|X", Map.of("codelist_coded_values", "[\"A\",null]"));
        IllegalStateException qualified = assertThrows(IllegalStateException.class,
                () -> value("var_codelist_coded_values(\"J.X\", \"DEFINE\")",
                        joined(define, null, true)));
        assertTrue(
                qualified.getMessage()
                        .startsWith("list accessor var_codelist_coded_values"
                                + " produced a list with a null element at index 1"),
                qualified.getMessage());
        FakeProvider plain = new FakeProvider();
        plain.vars.put("LB|LBTESTCD", Map.of("codelist_coded_values", "[\"A\",null]"));
        EvaluationContext c = EvaluationContext.builder()
                .table(RealTables.of("LB").str("LBTESTCD", "A").build()).domainName("LB")
                .defineProvider(plain).variables(Map.of("$n", "LBTESTCD")).build();
        IllegalStateException computed = assertThrows(IllegalStateException.class,
                () -> value("var_codelist_coded_values($n, \"DEFINE\")", c));
        assertTrue(
                computed.getMessage()
                        .startsWith("list accessor var_codelist_coded_values"
                                + " produced a list with a null element at index 1"),
                computed.getMessage());
    }


    /**
     * {@code metadataPlan}: {@code var_label(variable_name, …)} names the CURSOR variable; without
     * a cursor it answers a present missing, never no vector.
     */
    @Test
    void anAccessorOverTheCursorOperandReadsTheCursor()
    {
        Vector named = value("var_label(variable_name, \"DATA\")",
                ctx(ae(), Map.of("variable_name", "X")));
        assertNotNull(named);
        assertEquals("X", named.value(0).present());
        Vector none = value("var_label(variable_name, \"DATA\")", ctx(ae(), Map.of()));
        assertNotNull(none, "no cursor: a present missing");
        assertTrue(none.value(0).isMissing());
    }


    /**
     * {@code computedMetadataPlan}: a computed name or dataset that does not exist is the rule's
     * error ({@code NV11}); one that is the computed missing answers a present missing; a present
     * one is read; the cursor beside a computed dataset is read per run, and its absence is a
     * present missing.
     */
    @Test
    void aComputedAccessorReadsItsNameAndDatasetPerRow()
    {
        IDataTable dm = RealTables.of("DM").str("AGE", "30").build();
        DatasetResolver resolver = name -> "DM".equals(name) ? dm : null;
        EvaluationContext c = EvaluationContext.builder().table(ae()).domainName("AE")
                .datasetResolver(resolver)
                .variables(Map.of("$n", "X", "$d", "DM", "variable_name", "AGE")).build();
        for (String e : List.of("var_label($absent, \"DATA\")",
                "var_label(\"AGE\", \"DATA\", dataset=$absent)"))
        {
            RuleDefinitionException ex = assertThrows(RuleDefinitionException.class,
                    () -> value(e, c), "NV11: " + e);
            assertTrue(String.valueOf(ex.getMessage()).contains("$absent"), ex::getMessage);
        }
        Map<String, Object> valueless = new HashMap<>();
        valueless.put("$none", null);
        EvaluationContext withValueless = EvaluationContext.builder().table(ae()).domainName("AE")
                .datasetResolver(resolver).variables(valueless).build();
        Vector noName = value("var_label($none, \"DATA\")", withValueless);
        assertNotNull(noName);
        assertTrue(noName.value(0).isMissing(), "a valueless name: a present missing");
        Vector noDataset = value("var_label(\"AGE\", \"DATA\", dataset=$none)", withValueless);
        assertNotNull(noDataset);
        assertTrue(noDataset.value(0).isMissing(), "a valueless dataset: a present missing");
        Vector byName = value("var_label($n, \"DATA\")", c);
        assertNotNull(byName);
        assertEquals("X", byName.value(0).present());
        Vector byDataset = value("var_label(\"AGE\", \"DATA\", dataset=$d)", c);
        assertNotNull(byDataset);
        assertEquals("AGE", byDataset.value(1).present());
        Vector cursor = value("var_label(varname(), \"DATA\", dataset=$d)", c);
        assertNotNull(cursor);
        assertEquals("AGE", cursor.value(0).present());
        EvaluationContext noCursor = EvaluationContext.builder().table(ae()).domainName("AE")
                .datasetResolver(resolver).variables(Map.of("$d", "DM")).build();
        Vector missing = value("var_label(varname(), \"DATA\", dataset=$d)", noCursor);
        assertNotNull(missing);
        assertTrue(missing.value(0).isMissing());
    }


    /** {@code isStemName}: a {@code *} root followed by at least one character. */
    @Test
    void aStemIsAStarAndAtLeastOneCharacter()
    {
        assertTrue(ExprCompiler.isStemName("*X"));
        assertTrue(ExprCompiler.isStemName("*TEST"));
        assertFalse(ExprCompiler.isStemName("*"));
        assertFalse(ExprCompiler.isStemName("X*"));
        assertFalse(ExprCompiler.isStemName(null));
    }


    /**
     * {@code withoutTemplates}: a Library dataset answer with a {@code null} value is read as it
     * is; a templated value is dropped beside it.
     */
    @Test
    void aLibraryDatasetAnswerWithANullValueKeepsItsOtherKeys()
    {
        FakeProvider library = new FakeProvider();
        Map<String, String> meta = new HashMap<>();
        meta.put("label", null);
        meta.put("className", "EVENTS");
        library.datasets.put("AE", meta);
        EvaluationContext c = EvaluationContext.builder().table(ae()).domainName("AE")
                .libraryProvider(library).build();
        Vector cls = value("ds_class(\"LIBRARY\")", c);
        assertNotNull(cls);
        assertEquals("EVENTS", cls.value(0).present());
        Map<String, String> templated = new HashMap<>(meta);
        templated.put("label", "Supplemental Qualifiers for [domain name]");
        templated.put("datasetStructure", null);
        library.datasets.put("AE", templated);
        Vector label = value("ds_label(\"LIBRARY\")", c);
        assertNotNull(label);
        assertTrue(label.value(0).isMissing(), "a template is never a value");
        Vector kept = value("ds_class(\"LIBRARY\")", c);
        assertNotNull(kept);
        assertEquals("EVENTS", kept.value(0).present());
        // an answer whose ONLY value is templated: the template is still dropped
        library.datasets.put("AE", Map.of("label", "Supplemental Qualifiers for [domain name]"));
        Vector onlyTemplate = value("ds_label(\"LIBRARY\")", c);
        assertNotNull(onlyTemplate);
        assertTrue(onlyTemplate.value(0).isMissing(), "a template is never a value");
    }

    // ------------------------------------------------------------------
    // Code / decode pairs
    // ------------------------------------------------------------------


    /**
     * {@code compileDefineVariableDecodeMatches} / {@code compileLibraryCodePairMatches}: the name
     * slot takes {@code varname()} or nothing — any other operand is refused at compile.
     */
    @Test
    void theCodePairAccessorsTakeTheCursorOrNothing()
    {
        for (String fn : List.of(ExprCompiler.DEFINE_VARIABLE_DECODE_MATCHES,
                ExprCompiler.LIBRARY_CODE_PAIR_MATCHES))
        {
            ExpressionException error = assertThrows(ExpressionException.class,
                    () -> value(fn + "(\"LBTESTCD\")", ctx(ae(), Map.of())));
            assertTrue(error.getMessage().contains(fn + " expects varname() or no argument"),
                    error.getMessage());
            Vector none = value(fn + "()", ctx(ae(), Map.of()));
            assertNotNull(none, fn);
            assertTrue(none.value(0).isMissing(), fn + ": no provider, a present missing");
            Vector cursor = value(fn + "(varname())", ctx(ae(), Map.of()));
            assertNotNull(cursor, fn);
            assertTrue(cursor.value(0).isMissing(), fn);
        }
    }


    /**
     * {@code compileLibraryCodePairMatches}: a split member (domain {@code LB1}, its rows'
     * {@code DOMAIN} {@code LB}) the Library does not publish is read by its CDISC domain.
     */
    @Test
    void aSplitMemberCodePairIsReadByItsDomain()
    {
        FakeProvider library = new FakeProvider();
        library.codeMaps.put("LB|LBTESTCD", Map.of("GLUC", "C1", "HGB", "C2"));
        library.codeMaps.put("LB|LBTEST", Map.of("Glucose", "C1", "Hemoglobin", "C2"));
        IDataTable lb1 = RealTables.of("LB1").str("DOMAIN", "LB", "LB")
                .str("LBTESTCD", "GLUC", "HGB").str("LBTEST", "Glucose", "Glucose").build();
        EvaluationContext c = EvaluationContext.builder().table(lb1).domainName("LB1")
                .libraryProvider(library).variables(Map.of("variable_name", "LBTESTCD")).build();
        Vector v = value(ExprCompiler.LIBRARY_CODE_PAIR_MATCHES + "()", c);
        assertNotNull(v);
        assertEquals(List.of(true, false), List.of(v.value(0).present(), v.value(1).present()));
        FakeProvider direct = new FakeProvider();
        direct.codeMaps.put("LB1|LBTESTCD", Map.of("GLUC", "C1", "HGB", "C2"));
        direct.codeMaps.put("LB1|LBTEST", Map.of("Glucose", "C1", "Hemoglobin", "C2"));
        Vector byMember = value(ExprCompiler.LIBRARY_CODE_PAIR_MATCHES + "()",
                EvaluationContext.builder().table(lb1).domainName("LB1").libraryProvider(direct)
                        .variables(Map.of("variable_name", "LBTESTCD")).build());
        assertNotNull(byMember);
        assertEquals(List.of(true, false),
                List.of(byMember.value(0).present(), byMember.value(1).present()),
                "the member's own answer wins");
    }


    /**
     * {@code resolvePartner}: with no suffix partner, exactly one CONFIRMED candidate is the
     * partner; two are ambiguous — no partner, never a guess.
     */
    @Test
    void twoConfirmedPartnersAreAmbiguous()
    {
        var meta = RealTables.of("QS").str("QSVAL", "x").str("A", "x").str("B", "x").build()
                .getMetaData();
        assertNull(ExprCompiler.resolvePartner("QSVAL", meta,
                candidate -> ExprCompiler.PartnerVerdict.CONFIRMED));
        assertEquals("B",
                ExprCompiler.resolvePartner("QSVAL", meta,
                        candidate -> "B".equals(candidate) ? ExprCompiler.PartnerVerdict.CONFIRMED
                                : ExprCompiler.PartnerVerdict.UNKNOWN));
    }

    // ------------------------------------------------------------------
    // The load-time seam
    // ------------------------------------------------------------------


    /**
     * {@code validateRegistryCall}: a literal at a {@code list<column-reference>} collector is
     * refused; a bare-name list at a lifted parameter is refused on the paths stage A does not
     * walk, and left to stage A where it does; a non-lifted function's list is not this seam's
     * concern.
     */
    @Test
    void theLoaderSeamRefusesWhatStageADoesNotSee()
    {
        ExpressionException literal = assertThrows(ExpressionException.class, () -> ExprCompiler
                .validateRegistryCall((Expr.Call) parse("tuple(A, B, \"C\")"), false));
        assertTrue(literal.getMessage().contains(
                "argument 'columns' of 'tuple' takes a column" + " reference, not the literal C"),
                literal.getMessage());
        RuleDefinitionException names = assertThrows(RuleDefinitionException.class,
                () -> ExprCompiler.validateRegistryCall((Expr.Call) parse("upper([X, Y])"), false));
        assertEquals("[X, Y] is a list of column names; to read their values write values([X, Y])",
                names.getMessage());
        ExprCompiler.validateRegistryCall((Expr.Call) parse("upper([X, Y])"), true);
        ExprCompiler.validateRegistryCall((Expr.Call) parse("concat([X, Y], \"a\")"), false);
        ExprCompiler.validateRegistryCall((Expr.Call) parse("tuple(A, B, C)"), false);
    }

    // ------------------------------------------------------------------
    // Value-level (VLM) accessors over variants of the define-vlm-method fixture
    // ------------------------------------------------------------------


    private static String fixture() throws IOException
    {
        try (InputStream in = ExprCompilerReachTest.class
                .getResourceAsStream("/define/define-vlm-method.xml"))
        {
            assertNotNull(in, "fixture");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }


    private static VlmResolver vlm(String xml) throws IOException
    {
        ODM odm = new DefineXmlParser()
                .parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        VlmResolver r = VlmResolver.from(new OdmDefineXMLProvider(odm).metaDataVersion());
        assertNotNull(r, "the fixture carries value-level metadata");
        return r;
    }


    private static EvaluationContext vlmCtx(IDataTable t, VlmResolver r)
    {
        return EvaluationContext.builder().table(t).datasetResolver(_ -> null).domainName("LB")
                .vlmResolver(r).variables(Map.of("variable_name", "LBSTRESC")).build();
    }


    private static IDataTable lb()
    {
        return MockTable.of().name("LB").col("LBTESTCD", "GLUC", "HGB", "SODIUM", "XXX")
                .col("LBSTRESC", "5.1", "14", "140", "1").build();
    }


    private static @Nullable Object at(String text, EvaluationContext c, int row)
    {
        Vector v = value(text, c);
        assertNotNull(v, text);
        return v.value(row).present();
    }


    /** {@code compileVlmAccessor}: every accessor answers the matched entry's fact (GLUC). */
    @Test
    void everyVlmAccessorAnswersTheMatchedEntry() throws IOException
    {
        EvaluationContext c = vlmCtx(lb(), vlm(fixture()));
        assertEquals("float", at("vlm_data_type(varname())", c, 0));
        assertEquals(5L, at("vlm_length(varname())", c, 0));
        assertEquals("No", at("vlm_mandatory(varname())", c, 0));
        assertEquals(List.of(), at("vlm_codelist_coded_values(varname())", c, 0));
        assertEquals(List.of(), at("vlm_codelist_coded_codes(varname())", c, 0));
        assertEquals(false, at("vlm_has_codelist(varname())", c, 0));
        assertEquals(true, at("vlm_type_conforms(varname())", c, 0));
        assertEquals(true, at("vlm_codelist_extensible(varname())", c, 0));
        assertEquals(2L, at("vlm_value_length(varname())", c, 0));
        assertEquals(true, at("vlm_has_method(varname())", c, 0));
        assertEquals(false, at("vlm_has_comment(varname())", c, 0));
        assertEquals("Derived", at("vlm_origin_type(varname())", c, 0));
        assertEquals("float", at("vlm_data_type(varname())", c, 2), "SODIUM");
    }


    /**
     * PLAN-bugfix-vlm-matcher-missing-ne (re-pinned from
     * {@code anAbsentWhereClauseColumnSatisfiesNoRangeCheck}): an absent where-clause column of the
     * evaluated dataset reads its default {@code ""} (owner ruling BF-Q1 (i)), so a {@code NE}
     * check holds on it.
     */
    @Test
    void anAbsentWhereClauseColumnReadsItsDefault() throws IOException
    {
        String ne = fixture().replace(
                "def:ItemOID=\"IT.LB.LBTESTCD\" Comparator=\"EQ\">\n"
                        + "          <CheckValue>SODIUM",
                "def:ItemOID=\"IT.LB.LBTESTCD\" Comparator=\"NE\">\n"
                        + "          <CheckValue>SODIUM");
        VlmResolver r = vlm(ne);
        EvaluationContext withCode = vlmCtx(lb(), r);
        assertEquals("float", at("vlm_data_type(varname())", withCode, 3),
                "premise: XXX is NE SODIUM, so the SODIUM entry matches it");
        IDataTable noCode = MockTable.of().name("LB").col("LBSTRESC", "5.1", "14").build();
        EvaluationContext c = vlmCtx(noCode, r);
        assertEquals("float", at("vlm_data_type(varname())", c, 0),
                "no LBTESTCD column: it reads \"\", which is NE SODIUM");
        assertEquals(false, at("vlm_has_method(varname())", c, 1),
                "the SODIUM entry, not GLUC's (EQ GLUC does not hold on \"\")");
    }


    /**
     * PLAN-bugfix-vlm-matcher-missing-ne R0 (owner, 2026-11-17: <i>"A condition that is NE or NOT
     * IN should match a missing value"</i>): the engine's cell reader hands a missing where-clause
     * cell to the matcher as a missing value, never as no value — {@code LBTESTCD NE SODIUM}
     * selects a record whose LBTESTCD is missing (control K7).
     */
    @Test
    void aMissingWhereClauseCellMatchesNe() throws IOException
    {
        String ne = fixture().replace(
                "def:ItemOID=\"IT.LB.LBTESTCD\" Comparator=\"EQ\">\n"
                        + "          <CheckValue>SODIUM",
                "def:ItemOID=\"IT.LB.LBTESTCD\" Comparator=\"NE\">\n"
                        + "          <CheckValue>SODIUM");
        IDataTable t = MockTable.of().name("LB").colSasMissing("LBTESTCD", "GLUC", null, "SODIUM")
                .col("LBSTRESC", "5.1", "14", "140").build();
        EvaluationContext c = vlmCtx(t, vlm(ne));
        assertEquals(true, at("vlm_has_method(varname())", c, 0), "premise: GLUC's entry");
        assertEquals("float", at("vlm_data_type(varname())", c, 1),
                "a missing LBTESTCD is NE SODIUM: the SODIUM entry matches");
        assertEquals(false, at("vlm_has_method(varname())", c, 1));
        Vector sodium = value("vlm_data_type(varname())", c);
        assertNotNull(sodium);
        assertTrue(sodium.value(2).isMissing(), "SODIUM is not NE SODIUM: no entry");
    }


    /**
     * PLAN-bugfix-vlm-matcher-missing-ne BF-C7 / R2, the shape of the CDISC MSG define
     * ({@code DSSCAT NE <blank>} beside {@code DSSCAT EQ <blank>}): a text-less {@code CheckValue}
     * is "no value", so {@code EQ <blank>} selects a missing and a blank cell and
     * {@code NE <blank>} a present one; {@code vlm_origin_type} answers the selected entry's
     * origin.
     */
    @Test
    void aTextlessCheckValuePairSelectsByPresence() throws IOException
    {
        String pair = fixture()
                .replace(
                        "def:ItemOID=\"IT.LB.LBTESTCD\" Comparator=\"EQ\">\n"
                                + "          <CheckValue>HGB</CheckValue>",
                        "def:ItemOID=\"IT.LB.LBTESTCD\" Comparator=\"EQ\">\n"
                                + "          <CheckValue></CheckValue>")
                .replace(
                        "def:ItemOID=\"IT.LB.LBTESTCD\" Comparator=\"EQ\">\n"
                                + "          <CheckValue>SODIUM</CheckValue>",
                        "def:ItemOID=\"IT.LB.LBTESTCD\" Comparator=\"NE\">\n"
                                + "          <CheckValue/>");
        assertTrue(pair.contains("<CheckValue></CheckValue>") && pair.contains("<CheckValue/>"),
                "both edits applied");
        IDataTable t = MockTable.of().name("LB").colSasMissing("LBTESTCD", "GLUC", null, "", "X")
                .col("LBSTRESC", "5.1", "14", "1", "2").build();
        EvaluationContext c = vlmCtx(t, vlm(pair));
        assertEquals("Derived", at("vlm_origin_type(varname())", c, 0), "premise: GLUC");
        assertEquals("Collected", at("vlm_origin_type(varname())", c, 1),
                "a missing LBTESTCD selects the EQ <blank> entry (HGB, @Origin Collected)");
        assertEquals("Collected", at("vlm_origin_type(varname())", c, 2),
                "a blank LBTESTCD selects it too");
        assertEquals(false, at("vlm_has_comment(varname())", c, 3),
                "a present LBTESTCD selects the NE <blank> entry (SODIUM, no comment)");
        assertEquals(true, at("vlm_has_comment(varname())", c, 1), "HGB carries the comment");
    }


    /**
     * {@code vlmValueLength}: a matched entry whose ItemDef is not declared has no data type, so
     * its length is not measured — the computed missing, never 0.
     */
    @Test
    void aMatchedEntryWithoutADataTypeHasNoLength() throws IOException
    {
        String undeclared = fixture().replace(
                "<ItemRef ItemOID=\"IT.LB.LBSTRESC.SODIUM\" OrderNumber=\"3\"",
                "<ItemRef ItemOID=\"IT.LB.LBSTRESC.NOPE\" OrderNumber=\"3\"");
        EvaluationContext c = vlmCtx(lb(), vlm(undeclared));
        assertEquals(false, at("vlm_has_method(varname())", c, 2),
                "premise: the SODIUM row matches the undeclared entry");
        Vector v = value("vlm_value_length(varname())", c);
        assertNotNull(v);
        assertTrue(v.value(2).isMissing(), "no data type: the length is not measured");
        assertEquals(new BitSet(), eval("vlm_value_length(varname()) == 0", c));
    }

    // ------------------------------------------------------------------
    // CJ-2 W7: boundaries — a first column, a zero, an SPI-shaped descriptor
    // ------------------------------------------------------------------


    /**
     * The VLM target column is found at ANY index, the first included (Pack CJ-2 W7, the BOUND row
     * of {@code vlmValueLengthCell}): with LBSTRESC as column 0, GLUC's float {@code 5.1} measures
     * 2, exactly as with LBSTRESC second.
     */
    @Test
    void theVlmTargetColumnMayBeTheFirstColumn() throws IOException
    {
        IDataTable first = MockTable.of().name("LB").col("LBSTRESC", "5.1", "14", "140", "1")
                .col("LBTESTCD", "GLUC", "HGB", "SODIUM", "XXX").build();
        Object second = at("vlm_value_length(varname())", vlmCtx(lb(), vlm(fixture())), 0);
        assertEquals(2L, second);
        assertEquals(second, at("vlm_value_length(varname())", vlmCtx(first, vlm(fixture())), 0));
    }


    /**
     * {@code column_series_metadata}'s {@code min_length} is a NON-NEGATIVE integer literal: 0
     * loads, -1 is the load error (Pack CJ-2 W7, the BOUND row of
     * {@code rejectScalarFunctionArguments}).
     */
    @Test
    void aZeroMinLengthLoads()
    {
        ExprCompiler.validateRegistryCall((Expr.Call) parse(
                "column_series_metadata(\"COVAL\", name_pattern=\"^COVAL\\\\d+$\", min_length=0)"),
                false);
        ExpressionException e = assertThrows(ExpressionException.class,
                () -> ExprCompiler.validateRegistryCall((Expr.Call) parse(
                        "column_series_metadata(\"COVAL\", name_pattern=\"^COVAL\\\\d+$\","
                                + " min_length=-1)"),
                        false));
        assertTrue(e.getMessage().contains("takes a non-negative integer literal"), e.getMessage());
    }

    /** A planted level-scoped function: records the levels it is bound to, answers every row. */
    private record LevelRecording(
            List<String> seen) implements net.cumba.corej.core.exec.DictionaryFunctions.LevelScoped
    {

        @Override
        public Object apply(EvalRun run, List<Vector> args)
        {
            return atLevels(null, null).apply(run, args);
        }


        @Override
        public EvalFunction atLevels(@Nullable String childLevel, @Nullable String parentLevel)
        {
            return (run, _) ->
            {
                seen.add(childLevel + ">" + parentLevel);
                BitSet all = new BitSet();
                all.set(0, run.rowCount());
                return all;
            };
        }
    }

    /**
     * Two columns are enough to bind a level-scoped function's levels (Pack CJ-2 W7, the BOUND row
     * of {@code hierarchyLevelsBound}; reachable through the public {@code FunctionProvider} SPI,
     * as W6's {@code registryAnswerPlan} row): a planted two-parameter level-scoped predicate is
     * bound to the levels of its two columns.
     */
    @Test
    void aTwoColumnLevelScopedFunctionIsBoundToItsLevels()
    {
        FunctionDescriptor hierarchy = FunctionRegistry
                .descriptor(net.cumba.corej.core.exec.DictionaryFunctions.HIERARCHY);
        assertNotNull(hierarchy);
        List<String> seen = new java.util.ArrayList<>();
        FunctionDescriptor probe = new FunctionDescriptor("w7d_two_level_probe",
                hierarchy.parameters().subList(0, 2), FunctionKind.BOOLEAN,
                new LevelRecording(seen));
        try (var _ = RegistryTestSeam.register(probe))
        {
            IDataTable t = MockTable.of().name("QQ").col("QQHLT", "H", "I").col("QQSOC", "S", "T")
                    .build();
            BitSet answered = ExprCompiler.compile(parse("w7d_two_level_probe(QQHLT, QQSOC)"))
                    .evaluate(EvalRun.fullRange(EvaluationContext.builder().table(t)
                            .evaluationDomain(Domain.ROW).build()));
            assertEquals(2, answered.cardinality());
            assertEquals(List.of("HLT>SOC"), seen, "bound to the levels of its columns");
        }
    }


    /**
     * A list literal past a BOOLEAN predicate's declared parameters is no list-typed parameter's
     * literal (Pack CJ-2 W7, the BOUND row of {@code isListLiteralAtListParameter}; reachable
     * through the SPI with a collector predicate): it keeps the scalar refusal of a list literal.
     */
    @Test
    void aListLiteralPastACollectorPredicatesParametersKeepsTheScalarRefusal()
    {
        FunctionDescriptor probe = new FunctionDescriptor("w7d_collector_probe", List.of(
                Parameter.required("x", net.cumba.corej.core.expr.typed.ExprType.Unknown.UNKNOWN),
                Parameter.collector("more",
                        new net.cumba.corej.core.expr.typed.ExprType.ListOf(
                                net.cumba.corej.core.expr.typed.ExprType.Unknown.UNKNOWN))),
                FunctionKind.BOOLEAN, (run, args) -> new BitSet());
        try (var _ = RegistryTestSeam.register(probe))
        {
            ExpressionException e = assertThrows(ExpressionException.class,
                    () -> eval("w7d_collector_probe(X, \"b\", [\"a\"])", ctx(ae(), Map.of())));
            assertTrue(e.getMessage().endsWith("a list literal is not a scalar operand"),
                    e.getMessage());
        }
    }
}
