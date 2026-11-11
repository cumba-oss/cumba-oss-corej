package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import net.cumba.corej.core.model.Rule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Which family package a scenario's rule is read from: the scenario's declared standard, the
 * default preference, the package files on disk (CJ-2 ruletest; {@code packageKey}'s fallback order
 * is pinned in {@code ReportedAbsentCoverageTest}).
 */
class ScenarioRuleSelectorTest
{

    private static final String AE = """
            dataset AE
            col USUBJID type=Char
            ---
            01
            ---
            """;

    private static RuleTestScenario scenario(String aDirectives)
    {
        return RuleTestCdt.parse(
                "#!RuleTest\n#test CDISC-XX0001 expect=noViolation domain=AE\n" + aDirectives + AE,
                "s.cdt", null);
    }


    private static Rule rule(String aId)
    {
        Rule rule = new Rule();
        rule.setId(aId);
        return rule;
    }


    @Test
    void theDeclaredStandardIsReadFromEitherLibraryForm()
    {
        assertEquals("sdtmig-3-4", ScenarioRuleSelector
                .declaredStandardVersion(scenario("#library-ref standard=sdtmig version=3-4\n")));
        assertEquals("sendig-3-1-1", ScenarioRuleSelector
                .declaredStandardVersion(scenario("#library standard=sendig version=3-1-1\n")));
        assertNull(
                ScenarioRuleSelector.declaredStandardVersion(
                        scenario("#library required-variables AE USUBJID\n")),
                "an inline library naming no standard declares none");
        assertNull(ScenarioRuleSelector.declaredStandardVersion(scenario("")));
    }


    /**
     * {@code PLAN-engine-tig-standard-runs} X-25 / CL-H1 (PN-C11): a TIG ref names its leg
     * package's stem {@code tig-<leg>-<v>} — the file {@code rules-<family>-tig-<leg>-1-0} — so the
     * corpus membership check finds the package; {@code tig-1-0} names none since the per-leg
     * split.
     */
    @Test
    void aTigRefDeclaresItsLegPackagesStem()
    {
        assertEquals("tig-sdtm-1-0", ScenarioRuleSelector.declaredStandardVersion(
                scenario("#library-ref standard=tig version=1-0 substandard=SDTM\n")));
        assertEquals("tig-adam-1-0", ScenarioRuleSelector.declaredStandardVersion(
                scenario("#library-ref standard=tig version=1-0 substandard=adam\n")));
    }


    @Test
    void resolveInPicksTheRuleFromThePreferredHoldingPackage()
    {
        Rule sdtm = rule("sdtm");
        Rule send = rule("send");
        Map<String, Map<String, Rule>> packages = new TreeMap<>();
        packages.put("sendig-3-1-1", Map.of("CDISC-XX0001", send));
        packages.put("sdtmig-3-4", Map.of("CDISC-XX0001", sdtm));
        packages.put("adamig-1-3", Map.of("CDISC-XX0002", rule("other")));
        Map<String, Rule> unloaded = null;
        packages.put("aaa-0", unloaded);

        assertSame(sdtm, ScenarioRuleSelector.resolveIn(packages, scenario("")),
                "adamig-1-3 does not hold the rule, so sdtmig-3-4 is the first preferred holder");
        assertSame(send, ScenarioRuleSelector.resolveIn(packages,
                scenario("#library standard=sendig version=3-1-1\n")));
        assertNull(
                ScenarioRuleSelector.resolveIn(packages,
                        scenario("#library standard=adamig version=1-3\n")),
                "the declared package does not hold the rule");
        assertNull(
                ScenarioRuleSelector.resolveIn(packages,
                        scenario("#library standard=adamig version=1-2\n")),
                "the declared package is not loaded");
        assertNull(ScenarioRuleSelector.resolveIn(Map.of("adamig-1-3", Map.of()), scenario("")),
                "no package holds the rule");
    }


    private static void write(Path aFile, String aRules) throws IOException
    {
        Files.writeString(aFile, aRules, StandardCharsets.UTF_8);
    }


    @Test
    void loadPackagesKeysTheFamilysFilesByStandardAndRulesByCoreId(@TempDir Path aDir)
        throws IOException
    {
        write(aDir.resolve("rules-cdisc-sdtmig-3-4.json"),
                """
                        {"rules":{"r1":{"Core":{"Id":"CDISC-XX0001"},"Check":{"expression":"USUBJID == \\"x\\""},
                        "Outcome":{"Message":"m"}},
                        "r3":{"Core":{"Id":"CDISC-XX0003"},"Check":{"expression":"USUBJID == \\"y\\""},
                        "Outcome":{"Message":"m"}}}}
                        """);
        write(aDir.resolve("rules-cdisc-sendig-3-1-1.json"),
                """
                        {"rules":{"r2":{"Core":{"Id":"CDISC-XX0002"},"Check":{"expression":"USUBJID == \\"x\\""},
                        "Outcome":{"Message":"m"}}}}
                        """);
        write(aDir.resolve("rules-fda-sdtmig-3-4.json"), "{\"rules\":{}}");
        write(aDir.resolve("rules-cdisc-notes.txt"), "not a package");

        Map<String, Map<String, Rule>> packages = ScenarioRuleSelector.loadPackages(aDir, "cdisc");
        assertEquals(Set.of("sdtmig-3-4", "sendig-3-1-1"), packages.keySet());
        assertEquals(Set.of("CDISC-XX0001", "CDISC-XX0003"), packages.get("sdtmig-3-4").keySet(),
                "keyed by Core.Id, not by the package's own rule keys");
        assertEquals("CDISC-XX0001",
                packages.get("sdtmig-3-4").get("CDISC-XX0001").getCore().getId());
        assertEquals(Set.of("CDISC-XX0002"), packages.get("sendig-3-1-1").keySet());
    }


    @Test
    void loadPackagesRefusesAFamilyWithoutPackagesOrAPackageWithoutRules(@TempDir Path aDir)
        throws IOException
    {
        IllegalStateException none = assertThrows(IllegalStateException.class,
                () -> ScenarioRuleSelector.loadPackages(aDir, "cdisc"));
        assertEquals("no rule packages found for family cdisc under " + aDir, none.getMessage());

        Path empty = aDir.resolve("rules-cdisc-sdtmig-3-4.json");
        write(empty, "{}");
        IllegalStateException noRules = assertThrows(IllegalStateException.class,
                () -> ScenarioRuleSelector.loadPackages(aDir, "cdisc"));
        assertEquals("package " + empty + " carries no rules map", noRules.getMessage());

        UncheckedIOException missing = assertThrows(UncheckedIOException.class,
                () -> ScenarioRuleSelector.loadPackages(aDir.resolve("absent"), "cdisc"));
        assertEquals("could not load rule packages for family cdisc", missing.getMessage());
    }
}
