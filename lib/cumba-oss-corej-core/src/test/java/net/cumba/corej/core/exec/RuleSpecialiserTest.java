package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Objects;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.ExpressionPrinter;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.corej.core.model.TestGrouping;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * Pins the bind-time specialisation stage (D77): the one prefix policy (D77c), the native
 * expression coverage (the {@code CheckConditionExpression} arm the old expander never touched),
 * the D92a / D92b / D77d exceptions that must survive specialisation untouched, and the engine's
 * D77b assertion that an unresolved {@code --} reaching the evaluator is an error, never a silent
 * substitution.
 */
class RuleSpecialiserTest
{

    private static IDataTable ae()
    {
        return MockTable.of().name("AE").col("AESTDTC", "2020-01-01").col("AELNKGRP", "G1").build();
    }


    private static Rule exprRule(String coreId, String expression)
    {
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId(coreId);
        rule.setCore(core);
        rule.setSensitivity(Sensitivity.RECORD);
        rule.setCheck(
                new CheckConditionExpression(CheckExpressionParser.parse(expression), expression));
        Outcome outcome = new Outcome();
        outcome.setMessage("m");
        rule.setOutcome(outcome);
        net.cumba.corej.core.RulePackageLoader.installNativeExpr(rule);
        return rule;
    }


    /** Populates the package-private Jackson any-setter target reflectively. */
    private static void addUnknownKey(Rule rule, String key)
    {
        try
        {
            java.lang.reflect.Field f = Rule.class.getDeclaredField("unknownKeys");
            f.setAccessible(true);
            @SuppressWarnings("unchecked")
            java.util.Collection<String> keys = (java.util.Collection<String>) f.get(rule);
            keys.add(key);
        }
        catch (ReflectiveOperationException e)
        {
            throw new IllegalStateException(e);
        }
    }


    private static String printed(Rule rule)
    {
        return ExpressionPrinter.print(Objects.requireNonNull(rule.getCheckExpr()));
    }

    // ---- the native-expression arm (the 167 instances the old expander never saw) ----


    @Test
    void aNativeExpressionCheckIsSpecialisedAtBindTime()
    {
        Rule rule = exprRule("TEST-NATIVE", "--STDTC == \"X\"");

        Rule specialised = RuleSpecialiser.specialise(rule, ae(), "AE");

        assertNotSame(rule, specialised);
        assertEquals("AESTDTC == \"X\"", printed(Objects.requireNonNull(specialised)));
        assertEquals("--STDTC == \"X\"", printed(rule),
                "the SOURCE rule must stay untouched — it is shared across datasets");
    }


    @Test
    void aQuotedNamePositionLiteralIsSpecialisedToo()
    {
        // The corpus spells var_exists with a quoted name 309 times; the exists family treats a
        // string literal as equivalent-by-definition to a reference, so the specialiser must
        // resolve it the same way.
        Rule rule = exprRule("TEST-QUOTED", "var_exists(\"--STDTC\")");

        Rule specialised = Objects.requireNonNull(RuleSpecialiser.specialise(rule, ae(), "AE"));

        assertEquals("var_exists(\"AESTDTC\")", printed(specialised));
    }


    @Test
    void theDollarSubstitutionAndRelrecFormsStayPerRow()
    {
        // D77d: both derive a column name from a CELL VALUE — no metadata resolves them early.
        Rule substitution = exprRule("TEST-SUBST",
                "--STDTC == \"X\" and not empty(AP${APERIOD:%02d}SDT)");
        Rule relrec = exprRule("TEST-RELREC", "RELREC.**DECOD == \"Y\"");

        Rule substitutionSpecialised = Objects
                .requireNonNull(RuleSpecialiser.specialise(substitution, ae(), "AE"));
        assertTrue(printed(substitutionSpecialised).contains("AP${APERIOD:%02d}SDT"),
                "a ${...} operand is per-row column selection and must survive verbatim: "
                        + printed(substitutionSpecialised));
        assertTrue(printed(substitutionSpecialised).contains("AESTDTC"),
                "…while the -- beside it still resolves");
        Rule relrecSpecialised = Objects
                .requireNonNull(RuleSpecialiser.specialise(relrec, ae(), "AE"));
        assertTrue(printed(relrecSpecialised).contains("RELREC.**DECOD"),
                "the dotted ** column half is per-row (Fix #5) and must survive: "
                        + printed(relrecSpecialised));
    }


