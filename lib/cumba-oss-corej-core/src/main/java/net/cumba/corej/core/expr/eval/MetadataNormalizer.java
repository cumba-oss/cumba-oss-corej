package net.cumba.corej.core.expr.eval;

import java.util.Locale;

import org.jspecify.annotations.Nullable;

/**
 * Normalizes raw metadata attribute values to a canonical vocabulary so a comparison across levels
 * (DATA / DEFINE / LIBRARY) is meaningful (decision D5). Each {@link Normalization} mode is the
 * rule attached to a {@link MetadataAttribute}.
 *
 * <p>
 * All methods are pure. An empty (or whitespace-only) input normalizes to {@code null} (treated as
 * <em>missing</em> by the evaluator — decision D4); a non-empty value that does not match a known
 * token is returned trimmed but otherwise verbatim, so an unexpected vocabulary surfaces rather
 * than being silently mis-mapped.
 * </p>
 */
public final class MetadataNormalizer
{

    /** The per-attribute normalization rule. */
    public enum Normalization
    {

        /**
         * Returned trimmed at both ends, otherwise verbatim: the token-like attributes (names,
         * codelist and C-codes, classes, structures, origin types, dictionaries), which are matched
         * against vocabularies and lookups as tokens.
         */
        RAW,
        /**
         * Free text compared exactly (variable and dataset labels): RIGHT-trimmed only, so a
         * leading blank that reaches the engine stays a difference (rule round 2026-11-SA, lane
         * INT-1d: the owner's exact-label ruling of 2026-11-28 - before, a label went through
         * {@link #RAW}'s two-sided trim and a leading-blank label was never a difference). A
         * leading blank reaches it from sas7bdat, Dataset-JSON, Define-XML and .cdt; the XPT reader
         * trims labels at both ends on load (cumba-formats VariableXpt140 / DatasetHeaderXpt
         * trimAndPad), so none comes from XPT. A whitespace-only label is missing, as every empty
         * metadata value (D4).
         */
        TEXT,
        /**
         * Numeric-valued attribute (length, ordinal): trimmed string; the engine compares
         * numerically.
         */
        NUMERIC,
        /** Data type folded to {@code Char} / {@code Num}. */
        TYPE,
        /** Core folded to {@code Req} / {@code Exp} / {@code Perm}. */
        CORE,
        /** Mandatory folded to {@code Yes} / {@code No}. */
        MANDATORY,
        /** Role trimmed and title-cased. */
        ROLE,
        /**
         * Boolean folded to lower-case {@code true} / {@code false} so the accessor compares
         * correctly against a {@code true} / {@code false} literal (which stringifies to the same
         * lower-case token via {@code Boolean.toString}; see {@code Primitives.equalsTypedAware},
         * the equality anchor since D121 retired {@code ScalarSemantics.equalsNumericAware}). A
         * missing / unknown value normalizes to {@code null} (treated as missing — D4).
         */
        BOOLEAN
    }

    private MetadataNormalizer()
    {
    }


    /**
     * Normalizes {@code value} under {@code mode}. A null / empty / whitespace-only input yields
     * {@code null} (missing).
     */
    public static @Nullable String normalize(Normalization mode, @Nullable String value)
    {
        if (value == null)
        {
            return null;
        }
        String v = mode == Normalization.TEXT ? value.stripTrailing() : value.trim();
        if (v.isEmpty())
        {
            return null;
        }
        return switch (mode)
        {
        case RAW, TEXT, NUMERIC -> v;
        case TYPE -> normalizeType(v);
        case CORE -> normalizeCore(v);
        case MANDATORY -> normalizeMandatory(v);
        case ROLE -> titleCase(v);
        case BOOLEAN -> normalizeBoolean(v);
        };
    }


    private static @Nullable String normalizeBoolean(String v)
    {
        return switch (v.toLowerCase(Locale.ROOT))
        {
        case "true", "yes", "y", "1" -> "true";
        case "false", "no", "n", "0" -> "false";
        default -> null;
        };
    }


