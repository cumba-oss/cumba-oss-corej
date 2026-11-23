package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.cumba.cdisc.metadata.store.standards.AdamDataStructureDetector;
import net.cumba.cdisc.metadata.store.standards.LibraryVariableAttributes;
import net.cumba.cdisc.metadata.store.standards.SdtmObservationClasses;
import net.cumba.corej.core.expr.eval.ComputedVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.ProviderNeed;
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.gen.WildcardExpander;
import net.cumba.corej.core.metadata.CdiscDomainResolver;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.core.metadata.ScopeClassLadder;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.ICodeList;
import net.cumba.datatable.metadata.ICodelistEntry;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;

/**
 * The eleven CDISC-Library-backed dataset-level list functions of runbook wave 4
 * ({@code PLAN-list-functions} §2.2), ported from their retired operation arms with each arm's own
 * empty / unusable disposition carried verbatim (D-W4-1, D-W4-9). Every one reads <b>our metadata
 * store</b> through {@link MetadataProvider} — never the pickle corpus nor the web API (owner rule
 * 2026-09-28) — and answers one list broadcast to every row
 * ({@link ListFunctionSupport#broadcast}); a rule whose Library cannot answer SKIPs through
 * {@link UnusableProviderAnswerException}, never PASSes over an empty list.
 *
 * <p>
 * The static parameters ({@code codelists}, {@code level}, {@code returntype}, {@code key_name},
 * {@code key_value}, {@code model_class}, {@code ct_package_types}) are read <b>once per call</b>,
 * which is why the compile seam holds them to literals (D-W4-3): a column bound there would read
 * row 0 and silently stand for every row.
 * </p>
 */
public final class LibraryLists
{

    /** {@code required_variables()}. */
    public static final String REQUIRED_VARIABLES = "required_variables";

    /** {@code expected_variables()}. */
    public static final String EXPECTED_VARIABLES = "expected_variables";

    /** {@code get_column_order_from_library()}. */
    public static final String GET_COLUMN_ORDER_FROM_LIBRARY = "get_column_order_from_library";

    /** {@code get_model_column_order()}. */
    public static final String GET_MODEL_COLUMN_ORDER = "get_model_column_order";

    /** {@code get_permitted_column_order()} ({@code PLAN-permitted-addition-position}). */
    public static final String GET_PERMITTED_COLUMN_ORDER = "get_permitted_column_order";

    /** {@code variable_names()} (EC-13). */
    public static final String VARIABLE_NAMES = "variable_names";

    /** {@code standard_domains()} (EC-14 layer (i)). */
    public static final String STANDARD_DOMAINS = "standard_domains";

    /** {@code get_dataset_filtered_variables(key_name=, key_value=)}. */
    public static final String GET_DATASET_FILTERED_VARIABLES = "get_dataset_filtered_variables";

    /** {@code natural_key_variables()}. */
    public static final String NATURAL_KEY_VARIABLES = "natural_key_variables";

    /** {@code get_model_filtered_variables(key_name=, key_value=, model_class=)}. */
    public static final String GET_MODEL_FILTERED_VARIABLES = "get_model_filtered_variables";

    /** {@code valid_codelist_dates(ct_package_types=)}. */
    public static final String VALID_CODELIST_DATES = "valid_codelist_dates";

    /** {@code codelist_terms(codelists=, level=, returntype=)}. */
    public static final String CODELIST_TERMS = "codelist_terms";

    /**
     * {@code ct_class_terms(ct_class=, ct_role=)} — {@code PLAN-ct-class-exemption-data-rules} CC1
     * (submission values only, T7).
     */
    public static final String CT_CLASS_TERMS = "ct_class_terms";

    /**
     * {@code reference_terms(list=)} — the codes of a reference list our metadata store ships
     * ({@code PLAN-feature-store-iso3166-countries} ISO-D7, exception E17): today
     * {@code ISO3166-1-ALPHA3}. Not CDISC CT: no bound-CT selection, one shipped edition (ISO-D9).
     */
    public static final String REFERENCE_TERMS = "reference_terms";

    /** The {@code list} parameter of {@link #REFERENCE_TERMS}. */
    public static final String LIST_PARAMETER = "list";

    /**
     * The closed {@code list} vocabulary of {@link #REFERENCE_TERMS}, held to a literal: the lists
     * the store's reference-lists part serves ({@code StoredReferenceLists.KNOWN_GRAMMARS}).
     */
    public static final Set<String> REFERENCE_LISTS = Set
            .copyOf(net.cumba.cdisc.metadata.store.StoredReferenceLists.KNOWN_GRAMMARS.keySet());

    /** The {@code key_name} parameter of the two filtered walks. */
    public static final String KEY_NAME_PARAMETER = "key_name";

    /** The {@code key_value} parameter of the two filtered walks. */
    public static final String KEY_VALUE_PARAMETER = "key_value";

    /** The {@code model_class} parameter of {@link #GET_MODEL_FILTERED_VARIABLES}. */
    public static final String MODEL_CLASS_PARAMETER = "model_class";

    /** The {@code codelists} parameter of {@link #CODELIST_TERMS}. */
    public static final String CODELISTS_PARAMETER = "codelists";

    /** The {@code level} parameter of {@link #CODELIST_TERMS}. */
    public static final String LEVEL_PARAMETER = "level";

    /** The {@code returntype} parameter of {@link #CODELIST_TERMS}. */
    public static final String RETURNTYPE_PARAMETER = "returntype";

    /** The {@code ct_package_types} parameter of {@link #VALID_CODELIST_DATES}. */
    public static final String CT_PACKAGE_TYPES_PARAMETER = "ct_package_types";

    /** The {@code ct_class} parameter of {@link #CT_CLASS_TERMS}. */
    public static final String CT_CLASS_PARAMETER = "ct_class";

    /**
     * The optional {@code core} parameter of {@link #GET_COLUMN_ORDER_FROM_LIBRARY}
     * ({@code PLAN-corej-engine-cdash-metadata} CE-Q1): a list literal of core values.
     */
    public static final String CORE_PARAMETER = "core";

    /**
     * The optional {@code library_domain} parameter of {@link #GET_COLUMN_ORDER_FROM_LIBRARY}
     * (G-517, {@code PLAN-corej-engine-pack-l-gaps} EP-D4 (1), §10.1 M-a): read the field list of
     * the NAMED domain (the parallel subject domain of an Associated Persons dataset) instead of
     * the dataset's own. A per-call parameter ({@code ListOperandLevel.PER_CALL_PARAMETERS}): a
     * literal or a dataset-level expression. ⚠ Never {@code domain=}: {@code AbsentDatasetSkip}
     * reads that keyword as "the rule reads dataset X" and would suppress this Library read
     * whenever the named dataset is absent and reported.
     */
    public static final String LIBRARY_DOMAIN_PARAMETER = "library_domain";

    /** The core values an SDTM-family IG serves ({@code Req} / {@code Exp} / {@code Perm}). */
    public static final Set<String> SDTM_CORES = Set.of("Req", "Exp", "Perm");

    /**
     * The core values a CDASH IG serves ({@code HR} / {@code R/C} / {@code O}), authored as CDASHIG
     * states them (catalog {@code Q361} consequence (1)).
     */
    public static final Set<String> CDASH_CORES = Set.of("HR", "R/C", "O");

    /**
     * The {@code core=} vocabulary at the compile seam, where the package's standard is not known:
     * the union of {@link #SDTM_CORES} and {@link #CDASH_CORES}. The package standard's own
     * vocabulary is the loader's check ({@code RulePackageLoader.validateCoreVocabulary}).
     */
    public static final Set<String> CORES = Set.of("Req", "Exp", "Perm", "HR", "R/C", "O");

    /** The {@code ct_role} parameter of {@link #CT_CLASS_TERMS}. */
    public static final String CT_ROLE_PARAMETER = "ct_role";

    /**
     * The {@code ct_class} vocabulary of {@link #CT_CLASS_TERMS}: the three QRS classes
     * {@code CodelistClass} reads from a codelist's NCI preferred term.
     */
    public static final Set<String> CT_CLASSES = Set.of("Clinical Classification", "Questionnaire",
            "Functional Test");

    /**
     * The {@code ct_role} vocabulary of {@link #CT_CLASS_TERMS}: the five role suffixes
     * {@code CodelistClass} reads from a codelist's NCI preferred term.
     */
    public static final Set<String> CT_ROLES = Set.of("Test Code", "Test Name", "Original Response",
            "Character Response", "Category");

