package net.cumba.corej.guard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * ⛔ {@code PLAN-datatable-api-for-engine-mq13} §3 G3 (owner ruling MQ-2 (a), 2026-10-31: zero
 * implementation imports, no exemption): this module's main code names no
 * {@code cumba-datatable-impl} class — neither in its bytecode (type references, string constants)
 * nor in its source text (comments included). G1 (impl at runtime scope) and G2 (the enforcer) keep
 * it off the compile classpath; this test catches what compiles without it: a string constant, and
 * an FQN {@code {@link}} in a comment.
 *
 * <p>
 * Not vacuous: the anchor's main output must lie inside this module ({@code projectBasedir}; an
 * anchor copied from another module fails), the scan reads at least one class per compilation unit
 * of {@code src/main/java}, the source scan reads exactly those units, and the anchor class is
 * among the scanned classes. The detector itself is proven in core's
 * {@code ImplReferenceScanSelfTest}.
 * </p>
 */
class ImplFreeMainCodeTest
{

    /** A main class of this module: its code source is the main output scanned. */
    private static final Class<?> ANCHOR = net.cumba.corej.define.conformance.rule.DefineRulePackageManifest.class;

    @Test
    void mainBytecodeNamesNoImplClass() throws IOException
    {
        Path output = ImplReferenceScan.outputOf(ANCHOR);
        Path sources = ImplReferenceScan.moduleDir(output).resolve("src/main/java");
        Set<String> units = ImplReferenceScan.compilationUnits(sources);
        ImplReferenceScan.Result r = ImplReferenceScan.scanClasses(output);
        assertTrue(r.scanned().contains(ANCHOR.getName()), () -> "the anchor " + ANCHOR.getName()
                + " is not among the classes read from " + output);
        assertTrue(!units.isEmpty() && r.scanned().size() >= units.size(),
                () -> r.scanned().size() + " classes read from " + output + " for " + units.size()
                        + " compilation units under " + sources);
        assertEquals(Set.of(), r.offenders(),
                "main classes naming " + ImplReferenceScan.BINARY_FORM + " (impl is runtime-only)");
    }


    @Test
    void mainSourceNamesNoImplPackage() throws IOException
    {
        Path sources = ImplReferenceScan.moduleDir(ImplReferenceScan.outputOf(ANCHOR))
                .resolve("src/main/java");
        assertTrue(Files.isDirectory(sources), () -> "no source root " + sources);
        Set<String> units = ImplReferenceScan.compilationUnits(sources);
        ImplReferenceScan.Result r = ImplReferenceScan.scanSources(sources);
        assertTrue(r.scanned().containsAll(units) && !units.isEmpty(),
                () -> "the source scan read " + r.scanned().size() + " of " + units.size()
                        + " compilation units under " + sources);
        assertEquals(Set.of(), r.offenders(), "main sources naming " + ImplReferenceScan.BINARY_FORM
                + " (comments included: the engine runs no doclint)");
    }
}
