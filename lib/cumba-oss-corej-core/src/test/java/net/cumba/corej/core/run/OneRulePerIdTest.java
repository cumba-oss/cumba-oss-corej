package net.cumba.corej.core.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-bugfix-corej-rule-per-domain-copies} MD-22, RV-P51T2a LOW-1 / LOW-3: two variants of
 * one id that differ in {@code Scope} only collapse into one rule carrying the other as a scope
 * variant — unless the readers that see the rule ONCE per run would treat them differently (the
 * use-case filter, the unrestricted-scope / anchor classification, the scenario axis), or the
 * variants loaded differently (a load error on one only). Each arm is the one difference.
 */
class OneRulePerIdTest
{

    private static final String ID = "COREJ-X-0100";

    @TempDir
    Path tempDir;

    private static String ruleOf(String aSensitivity, String aScope)
    {
        return """
                {"rules": {"r": {"Core": {"Id": "%s"}, "Sensitivity": "%s", "Scope": %s,
                  "Check": {"expression": "%s"},
                  "Outcome": {"Message": "m"}}}}""".formatted(ID, aSensitivity, aScope,
                "Study".equals(aSensitivity) ? "not ds_exists(\\\"TS\\\")" : "not empty(USUBJID)");
    }


    /** The two variants, loaded from two package files, collapsed. */
    private List<Rule> collapse(String aFirst, String aSecond, boolean aErrorOnSecond)
        throws IOException
    {
        List<OneRulePerId.Loaded> loaded = new ArrayList<>();
        int n = 0;
        for (String json : List.of(aFirst, aSecond))
        {
            Path file = Files.writeString(tempDir.resolve("rules-corej-p" + n++ + "-1-0.json"),
                    json);
            Rule rule = Objects.requireNonNull(RulePackageLoader.load(file).getRules()).get("r");
            assertNotNull(rule);
            loaded.add(new OneRulePerId.Loaded(file, "r", rule));
        }
        if (aErrorOnSecond)
        {
            loaded.get(1).rule().setLoadError("a library read this package's standard lacks");
        }
        return OneRulePerId.collapse(loaded);
    }


    private List<Rule> collapse(String aFirstScope, String aSecondScope) throws IOException
    {
        return collapse(ruleOf("Record", aFirstScope), ruleOf("Record", aSecondScope), false);
    }


    @Test
    void variantsDifferingInScopeOnlyRunOnceOverTheUnion() throws IOException
    {
        List<Rule> rules = collapse("{\"Domains\": {\"Include\": [\"BW\"]}}",
                "{\"Domains\": {\"Include\": [\"CL\"]}}");
        assertEquals(1, rules.size());
        assertEquals(1, rules.getFirst().getScopeVariants().size());
    }


    @Test
    void variantsOfDifferentUseCasesBothRun() throws IOException
    {
        List<Rule> rules = collapse(
                "{\"Domains\": {\"Include\": [\"BW\"]}, \"Use_Case\": \"PROD\"}",
                "{\"Domains\": {\"Include\": [\"CL\"]}}");
        assertEquals(2, rules.size(), "the use-case filter sees the rule once per run");
        assertEquals(List.of(), rules.getFirst().getScopeVariants());
    }


    @Test
    void anUnrestrictedAndARestrictedVariantBothRun() throws IOException
    {
        List<Rule> rules = collapse("{\"Domains\": {\"Include\": [\"ALL\"]}}",
                "{\"Domains\": {\"Include\": [\"CL\"]}}");
        assertEquals(2, rules.size(), "study-level standing is decided once per run");
    }


    @Test
    void anAnchorEligibleVariantNeverCollapsesWithARestrictedOne() throws IOException
    {
        // a Study variant with a restricted scope is a load error: the anchor classification can
        // differ only together with the scope's restriction, and both keep the variants apart
        List<Rule> rules = collapse(ruleOf("Study", "{\"Domains\": {\"Include\": [\"ALL\"]}}"),
                ruleOf("Study", "{\"Domains\": {\"Include\": [\"CL\"]}}"), false);
        assertNull(rules.getFirst().getLoadError());
        assertEquals(2, rules.size());
    }


    @Test
    void aScenarioScopedAndAPlainVariantBothRun() throws IOException
    {
        List<Rule> rules = collapse(
                "{\"Domains\": {\"Include\": [\"VS\"]}, \"Scenarios\": [{\"Domain\": \"VS\","
                        + " \"Scenario\": \"VS - Implementation Options: HorizontalGeneric\"}]}",
                "{\"Domains\": {\"Include\": [\"CL\"]}}");
        assertNull(rules.getFirst().getLoadError(), rules.getFirst().getLoadError());
        assertEquals(2, rules.size(), "the scenario axis is decided with the placement");
    }


    @Test
    void identicalVariantsThatLoadedDifferentlyBothRun() throws IOException
    {
        String json = ruleOf("Record", "{\"Domains\": {\"Include\": [\"BW\"]}}");
        List<Rule> clean = collapse(json, json, false);
        assertEquals(1, clean.size(), "identical and loaded alike: once");
        List<Rule> rules = collapse(json, json, true);
        assertEquals(2, rules.size(), "the clean variant must still run");
        assertSame(null, rules.getFirst().getLoadError());
    }
}
