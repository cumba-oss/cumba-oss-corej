package net.cumba.corej.core;

import com.fasterxml.jackson.core.util.DefaultIndenter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Entry point for {@link RulePackageManifestLineEndingTest}'s forked write
 * ({@code PLAN-engine-lf-output} S1): writes the fixed two-entry manifest of {@link #manifest()}
 * into {@code args[0]} through {@link RulePackageManifest#writeTo}, plus {@value #SEPARATOR_FILE}
 * recording the separator this JVM really ran on. The test launches it with
 * {@code -Dline.separator=\r\n}: the JVM fixes its separator at start-up and Jackson's default
 * indenter reads it once at class initialisation, so an in-process switch is unsound.
 */
public final class ManifestWindowsSeparatorWrite
{

    /**
     * The anti-vacuity record: the fork's separator and Jackson's default indenter end, escaped.
     */
    static final String SEPARATOR_FILE = "separator.txt";

    private ManifestWindowsSeparatorWrite()
    {
    }


    /** The fixed manifest both halves of the test write. */
    static RulePackageManifest manifest()
    {
        return new RulePackageManifest("rules-src",
                List.of(new RulePackageManifest.Entry("rules-cdisc-sdtmig-3-4.json", "CDISC",
                        "SDTMIG", "3.4", 2, List.of()),
                        new RulePackageManifest.Entry("rules-fda-sdtmig-3-4.json", "FDA", "SDTMIG",
                                "3.4", 1, List.of())));
    }


    /** Escapes CR and LF so the record reads the same on any host. */
    static String escaped(String aText)
    {
        return aText.replace("\r", "\\r").replace("\n", "\\n");
    }


    /**
     * Writes the manifest and the separator record into the given directory.
     *
     * @param aArgs
     *            {@code aArgs[0]}: the output directory (exists).
     * @throws IOException
     *             if a write fails; the forked JVM then exits non-zero.
     */
    public static void main(String[] aArgs) throws IOException
    {
        Path dir = Path.of(aArgs[0]);
        manifest().writeTo(dir);
        Files.writeString(dir.resolve(SEPARATOR_FILE),
                "line.separator=" + escaped(System.lineSeparator()) + "\nindenter="
                        + escaped(DefaultIndenter.SYSTEM_LINEFEED_INSTANCE.getEol()) + "\n",
                StandardCharsets.UTF_8);
    }
}
