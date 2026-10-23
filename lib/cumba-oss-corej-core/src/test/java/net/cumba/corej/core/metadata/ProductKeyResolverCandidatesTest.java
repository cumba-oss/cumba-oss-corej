package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The candidate list of a {@link ProductKeyResolver.Result.NotFound} (shown in the "nearest
 * candidates" failure message): at most ten keys, the keys sharing the token's first four
 * characters first in catalogue order, then the rest in catalogue order, each key once (CJ-2 W6
 * lane V, PERF / LOGIC rows of {@code nearestCandidates}; reasons in
 * {@code cj2-w0-equivalences.md}).
 */
class ProductKeyResolverCandidatesTest
{

    private static final List<String> OTHERS = List.of("standards/sdtmig/3-2",
            "standards/sdtmig/3-3");

    private static List<String> adamKeys(int aCount)
    {
        List<String> out = new ArrayList<>();
        for (int i = 1; i <= aCount; i++)
        {
            out.add(String.format("standards/adam/adam-x-%02d", i));
        }
        return out;
    }


    private static List<String> candidates(String aToken, List<String> aCatalogue)
    {
        ProductKeyResolver.Result r = ProductKeyResolver.resolve(aToken,
                new LinkedHashSet<>(aCatalogue));
        return assertInstanceOf(ProductKeyResolver.Result.NotFound.class, r).candidates();
    }


    @Test
    void probeMatchingKeysComeFirstAndTheListIsCappedAtTen()
    {
        List<String> catalogue = new ArrayList<>(OTHERS);
        catalogue.addAll(adamKeys(11));

        assertEquals(adamKeys(10), candidates("adamig-9-9", catalogue));
    }


    @Test
    void theFillUpAddsTheOtherKeysInCatalogueOrderAndNoKeyTwice()
    {
        List<String> catalogue = new ArrayList<>(OTHERS);
        catalogue.addAll(adamKeys(3));

        List<String> expected = new ArrayList<>(adamKeys(3));
        expected.addAll(OTHERS);
        assertEquals(expected, candidates("adamig-9-9", catalogue));
    }


    @Test
    void theFillUpStopsAtTen()
    {
        List<String> catalogue = new ArrayList<>(adamKeys(9));
        catalogue.addAll(OTHERS);
        catalogue.add("standards/sendig/3-1");

        List<String> expected = new ArrayList<>(adamKeys(9));
        expected.add(OTHERS.get(0));
        assertEquals(expected, candidates("adamig-9-9", catalogue));
        assertEquals(Set.copyOf(expected).size(), expected.size());
    }


    /**
     * CJ-2 W7 (lane F): a token of exactly three characters probes with all three — the four-
     * character probe is only cut from a longer token.
     */
    @Test
    void aThreeCharacterTokenProbesWithItsWholeSelf()
    {
        List<String> catalogue = new ArrayList<>(OTHERS);
        catalogue.add("standards/adam/adamig-1-3");

        assertEquals(List.of("standards/adam/adamig-1-3", OTHERS.get(0), OTHERS.get(1)),
                candidates("ada", catalogue));
    }
}