    @Test
    void aConcreteRuleComesBackAsTheVerySameInstance()
    {
        Rule rule = exprRule("TEST-CONCRETE", "AESTDTC == \"X\"");

        assertSame(rule, RuleSpecialiser.specialise(rule, ae(), "AE"));
    }


    @Test
    void withoutADomainCodeNothingIsResolved()
    {
        Rule rule = exprRule("TEST-NODOMAIN", "--STDTC == \"X\"");

        assertSame(rule, RuleSpecialiser.specialise(rule, ae(), null));
    }

    // ---- D92b: name_pattern= is a string-literal selector, never a wildcard ----


    @Test
    void aNamePatternArgumentIsNeverRewritten()
    {
        Rule rule = exprRule("TEST-PATTERN", "variable_count(name_pattern=\"^--[A-Z]+FL$\") == 0");

        Rule specialised = RuleSpecialiser.specialise(rule, ae(), "AE");

        // The whole rule is concrete apart from the selector, so nothing changes at all.
        assertSame(rule, specialised);
        assertTrue(printed(rule).contains("^--[A-Z]+FL$"));
    }

    // ---- D92a: the inventory folds keep their template ----


    private static DatasetResolver.WithInventory inventory(IDataTable ae, IDataTable cm)
    {
        return new DatasetResolver.WithInventory()
        {

            @Override
            public IDataTable resolve(String name)
            {
                if ("AE".equals(name))
                {
                    return ae;
                }
                if ("CM".equals(name))
                {
                    return cm;
                }
                return null;
            }


            @Override
            public java.util.Set<String> availableDatasets()
            {
                return java.util.Set.of("AE", "CM");
            }
        };
    }


    /**
     * ⛔⛔ The D92a regression the plan demands: {@code variable_count(--LNKGRP)} folds across the
     * dataset INVENTORY using the pre-resolution template ({@code AE}&rarr;{@code AELNKGRP},
     * {@code CM}&rarr;{@code CMLNKGRP}). If the specialiser ever expands that name operand, the
     * count collapses to 1 (only the current domain's column resolves), the {@code < 2} check
     * fires, and CDISC-CG0022 / CG0024 report false findings on every conformant study — or, in
     * their real corpus shape, go inert. This test goes RED in exactly that case: both domains
     * carry the column, so a violation here means the template was lost.
     */
    @Test
    void variableCountKeepsItsTemplateAcrossTheInventory_bindingForm() throws Exception
    {
        IDataTable ae = ae();
        IDataTable cm = MockTable.of().name("CM").col("CMLNKGRP", "G1").build();

        // A compiled binding since wave 4b (PLAN-scalar-metadata-functions): the template is the
        // string literal "--LNKGRP", which the specialiser must leave as written (D92a).
        Rule rule = net.cumba.corej.core.RulePackageLoader
                .loadFromString("{\"rules\":{\"x\":{"
                        + "\"Core\":{\"Id\":\"TEST-D92A\"},\"Sensitivity\":\"Record\","
                        + "\"Bindings\":[{\"name\":\"$variable_count\","
                        + "\"expression\":\"variable_count(\\\"--LNKGRP\\\")\"}],"
                        + "\"Check\":{\"expression\":\"var_exists(\\\"--LNKGRP\\\") and"
                        + " $variable_count < 2\"},\"Outcome\":{\"Message\":\"m\"}}}}")
                .getRules().get("x");
        assertNull(Objects.requireNonNull(rule).getLoadError(), rule.getLoadError());

        RuleExecutionResult result = RuleRunnerCalls.execute(rule, ae, inventory(ae, cm), "AE",
                null, null);

        assertFalse(result.isError(), String.valueOf(result.getStatusMessage()));
        assertFalse(result.hasViolations(),
                "a violation here means the --LNKGRP template was specialised away and the fold "
                        + "counted only the current domain (D92a)");
        // And the rule still fires when the column genuinely exists nowhere else:
        IDataTable cmWithout = MockTable.of().name("CM").col("CMTRT", "X").build();
        RuleExecutionResult lone = RuleRunnerCalls.execute(rule, ae, inventory(ae, cmWithout), "AE",
                null, null);
        assertTrue(lone.hasViolations(), "non-vacuity: a lone --LNKGRP must still be flagged");
    }


