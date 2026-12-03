package net.cumba.corej.core.metadata;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import lombok.CustomLog;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredCtPackage;
import net.cumba.cdisc.metadata.store.StoredDataStructure;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredVariable;
import net.cumba.cdisc.metadata.store.StoredVariableSet;
import net.cumba.cdisc.metadata.store.standards.Answer;
import net.cumba.cdisc.metadata.store.standards.CdashDomain;
import net.cumba.cdisc.metadata.store.standards.DatasetClassLadder;
import net.cumba.cdisc.metadata.store.standards.DeclaredAdamProduct;
import net.cumba.cdisc.metadata.store.standards.LibraryTemplates;
import net.cumba.cdisc.metadata.store.standards.LibraryVariableAttributes;
import net.cumba.cdisc.metadata.store.standards.Provenance.Source;
import net.cumba.cdisc.metadata.store.standards.SdtmDomainCanonicalisation;
import net.cumba.cdisc.metadata.store.standards.SdtmObservationClasses;
import net.cumba.cdisc.metadata.store.standards.SourcedStructure;
import net.cumba.cdisc.metadata.store.standards.StandardVariable;
import net.cumba.cdisc.metadata.store.standards.StandardsView;
import net.cumba.cdisc.metadata.store.standards.StoreStandardsView;
import net.cumba.cdisc.metadata.store.standards.UsageRestrictions;
import net.cumba.corej.core.exec.AdamSourceDomain;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.LibraryLists;
import net.cumba.corej.core.exec.LibraryRead;
import net.cumba.corej.core.exec.LibraryUnavailableCause;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.QualifierLabel;
import net.cumba.corej.core.exec.QualifierName;
import net.cumba.corej.define.conformance.ct.CodelistClass;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.ICodeList;
import net.cumba.datatable.metadata.ICodelistEntry;
import net.cumba.datatable.metadata.IColumnMetadata;
import net.cumba.datatable.metadata.IDataTableMetadata;
import net.cumba.datatable.metadata.IMetadataElement;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.study.HeadFactsOf;
import net.cumba.datatable.values.DataValueType;
import org.jspecify.annotations.Nullable;

/**
 * {@link MetadataProvider} implementation backed by an arbitrary {@link IMetadataLibrary} with
 * optional direct access to a pre-fetched CDISC Library {@link StoredProduct} for class-hierarchy
 * queries (Fix #55).
 *
 * <p>
 * This is the canonical adapter used by the rule engine to read metadata from any well-behaved
 * {@link IMetadataLibrary} producer. It does <em>not</em> know about any specific source format
 * (Define-XML, CDISC Library, dblib, etc.) — it reads the uniform meta-key contract described in
 * {@link MetadataKeys}, with documented fallbacks to the typed getters where available.
 * </p>
 *
 * <p>
 * When constructed with a typed {@link StoredProduct}, methods that need to walk the model class
 * hierarchy ({@link #getStandardModelVariables(IDataTable, DatasetResolver)},
 * {@link #getDatasetClass(String)}) consult the products directly rather than the flattened
 * per-table key contract; per-table study-side queries continue to flow through the underlying
 * {@link IMetadataLibrary} so Define-XML enrichment is preserved.
 * </p>
 *
 * <h2>Library-failure handling</h2>
 *
 * <p>
 * {@link #degraded(IMetadataLibrary, Throwable)} produces an instance whose class-hierarchy
 * accessors return the "library not available" signal ({@code null} for
 * {@link #getStandardModelVariables(IDataTable, DatasetResolver)}, {@code null} for
 * {@link #getDatasetClass(String)}). All non-class-hierarchy queries continue to work via the
 * underlying {@link IMetadataLibrary}. The runtime entry points use this factory when the CDISC
 * Library product fetch fails (HTTP error, malformed response).
 * </p>
 *
 * <p>
 * Behavioural guarantees:
 * </p>
 * <ul>
 * <li>All list-returning methods return an empty list (never {@code null}) for unknown domains,
 * variables or codelists, except {@link #getStandardModelVariables(IDataTable, DatasetResolver)}
 * which returns {@code null} as the documented "library not available" signal.</li>
 * <li>All map-returning methods return an empty map (never {@code null}) under the same
 * conditions.</li>
 * <li>{@link #getStandard()} and {@link #getVersion()} return {@code null} when the underlying
 * library does not populate the respective meta keys.</li>
 * <li>{@link #isDomainCustom(String)} returns the value of the
 * {@link MetadataKeys#IS_CUSTOM_DOMAIN} key; absent is interpreted as {@code false}. An unknown
 * domain (not present in the library at all) is also treated as non-custom — the engine cannot know
 * whether a missing table is custom or simply not in the metadata.</li>
 * <li>Codelist lookup tries (1) {@link IMetadataLibrary#getCodelist(String)} by name, (2) by
 * {@link MetadataKeys#CODELIST_CONCEPT_ID} meta key, and (3) by
 * {@link MetadataKeys#CODELIST_SUBMISSION_VALUE} meta key. No format-specific string mangling.</li>
 * <li>Instances are immutable, stateless, and safe for concurrent use.</li>
 * </ul>
 */
@CustomLog
public final class MetadataLibraryProvider implements MetadataProvider, LibraryUnavailableCause
{

    private static final String ATTR_NAME = "name";

    /**
     * The SDTM role of the Events / Interventions topic variables ({@code --TERM}, {@code --TRT}),
     * which the model qualifier walk skips ({@code PLAN-engine-model-qualifier-fragment} FQ-D16).
     */
    private static final String TOPIC_ROLE = "Topic";

    private static final String ATTR_ROLE = "role";

    private static final String ATTR_ORDINAL = "ordinal";

    private static final String ATTR_LABEL = "label";

    private static final String ATTR_SIMPLE_DATATYPE = "simpleDatatype";

    /**
     * {@code PLAN-library-var-custom-domains} {@code LVC-D1} (a) — the only attributes
     * {@link #getIgAbsentVariableMetadata} serves: what the SDTM model is the authority for on a
     * domain the run's IG does not define (since {@code PLAN-send-base-ig-view} the SEND domains
     * SENDIG-AR / -DART leave out no longer get here — the base-IG view gives the run's IG those
     * datasets — so the population is sponsor domains, the model-only datasets of {@code B-MD}, and
     * standard domains only a later IG defines, e.g. {@code GF} / {@code BE} / {@code BS} /
     * {@code CP} on an SDTMIG 3.3 run, {@code CV} / {@code RE} on a SENDIG 3.0 run). An allow-list,
     * not "drop the label": the walk row also carries the class {@code ordinal} and, per product,
     * {@code definition}, {@code description}, …, and the finding enrichment copies every served
     * key into a {@code library_variable_*} cell.
     */
    private static final List<String> IG_ABSENT_SERVED_KEYS = List.of(ATTR_NAME,
            ATTR_SIMPLE_DATATYPE, ATTR_ROLE);

    private final IMetadataLibrary library;

    private final @Nullable String standardName;

    private final @Nullable String standardVersion;

    private final boolean libraryFailed;

    /**
     * {@code PLAN-corej-engine-cdash-metadata} CE-D1 — why {@link #libraryFailed} holds, when the
     * cause is not the generic one: set only by {@link #notServed} (a standard the metadata store
     * never serves); {@code null} for every other provider, a {@link #degraded} one included.
     */
    private final @Nullable String unavailableCause;

    /**
     * The store's standards view this provider reads its {@code Stored*}-backed answers from, or
     * {@code null} when no product and no CT package is configured (the Define-XML / study-only
     * provider, {@link #degraded}). PLAN-metadata-store-split P4: the ladder and the product walks
     * live in the store's API; this adapter applies the rule policy to them.
     */
    private final @Nullable StoreStandardsView view;

    /**
     * The source of the class ladder's tier 1, the class {@link #library} declares:
     * {@link Source#STORE} when the library is the store's IG view ({@link #overStore}),
     * {@link Source#DECLARED} for a Define-XML, study or test library (every other factory).
     */
    private final Source tier1Source;

    /**
     * The codetable half ({@code PLAN-corej-engine-sdtm-increment-gaps} G-350), or {@code null}
     * when this provider is not built over a metadata store ({@link #withCodetables}).
     */
    private final @Nullable CodetableResolver codetableResolver;

    /** The codetables {@link #withCodetables} bound, kept so a later {@code with…} keeps them. */
    private final net.cumba.cdisc.metadata.store.@Nullable StoredCodetables codetables;

    /** The CT precedence head {@link #withCodetables} bound. */
    private final @Nullable String headCtPackageId;

    /** G-513: the bound CDASH Model ({@link #withCdashModel}); {@code NONE} by default. */
    private final net.cumba.corej.core.exec.CdashModel cdashModel;

    /**
     * The store's reference lists ({@link #withReferenceLists},
     * PLAN-feature-store-iso3166-countries ISO-D7), or {@code null} when this provider is not built
     * over a metadata store.
     */
    private final net.cumba.cdisc.metadata.store.@Nullable StoredReferenceLists referenceLists;

    /**
     * Memoised {@link LibraryTemplates.Candidates} per {@code structures|subclasses} token set —
     * derived data only, so the instance stays effectively immutable and safe for concurrent use.
     */
    private final Map<CandidatesKey, LibraryTemplates.Candidates> candidatesCache = new ConcurrentHashMap<>();

    /** Memoised entries per structure, keyed by {@link SourcedStructure#describe()}. */
    private final Map<String, List<LibraryTemplates.Entry>> entriesCache = new ConcurrentHashMap<>();

    /** {@link #conceptIdIndex()}'s memo; {@code null} until first read. */
    private volatile @Nullable Map<String, String> conceptIdIndex;

    /**
     * Memoised {@link #getCodelistsOfClass} answers per requested class and role — derived data
     * only, built once per key by {@code computeIfAbsent} over {@code library.getCodelists()}, so
     * no rule or row rescans the CT ({@code PLAN-ct-class-exemption-data-rules} §4.2).
     */
    private final Map<CodelistClass, List<ICodeList>> codelistsByClassCache = new ConcurrentHashMap<>();

    /** Memoised {@link #getCodelistsOfInstrument} answers per (class, role, category value). */
    private final Map<List<String>, List<ICodeList>> codelistsByInstrumentCache = new ConcurrentHashMap<>();

    /** Memoised {@link #getModelQualifierLabel} answers per name. */
    private final Map<String, QualifierLabel> qualifierLabelCache = new ConcurrentHashMap<>();

    /**
     * G-514 ({@code PLAN-corej-engine-cdash-codelist-synonyms} CS-D8): the JSON-encoded term
     * synonyms and preferred terms per resolved codelist set, keyed by the column's codelist
     * reference list ({@link #codelistRefsOf}; G-515 MC-D9 re-keyed it from the one reference). The
     * library is fixed per provider, so a reference list always resolves to the same members;
     * {@code columnToMap} is rebuilt per read, and the largest lists (LBTESTCD's synonyms) are
     * about 100 KB of JSON, so they are encoded once per provider.
     */
    private final Map<List<String>, TermLists> termListsCache = new ConcurrentHashMap<>();

    /**
     * G-515 ({@code PLAN-corej-engine-cdash-multi-codelist-fields} code review L2): the resolved
     * members per codelist reference list ({@link #resolveMembers}), keyed as
     * {@link #termListsCache}. The library is fixed per provider, so a reference list always
     * resolves to the same members; without the memo a reference the bound CT does not carry — a
     * later member, or an unresolved first one — costs {@link #findCodelistIn} two scans of every
     * codelist (concept id, then submission value) on every read of the column and of its code map.
     */
    private final Map<List<String>, List<ICodeList>> membersCache = new ConcurrentHashMap<>();

    /**
     * The encoded {@code codelist_members} per reference list ({@link #memberReferences}),
     * memoised beside {@link #membersCache}: a reference that misses the name index is a scan of
     * the codelists (PLAN-bugfix-ct-finding-multi-codelist-names T2 LOW-2).
     */
    private final Map<List<String>, String> memberReferencesCache = new ConcurrentHashMap<>();

    /**
     * Memoised {@link #getModelQualifierName} answers per label
     * ({@code PLAN-engine-model-qualifier-fragment} G-414).
     */
    private final Map<String, QualifierName> qualifierNameCache = new ConcurrentHashMap<>();

    /**
     * The bound model's qualifiers ({@link #modelQualifiers(StoredProduct)}), walked on first use
     * and shared by every argument of both directions ({@link #boundModelQualifiers}); a benign
     * race walks twice into two equal immutable lists, so a volatile publish suffices (as
     * {@link #cdashScenarioRoster}).
     */
    private volatile @Nullable List<ModelQualifier> boundQualifiers;

    /** How often {@link #boundModelQualifiers} walked the model: the counting seam of its test. */
    private final AtomicInteger modelQualifierWalks = new AtomicInteger();

    /**
     * DS-D3: the CDASH scenario roster, built on first use ({@link #cdashScenarioRoster}); a benign
     * race builds two equal immutable rosters, so a volatile publish suffices.
     */
    private volatile net.cumba.corej.core.exec.@Nullable CdashScenarioRoster roster;

    /**
     * The study-only provider: every query is answered from {@code aLibrary} alone, with no CDISC
     * Library product, no CT package and no standards fallback ({@link #forDefine} is the same
     * provider, named for its Define-XML role).
     *
     * @param aLibrary
     *            the metadata library the queries read
     */
    public MetadataLibraryProvider(IMetadataLibrary aLibrary)
    {
        this(aLibrary, null, null, List.of(), null, null, false, null, null, null);
    }


    /**
     * Builds a provider over a sponsor's Define-XML metadata, with <em>no</em> CDISC Library
     * product — i.e. the "define" level of the three-level metadata model (data / define /
     * library). Every per-variable / per-dataset query returns exactly what the Define-XML declares
     * (label, type, {@code core}, role, codelist), with no standards fallback. Equivalent to the
     * study-only constructor but named for its role so call sites read clearly.
     *
     * @param aDefine
     *            the Define-XML metadata library (e.g. {@code DefineMetadataLibrary})
     */
    public static MetadataLibraryProvider forDefine(IMetadataLibrary aDefine)
    {
        return new MetadataLibraryProvider(aDefine);
    }


