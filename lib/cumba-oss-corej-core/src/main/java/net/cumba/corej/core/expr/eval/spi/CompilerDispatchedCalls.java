package net.cumba.corej.core.expr.eval.spi;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.cumba.corej.core.expr.eval.FunctionDescriptor;
import net.cumba.corej.core.expr.eval.FunctionKind;
import net.cumba.corej.core.expr.eval.FunctionProvider;
import net.cumba.corej.core.expr.eval.Parameter;
import net.cumba.corej.core.expr.typed.ExprType.ListOf;
import net.cumba.corej.core.expr.typed.ExprType.Primitive;
import net.cumba.corej.core.expr.typed.ExprType.Unknown;

/**
 * ⭐ Phase 7 (D119h / D91f (ii)) — declarations for every <b>compiler-dispatched</b> callable: the
 * boolean calls {@code ExprCompiler.compileBoolCall} used to admit through the retired
 * {@code HARDCODED_BOOLEAN_CALLS} name set, the two negation-dispatched group operators
 * ({@code ExprCompiler.compileNot}'s Q1 arms), and the per-record metadata value calls
 * {@code operandPlan} routes to dedicated plans ({@code vlm_*}, {@code max_value_length}, the two
 * decode/code-pair accessors). Each gets a real {@link FunctionDescriptor} on the same shape as the
 * retired operation descriptors had: a typed, named parameter list with {@code fn == null} —
 * "compiles through a dedicated {@code ExprCompiler} plan instead of the registry's
 * implementation".
 *
 * <p>
 * <b>What this buys</b>: {@code ExprCompiler.isBooleanCall} answers from the registry alone (a set
 * and an if-cascade can no longer drift apart about what is boolean); the stage-A checker binds
 * these calls against a declared arity/keyword contract ({@code StageAErrorKind.ARITY}, armed)
 * instead of waving every spelling through; and the kwarg surfaces ({@code within=}, {@code keys=},
 * {@code by=}, {@code relation=}, {@code regex=}, {@code keep_missings=}, {@code include_empty=},
 * {@code negative=}) are finally <em>declared</em> rather than compiler-consumed folklore. The
 * dispatch itself deliberately stays the {@code compileBoolCall} if-cascade — plan §5 keeps the
 * bespoke plans — and {@code CompilerDispatchDriftGateTest} holds the two authorities together:
 * every descriptor here must be dispatchable, and a cascade arm for an undeclared name is
 * unreachable by construction (the pre-cascade registry guard in {@code compileBoolCall}).
 * </p>
 *
 * <p>
 * <b>Types</b> follow SPEC §1.6's rule (declare what the semantics require) with the per-element
 * knowledge of {@code plans/findings/SCAN6-element-map.tsv} (normative by reference, SPEC §1.6) —
 * within the phase-2 partiality contract ({@link Parameter}): where a surface legally admits
 * several static spellings (a name operand may be a bareword reference <em>or</em> a quoted string
 * literal, §1.2 equivalence — 1 649 of the corpus' 1 686 {@code var_exists} sites quote the name;
 * {@code within=} takes a single reference, a list, or EC-24's coalesced list-of-lists), the
 * parameter is declared {@link Unknown#UNKNOWN}, because a union type is not expressible and a
 * known-vs-known mismatch on a legal spelling would be checker noise, not a finding. Boolean flags
 * ({@code keep_missings}, {@code include_empty}), {@code relation} (a string spelling of
 * {@code NextRecordRelation}) and the column-reference lists ({@code keys=[…]} on the group
 * operators, {@code by=[asc(…), …]}) are declared precisely. ⚠ The uniqueness operators'
 * {@code regex=} ({@link #regex}) is declared {@link Primitive#STRING}, not
 * {@link Primitive#REGEX}: the compiler accepts <em>only</em> a string literal there
 * ({@code compileStringPart}, {@code optionalRegexLiteral}), so a {@code REGEX}-typed declaration
 * would flag every legal spelling. {@code record_count}'s {@code regex=} is declared
 * {@link Primitive#REGEX} and its reader ({@code RecordCount.readRegex}) accepts a {@code /…/} or a
 * string literal — so stage A types a string literal at that one parameter as a regex
 * ({@code StageAChecker.actualType}; {@code PLAN-stage-a-parameter-type-arming} C1).
 * </p>
 *
 * <p>
 * ⚠ Deliberately <b>not</b> declared, so their treatment stays visible:
 * </p>
 * <ul>
 * <li>{@code exists} / {@code not_exists} — retired generic presence operators; their
 * {@code compileBoolCall} arm is an error message, not a plan, and a descriptor would legalise them
 * at stage A while the loader rejects them.</li>
 * <li>{@code asc} / {@code desc} — {@code is_sorted_by}'s sort-key descriptor literals inside
 * {@code by=[…]}, consumed structurally by {@code compileTargetIsNotSortedBy}; they are not
 * callables in their own right (stage A types them as column references).</li>
 * <li>{@code min_count=} on {@code present_on_multiple_rows_within} — <b>no</b> compiler plan reads
 * it (the Python reference engine's knob; Java fires on &gt;1 occurrence unconditionally) and no
 * shipped rule spells it. Declaring it would bless a silently-dropped kwarg — the exact FDA-SD1078
 * shape this model exists to reject — so it stays undeclared, and a rule spelling it is the load
 * error with the hint "remove the argument" ({@code RetiredSpellings},
 * {@code PLAN-language-retirements} X1).</li>
 * <li>{@code has_different_values} — a leaf-era spelling with <b>no home left at all</b>; the
 * compiler has no arm for it (the expression corpus spells {@code not has_same_values(…)}) and it
 * appears nowhere in either corpus. ⚑ The reason this entry is written down, preserved and
 * re-pointed (R2-5): it used to survive in {@code BroadcastFold.WHOLE_COLUMN_VERDICT_OPERATORS},
 * and {@code D121} removed it from that set — leaving the name typeable nowhere. It is listed here
 * so a future reader meeting the spelling in an old rule learns that it is the load error with the
 * hint "write not has_same_values(…)" ({@code RetiredSpellings}, {@code PLAN-language-retirements}
 * X1) rather than being silently accepted, and does not "restore" it by declaring a descriptor for
 * a name no plan can compile.</li>
 * </ul>
 */
