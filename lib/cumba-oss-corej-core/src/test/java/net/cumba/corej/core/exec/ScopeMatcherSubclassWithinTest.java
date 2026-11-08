package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import net.cumba.cdisc.metadata.store.standards.AdamDataStructureDetector;
import net.cumba.cdisc.metadata.store.standards.AdamSubclassDetector;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.Scope;
import net.cumba.corej.core.model.SubclassScope;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * EG-SCOPE-01 ({@code PLAN-corej-engine-pack-l-gaps} §3.9, EP-Q3 (a)):
 * {@code Scope.Subclasses.Within} — the structure-qualified subclass condition. A PMDA ADaM row
 * naming {@code ADAE} beside other structures ({@code ADSL, BDS, ADAE, ADAMOTHER}) needs "the
 * ADVERSE EVENT subclass, but only on an occurrence dataset": {@code Include} / {@code Exclude}
 * apply to a dataset of a {@code Within} structure exactly as without {@code Within}, and a dataset
 * of any other structure passes the subclass facet.
 *
 * <p>
 * The detections below are the ones the detectors answer (P0.5, measured where this class builds
 * them through {@link AdamSubclassDetector#resolve}): an undeclared {@code ADAE} carries
 * {@code AETERM} / {@code AEDECOD} on an occurrence dataset; {@code ADCM} / {@code ADMH} are
 * occurrence datasets of no subclass; a medical-device occurrence dataset is also an occurrence
 * dataset (the structure set's is-a).
 * </p>
 */
class ScopeMatcherSubclassWithinTest
{

    private static final String AE = AdamSubclassDetector.ADVERSE_EVENT;

    private static final List<String> OCCDS = List.of(AdamDataStructureDetector.OCCDS);

    private static final List<String> MD_OCCDS = AdamDataStructureDetector
            .structureSet(AdamDataStructureDetector.MEDICAL_DEVICE_OCCDS);

    private static final List<String> ADSL = List.of(AdamDataStructureDetector.ADSL);

    private static final List<String> BDS = List.of(AdamDataStructureDetector.BDS);

    private static final List<String> MD_BDS = AdamDataStructureDetector
            .structureSet(AdamDataStructureDetector.MEDICAL_DEVICE_BDS);

    private static final List<String> OTHER = List.of(AdamDataStructureDetector.OTHER);

    private static final List<String> DEVICE_LEVEL = List
            .of(AdamDataStructureDetector.DEVICE_LEVEL_ANALYSIS_DATASET);

    private static Rule rule(@Nullable List<String> include, @Nullable List<String> exclude,
            @Nullable List<String> within)
    {
        Rule rule = new Rule();
        Scope scope = new Scope();
        SubclassScope sc = new SubclassScope();
        sc.setInclude(include);
        sc.setExclude(exclude);
        sc.setWithin(within);
        scope.setSubclasses(sc);
        rule.setScope(scope);
        return rule;
    }


    private static List<String> subclassesOf(String aName, List<String> aStructures,
            String... aColumns)
    {
        return AdamSubclassDetector.resolve(aName, aStructures, List.of(aColumns), List.of(), true);
    }

    /** The PMDA group A–C shape: {@code Include [ADVERSE EVENT], Within [OCCDS]}. */
    private static final Rule AE_WITHIN_OCCDS = rule(List.of(AE), null,
            List.of(AdamDataStructureDetector.OCCDS));

    @Test
    void anOccurrenceDatasetOfAnotherSubclassIsSkipped()
    {
        List<String> adcm = subclassesOf("ADCM", OCCDS, "USUBJID", "CMTRT", "CMDECOD");
        List<String> admh = subclassesOf("ADMH", OCCDS, "USUBJID", "MHTERM", "MHDECOD");
        assertEquals(List.of(), adcm, "measured: ADCM has no subclass");
        assertEquals(List.of(), admh, "measured: ADMH has no subclass");
        assertEquals(
                "no subclass detected but rule has Scope.Subclasses.Include [ADVERSE EVENT]"
                        + " (data structure OCCURRENCE DATA STRUCTURE is in"
                        + " Scope.Subclasses.Within [OCCURRENCE DATA STRUCTURE])",
                ScopeMatcher.describeSubclassMismatch(AE_WITHIN_OCCDS, OCCDS, adcm));
        assertEquals(
                "no subclass detected but rule has Scope.Subclasses.Include [ADVERSE EVENT]"
                        + " (data structure OCCURRENCE DATA STRUCTURE is in"
                        + " Scope.Subclasses.Within [OCCURRENCE DATA STRUCTURE])",
                ScopeMatcher.describeSubclassMismatch(AE_WITHIN_OCCDS, OCCDS, admh));
    }


    @Test
    void anAdverseEventDatasetIsJudgedDeclaredOrNot()
    {
        List<String> undeclared = subclassesOf("ADAE", OCCDS, "USUBJID", "AETERM", "AEDECOD",
                "AESEQ");
        assertEquals(List.of(AE), undeclared, "measured: an undeclared ADAE is ADVERSE EVENT");
        assertNull(ScopeMatcher.describeSubclassMismatch(AE_WITHIN_OCCDS, OCCDS, undeclared));
        // Declared: the def:SubClass wins before the columns are read (here: none carry a signal).
        List<String> declared = AdamSubclassDetector.resolve("ADAE", OCCDS, List.of("USUBJID"),
                List.of(AE), true);
        assertEquals(List.of(AE), declared);
        assertNull(ScopeMatcher.describeSubclassMismatch(AE_WITHIN_OCCDS, OCCDS, declared));
    }


    @Test
    void aMedicalDeviceOccurrenceDatasetIsWithinAnOccdsList()
    {
        List<String> mdAdae = subclassesOf("ADAE", MD_OCCDS, "USUBJID", "SPDEVID", "AETERM",
                "AEDECOD", "AESEQ");
        assertEquals(List.of(AE), mdAdae, "measured: an MD OCCDS ADAE is ADVERSE EVENT");
        assertNull(ScopeMatcher.describeSubclassMismatch(AE_WITHIN_OCCDS, MD_OCCDS, mdAdae));
        // ... and an MD occurrence dataset of no subclass is skipped: the is-a of the structure
        // set puts it within an OCCDS list.
        assertEquals(
                "no subclass detected but rule has Scope.Subclasses.Include [ADVERSE EVENT]"
                        + " (data structure MEDICAL DEVICE OCCURRENCE DATA STRUCTURE (also"
                        + " OCCURRENCE DATA STRUCTURE) is in Scope.Subclasses.Within"
                        + " [OCCURRENCE DATA STRUCTURE])",
                ScopeMatcher.describeSubclassMismatch(AE_WITHIN_OCCDS, MD_OCCDS, List.of()));
    }


    @Test
    void theOtherStructuresPassTheSubclassFacet()
    {
        for (List<String> structures : List.of(ADSL, BDS, MD_BDS, OTHER, DEVICE_LEVEL))
        {
            assertNull(
                    ScopeMatcher.describeSubclassMismatch(AE_WITHIN_OCCDS, structures, List.of()),
                    structures::toString);
        }
        // A BDS dataset with a subclass of its own is not within either.
        List<String> tte = subclassesOf("ADTTE", BDS, "PARAMCD", "AVAL", "CNSR");
        assertEquals(List.of(AdamSubclassDetector.TIME_TO_EVENT), tte);
        assertNull(ScopeMatcher.describeSubclassMismatch(AE_WITHIN_OCCDS, BDS, tte));
    }


    /**
     * §3.9 (decided, taken + why): an undetermined structure is NOT within — {@code Within} fires
     * on a positive match, as an {@code Exclude} does — so the subclass facet passes.
     */
    @Test
    void anUndeterminedStructureIsNotWithin()
    {
        assertNull(ScopeMatcher.describeSubclassMismatch(AE_WITHIN_OCCDS, List.of(), List.of()));
    }


    @Test
    void withinGuardsAnExcludeTheSameWay()
    {
        Rule rule = rule(null, List.of(AE),
                List.of(AdamDataStructureDetector.MEDICAL_DEVICE_OCCDS));
        assertEquals(
                "subclass ADVERSE EVENT matches Scope.Subclasses.Exclude entry ADVERSE EVENT"
                        + " (data structure MEDICAL DEVICE OCCURRENCE DATA STRUCTURE (also"
                        + " OCCURRENCE DATA STRUCTURE) is in Scope.Subclasses.Within"
                        + " [MEDICAL DEVICE OCCURRENCE DATA STRUCTURE])",
                ScopeMatcher.describeSubclassMismatch(rule, MD_OCCDS, List.of(AE)));
        // is-a runs one way: a plain occurrence dataset is not within an MD list.
        assertNull(ScopeMatcher.describeSubclassMismatch(rule, OCCDS, List.of(AE)));
    }


    @Test
    void withinMatchesAnyListedStructure()
    {
        Rule rule = rule(List.of(AdamSubclassDetector.TIME_TO_EVENT), null,
                List.of(AdamDataStructureDetector.OCCDS, AdamDataStructureDetector.BDS));
        assertEquals(
                "no subclass detected but rule has Scope.Subclasses.Include [TIME-TO-EVENT]"
                        + " (data structure BASIC DATA STRUCTURE is in Scope.Subclasses.Within"
                        + " [OCCURRENCE DATA STRUCTURE, BASIC DATA STRUCTURE])",
                ScopeMatcher.describeSubclassMismatch(rule, BDS, List.of()));
        assertEquals(
                "subclass ADVERSE EVENT not in Scope.Subclasses.Include [TIME-TO-EVENT]"
                        + " (data structure OCCURRENCE DATA STRUCTURE is in"
                        + " Scope.Subclasses.Within [OCCURRENCE DATA STRUCTURE, BASIC DATA"
                        + " STRUCTURE])",
                ScopeMatcher.describeSubclassMismatch(rule, OCCDS, List.of(AE)));
        assertNull(ScopeMatcher.describeSubclassMismatch(rule, ADSL, List.of()));
    }


    /** Without {@code Within} the structures are not read: every skip reason is unchanged. */
    @Test
    void aRuleWithoutWithinIgnoresTheStructures()
    {
        Rule rule = rule(List.of(AE), null, null);
        for (List<String> structures : List.of(ADSL, BDS, OCCDS, OTHER, List.<String> of()))
        {
            assertEquals(
                    "no subclass detected but rule has Scope.Subclasses.Include [ADVERSE"
                            + " EVENT]",
                    ScopeMatcher.describeSubclassMismatch(rule, structures, List.of()),
                    structures::toString);
        }
    }
}
