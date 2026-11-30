package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.cumba.corej.core.expr.eval.CollectedDateTokens;
import net.cumba.corej.core.metadata.VlmResolver;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.dictionary.house.RuntimeDictionaryProvider;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * The guard behind {@link RunFacts}: a fresh {@link EvaluationContext} carries every fact the run
 * holds, so the next provider added to the context cannot be dropped by a {@code filter=}, a
 * grouped aggregate, the group-key prepass or a {@code Match_Datasets} Filter — the defect class
 * that lost the CDISC Library (E9c plant B), the define ({@code PLAN-corej-engine-cdash-scenarios}
 * pack review L4) and the external dictionaries (that plan's ride-along,
 * {@link DictionaryInFreshContextsTest}).
 *
 * <ul>
 * <li>Every declared field of {@link EvaluationContext} is classified here: a run fact (copied by
 * {@link RunFacts}) or not, with the reason. A new field reds the roster until someone
 * decides.</li>
 * <li>A field typed as a provider or resolver must be a run fact — the defect class itself.</li>
 * <li>{@link RunFacts}'s components are exactly the run facts, and {@link RunFacts#from} copies
 * each, proved on a context where every run fact differs from the bare default.</li>
 * <li>No engine source builds a context with a bare {@code EvaluationContext.builder()} outside
 * {@link RunFacts} and the classified sites, so a new fresh builder cannot bypass the list.</li>
 * </ul>
 */
class RunFactsRosterTest
{

    /** The run facts: the context's field and the {@link RunFacts} component carrying it. */
    private static final Map<String, String> RUN_FACTS = Map.of("libraryProvider", "library",
            "defineProvider", "define", "vlmResolver", "vlm", "definePresence", "definePresence",
            "dictionaryProvider", "dictionary", "collectedDateTokens", "collectedDateTokens",
            "sharedIndexCache", "sharedIndexCache");

    /** The fields a fresh context does not take from the run, with the reason. */
    private static final Map<String, String> NOT_RUN_FACTS = Map.ofEntries(
            Map.entry("table", "the fresh context's own table"),
            Map.entry("maxErrorsPerRule", "the findings cap; a fresh context reports no finding"),
            Map.entry("findingKeyMode", "the record-key mode of findings; none reported here"),
            Map.entry("variables",
                    "the execution's bindings; a fresh context gets them pre-resolved"
                            + " (GroupedAggregate.broadcastBindings) or none"),
            Map.entry("datasetResolver", "set by each site: the run's resolver, passed explicitly"),
            Map.entry("ruleId", "set by each site, for diagnostics"),
            Map.entry("suppMerge", "per site: the declared SUPP merge serves the primary only"),
            Map.entry("domainPrefix",
                    "the evaluated dataset's wildcard; specialisation resolved it"),
            Map.entry("variableWildcardPrefix", "as domainPrefix"),
            Map.entry("domainName", "per site: the fresh table's own name"),
            Map.entry("className",
                    "the evaluated dataset's observation class (EG-CG-W5S-1): a filter= over that"
                            + " dataset sets it per site (targetContext); another table's is not"
                            + " computed"),
            Map.entry("exprCache", "keyed on the evaluated dataset's rule executions"),
            Map.entry("operandForms", "the rule's finding projection"),
            Map.entry("wildcardColumns", "a per-context cache; a fresh context gets its own"),
            Map.entry("aggregateMemo", "per execution, never shared"),
            Map.entry("bindingHoist", "armed per binding loop of the rule's context"),
            Map.entry("evaluationDomain", "the rule's output projection"),
            Map.entry("scopeDomainsInclude",
                    "the rule's Scope.Domains.Include, read by codetable=ds_domain(): copied per"
                            + " site into the grouped readers' filter= / target contexts"
                            + " (GroupedAggregate.targetContext / tableContext); a Match_Datasets"
                            + " Filter refuses the spelling at load"),
            Map.entry("checkExprOverride", "the rule's own Check rewrite"),
            Map.entry("severityThreshold", "read by the runner's level loop, not by an expression"),
            Map.entry("levelPlan", "the rung of the rule's own Check"),
            Map.entry("mergedView", "the execution's view; targetContext passes it per site"),
            Map.entry("functionPartners",
                    "the execution's function partners; a fresh context evaluates another table,"
                            + " whose calls name no partner of the evaluated record (FP-G6)"),
            Map.entry("absentColumnFolds", "the execution's fold-note log channel"),
            Map.entry("emptyColumnCollapses", "the execution's fold-note log channel"),
            Map.entry("numericExpectedColumns", "per site: the sub-expression's own expectations"),
            Map.entry("numericExpectedDynamicSites", "as numericExpectedColumns"));

