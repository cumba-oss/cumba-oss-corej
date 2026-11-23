package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;

/**
 * Per-variable metadata result of the {@code cross_dataset_variable_metadata(name, domain=)}
 * function ({@link ScalarMetadataFunctions}; an operation until wave 4b), which carries it as its
 * one dataset-level value (D-W4b-1), and the builder behind the {@code var_*(…, dataset=)}
 * accessors.
 * <p>
 * Where a per-row compiled binding resolves per row, this resolves per-variable. A
 * {@code $variable} holding a {@code VariableMetadataResult} is variable-level: constant across
 * rows but varying per column.
 * {@link net.cumba.corej.core.expr.eval.BroadcastFold#operationRefsSafe
 * BroadcastFold.operationRefsSafe} enforces that at runtime — such a reference is broadcast-safe
 * only on the per-variable loop, which projects it onto the per-column cursor.
 * <p>
 * The map keys are variable names (e.g., "ITTFL", "TRTDUR"), and values are the requested metadata
 * field (e.g., the ADSL label for that variable) — a string, or for a {@code _values} field
 * ({@link #LIST_FIELDS}) the list of the distinct values over every carrier.
 */
public final class VariableMetadataResult
{

    /**
     * {@code PLAN-engine-gap-adam-products-codelists-domain-wildcard} EGA-D3: the list-valued
     * fields — per variable, the distinct non-blank {@code label} / {@code data_type} over
     * <b>every</b> carrying dataset, in visiting order (the {@code _values} convention of
     * {@code library_variable_label_values}); a variable with no such value has no entry. A
     * concrete dataset answers a one-element list.
     */
    public static final Set<String> LIST_FIELDS = Set.of("label_values", "data_type_values");

    /**
     * Which datasets a {@code "*"} read visits (EGA-D18): {@link #ALL} — every inventory member but
     * the dataset under evaluation (the inline {@code var_*(…, dataset="*")} read, unchanged);
     * {@link #SDTM_FOR_ANALYSIS} — {@code cross_dataset_variable_metadata}'s own scope: only the
     * SDTM originals of an analysis dataset (EGA-D1 / D2).
     */
    public enum CarrierScope
    {
        /** Every inventory member, the primary excluded by name. */
        ALL,
        /**
         * The members that are no analysis dataset (a name beginning {@code AD} or {@code AX}), and
         * only when the primary is an analysis dataset ({@code AD…}); else nothing.
         */
        SDTM_FOR_ANALYSIS
    }

    /**
     * Keyed IGNORING letter case ({@code PLAN-qualified-name-uniformity-review} N14, register
     * {@code CIT §1}): a variable name matches a column name whatever its case, as every other
     * column lookup does — the {@code var_*(…, dataset=)} read used to miss a lower-case {@code s}
     * that the bare {@code var_type("S", "DATA")} found. The first spelling of a name wins, which
     * keeps {@link #buildFromAllDatasets}' first-match order across case variants.
     */
    private final Map<String, Object> variableToValue;

    /** The attribute this map carries ({@code label}, {@code length}, …), or null when unknown. */
    private final @Nullable String metadataField;

    /**
     * A result with no known attribute; see {@link #VariableMetadataResult(Map, String)}.
     *
     * @param variableToValue
     *            variable name to value; {@code null} reads as empty
     */
    public VariableMetadataResult(Map<String, ?> variableToValue)
    {
        this(variableToValue, null);
    }


    /**
     * A per-variable metadata map, keyed ignoring letter case; when two entries differ only in case
     * the first one wins.
     *
     * @param variableToValue
     *            variable name to value; {@code null} reads as empty
     * @param metadataField
     *            the attribute the values are ({@code label}, {@code length}, …), or {@code null}
     *            when unknown
     */
    public VariableMetadataResult(Map<String, ?> variableToValue, @Nullable String metadataField)
    {
        this.metadataField = metadataField;
        Map<String, Object> byName = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        if (variableToValue != null)
        {
            variableToValue.forEach(byName::putIfAbsent);
        }
        this.variableToValue = byName;
    }


