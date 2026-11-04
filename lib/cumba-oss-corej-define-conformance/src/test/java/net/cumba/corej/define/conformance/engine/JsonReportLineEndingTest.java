package net.cumba.corej.define.conformance.engine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-engine-lf-output} S4: the Define-XML conformance JSON report (the coreJ CLI's
 * {@code -vx}) ends every line with {@code \n} on a Windows line separator. Written in a FORKED JVM
 * started with {@code -Dline.separator=\r\n} ({@link JsonReportWindowsSeparatorWrite}): the
 * separator is fixed at JVM start and Jackson's default indenter reads it once, and Linux CI's
 * separator is already {@code \n}. Listed in the module's {@code pitest.excludedTestClasses}.
 */
class JsonReportLineEndingTest
{

    @Test
    void aReportWrittenOnAWindowsSeparatorEndsEveryLineWithLf(@TempDir Path aTmp) throws Exception
    {
        String host = System.lineSeparator();
        Path forked = Files.createDirectories(aTmp.resolve("fork"));
        Path log = aTmp.resolve("fork.log");
        List<String> command = new ArrayList<>(
                List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString()));
        if (!"\r\n".equals(host))
        {
            // On Windows \r\n already is the default; a raw CR/LF in an argument is best avoided.
            command.add("-Dline.separator=\r\n");
        }
        command.add("-Duser.home=" + System.getProperty("user.home"));
        command.add("-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"));
        command.addAll(List.of("-cp", System.getProperty("java.class.path"),
                JsonReportWindowsSeparatorWrite.class.getName(), forked.toString()));
        Process fork = new ProcessBuilder(command).redirectErrorStream(true)
                .redirectOutput(log.toFile()).start();
        try
        {
            assertTrue(fork.waitFor(120, TimeUnit.SECONDS), "the forked write did not finish");
            assertEquals(0, fork.exitValue(), () -> "the forked write failed: " + readQuietly(log));
        }
        finally
        {
            fork.destroyForcibly();
        }

        // 1. anti-vacuity: the fork really ran on a Windows separator, Jackson's default included
        assertEquals("line.separator=\\r\\n\nindenter=\\r\\n\n",
                Files.readString(forked.resolve(JsonReportWindowsSeparatorWrite.SEPARATOR_FILE)),
                "precondition: the fork did not run on a \\r\\n line separator");
        byte[] windows = Files.readAllBytes(forked.resolve(JsonReportWindowsSeparatorWrite.REPORT));
        // 2. no CR anywhere
        String text = new String(windows, StandardCharsets.UTF_8);
        assertEquals(-1, text.indexOf('\r'), "the report holds a \\r (offset)");
        // 3. byte-identical to the in-process write of the same report
        Path local = aTmp.resolve("local.json");
        JsonReportWriter.write(JsonReportWindowsSeparatorWrite.report(), local);
        byte[] here = Files.readAllBytes(local);
        assertArrayEquals(here, windows, "the Windows write differs from the in-process one");
        // 4. no movement on a \n host: the pre-fix writer shape gives the same bytes
        if ("\n".equals(host))
        {
            ObjectMapper mapper = new ObjectMapper();
            assertArrayEquals(
                    mapper.writerWithDefaultPrettyPrinter()
                            .writeValueAsBytes(mapper.readTree(here)),
                    here, "the fix moved the report's bytes on a \\n host");
        }
    }


    private static String readQuietly(Path aLog)
    {
        try
        {
            return Files.readString(aLog);
        }
        catch (IOException e)
        {
            return "(log unreadable: " + e + ")";
        }
    }
}
