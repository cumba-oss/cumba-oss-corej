package net.cumba.corej.authoring;

import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Entry point for {@link PackageLineEndingTest}'s forked write ({@code PLAN-engine-lf-output} S2,
 * S3): writes the fixed nested node of {@link #node()} through
 * {@link AuthoredRuleAssembler#serialize} ({@value #SERIALIZED}) and
 * {@link RulePackageConverter#writePackage} ({@value #PACKAGE}) into {@code args[0]}, plus
 * {@value #SEPARATOR_FILE} recording the separator this JVM really ran on. Launched with
 * {@code -Dline.separator=\r\n}: the separator is fixed at JVM start and Jackson's default indenter
 * reads it once, so an in-process switch is unsound.
 */
public final class PackageWindowsSeparatorWrite
{

    /** The anti-vacuity record. */
    static final String SEPARATOR_FILE = "separator.txt";

    /** The {@code AuthoredRuleAssembler.serialize} output. */
    static final String SERIALIZED = "serialized.json";

    /** The {@code RulePackageConverter.writePackage} output. */
    static final String PACKAGE = "package.json";

    private PackageWindowsSeparatorWrite()
    {
    }


    /** A fixed package-shaped node: nested objects and an array. */
    static ObjectNode node()
    {
        ObjectNode root = new ObjectMapper().createObjectNode();
        root.put("standard", "SDTMIG");
        ObjectNode rule = root.putArray("rules").addObject();
        rule.put("Core_Id", "CDISC-SD0001");
        rule.putObject("Check").put("name", "AESEQ").put("operator", "exists");
        rule.putArray("Domains").add("AE").add("DM");
        return root;
    }


    /** Escapes CR and LF so the record reads the same on any host. */
    static String escaped(String aText)
    {
        return aText.replace("\r", "\\r").replace("\n", "\\n");
    }


    /**
     * Writes both outputs and the separator record into the given directory.
     *
     * @param aArgs
     *            {@code aArgs[0]}: the output directory (exists).
     * @throws IOException
     *             if a write fails; the forked JVM then exits non-zero.
     */
    public static void main(String[] aArgs) throws IOException
    {
        Path dir = Path.of(aArgs[0]);
        Files.writeString(dir.resolve(SERIALIZED), AuthoredRuleAssembler.serialize(node()),
                StandardCharsets.UTF_8);
        Files.writeString(dir.resolve(PACKAGE), RulePackageConverter.writePackage(node()),
                StandardCharsets.UTF_8);
        Files.writeString(dir.resolve(SEPARATOR_FILE),
                "line.separator=" + escaped(System.lineSeparator()) + "\nindenter="
                        + escaped(DefaultIndenter.SYSTEM_LINEFEED_INSTANCE.getEol()) + "\n",
                StandardCharsets.UTF_8);
    }
}
