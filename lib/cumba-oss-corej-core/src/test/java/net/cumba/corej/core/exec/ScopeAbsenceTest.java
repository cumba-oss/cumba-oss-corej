package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@link ScopeAbsence} — the engine's positive record of a dataset a rule's scope names and the
 * study lacks ({@code PLAN-feature-engine-absent-dataset-record} section 6, C1–C4, C6, C6c). The
 * report surface is {@code AbsentScopedDatasetReportTest}; the harness surface is
 * {@code ScenarioRunnerAbsentTest}.
 */
class ScopeAbsenceTest
{

    private static Rule rule(String scopeJson) throws Exception
    {
        String json = "{\"rules\":{\"T-1\":{\"Core\":{\"Id\":\"T-1\",\"Status\":\"Published\"},"
                + "\"Sensitivity\":\"Record\",\"Scope\":" + scopeJson
                + ",\"Check\":{\"expression\":\"not empty(USUBJID)\"},"
                + "\"Outcome\":{\"Message\":\"m\"}}}}";
        return RulePackageLoader.loadFromString(json).getRules().get("T-1");
    }


    /** An inventory resolver over the given tables, keyed by upper-cased name. */
    private static DatasetResolver.WithInventory study(IDataTable... tables)
    {
        Map<String, IDataTable> byName = new LinkedHashMap<>();
        for (IDataTable t : tables)
        {
            byName.put(t.getMetaData().getName().toUpperCase(Locale.ROOT), t);
        }
        return new DatasetResolver.WithInventory()
        {

            @Override
            public @Nullable IDataTable resolve(String name)
            {
                return name == null ? null : byName.get(name);
            }


            @Override
            public Set<String> availableDatasets()
            {
                return byName.keySet();
            }
        };
    }


    private static IDataTable table(String name, String domain)
    {
        return MockTable.of().name(name).col("DOMAIN", domain).col("USUBJID", "S1").build();
    }


    @Test
    void c1AnAbsentIncludedDatasetIsRecordedWithTheClause() throws Exception
    {
        List<ScopeAbsence.Entry> got = ScopeAbsence.of(rule("{\"Domains\":{\"Include\":[\"EX\"]}}"),
                study(table("DM", "DM"), table("AE", "AE")), null);
        assertEquals(
                List.of(new ScopeAbsence.Entry("EX",
                        "dataset EX is not in the study; Scope.Domains.Include [EX] names it")),
                got);
    }


    @Test
    void c2ASplitDatasetIsPresent() throws Exception
    {
        // EX split into EX1 + EX2 (DOMAIN=EX): the scope matcher's split-base leg admits both, so
        // EX is in the study and nothing is recorded (planted control: an exact-name presence
        // check records EX here)
        assertEquals(List.of(), ScopeAbsence.of(rule("{\"Domains\":{\"Include\":[\"EX\"]}}"),
                study(table("DM", "DM"), table("EX1", "EX"), table("EX2", "EX")), null));
    }


    @Test
    void c2bPresenceIsTheScopesNotTheExactName() throws Exception
    {
        // A rule that reads QS by name on a study with QS1 + QS2: the rule runs on both through
        // its scope, so the record must not also say "QS is not in the study" (F5)
        Rule r = rule("{\"Domains\":{\"Include\":[\"QS\"]}}");
        DatasetResolver.WithInventory s = study(table("QS1", "QS"), table("QS2", "QS"));
        assertNull(ScopeMatcher.describeDomainMismatch(r, "QS1", "QS"),
                "the premise: the scope admits the split member");
        assertEquals(List.of(), ScopeAbsence.of(r, s, null));
    }


