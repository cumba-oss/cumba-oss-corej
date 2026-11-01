package net.cumba.corej.core.metadata;

import static net.cumba.corej.core.metadata.AdamDataStructureDetector.BDS;
import static net.cumba.corej.core.metadata.AdamDataStructureDetector.OCCDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import net.cumba.corej.core.exec.AdamSourceDomain;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * Fix #118: {@link AdamSubclassDetector} — house heuristic tier (signatures confirmed 2026-07-26),
 * hardened by Fix #140 / EC-50: {@code ADVERSE EVENT} accepts either AE topic variable, popPK needs
 * a NONMEM control column on top of the &ge;3-column signature, and no subclass is keyed off a
 * dataset name any more.
 */
class AdamSubclassDetectorTest
{

    /**
     * Fix #179: the detector's structure argument is the dataset's structure <b>set</b>
     * ({@link AdamDataStructureDetector#detectAll}), not a single token — these are the sets a
     * plain (non-device) dataset carries, so every assertion below reads exactly as it did before
     * the set landed. The device-variant sets, and the fact that they answer identically, are
     * pinned in {@link AdamSubclassDetectorStructureSetTest}.
     */
    private static final List<String> BDS_SET = List.of(BDS);

    private static final List<String> OCCDS_SET = List.of(OCCDS);

    private static final List<String> ADSL_SET = List.of(AdamDataStructureDetector.ADSL);

    private static final List<String> OTHER_SET = List.of(AdamDataStructureDetector.OTHER);

    /** No structure could be determined at all. */
    private static final List<String> NO_STRUCTURE = List.of();

    @Test
    void tteByCnsr_requiresBds()
    {
        assertEquals(AdamSubclassDetector.TIME_TO_EVENT,
                AdamSubclassDetector.detect(BDS_SET, List.of("PARAMCD", "AVAL", "CNSR")));
        // CNSR without BDS structure is not TTE.
        assertNull(AdamSubclassDetector.detect(OCCDS_SET, List.of("CNSR")));
        assertNull(AdamSubclassDetector.detect(NO_STRUCTURE, List.of("CNSR")));
    }


    @Test
    void medicalDeviceTteWinsOverTte()
    {
        assertEquals(AdamSubclassDetector.MEDICAL_DEVICE_TIME_TO_EVENT, AdamSubclassDetector
                .detect(BDS_SET, List.of("PARAMCD", "AVAL", "CNSR", "SPDEVID")));
    }


    @Test
    void popPkByNonmemControlColumns()
    {
        // Fix #140: the name test is gone — an ADPPK-named dataset without the signature is not
        // popPK, on either engine.
        assertNull(AdamSubclassDetector.detect(OTHER_SET, List.of("STUDYID")));
        // >= 3 NONMEM-signature columns INCLUDING a control column (EVID/MDV), and BDS structure.
        assertEquals(AdamSubclassDetector.POPULATION_PHARMACOKINETIC_ANALYSIS,
                AdamSubclassDetector.detect(BDS_SET, List.of("PARAMCD", "DV", "MDV", "AMT")));
        // Only 2 hits — not popPK.
        assertNull(AdamSubclassDetector.detect(BDS_SET, List.of("PARAMCD", "DV", "AMT")));
        // Fix #140: 3 hits but NO control column — the generic DV/AMT/CMT trio no longer qualifies.
        assertNull(AdamSubclassDetector.detect(BDS_SET, List.of("PARAMCD", "DV", "AMT", "CMT")));
        // Fix #140: the NONMEM signature without BDS structure is not popPK either.
        assertNull(AdamSubclassDetector.detect(OTHER_SET, List.of("DV", "MDV", "AMT")));
    }


    @Test
    void ncaByRelativeTimeColumns_requiresBds()
    {
        // Fix #140: the ADNCA name test is gone — the columns decide.
        assertNull(AdamSubclassDetector.detect(BDS_SET, List.of("PARAMCD", "AVAL")));
        assertEquals(AdamSubclassDetector.NON_COMPARTMENTAL_ANALYSIS,
                AdamSubclassDetector.detect(BDS_SET, List.of("PARAMCD", "NFRLT", "AFRLT")));
        // One relative-time column is not enough.
        assertNull(AdamSubclassDetector.detect(BDS_SET, List.of("PARAMCD", "NFRLT")));
        // Relative-time columns without BDS structure are not NCA.
        assertNull(AdamSubclassDetector.detect(OTHER_SET, List.of("NFRLT", "AFRLT")));
    }


