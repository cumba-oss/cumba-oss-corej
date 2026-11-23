package net.cumba.corej.core.metadata.store;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import net.cumba.cdisc.metadata.store.BaseIgView;
import net.cumba.cdisc.metadata.store.MetadataStore;
import net.cumba.cdisc.metadata.store.MetadataStoreLocation;
import net.cumba.cdisc.metadata.store.Presence;
import net.cumba.cdisc.metadata.store.standards.DeclaredAdamProducts;
import net.cumba.cdisc.metadata.store.standards.StandardsMetadata;
import net.cumba.cdisc.metadata.store.standards.StandardsRequest;
import net.cumba.cdisc.metadata.store.standards.StoreCatalogue;
import net.cumba.cdisc.metadata.store.standards.StoreStandardsView;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.datatable.study.CdiscLibraryMetadataLibrary;
import org.jspecify.annotations.Nullable;

/**
 * Builds a {@link MetadataProvider} from the unified metadata store (cache plan §4.3.1, P3) — the
 * successor of the deleted pickle-backed factory (cache 8g), reusing the same
 * {@link CdiscLibraryMetadataLibrary} / {@link MetadataLibraryProvider} resolver chain but sourcing
 * products and CT packages from a {@link MetadataStore} instead of pickles or the network.
 *
 * <p>
 * Every factory method returns {@link Optional#empty()} when the store lacks the run's products.
 * Since cache P4 there is no other metadata path behind this factory: the caller then runs
 * <b>degraded</b> (ruling R2 — the library-dependent rules SKIP visibly), it does not fall back to
 * anything.
 * </p>
 *
 * <p>
 * {@link #forSdtm} composes the <b>base-IG view</b> ({@code PLAN-send-base-ig-view},
 * {@link BaseIgView}): a SENDIG-AR 1.0 / SENDIG-DART 1.1 / 1.2 / SENDIG-GENETOX 1.0 run reads the
 * SENDIG datasets its own IG does not print from the base SENDIG the document names (GENETOX
 * composes nothing on today's store, whose product carries its base's datasets:
 * {@code PLAN-engine-gap-genetox-base-ig-view} CGX-D1). The store itself is unchanged.
 * </p>
 *
 * <p>
 * ⭐ {@code PUBLISHED_CT_PACKAGES} is always the store's <b>whole</b> published enumeration
 * ({@link MetadataStore#publishedCtPackages()}), never the ids this run happened to request — on
 * the ADaM side that makes the store path the first to carry the full enumeration at all (the
 * api-model path derives it from the requested ids, the live §1.1-1 over-fire defect).
 * </p>
 *
 * <p>
 * ⚠ A <em>requested</em> CT package the store does not hold is substituted by an empty package (and
 * an optional SDTM fallback package is dropped) — this factory stays total on purpose. The
 * named-and-missing <b>hard abort</b> is implemented at the run layer
 * ({@code StudyValidationService.requireNamedCtPackagesPresent}, define-ct §4.4 / P5, via
 * {@link #presence(String)}): every package the run <em>named</em> for a consumed root is checked
 * before the quiet substitution here could stand in for it. Do not duplicate that abort inside the
 * factory — callers that name nothing (no CT at all) legitimately rely on the empty substitution.
 * </p>
 */
public final class StoreMetadataProviderFactory
{

    /** Environment variable naming the store file; see {@link #resolveConfiguredFile(String)}. */
    public static final String STORE_ENV = MetadataStoreLocation.STORE_ENV;

    /** System property naming the store file. */
    public static final String STORE_PROPERTY = MetadataStoreLocation.STORE_PROPERTY;

    private final MetadataStore store;

    private final StoreCatalogue catalogue;

    /**
     * The codetables the providers answer from: {@code null} reads the store's own part
     * ({@code store.codetables()}); a scenario's {@code #codetable} lines replace it
     * ({@link #withCodetables}, G-350 U2-24 / ENG-D26).
     */
    private final net.cumba.cdisc.metadata.store.@Nullable StoredCodetables codetablesOverride;

    /**
     * Creates a factory over an open store. The store belongs to the caller and is not closed here.
     *
     * @param aStore
     *            the open metadata store
     */
    public StoreMetadataProviderFactory(MetadataStore aStore)
    {
        this(aStore, new StoreCatalogue(aStore), null);
    }


    private StoreMetadataProviderFactory(MetadataStore aStore, StoreCatalogue aCatalogue,
            net.cumba.cdisc.metadata.store.@Nullable StoredCodetables aCodetables)
    {
        store = aStore;
        catalogue = aCatalogue;
        codetablesOverride = aCodetables;
    }


