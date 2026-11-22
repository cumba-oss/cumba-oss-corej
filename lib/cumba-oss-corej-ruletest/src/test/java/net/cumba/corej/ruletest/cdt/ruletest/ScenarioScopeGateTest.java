package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.corej.core.model.ClassScope;
import net.cumba.corej.core.model.DataStructureScope;
import net.cumba.corej.core.model.DatasetScope;
import net.cumba.corej.core.model.DomainScope;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.Scope;
import net.cumba.corej.core.model.SubclassScope;
import net.cumba.corej.ruletest.cdt.CdtLoader;
import net.cumba.datatable.view.OverlayDataTable;
import org.junit.jupiter.api.Test;

/**
 * The scenario pre-gate, one scope axis at a time and in production's order (Domains, Datasets,
 * Classes, Data_Structures, Subclasses), with each axis's exact mismatch text, plus the ADaM class
 * gate over a structure set and the two helpers the runner reads (CJ-2 ruletest).
 */
class ScenarioScopeGateTest
{

    private static final String BDS = "BASIC DATA STRUCTURE";

    private static final String OCCDS = "OCCURRENCE DATA STRUCTURE";

    private static final String MD_BDS = "MEDICAL DEVICE BASIC DATA STRUCTURE";

    private static Rule rule(Scope aScope)
    {
        Rule rule = new Rule();
        rule.setScope(aScope);
        return rule;
    }


    private static Scope domains(String... aInclude)
    {
        Scope scope = new Scope();
        DomainScope d = new DomainScope();
        d.setInclude(List.of(aInclude));
        scope.setDomains(d);
        return scope;
    }


    private static Scope subclassScope(String... aInclude)
    {
        Scope scope = new Scope();
        SubclassScope sc = new SubclassScope();
        sc.setInclude(List.of(aInclude));
        scope.setSubclasses(sc);
        return scope;
    }


    private static ClassScope classes(List<String> aInclude, List<String> aExclude)
    {
        ClassScope c = new ClassScope();
        c.setInclude(aInclude);
        c.setExclude(aExclude);
        return c;
    }


    /** One row of an SDTM-shaped dataset: USUBJID, DOMAIN = {@code aDomain}, and a topic column. */
    private static OverlayDataTable sdtm(String aDatasetLine, String aDomain, String aTopic)
    {
        return CdtLoader.parse(aDatasetLine + "\ncol USUBJID type=Char\ncol DOMAIN type=Char\ncol "
                + aTopic + " type=Char\n---\n01 | " + aDomain + " | X\n", "ScenarioScopeGateTest");
    }


    private static OverlayDataTable table(String aDatasetLine, String... aColumns)
    {
        StringBuilder cdt = new StringBuilder(aDatasetLine).append('\n');
        for (String column : aColumns)
        {
            cdt.append("col ").append(column).append(" type=Char\n");
        }
        cdt.append("---\n")
                .append(String.join(" | ", java.util.Collections.nCopies(aColumns.length, "x")))
                .append('\n');
        return CdtLoader.parse(cdt.toString(), "ScenarioScopeGateTest");
    }


    @Test
    void eachAxisReportsItsOwnMismatchInProductionOrder()
    {
        OverlayDataTable ae = table("dataset AE class=EVENTS", "USUBJID", "AETERM");
        assertEquals("domain AE not in Scope.Domains.Include [LB]",
                ScenarioScopeGate.describeScopeMismatch(rule(domains("LB")), ae));

        Scope datasets = domains("AE");
        DatasetScope ds = new DatasetScope();
        ds.setInclude(List.of("AE2"));
        datasets.setDatasets(ds);
        assertEquals("dataset AE not in Scope.Datasets.Include [AE2]",
                ScenarioScopeGate.describeScopeMismatch(rule(datasets), ae));

        Scope classScope = domains("AE");
        classScope.setClasses(classes(List.of("FINDINGS"), null));
        assertEquals("class EVENTS not in Scope.Classes.Include [FINDINGS]",
                ScenarioScopeGate.describeScopeMismatch(rule(classScope), ae));

        Scope structures = new Scope();
        DataStructureScope st = new DataStructureScope();
        st.setInclude(List.of(OCCDS));
        structures.setDataStructures(st);
        assertEquals(
                "data structure " + BDS + " not in Scope.Data_Structures.Include [" + OCCDS + "]",
                ScenarioScopeGate.describeScopeMismatch(rule(structures),
                        table("dataset ADLB", "USUBJID", "PARAMCD")));

        Scope subclasses = new Scope();
        SubclassScope sc = new SubclassScope();
        sc.setInclude(List.of("TIME-TO-EVENT"));
        subclasses.setSubclasses(sc);
        assertEquals("no subclass detected but rule has Scope.Subclasses.Include [TIME-TO-EVENT]",
                ScenarioScopeGate.describeScopeMismatch(rule(subclasses),
                        table("dataset ADLB", "USUBJID", "PARAMCD")));
        assertEquals("subclass TIME-TO-EVENT not in Scope.Subclasses.Include [ADVERSE EVENT]",
                ScenarioScopeGate.describeScopeMismatch(rule(subclassScope("ADVERSE EVENT")),
                        table("dataset ADTTE subclass=TTE", "USUBJID", "PARAMCD")));

        assertNull(ScenarioScopeGate.describeScopeMismatch(rule(classScope),
                table("dataset AE class=FINDINGS", "USUBJID")));
    }


