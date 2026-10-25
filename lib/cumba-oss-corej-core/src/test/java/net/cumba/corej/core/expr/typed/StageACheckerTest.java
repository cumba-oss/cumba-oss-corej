package net.cumba.corej.core.expr.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import net.cumba.corej.core.ExprNesting;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.NoCheckAssertions;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.FunctionDescriptor;
import net.cumba.corej.core.expr.eval.FunctionKind;
import net.cumba.corej.core.expr.eval.Parameter;
import net.cumba.corej.core.expr.eval.RegistryTestSeam;
import net.cumba.corej.core.expr.typed.ExprType.Primitive;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RulePackage;
import net.cumba.datatable.report.Severity;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The stage-A checker (spec §2, phase 2): the typed AST it builds, the checks it arms, and the
 * phase-2 constraint that armed checks park through the existing {@code loadError} channel while
 * observe-only findings never do.
 */
class StageACheckerTest
{

    /** The neutral condition of the CJ-2 W1 walker placements (no hit of its own). */
    private static final String NEUTRAL = NoCheckAssertions.NEUTRAL_CHECK;

    private static StageAReport check(String expression)
    {
        return check(new Rule(), expression);
    }


    private static StageAReport check(Rule rule, String expression)
    {
        return StageAChecker.check(rule, levels(CheckExpressionParser.parse(expression)));
    }


    private static SequencedMap<Severity, Expr> levels(Expr expr)
    {
        SequencedMap<Severity, Expr> levels = new LinkedHashMap<>();
        levels.put(Severity.ERROR, expr);
        return levels;
    }


    private static List<StageAErrorKind> kinds(StageAReport report)
    {
        return report.findings().stream().map(StageAFinding::kind).distinct().toList();
    }


    private static TypedExpr root(StageAReport report)
    {
        return report.typedLevels().get(Severity.ERROR);
    }


    /**
     * A compiled binding {@code name} over {@code source} — the one kind of binding since runbook
     * W8 (the declared operation records these tests used to build went with the carrier).
     */
    private static CompiledBinding binding(String name, String source)
    {
        return new CompiledBinding(name, CheckExpressionParser.parse(source), List.of(), null);
    }

    // ------------------------------------------------------------------
    // Typed AST shape
    // ------------------------------------------------------------------


    @Test
    void aCleanRowRuleTypesCleanAtRecordLevel()
    {
        StageAReport report = check("empty(AEOUT) and AESEQ > 5");
        assertEquals(List.of(), report.findings());
        TypedExpr root = root(report);
        assertEquals(Primitive.BOOLEAN, root.type());
        assertEquals(Level.RECORD, root.level());
        assertEquals(2, root.children().size());
    }


    @Test
    void literalsAreStudyLevelConstants()
    {
        TypedExpr root = root(check("\"A\" == \"B\""));
        assertEquals(Level.STUDY, root.level());
        assertEquals(Primitive.STRING, root.children().get(0).type());
    }


    @Test
    void theCursorCellsAreTheProductCells()
    {
        assertEquals(Level.VARIABLE_VALUE, root(check("value() == \"X\"")).level());
        assertEquals(Level.VARIABLE_METADATA, root(check("var_label(\"DATA\") == \"L\"")).level());
        // an explicit variable name makes the accessor a dataset fact (DomainScan's rule)
        assertEquals(Level.DATASET, root(check("var_label(\"AESEV\", \"DATA\") == \"L\"")).level());
        assertEquals(Level.DATASET, root(check("ds_exists(\"EX\")")).level());
        assertEquals(Level.DATASET, root(check("record_count() > 100")).level());
    }


    @Test
    void aGroupedInlineCallCarriesGroupGranularity()
    {
        TypedExpr root = root(check("max(AESEQ, group=[USUBJID]) == AESEQ"));
        // group(K) ⊔ record = record (the comparison is per row)
        assertEquals(Level.RECORD, root.level());
        TypedExpr grouped = root.children().get(0);
        assertEquals(new Granularity.Group(java.util.Set.of("USUBJID")),
                grouped.level().granularity());
        assertEquals(Cursor.ABSENT, grouped.level().cursor());
    }


    @Test
    void aGroupedBindingReferenceCarriesGroupGranularity()
    {
        // (max is a registry function since runbook W5: the grouped binding is a COMPILED one.)
        Rule rule = new Rule();
        rule.setCompiledBindings(List.of(new CompiledBinding("$m",
                CheckExpressionParser.parse("max(AESEQ, group=[USUBJID])"), List.of(), null)));
        TypedExpr root = root(check(rule, "$m == AESEQ"));
        assertEquals(new Granularity.Group(java.util.Set.of("USUBJID")),
                root.children().get(0).level().granularity());
    }


    @Test
    void strIsAStringConversion()
    {
        // D91f (i) retired by PLAN-dynamic-column-functions §2.1 (owner Q10, 2026-09-30): str()
        // is no longer an erased passthrough but a registered conversion typed string — the last
        // mode tag of this checker is gone (date() became a real conversion in phase 3b).
        StageAReport report = check("str(AESTDTC) == str(AEENDTC)");
        assertEquals(List.of(), report.findings());
        assertEquals(Primitive.STRING, root(report).children().get(0).type());
    }


    @Test
    void numIsANumericConversion()
    {
        StageAReport report = check("num(AESEQ) > 5");
        assertEquals(List.of(), report.findings());
        assertEquals(Primitive.NUMBER, root(report).children().get(0).type());
    }

    // ------------------------------------------------------------------
    // Armed checks
    // ------------------------------------------------------------------


    @Test
    void aHeterogeneousListLiteralIsAStageAError()
    {
        StageAReport report = check("AESEV in [1, \"a\"]");
        assertEquals(List.of(StageAErrorKind.HETEROGENEOUS_LIST), kinds(report));
        assertTrue(StageAErrorKind.HETEROGENEOUS_LIST.armed());
    }


    @Test
    void homogeneousListsOfEitherDualityAreClean()
    {
        // §1.2: same brackets, opposite element types — both legal.
        assertEquals(List.of(), check("is_unique_set([USUBJID, AESEQ])").findings());
        assertEquals(List.of(), check("AESEV in [\"MILD\", \"SEVERE\"]").findings());
        assertEquals(List.of(), check("AESEQ in [1, 2, 3]").findings());
    }


