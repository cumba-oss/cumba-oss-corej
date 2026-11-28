package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import net.cumba.corej.core.expr.eval.spi.BuiltinFunctions;
import org.junit.jupiter.api.Test;

/**
 * Closed-set guard over the {@link BuiltinFunctions} SPI provider, mirroring
 * {@code BuiltinRegistryTest.closedSetSize()} for the metadata-operand registry.
 *
 * <p>
 * {@link BuiltinFunctions#functions()} runs exactly once per JVM, from the {@code static}
 * initialiser of {@link FunctionRegistry}. Behavioural tests therefore reach the registrations only
 * indirectly, and a deleted registration is invisible to them unless some test happens to resolve
 * that particular name. Measured: deleting {@code value(fns, "lowcase", lower)} (an alias since
 * retired) left all 43 {@code BuiltinFunctionsTest} cases green, and mutation testing reported 54
 * surviving "removed call to bool/value" mutants plus a surviving "replaced return value with
 * Collections.emptyList" — i.e. an empty registry passed.
 * </p>
 *
 * <p>
 * This test asserts the exact {@code name/arity-range/kind} set instead, so adding or removing any
 * descriptor — or changing its parameter bounds — is a deliberate, reviewed edit to the list below.
 * Phase 6b (D19a): one descriptor per name; the former arity overloads ({@code substring} 2/3,
 * {@code concat} 2/3, {@code coalesce} 2/3, the since-retired {@code prefix_matches} /
 * {@code suffix_matches} 2/3, {@code tuple} 2..6) are single descriptors whose optional parameters
 * span the same range — {@code 2-3} below — and {@code tuple}'s trailing collector is unbounded
 * ({@code 2+}). It calls the provider directly rather than reading {@link FunctionRegistry}, so it
 * is immune to programmatic registrations left behind by other tests.
 * </p>
 */
class BuiltinFunctionsRegistrationTest
{