public final class CompilerDispatchedCalls implements FunctionProvider
{

    /**
     * The quantifier family over joined rows ({@code PLAN-cg0218-transition-day-precision} P1):
     * {@code any(L)} / {@code all(L)} / {@code none(L)} over a {@code list<boolean>}, and the one
     * producer of such a list, {@code joined(c)} — the per-record list of a boolean condition's
     * answers over the current primary record's rows ({@code exec.JoinedRowFold}). The relation,
     * explicitly: {@code any(joined(c))} is "some row of this record satisfies c",
     * {@code none(joined(c))} "no row does", {@code all(joined(c))} "every row does". In this plan
     * {@code joined(…)} is the only legal argument of the three quantifiers and they are legal only
     * in a Check level expression (P4, held by {@code StageAChecker});
     * {@code PLAN-elementwise-boolean-predicates} (D13a) widens the argument to other
     * {@code list<boolean>} producers and reuses the quantifiers unchanged. The three are BOOLEAN
     * {@code fn == null} descriptors compiled by {@code ExprCompiler.compileJoinedQuantifier};
     * {@code joined} is a VALUE {@code fn == null} descriptor whose {@code operandPlan} arm refuses
     * (it is compiled only as the quantifier's argument, fused into one plan — no
     * {@code list<boolean>} value exists at run time).
     */
    private static final List<String> QUANTIFIERS = List.of("any", "all", "none");

    /** Names dispatched by {@code ExprCompiler.compileBoolCall}'s if-cascade (kind BOOLEAN). */
    private static final List<FunctionDescriptor> BOOL_CALLS = buildBoolCalls();

    /**
     * Names dispatched only under {@code not} ({@code ExprCompiler.compileNot}'s Q1 arms — the
     * converter spells {@code does_not_have_next_corresponding_record} /
     * {@code target_is_not_sorted_by} as {@code not <positive>(…)}); kind BOOLEAN.
     */
    private static final List<FunctionDescriptor> NEGATION_DISPATCHED = buildNegationDispatched();

    /**
     * Per-record metadata value calls routed by {@code ExprCompiler.operandPlan} to dedicated plans
     * (kind VALUE).
     */
    private static final List<FunctionDescriptor> VALUE_CALLS = buildValueCalls();

    @Override
    public List<FunctionDescriptor> functions()
    {
        List<FunctionDescriptor> all = new ArrayList<>(
                BOOL_CALLS.size() + NEGATION_DISPATCHED.size() + VALUE_CALLS.size());
        all.addAll(BOOL_CALLS);
        all.addAll(NEGATION_DISPATCHED);
        all.addAll(VALUE_CALLS);
        return all;
    }


