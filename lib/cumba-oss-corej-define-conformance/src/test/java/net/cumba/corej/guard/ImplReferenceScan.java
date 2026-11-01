package net.cumba.corej.guard;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.Enumeration;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The scanner behind {@code ImplFreeMainCodeTest} ({@code PLAN-datatable-api-for-engine-mq13} §3
 * G3): engine main code names no {@code cumba-datatable-impl} class, in any spelling the compiler
 * keeps or the source carries.
 *
 * <ul>
 * <li><b>Bytecode</b> ({@link #scanClasses}): every {@code *.class} of a module's main output —
 * inner classes included — is searched for the byte sequences {@value #INTERNAL_FORM} and
 * {@value #BINARY_FORM}, each as a whole package name: followed by a byte that cannot continue a
 * Java identifier, or by the end. A type reference (field, call, cast, signature) lands in the
 * constant pool in the internal form; a string constant ({@code Class.forName("…")} included) in
 * the binary form. The output is located through a named main class's {@link CodeSource}: a
 * directory or a jar; anything else fails.</li>
 * <li><b>Source</b> ({@link #scanSources}): every {@code *.java} under a source root is searched
 * for {@value #BINARY_FORM} as TEXT, comments included, as a whole package name (not followed by an
 * identifier character) — so a class ({@code net.cumba.datatable.impl.X}) and the package itself (a
 * {@code {@link}} or {@code @see} naming it) are both caught. The engine runs no doclint, so an FQN
 * {@code {@link}} in a comment compiles to nothing the bytecode scan could see.</li>
 * </ul>
 *
 * <p>
 * Byte-identical in every engine module and across the engine twins (core's
 * {@code ImplReferenceScanSelfTest} checks the six copies and proves the detector on fixtures, one
 * per spelling).
 * </p>
 */
public final class ImplReferenceScan
{

    /** The package of the implementation module, as a type reference names it. */
    public static final String INTERNAL_FORM = "net/cumba/datatable/impl";

    /** The package of the implementation module, as a string constant or source text names it. */
    public static final String BINARY_FORM = "net.cumba.datatable.impl";

    private static final byte[] INTERNAL_BYTES = INTERNAL_FORM.getBytes(StandardCharsets.UTF_8);

    private static final byte[] BINARY_BYTES = BINARY_FORM.getBytes(StandardCharsets.UTF_8);

    /**
     * The binary form as a whole package name in source text: not followed by a character that
     * continues a Java identifier ({@code net.cumba.datatable.implementation} is another name).
     */
    private static final Pattern SOURCE_PATTERN = Pattern
            .compile(Pattern.quote(BINARY_FORM) + "(?!\\p{javaJavaIdentifierPart})");

    private ImplReferenceScan()
    {
    }

    /**
     * The result of one scan.
     *
     * @param scanned
     *            every unit read: class names ({@code a.b.C$D}) or source paths relative to the
     *            root
     * @param offenders
     *            the units naming the implementation package
     */
    public record Result(Set<String> scanned, Set<String> offenders)
    {
    }

    /**
     * The main output holding {@code anchor}: its {@link CodeSource} location, a directory or a
     * jar.
     *
     * @param anchor
     *            a class of the module's main code
     * @return the location
     * @throws IllegalStateException
     *             if the class has no code source, or it is neither a directory nor a jar
     */
    public static Path outputOf(Class<?> anchor)
    {
        CodeSource source = anchor.getProtectionDomain().getCodeSource();
        URL url = source == null ? null : source.getLocation();
        if (url == null)
        {
            throw new IllegalStateException(anchor.getName() + " has no code source location");
        }
        Path location;
        try
        {
            location = Path.of(url.toURI());
        }
        catch (URISyntaxException | IllegalArgumentException ex)
        {
            throw new IllegalStateException("not a file location: " + url, ex);
        }
        if (Files.isDirectory(location)
                || (Files.isRegularFile(location) && location.toString().endsWith(".jar")))
        {
            return location;
        }
        throw new IllegalStateException("the main output of " + anchor.getName()
                + " is neither a directory nor a jar: " + location);
    }


    /**
     * Scans every {@code *.class} under {@code output} (a directory or a jar).
     *
     * @param output
     *            the main output
     * @return the class names read and those naming the implementation package
     * @throws IOException
     *             if a class cannot be read
     */
    public static Result scanClasses(Path output) throws IOException
    {
        Set<String> scanned = new TreeSet<>();
        Set<String> offenders = new TreeSet<>();
        if (Files.isDirectory(output))
        {
            List<Path> classes;
            try (Stream<Path> walk = Files.walk(output))
            {
                classes = walk
                        .filter(p -> p.toString().endsWith(".class") && Files.isRegularFile(p))
                        .toList();
            }
            for (Path p : classes)
            {
                String name = className(output.relativize(p).toString().replace('\\', '/'));
                scanned.add(name);
                if (namesImpl(Files.readAllBytes(p)))
                {
                    offenders.add(name);
                }
            }
        }
        else
        {
            try (JarFile jar = new JarFile(output.toFile()))
            {
                Enumeration<JarEntry> entries = jar.entries();
                while (entries.hasMoreElements())
                {
                    JarEntry e = entries.nextElement();
                    if (e.isDirectory() || !e.getName().endsWith(".class"))
                    {
                        continue;
                    }
                    String name = className(e.getName());
                    scanned.add(name);
                    try (InputStream in = jar.getInputStream(e))
                    {
                        if (namesImpl(in.readAllBytes()))
                        {
                            offenders.add(name);
                        }
                    }
                }
            }
        }
        return new Result(scanned, offenders);
    }


    /**
     * Scans every {@code *.java} under {@code root} as text, comments included.
     *
     * @param root
     *            a source root
     * @return the source paths (relative to {@code root}) read and those naming the implementation
     *         package
     * @throws IOException
     *             if a source cannot be read
     */
    public static Result scanSources(Path root) throws IOException
    {
        Set<String> scanned = new TreeSet<>();
        Set<String> offenders = new TreeSet<>();
        List<Path> sources;
        try (Stream<Path> walk = Files.walk(root))
        {
            sources = walk.filter(p -> p.toString().endsWith(".java") && Files.isRegularFile(p))
                    .toList();
        }
        for (Path p : sources)
        {
            String name = root.relativize(p).toString().replace('\\', '/');
            scanned.add(name);
            if (namesImpl(Files.readString(p, StandardCharsets.UTF_8)))
            {
                offenders.add(name);
            }
        }
        return new Result(scanned, offenders);
    }


    /**
     * The {@code *.java} files under {@code root} that are not {@code package-info.java} — the
     * population a module's class count must reach.
     *
     * @param root
     *            a source root
     * @return their paths relative to {@code root}
     * @throws IOException
     *             if the tree cannot be walked
     */
    public static Set<String> compilationUnits(Path root) throws IOException
    {
        Set<String> out = new TreeSet<>();
        try (Stream<Path> walk = Files.walk(root))
        {
            walk.filter(p -> p.toString().endsWith(".java") && Files.isRegularFile(p)
                    && !"package-info.java".equals(p.getFileName().toString()))
                    .forEach(p -> out.add(root.relativize(p).toString().replace('\\', '/')));
        }
        return out;
    }


    /**
     * The module directory: the {@code projectBasedir} system property every Surefire and Pitest
     * block passes, else — an IDE run — the directory two levels above a {@code target/classes}
     * main output. The output must lie inside it: an anchor class of ANOTHER module (a copy-pasted
     * guard) would otherwise scan that module's classes against this module's sources.
     *
     * @param output
     *            the module's main output
     * @return the module directory
     * @throws IllegalStateException
     *             if neither applies, or the output lies outside the {@code projectBasedir} module
     */
    public static Path moduleDir(Path output)
    {
        String basedir = System.getProperty("projectBasedir");
        if (basedir != null)
        {
            Path module = Path.of(basedir).toAbsolutePath().normalize();
            if (!output.toAbsolutePath().normalize().startsWith(module))
            {
                throw new IllegalStateException(
                        "the output " + output + " does not belong to this module " + module
                                + " (an anchor class of another module?)");
            }
            return module;
        }
        Path parent = output.getParent();
        if (Files.isDirectory(output)
                && (output.endsWith("classes") || output.endsWith("test-classes")) && parent != null
                && parent.getParent() != null)
        {
            return parent.getParent();
        }
        throw new IllegalStateException(
                "no projectBasedir property and no target/classes output: " + output);
    }


    /**
     * Whether class-file bytes name the implementation package in either form, as a whole package
     * name.
     *
     * @param bytes
     *            a class file
     * @return true when either byte sequence occurs, followed by a byte that cannot continue an
     *         identifier or by the end
     */
    public static boolean namesImpl(byte[] bytes)
    {
        return containsWhole(bytes, INTERNAL_BYTES) || containsWhole(bytes, BINARY_BYTES);
    }


    /**
     * Whether source text names the implementation package as a whole package name.
     *
     * @param text
     *            a source file's text
     * @return true when {@value #BINARY_FORM} occurs, not followed by an identifier character
     */
    public static boolean namesImpl(String text)
    {
        return SOURCE_PATTERN.matcher(text).find();
    }


    private static boolean containsWhole(byte[] haystack, byte[] needle)
    {
        for (int i = 0; i <= haystack.length - needle.length; i++)
        {
            if (matchesAt(haystack, needle, i) && (i + needle.length == haystack.length
                    || !continuesIdentifier(haystack[i + needle.length])))
            {
                return true;
            }
        }
        return false;
    }


    /**
     * Whether a class-file byte may continue a Java identifier: an ASCII letter, digit, {@code _}
     * or {@code $}, or any byte of a multi-byte (modified UTF-8) character.
     */
    private static boolean continuesIdentifier(byte b)
    {
        return b < 0 || b == '_' || b == '$' || (b >= '0' && b <= '9') || (b >= 'a' && b <= 'z')
                || (b >= 'A' && b <= 'Z');
    }


    private static boolean matchesAt(byte[] haystack, byte[] needle, int at)
    {
        for (int j = 0; j < needle.length; j++)
        {
            if (haystack[at + j] != needle[j])
            {
                return false;
            }
        }
        return true;
    }


    private static String className(String entry)
    {
        return entry.substring(0, entry.length() - ".class".length()).replace('/', '.');
    }
}