    /** Every registered descriptor, as {@code name/arity-range/kind}, sorted. */
    private static final List<String> EXPECTED = List.of("abs/1/VALUE", "available/1/BOOLEAN",
            "between/3/BOOLEAN", "ceil/1/VALUE", "char/1/VALUE", "coalesce/2-3/VALUE",
            "colref/1/VALUE", "concat/2-3/VALUE", "contains/2-3/BOOLEAN", "count/1/VALUE",
            // PLAN-engine-gap-list-elementwise §6.1 Q1 (b) (runbook W1b LE1′)
            "contains_any/2-3/BOOLEAN", "date_contains/2/BOOLEAN", "date_overlaps/2/BOOLEAN",
            "day/1/VALUE",
            // PLAN-engine-gap-define-presence §4 (runbook W1b DP1a): the authorable presence gate
            "define_available/0/BOOLEAN", "dictionary_available/1/BOOLEAN", "dy/2/VALUE",
            // runbook W2b (PLAN-operation-replacements §8): the day count ported from its operation
            "date_diff_days/2/VALUE",
            // wave 3 (PLAN-per-row-functions): the per-row functions ported from their operations
            "dictionary_has_decode/2-3/BOOLEAN", "earliest_possible/1/VALUE", "empty/1/BOOLEAN",
            // PLAN-scalar-date-extremes: the two-value date extremes (SDE D1)
            "earliest_date/2-3/VALUE", "latest_date/2-3/VALUE", "ends_with/2-3/BOOLEAN",
            "equalsIgnoreCase/2/BOOLEAN", "floor/1/VALUE",
            // wave 0 (PLAN-binding-expressions): the list-valued exemplar, ported from the
            // retired GET_CODELIST_ATTRIBUTES operation
            "get_codelist_attributes/3/VALUE", "has_alpha/1/BOOLEAN", "has_digit/1/BOOLEAN",
            // wave 4 (PLAN-list-functions): the 21 dataset-level list functions
            "codelist_terms/2-3/VALUE", "reference_terms/1/VALUE",
            // PLAN-corej-engine-pack-l-gaps G-513: the CDASH Model reads
            "cdash_model_roots/1/VALUE", "cdash_model_timing_fields/0/VALUE",
            // PLAN-ct-class-exemption-data-rules CC1: the class-exemption lookup
            "ct_class_terms/2-3/VALUE", "dataset_names/0/VALUE", "define_dataset_names/0/VALUE",
            "define_key_variables/0/VALUE", "define_no_data_dataset_names/0/VALUE",
            "define_variable_names/0/VALUE",
            // PLAN-engine-gap-define-version-accessor (EG-3): the bound define's version
            "define_version/0/VALUE", "duplicate_label_variables/0/VALUE",
            "expected_variables/0/VALUE", "get_column_order_from_dataset/0/VALUE",
            // PLAN-corej-engine-pack-l-gaps G-517: library_domain=
            "get_column_order_from_library/0-2/VALUE", "get_dataset_filtered_variables/0-2/VALUE",
            "get_model_column_order/0/VALUE", "get_permitted_column_order/0/VALUE",
            "get_model_filtered_variables/0-3/VALUE", "get_parent_model_column_order/1/VALUE",
            // PLAN-corej-engine-sdtm-increment-gaps G-400: the per-row model qualifier label;
            // PLAN-engine-model-qualifier-fragment G-414: its reverse
            "model_qualifier_label/1/VALUE", "model_qualifier_name/1/VALUE", "minus/2/VALUE",
            // PLAN-corej-engine-pack-l-gaps U4: the PK normalisation class (per row) and the PK
            // unit terms of a class (dataset level)
            "pk_normalization/1/VALUE", "pk_unit_terms/1/VALUE", "union/2+/VALUE",
            // PLAN-corej-engine-pack-l-gaps P10b (G-511): the run's declared collected-date
            // convention
            "collected_date_convention/1/VALUE", "natural_key_variables/0/VALUE",
            "required_variables/0/VALUE", "split_sibling_length_mismatch/0/VALUE",
            "standard_domains/0/VALUE", "study_domains/0/VALUE", "valid_codelist_dates/0-1/VALUE",
            "variable_names/0/VALUE", "interval_uncertainty_precision_mismatch/1-2/BOOLEAN",
            "is_complete_date/1-2/BOOLEAN", "is_complete_date_part/1/BOOLEAN",
            "is_integer/1/BOOLEAN", "is_missing/1/BOOLEAN", "is_numeric/1/BOOLEAN",
            "is_partial_date/1-2/BOOLEAN", "is_valid_date/1-2/BOOLEAN",
            "is_valid_duration/1-2/BOOLEAN",
            // PLAN-engine-gap-row-ordinal R2 / R4 / R6 (runbook W1b RO): the ordered-list functions
            "is_prefix_of/2/BOOLEAN", "is_increasing/1/BOOLEAN", "collapse_runs/1/VALUE",
            "is_valid_name/1/BOOLEAN", "is_valid_testcd/1/BOOLEAN", "latest_possible/1/VALUE",
            // PLAN-engine-gap-byte-length §5.2 (runbook W1b BL1): unit= / encoding=
            "len/1-3/VALUE", "library_available/0/BOOLEAN", "lower/1/VALUE", "month/1/VALUE",
            "normalize_space/1/VALUE", "prefix/2/VALUE",
            // runbook W1b VA (V3): qualifiers=
            "referenced_dataset_variables/1-2/VALUE", "referenced_domain_class/1/VALUE",
            // PLAN-corej-engine-pack-l-gaps EG-FSC-02: the Library twin
            "referenced_library_variables/1-2/VALUE", "round/1/VALUE", "row_max/1/VALUE",
            "split_by/2/VALUE", "starts_with/2-3/BOOLEAN", "substring/2-3/VALUE", "suffix/2/VALUE",
            "time_contains/2/BOOLEAN", "time_overlaps/2/BOOLEAN", "rtrim/1/VALUE", "trim/1/VALUE",
            "tuple/2+/VALUE", "upper/1/VALUE",
            // PLAN-dynamic-column-functions §2.1/§2.2 (owner Q2, Q10): the four conversions,
            // registered, and the two formatting functions
            "date/1-2/VALUE", "find_vars/1/VALUE", "lpad/2-3/VALUE", "num/1/VALUE",
            // PLAN-corej-engine-cdash-dates-scenarios P2: the collected date of three fields
            "date_from_parts/3/VALUE", "printf/1+/VALUE",
            // PLAN-feature-engine-language EL3 (owner 2026-10-31): the one-conversion formatters
            "put/2/VALUE", "putn/2/VALUE",
            // PLAN-engine-gap-dur-order §5 (runbook W1b DO): the duration marker / conversion and
            // the between-instants hull operand
            "duration/1/VALUE", "duration_between/2/VALUE",
            // PLAN-library-template-label-resolution D6 (b): the label-template matcher
            "matches_label_template/2/BOOLEAN", "str/1/VALUE", "time/1-2/VALUE",
            "valid_external_dictionary_code/3-4/BOOLEAN",
            "valid_external_dictionary_code_term_pair/3-4/BOOLEAN",
            "valid_external_dictionary_hierarchy/3-4/BOOLEAN",
            "valid_external_dictionary_value/3-4/BOOLEAN", "value/0/VALUE",
            // PLAN-elementwise-list-functions §3.2 (runbook W1a E1): the per-row list of named
            // columns
            "values/1/VALUE", "varname/0/VALUE", "year/1/VALUE",
            // wave 4b (PLAN-scalar-metadata-functions): the six dataset-level scalar functions
            "column_series_metadata/1-3/VALUE", "cross_dataset_variable_metadata/2/VALUE",
            "dataset_class_from_library/0/VALUE", "domain_is_custom/0/VALUE",
            "extract_metadata/1/VALUE", "variable_count/0-2/VALUE");

    private static Set<String> actual()
    {
        Set<String> out = new TreeSet<>();
        new BuiltinFunctions().functions().forEach(d -> out.add(signature(d)));
        return out;
    }


    private static String signature(FunctionDescriptor d)
    {
        int min = d.minArity();
        int max = d.maxArity();
        String range = max == Integer.MAX_VALUE ? min + "+"
                : min == max ? String.valueOf(min) : min + "-" + max;
        return d.name() + "/" + range + "/" + d.kind();
    }


    @Test
    void registeredDescriptorsAreExactlyTheClosedSet()
    {
        assertEquals(new TreeSet<>(EXPECTED), actual());
    }


    @Test
    void noDuplicateNames()
    {
        // A duplicate name would be silently collapsed by the Set above, and FunctionRegistry
        // treats it as a configuration error at load time (one descriptor per name, D19a).
        assertEquals(EXPECTED.size(), new BuiltinFunctions().functions().size());
    }

}
