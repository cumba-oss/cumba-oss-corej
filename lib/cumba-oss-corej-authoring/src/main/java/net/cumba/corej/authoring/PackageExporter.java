package net.cumba.corej.authoring;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import net.cumba.corej.authoring.PackageAssembler.RefusedStandard;
import net.cumba.corej.authoring.PackageAssembler.Triple;
import net.cumba.corej.authoring.RulePackageConverter.ConversionReport;
import net.cumba.corej.core.RulePackageManifest;
import org.jspecify.annotations.Nullable;

/**
 * The files of a generated package tree, as text: each assembled package converted
 * ({@link RulePackageConverter}), given its rule-id-map rows ({@link RuleIdMapPackaging#addTo}),
 * trimmed to the released shape ({@link ReleaseShapeTrimmer}) and serialised, plus the tree's
 * {@code packages.json} ({@link PackageManifestBuilder#text}: the licence section, the optional
 * corpus component, the shipped id-map rows). It writes nothing: the corpus generator writes the
 * files of a {@link Tree} and prunes what the tree no longer holds; the rule editor zips them, with
 * the corpus's {@code LICENSE} beside.
 *
 * <ul>
 * <li>{@link #tree} — the writer step of the corpus generator over already-assembled packages;</li>
 * <li>{@link #corpus} — the corpus build: every package of a rule map, in two trees from one
 * assembly — all families, and the release tree ({@link RuleFamily#RELEASED} only; a family in
 * neither roster fails the build);</li>
 * <li>{@link #export} — the rule editor's export of selected packages, the release shape by
 * default, every refusal the build would raise collected as a {@link Problem} instead of
 * thrown.</li>
 * </ul>
 *
 * <p>
 * ⚠ <b>Byte identity is the contract.</b> A file's text is what the corpus build writes for the
 * same inputs: the package text is {@link RulePackageConverter#writePackage}'s (its single
 * serialisation authority, no trailing newline), the manifest's {@link PackageManifestBuilder}'s.
 * Write a text as UTF-8, unchanged.
 * </p>
 */
public final class PackageExporter
{

    /** The manifest's file name in a tree. */
    public static final String MANIFEST_FILE = RulePackageManifest.FILE_NAME;

    /** A {@code Standards} entry names no package ({@link PackageAssembler#refusedStandards}). */
    public static final String INCOMPLETE_STANDARDS = "INCOMPLETE_STANDARDS";

    /**
     * The per-rule assembly refuses a member of a package: its {@code Standards} block cannot be
     * joined (two entries naming the package with different scopes), or its {@code Sensitivity} is
     * absent and cannot be derived.
     */
    public static final String RULE_REFUSED = "RULE_REFUSED";

    /** A package's family is in neither {@link RuleFamily#RELEASED} nor {@code UNRELEASED}. */
    public static final String UNKNOWN_FAMILY = "UNKNOWN_FAMILY";

    /** A selected package is one no rule of the map names. */
    public static final String UNKNOWN_PACKAGE = "UNKNOWN_PACKAGE";

    /**
     * Two selected packages map to one file name ({@code 3.4} and {@code 3-4}): the tree could hold
     * only one of them.
     */
    public static final String FILE_NAME_COLLISION = "FILE_NAME_COLLISION";

    /** No package is left to export: an empty selection, or every selected package excluded. */
    public static final String NOTHING_TO_EXPORT = "NOTHING_TO_EXPORT";

