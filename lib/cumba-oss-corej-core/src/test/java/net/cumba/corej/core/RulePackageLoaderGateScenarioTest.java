package net.cumba.corej.core;

import static net.cumba.corej.core.NoCheckAssertions.NEUTRAL_CHECK;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.lang.reflect.Method;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.corej.core.model.RulePackage;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The other side of the loader's optional-block guards and semantic conditions (Pack CJ-2 W3, the
 * NULL / LOGIC survivors of {@code RulePackageLoader}): a parked rule with no identity at all, the
 * seam-exemption self-check, the seam re-run over bindings and through binding aliases, the
 * define-item-only notice wherever the accessor stands, the {@code Requirements} facet overlap on a
 * typed {@code None} entry, the dangling-{@code $} message's surfaces, the derivation log lines,
 * the qualified-source reasons under a forward RELREC entry, the {@code Expansion} combination
 * refusal and the retired generic presence call wherever it stands. Each case asserts the exact
 * answer on both sides of the condition.
 */
class RulePackageLoaderGateScenarioTest
{

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String ID = "T-SCENARIO";

    private static Rule load(Map<String, Object> members) throws IOException
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", ID));
        rule.putAll(members);
        rule.putIfAbsent("Outcome", Map.of("Message", "m"));
        String json = JSON.writeValueAsString(Map.of("rules", Map.of("x", rule)));
        Rule loaded = RulePackageLoader.loadFromString(json).getRules().get("x");
        assertNotNull(loaded, json);
        return loaded;
    }


    private static Map<String, Object> check(String expression)
    {
        Map<String, Object> members = new LinkedHashMap<>();
        members.put("Check", Map.of("expression", expression));
        return members;
    }


    /** A hand-built rule carrying only its id, for the package-private per-rule seams. */
    private static Rule bare(String check)
    {
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId(ID);
        rule.setCore(core);
        rule.setCheck(new CheckConditionExpression(CheckExpressionParser.parse(check), check));
        return rule;
    }


    private static CompiledBinding binding(String name, String expression)
    {
        return new CompiledBinding(name, CheckExpressionParser.parse(expression), List.of(), null);
    }

    // -----------------------------------------------------------------------
    // Log capture
    // -----------------------------------------------------------------------

    /** A body that may throw the checked {@link IOException} the loader declares. */
    @FunctionalInterface
    private interface LoadingBody
    {

        void run() throws IOException;

    }

    /** The formatted lines {@link RulePackageLoader}'s logger emits at {@code level} or above. */
    private static List<String> logged(Level level, LoadingBody body) throws IOException
    {
        List<String> lines = new ArrayList<>();
        Handler handler = new Handler()
        {

            @Override
            public void publish(LogRecord logRecord)
            {
                if (logRecord.getLevel().intValue() >= level.intValue())
                {
                    lines.add(MessageFormat.format(logRecord.getMessage(),
                            logRecord.getParameters()));
                }
            }


            @Override
            public void flush()
            {
                // no-op
            }


            @Override
            public void close()
            {
                // no-op
            }
        };
        handler.setLevel(Level.ALL);
        Logger juli = Logger.getLogger(RulePackageLoader.class.getName());
        Level previous = juli.getLevel();
        juli.addHandler(handler);
        juli.setLevel(Level.ALL);
        try
        {
            body.run();
        }
        finally
        {
            juli.removeHandler(handler);
            juli.setLevel(previous);
        }
        return lines;
    }

    // -----------------------------------------------------------------------
    // removeParkedRules: a parked rule with no identity falls back to a usable map key only
    // -----------------------------------------------------------------------


    private static String parkedSummary(@Nullable String key) throws IOException
    {
        Rule rule = new Rule();
        rule.setExecutabilityJson("Not Executable");
        Map<String, Rule> rules = new HashMap<>();
        rules.put(key, rule);
        RulePackage pkg = new RulePackage();
        pkg.setRules(rules);
        List<String> lines = logged(Level.WARNING, () -> RulePackageLoader.removeParkedRules(pkg));
        assertTrue(pkg.getRules().isEmpty(), "the parked rule is dropped");
        assertEquals(1, lines.size(), lines::toString);
        return lines.getFirst();
    }


    /**
     * Outside {@code finishLoad} (which stamps the load key first) a rule with neither a
     * {@code Core.Id} nor a load key is named by its map key — unless that key is null or blank,
     * where {@code <unknown>} is all there is.
     */
    @Test
    void aParkedRuleWithNoIdentityIsNamedByAUsableMapKeyOnly() throws IOException
    {
        String tail = " (enable DEBUG on " + RulePackageLoader.class.getName()
                + " for each rule's ExecutabilityHint)";
        String head = "[parked] 1 rule declaring Executability: \"Not Executable\" was not loaded"
                + " and will not run: ";
        assertEquals(head + "the-key" + tail, parkedSummary("the-key"));
        assertEquals(head + "<unknown>" + tail, parkedSummary("  "));
        assertEquals(head + "<unknown>" + tail, parkedSummary(null));
    }

    // -----------------------------------------------------------------------
    // checkedRegistryCallSeamExemptions: the self-check holds and yields the published set
    // -----------------------------------------------------------------------


    /**
     * The exemption set's self-check runs once, in a holder's static initialiser, so its invariants
     * are re-run here: every member is a registered compiler-dispatched name with no
     * {@code EvalFunction}, every tailored reader is a member, and the result is the published set.
     */
    @Test
    void theSeamExemptionSelfCheckHoldsAndYieldsThePublishedSet() throws Exception
    {
        Method selfCheck = RulePackageLoader.class
                .getDeclaredMethod("checkedRegistryCallSeamExemptions");
        selfCheck.setAccessible(true);
        Set<?> checked = (Set<?>) selfCheck.invoke(null);
        assertEquals(RulePackageLoader.registryCallSeamExemptions(), checked);
        assertFalse(checked.isEmpty());
    }

    // -----------------------------------------------------------------------
    // rerunSeamsUnjudged: the bindings, a list item, and the binding a $ holds
    // -----------------------------------------------------------------------


    /** A rule binding {@code $v: DTHFL}, {@code $c: AETERM == "x"} and {@code $a: $c}, clean. */
    private static Rule boundRule() throws IOException
    {
        Map<String, Object> members = check(NEUTRAL_CHECK);
        members.put("Bindings",
                List.of(Map.of("name", "$v", "expression", "DTHFL"),
                        Map.of("name", "$c", "expression", "AETERM == \"x\""),
                        Map.of("name", "$a", "expression", "$c")));
        Rule rule = load(members);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private static @Nullable String rerun(Rule rule, String level)
    {
        boolean refused = RulePackageLoader.rerunSeamsUnjudged(rule,
                List.of(CheckExpressionParser.parse(level)), null);
        assertEquals(refused, rule.getLoadError() != null, level);
        return rule.getLoadError();
    }


    /** The re-run judges each binding's expression: its registry-call seams and its levels. */
    @Test
    void theRerunJudgesEveryBindingsSeamsAndLevels() throws IOException
    {
        Rule seam = boundRule();
        seam.setCompiledBindings(
                List.of(binding("$q", "referenced_dataset_variables(\"RDOMAIN\")")));
        assertEquals("Expression construct not supported by the native evaluator: argument 'name'"
                + " of 'referenced_dataset_variables' takes a column reference, not the literal"
                + " RDOMAIN — a quoted name is a string, never a column",
                rerun(seam, NEUTRAL_CHECK));
        Rule level = boundRule();
        level.setCompiledBindings(List.of(binding("$p", "AETERM"),
                binding("$q", "\"a\" in minus($p, subtract=[\"x\"])")));
        assertEquals("the list function minus(…) in the binding $q cannot read the per-row or"
                + " per-variable operand `$p` — a set difference reads only dataset-level lists",
                rerun(level, NEUTRAL_CHECK));
        Rule condition = boundRule();
        condition.setCompiledBindings(List.of(binding("$v", "DTHFL"), binding("$q", "not $v")));
        assertEquals("bare reference '$v' is not a boolean condition",
                rerun(condition, NEUTRAL_CHECK));
        // where stage A did not judge, the ~ pattern is the seams' own refusal
        assertEquals("the pattern of ~ is not a valid regular expression: Unclosed group",
                rerun(boundRule(), "AETERM ~ /(/x/ == \"y\""));
    }


    static Stream<Arguments> heldBindings()
    {
        String refused = "bare reference '$v' is not a boolean condition";
        return Stream.of(
                // a value binding at a condition position, also inside a list item's condition
                Arguments.of("not $v", refused), Arguments.of("true in [(not $v), false]", refused),
                Arguments.of("true in [false, (not $v)]", refused),
                // a condition-shaped binding, directly and through an alias, is a condition
                Arguments.of("not $c", null), Arguments.of("not $a", null),
                // an undeclared name holds nothing (the dangling-$ gate is another pass's)
                Arguments.of("not $nope", null));
    }


    /**
     * The condition-position gate of the re-run follows a {@code $} to the expression its binding
     * holds, through aliases, and refuses only a value there.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("heldBindings")
    void theRerunFollowsABindingToTheExpressionItHolds(String level, @Nullable String expected)
        throws IOException
    {
        assertEquals(expected, rerun(boundRule(), level), level);
    }


    /** An alias to an undeclared name holds that name — a reference, not a condition. */
    @Test
    void anAliasToAnUndeclaredNameHoldsThatName() throws IOException
    {
        Rule rule = boundRule();
        rule.setCompiledBindings(List.of(binding("$w", "$zz")));
        assertEquals("bare reference '$w' is not a boolean condition", rerun(rule, "not $w"));
    }

    // -----------------------------------------------------------------------
    // checkVariableUniverse: the define-item-only notice
    // -----------------------------------------------------------------------


    private static String defineNotice(String accessor)
    {
        return "[" + ID + "] reads the define-item-only attribute " + accessor + " under the Data"
                + " variable universe: a data column with no Define-XML ItemDef reads it as"
                + " absent. Declare Variable_Universe: Define to iterate the ItemDefs instead"
                + " (PLAN-leaf-scope-domain-inference.md §3.7)";
    }

    private static final String CCODE = "var_ccode(\"DEFINE\") == \"C1\"";

    private static final String VAR_NEUTRAL = "varname() == \"AETERM\"";

    static Stream<Arguments> defineItemOnlyReads()
    {
        List<Arguments> rows = new ArrayList<>();
        for (ExprNesting.Placed placed : ExprNesting.condition(CCODE, VAR_NEUTRAL))
        {
            rows.add(Arguments.of(placed.position(), placed.text(), "var_ccode"));
        }
        rows.add(Arguments.of("operand-right", "\"C1\" == var_ccode(\"DEFINE\")", "var_ccode"));
        rows.add(Arguments.of("call-arg-first", "coalesce(var_ccode(\"DEFINE\"), \"x\") == \"C1\"",
                "var_ccode"));
        rows.add(Arguments.of("call-arg-last", "coalesce(\"x\", var_ccode(\"DEFINE\")) == \"C1\"",
                "var_ccode"));
        rows.add(Arguments.of("call-kwarg", "coalesce(\"x\", b=var_ccode(\"DEFINE\")) == \"C1\"",
                "var_ccode"));
        // the set's members at DEFINE, and the siblings: another level, another attribute
        rows.add(
                Arguments.of("decode-matches", "define_variable_decode_matches(varname()) == false",
                        "define_variable_decode_matches"));
        rows.add(Arguments.of("decode-matches-no-argument",
                "define_variable_decode_matches() == false", "define_variable_decode_matches"));
        rows.add(Arguments.of("external-dictionary", "var_external_dictionary(\"DEFINE\") == \"x\"",
                "var_external_dictionary"));
        rows.add(Arguments.of("ccode-library", "var_ccode(\"LIBRARY\") == \"C1\"", null));
        rows.add(Arguments.of("label-define", "var_label(\"DEFINE\") == \"x\"", null));
        // a composite holding no define-item-only accessor names none (CJ-2 W6)
        rows.add(Arguments.of("and-without-accessor",
                VAR_NEUTRAL + " and var_label(\"DEFINE\") == \"x\"", null));
        rows.add(Arguments.of("or-without-accessor",
                VAR_NEUTRAL + " or var_ccode(\"LIBRARY\") == \"C1\"", null));
        return rows.stream();
    }


    /**
     * A define-item-only accessor read at the DEFINE level is named once, wherever it stands; the
     * same accessor at another level, and another accessor at DEFINE, are not.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("defineItemOnlyReads")
    void theDefineItemOnlyNoticeNamesTheAccessorWhereverItStands(String position, String expression,
            @Nullable String accessor)
        throws IOException
    {
        Rule[] loaded = new Rule[1];
        List<String> notices = logged(Level.INFO, () -> loaded[0] = load(check(expression)))
                .stream().filter(l -> l.contains("define-item-only")).toList();
        assertNull(loaded[0].getLoadError(), position + ": " + loaded[0].getLoadError());
        assertEquals(accessor == null ? List.of() : List.of(defineNotice(accessor)), notices,
                position);
    }

    // -----------------------------------------------------------------------
    // reportFacetOverlap: the right-hand facet's type suffix is folded too
    // -----------------------------------------------------------------------


    /** A typed {@code None} entry still overlaps the untyped {@code All} entry it names. */
    @Test
    void aTypedNoneEntryOverlapsTheAllEntryItNames() throws IOException
    {
        Map<String, Object> members = check("AESEV == \"x\"");
        members.put("Requirements",
                Map.of("Variables", Map.of("All", List.of("AESEV"), "None", List.of("AESEV:N"))));
        String error = load(members).getLoadError();
        assertNotNull(error);
        // the full joined error, member by member (review LOW-4 of CJ-2 W3): the typed None entry's
        // own refusal, then the overlap
        assertEquals(List.of("[" + ID
                + "] Requirements.Variables.None entry 'AESEV:N' carries a type"
                + " suffix, which None does not accept (ruling D1): it would mean \"no variable of that"
                + " type may be present\", which is also satisfied by a variable of the OTHER type —"
                + " the opposite of how it reads. Drop the suffix, or express the type demand in All"
                + " or Any",
                "[" + ID + "] Requirements.Variables entry 'AESEV' appears in both All and None — the"
                        + " entry would have to be both present and absent"),
                List.of(error.split("; ")));
    }

    // -----------------------------------------------------------------------
    // validateOperationReferences: the bound names and the message's surfaces
    // -----------------------------------------------------------------------


    private static String dangling(String surface, String operands)
    {
        return "[" + ID + "] " + surface + " references the operand"
                + (operands.contains(",") ? "s " : " ") + operands
                + " which no binding defines: the name never enters the evaluation context, so the"
                + " leaf yields no rows and the rule silently checks nothing";
    }


    private static @Nullable String references(Rule rule)
    {
        RulePackageLoader.validateOperationReferences(rule);
        return rule.getLoadError();
    }


    /**
     * A name a compiled binding defines is not dangling, even with no authored {@code Bindings:}
     * entry beside it; the message names exactly the surfaces that read a dangling name.
     */
    @Test
    void theDanglingReferenceMessageNamesExactlyItsSurfaces()
    {
        Rule bound = bare("$x == 1");
        bound.setCompiledBindings(List.of(binding("$x", "AETERM")));
        assertNull(references(bound));
        assertEquals(dangling("Check", "$q"), references(bare("$q == 1")));
        Rule checkAndBindings = bare("$x == 1");
        checkAndBindings.setCompiledBindings(List.of(binding("$y", "$zz")));
        assertEquals(dangling("Check and Bindings", "$x, $zz"), references(checkAndBindings));
        Rule bindings = bare("$y == 1");
        bindings.setCompiledBindings(List.of(binding("$y", "$zz")));
        assertEquals(dangling("Bindings", "$zz"), references(bindings));
        Rule preconditionAndBindings = bare("$y == 1");
        preconditionAndBindings.setCompiledBindings(List.of(binding("$y", "$zz")));
        preconditionAndBindings.setPrecondition(
                new CheckConditionExpression(CheckExpressionParser.parse("$pp == 1"), "$pp == 1"));
        assertEquals(dangling("Precondition and Bindings", "$pp, $zz"),
                references(preconditionAndBindings));
        // a lone `$` is no operand name: the sigil alone names nothing
        assertNull(references(bare("not empty($)")));
    }

    // -----------------------------------------------------------------------
    // deriveOmittedFields: the disagreement line and the LIKELY summary
    // -----------------------------------------------------------------------

    private static final String RECORD_LIKELY = "AESEV == \"MILD\"";

    private static final String DATASET_CERTAIN = "not var_is_empty(--ORRES) and not"
            + " var_exists(\"--ORRESU\")";

    private static List<String> derivationLines(Map<String, Object> members) throws IOException
    {
        return logged(Level.FINEST, () -> load(members)).stream()
                .filter(l -> l.contains("derivation") || l.contains("derived")).toList();
    }


    /** An authored value the derivation disagrees with is named at INFO; an agreeing one is not. */
    @Test
    void anAuthoredValueTheDerivationDisagreesWithIsNamed() throws IOException
    {
        Map<String, Object> disagreeing = check(RECORD_LIKELY);
        disagreeing.put("Sensitivity", "Dataset");
        assertEquals(List.of("[" + ID + "] authored Sensitivity 'Dataset' overrides the derivation"
                + " 'Record' (explicit value wins)"), derivationLines(disagreeing));
        Map<String, Object> agreeing = check(RECORD_LIKELY);
        agreeing.put("Sensitivity", "Record");
        assertEquals(List.of(), derivationLines(agreeing));
    }


    /** Only a LIKELY derivation is tallied and summarised; a CERTAIN one is silent. */
    @Test
    void onlyALikelyDerivationIsSummarised() throws IOException
    {
        List<String> likely = derivationLines(check(RECORD_LIKELY));
        assertEquals(2, likely.size(), likely::toString);
        assertTrue(
                likely.getFirst().startsWith("[" + ID + "] derived Sensitivity 'Record' (LIKELY:"),
                likely::toString);
        assertEquals("1 rule(s) applied a LIKELY derivation: {Sensitivity=1} (per-rule detail at"
                + " DEBUG)", likely.get(1));
        assertEquals(List.of(), derivationLines(check(DATASET_CERTAIN)));
    }

    // -----------------------------------------------------------------------
    // qualifiedSourceError: an undeclared qualifier under a forward RELREC entry
    // -----------------------------------------------------------------------


    private static MatchDataset entry(String name)
    {
        MatchDataset md = new MatchDataset();
        md.setName(name);
        return md;
    }


    /**
     * Under a forward RELREC entry an undeclared qualifier is a declared related domain for a group
     * member, but no source for a join key; without one it names no entry at all.
     */
    @Test
    void anUndeclaredQualifierIsARelatedDomainForAGroupMemberOnly()
    {
        List<MatchDataset> withRelrec = List.of(entry("AE"), entry("RELREC"));
        assertNull(RulePackageLoader.qualifiedSourceError(withRelrec, "DM", "DM.ARM", -1));
        assertEquals("names no keyed Match_Datasets entry DM of this rule — a RELREC related"
                + " domain is a declared qualifier (P-14) but not an ordinary keyed join: a"
                + " qualified variable reads a record bound by the rule's own keyed entry DM",
                RulePackageLoader.qualifiedSourceError(withRelrec, "DM", "DM.ARM", 0));
        assertEquals("names no Match_Datasets entry DM of this rule — a qualified variable names"
                + " where the record-side value comes from: the rule's own entry DM, read at the"
                + " row's bound DM record",
                RulePackageLoader.qualifiedSourceError(List.of(entry("AE")), "DM", "DM.ARM", -1));
    }

    // -----------------------------------------------------------------------
    // validateExpansionDirectives / validateTemplateOnlyDirectives
    // -----------------------------------------------------------------------


    private static Map<String, Object> expansion(String directive, Object value) throws IOException
    {
        Map<String, Object> members = check("not empty(&VAR&)");
        members.put("Expansion",
                JSON.readValue(
                        "[{\"token\":\"&VAR&\",\"over\":\"shared_variables\",\"with\":\"ADSL\"}]",
                        Object.class));
        members.put(directive, value);
        return members;
    }


    /**
     * An {@code Expansion} rule carrying a wildcard-mechanism directive meets the ONE combination
     * refusal; the template-only gate stands down for it (an Expansion rule is a template).
     */
    @Test
    void anExpansionRuleMeetsOnlyTheCombinationRefusal() throws IOException
    {
        assertEquals("Expansion cannot be combined with the wildcard-mechanism directives"
                + " [skipIfLibraryDefined] — they steer the other expansion and are not applied to"
                + " a declared-token expansion",
                load(expansion("skipIfLibraryDefined", true)).getLoadError());
        String wildcards = load(expansion("wildcards", Map.of("y", Map.of("min", 2))))
                .getLoadError();
        assertNotNull(wildcards);
        // the full joined error, member by member (review LOW-4 of CJ-2 W3): the wildcard group the
        // Check never names, then the combination refusal
        assertEquals(List.of(
                "wildcards group 'y' not present in any Check leaf wildcard (available: [])",
                "Expansion cannot be combined with the wildcard-mechanism directives [wildcards] —"
                        + " they steer the other expansion and are not applied to a declared-token"
                        + " expansion"),
                List.of(wildcards.split("; ")));
    }

    // -----------------------------------------------------------------------
    // genericPresenceCall: the retired operator wherever it stands
    // -----------------------------------------------------------------------

    private static final String GENERIC = "exists(AESEV)";

    static Stream<ExprNesting.Placed> genericPresencePlacements()
    {
        List<ExprNesting.Placed> placed = new ArrayList<>(
                ExprNesting.condition(GENERIC, NEUTRAL_CHECK));
        placed.add(new ExprNesting.Placed("operand-left", "(" + GENERIC + ") == true"));
        placed.add(new ExprNesting.Placed("operand-right", "true == (" + GENERIC + ")"));
        // parse-only carriers: the walker is called on the parsed expression
        placed.addAll(ExprNesting.call(GENERIC, "true"));
        placed.add(new ExprNesting.Placed("call-kwarg-last",
                "record_count(domain=AE, filter=(" + GENERIC + ")) > 0"));
        return placed.stream();
    }


    /** The retired generic presence call is found at every argument and operand position. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("genericPresencePlacements")
    void theRetiredGenericPresenceCallIsFoundWhereverItStands(ExprNesting.Placed placed)
    {
        assertEquals("exists",
                RulePackageLoader.genericPresenceCall(CheckExpressionParser.parse(placed.text())),
                placed.position());
    }


    /** The control: an expression without the retired call has none to report. */
    @Test
    void anExpressionWithoutTheRetiredCallHasNone()
    {
        assertNull(RulePackageLoader.genericPresenceCall(CheckExpressionParser
                .parse("coalesce(AETERM, var_exists(AESEV)) == true and not ds_exists(AE)")));
    }
}