    @Test
    void popPkOrderedBeforeNca()
    {
        // ADPPK datasets routinely carry the relative-time columns too — popPK must win.
        assertEquals(AdamSubclassDetector.POPULATION_PHARMACOKINETIC_ANALYSIS, AdamSubclassDetector
                .detect(BDS_SET, List.of("PARAMCD", "NFRLT", "AFRLT", "DV", "MDV", "AMT")));
        // Fix #140: …but an NCA dataset carrying the generic NONMEM-ish columns WITHOUT a control
        // column is NCA, not popPK. This is the shadowing defect the control-column gate fixes.
        assertEquals(AdamSubclassDetector.NON_COMPARTMENTAL_ANALYSIS, AdamSubclassDetector
                .detect(BDS_SET, List.of("PARAMCD", "NFRLT", "AFRLT", "DV", "AMT", "CMT")));
    }

    // ---- The BDS branches are non-exclusive: the ORDER is the tie-break rule ------


    /**
     * ⚑⚑ <b>THE AMBIGUITY PIN (wave 19 / {@code PLAN-adam-subclass-ambiguity.md}).</b> The three
     * BDS branches key on different, <em>non-exclusive</em> column sets, so a dataset can satisfy
     * several at once and the first-match-wins chain resolves it by source order. That order is
     * deliberate — {@code CNSR} is ADaMIG-required in a time-to-event dataset and appears in no
     * other ADaM structure's signature, whereas the popPK signature leans on the generic
     * {@code DV}/{@code AMT}/{@code CMT} trio — and this test is what makes it enforceable rather
     * than a comment.
     *
     * <p>
     * ⚠⚠ <b>Neuter-and-watch.</b> Move the {@code CNSR} branch in
     * {@link AdamSubclassDetector#detect} below either of the other two BDS branches and the
     * matching assertion below reddens. Every fixture here carries <b>both</b> signatures at once —
     * a fixture carrying only one would pass under any ordering and pin nothing. The paired
     * {@code without CNSR} assertions are the other half of the proof: they show the competing
     * branch really would have claimed the very same dataset, so the first assertion is a genuine
     * precedence result and not just "branch 2 never matched".
     * </p>
     */
    @Test
    void tteOrderedBeforePopPkAndNca_deliberate()
    {
        // Branch 1 vs branch 2 — the full 5-of-5 NONMEM signature, both control columns, plus CNSR.
        List<String> tteAndPopPk = List.of("PARAMCD", "AVAL", "CNSR", "DV", "MDV", "AMT", "EVID",
                "CMT");
        assertEquals(AdamSubclassDetector.TIME_TO_EVENT,
                AdamSubclassDetector.detect(BDS_SET, tteAndPopPk),
                "CNSR outranks the NONMEM signature — reorder the branches and this flips");
        assertEquals(AdamSubclassDetector.POPULATION_PHARMACOKINETIC_ANALYSIS,
                AdamSubclassDetector.detect(BDS_SET,
                        List.of("PARAMCD", "AVAL", "DV", "MDV", "AMT", "EVID", "CMT")),
                "control: without CNSR the very same dataset IS popPK, so branch 2 was live");

        // Branch 1 vs branch 3 — the full 4-of-4 relative-time signature plus CNSR.
        List<String> tteAndNca = List.of("PARAMCD", "AVAL", "CNSR", "NFRLT", "AFRLT", "ARRLT",
                "NRRLT");
        assertEquals(AdamSubclassDetector.TIME_TO_EVENT,
                AdamSubclassDetector.detect(BDS_SET, tteAndNca),
                "CNSR outranks the relative-time signature");
        assertEquals(AdamSubclassDetector.NON_COMPARTMENTAL_ANALYSIS,
                AdamSubclassDetector.detect(BDS_SET,
                        List.of("PARAMCD", "AVAL", "NFRLT", "AFRLT", "ARRLT", "NRRLT")),
                "control: without CNSR the very same dataset IS NCA, so branch 3 was live");

        // All three branches satisfied simultaneously.
        List<String> allThree = List.of("PARAMCD", "AVAL", "CNSR", "DV", "MDV", "AMT", "EVID",
                "CMT", "NFRLT", "AFRLT");
        assertEquals(AdamSubclassDetector.TIME_TO_EVENT,
                AdamSubclassDetector.detect(BDS_SET, allThree));
        // …and the device sub-branch of branch 1 keeps its own precedence inside the ambiguity.
        assertEquals(AdamSubclassDetector.MEDICAL_DEVICE_TIME_TO_EVENT, AdamSubclassDetector.detect(
                BDS_SET, List.of("PARAMCD", "AVAL", "CNSR", "SPDEVID", "DV", "MDV", "AMT")));
    }


