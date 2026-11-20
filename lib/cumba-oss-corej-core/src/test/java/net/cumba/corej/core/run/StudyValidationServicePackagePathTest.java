package net.cumba.corej.core.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import net.cumba.corej.core.RulePackageManifest;
import net.cumba.datatable.manager.IDataTableManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Which file a run's rule selection loads, when the name it was given is a path through a link, a
 * walk, or a manifest entry that is no plain file name (PLAN-feature-ssh-restricted-account-policy,
 * review RV-P16b M1, M2 and its open question). Each case is a file a restricted account can stage
 * with an SFTP upload into its own folders (and, for a link, a compute mount or another account):
 * the engine must load exactly the file a physical check saw, and never probe or load a file a name
 * walks to.
 */
class StudyValidationServicePackagePathTest
{

    @TempDir
    Path tmp;

    /** A manager the selection never asks: it only builds the parameters. */
    private static final IDataTableManager NO_MANAGER = (IDataTableManager) Proxy
            .newProxyInstance(IDataTableManager.class.getClassLoader(), new Class<?>[]
            {
                    IDataTableManager.class
            }, (proxy, method, args) ->
            {
                throw new UnsupportedOperationException(method.getName());
            });

    /** A package of one rule whose id says which file it came from. */
    private static Path pack(Path aFile, String aCoreId) throws IOException
    {
        Files.createDirectories(aFile.getParent());
        Files.writeString(aFile, """
                {"rules": {"u1": {"id": "u1", "Core": {"Id": "%s"},
                  "Check": {"expression": "var_exists(\\"USUBJID\\")"}}}}
                """.formatted(aCoreId), StandardCharsets.UTF_8);
        return aFile;
    }


    /** A symbolic link, or a skipped test on a file system without them. */
    private static void link(Path aLink, Path aTarget) throws IOException
    {
        try
        {
            Files.createSymbolicLink(aLink, aTarget);
        }
        catch (UnsupportedOperationException | IOException ex)
        {
            assumeTrue(false, "no symbolic links here: " + ex);
        }
    }


    private StudyValidationParams.Builder params(Path aRulesDir)
    {
        return StudyValidationParams.builder().manager(NO_MANAGER).dataLibrary(tmp.toString())
                .rulesDir(aRulesDir.toString());
    }

    // ---- M1: the file checked is the file loaded ----


    /**
     * The review's layout: {@code export/cur} links deeper into {@code export}, a decoy sits where
     * the PHYSICAL walk ends, the secret where the LEXICAL normal form ends. The existence check
     * walked physically and the old code then loaded {@code normalize()} - the secret.
     */
    @Test
    void anExtraRuleFileThroughALinkAndAWalkLoadsTheFileItsCheckSaw() throws IOException
    {
        Path home = Files.createDirectories(tmp.resolve("home/u")).toRealPath();
        Path deep = Files.createDirectories(home.resolve("export/a/b/c"));
        link(home.resolve("export/cur"), deep);
        Path decoy = pack(home.resolve("export/otheruser/secret.json"), "DECOY-1");
        Path secret = pack(home.getParent().resolve("otheruser/secret.json"), "SECRET-1");
        Path rulesDir = Files.createDirectories(tmp.resolve("rules"));
        String named = home + "/export/cur/../../../otheruser/secret.json";
        // the precondition of the attack: the two readings name different files
        assertEquals(secret, Path.of(named).normalize());
        assertEquals(decoy.toRealPath(), Path.of(named).toRealPath());

        var selection = StudyValidationService
                .selectRulePackages(params(rulesDir).rulesFiles(List.of(named)).build());

        assertEquals(List.of(decoy.toRealPath()), List.copyOf(selection.files()),
                "the file loaded is the one whose existence was checked, never the lexical one");
    }


    /** The same through the rules directory: a short name resolves in the folder checked. */
    @Test
    void aShortNameInARulesDirectoryThroughALinkAndAWalkLoadsThePackageItsCheckSaw()
        throws IOException
    {
        Path base = tmp.toRealPath();
        Path deep = Files.createDirectories(base.resolve("export/a/b/c"));
        link(base.resolve("export/cur"), deep);
        // physically cur/../.. is export/a, lexically it is the base itself
        Path decoy = pack(base.resolve("export/a/r/rules-x-1-0.json"), "DECOY-1");
        Path secret = pack(base.resolve("r/rules-x-1-0.json"), "SECRET-1");
        Path rulesDir = Path.of(base + "/export/cur/../../r");
        assertEquals(secret.getParent(), rulesDir.normalize());
        assertEquals(decoy.getParent().toRealPath(), rulesDir.toRealPath());

        var selection = StudyValidationService
                .selectRulePackages(params(rulesDir).rulesPackages(List.of("x-1-0")).build());

        assertEquals(List.of(decoy.toRealPath()), List.copyOf(selection.files()));
    }


    /** A package that is a link keeps the name its manifest entry knows it by. */
    @Test
    void aPackageThatIsALinkKeepsItsOwnName() throws IOException
    {
        Path rulesDir = Files.createDirectories(tmp.resolve("rules")).toRealPath();
        Path stored = pack(tmp.resolve("store/abc123.json"), "LINKED-1");
        link(rulesDir.resolve("rules-linked-1-0.json"), stored);

        var selection = StudyValidationService
                .selectRulePackages(params(rulesDir).rulesPackages(List.of("linked-1-0")).build());

        assertEquals(List.of(rulesDir.resolve("rules-linked-1-0.json")),
                List.copyOf(selection.files()));
    }