    @Test
    void matchesLabelTemplateTakesTwoStrings()
    {
        // PLAN-library-template-label-resolution D6 (b): the matcher is name-free and typed — the
        // label and the template are STRING parameters, so a number there is the armed
        // PARAMETER_TYPE finding (a load error), and the accessor pair type-checks.
        assertEquals(List.of(), kinds(check("not matches_label_template(var_label(\"DATA\"),"
                + " label_template(\"LIBRARY\"))")));
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("matches_label_template(var_label(\"DATA\"), 5)")));
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("matches_label_template(1, label_template(\"LIBRARY\"))")));
        assertEquals(Primitive.BOOLEAN, root(check("matches_label_template(\"a\", \"b\")")).type());
    }


    /**
     * R2-3 (PLAN-library-template-label-resolution): the stem-selecting form
     * {@code label_template("LIBRARY", stem="*DT")} — the stem is a parameter with a type, a
     * {@code *}-rooted string literal, so anything else is the armed PARAMETER_TYPE finding, as is
     * the keyword on an accessor that selects no stem.
     */
    @Test
    void labelTemplateStemFormTakesAStarRootedStringLiteral()
    {
        assertEquals(List.of(),
                kinds(check("not empty(label_template(\"LIBRARY\", stem=\"*DT\"))")));
        assertEquals(List.of(), kinds(check("not matches_label_template(var_label(\"DATA\"),"
                + " label_template(varname(), \"LIBRARY\", stem=\"*SDT\"))")));
        assertEquals(Primitive.STRING,
                root(check("label_template(\"LIBRARY\", stem=\"*DT\")")).type());
        assertEquals(Level.VARIABLE_METADATA,
                root(check("label_template(\"LIBRARY\", stem=\"*DT\")")).level(),
                "the cursor variable's template, as the plain form");
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("not empty(label_template(\"LIBRARY\", stem=\"DT\"))")), "no * root");
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("not empty(label_template(\"LIBRARY\", stem=\"*\"))")),
                "an empty suffix");
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("not empty(label_template(\"LIBRARY\", stem=5))")), "not a string");
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("not empty(label_template(\"LIBRARY\", stem=upper(AESEV)))")),
                "not a literal");
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("not empty(var_label(\"LIBRARY\", stem=\"*DT\"))")),
                "only label_template selects a stem");
        assertEquals(List.of(StageAErrorKind.METADATA_LEVEL_ILLEGAL),
                kinds(check("not empty(label_template(\"DATA\", stem=\"*DT\"))")),
                "the level table still applies");
    }


    /**
     * {@code PLAN-union-function} §3.4 (runbook W1a U1): {@code union}'s result type is its
     * operands' element types joined as a list literal joins elements — unknown contributes
     * nothing, the first known type wins, an incompatible one is {@code HETEROGENEOUS_LIST}; a
     * scalar-typed operand is {@code PARAMETER_TYPE}; one operand is {@code ARITY}.
     */
    @Test
    void unionJoinsItsOperandsElementTypesAndRefusesAMixedOrScalarOne()
    {
        // dataset-level bindings (a derived domain, as the loader installs one): union's level
        // judgement is OPERATION_READS_CURSOR_BINDING's, not this test's subject
        Rule lists = new Rule();
        List<CompiledBinding> bound = new ArrayList<>();
        for (String[] b : new String[][]
        {
                {
                        "$a", "[\"A\", \"B\"]"
                },
                {
                        "$b", "distinct(AETERM)"
                },
                {
                        "$n", "[1, 2]"
                },
                {
                        "$s", "upper(AETERM)"
                }
        })
        {
            bound.add(new CompiledBinding(b[0], CheckExpressionParser.parse(b[1]), List.of(),
                    net.cumba.corej.core.expr.eval.Domain.DATASET));
        }
        lists.setCompiledBindings(bound);
        StageAReport strings = check(lists, "empty(union($a, $a))");
        assertEquals(List.of(), kinds(strings));
        assertEquals("list<string>", root(strings).children().get(0).type().describe());
        StageAReport unknown = check(lists, "empty(union($a, $b))");
        assertEquals(List.of(), kinds(unknown));
        assertEquals("list<string>", root(unknown).children().get(0).type().describe(),
                "unknown contributes nothing; the first known type wins");
        StageAReport mixed = check(lists, "empty(union($a, $n))");
        assertEquals(List.of(StageAErrorKind.HETEROGENEOUS_LIST), kinds(mixed));
        assertTrue(mixed.findings().get(0).message().contains("union"),
                mixed.findings().toString());
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check(lists, "empty(union($a, $s))")),
                "a scalar-typed operand is a type conflict");
        assertEquals(List.of(StageAErrorKind.ARITY), kinds(check(lists, "empty(union($a))")));
        assertEquals(List.of(), kinds(check(lists, "AETERM in union($a, [\"C\"], $b)")),
                "a list literal operand inline, and the membership over the union");
    }


    /**
     * Runbook W4 M1 ({@code PLAN-minus-lists-only} §3): {@code minus}'s two operands are typed
     * {@code list<unknown>}, so a scalar-typed operand — bound or inline, at either operand — is an
     * armed {@code PARAMETER_TYPE}, as for {@code union}. The reason they were untyped
     * ({@code upper($list)} typed STRING) was retired by stage-A arming G2: {@code upper} over a
     * list is a list now, and binds clean.
     */
    @Test
    void minusTakesListOperandsOnly()
    {
        Rule lists = withBindings("$a", "[\"A\", \"B\"]", "$s",
                "extract_metadata(\"dataset_name\")", "$u", "upper(\"x\")");
        for (String expression : List.of("empty(minus($s, subtract=$a))",
                "empty(minus($a, subtract=$s))", "empty(minus($u, subtract=$a))",
                "empty(minus(\"A\", subtract=$a))", "empty(minus($a, subtract=upper(\"x\")))"))
        {
            StageAReport report = check(lists, expression);
            assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(report), expression);
            assertTrue(
                    report.findings().get(0).message().contains("of 'minus' takes list<unknown>"),
                    report.findings().toString());
        }
        assertEquals(List.of(), kinds(check(lists, "empty(minus(upper($a), subtract=$a))")),
                "the retired reason: upper over a list is a list and binds clean");
        assertEquals(List.of(), kinds(check(lists, "AETERM in minus($a, subtract=[\"B\"])")));
    }


    /**
     * Runbook W4 U2 ({@code PLAN-union-function} §3.2): stage A binds a collector call through the
     * same binder, so a keyword argument there is {@code ARITY} — positional only.
     */
    @Test
    void aKeywordArgumentOnACollectorCallIsArity()
    {
        assertEquals(List.of(StageAErrorKind.ARITY),
                kinds(check("printf(\"%s\", format=\"x\") == \"x\"")));
        Rule lists = withBindings("$a", "[\"A\"]", "$b", "[\"B\"]", "$c", "[\"C\"]");
        assertEquals(List.of(StageAErrorKind.ARITY),
                kinds(check(lists, "empty(union($a, $b, first=$c))")));
        assertEquals(List.of(), kinds(check(lists, "empty(union($a, $b, $c))")));
    }


    /**
     * Runbook W4 TM2 ({@code PLAN-engine-gap-temporal-membership}, W4 re-check): a {@code date()} /
     * {@code time()} probe against a {@code list<number>} — bound or inline, {@code in} or
     * {@code not in} — is an armed {@code PARAMETER_TYPE} ({@code membership}); a
     * {@code list<string>} stays the observe-only {@code MIXED_DATE_STRING_COMPARISON} (W2-D9). A
     * pin: the refusal was already armed, no test held it.
     */
    @Test
    void aTemporalProbeAgainstAListOfNumbersIsAParameterTypeFinding()
    {
        Rule numbers = withBindings("$n", "[1, 2]", "$s", "[\"2020-01-01\"]");
        for (String expression : List.of("date(AESTDTC) in $n", "date(AESTDTC) not in $n",
                "date(AESTDTC) in [1, 2]", "time(AESTTM) in $n", "time(AESTTM) not in [9, 10]"))
        {
            StageAReport report = check(numbers, expression);
            assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(report), expression);
            assertTrue(report.findings().get(0).message().contains("disagrees with list<number>"),
                    report.findings().toString());
        }
        assertEquals(List.of(StageAErrorKind.MIXED_DATE_STRING_COMPARISON),
                kinds(check(numbers, "date(AESTDTC) in $s")),
                "the list<string> boundary stays observe-only");
        assertEquals(List.of(), kinds(check(numbers, "date(AESTDTC) in [date(\"2020-01-01\")]")));
    }


    @Test
    void anIllegalAttributeLevelPairIsAStageAError()
    {
        // var_role has no DATA cell (the 81-cell table, 51 legal).
        assertEquals(List.of(StageAErrorKind.METADATA_LEVEL_ILLEGAL),
                kinds(check("var_role(\"DATA\") == \"IDENTIFIER\"")));
        // label_template is LIBRARY only (PLAN-library-template-label-resolution): the template is
        // a product of the Library's naming conventions, which no Define-XML publishes.
        assertEquals(List.of(StageAErrorKind.METADATA_LEVEL_ILLEGAL),
                kinds(check("not empty(label_template(\"DATA\"))")));
        assertEquals(List.of(), kinds(check("not empty(label_template(\"LIBRARY\"))")));
        // unknown level spelling (the one-argument non-level string is the NAME at DATA since
        // PLAN-metadata-accessor-default-level D3, runbook W1a MA-r1 — so the level is the second)
        assertEquals(List.of(StageAErrorKind.METADATA_LEVEL_ILLEGAL),
                kinds(check("var_label(\"X\", \"BOGUS\") == \"L\"")));
        assertEquals(List.of(), kinds(check("var_label(\"BOGUS\") == \"L\"")));
        assertEquals(List.of(StageAErrorKind.METADATA_LEVEL_ILLEGAL),
                kinds(check("ds_name(\"BOGUS\") == \"L\"")), "a ds_* one-string stays a level");
        // non-literal level (in the one-argument form a computed argument is a computed NAME —
        // admitted since runbook W1b VA (V2, O15): its per-row value names the variable; the
        // level is the second argument since D3)
        assertEquals(List.of(StageAErrorKind.METADATA_LEVEL_ILLEGAL),
                kinds(check("var_label(\"X\", upper(AESEV)) == \"L\"")));
        assertEquals(List.of(), kinds(check("var_label(upper(AESEV)) == \"L\"")));
        assertTrue(StageAErrorKind.METADATA_LEVEL_ILLEGAL.armed());
    }


    @Test
    void aComputedAccessorNameIsAPerRowValueAndABareColumnStaysRefused()
    {
        // §1.2 as amended by runbook W1b VA (V2, owner O15): a name position takes a string
        // literal, the cursor, or a computed expression whose per-row VALUE is the name — typed
        // string; a bare column stays refused (R1) with the string spelling — the typed mirror of
        // ExprCompiler.metadataPlan.
        assertEquals(List.of(), kinds(check("var_label(upper(AESEV), \"DATA\") == \"L\"")));
        assertEquals(List.of(StageAErrorKind.NON_STATIC_NAME),
                kinds(check("var_label(AESEV, \"DATA\") == \"L\"")));
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("var_label(len(AESEV), \"DATA\") == \"L\"")));
        // the cursor forms are fine
        assertEquals(List.of(), check("var_label(varname(), \"DATA\") == \"L\"").findings());
        assertEquals(List.of(), check("var_label(variable_name, \"DATA\") == \"L\"").findings());
    }


    @Test
    void aWrongArityIsAStageAError()
    {
        // substring is registered at arities 2 and 3 only.
        assertEquals(List.of(StageAErrorKind.ARITY), kinds(check("substring(AEOUT) == \"X\"")));
        assertEquals(List.of(), check("substring(AEOUT, 1, 4) == \"X\"").findings());
    }


    @Test
    void theExcludedGroupCursorCellIsAStageAError()
    {
        // A grouped aggregate joined with a variable-cursor read lands on group × cursor (D67).
        StageAReport report = check(
                "max(AESEQ, group=[USUBJID]) == 1 and var_label(\"DATA\") == \"L\"");
        assertEquals(List.of(StageAErrorKind.LEVEL_EXCLUDED_GROUP_CURSOR), kinds(report));
        assertTrue(StageAErrorKind.LEVEL_EXCLUDED_GROUP_CURSOR.armed());
    }


    @Test
    void aForwardOrSelfBindingReferenceIsAStageAError()
    {
        Rule rule = new Rule();
        rule.setCompiledBindings(
                List.of(binding("$a", "$b"), binding("$b", "max(AESEQ, group=[USUBJID])")));
        assertEquals(List.of(StageAErrorKind.FORWARD_OR_CYCLIC_BINDING),
                kinds(check(rule, "$a == 1")));

        Rule selfRule = new Rule();
        selfRule.setCompiledBindings(List.of(binding("$a", "$a")));
        StageAReport report = check(selfRule, "$a == 1");
        assertEquals(List.of(StageAErrorKind.FORWARD_OR_CYCLIC_BINDING), kinds(report));
        assertTrue(report.findings().get(0).message().contains("itself"));
    }


    @Test
    void backwardBindingReferencesAreClean()
    {
        Rule rule = new Rule();
        rule.setCompiledBindings(
                List.of(binding("$a", "max(AESEQ, group=[USUBJID])"), binding("$b", "$a")));
        assertEquals(List.of(), check(rule, "$b == 1").findings());
    }


    /**
     * Phase 6b — D110g(iii): two {@code Match_Datasets} entries under one {@code Name} are the
     * ambiguity load-error the 2026-08 plan specified; the join lookup is name-keyed last-wins, so
     * the shape used to silently read only the surviving entry.
     */
    @Test
    void duplicateMatchDatasetNameIsAStageAError()
    {
        Rule rule = new Rule();
        MatchDataset first = new MatchDataset();
        first.setName("AE");
        first.setKeys(List.of("USUBJID"));
        first.setJoinType("left");
        MatchDataset second = new MatchDataset();
        second.setName("AE");
        second.setKeys(List.of("USUBJID", "AESEQ"));
        second.setJoinType("left");
        rule.setMatchDatasets(List.of(first, second));
        StageAReport report = check(rule, "AE.AESER == \"Y\"");
        assertTrue(kinds(report).contains(StageAErrorKind.DUPLICATE_MATCH_DATASET_NAME),
                report.findings().toString());
        assertTrue(report.findings().stream().map(Object::toString)
                .anyMatch(s -> s.contains("share the Name 'AE'")), report.findings().toString());

        // distinct names stay clean
        second.setName("DM");
        assertEquals(List.of(), check(rule, "AE.AESER == \"Y\"").findings().stream()
                .filter(f -> f.kind() == StageAErrorKind.DUPLICATE_MATCH_DATASET_NAME).toList());
    }


    private static Rule ruleJoining(String name,
            @SuppressWarnings("SameParameterValue") String joinType, String... keys)
    {
        Rule rule = new Rule();
        MatchDataset match = new MatchDataset();
        match.setName(name);
        if (keys.length > 0)
        {
            match.setKeys(List.of(keys));
        }
        match.setJoinType(joinType);
        rule.setMatchDatasets(List.of(match));
        return rule;
    }


    @Test
    void matchedFlagUnderAnInnerJoinIsAStageAError()
    {
        // no Join_Type ⇒ inner, the default (D88e: 242 of 266 entries). Since 5b-J the parser
        // spells the flag itself.
        Rule rule = ruleJoining("AE", null, "USUBJID");
        StageAReport report = check(rule, "not AE._matched_");
        assertEquals(List.of(StageAErrorKind.MATCHED_FLAG_INNER_JOIN), kinds(report));
        assertTrue(report.findings().get(0).toString().contains("AE._matched_"));
    }


    @Test
    void matchedFlagUnderAnExplicitInnerJoinIsAStageAError()
    {
        StageAReport report = check(ruleJoining("AE", "inner", "USUBJID"), "not AE._matched_");
        assertEquals(List.of(StageAErrorKind.MATCHED_FLAG_INNER_JOIN), kinds(report));
    }


    @Test
    void matchedFlagUnderALeftJoinIsClean()
    {
        StageAReport report = check(ruleJoining("AE", "left", "USUBJID"),
                "not AE._matched_ and DTHFL != \"Y\"");
        assertEquals(List.of(), report.findings());
        // and it types as the one statically-boolean column, at record level
        assertEquals(Primitive.BOOLEAN, root(report).children().get(0).children().get(0).type());
    }


    @Test
    void matchedFlagOnAnotherEntryDoesNotTripTheInnerOne()
    {
        // Two entries, only DM is inner — the flag names AE (left), so no error (the pre-5b-J
        // approximation would have fired on ANY inner entry).
        Rule rule = new Rule();
        MatchDataset ae = new MatchDataset();
        ae.setName("AE");
        ae.setKeys(List.of("USUBJID"));
        ae.setJoinType("left");
        MatchDataset dm = new MatchDataset();
        dm.setName("DM");
        dm.setKeys(List.of("USUBJID"));
        rule.setMatchDatasets(List.of(ae, dm));
        assertEquals(List.of(), check(rule, "not AE._matched_").findings());
    }


    /**
     * CJ-2 C3 (D88b): a bare flag as a condition-taking keyword argument stands where a boolean is
     * expected — a grouped aggregate's {@code filter=} is a condition, and a keyword whose declared
     * parameter is BOOLEAN takes a boolean — so it is the flag D88b permits, as {@code joined()}'s
     * argument is; inside a comparison it is still a value.
     */
    @Test
    void aBareFlagAsABooleanKeywordArgumentIsABooleanPosition()
    {
        Rule rule = ruleJoining("AE", "left", "USUBJID");
        assertEquals(List.of(), kinds(check(rule, "record_count(filter=AE._matched_) > 0")),
                "MATCHED_FLAG_INVALID (\"not a value\") before C3");
        assertEquals(List.of(), kinds(
                check(rule, "record_count(filter=(AE._matched_ and not empty(AE.AETERM))) > 0")));
        // control: a flag compared inside the filter is a value read
        assertEquals(List.of(StageAErrorKind.MATCHED_FLAG_INVALID),
                kinds(check(rule, "record_count(filter=(AE._matched_ == true)) > 0")));
    }


    @Test
    void matchedFlagWithNoDefiningEntryIsInvalid()
    {
        StageAReport report = check(ruleJoining("DM", "left", "USUBJID"), "not AE._matched_");
        assertEquals(List.of(StageAErrorKind.MATCHED_FLAG_INVALID), kinds(report));
        assertEquals(1, report.armedFindings().size());
    }


    @Test
    void matchedFlagWithNoEntriesAtAllIsInvalid()
    {
        StageAReport report = check(new Rule(), "not AE._matched_");
        assertEquals(List.of(StageAErrorKind.MATCHED_FLAG_INVALID), kinds(report));
    }


    @Test
    void matchedFlagOnAKeylessEntryIsInvalid()
    {
        StageAReport report = check(ruleJoining("AE", "left"), "not AE._matched_");
        assertEquals(List.of(StageAErrorKind.MATCHED_FLAG_INVALID), kinds(report));
    }


    /**
     * W4 of {@code PLAN-merged-evaluation-table} (P-14): a Child entry's parent domain flag is
     * served by the merged view's parent part, which keeps every record — not an inner join, even
     * with no {@code Join_Type} authored (the loader's {@code inner} stamp means nothing there).
     */
    @Test
    void matchedFlagOfAChildParentDomainIsServed()
    {
        Rule rule = ruleJoining("AE", null, "USUBJID", "IDVAR", "IDVARVAL");
        rule.getMatchDatasets().get(0).setChild(Boolean.TRUE);
        assertEquals(List.of(), check(rule, "not AE._matched_").findings(),
                "MATCHED_FLAG_INVALID (a pre-merge carried no flag) before W4");
        // P-14: a parent domain no entry names is declared under a (concrete) Child entry …
        Rule co = ruleJoining("CO", null, "USUBJID", "IDVAR", "IDVARVAL");
        co.getMatchDatasets().get(0).setChild(Boolean.TRUE);
        assertEquals(List.of(), check(co, "not CM._matched_").findings());
        // … and is not without one (control)
        co.getMatchDatasets().get(0).setChild(Boolean.FALSE);
        assertEquals(List.of(StageAErrorKind.MATCHED_FLAG_INVALID),
                kinds(check(co, "not CM._matched_")));
    }


    @Test
    void unboundFlagIsDeferredWhileATemplateEntryRemains()
    {
        // SUPP-- may specialise to SUPPAE; the load-time pass must not park on a guess — the
        // specialised per-dataset pass re-checks with concrete names.
        StageAReport report = check(ruleJoining("SUPP--", "left", "USUBJID"),
                "not SUPPAE._matched_");
        assertEquals(List.of(), report.findings());
    }


    /**
     * ⭐ The Stage-A hole of {@code PLAN-hashed-join-arm-absent-columns} §2b, closed 2026-09-25: a
     * {@code Child: true} entry keeps its {@code SUPP--} template name through specialisation, so
     * an exact-name comparison found no entry for {@code SUPPAE._matched_} at either pass, deferred
     * it (the test above), and the flag then read a SUPPAE self-join at run time — every row true.
     * The qualifier now resolves as an instance of the template, and the Child arm refuses it: the
     * template is the child dataset itself, never a parent (W4 keeps this arm, P-14).
     */
    @Test
    void matchedFlagOnAChildTemplateEntryIsInvalidDespiteTheTemplate()
    {
        Rule rule = ruleJoining("SUPP--", "left", "USUBJID", "IDVAR", "IDVARVAL");
        rule.getMatchDatasets().get(0).setChild(Boolean.TRUE);
        StageAReport report = check(rule, "not SUPPAE._matched_");
        assertEquals(List.of(StageAErrorKind.MATCHED_FLAG_INVALID), kinds(report),
                "deferred (no finding) is the pre-fix hole");
        String message = report.findings().get(0).toString();
        assertTrue(message.contains("SUPPAE._matched_"), message);
        assertTrue(message.contains("Child: true"), message);
        assertTrue(message.contains("not a parent"), message);
    }


    @Test
    void aQualifierThatIsNoInstanceOfTheTemplateStaysDeferred()
    {
        // DM is not an instance of SUPP--, so the flag is still unbound and still deferred while
        // the template remains — the resolution widened only to the template's own instances.
        Rule rule = ruleJoining("SUPP--", "left", "USUBJID");
        rule.getMatchDatasets().get(0).setChild(Boolean.TRUE);
        assertEquals(List.of(), check(rule, "not DM._matched_").findings());
        assertTrue(StageAChecker.instantiatesTemplate("SUPP--", "SUPPAE"));
        assertTrue(StageAChecker.instantiatesTemplate("SQ--", "SQAP"));
        assertFalse(StageAChecker.instantiatesTemplate("SUPP--", "SUPP"),
                "the template needs a non-empty domain in place of --");
        assertFalse(StageAChecker.instantiatesTemplate("SUPP--", "DM"));
        assertFalse(StageAChecker.instantiatesTemplate("AE", "AE"),
                "a concrete name is not a template — the exact arm handles it");
        assertFalse(StageAChecker.instantiatesTemplate(null, "AE"));
    }

    // ------------------------------------------------------------------
    // DOTTED_REF_UNDECLARED (PLAN-null-free-value-channel §9c) — the value-read sibling of
    // MATCHED_FLAG_INVALID's dangling-qualifier arm.
    //
    // ⛔⛔ This kind has a ZERO population over the shipped corpus (3 940 check files, 192
    // (rule, qualifier) pairs, every one declared), so a green corpus proves NOTHING about it.
    // These four cases ARE the instrument: the negative control below is the only evidence the
    // guard fires at all, and it was verified to RED with the guard's `find` call removed.
    // ------------------------------------------------------------------


    @Test
    void aDottedRefWhoseQualifierIsNotDeclaredIsAStageAError()
    {
        // NEGATIVE CONTROL. `DM.AGE > 30` with Match_Datasets: [{Name: AE}] — no join is ever
        // built for DM, so the operand reads its type default on every row and the check can
        // never fire. Silently a PASS today.
        StageAReport report = check(ruleJoining("AE", "left", "USUBJID"), "DM.AGE > 30");
        assertEquals(List.of(StageAErrorKind.DOTTED_REF_UNDECLARED), kinds(report));
        // ⛔ Observe-only ON PURPOSE — three of this repo's own fixtures still carry the shape, so
        // the kind fails the arming discipline's zero-population test. This assertion is the pin
        // that keeps that deliberate, not forgotten: flipping the kind to armed reds HERE as well
        // as in the three fixtures, so the flip cannot happen without reading the reason.
        assertEquals(List.of(), report.armedFindings());
        String message = report.findings().get(0).toString();
        assertTrue(message.contains("DM.AGE"), message);
        assertTrue(message.contains("no Match_Datasets entry named DM"), message);
    }


    @Test
    void aDottedRefWithNoMatchDatasetsAtAllIsAStageAError()
    {
        // The same error in its commonest shape — the author forgot the Match_Datasets block
        // entirely. Reaches the check only because checkDottedRefs runs BEFORE
        // checkMatchDatasets' empty-list early return.
        StageAReport report = check(new Rule(), "DM.AGE > 30");
        assertEquals(List.of(StageAErrorKind.DOTTED_REF_UNDECLARED), kinds(report));
    }

    // ------------------------------------------------------------------
    // A dotted read of a Child: true parent (W4 of PLAN-merged-evaluation-table, MQ1, P-14): served
    // by the merged view's parent part since DOTTED_REF_CHILD_ENTRY retired (it refused every such
    // read while the pre-merge merged the parent bare). Only the entry's own -- template — the
    // child dataset itself — is no parent: judged undeclared, observe-only like every undeclared
    // qualifier.
    // ------------------------------------------------------------------


    @Test
    void aDottedReadOfAChildParentIsServed()
    {
        Rule rule = ruleJoining("AE", null, "USUBJID", "IDVAR", "IDVARVAL");
        rule.getMatchDatasets().get(0).setChild(Boolean.TRUE);
        assertEquals(List.of(), check(rule, "AE.AESMIE != \"Y\"").findings(),
                "DOTTED_REF_CHILD_ENTRY (armed) before W4");
        assertEquals(List.of(), check(rule, "AE.**SMIE != \"Y\"").findings(),
                "a qualified wildcard of the parent");
        rule.setCompiledBindings(List.of(binding("$smie", "AE.AESMIE")));
        assertEquals(List.of(), check(rule, "$smie != \"Y\"").findings(), "through a binding");
    }


    /**
     * P-14: under a Child entry every concrete qualifier no entry names is a parent domain (the
     * data's {@code RDOMAIN} decides per row) — but never a {@code SUPP} / {@code SQ} dataset.
     */
    @Test
    void aParentDomainNoEntryNamesIsDeclaredUnderAChildEntry()
    {
        Rule rule = ruleJoining("CO", null, "USUBJID", "IDVAR", "IDVARVAL");
        rule.getMatchDatasets().get(0).setChild(Boolean.TRUE);
        assertEquals(List.of(), check(rule, "str(IDVARVAL) != str(AE.AESEQ)").findings());
        assertEquals(List.of(StageAErrorKind.DOTTED_REF_UNDECLARED),
                kinds(check(rule, "SUPPAE.QVAL == \"x\"")), "a SUPP dataset is never a parent");
        // control: the same read without the Child entry is undeclared
        rule.getMatchDatasets().get(0).setChild(Boolean.FALSE);
        assertEquals(List.of(StageAErrorKind.DOTTED_REF_UNDECLARED),
                kinds(check(rule, "str(IDVARVAL) != str(AE.AESEQ)")));
    }


    @Test
    void aDottedReadOfAChildTemplateEntryNamesTheChildItself()
    {
        // The template resolution of the flag: SUPPAE.QVAL names the SUPP-- Child entry — the
        // child dataset, which no join serves.
        Rule rule = ruleJoining("SUPP--", null, "USUBJID", "IDVAR", "IDVARVAL");
        rule.getMatchDatasets().get(0).setChild(Boolean.TRUE);
        StageAReport report = check(rule, "SUPPAE.QVAL == \"x\"");
        assertEquals(List.of(StageAErrorKind.DOTTED_REF_UNDECLARED), kinds(report));
        assertTrue(report.findings().get(0).toString().contains("child dataset itself"),
                report.findings().toString());
    }

    // ------------------------------------------------------------------
    // W5 of PLAN-merged-evaluation-table (§3.6, P-14): the forward RELREC entry's qualifiers.
    // ------------------------------------------------------------------


    /** A forward RELREC entry: {@code Name: RELREC}, no keys, not Child. */
    private static Rule ruleWithForwardRelrec(@Nullable String joinType)
    {
        return ruleJoining("RELREC", joinType);
    }


    /**
     * P-14: under a forward RELREC entry every concrete qualifier no entry names is a related
     * domain (the data's {@code RDOMAIN} set is unknown here) — its columns and its
     * {@code _matched_} flag are declared, under any {@code Join_Type} of the entry (a domain the
     * relationship does not name is not supplied on that row, inner or left). Never a {@code SUPP}
     * / {@code SQ} dataset.
     */
    @Test
    void aRelatedDomainNoEntryNamesIsDeclaredUnderAForwardRelrecEntry()
    {
        Rule rule = ruleWithForwardRelrec(null);
        assertEquals(List.of(), check(rule, "PPRFTDTC != PC.PCRFTDTC").findings());
        assertEquals(List.of(), check(rule, "AE._matched_ and FAOBJ != AE.AETERM").findings());
        assertEquals(List.of(StageAErrorKind.DOTTED_REF_UNDECLARED),
                kinds(check(rule, "SUPPAE.QVAL == \"x\"")), "a SUPP dataset is never related");
        // control: without the entry both are undeclared
        Rule none = new Rule();
        assertEquals(List.of(StageAErrorKind.DOTTED_REF_UNDECLARED),
                kinds(check(none, "PPRFTDTC != PC.PCRFTDTC")));
        assertEquals(List.of(StageAErrorKind.MATCHED_FLAG_INVALID),
                kinds(check(none, "not AE._matched_")));
    }


    /**
     * {@code RELREC._matched_} is "the record has any relationship" (P-14): served under
     * {@code left}; constant-true under the entry's {@code inner} default (D88e), exactly as a
     * keyed entry's flag.
     */
    @Test
    void theForwardRelrecEntrysOwnFlagFollowsItsJoinType()
    {
        assertEquals(List.of(),
                check(ruleWithForwardRelrec("left"), "not RELREC._matched_").findings());
        assertEquals(List.of(StageAErrorKind.MATCHED_FLAG_INNER_JOIN),
                kinds(check(ruleWithForwardRelrec(null), "not RELREC._matched_")));
        assertEquals(List.of(StageAErrorKind.MATCHED_FLAG_INNER_JOIN),
                kinds(check(ruleWithForwardRelrec("inner"), "not RELREC._matched_")));
    }


    /**
     * The RELREC entry carries no columns of its own in the one-table model: a value read
     * {@code RELREC.<column>} / {@code RELREC.**<suffix>} (the per-row alias of the retired
     * expander, which has no single answer on a cross-product row — MET #17) is an armed load error
     * naming the respelling, on every surface: the Check, a binding, {@code Output_Variables} and a
     * {@code colref} literal.
     */
    @Test
    void aValueReadOfTheRelrecEntryItselfIsAnArmedError()
    {
        Rule rule = ruleWithForwardRelrec(null);
        StageAReport report = check(rule, "PPRFTDTC != RELREC.PCRFTDTC");
        assertEquals(List.of(StageAErrorKind.DOTTED_REF_RELREC_ENTRY), kinds(report));
        assertTrue(report.findings().get(0).kind().armed());
        assertTrue(report.findings().get(0).toString().contains("PC.PCRFTDTC"),
                report.findings().toString());
        assertEquals(List.of(StageAErrorKind.DOTTED_REF_RELREC_ENTRY),
                kinds(check(rule, "FAOBJ != RELREC.**TERM")));
        assertEquals(List.of(StageAErrorKind.DOTTED_REF_RELREC_ENTRY),
                kinds(check(rule, "colref(\"RELREC.PCTEST\") != PPCAT")));
        assertEquals(List.of(StageAErrorKind.DOTTED_REF_RELREC_ENTRY),
                kinds(check(withOutputs(ruleWithForwardRelrec(null), "RELREC.PCTEST"),
                        "not empty(PPCAT)")));
        // a keyed RELREC entry (not forward) keeps today's reads; a Child RELREC primary too
        Rule keyed = ruleJoining("RELREC", null, "USUBJID");
        assertEquals(List.of(), check(keyed, "PPRFTDTC != RELREC.IDVAR").findings());
    }


    /**
     * Round 2 M1: {@code SUPP--.QVAL} is a {@code WILDCARD_COLUMN} (it contains {@code --}) whose
     * qualifier names the {@code SUPP--} Child entry <b>exactly</b>; {@code ExprPrefixResolver}
     * later rewrites it to {@code SUPPAE.QVAL}. One predicate for every surface: it is judged in a
     * Check and in a Binding alike.
     */
    @Test
    void aTemplateQualifiedReadOfAChildEntryIsUndeclared()
    {
        Rule rule = ruleJoining("SUPP--", null, "USUBJID", "IDVAR", "IDVARVAL");
        rule.getMatchDatasets().get(0).setChild(Boolean.TRUE);
        assertEquals(List.of(StageAErrorKind.DOTTED_REF_UNDECLARED),
                kinds(check(rule, "SUPP--.QVAL == \"x\"")), "SUPP--.QVAL in a Check");
        assertEquals(List.of(StageAErrorKind.DOTTED_REF_UNDECLARED),
                kinds(check(rule, "SUPP--.**VAL == \"x\"")), "SUPP--.**VAL in a Check");
        rule.setCompiledBindings(List.of(binding("$q", "SUPP--.QVAL")));
        assertTrue(
                kinds(check(rule, "$q == \"x\"")).contains(StageAErrorKind.DOTTED_REF_UNDECLARED),
                "SUPP--.QVAL in a Binding");
        // control: the same reads against an ORDINARY SUPP-- entry are declared
        rule.getMatchDatasets().get(0).setChild(Boolean.FALSE);
        assertFalse(
                kinds(check(rule, "$q == \"x\"")).contains(StageAErrorKind.DOTTED_REF_UNDECLARED));
        rule.setCompiledBindings(null);
        assertFalse(kinds(check(rule, "SUPP--.QVAL == \"x\""))
                .contains(StageAErrorKind.DOTTED_REF_UNDECLARED));
    }


    @Test
    void aDottedReadOfAnOrdinaryTemplateEntryStaysDeferred()
    {
        // Control for the two above: the same reads against the same names WITHOUT Child: true
        // are what they were — deferred while the template remains, clean when concrete.
        assertEquals(List.of(),
                check(ruleJoining("SUPP--", null, "USUBJID"), "SUPPAE.QVAL == \"x\"").findings());
        assertEquals(List.of(),
                check(ruleJoining("SUPP--", null, "USUBJID"), "DM.AGE > 30").findings(),
                "a qualifier that is no instance of the template is still deferred, as before");
        assertEquals(List.of(),
                check(ruleJoining("AE", null, "USUBJID"), "AE.AESMIE != \"Y\"").findings());
    }


    @Test
    void aDottedOutputVariableOfAChildParentIsServed()
    {
        // M2 of the retired arm: CG0043 with Output_Variables: [AE.AESMIE] was silently omitted;
        // since W4 the parent part serves it.
        Rule rule = ruleJoining("AE", null, "USUBJID", "IDVAR", "IDVARVAL");
        rule.getMatchDatasets().get(0).setChild(Boolean.TRUE);
        net.cumba.corej.core.model.Outcome outcome = new net.cumba.corej.core.model.Outcome();
        rule.setOutcome(outcome);
        for (String output : List.of("AE.AESMIE", "AE.${QNAM}", "AE.**TERM", "${IDVAR}.AESMIE",
                "CM.CMTRT"))
        {
            outcome.setOutputVariables(List.of("QNAM", output));
            assertEquals(List.of(), check(rule, "QNAM == \"AESOSP\"").findings(), output);
        }
        // the child's own template is no parent
        Rule supp = ruleJoining("SUPP--", null, "USUBJID", "IDVAR", "IDVARVAL");
        supp.getMatchDatasets().get(0).setChild(Boolean.TRUE);
        supp.setOutcome(outcome);
        outcome.setOutputVariables(List.of("SUPP--.QVAL"));
        assertEquals(List.of(StageAErrorKind.DOTTED_REF_UNDECLARED),
                kinds(check(supp, "QNAM == \"AESOSP\"")));
    }


    @Test
    void theLoaderLoadsADottedReadOfAChildParent() throws Exception
    {
        RulePackage pkg = RulePackageLoader
                .loadFromString(KeyedJoinFixtures.declared("{\"rules\":{\"X-1\":{\"Core\":{\"Id\":"
                        + "\"X-1\"},\"Match_Datasets\":[{\"Name\":\"AE\",\"Child\":true,\"Keys\":"
                        + "[\"USUBJID\",\"IDVAR\",\"IDVARVAL\"]}],\"Check\":{\"expression\":"
                        + "\"AE.AESMIE != \\\"Y\\\"\"}}}}"));
        Rule rule = pkg.getRules().get("X-1");
        assertNull(rule.getLoadError(), "parked by DOTTED_REF_CHILD_ENTRY before W4");
        assertNotNull(rule.getCheckExpr());
    }


    @Test
    void aDeclaredDottedRefIsClean()
    {
        // POSITIVE CONTROL — the 192 shipped (rule, qualifier) pairs all have this shape. The
        // absent-from-the-RUN case is a different cause entirely and must stay silent here: it is
        // legitimate and takes the rule-expected default value.
        StageAReport report = check(ruleJoining("DM", "left", "USUBJID"), "DM.AGE > 30");
        assertEquals(List.of(), report.findings());
    }


    @Test
    void anUndeclaredDottedRefIsDeferredWhileATemplateEntryRemains()
    {
        // Same deferral as the _matched_ flag's, and by the SAME predicate
        // (anyTemplateEntryName): SUPP-- may specialise to SUPPDM, so the load-time pass must not
        // park on a guess.
        StageAReport report = check(ruleJoining("SUPP--", "left", "USUBJID"), "SUPPDM.QVAL > 30");
        assertEquals(List.of(), report.findings());
    }


    @Test
    void aTemplatedDottedNameIsJudgedAsAQualifiedWildcard()
    {
        // MEASURED, not reasoned: OperandClassifier tests isWildcard FIRST, so `ADSL.PH${*}SDT`
        // classifies as WILDCARD_COLUMN and is not a DOTTED_REF at all. ⭐ Since QNU N27 the
        // undeclared arm judges a qualified wildcard with a CONCRETE qualifier too (it reads
        // through
        // that join exactly as ADSL.X does) — so ADSL, undeclared here, is reported, by the
        // wildcard arm's message rather than the DOTTED_REF one. Until N27 this pinned silence.
        Rule rule = ruleJoining("AE", "left", "USUBJID");
        StageAReport report = check(rule, "PHSDTM not in ADSL.PH${*}SDT");
        assertEquals(List.of(StageAErrorKind.DOTTED_REF_UNDECLARED), kinds(report));
        assertTrue(report.findings().get(0).toString().contains("a qualified template reads"),
                String.valueOf(report.findings()));
    }


    @Test
    void anUndeclaredDottedRefInsideAPresenceCallIsClean()
    {
        // ⛔ NOT an authoring error: var_exists(DM.ARM) is a pure metadata question against DM's
        // own inventory — no join is built and none is needed. Three tests in this repo pin that
        // shape (StudyRuleClassifierTest ×2, AbsentDatasetSkipTest's split-domain F2 case), and
        // they are what turned this from a reasoned exclusion into a measured one.
        StageAReport report = check(ruleJoining("AE", "left", "USUBJID"),
                "var_exists(DM.ARM) and empty(X)");
        assertEquals(List.of(), report.findings());
    }


    @Test
    void anUndeclaredDottedRefInABindingExpressionIsAlsoCaught()
    {
        // Bindings carry 0 dotted refs in the shipped corpus, so this arm too is instrument-only.
        Rule rule = ruleJoining("AE", "left", "USUBJID");
        rule.setCompiledBindings(List.of(binding("$x", "DM.AGE")));
        StageAReport report = check(rule, "AGE > 0");
        assertTrue(kinds(report).contains(StageAErrorKind.DOTTED_REF_UNDECLARED),
                String.valueOf(report.findings()));
    }


    private static Rule ruleWithFilter(String filter)
    {
        Rule rule = ruleJoining("AE", "left", "USUBJID");
        rule.getMatchDatasets().get(0).setFilter(filter);
        return rule;
    }


    @Test
    void aPlainColumnFilterIsClean()
    {
        StageAReport report = check(ruleWithFilter("AEOUT == \"FATAL\" and non_empty(AESEQ)"),
                "not AE._matched_");
        assertEquals(List.of(), report.findings());
    }


    @Test
    void aDottedFilterReferenceIsALeftSideError()
    {
        StageAReport report = check(ruleWithFilter("AEOUT == DM.ARM"), "not AE._matched_");
        assertEquals(List.of(StageAErrorKind.FILTER_LEFT_REFERENCE), kinds(report));
    }


    @Test
    void aBindingRefInAFilterIsALeftSideError()
    {
        StageAReport report = check(ruleWithFilter("AEOUT in $fatal_terms"), "not AE._matched_");
        assertEquals(List.of(StageAErrorKind.FILTER_LEFT_REFERENCE), kinds(report));
    }


    @Test
    void aWildcardInAFilterIsInvalid()
    {
        StageAReport report = check(ruleWithFilter("--OUT == \"FATAL\""), "not AE._matched_");
        assertEquals(List.of(StageAErrorKind.FILTER_INVALID), kinds(report));
    }


    @Test
    void anUnparseableFilterIsInvalid()
    {
        StageAReport report = check(ruleWithFilter("AEOUT == "), "not AE._matched_");
        assertEquals(List.of(StageAErrorKind.FILTER_INVALID), kinds(report));
        assertTrue(report.findings().get(0).toString().contains("does not parse"));
    }


    @Test
    void aFilterOnAKeylessEntryIsInvalid()
    {
        Rule rule = ruleJoining("AE", "left");
        rule.getMatchDatasets().get(0).setFilter("AEOUT == \"FATAL\"");
        // the flagless Check keeps the keyless entry itself legal — only the filter is checked
        // (DTHFL, not AETERM: an AE-prefixed bare ref would trip the D62 observe heuristic)
        StageAReport report = check(rule, "empty(DTHFL)");
        assertEquals(List.of(StageAErrorKind.FILTER_INVALID), kinds(report));
    }


    @Test
    void aFilterOnAChildEntryIsInvalid()
    {
        Rule rule = ruleJoining("AE", "left", "USUBJID");
        rule.getMatchDatasets().get(0).setChild(Boolean.TRUE);
        rule.getMatchDatasets().get(0).setFilter("AEOUT == \"FATAL\"");
        StageAReport report = check(rule, "empty(DTHFL)");
        assertEquals(List.of(StageAErrorKind.FILTER_INVALID), kinds(report));
    }


    @Test
    void matchedFlagInValuePositionIsInvalid()
    {
        StageAReport report = check(ruleJoining("AE", "left", "USUBJID"), "AE._matched_ == \"Y\"");
        assertTrue(kinds(report).contains(StageAErrorKind.MATCHED_FLAG_INVALID));
        assertTrue(report.findings().stream()
                .anyMatch(f -> f.toString().contains("boolean condition")));
    }

    // ------------------------------------------------------------------
    // The type checks — PARAMETER_TYPE, armed since PLAN-stage-a-parameter-type-arming
    // ------------------------------------------------------------------


    @Test
    void knownTypeConflictsAreArmedAndPark()
    {
        // Armed 2026-10-01 after the plan's probe measured zero over both corpora, the rulespecs
        // and the run-time expanded rules; a known-vs-known conflict now parks the rule.
        assertTrue(StageAErrorKind.PARAMETER_TYPE.armed());
        StageAReport report = check("len(AEOUT) == \"5\"");
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(report));
        assertEquals(report.findings(), report.armedFindings());
        assertTrue(report.observedFindings().isEmpty());
    }


    @Test
    void nonBooleanLogicalOperandsAreFindings()
    {
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("upper(AEOUT) and empty(AESEV)")));
        // a Check whose root is a known non-boolean
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(check("upper(AEOUT)")));
    }


    @Test
    void arithmeticOverAKnownStringIsAFinding()
    {
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(check("upper(AEOUT) + 1 > 2")));
        assertEquals(List.of(), check("AESEQ + 1 > 2").findings());
    }


    @Test
    void aComputedRegexIsAFinding()
    {
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("AEOUT =~ upper(AESEV)")));
        assertEquals(List.of(), check("AEOUT =~ \"^[A-Z]+$\"").findings());
    }


    @Test
    void aScalarMembershipRightHandSideIsAFinding()
    {
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(check("AESEV in 5")));
        // D81d: a collection LEFT operand is a legal collection shape (10 corpus rules)
        assertEquals(List.of(), check("[AESTDTC, AEENDTC] in $set").findings());
    }

    // ------------------------------------------------------------------
    // Observe-only checks
    // ------------------------------------------------------------------


    @Test
    void anUnqualifiedMergedColumnIsObservedNotParked()
    {
        // D62 / D62a: the three SUPPAE rules read AESMIE bare and work today — observe only.
        Rule rule = new Rule();
        MatchDataset match = new MatchDataset();
        match.setName("AE");
        rule.setMatchDatasets(List.of(match));
        StageAReport bare = check(rule, "empty(AESMIE)");
        assertEquals(List.of(StageAErrorKind.MERGED_COLUMN_UNQUALIFIED), kinds(bare));
        assertTrue(bare.armedFindings().isEmpty());
        // a qualified reference is what D62 asks for
        assertEquals(List.of(), check(rule, "empty(AE.AESMIE)").findings());
    }


    @Test
    void anUnknownElementIsObservedNotParked()
    {
        StageAReport report = check("frobnicate(AEOUT)");
        assertEquals(List.of(StageAErrorKind.UNKNOWN_ELEMENT), kinds(report));
        assertTrue(report.armedFindings().isEmpty());
    }


    @Test
    void theNativeDispatchOnlyCallsAreKnown()
    {
        // ExprCompiler dispatches these by name outside the registry; they must not read as
        // unknown elements (12 corpus rules use them).
        assertEquals(List.of(),
                check("not has_next_corresponding_record(SJENDTC, SJSTDTC, "
                        + "by=SJSEQ, keep_missings=false, relation=\"<=\", within=USUBJID)")
                                .findings());
        assertEquals(List.of(),
                check("is_sorted_by(AESEQ, by=[asc(AESTDTC)], within=USUBJID)").findings());
    }

    // ------------------------------------------------------------------
    // The temporal surface (phase 3b — SPEC §5, D20/D22/D27/D55)
    // ------------------------------------------------------------------


    @Test
    void dateAndTimeAreRealConversions()
    {
        StageAReport report = check("date(AESTDTC) == date(AEENDTC)");
        assertEquals(List.of(), report.findings());
        assertEquals(Primitive.DATE, root(report).children().get(0).type());
        assertEquals(Primitive.DATE, root(report).children().get(1).type());
        StageAReport time = check("time(AESTTIM) == time(AEENTIM)");
        assertEquals(List.of(), time.findings());
        assertEquals(Primitive.TIME, root(time).children().get(0).type());
    }


    @Test
    void partAccessorsTakeADateAndCarryTheirBase()
    {
        // D20: date_part/time_part are ordinary functions over a date. The corpus spelling
        // date_part(COLUMN) stays clean (a column is stage B's to type).
        StageAReport report = check("date_part(ADTM) != date(ADT)");
        assertEquals(List.of(), report.findings());
        assertEquals(Primitive.DATE, root(report).children().get(0).type());
        StageAReport time = check("time_part(date(ADTM)) != time(ATM)");
        assertEquals(List.of(), time.findings());
        assertEquals(Primitive.TIME, root(time).children().get(0).type());
        // A known non-date argument is the (armed) PARAMETER_TYPE finding.
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("date_part(5) == date(ADT)")));
    }


    @Test
    void hullBoundsOverloadOnTheTemporalBase()
    {
        // D22: earliest_possible/latest_possible follow their argument's base; date by default.
        StageAReport date = check("date(earliest_possible(AESTDTC)) <= latest_possible(AEENDTC)");
        assertEquals(List.of(), date.findings());
        assertEquals(Primitive.DATE, root(date).children().get(1).type());
        StageAReport time = check("earliest_possible(time(AESTTIM)) <= time(AEENTIM)");
        assertEquals(List.of(), time.findings());
        assertEquals(Primitive.TIME, root(time).children().get(0).type());
    }


    @Test
    void dateOverANumberIsRefusedAsTheD55Shape()
    {
        // D55's static shadow: a statically NUMBER argument is refused at load with the
        // date_from_sas_* rewrite named (a numeric COLUMN is stage B's bind gate).
        StageAReport report = check("date(5) == date(AEENDTC)");
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(report));
        // T3-fix: the advice names what the language offers — an ISO 8601 text — and says a SAS
        // numeric date has no conversion yet (SPEC §5.4); date_from_sas_* do not exist
        String message = report.findings().get(0).message();
        assertTrue(message.contains("ISO 8601 text") && message.contains("no conversion"), message);
        assertFalse(message.contains("date_from_sas"), message);
        assertTrue(check("time(3) == time(AESTTM)").findings().get(0).message()
                .contains("ISO 8601 text"));
    }


    @Test
    void mixedDateStringComparisonIsObservedAndNoLongerVacuous()
    {
        // §5.2: BOTH sides must be date — a date against a statically-known string is the mixed
        // pair. ⚠ Observe-only in 3b: the rulespec parity harness carries exactly one such
        // spelling (EMPTYSTR-date-not-equal-empty, date(X) != "") expecting EXECUTED, so the
        // arming discipline (zero newly parked over the shipped gates) keeps this from parking
        // until 3c respells that spec.
        Rule rule = new Rule();
        StageAReport report = StageAChecker.runAndApply(rule,
                levels(CheckExpressionParser.parse("date(AESTDTC) == \"2012-06-15\"")));
        assertNull(rule.getLoadError(), "observe-only: must not park");
        assertEquals(List.of(StageAErrorKind.MIXED_DATE_STRING_COMPARISON), kinds(report));
        assertTrue(report.findings().get(0).toString().contains("date/time and string"));
        // The corpus' transitional one-sided spelling is not even an observation: a bare column
        // dereferences to unknown, not string.
        assertEquals(List.of(), check("date(AESTDTC) != DTHDTC").findings());
    }


    /**
     * ⭐ <b>Review round 1, finding 3</b> ({@code plans/done/PLAN-membership-as-equality.md} phase
     * 1a). {@code StageAChecker.membership} now names the temporal/string mix the way
     * {@code comparison} does, instead of the generic disagreement — and the branch was shipped
     * with <b>no test at all</b>.
     *
     * <p>
     * ⚠⚠ Two things are asserted, not one. The REJECTION is not new — {@code compatible(DATE,
     * STRING)} was already false — so pinning only "this errors" would have passed either side of
     * the change. What is new is the <b>kind</b>: {@code MIXED_DATE_STRING_COMPARISON} in place of
     * {@code PARAMETER_TYPE}, which any consumer keying on the old kind silently stops seeing. Both
     * the kind and the actionable wording are pinned here.
     * </p>
     */
    @Test
    void membershipNamesTheTemporalStringMixTheWayComparisonDoes()
    {
        StageAReport report = check("date(AESTDTC) in [\"2012-06-15\"]");
        assertEquals(List.of(StageAErrorKind.MIXED_DATE_STRING_COMPARISON), kinds(report),
                "the KIND changed from PARAMETER_TYPE — that is the half a rejection test misses");
        assertTrue(report.findings().get(0).toString().contains("date/time and string"));
        assertTrue(report.findings().get(0).toString().contains("date(...)"),
                "the message must say how to fix it, which is why it replaced the generic one");
    }


    /**
     * The other side of the same branch: the authoring the message prescribes must LOAD. ⛔ A
     * type-error test without this arm cannot distinguish "rejects the mix" from "rejects
     * membership over a date".
     */
    @Test
    void aTemporalMembershipOverConvertedMembersIsClean()
    {
        assertEquals(List.of(), check("date(AESTDTC) in [date(\"2012-06-15\")]").findings());
        // ⭐ Review round 2, finding 4: the TIME spelling is the one the round-1 HIGH exists for,
        // and nothing checked that it even loads. evaluate() in TemporalMembershipTest bypasses
        // Stage A entirely, so this is the only place it is covered.
        assertEquals(List.of(), check("time(AESTTM) in [time(\"09:15\")]").findings());
    }


    @Test
    void minDateAndMaxDateBindingsTypeAsDate()
    {
        // Review 0b / coordinator 2026-09-16: the two date-valued operations type as date, so a
        // binding reference meets the §5.2 operator as a date — Review 0's "no edit" sites
        // ($min_ds_dsstdtc against date(DSSTDTC)) stay legal…
        Rule rule = new Rule();
        rule.setCompiledBindings(List.of(new CompiledBinding("$min_ds_dsstdtc",
                CheckExpressionParser.parse("min_date(DSSTDTC, group=[USUBJID])"), List.of(),
                null)));
        StageAReport report = check(rule, "date(DSSTDTC) == $min_ds_dsstdtc");
        assertEquals(List.of(), report.findings());
        assertEquals(Primitive.DATE, root(report).children().get(1).type());
        // …and a string literal against the same binding is the observe-only §5.2 mixed pair (the
        // kind is not armed; its javadoc says why).
        StageAReport mixed = check(rule, "$min_ds_dsstdtc == \"2012-06-15\"");
        assertEquals(List.of(StageAErrorKind.MIXED_DATE_STRING_COMPARISON), kinds(mixed));
    }


    @Test
    void earliestDateAndLatestDateTypeAsDateWithDateParameters()
    {
        // PLAN-scalar-date-extremes S3: the pair extremes are DATE-valued like min_date /
        // max_date (ElementTable), and their two parameters are DATE — a column meets them, a
        // DATE-typed binding meets them, a string literal is the PARAMETER_TYPE finding.
        Rule rule = new Rule();
        rule.setCompiledBindings(List.of(new CompiledBinding("$own",
                CheckExpressionParser.parse("min_date(EXSTDTC, group=[USUBJID])"), List.of(),
                null)));
        StageAReport report = check(rule, "date(RFXSTDTC) != earliest_date($own, EXSTDTC)");
        assertEquals(List.of(), report.findings());
        assertEquals(Primitive.DATE, root(report).children().get(1).type());
        assertEquals(Primitive.DATE,
                root(check("date(X) == latest_date(A, B)")).children().get(1).type());
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("empty(earliest_date(A, \"2012-06-15\"))")));
        assertEquals(List.of(), check("empty(earliest_date(A, date(\"2012-06-15\")))").findings());
        // and the DATE result meets a string literal as the observe-only §5.2 mixed pair
        assertEquals(List.of(StageAErrorKind.MIXED_DATE_STRING_COMPARISON),
                kinds(check("latest_date(A, B) == \"2012-06-15\"")));
    }


    @Test
    void theFourPredicatesAreBooleanWithTypedOperands()
    {
        StageAReport report = check("date_contains(RFSTDTC, AESTDTC) and date_overlaps(A, B)"
                + " and time_contains(T1, T2) and time_overlaps(T1, T2)");
        assertEquals(List.of(), report.findings());
        assertEquals(Primitive.BOOLEAN, root(report).children().get(0).type());
        // D27a/§1.2: a statically-known string operand needs an explicit conversion.
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("date_contains(RFSTDTC, \"2012-06-15\")")));
        // And the conversions satisfy the parameter, cross-checking the typed flow end to end.
        assertEquals(List.of(),
                check("date_contains(date(RFSTDTC), date(\"2012-06-15\"))").findings());
    }

    // ------------------------------------------------------------------
    // runAndApply — the park path
    // ------------------------------------------------------------------


    @Test
    void armedFindingsParkThroughLoadError()
    {
        Rule rule = new Rule();
        StageAReport report = StageAChecker.runAndApply(rule,
                levels(CheckExpressionParser.parse("AESEV in [1, \"a\"]")));
        assertEquals(1, report.armedFindings().size());
        assertNotNull(rule.getLoadError());
        assertTrue(rule.getLoadError().startsWith("stage A: "));
    }


    @Test
    void observedFindingsDoNotPark()
    {
        // UNKNOWN_ELEMENT is observe-only (PARAMETER_TYPE, which stood here, is armed since
        // PLAN-stage-a-parameter-type-arming)
        Rule rule = new Rule();
        StageAChecker.runAndApply(rule, levels(CheckExpressionParser.parse("frobnicate(AEOUT)")));
        assertNull(rule.getLoadError());
    }


    @Test
    void anEarlierLoadErrorIsAppendedToNotClobbered()
    {
        Rule rule = new Rule();
        rule.setLoadError("earlier cause");
        StageAChecker.runAndApply(rule, levels(CheckExpressionParser.parse("AESEV in [1, \"a\"]")));
        assertTrue(rule.getLoadError().startsWith("earlier cause; stage A: "));
    }

    // ------------------------------------------------------------------
    // Loader integration — spec §9's stage-A row end to end
    // ------------------------------------------------------------------


    private static Rule load(String expression) throws Exception
    {
        RulePackage pkg = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(
                "{\"rules\":{\"X-1\":{\"Core\":{\"Id\":\"X-1\"},\"Check\":{\"expression\":\""
                        + expression.replace("\"", "\\\"") + "\"}}}}"));
        return pkg.getRules().get("X-1");
    }


    @Test
    void theLoaderParksAnArmedStageAFinding() throws Exception
    {
        Rule rule = load("AESEV in [1, \"a\"]");
        assertNotNull(rule.getLoadError());
        assertTrue(rule.getLoadError().contains("stage A"));
        assertNull(rule.getCheckExpr());
    }


    @Test
    void theLoaderKeepsACleanRuleUnparked() throws Exception
    {
        Rule rule = load("empty(AEOUT) and AESEQ > 5");
        assertNull(rule.getLoadError());
        assertNotNull(rule.getCheckExpr());
    }


    @Test
    void theObserverSeesEveryCheckedRule()
    {
        List<String> seen = new ArrayList<>();
        java.util.function.BiConsumer<Rule, StageAReport> previous = StageAChecker
                .setObserver((rule, report) -> seen.add(String.valueOf(report.findings())));
        try
        {
            check("empty(AEOUT)");
        }
        finally
        {
            StageAChecker.setObserver(previous);
        }
        // check() does not notify — only runAndApply does; prove the null-reset path too.
        assertTrue(seen.isEmpty());
        StageAChecker.runAndApply(new Rule(), levels(CheckExpressionParser.parse("empty(AEOUT)")));
    }


    /**
     * Combined review of runbook W2–W8, XCUT H1: a declared row reader
     * ({@code FunctionDescriptor.readingRows} — {@code row_max}, whose only operand is a static
     * pattern) is at least RECORD level, the same flag {@code DomainScan} reads.
     */
    @Test
    void aDeclaredRowReaderIsRecordLevelWithoutAColumnOperand()
    {
        StageAReport report = check("row_max(name_pattern=\"^TR..EDT$\") != \"\"");
        assertEquals(Level.RECORD, root(report).level());
        assertEquals(List.of(), kinds(report));
    }


    /**
     * Combined review of runbook W2–W8, XCUT L3: an ungrouped {@code read_value(…, domain=X)} reads
     * ANOTHER dataset and answers one value for the run — {@code DATASET}, as {@code DomainScan}
     * classifies it. Pre-fix Stage A joined its column arguments and typed it {@code RECORD}, so
     * the two calculi disagreed on the same call.
     */
    @Test
    void anUngroupedForeignReadValueIsDatasetLevelAsDomainScanSays()
    {
        String source = "read_value(TSVAL, domain=TS, filter=(TSPARMCD == \"SPECIES\"),"
                + " mode=\"FIRST\") == \"RAT\"";
        assertEquals(net.cumba.corej.core.expr.eval.Domain.DATASET,
                net.cumba.corej.core.expr.eval.DomainScan.infer(CheckExpressionParser.parse(source),
                        net.cumba.corej.core.expr.eval.BindingDomains.NONE),
                "the DomainScan side of the agreement");
        assertEquals(Level.DATASET, root(check(source)).level(),
                "Stage A must agree: the foreign read is one value for the run, not per row");
        // The grouped arm keeps precedence: a grouped foreign read is per primary group, never
        // folded to one value for the run by the new arm.
        String grouped = "read_value(TSVAL, domain=TS, filter=(TSPARMCD == \"SPECIES\"),"
                + " mode=\"FIRST\", group=[USUBJID]) == \"RAT\"";
        assertNotEquals(Level.DATASET, root(check(grouped)).level(),
                "a grouped read_value keeps its group(K) granularity");
    }

    // ------------------------------------------------------------------
    // PLAN-qualified-name-uniformity-review phase 3 — N17, N26, N27: the qualified surfaces the
    // undeclared / Child arms did not reach. Each test was RED before its arm.
    // ------------------------------------------------------------------


    private static Rule withOutputs(Rule rule, String... outputVariables)
    {
        net.cumba.corej.core.model.Outcome outcome = new net.cumba.corej.core.model.Outcome();
        outcome.setOutputVariables(List.of(outputVariables));
        rule.setOutcome(outcome);
        return rule;
    }


    /**
     * N17: an {@code Output_Variables} entry naming an undeclared dataset is omitted from every
     * finding at run time; the Check side files {@code DOTTED_REF_UNDECLARED} for the same
     * spelling, the output side filed nothing. Same observe-only kind now — never a load error.
     */
    @Test
    void anUndeclaredDottedOutputVariableIsAnObserveOnlyFinding()
    {
        StageAReport report = check(
                withOutputs(ruleJoining("AE", "left", "USUBJID"), "QNAM", "DM.ARM"),
                "QNAM == \"x\"");
        assertEquals(List.of(StageAErrorKind.DOTTED_REF_UNDECLARED), kinds(report));
        assertEquals(List.of(), report.armedFindings(), "observe-only, as on the Check side");
        String message = report.findings().get(0).toString();
        assertTrue(message.contains("Output_Variables entry DM.ARM"), message);
        // controls: declared; a ${…} / -- qualifier (an authored ${IDVAR}.X is a driver template,
        // refused at load by RulePackageLoader.validateOutputVariableDriverTemplates since
        // PLAN-bugfix-engine-define OV — stage A itself stays silent on it); a case-only difference
        // (resolves ignoring case, P-19 / MET #6 — asserted below); a template entry name
        // (deferred); a per-VARIABLE rule, where the runner reports the entry as its own
        // identifier (Fix #18)
        assertEquals(List.of(),
                check(withOutputs(ruleJoining("AE", "left", "USUBJID"), "AE.AETERM"),
                        "QNAM == \"x\"").findings());
        assertEquals(List.of(), check(
                withOutputs(ruleJoining("AE", "left", "USUBJID"), "${IDVAR}.X", "SUPP--.QVAL"),
                "QNAM == \"x\"").findings());
        // W3d (P-19): a case-only difference names the entry — the naming lint reports it,
        // observe-only, and the undeclared arm stays silent
        assertEquals(List.of(StageAErrorKind.QUALIFIER_CASE),
                kinds(check(withOutputs(ruleJoining("AE", "left", "USUBJID"), "ae.AETERM"),
                        "QNAM == \"x\"")));
        assertEquals(List.of(),
                check(withOutputs(ruleJoining("SUPP--", "left", "USUBJID"), "DM.ARM"),
                        "QNAM == \"x\"").findings());
        assertEquals(List.of(),
                check(withOutputs(new Rule(), "AE.AETRTEM"), "varname() == \"AETRTEM\"")
                        .findings());
    }


    /**
     * N26 retired with the Child arm (W4): a {@code colref} / {@code find_vars} literal naming a
     * Child parent reads the merged view's parent part, as the authored {@code AE.AESMIE} does; the
     * respelled {@code colref(concat(RDOMAIN, ".", IDVAR))} (MQ1) has no literal qualifier and is
     * judged nowhere. The child's own template stays undeclared.
     */
    @Test
    void aColrefOrFindVarsNameOfAChildParentIsServed()
    {
        Rule rule = ruleJoining("AE", null, "USUBJID", "IDVAR", "IDVARVAL");
        rule.getMatchDatasets().get(0).setChild(Boolean.TRUE);
        for (String expression : List.of("colref(\"AE.AESMIE\") != \"Y\"",
                "count(find_vars(\"AE.AES*\")) > 0",
                "str(IDVARVAL) != str(colref(concat(RDOMAIN, \".\", IDVAR)))"))
        {
            assertEquals(List.of(), check(rule, expression).findings(), expression);
        }
        Rule supp = ruleJoining("SUPP--", null, "USUBJID", "IDVAR", "IDVARVAL");
        supp.getMatchDatasets().get(0).setChild(Boolean.TRUE);
        assertEquals(List.of(StageAErrorKind.DOTTED_REF_UNDECLARED),
                kinds(check(supp, "colref(\"SUPPAE.QVAL\") == \"x\"")));
    }


    /**
     * N27: a qualified TEMPLATE operand ({@code DM.${V}}, {@code ADSL.X${*}}, {@code AE.**TERM})
     * reads through the join of its concrete qualifier, so an undeclared one is judged by the
     * observe-only undeclared arm like {@code DM.X} — it was judged by the Child arm only.
     */
    @Test
    void anUndeclaredQualifiedTemplateOperandIsAnObserveOnlyFinding()
    {
        for (String expression : List.of("DM.**TERM != \"x\"", "X in DM.Q${*}V"))
        {
            StageAReport report = check(ruleJoining("AE", "left", "USUBJID"), expression);
            assertEquals(List.of(StageAErrorKind.DOTTED_REF_UNDECLARED), kinds(report), expression);
            assertEquals(List.of(), report.armedFindings(), expression);
        }
        // controls: declared, and a -- qualifier resolved later against a concrete entry
        assertEquals(List.of(),
                check(ruleJoining("DM", "left", "USUBJID"), "DM.**TERM != \"x\"").findings());
        // W3d (P-19): a qualifier whose CASE alone differs from an entry's names the entry — the
        // naming lint reports the spelling (observe-only), the undeclared arm stays silent
        StageAReport caseOnly = check(ruleJoining("dm", "left", "USUBJID"), "X in DM.Q${*}V");
        assertEquals(List.of(StageAErrorKind.QUALIFIER_CASE), kinds(caseOnly));
        assertEquals(List.of(), caseOnly.armedFindings());
        assertEquals(List.of(),
                check(ruleJoining("SUPPAE", "left", "USUBJID"), "SUPP--.QVAL != \"x\"").findings());
    }


    /**
     * {@code PLAN-merged-evaluation-table} W3d, P-19 / MET #6 — the naming lint: a qualifier that
     * names its {@code Match_Datasets} entry by letter case only is reported, observe-only, on
     * every qualified surface (a dotted operand, a {@code _matched_} flag, a {@code colref} /
     * {@code find_vars} literal, an {@code Output_Variables} entry); the correctly cased spelling
     * reports nothing (the planted control), and the entry is still found — no undeclared arm
     * fires.
     */
    @Test
    void aLowerCaseQualifierIsReportedByTheNamingLintAndStillNamesItsEntry()
    {
        for (String expression : List.of("dm.ARM == \"x\"", "not dm._matched_",
                "colref(\"dm.ARM\") == \"x\"", "count(find_vars(\"dm.AR*\")) > 0"))
        {
            StageAReport report = check(ruleJoining("DM", "left", "USUBJID"), expression);
            assertEquals(List.of(StageAErrorKind.QUALIFIER_CASE), kinds(report), expression);
            assertEquals(List.of(), report.armedFindings(), expression);
            String message = report.findings().get(0).toString();
            assertTrue(message.contains("qualifier dm") && message.contains("named DM"), message);
        }
        StageAReport output = check(withOutputs(ruleJoining("DM", "left", "USUBJID"), "dm.ARM"),
                "QNAM == \"x\"");
        assertEquals(List.of(StageAErrorKind.QUALIFIER_CASE), kinds(output));
        // controls: the upper-case spelling reports nothing on every surface
        for (String expression : List.of("DM.ARM == \"x\"", "not DM._matched_",
                "colref(\"DM.ARM\") == \"x\"", "count(find_vars(\"DM.AR*\")) > 0"))
        {
            assertEquals(List.of(),
                    check(ruleJoining("DM", "left", "USUBJID"), expression).findings(), expression);
        }
        assertEquals(List.of(),
                check(withOutputs(ruleJoining("DM", "left", "USUBJID"), "DM.ARM"), "QNAM == \"x\"")
                        .findings());
        // a template entry name is instantiated, not compared by case
        assertEquals(List.of(),
                check(ruleJoining("SUPP--", "left", "USUBJID"), "suppae.QVAL != \"x\"").findings());
    }

    // ------------------------------------------------------------------
    // PLAN-stage-a-parameter-type-arming §3.1 — the four shapes the checker could not type
    // ------------------------------------------------------------------


    /** A rule carrying the compiled bindings {@code name → source}, in that order. */
    private static Rule withBindings(String... nameAndSource)
    {
        Rule rule = new Rule();
        List<CompiledBinding> bindings = new ArrayList<>();
        for (int i = 0; i < nameAndSource.length; i += 2)
        {
            bindings.add(binding(nameAndSource[i], nameAndSource[i + 1]));
        }
        rule.setCompiledBindings(bindings);
        return rule;
    }


    @Test
    void g1AQuotedDatasetNameAtADatasetReferenceParameterIsNotAFinding()
    {
        // G1 (SPEC §1.1, D10): a dataset reference is a bare TS or a quoted "TS" in a dataset
        // position — exactly the two spellings GroupedAggregate.readDataset accepts. The quoted
        // form used to type as STRING against DATASET_REFERENCE (944 corpus findings).
        for (String expression : List.of("record_count(domain=\"DM\") > 0",
                "record_count(domain=DM) > 0",
                "empty(read_value(TSVAL, domain=\"TS\", mode=\"FIRST\"))",
                "empty(max(AESEQ, domain=\"AE\", group=[USUBJID]))",
                "empty(max_date(AESTDTC, domain=\"AE\", group=[USUBJID]))",
                "empty(min_date(AESTDTC, domain=\"AE\", group=[USUBJID]))",
                "AETERM in distinct(AETERM, domain=\"AE\")"))
        {
            assertEquals(List.of(), check(expression).findings(), expression);
        }
        // negatives: a computed string and a number at domain= are still findings
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("record_count(domain=upper(DM)) > 0")));
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("record_count(domain=5) > 0")));
        assertTrue(check("record_count(domain=upper(DM)) > 0").findings().get(0).message()
                .contains("takes dataset-reference, not string"));
    }


    @Test
    void g2UpperAndLowerOverAListAreTypedAsAListOfStrings()
    {
        // G2 (owner 2026-09-28: "upper allows a list of strings as parameter and returns a
        // list"): the case-folds fold element-wise, so over a list-typed argument the result is
        // list<string>, never the scalar STRING the ElementTable row says — CDISC-CG0370's
        // `IDVAR not in $rdomain_variables_upper` used to fire "the right operand of 'in' must be
        // a list or set, not string".
        Rule rule = withBindings("$names", "natural_key_variables()", "$upper", "upper($names)",
                "$lower", "lower($names)", "$upcase", "upcase($names)", "$lowcase",
                "lowcase($names)");
        for (String expression : List.of("IDVAR not in $upper", "IDVAR in $lower",
                "IDVAR in $upcase", "IDVAR in $lowcase", "IDVAR in upper(natural_key_variables())",
                "IDVAR in lower(find_vars(\"--SEQ\"))"))
        {
            StageAReport report = check(rule, expression);
            assertEquals(List.of(), report.findings(), expression);
        }
        assertEquals(new ExprType.ListOf(Primitive.STRING),
                root(check(rule, "IDVAR not in $upper")).children().get(1).type());
        // the scalar form stays scalar: a known non-boolean root, a string in arithmetic
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(check("upper(AEOUT)")));
        assertEquals(Primitive.STRING,
                root(check("upper(AEOUT) == \"X\"")).children().get(0).type());
        // and the list result is not silently a scalar comparison operand either (armed kind)
        assertEquals(List.of(StageAErrorKind.COMPARISON_WITH_LIST_BINDING),
                kinds(check(rule, "IDVAR == $upper")));
        // the zero-argument spelling is the ARITY finding, never a checker failure
        StageAReport empty = check("upper() == \"\"");
        assertTrue(kinds(empty).contains(StageAErrorKind.ARITY), String.valueOf(kinds(empty)));
        assertFalse(kinds(empty).contains(StageAErrorKind.CHECKER_FAILURE));
    }


    @Test
    void g3ASplicedListBindingIsAcceptedOnlyWhereTheReaderSplices()
    {
        // G3: a $ binding holding a LIST OF NAMES spliced into a column-reference list — accepted
        // exactly where the reader splices (GroupSplice.SPLICE_SLOTS: since W1a BS2b every group=,
        // is_(not_)unique_set's members, values' columns); every other element is still typed,
        // and a reader whose members are not names (is_sorted_by's by= descriptors) refuses.
        Rule rule = withBindings("$nk", "natural_key_variables()", "$fv", "find_vars(\"J.G\")",
                "$cl", "colref([\"A\", \"B\"])", "$scalar", "upper(AETERM)", "$one", "\"S\"",
                "$num", "len(AETERM)");
        // J is a declared join, so the qualified find_vars entry is not an undeclared qualifier;
        // declared n:1 — a view that cannot repeat a record — so the OD-6 gap lint
        // (AGGREGATE_OVER_REPEATED_ROWS, which these $ splices would trip on an n:m view) stays
        // out of this typing pin
        rule.setMatchDatasets(ruleJoining("J", "left", "USUBJID").getMatchDatasets());
        rule.getMatchDatasets().get(0).setCardinality("n:1");
        for (String expression : List.of("is_unique_set([USUBJID, --TESTCD, $nk])",
                "not is_not_unique_set([USUBJID, $nk])",
                "record_count(group=[USUBJID, --TESTCD, $nk]) > 1", "record_count(group=$nk) > 1",
                // find_vars holding QUALIFIED names: the shape passes Stage A; the splice is the
                // rule's ERROR at run time by design (GroupSplice, GroupingUniformityTest)
                "record_count(group=[USUBJID, $fv]) > 1",
                // a string binding is ONE name (GroupSplice, N29)
                "is_unique_set([USUBJID, $one])", "record_count(group=[$one]) > 1",
                // review r1 M1: a splice-shaped $ element contributes its ELEMENT type to the
                // list's homogeneity — one name beside a list of names is not a mixed list
                "is_unique_set([USUBJID, $one, $nk])",
                "record_count(group=[USUBJID, $one, $nk]) > 1",
                // W1a BS2 (PLAN-binding-substitutability C4 / C5, ruled Q1 / Q2): the expression a
                // $ member holds, written as the member, splices exactly as the $ member does — a
                // dataset-level list of names or a single computed name; and the bare operand
                // f($keys) / f(<list expression>) reads as f([…])
                "is_unique_set([USUBJID, --TESTCD, natural_key_variables()])",
                "record_count(group=[USUBJID, natural_key_variables()]) > 1",
                "is_unique_set([USUBJID, upper(\"aeterm\")])",
                "record_count(group=[upper(\"aeterm\")]) > 1", "is_unique_set($nk)",
                "is_unique_set(natural_key_variables())",
                "record_count(group=natural_key_variables()) > 1",
                // W1a BS2b (C6, ruled Q2): the group= of the grouped readers splices like
                // record_count's — $ member, computed member, bare operand, a string as one name
                "empty(max(AESEQ, group=[USUBJID, $nk]))", "empty(max(AESEQ, group=$nk))",
                "empty(max_date(AESTDTC, group=[USUBJID, $nk]))",
                "empty(min_date(AESTDTC, group=natural_key_variables()))",
                "empty(read_value(TSVAL, domain=TS, mode=\"FIRST\", group=[$nk]))",
                "AETERM in distinct(AETERM, group=[USUBJID, $nk])",
                "empty(max(AESEQ, group=[USUBJID, $one]))",
                "empty(max(AESEQ, group=[USUBJID, natural_key_variables()]))",
                "AETERM in distinct(AETERM, group=[USUBJID, natural_key_variables()])",
                // BS2b (keys=): the compiler-dispatched readers' name lists splice too
                "is_unique_relationship(AETERM, keys=[USUBJID, $nk])",
                "is_unique_relationship(AETERM, keys=[USUBJID, natural_key_variables()])",
                "is_inconsistent_across_dataset(AETERM, keys=$nk)",
                "is_last_in_group(by=AESEQ, group=[USUBJID, $nk])",
                "has_mixed_emptiness_within_group(AETERM, group=$nk, qualifying_any_populated=[$one])"))
        {
            assertEquals(List.of(), check(rule, expression).findings(), expression);
        }
        // W1b SK (O16 #3): is_sorted_by's by= splices too — a name list, the expression it
        // holds, each key ascending
        for (String expression : List.of("not is_sorted_by(AESEQ, by=[asc(USUBJID), $nk])",
                "not is_sorted_by(AESEQ, by=[asc(USUBJID), natural_key_variables()])"))
        {
            assertEquals(List.of(), check(rule, expression).findings(), expression);
        }
        // negatives
        for (String expression : List.of("is_unique_set([\"USUBJID\"])",
                "empty(max(AESEQ, group=[USUBJID, $num]))",
                "empty(max(AESEQ, group=[USUBJID, $scalar]))",
                "AETERM in distinct(AETERM, group=[USUBJID, upper(AETERM)])",
                // review r1 L7: a PER-ROW binding can never be spliced (GroupSplice ERRORs on the
                // hand-over Vector) — stage A's derived level is certain for these, so they are
                // refused at load: colref(list) reads per row, upper(AETERM) is per row
                "record_count(group=$cl) > 1", "record_count(group=[USUBJID, $scalar]) > 1",
                "record_count(group=[USUBJID, $num]) > 1", "record_count(group=$num) > 1",
                // BS2: the inline spelling meets the same judgement — a per-row expression or a
                // number is refused where the $ binding holding it is; a quoted name stays a
                // string (W8 D-W8-6), and a non-splicing reader refuses the expression as it
                // refuses the $
                "record_count(group=[USUBJID, upper(AETERM)]) > 1",
                "record_count(group=upper(AETERM)) > 1",
                "record_count(group=[USUBJID, colref([\"A\", \"B\"])]) > 1",
                "is_unique_relationship(AETERM, keys=[USUBJID, $scalar])",
                "is_last_in_group(by=AESEQ, group=[USUBJID, upper(AETERM)])",
                // W1b UC1 (PLAN-engine-gap-unique-computed Q2): is_(not_)unique_set's members
                // admit a per-row VALUE member — but never a per-row LIST (a list is not a key
                // component), bound or inline
                "is_unique_set([USUBJID, $cl])", "is_unique_set([USUBJID, colref([\"A\", \"B\"])])",
                "is_unique_set($cl)"))
        {
            assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(check(rule, expression)),
                    expression);
        }
        // W1b UC1: a per-row scalar member of is_(not_)unique_set is a value key component — the
        // one splice slot where the level admits the per-row spelling (bound ≡ inline, G1); a
        // regex= beside it is the Q4 finding
        for (String expression : List.of("is_unique_set([USUBJID, $scalar])",
                "is_unique_set([USUBJID, upper(AETERM)])", "is_unique_set(upper(AETERM))",
                "is_unique_set([USUBJID, len(AETERM)])", "is_unique_set([USUBJID, $num])",
                "is_not_unique_set([USUBJID, $scalar])"))
        {
            assertEquals(List.of(), check(rule, expression).findings(), expression);
        }
        for (String expression : List.of("is_unique_set([USUBJID, $scalar], regex=\"^\\\\d{4}\")",
                "is_unique_set([USUBJID, upper(AETERM)], regex=\"^\\\\d{4}\")"))
        {
            assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(check(rule, expression)),
                    expression);
            String regex = check(rule, expression).findings().get(0).message();
            assertTrue(regex.contains("regex=") && regex.contains("value member"), regex);
        }
        String groupPerRow = check(rule, "empty(max(AESEQ, group=[USUBJID, $scalar]))").findings()
                .get(0).message();
        assertTrue(groupPerRow.contains("per-row") && groupPerRow.contains("'group' of 'max'"),
                groupPerRow);
        String perRow = check(rule, "record_count(group=$cl) > 1").findings().get(0).message();
        assertTrue(perRow.contains("per-row") && perRow.contains("$cl"), perRow);
        String inlinePerRow = check(rule, "record_count(group=[USUBJID, upper(AETERM)]) > 1")
                .findings().get(0).message();
        assertTrue(inlinePerRow.contains("per-row") && inlinePerRow.contains("upper(AETERM)"),
                inlinePerRow);
        String listMember = check(rule, "is_unique_set([USUBJID, $cl])").findings().get(0)
                .message();
        assertTrue(listMember.contains("not a key component") && listMember.contains("$cl"),
                listMember);
    }


    @Test
    void g4AStringLiteralAtRecordCountsRegexParameterTypesAsRegex()
    {
        // G4 (C1): record_count's regex= is declared REGEX and RecordCount.readRegex accepts a
        // STRING or REGEX literal — CDISC-CG0562's regex="^\d{4}-…" is the one corpus site. Only
        // that parameter: the affix / imatches patterns compile from a /…/ literal alone.
        assertEquals(List.of(),
                check("record_count(group=[USUBJID], regex=\"^\\\\d{4}\") > 1").findings());
        assertEquals(List.of(), check("record_count(group=[USUBJID], regex=/^x/) > 1").findings());
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("record_count(group=[USUBJID], regex=5) > 1")));
        // (a column at regex= dereferences to unknown — stage A judges known-vs-known only;
        // RecordCount.readRegex refuses it at compile time)
        assertEquals(List.of(),
                check("record_count(group=[USUBJID], regex=AETERM) > 1").findings());
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("imatches(AETERM, \"a\")")));
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("prefix_matches(AETERM, \"a\")")));
        assertEquals(List.of(), check("imatches(AETERM, /a/)").findings());
    }

    // ------------------------------------------------------------------
    // PLAN-stage-a-parameter-type-arming §3.2 — the Precondition as a root (Q2 / C2)
    // ------------------------------------------------------------------


    private static Expr pre(String expression)
    {
        return CheckExpressionParser.parse(expression);
    }


    private static net.cumba.corej.core.model.CheckCondition condition(String expression)
    {
        return new net.cumba.corej.core.model.CheckConditionExpression(pre(expression), expression);
    }


    @Test
    void theEngineWrittenGateShapesPassTheCheckerClean()
    {
        // the three availability-gate calls injectInlineOperationGates and the inliners write
        StageAReport report = StageAChecker.check(new Rule(), levels(pre("empty(AETERM)")),
                pre("library_available() and dictionary_available(\"meddra\")"
                        + " and available(var_exists(\"AESEV\"))"));
        assertEquals(List.of(), report.findings());
        assertNotNull(report.typedPrecondition());
        assertEquals(Primitive.BOOLEAN, report.typedPrecondition().type());
        // and no Precondition is no typed Precondition
        assertNull(check("empty(AETERM)").typedPrecondition());
    }


    @Test
    void aPreconditionIsHeldToTheArmedKindsLikeACheckLevel()
    {
        // a wrong arity in the Precondition is the armed ARITY finding, parked through loadError
        Rule rule = new Rule();
        StageAReport report = StageAChecker.runAndApply(rule, levels(pre("empty(AETERM)")),
                pre("library_available(1)"));
        assertEquals(List.of(StageAErrorKind.ARITY), kinds(report));
        assertNotNull(rule.getLoadError());
        assertTrue(rule.getLoadError().startsWith("stage A: ARITY"), rule.getLoadError());
        // a heterogeneous list in the Precondition parks too
        assertEquals(List.of(StageAErrorKind.HETEROGENEOUS_LIST),
                kinds(check2("empty(AETERM)", "AESEV in [1, \"a\"]")));
        // a forward binding reference seen from the Precondition
        Rule bound = withBindings("$later", "upper(AETERM)");
        assertEquals(List.of(), StageAChecker
                .check(bound, levels(pre("empty(AETERM)")), pre("not empty($later)")).findings());
    }


    @Test
    void aPreconditionIsHeldToTheTypeChecksLikeACheckLevel()
    {
        // a wrong parameter type and a non-boolean root are PARAMETER_TYPE findings — armed or
        // observed exactly as the kind is at the time (phase 3 of the plan arms it)
        StageAReport typeError = check2("empty(AETERM)", "dictionary_available(5)");
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(typeError));
        assertFalse(typeError.armedFindings().isEmpty(), "armed since phase 3");
        StageAReport nonBoolean = check2("empty(AETERM)", "upper(AETERM)");
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(nonBoolean));
        assertTrue(nonBoolean.findings().get(0).message().contains(
                "the Precondition root must be boolean"), nonBoolean.findings().toString());
        // the Check root keeps its own wording
        assertTrue(check("upper(AETERM)").findings().get(0).message()
                .contains("the Check root must be boolean"));
    }


    @Test
    void aPreconditionTakesPartInTheMatchDatasetsChecks()
    {
        // a _matched_ flag under an inner join, read only from the Precondition
        Rule rule = ruleJoining("AE", "inner", "USUBJID");
        StageAReport report = StageAChecker.check(rule, levels(pre("empty(X)")),
                pre("not AE._matched_"));
        assertEquals(List.of(StageAErrorKind.MATCHED_FLAG_INNER_JOIN), kinds(report));
    }


    @Test
    void thePreconditionOnlyEntryParksAnArmedFindingAndIsSkippedOnAParkedRule()
    {
        // the entry installEngineInternalPrecondition uses on an already-loaded rule
        Rule rule = new Rule();
        List<String> seen = new ArrayList<>();
        java.util.function.BiConsumer<Rule, StageAReport> previous = StageAChecker
                .setObserver((r, report) -> seen.add("observed"));
        try
        {
            StageAReport report = StageAChecker.runAndApplyPrecondition(rule,
                    pre("library_available(1)"));
            assertEquals(List.of(StageAErrorKind.ARITY), kinds(report));
            assertNull(report.typedLevels().get(Severity.ERROR));
            assertNotNull(report.typedPrecondition());
        }
        finally
        {
            StageAChecker.setObserver(previous);
        }
        assertNotNull(rule.getLoadError());
        assertTrue(rule.getLoadError().startsWith("stage A: ARITY"), rule.getLoadError());
        assertEquals(List.of(), seen, "the observer is not fired a second time for the rule");
        // the bindings' own findings are not re-reported: a binding with a type conflict loads
        // observed (or parked) at load, and the entry re-walks it for its TYPE only
        Rule bound = withBindings("$l", "len(AEOUT) == \"5\"");
        StageAReport clean = StageAChecker.runAndApplyPrecondition(bound,
                pre("library_available()"));
        assertEquals(List.of(), clean.findings());
    }


    @Test
    void theLoaderChecksAnEngineInternalPrecondition() throws Exception
    {
        // through RulePackageLoader.installEngineInternalPrecondition — the documented engine
        // seam for the tier
        Rule rule = load("empty(AEOUT) and AESEQ > 5");
        assertNull(rule.getLoadError());
        RulePackageLoader.installEngineInternalPrecondition(rule,
                condition("library_available(1)"));
        assertNotNull(rule.getLoadError());
        assertTrue(rule.getLoadError().contains("stage A: ARITY"), rule.getLoadError());
        assertNull(rule.getPreconditionExpr(), "a parked Precondition is not raised");
        // a clean gate still raises to the native broadcast form
        Rule clean = load("empty(AEOUT) and AESEQ > 5");
        RulePackageLoader.installEngineInternalPrecondition(clean,
                condition("library_available()"));
        assertNull(clean.getLoadError());
        assertNotNull(clean.getPreconditionExpr());
        // and a parked rule is left alone
        Rule parked = load("empty(AEOUT)");
        parked.setLoadError("earlier cause");
        RulePackageLoader.installEngineInternalPrecondition(parked,
                condition("library_available(1)"));
        assertEquals("earlier cause", parked.getLoadError());
    }


    private static StageAReport check2(String check, String precondition)
    {
        return StageAChecker.check(new Rule(), levels(pre(check)), pre(precondition));
    }

    // ------------------------------------------------------------------
    // Review round 1 fixes (T2-fix1)
    // ------------------------------------------------------------------


    @Test
    void aCaseFoldOverAnUnknownBindingIsUnknown()
    {
        // sem L1: upper($u) over a binding of unknown static type is unknown, not a scalar
        // string — `X in upper($u)` must not be refused as a scalar right operand
        Rule rule = withBindings("$u", "read_value(TSVAL, domain=TS, mode=\"FIRST\")");
        assertEquals(List.of(), check(rule, "IDVAR in upper($u)").findings());
        assertEquals(List.of(), check(rule, "IDVAR in lower($u)").findings());
        // a column keeps the string row: upper(AEOUT) is a string value
        assertEquals(Primitive.STRING,
                root(check("upper(AEOUT) == \"X\"")).children().get(0).type());
    }


    @Test
    void aKnownNonReferenceAtACompilerDispatchedColumnParameterIsRefused()
    {
        // sem L6: the compiler-dispatched grouped callables read their column parameters with a
        // STRICT reader (groupOperandName) — a computed value is never a column there, so stage
        // A refuses the known non-reference (the registry-evaluated functions, which read value
        // vectors, keep accepting a computed scalar: tuple(upper(ARMCD), ARM)).
        for (String expression : List.of(
                "has_mixed_emptiness_within_group(upper(AETERM), group=[USUBJID])",
                "is_last_in_group(by=upper(AESEQ), group=[USUBJID])"))
        {
            StageAReport report = check(expression);
            assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(report), expression);
            // W1b BS2c: is_last_in_group's by= splices now, so a per-row computed member
            // is the splice refusal there; has_mixed_emptiness' name keeps the strict wording
            String message = report.findings().get(0).message();
            assertTrue(message.contains("takes a column reference, not string")
                    || message.contains("cannot splice the per-row member"), message);
        }
        assertEquals(List.of(),
                check("has_mixed_emptiness_within_group(AETERM, group=[USUBJID])").findings());
        assertEquals(List.of(), check("tuple(upper(ARMCD), ARM) not in $set").findings());
    }


    @Test
    void aParameterTypeFindingLocatesItsRootAndOperand()
    {
        // tests M2 / sem L3: the message names the root (Check level / Precondition / binding)
        // and the operand text, so a custom-package author can find the site
        String inCheck = check("len(AEOUT) == \"5\"").findings().get(0).message();
        assertTrue(inCheck.startsWith("Check (ERROR): "), inCheck);
        assertTrue(inCheck.contains("len(AEOUT) == \"5\""), inCheck);
        String inPrecondition = check2("empty(AETERM)", "len(AEOUT) + \"a\" > 1").findings().get(0)
                .message();
        assertTrue(inPrecondition.startsWith("Precondition: "), inPrecondition);
        assertTrue(inPrecondition.contains("len(AEOUT) + \"a\""), inPrecondition);
        Rule rule = withBindings("$b", "len(AEOUT) + \"a\"");
        String inBinding = check(rule, "$b > 1").findings().get(0).message();
        assertTrue(inBinding.startsWith("binding $b: "), inBinding);
        assertTrue(inBinding.contains("must be a number, not string"), inBinding);
        // and the list-function read of a Precondition is labelled as such (sem L3)
        // (a per-row LIST operand: a scalar one is also minus' PARAMETER_TYPE since W4 M1)
        Rule cursor = withBindings("$p", "split_by(AETERM, \",\")");
        StageAReport reads = StageAChecker.check(cursor, levels(pre("empty(AETERM)")),
                pre("not empty(minus($p, subtract=$p))"));
        assertEquals(List.of(StageAErrorKind.OPERATION_READS_CURSOR_BINDING), kinds(reads));
        assertTrue(reads.findings().get(0).message().contains("in the Precondition"),
                reads.findings().toString());
    }


    @Test
    void theLoaderFilesALocatingMessageForABindingAndAPrecondition() throws Exception
    {
        // tests M2, loader level: the finding is user-visible in the rule's ERROR message
        RulePackage pkg = RulePackageLoader.loadFromString(
                KeyedJoinFixtures.declared("{\"rules\":{\"X-1\":{\"Core\":{\"Id\":\"X-1\"},"
                        + "\"Bindings\":[{\"name\":\"$b\",\"expression\":\"len(AEOUT) + \\\"a\\\"\"}],"
                        + "\"Check\":{\"expression\":\"$b > 1\"}}}}"));
        Rule rule = pkg.getRules().get("X-1");
        assertNotNull(rule.getLoadError());
        assertTrue(rule.getLoadError().contains("stage A: PARAMETER_TYPE: binding $b: ")
                && rule.getLoadError().contains("len(AEOUT) + \"a\""), rule.getLoadError());
        Rule gated = load("empty(AEOUT)");
        RulePackageLoader.installEngineInternalPrecondition(gated,
                condition("len(AEOUT) == \"5\""));
        assertNotNull(gated.getLoadError());
        assertTrue(
                gated.getLoadError().contains("stage A: PARAMETER_TYPE: Precondition: ")
                        && gated.getLoadError().contains("len(AEOUT) == \"5\""),
                gated.getLoadError());
    }


    @Test
    void aBindingAsAListLiteralElementOutsideASpliceSlotIsAnArmedFinding()
    {
        // review r2 F1: outside record_count's group= and is_(not_)unique_set's members the
        // compiler reads a $ element of a list literal as its TEXT ("$codes"), a silent wrong
        // verdict — so it is an armed load finding that says why and names the fix
        Rule rule = withBindings("$codes", "natural_key_variables()", "$a", "\"A\"", "$b", "\"B\"",
                "$nk", "natural_key_variables()");
        for (String expression : List.of("AETERM in [\"A\", $codes]", "[$a, $b] in $set",
                "AETERM in [$a]"))
        {
            StageAReport report = check(rule, expression);
            assertEquals(List.of(StageAErrorKind.HETEROGENEOUS_LIST), kinds(report), expression);
            assertEquals(1, report.armedFindings().size(), expression);
            String message = report.findings().get(0).message();
            assertTrue(message.contains("never a list element")
                    && message.contains("the evaluator refuses it too")
                    && message.contains("bind the whole list"), message);
        }
        // the splice slots are the only legal homes — since W1b SK (O16 #3) is_sorted_by's by=
        // is one of them (a name list is the keys, each ascending), so no finding there either
        assertEquals(List.of(), check(rule, "is_unique_set([USUBJID, $nk])").findings());
        assertEquals(List.of(), check(rule, "record_count(group=[USUBJID, $nk]) > 1").findings());
        assertEquals(List.of(), check(rule, "empty(max(AESEQ, group=[USUBJID, $nk]))").findings());
        assertEquals(List.of(),
                check(rule, "not is_sorted_by(AESEQ, by=[asc(USUBJID), $nk])").findings());
        // the binding alone as the right operand is the fix
        assertEquals(List.of(), check(rule, "AETERM in $codes").findings());
    }


    @Test
    void aVariableCursorBindingAtDatasetGranularitySplicesAndAGroupedOneDoesNot()
    {
        // review r2 F2: BindingValue.handOver gives a per-row VECTOR only for a row-cursor
        // domain; a {VAR}-cursor binding at dataset granularity hands over its first value, which
        // GroupSplice accepts (a String is one name) — so isPerRow is granularity only
        Rule rule = withBindings("$end", "concat(substring(varname(), 1, 4), \"ENDTC\")", "$d",
                "distinct(AETERM, group=[USUBJID])");
        assertEquals(List.of(), check(rule, "is_unique_set([USUBJID, $end])").findings());
        StageAReport grouped = check(rule, "is_unique_set([USUBJID, $d])");
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(grouped));
        assertTrue(grouped.findings().get(0).message().contains("per-row member `$d`"),
                grouped.findings().toString());
    }


    @Test
    void thePreconditionOnlyEntryDoesNotRefileABindingLiteralFinding()
    {
        // review r3 LOW: the precondition-only entry scans the bindings for their types only and
        // clears their findings — the binding-literal ledger (r2 F1) must be cleared with them,
        // or a parked rule's load error carries the same finding twice
        Rule rule = withBindings("$codes", "natural_key_variables()", "$x", "[\"A\", $codes]");
        StageAChecker.runAndApply(rule, levels(pre("empty(AETERM)")), null);
        assertNotNull(rule.getLoadError());
        String marker = "holds the binding $codes";
        assertEquals(1, occurrences(rule.getLoadError(), marker), rule.getLoadError());
        StageAReport report = StageAChecker.runAndApplyPrecondition(rule,
                pre("library_available()"));
        assertEquals(List.of(), report.findings(),
                "the binding's literal is not the Precondition's");
        assertEquals(1, occurrences(rule.getLoadError(), marker), rule.getLoadError());
    }


    private static int occurrences(String text, String marker)
    {
        int count = 0;
        for (int at = text.indexOf(marker); at >= 0; at = text.indexOf(marker, at + 1))
        {
            count++;
        }
        return count;
    }


    @Test
    void setObserverReturnsThePreviousObserverSoACallerCanRestoreIt()
    {
        // tests 5: a test that installs an observer restores what was there, never null
        java.util.function.BiConsumer<Rule, StageAReport> mine = (r, report) ->
        {
        };
        java.util.function.BiConsumer<Rule, StageAReport> previous = StageAChecker
                .setObserver(mine);
        try
        {
            assertSame(mine, StageAChecker.setObserver(previous));
        }
        finally
        {
            StageAChecker.setObserver(previous);
        }
    }


    @Test
    void aThrowingBindingWalkIsACheckerFailureNotAThrow()
    {
        // C4: the constructor used to scan the bindings OUTSIDE check()'s try, so a checker
        // defect in a binding walk escaped the "never throws" contract of check / runAndApply.
        // A LIST literal whose value is not a list: listLiteral's cast throws inside the walk —
        // the one malformed node a parser never produces, so a throw is the only way to reach it.
        Rule rule = new Rule();
        rule.setCompiledBindings(List.of(new CompiledBinding("$boom",
                new Expr.Lit(Expr.LitKind.LIST, "not a list"), List.of(), null)));
        StageAReport report = StageAChecker.check(rule,
                levels(CheckExpressionParser.parse("empty(AETERM)")));
        assertEquals(List.of(StageAErrorKind.CHECKER_FAILURE), kinds(report));
        assertTrue(report.armedFindings().isEmpty());
        // runAndApply never parks on it either
        StageAChecker.runAndApply(rule, levels(CheckExpressionParser.parse("empty(AETERM)")));
        assertNull(rule.getLoadError());
    }


    /** The {@code AGGREGATE_OVER_REPEATED_ROWS} findings of a report. */
    private static long repeatedRowsLints(StageAReport report)
    {
        return report.findings().stream()
                .filter(f -> f.kind() == StageAErrorKind.AGGREGATE_OVER_REPEATED_ROWS).count();
    }


    /**
     * T2 review (lane 3) — the OD-6 gap lint, observe-only: a counting operator reading a {@code $}
     * reference or a {@code *} / {@code **} pattern on a rule whose view can repeat a record's row
     * counts merged rows, and is reported; never parked. The planted controls: the same operands
     * over a view that cannot repeat ({@code n:1}), a primary-only operand, a {@code domain=}
     * aggregate and a {@code $} outside any aggregate report nothing.
     */
    @Test
    void anAggregateOverASplicedOrPatternOperandOnARepeatingViewIsObserved()
    {
        List<String> tripping = List.of(
                "record_count(group=[USUBJID], filter=($flag == \"Y\")) > 1",
                "not is_unique_set([USUBJID, $key])", "not is_unique_set([USUBJID, **DECOD])",
                "max(*DTC, group=[USUBJID]) == \"\"");
        Rule child = ruleJoining("AE", null, "USUBJID", "IDVAR", "IDVARVAL");
        child.getMatchDatasets().get(0).setChild(Boolean.TRUE);
        for (Rule repeating : List.of(ruleJoining("CM", "left", "USUBJID"), child,
                ruleJoining("RELREC", "left")))
        {
            for (String expression : tripping)
            {
                StageAReport report = check(repeating, expression);
                assertEquals(1, repeatedRowsLints(report), expression + ": " + report.findings());
                assertTrue(
                        report.armedFindings().stream().noneMatch(
                                f -> f.kind() == StageAErrorKind.AGGREGATE_OVER_REPEATED_ROWS),
                        "observe-only");
            }
        }
        // controls: a view that cannot repeat a record (the partner side declared unique)
        Rule unique = ruleJoining("DM", "left", "USUBJID");
        unique.getMatchDatasets().get(0).setCardinality("n:1");
        for (String expression : tripping)
        {
            assertEquals(0, repeatedRowsLints(check(unique, expression)), expression);
        }
        Rule repeating = ruleJoining("CM", "left", "USUBJID");
        for (String expression : List.of("not is_unique_set([USUBJID, AESEQ])",
                "record_count(domain=\"EX\", group=[USUBJID], filter=($flag == \"Y\")) > 1",
                "$flag == \"Y\" and not is_unique_set([USUBJID, AESEQ])"))
        {
            assertEquals(0, repeatedRowsLints(check(repeating, expression)), expression);
        }
        // and nothing without a join at all
        assertEquals(0, repeatedRowsLints(check(new Rule(), tripping.get(1))));
    }


    /**
     * {@code PLAN-merge-followups} item 4: the lint walked the Check roots and the bindings in two
     * calls, each with its own {@code reported} set, so a {@code $} operand a counting operator
     * reads in BOTH a binding and the Check was reported twice. One walk over the union reports it
     * once; two different operands are still two findings (the planted control), and a binding-only
     * operand is still found.
     */
    @Test
    void anOperandReadByBothABindingAndTheCheckIsReportedOnce()
    {
        String counting = "record_count(group=[USUBJID], filter=($flag == \"Y\"))";
        Rule shared = ruleJoining("CM", "left", "USUBJID");
        shared.setCompiledBindings(List.of(binding("$n", counting)));
        StageAReport report = check(shared, counting + " > 1");
        assertEquals(1, repeatedRowsLints(report), String.valueOf(report.findings()));

        // control: two different operands stay two findings
        Rule distinct = ruleJoining("CM", "left", "USUBJID");
        distinct.setCompiledBindings(
                List.of(binding("$n", "record_count(group=[USUBJID], filter=($other == \"Y\"))")));
        StageAReport two = check(distinct, counting + " > 1");
        assertEquals(2, repeatedRowsLints(two), String.valueOf(two.findings()));

        // and a binding-only operand is still reported
        Rule bindingOnly = ruleJoining("CM", "left", "USUBJID");
        bindingOnly.setCompiledBindings(List.of(binding("$n", counting)));
        assertEquals(1, repeatedRowsLints(check(bindingOnly, "$n > 1")));
    }


    /**
     * Pack-1 review 1b LOW-3: the precondition-only entry (an engine-internal Precondition
     * installed on a loaded rule) runs the repeated-rows lint over its root — the call left
     * {@code checkMatchDatasets} with item 4 and this pass lost it. The control: a counting operand
     * a binding reads is not re-reported by this pass (the bindings were judged at load).
     */
    @Test
    void thePreconditionOnlyEntryRunsTheRepeatedRowsLint()
    {
        Rule repeating = ruleJoining("CM", "left", "USUBJID");
        StageAReport report = StageAChecker.runAndApplyPrecondition(repeating,
                pre("record_count(group=[USUBJID], filter=($flag == \"Y\")) > 1"));
        assertEquals(1, repeatedRowsLints(report), String.valueOf(report.findings()));

        Rule bindingOnly = ruleJoining("CM", "left", "USUBJID");
        bindingOnly.setCompiledBindings(
                List.of(binding("$n", "record_count(group=[USUBJID], filter=($flag == \"Y\"))")));
        StageAReport control = StageAChecker.runAndApplyPrecondition(bindingOnly,
                pre("library_available()"));
        assertEquals(0, repeatedRowsLints(control), String.valueOf(control.findings()));
    }

    // ------------------------------------------------------------------
    // PLAN-cg0218-transition-day-precision C4 / C5 / C8 — the quantifiers over joined(…)
    // ------------------------------------------------------------------


    /** A rule joining SE on USUBJID (inner): the shape CDISC-CG0218 declares. */
    private static Rule ruleJoiningSe()
    {
        return ruleJoining("SE", null, "USUBJID");
    }


    private static List<String> joinedQuantifierMessages(StageAReport report)
    {
        return report.findings().stream().filter(f -> f.kind() == StageAErrorKind.JOINED_QUANTIFIER)
                .map(StageAFinding::message).toList();
    }


    @Test
    void theQuantifiersAreCleanInACheckLevel()
    {
        for (String q : List.of("any", "all", "none"))
        {
            StageAReport report = check(ruleJoiningSe(), "EPOCH != SE.EPOCH and not " + q
                    + "(joined(date(SE.SESTDTC) <= date(SVSTDTC) and EPOCH == SE.EPOCH))");
            assertEquals(List.of(), report.findings(), q);
            // typed BOOLEAN at record level; joined(…) is list<boolean>
            TypedExpr quantifier = root(report).children().get(1).children().get(0);
            assertEquals(Primitive.BOOLEAN, quantifier.type());
            assertEquals(Granularity.Simple.RECORD, quantifier.level().granularity());
            assertEquals(new ExprType.ListOf(Primitive.BOOLEAN),
                    quantifier.children().get(0).type(), "joined(…) is a list<boolean>");
        }
        // under or / and / not at any depth of the logical tree
        assertEquals(List.of(), check(ruleJoiningSe(),
                "(empty(EPOCH) or not (any(joined(EPOCH == SE.EPOCH)) and none(joined(SE.EPOCH"
                        + " == \"X\")))) and all(joined(not empty(SE.EPOCH)))").findings());
    }


    @Test
    void aQuantifierOutsideACheckLevelIsAJoinedQuantifierFinding()
    {
        // a binding
        Rule bound = ruleJoiningSe();
        bound.setCompiledBindings(List.of(binding("$m", "any(joined(EPOCH == SE.EPOCH))")));
        StageAReport report = check(bound, "$m == true");
        assertEquals(List.of(StageAErrorKind.JOINED_QUANTIFIER), kinds(report));
        assertTrue(joinedQuantifierMessages(report).get(0).contains("binding $m"),
                report.findings().toString());
        // the Precondition
        report = StageAChecker.check(ruleJoiningSe(), levels(pre("EPOCH != SE.EPOCH")),
                pre("any(joined(EPOCH == SE.EPOCH))"));
        assertEquals(List.of(StageAErrorKind.JOINED_QUANTIFIER), kinds(report));
        assertTrue(joinedQuantifierMessages(report).get(0).contains("Precondition"),
                report.findings().toString());
        // a comparison operand and a call argument inside a Check level
        report = check(ruleJoiningSe(), "any(joined(EPOCH == SE.EPOCH)) == true");
        assertEquals(List.of(StageAErrorKind.JOINED_QUANTIFIER), kinds(report));
        assertTrue(joinedQuantifierMessages(report).get(0).contains("as an operand or argument"),
                report.findings().toString());
        report = check(ruleJoiningSe(),
                "record_count(group=[USUBJID], filter=(any(joined(EPOCH == SE.EPOCH)))) > 1");
        assertEquals(List.of(StageAErrorKind.JOINED_QUANTIFIER), kinds(report));
        // nested inside joined(…)
        report = check(ruleJoiningSe(), "any(joined(none(joined(EPOCH == SE.EPOCH))))");
        assertEquals(List.of(StageAErrorKind.JOINED_QUANTIFIER), kinds(report));
        assertEquals(1, report.armedFindings().size(), "armed: the rule parks");
    }


    @Test
    void aQuantifierTakesExactlyJoined()
    {
        // runbook W1a EB3 re-pin (PLAN-elementwise-boolean-predicates P5 / P6, D3 / D16): a
        // parenthesised comparison is a condition, so it is the singleton P6 rules — the same
        // verdict as `$b: EPOCH == SE.EPOCH` read by any($b); the bare spelling stays the parser's
        // refusal (CheckExpressionParserBooleanArgumentTest). A value — the cells of columns, a
        // string list — is the P5 PARAMETER_TYPE finding; the arity rule stays C8's.
        StageAReport report = check(ruleJoiningSe(), "any((EPOCH == SE.EPOCH))");
        assertEquals(List.of(), report.findings(), "a condition is a singleton (P6)");
        report = check(ruleJoiningSe(), "any(values([EPOCH, SE.EPOCH]))");
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(report));
        assertTrue(report.findings().get(0).message().contains("joined(<condition>)"),
                report.findings().toString());
        report = check(ruleJoiningSe(),
                "any(joined(EPOCH == SE.EPOCH), joined(SE.EPOCH == \"X\"))");
        assertTrue(kinds(report).contains(StageAErrorKind.JOINED_QUANTIFIER),
                report.findings().toString());
        report = check(ruleJoiningSe(), "none()");
        assertTrue(kinds(report).contains(StageAErrorKind.JOINED_QUANTIFIER),
                report.findings().toString());
    }


    @Test
    void joinedOutsideAQuantifierIsAJoinedQuantifierFinding()
    {
        StageAReport report = check(ruleJoiningSe(), "joined(EPOCH == SE.EPOCH)");
        assertTrue(kinds(report).contains(StageAErrorKind.JOINED_QUANTIFIER),
                report.findings().toString());
        assertTrue(joinedQuantifierMessages(report).get(0).contains(
                "only as the argument of any / all / none"), report.findings().toString());
        // as a value operand
        report = check(ruleJoiningSe(), "joined(EPOCH == SE.EPOCH) == true");
        assertTrue(kinds(report).contains(StageAErrorKind.JOINED_QUANTIFIER),
                report.findings().toString());
    }


    @Test
    void aNonBooleanJoinedArgumentIsATypeFinding()
    {
        // a column reference dereferences to an unknown cell type (§1.2): stage A cannot refuse
        // it; a statically known non-boolean is refused
        assertEquals(List.of(), check(ruleJoiningSe(), "any(joined(SE.EPOCH))").findings());
        StageAReport report = check(ruleJoiningSe(), "any(joined(upper(SE.EPOCH)))");
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(report));
        assertTrue(report.findings().get(0).message().contains("'condition' of 'joined'"),
                report.findings().toString());
        report = check(ruleJoiningSe(), "any(joined(1))");
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(report));
    }


    @Test
    void joinedNeedsAKeyedOrRelrecEntry()
    {
        // P5: no entry at all
        StageAReport report = check(new Rule(), "any(joined(EPOCH == \"X\"))");
        assertEquals(List.of(StageAErrorKind.JOINED_QUANTIFIER), kinds(report));
        assertTrue(joinedQuantifierMessages(report).get(0).contains("declares none"),
                report.findings().toString());
        // a Child: true entry is not a keyed part
        Rule child = ruleJoining("AE", null, "USUBJID");
        child.getMatchDatasets().get(0).setChild(true);
        assertEquals(List.of(StageAErrorKind.JOINED_QUANTIFIER),
                kinds(check(child, "any(joined(EPOCH == \"X\"))")));
        // a forward RELREC entry serves
        assertEquals(List.of(),
                check(ruleWithForwardRelrec("left"), "any(joined(RELREC._matched_))").findings());
        // a keyed entry declared n:1 is legal (the list then has one element)
        Rule nToOne = ruleJoining("DM", null, "USUBJID");
        nToOne.getMatchDatasets().get(0).setCardinality("n:1");
        assertEquals(List.of(), check(nToOne, "any(joined(DM.SEX == \"F\"))").findings());
    }


    @Test
    void aQuantifierInAFilterIsAFilterFinding()
    {
        StageAReport report = check(ruleWithFilter("any(joined(AESER == \"Y\"))"),
                "not AE._matched_");
        assertTrue(kinds(report).contains(StageAErrorKind.FILTER_INVALID),
                report.findings().toString());
        assertTrue(
                report.findings().stream().map(StageAFinding::message)
                        .anyMatch(m -> m.contains("no joined rows to quantify over")),
                report.findings().toString());
        report = check(ruleWithFilter("joined(AESER == \"Y\")"), "not AE._matched_");
        assertTrue(kinds(report).contains(StageAErrorKind.FILTER_INVALID),
                report.findings().toString());
    }


    /**
     * {@code PLAN-elementwise-list-functions} D1-A (runbook W1a E2, coordinator decision 9): a
     * name-list binding is typed {@code list<column-reference>} at level dataset, admitted as the
     * names at a splice slot — whole or as a member — and refused with the hint in a value
     * position; a name slot that does not splice refuses it as it refuses a string list.
     */
    @Test
    void aNameListBindingIsReadOnlyAtASpliceSlot()
    {
        Rule rule = new Rule();
        rule.setCompiledBindings(List.of(binding("$keys", "[USUBJID, AESEQ]")));
        assertEquals("list<column-reference>",
                StageAChecker.bindingTypes(rule).get("$keys").describe());
        assertEquals(List.of(), kinds(check(rule, "is_unique_set($keys)")));
        assertEquals(List.of(), kinds(check(rule, "is_unique_set([USUBJID, $keys])")));
        assertEquals(List.of(), kinds(check(rule, "record_count(group=$keys) > 1")));
        assertEquals(List.of(), kinds(check(rule, "\"x\" in values($keys)")));
        // W1a BS2b: every group= splices; since W1b SK (O16 #3) is_sorted_by's by= splices too
        // — a name list is the keys, each ascending
        assertEquals(List.of(), kinds(check(rule, "max(AESEQ, group=$keys) > 0")));
        assertEquals(List.of(), kinds(check(rule, "max(AESEQ, group=[USUBJID, $keys]) > 0")));
        assertEquals(List.of(), kinds(check(rule, "not is_sorted_by(AESEQ, by=$keys)")));
        assertEquals(List.of(),
                kinds(check(rule, "not is_sorted_by(AESEQ, by=[asc(USUBJID), $keys])")));
        StageAReport membership = check(rule, "AETERM in $keys");
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(membership));
        assertTrue(membership.findings().get(0).message().contains("holds column names"),
                membership.findings().toString());
        StageAReport argument = check(rule, "not empty(upper($keys))");
        assertTrue(
                argument.findings().stream()
                        .anyMatch(f -> f.message().contains("holds column names")),
                argument.findings().toString());
    }

    // ------------------------------------------------------------------
    // PLAN-elementwise-list-functions §3.8 — the lifted arm (runbook W1a E4)
    // ------------------------------------------------------------------


    /**
     * A flagged ({@code elementwise}) call over a list-typed argument is a list of the function's
     * scalar row; over an unknown it stays unknown (review r1 sem L1 kept); over a scalar the row.
     */
    @Test
    void aLiftedCallOverAListIsAListOfItsScalarRow()
    {
        TypedExpr lifted = root(check("\"A\" in upper(values([A, B]))")).children().get(1);
        assertEquals("list<string>", lifted.type().describe());
        TypedExpr perRow = root(check("\"A\" in lower(split_by(AETERM, \",\"))")).children().get(1);
        assertEquals("list<string>", perRow.type().describe());
        TypedExpr scalar = root(check("upper(AETERM) == \"A\"")).children().get(0);
        assertEquals("string", scalar.type().describe());
        TypedExpr unknown = root(check("upper($u) == \"A\"")).children().get(0);
        assertEquals("unknown", unknown.type().describe());
        // the list against a scalar is the armed comparison refusal, as for every list
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("upper(values([A, B])) == \"A\"")));
    }


    /**
     * Q14 (c): a bare-name list at the lifted parameter is a list of column NAMES — the finding
     * carries the ruled hint naming {@code values}.
     */
    @Test
    void aBareNameListAtTheLiftedParameterIsTheHint()
    {
        StageAReport report = check("not empty(upper([A, B]))");
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(report));
        assertTrue(report.findings().get(0).message().contains(
                "[A, B] is a list of column names; to read their values write values([A, B])"),
                report.findings().toString());
        // a string-literal list is a value list (Q14 (d)) and a list of strings
        assertEquals(List.of(), kinds(check("not empty(upper([\"a\", \"b\"]))")));
    }


    /**
     * A flagged parameter 0 with a declared type is judged by the list's ELEMENT type
     * ({@code PLAN-elementwise-boolean-predicates} §3.5's premise, left possible here): a string
     * list at a string parameter is the lift, a number list the finding; a name-list binding stays
     * decision 9's hint, never admitted as a string list.
     */
    @Test
    void aFlaggedTypedParameterJudgesAListByItsElementType()
    {
        FunctionDescriptor typed = new FunctionDescriptor("lift_probe",
                List.of(Parameter.required("x", Primitive.STRING)), FunctionKind.VALUE,
                (run, args) -> args.get(0)).liftingElementwise();
        try (RegistryTestSeam.Registration _ = RegistryTestSeam.register(typed))
        {
            assertEquals(List.of(), kinds(check("not empty(lift_probe(AETERM))")));
            assertEquals(List.of(), kinds(check("not empty(lift_probe(values([A, B])))")));
            assertEquals(List.of(), kinds(check("not empty(lift_probe(split_by(AETERM, \",\")))")));
            Rule strings = withBindings("$s", "[\"a\", \"b\"]", "$n", "[1, 2]", "$keys", "[A, B]");
            assertEquals(List.of(), kinds(check(strings, "not empty(lift_probe($s))")));
            StageAReport numbers = check(strings, "not empty(lift_probe($n))");
            assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(numbers));
            assertTrue(
                    numbers.findings().get(0).message()
                            .contains("takes string (or a list of them), not list<number>"),
                    numbers.findings().toString());
            StageAReport names = check(strings, "not empty(lift_probe($keys))");
            assertEquals(1, names.findings().size(), names.findings().toString());
            assertTrue(names.findings().get(0).message().contains("holds column names"),
                    names.findings().toString());
            // the scalar refusal is unchanged: a number at the string parameter
            assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                    kinds(check("not empty(lift_probe(1))")));
        }
    }


    /**
     * Q4 (runbook W4 E6): a list at a parameter other than 0 of a flagged descriptor is
     * {@code PARAMETER_TYPE} whatever the parameter declares - including {@code unknown}, which the
     * generic type check skips (inert for the shipped roster, whose non-zero parameters are all
     * typed; pinned here by a synthetic descriptor).
     */
    @Test
    void aListAtAnUnknownDeclaredOtherParameterOfAFlaggedDescriptorIsAFinding()
    {
        FunctionDescriptor two = new FunctionDescriptor("lift_probe2",
                List.of(Parameter.required("x", Primitive.STRING),
                        Parameter.required("y", ExprType.Unknown.UNKNOWN)),
                FunctionKind.VALUE, (run, args) -> args.get(0)).liftingElementwise();
        try (RegistryTestSeam.Registration _ = RegistryTestSeam.register(two))
        {
            Rule rule = withBindings("$n", "[1, 2]", "$s", "\"a\"");
            StageAReport list = check(rule, "not empty(lift_probe2(AETERM, $n))");
            assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(list));
            assertTrue(
                    list.findings().get(0).message()
                            .contains("argument 'y' of 'lift_probe2' takes one value per row, not"
                                    + " list<number> - a list is lifted only at 'x'"),
                    list.findings().toString());
            assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                    kinds(check("not empty(lift_probe2(AETERM, [\"a\", \"b\"]))")));
            // a scalar and an unknown there are no finding
            assertEquals(List.of(), kinds(check(rule, "not empty(lift_probe2(AETERM, $s))")));
            assertEquals(List.of(), kinds(check("not empty(lift_probe2(AETERM, AESEQ))")));
        }
    }


    /**
     * Q7 (runbook W4 E7a): a list whose elements are lists at the lifted parameter is
     * {@code PARAMETER_TYPE} - a lift reaches one level only - at an {@code unknown}-declared
     * parameter 0 ({@code upper}) as at a typed one ({@code is_valid_date}).
     */
    @Test
    void aNestedListAtTheLiftedParameterIsAFinding()
    {
        for (String check : List.of("not empty(upper([[\"a\", \"b\"], [\"c\"]]))",
                "any(is_valid_date([[\"2020\"], [\"2021\"]]))"))
        {
            StageAReport report = check(check);
            assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(report), check);
            assertTrue(report.findings().get(0).message().contains("one list level only"),
                    report.findings().toString());
        }
        // one level is the lift
        assertEquals(List.of(), kinds(check("not empty(upper([\"a\", \"b\"]))")));
    }


    /**
     * Runbook W4 E6b: a list at the needle of {@code contains} / {@code does_not_contain} /
     * {@code starts_with} / {@code ends_with} is {@code PARAMETER_TYPE} with the hint; a list at
     * {@code x} (the haystack, membership) is not.
     */
    @Test
    void aListNeedleIsAFindingWithTheHint()
    {
        Map<String, String> hints = Map.of("contains", "use contains_any(x, list)",
                "does_not_contain", "use not contains_any(x, list)", "starts_with",
                "starts_with has no list form", "ends_with", "ends_with has no list form");
        Rule rule = withBindings("$l", "[\"a\", \"b\"]");
        for (Map.Entry<String, String> hint : hints.entrySet())
        {
            for (String needle : List.of("[\"a\", \"b\"]", "$l"))
            {
                StageAReport report = check(rule, hint.getKey() + "(AETERM, " + needle + ")");
                assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(report),
                        hint.getKey() + " " + needle);
                String message = report.findings().get(0).message();
                assertTrue(
                        message.contains(
                                "argument 'value' of '" + hint.getKey() + "' takes one value, not"),
                        message);
                assertTrue(message.contains(hint.getValue()), message);
            }
        }
        assertEquals(List.of(), kinds(check(rule, "contains($l, \"a\")")));
        assertEquals(List.of(), kinds(check(rule, "contains(AETERM, \"a\")")));
    }

    // ------------------------------------------------------------------
    // PLAN-elementwise-list-functions §7.6 — the E5 roster in Stage A (runbook W2 E5)
    // ------------------------------------------------------------------


    /**
     * Every name E5 flags types as the E4 arm types a fold: over a list a list of its scalar row
     * (the temporal conversions and hull bounds a list of their base, {@code num} a list of numbers
     * — their own arms, R2 premise 1), over an unknown unknown, over a scalar the row; a lifted
     * list against a scalar is the armed comparison refusal (Q8).
     */
    @Test
    void theE5RosterLiftsInStageA()
    {
        Map<String, String> rows = new LinkedHashMap<>();
        for (String number : List.of("len", "length", "abs", "ceil", "floor", "round", "char",
                "day", "month", "year", "num"))
        {
            rows.put(number + "(@)", "number");
        }
        for (String text : List.of("trim", "normalize_space", "str"))
        {
            rows.put(text + "(@)", "string");
        }
        rows.put("prefix(@, 2)", "string");
        rows.put("suffix(@, 2)", "string");
        rows.put("substring(@, 1, 2)", "string");
        rows.put("lpad(@, 4)", "string");
        rows.put("date(@)", "date");
        rows.put("earliest_possible(@)", "date");
        rows.put("latest_possible(@)", "date");
        rows.put("time(@)", "time");
        for (Map.Entry<String, String> e : rows.entrySet())
        {
            String template = e.getKey();
            String row = e.getValue();
            String scalar = switch (row)
            {
            case "number" -> "1";
            case "string" -> "\"a\"";
            case "date" -> "date(\"2020\")";
            default -> "time(\"09:00\")";
            };
            StageAReport list = check(scalar + " in " + template.replace("@", "values([A, B])"));
            assertEquals(List.of(), kinds(list), template + " " + list.findings());
            assertEquals("list<" + row + ">", root(list).children().get(1).type().describe(),
                    template);
            TypedExpr perRow = root(check(template.replace("@", "$u") + " == " + scalar)).children()
                    .get(0);
            assertEquals("unknown", perRow.type().describe(), template + " over a $ value");
            TypedExpr column = root(check(template.replace("@", "AETERM") + " == " + scalar))
                    .children().get(0);
            assertEquals(row, column.type().describe(), template + " over a column");
            assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                    kinds(check(template.replace("@", "values([A, B])") + " == " + scalar)),
                    template + " == scalar (Q8)");
        }
    }


    /**
     * {@code date} / {@code time} / {@code earliest_possible} / {@code latest_possible} and
     * {@code num} have their own Stage A arms (R2 premise 1): a list is judged by its ELEMENT as
     * the scalar arm judges a value — {@code date(values([A, B]))} was refused as "converts a
     * string, not list&lt;unknown&gt;", a list of numbers to {@code date()} is D55's shape per
     * element.
     */
    @Test
    void theTemporalAndNumericArmsJudgeAListByItsElement()
    {
        String day = "date(\"2020\") in ";
        assertEquals(List.of(), kinds(check(day + "date(values([A, B]))")));
        assertEquals(List.of(), kinds(check(day + "earliest_possible(values([A, B]))")));
        // a list of strings is judged as a string is: the hull bound takes a date (D22) — the
        // date() of the list is the spelling, as for a scalar
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check(day + "latest_possible(split_by(A, \",\"))")));
        assertEquals(List.of(), kinds(check(day + "latest_possible(date(split_by(A, \",\")))")));
        assertEquals(List.of(), kinds(check("time(\"09\") in time([\"09:15\", \"10\"])")));
        assertEquals(List.of(), kinds(check("1 in num(values([A, B]))")));
        StageAReport numbers = check(day + "date([1, 2])");
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(numbers));
        assertTrue(numbers.findings().get(0).message().contains("never a number (D55)"),
                numbers.findings().toString());
        StageAReport strings = check(day + "earliest_possible([\"a\", 1])");
        assertTrue(
                kinds(strings).contains(StageAErrorKind.HETEROGENEOUS_LIST)
                        || kinds(strings).contains(StageAErrorKind.PARAMETER_TYPE),
                strings.findings().toString());
        assertEquals("list<time>", root(check("time(\"09\") in time(values([A, B]))")).children()
                .get(1).type().describe());
        // a date of a list of dates is idempotent per element, as date(date(X)) is
        assertEquals(List.of(), kinds(check(day + "date(date(values([A, B])))")));
    }

    // ------------------------------------------------------------------
    // PLAN-elementwise-boolean-predicates §3.5 (runbook W1a EB1–EB3) — the lifted BOOLEAN
    // predicates, the widened quantifier argument, list<boolean> refused everywhere else
    // ------------------------------------------------------------------


    @Test
    void aLiftedPredicateIsALegalQuantifierArgumentAndTypesAsAListOfBooleans()
    {
        for (String q : List.of("any", "all", "none"))
        {
            StageAReport report = check(
                    "not empty(A) and " + q + "(is_valid_date(values([A, B])))");
            assertEquals(List.of(), report.findings(), q);
            TypedExpr quantifier = root(report).children().get(1);
            assertEquals(Primitive.BOOLEAN, quantifier.type());
            assertEquals(new ExprType.ListOf(Primitive.BOOLEAN),
                    quantifier.children().get(0).type(), "the lifted predicate is list<boolean>");
            // P8: the level is the argument's — values(…) reads the row
            assertEquals(Granularity.Simple.RECORD, quantifier.level().granularity());
        }
        // a per-row list and a scalar (P6: decided at evaluation, typed as the scalar predicate)
        assertEquals(List.of(), kinds(check("any(is_valid_date(split_by(A, \",\")))")));
        StageAReport scalar = check("any(is_valid_date(A))");
        assertEquals(List.of(), scalar.findings());
        assertEquals(Primitive.BOOLEAN, root(scalar).children().get(0).type(),
                "a scalar argument keeps the scalar row — the quantifier reads it as a singleton");
        // no Match_Datasets entry is needed: joined(…) alone ranges over joined rows
    }


    @Test
    void aListBooleanBindingIsLegalOnlyAsAQuantifierArgument()
    {
        Rule rule = withBindings("$ok", "is_valid_date(values([A, B]))", "$b", "is_valid_date(A)",
                "$u", "coalesce(A, B)", "$l", "[\"2020-01-01\", \"x\"]", "$d", "is_valid_date($l)");
        assertEquals(new ExprType.ListOf(Primitive.BOOLEAN),
                StageAChecker.bindingTypes(rule).get("$ok"), "the binding position (Q3)");
        assertEquals(new ExprType.ListOf(Primitive.BOOLEAN),
                StageAChecker.bindingTypes(rule).get("$d"), "over a dataset-level list");
        assertEquals(List.of(), kinds(check(rule, "any($ok)")));
        assertEquals(List.of(), kinds(check(rule, "not empty(A) and not all($ok) or none($d)")));
        // a scalar condition binding is the singleton P6 rules; a VALUE binding — bound or
        // inline alike (D3 / D16) — is not a predicate's answer, whatever its static type
        assertEquals(List.of(), kinds(check(rule, "any($b)")));
        StageAReport value = check(rule, "any($u)");
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(value));
        assertTrue(value.findings().get(0).message().contains("(…) takes one argument"),
                value.findings().toString());
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(check("any(coalesce(A, B))")));
        // P8: a dataset-level list<boolean> quantifies as a constant, never per row (the
        // literal list's own level is STUDY — a dataset constant for the broadcast fold)
        StageAReport dataset = check(rule, "any($d)");
        assertNotEquals(Granularity.Simple.RECORD, root(dataset).level().granularity());
        assertEquals(Granularity.Simple.STUDY, root(dataset).level().granularity());
    }


    @Test
    void aPredicateOverAListOutsideAQuantifierIsAParameterTypeFindingWithTheHint()
    {
        // P4 — a condition position: the Check root, an and-operand, under not, the Precondition
        for (String expression : List.of("is_valid_date(values([A, B]))",
                "not empty(A) and is_valid_date(values([A, B]))",
                "not is_valid_date(values([A, B]))"))
        {
            StageAReport report = check(expression);
            assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(report), expression);
            assertEquals(1, report.findings().size(), report.findings().toString());
            String message = report.findings().get(0).message();
            assertTrue(message.contains("one boolean per element"), message);
            assertTrue(message.contains("any("), message);
        }
        StageAReport pre = StageAChecker.check(new Rule(), levels(pre("not empty(A)")),
                pre("is_valid_date(values([A, B]))"));
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(pre));
        assertTrue(pre.findings().get(0).message().contains("any("), pre.findings().toString());
        // Q3 — a value position: compared, a membership operand, a function argument, inline
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("is_valid_date(values([A, B])) == true")));
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE),
                kinds(check("count(is_valid_date(values([A, B]))) > 1")));
        // … and through a binding, where ExprType.compatible would admit list-vs-list and `in`
        Rule rule = withBindings("$ok", "is_valid_date(values([A, B]))", "$ok2",
                "is_valid_date(values([B, A]))", "$n", "count($ok)");
        for (String expression : List.of("$ok == true", "$ok == $ok2", "true in $ok",
                "$ok in [true]", "count($ok) > 1", "$n > 0"))
        {
            StageAReport report = check(rule, expression);
            assertTrue(
                    report.findings().stream()
                            .anyMatch(f -> f.kind() == StageAErrorKind.PARAMETER_TYPE
                                    && f.message().contains("$ok")),
                    expression + " → " + report.findings());
        }
        // the binding itself is clean when a quantifier reads it, and the hint names the binding
        StageAReport bound = check(rule, "$ok == true");
        assertTrue(bound.findings().stream().anyMatch(f -> f.message().contains("any($ok)")),
                bound.findings().toString());
    }


    @Test
    void aQuantifierArgumentThatIsNotAPredicatesAnswerIsAParameterTypeFinding()
    {
        Rule rule = withBindings("$s", "[\"a\", \"b\"]", "$n", "[1, 2]", "$keys", "[A, B]");
        // P5: the cells of several columns, a VALUE lift's list, a string list, a comparison
        // (a bare condition inside a quantifier — none(A == "x") — is the parser's refusal)
        for (String expression : List.of("any(values([A, B]))", "any(upper(values([A, B])))",
                "all($s)", "any(\"x\")", "any(A)"))
        {
            StageAReport report = check(rule, expression);
            assertTrue(
                    report.findings().stream()
                            .anyMatch(f -> f.kind() == StageAErrorKind.PARAMETER_TYPE),
                    expression + " → " + report.findings());
            assertTrue(report.findings().stream().anyMatch(f -> f.message().contains("(…) takes")),
                    expression + " → " + report.findings());
        }
        // the arity rule and the positions are C8's, unchanged (the descriptor binding files
        // ARITY beside it, as for any(joined(…), joined(…)))
        assertTrue(kinds(check("any(is_valid_date(A), is_valid_date(B))"))
                .contains(StageAErrorKind.JOINED_QUANTIFIER));
        // R2's premise: seven roster predicates type parameter 0 string — a list is judged by
        // its element type (list<number> the finding, list<string> the lift), a name list the
        // decision-9 hint
        assertEquals(List.of(), kinds(check(rule, "any(is_valid_date($s))")));
        StageAReport numbers = check(rule, "any(is_valid_date($n))");
        assertEquals(List.of(StageAErrorKind.PARAMETER_TYPE), kinds(numbers));
        assertTrue(
                numbers.findings().get(0).message()
                        .contains("takes string (or a list of them), not list<number>"),
                numbers.findings().toString());
        StageAReport names = check(rule, "any(is_valid_date($keys))");
        assertTrue(
                names.findings().stream().anyMatch(f -> f.message().contains("holds column names")),
                names.findings().toString());
    }


    @Test
    void aQuantifierNestedInsideJoinedStaysRefusedForTheLiftedShape()
    {
        // §3.8 point 3 (runbook R2): the composition through joined(…) is not asked for
        StageAReport report = check(ruleJoiningSe(),
                "none(joined(any(is_valid_date(values([SE.SESTDTC, SE.SEENDTC])))))");
        assertEquals(List.of(StageAErrorKind.JOINED_QUANTIFIER), kinds(report));
        // and the joined form itself is as it was
        assertEquals(List.of(),
                check(ruleJoiningSe(), "EPOCH != SE.EPOCH and none(joined(EPOCH == SE.EPOCH))")
                        .findings());
    }


    /**
     * W4 fold (R5 P1-L3): stage A's single-column-reference splice arm was removed as dead — no
     * splice slot ({@code GroupSplice.SPLICE_SLOTS}) is a single {@code column-reference} parameter
     * (is_last_in_group's ordering= was the last; its by= is a list since W4 OR2). A future one
     * would need that arm back, so the roster pins it.
     */
    @Test
    void noSpliceSlotIsASingleColumnReferenceParameter()
    {
        int visited = 0;
        for (FunctionDescriptor d : net.cumba.corej.core.expr.eval.FunctionRegistry.all())
        {
            for (Parameter p : d.parameters())
            {
                visited++;
                assertFalse(p.type() == Primitive.COLUMN_REFERENCE
                        && net.cumba.corej.core.exec.GroupSplice.splices(d.name(), p.name()),
                        d.name() + "." + p.name());
            }
        }
        assertTrue(visited > 150, "the registry was walked: " + visited);
    }

    // ------------------------------------------------------------------
    // Pack CJ-2 W1: every walker finds its hit at every composite position (ExprNesting). The
    // walkers were tested with the hit at the top level only, so a walker that skipped an `or`
    // part, a comparison's right operand, a list item or a keyword argument passed every test.
    // Each test below compares the walker's findings for each placement with the same hit written
    // at the top level — the exact messages, not merely the kind.
    // ------------------------------------------------------------------


    /**
     * The messages of {@code report}'s findings of {@code kind}, after asserting that {@code kind}
     * is the report's ONLY finding kind (review LOW-5 of CJ-2 W3): a sibling refusal of another
     * kind appearing beside the expected one must red the test, not hide behind the filter.
     */
    private static List<String> soleMessagesOf(StageAReport report, StageAErrorKind kind)
    {
        assertEquals(List.of(kind), kinds(report), "the only finding kind: " + report.findings());
        return messagesOf(report, kind);
    }


    /** The messages of {@code report}'s findings of {@code kind}, in report order. */
    private static List<String> messagesOf(StageAReport report, StageAErrorKind kind)
    {
        return report.findings().stream().filter(f -> f.kind() == kind).map(StageAFinding::message)
                .toList();
    }


    /**
     * {@link ExprNesting#operand} plus the call positions it does not place: the hit as a call's
     * positional argument ({@code non_empty(H)}) and inside a keyword argument
     * ({@code record_count(filter=(H == P)) > 0}).
     */
    private static List<ExprNesting.Placed> operandAndCallPlacements(String hit, String partner)
    {
        List<ExprNesting.Placed> placed = new ArrayList<>(
                ExprNesting.operand(hit, partner, NEUTRAL));
        placed.add(new ExprNesting.Placed("call-arg", "non_empty(" + hit + ")"));
        placed.add(new ExprNesting.Placed("kwarg",
                "record_count(filter=((" + hit + ") == " + partner + ")) > 0"));
        return placed;
    }


    /** A per-row list bound as {@code $p}, read by {@code minus} as a dataset-level value. */
    private static Rule cursorListBinding()
    {
        return withBindings("$p", "split_by(AETERM, \",\")");
    }


    static List<ExprNesting.Placed> cursorListOperandPlacements()
    {
        return ExprNesting.operand("minus($p, subtract=$p)", "AETERM", NEUTRAL);
    }


    /** {@code listFunctionReads}: the set function is found under and/or, right, list items. */
    @ParameterizedTest
    @MethodSource("cursorListOperandPlacements")
    void aSetFunctionOverAPerRowBindingIsRefusedWhereverItStands(ExprNesting.Placed placed)
    {
        List<String> expected = messagesOf(
                check(cursorListBinding(), "minus($p, subtract=$p) == AETERM"),
                StageAErrorKind.OPERATION_READS_CURSOR_BINDING);
        assertFalse(expected.isEmpty(), "the top-level control files the refusal");
        assertEquals(expected, messagesOf(check(cursorListBinding(), placed.text()),
                StageAErrorKind.OPERATION_READS_CURSOR_BINDING), placed.text());
    }


    static List<ExprNesting.Placed> forwardBindingPlacements()
    {
        List<ExprNesting.Placed> placed = new ArrayList<>(
                ExprNesting.operand("$b", "AESEQ", NEUTRAL));
        placed.add(new ExprNesting.Placed("kwarg", "record_count(filter=(($b) == AESEQ)) > 0"));
        return placed;
    }


    /** {@code collectOperationRefs}: a forward reference anywhere in a binding's expression. */
    @ParameterizedTest
    @MethodSource("forwardBindingPlacements")
    void aForwardBindingReferenceIsFoundWhereverTheBindingReadsIt(ExprNesting.Placed placed)
    {
        Rule rule = new Rule();
        rule.setCompiledBindings(List.of(binding("$a", placed.text()),
                binding("$b", "max(AESEQ, group=[USUBJID])")));
        assertEquals(List.of("binding $a references $b, which is declared later"),
                messagesOf(check(rule, NEUTRAL), StageAErrorKind.FORWARD_OR_CYCLIC_BINDING),
                placed.text());
    }


    static List<ExprNesting.Placed> repeatedRowAggregatePlacements()
    {
        return ExprNesting.operand("record_count(group=[USUBJID], filter=($flag == \"Y\"))", "1",
                NEUTRAL);
    }


    /** {@code collectAggregatesOverRepeatedRows}: the counting operator under and/or and right. */
    @ParameterizedTest
    @MethodSource("repeatedRowAggregatePlacements")
    void anAggregateOverARepeatingViewIsObservedWhereverItStands(ExprNesting.Placed placed)
    {
        Rule repeating = ruleJoining("CM", "left", "USUBJID");
        List<String> expected = messagesOf(
                check(repeating, "record_count(group=[USUBJID], filter=($flag == \"Y\")) == 1"),
                StageAErrorKind.AGGREGATE_OVER_REPEATED_ROWS);
        assertEquals(1, expected.size(), String.valueOf(expected));
        assertEquals(expected, messagesOf(check(repeating, placed.text()),
                StageAErrorKind.AGGREGATE_OVER_REPEATED_ROWS), placed.text());
    }


    static List<ExprNesting.Placed> leftFilterReferencePlacements()
    {
        return operandAndCallPlacements("DM.ARM", "AEOUT");
    }


    /** {@code checkFilterRefs}: a left-side reference anywhere in a {@code Filter}. */
    @ParameterizedTest
    @MethodSource("leftFilterReferencePlacements")
    void aLeftSideFilterReferenceIsRefusedWhereverItStands(ExprNesting.Placed placed)
    {
        List<String> expected = messagesOf(
                check(ruleWithFilter("DM.ARM == AEOUT"), "not AE._matched_"),
                StageAErrorKind.FILTER_LEFT_REFERENCE);
        assertEquals(1, expected.size(), String.valueOf(expected));
        assertEquals(expected, messagesOf(check(ruleWithFilter(placed.text()), "not AE._matched_"),
                StageAErrorKind.FILTER_LEFT_REFERENCE), placed.text());
    }


    static List<ExprNesting.Placed> undeclaredDottedPlacements()
    {
        // (no call-arg placement: a positional argument is the descent already killed, and the
        // exists family's name read is exempt by design)
        List<ExprNesting.Placed> placed = new ArrayList<>(
                ExprNesting.operand("DM.AGE", "AGE", NEUTRAL));
        placed.add(new ExprNesting.Placed("kwarg", "record_count(filter=(DM.AGE == AGE)) > 0"));
        return placed;
    }


    /** {@code collectDottedRefs}: an undeclared qualifier anywhere in the Check. */
    @ParameterizedTest
    @MethodSource("undeclaredDottedPlacements")
    void anUndeclaredDottedRefIsFoundWhereverItStands(ExprNesting.Placed placed)
    {
        Rule rule = ruleJoining("AE", "left", "USUBJID");
        List<String> expected = messagesOf(check(rule, "DM.AGE == AGE"),
                StageAErrorKind.DOTTED_REF_UNDECLARED);
        assertEquals(1, expected.size(), String.valueOf(expected));
        assertEquals(expected,
                messagesOf(check(rule, placed.text()), StageAErrorKind.DOTTED_REF_UNDECLARED),
                placed.text());
    }


    static List<ExprNesting.Placed> undeclaredColrefPlacements()
    {
        List<ExprNesting.Placed> placed = new ArrayList<>(
                ExprNesting.operand("colref(\"DM.AGE\")", "AGE", NEUTRAL));
        placed.add(new ExprNesting.Placed("kwarg",
                "record_count(filter=(colref(\"DM.AGE\") == AGE)) > 0"));
        return placed;
    }


    /** {@code collectDynamicNames}: a statically qualified colref name anywhere in the Check. */
    @ParameterizedTest
    @MethodSource("undeclaredColrefPlacements")
    void anUndeclaredColrefQualifierIsFoundWhereverItStands(ExprNesting.Placed placed)
    {
        Rule rule = ruleJoining("AE", "left", "USUBJID");
        List<String> expected = messagesOf(check(rule, "colref(\"DM.AGE\") == AGE"),
                StageAErrorKind.DOTTED_REF_UNDECLARED);
        assertEquals(1, expected.size(), String.valueOf(expected));
        assertEquals(expected,
                messagesOf(check(rule, placed.text()), StageAErrorKind.DOTTED_REF_UNDECLARED),
                placed.text());
    }


    /** {@code checkDottedRefs}: a compiled binding's colref name is judged like the Check's. */
    @Test
    void anUndeclaredColrefQualifierInABindingIsFoundLikeOneInTheCheck()
    {
        Rule inCheck = ruleJoining("AE", "left", "USUBJID");
        List<String> expected = messagesOf(check(inCheck, "colref(\"DM.AGE\") == AGE"),
                StageAErrorKind.DOTTED_REF_UNDECLARED);
        assertEquals(1, expected.size(), String.valueOf(expected));
        Rule inBinding = ruleJoining("AE", "left", "USUBJID");
        inBinding.setCompiledBindings(List.of(binding("$v", "colref(\"DM.AGE\") == AGE")));
        assertEquals(expected,
                messagesOf(check(inBinding, NEUTRAL), StageAErrorKind.DOTTED_REF_UNDECLARED));
    }


    static List<ExprNesting.Placed> booleanFlagPlacements()
    {
        List<ExprNesting.Placed> placed = new ArrayList<>(
                ExprNesting.condition("AE._matched_", NEUTRAL));
        // joined(<condition>) takes a boolean by declaration: its argument is a boolean position
        placed.add(new ExprNesting.Placed("joined-arg", "any(joined(AE._matched_))"));
        return placed;
    }


    /**
     * {@code collectMatchedFlags}, boolean positions: the flag with no defining entry is found
     * under not/and/or and as {@code joined}'s argument — and is no value-position misuse there.
     */
    @ParameterizedTest
    @MethodSource("booleanFlagPlacements")
    void aFlagInBooleanPositionIsJudgedWhereverItStands(ExprNesting.Placed placed)
    {
        Rule rule = ruleJoining("DM", "left", "USUBJID");
        List<String> expected = messagesOf(check(rule, "not AE._matched_"),
                StageAErrorKind.MATCHED_FLAG_INVALID);
        assertEquals(1, expected.size(), String.valueOf(expected));
        assertTrue(expected.get(0).contains("references no Match_Datasets entry named AE"),
                expected.get(0));
        assertEquals(expected,
                messagesOf(check(rule, placed.text()), StageAErrorKind.MATCHED_FLAG_INVALID),
                placed.text());
    }


    static List<ExprNesting.Placed> valueFlagPlacements()
    {
        List<ExprNesting.Placed> placed = new ArrayList<>(
                ExprNesting.operand("AE._matched_", "\"Y\"", NEUTRAL));
        placed.add(new ExprNesting.Placed("kwarg",
                "record_count(filter=(AE._matched_ == \"Y\")) > 0"));
        return placed;
    }


    /**
     * {@code collectMatchedFlags}, value positions: a comparison operand (left or right), a list
     * item or a keyword argument's comparison is a misuse wherever it is nested — and the flag is
     * still judged for its entry.
     */
    @ParameterizedTest
    @MethodSource("valueFlagPlacements")
    void aFlagInValuePositionIsAMisuseWhereverItStands(ExprNesting.Placed placed)
    {
        Rule rule = ruleJoining("DM", "left", "USUBJID");
        List<String> expected = messagesOf(check(rule, "AE._matched_ == \"Y\""),
                StageAErrorKind.MATCHED_FLAG_INVALID);
        assertEquals(2, expected.size(), String.valueOf(expected));
        assertTrue(expected.get(0).contains("is a boolean condition, not a value"),
                expected.get(0));
        assertEquals(expected,
                messagesOf(check(rule, placed.text()), StageAErrorKind.MATCHED_FLAG_INVALID),
                placed.text());
    }


    /**
     * {@code checkColumnReferenceList}: a literal element of a {@code list<column-reference>}
     * argument is spelled in the finding, so the author sees which element is wrong.
     */
    @Test
    void aLiteralElementOfAColumnReferenceListIsSpelledInTheFinding()
    {
        List<String> messages = messagesOf(check("max(AESEQ, group=[USUBJID, \"AESEQ\"]) == 1"),
                StageAErrorKind.PARAMETER_TYPE);
        assertEquals(1, messages.size(), String.valueOf(messages));
        assertTrue(messages.get(0).contains("at element 2 (AESEQ)"), messages.get(0));
    }

    // ------------------------------------------------------------------
    // CJ-2 W3 (lane H): the gates' other side — the sibling kind, the left-out block, the
    // refusal a removed validation call no longer files
    // ------------------------------------------------------------------


    /** The one typed child of {@code report}'s root at {@code index} — the operand under test. */
    private static TypedExpr operand(StageAReport report, int index)
    {
        return root(report).children().get(index);
    }


    /**
     * {@code runAndApplyPrecondition}: the precondition-only entry runs the rule-level
     * {@code Match_Datasets} checks over the Precondition — a {@code _matched_} flag under an inner
     * join read only there is the armed finding, parked; under a left join the same Precondition is
     * clean.
     */
    @Test
    void thePreconditionOnlyEntryRunsTheMatchDatasetsChecks()
    {
        Rule inner = ruleJoining("AE", "inner", "USUBJID");
        StageAReport report = StageAChecker.runAndApplyPrecondition(inner, pre("not AE._matched_"));
        assertEquals(List.of(StageAErrorKind.MATCHED_FLAG_INNER_JOIN), kinds(report));
        assertEquals(
                List.of("AE._matched_ with an inner join is constant-true (D88e): inner drops"
                        + " the unmatched rows — declare Join_Type: \"left\" on the AE entry"),
                messagesOf(report, StageAErrorKind.MATCHED_FLAG_INNER_JOIN));
        assertNotNull(inner.getLoadError());
        assertTrue(inner.getLoadError().startsWith("stage A: MATCHED_FLAG_INNER_JOIN"),
                inner.getLoadError());

        Rule left = ruleJoining("AE", "left", "USUBJID");
        assertEquals(List.of(),
                StageAChecker.runAndApplyPrecondition(left, pre("not AE._matched_")).findings());
        assertNull(left.getLoadError());
    }


    /**
     * {@code not} / {@code =~} / {@code !~}: a statically known operand of the wrong type is the
     * PARAMETER_TYPE finding naming the position; an unknown-typed column and a condition pass.
     */
    @Test
    void theOperandOfNotAndTheSubjectOfAMatchAreHeldToTheirTypes()
    {
        assertEquals(
                List.of("Check (ERROR): the operand of 'not' must be boolean, not number"
                        + " (not 5)"),
                soleMessagesOf(check("not 5"), StageAErrorKind.PARAMETER_TYPE));
        assertEquals(List.of(), check("not AESEQ").findings(), "a column's type is unknown");
        assertEquals(List.of(), check("not (AESEQ > 1)").findings());

        assertEquals(
                List.of("Check (ERROR): the left operand of MATCH must be a string, not number"
                        + " (5 =~ /x/)"),
                soleMessagesOf(check("5 =~ /x/"), StageAErrorKind.PARAMETER_TYPE));
        assertEquals(
                List.of("Check (ERROR): the left operand of NMATCH must be a string, not"
                        + " number ((AESEQ + 1) !~ /x/)"),
                soleMessagesOf(check("AESEQ + 1 !~ /x/"), StageAErrorKind.PARAMETER_TYPE));
        assertEquals(List.of(), check("AETERM =~ /x/").findings());
        assertEquals(List.of(), check("\"abc\" !~ /x/").findings());
    }


    /**
     * {@code builtinRef}: the level of every family of bare builtin operand — the cursor name, the
     * two cell builtins and the {@code define_vlm_} facts per value, the three variable-metadata
     * prefixes per variable, every other builtin a dataset fact.
     */
    @Test
    void eachBuiltinOperandFamilyHasItsLevel()
    {
        Map<String, Level> expected = new LinkedHashMap<>();
        expected.put("variable_name", Level.VARIABLE_METADATA);
        expected.put("variable_value", Level.VARIABLE_VALUE);
        expected.put("variable_value_length", Level.VARIABLE_VALUE);
        expected.put("define_vlm_length", Level.VARIABLE_VALUE);
        expected.put("variable_label", Level.VARIABLE_METADATA);
        expected.put("library_variable_label", Level.VARIABLE_METADATA);
        expected.put("define_variable_label", Level.VARIABLE_METADATA);
        expected.put("dataset_name", Level.DATASET);
        expected.put("library_dataset_name", Level.DATASET);
        expected.put("record_count", Level.DATASET);
        expected.forEach((name, level) ->
        {
            StageAReport report = check("empty(" + name + ")");
            assertEquals(List.of(), report.findings(), name);
            assertEquals(level, operand(report, 0).level(), name);
        });
    }


    /**
     * {@code num}: a bare-name list is the {@code values()} hint; a string-literal list is a value
     * list (no hint) and a column is a cell.
     */
    @Test
    void numOverABareNameListCarriesTheValuesHintAndOverAStringListDoesNot()
    {
        assertEquals(
                List.of("Check (ERROR): [AESEV, AETERM] is a list of column names; to read"
                        + " their values write values([AESEV, AETERM]) (num([AESEV, AETERM]))"),
                soleMessagesOf(check("empty(num([AESEV, AETERM]))"),
                        StageAErrorKind.PARAMETER_TYPE));
        assertEquals(List.of(), check("empty(num([\"1\", \"2\"]))").findings());
        assertEquals(List.of(), check("num(AESEV) == 1").findings());
    }


    /**
     * The {@code varname}-anchored calls ({@code max_value_length}): no name argument and the
     * current variable's name keep the call per variable; a named variable is a dataset fact.
     */
    @Test
    void aVarnameAnchoredCallIsPerVariableUnlessItNamesAVariable()
    {
        for (String anchored : List.of("max_value_length()", "max_value_length(varname())",
                "max_value_length(variable_name)"))
        {
            assertEquals(Level.VARIABLE_METADATA, operand(check(anchored + " > 5"), 0).level(),
                    anchored);
        }
        assertEquals(Level.DATASET, operand(check("max_value_length(\"AESEV\") > 5"), 0).level());
    }


    /** {@code sequence}: grouped it is group(K), ungrouped one dataset-level list. */
    @Test
    void aSequenceIsGroupLevelOnlyWhenGrouped()
    {
        assertEquals(new Granularity.Group(java.util.Set.of("USUBJID")),
                operand(check("empty(sequence(ETCD, group=[USUBJID], by=[asc(SESTDTC)]))"), 0)
                        .level().granularity());
        assertEquals(Level.DATASET,
                operand(check("empty(sequence(ETCD, by=[asc(SESTDTC)]))"), 0).level());
    }


    /**
     * {@code quantifiesJoined}: a quantifier over a call that is NOT {@code joined(…)} — an
     * element-wise predicate over a dataset-level list — keeps its argument's level (P8), never the
     * joined arm's record level; a quantifier with no argument is the arity finding pair, never a
     * checker failure.
     */
    @Test
    void aQuantifierOverANonJoinedCallKeepsItsArgumentsLevel()
    {
        Rule rule = withBindings("$l", "[\"2020-01-01\", \"x\"]");
        StageAReport report = check(rule, "any(is_valid_date($l))");
        assertEquals(List.of(), report.findings());
        assertEquals(Level.STUDY, root(report).level());
        assertEquals(Level.RECORD,
                root(check(ruleJoiningSe(), "any(joined(EPOCH == SE.EPOCH))")).level());
        assertEquals(List.of(StageAErrorKind.JOINED_QUANTIFIER, StageAErrorKind.ARITY),
                kinds(check(ruleJoiningSe(), "none()")));
    }


    /**
     * {@code presenceLevel}: a presence probe whose quoted name carries a {@code ${...}} driver
     * template is per row; a plain quoted name and a bare name are one dataset fact.
     */
    @Test
    void aTemplatedPresenceProbeIsPerRow()
    {
        assertEquals(Level.RECORD, root(check("var_exists(\"AP${APERIOD}SDT\")")).level());
        assertEquals(Level.DATASET, root(check("var_exists(\"APSDT\")")).level());
        assertEquals(Level.DATASET, root(check("var_exists(APSDT)")).level());
    }


    /**
     * {@code accessorName} / {@code computedAccessorOperands}: a non-string literal name and
     * {@code dataset=} are refused; a computed name or {@code dataset=} makes the accessor per row;
     * a string literal keeps it a dataset fact.
     */
    @Test
    void anAccessorsNameAndDatasetOperandsAreTypedAndLevelled()
    {
        assertEquals(
                List.of("Check (ERROR): var_label name must be a string (a literal, or an"
                        + " expression answering one), not number (var_label(5, \"DATA\"))"),
                soleMessagesOf(check("var_label(5, \"DATA\") == \"L\""),
                        StageAErrorKind.PARAMETER_TYPE));
        assertEquals(
                List.of("Check (ERROR): var_label dataset= must be a string (a literal, or an"
                        + " expression answering one), not number (var_label(\"AESEV\", \"DATA\","
                        + " dataset=5))"),
                soleMessagesOf(check("var_label(\"AESEV\", \"DATA\", dataset=5) == \"L\""),
                        StageAErrorKind.PARAMETER_TYPE));

        StageAReport computedName = check("var_label(upper(AESEV), \"DATA\") == \"L\"");
        assertEquals(List.of(), computedName.findings());
        assertEquals(Level.RECORD, operand(computedName, 0).level());
        StageAReport computedDataset = check(
                "var_label(\"AESEV\", \"DATA\", dataset=upper(DOMAIN)) == \"L\"");
        assertEquals(List.of(), computedDataset.findings());
        assertEquals(Level.RECORD, operand(computedDataset, 0).level());
        StageAReport literal = check("var_label(\"AESEV\", \"DATA\", dataset=\"AE\") == \"L\"");
        assertEquals(List.of(), literal.findings());
        assertEquals(Level.DATASET, operand(literal, 0).level());
    }


    /**
     * {@code registered}: only {@code referenced_key_is_unique} leaves its {@code keys=} out of its
     * level (they name columns of the target); another call's third argument is a read of the row.
     */
    @Test
    void onlyTheReferencedKeyCallLeavesItsKeysOutOfItsLevel()
    {
        StageAReport keys = check(
                "referenced_key_is_unique(\"AE\", key_variable=\"AESEQ\", keys=[USUBJID])");
        assertEquals(List.of(), keys.findings());
        assertEquals(Level.STUDY, root(keys).level());
        StageAReport third = check("substring(\"ABCDEF\", 1, AESEQ) == \"A\"");
        assertEquals(List.of(), third.findings());
        assertEquals(Level.RECORD, operand(third, 0).level());
    }


    /**
     * {@code checkParameterBinding}: {@code key_variable=} of the two referenced-dataset calls
     * takes the candidate names as strings — bare names are the finding for each, a string list is
     * not.
     */
    @Test
    void aBareNameKeyVariableIsRefusedForBothReferencedCalls()
    {
        for (String call : List.of("referenced_key_is_unique(RDOMAIN, ",
                "referenced_record_count(RDOMAIN, IDVARVAL, "))
        {
            String name = call.substring(0, call.indexOf('('));
            String bare = call + "key_variable=[IDVAR, AESEQ])";
            assertEquals(List.of("Check (ERROR): argument 'key_variable' of '" + name
                    + "' takes the candidate column names as strings resolved against the"
                    + " referenced dataset — write key_variable=[\"--SEQ\", \"ASEQ\"], not the bare"
                    + " names [IDVAR, AESEQ] (" + bare + ")"),
                    soleMessagesOf(check("not empty(" + bare + ")"),
                            StageAErrorKind.PARAMETER_TYPE),
                    bare);
            String strings = call + "key_variable=[\"--SEQ\"])";
            assertEquals(List.of(), check("not empty(" + strings + ")").findings(), strings);
        }
    }


    /**
     * {@code isDatasetSpelling}: only a bare COLUMN-kind name (or a quoted one) is a dataset
     * reference; a builtin or a {@code $} reference is typed by what it holds.
     */
    @Test
    void onlyAColumnShapedNameIsABareDatasetReference()
    {
        assertEquals(List.of(), check("record_count(domain=DM) > 0").findings());
        assertEquals(
                List.of("Check (ERROR): argument 'domain' of 'record_count' takes"
                        + " dataset-reference, not string (record_count(domain=dataset_name))"),
                soleMessagesOf(check("record_count(domain=dataset_name) > 0"),
                        StageAErrorKind.PARAMETER_TYPE));
        assertEquals(
                List.of("Check (ERROR): argument 'domain' of 'record_count' takes"
                        + " dataset-reference, not number (record_count(domain=$n))"),
                soleMessagesOf(
                        check(withBindings("$n", "AESEQ + 1"), "record_count(domain=$n) > 0"),
                        StageAErrorKind.PARAMETER_TYPE));
    }


    /** {@code groupKeys}: a sided group member keys the evaluated row by its left column. */
    @Test
    void aSidedGroupMemberKeysByItsLeftColumn()
    {
        StageAReport report = check("empty(max(AESEQ, group=[{left: USUBJID, right: RSUBJID}]))");
        assertEquals(List.of(), report.findings());
        assertEquals(new Granularity.Group(java.util.Set.of("USUBJID")),
                operand(report, 0).level().granularity());
    }


    /**
     * {@code isTypeSourceArgument}: a scalar literal of each kind is a {@code coalesce} type
     * source; an unpinned metadata key is not.
     */
    @Test
    void everyScalarLiteralKindIsACoalesceTypeSource()
    {
        Rule rule = withBindings("$b", "coalesce(extract_metadata(\"X\"), true)", "$s",
                "coalesce(extract_metadata(\"X\"), \"s\")", "$n",
                "coalesce(extract_metadata(\"X\"), 5)", "$c",
                "coalesce(extract_metadata(\"X\"), extract_metadata(\"Y\"))");
        assertEquals(java.util.Set.of("$b", "$s", "$n"),
                StageAChecker.columnTypedBindings(rule.bindingOrder()));
    }


    /**
     * {@code num(x)} types through its own value arm only in its one-argument form: a second
     * positional or a keyword argument takes the registry's arity check like any call (CJ-2 W6).
     */
    @Test
    void numOutsideItsOneArgumentFormIsAnArityError()
    {
        assertEquals(List.of(), check("num(AGE) > 1").findings());
        assertEquals(List.of(StageAErrorKind.ARITY), kinds(check("num(AGE, AGE) > 1")),
                String.valueOf(check("num(AGE, AGE) > 1").findings()));
        assertEquals(List.of(StageAErrorKind.ARITY), kinds(check("num(AGE, base=2) > 1")),
                String.valueOf(check("num(AGE, base=2) > 1").findings()));
    }
}