    /**
     * The optional {@code instrument} parameter of {@link #CT_CLASS_TERMS}
     * ({@code PLAN-corej-engine-sdtm-increment-gaps} G-351): a column reference to the record's
     * {@code --CAT}. Bound, it makes the call <b>per-row</b> (ENG-D11:
     * {@code FunctionDescriptor.perRowWhenBound}).
     */
    public static final String INSTRUMENT_PARAMETER = "instrument";

    /**
     * The roles {@code instrument=} admits (ENG-D2, review M6): only the Test Code and Test Name
     * lists follow the measured {@code <synonym>TC} / {@code <synonym>TN} convention; any other
     * role with {@code instrument=} is a load error.
     */
    public static final Set<String> INSTRUMENT_ROLES = Set.of("Test Code", "Test Name");

    /** Per QRS class, the submission value of its category codelist (ENG-D2). */
    public static final Map<String, String> INSTRUMENT_CATEGORY_CODELISTS = Map.of("Questionnaire",
            "QSCAT", "Functional Test", "FTCAT", "Clinical Classification", "CCCAT");

    /** Per {@link #INSTRUMENT_ROLES} role, the codelist submission-value suffix (ENG-D2). */
    public static final Map<String, String> INSTRUMENT_ROLE_SUFFIXES = Map.of("Test Code", "TC",
            "Test Name", "TN");

    /** The {@code level} vocabulary of {@link #CODELIST_TERMS}. */
    public static final Set<String> LEVELS = Set.of("term", "codelist");

    /**
     * The {@code returntype} {@code "synonym"} of {@link #CODELIST_TERMS}
     * ({@code PLAN-engine-gap-dict-unsupported} §4.2, Q4; runbook W1b DI3).
     */
    public static final String RETURNTYPE_SYNONYM = "synonym";

    /**
     * The {@code returntype} {@code "extensible"} of {@link #CODELIST_TERMS} at
     * {@code level="codelist"} (G-516, {@code PLAN-corej-engine-pack-l-gaps} EP-D3): the union's
     * extensibility flag, a one-element list holding {@code "true"} or {@code "false"}. With
     * {@code level="term"} it is a load error ({@code ExprCompiler}).
     */
    public static final String RETURNTYPE_EXTENSIBLE = "extensible";

    /** The {@code returntype} vocabulary of {@link #CODELIST_TERMS}. */
    public static final Set<String> RETURNTYPES = Set.of("value", "code", "pref_term",
            RETURNTYPE_SYNONYM, RETURNTYPE_EXTENSIBLE);

    private static final System.Logger LOGGER = System.getLogger(LibraryLists.class.getName());

    private static final String SDTMCT = "sdtmct";

    /**
     * Maps a CDISC standard (e.g. {@code sdtmig}) to the set of eligible CT-package-type prefixes
     * used to split a package identifier like {@code "sdtmct-2023-10-26"}. A CDASHIG run's CT is
     * {@code cdashct} <b>and</b> {@code sdtmct} ({@code PLAN-corej-engine-cdash-metadata} CE-D4:
     * 420 of CDASHIG 2.3's 455 codelist references are SDTM CT), the roots the run consumes.
     */
    private static final Map<String, Set<String>> STANDARD_TO_PACKAGE_TYPES = Map.of("sdtmig",
            Set.of(SDTMCT), "sendig", Set.of("sendct"), "cdashig", Set.of("cdashct", SDTMCT),
            "adamig", Set.of(SDTMCT, "adamct"), "usdm", Set.of("ddfct", SDTMCT));

    private LibraryLists()
    {
    }

    // ------------------------------------------------------------------ the core obligations


    /**
     * {@code required_variables()} — the variables the standard obliges this dataset to carry.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            no arguments
     * @return the broadcast list; empty is a legitimate pass
     */
    public static Vector requiredVariables(EvalRun run, List<Vector> args)
    {
        return coreVariables(run, REQUIRED_VARIABLES, false);
    }


    /**
     * {@code expected_variables()} — the Expected variables of this dataset.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            no arguments
     * @return the broadcast list; empty is a legitimate pass
     */
    public static Vector expectedVariables(EvalRun run, List<Vector> args)
    {
        return coreVariables(run, EXPECTED_VARIABLES, true);
    }


    /**
     * The two core-obligation walks (the retired {@code evalCoreVariables}, Fix #368 /
     * {@code PLAN-metadata-product-selection} ruling 2): SDTM's variable model is keyed by domain,
     * ADaM's by data structure. A structure-keyed provider is asked per detected structure token,
     * most specific first, with the dataset's subclass set; published names are substituted against
     * the dataset's real columns ({@link #substituteNamingTemplates}). ⚠ No token resolving is
     * <b>not</b> an empty list: it is the honest reason the rule could not run, so it SKIPs — a
     * structure that resolves and publishes nothing is a legitimate pass.
     */
    private static Vector coreVariables(EvalRun run, String function, boolean expected)
    {
        IDataTable table = run.ctx().getTable();
        // C-8b: a CDASH provider refuses the core obligations (CE-Q1) — a SKIP with its reason,
        // never an empty list
        MetadataProvider provider = ListFunctionSupport.library(run, function,
                LibraryRead.CORE_OBLIGATIONS, CdiscDomainResolver.cdiscDomainOf(table));
        List<String> published;
        if (!provider.supportsStructureKeyedVariables())
        {
            String domain = CdiscDomainResolver.cdiscDomainOf(table);
            published = expected ? provider.getExpectedVariables(domain)
                    : provider.getRequiredVariables(domain);
        }
        else
        {
            MetadataProvider define = run.ctx().getDefineProvider();
            List<String> structures = AdamStructureContext.detectAll(table.getMetaData(), define,
                    provider);
            List<String> subclasses = AdamStructureContext.detectSubclasses(table.getMetaData(),
                    define, provider, structures);
            published = null;
            for (String token : structures)
            {
                List<String> answer = expected
                        ? provider.getExpectedVariablesForStructure(token, subclasses)
                        : provider.getRequiredVariablesForStructure(token, subclasses);
                if (answer != null)
                {
                    published = resolvePublishedNames(answer, table, provider, structures,
                            subclasses);
                    break;
                }
            }
            if (published == null)
            {
                List<String> declaredProducts = provider.declaredStructureKeyedProducts();
                LOGGER.log(System.Logger.Level.INFO,
                        "[{0}] {1}: the run''s declared product(s) {2} publish no data structure"
                                + " for dataset {3} (tried {4}, subclasses {5}) — rule will be"
                                + " skipped rather than pass",
                        ListFunctionSupport.ruleId(run), function,
                        declaredProducts.isEmpty() ? "<unknown>" : declaredProducts,
                        table.getMetaData().getName(), structures, subclasses);
                throw ListFunctionSupport.unusable(function, ProviderNeed.Kind.LIBRARY,
                        "the declared product(s) publish no data structure for dataset "
                                + table.getMetaData().getName());
            }
        }
        return ListFunctionSupport.broadcast(function,
                ListFunctionSupport.degradedAnswer(provider, run, function, published));
    }


