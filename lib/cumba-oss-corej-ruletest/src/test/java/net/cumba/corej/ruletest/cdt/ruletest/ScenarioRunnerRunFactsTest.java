package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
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


    /**
     * EG-CG-W5S-1: the harness hands the engine the dataset class its scope gate judges — the
     * scenario's declared {@code class=} — so {@code ds_class("DATA")} reads it, upper-cased; a
     * scenario declaring none reads a missing class.
     */
    @Test
    void theDeclaredClassIsTheDataLevelClass() throws Exception
    {
        Rule events = load("""
                {"rules":{"CDISC-XX0006":{"Core":{"Id":"CDISC-XX0006","Status":"Published",
                "Version":"1"},"Executability":"Fully Executable",
                "Scope":{"Domains":{"Include":["AE"]}},
                "Check":{"expression":"ds_class() == \\"EVENTS\\""},
                "Outcome":{"Message":"the class is EVENTS"}}}}
                """, "CDISC-XX0006");
        Rule missing = load("""
                {"rules":{"CDISC-XX0007":{"Core":{"Id":"CDISC-XX0007","Status":"Published",
                "Version":"1"},"Executability":"Fully Executable",
                "Scope":{"Domains":{"Include":["AE"]}},
                "Check":{"expression":"empty(ds_class())"},
                "Outcome":{"Message":"no class"}}}}
                """, "CDISC-XX0007");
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
                ---
                01
                ---
                """;
        assertTrue(evaluate(events, "AE", declared, null, new ArrayList<>()).violated(),
                "class=Events reads EVENTS at DATA");
        assertFalse(evaluate(missing, "AE", declared, null, new ArrayList<>()).violated(),
                "a declared class is not missing");
        assertFalse(evaluate(events, "AE", undeclared, null, new ArrayList<>()).violated(),
                "no class= declared: not EVENTS");
        assertTrue(evaluate(missing, "AE", undeclared, null, new ArrayList<>()).violated(),
                "no class= declared: the class is missing");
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