    /**
     * Constructs an SDTM-family provider over a stored IG product (cache plan §4.3.1, P3), the
     * underlying SDTM Model product (Fix #61 — consulted only by the SUPP/SQ class-resolution
     * branch, tier B of the A→B→C cascade; {@code null} when the Model fetch failed at runtime, so
     * the resolver falls back to the canonical hard-coded SUPPQUAL list, tier C) and its configured
     * {@link StoredCtPackage} (plus a loader for other packages) so the
     * {@code get_codelist_attributes} operation can extract raw codelist/term attributes from the
     * typed CT model. Class-hierarchy queries (standard model variables, dataset class) consult the
     * products directly; per-table queries still flow through {@code aLibrary} so Define-XML
     * enrichment is preserved. ⚑ Test-only since PLAN-metadata-store-split P4: production builds
     * its providers through {@link #overStore} ({@code StoreMetadataProviderFactory.forSdtm} /
     * {@code forAdam}). Kept for tests over a study or test library, whose class-ladder tier 1 is
     * {@link Source#DECLARED} ({@link #tier1Source}); {@link #overStore} would tag it
     * {@link Source#STORE}.
     *
     * <p>
     * ⚠ A named factory, not a constructor: with both product families typed {@link StoredProduct},
     * an overloaded constructor could silently wire an ADaM product into the SDTM slot; the ADaM
     * counterpart is the {@link DeclaredAdamProduct} list constructor. ⚑ The IG-only and
     * IG-plus-Model overloads and the single-product {@code forStoredAdam} had no production caller
     * and were retired (PLAN-retire-dead-multi-match-lookup U6, D-B5, 2026-09-25); tests that want
     * them build the arguments themselves.
     * </p>
     *
     * @param aCtPackageId
     *            the configured CT package id (may be {@code null})
     * @param aCtPackage
     *            the pre-fetched configured CT package (may be {@code null})
     * @param aCtPackageLoader
     *            loader for non-configured CT packages by id (may be {@code null})
     */
    public static MetadataLibraryProvider forStoredSdtm(IMetadataLibrary aLibrary,
            @Nullable StoredProduct aProduct, @Nullable StoredProduct aModelProduct,
            @Nullable String aStandardName, @Nullable String aStandardVersion,
            @Nullable String aCtPackageId, @Nullable StoredCtPackage aCtPackage,
            @Nullable Function<String, Optional<StoredCtPackage>> aCtPackageLoader)
    {
        return new MetadataLibraryProvider(aLibrary, aProduct, aModelProduct, List.of(),
                aStandardName, aStandardVersion, false, aCtPackageId, aCtPackage, aCtPackageLoader);
    }


    /**
     * Constructs a provider over an <b>ordered list</b> of declared ADaM products (first-match-wins
     * on the user's precedence order — ruling 1).
     *
     * @param aProducts
     *            the declared products with their cache keys, highest precedence first; may be
     *            empty (then {@link #supportsStructureKeyedVariables()} is {@code false})
     */
    public MetadataLibraryProvider(IMetadataLibrary aLibrary, List<DeclaredAdamProduct> aProducts,
            @Nullable String aStandardName, @Nullable String aStandardVersion)
    {
        this(aLibrary, null, null, aProducts, aStandardName, aStandardVersion, false, null, null,
                null);
    }


    private MetadataLibraryProvider(IMetadataLibrary aLibrary, @Nullable StoredProduct aSdtmProduct,
            @Nullable StoredProduct aSdtmModelProduct, List<DeclaredAdamProduct> aAdamProducts,
            @Nullable String aStandardName, @Nullable String aStandardVersion,
            boolean aLibraryFailed, @Nullable String aCtPackageId,
            @Nullable StoredCtPackage aCtPackage,
            @Nullable Function<String, Optional<StoredCtPackage>> aCtPackageLoader)
    {
        this(aLibrary, aStandardName, aStandardVersion, aLibraryFailed,
                aSdtmProduct == null && aSdtmModelProduct == null && aAdamProducts.isEmpty()
                        && aCtPackageId == null && aCtPackage == null && aCtPackageLoader == null
                                ? null
                                : new StoreStandardsView(aStandardName, aStandardVersion,
                                        aSdtmProduct, aSdtmModelProduct, aAdamProducts,
                                        aCtPackageId, aCtPackage, aCtPackageLoader),
                Source.DECLARED);
    }


    private MetadataLibraryProvider(IMetadataLibrary aLibrary, @Nullable String aStandardName,
            @Nullable String aStandardVersion, boolean aLibraryFailed,
            @Nullable StoreStandardsView aView, Source aTier1Source)
    {
        this(aLibrary, aStandardName, aStandardVersion, aLibraryFailed, aView, aTier1Source, null,
                null, null);
    }


    private MetadataLibraryProvider(IMetadataLibrary aLibrary, @Nullable String aStandardName,
            @Nullable String aStandardVersion, boolean aLibraryFailed,
            @Nullable StoreStandardsView aView, Source aTier1Source,
            net.cumba.cdisc.metadata.store.@Nullable StoredCodetables aCodetables,
            @Nullable String aHeadCtPackageId, @Nullable String aUnavailableCause)
    {
        this(aLibrary, aStandardName, aStandardVersion, aLibraryFailed, aView, aTier1Source,
                aCodetables, aHeadCtPackageId, aUnavailableCause,
                net.cumba.corej.core.exec.CdashModel.NONE, null);
    }


    private MetadataLibraryProvider(IMetadataLibrary aLibrary, @Nullable String aStandardName,
            @Nullable String aStandardVersion, boolean aLibraryFailed,
            @Nullable StoreStandardsView aView, Source aTier1Source,
            net.cumba.cdisc.metadata.store.@Nullable StoredCodetables aCodetables,
            @Nullable String aHeadCtPackageId, @Nullable String aUnavailableCause,
            net.cumba.corej.core.exec.CdashModel aCdashModel,
            net.cumba.cdisc.metadata.store.@Nullable StoredReferenceLists aReferenceLists)
    {
        cdashModel = Objects.requireNonNull(aCdashModel, "cdashModel");
        referenceLists = aReferenceLists;
        codetables = aCodetables;
        headCtPackageId = aHeadCtPackageId;
        library = Objects.requireNonNull(aLibrary, "library");
        standardName = aStandardName;
        standardVersion = aStandardVersion;
        libraryFailed = aLibraryFailed;
        unavailableCause = aUnavailableCause;
        view = aView;
        tier1Source = aTier1Source;
        codetableResolver = aCodetables == null ? null
                : new CodetableResolver(aCodetables, aHeadCtPackageId,
                        code -> findCodelistIn(aLibrary, code));
    }


    /**
     * This provider with the store's codetables bound
     * ({@code PLAN-corej-engine-sdtm-increment-gaps} G-350, U2-24):
     * {@code StoreMetadataProviderFactory} passes {@code store.codetables()} — or a scenario's
     * {@code #codetable} part — and the CT selection's precedence head, whose date picks the
     * edition in force (ENG-Q4 (a)). Every other answer is this provider's.
     *
     * @param aCodetables
     *            the seeded codetables (or {@code StoredCodetables.notSeeded()})
     * @param aHeadCtPackageId
     *            the CT precedence head's id, {@code null} when no CT is bound
     * @return a provider that also answers {@link #getCodetableTerms}
     */
    public MetadataLibraryProvider withCodetables(
            net.cumba.cdisc.metadata.store.StoredCodetables aCodetables,
            @Nullable String aHeadCtPackageId)
    {
        return new MetadataLibraryProvider(library, standardName, standardVersion, libraryFailed,
                view, tier1Source, aCodetables, aHeadCtPackageId, unavailableCause, cdashModel,
                referenceLists);
    }


    /**
     * This provider with the CDASH Model its CDASH IG names bound (G-513,
     * {@code PLAN-corej-engine-pack-l-gaps} EP-D1): {@code StoreMetadataProviderFactory.forCdash}
     * passes the store's Model of the IG product's {@code modelHref}, or an unbound one carrying
     * why the store cannot serve it. Every other answer is this provider's.
     *
     * @param aCdashModel
     *            the Model
     * @return a provider that also answers {@link #cdashModel}
     */
    public MetadataLibraryProvider withCdashModel(net.cumba.corej.core.exec.CdashModel aCdashModel)
    {
        return new MetadataLibraryProvider(library, standardName, standardVersion, libraryFailed,
                view, tier1Source, codetables, headCtPackageId, unavailableCause, aCdashModel,
                referenceLists);
    }


    /**
     * This provider with the store's reference lists bound (PLAN-feature-store-iso3166-countries
     * ISO-D7): {@code StoreMetadataProviderFactory} passes {@code store.referenceLists()} at every
     * site that binds the codetables. Every other answer is this provider's.
     *
     * @param aReferenceLists
     *            the store's reference lists (possibly not seeded, or a newer build's part)
     * @return a provider that also answers {@link #getReferenceTerms}
     */
    public MetadataLibraryProvider withReferenceLists(
            net.cumba.cdisc.metadata.store.StoredReferenceLists aReferenceLists)
    {
        return new MetadataLibraryProvider(library, standardName, standardVersion, libraryFailed,
                view, tier1Source, codetables, headCtPackageId, unavailableCause, cdashModel,
                Objects.requireNonNull(aReferenceLists, "referenceLists"));
    }


    /**
     * ISO-D7 / ISO-D8: the codes of a list the bound store ships, or the reason none can be served
     * — the store holds no list of that id (re-seed), or a newer build wrote the part (upgrade). A
     * provider not built over a store ({@link #withReferenceLists} never called) serves none.
     */
    @Override
    public net.cumba.corej.core.exec.ReferenceTermsAnswer getReferenceTerms(String aList)
    {
        net.cumba.cdisc.metadata.store.StoredReferenceLists lists = referenceLists;
        if (lists == null)
        {
            return net.cumba.corej.core.exec.ReferenceTermsAnswer.NO_STORE;
        }
        if (lists.state() == net.cumba.cdisc.metadata.store.ReferenceListState.FROM_NEWER_READER)
        {
            return net.cumba.corej.core.exec.ReferenceTermsAnswer.unservable(
                    "the metadata store's reference lists were written by a newer build (revision "
                            + lists.revision() + "): upgrade this tool");
        }
        List<String> codes = lists.codes(aList);
        return codes.isEmpty()
                ? net.cumba.corej.core.exec.ReferenceTermsAnswer
                        .unservable("the metadata store holds no reference list " + aList
                                + "; re-seed the metadata store with this build")
                : net.cumba.corej.core.exec.ReferenceTermsAnswer.served(codes);
    }


    /** G-513 (EP-D1): the bound CDASH Model; {@code CdashModel.NONE} unless one was bound. */
    @Override
    public net.cumba.corej.core.exec.CdashModel cdashModel()
    {
        return cdashModel;
    }


    /**
     * G-350 (ENG-D16, ENG-D23): the codetable answer of the bound store — see
     * {@link CodetableResolver}. A provider not built over a store ({@link #withCodetables} never
     * called) cannot serve one.
     */
    @Override
    public net.cumba.corej.core.exec.CodetableAnswer getCodetableTerms(String aCodetable,
            String aDomain, List<String> aKeyVariables,
            net.cumba.cdisc.metadata.store.CodetableRole aRole)
    {
        if (codetableResolver == null)
        {
            return net.cumba.corej.core.exec.CodetableAnswer.NO_STORE;
        }
        return codetableResolver.answer(aCodetable, aDomain, aKeyVariables, aRole);
    }


    /**
     * A provider over a bound store ({@code StandardsMetadata.bind}): {@code aLibrary} is the
     * datatable-typed view of the same products, {@code aView} the store's answers. The standard
     * and version are the view's.
     *
     * @param aLibrary
     *            the metadata library the per-table queries read
     * @param aView
     *            the bound standards view
     */
    public static MetadataLibraryProvider overStore(IMetadataLibrary aLibrary,
            StoreStandardsView aView)
    {
        return new MetadataLibraryProvider(aLibrary, aView.standard(), aView.version(), false,
                aView, Source.STORE);
    }


    /**
     * Builds a provider whose class-hierarchy accessors signal "library not available" while still
     * delegating non-class-hierarchy queries to the underlying {@code aLibrary}. The {@code aCause}
     * is logged once at WARN with the runtime entry point's surrounding context.
     */
    public static MetadataLibraryProvider degraded(IMetadataLibrary aLibrary, Throwable aCause)
    {
        return degraded(aLibrary, aCause, null);
    }


    /**
     * {@link #degraded(IMetadataLibrary, Throwable)} naming its cause (E9 T2 review L1): the R2 run
     * with no metadata store configured at all says so — <em>"no metadata store is configured"</em>
     * — in every skipped rule's reason and the report's {@code Library_Metadata_Basis}, as
     * {@link #notServed} names its own; {@code null} keeps the generic clause
     * ({@code LibraryAnswerability.LIBRARY_NOT_CONSULTED}: a configured store that cannot be opened
     * or lacks the product).
     *
     * @param aLibrary
     *            the study's metadata library (its data-level answers stay available)
     * @param aCause
     *            what the log line reports
     * @param aNamedCause
     *            the cause clause the SKIP reasons quote, or {@code null} for the generic one
     * @return the degraded provider
     */
    public static MetadataLibraryProvider degraded(IMetadataLibrary aLibrary, Throwable aCause,
            @Nullable String aNamedCause)
    {
        // CE-D1 (PLAN-corej-engine-cdash-metadata): the cause leads; "product fetch failed" named
        // the network fetch that cache P4 cut, which no run performs any more.
        LOGGER.log(System.Logger.Level.WARNING,
                "The CDISC Library metadata is not available for this run; library-dependent "
                        + "rules SKIP. Cause: {0}",
                aCause != null ? String.valueOf(aCause) : "<null>");
        return new MetadataLibraryProvider(aLibrary, null, null, true, null, Source.DECLARED, null,
                null, aNamedCause);
    }


    /**
     * {@code PLAN-corej-engine-cdash-metadata} CE-D1 / E-4 — the provider of a run whose standard
     * the metadata store <b>never</b> serves (an {@code UNKNOWN}-kind run: a sponsor standard, a
     * TIG package selection): degraded exactly as {@link #degraded} — the library-dependent answers
     * SKIP, the data-level ones are the study library's — but its cause is named: <em>"standard
     * {@code <std> <ver>} is not served by the metadata store"</em>
     * ({@link #libraryUnavailableCause()}), in the log line, every skipped rule's reason and the
     * report's {@code Library_Metadata_Basis}.
     *
     * <p>
     * Until this factory such a run got the plain study-only provider, which answered
     * {@code required_variables()} / {@code expected_variables()} /
     * {@code get_column_order_from_library()} from the study's own metadata or the empty set,
     * without a SKIP (catalog probe E2, {@code COREJ-CDASH-9907} / {@code 9908}).
     * </p>
     *
     * @param aLibrary
     *            the study's metadata library (its data-level answers stay available)
     * @param aStandard
     *            the run's standard, e.g. {@code cdashig}
     * @param aVersion
     *            its version, e.g. {@code 2-3}; blank when the run names none
     * @return the degraded provider naming its cause
     */
    public static MetadataLibraryProvider notServed(IMetadataLibrary aLibrary,
            @Nullable String aStandard, @Nullable String aVersion)
    {
        String named = ((aStandard == null ? "" : aStandard) + " "
                + (aVersion == null ? "" : aVersion)).strip();
        if (named.isEmpty())
        {
            named = "(none)";
        }
        String cause = "standard " + named + " is not served by the metadata store";
        LOGGER.log(System.Logger.Level.WARNING,
                "Standard {0} is not served by the metadata store; library-dependent rules SKIP.",
                named);
        return new MetadataLibraryProvider(aLibrary, null, null, true, null, Source.DECLARED, null,
                null, cause);
    }

    // ------------------------------------------------------------------
    // Standard context
    // ------------------------------------------------------------------


    @Override
    public @Nullable String getStandard()
    {
        if (standardName != null)
        {
            return standardName;
        }
        return metaString(library, MetadataKeys.STANDARD_NAME).orElse(null);
    }


    /**
     * The standard version this provider was configured with (the product-aware factories'
     * {@code aStandardVersion}), else the library's {@link MetadataKeys#STANDARD_VERSION} meta key,
     * else {@code null}.
     *
     * <p>
     * An interface member again since {@code PLAN-engine-tig-standard-runs} P2 (it was retired with
     * PLAN-retire-dead-multi-match-lookup U5, D-A3, 2026-09-25): a TIG provider's version carries
     * its leg ({@code <v>/<leg>}), which the family readers below the kind read
     * ({@link net.cumba.corej.core.exec.TigLegs#familyOf}).
     * </p>
     */
    @Override
    public @Nullable String getVersion()
    {
        if (standardVersion != null)
        {
            return standardVersion;
        }
        return metaString(library, MetadataKeys.STANDARD_VERSION).orElse(null);
    }


