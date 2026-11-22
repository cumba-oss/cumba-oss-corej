package net.cumba.corej.core.exec;

import java.net.URI;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.ProviderNeed;
import net.cumba.corej.core.expr.eval.TypedValue;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.metadata.CdiscDomainResolver;
import net.cumba.datatable.DataTableColumnMeta;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import org.jspecify.annotations.Nullable;

/**
 * The six dataset-level <b>scalar and metadata</b> functions of runbook wave 4b
 * ({@code PLAN-scalar-metadata-functions} §2.2), ported from their retired operation arms with each
 * arm's own answer and empty / unusable disposition carried verbatim. Every one answers <b>one
 * value for the dataset</b> — a {@code Boolean}, a text, a count, a metadata value, or (for
 * {@link #CROSS_DATASET_VARIABLE_METADATA}) one per-variable map — broadcast to every row through
 * {@code ConstVector.of}, which is why every descriptor is an aggregate
 * ({@code FunctionDescriptor.aggregating()}): computed once per rule × dataset.
 *
 * <p>
 * A dataset-level "no answer" (a metadata key the table does not carry, a Library that classifies
 * nothing) is {@code ConstVector.computedMissing()} — the {@code MIS} missing value carried as a
 * cell (NF §1: never a {@code null} broadcast), exactly what the retired operations' {@code null}
 * was folded to. There is no input cell whose identity could be handed through.
 * </p>
 *
 * <p>
 * The static parameters ({@code name}, {@code domain}, {@code name_pattern}, {@code min_length})
 * are read <b>once per call</b>, which is why the compile seam holds them to literals (D-W4b-6): a
 * column bound there would read row 0 and silently stand for every row.
 * </p>
 *
 * <p>
 * {@link #DEFINE_VERSION} ({@code PLAN-engine-gap-define-version-accessor}, EG-3) joined them
 * later: the bound Define-XML's version, one run-level value of the same shape, which is why it
 * shares their roster ({@link #FUNCTION_NAMES}, read by {@code RuleClassifier}).
 * </p>
 */
public final class ScalarMetadataFunctions
{

    /** {@code domain_is_custom()}. */
    public static final String DOMAIN_IS_CUSTOM = "domain_is_custom";

    /** {@code dataset_class_from_library()}. */
    public static final String DATASET_CLASS_FROM_LIBRARY = "dataset_class_from_library";

    /** {@code extract_metadata(name)}. */
    public static final String EXTRACT_METADATA = "extract_metadata";

    /** {@code cross_dataset_variable_metadata(name, domain=)}. */
    public static final String CROSS_DATASET_VARIABLE_METADATA = "cross_dataset_variable_metadata";

    /** {@code variable_count(name)} / {@code variable_count(name_pattern=)}. */
    public static final String VARIABLE_COUNT = "variable_count";

    /** {@code column_series_metadata(name, name_pattern=, min_length=)}. */
    public static final String COLUMN_SERIES_METADATA = "column_series_metadata";

    /** {@code define_version()} ({@code PLAN-engine-gap-define-version-accessor}, EG-3). */
    public static final String DEFINE_VERSION = "define_version";

    /** The metadata key / template / base-column parameter the ported callables share. */
    public static final String NAME_PARAMETER = "name";

    /** The {@code domain} parameter of {@link #CROSS_DATASET_VARIABLE_METADATA}. */
    public static final String DOMAIN_PARAMETER = "domain";

    /**
     * The column-name regex parameter of {@link #VARIABLE_COUNT} / {@link #COLUMN_SERIES_METADATA}.
     */
    public static final String PATTERN_PARAMETER = "name_pattern";

    /** The {@code min_length} parameter of {@link #COLUMN_SERIES_METADATA}. */
    public static final String MIN_LENGTH_PARAMETER = "min_length";

    /** The {@code domain} value that scans the whole study inventory. */
    public static final String ALL_DATASETS = "*";

    /**
     * The attribute keys {@link #CROSS_DATASET_VARIABLE_METADATA} reads; the two {@code _values}
     * keys answer a list per variable ({@link VariableMetadataResult#LIST_FIELDS}, EGA-D3).
     */
    public static final Set<String> VARIABLE_METADATA_FIELDS = Set.of("label", "data_type",
            "length", "format", "label_values", "data_type_values");

