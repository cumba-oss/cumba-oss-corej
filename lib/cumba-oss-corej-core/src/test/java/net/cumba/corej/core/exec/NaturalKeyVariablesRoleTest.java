package net.cumba.corej.core.exec;

import static net.cumba.datatable.testkit.TestMetadataFixtures.column;
import static net.cumba.datatable.testkit.TestMetadataFixtures.lib;
import static net.cumba.datatable.testkit.TestMetadataFixtures.table;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.IColumnMetadata;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.testkit.LoggerCapture;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@code natural_key_variables()} over a library row that names a dataset column but carries no
 * {@code role} ({@code PLAN-bugfix-finding-keys-null-role} T5, FK-5).
 *
 * <p>
 * The FDA / PMDA SD1117 shape — {@code not is_unique_set([USUBJID, --TESTCD, $natural_key])} —
 * reads the natural key as the set of qualifier and timing variables. A role-less row for a
 * variable the dataset carries cannot be classified: leaving it out silently shortens the key, and
 * a shorter key reports records that differ only in that variable as a "Duplicate Finding Result".
 * So the function SKIPs the rule with a named cause instead (the no-non-library-answer doctrine: a
 * library answer that cannot be resolved SKIPs visibly, never guesses). The reachable carrier is
 * the {@code corej.degradedDefineFallback} opt-in, where the rows come from a Define-XML whose
 * {@code ItemRef/@Role} is optional; a store row with a blank role is the second.
 * </p>
 *
 * <p>
 * Red on the old code by a {@code NullPointerException} (the rule ended as an ERROR); with only the
 * null-safe role check (FK-2) by the silent short key — a false finding.
 * </p>
 */
class NaturalKeyVariablesRoleTest
{

    private static final String FALLBACK_PROPERTY = LibraryAnswerability.DEGRADED_DEFINE_FALLBACK_PROPERTY;

    private @Nullable String previousFallback;

    @BeforeEach
    void rememberFallback()
    {
        previousFallback = System.getProperty(FALLBACK_PROPERTY);
    }


    @AfterEach
    void restoreFallback()
    {
        if (previousFallback == null)
        {
            System.clearProperty(FALLBACK_PROPERTY);
        }
        else
        {
            System.setProperty(FALLBACK_PROPERTY, previousFallback);
        }
    }


    /** The SD1117 shape, written for the {@code LB} dataset. */
    private static Rule sd1117Shape() throws Exception
    {
        String json = """
                {"rules":{"R":{"Core":{"Id":"R"},
                  "Bindings":[{"name":"$natural_key","expression":"natural_key_variables()"}],
                  "Check":{"expression":"not is_unique_set([USUBJID, LBTESTCD, $natural_key])"},
                  "Outcome":{"Message":"Duplicate Finding Result"}}}}""";
        Rule r = RulePackageLoader.loadFromString(json).getRules().get("R");
        assertNotNull(r);
        assertNull(r.getLoadError(), r.getLoadError());
        return r;
    }


    /** One subject, one test, one category, two visits: unique once VISITNUM is in the key. */
    private static IDataTable lb()
    {
        return MockTable.of().name("LB").col("USUBJID", "S1", "S1").col("LBTESTCD", "GLUC", "GLUC")
                .col("LBCAT", "CHEM", "CHEM").col("VISITNUM", "1", "2").col("LBSEQ", "1", "2")
                .build();
    }


    private static IColumnMetadata col(String aName, int aIndex, @Nullable String aRole)
    {
        var builder = column(aName, aIndex, DataValueType.STRING);
        return (aRole != null ? builder.role(aRole) : builder).build();
    }


    /** A Define-XML study library that declares no role for {@code VISITNUM}. */
    private static IMetadataLibrary defineWithoutVisitnumRole()
    {
        return lib("study").meta(IMetadataLibrary.META_KEY_DEFINE_VERSION, "2.1.0")
                .table(table("LB").column(col("USUBJID", 0, "Identifier"))
                        .column(col("LBTESTCD", 1, "Topic"))
                        .column(col("LBCAT", 2, "Grouping Qualifier"))
                        .column(col("VISITNUM", 3, null)).column(col("LBSEQ", 4, "Identifier"))
                        .build())
                .build();
    }


    private static RuleExecutionResult run(MetadataProvider aLibrary) throws Exception
    {
        IDataTable lb = lb();
        return RuleRunnerCalls.execute(sd1117Shape(), lb, name -> "LB".equals(name) ? lb : null,
                "LB", aLibrary);
    }