    /**
     * One generated tree.
     *
     * @param files
     *            file name → text, in write order: the packages, then {@value #MANIFEST_FILE};
     *            unmodifiable
     * @param manifest
     *            the tree's manifest record (its entries are the tree's packages)
     * @param report
     *            the carry-through tally of the tree's packages
     */
    public record Tree(Map<String, String> files, RulePackageManifest manifest,
            ConversionReport report)
    {

        /**
         * The files kept in order and unmodifiable.
         *
         * @param files
         *            file name → text
         * @param manifest
         *            the manifest record
         * @param report
         *            the tally
         */
        public Tree
        {
            files = Collections.unmodifiableMap(new LinkedHashMap<>(files));
        }


        /**
         * The {@value #MANIFEST_FILE} text.
         *
         * @return the manifest's text, or {@code null} for a tree without packages
         */
        public @Nullable String manifestText()
        {
            return files.get(MANIFEST_FILE);
        }
    }


    /**
     * The corpus build's two trees, written from the same assembled packages.
     *
     * @param full
     *            every family's packages
     * @param release
     *            the released families' packages: the subset of {@code full} that ships, the same
     *            package bytes, its own manifest
     */
    public record Trees(Tree full, Tree release)
    {
    }


    /**
     * One refusal of an export: what the corpus build would have failed on.
     *
     * @param code
     *            {@link #INCOMPLETE_STANDARDS}, {@link #RULE_REFUSED}, {@link #UNKNOWN_FAMILY},
     *            {@link #UNKNOWN_PACKAGE}, {@link #FILE_NAME_COLLISION} or
     *            {@link #NOTHING_TO_EXPORT}
     * @param ruleId
     *            the rule it concerns, or {@code null}
     * @param file
     *            the package file it concerns, or {@code null}
     * @param message
     *            what is wrong, for a person
     */
    public record Problem(String code, @Nullable String ruleId, @Nullable String file,
            String message)
    {
    }


    /**
     * An export: the tree and its report.
     *
     * @param tree
     *            the exported tree; without files when nothing could be exported
     * @param problems
     *            every refusal, in the order met; empty for a valid export
     * @param excluded
     *            the selected packages the release shape leaves out (an unreleased family's), by
     *            file name
     * @param parked
     *            the parked rules ({@code Executability: "Not Executable"}) that name a selected
     *            package, each with the selected packages it names: they are in none
     */
    public record Export(Tree tree, List<Problem> problems, List<String> excluded,
            SortedMap<String, List<Triple>> parked)
    {

        /**
         * The lists copied, unmodifiable.
         *
         * @param tree
         *            the tree
         * @param problems
         *            the refusals
         * @param excluded
         *            the excluded files
         * @param parked
         *            the parked rules
         */
        public Export
        {
            problems = List.copyOf(problems);
            excluded = List.copyOf(excluded);
            parked = Collections.unmodifiableSortedMap(new TreeMap<>(parked));
        }


        /**
         * Whether the export has no problem: its packages are the ones the corpus build would have
         * produced for them. The check covers the <b>selection only</b> — every refusal is scoped
         * to the selected packages and their families — so a valid subset export does not say the
         * corpus build of the same branch succeeds: a refused {@code Standards} entry of an
         * unselected family, or a file-name collision between unselected packages, still fails that
         * build ({@link PackageExporter#corpus}).
         *
         * @return {@code true} without problems
         */
        public boolean valid()
        {
            return problems.isEmpty();
        }
    }

    private PackageExporter()
    {
    }


