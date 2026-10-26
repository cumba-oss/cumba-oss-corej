package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import net.cumba.corej.core.model.Rule;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * CJ-2 C128 / C129 (owner 2026-10-23): a column / qualified name that starts or ends with a dot is
 * a load error everywhere — one check for both ends (it also covers C136, a dot-led {@code colref}
 * in a filter). Before, such a name was read three ways: unqualified, split with an empty dataset
 * half, or refused as "the qualified column" by the Supp_Keys gate.
 */
class DotEndedColumnNameLoadErrorTest
{

    private static Rule load(String check) throws IOException
    {
        String json = "{\"rules\":{\"R\":{\"Core\":{\"Id\":\"R\"},\"Check\":{\"expression\":\""
                + check.replace("\\", "\\\\").replace("\"", "\\\"")
                + "\"},\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("R");
        assertNotNull(rule);
        return rule;
    }


    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> dotEnded()
    {
        return java.util.stream.Stream.of(
                org.junit.jupiter.params.provider.Arguments.of("`.AESEQ` == 1",
                        "'.AESEQ', which starts with a dot"),
                org.junit.jupiter.params.provider.Arguments.of("`AE.` == \"x\"",
                        "'AE.', which ends with a dot"),
                org.junit.jupiter.params.provider.Arguments.of("`SUPPAE.` == \"x\"",
                        "'SUPPAE.', which ends with a dot"),
                org.junit.jupiter.params.provider.Arguments.of("colref(\".AEOUT\") == \"x\"",
                        "'.AEOUT', which starts with a dot"),
                org.junit.jupiter.params.provider.Arguments.of("var_exists(\"AE.\")",
                        "'AE.', which ends with a dot"));
    }


    @ParameterizedTest(name = "{0}")
    @org.junit.jupiter.params.provider.MethodSource("dotEnded")
    void aDotEndedColumnNameIsALoadError(String check, String named) throws IOException
    {
        String error = load(check).getLoadError();
        assertNotNull(error, check);
        assertTrue(error.contains(
                "names the column " + named + " — no column name may start or end with '.'"),
                error);
    }


    /**
     * Review RB3 M1: the report columns are a surface that names a column too — an included
     * {@code Output_Variables} entry and the name a {@code !} exclusion withholds. Red-first: at
     * {@code ad2ddcaf} {@code ".X"} and {@code "AE."} loaded clean (the projection read {@code .X}
     * as the plain column {@code X}).
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value =
    {
            ".AESEQ|.AESEQ|starts", "AE.|AE.|ends", "!AETERM.|AETERM.|ends"
    })
    void aDotEndedOutputVariableIsALoadError(String entry, String name, String end)
        throws IOException
    {
        String named = "'" + name + "', which " + end + " with a dot";
        String json = "{\"rules\":{\"R\":{\"Core\":{\"Id\":\"R\"},\"Check\":{\"expression\":"
                + "\"AESEQ == 1\"},\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":"
                + "[\"USUBJID\",\"" + entry + "\"]}}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("R");
        assertNotNull(rule);
        String error = rule.getLoadError();
        assertNotNull(error, entry);
        assertTrue(error.contains("Outcome.Output_Variables entry names the column " + named
                + " — no column name may start or end with '.'"), error);
    }


    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value =
    {
            "AE.AESEQ == 1", "AESEQ == 1", "colref(\"AETERM\") == \"x\""
    })
    void aDottedQualifiedOrPlainNameLoads(String check) throws IOException
    {
        assertNull(load(check).getLoadError(), check);
    }
}