    private static void assertSkipped(RuleExecutionResult aResult)
    {
        assertEquals(RuleExecutionStatus.SKIPPED, aResult.getStatus(),
                () -> "a role-less key candidate must SKIP, not shorten the key: "
                        + aResult.getStatus() + " " + aResult.getStatusMessage() + " "
                        + aResult.getViolations().size() + " finding(s)");
        String message = String.valueOf(aResult.getStatusMessage());
        assertTrue(message.contains(LibraryLists.NATURAL_KEY_VARIABLES), message);
    }


    /**
     * The Define-XML fallback's SKIP names the refusal — the role-less variable — and the run's own
     * cause beside it: the fallback answered, and its answer is what could not be used, so "no
     * metadata store is configured" alone would name the wrong reason (terminal review L2). The
     * variable is named in the function's log line too.
     */
    @Test
    void aDefineFallbackRowWithoutARoleSkipsTheRule() throws Exception
    {
        System.setProperty(FALLBACK_PROPERTY, "true");
        MetadataProvider fallback = MetadataLibraryProvider.degraded(defineWithoutVisitnumRole(),
                new IOException("no store"), LibraryAnswerability.NO_STORE_CONFIGURED);

        try (LoggerCapture log = LoggerCapture.attach(LibraryLists.class.getName()))
        {
            RuleExecutionResult result = run(fallback);
            assertSkipped(result);
            String message = String.valueOf(result.getStatusMessage());
            assertTrue(message.contains("[VISITNUM]") && message.contains("carry no role")
                    && message.contains(LibraryAnswerability.NO_STORE_CONFIGURED), message);
            assertTrue(log.records().stream()
                    .anyMatch(r -> r.getMessage().contains("carry no role") && java.util.Arrays
                            .asList(r.getParameters()).contains(List.of("VISITNUM"))),
                    () -> String.valueOf(log.messages()));
        }
    }


    /** A store-backed run's SKIP names the role-less variable itself. */
    @Test
    void aLibraryRowWithABlankRoleSkipsTheRule() throws Exception
    {
        MetadataProvider store = new VariableRowsLibrary(
                List.of(Map.of("name", "USUBJID", "role", "Identifier"),
                        Map.of("name", "LBTESTCD", "role", "Topic"),
                        Map.of("name", "LBCAT", "role", "Grouping Qualifier"),
                        Map.of("name", "VISITNUM", "role", "")));

        RuleExecutionResult result = run(store);

        assertSkipped(result);
        String message = String.valueOf(result.getStatusMessage());
        assertTrue(message.contains("[VISITNUM]") && message.contains("carry no role"), message);
    }


    /**
     * §3b L-1: only a row naming a dataset column could enter the key, so a role-less row for a
     * variable the dataset does not carry SKIPs nothing — the rule executes on the full key.
     */
    @Test
    void aRolelessRowForAnAbsentVariableDoesNotSkip() throws Exception
    {
        MetadataProvider store = new VariableRowsLibrary(
                List.of(Map.of("name", "LBTESTCD", "role", "Topic"),
                        Map.of("name", "LBCAT", "role", "Grouping Qualifier"),
                        Map.of("name", "LBMETHOD"), Map.of("name", "VISITNUM", "role", "Timing")));

        RuleExecutionResult result = run(store);

        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(),
                () -> String.valueOf(result.getStatusMessage()));
        assertEquals(0, result.getViolations().size(), "two visits: unique on the full key");
    }


    /** The control: every key candidate carries a role, and a real duplicate is still found. */
    @Test
    void aFullyRoledLibraryStillFindsARealDuplicate() throws Exception
    {
        MetadataProvider store = new VariableRowsLibrary(
                List.of(Map.of("name", "LBCAT", "role", "Grouping Qualifier"),
                        Map.of("name", "VISITNUM", "role", "Timing")));
        IDataTable dup = MockTable.of().name("LB").col("USUBJID", "S1", "S1")
                .col("LBTESTCD", "GLUC", "GLUC").col("LBCAT", "CHEM", "CHEM")
                .col("VISITNUM", "1", "1").col("LBSEQ", "1", "2").build();

        RuleExecutionResult result = RuleRunnerCalls.execute(sd1117Shape(), dup,
                name -> "LB".equals(name) ? dup : null, "LB", store);

        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus());
        assertEquals(2, result.getViolations().size());
    }

}
