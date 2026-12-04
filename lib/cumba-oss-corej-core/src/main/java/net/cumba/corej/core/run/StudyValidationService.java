package net.cumba.corej.core.run;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.ref.SoftReference;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.SequencedSet;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import lombok.CustomLog;
import net.cumba.cdisc.metadata.store.CtSelection;
import net.cumba.cdisc.metadata.store.MetadataProductKeys;
import net.cumba.cdisc.metadata.store.standards.AdamSubclassDetector;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.VersionInfo;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.ScopeMatcher;
import net.cumba.corej.core.exec.TigLegs;
import net.cumba.corej.core.metadata.CompanionDomainsProvider;
import net.cumba.corej.core.metadata.DeclaredDomainTable;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RulePackage;
import net.cumba.corej.core.report.LibraryValidator;
import net.cumba.corej.core.report.ReportAssembler;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.help.URIHelper;
import net.cumba.datatable.manager.IDataTableLibraryRef;
import net.cumba.datatable.manager.IDataTableManager;
import net.cumba.datatable.manager.IDataTableRef;
import net.cumba.datatable.manager.ILibraryMemberRef;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.report.ValidationReport;
import net.cumba.datatable.study.TrialSummaryCt;
import org.jspecify.annotations.Nullable;

/**
 * Reusable orchestration of a single CDISC study validation, independent of CLI argument parsing
 * and file I/O. Lifted out of the {@code CdiscValidate} command-line tool so that both the CLI and
 * a REST service can drive the engine through one code path.
 *
 * <h2>Sequence</h2>
 * <ol>
 * <li>resolve the data library (and optional metadata-overlay define.xml);</li>
 * <li>load datasets — targets (validated) plus lazy references (visible to cross-dataset rules but
 * never iterated);</li>
 * <li>optionally load additional reference libraries;</li>
 * <li>build a {@link MetadataProvider} (CDISC Library enrichment, best-effort);</li>
 * <li>load and filter rule packages;</li>
 * <li>run {@link LibraryValidator} sequentially over the targets;</li>
 * <li>assemble a {@link StudyValidationResult} (report + conformance + dataset infos + rules).</li>
 * </ol>
 *
 * <h2>Optional hooks</h2>
 * <ul>
 * <li>{@link StudyValidationParams#progressListener()} — fired as work happens (datasets
 * discovered, each dataset completed, each rule executed). Null = no-op.</li>
 * <li>{@link StudyValidationParams#cancellation()} — checked before dataset enumeration and again
 * between rule executions during validation; a {@code true} result aborts the run with
 * {@link CancelledException}. Null = never cancelled.</li>
 * <li>{@link StudyValidationParams#runtimeListener()} — passed straight to the validator alongside
 * the progress hook (the CLI uses it to write a per-rule runtime CSV). Null = none.</li>
 * </ul>
 *
 * <p>
 * Failures: unresolvable paths / unreadable files surface as {@link IOException}; "no datasets" and
 * "no rules selected" surface as {@link StudyValidationException} (the latter naming the MD-8
 * selection warnings, {@code noRulesSelectedMessage}); cancellation surfaces as
 * {@link CancelledException}.
 * </p>
 *
 * <h2>Library metadata</h2> A validation run reads <b>no</b> {@code CDISC_API_KEY} and no pickle
 * corpus: its one library source is the unified metadata store named, in precedence order, by the
 * run's own {@link StudyValidationParams#metadataStore()}, then {@code CDISC_METADATA_STORE}, then
 * {@code cdisc.metadata.store} (see {@code tryStoreProvider}). Without a store the run proceeds in
 * degraded mode and the rules that need library metadata report SKIPPED, visibly. The API key
 * belongs to seeding only ({@code --seed-cache-from-api}).
 */
@CustomLog
public final class StudyValidationService
{

    /**
     * Environment variable that sets the default rules directory when no explicit
     * {@link StudyValidationParams#rulesDir()} is given. Takes precedence over
     * {@link #SP_RULES_DIR} (env-first, mirroring the {@code CDISC_METADATA_STORE} convention).
     */
    public static final String ENV_RULES_DIR = "COREJ_RULES_DIR";

    /**
     * System-property counterpart to {@link #ENV_RULES_DIR} (lower precedence than the env var).
     */
    public static final String SP_RULES_DIR = "corej.rules.dir";

    /**
     * Rules directory used when none is configured anywhere: {@code ./rules}, relative to the
     * process working directory. Override per run via {@link StudyValidationParams#rulesDir()}, or
     * globally via {@link #ENV_RULES_DIR} / {@link #SP_RULES_DIR}.
     */
    public static final String DEFAULT_RULES_DIR = "./rules";

    private final @Nullable String coreEngineVersion;

    /**
     * This engine's own version, from the {@code version.properties} packaged beside this class
     * (PLAN-report-conformance-fields D4). Resolved by code location, not by artifact id, so the
     * byte-identical OSS twin reports its own version too. {@code "unknown"} when the build did not
     * filter the resource (an IDE build), which is the existing {@link VersionInfo} contract.
     */
    private static final String OWN_VERSION = VersionInfo.forClass(StudyValidationService.class)
            .version();

    /** The SDTM CT root — consumed by every store-served run (the codelist fallback root). */
    private static final String SDTMCT_ROOT = "sdtmct";

    /** The ADaM CT root. */
    private static final String ADAMCT_ROOT = "adamct";

    /** The CDASH CT root ({@code PLAN-corej-engine-cdash-metadata} CE-D4). */
    private static final String CDASHCT_ROOT = "cdashct";

    /** The normalised member name of the Trial Summary (CTD-2's second CT source). */
    private static final String TRIAL_SUMMARY = "TS";

    /**
     * Creates a service that stamps the engine's own version into every result's
     * {@code CORE_Engine_Version} — the version of the jar (or class directory) containing this
     * class, {@code "unknown"} when its {@code version.properties} was not filtered. Every product
     * surface (CLI, REST, data browser) uses this constructor, so no caller has to name the
     * engine's artifact id — a hard-coded id is how the CLI stamped {@code "unknown"} for weeks.
     */
    public StudyValidationService()
    {
        this(OWN_VERSION);
    }


    /**
     * Creates a service that stamps an explicit {@code aCoreEngineVersion} into the conformance
     * block of every result, overriding the self-resolved default of
     * {@link #StudyValidationService()}. Meant for tests that pin a known value; {@code null} omits
     * the key altogether.
     *
     * @param aCoreEngineVersion
     *            engine version string, or {@code null} to omit it
     */
    public StudyValidationService(@Nullable String aCoreEngineVersion)
    {
        coreEngineVersion = aCoreEngineVersion;
    }


    /**
     * Runs the full validation described by {@code params} and returns its result.
     *
     * @param params
     *            the engine inputs and optional hooks
     * @return the assembled result (report, conformance, dataset infos, rules)
     * @throws IOException
     *             on unresolvable / unreadable data inputs
     * @throws StudyValidationException
     *             when the library has no datasets or no rules are selected
     * @throws CancelledException
     *             when the cancellation check reports {@code true}
     */
    public StudyValidationResult validate(StudyValidationParams params) throws IOException
    {
        long start = System.currentTimeMillis();
        // Phase 11 finding F9: the declared-subclass WARN latch is JVM-global and keyed only by
        // (dataset, token), so without this a second study's identically-named dataset would be
        // silently un-warned because the first study consumed the entry. Re-arm per run.
        AdamSubclassDetector.resetDeclarationWarnings();
        IDataTableManager manager = params.manager();

        // Runbook W1b LR (OPEN-DECISIONS §3.9 ⓐ, owner 2026-10-07): every library reference this
        // run acquires — the data library, a Define-XML overlay, a Define-XML standing in for the
        // data, each reference library — is released on the run's own exit path, exactly once,
        // whether the run completes, refuses or is cancelled: a reference is recorded here the
        // moment the manager hands it out, and the finally below gives each distinct one back
        // after the last reader (the validator) has run. A reference acquired for both the data
        // and the metadata is one reference, released once.
        List<IDataTableLibraryRef> acquired = new ArrayList<>(3);
        try
        {
            // Phase 6 flag shape:
            // dataLibrary → the data library (any shape: dir, file, URI). Required source for
            // dataset enumeration unless defineXmlPath acts as the fallback (below).
            // defineXmlPath → optional define.xml. Two modes:
            // • If dataLibrary is given: define.xml provides metadata enrichment for the data
            // library.
            // • If dataLibrary is absent: define.xml acts as the data library too (legacy
            // fallback).
            IDataTableLibraryRef dataLibrary;
            IDataTableLibraryRef metadataLibrary;
            if (params.dataLibrary() != null)
            {
                dataLibrary = resolveLibrary(manager, params.dataLibrary());
                acquired.add(dataLibrary);
                LOGGER.log(System.Logger.Level.INFO, "Using data library: {0}",
                        params.dataLibrary());
                if (params.defineXmlPath() != null)
                {
                    Path dxp = definePath(params.defineXmlPath());
                    metadataLibrary = manager.getLibraryRef(dxp.toUri(), null);
                    if (metadataLibrary != null)
                    {
                        acquired.add(metadataLibrary);
                    }
                    LOGGER.log(System.Logger.Level.INFO, "Using metadata overlay (define.xml): {0}",
                            dxp);
                }
                else
                {
                    metadataLibrary = dataLibrary;
                }
            }
            else if (params.defineXmlPath() != null)
            {
                // Fallback: define.xml alone drives both data and metadata.
                Path dxp = definePath(params.defineXmlPath());
                dataLibrary = manager.getLibraryRef(dxp.toUri(), null);
                if (dataLibrary != null)
                {
                    acquired.add(dataLibrary);
                }
                metadataLibrary = dataLibrary;
                LOGGER.log(System.Logger.Level.INFO,
                        "Using define.xml as both data + metadata: {0}", dxp);
            }
            else
            {
                throw new StudyValidationException(
                        "provide a data library or a define.xml path before validating");
            }
            return validateWith(params, manager, dataLibrary, metadataLibrary, acquired, start);
        }
        finally
        {
            releaseLibraries(manager, acquired);
        }
    }


    /**
     * Gives every reference of {@code acquired} back to the manager, last acquired first (runbook
     * W1b LR): each recorded acquisition is released exactly once - a manager answering its
     * canonical cached reference twice counted two acquisitions
     * ({@code IDataTableManager.releaseLibraryRef}: "released as often as it was called"), so the
     * identity dedupe this used to apply leaked a count (T2 fold, review L2-L1); the
     * {@code metadataLibrary == dataLibrary} alias is never recorded twice. A release that fails is
     * logged and the others are still released — never a second exception over the run's own.
     */
    private static void releaseLibraries(IDataTableManager manager,
            List<IDataTableLibraryRef> acquired)
    {
        for (int i = acquired.size() - 1; i >= 0; i--)
        {
            IDataTableLibraryRef ref = acquired.get(i);
            try
            {
                manager.releaseLibraryRef(ref);
            }
            catch (IOException | RuntimeException e)
            {
                LOGGER.log(System.Logger.Level.WARNING, "Could not release library {0}: {1}", ref,
                        e.toString());
            }
        }
    }


