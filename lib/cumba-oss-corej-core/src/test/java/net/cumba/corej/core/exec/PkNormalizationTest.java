package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import net.cumba.cdisc.metadata.store.StoredCodelist;
import net.cumba.cdisc.metadata.store.StoredCtPackage;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredTerm;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.eval.ColumnVector;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.ICodeList;
import net.cumba.datatable.study.CdiscLibraryMetadataLibrary;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * U4 ({@code PLAN-corej-engine-pack-l-gaps} P8, EP-Q2 (a)) — {@code pk_normalization(<code>)} and
 * {@code pk_unit_terms(normalization=)} over the production provider and a synthetic bound CT
 * shaped as the store holds it (PKPARMCD / PKPARM paired by concept id; PKUNIT and the four
 * sub-codelists named by their NCI preferred terms). The real CT's partition is pinned by
 * {@code PkNormalizationRealStoreTest}.
 *
 * <p>
 * Truth table, every arm a value or a SKIP, never {@code null}: a CT term ⇒ its class; a sponsor
 * code, a blank code ⇒ the computed missing; a missing argument ⇒ that missing; a term in no class
 * or in two, a code without one partner, a CT without the PK parameter codelists, no provider ⇒
 * SKIPPED; an empty unit union ⇒ SKIPPED.
 * </p>
 */
class PkNormalizationTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String PKUNIT_PREF = "CDISC SDTM Pharmacokinetic Parameter Unit of Measure"
            + " Terminology";

    /** The bound CT: four parameters, one per class, and the five unit codelists. */
    private static final StoredCtPackage CT = new StoredCtPackage("sdtmct-2026-03-27", List.of(
            parameterCodes(),
            parameterNames("Max Conc", "AUC Infinity Obs Norm by Dose", "Total CL Obs Norm by WT",
                    "AUC Infinity Obs Norm by SA"),
            unitCodelist("PKUNIT", "C85494", PKUNIT_PREF, "h*ug/L", "L/h", "ng/mL"),
            unitCodelist("PKUDMG", "C128685",
                    "CDISC SDTM PK Unit of Measure Milligram Dose Terminology", "h*ug/L/mg",
                    "L/h/mg"),
            unitCodelist("PKUDUG", "C128686",
                    "CDISC SDTM PK Unit of Measure Microgram Dose Terminology", "h*ng/L/ug",
                    "h*ug/L/mg"),
            unitCodelist("PKUWG", "C128684",
                    "CDISC SDTM PK Unit of Measure Gram Weight Terminology", "L/h/g"),
            unitCodelist("PKUWKG", "C128683",
                    "CDISC SDTM PK Unit of Measure Kilogram Weight Terminology", "L/h/kg"),
            unitCodelist("UNIT", "C71620", "CDISC SDTM Unit of Measure Terminology", "mg", "L/h")));

    // -----------------------------------------------------------------------
    // the classifiers
    // -----------------------------------------------------------------------

    @Test
    void aTestNameIsClassedByItsNormFragment()
    {
        assertEquals(Optional.of("none"), PkNormalization.classOfTestName("Max Conc"));
        assertEquals(Optional.of("dose"),
                PkNormalization.classOfTestName("AUC Infinity Obs Norm by Dose"));
        assertEquals(Optional.of("weight"),
                PkNormalization.classOfTestName("Total CL Obs Norm by WT"));
        assertEquals(Optional.of("weight"),
                PkNormalization.classOfTestName("Clearance Normalized by Weight"));
        assertEquals(Optional.of("other"),
                PkNormalization.classOfTestName("AUC Infinity Obs Norm by SA"));
        assertEquals(Optional.of("other"),
                PkNormalization.classOfTestName("AUC Infinity Obs Norm by BMI"));
        assertEquals(Optional.of("dose"),
                PkNormalization.classOfTestName("auc infinity obs norm by dose"), "ignoring case");
    }


    @Test
    void aNameInNoClassOrInTwoHasNoClass()
    {
        assertEquals(Optional.empty(), PkNormalization.classOfTestName("AUC Infinity Obs Norm"),
                "a Norm without a quantity is in no class");
        assertEquals(Optional.empty(),
                PkNormalization.classOfTestName("AUC Norm by Dose Norm by WT"), "two classes");
        assertEquals(Optional.of("dose"),
                PkNormalization.classOfTestName("AUC Norm by Dose per Norm by Dose"),
                "one class named twice is that class");
    }


    @Test
    void aUnitCodelistIsClassedByItsPreferredTerm()
    {
        assertEquals(Optional.of("none"), PkNormalization.classOfUnitCodelist(PKUNIT_PREF));
        assertEquals(Optional.of("dose"), PkNormalization
                .classOfUnitCodelist("CDISC SDTM PK Unit of Measure Milligram Dose Terminology"));
        assertEquals(Optional.of("dose"), PkNormalization
                .classOfUnitCodelist("CDISC SDTM PK Unit of Measure Microgram Dose Terminology"));
        assertEquals(Optional.of("weight"), PkNormalization
                .classOfUnitCodelist("CDISC SDTM PK Unit of Measure Gram Weight Terminology"));
        assertEquals(Optional.of("weight"), PkNormalization
                .classOfUnitCodelist("CDISC SDTM PK Unit of Measure Kilogram Weight Terminology"));
        assertEquals(Optional.empty(),
                PkNormalization.classOfUnitCodelist("CDISC SDTM Unit of Measure Terminology"),
                "the general UNIT codelist is no PK unit codelist");
        assertEquals(Optional.empty(),
                PkNormalization.classOfUnitCodelist(
                        "CDISC SDTM PK Unit of Measure Square Meter Area Terminology"),
                "a quantity no class serves (pk_unit_terms SKIPs on a CT holding it, T2 E-L4)");
        assertTrue(PkNormalization
                .namesUnitCodelist("CDISC SDTM PK Unit of Measure Square Meter Area Terminology"));
        assertTrue(PkNormalization.namesUnitCodelist(PKUNIT_PREF));
        assertFalse(PkNormalization.namesUnitCodelist("CDISC SDTM Unit of Measure Terminology"));
        assertFalse(PkNormalization.namesUnitCodelist(null));
        assertEquals(Optional.empty(), PkNormalization.classOfUnitCodelist(null));
        assertEquals(Optional.empty(), PkNormalization
                .classOfUnitCodelist("CDISC SDTM Pharmacokinetic Parameter Long Name Terminology"));
    }

    // -----------------------------------------------------------------------
    // the provider's enumeration
    // -----------------------------------------------------------------------


    @Test
    void theProviderEnumeratesTheBoundCtOnly()
    {
        List<String> names = provider(CT).getBoundCtCodelists().stream().map(ICodeList::getName)
                .toList();
        assertEquals(List.of("PKPARMCD", "PKPARM", "PKUNIT", "PKUDMG", "PKUDUG", "PKUWG", "PKUWKG",
                "UNIT"), names);
        assertEquals(List.of(),
                provider(new StoredCtPackage(CT.id(), List.of())).getBoundCtCodelists(),
                "no codelist bound, none enumerated");
        assertThrows(UnsupportedOperationException.class,
                () -> new StubMetadataProvider().getBoundCtCodelists(), "no silent default");
    }

    // -----------------------------------------------------------------------
    // pk_normalization
    // -----------------------------------------------------------------------


    @Test
    void eachRowAnswersItsParametersClassAndAMissingValueOtherwiseNeverNull()
    {
        IDataTable pp = RealTables.of("PP")
                .str("PPTESTCD", "CMAX", "AUCIFOD", "CLOW", "AUCIFOSA", "XYZ", "", "CMAX").build();
        Vector v = PkNormalization.evaluate(run(pp, provider(CT)), List.of(column(pp, "PPTESTCD")));
        assertEquals("none", v.value(0).cell().getValueAsString());
        assertEquals("dose", v.value(1).cell().getValueAsString());
        assertEquals("weight", v.value(2).cell().getValueAsString());
        assertEquals("other", v.value(3).cell().getValueAsString());
        for (int row : new int[]
        {
                4, 5
        })
        {
            IDataValue cell = v.value(row).cell();
            assertTrue(cell.isMissingOrInvalid(), "row " + row + " is a MissingValue");
        }
        assertEquals("none", v.value(6).cell().getValueAsString());
    }


    @Test
    void aMissingArgumentAnswersThatMissing()
    {
        IDataTable pp = RealTables.of("PP").str("PPTESTCD", "CMAX", "CMAX").build();
        Vector arg = ConstVector.computedMissing();
        Vector v = PkNormalization.evaluate(run(pp, provider(CT)), List.of(arg));
        for (int row = 0; row < 2; row++)
        {
            assertSame(arg.value(row).cell(), v.value(row).cell(), "the argument's own missing");
        }
    }


    @Test
    void aTermInNoClassOrInTwoSkipsNamingItButOnlyWhenARecordUsesIt()
    {
        StoredCtPackage ct = new StoredCtPackage(CT.id(),
                List.of(parameterCodes(), parameterNames("Max Conc", "AUC Infinity Obs Norm",
                        "AUC Norm by Dose Norm by WT", "AUC Infinity Obs Norm by SA")));
        IDataTable noClass = RealTables.of("PP").str("PPTESTCD", "CMAX", "AUCIFOD").build();
        UnusableProviderAnswerException e = assertThrows(UnusableProviderAnswerException.class,
                () -> PkNormalization.evaluate(run(noClass, provider(ct)),
                        List.of(column(noClass, "PPTESTCD"))));
        assertTrue(e.getMessage().contains("AUCIFOD (AUC Infinity Obs Norm)"), e.getMessage());
        IDataTable twoClasses = RealTables.of("PP").str("PPTESTCD", "CLOW").build();
        e = assertThrows(UnusableProviderAnswerException.class, () -> PkNormalization
                .evaluate(run(twoClasses, provider(ct)), List.of(column(twoClasses, "PPTESTCD"))));
        assertTrue(e.getMessage().contains("CLOW (AUC Norm by Dose Norm by WT)"), e.getMessage());
        IDataTable unused = RealTables.of("PP").str("PPTESTCD", "CMAX", "AUCIFOSA").build();
        Vector v = PkNormalization.evaluate(run(unused, provider(ct)),
                List.of(column(unused, "PPTESTCD")));
        assertEquals("none", v.value(0).cell().getValueAsString());
        assertEquals("other", v.value(1).cell().getValueAsString());
    }


    @Test
    void aCodeWithoutOnePartnerSkipsNeverGuessed()
    {
        // AUCIFOD's concept id is held by no PKPARM term; CLOW's by two
        StoredCodelist names = new StoredCodelist("PKPARM", "C85493", "PK Parameters",
                "CDISC SDTM Pharmacokinetic Parameter Long Name Terminology", null, null, true,
                List.of(term("Max Conc", "C1"), term("Total CL Obs Norm by WT", "C3"),
                        term("Total CL Obs Norm by Weight", "C3")));
        StoredCtPackage ct = new StoredCtPackage(CT.id(), List.of(parameterCodes(), names));
        for (String code : List.of("AUCIFOD", "CLOW"))
        {
            IDataTable pp = RealTables.of("PP").str("PPTESTCD", code).build();
            UnusableProviderAnswerException e = assertThrows(UnusableProviderAnswerException.class,
                    () -> PkNormalization.evaluate(run(pp, provider(ct)),
                            List.of(column(pp, "PPTESTCD"))));
            assertTrue(e.getMessage().contains(code + " has"), e.getMessage());
        }
    }


    @Test
    void noPkParameterTerminologyOrNoProviderSkipsEvenWithoutARow()
    {
        IDataTable empty = RealTables.of("PP").str("PPTESTCD").build();
        StoredCtPackage noNames = new StoredCtPackage(CT.id(), List.of(parameterCodes()));
        UnusableProviderAnswerException e = assertThrows(UnusableProviderAnswerException.class,
                () -> PkNormalization.evaluate(run(empty, provider(noNames)),
                        List.of(column(empty, "PPTESTCD"))));
        assertTrue(e.getMessage().contains("no PKPARM codelist"), e.getMessage());
        StoredCtPackage none = new StoredCtPackage(CT.id(), List.of());
        e = assertThrows(UnusableProviderAnswerException.class, () -> PkNormalization
                .evaluate(run(empty, provider(none)), List.of(column(empty, "PPTESTCD"))));
        assertTrue(e.getMessage().contains("no PKPARMCD codelist"), e.getMessage());
        assertThrows(UnusableProviderAnswerException.class, () -> PkNormalization
                .evaluate(run(empty, null), List.of(column(empty, "PPTESTCD"))));
    }


    /**
     * T2 E-L1 ({@code PLAN-corej-engine-pack-l-gaps}): the run-level arm (no PK parameter
     * terminology) is decided before any row, so it does not depend on the data — CG0555's shape
     * reads {@code pk_normalization} inline behind {@code not empty(PPORRESU)}; a dataset whose
     * every unit is blank, or an empty one, SKIPs as a populated one does. Before the fix the
     * inline call was never reached and the rule read "EXECUTED, 0 findings". {@code pk_unit_terms}
     * inline behind such a part is decided before any row too.
     */
    @Test
    void theRunLevelSkipDoesNotDependOnTheData() throws Exception
    {
        Rule rule = load("not empty(PPORRESU) and pk_normalization(PPTESTCD) == \"dose\" and"
                + " PPORRESU not in $own and (PPORRESU in $none or PPORRESU in $weight)");
        StoredCtPackage noNames = new StoredCtPackage(CT.id(), CT.codelists().stream()
                .filter(cl -> !"PKPARM".equals(cl.submissionValue())).toList());
        IDataTable blankUnits = RealTables.of("PP").str("PPTESTCD", "AUCIFOD", "CMAX")
                .str("PPORRESU", "", "").build();
        IDataTable populated = RealTables.of("PP").str("PPTESTCD", "AUCIFOD", "CMAX")
                .str("PPORRESU", "ng/mL", "ng/mL").build();
        IDataTable empty = RealTables.of("PP").str("PPTESTCD").str("PPORRESU").build();
        for (IDataTable pp : List.of(populated, blankUnits, empty))
        {
            RuleExecutionResult r = RuleRunnerCalls.execute(rule, pp, _ -> null, "PP",
                    provider(noNames));
            assertTrue(r.isSkipped(),
                    pp.getRowCount() + " rows: " + r.getStatus() + " " + r.getStatusMessage());
            assertTrue(r.getStatusMessage().contains("no PKPARM codelist"), r.getStatusMessage());
        }
        assertFalse(RuleRunnerCalls.execute(rule, blankUnits, _ -> null, "PP", provider(CT))
                .isSkipped(), "the full CT judges the blank units: nothing to report");
        Rule inlineUnits = loadWith(Map.of(),
                "not empty(PPORRESU) and PPORRESU not in pk_unit_terms(normalization=\"dose\")");
        StoredCtPackage old = new StoredCtPackage("sdtmct-2016-06-24",
                List.of(unitCodelist("PKUNIT", "C85494", PKUNIT_PREF, "h*ug/L")));
        RuleExecutionResult units = RuleRunnerCalls.execute(inlineUnits, blankUnits, _ -> null,
                "PP", provider(old));
        assertTrue(units.isSkipped(), units.getStatus() + " " + units.getStatusMessage());
    }


    /**
     * T2fix2 ({@code PLAN-corej-engine-pack-l-gaps}, confirmation look L2): a
     * {@code Match_Datasets} Filter is evaluated while the merged view is built
     * ({@code MatchFilter.mask}), and its {@code and} short-circuits — so {@code pk_normalization}
     * behind a part that leaves no partner row (no PPCAT X) was never reached and the rule read
     * "EXECUTED" on a CT without PKPARM. The run-level arm walks every Filter: the rule SKIPs as it
     * does when a row reaches the read.
     */
    @Test
    void theRunLevelSkipReachesAMatchDatasetsFilter() throws Exception
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "PK-FILTER"));
        rule.put("Sensitivity", "Record");
        rule.put("Match_Datasets",
                List.of(Map.of("Name", "PP", "Keys", List.of("USUBJID"), "Join_Type", "left",
                        "Filter", "PPCAT == \"X\" and pk_normalization(PPTESTCD) == \"dose\"")));
        rule.put("Check", Map.of("expression", "PP._matched_"));
        rule.put("Outcome", Map.of("Message", "m", "Output_Variables", List.of("USUBJID")));
        Rule matched = Objects.requireNonNull(RulePackageLoader
                .loadFromString(KeyedJoinFixtures
                        .declared(MAPPER.writeValueAsString(Map.of("rules", Map.of("x", rule)))))
                .getRules().get("x"));
        assertNull(matched.getLoadError(), matched.getLoadError());
        IDataTable dm = RealTables.of("DM").str("USUBJID", "P1", "P2").build();
        IDataTable pp = RealTables.of("PP").str("USUBJID", "P1", "P2").str("PPCAT", "Y", "Y")
                .str("PPTESTCD", "AUCIFOD", "CMAX").build();
        Map<String, IDataTable> byName = Map.of("DM", dm, "PP", pp);
        DatasetResolver.WithInventory study = new DatasetResolver.WithInventory()
        {

            @Override
            public @Nullable IDataTable resolve(String aName)
            {
                return aName == null ? null : byName.get(aName);
            }


            @Override
            public java.util.Set<String> availableDatasets()
            {
                return byName.keySet();
            }
        };
        StoredCtPackage noNames = new StoredCtPackage(CT.id(), CT.codelists().stream()
                .filter(cl -> !"PKPARM".equals(cl.submissionValue())).toList());
        RuleExecutionResult r = RuleRunnerCalls.execute(matched, dm, study, "DM",
                provider(noNames));
        assertTrue(r.isSkipped(), "no PPCAT X row reaches the Filter's read: " + r.getStatus() + " "
                + r.getStatusMessage());
        assertTrue(r.getStatusMessage().contains("no PKPARM codelist"), r.getStatusMessage());
        RuleExecutionResult full = RuleRunnerCalls.execute(matched, dm, study, "DM", provider(CT));
        assertFalse(full.isSkipped(), "the full CT judges: " + full.getStatusMessage());
        // the provider half too: a run with no Library SKIPs whether or not a row reaches the
        // Filter's read, with one wording — the loader's library_available() gate covers a
        // Filter's call as a Check's, decided before the merged view is built (T2fix3)
        RuleExecutionResult none = RuleRunnerCalls.execute(matched, dm, study, "DM", null);
        assertTrue(none.isSkipped(),
                "no Library, no row reaches: " + none.getStatus() + " " + none.getStatusMessage());
        IDataTable reaching = RealTables.of("PP").str("USUBJID", "P1", "P2").str("PPCAT", "X", "Y")
                .str("PPTESTCD", "AUCIFOD", "CMAX").build();
        Map<String, IDataTable> reachingByName = Map.of("DM", dm, "PP", reaching);
        RuleExecutionResult reached = RuleRunnerCalls.execute(matched, dm,
                new DatasetResolver.WithInventory()
                {

                    @Override
                    public @Nullable IDataTable resolve(String aName)
                    {
                        return aName == null ? null : reachingByName.get(aName);
                    }


                    @Override
                    public java.util.Set<String> availableDatasets()
                    {
                        return reachingByName.keySet();
                    }
                }, "DM", null);
        assertTrue(reached.isSkipped(), reached.getStatus() + " " + reached.getStatusMessage());
        assertEquals(reached.getStatusMessage(), none.getStatusMessage(),
                "one wording whether or not a row reaches the read");
    }

    // -----------------------------------------------------------------------
    // pk_unit_terms
    // -----------------------------------------------------------------------


    @Test
    void aClassAnswersTheUnionOfItsUnitCodelistsInCtOrder()
    {
        IDataTable pp = RealTables.of("PP").str("PPTESTCD", "CMAX").build();
        assertEquals(List.of("h*ug/L", "L/h", "ng/mL"), unitTerms(pp, provider(CT), "none"));
        assertEquals(List.of("h*ug/L/mg", "L/h/mg", "h*ng/L/ug"),
                unitTerms(pp, provider(CT), "dose"), "PKUDMG then PKUDUG, a shared term once");
        assertEquals(List.of("L/h/g", "L/h/kg"), unitTerms(pp, provider(CT), "weight"));
    }


    @Test
    void anEmptyUnionSkips()
    {
        IDataTable pp = RealTables.of("PP").str("PPTESTCD", "CMAX").build();
        // the eight oldest packages hold PKUNIT only: the dose and weight unions are empty
        StoredCtPackage old = new StoredCtPackage("sdtmct-2016-06-24",
                List.of(unitCodelist("PKUNIT", "C85494", PKUNIT_PREF, "h*ug/L")));
        assertEquals(List.of("h*ug/L"), unitTerms(pp, provider(old), "none"));
        UnusableProviderAnswerException e = assertThrows(UnusableProviderAnswerException.class,
                () -> unitTerms(pp, provider(old), "dose"));
        assertTrue(e.getMessage().contains("no PK unit codelist for the normalization dose"),
                e.getMessage());
        assertThrows(UnusableProviderAnswerException.class,
                () -> unitTerms(pp, provider(new StoredCtPackage(CT.id(), List.of())), "none"),
                "no CT bound");
        assertThrows(UnusableProviderAnswerException.class, () -> unitTerms(pp, null, "none"));
    }


    /**
     * The empty-union SKIP names what it found: no codelist of the class at all (the reason ends at
     * the class), or codelists of the class holding no term (named after "with a term").
     */
    @Test
    void anEmptyUnionSkipNamesTheTermlessCodelistsOfTheClass()
    {
        IDataTable pp = RealTables.of("PP").str("PPTESTCD", "CMAX").build();
        StoredCtPackage none = new StoredCtPackage("sdtmct-2016-06-24",
                List.of(unitCodelist("PKUNIT", "C85494", PKUNIT_PREF, "h*ug/L")));
        UnusableProviderAnswerException noCodelist = assertThrows(
                UnusableProviderAnswerException.class, () -> unitTerms(pp, provider(none), "dose"));
        assertTrue(
                noCodelist.getMessage().endsWith("no PK unit codelist for the normalization dose"),
                noCodelist.getMessage());
        StoredCtPackage termless = new StoredCtPackage("sdtmct-2016-06-24",
                List.of(unitCodelist("PKUNIT", "C85494", PKUNIT_PREF, "h*ug/L"),
                        unitCodelist("PKUDMG", "C128685",
                                "CDISC SDTM PK Unit of Measure Milligram Dose Terminology")));
        UnusableProviderAnswerException noTerm = assertThrows(UnusableProviderAnswerException.class,
                () -> unitTerms(pp, provider(termless), "dose"));
        assertTrue(noTerm.getMessage().contains("for the normalization dose with a term ("),
                noTerm.getMessage());
    }


    /**
     * T2 E-L4 ({@code PLAN-corej-engine-pack-l-gaps}): a codelist whose preferred term names a PK
     * unit codelist the classifier cannot class (a reworded qualifier, or a quantity no class
     * serves) is never dropped silently — its terms could belong to any class, so the union of no
     * class is known and the read SKIPs naming it, whatever class is asked.
     */
    @Test
    void aPkUnitCodelistOfNoKnownClassSkipsNamingIt() throws Exception
    {
        IDataTable pp = RealTables.of("PP").str("PPTESTCD", "CMAX").build();
        List<StoredCodelist> codelists = new ArrayList<>(CT.codelists());
        codelists.add(unitCodelist("PKUDMGX", "C999999",
                "CDISC SDTM PK Unit of Measure Dose Milligram Terminology", "h*ug/L/mg"));
        StoredCtPackage reworded = new StoredCtPackage(CT.id(), codelists);
        for (String klass : List.of("none", "dose", "weight"))
        {
            UnusableProviderAnswerException e = assertThrows(UnusableProviderAnswerException.class,
                    () -> unitTerms(pp, provider(reworded), klass), klass);
            assertTrue(e.getMessage().contains(
                    "PKUDMGX (CDISC SDTM PK Unit of Measure Dose" + " Milligram Terminology)"),
                    e.getMessage());
            assertTrue(e.getMessage().contains("no known normalization class"), e.getMessage());
        }
        assertEquals(List.of("h*ug/L", "L/h", "ng/mL"), unitTerms(pp, provider(CT), "none"),
                "the general UNIT codelist names no PK unit codelist: never a reason to SKIP");
        Rule rule = load("not empty(PPORRESU) and pk_normalization(PPTESTCD) == \"dose\" and"
                + " PPORRESU not in $own and (PPORRESU in $none or PPORRESU in $weight)");
        IDataTable units = RealTables.of("PP").str("PPTESTCD", "AUCIFOD").str("PPORRESU", "ng/mL")
                .build();
        RuleExecutionResult r = RuleRunnerCalls.execute(rule, units, _ -> null, "PP",
                provider(reworded));
        assertTrue(r.isSkipped(), r.getStatus() + " " + r.getStatusMessage());
        assertTrue(r.getStatusMessage().contains("PKUDMGX"), r.getStatusMessage());
    }

    // -----------------------------------------------------------------------
    // the rule shape of CG0555 - CG0560
    // -----------------------------------------------------------------------


    @Test
    void theRuleShapeFiresOnlyOnAnotherClassesTerm() throws Exception
    {
        Rule rule = load("not empty(PPORRESU) and pk_normalization(PPTESTCD) == \"dose\" and"
                + " PPORRESU not in $own and (PPORRESU in $none or PPORRESU in $weight)");
        assertNull(rule.getLoadError(), rule.getLoadError());
        IDataTable pp = RealTables.of("PP")
                .str("PPTESTCD", "AUCIFOD", "AUCIFOD", "AUCIFOD", "CMAX", "XYZ", "AUCIFOD")
                .str("PPORRESU", "h*ug/L/mg", "ng/mL", "mg/sponsor", "ng/mL", "ng/mL", "").build();
        RuleExecutionResult r = RuleRunnerCalls.execute(rule, pp, _ -> null, "PP", provider(CT));
        assertFalse(r.isSkipped(), r.getStatusMessage());
        List<Long> rows = new ArrayList<>();
        r.getViolations().forEach(v -> rows.add(v.getRowNumber()));
        assertEquals(List.of(2L), rows,
                "only the dose-normalised record with a non-normalised unit; a sponsor unit, a"
                        + " non-normalised record, a sponsor parameter and an empty unit are silent");
        RuleExecutionResult noCt = RuleRunnerCalls.execute(rule, pp, _ -> null, "PP",
                provider(new StoredCtPackage(CT.id(), List.of())));
        assertTrue(noCt.isSkipped(), "no CT bound: SKIPPED, never an empty pass");
        RuleExecutionResult noProvider = RuleRunnerCalls.execute(rule, pp, _ -> null, "PP",
                (MetadataProvider) null);
        assertTrue(noProvider.isSkipped());
    }


    @Test
    void theNormalizationIsALiteralOfTheUnitVocabulary() throws Exception
    {
        for (String bad : List.of("pk_unit_terms(normalization=\"other\")",
                "pk_unit_terms(normalization=\"Dose\")", "pk_unit_terms(normalization=PPTESTCD)",
                "pk_unit_terms()"))
        {
            Rule rule = loadWith(Map.of("$u", bad), "PPORRESU not in $u");
            String error = rule.getLoadError();
            assertNotNull(error, bad + " must be a load error");
            // the function is known: the error is about its parameter, never "no native function"
            assertFalse(error.contains("no native function"), bad + " → " + error);
            assertTrue(error.contains("normalization"), bad + " → " + error);
        }
        for (String good : List.of("pk_unit_terms(normalization=\"none\")",
                "pk_unit_terms(normalization=\"dose\")", "pk_unit_terms(normalization=\"weight\")"))
        {
            assertNull(loadWith(Map.of("$u", good), "PPORRESU not in $u").getLoadError(), good);
        }
    }

    // -----------------------------------------------------------------------
    // helpers
    // -----------------------------------------------------------------------


    private static Object unitTerms(IDataTable aTable, @Nullable MetadataProvider aProvider,
            String aClass)
    {
        return PkNormalization.unitTerms(run(aTable, aProvider), List.of(ConstVector.of(aClass)))
                .value(0).present();
    }


    private static StoredCodelist parameterCodes()
    {
        return new StoredCodelist("PKPARMCD", "C85839", "PK Parameters Code",
                "CDISC SDTM Pharmacokinetic Parameter Short Name Terminology", null, null, true,
                List.of(term("CMAX", "C1"), term("AUCIFOD", "C2"), term("CLOW", "C3"),
                        term("AUCIFOSA", "C4")));
    }


    private static StoredCodelist parameterNames(String... aNamesC1toC4)
    {
        List<StoredTerm> terms = new ArrayList<>();
        for (int i = 0; i < aNamesC1toC4.length; i++)
        {
            terms.add(term(aNamesC1toC4[i], "C" + (i + 1)));
        }
        return new StoredCodelist("PKPARM", "C85493", "PK Parameters",
                "CDISC SDTM Pharmacokinetic Parameter Long Name Terminology", null, null, true,
                terms);
    }


    private static StoredCodelist unitCodelist(String aSubmissionValue, String aConceptId,
            String aPreferredTerm, String... aUnits)
    {
        List<StoredTerm> terms = new ArrayList<>();
        for (int i = 0; i < aUnits.length; i++)
        {
            terms.add(term(aUnits[i], aConceptId + "-" + i));
        }
        return new StoredCodelist(aSubmissionValue, aConceptId, aSubmissionValue, aPreferredTerm,
                null, null, true, terms);
    }


    private static StoredTerm term(String aSubmissionValue, String aConceptId)
    {
        return new StoredTerm(aSubmissionValue, aConceptId, aSubmissionValue, null, null);
    }


    private static EvalRun run(IDataTable aTable, @Nullable MetadataProvider aProvider)
    {
        return EvalRun.fullRange(
                EvaluationContext.builder().table(aTable).libraryProvider(aProvider).build());
    }


    private static Vector column(IDataTable aTable, String aName)
    {
        int idx = aTable.getMetaData().getColumnIndex(aName);
        return new ColumnVector(aName, aTable.getColumn(idx),
                aTable.getMetaData().getColumn(idx).getType());
    }


    private static Rule load(String aCheck) throws Exception
    {
        Map<String, String> bindings = new LinkedHashMap<>();
        bindings.put("$own", "pk_unit_terms(normalization=\"dose\")");
        bindings.put("$none", "pk_unit_terms(normalization=\"none\")");
        bindings.put("$weight", "pk_unit_terms(normalization=\"weight\")");
        return loadWith(bindings, aCheck);
    }


    private static Rule loadWith(Map<String, String> aBindings, String aCheck) throws Exception
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "PK-UNIT"));
        List<Map<String, String>> bindings = new ArrayList<>();
        aBindings.forEach((k, v) -> bindings.add(Map.of("name", k, "expression", v)));
        rule.put("Bindings", bindings);
        rule.put("Check", Map.of("expression", aCheck));
        rule.put("Outcome", Map.of("Message", "m", "Output_Variables", List.of("PPTESTCD")));
        String json = MAPPER.writeValueAsString(Map.of("rules", Map.of("x", rule)));
        return Objects.requireNonNull(RulePackageLoader.loadFromString(json).getRules().get("x"));
    }


    private static MetadataProvider provider(StoredCtPackage aCt)
    {
        StoredProduct ig = StoredProduct.builder().key("standards/sdtmig/3-4").name("SDTMIG")
                .version("3-4").build();
        CdiscLibraryMetadataLibrary library = CdiscLibraryMetadataLibrary.fromStoredSdtm("sdtmig",
                "3-4", ig, List.of(aCt), List.of());
        return MetadataLibraryProvider.forStoredSdtm(library, ig, null, "sdtmig", "3-4", aCt.id(),
                aCt, null);
    }
}