    /**
     * ⚑ <b>The tier-order pin</b> — what makes the plan's reachability claim durable rather than a
     * comment. {@link AdamSubclassDetector#resolve} puts the <em>declared</em> subclass above the
     * column heuristic whenever {@code corej.defineFirst} holds, and that preference defaults to
     * {@code true} (Fix #154). So declaring the subclass in the Define-XML settles the ambiguity
     * outright, and the branch order below only decides for undeclared datasets.
     *
     * <p>
     * ⚠ Non-vacuous by construction: the same call with {@code defineFirst=false} returns
     * {@link AdamSubclassDetector#TIME_TO_EVENT}, i.e. the declaration is genuinely doing the work
     * in the first assertion. The property is cleared and restored so the assertion on the
     * <em>default</em> cannot be poisoned by another test's {@code -Dcorej.defineFirst}.
     * </p>
     */
    @Test
    void resolve_declaredSubclassShieldsTheAmbiguousShape()
    {
        List<String> ambiguous = List.of("PARAMCD", "AVAL", "CNSR", "NFRLT", "AFRLT", "ARRLT");
        List<String> declaredNca = List.of(AdamSubclassDetector.NON_COMPARTMENTAL_ANALYSIS);
        String saved = System.getProperty(AdamDataStructureDetector.DEFINE_FIRST_PROPERTY);
        try
        {
            System.clearProperty(AdamDataStructureDetector.DEFINE_FIRST_PROPERTY);
            assertTrue(AdamDataStructureDetector.defineFirstPreference(),
                    "Fix #154: define-first is the DEFAULT — the whole reachability argument"
                            + " rests on it");
            assertEquals(declaredNca,
                    AdamSubclassDetector.resolve("ADNCA", BDS_SET, ambiguous, declaredNca,
                            AdamDataStructureDetector.defineFirstPreference()),
                    "tier 1 wins outright: the column ambiguity never gets to decide");
        }
        finally
        {
            if (saved == null)
            {
                System.clearProperty(AdamDataStructureDetector.DEFINE_FIRST_PROPERTY);
            }
            else
            {
                System.setProperty(AdamDataStructureDetector.DEFINE_FIRST_PROPERTY, saved);
            }
        }
        // …and under the documented opt-out the columns decide, so branch 1 claims it after all.
        assertEquals(List.of(AdamSubclassDetector.TIME_TO_EVENT),
                AdamSubclassDetector.resolve("ADNCA", BDS_SET, ambiguous, declaredNca, false),
                "columns-first: the ambiguity resolves to TIME-TO-EVENT — this is the shape the"
                        + " declaration was shielding");
        // Undeclared is the reachable case, in either preference mode.
        assertEquals(List.of(AdamSubclassDetector.TIME_TO_EVENT),
                AdamSubclassDetector.resolve("ADNCA", BDS_SET, ambiguous, List.of(), true));
    }


    @Test
    void adverseEventByEitherTopicVariable_requiresOccds()
    {
        assertEquals(AdamSubclassDetector.ADVERSE_EVENT,
                AdamSubclassDetector.detect(OCCDS_SET, List.of("AETERM", "AEDECOD")));
        // Fix #140: either topic variable alone is enough — this is what lets CDISC-AD0261
        // (AEDECOD absent) and CDISC-AD0620 (AETERM absent) still be selected and fire.
        assertEquals(AdamSubclassDetector.ADVERSE_EVENT,
                AdamSubclassDetector.detect(OCCDS_SET, List.of("AETERM", "AESEQ")));
        assertEquals(AdamSubclassDetector.ADVERSE_EVENT,
                AdamSubclassDetector.detect(OCCDS_SET, List.of("AEDECOD", "AESEQ")));
        // …but the widening does not reach past the AE prefix: a coded medical-history or
        // concomitant-medication OCCDS dataset detects nothing.
        assertNull(AdamSubclassDetector.detect(OCCDS_SET, List.of("MHTERM", "MHDECOD")));
        assertNull(AdamSubclassDetector.detect(OCCDS_SET, List.of("CMTRT", "CMDECOD")));
        // An AE topic variable without OCCDS structure is not ADVERSE EVENT.
        assertNull(AdamSubclassDetector.detect(BDS_SET, List.of("AEDECOD", "AVAL")));
    }


