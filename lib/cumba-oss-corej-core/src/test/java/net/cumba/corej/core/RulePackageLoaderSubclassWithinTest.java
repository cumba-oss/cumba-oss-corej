package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;
import net.cumba.cdisc.metadata.store.standards.AdamDataStructureDetector;
import net.cumba.corej.core.model.Rule;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * EG-SCOPE-01 ({@code PLAN-corej-engine-pack-l-gaps} §3.9, EP-Q3 (a)): the loader's checks on
 * {@code Scope.Subclasses.Within}. Its tokens are <b>data-structure</b> tokens
 * ({@link AdamDataStructureDetector#STRUCTURE_TOKENS}, not the subclass vocabulary); a
 * {@code Within} that qualifies no {@code Include} / {@code Exclude} is a no-op key and refused, as
 * the unknown-keys gate refuses every key that would do nothing; an empty or {@code ALL}
 * {@code Within} is refused for the same reason.
 */
class RulePackageLoaderSubclassWithinTest
{

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String ID = "T-WITHIN";

    private static final String KNOWN_STRUCTURES = new TreeSet<>(
            AdamDataStructureDetector.STRUCTURE_TOKENS).toString();

    private static final String NO_OP = "[" + ID + "] Scope.Subclasses.Within needs an Include"
            + " or an Exclude beside it: alone it qualifies no subclass list and changes nothing;"
            + " remove it or add the subclass list it qualifies.";

    private static Rule load(Map<String, Object> subclasses) throws IOException
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", ID));
        rule.put("Check", Map.of("expression", "AESEV == \"x\""));
        rule.put("Scope", Map.of("Subclasses", subclasses));
        rule.put("Outcome", Map.of("Message", "m"));
        String json = JSON.writeValueAsString(Map.of("rules", Map.of("x", rule)));
        Rule loaded = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(json)).getRules()
                .get("x");
        assertNotNull(loaded, json);
        return loaded;
    }


    static Stream<Arguments> withinShapes()
    {
        return Stream.of(
                // the PMDA group A-C shape loads and binds
                Arguments.of(Map.of("Include", List.of("ADVERSE EVENT"), "Within",
                        List.of("OCCURRENCE DATA STRUCTURE")), null),
                Arguments.of(Map.of("Exclude", List.of("ADVERSE EVENT"), "Within",
                        List.of("MEDICAL DEVICE OCCURRENCE DATA STRUCTURE",
                                "BASIC DATA STRUCTURE")),
                        null),
                // a subclass token is not a structure token
                Arguments.of(
                        Map.of("Include", List.of("ADVERSE EVENT"), "Within",
                                List.of("ADVERSE EVENT")),
                        "[" + ID + "] Scope.Subclasses.Within entry 'ADVERSE EVENT' is not an"
                                + " exact known token (known: " + KNOWN_STRUCTURES + ")"),
                Arguments.of(
                        Map.of("Include", List.of("ADVERSE EVENT"), "Within", List.of("OCCDS")),
                        "[" + ID + "] Scope.Subclasses.Within entry 'OCCDS' is not an exact"
                                + " known token (known: " + KNOWN_STRUCTURES + ")"),
                Arguments.of(Map.of("Include", List.of("ADVERSE EVENT"), "Within", List.of("ALL")),
                        "[" + ID + "] Scope.Subclasses.Within must not contain the ALL sentinel"
                                + " (every dataset would be within it, so it would change"
                                + " nothing; remove Within instead)"),
                Arguments.of(Map.of("Include", List.of("ADVERSE EVENT"), "Within", List.of()),
                        "[" + ID + "] Scope.Subclasses.Within is empty: an empty list puts no"
                                + " dataset within it, so it would change nothing; remove it or"
                                + " name a data structure."),
                // Within alone, or beside an Include that restricts nothing
                Arguments.of(Map.of("Within", List.of("OCCURRENCE DATA STRUCTURE")), NO_OP),
                Arguments.of(Map.of("Include", List.of(), "Exclude", List.of(), "Within",
                        List.of("OCCURRENCE DATA STRUCTURE")), NO_OP),
                Arguments.of(Map.of("Include", List.of("ALL"), "Within",
                        List.of("OCCURRENCE DATA STRUCTURE")), NO_OP));
    }


    @ParameterizedTest(name = "{0}")
    @MethodSource("withinShapes")
    void theLoaderJudgesWithin(Map<String, Object> subclasses, @Nullable String expected)
        throws IOException
    {
        Rule rule = load(subclasses);
        assertEquals(expected, rule.getLoadError(), subclasses::toString);
        if (expected == null)
        {
            assertEquals(subclasses.get("Within"), rule.getScope().getSubclasses().getWithin(),
                    "Within is bound, not dropped as an unknown key");
        }
    }
}