    /**
     * The wave-4b functions and {@link #DEFINE_VERSION}, by their authored names. ⚠ A dataset-level
     * scalar missing here derives no {@code Sensitivity} from a rule reading only it
     * ({@code RuleClassifier.callUsage}, EGV-D12).
     */
    public static final Set<String> FUNCTION_NAMES = Set.of(DOMAIN_IS_CUSTOM,
            DATASET_CLASS_FROM_LIBRARY, EXTRACT_METADATA, CROSS_DATASET_VARIABLE_METADATA,
            VARIABLE_COUNT, COLUMN_SERIES_METADATA, DEFINE_VERSION);

    private static final System.Logger LOGGER = System
            .getLogger(ScalarMetadataFunctions.class.getName());

    private ScalarMetadataFunctions()
    {
    }


    /**
     * {@code domain_is_custom()} — whether the CDISC Library declares this dataset's domain custom.
     *
     * <p>
     * ⚠ Fix #369 — the <b>NEVER</b> answer-kind (D-W4b-8): {@code false} ("not custom") is a real
     * answer <em>and</em> the value that lets a rule fire, so it is indistinguishable from "could
     * not tell". A Define-XML cannot supply it either — "custom" means "not in the standard", and
     * the standard is what is missing. So a degraded Library is unusable here even when the
     * Define-XML fallback is opted in and answerable.
     * </p>
     *
     * @param run
     *            the evaluation run
     * @param args
     *            no arguments
     * @return the broadcast {@code Boolean}
     */
    public static Vector domainIsCustom(EvalRun run, List<Vector> args)
    {
        MetadataProvider provider = ListFunctionSupport.library(run, DOMAIN_IS_CUSTOM);
        if (provider.isLibraryUnavailable())
        {
            LOGGER.log(System.Logger.Level.INFO,
                    "[{0}] {1}: define fallback engaged but a Define-XML cannot answer this"
                            + " function — rule will be skipped",
                    ListFunctionSupport.ruleId(run), DOMAIN_IS_CUSTOM);
            throw ListFunctionSupport.unusable(DOMAIN_IS_CUSTOM, ProviderNeed.Kind.LIBRARY,
                    "the Define-XML fallback cannot tell a custom domain");
        }
        boolean custom = provider
                .isDomainCustom(CdiscDomainResolver.cdiscDomainOf(run.ctx().getTable()));
        return ConstVector.of(custom);
    }


    /**
     * {@code dataset_class_from_library()} — the Library's class name of this dataset's domain
     * (e.g. {@code "BASIC DATA STRUCTURE"}), missing when the Library holds none. Under the
     * degraded Define-XML opt-in a blank answer is unusable (Fix #369's TEXT answer-kind, condition
     * 3).
     *
     * @param run
     *            the evaluation run
     * @param args
     *            no arguments
     * @return the broadcast class name, or the missing value
     */
    public static Vector datasetClassFromLibrary(EvalRun run, List<Vector> args)
    {
        MetadataProvider provider = ListFunctionSupport.library(run, DATASET_CLASS_FROM_LIBRARY);
        Map<String, String> dsMeta = provider
                .getDatasetMetadata(CdiscDomainResolver.cdiscDomainOf(run.ctx().getTable()));
        String className = dsMeta != null ? dsMeta.get("className") : null;
        if (provider.isLibraryUnavailable() && (className == null || className.isBlank()))
        {
            LOGGER.log(System.Logger.Level.INFO,
                    "[{0}] {1}: define fallback engaged but the Define-XML could not answer this"
                            + " function — rule will be skipped",
                    ListFunctionSupport.ruleId(run), DATASET_CLASS_FROM_LIBRARY);
            throw ListFunctionSupport.unusable(DATASET_CLASS_FROM_LIBRARY,
                    ProviderNeed.Kind.LIBRARY, "the Define-XML fallback could not answer");
        }
        // NF §1: no class name is the computed missing, never a null broadcast
        return className == null ? ConstVector.computedMissing() : ConstVector.of(className);
    }