    /**
     * G-301 (ADaMIG-OCCDS 1.1 §3.1.2, §3.2.2): an UNDECLARED OCCDS dataset stacked from AE and
     * another event domain — another domain's {@code --SEQ}, or a non-AE {@code --TERM} — is not
     * SubClass ADVERSE EVENT; FA's {@code FASEQ} is an allowed input; a DECLARED subclass still
     * wins. Red-first: at {@code ad2ddcaf} the two stacked shapes detected ADVERSE EVENT. Owner
     * ruling SR3 (a) ({@code PLAN-occds-source-domain-reader-agreement}, 2026-10-31): a non-AE
     * {@code --TERM} beside {@code AESEQ} is no veto — one {@code --SEQ} names the domain (BD2
     * (a)).
     */
    @Test
    void aStackedOccdsDatasetIsNotAdverseEventUnlessDeclared()
    {
        List<String> occds = OCCDS_SET;
        List<String> aeCe = List.of("USUBJID", "AESEQ", "AETERM", "AEDECOD", "CESEQ", "CETERM");
        assertNull(AdamSubclassDetector.detect(occds, aeCe), "AE + CE (Example 7)");
        assertEquals(AdamSubclassDetector.ADVERSE_EVENT,
                AdamSubclassDetector.detect(occds,
                        List.of("USUBJID", "AESEQ", "AETERM", "AEDECOD", "MHTERM")),
                "a copied non-AE --TERM beside AESEQ is no veto (owner SR3 (a), 2026-10-31)");
        assertNull(AdamSubclassDetector.detect(occds, List.of("USUBJID", "AETERM", "MHTERM")),
                "without AESEQ a non-AE --TERM still vetoes");
        assertNull(
                AdamSubclassDetector.detect(occds, List.of("USUBJID", "AESEQ", "AEDECOD", "MHSEQ")),
                "another domain's --SEQ");
        assertEquals(AdamSubclassDetector.ADVERSE_EVENT,
                AdamSubclassDetector.detect(occds,
                        List.of("USUBJID", "AESEQ", "AETERM", "AEDECOD", "FASEQ", "ASEQ",
                                "SRCSEQ")),
                "FA is an allowed input; ASEQ / SRCSEQ are no domain's --SEQ");
        assertEquals(List.of(AdamSubclassDetector.ADVERSE_EVENT),
                AdamSubclassDetector.resolve(occds, aeCe,
                        List.of(AdamSubclassDetector.ADVERSE_EVENT), true),
                "a declared def:SubClass is unaffected");
    }


    /**
     * Owner ruling SR3 (a) with T3 ({@code PLAN-occds-source-domain-reader-agreement}, 2026-10-31):
     * G-301's non-AE {@code --TERM} veto yields to {@code AESEQ} — the one AE {@code --SEQ} names
     * the dataset's domain (BD2 (a)), so a copied {@code CETERM} / {@code MHTERM} beside it leaves
     * the dataset ADVERSE EVENT. The other vetoes stand.
     */
    @Test
    void aCopiedForeignTermBesideAeseqIsNoVeto()
    {
        assertEquals(AdamSubclassDetector.ADVERSE_EVENT,
                AdamSubclassDetector.detect(OCCDS_SET,
                        List.of("USUBJID", "AESEQ", "AETERM", "AEDECOD", "CETERM")),
                "AESEQ + CETERM");
        assertEquals(AdamSubclassDetector.ADVERSE_EVENT,
                AdamSubclassDetector.detect(OCCDS_SET,
                        List.of("USUBJID", "AESEQ", "AETERM", "AEDECOD", "MHTERM")),
                "AESEQ + MHTERM");
        assertNull(
                AdamSubclassDetector.detect(OCCDS_SET,
                        List.of("USUBJID", "AESEQ", "AETERM", "AEDECOD", "CESEQ", "CETERM")),
                "control: Example 7 keeps CESEQ, another domain's --SEQ vetoes");
        assertNull(AdamSubclassDetector.detect(OCCDS_SET, List.of("USUBJID", "AETERM", "CETERM")),
                "control: no AESEQ, the --TERM veto stands");
        assertNull(
                AdamSubclassDetector.detect(OCCDS_SET,
                        List.of("USUBJID", "AESEQ", "AETERM", "SRCDOM", "CETERM")),
                "control: SRCDOM vetoes first");
    }


