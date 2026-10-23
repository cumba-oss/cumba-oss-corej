package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * {@link UsageRestrictions#parse} returns the same instance for a repeated text while its cache has
 * room — the javadoc's promise (CJ-2 W6 lane V, PERF row of the cache fill;
 * {@code cj2-w0-equivalences.md} marks it KILLABLE).
 *
 * <p>
 * ⚠ The cache is process-wide and bounded, and {@code UsageRestrictionsTest} deliberately fills it
 * past the bound, after which no text is cached at all. The memo is cleared first so the promise is
 * observable whatever ran before; clearing a memo changes no answer.
 * </p>
 */
class UsageRestrictionsCacheTest
{

    @Test
    void aRepeatedTextIsTheSameInstanceWhileTheCacheHasRoom() throws ReflectiveOperationException
    {
        Field field = UsageRestrictions.class.getDeclaredField("CACHE");
        field.setAccessible(true);
        ((Map<?, ?>) field.get(null)).clear();

        UsageRestrictions first = UsageRestrictions.parse("CM domain only");
        assertSame(first, UsageRestrictions.parse(String.join(" ", "CM", "domain", "only")));
        assertEquals(Set.of("CM"), first.onlyDomains());
    }
}