    /**
     * {@code define_version()} — the bound Define-XML's {@code def:DefineVersion}, verbatim
     * ({@code "2.0.0"}, {@code "2.1.0"}): the one fact a rule needs where the two specifications
     * differ (Define-XML 2.1 §4.3.1 Note against 2.0 §4.2.1 Note on the planned specificity of the
     * date and time data types). A run-level constant, read through
     * {@link MetadataProvider#getBoundDefineVersion()} (the parsed ODM first, EGV-D2). No Define
     * SKIPs the rule (the {@code DEFINE} need, EGV-D3); a Define without the attribute answers the
     * computed missing (NF §1), so only a leg that reads the version goes quiet — the rule's other
     * legs still run. ⚠ That holds for the version read through a binding
     * ({@code $define_version = define_version()}, the COREJ rules' shape): written inline in the
     * Check the call gets the loader's rule-wide {@code available(<call>)} gate, as every
     * provider-backed call does, and a missing version then SKIPs the whole rule. A binding of it
     * is no derived finding column ({@code OutputVariableDeriver}'s bulk set). It reads the
     * define's own {@code def:DefineVersion}, never the run's Define-XML version override
     * ({@code -dv} / "Define-XML Version", which labels the report): the define's statement is the
     * authority on what the define is (RV-P38 LOW-3).
     *
     * @param run
     *            the evaluation run
     * @param args
     *            no arguments
     * @return the broadcast version, or the missing value
     */
    public static Vector defineVersion(EvalRun run, List<Vector> args)
    {
        MetadataProvider define = ListFunctionSupport.define(run, DEFINE_VERSION);
        String version = define.getBoundDefineVersion();
        return version == null || version.isBlank() ? ConstVector.computedMissing()
                : ConstVector.of(version);
    }


    /**
     * {@code extract_metadata(name)} — one dataset-metadata value of the current table:
     * {@code dataset_name}, {@code dataset_label}, {@code dataset_size} (bytes, a {@code Long}),
     * {@code dataset_location} / {@code filename} (the source-URI basename), {@code encoding} (the
     * canonical name of the charset the provider decoded the table's text with, or {@code MIXED})
     * and {@code encoding_source} ({@code DECLARED}, {@code FORMAT}, {@code CONFIGURED} or
     * {@code DEFAULT}) — the provider's two decode-charset keys under snake-case names, because the
     * lookup below is case-sensitive — or any other key the table's provider publishes
     * ({@code file_format}, …). Missing when the table carries none.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            the static {@code name}
     * @return the broadcast value, or the missing value
     */
    public static Vector extractMetadata(EvalRun run, List<Vector> args)
    {
        String key = ListFunctionSupport.staticString(args.get(0), run.rowCount(), EXTRACT_METADATA,
                NAME_PARAMETER);
        if (key == null)
        {
            return ConstVector.computedMissing();
        }
        DataTableMeta meta = run.ctx().getTable().getMetaData();
        Object value = switch (key)
        {
        case "dataset_name" -> meta.getName();
        case "dataset_label" -> meta.getLabel();
        case "dataset_size" -> meta.getMetaData("dataset_size");
        // The provider keys are capitalised (DataTableMetaSupport); the rule spelling is
        // snake_case like every other accessor key (PLAN-provider-encoding-metadata, E9).
        case "encoding" -> meta.getMetaData("Encoding");
        case "encoding_source" -> meta.getMetaData("EncodingSource");
        // Two keys, one value (the source-URI basename): dataset_location is the corpus spelling,
        // filename the intuitive alias. Both resolve identically.
        case "dataset_location", "filename" -> fileNameFromUri(meta.getTableURI());
        default -> meta.getMetaData(key);
        };
        // NF §1: a key the table does not carry is the computed missing
        return value == null ? ConstVector.computedMissing() : ConstVector.of(value);
    }