    /**
     * The boolean calls {@code compileBoolCall} dispatches by name — the successor of the retired
     * {@code ExprCompiler.HARDCODED_BOOLEAN_CALLS} set, now derived from the descriptors
     * themselves. Public for the expression-syntax documentation census
     * ({@code ExpressionCheckSpecCensus} in {@code corej-rules}) and the dispatch drift gate.
     */
    public static Set<String> booleanCallNames()
    {
        return names(BOOL_CALLS);
    }


    /**
     * The boolean group operators dispatched only under {@code not} (Q1):
     * {@code has_next_corresponding_record}, {@code is_sorted_by} and, since EL5,
     * {@code is_increasing_by_date}.
     */
    public static Set<String> negationDispatchedBooleanCallNames()
    {
        return names(NEGATION_DISPATCHED);
    }


    /**
     * The per-record metadata value calls with dedicated {@code operandPlan} arms — and
     * {@code joined}, whose arm refuses outside a quantifier (class javadoc).
     */
    public static Set<String> valueCallNames()
    {
        return names(VALUE_CALLS);
    }


    private static Set<String> names(List<FunctionDescriptor> descriptors)
    {
        Set<String> out = new LinkedHashSet<>();
        for (FunctionDescriptor d : descriptors)
        {
            out.add(d.name());
        }
        return Set.copyOf(out);
    }