    /**
     * The published names of an ADaM structure, resolved against the dataset the walk is about —
     * {@code PLAN-library-template-label-resolution} round-2 ruling R2-1 as
     * {@code PLAN-occds-source-domain-by-ig} restates it after ADaMIG-OCCDS, then
     * {@link #substituteNamingTemplates}. The dataset's source domains are the two-letter prefixes
     * of the occurrence variables it carries ({@link AdamSourceDomain#domainsOf}: {@code AESEQ},
     * {@code AETERM} → {@code AE}), never its name:
     * <ol>
     * <li>a {@code --} name ({@code --SEQ}, {@code --TERM}: an OCCDS structure's variables copied
     * from an SDTM domain) resolves to the dataset's domain when there is exactly one
     * ({@link AdamSourceDomain#singleDomainOf}; one {@code --SEQ} prefix outranks copied topic
     * columns, {@code PLAN-bugfix-engine-define} BD2 (a)) and is then demanded, present or not — an
     * {@code ADAE} with {@code AETERM} and no {@code AESEQ} is asked for {@code AESEQ} (D2); with
     * several domains (a multi-domain OCCDS, D3) or none (D4) it is <b>not demanded</b> — the
     * engine cannot name one concrete variable, so it cannot report it missing as {@code --SEQ}.
     * The class-bound topic templates follow the domain's class (BD4 (a), the class from the
     * evidence suffix, BD8 (a)): {@code --TERM} is not demanded of an Interventions domain
     * ({@code ADCM} with {@code CMTRT} is not asked for {@code CMTERM}), {@code --TRT} not of an
     * Events domain ({@link AdamSourceDomain#topicTemplateApplies});</li>
     * <li>a name carrying an SDTM domain's prefix ({@link AdamSourceDomain#carriedDomainOf}:
     * {@code CMTRT} is {@code CM.CMTRT}, {@code AESER} is {@code AE.AESER} in the base OCCDS 1.0)
     * is not demanded only of a dataset whose occurrence variables name other domains and not this
     * one ({@link AdamSourceDomain#carriesAnotherDomain}); with no evidence at all it stays
     * demanded (review H1) — the description is read through the structure-keyed LIBRARY read, the
     * same read {@code var_*("LIBRARY")} resolves the column with, so the {@code .cdt} harness and
     * the product answer alike.</li>
     * </ol>
     * The SDTM walks never reach here: their provider is domain-keyed and substitutes {@code --}
     * itself.
     */
    static List<String> resolvePublishedNames(List<String> published, IDataTable table,
            MetadataProvider provider, List<String> structures, List<String> subclasses)
    {
        AdamSourceDomain.SourceDomains sources = AdamSourceDomain.domainsOf(table);
        String source = AdamSourceDomain.singleDomainOf(sources);
        // BD4 (a) / BD8 (a): the source domain's class, from the evidence suffix that named it
        String sourceClass = source == null ? null
                : AdamSourceDomain.observationClassOf(sources, source);
        String domain = CdiscDomainResolver.cdiscDomainOf(table);
        List<String> resolved = new ArrayList<>(published.size());
        for (String name : published)
        {
            if (name.contains("--"))
            {
                if (source != null && AdamSourceDomain.topicTemplateApplies(name, sourceClass))
                {
                    resolved.add(name.replace("--", source));
                }
                continue;
            }
            Map<String, String> attributes = provider.getVariableMetadata(table, structures,
                    subclasses, domain, name);
            String carried = AdamSourceDomain.carriedDomainOf(name,
                    attributes == null ? null : attributes.get("description"));
            if (carried != null && AdamSourceDomain.carriesAnotherDomain(sources, carried))
            {
                continue;
            }
            resolved.add(name);
        }
        return substituteNamingTemplates(resolved, table);
    }


    /**
     * Substitutes ADaM naming templates in a published variable list against the dataset's actual
     * columns, using the <b>same</b> compiled pattern the scope gate matches with
     * ({@link WildcardExpander#scopeVariableWildcardPattern}), so the two cannot drift. A literal
     * passes through; a template with ≥ 1 matching column contributes the matches; a template with
     * no match contributes <b>the template verbatim</b>, so it is reported as missing — both
     * directions are load-bearing (the {@code TRTxxP}-on-every-ADSL false positive, and the
     * absent-column trap where absence IS the defect).
     */
    static List<String> substituteNamingTemplates(List<String> published, IDataTable table)
    {
        List<String> columns = AdamStructureContext.columnNamesOf(table.getMetaData());
        Set<String> out = new LinkedHashSet<>();
        for (String name : published)
        {
            Pattern pattern = WildcardExpander.scopeVariableWildcardPattern(name);
            if (pattern == null)
            {
                out.add(name);
                continue;
            }
            List<String> matches = columns.stream().filter(c -> pattern.matcher(c).matches())
                    .toList();
            if (matches.isEmpty())
            {
                out.add(name);
            }
            else
            {
                out.addAll(matches);
            }
        }
        return List.copyOf(out);
    }

    // ------------------------------------------------------------------ the column orders


    /**
     * {@code get_column_order_from_library(core=)} — the IG's variable order of the dataset's
     * domain (algorithm B). A domain absent from the library's variable model resolves to nothing,
     * and that is a SKIP (J10): an empty order would defeat the rules' own
     * {@code not empty($column_order_from_library)} guard, because the per-row scalar {@code empty}
     * is not list-aware.
     *
     * <p>
     * {@code core=[…]} ({@code PLAN-corej-engine-cdash-metadata} CE-Q1): only the fields of those
     * core values, compared verbatim with the served core ({@code Req} / {@code Exp} / {@code Perm}
     * on an SDTM-family IG, {@code HR} / {@code R/C} / {@code O} on a CDASH IG), in the IG's order
     * and <b>not</b> intersected with the dataset's columns. The domain's order is still read
     * first: no order is the SKIP above, while an order with no field of those cores is a
     * legitimate empty list. A structure-keyed (ADaM) provider does not serve it and SKIPs. A CDASH
     * provider refuses a domain with no field table (C-8b: a scenario-only domain, a domain the IG
     * does not define) before any read.
     * </p>
     *
     * <p>
     * {@code library_domain=} (G-517, {@code PLAN-corej-engine-pack-l-gaps} EP-D4 (1)): the field
     * list of the NAMED domain — an Associated Persons dataset's parallel subject domain,
     * {@code library_domain=substring(ds_domain(), 3)} — refused / placed by that domain, with
     * {@code core=} composing as above. A per-call parameter (a literal or a dataset-level
     * expression); a missing or blank value and a structure-keyed (ADaM) run SKIP.
     * </p>
     *
     * @param run
     *            the evaluation run
     * @param args
     *            the bound {@code core} list and {@code library_domain}, either absent
     * @return the broadcast list; empty only for a {@code core=} filter that keeps nothing
     */
    public static Vector columnOrderFromLibrary(EvalRun run, List<Vector> args)
    {
        IDataTable table = run.ctx().getTable();
        MetadataProvider provider = ListFunctionSupport.library(run, GET_COLUMN_ORDER_FROM_LIBRARY);
        Vector named = args.size() > 1 ? args.get(1) : null;
        String domain;
        CdashPlacement placement;
        if (named != null)
        {
            // G-517 (EP-D4 (1)): the NAMED domain's field list; no fall-back to the dataset's own
            domain = namedLibraryDomain(run, provider, named);
            placement = CdashPlacement.undeclared(domain);
        }
        else
        {
            domain = CdiscDomainResolver.cdiscDomainOf(table);
            // DS-D14 (PLAN-corej-engine-cdash-scenarios): a scenario-only CDASH domain's order is
            // the dataset's one placed scenario's — placed once here, read by the refusal and the
            // reads
            placement = ListFunctionSupport.placementOf(run.ctx(), table, domain, provider);
        }
        ListFunctionSupport.refuseOrAnswer(run, GET_COLUMN_ORDER_FROM_LIBRARY, provider,
                LibraryRead.DOMAIN_FIELDS, domain, placement);
        Set<String> cores = args.isEmpty() || args.get(0) == null ? Set.of()
                : Set.copyOf(ListFunctionSupport.staticStrings(args.get(0), run.rowCount()));
        if (!cores.isEmpty() && provider.supportsStructureKeyedVariables())
        {
            LOGGER.log(System.Logger.Level.INFO,
                    "[{0}] {1}: core= is not served on a structure-keyed (ADaM) run — rule will be"
                            + " skipped",
                    ListFunctionSupport.ruleId(run), GET_COLUMN_ORDER_FROM_LIBRARY);
            throw ListFunctionSupport.unusable(GET_COLUMN_ORDER_FROM_LIBRARY,
                    ProviderNeed.Kind.LIBRARY,
                    "core= is not served on a structure-keyed (ADaM) run");
        }
        List<String> order;
        // the structures a structure-keyed run detects: the empty order's cause reads them
        List<String> structures = List.of();
        boolean structureKeyed = provider.supportsStructureKeyedVariables();
        if (structureKeyed)
        {
            // PLAN-library-template-label-resolution: an ADaM product's order is keyed by data
            // structure, found through the SAME derivation the scope gate and the core-variable
            // walks use; the published templates are substituted against the dataset's columns
            // exactly as required_variables() substitutes them.
            MetadataProvider define = run.ctx().getDefineProvider();
            structures = AdamStructureContext.detectAll(table.getMetaData(), define, provider);
            List<String> subclasses = AdamStructureContext.detectSubclasses(table.getMetaData(),
                    define, provider, structures);
            List<String> published = provider.getColumnOrderForStructures(structures, subclasses,
                    domain);
            order = published == null ? List.of()
                    : resolvePublishedNames(published, table, provider, structures, subclasses);
        }
        else
        {
            order = provider.getColumnOrder(domain, placement);
        }
        if (order == null || order.isEmpty())
        {
            // final review R1 follow-up: who answers for the empty order (definesDomain), asked
            // only here, on the SKIP path (CL-F1 LOW-2)
            boolean placed = structureKeyed
                    ? structures.stream().anyMatch(t -> !AdamDataStructureDetector.OTHER.equals(t))
                    : order == null || definesDomain(provider.getStandardDatasetNames(), domain);
            LOGGER.log(System.Logger.Level.INFO,
                    "[{0}] {1} resolved an empty/absent library column order for domain {2}"
                            + " — rule will be skipped",
                    ListFunctionSupport.ruleId(run), GET_COLUMN_ORDER_FROM_LIBRARY,
                    table.getMetaData().getName());
            throw new UnusableProviderAnswerException(GET_COLUMN_ORDER_FROM_LIBRARY,
                    ProviderNeed.Kind.LIBRARY,
                    "no library column order for domain "
                            + (named != null ? domain : table.getMetaData().getName()),
                    placed ? ProviderSkipCause.STORE_UNSERVABLE
                            : ProviderSkipCause.INPUT_UNRESOLVED);
        }
        if (!cores.isEmpty())
        {
            return ListFunctionSupport.broadcast(GET_COLUMN_ORDER_FROM_LIBRARY,
                    provider.getColumnOrderOfCores(domain, cores, placement));
        }
        return ListFunctionSupport.broadcast(GET_COLUMN_ORDER_FROM_LIBRARY, order);
    }


