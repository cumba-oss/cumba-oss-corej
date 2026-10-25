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
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;
import lombok.CustomLog;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.metadata.store.StoredClass;
import net.cumba.corej.core.metadata.store.StoredCodelist;
import net.cumba.corej.core.metadata.store.StoredCtPackage;
import net.cumba.corej.core.metadata.store.StoredDataStructure;
import net.cumba.corej.core.metadata.store.StoredDataset;
import net.cumba.corej.core.metadata.store.StoredProduct;
import net.cumba.corej.core.metadata.store.StoredTerm;
import net.cumba.corej.core.metadata.store.StoredVariable;
import net.cumba.corej.core.metadata.store.StoredVariableSet;
import net.cumba.corej.define.conformance.ct.CodelistClass;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.ICodeList;
import net.cumba.datatable.metadata.ICodelistEntry;
import net.cumba.datatable.metadata.IColumnMetadata;
import net.cumba.datatable.metadata.IDataTableMetadata;
import net.cumba.datatable.metadata.IMetadataElement;
import net.cumba.datatable.metadata.IMetadataLibrary;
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
public final class MetadataLibraryProvider implements MetadataProvider
{

    private static final String ROLE_IDENTIFIER = "Identifier";

    private static final String ROLE_RECORD_QUALIFIER = "Record Qualifier";

    private static final String ATTR_NAME = "name";

    private static final String ATTR_ROLE = "role";

    private static final String ATTR_ORDINAL = "ordinal";

    private static final String ATTR_LABEL = "label";

    private static final String ATTR_SIMPLE_DATATYPE = "simpleDatatype";

    private static final String VAR_USUBJID = "USUBJID";

    private static final String DOMAIN_SUPPQUAL = "SUPPQUAL";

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

    /**
     * <b>Fix #373</b> — the codelist family, i.e. exactly the attributes {@code columnToMap}
     * derives from a column's <em>bound codelist</em> and that leg 2's class walk cannot know.
     * These are the keys {@link #withCanonicalCodelist} back-fills from the canonical name.
     *
     * <p>
     * ⚠ Keep in sync with {@code columnToMap}. Adding a codelist-derived attribute there without
     * adding it here silently reintroduces the gap for {@code SUPP--}/{@code SQ--}/{@code AP--} —
     * the exact defect this list exists to close.
     * </p>
     */
    private static final List<String> CODELIST_ATTRIBUTES = List.of("codelist", "ccode",
            "codelist_coded_values", "codelist_coded_codes", "codelist_extensible");

    private static final String CLASS_FINDINGS_ABOUT = "FINDINGS ABOUT";

    private static final String CLASS_ASSOCIATED_PERSONS = "ASSOCIATED PERSONS";

    /**
     * FU-4: synthetic class token for a genuinely structure-less ADaM dataset (ADAMOTHER). Returned
     * by {@link #getDatasetClass(String, String, Set)} only when the run family is ADaM and every
     * resolution tier fell through, so that rules scoping {@code Scope.Classes.Include:["ADAM
     * OTHER"]} can still reach such datasets (Fix #41 strict-on-null would otherwise make them
     * unreachable by any Classes-scoped rule). Mirrors the Python
     * {@code rule_processor.rule_applies_to_class} "ADAM OTHER" fallback.
     */
    private static final String CLASS_ADAM_OTHER = "ADAM OTHER";

    /**
     * Product {@code class} strings that denote a structure token under a different spelling —
     * upper-cased keys, {@link AdamDataStructureDetector} tokens as values.
     *
     * <p>
     * The CDISC Library renamed the ADaM structure classes at {@code adamig-1-3}. Every other
     * {@code class} value in every ADaM product is already a detector token verbatim, so the first
     * three entries cover every product measured on 2026-08-27:
     * {@code adamig-1-0}/{@code 1-1}/{@code 1-2} ({@code ADSL}, {@code BDS}) and
     * {@code adam-occds-1-0} ({@code OCCDS}).
     * </p>
     *
     * <p>
     * ⭐ <b>{@code ADAE} is the fourth, and it does not travel alone.</b> {@code adam-adae-1-0}
     * publishes its single structure under the class {@code "ADAE"}, which is a spelling of the
     * occurrence data structure and nothing else — without the alias, declaring
     * {@code adam/adam-adae-1-0} is a <b>silent no-op</b>: no token reaches it. ⛔⛔ But the alias
     * alone is a false-positive machine. {@code ADAE} publishes {@code subClass == null}, so the
     * moment it shares the {@code OCCURRENCE DATA STRUCTURE} token with a base structure, the
     * governing chain reads it as a <em>base</em> and {@code required_variables()} demands its 5
     * AE-specific {@code Req} names ({@code AETERM}, {@code AEDECOD}, {@code AEBODSYS},
     * {@code AESER}, {@code AESEQ}) of <b>every</b> occurrence dataset — ADCM, ADMH, everything.
     * {@link #SUBCLASS_OVERRIDES} is what stops that, and the two entries must never be separated:
     * before the alias, {@code ADAE} was harmless only because it shared a token with nothing.
     * </p>
     */
    private static final Map<String, String> ADAM_CLASS_ALIASES = Map.of(//
            "ADSL", AdamDataStructureDetector.ADSL, //
            "BDS", AdamDataStructureDetector.BDS, //
            "OCCDS", AdamDataStructureDetector.OCCDS, //
            "ADAE", AdamDataStructureDetector.OCCDS);

    /**
     * A structure identified by the product that publishes it and its own name — the key shape of
     * {@link #STRUCTURE_CLASS_OVERRIDES} and {@link #SUBCLASS_OVERRIDES}.
     *
     * <p>
     * ⚠ Keyed on {@code (cacheKey, structureName)} rather than on the bare name so an override can
     * never leak onto a like-named structure in another product: {@code adamig-1-3} also publishes
     * a {@code BDS}, and {@code adam-occds-1-1} an {@code AE}.
     * </p>
     *
     * @param cacheKey
     *            the declaring product's {@code standards/...} cache key
     * @param structureName
     *            the structure's published {@code name}, canonicalised (trimmed, upper-cased)
     */
    private record StructureRef(String cacheKey, String structureName)
    {

        static StructureRef of(String aCacheKey, @Nullable String aStructureName)
        {
            return new StructureRef(aCacheKey.trim().toLowerCase(Locale.ROOT),
                    aStructureName == null ? "" : aStructureName.trim().toUpperCase(Locale.ROOT));
        }
    }

    /**
     * Published structures whose {@code class} is <b>null</b>, with the class the published content
     * establishes. Without an entry here such a structure is skipped outright by
     * {@link #adamStructuresForToken} and is unreachable by any token.
     *
     * <p>
     * One case today: {@code adam-tte-1-0}'s {@code BDS for TTE} publishes no class at all.
     * {@code BASIC DATA STRUCTURE} is not a guess — {@code adamig-1-3/TTE} publishes exactly that
     * class for the same concept, the structure carries {@code CNSR} (the engine's own TTE
     * signature column), and its six {@code Req} names ({@code AVAL}, {@code PARAM},
     * {@code PARAMCD}, {@code STUDYID}, {@code TRTP}, {@code USUBJID}) are BDS's own.
     * </p>
     */
    private static final Map<StructureRef, String> STRUCTURE_CLASS_OVERRIDES = Map.of(
            StructureRef.of("standards/adam/adam-tte-1-0", "BDS for TTE"),
            AdamDataStructureDetector.BDS);

    /**
     * Published structures whose {@code subClass} is <b>null</b> but whose identity as a
     * specialisation is established by their published variable content.
     *
     * <p>
     * ⛔⛔ <b>This is why "null {@code subClass} ⇒ base" is wrong.</b> A null {@code subClass} is an
     * absence of information, not a statement of base-ness, and {@link #governingChain} necessarily
     * reads it as one. Corroboration, measured 2026-08-27 against the pickle cache:
     * </p>
     * <ul>
     * <li>{@code adam-adae-1-0/ADAE} — <b>0</b> {@code core} conflicts against the {@code OCCDS}
     * base across 48 shared names (vs <b>7</b> against {@code adam-occds-1-1/AE}), and of its 37
     * unique variables <b>5 are {@code Req} and all 5 are AE-specific</b>. It is an
     * {@code ADVERSE EVENT} structure.</li>
     * <li>{@code adam-tte-1-0/BDS for TTE} — publishes {@code CNSR} and BDS's own {@code Req} set;
     * {@code adamig-1-3/TTE} publishes {@code TIME-TO-EVENT} for the same concept.</li>
     * </ul>
     *
     * <p>
     * ⚑ This is <b>not</b> synthesis (ruling 4). Ruling 4 forbids inventing metadata CDISC never
     * published — a label for {@code APAE}. Classifying a <em>published</em> structure into the
     * <em>published</em> vocabulary is a vocabulary alias, the same move
     * {@link #ADAM_CLASS_ALIASES} already makes for {@code adam-occds-1-0}'s class {@code "OCCDS"}.
     * </p>
     */
    private static final Map<StructureRef, String> SUBCLASS_OVERRIDES = Map.of(//
            StructureRef.of("standards/adam/adam-adae-1-0", "ADAE"),
            AdamSubclassDetector.ADVERSE_EVENT, //
            StructureRef.of("standards/adam/adam-tte-1-0", "BDS for TTE"),
            AdamSubclassDetector.TIME_TO_EVENT);

    private final IMetadataLibrary library;

    private final @Nullable StoredProduct sdtmProduct;

    /**
     * Optional SDTM Model product (response from {@code /mdr/sdtm/{version}}), separate from the IG
     * product. Used by Fix #61 to resolve {@code SUPPQUAL} (and {@code SQ*}) variables via the
     * Model's {@code Relationship} class when the IG's {@code SUPPQUAL} dataset has empty
     * {@code datasetVariables}. May be {@code null} — the resolver then falls through to the
     * canonical hard-coded SUPPQUAL list (Fix #61 tier C).
     */
    private final @Nullable StoredProduct sdtmModelProduct;

    /**
     * Declared ADaM products, in the user's precedence order (ruling 1 of
     * {@code plans/done/PLAN-metadata-product-selection.md}: first-match-wins). Never {@code null};
     * may be empty (an SDTM/Define-only provider). Each entry carries the {@code standards/...}
     * cache key it was declared under, so every answer is traceable to the product that supplied it
     * (provenance is not optional with N products).
     */
    private final List<DeclaredAdamProduct> adamProducts;

    private final @Nullable String standardName;

    private final @Nullable String standardVersion;

    private final boolean libraryFailed;

    /**
     * The CT package id this provider was configured with (e.g. {@code "sdtmct-2024-09-27"}), or
     * {@code null} when no CT package was supplied. Paired with {@link #configuredCtPackage}.
     */
    private final @Nullable String configuredCtPackageId;

    /**
     * The pre-fetched {@link StoredCtPackage} for {@link #configuredCtPackageId}, used by
     * {@link #getCodelistAttribute(String, String)} when the requested id matches the configured
     * one. {@code null} when no CT package was supplied.
     */
    private final @Nullable StoredCtPackage configuredCtPackage;

    /**
     * Loader for CT packages other than the configured one (e.g. when a {@code TS} row references a
     * different version than {@code config.ct_packages[0]}). Backed by the unified metadata store
     * ({@code MetadataStore.ctPackage(id)}). {@code null} for the study-only / Define-XML provider
     * ({@link #forDefine}), the ADaM product-list constructor and {@link #degraded}; the one
     * production SDTM path, {@code StoreMetadataProviderFactory.forSdtm}, always passes the store's
     * loader.
     */
    private final @Nullable Function<String, Optional<StoredCtPackage>> ctPackageLoader;

    /**
     * Memoised {@link LibraryTemplates.Candidates} per {@code structures|subclasses} token set —
     * derived data only, so the instance stays effectively immutable and safe for concurrent use.
     */
    private final Map<CandidatesKey, LibraryTemplates.Candidates> candidatesCache = new ConcurrentHashMap<>();

    /** Memoised entries per structure, keyed by {@link SourcedStructure#describe()}. */
    private final Map<String, List<LibraryTemplates.Entry>> entriesCache = new ConcurrentHashMap<>();

    /**
     * Memoised {@link #getCodelistsOfClass} answers per requested class and role — derived data
     * only, built once per key by {@code computeIfAbsent} over {@code library.getCodelists()}, so
     * no rule or row rescans the CT ({@code PLAN-ct-class-exemption-data-rules} §4.2).
     */
    private final Map<CodelistClass, List<ICodeList>> codelistsByClassCache = new ConcurrentHashMap<>();

    /**
     * One declared ADaM product with its provenance: the {@code standards/...} cache key it was
     * declared under (e.g. {@code standards/adam/adamig-1-3}) and the fetched product.
     */
    public record DeclaredAdamProduct(String cacheKey, StoredProduct product)
    {

        public DeclaredAdamProduct
        {
            Objects.requireNonNull(cacheKey, "cacheKey");
            Objects.requireNonNull(product, "product");
        }

    }


    /**
     * One published data structure together with the declared product that supplied it.
     *
     * <p>
     * ⚠⚠ <b>Provenance is per structure, not per answer</b> (plan Phase 8). Candidate structures
     * for a token are pooled across <em>all</em> declared products, so a single resolved list can
     * draw its governing tier from one product and the base behind it from another. Carrying the
     * cache key on each structure is what keeps every contributing structure traceable to the
     * product that published it — in the logs, and in the override lookups
     * ({@link #SUBCLASS_OVERRIDES}, {@link #STRUCTURE_CLASS_OVERRIDES}), which are keyed by product
     * precisely so they cannot leak onto a like-named structure elsewhere.
     * </p>
     */
    private record SourcedStructure(String cacheKey, StoredDataStructure structure)
    {

        /** {@code NAME@standards/...} — the provenance token used in log lines. */
        String describe()
        {
            return (structure.name() == null ? "?" : structure.name()) + "@" + cacheKey;
        }
    }


