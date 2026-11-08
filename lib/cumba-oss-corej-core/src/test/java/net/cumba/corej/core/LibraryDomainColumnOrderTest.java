package net.cumba.corej.core;

import static net.cumba.datatable.testkit.TestMetadataFixtures.column;
import static net.cumba.datatable.testkit.TestMetadataFixtures.lib;
import static net.cumba.datatable.testkit.TestMetadataFixtures.table;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import net.cumba.corej.core.exec.AbsentDatasetSkip;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleExecutionStatus;
import net.cumba.corej.core.exec.RuleRunnerCalls;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * G-517 ({@code PLAN-corej-engine-pack-l-gaps} P2 (1), EP-D4 (1), §10.1 M-a):
 * {@code get_column_order_from_library(library_domain=…)} reads the library field list of the
 * <b>named</b> domain — the parallel subject domain of an Associated Persons dataset — instead of
 * the dataset's own. A per-call parameter: a literal or a dataset-level expression, never a per-row
 * operand. Named {@code library_domain}, not {@code domain}: the {@code domain=} keyword is read by
 * {@link AbsentDatasetSkip} as "this rule reads dataset X", which would silently suppress a read of
 * the Library's field list whenever the named dataset is absent and reported.
 */
class LibraryDomainColumnOrderTest
{

    /** An SDTM-shaped library: MH (two Req, two Perm) and AE; no APMH table. */
    private static MetadataProvider provider()
    {
        var mh = table("MH").label("Medical History").className("Events")
                .column(column("STUDYID", 0, DataValueType.STRING).core("Req").build())
                .column(column("MHTERM", 1, DataValueType.STRING).core("Req").build())
                .column(column("MHCAT", 2, DataValueType.STRING).core("Perm").build())
                .column(column("MHSTDTC", 3, DataValueType.STRING).core("Perm").build()).build();
        var ae = table("AE").label("Adverse Events").className("Events")
                .column(column("STUDYID", 0, DataValueType.STRING).core("Req").build())
                .column(column("AETERM", 1, DataValueType.STRING).core("Req").build()).build();
        return new MetadataLibraryProvider(lib("study").meta(MetadataKeys.STANDARD_NAME, "sdtmig")
                .meta(MetadataKeys.STANDARD_VERSION, "3-4").table(mh).table(ae).build());
    }


    /** An Associated Persons dataset paralleling MH. */
    private static IDataTable apmh()
    {
        return MockTable.of().name("APMH").col("STUDYID", "S1", "S1").col("DOMAIN", "APMH", "APMH")
                .col("APID", "P1", "P2").col("MHTERM", "ASTHMA", "GOUT").build();
    }


    private static Rule rule(String aBinding, String aCheck)
    {
        String json = """
                {"rules": {"R-1": {
                  "Core": {"Id": "R-1", "Status": "Published", "Version": "1"},
                  "Executability": "Fully Executable",
                  "Sensitivity": "Dataset",
                  "Scope": {"Domains": {"Include": ["ALL"]}},
                  "Bindings": [{"name": "$list", "expression": "%s"}],
                  "Check": {"expression": "%s"},
                  "Outcome": {"Message": "m"}}}}
                """.formatted(aBinding.replace("\"", "\\\""), aCheck.replace("\"", "\\\""));
        try
        {
            Rule r = RulePackageLoader.loadFromString(json).getRules().get("R-1");
            assertNotNull(r);
            return r;
        }
        catch (IOException e)
        {
            throw new AssertionError(e);
        }
    }


    private static RuleExecutionResult run(Rule aRule, IDataTable aTable,
            @Nullable MetadataProvider aLibrary)
    {
        assertNull(aRule.getLoadError(), aRule.getLoadError());
        return RuleRunnerCalls.execute(aRule, aTable, _ -> null, "APMH", aLibrary, null, null);
    }


    /** A dataset finding when {@code $list} equals {@code aExpected} exactly (order kept). */
    private static void assertList(String aBinding, List<String> aExpected)
    {
        String literal = aExpected.stream().map(v -> "\"" + v + "\"").reduce((a, b) -> a + ", " + b)
                .map(s -> "[" + s + "]").orElse("[]");
        RuleExecutionResult r = run(
                rule(aBinding,
                        "count($list) == " + aExpected.size() + " and contains_all($list, "
                                + literal + ") and contains_all(" + literal + ", $list)"),
                apmh(), provider());
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
        assertEquals(1, r.getViolations().size(), () -> aBinding + " must answer " + aExpected);
    }