    /** The same D92a contract for the INLINE spelling of the fold. */
    @Test
    void variableCountKeepsItsTemplateAcrossTheInventory_inlineForm()
    {
        IDataTable ae = ae();
        IDataTable cm = MockTable.of().name("CM").col("CMLNKGRP", "G1").build();

        Rule rule = exprRule("TEST-D92A-INLINE",
                "var_exists(\"--LNKGRP\") and variable_count(\"--LNKGRP\") < 2");

        RuleExecutionResult result = RuleRunnerCalls.execute(rule, ae, inventory(ae, cm), "AE",
                null, null);

        assertFalse(result.isError(), String.valueOf(result.getStatusMessage()));
        assertFalse(result.hasViolations(),
                "a violation here means the inline --LNKGRP operand was specialised away (D92a)");
    }

    // ---- Bindings / Match_Datasets / Grouping coverage ----


    /**
     * A binding's {@code --} target is resolved on the copy, the source left untouched. (The
     * vehicle was a declared {@code distinct} operation until runbook W8; the compiled binding
     * {@code distinct(--STDTC)} makes the same claim.)
     */
    @Test
    void bindingsAreSpecialised()
    {
        Rule rule = exprRule("TEST-OPS", "AESTDTC in $distinct");
        rule.setCompiledBindings(List.of(new CompiledBinding("$distinct",
                CheckExpressionParser.parse("distinct(--STDTC)"), List.of(), null)));

        Rule specialised = Objects.requireNonNull(RuleSpecialiser.specialise(rule, ae(), "AE"));

        assertNotSame(rule, specialised);
        assertEquals("distinct(AESTDTC)", ExpressionPrinter.print(
                Objects.requireNonNull(specialised.compiledBinding("$distinct")).expression()));
        assertEquals("distinct(--STDTC)",
                ExpressionPrinter.print(
                        Objects.requireNonNull(rule.compiledBinding("$distinct")).expression()),
                "the SOURCE binding must stay untouched — the list is shared across datasets");
    }


    @Test
    void aNonChildMatchDatasetNameIsResolvedAndAChildPatternIsNot()
    {
        MatchDataset join = new MatchDataset();
        join.setName("SUPP--");
        join.setKeys(List.of("USUBJID"));
        MatchDataset childPattern = new MatchDataset();
        childPattern.setName("SUPP--");
        childPattern.setChild(true);
        Rule rule = exprRule("TEST-MD", "--STDTC == \"X\"");
        rule.setMatchDatasets(List.of(join, childPattern));

        Rule specialised = Objects.requireNonNull(RuleSpecialiser.specialise(rule, ae(), "AE"));

        List<MatchDataset> resolved = Objects.requireNonNull(specialised.getMatchDatasets());
        assertEquals("SUPPAE", resolved.get(0).getName(),
                "a join reference is decidable from (rule × dataset) and resolves at bind time");
        assertEquals("SUPP--", resolved.get(1).getName(),
                "a Child entry's name is a PATTERN matched against the primary's own name — "
                        + "split-aware (SUPP-- must keep matching SUPPLBCH) — and must survive");
    }


