package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.ExpressionResultCache;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.RulePackage;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.report.ValidationFinding;
import net.cumba.datatable.report.ValidationReport;
import net.cumba.datatable.report.ValidationReportMember;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

/**
 * The soft cross-rule expression cache at the validator level ({@code PLAN-corej-memory-footprint}
 * §2.3, review MED-4): the corpus tables are too small and the CLI runs one rule thread, so the
 * cache's new paths — single flight across rule threads, an entry recomputed because the budget
 * refused or evicted it — are driven here. Twelve rules share pure subexpressions
 * ({@code upper(SEX)}, {@code trim(ARM)}, {@code len(USUBJID)}); the report must be identical
 * sequentially, on four rule threads, with no budget (nothing stored, every request recomputed) and
 * with a tight one that the run's stores overrun — constant eviction, asserted through the run's
 * budget (review RB7a M1: the "tiny" budget of 200 B made every entry oversize, so nothing was
 * stored and nothing evicted — the no-budget arm twice).
 */
@ResourceLock("corej.exprCache.maxBytes")
class LibraryValidatorExprCacheTest
{

    @RepeatedTest(3)
    void theReportIsIdenticalAcrossThreadsAndBudgets()
    {
        List<String> sequential = findings(1, (String) null);
        assertTrue(sequential.size() >= 8, "the fixture fires: " + sequential.size());
        int threads = Math.min(4, Runtime.getRuntime().availableProcessors());
        assertEquals(sequential, findings(threads, (String) null), "four rule threads");
        assertEquals(sequential, findings(threads, "0"), "no budget: every request recomputed");
        for (int ruleThreads : new int[]
        {
                threads, 1
        })
        {
            // a quarter of TIGHT holds the fixture's small leaves (its BitSets), TIGHT holds far
            // fewer than all of them: entries are stored AND evicted
            ExpressionResultCache.Budget budget = new ExpressionResultCache.Budget(TIGHT);
            assertEquals(sequential, findings(ruleThreads, budget),
                    "a tight budget: constant eviction");
            assertTrue(budget.evictions() > 0,
                    () -> "the budget evicted nothing: the arm is the no-budget one again");
            assertEquals(0, budget.totalBytes(), "every dataset's bytes left the run's budget");
        }
    }

    /**
     * The tight budget, sized from the fixture: its stored leaves sum to under 1 kB (measured: no
     * eviction at 1 000 B or more, 7 at 400 B), so 400 B stores the small leaves and evicts.
     */
    private static final long TIGHT = 400;

    private static List<String> findings(int aThreads, ExpressionResultCache.Budget aBudget)
    {
        ValidationReport report = LibraryValidator.builder().provider(provider()).rules(rules())
                .targetDataset("DM", "dm.xpt", dm()).sequential(true).ruleThreads(aThreads)
                .exprCacheBudget(aBudget).validate();
        return lines(report);
    }


    private static List<String> lines(ValidationReport report)
    {
        List<String> out = new ArrayList<>();
        for (ValidationReportMember m : report.getMembers())
        {
            for (ValidationFinding f : m.getFindings())
            {
                out.add(m.getDomain() + " " + f + " rows=" + f.getRows());
            }
        }
        return out;
    }


    @Test
    void theBudgetPropertyIsParsedStrictly()
    {
        assertEquals(Runtime.getRuntime().maxMemory() / 8,
                LibraryValidator.exprCacheMaxBytes(null));
        assertEquals(Runtime.getRuntime().maxMemory() / 8, LibraryValidator.exprCacheMaxBytes(" "));
        assertEquals(536_870_912L, LibraryValidator.exprCacheMaxBytes(" 536870912 "));
        assertEquals(0L, LibraryValidator.exprCacheMaxBytes("0"));
        assertThrows(IllegalArgumentException.class,
                () -> LibraryValidator.exprCacheMaxBytes("512m"));
        assertThrows(IllegalArgumentException.class,
                () -> LibraryValidator.exprCacheMaxBytes("-1"));
    }