    /**
     * T5 of {@code PLAN-occds-source-domain-reader-agreement}: for an undeclared OCCDS dataset,
     * with {@code S = AdamSourceDomain.domainsOf(t)} — (I1) a detected ADVERSE EVENT implies
     * {@code S} is not multi-domain and names no domain but AE; (I2) {@code S} single {@code {AE}}
     * on a table carrying {@code AETERM} or {@code AEDECOD} implies ADVERSE EVENT. Asserted over
     * every subset of eleven columns (2 048 tables, {@code FATERM} in the alphabet guards T1's
     * {@code FASEQ}-only exemption). The one exemption is T4's residual — {@code AEDECOD} with a
     * {@code --TRT} and no {@code AETERM}, {@code AESEQ}, {@code SRCDOM}, foreign {@code --SEQ} or
     * non-AE {@code --TERM} (MED-1 (a) and LG2 (a) both rule it) — computed by its predicate, its
     * exact behaviour asserted per shape ({@code domainsOf} = the {@code --TRT} prefixes, the
     * detector ADVERSE EVENT) and its size pinned at 6, so a widened residual reds.
     */
    @Test
    void theTwoReadersAgreeOnEveryShapeOfTheColumnGrid()
    {
        List<String> alphabet = List.of("AESEQ", "AETERM", "AEDECOD", "FASEQ", "FATERM", "CESEQ",
                "CETERM", "CMSEQ", "CMTRT", "EXTRT", "SRCDOM");
        List<String> disagreements = new java.util.ArrayList<>();
        int residual = 0;
        for (int mask = 0; mask < 1 << alphabet.size(); mask++)
        {
            List<String> columns = new java.util.ArrayList<>();
            columns.add("USUBJID");
            for (int i = 0; i < alphabet.size(); i++)
            {
                if ((mask & (1 << i)) != 0)
                {
                    columns.add(alphabet.get(i));
                }
            }
            AdamSourceDomain.SourceDomains s = AdamSourceDomain.domainsOf(table("ADAE", columns));
            boolean adverseEvent = AdamSubclassDetector.ADVERSE_EVENT
                    .equals(AdamSubclassDetector.detect(OCCDS_SET, columns));
            if (isT4Residual(columns))
            {
                // the residual's exact behaviour: the --TRT prefixes are the domains here, ADVERSE
                // EVENT there
                residual++;
                Set<String> trt = new java.util.TreeSet<>();
                for (String c : columns)
                {
                    if (c.endsWith("TRT"))
                    {
                        trt.add(c.substring(0, 2));
                    }
                }
                assertEquals(trt, new java.util.TreeSet<>(s.domains()), columns.toString());
                assertEquals(trt.size() > 1, s.multi(), columns.toString());
                assertTrue(adverseEvent, columns + ": the detector says ADVERSE EVENT");
                continue;
            }
            boolean i1 = !adverseEvent || (!s.multi() && Set.of("AE").containsAll(s.domains()));
            boolean singleAe = !s.multi() && s.domains().equals(Set.of("AE"));
            boolean topic = columns.contains("AETERM") || columns.contains("AEDECOD");
            boolean i2 = !(singleAe && topic) || adverseEvent;
            if (!i1 || !i2)
            {
                disagreements.add(columns + " -> " + s.domains() + (s.multi() ? " multi" : "")
                        + ", detector " + (adverseEvent ? "ADVERSE EVENT" : "null"));
            }
        }
        assertEquals(List.of(), disagreements);
        assertEquals(6, residual, "T4's residual is exactly six shapes of the grid");
    }


    /** T4: AEDECOD + a --TRT, nothing that names AE or vetoes it. */
    private static boolean isT4Residual(List<String> columns)
    {
        return columns.contains("AEDECOD") && !columns.contains("AETERM")
                && !columns.contains("AESEQ") && !columns.contains("SRCDOM")
                && !columns.contains("CESEQ") && !columns.contains("CMSEQ")
                && !columns.contains("CETERM") && !columns.contains("FATERM")
                && (columns.contains("CMTRT") || columns.contains("EXTRT"));
    }