    /**
     * {@code PLAN-corej-engine-sdtm-increment-gaps} G-350 (U2-24, ENG-D26): the same store with its
     * codetable part replaced by {@code aCodetables} — the seam a {@code .cdt} scenario's
     * {@code #codetable} lines use, so a {@code #library-ref} scenario runs the real
     * {@code MetadataLibraryProvider} path (edition in force, extensibility from the bound fixture
     * CT, roles) against the pairings it declares.
     *
     * @param aCodetables
     *            the codetables every provider of the returned factory answers from
     * @return a factory over the same store and catalogue
     */
    public StoreMetadataProviderFactory withCodetables(
            net.cumba.cdisc.metadata.store.StoredCodetables aCodetables)
    {
        return new StoreMetadataProviderFactory(store, catalogue,
                Objects.requireNonNull(aCodetables, "codetables"));
    }


    /** The codetables the providers answer from: the override, else the store's part. */
    private net.cumba.cdisc.metadata.store.StoredCodetables codetables()
    {
        return codetablesOverride != null ? codetablesOverride : store.codetables();
    }


    /** The precedence head of a CT package list, {@code null} for none (ENG-Q4 (a)). */
    private static @Nullable String head(
            List<net.cumba.cdisc.metadata.store.StoredCtPackage> aPackages)
    {
        return aPackages.isEmpty() ? null : aPackages.get(0).id();
    }


    /**
     * Opens the store file and wraps it in a factory.
     *
     * @param aStore
     *            the store zip
     * @return the factory
     * @throws IOException
     *             when the file is missing, corrupt, or of an unknown format version
     */
    public static StoreMetadataProviderFactory open(Path aStore) throws IOException
    {
        return new StoreMetadataProviderFactory(MetadataStore.open(aStore));
    }


    /**
     * The store's total "is this CT package present" answer (define-ct plan §4.4's store reader
     * contract), delegated verbatim to {@link MetadataStore#presence(String)}. Exposed so the run
     * layer can abort on a <em>named</em>-but-unavailable package before quietly building a
     * provider around the empty substitution below.
     *
     * @param aCtPackageId
     *            the candidate CT package id
     * @return the presence answer; never throws
     */
    public Presence presence(String aCtPackageId)
    {
        return catalogue.presence(aCtPackageId);
    }


    /**
     * Whether the store holds the product {@code aStandardsKey} — exactly the lookup
     * {@link #forAdam}'s fetcher makes, so a gate on it and the resolution cannot disagree. The
     * product twin of {@link #presence}: the {@code .cdt} harness gates a {@code #library-ref}'s
     * extra products ({@code product=}) on it before resolving, so an unserved extra aborts naming
     * itself rather than emptying the provider under the primary's name
     * ({@code PLAN-feature-cdt-multi-product-library-ref} T3).
     *
     * @param aStandardsKey
     *            a {@code standards/...} product key
     * @return {@code true} when the store serves it
     */
    public boolean servesProduct(String aStandardsKey)
    {
        return catalogue.servesProduct(aStandardsKey);
    }


    /**
     * The store's whole published CT enumeration ({@link MetadataStore#publishedCtPackages()}),
     * exposed so a D3 abort can tell a package the store merely lacks from an id no CDISC release
     * carries (PLAN-ct-packages-default-and-ts-source review LOW-2).
     *
     * @return the published CT package ids; never {@code null}
     */
    public List<String> publishedCtPackages()
    {
        return catalogue.publishedCtPackages();
    }


    /**
     * Resolves the configured store file with explicit-first precedence: a non-blank
     * {@code aExplicit} wins, otherwise the {@link #STORE_ENV} environment variable, then the
     * {@link #STORE_PROPERTY} system property. Returns {@code null} when nothing resolves to an
     * existing regular file.
     *
     * <p>
     * ⭐ {@code aExplicit} is the tier a surface's own store field/flag belongs on
     * ({@code StudyValidationParams.metadataStore()} routes it here for the run): a store the user
     * <em>named</em> must outrank an ambient {@code CDISC_METADATA_STORE}. Publishing the user's
     * choice into {@link #STORE_PROPERTY} instead ranks it BELOW the environment — the F2
     * precedence inversion. The env-over-property order of the two ambient tiers is deliberate and
     * must stay: operators set the environment variable on purpose, and the system property doubles
     * as the app-default publication channel (the application's default tier,
     * {@code cdisc.metadata.store.default}, via the datatable repository's
     * {@code MetadataCacheLocator} cascade, plan §5.3 — that cascade lives downstream, so this
     * factory has no app-default tier of its own).
     * </p>
     *
     * @param aExplicit
     *            an explicit file (a CLI flag value, the run's own
     *            {@code StudyValidationParams.metadataStore()}); may be {@code null}/blank
     * @return the resolved file, or {@code null} when none is configured or it is not a file
     */
    public static @Nullable Path resolveConfiguredFile(@Nullable String aExplicit)
    {
        // One statement of the engine run's rule: it lives with the store
        // (PLAN-metadata-store-split MS-Q9 (8)); this adapter keeps its entry point.
        return MetadataStoreLocation.resolveConfiguredFile(aExplicit);
    }


