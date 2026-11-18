package net.cumba.corej.core.gen;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link TokenExpander#projectedExpansionCount}'s saturation (UNREACHABLE-AUDIT group 2): a product
 * above {@code 2^63} takes crafted input (64 directives of two bindings each, or seven of a
 * thousand), far past the expansion cap — and the cap exists for exactly that case, so the product
 * saturates at {@link Long#MAX_VALUE} instead of wrapping small or negative.
 */
class TokenExpanderProjectedCountTest
{

    private static List<List<Integer>> directives(int aCount, int aBindings)
    {
        return Collections.nCopies(aCount, Collections.nCopies(aBindings, 0));
    }


    @Test
    void theProductBelowTheLimitIsExact()
    {
        assertEquals(1L << 62, TokenExpander.projectedExpansionCount(directives(62, 2)));
        assertEquals(1L, TokenExpander.projectedExpansionCount(List.of()));
        assertEquals(0L,
                TokenExpander
                        .projectedExpansionCount(List.of(List.of(1, 2), List.of(), List.of(3))),
                "an empty directive binds nothing");
    }


    /**
     * The saturation test's edge: before the last directive the product is exactly
     * {@code Long.MAX_VALUE / 2} ({@code 2^62 - 1 = (2^31 - 1) * 3 * 715827883}), so doubling it
     * still fits ({@code 2^63 - 2}) and must be answered exactly, not saturated.
     */
    @Test
    void aProductAtTheEdgeIsExact()
    {
        List<List<Integer>> edge = List.of(Collections.nCopies(Integer.MAX_VALUE, 0),
                Collections.nCopies(3, 0), Collections.nCopies(715_827_883, 0),
                Collections.nCopies(2, 0));
        assertEquals(Long.MAX_VALUE - 1, TokenExpander.projectedExpansionCount(edge));
    }


    @Test
    void aProductPastTheLimitSaturates()
    {
        assertEquals(Long.MAX_VALUE, TokenExpander.projectedExpansionCount(directives(63, 2)),
                "2^63: the first product a long cannot hold");
        assertEquals(Long.MAX_VALUE, TokenExpander.projectedExpansionCount(directives(64, 2)),
                "2^64 wraps to 0 unsaturated");
        assertEquals(Long.MAX_VALUE, TokenExpander.projectedExpansionCount(directives(7, 1000)),
                "10^21");
    }
}
