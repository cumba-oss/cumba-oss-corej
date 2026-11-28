package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.ExecCalls;
import net.cumba.corej.core.exec.JoinLookup;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.typed.StageAChecker;
import net.cumba.corej.core.expr.typed.StageAFinding;
import net.cumba.corej.core.expr.typed.TypeExpectations;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.ColumnCachedDataTable;
import net.cumba.datatable.DataTableColumnMeta;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.impl.CachedDataTableColumn;
import net.cumba.datatable.report.Severity;
import net.cumba.datatable.values.DataValueSupport;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * ⭐ {@code PLAN-qualified-name-uniformity-review} phase 1 — the PERMANENT differential harness: for
 * every place a column name can be written in a function call, an operator operand or a marker, a
 * qualified name {@code J.X} (a {@code Match_Datasets} join {@code J} carrying the identical column
 * set) must answer exactly as the unqualified {@code X} does on the primary ({@code D72},
 * {@code NF §3a}, {@code UVC unqualified}'s UNIFORMITY ruling). The criteria are the plan's §2.2:
 * C1 (present column, value AND type AND missing identity, cell for cell), C2 (an unmatched join
 * row reads the column's type default), C3 (an absent column reads the authored default, keyed on
 * the full dotted name), C4 (an unqualified name never reaches a join), C5c / C5q (the column / the
 * qualifier matched ignoring case), C7 (the level calculus), C8 (Stage A finding kinds), C9 (the
 * string form resolves like the reference form).
 *
 * <h2>Population guards (memory {@code silent-disarming-guards})</h2>
 * <ul>
 * <li><b>The roster is generated, the probes are hand-written.</b> {@link #TABLE} lists EVERY
 * descriptor parameter of {@link FunctionRegistry#all()} plus the {@link MetadataAttribute}
 * accessors, the two marker-only names of {@link ExprCompiler#comparisonMarkers()} and every
 * {@link Expr.BinOp} operand position, each classified name-bearing ({@code N}) or not ({@code -}),
 * and the table is asserted EQUAL to that roster — per function AND per declared parameter, in
 * order. A new function, a new parameter or a renamed one reds the harness until a row is written
 * ({@link #tableEqualsTheDescriptorRoster()}).</li>
 * <li><b>The exemption list is an exact ratchet.</b> {@link #EXPECTED_RED} names every (parameter,
 * criterion) that differs TODAY, with its finding id; the harness asserts the measured red set
 * equals it — a fix that removes a divergence reds the harness until its row is removed, a new
 * divergence reds it until it is recorded
 * ({@link #everyProbedParameterIsUniformExceptTheRecordedRows()}).</li>
 * <li><b>A permanent non-vacuity control.</b> A deliberately primary-only function is planted
 * through the package-private {@link FunctionRegistry#register} seam and the differential must red
 * on it; the roster guard must red on the unlisted registration
 * ({@link #aPrimaryOnlyStubRedsTheDifferential()},
 * {@link #anUnlistedRegistrationRedsTheRoster()}).</li>
 * <li><b>A probe whose UNQUALIFIED side fails is a probe defect, never a pass</b> — the harness
 * reds on it by name, so a function whose bare spelling stopped compiling cannot turn its row
 * silently green.</li>
 * </ul>
 *
 * <h2>Reading a row of {@link #TABLE}</h2> {@code fn | param | class | spec}. {@code class} is
 * {@code N} (the argument can carry a column name) or {@code -}. {@code spec} for an {@code N} row
 * is {@code B:<expr>} (a boolean probe), {@code V:<expr>} (a value probe) or {@code X:<reason>}
 * (not probed, with the reason — a provider fixture it needs, a selector ruled by the plan's Q2, a
 * cursor that carries no name); a {@code ; S:<expr>} suffix is the string-form twin for C9. In a
 * probe, {@code @S @N @L @D @T @K @G} is the PROBED reference (substituted bare / dotted /
 * case-varied, naming the fixture column of that letter); {@code #S #N #L #D #T #K #G} are other
 * references, always bare; {@code @DS} is the {@code dataset=} kwarg channel of {@code var_*}
 * (empty on the bare side, {@code , dataset="J"} on the qualified side). Dotted probes on the join
 * read the SAME column of {@code J}, so a difference is the engine's, never the data's.
 */
class QualifiedNameUniformityTest
{

    // ------------------------------------------------------------------
    // The hand table — one row per declared parameter (phase 0 census, corej 53ddce0).
    // ------------------------------------------------------------------

    static final String TABLE = """
            abs | x | N | V:abs(@N)
            all | list | - | the argument is joined(<condition>), never a column (PLAN-cg0218 P1 / P4); the condition's leaves are probed by their own rows
            any | list | - | the argument is joined(<condition>), never a column (PLAN-cg0218 P1 / P4); the condition's leaves are probed by their own rows
            available | x | - | a provider list accessor, never a column
            between | x | N | B:between(@N, 1, 3)
            between | lo | N | B:between(#N, @N, 10)
            between | hi | N | B:between(#N, 0, @N)
            cdash_model_roots | class | - | static string (a CDASH Model class, PLAN-corej-engine-pack-l-gaps G-513)
            cdash_model_timing_fields | - | - | nullary
            ceil | x | N | V:ceil(@N)
            char | x | N | V:char(@L)
            coalesce | a | N | V:coalesce(@S, "z")
            coalesce | b | N | V:coalesce("", @S)
            coalesce | c | N | V:coalesce("", "", @S)
            codelist_terms | codelists | - | codelist names (LIBRARY)
            codelist_terms | level | - | static string
            codelist_terms | returntype | - | static string
            codetable_terms | codetable | - | static string
            codetable_terms | key | N | X:provider — compiler arm over the bound store's codetables; needs a LIBRARY fixture
            codetable_terms | role | - | static string
            colref | x | N | V:colref("@S")
            column_series_metadata | name | N | X:selector — reads the primary only (plan Q2, ruled: closed by find_vars) ; C4:V:count(column_series_metadata("@S", name_pattern="^S$", min_length=1))
            column_series_metadata | name_pattern | N | X:selector — a regex over the primary's columns (D92b, plan Q2) ; C4:V:count(column_series_metadata("S", name_pattern="^@S$", min_length=1))
            column_series_metadata | min_length | - | static number
            concat | a | N | V:concat(@S, #S)
            concat | b | N | V:concat(#S, @S)
            concat | c | N | V:concat(#S, #S, @S)
            contains | x | N | B:contains(@S, "a")
            contains | value | N | B:contains("zz", @S)
            contains | case_sensitive | - | static boolean
            contains_any | x | N | B:contains_any(@S, ["a"])
            contains_any | list | N | B:contains_any(#S, split_by(@S, ","))
            contains_any | case_sensitive | - | static boolean
            contains_all | source | N | B:contains_all(@S, split_by(#S, ","))
            contains_all | required | N | X:list-valued — a $-binding or list accessor (compileNotContainsAll); no column channel in this slot
            contains_all | case_sensitive | - | static boolean
            count | x | N | V:count(split_by(@S, ","))
            cross_dataset_variable_metadata | name | - | a metadata FIELD name ("label"), not a column
            cross_dataset_variable_metadata | domain | - | a dataset (plan Q1)
            ct_class_terms | ct_class | - | static string
            ct_class_terms | ct_role | - | static string
            ct_class_terms | instrument | N | X:provider — operandPlan channel; needs a LIBRARY fixture ; C4:V:count(ct_class_terms("Questionnaire", "Test Code", @S))
            dataset_class_from_library | - | - | nullary
            dataset_names | - | - | nullary
            date | x | N | V:date(@D)
            date | format | - | static string {DD-MON-YYYY,DD-MON-YYYY HH,DD-MON-YYYY HH:MM,DD-MON-YYYY HH:MM:SS} (PLAN-corej-engine-cdash-dates-scenarios)
            duration | x | N | V:duration(@U)
            duration_between | start | N | V:duration_between(@D, "2020-01-10")
            duration_between | end | N | V:duration_between("2020-01-10", @D)
            date_contains | outer | N | B:date_contains(date(@D), date(#D))
            date_contains | inner | N | B:date_contains(date(#D), date(@D))
            date_diff_days | name | N | V:date_diff_days(@D, #D)
            date_diff_days | reference | N | V:date_diff_days(#D, @D)
            date_from_parts | year | N | B:is_valid_date(date_from_parts(@N, "JAN", "15"))
            date_from_parts | month | N | B:is_valid_date(date_from_parts("1990", @S, "15"))
            date_from_parts | day | N | B:is_valid_date(date_from_parts("1990", "JAN", @N))
            date_overlaps | a | N | B:date_overlaps(date(@D), date(#D))
            date_overlaps | b | N | B:date_overlaps(date(#D), date(@D))
            day | x | N | V:day(@D)
            define_dataset_names | - | - | nullary
            define_key_variables | - | - | nullary
            define_no_data_dataset_names | - | - | nullary
            define_variable_decode_matches | name | - | varname() only (compileDefineVariableDecodeMatches refuses any other argument)
            define_variable_names | - | - | nullary
            define_version | - | - | nullary
            dictionary_available | type | - | static string
            dictionary_has_decode | name | N | X:provider — the argument vector is compiled by operandPlan (the probed channel); needs a dictionary fixture ; C4:B:dictionary_has_decode(@S, external_dictionary_type="whodrug")
            dictionary_has_decode | external_dictionary_type | - | static string
            dictionary_has_decode | case_sensitive | - | static boolean
            distinct | name | N | V:distinct(@S)
            distinct | domain | - | a dataset (plan Q1)
            distinct | filter | N | V:distinct(#S, filter=(@S == "a"))
            distinct | group | N | V:distinct(#S, group=[@G])
            distinct | keep_missings | - | static boolean
            sequence | name | N | V:sequence(@S)
            sequence | domain | - | a dataset (plan Q1)
            sequence | filter | N | V:sequence(#S, filter=(@S == "a"))
            sequence | group | N | V:sequence(#S, group=[@G])
            sequence | by | N | V:sequence(#S, group=[#G], by=[asc(@L)])
            sequence | keep_missings | - | static boolean
            is_prefix_of | a | - | a list (a binding, sequence, values), never a column (W1b RO)
            is_prefix_of | b | - | a list (a binding, sequence, values), never a column (W1b RO)
            is_increasing | list | - | a list (a binding, sequence, values), never a column (W1b RO)
            is_increasing_by_date | key | N | B:not is_increasing_by_date(@K, date=#D)
            is_increasing_by_date | date | N | B:not is_increasing_by_date(#K, date=@D)
            is_increasing_by_date | group | N | B:not is_increasing_by_date(#L, date=#D, group=[@G])
            is_increasing_by_date | filter | N | B:not is_increasing_by_date(#K, date=#D, filter=(@S != "b"))
            is_increasing_by_date | keep_missings | - | static boolean
            collapse_runs | list | - | a list (a binding, sequence, values), never a column (W1b RO)
            does_not_equal_string_part | name | N | B:does_not_equal_string_part(@S, "ab", regex="^(a).*$")
            does_not_equal_string_part | value | N | B:does_not_equal_string_part("a", @S, regex="^(.).*$")
            does_not_equal_string_part | regex | - | static regex
            domain_is_custom | - | - | nullary
            ds_exists | name | - | a dataset name
            duplicate_label_variables | - | - | nullary
            dy | name | N | V:dy(@D, #D)
            dy | reference | N | V:dy(#D, @D)
            earliest_date | a | N | V:earliest_date(date(@D), date("2020-01-10"))
            earliest_date | b | N | V:earliest_date(date("2020-01-10"), date(@D))
            earliest_date | ties | - | static string {hull,precise} (PLAN-date-extreme-precision-tie)
            earliest_possible | x | N | V:earliest_possible(@D)
            empty | x | N | B:empty(@S)
            empty_within_except_last_row | name | N | B:empty_within_except_last_row(@S, #G, by=#L)
            empty_within_except_last_row | group | N | B:empty_within_except_last_row(#S, @G, by=#L)
            empty_within_except_last_row | by | N | B:empty_within_except_last_row(#S, #G, by=@L)
            empty_within_except_last_row | keep_missings | - | static boolean
            ends_with | x | N | B:ends_with(@S, "a")
            ends_with | value | N | B:ends_with("zz", @S)
            ends_with | case_sensitive | - | static boolean
            equalsIgnoreCase | a | N | B:equalsIgnoreCase(@S, #S)
            equalsIgnoreCase | b | N | B:equalsIgnoreCase(#S, @S)
            expected_variables | - | - | nullary
            extract_metadata | name | - | a metadata key ("dataset_size"), not a column
            find_vars | entry | N | V:count(find_vars("@S"))
            floor | x | N | V:floor(@N)
            get_codelist_attributes | name | N | X:provider — operandPlan channel; needs a LIBRARY fixture ; C4:V:count(get_codelist_attributes(@S, #N, ct_attribute="Term CCODE"))
            get_codelist_attributes | version | N | X:provider — operandPlan channel; needs a LIBRARY fixture ; C4:V:count(get_codelist_attributes(#S, @N, ct_attribute="Term CCODE"))
            get_codelist_attributes | ct_attribute | - | static string
            get_column_order_from_dataset | - | - | nullary
            get_column_order_from_library | core | - | static list of a closed vocabulary
            get_column_order_from_library | library_domain | - | a library domain code (a string), never a column (PLAN-corej-engine-pack-l-gaps G-517)
            get_dataset_filtered_variables | key_name | - | a metadata key
            get_dataset_filtered_variables | key_value | - | a metadata value
            get_model_column_order | - | - | nullary
            get_model_filtered_variables | key_name | - | a metadata key
            get_model_filtered_variables | key_value | - | a metadata value
            get_model_filtered_variables | model_class | - | static string
            get_permitted_column_order | - | - | nullary
            get_parent_model_column_order | name | N | X:provider — operandPlan channel; needs a LIBRARY fixture ; C4:V:count(get_parent_model_column_order(@S))
            model_qualifier_label | name | N | X:provider — operandPlan channel; needs a LIBRARY fixture ; C4:V:model_qualifier_label(@S)
            model_qualifier_name | label | N | X:provider — operandPlan channel; needs a LIBRARY fixture ; C4:V:model_qualifier_name(@S)
            has_alpha | x | N | B:has_alpha(@S)
            has_digit | x | N | B:has_digit(@D)
            has_mixed_emptiness_within_group | name | N | B:has_mixed_emptiness_within_group(@S, group=[#G])
            has_mixed_emptiness_within_group | group | N | B:has_mixed_emptiness_within_group(#S, group=[@G])
            has_mixed_emptiness_within_group | qualifying_any_populated | N | B:has_mixed_emptiness_within_group(#S, group=[#G], qualifying_any_populated=[@S])
            has_mixed_emptiness_within_group | keep_missings | - | static boolean
            has_multiple_values_for | name | N | B:has_multiple_values_for(@S, #K)
            has_multiple_values_for | key | N | B:has_multiple_values_for(#S, @K)
            has_multiple_values_for | within | N | B:has_multiple_values_for(#S, #K, within=@G)
            has_multiple_values_for | keep_missings | - | static boolean
            has_multiple_values_for | include_empty | - | static boolean
            has_next_corresponding_record | name | N | B:not has_next_corresponding_record(@S, #S, within=#G, by=#L)
            has_next_corresponding_record | value | N | B:not has_next_corresponding_record(#S, @S, within=#G, by=#L)
            has_next_corresponding_record | within | N | B:not has_next_corresponding_record(#S, #S, within=@G, by=#L)
            has_next_corresponding_record | by | N | B:not has_next_corresponding_record(#S, #S, within=#G, by=@L)
            has_next_corresponding_record | relation | - | static string
            has_next_corresponding_record | keep_missings | - | static boolean
            has_same_values | name | N | B:has_same_values(@S)
            inconsistent_enumerated_columns | name | N | B:inconsistent_enumerated_columns(@S)
            interval_uncertainty_precision_mismatch | name | N | B:interval_uncertainty_precision_mismatch(@I)
            interval_uncertainty_precision_mismatch | delimiter | - | static string
            is_complete_date | x | N | B:is_complete_date(@D)
            is_complete_date | format | - | static string {DD-MON-YYYY,…} (PLAN-corej-engine-cdash-dates-scenarios)
            is_complete_date_part | x | N | B:is_complete_date_part(@D)
            is_inconsistent_across_dataset | name | N | B:is_inconsistent_across_dataset(@S, keys=[#K])
            is_inconsistent_across_dataset | keys | N | B:is_inconsistent_across_dataset(#S, keys=[@K])
            is_inconsistent_across_dataset | include_empty | - | static boolean
            is_inconsistent_across_dataset | keep_missings | - | static boolean
            is_integer | x | N | B:is_integer(@N)
            is_last_in_group | by | N | B:is_last_in_group(by=@L, group=[#G])
            is_last_in_group | group | N | B:is_last_in_group(by=#L, group=[@G])
            is_last_in_group | keep_missings | - | static boolean
            is_missing | x | N | B:is_missing(@S)
            is_not_unique_member_set | members | N | B:is_not_unique_member_set(members=[@S], group=[#K])
            is_not_unique_member_set | group | N | B:is_not_unique_member_set(members=[#S], group=[@K])
            is_not_unique_member_set | keep_missings | - | static boolean
            is_numeric | x | N | B:is_numeric(@N)
            is_ordered_subset_of | name | - | a $-binding holding a list, never a column
            is_ordered_subset_of | value | - | a $-binding holding a list, never a column
            is_partial_date | x | N | B:is_partial_date(@D)
            is_partial_date | format | - | static string {DD-MON-YYYY,…} (PLAN-corej-engine-cdash-dates-scenarios)
            is_sorted_by | target | N | B:not is_sorted_by(@L, by=[asc(#L)], within=#G)
            is_sorted_by | by | N | B:not is_sorted_by(#L, by=[asc(@L)], within=#G)
            is_sorted_by | within | N | B:not is_sorted_by(#L, by=[asc(#L)], within=@G)
            is_sorted_by | keep_missings | - | static boolean
            is_unique_relationship | name | N | B:is_unique_relationship(@S, keys=[#K])
            is_unique_relationship | keys | N | B:is_unique_relationship(#S, keys=[@K])
            is_unique_set | members | N | B:is_unique_set([@S, #K])
            is_unique_set | regex | - | static regex
            is_unique_set | keep_missings | - | static boolean
            is_valid_date | x | N | B:is_valid_date(@D)
            is_valid_date | format | - | static string {DD-MON-YYYY,…} (PLAN-corej-engine-cdash-dates-scenarios)
            is_valid_duration | x | N | B:is_valid_duration(@U)
            is_valid_duration | negative | - | static boolean
            is_valid_name | x | N | B:is_valid_name(@S)
            is_valid_testcd | x | N | B:is_valid_testcd(@S)
            joined | condition | - | a boolean condition, fused into any / all / none (PLAN-cg0218 P1); its leaves are probed by their own rows
            latest_date | a | N | V:latest_date(date(@D), date("2020-01-10"))
            latest_date | b | N | V:latest_date(date("2020-01-10"), date(@D))
            latest_date | ties | - | static string {hull,precise} (PLAN-date-extreme-precision-tie)
            latest_possible | x | N | V:latest_possible(@D)
            len | x | N | V:len(@S)
            len | unit | - | static string {bytes,chars} (runbook W1b BL1)
            len | encoding | - | static string, a charset name (runbook W1b BL1)
            library_available | - | - | nullary
            define_available | - | - | nullary (runbook W1b DP1a)
            library_variable_code_pair_matches | name | - | varname() only (compileLibraryCodePairMatches refuses any other argument)
            lower | x | N | V:lower(@S)
            lpad | x | N | V:lpad(@S, 5)
            lpad | width | N | V:lpad(#S, @L)
            lpad | fill | - | static string
            max | name | N | V:max(@N, group=[#G])
            max | domain | - | a dataset (plan Q1)
            max | filter | N | V:max(#N, group=[#G], filter=(@S == "a"))
            max | group | N | V:max(#N, group=[@G])
            max | keep_missings | - | static boolean
            max_date | name | N | V:max_date(@D, group=[#G])
            max_date | domain | - | a dataset (plan Q1)
            max_date | filter | N | V:max_date(#D, group=[#G], filter=(@S == "a"))
            max_date | group | N | V:max_date(#D, group=[@G])
            max_date | keep_missings | - | static boolean
            max_date | missing_values | - | static string
            max_date | ties | - | static string {hull,precise} (PLAN-date-extreme-precision-tie)
            max_value_length | name | N | V:max_value_length(@S) ; S:max_value_length("@S")
            max_value_length | unit | - | static string {bytes,chars} (runbook W1b BL1)
            max_value_length | encoding | - | static string, a charset name (runbook W1b BL1)
            min_date | name | N | V:min_date(@D, group=[#G])
            min_date | domain | - | a dataset (plan Q1)
            min_date | filter | N | V:min_date(#D, group=[#G], filter=(@S == "a"))
            min_date | group | N | V:min_date(#D, group=[@G])
            min_date | keep_missings | - | static boolean
            min_date | missing_values | - | static string
            min_date | ties | - | static string {hull,precise} (PLAN-date-extreme-precision-tie)
            minus | value | - | a $-binding holding a list, never a column
            minus | subtract | - | a $-binding holding a list, never a column
            union | first | - | a $-binding holding a list or a list literal, never a column (PLAN-union-function)
            union | second | - | a $-binding holding a list or a list literal, never a column
            union | more | - | a $-binding holding a list or a list literal, never a column (the collector)
            month | x | N | V:month(@D)
            natural_key_variables | - | - | nullary
            none | list | - | the argument is joined(<condition>), never a column (PLAN-cg0218 P1 / P4); the condition's leaves are probed by their own rows
            normalize_space | x | N | V:normalize_space(@S)
            num | x | N | V:num(@L)
            pk_normalization | code | N | X:provider — operandPlan channel; needs a LIBRARY fixture (the bound PKPARMCD / PKPARM, PLAN-corej-engine-pack-l-gaps U4) ; C4:V:pk_normalization(@S)
            pk_unit_terms | normalization | - | static string (a PK unit class, PLAN-corej-engine-pack-l-gaps U4)
            collected_date_convention | part | - | static string {layouts,month_names} (the run's declared collected-date convention, PLAN-corej-engine-pack-l-gaps P10b)
            prefix | x | N | V:prefix(@S, 1)
            prefix | n | N | V:prefix(#S, @L)
            present_on_multiple_rows_within | name | N | B:present_on_multiple_rows_within(@S, within=#G)
            present_on_multiple_rows_within | within | N | B:present_on_multiple_rows_within(#S, within=@G)
            present_on_multiple_rows_within | keep_missings | - | static boolean
            printf | format | - | static format string
            printf | args | N | V:printf("%s", @S)
            put | x | N | V:put(@S, "%s")
            put | format | - | static format string (one conversion, PLAN-feature-engine-language EL3)
            putn | x | N | V:putn(@N, "%d")
            putn | format | - | static format string (one numeric conversion, EL3)
            read_value | name | N | V:read_value(@S, domain="J", mode="FIRST", group=[#K])
            read_value | domain | - | a dataset (plan Q1)
            read_value | filter | N | V:read_value(#S, domain="J", mode="FIRST", group=[#K], filter=(@S == "a"))
            read_value | mode | - | static string
            read_value | group | N | V:read_value(#S, domain="J", mode="FIRST", group=[@K])
            read_value | keep_missings | - | static boolean
            record_count | domain | - | a dataset (plan Q1)
            record_count | filter | N | V:record_count(filter=(@S == "a"))
            record_count | group | N | V:record_count(group=[@G])
            record_count | keep_missings | - | static boolean
            record_count | regex | - | static regex
            reference_terms | list | - | static string (a closed vocabulary, PLAN-feature-store-iso3166-countries ISO-D7)
            referenced_dataset_variables | name | N | V:referenced_dataset_variables(@R)
            referenced_dataset_variables | qualifiers | - | static boolean literal, read once per call (runbook W1b VA, V3)
            referenced_domain_class | name | N | X:provider — operandPlan channel; needs a LIBRARY fixture ; C4:V:referenced_domain_class(@S)
            referenced_key_is_unique | dataset | N | V:referenced_key_is_unique(@S, key_variable="USUBJID", keys=[#K])
            referenced_key_is_unique | key_variable | N | V:referenced_key_is_unique(#S, key_variable=@S, keys=[#K])
            referenced_key_is_unique | keys | N | V:referenced_key_is_unique(#S, key_variable="USUBJID", keys=[@K])
            referenced_key_is_unique | keep_missings | - | static boolean
            referenced_library_variables | name | N | X:provider — operandPlan channel; needs a LIBRARY fixture ; C4:V:count(referenced_library_variables(@S))
            referenced_library_variables | core | - | static list of a closed vocabulary
            referenced_record_count | dataset | N | V:referenced_record_count(@S, #N, key_variable="USUBJID", keys=[#K])
            referenced_record_count | value | N | V:referenced_record_count(#S, @N, key_variable="USUBJID", keys=[#K])
            referenced_record_count | key_variable | N | V:referenced_record_count(#S, #N, key_variable=@S, keys=[#K])
            referenced_record_count | keys | N | V:referenced_record_count(#S, #N, key_variable="USUBJID", keys=[@K])
            referenced_record_count | filter | N | V:referenced_record_count(#S, #N, key_variable="USUBJID", keys=[#K], filter=(@S == "a"))
            required_variables | - | - | nullary
            round | x | N | V:round(@N)
            row_max | name_pattern | N | X:selector — a regex over the primary's columns (D92b, plan Q2, ruled: closed by find_vars) ; C4:V:row_max(name_pattern="^@S$")
            shares_elements_with | name | - | a $-binding holding a list (compileSharesNoElementsWith), never a column
            shares_elements_with | value | - | a $-binding holding a list, never a column
            split_by | x | N | V:split_by(@S, ",")
            split_by | delimiter | - | static string
            split_sibling_length_mismatch | - | - | nullary
            standard_domains | - | - | nullary
            starts_with | x | N | B:starts_with(@S, "a")
            starts_with | value | N | B:starts_with("zz", @S)
            starts_with | case_sensitive | - | static boolean
            str | x | N | V:str(@N)
            study_domains | - | - | nullary
            substring | x | N | V:substring(@S, 1)
            substring | start | N | V:substring(#S, @L)
            substring | length | N | V:substring(#S, 1, @L)
            suffix | x | N | V:suffix(@S, 1)
            suffix | n | N | V:suffix(#S, @L)
            time | x | N | V:time(@T)
            time | format | - | static string {HH,HH:MM,HH:MM:SS} (PLAN-corej-engine-cdash-dates-scenarios)
            time_contains | outer | N | B:time_contains(time(@T), time(#T))
            time_contains | inner | N | B:time_contains(time(#T), time(@T))
            time_overlaps | a | N | B:time_overlaps(time(@T), time(#T))
            time_overlaps | b | N | B:time_overlaps(time(#T), time(@T))
            rtrim | x | N | V:rtrim(@S)
            trim | x | N | V:trim(@S)
            tuple | c1 | N | V:tuple(@S, #K)
            tuple | c2 | N | V:tuple(#K, @S)
            tuple | columns | N | V:tuple(#K, #S, @L)
            upper | x | N | V:upper(@S)
            valid_codelist_dates | ct_package_types | - | static strings
            valid_external_dictionary_code | name | N | X:provider — operandPlan channel; needs a dictionary fixture ; C4:B:valid_external_dictionary_code(@S, external_dictionary_type="unii", dictionary_term_type="code")
            valid_external_dictionary_code | external_dictionary_type | - | static string
            valid_external_dictionary_code | dictionary_term_type | - | static string
            valid_external_dictionary_code | case_sensitive | - | static boolean
            valid_external_dictionary_code_term_pair | name | N | X:provider — operandPlan channel; needs a dictionary fixture ; C4:B:valid_external_dictionary_code_term_pair(@S, #S, external_dictionary_type="unii")
            valid_external_dictionary_code_term_pair | external_dictionary_term_variable | N | X:provider — operandPlan channel; needs a dictionary fixture ; C4:B:valid_external_dictionary_code_term_pair(#S, @S, external_dictionary_type="unii")
            valid_external_dictionary_code_term_pair | external_dictionary_type | - | static string
            valid_external_dictionary_code_term_pair | case_sensitive | - | static boolean
            valid_external_dictionary_hierarchy | name | N | X:provider — operandPlan channel; needs a dictionary fixture ; C4:B:valid_external_dictionary_hierarchy(@S, dictionary_parent=#S, external_dictionary_type="meddra")
            valid_external_dictionary_hierarchy | dictionary_parent | N | X:provider — operandPlan channel; needs a dictionary fixture ; C4:B:valid_external_dictionary_hierarchy(#S, dictionary_parent=@S, external_dictionary_type="meddra")
            valid_external_dictionary_hierarchy | external_dictionary_type | - | static string
            valid_external_dictionary_hierarchy | case_sensitive | - | static boolean
            valid_external_dictionary_value | name | N | X:provider — operandPlan channel; needs a dictionary fixture ; C4:B:valid_external_dictionary_value(@S, external_dictionary_type="unii", dictionary_term_type="code")
            valid_external_dictionary_value | external_dictionary_type | - | static string
            valid_external_dictionary_value | dictionary_term_type | - | static string
            valid_external_dictionary_value | case_sensitive | - | static boolean
            value | - | - | nullary (the cursor variable's value)
            values | columns | N | V:values([@S, #K])
            var_exists | name | N | B:var_exists(@S) ; S:var_exists("@S")
            var_is_all_missing | name | N | B:var_is_all_missing(@S) ; S:var_is_all_missing("@S")
            var_is_empty | name | N | B:var_is_empty(@S) ; S:var_is_empty("@S")
            var_is_single_value | name | N | B:var_is_single_value(@S) ; S:var_is_single_value("@S")
            variable_count | name | N | X:selector — a template counted across the inventory (D92a, plan Q2) ; C4:V:variable_count("@S")
            variable_count | name_pattern | N | X:selector — a regex over the primary's columns (D92b, plan Q2) ; C4:V:variable_count(name_pattern="^@S$")
            variable_names | - | - | nullary
            varname | - | - | nullary (the cursor variable's name)
            vlm_codelist_coded_codes | name | N | X:provider — a VlmResolver (Define-XML); a qualified name is refused at load naming the bare one (N4, QualifiedNamePhase3FixesTest)
            vlm_codelist_coded_values | name | N | X:provider — a VlmResolver (Define-XML); qualified: refused at load (N4)
            vlm_codelist_extensible | name | N | X:provider — a VlmResolver (Define-XML); qualified: refused at load (N4)
            vlm_data_type | name | N | X:provider — a VlmResolver (Define-XML); qualified: refused at load (N4)
            vlm_decode_matches | name | N | X:provider — a VlmResolver (Define-XML); qualified: refused at load (N4)
            vlm_has_codelist | name | N | X:provider — a VlmResolver (Define-XML); qualified: refused at load (N4)
            vlm_length | name | N | X:provider — a VlmResolver (Define-XML); qualified: refused at load (N4)
            vlm_mandatory | name | N | X:provider — a VlmResolver (Define-XML); qualified: refused at load (N4)
            vlm_type_conforms | name | N | X:provider — a VlmResolver (Define-XML); qualified: refused at load (N4)
            vlm_value_length | name | N | X:provider — a VlmResolver (Define-XML); qualified: refused at load (N4)
            vlm_has_method | name | N | X:provider — a VlmResolver (Define-XML); qualified: refused at load (N4)
            vlm_has_comment | name | N | X:provider — a VlmResolver (Define-XML); qualified: refused at load (N4)
            vlm_origin_type | name | N | X:provider — a VlmResolver (Define-XML); qualified: refused at load (N4)
            codelist_decode | name | N | X:provider — the DEFINE provider's codelist decodes; qualified: refused at load (N4, runbook W1b DV)
            define_variable_term_code | name | N | X:provider — the DEFINE provider's codelist term codes; qualified: refused at load (N4, PLAN-corej-engine-pack-l-gaps EG-FSC-03)
            year | x | N | V:year(@D)
            var_name | name | N | V:var_name("@S", "DATA")
            var_name | level | - | static level
            var_label | name | N | V:var_label("@S", "DATA")
            var_label | level | - | static level
            var_label | dataset | N | V:var_label("#S", "DATA"@DS)
            label_template | name | N | X:provider — LIBRARY level only; the name is a string literal or varname()
            label_template | level | - | static level
            label_template | stem | - | static stem (a *-rooted string literal, R2-3)
            matches_label_template | label | N | B:matches_label_template(@S, "a")
            matches_label_template | template | N | B:matches_label_template("a", @S)
            var_type | name | N | V:var_type("@S", "DATA")
            var_type | level | - | static level
            var_type | dataset | N | V:var_type("#S", "DATA"@DS)
            var_length | name | N | V:var_length("@S", "DATA")
            var_length | level | - | static level
            var_length | dataset | N | V:var_length("#S", "DATA"@DS)
            var_format | name | N | V:var_format("@S", "DATA")
            var_format | level | - | static level
            var_format | dataset | N | V:var_format("#S", "DATA"@DS)
            var_role | name | N | X:provider — DEFINE / LIBRARY level only; the name is a string literal or varname() ; C4:V:var_role("@S", "LIBRARY")
            var_role | level | - | static level
            var_core | name | N | X:provider — DEFINE / LIBRARY level only ; C4:V:var_core("@S", "LIBRARY")
            var_core | level | - | static level
            var_mandatory | name | N | X:provider — DEFINE level only ; C4:V:var_mandatory("@S", "DEFINE")
            var_mandatory | level | - | static level
            var_codelist | name | N | X:provider — DEFINE / LIBRARY level only ; C4:V:var_codelist("@S", "DEFINE")
            var_codelist | level | - | static level
            var_ordinal | name | N | V:var_ordinal("@S", "DATA")
            var_ordinal | level | - | static level
            var_ccode | name | N | X:provider — DEFINE / LIBRARY level only ; C4:V:var_ccode("@S", "DEFINE")
            var_ccode | level | - | static level
            var_codelist_coded_codes | name | N | X:provider — DEFINE / LIBRARY level only ; C4:V:count(var_codelist_coded_codes("@S", "DEFINE"))
            var_codelist_coded_codes | level | - | static level
            var_codelist_coded_values | name | N | X:provider — DEFINE / LIBRARY level only ; C4:V:count(var_codelist_coded_values("@S", "DEFINE"))
            var_codelist_coded_values | level | - | static level
            var_codelist_extensible | name | N | X:provider — LIBRARY level only ; C4:V:var_codelist_extensible("@S", "LIBRARY")
            var_codelist_extensible | level | - | static level
            var_codelist_term_synonyms | name | N | X:provider — LIBRARY level only ; C4:V:count(var_codelist_term_synonyms("@S", "LIBRARY"))
            var_codelist_term_synonyms | level | - | static level
            var_codelist_term_pref_terms | name | N | X:provider — LIBRARY level only ; C4:V:count(var_codelist_term_pref_terms("@S", "LIBRARY"))
            var_codelist_term_pref_terms | level | - | static level
            var_codelist_extended_values | name | N | X:provider — DEFINE level only ; C4:V:count(var_codelist_extended_values("@S", "DEFINE"))
            var_codelist_extended_values | level | - | static level
            var_origin_type | name | N | X:provider — DEFINE level only ; C4:V:var_origin_type("@S", "DEFINE")
            var_origin_type | level | - | static level
            var_has_comment | name | N | X:provider — DEFINE level only ; C4:V:var_has_comment("@S", "DEFINE")
            var_has_comment | level | - | static level
            var_has_codelist | name | N | X:provider — DEFINE level only ; C4:V:var_has_codelist("@S", "DEFINE")
            var_has_codelist | level | - | static level
            var_codelist_has_blank_value | name | N | X:provider — DEFINE level only ; C4:V:var_codelist_has_blank_value("@S", "DEFINE")
            var_codelist_has_blank_value | level | - | static level
            var_has_method | name | N | X:provider — DEFINE level only ; C4:V:var_has_method("@S", "DEFINE")
            var_has_method | level | - | static level
            var_has_value_list | name | N | X:provider — DEFINE level only ; C4:V:var_has_value_list("@S", "DEFINE")
            var_has_value_list | level | - | static level
            var_vlm_has_method | name | N | X:provider — DEFINE level only ; C4:V:var_vlm_has_method("@S", "DEFINE")
            var_vlm_has_method | level | - | static level
            var_vlm_has_comment | name | N | X:provider — DEFINE level only ; C4:V:var_vlm_has_comment("@S", "DEFINE")
            var_vlm_has_comment | level | - | static level
            var_vlm_has_origin | name | N | X:provider — DEFINE level only ; C4:V:var_vlm_has_origin("@S", "DEFINE")
            var_vlm_has_origin | level | - | static level
            var_vlm_origin_types | name | N | X:provider — DEFINE level only ; C4:V:count(var_vlm_origin_types("@S", "DEFINE"))
            var_vlm_origin_types | level | - | static level
            var_vlm_origin_types_without_method | name | N | X:provider — DEFINE level only ; C4:V:count(var_vlm_origin_types_without_method("@S", "DEFINE"))
            var_vlm_origin_types_without_method | level | - | static level
            var_vlm_origin_types_unexplained | name | N | X:provider — DEFINE level only ; C4:V:count(var_vlm_origin_types_unexplained("@S", "DEFINE"))
            var_vlm_origin_types_unexplained | level | - | static level
            var_external_dictionary | name | N | X:provider — DEFINE level only ; C4:V:var_external_dictionary("@S", "DEFINE")
            var_external_dictionary | level | - | static level
            var_external_dictionary_version | name | N | X:provider — DEFINE level only ; C4:V:var_external_dictionary_version("@S", "DEFINE")
            var_external_dictionary_version | level | - | static level
            ds_name | name | - | a dataset name
            ds_name | level | - | static level
            ds_label | name | - | a dataset name
            ds_label | level | - | static level
            ds_class | name | - | a dataset name
            ds_class | level | - | static level
            ds_domain | name | - | a dataset name
            ds_domain | level | - | static level
            ds_structure | name | - | a dataset name
            ds_structure | level | - | static level
            ds_subclass | name | - | a dataset name
            ds_subclass | level | - | static level
            ds_is_nonstandard | name | - | a dataset name
            ds_is_nonstandard | level | - | static level
            date_part | x | N | B:date_part(@D) == "2020-01-01"
            time_part | x | N | B:time_part(@D) == "10:00:00"
            op:EQ | left | N | B:@S == "a"
            op:EQ | right | N | B:"a" == @S
            op:NEQ | left | N | B:@S != "a"
            op:NEQ | right | N | B:"a" != @S
            op:LT | left | N | B:@N < 2
            op:LT | right | N | B:2 < @N
            op:GT | left | N | B:@N > 2
            op:GT | right | N | B:2 > @N
            op:LE | left | N | B:@N <= 2
            op:LE | right | N | B:2 <= @N
            op:GE | left | N | B:@N >= 2
            op:GE | right | N | B:2 >= @N
            op:MATCH | left | N | B:@S =~ /^a/
            op:MATCH | right | - | a regex literal
            op:NMATCH | left | N | B:@S !~ /^a/
            op:NMATCH | right | - | a regex literal
            op:IN | left | N | B:@S in ["a", "b"]
            op:IN | right | N | B:"a" in split_by(@S, ",")
            op:NOT_IN | left | N | B:@S not in ["a", "b"]
            op:NOT_IN | right | N | B:"a" not in split_by(@S, ",")
            op:ADD | left | N | V:@N + 1
            op:ADD | right | N | V:1 + @N
            op:SUB | left | N | V:@N - 1
            op:SUB | right | N | V:10 - @N
            op:MUL | left | N | V:@N * 2
            op:MUL | right | N | V:2 * @N
            op:DIV | left | N | V:@N / 2
            op:DIV | right | N | V:2 / @N
            op:SUBST | left | N | V:@S ~ /^a/b/
            op:SUBST | right | - | a substitution literal
            """;

    /**
     * ⭐ The exemption ratchet — every (parameter, criterion) that differs TODAY, with its finding
     * id. {@code REFUSED} means the qualified spelling is refused at compile time with a message
     * naming the bare spelling (head-start N5: a loud refusal with a stated reason, recorded, not a
     * silent divergence). The harness asserts the measured red set EQUALS this table. Row
     * {@code read_value/group | C3 | N6} left with {@code REG-Q4} QK3 / QK14 (owner 2026-10-09): an
     * absent qualified {@code group=} member is dropped like a bare one, no longer an ERROR.
     */
    static final String EXPECTED_RED = """
            referenced_key_is_unique/keys | REFUSED | P6-L1
            referenced_record_count/keys | REFUSED | P6-L1
            referenced_record_count/filter | REFUSED | G-303
            """;

    /**
     * C5q (the dataset QUALIFIER matched ignoring case) is RULED — P-19 / MET #6, landed in W3d of
     * {@code PLAN-merged-evaluation-table}: the context's join map, the classifier, the existence
     * probes and Stage A match a qualifier ignoring letter case. No probed, sensitive row may red
     * on C5q except {@link #C5Q_RED_THROUGH_THE_INVENTORY}; a row that reds here is a site that
     * resolves its qualifier by its own rule, which {@code CIT §1}'s revision clause forbids.
     */
    static final int C5Q_POPULATION_FLOOR = 100;

    /**
     * Probes that cannot SEE the join at all on this fixture (T2 r1 M1, the sensitivity criterion
     * SENS): the qualified reference evaluated through the join answers exactly as it does with the
     * join unreachable (the absent default), so C1 / C1j / C5q can neither pass nor fail on them.
     * An EXACT set — a probe that becomes sensitive reds until it is removed, a probe that goes
     * blind reds until it is listed with its reason.
     */
    static final Set<String> BLIND_ON_THIS_FIXTURE = Set.of(
            // DATA-level format: an in-memory DataTableColumnMeta carries no format, so the
            // accessor answers blank for every column of every dataset — through the join (W3d,
            // N13 served) and through dataset= alike.
            "var_format/dataset", "var_format/name",
            // Since W3d (MQ9) a DECLARED qualifier answers from the merged schema — the join's
            // column set — and an undeclared one from the inventory; on THIS fixture the two
            // carry the same columns (J is in the inventory with S), so the answer is the same
            // with and without the join. Their sensitivity (a partner's SUPP qualifier the
            // inventory table lacks) is QualifiedNamePhase3FixesTest's MQ9 case.
            "var_exists/name",
            // Since SVY OQ2 (2026-10-16, B5 S2) split_by("") is the one-token list [""]. Row 6's
            // S value "c,d" (B5 review ① L3) is the multi-token value that lets count / size — and
            // the contains_all probes below — tell the join's split from the split of the absent
            // default ""; contains_any(#S, split_by(@S, ",")) stays blind because the twin columns
            // carry the SAME value: "c,d" is a member neither of ["c", "d"] nor of [""].
            "contains_any/list",
            // The strict predicate (register D50, owner 2026-10-05) is true only for a
            // MissingValue, and the probed character column S carries none ("" is a present
            // value): through the join every row reads FALSE, and with the join unreachable the
            // untyped absent J.S reads its "" default (D34 #3, D76a) — FALSE again. The fixture's
            // data, not the engine, makes the two answers agree; `empty/x` stays sensitive.
            "is_missing/x",
            // The same data fact for the strict all-missing predicate (PLAN-present-empty-column-
            // fold): S carries no MissingValue, so var_is_all_missing answers FALSE through the
            // join and FALSE for the absent "" default alike; var_is_empty / var_is_single_value
            // stay sensitive (the "" cells make them TRUE on one side only).
            "var_is_all_missing/name",
            // Under domain="J" the qualifier names the domain itself (W3c, N5 lifted per MQ8):
            // J.S is J's own S, read through the INVENTORY like the bare S, never the join.
            "read_value/name", "read_value/filter",
            // The value-addressed readers (runbook W1b VA): the dataset operand's VALUE names a
            // dataset of the study, and no fixture column spells one — so every row answers
            // missing through the join and without it alike, whichever operand the probe
            // qualifies. Their sensitivity to the data is ReferencedRecordCountTest's and
            // ReferencedKeyUniquenessTest's. (Their keys= rows are REFUSED since the W1b fold,
            // R5 P6-L1: a qualified key is a load error naming the bare spelling.)
            "referenced_record_count/dataset", "referenced_record_count/value",
            "referenced_record_count/key_variable", "referenced_key_is_unique/dataset",
            "referenced_key_is_unique/key_variable",
            // A group operator over this fixture (a 1:1 join carrying P's data; unique K, ID and
            // S partner values; no enumerated S1) answers the same verdict through the join as
            // with J.X resolving nowhere — the operator's absent-column bail. Their sensitivity
            // is MergedColumnKeyReadersTest's JOINED arm and its KEYED plant (W3c), on data
            // built to discriminate.
            "empty_within_except_last_row/group",
            "has_mixed_emptiness_within_group/qualifying_any_populated",
            "has_multiple_values_for/key", "has_multiple_values_for/name",
            "has_multiple_values_for/within", "has_same_values/name",
            "inconsistent_enumerated_columns/name", "is_inconsistent_across_dataset/name",
            "is_unique_set/members", "is_sorted_by/by", "is_sorted_by/target",
            "is_sorted_by/within", "present_on_multiple_rows_within/name",
            // sequence's sort key places a blank / missing cell FIRST since the W2 fold (R5 PC-1,
            // is_sorted_by's placement): the unmatched row's missing J.L now sorts where the
            // absent default's all-blank tie keeps it, so this fixture's by= answers alike with
            // and without the join — as is_sorted_by/by above. The placement itself is
            // SequenceFunctionTest's.
            "sequence/by");

    /**
     * The rows red on C5q. EMPTY since T1 of {@code PLAN-merged-evaluation-table}: the channels
     * that carry a dataset name as a STRING to the resolver — {@code read_value(domain=)},
     * {@code referenced_dataset_variables(name=)}, the {@code var_*} {@code dataset=} kwarg — were
     * exact-case in this fixture ({@code exactInventory}; the product's resolvers upper-case every
     * name) until they resolved through the one dataset-name resolution
     * ({@code SplitDomainResolution.byName}: the exact name, else the inventory entry equal to it
     * ignoring letter case — owner 2026-09-28, names match case-insensitively). An exact set: a
     * channel that resolves a dataset name by its own rule reds here.
     */
    static final Set<String> C5Q_RED_THROUGH_THE_INVENTORY = Set.of();

    // ------------------------------------------------------------------
    // Table model
    // ------------------------------------------------------------------

    /** One parameter row of {@link #TABLE}. */
    record Row(String fn, String param, boolean name, @Nullable String probe,
            @Nullable String stringTwin, @Nullable String reason, @Nullable String c4Probe)
    {

        /** Whether the row is judged at all — fully probed, or C4-only (an {@code X:} row). */
        boolean judged()
        {
            return probe != null || c4Probe != null;
        }


        String id()
        {
            return fn + "/" + param;
        }


        boolean probed()
        {
            return probe != null;
        }


        boolean bool()
        {
            return probe != null && probe.startsWith("B:");
        }


        String template()
        {
            return java.util.Objects.requireNonNull(probe).substring(2);
        }
    }

    static List<Row> rows()
    {
        List<Row> out = new ArrayList<>();
        for (String line : TABLE.split("\n", -1))
        {
            if (line.isBlank())
            {
                continue;
            }
            String[] f = line.split("\\|", -1);
            assertEquals(4, f.length, "a table row has four cells: " + line);
            String fn = f[0].trim();
            String param = f[1].trim();
            String cls = f[2].trim();
            String spec = f[3].trim();
            assertTrue("N".equals(cls) || "-".equals(cls), "class is N or -: " + line);
            if ("-".equals(cls))
            {
                out.add(new Row(fn, param, false, null, null, spec, null));
                continue;
            }
            if (spec.startsWith("X:"))
            {
                // W3d of PLAN-merged-evaluation-table (the W0 "W3 probes"): an X: row may carry a
                // `; C4:<expr>` suffix — the one criterion a provider-channel parameter or a
                // selector can answer without its fixture: the bare name never reaches the join.
                String reason = spec.substring(2).trim();
                String c4 = null;
                int at = reason.indexOf(" ; C4:");
                if (at >= 0)
                {
                    c4 = reason.substring(at + " ; C4:".length()).trim();
                    reason = reason.substring(0, at).trim();
                    assertTrue(c4.startsWith("B:") || c4.startsWith("V:"),
                            "a C4 probe is B: or V: " + line);
                }
                out.add(new Row(fn, param, true, null, null, reason, c4));
                continue;
            }
            String probe = spec;
            String twin = null;
            int semi = spec.indexOf(" ; S:");
            if (semi >= 0)
            {
                probe = spec.substring(0, semi).trim();
                twin = spec.substring(semi + " ; S:".length()).trim();
            }
            assertTrue(probe.startsWith("B:") || probe.startsWith("V:"),
                    "a probe is B: or V: " + line);
            out.add(new Row(fn, param, true, probe, twin, null, null));
        }
        return out;
    }

    // ------------------------------------------------------------------
    // Roster guards
    // ------------------------------------------------------------------


    /**
     * R2-3: the stem-selecting {@code stem=} keyword compiles on exactly one accessor —
     * {@code label_template} — derived here as {@link #takesDatasetKwarg} derives {@code dataset=}.
     */
    private static boolean takesStemKwarg(MetadataAttribute attr)
    {
        try
        {
            NativeExprEvaluator.bindingProgram(CheckExpressionParser
                    .parse(attr.functionName() + "(\"S\", \"LIBRARY\", stem=\"*DT\")"));
            return true;
        }
        catch (RuntimeException _)
        {
            return false;
        }
    }


    /**
     * Whether {@code attr} takes the {@code dataset=} kwarg — DERIVED from the engine (T2 r1 L1): a
     * call carrying the kwarg either compiles or is refused by {@code metadataPlan}.
     */
    private static boolean takesDatasetKwarg(MetadataAttribute attr)
    {
        String arg = attr.scope() == MetadataAttribute.Scope.VARIABLE ? "\"S\"" : "\"P\"";
        try
        {
            NativeExprEvaluator.bindingProgram(CheckExpressionParser
                    .parse(attr.functionName() + "(" + arg + ", \"DATA\", dataset=\"J\")"));
            return true;
        }
        catch (RuntimeException _)
        {
            return false;
        }
    }


    /** The roster the table must equal: function name → declared parameter names, in order. */
    static SequencedMap<String, List<String>> roster()
    {
        SequencedMap<String, List<String>> out = new LinkedHashMap<>();
        for (FunctionDescriptor d : FunctionRegistry.all())
        {
            List<String> names = new ArrayList<>();
            for (Parameter p : d.parameters())
            {
                names.add(p.name());
            }
            out.put(d.name(), names.isEmpty() ? List.of("-") : names);
        }
        for (MetadataAttribute m : MetadataAttribute.values())
        {
            List<String> names = new ArrayList<>(List.of("name", "level"));
            if (takesDatasetKwarg(m))
            {
                names.add("dataset");
            }
            if (takesStemKwarg(m))
            {
                names.add("stem");
            }
            out.put(m.functionName(), names);
        }
        for (String marker : ExprCompiler.comparisonMarkers())
        {
            out.putIfAbsent(marker, List.of("x"));
        }
        for (Expr.BinOp op : Expr.BinOp.values())
        {
            out.put("op:" + op.name(), List.of("left", "right"));
        }
        return out;
    }


    private static SequencedMap<String, List<String>> tableRoster()
    {
        SequencedMap<String, List<String>> actual = new LinkedHashMap<>();
        for (Row r : rows())
        {
            actual.computeIfAbsent(r.fn(), _ -> new ArrayList<>()).add(r.param());
        }
        return actual;
    }


    private static void assertTableEqualsRoster()
    {
        SequencedMap<String, List<String>> expected = roster();
        SequencedMap<String, List<String>> actual = tableRoster();
        assertEquals(new TreeSet<>(expected.keySet()), new TreeSet<>(actual.keySet()),
                "the table's function set must equal registry ∪ MetadataAttribute ∪ markers ∪"
                        + " operators");
        for (Map.Entry<String, List<String>> e : expected.entrySet())
        {
            assertEquals(e.getValue(), actual.get(e.getKey()),
                    "declared parameters of " + e.getKey() + ", in order");
        }
    }


    @Test
    void tableEqualsTheDescriptorRoster()
    {
        assertTableEqualsRoster();
        // The derived dataset= set is the four DATA-level accessors
        // (ExprCompiler.crossDatasetField)
        // — pinned so a derivation that silently stopped compiling anything reds here.
        List<String> withDataset = new ArrayList<>();
        for (MetadataAttribute m : MetadataAttribute.values())
        {
            if (takesDatasetKwarg(m))
            {
                withDataset.add(m.functionName());
            }
        }
        assertEquals(List.of("var_label", "var_type", "var_length", "var_format"), withDataset);
        List<String> withStem = new ArrayList<>();
        for (MetadataAttribute m : MetadataAttribute.values())
        {
            if (takesStemKwarg(m))
            {
                withStem.add(m.functionName());
            }
        }
        assertEquals(List.of("label_template"), withStem,
                "R2-3: only label_template selects a stem");
    }


    /** The population pins (phase 0 census at corej 53ddce0) — an edit that empties a side reds. */
    @Test
    void populationIsPinned()
    {
        // +1 descriptor / +2 parameters / +1 accessor since PLAN-library-template-label-resolution
        // (matches_label_template(label, template) and label_template(…, "LIBRARY")).
        assertEquals(181, FunctionRegistry.all().size(),
                "registered descriptors (165 + any / all / none / joined, PLAN-cg0218; + 2"
                        + " column-status predicates, PLAN-present-empty-column-fold; + the nullary"
                        + " get_permitted_column_order, PLAN-permitted-addition-position; + union,"
                        + " PLAN-union-function / runbook W1a U1; + values,"
                        + " PLAN-elementwise-list-functions / runbook W1a E1; + contains_any,"
                        + " PLAN-engine-gap-list-elementwise / runbook W1b LE1'; + define_available,"
                        + " runbook W1b DP1a; + vlm_has_method / vlm_has_comment /"
                        + " vlm_origin_type / codelist_decode, runbook W1b DV; + sequence /"
                        + " is_prefix_of / is_not_prefix_of / is_increasing / collapse_runs,"
                        + " runbook W1b RO; + duration / duration_between, runbook W1b DO;"
                        + " + is_not_unique_member_set, runbook W1b SS1; + referenced_record_count /"
                        + " referenced_key_is_unique, runbook W1b VA; + ct_class_terms,"
                        + " PLAN-ct-class-exemption-data-rules CC1; - 26 retired names,"
                        + " PLAN-language-retirements phase 1; - invalid_date / invalid_duration,"
                        + " phase 3b; + is_increasing_by_date, PLAN-engine-limits-unowned EL5;"
                        + " + put / putn, PLAN-feature-engine-language EL3; + model_qualifier_label,"
                        + " PLAN-corej-engine-sdtm-increment-gaps G-400; + codetable_terms, G-350;"
                        + " + date_from_parts, PLAN-corej-engine-cdash-dates-scenarios P2;"
                        + " + model_qualifier_name, PLAN-engine-model-qualifier-fragment G-414;"
                        + " + define_variable_term_code, PLAN-corej-engine-pack-l-gaps EG-FSC-03;"
                        + " + pk_normalization / pk_unit_terms, U4; + collected_date_convention,"
                        + " P10b; + define_no_data_dataset_names, PLAN-engine-gap-define-has-no-data;"
                        + " + define_version, PLAN-engine-gap-define-version-accessor;"
                        + " + reference_terms, PLAN-feature-store-iso3166-countries;"
                        + " + rtrim, rule round 2026-11-SA RV-INT1 F1)");
        assertEquals(326,
                FunctionRegistry.all().stream().mapToInt(d -> d.parameters().size()).sum(),
                "declared parameters (283 + one each for any / all / none / joined + one each"
                        + " for var_is_single_value / var_is_all_missing + three for union + one for"
                        + " values + two for contains_any + two each for len / length /"
                        + " max_value_length (W1b BL1) + one each for the four W1b DV calls"
                        + " + six for sequence, two each for is_(not_)prefix_of, one each for"
                        + " is_increasing / collapse_runs, one by= each for is_last_in_group /"
                        + " empty_within_except_last_row / has_next_corresponding_record, W1b"
                        + " RO / SK; + one for duration and two for duration_between, W1b DO;"
                        + " + three for is_not_unique_member_set, W1b SS1; + one qualifiers= for"
                        + " referenced_dataset_variables, four for referenced_record_count and"
                        + " three for referenced_key_is_unique, W1b VA; - three ordering=,"
                        + " renamed in place to by=, runbook W4 OR2; + ct_class / ct_role of"
                        + " ct_class_terms, PLAN-ct-class-exemption-data-rules CC1; + ties on"
                        + " min_date / max_date / earliest_date / latest_date,"
                        + " PLAN-date-extreme-precision-tie DT4 (b); + keep_missings on"
                        + " referenced_key_is_unique, PLAN-corej-engine-followups-0e EF1 (b); - 46"
                        + " with the 26 retired names and - 3 retired parameter spellings, + 1"
                        + " case_sensitive= on contains / starts_with / ends_with / contains_any /"
                        + " contains_all, PLAN-corej-case-insensitive-compare CI-Q6 / CI-Q9;"
                        + " negative= on is_valid_duration, PLAN-language-retirements; - three with"
                        + " invalid_date / invalid_duration and - the positional value of"
                        + " is_unique_relationship, phase 3b; + filter= on referenced_record_count,"
                        + " PLAN-corej-landing-engine-gaps G-303; + five for is_increasing_by_date,"
                        + " PLAN-engine-limits-unowned EL5; + two each for put / putn,"
                        + " PLAN-feature-engine-language EL3; + instrument= on ct_class_terms and"
                        + " name on model_qualifier_label, PLAN-corej-engine-sdtm-increment-gaps"
                        + " G-351 / G-400; + codetable / key / role of codetable_terms, G-350; + core="
                        + " on get_column_order_from_library, PLAN-corej-engine-cdash-metadata"
                        + " CE-Q1; + format= on date / time / is_valid_date / is_complete_date /"
                        + " is_partial_date, PLAN-corej-engine-cdash-dates-scenarios C-2; + year /"
                        + " month / day of date_from_parts, P2; + label on model_qualifier_name,"
                        + " PLAN-engine-model-qualifier-fragment G-414; + library_domain= on"
                        + " get_column_order_from_library, name / core of"
                        + " referenced_library_variables, class of cdash_model_roots,"
                        + " PLAN-corej-engine-pack-l-gaps G-517 / EG-FSC-02 / G-513; + name of"
                        + " define_variable_term_code, EG-FSC-03; + code of pk_normalization and"
                        + " normalization of pk_unit_terms, U4; + list of reference_terms,"
                        + " PLAN-feature-store-iso3166-countries; + x of rtrim, rule round"
                        + " 2026-11-SA)");
        assertEquals(39, MetadataAttribute.values().length,
                "metadata accessors (28 + the three var_vlm_has_* coverage accessors,"
                        + " PLAN-stopped-rule-engine-fixes SR1; + var_vlm_origin_types,"
                        + " PLAN-vlm-origin-value-accessor VO1; + var_vlm_origin_types_without_method,"
                        + " PLAN-vlm-unmethoded-origin-accessor VU1; + ds_subclass,"
                        + " PLAN-corej-engine-followups-0e EF5 (a); + var_codelist_has_blank_value,"
                        + " PLAN-corej-engine-gaps-send G-205 (GS2 (b)); +"
                        + " var_vlm_origin_types_unexplained, PLAN-feature-engine-language EL6-VLM;"
                        + " + var_codelist_term_synonyms / var_codelist_term_pref_terms,"
                        + " PLAN-corej-engine-cdash-codelist-synonyms G-514; + ds_is_nonstandard,"
                        + " PLAN-corej-engine-pack-l-gaps EG-FSC-01)");
        assertEquals(Set.of("date", "date_part", "duration", "num", "time", "time_part"),
                new TreeSet<>(ExprCompiler.comparisonMarkers()),
                "comparison markers (+ duration, runbook W1b DO)");
        assertEquals(15, Expr.BinOp.values().length, "operators (14 + the substitution ~, W1b SX)");
        List<Row> rows = rows();
        long probed = rows.stream().filter(Row::probed).count();
        long nameClass = rows.stream().filter(Row::name).count();
        // +1 rtrim's x (rule round 2026-11-SA, RV-INT1 F1).
        assertEquals(271, nameClass,
                "name-bearing parameters in the hand table (265 + ~ left, W1b SX; + sequence's"
                        + " name / filter / group / by and the three by=, W1b RO / SK;"
                        + " + the three var_vlm_has_* names, PLAN-stopped-rule-engine-fixes SR1;"
                        + " + var_vlm_origin_types' name, PLAN-vlm-origin-value-accessor VO1;"
                        + " + var_vlm_origin_types_without_method's name,"
                        + " PLAN-vlm-unmethoded-origin-accessor VU1;"
                        + " + is_not_unique_member_set's members / group, W1b SS1; + the seven"
                        + " value-addressed parameters of referenced_record_count /"
                        + " referenced_key_is_unique, W1b VA; - the three ordering= rows, W4 OR2;"
                        + " + var_codelist_has_blank_value's name, gaps-send G-205;"
                        + " - the 35 rows of the retired names and parameter spellings,"
                        + " PLAN-language-retirements; - invalid_date's x, invalid_duration's x and"
                        + " is_unique_relationship's value, phase 3b; + referenced_record_count's"
                        + " filter, PLAN-corej-landing-engine-gaps G-303; + is_increasing_by_date's"
                        + " key / date / group / filter, PLAN-engine-limits-unowned EL5; + put /"
                        + " putn's x, PLAN-feature-engine-language EL3; + var_vlm_origin_types_"
                        + "unexplained's name, EL6-VLM; + ct_class_terms' instrument and"
                        + " model_qualifier_label's name, PLAN-corej-engine-sdtm-increment-gaps"
                        + " G-351 / G-400; + codetable_terms' key, G-350; + date_from_parts' year / month / day,"
                        + " PLAN-corej-engine-cdash-dates-scenarios P2; + model_qualifier_name's"
                        + " label, PLAN-engine-model-qualifier-fragment G-414; + the names of"
                        + " var_codelist_term_synonyms / _pref_terms,"
                        + " PLAN-corej-engine-cdash-codelist-synonyms G-514; + the name of"
                        + " referenced_library_variables, PLAN-corej-engine-pack-l-gaps EG-FSC-02;"
                        + " + define_variable_term_code's name, EG-FSC-03; + pk_normalization's"
                        + " code, U4)");
        // +1 rtrim's x (rule round 2026-11-SA, RV-INT1 F1).
        assertEquals(207, probed, "probed parameters in the hand table (212 + ~ left, W1b SX;"
                + " + sequence's four and the three by=, W1b RO / SK; + duration and duration_between's two, W1b DO;"
                + " + is_not_unique_member_set's members / group, W1b SS1; + the seven"
                + " value-addressed parameters, W1b VA; - the three ordering= rows, W4 OR2;"
                + " - 30 with the retired names, PLAN-language-retirements; - 3, phase 3b;"
                + " + 1 referenced_record_count's filter, G-303; + 4 is_increasing_by_date,"
                + " EL5; + put / putn's x, PLAN-feature-engine-language EL3; + date_from_parts' three, cdash-dates P2)");
        // T2 r1 L2: every unprobed name-bearing row states one of the three admitted reasons.
        List<String> unprobed = new ArrayList<>();
        for (Row r : rows)
        {
            if (r.name() && !r.probed())
            {
                String reason = String.valueOf(r.reason());
                assertTrue(reason.startsWith("provider") || reason.startsWith("selector")
                        || reason.startsWith("list-valued"), r.id() + ": " + reason);
                unprobed.add(r.id());
            }
        }
        assertEquals(64, unprobed.size(), "unprobed name-bearing rows (53 + the three"
                + " provider-backed var_vlm_has_* names, PLAN-stopped-rule-engine-fixes SR1;"
                + " + var_vlm_origin_types, PLAN-vlm-origin-value-accessor VO1;"
                + " + var_vlm_origin_types_without_method, PLAN-vlm-unmethoded-origin-accessor"
                + " VU1; + var_codelist_has_blank_value, PLAN-corej-engine-gaps-send G-205;"
                + " + var_vlm_origin_types_unexplained, PLAN-feature-engine-language EL6-VLM;"
                + " - the five list-valued / binding-only rows of the retired names,"
                + " PLAN-language-retirements; + ct_class_terms/instrument and"
                + " model_qualifier_label/name, LIBRARY-provider rows of"
                + " PLAN-corej-engine-sdtm-increment-gaps G-351 / G-400; + codetable_terms/key,"
                + " G-350; + model_qualifier_name/label, PLAN-engine-model-qualifier-fragment"
                + " G-414; + var_codelist_term_synonyms / _pref_terms, LIBRARY-provider rows of"
                + " PLAN-corej-engine-cdash-codelist-synonyms G-514; + define_variable_term_code,"
                + " a DEFINE-provider row of PLAN-corej-engine-pack-l-gaps EG-FSC-03;"
                + " + pk_normalization/code, a LIBRARY-provider row of U4): " + unprobed);
        // T2 r2 L5: the non-name class is pinned too — a row that flips to '-' to dodge a probe
        // moves this count. +1 for label_template's stem= keyword (R2-3), a static selector.
        // +4 for the quantifier family (PLAN-cg0218): any / all / none take joined(…), joined
        // takes a condition — none of the four slots can carry a column name itself. +1 for the
        // nullary get_permitted_column_order (PLAN-permitted-addition-position).
        // +3 for union's three list operands (PLAN-union-function, runbook W1a U1).
        // +6 for unit= / encoding= of len / length / max_value_length (runbook W1b BL1), +1 for
        // var_has_value_list's level, +1 for the nullary define_available (W1b DP1a / DV).
        // +8 for sequence's domain / keep_missings and the six list parameters of
        // is_(not_)prefix_of / is_increasing / collapse_runs (runbook W1b RO).
        // +1 for is_not_unique_member_set's keep_missings (runbook W1b SS1).
        // +1 for referenced_dataset_variables' qualifiers= (runbook W1b VA, V3).
        // +3 for the level slots of var_vlm_has_method / _comment / _origin
        // (PLAN-stopped-rule-engine-fixes SR1).
        // +2 for ct_class_terms' ct_class / ct_role (PLAN-ct-class-exemption-data-rules CC1).
        // +1 for var_vlm_origin_types' level (PLAN-vlm-origin-value-accessor VO1).
        // +4 for ties on min_date / max_date / earliest_date / latest_date
        // (PLAN-date-extreme-precision-tie DT4 (b)).
        // +1 for var_vlm_origin_types_without_method's level
        // (PLAN-vlm-unmethoded-origin-accessor VU1).
        // +1 for referenced_key_is_unique's keep_missings (PLAN-corej-engine-followups-0e EF1 (b)).
        // +2 for ds_subclass's name and level (PLAN-corej-engine-followups-0e EF5 (a)).
        // +1 for var_codelist_has_blank_value's level (PLAN-corej-engine-gaps-send G-205).
        // +5 for case_sensitive= on contains / starts_with / ends_with / contains_any /
        // contains_all (PLAN-corej-case-insensitive-compare CI-Q6 / CI-Q9).
        // +5 for format= on date / time / is_valid_date / is_complete_date / is_partial_date
        // (PLAN-corej-engine-cdash-dates-scenarios C-2).
        // +2 for the levels of var_codelist_term_synonyms / _pref_terms
        // (PLAN-corej-engine-cdash-codelist-synonyms G-514).
        // +2 for ds_is_nonstandard's name and level (PLAN-corej-engine-pack-l-gaps EG-FSC-01).
        // +1 for the nullary define_no_data_dataset_names (PLAN-engine-gap-define-has-no-data).
        // +1 for the nullary define_version (PLAN-engine-gap-define-version-accessor).
        // +1 for reference_terms' list (PLAN-feature-store-iso3166-countries).
        assertEquals(194, rows.stream().filter(r -> !r.name()).count(),
                "non-name rows (153 + the ~ literal, W1b SX; + 8, W1b RO; + 1, W1b VA;"
                        + " + 2 put / putn format, PLAN-feature-engine-language EL3;"
                        + " + 1 var_vlm_origin_types_unexplained level, EL6-VLM;"
                        + " + 3 var_vlm_has_* levels, SR1; + 2 ct_class_terms, CT CC1;"
                        + " + 1 var_vlm_origin_types level, VO1; + 4 ties, DT4 (b);"
                        + " + 1 var_vlm_origin_types_without_method level, VU1;"
                        + " + 1 referenced_key_is_unique keep_missings, EF1 (b);"
                        + " + 2 ds_subclass name / level, EF5 (a);"
                        + " + 1 var_codelist_has_blank_value level, gaps-send G-205;"
                        + " + 5 case_sensitive=, CI-Q6 / CI-Q9;" + " + 5 format=, cdash-dates C-2;"
                        + " - 14 of the retired names, + 1 is_valid_duration negative=,"
                        + " PLAN-language-retirements; - invalid_duration's negative=, phase 3b;"
                        + " + is_increasing_by_date's keep_missings, EL5;"
                        + " + codetable_terms' codetable / role, G-350;"
                        + " + 2 var_codelist_term_synonyms / _pref_terms levels, G-514;"
                        + " + library_domain=, referenced_library_variables' core,"
                        + " cdash_model_roots' class and the nullary cdash_model_timing_fields,"
                        + " PLAN-corej-engine-pack-l-gaps; + 2 ds_is_nonstandard name / level,"
                        + " EG-FSC-01; + pk_unit_terms' normalization, U4;"
                        + " + collected_date_convention's part, P10b;"
                        + " + the nullary define_no_data_dataset_names and define_version;"
                        + " + reference_terms' list, PLAN-feature-store-iso3166-countries)");
    }

    // ------------------------------------------------------------------
    // Fixtures: the primary P and the join J carry the IDENTICAL column set and data, joined
    // 1:1 on the dedicated key ID (column 0, never probed — T2 r1 L4).
    // ------------------------------------------------------------------

    /** Row 3 (0-based) is the row the unmatched variant drops from J. */
    private static final int UNMATCHED_ROW = 3;

    private static final Map<Character, String> COLUMN = Map.ofEntries(Map.entry('S', "S"),
            Map.entry('N', "N"), Map.entry('L', "L"), Map.entry('D', "D"), Map.entry('T', "T"),
            Map.entry('K', "K"), Map.entry('G', "G"), Map.entry('U', "U"), Map.entry('I', "I"),
            Map.entry('R', "R"));

    private static final Map<Character, DataValueType> TYPE = Map.ofEntries(
            Map.entry('S', DataValueType.STRING), Map.entry('N', DataValueType.DOUBLE),
            Map.entry('L', DataValueType.LONG), Map.entry('D', DataValueType.STRING),
            Map.entry('T', DataValueType.STRING), Map.entry('K', DataValueType.STRING),
            Map.entry('G', DataValueType.STRING), Map.entry('U', DataValueType.STRING),
            Map.entry('I', DataValueType.STRING), Map.entry('R', DataValueType.STRING));

    private static final String KEY = "ID";

    /**
     * The bare PARTNER of a probe ({@code #S} …) reads a twin column with the same data, never the
     * probed column itself — else rotating the probed column for C1j rotates the partner too and
     * the two spellings legitimately differ.
     */
    private static final Map<Character, String> PARTNER = Map.ofEntries(Map.entry('S', "S2"),
            Map.entry('N', "N2"), Map.entry('L', "L2"), Map.entry('D', "D2"), Map.entry('T', "T2"),
            Map.entry('K', "K"), Map.entry('G', "G"), Map.entry('U', "U"), Map.entry('I', "I"),
            Map.entry('R', "R"));

    @SuppressWarnings("ArrayRecordComponent")
    private record Col(String name, DataValueType type, Object[] values)
    {
    }

    private static Col col(char letter, Object... values)
    {
        return new Col(COLUMN.get(letter), TYPE.get(letter), values);
    }


    /**
     * The six-row fixture; {@code except} (0 = none) drops that column, {@code dflt} defaults row 3
     * of that column, {@code alter} gives that column a DIFFERENT value set (C1j, T2 r2 L3: a
     * rotation left order-invariant probes blind): every character cell gains a {@code zz} suffix,
     * every present number 100, a missing keeps its identity; {@code blank} defaults EVERY cell of
     * that column (the all-null variant {@code var_is_empty} needs).
     */
    private static List<Col> columns(char except, char dflt, char alter)
    {
        return columns(except, dflt, alter, '\0');
    }


    private static List<Col> columns(char except, char dflt, char alter, char blank)
    {
        List<Col> all = List.of(new Col(KEY, DataValueType.STRING, new Object[]
        {
                "i1", "i2", "i3", "i4", "i5", "i6"
        }), col('K', "k1", "k2", "k3", "k4", "k5", "k6"), col('S', "a", "b", "", "A", "b", "c,d"),
                col('N', 1.0, 2.5, MissingValue.MIS_UNKNOWN.asDouble(),
                        MissingValue.MIS_A.asDouble(), 1.0, 3.0),
                col('L', 1L, 2L, null, 3L, 1L, 2L),
                col('D', "2020-01-01", "2020-02-15", "", "2020-01", "2021-13-40",
                        "2020-01-01T10:00:00"),
                col('T', "10:00:00", "11:30", "", "25:00", "10:00:00", "09:15:30"),
                col('G', "g1", "g1", "g2", "g2", "g3", "g3"),
                col('U', "P1Y", "PX", "", "P1D", "PT1H", "P3Y"),
                col('I', "2020-01-01/2020-02-15", "2020-01/2020-02", "", "2020/2021-06",
                        "2020-01-01/2020-01-02", "2020-01-01/2020-01"),
                col('R', "J", "P", "", "J", "P", "J"));
        List<Col> out = new ArrayList<>();
        for (Col c : all)
        {
            char letter = c.name().charAt(0);
            if (c.name().equals(KEY))
            {
                out.add(c);
                continue;
            }
            if (PARTNER.get(letter).length() == 2)
            {
                // The twin: the same data under the partner name, never dropped / defaulted /
                // rotated.
                out.add(new Col(PARTNER.get(letter), c.type(), c.values().clone()));
            }
            if (letter == except)
            {
                continue;
            }
            Object[] v = c.values().clone();
            if (letter == dflt)
            {
                // The cell an unmatched join row reads (DatasetLookup.lookupValue →
                // DataValueSupport.defaultForType): "" for a character column, MIS for a numeric.
                v[UNMATCHED_ROW] = DataValueSupport.defaultForType(c.type()).getValue();
            }
            if (letter == alter)
            {
                for (int i = 0; i < v.length; i++)
                {
                    v[i] = altered(c.type(), v[i]);
                }
            }
            if (letter == blank)
            {
                Object dflt0 = DataValueSupport.defaultForType(c.type()).getValue();
                for (int i = 0; i < v.length; i++)
                {
                    v[i] = dflt0;
                }
            }
            out.add(new Col(c.name(), c.type(), v));
        }
        return out;
    }


    /** A cell of a DIFFERENT value set, same shape: {@code zz}-suffixed / +100 / a missing kept. */
    private static @Nullable Object altered(DataValueType type, @Nullable Object value)
    {
        if (value == null)
        {
            return null;
        }
        if (type == DataValueType.STRING)
        {
            return value + "zz";
        }
        if (value instanceof Double d)
        {
            return Double.isNaN(d) ? d : d + 100;
        }
        if (value instanceof Long l)
        {
            return l + 100;
        }
        return value;
    }


    private static IDataTable table(String name, List<Col> cols, boolean dropUnmatchedRow)
    {
        return table(name, cols, dropUnmatchedRow, false);
    }


    /** {@code lowerNames}: the DATA spells its column names in lower case (C5c). */
    private static IDataTable table(String name, List<Col> cols, boolean dropUnmatchedRow,
            boolean lowerNames)
    {
        int rc = cols.get(0).values().length - (dropUnmatchedRow ? 1 : 0);
        CachedDataTableColumn[] cc = new CachedDataTableColumn[cols.size()];
        DataTableColumnMeta[] mm = new DataTableColumnMeta[cols.size()];
        for (int i = 0; i < cols.size(); i++)
        {
            Col c = cols.get(i);
            cc[i] = new CachedDataTableColumn(i, c.type());
            String colName = lowerNames ? c.name().toLowerCase(Locale.ROOT) : c.name();
            mm[i] = DataTableColumnMeta.builder().index(i).name(colName).label(colName)
                    .type(c.type()).length(8).build();
            for (int r = 0; r < c.values().length; r++)
            {
                if (dropUnmatchedRow && r == UNMATCHED_ROW)
                {
                    continue;
                }
                cc[i].addElement(c.values()[r]);
            }
            cc[i].complete();
        }
        return new ColumnCachedDataTable(DataTableMeta.builder().name(name).label(name).columns(mm)
                .rowCount(rc).totalRowCount(rc).build(), cc);
    }


    /** P, or P without column {@code except}, or P with column {@code dflt} defaulted at row 3. */
    private static IDataTable primary(char except, char dflt)
    {
        return table("P", columns(except, dflt, '\0'), false);
    }


    private static IDataTable joined(char except, boolean dropUnmatchedRow)
    {
        return table("J", columns(except, '\0', '\0'), dropUnmatchedRow);
    }


    /**
     * J with DIFFERENT metadata on the probed column (type, label, length) — the sensitivity
     * fixture of the {@code dataset=} rows, which read the inventory's metadata, not the join.
     */
    private static IDataTable joinedWithOtherMetadata(String column)
    {
        List<Col> cols = new ArrayList<>();
        for (Col c : columns('\0', '\0', '\0'))
        {
            cols.add(c.name().equals(column) ? new Col(c.name(), DataValueType.LONG, new Object[]
            {
                    1L, 2L, 3L, 4L, 5L, 6L
            }) : c);
        }
        int rc = 6;
        CachedDataTableColumn[] cc = new CachedDataTableColumn[cols.size()];
        DataTableColumnMeta[] mm = new DataTableColumnMeta[cols.size()];
        for (int i = 0; i < cols.size(); i++)
        {
            Col c = cols.get(i);
            boolean probed = c.name().equals(column);
            cc[i] = new CachedDataTableColumn(i, c.type());
            mm[i] = DataTableColumnMeta.builder().index(i).name(c.name())
                    .label(probed ? c.name() + " of J" : c.name()).type(c.type())
                    .length(probed ? 9 : 8).build();
            for (int r = 0; r < rc; r++)
            {
                cc[i].addElement(c.values()[r]);
            }
            cc[i].complete();
        }
        return new ColumnCachedDataTable(DataTableMeta.builder().name("J").label("J").columns(mm)
                .rowCount(rc).totalRowCount(rc).build(), cc);
    }


    /**
     * The context of the UNQUALIFIED side: the study inventory holds P and J (an exact-case
     * resolver, so {@code domain="J"} resolves on both sides alike), and no join.
     */
    private static EvaluationContext ctx(IDataTable p, IDataTable j, String exprText)
    {
        return ctx(p, j, false, exprText, "J");
    }


    /** The context of the QUALIFIED side: the inventory plus the join over ID. */
    private static EvaluationContext joinedCtx(IDataTable p, IDataTable j, String exprText)
    {
        return ctx(p, j, true, exprText, "J");
    }


    /**
     * {@code joinName}: the name the join AND the inventory register J under. ⚠ For a {@code @DS}
     * row and for {@code domain="J"} probes the qualifier travels as a STRING through the
     * inventory, so C5q measures the dataset-name resolution there (the resolver below is exact;
     * {@code SplitDomainResolution.byName} matches ignoring case since T1), not the join map's (T2
     * r1 L6).
     */
    private static EvaluationContext ctx(IDataTable p, IDataTable j, boolean joinIt,
            String exprText, String joinName)
    {
        Set<String> numeric = TypeExpectations.of(List.of(CheckExpressionParser.parse(exprText)))
                .numericDefaultColumns();
        Map<String, IDataTable> byName = new LinkedHashMap<>();
        byName.put("P", p);
        byName.put(joinName, j);
        DatasetResolver resolver = byName::get;
        Map<String, JoinLookup> joins = new LinkedHashMap<>();
        if (joinIt)
        {
            joins.put(joinName, ExecCalls.viewLookup(p, joinName, j, List.of(KEY)));
        }
        return EvaluationContext.builder().table(p).datasetResolver(resolver)
                .mergedView(ExecCalls.joinsView(joins)).numericExpectedColumns(numeric)
                .ruleId("QNU").domainName("P").build();
    }

    // ------------------------------------------------------------------
    // Outcomes
    // ------------------------------------------------------------------

    /**
     * What a probe answered: the verdict bits, the rendered cells, a compile-time refusal
     * ({@code LOAD}: the parse / compile step, which is what the loader turns into a rule's load
     * error) or a run-time error ({@code ERROR}).
     */
    record Outcome(String kind, String detail)
    {

        boolean error()
        {
            return "ERROR".equals(kind) || "LOAD".equals(kind);
        }


        /**
         * The qualified spelling refused at COMPILE time by a message that names the qualified
         * spelling AND, outside it, the bare one (T2 r1 M2) — a loud refusal with the remedy.
         */
        boolean refusedFor(String dotted, String bare)
        {
            // T2 r2 M1: the remedy is the exact token "bare (<name>)" — a substring test let a
            // one-letter name match the function's own text ("Grouping" contains G).
            // A string-literal argument's remedy is the quoted spelling, bare ("S").
            return "LOAD".equals(kind) && detail.contains(dotted)
                    && (detail.contains("bare (" + bare + ")")
                            || detail.contains("bare (\"" + bare + "\")"));
        }
    }

    private static Outcome evaluate(String exprText, boolean bool, EvaluationContext c)
    {
        Expr expr;
        BindingProgram binding;
        try
        {
            // The COMPILE step — the seam the loader turns into a rule's load error. A boolean
            // probe compiles as a condition binding here and is evaluated through the
            // evaluator's own program cache below; a refusal of either kind lands as LOAD.
            expr = CheckExpressionParser.parse(exprText);
            binding = NativeExprEvaluator.bindingProgram(expr);
        }
        catch (RuntimeException ex)
        {
            return new Outcome("LOAD", ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
        try
        {
            if (bool)
            {
                BitSet bits = NativeExprEvaluator.evaluate(expr, c);
                return new Outcome("BITS", bits.toString());
            }
            Vector v = binding.evaluate(EvalRun.fullRange(c));
            StringBuilder sb = new StringBuilder();
            sb.append("declared=").append(v.declaredType());
            for (int r = 0; r < c.rowCount(); r++)
            {
                TypedValue tv = v.value(r);
                sb.append(" [").append(r).append(':').append(tv.type()).append('|')
                        .append(tv.missing()).append('|')
                        .append(tv.missing() != null ? "" : String.valueOf(tv.present()))
                        .append(']');
            }
            return new Outcome("VALUES", sb.toString());
        }
        catch (RuntimeException ex)
        {
            return new Outcome("ERROR", ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
    }


    /** The probed letter of a template ({@code @S} → 'S'); {@code @DS} rows probe the kwarg. */
    private static char probedLetter(String template)
    {
        int at = template.indexOf('@');
        assertTrue(at >= 0, "a probe names its probed reference with @: " + template);
        return template.startsWith("@DS", at) ? 'S' : template.charAt(at + 1);
    }


    /** The template with the probed reference spelled {@code probed} and the others bare. */
    private static String spell(String template, String probed, String datasetKwarg)
    {
        String out = template.replace("@DS", datasetKwarg);
        for (Map.Entry<Character, String> e : COLUMN.entrySet())
        {
            out = out.replace("#" + e.getKey(), PARTNER.get(e.getKey()));
            out = out.replace("@" + e.getKey(), probed);
        }
        return out;
    }


    private static Rule ruleDeclaring(String joinName)
    {
        Rule rule = new Rule();
        MatchDataset md = new MatchDataset();
        md.setName(joinName);
        md.setKeys(List.of(KEY));
        rule.setMatchDatasets(List.of(md));
        return rule;
    }


    private static String stageAKinds(String exprText, boolean bool, String declaredJoin)
    {
        try
        {
            Expr expr = CheckExpressionParser
                    .parse(bool ? exprText : "not empty(" + exprText + ")");
            SequencedMap<Severity, Expr> levels = new LinkedHashMap<>();
            levels.put(Severity.ERROR, expr);
            List<String> kinds = new ArrayList<>();
            for (StageAFinding f : StageAChecker.check(ruleDeclaring(declaredJoin), levels)
                    .findings())
            {
                kinds.add(f.kind().name());
            }
            kinds.sort(null);
            return kinds.toString();
        }
        catch (RuntimeException ex)
        {
            return "ERROR " + ex.getClass().getSimpleName();
        }
    }


    private static String level(String exprText)
    {
        try
        {
            return String.valueOf(DomainScan.infer(CheckExpressionParser.parse(exprText),
                    BindingDomains.forRule(ruleDeclaring("J"))));
        }
        catch (RuntimeException ex)
        {
            return "ERROR " + ex.getClass().getSimpleName();
        }
    }

    // ------------------------------------------------------------------
    // The differential
    // ------------------------------------------------------------------


    /**
     * The red criteria of one row, in criterion order. {@code PROBE}: the unqualified spelling
     * itself fails; {@code REFUSED}: the qualified spelling is refused at compile time naming the
     * bare one (N5) — C4, C7 and C8 are judged BEFORE that shortcut (T2 r1 M3); {@code BLIND}: the
     * probe cannot distinguish the join from no join on this fixture (T2 r1 M1).
     */
    static SequencedMap<String, String> redCriteria(Row row)
    {
        SequencedMap<String, String> red = new LinkedHashMap<>();
        if (row.probe() == null)
        {
            return c4Only(row, red);
        }
        String t = row.template();
        boolean bool = row.bool();
        char letter = probedLetter(t);
        boolean kwarg = t.contains("@DS");
        String bareName = COLUMN.get(letter);
        String dottedName = kwarg ? bareName : "J." + bareName;
        String bare = spell(t, bareName, "");
        String dotted = spell(t, dottedName, ", dataset=\"J\"");

        IDataTable p = primary('\0', '\0');
        IDataTable j = joined('\0', false);
        Outcome bareC1 = evaluate(bare, bool, ctx(p, j, bare));
        if (bareC1.error())
        {
            red.put("PROBE", "the unqualified spelling fails: " + bareC1.detail());
            return red;
        }
        // C4 — the bare name never reaches the join (UVC unqualified): the column absent from
        // the primary and present in the joined J reads the same with and without the join.
        IDataTable pAbsent = primary(letter, '\0');
        compare(red, "C4", evaluate(bare, bool, ctx(pAbsent, j, bare)),
                evaluate(bare, bool, joinedCtx(pAbsent, j, bare)));
        // C7 — the level calculus sees both spellings alike (D32a).
        if (!level(bare).equals(level(dotted)) || level(bare).startsWith("ERROR")
                || level(dotted).startsWith("ERROR"))
        {
            red.put("C7", level(bare) + " vs " + level(dotted));
        }
        // C8 — Stage A files the same finding kinds for both spellings (D97b), and neither side
        // may be a checker failure or an error (T2 r1 M4: two failures would compare equal).
        String kindsBare = stageAKinds(bare, bool, "J");
        String kindsDotted = stageAKinds(dotted, bool, "J");
        if (!kindsBare.equals(kindsDotted) || kindsBare.contains("CHECKER_FAILURE")
                || kindsBare.startsWith("ERROR") || kindsDotted.startsWith("ERROR"))
        {
            red.put("C8", kindsBare + " vs " + kindsDotted);
        }
        Outcome dottedC1 = evaluate(dotted, bool, joinedCtx(p, j, dotted));
        if (dottedC1.refusedFor(dottedName, kwarg ? "dataset" : bareName))
        {
            red.put("REFUSED", dottedC1.detail());
            return red;
        }
        compare(red, "C1", bareC1, dottedC1);
        // SENS — the probe can see the join: through the join vs with the join unreachable (the
        // absent default) must differ, else nothing below measures anything (T2 r1 M1). A
        // dataset= row reads the inventory's METADATA, not the join: its sensitivity is a J whose
        // probed column carries other metadata.
        Outcome insensitive = kwarg
                ? evaluate(dotted, bool,
                        joinedCtx(p, joinedWithOtherMetadata(PARTNER.get(letter)), dotted))
                : evaluate(dotted, bool, ctx(p, j, dotted));
        if (dottedC1.equals(insensitive))
        {
            red.put("BLIND",
                    (kwarg ? "J's other metadata is invisible: " : "with and without the join: ")
                            + dottedC1.detail());
        }
        // C1j — the qualified spelling reads the JOIN, not a like-named primary column (T2 r1
        // H1, r2 L3): P's probed column carries a DIFFERENT value set (then every cell at its
        // default), J is canonical, the answer must still be the canonical one.
        IDataTable pAltered = table("P", columns('\0', '\0', letter), false);
        compare(red, "C1j", bareC1, evaluate(dotted, bool, joinedCtx(pAltered, j, dotted)));
        IDataTable pBlank = table("P", columns('\0', '\0', '\0', letter), false);
        compare(red, "C1j", bareC1, evaluate(dotted, bool, joinedCtx(pBlank, j, dotted)));
        // C2 — the unmatched row of the join reads the column's type default (D72a-1): the
        // primary carries that default at row 3 on BOTH sides, the join lacks row 3's key.
        IDataTable pDefaulted = primary('\0', letter);
        IDataTable jUnmatched = joined('\0', true);
        compare(red, "C2", evaluate(bare, bool, ctx(pDefaulted, jUnmatched, bare)),
                evaluate(dotted, bool, joinedCtx(pDefaulted, jUnmatched, dotted)));
        // C3 — the column absent on both sides reads the authored default (D76 / NF §3a).
        IDataTable jAbsent = joined(letter, false);
        compare(red, "C3", evaluate(bare, bool, ctx(pAbsent, jAbsent, bare)),
                evaluate(dotted, bool, joinedCtx(pAbsent, jAbsent, dotted)));
        // C5c — the column part matched ignoring case (CIT §1): the DATA spells its column
        // names in lower case, both spellings are written as authored. The RULE-side case is
        // deliberately not part of C5c: a bare lower-case spelling (`s`) cannot be written at
        // all (OperandClassifier reads it as a built-in), while the dotted `J.s` can since T2 r1
        // (the classifier's column half is any-case) — an asymmetry of the language, not of a
        // resolver, so the data side is the only comparable channel (T2 r2 L6).
        IDataTable pLower = table("P", columns('\0', '\0', '\0'), false, true);
        IDataTable jLower = table("J", columns('\0', '\0', '\0'), false, true);
        compare(red, "C5c", evaluate(bare, bool, ctx(pLower, jLower, bare)),
                evaluate(dotted, bool, joinedCtx(pLower, jLower, dotted)));
        // C5q — the QUALIFIER matched ignoring case (N2, ruled by P-19 / MET #6): the join is
        // declared / registered under the lower-case name "j", the probe spells "J.".
        compare(red, "C5q", bareC1, evaluate(dotted, bool, ctx(p, j, true, dotted, "j")));
        // C9 — the string form resolves like the reference form (UNIFORMITY).
        if (row.stringTwin() != null)
        {
            String twinBare = spell(row.stringTwin(), bareName, "");
            String twinDotted = spell(row.stringTwin(), dottedName, "");
            compare(red, "C9", bareC1, evaluate(twinBare, bool, ctx(p, j, twinBare)));
            compare(red, "C9", dottedC1, evaluate(twinDotted, bool, joinedCtx(p, j, twinDotted)));
            // W3d (the W0 "W3 probes"): the string twin's bare name never reaches the join either
            // — absent from the primary, present in J, the same answer with and without the join
            compare(red, "C9", evaluate(twinBare, bool, ctx(pAbsent, j, twinBare)),
                    evaluate(twinBare, bool, joinedCtx(pAbsent, j, twinBare)));
        }
        return red;
    }


    /**
     * The C4-only judgement of an {@code X:} row carrying a {@code C4:} probe (W3d): the bare name,
     * absent from the primary and present in the joined J, answers the same with and without the
     * join (UVC unqualified — a bare name reaches only the primary and its SUPP qualifiers); the
     * bare spelling must compile (a load error is a PROBE defect, never a pass).
     */
    private static SequencedMap<String, String> c4Only(Row row, SequencedMap<String, String> red)
    {
        String t = java.util.Objects.requireNonNull(row.c4Probe()).substring(2);
        boolean bool = row.c4Probe().startsWith("B:");
        char letter = probedLetter(t);
        String bareName = COLUMN.get(letter);
        String bare = spell(t, bareName, "");
        IDataTable j = joined('\0', false);
        IDataTable pAbsent = primary(letter, '\0');
        Outcome without = evaluate(bare, bool, ctx(pAbsent, j, bare));
        if ("LOAD".equals(without.kind()))
        {
            red.put("PROBE", "the C4 probe does not compile: " + without.detail());
            return red;
        }
        compare(red, "C4", without, evaluate(bare, bool, joinedCtx(pAbsent, j, bare)));
        return red;
    }


    private static void compare(Map<String, String> red, String criterion, Outcome bare,
            Outcome dotted)
    {
        if (!bare.equals(dotted))
        {
            red.putIfAbsent(criterion, bare.detail() + "  <>  " + dotted.detail());
        }
    }


    /** The measured red set over the table, as {@code id → criterion → detail}. */
    static SequencedMap<String, SequencedMap<String, String>> measure(List<Row> rows)
    {
        SequencedMap<String, SequencedMap<String, String>> out = new TreeMap<>();
        for (Row row : rows)
        {
            if (!row.judged())
            {
                continue;
            }
            SequencedMap<String, String> red = redCriteria(row);
            if (!red.isEmpty())
            {
                out.put(row.id(), red);
            }
        }
        return out;
    }


    /** {@link #EXPECTED_RED} parsed: {@code id → (criteria, finding)}. */
    static SequencedMap<String, String> expectedRed()
    {
        SequencedMap<String, String> out = new TreeMap<>();
        for (String line : EXPECTED_RED.split("\n", -1))
        {
            if (line.isBlank())
            {
                continue;
            }
            String[] f = line.split("\\|", -1);
            assertEquals(3, f.length, "an exemption row is id | criteria | finding: " + line);
            String prev = out.put(f[0].trim(), f[1].trim() + " → " + f[2].trim());
            assertNull(prev, "one exemption row per parameter: " + line);
        }
        return out;
    }


    @Test
    void everyProbedParameterIsUniformExceptTheRecordedRows()
    {
        List<Row> rows = rows();
        SequencedMap<String, SequencedMap<String, String>> measured = measure(rows);
        // The qualifier-case criterion (C5q, N2 ruled by P-19 / MET #6) and the blind rows (a
        // fixture property) have their own exact ratchet below, so they are lifted out here.
        SequencedMap<String, String> actual = new TreeMap<>();
        StringBuilder details = new StringBuilder();
        for (Map.Entry<String, SequencedMap<String, String>> e : measured.entrySet())
        {
            SequencedMap<String, String> red = new LinkedHashMap<>(e.getValue());
            red.remove("C5q");
            red.remove("BLIND");
            if (red.isEmpty())
            {
                continue;
            }
            assertFalse(red.containsKey("PROBE"), e.getKey() + ": " + red.get("PROBE"));
            actual.put(e.getKey(), String.join(",", red.keySet()));
            details.append('\n').append(e.getKey()).append(" → ").append(red);
        }
        SequencedMap<String, String> expected = new TreeMap<>();
        for (Map.Entry<String, String> e : expectedRed().entrySet())
        {
            expected.put(e.getKey(), e.getValue().substring(0, e.getValue().indexOf(" → ")));
        }
        assertEquals(expected, actual,
                "the measured red set must equal EXPECTED_RED exactly"
                        + " (a fixed row is removed, a new divergence is recorded with its finding)"
                        + details);
    }


    @Test
    void theBlindAndQualifierCaseRatchetsAreExact()
    {
        List<Row> rows = rows();
        SequencedMap<String, SequencedMap<String, String>> measured = measure(rows);
        Set<String> blind = new TreeSet<>();
        Set<String> redC5q = new TreeSet<>();
        Set<String> expectedC5q = new TreeSet<>();
        int judgedC5q = 0;
        for (Row row : rows)
        {
            if (!row.probed())
            {
                continue;
            }
            SequencedMap<String, String> red = measured.getOrDefault(row.id(),
                    new LinkedHashMap<>());
            if (red.containsKey("REFUSED") || red.containsKey("PROBE"))
            {
                continue;
            }
            if (red.containsKey("BLIND"))
            {
                blind.add(row.id());
            }
            if (red.containsKey("C5q"))
            {
                redC5q.add(row.id());
            }
            if (C5Q_RED_THROUGH_THE_INVENTORY.contains(row.id()))
            {
                expectedC5q.add(row.id());
            }
            else if (!red.containsKey("BLIND"))
            {
                judgedC5q++;
            }
        }
        assertEquals(new TreeSet<>(BLIND_ON_THIS_FIXTURE), blind,
                "the probes that cannot see the join on this fixture — exactly the listed ones");
        assertEquals(expectedC5q, redC5q,
                "C5q (qualifier case) is RULED (P-19 / MET #6, W3d): a lower-case qualifier"
                        + " resolves the join declared in upper case at every site; only the"
                        + " inventory-exact rows of this fixture may red (C5Q_RED_THROUGH_THE_"
                        + "INVENTORY, an exact set)");
        assertTrue(judgedC5q > C5Q_POPULATION_FLOOR,
                "the C5q population is not vacuous: " + judgedC5q);
    }

    // ------------------------------------------------------------------
    // Permanent controls — the detector must be shown to fire.
    // ------------------------------------------------------------------

    private static final String STUB = "__primary_only_probe__";

    private static final String STRIP_STUB = "__strip_qualifier_probe__";

    private static final String STRIP_LEN_STUB = "__strip_qualifier_max_len__";

    private static ColumnVector primaryColumn(EvalRun run, String name)
    {
        DataTableMeta meta = run.ctx().getTable().getMetaData();
        int idx = meta.getColumnIndex(name);
        return idx < 0 ? null
                : new ColumnVector(name, run.ctx().getTable().getColumn(idx),
                        meta.getColumn(idx).getType());
    }


    /** A function that resolves its argument's AUTHORED name against the primary table. */
    private static FunctionDescriptor primaryOnlyStub()
    {
        EvalFunction fn = (run, args) ->
        {
            Vector arg = args.get(0);
            String name = arg == null ? null : arg.gatedName();
            ColumnVector v = name == null ? null : primaryColumn(run, name);
            return v == null ? ConstVector.of("") : v;
        };
        return new FunctionDescriptor(STUB,
                List.of(Parameter.required("x",
                        net.cumba.corej.core.expr.typed.ExprType.Unknown.UNKNOWN)),
                FunctionKind.VALUE, fn);
    }


    /**
     * A function that STRIPS the qualifier and reads the primary's like-named column — exactly the
     * defect H1 names: invisible to every criterion but C1j while P and J carry the same data.
     */
    private static FunctionDescriptor stripQualifierStub()
    {
        EvalFunction fn = (run, args) ->
        {
            Vector arg = args.get(0);
            String name = arg == null ? null : arg.gatedName();
            if (name == null)
            {
                return ConstVector.of("");
            }
            String bare = name.substring(name.indexOf('.') + 1);
            ColumnVector v = primaryColumn(run, bare);
            return v == null ? ConstVector.of("") : v;
        };
        return new FunctionDescriptor(STRIP_STUB,
                List.of(Parameter.required("x",
                        net.cumba.corej.core.expr.typed.ExprType.Unknown.UNKNOWN)),
                FunctionKind.VALUE, fn);
    }


    @Test
    void aPrimaryOnlyStubRedsTheDifferential()
    {
        FunctionRegistry.register(primaryOnlyStub());
        try
        {
            Row stub = new Row(STUB, "x", true, "V:" + STUB + "(@S)", null, null, null);
            // The control is a REAL divergence in the detector's own terms (T2 r1 L3): measure()
            // — the judged filter, the non-empty-red filter, the id key — reports the stub row,
            // and the stub is no row of the table. measure() is a per-row map with no state
            // across rows, so this is exactly "the measured set over the table plus the stub
            // differs from the table alone by this row", without the two whole-table passes
            // that statement used to cost (the table's own measured set is pinned by
            // everyProbedParameterIsUniformExceptTheRecordedRows).
            SequencedMap<String, SequencedMap<String, String>> measured = measure(List.of(stub));
            assertEquals(Set.of(STUB + "/x"), measured.keySet());
            assertTrue(rows().stream().noneMatch(r -> r.id().equals(stub.id())),
                    "the stub is no row of the table");
            SequencedMap<String, String> red = measured.get(stub.id());
            assertTrue(red.containsKey("C1"), "a primary-only function must red C1: " + red);
            assertTrue(red.containsKey("C2"), "… and C2: " + red);
            assertFalse(red.containsKey("PROBE"), red.toString());
        }
        finally
        {
            FunctionRegistry.unregister(STUB);
        }
    }

    private static final String JOIN_FALLBACK_STUB = "__join_fallback_probe__";

    /**
     * A function taking a column name as TEXT that reads a bare name the primary lacks out of the
     * FIRST join (the deleted 2026-09-21 fallback, {@code UVC unqualified}) — the defect C4 names,
     * planted so the C4-only rows (W3d) are shown to be judged by a detector that can fire. The
     * string channel, because a folded absent reference carries no gated name: a function reading
     * its argument vector can never reach a join for an absent bare name, by construction.
     */
    private static FunctionDescriptor joinFallbackStub()
    {
        EvalFunction fn = (run, args) ->
        {
            // the STRING channel: a folded absent reference carries no gated name (by design),
            // so only a function taking the name as text can reach a join for an absent one
            Vector arg = args.get(0);
            String name = arg == null ? null : arg.asString(0);
            ColumnVector own = name == null || name.isEmpty() ? null : primaryColumn(run, name);
            if (own != null || name == null || name.isEmpty() || run.ctx().joins().isEmpty())
            {
                return own == null ? ConstVector.of("") : own;
            }
            JoinLookup lookup = run.ctx().joins().values().iterator().next();
            IDataTable table = run.ctx().getTable();
            net.cumba.datatable.IDataTableColumn column = new net.cumba.datatable.AbstractDataTableColumn(
                    0)
            {

                @Override
                public long getRowCount()
                {
                    return table.getRowCount();
                }


                @Override
                public @Nullable Object getValue(long aRow)
                {
                    return getDataValue(aRow).getValue();
                }


                @Override
                public net.cumba.datatable.values.IDataValue getDataValue(long aRow)
                {
                    return lookup.lookupValue(table, aRow, name, false);
                }
            };
            return new ColumnVector(name, column, DataValueType.STRING);
        };
        return new FunctionDescriptor(JOIN_FALLBACK_STUB,
                List.of(Parameter.required("x",
                        net.cumba.corej.core.expr.typed.ExprType.Unknown.UNKNOWN)),
                FunctionKind.VALUE, fn);
    }


    /** W3d: a C4-only row's detector fires — a join fallback for an absent bare name reds C4. */
    @Test
    void aJoinFallbackStubRedsC4OnAC4OnlyRow()
    {
        FunctionRegistry.register(joinFallbackStub());
        try
        {
            Row stub = new Row(JOIN_FALLBACK_STUB, "x", true, null, null, "X:stub",
                    "V:" + JOIN_FALLBACK_STUB + "(\"@S\")");
            SequencedMap<String, String> red = redCriteria(stub);
            assertEquals(Set.of("C4"), red.keySet(), red.toString());
            // and the fully probed row of the same stub reds C4 as well (C4 is judged there too)
            Row probed = new Row(JOIN_FALLBACK_STUB, "x", true,
                    "V:" + JOIN_FALLBACK_STUB + "(\"@S\")", null, null, null);
            assertTrue(redCriteria(probed).containsKey("C4"), redCriteria(probed).toString());
        }
        finally
        {
            FunctionRegistry.unregister(JOIN_FALLBACK_STUB);
        }
    }


    /** H1: a qualified reference resolved against the PRIMARY is caught by C1j alone. */
    @Test
    void aStripQualifierStubRedsExactlyC1j()
    {
        FunctionRegistry.register(stripQualifierStub());
        try
        {
            Row stub = new Row(STRIP_STUB, "x", true, "V:" + STRIP_STUB + "(@S)", null, null, null);
            SequencedMap<String, String> red = new LinkedHashMap<>(redCriteria(stub));
            // C5q is independent of the stub: under an unreachable join the argument vector
            // carries no authored name at all, so the stub answers "" there as any function does.
            red.remove("C5q");
            assertEquals(Set.of("C1j"), red.keySet(),
                    "with P and J identical every other criterion is satisfied by reading the"
                            + " primary — C1j is the one that sees it: " + red);
        }
        finally
        {
            FunctionRegistry.unregister(STRIP_STUB);
        }
    }


    /**
     * A function that strips the qualifier and answers an ORDER-INVARIANT fact of the primary's
     * like-named column (its longest text) — blind to a rotation, caught by the altered value set
     * (T2 r2 L3).
     */
    private static FunctionDescriptor stripQualifierMaxLenStub()
    {
        EvalFunction fn = (run, args) ->
        {
            Vector arg = args.get(0);
            String name = arg == null ? null : arg.gatedName();
            ColumnVector v = name == null ? null
                    : primaryColumn(run, name.substring(name.indexOf('.') + 1));
            long max = 0;
            if (v != null)
            {
                for (int r = 0; r < run.ctx().rowCount(); r++)
                {
                    max = Math.max(max, v.asString(r).length());
                }
            }
            return ConstVector.of(max);
        };
        return new FunctionDescriptor(STRIP_LEN_STUB,
                List.of(Parameter.required("x",
                        net.cumba.corej.core.expr.typed.ExprType.Unknown.UNKNOWN)),
                FunctionKind.VALUE, fn);
    }


    @Test
    void anOrderInvariantStripQualifierStubRedsC1j()
    {
        FunctionRegistry.register(stripQualifierMaxLenStub());
        try
        {
            Row stub = new Row(STRIP_LEN_STUB, "x", true, "V:" + STRIP_LEN_STUB + "(@S)", null,
                    null, null);
            SequencedMap<String, String> red = new LinkedHashMap<>(redCriteria(stub));
            red.remove("C5q");
            assertEquals(Set.of("C1j"), red.keySet(), red.toString());
        }
        finally
        {
            FunctionRegistry.unregister(STRIP_LEN_STUB);
        }
    }


    /** T2 r2 M1: the refusal detector needs the exact remedy token — stripping it reds. */
    @Test
    void theRefusalDetectorNeedsTheExactRemedyToken()
    {
        assertTrue(new Outcome("LOAD",
                "argument 'group' of 'max' names the qualified J.G — write it bare (G)")
                        .refusedFor("J.G", "G"));
        assertFalse(new Outcome("LOAD",
                "argument 'group' of 'max' names the qualified J.G requires domain= for Grouping")
                        .refusedFor("J.G", "G"),
                "the bare name inside the function's own text (Grouping) is not the remedy");
        assertFalse(new Outcome("LOAD", "argument 'group' of 'max' names the qualified J.G")
                .refusedFor("J.G", "G"), "the remedy stripped");
        assertFalse(new Outcome("ERROR", "J.G — write it bare (G)").refusedFor("J.G", "G"),
                "a run-time error is never a refusal");
        assertTrue(new Outcome("LOAD",
                "var_type: the name \"J.S\" is qualified — write it bare" + " (\"S\")")
                        .refusedFor("J.S", "S"),
                "a string literal's remedy is quoted");
    }


    @Test
    void anUnlistedRegistrationRedsTheRoster()
    {
        FunctionRegistry.register(primaryOnlyStub());
        try
        {
            AssertionError err = assertThrows(AssertionError.class,
                    QualifiedNameUniformityTest::assertTableEqualsRoster);
            assertTrue(err.getMessage().contains(STUB), err.getMessage());
        }
        finally
        {
            FunctionRegistry.unregister(STUB);
        }
        assertTableEqualsRoster();
    }


    /** T2 r1 L3: a parameter added to an EXISTING function reds the roster too. */
    @Test
    void aNewParameterOnAnExistingFunctionRedsTheRoster()
    {
        FunctionDescriptor abs = java.util.Objects
                .requireNonNull(FunctionRegistry.descriptor("abs"));
        List<Parameter> widened = new ArrayList<>(abs.parameters());
        widened.add(Parameter.optional("extra",
                net.cumba.corej.core.expr.typed.ExprType.Unknown.UNKNOWN));
        FunctionRegistry.register(new FunctionDescriptor("abs", widened, abs.kind(), abs.fn()));
        try
        {
            AssertionError err = assertThrows(AssertionError.class,
                    QualifiedNameUniformityTest::assertTableEqualsRoster);
            assertTrue(err.getMessage().contains("abs"), err.getMessage());
            assertTrue(err.getMessage().contains("extra"), err.getMessage());
        }
        finally
        {
            FunctionRegistry.register(abs);
        }
        assertTableEqualsRoster();
    }


    /** T2 r1 M4: C8 and C7 can fire — they are not two failures comparing equal. */
    @Test
    void theStageAAndLevelCriteriaAreNotVacuous()
    {
        // C8: the same dotted probe against a rule declaring Q (not J) files the undeclared kind.
        assertEquals("[]", stageAKinds("empty(J.S)", true, "J"));
        assertEquals("[DOTTED_REF_UNDECLARED]", stageAKinds("empty(J.S)", true, "Q"));
        assertFalse(stageAKinds("empty(S)", true, "J").startsWith("ERROR"));
        // C7: the level calculus distinguishes a dataset-level fact from a record-level read.
        assertNotEquals(level("record_count() > 1"), level("S != \"a\""));
        assertEquals(level("S != \"a\""), level("J.S != \"a\""));
    }


    /** The bare side of every probe compiles and evaluates — a probe defect is never a pass. */
    @Test
    void everyProbeIsValidOnTheUnqualifiedSide()
    {
        IDataTable p = primary('\0', '\0');
        List<String> invalid = new ArrayList<>();
        int probed = 0;
        for (Row row : rows())
        {
            if (!row.probed())
            {
                continue;
            }
            probed++;
            String bare = spell(row.template(), COLUMN.get(probedLetter(row.template())), "");
            Outcome o = evaluate(bare, row.bool(), ctx(p, joined('\0', false), bare));
            if (o.error())
            {
                invalid.add(row.id() + ": " + o.detail());
            }
        }
        assertEquals(List.of(), invalid);
        assertEquals(207, probed, "+2 is_not_unique_member_set's members / group (W1b SS1);"
                + " +7 the value-addressed parameters (W1b VA); -3 ordering= (W4 OR2); -30 the"
                + " retired names (PLAN-language-retirements); -3 invalid_date / invalid_duration /"
                + " is_unique_relationship's value (phase 3b); +1 referenced_record_count's filter"
                + " (G-303); +4 is_increasing_by_date's key / date / group / filter (EL5); +2"
                + " put / putn's x (PLAN-feature-engine-language EL3); +3 date_from_parts' year /"
                + " month / day (PLAN-corej-engine-cdash-dates-scenarios P2); +1 rtrim's x"
                + " (rule round 2026-11-SA)");
    }
}
