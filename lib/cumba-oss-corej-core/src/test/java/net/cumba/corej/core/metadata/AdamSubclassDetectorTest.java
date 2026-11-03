package net.cumba.corej.core.metadata;

import static net.cumba.cdisc.metadata.store.standards.AdamDataStructureDetector.BDS;
import static net.cumba.cdisc.metadata.store.standards.AdamDataStructureDetector.OCCDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import net.cumba.cdisc.metadata.store.standards.AdamSubclassDetector;
import net.cumba.corej.core.exec.AdamSourceDomain;
import net.cumba.corej.core.exec.DefineFirstPreference;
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
        String saved = System.getProperty(DefineFirstPreference.PROPERTY);
        try
        {
            System.clearProperty(DefineFirstPreference.PROPERTY);
            assertTrue(DefineFirstPreference.get(),
                    "Fix #154: define-first is the DEFAULT — the whole reachability argument"
                            + " rests on it");
            assertEquals(declaredNca,
                    AdamSubclassDetector.resolve("ADNCA", BDS_SET, ambiguous, declaredNca,
                            DefineFirstPreference.get()),
                    "tier 1 wins outright: the column ambiguity never gets to decide");
        }
        finally
        {
            if (saved == null)
            {
                System.clearProperty(DefineFirstPreference.PROPERTY);
            }
            else
            {
                System.setProperty(DefineFirstPreference.PROPERTY, saved);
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

}
