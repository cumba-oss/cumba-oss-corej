package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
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


    /**
     * The load error of a rule whose Check is {@code aCheck} as written (an expression, or a JSON
     * {@code all} / {@code any} / {@code not} tree), with no binding, in a package whose standards
     * block is {@code aStandards} (JSON array text).
     */
    private static @Nullable String checkLoadError(String aStandards, String aCheck)
        throws IOException
    {
        String check = aCheck.startsWith("{") ? aCheck
                : "{\"expression\": \"" + aCheck.replace("\"", "\\\"") + "\"}";
        String json = """
                {"standards": %s, "rules": {"R-1": {
                  "Core": {"Id": "R-1", "Status": "Published", "Version": "1"},
                  "Executability": "Fully Executable",
                  "Scope": {"Domains": {"Include": ["AE"]}},
                  "Check": %s,
                  "Outcome": {"Message": "m"}}}}
                """.formatted(aStandards, check);
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("R-1");
        assertNotNull(rule);
        return rule.getLoadError();
    }


    private static String primary(String aStandard)
    {
        return "[{\"id\": \"" + aStandard + "\", \"role\": \"primary\"}]";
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


    /**
     * The call is found wherever the rule writes it: in the Check itself (no binding), at any depth
     * of the expression — under {@code and} / {@code or} / {@code not}, either side of a
     * comparison, an argument, a keyword argument, a list element — and in every level of an
     * {@code all} / {@code any} / {@code not} Check tree.
     */
    @Test
    void aCoreReadIsJudgedWhereverTheCheckWritesIt() throws IOException
    {
        String cdash = primary("cdashig/2-3");
        for (String check : java.util.List.of("count(required_variables()) > 0",
                "AETERM == \"a\" and count(required_variables()) > 0",
                "AETERM == \"a\" or count(required_variables()) > 0",
                "not (count(required_variables()) > 0)", "0 < count(required_variables())",
                "AETERM in [required_variables()]",
                "AETERM in get_column_order_from_library(library_domain=upper(required_variables()))",
                "{\"all\": [{\"expression\": \"not empty(AETERM)\"},"
                        + " {\"expression\": \"count(required_variables()) > 0\"}]}",
                "{\"any\": [{\"expression\": \"count(required_variables()) > 0\"}]}",
                "{\"not\": {\"expression\": \"count(required_variables()) > 0\"}}"))
        {
            String error = checkLoadError(cdash, check);
            assertNotNull(error, check);
            assertTrue(
                    error.startsWith("[R-1] required_variables() in a package of standard"
                            + " cdashig/2-3: CDASHIG states no Req / Exp core"),
                    () -> check + " -> " + error);
        }
        assertNull(checkLoadError(primary("sdtmig/3-4"), "count(required_variables()) > 0"));
    }


    /**
     * The package's standard is its PRIMARY entry, wherever it stands in the standards block; a
     * block with no primary holds the call to the union vocabulary.
     */
    @Test
    void theVocabularyIsThePrimaryStandardsOnly() throws IOException
    {
        String companionFirst = "[{\"id\": \"sdtmig/3-4\", \"role\": \"companion\"},"
                + " {\"id\": \"cdashig/2-3\", \"role\": \"primary\"}]";
        String error = checkLoadError(companionFirst, "count(required_variables()) > 0");
        assertNotNull(error);
        assertTrue(error.contains("standard cdashig/2-3"), error);
        assertNull(checkLoadError("[{\"id\": \"cdashig/2-3\", \"role\": \"companion\"}]",
                "count(required_variables()) > 0"), "no primary: the union");
        assertNull(
                checkLoadError("[{\"id\": \"define/2-1\", \"role\": \"primary\"}]",
                        "AETERM in get_column_order_from_library(core=[\"HR\", \"Req\"])"),
                "another primary standard: the union");
    }


    /**
     * Every SDTM-family primary — SENDIG and the TIG SDTM / SEND legs too — serves Req/Exp/Perm.
     */
    @Test
    void theSdtmFamilyVocabularyHoldsOnEveryOfItsStandards() throws IOException
    {
        for (String standard : java.util.List.of("sdtmig/3-4", "sendig/3-1", "tig/1-0/sdtm",
                "tig/1-0/send"))
        {
            assertEquals(
                    "[R-1] get_column_order_from_library(core=[HR]) in a package of standard "
                            + standard + ": not a core value that standard serves; expected one of"
                            + " [Exp, Perm, Req]",
                    checkLoadError(primary(standard),
                            "AETERM in get_column_order_from_library(core=[\"HR\"])"),
                    standard);
            assertNull(checkLoadError(primary(standard),
                    "AETERM in get_column_order_from_library(core=[\"Perm\"])"), standard);
        }
    }


    /**
     * {@code referenced_library_variables(core=…)} is held to the vocabulary as
     * {@code get_column_order_from_library} is; {@code library_domain=} is refused on ADaM for the
     * column-order call (G-517), and {@code core=} there with its own message.
     */
    @Test
    void theLibraryReadsAreJudgedByTheirOwnArguments() throws IOException
    {
        assertEquals(
                "[R-1] referenced_library_variables(core=[Req]) in a package of standard"
                        + " cdashig/2-3: not a core value that standard serves; expected one of"
                        + " [HR, O, R/C]",
                checkLoadError(primary("cdashig/2-3"),
                        "referenced_library_variables(name=AETERM, core=[\"Req\"]) == 0"));
        assertEquals("[R-1] get_column_order_from_library(library_domain=...) in a package of"
                + " standard adamig/1-3: library_domain= is served on SDTM-family and CDASH runs"
                + " only, not on a structure-keyed (ADaM) run",
                checkLoadError(primary("adamig/1-3"),
                        "AVAL in get_column_order_from_library(library_domain=\"AE\")"));
        assertNull(checkLoadError(primary("sdtmig/3-4"),
                "AETERM in get_column_order_from_library(library_domain=\"AE\")"));
        assertEquals("[R-1] get_column_order_from_library(core=...) in a package of standard"
                + " adamig/1-3: core= is served on SDTM-family and CDASH runs only, not on a"
                + " structure-keyed (ADaM) run",
                checkLoadError(primary("adamig/1-3"),
                        "AVAL in get_column_order_from_library(core=[\"Req\"])"));
        assertEquals("[R-1] referenced_library_variables(core=...) in a package of standard"
                + " tig/1-0/adam: core= is served on SDTM-family and CDASH runs only, not on a"
                + " structure-keyed (ADaM) run",
                checkLoadError(primary("tig/1-0/adam"),
                        "referenced_library_variables(name=AVAL, core=[\"Req\"]) == 0"));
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
