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
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.Rule;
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