    /**
     * The tree of already-assembled packages: each converted, given its id-map rows, trimmed and
     * serialised; the manifest written for the rule ids of all of them. A pure function of its
     * inputs.
     *
     * @param aPackages
     *            file name → canonical package text ({@link PackageAssembler#serialize}), in
     *            emission order
     * @param aManifest
     *            the tree's manifest record; every entry's file must be in {@code aPackages}
     * @param aLicense
     *            the corpus's licence
     * @param anIdMap
     *            the rule-id map: its shipped rows go into every package carrying their terminal
     *            survivor, and into the manifest
     * @return the tree: every package of {@code aPackages}, then the manifest
     * @throws IOException
     *             when the manifest is empty or names a package {@code aPackages} lacks (assembly
     *             and conversion disagree), or a package text is no JSON
     */
    public static Tree tree(Map<String, String> aPackages, RulePackageManifest aManifest,
            CorpusLicenseText aLicense, RuleIdMapPackaging anIdMap)
        throws IOException
    {
        // completeness: every package the manifest declares must have been assembled — a subset
        // check, so an unrelated non-package entry never trips it
        if (aManifest.packages().isEmpty())
        {
            throw new IOException("the rule-package manifest is empty; assembly produced no"
                    + " packages, so there is nothing to convert");
        }
        for (RulePackageManifest.Entry e : aManifest.packages())
        {
            if (!aPackages.containsKey(e.file()))
            {
                throw new IOException("manifest-declared package " + e.file()
                        + " was not assembled; assembly and conversion disagree on the corpus");
            }
        }
        TreeBuilder builder = new TreeBuilder(anIdMap);
        for (Map.Entry<String, String> pkg : aPackages.entrySet())
        {
            builder.add(pkg.getKey(), pkg.getValue());
        }
        return builder.finish(aManifest, aLicense);
    }


    /**
     * The corpus build over a rule map: every package the rules name, assembled once, written as
     * the full tree (every family) and the release tree (the {@link RuleFamily#RELEASED} families'
     * packages — the same package bytes, its own manifest).
     *
     * @param anAssembler
     *            the rule map's assembler ({@link PackageAssembler#of})
     * @param aLicense
     *            the corpus's licence
     * @param aCorpus
     *            the corpus build's provenance, or {@code null} for no {@code corpus} key
     * @param anIdMap
     *            the rule-id map
     * @return both trees
     * @throws IllegalStateException
     *             when a package's family is in neither roster (it is never shipped by default),
     *             two packages share a file name (the export's {@link #FILE_NAME_COLLISION}
     *             message: one file would silently hold one of them under a manifest naming it
     *             twice), or the per-rule assembly refuses a rule
     * @throws IOException
     *             when there is no package, or no released one
     */
    public static Trees corpus(PackageAssembler anAssembler, CorpusLicenseText aLicense,
            RulePackageManifest.@Nullable Corpus aCorpus, RuleIdMapPackaging anIdMap)
        throws IOException
    {
        Map<String, String> canonical = new LinkedHashMap<>();
        List<RulePackageManifest.Entry> entries = new ArrayList<>();
        Map<String, Triple> byFile = new HashMap<>();
        for (Triple t : anAssembler.discoverPackages())
        {
            Triple first = byFile.putIfAbsent(t.fileName(), t);
            if (first != null)
            {
                throw new IllegalStateException(collision(first, t));
            }
            ObjectNode pkg = anAssembler.assemblePackage(t.family(), t.standard(), t.version());
            canonical.put(t.fileName(), PackageAssembler.serialize(pkg));
            entries.add(PackageManifestBuilder.entry(t, pkg.path("rules").size(),
                    anAssembler.declaredStandards(t.standard(), t.version())));
        }
        RulePackageManifest manifest = PackageManifestBuilder.manifest(entries, aCorpus);
        // the release scope: the same packages minus the unreleased families — a subset of the
        // emitted list, never a re-assembly, so the two trees carry the same package bytes
        Map<String, String> released = new LinkedHashMap<>();
        List<RulePackageManifest.Entry> releasedEntries = new ArrayList<>();
        for (RulePackageManifest.Entry e : manifest.packages())
        {
            if (RuleFamily.RELEASED.contains(e.family()))
            {
                String text = canonical.get(e.file());
                if (text != null)
                {
                    released.put(e.file(), text);
                }
                releasedEntries.add(e);
            }
            else if (!RuleFamily.UNRELEASED.contains(e.family()))
            {
                throw new IllegalStateException(unknownFamily(e.family(), e.file()));
            }
        }
        Tree full = tree(canonical, manifest, aLicense, anIdMap);
        Tree release = tree(released, PackageManifestBuilder.manifest(releasedEntries, aCorpus),
                aLicense, anIdMap);
        return new Trees(full, release);
    }