    /**
     * EG-SCOPE-01: the pre-gate hands the matcher the scenario's structure set beside its subclass
     * set, so a {@code Scope.Subclasses.Within} rule skips an occurrence dataset of another
     * subclass and judges every other structure, exactly as production does.
     */
    @Test
    void aWithinRuleIsJudgedOnTheScenariosStructureSet()
    {
        Scope scope = new Scope();
        SubclassScope sc = new SubclassScope();
        sc.setInclude(List.of("ADVERSE EVENT"));
        sc.setWithin(List.of(OCCDS));
        scope.setSubclasses(sc);
        Rule within = rule(scope);
        assertEquals(
                "no subclass detected but rule has Scope.Subclasses.Include [ADVERSE EVENT] (data"
                        + " structure " + OCCDS + " is in Scope.Subclasses.Within [" + OCCDS + "])",
                ScenarioScopeGate.describeScopeMismatch(within,
                        table("dataset ADCM", "USUBJID", "CMTRT", "CMDECOD")));
        assertNull(ScenarioScopeGate.describeScopeMismatch(within,
                table("dataset ADAE", "USUBJID", "AETERM", "AEDECOD", "AESEQ")));
        assertNull(ScenarioScopeGate.describeScopeMismatch(within,
                table("dataset ADAE structure=OCCDS subclass=AE", "USUBJID")));
        assertNull(ScenarioScopeGate.describeScopeMismatch(within,
                table("dataset ADLB", "USUBJID", "PARAMCD")));
        assertNull(
                ScenarioScopeGate.describeScopeMismatch(within, table("dataset ADSL", "USUBJID")));
        assertNull(
                ScenarioScopeGate.describeScopeMismatch(within, table("dataset ADXX", "USUBJID")));
    }


    @Test
    void anAdamClassesScopeIsJudgedOnTheDetectedStructureSet()
    {
        Scope scope = new Scope();
        scope.setClasses(classes(List.of(OCCDS), null));
        Rule occdsOnly = rule(scope);
        assertEquals("data structure " + BDS + " not in Scope.Classes.Include [" + OCCDS + "]",
                ScenarioScopeGate.describeAdamClassMismatch(occdsOnly, List.of(BDS)));
        assertEquals(
                "data structure " + MD_BDS + " not in Scope.Classes.Include [" + OCCDS
                        + "] (detected [" + MD_BDS + ", " + BDS + "])",
                ScenarioScopeGate.describeAdamClassMismatch(occdsOnly, List.of(MD_BDS, BDS)));
        assertNull(ScenarioScopeGate.describeAdamClassMismatch(occdsOnly, List.of(OCCDS)));
        // Any member of the set matching is enough: a supertype-scoped rule admits a device BDS.
        scope.setClasses(classes(List.of(BDS), null));
        assertNull(ScenarioScopeGate.describeAdamClassMismatch(rule(scope), List.of(MD_BDS, BDS)));
        // The pre-gate routes a dataset with no class= declaration through this path.
        assertNull(ScenarioScopeGate.describeScopeMismatch(rule(scope),
                table("dataset ADLB", "USUBJID", "PARAMCD")));
        Scope occdsClass = new Scope();
        occdsClass.setClasses(classes(List.of(OCCDS), null));
        assertEquals("data structure " + BDS + " not in Scope.Classes.Include [" + OCCDS + "]",
                ScenarioScopeGate.describeScopeMismatch(rule(occdsClass),
                        table("dataset ADLB", "USUBJID", "PARAMCD")));
    }