    /**
     * {@code PLAN-split-supp-resolution} (Q6, D6, D10): a non-{@code Child} {@code SUPP--} /
     * {@code SQAP--} join name is the supplemental family of the primary's <b>domain code</b> —
     * {@code SUPPLB} on {@code LBCH} (not the table name's {@code SUPPLBCH}), {@code SQAPMH} on
     * {@code APMH} (the IG's name, not {@code SUPPAPMH}), {@code SUPPAE} for {@code SQAP--} on
     * {@code AE} (a synonym, never an error). The {@code Child} pin above stays: a pattern.
     */
    @Test
    void nonChildSuppWildcardIsTheDomainsFamily()
    {
        IDataTable lbch = MockTable.of().name("LBCH").col("DOMAIN", "LB").col("LBSEQ", "1").build();
        IDataTable apmh = MockTable.of().name("APMH").col("DOMAIN", "APMH").col("APID", "A1")
                .col("MHSEQ", "1").build();
        for (String[] c : List.of(new String[]
        {
                "SUPP--", "SUPPLB"
        }, new String[]
        {
                "SQAP--", "SUPPLB"
        }))
        {
            MatchDataset join = new MatchDataset();
            join.setName(c[0]);
            join.setKeys(List.of("USUBJID"));
            Rule rule = exprRule("TEST-MD-LB", "--SEQ == \"1\"");
            rule.setMatchDatasets(List.of(join));
            Rule specialised = Objects.requireNonNull(RuleSpecialiser.specialise(rule, lbch, "LB"));
            assertEquals(c[1],
                    Objects.requireNonNull(specialised.getMatchDatasets()).get(0).getName(),
                    c[0] + " on LBCH is the LB family");
        }
        MatchDataset ap = new MatchDataset();
        ap.setName("SUPP--");
        ap.setKeys(List.of("APID"));
        Rule apRule = exprRule("TEST-MD-AP", "--TERM == \"X\"");
        apRule.setMatchDatasets(List.of(ap));
        assertEquals("SQAPMH",
                Objects.requireNonNull(
                        Objects.requireNonNull(RuleSpecialiser.specialise(apRule, apmh, "APMH"))
                                .getMatchDatasets())
                        .get(0).getName(),
                "SUPP-- on an AP primary is the IG's SQAP name (D10)");
        MatchDataset synonym = new MatchDataset();
        synonym.setName("SQAP--");
        synonym.setKeys(List.of("USUBJID"));
        Rule aeRule = exprRule("TEST-MD-AE", "--STDTC == \"X\"");
        aeRule.setMatchDatasets(List.of(synonym));
        assertEquals("SUPPAE", Objects.requireNonNull(Objects
                .requireNonNull(RuleSpecialiser.specialise(aeRule, ae(), "AE")).getMatchDatasets())
                .get(0).getName(), "SQAP-- on AE is SUPP-- (D10)");
    }


    @Test
    void groupingVariablesAndOutputVariablesAreSpecialised()
    {
        Rule rule = exprRule("TEST-GRP", "--STDTC == \"X\"");
        rule.setGrouping(TestGrouping.of(List.of("USUBJID", "--SEQ")));
        Outcome outcome = new Outcome();
        outcome.setMessage("m");
        outcome.setOutputVariables(List.of("--STDTC", "!--SEQ"));
        rule.setOutcome(outcome);

        Rule specialised = Objects.requireNonNull(RuleSpecialiser.specialise(rule, ae(), "AE"));

        assertEquals(List.of("USUBJID", "AESEQ"), specialised.effectiveGroupingVariables());
        assertEquals(List.of("AESTDTC", "!AESEQ"),
                Objects.requireNonNull(specialised.getOutcome()).getOutputVariables());
        assertEquals(List.of("--STDTC", "!--SEQ"),
                Objects.requireNonNull(rule.getOutcome()).getOutputVariables(),
                "the SOURCE outcome must stay untouched");
    }


    @Test
    void aLoadErrorRuleIsNeverRewritten()
    {
        Rule rule = exprRule("TEST-LOADERR", "--STDTC == \"X\"");
        rule.setLoadError("bad enum");

        assertSame(rule, RuleSpecialiser.specialise(rule, ae(), "AE"));
    }

    // ---- D77b: the engine asserts instead of resolving ----


