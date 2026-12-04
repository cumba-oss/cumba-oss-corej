package net.cumba.corej.authoring;

import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;
import net.cumba.corej.core.RulePackageManifest;
import net.cumba.corej.core.model.StandardRef;

/**
 * Entry point for {@link PackageLineEndingTest}'s forked write ({@code PLAN-engine-lf-output} S2,
 * S3): writes the fixed nested node of {@link #node()} through
 * {@link AuthoredRuleAssembler#serialize} ({@value #SERIALIZED}) and
 * {@link RulePackageConverter#writePackage} ({@value #PACKAGE}), and the manifest texts of
 * {@link #manifest} ({@value #MANIFEST}, {@value #MANIFEST_PLAIN}) into {@code args[0]}, plus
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

    /**
     * The {@code PackageManifestBuilder.text} output with a {@code ruleIdMap} row: the record, the
     * licence section, the corpus component — the last writer is the id map's.
     */
    static final String MANIFEST = "manifest.json";

    /**
     * The same without an id-map row (the corpora before the id-map baseline): the last writer is
     * the licence section's, which the id map's rewrite would otherwise hide.
     */
    static final String MANIFEST_PLAIN = "manifest-plain.json";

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


    /**
     * A fixed manifest text through the writers {@code PackageManifestBuilder.text} runs.
     *
     * @param aWithRow
     *            whether an id-map row ships (then the id map's writer runs last)
     */
    static String manifest(boolean aWithRow) throws IOException
    {
        RulePackageManifest record = PackageManifestBuilder.manifest(
                List.of(new RulePackageManifest.Entry("rules-a-b-1.json", "A", "B", "1", 2,
                        List.of(new StandardRef("b/1", StandardRef.Role.PRIMARY)))),
                new RulePackageManifest.Corpus("c", "v", "t", false));
        SortedMap<String, ObjectNode> rows = new TreeMap<>();
        ObjectNode row = new ObjectMapper().createObjectNode();
        row.put("survivor", "A-0001");
        row.putObject("scope").putObject("Domains").putArray("Include").add("AE");
        if (aWithRow)
        {
            rows.put("A-0002", row);
        }
        return PackageManifestBuilder.text(record, new CorpusLicenseText("Copyright X", "MIT"),
                rows);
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
        Files.writeString(dir.resolve(MANIFEST), manifest(true), StandardCharsets.UTF_8);
        Files.writeString(dir.resolve(MANIFEST_PLAIN), manifest(false), StandardCharsets.UTF_8);
        Files.writeString(dir.resolve(SEPARATOR_FILE),
                "line.separator=" + escaped(System.lineSeparator()) + "\nindenter="
                        + escaped(DefaultIndenter.SYSTEM_LINEFEED_INSTANCE.getEol()) + "\n",
                StandardCharsets.UTF_8);
    }
}