    @Test
    void aLiteralLibraryDomainReadsTheNamedDomainsFieldList()
    {
        assertList("get_column_order_from_library(library_domain=\"MH\")",
                List.of("STUDYID", "MHTERM", "MHCAT", "MHSTDTC"));
        // case-folded, as the dataset's own domain is
        assertList("get_column_order_from_library(library_domain=\"mh\")",
                List.of("STUDYID", "MHTERM", "MHCAT", "MHSTDTC"));
    }


    @Test
    void coreComposesWithTheNamedDomain()
    {
        assertList("get_column_order_from_library(core=[\"Perm\"], library_domain=\"MH\")",
                List.of("MHCAT", "MHSTDTC"));
    }


    @Test
    void aDatasetLevelExpressionNamesTheParallelDomain()
    {
        // the AP dataset's own code APMH names MH: a dataset-level expression over ds_domain()
        assertList("get_column_order_from_library(library_domain=substring(ds_domain(), 3))",
                List.of("STUDYID", "MHTERM", "MHCAT", "MHSTDTC"));
    }


    @Test
    void aPerRowOperandIsALoadError()
    {
        Rule r = rule("get_column_order_from_library(library_domain=DOMAIN)", "count($list) > 0");
        assertNotNull(r.getLoadError(), "a per-row library_domain= must not load");
    }


    @Test
    void aDomainTheLibraryDoesNotHoldSkips_neverTheDatasetsOwnList()
    {
        RuleExecutionResult r = run(
                rule("get_column_order_from_library(library_domain=\"ZZ\")", "count($list) > 0"),
                apmh(), provider());
        assertEquals(RuleExecutionStatus.SKIPPED, r.getStatus(), r.getStatusMessage());
        // a blank / missing value names no domain: SKIP, never a fall-back to APMH's own read
        RuleExecutionResult blank = run(
                rule("get_column_order_from_library(library_domain=\"\")", "count($list) > 0"),
                apmh(), provider());
        assertEquals(RuleExecutionStatus.SKIPPED, blank.getStatus(), blank.getStatusMessage());
    }


    /**
     * §10.1 M-a: a literal {@code library_domain=} naming a dataset that is absent and reported
     * still answers — {@link AbsentDatasetSkip} keys on the {@code domain=} keyword only, and the
     * Library's field list of MH does not need an MH dataset.
     */
    @Test
    void anAbsentReportedDatasetOfThatNameDoesNotSuppressTheRead()
    {
        Rule r = rule("get_column_order_from_library(library_domain=\"MH\")", "count($list) > 0");
        DatasetResolver noMh = aName -> "APMH".equalsIgnoreCase(aName) ? apmh() : null;
        AbsentDatasetSkip.Decision d = AbsentDatasetSkip.decide(r, noMh, Set.of("MH"), Set.of(),
                "APMH", "AP");
        assertFalse(d.applies(), () -> "suppressed on an absent MH: " + d.suppressedDatasets());
        RuleExecutionResult res = run(r, apmh(), provider());
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(), res.getStatusMessage());
        assertEquals(1, res.getViolations().size());
    }

    // ------------------------------------------------------------------ the loader


    private static @Nullable String loadError(String aStandard, String aBinding) throws IOException
    {
        String json = """
                {"standards": [{"id": "%s", "role": "primary"}], "rules": {"R-1": {
                  "Core": {"Id": "R-1", "Status": "Published", "Version": "1"},
                  "Executability": "Fully Executable",
                  "Scope": {"Domains": {"Include": ["ALL"]}},
                  "Bindings": [{"name": "$list", "expression": "%s"}],
                  "Check": {"expression": "count($list) > 0"},
                  "Outcome": {"Message": "m"}}}}
                """.formatted(aStandard, aBinding.replace("\"", "\\\""));
        return RulePackageLoader.loadFromString(json).getRules().get("R-1").getLoadError();
    }


    @Test
    void libraryDomainIsALoadErrorInAStructureKeyedPackage() throws IOException
    {
        String error = loadError("adamig/1-3",
                "get_column_order_from_library(library_domain=\"ADSL\")");
        assertNotNull(error, "library_domain= in an ADaM package must not load");
        assertTrue(error.contains("library_domain="), error);
        assertNull(loadError("sdtmig/3-4", "get_column_order_from_library(library_domain=\"MH\")"));
        assertNull(
                loadError("cdashig/2-3", "get_column_order_from_library(library_domain=\"MH\")"));
    }


    @Test
    void theParameterIsNamedForTheLibraryNotForADataset()
    {
        // a guard against renaming it domain=: AbsentDatasetSkip's keyword
        assertEquals("library_domain",
                net.cumba.corej.core.exec.LibraryLists.LIBRARY_DOMAIN_PARAMETER);
    }
}
