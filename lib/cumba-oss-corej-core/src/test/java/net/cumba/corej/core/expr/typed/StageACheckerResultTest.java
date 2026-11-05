package net.cumba.corej.core.expr.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SequencedMap;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.typed.ExprType.Primitive;
import net.cumba.corej.core.expr.typed.ExprType.Unknown;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.report.Severity;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * What the stage-A checker returns, asserted whole (CJ-2 W5): the exact findings of a refusal
 * branch — not only that some finding of the kind exists — the type and level a branch answers, and
 * the repeated-rows lint's naming of the entry that repeats.
 */
class StageACheckerResultTest
{

    /** A rule carrying the compiled bindings {@code name → source}, in that order. */
    private static Rule withBindings(String... nameAndSource)
    {
        Rule rule = new Rule();
        List<CompiledBinding> bindings = new ArrayList<>();
        for (int i = 0; i < nameAndSource.length; i += 2)
        {
            bindings.add(new CompiledBinding(nameAndSource[i],
                    CheckExpressionParser.parse(nameAndSource[i + 1]), List.of(), null));
        }
        rule.setCompiledBindings(bindings);
        return rule;
    }


    private static SequencedMap<Severity, Expr> levels(String expression)
    {
        SequencedMap<Severity, Expr> levels = new LinkedHashMap<>();
        levels.put(Severity.ERROR, CheckExpressionParser.parse(expression));
        return levels;
    }


    private static StageAReport check(Rule rule, String expression)
    {
        return StageAChecker.check(rule, levels(expression));
    }


    private static StageAReport check(String expression)
    {
        return check(new Rule(), expression);
    }


    private static List<String> findings(StageAReport report)
    {
        return report.findings().stream().map(StageAFinding::toString).toList();
    }


    private static TypedExpr root(StageAReport report)
    {
        return report.typedLevels().get(Severity.ERROR);
    }

    // ------------------------------------------------------------------
    // walkRoot / logical: a $-reference standing as a condition
    // ------------------------------------------------------------------


    /** {@code walkRoot}: a binding to a literal is no condition when it is the whole Check. */
    @Test
    void aWholeCheckBindingToALiteralIsNoCondition()
    {
        assertEquals(
                List.of("PARAMETER_TYPE: Check (ERROR): a literal is not a boolean condition"
                        + " (the binding $x) ($x)"),
                findings(check(withBindings("$x", "true"), "$x")));
    }


    /** {@code logical}: a binding to a column is no condition as an operand of {@code and}. */
    @Test
    void aConjunctBindingToAColumnIsNoCondition()
    {
        assertEquals(
                List.of("PARAMETER_TYPE: Check (ERROR): bare reference '$x' is not a boolean"
                        + " condition (AESEQ == 1 and $x)"),
                findings(check(withBindings("$x", "AESEQ"), "AESEQ == 1 and $x")));
    }

    // ------------------------------------------------------------------
    // membership, colref, the temporal calls, the accessors
    // ------------------------------------------------------------------


    /** {@code membership}: a list-LHS membership compares element types, and names both. */
    @Test
    void aListMembershipWithDisagreeingElementTypesIsRefused()
    {
        assertEquals(
                List.of("PARAMETER_TYPE: Check (ERROR): membership element type number"
                        + " disagrees with list<string> ([1, 2] in [\"a\", \"b\"])"),
                findings(check("[1, 2] in [\"a\", \"b\"]")));
    }


    /**
     * {@code colref}: two arguments is an arity finding, and the call still types as a reference.
     */
    @Test
    void colrefWithTwoArgumentsIsAnArityFindingAndStillAReference()
    {
        StageAReport report = check("colref(\"A\", \"B\") == 1");
        assertEquals(List.of("ARITY: colref takes exactly one argument"), findings(report));
        TypedExpr colref = root(report).children().get(0);
        assertEquals(Primitive.COLUMN_REFERENCE, colref.type());
        assertEquals(Level.RECORD, colref.level());
    }


