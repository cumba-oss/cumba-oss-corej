package net.cumba.corej.core.exec;

import static net.cumba.corej.core.exec.CdashScenarioFixtures.DM_SINGLE;
import static net.cumba.corej.core.exec.CdashScenarioFixtures.DM_THREE;
import static net.cumba.corej.core.exec.CdashScenarioFixtures.EG_INV;
import static net.cumba.corej.core.exec.CdashScenarioFixtures.EG_LOCAL;
import static net.cumba.corej.core.exec.CdashScenarioFixtures.HG;
import static net.cumba.corej.core.exec.CdashScenarioFixtures.LB_CENTRAL;
import static net.cumba.corej.core.exec.CdashScenarioFixtures.LB_LOCAL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.gen.GeneratedRulePackage;
import net.cumba.corej.core.gen.SkippedSourceRule;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RulePackage;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-corej-engine-cdash-scenarios} P1 (C-1 … C-4; DS-Q2 (c), DS-D2 … DS-D4, DS-D10):
 * {@code Scope.Scenarios} loaded through {@link RulePackageLoader} and judged by the production
 * scope gate ({@link DatasetRuleResolver}) over a real CDASH store provider
 * ({@link CdashScenarioFixtures}). Every row asserts the gate's verdict — the rule admitted, or
 * skipped with its reason — never only that nothing threw.
 */
class CdashScenarioScopeTest
{

    @TempDir
    Path temp;

    private MetadataProvider cdash;

    @BeforeEach
    void provider() throws IOException
    {
        cdash = CdashScenarioFixtures.provider(CdashScenarioFixtures.factory(temp));
    }

    // ------------------------------------------------------------------ helpers


    /** A rule {@code T-<id>} scoped to the given scenario entries ({@code [domain, name]}…). */
    private static String ruleJson(String id, String domains, String... entries)
    {
        StringBuilder sc = new StringBuilder();
        for (int i = 0; i < entries.length; i += 2)
        {
            if (!sc.isEmpty())
            {
                sc.append(',');
            }
            sc.append("{\"Domain\":\"").append(entries[i]).append("\",\"Scenario\":\"")
                    .append(entries[i + 1]).append("\"}");
        }
        return """
                "%s":{"Core":{"Id":"T-%s"},"Sensitivity":"Record",
                  "Scope":{"Domains":{"Include":[%s]},"Scenarios":[%s]},
                  "Outcome":{"Message":"m"},
                  "Check":{"expression":"not empty(STUDYID)"}}""".formatted(id, id, domains, sc);
    }


    private static Rule load(String id, String domains, String... entries) throws IOException
    {
        RulePackage pkg = RulePackageLoader
                .loadFromString("{\"rules\":{" + ruleJson(id, domains, entries) + "}}");
        Rule r = pkg.getRules().get(id);
        assertNotNull(r);
        assertNull(r.getLoadError(), "the fixture rule must load clean: " + r.getLoadError());
        return r;
    }


    /** The gate's verdict for one rule on one dataset: {@code null} = admitted, else the reason. */
    private static @Nullable String verdict(MetadataProvider provider, Rule rule, IDataTable table,
            String domain)
    {
        DatasetRuleResolver gen = new DatasetRuleResolver(provider);
        gen.setStaticRules(List.of(rule));
        gen.setDomainName(domain);
        GeneratedRulePackage out = gen.generate(table);
        String id = rule.getCore().getId();
        boolean admitted = out.getRules().stream().anyMatch(r -> id.equals(r.getCore().getId()));
        List<SkippedSourceRule> skipped = out.getSkippedSourceRules().stream()
                .filter(s -> id.equals(s.rule().getCore().getId())).toList();
        assertTrue(admitted != !skipped.isEmpty(),
                "admitted xor skipped: " + admitted + " / " + skipped);
        return admitted ? null : skipped.getFirst().reason();
    }


    private static IDataTable table(String name, Map<String, Object> meta, String... columns)
    {
        MockTable t = MockTable.of().name(name);
        for (String c : columns)
        {
            t.col(c, "x");
        }
        meta.forEach(t::metaValue);
        return t.build();
    }

    // ------------------------------------------------------------------ inference (DS-Q2 (c))