    /**
     * The engine sources allowed a bare {@code EvaluationContext.builder()}, with the count: the
     * carrier itself, and the fold census, which runs before any run exists and enumerates every
     * dataset-constant leaf (a provider gate among them) over both truth values.
     */
    private static final Map<String, Integer> BARE_BUILDERS = Map.of("exec/RunFacts.java", 1,
            "expr/eval/FoldCapability.java", 1);

    private static final Pattern BARE_BUILDER = Pattern
            .compile("\\bEvaluationContext\\s*\\.\\s*builder\\s*\\(");

    private static List<Field> contextFields()
    {
        List<Field> out = new ArrayList<>();
        for (Field f : EvaluationContext.class.getDeclaredFields())
        {
            if (!Modifier.isStatic(f.getModifiers()) && !f.isSynthetic())
            {
                out.add(f);
            }
        }
        return out;
    }


    @Test
    void everyContextFieldIsClassified()
    {
        Set<String> fields = new TreeSet<>();
        contextFields().forEach(f -> fields.add(f.getName()));
        Set<String> classified = new TreeSet<>(RUN_FACTS.keySet());
        classified.addAll(NOT_RUN_FACTS.keySet());
        assertTrue(java.util.Collections.disjoint(RUN_FACTS.keySet(), NOT_RUN_FACTS.keySet()),
                "a field is classified twice");
        assertEquals(classified, fields,
                "every EvaluationContext field is a run fact (RunFacts copies it into every fresh"
                        + " context) or is not, with a reason — classify the new one");
    }


    @Test
    void everyProviderFieldIsARunFact()
    {
        Set<String> providers = new TreeSet<>();
        for (Field f : contextFields())
        {
            String type = f.getType().getSimpleName();
            boolean provider = type.endsWith("Provider")
                    || (type.endsWith("Resolver") && f.getType() != DatasetResolver.class);
            if (provider && !RUN_FACTS.containsKey(f.getName()))
            {
                providers.add(f.getName() + " : " + type);
            }
        }
        assertEquals(Set.of(), providers,
                "a provider the run holds must reach every fresh context: add it to RunFacts");
    }


    @Test
    void theCarrierHoldsExactlyTheRunFacts()
    {
        Set<String> components = new TreeSet<>();
        for (RecordComponent c : RunFacts.class.getRecordComponents())
        {
            components.add(c.getName());
        }
        assertEquals(new TreeSet<>(RUN_FACTS.values()), components);
    }


    @Test
    void aFreshContextCopiesEveryRunFact() throws ReflectiveOperationException
    {
        IDataTable table = MockTable.of().name("AE").col("USUBJID", "001").build();
        EvaluationContext source = EvaluationContext.builder().table(table)
                .libraryProvider(new StubMetadataProvider())
                .defineProvider(new StubMetadataProvider()).vlmResolver(vlmResolver())
                .definePresence(DefinePresence.PARSED)
                .dictionaryProvider(new RuntimeDictionaryProvider(Map.of()))
                .collectedDateTokens(CollectedDateTokens.DEFAULT.with("day", Set.of("XX")))
                .sharedIndexCache(new JoinCache.SharedIndexCache()).build();
        EvaluationContext bare = EvaluationContext.builder().table(table).build();
        EvaluationContext fresh = RunFacts.from(source).table(table).build();
        Map<String, String> unset = new TreeMap<>();
        Map<String, String> dropped = new TreeMap<>();
        for (String field : RUN_FACTS.keySet())
        {
            Object value = getter(field).invoke(source);
            if (value == null || value.equals(getter(field).invoke(bare)))
            {
                // the source must hold a value of its own, or a dropped copy would pass unseen
                unset.put(field, String.valueOf(value));
            }
            if (getter(field).invoke(fresh) != value)
            {
                dropped.put(field, String.valueOf(getter(field).invoke(fresh)));
            }
        }
        assertEquals(Map.of(), unset, "give the source context a non-default value");
        assertEquals(Map.of(), dropped, "RunFacts.from drops these run facts");
        assertNotSame(source.getAggregateMemo(), fresh.getAggregateMemo(),
                "a fresh context is not a toBuilder copy");
    }