    /**
     * G-302 ({@code PLAN-corej-landing-engine-gaps}, owner ruling LG2 (a), 2026-10-27): an
     * UNDECLARED OCCDS dataset carrying an {@code SRCDOM} column is a multi-domain stack
     * (ADaMIG-OCCDS 1.1 Table 3.2.2.2: {@code SRCDOM} / {@code SRCSEQ} are "Not used" in SubClass
     * ADVERSE EVENT — "AESEQ is used rather than SRCDOM and SRCSEQ"; owner ruling BD2 (a): an
     * {@code SRCDOM} column is multi-domain evidence), so it is not SubClass ADVERSE EVENT.
     * {@code SRCSEQ} alone is no veto (G-301's arm above), and a declared {@code def:SubClass}
     * still wins. Red-first: at {@code c9cabda0} the three {@code SRCDOM} shapes detected ADVERSE
     * EVENT.
     */
    @Test
    void anUndeclaredSrcdomStackIsNotAdverseEvent()
    {
        List<String> residue = List.of("USUBJID", "SRCDOM", "SRCSEQ", "AETERM", "AEDECOD", "CMTRT",
                "CMDECOD");
        assertNull(AdamSubclassDetector.detect(OCCDS_SET, residue),
                "the measured residue: AE + CM stacked with SRCDOM / SRCSEQ, no CMSEQ");
        List<String> aeWithSrcdom = List.of("USUBJID", "AESEQ", "AETERM", "AEDECOD", "SRCDOM");
        assertNull(AdamSubclassDetector.detect(OCCDS_SET, aeWithSrcdom),
                "an SRCDOM column beside AE's own variables");
        assertNull(
                AdamSubclassDetector.detect(OCCDS_SET,
                        List.of("usubjid", "aeterm", "srcdom", "srcseq")),
                "letter case is ignored");
        assertEquals(AdamSubclassDetector.ADVERSE_EVENT, AdamSubclassDetector.detect(OCCDS_SET,
                List.of("USUBJID", "AESEQ", "AETERM", "AEDECOD", "FASEQ", "ASEQ", "SRCSEQ")),
                "G-301's arm: SRCSEQ without SRCDOM is no veto");
        assertEquals(List.of(AdamSubclassDetector.ADVERSE_EVENT),
                AdamSubclassDetector.resolve("ADAE", OCCDS_SET, aeWithSrcdom,
                        List.of(AdamSubclassDetector.ADVERSE_EVENT), true),
                "a declared def:SubClass ADVERSE EVENT still wins over the veto");
        assertEquals(List.of(),
                AdamSubclassDetector.resolve("ADAE", OCCDS_SET, aeWithSrcdom, List.of(), true),
                "undeclared: the tier chain answers nothing (no name tier for ADVERSE EVENT)");
    }


    /**
     * G-302, the consistency of the two column readers ({@code PLAN-corej-landing-engine-gaps}
     * §1.1, "the gate and the operation must not be able to disagree" — per component, no shared
     * hook): on every shape carrying an {@code SRCDOM} column {@link AdamSourceDomain#domainsOf}
     * reads multi-domain (BD2 (a)) and the subclass detector answers no ADVERSE EVENT; on the
     * AE-only shapes both read one domain, AE. Tables are the testkit's {@link MockTable}, built
     * the way {@code AdamSourceDomainTest} builds them.
     */
    @Test
    void theSourceDomainReadingAndTheSubclassVerdictAgreeOnSrcdomTables()
    {
        List<List<String>> srcdomShapes = List.of(
                // the corpus pin shape (COREJ-ADAM-0764 invalid_srcdom_present-ADAE)
                List.of("STUDYID", "USUBJID", "AESEQ", "AETERM", "AEDECOD", "AEBODSYS", "AESER",
                        "SRCDOM"),
                // the measured residue (JB-CAT: AE + CM with SRCDOM / SRCSEQ, CMTRT, no CMSEQ)
                List.of("USUBJID", "SRCDOM", "SRCSEQ", "AETERM", "AEDECOD", "CMTRT", "CMDECOD"),
                // ADaMIG-OCCDS Example 7's traceability pair on AE + CE
                List.of("USUBJID", "SRCDOM", "SRCSEQ", "AETERM", "CETERM"),
                // AE's own variables plus the pair
                List.of("USUBJID", "AESEQ", "AETERM", "AEDECOD", "SRCDOM", "SRCSEQ"));
        for (List<String> columns : srcdomShapes)
        {
            AdamSourceDomain.SourceDomains domains = AdamSourceDomain
                    .domainsOf(table("ADAE", columns));
            assertTrue(domains.multi(), "SRCDOM is multi-domain evidence (BD2 (a)): " + columns);
            assertNotEquals(AdamSubclassDetector.ADVERSE_EVENT,
                    AdamSubclassDetector.detect(OCCDS_SET, columns),
                    "a multi-domain SRCDOM stack is not ADVERSE EVENT: " + columns);
        }
        List<List<String>> aeOnlyShapes = List.of(
                List.of("STUDYID", "USUBJID", "AESEQ", "AETERM", "AEDECOD", "AESER"),
                List.of("USUBJID", "AESEQ", "AETERM", "AEDECOD", "SRCSEQ", "ASEQ"),
                // the three shapes of FA-SOURCE-DOMAIN-DIVERGENCE (SR1, SR2, SR3)
                List.of("USUBJID", "AESEQ", "AETERM", "AEDECOD", "FASEQ"),
                List.of("USUBJID", "AETERM", "AEDECOD", "CMTRT"),
                List.of("USUBJID", "AESEQ", "AETERM", "AEDECOD", "CETERM"));
        for (List<String> columns : aeOnlyShapes)
        {
            AdamSourceDomain.SourceDomains domains = AdamSourceDomain
                    .domainsOf(table("ADAE", columns));
            assertFalse(domains.multi(), "AE alone: " + columns);
            assertEquals(Set.of("AE"), domains.domains(), columns.toString());
            assertEquals(AdamSubclassDetector.ADVERSE_EVENT,
                    AdamSubclassDetector.detect(OCCDS_SET, columns), columns.toString());
        }
    }