    /** {@code colref}: a list whose elements cannot name a column is refused, naming its type. */
    @Test
    void colrefOverAListOfNumbersIsRefused()
    {
        assertEquals(
                "PARAMETER_TYPE: Check (ERROR): colref takes a column name (a string) or a"
                        + " list of column names, not list<number> (colref([1, 2]))",
                findings(check("colref([1, 2]) == 1")).get(0));
    }


    /** {@code temporalCall}: two arguments is an arity finding and nothing else. */
    @Test
    void dateWithTwoArgumentsIsAnArityFinding()
    {
        StageAReport report = check("date(AESTDTC, AEENDTC) > date(AESTDTC)");
        assertEquals(List
                .of("ARITY: date takes exactly one argument and at most the keyword" + " format="),
                findings(report));
        assertEquals(Unknown.UNKNOWN, root(report).children().get(0).type());
    }


    /**
     * {@code temporalCall}: over a binding of unknown shape (a list or a scalar, decided at
     * evaluation) the lifted conversion is unknown too, so it states nothing a comparison could
     * disagree with; a binding to a column keeps the scalar {@code date}.
     */
    @Test
    void aConversionOverABindingOfUnknownShapeIsUnknown()
    {
        StageAReport unknown = check(withBindings("$d", "coalesce(A, B)"), "date($d) == 5");
        assertEquals(List.of(), findings(unknown));
        assertEquals(Unknown.UNKNOWN, root(unknown).children().get(0).type());
        assertEquals(
                List.of("PARAMETER_TYPE: Check (ERROR): comparison operands disagree: date EQ"
                        + " number (date($d) == 5)"),
                findings(check(withBindings("$d", "A"), "date($d) == 5")));
    }


    /** {@code temporalCall}: a list of bare names is the {@code values()} hint. */
    @Test
    void aConversionOverABareNameListGetsTheValuesHint()
    {
        assertEquals(
                "PARAMETER_TYPE: Check (ERROR): [AESTDTC, AEENDTC] is a list of column names;"
                        + " to read their values write values([AESTDTC, AEENDTC])"
                        + " (date([AESTDTC, AEENDTC]))",
                findings(check("date([AESTDTC, AEENDTC]) == date(AESTDTC)")).get(0));
    }


    /** {@code presenceLevel}: a presence probe of the cursor's own name is per variable. */
    @Test
    void aPresenceProbeOfTheCursorNameIsPerVariable()
    {
        for (String probe : List.of("var_exists(varname())", "var_is_empty(varname())",
                "var_exists(variable_name)"))
        {
            StageAReport report = check(probe);
            assertEquals(List.of(), findings(report), probe);
            assertEquals(Level.VARIABLE_METADATA, root(report).level(), probe);
        }
        assertEquals(Level.DATASET, root(check("var_is_empty(\"AETERM\")")).level(),
                "a named column is a dataset fact");
    }


    /** {@code accessor}: three arguments is no accessor form. */
    @Test
    void anAccessorWithThreeArgumentsIsAnArityFinding()
    {
        assertEquals(
                List.of("ARITY: var_label takes (), (level), (name) or (name, level), not 3"
                        + " argument(s)"),
                findings(check("var_label(\"A\", \"DATA\", \"x\") == \"L\"")));
    }


    /**
     * {@code checkColumnReferenceArgument}: a list-valued binding at a column parameter is refused.
     */
    @Test
    void aListBindingAtAColumnParameterIsRefused()
    {
        assertEquals(
                List.of("PARAMETER_TYPE: Check (ERROR): argument 'c2' of 'tuple' takes a column"
                        + " reference, not list<number> (tuple(A, $l))"),
                findings(check(withBindings("$l", "[1, 2]"), "tuple(A, $l) == tuple(A, B)")));
    }


