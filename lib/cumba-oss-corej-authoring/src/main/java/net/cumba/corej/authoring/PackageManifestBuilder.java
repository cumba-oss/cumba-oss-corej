package net.cumba.corej.authoring;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.SortedMap;
import net.cumba.corej.authoring.PackageAssembler.Triple;
import net.cumba.corej.core.LfJson;
import net.cumba.corej.core.RulePackageManifest;
import net.cumba.corej.core.model.StandardRef;
import org.jspecify.annotations.Nullable;

/**
 * The {@code packages.json} of a generated package tree: the manifest record
 * ({@link RulePackageManifest}, the engine's reader) built from the tree's entries, and its exact
 * text, with the three inputs a corpus decides and the engine record does not carry the way the
 * file does:
 *
 * <ol>
 * <li>the <b>licence section</b> ({@link CorpusLicenseText}, parsed from the corpus's own
 * {@code LICENSE}): the manifest's first key;</li>
 * <li>the <b>corpus component</b> ({@link RulePackageManifest.Corpus}, the provenance of the corpus
 * build), <b>nullable</b>: {@code null} writes no {@code corpus} key (a tree that has no corpus
 * build to record — an editor's trial export, a release that switches provenance off);</li>
 * <li>the <b>shipped rule-id-map rows</b> ({@link RuleIdMapPackaging#rowsFor}): written as
 * {@code ruleIdMap} after every other key; none writes no key and leaves the text as it was.</li>
 * </ol>
 *
 * <p>
 * ⚠ <b>The text is byte-for-byte the corpus generator's file.</b> The record is serialised exactly
 * as {@link RulePackageManifest#writeTo} writes it (indented, {@code \n} line ends, one trailing
 * newline — the authoring tests pin {@link #json} against {@code writeTo}'s file), then the licence
 * section and the id map are applied as the JSON tree edits the generator applies to the written
 * file, in that order: {@code license} first, {@code ruleIdMap} last, every other key in between in
 * the record's order.
 * </p>
 */
public final class PackageManifestBuilder
{

    /** The provenance string every generated manifest carries ({@code generatedFrom}). */
    public static final String GENERATED_FROM = "rules-src";

    /** {@link RulePackageManifest#writeTo}'s serialisation, configured identically. */
    private static final ObjectMapper WRITER = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT)
            .setDefaultPrettyPrinter(LfJson.prettyPrinter());

    private PackageManifestBuilder()
    {
    }


    /**
     * One manifest entry: the package's file, identity, rule count and declared standards.
     *
     * @param aPackage
     *            the package
     * @param aRuleCount
     *            the rules the package carries
     * @param aDeclared
     *            the standards it declares ({@link PackageAssembler#declaredStandards}, the same
     *            map the package body's {@code standards} came from)
     * @return the entry
     */
    public static RulePackageManifest.Entry entry(Triple aPackage, int aRuleCount,
            List<StandardRef> aDeclared)
    {
        return new RulePackageManifest.Entry(aPackage.fileName(), aPackage.family(),
                aPackage.standard(), aPackage.version(), aRuleCount, aDeclared);
    }


    /**
     * {@link #entry(Triple, int, List)} with the declared standards read from {@code aStandards}.
     *
     * @param aPackage
     *            the package
     * @param aRuleCount
     *            the rules the package carries
     * @param aStandards
     *            the packaging-time standards map
     * @return the entry
     */
    public static RulePackageManifest.Entry entry(Triple aPackage, int aRuleCount,
            PackageStandardsMap aStandards)
    {
        return entry(aPackage, aRuleCount,
                aStandards.forPackage(aPackage.standard(), aPackage.version()));
    }


    /**
     * The manifest record of a tree: its entries sorted by file name (a stable sort), generated
     * from {@value #GENERATED_FROM}, with the corpus component.
     *
     * @param someEntries
     *            the tree's entries, in any order; not modified
     * @param aCorpus
     *            the corpus build's provenance, or {@code null} for none (no {@code corpus} key)
     * @return the manifest record
     */
    public static RulePackageManifest manifest(List<RulePackageManifest.Entry> someEntries,
            RulePackageManifest.@Nullable Corpus aCorpus)
    {
        List<RulePackageManifest.Entry> sorted = new ArrayList<>(someEntries);
        sorted.sort(Comparator.comparing(RulePackageManifest.Entry::file));
        return new RulePackageManifest(GENERATED_FROM, sorted).withCorpus(aCorpus);
    }


    /**
     * The record serialised as {@link RulePackageManifest#writeTo} writes it, without the sections
     * the file gains afterwards.
     *
     * @param aManifest
     *            the manifest record
     * @return the text {@code writeTo} writes
     * @throws JsonProcessingException
     *             on a serialisation failure
     */
    public static String json(RulePackageManifest aManifest) throws JsonProcessingException
    {
        return WRITER.writeValueAsString(aManifest) + "\n";
    }


    /**
     * The exact text of a tree's {@code packages.json}: {@link #json}, then the licence section as
     * its first key ({@link CorpusLicenseText#withLicense}), then the shipped id-map rows as its
     * last ({@code ruleIdMap}; none leaves the text as it was).
     *
     * @param aManifest
     *            the manifest record ({@link #manifest}; its corpus component decides the
     *            {@code corpus} key)
     * @param aLicense
     *            the corpus's licence
     * @param someIdMapRows
     *            old id → row of every shipped id-map row whose survivor a package of the tree
     *            carries ({@link RuleIdMapPackaging#rowsFor}); copied, never shared
     * @return the file's text
     * @throws IOException
     *             on a serialisation failure
     */
    public static String text(RulePackageManifest aManifest, CorpusLicenseText aLicense,
            SortedMap<String, ObjectNode> someIdMapRows)
        throws IOException
    {
        return RuleIdMapPackaging.withRows(aLicense.withLicense(json(aManifest)), someIdMapRows);
    }
}
