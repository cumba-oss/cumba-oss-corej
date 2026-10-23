package net.cumba.corej.core.metadata.store.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.metadata.store.StoredClass;
import net.cumba.corej.core.metadata.store.StoredDataStructure;
import net.cumba.corej.core.metadata.store.StoredDataset;
import net.cumba.corej.core.metadata.store.StoredProduct;
import net.cumba.corej.core.metadata.store.StoredVariable;
import net.cumba.corej.core.metadata.store.StoredVariableSet;
import org.junit.jupiter.api.Test;

/**
 * {@link StoreErrata} locator and value-shape branches no other test reaches (CJ-2 W6 lane V): a
 * dataset published in two classes is corrected in both copies when they agree and is stale when
 * they differ, and an entry whose {@code expected} is not a list never applies.
 */
class StoreErrataReachTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String MODEL = "models/sdtm/1-7";

    private static final String ADAM = "standards/adam/adamig-1-3";

    private static StoreErrata register(String aEntriesJson) throws IOException
    {
        return StoreErrata.parse(MAPPER.readTree("{\"entries\": [" + aEntriesJson + "]}"));
    }


    private static StoredVariable var(String aName, String aLabel)
    {
        return StoredVariable.builder().name(aName).ordinal("1").label(aLabel).build();
    }


    /** A model whose RELREC dataset sits in two classes, with the given labels of RDOMAIN. */
    private static StoredProduct twoClassCopies(String aFirstLabel, String aSecondLabel)
    {
        StoredClass first = new StoredClass("Relationship", "Relationship", "1", List.of(),
                List.of(new StoredDataset("RELREC", "Related Records", "1", null,
                        List.of(var("RDOMAIN", aFirstLabel)), null, null)),
                null, List.of(), List.of(), List.of());
        StoredClass second = new StoredClass("Study Reference", "Study Reference", "2", List.of(),
                List.of(new StoredDataset("RELREC", "Related Records", "1", null,
                        List.of(var("RDOMAIN", aSecondLabel)), null, null)),
                null, List.of(), List.of(), List.of());
        return StoredProduct.builder().key(MODEL).classes(List.of(first, second)).build();
    }

    private static final String RELABEL = """
            {"id":"r.1","issue":"#1","product":"models/sdtm/1-7","kind":"set-attribute",
             "where":{"dataset":"RELREC","variable":"RDOMAIN"},"attribute":"label",
             "expected":"Related Domain Abbreviation","corrected":"Related Domain"}
            """;

    @Test
    void agreeingCopiesInTwoClassesAreBothCorrected() throws IOException
    {
        StoreErrata.Outcome out = register(RELABEL).apply(
                Map.of(MODEL,
                        twoClassCopies("Related Domain Abbreviation",
                                "Related Domain Abbreviation")),
                Set.of(), StoreErrata.SOURCE_PICKLE);

        assertEquals(List.of("r.1"), out.applied(), out.stale().toString());
        StoredProduct m = out.products().get(MODEL);
        assertEquals(List.of("Related Domain", "Related Domain"), m.classes().stream()
                .map(c -> c.datasets().get(0).variables().get(0).label()).toList());
    }


    @Test
    void differingCopiesInTwoClassesAreStale() throws IOException
    {
        StoredProduct diverged = twoClassCopies("Related Domain Abbreviation", "RDOMAIN (revised)");
        StoreErrata.Outcome out = register(RELABEL).apply(Map.of(MODEL, diverged), Set.of(),
                StoreErrata.SOURCE_PICKLE);

        assertEquals(List.of(), out.applied());
        assertEquals(1, out.stale().size(), out.stale().toString());
        assertTrue(
                out.stale().get(0).contains("the copies of RELREC.RDOMAIN in " + MODEL + " differ"),
                out.stale().get(0));
        assertEquals(diverged, out.products().get(MODEL));
    }


    /**
     * A remove-set whose {@code expected} variable list is not a list is malformed: it is stale,
     * never applied — not even to an empty set, whose variable list a missing expectation must not
     * match.
     */
    @Test
    void aRemoveSetWhoseExpectedIsNoListNeverApplies() throws IOException
    {
        StoredVariableSet empty = new StoredVariableSet("Empty", "Empty Set", "1", List.of(), null);
        StoredDataStructure bds = new StoredDataStructure("BDS", "Basic Data Structure", "1", "BDS",
                null, List.of(empty), null);
        StoredProduct adam = StoredProduct.builder().key(ADAM).dataStructures(List.of(bds)).build();

        StoreErrata.Outcome out = register("""
                {"id":"x.1","issue":"#2","product":"standards/adam/adamig-1-3","kind":"remove-set",
                 "where":{"structure":"BDS","set":"Empty"},"expected":"none"}
                """).apply(Map.of(ADAM, adam), Set.of(), StoreErrata.SOURCE_PICKLE);

        assertEquals(List.of(), out.applied());
        assertEquals(1, out.stale().size(), out.stale().toString());
        assertEquals(adam, out.products().get(ADAM));
    }
}