    private static List<String> findings(int aThreads, String aMaxBytes)
    {
        String previous = System.getProperty(LibraryValidator.EXPR_CACHE_MAX_BYTES_PROPERTY);
        try
        {
            if (aMaxBytes == null)
            {
                System.clearProperty(LibraryValidator.EXPR_CACHE_MAX_BYTES_PROPERTY);
            }
            else
            {
                System.setProperty(LibraryValidator.EXPR_CACHE_MAX_BYTES_PROPERTY, aMaxBytes);
            }
            ValidationReport report = LibraryValidator.builder().provider(provider()).rules(rules())
                    .targetDataset("DM", "dm.xpt", dm()).sequential(true).ruleThreads(aThreads)
                    .validate();
            return lines(report);
        }
        finally
        {
            if (previous == null)
            {
                System.clearProperty(LibraryValidator.EXPR_CACHE_MAX_BYTES_PROPERTY);
            }
            else
            {
                System.setProperty(LibraryValidator.EXPR_CACHE_MAX_BYTES_PROPERTY, previous);
            }
        }
    }


    private static RulePackage rules()
    {
        String[] checks =
        {
                "upper(SEX) == \\\"M\\\"", "upper(SEX) == \\\"F\\\"", "upper(SEX) != \\\"U\\\"",
                "trim(ARM) == \\\"Placebo\\\"", "trim(ARM) != \\\"Placebo\\\"", "len(USUBJID) > 7",
                "len(USUBJID) <= 7", "upper(trim(ARM)) == \\\"DRUG A\\\"",
                "upper(SEX) == \\\"M\\\" and len(USUBJID) > 7",
                "upper(SEX) == \\\"F\\\" or trim(ARM) == \\\"Placebo\\\"", "not empty(upper(SEX))",
                "upper(trim(ARM)) != upper(SEX)"
        };
        StringBuilder json = new StringBuilder("{\"rules\":{");
        for (int i = 0; i < checks.length; i++)
        {
            json.append(i > 0 ? "," : "").append("\"X-").append(i).append("\":{")
                    .append("\"Core\":{\"Id\":\"X-").append(i).append("\"},")
                    .append("\"Check\":{\"expression\":\"").append(checks[i]).append("\"},")
                    .append("\"Outcome\":{\"Message\":\"m").append(i)
                    .append("\",\"Output_Variables\":[\"USUBJID\",\"SEX\",\"ARM\"]}}");
        }
        json.append("}}");
        try
        {
            return RulePackageLoader.loadFromString(json.toString());
        }
        catch (Exception e)
        {
            throw new IllegalArgumentException("bad test fixture", e);
        }
    }


    private static IDataTable dm()
    {
        int n = 40;
        String[] studyid = new String[n];
        String[] usubjid = new String[n];
        String[] sex = new String[n];
        String[] arm = new String[n];
        for (int i = 0; i < n; i++)
        {
            studyid[i] = "S1";
            usubjid[i] = i % 3 == 0 ? "S1-" + i : "S1-00" + i;
            sex[i] = new String[]
            {
                    "m", "F", "u", "M"
            }[i % 4];
            arm[i] = new String[]
            {
                    " Placebo", "Drug A ", "drug a", "Placebo"
            }[i % 4];
        }
        return MockTable.of().name("DM").col("STUDYID", studyid).col("USUBJID", usubjid)
                .col("SEX", sex).col("ARM", arm).build();
    }


    private static MetadataProvider provider()
    {
        return new MetadataLibraryProvider(TestMetadataFixtures.lib("study")
                .meta(net.cumba.corej.core.metadata.MetadataKeys.STANDARD_NAME, "sdtmig")
                .meta(net.cumba.corej.core.metadata.MetadataKeys.STANDARD_VERSION, "3-4").build());
    }

}
