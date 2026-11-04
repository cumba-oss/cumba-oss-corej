package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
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
 * {@code PLAN-engine-lf-output} S1: {@code packages.json} ends every line with {@code \n} on a
 * Windows line separator. The manifest is written in a FORKED JVM started with
 * {@code -Dline.separator=\r\n} ({@link ManifestWindowsSeparatorWrite}), because the separator is
 * fixed at JVM start and Jackson's default indenter reads it once; Linux CI's separator is already
 * {@code \n}, so only a fork can see the defect. Listed in the module's
 * {@code pitest.excludedTestClasses} (one JVM launch per mutant would buy nothing).
 */
class RulePackageManifestLineEndingTest
{

    @Test
    void aManifestWrittenOnAWindowsSeparatorEndsEveryLineWithLf(@TempDir Path aTmp) throws Exception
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
                ManifestWindowsSeparatorWrite.class.getName(), forked.toString()));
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
                Files.readString(forked.resolve(ManifestWindowsSeparatorWrite.SEPARATOR_FILE)),
                "precondition: the fork did not run on a \\r\\n line separator");
        byte[] windows = Files.readAllBytes(forked.resolve(RulePackageManifest.FILE_NAME));
        // 2. no CR anywhere
        assertNoCarriageReturn(RulePackageManifest.FILE_NAME, windows);
        // 3. byte-identical to the in-process write of the same manifest
        Path local = Files.createDirectories(aTmp.resolve("local"));
        ManifestWindowsSeparatorWrite.manifest().writeTo(local);
        byte[] here = Files.readAllBytes(local.resolve(RulePackageManifest.FILE_NAME));
        assertArrayEquals(here, windows, "the Windows write differs from the in-process one");
        // 4. no movement on a \n host: the pre-fix writer shape gives the same bytes
        if ("\n".equals(host))
        {
            String before = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT)
                    .writeValueAsString(ManifestWindowsSeparatorWrite.manifest()) + "\n";
            assertEquals(before, new String(here, StandardCharsets.UTF_8),
                    "the fix moved the manifest's bytes on a \\n host");
        }
    }


    static void assertNoCarriageReturn(String aName, byte[] aBytes)
    {
        int at = -1;
        for (int i = 0; i < aBytes.length && at < 0; i++)
        {
            at = aBytes[i] == '\r' ? i : -1;
        }
        assertEquals(-1, at, aName + " holds a \\r at byte offset " + at + " of " + aBytes.length);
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