    @Test
    void aHorizontalVsExportCarryingTheDistinguishingSetIsInferredHorizontalGeneric()
        throws IOException
    {
        Rule hg = load("HG", "\"VS\"", "VS", HG);
        // the whole set, its optional VSGRPID and [VSTESTCD]_VSPOS included, each template by one
        // column matching ^[A-Z][A-Z0-9]{0,7}_YYY$
        assertNull(verdict(cdash, hg, table("VS", Map.of(), "STUDYID", "VSGRPID", "SYSBP_VSORRES",
                "DIABP_VSORRES", "SYSBP_VSDAT", "SYSBP_VSPOS"), "VS"));
    }


    @Test
    void aSparseHorizontalExportIsUnknown_andSkipsNamingWhatIsMissing() throws IOException
    {
        Rule hg = load("HG", "\"VS\"", "VS", HG);
        String reason = verdict(cdash, hg,
                table("VS", Map.of(), "STUDYID", "SYSBP_VSORRES", "DIABP_VSORRES"), "VS");
        assertEquals("scenario not inferable: the dataset does not carry every field that tells \""
                + HG + "\" apart (missing [VSGRPID, [VSTESTCD]_VSDAT, [VSTESTCD]_VSPOS]); declare"
                + " it (CLI --cdash-scenario, REST cdashScenarios, data browser \"CDASH Scenarios\","
                + " .cdt cdash_scenario=)", reason);
        // a normalised VS (the domain table's VSORRES) matches no template
        assertNotNull(verdict(cdash, hg,
                table("VS", Map.of(), "STUDYID", "VSTEST", "VSORRES", "VSGRPID", "XVSDAT", "VSPOS"),
                "VS"));
    }


    @Test
    void egCarryingTheFourAssessmentFieldsIsInferredInvestigatorAssessment() throws IOException
    {
        Rule inv = load("INV", "\"EG\"", "EG", EG_INV);
        Rule local = load("LOC", "\"EG\"", "EG", EG_LOCAL);
        IDataTable eg = table("EG", Map.of(), "STUDYID", "EGTESTCD", "egaeno", "EGEVAL", "EGMHNO",
                "INTP_EGORRES");
        assertNull(verdict(cdash, inv, eg, "EG"), "literal fields match ignoring case (CIT 1)");
        assertTrue(verdict(cdash, local, eg, "EG").startsWith("scenario not inferable"),
                "Local Reading is not inferred from the assessment fields");
        // one of the four missing: unknown, never a guess
        assertTrue(verdict(cdash, inv,
                table("EG", Map.of(), "STUDYID", "EGTESTCD", "EGAENO", "EGEVAL", "EGMHNO"), "EG")
                        .contains("missing [INTP_EGORRES]"));
    }


    @Test
    void lbCentralInfersNothing_onlyADeclarationPlacesIt() throws IOException
    {
        Rule central = load("CEN", "\"LB\"", "LB", LB_CENTRAL);
        String reason = verdict(cdash, central,
                table("LB", Map.of(), "STUDYID", "LBREFID", "LBFAST"), "LB");
        assertEquals("no column tells \"Central Processing\" apart from the other LB scenarios of"
                + " CDASHIG 2-3, so only a declared scenario (CLI --cdash-scenario, REST"
                + " cdashScenarios, data browser \"CDASH Scenarios\", .cdt cdash_scenario=) places a"
                + " dataset in it", reason);
        assertNull(verdict(cdash, central, table("LB",
                Map.of(CdashPlacement.DECLARED_SCENARIO_KEY, LB_CENTRAL), "STUDYID", "LBREFID"),
                "LB"), "declared: in scope");
        assertEquals(
                "dataset declared in scenario \"" + LB_LOCAL + "\", not in Scope.Scenarios"
                        + " [LB: \"" + LB_CENTRAL + "\"]",
                verdict(cdash, central, table("LB",
                        Map.of(CdashPlacement.DECLARED_SCENARIO_KEY, LB_LOCAL), "STUDYID"), "LB"));
    }


    @Test
    void aDeclarationWinsOverInference() throws IOException
    {
        Rule local = load("LOC", "\"LB\"", "LB", LB_LOCAL);
        IDataTable carriesLocal = table("LB",
                Map.of(CdashPlacement.DECLARED_SCENARIO_KEY, LB_CENTRAL), "STUDYID", "LBNAM",
                "LBORNRLO");
        assertNotNull(verdict(cdash, local, carriesLocal, "LB"),
                "the declared Central placement wins over the Local columns");
        assertNull(
                verdict(cdash, local, table("LB", Map.of(), "STUDYID", "LBNAM", "LBORNRLO"), "LB"),
                "undeclared, the same columns infer Local");
    }