    /**
     * Whether the run's standard defines {@code aDomain}
     * ({@link MetadataProvider#getStandardDatasetNames}: the IG's datasets with the SDTM Model's),
     * for the cause of an empty {@code get_column_order_from_library} (final review R1 follow-up,
     * the M1 split): a domain the standard does not define is the data's ({@code INPUT_UNRESOLVED}:
     * a sponsor domain, or one {@code library_domain=} derives that no IG table places), a domain
     * it defines and serves no order for is the store's. A provider that cannot enumerate its
     * datasets ({@code null} or empty) answers {@code true}: the store's, as before. On a
     * structure-keyed (ADaM) run the same split reads the detected structures: only
     * {@code ADAM OTHER} (no structure the columns support) is the data's.
     */
    private static boolean definesDomain(@Nullable List<String> aStandardDatasets,
            @Nullable String aDomain)
    {
        if (aStandardDatasets == null || aStandardDatasets.isEmpty())
        {
            return true;
        }
        if (aDomain == null || aDomain.isBlank())
        {
            return false;
        }
        for (String name : aStandardDatasets)
        {
            if (aDomain.equalsIgnoreCase(name))
            {
                return true;
            }
        }
        return false;
    }


    /**
     * G-517: the domain {@code library_domain=} names, case-folded — SKIPs on a structure-keyed
     * (ADaM) provider, which keys its field lists by data structure, and on a missing or blank
     * value, which names no domain (never the dataset's own read in its place).
     */
    private static String namedLibraryDomain(EvalRun run, MetadataProvider provider, Vector named)
    {
        if (provider.supportsStructureKeyedVariables())
        {
            throw UnusableProviderAnswerException.refusal(GET_COLUMN_ORDER_FROM_LIBRARY,
                    ProviderNeed.Kind.LIBRARY,
                    "library_domain= is not served on a structure-keyed (ADaM) run");
        }
        // read the carrier's cell, never a null-answering projection (the census ratchet)
        DataValueType type = named.declaredType();
        if (type == DataValueType.LONG || type == DataValueType.DOUBLE
                || type == DataValueType.BOOLEAN)
        {
            throw new net.cumba.corej.core.expr.RuleDefinitionException("argument '"
                    + LIBRARY_DOMAIN_PARAMETER + "' of '" + GET_COLUMN_ORDER_FROM_LIBRARY
                    + "' takes a string, not a " + type.name().toLowerCase(Locale.ROOT));
        }
        net.cumba.corej.core.expr.eval.TypedValue carried = Minus.operandValue(named,
                run.rowCount());
        IDataValue cell = carried == null ? null : carried.cell();
        String text = cell == null || cell.isMissingOrInvalid() ? null : cell.getValueAsString();
        if (text == null || text.isBlank())
        {
            LOGGER.log(System.Logger.Level.INFO,
                    "[{0}] {1}: library_domain= names no domain — rule will be skipped",
                    ListFunctionSupport.ruleId(run), GET_COLUMN_ORDER_FROM_LIBRARY);
            throw UnusableProviderAnswerException.refusal(GET_COLUMN_ORDER_FROM_LIBRARY,
                    ProviderNeed.Kind.LIBRARY, "library_domain= names no domain");
        }
        return text.strip().toUpperCase(Locale.ROOT);
    }


    /**
     * {@code get_model_column_order()} — the pure SDTM Model walk of the dataset's class (algorithm
     * A, Fix #42 phase 2: custom-domain class detection, the GENERAL OBSERVATIONS splice, FINDINGS
     * ABOUT merge, AP shimming). {@code null} (no product / degraded) and an empty walk both SKIP
     * (Fix #55): the alternative is the FDA-SD0058 fan-out, one finding per column against an empty
     * allowed set. The SKIP's cause ({@link #emptyModelWalkCause}): {@code null} is the store's; an
     * empty walk is the store's only when a class places the dataset.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            no arguments
     * @return the broadcast list, never empty
     */
    public static Vector modelColumnOrder(EvalRun run, List<Vector> args)
    {
        IDataTable table = run.ctx().getTable();
        MetadataProvider provider = ListFunctionSupport.library(run, GET_MODEL_COLUMN_ORDER,
                LibraryRead.MODEL, CdiscDomainResolver.cdiscDomainOf(table));
        List<String> order = provider.getStandardModelVariables(table,
                run.ctx().getDatasetResolver());
        if (order == null || order.isEmpty())
        {
            LOGGER.log(System.Logger.Level.INFO,
                    "[{0}] {1} resolver returned {2} for domain {3} — rule will be skipped",
                    ListFunctionSupport.ruleId(run), GET_MODEL_COLUMN_ORDER,
                    order == null ? "null (no product / degraded mode)" : "empty",
                    table.getMetaData().getName());
            throw new UnusableProviderAnswerException(GET_MODEL_COLUMN_ORDER,
                    ProviderNeed.Kind.LIBRARY,
                    "no model column order for domain " + table.getMetaData().getName(),
                    order == null ? ProviderSkipCause.STORE_UNSERVABLE
                            : emptyModelWalkCause(provider, table, run.ctx().getDatasetResolver()));
        }
        return ListFunctionSupport.broadcast(GET_MODEL_COLUMN_ORDER, order);
    }


    /**
     * The cause of an <b>empty</b> model walk ({@code get_model_column_order},
     * {@code get_parent_model_column_order}; BACKLOG row "data-driven skips carry the store's skip
     * cause", member review RV-O22-M-A LOW-4). The walk is empty when no observation class places
     * the dataset, or when the bound model carries no variables for the class that does
     * ({@link MetadataProvider#getStandardModelVariables}). The first follows from the data — a
     * dataset whose code and columns no tier of the class ladder places, the ladder the walk itself
     * classifies an IG-absent domain by ({@link ScopeClassLadder#classOf}) — so it is
     * {@code INPUT_UNRESOLVED}; the second is a store that answered nothing for a resolved
     * question, {@code STORE_UNSERVABLE}. Asked only on the SKIP path.
     *
     * @param provider
     *            the run's Library provider, which answered an empty walk
     * @param table
     *            the dataset the walk was asked for
     * @param resolver
     *            the run's dataset resolver ({@code AP--} parents)
     * @return the SKIP's cause
     */
    static ProviderSkipCause emptyModelWalkCause(MetadataProvider provider, IDataTable table,
            DatasetResolver resolver)
    {
        String domain = CdiscDomainResolver.cdiscDomainOf(table);
        if (domain == null || domain.isEmpty())
        {
            return ProviderSkipCause.INPUT_UNRESOLVED;
        }
        return ScopeClassLadder.classOf(provider, table.getMetaData().getName(), domain, table,
                resolver) == null ? ProviderSkipCause.INPUT_UNRESOLVED
                        : ProviderSkipCause.STORE_UNSERVABLE;
    }


