package net.cumba.corej.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import net.cumba.corej.core.model.StandardRef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link PackageStandardsMap}: loading {@code rules-src/package-standards.json} and expanding it.
 */
class PackageStandardsMapTest
{

    private static final String MAP = """
            {
              "standards": {
                "SDTMIG": { "primary": ["sdtmig/{version}"] },
                "ADaMIG": {
                  "primary": ["ADAM/AdamIG-{version}"],
                  "companionByVersion": {
                    "1-3": ["sdtmig/3-4", "sdtmig/{version}"]
                  }
                }
              }
            }
            """;

    private static Path write(Path aBase, String aJson) throws IOException
    {
        Path file = aBase.resolve(PackageStandardsMap.FILE);
        Files.createDirectories(file.getParent());
        Files.writeString(file, aJson);
        return file;
    }


    @Test
    void primariesComeFirstThenTheVersionsCompanionsExpandedAndLowerCased(@TempDir Path aBase)
        throws IOException
    {
        write(aBase, MAP);
        PackageStandardsMap map = PackageStandardsMap.load(aBase);
        assertEquals(
                List.of(new StandardRef("adam/adamig-1-3", StandardRef.Role.PRIMARY),
                        new StandardRef("sdtmig/3-4", StandardRef.Role.COMPANION),
                        new StandardRef("sdtmig/1-3", StandardRef.Role.COMPANION)),
                map.forPackage("ADaMIG", "1.3"));
        // a version without companions declares the primary only
        assertEquals(List.of(new StandardRef("adam/adamig-1-1", StandardRef.Role.PRIMARY)),
                map.forPackage("ADaMIG", "1.1"));
        assertEquals(List.of(new StandardRef("sdtmig/3-4", StandardRef.Role.PRIMARY)),
                map.forPackage("SDTMIG", "3-4"));
        assertEquals(List.of(), map.forPackage("SENDIG", "3.1"), "an unmapped standard");
    }


    /**
     * D11: the {@code .cdt} harness asks with the library token ({@code adamig}), the map is keyed
     * by the display name ({@code ADaMIG}): one spelling decides, case-insensitively.
     */
    @Test
    void theStandardIsLookedUpCaseInsensitively(@TempDir Path aBase) throws IOException
    {
        write(aBase, MAP);
        PackageStandardsMap map = PackageStandardsMap.load(aBase);
        assertEquals(map.forPackage("ADaMIG", "1.3"), map.forPackage("adamig", "1.3"));
        assertEquals(List.of(new StandardRef("sdtmig/3-4", StandardRef.Role.PRIMARY)),
                map.forPackage("sdtmig", "3.4"), "the second key of the map");
        assertEquals(List.of(), map.forPackage("sendig", "3.1"), "still unmapped");
    }


    /**
     * {@code PLAN-engine-tig-standard-runs} X-21 / X-34 (PN-C11): a TIG leg package answers its one
     * primary, and the ADaM leg its declared SDTM-leg companion (TX-D10) — the map's existing
     * shape, keyed by the leg package's standard token.
     */
    @Test
    void aTigLegPackageDeclaresItsOnePrimary_andTheAdamLegItsCompanion(@TempDir Path aBase)
        throws IOException
    {
        write(aBase, """
                {
                  "standards": {
                    "TIG-SDTM": { "primary": ["tig/{version}/sdtm"] },
                    "TIG-ADAM": {
                      "primary": ["tig/{version}/adam"],
                      "companionByVersion": { "1-0": ["tig/{version}/sdtm"] }
                    }
                  }
                }
                """);
        PackageStandardsMap map = PackageStandardsMap.load(aBase);
        assertEquals(List.of(new StandardRef("tig/1-0/sdtm", StandardRef.Role.PRIMARY)),
                map.forPackage("TIG-SDTM", "1.0"));
        assertEquals(
                List.of(new StandardRef("tig/1-0/adam", StandardRef.Role.PRIMARY),
                        new StandardRef("tig/1-0/sdtm", StandardRef.Role.COMPANION)),
                map.forPackage("TIG-ADAM", "1.0"));
        assertEquals(List.of(), map.forPackage("TIG", "1.0"), "no all-legs entry");
    }


    @Test
    void loadOrEmptyReadsAPresentFileAndDeclaresNothingWithoutOne(@TempDir Path aBase)
        throws IOException
    {
        assertEquals(List.of(), PackageStandardsMap.loadOrEmpty(aBase).forPackage("SDTMIG", "3.4"));
        assertEquals(List.of(), PackageStandardsMap.empty().forPackage("SDTMIG", "3.4"));
        write(aBase, MAP);
        assertEquals(List.of(new StandardRef("sdtmig/3-4", StandardRef.Role.PRIMARY)),
                PackageStandardsMap.loadOrEmpty(aBase).forPackage("SDTMIG", "3.4"));
    }


    @Test
    void aMissingFileOrStandardsObjectIsAnError(@TempDir Path aBase) throws IOException
    {
        IOException missing = assertThrows(IOException.class,
                () -> PackageStandardsMap.load(aBase));
        assertEquals(
                "required packaging input missing: "
                        + aBase.resolve(PackageStandardsMap.FILE).toAbsolutePath(),
                missing.getMessage());
        Path file = write(aBase, "{\"other\": {}}");
        assertEquals("no 'standards' object in " + file.toAbsolutePath(),
                assertThrows(IOException.class, () -> PackageStandardsMap.load(aBase))
                        .getMessage());
        write(aBase, "{\"standards\": []}");
        assertEquals("no 'standards' object in " + file.toAbsolutePath(),
                assertThrows(IOException.class, () -> PackageStandardsMap.load(aBase))
                        .getMessage());
        // the file is read as a file: a directory of the same name is "missing"
        Files.delete(file);
        Files.createDirectory(file);
        assertThrows(IOException.class, () -> PackageStandardsMap.load(aBase),
                "a directory is not the map");
        assertEquals(List.of(), PackageStandardsMap.loadOrEmpty(aBase).forPackage("SDTMIG", "3.4"));
    }


    /**
     * {@code PLAN-feature-rule-editor-packaging} P1: the text form a caller without a corpus tree
     * uses (the editor reads the file from a branch) answers what the file form answers, and names
     * the given source in a refusal.
     */
    @Test
    void theTextFormAnswersAsTheFileForm(@TempDir Path aBase) throws IOException
    {
        write(aBase, MAP);
        PackageStandardsMap parsed = PackageStandardsMap.parse(MAP, "branch b");
        PackageStandardsMap loaded = PackageStandardsMap.load(aBase);
        for (String[] pkg : new String[][]
        {
                {
                        "ADaMIG", "1.3"
                },
                {
                        "SDTMIG", "3.4"
                },
                {
                        "SENDIG", "3.1"
                }
        })
        {
            assertEquals(loaded.forPackage(pkg[0], pkg[1]), parsed.forPackage(pkg[0], pkg[1]));
        }
        assertEquals("no 'standards' object in branch b",
                assertThrows(IOException.class, () -> PackageStandardsMap.parse("{}", "branch b"))
                        .getMessage());
        assertThrows(IOException.class, () -> PackageStandardsMap.parse("", "branch b"));
        assertThrows(IOException.class, () -> PackageStandardsMap.parse("{", "branch b"));
    }
}