    @Test
    void aDmCarryingBothBirthDateFormsIsPlacedInBoth() throws IOException
    {
        IDataTable dm = table("DM", Map.of(), "STUDYID", "BRTHDAT", "BRTHYY", "BRTHMO", "BRTHDD");
        CdashPlacement p = CdashPlacement.of(dm, "DM", cdash.cdashScenarioRoster());
        assertEquals(List.of(DM_THREE, DM_SINGLE),
                p.placed().stream().map(CdashScenarioRoster.Scenario::name).toList());
        assertNull(verdict(cdash, load("THR", "\"DM\"", "DM", DM_THREE), dm, "DM"));
        assertNull(verdict(cdash, load("SGL", "\"DM\"", "DM", DM_SINGLE), dm, "DM"));
    }

    // ------------------------------------------------------------------ the roster (DS-D3)


    @Test
    void aScenarioTheVersionLacksSkipsNamingTheVersion() throws IOException
    {
        Rule typo = load("TYP", "\"EG\"", "EG", "Central reading");
        assertEquals(
                "CDASHIG 2-3 has no EG scenario [Central reading] (Scope.Scenarios names a"
                        + " scenario of another CDASHIG version)",
                verdict(cdash, typo, table("EG", Map.of(), "STUDYID"), "EG"),
                "names compare exactly (DS-D4)");
    }


    @Test
    void aRunWithoutACdashIgSkipsEveryScenarioScopedRule() throws IOException
    {
        Rule inv = load("INV", "\"EG\"", "EG", EG_INV);
        IDataTable eg = table("EG", Map.of(), "STUDYID", "EGAENO", "EGEVAL", "EGMHNO",
                "INTP_EGORRES");
        assertEquals(
                "Scope.Scenarios [EG: \"" + EG_INV + "\"] needs a CDASHIG run; this run binds"
                        + " no CDASHIG scenario roster",
                verdict(new StubMetadataProvider(), inv, eg, "EG"));
    }


    @Test
    void aDatasetOfADomainWithoutAnEntryIsOutOfScope() throws IOException
    {
        Rule inv = load("INV", "\"ALL\"", "EG", EG_INV);
        assertEquals("domain VS has no Scope.Scenarios entry [EG: \"" + EG_INV + "\"]",
                verdict(cdash, inv, table("VS", Map.of(), "STUDYID", "VSORRES"), "VS"));
    }


    @Test
    void aRuleWithoutTheAxisIsUntouched() throws IOException
    {
        RulePackage pkg = RulePackageLoader.loadFromString("""
                {"rules":{"P":{"Core":{"Id":"T-P"},"Sensitivity":"Record",
                  "Scope":{"Domains":{"Include":["LB"]}},"Outcome":{"Message":"m"},
                  "Check":{"expression":"not empty(STUDYID)"}}}}""");
        assertNull(verdict(cdash, pkg.getRules().get("P"), table("LB", Map.of(), "STUDYID"), "LB"));
    }


    /**
     * RV-P51T2b L6: a survivor without {@code Scope.Scenarios} that absorbed a former whose own
     * scope carries them — the former's coverage is decided on the scenario axis too, so
     * {@code former_rule_ids} names a VS dataset only where it is placed in the scenario.
     */
    @Test
    void aFormersScenarioScopeIsDecidedWithThePlacement() throws IOException
    {
        RulePackage pkg = RulePackageLoader.loadFromString("""
                {"rules":{"S":{"Core":{"Id":"T-S"},"Sensitivity":"Record",
                  "Scope":{"Domains":{"Include":["VS"]}},"Outcome":{"Message":"m"},
                  "Check":{"expression":"not empty(STUDYID)"}}}}""");
        Rule survivor = pkg.getRules().get("S");
        survivor.setFormerScopes(List.of(new net.cumba.corej.core.model.FormerScope("T-HG",
                "GENERALISED", load("HG", "\"VS\"", "VS", HG))));
        IDataTable placed = table("VS", Map.of(), "STUDYID", "VSGRPID", "SYSBP_VSORRES",
                "DIABP_VSORRES", "SYSBP_VSDAT", "SYSBP_VSPOS");
        IDataTable sparse = table("VS", Map.of(), "STUDYID", "SYSBP_VSORRES", "DIABP_VSORRES");
        assertEquals(Map.of("T-S", List.of("T-HG")), formerCoverage(survivor, placed));
        assertEquals(Map.of(), formerCoverage(survivor, sparse),
                "not placed in the former's scenario: the former covered nothing here");
    }