    @Override
    public @Nullable String getDefineVersion()
    {
        return metaString(library, IMetadataLibrary.META_KEY_DEFINE_VERSION).orElse(null);
    }


    /**
     * Fix #369 — {@code true} for a provider built by
     * {@link #degraded(IMetadataLibrary, Throwable)}, i.e. one whose CDISC Library product fetch
     * threw. The provider itself keeps answering truthfully from its study library; it is the
     * retired executor's {@code evalLibrary} that decided a non-library source is not an admissible
     * basis for a library-citing rule.
     */
    @Override
    public boolean isLibraryUnavailable()
    {
        return libraryFailed;
    }


    /**
     * CE-D1 — the named cause of a {@link #notServed} provider, or of a {@link #degraded} one built
     * with a named cause (no metadata store configured, E9 T2 review L1); {@code null} for every
     * other one (the generic clause, {@code LibraryAnswerability.LIBRARY_NOT_CONSULTED}).
     */
    @Override
    public @Nullable String libraryUnavailableCause()
    {
        return libraryFailed ? unavailableCause : null;
    }


    @Override
    public List<String> getRequiredVariables(String aDomain)
    {
        if (hasCdashProduct())
        {
            // CE-Q1: refused — CDASHIG states no Req core; the list functions ask
            // libraryReadRefusal(CORE_OBLIGATIONS) first and SKIP, so this empty list is never a
            // rule's answer (C-8b)
            return List.of();
        }
        if (!hasSdtmProduct())
        {
            return columnNamesWhere(aDomain, col -> "Req".equals(coreOf(col)));
        }
        return store().requiredVariables(aDomain, this::librarySniffClass);
    }


    @Override
    public List<String> getExpectedVariables(String aDomain)
    {
        if (hasCdashProduct())
        {
            // CE-Q1: refused, as getRequiredVariables
            return List.of();
        }
        if (!hasSdtmProduct())
        {
            return columnNamesWhere(aDomain, col ->
            {
                String core = coreOf(col);
                return "Req".equals(core) || "Exp".equals(core);
            });
        }
        return store().expectedVariables(aDomain, this::librarySniffClass);
    }


    @Override
    public List<String> getColumnOrder(String aDomain)
    {
        // CE-D3 / look L8: the CDASH arm is tested BEFORE the SDTM arm, so a CDASH view never
        // reaches an SDTM walk (and a planted CDASH arm on an SDTM view takes effect)
        if (hasCdashProduct())
        {
            return cdashFieldTable(aDomain).map(CdashDomain::fieldNames).orElse(List.of());
        }
        if (!hasSdtmProduct())
        {
            return columnsOf(aDomain).stream().map(IColumnMetadata::getName).toList();
        }
        // Domain-string entry point: no dataset, so the library-view sniff (CDW-D2 (b)).
        return namesOf(store().standardVariables(aDomain, this::librarySniffClass));
    }


    /**
     * CE-Q1 — the IG's fields of {@code aDomain} whose core is one of {@code aCores}, verbatim, in
     * the IG's order, not intersected with any dataset: a CDASH IG's field table ({@code HR} /
     * {@code R/C} / {@code O}), an SDTM-family IG's merged IG + model list ({@code Req} /
     * {@code Exp} / {@code Perm}), else the library's own columns.
     */
    @Override
    public List<String> getColumnOrderOfCores(String aDomain, Set<String> aCores)
    {
        if (hasCdashProduct())
        {
            List<String> out = new ArrayList<>();
            cdashFieldTable(aDomain).ifPresent(d -> d.fields().forEach(f ->
            {
                if (hasCore(aCores, f.core()))
                {
                    out.add(Objects.requireNonNull(f.name(), "a CdashDomain field is named"));
                }
            }));
            return List.copyOf(out);
        }
        if (!hasSdtmProduct())
        {
            return columnNamesWhere(aDomain, col -> hasCore(aCores, coreOf(col)));
        }
        List<String> out = new ArrayList<>();
        for (StandardVariable v : store().standardVariables(aDomain, this::librarySniffClass))
        {
            if (hasCore(aCores, v.attributes().get("core")))
            {
                out.add(v.name());
            }
        }
        return List.copyOf(out);
    }


    /**
     * {@code PLAN-corej-engine-cdash-metadata} C-8b — the per-call refusals of a CDASH provider
     * (every other provider refuses nothing here; a failed one SKIPs provider-wide through
     * {@link #isLibraryUnavailable()}):
     * <ul>
     * <li>{@link LibraryRead#CORE_OBLIGATIONS} — CDASHIG states no {@code Req} / {@code Exp} core
     * (CE-Q1, catalog {@code Q361});</li>
     * <li>{@link LibraryRead#DOMAIN_FIELDS} — a domain the IG publishes no domain-level field table
     * for (its fields exist only in scenarios: CDASHIG 2.3's DM, DS, EG, GF, LB, MB, MI, MS, PC,
     * PE, SA), a domain with neither a field table nor a scenario (CDASHIG 1.1.1's CO) and a domain
     * the IG does not define (a CDASH run binds no model to walk);</li>
     * <li>{@link LibraryRead#MODEL} — a CDASH run binds no SDTM model (CE-D3).</li>
     * </ul>
     */
    @Override
    public @Nullable String libraryReadRefusal(LibraryRead aRead, String aDomain)
    {
        if (!hasCdashProduct())
        {
            return null;
        }
        String ig = cdashIgName();
        return switch (aRead)
        {
        case CORE_OBLIGATIONS -> ig + " states no Req / Exp core (its cores are HR, R/C and O), so"
                + " required_variables() / expected_variables() have no answer on a CDASH run;"
                + " get_column_order_from_library(core=[...]) lists the IG's fields by its own core";
        case DOMAIN_FIELDS ->
        {
            Optional<CdashDomain> domain = store().cdashDomain(aDomain);
            if (domain.isEmpty())
            {
                yield ig + " defines no domain " + aDomain
                        + ", and a CDASH run reads no model to walk";
            }
            if (domain.get().hasFieldTable())
            {
                yield null;
            }
            // E9 T2 review L4: a domain with no scenario either (CDASHIG 1.1.1's CO) has no field
            // anywhere — never send the author to a scenario that does not exist
            yield domain.get().scenarios().isEmpty()
                    ? ig + " publishes no field for " + domain.get().code()
                            + ": neither a domain-level field table nor a scenario"
                    : ig + " publishes no domain-level field table for " + domain.get().code()
                            + " (its fields exist only in scenarios), and the dataset is placed in"
                            + " no scenario";
        }
        case MODEL -> ig + " binds no SDTM model, so a model walk has no answer on a CDASH run";
        };
    }


    /**
     * {@code PLAN-corej-engine-cdash-scenarios} DS-D14 — the placed refusal: a scenario-only
     * domain's field list answers from the dataset's one placed scenario, so the
     * {@link LibraryRead#DOMAIN_FIELDS} refusal lifts; placed in two or more of its scenarios (a DM
     * carrying both birth-date forms), the read SKIPs naming them. Every other read refuses as the
     * unplaced form does.
     */
    @Override
    public @Nullable String libraryReadRefusal(LibraryRead aRead, String aDomain,
            net.cumba.corej.core.exec.CdashPlacement aPlacement)
    {
        if (aRead == LibraryRead.DOMAIN_FIELDS && hasCdashProduct()
                && aPlacement.domain().equalsIgnoreCase(aDomain.strip()))
        {
            if (placedScenarioTable(aDomain, aPlacement).isPresent())
            {
                return null;
            }
            Optional<CdashDomain> domain = store().cdashDomain(aDomain);
            if (domain.isPresent() && !domain.get().hasFieldTable()
                    && aPlacement.placed().size() > 1)
            {
                return cdashIgName() + " publishes no domain-level field table for "
                        + domain.get().code() + ", and the dataset is placed in "
                        + aPlacement.placed().size() + " of its scenarios ("
                        + aPlacement.placed().stream()
                                .map(net.cumba.corej.core.exec.CdashScenarioRoster.Scenario::name)
                                .toList()
                        + "), so its field list is ambiguous; declare one (CLI --cdash-scenario,"
                        + " REST cdashScenarios, data browser \"CDASH Scenarios\", .cdt"
                        + " cdash_scenario=)";
            }
        }
        return libraryReadRefusal(aRead, aDomain);
    }


    /** DS-D14 — a scenario-only domain's order is its one placed scenario's. */
    @Override
    public List<String> getColumnOrder(String aDomain,
            net.cumba.corej.core.exec.CdashPlacement aPlacement)
    {
        Optional<IDataTableMetadata> placed = placedScenarioTable(aDomain, aPlacement);
        return placed.isPresent()
                ? placed.get().getColumns().stream().map(IColumnMetadata::getName).toList()
                : getColumnOrder(aDomain);
    }


    /** DS-D14 — a scenario-only domain's fields by core are its one placed scenario's. */
    @Override
    public List<String> getColumnOrderOfCores(String aDomain, Set<String> aCores,
            net.cumba.corej.core.exec.CdashPlacement aPlacement)
    {
        Optional<IDataTableMetadata> placed = placedScenarioTable(aDomain, aPlacement);
        if (placed.isEmpty())
        {
            return getColumnOrderOfCores(aDomain, aCores);
        }
        List<String> out = new ArrayList<>();
        for (IColumnMetadata c : placed.get().getColumns())
        {
            if (hasCore(aCores, c.getCore()))
            {
                out.add(c.getName());
            }
        }
        return List.copyOf(out);
    }


    /**
     * DS-D14 — a scenario-only domain's variable answers from its one placed scenario's field (the
     * same column map as a domain field: core, label, type, codelist and its extensibility).
     */
    @Override
    public Map<String, String> getVariableMetadata(String aDomain, String aVariable,
            net.cumba.corej.core.exec.CdashPlacement aPlacement)
    {
        Optional<IDataTableMetadata> placed = placedScenarioTable(aDomain, aPlacement);
        if (placed.isEmpty())
        {
            return getVariableMetadata(aDomain, aVariable);
        }
        for (IColumnMetadata c : placed.get().getColumns())
        {
            // a column name, matched ignoring letter case (register CIT 1), as findColumn does
            if (c.getName().equalsIgnoreCase(aVariable))
            {
                return columnToMap(c);
            }
        }
        return Map.of();
    }


    /**
     * The field table of the dataset's one placed scenario when {@code aDomain} is a scenario-only
     * domain of the bound CDASH IG (DS-D14); empty otherwise — a domain with a field table keeps
     * it, an unplaced or ambiguously placed dataset gets none. The study library built the tables
     * ({@code CdiscLibraryMetadataLibrary.getCdashScenarioTable}); a CDASH provider is built over
     * one by {@code StoreMetadataProviderFactory.forCdash}.
     */
    private Optional<IDataTableMetadata> placedScenarioTable(String aDomain,
            net.cumba.corej.core.exec.CdashPlacement aPlacement)
    {
        if (!hasCdashProduct() || aPlacement.placed().size() != 1
                || !aPlacement.domain().equalsIgnoreCase(aDomain.strip()))
        {
            return Optional.empty();
        }
        Optional<CdashDomain> domain = store().cdashDomain(aDomain);
        if (domain.isEmpty() || domain.get().hasFieldTable()
                || !(library instanceof net.cumba.datatable.study.CdiscLibraryMetadataLibrary cdash))
        {
            return Optional.empty();
        }
        return cdash.getCdashScenarioTable(aDomain, aPlacement.placed().getFirst().name());
    }


    /**
     * Whether {@code aCore} is one of {@code aCores} — {@code false} for a field without a core (an
     * immutable {@code Set}'s {@code contains(null)} throws).
     */
    private static boolean hasCore(Set<String> aCores, @Nullable String aCore)
    {
        return aCore != null && aCores.contains(aCore);
    }


    /**
     * DS-D3 — the bound CDASH IG's scenario roster, built once per provider from the CDASH-mode
     * view's domains (immutable, shared by every dataset of the run);
     * {@link net.cumba.corej.core.exec.CdashScenarioRoster#NONE} on every other provider.
     */
    @Override
    public net.cumba.corej.core.exec.CdashScenarioRoster cdashScenarioRoster()
    {
        if (!hasCdashProduct())
        {
            return net.cumba.corej.core.exec.CdashScenarioRoster.NONE;
        }
        net.cumba.corej.core.exec.CdashScenarioRoster r = roster;
        if (r == null)
        {
            r = net.cumba.corej.core.exec.CdashScenarioRoster.of(cdashIgName(),
                    store().cdashDomains());
            roster = r;
        }
        return r;
    }


    /**
     * {@code CDASHIG <version>} of the bound CDASH view, for a refusal's reason; a TIG CDASH leg
     * names its stored product ({@code CDASH for TIG v1.0}), never {@code CDASHIG 1-0/cdash}
     * ({@code PLAN-engine-tig-standard-runs} X-19).
     */
    private String cdashIgName()
    {
        String version = store().version();
        StoredProduct product = store().cdashProduct();
        if (net.cumba.corej.core.exec.TigLegs.isTig(store().standard()) && product != null
                && product.name() != null && !product.name().isBlank())
        {
            return product.name();
        }
        return "CDASHIG" + (version == null || version.isBlank() ? "" : " " + version);
    }


    /** The bound CDASH IG's domain when it has a domain-level field table, else empty. */
    private Optional<CdashDomain> cdashFieldTable(String aDomain)
    {
        return store().cdashDomain(aDomain).filter(CdashDomain::hasFieldTable);
    }


    @Override
    public boolean supportsStructureKeyedVariables()
    {
        return hasAdamProduct();
    }


    /** The declared ADaM products' cache keys, in precedence order (provenance for logs). */
    @Override
    public List<String> declaredStructureKeyedProducts()
    {
        return view == null ? List.of() : view.structureKeyedProducts();
    }


    /**
     * Ruling 2 — the governing chain's {@code Req} names for {@code aStructureToken} (the store's
     * {@link StandardsView#requiredForStructure}); {@code null} without a declared ADaM product.
     */
    @Override
    public @Nullable List<String> getRequiredVariablesForStructure(String aStructureToken,
            List<String> aSubclassTokens)
    {
        if (!hasAdamProduct() || aStructureToken == null)
        {
            return null;
        }
        return store().requiredForStructure(aStructureToken, aSubclassTokens);
    }


    @Override
    public @Nullable List<String> getExpectedVariablesForStructure(String aStructureToken,
            List<String> aSubclassTokens)
    {
        // ADaM has no `Exp` core value at all (Req / Cond / Perm), so this is deliberately the
        // same predicate as the Required accessor rather than a widened one. See
        // MetadataProvider#getExpectedVariablesForStructure.
        if (!hasAdamProduct() || aStructureToken == null)
        {
            return null;
        }
        return store().expectedForStructure(aStructureToken, aSubclassTokens);
    }


    /** True when at least one ADaM product is declared and the library has not failed. */
    private boolean hasAdamProduct()
    {
        return !libraryFailed && view != null && view.hasAdamProducts();
    }


    /** True when an SDTM IG product is configured and the library has not failed. */
    private boolean hasSdtmProduct()
    {
        return !libraryFailed && view != null && view.hasSdtmProduct();
    }


