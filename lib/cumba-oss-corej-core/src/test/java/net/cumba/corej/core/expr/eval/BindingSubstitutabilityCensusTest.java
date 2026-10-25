package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.typed.ExprType;
import net.cumba.corej.core.model.Rule;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-binding-substitutability} §6 (2), runbook W1a BS0 — the <b>synthetic census</b>: for
 * every parameter of every registry descriptor, a dataset-level expression of the declared type is
 * planted twice — bound ({@code $x: <expr>}, read as {@code $x}) and the same expression inline —
 * and the two load outcomes are compared. D3 / D16 (G1) say they must agree: a binding is only a
 * name for its expression, so the only legitimate difference is none. Every (function, parameter)
 * whose outcomes differ is a row of {@link #EXPECTED}, an EXACT roster (memory
 * {@code count-pin-blind-to-rekey}): a seam that refuses one spelling and admits the other shows up
 * here as a new row, and a widening that closes one reds until its row is removed.
 *
 * <p>
 * Reading the roster: {@code f[i] p: bound=… | inline=…} — the planted expression and the binding
 * name are normalised to {@code ‹arg›} so that only a genuine difference in judgement differs, not
 * the printed operand. Rows are classified in the javadoc of {@link #EXPECTED} against the plan's
 * candidate table (§3): the ones the W1a units BS1–BS3 widen leave with those units; the declared
 * exceptions (G2: a name or a literal — C7, C8, C12–C14 — and the cursor-defining binding, C15)
 * stay.
 * </p>
 */
class BindingSubstitutabilityCensusTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** The planted dataset-level expression per declared type (a computed one, never a literal). */
    private static String planted(ExprType type, boolean nameSlot)
    {
        if (nameSlot)
        {
            return "\"X\"";
        }
        return switch (type)
        {
        case ExprType.Primitive p -> switch (p)
        {
        case STRING -> "upper(\"a\")";
        case NUMBER -> "1 + 1";
        case BOOLEAN -> "true";
        case DATE -> "\"2020-01-01\"";
        case TIME -> "\"10:00\"";
        case DURATION -> "\"P1D\"";
        case REGEX -> "/a/";
        case COLUMN_REFERENCE -> "X";
        case DATASET_REFERENCE -> "DM";
        case METADATA_LEVEL -> "\"DATA\"";
        };
        case ExprType.ListOf l -> l.element() == ExprType.Primitive.STRING
                ? "minus([\"a\"], subtract=[\"b\"])"
                : "distinct(X)";
        case ExprType.Unknown _ -> "upper(\"a\")";
        };
    }


    /** A plain filler for the parameters not under test. */
    private static String filler(Parameter p)
    {
        if (p.nameSlot())
        {
            return "X";
        }
        return switch (p.type())
        {
        case ExprType.Primitive prim -> switch (prim)
        {
        case STRING -> "\"a\"";
        case NUMBER -> "1";
        case BOOLEAN -> "true";
        case DATE -> "\"2020-01-01\"";
        case TIME -> "\"10:00\"";
        case DURATION -> "\"P1D\"";
        case REGEX -> "/a/";
        case COLUMN_REFERENCE -> "X";
        case DATASET_REFERENCE -> "DM";
        case METADATA_LEVEL -> "\"DATA\"";
        };
        case ExprType.ListOf _ -> "[\"a\"]";
        case ExprType.Unknown _ -> "\"a\"";
        };
    }

    /**
     * The measured asymmetries — re-measured 2026-10-18 after Pack CJ-L
     * ({@code PLAN-set-operator-computed-operand}, {@code PLAN-binding-substitutability-e6-gaps}),
     * one row per (function, parameter), classified against the plan's §3 table:
     * <ul>
     * <li><b>C10 — left with BS1 (2026-10-08):</b> {@code case_sensitive} of the five dictionary
     * functions was refused bound and admitted inline ({@code rejectNonLiteralDictionaryFlags}); it
     * is any dataset-level boolean now, judged by its level
     * ({@code ListOperandLevel.PER_CALL_PARAMETERS}) — and since BF G1 a condition expression
     * written in place compiles too. C9 / C11 (the open-vocabulary strings, the static lists) were
     * symmetric here before BS1 — both spellings refused by one seam — and are symmetric after it —
     * both admitted; {@code BindingSubstitutabilityTest} carries their evidence.</li>
     * <li><b>C7 — declared exception (G2, a {@code regex} is a literal type):</b> the
     * {@code pattern} of {@code imatches} / {@code prefix_matches} / {@code suffix_matches} takes
     * the {@code /regex/} literal only; a binding holding one is refused. Stays.</li>
     * <li><b>LEFT with W1b DT (coordinator D21), was a BS0 candidate:</b> the target ({@code name})
     * of {@code distinct} / {@code max} / {@code max_date} / {@code min_date} / {@code sequence}
     * refused every binding ("must be a plain column reference") while the expression it holds was
     * admitted inline; since DT a dataset-level binding is pre-resolved there as a {@code $} inside
     * {@code filter=} is (BS3), a per-row one is the level refusal for both spellings, and a
     * binding holding a string literal keeps the literal refusal (the target is not a name
     * slot).</li>
     * <li><b>LEFT with Pack CJ-L (2026-10-18), were the PACK I E2 rows:</b> the set operators'
     * fixed operands — the contains family's {@code source}, the ordered-subset family's
     * {@code name} and {@code value} — refused a computed spelling ({@code COMPUTED_SET_OPERAND})
     * while the {@code $}-binding was the advised route; since
     * {@code PLAN-set-operator-computed-operand} any dataset-level expression is admitted in place
     * and a scalar-typed one (the planted {@code upper("a")}) is the same stage-A
     * {@code PARAMETER_TYPE} refusal for both spellings, so the four rows are gone.</li>
     * <li><b>LEFT with Pack CJ-L, was the PACK I E6 row:</b>
     * {@code has_mixed_emptiness_within_group}'s {@code name} refused a {@code $}-binding
     * ({@code strictColumnName}) while the inline column loaded; since
     * {@code PLAN-binding-substitutability-e6-gaps} G2 a binding holding a bare column is written
     * in place at load ({@code StrictColumnSlots}), and the planted computed {@code upper("a")} is
     * the same "takes a column reference, not string" refusal for both spellings.</li>
     * <li><b>Runbook W4 KP (W4-D3), by design:</b> a positional {@code $} key of the relationship /
     * consistency readers is refused with the splice hint; the inline string-literal filler is the
     * compiler's W8 R1 refusal ("group operator operand takes a column reference, not the string
     * literal") — both refuse, with their own sentences.</li>
     * <li><b>The bare-column plant (BF-C2, since 2026-10-18 — {@code $x: X} against the inline
     * {@code X}, {@code [X]} at a list slot):</b> three rows, each by design, none a G2 miss:
     * {@code distinct} / {@code sequence} {@code name} — the grouped readers' target is read over
     * the TARGET table while a {@code $} inside it is the RULE's pre-resolved dataset-level value
     * (W1b DT / BS3, SPEC exception 2: the two spellings mean different columns, so the per-row
     * binding is the level refusal and the inline column loads); {@code is_sorted_by} {@code by} —
     * both spellings refuse the positional sort key ("takes its sort keys by keyword"), the hint
     * naming {@code by=[‹arg›]} for a binding and {@code by=‹arg›} inline.</li>
     * <li><b>{@code referenced_key_is_unique} {@code keep_missings} (EF1 (b), PACK J 2026-10-24), a
     * declared literal-only exception:</b> the switch takes a boolean literal, as the grouped
     * functions' {@code keep_missings=} does — a {@code $} binding there is refused with the
     * literal hint while the inline literal {@code true} is admitted (the switch accepts it), like
     * the regex rows. The census's inline arm does not reach the switch: its {@code [X]} filler at
     * the {@code keys} slot fails first ("takes a column reference"), so the row records two
     * refusals with their own sentences. The {@code is_inconsistent_across_dataset}
     * {@code include_empty} / {@code keep_missings} rows ([3] / [4]) are the same shape: the
     * binding refused as positional, the inline arm failing on {@code keys}.</li>
     * </ul>
     * Everything else the census visits (static strings, static lists, closed vocabularies,
     * {@code external_dictionary_type}, the list-set operands since U3, the splice slots, every
     * typed parameter, every strict column slot) refuses or admits both spellings alike.
     */
    private static final Set<String> EXPECTED = new TreeSet<>(Set.of(
            "distinct[0] name (bare-column binding): bound=stage A: OPERATION_READS_CURSOR_BINDING: argument 'name' of 'distinct' in the binding $v reads the per-row or per-variab | inline=clean",
            "imatches[1] pattern: bound=imatches requires a /regex/ literal pattern argument | inline=clean",
            "is_inconsistent_across_dataset[1] key: bound=argument 'key' of 'is_inconsistent_across_dataset' takes a column, not the binding ‹arg› — a binding of column names is  | inline=[BS0-CENSUS] Check: the Check has no native expression form: group operator operand takes a column reference, not the st",
            "is_inconsistent_across_dataset[2] keys: bound=positional argument 3 of 'is_inconsistent_across_dataset' is keys — a binding of column names is spliced through keys=[‹ | inline=[BS0-CENSUS] Check: the Check has no native expression form: group operator operand takes a column reference, not the st",
            "is_inconsistent_across_dataset[3] include_empty: bound=positional argument 4 of 'is_inconsistent_across_dataset' is include_empty — write include_empty=… | inline=stage A: PARAMETER_TYPE: Check (ERROR): argument 'keys' of 'is_inconsistent_across_dataset' takes list<column-reference>",
            "is_inconsistent_across_dataset[4] keep_missings: bound=positional argument 5 of 'is_inconsistent_across_dataset' is keep_missings — write keep_missings=… | inline=stage A: PARAMETER_TYPE: Check (ERROR): argument 'keys' of 'is_inconsistent_across_dataset' takes list<column-reference>",
            "is_not_unique_relationship[1] value: bound=argument 'value' of 'is_not_unique_relationship' takes a column, not the binding ‹arg› — a binding of column names is sp | inline=[BS0-CENSUS] Check: the Check has no native expression form: group operator operand takes a column reference, not the st",
            "is_not_unique_relationship[2] keys: bound=positional argument 3 of 'is_not_unique_relationship' is keys — a binding of column names is spliced through keys=[‹arg› | inline=[BS0-CENSUS] Check: the Check has no native expression form: group operator operand takes a column reference, not the st",
            "is_sorted_by[1] by (bare-column binding): bound=is_sorted_by takes its sort keys by keyword — write by=[‹arg›] | inline=is_sorted_by takes its sort keys by keyword — write by=‹arg›",
            "is_unique_relationship[1] value: bound=argument 'value' of 'is_unique_relationship' takes a column, not the binding ‹arg› — a binding of column names is splice | inline=[BS0-CENSUS] Check: the Check has no native expression form: group operator operand takes a column reference, not the st",
            "is_unique_relationship[2] keys: bound=positional argument 3 of 'is_unique_relationship' is keys — a binding of column names is spliced through keys=[‹arg›] | inline=[BS0-CENSUS] Check: the Check has no native expression form: group operator operand takes a column reference, not the st",
            "prefix_matches[1] pattern: bound=prefix_matches requires a /regex/ literal pattern argument | inline=clean",
            "referenced_key_is_unique[3] keep_missings: bound=`keep_missings` must be a boolean literal (‹arg›/false) on `referenced_key_is_unique` | inline=binding `$v` has no native expression form: argument 'keys' of 'referenced_key_is_unique' takes a column reference, not ",
            "sequence[0] name (bare-column binding): bound=stage A: OPERATION_READS_CURSOR_BINDING: argument 'name' of 'sequence' in the binding $v reads the per-row or per-variab | inline=clean",
            "suffix_matches[1] pattern: bound=suffix_matches requires a /regex/ literal pattern argument | inline=clean"));

    /** Floor of (descriptor, parameter) pairs the census must visit — the registry was walked. */
    private static final int VISITED_FLOOR = 150;

    /** Floor of column / list-of-column / untyped operands the bare-column plant must visit. */
    private static final int COLUMN_PLANTS_FLOOR = 60;

    /**
     * A column reference, a list of them, or an untyped operand (the compiler-dispatched slots).
     */
    private static boolean isColumnOperand(ExprType type)
    {
        return type == ExprType.Primitive.COLUMN_REFERENCE || type == ExprType.Unknown.UNKNOWN
                || (type instanceof ExprType.ListOf l
                        && l.element() == ExprType.Primitive.COLUMN_REFERENCE);
    }


    @Test
    void everyParameterJudgesTheBoundAndTheInlineSpellingAlike() throws Exception
    {
        Set<String> rows = new TreeSet<>();
        int visited = 0;
        for (FunctionDescriptor d : FunctionRegistry.all())
        {
            List<Parameter> params = d.parameters();
            for (int i = 0; i < params.size(); i++)
            {
                Parameter p = params.get(i);
                String plant = planted(p.type(), p.nameSlot());
                String bound = outcome(d, i, "$x", plant);
                String inline = outcome(d, i, plant, null);
                visited++;
                if (!bound.equals(inline))
                {
                    rows.add(d.name() + "[" + i + "] " + p.name() + ": bound=" + bound
                            + " | inline=" + inline);
                }
            }
        }
        assertTrue(visited >= VISITED_FLOOR, "the registry was walked: " + visited);
        // PLAN-binding-substitutability-e6-gaps G2 (BF-C2), the second plant: a binding holding
        // a BARE COLUMN against the inline column, at every column-reference, list-of-column-
        // reference and untyped name operand — a differing pair is a G2 miss (a strict column
        // reader or splice slot the load-time name move does not reach)
        int columnPlants = 0;
        for (FunctionDescriptor d : FunctionRegistry.all())
        {
            List<Parameter> params = d.parameters();
            for (int i = 0; i < params.size(); i++)
            {
                Parameter p = params.get(i);
                if (p.nameSlot() || !isColumnOperand(p.type()))
                {
                    continue;
                }
                // the inline twin of a bare-column binding at a LIST slot is the one-member list
                // [X] (C5: f($x) ≡ f([$x])), at a single slot — a trailing collector's elements
                // (tuple) included — the bare X
                String bound = outcome(d, i, "$x", "X");
                String inline = outcome(d, i,
                        p.type() instanceof ExprType.ListOf && !p.collector() ? "[X]" : "X", null);
                columnPlants++;
                if (!bound.equals(inline))
                {
                    rows.add(d.name() + "[" + i + "] " + p.name() + " (bare-column binding): bound="
                            + bound + " | inline=" + inline);
                }
            }
        }
        assertTrue(columnPlants >= COLUMN_PLANTS_FLOOR,
                "the bare-column plant visited the column operands: " + columnPlants);
        assertEquals(EXPECTED, rows,
                () -> "the substitutability census moved — a seam judges the"
                        + " bound and the inline spelling differently (D3 / D16); rows:\n"
                        + String.join("\n", rows));
    }


    /**
     * The normalised load outcome of {@code f(…, arg at i, …)}: {@code clean}, or the load error
     * with the operand and the binding name normalised.
     */
    private static String outcome(FunctionDescriptor d, int at, String arg,
            @Nullable String binding)
        throws Exception
    {
        List<Parameter> params = d.parameters();
        int last = at;
        for (int i = 0; i < params.size(); i++)
        {
            if (params.get(i).required() && !params.get(i).collector())
            {
                last = Math.max(last, i);
            }
        }
        List<String> positionals = new ArrayList<>();
        for (int i = 0; i <= last; i++)
        {
            positionals.add(i == at ? arg : filler(params.get(i)));
        }
        String call = d.name() + "(" + String.join(", ", positionals) + ")";
        List<String[]> bindings = new ArrayList<>();
        if (binding != null)
        {
            bindings.add(new String[]
            {
                    "$x", binding
            });
        }
        String check;
        if (d.kind() == FunctionKind.BOOLEAN)
        {
            check = call;
        }
        else
        {
            bindings.add(new String[]
            {
                    "$v", call
            });
            check = "not empty($v)";
        }
        String planted = binding != null ? binding : arg;
        String error;
        try
        {
            error = load(check, bindings).getLoadError();
        }
        catch (com.fasterxml.jackson.databind.JsonMappingException unparseable)
        {
            error = "unparseable: " + unparseable.getOriginalMessage();
        }
        if (error == null)
        {
            return "clean";
        }
        return normalise(error.replace(planted, "‹arg›").replace("$x", "‹arg›"));
    }


    /**
     * A seam describes the refused operand in its own words ("the reference $x", "Call", "the call
     * upper(…)"); the description is not the judgement, so it is folded to {@code ‹operand›} and
     * the message cut to its first 160 characters — two spellings refused by the SAME seam then
     * compare equal, and only a different verdict (clean vs refused, or another seam) is a row.
     */
    private static String normalise(String error)
    {
        String folded = error.split("\n", 2)[0].replaceAll(
                "\\bthe (column reference|reference|call|list literal|literal)\\b[^,:;]*",
                "‹operand›").replaceAll(", not [A-Z][A-Za-z.]*\\b", ", not ‹operand›");
        folded = folded.replace("Expression construct not supported by the native evaluator: ", "");
        return folded.length() > 120 ? folded.substring(0, 120) : folded;
    }


    private static Rule load(String check, List<String[]> bindings) throws Exception
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "BS0-CENSUS"));
        List<Map<String, String>> declared = new ArrayList<>();
        for (String[] b : bindings)
        {
            declared.add(Map.of("name", b[0], "expression", b[1]));
        }
        if (!declared.isEmpty())
        {
            rule.put("Bindings", declared);
        }
        rule.put("Check", Map.of("expression", check));
        rule.put("Outcome", Map.of("Message", "m"));
        String json = MAPPER.writeValueAsString(Map.of("rules", Map.of("x", rule)));
        Rule loaded = RulePackageLoader.loadFromString(json).getRules().get("x");
        assertNotNull(loaded, "the rule parses");
        return loaded;
    }
}