    /**
     * Returns the metadata value for the given variable name, matched ignoring case — a
     * {@code String}, or an unmodifiable {@code List<String>} for a {@link #LIST_FIELDS} field — or
     * {@code null} if the variable is not present in the source dataset.
     */
    public @Nullable Object getForVariable(@Nullable String variableName)
    {
        return variableName == null ? null : variableToValue.get(variableName);
    }


    /**
     * The reported value for a variable this map does not carry
     * ({@code PLAN-output-variable-null-key-provenance} §2.1): the typed default of the attribute
     * the map was built for — {@code MissingValue.MIS} for {@code length}, {@code ""} for the
     * string attributes — through the one type source, {@link OutputEntryKind}.
     */
    public String defaultValue()
    {
        if (metadataField != null && LIST_FIELDS.contains(metadataField))
        {
            return OutputEntryKind.LIST.defaultValue();
        }
        return OutputEntryKind.of("variable_" + (metadataField == null ? "label" : metadataField))
                .defaultValue();
    }


    /**
     * Builds a {@code VariableMetadataResult} from a dataset's column metadata.
     *
     * @param resolver
     *            the dataset resolver
     * @param domainName
     *            the target dataset name (e.g., "ADSL"), or {@code "*"} to scan all datasets
     * @param metadataField
     *            the metadata field to extract: "label", "data_type", "length", "format"
     * @param primaryDatasetName
     *            the dataset currently under validation; for the {@code "*"} wildcard scan it is
     *            excluded so a variable is never compared against its own label. Ignored for a
     *            concrete {@code domainName}. {@code null} disables the exclusion.
     * @return the result, or an empty result if the dataset is not available
     */
    public static VariableMetadataResult build(DatasetResolver resolver,
            @Nullable String domainName, @Nullable String metadataField,
            @Nullable String primaryDatasetName)
    {
        return build(resolver, domainName, metadataField, primaryDatasetName, CarrierScope.ALL);
    }


    /**
     * {@link #build(DatasetResolver, String, String, String)} with the {@code "*"} scan's carrier
     * scope (EGA-D18); a concrete {@code domainName} ignores it.
     *
     * @param scope
     *            which datasets the {@code "*"} scan visits
     */
    public static VariableMetadataResult build(DatasetResolver resolver,
            @Nullable String domainName, @Nullable String metadataField,
            @Nullable String primaryDatasetName, CarrierScope scope)
    {
        if (resolver == null || domainName == null)
        {
            return new VariableMetadataResult(Map.of(), metadataField);
        }

        // Wildcard domain: search all available datasets for each variable
        if ("*".equals(domainName))
        {
            return buildFromAllDatasets(resolver, metadataField, primaryDatasetName, scope);
        }

        // T1 of PLAN-merged-evaluation-table: the one dataset-name resolution (case-insensitive)
        // — through the seam since PLAN-split-supp-resolution (D4 (a), Fix #358 D7: every reader
        // widens): a split domain answers its union's metadata, a split SUPP / SQAP family its
        // members' union; an un-unionable split is the reader's ERROR, as read_value's is
        net.cumba.datatable.IDataTable table = SplitDomainResolution.resolveTableOrThrow(resolver,
                domainName, null);
        if (table == null)
        {
            return new VariableMetadataResult(Map.of(), metadataField);
        }
        return buildFromTable(table, metadataField);
    }