    /**
     * The run over the acquired libraries — {@link #validate} with its references in hand (and
     * recorded in {@code acquired}, which a reference library joins when it is resolved).
     */
    private StudyValidationResult validateWith(StudyValidationParams params,
            IDataTableManager manager, IDataTableLibraryRef dataLibrary,
            IDataTableLibraryRef metadataLibrary, List<IDataTableLibraryRef> acquired, long start)
        throws IOException
    {
        checkCancelled(params.cancellation(), "before dataset load");

        // Phase A: load datasets. Members listed in the dataset filter become validation targets;
        // the rest are registered as lazy references so cross-dataset rules can still resolve them
        // without paying the load cost up front. Files designated as the define.xml / rules
        // file(s) are excluded — they are not data tables and must never be opened as one.
        Set<Path> excludedFiles = excludedLibraryFiles(params);
        // P5 (E-7, CE-Q3 (a)): a data set the run's alias map names carries its declared domain
        // DS-D5 (PLAN-corej-engine-cdash-scenarios): and a data set the declared-scenario map names
        // carries its declared CDASHIG scenario, on the same per-dataset declaration path
        DomainAliases aliases = new DomainAliases(params.datasetDomainAliases(),
                params.datasetCdashScenarios());
        LoadedLibrary loaded = loadDatasets(manager, dataLibrary, params.datasetFilter(),
                excludedFiles, aliases);
        List<DatasetEntry> datasets = loaded.targets();
        if (datasets.isEmpty())
        {
            throw new StudyValidationException(
                    params.datasetFilter().isEmpty() ? "library contains no datasets."
                            : "--dataset filter matched no library members.");
        }

        ProgressListener progress = params.progressListener();
        if (progress != null)
        {
            progress.onDatasetsDiscovered(datasets.size());
        }

        // Phase A2: load reference libraries (e.g. SDTM data when validating ADaM). Their members
        // are registered with the validator as lazy references — visible to cross-dataset rules
        // through the DatasetResolver but never iterated as validation targets themselves.
        List<ReferenceDataset> externalReferences = new ArrayList<>();
        for (String refPath : params.referenceData())
        {
            externalReferences.addAll(
                    loadReferenceLibrary(manager, refPath, datasets, loaded, acquired, aliases));
        }
        aliases.warnUnmatched();

        // Phase A3 (define-ct plan §4.5): parse the sponsor Define-XML BEFORE the metadata
        // provider is built. The declared CT packages (def:Standards, §4.1) must be known when the
        // provider's CT selection is resolved, so the parse — which used to sit after
        // buildProvider — is hoisted here, and the ONE parsed model then feeds all three
        // consumers: the CT declaration, defineProvider, and vlmResolver. Never parse twice.
        //
        // Sponsor Define-XML metadata as an independent provider — the "define" level of the
        // three-level metadata model. Present only when a Define-XML was supplied (gated on
        // defineXmlPath; otherwise metadataLibrary is the data adapter, not a define). Carried for
        // the define_* operand family; consumed by the metadata-check evaluation path.
        MetadataProvider defineProvider = null;
        // F-corej-L2-07 — the third member of the metadata-basis family (Fix #369 / D13): when
        // the Define-XML fails to parse, the run degrades and the REPORT must say so, not only
        // the log. Null (and so absent from Conformance_Details) whenever the define parsed
        // cleanly or the run has none. Runbook W2 DP1b: the same text is the message of the
        // run's study-level CUMBA-DEFINE-PARSE ERROR finding (the validator builder below).
        String defineMetadataBasis = null;
        // The direct (ODM-backed) Define-XML provider, captured so the per-record value-level
        // metadata resolver (VlmResolver) can be built from the same parsed model.
        net.cumba.corej.core.gen.DefineXMLProvider directDefine = null;
        // Runbook W1b DP1a (PLAN-engine-gap-define-presence §4.2): the presence fact behind
        // define_available() — ABSENT when no path was given, else PARSED / UNPARSEABLE by the
        // direct parse. Deliberately not `defineProvider != null`: on a parse failure the
        // provider is the datatable fallback or null, and the define WAS supplied (owner Q2).
        net.cumba.corej.core.exec.DefinePresence definePresence = net.cumba.corej.core.exec.DefinePresence.ABSENT;
        if (params.defineXmlPath() != null)
        {
            // The datatable-backed define provider serves dataset-level define metadata for every
            // define rule type (the fallback below).
            IMetadataLibrary defineMeta = manager.getMetadataLibrary(metadataLibrary);
            MetadataProvider datatableDefine = defineMeta != null
                    ? MetadataLibraryProvider.forDefine(defineMeta)
                    : null;
            // Direct Define-XML access (PLAN-define-item-metadata-parity-929-1081): read the
            // define_* operands straight from the parsed Define-XML, bypassing the lossy
            // ODM -> IMetadataLibrary conversion that drops the codelist ccode / coded codes. (⚑ A
            // caller-supplied provider could take precedence here until U10 of
            // PLAN-retire-dead-multi-match-lookup; no caller ever supplied one.)
            net.cumba.corej.core.gen.DefineXMLProvider direct = parseDefineXmlDirect(
                    params.defineXmlPath());
            if (direct == null)
            {
                defineMetadataBasis = datatableDefine != null
                        ? "datatable conversion — the Define-XML at " + params.defineXmlPath()
                                + " could not be parsed directly; define metadata degraded to"
                                + " the lossy ODM→datatable conversion (codelist C-codes and"
                                + " coded codes absent) and value-level (VLM) rules were"
                                + " SKIPPED"
                        : "unavailable — the Define-XML at " + params.defineXmlPath()
                                + " could not be parsed and no datatable define metadata is"
                                + " available; define-dependent rules were SKIPPED";
                LOGGER.log(System.Logger.Level.WARNING, "Define metadata basis: {0}",
                        defineMetadataBasis);
            }
            directDefine = direct;
            definePresence = direct != null ? net.cumba.corej.core.exec.DefinePresence.PARSED
                    : net.cumba.corej.core.exec.DefinePresence.UNPARSEABLE;
            defineProvider = direct != null
                    ? new net.cumba.corej.core.metadata.DefineXmlMetadataProvider(direct,
                            datatableDefine)
                    : datatableDefine;
        }
        // PLAN-bugfix-define-declared-domain-reads (P70, DDR-D4): the Define reaches the loaders
        // here, once, before anything loads a data set (phase B's Trial Summary read and the
        // declared-scenario check are the first loads); a member without a DOMAIN cell then
        // carries the Define's domain to every domain read, the one-argument ones included
        aliases.bindDefine(defineProvider);
        // DDR-D15 (RV-P70 LOW-1): an external reference the Define's declaration of a primary
        // member shadows is dropped, as loadReferenceLibrary drops one an alias shadows
        dropReferencesShadowedByDefine(externalReferences,
                definedPrimaryDomains(defineProvider, datasets, loaded.references()), aliases);
        // Per-record value-level metadata resolver (Value Check against Define XML VLM). Built from
        // the same parsed model as defineProvider; null when no Define-XML (or no ValueListDef) is
        // present, so VLM rules SKIP via the DEFINE provider gate exactly like defineProvider.
        net.cumba.corej.core.metadata.VlmResolver vlmResolver = directDefine != null
                ? net.cumba.corej.core.metadata.VlmResolver.from(directDefine.metaDataVersion())
                : null;
        if (vlmResolver != null && !vlmResolver.structuralWarnings().isEmpty())
        {
            for (String w : vlmResolver.structuralWarnings())
            {
                LOGGER.log(System.Logger.Level.WARNING, "Define-XML value-level metadata: {0}", w);
            }
        }
        // §4.1 — the CT packages the Define-XML declares (empty for 2.0, no define, or a define
        // declaring none). Read once here; consulted by the CT selection and the §4.2 mismatch
        // note below.
        List<net.cumba.cdisc.metadata.store.CtStandardRef> declaredCt = directDefine != null
                ? directDefine.declaredCtPackages()
                : List.of();

        // Phase B: build the run's metadata provider. Metadata source is the metadata-overlay
        // library when a define.xml accompanies the data library, otherwise the data library.
        // R7 — resolve the rule selection FIRST: the packages' declared standards join the
        // effective metadata-product list the provider is built from. This is also what retires
        // the hardwired ADaMIG->SDTMIG companion table (R9/R10): the companion is now a declared
        // product like any other.
        RuleSelection selection = selectRulePackages(params);
        List<String> effectiveProducts = effectiveMetadataProducts(params, selection.declared());
        // TX-D1 (PLAN-engine-tig-standard-runs): the run's TIG leg — the ONE source of the report
        // header's Sub_Standard, the kind of a tig run, its CT roots and its bound product.
        String tigLeg = requireDisambiguatedTigLeg(params.metadataProducts(), selection.declared());
        // R5 — the run's standard is DERIVED from the selected packages' declared primaries (or,
        // for a package that declares none, from the first --metadata-products entry). There is no
        // -s/-v to read any more.
        RunStandard runStandard = runStandardOf(selection.declared(), effectiveProducts,
                params.metadataProducts());
        StandardKind kind = StandardKind.of(runStandard, tigLeg);
        // §4.2 (D1) + CTD-2 (PLAN-ct-packages-default-and-ts-source, owner 2026-10-05) — resolve
        // the run's CT selection: an explicit user selection wins outright (the declaration and
        // the Trial Summary are then out of play entirely — §4.4 row 6); a blank field takes the
        // define's declared set when it names a root this run consumes; failing that, the CDISC CT
        // version(s) the study's Trial Summary states; with none of them, the run has no CT (row
        // 1: SKIP, never abort). The TS is read lazily — only when it is the deciding source.
        CtRoots ctRoots = ctRootsOf(kind, runStandard, tigLeg, effectiveProducts);
        String tsRoot = ctRoots.trialSummaryRoot();
        CtSelection ctSelection = CtSelection.resolve(params.controlledTerminologyPackages(),
                declaredCt, ctRoots.consumed(),
                tsRoot != null ? () -> trialSummaryCt(loaded, tsRoot) : null);
        if (ctSelection.source() == CtSelection.Source.DEFINE)
        {
            LOGGER.log(System.Logger.Level.INFO,
                    "CT Packages is blank; using the Define-XML''s declared CT set: {0}",
                    String.join(", ", ctSelection.packageIds()));
        }
        else if (ctSelection.source() == CtSelection.Source.TS)
        {
            LOGGER.log(System.Logger.Level.INFO,
                    "CT Packages is blank and no Define-XML declares CT for this run; using the "
                            + "Trial Summary''s CDISC CT version(s): {0}",
                    String.join(", ", ctSelection.packageIds()));
        }
        MetadataProvider provider = buildProvider(manager, metadataLibrary, params, kind,
                effectiveProducts, runStandard, tigLeg, ctSelection);
        // DS-D5: a declared scenario the bound CDASHIG lacks, or declared for another domain than
        // the data set's, aborts the run here — before any rule runs (the D3 / CT precedent). P68
        // (DSD-D1): "the data set's domain" is the one the validator places it under, so the check
        // reads the run's Define through the same defineProvider the validator is built with
        List<ReferenceDataset> placed = new ArrayList<>();
        datasets.forEach(d -> placed.add(new ReferenceDataset(d.domain(), d.tableSupplier())));
        placed.addAll(loaded.references());
        placed.addAll(externalReferences);
        checkDeclaredScenarios(params.datasetCdashScenarios(), placed, provider, defineProvider);
        // §4.2 — a divergence between what the define declares and what the run used is a
        // run-level note (a property of the RUN, never a finding on the data). Reported on every
        // divergent run, whichever way the precedence went.
        // CT-R3 (owner ruling 2026-09-09): the caller's resolution note (e.g. the manager's
        // <recent> downgrade) joins the SAME field -- engine text first, caller text appended,
        // either alone when the other is null; both null on an agreeing run keeps the field
        // absent, so every existing consumer of CT_Declaration_Mismatch is unchanged.
        // CTD-2 / CQ7 (a): a CT set taken from the Trial Summary — and any TS value not taken
        // (CQ4 (a), fold F3) — joins the same field, after the define mismatch and before the
        // caller's note. With source TS the mismatch is computed over the declared ids of the
        // roots this run consumes only (fold F1): a define naming only unconsumed roots is ignored
        // silently (§4.5.1), never flagged against the TS-derived set.
        List<net.cumba.cdisc.metadata.store.CtStandardRef> mismatchBasis = ctSelection
                .source() == CtSelection.Source.TS
                        ? consumedRootDeclarations(declaredCt, ctRoots.consumed())
                        : declaredCt;
        String ctDeclarationMismatch = joinCtNotes(
                joinCtNotes(ctDeclarationMismatch(mismatchBasis, ctSelection.packageIds()),
                        trialSummaryNote(ctSelection)),
                params.ctResolutionNote());
        if (ctDeclarationMismatch != null)
        {
            LOGGER.log(System.Logger.Level.WARNING, "CT declaration mismatch: {0}",
                    ctDeclarationMismatch);
        }

        // Phase C: load rule packages (selection already resolved in Phase B for R7).
        LoadedRules loadedRules = loadRules(selection);
        // MD8-UI: the selection's MD-8 warnings travel in the result too, for the run's notes
        List<String> selectionWarnings = new ArrayList<>(2);
        List<Rule> rules = filterRules(loadedRules, params, selectionWarnings);
        LOGGER.log(System.Logger.Level.INFO, "Selected {0} rule(s) for validation", rules.size());
        if (rules.isEmpty())
        {
            // CL-MD8UI M1: a run that selects nothing has no result to carry the MD-8 lines, so
            // the abort itself names them - the data browser shows this message, not the log
            throw new StudyValidationException(noRulesSelectedMessage(selectionWarnings));
        }
        // Owner ruling X1 (PLAN-use-case-scope-filter): the rules the run's use case can reach.
        // ⚠ The FULL selection still goes to the validator and into the result — the validator is
        // what reports each excluded rule SKIPPED per (rule × dataset), and Rules_Report lists
        // every selected rule. This subset feeds only the pre-run forecasts below, which must not
        // count rules the run will never try.
        List<Rule> inUseCase = rulesInUseCase(rules, params.useCase());

        // Phase D: run validation. Datasets are validated one after the other so that the
        // per-rule runtime report is unambiguous (no overlapping rule timings between datasets).
        LOGGER.log(System.Logger.Level.INFO, "Rule worker threads per dataset: {0}{1}",
                params.ruleThreads(), params.ruleThreads() == 1 ? " (sequential)" : "");

        LibraryValidator.RuntimeListener listener = combinedListener(params.runtimeListener(),
                progress, params.cancellation());

        // §6.1 gap 2 — the provider-absence skip, decided HERE rather than discovered per rule
        // deep inside evaluation. A keyless run is the normal case for the population R2 targets,
        // so the run must be able to say what it cannot check before it starts checking.
        // ⚠ libraryAnswerable, not `provider != null`: a DEGRADED provider is non-null and cannot
        // serve LIBRARY-level reads (Fix #369), which is precisely the run with the most skips.
        net.cumba.corej.core.exec.ProviderRequirements.SkipForecast skipForecast = net.cumba.corej.core.exec.ProviderRequirements
                .forecast(inUseCase,
                        net.cumba.corej.core.exec.LibraryAnswerability.libraryAnswerable(provider),
                        defineProvider != null, definePresence,
                        net.cumba.corej.core.exec.EngineLimits
                                .resolveSeverityThreshold(params.severityThreshold()));
        logSkipForecast(skipForecast);

        // Fix #218 — the run-level fact behind cross-standard SKIP. See crossStandardDatasets().
        Set<String> crossStandard = crossStandardDatasets(provider);
        if (!crossStandard.isEmpty())
        {
            LOGGER.log(System.Logger.Level.INFO,
                    "Cross-standard datasets known to this run: {0}. A rule whose whole Check "
                            + "depends on one of them that was not supplied will report SKIPPED "
                            + "rather than PASS.",
                    crossStandard.size());
        }

        // Hoisted so the SAME provider instance feeds the run and the report (§2.5): the
        // Conformance dictionary-version fields and the Dictionary_Basis line below must describe
        // exactly what the rules could consult, never a re-resolved directory.
        // Phase 6b (D6): version selection, per type — CLI option > define.xml
        // ExternalCodeList/@Version > the store's selected-versions.json manifest > skip.
        // The first two merge here; the manifest fallback lives inside DictionaryStore.load.
        net.cumba.datatable.dictionary.house.RuntimeDictionaryProvider dictionaryProvider = buildDictionaryProvider(
                params.dictionariesDir(),
                requestedDictionaryVersions(params.dictionaryVersions(), directDefine));

        LibraryValidator.Builder vb = LibraryValidator.builder().provider(provider)
                .defineProvider(defineProvider).vlmResolver(vlmResolver)
                .definePresence(definePresence)
                // runbook W2 DP1b (W2-D1): the UNPARSEABLE arm of the one presence fact is the
                // run's study-level CUMBA-DEFINE-PARSE ERROR, its message the basis text
                .defineParseError(
                        definePresence == net.cumba.corej.core.exec.DefinePresence.UNPARSEABLE
                                ? defineMetadataBasis
                                : null)
                .dictionaryProvider(dictionaryProvider).rules(rules).sequential(true)
                .ruleThreads(params.ruleThreads()).maxErrorsPerRule(params.maxErrorsPerRule())
                .findingKeyMode(params.findingKeyMode())
                .collectedDateTokens(params.collectedDateTokens())
                .severityThreshold(params.severityThreshold()).runtimeListener(listener)
                .crossStandardDatasets(crossStandard).useCase(params.useCase())
                .mergeStandard(mergeStandardOf(runStandard, tigLeg))
                .taskDecorator(params.taskDecorator());
        if (progress != null)
        {
            // Live per-dataset progress: the validator fires this as each dataset finishes (in
            // sequential mode, in target order on the orchestration thread).
            vb.datasetListener(progress::onDatasetCompleted);
        }
        for (DatasetEntry d : datasets)
        {
            vb.targetDataset(d.domain(), d.fileName(), d.tableSupplier());
        }
        for (ReferenceDataset ref : loaded.references())
        {
            vb.referenceDataset(ref.domain(), ref.supplier());
        }
        for (ReferenceDataset ref : externalReferences)
        {
            vb.referenceDataset(ref.domain(), ref.supplier());
        }
        LibraryValidator validator = vb.build();
        ValidationReport report = validator.validate();

        double elapsedSeconds = (System.currentTimeMillis() - start) / 1000.0;

        // Per-dataset completion is now delivered live from inside validator.validate() via the
        // dataset listener wired above — no end-of-run replay needed.

        // Phase E: assemble the result.
        // §4.2 — CT_Version reports what the run actually used, from whichever source the
        // selection resolved (a define-derived set must not report as "no CT").
        String ctVersion = ctSelection.packageIds().isEmpty() ? null
                : String.join(", ", ctSelection.packageIds());
        // Define-XML version: explicit param wins; otherwise read from the loaded library
        // metadata (Define-XML-backed libraries populate this; other library types return null).
        String defineXmlVersion = params.defineVersion() != null ? params.defineVersion()
                : provider.getDefineVersion();

        // Fix #369 — a degraded run must SAY SO in the report, not only in the log. Null (and so
        // absent from Conformance_Details) whenever the Library answered normally.
        String libraryMetadataBasis = null;
        if (provider.isLibraryUnavailable())
        {
            // CE-D1 (PLAN-corej-engine-cdash-metadata): the provider's cause — a standard the
            // store never serves says so instead of "could not be consulted"
            String cause = net.cumba.corej.core.exec.LibraryAnswerability
                    .unavailableCause(provider);
            libraryMetadataBasis = net.cumba.corej.core.exec.LibraryAnswerability
                    .libraryAnswerable(provider)
                            ? "Define-XML (sponsor declarations) — " + cause
                                    + " for this run and -D"
                                    + net.cumba.corej.core.exec.LibraryAnswerability.DEGRADED_DEFINE_FALLBACK_PROPERTY
                                    + "=true was given"
                            // §6.1 gap 2 — the COUNT, not just the fact. Every library-dependent
                            // rule of this run is unanswerable in this branch (the library cannot
                            // be consulted at all), so the forecast's dependent count IS the
                            // skipped count; the per-rule ids go to the DEBUG log, not here.
                            : "unavailable — " + cause + " for this run; the "
                                    + skipForecast.libraryDependent()
                                    + " library-dependent rules in this run were SKIPPED";
            LOGGER.log(System.Logger.Level.WARNING, "Library metadata basis: {0}",
                    libraryMetadataBasis);
        }

        // §2.5 / D6 — the dictionary-version fields, from the provider the run actually consulted.
        // versionOf() is null for an unloaded type (and for a loaded dictionary that declares no
        // version), so a healthy report only names what really answered; the XLSX shows its
        // template default ("not configured") for the rest.
        // D13 item 1 — the run-level Dictionary_Basis line. Null (and so absent from
        // Conformance_Details) whenever every dictionary rule in this run could be answered;
        // under D12 the degraded state is the DEFAULT, so when non-null it must reach every
        // surface someone could read as "clean" — the JUL log here, the JSON report, the XLSX
        // Conformance Details sheet, the REST projection, and (Phase 6b) the CLI's stderr line
        // via ReportAssembler.Conformance#dictionaryBasis().
        String dictionaryBasis = dictionaryBasis(dictionaryProvider, inUseCase);
        if (dictionaryBasis != null)
        {
            LOGGER.log(System.Logger.Level.WARNING, "Dictionary basis: {0}", dictionaryBasis);
        }

        ReportAssembler.Conformance conformance = ReportAssembler.Conformance.builder()
                .standard(runStandard.standard()).version(runStandard.version()).subStandard(tigLeg)
                .tigUseCase(params.useCase()).ctVersion(ctVersion)
                .ctDeclarationMismatch(ctDeclarationMismatch).defineXmlVersion(defineXmlVersion)
                .libraryMetadataBasis(libraryMetadataBasis).dictionaryBasis(dictionaryBasis)
                .defineMetadataBasis(defineMetadataBasis)
                .uniiVersion(versionOf(dictionaryProvider, "unii"))
                .medRtVersion(versionOf(dictionaryProvider, "medrt"))
                .meddraVersion(versionOf(dictionaryProvider, "meddra"))
                .whodrugVersion(versionOf(dictionaryProvider, "whodrug"))
                .snomedVersion(versionOf(dictionaryProvider, "snomed"))
                .loincVersion(versionOf(dictionaryProvider, "loinc"))
                .neoplasmVersion(versionOf(dictionaryProvider, "neoplasm"))
                .hgncVersion(versionOf(dictionaryProvider, "hgnc"))
                // The cap the validator actually applied (D1) — read back from it, never
                // re-resolved here, so the header cannot name a different number.
                .issueLimitPerRule(validator.getMaxErrorsPerRule())
                .totalRuntimeSeconds(elapsedSeconds).coreEngineVersion(coreEngineVersion)
                // RSD-C17: the corpus the selected packages came from, as their manifest says -
                // only when one of them is a manifest entry (Q11 review M1-3)
                .rulesCorpus(selection.corpus()).build();

        int findingCount = countFindings(report);
        LOGGER.log(System.Logger.Level.INFO,
                "Validation complete: {0} findings across {1} dataset(s) in {2}s.", findingCount,
                datasets.size(), String.format(Locale.ROOT, "%.2f", elapsedSeconds));

        return new StudyValidationResult(report, conformance, buildDatasetInfos(datasets), rules,
                findingCount, elapsedSeconds, validator.getExecutionSummaries(),
                validator.getGeneratedRules(), validator.getSdtmPrefixExpandedIds(),
                selectionWarnings, loadedRules.ruleHashes());
    }

    // ------------------------------------------------------------------
    // Cancellation + progress wiring
    // ------------------------------------------------------------------


    private static void checkCancelled(@Nullable BooleanSupplier cancellation, String phase)
    {
        if (cancellation != null && cancellation.getAsBoolean())
        {
            throw new CancelledException("study validation cancelled (" + phase + ")");
        }
    }


    /**
     * Combines the caller's runtime listener (e.g. the CLI's CSV writer), the progress listener and
     * the cancellation check into the single {@link LibraryValidator.RuntimeListener} the validator
     * accepts. The runtime listener fires on the validator's per-rule path; in {@code sequential}
     * mode this runs on the orchestration thread and is <em>not</em> caught by the validator's
     * dataset-load/rule-generation guards, so a {@link CancelledException} thrown from here
     * propagates straight out of {@code validate()} — aborting cleanly at the next rule boundary
     * (finer than a dataset boundary). The result is null only when all three inputs are null.
     */
    private static LibraryValidator.@Nullable RuntimeListener combinedListener(
            LibraryValidator.@Nullable RuntimeListener runtimeListener,
            @Nullable ProgressListener progress, @Nullable BooleanSupplier cancellation)
    {
        if (runtimeListener == null && progress == null && cancellation == null)
        {
            return null;
        }
        return new LibraryValidator.RuntimeListener()
        {

            @Override
            public void onRuleExecuted(LibraryValidator.RuntimeEntry entry)
            {
                checkCancelled(cancellation, "during rule execution");
                if (runtimeListener != null)
                {
                    runtimeListener.onRuleExecuted(entry);
                }
                if (progress != null)
                {
                    progress.onRuleExecuted(entry);
                }
            }


            @Override
            public void onRuleResult(LibraryValidator.RuntimeEntry entry,
                    net.cumba.corej.core.exec.RuleExecutionResult result)
            {
                if (runtimeListener != null)
                {
                    runtimeListener.onRuleResult(entry, result);
                }
            }
        };
    }