    /**
     * The rule editor's export of selected packages: each assembled from the rule map, the tree
     * written as the corpus build writes it, its {@code packages.json} naming exactly the exported
     * packages. Every refusal the build raises is collected as a {@link Problem} instead of thrown:
     * a {@code Standards} entry that names no package (a rule of a selected package's family), a
     * rule the per-rule assembly refuses (left out of its package), a package of an unknown family,
     * a selected package no rule names, two selected packages sharing a file name. The refusals are
     * scoped to the selection, as a subset export intends: the corpus build of the same rule map
     * can still fail on a package that is not selected ({@link Export#valid}).
     *
     * @param anAssembler
     *            the rule map's assembler ({@link PackageAssembler#tolerant} lists every refused
     *            {@code Standards} entry; {@link PackageAssembler#of} has thrown on the first)
     * @param aSelection
     *            the packages to export, in any order; duplicates ignored
     * @param anIncludeUnreleased
     *            {@code false} for the release shape (an unreleased family's package is left out,
     *            listed in {@link Export#excluded}); {@code true} for every selected family
     * @param aLicense
     *            the corpus's licence
     * @param aCorpus
     *            the provenance to record, or {@code null} for no {@code corpus} key (a trial
     *            export of a working tree has no corpus build to record)
     * @param anIdMap
     *            the rule-id map of the same tree
     * @return the export
     * @throws IOException
     *             on a serialisation failure
     */
    public static Export export(PackageAssembler anAssembler, Collection<Triple> aSelection,
            boolean anIncludeUnreleased, CorpusLicenseText aLicense,
            RulePackageManifest.@Nullable Corpus aCorpus, RuleIdMapPackaging anIdMap)
        throws IOException
    {
        List<Problem> problems = new ArrayList<>();
        List<Triple> selected = new ArrayList<>(new LinkedHashSet<>(aSelection));
        selected.sort(Comparator.comparing(Triple::fileName));
        Set<Triple> chosen = new HashSet<>(selected);
        Set<String> families = new HashSet<>();
        selected.forEach(t -> families.add(t.family()));
        for (RefusedStandard r : anAssembler.refusedStandards())
        {
            if (families.contains(RuleFamily.of(r.ruleId())))
            {
                problems.add(new Problem(INCOMPLETE_STANDARDS, r.ruleId(), null,
                        r.message() + ": the entry names no package, so the rule would silently"
                                + " leave it"));
            }
        }
        SortedMap<String, List<Triple>> parked = new TreeMap<>();
        anAssembler.parkedRules().forEach((id, triples) ->
        {
            List<Triple> named = triples.stream().filter(chosen::contains).toList();
            if (!named.isEmpty())
            {
                parked.put(id, named);
            }
        });

        Set<Triple> discovered = new HashSet<>(anAssembler.discoverPackages());
        Map<String, Triple> byFile = new HashMap<>();
        List<String> excluded = new ArrayList<>();
        List<Triple> exported = new ArrayList<>();
        for (Triple t : selected)
        {
            String file = t.fileName();
            if (!discovered.contains(t))
            {
                problems.add(new Problem(UNKNOWN_PACKAGE, null, file, "no rule of family "
                        + t.family() + " names (" + t.standard() + ", " + t.version() + ")"));
                continue;
            }
            boolean isReleased = RuleFamily.RELEASED.contains(t.family());
            if (!isReleased && !RuleFamily.UNRELEASED.contains(t.family()))
            {
                problems.add(
                        new Problem(UNKNOWN_FAMILY, null, file, unknownFamily(t.family(), file)));
            }
            if (!isReleased && !anIncludeUnreleased)
            {
                excluded.add(file);
                continue;
            }
            Triple first = byFile.putIfAbsent(file, t);
            if (first != null)
            {
                problems.add(new Problem(FILE_NAME_COLLISION, null, file, collision(first, t)));
                continue;
            }
            exported.add(t);
        }

        TreeBuilder builder = new TreeBuilder(anIdMap);
        List<RulePackageManifest.Entry> entries = new ArrayList<>();
        for (Triple t : exported)
        {
            String file = t.fileName();
            ObjectNode pkg = anAssembler.assemblePackage(t.family(), t.standard(), t.version(),
                    (id, e) -> problems.add(
                            new Problem(RULE_REFUSED, id, file, String.valueOf(e.getMessage()))));
            entries.add(PackageManifestBuilder.entry(t, pkg.path("rules").size(),
                    anAssembler.declaredStandards(t.standard(), t.version())));
            builder.add(file, PackageAssembler.serialize(pkg));
        }
        RulePackageManifest manifest = PackageManifestBuilder.manifest(entries, aCorpus);
        Tree tree;
        if (entries.isEmpty())
        {
            problems.add(new Problem(NOTHING_TO_EXPORT, null, null,
                    selected.isEmpty() ? "no package is selected"
                            : "no selected package is left to export"));
            tree = new Tree(Map.of(), manifest, new ConversionReport());
        }
        else
        {
            tree = builder.finish(manifest, aLicense);
        }
        return new Export(tree, problems, excluded, parked);
    }


