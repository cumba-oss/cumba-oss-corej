package net.cumba.corej.core.expr.convert;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.model.CheckCondition;
import net.cumba.corej.core.model.CheckConditionAll;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.LevelCheck;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.report.Severity;
import net.cumba.datatable.testkit.LoggerCapture;
import org.junit.jupiter.api.Test;

/**
 * The defensive arm of the expression-notation serializer: a binding whose expression the printer
 * cannot render keeps the rule — its serialized authored {@code Bindings} stand — and the failure
 * is never silent, it is a WARNING naming the failure.
 */
class RulePackageExpressionJsonTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static Rule load() throws Exception
    {
        Map<String, Object> rule = Map.of("Core", Map.of("Id", "T-JSON"), "Check",
                Map.of("expression", "$u == \"A\""), "Bindings",
                List.of(Map.of("name", "$u", "expression", "upper(AETERM)")), "Outcome",
                Map.of("Message", "m"));
        Rule loaded = RulePackageLoader
                .loadFromString(MAPPER.writeValueAsString(Map.of("rules", Map.of("x", rule))))
                .getRules().get("x");
        assertNull(loaded.getLoadError(), loaded.getLoadError());
        return loaded;
    }


    @Test
    void aBindingThePrinterCannotRenderKeepsTheAuthoredEntriesAndWarns() throws Exception
    {
        Rule rule = load();
        // a NUMBER literal carrying a String: the printer's cast fails, a RuntimeException the
        // serializer must survive
        rule.setCompiledBindings(List.of(new CompiledBinding("$u",
                new Expr.Lit(Expr.LitKind.NUMBER, "not a number"), List.of(), null)));
        String json;
        List<LogRecord> records;
        try (LoggerCapture log = LoggerCapture.attach(RulePackageExpressionJson.class.getName()))
        {
            json = RulePackageExpressionJson.toExpressionJson(rule);
            records = log.records();
        }
        assertEquals(1, records.size(), records::toString);
        LogRecord warning = records.getFirst();
        assertEquals(Level.WARNING, warning.getLevel());
        assertTrue(warning.getMessage().startsWith("Expression rendering of ''Bindings'' failed"),
                warning.getMessage());
        assertEquals(1, warning.getParameters().length);
        assertTrue(
                String.valueOf(warning.getParameters()[0])
                        .startsWith(ClassCastException.class.getName()),
                () -> warning.getParameters()[0] + " names the failure");
        JsonNode bindings = MAPPER.readTree(json).path("Bindings");
        assertEquals(1, bindings.size(), bindings.toString());
        assertEquals("$u", bindings.get(0).path("name").asText(), bindings.toString());
        assertEquals("upper(AETERM)", bindings.get(0).path("expression").asText(),
                bindings.toString());
    }


    private static JsonNode check(Rule rule) throws Exception
    {
        return MAPPER.readTree(RulePackageExpressionJson.toExpressionJson(rule)).path("Check");
    }


    private static CheckCondition expression(String source)
    {
        return new CheckConditionExpression(CheckExpressionParser.parse(source), source);
    }


    /**
     * The {@code Check} subtree in expression notation (Pack CJ-2 W5, the RETVAL rows of
     * {@code raiseSubtree}): an expression node is kept as written, a composite is raised to one
     * expression, and the empty-composite placeholder and a composite the raise cannot bind stay
     * old-style, byte-faithful.
     */
    @Test
    void theCheckIsRenderedAsItsExpressionOrKeptOldStyle() throws Exception
    {
        Rule rule = load();
        assertEquals(MAPPER.readTree("{\"expression\":\"$u == \\\"A\\\"\"}"), check(rule));
        rule.setCheck(new CheckConditionAll(
                List.of(expression("AESEV == \"A\""), expression("AETERM == \"B\""))));
        assertEquals(
                MAPPER.readTree("{\"expression\":\"AESEV == \\\"A\\\" and AETERM == \\\"B\\\"\"}"),
                check(rule));
        rule.setCheck(new CheckConditionAll(List.of()));
        assertEquals(MAPPER.readTree("{\"all\":[]}"), check(rule),
                "the empty placeholder no longer binds (D121): kept old-style");
        // a hand-built expression whose source text does not parse: the raise cannot bind it
        rule.setCheck(new CheckConditionAll(List.of(new CheckConditionExpression(
                CheckExpressionParser.parse("AESEV == \"A\""), "AESEV =="))));
        assertEquals(MAPPER.readTree("{\"all\":[{\"expression\":\"AESEV ==\"}]}"), check(rule),
                "no full expression surface: kept old-style");
    }


    /**
     * A level-keyed {@code Check} is rendered per level, each level's own {@code Message} kept
     * beside its expression (Pack CJ-2 W5, the level-map arm of {@code raiseSubtree}).
     */
    @Test
    void aLevelMapIsRenderedPerLevelWithItsMessage() throws Exception
    {
        Map<String, Object> body = Map.of("Core", Map.of("Id", "T-LEVELS"), "Sensitivity", "Record",
                "Check",
                Map.of("ERROR", Map.of("expression", "empty(AEBDSYCD)", "Message", "level message"),
                        "WARNING", Map.of("expression", "empty(AEBODSYS)")),
                "Outcome", Map.of("Message", "m"));
        Rule rule = RulePackageLoader
                .loadFromString(MAPPER.writeValueAsString(Map.of("rules", Map.of("x", body))))
                .getRules().get("x");
        assertNull(rule.getLoadError(), rule.getLoadError());
        assertEquals(MAPPER.readTree("{\"ERROR\":{\"expression\":\"empty(AEBDSYCD)\","
                + "\"Message\":\"level message\"},"
                + "\"WARNING\":{\"expression\":\"empty(AEBODSYS)\"}}"), check(rule));
        // a level holding a composite is raised with its Message stripped first and re-attached:
        // raised whole, the Message would be a stray key and the level would stay old-style
        java.util.LinkedHashMap<Severity, LevelCheck> levels = new java.util.LinkedHashMap<>();
        levels.put(Severity.ERROR,
                new LevelCheck(new CheckConditionAll(
                        List.of(expression("empty(AEBDSYCD)"), expression("empty(AEBODSYS)"))),
                        "level message"));
        levels.put(Severity.WARNING, new LevelCheck(
                new CheckConditionAll(List.of(expression("empty(AETERM)"), expression("A == 1"))),
                null));
        rule.setCheckLevels(levels);
        assertEquals(
                MAPPER.readTree(
                        "{\"ERROR\":{\"expression\":\"empty(AEBDSYCD) and empty(AEBODSYS)\","
                                + "\"Message\":\"level message\"},"
                                + "\"WARNING\":{\"expression\":\"empty(AETERM) and A == 1\"}}"),
                check(rule));
    }


    @Test
    void aRenderableRuleLogsNothing() throws Exception
    {
        Rule rule = load();
        String json;
        try (LoggerCapture log = LoggerCapture.attach(RulePackageExpressionJson.class.getName()))
        {
            json = RulePackageExpressionJson.toExpressionJson(rule);
            assertEquals(List.of(), log.records());
        }
        assertEquals("upper(AETERM)",
                MAPPER.readTree(json).path("Bindings").get(0).path("expression").asText());
    }
}