    /**
     * {@code get_permitted_column_order()} — {@link #modelColumnOrder}'s model order with every
     * role-known additional variable of a special-purpose dataset placed where SDTMIG sec. 4.1.1.4
     * puts it ({@link PermittedColumnOrder}); any other dataset answers the model order itself.
     * Only the model order can SKIP, with {@code get_model_column_order()}'s disposition verbatim
     * (P10): a missing role table or IG answers the model order.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            no arguments
     * @return the broadcast list, never empty
     */
    public static Vector permittedColumnOrder(EvalRun run, List<Vector> args)
    {
        IDataTable table = run.ctx().getTable();
        MetadataProvider provider = ListFunctionSupport.library(run, GET_PERMITTED_COLUMN_ORDER,
                LibraryRead.MODEL, CdiscDomainResolver.cdiscDomainOf(table));
        List<String> order = PermittedColumnOrder.resolve(provider, table,
                run.ctx().getDatasetResolver());
        if (order == null || order.isEmpty())
        {
            LOGGER.log(System.Logger.Level.INFO,
                    "[{0}] {1}: no model column order for domain {2} — rule will be skipped",
                    ListFunctionSupport.ruleId(run), GET_PERMITTED_COLUMN_ORDER,
                    table.getMetaData().getName());
            // final review R1 follow-up: the model order's cause, verbatim (P10)
            throw new UnusableProviderAnswerException(GET_PERMITTED_COLUMN_ORDER,
                    ProviderNeed.Kind.LIBRARY,
                    "no model column order for domain " + table.getMetaData().getName(),
                    order == null ? ProviderSkipCause.STORE_UNSERVABLE
                            : emptyModelWalkCause(provider, table, run.ctx().getDatasetResolver()));
        }
        return ListFunctionSupport.broadcast(GET_PERMITTED_COLUMN_ORDER, order);
    }


    /**
     * {@code variable_names()} — EC-13, the union of variable names across every dataset the IG
     * standard defines. An empty / absent enumeration SKIPs: a membership against an empty set
     * would misfire.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            no arguments
     * @return the broadcast list, never empty
     */
    public static Vector variableNames(EvalRun run, List<Vector> args)
    {
        MetadataProvider provider = ListFunctionSupport.library(run, VARIABLE_NAMES);
        List<String> names = provider.getStandardVariableNames();
        if (names == null || names.isEmpty())
        {
            LOGGER.log(System.Logger.Level.INFO,
                    "[{0}] {1} resolved no standard variable names — rule will be skipped",
                    ListFunctionSupport.ruleId(run), VARIABLE_NAMES);
            throw ListFunctionSupport.unusable(VARIABLE_NAMES, ProviderNeed.Kind.LIBRARY,
                    "no standard variable names");
        }
        return ListFunctionSupport.broadcast(VARIABLE_NAMES, names);
    }


    /**
     * {@code standard_domains()} — EC-14 layer (i), the IG's datasets unioned with the SDTM
     * Model's. ⚠ The empty-enumeration SKIP is critical: without it
     * {@code SRCDOM is_not_contained_by $sdtm_domains} fires on every populated SRCDOM in a
     * degraded run.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            no arguments
     * @return the broadcast list, never empty
     */
    public static Vector standardDomains(EvalRun run, List<Vector> args)
    {
        MetadataProvider provider = ListFunctionSupport.library(run, STANDARD_DOMAINS);
        List<String> names = provider.getStandardDatasetNames();
        if (names == null || names.isEmpty())
        {
            LOGGER.log(System.Logger.Level.INFO,
                    "[{0}] {1} resolved no standard domain names — rule will be skipped",
                    ListFunctionSupport.ruleId(run), STANDARD_DOMAINS);
            throw ListFunctionSupport.unusable(STANDARD_DOMAINS, ProviderNeed.Kind.LIBRARY,
                    "no standard domain names");
        }
        return ListFunctionSupport.broadcast(STANDARD_DOMAINS, names);
    }

    // ------------------------------------------------------------------ the filtered walks


    /**
     * {@code get_dataset_filtered_variables(key_name=, key_value=)} — the IG-level variables of the
     * dataset's domain filtered by an attribute and intersected with the dataset's columns
     * ({@link StandardVariableSelector}, shared with {@code natural_key_variables} and the EC-40
     * record-key tier). An empty answer on a working Library is a legitimate empty set.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            the bound {@code key_name} and {@code key_value} (either may be absent)
     * @return the broadcast list
     */
    public static Vector datasetFilteredVariables(EvalRun run, List<Vector> args)
    {
        MetadataProvider provider = ListFunctionSupport.library(run,
                GET_DATASET_FILTERED_VARIABLES);
        IDataTable table = run.ctx().getTable();
        String keyName = ListFunctionSupport.staticString(args.get(0), run.rowCount());
        String keyValue = ListFunctionSupport.staticString(args.get(1), run.rowCount(),
                GET_DATASET_FILTERED_VARIABLES, KEY_VALUE_PARAMETER);
        String ruleId = ListFunctionSupport.ruleId(run);
        List<String> selected = StandardVariableSelector.select(provider, table,
                run.ctx().getDatasetResolver(),
                varRow -> keyName == null || Objects.equals(varRow.get(keyName), keyValue),
                rows -> requireServedKeyName(keyName, keyValue, rows,
                        GET_DATASET_FILTERED_VARIABLES, table, ruleId));
        return ListFunctionSupport.broadcast(GET_DATASET_FILTERED_VARIABLES, ListFunctionSupport
                .degradedAnswer(provider, run, GET_DATASET_FILTERED_VARIABLES, selected));
    }


    /**
     * {@code natural_key_variables()} — the dataset's library variables whose role forms a natural
     * key ({@link StandardVariableSelector#NATURAL_KEY_ROLES}), intersected with the dataset's
     * columns.
     *
     * <p>
     * A resolved row that names a dataset column but carries no {@code role} cannot be classified,
     * so the rule SKIPs ({@link #requireRoleOnKeyCandidates}) rather than answering a natural key
     * that silently leaves the column out: the consuming rule (FDA / PMDA SD1117) would read the
     * shorter key as "duplicate records" for rows that differ only in that column
     * ({@code PLAN-bugfix-finding-keys-null-role} FK-5). The EC-40 record-key tier, which is report
     * enrichment and never a verdict, reads the same walk without this check.
     * </p>
     *
     * @param run
     *            the evaluation run
     * @param args
     *            no arguments
     * @return the broadcast list
     */
    public static Vector naturalKeyVariables(EvalRun run, List<Vector> args)
    {
        MetadataProvider provider = ListFunctionSupport.library(run, NATURAL_KEY_VARIABLES);
        IDataTable table = run.ctx().getTable();
        List<String> selected = StandardVariableSelector.select(provider, table,
                run.ctx().getDatasetResolver(), StandardVariableSelector::isNaturalKeyRole,
                rows -> requireRoleOnKeyCandidates(rows, table, ListFunctionSupport.ruleId(run)));
        return ListFunctionSupport.broadcast(NATURAL_KEY_VARIABLES,
                ListFunctionSupport.degradedAnswer(provider, run, NATURAL_KEY_VARIABLES, selected));
    }


    /**
     * The {@code natural_key_variables} servability check
     * ({@code PLAN-bugfix-finding-keys-null-role} FK-5): every resolved row naming a column of the
     * dataset must carry a {@code role}, or the natural key cannot be formed. Reached by a
     * Define-XML fallback whose {@code ItemRef/@Role} is optional
     * ({@code corej.degradedDefineFallback}), an ADaM dataset (the ADaM library carries no role),
     * or a store row with a blank role. Same shape as {@link #requireServedKeyName}: a library
     * answer that cannot be resolved SKIPs visibly, never guesses.
     *
     * @param aRows
     *            the resolved variable rows, before the role filter
     * @param aTable
     *            the dataset being validated
     * @param aRuleId
     *            the rule, for the log line
     * @throws UnusableProviderAnswerException
     *             ({@link ProviderNeed.Kind#LIBRARY}) when a key candidate carries no role
     */
    static void requireRoleOnKeyCandidates(List<Map<String, String>> aRows, IDataTable aTable,
            String aRuleId)
    {
        List<String> roleless = StandardVariableSelector.rolelessDatasetColumns(aRows, aTable);
        if (roleless.isEmpty())
        {
            return;
        }
        String dataset = aTable.getMetaData().getName();
        LOGGER.log(System.Logger.Level.INFO,
                "[{0}] {1}: the variables {2} of dataset {3} carry no role in the metadata that"
                        + " answered — rule will be skipped rather than answered with a natural"
                        + " key that leaves them out",
                aRuleId, NATURAL_KEY_VARIABLES, roleless, dataset);
        // a refusal, so the SKIP names the variables — on a degraded Define-XML fallback too, with
        // the run's own cause after them (RuleRunner.libraryStatusMessage)
        throw UnusableProviderAnswerException.refusal(NATURAL_KEY_VARIABLES,
                ProviderNeed.Kind.LIBRARY, "the variables " + roleless + " of dataset " + dataset
                        + " carry no role, so the natural key cannot be formed");
    }


