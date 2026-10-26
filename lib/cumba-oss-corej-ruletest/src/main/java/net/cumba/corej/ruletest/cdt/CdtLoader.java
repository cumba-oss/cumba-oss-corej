package net.cumba.corej.ruletest.cdt;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.cumba.datatable.impl.support.OverlayDataTable;
import net.cumba.datatable.provider.cdt.CdtColumn;
import net.cumba.datatable.provider.cdt.CdtDataset;
import net.cumba.datatable.provider.cdt.CdtParser;
import net.cumba.datatable.provider.cdt.CdtValues;
import net.cumba.datatable.values.MissingValue;

/**
 * Loader for <code>.cdt</code> (Cumba Data Table) test-data files. This class is a thin adapter
 * over {@link CdtParser} in {@code net.cumba.datatable.provider.cdt} that produces a mutable
 * {@link OverlayDataTable} and applies the ADaM class-name shortcuts needed by the rule-test
 * fixtures.
 *
 * <h2>File format</h2>
 *
 * <pre>
 * # Comments start with hash. Blank lines allowed anywhere.
 *
 * dataset NAME [class=CLASS] [label="LABEL"] [key=value ...]
 * col NAME [type=Char|Num|Date|Time|DateTime] [label="..."] [length=N] [format=FMT] [codelist=NAME]
 * col NAME ...
 * ---
 * VALUE | VALUE | VALUE
 * VALUE | VALUE | VALUE
 * </pre>
 *
 * <p>
 * A file may contain multiple dataset blocks separated by matching fence lines; use
 * {@link #parseAll(String, String)} to retrieve them all. {@link #loadResource(String)} and
 * {@link #parse(String, String)} keep the single-dataset behaviour and return the first dataset in
 * the file. (The filesystem-path forms had no caller outside this module's own tests and were
 * retired with PLAN-retire-dead-multi-match-lookup U8, 2026-09-25.)
 * </p>
 *
 * <h2>Class shortcuts</h2>
 *
 * <p>
 * On the <code>dataset</code> line the following shortcuts are expanded before being stored under
 * the {@code dataset_class} table-level metadata key:
 * </p>
 *
 * <ul>
 * <li><code>ADSL</code> → <code>SUBJECT LEVEL ANALYSIS DATASET</code></li>
 * <li><code>BDS</code> → <code>BASIC DATA STRUCTURE</code></li>
 * <li><code>OCCDS</code> → <code>OCCURRENCE DATA STRUCTURE</code></li>
 * <li><code>MD-BDS</code> → <code>MEDICAL DEVICE BASIC DATA STRUCTURE</code></li>
 * <li><code>MD-OCCDS</code> → <code>MEDICAL DEVICE OCCURRENCE DATA STRUCTURE</code></li>
 * </ul>
 *
 * <h2>ADaM structure / subclass shortcuts</h2>
 *
 * <p>
 * The <code>structure=</code> and <code>subclass=</code> dataset attributes declare the two ADaM
 * scope axes ({@code Scope.Data_Structures} / {@code Scope.Subclasses}) explicitly, stored under
 * the {@code dataset_structure} and {@code dataset_subclass} table-level metadata keys:
 * </p>
 *
 * <ul>
 * <li><code>structure=</code>: <code>ADSL</code>, <code>BDS</code>, <code>OCCDS</code>,
 * <code>OTHER</code> → the four data-structure tokens; <code>MD-BDS</code>, <code>MD-OCCDS</code> →
 * the two medical-device ones (G-300's note: the dataset line's class shortcuts already had
 * them)</li>
 * <li><code>subclass=</code>: <code>AE</code> → <code>ADVERSE EVENT</code>, <code>TTE</code> →
 * <code>TIME-TO-EVENT</code>, <code>MD-TTE</code> → <code>MEDICAL DEVICE TIME-TO-EVENT</code>,
 * <code>NCA</code> → <code>NON-COMPARTMENTAL ANALYSIS</code>, <code>POPPK</code> →
 * <code>POPULATION PHARMACOKINETIC ANALYSIS</code></li>
 * </ul>
 *
 * <p>
 * A scenario that declares neither gets both values <em>detected</em> from its columns
 * ({@code AdamDataStructureDetector} / {@code AdamSubclassDetector}), so a fixture cannot satisfy a
 * structure- or subclass-scoped rule by omission. Declaring one adds the <b>declared</b> tier — the
 * scenario's stand-in for a Define-XML <code>def:Class</code> / <code>def:SubClass</code>
 * declaration — and it obeys the engine's precedence, not the loader's: <b>since Fix #154 a
 * recognised declaration overrides the columns</b> ({@code corej.defineFirst} defaults to
 * {@code true}), and <code>-Dcorej.defineFirst=false</code> restores the old order, where the
 * column heuristic decides and the declaration only fills in when the heuristic yields
 * {@code ADAM OTHER} / no subclass.
 * </p>
 *
 * <h2>Source URI</h2>
 *
 * <p>
 * The <code>uri=</code> dataset attribute declares the dataset's <b>source location</b>, i.e. what
 * {@code getMetaData().getTableURI()} answers — the input of the
 * {@code extract_metadata("dataset_location")} / {@code ("filename")} accessors, which read the URI
 * and not the table-metadata map. Without it a <code>.cdt</code> table has no URI (an
 * {@link OverlayDataTable#empty(String, String, int)} table sets name / label / row count and
 * nothing else), so those accessors resolve to {@code null} and a file-name rule can never fire.
 * The value must be a syntactically valid {@link URI}; the attribute is <em>also</em> kept in the
 * table-metadata map so a scenario round-trips through {@code CdtWriter} unchanged.
 * </p>
 *
 * <p>
 * This loader stores the raw (shortcut-expanded) value and judges nothing: an unrecognised value is
 * stored verbatim, and the detectors then fold it to "not a data structure / subclass" and let the
 * heuristic decide alone — a bogus token is <em>ignored</em>, it does not become a declaration the
 * scope gate rejects. Consumers are {@code AbstractRuleTestSuitesFactory}'s scenario pre-gate and,
 * via {@code ScenarioDeclaredScopeProvider}, {@code RuleRunner}'s runtime gate; see
 * {@code README-CDT.md} in the suites module for the end-to-end contract.
 * </p>
 */
