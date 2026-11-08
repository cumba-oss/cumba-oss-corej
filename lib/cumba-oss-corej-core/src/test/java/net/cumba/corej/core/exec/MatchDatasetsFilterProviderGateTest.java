package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-corej-engine-pack-l-gaps} T2fix3: a provider-needing call inside a
 * {@code Match_Datasets} Filter is gated exactly like the same call in the Check.
 *
 * <p>
 * The loader injected its availability gate ({@code library_available()}) only for the Check's
 * calls, and the Precondition that carries it is evaluated after the merged view — so a Filter's
 * call was gated by nothing but the read itself. {@code MatchFilter.mask} evaluates the Filter
 * while the view is built, and its {@code and} short-circuits: with no row reaching the call the
 * rule read "EXECUTED, 0 findings", with one it SKIPPED. The verdict flipped with the data, which
 * EP-Q1 forbids. Now the loader injects the Filter's gate terms and the runner decides them before
 * the view is built: one verdict, with the wording the Check-path gate gives the same call (named
 * in the SKIP, as the read named it).
 * </p>
 *
 * <p>
 * The other families need nothing here: the {@link DefineNeed} gate at the top of
 * {@code RuleRunner.execute} already walks every Filter, and a dictionary call in a Filter is a
 * load error ({@code MatchDatasetsFilterDictionaryLoadTest}).
 * </p>
 */
class MatchDatasetsFilterProviderGateTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String LIBRARY_FILTER = "PPCAT == \"X\" and PPTESTCD in required_variables()";

    private static final IDataTable DM = RealTables.of("DM").str("USUBJID", "P1", "P2").build();

    /** No PPCAT X row: nothing reaches the Filter's provider call. */
    private static final IDataTable PP_UNREACHED = RealTables.of("PP").str("USUBJID", "P1", "P2")
            .str("PPCAT", "Y", "Y").str("PPTESTCD", "AUCIFOD", "CMAX").build();

    /** One PPCAT X row: the Filter's provider call is read. */
    private static final IDataTable PP_REACHED = RealTables.of("PP").str("USUBJID", "P1", "P2")
            .str("PPCAT", "X", "Y").str("PPTESTCD", "AUCIFOD", "CMAX").build();

    private static Rule filterRule(String filter) throws IOException
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "FILTER-GATE"));
        rule.put("Sensitivity", "Record");
        rule.put("Match_Datasets", List.of(Map.of("Name", "PP", "Keys", List.of("USUBJID"),
                "Join_Type", "left", "Filter", filter)));
        rule.put("Check", Map.of("expression", "PP._matched_"));
        rule.put("Outcome", Map.of("Message", "m", "Output_Variables", List.of("USUBJID")));
        return load(rule);
    }


    /** The same call in the Check of a rule without a Filter: the Check-path gate's wording. */
    private static Rule checkRule(String check) throws IOException
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "CHECK-GATE"));
        rule.put("Check", Map.of("expression", check));
        rule.put("Outcome", Map.of("Message", "m", "Output_Variables", List.of("USUBJID")));
        return load(rule);
    }


    private static Rule load(Map<String, Object> rule) throws IOException
    {
        Rule loaded = Objects.requireNonNull(RulePackageLoader
                .loadFromString(KeyedJoinFixtures
                        .declared(MAPPER.writeValueAsString(Map.of("rules", Map.of("x", rule)))))
                .getRules().get("x"));
        assertNull(loaded.getLoadError(), loaded.getLoadError());
        return loaded;
    }


    private static RuleExecutionResult run(Rule rule, IDataTable pp,
            @Nullable MetadataProvider library)
    {
        Map<String, IDataTable> byName = Map.of("DM", DM, "PP", pp);
        return RuleRunnerCalls.execute(rule, DM, study(byName), "DM", library);
    }


    private static DatasetResolver.WithInventory study(Map<String, IDataTable> byName)
    {
        return new DatasetResolver.WithInventory()
        {

            @Override
            public @Nullable IDataTable resolve(String aName)
            {
                return aName == null ? null : byName.get(aName);
            }


            @Override
            public Set<String> availableDatasets()
            {
                return byName.keySet();
            }
        };
    }


    private static void assertSkipped(RuleExecutionResult r, String what)
    {
        assertTrue(r.isSkipped(), what + ": " + r.getStatus() + " " + r.getStatusMessage());
    }


    @Test
    void theLoaderInjectsTheLibraryGateForAFilterCall() throws IOException
    {
        Rule rule = filterRule(LIBRARY_FILTER);
        // the provider-absent gate only: an available(<call>) term would ask the Precondition's
        // dataset (the primary) what the Filter asks of the partner
        assertEquals("library_available()", rule.getInjectedPreconditionGates());
        assertNotNull(rule.getPreconditionExpr(), "the gate raises to a broadcast verdict");
    }


    @Test
    void noLibrarySkipsWhetherOrNotARowReachesTheFilterCall() throws IOException
    {
        Rule rule = filterRule(LIBRARY_FILTER);
        RuleExecutionResult unreached = run(rule, PP_UNREACHED, null);
        assertSkipped(unreached, "no Library, no row reaches the Filter's call");
        RuleExecutionResult reached = run(rule, PP_REACHED, null);
        assertSkipped(reached, "no Library, a row reaches the Filter's call");
        String checkPath = run(checkRule("USUBJID in required_variables()"), PP_UNREACHED, null)
                .getStatusMessage();
        assertEquals(checkPath, unreached.getStatusMessage(),
                "the Check-path gate's wording, no row reaching");
        assertEquals(checkPath, reached.getStatusMessage(), "the same wording, a row reaching");
        assertEquals(ProviderSkipCause.STORE_UNSERVABLE, unreached.getProviderSkipCause());
    }


    @Test
    void aDegradedLibrarySkipsWithTheCheckPathWordingNamingTheFunction() throws IOException
    {
        MetadataProvider degraded = MetadataLibraryProvider
                .degraded(TestMetadataFixtures.lib("study").build(), new IOException("HTTP 401"));
        Rule rule = filterRule(LIBRARY_FILTER);
        RuleExecutionResult unreached = run(rule, PP_UNREACHED, degraded);
        assertSkipped(unreached, "degraded Library, no row reaches the Filter's call");
        RuleExecutionResult reached = run(rule, PP_REACHED, degraded);
        assertSkipped(reached, "degraded Library, a row reaches the Filter's call");
        String checkPath = run(checkRule("USUBJID in required_variables()"), PP_UNREACHED, degraded)
                .getStatusMessage();
        assertTrue(checkPath.contains("required_variables may not be answered"), checkPath);
        assertEquals(checkPath, unreached.getStatusMessage());
        assertEquals(checkPath, reached.getStatusMessage());
    }


    @Test
    void anAnswerableLibraryStillJudgesTheFilter() throws IOException
    {
        // the gate is the provider-absent arm only: a Library the run can ask evaluates the rule
        MetadataProvider library = new MetadataLibraryProvider(
                TestMetadataFixtures.lib("study").build());
        RuleExecutionResult r = run(filterRule(LIBRARY_FILTER), PP_UNREACHED, library);
        assertTrue(!r.isSkipped(), r.getStatus() + " " + r.getStatusMessage());
    }


    @Test
    void theDerivedRequirementsAndTheForecastCountAFilterLibraryCall() throws IOException
    {
        Rule rule = filterRule(LIBRARY_FILTER);
        assertTrue(ProviderRequirements.of(rule).library(),
                "Requirements.Library derives from a Filter's Library call");
        assertEquals(List.of("FILTER-GATE"),
                ProviderRequirements.forecast(List.of(rule), false, false, DefinePresence.ABSENT,
                        net.cumba.datatable.report.Severity.WARNING).library(),
                "a run without a Library forecasts the rule's SKIP");
        assertTrue(ProviderRequirements
                .of(filterRule("PPCAT == \"X\" and PPTESTCD in define_key_variables()")).define(),
                "Requirements.Define derives from a Filter's Define read");
    }


    /** Pin: the Define family was already gated before the view build (EB4's DefineNeed walk). */
    @Test
    void noDefineAlreadySkipsWhetherOrNotARowReachesTheFilterCall() throws IOException
    {
        Rule rule = filterRule("PPCAT == \"X\" and PPTESTCD in define_key_variables()");
        RuleExecutionResult unreached = run(rule, PP_UNREACHED, null);
        assertSkipped(unreached, "no Define, no row reaches the Filter's call");
        assertEquals(DefineNeed.SKIP_MESSAGE, unreached.getStatusMessage());
        RuleExecutionResult reached = run(rule, PP_REACHED, null);
        assertEquals(DefineNeed.SKIP_MESSAGE, reached.getStatusMessage());
    }
}