    /**
     * Normalises a dataset name or dataset-filter entry to the comparison key used when matching
     * the filter against library members: the part before the last {@code .} (extension stripped),
     * upper-cased. Semantics match how {@code FolderMember} derives a member name, so a filter
     * naming a file (e.g. {@code lb.csv}) and the bare member name ({@code LB}) compare equal.
     * Idempotent on already-bare names.
     */
    static String stripExtUpper(String s)
    {
        if (s == null)
        {
            return "";
        }
        int dot = s.lastIndexOf('.');
        String base = dot >= 0 ? s.substring(0, dot) : s;
        return base.toUpperCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------
    // Library + dataset loading
    // ------------------------------------------------------------------


    /**
     * The define.xml path as a {@link Path} that exists. One message for both failure modes
     * ({@code PLAN-bugfix-engine-define} JZ, T5): a path the platform cannot parse —
     * {@link Path#of} throws {@link InvalidPathException}, a {@code RuntimeException}, for a NUL
     * character here and for a {@code jar:file:/…} or {@code file://…} URI string on Windows — and
     * a path that parses but names no file. Either way the caller sees the clean
     * {@code define.xml not found: <path>}, never a stack trace. (A URI is therefore refused here,
     * on both define branches of {@link #validate}, before any parse; zipped-define support is a
     * feature, not a fix.)
     */
    private static Path definePath(String aDefineXmlPath) throws IOException
    {
        Path path;
        try
        {
            path = Path.of(aDefineXmlPath);
        }
        catch (InvalidPathException e)
        {
            throw new IOException("define.xml not found: " + aDefineXmlPath, e);
        }
        if (!Files.exists(path))
        {
            throw new IOException("define.xml not found: " + path);
        }
        return path;
    }


    /**
     * Parses the Define-XML file at {@code path} into an ODM-backed
     * {@link net.cumba.corej.core.gen.DefineXMLProvider} for direct define-operand access — always
     * a local file: both define branches of {@link #validate} go through {@link #definePath} first,
     * so a URI string never reaches this method ({@code PLAN-bugfix-engine-define} JZ: the former
     * {@code "://"} URI branch was unreachable and is gone). Returns {@code null} (and logs a
     * warning) on any parse failure, so the run falls back to the datatable-backed define metadata
     * rather than aborting.
     */
    private static net.cumba.corej.core.gen.@Nullable DefineXMLProvider parseDefineXmlDirect(
            String path)
    {
        try
        {
            net.cumba.cdisc.define.ODM odm = new net.cumba.cdisc.define.DefineXmlParser()
                    .parse(new File(path));
            return new net.cumba.corej.core.metadata.OdmDefineXMLProvider(odm);
        }
        catch (IOException | RuntimeException e)
        {
            LOGGER.log(System.Logger.Level.WARNING,
                    "Direct Define-XML parse failed for {0}; using datatable define metadata. {1}",
                    path, e);
            return null;
        }
    }


    /**
     * Resolves a path/URI to an {@link IDataTableLibraryRef} by dispatching through the manager's
     * library SPI. Accepts:
     * <ul>
     * <li>A {@code <scheme>://...} URI (e.g. {@code file://}, {@code ssh://}) — passed through
     * as-is.</li>
     * <li>A local directory or file path — converted to a {@code file://} URI via
     * {@link Path#toUri()}. The manager's SPI dispatches by URI extension / content marker to the
     * right reader (define.xml, XLSX, RDA, DataSet-JSON, directory-of-CSV, single SAS7BDAT,
     * etc.).</li>
     * </ul>
     * Throws {@link IOException} if a local path doesn't exist or the manager cannot resolve the
     * library.
     */
    private static IDataTableLibraryRef resolveLibrary(IDataTableManager manager, String pathOrUri)
        throws IOException
    {
        if (pathOrUri == null || pathOrUri.isEmpty())
        {
            throw new IOException("library path is empty");
        }
        URI uri;
        if (pathOrUri.matches("^[a-zA-Z][a-zA-Z0-9+.-]*://.*"))
        {
            uri = URI.create(pathOrUri);
        }
        else
        {
            Path p = Path.of(pathOrUri);
            if (!Files.exists(p))
            {
                throw new IOException("path not found: " + p);
            }
            uri = p.toUri();
        }
        IDataTableLibraryRef ref = manager.getLibraryRef(uri, null);
        if (ref == null)
        {
            throw new IOException(
                    "no library reader available for: " + uri + " (unsupported file format?)");
        }
        return ref;
    }


    /**
     * Resolves the set of library files that must never be enumerated as datasets: the configured
     * {@link StudyValidationParams#defineXmlPath()} and every
     * {@link StudyValidationParams#rulesFiles()} entry. Paths are absolute + normalized so they
     * compare equal to the {@code file://} member URIs produced by the folder library, and each is
     * also held by its REAL path: a caller may name a rules file by its real path (the data
     * browser's runner does, RV-P16b M1) while the library lists it through a link. Reference-data
     * files are deliberately not excluded — they are meant to be loaded as tables.
     */
    private static Set<Path> excludedLibraryFiles(StudyValidationParams params)
    {
        Set<Path> out = new LinkedHashSet<>();
        if (params.defineXmlPath() != null)
        {
            addExcluded(out, Path.of(params.defineXmlPath()));
        }
        for (String rulesFile : params.rulesFiles())
        {
            if (rulesFile != null && !rulesFile.isBlank())
            {
                addExcluded(out, Path.of(rulesFile));
            }
        }
        return out;
    }


    /** A designated file by its normalised absolute path and, when it exists, its real path. */
    private static void addExcluded(Set<Path> aExcluded, Path aFile)
    {
        aExcluded.add(aFile.toAbsolutePath().normalize());
        Path real = realPathOrNull(aFile);
        if (real != null)
        {
            aExcluded.add(real);
        }
    }


    /** The real path of a file; {@code null} when it does not exist or cannot be resolved. */
    private static @Nullable Path realPathOrNull(Path aFile)
    {
        try
        {
            return aFile.toRealPath();
        }
        catch (IOException | SecurityException ex)
        {
            return null;
        }
    }


    private static LoadedLibrary loadDatasets(IDataTableManager manager,
            IDataTableLibraryRef library, Set<String> targetFilter, Set<Path> excludedFiles,
            DomainAliases aliases)
        throws IOException
    {
        // Normalise filter — empty means "validate every member". Filter entries are normalised the
        // same way library member names are derived (extension stripped, upper-cased; see
        // FolderMember), so a filter naming a file with its extension (e.g. "lb.csv", what the web
        // UI sends) matches the bare member name ("LB") and the run is not aborted with
        // "--dataset filter matched no library members".
        Set<String> filterUpper = new LinkedHashSet<>();
        for (String s : targetFilter)
        {
            filterUpper.add(stripExtUpper(s));
        }
        Set<String> matched = new LinkedHashSet<>();

        List<DatasetEntry> targets = new ArrayList<>();
        List<ReferenceDataset> references = new ArrayList<>();
        for (ILibraryMemberRef member : manager.getLibraryMembers(library).toList())
        {
            String name = member.getName();
            String upper = stripExtUpper(name);
            boolean isTarget = filterUpper.isEmpty() || filterUpper.contains(upper);

            // File-system metadata is cheap to capture without loading the table.
            URI uri = member.getUri() != null ? URI.create(member.getUri()) : null;

            // Skip files designated as the define.xml / rules file(s): they are not data tables
            // and must not be opened as one (a rules *.json otherwise collides with DataSet-JSON).
            // The member's local file: a member of a single-file library (an xlsx sheet, an XPT or
            // CDT member, an .rda frame) carries a #fragment, and its file is the container.
            Path memberFile = localFileOf(uri);
            if (!excludedFiles.isEmpty() && memberFile != null)
            {
                Path memberPath = memberFile.toAbsolutePath().normalize();
                if (excludedFiles.contains(memberPath)
                        || excludedFiles.contains(realPathOrNull(memberFile)))
                {
                    LOGGER.log(System.Logger.Level.INFO,
                            "  [skipped] {0} — designated define.xml/rules file, not a dataset",
                            name);
                    continue;
                }
            }

            String fileName = fileNameOf(uri);
            long fileSize = 0;
            String modificationDate = null;
            String parentPath = null;
            if (memberFile != null)
            {
                Path p = memberFile;
                if (Files.exists(p))
                {
                    fileSize = Files.size(p);
                    modificationDate = LocalDateTime
                            .ofInstant(Files.getLastModifiedTime(p).toInstant(),
                                    ZoneId.systemDefault())
                            .withNano(0).format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
                    Path parent = p.getParent();
                    parentPath = parent != null ? parent.toString() : null;
                }
            }

            // Soft-cached supplier: loads the table on first call, holds it via SoftReference so
            // the JVM can reclaim it between dataset runs under heap pressure. Failure to load
            // (corrupt file, etc.) propagates as UncheckedIOException — the validator catches
            // and records a per-dataset warning so other datasets still validate.
            Supplier<IDataTable> rawLoad = aliases.declaring(name, () ->
            {
                try
                {
                    IDataTableRef tableRef = manager.getDataTableRef(member, null);
                    return manager.getDataTable(tableRef);
                }
                catch (IOException e)
                {
                    throw new UncheckedIOException(e);
                }
            });

            if (isTarget)
            {
                targets.add(new DatasetEntry(name, fileName, parentPath, fileSize, modificationDate,
                        rawLoad));
                matched.add(upper);
                LOGGER.log(System.Logger.Level.INFO, "  [target] {0} (loaded on first access)",
                        name);
            }
            else
            {
                // Reference: same soft cache, but never iterated as a validation target.
                references.add(new ReferenceDataset(name, softMemoised(rawLoad)));
                LOGGER.log(System.Logger.Level.INFO, "  [reference] {0} (loaded only if needed)",
                        name);
            }
        }

        // Warn about filter entries that didn't match any member.
        for (String requested : filterUpper)
        {
            if (!matched.contains(requested))
            {
                LOGGER.log(System.Logger.Level.WARNING,
                        "--dataset {0} did not match any library member.", requested);
            }
        }
        return new LoadedLibrary(targets, references);
    }


    /**
     * Loads a reference library (e.g. SDTM data when validating ADaM, or ADaM ADSL when validating
     * SDTM). The path is resolved exactly like the primary data library
     * ({@link #resolveLibrary(IDataTableManager, String)}): any path or URI the manager's library
     * SPI accepts — a directory, a single data file, a {@code define.xml}, or a {@code <scheme>://}
     * URI; no standard filter is applied. Every member of the library becomes a lazily-loaded
     * reference dataset on the validator. Domain names already present in the target library or in
     * the in-library reference set are skipped (logged at INFO) — targets must take precedence over
     * external references. A domain the run's Define-XML declares for a primary member is known
     * only after the Define is parsed; {@link #dropReferencesShadowedByDefine} applies it then.
     */
    private static List<ReferenceDataset> loadReferenceLibrary(IDataTableManager manager,
            String refPath, List<DatasetEntry> targetDatasets, LoadedLibrary inLibraryRefs,
            List<IDataTableLibraryRef> acquired, DomainAliases aliases)
        throws IOException
    {
        // Phase 6: same library-resolution shape as the primary data library. Accepts any path /
        // file / URI; the manager's SPI dispatches by extension or content marker.
        IDataTableLibraryRef refLibrary = resolveLibrary(manager, refPath);
        // LR: recorded before anything reads it, so a failing member listing still releases it
        acquired.add(refLibrary);
        LOGGER.log(System.Logger.Level.INFO, "Loading reference library: {0}", refPath);

        // E9 T2 review L2: a member the run's alias map names (--dataset-domain AE_EXPORT=AE)
        // counts as its declared domain too — a reference AE loaded beside it would shadow it,
        // because a cross-dataset read of AE resolves the exact name first
        // (SplitDomainResolution.byName). The alias is known before any load; a row-0 DOMAIN cell
        // that overrides it is not (the member is not read here), and the user named the domain.
        Set<String> alreadyKnown = new LinkedHashSet<>();
        for (DatasetEntry d : targetDatasets)
        {
            alreadyKnown.add(d.domain().toUpperCase(Locale.ROOT));
            aliases.aliasedDomain(d.domain()).ifPresent(alreadyKnown::add);
        }
        for (ReferenceDataset r : inLibraryRefs.references())
        {
            alreadyKnown.add(r.domain().toUpperCase(Locale.ROOT));
            aliases.aliasedDomain(r.domain()).ifPresent(alreadyKnown::add);
        }

        List<ReferenceDataset> out = new ArrayList<>();
        for (ILibraryMemberRef member : manager.getLibraryMembers(refLibrary).toList())
        {
            String name = member.getName();
            String upper = name == null ? "" : name.toUpperCase(Locale.ROOT);
            if (alreadyKnown.contains(upper))
            {
                LOGGER.log(System.Logger.Level.INFO,
                        "  [reference-data] skipped {0} — domain already loaded from primary library",
                        name);
                continue;
            }
            alreadyKnown.add(upper);
            out.add(new ReferenceDataset(name, softMemoised(aliases.declaring(name, () ->
            {
                try
                {
                    IDataTableRef ref = manager.getDataTableRef(member, null);
                    return manager.getDataTable(ref);
                }
                catch (IOException e)
                {
                    throw new UncheckedIOException(e);
                }
            }))));
            LOGGER.log(System.Logger.Level.INFO, "  [reference-data] {0} (loaded only if needed)",
                    name);
        }
        return out;
    }


    /**
     * {@code PLAN-bugfix-define-declared-domain-reads} DDR-D15 (RV-P70 LOW-1): the domains the
     * run's Define-XML declares for the primary members — the targets and the in-library
     * references, keyed by member name as {@link DomainAliases#aliasedDomain} keys an alias — upper
     * case. A supplemental or relationship data set declares none (its Define {@code Domain} is the
     * parent's, MCO-D3). Like the alias, the declaration is taken without loading the member, so a
     * row-0 {@code DOMAIN} cell that overrides it is not seen here.
     *
     * @param aDefine
     *            the run's Define-XML provider, or {@code null}
     * @param aTargets
     *            the run's targets
     * @param aInLibrary
     *            the in-library references
     * @return the declared domains, empty without a Define
     */
    private static Set<String> definedPrimaryDomains(@Nullable MetadataProvider aDefine,
            List<DatasetEntry> aTargets, List<ReferenceDataset> aInLibrary)
    {
        if (aDefine == null)
        {
            return Set.of();
        }
        List<String> members = new ArrayList<>();
        aTargets.forEach(d -> members.add(d.domain()));
        aInLibrary.forEach(r -> members.add(r.domain()));
        Set<String> declared = new LinkedHashSet<>();
        for (String member : members)
        {
            String key = stripExtUpper(member);
            if (net.cumba.datatable.study.DomainOfHead.namedByTheModel(key))
            {
                continue;
            }
            String domain = aDefine.getDeclaredDatasetDomain(key);
            if (domain != null && !domain.isBlank())
            {
                declared.add(domain.strip().toUpperCase(Locale.ROOT));
            }
        }
        return declared;
    }


    /**
     * DDR-D15: removes from {@code aExternal} every reference whose name is one of
     * {@code aDeclared} — a reference {@code AE} beside a primary {@code AE_EXPORT} the Define
     * declares {@code AE} would join its family and shadow it in a cross-dataset read of
     * {@code AE}, exactly the case {@link #loadReferenceLibrary} skips for an alias. Logged as that
     * skip is. A dropped reference that a {@code --dataset-domain} alias or a
     * {@code --cdash-scenario} declaration names was already counted as matched (the reference
     * loader applied it before the Define was parsed), so that declaration is now never applied and
     * never judged: a WARNING says so (RV-P70T2a NIT-2), where the alias path's earlier skip leaves
     * it unmatched and {@link DomainAliases#warnUnmatched} warns.
     *
     * @param aExternal
     *            the external references, edited in place
     * @param aDeclared
     *            the Define-declared domains of the primary members, upper case
     * @param aAliases
     *            the run's aliases and declared scenarios
     */
    private static void dropReferencesShadowedByDefine(List<ReferenceDataset> aExternal,
            Set<String> aDeclared, DomainAliases aAliases)
    {
        if (aDeclared.isEmpty())
        {
            return;
        }
        aExternal.removeIf(ref ->
        {
            if (!aDeclared.contains(ref.domain().toUpperCase(Locale.ROOT)))
            {
                return false;
            }
            LOGGER.log(System.Logger.Level.INFO,
                    "  [reference-data] skipped {0} — domain already loaded from primary library"
                            + " (declared by the Define-XML)",
                    ref.domain());
            if (aAliases.declares(ref.domain()))
            {
                LOGGER.log(System.Logger.Level.WARNING,
                        "the dataset domain alias or declared CDASH scenario for {0} is not applied:"
                                + " the reference data set {0} is skipped, its domain is declared"
                                + " by the Define-XML for a primary data set",
                        ref.domain());
            }
            return true;
        });
    }


    /**
     * Memoised supplier whose cached value is held via {@link SoftReference}, so the JVM can
     * reclaim it under heap pressure. On the next call after eviction the delegate is invoked again
     * and the result re-cached. Single-load semantics under contention via a synchronised
     * {@code get()} — uncontended monitor entry is cheap, and the validator only consults each
     * supplier a handful of times across a run.
     */
    static <T> Supplier<T> softMemoised(Supplier<T> delegate)
    {
        return new Supplier<>()
        {

            private @Nullable SoftReference<T> ref;

            @Override
            public synchronized T get()
            {
                T cached = ref != null ? ref.get() : null;
                if (cached != null)
                {
                    return cached;
                }
                T loaded = delegate.get();
                ref = new SoftReference<>(loaded);
                return loaded;
            }
        };
    }


    /**
     * Builds the per-dataset metadata block for the JSON report. Reads from the
     * {@link DatasetMetadataSnapshot} populated by the validator's first table load — under normal
     * operation the snapshot is already filled and this method does no I/O. If a target was
     * filtered out before validation, {@link DatasetEntry#metadata()} forces a load.
     */
    private static List<ReportAssembler.DatasetInfo> buildDatasetInfos(List<DatasetEntry> datasets)
    {
        List<ReportAssembler.DatasetInfo> out = new ArrayList<>(datasets.size());
        for (DatasetEntry d : datasets)
        {
            DatasetMetadataSnapshot meta;
            try
            {
                meta = d.metadata();
            }
            catch (RuntimeException e)
            {
                // The dataset could not be opened as a table (already recorded as an ERROR finding
                // during validation). Emit a best-effort info row with no label/rows so the run
                // still completes rather than aborting at report assembly.
                meta = new DatasetMetadataSnapshot(null, 0L, 0);
            }
            out.add(new ReportAssembler.DatasetInfo(d.fileName(), meta.label(), d.parentPath(),
                    d.modificationDate(), d.fileSize() / 1000.0, meta.rowCount(), d.domain(),
                    meta.columnCount()));
        }
        return out;
    }

    // ------------------------------------------------------------------
    // External-dictionary provider (T1)
    // ------------------------------------------------------------------


    /**
     * T1 — builds the runtime external-dictionary provider from the installed dictionary store.
     *
     * <p>
     * The directory is resolved by {@code DictionaryDirectoryResolver}: the caller's explicit
     * directory ({@link StudyValidationParams#dictionariesDir()}, the CLI's
     * {@code --dictionaries-dir}, carried per-run exactly like {@code dictionaryVersions}) &gt;
     * {@code COREJ_DICTIONARIES_DIR} &gt; the {@code corej.dictionariesDir} system property &gt;
     * the conventional {@code ./dictionaries}. The explicit directory MUST travel as the resolver's
     * first argument — handing it over as the system property instead would rank it <em>below</em>
     * the environment variable, which every Docker image sets, so the flag would silently lose to
     * the container default while install mode honoured it. A <em>configured</em> directory that
     * does not exist is a hard error, rethrown as {@link StudyValidationException} so every caller
     * surfaces it as the operational error it is (the CLI's {@code Error:} line and exit 2) rather
     * than a raw stack trace; the conventional default is presence-gated.
     * </p>
     *
     * <p>
     * No directory, an unreadable one, or a store in which no version is selected all yield a
     * provider without that dictionary — every dependent rule then SKIPs, a declared
     * ({@code $}-ref) operation through {@code RuleRunner}'s eager dictionary arm
     * ({@code Fix #268}) and an inlined one through its injected
     * {@code dictionary_available(<type>)} precondition — never false-passing.
     * </p>
     */
    static net.cumba.datatable.dictionary.house.@Nullable RuntimeDictionaryProvider buildDictionaryProvider(
            @Nullable String explicitDir, Map<String, String> requestedVersions)
    {
        Optional<Path> dir;
        try
        {
            dir = net.cumba.datatable.dictionary.convert.DictionaryDirectoryResolver
                    .resolve(explicitDir);
        }
        catch (IllegalStateException e)
        {
            // D4's hard error stays hard — a typo'd configured store must kill the run, not
            // degrade to a clean-looking report — but it must reach the user as the CLI's
            // usage-style "Error: ..." line, not as an uncaught stack trace.
            throw new StudyValidationException(
                    java.util.Objects.requireNonNullElse(e.getMessage(), e.toString()), e);
        }
        return dictionaryProviderFrom(dir, requestedVersions);
    }


    /**
     * The provider over the directory {@link #buildDictionaryProvider} resolved: none (logged at
     * INFO, naming the three ways to configure one) when no directory is configured or present,
     * none (logged at WARNING) when the store cannot be loaded, else the loaded store.
     * Package-private: a test hands over "no directory" directly, since the conventional
     * {@code ./dictionaries} the resolver falls back to may exist in the working directory.
     *
     * @param dir
     *            the resolved dictionary directory, or empty for none
     * @param requestedVersions
     *            the caller-side version selection
     * @return the provider, or {@code null} when there is no usable store
     */
    static net.cumba.datatable.dictionary.house.@Nullable RuntimeDictionaryProvider dictionaryProviderFrom(
            Optional<Path> dir, Map<String, String> requestedVersions)
    {
        if (dir.isEmpty())
        {
            LOGGER.log(System.Logger.Level.INFO,
                    "No dictionary directory configured or present — dictionary rules will SKIP. "
                            + "Install dictionaries and point at them with --dictionaries-dir, "
                            + "COREJ_DICTIONARIES_DIR or -Dcorej.dictionariesDir.");
            return null;
        }
        try
        {
            return net.cumba.datatable.dictionary.house.DictionaryStore.load(dir.get(),
                    requestedVersions);
        }
        catch (IOException e)
        {
            LOGGER.log(System.Logger.Level.WARNING,
                    "Could not load external dictionaries from {0}: {1} — dictionary rules will SKIP",
                    dir.get(), e.getMessage());
            return null;
        }
    }


    /**
     * D6 — merges the two caller-side version-selection sources, CLI over define.xml, into the
     * {@code requested} map {@code DictionaryStore.load} binds with (the manifest sits below both,
     * inside the store). A define.xml states how the study was actually coded, so it outranks the
     * install-time manifest; the CLI option stays the escape hatch for a define believed wrong.
     *
     * @param cliVersions
     *            versions the caller named explicitly (lower-cased type &rarr; version)
     * @param directDefine
     *            the run's parsed Define-XML provider, or {@code null} when none was supplied
     */
    static Map<String, String> requestedDictionaryVersions(Map<String, String> cliVersions,
            net.cumba.corej.core.gen.@Nullable DefineXMLProvider directDefine)
    {
        Map<String, String> merged = new LinkedHashMap<>();
        if (directDefine != null)
        {
            merged.putAll(directDefine.externalDictionaryVersions());
        }
        for (Map.Entry<String, String> e : cliVersions.entrySet())
        {
            if (!e.getValue().isBlank())
            {
                merged.put(e.getKey().toLowerCase(Locale.ROOT), e.getValue());
            }
        }
        return merged;
    }


    /** The loaded release of {@code type}, or {@code null} — null-provider tolerant. */
    private static @Nullable String versionOf(
            net.cumba.datatable.dictionary.house.@Nullable RuntimeDictionaryProvider dict,
            String type)
    {
        return dict == null ? null : dict.versionOf(type);
    }


    /**
     * UG-D3 (PLAN-engine-corpus-unowned-gaps UG-5): the remedy a basis line names for an LLT /
     * LLTCD gap of a MedDRA file below house format 3 — the LLT levels came with format 3, so a
     * re-install adds them; empty for any other gap (a format-3 file without the level, another
     * type).
     */
    private static String predatesLltLevelNote(
            net.cumba.datatable.dictionary.house.RuntimeDictionaryProvider aDict, String aType,
            Set<String> aLevels)
    {
        net.cumba.datatable.dictionary.house.@Nullable ValueMapDictionary file = aDict
                .dictionaryOf(aType);
        boolean lltGap = aLevels.contains("LLT") || aLevels.contains("LLTCD");
        return lltGap && "meddra".equalsIgnoreCase(aType) && file != null && file
                .houseFormat() < net.cumba.datatable.dictionary.house.ValueMapDictionary.HOUSE_FORMAT_3
                        ? ": installed before house format 3 \u2014 re-install the MedDRA dictionary"
                        : "";
    }


    /**
     * The one up-front line about what this run cannot check — {@code §6.1} gap 2 of
     * {@code plans/done/PLAN-metadata-cache-unification.md}.
     *
     * <p>
     * ⭐ It is emitted <b>before</b> the first dataset is validated, and it is silent when nothing
     * will skip. The per-rule SKIPPED statuses still carry the detail; what was missing was the
     * total, at a point where the user can still act on it (supply a cache, supply a define.xml)
     * instead of reading it out of a finished report.
     * </p>
     *
     * @param forecast
     *            the forecast for this run's selected rules
     */
    private static void logSkipForecast(
            net.cumba.corej.core.exec.ProviderRequirements.SkipForecast forecast)
    {
        if (forecast.skippedRuleCount() == 0)
        {
            return;
        }
        LOGGER.log(System.Logger.Level.INFO,
                "{0} rule(s) will be SKIPPED for want of metadata: {1} of {2} library-dependent"
                        + " (no CDISC Library metadata available to this run), {3} of {4}"
                        + " define-dependent (" + net.cumba.corej.core.exec.DefineNeed.SKIP_REASON
                        + ")",
                forecast.skippedRuleCount(), forecast.library().size(), forecast.libraryDependent(),
                forecast.define().size(), forecast.defineDependent());
        LOGGER.log(System.Logger.Level.DEBUG, "  library-dependent, skipped: {0}",
                forecast.library());
        LOGGER.log(System.Logger.Level.DEBUG, "  define-dependent, skipped: {0}",
                forecast.define());
    }


    /**
     * D13 item 1 / D6 — the run-level {@code Dictionary_Basis} line: which dictionary types loaded
     * (with versions), which required ones did not and <em>why</em> (the same operator-actionable
     * diagnosis the per-rule SKIP reasons carry), and how many of this run's dictionary rules could
     * actually be answered.
     *
     * <p>
     * Null — and therefore absent from {@code Conformance_Details}, following the
     * {@code Library_Metadata_Basis} precedent ({@code Fix #369}) — when every dictionary rule in
     * the run is answerable, including the trivial case of a run selecting no dictionary rules. A
     * dictionary rule here is one whose bindings call a {@code valid_external_dictionary_*} /
     * {@code dictionary_has_decode} function (registry functions since waves 1 and 3, read through
     * {@code ProviderNeeds}); the {@code dictionary_available} gate is not counted, because a rule
     * gated by it is <em>designed</em> to answer either way. Calls authored inline in the Check are
     * not walked: no shipped rule inlines one, a typeless one is a load error
     * ({@code RulePackageLoader.validateDictionaryOperationTypes}), and a typed inline one is
     * self-gating — its rule answers either way, like the gate itself.
     * </p>
     *
     * <p>
     * Runbook W4 DI2 ({@code PLAN-engine-gap-dict-unsupported} Q3): a hierarchy rule on a LOADED
     * dictionary that cannot answer at its child's level — a meddra house file converted before DI1
     * (no {@code hierarchy_by_level}), or one installed before house format 3 (no LLT level, UG-5:
     * the line names the re-install) — SKIPs too, so it counts as not answerable, and the file is
     * named in {@code Loaded:} with the remedy. Its hierarchy calls are read from the bindings and
     * the Check levels alike (the capability arm gates both). {@code PLAN-meddra-code-term-pairs}:
     * a code&harr;term pair rule on a LOADED meddra file that cannot answer at its code column's
     * level (house format 1: no {@code decodes.PTCD}) likewise — it counts as not answerable and
     * the file is named with the re-install remedy.
     * </p>
     *
     * @param dict
     *            the provider the run consulted, may be {@code null} (no directory configured)
     * @param rules
     *            the rules selected for this run (post-filter)
     */
    static @Nullable String dictionaryBasis(
            net.cumba.datatable.dictionary.house.@Nullable RuntimeDictionaryProvider dict,
            List<Rule> rules)
    {
        int dictionaryRules = 0;
        int answerable = 0;
        Set<String> unavailableNeeded = new java.util.TreeSet<>();
        Map<String, Set<String>> hierarchyGaps = new java.util.TreeMap<>();
        Map<String, Set<String>> pairGaps = new java.util.TreeMap<>();
        for (Rule rule : rules)
        {
            Set<String> needed = requiredDictionaryTypes(rule);
            boolean gap = capabilityGaps(dict, rule, hierarchyGaps, pairGaps);
            if (needed.isEmpty() && !gap)
            {
                continue;
            }
            dictionaryRules++;
            boolean ok = !gap;
            for (String type : needed)
            {
                if (dict == null || !dict.isAvailable(type))
                {
                    ok = false;
                    unavailableNeeded.add(type);
                }
            }
            if (ok)
            {
                answerable++;
            }
        }
        if (dictionaryRules == 0 || answerable == dictionaryRules)
        {
            return null;
        }
        StringBuilder basis = new StringBuilder("external dictionaries degraded: ")
                .append(answerable).append(" of ").append(dictionaryRules)
                .append(" dictionary rules in this run were answerable, the rest SKIPPED.")
                .append(" Loaded: ");
        if (dict == null || dict.loadedTypes().isEmpty())
        {
            basis.append("none");
        }
        else
        {
            boolean first = true;
            for (String type : dict.loadedTypes())
            {
                basis.append(first ? "" : ", ").append(type);
                first = false;
                String version = dict.versionOf(type);
                if (version != null && !version.isBlank())
                {
                    basis.append(' ').append(version);
                }
                Set<String> levels = hierarchyGaps.get(type);
                if (levels != null)
                {
                    basis.append(dict.hasHierarchyByLevel(type)
                            ? " (no " + String.join(",", levels) + " level in hierarchy_by_level"
                                    + predatesLltLevelNote(dict, type, levels) + ")"
                            : " (no hierarchy_by_level \u2014 re-convert it to answer the hierarchy"
                                    + " rules)");
                }
                Set<String> pairLevels = pairGaps.get(type);
                if (pairLevels != null)
                {
                    basis.append(" (no decodes.").append(String.join(",decodes.", pairLevels))
                            .append(" \u2014 re-install it to answer the code\u2194term pair rules)");
                }
            }
        }
        if (unavailableNeeded.isEmpty())
        {
            return basis.append('.').toString();
        }
        basis.append(". Not loaded: ");
        boolean first = true;
        for (String type : unavailableNeeded)
        {
            basis.append(first ? "" : "; ").append("external dictionary ").append(type).append(' ')
                    .append(dict == null
                            ? net.cumba.datatable.dictionary.house.RuntimeDictionaryProvider
                                    .notInstalledDetail()
                            : dict.unavailabilityDetail(type));
            first = false;
        }
        return basis.toString();
    }


    /**
     * Runbook W4 DI2: records, per lower-cased type, the child levels of this rule's hierarchy
     * calls (bindings and Check levels) that a LOADED dictionary cannot answer — a type that is not
     * loaded is the unavailability count's, never a gap. {@code PLAN-meddra-code-term-pairs}: and,
     * in {@code pairGaps}, the code levels of its code&harr;term pair calls that it cannot answer
     * ({@code answersPairAt}).
     *
     * @return whether the rule has such a gap
     */
    private static boolean capabilityGaps(
            net.cumba.datatable.dictionary.house.@Nullable RuntimeDictionaryProvider dict,
            Rule rule, Map<String, Set<String>> gaps, Map<String, Set<String>> pairGaps)
    {
        if (dict == null)
        {
            return false;
        }
        net.cumba.corej.core.exec.ProviderNeeds needs = net.cumba.corej.core.exec.ProviderNeeds
                .ofBindings(rule);
        for (net.cumba.corej.core.model.CheckCondition level : rule.checkConditions())
        {
            needs = needs.union(net.cumba.corej.core.exec.ProviderNeeds.ofCondition(level));
        }
        boolean gap = false;
        for (net.cumba.corej.core.exec.ProviderNeeds.HierarchyRead read : needs.hierarchyReads())
        {
            if (dict.isAvailable(read.type())
                    && !dict.answersHierarchyAt(read.type(), read.childLevel()))
            {
                gaps.computeIfAbsent(read.type().toLowerCase(Locale.ROOT),
                        k -> new java.util.TreeSet<>()).add(read.childLevel());
                gap = true;
            }
        }
        for (net.cumba.corej.core.exec.ProviderNeeds.PairRead read : needs.pairReads())
        {
            if (dict.isAvailable(read.type()) && !dict.answersPairAt(read.type(), read.codeLevel()))
            {
                pairGaps.computeIfAbsent(read.type().toLowerCase(Locale.ROOT),
                        k -> new java.util.TreeSet<>()).add(read.codeLevel());
                gap = true;
            }
        }
        return gap;
    }


    /**
     * The external-dictionary types this rule's declared operations require — empty for a
     * non-dictionary rule. Typeless dictionary operations contribute nothing (they are a load
     * error, and such a rule reports ERROR, not SKIP); {@code dictionary_available} is the gate,
     * not a requirement.
     */
    private static Set<String> requiredDictionaryTypes(Rule rule)
    {
        // PLAN-binding-expressions R17 (§0.2 d: wired in W0): read through ProviderNeeds, the one
        // reader of provider needs, over BOTH binding kinds — a dictionary call nested in a
        // compiled binding needs its dictionary just as a declared operation does, and the
        // report's dictionary-basis line must name it. dictionary_available is the gate, never a
        // need (the helper excludes it, as this loop always did).
        Set<String> needed = new LinkedHashSet<>();
        for (String dictionaryType : net.cumba.corej.core.exec.ProviderNeeds.ofBindings(rule)
                .dictionaryTypes())
        {
            needed.add(dictionaryType.toLowerCase(Locale.ROOT));
        }
        return needed;
    }

    // ------------------------------------------------------------------
    // CDISC Library enrichment
    // ------------------------------------------------------------------


    private MetadataProvider buildProvider(IDataTableManager manager, IDataTableLibraryRef library,
            StudyValidationParams params, StandardKind kind, List<String> effectiveProducts,
            RunStandard runStandard, @Nullable String tigLeg, CtSelection ctSelection)
        throws IOException
    {
        // Cache P4 (PLAN-metadata-cache-unification.md §6, ruling R2): the CDISC Library API
        // path was CUT here — a validation run can no longer reach the network, full stop. The
        // unified metadata store (CDISC_METADATA_STORE / cdisc.metadata.store) is the one
        // metadata source; without one that serves this run, the run degrades and its
        // library-dependent rules SKIP (the P0b forecast reports them up front).
        MetadataProvider stored = tryStoreProvider(params, kind, effectiveProducts, runStandard,
                tigLeg, ctSelection);
        if (stored != null)
        {
            return maybeWrapCompanion(stored, params, kind, effectiveProducts);
        }
        // The offline pickle leg that used to sit here (tryPickleProvider) was deleted by cache
        // 8g, once the rules repository's harness moved onto the store: the unified metadata store
        // is the ONE metadata source of a validation run. A pickle-configured deployment migrates
        // by seeding a store from its pickle directory (PickleStoreSeeder — the seeding surfaces
        // are P4b's cross-repo work).
        // E-4 / CE-D1 (PLAN-corej-engine-cdash-metadata): a run whose standard the store NEVER
        // serves — UNKNOWN-kind (a sponsor standard; a tig run naming no known leg) — fails CLOSED,
        // degraded like R2 below but naming its own cause. (A CDASH run is served since P2's
        // forCdash: without a store, or with one that lacks its CDASH IG, it takes R2 below.)
        // Until this fold it got the plain study-only provider, whose required_variables() /
        // expected_variables() / get_column_order_from_library() answered from the study's own
        // metadata or the empty set without a SKIP (catalog probe E2, COREJ-CDASH-9907 / 9908).
        // Data-level reads keep answering: the degraded provider still delegates them.
        if (!storeServes(kind, effectiveProducts))
        {
            return maybeWrapCompanion(
                    MetadataLibraryProvider.notServed(requireMetadataLibrary(manager, library),
                            runStandard.standard(), runStandard.version()),
                    params, kind, effectiveProducts);
        }
        // R2: no store configured, or the configured one cannot serve this run. Degrade loudly —
        // library-dependent rules SKIP with this cause — instead of falling back to the network
        // (the pre-P4 behaviour for exactly this situation was a doomed "dummy"-key API attempt
        // that ended in the same degraded provider, minus the honest message).
        MetadataProvider degraded = MetadataLibraryProvider.degraded(
                requireMetadataLibrary(manager, library),
                new IOException("No unified metadata store is available for "
                        + runStandard.standard() + " " + runStandard.version() + " (configure "
                        + net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory.STORE_ENV
                        + " / "
                        + net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory.STORE_PROPERTY
                        + " and seed it); library-dependent rules will SKIP"),
                r2Cause(params));
        return maybeWrapCompanion(degraded, params, kind, effectiveProducts);
    }


    /**
     * E9 T2 review L1 — the named cause of an R2 run: {@code "no metadata store is configured"}
     * when no tier names one (the run's own parameter, {@code CDISC_METADATA_STORE},
     * {@code cdisc.metadata.store}), {@code "the configured metadata store is not an existing
     * file"} when one is named but resolves to no file, else {@code null} — a store was opened and
     * cannot serve this run, the generic {@code LibraryAnswerability.LIBRARY_NOT_CONSULTED}.
     */
    static @Nullable String r2Cause(StudyValidationParams params)
    {
        if (net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory
                .resolveConfiguredFile(params.metadataStore()) != null)
        {
            return null;
        }
        boolean named = isSet(params.metadataStore())
                || isSet(System.getenv(
                        net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory.STORE_ENV))
                || isSet(System.getProperty(
                        net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory.STORE_PROPERTY));
        return named ? net.cumba.corej.core.exec.LibraryAnswerability.STORE_NOT_A_FILE
                : net.cumba.corej.core.exec.LibraryAnswerability.NO_STORE_CONFIGURED;
    }


    private static boolean isSet(@Nullable String aValue)
    {
        return aValue != null && !aValue.isBlank();
    }


    /**
     * The study's metadata library, or a diagnosis.
     *
     * <p>
     * {@link IDataTableManager#getMetadataLibrary} is {@code @Nullable} by contract — the interface
     * <em>default</em> returns {@code null} outright, and only a manager that overrides it answers
     * at all. Both enrichment-free legs of {@link #buildProvider} fed the result straight into
     * {@link MetadataLibraryProvider}, whose constructor ends in
     * {@code Objects.requireNonNull(aLibrary, "library")} — so a manager without metadata support
     * failed a clinical run with a bare {@code NullPointerException: library}, naming neither the
     * manager nor the study. NullAway is what surfaced it.
     * </p>
     *
     * <p>
     * ⚠ Not a silent degrade: every query the engine makes about the study's own columns goes
     * through this library, so a run without one cannot answer anything and must stop. The shipped
     * {@code LocalDataTableManager} always has one (it falls back to a column-metadata adapter over
     * the library itself), which is why the hole was latent rather than observed.
     * </p>
     *
     * @param aManager
     *            the manager serving the run
     * @param aLibrary
     *            the study library being validated
     * @return the attached metadata library, never {@code null}
     * @throws IOException
     *             when the manager attaches none
     */
    private static IMetadataLibrary requireMetadataLibrary(IDataTableManager aManager,
            IDataTableLibraryRef aLibrary)
        throws IOException
    {
        IMetadataLibrary metadata = aManager.getMetadataLibrary(aLibrary);
        if (metadata == null)
        {
            // ⚠ Name BOTH the manager and the library ref. The NPE this replaced named
            // neither, and the first version of this message named only the manager — which is
            // the same gap one level up, and the guard test's substring assertion did not catch
            // it (review N2, 2026-09-17).
            throw new IOException("the data table manager " + aManager.getClass().getName()
                    + " attaches no metadata library to the study " + aLibrary
                    + "; a validation run needs one to read the study's own column metadata");
        }
        return metadata;
    }


    /**
     * {@code Fix #218} ({@code plans/done/PLAN-cross-standard-absence-skip.md}) — the dataset names
     * that belong to a CDISC standard <b>this run does not validate</b>.
     *
     * <p>
     * The owner's invocation ruling is that <i>"when ADaM is validated, SDTM is made available for
     * the cross-standard checks ONLY"</i>. ⇒ SKIP for a rule such as {@code CDISC-AD0204}
     * (<code>var_exists(DM.AGE) and AGE != DM.AGE</code>) must engage on <b>"SDTM was not
     * supplied"</b> — a property of the <em>invocation</em> — and never on <i>"an ADaM package
     * reports DM missing"</i>, which a package-scoped precondition structurally cannot express.
     * </p>
     *
     * <p>
     * ⚑ The catalogue already exists and is already ADaM-conditional: {@link #maybeWrapCompanion}
     * wraps the run provider in a {@link CompanionDomainsProvider} <b>iff</b> the run is
     * ADaM-family <b>and</b> a companion SDTM product resolved, and that decorator's <em>only</em>
     * overridden accessor is {@link MetadataProvider#getStandardDatasetNames()}, answered from the
     * companion SDTMIG product (EC-14 layer (ii)). So the {@code instanceof} below is the precise
     * test: on a non-ADaM run the same accessor returns the run's <b>own</b> standard's datasets,
     * which must never be treated as foreign, and the {@code instanceof} excludes exactly that
     * case.
     * </p>
     *
     * <p>
     * ⚠ Degrades to an empty set — i.e. to the pre-{@code Fix #218} engine — when no companion
     * product is available (no store, or the store lacks it). {@link #maybeWrapCompanion} already
     * logs a WARNING there, so the degradation is never silent.
     * </p>
     *
     * @param provider
     *            the run's metadata provider, as returned by {@code buildProvider}
     * @return the upper-cased cross-standard dataset names; empty when the run has none
     */
    public static Set<String> crossStandardDatasets(@Nullable MetadataProvider provider)
    {
        if (!(provider instanceof CompanionDomainsProvider companion))
        {
            return Set.of();
        }
        List<String> names = companion.getStandardDatasetNames();
        if (names == null || names.isEmpty())
        {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String name : names)
        {
            if (name != null && !name.isBlank())
            {
                out.add(name.trim().toUpperCase(Locale.ROOT));
            }
        }
        return Set.copyOf(out);
    }


    /**
     * EC-14 layer (ii) — on an ADaM-family run, wrap {@code base} in a
     * {@link CompanionDomainsProvider} so the {@code standard_domains} operation enumerates the
     * companion SDTM product's domains instead of the (empty) ADaM set. Non-ADaM runs are returned
     * unchanged. Package-private static so the seam is unit-testable without a full run.
     *
     * <p>
     * ⛔ <b>This is the whole surface a declared SDTM product touches on an ADaM run</b> (plan
     * §2.4): {@link CompanionDomainsProvider} overrides {@code getStandardDatasetNames()} and
     * delegates everything else, so declaring {@code sdtmig/3-1-1} changes which product answers
     * that one accessor and nothing else. It is never injected into the ADaM
     * {@code MetadataLibraryProvider}, whose required/expected/column-order accessors branch on
     * {@code hasSdtmProduct()}.
     * </p>
     *
     * @param base
     *            the run's metadata provider.
     * @param params
     *            the run parameters (standard / version / declared metadata products).
     * @param kind
     *            the resolved {@link StandardKind}.
     * @return {@code base}, or a {@link CompanionDomainsProvider} wrapping it.
     */
    static MetadataProvider maybeWrapCompanion(MetadataProvider base, StudyValidationParams params,
            StandardKind kind, List<String> effectiveProducts)
    {
        boolean adamFamily = kind == StandardKind.ADAM || isTigAdamRun(effectiveProducts);
        if (!adamFamily)
        {
            return base;
        }
        // ⚑ The Q-12d "defaulted to the newest SDTMIG" warning lived here. R10 deleted the
        // fallback itself, so a run with no declared companion is reported (in the shared wrap),
        // before this point. The store is the only companion source: the API fallback loader that
        // followed it was a parameter every production caller passed as null, retired with
        // PLAN-retire-dead-multi-match-lookup U11 (C40) together with the record's log-only
        // defaulted / declared flags (C41 — every companion is a declared product since R10).
        // PLAN-corej-engine-followups-0e D11: the wrap itself is the one helper the .cdt harness
        // shares (CompanionSdtmDefaults.wrap), so a scenario runs as its package does here.
        return CompanionSdtmDefaults.wrap(base, effectiveProducts,
                c -> companionFromStore(c, params.metadataStore()));
    }


    /**
     * <b>TX-D1</b> ({@code PLAN-engine-tig-standard-runs}, refining review finding R-2 / ruling V2)
     * — the run's TIG leg, or {@code null} for a run that names none; a run left with more than one
     * distinct leg fails loudly.
     *
     * <p>
     * The legs counted are <b>the user's</b> ({@code --metadata-products} tokens naming a TIG leg)
     * when there are any, <b>else the selected packages' declared primaries</b>. A declared
     * companion ({@link net.cumba.corej.core.model.StandardRef.Role#COMPANION}) is never a leg: the
     * {@code TIG-ADAM} package declares {@code tig/<v>/sdtm} as its ADaM leg's companion (TX-D10).
     * Among the user's tokens, an {@code sdtm} leg named <em>after</em> an {@code adam} leg is that
     * ADaM leg's companion too ({@code -mp tig/1-0/adam,tig/1-0/sdtm} keeps the ADaM run with its
     * SDTM companion).
     * </p>
     *
     * <p>
     * ⛔⛔ <b>What the abort replaces: a loud SKIP that had silently become a vacuous PASS.</b> A TIG
     * package declaring all four legs as primaries, {@code adam} first, routed a whole SDTM-shaped
     * run onto the ADaM leg, where every SDTM domain resolved empty (Fix #373). And the first form
     * of this guard returned as soon as ANY user token named a leg, so
     * {@code -mp tig/1-0/send,tig/1-0/sdtm} silently took {@code send}. Guessing a family from
     * declaration or typing ORDER is the one thing the run must not do, so it asks the user
     * instead. Per-leg TIG packages (TX-D7) make the common case a single declared primary.
     * </p>
     *
     * <p>
     * The leg decides the run's kind only when the run standard is {@code tig}
     * ({@link StandardKind#of}); the report's {@code Sub_Standard} reads the same value.
     * </p>
     *
     * @param userProducts
     *            the run's own {@code --metadata-products} tokens, in the user's order
     * @param declared
     *            every standard the selected packages declare, with its role
     * @return the run's leg ({@code sdtm}, {@code send}, {@code cdash}, {@code adam}, …), or
     *         {@code null} when neither the user nor a primary names one
     * @throws StudyValidationException
     *             when more than one distinct leg remains
     */
    static @Nullable String requireDisambiguatedTigLeg(List<String> userProducts,
            List<net.cumba.corej.core.model.StandardRef> declared)
    {
        Set<String> legs = new LinkedHashSet<>();
        for (String product : userProducts)
        {
            String leg = tigLegOfLoose(product);
            boolean adamCompanion = TigLegs.SDTM.equals(leg) && legs.contains(TigLegs.ADAM);
            if (leg != null && !adamCompanion)
            {
                legs.add(leg);
            }
        }
        boolean userNamed = !legs.isEmpty();
        if (!userNamed)
        {
            for (net.cumba.corej.core.model.StandardRef ref : declared)
            {
                String leg = ref.role() == net.cumba.corej.core.model.StandardRef.Role.PRIMARY
                        ? tigLegOfLoose(ref.id())
                        : null;
                if (leg != null)
                {
                    legs.add(leg);
                }
            }
        }
        if (legs.size() <= 1)
        {
            return legs.isEmpty() ? null : legs.iterator().next();
        }
        throw new StudyValidationException((userNamed ? "The run names more than one TIG leg "
                : "The selected rule package(s) declare more than one TIG leg ") + legs
                + ", so the run cannot tell which standard to resolve metadata against. Name one"
                + " in Metadata Products (-mp / --metadata-products on the CLI), for example"
                + " 'tig/1-0/sdtm'. Choosing for you would silently decide the run's whole metadata"
                + " family from the order the legs happen to be named in.");
    }


    /**
     * {@code MetadataProductKeys.tigLegOf} for a key in EITHER spelling.
     *
     * <p>
     * ⚠ Its {@code TIG_LEG_KEY} pattern requires the {@code standards/} namespace, but a package's
     * declared id is stored bare ({@code tig/1-0/adam}) and a user's {@code -mp} token may be
     * either. Reading a declared id with the strict form silently answers "no leg" for every
     * package — which is exactly how the first cut of this guard failed to fire.
     * </p>
     */
    private static @Nullable String tigLegOfLoose(@Nullable String idOrKey)
    {
        if (idOrKey == null || idOrKey.isBlank())
        {
            return null;
        }
        String key = idOrKey.startsWith("standards/") ? idOrKey : "standards/" + idOrKey;
        return MetadataProductKeys.tigLegOf(key);
    }


    /**
     * True when the FIRST declared TIG product key is the ADaM leg ({@code standards/tig/<v>/adam})
     * — the successor of the removed {@code -s tig -ss adam} form.
     *
     * <p>
     * ⚑ TX-D10 / TX-G5 ({@code PLAN-engine-tig-standard-runs}): a run whose own standard is
     * {@code tig} no longer needs this — its ADaM leg is {@code ADAM}-kind
     * ({@link StandardKind#of}). Its one remaining role is a run whose standard is <b>not</b>
     * {@code tig} but whose first declared TIG key is the ADaM leg (a sponsor package with
     * {@code -mp tig/<v>/adam}): such a run still takes the ADaM companion wrap
     * ({@link #maybeWrapCompanion}), the ADaM CT roots ({@link #ctRootsOf}) and the store's ADaM
     * branch ({@link #storeServes}). Retiring it would change a non-TIG behaviour.
     * </p>
     */
    private static boolean isTigAdamRun(List<String> effectiveProducts)
    {
        return CompanionSdtmDefaults.declaresTigAdam(effectiveProducts);
    }


    /**
     * Builds a metadata provider from the unified metadata store when one is configured
     * ({@code CDISC_METADATA_STORE} / {@code cdisc.metadata.store}) and it carries the run's
     * products, with the run's resolved {@link CtSelection} (define-ct plan §4.2 — the user's list,
     * the define's declaration or, since PLAN-ct-packages-default-and-ts-source CTD-2, the Trial
     * Summary's CDISC CT versions) supplying the CT package ids; a TS selection's evidence reaches
     * the D3 abort message from {@link CtSelection#trialSummary()}. Returns {@code null} — the
     * caller then degrades the run (cache P4 / ruling R2: library-dependent rules SKIP; there is no
     * other metadata path any more) — when no store is configured, the store cannot be opened, or
     * it lacks a needed product. Package-private static for unit testing.
     *
     * <p>
     * {@code PUBLISHED_CT_PACKAGES} on this path is the store's whole published enumeration on
     * every family (plan §1.1-1). ⚑ The overload that defaulted the selection to the user's CT
     * field alone had no production caller and was retired with PLAN-retire-dead-multi-match-lookup
     * U13 (C38); tests supply the default themselves.
     * </p>
     */
    static @Nullable MetadataProvider tryStoreProvider(StudyValidationParams params,
            StandardKind kind, List<String> effectiveProducts, RunStandard runStandard,
            @Nullable String tigLeg, CtSelection ctSelection)
    {
        // SDTM-kind, ADaM, CDASH (PLAN-corej-engine-cdash-metadata P2: forCdash) — a tig run's
        // kind is its leg's (TX-D2) — or a non-tig run declaring the TIG ADaM leg first; every
        // other run is buildProvider's not-served arm.
        if (!storeServes(kind, effectiveProducts))
        {
            return null;
        }
        // ⭐ F2 (final cross-plan review): the run's OWN store parameter is the top tier — an
        // explicitly named store must never lose to an ambient CDISC_METADATA_STORE.
        Path file = net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory
                .resolveConfiguredFile(params.metadataStore());
        if (file == null)
        {
            return null;
        }
        net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory factory;
        try
        {
            factory = net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory.open(file);
        }
        catch (net.cumba.cdisc.metadata.store.StoreFormatException e)
        {
            // T1-10 (a), PLAN-define-ct-evaluation: an OLD-FORMAT store is the one open failure
            // that is NOT R2. A format bump hits every user on the same upgrade; degrading would
            // silently take the library-dependent rules away from all of them. The message is the
            // store's neutral one (m1) — each surface appends its own remedy.
            throw new StudyValidationException(e.describe(), e);
        }
        catch (IOException e)
        {
            // A configured store that cannot be opened is worth a loud line, but the disposition
            // is the R2 degraded run, not an abort: since cache P4 there is no other metadata
            // path, so the library-dependent rules SKIP visibly.
            LOGGER.log(System.Logger.Level.WARNING,
                    "Configured metadata store {0} cannot be opened ({1}); the run degrades and "
                            + "the library-dependent rules will SKIP.",
                    file, e.getMessage());
            return null;
        }
        Optional<MetadataProvider> provider;
        // The CT package ids this run intends to load from the store — the §4.4 "named" set,
        // after root filtering (a root the run does not consume is not named, §4.5.1).
        List<String> namedCtIds;
        // TX-D5 (PLAN-engine-tig-standard-runs): every TIG provider is built with the
        // leg-qualified version <v>/<leg> — the store key's tail (standards/tig/<v>/<leg>) and what
        // the family-name readers below the kind read the leg from (TigLegs.familyOf).
        String libraryVersion = TigLegs.isTig(runStandard.standard())
                ? TigLegs.legQualified(runStandard.version(), tigLeg)
                : runStandard.version();
        try
        {
            if (kind == StandardKind.SDTM)
            {
                MetadataProductKeys.SdtmLoader loader = MetadataProductKeys
                        .firstSdtmLoader(effectiveProducts);
                String libStd = loader != null ? loader.standard() : runStandard.standard();
                String libVersion = loader != null ? loader.version() : libraryVersion;
                // §4.3 (define-ct plan): ALL matching packages join the merge, newest first — and a
                // SEND-family run's own CT root (sendct) precedes the sdtmct fallback root. The
                // roots come from ctRootsOf, the one helper the CT selection also reads, so the
                // selection and this provider cannot disagree about what the run consumes.
                List<String> ctIds = new ArrayList<>();
                for (String root : ctRootsOf(kind, runStandard, tigLeg, effectiveProducts)
                        .consumed())
                {
                    ctIds.addAll(ctIdsWithPrefix(ctSelection.packageIds(), root));
                }
                namedCtIds = ctIds;
                provider = factory.forSdtm(libStd, libVersion, ctIds);
            }
            else if (kind == StandardKind.CDASH)
            {
                // PLAN-corej-engine-cdash-metadata C-1 / C-6 (E-2, CE-D4, CE-D5): the CDASH IG of
                // the run's (standard, version) — a CDASH package declares cdashig/<v> as its
                // primary — with the two CT roots kept apart: cdashct then sdtmct (the roots
                // ctRootsOf names, so the selection and the provider cannot disagree), the
                // codetable edition following the sdtmct head. Bound CT only: the user's
                // selection or the define's declaration (CtSelection), never a self-picked package.
                List<String> cdashCts = ctIdsWithPrefix(ctSelection.packageIds(), CDASHCT_ROOT);
                List<String> sdtmCts = ctIdsWithPrefix(ctSelection.packageIds(), SDTMCT_ROOT);
                namedCtIds = new ArrayList<>(cdashCts);
                namedCtIds.addAll(sdtmCts);
                provider = factory.forCdash(runStandard.standard(), libraryVersion, cdashCts,
                        sdtmCts);
            }
            else
            {
                List<String> adamCts = ctIdsWithPrefix(ctSelection.packageIds(), "adamct");
                List<String> sdtmCts = ctIdsWithPrefix(ctSelection.packageIds(), "sdtmct");
                namedCtIds = new ArrayList<>(adamCts);
                namedCtIds.addAll(sdtmCts);
                provider = factory.forAdam(runStandard.standard(), libraryVersion,
                        effectiveProducts, adamCts, sdtmCts);
            }
        }
        catch (UncheckedIOException e)
        {
            // D-27 (review round 2, L1): products bind lazily, so a corrupt product entry (an
            // embedded key that mismatches its file) surfaces HERE, on first access, not at
            // open. Same disposition as an unopenable store: R2 degrade, loud, with the remedy.
            LOGGER.log(System.Logger.Level.WARNING,
                    "Configured metadata store {0} holds a corrupt product entry ({1}); the run "
                            + "degrades and the library-dependent rules will SKIP. Re-seed the "
                            + "store to repair it.",
                    file, e.getMessage());
            return null;
        }
        if (provider.isPresent())
        {
            // §4.4 (D3, define-ct P5): the store is serving this run, so every CT package the run
            // NAMED for a root it consumes must actually be present — a named-but-unavailable
            // package aborts, never quietly becomes the empty substitution inside the factory.
            // Root filtering already happened above, so a declared package for a root this run
            // does not consume was never named here (§4.5.1: ignored silently); and with a
            // populated user field the declaration never reached the selection at all (row 6).
            requireNamedCtPackagesPresent(factory, file, namedCtIds, ctSelection.source(),
                    ctSelection.trialSummary());
            LOGGER.log(System.Logger.Level.INFO,
                    "Using unified metadata store at {0} for {1} {2} (metadata products {3})", file,
                    runStandard.standard(), runStandard.version(), effectiveProducts);
            return provider.get();
        }
        LOGGER.log(System.Logger.Level.WARNING,
                "Metadata store {0} has no product for {1} {2}; the run degrades and the "
                        + "library-dependent rules will SKIP.",
                file, runStandard.standard(), runStandard.version());
        return null;
    }


    /**
     * Loads the companion SDTM product from the configured unified metadata store, else
     * {@code null} — since cache 8g the only offline companion source (the pickle leg that used to
     * follow it is deleted, and so is the API fallback loader that used to come after it).
     * {@code aExplicitStore} is the run's own {@link StudyValidationParams#metadataStore()}, so the
     * companion is read from the SAME store {@link #tryStoreProvider} served the run from — never
     * from an ambient {@code CDISC_METADATA_STORE} outranking the store the caller named (F2).
     */
    static @Nullable MetadataProvider companionFromStore(CompanionSdtmDefaults.Companion c,
            @Nullable String aExplicitStore)
    {
        Path file = net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory
                .resolveConfiguredFile(aExplicitStore);
        if (file == null)
        {
            return null;
        }
        try
        {
            return net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory.open(file)
                    .forSdtm(c.loaderStandard(), c.loaderVersion(), List.<String> of())
                    .orElse(null);
        }
        catch (net.cumba.cdisc.metadata.store.StoreFormatException e)
        {
            // T1-10 (a): same disposition as tryStoreProvider — abort, never degrade.
            throw new StudyValidationException(e.describe(), e);
        }
        catch (IOException e)
        {
            LOGGER.log(System.Logger.Level.WARNING,
                    "Configured metadata store {0} cannot be opened for the companion SDTM "
                            + "product ({1}).",
                    file, e.getMessage());
            return null;
        }
        catch (UncheckedIOException e)
        {
            // D-27 (review round 2, L1): a corrupt companion product entry binds lazily and
            // fails here; degrade loudly, as tryStoreProvider does.
            LOGGER.log(System.Logger.Level.WARNING,
                    "Configured metadata store {0} holds a corrupt companion product entry ({1}); "
                            + "the companion is not served. Re-seed the store to repair it.",
                    file, e.getMessage());
            return null;
        }
    }


    /**
     * §4.4 (owner ruling D3, define-ct P5) — <b>abort when something named is missing or unusable;
     * skip when nothing is named at all.</b> Called only once the store is actually serving the
     * run: every CT package id the run named for a consumed root must be
     * {@link net.cumba.cdisc.metadata.store.Presence#PRESENT}, else the run aborts naming the
     * package — the factory's quiet empty-package substitution must never stand in for a package
     * someone asked for.
     *
     * <p>
     * The abort rows this implements: a missing <em>declared</em> package while the declaration is
     * in play (row 3 — escapable, because filling the field takes the declaration out of play
     * entirely, row 6), a missing <em>TS-derived</em> package while the Trial Summary is the source
     * (CTD-2 row T2 — escapable the same way), and a missing <em>user-selected</em> package (row
     * 5). An empty {@code aNamedCtIds} — nothing named ({@code CtSelection.Source.NONE}), or every
     * id root-filtered away — checks nothing: that is the cache ruling's territory (run with no CT;
     * CT-dependent rules SKIP visibly).
     * </p>
     *
     * @param aFactory
     *            the factory over the serving store
     * @param aStoreFile
     *            the store file, for the message
     * @param aNamedCtIds
     *            the root-filtered CT package ids this run intends to load
     * @param aSource
     *            where the selection came from (decides the message, not the check)
     * @throws StudyValidationException
     *             when a named package is absent or its id is malformed
     */
    static void requireNamedCtPackagesPresent(
            net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory aFactory,
            Path aStoreFile, List<String> aNamedCtIds, CtSelection.Source aSource)
    {
        requireNamedCtPackagesPresent(aFactory, aStoreFile, aNamedCtIds, aSource, null);
    }


    /**
     * As
     * {@link #requireNamedCtPackagesPresent(net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory, Path, List, CtSelection.Source)},
     * with the Trial Summary evidence a {@link CtSelection.Source#TS} abort cites per package
     * (CTD-2: the TS row is named beside the package).
     */
    static void requireNamedCtPackagesPresent(
            net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory aFactory,
            Path aStoreFile, List<String> aNamedCtIds, CtSelection.Source aSource,
            CtSelection.@Nullable TrialSummaryEvidence aTrialSummary)
    {
        // One loop and one wording for both runs (PLAN-define-ct-evaluation T1-2 a): the
        // Define-XML conformance run applies D3 through the same helper.
        CtPresence.requireNamedPresent(aFactory::presence, aFactory.publishedCtPackages(),
                aStoreFile, aNamedCtIds, aSource, aTrialSummary);
    }

    /**
     * The CT roots a run consumes and the root its Trial Summary maps to (fold F4: decided by the
     * run's family and primary product, never by a TS column).
     *
     * @param consumed
     *            the roots the store provider names packages for, in its load order
     * @param trialSummaryRoot
     *            {@code sdtmct} or {@code sendct} when the run reads TS, else {@code null}
     */
    record CtRoots(List<String> consumed, @Nullable String trialSummaryRoot)
    {
    }

    /**
     * The one answer to "which CT roots does this run consume, and which root does its Trial
     * Summary state?" — read by the CT selection (CQ5 (a), CTD-2) and by {@link #tryStoreProvider}
     * alike, so the two cannot disagree. It follows {@code tryStoreProvider}'s own branches:
     * <ul>
     * <li>an SDTM-kind run ({@code sdtmig/*}, {@code sendig/*}): {@code sdtmct}, preceded by
     * {@code sendct} when the primary product is SEND-family ({@code sendig/*} carries standard
     * {@code sendig}); its TS root is {@code sendct} for SEND, else {@code sdtmct};</li>
     * <li>an ADaM-family run (an ADaM product, or a TIG ADaM leg): {@code adamct} + {@code sdtmct};
     * ADaM has no Trial Summary, so its CT is the define's only (CTD-2);</li>
     * <li>a CDASH run ({@code cdashig/*}; {@code PLAN-corej-engine-cdash-metadata} CE-D4):
     * {@code cdashct} + {@code sdtmct}; collected data has no Trial Summary, so its CT is the
     * user's selection or the define's only;</li>
     * <li>anything else (a sponsor standard, a {@code tig} run naming no known leg) consumes no
     * root and never reads TS.</li>
     * </ul>
     * <p>
     * A run whose standard is {@code tig} takes its leg's family row
     * ({@code PLAN-engine-tig-standard-runs} TX-D3; its kind is the leg's,
     * {@link StandardKind#of}): the {@code sdtm} leg {@code sdtmct} (TS root {@code sdtmct}), the
     * {@code send} leg {@code sendct} + {@code sdtmct} (TS root {@code sendct}), the {@code cdash}
     * leg {@code cdashct} + {@code sdtmct}, the {@code adam} leg {@code adamct} + {@code sdtmct} —
     * never a TIG-specific root (the store holds none).
     * </p>
     *
     * @param kind
     *            the run's kind
     * @param runStandard
     *            the derived run standard
     * @param tigLeg
     *            the run's TIG leg ({@link #requireDisambiguatedTigLeg}), or {@code null}
     * @param effectiveProducts
     *            the effective product list
     * @return the consumed roots and the Trial Summary root
     */
    static CtRoots ctRootsOf(StandardKind kind, RunStandard runStandard, @Nullable String tigLeg,
            List<String> effectiveProducts)
    {
        if (kind == StandardKind.SDTM)
        {
            boolean sendStandard = runStandard.standard() != null
                    && runStandard.standard().toLowerCase(Locale.ROOT).startsWith("send");
            boolean sendLeg = TigLegs.isTig(runStandard.standard()) && TigLegs.SEND.equals(tigLeg);
            if (sendStandard || sendLeg)
            {
                return new CtRoots(List.of(TrialSummaryCt.SENDCT_ROOT, SDTMCT_ROOT),
                        TrialSummaryCt.SENDCT_ROOT);
            }
            return new CtRoots(List.of(SDTMCT_ROOT), SDTMCT_ROOT);
        }
        if (kind == StandardKind.ADAM || isTigAdamRun(effectiveProducts))
        {
            return new CtRoots(List.of(ADAMCT_ROOT, SDTMCT_ROOT), null);
        }
        if (kind == StandardKind.CDASH)
        {
            // CE-D4 (PLAN-corej-engine-cdash-metadata): cdashct first, then sdtmct (420 of
            // CDASHIG 2.3's 455 codelist references are SDTM CT); collected data carries no Trial
            // Summary, so no TS root — the CT is the user's selection or the define's only.
            return new CtRoots(List.of(CDASHCT_ROOT, SDTMCT_ROOT), null);
        }
        return new CtRoots(List.of(), null);
    }


    /**
     * Whether the metadata store serves a run of this kind at all — an SDTM-kind run, an ADaM run,
     * a CDASH run ({@code PLAN-corej-engine-cdash-metadata} P2) or a non-{@code tig} run declaring
     * the TIG ADaM leg first ({@link #tryStoreProvider}'s branches). A {@code tig} run is served on
     * each of its four legs through its leg's kind ({@code PLAN-engine-tig-standard-runs}, TX-D2).
     * Every other run (a sponsor standard, a {@code tig} run naming no known leg) is never served:
     * {@link #buildProvider} degrades it with that cause, whether a store is configured or not.
     */
    private static boolean storeServes(StandardKind kind, List<String> effectiveProducts)
    {
        return kind == StandardKind.SDTM || kind == StandardKind.ADAM || kind == StandardKind.CDASH
                || isTigAdamRun(effectiveProducts);
    }


    /**
     * The lazy Trial Summary read behind
     * {@link CtSelection#resolve(List, List, java.util.Collection, java.util.function.Supplier)}:
     * the primary library's member named {@code TS} (case-insensitively, target or reference — a
     * dataset filter that excludes TS does not hide it), read through the SAME soft-memoised
     * supplier the validator uses, so nothing is loaded twice.
     *
     * <p>
     * CQ6 (a): a TS that is absent or that fails to load is "nothing from TS" — never a run abort.
     * Any {@link RuntimeException} is caught, not only {@link UncheckedIOException}: a provider or
     * codec can fail a member load with any unchecked exception. The validator still reports the
     * member's own load failure per dataset.
     * </p>
     */
    private static CtSelection.TrialSummaryEvidence trialSummaryCt(LoadedLibrary aLoaded,
            String aCtRoot)
    {
        Supplier<IDataTable> ts = null;
        for (DatasetEntry target : aLoaded.targets())
        {
            if (TRIAL_SUMMARY.equals(stripExtUpper(target.domain())))
            {
                ts = target.tableSupplier();
                break;
            }
        }
        if (ts == null)
        {
            for (ReferenceDataset ref : aLoaded.references())
            {
                if (TRIAL_SUMMARY.equals(stripExtUpper(ref.domain())))
                {
                    ts = ref.supplier();
                    break;
                }
            }
        }
        if (ts == null)
        {
            return CtSelection.TrialSummaryEvidence.EMPTY;
        }
        try
        {
            return TrialSummaryCt.read(ts.get(), aCtRoot);
        }
        catch (RuntimeException e)
        {
            LOGGER.log(System.Logger.Level.WARNING,
                    "The Trial Summary (TS) could not be read for the run''s CT selection ({0}); "
                            + "no CT is taken from it.",
                    String.valueOf(e.getMessage()));
            return CtSelection.TrialSummaryEvidence.EMPTY;
        }
    }


    /** The declared packages of the roots the run consumes (the store provider's prefix test). */
    static List<net.cumba.cdisc.metadata.store.CtStandardRef> consumedRootDeclarations(
            List<net.cumba.cdisc.metadata.store.CtStandardRef> aDeclared,
            List<String> aConsumedRoots)
    {
        List<net.cumba.cdisc.metadata.store.CtStandardRef> out = new ArrayList<>();
        for (net.cumba.cdisc.metadata.store.CtStandardRef ref : aDeclared)
        {
            if (CtSelection.namesAConsumedRoot(List.of(ref.packageId()), aConsumedRoots))
            {
                out.add(ref);
            }
        }
        return out;
    }


    /**
     * The run note for a Trial Summary read (CQ7 (a), CQ4 (a), fold F3), or {@code null}: on a
     * {@link CtSelection.Source#TS} selection it names the packages taken and the TS values they
     * came from; whenever the read ignored a CDISC-CT value that is not one valid ISO date it lists
     * those values — also on a run that ends {@code NONE} or {@code DEFINE}. A read that found
     * nothing (TS absent, without CDISC-CT rows, unreadable — CQ6) adds no note.
     */
    static @Nullable String trialSummaryNote(CtSelection aSelection)
    {
        CtSelection.TrialSummaryEvidence ev = aSelection.trialSummary();
        if (ev == null)
        {
            return null;
        }
        List<String> parts = new ArrayList<>(2);
        if (aSelection.source() == CtSelection.Source.TS)
        {
            List<String> taken = new ArrayList<>(ev.refs().size());
            for (CtSelection.TsRef ref : ev.refs())
            {
                taken.add(ref.packageId() + " (" + ref.evidence() + ")");
            }
            parts.add("CT Packages is blank and no Define-XML declares CT for this run; CT taken"
                    + " from the Trial Summary: " + String.join(", ", taken));
        }
        if (!ev.ignored().isEmpty())
        {
            parts.add("Trial Summary CT value(s) ignored, not one valid ISO date (YYYY-MM-DD): "
                    + String.join(", ", ev.ignored()));
        }
        return parts.isEmpty() ? null : String.join("; ", parts);
    }


    /**
     * The §4.2 run-level mismatch note, or {@code null} when there is nothing to report: the define
     * declares no CT packages, or the declared set equals (order-insensitively) the set of package
     * ids the run used.
     *
     * <p>
     * The comparison is against the run's CT <em>selection</em>, before any root filtering — §4.5.1
     * rules that a declared package for a root the run does not consume is ignored
     * <em>silently</em>, so post-filter comparison would wrongly flag exactly that case.
     * </p>
     *
     * @param aDeclared
     *            the define's declared CT packages (empty when none)
     * @param aUsed
     *            the CT package ids the run's selection resolved to
     * @return the note text, or {@code null} when declaration and selection agree
     */
    static @Nullable String ctDeclarationMismatch(
            List<net.cumba.cdisc.metadata.store.CtStandardRef> aDeclared, List<String> aUsed)
    {
        if (aDeclared.isEmpty())
        {
            return null;
        }
        Set<String> declaredIds = new LinkedHashSet<>();
        for (net.cumba.cdisc.metadata.store.CtStandardRef ref : aDeclared)
        {
            declaredIds.add(ref.packageId());
        }
        Set<String> usedIds = new LinkedHashSet<>(aUsed);
        if (declaredIds.equals(usedIds))
        {
            return null;
        }
        return "define declares " + String.join(", ", declaredIds) + "; run used "
                + (usedIds.isEmpty() ? "none" : String.join(", ", usedIds));
    }


    /**
     * CT-R3 (owner ruling 2026-09-09) — joins the engine's computed CT declaration mismatch with
     * the caller's {@link StudyValidationParams#ctResolutionNote() resolution note} into the ONE
     * existing {@code CT_Declaration_Mismatch} field: engine text first, caller text appended,
     * either alone when the other is null/blank, {@code null} when both are — so the "absent when
     * they agree" contract of the field is unchanged.
     */
    static @Nullable String joinCtNotes(@Nullable String aEngineMismatch,
            @Nullable String aCallerNote)
    {
        boolean haveCaller = aCallerNote != null && !aCallerNote.isBlank();
        if (aEngineMismatch == null)
        {
            return haveCaller ? aCallerNote : null;
        }
        return haveCaller ? aEngineMismatch + "; " + aCallerNote : aEngineMismatch;
    }


    /**
     * Every id in {@code aIds} starting with {@code aPrefix}, newest first (define-ct plan §4.3: a
     * multi-package selection is merged with newest-first precedence within a root; the
     * lexicographic order works because CT ids end in an ISO date).
     */
    static List<String> ctIdsWithPrefix(List<String> aIds, String aPrefix)
    {
        List<String> out = new ArrayList<>();
        for (String id : aIds)
        {
            if (id != null && id.startsWith(aPrefix))
            {
                out.add(id);
            }
        }
        out.sort(java.util.Comparator.reverseOrder());
        return out;
    }

    // ------------------------------------------------------------------
    // Rule loading
    // ------------------------------------------------------------------


    /**
     * Resolve the effective rules directory. Precedence: an explicit value (the CLI's
     * {@code --rules-dir} or a REST request) wins; otherwise the {@link #ENV_RULES_DIR} environment
     * variable, then the {@link #SP_RULES_DIR} system property; finally {@link #DEFAULT_RULES_DIR}.
     */
    static String resolveRulesDir(@Nullable String explicit, @Nullable String envValue,
            @Nullable String propValue)
    {
        if (explicit != null && !explicit.isBlank())
        {
            return explicit;
        }
        if (envValue != null && !envValue.isBlank())
        {
            return envValue;
        }
        if (propValue != null && !propValue.isBlank())
        {
            return propValue;
        }
        return DEFAULT_RULES_DIR;
    }


    private static String resolveRulesDir(@Nullable String explicit)
    {
        return resolveRulesDir(explicit, System.getenv(ENV_RULES_DIR),
                System.getProperty(SP_RULES_DIR));
    }


    /**
     * The effective rules directory for the current environment ({@link #ENV_RULES_DIR} /
     * {@link #SP_RULES_DIR} / {@link #DEFAULT_RULES_DIR}), with no per-run override. Exposed so the
     * REST layer can enumerate the available rule packs (standards / versions / rule ids) from the
     * same directory a run would use.
     */
    public static String effectiveRulesDir()
    {
        return resolveRulesDir(null);
    }

    /** The invariant filename prefix of a rule package: {@code rules-<short>.json}. */
    private static final String RULE_PACKAGE_PREFIX = "rules-";

    /** The invariant filename suffix of a rule package: {@code rules-<short>.json}. */
    private static final String RULE_PACKAGE_SUFFIX = ".json";

    /**
     * The packages a run selects, and the library standards they declare (R6/R7).
     *
     * @param files
     *            the selected package files, in load order
     * @param declared
     *            every standard those packages declare, in package order
     * @param manifest
     *            the rules directory's {@code packages.json}, whose rule-id map the run applies
     * @param corpus
     *            the manifest's corpus provenance when at least one selected file is one of its
     *            entries, else {@code null}: a run of sponsor files alone ran no package of that
     *            corpus and must not name it (Q11 review M1-3)
     */
    record RuleSelection(SequencedSet<Path> files,
            List<net.cumba.corej.core.model.StandardRef> declared,
            net.cumba.corej.core.RulePackageManifest manifest,
            net.cumba.corej.core.RulePackageManifest.@Nullable Corpus corpus)
    {
    }


    /**
     * The run's loaded rules — one per {@code Core.Id} ({@link OneRulePerId}) — and its rule-id map
     * ({@code PLAN-bugfix-corej-rule-per-domain-copies} 5.5).
     *
     * @param rules
     *            the loaded rules, in load order
     * @param idMap
     *            the run's rule-id map
     * @param ruleHashes
     *            each loaded rule's content hash ({@link net.cumba.corej.core.RuleContentHash},
     *            over the package entry it was loaded from), keyed by its effective id
     *            ({@code PLAN-feature-rule-view-source-docs} RSD-C17)
     */
    record LoadedRules(List<Rule> rules, net.cumba.corej.core.RuleIdMap idMap,
            Map<String, String> ruleHashes)
    {

        LoadedRules
        {
            ruleHashes = Map.copyOf(ruleHashes);
        }


        /** Loaded rules without content hashes. */
        LoadedRules(List<Rule> rules, net.cumba.corej.core.RuleIdMap idMap)
        {
            this(rules, idMap, Map.of());
        }
    }

    /**
     * Resolves which packages the run executes and reads their declarations. Runs BEFORE metadata
     * provider construction, because R7 folds the declared standards into the effective
     * {@code --metadata-products} list the provider is built from.
     *
     * @param params
     *            the run parameters
     * @return the selection and its declarations
     * @throws IOException
     *             if a package cannot be read
     */
    static RuleSelection selectRulePackages(StudyValidationParams params) throws IOException
    {
        Path rulesDir = Path.of(resolveRulesDir(params.rulesDir()));

        // ⚑ A `rules-templates.json` in the rules directory used to be loaded unconditionally
        // here, ahead of everything the caller selected. That branch went with the engine's
        // built-in templates (Fix #366): a rule that belongs to no package must not run.

        // The run's selected package files, in load order and de-duplicated by real path. The
        // explicit selection (-rp ∪ --rules-file) wins outright; only when the caller named
        // neither do we fall back to the conventional (family, standard, version) packages.
        //
        // ⛔ R3 / ruling Q2: the two explicit arms UNION (a named package plus a sponsor's own
        // file runs both). Before Plan 2 a single --rules-file suppressed the conventional
        // packages entirely; that gate is gone, replaced by "explicit beats conventional".
        net.cumba.corej.core.RulePackageManifest manifest = net.cumba.corej.core.RulePackageManifest
                .load(rulesDir);
        validateManifestAgainstDisk(rulesDir, manifest);

        SequencedSet<Path> selected = new LinkedHashSet<>();
        for (Path p : resolvePackageShortNames(rulesDir, params.rulesPackages()))
        {
            selected.add(p);
        }
        for (String file : params.rulesFiles())
        {
            Path p = Path.of(file);
            // ⛔ The path whose existence is checked is the path that is loaded (RV-P16b M1): its
            // folder's REAL path and its own name (packageFileOf). A physical exists() followed by
            // a lexical normalize() loaded another file whenever a symbolic link preceded a "..":
            // <dir>/link/../x exists through the link's target, yet normalises to <dir>/x.
            Path pack = packageFileOf(p);
            if (pack == null || !Files.exists(pack))
            {
                // ⚑ Warn-and-continue is the PRE-EXISTING contract (pinned by
                // CdiscValidateTest.run_rulesFileMissing_logsWarning_continues). Plan 2 does not
                // overturn it: no ruling calls for it, and the run still cannot pass silently —
                // an unresolved file leaves the selection empty, which fails below.
                LOGGER.log(System.Logger.Level.WARNING, "Rules file not found: {0}", p);
                continue;
            }
            if (!selected.add(pack) && !params.rulesPackages().isEmpty())
            {
                LOGGER.log(System.Logger.Level.INFO,
                        "Rules file {0} is already selected by --rules-package; loaded once.", p);
            }
        }
        // ⛔ R3: a rule package MUST be selected.
        //
        // ⚠ Accuracy note: an empty selection did NOT previously pass silently — the rules-empty
        // guard further down validate() already threw "no rules selected for validation." What
        // this adds is a message that can be acted on (the directory searched + the short names
        // actually available), and it fires on the SELECTION rather than on the merged rule list,
        // so "named a package that resolved to nothing" is distinguishable from "the packages
        // were empty". The genuinely new failure is an UNKNOWN named package, which
        // pickConventionalRulesFiles-style skipping would have swallowed.
        if (selected.isEmpty())
        {
            throw new StudyValidationException(noRulePackageSelectedMessage(rulesDir));
        }

        List<net.cumba.corej.core.model.StandardRef> declared = new ArrayList<>();
        for (Path pack : selected)
        {
            declared.addAll(declaredStandards(pack, RulePackageLoader.load(pack), manifest));
        }
        return new RuleSelection(selected, List.copyOf(declared), manifest,
                selectsAManifestEntry(rulesDir, manifest, selected) ? manifest.corpus() : null);
    }


    /**
     * Whether a selected file is one of the manifest's entries, compared by real path: a package
     * named by short name resolves inside the rules directory, a {@code --rules-file} through its
     * folder's real path ({@link #packageFileOf}), and either may name a corpus package.
     */
    private static boolean selectsAManifestEntry(Path aRulesDir,
            net.cumba.corej.core.RulePackageManifest aManifest, SequencedSet<Path> aSelected)
    {
        Set<Path> entries = new HashSet<>();
        for (net.cumba.corej.core.RulePackageManifest.Entry entry : aManifest.packages())
        {
            Path real = realPathOrNull(aRulesDir.resolve(entry.file()));
            if (real != null)
            {
                entries.add(real);
            }
        }
        for (Path file : aSelected)
        {
            Path real = realPathOrNull(file);
            if (real != null && entries.contains(real))
            {
                return true;
            }
        }
        return false;
    }


    /**
     * Loads the selected packages: their rules, one per {@code Core.Id} ({@link OneRulePerId},
     * MD-22), and the run's rule-id map ({@link net.cumba.corej.core.RuleIdMap#forRun}: the
     * manifest's whole map, every package row checked against it).
     *
     * @param selection
     *            the selected packages
     * @return the rules and the map
     * @throws IOException
     *             if a package cannot be read, or the map is malformed, cyclic or inconsistent
     */
    static LoadedRules loadRules(RuleSelection selection) throws IOException
    {
        List<OneRulePerId.Loaded> all = new ArrayList<>();
        Map<String, Map<String, net.cumba.corej.core.model.RuleIdMapRow>> packageRows = new LinkedHashMap<>();
        // RSD-C17: each loaded rule's content hash, by identity (the collapse below keeps one
        // instance per id; its own package entry's hash is the one the report records)
        java.util.IdentityHashMap<Rule, String> hashOf = new java.util.IdentityHashMap<>();
        for (Path pack : selection.files())
        {
            // one read: the loader parses the bytes it is given, and the hash is taken over the
            // same bytes' entries, so the recorded hash is of exactly what was loaded
            byte[] bytes = Files.readAllBytes(pack);
            RulePackage pkg = RulePackageLoader.load(new java.io.ByteArrayInputStream(bytes));
            Map<String, String> entryHashes = net.cumba.corej.core.RuleContentHash.ofPackage(bytes);
            Map<String, Rule> pkgRules = rulesOf(pkg);
            pkgRules.forEach((key, rule) ->
            {
                all.add(new OneRulePerId.Loaded(pack, key, rule));
                String hash = entryHashes.get(key);
                if (hash != null)
                {
                    hashOf.put(rule, hash);
                }
            });
            if (pkg.getRuleIdMap() != null && !pkg.getRuleIdMap().isEmpty())
            {
                // keyed by the path: two selected files of one name are two packages (RV-P51T2a
                // NIT)
                packageRows.put(String.valueOf(pack), pkg.getRuleIdMap());
            }
            LOGGER.log(System.Logger.Level.INFO, "Loaded {0} rule(s) from {1}", pkgRules.size(),
                    pack);
        }
        net.cumba.corej.core.RuleIdMap idMap;
        try
        {
            idMap = net.cumba.corej.core.RuleIdMap.forRun(selection.manifest().ruleIdMap(),
                    packageRows);
        }
        catch (IOException e)
        {
            throw new StudyValidationException("The rule-id map of the selected rule packages"
                    + " cannot be used: " + e.getMessage(), e);
        }
        List<Rule> rules = OneRulePerId.collapse(all);
        attachFormerScopes(rules, idMap);
        // RSD-C17 / Q11 review M1-2: an id records a hash only when every entry the run loaded
        // for it has that one hash. The report has one rule_hash per id, so with two - a sponsor
        // file re-defining a corpus id (both variants run), per-package Scope variants run as
        // one rule over their union (OneRulePerId) - no single entry is the rule as run, and
        // naming one would let a reader call the other "the rule as run". Such an id records
        // none (a reader then says it cannot tell). Identical entries share their one hash.
        Map<String, String> hashOfId = new LinkedHashMap<>();
        Set<String> ambiguous = new HashSet<>();
        for (OneRulePerId.Loaded loaded : all)
        {
            String id = loaded.rule().effectiveId();
            if (id == null)
            {
                continue;
            }
            String hash = hashOf.get(loaded.rule());
            String known = hashOfId.putIfAbsent(id, hash == null ? "" : hash);
            if (hash == null || (known != null && !known.equals(hash)))
            {
                ambiguous.add(id);
            }
        }
        Map<String, String> ruleHashes = new LinkedHashMap<>();
        for (Rule rule : rules)
        {
            String id = rule.effectiveId();
            if (id != null && !ambiguous.contains(id))
            {
                ruleHashes.putIfAbsent(id, hashOfId.get(id));
            }
        }
        return new LoadedRules(rules, idMap, ruleHashes);
    }


    /**
     * Gives every loaded rule the ids the map merged into it, each with the removed rule's own
     * {@code Scope} ({@code Rule.getFormerScopes()}, P51 B2): the dataset resolver decides them per
     * dataset and the report names the datasets per former. An id the run loaded is never a former
     * (B1 decision D2: the map is for ids that are gone).
     */
    static void attachFormerScopes(List<Rule> aRules, net.cumba.corej.core.RuleIdMap aMap)
    {
        if (aMap.isEmpty())
        {
            return;
        }
        Set<String> loaded = new HashSet<>();
        for (Rule r : aRules)
        {
            loaded.add(r.effectiveId());
        }
        for (Rule r : aRules)
        {
            String id = r.effectiveId();
            if (id == null)
            {
                continue;
            }
            List<net.cumba.corej.core.model.FormerScope> formers = new ArrayList<>();
            for (String former : aMap.formersOf(id))
            {
                net.cumba.corej.core.model.RuleIdMapRow row = aMap.rowOf(former);
                if (row == null || row.getScope() == null || loaded.contains(former))
                {
                    continue;
                }
                Rule scopeOnly = new Rule();
                scopeOnly.setScope(row.getScope());
                // RV-P51T2b L3: the class of the whole chain, not of the direct row
                formers.add(new net.cumba.corej.core.model.FormerScope(former,
                        java.util.Objects.requireNonNullElse(aMap.chainClassOf(former),
                                net.cumba.corej.core.RuleIdMap.UNION),
                        scopeOnly));
            }
            if (!formers.isEmpty())
            {
                r.setFormerScopes(formers);
            }
        }
    }


    /**
     * The standard the merged evaluation views read {@code SUPP--} and {@code RELREC} under (T2
     * fold, H1): the run standard's name through
     * {@link net.cumba.datatable.merge.MergeStandard#ofStandardName} — {@code sendig…} is SEND,
     * {@code sdtm…} is SDTM; an ADaM run (whose merges join ADaM datasets) stays {@code UNKNOWN},
     * the POOLID inference. A {@code tig} run reads as its leg's family
     * ({@code PLAN-engine-tig-standard-runs} X-39, {@link TigLegs#familyOfLeg}): the SEND leg is
     * SEND, the SDTM leg SDTM, the CDASH and ADaM legs {@code UNKNOWN}. The run's version reaches
     * it too ({@link net.cumba.datatable.merge.MergeStandard#ofStandard}): a SENDIG 3.0 run is
     * {@code SEND_3_0}, whose RELREC relationships relate subject rows only within one USUBJID
     * (EG-CG-W5R-1); a TIG run's version names the TIG, not its leg's IG, so it is not passed.
     *
     * @param aRunStandard
     *            the derived run standard
     * @param aTigLeg
     *            the run's TIG leg, or {@code null}
     * @return the merge standard, never null
     */
    public static net.cumba.datatable.merge.MergeStandard mergeStandardOf(RunStandard aRunStandard,
            @Nullable String aTigLeg)
    {
        return TigLegs.mergeStandardOf(aRunStandard.standard(), aRunStandard.version(), aTigLeg);
    }


    /**
     * The run's standard, derived from the selected packages' declared primaries (R5/R7/R8).
     *
     * <p>
     * A package that declares no {@code primary} — an unmanifested package, or a sponsor's own
     * {@code --rules-file} — falls back to the first {@code --metadata-products} entry. With
     * neither, the run has nothing to resolve metadata against and <b>fails loud</b>, which is R6's
     * "a package whose standards cannot be determined requires an explicit {@code -mp}".
     * </p>
     *
     * <p>
     * An {@code sdtmig} run's effective products must name ONE SDTM product line
     * ({@link RunStandard#requireOneSdtmProductLine}, G-615 fix shape 2): the provider binds the
     * first of them, so a companion IG beside a full SDTMIG is refused on either path.
     * </p>
     *
     * @param declared
     *            the selected packages' declared standards
     * @param effectiveProducts
     *            the effective product list
     * @return the derived run standard, never null
     */
    static RunStandard runStandardOf(List<net.cumba.corej.core.model.StandardRef> declared,
            List<String> effectiveProducts)
    {
        return runStandardOf(declared, effectiveProducts, List.of());
    }


    /**
     * {@link #runStandardOf(List, List)} with the run's own {@code --metadata-products} / Metadata
     * Products entries, so a refused clash can say which product the user typed (CL-MD L-1).
     *
     * @param declared
     *            the selected packages' declared standards
     * @param effectiveProducts
     *            the effective product list
     * @param userProducts
     *            the run's own Metadata Products entries
     * @return the derived run standard, never null
     */
    static RunStandard runStandardOf(List<net.cumba.corej.core.model.StandardRef> declared,
            List<String> effectiveProducts, List<String> userProducts)
    {
        RunStandard derived = RunStandard.from(declared);
        if (derived == null && !effectiveProducts.isEmpty())
        {
            derived = RunStandard.of(effectiveProducts.get(0));
        }
        if (derived != null)
        {
            // G-615 fix shape 2, the metadata-product arm (review RV-MD M2), and owner SEND (a):
            // an SDTM or SEND run binds the FIRST SDTM-family product of the effective list, so a
            // companion guide reached through --metadata-products (or a package declaring nothing)
            // is refused like a package one
            if ("sdtmig".equals(derived.group()) || "sendig".equals(derived.group()))
            {
                RunStandard.requireOneSdtmProductLine(effectiveProducts, userProducts);
            }
            return derived;
        }
        throw new StudyValidationException(
                "The selected rule package(s) declare no CDISC Library standard, and no "
                        + "--metadata-products was given, so there is nothing to resolve metadata "
                        + "against. Name a product with -mp / --metadata-products, or select a "
                        + "package that declares its standards.");
    }


    /**
     * <b>R7</b> — the effective metadata-product list: the run's own {@code --metadata-products}
     * entries first, then the selected packages' declared standards <b>appended LAST</b>, so a
     * declaration never outranks something the user typed.
     *
     * <p>
     * Declared ids resolve through {@code ProductKeyResolver} exactly as user tokens do, so a
     * package declaring a product the store does not hold fails loud naming the candidates, rather
     * than resolving to a plausible wrong product (owner ruling Q1). {@code sendig/dart-1-2} is not
     * served by the CDISC Library; this build seeds it from a seed supplement
     * ({@code StoreSupplements}), so it fails only on a store seeded before — and then the message
     * says to re-seed, never to name another product (PLAN-seed-sendig-dart-1-2 D8). The message
     * names no particular supplement: which tokens a supplement supplies is read from
     * {@code StoreSupplements.shippedKeys()}, and more than one supplement may ship.
     * </p>
     *
     * @param params
     *            the run parameters
     * @param declared
     *            the selected packages' declared standards
     * @return the effective product keys, in precedence order, duplicates removed
     */
    static List<String> effectiveMetadataProducts(StudyValidationParams params,
            List<net.cumba.corej.core.model.StandardRef> declared)
    {
        SequencedSet<String> out = new LinkedHashSet<>(params.metadataProducts());
        if (declared.isEmpty())
        {
            return List.copyOf(out);
        }
        List<String> ids = declared.stream().map(net.cumba.corej.core.model.StandardRef::id)
                .filter(id -> !id.isEmpty()).distinct().toList();
        try
        {
            // Review round 2 (M-MP): resolved against the store the RUN reads — the run's own
            // store parameter outranks the ambient configuration here as everywhere else.
            out.addAll(net.cumba.corej.core.metadata.ConfiguredProductCatalogue
                    .resolveAllConfigured(ids, params.metadataStore()));
        }
        catch (IllegalArgumentException e)
        {
            // ⛔ Review finding R-8 — these ids come from the PACKAGE's declaration, not from the
            // user's -mp, but ProductKeyResolver's message is hard-coded "Cannot resolve
            // --metadata-products: …". Selecting a package whose declared primary the store
            // cannot resolve told the user their --metadata-products was wrong when they had not
            // passed it — and as an IllegalArgumentException no CLI catch handled it, so it
            // surfaced as a raw stack trace and exit 1 instead of the clean "Error: …" / exit 2
            // every other operational failure gives. Q1's fail-loud ruling is preserved: this
            // still fails, and still names the offending token; it just blames the right thing.
            // D8 (PLAN-seed-sendig-dart-1-2): a token this build's seed supplements supply (e.g.
            // the two sendig/dart-1-2 packages) fails only on a store seeded before the supplement
            // —
            // steering that user to -mp would recommend the wrong IG, so the remedy is a re-seed.
            List<String> supplied = unresolvedSupplementTokens(ids, params.metadataStore());
            if (!supplied.isEmpty())
            {
                throw new StudyValidationException("The selected rule package(s) declare "
                        + String.join(", ", supplied) + ", which the metadata store in use does"
                        + " not hold. It is not served by the CDISC Library; the store was seeded"
                        + " before this build added it: re-seed the metadata store (this build"
                        + " seeds it from its seed supplements; a REST deployment re-seeds an"
                        + " existing store only with corej.cache-seed.refresh=true).", e);
            }
            throw new StudyValidationException("The selected rule package(s) declare a CDISC "
                    + "Library standard that cannot be resolved. " + e.getMessage()
                    + " Select a different rule package, or name a resolvable product with "
                    + "-mp / --metadata-products.", e);
        }
        return List.copyOf(out);
    }


    /**
     * D8: the declared tokens that fail to resolve against the run's store although this build's
     * seed supplements supply them — a full key or a {@code /}-bounded suffix of one.
     */
    private static List<String> unresolvedSupplementTokens(List<String> aIds,
            @Nullable String aStore)
    {
        Set<String> shipped = net.cumba.cdisc.metadata.store.seed.StoreSupplements.shippedKeys();
        List<String> out = new ArrayList<>();
        for (String id : aIds)
        {
            boolean supplied = shipped.stream()
                    .anyMatch(key -> key.equals(id) || key.endsWith("/" + id));
            if (!supplied)
            {
                continue;
            }
            try
            {
                net.cumba.corej.core.metadata.ConfiguredProductCatalogue
                        .resolveAllConfigured(List.of(id), aStore);
            }
            catch (IllegalArgumentException _)
            {
                out.add(id);
            }
        }
        return out;
    }


    /**
     * The library standards a selected package declares (R6), resolved <b>file first, then the
     * {@code packages.json} cache</b>. Empty when neither declares any — under R6 such a package
     * needs an explicit {@code --metadata-products}.
     *
     * <p>
     * ⚑ The manifest copy is a cache for fast lookup, not an authority: when a package file
     * declares its own standards they win outright, so re-generating the corpus cannot silently
     * contradict a package.
     * </p>
     *
     * @param packageFile
     *            the resolved package path (its file name keys the manifest)
     * @param pkg
     *            the loaded package
     * @param manifest
     *            the rules directory's manifest (possibly empty)
     * @return the declared standards, never null
     */
    static List<net.cumba.corej.core.model.StandardRef> declaredStandards(Path packageFile,
            RulePackage pkg, net.cumba.corej.core.RulePackageManifest manifest)
    {
        List<net.cumba.corej.core.model.StandardRef> fromFile = pkg.getStandards();
        if (fromFile != null && !fromFile.isEmpty())
        {
            return List.copyOf(fromFile);
        }
        Path name = packageFile.getFileName();
        String fileName = name == null ? "" : name.toString();
        return manifest.packages().stream().filter(e -> fileName.equals(e.file())).findFirst()
                .map(net.cumba.corej.core.RulePackageManifest.Entry::standards).orElse(List.of());
    }


    /**
     * Phase 2 / R12 — reconciles {@code packages.json} against the rules directory.
     *
     * <p>
     * <b>The two cases are deliberately asymmetric.</b> A package on disk that the manifest does
     * not list still RUNS and is only logged (R12: <i>the filesystem decides what can run; the
     * manifest is metadata about it</i>) — manifest staleness is real here, the corpus regen is a
     * multi-step pipeline and a stale artefact is a known hazard in this repo. The mirror case is
     * an ERROR: a manifest entry naming a file that is absent is not staleness but a broken corpus,
     * and the conventional arm would otherwise resolve it to nothing and skip.
     * </p>
     *
     * @param rulesDir
     *            the rules directory
     * @param manifest
     *            its manifest (empty when absent)
     */
    static void validateManifestAgainstDisk(Path rulesDir,
            net.cumba.corej.core.RulePackageManifest manifest)
    {
        // ⛔ An entry names a package file OF THIS DIRECTORY, by its plain name: an absolute path
        // or a walk would make the absence check below an existence probe of any path, its error
        // listing which of them are absent (RV-P16b M2). Refused before anything is looked up;
        // RulePackageManifest.load refuses such a manifest already, this guards any other caller.
        List<String> notPlain = manifest.packages().stream()
                .map(net.cumba.corej.core.RulePackageManifest.Entry::file)
                .filter(f -> f != null
                        && !net.cumba.corej.core.RulePackageManifest.isPlainPackageFileName(f))
                .sorted().toList();
        if (!notPlain.isEmpty())
        {
            throw new StudyValidationException("packages.json in " + rulesDir.toAbsolutePath()
                    + " names " + notPlain.size() + " entry(ies) that are no plain package file"
                    + " name (rules-<short>.json, no directory, no '..'): "
                    + String.join(", ", notPlain) + ". The manifest names files of its own rules"
                    + " directory only.");
        }
        List<String> missing = manifest.packages().stream()
                .map(net.cumba.corej.core.RulePackageManifest.Entry::file)
                .filter(f -> f != null && !Files.isRegularFile(rulesDir.resolve(f))).sorted()
                .toList();
        if (!missing.isEmpty())
        {
            throw new StudyValidationException("packages.json names " + missing.size()
                    + " package file(s) that are absent " + "from " + rulesDir.toAbsolutePath()
                    + ": " + String.join(", ", missing)
                    + ". The rules corpus and its manifest disagree.");
        }
        Set<String> manifested = manifest.packages().stream()
                .map(net.cumba.corej.core.RulePackageManifest.Entry::file)
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        if (manifested.isEmpty())
        {
            // No manifest at all is a supported shape (a custom rules dir of loose packages);
            // reporting every file as unmanifested would be noise, not a signal.
            return;
        }
        List<String> unmanifested = availableShortNames(rulesDir).stream()
                .map(sn -> RULE_PACKAGE_PREFIX + sn + RULE_PACKAGE_SUFFIX)
                .filter(f -> !manifested.contains(f)).toList();
        if (!unmanifested.isEmpty())
        {
            LOGGER.log(System.Logger.Level.WARNING,
                    "{0} rule package(s) in {1} are absent from packages.json and will still run "
                            + "(the filesystem decides what can run): {2}",
                    unmanifested.size(), rulesDir.toAbsolutePath(),
                    String.join(", ", unmanifested));
        }
    }


    /**
     * Resolves rule-package short names ({@code -rp}) onto files in {@code rulesDir}: a short name
     * {@code cdisc-adamig-1-3} names {@code rules-cdisc-adamig-1-3.json} (R1 — the {@code rules-}
     * prefix and {@code .json} suffix are invariant).
     *
     * <p>
     * ⛔ <b>R12 — the filesystem decides what can run</b>, not {@code packages.json}: a package
     * present on disk but absent from the manifest still resolves here. An unknown short name is an
     * error naming the directory searched and the names that <em>are</em> available; it is never
     * skipped.
     * </p>
     *
     * <p>
     * ⛔ A short name is a plain name ({@link #isPlainPackageShortName}): it becomes a file name in
     * {@code rulesDir}, so a separator, a drive colon, a {@code ..} or a control character would
     * make it a path out of the directory - {@code x/../../elsewhere/secret} loaded
     * {@code elsewhere/secret.json} wherever a folder {@code rules-x} existed (RV-P16b, the open
     * question; the data browser's runner refuses the same names before the engine). A package is
     * selected by the path its existence was checked on ({@link #packageFileOf}, RV-P16b M1).
     * </p>
     */
    private static List<Path> resolvePackageShortNames(Path rulesDir, List<String> shortNames)
    {
        List<Path> out = new ArrayList<>();
        for (String name : shortNames)
        {
            String trimmed = name == null ? "" : name.trim();
            if (trimmed.isEmpty())
            {
                continue;
            }
            if (!isPlainPackageShortName(trimmed))
            {
                throw new StudyValidationException("Rule package '" + trimmed + "' is no package"
                        + " name: a short name such as cdisc-sdtmig-3-4 names its file in the"
                        + " rules directory, so it holds no '/', '\\', ':', '..' or control"
                        + " character.");
            }
            Path candidate = rulesDir.resolve(RULE_PACKAGE_PREFIX + trimmed + RULE_PACKAGE_SUFFIX);
            Path pack = packageFileOf(candidate);
            if (pack == null || !Files.isRegularFile(pack))
            {
                throw new StudyValidationException("Unknown rule package '" + trimmed + "' — no "
                        + candidate.getFileName() + " in " + rulesDir.toAbsolutePath()
                        + ". Available: " + String.join(", ", availableShortNames(rulesDir)));
            }
            out.add(pack);
        }
        return out;
    }


    /**
     * The path a package file is checked AND loaded by (RV-P16b M1): its folder's real path joined
     * with its own name - physically the file the given path names, never a lexical normal form of
     * it. The name stays the one given, so a package that is a link keeps the file name its
     * manifest entry knows it by ({@link #declaredStandards}); both arms of the selection use this
     * one form, so a package named by both is loaded once.
     *
     * @param aFile
     *            the package path as named.
     * @return the path to check and load; {@code null} when its folder does not exist or cannot be
     *         resolved.
     */
    static @Nullable Path packageFileOf(Path aFile)
    {
        Path absolute = aFile.toAbsolutePath();
        Path name = absolute.getFileName();
        Path folder = absolute.getParent();
        try
        {
            if (name == null || folder == null)
            {
                return absolute.toRealPath();
            }
            return folder.toRealPath().resolve(name.toString());
        }
        catch (IOException ex)
        {
            // the folder is not there (or cannot be read): nothing to check or load
            return null;
        }
    }


    /**
     * Whether a rule-package short name is a plain name - no {@code /}, {@code \}, {@code :},
     * {@code ..} or control character - so {@code rules-<name>.json} is a file of the rules
     * directory and never a path out of it (RV-P16b).
     *
     * @param aName
     *            the trimmed short name.
     * @return {@code true} for a plain name.
     */
    static boolean isPlainPackageShortName(String aName)
    {
        if (aName.isEmpty() || aName.contains(".."))
        {
            return false;
        }
        for (int i = 0; i < aName.length(); i++)
        {
            char c = aName.charAt(i);
            if (c == '/' || c == '\\' || c == ':' || c < 0x20 || c == 0x7f)
            {
                return false;
            }
        }
        return true;
    }


    /**
     * The rule-package short names available in {@code rulesDir}, sorted — every
     * {@code rules-<short>.json} on disk (R12), with the invariant prefix and suffix stripped.
     * Empty when the directory is absent or unreadable.
     */
    static List<String> availableShortNames(Path rulesDir)
    {
        if (!Files.isDirectory(rulesDir))
        {
            return List.of();
        }
        try (java.util.stream.Stream<Path> entries = Files.list(rulesDir))
        {
            return entries.map(Path::getFileName).filter(java.util.Objects::nonNull)
                    .map(Path::toString)
                    .filter(n -> n.startsWith(RULE_PACKAGE_PREFIX)
                            && n.endsWith(RULE_PACKAGE_SUFFIX))
                    .map(n -> n.substring(RULE_PACKAGE_PREFIX.length(),
                            n.length() - RULE_PACKAGE_SUFFIX.length()))
                    .filter(n -> !n.isEmpty()).sorted().toList();
        }
        catch (IOException _)
        {
            return List.of();
        }
    }


    /** The R3 failure message: what was searched, and what could have been named instead. */
    private static String noRulePackageSelectedMessage(Path rulesDir)
    {
        List<String> available = availableShortNames(rulesDir);
        StringBuilder sb = new StringBuilder("No rule package selected. Name one with "
                + "-rp / --rules-package (or supply --rules-file). Rules directory searched: ")
                        .append(rulesDir.toAbsolutePath()).append('.');
        if (available.isEmpty())
        {
            sb.append(" That directory contains no ").append(RULE_PACKAGE_PREFIX).append("*")
                    .append(RULE_PACKAGE_SUFFIX).append(" packages.");
        }
        else
        {
            sb.append(" Available packages: ").append(String.join(", ", available)).append('.');
        }
        return sb.toString();
    }


    /**
     * The selected rules the run's use case reaches ({@link ScopeMatcher#rulesInUseCase}, the one
     * definition), logging one INFO line naming how many selected rules the use case excludes, or
     * one WARNING when no selected rule declares a {@code Use_Case} at all — the shipped-corpus
     * case, where the value filters nothing and only reaches the report header, which the user
     * should be told.
     *
     * @param rules
     *            the selection, after the include/exclude filter
     * @param useCase
     *            the run's normalised use case, or {@code null}
     * @return the rules the run can execute; {@code rules} itself when nothing is excluded
     */
    static List<Rule> rulesInUseCase(List<Rule> rules, @Nullable String useCase)
    {
        if (useCase == null)
        {
            return rules;
        }
        List<Rule> in = ScopeMatcher.rulesInUseCase(rules, useCase);
        boolean anyDeclares = false;
        for (Rule r : rules)
        {
            net.cumba.corej.core.model.Scope scope = r.getScope();
            if (scope != null && !ScopeMatcher.useCaseCodes(scope.getUseCase()).isEmpty())
            {
                anyDeclares = true;
                break;
            }
        }
        if (anyDeclares)
        {
            LOGGER.log(System.Logger.Level.INFO,
                    "Use case {0}: {1} of {2} selected rule(s) declare another use case and will"
                            + " be reported SKIPPED",
                    useCase, rules.size() - in.size(), rules.size());
        }
        else
        {
            LOGGER.log(System.Logger.Level.WARNING,
                    "Use case {0} was given, but no selected rule declares Scope.Use_Case, so it"
                            + " excludes nothing; it is only echoed as TIG_Use_Case",
                    useCase);
        }
        return in;
    }


    /**
     * The abort of a run whose rule selection is empty:
     * {@code "no rules selected for validation."}, followed by the run's MD-8 selection warnings
     * exactly as logged, separated by {@code "; "} (CL-MD8UI M1, owner 2026-11-24 MD8-UI: an
     * include list naming only ids the run does not load aborts here, and the user who reads this
     * message reads why).
     *
     * @param aSelectionWarnings
     *            the MD-8 lines {@link #filterRules} collected, include list first; empty for none.
     * @return the message.
     */
    static String noRulesSelectedMessage(List<String> aSelectionWarnings)
    {
        String lead = "no rules selected for validation.";
        return aSelectionWarnings.isEmpty() ? lead
                : lead + " " + String.join("; ", aSelectionWarnings);
    }


    /**
     * Applies the run's {@code includeRules} / {@code excludeRules} by {@code Core.Id}, every named
     * id going through the run's rule-id map first
     * ({@code PLAN-bugfix-corej-rule-per-domain-copies} 5.5; one place for the CLI, REST, the data
     * browser and the remote backend):
     * <ul>
     * <li>an id the run loaded is taken as named;</li>
     * <li>an id the map takes to a survivor the run loaded (a rule merged into another, R4) stands
     * for that survivor — in EVERY dataset the survivor covers (MD-7) — announced at INFO, never
     * failed (MD-6);</li>
     * <li>a survivor the selection reaches, named or mapped, has its widened reach announced at
     * INFO: the ids merged into it and what each covered (MD-19);</li>
     * <li>every other id — one the run did not load and the map does not take to a rule the run
     * loaded: unknown, of another package of the corpus, merged into a rule of another package —
     * selects nothing and is WARNED: ONE warning per list, naming all such ids in sorted order
     * (MD-8, owner 2026-11-24: <i>"an id that is given but not in any of the selected packages,
     * always raises a warning"</i>). What the run loaded is its selected packages plus its own rule
     * files; the rest of the corpus is never read for it.</li>
     * </ul>
     * <p>
     * Each such warning is also added to {@code aWarnings}, text for text, so the run's result
     * carries it ({@link StudyValidationResult#selectionWarnings()}; owner 2026-11-24 MD8-UI: the
     * data browser shows it in the run's notes) - or, when nothing is selected, the run's abort
     * ({@link #noRulesSelectedMessage}).
     * </p>
     *
     * @param loaded
     *            the run's loaded rules and rule-id map.
     * @param params
     *            the run's parameters.
     * @param aWarnings
     *            receives the MD-8 warning lines, include list first.
     * @return the selected rules.
     */
    static List<Rule> filterRules(LoadedRules loaded, StudyValidationParams params,
            List<String> aWarnings)
    {
        List<Rule> rules = loaded.rules();
        boolean filtered = switch (params.ruleSelectionMode())
        {
        case ALL -> false;
        case FILTERED -> true;
        };
        if (!filtered)
        {
            return rules;
        }
        if (params.includeRules().isEmpty() && params.excludeRules().isEmpty())
        {
            return rules;
        }
        Set<String> loadedIds = new HashSet<>();
        for (Rule r : rules)
        {
            String id = coreIdOf(r);
            if (id != null)
            {
                loadedIds.add(id);
            }
        }
        RuleIdSelection selection = new RuleIdSelection(loaded, loadedIds, aWarnings);
        Set<String> include = selection.resolve(params.includeRules(), "selecting", "include");
        Set<String> exclude = selection.resolve(params.excludeRules(), "excluding", "exclude");
        selection.announceSurvivors();
        List<Rule> out = new ArrayList<>(rules.size());
        for (Rule r : rules)
        {
            String coreId = coreIdOf(r);
            if (!params.includeRules().isEmpty() && !include.contains(coreId))
            {
                continue;
            }
            if (exclude.contains(coreId))
            {
                continue;
            }
            out.add(r);
        }
        return out;
    }

    /**
     * The id resolution of one run's selection lists ({@link #filterRules}).
     */
    private static final class RuleIdSelection
    {

        /**
         * MD-8's warning, a {@link java.text.MessageFormat} pattern over five texts: the count with
         * its noun, the list, the two verbs agreeing with the count, the ids.
         */
        private static final String NOT_SELECTED_WARNING = "{0} in the run''s rule {1} list {2}"
                + " not in the selected packages and {3} nothing: {4}";

        private final LoadedRules loaded;

        private final Set<String> loadedIds;

        /** The survivors the selection reached, in encounter order. */
        private final SequencedSet<String> survivors = new LinkedHashSet<>();

        /** Receives each MD-8 warning, as logged. */
        private final List<String> warnings;

        RuleIdSelection(LoadedRules aLoaded, Set<String> aLoadedIds, List<String> aWarnings)
        {
            loaded = aLoaded;
            loadedIds = aLoadedIds;
            warnings = aWarnings;
        }


        Set<String> resolve(List<String> aNamed, String aVerb, String aList)
        {
            Set<String> out = new LinkedHashSet<>();
            Set<String> notSelected = new java.util.TreeSet<>();
            net.cumba.corej.core.RuleIdMap map = loaded.idMap();
            for (String id : aNamed)
            {
                if (loadedIds.contains(id))
                {
                    out.add(id);
                    if (!map.formersOf(id).isEmpty())
                    {
                        survivors.add(id);
                    }
                    continue;
                }
                String survivor = map.survivorOf(id);
                if (survivor != null && loadedIds.contains(survivor))
                {
                    LOGGER.log(System.Logger.Level.INFO,
                            "Rule {0} was merged into {1}; {2} {1}, in every dataset it covers", id,
                            survivor, aVerb);
                    out.add(survivor);
                    survivors.add(survivor);
                    continue;
                }
                // MD-8: in none of the selected packages (nor merged into a rule of them) — a
                // merged id whose survivor this run does not load included
                notSelected.add(id);
            }
            if (!notSelected.isEmpty())
            {
                boolean one = notSelected.size() == 1;
                Object[] args =
                {
                        notSelected.size() + (one ? " rule id" : " rule ids"), aList,
                        one ? "is" : "are", one ? "selects" : "select",
                        String.join(", ", notSelected)
                };
                LOGGER.log(System.Logger.Level.WARNING, NOT_SELECTED_WARNING, args);
                warnings.add(java.text.MessageFormat.format(NOT_SELECTED_WARNING, args));
            }
            return out;
        }


        void announceSurvivors()
        {
            net.cumba.corej.core.RuleIdMap map = loaded.idMap();
            for (String survivor : survivors)
            {
                List<String> formers = map.formersOf(survivor);
                List<String> parts = new ArrayList<>(formers.size());
                for (String former : formers)
                {
                    net.cumba.corej.core.model.RuleIdMapRow row = map.rowOf(former);
                    parts.add(former + " ("
                            + (row == null ? "?" : net.cumba.corej.core.RuleIdMap.scopeText(row))
                            + ")");
                }
                LOGGER.log(System.Logger.Level.INFO,
                        "Rule {0} also covers what the rule(s) merged into it covered: {1}",
                        survivor, String.join(", ", parts));
            }
        }
    }

    private static @Nullable String coreIdOf(Rule rule)
    {
        return rule.effectiveId();
    }

    // ------------------------------------------------------------------
    // Reporting helpers
    // ------------------------------------------------------------------


    private static int countFindings(ValidationReport report)
    {
        int total = 0;
        for (var m : report.getMembers())
        {
            for (var f : m.getFindings())
            {
                total += Math.max(1, f.getRowCount());
            }
        }
        return total;
    }


    /**
     * The local file a member URI names, for the Dataset_Details row and the designated-file
     * exclusion: {@code null} when the URI is not {@code file:} or names no local path. A
     * {@code #fragment} (a member of a single-file library: {@code file:/study/sdtm.xlsx#DM}) is
     * dropped, so the file is the container, and a UNC host keeps its route
     * ({@link URIHelper#asFile(URI)}); {@code Path.of(URI)} refuses both.
     */
    private static @Nullable Path localFileOf(@Nullable URI uri)
    {
        try
        {
            File file = URIHelper.asFile(uri);
            return file != null ? file.toPath() : null;
        }
        catch (IllegalArgumentException e)
        {
            // a host off Windows, a path the file system refuses (InvalidPathException is one)
            return null;
        }
    }


    /**
     * The member's file name: the last non-empty segment of the URI's path (a directory member's
     * path ends in {@code /}, CJ-2 C140), or {@code null} when the path names none — no path, an
     * empty one, or only slashes ({@code file:///}). {@code null} is "no file name", as for a
     * member without a URI: Dataset_Details reports none; the root's {@code "/"} is no file name
     * (PF-cumba-corej round 2: it was reported as one).
     */
    private static @Nullable String fileNameOf(@Nullable URI uri)
    {
        if (uri == null)
        {
            return null;
        }
        String path = uri.getPath();
        if (path == null || path.isEmpty())
        {
            return null;
        }
        // the last non-empty segment: a directory member's path ends in '/' (CJ-2 C140: the whole
        // path was reported)
        int end = path.length();
        while (end > 1 && path.charAt(end - 1) == '/')
        {
            end--;
        }
        String trimmed = path.substring(0, end);
        if ("/".equals(trimmed))
        {
            return null;
        }
        int slash = trimmed.lastIndexOf('/');
        return slash >= 0 && slash < trimmed.length() - 1 ? trimmed.substring(slash + 1) : trimmed;
    }

    // ------------------------------------------------------------------
    // Standard kind
    // ------------------------------------------------------------------

    enum StandardKind
    {

        SDTM,
        ADAM,

        /**
         * A CDASHIG run ({@code cdashig}; {@code PLAN-corej-engine-cdash-metadata} E-1), or a
         * {@code tig} run on its CDASH leg ({@link #of}).
         */
        CDASH,
        UNKNOWN;

        /**
         * The run's kind ({@code PLAN-engine-tig-standard-runs} X-10, TX-Q2 (a)): for a run whose
         * standard is {@code tig}, the kind of its leg ({@link TigLegs#familyOfLeg}: {@code sdtm}
         * and {@code send} ⇒ {@link #SDTM}, {@code cdash} ⇒ {@link #CDASH}, {@code adam} ⇒
         * {@link #ADAM}; no or another leg ⇒ {@link #UNKNOWN}, fail closed); otherwise
         * {@link #fromName} of the standard, unchanged. There is no {@code TIG} kind.
         *
         * @param aRunStandard
         *            the derived run standard
         * @param aTigLeg
         *            the run's TIG leg ({@link StudyValidationService#requireDisambiguatedTigLeg}),
         *            or {@code null}
         * @return the kind, never null
         */
        static StandardKind of(RunStandard aRunStandard, @Nullable String aTigLeg)
        {
            return TigLegs.isTig(aRunStandard.standard()) ? fromName(TigLegs.familyOfLeg(aTigLeg))
                    : fromName(aRunStandard.standard());
        }


        static StandardKind fromName(@Nullable String name)
        {
            if (name == null)
            {
                return UNKNOWN;
            }
            String n = name.toLowerCase(Locale.ROOT);
            if (n.startsWith("sdtm") || n.equals("send") || n.equals("sendig"))
            {
                return SDTM;
            }
            if (n.startsWith("adam"))
            {
                return ADAM;
            }
            if (n.startsWith("cdash"))
            {
                return CDASH;
            }
            return UNKNOWN;
        }
    }

    // ------------------------------------------------------------------
    // Internal types
    // ------------------------------------------------------------------


    /**
     * Snapshot of metadata that can only be read off a loaded {@link IDataTable}. Captured once,
     * the first time the table is loaded, and retained strongly so the report writer can read it
     * after the table itself has been GC'd (the table is held only via {@link SoftReference} once
     * the validator's per-dataset run returns).
     */
    private record DatasetMetadataSnapshot(@Nullable String label, long rowCount, int columnCount)
    {
    }


    /**
     * A library member registered with the validator as a target. The {@link IDataTable} is held
     * via a soft-cached supplier that loads on first {@link #tableSupplier()}{@code .get()} and
     * captures a {@link DatasetMetadataSnapshot} as a side effect of that first load. The snapshot
     * survives subsequent GC of the underlying table, so the report writer can render the dataset's
     * label / row count / column count without forcing a reload.
     */
    private static final class DatasetEntry
    {

        private final String domain;

        private final @Nullable String fileName;

        private final @Nullable String parentPath;

        private final long fileSize;

        private final @Nullable String modificationDate;

        private final Supplier<IDataTable> tableSupplier;

        private volatile @Nullable DatasetMetadataSnapshot snapshot;

        DatasetEntry(String aDomain, @Nullable String aFileName, @Nullable String aParentPath,
                long aFileSize, @Nullable String aModificationDate, Supplier<IDataTable> aRawLoad)
        {
            domain = aDomain;
            fileName = aFileName;
            parentPath = aParentPath;
            fileSize = aFileSize;
            modificationDate = aModificationDate;
            tableSupplier = softMemoised(() ->
            {
                IDataTable t = aRawLoad.get();
                captureSnapshot(t);
                return t;
            });
        }


        String domain()
        {
            return domain;
        }


        @Nullable
        String fileName()
        {
            return fileName;
        }


        @Nullable
        String parentPath()
        {
            return parentPath;
        }


        long fileSize()
        {
            return fileSize;
        }


        @Nullable
        String modificationDate()
        {
            return modificationDate;
        }


        /** Soft-cached supplier handed to {@link LibraryValidator.Builder#targetDataset}. */
        Supplier<IDataTable> tableSupplier()
        {
            return tableSupplier;
        }


        /**
         * Returns the snapshot if one has been captured, or forces a load to capture it. The report
         * writer calls this after validation, by which time validation has already loaded the table
         * at least once — so this is normally a cheap field read.
         */
        // tableSupplier.get() is called for its side effect: it loads the table and triggers
        // captureSnapshot via the dataset-level listener. The returned IDataTable is discarded.
        @SuppressWarnings("ReturnValueIgnored")
        DatasetMetadataSnapshot metadata()
        {
            DatasetMetadataSnapshot s = snapshot;
            if (s != null)
            {
                return s;
            }
            // Loading the table fires the dataset-level listener, which captures the snapshot.
            tableSupplier.get();
            return java.util.Objects.requireNonNull(snapshot, "snapshot capture failed");
        }


        private void captureSnapshot(IDataTable table)
        {
            if (snapshot == null)
            {
                synchronized (this)
                {
                    if (snapshot == null)
                    {
                        snapshot = new DatasetMetadataSnapshot(table.getMetaData().getLabel(),
                                table.getRowCount(), table.getColumnCount());
                    }
                }
            }
        }
    }


    /** A library member that is loaded only on demand and never iterated as a target. */
    private record ReferenceDataset(String domain, Supplier<IDataTable> supplier)
    {
    }


    /**
     * {@code PLAN-corej-engine-cdash-metadata} P5 (E-7, CE-Q3 (a), CE-D14 (ii)): the run's dataset
     * → domain alias map ({@link StudyValidationParams#datasetDomainAliases()}), keyed the way the
     * dataset filter matches members ({@link #stripExtUpper}). A member it names loads as a
     * {@link DeclaredDomainTable}, so the data set carries its declared domain to every domain
     * reader; an alias naming no member is a warning, as an unmatched {@code --dataset} is.
     *
     * <p>
     * {@code PLAN-bugfix-define-declared-domain-reads} (P70, DDR-D2–D7): the same slot carries the
     * run's Define-XML declaration of a member without a usable {@code DOMAIN} cell. The Define is
     * parsed after the suppliers are built, so it is bound late ({@link #bindDefine}, once, right
     * after the parse); a loaded table then declares the Define's domain exactly where the two
     * domain reads differ ({@link #declaredByDefine}), so every one-argument read
     * ({@code CdiscDomainResolver.cdiscDomainOf(table)}) answers what the run places it under. A
     * supplier invoked before the binding throws — a loud tripwire, never a silently undeclared
     * table.
     * </p>
     *
     * Confined to one run's loading (single-threaded); the suppliers it hands out only read. The
     * binding happens before the validator is built, so before any rule thread loads a table; the
     * two fields are volatile all the same.
     */
    static final class DomainAliases
    {

        /**
         * DDR-D4: the run's Define-XML provider, once bound; {@code null} when the run has none.
         */
        private volatile @Nullable MetadataProvider define;

        /** DDR-D4: whether {@link #bindDefine} has run. */
        private volatile boolean bound;

        private final Map<String, String> byMember = new LinkedHashMap<>();

        /** DS-D5: the declared CDASHIG scenario per member, keyed as {@link #byMember}. */
        private final Map<String, String> scenarioByMember = new LinkedHashMap<>();

        private final Set<String> matched = new LinkedHashSet<>();

        private final Set<String> scenarioMatched = new LinkedHashSet<>();

        DomainAliases(Map<String, String> aAliases)
        {
            this(aAliases, Map.of());
        }


        DomainAliases(Map<String, String> aAliases,
                Map<String, StudyValidationParams.DeclaredScenario> aScenarios)
        {
            for (Map.Entry<String, String> e : aAliases.entrySet())
            {
                byMember.putIfAbsent(stripExtUpper(e.getKey()), e.getValue());
            }
            for (Map.Entry<String, StudyValidationParams.DeclaredScenario> e : aScenarios
                    .entrySet())
            {
                scenarioByMember.putIfAbsent(stripExtUpper(e.getKey()), e.getValue().scenario());
            }
        }


        /**
         * The domain the alias map declares for member {@code aMember}, upper case — empty when no
         * alias names it, or when it is a supplemental / relationship data set (whose alias is
         * ignored, {@link #declaring}). Read by the reference library's precedence (E9 T2 review
         * L2) without marking the alias matched.
         */
        Optional<String> aliasedDomain(@Nullable String aMember)
        {
            String key = stripExtUpper(aMember == null ? "" : aMember);
            String domain = byMember.get(key);
            if (domain == null || key.startsWith("SUPP") || key.startsWith("SQ"))
            {
                return Optional.empty();
            }
            return Optional.of(domain.toUpperCase(Locale.ROOT));
        }


        /**
         * Whether an alias or a declared CDASH scenario names member {@code aMember} (keyed as the
         * loaders key it), RV-P70T2a NIT-2.
         */
        boolean declares(@Nullable String aMember)
        {
            String key = stripExtUpper(aMember == null ? "" : aMember);
            return byMember.containsKey(key) || scenarioByMember.containsKey(key);
        }


        /**
         * DDR-D4: binds the run's Define-XML provider — once, after the parse and before any
         * supplier this instance handed out is invoked.
         *
         * @param aDefine
         *            the run's Define-XML provider, or {@code null} when the run has none
         * @throws IllegalStateException
         *             when called a second time
         */
        void bindDefine(@Nullable MetadataProvider aDefine)
        {
            if (bound)
            {
                throw new IllegalStateException("the run's Define-XML is bound once");
            }
            define = aDefine;
            bound = true;
        }


        /**
         * DDR-D2: {@code aTable}, or — where the two domain reads differ, that is, when the Define
         * declares the domain of a member without a usable {@code DOMAIN} cell (and the member is
         * not a supplemental / relationship / Model-named data set) and that domain is not already
         * the member's alias or name — the table declaring the Define's domain
         * ({@link DeclaredDomainTable#declare}, which re-declares an aliased table from its base
         * and keeps a declared scenario). Every other table is returned as is, the same object.
         *
         * @param aTable
         *            the loaded table
         * @param aDefine
         *            the run's Define-XML provider, or {@code null}
         * @return {@code aTable}, or the declaring table
         */
        static IDataTable declaredByDefine(IDataTable aTable, @Nullable MetadataProvider aDefine)
        {
            if (aDefine == null)
            {
                return aTable;
            }
            String placed = net.cumba.corej.core.metadata.CdiscDomainResolver.cdiscDomainOf(aTable,
                    DatasetResolver.WithInventory.withDeclaredDomains(NO_INVENTORY, aDefine));
            if (placed.isBlank() || placed.equalsIgnoreCase(
                    net.cumba.corej.core.metadata.CdiscDomainResolver.cdiscDomainOf(aTable)))
            {
                return aTable;
            }
            return DeclaredDomainTable.declare(aTable, placed);
        }


        /**
         * {@code aLoad} as it loads member {@code aMember}: unchanged when no alias names it, else
         * the loaded table declaring the alias's domain; then, once the Define is bound, the
         * Define's domain where it differs ({@link #declaredByDefine}).
         */
        Supplier<IDataTable> declaring(@Nullable String aMember, Supplier<IDataTable> aLoad)
        {
            Supplier<IDataTable> withDomain = declaringDomain(aMember, aLoad);
            String key = stripExtUpper(aMember == null ? "" : aMember);
            String scenario = scenarioByMember.get(key);
            if (scenario == null)
            {
                return withDomain;
            }
            scenarioMatched.add(key);
            LOGGER.log(System.Logger.Level.INFO, "  [cdash-scenario] {0} declares scenario \"{1}\"",
                    aMember, scenario);
            return () -> DeclaredDomainTable.declareScenario(withDomain.get(), scenario);
        }


        private Supplier<IDataTable> declaringDomain(@Nullable String aMember,
                Supplier<IDataTable> aLoad)
        {
            Supplier<IDataTable> aliased = aliasing(aMember, aLoad);
            return () ->
            {
                if (!bound)
                {
                    throw new IllegalStateException("data set " + aMember
                            + " was loaded before the run's Define-XML was bound");
                }
                return declaredByDefine(aliased.get(), define);
            };
        }


        private Supplier<IDataTable> aliasing(@Nullable String aMember, Supplier<IDataTable> aLoad)
        {
            String key = stripExtUpper(aMember == null ? "" : aMember);
            String domain = byMember.get(key);
            if (domain == null)
            {
                return aLoad;
            }
            matched.add(key);
            if (key.startsWith("SUPP") || key.startsWith("SQ"))
            {
                LOGGER.log(System.Logger.Level.WARNING,
                        "dataset domain alias {0}={1} names a supplemental / relationship dataset;"
                                + " its domain is never declared (its RDOMAIN names the parent),"
                                + " so the alias is ignored",
                        key, domain);
                return aLoad;
            }
            LOGGER.log(System.Logger.Level.INFO,
                    "  [alias] {0} declares domain {1} (a DOMAIN column or a Define-XML"
                            + " declaration wins)",
                    aMember, domain);
            return () -> DeclaredDomainTable.declare(aLoad.get(), domain);
        }


        /** Warns about every alias that named no member of the run's libraries. */
        void warnUnmatched()
        {
            for (String key : scenarioByMember.keySet())
            {
                if (!scenarioMatched.contains(key))
                {
                    LOGGER.log(System.Logger.Level.WARNING,
                            "declared CDASH scenario for {0} did not match any library member.",
                            key);
                }
            }
            for (Map.Entry<String, String> e : byMember.entrySet())
            {
                if (!matched.contains(e.getKey()))
                {
                    LOGGER.log(System.Logger.Level.WARNING,
                            "dataset domain alias {0}={1} did not match any library member.",
                            e.getKey(), e.getValue());
                }
            }
        }
    }

    /**
     * {@code PLAN-corej-engine-cdash-scenarios} DS-D5 — every declared scenario names a scenario of
     * the bound CDASHIG version for the data set's resolved domain, else the run aborts with a
     * {@link StudyValidationException} (the CLI's exit 2). The declarations checked are exactly the
     * ones applied: {@link DomainAliases} places a data set by its member name against the
     * declaration's extension-stripped key, and so does this check — for every data set a
     * declaration is applied to, the targets and the reference data sets alike (PF-cumba-corej
     * round 2, RV-PF MED-1 / LOW-1: the check keyed by the member's FILE name first, so it judged a
     * declaration the loader never applied — a workbook's {@code SUPPDM} sheet under
     * {@code dm.xlsx=DM:…} — and it never judged a reference). A declaration naming no member is
     * the loader's warning ({@link DomainAliases#warnUnmatched}), never an abort.
     *
     * <p>
     * {@code PLAN-bugfix-declared-scenarios-define-domain} (P68, DSD-D1–D5): the data set's domain
     * is the one the run validates it under, {@code CdiscDomainResolver.cdiscDomainOf(table,
     * resolver)} over {@code WithInventory.withDeclaredDomains(…, aDefine)} — the read of
     * {@code LibraryValidator.buildResolver}, whose resolver wraps the same Define provider and
     * answers a member's declared domain from the Define alone. So the row-0 {@code DOMAIN} cell
     * comes first, then, for a member without one, the Define's {@code ItemGroupDef/@Domain}, then
     * the run's alias, then the name; a supplemental / relationship data set never reads a
     * declaration. Without a Define the read is the alias, else the name, as before.
     * </p>
     *
     * @param aDeclared
     *            the run's declarations, by the key as written
     * @param aPlaced
     *            every data set of the run a declaration may place: the targets, then the
     *            references, each by its member name
     * @param aProvider
     *            the run's provider, whose roster binds the version
     * @param aDefine
     *            the run's Define-XML provider (the one the validator is built with), or
     *            {@code null} when the run has none
     * @throws StudyValidationException
     *             when a declaration does not hold
     */
    private static void checkDeclaredScenarios(
            Map<String, StudyValidationParams.DeclaredScenario> aDeclared,
            List<ReferenceDataset> aPlaced, MetadataProvider aProvider,
            @Nullable MetadataProvider aDefine)
    {
        if (aDeclared.isEmpty())
        {
            return;
        }
        DatasetResolver declaredDomains = DatasetResolver.WithInventory
                .withDeclaredDomains(NO_INVENTORY, aDefine);
        net.cumba.corej.core.exec.CdashScenarioRoster roster = aProvider.cdashScenarioRoster();
        // keyed as DomainAliases keys them (extension stripped, upper case)
        Map<String, StudyValidationParams.DeclaredScenario> byStem = new LinkedHashMap<>();
        aDeclared.forEach((name, scenario) -> byStem.putIfAbsent(stripExtUpper(name), scenario));
        for (ReferenceDataset d : aPlaced)
        {
            String key = stripExtUpper(d.domain());
            StudyValidationParams.DeclaredScenario declared = byStem.get(key);
            if (declared == null)
            {
                continue;
            }
            String at = "--cdash-scenario " + d.domain() + "=" + declared.domain() + ":"
                    + declared.scenario();
            if (!roster.isBound())
            {
                throw new StudyValidationException(at
                        + ": the run binds no CDASHIG, so it has no scenario to place the data set"
                        + " in (select a CDASHIG rule package).");
            }
            String resolved = net.cumba.corej.core.metadata.CdiscDomainResolver
                    .cdiscDomainOf(d.supplier().get(), declaredDomains);
            if (!declared.domain().equals(resolved))
            {
                throw new StudyValidationException(at + ": the data set's domain is " + resolved
                        + ", not " + declared.domain() + ".");
            }
            Optional<net.cumba.corej.core.exec.CdashScenarioRoster.DomainScenarios> domain = roster
                    .domain(declared.domain());
            if (domain.flatMap(x -> x.scenario(declared.scenario())).isEmpty())
            {
                throw new StudyValidationException(at + ": " + roster.igName() + " has no "
                        + declared.domain() + " scenario \"" + declared.scenario()
                        + "\" (its scenarios: "
                        + domain.map(x -> x.scenarios().stream()
                                .map(net.cumba.corej.core.exec.CdashScenarioRoster.Scenario::name)
                                .toList().toString()).orElse("none")
                        + "; names are exact and case-sensitive).");
            }
        }
    }

    /**
     * P68 (DSD-D1, RV-P68T2a LOW-1): the inventory {@link #checkDeclaredScenarios} and
     * {@link DomainAliases#declaredByDefine} (P70) wrap with the run's Define — empty.
     * {@code CdiscDomainResolver.cdiscDomainOf(table, resolver)} reads a resolver only through
     * {@code declaredDomainOf}, which the wrapper answers from the Define alone; nothing reads
     * {@code resolve} or {@code availableDatasets} here, so the inventory lists no data set.
     */
    private static final DatasetResolver.WithInventory NO_INVENTORY = new DatasetResolver.WithInventory()
    {

        @Override
        public @Nullable IDataTable resolve(String aName)
        {
            return null;
        }


        @Override
        public Set<String> availableDatasets()
        {
            return Set.of();
        }
    };

    /**
     * Result of {@link StudyValidationService#loadDatasets} — split into targets and references.
     */
    private record LoadedLibrary(List<DatasetEntry> targets, List<ReferenceDataset> references)
    {
    }

    /**
     * Non-null view of a loaded package's rule map ({@code RulePackage.getRules()} may be null).
     */
    private static Map<String, Rule> rulesOf(RulePackage pkg)
    {
        Map<String, Rule> rules = pkg.getRules();
        return rules != null ? rules : Map.of();
    }
}
