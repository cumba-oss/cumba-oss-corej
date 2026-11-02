package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import net.cumba.corej.core.exec.BindingValue;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.ExpressionResultCache;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.RealTables;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.RuleDefinitionException;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.metadata.DefineMetadataListCodec;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.datatable.ColumnContent;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The CONTENT of what {@link ExprCompiler}'s plans answer (Pack CJ-2 W5, the RETVAL / BOOLRET /
 * SIDEFX survivors): each test asserts the exact verdict or the exact vector a plan returns, where
 * the earlier tests reached the plan but read only its emptiness or nothing at all. Compiled
 * directly ({@link NativeExprEvaluator#evaluate}, {@link ExprCompiler#evaluateValueExpression})
 * over a three-row table.
 */
class ExprCompilerResultContentTest
{

    /**
     * Three AE rows. {@code Xab} (mixed case, so never a foldable column name) and {@code $absent}
     * (absent from the context) are the two operands that do not exist — the rule's error
     * ({@code NV11}); {@code $none} is a context key with no value, the computed missing.
     */
    private static EvaluationContext ctx()
    {
        Map<String, Object> variables = new HashMap<>(
                Map.of("$set", List.of("x"), "$s", List.of("2020-01-01"), "$d", "AE"));
        variables.put("$none", null);
        return EvaluationContext.builder()
                .table(RealTables.of("AE").str("USUBJID", "S1", "S1", "S2").str("X", "abc", "", "a")
                        .str("Y", "b", "b", "c").str("D", "2020-01-01", "2020-01-02", "")
                        .str("W", "W1", "", "W1")
                        .dbl("N", 1.0, 2.0, MissingValue.MIS_UNKNOWN.asDouble()).build())
                .variables(variables).build();
    }


    private static BitSet eval(String text, EvaluationContext ctx)
    {
        return NativeExprEvaluator.evaluate(CheckExpressionParser.parse(text), ctx);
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


    private static Vector value(String text, EvaluationContext ctx)
    {
        return ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse(text), ctx);
    }

    // ------------------------------------------------------------------
    // An operand that does not exist is the rule's error (NV11), in every arm
    // ------------------------------------------------------------------


    /**
     * ⭐ {@code NV11} (owner, 2026-11-02): an operand that does not exist is a load error, never an
     * answer. Every plan used to carry a {@code v == null} early-out that answered the EMPTY
     * verdict for such an operand; no plan sees "no vector" any more — the operand's read ERRORS
     * the rule, naming it, whatever the arm. One expression per arm, named by the plan it reaches.
     */
    static Stream<String> unresolvedOperands()
    {
        return Stream.of(
                // compileCaseInsensitiveEquality, both polarities
                "equalsIgnoreCase($absent, \"x\")", "not equalsIgnoreCase($absent, \"x\")",
                // compileRegex
                "$absent =~ /a/",
                // decidePerRow (a $ probe is decided per row)
                "$absent in [\"A\"]",
                // compileMembershipAsWritten: the VLM accessor, the list accessor, the numeric
                // list, the date and time literal sets and the textual tail
                "Xab in vlm_codelist_coded_values(variable_name)",
                "Xab in var_codelist_coded_values(\"LIBRARY\")", "Xab in [1, 2]",
                "Xab in [date(\"2020-01-01\")]", "Xab in [time(\"10:00\")]", "Xab in [\"A\"]",
                // compileTupleMembership
                "tuple(Xab, Yab) in $set",
                // temporalValueSetMembership: no probe, then no member vector
                "date(Xab) in $s", "date(D) in split_by(Xab, \",\")",
                // temporalListMembership: no probe, then no member vector
                "date(values([Xab])) in [date(\"2020-01-01\")]",
                "date(values([D])) in split_by(Xab, \",\")",
                // wildcardMembershipPlan
                "Xab in E${*}",
                // compileDate / compileTime / compileDuration / compileDatePart
                "date(Xab) < date(\"2020-01-01\")", "time(Xab) < time(\"10:00\")",
                "duration(Xab) < duration(\"P1D\")", "date_part(Xab) == \"2020\"",
                // the registry tail (compileBoolCallPlan's null verdict)
                "contains(Xab, \"a\")",
                // compileStringPart
                "does_not_equal_string_part(Xab, Y, regex=\"(.)\")",
                // compileComputedExists over a computed name that does not exist
                "var_exists(Xab ~ /a/b/)");
    }


    @ParameterizedTest
    @MethodSource("unresolvedOperands")
    void anOperandThatDoesNotExistIsTheRulesError(String text)
    {
        String operand = text.contains("$absent") ? "$absent" : "Xab";
        RuleDefinitionException ex = assertThrows(RuleDefinitionException.class,
                () -> eval(text, ctx()), () -> "NV11: " + text);
        assertTrue(String.valueOf(ex.getMessage()).contains(operand),
                () -> text + " must name " + operand + ": " + ex.getMessage());
    }


    /**
     * {@code compileNotContainsAll} over an absent {@code $}-source, both required shapes (a
     * literal list, a binding): the source arm errors the rule naming the source ({@code NV11}), as
     * every other arm above does — it answered no row before ({@code SourceKind.BINDING}).
     */
    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings =
    {
            "not contains_all($absent, [\"A\"])", "not contains_all($absent, $set)"
    })
    void aNotContainsAllOverAnAbsentSourceIsTheRulesError(String text)
    {
        RuleDefinitionException ex = assertThrows(RuleDefinitionException.class,
                () -> eval(text, ctx()), text);
        assertTrue(String.valueOf(ex.getMessage()).contains("$absent"), ex.getMessage());
    }


    /**
     * {@code compileStringPart}: a row whose value operand is missing (a {@code $} key with no
     * value) makes no decision — the string-part comparison never fires on it, though the name
     * operand is present. A value operand that does not exist is the rule's error ({@code NV11}).
     */
    @Test
    void aMissingStringPartValueDecidesNothing()
    {
        assertEquals(new BitSet(),
                eval("does_not_equal_string_part(X, $none, regex=\"(.)\")", ctx()));
        assertTrue(
                String.valueOf(assertThrows(RuleDefinitionException.class,
                        () -> eval("does_not_equal_string_part(X, $absent, regex=\"(.)\")", ctx()))
                                .getMessage())
                        .contains("$absent"),
                "NV11: an absent value operand errors");
        assertEquals(rows(0, 1, 2), eval("does_not_equal_string_part(X, Y, regex=\"(.)\")", ctx()),
                "the same call with a present value fires");
    }

    // ------------------------------------------------------------------
    // Membership answers
    // ------------------------------------------------------------------


    /**
     * {@code temporalListMembership}: a list probe against a {@code $}-name that is no compiled
     * binding reads the context value's members — row 0's date is one of them.
     */
    @Test
    void aTemporalListProbeReadsAPlainContextList()
    {
        assertEquals(rows(0), eval("date(values([D])) in $s", ctx()));
    }


    /**
     * {@code setTerm} / {@code caseFoldOf}: a {@code lower("…")} member is folded to LOWER case
     * ({@code upper} to upper), so {@code "abc"} is a member of {@code [lower("ABC")]}.
     */
    @Test
    void aLowerMemberIsFoldedToLowerCase()
    {
        assertEquals(rows(0), eval("X in [lower(\"ABC\")]", ctx()));
        assertEquals(rows(1, 2), eval("X not in [lower(\"ABC\")]", ctx()));
        assertEquals(new BitSet(), eval("X in [upper(\"abc\")]", ctx()),
                "upper folds to upper case: ABC, no member of the lower-case X");
    }


    /**
     * {@code isAllStringList}: only a NON-EMPTY list of string literals states the character
     * expectation the Phase 3 gate holds a probe to — a numeric column against an empty list or a
     * list of booleans is no column-type error.
     */
    @Test
    void onlyANonEmptyStringListGatesTheProbe()
    {
        assertEquals(new BitSet(), eval("N in []", ctx()));
        assertEquals(rows(0, 1, 2), eval("N not in []", ctx()), "an empty list holds nothing");
        assertEquals(new BitSet(), eval("N in [true]", ctx()));
        assertThrows(ColumnTypeMismatchException.class, () -> eval("N in [\"1\"]", ctx()),
                "the string list does gate the numeric probe");
    }


    /**
     * {@code literalMembers}: a single literal on the right is the one-member set of its text.
     */
    @Test
    void aSingleLiteralIsAOneMemberSet()
    {
        assertEquals(rows(0), eval("X in \"abc\"", ctx()));
        assertEquals(rows(1, 2), eval("X not in \"abc\"", ctx()));
    }


    /**
     * {@code isValueReadMemberSource}: a {@code ${*}} wildcard is not a value-read member source —
     * a temporal probe against it stays the textual per-row wildcard read (Q3), so row 0's date is
     * a member of its own row's {@code E1}.
     */
    @Test
    void aTemporalProbeAgainstAWildcardStaysTheWildcardRead()
    {
        EvaluationContext e1 = EvaluationContext.builder().table(RealTables.of("AE")
                .str("D", "2020-01-01", "2020-01-02").str("E1", "2020-01-01", "2020-01-05").build())
                .build();
        assertEquals(rows(0), eval("date(D) in E${*}", e1));
        assertEquals(rows(1), eval("date(D) not in E${*}", e1));
    }


    /**
     * {@code compileMembership}: a {@code $}-name bound to a LIST LITERAL is membership against
     * that literal. The literal carries a fresh member per run, so the per-expression plan cache is
     * missed and the substituted plan is compiled here.
     */
    @Test
    void aBindingHoldingAListLiteralIsMembershipInTheLiteral()
    {
        String fresh = "u" + UUID.randomUUID();
        EvaluationContext lb = EvaluationContext.builder().table(ctx().getTable())
                .variables(Map.of("$lb",
                        new BindingValue(new CompiledBinding("$lb",
                                CheckExpressionParser.parse("[\"abc\", \"" + fresh + "\"]"),
                                List.of(), null))))
                .build();
        assertEquals(rows(0), eval("X in $lb", lb));
    }


    /**
     * {@code decidePerRow}: a dynamic probe holding a list on some rows and a scalar on others
     * decides its scalar rows by the scalar arms only. Row 1 holds the text {@code "1.0"}, which
     * the numeric list's scalar arm parses to a member (D2), while the element-wise half would read
     * its text — so {@code not in} does not fire on row 1.
     */
    @Test
    void aMixedDynamicProbeDecidesItsScalarRowsByTheScalarArm()
    {
        IDataTable mixed = RealTables.of("AE").str("X", "abc", null, "a,b")
                .str("S", "9", "1.0", "9").build();
        EvaluationContext c = EvaluationContext.builder().table(mixed)
                .variables(Map.of("$m",
                        new BindingValue(new CompiledBinding("$m",
                                CheckExpressionParser.parse("coalesce(split_by(X, \",\"), S)"),
                                List.of(), Domain.ROW))))
                .build();
        assertEquals(rows(0, 2), eval("$m not in [1]", c));
        assertEquals(rows(1), eval("$m in [1]", c));
    }


    /**
     * Typed-number terminal review LOW-2 (TN-4): a dynamic probe's number row against a string list
     * answers as the language spec renders a number — plain notation, {@code str(3.0)} is
     * {@code "3"} (SPEC-typed-expression-engine §1.2, settled {@code SVY OQ4}) — so the member
     * {@code "3"} matches a {@code 3.0} row, and the list rows decide element-wise (D81d).
     */
    @Test
    void aDynamicProbesNumberRowIsKeyedAsTheSpecRendersANumber()
    {
        IDataTable mixed = RealTables.of("AE").str("X", "a,3", null, "b").dbl("N", 1.0, 3.0, 2.0)
                .build();
        EvaluationContext c = EvaluationContext.builder().table(mixed)
                .variables(Map.of("$m",
                        new BindingValue(new CompiledBinding("$m",
                                CheckExpressionParser.parse("coalesce(split_by(X, \",\"), N)"),
                                List.of(), Domain.ROW))))
                .build();
        assertEquals(rows(0, 1), eval("$m in [\"3\"]", c));
        assertEquals(rows(2), eval("$m not in [\"3\"]", c));
    }


    /** {@code vlmListMembership}: no value-level list vector decides no row, either polarity. */
    @Test
    void noValueLevelListDecidesNoRow()
    {
        assertEquals(new BitSet(),
                ExprCompiler.vlmListMembership(ConstVector.of("a"), null, 2, true, false));
        assertEquals(new BitSet(),
                ExprCompiler.vlmListMembership(ConstVector.of("a"), null, 2, false, false));
    }

    // ------------------------------------------------------------------
    // Negations, refusals, small predicates
    // ------------------------------------------------------------------


    /**
     * {@code compileNegativeGroupOperator}: {@code not present_on_multiple_rows_within} is the
     * NEGATIVE group semantics, never the structural flip of the positive — row 1, whose within key
     * is missing, is in no group and is not flagged.
     */
    @Test
    void theNegatedMultipleRowsWithinIsTheNegativeSemanticsNotAFlip()
    {
        assertEquals(new BitSet(), eval("present_on_multiple_rows_within(Y, within=W)", ctx()));
        assertEquals(rows(0, 2), eval("not present_on_multiple_rows_within(Y, within=W)", ctx()));
    }


    /**
     * {@code nestedQuantifierIn}: a quantifier nested in an {@code and} inside {@code joined(…)} is
     * named in the refusal.
     */
    @Test
    void aQuantifierNestedInAConjunctionIsNamed()
    {
        ExpressionException error = assertThrows(ExpressionException.class,
                () -> eval("any(joined(X == \"a\" and any(joined(Y == \"b\"))))", ctx()));
        assertTrue(error.getMessage().endsWith("a quantifier cannot nest inside joined(…):"
                + " any(joined(… any(…) …)) — one quantifier folds the record's rows, write the"
                + " inner condition without any"), error.getMessage());
    }


    /**
     * {@code isListLiteralAtListParameter}: a list literal at a parameter that is NOT declared a
     * list keeps its refusal — it never reaches the scalar kernel as a rendered text.
     */
    @Test
    void aListLiteralAtAnUntypedParameterIsRefused()
    {
        ExpressionException error = assertThrows(ExpressionException.class,
                () -> eval("contains(X, [\"a\"])", ctx()));
        assertTrue(error.getMessage().endsWith("a list literal is not a scalar operand"),
                error.getMessage());
    }


    /**
     * {@code spelled}: an operand the printer cannot print is named "a computed expression" — the
     * refusal text never throws.
     */
    @Test
    void anUnprintableOperandIsNamedAComputedExpression()
    {
        assertEquals(
                "contains_all's source list must be a column, a $-binding or a list, not"
                        + " a computed expression",
                ExprCompiler.setSourceRefusal(new Expr.Call("contains_all",
                        List.of(new Expr.Lit(Expr.LitKind.NUMBER, "not a number")), Map.of())));
    }


    /**
     * {@code isDurationCarrier}: a {@code $}-alias chain that never reaches
     * {@code duration_between(…)} — here a cycle — is no carrier; a chain that does reach it is.
     */
    @Test
    void aBindingCycleIsNoDurationCarrier()
    {
        Map<String, Object> cycle = Map.of("$a", alias("$a", "$b"), "$b", alias("$b", "$a"));
        EvaluationContext cyclic = EvaluationContext.builder().table(ctx().getTable())
                .variables(cycle).build();
        assertFalse(ExprCompiler.isDurationCarrier(CheckExpressionParser.parse("duration($a)"),
                cyclic));
        EvaluationContext chained = EvaluationContext.builder().table(ctx().getTable())
                .variables(Map.of("$a", alias("$a", "$b"), "$b",
                        new BindingValue(new CompiledBinding("$b",
                                CheckExpressionParser.parse("duration_between(D, D)"), List.of(),
                                null))))
                .build();
        assertTrue(ExprCompiler.isDurationCarrier(CheckExpressionParser.parse("duration($a)"),
                chained));
    }


    private static BindingValue alias(String name, String target)
    {
        return new BindingValue(
                new CompiledBinding(name, CheckExpressionParser.parse(target), List.of(), null));
    }


    /** {@code joinedColumnContent}: a joined column over no row is {@code NO_ROWS}. */
    @Test
    void aJoinedColumnOverNoRowIsNoRows()
    {
        assertSame(ColumnContent.NO_ROWS, ExprCompiler.joinedColumnContent(ConstVector.of("a"), 0));
    }

    // ------------------------------------------------------------------
    // Value plans: the vector's content
    // ------------------------------------------------------------------


    /**
     * {@code valueRefPlan}: a value-position {@code $} key with no value broadcasts a MISSING value
     * — a present operand, so {@code !=} fires on every present left value. A {@code $}-name that
     * is no key and a non-foldable bare word do not exist: the rule's error ({@code NV11}), never a
     * vector of missings.
     */
    @Test
    void aValuelessValueOperandIsAMissingValueAndAnAbsentOneIsTheRulesError()
    {
        assertEquals(rows(0, 1, 2), eval("X != $none", ctx()));
        assertEquals(new BitSet(), eval("X == $none", ctx()));
        for (String[] e : List.of(new String[]
        {
                "X != $absent", "$absent"
        }, new String[]
        {
                "X == $absent", "$absent"
        }, new String[]
        {
                "X != Xab", "Xab"
        }))
        {
            RuleDefinitionException ex = assertThrows(RuleDefinitionException.class,
                    () -> eval(e[0], ctx()), "NV11: " + e[0]);
            assertTrue(String.valueOf(ex.getMessage()).contains(e[1]), ex::getMessage);
        }
    }


    /**
     * {@code valueRefPlan}'s EC-43 fold: an absent column on the RIGHT is the present {@code ""}
     * (row 1's blank X equals it), and the fold is noted on the context.
     */
    @Test
    void anAbsentValueColumnFoldsAndIsNoted()
    {
        EvaluationContext c = ctx();
        assertEquals(rows(1), eval("X == ABSCOL", c));
        assertEquals(Set.of("ABSCOL"), Set.copyOf(c.getAbsentColumnFolds()));
    }


    /**
     * {@code substitute}: a missing subject is handed through as ITS OWN cell — a {@code .A} stays
     * {@code .A}, never the plain missing.
     */
    @Test
    void aSubstitutionHandsAMissingSubjectThroughWithItsIdentity()
    {
        EvaluationContext c = EvaluationContext.builder().table(RealTables.of("AE")
                .dbl("A", MissingValue.MIS_A.asDouble(), MissingValue.MIS_A.asDouble()).build())
                .build();
        Vector v = value("A ~ /a/b/", c);
        assertNotNull(v);
        assertEquals(MissingValue.MIS_A, v.value(0).missing());
        assertEquals(MissingValue.MIS_A, v.value(1).missing());
    }


    /**
     * {@code substitutedScalarCell}: a {@code ${…}} operand whose per-row name is no column and not
     * even a foldable column name (the driver's lower-case text) is the computed missing on that
     * row — a typed cell, never no cell.
     */
    @Test
    void aSubstitutedNameThatIsNoColumnIsTheComputedMissing()
    {
        Vector v = value("Z${X}", ctx());
        assertNotNull(v);
        assertEquals(MissingValue.MIS, v.value(0).missing(), "Zabc");
        assertEquals(MissingValue.MIS, v.value(2).missing(), "Za");
    }


    /**
     * The registry tail's collector arguments ({@code tuple}'s fourth component, beyond the
     * descriptor's parameters) are per-row values, never a once-per-call flag.
     */
    @Test
    void aCollectorArgumentBeyondTheParametersIsReadPerRow()
    {
        Vector v = value("tuple(X, Y, D, W)", ctx());
        assertNotNull(v);
        assertEquals(List.of("abc", "b", "2020-01-01", "W1"), v.value(0).resolved());
        assertEquals(List.of("", "b", "2020-01-02", ""), v.value(1).resolved());
        assertEquals(List.of("a", "c", "", "W1"), v.value(2).resolved());
    }


    /**
     * {@code cachedValue}: under a binding hoist a pure value call is computed once into the hoist
     * and its vector is what the reader gets.
     */
    @Test
    void aHoistedValueIsTheComputedVector()
    {
        ExpressionResultCache hoist = new ExpressionResultCache();
        EvaluationContext c = EvaluationContext.builder().table(ctx().getTable())
                .bindingHoist(hoist).build();
        Vector v = value("upper(X)", c);
        assertNotNull(v);
        assertEquals(List.of("ABC", "", "A"),
                List.of(v.value(0).resolved(), v.value(1).resolved(), v.value(2).resolved()));
        assertSame(v, value("upper(X)", c), "the second reader is served the hoisted vector");
    }


    /**
     * {@code metadataPlan} / {@code computedMetadataPlan}: a cursor accessor with no
     * {@code variable_name} in the context answers a present MISSING value, never no vector.
     */
    @Test
    void aCursorAccessorWithoutACursorIsAMissingValue()
    {
        for (String text : List.of("var_label(\"DEFINE\")", "var_label(\"DATA\", dataset=$d)"))
        {
            Vector v = value(text, ctx());
            assertNotNull(v, text);
            assertTrue(v.value(0).isMissing(), text);
        }
    }

    // ------------------------------------------------------------------
    // The code / decode accessors over a Define-XML and a Library fake
    // ------------------------------------------------------------------

    /**
     * A provider fake: {@code vars} answers {@code getVariableMetadata}, {@code codeMaps}
     * {@code getCodelistCodeMap}, by variable name; everything else is empty.
     */
    private static final class FakeProvider implements MetadataProvider
    {

        private final Map<String, Map<String, String>> vars;

        private final Map<String, Map<String, String>> codeMaps;

        FakeProvider(Map<String, Map<String, String>> aVars,
                Map<String, Map<String, String>> aCodeMaps)
        {
            vars = aVars;
            codeMaps = aCodeMaps;
        }


        @Override
        public List<String> getCodelistTerms(String codelistCode)
        {
            return List.of();
        }


        @Override
        public List<String> getCodelistAttribute(String aCtPackageId, String aCtAttribute)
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
            return vars.getOrDefault(variable, Map.of());
        }


        @Override
        public List<Map<String, String>> getDomainVariables(String domain)
        {
            return List.of();
        }


        @Override
        public Map<String, String> getDatasetMetadata(String domain)
        {
            return Map.of();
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
            return codeMaps.getOrDefault(variable, Map.of());
        }
    }

    private static final FakeProvider NOTHING = new FakeProvider(Map.of(), Map.of());

    /** LBTESTCD's Define-XML codelist: GLUC decodes to Glucose; its coded values. */
    private static final FakeProvider DEFINE_DECODES = new FakeProvider(Map.of("LBTESTCD",
            Map.of("codelist_code_decode",
                    DefineMetadataListCodec.encodeStringMap(Map.of("GLUC", "Glucose")),
                    "codelist_coded_values", "[\"GLUC\",\"HGB\"]")),
            Map.of());

    /** A Library whose LBTESTCD and LBTEST codelists publish {@code testConcepts}. */
    private static FakeProvider library(Map<String, String> testConcepts)
    {
        return new FakeProvider(Map.of(),
                Map.of("LBTESTCD", Map.of("GLUC", "C1", "HGB", "C2"), "LBTEST", testConcepts));
    }


    private static IDataTable lb(boolean withDecodeColumn)
    {
        RealTables t = RealTables.of("LB").str("USUBJID", "S1", "S2").str("LBTESTCD", "GLUC",
                "HGB");
        return (withDecodeColumn ? t.str("LBTEST", "Glucose", "Hemo") : t).build();
    }


    private static EvaluationContext lbCtx(IDataTable table, @Nullable MetadataProvider define,
            @Nullable MetadataProvider lib)
    {
        return EvaluationContext.builder().table(table).domainName("LB").defineProvider(define)
                .libraryProvider(lib)
                .variables(Map.of("variable_name", "LBTESTCD", "$n", "LBTESTCD")).build();
    }


    private static void assertMissingEverywhere(String text, EvaluationContext c)
    {
        Vector v = value(text, c);
        assertNotNull(v, text);
        assertInstanceOf(ConstVector.class, v, text);
        assertTrue(v.value(0).isMissing() && v.value(1).isMissing(), text);
    }


    /**
     * The three paired code / decode accessors answer a present MISSING value — never no vector —
     * on every early-out: no provider, no code-decode codelist, no decode partner.
     */
    @Test
    void theCodeDecodeAccessorsAnswerMissingOnEveryEarlyOut()
    {
        String define = "define_variable_decode_matches()";
        assertMissingEverywhere(define, lbCtx(lb(true), null, null));
        assertMissingEverywhere(define, lbCtx(lb(true), NOTHING, null));
        assertMissingEverywhere(define, lbCtx(lb(false), DEFINE_DECODES, null));
        String decode = "codelist_decode(\"LBTESTCD\")";
        assertMissingEverywhere(decode, lbCtx(lb(true), null, null));
        assertMissingEverywhere(decode, lbCtx(lb(true), NOTHING, null));
        String pair = "library_variable_code_pair_matches()";
        assertMissingEverywhere(pair, lbCtx(lb(true), null, null));
        assertMissingEverywhere(pair, lbCtx(lb(true), null, NOTHING));
        assertMissingEverywhere(pair, lbCtx(lb(false), null, library(Map.of())));
    }


    /**
     * {@code library_variable_code_pair_matches}: the suffix candidate LBTEST is the partner only
     * when its Library codelist publishes the code variable's concepts — a candidate with other
     * concepts is REJECTED, so there is no partner and the answer is missing.
     */
    @Test
    void theLibraryPartnerMustPublishTheSameConcepts()
    {
        assertMissingEverywhere("library_variable_code_pair_matches()",
                lbCtx(lb(true), null, library(Map.of("Glucose", "C9", "Hemo", "C8"))));
        Vector confirmed = value("library_variable_code_pair_matches()",
                lbCtx(lb(true), null, library(Map.of("Glucose", "C1", "Hemo", "C2"))));
        assertNotNull(confirmed);
        assertEquals(List.of(true, true),
                List.of(confirmed.value(0).resolved(), confirmed.value(1).resolved()));
    }


    /**
     * {@code define_variable_decode_matches}: with the suffix partner present, the row's decode is
     * compared — GLUC's Glucose matches; HGB has no decode in the codelist and answers missing.
     */
    @Test
    void theDefineDecodeIsComparedPerRow()
    {
        Vector v = value("define_variable_decode_matches()", lbCtx(lb(true), DEFINE_DECODES, null));
        assertNotNull(v);
        assertEquals(true, v.value(0).resolved());
        assertTrue(v.value(1).isMissing());
    }


    /**
     * {@code providerRead}: a list accessor read under a computed name answers the decoded list.
     */
    @Test
    void aComputedNameListAccessorAnswersTheDecodedList()
    {
        Vector v = value("var_codelist_coded_values($n, \"DEFINE\")",
                lbCtx(lb(true), DEFINE_DECODES, null));
        assertNotNull(v);
        assertEquals(List.of("GLUC", "HGB"), v.value(0).resolved());
        assertEquals(List.of("GLUC", "HGB"), v.value(1).resolved());
    }
}