    /**
     * A {@code --} that survives to the evaluator (here: no domain code, so the specialisation
     * stage cannot resolve anything) is an ERROR, never a silent substitution and never a silent
     * empty verdict. This is the assertion that makes a specialisation coverage gap loud.
     */
    @Test
    void anUnresolvedDashReachingTheEvaluatorIsAnError()
    {
        Rule rule = exprRule("TEST-ASSERT", "--STDTC == \"X\"");
        IDataTable nameless = MockTable.of().col("AESTDTC", "2020-01-01").build();

        ExpressionException ex = assertThrows(ExpressionException.class,
                () -> RuleRunnerCalls.execute(rule, nameless, name -> null, null, null, null));
        assertTrue(ex.getMessage().contains("--STDTC"), ex.getMessage());
        assertTrue(ex.getMessage().contains("RuleSpecialiser"), ex.getMessage());
    }


    @Test
    void theSpecialisedCopyCarriesUnknownKeysAndSeverity()
    {
        Rule rule = exprRule("TEST-COPY", "--STDTC == \"X\"");
        rule.setSeverity(net.cumba.datatable.report.Severity.WARNING);
        addUnknownKey(rule, "X-Custom");

        Rule specialised = Objects.requireNonNull(RuleSpecialiser.specialise(rule, ae(), "AE"));

        assertNotSame(rule, specialised);
        assertEquals(net.cumba.datatable.report.Severity.WARNING, specialised.getSeverity());
        assertTrue(specialised.getUnknownKeys().contains("X-Custom"),
                "the shallow copy must carry the final unknownKeys content too");
        assertNull(specialised.getLoadError());
    }


    /**
     * PACK G fold (G8 LOW1): {@code Rule.operandForms} is a memo, and {@code shallowCopy} carries
     * every field across. A template whose memo was read before specialisation (a rule run once
     * without a domain code, then bound to a domain) must not hand its {@code --} keyword form to
     * the copy: the finding projection would evaluate the unresolved name.
     */
    @Test
    void theOperandFormsMemoFollowsTheSpecialisedCheck()
    {
        Rule rule = exprRule("TEST-OPFORMS", "max_value_length(--STDTC, unit=\"bytes\") > 4");
        net.cumba.corej.core.expr.ast.Expr templateForm = rule.operandForms()
                .get("variable_max_size");
        assertEquals("max_value_length(--STDTC, unit=\"bytes\")",
                ExpressionPrinter.print(Objects.requireNonNull(templateForm)),
                "the template's memo holds its own -- form");

        Rule specialised = Objects.requireNonNull(RuleSpecialiser.specialise(rule, ae(), "AE"));

        assertNotSame(rule, specialised);
        assertEquals("max_value_length(AESTDTC, unit=\"bytes\")",
                ExpressionPrinter.print(Objects
                        .requireNonNull(specialised.operandForms().get("variable_max_size"))),
                "the copy's keyword form is its own resolved Check's, not the template's memo");
        assertSame(templateForm, rule.operandForms().get("variable_max_size"),
                "the template keeps its own memo");
    }

    // ---- CJ-2 W5 (SIDEFX): every resolved field is SET on the copy ----