    private static List<FunctionDescriptor> buildBoolCalls()
    {
        List<FunctionDescriptor> fns = new ArrayList<>();
        // Presence facts. `name` is a dataset name (ds_*) / column name (var_*), spelled as a
        // bareword reference or a quoted string (§1.2 equivalence; var_exists also takes
        // varname() and the ${...} per-row template form) — hence unknown, not column-reference.
        // ⭐ A NAME SLOT (PLAN-string-literal-prefix-rewrite S2): the quoted spelling is the name.
        bool(fns, "ds_exists", reqName("name"));
        bool(fns, "var_exists", reqName("name"));
        // The column-status predicates (PLAN-present-empty-column-fold D10): one dataset-wide fact
        // about a NAMED column, read off its content status — column reference, string, or
        // varname(). var_is_empty is the rename of var_is_null (same semantics; the old name is a
        // load error with a hint, ExprCompiler.compileBoolCallPlan).
        bool(fns, "var_is_empty", reqName("name"));
        bool(fns, "var_is_single_value", reqName("name"));
        bool(fns, "var_is_all_missing", reqName("name"));
        // Legacy string-part comparison: capture group 1 of regex= extracted from VALUE per row.
        bool(fns, "does_not_equal_string_part", req("name"), req("value"), regex(true));
        // Group operators (GroupSemantics). within= admits a single reference, a list, or EC-24's
        // coalesced list-of-lists — unknown by the union rule above.
        bool(fns, "has_multiple_values_for", req("name"), req("key"), within(), keepMissings(),
                includeEmpty());
        bool(fns, "present_on_multiple_rows_within", req("name"), reqWithin(), keepMissings());
        // runbook W1b SK / W4 OR2 (owner O17): by= is the sort-key parameter everywhere — renamed
        // in place from ordering= (retired: a load error with the hint "write by=",
        // SortKeys.rejectRetiredOrdering), one ascending key (ExprCompiler reads it through
        // SortKeys.single); at ordering's position, but read BY KEYWORD only — a positional key is
        // a load error naming by= (SortKeys.checkSingleKeyCall, W4 fold R5 P1-M1)
        // UG-1 (UG-D1): group is one column or a list — one composite partition key
        bool(fns, "empty_within_except_last_row", req("name"), req("group"), by(), keepMissings());
        // Wave 1 (PLAN-function-surface-wave1 D-W1-4): the two grouped callables ported from the
        // Operation surface. Column parameters are declared COLUMN references (a quoted name is a
        // literal and fails to load — R1) and read by a STRICT reader in ExprCompiler; the
        // groupers are the retired evaluators' own, so plan 16's key identity and both missing-key
        // defaults survive. is_last_in_group has NO target (R6, RETIRE-both): it reads only its
        // sort key and group. Its sort key is `by` since runbook W4 OR2 (O17: ordering= renamed in
        // place, parameter 0 — a positional key keeps its meaning), typed as the sort-key slot of
        // is_sorted_by / sequence: list<column-reference> holds the column ordering= declared
        // (RuleClassifier names it, W3-F2) and the one-key list by=[asc(AESEQ)] O17 spells beside
        // the bare by=AESEQ (SortKeys.single enforces the one ascending key).
        // has_mixed_emptiness_within_group keeps its subject column as `name`.
        bool(fns, "is_last_in_group",
                Parameter.required(net.cumba.corej.core.exec.SortKeys.PARAMETER,
                        new ListOf(Primitive.SORT_KEY)),
                Parameter.required("group", new ListOf(Primitive.COLUMN_REFERENCE)),
                keepMissings());
        bool(fns, "has_mixed_emptiness_within_group",
                Parameter.required("name", Primitive.COLUMN_REFERENCE),
                Parameter.optional("group", new ListOf(Primitive.COLUMN_REFERENCE)),
                Parameter.optional("qualifying_any_populated",
                        new ListOf(Primitive.COLUMN_REFERENCE)),
                keepMissings());
        // Relationship uniqueness: the comparator side is the keys= list (GroupSemantics treats the
        // key list as a value tuple) — at least one member, which a requiredness flag cannot
        // express; compileNotUniqueRelationship enforces it. PLAN-language-retirements P4: the
        // positional value is retired (RetiredSpellings).
        bool(fns, "is_unique_relationship", req("name"), columnKeys());
        // Tuple uniqueness: ONE positional list literal of members (the collapsed single-list
        // grammar, 2026-08-23); the pre-2026-08-23 keys= spelling is refused at load and stays
        // undeclared here on purpose.
        bool(fns, "is_unique_set", members(), regex(false), keepMissings());
        // Runbook W1b SS1 (PLAN-engine-gap-set-of-sets Q1–Q5): group against group — every row
        // of a group whose SET of distinct member tuples equals another group's. Both lists are
        // splice slots (GroupSplice.SPLICE_SLOTS); no positive twin.
        bool(fns, net.cumba.corej.core.exec.GroupSplice.NOT_UNIQUE_MEMBER_SET, members(),
                Parameter.required("group", new ListOf(Primitive.COLUMN_REFERENCE)),
                keepMissings());
        // PLAN-language-retirements P3: the key is keys= only (the positional key is retired)
        bool(fns, "is_inconsistent_across_dataset", req("name"), columnKeys(), includeEmpty(),
                keepMissings());
        bool(fns, "inconsistent_enumerated_columns", req("name"));
        // Whole-column set verdicts. The source/required/value operands admit column references,
        // $-operation lists, list-valued metadata accessors and per-row token producers — unknown
        // by the union rule. Their negation is `not <name>(…)`, and their keys= spelling of the
        // values is retired (PLAN-language-retirements P1 / P2).
        // PLAN-corej-case-insensitive-compare CI-Q9 (a): case_sensitive=false compares the
        // members under the upper fold (ListOperandLevel.PER_CALL_PARAMETERS, read once per call)
        bool(fns, "contains_all", req("source"), req("required"),
                Parameter.optional(net.cumba.corej.core.expr.eval.CaseFold.CASE_SENSITIVE_PARAMETER,
                        Primitive.BOOLEAN));
        bool(fns, "has_same_values", req("name"));
        bool(fns, "shares_elements_with", req("name"), req("value"));
        bool(fns, "is_ordered_subset_of", req("name"), req("value"));
        // PLAN-cg0218-transition-day-precision C1: the quantifiers over joined(…) (class javadoc).
        for (String quantifier : QUANTIFIERS)
        {
            bool(fns, quantifier, Parameter.required("list", new ListOf(Primitive.BOOLEAN)));
        }
        return List.copyOf(fns);
    }


    private static List<FunctionDescriptor> buildNegationDispatched()
    {
        List<FunctionDescriptor> fns = new ArrayList<>();
        bool(fns, "has_next_corresponding_record", req("name"), req("value"), reqWithin(), by(),
                Parameter.optional("relation", Primitive.STRING), keepMissings());
        bool(fns, "is_sorted_by", req("target"),
                Parameter.required("by", new ListOf(Primitive.SORT_KEY)), within(), keepMissings());
        // EL5 (PLAN-engine-limits-unowned §6b): the key a column or a per-row value expression
        // (unknown by the union rule), the date ONE column read by keyword only (a positional date
        // is DateOrderViolations.spec's load error), group= sequence's splice slot, filter= the
        // participation condition, keep_missings= needing a non-empty group=
        bool(fns, net.cumba.corej.core.exec.DateOrderViolations.NAME,
                req(net.cumba.corej.core.exec.DateOrderViolations.KEY_PARAMETER),
                Parameter.required(net.cumba.corej.core.exec.DateOrderViolations.DATE_PARAMETER,
                        Primitive.COLUMN_REFERENCE),
                Parameter.optional("group", new ListOf(Primitive.COLUMN_REFERENCE)), opt("filter"),
                keepMissings());
        return List.copyOf(fns);
    }