    /**
     * Builds an SDTM/SDTMIG/SENDIG provider for the given standard and version, merging the given
     * CT packages (define-ct plan §4.3: precedence order, newest first, own root before a fallback
     * root; the head package wins per codelist submission value). An empty list → no CT.
     *
     * @param aStandard
     *            e.g. {@code sdtmig} / {@code sendig}
     * @param aVersion
     *            e.g. {@code 3-4}
     * @param aCtPackageIds
     *            the CT package ids to merge, in precedence order
     * @return the provider, or empty when the IG product is not in the store
     */
    public Optional<MetadataProvider> forSdtm(String aStandard, String aVersion,
            List<String> aCtPackageIds)
    {
        return StandardsMetadata
                .bind(store, StandardsRequest.sdtm(aStandard, aVersion, aCtPackageIds)).map(bound ->
                {
                    StoreStandardsView view = bound.view();
                    CdiscLibraryMetadataLibrary library = CdiscLibraryMetadataLibrary
                            .fromStoredSdtm(aStandard, aVersion,
                                    Objects.requireNonNull(view.sdtmProduct()), bound.ctPackages(),
                                    bound.publishedCtPackages());
                    // G-350: the edition in force follows the CT precedence head (ENG-Q4 (a))
                    return MetadataLibraryProvider.overStore(library, view)
                            .withCodetables(codetables(), head(bound.ctPackages()))
                            .withReferenceLists(store.referenceLists());
                });
    }


    /**
     * {@code PLAN-corej-engine-cdash-metadata} C-6 (E-2, E-10; CE-D3, CE-D5) — a CDASH IG provider:
     * the store's CDASH-mode view ({@code StandardsMetadata}'s {@code bindCdash}) over the study
     * library {@link CdiscLibraryMetadataLibrary#fromStoredCdash} builds from the same domains. Its
     * field orders, {@code var_*("LIBRARY")}, {@code variable_names}, {@code standard_domains} and
     * codelists answer from the CDASH IG; the core obligations, the model walks and a scenario-only
     * domain's field list are refused per call
     * ({@link MetadataLibraryProvider#libraryReadRefusal}). The codetables follow the
     * {@code sdtmct} head (CE-D5): codetables pair SDTM CT codelists, and a {@code cdashct}
     * package's date must not pick the edition in force.
     *
     * @param aStandard
     *            the run standard ({@code cdashig})
     * @param aVersion
     *            its version ({@code 2-3})
     * @param aCdashCtPackageIds
     *            the {@code cdashct} package ids, precedence order; may be empty
     * @param aSdtmCtPackageIds
     *            the {@code sdtmct} package ids, precedence order; may be empty
     * @return the provider, or empty when the store holds no such CDASH IG
     */
    public Optional<MetadataProvider> forCdash(String aStandard, String aVersion,
            List<String> aCdashCtPackageIds, List<String> aSdtmCtPackageIds)
    {
        return StandardsMetadata.bind(store,
                StandardsRequest.cdash(aStandard, aVersion, aCdashCtPackageIds, aSdtmCtPackageIds))
                .map(bound ->
                {
                    StoreStandardsView view = bound.view();
                    CdiscLibraryMetadataLibrary library = CdiscLibraryMetadataLibrary
                            .fromStoredCdash(aStandard, aVersion, view.cdashDomains(),
                                    bound.ctPackages(), bound.sdtmCtPackages(),
                                    bound.publishedCtPackages());
                    // CE-D5: the edition in force follows the sdtmct head, never the cdashct one;
                    // G-513 (EP-D1): the CDASH Model the IG's modelHref names
                    return MetadataLibraryProvider.overStore(library, view)
                            .withCodetables(codetables(), head(bound.sdtmCtPackages()))
                            .withCdashModel(cdashModelOf(view.cdashProduct()))
                            .withReferenceLists(store.referenceLists());
                });
    }


