package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleExecutionStatus;
import net.cumba.corej.core.exec.RuleRunnerCalls;
import net.cumba.corej.core.expr.typed.ExprType;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Owner ruling 2026-11-16 ("Agree to a, the load error."): a binding holding a per-variable map
 * call ({@code FunctionDescriptor.perVariableMap}) that also reads the current variable is a load
 * error — a map is one value for the dataset, projected per variable; a cursor read inside its call
 * would make it a different map for every variable, which the ruling refuses.
 *
 * <p>
 * The only shipped map function, {@code cross_dataset_variable_metadata}, cannot carry such a read
 * today: it may only be a binding's whole expression, and both its parameters take static string
 * literals ({@link #theShippedMapFunctionIsGuardedBeforeTheRuleIsReached}). The ruling's own check
 * is therefore exercised with a registered probe map function whose parameter takes any expression
 * — the shape a future map function may have.
 * </p>
 */
class PerVariableMapCursorBindingTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String PROBE = "__per_variable_map_probe__";

    private static final String MESSAGE = "binding `$v`: a per-variable map call and a read of the"
            + " current variable cannot share one binding — split them into two bindings";

    /** Every evaluation of the probe map function. */
    private final AtomicInteger builds = new AtomicInteger();

    @BeforeEach
    void registerProbe()
    {
        FunctionRegistry.register(new FunctionDescriptor(PROBE,
                List.of(Parameter.required("x", ExprType.Unknown.UNKNOWN)), FunctionKind.VALUE,
                (_, _) ->
                {
                    builds.incrementAndGet();
                    return ConstVector.of("m");
                }, null, true, false, true));
    }


    @AfterEach
    void unregisterProbe()
    {
        FunctionRegistry.unregister(PROBE);
    }


    private static Rule rule(String... bindings) throws Exception
    {
        return ruleWithCheck("not empty($v)", bindings);
    }


    private static Rule ruleWithCheck(String check, String... bindings) throws Exception
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "PVM-TEST"));
        List<Map<String, String>> declared = new ArrayList<>();
        List<String> excluded = new ArrayList<>();
        for (int i = 0; i < bindings.length; i += 2)
        {
            declared.add(Map.of("name", bindings[i], "expression", bindings[i + 1]));
            if (bindings[i + 1].startsWith(PROBE))
            {
                // the probe declares no result type, so its bindings are not reported
                excluded.add("!" + bindings[i]);
            }
        }
        rule.put("Bindings", declared);
        rule.put("Check", Map.of("expression", check));
        rule.put("Outcome", Map.of("Message", "m", "Output_Variables", excluded));
        String json = MAPPER.writeValueAsString(Map.of("rules", Map.of("x", rule)));
        return Objects.requireNonNull(RulePackageLoader.loadFromString(json).getRules().get("x"));
    }


    private static void assertRefused(Rule rule)
    {
        assertNotNull(rule.getLoadError());
        assertTrue(rule.getLoadError().contains(MESSAGE), rule.getLoadError());
    }


    @Test
    void aMapCallReadingTheCursorIsALoadError() throws Exception
    {
        assertRefused(rule("$v", PROBE + "(varname())"));
        assertRefused(rule("$v", PROBE + "(concat(\"AD\", varname()))"));
        assertRefused(rule("$v", PROBE + "(value())"));
        // the cursor read passed by keyword (a map function's cursor-capable parameter, as the
        // shipped one's domain=, is a keyword)
        assertRefused(rule("$v", PROBE + "(x=varname())"));
        // through an earlier binding that reads the cursor (its derived domain carries it)
        assertRefused(rule("$n", "varname()", "$v", PROBE + "($n)"));
    }


    @Test
    void aMapCallWithoutACursorReadAndACursorBindingWithoutAMapCallLoad() throws Exception
    {
        Rule map = rule("$v", PROBE + "(\"label\")");
        assertNull(map.getLoadError(), map.getLoadError());
        Rule cursor = rule("$v", "varname()");
        assertNull(cursor.getLoadError(), cursor.getLoadError());
        // the map and the cursor read in two bindings — the split the message asks for
        Rule split = rule("$m", PROBE + "(\"label\")", "$v", "concat($m, varname())");
        assertNull(split.getLoadError(), split.getLoadError());
    }


    @Test
    void theShippedMapFunctionIsGuardedBeforeTheRuleIsReached() throws Exception
    {
        Rule ad0002 = rule("$v", "cross_dataset_variable_metadata(\"label\", domain=\"*\")");
        assertNull(ad0002.getLoadError(), "CDISC-AD0002's shape loads: " + ad0002.getLoadError());
        Rule literal = rule("$v", "cross_dataset_variable_metadata(\"label\", domain=varname())");
        assertNotNull(literal.getLoadError());
        assertTrue(literal.getLoadError().contains("takes a static string literal"),
                literal.getLoadError());
        Rule inline = rule("$v",
                "cross_dataset_variable_metadata(\"label\", domain=\"*\") == varname()");
        assertNotNull(inline.getLoadError());
        assertTrue(inline.getLoadError().contains("is read only through a binding"),
                inline.getLoadError());
    }


    /**
     * A map binding is built once per dataset and projected per variable, not rebuilt for each
     * variable: RuleRunner hands every VAR-only binding over against the column's cursor, and the
     * map call — whose arguments cannot read the cursor (the ruling above) — is memoised per
     * dataset ({@code ExprCompiler.aggregatePlan}).
     */
    @Test
    void aMapBindingIsBuiltOncePerDatasetNotOncePerVariable() throws Exception
    {
        assertEquals(builds(2), builds(8), "as many builds for 8 variables as for 2");
    }


    private int builds(int columns) throws Exception
    {
        Rule rule = ruleWithCheck("not empty($v) and varname() != \"\"", "$v",
                PROBE + "(\"label\")");
        assertNull(rule.getLoadError(), rule.getLoadError());
        MockTable table = MockTable.of().name("ADLBC");
        for (int i = 0; i < columns; i++)
        {
            table.col("V" + i, "x");
        }
        builds.set(0);
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, table.build());
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(columns, result.getViolations().size(), "one finding per variable");
        assertTrue(builds.get() > 0, "premise: the map is built");
        return builds.get();
    }
}