    /**
     * {@code cross_dataset_variable_metadata(name, domain=)} — per variable, one metadata attribute
     * ({@code label}, {@code data_type}, {@code length}, {@code format}) of the same-named variable
     * in another dataset: the named {@code domain}, or with {@code domain="*"} the first
     * <b>SDTM</b> dataset of the study (shortest name first, then alphabetical) that carries it,
     * the dataset under evaluation excluded by its <b>name</b>.
     *
     * <p>
     * ⭐ <b>{@code "*"} means the SDTM originals of an analysis dataset</b>
     * ({@code PLAN-engine-gap-adam-products-codelists-domain-wildcard} EGA-D1 / D2, EG-CG-AR8-1): a
     * member named {@code AD…} / {@code AX…} is no carrier, and a dataset under evaluation that is
     * no ADaM dataset ({@code AD…}) has no original, so every variable answers missing. Before, the
     * name order alone stood for "SDTM": an ADaM-only study compared one ADaM dataset with another
     * (a false {@code CDISC-AD0002}). The keys {@code label_values} / {@code data_type_values}
     * answer, per variable, the distinct values over <b>every</b> carrier (EGA-D3) — the copy
     * matches its source, whichever SDTM dataset that was. ⚠ The inline
     * {@code var_*(…, "DATA", dataset="*")} read keeps every dataset (EGA-D18).
     * </p>
     *
     * <p>
     * ⭐ <b>The per-variable shape (D-W4b-1).</b> The answer is ONE value for the dataset — the
     * whole per-variable map, a {@link VariableMetadataResult} — carried in a {@code ConstVector}
     * exactly as wave 0 carries a list (option 2). The per-variable loop projects it onto the
     * variable cursor ({@code RuleRunner.projectVariablesForColumn}) and the broadcast fold
     * declines it ({@code BroadcastFold.operationRefsSafe}), so a rule comparing
     * {@code var_label("DATA") != $x} routes per variable exactly as the retired operation's value
     * did — computed once per execution, not once per variable.
     * </p>
     *
     * <p>
     * A concrete {@code domain} the study does not supply answers the missing value — the retired
     * operation's own MISSING codomain for an absent target (Q17-a); {@code "*"} never does.
     * </p>
     *
     * @param run
     *            the evaluation run
     * @param args
     *            the static {@code name} and {@code domain}
     * @return the broadcast per-variable map, or the missing value
     */
    public static Vector crossDatasetVariableMetadata(EvalRun run, List<Vector> args)
    {
        String field = ListFunctionSupport.staticString(args.get(0), run.rowCount());
        String domain = ListFunctionSupport.staticString(args.get(1), run.rowCount());
        IDataTable table = run.ctx().getTable();
        DatasetResolver resolver = run.ctx().getDatasetResolver();
        // the dataset name resolves as every dataset-name position does (PLAN-split-supp-
        // resolution D4 (a), D6): `--` through the one helper, presence through the seam — a split
        // domain and a split SUPP / SQAP family are present, as read_value(domain=) reads them
        String source = DatasetIdentity.resolveDatasetWildcard(domain, table);
        if (source == null || (!ALL_DATASETS.equals(source)
                && !SplitDomainResolution.isPresentAsDomain(resolver, source)))
        {
            return ConstVector.computedMissing();
        }
        return ConstVector.of(
                VariableMetadataResult.build(resolver, source, field, table.getMetaData().getName(),
                        VariableMetadataResult.CarrierScope.SDTM_FOR_ANALYSIS));
    }


    /**
     * {@code variable_count(…)} — three forms, the first two mutually exclusive (a load error when
     * both are given, D-W4b-4):
     * <ul>
     * <li>{@code variable_count(name_pattern="^.+FL$")} — the columns of this dataset whose names
     * match (case-insensitive, full match; CIT §1);</li>
     * <li>{@code variable_count("--LNKGRP")} — study-wide: the datasets of the inventory whose
     * resolved template column exists, each split family counted once (by its data-driven unsplit
     * name). ⛔ A resolver that cannot enumerate the study is loud (D-W4b-5);</li>
     * <li>{@code variable_count()} — this dataset's column count.</li>
     * </ul>
     *
     * @param run
     *            the evaluation run
     * @param args
     *            the static {@code name} and {@code name_pattern}
     * @return the broadcast {@code Long}
     */
    public static Vector variableCount(EvalRun run, List<Vector> args)
    {
        String template = ListFunctionSupport.staticString(args.get(0), run.rowCount(),
                VARIABLE_COUNT, NAME_PARAMETER);
        String pattern = ListFunctionSupport.staticString(args.get(1), run.rowCount());
        IDataTable table = run.ctx().getTable();
        if (pattern != null)
        {
            return ConstVector.of(countByPattern(compile(pattern), table));
        }
        if (template == null)
        {
            return ConstVector.of((long) table.getMetaData().getColumnCount());
        }
        DatasetResolver.WithInventory inventory = ListFunctionSupport.inventory(run,
                VARIABLE_COUNT);
        return ConstVector.of(countAcrossInventory(template, inventory));
    }