    @Test
    void c3ExcludedWildcardAllAndClassScopesRecordNothing() throws Exception
    {
        DatasetResolver.WithInventory dmOnly = study(table("DM", "DM"));
        assertEquals(List.of(),
                ScopeAbsence.of(rule("{\"Domains\":{\"Include\":[\"EX\"],\"Exclude\":[\"EX\"]}}"),
                        dmOnly, null),
                "a name the rule's own Exclude matches");
        assertEquals(List.of(),
                ScopeAbsence.of(rule("{\"Domains\":{\"Include\":[\"ALL\"]}}"), dmOnly, null),
                "ALL");
        assertEquals(List.of(),
                ScopeAbsence.of(rule("{\"Domains\":{\"Include\":[\"ALL\",\"EX\"]}}"), dmOnly, null),
                "a list holding ALL restricts nothing");
        assertEquals(List.of(),
                ScopeAbsence.of(rule("{\"Domains\":{\"Include\":[\"AP--\"]}}"), dmOnly, null),
                "a strict -- token");
        assertEquals(List.of(),
                ScopeAbsence.of(rule("{\"Domains\":{\"Include\":[\"EX*\"]}}"), dmOnly, null),
                "a glob");
        assertEquals(List.of(),
                ScopeAbsence.of(rule("{\"Domains\":{\"Include\":[\"/E.?X/\"]}}"), dmOnly, null),
                "a regex");
        assertEquals(List.of(),
                ScopeAbsence.of(rule("{\"Classes\":{\"Include\":[\"FINDINGS\"]}}"), dmOnly, null),
                "a class scope names no dataset");
        assertEquals(List.of(), ScopeAbsence.of(rule("{}"), dmOnly, null), "no domain scope");
    }


    @Test
    void c3bAnExcludeWildcardCoversTheName() throws Exception
    {
        // the Exclude test is the scope matcher's own (a strict -- token matches SUPPAE)
        assertEquals(List.of(),
                ScopeAbsence.of(
                        rule("{\"Domains\":{\"Include\":[\"SUPPAE\"],\"Exclude\":[\"SUPP--\"]}}"),
                        study(table("DM", "DM")), null));
    }


    @Test
    void c4OnlyTheAbsentNamesInIncludeOrderEachOnce() throws Exception
    {
        Rule r = rule("{\"Domains\":{\"Include\":[\"TX\",\"CM\",\"EX\",\"tx\"]}}");
        List<ScopeAbsence.Entry> got = ScopeAbsence.of(r, study(table("CM", "CM")), null);
        String clause = "Scope.Domains.Include [TX, CM, EX, tx] names it";
        assertEquals(
                List.of(new ScopeAbsence.Entry("TX", "dataset TX is not in the study; " + clause),
                        new ScopeAbsence.Entry("EX", "dataset EX is not in the study; " + clause)),
                got);
    }


    @Test
    void referenceDatasetsArePresent() throws Exception
    {
        // the resolver spans target and reference datasets: a reference EX resolves
        assertEquals(List.of(), ScopeAbsence.of(rule("{\"Domains\":{\"Include\":[\"EX\"]}}"),
                study(table("DM", "DM"), table("EX", "EX")), null));
    }


    @Test
    void c6AUseCaseExcludedRuleRecordsNothing() throws Exception
    {
        Rule nonclinOnly = rule("{\"Use_Case\":\"NONCLIN\",\"Domains\":{\"Include\":[\"EX\"]}}");
        DatasetResolver.WithInventory dmOnly = study(table("DM", "DM"));
        assertEquals(List.of(), ScopeAbsence.of(nonclinOnly, dmOnly, "INDH"),
                "the run's use case excludes the rule");
        assertEquals(1, ScopeAbsence.of(nonclinOnly, dmOnly, "NONCLIN").size(),
                "its own use case admits it");
        assertEquals(1, ScopeAbsence.of(nonclinOnly, dmOnly, null).size(),
                "no use case filters nothing");
    }


    @Test
    void c6cALoadErrorRuleRecordsNothing() throws Exception
    {
        // an invalid /…/ entry is a load error; its Scope must never reach the matchers again
        Rule broken = rule("{\"Domains\":{\"Include\":[\"EX\",\"/[/\"]}}");
        assertNotNull(broken.getLoadError(), "the premise: the rule did not load");
        assertEquals(List.of(), ScopeAbsence.of(broken, study(table("DM", "DM")), null));
    }
}
