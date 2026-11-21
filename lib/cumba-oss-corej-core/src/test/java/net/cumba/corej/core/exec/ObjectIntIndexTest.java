package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-feature-finding-merge-function-partners} T7c: the primitive group-key index a
 * recordable call site keeps beside its value map ({@link ObjectIntIndex}).
 */
class ObjectIntIndexTest
{

    /** A key whose hash is fixed, so every instance collides with every other. */
    private record Colliding(String name)
    {

        @Override
        public boolean equals(Object aOther)
        {
            return aOther instanceof Colliding other && name.equals(other.name);
        }


        @Override
        public int hashCode()
        {
            return 7;
        }
    }

    @Test
    @DisplayName("T7c: keys with one hash keep their own values; a missing key answers ABSENT")
    void collidingKeysKeepTheirValues()
    {
        ObjectIntIndex index = new ObjectIntIndex(4);
        for (int i = 0; i < 20; i++)
        {
            index.put(new Colliding("k" + i), i * 10);
        }
        assertEquals(20, index.size());
        for (int i = 0; i < 20; i++)
        {
            assertEquals(i * 10, index.get(new Colliding("k" + i)), "key k" + i);
        }
        assertEquals(ObjectIntIndex.ABSENT, index.get(new Colliding("k20")),
                "a key never put, colliding with every key put");
        assertEquals(ObjectIntIndex.ABSENT, index.get("k0"), "an equal hash is not an equal key");
    }


    @Test
    @DisplayName("T7c: growth past the load factor keeps every mapping")
    void growthKeepsEveryMapping()
    {
        ObjectIntIndex index = new ObjectIntIndex(0);
        int before = index.capacity();
        for (int i = 0; i < 1000; i++)
        {
            index.put("U" + i, 1000 - i);
        }
        assertTrue(index.capacity() > before, "the index grew");
        assertTrue(index.capacity() >= 2 * index.size(), "kept at most half full");
        assertEquals(1000, index.size());
        for (int i = 0; i < 1000; i++)
        {
            assertEquals(1000 - i, index.get("U" + i), "U" + i);
        }
    }


    @Test
    @DisplayName("T7c: a null key, a missing value and a composite key are keys like any other")
    void nullMissingAndCompositeKeys()
    {
        ObjectIntIndex index = new ObjectIntIndex(3);
        assertEquals(ObjectIntIndex.ABSENT, index.get(null), "null before it is put");
        index.put(null, 3);
        index.put(MissingValue.MIS, 4);
        index.put(List.of("01", MissingValue.MIS), 5);
        assertEquals(3, index.get(null));
        assertEquals(4, index.get(MissingValue.MIS));
        assertEquals(5, index.get(List.of("01", MissingValue.MIS)), "composite keys by equals");
        assertEquals(ObjectIntIndex.ABSENT, index.get(List.of("01")));
        assertEquals(3, index.size());
    }


    @Test
    @DisplayName("T7c: a second put of an equal key replaces its value, the size stays")
    void putReplaces()
    {
        ObjectIntIndex index = new ObjectIntIndex(1);
        index.put("01", 1);
        index.put("01", ObjectIntIndex.ABSENT);
        assertEquals(ObjectIntIndex.ABSENT, index.get("01"));
        assertEquals(1, index.size());
    }


    @Test
    @DisplayName("T7c: sized for the expected keys without growing; a negative count is refused")
    void sizing()
    {
        ObjectIntIndex index = new ObjectIntIndex(100);
        int capacity = index.capacity();
        assertEquals(256, capacity, "the smallest power of two at least twice the keys");
        for (int i = 0; i < 100; i++)
        {
            index.put(i, i);
        }
        assertEquals(capacity, index.capacity(), "no growth for the expected keys");
        assertThrows(IllegalArgumentException.class, () -> new ObjectIntIndex(-1));
    }
}
