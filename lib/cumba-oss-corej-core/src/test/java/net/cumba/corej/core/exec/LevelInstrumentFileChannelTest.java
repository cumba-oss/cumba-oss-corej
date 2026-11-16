package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import net.cumba.corej.core.expr.eval.BroadcastFold;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link LevelInstrument}'s directory channel ({@code corej.level.instrument.dir}): the
 * single-value fold line is written there; threads opening the channel at once all land their line
 * in the one file (the writer a racing thread lost to is closed and the winner's used); and
 * {@code resetWriterForTests} closes the open writer.
 */
class LevelInstrumentFileChannelTest
{

    private static final String DIR = "corej.level.instrument.dir";

    @AfterEach
    void reset()
    {
        System.clearProperty(DIR);
        LevelInstrument.resetWriterForTests();
    }


    private static EvaluationContext ctx()
    {
        return EvaluationContext.builder()
                .table(MockTable.of().name("AE").col("AETERM", "x").build()).ruleId("R-SV").build();
    }


    private static List<String> lines(Path dir) throws IOException
    {
        List<String> out = new ArrayList<>();
        try (var files = Files.list(dir))
        {
            for (Path f : files.toList())
            {
                out.addAll(Files.readAllLines(f));
            }
        }
        return out;
    }


    /** The open descriptors of this process on a file under {@code dir} (Linux procfs). */
    private static int openUnder(Path dir) throws IOException
    {
        Path real = dir.toRealPath();
        int open = 0;
        try (var fds = Files.list(Path.of("/proc/self/fd")))
        {
            for (Path fd : fds.toList())
            {
                try
                {
                    if (Files.readSymbolicLink(fd).startsWith(real))
                    {
                        open++;
                    }
                }
                catch (IOException | UnsupportedOperationException ignored)
                {
                    // a descriptor closed while listed (the listing's own included)
                }
            }
        }
        return open;
    }


    /** A single-value fold decision is one line of its own in the directory channel. */
    @Test
    void aSingleValueFoldIsWrittenToTheDirectoryChannel(@TempDir Path dir) throws IOException
    {
        System.setProperty(DIR, dir.toString());
        LevelInstrument.onSingleValueFold(ctx(), BroadcastFold.Verdict.TRUE);
        List<String> lines = lines(dir);
        assertEquals(1, lines.size(), lines::toString);
        assertTrue(lines.get(0).startsWith("level-single-value rule=R-SV dataset=AE"),
                lines::toString);
        assertTrue(lines.get(0).endsWith("verdict=TRUE"), lines::toString);
    }


    /**
     * Threads opening the channel at once: every line lands in the one file — a thread that lost
     * the race to install its writer writes through the winner's. Twenty rounds of eight threads,
     * each round on a fresh channel, so the open race is met.
     */
    @Test
    void threadsOpeningTheChannelAtOnceAllLandTheirLine(@TempDir Path dir) throws Exception
    {
        int threads = 8;
        int rounds = 20;
        for (int round = 0; round < rounds; round++)
        {
            Path roundDir = Files.createDirectory(dir.resolve("r" + round));
            System.setProperty(DIR, roundDir.toString());
            CyclicBarrier start = new CyclicBarrier(threads);
            List<Thread> started = new ArrayList<>();
            for (int t = 0; t < threads; t++)
            {
                Thread thread = Thread.ofPlatform().start(() ->
                {
                    try
                    {
                        start.await(10, TimeUnit.SECONDS);
                    }
                    catch (Exception e)
                    {
                        throw new IllegalStateException(e);
                    }
                    LevelInstrument.onSingleValueFold(ctx(), BroadcastFold.Verdict.FALSE);
                });
                started.add(thread);
            }
            for (Thread thread : started)
            {
                thread.join(TimeUnit.SECONDS.toMillis(30));
            }
            LevelInstrument.resetWriterForTests();
            assertEquals(threads, lines(roundDir).size(), "round " + round);
        }
    }


    /**
     * Linux only (procfs): after the racing opens and the reset, no descriptor on the channel's
     * files stays open — the losers' writers were closed, and the reset closed the winner's.
     */
    @Test
    void noWriterStaysOpenAfterRacingOpensAndTheReset(@TempDir Path dir) throws Exception
    {
        assumeTrue(Files.isDirectory(Path.of("/proc/self/fd")), "procfs");
        System.setProperty(DIR, dir.toString());
        LevelInstrument.onSingleValueFold(ctx(), BroadcastFold.Verdict.TRUE);
        assertEquals(1, openUnder(dir), "premise: the channel holds its writer open");
        LevelInstrument.resetWriterForTests();
        assertEquals(0, openUnder(dir), "the reset closes the writer");
        int threads = 8;
        for (int round = 0; round < 20; round++)
        {
            CyclicBarrier start = new CyclicBarrier(threads);
            List<Thread> started = new ArrayList<>();
            for (int t = 0; t < threads; t++)
            {
                started.add(Thread.ofPlatform().start(() ->
                {
                    try
                    {
                        start.await(10, TimeUnit.SECONDS);
                    }
                    catch (Exception e)
                    {
                        throw new IllegalStateException(e);
                    }
                    LevelInstrument.onSingleValueFold(ctx(), BroadcastFold.Verdict.FALSE);
                }));
            }
            for (Thread thread : started)
            {
                thread.join(TimeUnit.SECONDS.toMillis(30));
            }
            assertEquals(1, openUnder(dir), "round " + round + ": only the installed writer");
            LevelInstrument.resetWriterForTests();
        }
    }
}