    /**
     * {@code column_series_metadata(name, name_pattern=, min_length=)} — E7, numbered column-series
     * completeness / continuation ({@code COVAL1..n}). The members are the columns whose names
     * match {@code name_pattern} (by their trailing integer), plus the optional un-numbered base
     * column {@code name} as suffix 0; {@code true} ("series incomplete", the check fires) when the
     * present suffixes are not contiguous from lowest to highest, or when {@code min_length} is set
     * and a non-terminal member declares a length below it; {@code false} with fewer than two
     * members.
     *
     * @param run
     *            the evaluation run
     * @param args
     *            the static {@code name}, {@code name_pattern} and {@code min_length}
     * @return the broadcast {@code Boolean}
     */
    public static Vector columnSeriesMetadata(EvalRun run, List<Vector> args)
    {
        String base = ListFunctionSupport.staticString(args.get(0), run.rowCount());
        Pattern compiled = compile(java.util.Objects.requireNonNull(
                ListFunctionSupport.staticString(args.get(1), run.rowCount()),
                "column_series_metadata: name_pattern is required"));
        Integer minLength = staticInteger(args.get(2), run.rowCount());
        DataTableMeta meta = run.ctx().getTable().getMetaData();
        int colCount = meta.getColumnCount();
        // suffix -> declared length, keyed by the parsed trailing integer of each matched member.
        Map<Integer, Integer> lengthBySuffix = new TreeMap<>();
        for (int c = 0; c < colCount; c++)
        {
            DataTableColumnMeta colMeta = meta.getColumn(c);
            String name = colMeta.getName();
            Integer suffix = null;
            // The un-numbered base is a column name too: matched ignoring letter case, like the
            // name_pattern members (CIT §1) — a lowercase coval is the base of coval1 / coval2.
            if (base != null && base.equalsIgnoreCase(name))
            {
                suffix = 0;
            }
            else if (compiled.matcher(name).matches())
            {
                suffix = trailingInteger(name);
            }
            if (suffix != null)
            {
                lengthBySuffix.putIfAbsent(suffix, colMeta.getLength());
            }
        }
        return ConstVector.of(seriesIncomplete(lengthBySuffix, minLength));
    }


    /**
     * The column-name regex of {@code name_pattern}: case-insensitive on every surface (owner
     * ruling 2026-09-28, CIT §1). The compile seam has already refused an invalid one at load. One
     * definition for every {@code name_pattern} surface: it delegates to {@link RowMax#compile}, so
     * the column-name functions and {@code row_max} cannot drift apart.
     *
     * @param pattern
     *            the regex
     * @return the compiled pattern
     */
    public static Pattern compile(String pattern)
    {
        return RowMax.compile(pattern);
    }


    private static boolean seriesIncomplete(Map<Integer, Integer> lengthBySuffix,
            @Nullable Integer minLength)
    {
        if (lengthBySuffix.size() < 2)
        {
            return false;
        }
        List<Integer> suffixes = List.copyOf(lengthBySuffix.keySet());
        int lo = suffixes.get(0);
        int hi = suffixes.get(suffixes.size() - 1);
        // Gap detection: the contiguous run [lo..hi] must be fully present.
        if (hi - lo + 1 != lengthBySuffix.size())
        {
            return true;
        }
        // Continuation length: every non-terminal member must reach min_length (when specified).
        if (minLength != null)
        {
            for (Map.Entry<Integer, Integer> e : lengthBySuffix.entrySet())
            {
                if (e.getKey() != hi && e.getValue() < minLength)
                {
                    return true;
                }
            }
        }
        return false;
    }


