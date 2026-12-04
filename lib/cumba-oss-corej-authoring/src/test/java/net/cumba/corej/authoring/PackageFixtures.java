package net.cumba.corej.authoring;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A synthetic rule map for the packaging tests: minimal, valid checks (an authored
 * {@code Sensitivity}, so no derivation is needed), keyed as the corpus's tree reader keys them.
 */
final class PackageFixtures
{

    /**
     * A {@code package-standards.json}: SDTMIG declares its library standard, nothing else does.
     */
    static final String STANDARDS_MAP = """
            {
              "_about" : "a fixture",
              "standards" : {
                "SDTMIG" : { "primary" : [ "sdtmig/{version}" ] }
              }
            }
            """;

    private PackageFixtures()
    {
    }


    /**
     * A check text naming {@code someStandards} (the YAML of the entries under one CDISC authority,
     * each line already indented by six spaces).
     */
    static String check(String anId, String anExecutability, String someStandards)
    {
        return """
                Core:
                  Id: %s
                  Version: "1"
                Executability: "%s"
                Sensitivity: "Record"
                Standards:
                  - Organization: "CDISC"
                    Standards:
                %s
                Scope:
                  Domains:
                    Include:
                      - AE
                Check:
                  expression: 'empty(AETERM)'
                Source:
                  Document: "dropped by the release shape"
                Outcome:
                  Message: "m"
                """.formatted(anId, anExecutability, someStandards.stripTrailing());
    }


    /** {@link #check} of an executable rule. */
    static String check(String anId, String someStandards)
    {
        return check(anId, "Fully Executable", someStandards);
    }


    /** One complete {@code Standards} entry with one reference. */
    static String entry(String aName, String aVersion, String aRuleIdentifier)
    {
        return "      - Name: \"" + aName + "\"\n        Version: \"" + aVersion + "\"\n"
                + "        References:\n          - Rule_Identifier:\n              Id: \""
                + aRuleIdentifier + "\"\n";
    }


    static JsonNode yaml(String aText)
    {
        try
        {
            return AuthoredRuleAssembler.readYamlTree(aText);
        }
        catch (JsonProcessingException e)
        {
            throw new UncheckedIOException(e);
        }
    }


    /** The rule map of check texts, keyed by {@code Core.Id} as the corpus reader keys it. */
    static Map<String, JsonNode> checks(String... someCheckTexts)
    {
        Map<String, JsonNode> out = new LinkedHashMap<>();
        for (String text : someCheckTexts)
        {
            JsonNode node = yaml(text);
            out.put(PackageAssembler.checkKey(node), node);
        }
        return out;
    }


    static PackageStandardsMap standards()
    {
        try
        {
            return PackageStandardsMap.parse(STANDARDS_MAP, "the fixture");
        }
        catch (IOException e)
        {
            throw new UncheckedIOException(e);
        }
    }
}