    /**
     * {@code get_model_filtered_variables(key_name=, key_value=, model_class=)} — the Model-level
     * variables of the dataset's observation class (or, EC-85, of the named {@code model_class},
     * still substituted with the dataset's prefix), filtered by an attribute, <em>not</em>
     * intersected with the dataset's columns. The class split of the retired arm is kept: the
     * own-class walk answers an empty set as a legitimate empty list, while a named class the
     * library cannot serve SKIPs (D-6) — {@code varname() in $x} against nothing could never fire.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            the bound {@code key_name}, {@code key_value} and {@code model_class} (each may be
     *            absent)
     * @return the broadcast list
     */
    public static Vector modelFilteredVariables(EvalRun run, List<Vector> args)
    {
        IDataTable table = run.ctx().getTable();
        MetadataProvider provider = ListFunctionSupport.library(run, GET_MODEL_FILTERED_VARIABLES,
                LibraryRead.MODEL, CdiscDomainResolver.cdiscDomainOf(table));
        DatasetResolver resolver = run.ctx().getDatasetResolver();
        String keyName = ListFunctionSupport.staticString(args.get(0), run.rowCount());
        String keyValue = ListFunctionSupport.staticString(args.get(1), run.rowCount(),
                GET_MODEL_FILTERED_VARIABLES, KEY_VALUE_PARAMETER);
        String rawClass = ListFunctionSupport.staticString(args.get(2), run.rowCount());
        String modelClass = rawClass == null ? null
                : SdtmObservationClasses.normalise(rawClass.trim());
        List<Map<String, String>> source = modelClass != null
                ? provider.getStandardModelVariablesForClass(table, resolver, modelClass)
                : provider.getStandardModelVariablesDetailed(table, resolver);
        boolean fromResolver = source != null;
        if (!fromResolver)
        {
            // Fix #59: CDISC domain code, not member name. EC-85: a class-selecting call falls
            // back to the class-keyed harness map — the domain-keyed one answers a different
            // question.
            source = modelClass != null ? provider.getModelVariablesForClass(modelClass)
                    : provider.getModelVariables(CdiscDomainResolver.cdiscDomainOf(table));
        }
        if (source == null || source.isEmpty())
        {
            if (modelClass == null)
            {
                // Unchanged for the own-class callers: an empty walk is an empty set — except
                // under the degraded define opt-in (Fix #369), where it means "the define could
                // not answer this arm" and must SKIP.
                return ListFunctionSupport.broadcast(GET_MODEL_FILTERED_VARIABLES,
                        ListFunctionSupport.degradedAnswer(provider, run,
                                GET_MODEL_FILTERED_VARIABLES, List.of()));
            }
            LOGGER.log(System.Logger.Level.INFO,
                    "[{0}] {1} resolved no variables for model class {2} — rule will be skipped",
                    ListFunctionSupport.ruleId(run), GET_MODEL_FILTERED_VARIABLES, modelClass);
            throw ListFunctionSupport.unusable(GET_MODEL_FILTERED_VARIABLES,
                    ProviderNeed.Kind.LIBRARY, "no variables for model class " + modelClass);
        }
        // EC-36: variable names -> variable prefix; "" for SUPP, AP suffix for AP.
        String prefix = Objects.requireNonNullElse(
                DatasetIdentity.variableWildcardPrefix(table, DatasetIdentity.domainPrefix(table)),
                "");
        requireServedKeyName(keyName, keyValue, source, GET_MODEL_FILTERED_VARIABLES, table,
                ListFunctionSupport.ruleId(run));
        List<String> out = new ArrayList<>();
        for (Map<String, String> varRow : source)
        {
            if (keyName != null && !Objects.equals(varRow.get(keyName), keyValue))
            {
                continue;
            }
            String name = varRow.get("name");
            if (name == null)
            {
                continue;
            }
            // The resolver pre-substitutes; the legacy fallback does not.
            out.add(!fromResolver && name.contains("--") ? name.replace("--", prefix) : name);
        }
        return ListFunctionSupport.broadcast(GET_MODEL_FILTERED_VARIABLES, ListFunctionSupport
                .degradedAnswer(provider, run, GET_MODEL_FILTERED_VARIABLES, out));
    }


    /**
     * ⭐ CDW-F1 (a): an unserved {@code key_name} SKIPs the rule — never a silent pass. A
     * {@code key_name} filter with a {@code key_value} running against variable rows that carry no
     * such key at all can never match, on any data: the rule would report "executed, 0 findings"
     * for a question the Library cannot answer for this dataset (the FDA-SD1078 / FDA-SD1149 shape
     * on a domain the run's IG does not define, whose rows are the SDTM Model's and carry no
     * {@code core}). The load seam rejects a key <em>no</em> level publishes; it deliberately
     * cannot reject {@code core} here, because the Model walk does publish {@code core} for
     * SUPP--/SQ-- and ADaM datasets — servability is a per-dataset runtime fact, decided here.
     *
     * <p>
     * Not a SKIP (U-DEF): no {@code key_name}; no {@code key_value} — an unserved key then matches
     * every row ({@code Objects.equals(null, null)}), so the filter <em>can</em> match; an empty
     * resolution, which keeps each function's own answer; a key carried by at least one row (a row
     * without it simply does not match). The detail (key, dataset, published keys) goes to an INFO
     * line and the exception message; {@code RuleRunner} reports its generic
     * {@code "Rule skipped — library returned no data for <function>"}, as for {@code model_class}.
     * </p>
     *
     * @param aKeyName
     *            the declared {@code key_name}; {@code null} means no filter
     * @param aKeyValue
     *            the declared {@code key_value}; {@code null} means none
     * @param aRows
     *            the resolved variable rows the filter is about to run over
     * @param aFunction
     *            the function, which names the metadata level in the message
     * @param aTable
     *            the dataset being validated
     * @param aRuleId
     *            the rule, for the log line
     * @throws UnusableProviderAnswerException
     *             ({@link ProviderNeed.Kind#LIBRARY}) when the key is unserved and a value is given
     */
    static void requireServedKeyName(@Nullable String aKeyName, @Nullable String aKeyValue,
            List<Map<String, String>> aRows, String aFunction, @Nullable IDataTable aTable,
            @Nullable String aRuleId)
    {
        if (aKeyName == null || aKeyValue == null || aRows.isEmpty()
                || LibraryVariableAttributes.carriedByAny(aRows, aKeyName))
        {
            return;
        }
        String dataset = aTable != null ? aTable.getMetaData().getName() : "?";
        Set<String> published = LibraryVariableAttributes.publishedKeys(aRows);
        LOGGER.log(System.Logger.Level.INFO,
                "[{0}] {1}: key_name `{2}` is carried by none of the {3} variables resolved for"
                        + " dataset {4} — rule will be skipped. This level publishes {5}.",
                aRuleId != null ? aRuleId : "?", aFunction, aKeyName, aRows.size(), dataset,
                published);
        throw ListFunctionSupport.unusable(aFunction, ProviderNeed.Kind.LIBRARY,
                "key_name `" + aKeyName + "` is carried by none of the " + aRows.size()
                        + " variables resolved for dataset " + dataset + "; this level publishes "
                        + published);
    }

    // ------------------------------------------------------------------ the CT walks


    /**
     * {@code valid_codelist_dates(ct_package_types=)} — the sorted published CT-package dates
     * applicable to the run's standard, or to the named package types. No published package is an
     * empty answer on a working Library.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            the bound {@code ct_package_types} (may be absent)
     * @return the broadcast list
     */
    public static Vector validCodelistDates(EvalRun run, List<Vector> args)
    {
        MetadataProvider provider = ListFunctionSupport.library(run, VALID_CODELIST_DATES);
        List<String> packages = provider.getPublishedCtPackages();
        if (packages == null || packages.isEmpty())
        {
            return ListFunctionSupport.broadcast(VALID_CODELIST_DATES, ListFunctionSupport
                    .degradedAnswer(provider, run, VALID_CODELIST_DATES, List.of()));
        }
        Set<String> applicable = applicableCtPackageTypes(
                ListFunctionSupport.staticStrings(args.get(0), run.rowCount(), VALID_CODELIST_DATES,
                        CT_PACKAGE_TYPES_PARAMETER),
                provider);
        TreeSet<String> dates = new TreeSet<>();
        for (String pkg : packages)
        {
            int dash = pkg.indexOf('-');
            if (dash < 0)
            {
                continue;
            }
            if (applicable.contains(pkg.substring(0, dash)))
            {
                dates.add(pkg.substring(dash + 1));
            }
        }
        return ListFunctionSupport.broadcast(VALID_CODELIST_DATES, ListFunctionSupport
                .degradedAnswer(provider, run, VALID_CODELIST_DATES, new ArrayList<>(dates)));
    }


