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
        return load(subclasses, null);
    }


    private static Rule load(Map<String, Object> subclasses,
            @Nullable Map<String, Object> dataStructures)
        throws IOException
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", ID));
        rule.put("Check", Map.of("expression", "AESEV == \"x\""));
        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("Subclasses", subclasses);
        if (dataStructures != null)
        {
            scope.put("Data_Structures", dataStructures);
        }
        rule.put("Scope", scope);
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

    private static final String OCCDS = AdamDataStructureDetector.OCCDS;

    private static final String BDS = AdamDataStructureDetector.BDS;

    private static final String AE = "ADVERSE EVENT";

    /**
     * T2 E-L2: a {@code Within} that can never match. A {@code Within} entry no structure the
     * rule's {@code Data_Structures} admits can carry (with the structure set's is-a), and a
     * subclass entry no {@code Within} structure can carry (a subclass belongs to one structure:
     * {@code TIME-TO-EVENT} to a BDS dataset, {@code ADVERSE EVENT} to an OCCDS one), would change
     * nothing — refused, naming the rule.
     */
    static Stream<Arguments> unsatisfiableWithin()
    {
        return Stream.of(
                // the finding's two scenarios
                Arguments.of(Map.of("Include", List.of(AE), "Within", List.of(OCCDS)),
                        Map.of("Include", List.of(BDS)),
                        "[" + ID + "] Scope.Subclasses.Within entry '" + OCCDS + "' can never"
                                + " match: Scope.Data_Structures admits no dataset of that"
                                + " structure, so the subclass lists would never apply to one;"
                                + " remove the entry or align Data_Structures."),
                Arguments.of(Map.of("Exclude", List.of("TIME-TO-EVENT"), "Within", List.of(OCCDS)),
                        null,
                        "[" + ID + "] Scope.Subclasses.Exclude entry 'TIME-TO-EVENT' can never"
                                + " occur within Scope.Subclasses.Within [" + OCCDS + "]: that"
                                + " subclass is carried only by a " + BDS + " dataset; remove"
                                + " the entry or name its structure in Within."),
                // an Exclude that removes the Within structure, is-a included
                Arguments.of(Map.of("Include", List.of(AE), "Within", List.of(OCCDS)),
                        Map.of("Exclude", List.of(OCCDS)),
                        "[" + ID + "] Scope.Subclasses.Within entry '" + OCCDS + "' can never"
                                + " match: Scope.Data_Structures admits no dataset of that"
                                + " structure, so the subclass lists would never apply to one;"
                                + " remove the entry or align Data_Structures."),
                Arguments.of(Map.of("Include", List.of("TIME-TO-EVENT"), "Within", List.of(OCCDS)),
                        null,
                        "[" + ID + "] Scope.Subclasses.Include entry 'TIME-TO-EVENT' can never"
                                + " occur within Scope.Subclasses.Within [" + OCCDS + "]: that"
                                + " subclass is carried only by a " + BDS + " dataset; remove"
                                + " the entry or name its structure in Within."),
                // satisfiable: the is-a reaches the Within structure, the PMDA group B shape
                Arguments.of(Map.of("Include", List.of(AE), "Within", List.of(OCCDS)),
                        Map.of("Include", List.of(AdamDataStructureDetector.MEDICAL_DEVICE_OCCDS)),
                        null),
                Arguments.of(Map.of("Include", List.of(AE), "Within", List.of(OCCDS)),
                        Map.of("Exclude",
                                List.of(AdamDataStructureDetector.ADSL, BDS,
                                        AdamDataStructureDetector.DEVICE_LEVEL_ANALYSIS_DATASET)),
                        null),
                Arguments.of(Map.of("Exclude", List.of("MEDICAL DEVICE TIME-TO-EVENT"), "Within",
                        List.of(AdamDataStructureDetector.MEDICAL_DEVICE_BDS)), null, null),
                Arguments.of(Map.of("Include", List.of(AE, "TIME-TO-EVENT"), "Within",
                        List.of(OCCDS, BDS)), Map.of("Include", List.of("ALL")), null));
    }


    @ParameterizedTest(name = "{0} / {1}")
    @MethodSource("unsatisfiableWithin")
    void theLoaderRefusesAWithinThatCanNeverMatch(Map<String, Object> subclasses,
            @Nullable Map<String, Object> dataStructures, @Nullable String expected)
        throws IOException
    {
        assertEquals(expected, load(subclasses, dataStructures).getLoadError(),
                () -> subclasses + " / " + dataStructures);
    }


    /**
     * The structure a subclass belongs to is the loader's copy of the detector's private
     * precondition; this pins the copy to the detector's own answer, probed through its public
     * declared tier: a declared subclass survives on exactly the structures that carry it.
     */
    @org.junit.jupiter.api.Test
    void theSubclassStructuresAgreeWithTheDetector()
    {
        for (String subclass : net.cumba.cdisc.metadata.store.standards.AdamSubclassDetector.SUBCLASS_TOKENS)
        {
            for (String structure : AdamDataStructureDetector.STRUCTURE_TOKENS)
            {
                List<String> set = AdamDataStructureDetector.structureSet(structure);
                boolean detectorCarries = net.cumba.cdisc.metadata.store.standards.AdamSubclassDetector
                        .resolve(set, List.of(), List.of(subclass), true).contains(subclass);
                assertEquals(detectorCarries, RulePackageLoader.subclassCarriedBy(subclass, set),
                        subclass + " on " + set);
            }
        }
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
