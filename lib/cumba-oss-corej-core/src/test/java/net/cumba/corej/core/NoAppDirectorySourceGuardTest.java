package net.cumba.corej.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Rule (A) of PLAN-feature-profile-directory for this library module: a library's persistent
 * locations are inputs its application sets, so no file under {@code src/main} of this module names
 * the application directory - the token {@code cumbaDataBrowser} in any case - or the
 * {@code user.home} property, except what {@link #ALLOWED} names, file by file and token by token.
 * <p>
 * The text is read raw, on purpose: a comment or a resource counts like code, because a javadoc
 * promising a home default documents one, and a message naming the directory tells the user to look
 * there. A finding is a token at a line of a file; every allow-list entry must still cover one (a
 * stale entry is an exemption nobody needs, and it reds). The guard asserts its reach - a floor of
 * Java files under {@code src/main/java} and an anchor file - and on every run that it reports
 * planted violations and passes planted look-alikes.
 * </p>
 * <p>
 * ⚠ Reach: every regular file under this module's {@code src/main} (it reads
 * {@code projectBasedir}, the module's own directory, which Surefire and the Pitest minions set),
 * read as ISO-8859-1 so that any encoding shows the ASCII tokens; a compressed resource is not
 * looked into. A location built by concatenation, or read through another channel (an environment
 * variable such as {@code HOME}, a dependency's API), is not seen. Test sources are out of reach: a
 * test may set the home to sandbox itself.
 * </p>
 * <p>
 * ⚑ The same guard lives in each library module PLAN-feature-profile-directory phase 5 lists; only
 * the package, the floor, the anchor and {@link #ALLOWED} differ.
 * </p>
 */
class NoAppDirectorySourceGuardTest
{

    /**
     * Every Java file under {@code src/main/java} of this module: fewer means the scan looked in
     * the wrong place, or a file left its reach (re-seat it, with the reason, when a file is
     * removed on purpose).
     */
    private static final int MIN_MAIN_FILES = 348;

    /** A main file the scan must have read. */
    private static final String MAIN_ANCHOR = "src/main/java/net/cumba/corej/core/metadata/store/StoreMetadataProviderFactory.java";

    /**
     * The uses this module keeps on purpose, one entry per file and token, each with the member it
     * serves and why: none, this module names no application directory and reads no home.
     */
    private static final List<Allowed> ALLOWED = List.of();

    /** The application directory's name, in any case: {@code .cumbaDataBrowser} and spellings. */
    private static final Pattern APP_DIRECTORY = Pattern.compile("(?i)cumbadatabrowser");

    /**
     * The home property, as a {@code -D} option, a literal or a comment alike: no Java identifier
     * character after it, so {@code user.homepage} is no finding; anything may precede it, so
     * {@code -Duser.home} is one.
     */
    private static final Pattern USER_HOME = Pattern
            .compile("user\\.home(?!\\p{javaJavaIdentifierPart})");

    @Test
    void mainSourcesNameNoApplicationDirectoryAndNoHomeBeyondTheAllowList()
    {
        Map<String, String> sources = sources();
        long java = sources.keySet().stream()
                .filter(f -> f.startsWith("src/main/java/") && f.endsWith(".java")).count();
        assertTrue(java >= MIN_MAIN_FILES,
                "scanned " + java + " Java files under src/main/java, floor " + MIN_MAIN_FILES
                        + ": the guard lost its reach");
        assertTrue(sources.containsKey(MAIN_ANCHOR), "not scanned: " + MAIN_ANCHOR);
        assertEquals(List.of(), violations(findings(sources), ALLOWED));
    }


    @Test
    void theGuardReportsPlantedViolationsAndPassesLookAlikes()
    {
        Map<String, String> planted = new LinkedHashMap<>();
        planted.put("p/Literal.java", """
                class Literal { String dir = ".cumbaDataBrowser"; }
                """);
        planted.put("p/Javadoc.java", """
                /**
                 * Kept in {@code ~/.cumbaDataBrowser/store.zip}.
                 */
                class Javadoc { }
                """);
        planted.put("p/LineComment.java", """
                class LineComment {
                    // falls back to user.home when unset
                }
                """);
        planted.put("p/Property.java", """
                class Property { String home = System.getProperty("user.home", "."); }
                """);
        planted.put("p/UpperCase.java", """
                class UpperCase { String dir = ".CUMBADATABROWSER"; }
                """);
        planted.put("p/messages.properties", """
                hint=Start with -Duser.home=/elsewhere
                """);
        planted.put("p/TwoOnOneLine.java", """
                class TwoOnOneLine { String a = "user.home"; String b = "user.home"; }
                """);
        planted.put("p/Fine.java", """
                /** The cumba-databrowser artifact, net.cumba.dataviewer, the user's home page. */
                class Fine {
                    String homepage = "user.homepage";
                    String underscore = "user_home";
                    String joined = "userhome";
                    String browser = "cumba DataBrowser";
                    String dotted = "cumbaData.Browser";
                    String other = "user.dir";
                }
                """);
        List<String> found = violations(findings(planted), List.of());
        assertEquals(
                List.of("p/Literal.java:1: cumbaDataBrowser", "p/Javadoc.java:2: cumbaDataBrowser",
                        "p/LineComment.java:2: user.home", "p/Property.java:1: user.home",
                        "p/UpperCase.java:1: cumbaDataBrowser",
                        "p/messages.properties:1: user.home", "p/TwoOnOneLine.java:1: user.home",
                        "p/TwoOnOneLine.java:1: user.home"),
                found, "one finding per planted violation, none for p/Fine.java");
    }


    @Test
    void theAllowListCoversOnlyItsFileAndTokenAndRedsWhenStale()
    {
        Map<String, String> planted = new LinkedHashMap<>();
        planted.put("p/Allowed.java", """
                class Allowed {
                    String dir = ".cumbaDataBrowser";
                    String home = System.getProperty("user.home");
                }
                """);
        planted.put("p/Other.java", """
                class Other { String dir = ".cumbaDataBrowser"; }
                """);
        List<Allowed> allowed = List.of(new Allowed("p/Allowed.java", "cumbaDataBrowser", "kept"),
                new Allowed("p/Other.java", "user.home", "use removed"),
                new Allowed("p/Gone.java", "cumbaDataBrowser", "file removed"));
        assertEquals(List.of("p/Allowed.java:3: user.home", "p/Other.java:1: cumbaDataBrowser",
                "stale allow-list entry: p/Other.java no longer names user.home (use removed)",
                "stale allow-list entry: p/Gone.java no longer names cumbaDataBrowser"
                        + " (file removed)"),
                violations(findings(planted), allowed));
    }


    /**
     * Every regular file under {@code src/main}, by path relative to the module directory, read as
     * ISO-8859-1.
     */
    private static Map<String, String> sources()
    {
        Path module = Path.of(System.getProperty("projectBasedir", "."));
        Path root = module.resolve("src").resolve("main");
        Map<String, String> out = new LinkedHashMap<>();
        if (!Files.isDirectory(root))
        {
            return out;
        }
        try (Stream<Path> files = Files.walk(root))
        {
            for (Path p : files.filter(Files::isRegularFile).sorted().toList())
            {
                out.put(module.relativize(p).toString().replace('\\', '/'),
                        Files.readString(p, StandardCharsets.ISO_8859_1));
            }
        }
        catch (IOException e)
        {
            throw new UncheckedIOException(e);
        }
        return out;
    }


    /**
     * {@code path:line: token} for every finding no entry of {@code aAllowed} covers, then one line
     * per entry of {@code aAllowed} that covers no finding.
     */
    static List<String> violations(List<Finding> aFindings, List<Allowed> aAllowed)
    {
        List<String> out = new ArrayList<>();
        for (Finding f : aFindings)
        {
            if (aAllowed.stream().noneMatch(a -> a.covers(f)))
            {
                out.add(f.toString());
            }
        }
        for (Allowed a : aAllowed)
        {
            if (aFindings.stream().noneMatch(a::covers))
            {
                out.add("stale allow-list entry: " + a.file() + " no longer names " + a.token()
                        + " (" + a.use() + ")");
            }
        }
        return out;
    }


    /** The findings of {@code aSources}, file by file, each file's in order of position. */
    static List<Finding> findings(Map<String, String> aSources)
    {
        List<Finding> out = new ArrayList<>();
        aSources.forEach((path, text) ->
        {
            List<int[]> hits = new ArrayList<>();
            collect(APP_DIRECTORY.matcher(text), 0, hits);
            collect(USER_HOME.matcher(text), 1, hits);
            hits.sort((x, y) -> Integer.compare(x[0], y[0]));
            for (int[] hit : hits)
            {
                int line = 1
                        + (int) text.substring(0, hit[0]).chars().filter(c -> c == '\n').count();
                out.add(new Finding(path, line, hit[1] == 0 ? "cumbaDataBrowser" : "user.home"));
            }
        });
        return out;
    }


    /** Adds {@code {start, kind}} for every match of {@code aMatcher}. */
    private static void collect(Matcher aMatcher, int aKind, List<int[]> aHits)
    {
        while (aMatcher.find())
        {
            aHits.add(new int[]
            {
                    aMatcher.start(), aKind
            });
        }
    }

    /** A token named at a line of a file (path relative to the module directory). */
    record Finding(String file, int line, String token)
    {

        @Override
        public String toString()
        {
            return file + ":" + line + ": " + token;
        }
    }


    /**
     * An allowed use: {@code file} (relative to the module directory) may name {@code token}
     * ({@code cumbaDataBrowser} or {@code user.home}); {@code use} says which member needs it and
     * why.
     */
    record Allowed(String file, String token, String use)
    {

        boolean covers(Finding aFinding)
        {
            return file.equals(aFinding.file()) && token.equals(aFinding.token());
        }
    }
}
