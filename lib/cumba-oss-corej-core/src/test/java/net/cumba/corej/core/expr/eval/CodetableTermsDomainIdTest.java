package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.cumba.cdisc.metadata.store.CodetableEdition;
import net.cumba.cdisc.metadata.store.CodetablePairing;
import net.cumba.cdisc.metadata.store.CodetableRole;
import net.cumba.cdisc.metadata.store.CodetableSheet;
import net.cumba.cdisc.metadata.store.CodetableSource;
import net.cumba.cdisc.metadata.store.StoredCodelist;
import net.cumba.cdisc.metadata.store.StoredCodetables;
import net.cumba.cdisc.metadata.store.StoredCtPackage;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredTerm;
import net.cumba.cdisc.metadata.store.seed.codetable.CodetableFolderReader;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.CodetableTerms;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.ProviderSkipCause;
import net.cumba.corej.core.exec.RealTables;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleRunnerCalls;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.study.CdiscLibraryMetadataLibrary;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code codetable_terms(codetable=ds_domain(), …)} — {@code PLAN-feature-corej-own-domain-in-
 * cross-dataset-filters} OD-Q3 (a): the codetable id taken from the evaluated dataset's domain, so
 * one rule scoped to {@code [SC, RP, DD]} reads each dataset's own codetable (the merge of
 * {@code COREJ-SDTM-3020} / {@code -3021} / {@code -3118}). ENG-D19's load-time closure is kept:
 * the rule's {@code Scope.Domains.Include} must be a finite list of {@code CodetableIds.KNOWN}, so
 * a domain without a codetable cannot load, exactly as a literal outside the list cannot.
 *
 * <p>
 * Red first: before the change every {@code codetable=ds_domain()} load was refused ("takes a
 * static string literal"). The three codetables below pair the SAME key value {@code XXTEST2} with
 * three different terms, so a run that read another dataset's table gives a different verdict.
 * </p>
 */
class CodetableTermsDomainIdTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final StoredCtPackage CT = new StoredCtPackage("sdtmct-2026-03-27",
            List.of(codelist("NY", "C66742", term("N", "C49487"), term("Y", "C49488"),
                    term("U", "C17998")),
                    codelist("AGEU", "C66781", term("YEARS", "C29848"), term("DAYS", "C25301"))));

    /** The merged survivor's binding, domain-neutral. */
    private static final String OWN = "codetable_terms(codetable=ds_domain(), key=--TESTCD)";

    private static final String CHECK = "count($t) > 0 and not empty(--STRESC)"
            + " and --STRESC not in $t";

    // -----------------------------------------------------------------------
    // the run: each dataset reads its own codetable
    // -----------------------------------------------------------------------

    @Test
    void aSingleDomainRuleReadsThatDomainsCodetable() throws Exception
    {
        Rule rule = load(List.of("SC"), OWN, CHECK);
        assertNull(rule.getLoadError(), rule.getLoadError());
        // SC pairs XXTEST2 with YEARS only: Y fires, YEARS does not, an unpaired test is silent
        IDataTable sc = findings("SC", "SC", "Y", "YEARS", "Y");
        assertEquals(List.of(1L), firing(rule, sc, "SC"));
    }


    @Test
    void aMultiDomainRuleReadsEachDatasetsOwnCodetable() throws Exception
    {
        Rule rule = load(List.of("SC", "RP", "DD"), OWN, CHECK);
        assertNull(rule.getLoadError(), rule.getLoadError());
        // the same rows, three datasets, three verdicts: SC allows YEARS, RP allows U, DD allows
        // N / Y — row 1 (Y) fires in SC and RP, row 2 (YEARS) in RP and DD, row 3 (unpaired) never
        assertEquals(List.of(1L), firing(rule, findings("SC", "SC", "Y", "YEARS", "Y"), "SC"));
        assertEquals(List.of(1L, 2L), firing(rule, findings("RP", "RP", "Y", "YEARS", "Y"), "RP"));
        assertEquals(List.of(2L), firing(rule, findings("DD", "DD", "Y", "YEARS", "Y"), "DD"));
        // control: the literal spelling of each member gives the same rows (the merge is a re-key)
        for (String domain : List.of("SC", "RP", "DD"))
        {
            Rule literal = load(List.of(domain),
                    "codetable_terms(codetable=\"" + domain + "\", key=--TESTCD)", CHECK);
            assertNull(literal.getLoadError(), literal.getLoadError());
            assertEquals(firing(rule, findings(domain, domain, "Y", "YEARS", "Y"), domain),
                    firing(literal, findings(domain, domain, "Y", "YEARS", "Y"), domain), domain);
        }
    }


    @Test
    void aSplitDatasetReadsItsParentDomainsCodetable() throws Exception
    {
        // SDTMIG 3.4 §4.1.7: a split SCAB with DOMAIN = SC is SC — ds_domain() answers SC, the
        // scope matches it as SC, and the SC codetable is read
        Rule rule = load(List.of("SC", "RP"), OWN, CHECK);
        assertNull(rule.getLoadError(), rule.getLoadError());
        assertEquals(List.of(1L), firing(rule, findings("SCAB", "SC", "Y", "YEARS", "Y"), "SC"));
    }


    @Test
    void theInlineSpellingIsTheSameCall() throws Exception
    {
        Rule rule = load(List.of("RP"), null,
                "count(" + OWN + ") > 0 and not empty(--STRESC)" + " and --STRESC not in " + OWN);
        assertNull(rule.getLoadError(), rule.getLoadError());
        assertEquals(List.of(1L, 2L), firing(rule, findings("RP", "RP", "Y", "YEARS", "Y"), "RP"));
    }


    @Test
    void anUnservableCodetableStillSkipsTheRule() throws Exception
    {
        Rule rule = load(List.of("SC"), OWN, CHECK);
        RuleExecutionResult r = RuleRunnerCalls.execute(rule, findings("SC", "SC", "Y"), _ -> null,
                "SC", provider(StoredCodetables.notSeeded()));
        assertTrue(r.isSkipped(), r.getStatusMessage());
    }


    /**
     * The run-time id outside {@code CodetableIds.KNOWN}: SKIPPED with the reason, never an empty
     * pass and never a provider call with an unknown id. Reachable through the loader too (review
     * RV-OD1 L1): the scope admits a dataset by its member NAME, while the id is its DOMAIN cell.
     */
    @Test
    void aDomainWithoutACodetableSkipsAtRun()
    {
        IDataTable ae = findings("AE", "AE", "Y");
        EvalRun run = EvalRun.fullRange(EvaluationContext.builder().table(ae)
                .libraryProvider(provider(seeded())).domainName("AE").build());
        UnusableProviderAnswerException e = assertThrows(UnusableProviderAnswerException.class,
                () -> CodetableTerms.ownDomainId(run));
        assertTrue(String.valueOf(e.getMessage()).contains("AE"), e.getMessage());
        assertEquals(ProviderSkipCause.INPUT_UNRESOLVED, e.skipCause());
        // a known domain answers itself, upper-cased as the scope matches it
        IDataTable rp = findings("rp", "rp", "Y");
        assertEquals("RP", CodetableTerms.ownDomainId(EvalRun.fullRange(EvaluationContext.builder()
                .table(rp).libraryProvider(provider(seeded())).domainName("rp").build())));
    }


    /**
     * RV-OD1 L1 / L2 / L3: the scope admits a member by its NAME ({@code ScopeMatcher}: the member
     * name, or a split's base), while the id is the dataset's domain as {@code ds_domain()} reads
     * it ({@code DatasetIdentity.scopeBase}, the DOMAIN cell). An SC-named table whose DOMAIN says
     * AE names no codetable; one whose DOMAIN says RP would read the RP codetable although the
     * rule's scope ([SC]) never named RP. Both SKIP, naming the domain read: the id must be in the
     * rule's Include. The identity read is the scope base, not the name: a member named QZMEMBER
     * whose DOMAIN says SC (admitted as a split by its base) reads the SC codetable.
     */
    @Test
    void aDomainOutsideTheRulesIncludeSkips() throws Exception
    {
        Rule rule = load(List.of("SC"), OWN, CHECK);
        assertNull(rule.getLoadError(), rule.getLoadError());
        RuleExecutionResult ae = RuleRunnerCalls.execute(rule, findings("SC", "AE", "Y", "YEARS"),
                _ -> null, "SC", provider(seeded()));
        assertTrue(ae.isSkipped(), ae.getStatusMessage());
        assertTrue(String.valueOf(ae.getStatusMessage()).contains("\"AE\""), ae.getStatusMessage());
        // an RP DOMAIN under an SC name: the scope base is RP (the identity ds_domain() reads, not
        // the name SC) - and RP is outside the rule's Include, so the run SKIPs, naming both
        IDataTable rpInSc = RealTables.of("SC").str("DOMAIN", "RP", "RP")
                .str("RPTESTCD", "XXTEST2", "XXTEST2").str("RPSTRESC", "Y", "U").build();
        RuleExecutionResult rp = RuleRunnerCalls.execute(rule, rpInSc, _ -> null, "SC",
                provider(seeded()));
        assertTrue(rp.isSkipped(), rp.getStatusMessage());
        String reason = String.valueOf(rp.getStatusMessage());
        assertTrue(reason.contains("\"RP\"") && reason.contains("SC"), reason);
        // the identity is the scope base: an arbitrarily named member declaring SC reads SC
        assertEquals(List.of(1L), firing(rule, findings("QZMEMBER", "SC", "Y", "YEARS"), "SC"));
        // control: the same rows under the RP name read the RP codetable (U allowed, Y fires)
        IDataTable rpTable = RealTables.of("RP").str("DOMAIN", "RP", "RP")
                .str("RPTESTCD", "XXTEST2", "XXTEST2").str("RPSTRESC", "Y", "U").build();
        Rule rpRule = load(List.of("RP"), OWN, CHECK);
        assertEquals(List.of(1L), firing(rpRule, rpTable, "RP"));
    }


    /**
     * CL-OD L1: a grouped reader's {@code filter=} (and its computed target) runs in a fresh
     * context ({@code GroupedAggregate.targetContext} / {@code tableContext}, shared by
     * {@code distinct}, {@code sequence} and {@code read_value}); the rule's Include must reach it,
     * or a {@code codetable=ds_domain()} read there escapes the Include check — an SC-named table
     * whose DOMAIN says RP read the RP codetable under {@code [SC]}. Red before the fresh contexts
     * copied {@code scopeDomainsInclude}.
     */
    @Test
    void theIncludeReachesAGroupedReadersFilter() throws Exception
    {
        Rule rule = load(List.of("SC"),
                "record_count(filter=(count(codetable_terms(codetable=ds_domain(), key=--TESTCD)) > 0))",
                "$t > 0");
        assertNull(rule.getLoadError(), rule.getLoadError());
        IDataTable rpInSc = RealTables.of("SC").str("DOMAIN", "RP", "RP")
                .str("RPTESTCD", "XXTEST2", "XXTEST2").str("RPSTRESC", "Y", "U").build();
        RuleExecutionResult r = RuleRunnerCalls.execute(rule, rpInSc, _ -> null, "SC",
                provider(seeded()));
        assertTrue(r.isSkipped(), r.getStatusMessage());
        assertTrue(String.valueOf(r.getStatusMessage()).contains("\"RP\""), r.getStatusMessage());
        // control: on a member the Include names, the same shape reads its codetable and fires
        RuleExecutionResult sc = RuleRunnerCalls.execute(rule, findings("SC", "SC", "Y", "YEARS"),
                _ -> null, "SC", provider(seeded()));
        assertFalse(sc.isSkipped(), sc.getStatusMessage());
        assertTrue(sc.getViolationCount() > 0, "the SC control fires");
    }


    /**
     * RV-OD1 M1: a {@code Match_Datasets} Filter is evaluated over the PARTNER's rows, so
     * {@code codetable=ds_domain()} there would read the partner's domain, outside the scope the
     * load gate holds: refused at load, as a dictionary call in a Filter is. A literal id there is
     * unchanged.
     */
    @Test
    void theOwnDomainIdInAMatchDatasetsFilterIsALoadError() throws Exception
    {
        String error = loadWithFilter(
                "count(codetable_terms(codetable=ds_domain(), key=SCTESTCD)) > 0").getLoadError();
        assertNotNull(error, "a Filter reading codetable=ds_domain() must not load");
        assertTrue(error.contains("codetable=ds_domain()") && error.contains("Filter")
                && error.contains("'SC'"), error);
        String literal = String.valueOf(
                loadWithFilter("count(codetable_terms(codetable=\"SC\", key=SCTESTCD)) > 0")
                        .getLoadError());
        assertFalse(literal.contains("codetable=ds_domain()"), literal);
    }

    // -----------------------------------------------------------------------
    // the load gate
    // -----------------------------------------------------------------------


    @Test
    void theScopeMustBeAFiniteListOfCodetableIds() throws Exception
    {
        assertNull(load(List.of("SC", "RP", "DD"), OWN, CHECK).getLoadError());
        assertLoadError(load(List.of("ALL"), OWN, CHECK), "codetable=ds_domain()", "ALL",
                "Scope.Domains.Include");
        assertLoadError(load(List.of("SC", "AE"), OWN, CHECK), "codetable=ds_domain()", "AE");
        assertLoadError(load(List.of("SC", "--"), OWN, CHECK), "codetable=ds_domain()", "--");
        // no Scope at all is the widest scope there is
        assertLoadError(load(null, OWN, CHECK), "codetable=ds_domain()", "Scope.Domains.Include");
        // the inline spelling is gated the same way
        assertLoadError(load(List.of("ALL"), null, "count(" + OWN + ") > 0"),
                "codetable=ds_domain()", "ALL");
    }


    @Test
    void onlyThatExactSpellingIsAdmitted() throws Exception
    {
        // a literal id is unchanged, whatever the scope
        assertNull(load(List.of("ALL"), "codetable_terms(codetable=\"DD\", key=DDTESTCD)", CHECK)
                .getLoadError());
        assertLoadError(
                load(List.of("ALL"), "codetable_terms(codetable=\"XX\", key=DDTESTCD)", CHECK),
                "codetable", "\"XX\"");
        // nothing computed beyond ds_domain(): a named read, another accessor, a column
        for (String spelling : List.of("ds_domain(\"SC\", \"DATA\")", "ds_name()", "DOMAIN",
                "concat(ds_domain(), \"\")"))
        {
            assertLoadError(load(List.of("SC"),
                    "codetable_terms(codetable=" + spelling + ", key=--TESTCD)", CHECK),
                    "codetable", "static string literal");
        }
    }

    // -----------------------------------------------------------------------
    // helpers
    // -----------------------------------------------------------------------


    private static IDataTable findings(String aName, String aDomain, String... aResults)
    {
        String prefix = aDomain.toUpperCase(java.util.Locale.ROOT);
        String[] domains = new String[aResults.length];
        String[] tests = new String[aResults.length];
        for (int i = 0; i < aResults.length; i++)
        {
            domains[i] = aDomain;
            tests[i] = i < 2 ? "XXTEST2" : "XXTEST9";
        }
        return RealTables.of(aName).str("DOMAIN", domains).str(prefix + "TESTCD", tests)
                .str(prefix + "STRESC", aResults).build();
    }


    private static List<Long> firing(Rule aRule, IDataTable aTable, String aDomain)
    {
        RuleExecutionResult r = RuleRunnerCalls.execute(aRule, aTable, _ -> null, aDomain,
                provider(seeded()));
        assertFalse(r.isSkipped(), r.getStatusMessage());
        assertNull(aRule.getLoadError(), aRule.getLoadError());
        List<Long> rows = new ArrayList<>();
        r.getViolations().forEach(v -> rows.add(v.getRowNumber()));
        return rows;
    }


    /** SC pairs XXTEST2 with YEARS, RP with U, DD with N and Y — one key, three answers. */
    private static StoredCodetables seeded()
    {
        return new StoredCodetables.Seeded(CodetableFolderReader.REVISION,
                List.of(edition("SC", "AGEU", "C66781", "C29848", "YEARS"),
                        edition("RP", "NY", "C66742", "C17998", "U"),
                        new CodetableEdition("DD", "2023-06-30",
                                List.of(new CodetableSheet("DD_Codetable_Mapping_2023-06-30", "DD",
                                        List.of("DDTESTCD"), "2023-06-30",
                                        List.of(pairing("NY", "C66742", "C49487", "N"),
                                                pairing("NY", "C66742", "C49488", "Y")))))),
                List.of(new CodetableSource("SC_Codetable_Mapping_2023-06-30.xlsx", "a".repeat(64)),
                        new CodetableSource("RP_Codetable_Mapping_2023-06-30.xlsx", "b".repeat(64)),
                        new CodetableSource("DD_Codetable_Mapping_2023-06-30.xlsx",
                                "c".repeat(64))));
    }


    private static CodetableEdition edition(String aId, String aCodelist, String aCodelistCode,
            String aTermCode, String aTerm)
    {
        return new CodetableEdition(aId, "2023-06-30",
                List.of(new CodetableSheet(aId + "_Codetable_Mapping_2023-06-30", aId,
                        List.of(aId + "TESTCD"), "2023-06-30",
                        List.of(pairing(aCodelist, aCodelistCode, aTermCode, aTerm)))));
    }


    private static CodetablePairing pairing(String aCodelist, String aCodelistCode,
            String aTermCode, String aTerm)
    {
        return new CodetablePairing(List.of("XXTEST2"), aCodelistCode, aCodelist, aTermCode, aTerm,
                CodetableRole.RESULT);
    }


    private static MetadataProvider provider(StoredCodetables aPart)
    {
        StoredProduct ig = StoredProduct.builder().key("standards/sdtmig/3-4").name("SDTMIG")
                .version("3-4").build();
        CdiscLibraryMetadataLibrary library = CdiscLibraryMetadataLibrary.fromStoredSdtm("sdtmig",
                "3-4", ig, List.of(CT), List.of());
        return MetadataLibraryProvider
                .forStoredSdtm(library, ig, null, "sdtmig", "3-4", CT.id(), CT, null)
                .withCodetables(aPart, CT.id());
    }


    private static Rule load(@Nullable List<String> aInclude, @Nullable String aBinding,
            String aCheck)
        throws Exception
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "CODETABLE-OWN"));
        if (aInclude != null)
        {
            rule.put("Scope", Map.of("Domains", Map.of("Include", aInclude)));
        }
        if (aBinding != null)
        {
            rule.put("Bindings", List.of(Map.of("name", "$t", "expression", aBinding)));
        }
        rule.put("Check", Map.of("expression", aCheck));
        rule.put("Outcome", Map.of("Message", "m"));
        String json = MAPPER.writeValueAsString(Map.of("rules", Map.of("x", rule)));
        return Objects.requireNonNull(RulePackageLoader.loadFromString(json).getRules().get("x"));
    }


    /** A DM-scoped rule left-joining SC with the given Filter on the SC entry. */
    private static Rule loadWithFilter(String aFilter) throws Exception
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "CODETABLE-FILTER"));
        rule.put("Scope", Map.of("Domains", Map.of("Include", List.of("SC"))));
        rule.put("Check", Map.of("expression", "not empty(SC.SCSTRESC)"));
        rule.put("Outcome", Map.of("Message", "m"));
        rule.put("Requirements", Map.of("Variables", Map.of("All", List.of("USUBJID"),
                "All_Or_None", List.of(List.of("USUBJID", "SC.USUBJID")))));
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("Name", "SC");
        entry.put("Keys", List.of("USUBJID"));
        entry.put("Join_Type", "left");
        entry.put("Filter", aFilter);
        rule.put("Match_Datasets", List.of(entry));
        String json = MAPPER.writeValueAsString(Map.of("rules", Map.of("x", rule)));
        return Objects.requireNonNull(RulePackageLoader.loadFromString(json).getRules().get("x"));
    }


    private static void assertLoadError(Rule aRule, String... aFragments)
    {
        String error = aRule.getLoadError();
        assertNotNull(error, "must be a load error");
        for (String fragment : aFragments)
        {
            assertTrue(error.contains(fragment), error + " // missing " + fragment);
        }
    }


    private static StoredCodelist codelist(String aSubmissionValue, String aConceptId,
            StoredTerm... aTerms)
    {
        return new StoredCodelist(aSubmissionValue, aConceptId, aSubmissionValue,
                aSubmissionValue + " (preferred)", null, null, false, List.of(aTerms));
    }


    private static StoredTerm term(String aSubmissionValue, String aConceptId)
    {
        return new StoredTerm(aSubmissionValue, aConceptId, aSubmissionValue + " (preferred)", null,
                null);
    }
}