    /**
     * True when a CDASH IG is bound ({@code PLAN-corej-engine-cdash-metadata} CE-D3: the CDASH mode
     * of the view) and the library has not failed. Every CDASH arm is tested before the SDTM arm at
     * its site (look L8).
     */
    private boolean hasCdashProduct()
    {
        return !libraryFailed && view != null && view.hasCdashProduct();
    }


    /**
     * The bound view; every caller checks {@link #hasSdtmProduct} / {@link #hasAdamProduct} first.
     */
    private StoreStandardsView store()
    {
        return Objects.requireNonNull(view, "callers check the bound store first");
    }


    /**
     * The class of a domain the run's IG does not define, without a dataset in hand: the
     * library-view sniff ({@link #customDomainClass} with no dataset).
     */
    private @Nullable String librarySniffClass(String aDomain)
    {
        return customDomainClass(aDomain, null);
    }


    /** The class of a domain the run's IG does not define, with the dataset in hand. */
    private Function<String, @Nullable String> igAbsentClass(DatasetInHand aActual)
    {
        return domain -> customDomainClass(domain, aActual);
    }


    /** The ADaM walk of {@code aDomain}, its class and subclasses read from the wrapped library. */
    private List<StandardVariable> adamVariables(String aDomain)
    {
        return store().adamVariables(aDomain,
                d -> library.getDataTable(d).map(IDataTableMetadata::getClassName).orElse(null),
                this::getDeclaredSubClasses);
    }


    /**
     * EC-13 — the union of variable NAMES across every dataset the loaded SDTM IG product defines
     * (the store's {@link StandardsView#standardVariableNames}).
     *
     * @return the order-preserving union, or {@code null} when the library failed to load or no
     *         SDTM IG product is configured (⇒ the {@code variable_names} operation SKIPs the rule)
     */
    @Override
    public @Nullable List<String> getStandardVariableNames()
    {
        return libraryFailed || view == null ? null : view.standardVariableNames();
    }


    /**
     * <b>R11</b> — every published occurrence of a variable NAME across this provider's SDTM
     * product, scanned domain by domain.
     *
     * <p>
     * ⚑ <b>Bounded and data-free.</b> The scan walks only this product's own published domains (63
     * for SDTMIG 3.4) and reads no study data, which is the whole point: carry-over checking works
     * against the Library alone, where before it needed the SDTM datasets to be supplied.
     * </p>
     *
     * <p>
     * ⛔ Returns label and {@code simpleDatatype} only — the Library publishes no format and no
     * length (see {@link PublishedVariable}). Empty when the name is published nowhere, which is
     * the <b>not-applicable</b> case: measured, only 10 of 332 {@code adamig-1-3} variables have
     * any SDTM counterpart at all.
     * </p>
     */
    @Override
    public List<PublishedVariable> getPublishedVariablesByName(String variableName)
    {
        if (libraryFailed || variableName == null || variableName.isEmpty())
        {
            return List.of();
        }
        List<String> domains = getStandardDatasetNames();
        if (domains == null || domains.isEmpty())
        {
            return List.of();
        }
        List<PublishedVariable> out = new ArrayList<>();
        for (String domain : domains)
        {
            Map<String, String> meta = getVariableMetadata(domain, variableName);
            if (meta != null && !meta.isEmpty())
            {
                out.add(new PublishedVariable(meta.get("label"), meta.get("simpleDatatype")));
            }
        }
        return List.copyOf(out);
    }


    /**
     * EC-14 layer (i) — the canonical union of standard dataset (domain) NAMES of the IG and model
     * products (the store's {@link StandardsView#standardDatasetNames}).
     *
     * @return the order-preserving union, or {@code null} when the library failed to load or no
     *         SDTM IG product is configured (⇒ the {@code standard_domains} operation SKIPs the
     *         rule)
     */
    @Override
    public @Nullable List<String> getStandardDatasetNames()
    {
        return libraryFailed || view == null ? null : view.standardDatasetNames();
    }


    /**
     * Fix #42 Phase 2 — the class-aware allowed-variables resolver (Python's
     * {@code get_variables_metadata_from_standard_model}), algorithm A of the store's ladder
     * ({@link StandardsView#modelVariables}); for a domain the run's IG does not define, the class
     * is the scope matcher's over the dataset in hand ({@link ScopeClassLadder#classOf}).
     *
     * @return ordered, deduplicated allowed-variable names; empty list when the class is unknown;
     *         {@code null} when the library failed to load or no product is configured.
     */
    @Override
    public @Nullable List<String> getStandardModelVariables(IDataTable aTable,
            DatasetResolver aResolver)
    {
        if (libraryFailed)
        {
            return null;
        }
        if (view == null || (!view.hasSdtmProduct() && !view.hasAdamProducts()))
        {
            // No product access — caller falls back / treats as library-not-available.
            return null;
        }
        if (aTable == null)
        {
            return null;
        }
        // Fix #59: resolve via the CDISC domain code (DOMAIN-column-first), not the file/
        // member name (the allowed-variables-on-LBHE bug, the FDA-SD0058 / CDISC-CG0013 shape).
        String domain = CdiscDomainResolver.cdiscDomainOf(aTable);
        if (domain == null || domain.isEmpty())
        {
            return List.of();
        }
        if (view.hasSdtmProduct())
        {
            return namesOf(view.modelVariables(domain,
                    igAbsentClass(DatasetInHand.of(aTable, aResolver))));
        }
        // ADaM path
        return namesOf(adamVariables(domain));
    }


    @Override
    public @Nullable List<Map<String, String>> getStandardModelVariablesDetailed(IDataTable aTable,
            DatasetResolver aResolver)
    {
        // Same dispatch + degraded-mode handling as getStandardModelVariables; differs only in
        // the projection at the end.
        if (libraryFailed)
        {
            return null;
        }
        if (view == null || (!view.hasSdtmProduct() && !view.hasAdamProducts()))
        {
            return null;
        }
        // (no aTable == null arm: the parameter is not @Nullable and every caller passes the
        // evaluated dataset, CJ-2 C120)
        String domain = CdiscDomainResolver.cdiscDomainOf(aTable);
        if (domain == null || domain.isEmpty())
        {
            return List.of();
        }
        if (view.hasSdtmProduct())
        {
            return attributeMapsOf(view.modelVariables(domain,
                    igAbsentClass(DatasetInHand.of(aTable, aResolver))));
        }
        return attributeMapsOf(adamVariables(domain));
    }


    /**
     * EC-85 — the algorithm-A walk for an explicitly named observation class. {@code null} is
     * library-not-available: a failed or product-less library, the ADaM-only path (D-4), or a class
     * the loaded model does not carry / carries empty — so the caller SKIPs the rule.
     */
    @Override
    public @Nullable List<Map<String, String>> getStandardModelVariablesForClass(IDataTable aTable,
            DatasetResolver aResolver, String aModelClass)
    {
        if (!hasSdtmProduct() || aTable == null || aModelClass == null)
        {
            return null;
        }
        String domain = CdiscDomainResolver.cdiscDomainOf(aTable);
        if (domain == null || domain.isEmpty())
        {
            return List.of();
        }
        // The class is the caller's, so the dataset's columns never reach the class step.
        List<StandardVariable> resolved = store().modelVariablesForClass(domain, aModelClass);
        return resolved.isEmpty() ? null : attributeMapsOf(resolved);
    }


    @Override
    public @Nullable List<Map<String, String>> getStandardVariablesDetailed(IDataTable aTable,
            DatasetResolver aResolver)
    {
        // Algorithm B (IG-base + Model-merge) detailed accessor. Same guards / domain-resolution
        // as getStandardModelVariablesDetailed.
        if (libraryFailed)
        {
            return null;
        }
        if (view == null || (!view.hasSdtmProduct() && !view.hasAdamProducts()))
        {
            return null;
        }
        if (aTable == null)
        {
            return null;
        }
        String domain = CdiscDomainResolver.cdiscDomainOf(aTable);
        if (domain == null || domain.isEmpty())
        {
            return List.of();
        }
        if (view.hasSdtmProduct())
        {
            return attributeMapsOf(view.standardVariables(domain,
                    igAbsentClass(DatasetInHand.of(aTable, aResolver))));
        }
        return attributeMapsOf(adamVariables(domain));
    }

    /**
     * {@code PLAN-custom-domain-model-walk} S2 — the dataset a walk is asked about, and the
     * resolver the walk was given: what {@link ScopeClassLadder#classOf} needs to classify it
     * exactly as the scope matcher does (its member name, its own columns, and — for an
     * {@code AP--} dataset — its parent domain). Passed explicitly by the three table-taking entry
     * points ({@link #getStandardModelVariables}, {@link #getStandardModelVariablesDetailed},
     * {@link #getStandardVariablesDetailed}); never provider state, because rules run in parallel
     * on one provider. {@code null} everywhere else — the domain-string entry points
     * ({@link #getColumnOrder}, the required/expected lookups, {@link #getVariableMetadata}) have
     * no dataset, and the forced-class walk does not classify.
     *
     * @param table
     *            the loaded dataset
     * @param resolver
     *            resolves an {@code AP--} dataset's parent (a {@code null} resolver the caller
     *            passed resolves nothing)
     */
    private record DatasetInHand(IDataTable table, DatasetResolver resolver)
    {

        static DatasetInHand of(IDataTable aTable, @Nullable DatasetResolver aResolver)
        {
            return new DatasetInHand(aTable, aResolver != null ? aResolver : _ -> null);
        }
    }

    /**
     * {@code PLAN-custom-domain-model-walk} S1 — step 2 of both SDTM walks for a domain the run's
     * IG does not define. With the dataset in hand the class is <b>exactly the scope matcher's</b>
     * ({@link ScopeClassLadder#classOf}: the {@link #getDatasetClass(String, String, Set)} ladder
     * over the dataset's own columns, then the {@code AP--} inheritance from the parent domain):
     * the class the scope matcher gives a rule's dataset is the class its walk walks, with no
     * exception. ⚑ The <i>"an {@code AP--} dataset whose parent is absent is placed nowhere by
     * either"</i> half of {@code CDW-D3} (b) is superseded by {@code G-610}
     * (PLAN-corej-engine-coverage-gaps EG-D1, 2026-11-14): such a dataset — and one whose split
     * parent cannot be unioned (EG-C2) — is placed by its parent's <b>code</b>, by both alike.
     * Before this the branch sniffed the provider's metadata library, which on every production
     * path is the IG product's own table view — it has no table for an IG-absent domain, so the
     * class was {@code null} and both walks answered {@code []}.
     *
     * <p>
     * Without a dataset (the domain-string entry points) the library-view sniff is kept verbatim.
     * </p>
     *
     * <p>
     * ⚠ With the dataset in hand the ladder is keyed by the dataset's own CDISC domain code
     * ({@link CdiscDomainResolver#cdiscDomainOf}) — exactly the code the scope matcher classifies
     * by ({@code LibraryValidator}) — never by {@code aOriginalDomain}. The table-taking walks pass
     * that very code as {@code aOriginalDomain}, but the LIBRARY read's last tier
     * ({@link #getIgAbsentVariableMetadata}) passes its domain tier's key, which re-adds an
     * {@code AP} prefix the {@code DOMAIN} cell lacks (member {@code APXX}, {@code DOMAIN XX}) so
     * the associated-persons identifiers resolve. Keying the class by that key classified such a
     * split member by its parent instead of by its own columns, and placed it nowhere where scope
     * placed it ({@code PLAN-library-var-custom-domains} review round 1, P1).
     * </p>
     *
     * @param aOriginalDomain
     *            the domain the walk substitutes {@code --} with and canonicalises; the class key
     *            only without a dataset (the library-view sniff)
     * @return the class, or {@code null} when nothing places the dataset (a sniffer miss, or an
     *         {@code AP--} dataset whose parent's code places nothing either: the walks answer
     *         {@code []}, as the class-scoped rules are rejected by scope — {@code CDW-D3} (b) as
     *         narrowed by {@code G-610})
     */
    private @Nullable String customDomainClass(String aOriginalDomain,
            @Nullable DatasetInHand aActual)
    {
        if (aActual == null)
        {
            IDataTableMetadata meta = library.getDataTable(aOriginalDomain).orElse(null);
            return meta == null ? null : HeadFactsOf.detectClass(meta, aOriginalDomain);
        }
        IDataTable table = aActual.table();
        return ScopeClassLadder.classOf(this, table.getMetaData().getName(),
                CdiscDomainResolver.cdiscDomainOf(table), table, aActual.resolver());
    }


    /** The canonical CDISC name behind a derived dataset name (Fix #373), the ladder's step 1. */
    private static String canonicalSdtmDomain(String aOriginalDomain)
    {
        return SdtmDomainCanonicalisation.of(aOriginalDomain).effectiveDomain();
    }


    /**
     * F-corej-L2-06 — the SDTM domain-canonicalisation ladder, the store's
     * {@link SdtmDomainCanonicalisation#of}. Package-visible so the ladder is pinned by a
     * table-driven test.
     */
    static SdtmDomainCanonicalisation canonicaliseSdtmDomain(String aOriginalDomain)
    {
        return SdtmDomainCanonicalisation.of(aOriginalDomain);
    }


    /** Projects a list of resolved variables to a list of names. */
    private static List<String> namesOf(List<StandardVariable> aResolved)
    {
        List<String> out = new ArrayList<>(aResolved.size());
        for (StandardVariable v : aResolved)
        {
            out.add(v.name());
        }
        return Collections.unmodifiableList(out);
    }


    /** Projects a list of resolved variables to a list of attribute maps (Python-shaped). */
    private static List<Map<String, String>> attributeMapsOf(List<StandardVariable> aResolved)
    {
        List<Map<String, String>> out = new ArrayList<>(aResolved.size());
        for (StandardVariable v : aResolved)
        {
            out.add(v.toAttributeMap());
        }
        return Collections.unmodifiableList(out);
    }


    /**
     * Resolves the dataset's observation class. Precedence (Fix #55):
     *
     * <ol>
     * <li><b>Define-XML / study class.</b> When {@link IMetadataLibrary#getDataTable(String)}
     * returns a table whose {@link IDataTableMetadata#getClassName()} is non-null and non-empty,
     * that wins (Define-XML may override the standard's class assignment).</li>
     * <li><b>Product reverse-walk.</b> When a {@link StoredProduct} is configured, scan its classes
     * / data structures for one that owns a dataset whose name matches.</li>
     * <li><b>Custom-domain sniffer.</b> Fix #41 hooks in here. Until the sniffer ships, this tier
     * returns {@code null}.</li>
     * </ol>
     *
     * @return the class name, or {@code null} when none of the tiers can resolve it.
     */
    @Override
    public @Nullable String getDatasetClass(String aDomain)
    {
        // Single-arg form: caller has only one identifier — use it for every tier. Equivalent to
        // the historical (pre-Fix-#60) behaviour, but routed through the 2-arg implementation so
        // there is one resolver body. Callers with split-dataset awareness should prefer
        // {@link #getDatasetClass(String, String)}.
        return getDatasetClass(aDomain, aDomain);
    }


