package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import net.cumba.corej.core.model.Executability;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RulePackage;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * EL1 ({@code PLAN-engine-limits-unowned}, catalog G-22, ruling R1) against the parking pass: a
 * Check-less rule is refused for <b>every</b> {@code Executability} except
 * {@code "Not Executable"}, which parks it before any gate runs. The refusal itself is unit NC's
 * ({@link RulePackageLoader#noCheckError}, owner 2026-10-21, {@code NoCheckIsALoadErrorTest}); this
 * class pins the interplay the catalog filing named — a foreign or editor-authored package must
 * never hold a silently inert rule, and a parked one must never acquire a load error.
 */
class RulePackageLoaderCheckLessTest
{

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String NO_CHECK = "Check: the rule has no Check";

    private static Map<String, Object> checkLess(String id, @Nullable String executability)
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", id));
        if (executability != null)
        {
            rule.put("Executability", executability);
        }
        rule.put("Outcome", Map.of("Message", "m"));
        return rule;
    }


    private static RulePackage load(Map<String, Object> body) throws IOException
    {
        return RulePackageLoader
                .loadFromString(JSON.writeValueAsString(Map.of("rules", Map.of("x", body))));
    }


    @Test
    void everyExecutableDeclarationWithoutACheckIsRefusedNamingTheRule() throws IOException
    {
        for (Executability executability : Arrays.stream(Executability.values())
                .filter(e -> e != Executability.NOT_EXECUTABLE).toList())
        {
            Rule rule = load(checkLess("T-CL", executability.getJsonValue())).getRules().get("x");
            assertNotNull(rule, executability + ": the rule stays as a load-error carrier");
            assertTrue(
                    rule.getLoadErrors().contains("[T-CL] " + NO_CHECK
                            + " — a rule needs a Check (Check: or a Check.<LEVEL> severity level);"
                            + " bindings alone report nothing"),
                    () -> executability + ": " + rule.getLoadErrors());
        }
    }


    @Test
    void aRuleWithNeitherCheckNorExecutabilityIsRefused() throws IOException
    {
        Rule rule = load(checkLess("T-NONE", null)).getRules().get("x");
        assertNotNull(rule);
        assertTrue(
                rule.getLoadErrors().stream().anyMatch(e -> e.startsWith("[T-NONE] " + NO_CHECK)),
                () -> "load errors: " + rule.getLoadErrors());
    }


    @Test
    void aNotExecutableRuleWithoutACheckParksAndIsNeverRefused() throws IOException
    {
        assertNull(load(checkLess("T-PARKED", "Not Executable")).getRules().get("x"),
                "a parked rule is dropped before any gate, so it carries no load error");
    }


    @Test
    void aRuleWithACheckCarriesNoNoCheckError() throws IOException
    {
        Map<String, Object> body = checkLess("T-OK", "Fully Executable");
        body.put("Check", Map.of("expression", "AESEV == \"x\""));
        Rule rule = load(body).getRules().get("x");
        assertNotNull(rule);
        assertFalse(rule.getLoadErrors().stream().anyMatch(e -> e.contains(NO_CHECK)),
                () -> "load errors: " + rule.getLoadErrors());
    }
}
