package net.cumba.corej.authoring;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-engine-lf-output} S2 / S3: {@link AuthoredRuleAssembler#serialize} and
 * {@link RulePackageConverter#writePackage} (the only engine path to the shipped
 * {@code rules-*.json}) end every line with {@code \n} on a Windows line separator. Written in a
 * FORKED JVM started with {@code -Dline.separator=\r\n} ({@link PackageWindowsSeparatorWrite}): the
 * separator is fixed at JVM start and Jackson's default indenter reads it once, and Linux CI's
 * separator is already {@code \n}. Listed in the module's {@code pitest.excludedTestClasses}.
 */
class PackageLineEndingTest
{

    @Test
    void packagesWrittenOnAWindowsSeparatorEndEveryLineWithLf(@TempDir Path aTmp) throws Exception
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
                PackageWindowsSeparatorWrite.class.getName(), forked.toString()));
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
                Files.readString(forked.resolve(PackageWindowsSeparatorWrite.SEPARATOR_FILE)),
                "precondition: the fork did not run on a \\r\\n line separator");
        String serialized = Files
                .readString(forked.resolve(PackageWindowsSeparatorWrite.SERIALIZED));
        String written = Files.readString(forked.resolve(PackageWindowsSeparatorWrite.PACKAGE));
        String serializedHere = AuthoredRuleAssembler
                .serialize(PackageWindowsSeparatorWrite.node());
        String writtenHere = RulePackageConverter.writePackage(PackageWindowsSeparatorWrite.node());
        String manifest = Files.readString(forked.resolve(PackageWindowsSeparatorWrite.MANIFEST));
        String manifestHere = PackageWindowsSeparatorWrite.manifest(true);
        String plain = Files
                .readString(forked.resolve(PackageWindowsSeparatorWrite.MANIFEST_PLAIN));
        String plainHere = PackageWindowsSeparatorWrite.manifest(false);
        assertAll(
                // 2. no CR, one assertion per writer
                () -> assertEquals(-1, serialized.indexOf('\r'),
                        "AuthoredRuleAssembler.serialize wrote a \\r (offset)"),
                () -> assertEquals(-1, written.indexOf('\r'),
                        "RulePackageConverter.writePackage wrote a \\r (offset)"),
                // 3. identical to the in-process writes of the same node
                () -> assertEquals(serializedHere, serialized, "serialize: fork vs in-process"),
                () -> assertEquals(writtenHere, written, "writePackage: fork vs in-process"),
                () -> assertEquals(-1, manifest.indexOf('\r'),
                        "PackageManifestBuilder.text wrote a \\r (offset)"),
                () -> assertTrue(
                        manifestHere.contains("\"ruleIdMap\"")
                                && manifestHere.contains("\"license\"")
                                && manifestHere.contains("\"corpus\""),
                        "anti-vacuity: every manifest writer ran"),
                () -> assertEquals(manifestHere, manifest, "manifest text: fork vs in-process"),
                () -> assertEquals(-1, plain.indexOf('\r'),
                        "PackageManifestBuilder.text without an id-map row wrote a \\r (offset)"),
                () -> assertTrue(
                        plainHere.contains("\"license\"") && !plainHere.contains("\"ruleIdMap\""),
                        "anti-vacuity: the licence section is the last writer"),
                () -> assertEquals(plainHere, plain, "plain manifest text: fork vs in-process"));
        // 4. no movement on a \n host: the pre-fix writer shapes give the same text
        if ("\n".equals(host))
        {
            ObjectMapper mapper = new ObjectMapper();
            assertAll(
                    () -> assertEquals(
                            mapper.copy().enable(SerializationFeature.INDENT_OUTPUT)
                                    .writeValueAsString(PackageWindowsSeparatorWrite.node()) + "\n",
                            serializedHere, "serialize moved on a \\n host"),
                    () -> assertEquals(
                            mapper.writerWithDefaultPrettyPrinter()
                                    .writeValueAsString(PackageWindowsSeparatorWrite.node()),
                            writtenHere, "writePackage moved on a \\n host"));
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