public final class CdtLoader
{

    /** The provider-side decode-charset table-meta keys (DataTableMetaSupport). */
    private static final String ENCODING_KEY = "Encoding";

    private static final String ENCODING_SOURCE_KEY = "EncodingSource";

    private static final Map<String, String> CLASS_SHORTCUTS = Map.of("ADSL",
            "SUBJECT LEVEL ANALYSIS DATASET", "BDS", "BASIC DATA STRUCTURE", "OCCDS",
            "OCCURRENCE DATA STRUCTURE", "MD-BDS", "MEDICAL DEVICE BASIC DATA STRUCTURE",
            "MD-OCCDS", "MEDICAL DEVICE OCCURRENCE DATA STRUCTURE");

    /**
     * {@code Scope.Data_Structures} shortcuts for the {@code structure=} dataset attribute — the
     * {@code AdamDataStructureDetector} tokens, the two medical-device ones included. An
     * unrecognised value passes through verbatim, so a scenario may declare a full token spelled
     * out; a value that is not a structure token is later folded away by the detector and the
     * column heuristic decides alone. Keys are matched exactly, like {@link #CLASS_SHORTCUTS}.
     */
    private static final Map<String, String> STRUCTURE_SHORTCUTS = Map.of("ADSL",
            "SUBJECT LEVEL ANALYSIS DATASET", "BDS", "BASIC DATA STRUCTURE", "OCCDS",
            "OCCURRENCE DATA STRUCTURE", "OTHER", "ADAM OTHER", "MD-BDS",
            "MEDICAL DEVICE BASIC DATA STRUCTURE", "MD-OCCDS",
            "MEDICAL DEVICE OCCURRENCE DATA STRUCTURE");