    /** {@code checkColumnReferenceArgument}: a quoted name at a column parameter is refused. */
    @Test
    void aQuotedNameAtAColumnParameterIsRefused()
    {
        assertEquals(
                List.of("PARAMETER_TYPE: Check (ERROR): argument 'c1' of 'tuple' takes a column"
                        + " reference, not the literal A — a quoted name is a string, never a column"
                        + " (tuple(\"A\", B))"),
                findings(check("tuple(\"A\", B) == tuple(A, B)")));
    }


    /**
     * {@code judgeableQualifier}: a {@code ${…}} or {@code &TOKEN&} qualifier is bound at run time
     * / expansion and judged nowhere (the accepted gap of review round 2, L6) — in an
     * Output_Variables entry and in a wildcard operand alike — while the concrete instance of the
     * same Child template is judged.
     */
    @Test
    void aRunTimeQualifierIsJudgedNowhereWhileItsConcreteInstanceIs()
    {
        Rule outputs = new Rule();
        outputs.setMatchDatasets(List.of(entry("SUPP--", Boolean.TRUE, null)));
        net.cumba.corej.core.model.Outcome outcome = new net.cumba.corej.core.model.Outcome();
        outcome.setOutputVariables(List.of("SUPP${D}.QVAL", "SUPP&D&.QNAM"));
        outputs.setOutcome(outcome);
        assertEquals(List.of(), findings(check(outputs, "QNAM == \"X\"")));
        Rule operand = new Rule();
        operand.setMatchDatasets(List.of(entry("SUPP--", Boolean.TRUE, null)));
        assertEquals(List.of(), findings(check(operand, "SUPP${D}.**X == 1")));
        assertEquals(List.of(), findings(check(operand, "SUPP&D&.**X == 1")));

        Rule concrete = new Rule();
        concrete.setMatchDatasets(List.of(entry("SUPP--", Boolean.TRUE, null)));
        net.cumba.corej.core.model.Outcome concreteOutcome = new net.cumba.corej.core.model.Outcome();
        concreteOutcome.setOutputVariables(List.of("SUPPAE.QVAL"));
        concrete.setOutcome(concreteOutcome);
        assertEquals(List.of("DOTTED_REF_UNDECLARED: Output_Variables entry SUPPAE.QVAL names the"
                + " Child: true entry SUPP-- by its own template — that is the child dataset itself,"
                + " not a parent: a Child entry declares its PARENT domains (P-14, read as"
                + " <D>.<column>), so no join serves it and it reads the not-supplied default on"
                + " every row"), findings(check(concrete, "QNAM == \"X\"")));
    }

    // ------------------------------------------------------------------
    // Levels: the D67 recovery
    // ------------------------------------------------------------------


    /**
     * {@code join}: the excluded {@code group × cursor} cell is the one finding, and the walk goes
     * on at the recovery level (record × cursor) — no second, checker-failure finding.
     */
    @Test
    void theExcludedCellRecoversAtRecordTimesCursor()
    {
        StageAReport report = check(
                "max(AESEQ, group=[USUBJID]) == 1 and var_label(\"DATA\") == \"L\"");
        assertEquals(List.of("LEVEL_EXCLUDED_GROUP_CURSOR: the level group(USUBJID) × cursor is not"
                + " a cell of the level product (D67): a per-variable aggregate over a group is a"
                + " compile error, not a computable level"), findings(report));
        assertEquals(Level.VARIABLE_VALUE, root(report).level());
    }

    // ------------------------------------------------------------------
    // The repeated-rows lint
    // ------------------------------------------------------------------

    private static final String COUNT = "record_count(group=[USUBJID], filter=($flag == \"Y\")) == 1";

    private static MatchDataset entry(String name, @Nullable Boolean child,
            @Nullable String cardinality, String... keys)
    {
        MatchDataset md = new MatchDataset();
        md.setName(name);
        if (keys.length > 0)
        {
            md.setKeys(List.of(keys));
        }
        md.setChild(child);
        md.setJoinType("left");
        md.setCardinality(cardinality);
        return md;
    }


