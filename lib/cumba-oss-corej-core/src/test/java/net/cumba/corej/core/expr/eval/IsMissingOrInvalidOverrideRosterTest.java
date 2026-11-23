package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-bugfix-datavalues-missing-contract} T3 (DM-D3): every {@code isMissingOrInvalid()}
 * declaration in the engine's main sources, an EXACT roster with a reason per row.
 *
 * <p>
 * {@code IDataValue.isMissingOrInvalid()} carries an obligation — a value whose {@code getValue()}
 * is a {@code MissingValue} answers {@code true} — and {@code TypedValue.missingIdentityOf} asks it
 * first, reading the value only of a cell that answered {@code true} (B4). An engine cell that
 * overrode it with {@code false} over a missing payload is exactly the defect this plan fixed
 * ({@code DataValues.of(MIS_A)}). A new override reds here until it is listed with the reason it
 * keeps the obligation.
 * </p>
 *
 * <p>
 * The scan covers {@code src/main/java} of every module of the engine repo (the twin's
 * {@code cumba-oss-corej-*} names normalised); a declaration is {@code boolean
 * isMissingOrInvalid()} on a code line, whatever its modifiers ({@code public}, {@code final},
 * {@code synchronized}, an interface {@code default} — RV-P61T2b LOW-2). ⛔ Blind spot: an
 * implementation outside the engine repo (the datatable's value classes have their own roster,
 * {@code IDataValueMissingContractTest}).
 * </p>
 */
class IsMissingOrInvalidOverrideRosterTest
{

    private static final Pattern DECLARATION = Pattern
            .compile("\\bboolean\\s+isMissingOrInvalid\\s*\\(\\s*\\)");

    /** module-relative path → declarations, each kept for the reason named. */
    private static final Map<String, Integer> EXPECTED = Map.of(
            // DataValues$NumberCell: its value is a Number, never a MissingValue; the of(Object)
            // wrapper: requirePayload admits no MissingValue (a missing is DataValues.missing)
            "cumba-corej-core/src/main/java/net/cumba/corej/core/expr/eval/DataValues.java", 2);

    /** The engine repo's modules — fewer means the scan is not seeing the repo. */
    private static final int MIN_MODULES = 6;

    @Test
    void theOverridesAreExactlyTheRoster() throws IOException
    {
        Path lib = Path.of("").toAbsolutePath().getParent();
        Scan scan = declarations(lib);
        assertTrue(scan.modules() >= MIN_MODULES, "only " + scan.modules() + " modules under " + lib
                + " — the roster would pass" + " vacuously");
        assertTrue(scan.files() >= 400, "only " + scan.files() + " main sources under " + lib);
        assertEquals(new TreeMap<>(EXPECTED), scan.found(),
                "the isMissingOrInvalid() overrides of the engine moved — a new one keeps"
                        + " IDataValue's obligation (getValue() instanceof MissingValue ⇒ true) and"
                        + " is listed here with its reason");
    }


    /**
     * Sensitivity arm: a planted override in a scratch tree is found in each modifier form
     * ({@code public}, {@code public final}, an interface {@code default}), a call is not.
     */
    @Test
    void theScanSeesAPlantedOverride(@TempDir Path aLib) throws IOException
    {
        Path src = aLib.resolve("cumba-oss-corej-x/src/main/java/p");
        Files.createDirectories(src);
        Files.writeString(src.resolve("Cell.java"),
                String.join("\n", "package p;", "final class Cell {", "    @Override",
                        "    public boolean isMissingOrInvalid()", "    {", "        return false;",
                        "    }", "    // public boolean isMissingOrInvalid() in a comment",
                        "    boolean asks(Cell c)", "    {",
                        "        return c.isMissingOrInvalid();", "    }", "}"));
        Files.writeString(src.resolve("FinalCell.java"),
                String.join("\n", "package p;", "class FinalCell {", "    @Override",
                        "    public final boolean isMissingOrInvalid()", "    {",
                        "        return false;", "    }", "}"));
        Files.writeString(src.resolve("Cells.java"),
                String.join("\n", "package p;", "interface Cells {", "    @Override",
                        "    default boolean isMissingOrInvalid()", "    {",
                        "        return false;", "    }", "}"));
        Scan scan = declarations(aLib);
        assertEquals(Map.of("cumba-corej-x/src/main/java/p/Cell.java", 1,
                "cumba-corej-x/src/main/java/p/FinalCell.java", 1,
                "cumba-corej-x/src/main/java/p/Cells.java", 1), scan.found());
        assertEquals(1, scan.modules());
    }

    record Scan(Map<String, Integer> found, int modules, int files)
    {
    }

    static Scan declarations(Path aLib) throws IOException
    {
        Map<String, Integer> found = new TreeMap<>();
        int modules = 0;
        int files = 0;
        List<Path> moduleDirs;
        try (Stream<Path> list = Files.list(aLib))
        {
            moduleDirs = list.filter(m -> Files.isDirectory(m.resolve("src/main/java"))).sorted()
                    .toList();
        }
        for (Path module : moduleDirs)
        {
            modules++;
            String name = module.getFileName().toString().replace("cumba-oss-corej-",
                    "cumba-corej-");
            List<Path> sources;
            try (Stream<Path> walk = Files.walk(module.resolve("src/main/java")))
            {
                sources = walk.filter(f -> f.toString().endsWith(".java")).sorted().toList();
            }
            for (Path f : sources)
            {
                files++;
                int n = 0;
                for (String line : Files.readAllLines(f, StandardCharsets.UTF_8))
                {
                    String code = line.strip();
                    if (code.startsWith("*") || code.startsWith("//") || code.startsWith("/*"))
                    {
                        continue;
                    }
                    Matcher m = DECLARATION.matcher(code);
                    while (m.find())
                    {
                        n++;
                    }
                }
                if (n > 0)
                {
                    found.put(name + "/" + module.relativize(f).toString().replace('\\', '/'), n);
                }
            }
        }
        return new Scan(found, modules, files);
    }
}