    /**
     * Fix #119: the dataset's declared study-metadata class (the Define-XML {@code def:Class} value
     * via {@link IDataTableMetadata#getClassName()}) — verbatim, no product walk, no curated
     * fallback, no heuristics. {@code null} when the study metadata declares nothing. Review
     * finding 3: reads the {@link #declaredSourceLibrary() undecorated study library} so a
     * standards-library class supplied by enrichment never masquerades as a declared define class.
     * (The {@code EnrichedMetadataLibrary} overlay itself was retired by cache P4 with the CDISC
     * Library API path — the store-built libraries never wrap.)
     */
    @Override
    public @Nullable String getDeclaredDatasetClass(String aDatasetName)
    {
        return declaredSourceLibrary().getDataTable(aDatasetName)
                .map(IDataTableMetadata::getClassName).filter(c -> !c.isEmpty()).orElse(null);
    }


    /**
     * Fix #119: the dataset's declared Define-XML 2.1 {@code <def:SubClass>} names via
     * {@link IDataTableMetadata#getSubClassNames()}; empty when the study metadata declares none.
     */
    @Override
    public List<String> getDeclaredSubClasses(String aDatasetName)
    {
        return declaredSourceLibrary().getDataTable(aDatasetName)
                .map(IDataTableMetadata::getSubClassNames).orElse(List.of());
    }


    /**
     * The library to consult for <em>declared</em> study-metadata values. Historically this
     * unwrapped an {@code EnrichedMetadataLibrary} overlay to its primary; since cache P4 retired
     * the overlay with the API path, the library itself is always the declared source. The seam
     * stays so the read sites keep naming the intent.
     */
    private IMetadataLibrary declaredSourceLibrary()
    {
        return library;
    }


    /**
     * Fix #60: two-argument resolver that respects the split between member name (used by the
     * study-side {@link IMetadataLibrary}) and CDISC domain code (used by the products and the
     * custom-domain sniffer).
     *
     * <p>
     * Tier 1 looks up the table via {@code library.getDataTable(memberName)} — the study library is
     * keyed by file/member name (e.g. {@code LBHE}), not the CDISC code (e.g. {@code LB}). Tier 2
     * walks the CDISC product by domain code. Tier 3 runs the custom-domain sniffer over the
     * dataset's column list (memberName-keyed IMetadataLibrary view) using the CDISC code as the
     * topic-variable prefix (so {@code <CDISC>TESTCD} etc. match correctly even when the member
     * name is {@code LBHE}).
     * </p>
     */
    @Override
    public @Nullable String getDatasetClass(@Nullable String aMemberName, String aCdiscDomain)
    {
        return getDatasetClass(aMemberName, aCdiscDomain, null);
    }


    /**
     * The class ladder (Fix #55 / #60 / #41, FU-4) — {@link DatasetClassLadder#classOf}, one body
     * for the store and the non-store paths: tier 1 is this library's class of the member, tier 2
     * the bound store's product walk (none on a failed or product-less provider), then the curated
     * map, the sniffer over the effective columns (the dataset's own when supplied, else the
     * library table's) and the ADaM OTHER sentinel.
     */
    @Override
    public @Nullable String getDatasetClass(@Nullable String aMemberName, String aCdiscDomain,
            @Nullable Set<String> aActualColumns)
    {
        return datasetClassAnswer(aMemberName, aCdiscDomain, aActualColumns).value().orElse(null);
    }


    /**
     * {@link #getDatasetClass(String, String, Set)} with the ladder's provenance: tier 1 answers
     * with this provider's {@link #tier1Source} — {@link Source#STORE} over the store's IG view
     * ({@link #overStore}), {@link Source#DECLARED} otherwise. Nothing reads the provenance yet
     * (the {@link MetadataProvider} answer is the class alone); package-visible so the tagging is
     * pinned.
     */
    Answer<Optional<String>> datasetClassAnswer(@Nullable String aMemberName, String aCdiscDomain,
            @Nullable Set<String> aActualColumns)
    {
        // Tier 1 — Define-XML / study class wins. Always keyed by member name. A null member name
        // means the dataset has no usable name; tier 1 cannot resolve, so treat as "no table".
        Optional<IDataTableMetadata> table = aMemberName == null ? Optional.empty()
                : library.getDataTable(aMemberName);
        // Prefer the actual dataset's columns when supplied; otherwise the metadata-library table's
        // columns. This is the column set consulted by both the tier-3 sniffer and the FU-4 gate,
        // so the ladder asks for it (and the family, tier 2.5's key) only once tiers 1 and 2 miss.
        Set<String> given = aActualColumns == null ? Set.of() : aActualColumns;
        Supplier<Set<String>> actualColumns = () -> given.isEmpty() ? columnNames(table) : given;
        return DatasetClassLadder.classOf(tier1StudyClass(table), tier1Source,
                // PLAN-engine-tig-standard-runs X-40: a TIG leg's family (TigLegs), so the ADAM
                // OTHER tier and the per-family domain-class map work on a TIG provider too
                () -> DatasetClassLadder.familyOf(
                        net.cumba.corej.core.exec.TigLegs.familyOf(getStandard(), getVersion())),
                aCdiscDomain, actualColumns, libraryFailed ? null : view);
    }


    /** The (case-preserving) column names of a metadata-library table, or empty when absent. */
    private static Set<String> columnNames(Optional<IDataTableMetadata> aTable)
    {
        if (aTable.isEmpty())
        {
            return Set.of();
        }
        Set<String> names = new HashSet<>();
        for (IColumnMetadata col : aTable.get().getColumns())
        {
            names.add(col.getName());
        }
        return names;
    }


    private @Nullable String tier1StudyClass(Optional<IDataTableMetadata> aTable)
    {
        if (aTable.isEmpty())
        {
            return null;
        }
        String studyClass = aTable.get().getClassName();
        if (studyClass == null || studyClass.isEmpty())
        {
            studyClass = metaString(aTable.get(), MetadataKeys.CLASS_NAME).orElse(null);
        }
        if (studyClass != null && !studyClass.isEmpty())
        {
            return studyClass;
        }
        return null;
    }


    @Override
    public boolean isDomainCustom(String aDomain)
    {
        // Python's is_custom_domain from the bound products when an SDTM product is configured;
        // otherwise the per-table IS_CUSTOM_DOMAIN flag for product-less (Define-XML / degraded)
        // configurations.
        if (view != null && view.hasSdtmProduct())
        {
            return view.isDomainCustom(aDomain);
        }
        // F-corej-L2-08: distinguish "declared table without the flag" (standard, as before)
        // from "no such table at all" -- the latter must answer custom, exactly as the
        // product-backed branch above answers for a domain in neither product.
        return library.getDataTable(aDomain)
                .map(t -> metaBoolean(t, MetadataKeys.IS_CUSTOM_DOMAIN).orElse(Boolean.FALSE))
                .orElse(Boolean.TRUE);
    }


    /**
     * The domain-keyed LIBRARY variable read: leg 1 the metadata library's own column, leg 2
     * algorithm B's merged IG + model row. For a domain the run's IG does not define, over the IG
     * product's own table view (every production SDTM / SEND run), neither leg can answer — the
     * view has no table for it, and this method has no dataset to classify — so the read's last
     * tier, {@link #getIgAbsentVariableMetadata}, answers instead.
     */
    @Override
    public Map<String, String> getVariableMetadata(String aDomain, String aVariable)
    {
        Optional<IColumnMetadata> direct = findColumn(aDomain, aVariable);
        if (direct.isPresent())
        {
            return columnToMap(direct.get());
        }
        // Algorithm-B fallback (mirrors Python's get_variables_metadata_from_standard, the source
        // the
        // VariablesMetadataWithLibraryMetadata dataset builder joins on): the IG dataset's own
        // column
        // list ({@link #findColumn}) carries only the IG-declared variables, so a GENERAL
        // OBSERVATIONS identifier / timing variable (STUDYID, DOMAIN, USUBJID, --SEQ, …) that the
        // SDTM Model contributes is absent from it. Resolve those from the merged IG-base + Model
        // list so library_variable_* is populated for them — matching Python, where the library
        // frame includes every model-merged variable with its simpleDatatype / label / role. Only
        // when an SDTM product is configured (degraded / Define-only runs keep the IG-only lookup).
        if (hasSdtmProduct())
        {
            for (StandardVariable v : store().standardVariables(aDomain, this::librarySniffClass))
            {
                // A column name, matched ignoring letter case like findColumn above (register
                // CIT §1): a lowercase usubjid reads USUBJID's model row.
                if (aVariable.equalsIgnoreCase(v.name()))
                {
                    return withCanonicalCodelist(v.toAttributeMap(), aDomain, aVariable);
                }
            }
        }
        return Map.of();
    }


    /**
     * {@code PLAN-library-template-label-resolution} §4.1 / D9 — the structure-keyed read. The ADaM
     * {@link IMetadataLibrary} view names its tables after the published <b>structures</b>
     * ({@code ADSL}, {@code BDS}, {@code OCCDS}, {@code AE}, {@code TTE}), so the domain-keyed
     * {@link #getVariableMetadata(String, String)} answered only a dataset literally named
     * {@code ADSL} (measured: 0 of 460 non-ADSL pilot columns). Here the caller's structure tokens
     * select the governing chain exactly as {@code adamNamesWhereCore} does, and
     * {@link LibraryTemplates#resolve} runs its tiers over that chain's entries, the ADSL entries
     * (D9: an ADSL variable copied into a BDS or OCCDS dataset keeps its ADSL definition) and the
     * published stems. A read nothing resolves falls back to the domain-keyed answer, which keeps
     * today's behaviour for a dataset named after a structure.
     *
     * <p>
     * ⚠ The entries of a structure the <em>first</em> declared product publishes are the library
     * view's columns ({@link #columnToMap}: the codelist family included), so an {@code ADSL}
     * answer is byte-for-byte the domain-keyed one; a structure another declared product publishes
     * — the D10-inferred OCCDS, a second {@code -mp} product — has no library table and is served
     * from its stored variables ({@code scalarAttributes}, {@code role} dropped as ADaM has none),
     * completed by the same codelist family the view's columns carry (EGA-D5: before, those entries
     * carried no codelist key, so every codelist an OCCDS or later product defines was silently
     * inert, and declaring a supplement first blanked ADSL's and BDS's codelists — the answer
     * depended on declaration order). The candidate sets are memoised per token set: the governing
     * chain and its provenance log are computed once per (structures, subclasses), not once per
     * read.
     * </p>
     *
     * <p>
     * {@code PLAN-engine-gap-occds-domain-templates} (EG-CG-AR8-4): the dataset's source domains
     * ({@link AdamSourceDomain#domainClassesOf} — the prefixes of its {@code <DD>SEQ} /
     * {@code <DD>TERM} / {@code <DD>TRT} columns with every ruled precedence, each with the
     * observation class its evidence names) are passed to the store, whose domain-template tier
     * spells a published {@code --<rest>} name out to {@code <DD><rest>}: ADaMIG-OCCDS 1.1 at
     * ADaMIG 1.2 / 1.3, ADaMIG-OCCDS 1.0 at 1.1 and the TIG's OCCDS leg publish the occurrence
     * qualifiers that way. Such a hit carries the template's name, type, core and codelist family,
     * never its generic label (OT-D13). No dataset in hand ({@code aTable} {@code null}) passes no
     * domain.
     * </p>
     */
    @Override
    public Map<String, String> getVariableMetadata(@Nullable IDataTable aTable, List<String> aStructures,
            List<String> aSubclasses, String aDomain, String aVariable)
    {
        if (hasAdamProduct() && aVariable != null)
        {
            // PLAN-engine-gap-occds-domain-templates OT-D1 / OT-D6: the dataset's source domains
            // (its occurrence columns, never its name) open the store's domain-template tier, so
            // OCCDS's --SEV reads AESEV of a dataset whose AETERM / AESEQ name AE
            Map<String, String> resolved = LibraryTemplates.resolve(aVariable,
                    adamCandidates(aStructures, aSubclasses),
                    AdamSourceDomain.domainClassesOf(aTable),
                    AdamSourceDomain.TOPIC_TEMPLATE_APPLIES);
            if (!resolved.isEmpty())
            {
                return resolved;
            }
        }
        return getVariableMetadata(aDomain, aVariable);
    }


    /**
     * The published names of the dataset's governing structure(s), in the standard's own order,
     * first structure token with a chain winning (as {@code LibraryLists.coreVariables} walks the
     * tokens); the domain-keyed order when no token resolves or this is no ADaM provider.
     */
    @Override
    public List<String> getColumnOrderForStructures(List<String> aStructures,
            List<String> aSubclasses, String aDomain)
    {
        if (hasAdamProduct())
        {
            List<SourcedStructure> governing = store().governingStructures(
                    aStructures == null ? List.of() : aStructures,
                    aSubclasses == null ? List.of() : aSubclasses);
            if (!governing.isEmpty())
            {
                Set<String> names = new LinkedHashSet<>();
                for (SourcedStructure sourced : governing)
                {
                    for (LibraryTemplates.Entry entry : entriesOf(sourced))
                    {
                        names.add(entry.name());
                    }
                }
                return List.copyOf(names);
            }
        }
        return getColumnOrder(aDomain);
    }


    private LibraryTemplates.Candidates adamCandidates(@Nullable List<String> aStructures,
            @Nullable List<String> aSubclasses)
    {
        // List.copyOf returns an immutable argument itself, so the key costs nothing on the hot
        // path (T2 review M2: the key used to be a string concatenated on every read).
        CandidatesKey key = new CandidatesKey(
                aStructures == null ? List.of() : List.copyOf(aStructures),
                aSubclasses == null ? List.of() : List.copyOf(aSubclasses));
        return candidatesCache.computeIfAbsent(key,
                k -> buildCandidates(k.structures(), k.subclasses()));
    }

    /** The memo key of {@link #adamCandidates}: the dataset's structure and subclass tokens. */
    private record CandidatesKey(List<String> structures, List<String> subclasses)
    {
    }

    private LibraryTemplates.Candidates buildCandidates(List<String> aStructures,
            List<String> aSubclasses)
    {
        return store().templateCandidates(aStructures, aSubclasses, this::entriesOf);
    }


    /**
     * The entries of one sourced structure, memoised per structure: the first declared product's
     * from the library view (its columns carry the codelist family), every other from the store
     * ({@link LibraryTemplates#storedEntries}) with the same codelist family
     * ({@link #putStoredCodelistFamily}, EGA-D5).
     */
    private List<LibraryTemplates.Entry> entriesOf(SourcedStructure aSourced)
    {
        return entriesCache.computeIfAbsent(aSourced.describe(), _ -> buildEntries(aSourced));
    }