    private static long countByPattern(Pattern compiled, IDataTable table)
    {
        DataTableMeta meta = table.getMetaData();
        int n = meta.getColumnCount();
        long count = 0;
        for (int i = 0; i < n; i++)
        {
            if (compiled.matcher(meta.getColumn(i).getName()).matches())
            {
                count++;
            }
        }
        return count;
    }


    /**
     * Counts the inventory datasets whose resolved {@code --} template column exists. A split
     * family counts once, keyed by its <em>data-driven</em> unsplit name
     * ({@link DatasetIdentity#unsplitNameFromData}, read from {@code DOMAIN} / {@code RDOMAIN}), so
     * a letter-suffix split like {@code FAAE} / {@code DOMAIN=FA} groups with {@code FACM}. The
     * dataset is resolved before its key is computed, because the key comes from the data — once
     * per run: the key, the {@code --} prefix and the column names are the member's recorded facts
     * ({@link InventoryMemberFacts}, MT-3), so a later count loads only members it could not
     * record. A member whose load throws propagates, as before (MT-4).
     */
    private static long countAcrossInventory(String template, DatasetResolver.WithInventory inv)
    {
        long count = 0;
        Set<String> seenKeys = new LinkedHashSet<>();
        InventoryMemberFacts.Memo memo = InventoryMemberFacts.memo(inv);
        for (String dsName : inv.availableDatasets())
        {
            InventoryMemberFacts.Facts facts = memo.recorded(dsName);
            IDataTable ds = null;
            if (facts == null)
            {
                ds = inv.resolve(dsName);
                if (ds == null)
                {
                    continue;
                }
                facts = memo.record(dsName, ds);
            }
            if (facts != null)
            {
                if (seenKeys.add(facts.unsplitName()) && facts.hasColumn(DatasetIdentity
                        .resolveTemplateWithPrefix(template, facts.wildcardPrefix())))
                {
                    count++;
                }
                continue;
            }
            // the memo is off (InventoryMemberFacts' test seam) or a fact read threw: the table
            // read as before
            if (ds == null || !seenKeys.add(DatasetIdentity.unsplitNameFromData(ds)))
            {
                continue;
            }
            String resolved = DatasetIdentity.resolveTemplate(template, ds);
            if (resolved != null && ds.getMetaData().getColumnIndex(resolved) >= 0)
            {
                count++;
            }
        }
        return count;
    }


    /**
     * The trailing run of ASCII digits in {@code name} as an {@code Integer}, or {@code null} when
     * the name has none ({@code COVAL1} → {@code 1}).
     */
    private static @Nullable Integer trailingInteger(String name)
    {
        int end = name.length();
        int i = end;
        // ASCII only (CJ-2 C19): Character.isDigit also takes Arabic-Indic / fullwidth digits,
        // which Integer.valueOf then parses
        while (i > 0 && name.charAt(i - 1) >= '0' && name.charAt(i - 1) <= '9')
        {
            i--;
        }
        if (i == end)
        {
            return null;
        }
        try
        {
            return Integer.valueOf(name.substring(i));
        }
        catch (NumberFormatException _)
        {
            return null;
        }
    }


    /** A static integer argument (an integer literal, guaranteed by the compile seam), or null. */
    private static @Nullable Integer staticInteger(@Nullable Vector arg, int rowCount)
    {
        TypedValue carried = Minus.operandValue(arg, rowCount);
        return carried != null && carried.missing() == null && carried.present() instanceof Number n
                ? n.intValue()
                : null;
    }


    /**
     * Last path segment of a dataset's source URI, percent-decoded, in original casing and
     * including the extension (e.g. {@code "ae.xpt"}); {@code null} when the URI is absent or
     * carries no usable path.
     */
    private static @Nullable String fileNameFromUri(@Nullable URI uri)
    {
        if (uri == null)
        {
            return null;
        }
        String path = uri.getPath();
        if (path == null || path.isEmpty())
        {
            path = uri.getSchemeSpecificPart();
        }
        if (path == null || path.isEmpty())
        {
            return null;
        }
        int slash = path.lastIndexOf('/');
        String name = slash >= 0 ? path.substring(slash + 1) : path;
        return name.isEmpty() ? null : name;
    }

}