    /**
     * {@code Scope.Subclasses} shortcuts for the {@code subclass=} dataset attribute — the five
     * {@code AdamSubclassDetector} tokens. Same pass-through rule as {@link #STRUCTURE_SHORTCUTS}.
     */
    private static final Map<String, String> SUBCLASS_SHORTCUTS = Map.of("AE", "ADVERSE EVENT",
            "TTE", "TIME-TO-EVENT", "MD-TTE", "MEDICAL DEVICE TIME-TO-EVENT", "NCA",
            "NON-COMPARTMENTAL ANALYSIS", "POPPK", "POPULATION PHARMACOKINETIC ANALYSIS");

    private CdtLoader()
    {
    }


    /**
     * Reads a {@code .cdt} classpath resource (UTF-8, via the context class loader, else this
     * class's loader) and returns its first dataset, as {@link #parse(String, String)} does.
     *
     * @param aResourcePath
     *            the classpath resource path, also used as the source name in error messages
     * @return the first dataset of the resource
     * @throws IOException
     *             if the resource is not on the classpath or cannot be read
     * @throws CdtParseException
     *             if the content is empty or malformed
     */
    public static OverlayDataTable loadResource(String aResourcePath) throws IOException
    {
        return parse(readResource(aResourcePath), aResourcePath);
    }


    /**
     * Parses {@code .cdt} content and returns its first dataset as a mutable table, with the class
     * shortcuts expanded.
     *
     * @param aContent
     *            the file content
     * @param aSourceName
     *            the name used in parse-error messages
     * @return the first dataset of the content
     * @throws CdtParseException
     *             if the content is empty or malformed
     */
    public static OverlayDataTable parse(String aContent, String aSourceName)
    {
        List<CdtDataset> all = parseDatasets(aContent, aSourceName);
        return buildTable(all.get(0));
    }


    /**
     * Parse all datasets from the given file content string.
     */
    public static List<OverlayDataTable> parseAll(String aContent, String aSourceName)
    {
        List<CdtDataset> all = parseDatasets(aContent, aSourceName);
        List<OverlayDataTable> out = new ArrayList<>(all.size());
        for (CdtDataset ds : all)
        {
            out.add(buildTable(ds));
        }
        return out;
    }

    // ---- internals -----------------------------------------------------------------


    private static List<CdtDataset> parseDatasets(String aContent, String aSourceName)
    {
        try
        {
            return CdtParser.parseAll(aContent, aSourceName);
        }
        catch (net.cumba.datatable.provider.cdt.CdtParseException ex)
        {
            // Throwable.getMessage() is @Nullable; CdtParseException requires a non-null
            // message, so fall back to the cause's string form when the message is absent.
            throw new CdtParseException(
                    Objects.requireNonNullElseGet(ex.getMessage(), ex::toString), ex);
        }
    }