    private List<LibraryTemplates.Entry> buildEntries(SourcedStructure aSourced)
    {
        StoredDataStructure ds = aSourced.structure();
        List<LibraryTemplates.Entry> out = new ArrayList<>();
        List<DeclaredAdamProduct> declared = store().adamProducts();
        if (!declared.isEmpty() && declared.get(0).cacheKey().equals(aSourced.cacheKey())
                && ds.name() != null)
        {
            // §7-0: the library view follows the first declared product, table per structure.
            Optional<IDataTableMetadata> table = library.getDataTable(ds.name());
            if (table.isPresent())
            {
                // R2-1 (ii): the view's columns carry no description, the stored variables do —
                // the core-variable walk reads the published source token (CM.CMTRT) from it, and
                // it must find the same attribute whether the structure is served from the view
                // (the first declared product) or from the store (an inferred or later product).
                Map<String, String> descriptions = LibraryTemplates.storedDescriptions(ds);
                for (IColumnMetadata col : table.get().getColumns())
                {
                    String name = col.getName();
                    if (name != null && !name.isEmpty())
                    {
                        Map<String, String> attrs = new LinkedHashMap<>(columnToMap(col));
                        putIfPresent(attrs, "description",
                                descriptions.get(name.toUpperCase(Locale.ROOT)));
                        out.add(new LibraryTemplates.Entry(name, attrs));
                    }
                }
                return List.copyOf(out);
            }
        }
        // EGA-D5 (EG-CG-AR8-2): a structure the view does not serve — the D10-inferred OCCDS, a
        // later declared product — is read from the store, whose scalar attributes carry no list
        // field (P2 ruling, 2026-09-08); its codelist family comes from each stored variable's
        // codelistIds, through the same code the view's columns take. storedEntries reads the
        // named variables by ordinal, so the two lists are zipped by position (the
        // AdamStandardColumnCatalog precedent), a name mismatch taking no codelist.
        List<LibraryTemplates.Entry> stored = LibraryTemplates.storedEntries(ds);
        List<StoredVariable> named = namedByOrdinal(ds);
        for (int i = 0; i < stored.size(); i++)
        {
            LibraryTemplates.Entry entry = stored.get(i);
            StoredVariable variable = i < named.size() ? named.get(i) : null;
            if (variable == null || !entry.name().equals(variable.name()))
            {
                out.add(entry);
                continue;
            }
            Map<String, String> attrs = new LinkedHashMap<>(entry.attributes());
            putStoredCodelistFamily(attrs, variable.codelistIds());
            out.add(new LibraryTemplates.Entry(entry.name(), attrs));
        }
        return List.copyOf(out);
    }


    /**
     * The named variables of a stored structure in {@link LibraryTemplates#storedEntries}' order:
     * every variable set flattened, by published ordinal, a nameless variable skipped.
     */
    private static List<StoredVariable> namedByOrdinal(StoredDataStructure aStructure)
    {
        List<StoredVariable> all = new ArrayList<>();
        for (StoredVariableSet set : aStructure.variableSets())
        {
            all.addAll(set.variables());
        }
        List<StoredVariable> named = new ArrayList<>(all.size());
        for (StoredVariable v : StandardVariable.byOrdinal(all))
        {
            String name = v.name();
            if (name != null && !name.isEmpty())
            {
                named.add(v);
            }
        }
        return named;
    }


    /**
     * EGA-D5: a stored variable's codelist family, answered exactly as the library view's column of
     * the same variable ({@code CdiscLibraryMetadataLibrary.buildColumn}, MC-D6): the head C-code
     * resolved to the bound CT codelist's name (else kept raw — EGA-D7: without CT the raw id
     * alone, the F-corej-ct-02 SKIP signature), and two or more named references served as the
     * whole resolved list (else the head alone), then {@link #putCodelistFamily}.
     */
    private void putStoredCodelistFamily(Map<String, String> aAttrs,
            @Nullable List<String> aCodelistIds)
    {
        List<String> ids = aCodelistIds == null ? List.of() : aCodelistIds;
        String head = ids.isEmpty() ? null : ids.get(0);
        if (head == null || head.isEmpty())
        {
            return;
        }
        Map<String, String> index = conceptIdIndex();
        String codelist = index.getOrDefault(head, head);
        List<String> resolved = new ArrayList<>(ids.size());
        for (String id : ids)
        {
            if (id != null && !id.isBlank())
            {
                resolved.add(index.getOrDefault(id, id));
            }
        }
        List<String> refs = resolved.size() >= 2 && resolved.get(0).equals(codelist)
                ? List.copyOf(resolved)
                : List.of(codelist);
        putCodelistFamily(aAttrs, codelist, refs);
    }


    /**
     * The bound CT's codelist name by NCI C-code ({@link MetadataKeys#CODELIST_CONCEPT_ID}), the
     * first codelist of a code winning — the index the library view resolves its columns' codelist
     * references through ({@code CdiscLibraryMetadataLibrary.buildConceptIdIndex}). Built once; a
     * racing second build answers the same map.
     */
    private Map<String, String> conceptIdIndex()
    {
        Map<String, String> index = conceptIdIndex;
        if (index == null)
        {
            Map<String, String> built = new HashMap<>();
            for (ICodeList cl : library.getCodelists())
            {
                Object conceptId = cl.getMetaValue(MetadataKeys.CODELIST_CONCEPT_ID).orElse(null);
                if (conceptId != null)
                {
                    built.putIfAbsent(conceptId.toString(), cl.getName());
                }
            }
            index = Collections.unmodifiableMap(built);
            conceptIdIndex = index;
        }
        return index;
    }


    /**
     * {@code PLAN-library-var-custom-domains} — the LIBRARY read's last tier, for a dataset whose
     * domain the run's IG does not define: the store's model row
     * ({@link StandardsView#igAbsentVariable}, the class the scope matcher gives the dataset)
     * restricted to {@link #IG_ABSENT_SERVED_KEYS} — the rule policy this adapter keeps.
     */
    @Override
    public Map<String, String> getIgAbsentVariableMetadata(IDataTable aTable,
            DatasetResolver aResolver, String aDomain, String aVariable)
    {
        if (!hasSdtmProduct())
        {
            return Map.of();
        }
        return store()
                .igAbsentVariable(aDomain, aVariable,
                        igAbsentClass(DatasetInHand.of(aTable, aResolver)))
                .map(MetadataLibraryProvider::servedIgAbsentAttributes).orElse(Map.of());
    }


    /** A walk row restricted to {@link #IG_ABSENT_SERVED_KEYS}, absent or empty values omitted. */
    private static Map<String, String> servedIgAbsentAttributes(StandardVariable aVariable)
    {
        Map<String, String> row = aVariable.toAttributeMap();
        Map<String, String> out = new LinkedHashMap<>();
        for (String key : IG_ABSENT_SERVED_KEYS)
        {
            String value = row.get(key);
            if (value != null && !value.isEmpty())
            {
                out.put(key, value);
            }
        }
        return Collections.unmodifiableMap(out);
    }


    /**
     * <b>Fix #373</b> — leg 2 rebuilds a variable from the product's <em>class walk</em>, which
     * carries no codelist binding, so it publishes only {@code name, label, simpleDatatype,
     * ordinal, core, role}. A {@code SUPP--} / {@code SQ--} / {@code AP--} member therefore lost
     * the whole codelist family that the CANONICAL name publishes — measured: {@code AE.AESEV}
     * resolves 11 keys through leg 1 while {@code APAE.AESEV} resolved 6 through leg 2, and
     * {@code getCodelistCodeMap("AE","AESEV")} returned 3 entries against 0 for {@code APAE}.
     *
     * <p>
     * ⭐⭐ <b>The source is the CANONICAL name's OWN codelist, never the parent domain's.</b> For
     * {@code AP--} those coincide ({@code AP--} is structurally a copy of its parent), but for
     * {@code SUPP--} they emphatically do not: {@code SUPPQUAL} publishes {@code DOMAIN} for
     * {@code RDOMAIN} (83 terms) and {@code EVAL} for {@code QEVAL} (60 terms) and <b>nothing</b>
     * for {@code QVAL}, whose meaning varies per {@code QNAM} row. Borrowing the parent domain's
     * codelist for {@code SUPPAE.QVAL} would fire findings on conforming data — which is exactly
     * why this enriches from {@link #canonicalSdtmDomain}, not from the AP/SUPP parent.
     * </p>
     *
     * <p>
     * ⚠ {@code putIfAbsent} semantics: leg 2's own answer always wins. This only fills keys leg 2
     * does not have, so a variable the class walk already described completely is untouched, and a
     * canonical name with no codelist adds nothing (the no-codelist case stays absent, which is
     * what {@code var_codelist_extensible}'s D4 rule — <em>absent ⇒ treated extensible ⇒ no
     * fire</em> — depends on).
     * </p>
     */
    private Map<String, String> withCanonicalCodelist(Map<String, String> aBase,
            String aOriginalDomain, String aVariable)
    {
        String canonical = canonicalSdtmDomain(aOriginalDomain);
        if (canonical.equals(aOriginalDomain))
        {
            return aBase; // not a derived name — leg 1 already had its chance
        }
        Optional<IColumnMetadata> col = findColumn(canonical, aVariable);
        if (col.isEmpty())
        {
            return aBase;
        }
        Map<String, String> canonicalMap = columnToMap(col.get());
        Map<String, String> out = new LinkedHashMap<>(aBase);
        for (String key : LibraryVariableAttributes.CODELIST_ATTRIBUTES)
        {
            String value = canonicalMap.get(key);
            if (value != null)
            {
                out.putIfAbsent(key, value);
            }
        }
        return Collections.unmodifiableMap(out);
    }


    @Override
    public List<Map<String, String>> getDomainVariables(String aDomain)
    {
        return columnsOf(aDomain).stream().map(this::columnToMap).toList();
    }


    @Override
    public List<Map<String, String>> getModelVariables(String aDomain)
    {
        Optional<IDataTableMetadata> table = library.getDataTable(aDomain);
        if (table.isEmpty())
        {
            return List.of();
        }
        Optional<Object> raw = table.get().getMetaValue(MetadataKeys.MODEL_VARIABLES);
        if (raw.isEmpty())
        {
            return List.of();
        }
        Object value = raw.get();
        if (value instanceof List<?> list)
        {
            List<Map<String, String>> out = new ArrayList<>(list.size());
            for (Object item : list)
            {
                if (item instanceof Map<?, ?> map)
                {
                    out.add(Collections.unmodifiableMap(stringifyMap(map)));
                }
            }
            return Collections.unmodifiableList(out);
        }
        return List.of();
    }


