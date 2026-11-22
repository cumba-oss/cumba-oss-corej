package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.ProviderSkipCause;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.EvalOutcome;
import org.junit.jupiter.api.Test;

/**
 * The run facts {@link ScenarioRunner#evaluate} hands the engine and folds back: the Define-XML
 * presence a scenario's define slot means, and the provider skip cause of a wildcard set none of
 * whose expansions executed.
 */
class ScenarioRunnerRunFactsTest
{

    private static Rule load(String aPackage, String aId) throws Exception
    {
        Rule rule = RulePackageLoader.loadFromString(aPackage).getRules().get(aId);
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private static EvalOutcome evaluate(Rule aRule, String aDomain, String aDataset,
            MetadataProvider aDefine, List<RuleExecutionResult> aOut)
    {
        RuleTestScenario s = RuleTestCdt.parse("#!RuleTest\n#test CDISC-XX0004 expect=violation"
                + " domain=" + aDomain + "\n" + aDataset, "s.cdt", null);
        return ScenarioRunner.evaluate(aRule, s.primaryTable(), s.resolver(), aDomain, null,
                aDefine, null, null, null, Set.of(), null, aOut);
    }


    /**
     * A scenario with a define slot is a run a Define-XML was supplied to ({@code PARSED}); without
     * one it is {@code ABSENT} — what {@code define_available()} reads.
     */
    @Test
    void aDefineSlotIsASuppliedDefine() throws Exception
    {
        Rule rule = load("""
                {"rules":{"CDISC-XX0004":{"Core":{"Id":"CDISC-XX0004","Status":"Published",
                "Version":"1"},"Executability":"Fully Executable",
                "Scope":{"Domains":{"Include":["AE"]}},
                "Check":{"expression":"define_available()"},
                "Outcome":{"Message":"a define was supplied"}}}}
                """, "CDISC-XX0004");
        String ae = """
                dataset AE
                col USUBJID type=Char
                ---
                01
                ---
                """;
        EvalOutcome supplied = evaluate(rule, "AE", ae, MapBackedLibraryMetadataProvider.empty(),
                new ArrayList<>());
        assertTrue(supplied.executed());
        assertTrue(supplied.violated(), "define_available() is true with a define slot");
        EvalOutcome absent = evaluate(rule, "AE", ae, null, new ArrayList<>());
        assertTrue(absent.executed());
        assertFalse(absent.violated(), "define_available() is false without one");
    }


    /** A rule on {@code aDomain} whose Check is {@code aClassTest}. */
    private static Rule classRule(String aId, String aDomain, String aClassTest) throws Exception
    {
        return load("{\"rules\":{\"" + aId + "\":{\"Core\":{\"Id\":\"" + aId
                + "\",\"Status\":\"Published\",\"Version\":\"1\"},"
                + "\"Executability\":\"Fully Executable\","
                + "\"Scope\":{\"Domains\":{\"Include\":[\"" + aDomain + "\"]}},"
                + "\"Check\":{\"expression\":\"" + aClassTest.replace("\"", "\\\"") + "\"},"
                + "\"Outcome\":{\"Message\":\"m\"}}}}", aId);
    }


    private static boolean fires(Rule aRule, String aDomain, String aDataset,
            MetadataProvider aLibrary)
    {
        RuleTestScenario s = RuleTestCdt.parse("#!RuleTest\n#test " + aRule.effectiveId()
                + " expect=violation domain=" + aDomain + "\n" + aDataset, "s.cdt", null);
        EvalOutcome o = ScenarioRunner.evaluate(aRule, s.primaryTable(), s.resolver(), aDomain,
                aLibrary, null, null, null, null, Set.of(), null, new ArrayList<>());
        assertTrue(o.executed(),
                aRule.effectiveId() + " did not execute: " + o.notExecutedReason());
        return o.violated();
    }


    /**
     * EG-CG-W5S-1 and review MED-1 (a): the harness hands the engine production's class — the
     * scenario's declared {@code class=} when it writes one, else the ladder production runs
     * ({@code ScopeClassLadder} over the library slot, the curated map and the sniffer without one)
     * — so {@code ds_class("DATA")} reads in a scenario what it reads in a study, upper-cased; a
     * dataset nothing places reads a missing class.
     */
    @Test
    void theHarnessClassIsProductionsClass() throws Exception
    {
        Rule aeEvents = classRule("CDISC-XX0006", "AE", "ds_class() == \"EVENTS\"");
        Rule aeMissing = classRule("CDISC-XX0007", "AE", "empty(ds_class())");
        String declared = """
                dataset AE class=Events
                col USUBJID type=Char
                ---
                01
                ---
                """;
        String undeclared = """
                dataset AE
                col USUBJID type=Char
                col DOMAIN type=Char
                col AETERM type=Char
                ---
                01 | AE | HEADACHE
                ---
                """;
        assertTrue(fires(aeEvents, "AE", declared, null), "class=Events reads EVENTS at DATA");
        assertFalse(fires(aeMissing, "AE", declared, null), "a declared class is not missing");
        assertTrue(fires(aeEvents, "AE", undeclared, null),
                "no class=, no library: the curated map places AE in EVENTS, as in production");
        assertFalse(fires(aeMissing, "AE", undeclared, null),
                "the curated map's AE is not missing");
        assertTrue(
                fires(aeEvents, "AE", undeclared,
                        MapBackedLibraryMetadataProvider.builder().standard("sdtmig").version("3-4")
                                .build()),
                "a library slot that declares no class: the curated map still answers EVENTS");

        Rule adsl = classRule("CDISC-XX0008", "ADSL",
                "ds_class() == \"SUBJECT LEVEL ANALYSIS DATASET\"");
        String adslData = """
                dataset ADSL
                col USUBJID type=Char
                col TRT01P type=Char
                ---
                01 | A
                ---
                """;
        assertTrue(
                fires(adsl, "ADSL", adslData,
                        MapBackedLibraryMetadataProvider.builder().standard("adamig").version("1-3")
                                .datasetMetadata("ADSL",
                                        Map.of("className", "Subject Level Analysis Dataset"))
                                .build()),
                "an ADaM library slot classes ADSL through the provider tier, upper-cased");

        Rule zzMissing = classRule("CDISC-XX0009", "ZZ", "empty(ds_class())");
        assertTrue(fires(zzMissing, "ZZ", """
                dataset ZZ
                col USUBJID type=Char
                col ZZVAL type=Char
                ---
                01 | X
                ---
                """, null), "no class=, no tier places ZZ (no DOMAIN column): missing");
    }


    /**
     * A wildcard set whose every expansion SKIPPED for want of the Library carries the first
     * expansion's provider skip cause, as a single-rule run carries its own.
     */
    @Test
    void aSetThatNeverExecutesCarriesItsFirstProviderSkipCause() throws Exception
    {
        Rule rule = load("""
                {"rules":{"CDISC-XX0005":{"Core":{"Id":"CDISC-XX0005","Status":"Published",
                "Version":"1"},"Executability":"Fully Executable","Sensitivity":"Record",
                "Scope":{"Domains":{"Include":["ADSL"]}},
                "wildcards":{"xx":{"min":1,"max":9}},
                "Bindings":[{"name":"$req","expression":"required_variables()"}],
                "Check":{"expression":"TRTxxP in $req"},
                "Outcome":{"Message":"m"}}}}
                """, "CDISC-XX0005");
        List<RuleExecutionResult> results = new ArrayList<>();
        EvalOutcome o = evaluate(rule, "ADSL", """
                dataset ADSL
                col USUBJID type=Char
                col TRT01P type=Char
                col TRT02P type=Char
                ---
                01 | A | B
                ---
                """, null, results);
        assertEquals(2, results.size(), "one engine run per expansion");
        assertTrue(results.stream().allMatch(RuleExecutionResult::isSkipped), results.toString());
        assertEquals(ProviderSkipCause.STORE_UNSERVABLE, results.get(0).getProviderSkipCause());
        assertFalse(o.executed());
        assertFalse(o.errored());
        assertEquals(ProviderSkipCause.STORE_UNSERVABLE, o.providerSkipCause());
        assertEquals(results.get(0).getStatus() + ": " + results.get(0).getStatusMessage(),
                o.notExecutedReason());
    }

}