    private static String readResource(String aResourcePath) throws IOException
    {
        ClassLoader cl = Thread.currentThread().getContextClassLoader();
        if (cl == null)
        {
            cl = CdtLoader.class.getClassLoader();
        }
        try (InputStream in = cl.getResourceAsStream(aResourcePath))
        {
            if (in == null)
            {
                throw new IOException("CDT resource not found on classpath: " + aResourcePath);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }


    private static OverlayDataTable buildTable(CdtDataset aDs)
    {
        try
        {
            return buildTableUnchecked(aDs);
        }
        catch (net.cumba.datatable.provider.cdt.CdtParseException ex)
        {
            // Throwable.getMessage() is @Nullable; CdtParseException requires a non-null
            // message, so fall back to the cause's string form when the message is absent.
            throw new CdtParseException(
                    Objects.requireNonNullElseGet(ex.getMessage(), ex::toString), ex);
        }
    }


    /**
     * Parse the {@code uri=} dataset attribute. A malformed value is an authoring error, reported
     * with the dataset name rather than swallowed — a silently dropped URI would turn a
     * {@code dataset_location} scenario into one that passes while exercising nothing.
     */
    private static URI parseUri(String aValue, String aDatasetName)
    {
        try
        {
            return new URI(aValue);
        }
        catch (URISyntaxException ex)
        {
            throw new CdtParseException(
                    "dataset " + aDatasetName + ": invalid uri=" + aValue + " — " + ex.getReason(),
                    ex);
        }
    }


    private static OverlayDataTable buildTableUnchecked(CdtDataset aDs)
    {
        String label = aDs.getLabel() != null ? aDs.getLabel() : aDs.getName();
        OverlayDataTable table = OverlayDataTable.empty(aDs.getName(), label,
                aDs.getDataRows().size());

        List<CdtColumn> columns = aDs.getColumns();
        for (CdtColumn col : columns)
        {
            table.addColumn(col.getName(), CdtValues.toDataValueType(col.getType()),
                    col.getLabel() != null ? col.getLabel() : col.getName());
            if (col.getLength() != null)
            {
                table.setColumnLength(col.getName(), col.getLength());
            }
            if (col.getFormat() != null)
            {
                table.setColumnFormat(col.getName(), col.getFormat());
            }
            if (col.getCodelist() != null)
            {
                // Table-level metadata key scoped to the column — kept for
                // compatibility with existing rule-engine consumers.
                table.setTableMetaData(col.getName() + ".codelist", col.getCodelist());
            }
        }

        String className = aDs.getAttrs().get("class");
        if (className != null)
        {
            String expanded = CLASS_SHORTCUTS.getOrDefault(className, className);
            table.setTableMetaData("dataset_class", expanded);
        }
        String structure = aDs.getAttrs().get("structure");
        if (structure != null)
        {
            table.setTableMetaData("dataset_structure",
                    STRUCTURE_SHORTCUTS.getOrDefault(structure, structure));
        }
        String subclass = aDs.getAttrs().get("subclass");
        if (subclass != null)
        {
            table.setTableMetaData("dataset_subclass",
                    SUBCLASS_SHORTCUTS.getOrDefault(subclass, subclass));
        }
        // The source location. Deliberately NOT excluded from the generic attribute loop below:
        // CdtWriter emits table-metadata keys but not the URI, so keeping the raw string in the
        // map is what lets a scenario round-trip. Nothing reads the "uri" metadata key itself —
        // extract_metadata("dataset_location") reads getTableURI().
        String uri = aDs.getAttrs().get("uri");
        if (uri != null)
        {
            table.setTableURI(parseUri(uri, aDs.getName()));
        }
        // The decode charset (PLAN-provider-encoding-metadata, E7), exactly as the provider-side
        // CdtTableBuilder answers it, so a scenario and a real .cdt agree: a .cdt is UTF-8 by the
        // format, but a declared Encoding attribute wins — how a scenario simulates another
        // format's decode (a latin1 XPT) — with its declared source, else DECLARED. The two keys
        // are one unit: a source declared without an encoding is dropped. Rules read them as
        // extract_metadata("encoding") / ("encoding_source").
        String declaredEncoding = aDs.getAttrs().get(ENCODING_KEY);
        if (declaredEncoding != null)
        {
            String declaredSource = aDs.getAttrs().get(ENCODING_SOURCE_KEY);
            table.setTableMetaData(ENCODING_KEY, declaredEncoding);
            table.setTableMetaData(ENCODING_SOURCE_KEY,
                    declaredSource != null ? declaredSource : "DECLARED");
        }
        else
        {
            table.setTableMetaData(ENCODING_KEY, StandardCharsets.UTF_8.name());
            table.setTableMetaData(ENCODING_SOURCE_KEY, "FORMAT");
        }
        for (Map.Entry<String, String> e : aDs.getAttrs().entrySet())
        {
            if ("class".equals(e.getKey()) || "structure".equals(e.getKey())
                    || "subclass".equals(e.getKey()) || ENCODING_KEY.equals(e.getKey())
                    || ENCODING_SOURCE_KEY.equals(e.getKey()))
            {
                continue;
            }
            table.setTableMetaData(e.getKey(), e.getValue());
        }

        List<List<String>> rows = aDs.getDataRows();
        for (int r = 0; r < rows.size(); r++)
        {
            List<String> row = rows.get(r);
            for (int c = 0; c < columns.size(); c++)
            {
                Object value = CdtValues.parseValue(row.get(c), columns.get(c).getType());
                // A missing cell is left unset: OverlayDataTable already answers an unset cell
                // with DataValueMissing, so writing an override would add nothing.
                // CdtValues.parseValue spells a missing cell per the column's storage type, so
                // both spellings have to be filtered here. Skipping the MissingValue keeps this
                // loader's raw getValue() answering null for a blank NUMERIC cell exactly as
                // before; changing that would move IDataTable.hashCodeAt for 313 blank numeric
                // cells across 215 rule-test fixtures.
                //
                // ⚠ The CHARACTER half changed when this module was split out of the coreJ
                // monorepo onto the full net.cumba.datatable.provider.cdt. That CdtValues answers
                // "" rather than null for a blank char cell — the project-wide contract, shared
                // with the CSV / SAS7BDAT / XPT / DSJ providers, that an empty string IS a
                // character column's missing value. So a blank char cell is no longer filtered
                // out here: it is set, as "". The null branch below is retained because
                // parseValue's signature still permits null.
                // ⭐⭐ Only PLAIN MissingValue.MIS is filtered, not every MissingValue
                // (PLAN-cdt-char-missing-contract §1c.1, 2026-09-17). MIS is the only flavour a
                // BLANK cell can yield — `missingFor(NUM)` returns it, and the bare `.` sentinel
                // resolves to it — so filtering exactly MIS preserves the 313-blank-numeric-cell
                // hashCodeAt behaviour the paragraph above protects, to the cell.
                //
                // ⚠ The other 27 SAS forms (`._`, `.A`…`.Z`) can ONLY arrive from an explicitly
                // authored sentinel; no blank produces them. Filtering them too collapsed all 28
                // flavours to one on the corpus path — the loader every rule-test fixture
                // actually travels — so `.A` and `.` were indistinguishable here even though the
                // provider told them apart. Worse, a `.A` on a NUM column used to be a loud
                // CdtParseException and would have become a SILENT unset cell. They are set.
                // ⭐ A special missing goes through the ORDINARY setValue path, like every other
                // cell (PLAN-cdt-char-missing-contract phase 6, 2026-09-18). It used to need
                // setDataValue: OverlayDataTable.setValue stores the raw object and the overlay
                // wraps it with DataValueSupport.getAsDataValue(val, columnType), which resolved
                // the type switch BEFORE its `instanceof MissingValue` branch, so on a CHAR column
                // the STRING arm won and produced the literal string ".A" — not missing.
                // ⛔ That root cause is now FIXED in DataValueSupport (the null and MissingValue
                // checks are resolved above the switch), and the local workaround here is removed
                // ON PURPOSE: with it in place these fixtures would keep answering correctly even
                // if the hoist were reverted, and nothing would red. This loader now proves the
                // hoist rather than compensating for it, and it agrees with the provider's own
                // AbstractDataBuffer.createDataValue, which has always tested `instanceof
                // MissingValue` before its type switch.
                if (value instanceof MissingValue mv)
                {
                    if (mv != MissingValue.MIS)
                    {
                        table.setValue(r, columns.get(c).getName(), mv);
                    }
                }
                else if (value != null)
                {
                    table.setValue(r, columns.get(c).getName(), value);
                }
            }
        }

        return table;
    }

    /**
     * Compatibility alias for {@link net.cumba.datatable.provider.cdt.CdtParseException}. Preserved
     * so existing test code referring to {@code CdtLoader.CdtParseException} keeps compiling. New
     * code should use {@link net.cumba.datatable.provider.cdt.CdtParseException} directly.
     */
    public static final class CdtParseException
            extends net.cumba.datatable.provider.cdt.CdtParseException
    {

        private static final long serialVersionUID = 1L;

        /**
         * Creates the exception.
         *
         * @param aMessage
         *            the parse error
         * @param aCause
         *            the underlying failure (the provider's own parse exception, or a malformed
         *            {@code uri=} value)
         */
        public CdtParseException(String aMessage, Throwable aCause)
        {
            super(aMessage, aCause);
        }
    }
}