    private static Map<String, String> stringifyMap(Map<?, ?> aMap)
    {
        Map<String, String> m = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : aMap.entrySet())
        {
            if (e.getKey() != null && e.getValue() != null)
            {
                m.put(e.getKey().toString(), e.getValue().toString());
            }
        }
        return m;
    }


    @Override
    public List<String> getPublishedCtPackages()
    {
        Optional<Object> raw = library.getMetaValue(MetadataKeys.PUBLISHED_CT_PACKAGES);
        if (raw.isEmpty())
        {
            return List.of();
        }
        Object value = raw.get();
        if (value instanceof List<?> list)
        {
            return list.stream().filter(Objects::nonNull).map(Object::toString).toList();
        }
        return List.of();
    }


    @Override
    public Map<String, String> getDatasetMetadata(String aDomain)
    {
        Optional<IDataTableMetadata> opt = library.getDataTable(aDomain);
        if (opt.isEmpty())
        {
            return Map.of();
        }
        IDataTableMetadata dt = opt.get();
        Map<String, String> result = new LinkedHashMap<>();
        putIfPresent(result, "name", dt.getName());
        putIfPresent(result, ATTR_LABEL, dt.getLabel());
        putIfPresent(result, "datasetStructure", structureOf(dt));
        putIfPresent(result, "className", classNameOf(dt));
        return Collections.unmodifiableMap(result);
    }

    // ------------------------------------------------------------------
    // Codelist queries
    // ------------------------------------------------------------------


    @Override
    public List<String> getCodelistTerms(String aCodelistCode)
    {
        return findCodelist(aCodelistCode).map(cl -> cl.getEntries().stream()
                .map(ICodelistEntry::getCodeValue).filter(Objects::nonNull).toList())
                .orElse(List.of());
    }


    /**
     * The full {@link ICodeList} view behind {@code codelist_terms}' {@code (level, returntype)}
     * projection. The library-built instances already carry every field the projection needs:
     * codelist attributes as meta keys ({@code CODELIST_SUBMISSION_VALUE} /
     * {@code CODELIST_CONCEPT_ID} / {@code CODELIST_PREFERRED_TERM}, populated by
     * {@code CdiscLibraryMetadataLibrary.buildCodelist}) and terms whose {@code getDecodeValue()}
     * <em>is</em> the NCI preferred term — true only because these codelists are library-sourced; a
     * Define-XML-sourced codelist's decode is the document's own {@code Decode} and must not be
     * conflated with it.
     */
    @Override
    public Optional<ICodeList> getCodelist(String aCodelistName)
    {
        return findCodelist(aCodelistName);
    }


    /**
     * The bound CT's codelists of one QRS class and role, in library order: every codelist whose
     * {@link MetadataKeys#CODELIST_PREFERRED_TERM} reads, through {@link CodelistClass#of}, as
     * exactly that class and role. The library holds only the run's bound CT (no CT bound ⇒ no
     * codelists ⇒ empty), so no "newest package" can leak in ({@code PLAN-ct-class-exemption-data-
     * rules} T2). A codelist without a preferred term, outside the three QRS classes or without a
     * role suffix never matches.
     */
    @Override
    public List<ICodeList> getCodelistsOfClass(String aQrsClass, String aRole)
    {
        return codelistsByClassCache.computeIfAbsent(
                new CodelistClass(aQrsClass, Optional.of(aRole)),
                key -> library.getCodelists().stream().filter(cl -> CodelistClass
                        .of(metaString(cl, MetadataKeys.CODELIST_PREFERRED_TERM).orElse(null))
                        .filter(key::equals).isPresent()).toList());
    }


    /**
     * U4 (P8): the library's codelists — it holds only the run's bound CT (no CT bound ⇒ no
     * codelists ⇒ empty), in library order.
     */
    @Override
    public List<ICodeList> getBoundCtCodelists()
    {
        return List.copyOf(library.getCodelists());
    }


    /**
     * One instrument's lists of a QRS class and role (ENG-D2, measured on
     * {@code sdtmct-2026-03-27}: 250 / 251 Questionnaire, 27 / 27 Functional Test and 80 / 80
     * Clinical Classification Test Code lists): the term whose submission value equals
     * {@code aCategoryValue} exactly in the bound CT's category codelist of the class, its CDISC
     * synonyms each suffixed {@code TC} / {@code TN}, matched exactly against the submission values
     * of {@link #getCodelistsOfClass}'s lists of that class and role, in synonym order. ⚠ A
     * measured CT convention, not a documented contract: {@code InstrumentCodelistRealStoreTest}
     * pins it as a roster, with the one miss ({@code FACT-ICM V4}, ENG-D3) a named gap. Empty — an
     * answer — for any other role, a value that is no category term, or no synonym match.
     */
    @Override
    public List<ICodeList> getCodelistsOfInstrument(String aQrsClass, String aRole,
            String aCategoryValue)
    {
        String category = LibraryLists.INSTRUMENT_CATEGORY_CODELISTS.get(aQrsClass);
        String suffix = LibraryLists.INSTRUMENT_ROLE_SUFFIXES.get(aRole);
        if (category == null || suffix == null || aCategoryValue.isEmpty())
        {
            return List.of();
        }
        return codelistsByInstrumentCache.computeIfAbsent(List.of(aQrsClass, aRole, aCategoryValue),
                key ->
                {
                    Set<String> wanted = new LinkedHashSet<>();
                    for (ICodeList cl : library.getCodelists())
                    {
                        if (!metaString(cl, MetadataKeys.CODELIST_SUBMISSION_VALUE)
                                .filter(category::equals).isPresent())
                        {
                            continue;
                        }
                        for (ICodelistEntry e : cl.getEntries())
                        {
                            if (aCategoryValue.equals(e.getCodeValue()))
                            {
                                termSynonyms(e).forEach(syn -> wanted.add(syn + suffix));
                            }
                        }
                    }
                    if (wanted.isEmpty())
                    {
                        return List.of();
                    }
                    List<ICodeList> ofClass = getCodelistsOfClass(aQrsClass, aRole);
                    List<ICodeList> out = new ArrayList<>();
                    for (String submissionValue : wanted)
                    {
                        for (ICodeList cl : ofClass)
                        {
                            if (metaString(cl, MetadataKeys.CODELIST_SUBMISSION_VALUE)
                                    .filter(submissionValue::equals).isPresent())
                            {
                                out.add(cl);
                            }
                        }
                    }
                    return List.copyOf(out);
                });
    }


    /** A term's present CDISC synonyms ({@link MetadataKeys#TERM_SYNONYMS}), in stored order. */
    private static List<String> termSynonyms(ICodelistEntry aEntry)
    {
        Object value = aEntry.getMetaValue(MetadataKeys.TERM_SYNONYMS).orElse(null);
        if (!(value instanceof List<?> list))
        {
            return List.of();
        }
        return list.stream().filter(String.class::isInstance).map(String.class::cast)
                .filter(synonym -> !synonym.isBlank()).toList();
    }


    /**
     * The engine's own model walk (ENG-D8, confirmation look N1): the bound view's SDTM model
     * product, its Events and Interventions qualifiers named {@code --<name>}
     * ({@link #modelQualifiers}: a label, a root the FA domain may borrow, no Topic variable). One
     * distinct label answers it; none, or two different ones (the two-class disagreement of
     * {@code DECOD} / {@code LOC} / {@code MODIFY}, ENG-D7), is not a qualifier; no view or no
     * model product bound is {@link QualifierLabel#UNSERVABLE}. ⚠ Deliberately not
     * {@code StoreLabels}: it answers empty both for "no model" and "not a qualifier", only the
     * first class's label, and keeps the Topic variables (Define-XML DD0116 needs their labels).
     */
    @Override
    public QualifierLabel getModelQualifierLabel(String aFragment)
    {
        StoredProduct model = view == null ? null : view.sdtmModelProduct();
        if (model == null)
        {
            return QualifierLabel.UNSERVABLE;
        }
        if (aFragment.isBlank())
        {
            return QualifierLabel.NOT_A_QUALIFIER;
        }
        return qualifierLabelCache.computeIfAbsent(aFragment, fragment ->
        {
            Set<String> labels = new LinkedHashSet<>();
            for (ModelQualifier qualifier : boundModelQualifiers(model))
            {
                if (fragment.equals(qualifier.name()))
                {
                    labels.add(qualifier.label());
                }
            }
            return labels.size() == 1 ? new QualifierLabel.Label(labels.iterator().next())
                    : QualifierLabel.NOT_A_QUALIFIER;
        });
    }


    /**
     * {@code PLAN-engine-model-qualifier-fragment} G-414 — the reverse of
     * {@link #getModelQualifierLabel} over the same walk ({@link #modelQualifiers}, FQ-D2): the
     * distinct names whose label equals {@code aLabel} exactly (FQ-D4); exactly one answers it, so
     * a two-class name answers for each of its class labels; none, or two or more, is not a
     * qualifier label (FQ-D3); no view or no model product bound is
     * {@link QualifierName#UNSERVABLE}.
     */
    @Override
    public QualifierName getModelQualifierName(String aLabel)
    {
        StoredProduct model = view == null ? null : view.sdtmModelProduct();
        if (model == null)
        {
            return QualifierName.UNSERVABLE;
        }
        if (aLabel.isBlank())
        {
            return QualifierName.NOT_A_QUALIFIER_LABEL;
        }
        return qualifierNameCache.computeIfAbsent(aLabel, label ->
        {
            Set<String> names = new LinkedHashSet<>();
            for (ModelQualifier qualifier : boundModelQualifiers(model))
            {
                if (label.equals(qualifier.label()))
                {
                    names.add(qualifier.name());
                }
            }
            return names.size() == 1 ? new QualifierName.Name(names.iterator().next())
                    : QualifierName.NOT_A_QUALIFIER_LABEL;
        });
    }


    /**
     * The bound model's qualifiers, walked once per provider and published to
     * {@link #boundQualifiers}: each distinct argument of {@link #getModelQualifierLabel} and
     * {@link #getModelQualifierName} filters this one list, so N distinct arguments cost one walk,
     * not N (the per-argument caches still memoise each answer). The model is the final view's, so
     * one list per provider is exact.
     */
    private List<ModelQualifier> boundModelQualifiers(StoredProduct aModel)
    {
        List<ModelQualifier> qualifiers = boundQualifiers;
        if (qualifiers == null)
        {
            modelQualifierWalks.incrementAndGet();
            qualifiers = modelQualifiers(aModel);
            boundQualifiers = qualifiers;
        }
        return qualifiers;
    }


    /** How often this provider walked the model for its qualifiers (test seam). */
    int modelQualifierWalks()
    {
        return modelQualifierWalks.get();
    }

    /** One qualifier of the walk: its name without {@code --}, and its non-blank label. */
    private record ModelQualifier(String name, String label)
    {
    }

    /**
     * The one walk both directions read ({@code PLAN-engine-model-qualifier-fragment} FQ-D2, so
     * roots and filters cannot drift between them): every class named {@code EVENTS} /
     * {@code INTERVENTIONS}, every class variable named {@code --<name>} with a non-empty
     * {@code <name>} and a non-blank label, kept only where the FA domain may borrow the root
     * ({@link UsageRestrictions#allowsDomain} for {@code FA}, class {@code FINDINGS ABOUT}, as
     * {@code StoreLabels.qualifierVariableLabel} judges it) and whose role is not {@code Topic}
     * (FQ-D16: {@code --TERM} / {@code --TRT} are the Topic, no qualifier — a variable without a
     * role is kept). Immutable; {@link #boundModelQualifiers} runs it once per provider.
     */
    private static List<ModelQualifier> modelQualifiers(StoredProduct aModel)
    {
        List<ModelQualifier> out = new ArrayList<>();
        for (StoredClass clazz : aModel.classes())
        {
            String className = clazz.name();
            if (className == null || !(className.equalsIgnoreCase(SdtmObservationClasses.EVENTS)
                    || className.equalsIgnoreCase(SdtmObservationClasses.INTERVENTIONS)))
            {
                continue;
            }
            for (StoredVariable variable : clazz.classVariables())
            {
                String name = variable.name();
                String label = variable.label();
                if (name != null && name.length() > 2 && name.startsWith("--") && label != null
                        && !label.isBlank() && !TOPIC_ROLE.equalsIgnoreCase(variable.role())
                        && (variable.usageRestrictions() == null
                                || UsageRestrictions.parse(variable.usageRestrictions())
                                        .allowsDomain("FA", SdtmObservationClasses.FINDINGS_ABOUT)))
                {
                    out.add(new ModelQualifier(name.substring(2), label));
                }
            }
        }
        return List.copyOf(out);
    }


    @Override
    public List<String> getCodelistAttribute(String aCtPackageId, String aCtAttribute)
    {
        return view == null ? List.of() : view.codelistAttribute(aCtPackageId, aCtAttribute);
    }


    @Override
    public Optional<Boolean> isCodelistExtensible(String aCodelistName)
    {
        // F-corej-ct-02: an unresolvable codelist answers empty — a defaulted `true` here fails
        // open (every shipped consumer gates on == false, so the rule silently never fires).
        // The var_codelist_extensible attribute channel (columnToMap's codelist block) shares this
        // miss behaviour and extensibleOf: a FOUND codelist with an unspecified flag answers
        // "true", an unresolvable one leaves the key absent while `codelist` is emitted — the
        // signature the engine surfaces as a rule SKIP.
        return findCodelist(aCodelistName).map(MetadataLibraryProvider::extensibleOf);
    }


    /**
     * G-516 (EP-D3): the union's flag by {@link #extensibleOf(List)}, the G-515 semantics of a
     * field bound to several codelists; empty when a named codelist does not resolve (fail-closed,
     * never the flag of the members that do) or none is named.
     */
    @Override
    public Optional<Boolean> isCodelistListExtensible(List<String> aCodelistNames)
    {
        List<ICodeList> members = new ArrayList<>(aCodelistNames.size());
        Set<String> seen = new HashSet<>();
        for (String name : aCodelistNames)
        {
            if (name == null || !seen.add(name.toUpperCase(Locale.ROOT)))
            {
                continue;
            }
            Optional<ICodeList> member = findCodelist(name);
            if (member.isEmpty())
            {
                return Optional.empty();
            }
            members.add(member.get());
        }
        return members.isEmpty() ? Optional.empty() : Optional.of(extensibleOf(members));
    }


    /**
     * A resolved codelist's extensibility. Per the {@link ICodeList} contract {@code null} means
     * "unknown" — a FOUND codelist with an unspecified flag is treated extensible (a real answer,
     * not an absence).
     */
    private static boolean extensibleOf(ICodeList aCodelist)
    {
        return CodelistUnionExtensibility.of(aCodelist);
    }

    // ------------------------------------------------------------------
    // Private helpers
    // ------------------------------------------------------------------


    private List<IColumnMetadata> columnsOf(String aDomain)
    {
        return library.getDataTable(aDomain).map(IDataTableMetadata::getColumns).orElse(List.of());
    }


    private List<String> columnNamesWhere(String aDomain, Predicate<IColumnMetadata> aPredicate)
    {
        return columnsOf(aDomain).stream().filter(aPredicate).map(IColumnMetadata::getName)
                .toList();
    }


    private Optional<IColumnMetadata> findColumn(String aDomain, String aVariable)
    {
        return library.getDataTable(aDomain).flatMap(t -> t.getColumn(aVariable));
    }


    /**
     * Looks up a codelist by name, then by concept id, then by submission value meta key. Handles
     * both name-based and C-code-based requests from the rule engine.
     */
    private Optional<ICodeList> findCodelist(String aNameOrCode)
    {
        return findCodelistIn(library, aNameOrCode);
    }


    private static Optional<ICodeList> findCodelistIn(IMetadataLibrary library, String aNameOrCode)
    {
        if (aNameOrCode == null || aNameOrCode.isEmpty())
        {
            return Optional.empty();
        }
        // 1. Direct lookup by name
        Optional<ICodeList> direct = library.getCodelist(aNameOrCode);
        if (direct.isPresent())
        {
            return direct;
        }
        // 2. Scan for ConceptId meta-key match (NCI C-code)
        for (ICodeList cl : library.getCodelists())
        {
            if (metaString(cl, MetadataKeys.CODELIST_CONCEPT_ID).filter(aNameOrCode::equals)
                    .isPresent())
            {
                return Optional.of(cl);
            }
        }
        // 3. Scan for SubmissionValue meta-key match
        for (ICodeList cl : library.getCodelists())
        {
            if (metaString(cl, MetadataKeys.CODELIST_SUBMISSION_VALUE).filter(aNameOrCode::equals)
                    .isPresent())
            {
                return Optional.of(cl);
            }
        }
        return Optional.empty();
    }


    /**
     * E9 — the bound codelist's term submission value → term concept-id (NCI C-code) map for the
     * given variable. Built from the variable's bound codelist entries as
     * {@code getCodeValue() → getConceptId()} (the same two fields {@link #codelistCodedValues} and
     * {@link #codelistCodedCodes} read separately). Returns an empty map when the variable is
     * unknown, has no bound codelist, or the codelist is not found in the loaded CT. Backs the
     * {@code library_variable_code_pair_matches} accessor (FDA-CT2003 / PMDA-CT2003).
     */
    @Override
    public Map<String, String> getCodelistCodeMap(String aDomain, String aVariable)
    {
        Map<String, String> direct = codelistCodeMapOf(aDomain, aVariable);
        if (!direct.isEmpty())
        {
            return direct;
        }
        // Fix #373 — this accessor resolves through findColumn ALONE: unlike getVariableMetadata it
        // has no algorithm-B leg, so it never saw the SUPP/SQ → SUPPQUAL canonicalisation or the AP
        // strip. Measured: getCodelistCodeMap("AE","AESEV") → 3 entries, ("APAE","AESEV") → 0. It
        // backs library_variable_code_pair_matches (FDA-CT2003 / PMDA-CT2003), so the miss silenced
        // those rules on every AP and SUPP dataset.
        // ⚠ Same rule as withCanonicalCodelist: the CANONICAL name's own codelist, never the
        // parent domain's — SUPPQUAL's RDOMAIN/QEVAL are its own, and QVAL genuinely has none.
        String canonical = canonicalSdtmDomain(aDomain);
        return canonical.equals(aDomain) ? direct : codelistCodeMapOf(canonical, aVariable);
    }


    /**
     * The findColumn-keyed half of {@link #getCodelistCodeMap}, before Fix #373's canonical leg.
     * G-515 (MC-D8): over the column's resolved codelist set ({@link #resolveMembers}), in member
     * order, the first member winning a value two members carry; empty when the first member does
     * not resolve (MC-D4), as a single unresolved codelist answered.
     */
    private Map<String, String> codelistCodeMapOf(String aDomain, String aVariable)
    {
        return findColumn(aDomain, aVariable).map(col ->
        {
            List<ICodeList> members = resolveMembers(codelistRefsOf(col, codelistOf(col)));
            if (members.isEmpty())
            {
                return Map.<String, String> of();
            }
            Map<String, String> map = new LinkedHashMap<>();
            for (ICodeList cl : members)
            {
                for (ICodelistEntry entry : cl.getEntries())
                {
                    if (entry.getCodeValue() != null && entry.getConceptId() != null)
                    {
                        map.putIfAbsent(entry.getCodeValue(), entry.getConceptId());
                    }
                }
            }
            return Collections.<String, String> unmodifiableMap(map);
        }).orElse(Map.of());
    }


    private Map<String, String> columnToMap(IColumnMetadata aCol)
    {
        Map<String, String> map = new LinkedHashMap<>();
        putIfPresent(map, "name", aCol.getName());
        putIfPresent(map, ATTR_LABEL, aCol.getLabel());
        putIfPresent(map, ATTR_SIMPLE_DATATYPE, mapSimpleDatatype(aCol.getType()));
        map.put(ATTR_ORDINAL, Integer.toString(aCol.getIndex()));
        putIfPresent(map, "core", coreOf(aCol));
        putIfPresent(map, "role", roleOf(aCol));
        // The codelist family (LibraryVariableAttributes.CODELIST_ATTRIBUTES — keep the two in
        // sync: its consumers withCanonicalCodelist and LibraryTemplates.resolve copy only the keys
        // it lists). G-514 CS-D7, generalised by G-515 MC-D9: the column's codelist SET is
        // resolved ONCE (resolveMembers), and the six keys beside `codelist` — ccode,
        // codelist_coded_values, codelist_coded_codes, codelist_extensible,
        // codelist_term_synonyms, codelist_term_pref_terms — all derive from that one member list,
        // so the lists, the C-code and the flag can never come from two different sets; so does
        // codelist_members, the resolved members' references when two or more resolve
        // (PLAN-bugfix-ct-finding-multi-codelist-names: what a finding names). A column
        // with one codelist (no CODELISTS meta value) takes the list-of-one path, which answers
        // exactly as before. Several (G-515, PLAN-corej-engine-cdash-multi-codelist-fields):
        // - `codelist` and `ccode` name the first member (MC-D7);
        // - the lists are the ordered, de-duplicated unions of the members that resolve, member
        // order then each member's term order (MC-D1, MC-D2: the represented arm reads the
        // field's union);
        // - a member every submission value of which is a value of ONE earlier resolved member is
        // that member's subset (a CDASH subset of its SDTM parent) and takes no part in the
        // flag; the field is extensible iff any other member is (MC-D3, extensibleOf);
        // - a later member the bound CT does not carry is left out; an unresolved FIRST member
        // leaves the field unresolved (MC-D4, never worse than today). Accepted blind spot: a
        // partial field whose missing member is extensible and independent can read
        // non-extensible (ADaM --SEV before SEVRS existed), which is exactly today's verdict.
        // An unresolved field leaves the derived keys absent while `codelist` is emitted: the F-corej-ct-02
        // signature the evaluator turns into a SKIP on var_codelist_extensible, its reason naming
        // `codelist` — the first reference, which is then always the unresolved one.
        String codelist = codelistOf(aCol);
        putCodelistFamily(map, codelist, codelistRefsOf(aCol, codelist));
        // Display format and Mandatory (Define-XML ItemDef/ItemRef): absent at the Library level,
        // so
        // gated non-empty. These back the var_format / var_mandatory accessors (the operands never
        // referenced them).
        putIfPresent(map, "format", aCol.getDisplayFormat());
        putIfPresent(map, "mandatory", metaString(aCol, "Mandatory").orElse(null));
        // Declared length, when the level (define / library) carries one. A length of 0 means
        // "unspecified" and is omitted, so an absent length resolves to empty rather than "0".
        if (aCol.getLength() > 0)
        {
            map.put("length", Integer.toString(aCol.getLength()));
        }
        return Collections.unmodifiableMap(map);
    }


    /**
     * The codelist family of one variable ({@link LibraryVariableAttributes#CODELIST_ATTRIBUTES}),
     * written into {@code aMap}: the {@code "codelist"} key and, when its references resolve in the
     * bound CT, the six keys derived from the one resolved member list (the rules in
     * {@link #columnToMap}'s comment), and with two or more members {@code codelist_members}, their
     * references in member order, which a finding reports as {@code library_variable_codelist}
     * (PLAN-bugfix-ct-finding-multi-codelist-names; the {@code "codelist"} key stays the
     * first). ⭐ One body for both ADaM entry paths
     * ({@code PLAN-engine-gap-adam-products-codelists-domain-wildcard} EGA-D5): the library view's
     * columns ({@link #columnToMap}) and the stored variables of every structure the view does not
     * serve ({@link #putStoredCodelistFamily}), so a variable answers the same codelist family
     * whichever product publishes it.
     *
     * @param aMap
     *            the attribute map to complete
     * @param aCodelist
     *            the variable's first codelist (name or raw reference), or {@code null}
     * @param aRefs
     *            the variable's codelist references, head first; empty when it has none
     */
    private void putCodelistFamily(Map<String, String> aMap, @Nullable String aCodelist,
            List<String> aRefs)
    {
        putIfPresent(aMap, "codelist", aCodelist);
        List<ICodeList> members = resolveMembers(aRefs);
        if (!members.isEmpty())
        {
            ICodeList first = members.get(0);
            // The first member's NCI C-code (CODELIST_CONCEPT_ID). Backs var_ccode(…,"LIBRARY")
            // / library_variable_ccode (Java↔Python parity — Python materialises ccode at the
            // library level in dataset_builders/base_dataset_builder.py).
            putIfPresent(aMap, "ccode", ccodeOf(first));
            // Codelist term submission values, codes and extensibility. Back the
            // var_codelist_coded_values / _coded_codes / var_codelist_extensible accessors
            // (value-check-against-library, NRI-008). A no-codelist variable leaves them absent →
            // the rule's guards no-fire.
            if (members.size() == 1)
            {
                putIfPresent(aMap, "codelist_coded_values", codelistCodedValues(first));
                putIfPresent(aMap, "codelist_coded_codes", codelistCodedCodes(first));
                aMap.put("codelist_extensible", String.valueOf(extensibleOf(first)));
            }
            else
            {
                putIfPresent(aMap, "codelist_coded_values", codelistCodedValues(members));
                putIfPresent(aMap, "codelist_coded_codes", codelistCodedCodes(members));
                aMap.put("codelist_extensible", String.valueOf(extensibleOf(members)));
                // PLAN-bugfix-ct-finding-multi-codelist-names (MCN-Q1 (a), MCN-Q2 (a)): the
                // references of the members the field was judged against, in member order, so a
                // finding names them all (RuleRunner reports them as library_variable_codelist);
                // the operand `codelist` stays the first (MC-D7)
                aMap.put("codelist_members", memberReferencesCache.computeIfAbsent(aRefs,
                        _ -> DefineMetadataListCodec.encode(memberReferences(aRefs, members))));
            }
            // G-514: the terms' CDISC synonyms and NCI preferred terms (CS-D5), memoised per
            // reference list (CS-D8, MC-D9); present ("[]" when no member publishes any)
            TermLists terms = termListsCache.computeIfAbsent(aRefs, _ -> termListsOf(members));
            aMap.put("codelist_term_synonyms", terms.synonyms());
            aMap.put("codelist_term_pref_terms", terms.prefTerms());
        }
    }


    /**
     * Returns the CDISC {@code simpleDatatype} for a given column type. Mapping:
     * <ul>
     * <li>{@code STRING} → {@code "Char"}</li>
     * <li>{@code LONG}, {@code DOUBLE}, {@code BOOLEAN} → {@code "Num"}</li>
     * <li>{@code COMPLEX}, {@code OTHER}, {@code VARIABLE}, {@code MISSING}, {@code null} → not
     * emitted</li>
     * </ul>
     */
    private static @Nullable String mapSimpleDatatype(DataValueType aType)
    {
        if (aType == null)
        {
            return null;
        }
        return switch (aType)
        {
        case STRING -> "Char";
        case LONG, DOUBLE, BOOLEAN -> "Num";
        default -> null;
        };
    }


    private static @Nullable String coreOf(IColumnMetadata aCol)
    {
        String value = aCol.getCore();
        return value != null ? value : metaString(aCol, MetadataKeys.CORE).orElse(null);
    }


    private static @Nullable String roleOf(IColumnMetadata aCol)
    {
        String value = aCol.getRole();
        return value != null ? value : metaString(aCol, MetadataKeys.ROLE).orElse(null);
    }


    private static @Nullable String codelistOf(IColumnMetadata aCol)
    {
        String value = aCol.getCodelist();
        return value != null ? value : metaString(aCol, MetadataKeys.CODELIST).orElse(null);
    }


    /**
     * G-515 (MC-D5): the column's codelist references — its {@link MetadataKeys#CODELISTS} list
     * when the library serves one (two or more, in the row's order) whose head is {@code aCodelist}
     * (the column's codelist), else {@code [aCodelist]}, else none. A list whose head is another
     * codelist is not taken: the codelist and ccode keys must name the same first member (MC-D7,
     * CS-D7).
     */
    private static List<String> codelistRefsOf(IColumnMetadata aCol, @Nullable String aCodelist)
    {
        if (aCodelist == null)
        {
            return List.of();
        }
        Object served = aCol.getMetaValue(MetadataKeys.CODELISTS).orElse(null);
        if (served instanceof List<?> refs && refs.size() >= 2
                && aCodelist.equals(String.valueOf(refs.get(0))))
        {
            List<String> out = new ArrayList<>(refs.size());
            for (Object ref : refs)
            {
                if (ref != null)
                {
                    out.add(ref.toString());
                }
            }
            return List.copyOf(out);
        }
        return List.of(aCodelist);
    }


    /**
     * G-515 (MC-D4, MC-D9): the resolved members of a reference list, in order, a codelist two
     * references resolve to kept once (by identity). Empty when the FIRST reference does not
     * resolve — the field is then unresolved, as a single unresolved codelist is; a later reference
     * the bound CT does not carry is left out. Memoised per reference list ({@link #membersCache}).
     */
    private List<ICodeList> resolveMembers(List<String> aRefs)
    {
        if (aRefs.isEmpty())
        {
            return List.of();
        }
        return membersCache.computeIfAbsent(aRefs, this::resolveMembersOnce);
    }


    /**
     * The references naming {@code aMembers}, in reference order: each reference whose codelist is
     * a member not named yet (by identity, as {@link #resolveMembersOnce} keeps them), so a
     * reference the bound CT lacks, and a second reference to one member, are left out. Spelled as
     * the references are ({@code codelist}'s own spelling: a C-code for SDTM, a short name for
     * ADaM).
     */
    private List<String> memberReferences(List<String> aRefs, List<ICodeList> aMembers)
    {
        List<String> names = new ArrayList<>(aMembers.size());
        List<ICodeList> named = new ArrayList<>(aMembers.size());
        for (String ref : aRefs)
        {
            ICodeList member = findCodelist(ref).orElse(null);
            if (member != null && aMembers.stream().anyMatch(m -> m == member)
                    && named.stream().noneMatch(m -> m == member))
            {
                named.add(member);
                names.add(ref);
            }
        }
        return names;
    }


    /** {@link #resolveMembers} for a non-empty reference list, unmemoised. */
    private List<ICodeList> resolveMembersOnce(List<String> aRefs)
    {
        ICodeList first = findCodelist(aRefs.get(0)).orElse(null);
        if (first == null)
        {
            return List.of();
        }
        if (aRefs.size() == 1)
        {
            return List.of(first);
        }
        List<ICodeList> members = new ArrayList<>(aRefs.size());
        members.add(first);
        for (String ref : aRefs.subList(1, aRefs.size()))
        {
            ICodeList member = findCodelist(ref).orElse(null);
            if (member != null && members.stream().noneMatch(m -> m == member))
            {
                members.add(member);
            }
        }
        return List.copyOf(members);
    }


    /**
     * G-515 (MC-D3): a field's extensibility over its resolved members —
     * {@link CodelistUnionExtensibility#of(List)}, shared since G-516 with the by-name read
     * ({@link #isCodelistListExtensible}) and the scenario library, so the two reads can never
     * disagree.
     */
    private static boolean extensibleOf(List<ICodeList> aMembers)
    {
        return CodelistUnionExtensibility.of(aMembers);
    }


    /**
     * The resolved codelist's NCI C-code ({@code MetadataKeys.CODELIST_CONCEPT_ID}), or
     * {@code null} when it exposes no concept id. Backs the {@code var_ccode(…,"LIBRARY")} /
     * {@code library_variable_ccode} accessor.
     */
    private static @Nullable String ccodeOf(ICodeList aCodelist)
    {
        return metaString(aCodelist, MetadataKeys.CODELIST_CONCEPT_ID).orElse(null);
    }


    /**
     * The resolved codelist's term submission values as a JSON-encoded list (the {@code isList()}
     * channel decoded by {@code ExprCompiler}).
     */
    private static String codelistCodedValues(ICodeList aCodelist)
    {
        return DefineMetadataListCodec.encode(aCodelist.getEntries().stream()
                .map(ICodelistEntry::getCodeValue).filter(Objects::nonNull).toList());
    }


    /**
     * The resolved codelist's term concept ids (NCI C-codes) as a JSON-encoded list, or
     * {@code null} when no term exposes a concept id. Backs the
     * {@code var_codelist_coded_codes("LIBRARY")} ADaM code accessor.
     */
    private static @Nullable String codelistCodedCodes(ICodeList aCodelist)
    {
        List<String> codes = aCodelist.getEntries().stream().map(ICodelistEntry::getConceptId)
                .filter(Objects::nonNull).toList();
        return codes.isEmpty() ? null : DefineMetadataListCodec.encode(codes);
    }


    /**
     * G-515 (MC-D1): the members' term submission values — their union, member order then term
     * order, first occurrence kept — as a JSON-encoded list.
     */
    private static String codelistCodedValues(List<ICodeList> aMembers)
    {
        Set<String> values = new LinkedHashSet<>();
        for (ICodeList member : aMembers)
        {
            for (ICodelistEntry entry : member.getEntries())
            {
                if (entry.getCodeValue() != null)
                {
                    values.add(entry.getCodeValue());
                }
            }
        }
        return DefineMetadataListCodec.encode(List.copyOf(values));
    }


    /**
     * G-515 (MC-D1): the members' term concept ids, a union kept apart from the values' (a value
     * two members carry under two codes lists both codes), or {@code null} when no term exposes
     * one.
     */
    private static @Nullable String codelistCodedCodes(List<ICodeList> aMembers)
    {
        Set<String> codes = new LinkedHashSet<>();
        for (ICodeList member : aMembers)
        {
            for (ICodelistEntry entry : member.getEntries())
            {
                if (entry.getConceptId() != null)
                {
                    codes.add(entry.getConceptId());
                }
            }
        }
        return codes.isEmpty() ? null : DefineMetadataListCodec.encode(List.copyOf(codes));
    }

    /** The two JSON-encoded term lists of one resolved codelist (G-514, CS-D8). */
    private record TermLists(String synonyms, String prefTerms)
    {
    }

    /**
     * G-514 ({@code PLAN-corej-engine-cdash-codelist-synonyms} CS-D5): the resolved codelists' term
     * synonyms ({@link #termSynonyms}: present, non-blank, stored order) and term NCI preferred
     * terms ({@link ICodelistEntry#getDecodeValue()}, a blank one absent — a builder with no
     * preferred term substitutes {@code ""}, as {@code LibraryLists}' {@code blankToNull}
     * documents), each flattened in member order then stored term order (G-515 MC-D2: the field's
     * union), de-duplicated with the first occurrence kept, verbatim (no case folding, no
     * trimming). Term level only: the codelists' own synonyms and preferred terms are not included.
     * The same projection as {@code codelist_terms(codelists=[members…], level="term",
     * returntype="synonym" | "pref_term")}.
     */
    private static TermLists termListsOf(List<ICodeList> aMembers)
    {
        Set<String> synonyms = new LinkedHashSet<>();
        Set<String> prefTerms = new LinkedHashSet<>();
        for (ICodeList member : aMembers)
        {
            for (ICodelistEntry entry : member.getEntries())
            {
                synonyms.addAll(termSynonyms(entry));
                String prefTerm = entry.getDecodeValue();
                if (prefTerm != null && !prefTerm.isBlank())
                {
                    prefTerms.add(prefTerm);
                }
            }
        }
        return new TermLists(DefineMetadataListCodec.encode(List.copyOf(synonyms)),
                DefineMetadataListCodec.encode(List.copyOf(prefTerms)));
    }


    private static @Nullable String classNameOf(IDataTableMetadata aTable)
    {
        String value = aTable.getClassName();
        return value != null ? value : metaString(aTable, MetadataKeys.CLASS_NAME).orElse(null);
    }


    private static @Nullable String structureOf(IDataTableMetadata aTable)
    {
        String value = aTable.getStructure();
        return value != null ? value
                : metaString(aTable, MetadataKeys.DATASET_STRUCTURE).orElse(null);
    }


    private static Optional<String> metaString(IMetadataElement aElement, String aKey)
    {
        return aElement.getMetaValue(aKey).map(Object::toString).filter(s -> !s.isEmpty());
    }


    private static Optional<Boolean> metaBoolean(IMetadataElement aElement, String aKey)
    {
        return aElement.getMetaValue(aKey).map(value ->
        {
            if (value instanceof Boolean b)
            {
                return b;
            }
            return Boolean.parseBoolean(String.valueOf(value));
        });
    }


    private static void putIfPresent(Map<String, String> aMap, String aKey, @Nullable String aValue)
    {
        if (aValue != null && !aValue.isEmpty())
        {
            aMap.put(aKey, aValue);
        }
    }

}