    @Test
    void noEngineSourceBuildsABareContext() throws IOException
    {
        Path main = engineMain();
        Map<String, Integer> found = new TreeMap<>();
        try (Stream<Path> files = Files.walk(main))
        {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).sorted().toList())
            {
                String code = stripCommentsAndLiterals(
                        Files.readString(file, StandardCharsets.UTF_8));
                Matcher m = BARE_BUILDER.matcher(code);
                int count = 0;
                while (m.find())
                {
                    count++;
                }
                if (count > 0)
                {
                    found.put(main.relativize(file).toString().replace('\\', '/'), count);
                }
            }
        }
        assertEquals(new TreeMap<>(BARE_BUILDERS), found,
                "a fresh context starts from RunFacts.from(ctx) (or a RunFacts), never a bare"
                        + " EvaluationContext.builder(): a bare one drops the run's providers");
    }


    /** The engine's main sources, found from surefire's working directory (either twin). */
    private static Path engineMain()
    {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null)
        {
            for (String module : List.of("", "lib/cumba-corej-core", "lib/cumba-oss-corej-core"))
            {
                Path candidate = dir.resolve(module).resolve("src/main/java/net/cumba/corej/core");
                if (Files.isDirectory(candidate.resolve("exec")))
                {
                    return candidate;
                }
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException(
                "engine sources not found from " + Path.of("").toAbsolutePath());
    }


    private static Method getter(String aField) throws NoSuchMethodException
    {
        return EvaluationContext.class
                .getMethod("get" + Character.toUpperCase(aField.charAt(0)) + aField.substring(1));
    }


    /** A real, empty value-level resolver: the class offers no public constructor. */
    private static VlmResolver vlmResolver() throws ReflectiveOperationException
    {
        Constructor<VlmResolver> c = VlmResolver.class.getDeclaredConstructor(Map.class,
                List.class);
        c.setAccessible(true);
        return c.newInstance(new LinkedHashMap<>(), List.of());
    }


    /** Blanks comments and the inside of string / char literals and text blocks. */
    static String stripCommentsAndLiterals(String aSource)
    {
        char[] out = aSource.toCharArray();
        int n = out.length;
        int i = 0;
        while (i < n)
        {
            char c = out[i];
            if (c == '/' && i + 1 < n && out[i + 1] == '/')
            {
                while (i < n && out[i] != '\n')
                {
                    out[i++] = ' ';
                }
            }
            else if (c == '/' && i + 1 < n && out[i + 1] == '*')
            {
                while (i < n && !(out[i] == '*' && i + 1 < n && out[i + 1] == '/'))
                {
                    out[i] = out[i] == '\n' ? '\n' : ' ';
                    i++;
                }
                Arrays.fill(out, i, Math.min(i + 2, n), ' ');
                i += 2;
            }
            else if (c == '"' && i + 2 < n && out[i + 1] == '"' && out[i + 2] == '"')
            {
                i += 3;
                while (i < n
                        && !(out[i] == '"' && i + 2 < n && out[i + 1] == '"' && out[i + 2] == '"'))
                {
                    out[i] = out[i] == '\n' ? '\n' : ' ';
                    i++;
                }
                i += 3;
            }
            else if (c == '"' || c == '\'')
            {
                i++;
                while (i < n && out[i] != c && out[i] != '\n')
                {
                    if (out[i] == '\\')
                    {
                        out[i++] = ' ';
                    }
                    if (i < n)
                    {
                        out[i++] = ' ';
                    }
                }
                i++;
            }
            else
            {
                i++;
            }
        }
        return new String(out);
    }
}