    /**
     * Builds a result by searching all available datasets. For each variable, the first dataset
     * that contains it provides the metadata value. This supports rules that compare ADaM variables
     * against their SDTM originals without knowing the specific source domain.
     * <p>
     * Datasets are visited shortest-name-first, then alphabetically. SDTM domain names (e.g.
     * {@code AE}, {@code VS}, {@code DM}) are shorter than their ADaM counterparts ({@code ADAE},
     * {@code ADVS}, {@code ADSL}), so this deterministic order makes the SDTM copy of a shared
     * variable win the "first match" over any ADaM dataset that also carries it. The
     * {@code primaryDatasetName} (the dataset under validation) is skipped so a variable is never
     * compared against its own label.
     * <p>
     * ⚠ The order alone did not make it "SDTM" (EG-CG-AR8-1): with no SDTM dataset carrying a
     * variable, another ADaM dataset's copy won; with two SDTM carriers, the shorter name. Under
     * {@link CarrierScope#SDTM_FOR_ANALYSIS} — {@code cross_dataset_variable_metadata}'s scope — a
     * member named {@code AD…} (ADaM Model 2.1 §4.1: analysis datasets are named {@code ADxxxxxx})
     * or {@code AX…} (ADaMIG 1.3 p. 8: non-ADaM analysis datasets) is no carrier (SDTMIG 3.4 p. 14:
     * {@code AD} and {@code AX} may not be custom domain codes), and a primary that is no analysis
     * dataset has no SDTM original: every variable answers missing (EGA-D2). The
     * {@link #LIST_FIELDS} collect every carrier's value instead of the first (EGA-D3).
     * </p>
     */
    private static VariableMetadataResult buildFromAllDatasets(DatasetResolver resolver,
            @Nullable String metadataField, @Nullable String primaryDatasetName, CarrierScope scope)
    {
        if (!(resolver instanceof DatasetResolver.WithInventory inventory))
        {
            return new VariableMetadataResult(Map.of(), metadataField);
        }
        boolean sdtmOnly = scope == CarrierScope.SDTM_FOR_ANALYSIS;
        if (sdtmOnly && (primaryDatasetName == null || !hasPrefix(primaryDatasetName, "AD")))
        {
            return new VariableMetadataResult(Map.of(), metadataField);
        }
        boolean list = metadataField != null && LIST_FIELDS.contains(metadataField);
        List<String> ordered = new ArrayList<>(inventory.availableDatasets());
        ordered.sort(
                Comparator.comparingInt(String::length).thenComparing(Comparator.naturalOrder()));
        Map<String, String> result = new LinkedHashMap<>();
        Map<String, Set<String>> all = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        InventoryMemberFacts.Memo memo = InventoryMemberFacts.memo(inventory);
        for (String dsName : ordered)
        {
            if (primaryDatasetName != null && primaryDatasetName.equalsIgnoreCase(dsName))
            {
                continue; // never compare a variable against its own dataset
            }
            if (sdtmOnly && isAnalysisDatasetName(dsName))
            {
                continue; // EGA-D1: an analysis dataset is no SDTM original
            }
            // MT-8 (PLAN-oss-corej-cli-memory-thrash): the member's recorded columns — a member
            // is loaded only to record them; a throw propagates (MT-4)
            for (net.cumba.datatable.DataTableColumnMeta colMeta : columnsOf(memo, inventory,
                    dsName))
            {
                String varName = colMeta.getName();
                if (list)
                {
                    String value = extractMetadataField(colMeta, singleField(metadataField));
                    if (isListValue(value))
                    {
                        all.computeIfAbsent(varName, _ -> new LinkedHashSet<>()).add(value);
                    }
                    continue;
                }
                if (result.containsKey(varName))
                {
                    continue; // first match wins (case variants: the constructor's putIfAbsent)
                }
                String value = extractMetadataField(colMeta, metadataField);
                if (value != null)
                {
                    result.put(varName, value);
                }
            }
        }
        if (list)
        {
            Map<String, List<String>> lists = new LinkedHashMap<>();
            all.forEach((name, values) -> lists.put(name, List.copyOf(values)));
            return new VariableMetadataResult(lists, metadataField);
        }
        return new VariableMetadataResult(result, metadataField);
    }


