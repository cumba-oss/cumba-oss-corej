package net.cumba.corej.authoring;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import net.cumba.corej.authoring.AuthoredRuleAssembler.StandardVersion;
import net.cumba.corej.core.RulePackageManifest;
import net.cumba.corej.core.model.StandardRef;
import org.jspecify.annotations.Nullable;

/**
 * The per-<b>package</b> half of the corpus packaging, over an in-memory rule map: which packages
 * the authored rules form ({@link #discoverPackages}) and the canonical node of one
 * ({@link #assemblePackage}). The per-rule half is {@link AuthoredRuleAssembler}; the converted,
 * trimmed files and their manifest are {@link PackageExporter}. One implementation for the corpus
 * generator (which fills the map from its {@code rules-src} tree) and the rule editor (from a
 * branch with its uncommitted changes), so the editor's export and the corpus gate cannot disagree.
 *
 * <p>
 * <b>A package is not a folder.</b> Each package is one {@code (family, standard, version)}
 * {@link Triple}: the rule's family ({@link RuleFamily#of} of its {@code Core.Id}) crossed with
 * each {@code (Name, Version)} its {@code Standards} block names
 * ({@link AuthoredRuleAssembler#standardsOf}; a TIG binding names its leg's {@code TIG-<LEG>}),
 * stored as {@code rules-<family>-<standard>-<version>.json} ({@link #packageFileName}). One rule
 * is a member of every package it names, and it is assembled <b>per package</b>: a
 * {@code Standards} entry's own {@code Scope} is the rule's {@code Scope} in that package only, so
 * the same rule can differ between the packages of two versions.
 * </p>
 *
 * <p>
 * The rule map is filtered once, on the way in: a rule declaring
 * {@code Executability: "Not Executable"} is <b>parked</b> — dropped before discovery, so it
 * derives no package and reaches none ({@link #parkedRules}) — and a {@code Standards} entry that
 * names no package (a {@code Name} without a {@code Version}, the reverse, a TIG binding without
 * its leg) is <b>refused</b>, because {@link AuthoredRuleAssembler#standardsOf} drops it silently
 * and the rule would silently leave a package ({@link #requireCompleteStandards}). {@link #of}
 * throws on a refusal, as the corpus build does; {@link #tolerant} keeps the refusals for a report
 * ({@link #refusedStandards}).
 * </p>
 *
 * <p>
 * Its own state (the maps, the member index, the refusals) is fixed once built, so it is safe to
 * share between threads — <b>on a contract</b>: it holds the caller's check and docs nodes by
 * reference, never copies of them, and the caller must not mutate them (nor any node
 * {@link #checks} hands back) after construction. Copying the whole rule map up front would cost
 * about as much heap again as the map and a pass over every node (measured on the corpus: 6 354
 * check files, ~52 MB and ~67 ms), for nothing the build needs. The assembly itself never mutates
 * an input: it deep-copies what it emits. The member index makes assembling every package one pass
 * over the map, not one per package.
 * </p>
 */
public final class PackageAssembler
{

    /** A package identity: {@code (family, standard Name, version)}. */
    public record Triple(String family, String standard, String version)
    {

        /**
         * The package's file name ({@link PackageAssembler#packageFileName}).
         *
         * @return e.g. {@code rules-cdisc-sdtmig-3-4.json}
         */
        public String fileName()
        {
            return packageFileName(family, standard, version);
        }
    }


    /**
     * One {@code Standards} entry the packaging refuses: it names no package, so the rule would
     * silently leave the package the author meant.
     *
     * @param ruleId
     *            the rule's {@code Core.Id}
     * @param entry
     *            the entry as the refusal names it ({@code Standards[0].Standards[1] has Name …})
     */
    public record RefusedStandard(String ruleId, String entry)
    {

        /**
         * The refusal as the corpus build names it.
         *
         * @return {@code <ruleId>: <entry>}
         */
        public String message()
        {
            return ruleId + ": " + entry;
        }
    }

    /** The prefix of the corpus build's refusal of {@link #refusedStandards}. */
    public static final String REFUSED_STANDARDS = "a Standards entry needs both Name and Version,"
            + " and a TIG entry its leg in Substandard — it names no package otherwise and the"
            + " rule would silently leave it: ";

    private final Map<String, JsonNode> checks;

    private final Map<String, JsonNode> docs;

    private final PackageStandardsMap standards;

    private final SortedMap<String, List<Triple>> parked;

    private final List<RefusedStandard> refused;

    /** Every package → its members' ids, sorted; in discovery encounter order. */
    private final Map<Triple, SortedSet<String>> members;