    /**
     * G-513 ({@code PLAN-corej-engine-pack-l-gaps} P3, EP-D1): the CDASH Model a CDASH IG product
     * is built on — the store's own IG → model link ({@link StoreCatalogue#modelOf}, the
     * {@code modelHref} through {@code MetadataProductKeys.modelKeyOf}), never a table of versions
     * and never a run option; models are never composed. An IG that names no model, a link that
     * names no CDASH Model, and a Model the store does not hold each answer an unbound Model whose
     * reason the {@code cdash_model_*} reads SKIP with.
     */
    private net.cumba.corej.core.exec.CdashModel cdashModelOf(
            net.cumba.cdisc.metadata.store.@Nullable StoredProduct aIg)
    {
        if (aIg == null)
        {
            return net.cumba.corej.core.exec.CdashModel.NONE;
        }
        // a TIG CDASH leg is named by its product (CDASH for TIG v1.0), never CDASHIG 1-0
        // (PLAN-engine-tig-standard-runs X-19)
        String ig = net.cumba.cdisc.metadata.store.MetadataProductKeys.isTig(aIg.key())
                && aIg.name() != null && !aIg.name().isBlank() ? aIg.name()
                        : "CDASHIG " + aIg.version();
        if (aIg.modelHref() == null)
        {
            return net.cumba.corej.core.exec.CdashModel
                    .unavailable(ig + " names no CDASH Model (its product carries no model link)");
        }
        Optional<net.cumba.cdisc.metadata.store.StoredProduct> model = catalogue.modelOf(aIg);
        if (model.isEmpty() || !model.get().key().startsWith("models/cdash/"))
        {
            return net.cumba.corej.core.exec.CdashModel.unavailable("the metadata store holds no"
                    + " CDASH Model for " + ig + " (its model link " + aIg.modelHref() + ")");
        }
        java.util.Map<String, List<String>> byClass = new java.util.LinkedHashMap<>();
        for (net.cumba.cdisc.metadata.store.StoredClass c : model.get().classes())
        {
            if (c.name() != null)
            {
                byClass.put(c.name(), c.cdashModelFields().stream()
                        .sorted(java.util.Comparator.comparingInt(f -> ordinal(f.ordinal())))
                        .map(net.cumba.cdisc.metadata.store.StoredField::name)
                        .filter(Objects::nonNull).toList());
            }
        }
        return net.cumba.corej.core.exec.CdashModel.of("CDASH Model " + model.get().version(),
                byClass);
    }


    /** A field's ordinal as a sort key; an unparsable one sorts last, stably. */
    private static int ordinal(@Nullable String aOrdinal)
    {
        try
        {
            return aOrdinal == null ? Integer.MAX_VALUE : Integer.parseInt(aOrdinal.strip());
        }
        catch (NumberFormatException e)
        {
            return Integer.MAX_VALUE;
        }
    }


    /**
     * Builds an ADaM provider from the store — the store-backed sibling of the deleted
     * {@code PickleMetadataProviderFactory.forAdam}, assembling the ordered declared-product list
     * through the same {@link DeclaredAdamProducts#assemble} choke point (⚠⚠ both cache paths MUST
     * funnel through it; see that class).
     *
     * @param aStandard
     *            the run standard (e.g. {@code adamig}, {@code tig})
     * @param aVersion
     *            the run version (e.g. {@code 1-3})
     * @param aDeclaredProducts
     *            the resolved {@code standards/...} metadata-product keys, highest precedence first
     * @param aAdamCtPackageIds
     *            ADaM CT package ids in precedence order; may be empty (no CT)
     * @param aSdtmCtPackageIds
     *            SDTM CT fallback package ids in precedence order; may be empty
     * @return the provider, or empty when a needed product is not in the store (the caller then
     *         degrades the run: library-dependent rules SKIP)
     * @throws net.cumba.cdisc.metadata.store.standards.UnmappedMetadataProductException
     *             when a declared product's structures map to no token at all (plan §6b — a bad
     *             declaration must reach the user, never be degraded around)
     */
    public Optional<MetadataProvider> forAdam(String aStandard, String aVersion,
            List<String> aDeclaredProducts, List<String> aAdamCtPackageIds,
            List<String> aSdtmCtPackageIds)
    {
        return StandardsMetadata.bind(store, StandardsRequest.adam(aStandard, aVersion,
                aDeclaredProducts, aAdamCtPackageIds, aSdtmCtPackageIds)).map(bound ->
                {
                    StoreStandardsView view = bound.view();
                    // §7-0 — the library layer follows the first declared product of the run's own
                    // family.
                    CdiscLibraryMetadataLibrary library = CdiscLibraryMetadataLibrary
                            .fromStoredAdam(aStandard, aVersion,
                                    view.adamProducts().get(0).product(), bound.ctPackages(),
                                    bound.sdtmCtPackages(), bound.publishedCtPackages());
                    // G-350: codetables pair SDTM CT codelists — the SDTM fallback root's head
                    return MetadataLibraryProvider.overStore(library, view)
                            .withCodetables(codetables(), head(bound.sdtmCtPackages()))
                            .withReferenceLists(store.referenceLists());
                });
    }
}
