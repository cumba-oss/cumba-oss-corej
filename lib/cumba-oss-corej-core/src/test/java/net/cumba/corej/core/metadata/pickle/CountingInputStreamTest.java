package net.cumba.corej.core.metadata.pickle;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;

/**
 * The compressed-byte counter behind {@link HttpArchivePickleSource}'s ratio guard counts every
 * byte it delivers — and nothing at end of stream — on the single-byte read path as on the bulk one
 * (CJ-2 W6 lane V, LOGIC row of {@code CountingInputStream.read()}). The class is the source's
 * private wire wrapper, so it is reached reflectively.
 */
class CountingInputStreamTest
{

    private static FilterInputStream counting(InputStream aIn) throws ReflectiveOperationException
    {
        Class<?> type = Class
                .forName(HttpArchivePickleSource.class.getName() + "$CountingInputStream");
        Constructor<?> ctor = type.getDeclaredConstructor(InputStream.class);
        ctor.setAccessible(true);
        return (FilterInputStream) ctor.newInstance(aIn);
    }


    private static long count(FilterInputStream aStream) throws ReflectiveOperationException
    {
        Method m = aStream.getClass().getDeclaredMethod("count");
        m.setAccessible(true);
        return (Long) m.invoke(aStream);
    }


    /**
     * CJ-2 C121 (kept, tested directly): a skip counts the bytes it skipped, so the
     * decompression-ratio guard stays honest whatever a future reader of the stream does (the JDK's
     * GZIPInputStream never calls skip today).
     */
    @Test
    void aSkipCountsTheBytesSkipped() throws IOException, ReflectiveOperationException
    {
        try (FilterInputStream in = counting(new ByteArrayInputStream(new byte[5])))
        {
            assertEquals(3L, in.skip(3));
            assertEquals(3L, count(in));
        }
    }


    @Test
    void singleByteReadsCountEachByteDeliveredAndNotTheEndOfStream()
        throws IOException, ReflectiveOperationException
    {
        try (FilterInputStream in = counting(new ByteArrayInputStream(new byte[]
        {
                0, 1, 2
        })))
        {
            assertEquals(0, in.read());
            assertEquals(1, in.read());
            assertEquals(2, count(in));
            assertEquals(2, in.read());
            assertEquals(-1, in.read());
            assertEquals(-1, in.read());
            assertEquals(3, count(in));
        }
    }
}