    /**
     * CJ-2 W5 (SIDEFX): the copy carries the resolved Precondition, check levels, grouping
     * variables and excluded output variables — {@code shallowCopy} copies each by reference,
     * unresolved, so a forgotten setter would hand the evaluator the {@code --} template — and the
     * source rule keeps its templates.
     */
    @Test
    void theCopyCarriesEveryResolvedField()
    {
        Rule rule = exprRule("TEST-FIELDS", "--STDTC == \"X\"");
        rule.setPrecondition(new CheckConditionExpression(
                CheckExpressionParser.parse("--LNKGRP != \"\""), "--LNKGRP != \"\""));
        java.util.Map<net.cumba.datatable.report.Severity, net.cumba.corej.core.expr.ast.Expr> levels = new java.util.LinkedHashMap<>();
        levels.put(net.cumba.datatable.report.Severity.ERROR,
                CheckExpressionParser.parse("--STDTC == \"E\""));
        levels.put(net.cumba.datatable.report.Severity.WARNING,
                CheckExpressionParser.parse("--LNKGRP == \"W\""));
        rule.setCheckLevelExprs(levels);
        net.cumba.corej.core.model.GroupingSpec grouping = new net.cumba.corej.core.model.GroupingSpec();
        grouping.setVariables(List.of("USUBJID", "--LNKGRP"));
        rule.setGrouping(grouping);
        rule.setExcludedOutputVariables(new java.util.LinkedHashSet<>(List.of("--SEQ", "USUBJID")));

        Rule specialised = Objects.requireNonNull(RuleSpecialiser.specialise(rule, ae(), "AE"));

        assertNotSame(rule, specialised);
        assertEquals("AELNKGRP != \"\"", ExpressionPrinter.print(
                ((CheckConditionExpression) Objects.requireNonNull(specialised.getPrecondition()))
                        .expr()));
        java.util.Map<net.cumba.datatable.report.Severity, net.cumba.corej.core.expr.ast.Expr> resolved = Objects
                .requireNonNull(specialised.getCheckLevelExprs());
        assertEquals("AESTDTC == \"E\"", ExpressionPrinter.print(
                Objects.requireNonNull(resolved.get(net.cumba.datatable.report.Severity.ERROR))));
        assertEquals("AELNKGRP == \"W\"", ExpressionPrinter.print(
                Objects.requireNonNull(resolved.get(net.cumba.datatable.report.Severity.WARNING))));
        assertEquals(List.of("USUBJID", "AELNKGRP"),
                Objects.requireNonNull(specialised.getGrouping()).getVariables());
        assertEquals(List.of("AESEQ", "USUBJID"),
                List.copyOf(Objects.requireNonNull(specialised.getExcludedOutputVariables())));

        assertEquals("--LNKGRP != \"\"", ExpressionPrinter.print(
                ((CheckConditionExpression) Objects.requireNonNull(rule.getPrecondition())).expr()),
                "the SOURCE precondition stays untouched");
        assertEquals(List.of("USUBJID", "--LNKGRP"), grouping.getVariables(),
                "the SOURCE grouping stays untouched");
    }


    /**
     * CJ-2 W5 (RETVAL): a {@code SUPP--} join name on a dataset that supplies no domain code (no
     * {@code DOMAIN} column, no name) stays as written — the very entry, never a stand-in.
     */
    @Test
    void aJoinNameTheDatasetCannotResolveIsTheVeryEntry()
    {
        MatchDataset join = new MatchDataset();
        join.setName("SUPP--");
        join.setKeys(List.of("USUBJID"));
        Rule rule = exprRule("TEST-MD-KEEP", "--STDTC == \"X\"");
        rule.setMatchDatasets(List.of(join));
        IDataTable nameless = MockTable.of().col("AESTDTC", "2020-01-01").build();

        Rule specialised = Objects.requireNonNull(RuleSpecialiser.specialise(rule, nameless, "AE"));

        assertNotSame(rule, specialised, "the Check still resolves");
        assertEquals("AESTDTC == \"X\"", printed(specialised));
        List<MatchDataset> joins = Objects.requireNonNull(specialised.getMatchDatasets());
        assertEquals(1, joins.size());
        assertSame(join, joins.get(0));
    }

    // ---- CJ-2 W6: identity when nothing resolves, every field read ----


    private static Rule loaded(String ruleBody)
    {
        try
        {
            Rule rule = net.cumba.corej.core.RulePackageLoader
                    .loadFromString(
                            "{\"rules\":{\"X-1\":{\"Core\":{\"Id\":\"X-1\"}," + ruleBody + "}}}")
                    .getRules().get("X-1");
            assertNull(rule.getLoadError(), rule.getLoadError());
            return rule;
        }
        catch (java.io.IOException e)
        {
            throw new java.io.UncheckedIOException(e);
        }
    }


