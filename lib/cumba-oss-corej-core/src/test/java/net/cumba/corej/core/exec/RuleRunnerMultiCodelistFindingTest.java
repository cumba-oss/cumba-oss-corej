package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * PLAN-bugfix-ct-finding-multi-codelist-names (RV-P59T2b LOW-2): a CT finding on a field bound to
 * several codelists names every codelist it was judged against. The library provider publishes the
 * resolved members as {@code codelist_members} (G-515's union, MCN-Q2 (a)); every copy site of a
 * finding -- the per-row path ({@code buildVariableMetadata}), the Output_Variables, derived and
 * copy-everything projections ({@code buildVariableViolation}), and the Define universe
 * ({@code buildDefineVariableViolation}, RV-Q28-Q29 MED-1) -- reports
 * {@code library_variable_codelist} as the members joined {@code ", "} in member order (MCN-Q3
 * (a)), and none reports a {@code library_variable_codelist_members} key. A single-codelist field
 * reports exactly what it did. The operand {@code var_codelist} keeps the first member (MC-D7):
 * PMDA-CT2002's {@code AESEV = 'VERY BAD'} on ADaM OCCDS 1.1's {@code --SEV} ({@code [AESEV,
 * SEVRS]}) used to report {@code AESEV} with the field's {@code extensible=true}, which only SEVRS
 * makes it.
 */
class RuleRunnerMultiCodelistFindingTest
{

    private static final String MEMBERS_KEY = "library_variable_codelist_members";

    private static Rule load(String json) throws Exception
    {
        Rule r = RulePackageLoader.loadFromString("{\"rules\":{\"R1\":" + json + "}}").getRules()
                .get("R1");
        assertNull(r.getLoadError(), r.getLoadError());
        assertNotNull(r.getCheckExpr(), "must compile");
        return r;
    }


    private static Rule rule(String sensitivity, String check, String outputVariables)
        throws Exception
    {
        return load("{\"Core\":{\"Id\":\"R1\"},\"Sensitivity\":\"" + sensitivity + "\","
                + "\"Check\":{\"all\":[{\"expression\":\"" + check.replace("\"", "\\\"") + "\"}]},"
                + "\"Outcome\":{\"Message\":\"m\""
                + (outputVariables == null ? "" : ",\"Output_Variables\":" + outputVariables)
                + "}}");
    }

    /** The PMDA-CT2002 shape: a value outside the union of an extensible field. */
    private static final String CT2002 = "var_codelist_extensible(\"LIBRARY\") == true"
            + " and value() not in var_codelist_coded_values(\"LIBRARY\")";

    private static final String CT2002_OUTPUT = "[\"variable_name\",\"variable_value\","
            + "\"library_variable_codelist\",\"library_variable_codelist_extensible\"]";

    /** ADAE.AESEV over OCCDS 1.1's {@code --SEV}: [AESEV, SEVRS], extensible through SEVRS. */
    private static StubMetadataProvider multi()
    {
        Map<String, String> a = new LinkedHashMap<>();
        a.put("name", "AESEV");
        a.put("codelist", "AESEV");
        a.put("ccode", "C66769");
        a.put("codelist_coded_values", "[\"MILD\",\"MODERATE\",\"SEVERE\",\"GRADE 1\"]");
        a.put("codelist_extensible", "true");
        a.put("codelist_members", "[\"AESEV\",\"SEVRS\"]");
        return new StubMetadataProvider().variable("ADAE", a);
    }


    /** ADAE.ADURU over one codelist (UNIT): no {@code codelist_members}. */
    private static StubMetadataProvider single()
    {
        return new StubMetadataProvider().variable("ADAE",
                Map.of("name", "AESEV", "codelist", "UNIT", "codelist_coded_values",
                        "[\"MILD\",\"MODERATE\",\"SEVERE\"]", "codelist_extensible", "true"));
    }


    private static IDataTable adae()
    {
        return MockTable.of().name("ADAE").col("AESEV", "VERY BAD", "MILD").col("AETERM", "A", "B")
                .build();
    }


    private static Map<String, String> firstValues(RuleExecutionResult r)
    {
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
        assertTrue(r.hasViolations(), "the AESEV finding is the fixture's whole point");
        return r.getViolations().getFirst().getValues();
    }


    private static void assertNoMembersKey(Map<String, String> aValues)
    {
        assertTrue(!aValues.containsKey(MEMBERS_KEY), "no key of its own: " + aValues);
    }


    @Test
    @DisplayName("the per-row path names both codelists (red first: AESEV alone)")
    void perRowPathNamesEveryMember() throws Exception
    {
        RuleExecutionResult r = RuleRunnerCalls.execute(rule("Record", CT2002, CT2002_OUTPUT),
                adae(), _ -> null, "ADAE", multi(), null, null);
        Map<String, String> values = firstValues(r);
        assertEquals("VERY BAD", values.get("variable_value"));
        assertEquals("AESEV, SEVRS", values.get("library_variable_codelist"), values.toString());
        assertEquals("true", values.get("library_variable_codelist_extensible"));
        assertNoMembersKey(values);
        assertEquals(1, r.getViolations().size(), "MILD is in the union: one finding");
    }


    @Test
    @DisplayName("the Output_Variables projection of a column-level rule names both")
    void columnLevelProjectionNamesEveryMember() throws Exception
    {
        Rule rule = rule("Dataset", "var_codelist_extensible(\"LIBRARY\") == true",
                "[\"variable_name\",\"library_variable_codelist\"]");
        Map<String, String> values = firstValues(
                RuleRunnerCalls.execute(rule, adae(), _ -> null, "ADAE", multi(), null, null));
        assertEquals("AESEV, SEVRS", values.get("library_variable_codelist"), values.toString());
        assertNoMembersKey(values);
    }


    /**
     * The derived projection (no Output_Variables: the list derived from the library keys the Check
     * read, LibraryCodelistListRenderingTest (e)): a Check reading {@code var_codelist} reports
     * both members; one that does not reports no codelist key. The copy-everything fallback:
     * {@link #theCopyEverythingFallbackAddsNoMembersColumn}.
     */
    @Test
    @DisplayName("the derived projection names both members")
    void derivedProjectionNamesEveryMember() throws Exception
    {
        Rule notRead = rule("Dataset", "var_codelist_extensible(\"LIBRARY\") == true", null);
        Map<String, String> without = firstValues(
                RuleRunnerCalls.execute(notRead, adae(), _ -> null, "ADAE", multi(), null, null));
        assertNoMembersKey(without);
        Rule rule = rule("Dataset", "not empty(var_codelist(\"LIBRARY\"))"
                + " and var_codelist_extensible(\"LIBRARY\") == true", null);
        Map<String, String> values = firstValues(
                RuleRunnerCalls.execute(rule, adae(), _ -> null, "ADAE", multi(), null, null));
        assertEquals("AESEV, SEVRS", values.get("library_variable_codelist"), values.toString());
        assertNoMembersKey(values);
    }


    @Test
    @DisplayName("the Define universe (D1 path) names both")
    void defineUniverseNamesEveryMember() throws Exception
    {
        Rule rule = load("{\"Core\":{\"Id\":\"R1\"},\"Variable_Universe\":\"Define\","
                + "\"Sensitivity\":\"Dataset\",\"Check\":{\"all\":["
                + "{\"expression\":\"not empty(var_codelist(\\\"LIBRARY\\\"))\"}]},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":"
                + "[\"variable_name\",\"library_variable_codelist\"]}}");
        StubMetadataProvider define = new StubMetadataProvider().variable("ADAE",
                Map.of("name", "AESEV", "label", "Severity/Intensity"));
        Map<String, String> values = firstValues(
                RuleRunnerCalls.execute(rule, adae(), _ -> null, "ADAE", multi(), null, define));
        assertEquals("AESEV, SEVRS", values.get("library_variable_codelist"), values.toString());
        assertNoMembersKey(values);
    }


    @Test
    @DisplayName("the Define universe's derived projection adds no members column")
    void defineUniverseDerivedProjection() throws Exception
    {
        Rule rule = load("{\"Core\":{\"Id\":\"R1\"},\"Variable_Universe\":\"Define\","
                + "\"Sensitivity\":\"Dataset\",\"Check\":{\"all\":["
                + "{\"expression\":\"not empty(var_codelist(\\\"LIBRARY\\\"))\"}]},"
                + "\"Outcome\":{\"Message\":\"m\"}}");
        StubMetadataProvider define = new StubMetadataProvider().variable("ADAE",
                Map.of("name", "AESEV", "label", "Severity/Intensity"));
        Map<String, String> values = firstValues(
                RuleRunnerCalls.execute(rule, adae(), _ -> null, "ADAE", multi(), null, define));
        assertEquals("AESEV, SEVRS", values.get("library_variable_codelist"), values.toString());
        assertNoMembersKey(values);
    }


    /**
     * T2 MED-1: with every derived entry excluded the effective Output_Variables are empty and the
     * finding copies EVERY library key ({@code values.keySet().removeAll(excluded)}) -- the one
     * path where the provider's {@code codelist_members} could leak as a column. Column level and
     * the Define universe; the extensible flag proves the fallback ran.
     */
    @Test
    @DisplayName("the copy-everything fallback adds no members column")
    void theCopyEverythingFallbackAddsNoMembersColumn() throws Exception
    {
        String excluded = "[\"!variable_name\",\"!library_variable_codelist\"]";
        Map<String, String> column = firstValues(RuleRunnerCalls.execute(
                rule("Dataset", "not empty(var_codelist(\"LIBRARY\"))", excluded), adae(),
                _ -> null, "ADAE", multi(), null, null));
        assertEquals("true", column.get("library_variable_codelist_extensible"), column.toString());
        assertNoMembersKey(column);
        Rule define = load("{\"Core\":{\"Id\":\"R1\"},\"Variable_Universe\":\"Define\","
                + "\"Sensitivity\":\"Dataset\",\"Check\":{\"all\":["
                + "{\"expression\":\"not empty(var_codelist(\\\"LIBRARY\\\"))\"}]},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":" + excluded + "}}");
        StubMetadataProvider defineXml = new StubMetadataProvider().variable("ADAE",
                Map.of("name", "AESEV", "label", "Severity/Intensity"));
        Map<String, String> d1 = firstValues(RuleRunnerCalls.execute(define, adae(), _ -> null,
                "ADAE", multi(), null, defineXml));
        assertEquals("true", d1.get("library_variable_codelist_extensible"), d1.toString());
        assertNoMembersKey(d1);
    }


    @Test
    @DisplayName("the operand stays the first member (MC-D7)")
    void theOperandStaysTheFirstMember() throws Exception
    {
        Rule rule = rule("Record", "var_codelist(\"LIBRARY\") == \"AESEV\" and value() == \"MILD\"",
                "[\"variable_name\",\"variable_value\"]");
        Map<String, String> values = firstValues(
                RuleRunnerCalls.execute(rule, adae(), _ -> null, "ADAE", multi(), null, null));
        assertEquals("MILD", values.get("variable_value"));
    }


    @Test
    @DisplayName("a single-codelist field reports exactly what it did")
    void aSingleCodelistFieldIsUnchanged() throws Exception
    {
        Map<String, String> values = firstValues(
                RuleRunnerCalls.execute(rule("Record", CT2002, CT2002_OUTPUT), adae(), _ -> null,
                        "ADAE", single(), null, null));
        assertEquals("UNIT", values.get("library_variable_codelist"), values.toString());
        assertNoMembersKey(values);
    }
}