    /** Named by both arms, a package is still loaded once (one path form for both). */
    @Test
    void aPackageNamedByBothArmsIsSelectedOnce() throws IOException
    {
        Path rulesDir = Files.createDirectories(tmp.resolve("rules")).toRealPath();
        Path file = pack(rulesDir.resolve("rules-both-1-0.json"), "BOTH-1");

        var selection = StudyValidationService
                .selectRulePackages(params(rulesDir).rulesPackages(List.of("both-1-0"))
                        .rulesFiles(List.of(rulesDir + "/./rules-both-1-0.json")).build());

        assertEquals(List.of(file), List.copyOf(selection.files()));
    }

    // ---- the open question: a short name is a plain name ----


    /**
     * {@code rules-<name>.json} with a name that walks: wherever a folder {@code rules-x} exists in
     * the rules directory, {@code x/../../elsewhere/secret} named {@code elsewhere/secret.json}.
     */
    @Test
    void aShortNameThatWalksOutOfTheRulesDirectoryIsNoPackageName() throws IOException
    {
        Path rulesDir = Files.createDirectories(tmp.resolve("rules"));
        Files.createDirectories(rulesDir.resolve("rules-x"));
        pack(tmp.resolve("elsewhere/secret.json"), "SECRET-1");
        StudyValidationParams walk = params(rulesDir)
                .rulesPackages(List.of("x/../../elsewhere/secret")).build();

        StudyValidationException refused = assertThrows(StudyValidationException.class,
                () -> StudyValidationService.selectRulePackages(walk));

        assertEquals("Rule package 'x/../../elsewhere/secret' is no package name: a short name"
                + " such as cdisc-sdtmig-3-4 names its file in the rules directory, so it holds"
                + " no '/', '\\', ':', '..' or control character.", refused.getMessage());
    }


    @Test
    void aShortNameIsPlainWithoutASeparatorAColonAWalkOrAControlCharacter()
    {
        assertTrue(StudyValidationService.isPlainPackageShortName("cdisc-sdtmig-3-4"));
        assertTrue(StudyValidationService.isPlainPackageShortName("corej-sendig-dart-1-2"));
        for (String name : List.of("a/b", "a\\b", "c:x", "..", "a..b", "a\nb", "a\rb", "a\tb",
                "a\u007fb", ""))
        {
            assertFalse(StudyValidationService.isPlainPackageShortName(name), name);
        }
    }

    // ---- M2: a manifest names files of its own directory ----


    /**
     * A client-named rules directory's {@code packages.json} naming other paths: the absence check
     * listed which of them do not exist - an existence oracle. Now the manifest is refused at load
     * with the same message whether the named file exists or not.
     */
    @Test
    void aManifestEntryThatIsAPathIsRefusedAtLoadWhetherItsFileExistsOrNot() throws IOException
    {
        Path present = pack(tmp.resolve("elsewhere/rules-present-1-0.json"), "P-1");
        for (String entry : List.of(present.toString(), tmp + "/elsewhere/rules-absent-1-0.json",
                "../elsewhere/rules-present-1-0.json", "sub/rules-present-1-0.json",
                "rules-x-1-0.json/../../elsewhere/rules-present-1-0.json"))
        {
            Path rulesDir = Files.createDirectories(tmp.resolve("rules-" + System.nanoTime()));
            new RulePackageManifest(List.of(
                    new RulePackageManifest.Entry(entry, "CDISC", "custom", "1-0", 1, List.of())))
                            .writeTo(rulesDir);

            IOException refused = assertThrows(IOException.class,
                    () -> RulePackageManifest.load(rulesDir), entry);

            assertEquals("invalid " + rulesDir.resolve("packages.json") + ": the entry \"" + entry
                    + "\" is no plain package file name (rules-<short>.json, no directory, no"
                    + " '..'); a manifest names files of its own rules directory only",
                    refused.getMessage());
        }
    }


    /** The absence check itself refuses such an entry before it looks anything up. */
    @Test
    void theAbsenceCheckRefusesAPathEntryBeforeAnyLookUp() throws IOException
    {
        Path rulesDir = Files.createDirectories(tmp.resolve("rules"));
        Path present = pack(tmp.resolve("elsewhere/rules-present-1-0.json"), "P-1");
        String absent = tmp + "/elsewhere/rules-absent-1-0.json";
        for (String entry : List.of(present.toString(), absent))
        {
            RulePackageManifest manifest = new RulePackageManifest(List.of(
                    new RulePackageManifest.Entry(entry, "CDISC", "custom", "1-0", 1, List.of())));

            StudyValidationException refused = assertThrows(StudyValidationException.class,
                    () -> StudyValidationService.validateManifestAgainstDisk(rulesDir, manifest),
                    entry);

            assertEquals("packages.json in " + rulesDir.toAbsolutePath() + " names 1 entry(ies)"
                    + " that are no plain package file name (rules-<short>.json, no directory, no"
                    + " '..'): " + entry + ". The manifest names files of its own rules directory"
                    + " only.", refused.getMessage());
        }
    }


    @Test
    void aPlainPackageFileNameIsARulesJsonNameOfTheDirectoryItself()
    {
        for (String name : List.of("rules-cdisc-sdtmig-3-4.json", "rules-define-pmda-2-1.json",
                "rules-x.json"))
        {
            assertTrue(RulePackageManifest.isPlainPackageFileName(name), name);
        }
        for (String name : List.of("rules-.json", "x.json", "rules-x.yaml", "/r/rules-x.json",
                "sub/rules-x.json", "rules-x\\y.json", "C:rules-x.json", "rules-..json",
                "rules-a..b.json", "rules-x\n.json", "rules-x\u0000.json", "rules-x\u007f.json"))
        {
            assertFalse(RulePackageManifest.isPlainPackageFileName(name), name);
        }
    }
}