    private static List<String> repeatedRows(Rule rule)
    {
        return check(rule, COUNT).findings().stream()
                .filter(f -> f.kind() == StageAErrorKind.AGGREGATE_OVER_REPEATED_ROWS)
                .map(StageAFinding::message).toList();
    }


    private static String lint(String entry)
    {
        return "record_count(…) reads $flag, and " + entry + " can repeat a record's row: the"
                + " operator counts every merged row, not each record once (OD-6 cannot judge the"
                + " operand; observe-only)";
    }


    /** {@code repeatingEntry}: the lint names the entry that repeats, by its kind. */
    @Test
    void theRepeatedRowsLintNamesTheRepeatingEntry()
    {
        Rule child = new Rule();
        child.setMatchDatasets(List.of(entry("SUPPAE", Boolean.TRUE, null)));
        assertEquals(List.of(lint("the Child entry SUPPAE")), repeatedRows(child));
        Rule relrec = new Rule();
        relrec.setMatchDatasets(List.of(entry("RELREC", null, null)));
        assertEquals(List.of(lint("the RELREC entry")), repeatedRows(relrec));
        Rule oneToMany = new Rule();
        oneToMany.setMatchDatasets(List.of(entry("CM", null, "1:n", "USUBJID")));
        assertEquals(List.of(lint("the keyed entry CM (1:n)")), repeatedRows(oneToMany));
        Rule unstated = new Rule();
        unstated.setMatchDatasets(List.of(entry("CM", null, null, "USUBJID")));
        assertEquals(List.of(lint("the keyed entry CM (n:m)")), repeatedRows(unstated));
        Rule manyToOne = new Rule();
        manyToOne.setMatchDatasets(List.of(entry("CM", null, "n:1", "USUBJID")));
        assertEquals(List.of(), repeatedRows(manyToOne), "a right-unique partner never repeats");
    }


    /**
     * {@code checkAggregatesOverRepeatedRows}: a binding is followed to its expression — one that
     * reads only primary columns is counted once per record at evaluation and not reported; one
     * reading a joined column is.
     */
    @Test
    void theRepeatedRowsLintFollowsTheBindingToItsExpression()
    {
        Rule primaryOnly = withBindings("$flag", "AEOUT");
        primaryOnly.setMatchDatasets(List.of(entry("CM", null, null, "USUBJID")));
        assertEquals(List.of(), repeatedRows(primaryOnly));
        Rule joined = withBindings("$flag", "CM.CMTRT");
        joined.setMatchDatasets(List.of(entry("CM", null, null, "USUBJID")));
        assertEquals(List.of(lint("the keyed entry CM (n:m)")), repeatedRows(joined));
    }

    // ------------------------------------------------------------------
    // columnTypedBindings: the type source of coalesce / max
    // ------------------------------------------------------------------


    /**
     * {@code isTypeSourceArgument}: a scalar literal hands {@code coalesce} a type source; a list
     * literal does not (it is not a scalar the call can answer).
     */
    @Test
    void aScalarLiteralIsATypeSourceAndAListLiteralIsNot()
    {
        assertEquals(Set.of("$s", "$n", "$b"), StageAChecker.columnTypedBindings(
                withBindings("$s", "coalesce(extract_metadata(\"Compression\"), \"none\")", "$n",
                        "coalesce(extract_metadata(\"Compression\"), 1)", "$b",
                        "coalesce(extract_metadata(\"Compression\"), true)").bindingOrder()));
        assertEquals(Set.of(),
                StageAChecker.columnTypedBindings(
                        withBindings("$l", "coalesce(extract_metadata(\"Compression\"), [1, 2])")
                                .bindingOrder()));
    }

    // ------------------------------------------------------------------
    // runAndApplyPrecondition: the Precondition walked alone on a loaded rule
    // ------------------------------------------------------------------