    /**
     * Whether a carrier's value joins a {@link #LIST_FIELDS} list (RV-P52T2 MED-1): a blank one
     * does not — a loaded string is right-trimmed, so a blank label arrives as {@code ""}, which
     * the single key answered as empty (D50); in the list it would make {@code [""]}, a non-empty
     * list, and a blank SDTM label would start to fire.
     */
    private static boolean isListValue(@Nullable String aValue)
    {
        return aValue != null && !aValue.isEmpty();
    }


    /**
     * Whether {@code aName} names an analysis dataset: ADaM ({@code AD…}) or non-ADaM
     * ({@code AX…}).
     */
    private static boolean isAnalysisDatasetName(String aName)
    {
        return hasPrefix(aName, "AD") || hasPrefix(aName, "AX");
    }


    private static boolean hasPrefix(String aName, String aPrefix)
    {
        return aName.trim().toUpperCase(Locale.ROOT).startsWith(aPrefix);
    }


    /**
     * The single field a {@link #LIST_FIELDS} field collects ({@code label_values} →
     * {@code label}).
     */
    private static @Nullable String singleField(@Nullable String aField)
    {
        return aField != null && aField.endsWith("_values")
                ? aField.substring(0, aField.length() - "_values".length())
                : aField;
    }


    /**
     * The column metadata of the inventory member {@code dsName}: its recorded facts
     * ({@link InventoryMemberFacts}), else the member is resolved (and recorded); empty when it
     * resolves to {@code null}.
     */
    private static List<net.cumba.datatable.DataTableColumnMeta> columnsOf(
            InventoryMemberFacts.Memo memo, DatasetResolver.WithInventory inventory, String dsName)
    {
        InventoryMemberFacts.Facts facts = memo.recorded(dsName);
        if (facts != null)
        {
            return facts.columns();
        }
        net.cumba.datatable.IDataTable table = inventory.resolve(dsName);
        if (table == null)
        {
            return List.of();
        }
        facts = memo.record(dsName, table);
        // the memo off (the test seam) or a fact read threw: the table's own columns, as before
        return facts != null ? facts.columns()
                : InventoryMemberFacts.columnsOf(table.getMetaData());
    }


    private static VariableMetadataResult buildFromTable(net.cumba.datatable.IDataTable table,
            @Nullable String metadataField)
    {
        net.cumba.datatable.DataTableMeta meta = table.getMetaData();
        int colCount = meta.getColumnCount();
        boolean list = metadataField != null && LIST_FIELDS.contains(metadataField);
        Map<String, Object> result = new LinkedHashMap<>();
        for (int c = 0; c < colCount; c++)
        {
            net.cumba.datatable.DataTableColumnMeta colMeta = meta.getColumn(c);
            String varName = colMeta.getName();
            String value = extractMetadataField(colMeta,
                    list ? singleField(metadataField) : metadataField);
            if (list ? isListValue(value) : value != null)
            {
                // EGA-D3: a concrete dataset answers a list field as a one-element list
                result.put(varName, list ? List.of(value) : value);
            }
        }
        return new VariableMetadataResult(result, metadataField);
    }


    private static @Nullable String extractMetadataField(
            net.cumba.datatable.DataTableColumnMeta colMeta, @Nullable String metadataField)
    {
        return switch (metadataField)
        {
        case "label" -> colMeta.getLabel();
        case "data_type" -> dataTypeString(colMeta);
        case "length" -> colMeta.getLength() > 0 ? String.valueOf(colMeta.getLength()) : null;
        case "format" -> colMeta.getDisplayFormat();
        case null, default -> null;
        };
    }


    private static @Nullable String dataTypeString(net.cumba.datatable.DataTableColumnMeta colMeta)
    {
        if (colMeta.getType() == null)
        {
            return null;
        }
        return colMeta.getType() == net.cumba.datatable.values.DataValueType.STRING ? "Char"
                : "Num";
    }


    @Override
    public String toString()
    {
        return "VariableMetadataResult[" + variableToValue.size() + " variables]";
    }

}