    /**
     * The class axis is judged on the class production's ladder gives the dataset
     * ({@link ScenarioDeclaredScopeProvider#datasetClass}), not only on a declared {@code class=}
     * (coordinator ruling after RV-DSCLASS): an AE without {@code class=} is EVENTS (curated map)
     * and a FINDINGS-scoped rule skips it, as production's {@code DatasetRuleResolver} does; a
     * custom XX with an {@code XXTESTCD} topic is FINDINGS (sniffer) and runs it; a declared class
     * still wins; a dataset nothing places keeps the structure-set path (no SDTM verdict).
     */
    @Test
    void theClassAxisIsJudgedOnTheLaddersClass()
    {
        Scope findings = domains("ALL");
        findings.setClasses(classes(List.of("FINDINGS"), null));
        assertEquals("class EVENTS not in Scope.Classes.Include [FINDINGS]",
                ScenarioScopeGate.describeScopeMismatch(rule(findings),
                        sdtm("dataset AE", "AE", "AETERM")),
                "no class=: the ladder places AE in EVENTS, so a FINDINGS rule never runs there");
        assertNull(
                ScenarioScopeGate.describeScopeMismatch(rule(findings),
                        sdtm("dataset XX", "XX", "XXTESTCD")),
                "no class=: the sniffer places XX (XXTESTCD) in FINDINGS");
        assertNull(
                ScenarioScopeGate.describeScopeMismatch(rule(findings),
                        sdtm("dataset AE class=FINDINGS", "AE", "AETERM")),
                "a declared class= wins over the ladder");
        assertNull(
                ScenarioScopeGate.describeScopeMismatch(rule(findings),
                        table("dataset ZZ", "USUBJID", "ZZVAL")),
                "nothing places ZZ: no SDTM class verdict, as before");
    }


    @Test
    void theAdamClassGateStaysOutOfEveryOtherClassesScope()
    {
        List<String> bds = List.of(BDS);
        assertNull(ScenarioScopeGate.describeAdamClassMismatch(new Rule(), bds), "no scope");
        assertNull(ScenarioScopeGate.describeAdamClassMismatch(rule(new Scope()), bds),
                "no Classes");
        Scope scope = new Scope();
        scope.setClasses(classes(null, null));
        assertNull(ScenarioScopeGate.describeAdamClassMismatch(rule(scope), bds), "no Include");
        scope.setClasses(classes(List.of(), null));
        assertNull(ScenarioScopeGate.describeAdamClassMismatch(rule(scope), bds), "empty Include");
        scope.setClasses(classes(List.of(OCCDS), List.of("EVENTS")));
        assertNull(ScenarioScopeGate.describeAdamClassMismatch(rule(scope), bds), "an Exclude");
        scope.setClasses(classes(List.of(OCCDS), List.of()));
        assertEquals("data structure " + BDS + " not in Scope.Classes.Include [" + OCCDS + "]",
                ScenarioScopeGate.describeAdamClassMismatch(rule(scope), bds),
                "an empty Exclude is no Exclude");
        scope.setClasses(classes(List.of("FINDINGS", "EVENTS"), null));
        assertNull(ScenarioScopeGate.describeAdamClassMismatch(rule(scope), bds),
                "an SDTM-only Include is the SDTM class gate's business");
        scope.setClasses(classes(List.of("FINDINGS", OCCDS), null));
        assertEquals(
                "data structure " + BDS + " not in Scope.Classes.Include [FINDINGS, " + OCCDS + "]",
                ScenarioScopeGate.describeAdamClassMismatch(rule(scope), bds),
                "one ADaM token in the Include is enough");
    }


    @Test
    void readsDeclaredAdamTierOnlyForStructureOrSubclassScopes()
    {
        assertFalse(ScenarioScopeGate.readsDeclaredAdamTier(new Rule()));
        assertFalse(ScenarioScopeGate.readsDeclaredAdamTier(rule(domains("AE"))));
        Scope structures = new Scope();
        structures.setDataStructures(new DataStructureScope());
        assertTrue(ScenarioScopeGate.readsDeclaredAdamTier(rule(structures)));
        Scope subclasses = new Scope();
        subclasses.setSubclasses(new SubclassScope());
        assertTrue(ScenarioScopeGate.readsDeclaredAdamTier(rule(subclasses)));
    }


    @Test
    void scopeColumnNamesInTableOrder()
    {
        assertEquals(List.of("USUBJID", "PARAMCD", "AVAL"), ScenarioScopeGate
                .scopeColumnNames(table("dataset ADLB", "USUBJID", "PARAMCD", "AVAL")));
    }
}
