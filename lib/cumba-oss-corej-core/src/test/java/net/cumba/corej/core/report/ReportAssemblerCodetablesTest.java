package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.exec.CodetableAnswer;
import net.cumba.corej.core.report.ReportAssembler.Conformance;
import net.cumba.datatable.report.SkippedRuleEntry;
import net.cumba.datatable.report.ValidationReport;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-corej-engine-sdtm-increment-gaps} G-350 V3 (U2-29): the report header carries ONE
 * {@code Codetables} entry when at least one rule SKIPped for the store's codetable state (ENG-D23
 * arms 1, 2 and 3), naming the state and its remedy once however many rules took it; the per-rule
 * SKIPPED reasons stay; a run that needed no codetable — or whose codetable SKIPs are not a store
 * state (arms 4–6: the bound CT, the sheet, the codelist) — gains no key.
 */
class ReportAssemblerCodetablesTest
{

    private static final String PREFIX = "Rule skipped — codetable_terms: ";

    @Test
    void notSeededIsWrittenOnceForEveryRuleThatTookIt()
    {
        Map<String, Object> m = header(PREFIX + CodetableAnswer.NOT_SEEDED,
                PREFIX + CodetableAnswer.NOT_SEEDED, "domain EX not in Scope.Domains.Include [AE]");
        assertEquals(CodetableAnswer.NOT_SEEDED, m.get("Codetables"));
    }


    /**
     * {@code PLAN-engine-corpus-unowned-gaps} UG-4 (F4-6): the newer-build reason is a store state
     * too — the header names it up to its closing parenthesis (both revisions), never the clause
     * after it; without the arm the header was absent while the rules SKIPped.
     */
    @Test
    void aPartOfANewerBuildIsNamedWithBothRevisions()
    {
        String reason = CodetableAnswer.NEWER_READER + "2 > 1), which this build cannot read";
        Map<String, Object> m = header(PREFIX + reason, PREFIX + reason);
        assertEquals(CodetableAnswer.NEWER_READER + "2 > 1)", m.get("Codetables"));
        // with another arm, in first-seen order
        assertEquals(CodetableAnswer.NEWER_READER + "2 > 1); " + CodetableAnswer.NO_EDITION + "DD",
                header(PREFIX + reason, PREFIX + CodetableAnswer.NO_EDITION + "DD")
                        .get("Codetables"));
    }


    @Test
    void outdatedAndAMissingEditionAreJoinedInFirstSeenOrder()
    {
        Map<String, Object> m = header(PREFIX + CodetableAnswer.OUTDATED,
                PREFIX + CodetableAnswer.NO_EDITION + "ONCOLOGY",
                PREFIX + CodetableAnswer.NO_EDITION + "ONCOLOGY",
                PREFIX + CodetableAnswer.NO_EDITION + "DD");
        assertEquals(CodetableAnswer.OUTDATED + "; " + CodetableAnswer.NO_EDITION + "ONCOLOGY; "
                + CodetableAnswer.NO_EDITION + "DD", m.get("Codetables"));
    }


    @Test
    void noCodetableSkipAndTheNonStoreArmsGainNoKey()
    {
        assertFalse(header().containsKey("Codetables"));
        assertFalse(
                header("domain EX not in Scope.Domains.Include [AE]").containsKey("Codetables"));
        // arm 4 and arm 6 name the bound CT, not the store's state
        assertFalse(header(
                PREFIX + "no edition of codetable DD is dated on or before the bound CT"
                        + " sdtmct-2022-03-25 (seeded: DD@2023-06-30)",
                PREFIX + "codelist C66742 paired by codetable DD@2023-06-30 is not in the bound CT"
                        + " sdtmct-2026-03-27").containsKey("Codetables"));
    }


    @Test
    void aMultiLevelMessageGivesOnlyItsCodetableClausesState()
    {
        // review REV-A L4: an EXECUTED multi-level rule names each skipped level; the header takes
        // the arm's state and the codetable id, never the clauses that follow it
        String levels = "Rule executed; check level WARNING skipped — codetable_terms: "
                + CodetableAnswer.NO_EDITION + "DD; check level NOTICE skipped — the external"
                + " dictionary returned no data for x";
        assertEquals(CodetableAnswer.NO_EDITION + "DD", header(levels).get("Codetables"));
        // an arm's words without the function's lead are another function's text
        assertFalse(header("Rule skipped — library returned no data for f ("
                + CodetableAnswer.NOT_SEEDED + ")").containsKey("Codetables"));
        String two = "Rule executed; check level WARNING skipped — codetable_terms: "
                + CodetableAnswer.OUTDATED + "; check level NOTICE skipped — codetable_terms: "
                + CodetableAnswer.NOT_SEEDED;
        assertEquals(CodetableAnswer.OUTDATED + "; " + CodetableAnswer.NOT_SEEDED,
                header(two).get("Codetables"));
    }


    private static Map<String, Object> header(String... aReasons)
    {
        List<SkippedRuleEntry> skipped = new ArrayList<>();
        for (String reason : aReasons)
        {
            skipped.add(SkippedRuleEntry.builder().coreId("CORE-" + skipped.size()).dataset("DD")
                    .reason(reason).build());
        }
        Map<String, Object> export = new ReportAssembler()
                .report(ValidationReport.builder().members(List.of()).skippedRules(skipped).build())
                .conformance(Conformance.builder().standard("sdtmig").build()).sections()
                .toExportDocument();
        @SuppressWarnings("unchecked")
        Map<String, Object> conformance = (Map<String, Object>) export.get("Conformance_Details");
        assertNotNull(conformance);
        return conformance;
    }
}