    private static IDataTable table(String name, List<String> columns)
    {
        MockTable b = MockTable.of();
        for (String column : columns)
        {
            b.col(column, "x");
        }
        return b.name(name).build();
    }


    @Test
    void resolve_defineFirstPrecedence()
    {
        // defineFirst=true: recognised declared tokens win (unrecognised are dropped).
        assertEquals(List.of(AdamSubclassDetector.TIME_TO_EVENT),
                AdamSubclassDetector.resolve(BDS_SET, List.of("PARAMCD", "AVAL"),
                        List.of("Time-To-Event".toUpperCase(java.util.Locale.ROOT), "BOGUS"),
                        true));
        // defineFirst=false: the heuristic decides when it finds something …
        assertEquals(List.of(AdamSubclassDetector.TIME_TO_EVENT),
                AdamSubclassDetector.resolve(BDS_SET, List.of("PARAMCD", "AVAL", "CNSR"),
                        List.of(AdamSubclassDetector.ADVERSE_EVENT), false));
        // … and the declaration fills in when the heuristic yields nothing.
        assertEquals(List.of(AdamSubclassDetector.NON_COMPARTMENTAL_ANALYSIS),
                AdamSubclassDetector.resolve(BDS_SET, List.of("PARAMCD", "AVAL"),
                        List.of(AdamSubclassDetector.NON_COMPARTMENTAL_ANALYSIS), false));
        // Multiple recognised declarations survive as a set, in order, deduplicated (defineFirst).
        // ⚠ Both tokens must be applicable to the DETECTED structure: since the plan's Phase 4 a
        // declaration is validated against it and dropped with a WARN otherwise. This case used to
        // read ["ADVERSE EVENT", "TIME-TO-EVENT", "ADVERSE EVENT"] on a BDS structure set — an
        // occurrence subclass on a basic-data-structure dataset, which the declared tier now
        // refuses (see AdamSubclassSupertypeTest).
        assertEquals(
                List.of(AdamSubclassDetector.TIME_TO_EVENT,
                        AdamSubclassDetector.NON_COMPARTMENTAL_ANALYSIS),
                AdamSubclassDetector.resolve(BDS_SET, List.of(),
                        List.of("TIME-TO-EVENT", "NON-COMPARTMENTAL ANALYSIS", "TIME-TO-EVENT"),
                        true));
        // Nothing declared, nothing detected: empty.
        assertEquals(List.of(),
                AdamSubclassDetector.resolve(BDS_SET, List.of("PARAMCD"), List.of(), true));
        // Fix #140: a define-declared subclass is how a dataset the heuristic cannot reach (e.g.
        // ADPPT, which carries no NONMEM columns) still satisfies a Subclasses-scoped rule.
        assertEquals(List.of(AdamSubclassDetector.POPULATION_PHARMACOKINETIC_ANALYSIS),
                AdamSubclassDetector.resolve(BDS_SET, List.of("PARAMCD", "AVAL"),
                        List.of(AdamSubclassDetector.POPULATION_PHARMACOKINETIC_ANALYSIS), false));
    }

    // ---- Fix #154: the last-resort dataset-name tier -----------------------------


