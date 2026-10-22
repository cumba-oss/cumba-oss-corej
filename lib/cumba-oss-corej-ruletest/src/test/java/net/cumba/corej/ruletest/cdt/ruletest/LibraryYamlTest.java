package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The {@code #library-include} YAML sidecar reader: each domain key reaches its builder slot, the
 * codelist's own attributes are read on either key, and malformed shapes are refused with a message
 * naming where (CJ-2 ruletest).
 */
class LibraryYamlTest
{

    private static MapBackedLibraryMetadataProvider merge(String aYaml) throws IOException
    {
        MapBackedLibraryMetadataProvider.Builder b = MapBackedLibraryMetadataProvider.builder();
        LibraryYaml.merge(b, new ByteArrayInputStream(aYaml.getBytes(StandardCharsets.UTF_8)),
                "lib.yaml");
        return b.build();
    }


    private static String refusal(String aYaml)
    {
        return assertThrows(RuleTestCdtException.class, () -> merge(aYaml)).getMessage();
    }


    @Test
    void everyDomainVariableListReachesItsSlot() throws IOException
    {
        MapBackedLibraryMetadataProvider p = merge("""
                domains:
                  LB:
                    required-variables: [ STUDYID, LBSEQ ]
                    expected-variables: [ LBTEST ]
                    column-order:       [ STUDYID, DOMAIN, USUBJID ]
                    model-column-order: [ STUDYID, DOMAIN ]
                """);
        assertEquals(List.of("STUDYID", "LBSEQ"), p.getRequiredVariables("LB"));
        assertEquals(List.of("LBTEST"), p.getExpectedVariables("LB"));
        assertEquals(List.of("STUDYID", "DOMAIN", "USUBJID"), p.getColumnOrder("LB"));
        assertEquals(Map.of("LB", List.of("STUDYID", "DOMAIN")), p.getModelColumnOrderMap());
    }


    @Test
    void anUnknownDomainKeyIsRefused()
    {
        assertEquals("lib.yaml: unknown domain 'LB' key 'required-variable'",
                refusal("domains:\n  LB:\n    required-variable: [ STUDYID ]\n"));
    }


    @Test
    void theCodelistsOwnAttributesAreReadOnEitherKey() throws IOException
    {
        MapBackedLibraryMetadataProvider p = merge("""
                codelists:
                  NY:
                    terms: [ Y, N ]
                    pref: "No Yes Response"
                  SEX:
                    terms: [ M, F ]
                    ccode: C66731
                  RACE:
                    terms: [ ASIAN ]
                """);
        assertEquals(
                Map.of("NY", Map.of("pref", "No Yes Response"), "SEX", Map.of("ccode", "C66731")),
                p.getCodelistMetaMap());
    }


    @Test
    void aMappingKeyContainingAnEqualsSignIsRefusedWhereverItSits()
    {
        assertEquals("lib.yaml: NY.term-mappings key '=Y' must not contain '='",
                refusal("codelists:\n  NY:\n    term-mappings: { \"=Y\": \"Yes\" }\n"));
        assertEquals("lib.yaml: NY.term-mappings key 'Y=1' must not contain '='",
                refusal("codelists:\n  NY:\n    term-mappings: { \"Y=1\": \"Yes\" }\n"));
    }


    @Test
    void aMalformedListEntryIsNamedByItsIndex()
    {
        assertEquals("lib.yaml: LB.variables[1] must be a mapping", refusal("""
                domains:
                  LB:
                    variables:
                      - { name: LBORRES, role: Result }
                      - LBSTRESC
                """));
        assertEquals("lib.yaml: LB.model-variables[2] must be a mapping", refusal("""
                domains:
                  LB:
                    model-variables:
                      - { name: "--DTC", role: Timing }
                      - { name: "--SEQ", role: Identifier }
                      - [ not, a, mapping ]
                """));
    }
}