    /**
     * CJ-2 W6 (LOGIC, the level map and the excluded outputs): a concrete multi-level rule, and a
     * concrete rule that excludes an output, come back as the very same instance — an unchanged
     * level condition or excluded name is no change.
     */
    @Test
    void aConcreteLevelMapAndAConcreteExclusionAreNoChange()
    {
        Rule levels = loaded("\"Sensitivity\":\"Record\",\"Check\":{"
                + "\"ERROR\":{\"expression\":\"AESTDTC == \\\"X\\\"\"},"
                + "\"INFO\":{\"expression\":\"AESTDTC == \\\"Y\\\"\",\"Message\":\"w\"}},"
                + "\"Outcome\":{\"Message\":\"m\"}");
        assertSame(levels, RuleSpecialiser.specialise(levels, ae(), "AE"));
        Rule excluding = loaded("\"Sensitivity\":\"Record\"," + "\"Check\":{\"expression\":"
                + "\"AESTDTC == \\\"X\\\" and AELNKGRP == \\\"G1\\\"\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"!AELNKGRP\"]}}");
        assertEquals(java.util.Set.of("AELNKGRP"), excluding.getExcludedOutputVariables());
        assertSame(excluding, RuleSpecialiser.specialise(excluding, ae(), "AE"));
    }


    /**
     * CJ-2 W6 (LOGIC, {@code resolveTree}): a concrete {@code any} / {@code not} Check tree is kept
     * by identity; one holding a {@code --} name is rebuilt with the name resolved.
     */
    @Test
    void anyAndNotTreesAreKeptWhenConcreteAndRebuiltWhenResolved()
    {
        for (boolean wildcard : new boolean[]
        {
                false, true
        })
        {
            String name = wildcard ? "--STDTC" : "AESTDTC";
            String text = name + " == \"X\"";
            CheckConditionExpression leaf = new CheckConditionExpression(
                    CheckExpressionParser.parse(text), text);
            for (net.cumba.corej.core.model.CheckCondition tree : List.of(
                    new net.cumba.corej.core.model.CheckConditionAny(List.of(leaf)),
                    new net.cumba.corej.core.model.CheckConditionNot(leaf)))
            {
                Rule rule = exprRule("TEST-TREE", text);
                rule.setCheck(tree);
                Rule specialised = Objects
                        .requireNonNull(RuleSpecialiser.specialise(rule, ae(), "AE"));
                if (wildcard)
                {
                    assertNotSame(tree, specialised.getCheck());
                    assertTrue(String.valueOf(specialised.getCheck()).contains("AESTDTC"),
                            String.valueOf(specialised.getCheck()));
                    assertFalse(String.valueOf(specialised.getCheck()).contains("--STDTC"),
                            String.valueOf(specialised.getCheck()));
                }
                else
                {
                    assertSame(rule, specialised, tree.getClass().getSimpleName());
                }
            }
        }
    }


    /**
     * CJ-2 W6 (LOGIC, {@code inlineSplicedNames}): a bound {@code --} name at a splice member is
     * inlined wherever the splicing call stands — also as the RIGHT operand of a comparison.
     */
    @Test
    void aSpliceMemberOnTheRightOfAComparisonIsInlined()
    {
        IDataTable ae = RealTableFixture.of("AE").str("DOMAIN", "AE", "AE", "AE")
                .str("USUBJID", "A", "A", "B").lng("AESEQ", 1L, 1L, 2L).build();
        assertEquals(List.of(1L, 2L), SequenceFunctionTest.fired(ae,
                "1 < record_count(group=[USUBJID, $k])", "$k", "\"--SEQ\""));
        // the specialised Check itself holds the concrete name (D77: the declared tree IS the
        // concrete tree), not only the run-time splice
        Rule rule = SequenceFunctionTest.load("1 < record_count(group=[USUBJID, $k])", "$k",
                "\"--SEQ\"");
        Rule specialised = Objects.requireNonNull(RuleSpecialiser.specialise(rule, ae, "AE"));
        String printed = ExpressionPrinter
                .print(Objects.requireNonNull(specialised.getCheckExpr()));
        assertTrue(printed.contains("AESEQ"), printed);
        assertFalse(printed.contains("$k"), printed);
    }
}
