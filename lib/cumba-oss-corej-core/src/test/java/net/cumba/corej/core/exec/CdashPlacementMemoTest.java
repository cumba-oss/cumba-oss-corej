package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.report.LibraryValidator;
import net.cumba.corej.core.run.DatasetExecutionSummary;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-corej-engine-cdash-scenarios} pack review M3 — a dataset's CDASHIG scenario placement
 * is judged from its columns <b>once per table per run</b>, not on every library read. A per-column
 * rule ({@code varname()}) on a wide horizontal VS export reads the library once per column; before
 * the memo each read upper-cased every column, copied the set twice and scanned every template, so
 * the work grew with columns × columns. Counted through {@link CdashPlacement#buildCount()} (a
 * counter seam, no mock), driven through {@link LibraryValidator} over the real CDASH store
 * provider of {@link CdashScenarioFixtures}.
 */
class CdashPlacementMemoTest
{

    @TempDir
    Path temp;

    private static Rule rule(String aId, String aBindings, String aCheck) throws IOException
    {
        String json = """
                {"rules":{"%s":{"Core":{"Id":"%s"},"Sensitivity":"Record",
                  "Scope":{"Domains":{"Include":["VS"]}},%s
                  "Outcome":{"Message":"m"},
                  "Check":{"expression":"%s"}}}}""".formatted(aId, aId, aBindings,
                aCheck.replace("\"", "\\\""));
        Rule r = RulePackageLoader.loadFromString(json).getRules().get(aId);
        assertNotNull(r);
        assertNull(r.getLoadError(), r.getLoadError());
        return r;
    }


    /** A horizontal VS export: {@code n} tests, each with a result, a date and a position. */
    private static IDataTable wideVs(int aTests)
    {
        MockTable t = MockTable.of().name("VS").col("STUDYID", "S1", "S1").col("VSGRPID", "G", "G");
        for (int i = 0; i < aTests; i++)
        {
            t.col("T" + i + "_VSORRES", "12", "13").col("T" + i + "_VSDAT", "x", "y")
                    .col("T" + i + "_VSPOS", "SITTING", "SITTING");
        }
        return t.build();
    }


    @Test
    void aWideExportIsPlacedOncePerRun_notOncePerRead() throws IOException
    {
        MetadataProvider cdash = CdashScenarioFixtures
                .provider(CdashScenarioFixtures.factory(temp));
        IDataTable vs = wideVs(40);
        int columns = vs.getMetaData().getColumnCount();
        List<Rule> rules = new ArrayList<>();
        // a per-column field-list read (the 4005 shape) and a per-column variable read
        rules.add(rule("M-LIST",
                "\"Bindings\":[{\"name\":\"$ig_fields\","
                        + "\"expression\":\"variable_names()\"}],",
                "upper(varname()) not in upper($ig_fields) and upper(varname()) !~ /DAT$/"
                        + " and is_valid_date(value(), format=\"DD-MON-YYYY\")"));
        rules.add(rule("M-VAR", "", "var_label(varname(), \"LIBRARY\") == \"zz\""));
        long before = CdashPlacement.buildCount();
        LibraryValidator v = LibraryValidator.builder().provider(cdash).rules(rules)
                .targetDataset("VS", "vs.csv", vs).build();
        v.validate();
        long built = CdashPlacement.buildCount() - before;
        for (DatasetExecutionSummary.RuleExecution rx : v.getExecutionSummaries().getFirst()
                .ruleExecutions())
        {
            assertEquals("EXECUTED", rx.status(), rx.coreId() + ": " + rx.notExecutedReason());
        }
        assertEquals(1, built, "one table, one placement per run — not one per read of the "
                + columns + " per-column evaluations");
    }


    @Test
    void theRunCacheAnswersOneInstancePerTableDomainAndRoster() throws IOException
    {
        MetadataProvider cdash = CdashScenarioFixtures
                .provider(CdashScenarioFixtures.factory(temp));
        CdashScenarioRoster roster = cdash.cdashScenarioRoster();
        JoinCache.SharedIndexCache cache = new JoinCache.SharedIndexCache(_ -> 42);
        IDataTable a = wideVs(2);
        IDataTable b = wideVs(2);
        CdashPlacement first = cache.getOrBuildPlacement(a, "VS", roster);
        assertSame(first, cache.getOrBuildPlacement(a, "VS", roster),
                "a hit is the same placement");
        // one bucket for every table (the seam): only identity tells a from b
        CdashPlacement other = cache.getOrBuildPlacement(b, "VS", roster);
        assertEquals(false, first == other, "an equal-looking table is another table");
        assertEquals(false, first == cache.getOrBuildPlacement(a, "LB", roster),
                "another domain is another placement");
        assertEquals(1, first.placed().size(), "the horizontal export is placed in HG");
    }
}
