package net.cumba.corej.core.expr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-language-retirements} phase 1, the retired-name roster instrument: no name-keyed
 * {@code static final} collection of the engine — a {@code Set} / {@code List} of names, the keys
 * (and string-collection values) of a {@code Map} — still carries a retired function name of
 * {@link RetiredSpellings}. A retired name left in such a set is a dead entry (harmless) or, worse,
 * a reader that still answers for a spelling the loader refuses; the per-row red-first tests see
 * neither. Walks every compiled class of {@code net.cumba.corej.core} under {@code target/classes}
 * reflectively, with a population floor so a blinded walk (no class loaded, no collection read)
 * cannot go green, and a planted control proving the walk sees a planted name.
 */
class RetiredNameRosterTest
{

    /**
     * Collections whose members are not function names, where a retired name is an English word
     * that means something else: {@code length} is a metadata attribute of a variable (the
     * {@code var_length} accessor's field), never the retired {@code length()} alias.
     */
    private static final Set<String> NOT_FUNCTION_NAMES = Set.of(
            "net.cumba.corej.core.exec.ScalarMetadataFunctions.VARIABLE_METADATA_FIELDS:length");

    /** Floor of classes the walk read (a blinded walk reads none). */
    private static final int CLASS_FLOOR = 500;

    /** Floor of string members the walk read (measured 1 571 at the go). */
    private static final int MEMBER_FLOOR = 1_200;

    /** The planted control: a name-keyed set holding a retired name. */
    static final class Planted
    {

        static final Set<String> NAMES = Set.of("upper", "upcase");

        private Planted()
        {
        }
    }

    @Test
    void noNameKeyedCollectionOfTheEngineCarriesARetiredName() throws IOException
    {
        Path base = Path.of(System.getProperty("projectBasedir", "."));
        Path classes = base.resolve("target").resolve("classes");
        Path sources = base.resolve("src").resolve("main").resolve("java");
        List<String> names;
        try (Stream<Path> walk = Files.walk(classes.resolve("net/cumba/corej/core")))
        {
            names = walk.map(p -> classes.relativize(p).toString().replace(File.separatorChar, '/'))
                    .filter(n -> n.endsWith(".class") && !n.contains("module-info"))
                    .map(n -> n.substring(0, n.length() - ".class".length()).replace('/', '.'))
                    .sorted().toList();
        }
        Walk walk = new Walk();
        for (String name : names)
        {
            if (name.equals(RetiredSpellings.class.getName()) || !hasSource(sources, name))
            {
                continue; // the register itself; a stale class of a deleted source (no clean)
            }
            walk.scan(name);
        }
        assertTrue(walk.classes >= CLASS_FLOOR, "classes read: " + walk.classes);
        assertTrue(walk.members >= MEMBER_FLOOR, "string members read: " + walk.members);
        assertEquals(List.of(), walk.hits,
                "a name-keyed collection still carries a retired name (shed it, or list the"
                        + " collection in NOT_FUNCTION_NAMES with its reason)");
    }


    private static boolean hasSource(Path sources, String className)
    {
        int nested = className.indexOf('$');
        String outer = nested < 0 ? className : className.substring(0, nested);
        return Files.isRegularFile(sources.resolve(outer.replace('.', '/') + ".java"));
    }


    @Test
    void theWalkSeesAPlantedRetiredName()
    {
        Walk walk = new Walk();
        walk.scan(Planted.class.getName());
        assertEquals(List.of(Planted.class.getName() + ".NAMES:upcase"), walk.hits);
    }

    /** One reflective walk over the static final collections of a list of classes. */
    private static final class Walk
    {

        private final Set<String> retired = new TreeSet<>(RetiredSpellings.functions().keySet());

        private final List<String> hits = new ArrayList<>();

        private int classes;

        private int members;

