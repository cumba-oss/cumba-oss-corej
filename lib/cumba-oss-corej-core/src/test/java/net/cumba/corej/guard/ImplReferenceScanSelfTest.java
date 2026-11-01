package net.cumba.corej.guard;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import net.cumba.corej.guard.fixture.CleanFixture;
import net.cumba.corej.guard.fixture.ImplFieldTypeFixture;
import net.cumba.corej.guard.fixture.ImplLinkInCommentFixture;
import net.cumba.corej.guard.fixture.ImplStaticCallFixture;
import net.cumba.corej.guard.fixture.ImplStringFixture;
import org.junit.jupiter.api.Test;

/**
 * The detector behind {@code ImplFreeMainCodeTest} is proven, not assumed
 * ({@code PLAN-datatable-api-for-engine-mq13} §3 G3; memory <i>silent self-disarming guards</i>):
 * the same {@link ImplReferenceScan} the six module guards run flags one fixture per spelling and
 * leaves a clean one alone, and the six copies of the scanner exist and are byte-identical.
 */
class ImplReferenceScanSelfTest
{

    private static final String FIXTURE_DIR = "net/cumba/corej/guard/fixture/";

    private static final String MODULE_GUARD_DIR = "src/test/java/net/cumba/corej/guard/";

    /** The engine modules: each carries the guard (core, define-conformance, report-json, …). */
    private static final int ENGINE_MODULES = 6;

    @Test
    void theBytecodeScanFlagsEachSpellingAndNoCleanClass() throws IOException
    {
        Path output = ImplReferenceScan.outputOf(ImplStringFixture.class);
        ImplReferenceScan.Result r = ImplReferenceScan.scanClasses(output);
        for (Class<?> flagged : List.of(ImplFieldTypeFixture.class, ImplStaticCallFixture.class,
                ImplStringFixture.class))
        {
            assertTrue(r.scanned().contains(flagged.getName()), () -> flagged + " not read");
            assertTrue(r.offenders().contains(flagged.getName()),
                    () -> flagged.getSimpleName() + " names impl and must be flagged");
        }
        for (Class<?> clean : List.of(CleanFixture.class, ImplLinkInCommentFixture.class))
        {
            assertTrue(r.scanned().contains(clean.getName()), () -> clean + " not read");
            assertFalse(r.offenders().contains(clean.getName()),
                    () -> clean.getSimpleName() + " has no impl reference in its class file");
        }
    }


    @Test
    void theSourceScanFlagsALinkInAComment() throws IOException
    {
        Path fixtures = moduleDir().resolve("src/test/java").resolve(FIXTURE_DIR);
        ImplReferenceScan.Result r = ImplReferenceScan.scanSources(fixtures);
        assertEquals(Set.of("CleanFixture.java", "ImplFieldTypeFixture.java",
                "ImplLinkInCommentFixture.java", "ImplStaticCallFixture.java",
                "ImplStringFixture.java"), r.scanned());
        assertEquals(Set.of("ImplFieldTypeFixture.java", "ImplLinkInCommentFixture.java",
                "ImplStaticCallFixture.java", "ImplStringFixture.java"), r.offenders());
    }


    /**
     * Erosion: every engine module carries the scanner, byte-identical, and its own
     * {@code ImplFreeMainCodeTest} — identical to core's but for the anchor line. Hard fail: a
     * module that lost its guard is the case this exists for.
     */
    @Test
    void everyEngineModuleCarriesTheSameGuard() throws IOException
    {
        Path core = moduleDir();
        Path parent = core.toAbsolutePath().normalize().getParent();
        List<Path> scanners = new ArrayList<>();
        try (Stream<Path> modules = Files.list(parent))
        {
            modules.map(m -> m.resolve(MODULE_GUARD_DIR + "ImplReferenceScan.java"))
                    .filter(Files::isRegularFile).sorted().forEach(scanners::add);
        }
        assertEquals(ENGINE_MODULES, scanners.size(), () -> "scanner copies: " + scanners);
        byte[] reference = Files
                .readAllBytes(core.resolve(MODULE_GUARD_DIR + "ImplReferenceScan.java"));
        String test = withoutAnchor(core.resolve(MODULE_GUARD_DIR + "ImplFreeMainCodeTest.java"));
        for (Path s : scanners)
        {
            assertArrayEquals(reference, Files.readAllBytes(s), () -> s + " differs from core's");
            Path guard = s.resolveSibling("ImplFreeMainCodeTest.java");
            assertTrue(Files.isRegularFile(guard), () -> "no " + guard);
            assertEquals(test, withoutAnchor(guard), () -> guard + " differs from core's");
        }
    }


    private static String withoutAnchor(Path test) throws IOException
    {
        String text = Files.readString(test, StandardCharsets.UTF_8);
        String marker = "private static final Class<?> ANCHOR = ";
        int at = text.indexOf(marker);
        assertTrue(at >= 0, () -> test + " has no anchor line");
        int end = text.indexOf(';', at);
        return text.substring(0, at) + text.substring(end);
    }


    private static Path moduleDir()
    {
        return ImplReferenceScan.moduleDir(ImplReferenceScan.outputOf(ImplReferenceScan.class));
    }
}
