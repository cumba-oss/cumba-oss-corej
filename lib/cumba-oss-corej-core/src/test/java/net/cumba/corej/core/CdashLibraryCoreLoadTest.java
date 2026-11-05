package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import net.cumba.corej.core.model.Rule;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-corej-engine-cdash-metadata} CE-Q1 / C-8 — the load errors of the library core reads:
 * {@code required_variables()} / {@code expected_variables()} in a package whose primary standard
 * is a CDASH IG (CDASHIG states no {@code Req} / {@code Exp} core, catalog {@code Q361}), and a
 * {@code get_column_order_from_library(core=[…])} value outside the package standard's vocabulary
 * ({@code Req} / {@code Exp} / {@code Perm} on SDTM, {@code HR} / {@code R/C} / {@code O} on CDASH,
 * none on ADaM). The compile seam holds {@code core=} to a list literal of the union vocabulary in
 * every package, the standard's own vocabulary is the loader's.
 */
class CdashLibraryCoreLoadTest
{

    private static @Nullable String loadError(@Nullable String aStandard, String aCheck)
        throws IOException
    {
        String standards = aStandard == null ? ""
                : "\"standards\": [{\"id\": \"" + aStandard + "\", \"role\": \"primary\"}],";
        String json = """
                {%s "rules": {"R-1": {
                  "Core": {"Id": "R-1", "Status": "Published", "Version": "1"},
                  "Executability": "Fully Executable",
                  "Scope": {"Domains": {"Include": ["AE"]}},
                  "Bindings": [{"name": "$list", "expression": "%s"}],
                  "Check": {"expression": "count($list) > 0"},
                  "Outcome": {"Message": "m"}}}}
                """.formatted(standards, aCheck.replace("\"", "\\\""));
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("R-1");
        assertNotNull(rule);
        return rule.getLoadError();
    }


    private static void assertLoadError(@Nullable String aStandard, String aBinding,
            String aFragment)
        throws IOException
    {
        String error = loadError(aStandard, aBinding);
        assertNotNull(error, () -> aBinding + " in " + aStandard + " must not load");
        assertTrue(error.contains(aFragment), () -> "the load error names the cause: " + error);
    }


    private static void assertLoads(@Nullable String aStandard, String aBinding) throws IOException
    {
        assertNull(loadError(aStandard, aBinding), aBinding + " in " + aStandard);
    }


    @Test
    void theCoreObligationsAreALoadErrorInACdashPackage_only() throws IOException
    {
        assertLoadError("cdashig/2-3", "required_variables()", "CDASHIG states no Req / Exp core");
        assertLoadError("cdashig/2-1", "expected_variables()", "CDASHIG states no Req / Exp core");
        assertLoadError("tig/1-0/cdash", "required_variables()", "states no Req / Exp core");
        assertLoads("sdtmig/3-4", "required_variables()");
        assertLoads(null, "required_variables()");
    }


    @Test
    void aCoreValueIsHeldToThePackageStandardsVocabulary() throws IOException
    {
        assertLoads("cdashig/2-3", "get_column_order_from_library(core=[\"HR\", \"R/C\"])");
        assertLoads("sdtmig/3-4", "get_column_order_from_library(core=[\"Req\", \"Exp\"])");
        assertLoads("tig/1-0/sdtm", "get_column_order_from_library(core=[\"Perm\"])");
        assertLoadError("cdashig/2-3", "get_column_order_from_library(core=[\"Req\"])",
                "not a core value that standard serves");
        assertLoadError("sdtmig/3-4", "get_column_order_from_library(core=[\"HR\"])",
                "not a core value that standard serves");
        assertLoadError("adamig/1-3", "get_column_order_from_library(core=[\"Req\"])",
                "not on a structure-keyed (ADaM) run");
        // a package that declares no standard is held to the union only
        assertLoads(null, "get_column_order_from_library(core=[\"HR\", \"Req\"])");
        assertLoads("cdashig/2-3", "get_column_order_from_library()");
    }


    @Test
    void theCompileSeamHoldsCoreToAStaticListOfTheUnion() throws IOException
    {
        assertLoadError(null, "get_column_order_from_library(core=[\"XX\"])", "unknown `core`");
        assertLoadError(null, "get_column_order_from_library(core=[\"hr\"])", "unknown `core`");
        assertLoadError(null, "get_column_order_from_library(core=[])", "names no value");
        assertLoadError(null, "get_column_order_from_library(core=[AETERM])", "string literal");
        assertLoadError(null, "get_column_order_from_library(core=\"HR\")", "static list");
    }
}
