package net.cumba.corej.define.conformance.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A Define-XML rule manifest names package files of its own directory only
 * (PLAN-feature-ssh-restricted-account-policy, review RV-P16b M2): the engine loads
 * {@code dir.resolve(entry.file())}, so an entry that is a path would load a package from anywhere
 * - or, through the "is not there" error, tell which paths exist.
 */
class DefineRulePackageManifestPathTest
{

    @TempDir
    Path tmp;

    private static void writeManifest(Path aDir, String aFile) throws IOException
    {
        Files.createDirectories(aDir);
        Files.writeString(aDir.resolve(DefineRulePackageManifest.FILE_NAME), """
                {
                  "generatedFrom" : "test",
                  "packages" : [
                    { "file" : "%s", "family" : "CDISC", "version" : "2.1", "ruleCount" : 1 }
                  ]
                }
                """.formatted(aFile.replace("\\", "\\\\")), StandardCharsets.UTF_8);
    }


    @Test
    void anEntryThatIsAPathIsRefusedAtLoadWhetherItsFileExistsOrNot() throws IOException
    {
        Path present = Files.createDirectories(tmp.resolve("elsewhere"))
                .resolve("rules-define-cdisc-2-1.json");
        Files.writeString(present, "{}", StandardCharsets.UTF_8);
        for (String entry : List.of(present.toString(),
                tmp + "/elsewhere/rules-define-absent-2-1.json",
                "../elsewhere/rules-define-cdisc-2-1.json", "sub/rules-define-cdisc-2-1.json"))
        {
            Path dir = tmp.resolve("corpus-" + System.nanoTime());
            writeManifest(dir, entry);

            DefineRuleSelectionException refused = assertThrows(DefineRuleSelectionException.class,
                    () -> DefineRulePackageManifest.load(dir), entry);

            assertEquals("invalid " + dir.resolve(DefineRulePackageManifest.FILE_NAME)
                    + ": the entry \"" + entry + "\" is no plain package file name"
                    + " (rules-<short>.json, no directory, no '..'); a manifest names files of its"
                    + " own directory only", refused.getMessage());
        }
    }


    @Test
    void theShippedNamesArePlain() throws IOException
    {
        for (String name : List.of("rules-define-cdisc-2-0.json", "rules-define-cdisc-2-1.json",
                "rules-define-pmda-2-0.json", "rules-define-pmda-2-1.json"))
        {
            assertTrue(DefineRulePackageManifest.isPlainPackageFileName(name), name);
            Path dir = tmp.resolve("ok-" + System.nanoTime());
            writeManifest(dir, name);
            assertEquals(List.of(name), DefineRulePackageManifest.load(dir).packages().stream()
                    .map(DefineRulePackageManifest.Entry::file).toList());
        }
        for (String name : List.of("rules-.json", "define-cdisc-2-1.json", "/r/rules-x.json",
                "rules-x\\y.json", "rules-x:y.json", "rules-a..b.json", "rules-x\u0001.json"))
        {
            assertFalse(DefineRulePackageManifest.isPlainPackageFileName(name), name);
        }
    }
}