    @Test
    void detectByName_popPkAndNca_requireBds()
    {
        for (String name : List.of("ADPPK", "ADPPK01", "adppt", "ADPPT ", "ADPOPPK"))
        {
            assertEquals(AdamSubclassDetector.POPULATION_PHARMACOKINETIC_ANALYSIS,
                    AdamSubclassDetector.detectByName(name, BDS_SET), name);
        }
        assertEquals(AdamSubclassDetector.NON_COMPARTMENTAL_ANALYSIS,
                AdamSubclassDetector.detectByName("ADNCA01", BDS_SET));
        // Not BDS ⇒ no name hit, however suggestive the name.
        assertNull(AdamSubclassDetector.detectByName("ADPPK", OCCDS_SET));
        assertNull(AdamSubclassDetector.detectByName("ADPPK", OTHER_SET));
        assertNull(AdamSubclassDetector.detectByName("ADPPK", NO_STRUCTURE));
        // Names outside both prefix sets, and a null name.
        assertNull(AdamSubclassDetector.detectByName("ADPK01", BDS_SET));
        assertNull(AdamSubclassDetector.detectByName("ADLBC", BDS_SET));
        assertNull(AdamSubclassDetector.detectByName(null, BDS_SET));
    }


    /**
     * ⚠ The load-bearing ordering constraint. {@code ADPPK} datasets routinely carry the
     * relative-time columns too, so a name tier ABOVE the columns would flip an {@code ADPPK}-named
     * NCA dataset into popPK and cost it its own rules. Note the columns here are the NCA signature
     * <em>without</em> a NONMEM control column, so the popPK column tier cannot claim it either —
     * only the tier under test can decide the verdict.
     */
    @Test
    void resolve_nameTierSitsBelowTheColumns()
    {
        List<String> ncaColumns = List.of("PARAMCD", "AVAL", "NFRLT", "AFRLT");
        // The name says popPK …
        assertEquals(AdamSubclassDetector.POPULATION_PHARMACOKINETIC_ANALYSIS,
                AdamSubclassDetector.detectByName("ADPPK", BDS_SET));
        // … the columns say NCA, and the columns win.
        assertEquals(List.of(AdamSubclassDetector.NON_COMPARTMENTAL_ANALYSIS),
                AdamSubclassDetector.resolve("ADPPK", BDS_SET, ncaColumns, List.of(), true));
    }


    /**
     * ⚠ And below the declaration, in BOTH preference modes: the name is local-only evidence, used
     * when neither Define-XML nor the metadata library has anything to say.
     */
    @Test
    void resolve_nameTierSitsBelowTheDeclaration()
    {
        List<String> silentColumns = List.of("PARAMCD", "AVAL");
        List<String> declaredNca = List.of(AdamSubclassDetector.NON_COMPARTMENTAL_ANALYSIS);

        assertEquals(declaredNca,
                AdamSubclassDetector.resolve("ADPPK", BDS_SET, silentColumns, declaredNca, true));
        assertEquals(declaredNca,
                AdamSubclassDetector.resolve("ADPPK", BDS_SET, silentColumns, declaredNca, false));
        // Nothing declared at all ⇒ the name tier is finally reached.
        assertEquals(List.of(AdamSubclassDetector.POPULATION_PHARMACOKINETIC_ANALYSIS),
                AdamSubclassDetector.resolve("ADPPK", BDS_SET, silentColumns, List.of(), true));
        // An unrecognised declaration is not a declaration — the name tier still applies.
        assertEquals(List.of(AdamSubclassDetector.POPULATION_PHARMACOKINETIC_ANALYSIS),
                AdamSubclassDetector.resolve("ADPPK", BDS_SET, silentColumns, List.of("BOGUS"),
                        true));
    }


    /**
     * Fix #154 must not change the four-argument overload the parity harness ({@code SpecRunner})
     * calls — it passes no dataset name, so the name tier is off and both lanes still see the same
     * evidence.
     */
    @Test
    void resolve_fourArgOverload_hasNoNameTier()
    {
        assertEquals(List.of(),
                AdamSubclassDetector.resolve(BDS_SET, List.of("PARAMCD", "AVAL"), List.of(), true));
        assertNull(AdamSubclassDetector.detect(BDS_SET, List.of("PARAMCD", "AVAL")));
    }


    @Test
    void noSubclass_isNull()
    {
        assertNull(AdamSubclassDetector.detect(BDS_SET, List.of("PARAMCD", "AVAL")));
        assertNull(AdamSubclassDetector.detect(ADSL_SET, List.of("STUDYID", "USUBJID")));
        assertNull(AdamSubclassDetector.detect(NO_STRUCTURE, null));
    }

}