        void scan(String className)
        {
            Class<?> type;
            try
            {
                type = Class.forName(className, true, RetiredNameRosterTest.class.getClassLoader());
            }
            catch (ReflectiveOperationException | LinkageError e)
            {
                return;
            }
            classes++;
            for (Field field : type.getDeclaredFields())
            {
                int mods = field.getModifiers();
                if (!Modifier.isStatic(mods) || !Modifier.isFinal(mods))
                {
                    continue;
                }
                Object value;
                try
                {
                    field.setAccessible(true);
                    value = field.get(null);
                }
                catch (ReflectiveOperationException | RuntimeException e)
                {
                    continue;
                }
                String where = className + "." + field.getName();
                if (value instanceof Collection<?> collection)
                {
                    collection.forEach(member -> check(where, member));
                }
                else if (value instanceof Map<?, ?> map)
                {
                    map.forEach((key, mapped) ->
                    {
                        check(where, key);
                        if (mapped instanceof Collection<?> c)
                        {
                            c.forEach(member -> check(where, member));
                        }
                    });
                }
            }
        }


        private void check(String where, Object member)
        {
            if (!(member instanceof String name))
            {
                return;
            }
            members++;
            if (retired.contains(name) && !NOT_FUNCTION_NAMES.contains(where + ":" + name))
            {
                hits.add(where + ":" + name);
            }
        }
    }

    /**
     * Retired names that are also ordinary words of the engine's vocabulary, spelled as literals
     * where they mean the word: {@code "length"} is the metadata attribute of a variable
     * ({@code var_length}, the Library / Define {@code length} field, a report column), and
     * {@code "present"} a presence disposition ({@code VariableRequirement}, {@code ScopeMatcher})
     * — never the retired {@code length()} / {@code present()} aliases, whose refusal the register
     * carries.
     */
    private static final Set<String> NOT_FUNCTION_WORDS = Set.of("length", "present");

    /**
     * Floor of main source files the literal sweep read, over every module (a blinded sweep reads
     * none).
     */
    private static final int SOURCE_FLOOR = 300;

    /**
     * Review RB6 L6: the reflective walk above sees only {@code net.cumba.corej.core}'s static
     * collections — a retired name compared in an {@code equals} or a {@code switch} arm, or held
     * by another module ({@code RuleInsight.NAME_LITERAL_CALLS} in authoring,
     * {@code ScenarioCapture} in ruletest), is invisible to it. This sweep reads the main sources
     * of EVERY module of the reactor for a retired name spelled as a whole string literal; the
     * register itself ({@code RetiredSpellings}) is the one file that may spell them. A floor on
     * the files read keeps a blinded sweep from going green, and the planted control proves it sees
     * a planted literal.
     */
    @Test
    void noMainSourceOfAnyModuleSpellsARetiredNameAsALiteral() throws IOException
    {
        Path root = Path.of(System.getProperty("projectBasedir", ".")).resolve("../..").normalize();
        List<Path> files = new ArrayList<>();
        try (Stream<Path> modules = Files.list(root.resolve("lib")))
        {
            for (Path module : modules.sorted().toList())
            {
                Path main = module.resolve("src/main/java");
                if (Files.isDirectory(main))
                {
                    try (Stream<Path> walk = Files.walk(main))
                    {
                        walk.filter(f -> f.toString().endsWith(".java")).forEach(files::add);
                    }
                }
            }
        }
        assertTrue(files.size() >= SOURCE_FLOOR, "the sweep read " + files.size() + " files");
        Set<String> hits = new TreeSet<>();
        for (Path f : files)
        {
            if (f.getFileName().toString().equals("RetiredSpellings.java"))
            {
                continue;
            }
            hits.addAll(retiredLiterals(Files.readString(f), f.getFileName().toString()));
        }
        hits.removeIf(hit -> NOT_FUNCTION_WORDS
                .contains(hit.substring(hit.indexOf('"') + 1, hit.length() - 1)));
        assertEquals(Set.of(), hits, "a retired name spelled as a literal outside the register");
        assertEquals(Set.of("Planted.java: \"upcase\""),
                retiredLiterals("String s = \"upcase\"; String t = \"upper\";", "Planted.java"),
                "the planted control: the sweep sees a planted retired literal");
    }


    /** The whole-string literals of {@code source} that are a retired function name. */
    private static Set<String> retiredLiterals(String source, String file)
    {
        Set<String> out = new TreeSet<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"([a-z_]+)\"")
                .matcher(source);
        while (m.find())
        {
            if (RetiredSpellings.functions().containsKey(m.group(1)))
            {
                out.add(file + ": \"" + m.group(1) + "\"");
            }
        }
        return out;
    }
}
