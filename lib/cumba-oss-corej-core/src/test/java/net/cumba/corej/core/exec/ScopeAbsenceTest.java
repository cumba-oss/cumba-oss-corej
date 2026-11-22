package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.UncheckedIOException;
import java.nio.file.NoSuchFileException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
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

    // ---- RV-T2b P23 fold: presence without a load, and a load failure never aborts the record

    /**
     * An inventory resolver over suppliers, keyed by upper-cased name, that counts every supplier
     * call per name — the production resolver's shape ({@code LibraryValidator.buildResolver}: the
     * inventory is the key set, {@code resolve} calls the supplier, a failing supplier throws and
     * is not memoised).
     */
    private static final class LazyStudy implements DatasetResolver.WithInventory
    {

        private final Map<String, Supplier<IDataTable>> byName = new LinkedHashMap<>();

        private final Map<String, Integer> loads = new TreeMap<>();

        LazyStudy with(String name, Supplier<IDataTable> supplier)
        {
            byName.put(name.toUpperCase(Locale.ROOT), supplier);
            return this;
        }


        LazyStudy with(IDataTable table)
        {
            return with(table.getMetaData().getName(), () -> table);
        }


        @Override
        public @Nullable IDataTable resolve(String name)
        {
            if (name == null)
            {
                return null;
            }
            String key = name.toUpperCase(Locale.ROOT);
            Supplier<IDataTable> s = byName.get(key);
            if (s == null)
            {
                return null;
            }
            loads.merge(key, 1, Integer::sum);
            return s.get();
        }


        @Override
        public Set<String> availableDatasets()
        {
            return byName.keySet();
        }


        int loadsOf(String name)
        {
            return loads.getOrDefault(name, 0);
        }
    }

    private static Supplier<IDataTable> corrupt(String file)
    {
        return () ->
        {
            throw new IllegalStateException(file + " is truncated");
        };
    }


    @Test
    void c14AnUnreadableNamedDatasetIsPresentAndTheRecordDoesNotThrow() throws Exception
    {
        // DM + a truncated AE, a rule Include [AE]: the inventory lists AE, so it is in the study
        // — the record never loads it, and its load failure stays the per-dataset warning's
        // (before the fold: the supplier's exception escaped ScopeAbsence.of and lost the report)
        LazyStudy s = new LazyStudy().with(table("DM", "DM")).with("AE", corrupt("ae.xpt"));
        assertEquals(List.of(),
                ScopeAbsence.of(rule("{\"Domains\":{\"Include\":[\"AE\"]}}"), s, null));
        assertEquals(0, s.loadsOf("AE"), "a listed name is present without a load");
    }


    @Test
    void c14bADatasetDeletedBetweenListingAndLoadIsPresent() throws Exception
    {
        // the library listed ae.xpt, the file is gone when the supplier runs: the provider's
        // IOException arrives wrapped (StudyValidationService: UncheckedIOException)
        LazyStudy s = new LazyStudy().with(table("DM", "DM")).with("AE", () ->
        {
            throw new UncheckedIOException(new NoSuchFileException("ae.xpt"));
        });
        assertEquals(List.of(),
                ScopeAbsence.of(rule("{\"Domains\":{\"Include\":[\"AE\", \"DM\"]}}"), s, null));
        assertEquals(0, s.loadsOf("AE"));
    }


    @Test
    void c14cAnUnreadableMemberIsNeverClaimedAbsentInTheWalk() throws Exception
    {
        // Include [LB] on a study with DM and an unreadable LBCH: LB is not listed, so the walk
        // looks for a member whose domain is LB — LBCH's cannot be read, so the record cannot know
        // LB is absent and must not say so (before the fold the walk skipped LBCH and wrote
        // "dataset LB is not in the study" beside LBCH's own load warning)
        LazyStudy s = new LazyStudy().with(table("DM", "DM")).with("LBCH", corrupt("lbch.xpt"));
        assertEquals(List.of(),
                ScopeAbsence.of(rule("{\"Domains\":{\"Include\":[\"LB\"]}}"), s, null));
        // the control: the same walk with every member readable still records the absence
        LazyStudy readable = new LazyStudy().with(table("DM", "DM")).with(table("LBCH", "LB"));
        assertEquals(List.of(),
                ScopeAbsence.of(rule("{\"Domains\":{\"Include\":[\"LB\"]}}"), readable, null),
                "a readable split member is LB");
        LazyStudy noLb = new LazyStudy().with(table("DM", "DM")).with(table("AE", "AE"));
        assertEquals(1,
                ScopeAbsence.of(rule("{\"Domains\":{\"Include\":[\"LB\"]}}"), noLb, null).size(),
                "every member readable and none is LB: absent");
    }


    @Test
    void c14dAResolverWithoutAnInventoryThatThrowsCountsAsPresent() throws Exception
    {
        // no listing to read: the scope's presence legs load the dataset, and a load failure is
        // still never claimed as an absence, nor allowed out of the record
        DatasetResolver throwing = name ->
        {
            throw new IllegalStateException(name + " is truncated");
        };
        assertEquals(List.of(), ScopeAbsence.of(
                rule("{\"Domains\":{\"Include\":[\"AE\",\"SUPPAE\",\"ADSL\"]}}"), throwing, null));
    }


    @Test
    void c16PresentNamesAreNeverLoaded() throws Exception
    {
        // MED-1: in a filtered run the unselected members are references "loaded only if needed";
        // the record establishes presence from the inventory, so naming them loads nothing
        LazyStudy s = new LazyStudy().with(table("DM", "DM")).with(table("LB", "LB"))
                .with(table("AE", "AE"));
        assertEquals(List.of(), ScopeAbsence
                .of(rule("{\"Domains\":{\"Include\":[\"LB\",\"ae\",\"DM\"]}}"), s, null));
        assertEquals(Map.of(), s.loads, "no supplier was called");
    }


    @Test
    void c16bTheAbsentNameWalkLoadsEachMemberOncePerRun() throws Exception
    {
        // an absent two-character name still needs every member's domain (a split member may
        // carry any name); the walk loads each member at most once per run, whatever the number
        // of rules and absent names, and a member whose domain is already known is not loaded
        LazyStudy s = new LazyStudy().with(table("DM", "DM")).with(table("LB", "LB"));
        assertEquals(1,
                ScopeAbsence.of(rule("{\"Domains\":{\"Include\":[\"EX\"]}}"), s, null).size());
        assertEquals(1,
                ScopeAbsence.of(rule("{\"Domains\":{\"Include\":[\"PC\"]}}"), s, null).size());
        assertEquals(1, ScopeAbsence
                .of(rule("{\"Domains\":{\"Include\":[\"EX\",\"LB\"]}}"), s, null).size());
        assertEquals(Map.of("DM", 1, "LB", 1), s.loads,
                "each member once for its domain, then never again");
    }


    @Test
    void c16cAnUnreadableMemberIsReadOncePerRunAndName() throws Exception
    {
        // the supplier does not memoise a failure: the answer does, so a corrupt member is not
        // re-read once per rule naming an absent dataset
        LazyStudy s = new LazyStudy().with(table("DM", "DM")).with("LBCH", corrupt("lbch.xpt"));
        for (int i = 0; i < 5; i++)
        {
            assertEquals(List.of(),
                    ScopeAbsence.of(rule("{\"Domains\":{\"Include\":[\"EX\"]}}"), s, null));
        }
        assertTrue(s.loadsOf("LBCH") <= 1, () -> "LBCH read " + s.loadsOf("LBCH") + " times");
    }
}