    private Map<String, List<String>> formerCoverage(Rule aRule, IDataTable aTable)
    {
        DatasetRuleResolver gen = new DatasetRuleResolver(cdash);
        gen.setStaticRules(List.of(aRule));
        gen.setDomainName("VS");
        return gen.generate(aTable).getFormerCoverage();
    }

    // ------------------------------------------------------------------ classifier (DS-D10)


    @Test
    void aScenarioScopedRuleIsNotStudyLevel() throws IOException
    {
        RulePackage pkg = RulePackageLoader.loadFromString("""
                {"rules":{"S":{"Core":{"Id":"T-S"},"Sensitivity":"Record",
                  "Scope":{"Scenarios":[{"Domain":"LB","Scenario":"Local Processing"}]},
                  "Outcome":{"Message":"m"},"Check":{"expression":"not empty(STUDYID)"}},
                "U":{"Core":{"Id":"T-U"},"Sensitivity":"Record","Outcome":{"Message":"m"},
                  "Check":{"expression":"not empty(STUDYID)"}}}}""");
        assertFalse(StudyRuleClassifier.hasUnrestrictedScope(pkg.getRules().get("S")));
        assertTrue(StudyRuleClassifier.hasUnrestrictedScope(pkg.getRules().get("U")),
                "the control: no scope at all is unrestricted");
    }

    // ------------------------------------------------------------------ loader (C-1, C-4)


    private static String loadError(String scenarios) throws IOException
    {
        RulePackage pkg = RulePackageLoader.loadFromString("""
                {"rules":{"X":{"Core":{"Id":"T-X"},"Sensitivity":"Record",
                  "Scope":{"Domains":{"Include":["EG"]},"Scenarios":%s},
                  "Outcome":{"Message":"m"},"Check":{"expression":"not empty(STUDYID)"}}}}"""
                .formatted(scenarios));
        String error = pkg.getRules().get("X").getLoadError();
        assertNotNull(error, "a malformed Scope.Scenarios is a load error: " + scenarios);
        return error;
    }


    @Test
    void aMalformedScenarioListIsALoadError() throws IOException
    {
        assertTrue(loadError("[{\"Domain\":\"EG\",\"Scenario\":\"Local Reading\",\"Senario\":1}]")
                .contains("Senario"), "an unknown key in an entry");
        assertTrue(loadError("[{\"Domain\":\"EG\"}]")
                .contains("Scope.Scenarios[0] needs a non-blank Domain and Scenario"));
        assertTrue(loadError("[]").contains("Scope.Scenarios is empty"));
        assertTrue(loadError("[{\"Domain\":\"eg\",\"Scenario\":\"Local Reading\"}]")
                .contains("is not a domain code"));
        assertTrue(loadError("[{\"Domain\":\"EG\",\"Scenario\":\"Local Reading \"}]")
                .contains("leading or trailing blanks"));
        assertTrue(loadError("[{\"Domain\":\"EG\",\"Scenario\":\"Local Reading\"},"
                + "{\"Domain\":\"EG\",\"Scenario\":\"Local Reading\"}]").contains("repeats EG"));
    }


    @Test
    void aDeclaredExpansionTokenInAScenarioEntryIsGateR6sError() throws IOException
    {
        RulePackage pkg = RulePackageLoader.loadFromString("""
                {"rules":{"E":{"Core":{"Id":"T-E"},"Sensitivity":"Record",
                  "Scope":{"Domains":{"Include":["EG"]},
                    "Scenarios":[{"Domain":"EG","Scenario":"&DOM& Reading"}]},
                  "Expansion":[{"token":"&DOM&","over":"domain_from_variable",
                    "pattern":"&DOM&SEQ","known_domain_only":true}],
                  "Outcome":{"Message":"m"},"Check":{"expression":"not empty(&DOM&SEQ)"}}}}""");
        String error = pkg.getRules().get("E").getLoadError();
        assertNotNull(error);
        assertTrue(error.contains("must not appear in Scope.Scenarios.Scenario entry"), error);
    }
}