    private PackageAssembler(Map<String, JsonNode> aChecks, Map<String, JsonNode> aDocs,
            PackageStandardsMap aStandards, boolean aStrict)
    {
        Map<String, JsonNode> kept = new LinkedHashMap<>();
        SortedMap<String, List<Triple>> parkedRules = new TreeMap<>();
        for (Map.Entry<String, JsonNode> entry : aChecks.entrySet())
        {
            if (AuthoredRuleAssembler.isParked(entry.getValue()))
            {
                parkedRules.put(entry.getKey(), triplesOf(entry.getKey(), entry.getValue()));
            }
            else
            {
                kept.put(entry.getKey(), entry.getValue());
            }
        }
        List<RefusedStandard> refusals = refusedStandards(kept);
        if (aStrict && !refusals.isEmpty())
        {
            throw refusal(refusals);
        }
        checks = Collections.unmodifiableMap(kept);
        docs = Collections.unmodifiableMap(new HashMap<>(aDocs));
        standards = aStandards;
        parked = Collections.unmodifiableSortedMap(parkedRules);
        refused = List.copyOf(refusals);
        Map<Triple, SortedSet<String>> index = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> entry : kept.entrySet())
        {
            for (Triple t : triplesOf(entry.getKey(), entry.getValue()))
            {
                index.computeIfAbsent(t, _ -> new TreeSet<>()).add(entry.getKey());
            }
        }
        members = index;
    }


    /**
     * The assembler of a rule map, as the corpus build packages it: parked rules dropped, a
     * {@code Standards} entry naming no package refused.
     *
     * @param aChecks
     *            {@code Core.Id} → check node ({@link #checkKey}); every {@code rules-src/checks}
     *            file of the tree. The map is copied; its nodes are held, not copied, and must not
     *            be mutated afterwards
     * @param aDocs
     *            {@code Core.Id} → docs sidecar node ({@link #docKey}); a rule without one has no
     *            entry. Held as {@code aChecks}'s nodes are
     * @param aStandards
     *            the packaging-time standards map ({@code package-standards.json}): what each
     *            package declares
     * @return the assembler
     * @throws IllegalStateException
     *             when a non-parked check holds a {@code Standards} entry that names no package
     *             ({@link #requireCompleteStandards}'s message)
     */
    public static PackageAssembler of(Map<String, JsonNode> aChecks, Map<String, JsonNode> aDocs,
            PackageStandardsMap aStandards)
    {
        return new PackageAssembler(aChecks, aDocs, aStandards, true);
    }


    /**
     * {@link #of} that keeps a refused {@code Standards} entry for a report instead of throwing
     * ({@link #refusedStandards}): the rule stays a member of the packages its complete entries
     * name. For a caller that lists every problem at once (the rule editor's export).
     *
     * @param aChecks
     *            {@code Core.Id} → check node; held as {@link #of} holds them, never mutated after
     * @param aDocs
     *            {@code Core.Id} → docs sidecar node; likewise
     * @param aStandards
     *            the packaging-time standards map
     * @return the assembler
     */
    public static PackageAssembler tolerant(Map<String, JsonNode> aChecks,
            Map<String, JsonNode> aDocs, PackageStandardsMap aStandards)
    {
        return new PackageAssembler(aChecks, aDocs, aStandards, false);
    }


    /**
     * The key a check is filed under in the rule map: its {@code Core.Id} text.
     *
     * @param aCheck
     *            a parsed check file
     * @return the rule id
     * @throws IllegalArgumentException
     *             when the check names no {@code Core.Id}
     */
    public static String checkKey(JsonNode aCheck)
    {
        JsonNode id = aCheck.path("Core").path("Id");
        if (id.isMissingNode() || id.isNull())
        {
            throw new IllegalArgumentException("a check without Core.Id: " + aCheck.path("Core"));
        }
        return id.asText();
    }


    /**
     * The key a docs sidecar is filed under in the rule map: its {@code Core} text (the sidecar
     * names its rule's id there).
     *
     * @param aDoc
     *            a parsed docs sidecar
     * @return the rule id
     * @throws IllegalArgumentException
     *             when the sidecar names no {@code Core}
     */
    public static String docKey(JsonNode aDoc)
    {
        JsonNode id = aDoc.path("Core");
        if (id.isMissingNode() || id.isNull())
        {
            throw new IllegalArgumentException("a docs sidecar without Core");
        }
        return id.asText();
    }


    /**
     * Catalog G-4 (ruling R2): {@code aChecks} unchanged, or a refusal naming every
     * {@code Standards} entry that names no package — a {@code Name} without a {@code Version}, the
     * reverse, or a TIG binding whose {@code Substandard} names no TIG leg.
     * {@link AuthoredRuleAssembler#standardsOf} drops such an entry silently (it must stay total
     * for the rule editor's drafts), so the packaging refuses it here — the second guard behind the
     * corpus schema.
     *
     * @param aChecks
     *            {@code Core.Id} → check node
     * @return {@code aChecks}, unchanged
     * @throws IllegalStateException
     *             when any check holds such an entry, naming the rule and the entry, in id order
     */
    public static Map<String, JsonNode> requireCompleteStandards(Map<String, JsonNode> aChecks)
    {
        List<RefusedStandard> refusals = refusedStandards(aChecks);
        if (!refusals.isEmpty())
        {
            throw refusal(refusals);
        }
        return aChecks;
    }


    private static IllegalStateException refusal(List<RefusedStandard> aRefusals)
    {
        List<String> problems = new ArrayList<>();
        aRefusals.forEach(r -> problems.add(r.message()));
        return new IllegalStateException(REFUSED_STANDARDS + String.join("; ", problems));
    }


    private static List<RefusedStandard> refusedStandards(Map<String, JsonNode> aChecks)
    {
        List<RefusedStandard> out = new ArrayList<>();
        for (Map.Entry<String, JsonNode> entry : new TreeMap<>(aChecks).entrySet())
        {
            for (AuthoredRuleAssembler.IncompleteStandard bad : AuthoredRuleAssembler
                    .incompleteStandards(entry.getValue()))
            {
                // PLAN-engine-tig-standard-runs TX-D7 / TX-G6: a complete TIG entry is incomplete
                // only for its leg — the Substandard decides its package (TIG-<LEG>)
                boolean leglessTig = TigLegPackages.isTig(bad.name()) && bad.version() != null;
                out.add(new RefusedStandard(entry.getKey(),
                        "Standards[" + bad.authority() + "].Standards[" + bad.entry()
                                + "] has Name " + quoted(bad.name()) + " and Version "
                                + quoted(bad.version())
                                + (leglessTig
                                        ? " but no TIG leg in its Substandard (SDTM, SEND, CDASH or"
                                                + " ADaM)"
                                        : "")));
            }
        }
        return out;
    }


    private static String quoted(@Nullable String aValue)
    {
        return aValue == null ? "(none)" : "\"" + aValue + "\"";
    }


    /** The packages a check names: its family crossed with each complete {@code Standards} pair. */
    private static List<Triple> triplesOf(String anId, JsonNode aCheck)
    {
        String family = RuleFamily.of(anId);
        Set<Triple> out = new LinkedHashSet<>();
        for (StandardVersion sv : AuthoredRuleAssembler.standardsOf(aCheck))
        {
            out.add(new Triple(family, sv.name(), sv.version()));
        }
        return List.copyOf(out);
    }


    /**
     * Every distinct {@code (family, standard, version)} the rules name, sorted by the package file
     * name for a deterministic emission order (a tie keeps the rules' encounter order).
     *
     * @return the discovered packages
     */
    public List<Triple> discoverPackages()
    {
        List<Triple> out = new ArrayList<>(members.keySet());
        out.sort(Comparator.comparing(Triple::fileName));
        return List.copyOf(out);
    }


    /**
     * Assembles one package: every rule of {@code aFamily} whose {@code Standards} names
     * {@code (aName, aVersion)}, keyed by {@code Core.Id}, sorted — each as the package carries it
     * ({@link AuthoredRuleAssembler#rebuildRule(JsonNode, JsonNode, String, String)}: a
     * {@code Standards} entry's own {@code Scope} replaces the rule's {@code Scope} in the package
     * that entry names, nowhere else). The package's declared standards
     * ({@link #declaredStandards}) come first when it declares any, then the rules: a package's
     * header reads before its body.
     *
     * @param aFamily
     *            the rule family (e.g. {@code CDISC}); gates membership
     * @param aName
     *            the standard name (e.g. {@code SDTMIG}, a TIG leg's {@code TIG-SDTM})
     * @param aVersion
     *            the standard version (e.g. {@code 3.3})
     * @return the canonical package {@code {"standards": […], "rules": {<Core.Id>: <rule>}}}; no
     *         rule for a package nothing names
     * @throws IllegalStateException
     *             when a member's {@code Standards} block cannot be joined (two entries naming the
     *             package with different scopes included) or its {@code Sensitivity} is absent and
     *             cannot be derived
     */
    public ObjectNode assemblePackage(String aFamily, String aName, String aVersion)
    {
        return assemblePackage(aFamily, aName, aVersion, null);
    }


    /**
     * {@link #assemblePackage(String, String, String)}; with {@code aRefused}, a member the
     * per-rule assembly refuses ({@link IllegalStateException} or {@link IllegalArgumentException})
     * is handed to it with the refusal and left out of the package instead of failing the whole
     * package.
     */
    ObjectNode assemblePackage(String aFamily, String aName, String aVersion,
            @Nullable BiConsumer<String, RuntimeException> aRefused)
    {
        ObjectNode rules = JsonNodeFactory.instance.objectNode();
        SortedSet<String> ids = members.get(new Triple(aFamily, aName, aVersion));
        if (ids != null)
        {
            for (String id : ids)
            {
                JsonNode check = checks.get(id);
                if (check == null)
                {
                    continue;
                }
                if (aRefused == null)
                {
                    // the corpus build: a refusal fails the package, as it is
                    rules.set(id, AuthoredRuleAssembler.rebuildRule(check, docs.get(id), aName,
                            aVersion));
                    continue;
                }
                try
                {
                    rules.set(id, AuthoredRuleAssembler.rebuildRule(check, docs.get(id), aName,
                            aVersion));
                }
                catch (IllegalStateException | IllegalArgumentException e)
                {
                    aRefused.accept(id, e);
                }
            }
        }
        ObjectNode pkg = JsonNodeFactory.instance.objectNode();
        // the declaration first, then the rules: Jackson serialises in insertion order
        List<StandardRef> declared = declaredStandards(aName, aVersion);
        if (!declared.isEmpty())
        {
            pkg.set("standards", AuthoredRuleAssembler.standardsJson(declared));
        }
        pkg.set("rules", rules);
        return pkg;
    }


    /**
     * The library standards a package at {@code (aName, aVersion)} declares
     * ({@link PackageStandardsMap#forPackage}).
     *
     * @param aName
     *            the standard display name
     * @param aVersion
     *            the package version
     * @return the declared standards, empty when the standard is unmapped
     */
    public List<StandardRef> declaredStandards(String aName, String aVersion)
    {
        return standards.forPackage(aName, aVersion);
    }


    /**
     * The canonical package serialisation: indented JSON, {@code \n} line ends, one trailing
     * newline ({@link AuthoredRuleAssembler#serialize}).
     *
     * @param aPackage
     *            a package node ({@link #assemblePackage})
     * @return the text
     * @throws JsonProcessingException
     *             on a serialisation failure
     */
    public static String serialize(ObjectNode aPackage) throws JsonProcessingException
    {
        return AuthoredRuleAssembler.serialize(aPackage);
    }


    /**
     * {@code (CDISC, SDTMIG, 3.4) -> rules-cdisc-sdtmig-3-4.json},
     * {@code (CDISC, SENDIG-DART, 1.2) -> rules-cdisc-sendig-dart-1-2.json}. Each axis is encoded
     * by {@link RulePackageManifest#enc} (lower-cased, dots and spaces to dashes) — the encoding
     * the manifest's version matching uses, so the two never drift.
     *
     * @param aFamily
     *            the rule family
     * @param aName
     *            the standard name
     * @param aVersion
     *            the standard version
     * @return the package file name
     */
    public static String packageFileName(String aFamily, String aName, String aVersion)
    {
        return "rules-" + RulePackageManifest.enc(aFamily) + "-" + RulePackageManifest.enc(aName)
                + "-" + RulePackageManifest.enc(aVersion) + ".json";
    }


    /**
     * The checks the packages are assembled from: the rule map minus every parked rule.
     *
     * @return {@code Core.Id} → check node, unmodifiable; the nodes are the caller's own (a view,
     *         not a copy), to be read and never mutated
     */
    public Map<String, JsonNode> checks()
    {
        return checks;
    }


    /**
     * The rules parked by {@code Executability: "Not Executable"}, left out of every package, each
     * with the packages it names (and would otherwise have joined).
     *
     * @return {@code Core.Id} → its packages, in id order; unmodifiable
     */
    public SortedMap<String, List<Triple>> parkedRules()
    {
        return parked;
    }


    /**
     * The {@code Standards} entries that name no package, in id order: empty for an assembler made
     * by {@link #of} (which refuses them), the refusals {@link #of} would have thrown for one made
     * by {@link #tolerant}.
     *
     * @return the refused entries
     */
    public List<RefusedStandard> refusedStandards()
    {
        return refused;
    }
}