    /** Two packages of one family stored as one file: the export's problem, the build's refusal. */
    private static String collision(Triple aFirst, Triple aSecond)
    {
        return "(" + aFirst.standard() + ", " + aFirst.version() + ") and (" + aSecond.standard()
                + ", " + aSecond.version() + ") of family " + aSecond.family()
                + " are both stored as " + aSecond.fileName();
    }


    private static String unknownFamily(String aFamily, String aFile)
    {
        return "rule family " + aFamily + " of " + aFile + " is in neither RuleFamily.RELEASED nor"
                + " RuleFamily.UNRELEASED: name it in one before it is generated";
    }

    /**
     * Converts packages one at a time into a tree's files, so a caller that assembles a package and
     * adds it at once holds one canonical text at a time.
     */
    private static final class TreeBuilder
    {

        private final RuleIdMapPackaging idMap;

        private final ConversionReport report = new ConversionReport();

        private final Map<String, String> files = new LinkedHashMap<>();

        /** Package file → the rule ids it carries: what the manifest's id-map rows are for. */
        private final Map<String, Set<String>> idsByFile = new HashMap<>();

        TreeBuilder(RuleIdMapPackaging anIdMap)
        {
            idMap = anIdMap;
        }


        /**
         * Convert, then shape for release — two passes on purpose: the conversion is a
         * content-preserving carry-through several corpus tests replay, while the trimmer removes
         * fields; the id-map rows go in between, after the package's other keys.
         */
        void add(String aFile, String aCanonical) throws IOException
        {
            JsonNode converted = RulePackageConverter
                    .convertPackageNode(RulePackageConverter.readPackage(aCanonical), report);
            if (converted == null)
            {
                throw new IOException(aFile + " is a null document");
            }
            if (!idMap.isEmpty())
            {
                idsByFile.put(aFile, RuleIdMapPackaging.ruleIdsOf(converted));
            }
            JsonNode released = ReleaseShapeTrimmer.trim(idMap.addTo(converted));
            if (released == null)
            {
                throw new IOException(aFile + " lost its document in the release shaping");
            }
            files.put(aFile, RulePackageConverter.writePackage(released));
        }


        Tree finish(RulePackageManifest aManifest, CorpusLicenseText aLicense) throws IOException
        {
            Set<String> ids = new HashSet<>();
            idsByFile.values().forEach(ids::addAll);
            files.put(MANIFEST_FILE,
                    PackageManifestBuilder.text(aManifest, aLicense, idMap.shippedRows(ids)));
            return new Tree(files, aManifest, report);
        }
    }
}