    private static List<String> precondition(Rule rule, String expression)
    {
        return findings(StageAChecker.runAndApplyPrecondition(rule,
                CheckExpressionParser.parse(expression)));
    }


    /** The bindings are scanned for their types, so a Precondition reading one is typed by it. */
    @Test
    void thePreconditionPassTypesTheBindingsItReads()
    {
        Rule rule = withBindings("$s", "upper(AETERM)");
        assertEquals(List.of("PARAMETER_TYPE: Precondition: comparison operands disagree: string GT"
                + " number ($s > 1)"), precondition(rule, "$s > 1"));
        assertEquals(
                "stage A: PARAMETER_TYPE: Precondition: comparison operands disagree: string GT"
                        + " number ($s > 1)",
                rule.getLoadError(), "the armed finding parks the rule");
    }


    /**
     * The bindings were judged at load: their findings and their reads of a name-list binding are
     * not filed again by the Precondition pass — a clean Precondition answers no finding.
     */
    @Test
    void thePreconditionPassDoesNotRefileTheBindingsFindings()
    {
        assertEquals(List.of(), precondition(
                withBindings("$keys", "[USUBJID, AESEQ]", "$v", "AETERM in $keys", "$w", "$keys"),
                "library_available()"));
    }


    /** A set function's operand in the Precondition is held to the dataset level. */
    @Test
    void thePreconditionPassJudgesAPerRowFilterOperand()
    {
        assertEquals(
                List.of("OPERATION_READS_CURSOR_BINDING: argument 'filter' of 'record_count' in"
                        + " the Precondition reads the per-row or per-variable value `$flag` — a filter runs"
                        + " over the target dataset's rows, so a $-reference inside it must hold one"
                        + " dataset-level value"),
                precondition(withBindings("$flag", "AEOUT"),
                        "record_count(filter=($flag == \"Y\")) > 0"));
    }


    /** A $ binding as a list element, and a name-list binding read as a value, are filed. */
    @Test
    void thePreconditionPassFilesItsOwnUnclaimedBindingElements()
    {
        assertEquals(List.of("HETEROGENEOUS_LIST: Precondition: the list literal holds the binding"
                + " $codes as an element ([\"A\", $codes]) — a $ binding is never a list element"
                + " (the evaluator refuses it too) — bind the whole list instead (write $codes"
                + " alone as the operand)"
                + " or spell the values in the literal; a $ binding of column names is spliced only"
                + " in record_count's group=, is_unique_set's members and values' columns"),
                precondition(withBindings("$codes", "upper(AETERM)"), "AETERM in [\"A\", $codes]"));
        assertEquals(List.of("PARAMETER_TYPE: Precondition: the binding $keys holds column names:"
                + " use it in a name slot (group=$keys) or read its values with values($keys); to"
                + " compare the names as text, bind the quoted list (write [\"USUBJID\","
                + " \"AESEQ\"]) ($keys)"),
                precondition(withBindings("$keys", "[USUBJID, AESEQ]"), "AETERM in $keys"));
    }

    // ------------------------------------------------------------------
    // The harness
    // ------------------------------------------------------------------


    /** {@code runAndApply} with a Precondition offers the report to the observer, as returned. */
    @Test
    void runAndApplyWithAPreconditionOffersTheReportToTheObserver()
    {
        AtomicReference<StageAReport> seen = new AtomicReference<>();
        AtomicReference<Rule> seenRule = new AtomicReference<>();
        Rule rule = new Rule();
        BiConsumer<Rule, StageAReport> previous = StageAChecker.setObserver((r, report) ->
        {
            seenRule.set(r);
            seen.set(report);
        });
        try
        {
            StageAReport returned = StageAChecker.runAndApply(rule, levels("AESEQ > 1"),
                    CheckExpressionParser.parse("library_available()"));
            assertSame(returned, seen.get());
            assertSame(rule, seenRule.get());
            assertEquals(List.of(), findings(returned));
        }
        finally
        {
            StageAChecker.setObserver(previous);
        }
    }
}
