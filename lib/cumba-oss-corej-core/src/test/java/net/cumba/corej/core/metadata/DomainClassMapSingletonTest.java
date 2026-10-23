package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.lang.reflect.Field;
import org.junit.jupiter.api.Test;

/**
 * {@link DomainClassMap#getInstance()} builds the process-wide map on the FIRST call and returns
 * that one instance afterwards (CJ-2 W6 lane V, NULL rows of the double-checked load). The first
 * call is reproduced by clearing the cached instance; the previous one is restored afterwards, so
 * no other test sees the reset.
 */
class DomainClassMapSingletonTest
{

    @Test
    void theFirstCallLoadsTheMapAndLaterCallsReturnTheSameInstance()
        throws ReflectiveOperationException
    {
        Field field = DomainClassMap.class.getDeclaredField("instance");
        field.setAccessible(true);
        Object previous = field.get(null);
        try
        {
            field.set(null, null);
            DomainClassMap first = DomainClassMap.getInstance();
            assertNotNull(first, "the first call must load, not return the empty cache");
            assertEquals("SPECIAL PURPOSE", first.classFor("sdtm", "DM"));
            assertSame(first, DomainClassMap.getInstance());
        }
        finally
        {
            field.set(null, previous);
        }
    }
}