    private static Set<String> applicableCtPackageTypes(List<String> ctPackageTypes,
            MetadataProvider provider)
    {
        if (!ctPackageTypes.isEmpty())
        {
            // Rule-level entries look like "SDTM" / "ADAM" / "CDASH" — each maps to the package
            // type prefix by lowercasing and appending "ct".
            Set<String> set = new LinkedHashSet<>();
            for (String s : ctPackageTypes)
            {
                if (!s.isEmpty())
                {
                    set.add(s.toLowerCase(Locale.ROOT) + "ct");
                }
            }
            return set;
        }
        // PLAN-engine-tig-standard-runs X-18: a tig provider reads as its leg's family (its
        // version is <v>/<leg>, TX-D5) — the SEND leg sendct, the CDASH leg cdashct + sdtmct, …
        String std = TigLegs.familyOf(provider.getStandard(), provider.getVersion());
        if (std == null)
        {
            return Set.of();
        }
        return STANDARD_TO_PACKAGE_TYPES.getOrDefault(std.toLowerCase(Locale.ROOT), Set.of());
    }


    /**
     * {@code reference_terms(list=)} ({@code PLAN-feature-store-iso3166-countries} ISO-D7 /
     * ISO-D8): the codes of the named reference list, broadcast — the store's shipped ISO 3166-1
     * alpha-3 code elements for {@code ISO3166-1-ALPHA3}. Exact submission values, one shipped
     * edition (ISO-D9 / ISO-D10). Nothing served — the store holds no such list (re-seed), a newer
     * build wrote the part (upgrade), no store at all — SKIPs with the provider's reason, never a
     * pass and never a finding per row.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            the bound arguments: the {@code list} literal
     * @return the codes, broadcast
     */
    public static Vector referenceTerms(EvalRun run, List<Vector> args)
    {
        MetadataProvider provider = ListFunctionSupport.library(run, REFERENCE_TERMS);
        // the texts reader, not the null-answering single-string reader (its roster may only
        // fall, UntypedProjectionConsumerCensusTest): list= is one literal of a closed vocabulary
        List<String> named = ListFunctionSupport.staticStrings(args.get(0), run.rowCount());
        if (named.size() != 1)
        {
            // unreachable from a loaded rule (list= is a required literal of a closed vocabulary)
            throw ListFunctionSupport.unusable(REFERENCE_TERMS, ProviderNeed.Kind.LIBRARY,
                    "no reference list named");
        }
        String list = named.get(0);
        ReferenceTermsAnswer answer = provider.getReferenceTerms(list);
        if (!answer.isServed())
        {
            // ISO-D8: never a pass, never a finding per row - the SKIP names what to do
            LOGGER.log(System.Logger.Level.INFO,
                    "[{0}] {1} served nothing for {2} — rule will be skipped: {3}",
                    ListFunctionSupport.ruleId(run), REFERENCE_TERMS, list, answer.reason());
            throw ListFunctionSupport.unusable(REFERENCE_TERMS, ProviderNeed.Kind.LIBRARY,
                    answer.reason());
        }
        return ListFunctionSupport.broadcast(REFERENCE_TERMS, answer.codes());
    }


    /**
     * {@code codelist_terms(codelists=, level=, returntype=)} — the union, order-preserving and
     * deduplicated, of the named codelists projected onto the {@code (level, returntype)} shape.
     * The six shapes: {@code (term, value)} term submission values · {@code (term, pref_term)} term
     * NCI preferred terms · {@code (term, code)} (the term-level default) NCI concept ids ·
     * {@code (codelist, value)} (the codelist-level default) the codelist's own submission value ·
     * {@code (codelist, pref_term)} · {@code (codelist, code)} — plus, since runbook W1b DI3, the
     * two {@code synonym} shapes: {@code (term, synonym)} every term's CDISC synonyms flattened in
     * Library order, {@code (codelist, synonym)} the codelist's own (both read from the meta values
     * {@link MetadataKeys#TERM_SYNONYMS} / {@link MetadataKeys#CODELIST_SYNONYMS}; a provider that
     * carries none contributes nothing). Only {@code (term, value)} is served through
     * {@link MetadataProvider#getCodelistTerms}; every other shape needs
     * {@link MetadataProvider#getCodelist}, whose default is deliberately empty. An empty union —
     * no CT package, an unknown codelist, a shape the provider declines — SKIPs: the downstream
     * {@code X not in $terms} would otherwise flag every row.
     *
     * <p>
     * ⭐ {@code (codelist, extensible)} (G-516, EP-D3): the extensibility of the union of the named
     * codelists ({@link MetadataProvider#isCodelistListExtensible}, the G-515 semantics of
     * {@code var_codelist_extensible} on a field bound to several codelists), answered as the
     * one-element list {@code ["true"]} / {@code ["false"]} — strings, as every
     * {@code codelist_terms} answer (§10.1 L-a). Fail-closed: a named codelist the bound CT does
     * not hold SKIPs the read, where every other shape lets it contribute nothing to the union.
     * </p>
     *
     * @param run
     *            the evaluation run
     * @param args
     *            the bound {@code codelists} (a static list), {@code level} and {@code returntype}
     *            (may be absent)
     * @return the broadcast list, never empty
     */
    public static Vector codelistTerms(EvalRun run, List<Vector> args)
    {
        MetadataProvider provider = ListFunctionSupport.library(run, CODELIST_TERMS);
        List<String> names = ListFunctionSupport.staticStrings(args.get(0), run.rowCount(),
                CODELIST_TERMS, CODELISTS_PARAMETER);
        String level = ListFunctionSupport.staticString(args.get(1), run.rowCount());
        String returntype = ListFunctionSupport.staticString(args.get(2), run.rowCount());
        if (RETURNTYPE_EXTENSIBLE.equals(returntype))
        {
            return extensibleFlag(run, provider, names, level);
        }
        List<String> values;
        if ("term".equals(level) && "value".equals(returntype))
        {
            // The one shape the base MetadataProvider contract proves via getCodelistTerms — kept
            // on that accessor so every provider (test stubs included) keeps serving it.
            values = names.stream().distinct().flatMap(n -> provider.getCodelistTerms(n).stream())
                    .distinct().toList();
        }
        else
        {
            values = names.stream().distinct()
                    .flatMap(n -> projectCodelist(provider, n, level, returntype))
                    .filter(Objects::nonNull).distinct().toList();
        }
        if (values.isEmpty())
        {
            LOGGER.log(System.Logger.Level.INFO,
                    "[{0}] {1} resolved no codelist terms for {2} — rule will be skipped",
                    ListFunctionSupport.ruleId(run), CODELIST_TERMS, names);
            throw ListFunctionSupport.unusable(CODELIST_TERMS, ProviderNeed.Kind.LIBRARY,
                    "no codelist terms for " + names);
        }
        return ListFunctionSupport.broadcast(CODELIST_TERMS, values);
    }


    /**
     * The {@code (codelist, extensible)} arm of {@link #codelistTerms} (G-516, EP-D3): the union's
     * flag as {@code ["true"]} / {@code ["false"]}; an unresolvable member (or a level other than
     * {@code codelist}, which the loader refuses) SKIPs.
     */
    private static Vector extensibleFlag(EvalRun run, MetadataProvider provider, List<String> names,
            @Nullable String level)
    {
        Optional<Boolean> flag = "codelist".equals(level)
                ? provider.isCodelistListExtensible(names.stream().distinct().toList())
                : Optional.empty();
        if (flag.isEmpty())
        {
            LOGGER.log(System.Logger.Level.INFO,
                    "[{0}] {1} resolved no extensibility for {2} — rule will be skipped",
                    ListFunctionSupport.ruleId(run), CODELIST_TERMS, names);
            throw ListFunctionSupport.unusable(CODELIST_TERMS, ProviderNeed.Kind.LIBRARY,
                    "no extensibility for " + names
                            + " (a codelist the bound CT does not hold, or none named)");
        }
        return ListFunctionSupport.broadcast(CODELIST_TERMS, List.of(String.valueOf(flag.get())));
    }