    /**
     * One rung of the governing chain: every structure of a single specificity level
     * ({@code subClass}, or {@code null} for the base rung) supplied by <b>one</b> declared
     * product.
     *
     * <p>
     * Specificity orders the chain; the user's product order is only the <b>tie-break among equal
     * specificity</b> (plan Phase 8, ruling 1 × ruling 2). So the first declared product that
     * publishes anything at a level supplies that whole level, and the union that survives inside a
     * rung is a union among <em>that product's</em> equally-specific structures.
     * </p>
     */
    private record ChainTier(@Nullable String subClass, String cacheKey,
            List<SourcedStructure> structures)
    {
    }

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
     * enrichment is preserved. Used by {@code StoreMetadataProviderFactory.forSdtm}.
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
        library = Objects.requireNonNull(aLibrary, "library");
        sdtmProduct = aSdtmProduct;
        sdtmModelProduct = aSdtmModelProduct;
        adamProducts = List.copyOf(aAdamProducts);
        standardName = aStandardName;
        standardVersion = aStandardVersion;
        libraryFailed = aLibraryFailed;
        configuredCtPackageId = aCtPackageId;
        configuredCtPackage = aCtPackage;
        ctPackageLoader = aCtPackageLoader;
    }


    /**
     * Builds a provider whose class-hierarchy accessors signal "library not available" while still
     * delegating non-class-hierarchy queries to the underlying {@code aLibrary}. The {@code aCause}
     * is logged once at WARN with the runtime entry point's surrounding context.
     */
    public static MetadataLibraryProvider degraded(IMetadataLibrary aLibrary, Throwable aCause)
    {
        LOGGER.log(System.Logger.Level.WARNING,
                "CDISC Library product fetch failed; class-hierarchy queries will be reported as "
                        + "library-not-available. Cause: {0}",
                aCause != null ? String.valueOf(aCause) : "<null>");
        return new MetadataLibraryProvider(aLibrary, null, null, List.of(), null, null, true, null,
                null, null);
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
     * ⚠ Not an interface member any more: {@code MetadataProvider.getVersion()} was retired with
     * PLAN-retire-dead-multi-match-lookup U5 (D-A3, 2026-09-25) because no production path asks a
     * provider for its version. The accessor stays on this class because the value is a configured
     * input the public factories still accept and the tests pin that it is honoured; dropping the
     * parameter through those factories is a follow-on, not part of the retirement.
     * </p>
     */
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

    // ------------------------------------------------------------------
    // Variable queries
    // ------------------------------------------------------------------


    @Override
    public List<String> getRequiredVariables(String aDomain)
    {
        if (!hasSdtmProduct())
        {
            return columnNamesWhere(aDomain, col -> "Req".equals(coreOf(col)));
        }
        return resolvedNamesWhereCore(aDomain, "Req"::equals);
    }


    @Override
    public List<String> getExpectedVariables(String aDomain)
    {
        if (!hasSdtmProduct())
        {
            return columnNamesWhere(aDomain, col ->
            {
                String core = coreOf(col);
                return "Req".equals(core) || "Exp".equals(core);
            });
        }
        return resolvedNamesWhereCore(aDomain, core -> "Req".equals(core) || "Exp".equals(core));
    }


    @Override
    public List<String> getColumnOrder(String aDomain)
    {
        if (!hasSdtmProduct())
        {
            return columnsOf(aDomain).stream().map(IColumnMetadata::getName).toList();
        }
        // Domain-string entry point: no dataset, so no DatasetInHand (CDW-D2 (b)).
        return namesOf(buildResolvedSdtm(aDomain, null));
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
        return adamProducts.stream().map(DeclaredAdamProduct::cacheKey).toList();
    }


    @Override
    public @Nullable List<String> getRequiredVariablesForStructure(String aStructureToken,
            List<String> aSubclassTokens)
    {
        return adamNamesWhereCore(aStructureToken, aSubclassTokens, "Req"::equals);
    }


    @Override
    public @Nullable List<String> getExpectedVariablesForStructure(String aStructureToken,
            List<String> aSubclassTokens)
    {
        // ADaM has no `Exp` core value at all (Req / Cond / Perm), so this is deliberately the
        // same predicate as the Required accessor rather than a widened one. See
        // MetadataProvider#getExpectedVariablesForStructure.
        return adamNamesWhereCore(aStructureToken, aSubclassTokens,
                core -> "Req".equals(core) || "Exp".equals(core));
    }


    /**
     * <b>Ruling 2 — the published {@code subClass} selects the governing structure.</b> The
     * published variable names for {@code aStructureToken} whose {@code core} satisfies
     * {@code aCorePredicate}, or {@code null} when no declared product has an <em>applicable</em>
     * structure for that token.
     *
     * <h4>The precedence chain, first tier wins per name</h4>
     *
     * <ol>
     * <li>the structures whose {@link StoredDataStructure#subClass()} equals a detected subclass
     * token, one tier per token in {@code aSubclassTokens} order (most specific first);</li>
     * <li>the <b>base</b> structures for the token — those publishing no {@code subClass}.</li>
     * </ol>
     *
     * <p>
     * ⭐ <b>The candidates are pooled across every declared product</b> (plan Phase 8). Specificity
     * decides the chain; the user's product order is the tie-break <em>among equal specificity
     * only</em>. So {@code -mp adam/adamig-1-3,adam/adam-nca-1-0} resolves an NCA dataset's
     * {@code BASIC DATA STRUCTURE} through {@code adam-nca-1-0}'s {@code ADNCA} even though
     * {@code adamig-1-3} — declared first — publishes a base BDS. Before Phase 8 the lookup
     * returned on the first product having <em>any</em> structure for the token and ran the chain
     * inside it, so that declaration silently resolved against the base BDS and the supplement was
     * never consulted. Ruling 2 is about <b>structures</b>, not products.
     * </p>
     *
     * <p>
     * ⚠ The chain <b>governs, it does not replace</b>. A tier claims every name it publishes —
     * whatever that name's {@code core} — and a later tier may neither re-state it nor overrule it;
     * but a name no earlier tier published still resolves from the tier behind it. So with
     * {@code adam-occds-1-1} and a detected {@code ADVERSE EVENT}: {@code --SEQ} is {@code Req}
     * because {@code AE} says so (the base {@code OCCDS} says {@code Cond} and is overruled), while
     * {@code CMTRT} — published only by {@code OCCDS} — is still Required.
     * </p>
     *
     * <p>
     * ⚠⚠ With <b>no</b> detected subclass the chain starts at step 2: <b>base structures only,
     * never the union</b>. That is the majority case, and it is what retires the silent
     * most-strict-wins merge this method used to perform — under which {@code adam-occds-1-1} made
     * {@code AEDECOD} and {@code --SEQ} Required of <em>every</em> occurrence dataset, because
     * <em>some</em> contributing structure said {@code Req}.
     * </p>
     *
     * <p>
     * The union survives <b>only inside one tier</b> — contributors of equal specificity (the same
     * {@code subClass}, or all of them base) — and is still logged there, so a product in which two
     * equally-specific structures genuinely disagree surfaces rather than averaging quietly.
     * </p>
     *
     * <p>
     * ⛔ <b>An empty chain is {@code null}, never an empty list.</b> A token can resolve to
     * structures that are <em>all</em> subclass-specific and none of them the dataset's — e.g.
     * {@code adam-nca-1-0} publishes {@code BASIC DATA STRUCTURE} only as
     * {@code NON-COMPARTMENTAL ANALYSIS}, so a plain BDS dataset has nothing applicable there.
     * Returning {@code List.of()} would say <em>"this structure requires nothing"</em> and pass the
     * rule vacuously; {@code null} says <em>"no such structure here"</em> and lets the Library
     * walks' outer token chain try the next token, then SKIP loudly.
     * </p>
     *
     * <p>
     * ⚠ Since Phase 8 that emptiness is a statement about <b>every</b> declared product, not about
     * the first one to mention the token: the chain is empty only when no declared product
     * publishes an applicable structure. A plain BDS dataset under
     * {@code -mp adam/adam-nca-1-0,adam/adamig-1-3} therefore resolves against {@code adamig-1-3}'s
     * base BDS instead of going {@code null} on {@code adam-nca-1-0}'s subclass-only structure.
     * </p>
     *
     * <p>
     * ⚠⚠ Reads {@code adamProducts} <b>directly</b>, never {@code library}. That is the whole
     * point. On an ADaM run without a CT package the pre-P4 API builder bound {@code library} to
     * the <em>study</em>, whose columns carry no {@code core} attribute — so the domain-keyed
     * {@link #getRequiredVariables} returns an empty list for <em>every</em> dataset, {@code ADSL}
     * included, and the rule passes green with the defect present.
     * </p>
     *
     * <p>
     * Ordering mirrors {@link CdiscLibraryMetadataLibrary#fromStoredAdam}: variable sets flattened
     * in declaration order, then sorted by ordinal, so a reported list reads in the standard's own
     * order — now tier by tier, the governing structure's names first. Duplicates are dropped,
     * first occurrence winning.
     * </p>
     */
    private @Nullable List<String> adamNamesWhereCore(String aStructureToken,
            List<String> aSubclassTokens, Predicate<@Nullable String> aCorePredicate)
    {
        if (!hasAdamProduct() || aStructureToken == null)
        {
            return null;
        }
        List<ChainTier> chain = governingTiers(aStructureToken, aSubclassTokens);
        if (chain.isEmpty())
        {
            return null;
        }
        Set<String> out = new LinkedHashSet<>();
        Set<String> governed = new HashSet<>();
        for (ChainTier tier : chain)
        {
            if (tier.structures().size() > 1)
            {
                LOGGER.log(System.Logger.Level.INFO,
                        "Structure token {0} maps to {1} equally-specific data structures in {2} "
                                + "({3}, subClass {4}); their published variables are unioned",
                        aStructureToken, tier.structures().size(), tier.cacheKey(),
                        tier.structures().stream()
                                .map(s -> s.structure().name() == null ? "?" : s.structure().name())
                                .toList(),
                        tier.subClass());
            }
            Set<String> claimed = new LinkedHashSet<>();
            for (SourcedStructure sourced : tier.structures())
            {
                StoredDataStructure ds = sourced.structure();
                List<StoredVariable> flattened = new ArrayList<>();
                for (StoredVariableSet set : ds.variableSets())
                {
                    flattened.addAll(set.variables());
                }
                for (StoredVariable v : sortAdamByOrdinal(flattened))
                {
                    String name = v.name();
                    if (name == null || governed.contains(name))
                    {
                        // Governed by a more specific tier: its `core` there is the answer, and
                        // this tier may neither re-state nor overrule it. This is the line that
                        // retires most-strict-wins.
                        continue;
                    }
                    claimed.add(name);
                    if (aCorePredicate.test(v.core()))
                    {
                        out.add(name);
                    }
                }
            }
            governed.addAll(claimed);
        }
        return List.copyOf(out);
    }


    /**
     * ⭐⭐ <b>The single entry point to cross-product structure resolution.</b> Pools every declared
     * product's structures for {@code aStructureToken}, runs {@link #governingChain} over the
     * pooled set, announces provenance, and returns the resulting tiers most-specific-first. Empty
     * when no declared product publishes the token at all, and equally empty when the token exists
     * only under subclasses this dataset does not have (plan §3d — that emptiness is a statement
     * about <em>every</em> declared product, and is deliberately not distinguishable from "no
     * product has it": both mean "treat the structure as absent").
     *
     * <p>
     * ⛔⛔ <b>Phase 11 finding F1 — this method exists so there is exactly ONE of it.</b> Phase 8
     * fixed the ordering defect inside {@link #adamNamesWhereCore} only. Its neighbours
     * {@code findStoredDataStructureByClassName} and {@code adamDataStructureFor} had been widened
     * from one product to N in Phase 2 and left as plain first-match-wins walks over the raw
     * published {@code class} string — no specificity, no {@link #ADAM_CLASS_ALIASES}, no
     * product-keyed overrides. Measured: {@code -mp adam/adam-nca-1-0,adam/adamig-1-3} on a plain
     * BDS dataset resolved against {@code ADNCA}, while the reverse declaration order resolved
     * against {@code BDS} — the same defect Phase 8 had just retired one method away. Both
     * neighbours now route through here, so "the answer must not depend on declaration order" holds
     * for the domain-keyed accessors too, not only for the structure-keyed ones.
     * </p>
     *
     * @param aStructureToken
     *            a canonical {@link AdamDataStructureDetector#STRUCTURE_TOKENS} token
     * @param aSubclassTokens
     *            the dataset's detected subclass tokens, most specific first; may be empty, in
     *            which case only the base tier can govern
     */
    private List<ChainTier> governingTiers(String aStructureToken, List<String> aSubclassTokens)
    {
        List<SourcedStructure> pooled = adamStructuresForToken(aStructureToken);
        if (pooled.isEmpty())
        {
            return List.of();
        }
        List<ChainTier> chain = governingChain(pooled, aSubclassTokens);
        if (chain.isEmpty())
        {
            LOGGER.log(System.Logger.Level.INFO,
                    "Structure token {0} exists in the declared product(s) {1} only under "
                            + "subclasses this dataset does not have ({2} published, {3} "
                            + "detected); treating the structure as absent rather than as "
                            + "requiring nothing",
                    aStructureToken,
                    pooled.stream().map(SourcedStructure::cacheKey).distinct().toList(),
                    pooled.stream().map(s -> s.describe() + " ("
                            + subClassOf(s.cacheKey(), s.structure()) + ")").toList(),
                    aSubclassTokens);
            return List.of();
        }
        logPooledProvenance(aStructureToken, chain);
        return chain;
    }


    /**
     * The governing chain for {@code aPooled} — the candidate structures for one token, pooled
     * across <b>every</b> declared product in the user's precedence order. One tier per detected
     * subclass token that some structure publishes (in {@code aSubclassTokens} order, most specific
     * first), then a final tier of the base structures (those publishing no {@code subClass}).
     * Empty tiers are omitted, and a structure whose {@code subClass} is <b>not</b> among the
     * detected tokens is excluded altogether — it describes a dataset this is not.
     *
     * <p>
     * ⭐ <b>Specificity is the primary key; the user's product order is only the tie-break among
     * equal specificity</b> (plan Phase 8). Each tier is therefore supplied by exactly one product
     * — {@link #tierAt} picks the first declared product publishing anything at that level — but
     * <em>different</em> tiers may come from different products, which is the whole point: a
     * supplement's specialisation governs even when the base product is declared first.
     * </p>
     *
     * <p>
     * ⚠ {@code subClass == null} is read as <em>base</em> here, which is right for every product
     * that pairs a base with its specialisations. It is <b>not</b> universally true —
     * {@code adam-adae-1-0}'s {@code ADAE} publishes no {@code subClass} and is emphatically not a
     * base. {@link #SUBCLASS_OVERRIDES} supplies the missing value for the two known cases, which
     * is why this method reads its subclass through
     * {@link #subClassOf(String, StoredDataStructure)} rather than off the structure directly; that
     * indirection is what keeps {@code ADAE → OCCURRENCE DATA STRUCTURE} from turning every
     * occurrence dataset into an adverse-event one. Since the pool spans products, the subclass is
     * resolved against <b>each structure's own</b> supplying product, so a product-keyed override
     * can never fire on another product's like-named structure.
     * </p>
     */
    private static List<ChainTier> governingChain(List<SourcedStructure> aPooled,
            List<String> aSubclassTokens)
    {
        List<ChainTier> chain = new ArrayList<>();
        Set<String> seenTokens = new LinkedHashSet<>();
        for (String raw : aSubclassTokens != null ? aSubclassTokens : List.<String> of())
        {
            if (raw == null || raw.isBlank())
            {
                continue;
            }
            String token = raw.trim().toUpperCase(Locale.ROOT);
            if (!seenTokens.add(token))
            {
                continue;
            }
            ChainTier tier = tierAt(aPooled, token);
            if (tier != null)
            {
                chain.add(tier);
            }
        }
        ChainTier base = tierAt(aPooled, null);
        if (base != null)
        {
            chain.add(base);
        }
        return List.copyOf(chain);
    }


    /**
     * The tier for one specificity level: the structures at that level published by the <b>first
     * declared product</b> that publishes any, or {@code null} when no pooled structure sits at the
     * level.
     *
     * <p>
     * ⚠⚠ <b>This is where ruling 1 lives after Phase 8.</b> Product order no longer decides which
     * product answers a <em>token</em> — that would hide a supplement's specialisation behind a
     * base product declared first. It decides which product answers a <em>specificity level</em>,
     * i.e. it is a tie-break between descriptions that are equally entitled to speak. When a later
     * product loses that tie-break it is logged, so the suppression is traceable rather than
     * silent.
     * </p>
     *
     * @param aPooled
     *            candidate structures for one token, in declared-product order
     * @param aSubClass
     *            the canonicalised subclass token, or {@code null} for the base level
     */
    private static @Nullable ChainTier tierAt(List<SourcedStructure> aPooled,
            @Nullable String aSubClass)
    {
        Map<String, List<SourcedStructure>> byProduct = new LinkedHashMap<>();
        for (SourcedStructure sourced : aPooled)
        {
            if (Objects.equals(aSubClass, subClassOf(sourced.cacheKey(), sourced.structure())))
            {
                byProduct.computeIfAbsent(sourced.cacheKey(), _ -> new ArrayList<>()).add(sourced);
            }
        }
        if (byProduct.isEmpty())
        {
            return null;
        }
        Map.Entry<String, List<SourcedStructure>> winner = byProduct.entrySet().iterator().next();
        if (byProduct.size() > 1)
        {
            LOGGER.log(System.Logger.Level.INFO,
                    "{0} declared products publish an equally-specific data structure (subClass "
                            + "{1}); {2} governs it by declaration order and {3} is not consulted "
                            + "at that specificity",
                    byProduct.size(), aSubClass != null ? aSubClass : "<base>", winner.getKey(),
                    byProduct.keySet().stream().skip(1).toList());
        }
        return new ChainTier(aSubClass, winner.getKey(), List.copyOf(winner.getValue()));
    }


    /**
     * Announces a resolved chain whose tiers were supplied by <b>more than one</b> declared
     * product, naming the product behind every contributing structure.
     *
     * <p>
     * ⚠⚠ <b>Provenance must survive pooling.</b> Before Phase 8 one answer came from one product
     * and the cache key on the match was the whole story. A pooled answer can mix products — the
     * governing tier from a supplement, the base behind it from the IG — and a finding that names
     * no product is not traceable back to the metadata that produced it. Single-product chains are
     * left unlogged: they are the overwhelming majority and their provenance is already the run's
     * single declared product.
     * </p>
     */
    private static void logPooledProvenance(String aStructureToken, List<ChainTier> aChain)
    {
        if (aChain.stream().map(ChainTier::cacheKey).distinct().count() < 2)
        {
            return;
        }
        List<String> contributors = new ArrayList<>();
        for (ChainTier tier : aChain)
        {
            for (SourcedStructure sourced : tier.structures())
            {
                contributors.add(sourced.describe() + " ("
                        + (tier.subClass() != null ? tier.subClass() : "base") + ")");
            }
        }
        LOGGER.log(System.Logger.Level.INFO,
                "Structure token {0} resolves across {1} declared products; contributing "
                        + "structures, most specific first: {2}",
                aStructureToken, aChain.stream().map(ChainTier::cacheKey).distinct().count(),
                contributors);
    }


    /**
     * A structure's {@code subClass}, canonicalised; {@code null} when it is a base structure.
     * Reads {@link #SUBCLASS_OVERRIDES} first — a published null is an <em>absence of
     * information</em>, and for the two structures listed there the published variable content
     * supplies what the field omits. Public so the authoring API's scope universe
     * ({@code RuleInsight}) reads a stored structure exactly as this provider does, rather than
     * through a parallel table (pack-2 review 8a-A F7).
     *
     * @param aCacheKey
     *            the declaring product's cache key ({@code standards/adam/...})
     * @param aStructure
     *            a published ADaM data structure
     * @return the canonical subclass, or {@code null} for a base structure
     */
    public static @Nullable String subClassOf(String aCacheKey, StoredDataStructure aStructure)
    {
        String override = SUBCLASS_OVERRIDES.get(StructureRef.of(aCacheKey, aStructure.name()));
        if (override != null)
        {
            return override;
        }
        String raw = aStructure.subClass();
        if (raw == null || raw.isBlank())
        {
            return null;
        }
        return raw.trim().toUpperCase(Locale.ROOT);
    }


    /**
     * The structure token {@code aStructure} maps onto — its published {@code class} run through
     * {@link #ADAM_CLASS_ALIASES}, or {@link #STRUCTURE_CLASS_OVERRIDES} when the product publishes
     * no class at all — or {@code null} when it maps to no
     * {@link AdamDataStructureDetector#STRUCTURE_TOKENS} token and is therefore invisible to every
     * lookup.
     *
     * <p>
     * ⚠⚠ <b>The single mapping choke point.</b> {@link #adamStructuresForToken} matches against it
     * and {@code DeclaredAdamProducts.assemble}'s declaration-time check (plan §6b) reports on it,
     * so "which structures can a token reach" and "which structures did we just tell the user are
     * unreachable" cannot drift apart.
     * </p>
     *
     * @param aCacheKey
     *            the declaring product's cache key — the override maps are keyed by it
     * @param aStructure
     *            a published ADaM data structure
     * @return the canonical structure token, or {@code null} when the structure maps to none
     */
    public static @Nullable String structureTokenOf(String aCacheKey,
            StoredDataStructure aStructure)
    {
        String override = STRUCTURE_CLASS_OVERRIDES
                .get(StructureRef.of(aCacheKey, aStructure.name()));
        if (override != null)
        {
            return override;
        }
        return canonicalStructureToken(aStructure.className());
    }


    /**
     * A published — or study-declared — ADaM {@code class} string reduced to its canonical
     * {@link AdamDataStructureDetector#STRUCTURE_TOKENS} token, or {@code null} when it maps to
     * none.
     *
     * <p>
     * ⚠⚠ <b>The alias step is the whole point.</b> The CDISC Library renamed the ADaM structure
     * classes at {@code adamig-1-3}: {@code 1-0}/{@code 1-1}/{@code 1-2} spell them {@code ADSL}
     * and {@code BDS}, {@code adam-occds-1-0} spells {@code OCCDS}, {@code adam-adae-1-0} spells
     * {@code ADAE}. A comparison against the raw string alone answers {@code 1-3} and silently
     * matches nothing for the older products.
     * </p>
     *
     * <p>
     * ⛔ <b>Phase 11 finding F1.</b> This was inlined in {@link #structureTokenOf} while
     * {@code findStoredDataStructureByClassName} compared raw {@code class} strings and
     * {@code adamClassForDomain} returned one verbatim — so declaring {@code adam/adam-adae-1-0}
     * made {@code getDatasetClass("ADAE")} answer the raw {@code "ADAE"}, which is in no token
     * vocabulary any consumer knows (the Library walks' class-keyed grouping,
     * {@code LibraryValidator}'s AP-inherit walk, {@code ScopeMatcher.describeClassMismatch}).
     * Factoring it here makes the mapping a single implementation shared by every caller.
     * </p>
     */
    static @Nullable String canonicalStructureToken(@Nullable String aPublishedClass)
    {
        if (aPublishedClass == null || aPublishedClass.isBlank())
        {
            return null;
        }
        String upper = aPublishedClass.trim().toUpperCase(Locale.ROOT);
        String canonical = ADAM_CLASS_ALIASES.getOrDefault(upper, upper);
        return AdamDataStructureDetector.STRUCTURE_TOKENS.contains(canonical) ? canonical : null;
    }


    /**
     * Every {@link StoredDataStructure} any declared product publishes for {@code aStructureToken},
     * <b>pooled across all of them</b> and carrying each one's supplying product. Structures appear
     * in declared-product order, and within a product in the product's own order. Empty when no
     * declared product defines a structure for the token.
     *
     * <p>
     * ⛔ <b>Phase 8 — this method used to stop at the first product that yielded anything</b>, and
     * the subclass chain then ran inside that one product. With
     * {@code -mp adam/adamig-1-3,adam/adam-nca-1-0} and the token {@code BASIC DATA STRUCTURE},
     * {@code adamig-1-3}'s base BDS matched, the method returned, and {@code adam-nca-1-0}'s
     * {@code ADNCA} was <em>never seen</em> — an NCA dataset silently resolved against the base
     * structure. It only looked correct for {@code OCCDS} because {@code adamig-1-3} publishes no
     * occurrence structure at all. Pooling is what makes ruling 2 a statement about structures
     * rather than about products; ruling 1 survives as {@link #tierAt}'s tie-break among equal
     * specificity.
     * </p>
     *
     * <p>
     * ⚠⚠ <b>The alias map is mandatory, not a convenience.</b> The {@code class} strings were
     * renamed at {@code adamig-1-3}: {@code 1-0}/{@code 1-1}/{@code 1-2} spell them {@code ADSL}
     * and {@code BDS}, {@code 1-3} spells them {@code SUBJECT LEVEL ANALYSIS DATASET} and
     * {@code BASIC DATA STRUCTURE} (and {@code adam-occds-1-0} spells its {@code OCCDS} where
     * {@code adam-occds-1-1} spells {@code OCCURRENCE DATA STRUCTURE}). A resolver keyed on the raw
     * string alone answers {@code 1-3} and returns silently nothing for the three older versions —
     * the same silent-empty failure the {@code lint-rules.py} version-key bug produced, which went
     * unnoticed from the day it was written.
     * </p>
     */
    private List<SourcedStructure> adamStructuresForToken(String aStructureToken)
    {
        String token = aStructureToken.trim().toUpperCase(Locale.ROOT);
        List<SourcedStructure> pooled = new ArrayList<>();
        for (DeclaredAdamProduct declared : adamProducts)
        {
            for (StoredDataStructure ds : declared.product().dataStructures())
            {
                if (token.equals(structureTokenOf(declared.cacheKey(), ds)))
                {
                    pooled.add(new SourcedStructure(declared.cacheKey(), ds));
                }
            }
        }
        return List.copyOf(pooled);
    }


    /** True when at least one ADaM product is declared and the library has not failed. */
    private boolean hasAdamProduct()
    {
        return !libraryFailed && !adamProducts.isEmpty();
    }


    /** True when an SDTM IG product is configured and the library has not failed. */
    private boolean hasSdtmProduct()
    {
        return !libraryFailed && sdtmProduct != null;
    }


    /**
     * Algorithm-B name filter by {@code core} attribute. Builds the IG-base + Model-merge resolved
     * list ({@link #buildResolvedSdtm}) and keeps the substituted names whose {@code core}
     * attribute satisfies {@code aCorePredicate}, preserving merge order.
     */
    private List<String> resolvedNamesWhereCore(String aDomain,
            Predicate<@Nullable String> aCorePredicate)
    {
        List<String> out = new ArrayList<>();
        for (ResolvedVariable v : buildResolvedSdtm(aDomain, null))
        {
            if (aCorePredicate.test(v.attributes().get("core")))
            {
                out.add(v.name());
            }
        }
        return Collections.unmodifiableList(out);
    }


    /**
     * EC-13 — the union of variable NAMES across every dataset the loaded SDTM IG product defines.
     * Walks {@code sdtmProduct.classes() → StoredClass.datasets() → StoredDataset.variables() →
     * name()} into an order-preserving {@link LinkedHashSet}, mirroring the Python reference
     * engine's {@code variable_names} (union of names over {@code variables_metadata}).
     *
     * @return the order-preserving union, or {@code null} when the library failed to load or no
     *         SDTM IG product is configured (⇒ the {@code variable_names} operation SKIPs the rule)
     */
    @Override
    public @Nullable List<String> getStandardVariableNames()
    {
        if (libraryFailed || sdtmProduct == null)
        {
            return null;
        }
        Set<String> names = new LinkedHashSet<>();
        for (StoredClass klass : sdtmProduct.classes())
        {
            for (StoredDataset ds : klass.datasets())
            {
                for (StoredVariable v : ds.variables())
                {
                    if (v.name() != null)
                    {
                        names.add(v.name());
                    }
                }
            }
        }
        return List.copyOf(names);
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
     * EC-14 layer (i) — the canonical union of standard dataset (domain) NAMES: the IG product's
     * datasets ({@code sdtmProduct.classes() → StoredClass.datasets() → name()}) unioned with the
     * SDTM Model product's top-level datasets ({@code sdtmModelProduct.datasets() → name()}),
     * preserving order via a {@link LinkedHashSet}. Mirrors the Python reference engine's
     * {@code standard_domains} ({@code standard ∪ model dataset_names}).
     *
     * @return the order-preserving union, or {@code null} when the library failed to load or no
     *         SDTM IG product is configured (⇒ the {@code standard_domains} operation SKIPs the
     *         rule; e.g. an ADaM run, which carries no SDTM product, until P5b)
     */
    @Override
    public @Nullable List<String> getStandardDatasetNames()
    {
        if (libraryFailed || sdtmProduct == null)
        {
            return null;
        }
        Set<String> names = new LinkedHashSet<>();
        for (StoredClass klass : sdtmProduct.classes())
        {
            for (StoredDataset ds : klass.datasets())
            {
                if (ds.name() != null)
                {
                    names.add(ds.name());
                }
            }
        }
        if (sdtmModelProduct != null)
        {
            for (StoredDataset ds : sdtmModelProduct.datasets())
            {
                if (ds.name() != null)
                {
                    names.add(ds.name());
                }
            }
        }
        return List.copyOf(names);
    }


    /**
     * Fix #42 Phase 2 — class-aware allowed-variables resolver, ported from Python's
     * {@code cdisc_rules_engine.utilities.sdtm_utilities.get_variables_metadata_from_standard_model}.
     *
     * <p>
     * Five-step pipeline:
     * </p>
     * <ol>
     * <li><b>Compute the effective domain.</b> SUPP-prefixed and SQ-prefixed domains pivot to
     * {@code SUPPQUAL}; AP-prefixed domains strip the {@code AP} prefix and trigger the
     * {@code add_AP} merge of {@code ASSOCIATED PERSONS} identifiers. The {@code originalDomain}
     * (used for wildcard substitution) tracks the pre-strip name.</li>
     * <li><b>Look up the class.</b> A domain the run's IG defines takes its IG class (product
     * reverse-walk). A domain the IG does <em>not</em> define — a sponsor domain, or a standard one
     * the IG leaves out — is classified exactly as the scope matcher classifies it
     * ({@link ScopeClassLadder#classOf}: the {@link #getDatasetClass(String, String, Set)} ladder
     * over the dataset's own columns — study class, product, curated {@link DomainClassMap}, then
     * Fix #41's {@link CustomDomainClassDetector} — then the {@code AP--} inheritance from the
     * parent domain), so the class a rule is scoped by and the class its walk walks are the same
     * class ({@code PLAN-custom-domain-model-walk}).</li>
     * <li><b>Walk the product class for variables.</b> Each class's
     * {@link StoredClass#classVariables()} contributes the model-side variable list. For detectable
     * classes ({@code FINDINGS}, {@code FINDINGS ABOUT}, {@code EVENTS}, {@code INTERVENTIONS}),
     * the GENERAL OBSERVATIONS class contributes shared identifier and timing variables (when the
     * loaded product carries that class).</li>
     * <li><b>SUPP / AP shimming.</b> SUPP-prefixed and SQ-prefixed domains pull the
     * {@code SUPPQUAL} class. AP-prefixed domains additionally merge {@code ASSOCIATED PERSONS}
     * identifiers (excluding {@code USUBJID}).</li>
     * <li><b>Wildcard substitution.</b> {@code --} in variable names is replaced with the original
     * (pre-strip) domain prefix.</li>
     * </ol>
     *
     * <p>
     * The Java {@link StoredProduct} is the IG product; some IG responses embed only the
     * class-specific variables and rely on the model link for shared identifiers/timing. When the
     * loaded product happens to embed identifiers/timing inside each class (test fixtures, and
     * formerly the removed {@code CdiscLibraryMetadataLibrary.fromSdtm} overloads), the
     * deduplicating pass keeps the result correct without double-counting.
     * </p>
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
        if (sdtmProduct == null && adamProducts.isEmpty())
        {
            // No product access — caller falls back / treats as library-not-available.
            return null;
        }
        if (aTable == null)
        {
            return null;
        }
        // Fix #59: resolve via the CDISC domain code (DOMAIN-column-first), not the file/
        // member name. Without this an LBHE-shaped split lookup would walk the product for an
        // "LBHE" class that doesn't exist in the SDTM Model and return empty — the
        // allowed-variables-on-LBHE bug (the FDA-SD0058 / CDISC-CG0013 shape).
        String domain = CdiscDomainResolver.cdiscDomainOf(aTable);
        if (domain == null || domain.isEmpty())
        {
            return List.of();
        }
        if (sdtmProduct != null)
        {
            return resolveSdtmStandardModelVariables(domain, DatasetInHand.of(aTable, aResolver));
        }
        // ADaM path
        return resolveAdamStandardModelVariables(domain);
    }


    @Override
    public @Nullable List<Map<String, String>> getStandardModelVariablesDetailed(IDataTable aTable,
            DatasetResolver aResolver)
    {
        // Same dispatch + degraded-mode handling as getStandardModelVariables; differs only in
        // the projection at the end. Returning null keeps the interface contract aligned with
        // the names-only signal so callers can use the same library-not-available test.
        if (libraryFailed)
        {
            return null;
        }
        if (sdtmProduct == null && adamProducts.isEmpty())
        {
            return null;
        }
        // (no aTable == null arm: the parameter is not @Nullable and every caller passes the
        // evaluated dataset, CJ-2 C120)
        // Fix #59: same CDISC-domain resolution as the names-only entry point.
        String domain = CdiscDomainResolver.cdiscDomainOf(aTable);
        if (domain == null || domain.isEmpty())
        {
            return List.of();
        }
        if (sdtmProduct != null)
        {
            return attributeMapsOf(
                    buildResolvedSdtmModel(domain, null, DatasetInHand.of(aTable, aResolver)));
        }
        return attributeMapsOf(buildResolvedAdam(domain));
    }


    /**
     * EC-85 — the algorithm-A walk for an explicitly named observation class. The dataset's own
     * domain drives only the SUPP/AP shimming and the {@code --} substitution. {@code null} is
     * library-not-available: a failed or product-less library, the ADaM-only path (D-4 — ADaM has
     * no observation class to select), or a class the loaded model does not carry / carries empty —
     * so the caller SKIPs the rule rather than testing membership against nothing.
     */
    @Override
    public @Nullable List<Map<String, String>> getStandardModelVariablesForClass(IDataTable aTable,
            DatasetResolver aResolver, String aModelClass)
    {
        if (libraryFailed || sdtmProduct == null || aTable == null || aModelClass == null)
        {
            return null;
        }
        String domain = CdiscDomainResolver.cdiscDomainOf(aTable);
        if (domain == null || domain.isEmpty())
        {
            return List.of();
        }
        // Normalised exactly once, inside the walk (step 2) — normalise() is not idempotent on the
        // special-purpose aliases, so a second application here would silently re-map the class.
        // The class is the caller's, so the dataset's columns never reach step 2 (EC-85 D-1).
        List<ResolvedVariable> resolved = buildResolvedSdtmModel(domain, aModelClass, null);
        return resolved.isEmpty() ? null : attributeMapsOf(resolved);
    }


    @Override
    public @Nullable List<Map<String, String>> getStandardVariablesDetailed(IDataTable aTable,
            DatasetResolver aResolver)
    {
        // Algorithm B (IG-base + Model-merge) detailed accessor. Same guards / domain-resolution
        // as getStandardModelVariablesDetailed; differs only in the resolver it projects from
        // (buildResolvedSdtm vs buildResolvedSdtmModel).
        if (libraryFailed)
        {
            return null;
        }
        if (sdtmProduct == null && adamProducts.isEmpty())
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
        if (sdtmProduct != null)
        {
            return attributeMapsOf(buildResolvedSdtm(domain, DatasetInHand.of(aTable, aResolver)));
        }
        return attributeMapsOf(buildResolvedAdam(domain));
    }


    /**
     * Names-only projection of the algorithm-A {@link #buildResolvedSdtmModel} (pure Model walk).
     * Public callers consuming {@code List<String>} (e.g. {@link #getStandardModelVariables}) go
     * through this method.
     */
    private List<String> resolveSdtmStandardModelVariables(String aOriginalDomain,
            @Nullable DatasetInHand aActual)
    {
        return namesOf(buildResolvedSdtmModel(aOriginalDomain, null, aActual));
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
     * exception — an {@code AP--} dataset whose parent is absent is placed nowhere by either.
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
     *         {@code AP--} dataset whose parent is absent: the walks answer {@code []}, as the
     *         class-scoped rules are rejected by scope — {@code CDW-D3} (b))
     */
    private @Nullable String customDomainClass(String aOriginalDomain,
            @Nullable DatasetInHand aActual)
    {
        if (aActual == null)
        {
            IDataTableMetadata meta = library.getDataTable(aOriginalDomain).orElse(null);
            return meta == null ? null
                    : CustomDomainClassDetector.detectClass(meta, aOriginalDomain);
        }
        IDataTable table = aActual.table();
        return ScopeClassLadder.classOf(this, table.getMetaData().getName(),
                CdiscDomainResolver.cdiscDomainOf(table), table, aActual.resolver());
    }


    /**
     * <b>Fix #373</b> — step 1 of algorithm B as a value: the <em>canonical</em> CDISC name behind
     * a derived dataset name. {@code SUPP--} / {@code SQ--} → {@code SUPPQUAL}, {@code AP--} → the
     * stripped parent domain, anything else unchanged.
     *
     * <p>
     * Extracted from {@link #buildResolvedSdtm} so {@link #getVariableMetadata} and
     * {@link #getCodelistCodeMap} can ask leg 1 about the same canonical name leg 2 resolved,
     * without duplicating the rule. Since F-corej-L2-06 every consumer shares the ONE ladder in
     * {@link #canonicaliseSdtmDomain}; this is its name-only projection.
     * </p>
     */
    private static String canonicalSdtmDomain(String aOriginalDomain)
    {
        return canonicaliseSdtmDomain(aOriginalDomain).effectiveDomain();
    }


    /**
     * F-corej-L2-06 — the ONE copy of the SDTM domain-canonicalisation ladder. Step 1 of algorithms
     * A and B ({@link #buildResolvedSdtm}, {@link #buildResolvedSdtmModel}) and the name-only
     * {@link #canonicalSdtmDomain} all call this, so the former "keep all three copies in lockstep"
     * comment-invariant is now enforced by construction. Package-visible so the ladder itself is
     * pinned by a table-driven test.
     *
     * @param aOriginalDomain
     *            the dataset's own (possibly derived) name
     * @return {@code effectiveDomain} ({@code SUPP--}/{@code SQ--} → {@code SUPPQUAL}, {@code AP--}
     *         → the stripped parent domain, else unchanged), {@code wildcardDomain} (the
     *         {@code --}-substitution prefix: stripped for {@code AP--}, else the original name)
     *         and {@code addAP} (whether the AP variable additions apply)
     */
    static SdtmDomainCanonicalisation canonicaliseSdtmDomain(String aOriginalDomain)
    {
        String upper = aOriginalDomain.toUpperCase(Locale.ROOT);
        boolean addAP = false;
        String effectiveDomain = aOriginalDomain;
        String wildcardDomain = aOriginalDomain;
        if (upper.length() > 2 && (upper.startsWith("SUPP") || upper.startsWith("SQ")))
        {
            if (upper.startsWith("SQ"))
            {
                String parent = effectiveDomain.substring(2);
                if (parent.toUpperCase(Locale.ROOT).startsWith("AP"))
                {
                    addAP = true;
                }
            }
            effectiveDomain = DOMAIN_SUPPQUAL;
        }
        else if (upper.startsWith("AP") && upper.length() > 2)
        {
            effectiveDomain = aOriginalDomain.substring(2);
            wildcardDomain = effectiveDomain;
            addAP = true;
        }
        return new SdtmDomainCanonicalisation(effectiveDomain, wildcardDomain, addAP);
    }

    /** The three step-1 facts of the domain-canonicalisation ladder (F-corej-L2-06). */
    record SdtmDomainCanonicalisation(String effectiveDomain, String wildcardDomain, boolean addAP)
    {
    }

    /**
     * Resolves the SDTM/SDTMIG model-side allowed variables for the given dataset, mirroring
     * Python's {@code get_variables_metadata_from_standard_model}. Returns the rich
     * {@link ResolvedVariable} list (substituted name + full attribute map) so callers can project
     * to either name-only or Python-{@code variables_metadata}-shaped output.
     */
    private List<ResolvedVariable> buildResolvedSdtm(String aOriginalDomain,
            @Nullable DatasetInHand aActual)
    {
        // Step 1 — Effective domain: SUPP/SQ → SUPPQUAL, AP* → strip prefix — the one shared
        // ladder (F-corej-L2-06); `canonicalSdtmDomain` is its name-only projection.
        SdtmDomainCanonicalisation canon = canonicaliseSdtmDomain(aOriginalDomain);
        boolean addAP = canon.addAP();
        String effectiveDomain = canon.effectiveDomain();
        String wildcardDomain = canon.wildcardDomain();

        // Step 2 — Class resolution.
        // Special case: SUPP-prefixed and SQ-prefixed domains route to the SUPPQUAL variable set
        // via Fix #61's three-tier cascade — IG SUPPQUAL dataset → SDTM Model RELATIONSHIP class
        // → canonical hard-coded list. The cascade short-circuits the rest of the resolver
        // (steps 3–6) because SUPPQUAL is non-detectable, has no `--`-substituting variable
        // names, and produces a closed allowed-variable list directly.
        // Non-custom: product reverse-walk by domain.
        // Custom (a domain the run's IG does not define): the scope ladder over the dataset's own
        // columns when the caller has the dataset (customDomainClass, PLAN-custom-domain-model-walk
        // S1); the library-view sniff otherwise.
        String className;
        if (DOMAIN_SUPPQUAL.equals(effectiveDomain))
        {
            return resolveSuppQualVariables(wildcardDomain, addAP);
        }
        else
        {
            boolean isCustom = !sdtmProductHasDomain(effectiveDomain);
            if (!isCustom)
            {
                className = sdtmClassForDomain(effectiveDomain);
            }
            else
            {
                className = customDomainClass(aOriginalDomain, aActual);
            }
        }
        if (className == null || className.isEmpty())
        {
            return List.<ResolvedVariable> of();
        }

        // Step 3 — Walk the product class for variables (with detectable-class GenObs merging).
        // className is non-null here (guarded above), so ctClassName (poly-null) returns non-null.
        String classNameNorm = Objects.requireNonNull(ctClassName(className));
        StoredClass klass = findBaseClassByName(classNameNorm);
        if (klass == null)
        {
            return List.<ResolvedVariable> of();
        }
        boolean detectable = isDetectableClass(classNameNorm);
        List<StoredVariable> identifiers = new ArrayList<>();
        List<StoredVariable> classVars = sortSdtmByOrdinal(klass.classVariables());
        List<StoredVariable> timing = new ArrayList<>();

        if (detectable)
        {
            // For detectable classes, identifiers + timing come from GENERAL OBSERVATIONS when
            // present in the loaded product. The IG class's own classVariables list typically
            // already includes the General-Observations vars for self-contained IG products
            // (the dedupe pass below keeps the result correct).
            StoredClass genObs = findBaseClassByName("GENERAL OBSERVATIONS");
            if (genObs != null)
            {
                for (StoredVariable v : genObs.classVariables())
                {
                    String role = v.role();
                    if (ROLE_IDENTIFIER.equalsIgnoreCase(role))
                    {
                        identifiers.add(v);
                    }
                    else if ("Timing".equalsIgnoreCase(role))
                    {
                        timing.add(v);
                    }
                }
            }
            // For FINDINGS ABOUT, merge FINDINGS class variables around --TEST. This produces a
            // mixed-ordinal sequence (FA --OBJ between FINDINGS --TEST and --ORRES) — must NOT be
            // re-sorted afterwards.
            if (CLASS_FINDINGS_ABOUT.equals(classNameNorm))
            {
                StoredClass findings = findBaseClassByName("FINDINGS");
                if (findings != null)
                {
                    classVars = mergeFindingsAboutClassVariables(findings.classVariables(),
                            classVars);
                }
            }
        }

        // Step 4 — AP shimming: merge ASSOCIATED PERSONS identifiers, excluding USUBJID.
        if (addAP)
        {
            StoredClass apClass = findBaseClassByName(CLASS_ASSOCIATED_PERSONS);
            if (apClass != null)
            {
                for (StoredVariable v : apClass.classVariables())
                {
                    if (!VAR_USUBJID.equalsIgnoreCase(v.name()))
                    {
                        identifiers.add(v);
                    }
                }
            }
        }

        // Sort identifiers and timing by ordinal. classVars is intentionally not re-sorted —
        // either it was already sorted at construction (non-detectable / non-FA paths) or the
        // FA merge has produced an order that should be preserved.
        identifiers = sortSdtmByOrdinal(identifiers);
        timing = sortSdtmByOrdinal(timing);

        // Step 5 — Substitute `--` in model-derived names so the merge can match by substituted
        // name. Mirrors Python's `replace_variable_wildcards(var_list, original_domain, ...)`
        // call before the IG-override merge.
        List<ResolvedVariable> idList = substituteAndResolve(identifiers, wildcardDomain,
                classNameNorm);
        List<ResolvedVariable> classList = substituteAndResolve(classVars, wildcardDomain,
                classNameNorm);
        List<ResolvedVariable> timingList = substituteAndResolve(timing, wildcardDomain,
                classNameNorm);

        // Step 6 — IG-override merge (Fix #42 Phase 2 step 3). Custom domains skip this step
        // (Python: `if is_custom: variables_metadata = model_variables`); their model-derived
        // list is the final answer.
        // ⚠ This used to read `!DOMAIN_SUPPQUAL.equals(effectiveDomain) && …`. That term predates
        // Fix #61's SUPPQUAL short-circuit in step 2 above, which RETURNS for a SUPPQUAL effective
        // domain (and `effectiveDomain` is never reassigned in between), so it was provably dead
        // — Error Prone [AlreadyChecked]. Dropping it does not change the value of `isCustom`, and
        // SUPPQUAL does NOT lose the IG-override merge: it never reaches step 6 at all, because
        // resolveSuppQualVariables IS its answer. Restore the term only together with removing
        // that early return.
        boolean isCustom = !sdtmProductHasDomain(effectiveDomain);
        if (!isCustom)
        {
            StoredDataset igDataset = findStoredDatasetByDomain(effectiveDomain);
            if (igDataset != null)
            {
                List<ResolvedVariable> igList = substituteAndResolve(
                        sortSdtmByOrdinal(igDataset.variables()), wildcardDomain);
                if (detectable)
                {
                    // DETECTABLE_CLASSES: merge IG into model-derived list. Override-by-name;
                    // insert-by-role for IG-only variables. Mirrors Python
                    // sdtm_utilities.py:178-212.
                    return mergeIgOverride(idList, classList, timingList, igList);
                }
                else
                {
                    // Non-detectable, non-custom: just IG variables (with optional AP merge for
                    // SQ-AP shapes). Mirrors Python sdtm_utilities.py:213-230.
                    if (addAP)
                    {
                        StoredClass apClass = findBaseClassByName(CLASS_ASSOCIATED_PERSONS);
                        if (apClass != null)
                        {
                            List<StoredVariable> apIds = new ArrayList<>();
                            for (StoredVariable v : apClass.classVariables())
                            {
                                if (!VAR_USUBJID.equalsIgnoreCase(v.name()))
                                {
                                    apIds.add(v);
                                }
                            }
                            List<StoredVariable> combined = new ArrayList<>(igDataset.variables());
                            combined.addAll(apIds);
                            igList = substituteAndResolve(sortSdtmByOrdinal(combined),
                                    wildcardDomain);
                        }
                    }
                    return dedupeByNameKeepFirst(igList);
                }
            }
            // No IG dataset found — fall through to model-derived output. (SUPPQUAL routes here
            // since SUPPQUAL is a class without a single owning dataset.)
        }

        // Custom domain (or non-custom with no IG dataset entry): emit the model-derived list.
        return flattenUniqueByName(idList, classList, timingList);
    }


    /**
     * Pure-Model resolver mirroring Python's {@code get_variables_metadata_from_standard_model}
     * (algorithm A). Differs from {@link #buildResolvedSdtm} (algorithm B) in two ways:
     * <ul>
     * <li>The model-side base walk is <em>not</em> overwritten by the IG dataset variables
     * ({@code mergeIgOverride} is never called).</li>
     * <li>Non-detectable, non-custom domains resolve via a three-tier Model-first fallback — Model
     * class {@code classVariables} → Model domain {@code datasetVariables} → IG domain
     * {@code datasetVariables} — instead of returning the pure IG dataset variables.</li>
     * </ul>
     *
     * <p>
     * The class <em>name</em> is still resolved from the IG ({@link #sdtmClassForDomain}); only the
     * variables are sourced from the Model. A domain the IG does not define is classified from the
     * dataset's own columns via the scope ladder ({@link #customDomainClass}) and emits the Model
     * walk of that class. SUPP/SQ domains short-circuit through the shared
     * {@link #resolveSuppQualVariables} cascade, identical to algorithm B.
     * </p>
     *
     * <p>
     * Feeds {@link #getStandardModelVariables} (names) and
     * {@link #getStandardModelVariablesDetailed} (attribute maps).
     * </p>
     *
     * <p>
     * EC-85 — the walk takes an optional <b>forced</b> observation class.
     * </p>
     *
     * @param aForcedClass
     *            when non-null, replaces the domain-derived class (step 2) with this normalised
     *            class name. Step 1 (SUPP/SQ → SUPPQUAL, AP* → strip prefix, {@code addAP}) and the
     *            {@code --} substitution stay driven by the dataset's <em>own</em> domain — that is
     *            what makes an EVENTS walk asked from {@code BW} answer {@code BWTERM}. A SUPPQUAL
     *            table short-circuits before the class is consulted (D-3). A forced class never
     *            falls to the domain-keyed non-detectable tiers 2/3 (D-2): those are keyed on the
     *            <em>domain</em> and would hand back this dataset's own variables.
     * @param aActual
     *            the dataset a table-taking entry point was asked about, or {@code null}; read only
     *            when the IG does not define the domain and no class is forced
     *            ({@link #customDomainClass})
     */
    private List<ResolvedVariable> buildResolvedSdtmModel(String aOriginalDomain,
            @Nullable String aForcedClass, @Nullable DatasetInHand aActual)
    {
        // Step 1 — Effective domain: SUPP/SQ → SUPPQUAL, AP* → strip prefix — the one shared
        // ladder (F-corej-L2-06), identical to buildResolvedSdtm by construction.
        SdtmDomainCanonicalisation canon = canonicaliseSdtmDomain(aOriginalDomain);
        boolean addAP = canon.addAP();
        String effectiveDomain = canon.effectiveDomain();
        String wildcardDomain = canon.wildcardDomain();

        // Step 2 — Class resolution (SUPPQUAL short-circuit, IG class name, custom-domain ladder).
        // Identical to buildResolvedSdtm.
        String className;
        boolean isCustom;
        if (DOMAIN_SUPPQUAL.equals(effectiveDomain))
        {
            // D-3: a SUPP-- table has no general observation class; the forced class is ignored.
            return resolveSuppQualVariables(wildcardDomain, addAP);
        }
        if (aForcedClass != null)
        {
            // D-1: the class is the caller's, everything derived from the domain stays.
            className = aForcedClass;
        }
        else
        {
            isCustom = !sdtmProductHasDomain(effectiveDomain);
            if (!isCustom)
            {
                className = sdtmClassForDomain(effectiveDomain);
            }
            else
            {
                className = customDomainClass(aOriginalDomain, aActual);
            }
        }
        if (className == null || className.isEmpty())
        {
            return List.<ResolvedVariable> of();
        }
        String classNameNorm = Objects.requireNonNull(ctClassName(className));

        if (isDetectableClass(classNameNorm))
        {
            // Detectable (or custom resolving to a detectable class): pure Model walk.
            return modelDetectableWalk(classNameNorm, wildcardDomain, addAP);
        }
        if (aForcedClass != null)
        {
            // D-2: tiers 2 and 3 below are DOMAIN-keyed and would return this dataset's own
            // variables under another class's name. A forced non-detectable class answers with
            // its own classVariables or nothing.
            StoredClass forced = findBaseClassByName(classNameNorm);
            List<StoredVariable> forcedVars = forced == null ? List.<StoredVariable> of()
                    : forced.classVariables();
            return forcedVars.isEmpty() ? List.<ResolvedVariable> of()
                    : assembleNonDetectable(forcedVars, wildcardDomain, addAP);
        }

        // Non-detectable. Custom domains resolving to a non-detectable class emit the Model
        // class's classVariables directly (Python: custom → model walk). For both custom and
        // standard non-detectable domains the three-tier fallback below applies; the only
        // difference is that a custom domain has no IG dataset (tier 3 yields nothing), which is
        // the correct Python behaviour (custom → model only).
        StoredClass klass = findBaseClassByName(classNameNorm);
        List<StoredVariable> classVars = klass == null ? List.<StoredVariable> of()
                : klass.classVariables();
        if (!classVars.isEmpty())
        {
            return assembleNonDetectable(classVars, wildcardDomain, addAP);
        }
        // Tier 2 — Model domain datasetVariables.
        StoredDataset modelDataset = findModelDatasetByDomain(effectiveDomain);
        if (modelDataset != null && !modelDataset.variables().isEmpty())
        {
            return assembleNonDetectable(modelDataset.variables(), wildcardDomain, addAP);
        }
        // Tier 3 — IG domain datasetVariables.
        StoredDataset igDataset = findStoredDatasetByDomain(effectiveDomain);
        if (igDataset != null && !igDataset.variables().isEmpty())
        {
            return assembleNonDetectable(igDataset.variables(), wildcardDomain, addAP);
        }
        return List.<ResolvedVariable> of();
    }


    /**
     * Pure-Model detectable-class walk (algorithm A): build the identifier / class / timing buckets
     * from the Model base ({@link #findBaseClassByName}), merge GENERAL OBSERVATIONS identifiers
     * and timing, splice FINDINGS around {@code --TEST} for FINDINGS ABOUT, optionally merge
     * ASSOCIATED PERSONS identifiers, substitute {@code --}, and flatten with dedupe. Never
     * consults the IG dataset variables.
     */
    private List<ResolvedVariable> modelDetectableWalk(String aClassNameNorm,
            String aWildcardDomain, boolean aAddAP)
    {
        StoredClass klass = findBaseClassByName(aClassNameNorm);
        if (klass == null)
        {
            return List.<ResolvedVariable> of();
        }
        List<StoredVariable> identifiers = new ArrayList<>();
        List<StoredVariable> classVars = sortSdtmByOrdinal(klass.classVariables());
        List<StoredVariable> timing = new ArrayList<>();

        StoredClass genObs = findBaseClassByName("GENERAL OBSERVATIONS");
        if (genObs != null)
        {
            for (StoredVariable v : genObs.classVariables())
            {
                String role = v.role();
                if (ROLE_IDENTIFIER.equalsIgnoreCase(role))
                {
                    identifiers.add(v);
                }
                else if ("Timing".equalsIgnoreCase(role))
                {
                    timing.add(v);
                }
            }
        }
        if (CLASS_FINDINGS_ABOUT.equals(aClassNameNorm))
        {
            StoredClass findings = findBaseClassByName("FINDINGS");
            if (findings != null)
            {
                classVars = mergeFindingsAboutClassVariables(findings.classVariables(), classVars);
            }
        }
        if (aAddAP)
        {
            StoredClass apClass = findBaseClassByName(CLASS_ASSOCIATED_PERSONS);
            if (apClass != null)
            {
                for (StoredVariable v : apClass.classVariables())
                {
                    if (!VAR_USUBJID.equalsIgnoreCase(v.name()))
                    {
                        identifiers.add(v);
                    }
                }
            }
        }
        identifiers = sortSdtmByOrdinal(identifiers);
        timing = sortSdtmByOrdinal(timing);

        List<ResolvedVariable> idList = substituteAndResolve(identifiers, aWildcardDomain,
                aClassNameNorm);
        List<ResolvedVariable> classList = substituteAndResolve(classVars, aWildcardDomain,
                aClassNameNorm);
        List<ResolvedVariable> timingList = substituteAndResolve(timing, aWildcardDomain,
                aClassNameNorm);
        return flattenUniqueByName(idList, classList, timingList);
    }


    /**
     * Non-detectable assembly tail shared by the three Model-first fallback tiers of
     * {@link #buildResolvedSdtmModel}: sort by ordinal, optionally merge ASSOCIATED PERSONS
     * identifiers (minus USUBJID), substitute {@code --}, and dedupe. Mirrors Python's
     * non-detectable branches in {@code get_variables_metadata_from_standard_model}.
     */
    private List<ResolvedVariable> assembleNonDetectable(List<StoredVariable> aVars,
            String aWildcardDomain, boolean aAddAP)
    {
        List<StoredVariable> combined = sortSdtmByOrdinal(aVars);
        if (aAddAP)
        {
            StoredClass apClass = findBaseClassByName(CLASS_ASSOCIATED_PERSONS);
            if (apClass != null)
            {
                List<StoredVariable> merged = new ArrayList<>(combined);
                for (StoredVariable v : apClass.classVariables())
                {
                    if (!VAR_USUBJID.equalsIgnoreCase(v.name()))
                    {
                        merged.add(v);
                    }
                }
                combined = merged;
            }
        }
        return dedupeByNameKeepFirst(substituteAndResolve(combined, aWildcardDomain));
    }

    /**
     * Internal record carried across the Phase 2 resolver pipeline. Holds the
     * {@code --}-substituted variable name and the variable's full attribute map
     * ({@link LibraryVariableAttributes#KEYS} — whichever of them the source product populated).
     * Both views are needed: name-only consumers project {@code name()}; the
     * {@code getStandardModelVariablesDetailed} accessor (and the filtered-variable Operations)
     * project {@link #toAttributeMap()}.
     */
    private record ResolvedVariable(String name, Map<String, String> attributes)
    {

        String role()
        {
            return attributes.getOrDefault("role", "");
        }


        /**
         * Returns a Python-{@code variables_metadata}-shaped map: the resolver's {@code --}-
         * substituted name plus every scalar source attribute the variable published
         * ({@link LibraryVariableAttributes#KEYS}). The output is unmodifiable; callers must build
         * a copy if they need to mutate.
         */
        Map<String, String> toAttributeMap()
        {
            Map<String, String> out = new LinkedHashMap<>(attributes);
            out.put("name", name);
            return Collections.unmodifiableMap(out);
        }
    }

    /**
     * Substitutes {@code --} → {@code aDomain} on each variable's name and packs the variable's
     * attributes ({@link #scalarAttributes}) into a map for downstream filter operations. Skips
     * entries with null/empty names, and — PLAN-store-library-content-errata D2 — every model
     * variable whose {@link UsageRestrictions} exclude the walked domain: a class-table root such
     * as {@code --EVDTYP} ("MH domain only") is part of the MH walk and of no other, so
     * {@code AEEVDTYP} is no longer model-allowed in an AE dataset; a "Not in AE domain" variable
     * leaves the AE walk. IG dataset variables carry no restriction and pass unchanged. The output
     * preserves input order.
     *
     * @param aDomain
     *            the {@code --} substitution prefix, which is also the domain the restriction is
     *            judged against (for {@code APxx} the stripped parent)
     * @param aClassNameNorm
     *            the normalised observation class being walked, for the class-keyed restriction
     *            ("Not in Findings class domains"); {@code null} when the walk has no class (the
     *            SUPPQUAL and non-detectable tiers), which disables only that clause
     */
    private static List<ResolvedVariable> substituteAndResolve(List<StoredVariable> aVars,
            String aDomain, @Nullable String aClassNameNorm)
    {
        List<ResolvedVariable> out = new ArrayList<>(aVars.size());
        for (StoredVariable v : aVars)
        {
            String name = v.name();
            if (name == null || name.isEmpty())
            {
                continue;
            }
            if (v.usageRestrictions() != null && !UsageRestrictions.parse(v.usageRestrictions())
                    .allowsDomain(aDomain, aClassNameNorm))
            {
                continue;
            }
            String resolved = name.contains("--") ? name.replace("--", aDomain) : name;
            out.add(new ResolvedVariable(resolved, scalarAttributes(v)));
        }
        return out;
    }


    /** {@link #substituteAndResolve(List, String, String)} for a walk without a class. */
    private static List<ResolvedVariable> substituteAndResolve(List<StoredVariable> aVars,
            String aDomain)
    {
        return substituteAndResolve(aVars, aDomain, null);
    }


    /**
     * ⭐ The ONE place a stored variable becomes a filter row. Publishes every <b>scalar</b> field
     * the source populated — {@link LibraryVariableAttributes#KEYS} minus {@code name}, which the
     * {@code --} substitution owns and {@link ResolvedVariable#toAttributeMap()} adds.
     *
     * <p>
     * The first five are the historical six-key row; the rest were added by
     * PLAN-library-variable-key-name-breadth.md P3, because both engines filter these rows by an
     * arbitrary caller-supplied {@code key_name} and a field the row omits makes such a filter
     * match nothing on every dataset, with no diagnostic (the FDA-SD1078 shape). A field the source
     * did not publish stays absent from the map, which is what the runtime servability check
     * ({@code LibraryLists.requireServedKeyName}, which SKIPs the rule — CDW-F1) reads.
     * </p>
     *
     * <p>
     * ⛔ The three list-valued stored fields — {@code valueList}, {@code codelistSubmissionValues},
     * {@code codelistIds} — are deliberately NOT published here. The row is
     * {@code Map<String, String>} and {@code key_value} is a scalar; in Python
     * {@code var.get("valueList") == "<scalar>"} compares a list to a string and is <em>always</em>
     * false, so serving them could only ever be a no-op wearing a costume. They stay rejected at
     * rule load instead (P2 ruling, 2026-09-08).
     * </p>
     *
     * @param aVariable
     *            the stored variable
     * @return a mutable, insertion-ordered attribute map holding only the published fields
     */
    private static Map<String, String> scalarAttributes(StoredVariable aVariable)
    {
        Map<String, String> attrs = new LinkedHashMap<>();
        putAttr(attrs, ATTR_ROLE, aVariable.role());
        putAttr(attrs, "core", aVariable.core());
        putAttr(attrs, ATTR_SIMPLE_DATATYPE, aVariable.simpleDatatype());
        putAttr(attrs, ATTR_LABEL, aVariable.label());
        putAttr(attrs, ATTR_ORDINAL, aVariable.ordinal());
        putAttr(attrs, "description", aVariable.description());
        putAttr(attrs, "roleDescription", aVariable.roleDescription());
        putAttr(attrs, "definition", aVariable.definition());
        putAttr(attrs, "notes", aVariable.notes());
        putAttr(attrs, "examples", aVariable.examples());
        putAttr(attrs, "usageRestrictions", aVariable.usageRestrictions());
        putAttr(attrs, "variableCcode", aVariable.variableCcode());
        putAttr(attrs, "describedValueDomain", aVariable.describedValueDomain());
        return attrs;
    }

    /**
     * Fix #61: canonical SUPPQUAL variable list used as the last-resort fallback (tier C) when
     * neither the IG's {@code SUPPQUAL} dataset nor the SDTM Model's {@code RELATIONSHIP} class
     * supplies usable variables. Mirrors the SDTM Model 2.0 Relationship Datasets class. The list
     * is intentionally permissive (includes {@code POOLID} and {@code SPDEVID} from SDTM 2.0) so
     * {@code is_not_contained_by} checks don't flag legitimate Model 2.0 columns as unexpected when
     * running against a runtime where the IG/Model fetch failed.
     */
    private static final List<ResolvedVariable> RELATIONSHIP_FALLBACK_VARIABLES = List.of(
            relationshipFallbackVar("STUDYID", ROLE_IDENTIFIER, "Req", 1),
            relationshipFallbackVar("RDOMAIN", ROLE_IDENTIFIER, "Req", 2),
            relationshipFallbackVar(VAR_USUBJID, ROLE_IDENTIFIER, "Exp", 3),
            relationshipFallbackVar("POOLID", ROLE_IDENTIFIER, "Perm", 4),
            relationshipFallbackVar("SPDEVID", ROLE_IDENTIFIER, "Perm", 5),
            relationshipFallbackVar("IDVAR", ROLE_RECORD_QUALIFIER, "Exp", 6),
            relationshipFallbackVar("IDVARVAL", ROLE_RECORD_QUALIFIER, "Exp", 7),
            relationshipFallbackVar("QNAM", "Topic", "Req", 8),
            relationshipFallbackVar("QLABEL", "Synonym Qualifier", "Req", 9),
            relationshipFallbackVar("QVAL", "Result Qualifier", "Req", 10),
            relationshipFallbackVar("QORIG", ROLE_RECORD_QUALIFIER, "Req", 11),
            relationshipFallbackVar("QEVAL", ROLE_RECORD_QUALIFIER, "Perm", 12));

    private static ResolvedVariable relationshipFallbackVar(String aName, String aRole,
            String aCore, int aOrdinal)
    {
        Map<String, String> attrs = new LinkedHashMap<>();
        attrs.put(ATTR_ROLE, aRole);
        attrs.put("core", aCore);
        attrs.put(ATTR_ORDINAL, Integer.toString(aOrdinal));
        return new ResolvedVariable(aName, Collections.unmodifiableMap(attrs));
    }


    /**
     * Fix #61: A→B→C cascade for SUPP/SQ-prefixed datasets that have already been pivoted to the
     * effective {@code SUPPQUAL} domain. The canonical SUPPQUAL variables don't contain {@code --}
     * so {@code aWildcardDomain} is unused for substitution, but we keep the parameter for the AP
     * merge path that may add {@code --}-bearing identifiers from the {@code ASSOCIATED PERSONS}
     * class.
     *
     * <ul>
     * <li><b>Tier A:</b> IG product's {@code SUPPQUAL} dataset {@code datasetVariables}. The happy
     * path — modern SDTMIG payloads embed the full SUPPQUAL variable set inline.</li>
     * <li><b>Tier B:</b> SDTM Model product's {@code RELATIONSHIP} class {@code classVariables}.
     * Fires when the IG response leaves SUPPQUAL with empty {@code datasetVariables} (some pre-3-4
     * IG versions did this, deferring to the Model).</li>
     * <li><b>Tier C:</b> {@link #RELATIONSHIP_FALLBACK_VARIABLES} — invariant SUPPQUAL list.</li>
     * </ul>
     *
     * <p>
     * For SQ-AP shapes ({@code addAP == true}, e.g. {@code SQAPAE}), the resolver also merges
     * {@code ASSOCIATED PERSONS} class identifiers (minus {@code USUBJID}) when the IG product is
     * available, mirroring Python's non-detectable AP-merge branch
     * (<code>sdtm_utilities.py:418-427</code>).
     * </p>
     */
    private List<ResolvedVariable> resolveSuppQualVariables(String aWildcardDomain, boolean aAddAP)
    {
        // Tier A — IG product's SUPPQUAL dataset.
        StoredDataset igSuppQual = findStoredDatasetByDomain(DOMAIN_SUPPQUAL);
        List<ResolvedVariable> base = null;
        if (igSuppQual != null && !igSuppQual.variables().isEmpty())
        {
            base = substituteAndResolve(sortSdtmByOrdinal(igSuppQual.variables()), aWildcardDomain);
        }
        // Tier B — SDTM Model RELATIONSHIP class. Tried for both null base and empty base.
        if (base == null || base.isEmpty())
        {
            base = resolveRelationshipModelClassVars(aWildcardDomain);
        }
        // Tier C — invariant canonical list.
        if (base == null || base.isEmpty())
        {
            base = RELATIONSHIP_FALLBACK_VARIABLES;
        }
        // SQ-AP merge: append ASSOCIATED PERSONS identifiers (minus USUBJID). Mirrors Python's
        // non-detectable add_AP branch. Only fires when the IG product is loaded; with no IG the
        // ASSOCIATED PERSONS class is unreachable and the addAP fallback isn't worth hard-coding.
        if (aAddAP)
        {
            base = mergeAssociatedPersonsIdentifiers(base, aWildcardDomain);
        }
        return base;
    }


    /**
     * Tier B of {@link #resolveSuppQualVariables}: probe the SDTM Model for the
     * {@code RELATIONSHIP} class under any of its known names and return its resolved class
     * variables, or {@code null} when nothing is available.
     */
    private @Nullable List<ResolvedVariable> resolveRelationshipModelClassVars(
            String aWildcardDomain)
    {
        StoredClass modelRel = findSdtmModelClassByName("RELATIONSHIP");
        if (modelRel == null)
        {
            modelRel = findSdtmModelClassByName("RELATIONSHIPS");
        }
        if (modelRel == null)
        {
            modelRel = findSdtmModelClassByName("RELATIONSHIP DATASETS");
        }
        if (modelRel != null && !modelRel.classVariables().isEmpty())
        {
            return substituteAndResolve(sortSdtmByOrdinal(modelRel.classVariables()),
                    aWildcardDomain);
        }
        return null;
    }


    /**
     * SQ-AP merge tail of {@link #resolveSuppQualVariables}: append ASSOCIATED PERSONS identifiers
     * (minus USUBJID) to {@code aBase} when the IG product is loaded. Returns {@code aBase}
     * unchanged when AP class is unreachable or contributes no identifiers.
     */
    private List<ResolvedVariable> mergeAssociatedPersonsIdentifiers(List<ResolvedVariable> aBase,
            String aWildcardDomain)
    {
        StoredClass apClass = findStoredClassByName(CLASS_ASSOCIATED_PERSONS);
        if (apClass == null)
        {
            return aBase;
        }
        List<StoredVariable> apIds = new ArrayList<>();
        for (StoredVariable v : apClass.classVariables())
        {
            if (!VAR_USUBJID.equalsIgnoreCase(v.name()))
            {
                apIds.add(v);
            }
        }
        if (apIds.isEmpty())
        {
            return aBase;
        }
        List<ResolvedVariable> merged = new ArrayList<>(aBase);
        merged.addAll(substituteAndResolve(sortSdtmByOrdinal(apIds), aWildcardDomain));
        return dedupeByNameKeepFirst(merged);
    }


    /**
     * Look up the base class used to source the model-side variable walk (identifiers, class
     * variables, timing). Prefers the SDTM <em>Model</em> product ({@link #sdtmModelProduct}) when
     * one is configured and carries the class, falling back to the IG product
     * ({@link #findStoredClassByName}) when the Model is absent or doesn't define the class.
     *
     * <p>
     * This is the fix for the parity bug where the base walk read class variables from the IG
     * product. IG responses frequently leave {@code StoredClass.classVariables()} empty and rely on
     * the linked Model for the shared identifier/class/timing variable definitions — so the walk
     * must source from the Model (mirroring Python's {@code model_metadata} usage in both
     * {@code get_variables_metadata_from_standard} and
     * {@code get_variables_metadata_from_standard_model}). When no Model is configured (e.g. legacy
     * single-product constructors) this falls back to the IG so today's behaviour is preserved.
     * </p>
     */
    private @Nullable StoredClass findBaseClassByName(@Nullable String aNormalisedName)
    {
        StoredClass model = findSdtmModelClassByName(aNormalisedName);
        if (model != null)
        {
            return model;
        }
        return findStoredClassByName(aNormalisedName);
    }


    /** Look up a class in the SDTM <em>Model</em> product (separate from the IG). */
    private @Nullable StoredClass findSdtmModelClassByName(@Nullable String aNormalisedName)
    {
        if (sdtmModelProduct == null || aNormalisedName == null)
        {
            return null;
        }
        for (StoredClass klass : sdtmModelProduct.classes())
        {
            if (aNormalisedName.equals(ctClassName(klass.name())))
            {
                return klass;
            }
        }
        return null;
    }


    /**
     * Merges IG-level dataset variables into the model-derived (identifiers + classVars + timing)
     * list. Mirrors Python's IG-override branch in {@code sdtm_utilities.py:178-212}: each IG
     * variable either replaces a model entry with the same substituted name (preserving position),
     * or — for IG-only variables — is inserted by role (Identifier → after the identifiers section,
     * Timing → at the end, anything else → before the timing section). The final output is a
     * deduplicated list of resolved variables (with full attribute maps preserved) in merged order.
     */
    private static List<ResolvedVariable> mergeIgOverride(List<ResolvedVariable> aIdentifiers,
            List<ResolvedVariable> aClassVars, List<ResolvedVariable> aTiming,
            List<ResolvedVariable> aIgVars)
    {
        List<ResolvedVariable> merged = new ArrayList<>(
                aIdentifiers.size() + aClassVars.size() + aTiming.size() + aIgVars.size());
        merged.addAll(aIdentifiers);
        merged.addAll(aClassVars);
        merged.addAll(aTiming);

        // ⚠ First occurrence wins (putIfAbsent), matching dedupeByNameKeepFirst below: the model
        // buckets genuinely contain duplicate names (a self-contained IG class's classVariables
        // repeat the General-Observations identifiers/timing vars), and the IG override must land
        // on the occurrence that SURVIVES the keep-first dedupe. A last-wins index would place the
        // IG attributes on the duplicate the dedupe then discards, silently answering with the
        // Model's metadata instead of the IG's.
        Map<String, Integer> nameIndex = new HashMap<>();
        for (int i = 0; i < merged.size(); i++)
        {
            nameIndex.putIfAbsent(merged.get(i).name(), i);
        }
        int identifiersLen = aIdentifiers.size();
        int timingLen = aTiming.size();

        for (ResolvedVariable ig : aIgVars)
        {
            Integer idx = nameIndex.get(ig.name());
            if (idx != null)
            {
                // Override in place: model var with the same name is replaced by the IG var.
                // Order is preserved; nameIndex stays valid because we don't change positions.
                merged.set(idx, ig);
                continue;
            }
            int insertionPoint;
            String role = ig.role();
            if (ROLE_IDENTIFIER.equalsIgnoreCase(role))
            {
                insertionPoint = identifiersLen;
                identifiersLen++;
            }
            else if ("Timing".equalsIgnoreCase(role))
            {
                insertionPoint = merged.size();
                timingLen++;
            }
            else
            {
                insertionPoint = merged.size() - timingLen;
            }
            merged.add(insertionPoint, ig);
            // Rebuild the index — insertion shifted positions for entries after
            // insertionPoint. O(n) per IG-only insert; tolerable given typical IG sizes.
            // putIfAbsent for the same keep-first reason as the initial build above.
            nameIndex.clear();
            for (int i = 0; i < merged.size(); i++)
            {
                nameIndex.putIfAbsent(merged.get(i).name(), i);
            }
        }
        return dedupeByNameKeepFirst(merged);
    }


    /**
     * Flattens the given lists of resolved variables into a single list deduplicated by name,
     * preserving the first occurrence's full attribute map. Used by both the IG-override path
     * (single merged list) and the no-IG-merge path (three buckets — identifiers, classVars,
     * timing).
     */
    @SafeVarargs
    private static List<ResolvedVariable> flattenUniqueByName(List<ResolvedVariable>... aBuckets)
    {
        Map<String, ResolvedVariable> seen = new LinkedHashMap<>();
        for (List<ResolvedVariable> bucket : aBuckets)
        {
            for (ResolvedVariable v : bucket)
            {
                seen.putIfAbsent(v.name(), v);
            }
        }
        return Collections.unmodifiableList(new ArrayList<>(seen.values()));
    }


    /** Deduplicates a flat list by name, preserving the first occurrence. */
    private static List<ResolvedVariable> dedupeByNameKeepFirst(List<ResolvedVariable> aMerged)
    {
        Map<String, ResolvedVariable> seen = new LinkedHashMap<>();
        for (ResolvedVariable v : aMerged)
        {
            seen.putIfAbsent(v.name(), v);
        }
        return Collections.unmodifiableList(new ArrayList<>(seen.values()));
    }


    /** Projects a list of resolved variables to a list of names. */
    private static List<String> namesOf(List<ResolvedVariable> aResolved)
    {
        List<String> out = new ArrayList<>(aResolved.size());
        for (ResolvedVariable v : aResolved)
        {
            out.add(v.name());
        }
        return Collections.unmodifiableList(out);
    }


    /** Projects a list of resolved variables to a list of attribute maps (Python-shaped). */
    private static List<Map<String, String>> attributeMapsOf(List<ResolvedVariable> aResolved)
    {
        List<Map<String, String>> out = new ArrayList<>(aResolved.size());
        for (ResolvedVariable v : aResolved)
        {
            out.add(v.toAttributeMap());
        }
        return Collections.unmodifiableList(out);
    }


    /**
     * Resolves the ADaM model-side allowed variables for the given dataset. ADaM has no
     * SUPP/AP/wildcard semantics — the resolver walks the data structure for the dataset and
     * returns its analysis variables, sorted by ordinal across variable sets. Falls back to
     * {@link #adamClassForDomain} matching when the dataset isn't owned directly.
     *
     * @return ordered list of variable names; empty list when no data structure owns the dataset.
     */
    private List<String> resolveAdamStandardModelVariables(String aDomain)
    {
        return namesOf(buildResolvedAdam(aDomain));
    }


    /**
     * Rich-form ADaM resolver — same dispatch as {@link #resolveAdamStandardModelVariables} but
     * returns {@link ResolvedVariable} entries with full attribute maps so detailed accessors (e.g.
     * {@link MetadataProvider#getStandardModelVariablesDetailed}) can project to
     * {@code List<Map<String,String>>} without re-walking.
     */
    private List<ResolvedVariable> buildResolvedAdam(String aDomain)
    {
        // First try direct dataset/data-structure name match. ADSL → ADSL data structure;
        // ADAE → BDS-class data structure (ADaM data-structure model).
        List<StoredDataStructure> structures;
        SourcedStructure named = adamDataStructureFor(aDomain);
        if (named != null)
        {
            structures = List.of(named.structure());
        }
        else
        {
            // The dataset isn't a directly-named ADaM data structure (e.g. ADAE for BDS). Fall
            // back to class match: the dataset's own className metadata (read from the
            // IMetadataLibrary view) or the conventional BDS prefix, resolved through the SAME
            // pooled specificity chain the structure-keyed accessors use (Phase 11 finding F1).
            String studyClassName = library.getDataTable(aDomain)
                    .map(IDataTableMetadata::getClassName).orElse(null);
            structures = adamStructuresForClassName(studyClassName, aDomain);
            if (structures.isEmpty() && aDomain.toUpperCase(Locale.ROOT).startsWith("AD")
                    && !"ADSL".equalsIgnoreCase(aDomain))
            {
                // Conventional fallback: AD-prefixed datasets that aren't ADSL belong to BDS.
                structures = adamStructuresForClassName(AdamDataStructureDetector.BDS, aDomain);
            }
        }
        if (structures.isEmpty())
        {
            return List.of();
        }
        Map<String, ResolvedVariable> seen = new LinkedHashMap<>();
        // Structure by structure, governing tier first: within a structure the standard's own
        // ordinal order, across structures first-occurrence-wins, so the governing structure's
        // attributes (notably `core`) are the ones reported. Mirrors adamNamesWhereCore.
        for (StoredDataStructure ds : structures)
        {
            List<StoredVariable> all = new ArrayList<>();
            for (StoredVariableSet set : ds.variableSets())
            {
                all.addAll(set.variables());
            }
            for (StoredVariable v : sortAdamByOrdinal(all))
            {
                String name = v.name();
                if (name == null || name.isEmpty())
                {
                    continue;
                }
                Map<String, String> attrs = scalarAttributes(v);
                // ADaM variables don't carry a "role" attribute the way SDTM does; leave absent.
                // ⚠ Removed rather than never-added: an ADaM payload that started publishing one
                // would otherwise silently turn `natural_key_variables` (a role-set filter over
                // this very row) from empty into a live answer on ADaM datasets.
                attrs.remove(ATTR_ROLE);
                seen.putIfAbsent(name, new ResolvedVariable(name, attrs));
            }
        }
        return Collections.unmodifiableList(new ArrayList<>(seen.values()));
    }


    /**
     * Mirrors Python's FINDINGS_ABOUT class-variable merge. FINDINGS class vars are split around
     * the {@code --TEST} variable: pre-{@code --TEST} (inclusive) prepended, post-{@code --TEST}
     * appended after the FINDINGS ABOUT class vars.
     */
    private static List<StoredVariable> mergeFindingsAboutClassVariables(
            List<StoredVariable> aFindingsVars, List<StoredVariable> aFindingsAboutVars)
    {
        List<StoredVariable> sortedFindings = sortSdtmByOrdinal(aFindingsVars);
        int testIndex = -1;
        for (int i = 0; i < sortedFindings.size(); i++)
        {
            if ("--TEST".equals(sortedFindings.get(i).name()))
            {
                testIndex = i;
                break;
            }
        }
        if (testIndex < 0)
        {
            // No --TEST variable; fall through to a simple concatenation.
            List<StoredVariable> out = new ArrayList<>(sortedFindings);
            out.addAll(aFindingsAboutVars);
            return out;
        }
        List<StoredVariable> out = new ArrayList<>();
        out.addAll(sortedFindings.subList(0, testIndex + 1));
        out.addAll(aFindingsAboutVars);
        out.addAll(sortedFindings.subList(testIndex + 1, sortedFindings.size()));
        return out;
    }


    /** True when the given normalised class name is a detectable observation class. */
    private static boolean isDetectableClass(String aNormalisedClassName)
    {
        // EC-85: one vocabulary, shared with the `model_class` load-time validation.
        return SdtmObservationClasses.isDetectable(aNormalisedClassName);
    }


    /**
     * Mirrors Python's {@code convert_library_class_name_to_ct_class}: lowercases for the
     * special-purpose alias, otherwise uppercases. Ensures case-insensitive comparisons against
     * normalised constants like {@code "EVENTS"}, {@code CLASS_FINDINGS_ABOUT}.
     */
    private static @Nullable String ctClassName(@Nullable String aClassName)
    {
        // EC-85: one vocabulary, shared with the `model_class` load-time validation.
        return SdtmObservationClasses.normalise(aClassName);
    }


    /** True when the loaded SDTM product owns a dataset with the given name. */
    private boolean sdtmProductHasDomain(String aDomain)
    {
        // every caller has already checked sdtmProduct != null (CJ-2 C47)
        for (StoredClass klass : java.util.Objects
                .requireNonNull(sdtmProduct, "callers check the SDTM product first").classes())
        {
            for (StoredDataset ds : klass.datasets())
            {
                if (aDomain.equalsIgnoreCase(ds.name()))
                {
                    return true;
                }
            }
        }
        return false;
    }


    /** Look up a class by name (compared after {@link #ctClassName} normalisation). */
    private @Nullable StoredClass findStoredClassByName(@Nullable String aNormalisedName)
    {
        if (sdtmProduct == null || aNormalisedName == null)
        {
            return null;
        }
        for (StoredClass klass : sdtmProduct.classes())
        {
            if (aNormalisedName.equals(ctClassName(klass.name())))
            {
                return klass;
            }
        }
        return null;
    }


    /**
     * Look up the IG-level {@link StoredDataset} owning the given domain, scanning every loaded
     * class. Returns {@code null} if the domain isn't in the product (custom domain). The returned
     * dataset's {@link StoredDataset#variables()} is the source of IG-level variables for Fix #42
     * Phase 2's IG-override merge step (Python's {@code IG_domain_details["datasetVariables"]}).
     */
    private @Nullable StoredDataset findStoredDatasetByDomain(String aDomain)
    {
        if (sdtmProduct == null || aDomain == null)
        {
            return null;
        }
        for (StoredClass klass : sdtmProduct.classes())
        {
            for (StoredDataset ds : klass.datasets())
            {
                if (aDomain.equalsIgnoreCase(ds.name()))
                {
                    return ds;
                }
            }
        }
        return null;
    }


    /**
     * Look up a dataset at the SDTM <em>Model</em> product's top level by domain name. Mirrors
     * Python's {@code get_model_domain_metadata}, which searches {@code model_details["datasets"]}
     * (the class-less Model datasets such as {@code DM}, {@code CO}, {@code SE}, and the
     * trial-design / relationship datasets). Returns {@code null} when no Model is configured or
     * the domain is absent.
     */
    private @Nullable StoredDataset findModelDatasetByDomain(String aDomain)
    {
        if (sdtmModelProduct == null || aDomain == null)
        {
            return null;
        }
        for (StoredDataset ds : sdtmModelProduct.datasets())
        {
            if (aDomain.equalsIgnoreCase(ds.name()))
            {
                return ds;
            }
        }
        return null;
    }


    /**
     * The data structures a dataset's <em>class</em> resolves to, governing tier first — the
     * domain-keyed counterpart of {@link #adamNamesWhereCore}'s structure-keyed walk, and routed
     * through the very same {@link #governingTiers} so the two cannot disagree.
     *
     * <p>
     * ⛔⛔ <b>Phase 11 finding F1 — what this replaces.</b> The predecessor,
     * {@code findStoredDataStructureByClassName}, compared the requested class against each
     * product's raw published {@code class} string and returned the <b>first</b> hit in declaration
     * order. Two defects fell out of that, both invisible while only one product could be declared:
     * </p>
     * <ol>
     * <li><b>The answer depended on declaration order.</b> {@code -mp
     * adam/adam-nca-1-0,adam/adamig-1-3} on a plain BDS dataset returned {@code adam-nca-1-0}'s
     * subclass-only {@code ADNCA}; the reverse order returned {@code adamig-1-3}'s base
     * {@code BDS}. Phase 8's own assertion — <i>the answer must not depend on declaration order</i>
     * — was true one method away and false here.</li>
     * <li><b>No alias and no override handling.</b> A raw-string comparison against
     * {@code BASIC DATA STRUCTURE} matches {@code adamig-1-3} and silently nothing in
     * {@code adamig-1-0}/{@code 1-1}/{@code 1-2}, which spell the same class {@code BDS}; and
     * {@code adam-tte-1-0}'s class-less {@code BDS for TTE}, which
     * {@link #STRUCTURE_CLASS_OVERRIDES} exists to reach, was unreachable.</li>
     * </ol>
     *
     * <p>
     * ⚠ The dataset's own columns are not available on this path, so the specificity chain is fed
     * the <b>study-declared</b> subclasses ({@link #getDeclaredSubClasses}) — the same
     * {@code def:SubClass} tier {@code AdamStructureContext.declaredSubClassesOf} reads. With no
     * declaration that leaves only the base tier, which is the correct conservative answer: a
     * supplement's specialisation must not be imposed on a dataset nothing says is one.
     * </p>
     *
     * @param aClassName
     *            a published or study-declared ADaM class string; {@code null}/blank yields empty
     * @param aDomain
     *            the dataset, used only to look up its declared subclasses
     * @return the contributing structures, governing tier first; empty when the class maps to no
     *         token, or when no declared product publishes an applicable structure for it
     */
    private List<StoredDataStructure> adamStructuresForClassName(@Nullable String aClassName,
            String aDomain)
    {
        String token = canonicalStructureToken(aClassName);
        if (token == null)
        {
            return List.of();
        }
        List<StoredDataStructure> out = new ArrayList<>();
        for (ChainTier tier : governingTiers(token, getDeclaredSubClasses(aDomain)))
        {
            for (SourcedStructure sourced : tier.structures())
            {
                out.add(sourced.structure());
            }
        }
        return List.copyOf(out);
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


    @Override
    public @Nullable String getDatasetClass(@Nullable String aMemberName, String aCdiscDomain,
            @Nullable Set<String> aActualColumns)
    {
        // Tier 1 — Define-XML / study class wins. Always keyed by member name. A null member name
        // means the dataset has no usable name; tier 1 cannot resolve, so treat as "no table".
        Optional<IDataTableMetadata> table = aMemberName == null ? Optional.empty()
                : library.getDataTable(aMemberName);
        String studyClass = tier1StudyClass(table);
        if (studyClass != null)
        {
            return studyClass;
        }
        // Tier 2 — product reverse-walk by CDISC domain code (only when products are present and
        // not in failed state).
        String productClass = tier2ProductClass(aCdiscDomain);
        if (productClass != null)
        {
            return productClass;
        }
        // Tier 2.5 — curated, JSON-backed static fallback. Reached whenever the Library product
        // walk yields nothing (no store, or a domain the product doesn't cover),
        // so known standard domains (e.g. DM -> SPECIAL PURPOSE) still resolve offline. Placed
        // before the heuristic sniffer so the curated mapping wins for known standard domains.
        String mapped = DomainClassMap.getInstance().classFor(standardFamily(), aCdiscDomain);
        if (mapped != null)
        {
            return mapped;
        }
        // Tier 3 — Fix #41 custom-domain sniffer. Prefer the actual dataset's columns when the
        // caller supplied them (Python parity: handle_custom_domains runs on the loaded dataset),
        // so SUPP-- and other datasets absent from the metadata library still classify. Otherwise
        // fall back to the IMetadataLibrary view (member-name-keyed). The topic-variable prefix is
        // the CDISC code so e.g. LBHE's columns are matched against LBTESTCD, not LBHETESTCD.
        // Returns null when no pattern matches; ScopeMatcher.describeClassMismatch treats null
        // strictly
        // under Fix #41, skipping any class-scoped rule on this dataset and emitting a one-time
        // WARN
        // per dataset from DatasetRuleResolver.
        // Prefer the actual dataset's columns when supplied; otherwise the metadata-library table's
        // columns. This is the column set consulted by both the tier-3 sniffer and the FU-4 gate.
        Set<String> actualColumns = aActualColumns != null && !aActualColumns.isEmpty()
                ? aActualColumns
                : columnNames(table);
        String sniffed = CustomDomainClassDetector.detectClass(actualColumns, aCdiscDomain);
        if (sniffed != null)
        {
            return sniffed;
        }
        // FU-4: synthetic ADAMOTHER class token. Reaching here means every tier fell through: no
        // Define-XML / study class (tier 1), the domain is not a named ADaM data structure in the
        // product (tier 2), the curated DomainClassMap has no entry (tier 2.5), and the sniffer
        // recognised no custom-domain signature in the columns (tier 3). For an ADaM run whose
        // dataset also carries NONE of the BDS/OCCDS structural indicator columns, this is a
        // genuinely structure-less dataset, so return the "ADAM OTHER" sentinel instead of null.
        // Without it, Fix #41 strict-on-null makes the dataset unreachable by ANY Classes-scoped
        // rule; with it, only rules that opt in via Scope.Classes.Include:["ADAM OTHER"] reach it.
        // The positive structure-absence gate (no BDS/OCCDS indicator column) ensures a real
        // BDS/OCCDS dataset that merely lacks a resolved Define/library class is never mislabelled
        // "ADAM OTHER". Mirrors the Python base_data_service.get_dataset_class gate (same
        // bds_indicators / occds_indicators).
        if ("adam".equals(standardFamily()) && hasNoAdamStructureIndicators(actualColumns))
        {
            return CLASS_ADAM_OTHER;
        }
        return null;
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


    /**
     * Whether {@code aColumns} carries NONE of the ADaM BDS/OCCDS structural indicator columns —
     * the positive structure-absence signal gating the FU-4 "ADAM OTHER" sentinel. Delegates to
     * {@link AdamDataStructureDetector#hasNoStructureIndicators} — the single source of truth for
     * the BDS/OCCDS indicator sets, shared with the {@code Scope.Data_Structures} gate. (The
     * detector carries the {@code ARAMCD}→{@code PARAMCD} typo correction, user decision
     * 2026-07-26.)
     */
    private static boolean hasNoAdamStructureIndicators(@Nullable Set<String> aColumns)
    {
        return AdamDataStructureDetector.hasNoStructureIndicators(aColumns);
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


    private @Nullable String tier2ProductClass(String aCdiscDomain)
    {
        if (libraryFailed)
        {
            return null;
        }
        if (sdtmProduct != null)
        {
            String c = sdtmClassForDomain(aCdiscDomain);
            if (c != null)
            {
                return c;
            }
        }
        if (!adamProducts.isEmpty())
        {
            String c = adamClassForDomain(aCdiscDomain);
            if (c != null)
            {
                return c;
            }
        }
        return null;
    }


    /**
     * Derives the {@link DomainClassMap} standard family ({@code sdtm} / {@code send} /
     * {@code adam}) from this provider's configured standard. Returns {@code null} for an unknown
     * standard, in which case the map scans every family.
     */
    private @Nullable String standardFamily()
    {
        String std = getStandard();
        if (std == null)
        {
            return null;
        }
        String n = std.toLowerCase(Locale.ROOT);
        if (n.startsWith("send"))
        {
            return "send";
        }
        if (n.startsWith("sdtm"))
        {
            return "sdtm";
        }
        if (n.startsWith("adam"))
        {
            return "adam";
        }
        return null;
    }


    @Override
    public boolean isDomainCustom(String aDomain)
    {
        // Mirror Python's is_custom_domain (sdtm_utilities.py): a domain is custom iff it is absent
        // from BOTH the IG (standard) dataset list AND the SDTM Model dataset list. Compute from
        // the
        // loaded products when an SDTM product is configured; otherwise fall back to the per-table
        // IS_CUSTOM_DOMAIN flag for product-less (Define-XML / degraded) configurations.
        if (sdtmProduct != null)
        {
            return !sdtmProductHasDomain(aDomain) && findModelDatasetByDomain(aDomain) == null;
        }
        // F-corej-L2-08: distinguish "declared table without the flag" (standard, as before)
        // from "no such table at all" -- the latter must answer custom, exactly as the
        // product-backed branch above answers for a domain in neither product. Collapsing both
        // to false made the two branches disagree on the same input.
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
            for (ResolvedVariable v : buildResolvedSdtm(aDomain, null))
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
     * select the governing chain exactly as {@link #adamNamesWhereCore} does, and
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
     * from its stored variables ({@link #scalarAttributes}, {@code role} dropped as ADaM has none),
     * which carry no codelist keys. The candidate sets are memoised per token set: the governing
     * chain and its provenance log are computed once per (structures, subclasses), not once per
     * read.
     * </p>
     */
    @Override
    public Map<String, String> getVariableMetadata(IDataTable aTable, List<String> aStructures,
            List<String> aSubclasses, String aDomain, String aVariable)
    {
        if (hasAdamProduct() && aVariable != null)
        {
            Map<String, String> resolved = LibraryTemplates.resolve(aVariable,
                    adamCandidates(aStructures, aSubclasses));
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
            List<SourcedStructure> governing = governingStructures(aStructures, aSubclasses);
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


    /**
     * The governing chain's structures for the first of {@code aStructures} that has one, most
     * specific tier first; empty when none does.
     */
    private List<SourcedStructure> governingStructures(@Nullable List<String> aStructures,
            @Nullable List<String> aSubclasses)
    {
        List<String> subclasses = aSubclasses == null ? List.of() : aSubclasses;
        for (String token : aStructures == null ? List.<String> of() : aStructures)
        {
            if (token == null || token.isBlank())
            {
                continue;
            }
            List<SourcedStructure> out = new ArrayList<>();
            for (ChainTier tier : governingTiers(token, subclasses))
            {
                out.addAll(tier.structures());
            }
            if (!out.isEmpty())
            {
                return List.copyOf(out);
            }
        }
        return List.of();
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
        // T2 review H1: the chain stays TIERED (subclass, then base) so ambiguity is judged within
        // one tier and the most specific tier governs — see LibraryTemplates.Candidates#ofTiers.
        List<List<LibraryTemplates.Entry>> own = governingEntryTiers(aStructures, aSubclasses);
        List<List<LibraryTemplates.Entry>> adsl = new ArrayList<>();
        if (!aStructures.contains(AdamDataStructureDetector.ADSL))
        {
            for (ChainTier tier : governingTiers(AdamDataStructureDetector.ADSL, List.of()))
            {
                adsl.add(entriesOfTier(tier));
            }
        }
        // The stems are a naming convention of the IG, published under BDS alone; a column of any
        // structure — a sponsor RANDSDT in ADSL — is governed by them, so they are pooled across
        // every structure of every declared product, declaration order first.
        List<LibraryTemplates.Entry> stems = new ArrayList<>();
        for (DeclaredAdamProduct declared : adamProducts)
        {
            for (StoredDataStructure ds : declared.product().dataStructures())
            {
                stems.addAll(LibraryTemplates
                        .stemsOf(entriesOf(new SourcedStructure(declared.cacheKey(), ds))));
            }
        }
        return LibraryTemplates.Candidates.ofTiers(own, adsl, LibraryTemplates.stemsOf(stems));
    }


    /**
     * {@link #governingStructures}, tier by tier: the entries of each tier of the first structure
     * token with a governing chain, most specific tier first; empty when no token has one.
     */
    private List<List<LibraryTemplates.Entry>> governingEntryTiers(List<String> aStructures,
            List<String> aSubclasses)
    {
        for (String token : aStructures)
        {
            if (token == null || token.isBlank())
            {
                continue;
            }
            List<List<LibraryTemplates.Entry>> out = new ArrayList<>();
            boolean anyStructure = false;
            for (ChainTier tier : governingTiers(token, aSubclasses))
            {
                anyStructure |= !tier.structures().isEmpty();
                out.add(entriesOfTier(tier));
            }
            if (anyStructure)
            {
                return List.copyOf(out);
            }
        }
        return List.of();
    }


    private List<LibraryTemplates.Entry> entriesOfTier(ChainTier aTier)
    {
        List<LibraryTemplates.Entry> out = new ArrayList<>();
        for (SourcedStructure sourced : aTier.structures())
        {
            out.addAll(entriesOf(sourced));
        }
        return out;
    }


    private List<LibraryTemplates.Entry> entriesOf(SourcedStructure aSourced)
    {
        return entriesCache.computeIfAbsent(aSourced.describe(), _ -> buildEntries(aSourced));
    }


    private List<LibraryTemplates.Entry> buildEntries(SourcedStructure aSourced)
    {
        StoredDataStructure ds = aSourced.structure();
        List<LibraryTemplates.Entry> out = new ArrayList<>();
        if (!adamProducts.isEmpty() && adamProducts.get(0).cacheKey().equals(aSourced.cacheKey())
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
                Map<String, String> descriptions = new HashMap<>();
                for (StoredVariableSet set : ds.variableSets())
                {
                    for (StoredVariable v : set.variables())
                    {
                        if (v.name() != null && v.description() != null)
                        {
                            descriptions.putIfAbsent(v.name().toUpperCase(Locale.ROOT),
                                    v.description());
                        }
                    }
                }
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
        List<StoredVariable> all = new ArrayList<>();
        for (StoredVariableSet set : ds.variableSets())
        {
            all.addAll(set.variables());
        }
        for (StoredVariable v : sortAdamByOrdinal(all))
        {
            String name = v.name();
            if (name == null || name.isEmpty())
            {
                continue;
            }
            Map<String, String> attrs = scalarAttributes(v);
            attrs.remove(ATTR_ROLE); // ADaM publishes no role — as buildResolvedAdam
            out.add(new LibraryTemplates.Entry(name, attrs));
        }
        return List.copyOf(out);
    }


    /**
     * {@code PLAN-library-var-custom-domains} — the LIBRARY read's last tier, for a dataset whose
     * domain the run's IG does not define: the model row of the class the scope matcher gives the
     * dataset (algorithm B's column-aware walk, {@link #buildResolvedSdtm} with the dataset in hand
     * — for such a domain the model walk, the IG merge skipped), restricted to
     * {@link #IG_ABSENT_SERVED_KEYS}. The class is keyed by the dataset's own CDISC domain code, as
     * scope keys it ({@link #customDomainClass}); {@code aDomain} — the read's domain-tier key —
     * decides only the {@code --} substitution and the {@code AP--} shim.
     *
     * <p>
     * When the class walk returns no row — no class places the dataset, or its class
     * (special-purpose, trial design, relationship, study reference) has no class variables to walk
     * — the dataset is answered from the model's own definition of it, when the model defines one
     * ({@code PLAN-send-base-ig-view} {@code B-MD}, {@code B-MD-WALK} (b): {@code DI}, {@code DR},
     * {@code OI}, {@code SJ}, {@code TX}, {@code TV}, {@code SV}, {@code APRELSUB}, … — see
     * {@link #modelDatasetAttributes}).
     * </p>
     *
     * <p>
     * Answers {@code {}} — today's answer — when: no SDTM product is loaded (ADaM, Define-only and
     * degraded providers; S3.1); the domain is a {@code SUPP--} name or one the IG defines (the
     * domain-keyed tiers own those, and a sponsor variable of an IG-defined domain stays unserved);
     * the walk has rows but none for the variable (a sponsor variable); or the walk is empty and
     * the model defines no such dataset or no such variable in it ({@code LVC-D3} (a): a sniffer
     * miss on a sponsor domain, an {@code AP--} dataset whose parent is absent).
     * </p>
     *
     * <p>
     * ⚑ Uncached: each call walks the class (roughly 90–165 rows) once. It is reached only after
     * every domain-keyed tier missed, once per (rule, dataset, variable, read) — never per row.
     * </p>
     *
     * <p>
     * ⚑ The IG-defined early return changes no answer the read gives — the read's domain tier has
     * already walked the same merged list for that domain and missed — it spends no walk on a
     * sponsor variable of an IG-defined domain, and keeps this method's own contract ("only a
     * domain the IG does not define") true for a direct caller.
     * </p>
     */
    @Override
    public Map<String, String> getIgAbsentVariableMetadata(IDataTable aTable,
            DatasetResolver aResolver, String aDomain, String aVariable)
    {
        if (!hasSdtmProduct())
        {
            return Map.of();
        }
        String effectiveDomain = canonicalSdtmDomain(aDomain);
        if (DOMAIN_SUPPQUAL.equals(effectiveDomain))
        {
            return Map.of();
        }
        if (!sdtmProductHasDomain(effectiveDomain))
        {
            List<ResolvedVariable> walk = buildResolvedSdtm(aDomain,
                    DatasetInHand.of(aTable, aResolver));
            if (!walk.isEmpty())
            {
                for (ResolvedVariable v : walk)
                {
                    // A column name in the dataset's own spelling, matched ignoring letter case
                    // like every other tier (register CIT §1): a lowercase xxterm reads XXTERM's
                    // model row.
                    if (aVariable.equalsIgnoreCase(v.name()))
                    {
                        return servedIgAbsentAttributes(v);
                    }
                }
                // The walk answers alone: a sponsor variable of a placed dataset stays unserved.
                return Map.of();
            }
        }
        return modelDatasetAttributes(aDomain, effectiveDomain, aVariable);
    }


    /**
     * {@code PLAN-send-base-ig-view} {@code B-MD} — the model-dataset arm of
     * {@link #getIgAbsentVariableMetadata}: a dataset the run's IG lacks, whose class walk returned
     * no row ({@code B-MD-WALK} (b): no class places it, or its class — special-purpose, trial
     * design, relationship, study reference — has no class variables to walk), is answered from the
     * run's <em>model</em> definition of that dataset ({@code LVC-F2} (c), {@code B-MD-REACH} (b):
     * every such dataset the model defines, no name list). Restricted to
     * {@link #IG_ABSENT_SERVED_KEYS} ({@code LVC-D1} (a): no label, CT or core).
     *
     * <p>
     * The model dataset is looked up by the dataset's <b>own</b> name first, then by its canonical
     * domain: {@code APRELSUB} is a model dataset in its own right, while the {@code AP--} ladder
     * strips it to {@code RELSUB}. The own-name lookup is what answers it where the run's IG lacks
     * {@code RELSUB} — SEND packages and SDTMIG 3.2: keyed on the canonical domain alone the arm
     * would read the model's {@code RELSUB}, never {@code APRELSUB}'s own variables. At SDTMIG 3.3
     * / 3.4, which define {@code RELSUB}, tier 1's AP shim answers {@code APRELSUB} before this arm
     * is asked. A name the IG defines is never answered here (a sponsor variable of an IG-defined
     * dataset stays unserved).
     * </p>
     */
    private Map<String, String> modelDatasetAttributes(String aDomain, String aEffectiveDomain,
            String aVariable)
    {
        StoredDataset modelDataset = null;
        if (!sdtmProductHasDomain(aDomain))
        {
            modelDataset = findModelDatasetByDomain(aDomain);
        }
        if (modelDataset == null && !aEffectiveDomain.equalsIgnoreCase(aDomain)
                && !sdtmProductHasDomain(aEffectiveDomain))
        {
            modelDataset = findModelDatasetByDomain(aEffectiveDomain);
        }
        if (modelDataset == null)
        {
            return Map.of();
        }
        for (StoredVariable v : modelDataset.variables())
        {
            if (aVariable.equalsIgnoreCase(v.name()))
            {
                // The same allow-list and the same "absent or empty omitted" rule as a walk row
                // (servedIgAbsentAttributes); older models carry no role on some rows.
                Map<String, String> row = new LinkedHashMap<>();
                putAttr(row, ATTR_NAME, v.name());
                putAttr(row, ATTR_SIMPLE_DATATYPE, v.simpleDatatype());
                putAttr(row, ATTR_ROLE, v.role());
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
        }
        return Map.of();
    }


    /** A walk row restricted to {@link #IG_ABSENT_SERVED_KEYS}, absent or empty values omitted. */
    private static Map<String, String> servedIgAbsentAttributes(ResolvedVariable aVariable)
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
        for (String key : CODELIST_ATTRIBUTES)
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


    @Override
    public List<String> getCodelistAttribute(String aCtPackageId, String aCtAttribute)
    {
        StoredCtPackage pkg = resolveCtPackage(aCtPackageId);
        if (pkg == null)
        {
            return List.of();
        }
        // LinkedHashSet: order-preserving with O(1) membership (the attribute lists run to tens of
        // thousands of term codes, so an ArrayList-contains dedup would be O(n^2)).
        Set<String> out = new LinkedHashSet<>();
        switch (aCtAttribute)
        {
        case "Codelist CCODE" -> collectDistinct(out,
                pkg.codelists().stream().map(StoredCodelist::conceptId));
        case "Codelist Value" -> collectDistinct(out,
                pkg.codelists().stream().map(StoredCodelist::submissionValue));
        case "Term CCODE" -> collectDistinct(out, pkg.codelists().stream()
                .flatMap(c -> c.terms().stream()).map(StoredTerm::conceptId));
        case "Term Value", "Term Submission Value" -> collectDistinct(out, pkg.codelists().stream()
                .flatMap(c -> c.terms().stream()).map(StoredTerm::submissionValue));
        case "Term Preferred Term" -> collectDistinct(out, pkg.codelists().stream()
                .flatMap(c -> c.terms().stream()).map(StoredTerm::preferredTerm));
        default ->
        {
            // Unknown attribute — Python raises ValueError; we degrade to empty so a bad rule
            // SKIPs rather than aborting the suite.
        }
        }
        return List.copyOf(out);
    }


    /**
     * Resolves the requested CT package: the configured one when the id matches, otherwise via the
     * loader. Returns {@code null} when neither yields the <em>requested</em> package — never a
     * different package than the one asked for.
     */
    private @Nullable StoredCtPackage resolveCtPackage(String aCtPackageId)
    {
        // Exact match to the configured package id wins (avoids a redundant cache load).
        if (configuredCtPackage != null && aCtPackageId.equals(configuredCtPackageId))
        {
            return configuredCtPackage;
        }
        // Otherwise load the requested package by id from the metadata store. (A null
        // configuredCtPackageId must NOT shadow the loader — a row may reference a package other
        // than, or in the absence of, the configured one.)
        if (ctPackageLoader != null)
        {
            StoredCtPackage loaded = ctPackageLoader.apply(aCtPackageId).orElse(null);
            if (loaded != null)
            {
                return loaded;
            }
        }
        // The requested package is neither the configured one nor loadable: answer null so
        // getCodelistAttribute degrades to empty and the rule SKIPs. Never fall back to the
        // configured package here — answering a request for package X out of package Y would
        // run a controlled-terminology check against the wrong CT version and report it clean.
        // (When no CT was configured at all, configuredCtPackage is null or the empty package;
        // both read as "no terms" through getCodelistAttribute, so nothing is lost.)
        return null;
    }


    private static void collectDistinct(Set<String> aOut, Stream<@Nullable String> aValues)
    {
        aValues.filter(Objects::nonNull).filter(v -> !v.isEmpty()).forEach(aOut::add);
    }


    @Override
    public Optional<Boolean> isCodelistExtensible(String aCodelistName)
    {
        // F-corej-ct-02: an unresolvable codelist answers empty — a defaulted `true` here fails
        // open (every shipped consumer gates on == false, so the rule silently never fires).
        // The var_codelist_extensible attribute channel (codelistExtensible below) shares this
        // miss behaviour; the engine surfaces the unresolvable case as a rule SKIP.
        return findCodelist(aCodelistName).map(cl ->
        {
            Boolean extensible = cl.isExtensible();
            // Per the ICodeList contract, null means "unknown" — a FOUND codelist with an
            // unspecified flag is treated extensible (a real answer, not an absence).
            return extensible == null || extensible;
        });
    }

    // ------------------------------------------------------------------
    // Product walks (Fix #55)
    // ------------------------------------------------------------------


    private @Nullable String sdtmClassForDomain(String aDomain)
    {
        StoredClass klass = sdtmClassFor(aDomain);
        return klass != null ? klass.name() : null;
    }


    private @Nullable StoredClass sdtmClassFor(String aDomain)
    {
        if (sdtmProduct == null || aDomain == null)
        {
            return null;
        }
        for (StoredClass klass : sdtmProduct.classes())
        {
            for (StoredDataset ds : klass.datasets())
            {
                if (aDomain.equalsIgnoreCase(ds.name()))
                {
                    return klass;
                }
            }
        }
        return null;
    }


    /**
     * Tier 2 of {@link #getDatasetClass(String, String, Set)} on the ADaM side: the canonical
     * structure token of the declared structure named {@code aDomain}.
     *
     * <p>
     * ⛔⛔ <b>Phase 11 finding F1 — this returned {@code ds.className()} verbatim.</b> Declaring
     * {@code -mp adam/adam-adae-1-0} therefore made {@code getDatasetClass("ADAE")} answer the raw
     * {@code "ADAE"}, which is in none of {@link AdamDataStructureDetector#STRUCTURE_TOKENS} — so
     * every consumer of the class token (the Library walks' class-keyed grouping,
     * {@code LibraryValidator}'s AP-inherit walk, {@code ScopeMatcher.describeClassMismatch}) saw a
     * token it has no vocabulary for. Before the product could be declared at all the same dataset
     * fell through to the FU-4 {@code ADAM OTHER} sentinel, i.e. declaring the product made the
     * answer <em>worse</em>. Running the class through {@link #structureTokenOf} — alias table and
     * product-keyed override included — answers {@code OCCURRENCE DATA STRUCTURE}, and a class that
     * maps to no token yields {@code null} so the remaining tiers (curated map, sniffer,
     * {@code ADAM OTHER}) still get their turn.
     * </p>
     */
    private @Nullable String adamClassForDomain(String aDomain)
    {
        SourcedStructure sourced = adamDataStructureFor(aDomain);
        return sourced != null ? structureTokenOf(sourced.cacheKey(), sourced.structure()) : null;
    }


    /**
     * The declared structure <b>named</b> {@code aDomain}, with the product that published it.
     *
     * <p>
     * ⚠ Unlike the class-keyed {@link #adamStructuresForClassName}, first-match-wins on the user's
     * declaration order is <b>correct</b> here and is ruling 1 of
     * {@code plans/done/PLAN-metadata-product-selection.md}, not the Phase 8 defect: two products
     * publishing a structure of the same name are two equally specific descriptions of the same
     * thing, so there is no specificity with which to choose and the user's order decides. The
     * defect Phase 11's F1 fixed was order deciding between structures of <em>different</em>
     * specificity, which cannot arise from an exact name match.
     * </p>
     *
     * <p>
     * ⛔ The cache key is returned with the structure because {@link #adamClassForDomain} must run
     * it through the product-keyed {@link #STRUCTURE_CLASS_OVERRIDES}; reading
     * {@code ds.className()} directly is what made {@code getDatasetClass("ADAE")} answer the raw
     * {@code "ADAE"} under {@code -mp adam/adam-adae-1-0}.
     * </p>
     */
    private @Nullable SourcedStructure adamDataStructureFor(String aDomain)
    {
        if (aDomain == null)
        {
            return null;
        }
        for (DeclaredAdamProduct declared : adamProducts)
        {
            for (StoredDataStructure ds : declared.product().dataStructures())
            {
                if (aDomain.equalsIgnoreCase(ds.name()))
                {
                    return new SourcedStructure(declared.cacheKey(), ds);
                }
            }
        }
        return null;
    }


    private static List<StoredVariable> sortSdtmByOrdinal(List<StoredVariable> aVariables)
    {
        List<StoredVariable> copy = new ArrayList<>(aVariables);
        copy.sort((a, b) -> Integer.compare(parseOrdinal(a.ordinal()), parseOrdinal(b.ordinal())));
        return copy;
    }


    private static List<StoredVariable> sortAdamByOrdinal(List<StoredVariable> aVariables)
    {
        List<StoredVariable> copy = new ArrayList<>(aVariables);
        copy.sort((a, b) -> Integer.compare(parseOrdinal(a.ordinal()), parseOrdinal(b.ordinal())));
        return copy;
    }


    private static int parseOrdinal(@Nullable String aOrdinal)
    {
        if (aOrdinal == null || aOrdinal.isEmpty())
        {
            return Integer.MAX_VALUE;
        }
        try
        {
            return Integer.parseInt(aOrdinal);
        }
        catch (NumberFormatException _)
        {
            return Integer.MAX_VALUE;
        }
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
     */
    private Map<String, String> codelistCodeMapOf(String aDomain, String aVariable)
    {
        return findColumn(aDomain, aVariable).map(col ->
        {
            String name = codelistOf(col);
            if (name == null)
            {
                return Map.<String, String> of();
            }
            return findCodelist(name).map(cl ->
            {
                Map<String, String> map = new LinkedHashMap<>();
                for (ICodelistEntry entry : cl.getEntries())
                {
                    if (entry.getCodeValue() != null && entry.getConceptId() != null)
                    {
                        map.putIfAbsent(entry.getCodeValue(), entry.getConceptId());
                    }
                }
                return Collections.<String, String> unmodifiableMap(map);
            }).orElse(Map.of());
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
        putIfPresent(map, "codelist", codelistOf(aCol));
        // The bound codelist's NCI C-code (CODELIST_CONCEPT_ID). Backs var_ccode(…,"LIBRARY") /
        // library_variable_ccode (Java↔Python parity — Python materialises ccode at the library
        // level in dataset_builders/base_dataset_builder.py). Absent when there's no codelist.
        putIfPresent(map, "ccode", ccodeOf(aCol));
        // Codelist term submission values and extensibility, resolved from the bound codelist. Back
        // the var_codelist_coded_values / var_codelist_extensible accessors (value-check-against-
        // library, NRI-008). A no-codelist variable leaves both absent → the rule's guards no-fire.
        putIfPresent(map, "codelist_coded_values", codelistCodedValues(aCol));
        putIfPresent(map, "codelist_coded_codes", codelistCodedCodes(aCol));
        putIfPresent(map, "codelist_extensible", codelistExtensible(aCol));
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
     * The bound codelist's NCI C-code ({@code MetadataKeys.CODELIST_CONCEPT_ID}), or {@code null}
     * when the variable has no codelist, the codelist is not found in the loaded CT, or it exposes
     * no concept id. Backs the {@code var_ccode(…,"LIBRARY")} / {@code library_variable_ccode}
     * accessor.
     */
    private @Nullable String ccodeOf(IColumnMetadata aCol)
    {
        String name = codelistOf(aCol);
        if (name == null)
        {
            return null;
        }
        return findCodelist(name).flatMap(cl -> metaString(cl, MetadataKeys.CODELIST_CONCEPT_ID))
                .orElse(null);
    }


    /**
     * The bound codelist's term submission values as a JSON-encoded list (the {@code isList()}
     * channel decoded by {@code ExprCompiler}), or {@code null} when the variable has no codelist
     * or the codelist is not found in the loaded CT.
     */
    private @Nullable String codelistCodedValues(IColumnMetadata aCol)
    {
        String name = codelistOf(aCol);
        if (name == null)
        {
            return null;
        }
        return findCodelist(name)
                .map(cl -> DefineMetadataListCodec.encode(cl.getEntries().stream()
                        .map(ICodelistEntry::getCodeValue).filter(Objects::nonNull).toList()))
                .orElse(null);
    }


    /**
     * The bound codelist's term concept ids (NCI C-codes) as a JSON-encoded list, or {@code null}
     * when the variable has no codelist, the codelist is not found, or no term exposes a concept
     * id. Backs the {@code var_codelist_coded_codes("LIBRARY")} ADaM code accessor.
     */
    private @Nullable String codelistCodedCodes(IColumnMetadata aCol)
    {
        String name = codelistOf(aCol);
        if (name == null)
        {
            return null;
        }
        return findCodelist(name).map(cl ->
        {
            List<String> codes = cl.getEntries().stream().map(ICodelistEntry::getConceptId)
                    .filter(Objects::nonNull).toList();
            return codes.isEmpty() ? null : DefineMetadataListCodec.encode(codes);
        }).orElse(null);
    }


    /**
     * Lower-case {@code "true"} / {@code "false"} for the bound codelist's extensibility, or
     * {@code null} when the variable has no codelist (no fire, D4) or the bound codelist cannot be
     * resolved.
     *
     * <p>
     * F-corej-ct-02: this is one resolution shared with {@link #isCodelistExtensible(String)} — a
     * FOUND codelist with an unspecified flag answers {@code "true"} (extensible, a real answer),
     * while an unresolvable one leaves the key absent. Because {@code codelist} is emitted
     * regardless, "codelist present but codelist_extensible absent" is the unresolvable signature
     * the evaluator turns into a rule SKIP — never a silent no-fire.
     * </p>
     */
    private @Nullable String codelistExtensible(IColumnMetadata aCol)
    {
        String name = codelistOf(aCol);
        if (name == null)
        {
            return null;
        }
        return isCodelistExtensible(name).map(String::valueOf).orElse(null);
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


    /**
     * Puts a resolver attribute when the stored field is present. Unlike {@link #putIfPresent} this
     * keeps an empty string — it replaces the api-model {@code Optional.ifPresent} pattern, which
     * also kept one.
     */
    private static void putAttr(Map<String, String> aMap, String aKey, @Nullable String aValue)
    {
        if (aValue != null)
        {
            aMap.put(aKey, aValue);
        }
    }

}
