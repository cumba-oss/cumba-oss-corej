package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import org.junit.jupiter.api.Test;

/**
 * Review RB4 L3: the guard that ties a function's {@code case_sensitive} parameter to
 * {@link ListOperandLevel#PER_CALL_PARAMETERS} — the roster the loader reads to refuse a per-row
 * flag ("read once per call"). A function that declares the parameter but is missing from the
 * roster would take a per-row flag and read its row 0 silently; a roster entry with no declaring
 * function is a stale name. Each listed function's per-row flag is refused at load.
 */
class CaseSensitiveFlagRosterTest
{

    /** One call per rostered function, {@code ‹flag›} at its {@code case_sensitive}. */
    private static final Map<String, String> CALLS = new LinkedHashMap<>();

    static
    {
        CALLS.put("contains", "contains(AETERM, \"a\", case_sensitive=‹flag›)");
        CALLS.put("starts_with", "starts_with(AETERM, \"a\", case_sensitive=‹flag›)");
        CALLS.put("ends_with", "ends_with(AETERM, \"a\", case_sensitive=‹flag›)");
        CALLS.put("contains_any", "contains_any(AETERM, [\"a\"], case_sensitive=‹flag›)");
        CALLS.put("contains_all", "contains_all(AETERM, [\"A\"], case_sensitive=‹flag›)");
        CALLS.put("dictionary_has_decode", "dictionary_has_decode(AETERM, case_sensitive=‹flag›,"
                + " external_dictionary_type=\"whodrug\") == false");
        CALLS.put("valid_external_dictionary_value",
                "valid_external_dictionary_value(AEDECOD,"
                        + " case_sensitive=‹flag›, dictionary_term_type=\"PT\","
                        + " external_dictionary_type=\"meddra\") == false");
        CALLS.put("valid_external_dictionary_code",
                "valid_external_dictionary_code(AEDECOD,"
                        + " case_sensitive=‹flag›, dictionary_term_type=\"PT\","
                        + " external_dictionary_type=\"meddra\") == false");
        CALLS.put("valid_external_dictionary_code_term_pair",
                "valid_external_dictionary_code_term_pair(AEDECOD, AETERM, case_sensitive=‹flag›,"
                        + " external_dictionary_type=\"unii\") == false");
        CALLS.put("valid_external_dictionary_hierarchy",
                "valid_external_dictionary_hierarchy(AEHLT, AESOC, case_sensitive=‹flag›,"
                        + " external_dictionary_type=\"meddra\") == false");
    }

    private static Set<String> rostered()
    {
        Set<String> out = new TreeSet<>();
        ListOperandLevel.PER_CALL_PARAMETERS.forEach((function, parameters) ->
        {
            if (parameters.contains(CaseFold.CASE_SENSITIVE_PARAMETER))
            {
                out.add(function);
            }
        });
        return out;
    }


    @Test
    void everyDeclaringFunctionIsRosteredAndEveryRosteredOneIsExercised()
    {
        Set<String> declaring = new TreeSet<>();
        for (FunctionDescriptor d : FunctionRegistry.all())
        {
            for (Parameter p : d.parameters())
            {
                if (CaseFold.CASE_SENSITIVE_PARAMETER.equals(p.name()))
                {
                    declaring.add(d.name());
                }
            }
        }
        Set<String> rostered = rostered();
        assertTrue(rostered.containsAll(declaring), () -> "declares case_sensitive but is not in"
                + " PER_CALL_PARAMETERS: " + minus(declaring, rostered));
        assertEquals(rostered, new TreeSet<>(CALLS.keySet()),
                "every rostered function has its per-row refusal below");
    }


    @Test
    void aPerRowFlagIsRefusedAtLoadForEveryRosteredFunction() throws Exception
    {
        for (Map.Entry<String, String> call : CALLS.entrySet())
        {
            String check = call.getValue().replace("‹flag›", "(AESEQ == 1)");
            String json = "{\"rules\":{\"R\":{\"Core\":{\"Id\":\"R\"},\"Sensitivity\":\"Record\","
                    + "\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}},\"Check\":{\"expression\":\""
                    + check.replace("\"", "\\\"") + "\"},\"Outcome\":{\"Message\":\"m\"}}}}";
            Rule rule = RulePackageLoader.loadFromString(json).getRules().get("R");
            assertNotNull(rule);
            String error = String.valueOf(rule.getLoadError());
            assertTrue(error.contains("case_sensitive") && error.contains("once per call"),
                    () -> call.getKey() + ": " + error);
        }
    }


    private static Set<String> minus(Set<String> a, Set<String> b)
    {
        Set<String> out = new TreeSet<>(a);
        out.removeAll(b);
        return out;
    }
}
