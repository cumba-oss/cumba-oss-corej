package net.cumba.corej.core.exec;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * An open-addressing map from an object key to an {@code int}, with no boxing
 * ({@code PLAN-feature-finding-merge-function-partners} FP-D6): {@code cumba-corej-core} has no
 * primitive-collection dependency, and a {@code Map<Object, Integer>} boxes every value above 127.
 * It holds the partner row a recordable function call selected per group key
 * ({@link FunctionPartners}), beside the call's value map, so the value path stays as it is.
 *
 * <p>
 * Keys compare by {@link Object#equals} and {@link Object#hashCode}, exactly as the grouped
 * readers' key maps do (a group key, a {@code MissingValue} identity, a composite key); a
 * {@code null} key is a key like any other. A missing key answers {@link #ABSENT}. Linear probing
 * over a power-of-two table kept at most half full; a {@link #put} of a key already present
 * replaces its value.
 * </p>
 *
 * <p>
 * Not thread-safe: built by one grouping, then only read.
 * </p>
 */
final class ObjectIntIndex
{

    /** What {@link #get} answers for a key that was never put. */
    static final int ABSENT = -1;

    /** The slot marker of a {@code null} key, so an empty slot stays {@code null}. */
    private static final Object NULL_KEY = new Object();

    private @Nullable Object[] keys;

    private int[] values;

    private int size;

    /**
     * An index sized for {@code expected} keys without growing.
     *
     * @param expected
     *            the number of keys expected, at least 0
     * @throws IllegalArgumentException
     *             for a negative count
     */
    ObjectIntIndex(int expected)
    {
        if (expected < 0)
        {
            throw new IllegalArgumentException("a negative key count: " + expected);
        }
        int capacity = capacityFor(expected);
        keys = new Object[capacity];
        values = new int[capacity];
    }


    /**
     * Maps {@code key} to {@code value}, replacing an earlier value of an equal key.
     *
     * @param key
     *            the key, {@code null} included
     * @param value
     *            the value
     */
    void put(@Nullable Object key, int value)
    {
        Object k = key == null ? NULL_KEY : key;
        if ((size + 1) * 2 > keys.length)
        {
            grow();
        }
        int mask = keys.length - 1;
        int at = slotOf(k, mask);
        while (true)
        {
            Object there = keys[at];
            if (there == null)
            {
                keys[at] = k;
                values[at] = value;
                size++;
                return;
            }
            if (there.equals(k))
            {
                values[at] = value;
                return;
            }
            at = (at + 1) & mask;
        }
    }


    /**
     * The value of {@code key}.
     *
     * @param key
     *            the key, {@code null} included
     * @return its value, or {@link #ABSENT} when it was never put
     */
    int get(@Nullable Object key)
    {
        Object k = key == null ? NULL_KEY : key;
        int mask = keys.length - 1;
        int at = slotOf(k, mask);
        while (true)
        {
            Object there = keys[at];
            if (there == null)
            {
                return ABSENT;
            }
            if (there.equals(k))
            {
                return values[at];
            }
            at = (at + 1) & mask;
        }
    }


    /**
     * The number of keys.
     *
     * @return the key count
     */
    int size()
    {
        return size;
    }


    /**
     * The number of slots — what the index costs: one reference and one {@code int} per slot.
     *
     * @return the slot count, a power of two
     */
    int capacity()
    {
        return keys.length;
    }


    private void grow()
    {
        @Nullable
        Object[] oldKeys = keys;
        int[] oldValues = values;
        int capacity = oldKeys.length * 2;
        keys = new Object[capacity];
        values = new int[capacity];
        int mask = capacity - 1;
        for (int i = 0; i < oldKeys.length; i++)
        {
            Object k = oldKeys[i];
            if (k != null)
            {
                int at = slotOf(k, mask);
                while (keys[at] != null)
                {
                    at = (at + 1) & mask;
                }
                keys[at] = k;
                values[at] = oldValues[i];
            }
        }
    }


    /** The smallest power of two at least 2 and at least twice {@code expected}. */
    private static int capacityFor(int expected)
    {
        int wanted = Math.max(2, expected * 2);
        int capacity = Integer.highestOneBit(wanted);
        return capacity < wanted ? capacity << 1 : capacity;
    }


    /** The first slot of {@code k}: its hash, spread so a poor {@code hashCode} still scatters. */
    private static int slotOf(Object k, int mask)
    {
        int h = Objects.hashCode(k) * 0x9E3779B9;
        return (h ^ (h >>> 16)) & mask;
    }


    @Override
    public String toString()
    {
        return "ObjectIntIndex(size=" + size + ", capacity=" + keys.length + ")";
    }
}