    /**
     * The DATA-level {@code Char} / {@code Num} fold of a column's loaded
     * {@link net.cumba.datatable.values.DataValueType} — the authoritative answer
     * {@code var_type("DATA")} gives, and the one the {@code all_numeric_variables} /
     * {@code all_character_variables} expansion sources must agree with.
     *
     * <p>
     * ⛔ <b>Not an overload of {@link #normalizeType(String)}, deliberately.</b> The two have
     * <em>opposite</em> null contracts: the string form ends {@code default -> v}, passing an
     * unknown vocabulary through and never returning null, whereas this one returns {@code null}
     * for every type that is neither character nor numeric. The string form also folds the ISO
     * date/time families to {@code Char}, which a loaded type cannot distinguish. Sharing one name
     * would invite a caller to assume one contract and get the other.
     * </p>
     *
     * <p>
     * ⚠ The {@code null} bucket is real and reachable: {@code MISSING} and {@code OTHER} fall into
     * it in every tree, and the internal {@code DataValueType} additionally has {@code COMPLEX} and
     * {@code VARIABLE}, which the published one does not. A column of such a type is in
     * {@code all_variables} but in <b>neither</b> type-filtered source — consistent with
     * {@code var_type("DATA")} answering missing for it.
     * </p>
     *
     * @param type
     *            the column's loaded data type, or {@code null} when unknown
     * @return {@code "Char"}, {@code "Num"}, or {@code null} for neither
     */
    public static @Nullable String charOrNum(
            net.cumba.datatable.values.@Nullable DataValueType type)
    {
        if (type == null)
        {
            return null;
        }
        return switch (type)
        {
        case STRING -> "Char";
        case LONG, DOUBLE, BOOLEAN -> "Num";
        default -> null;
        };
    }


    private static String normalizeType(String v)
    {
        return switch (v.toLowerCase(Locale.ROOT))
        {
        case "char", "text", "string" -> "Char";
        case "num", "integer", "float", "double", "decimal" -> "Num";
        // ISO-8601 date/time families are stored as character columns in CDISC tabulations
        // (Define-XML 2.1 §4.3.1, the data type table: every date / time type, intervalDatetime
        // included, is Char).
        case "date", "datetime", "time", "partialdate", "partialtime", "partialdatetime", "incompletedatetime", "durationdatetime", "intervaldatetime" -> "Char";
        default -> v;
        };
    }


    private static String normalizeCore(String v)
    {
        return switch (v.toLowerCase(Locale.ROOT))
        {
        case "req", "required" -> "Req";
        case "exp", "expected" -> "Exp";
        case "perm", "permissible" -> "Perm";
        default -> v;
        };
    }


    private static String normalizeMandatory(String v)
    {
        return switch (v.toLowerCase(Locale.ROOT))
        {
        case "yes", "y", "true" -> "Yes";
        case "no", "n", "false" -> "No";
        default -> v;
        };
    }


    /**
     * Capitalizes the first letter of each whitespace-separated word and lower-cases the rest,
     * collapsing runs of whitespace to a single space and trimming the ends. Implemented by a
     * character scan (not {@code String.split}, which Error Prone flags for surprising behavior).
     */
    private static String titleCase(String v)
    {
        StringBuilder sb = new StringBuilder(v.length());
        boolean atWordStart = true;
        boolean pendingSpace = false;
        for (int i = 0; i < v.length(); i++)
        {
            char c = v.charAt(i);
            if (Character.isWhitespace(c))
            {
                atWordStart = true;
                pendingSpace = sb.length() > 0;
                continue;
            }
            if (pendingSpace)
            {
                sb.append(' ');
                pendingSpace = false;
            }
            sb.append(atWordStart ? Character.toUpperCase(c) : Character.toLowerCase(c));
            atWordStart = false;
        }
        return sb.toString();
    }

}
