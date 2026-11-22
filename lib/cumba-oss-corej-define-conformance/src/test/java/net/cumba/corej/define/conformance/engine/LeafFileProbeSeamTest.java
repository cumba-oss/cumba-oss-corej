package net.cumba.corej.define.conformance.engine;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import net.cumba.corej.define.conformance.report.ConformanceFinding;
import net.cumba.corej.define.conformance.rule.ConformanceRule;
import net.cumba.corej.define.conformance.rule.RuleRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * PLAN-bugfix-derived-locations-remaining-routes T9c (DL-D11): the referenced-file checks ask a
 * {@link LeafFileProbe} on {@link DefineConformanceInput} whether a resolved {@code def:leaf} href
 * names a file. Without one the engine answers as it always did - links followed, so a staging
 * layout whose leaf is a link to the production dataset is present (a desktop or the command line
 * is unchanged); a given probe is asked exactly the resolved path, and its {@code false} is the
 * finding. The checking probe of the restricted daemon is the runner's (-manager-local-core), not
 * the engine's.
 */
class LeafFileProbeSeamTest
{

    private static final ConformanceRule RULE = RuleRepository.parse("""
            Rule_Id: "PMDA-DD9999"
            Sheet_Rule_Identifier: "DD9999"
            Rule_Set: "PMDA"
            Element: "def:leaf"
            Attribute: "href"
            Applicable_Versions: ["2.1"]
            Requires: "folder"
            Plain_Text_Rule: "Referenced files must exist."
            Message: "File [${value}] not found."
            Check:
              kind: "referenced_file_exists"
              attribute: "href"
            """, "test");

    @TempDir
    Path dir;

    private Path define(Path aFolder, String... aHrefs) throws IOException
    {
        StringBuilder leaves = new StringBuilder();
        for (int i = 0; i < aHrefs.length; i++)
        {
            leaves.append("<ItemGroupDef OID=\"IG.").append(i).append("\" Name=\"D").append(i)
                    .append("\" def:ArchiveLocationID=\"LF.").append(i)
                    .append("\"><def:leaf ID=\"LF.").append(i).append("\" xlink:href=\"")
                    .append(aHrefs[i])
                    .append("\"><def:title>t</def:title></def:leaf></ItemGroupDef>");
        }
        Path file = aFolder.resolve("define.xml");
        Files.writeString(file, "<ODM xmlns=\"http://www.cdisc.org/ns/odm/v1.3\""
                + " xmlns:def=\"http://www.cdisc.org/ns/def/v2.1\""
                + " xmlns:xlink=\"http://www.w3.org/1999/xlink\" ODMVersion=\"1.3.2\""
                + " FileType=\"Snapshot\" FileOID=\"X\"><Study OID=\"S\"><MetaDataVersion OID=\"M\""
                + " Name=\"m\" def:DefineVersion=\"2.1.0\">" + leaves
                + "</MetaDataVersion></Study></ODM>", UTF_8);
        return file;
    }


    private static List<String> missing(DefineConformanceInput aInput)
    {
        return new DefineConformanceEngine(List.of(RULE)).validate(aInput).findings().stream()
                .filter(f -> "PMDA-DD9999".equals(f.getRuleId()))
                .map(ConformanceFinding::getMessage).sorted().toList();
    }


    private static void assumeLinks()
    {
        assumeTrue(!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("win"),
                "symbolic links; Windows collapses .. lexically in toRealPath");
    }


    /** The default: today's answer on a symlinked layout - a link to an outside file is present. */
    @Test
    void withoutAProbeALinkedLeafIsPresentAndADanglingOneMissing() throws IOException
    {
        assumeLinks();
        Path folder = Files.createDirectories(dir.resolve("submission"));
        Path production = Files.createDirectories(dir.resolve("production"));
        Files.writeString(production.resolve("ae.xpt"), "x", UTF_8);
        Files.createSymbolicLink(folder.resolve("ae.xpt"), production.resolve("ae.xpt"));
        Files.createSymbolicLink(folder.resolve("dm.xpt"), production.resolve("gone.xpt"));
        Path define = define(folder, "ae.xpt", "dm.xpt");

        DefineConformanceInput input = DefineConformanceInput.builder(define).build();

        assertEquals(LeafFileProbe.DEFAULT, input.leafFileProbe());
        assertEquals(List.of("File [dm.xpt] not found."), missing(input));
    }


    /** A given probe is asked exactly the resolved paths, and its false is the finding. */
    @Test
    void aGivenProbeIsAskedTheResolvedPathAndDecides() throws IOException
    {
        Path folder = Files.createDirectories(dir.resolve("submission"));
        Files.writeString(folder.resolve("ae.xpt"), "x", UTF_8);
        Path define = define(folder, "ae.xpt", "sub/../lb.xpt", "../outside.xpt");
        List<Path> asked = new CopyOnWriteArrayList<>();

        List<String> found = missing(DefineConformanceInput.builder(define).leafFileProbe(p ->
        {
            asked.add(p);
            return false;
        }).build());

        assertEquals(List.of("File [../outside.xpt] not found.", "File [ae.xpt] not found.",
                "File [sub/../lb.xpt] not found."), found);
        assertEquals(List.of(folder.resolve("ae.xpt"), folder.resolve("lb.xpt")),
                asked.stream().sorted().toList(),
                "the resolved, normalised paths; an href escaping the folder is missing unasked");
        assertEquals(List.of(), missing(DefineConformanceInput.builder(define(folder, "ae.xpt"))
                .leafFileProbe(_ -> true).build()));
        assertEquals(LeafFileProbe.DEFAULT,
                DefineConformanceInput.builder(define).leafFileProbe(null).build().leafFileProbe(),
                "null restores the engine's own probe");
    }
}