    /**
     * {@code codelist_decode(X)} — the per-record Define-XML codelist decode accessor (runbook W1b
     * DV, coordinator D14: a {@code vlm_}-free name, not a {@code define_*} alias).
     */
    public static final String CODELIST_DECODE = "codelist_decode";

    /**
     * {@code define_variable_term_code(X)} — {@code PLAN-corej-engine-pack-l-gaps} P5 (EG-FSC-03,
     * EP-D6): per record, the NCI C-code of the record's value through the Define-XML codelist
     * bound to {@code X} (the term's alias, else the bound CT codelist the define codelist's alias
     * names).
     */
    public static final String DEFINE_VARIABLE_TERM_CODE = "define_variable_term_code";

    private static List<FunctionDescriptor> buildValueCalls()
    {
        List<FunctionDescriptor> fns = new ArrayList<>();
        // Each takes the current cursor variable when the argument is absent / varname(), or an
        // explicitly named column (reference or string literal) — unknown by the union rule, and
        // a NAME SLOT (PLAN-string-literal-prefix-rewrite S2). The two decode-pair accessors take
        // varname() or nothing (compileDefineDecodeMatches / the CT2003 arm refuse a name), so
        // their parameter is not one.
        // runbook W1b BL1 (PLAN-engine-gap-byte-length §5.2): unit= / encoding=, literal
        // strings judged by ExprCompiler's static-string seams like len's
        fns.add(new FunctionDescriptor("max_value_length",
                List.of(Parameter.optional("name", Unknown.UNKNOWN).asNameSlot(),
                        Parameter.optional(BuiltinFunctions.UNIT_PARAMETER, Primitive.STRING),
                        Parameter.optional(BuiltinFunctions.ENCODING_PARAMETER, Primitive.STRING)),
                FunctionKind.VALUE, null));
        namedValue(fns, "vlm_data_type");
        namedValue(fns, "vlm_length");
        namedValue(fns, "vlm_mandatory");
        namedValue(fns, "vlm_codelist_coded_values");
        namedValue(fns, "vlm_codelist_coded_codes");
        namedValue(fns, "vlm_type_conforms");
        namedValue(fns, "vlm_codelist_extensible");
        namedValue(fns, "vlm_value_length");
        namedValue(fns, "vlm_has_codelist");
        namedValue(fns, "vlm_decode_matches");
        // runbook W1b DV (PLAN-engine-gap-define-vlm-method §4.1 / Q3 (c)): the value-level
        // method / comment presence and origin type of the matched entry, and the per-record
        // Define-XML codelist decode of the record's value — all name slots
        namedValue(fns, "vlm_has_method");
        namedValue(fns, "vlm_has_comment");
        namedValue(fns, "vlm_origin_type");
        namedValue(fns, CODELIST_DECODE);
        // PLAN-corej-engine-pack-l-gaps P5 (EG-FSC-03): codelist_decode's sibling — the record's
        // term
        // C-code through the same Define-XML codelist; a name slot
        namedValue(fns, DEFINE_VARIABLE_TERM_CODE);
        value(fns, "library_variable_code_pair_matches");
        value(fns, "define_variable_decode_matches");
        // PLAN-cg0218-transition-day-precision C1: joined(<boolean>) — the list<boolean> the
        // quantifiers fold (class javadoc); its result type is pinned in StageAChecker, where the
        // call is typed, since a VALUE descriptor declares no result type.
        value(fns, "joined", Parameter.required("condition", Primitive.BOOLEAN));
        // Runbook W2a (PLAN-operation-replacements §2.2): the generic filtered cross-dataset read
        // that replaced ts_parameter_value. Its arguments name columns of `domain`, never of the
        // dataset under evaluation, so ExprCompiler.compileReadValue reads them from the call
        // (ReadValue.spec) instead of compiling them as vectors of the primary: `name` and
        // `filter` are unknown here on purpose, `domain` carries D10's dataset-reference type.
        // W5 (PLAN-grouped-aggregate-functions §2.2): read_value gains group= / keep_missings=
        // (D14) through the same mechanism as the three grouped aggregates below.
        value(fns, "read_value", req("name"),
                Parameter.required("domain",
                        net.cumba.corej.core.expr.typed.ExprType.Primitive.DATASET_REFERENCE),
                opt("filter"),
                Parameter.required("mode",
                        net.cumba.corej.core.expr.typed.ExprType.Primitive.STRING),
                Parameter.optional("group", new ListOf(Primitive.COLUMN_REFERENCE)),
                keepMissings());
        // Runbook W5 (PLAN-grouped-aggregate-functions): the grouped aggregates ported from the
        // MAX / MAX_DATE / MIN_DATE operations. Their column arguments name columns of `domain`
        // (or of the primary) and are read by GroupedAggregate.spec, never compiled as vectors of
        // the primary: `name` (any VALUE expression over the target table) and `filter` (a
        // boolean expression over it) are unknown here on purpose; `group` is REQUIRED (D-W5-1);
        // `domain` carries D10's dataset-reference type.
        value(fns, "max", req("name"),
                Parameter.optional("domain",
                        net.cumba.corej.core.expr.typed.ExprType.Primitive.DATASET_REFERENCE),
                opt("filter"), Parameter.required("group", new ListOf(Primitive.COLUMN_REFERENCE)),
                keepMissings());
        for (String extreme : List.of("max_date", "min_date"))
        {
            value(fns, extreme, req("name"),
                    Parameter.optional("domain",
                            net.cumba.corej.core.expr.typed.ExprType.Primitive.DATASET_REFERENCE),
                    opt("filter"),
                    Parameter.required("group", new ListOf(Primitive.COLUMN_REFERENCE)),
                    keepMissings(), Parameter.optional("missing_values", Primitive.STRING),
                    // PLAN-date-extreme-precision-tie DT4 (b): the tie-break mode, a literal of
                    // {hull, precise} read by GroupedAggregate.readTies
                    Parameter.optional("ties", Primitive.STRING));
        }
        // Runbook W6 (PLAN-record-count-function): record_count ported from the RECORD_COUNT
        // operation onto the same mechanism (RecordCount.spec reads the call). No target (R6:
        // the operation never read one); `group` is OPTIONAL (an ungrouped call counts the whole
        // target table, dataset-level) and admits a `$` member the plan splices at evaluation
        // (`[USUBJID, --TESTCD, $TIMING_VARIABLES]`); `regex` is the is_unique_set key
        // normalisation the operation declared and never read (D1). The bare record_count() the
        // registry used to hold as a separate zero-arg entry is this descriptor's ungrouped,
        // unfiltered branch.
        value(fns, net.cumba.corej.core.exec.RecordCount.NAME,
                Parameter.optional("domain",
                        net.cumba.corej.core.expr.typed.ExprType.Primitive.DATASET_REFERENCE),
                opt("filter"), Parameter.optional("group", new ListOf(Primitive.COLUMN_REFERENCE)),
                keepMissings(), Parameter.optional(
                        net.cumba.corej.core.exec.RecordCount.REGEX_PARAMETER, Primitive.REGEX));
        // PLAN-corej-engine-sdtm-increment-gaps G-350 (ENG-D16–D19): codetable_terms — per
        // record, the terms a seeded CDISC codetable pairs with the record's key tuple. Compiled
        // by its own arm (ExprCompiler.compileCodetableTerms), which reads the key column NAMES:
        // key= is one column or a list (so typed unknown, the arm's strict reader decides);
        // codetable= is CodetableIds.KNOWN, role= result / unit. The LIBRARY capability gates it
        // (library_available(); a per-record call gets no available() term, G-415).
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.CodetableTerms.NAME, List.of(
                Parameter.required(net.cumba.corej.core.exec.CodetableTerms.CODETABLE_PARAMETER,
                        Primitive.STRING),
                Parameter.required(net.cumba.corej.core.exec.CodetableTerms.KEY_PARAMETER,
                        Unknown.UNKNOWN),
                Parameter.optional(net.cumba.corej.core.exec.CodetableTerms.ROLE_PARAMETER,
                        Primitive.STRING)),
                FunctionKind.VALUE, null)
                        .withProvider(net.cumba.corej.core.expr.eval.ProviderNeed.LIBRARY));
        // Runbook W7 (PLAN-distinct-function): distinct ported from the DISTINCT operation onto
        // the same mechanism (Distinct.spec reads the call). ONE positional target of TWO shapes
        // (R6, the one KEEP-both callable): a column ⇒ the set of its distinct values, a list of
        // columns ⇒ the set of distinct row tuples — so the slot is typed Unknown and the strict
        // reader decides the shape (and carries R1's refusal of a quoted name itself). `group`
        // is optional and takes a column target only (a per-row list per group); `filter` is
        // the boolean form; `keep_missings` needs a `group`.
        value(fns, net.cumba.corej.core.exec.Distinct.NAME, req("name"),
                Parameter.optional("domain",
                        net.cumba.corej.core.expr.typed.ExprType.Primitive.DATASET_REFERENCE),
                opt("filter"), Parameter.optional("group", new ListOf(Primitive.COLUMN_REFERENCE)),
                keepMissings());
        // Runbook W1b RO (PLAN-engine-gap-row-ordinal R1; owner O17 `by=`): sequence on the same
        // plan (Sequence.spec reads the call) — one column target, its group's values in sort-key
        // order per row, or one dataset-level list; by= a list of column references (bare, or
        // asc() / desc() descriptors — a splice slot, GroupSplice.SPLICE_SLOTS).
        value(fns, net.cumba.corej.core.exec.Sequence.NAME, req("name"),
                Parameter.optional("domain",
                        net.cumba.corej.core.expr.typed.ExprType.Primitive.DATASET_REFERENCE),
                opt("filter"), Parameter.optional("group", new ListOf(Primitive.COLUMN_REFERENCE)),
                Parameter.optional(net.cumba.corej.core.exec.SortKeys.PARAMETER,
                        new ListOf(Primitive.SORT_KEY)),
                keepMissings());
        // runbook W1b VA (PLAN-engine-gap-value-addressed V1 / V4): the value-addressed record
        // count and key verdict, compiled by ExprCompiler's dedicated arms (the keys= list is a
        // splice slot, GroupSplice.SPLICE_SLOTS; `dataset` a name slot — a string names the
        // dataset; `key_variable` a value whose templates the bind-time resolver keeps,
        // ExprPrefixResolver.keepsTemplate — Q3)
        // T2 fold (review L1-M2, coordinator "taken + why"): the count is PER POINTER ROW - its
        // keys= are this row's values - so it is a declared row reader whatever its operands'
        // level (`keys=$k` beside dataset-level operands used to read DATASET, and a binding
        // folded to row 0's count); referenced_key_is_unique is not (DomainScan's arm)
        // G-303 (PLAN-corej-landing-engine-gaps, LG3 (a)): the optional target-side `filter`, the
        // type record_count's filter declares; read in full at load by
        // ReferencedRecordCount.readFilter (the loader's tailored reader) — a positional filter,
        // a `$`-binding, any wildcard (`--`, an ADaM capture template, a `*` glob, `${…}`) and a
        // qualified name are refused there
        fns.add(new FunctionDescriptor(net.cumba.corej.core.exec.ReferencedRecordCount.NAME,
                List.of(req(net.cumba.corej.core.exec.ReferencedRecordCount.DATASET_PARAMETER)
                        .asNameSlot(),
                        req(net.cumba.corej.core.exec.ReferencedRecordCount.VALUE_PARAMETER),
                        req(net.cumba.corej.core.exec.ReferencedRecordCount.KEY_VARIABLE_PARAMETER),
                        Parameter.optional(
                                net.cumba.corej.core.exec.ReferencedRecordCount.KEYS_PARAMETER,
                                new ListOf(Primitive.COLUMN_REFERENCE)),
                        opt(net.cumba.corej.core.exec.ReferencedRecordCount.FILTER_PARAMETER)),
                FunctionKind.VALUE, null).readingRows());
        // PLAN-corej-engine-followups-0e EF1 (b) (catalog Q158 / Q165): keep_missings= on the
        // key verdict, the grouped functions' literal-only switch — default true (Q5, the
        // is_unique_set policy), false drops a record whose tuple has a blank component
        // (ReferencedKeyUniqueness.policy; RulePackageLoader's tailored reader refuses a
        // non-literal at load)
        value(fns, net.cumba.corej.core.exec.ReferencedKeyUniqueness.NAME,
                req(net.cumba.corej.core.exec.ReferencedRecordCount.DATASET_PARAMETER).asNameSlot(),
                req(net.cumba.corej.core.exec.ReferencedRecordCount.KEY_VARIABLE_PARAMETER),
                Parameter.optional(net.cumba.corej.core.exec.ReferencedRecordCount.KEYS_PARAMETER,
                        new ListOf(Primitive.COLUMN_REFERENCE)),
                keepMissings());
        return List.copyOf(fns);
    }


    private static void bool(List<FunctionDescriptor> fns, String name, Parameter... params)
    {
        fns.add(new FunctionDescriptor(name, List.of(params), FunctionKind.BOOLEAN, null));
    }


    private static void value(List<FunctionDescriptor> fns, String name)
    {
        fns.add(new FunctionDescriptor(name, List.of(Parameter.optional("name", Unknown.UNKNOWN)),
                FunctionKind.VALUE, null));
    }


    /** As {@link #value(List, String)}, the optional {@code name} declared a name slot. */
    private static void namedValue(List<FunctionDescriptor> fns, String name)
    {
        fns.add(new FunctionDescriptor(name,
                List.of(Parameter.optional("name", Unknown.UNKNOWN).asNameSlot()),
                FunctionKind.VALUE, null));
    }


    private static void value(List<FunctionDescriptor> fns, String name, Parameter... params)
    {
        fns.add(new FunctionDescriptor(name, List.of(params), FunctionKind.VALUE, null));
    }


    private static Parameter req(String name)
    {
        return Parameter.required(name, Unknown.UNKNOWN);
    }


    /** A required {@code unknown} parameter that is a name slot. */
    private static Parameter reqName(String name)
    {
        return req(name).asNameSlot();
    }


    private static Parameter opt(String name)
    {
        return Parameter.optional(name, Unknown.UNKNOWN);
    }


    /**
     * {@code by=} on {@code empty_within_except_last_row} and {@code has_next_corresponding_record}
     * (O17): one column, or {@code [asc(COL)]} — declared where the retired {@code ordering=} stood
     * (runbook W4 OR2, a rename in place), required as it was (T2 fold, review L4-MED-1). Their
     * compiler arms read it BY KEYWORD only, so a positional key is refused at load naming
     * {@code by=} ({@code SortKeys.checkSingleKeyCall}, W4 fold R5 P1-M1) — it bound here and was
     * lost there, degrading the rule.
     */
    private static Parameter by()
    {
        // T2 fold (review L4-MED-1, O17 "pure rename"): the retired ordering= was REQUIRED, so is
        // by= - declared so, the binder refuses a call without it on every path
        // engine-language EL1-P2: typed list<sort-key> like the other three by= slots
        return Parameter.required(net.cumba.corej.core.exec.SortKeys.PARAMETER,
                new ListOf(Primitive.SORT_KEY));
    }


    /** {@code within=} — single reference, list, or EC-24 coalesced list-of-lists. */
    private static Parameter within()
    {
        return Parameter.optional("within", Unknown.UNKNOWN);
    }


    /**
     * A required {@code within=}: one column or a list (one composite partition key) for
     * {@code present_on_multiple_rows_within} ({@code PLAN-engine-corpus-unowned-gaps} UG-1) and
     * {@code has_next_corresponding_record} ({@code PLAN-corej-engine-sdtm-increment-gaps} G-401,
     * ENG-D27); only an empty list is refused — the declared type admits both shapes.
     */
    private static Parameter reqWithin()
    {
        return Parameter.required("within", Unknown.UNKNOWN);
    }


    /** {@code keys=[…]} of column references (group/relationship operators). */
    private static Parameter columnKeys()
    {
        return Parameter.optional("keys", new ListOf(Primitive.COLUMN_REFERENCE));
    }


    /** {@code regex=} — a string literal today (see class javadoc), required or optional. */
    private static Parameter regex(boolean required)
    {
        return required ? Parameter.required("regex", Primitive.STRING)
                : Parameter.optional("regex", Primitive.STRING);
    }


    private static Parameter keepMissings()
    {
        return Parameter.optional("keep_missings", Primitive.BOOLEAN);
    }


    private static Parameter includeEmpty()
    {
        return Parameter.optional("include_empty", Primitive.BOOLEAN);
    }


    /** The single positional member-list literal of the uniqueness-set operators. */
    private static Parameter members()
    {
        return Parameter.required("members", new ListOf(Primitive.COLUMN_REFERENCE));
    }
}