    /**
     * {@code ct_class_terms(ct_class=, ct_role=)} — the term submission values, order-preserving
     * and deduplicated, of every codelist of the run's <b>bound</b> CT whose QRS class and role
     * ({@code CodelistClass}, read from the NCI preferred term) equal the arguments
     * ({@link MetadataProvider#getCodelistsOfClass}). Built for class exemptions: since SDTMIG 3.3
     * an RS clinical-classification record carries its instrument's own codes, which a rule can
     * admit with {@code value() in ct_class_terms(ct_class="Clinical Classification", ct_role="Test
     * Code")}.
     *
     * <p>
     * ⚠ Unlike {@link #codelistTerms}, an <b>empty</b> answer — no CT bound, no codelist of that
     * class and role (every SEND run), a provider without the lookup — is an <b>answer</b>, never a
     * SKIP: the exemption then never applies and the rule runs as before
     * ({@code PLAN-ct-class-exemption-data-rules} CC1, T2, review L1). Only a missing Library
     * provider SKIPs, as for every Library function.
     * </p>
     *
     * <p>
     * ⭐ <b>{@code instrument=}</b> ({@code PLAN-corej-engine-sdtm-increment-gaps} G-351, ENG-D2):
     * bound to the record's {@code --CAT} column, with {@code ct_role} Test Code or Test Name (a
     * load error otherwise), the call answers <b>per row</b> the terms of that record's instrument
     * only — the descriptor is an aggregate only while {@code instrument} is unbound (ENG-D11) —
     * and an instrument without a list is the empty list, never a SKIP (guard a {@code not in} with
     * {@code not empty(…)}: an unguarded one fires on the empty list).
     * </p>
     *
     * @param run
     *            the evaluation run
     * @param args
     *            the bound {@code ct_class} and {@code ct_role} (static strings of their closed
     *            vocabularies, checked at load) and the optional {@code instrument} column
     * @return the broadcast list, possibly empty; with {@code instrument} bound, one list per row
     */
    public static Vector ctClassTerms(EvalRun run, List<Vector> args)
    {
        MetadataProvider provider = ListFunctionSupport.library(run, CT_CLASS_TERMS);
        String ctClass = ListFunctionSupport.staticString(args.get(0), run.rowCount());
        String ctRole = ListFunctionSupport.staticString(args.get(1), run.rowCount());
        Vector instrument = args.size() > 2 ? args.get(2) : null;
        if (ctClass == null || ctRole == null)
        {
            return ListFunctionSupport.broadcast(CT_CLASS_TERMS, List.of());
        }
        if (instrument != null)
        {
            return instrumentTerms(run, provider, ctClass, ctRole, instrument);
        }
        return ListFunctionSupport.broadcast(CT_CLASS_TERMS,
                submissionValues(provider.getCodelistsOfClass(ctClass, ctRole)));
    }


    /**
     * The per-row arm of {@link #ctClassTerms}: {@code instrument=} is bound, so each row answers
     * the terms of <b>its own</b> instrument's lists
     * ({@link MetadataProvider#getCodelistsOfInstrument}, ENG-D2), one list instance per distinct
     * {@code --CAT} value, shared by every row naming it (the {@link ParentModelColumnOrder}
     * shape). A missing or blank {@code --CAT}, a sponsor instrument and an instrument the
     * convention misses all answer the empty list, a value, never a SKIP (ENG-D4) — and an
     * unguarded {@code not in} over it fires, so the authored form guards with
     * {@code not empty($b)} (review (i) M1). The answers are computed before the vector is
     * returned, so the producer only reads an immutable map.
     */
    private static Vector instrumentTerms(EvalRun run, MetadataProvider provider, String ctClass,
            String ctRole, Vector instrument)
    {
        int rowCount = run.rowCount();
        Map<String, List<Object>> byInstrument = new HashMap<>();
        for (int r = 0; r < rowCount; r++)
        {
            String category = presentText(instrument, r);
            if (!category.isEmpty() && !byInstrument.containsKey(category))
            {
                List<Object> terms = List.copyOf(submissionValues(
                        provider.getCodelistsOfInstrument(ctClass, ctRole, category)));
                byInstrument.put(category, terms);
            }
        }
        Map<String, List<Object>> answers = Map.copyOf(byInstrument);
        return new ComputedVector(rowCount, DataValueType.STRING,
                row -> answers.getOrDefault(presentText(instrument, row), List.of()));
    }


    /** The term submission values of {@code lists}, order-preserving and deduplicated. */
    private static List<String> submissionValues(List<ICodeList> lists)
    {
        return lists.stream().flatMap(cl -> cl.getEntries().stream())
                .map(ICodelistEntry::getCodeValue).filter(Objects::nonNull).distinct().toList();
    }


    /** A row's present text, {@code ""} for a missing or invalid cell. */
    private static String presentText(Vector v, int row)
    {
        IDataValue cell = v.value(row).cell();
        return cell.isMissingOrInvalid() ? ""
                : Objects.requireNonNullElse(cell.getValueAsString(), "");
    }


    /**
     * Projects one codelist onto the requested {@code (level, returntype)} shape via
     * {@link MetadataProvider#getCodelist}. An unknown codelist — or a provider whose
     * {@code getCodelist} declines (the honest default) — contributes an empty stream.
     */
    private static Stream<String> projectCodelist(MetadataProvider provider, String aName,
            @Nullable String aLevel, @Nullable String aReturntype)
    {
        Optional<ICodeList> opt = provider.getCodelist(aName);
        if (opt.isEmpty())
        {
            return Stream.empty();
        }
        ICodeList cl = opt.get();
        if ("codelist".equals(aLevel) && RETURNTYPE_SYNONYM.equals(aReturntype))
        {
            return synonyms(cl.getMetaValue(MetadataKeys.CODELIST_SYNONYMS).orElse(null));
        }
        if ("codelist".equals(aLevel))
        {
            String value = switch (aReturntype == null ? "value" : aReturntype)
            {
            case "code" -> codelistMetaString(cl, MetadataKeys.CODELIST_CONCEPT_ID);
            case "pref_term" -> codelistMetaString(cl, MetadataKeys.CODELIST_PREFERRED_TERM);
            default ->
            {
                String sv = codelistMetaString(cl, MetadataKeys.CODELIST_SUBMISSION_VALUE);
                yield sv != null ? sv : cl.getName();
            }
            };
            return value == null ? Stream.empty() : Stream.of(value);
        }
        if ("term".equals(aLevel) && RETURNTYPE_SYNONYM.equals(aReturntype))
        {
            return cl.getEntries().stream().flatMap(
                    e -> synonyms(e.getMetaValue(MetadataKeys.TERM_SYNONYMS).orElse(null)));
        }
        if ("term".equals(aLevel))
        {
            return cl.getEntries().stream()
                    // (term, value) never reaches here: codelistTerms serves it through
                    // getCodelistTerms (CJ-2 C103)
                    .map(e -> switch (aReturntype == null ? "code" : aReturntype)
                    {
                    // ⚠ getDecodeValue() is the NCI preferred term only because these
                    // codelists are library-sourced. ⚠⚠ blankToNull is load-bearing:
                    // ICodelistEntry declares getDecodeValue() as a plain String, so a builder
                    // with no preferred term substitutes "" — which would survive distinct() as
                    // the single element [""], a NON-EMPTY list, and the empty-union SKIP would
                    // never fire. Absent must degrade honestly here, at the projection.
                    case "pref_term" -> blankToNull(e.getDecodeValue());
                    default -> e.getConceptId();
                    });
        }
        // A level that is neither "codelist" nor "term" contributes nothing (the seam rejects it
        // at load; kept for a provider-side spelling).
        return Stream.empty();
    }


    /** The codelist-level meta value for {@code aKey}, or {@code null} when absent. */
    private static @Nullable String codelistMetaString(ICodeList aCodelist, String aKey)
    {
        return aCodelist.getMetaValue(aKey).map(Object::toString).orElse(null);
    }


    /**
     * The present synonyms of a {@code TERM_SYNONYMS} / {@code CODELIST_SYNONYMS} meta value, in
     * stored order: absent (unpublished, or a provider that carries none) and empty contribute
     * nothing, and a blank synonym is absent — the {@code pref_term} arm's honest degradation, so
     * the empty-union SKIP still fires (never a list of {@code ""}).
     */
    private static Stream<String> synonyms(@Nullable Object aMetaValue)
    {
        if (!(aMetaValue instanceof List<?> list))
        {
            return Stream.empty();
        }
        return list.stream().filter(String.class::isInstance).map(String.class::cast)
                .filter(synonym -> !synonym.isBlank());
    }


    private static @Nullable String blankToNull(@Nullable String aValue)
    {
        return aValue == null || aValue.isBlank() ? null : aValue;
    }

}
