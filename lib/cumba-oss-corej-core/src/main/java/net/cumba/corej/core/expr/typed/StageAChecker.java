package net.cumba.corej.core.expr.typed;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import net.cumba.corej.core.exec.JoinedRowFold;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.MetadataOperandMapping;
import net.cumba.corej.core.expr.SubstitutionReplacement;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.convert.BindingInliner;
import net.cumba.corej.core.expr.eval.ArgumentBinder;
import net.cumba.corej.core.expr.eval.BoolListVector;
import net.cumba.corej.core.expr.eval.BroadcastFold;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.FunctionDescriptor;
import net.cumba.corej.core.expr.eval.FunctionKind;
import net.cumba.corej.core.expr.eval.FunctionRegistry;
import net.cumba.corej.core.expr.eval.ListArgument;
import net.cumba.corej.core.expr.eval.MetadataAttribute;
import net.cumba.corej.core.expr.eval.MetadataLevel;
import net.cumba.corej.core.expr.eval.MetadataNormalizer.Normalization;
import net.cumba.corej.core.expr.eval.NameListBinding;
import net.cumba.corej.core.expr.eval.NameSlots;
import net.cumba.corej.core.expr.eval.Parameter;
import net.cumba.corej.core.expr.typed.ExprType.ListOf;
import net.cumba.corej.core.expr.typed.ExprType.Primitive;
import net.cumba.corej.core.expr.typed.ExprType.Unknown;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.OutputVariableToken;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.report.Severity;
import org.jspecify.annotations.Nullable;

/**
 * The stage-A checker of the typed-expression specification
 * ({@code .claude/docs/specs/SPEC-typed-expression-engine.md} §2): runs <b>once, at load, knowing
 * the expression only</b>, builds the {@link TypedExpr typed AST} — every node carrying
 * {@code (type, granularity, cursor)} — and checks what is decidable without a dataset: arity,
 * statically-known parameter types, the level algebra (§1.3 join / §1.4 raising, with the excluded
 * {@code group × cursor} cell, D67), list-literal homogeneity, name-position rules, binding order,
 * and {@code (attribute, metadata-level)} legality. Column types, absent columns and everything
 * else dataset-dependent are stage B's (D10) and are deliberately <b>not</b> judged here — a
 * dereferenced column types as {@link Unknown#UNKNOWN}, and unknown conflicts with nothing.
 *
 * <p>
 * <b>Phase 2 contract: no evaluation change.</b> Findings of an {@link StageAErrorKind#armed()}
 * kind append to the rule's {@code loadError} (the existing park path — the rule reports
 * {@code ERROR} once); every armed kind is measured at zero newly parked rules over the shipped
 * corpora, so production verdicts are untouched. Observe-only kinds are recorded on the report and
 * logged, never parked.
 * </p>
 *
 * <p>
 * The level classification deliberately mirrors {@code DomainScan}'s (the load-time inference the
 * runner dispatches on), refined onto the §1.3 product: {@code DomainScan}'s row cursor is the
 * {@code dataset < record} granularity axis, its variable cursor is {@link Cursor#PRESENT}, and
 * grouped operations — which the runtime still materialises per row ({@code PER_ROW_WHEN_GROUPED},
 * D91b's "group is invisible today") — are typed at their true {@code group(K)} granularity here,
 * because the typed tree is a report in phase 2, not a routing input.
 * </p>
 */
public final class StageAChecker
{

    /** The one varname-anchored call whose parameters stage A judges (runbook W1b BL1). */
    private static final String MAX_VALUE_LENGTH = "max_value_length";

    private static final System.Logger LOGGER = System.getLogger(StageAChecker.class.getName());

    /**
     * Measurement hook: when set, every checked rule's report is offered to the observer. Used by
     * the corpus measurement runs that gate arming (see {@link StageAErrorKind}); never set in
     * production.
     */
    private static final AtomicReference<@Nullable BiConsumer<Rule, StageAReport>> OBSERVER = new AtomicReference<>();

    /**
     * Names whose call form anchors on the variable cursor.
     *
     * <p>
     * ⚠ <b>Corrected 2026-09-21.</b> This said <i>"unless given an explicit name"</i>, which is
     * true of {@code max_value_length} alone. The other two —
     * {@code library_variable_code_pair_matches} and {@code define_variable_decode_matches} —
     * <b>reject</b> an explicit name outright ({@code ExprCompiler}: <i>"expects varname() or no
     * argument"</i>), so for them the cursor anchoring is unconditional and they are unusable in a
     * {@code plans/done/PLAN-expansion-over-all-variables.md} expansion.
     * </p>
     *
     * <p>
     * ⚑ The same sentence is mirrored on {@code DomainScan.VARNAME_ANCHORED_CALLS}; both were
     * corrected together, because a shared census with one stale half is how the two cascades
     * drift.
     * </p>
     */
    private static final Set<String> VARNAME_ANCHORED_CALLS = Set.of("max_value_length",
            "library_variable_code_pair_matches", "define_variable_decode_matches");

    /** The date-family predicates of SPEC §5.3 (D27), each taking two same-base operands. */
    private static final Set<String> DATE_PREDICATES = Set.of("date_contains", "date_overlaps");

    /** The time-family predicates of SPEC §5.3 (D27). */
    private static final Set<String> TIME_PREDICATES = Set.of("time_contains", "time_overlaps");

    /** The temporal conversions, part accessors and hull bounds {@link #temporalCall} types. */
    private static final Set<String> TEMPORAL_CALLS = Set.of("date", "time", "date_part",
            "time_part", "earliest_possible", "latest_possible", "duration");

    /** The {@code by=[asc(COL), desc(COL)]} sort-key descriptor calls of is_sorted_by. */
    private static final Set<String> ORDERING_DESCRIPTORS = Set.of("asc", "desc");

    /** Bare-operand builtin names that read the (record × cursor) cell. */
    private static final Set<String> CELL_BUILTINS = Set.of("variable_value",
            "variable_value_length");

    /** Builtin operand names whose value is numeric. */
    private static final Set<String> NUMERIC_BUILTINS = Set.of("variable_length", "variable_size",
            "variable_max_size", "variable_value_length", "record_count",
            "library_variable_ordinal", "library_variable_length", "define_variable_ordinal",
            "define_variable_length", "define_vlm_length");

    /** The recovery level used to continue after the excluded {@code group × cursor} cell. */
    private static final Level EXCLUDED_CELL_RECOVERY = Level.VARIABLE_VALUE;

    private final Rule rule;

    /**
     * Phase 5: the bind-time column-level refinement hook (D39a — an absent column is a
     * dataset-level constant). {@link ColumnLevelResolver#STAGE_A} at load, where no dataset is
     * known.
     */
    private final ColumnLevelResolver columnLevels;

    private final Map<String, Level> bindingLevels;

    /**
     * The statically-known result type of each {@code $}-binding — the type its compiled expression
     * walks to with this very checker ({@code min_date}/{@code max_date} type {@code date} through
     * {@code ElementTable}, a column read stays a column reference, …); a binding that does not
     * walk stays {@link Unknown#UNKNOWN}.
     */
    private final Map<String, ExprType> bindingTypes;

    private final List<StageAFinding> findings = new ArrayList<>();

    /** {@link #boundExpressions()}, computed on first use. */
    private @Nullable Map<String, Expr> bound;

    /**
     * The root being walked, for the locating prefix of a {@link StageAErrorKind#PARAMETER_TYPE}
     * finding (review r1 tests M2: the finding is the rule's user-visible ERROR message, so it
     * names the Check level, the Precondition or the binding it was found in):
     * {@code Check (ERROR)}, {@code Precondition}, {@code binding $x}.
     */
    private String where = "the expression";

    /**
     * Whether the root being walked is a Check level ({@code PLAN-cg0218-transition-day-precision}
     * P4): the quantifiers {@code any} / {@code all} / {@code none} are legal only there, reached
     * through {@code and} / {@code or} / {@code not} alone ({@link #operandOwners} empty).
     */
    private boolean checkLevelRoot;

    /**
     * The comparison and call nodes whose operands / arguments enclose the node being walked —
     * empty at a logical position (the root, or under {@code and} / {@code or} / {@code not}).
     */
    private final Deque<Expr> operandOwners = new ArrayDeque<>();

    /**
     * The {@code joined(…)} call the quantifier being walked expects as its argument (node
     * identity), or {@code null}: a {@code joined} met anywhere else is a P4 finding.
     */
    private @Nullable Expr expectedJoined;

    /**
     * The quantifier arguments admitted as a {@code list<boolean>} producer — an element-wise
     * predicate call or a {@code $} reference ({@code PLAN-elementwise-boolean-predicates} P5,
     * runbook W1a EB3), by node identity: a {@code list<boolean>}-typed node anywhere else, and not
     * the root of a binding, is the Q3 / P4 finding ({@link #boolListJudged}).
     */
    private final Set<Expr> admittedBoolLists = java.util.Collections
            .newSetFromMap(new IdentityHashMap<>());

    /** The binding expression being scanned (its root may be a {@code list<boolean>}, Q3). */
    private @Nullable Expr bindingRoot;

    /**
     * Review r2 F1: every list literal holding a {@code $} (binding) element, with the root it was
     * found in and the first such binding — keyed by node identity. Outside a splice slot
     * ({@link #splices}) the compiler reads such an element as its TEXT ({@code "$codes"}), a
     * silent wrong verdict, so every literal still unclaimed by {@link #checkColumnReferenceList}
     * after the walk is an armed finding ({@link #fileUnclaimedBindingElements}).
     */
    private final IdentityHashMap<Expr, String[]> bindingElementLiterals = new IdentityHashMap<>();

    private final Set<Expr> judgedLiterals = java.util.Collections
            .newSetFromMap(new IdentityHashMap<>());

    /**
     * The rule's name-list bindings ({@link NameListBinding} — {@code $keys: [STUDYID, USUBJID]},
     * D1-A, runbook W1a E2), from {@link #scanBindings}: typed {@code list<column-reference>} at
     * level dataset, read only at a splice slot (coordinator decision 9).
     */
    private final Map<String, Expr> nameListBindings = new HashMap<>();

    /**
     * Every walked reference to a name-list binding → the root it stands in; a splice slot admits
     * its reference ({@link #admittedNameListReads}), every other one is filed after the walk with
     * the hint ({@link #fileUnclaimedNameListReads}).
     */
    private final IdentityHashMap<Expr, String> nameListReads = new IdentityHashMap<>();

    private final Set<Expr> admittedNameListReads = java.util.Collections
            .newSetFromMap(new IdentityHashMap<>());

    /** Every reference name seen while walking, for the match-dataset checks. */
    private final List<String> referencedNames = new ArrayList<>();

    private StageAChecker(Rule rule)
    {
        this(rule, ColumnLevelResolver.STAGE_A);
    }


    /**
     * ⚠ Constructs without walking anything: {@link #scanBindings} is the first step of every entry
     * point, INSIDE its try ({@code PLAN-stage-a-parameter-type-arming} C4 — a binding walk that
     * threw from the constructor escaped {@link #check}'s "never throws" contract).
     */
    private StageAChecker(Rule rule, ColumnLevelResolver columnLevels)
    {
        this.rule = rule;
        this.columnLevels = columnLevels;
        this.bindingLevels = new HashMap<>();
        this.bindingTypes = new HashMap<>();
    }


    /**
     * Sets (or clears) the measurement observer. Test / measurement use only.
     *
     * @return the observer that was installed before, so a caller restores it in its
     *         {@code finally} instead of clearing to {@code null} — a reset blinds every later
     *         observer in the same JVM (review r1 tests 5: a corpus census test did exactly that to
     *         the plan's probe)
     */
    public static @Nullable BiConsumer<Rule, StageAReport> setObserver(
            @Nullable BiConsumer<Rule, StageAReport> observer)
    {
        return OBSERVER.getAndSet(observer);
    }


    /**
     * Checks one rule's raised, canonicalised level expressions and applies the outcome: armed
     * findings append to the rule's {@code loadError} (spec §9 — load error, rule parked,
     * {@code ERROR} once), observe-only findings are logged. Never throws: a checker failure is
     * itself a finding ({@link StageAErrorKind#CHECKER_FAILURE}) and never parks the rule.
     *
     * @param rule
     *            the rule under load
     * @param levels
     *            the per-level expressions, as {@code installNativeExpr} raised them
     * @return the report
     */
    public static StageAReport runAndApply(Rule rule, SequencedMap<Severity, Expr> levels)
    {
        return runAndApply(rule, levels, null);
    }


    /**
     * {@link #runAndApply(Rule, SequencedMap)} with the rule's raised, canonicalised
     * {@code Precondition} as one more root ({@code PLAN-stage-a-parameter-type-arming} Q2 / C2:
     * every Precondition is checked, the engine-injected ones included — an engine-written root is
     * no less a root, and UNIFORMITY forbids a location-dependent answer).
     *
     * @param rule
     *            the rule under load
     * @param levels
     *            the per-level expressions, as {@code installNativeExpr} raised them
     * @param precondition
     *            the raised, canonicalised Precondition, or {@code null} when the rule has none
     * @return the report
     */
    public static StageAReport runAndApply(Rule rule, SequencedMap<Severity, Expr> levels,
            @Nullable Expr precondition)
    {
        StageAReport report = check(rule, levels, precondition);
        apply(rule, report);
        BiConsumer<Rule, StageAReport> observer = OBSERVER.get();
        if (observer != null)
        {
            observer.accept(rule, report);
        }
        return report;
    }


    /**
     * The <b>precondition-only</b> entry for a Precondition installed on an already-loaded rule
     * ({@code RulePackageLoader.installEngineInternalPrecondition}): the bindings are scanned for
     * their types only — their own findings and the binding-order checks were filed when the rule
     * loaded and are not re-reported — then the Precondition is walked as a root exactly as
     * {@link #check(Rule, SequencedMap, Expr)} walks one, armed findings park the rule, and the
     * measurement observer is <b>not</b> fired a second time for the rule. Never throws (a checker
     * failure is the {@link StageAErrorKind#CHECKER_FAILURE} finding).
     *
     * <p>
     * The rule-level {@code Match_Datasets} checks run over this one root plus the bindings' dotted
     * references, as at load, and the repeated-rows lint ({@code AGGREGATE_OVER_REPEATED_ROWS})
     * over this one root. Only an observe-only kind can be re-reported by that: an armed one would
     * have parked the rule at load, and the caller skips a parked rule.
     * </p>
     *
     * @param rule
     *            the loaded rule, not parked
     * @param precondition
     *            the raised, canonicalised Precondition
     * @return the report (levels empty)
     */
    public static StageAReport runAndApplyPrecondition(Rule rule, Expr precondition)
    {
        StageAChecker checker = new StageAChecker(rule);
        TypedExpr typed = null;
        try
        {
            checker.scanBindings(rule.bindingOrder());
            // the bindings were judged at load: their findings AND their binding-literal ledger
            // (r2 F1) are dropped here, or the Precondition pass would file them a second time
            checker.findings.clear();
            checker.bindingElementLiterals.clear();
            checker.judgedLiterals.clear();
            checker.nameListReads.clear();
            checker.admittedNameListReads.clear();
            typed = checker.walkPrecondition(precondition);
            checker.listFunctionReads(precondition, "the Precondition");
            checker.checkMatchDatasets(List.of(precondition));
            // the OD-6 gap lint left checkMatchDatasets (one walk from check(), item 4); this
            // pass calls it itself, over the Precondition only: the bindings were judged at load
            // (pack-1 review 1b LOW-3)
            checker.checkAggregatesOverRepeatedRows(List.of(precondition));
            checker.fileUnclaimedBindingElements();
        }
        catch (RuntimeException ex)
        {
            checker.findings.add(new StageAFinding(StageAErrorKind.CHECKER_FAILURE,
                    "stage-A checker failed on rule " + rule.getId() + ": " + ex));
        }
        StageAReport report = new StageAReport(new LinkedHashMap<>(), typed, checker.findings);
        apply(rule, report);
        return report;
    }


    /** Files the report's armed findings as the rule's load error and logs the observed ones. */
    private static void apply(Rule rule, StageAReport report)
    {
        List<StageAFinding> armed = report.armedFindings();
        if (!armed.isEmpty())
        {
            String joined = String.join("; ", armed.stream().map(StageAFinding::toString).toList());
            String error = "stage A: " + joined;
            rule.addLoadError(error);
        }
        for (StageAFinding failure : report.findings())
        {
            if (failure.kind() == StageAErrorKind.CHECKER_FAILURE)
            {
                // review r1 sem L2: a checker defect is never armed, but it is never silent either
                LOGGER.log(System.Logger.Level.WARNING, "stage A could not judge rule {0}: {1}",
                        rule.effectiveId(), failure.message());
            }
        }
        if (!report.observedFindings().isEmpty() && LOGGER.isLoggable(System.Logger.Level.DEBUG))
        {
            LOGGER.log(System.Logger.Level.DEBUG, "stage A observations for {0}: {1}", rule.getId(),
                    report.observedFindings());
        }
    }


    /**
     * Checks one rule's raised level expressions without applying anything to the rule.
     */
    public static StageAReport check(Rule rule, SequencedMap<Severity, Expr> levels)
    {
        return check(rule, levels, null);
    }


    /**
     * Checks one rule's raised level expressions and its raised Precondition (when it carries one)
     * without applying anything to the rule. The Precondition is held to the same boolean-root rule
     * as a Check level and takes part in the list-function and {@code Match_Datasets} checks.
     */
    public static StageAReport check(Rule rule, SequencedMap<Severity, Expr> levels,
            @Nullable Expr precondition)
    {
        StageAChecker checker = new StageAChecker(rule);
        SequencedMap<Severity, TypedExpr> typed = new LinkedHashMap<>();
        TypedExpr typedPrecondition = null;
        try
        {
            checker.scanBindings(rule.bindingOrder());
            List<Root> roots = new ArrayList<>();
            for (Map.Entry<Severity, Expr> level : levels.entrySet())
            {
                checker.where = "Check (" + level.getKey() + ")";
                checker.checkLevelRoot = true;
                typed.put(level.getKey(), checker.walkRoot(level.getValue(), "the Check root"));
                roots.add(new Root(level.getValue(), "the Check (" + level.getKey() + ")"));
            }
            checker.checkLevelRoot = false;
            if (precondition != null)
            {
                typedPrecondition = checker.walkPrecondition(precondition);
                roots.add(new Root(precondition, "the Precondition"));
            }
            checker.where = "the rule";
            checker.checkBindingOrder();
            checker.checkListFunctionReads(roots);
            checker.checkMatchDatasets(roots.stream().map(Root::expr).toList());
            // the bindings' aggregates count over the same view as the Check's — ONE walk over
            // the Check roots, the Precondition and the bindings, so an operand both a binding
            // and the Check read is reported once (PLAN-merge-followups item 4); here, not in
            // the Precondition pass, which drops the bindings' findings
            List<Expr> aggregateRoots = new ArrayList<>(roots.size() + rule.bindingOrder().size());
            roots.forEach(r -> aggregateRoots.add(r.expr()));
            rule.bindingOrder().forEach(b -> aggregateRoots.add(b.expression()));
            checker.checkAggregatesOverRepeatedRows(aggregateRoots);
            checker.fileUnclaimedBindingElements();
        }
        catch (RuntimeException ex)
        {
            // A checker defect must never park a rule — that would be an evaluation change
            // caused by the instrument (phase 2's headline constraint).
            checker.findings.add(new StageAFinding(StageAErrorKind.CHECKER_FAILURE,
                    "stage-A checker failed on rule " + rule.getId() + ": " + ex));
        }
        return new StageAReport(typed, typedPrecondition, checker.findings);
    }


    /** Walks one root and holds it to the boolean-root rule. */
    private TypedExpr walkRoot(Expr expr, String position)
    {
        TypedExpr root = walk(expr);
        judgeConditionReference(root, expr);
        if (root.type().dereference() != Unknown.UNKNOWN
                && root.type().dereference() != Primitive.BOOLEAN && !isBoolList(root.type()))
        {
            find(StageAErrorKind.PARAMETER_TYPE,
                    position + " must be boolean, not " + root.type().describe());
        }
        return root;
    }


    private TypedExpr walkPrecondition(Expr precondition)
    {
        where = "Precondition";
        return walkRoot(precondition, "the Precondition root");
    }

    /** A root of the rule — a Check level or the Precondition — with its label for messages. */
    private record Root(Expr expr, String label)
    {
    }

    private void find(StageAErrorKind kind, String message)
    {
        // review r1 tests M2: a PARAMETER_TYPE finding is the rule's ERROR message, so it names
        // the root it was found in — Check (<level>), Precondition, or binding $x
        findings.add(new StageAFinding(kind,
                kind == StageAErrorKind.PARAMETER_TYPE ? where + ": " + message : message));
    }


    /**
     * The operand text of a finding, abbreviated: {@code  (len(AEOUT) == "5")} — the second half of
     * the locating message (review r1 tests M2).
     */
    private static String at(Expr node)
    {
        String text;
        try
        {
            text = net.cumba.corej.core.expr.ExpressionPrinter.print(node);
        }
        catch (RuntimeException ex)
        {
            return "";
        }
        return " (" + (text.length() > 120 ? text.substring(0, 117) + "..." : text) + ")";
    }


    /**
     * A caught throwable's message, never {@code null}. Every {@link ExpressionException} and
     * {@link ExcludedLevelCellException} constructor requires one, so the fallback is unreachable
     * today; it exists so a future message-less throwable becomes a named finding rather than a
     * finding whose whole diagnosis is the word {@code null}. (NullAway: {@code getMessage()} is
     * {@code @Nullable} on {@code Throwable}, and a finding's message is not.)
     *
     * @param aThrown
     *            the caught throwable
     * @return its message, or its {@code toString()} when it carries none
     */
    private static String messageOf(Throwable aThrown)
    {
        String message = aThrown.getMessage();
        return message != null ? message : aThrown.toString();
    }

    // ------------------------------------------------------------------
    // The walker
    // ------------------------------------------------------------------


    private TypedExpr walk(Expr e)
    {
        return switch (e)
        {
        case Expr.And a -> logical(e, a.parts(), "and");
        case Expr.Or o -> logical(e, o.parts(), "or");
        case Expr.Not n -> not(n);
        case Expr.Binary b -> binary(b);
        case Expr.Lit lit -> literal(lit);
        case Expr.Ref r -> boolListJudged(ref(r));
        case Expr.Call c -> boolListJudged(call(c));
        };
    }


    /**
     * Q3 / P4 of {@code PLAN-elementwise-boolean-predicates} (runbook W1a EB3): a node typed
     * {@code list<boolean>} — an element-wise predicate over a list, or a {@code $} binding holding
     * one — is legal as a quantifier's argument ({@link #admittedBoolLists}) and as the root of a
     * binding ({@link #bindingRoot}); anywhere else — a condition position, a comparison or
     * membership operand (where {@code ExprType.compatible} would admit list-vs-list and
     * {@code true in $ok}), a function argument, a binding of the binding — it is the armed finding
     * carrying the hint. Filed once, at the node; {@link #requireBoolean} and {@link #walkRoot}
     * leave it to this ledger.
     */
    private TypedExpr boolListJudged(TypedExpr typed)
    {
        if (!isBoolList(typed.type()))
        {
            return typed;
        }
        Expr node = typed.node();
        if (admittedBoolLists.contains(node) || node == bindingRoot)
        {
            return typed;
        }
        find(StageAErrorKind.PARAMETER_TYPE,
                (node instanceof Expr.Ref ref ? BoolListVector.bindingHint(ref.name())
                        : BoolListVector.quantifyHint(((Expr.Call) node).name())) + at(node));
        return typed;
    }


    private static boolean isBoolList(ExprType type)
    {
        return type.dereference() instanceof ListOf list
                && list.element().dereference() == Primitive.BOOLEAN;
    }


    private TypedExpr logical(Expr node, List<Expr> parts, String op)
    {
        List<TypedExpr> children = new ArrayList<>(parts.size());
        Level level = Level.STUDY;
        for (Expr part : parts)
        {
            TypedExpr child = walk(part);
            requireBoolean(child, "an operand of '" + op + "'", node);
            judgeConditionReference(child, node);
            level = join(level, child.level());
            children.add(child);
        }
        return new TypedExpr(node, Primitive.BOOLEAN, level, children);
    }


    private TypedExpr not(Expr.Not n)
    {
        TypedExpr inner = walk(n.inner());
        requireBoolean(inner, "the operand of 'not'", n);
        judgeConditionReference(inner, n);
        return new TypedExpr(n, Primitive.BOOLEAN, inner.level(), List.of(inner));
    }


    /**
     * {@code PLAN-binding-substitutability-e6-gaps} G3 (BF-C3; BF-Q3 ⓐ, owner 2026-10-18: the
     * narrow gate): a {@code $}-binding in condition position — a root, an operand of {@code and} /
     * {@code or} / {@code not}, in the Check, the Precondition and a binding expression alike — is
     * a condition iff its expression, followed through aliases, is condition-shaped as
     * {@code compileBool} accepts it inline ({@code ExprCompiler.isConditionExpr}, the join-match
     * flag included); otherwise the inline refusal's own sentence
     * ({@code ExprCompiler.conditionBindingRefusal}). The compiler's {@code Ref} arm is structural
     * and admits any admitted binding, so this gate (and the loader's twin for the trees stage A
     * never walks) is what keeps {@code $v: DTHFL}, {@code not $v} a load error, as the inline
     * {@code not DTHFL} is. An undeclared name keeps its own finding.
     */
    private void judgeConditionReference(TypedExpr operand, Expr context)
    {
        if (!(operand.node() instanceof Expr.Ref ref)
                || ref.kind() != net.cumba.corej.core.expr.OperandKind.OPERATION_REF)
        {
            return;
        }
        Expr held = BindingInliner.boundExpression(ref, boundExpressions());
        if (held != ref && !ExprCompiler.isConditionExpr(held))
        {
            find(StageAErrorKind.PARAMETER_TYPE,
                    ExprCompiler.conditionBindingRefusal(ref.name(), held) + at(context));
        }
    }


    private void requireBoolean(TypedExpr operand, String position, Expr context)
    {
        ExprType t = operand.type().dereference();
        if (t != Unknown.UNKNOWN && t != Primitive.BOOLEAN && !isBoolList(t))
        {
            find(StageAErrorKind.PARAMETER_TYPE,
                    position + " must be boolean, not " + t.describe() + at(context));
        }
    }


    private TypedExpr binary(Expr.Binary b)
    {
        operandOwners.push(b);
        TypedExpr left = walk(b.left());
        TypedExpr right = walk(b.right());
        operandOwners.pop();
        Level level = join(left.level(), right.level());
        List<TypedExpr> children = List.of(left, right);
        switch (b.op())
        {
        case EQ, NEQ, LT, GT, LE, GE -> comparison(b, left, right);
        case MATCH, NMATCH -> regexMatch(b, left, right);
        case IN, NOT_IN -> membership(b, left, right);
        case ADD, SUB, MUL, DIV ->
        {
            requireNumber(left, "the left operand of arithmetic", b);
            requireNumber(right, "the right operand of arithmetic", b);
            return new TypedExpr(b, Primitive.NUMBER, level, children);
        }
        case SUBST ->
        {
            return new TypedExpr(b, substitution(b, left, right), level, children);
        }
        }
        return new TypedExpr(b, Primitive.BOOLEAN, level, children);
    }


    /**
     * The substitution operator {@code X ~ /pattern/replacement/}
     * ({@code PLAN-engine-gap-string-extract} §3 / N4, runbook W1b SX, coordinator decision D12): a
     * STRING over a string subject; over a list subject a {@code list<string>} — the operator is
     * element-wise, so a list is typed as a lifted call is ({@link #resultType}); over an unknown
     * (a {@code $} binding nobody typed) unknown, the shape being decided at evaluation. A numeric
     * (or any other non-string) subject is the {@code =~} error. The pattern is compiled here, at
     * load, and the replacement's {@code $n} / {@code ${name}} references are checked against the
     * pattern's groups ({@link SubstitutionReplacement}) — each defect the armed PARAMETER_TYPE
     * finding, a load error, never a per-row exception.
     */
    private ExprType substitution(Expr.Binary b, TypedExpr left, TypedExpr right)
    {
        ExprType subject = left.type().dereference();
        ExprType result;
        if (subject instanceof ListOf list)
        {
            ExprType element = list.element().dereference();
            if (element != Unknown.UNKNOWN && element != Primitive.STRING)
            {
                find(StageAErrorKind.PARAMETER_TYPE, "the left operand of ~ must be a string or"
                        + " a list of strings, not " + subject.describe() + at(b));
            }
            result = new ListOf(Primitive.STRING);
        }
        else
        {
            requireStringish(left, "the left operand of ~", b);
            // a column reference dereferences to unknown (its cell type is a stage-B fact) but
            // a cell is never a list, so the result is the scalar STRING; only a subject whose
            // own type is unknown (a binding nobody typed) stays unknown, as a lift does
            result = left.type() == Unknown.UNKNOWN ? Unknown.UNKNOWN : Primitive.STRING;
        }
        // the parser builds a `~` only with a SUBSTITUTION literal on the right, and no other
        // Expr producer changes a literal's kind (CJ-2 C62)
        Expr.Substitution literal = (Expr.Substitution) ((Expr.Lit) right.node()).value();
        java.util.regex.Pattern pattern;
        try
        {
            pattern = java.util.regex.Pattern.compile(literal.pattern());
        }
        catch (java.util.regex.PatternSyntaxException bad)
        {
            find(StageAErrorKind.PARAMETER_TYPE, "the pattern of ~ is not a valid regular"
                    + " expression: " + bad.getDescription() + at(b));
            return result;
        }
        String problem = SubstitutionReplacement.problem(pattern, literal.replacement());
        if (problem != null)
        {
            find(StageAErrorKind.PARAMETER_TYPE, "in ~ /" + literal.pattern() + "/"
                    + literal.replacement() + "/: " + problem + at(b));
        }
        return result;
    }


    private void comparison(Expr.Binary b, TypedExpr left, TypedExpr right)
    {
        listBindingComparison(b, b.left());
        listBindingComparison(b, b.right());
        if (b.op() == Expr.BinOp.EQ || b.op() == Expr.BinOp.NEQ)
        {
            foldProbeLiteralCase(b, b.left(), b.right());
            if (caseFoldOf(b.left()) == null)
            {
                // a fold on BOTH sides is judged once, from the left (CI-Q7's same-fold rule)
                foldProbeLiteralCase(b, b.right(), b.left());
            }
        }
        ExprType lt = left.type().dereference();
        ExprType rt = right.type().dereference();
        if (isOrderOperator(b.op()) && isStaticallyNonNumeric(lt) && isStaticallyNonNumeric(rt)
                && ExprCompiler.isUnmarkedComparison(b.left(), b.right()))
        {
            // SVY OQ5 (VS-Q1 (b)): the unmarked order route is numeric-only, so two text
            // operands are compared as numbers — silently never for dates and words
            find(StageAErrorKind.UNTAGGED_TEXT_ORDERING,
                    "an order comparison between two non-numeric operands (" + lt.describe()
                            + " and " + rt.describe() + ") needs a num(…), date(…), time(…)"
                            + " or duration(…) tag on one side: untagged it compares numbers and"
                            + " never holds for dates or words (SVY OQ5)" + at(b));
        }
        if (mixedTemporalString(lt, rt) || mixedTemporalString(rt, lt))
        {
            // §5.2: the operator applies only when BOTH sides are date (or both time); a mixed
            // temporal/string pair is the type error that forces the phase-3c corpus rewrite
            // (D71b) — never a reinterpretation of the untyped side (the plan's §1(4) defect).
            // Phase 3b types the temporal producers, so this is no longer vacuous; the kind is
            // OBSERVE-ONLY (its javadoc records the one rulespec that keeps it so).
            find(StageAErrorKind.MIXED_DATE_STRING_COMPARISON,
                    "a comparison must not mix date/time and string operands (" + lt.describe()
                            + " " + b.op() + " " + rt.describe()
                            + ") — convert the string side with date(...) / time(...)");
        }
        else if (!ExprType.compatible(lt, rt))
        {
            find(StageAErrorKind.PARAMETER_TYPE, "comparison operands disagree: " + lt.describe()
                    + " " + b.op() + " " + rt.describe() + at(b));
        }
    }


    /**
     * {@code SVY OQ6} (B5 S6): a case-fold probe compared with a literal not in the fold's case can
     * never match — {@code upper} / {@code lower} are plain functions since 2026-10-16 (the retired
     * surface folded the members too), so a rule written for the old surface would go silent.
     * Judged for {@code in} / {@code not in} (every string member of a list literal) and {@code ==}
     * / {@code !=} (a string literal on the other side); a literal with no cased character passes.
     * "Not in that case" is {@code Locale.ROOT} upper- / lower-casing, the fold {@code caseFold}
     * applies.
     *
     * <p>
     * ⭐ {@code PLAN-corej-case-insensitive-compare} CI-Q7 (owner 2026-10-24: <i>"Regarding upper,
     * agreed to the load error. Should be upper on both sides."</i>): a side that is no literal
     * must be the <b>same fold written explicitly</b> — {@code upper(X) == upper(Y)},
     * {@code upper(X) in upper($list)}. Anything else — a {@code $} binding (even one defined as
     * {@code upper(…)}), an accessor, a column, {@code concat(…)}, the opposite fold — is not
     * provably in the fold's case: a false negative under {@code ==} / {@code in}, every row under
     * {@code !=} / {@code not in}. CI-Q8 (a) exempts the self-comparison {@code upper(E) ==|!= E}
     * (the same expression on both sides): a case test ("E is not upper-case"), never a mistaken
     * fold comparison.
     * </p>
     */
    private void foldProbeLiteralCase(Expr.Binary b, Expr probe, Expr other)
    {
        Boolean upper = caseFoldOf(probe);
        if (upper == null)
        {
            return;
        }
        if (!(other instanceof Expr.Lit lit))
        {
            foldProbeOtherSide(b, (Expr.Call) probe, upper, other);
            return;
        }
        List<String> literals = new ArrayList<>();
        if (lit.kind() == Expr.LitKind.STRING)
        {
            literals.add(String.valueOf(lit.value()));
        }
        else if (lit.kind() == Expr.LitKind.LIST && lit.value() instanceof List<?> items)
        {
            for (Object item : items)
            {
                if (item instanceof Expr.Lit m && m.kind() == Expr.LitKind.STRING)
                {
                    literals.add(String.valueOf(m.value()));
                }
            }
        }
        for (String literal : literals)
        {
            String folded = upper ? literal.toUpperCase(java.util.Locale.ROOT)
                    : literal.toLowerCase(java.util.Locale.ROOT);
            if (!literal.equals(folded))
            {
                find(StageAErrorKind.FOLD_PROBE_LITERAL_CASE,
                        "the " + ((Expr.Call) probe).name() + "(…) probe can never match the"
                                + " literal \"" + literal + "\", which is not "
                                + (upper ? "upper" : "lower") + "-case — upper / lower are plain"
                                + " functions (SVY OQ6): write the literal as \"" + folded
                                + "\", or fold both sides (upper(X) in upper($list))" + at(b));
            }
        }
    }


    /**
     * CI-Q7 / CI-Q8 (a): the non-literal side of a fold probe's comparison — legal only as the same
     * fold written explicitly, or (under {@code ==} / {@code !=}) as the probe's own argument.
     */
    private void foldProbeOtherSide(Expr.Binary b, Expr.Call probe, boolean upper, Expr other)
    {
        Boolean otherFold = caseFoldOf(other);
        if (otherFold != null && otherFold == upper)
        {
            return;
        }
        boolean membership = b.op() == Expr.BinOp.IN || b.op() == Expr.BinOp.NOT_IN;
        if (!membership && other.equals(probe.args().get(0)))
        {
            return;
        }
        String fold = probe.name();
        String op = switch (b.op())
        {
        case IN -> "in";
        case NOT_IN -> "not in";
        case NEQ -> "!=";
        default -> "==";
        };
        String hint = fold + "(X) " + op + " " + fold + (membership ? "($list)" : "(Y)");
        String why = otherFold != null
                ? "the opposite fold " + ((Expr.Call) other).name() + "(…), which never matches "
                        + (upper ? "upper" : "lower") + "-case text"
                : net.cumba.corej.core.expr.ExpressionPrinter.print(other) + ", which is not "
                        + (upper ? "upper" : "lower") + "-case by construction";
        find(StageAErrorKind.FOLD_PROBE_LITERAL_CASE, "the " + fold + "(…) probe is compared with "
                + why + " — fold both sides: " + hint + " (CI-Q7)" + at(b));
    }


    /**
     * The case fold a one-argument {@code upper} ({@code true}) or {@code lower} ({@code false})
     * call applies, else {@code null}.
     */
    private static @Nullable Boolean caseFoldOf(Expr e)
    {
        if (!(e instanceof Expr.Call c) || c.args().size() != 1 || !c.kwargs().isEmpty())
        {
            return null;
        }
        return switch (c.name())
        {
        case "upper" -> Boolean.TRUE;
        case "lower" -> Boolean.FALSE;
        default -> null;
        };
    }


    /**
     * Review round 2, LOW-3: a scalar comparison ({@code == != < > <= >=}) against a
     * <b>compiled</b> binding whose static type is a list — a list-literal binding or a list-valued
     * function's — is the load error of the same comparison written against the inline list (which
     * never compiles). {@code X != $l} otherwise ran and flagged every row, {@code X == $l} none. ⚠
     * An <b>operation</b> binding's list is deliberately NOT judged here: the shipped corpus
     * compares against operation lists and the executor answers them (probe F1); changing that
     * would move shipped verdicts, which wave 0 may not do.
     */
    private void listBindingComparison(Expr.Binary b, Expr operand)
    {
        if (!(operand instanceof Expr.Ref ref) || rule.compiledBinding(ref.name()) == null)
        {
            return;
        }
        ExprType type = bindingTypes.get(ref.name());
        if (type != null && type.dereference() instanceof ListOf)
        {
            find(StageAErrorKind.COMPARISON_WITH_LIST_BINDING,
                    "the comparison " + b.op() + " reads the list-valued binding " + ref.name()
                            + " as a scalar — test membership with `in` / `not in`, or compare"
                            + " one element");
        }
    }


    /** Whether {@code op} is one of the four order operators {@code < > <= >=}. */
    private static boolean isOrderOperator(Expr.BinOp op)
    {
        return op == Expr.BinOp.LT || op == Expr.BinOp.GT || op == Expr.BinOp.LE
                || op == Expr.BinOp.GE;
    }


    /**
     * Whether {@code t} is statically known and not a number: string, date, time or duration — the
     * operand types an unmarked order comparison cannot order ({@code SVY OQ5}). Unknown (a column,
     * an untyped binding) is not known, so it stays out.
     */
    private static boolean isStaticallyNonNumeric(ExprType t)
    {
        return t == Primitive.STRING || t == Primitive.DATE || t == Primitive.TIME
                || t == Primitive.DURATION;
    }


    /** §5.2's mixed pair, one direction: a temporal side against a statically-known string. */
    private static boolean mixedTemporalString(ExprType a, ExprType b)
    {
        return (a == Primitive.DATE || a == Primitive.TIME || a == Primitive.DURATION)
                && b == Primitive.STRING;
    }


    private void regexMatch(Expr.Binary b, TypedExpr left, TypedExpr right)
    {
        requireStringish(left, "the left operand of " + b.op(), b);
        // §1.1: regex is literal-only, never computed — the right-hand side must be a /…/ or
        // string literal.
        if (!(right.node() instanceof Expr.Lit lit)
                || (lit.kind() != Expr.LitKind.REGEX && lit.kind() != Expr.LitKind.STRING))
        {
            find(StageAErrorKind.PARAMETER_TYPE,
                    "the right-hand side of " + b.op() + " must be a regex literal" + at(b));
        }
    }


    private void membership(Expr.Binary b, TypedExpr left, TypedExpr right)
    {
        foldProbeLiteralCase(b, b.left(), b.right());
        ExprType lt = left.type().dereference();
        ExprType rt = right.type().dereference();
        if (rt != Unknown.UNKNOWN && !rt.isCollection())
        {
            find(StageAErrorKind.PARAMETER_TYPE,
                    "the right operand of 'in' must be a list or set, not " + rt.describe()
                            + at(b));
            return;
        }
        // A list element is read in VALUE position (§1.2): a list<column-reference> — tuple(A, B),
        // a column-reference list binding — holds cells, so its element type dereferences to
        // unknown exactly as a bare column does (PLAN-stage-a-parameter-type-arming phase 3:
        // `"x" in $t` over `$t: tuple(A, B)` used to disagree string-vs-column-reference).
        if (lt.isCollection())
        {
            // D81d: list-LHS membership is a COLLECTION shape (each left element probes the
            // right set — the corpus has 10 rules of it, e.g. [A, B] in $set), legal but never
            // absorbed by the scalar `==`-disjunction lowering. Element-wise compatibility is
            // the check.
            ExprType leftElement = ExprType.elementOf(lt).dereference();
            if (!ExprType.compatible(leftElement, ExprType.elementOf(rt).dereference()))
            {
                find(StageAErrorKind.PARAMETER_TYPE, "membership element type "
                        + leftElement.describe() + " disagrees with " + rt.describe() + at(b));
            }
            return;
        }
        ExprType element = ExprType.elementOf(rt).dereference();
        // ⭐ Phase 1a of PLAN-membership-as-equality: a temporal probe against string members is
        // the SAME defect `comparison` names, so it gets the same actionable message instead of
        // the generic disagreement. Q2 (owner, 2026-09-21): membership inherits whatever `==`
        // does, and `==` makes this a type error rather than reinterpreting the untyped side ⇒
        // the authoring is `date(--DTC) in [date("2020-01-01")]`.
        // ⚠ The REJECTION itself is not new — `compatible(DATE, STRING)` was already false, so
        // this shape already failed Stage A. What was missing is the instruction on how to fix it.
        if (mixedTemporalString(lt, element) || mixedTemporalString(element, lt))
        {
            find(StageAErrorKind.MIXED_DATE_STRING_COMPARISON,
                    "membership must not mix date/time and string operands (" + lt.describe()
                            + " in " + rt.describe()
                            + ") — convert the members with date(...) / time(...)");
            return;
        }
        if (!ExprType.compatible(lt, element))
        {
            find(StageAErrorKind.PARAMETER_TYPE, "membership element type " + lt.describe()
                    + " disagrees with " + rt.describe() + at(b));
        }
    }


    private void requireNumber(TypedExpr operand, String position, Expr context)
    {
        ExprType t = operand.type().dereference();
        if (t != Unknown.UNKNOWN && t != Primitive.NUMBER)
        {
            find(StageAErrorKind.PARAMETER_TYPE,
                    position + " must be a number, not " + t.describe() + at(context));
        }
    }


    private void requireStringish(TypedExpr operand, String position, Expr context)
    {
        ExprType t = operand.type().dereference();
        if (t != Unknown.UNKNOWN && t != Primitive.STRING)
        {
            find(StageAErrorKind.PARAMETER_TYPE,
                    position + " must be a string, not " + t.describe() + at(context));
        }
    }


    private TypedExpr literal(Expr.Lit lit)
    {
        return switch (lit.kind())
        {
        case STRING -> new TypedExpr(lit, Primitive.STRING, Level.STUDY, List.of());
        case NUMBER -> new TypedExpr(lit, Primitive.NUMBER, Level.STUDY, List.of());
        case BOOL -> new TypedExpr(lit, Primitive.BOOLEAN, Level.STUDY, List.of());
        // the /pattern/replacement/ literal of `~` is literal-only like a regex, judged by the
        // operator (substitution), never an operand of anything else
        case REGEX, SUBSTITUTION -> new TypedExpr(lit, Primitive.REGEX, Level.STUDY, List.of());
        case LIST -> listLiteral(lit);
        // the sided group member {left: X, right: Y} (runbook W1b RO): a key of two column
        // names, judged by the loader for where it stands and by the reader for its sides;
        // typed unknown so a group= list holding it stays a column-reference list
        case SIDED -> new TypedExpr(lit, Unknown.UNKNOWN, Level.STUDY, List.of());
        };
    }


    @SuppressWarnings("unchecked")
    private TypedExpr listLiteral(Expr.Lit lit)
    {
        List<Expr> items = (List<Expr>) lit.value();
        List<TypedExpr> children = new ArrayList<>(items.size());
        Level level = Level.STUDY;
        ExprType element = Unknown.UNKNOWN;
        boolean heterogeneous = false;
        for (Expr item : items)
        {
            TypedExpr child = walk(item);
            level = join(level, child.level());
            // §1.5: a literal must be homogeneous. Element-wise the same value/name duality
            // applies (§1.2): a column reference dereferences to unknown, so [A, B] and
            // ["A", "B"] are both homogeneous and only known-vs-known conflicts ([1, "a"]) fire.
            ExprType t = child.type().dereference();
            if (item instanceof Expr.Ref ref
                    && ref.kind() == net.cumba.corej.core.expr.OperandKind.OPERATION_REF)
            {
                // review r1 M1 / r2 F1: a $ binding is never a list ELEMENT — at a splice slot
                // it is spliced (judged element by element there, checkColumnReferenceList),
                // anywhere else it is the armed finding below — so it takes no part in the
                // literal's homogeneity
                bindingElementLiterals.putIfAbsent(lit, new String[]
                {
                        ref.name(), where
                });
                children.add(child);
                continue;
            }
            if (t != Unknown.UNKNOWN)
            {
                if (element == Unknown.UNKNOWN)
                {
                    element = t;
                }
                else if (!ExprType.compatible(element, t))
                {
                    heterogeneous = true;
                }
            }
            children.add(child);
        }
        if (heterogeneous)
        {
            find(StageAErrorKind.HETEROGENEOUS_LIST,
                    "a list literal must be homogeneous (spec §1.5); found mixed element types");
            element = Unknown.UNKNOWN;
        }
        return new TypedExpr(lit, new ListOf(element), level, children);
    }


    private TypedExpr ref(Expr.Ref r)
    {
        referencedNames.add(r.name());
        return switch (r.kind())
        {
        case COLUMN, WILDCARD_COLUMN, DOTTED_REF -> new TypedExpr(r, Primitive.COLUMN_REFERENCE,
                columnRefLevel(r), List.of());
        // The join-match flag (spec §3.3, D88): statically BOOLEAN — the one column whose type is
        // a stage-A fact, because the engine computes it — at level record.
        case MATCHED_FLAG -> new TypedExpr(r, Primitive.BOOLEAN, Level.RECORD, List.of());
        case OPERATION_REF -> bindingRef(r);
        case BUILTIN -> builtinRef(r);
        };
    }


    /**
     * The level of a bare column / wildcard / dotted reference: the {@link ColumnLevelResolver
     * bind-time refinement} when one is installed and answers, else the stage-A default
     * {@link Level#RECORD}. A resolver failure falls back to the default — refinement is an
     * instrument input in phase 5 and must never change what the checker reports.
     */
    private Level columnRefLevel(Expr.Ref r)
    {
        try
        {
            Level refined = columnLevels.resolve(r);
            return refined != null ? refined : Level.RECORD;
        }
        catch (RuntimeException ex)
        {
            LOGGER.log(System.Logger.Level.TRACE, "column-level resolver failed for {0}: {1}",
                    r.name(), ex.toString());
            return Level.RECORD;
        }
    }


    /**
     * The static type of every binding of {@code rule}, in declaration order — what the walk types
     * each binding expression as ({@code var_label(…)} a string, {@code record_count()} a number,
     * {@code var_exists(…)} a boolean, a codelist read a list; a value function's result is its
     * {@link ElementTable} row). The <b>type source</b> of a finding's default for a binding that
     * evaluated to a missing whose carrier lost the type ({@code BindingValue.reportedDefault},
     * {@code PLAN-output-variable-null-key-provenance} H3 / P3: {@code model/Binding} has no type
     * of its own). Empty when the walk fails — which a rule that <em>reports</em> a binding never
     * reaches at run time: the load gate ({@code RulePackageLoader.validateReportedBindingTypes},
     * P3 review MED-1) runs the same walk through {@link #bindingTypesOrThrow} and refuses such a
     * rule. Callers read it through {@link Rule#staticBindingTypes()}, which memoises it per rule.
     */
    public static Map<String, ExprType> bindingTypes(Rule rule)
    {
        try
        {
            return bindingTypesOrThrow(rule);
        }
        catch (RuntimeException ex)
        {
            // T2 LOW-4: WARNING, not TRACE — the result is a finding's type source for a binding
            // that answers no value. A rule reporting a binding cannot get here (the load gate
            // refused it on the same failure); one reporting none never reads the map.
            // Logged once per rule (Rule.staticBindingTypes memoises).
            LOGGER.log(System.Logger.Level.WARNING, "binding typing failed for {0}: {1}",
                    rule.getId(), ex.toString());
            return Map.of();
        }
    }


    /**
     * {@link #bindingTypes} without the swallow: the walk's failure propagates. The load gate's
     * entry ({@code RulePackageLoader.validateReportedBindingTypes}, P3 review MED-1): a rule that
     * reports a binding needs the binding's static type as the finding's type source, so a walk
     * that cannot derive it fails the <b>load</b>, loudly, instead of emptying the map and
     * deferring to a data-dependent run-time ERROR.
     *
     * @param rule
     *            the rule whose bindings to type
     * @return the static type of every binding, by {@code $}-name, in declaration order
     * @throws RuntimeException
     *             whatever the walk throws
     */
    public static Map<String, ExprType> bindingTypesOrThrow(Rule rule)
    {
        StageAChecker checker = new StageAChecker(rule);
        checker.scanBindings(rule.bindingOrder());
        return Map.copyOf(checker.bindingTypes);
    }

    /**
     * ⭐ The value functions whose result is the type of the <b>column they read</b>
     * ({@code read_value}, {@code max}, {@code row_max}, {@code coalesce}, {@code colref},
     * {@code value()}) — a stage-B fact, so {@link ElementTable} has no row for them and stage A
     * types them {@link Unknown#UNKNOWN} (or a column reference). Their evaluation always carries
     * the read column's declared type, which is a finding's type source for such a binding
     * ({@code BindingValue.reportedDefault}). Pinned against P3's roster ratchet
     * ({@code FindingValuesTypedDefaultTest.everyValueFunctionWhoseResultItsSemanticsPinHasAResultType}):
     * the unpinned VALUE functions minus the two keyed ones, plus {@code colref} / {@code value},
     * which stage A types in their own branches. ⚠ Membership is necessary, not sufficient:
     * {@code coalesce} and {@code max} take any VALUE expression, so {@link #columnTypedBindings}
     * also asks their arguments (confirmation look LOW-1).
     */
    public static final Set<String> COLUMN_TYPED_FUNCTIONS = Set.of("read_value", "max", "row_max",
            "coalesce", "colref", "value");

    /**
     * The bindings of {@code order} whose value carries the type of a column it reads — a finding's
     * type source when stage A cannot type them ({@code PLAN-output-variable-null-key-provenance}
     * P3 review MED-1). A binding qualifies when its root is:
     * <ul>
     * <li>a {@link #COLUMN_TYPED_FUNCTIONS column-typed function} — {@code read_value},
     * {@code row_max}, {@code colref} and {@code value()} by their root alone (each reads a column
     * by contract), {@code coalesce} only when at least one argument is itself a type source and
     * {@code max} only when its target is (a column-typed root, a scalar literal, or a call whose
     * result type {@link ElementTable} pins — confirmation look LOW-1: both accept any VALUE
     * expression, so the root alone proved nothing);</li>
     * <li>a plain column reference ({@code AETERM}, {@code --TERM}, {@code DM.ARM}) or the current
     * cell ({@code variable_value}, the operand form of {@code value()});</li>
     * <li>a case fold ({@code upper} / {@code lower}) over a qualifying argument — a fold hands a
     * missing through unchanged ({@code BuiltinFunctions.caseFold}), so it has exactly its
     * argument's type source, no more and no less;</li>
     * <li>a {@code $}-reference to an earlier qualifying binding (a binding is visible only to
     * later ones, SPEC §3.2, so one pass in declaration order decides every reference).</li>
     * </ul>
     * Anything else — notably an {@code extract_metadata} / {@code cross_dataset_variable_metadata}
     * key the table does not pin, whose value is whatever a reader publishes — has no column to
     * take a type from. A pure function of the bindings; it reads no data.
     *
     * @param order
     *            the rule's bindings in declaration order ({@link Rule#bindingOrder()})
     * @return the qualifying {@code $}-names
     */
    public static Set<String> columnTypedBindings(List<CompiledBinding> order)
    {
        Set<String> columnTyped = new LinkedHashSet<>();
        for (CompiledBinding binding : order)
        {
            if (hasColumnTypedRoot(binding.expression(), columnTyped))
            {
                columnTyped.add(binding.name());
            }
        }
        return Set.copyOf(columnTyped);
    }


    private static boolean hasColumnTypedRoot(Expr root, Set<String> columnTypedEarlier)
    {
        return switch (root)
        {
        case Expr.Call c when "coalesce".equals(c.name()) -> c.args().stream()
                .anyMatch(argument -> isTypeSourceArgument(argument, columnTypedEarlier));
        case Expr.Call c when net.cumba.corej.core.exec.GroupedAggregate.MAX.equals(c.name()) ->
        {
            Expr target = c.args().isEmpty()
                    ? c.kwargs().get(net.cumba.corej.core.exec.GroupedAggregate.NAME_PARAMETER)
                    : c.args().get(0);
            yield target != null && isTypeSourceArgument(target, columnTypedEarlier);
        }
        case Expr.Call c -> COLUMN_TYPED_FUNCTIONS.contains(c.name())
                || (CASE_FOLDS.contains(c.name()) && c.args().size() == 1
                        && hasColumnTypedRoot(c.args().get(0), columnTypedEarlier));
        case Expr.Ref r -> switch (r.kind())
        {
        case COLUMN, WILDCARD_COLUMN, DOTTED_REF -> true;
        case OPERATION_REF -> columnTypedEarlier.contains(r.name());
        case BUILTIN -> "variable_value".equals(r.name());
        default -> false;
        };
        default -> false;
        };
    }


    /**
     * Whether an argument of {@code coalesce} or the target of {@code max} hands the call a type
     * source (confirmation look LOW-1): a column-typed root ({@link #hasColumnTypedRoot}), a scalar
     * literal (its type is the literal's, and a present literal makes {@code coalesce} answer a
     * value), or a call whose result type {@link ElementTable} pins
     * ({@code max(record_count(…), …)} — {@code CDISC-SEND-0305} / {@code -0306}).
     * {@code read_value}, {@code row_max}, {@code colref} and {@code value()} read a column by
     * contract ({@code ReadValue.spec} admits only a bare column reference, {@code row_max} only
     * the columns its pattern matches), so their root alone qualifies; {@code coalesce} answers
     * whichever argument has a value, and {@code max} accepts any VALUE expression as its target
     * ({@code GroupedAggregate.readTarget}, D14 / D119c) — so
     * {@code coalesce(extract_metadata("Compression"), extract_metadata("Created"))} or
     * {@code max(extract_metadata("Compression"))} reads no column to take a type from.
     */
    private static boolean isTypeSourceArgument(Expr argument, Set<String> columnTypedEarlier)
    {
        if (hasColumnTypedRoot(argument, columnTypedEarlier))
        {
            return true;
        }
        if (argument instanceof Expr.Lit lit)
        {
            return lit.kind() == Expr.LitKind.STRING || lit.kind() == Expr.LitKind.NUMBER
                    || lit.kind() == Expr.LitKind.BOOL;
        }
        return argument instanceof Expr.Call call
                && !(ElementTable.resultType(call.name(), staticKey(call)) instanceof Unknown);
    }


    /**
     * Phase 5 entry point: the typed tree of one expression of {@code rule}, with the bind-time
     * {@code columnLevels} refinement applied (D39a — an absent column is a dataset-level
     * constant). (Phase 6's D106d refinement of a {@code $}-binding's level from the run's dataset
     * inventory — a cross-dataset <em>operation</em> over an absent foreign domain degenerating to
     * a scalar — went with the operation surface in runbook W8: it had no subject since W6, and an
     * absent {@code domain=} dataset SKIPs the rule before any level is read.)
     *
     * @param rule
     *            the (specialised) rule the expression belongs to
     * @param expr
     *            the expression to type
     * @param columnLevels
     *            the bind-time column-level refinement (D39a)
     * @return the typed root, or {@code null} when the walk failed
     */
    public static @Nullable TypedExpr deriveTyped(Rule rule, Expr expr,
            ColumnLevelResolver columnLevels)
    {
        try
        {
            StageAChecker checker = new StageAChecker(rule, columnLevels);
            checker.scanBindings(rule.bindingOrder());
            return checker.walk(expr);
        }
        catch (RuntimeException ex)
        {
            LOGGER.log(System.Logger.Level.TRACE, "level derivation failed for {0}: {1}",
                    rule.getId(), ex.toString());
            return null;
        }
    }


    private TypedExpr builtinRef(Expr.Ref r)
    {
        String name = r.name();
        Level level;
        if ("variable_name".equals(name))
        {
            level = Level.VARIABLE_METADATA;
        }
        else if (CELL_BUILTINS.contains(name) || name.startsWith("define_vlm_"))
        {
            level = Level.VARIABLE_VALUE;
        }
        else if (name.startsWith("variable_") || name.startsWith("library_variable_")
                || name.startsWith("define_variable_"))
        {
            level = Level.VARIABLE_METADATA;
        }
        else
        {
            level = Level.DATASET;
        }
        return new TypedExpr(r, builtinOperandType(name), level, List.of());
    }


    /**
     * The static type of a bare builtin operand name — what the Check sees for
     * {@code variable_length}, {@code library_variable_codelist_coded_values},
     * {@code define_variable_has_comment}, … — and therefore the <b>one type source</b> of a
     * finding's typed default for an entry that resolves to no value ({@code OutputEntryKind},
     * {@code PLAN-output-variable-null-key-provenance} §2.1 / H3): {@link #NUMERIC_BUILTINS} are
     * numbers, the operand of a list-valued metadata attribute ({@link ListAttributeOperands}) and
     * a {@code _values} / {@code _codes} suffix are a list of strings, an {@code _extensible} /
     * {@code _has_} / {@code _matches} / {@code _conforms} name is a boolean, {@code variable_name}
     * a column reference, {@code variable_value} unknown (the cell's own type), everything else a
     * string.
     */
    public static ExprType builtinOperandType(String name)
    {
        if ("variable_name".equals(name))
        {
            return Primitive.COLUMN_REFERENCE;
        }
        if ("variable_value".equals(name))
        {
            return Unknown.UNKNOWN;
        }
        if (NUMERIC_BUILTINS.contains(name))
        {
            return Primitive.NUMBER;
        }
        // G-514 CS-D17 (PLAN-corej-engine-cdash-codelist-synonyms E5): an operand of a list-valued
        // attribute types as a list whatever its suffix — library_variable_codelist_term_synonyms
        // / _pref_terms, the define_variable_vlm_origin_types family, define_dataset_subclass. An
        // absent attribute still reports the empty list [] its accessor answers (code review M1);
        // the list default `.` is left for an accessor that answers missing
        if (ListAttributeOperands.NAMES.contains(name))
        {
            return new ListOf(Primitive.STRING);
        }
        if (name.endsWith("_values") || name.endsWith("_codes"))
        {
            return new ListOf(Primitive.STRING);
        }
        if (name.endsWith("_extensible") || name.contains("_has_") || name.endsWith("_matches")
                || name.endsWith("_conforms"))
        {
            return Primitive.BOOLEAN;
        }
        return Primitive.STRING;
    }

    /**
     * The operand names of every list-valued metadata attribute
     * ({@link MetadataAttribute#isList()}) at every level it supports, derived through the reverse
     * operand mapping ({@link MetadataOperandMapping#reverseToOperand}:
     * {@code operandPrefix(scope, level) +
     * operandSuffix(functionName)}), never the provider key — {@code ds_subclass} reports as
     * {@code define_dataset_subclass}, not {@code …_subclasses} (G-514 CS-D17, confirmation look
     * M-2). Built once, in a holder so the derivation runs on first use.
     */
    static final class ListAttributeOperands
    {

        static final Set<String> NAMES = build();

        private ListAttributeOperands()
        {
        }


        private static Set<String> build()
        {
            Set<String> names = new HashSet<>();
            for (MetadataAttribute attribute : MetadataAttribute.values())
            {
                if (!attribute.isList())
                {
                    continue;
                }
                for (MetadataLevel level : attribute.supportedLevels())
                {
                    String operand = MetadataOperandMapping.reverseToOperand(new Expr.Call(
                            attribute.functionName(),
                            List.of(new Expr.Lit(Expr.LitKind.STRING, level.name())), Map.of()));
                    if (operand != null)
                    {
                        names.add(operand);
                    }
                }
            }
            return Set.copyOf(names);
        }
    }

    // ------------------------------------------------------------------
    // Calls — classification mirrors DomainScan.call
    // ------------------------------------------------------------------

    private TypedExpr call(Expr.Call c)
    {
        Expr.Call probe = BindingInliner.inlineNameSlotBinding(c, boundExpressions());
        if (probe != c)
        {
            // D3 / D16 (T2 review of the respelling's S2 round, MEDIUM-2): var_exists($x) over a
            // name-form binding is judged as the inline var_exists(<name>) — the loader rewrites
            // it before this walk (RulePackageLoader.installNativeExpr); a tree handed to stage A
            // directly is held to the same reading here. Every name slot since
            // PLAN-string-literal-prefix-rewrite S8 (colref($c) as colref(<name>)).
            return call(probe);
        }
        String name = c.name();
        // PACK I E2: a set operator whose fixed operand is computed — the compiler's own refusal
        // (one predicate, so the gate and the compile cannot drift), as a load error naming the
        // function as written and the $-binding route. Judged on the un-inlined Check: a $src is
        // still an Expr.Ref here (RulePackageLoader inlines name-slot bindings only).
        String setSourceRefusal = ExprCompiler.setSourceRefusal(c);
        if (setSourceRefusal != null)
        {
            find(StageAErrorKind.COMPUTED_SET_OPERAND, setSourceRefusal + at(c));
        }
        Expr joinedArgument = quantifierPosition(c);
        Expr outerExpected = expectedJoined;
        expectedJoined = joinedArgument;
        List<TypedExpr> children = walkArguments(c);
        expectedJoined = outerExpected;
        if ("value".equals(name) && c.args().isEmpty() && c.kwargs().isEmpty())
        {
            return new TypedExpr(c, Unknown.UNKNOWN, Level.VARIABLE_VALUE, children);
        }
        if ("varname".equals(name) && c.args().isEmpty() && c.kwargs().isEmpty())
        {
            return new TypedExpr(c, Primitive.COLUMN_REFERENCE, Level.VARIABLE_METADATA, children);
        }
        if ("colref".equals(name))
        {
            return colref(c, children);
        }
        TypedExpr temporal = temporalCall(c, children);
        if (temporal != null)
        {
            return temporal;
        }
        if ("num".equals(name) && c.args().size() == 1 && c.kwargs().isEmpty())
        {
            // The one conversion that is already a value function (R10 / D91f: num() stays in
            // the value plan). Element-wise since runbook W2 E5 (R2 premise 1): over a list a
            // list of numbers (num reads any value), over a value of unknown shape unknown — as
            // every lifted call (resultType); a bare-name list is the values() hint (Q14 (c)).
            ExprType argument = children.get(0).type();
            ExprType type = Primitive.NUMBER;
            if (isLiftedValueFunction(name))
            {
                Expr value = c.args().get(0);
                if (value instanceof Expr.Lit lit && NameListBinding.isNameList(lit))
                {
                    find(StageAErrorKind.PARAMETER_TYPE,
                            ExprCompiler.bareNameListHint(lit) + at(c));
                }
                // the undereferenced unknown: a column (a cell, never a list) keeps NUMBER
                type = argument.dereference() instanceof ListOf ? new ListOf(Primitive.NUMBER)
                        : argument == Unknown.UNKNOWN ? Unknown.UNKNOWN : Primitive.NUMBER;
            }
            return new TypedExpr(c, type, children.get(0).level(), children);
        }
        if (BroadcastFold.isExistsCall(c) || BroadcastFold.isBroadcastColumnPredicate(c))
        {
            return new TypedExpr(c, Primitive.BOOLEAN, presenceLevel(c), children);
        }
        if (isComputedPresenceProbe(c) && !isNameType(children.get(0).type()))
        {
            // PLAN-dynamic-column-corpus-respelling §6.2: var_exists over a computed name or a
            // $-binding — the colref precedent (Q7) and D3: a statically non-string argument
            // cannot name a column, so it is refused at load, bound and inline alike, instead of
            // leaving every row unset. (The call then types as any registered BOOLEAN call.)
            find(StageAErrorKind.PARAMETER_TYPE, name + " takes a column name (a string), not "
                    + children.get(0).type().describe() + at(c));
        }
        if (BroadcastFold.isWholeColumnVerdictCall(c))
        {
            judgeSetOperatorFixedSlots(c, children);
            if (BroadcastFold.perRowRequiredOperand(c,
                    net.cumba.corej.core.expr.eval.BindingDomains.forRule(rule)))
            {
                // PLAN-set-operator-computed-operand SO-X1: the per-row-tokens branch of the
                // contains family is judged per row — the operands' level, not a dataset fact;
                // so is a per-record source (PLAN-engine-gap-per-record-list-membership)
                return new TypedExpr(c, Primitive.BOOLEAN, joinChildren(children), children);
            }
            // One dataset fact per column: the operands' record granularity is absorbed, the
            // cursor survives (a per-variable operand keeps the verdict per variable).
            Cursor cursor = joinChildren(children).cursor();
            return new TypedExpr(c, Primitive.BOOLEAN,
                    new Level(Granularity.Simple.DATASET, cursor), children);
        }
        if (BroadcastFold.isLibraryGateCall(c))
        {
            // The availability gates the engine writes into a Precondition (library_available(),
            // dictionary_available(<type>), available(<call>)): a dataset fact — and since the
            // Precondition is a stage-A root (PLAN-stage-a-parameter-type-arming Q2) their
            // arguments meet the descriptor's parameter types like any registered call's.
            FunctionDescriptor gate = FunctionRegistry.descriptor(name);
            if (gate != null)
            {
                checkParameterBinding(c, gate, children);
            }
            return new TypedExpr(c, Primitive.BOOLEAN, Level.DATASET, children);
        }
        MetadataAttribute attr = MetadataAttribute.fromFunction(name);
        if (attr != null)
        {
            return accessor(c, attr, children);
        }
        if (net.cumba.corej.core.expr.eval.MetadataExprScan.readsDefinePerRecord(name))
        {
            // P3 (OPEN-T (c), owner 2026-10-05): a VLM accessor's result type is its ElementTable
            // row — the carrier type ExprCompiler.compileVlmAccessor declares — so a binding over
            // one that answers nothing (no Define-XML VLM) reports its typed default.
            return new TypedExpr(c, ElementTable.resultType(name), Level.VARIABLE_VALUE, children);
        }
        if (VARNAME_ANCHORED_CALLS.contains(name))
        {
            Expr nameArg = NameSlots.nameArgument(c);
            Level level = nameArg == null || isCurrentVariableName(nameArg)
                    ? Level.VARIABLE_METADATA
                    : Level.DATASET;
            if (MAX_VALUE_LENGTH.equals(name))
            {
                // runbook W1b BL1: unit= / encoding= are STRING parameters, so a wrong-typed
                // literal there is stage A's PARAMETER_TYPE finding (the name slot is unknown-
                // typed and binds anything, as before)
                FunctionDescriptor anchored = FunctionRegistry.descriptor(name);
                if (anchored != null)
                {
                    checkParameterBinding(c, anchored, children);
                }
            }
            return new TypedExpr(c, ElementTable.resultType(name), level, children);
        }
        FunctionDescriptor descriptor = FunctionRegistry.descriptor(name);
        if (descriptor != null)
        {
            TypedExpr typed = registered(c, descriptor, children);
            if (net.cumba.corej.core.exec.FindVars.NAME.equals(name))
            {
                // PLAN-dynamic-column-functions §2.4: find_vars reads the dataset's column
                // inventory, so even a literal entry is at least DATASET level (a literal's own
                // level is STUDY); a computed entry keeps its operands' RECORD level.
                return new TypedExpr(c, typed.type(), join(typed.level(), Level.DATASET), children);
            }
            if (net.cumba.corej.core.exec.RecordCount.NAME.equals(name))
            {
                // Runbook W6 (PLAN-record-count-function D-W6-9): the retired inline
                // RECORD_COUNT operation's level, carried over — group(K) when grouped (the
                // excluded group x cursor cell, D67, is found exactly as before), DATASET
                // otherwise (`registered` above already folds the row axis for the name).
                return net.cumba.corej.core.exec.RecordCount.isGrouped(c)
                        ? new TypedExpr(c, typed.type(),
                                groupedLevel(groupKeys(c.kwargs().get("group"))), children)
                        : typed;
            }
            if (net.cumba.corej.core.exec.Distinct.NAME.equals(name))
            {
                // Runbook W7 (PLAN-distinct-function D-W7-12): the retired inline DISTINCT
                // operation's level, carried over — group(K) when grouped (the excluded group x
                // cursor cell, D67, is found exactly as before), DATASET otherwise.
                return new TypedExpr(c, typed.type(),
                        net.cumba.corej.core.exec.Distinct.isGrouped(c)
                                ? groupedLevel(groupKeys(c.kwargs().get("group")))
                                : Level.DATASET,
                        children);
            }
            if (net.cumba.corej.core.exec.Sequence.NAME.equals(name))
            {
                // Runbook W1b RO: sequence on distinct's plan — group(K) when grouped, DATASET
                // otherwise (a sided member keys by its left column)
                return new TypedExpr(c, typed.type(),
                        net.cumba.corej.core.exec.Sequence.isGrouped(c)
                                ? groupedLevel(groupKeys(c.kwargs().get("group")))
                                : Level.DATASET,
                        children);
            }
            if (net.cumba.corej.core.exec.GroupedAggregate.isFunction(name)
                    || (net.cumba.corej.core.exec.ReadValue.NAME.equals(name)
                            && c.kwargs().containsKey("group")))
            {
                // Runbook W5 (PLAN-grouped-aggregate-functions D-W5-7): a grouped aggregate
                // answers one value per primary row, keyed by its group= — the retired inline
                // operation's group(K) granularity, carried over (the excluded group x cursor
                // cell, D67, is found exactly as before). The descriptor binding above keeps the
                // arity / keyword findings.
                return new TypedExpr(c, typed.type(),
                        groupedLevel(groupKeys(c.kwargs().get("group"))), children);
            }
            if (JoinedRowFold.isQuantifier(name) || JoinedRowFold.JOINED.equals(name))
            {
                // PLAN-cg0218-transition-day-precision C4: joined(c) is the list<boolean> of c's
                // answers over the current record's rows, the quantifiers fold it to one boolean
                // per row — both RECORD granularity whatever the condition's own level says (the
                // descriptor binding above held joined's argument to BOOLEAN and the quantifier's
                // to list<boolean>; a VALUE descriptor declares no result type, so joined's is
                // pinned here). PLAN-elementwise-boolean-predicates P8 (runbook W1a EB3): over an
                // element-wise predicate or a $ binding the quantifier's level is its argument's
                // — per row over values(…), a dataset constant over a dataset-level list.
                if (JoinedRowFold.isQuantifier(name) && !quantifiesJoined(c))
                {
                    return new TypedExpr(c, Primitive.BOOLEAN, typed.level(), children);
                }
                ExprType type = JoinedRowFold.JOINED.equals(name) ? new ListOf(Primitive.BOOLEAN)
                        : Primitive.BOOLEAN;
                return new TypedExpr(c, type, join(typed.level(), Level.RECORD), children);
            }
            if (c.kwargs().containsKey("domain"))
            {
                // DomainScan's `domain=` arm, mirrored (combined review of runbook W2–W8, XCUT
                // L3): an ungrouped registry call carrying `domain=` reads ANOTHER dataset —
                // read_value(TSVAL, domain=TS, filter=(…), mode="FIRST") — and answers one value
                // for the run; its column arguments are that dataset's, not reads of the primary.
                // After the grouped arm above, as in DomainScan, so a grouped foreign read keeps
                // its group(K) granularity.
                return new TypedExpr(c, typed.type(), Level.DATASET, children);
            }
            return typed;
        }
        return unregistered(c, children);
    }


    /**
     * The P4 / P5 position rules of {@code PLAN-cg0218-transition-day-precision} for a call, filed
     * as {@link StageAErrorKind#JOINED_QUANTIFIER}: a quantifier ({@code any} / {@code all} /
     * {@code none}) is legal only under a Check level root reached through {@code and} / {@code or}
     * / {@code not}, and takes exactly {@code joined(<condition>)}; {@code joined(…)} is legal only
     * as that argument (node identity against {@link #expectedJoined}) and only in a rule with a
     * keyed or RELREC {@code Match_Datasets} entry to range over. Every other call is untouched.
     *
     * @return the {@code joined(…)} argument the quantifier expects, or {@code null}
     */
    private @Nullable Expr quantifierPosition(Expr.Call c)
    {
        String name = c.name();
        if (JoinedRowFold.isQuantifier(name))
        {
            boolean inOperand = !operandOwners.isEmpty();
            if (!checkLevelRoot || inOperand)
            {
                find(StageAErrorKind.JOINED_QUANTIFIER, name + "(…) is legal only in a Check level"
                        + " expression (under and / or / not), not "
                        + (inOperand ? "as an operand or argument in " + where : "in " + where)
                        + at(c));
            }
            if (c.args().size() == 1 && c.kwargs().isEmpty())
            {
                Expr arg = c.args().get(0);
                if (arg instanceof Expr.Call joined && JoinedRowFold.JOINED.equals(joined.name()))
                {
                    // C8's producer is a list<boolean> too: admitted here, judged by its own
                    // position rule below
                    admittedBoolLists.add(joined);
                    return joined;
                }
                // PLAN-elementwise-boolean-predicates P5 (runbook W1a EB3): the other producers
                // of a list<boolean> — an element-wise predicate (its list typed below), a
                // condition (the singleton P6 rules) and a $ binding holding either, judged on
                // the binding's EXPRESSION so the bound and the inline spelling are one verdict
                // (D3 / D16, BindingSubstitutabilityCensusTest); a list or a scalar is decided at
                // evaluation (P7)
                if (isPredicateAnswerShape(arg, new HashSet<>()))
                {
                    admittedBoolLists.add(arg);
                    return null;
                }
                find(StageAErrorKind.PARAMETER_TYPE,
                        BoolListVector.quantifierArgumentHint(name) + at(c));
                return null;
            }
            find(StageAErrorKind.JOINED_QUANTIFIER,
                    name + "(…) takes exactly one argument — joined(<condition>), an element-wise"
                            + " predicate over a list or a $-binding holding its answer" + at(c));
            return null;
        }
        if (JoinedRowFold.JOINED.equals(name))
        {
            if (c != expectedJoined)
            {
                find(StageAErrorKind.JOINED_QUANTIFIER,
                        "joined(…) is legal only as the argument of any / all / none" + at(c));
            }
            if (!hasExpandableEntry())
            {
                find(StageAErrorKind.JOINED_QUANTIFIER, "joined(…) ranges over the rows a"
                        + " Match_Datasets entry adds; this rule declares none (a keyed entry or a"
                        + " RELREC entry)" + at(c));
            }
        }
        return null;
    }


    /** Whether the quantifier's one argument is {@code joined(…)} (C8's arm). */
    private static boolean quantifiesJoined(Expr.Call c)
    {
        return c.args().size() == 1 && c.args().get(0) instanceof Expr.Call joined
                && JoinedRowFold.JOINED.equals(joined.name());
    }


    /**
     * P5: whether {@code e} can be a predicate's answer — a condition
     * ({@link ExprCompiler#isConditionExpr}: a comparison, {@code and} / {@code or} / {@code not},
     * a BOOLEAN call — the element-wise predicates among them, whose answer over a list is the
     * {@code list<boolean>}), or a {@code $} reference to a compiled binding whose expression is
     * one (followed through bindings of bindings; a reference the rule does not bind is left to the
     * evaluation, P7). A value — {@code values([B1, B2])} (cells, D36: a boolean column may be
     * missing), {@code distinct(X)}, a list literal, a name list — is not, bound or inline alike.
     */
    private boolean isPredicateAnswerShape(Expr e, Set<String> seen)
    {
        if (e instanceof Expr.Ref ref
                && ref.kind() == net.cumba.corej.core.expr.OperandKind.OPERATION_REF)
        {
            CompiledBinding binding = rule.compiledBinding(ref.name());
            return binding == null
                    || (seen.add(ref.name()) && isPredicateAnswerShape(binding.expression(), seen));
        }
        return ExprCompiler.isConditionExpr(e);
    }


    /** Whether the rule declares an entry whose rows {@code joined(…)} can range over (P5). */
    private boolean hasExpandableEntry()
    {
        List<MatchDataset> matches = rule.getMatchDatasets();
        if (matches == null)
        {
            return false;
        }
        for (MatchDataset md : matches)
        {
            if (md != null && net.cumba.corej.core.exec.MergedEvaluation.servedAsKeyedPart(md))
            {
                return true;
            }
        }
        return net.cumba.corej.core.exec.RelrecEntries.hasForwardEntry(matches);
    }


    /**
     * Whether a call of {@code name} reaches the descriptor-driven parameter check —
     * {@link #registered}, or the library-gate arm, which binds its descriptor since the
     * Precondition became a root — i.e. whether stage A judges its arguments against the
     * descriptor's parameter types. Decided on a one-column-argument call, the shape every
     * short-circuit of {@link #call} is keyed on ({@code value()} / {@code varname()} short-circuit
     * only nullary, and neither declares a parameter). ⭐ The loader's seam pass keeps the R1
     * literal seam exactly for the column-reference-bearing registry-evaluated descriptors this
     * answers {@code false} for ({@code ExprCompiler.STAGE_A_SHORT_CIRCUITED_COLUMN_CALLS});
     * {@code StageAResidueDriftTest} re-derives that set from the providers and this predicate, so
     * the two cannot drift apart ({@code PLAN-stage-a-parameter-type-arming} §3.3, phase 4).
     *
     * @param name
     *            a registered function name
     * @return whether stage A binds the call's arguments to the descriptor's parameters
     */
    public static boolean judgesParameters(String name)
    {
        Expr.Call probe = new Expr.Call(name,
                List.of(new Expr.Ref("X", net.cumba.corej.core.expr.OperandKind.COLUMN)), Map.of());
        if ("colref".equals(name) || "num".equals(name) || TEMPORAL_CALLS.contains(name))
        {
            return false;
        }
        if (BroadcastFold.isExistsCall(probe) || BroadcastFold.isBroadcastColumnPredicate(probe)
                || BroadcastFold.isWholeColumnVerdictCall(probe))
        {
            return false;
        }
        // the library-gate arm binds its descriptor since the Precondition became a root
        return BroadcastFold.isLibraryGateCall(probe) || MAX_VALUE_LENGTH.equals(name)
                || (MetadataAttribute.fromFunction(name) == null
                        && !net.cumba.corej.core.expr.eval.MetadataExprScan
                                .readsDefinePerRecord(name)
                        && !VARNAME_ANCHORED_CALLS.contains(name));
    }


    /**
     * {@code colref(x)} — §1.2's dynamic dereference ({@code PLAN-dynamic-column-functions} §2.3):
     * a string names one column ({@code column-reference} at record level, as before); a list of
     * strings names one column per element ({@code list<unknown>} — its elements are the named
     * columns' cells, never names, so never {@code list<string>}). ⚠ Both result types live ONLY
     * here: a name-keyed {@code ElementTable} row cannot tell the scalar form from the list form. A
     * statically known argument of any other type is {@link StageAErrorKind#PARAMETER_TYPE} (owner
     * Q7; armed since {@code PLAN-stage-a-parameter-type-arming}, so the rule fails to load); at
     * run time a present non-string value names no column and is a computed missing.
     */
    private TypedExpr colref(Expr.Call c, List<TypedExpr> children)
    {
        if (c.args().size() != 1 || !c.kwargs().isEmpty())
        {
            find(StageAErrorKind.ARITY, "colref takes exactly one argument");
            return new TypedExpr(c, Primitive.COLUMN_REFERENCE, Level.RECORD, children);
        }
        ExprType arg = children.get(0).type();
        if (arg instanceof ListOf list)
        {
            if (!isNameType(list.element()))
            {
                find(StageAErrorKind.PARAMETER_TYPE, "colref takes a column name (a string) or a"
                        + " list of column names, not " + arg.describe() + at(c));
            }
            return new TypedExpr(c, new ListOf(Unknown.UNKNOWN), Level.RECORD, children);
        }
        if (!isNameType(arg))
        {
            find(StageAErrorKind.PARAMETER_TYPE, "colref takes a column name (a string) or a list"
                    + " of column names, not " + arg.describe() + at(c));
        }
        return new TypedExpr(c, Primitive.COLUMN_REFERENCE, Level.RECORD, children);
    }


    /**
     * The rule's bindings, name → expression, in authored order.
     */
    private Map<String, Expr> boundExpressions()
    {
        if (bound == null)
        {
            Map<String, Expr> byName = new LinkedHashMap<>();
            rule.bindingOrder().forEach(b -> byName.put(b.name(), b.expression()));
            bound = byName;
        }
        return bound;
    }


    /**
     * Whether {@code c} is a {@code var_exists} over a COMPUTED name — an expression or a
     * {@code $}-binding holding one, never a literal, a bare / dotted / template reference or the
     * {@code varname()} cursor ({@link BroadcastFold#isExistsCall} answers those, and a binding
     * holding one of them was rewritten to it by {@link #call}).
     */
    private static boolean isComputedPresenceProbe(Expr.Call c)
    {
        return "var_exists".equals(c.name()) && c.args().size() == 1 && c.kwargs().isEmpty()
                && !BroadcastFold.isExistsCall(c) && !isCurrentVariableName(c.args().get(0))
                && !(c.args().get(0) instanceof Expr.Lit);
    }


    /**
     * Whether a statically known type can carry a column name: a string, or a column reference /
     * unknown whose value (read per row) is one.
     */
    private static boolean isNameType(ExprType t)
    {
        return t == Primitive.STRING || t == Primitive.COLUMN_REFERENCE || t == Unknown.UNKNOWN;
    }


    /**
     * The temporal value surface of SPEC §5 (phase 3b), typed for real: the conversions
     * {@code date(x)}/{@code time(x)} (§1.2 — {@code time} is Review 0's E1), the part accessors
     * {@code date_part}/{@code time_part} (D20 — ordinary functions taking a date; ⚠ still erased
     * mode tags in the compiler until the 3c rewrite, D98b(ii)), and the bounds
     * {@code earliest_possible}/{@code latest_possible} (D22 — overloaded on both temporal bases,
     * the result base following the argument). Returns {@code null} for any other name.
     *
     * <p>
     * Parameter findings here are {@link StageAErrorKind#PARAMETER_TYPE} (armed since
     * {@code PLAN-stage-a-parameter-type-arming}): a statically NUMBER argument to {@code date()}
     * is D55's {@code date(NUM)} shape — refused at load, advising the ISO 8601 text column (the
     * ruled {@code date_from_sas_days} / {@code date_from_sas_datetime} rewrite does not exist,
     * SPEC §5.4); a numeric COLUMN is stage B's observe-only gate (a column types as unknown here).
     * </p>
     */
    private @Nullable TypedExpr temporalCall(Expr.Call c, List<TypedExpr> children)
    {
        String name = c.name();
        if (!TEMPORAL_CALLS.contains(name))
        {
            return null;
        }
        boolean conversion = "date".equals(name) || "time".equals(name) || "duration".equals(name);
        boolean part = "date_part".equals(name) || "time_part".equals(name);
        // C-1b (PLAN-corej-engine-cdash-dates-scenarios): date / time take the collected-date
        // keyword format= — and no other keyword; every other temporal call takes none
        boolean collected = ("date".equals(name) || "time".equals(name)) && c.args().size() == 1
                && c.kwargs().size() == 1 && c.kwargs().containsKey(
                        net.cumba.corej.core.expr.eval.CollectedDates.FORMAT_PARAMETER);
        if (c.args().size() != 1 || (!c.kwargs().isEmpty() && !collected))
        {
            find(StageAErrorKind.ARITY,
                    name + " takes exactly one argument"
                            + ("date".equals(name) || "time".equals(name)
                                    ? " and at most the keyword format="
                                    : ""));
            return new TypedExpr(c, Unknown.UNKNOWN, joinChildren(children), children);
        }
        if (collected)
        {
            Expr format = c.kwargs()
                    .get(net.cumba.corej.core.expr.eval.CollectedDates.FORMAT_PARAMETER);
            if (!(format instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING
                    && net.cumba.corej.core.expr.eval.CollectedDates.Format.of(name,
                            String.valueOf(lit.value())) != null))
            {
                find(StageAErrorKind.PARAMETER_TYPE, name + "(…, format=…) takes a string literal"
                        + " of "
                        + new java.util.TreeSet<>(
                                net.cumba.corej.core.expr.eval.CollectedDates.vocabulary(name))
                        + at(c));
            }
        }
        TypedExpr arg = children.get(0);
        ExprType at = arg.type().dereference();
        // runbook W2 E5 (PLAN-elementwise-list-functions §7.6, R2 premise 1): date / time /
        // earliest_possible / latest_possible are element-wise — a list at x is judged by its
        // ELEMENT exactly as a value is judged below and answers a list of the scalar result; a
        // value of unknown shape (a $ binding: a list or a scalar, decided at evaluation) is
        // unknown, as every lifted call over one is (resultType). ⚠ The UNDEREFERENCED type: a
        // column reference dereferences to unknown too, but a cell is never a list, so a column
        // keeps the scalar result
        boolean lifted = isLiftedValueFunction(name);
        if (lifted && arg.type() == Unknown.UNKNOWN)
        {
            return new TypedExpr(c, Unknown.UNKNOWN, arg.level(), children);
        }
        boolean overList = lifted && at instanceof ListOf;
        if (overList && collected)
        {
            // DS-D17: the collected reader converts one value, never a list element by element
            find(StageAErrorKind.PARAMETER_TYPE,
                    net.cumba.corej.core.expr.eval.CollectedDates.listRefusal(name) + at(c));
            overList = false;
            at = Unknown.UNKNOWN;
        }
        if (overList)
        {
            Expr value = c.args().get(0);
            if (value instanceof Expr.Lit lit && NameListBinding.isNameList(lit))
            {
                // Q14 (c): a bare-name list is a list of column NAMES — the ruled values() hint
                find(StageAErrorKind.PARAMETER_TYPE, ExprCompiler.bareNameListHint(lit) + at(c));
                at = Unknown.UNKNOWN;
            }
            else if (isNameListRef(value))
            {
                // decision 9: a $keys binding of names keeps its one finding, filed after the walk
                at = Unknown.UNKNOWN;
            }
            else
            {
                at = ((ListOf) at).element().dereference();
            }
        }
        ExprType result;
        if (conversion)
        {
            if (at == Primitive.NUMBER && collected)
            {
                find(StageAErrorKind.PARAMETER_TYPE, name + "(…, format=…) reads a collected"
                        + " text value, never a number" + at(c));
            }
            else if (at == Primitive.NUMBER && !"duration".equals(name))
            {
                // D55's static shape. ⚠ The advice names what the language OFFERS: a SAS numeric
                // date has no conversion function yet (SPEC §5.4 — date_from_sas_days /
                // date_from_sas_datetime are ruled, unbuilt), so the only readable date is the
                // ISO 8601 text (--DTC); a numeric *DT / *DTM column is compared as a number.
                find(StageAErrorKind.PARAMETER_TYPE, name + "() takes an ISO 8601 text, never a"
                        + " number (D55): a SAS numeric date has no conversion in the rule"
                        + " language yet, so read the ISO text column (--DTC) through " + name
                        + "(), or compare a numeric *DT / *DTM column as a number" + at(c));
            }
            else if (at != Unknown.UNKNOWN && at != Primitive.STRING && at != resultOf(name))
            {
                // The conversion is idempotent on its own base; any other known type is not a
                // temporal text.
                find(StageAErrorKind.PARAMETER_TYPE,
                        name + "() converts a string, not " + at.describe() + at(c));
            }
            result = resultOf(name);
        }
        else if (part)
        {
            if (at != Unknown.UNKNOWN && at != Primitive.DATE)
            {
                find(StageAErrorKind.PARAMETER_TYPE, name + " takes a date (D20), not "
                        + at.describe() + " — convert with date(...) first (SPEC §1.2)" + at(c));
            }
            result = "date_part".equals(name) ? Primitive.DATE : Primitive.TIME;
        }
        else
        {
            if (at != Unknown.UNKNOWN && at != Primitive.DATE && at != Primitive.TIME
                    && at != Primitive.DURATION)
            {
                find(StageAErrorKind.PARAMETER_TYPE,
                        name + " takes a date, time or duration" + " (D22), not " + at.describe()
                                + " — convert with date(...) / time(...) / duration(...) first"
                                + at(c));
            }
            // D22's overload: the result base follows the argument; date is the default base.
            // The duration base (runbook W1b DO, Q6) is reached only through the written
            // duration(…) marker — the compiler routes the bound by that marker.
            result = at == Primitive.TIME ? Primitive.TIME
                    : at == Primitive.DURATION ? Primitive.DURATION : Primitive.DATE;
        }
        return new TypedExpr(c, overList ? new ListOf(result) : result, arg.level(), children);
    }


    /**
     * The <b>type source</b> of a binding whose root is an element-wise VALUE call
     * ({@link FunctionDescriptor#elementwise()}; runbook W2 E5,
     * {@code PLAN-elementwise-list-functions} §7.6's reported-binding hazard): the scalar
     * function's declared result — its {@link ElementTable} row, or the base of a temporal
     * conversion / hull bound (date, time) — or {@code null} when the root is no such call or
     * declares nothing. Stage A types a lifted call over a {@code $} value {@code unknown} (a list
     * or a scalar, decided at evaluation), yet what it answers when it answers nothing is the
     * scalar function's missing either way (a list value is never "no value"), so a REPORTED
     * binding of one keeps a type source: the load gate
     * ({@code RulePackageLoader.validateReportedBindingTypes}) accepts it and the finding's default
     * ({@code BindingValue.reportedDefault}) reads it — {@code ""} for a string / date / time,
     * {@code MIS} for a number. ⚠ Not the {@link #CASE_FOLDS}: a fold hands its argument's missing
     * through unchanged, so it has exactly its argument's type source
     * ({@link #columnTypedBindings}), never its own row ({@code PLAN-elementwise-list-functions}
     * §3.4).
     *
     * <p>
     * ⭐ <b>Through an alias chain</b> (runbook W2 fold, R5 B-LOW-1): a binding that merely renames
     * another ({@code $b: $a}, {@code $a: trim($u)}) has its root's type source — before E5 Stage A
     * typed such a chain by its root ({@code trim} answered {@code string}), so a reported
     * {@code $b} loaded; reading the binding's own root alone refused it. The chain is followed
     * through {@code bindings} for at most as many hops as there are bindings (a cycle is a load
     * error elsewhere and ends here as "no type source").
     * </p>
     *
     * @param root
     *            a binding's expression
     * @param bindings
     *            the rule's binding expressions by name ({@code $a} → its expression), to follow a
     *            chain of renaming bindings; answers {@code null} for an unknown name
     * @param bindingCount
     *            the number of bindings — the chain's bound
     * @return the declared scalar result type, or {@code null}
     */
    public static @Nullable ExprType liftedTypeSource(Expr root,
            java.util.function.Function<String, @Nullable Expr> bindings, int bindingCount)
    {
        Expr current = root;
        for (int hops = 0; current instanceof Expr.Ref alias
                && alias.kind() == net.cumba.corej.core.expr.OperandKind.OPERATION_REF; hops++)
        {
            Expr next = hops < bindingCount ? bindings.apply(alias.name()) : null;
            if (next == null)
            {
                return null;
            }
            current = next;
        }
        return liftedTypeSource(current);
    }


    /** {@link #liftedTypeSource(Expr, java.util.function.Function, int)} of a call root. */
    private static @Nullable ExprType liftedTypeSource(Expr root)
    {
        if (!(root instanceof Expr.Call c) || c.args().isEmpty() || CASE_FOLDS.contains(c.name())
                || !isLiftedValueFunction(c.name()))
        {
            return null;
        }
        ExprType row = switch (c.name())
        {
        case "date", "earliest_possible", "latest_possible" -> Primitive.DATE;
        case "time" -> Primitive.TIME;
        default -> ElementTable.resultType(c.name());
        };
        return row instanceof Primitive ? row : null;
    }


    /**
     * Whether {@code name} is a registered element-wise VALUE function
     * ({@link FunctionDescriptor#elementwise()}) — the flag, never a name set, decides the lifted
     * typing of the arms that type a call by name ({@link #temporalCall}, the {@code num} arm).
     */
    private static boolean isLiftedValueFunction(String name)
    {
        FunctionDescriptor d = FunctionRegistry.descriptor(name);
        return d != null && d.elementwise() && d.kind() == FunctionKind.VALUE;
    }


    /**
     * The result type of a temporal conversion by name: {@code date} → date, {@code time} → time.
     */
    private static ExprType resultOf(String conversionName)
    {
        return "time".equals(conversionName) ? Primitive.TIME
                : "duration".equals(conversionName) ? Primitive.DURATION : Primitive.DATE;
    }


    /** Walks positional then keyword arguments, in order. */
    private List<TypedExpr> walkArguments(Expr.Call c)
    {
        List<TypedExpr> children = new ArrayList<>(c.args().size() + c.kwargs().size());
        operandOwners.push(c);
        for (Expr arg : c.args())
        {
            children.add(walk(arg));
        }
        for (Expr kwarg : c.kwargs().values())
        {
            children.add(walk(kwarg));
        }
        operandOwners.pop();
        return children;
    }


    /**
     * The level of a presence fact ({@code var_exists} family, the column-status predicates
     * {@code var_is_empty} / {@code var_is_single_value} / {@code var_is_all_missing}): a dataset
     * fact, unless it names the cursor variable (then per-variable) or carries a {@code ${...}}
     * per-row driver template (then per-row) — {@code DomainScan.existsCall}'s three answers.
     */
    private Level presenceLevel(Expr.Call c)
    {
        Expr arg = c.args().get(0);
        if (isCurrentVariableName(arg))
        {
            return Level.VARIABLE_METADATA;
        }
        // isExistsCall / isBroadcastColumnPredicate admit only a Ref, a STRING literal or the
        // current-variable name (answered above), CJ-2 C63
        String argName = arg instanceof Expr.Ref r ? r.name() : (String) ((Expr.Lit) arg).value();
        return argName.contains("${") ? Level.RECORD : Level.DATASET;
    }


    /**
     * A metadata accessor call — {@code ()}, {@code (level)}, {@code (name)} or
     * {@code (name, level)} ({@code PLAN-metadata-accessor-default-level} D1 / D3, runbook W1a
     * MA-r1). The load-time fill ({@code MetadataOperandMapping}) normally hands stage A the
     * two-argument / level form; a tree that skipped it is judged the same way: no level means
     * {@code DATA} where the attribute has it, else the finding naming its levels (P2). The name
     * position is {@link NameSlots#accessorNamePosition}'s, the one judgement every reader shares.
     */
    private TypedExpr accessor(Expr.Call c, MetadataAttribute attr, List<TypedExpr> children)
    {
        List<Expr> args = c.args();
        Expr nameArg = null;
        if (args.size() > 2)
        {
            find(StageAErrorKind.ARITY, attr.functionName() + " takes (), (level), (name) or"
                    + " (name, level), not " + args.size() + " argument(s)");
        }
        else
        {
            int namePosition = NameSlots.accessorNamePosition(attr, c);
            nameArg = namePosition < 0 ? null : args.get(namePosition);
            boolean levelGiven = args.size() == 2 || (args.size() == 1 && namePosition < 0);
            if (levelGiven)
            {
                metadataLevel(attr, args.get(args.size() - 1),
                        args.size() == 1 && attr.scope() == MetadataAttribute.Scope.DATASET);
            }
            else if (!attr.supports(MetadataLevel.DATA))
            {
                find(StageAErrorKind.METADATA_LEVEL_ILLEGAL, attr.noDataLevelMessage(
                        nameArg == null ? null : NameSlots.spelledName(nameArg)));
            }
            if (nameArg != null)
            {
                accessorName(attr, c, nameArg, children.get(namePosition));
            }
        }
        stemKeyword(c, attr);
        Level level;
        if (attr.scope() == MetadataAttribute.Scope.DATASET
                || (nameArg != null && !isCurrentVariableName(nameArg)))
        {
            level = Level.DATASET;
        }
        else
        {
            level = Level.VARIABLE_METADATA;
        }
        level = computedAccessorOperands(attr, c, nameArg, children, level);
        return new TypedExpr(c, accessorType(attr), level, children);
    }


    /**
     * §1.1: the {@code (attribute, metadata-level)} legality table — 81 cells, 51 legal (27
     * {@code MetadataAttribute} constants × 3 since {@code label_template}, LIBRARY only).
     */
    private void metadataLevel(MetadataAttribute attr, Expr levelArg, boolean oneArgumentDataset)
    {
        // P4 (D3): a ds_* accessor's one argument that is not a level reads as a dataset name,
        // and a dataset name always needs its level — the finding says how to write it
        String datasetName = !oneArgumentDataset ? null
                : levelArg instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING
                        && MetadataLevel.tryParse((String) lit.value()) == null
                                ? (String) lit.value()
                                : levelArg instanceof Expr.Ref ref && ref
                                        .kind() == net.cumba.corej.core.expr.OperandKind.COLUMN
                                                ? ref.name()
                                                : null;
        String hint = datasetName == null ? ""
                : " — a dataset name needs a level: " + attr.functionName() + "(\"" + datasetName
                        + "\", \"DATA\")";
        if (!(levelArg instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.STRING)
        {
            find(StageAErrorKind.METADATA_LEVEL_ILLEGAL, attr.functionName()
                    + " requires a literal metadata level (DATA, DEFINE, or LIBRARY)" + hint);
            return;
        }
        MetadataLevel level = MetadataLevel.tryParse((String) lit.value());
        if (level == null)
        {
            find(StageAErrorKind.METADATA_LEVEL_ILLEGAL,
                    attr.functionName() + ": unknown metadata level '" + lit.value()
                            + "' (expected DATA, DEFINE, or LIBRARY)" + hint);
        }
        else if (!attr.supports(level))
        {
            find(StageAErrorKind.METADATA_LEVEL_ILLEGAL, "(" + attr.functionName() + ", " + level
                    + ") is not a legal (attribute, metadata-level) pair");
        }
    }


    /**
     * The stem-selecting {@code label_template} form
     * ({@code PLAN-library-template-label-resolution} R2-3):
     * {@code label_template([x,] "LIBRARY", stem="*DT")} reads the named stem's published template.
     * The {@code stem=} value is a parameter with a type — a string literal spelling a published
     * {@code *}-stem ({@link ExprCompiler#isStemName}) — so any other value, and the keyword on any
     * other accessor, is the armed {@link StageAErrorKind#PARAMETER_TYPE} finding; the compiler
     * refuses the same shapes at load. Other keywords ({@code dataset=}) are the compiler's to
     * judge, as before.
     */
    private void stemKeyword(Expr.Call c, MetadataAttribute attr)
    {
        Expr stem = c.kwargs().get(ExprCompiler.STEM_KEYWORD);
        if (stem == null)
        {
            return;
        }
        if (attr != MetadataAttribute.LABEL_TEMPLATE)
        {
            find(StageAErrorKind.PARAMETER_TYPE, attr.functionName() + " takes no "
                    + ExprCompiler.STEM_KEYWORD + "= argument: only label_template selects a stem");
        }
        else if (!(stem instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.STRING
                || !ExprCompiler.isStemName((String) lit.value()))
        {
            find(StageAErrorKind.PARAMETER_TYPE,
                    attr.functionName() + " " + ExprCompiler.STEM_KEYWORD
                            + "= takes a published *-stem as a string literal (\"*DT\"), not "
                            + (stem instanceof Expr.Lit lit ? ExprCompiler.literalSpelling(lit)
                                    : "a computed value"));
        }
    }


    /**
     * §1.2: a name position takes a string — a string literal (the {@code ${...}} template form
     * included), the current-variable cursor, or (runbook W1b VA, V2 / O15) any other expression,
     * whose per-row value is the name and must therefore be a string; a column-shaped reference
     * stays refused. The typed mirror of {@code ExprCompiler.metadataPlan}.
     */
    private void accessorName(MetadataAttribute attr, Expr.Call c, Expr nameArg, TypedExpr walked)
    {
        boolean literal = nameArg instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING;
        if (literal || isCurrentVariableName(nameArg))
        {
            return;
        }
        // A name is a string (owner O15, 2026-10-08: ruling R1 wins over the bare-column form P3):
        // a column-shaped reference stays refused in both arities; the finding names the string
        // spelling the author meant (NameSlots.columnNameHint)
        if (NameSlots.isColumnShapedRef(nameArg))
        {
            find(StageAErrorKind.NON_STATIC_NAME,
                    attr.functionName() + " name must be a string literal"
                            + (attr.scope() == MetadataAttribute.Scope.VARIABLE
                                    ? " or the variable_name operand"
                                    : "")
                            + NameSlots.columnNameHint(attr, c));
            return;
        }
        requireStringOperand(attr, c, walked, "name");
    }


    /**
     * Runbook W1b VA (V2): a computed name and a computed {@code dataset=} are per-row reads — the
     * accessor's level joins theirs — and must answer strings; a column-shaped {@code dataset=} is
     * refused like a column-shaped name, with the {@code str(...)} hint.
     */
    private Level computedAccessorOperands(MetadataAttribute attr, Expr.Call c,
            @Nullable Expr nameArg, List<TypedExpr> children, Level level)
    {
        Level joined = level;
        if (nameArg != null && !(nameArg instanceof Expr.Lit) && !isCurrentVariableName(nameArg)
                && !NameSlots.isColumnShapedRef(nameArg))
        {
            joined = join(joined, children.get(NameSlots.accessorNamePosition(attr, c)).level());
        }
        int index = c.args().size();
        for (Map.Entry<String, Expr> kw : c.kwargs().entrySet())
        {
            TypedExpr walked = index < children.size() ? children.get(index) : null;
            index++;
            Expr value = kw.getValue();
            if (!"dataset".equals(kw.getKey()) || attr.scope() != MetadataAttribute.Scope.VARIABLE
                    || (value instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING))
            {
                continue;
            }
            if (NameSlots.isColumnShapedRef(value))
            {
                String column = ((Expr.Ref) value).name();
                find(StageAErrorKind.NON_STATIC_NAME, attr.functionName()
                        + " dataset= takes a string literal or a computed value, not the column "
                        + column + " — a dataset name is a string: write dataset=\"" + column
                        + "\" for the dataset of that name, or dataset=str(" + column
                        + ") for the dataset each row's value names" + at(c));
                continue;
            }
            if (walked != null)
            {
                requireStringOperand(attr, c, walked, "dataset=");
                joined = join(joined, walked.level());
            }
        }
        return joined;
    }


    /** A computed accessor operand must answer a string (V2): its known type is held to it. */
    private void requireStringOperand(MetadataAttribute attr, Expr.Call c, TypedExpr walked,
            String slot)
    {
        ExprType type = walked.type().dereference();
        if (type != Unknown.UNKNOWN && type != Primitive.STRING)
        {
            find(StageAErrorKind.PARAMETER_TYPE,
                    attr.functionName() + " " + slot + " must be a string (a literal, or an"
                            + " expression answering one), not " + type.describe() + at(c));
        }
    }


    /**
     * The result type of a metadata accessor: {@code list<string>} for a list attribute,
     * {@code number} / {@code boolean} by its normalisation, else {@code string}. Public for the
     * language surface ({@code RuleLanguage}, {@code PLAN-engine-language-runbook} §6.0 G).
     */
    public static ExprType accessorType(MetadataAttribute attr)
    {
        if (attr.isList())
        {
            return new ListOf(Primitive.STRING);
        }
        if (attr.normalization() == Normalization.NUMERIC)
        {
            return Primitive.NUMBER;
        }
        if (attr.normalization() == Normalization.BOOLEAN)
        {
            return Primitive.BOOLEAN;
        }
        return Primitive.STRING;
    }


    /**
     * {@code PLAN-set-operator-computed-operand} SO-C5 (confirmation look F1): a set operator's
     * fixed slot ({@code ListOperandLevel.SET_OPERATOR_FIXED_SLOTS} — the contains source and
     * required operand, the ordered-subset name and value) takes a list: a column reference, a list
     * or an unknown passes; a scalar-typed operand ({@code upper("x")}, a boolean accessor, a
     * {@code $} holding one — typed by {@link #bindingRef}) is the finding, one sentence for both
     * spellings. The slots are {@code unknown} in the descriptor, so the generic parameter typing
     * says nothing about them, and the whole-column arm of {@link #call} returns before
     * {@link #registered} — hence this judgement sits in that arm. A literal is the compiler's own
     * shape refusal ({@code ExprCompiler.setSourceRefusal}: a quoted name, a number; a column at
     * the ordered name / value or at the contains required operand, a quoted value there — F14),
     * never doubled here.
     */
    private void judgeSetOperatorFixedSlots(Expr.Call c, List<TypedExpr> children)
    {
        if (!net.cumba.corej.core.expr.eval.ListOperandLevel.SET_OPERATOR_FIXED_SLOTS
                .containsKey(c.name()))
        {
            return;
        }
        FunctionDescriptor descriptor = FunctionRegistry.descriptor(c.name());
        if (descriptor == null)
        {
            return;
        }
        List<@Nullable Expr> bound;
        try
        {
            bound = ArgumentBinder.bind(descriptor, c);
        }
        catch (ExpressionException _)
        {
            return; // the compiler's own refusal (setSourceRefusal) speaks
        }
        IdentityHashMap<Expr, TypedExpr> walkedByIdentity = new IdentityHashMap<>();
        int i = 0;
        for (Expr arg : c.args())
        {
            walkedByIdentity.put(arg, children.get(i++));
        }
        for (Expr kwarg : c.kwargs().values())
        {
            walkedByIdentity.put(kwarg, children.get(i++));
        }
        List<Parameter> params = descriptor.parameters();
        for (int slot = 0; slot < bound.size() && slot < params.size(); slot++)
        {
            Expr arg = bound.get(slot);
            Parameter param = params.get(slot);
            if (arg == null || arg instanceof Expr.Lit
                    || !net.cumba.corej.core.expr.eval.ListOperandLevel
                            .isSetOperatorFixedSlot(c.name(), param.name()))
            {
                continue;
            }
            TypedExpr walked = walkedByIdentity.get(arg);
            ExprType fixed = walked == null ? Unknown.UNKNOWN : walked.type();
            if (fixed instanceof Primitive && fixed != Primitive.COLUMN_REFERENCE)
            {
                find(StageAErrorKind.PARAMETER_TYPE,
                        c.name() + "'s " + param.name() + " operand must be a list, not "
                                + fixed.describe() + boundQuotedValueHint(arg) + at(c));
            }
        }
    }


    /**
     * Unit BW, review r3 L2: a {@code $}-binding holding one quoted value ({@code $q: "Q"}) at a
     * slot that takes a list names the list spelling, as the inline {@code "Q"}'s refusal does
     * ({@code ExprCompiler.quotedValueListHint}: write the list {@code ["Q"]}) — or {@code ""}.
     */
    private String boundQuotedValueHint(Expr arg)
    {
        List<CompiledBinding> compiled = rule.getCompiledBindings();
        if (!(arg instanceof Expr.Ref ref)
                || ref.kind() != net.cumba.corej.core.expr.OperandKind.OPERATION_REF
                || compiled == null)
        {
            return "";
        }
        for (CompiledBinding binding : compiled)
        {
            if (binding.name().equals(ref.name()) && binding.expression() instanceof Expr.Lit lit
                    && lit.kind() == Expr.LitKind.STRING)
            {
                return " — the binding " + ref.name() + " holds a quoted value, which is no list:"
                        + " write the binding as ["
                        + net.cumba.corej.core.expr.ExpressionPrinter.print(lit) + "]";
            }
        }
        return "";
    }


    private TypedExpr registered(Expr.Call c, FunctionDescriptor descriptor,
            List<TypedExpr> children)
    {
        if (DATE_PREDICATES.contains(c.name()) || TIME_PREDICATES.contains(c.name()))
        {
            // SPEC §5.3 / D27a: both operands carry the base the NAME carries (a point widens to
            // a degenerate interval, so no instant variant exists); a statically-known operand
            // of any other type needs an explicit conversion (§1.2 — no implicit widening).
            ExprType base = DATE_PREDICATES.contains(c.name()) ? Primitive.DATE : Primitive.TIME;
            for (TypedExpr child : children)
            {
                ExprType t = child.type().dereference();
                if (t != Unknown.UNKNOWN && t != base)
                {
                    find(StageAErrorKind.PARAMETER_TYPE,
                            c.name() + " takes " + base.describe() + " operands, not "
                                    + t.describe() + " — convert with "
                                    + (base == Primitive.DATE ? "date(...)" : "time(...)") + at(c));
                }
            }
        }
        checkParameterBinding(c, descriptor, children);
        ExprType type = resultType(c, descriptor, children);
        if (net.cumba.corej.core.exec.Union.NAME.equals(c.name()))
        {
            // PLAN-union-function §3.4 (runbook W1a U1): the operands' element types joined as a
            // list literal joins its elements — unknown contributes nothing, the first known type
            // wins, an incompatible one is HETEROGENEOUS_LIST and the result list<unknown>
            ExprType element = Unknown.UNKNOWN;
            boolean heterogeneous = false;
            for (TypedExpr child : children)
            {
                if (child.type().dereference() instanceof ListOf list)
                {
                    ExprType t = list.element();
                    if (t == Unknown.UNKNOWN)
                    {
                        continue;
                    }
                    if (element == Unknown.UNKNOWN)
                    {
                        element = t;
                    }
                    else if (!ExprType.compatible(element, t))
                    {
                        heterogeneous = true;
                    }
                }
            }
            if (heterogeneous)
            {
                find(StageAErrorKind.HETEROGENEOUS_LIST, "the operands of union(…) must hold one"
                        + " element type (spec §1.5); found mixed element types" + at(c));
                element = Unknown.UNKNOWN;
            }
            type = new ListOf(element);
        }
        // record_count() folds the row axis (§1.4) — by name, historically — and so does every
        // descriptor declared an aggregate (PLAN-binding-expressions §4.1: a ported list-valued
        // callable such as get_codelist_attributes); an aggregate keeps its operands' cursor.
        Level level;
        if ("record_count".equals(c.name()))
        {
            level = Level.DATASET;
        }
        else if (descriptor.aggregateAt(c))
        {
            level = new Level(Granularity.Simple.DATASET, joinChildren(children).cursor());
        }
        else if (descriptor.perRow())
        {
            // A declared row reader (FunctionDescriptor.readingRows: row_max, whose only operand
            // is a static pattern) is at least RECORD level whatever its operands say — the same
            // flag DomainScan reads, so the two calculi cannot drift (combined review XCUT H1).
            level = join(joinChildren(children), Level.RECORD);
        }
        else if (net.cumba.corej.core.exec.ReferencedKeyUniqueness.NAME.equals(c.name()))
        {
            // T2 fold (review L1-M2): its keys= name columns of the TARGET - the verdict is per
            // (dataset, column) - so a written key is no read of the evaluated row; the same
            // operands DomainScan joins, so bound and inline keys cannot differ in level
            level = joinChildren(
                    net.cumba.corej.core.exec.ReferencedKeyUniqueness.withoutKeys(c, children));
        }
        else
        {
            level = joinChildren(children);
        }
        return new TypedExpr(c, type, level, children);
    }

    /**
     * The case-folds, which hand a missing through unchanged ({@code BuiltinFunctions.caseFold}) —
     * so a fold has exactly its argument's <b>type source</b> ({@link #columnTypedBindings}; the
     * load gate's message, {@code RulePackageLoader.untypedReportedBinding}, reads the same set). ⚠
     * Not the lift: that a fold answers a list over a list is the descriptor's
     * {@link FunctionDescriptor#elementwise()} flag ({@link #resultType}), which {@code substring}
     * and the other lifted functions carry without being a type source
     * ({@code PLAN-elementwise-list-functions} §3.4, runbook W1a E4).
     */
    public static final Set<String> CASE_FOLDS = Set.of("upper", "lower");

    /**
     * The result type of a registered value call: the {@link ElementTable} row, except that an
     * <b>element-wise</b> call ({@link FunctionDescriptor#elementwise()}) over a list-typed value
     * argument answers a <b>list of its row</b> — {@code upper(values([X, Y]))} and
     * {@code upper($names)} are {@code list<string>} ({@code PLAN-elementwise-list-functions} §3.8;
     * the G2 reading of {@code PLAN-stage-a-parameter-type-arming}, now keyed on the flag rather
     * than the fold names), so {@code IDVAR not in upper($names)} is a list membership, not a
     * scalar right operand. Over an unknown it stays unknown. A zero-argument spelling keeps its
     * {@link StageAErrorKind#ARITY} finding and the scalar row.
     */
    private static ExprType resultType(Expr.Call c, FunctionDescriptor descriptor,
            List<TypedExpr> children)
    {
        boolean predicate = descriptor.kind() == FunctionKind.BOOLEAN;
        if (descriptor.elementwise() && !children.isEmpty())
        {
            ExprType argument = children.get(0).type();
            if (argument.dereference() instanceof ListOf)
            {
                // PLAN-elementwise-boolean-predicates P2 (runbook W1a EB3): the kind decides the
                // list — a predicate over a list is list<boolean>
                return new ListOf(
                        predicate ? Primitive.BOOLEAN : ElementTable.resultType(c.name()));
            }
            if (argument == Unknown.UNKNOWN && !predicate)
            {
                // review r1 sem L1: a lift over a binding of unknown static type (a list or a
                // scalar — nobody knows at load) is unknown, so `X in upper($u)` is not refused;
                // a column reference keeps the scalar row (a cell is never a list). A PREDICATE
                // over an unknown keeps BOOLEAN: a quantifier admits it by shape, not by type
                // (quantifierPosition), and a reported `$b: is_valid_date($u)` keeps its type
                // source — the list case is decided at evaluation either way (P7).
                return Unknown.UNKNOWN;
            }
        }
        return predicate ? Primitive.BOOLEAN : ElementTable.resultType(c.name(), staticKey(c));
    }


    /**
     * The static key literal of a keyed value call ({@code extract_metadata("dataset_size")},
     * {@code cross_dataset_variable_metadata("label", domain=…)}): its first positional argument or
     * its {@code name=} keyword, when that is a string literal (the compile seam holds both
     * functions' keys to literals, D-W4b-6); {@code null} otherwise.
     */
    private static @Nullable String staticKey(Expr.Call c)
    {
        Expr key = c.args().isEmpty() ? c.kwargs().get("name") : c.args().get(0);
        return key instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING
                ? (String) lit.value()
                : null;
    }


    /**
     * Phase 6b (D16/D19a): binds the call against the one descriptor's parameter list and checks
     * each statically-known argument type against its parameter's declared type. A binding
     * violation — wrong argument count, an unknown argument name, D19a's rebinding of a
     * positionally-bound parameter — is the {@link StageAErrorKind#ARITY} kind (armed: the pre-6b
     * {@code (name, arity)} registry expressed the same contract, so the corpus measures 0 newly
     * parked); a known-vs-known parameter type conflict is {@link StageAErrorKind#PARAMETER_TYPE}.
     *
     * <p>
     * {@code PLAN-stage-a-parameter-type-arming} §3.1 — the parameter-only types are typed by the
     * spelling the reader accepts, nothing wider: a quoted {@code "DM"} or bare {@code DM} at a
     * {@code DATASET_REFERENCE} parameter IS a dataset reference (SPEC §1.1 / D10,
     * {@code GroupedAggregate.readDataset} — G1); a string literal at {@code record_count}'s
     * {@code regex=} IS a regex ({@code RecordCount.readRegex} — G4, C1: the affix patterns compile
     * from a {@code /…/} literal alone and keep refusing a string); and a
     * {@code list<column-reference>} parameter is typed element by element, with a {@code $}
     * binding holding a list of names accepted as a <b>splice</b> exactly where the reader splices
     * ({@link #splices} — G3). Every other expression keeps its own type, so a computed string or a
     * number at any of these slots is still a finding.
     * </p>
     */
    private void checkParameterBinding(Expr.Call c, FunctionDescriptor descriptor,
            List<TypedExpr> children)
    {
        // ArgumentBinder.bind answers one slot per DECLARED parameter, null where an optional is
        // absent — so the list element type is @Nullable, and saying so is what lets the loop
        // below skip the absent slots under NullAway instead of pretending they cannot occur.
        List<@Nullable Expr> bound;
        try
        {
            bound = ArgumentBinder.bind(descriptor, c);
        }
        catch (ExpressionException ex)
        {
            find(StageAErrorKind.ARITY, messageOf(ex));
            return;
        }
        // Argument order in `children` is walkArguments' — positionals then kwargs — so map each
        // bound slot back to its walked type by expression identity within that order.
        // ⚠ Declared as IdentityHashMap, not Map: reference identity IS the lookup key here
        // (the same `--`-resolved sub-expression can appear twice and must map to its OWN walked
        // type), and Error Prone's [IdentityHashMapUsage] exists because an IdentityHashMap behind
        // a Map-typed reference silently violates the Map contract for any reader who does not
        // know. Naming the concrete type is the statement that the violation is the point.
        IdentityHashMap<Expr, TypedExpr> walkedByIdentity = new IdentityHashMap<>();
        int i = 0;
        for (Expr arg : c.args())
        {
            walkedByIdentity.put(arg, children.get(i++));
        }
        for (Expr kwarg : c.kwargs().values())
        {
            walkedByIdentity.put(kwarg, children.get(i++));
        }
        List<Parameter> params = descriptor.parameters();
        boolean collector = !params.isEmpty() && params.get(params.size() - 1).collector();
        for (int slot = 0; slot < bound.size(); slot++)
        {
            Expr arg = bound.get(slot);
            if (arg == null)
            {
                continue;
            }
            // For a collector descriptor every slot beyond the fixed leads belongs to the
            // trailing collector parameter (its ELEMENT type is what each argument must carry).
            Parameter param = !collector || slot < params.size() - 1 ? params.get(slot)
                    : params.get(params.size() - 1);
            ExprType declared = param.collector() ? ExprType.elementOf(param.type()) : param.type();
            if (JoinedRowFold.isQuantifier(c.name()) && admittedBoolLists.contains(arg)
                    && !(arg instanceof Expr.Call call && JoinedRowFold.JOINED.equals(call.name())))
            {
                // PLAN-elementwise-boolean-predicates P5 / P6 (runbook W1a EB3): the element arm's
                // argument is judged by shape (quantifierPosition) and, for a $ binding, by its
                // expression (isPredicateAnswerShape) — a scalar predicate's
                // answer is the singleton P6 rules, so the declared list<boolean> is not held
                // against it here
                continue;
            }
            if (descriptor.elementwise() && slot == 0 && arg instanceof Expr.Lit lit
                    && NameListBinding.isNameList(lit))
            {
                // PLAN-elementwise-list-functions §3.3 (owner Q14 (c); runbook W1a E4): a bare-name
                // list at the lifted value parameter is a list of column NAMES — the finding
                // carries the ruled hint naming values(); a string-literal list is a value list
                // (Q14 (d)) and types below as any list
                find(StageAErrorKind.PARAMETER_TYPE, ExprCompiler.bareNameListHint(lit) + at(c));
                continue;
            }
            String listRefusal = listAtScalarSlot(c, descriptor, slot, param, arg,
                    walkedByIdentity.get(arg));
            if (listRefusal != null)
            {
                find(StageAErrorKind.PARAMETER_TYPE, listRefusal + at(c));
                continue;
            }
            if (declared == Unknown.UNKNOWN)
            {
                if (net.cumba.corej.core.exec.ReferencedRecordCount.KEY_VARIABLE_PARAMETER
                        .equals(param.name())
                        && (net.cumba.corej.core.exec.ReferencedRecordCount.NAME.equals(c.name())
                                || net.cumba.corej.core.exec.ReferencedKeyUniqueness.NAME
                                        .equals(c.name()))
                        && arg instanceof Expr.Lit lit && NameListBinding.isNameList(lit))
                {
                    // runbook W1b VA (Q3): the candidate templates are strings resolved against
                    // the referenced dataset, never columns of the dataset in hand — the
                    // compiler refuses the same shape where stage A does not walk
                    find(StageAErrorKind.PARAMETER_TYPE, "argument '" + param.name() + "' of '"
                            + c.name() + "' takes the candidate column names as strings resolved"
                            + " against the referenced dataset — write " + param.name()
                            + "=[\"--SEQ\", \"ASEQ\"], not the bare names "
                            + net.cumba.corej.core.expr.ExpressionPrinter.print(lit) + at(c));
                    continue;
                }
                if (splices(c, param))
                {
                    // W1b BS2c (coordinator D4) / SK (O17): the unknown-typed within= / by= /
                    // single group slots splice — judged by the roster, never by the declared
                    // type, which stays unknown
                    TypedExpr walkedUnknown = walkedByIdentity.get(arg);
                    if (walkedUnknown != null)
                    {
                        judgeSpliceSlot(c, param, walkedUnknown);
                    }
                }
                continue;
            }
            TypedExpr walked = walkedByIdentity.get(arg);
            if (walked == null)
            {
                continue;
            }
            if (descriptor.elementwise() && slot == 0
                    && walked.type().dereference() instanceof ListOf list)
            {
                // PLAN-elementwise-list-functions §3.8 / PLAN-elementwise-boolean-predicates §3.5
                // (runbook W1a E4): a list at the lifted parameter is judged by its ELEMENT type —
                // list<string> / list<unknown> at a string parameter is the lift, list<number>
                // the finding. ⚠ After the name-list arm above and never claiming one: a $keys
                // binding of names stays decision 9's hint (filed once after the walk), not a
                // string list. A flagged parameter 0 is never a column-reference list (the
                // descriptor guard), so the splice arms below do not apply to it.
                if (isNameListRef(arg))
                {
                    continue;
                }
                ExprType element = list.element().dereference();
                if (element != Unknown.UNKNOWN && !ExprType.compatible(element, declared))
                {
                    find(StageAErrorKind.PARAMETER_TYPE,
                            "argument '" + param.name() + "' of '" + c.name() + "' takes "
                                    + declared.describe() + " (or a list of them), not "
                                    + walked.type().describe() + at(c));
                }
                continue;
            }
            if (isNumericSortKey(param, arg))
            {
                // engine-language EL1: by=num(COL) / by=asc(num(COL)) — a sort key, not a value
                judgeNumericSortKey(c, arg);
                continue;
            }
            if (isNameListRef(arg) && isColumnReferenceList(declared))
            {
                // D1-A (W1a E2): the whole operand is a name-list binding — the names at a
                // splice slot (f($keys) ≡ f([$keys]), C5). Every list<column-reference>
                // parameter of the registry splices (tuple's collector is judged at its element
                // type), so there is no non-splicing slot to refuse it at (CJ-2 C66). The
                // reference is claimed here, so the value-position hint is not filed for it.
                admittedNameListReads.add(arg);
                findDomainPrefixMember(c, arg);
                continue;
            }
            if (isColumnReferenceList(declared) && arg instanceof Expr.Lit lit
                    && lit.kind() == Expr.LitKind.LIST)
            {
                checkColumnReferenceList(c, param, walked);
                continue;
            }
            if (declared == Primitive.COLUMN_REFERENCE)
            {
                checkColumnReferenceArgument(c, descriptor, param, arg, walked.type());
                continue;
            }
            if (isColumnReferenceList(declared) && admitsValueMember(c, param)
                    && net.cumba.corej.core.exec.GroupSplice.spliced(arg) != null
                    && isPerRow(walked))
            {
                // W1b UC1: the bare per-row operand of is_(not_)unique_set is the one-member
                // VALUE key (C5) — judged as the list member is
                judgeValueMember(c, param, walked);
                continue;
            }
            if (isColumnReferenceList(declared) && splices(c, param)
                    && (isSpliceShape(arg, walked.type()) || (walked.type() == Unknown.UNKNOWN
                            && net.cumba.corej.core.exec.GroupSplice.spliced(arg) != null))
                    && isPerRow(walked))
            {
                findPerRowSplice(c, param, arg);
                continue;
            }
            ExprType actual = actualType(c, param, declared, arg, walked.type());
            if (actual != Unknown.UNKNOWN && !ExprType.compatible(actual, declared))
            {
                find(StageAErrorKind.PARAMETER_TYPE,
                        "argument '" + param.name() + "' of '" + c.name() + "' takes "
                                + declared.describe() + ", not " + actual.describe() + at(c));
            }
        }
    }


    /**
     * Runbook W4 pack P2 — a list where ONE value is read, judged before the {@code unknown} skip
     * (so an {@code unknown}-declared parameter is judged too), with the sentence the run-time
     * guard makes the rule's ERROR when only the run knows ({@link ListArgument}):
     * <ul>
     * <li>E7a (Q7): a list of lists at the lifted parameter 0 of a flagged descriptor;</li>
     * <li>E6 (Q4): a list at any other parameter of a flagged descriptor — the typed ones refused
     * since E5 by the generic check below, now in Q4's words, and the {@code unknown}-declared ones
     * that check skips (none in the shipped roster);</li>
     * <li>E6b: a list at the needle ({@code value}) of {@code contains} / {@code starts_with} /
     * {@code ends_with}, with the hint naming {@code contains_any} or saying there is no list
     * form.</li>
     * </ul>
     * A name-list binding is left to decision 9's one hint (filed after the walk).
     *
     * @return the refusal, or {@code null}
     */
    private @Nullable String listAtScalarSlot(Expr.Call c, FunctionDescriptor descriptor, int slot,
            Parameter param, Expr arg, @Nullable TypedExpr walked)
    {
        if (walked == null || isNameListRef(arg)
                || !(walked.type().dereference() instanceof ListOf list))
        {
            return null;
        }
        if (descriptor.elementwise() && slot == 0)
        {
            return list.element().dereference() instanceof ListOf
                    ? ListArgument.nested(c.name(), param.name(), walked.type().describe())
                    : null;
        }
        if (descriptor.elementwise())
        {
            return ListArgument.atScalarParameter(c.name(), param.name(),
                    descriptor.parameters().get(0).name(), walked.type().describe());
        }
        if (slot == 1 && ListArgument.isNeedleFunction(c.name()))
        {
            return ListArgument.needle(c.name(), walked.type().describe());
        }
        return null;
    }


    /**
     * The type a bound argument contributes against its declared parameter type: a column reference
     * dereferences implicitly in value position (§1.2), so only a column-reference-typed parameter
     * sees the reference itself; the two parameter-only literal spellings of G1 / G4 and the bare
     * splice of G3 (a {@code $} list or a dataset-level expression of names as the whole
     * {@code group=} / member operand — read as the one-member list by both splicing readers) are
     * typed as what the reader reads.
     */
    private static ExprType actualType(Expr.Call c, Parameter param, ExprType declared, Expr arg,
            ExprType argType)
    {
        if (declared == Primitive.DATASET_REFERENCE && isDatasetSpelling(arg))
        {
            return Primitive.DATASET_REFERENCE;
        }
        if (declared == Primitive.REGEX
                && net.cumba.corej.core.exec.RecordCount.NAME.equals(c.name())
                && net.cumba.corej.core.exec.RecordCount.REGEX_PARAMETER.equals(param.name())
                && isStringLiteral(arg))
        {
            return Primitive.REGEX;
        }
        if (isColumnReferenceList(declared) && splices(c, param) && isSpliceShape(arg, argType))
        {
            // the bare spliced operand — record_count(group=$names), and since W1a BS2 (C5)
            // is_(not_)unique_set($keys) / f(<expression>) as the one-member list
            return declared;
        }
        return argType.dereference();
    }


    /**
     * A scalar {@code COLUMN_REFERENCE} parameter (or a collector element of them —
     * {@code tuple(A, B, …)}) is R1's seam, typed as the runtime reads it: a <b>literal</b> of any
     * kind is refused (a quoted name is a string, never a column — the retired {@code stringOf}
     * spelling; {@code ExprCompiler.rejectLiteralColumnArguments} refuses the same literal at the
     * compile sites), a statically list-typed argument is refused (a list of names is not a
     * column), and a reference or a <b>computed</b> scalar passes — a registry function receives
     * its arguments as per-row value vectors, so {@code date_diff_days(upper(TFDTC), …)} and
     * {@code tuple(upper(ARMCD), ARM)} read the computed value exactly as a column's cells
     * (measured at arming: both are pinned engine behaviour, and the earlier known-vs-known test
     * refused them). The cell type is stage B's (D10).
     */
    private void checkColumnReferenceArgument(Expr.Call c, FunctionDescriptor descriptor,
            Parameter param, Expr arg, ExprType type)
    {
        if (arg instanceof Expr.Lit lit)
        {
            String literal = lit.kind() == Expr.LitKind.LIST ? "a list literal"
                    : ExprCompiler.literalSpelling(lit);
            find(StageAErrorKind.PARAMETER_TYPE,
                    "argument '" + param.name() + "' of '" + c.name()
                            + "' takes a column reference, not the literal " + literal
                            + " — a quoted name is a string, never a column" + at(c));
        }
        else if (type.dereference() instanceof ListOf)
        {
            find(StageAErrorKind.PARAMETER_TYPE, "argument '" + param.name() + "' of '" + c.name()
                    + "' takes a column reference, not " + type.describe() + at(c));
        }
        else if (descriptor.fn() == null && type != Primitive.COLUMN_REFERENCE
                && type.dereference() != Unknown.UNKNOWN)
        {
            // review r1 sem L6: a compiler-dispatched call reads its column parameters with a
            // STRICT reader (ExprCompiler.groupOperandName: a column, a wildcard, nothing else),
            // so a known non-reference is refused here with stage A's message rather than at
            // compile time; a registry-evaluated function reads value vectors and keeps
            // accepting a computed scalar (the branch above this one)
            find(StageAErrorKind.PARAMETER_TYPE, "argument '" + param.name() + "' of '" + c.name()
                    + "' takes a column reference, not " + type.describe() + at(c));
        }
    }


    /**
     * Review r1 sem L7 / r2 F2: a {@code $} binding whose derived GRANULARITY is per row — a row
     * granularity or a {@code group(K)} — hands over a per-row vector at evaluation
     * ({@code BindingValue.handOver}: a vector only for a row-cursor domain), which
     * {@code GroupSplice} refuses as the rule's ERROR — so the splice is refused at load, where
     * stage A's derived level is certain ({@code colref(list)}, {@code upper(AETERM)},
     * {@code distinct(X, group=[…])}). The variable cursor is NOT a reason: a {@code {VAR}} binding
     * at dataset granularity ({@code concat(substring(varname(), 1, 4), "ENDTC")}) hands over its
     * first value, which the splice reads as one name. A dataset-level binding of names splices —
     * and since W1a BS2 so does the expression it holds, written as the member, judged by the same
     * granularity (a computed per-row member would otherwise read row 0 silently).
     */
    private static boolean isPerRow(TypedExpr e)
    {
        Granularity granularity = e.level().granularity();
        return granularity == Granularity.Simple.RECORD || granularity instanceof Granularity.Group;
    }


    /**
     * R5 review A-M2 / BS2b MED-3: a spliced name-list binding holding a {@code --} member under
     * {@code domain=} ({@link NameListBinding#domainPrefixRefusal} — the loader's seam pass files
     * the same sentence on the paths stage A never walks).
     */
    private void findDomainPrefixMember(Expr.Call c, Expr nameListRef)
    {
        String name = ((Expr.Ref) nameListRef).name();
        String refusal = NameListBinding.domainPrefixRefusal(c, name, nameListBindings.get(name),
                null);
        if (refusal != null)
        {
            find(StageAErrorKind.PARAMETER_TYPE, refusal + at(c));
        }
    }


    /**
     * The level judgement of an {@code unknown}-typed splice slot (W1b BS2c, D4) and of a sort-key
     * member (W1b SK, O16 #2): a list literal member by member — a nested EC-24 component inside as
     * at top level, the literal claimed so its {@code $} elements are not filed as list elements —
     * a descriptor {@code asc(X)} / {@code desc(X)} by the member it wraps at a sort-key slot and
     * refused at any other (R5 A-L4), a name-list binding admitted (its {@code --} members judged
     * under {@code domain=}), a {@code $} or computed member refused when it reads the row cursor.
     */
    private void judgeSpliceSlot(Expr.Call c, Parameter param, TypedExpr arg)
    {
        Expr node = arg.node();
        if (isNumericSortKey(param, node))
        {
            // engine-language EL1: a num(COL) key is no per-row splice
            judgeNumericSortKey(c, node);
            return;
        }
        if (node instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST)
        {
            judgedLiterals.add(node);
            for (TypedExpr element : arg.children())
            {
                judgeSpliceSlot(c, param, element);
            }
            return;
        }
        if (net.cumba.corej.core.exec.SortKeys.isDescriptor(node) && !arg.children().isEmpty())
        {
            if (!net.cumba.corej.core.exec.SortKeys.isSortKeyParameter(param.name()))
            {
                // R5 A-L4: a descriptor orders a by= list only; elsewhere it loaded and then
                // ERRORed at run time (the loader's seam pass files the same sentence)
                find(StageAErrorKind.PARAMETER_TYPE, net.cumba.corej.core.exec.SortKeys
                        .descriptorOutsideSortKey(c.name(), param.name(), null, node) + at(c));
                return;
            }
            judgeSpliceSlot(c, param, arg.children().get(0));
            return;
        }
        if (isNameListRef(node))
        {
            admittedNameListReads.add(node);
            findDomainPrefixMember(c, node);
            return;
        }
        if (net.cumba.corej.core.exec.GroupSplice.spliced(node) != null && isPerRow(arg))
        {
            findPerRowSplice(c, param, node);
        }
    }


    /**
     * The judgement of a per-row member at a value-admitting slot (W1b UC1,
     * {@code GroupSplice.admitsValueMember}): a list is not a key component, {@code regex=} cannot
     * normalise a value member (Q4) — both {@code PARAMETER_TYPE}, the same sentences the loader's
     * seam pass files ({@code ListOperandLevel.spliceRefusals} — the list arm since the T2 fold,
     * review L1-L2, judged there by the member's shape); any other per-row value is admitted.
     */
    private void judgeValueMember(Expr.Call c, Parameter param, TypedExpr member)
    {
        if (member.type().dereference() instanceof ListOf)
        {
            find(StageAErrorKind.PARAMETER_TYPE, net.cumba.corej.core.expr.eval.ListOperandLevel
                    .valueMemberListRefusal(c.name(), param.name(), null, member.node()) + at(c));
        }
        else if (c.kwargs().containsKey("regex"))
        {
            find(StageAErrorKind.PARAMETER_TYPE, net.cumba.corej.core.expr.eval.ListOperandLevel
                    .valueMemberRegexRefusal(c.name(), null, member.node()) + at(c));
        }
    }


    private static boolean admitsValueMember(Expr.Call c, Parameter param)
    {
        return net.cumba.corej.core.exec.GroupSplice.admitsValueMember(c.name(), param.name());
    }


    private void findPerRowSplice(Expr.Call c, Parameter param, Expr node)
    {
        // one sentence for both spellings (ListOperandLevel.spliceRefusal), the loader's seam pass
        // files the same for the paths stage A never walks
        find(StageAErrorKind.PARAMETER_TYPE, net.cumba.corej.core.expr.eval.ListOperandLevel
                .spliceRefusal(c.name(), param.name(), null, node) + at(c));
    }


    /**
     * Review r2 F1: a {@code $} binding as an element of a list literal anywhere but a splice slot
     * — {@code AETERM in ["A", $codes]}, {@code [$a, $b] in $set} — is an armed load finding: the
     * compiler reads the element as its text ({@code "$codes"}), so the condition can never match
     * and the rule would run with a silent wrong verdict. The message says why and names the fix.
     * Filed once per literal, after the walk, for every literal {@link #checkColumnReferenceList}
     * did not judge (that check files its own finding for a non-splicing reader, so no literal is
     * reported twice).
     */
    private void fileUnclaimedBindingElements()
    {
        fileUnclaimedNameListReads();
        for (Map.Entry<Expr, String[]> entry : bindingElementLiterals.entrySet())
        {
            if (judgedLiterals.contains(entry.getKey()))
            {
                continue;
            }
            String name = entry.getValue()[0];
            findings.add(new StageAFinding(StageAErrorKind.HETEROGENEOUS_LIST, entry.getValue()[1]
                    + ": the list literal holds the binding " + name + " as an element"
                    + at(entry.getKey())
                    + " — a $ binding is never a list element (the evaluator refuses it too)"
                    + " — bind the" + " whole list instead (write " + name
                    + " alone as the operand) or spell the"
                    + " values in the literal; a $ binding of column names is spliced only in"
                    + " record_count's group=, is_unique_set's members and values'" + " columns"));
        }
    }


    /**
     * A {@code $} reference: the binding's derived type and level. A reference to a name-list
     * binding is recorded with the root it stands in; the splice slots admit theirs
     * ({@link #checkParameterBinding}, {@link #checkColumnReferenceList}), every other one is a
     * value read of a list of names, filed after the walk.
     */
    private TypedExpr bindingRef(Expr.Ref r)
    {
        if (nameListBindings.containsKey(r.name()))
        {
            nameListReads.put(r, where);
        }
        return new TypedExpr(r, bindingTypes.getOrDefault(r.name(), Unknown.UNKNOWN),
                bindingLevels.getOrDefault(r.name(), Level.DATASET), List.of());
    }


    private boolean isNameListRef(@Nullable Expr e)
    {
        return e instanceof Expr.Ref ref
                && ref.kind() == net.cumba.corej.core.expr.OperandKind.OPERATION_REF
                && nameListBindings.containsKey(ref.name());
    }


    /**
     * Coordinator decision 9 (2026-10-08, D1-A): a name-list binding read anywhere but a splice
     * slot — a value position ({@code X in $keys}, a comparison, a value argument, a binding of the
     * binding) — is the armed finding carrying {@link NameListBinding#hint}: a list of column names
     * has no value meaning the rulings grant, and a guessed one (the names as text? the cells?) is
     * what the refusal prevents. Filed once per reference, after the walk, for every reference no
     * splice slot admitted; the loader's seam pass files the same on the re-run after a
     * {@code CHECKER_FAILURE} ({@link NameListBinding#firstValueRead}).
     */
    private void fileUnclaimedNameListReads()
    {
        for (Map.Entry<Expr, String> read : nameListReads.entrySet())
        {
            if (admittedNameListReads.contains(read.getKey()))
            {
                continue;
            }
            Expr.Ref ref = (Expr.Ref) read.getKey();
            findings.add(new StageAFinding(StageAErrorKind.PARAMETER_TYPE,
                    read.getValue() + ": "
                            + NameListBinding.hint(ref.name(), nameListBindings.get(ref.name()))
                            + at(ref)));
        }
    }

    /**
     * The slots that splice a list of names, for the two non-splicing refusals below — the roster
     * is {@code GroupSplice.SPLICE_SLOTS} (W1a BS2b: every {@code list<column-reference>} slot
     * whose members are names).
     */
    private static final String SPLICING_READERS = net.cumba.corej.core.exec.GroupSplice.SPLICING_READERS;

    /**
     * G3: a {@code list<column-reference>} parameter given a list literal is typed element by
     * element — a column reference (bare, wildcard, dotted, {@code asc(X)}) or an unknown element
     * passes, a {@code $} binding holding a list of names passes only where the reader
     * {@link #splices}, and any other statically-known element is the finding, named.
     */
    private void checkColumnReferenceList(Expr.Call c, Parameter param, TypedExpr list)
    {
        judgedLiterals.add(list.node());
        boolean splicing = splices(c, param);
        int position = 0;
        for (TypedExpr element : list.children())
        {
            position++;
            ExprType type = element.type();
            if (isNumericSortKey(param, element.node()))
            {
                // engine-language EL1: a num(COL) member, bare or in a descriptor
                judgeNumericSortKey(c, element.node());
                continue;
            }
            if (splicing && net.cumba.corej.core.exec.SortKeys.isDescriptor(element.node()))
            {
                // W1b SK (O16 #2): a sort-key descriptor is judged by the member it wraps
                judgeSpliceSlot(c, param, element);
                continue;
            }
            if (isNameListRef(element.node()))
            {
                // D1-A (W1a E2): a name-list binding as a member — spliced, as every
                // list<column-reference> parameter of the registry splices (CJ-2 C66)
                admittedNameListReads.add(element.node());
                findDomainPrefixMember(c, element.node());
                continue;
            }
            if (splicing && admitsValueMember(c, param)
                    && net.cumba.corej.core.exec.GroupSplice.spliced(element.node()) != null
                    && isPerRow(element))
            {
                // W1b UC1 (PLAN-engine-gap-unique-computed Q2, coordinator D2): at
                // is_(not_)unique_set's members a per-row $ or computed member is a VALUE key
                // component — whatever its scalar type — not a refused splice; a per-row LIST
                // and a regex= beside it stay findings (Q4)
                judgeValueMember(c, param, element);
                continue;
            }
            if (type == Unknown.UNKNOWN && splicing
                    && net.cumba.corej.core.exec.GroupSplice.spliced(element.node()) != null
                    && isPerRow(element))
            {
                // W1a fold (R5 review BS2b LOW-4): a spliced member of unknown type is judged by
                // its LEVEL all the same — a per-row computed member would read row 0 silently
                findPerRowSplice(c, param, element.node());
                continue;
            }
            if (type == Primitive.COLUMN_REFERENCE || type == Unknown.UNKNOWN)
            {
                continue;
            }
            boolean splice = isSpliceShape(element.node(), type);
            if (splice && splicing)
            {
                if (isPerRow(element))
                {
                    findPerRowSplice(c, param, element.node());
                }
                continue;
            }
            String spelled = element.node() instanceof Expr.Ref ref ? " (" + ref.name() + ")"
                    : element.node() instanceof Expr.Lit lit
                            ? " (" + ExprCompiler.literalSpelling(lit) + ")"
                            : "";
            find(StageAErrorKind.PARAMETER_TYPE,
                    "argument '" + param.name() + "' of '" + c.name()
                            + "' takes list<column-reference>, not " + type.describe()
                            + " at element " + position + spelled
                            + (splice
                                    ? " — a spliced list of names (a $ binding or a dataset-level"
                                            + " expression) is read only by " + SPLICING_READERS
                                    : "")
                            + at(c));
        }
    }


    /**
     * Whether the reader behind {@code (call, parameter)} splices a {@code $} binding holding a
     * list of column names at evaluation — the one roster {@code GroupSplice.SPLICE_SLOTS} (W1a
     * BS2b, {@code PLAN-binding-substitutability} C6 / Q2: every {@code list<column-reference>}
     * slot whose members are names — the {@code group=} of {@code record_count}, {@code max},
     * {@code max_date}, {@code min_date}, {@code read_value}, {@code distinct},
     * {@code is_last_in_group} and {@code has_mixed_emptiness_within_group} (and its
     * {@code qualifying_any_populated=}), the {@code keys=} of {@code is_(not_)unique_relationship}
     * and {@code is_inconsistent_across_dataset}, the member list of {@code is_(not_)unique_set},
     * the {@code columns} of {@code values}), so a splice at {@code is_sorted_by}'s {@code by=}
     * (sort-key descriptors) or {@code tuple}'s collector stays a finding.
     */
    private static boolean splices(Expr.Call c, Parameter param)
    {
        return net.cumba.corej.core.exec.GroupSplice.splices(c.name(), param.name());
    }


    /**
     * A spliced member — a {@code $} reference or, since W1a BS2
     * ({@code PLAN-binding-substitutability} C4, ruled Q1), any computed expression
     * ({@code GroupSplice.spliced}: never a literal, never a column reference) — whose static type
     * is what {@code GroupSplice} splices: a list of names ({@code list<string>}), a list of
     * unknowns ({@code colref(list)}), or one name (a {@code string} binding is one member — N29).
     * A quoted name stays a string literal, refused (runbook W8 D-W8-6).
     */
    private static boolean isSpliceShape(Expr node, ExprType type)
    {
        boolean spliced = node instanceof Expr.Ref ref
                ? ref.kind() == net.cumba.corej.core.expr.OperandKind.OPERATION_REF
                : !(node instanceof Expr.Lit);
        return spliced && (type == Primitive.STRING || (type instanceof ListOf list
                && (list.element() == Primitive.STRING || list.element() == Unknown.UNKNOWN)));
    }


    private static boolean isColumnReferenceList(ExprType declared)
    {
        // engine-language EL1-P2: a list<sort-key> by= slot is judged by every column-list arm
        return declared instanceof ListOf list && (list.element() == Primitive.COLUMN_REFERENCE
                || list.element() == Primitive.SORT_KEY);
    }


    /**
     * Whether {@code node} — bare or wrapped in {@code asc} / {@code desc} — is a {@code num(...)}
     * sort key at a {@code by=} slot ({@code PLAN-feature-engine-language} EL1).
     */
    private static boolean isNumericSortKey(Parameter param, Expr node)
    {
        return net.cumba.corej.core.exec.SortKeys.isSortKeyParameter(param.name())
                && ExprType.isSortKeySlot(param.type()) && net.cumba.corej.core.exec.SortKeys
                        .isNumericKey(net.cumba.corej.core.exec.SortKeys.column(node));
    }


    /**
     * A {@code num(COL)} sort key (EL1): judged by the one sentence source,
     * {@code SortKeys.numericKeyColumn} — one written column, never a per-row splice and never the
     * generic type mismatch (its value is a number, its slot a sort key).
     */
    private void judgeNumericSortKey(Expr.Call c, Expr node)
    {
        try
        {
            net.cumba.corej.core.exec.SortKeys.numericKeyColumn(c.name(), node,
                    (Expr.Call) net.cumba.corej.core.exec.SortKeys.column(node));
        }
        catch (ExpressionException ex)
        {
            find(StageAErrorKind.PARAMETER_TYPE, ex.getMessage() + at(c));
        }
    }


    /** The two dataset-reference spellings {@code GroupedAggregate.readDataset} accepts. */
    private static boolean isDatasetSpelling(Expr arg)
    {
        return isStringLiteral(arg) || (arg instanceof Expr.Ref ref
                && ref.kind() == net.cumba.corej.core.expr.OperandKind.COLUMN);
    }


    private static boolean isStringLiteral(Expr arg)
    {
        return arg instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING;
    }


    private TypedExpr unregistered(Expr.Call c, List<TypedExpr> children)
    {
        // Phase 7 (D119h): the former blanket admission of the hardcoded boolean calls and the
        // two negation-dispatched group operators is gone — every compiler-dispatched call now
        // carries a registered descriptor (CompilerDispatchedCalls), so those names take the
        // registered() path above and finally get D91f (ii)'s arity/keyword contract checked.
        String name = c.name();
        if (ORDERING_DESCRIPTORS.contains(name) && c.args().size() == 1)
        {
            // asc(COL) / desc(COL) inside an is_sorted_by by=[…] list: a sort-key
            // descriptor naming a column.
            return new TypedExpr(c, Primitive.COLUMN_REFERENCE, joinChildren(children), children);
        }
        // reached only when descriptor(name) is null, and the registry is keyed by name, so no
        // arity of the name is registered either (CJ-2 C64)
        find(StageAErrorKind.UNKNOWN_ELEMENT, "unknown element '" + name + "'");
        return new TypedExpr(c, Unknown.UNKNOWN, joinChildren(children), children);
    }

    // ------------------------------------------------------------------
    // Levels
    // ------------------------------------------------------------------


    /** D5's join, converting the excluded {@code group × cursor} cell into the D67 finding. */
    private Level join(Level a, Level b)
    {
        try
        {
            return a.join(b);
        }
        catch (ExcludedLevelCellException ex)
        {
            find(StageAErrorKind.LEVEL_EXCLUDED_GROUP_CURSOR, messageOf(ex));
            return EXCLUDED_CELL_RECOVERY;
        }
    }


    private Level joinChildren(List<TypedExpr> children)
    {
        Level level = Level.STUDY;
        for (TypedExpr child : children)
        {
            level = join(level, child.level());
        }
        return level;
    }


    /**
     * The level of a grouped registry call (W5–W7's {@code group=} readers): {@code group(K)} over
     * its keys, cursor absent (the excluded {@code group(K) × cursor} cell, D67, is met only when
     * this level is joined with a cursor level, by {@link #join}) — or {@link Level#RECORD} when
     * the keys are empty.
     */
    private Level groupedLevel(Set<String> groupKeys)
    {
        // Level throws only for Group x PRESENT, so a Group x ABSENT level never does (CJ-2 C65)
        return groupKeys.isEmpty() ? Level.RECORD
                : new Level(new Granularity.Group(groupKeys), Cursor.ABSENT);
    }


    /** Best-effort extraction of {@code group=} key column names from a call keyword. */
    private static Set<String> groupKeys(@Nullable Expr groupArg)
    {
        Set<String> keys = new LinkedHashSet<>();
        if (groupArg instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST)
        {
            @SuppressWarnings("unchecked")
            List<Expr> items = (List<Expr>) lit.value();
            for (Expr item : items)
            {
                if (item instanceof Expr.Ref r)
                {
                    keys.add(r.name());
                }
                else if (item instanceof Expr.Lit l && l.kind() == Expr.LitKind.STRING)
                {
                    keys.add((String) l.value());
                }
                else if (item instanceof Expr.Lit l && l.kind() == Expr.LitKind.SIDED
                        && ((Expr.SidedKey) l.value()).left() instanceof Expr.Ref left)
                {
                    // W1b RO (R3): a sided member keys the evaluated row by its left column
                    keys.add(left.name());
                }
            }
        }
        else if (groupArg instanceof Expr.Ref r)
        {
            keys.add(r.name());
        }
        return keys;
    }

    // ------------------------------------------------------------------
    // Bindings and match datasets
    // ------------------------------------------------------------------


    /**
     * The level and result type of each {@code $}-binding, derived from its expression (spec §3.2 —
     * a binding's level is derived, never a source), in authored order
     * ({@code PLAN-binding-expressions} R24). A binding is walked with this very checker — the one
     * the Check uses — so its level is the derived level of its expression and its type the
     * expression's type, and a type error inside it is a stage-A finding like one in the Check. The
     * walk sees every EARLIER binding's level and type, which is all a binding may read.
     */
    private void scanBindings(List<CompiledBinding> order)
    {
        for (CompiledBinding compiled : order)
        {
            where = "binding " + compiled.name();
            bindingRoot = compiled.expression();
            TypedExpr typed = walk(compiled.expression());
            bindingRoot = null;
            if (NameListBinding.isNameList(compiled.expression()))
            {
                // D1-A (runbook W1a E2): a list literal of bare column references bound to a name
                // is a dataset-level list of column NAMES, not of cells — the walk above typed its
                // members as references and joined their row level, which is the written list's
                // reading in a value position, not the binding's
                nameListBindings.put(compiled.name(), compiled.expression());
                bindingLevels.put(compiled.name(), Level.DATASET);
                bindingTypes.put(compiled.name(), new ListOf(Primitive.COLUMN_REFERENCE));
                continue;
            }
            bindingLevels.put(compiled.name(), typed.level());
            bindingTypes.put(compiled.name(), typed.type());
        }
    }


    /**
     * Spec §3.2: a binding is visible to every <b>later</b> binding; a forward or self reference is
     * a stage-A error (and over the declaration order a cycle implies a forward edge, so one check
     * covers both).
     */
    private void checkBindingOrder()
    {
        // PLAN-binding-expressions R25: over the AUTHORED order of BOTH binding kinds — a compiled
        // binding reading a later operation binding, or the reverse, is the same error. The
        // loader rejects a duplicate name (R1), so the putIfAbsent below never has to choose.
        List<CompiledBinding> order = rule.bindingOrder();
        if (order.isEmpty())
        {
            return;
        }
        Map<String, Integer> declaredAt = new HashMap<>();
        for (int i = 0; i < order.size(); i++)
        {
            declaredAt.putIfAbsent(order.get(i).name(), i);
        }
        for (int i = 0; i < order.size(); i++)
        {
            CompiledBinding binding = order.get(i);
            for (String ref : compiledBindingRefs(binding))
            {
                Integer target = declaredAt.get(ref);
                if (target != null && target >= i)
                {
                    find(StageAErrorKind.FORWARD_OR_CYCLIC_BINDING,
                            "binding " + binding.name() + " references " + ref
                                    + (target == i ? " (itself)" : ", which is declared later"));
                }
            }
        }
    }


    /**
     * §5.0's hand-over contract, row 3, for the readers that take an operand as a <b>dataset-level
     * value</b>: {@code minus} and {@code union} ({@code not empty(minus($a, subtract=$p))}) and,
     * since W1a BS1, the registry parameters read once per call
     * ({@link net.cumba.corej.core.expr.eval.ListOperandLevel#PER_CALL_PARAMETERS}:
     * {@code extract_metadata(name=$k)}, {@code case_sensitive=$cs}, {@code codelists=$cl}, …),
     * written in the Check or nested in a compiled binding. A per-row or per-variable operand — a
     * compiled binding or, since W1a U3, the same expression inline — is a load error
     * ({@link StageAErrorKind#OPERATION_READS_CURSOR_BINDING}), never a run-time backstop throw.
     * (Until runbook W8 an inline operation was held to the same rule through the fields it read.)
     */
    private void checkListFunctionReads(Iterable<Root> roots)
    {
        for (Root root : roots)
        {
            listFunctionReads(root.expr(), root.label());
        }
        List<CompiledBinding> compiled = rule.getCompiledBindings();
        if (compiled != null)
        {
            for (CompiledBinding binding : compiled)
            {
                listFunctionReads(binding.expression(), "the binding " + binding.name());
            }
        }
    }


    private void listFunctionReads(Expr e, String where)
    {
        switch (e)
        {
        case Expr.And a -> a.parts().forEach(p -> listFunctionReads(p, where));
        case Expr.Or o -> o.parts().forEach(p -> listFunctionReads(p, where));
        case Expr.Not n -> listFunctionReads(n.inner(), where);
        case Expr.Binary b ->
        {
            listFunctionReads(b.left(), where);
            listFunctionReads(b.right(), where);
        }
        case Expr.Call c ->
        {
            // one derivation for both spellings (ListOperandLevel): a $-reference by its
            // installed domain, any other expression by DomainScan — the set functions' operands
            // (U3) and the per-call parameters (BS1) alike
            for (String refusal : net.cumba.corej.core.expr.eval.ListOperandLevel.refusals(c, rule,
                    where))
            {
                find(StageAErrorKind.OPERATION_READS_CURSOR_BINDING, refusal);
            }
            c.args().forEach(a -> listFunctionReads(a, where));
            c.kwargs().values().forEach(a -> listFunctionReads(a, where));
        }
        case Expr.Lit lit ->
        {
            if (lit.kind() == Expr.LitKind.LIST)
            {
                @SuppressWarnings("unchecked")
                List<Expr> items = (List<Expr>) lit.value();
                items.forEach(item -> listFunctionReads(item, where));
            }
        }
        case Expr.Ref _ ->
        {
            // a reference is not a call
        }
        }
    }


    /** The {@code $}-references a compiled binding's expression makes. */
    private static Set<String> compiledBindingRefs(CompiledBinding compiled)
    {
        Set<String> refs = new LinkedHashSet<>();
        collectOperationRefs(compiled.expression(), refs);
        return refs;
    }


    private static void collectOperationRefs(Expr e, Set<String> refs)
    {
        switch (e)
        {
        case Expr.And a -> a.parts().forEach(p -> collectOperationRefs(p, refs));
        case Expr.Or o -> o.parts().forEach(p -> collectOperationRefs(p, refs));
        case Expr.Not n -> collectOperationRefs(n.inner(), refs);
        case Expr.Binary b ->
        {
            collectOperationRefs(b.left(), refs);
            collectOperationRefs(b.right(), refs);
        }
        case Expr.Lit lit ->
        {
            if (lit.kind() == Expr.LitKind.LIST)
            {
                @SuppressWarnings("unchecked")
                List<Expr> items = (List<Expr>) lit.value();
                items.forEach(i -> collectOperationRefs(i, refs));
            }
        }
        case Expr.Ref r ->
        {
            if (r.name().startsWith("$"))
            {
                refs.add(r.name());
            }
        }
        case Expr.Call c ->
        {
            c.args().forEach(a -> collectOperationRefs(a, refs));
            c.kwargs().values().forEach(k -> collectOperationRefs(k, refs));
        }
        }
    }


    /**
     * The {@code Match_Datasets} checks decidable from the expression alone (all armed, all
     * measured zero over both populations — see each kind): per flag reference, {@code _matched_}
     * under an inner join (D88e) or with no usable defining entry / in value position
     * ({@link StageAErrorKind#MATCHED_FLAG_INVALID}); per dotted operand, a qualifier naming no
     * entry ({@link StageAErrorKind#DOTTED_REF_UNDECLARED} — the value-read sibling of that same
     * dangling-qualifier arm; under a {@code Child: true} entry the parent domains are declared,
     * P-14, {@link #declaredDomainQualifier}); and the D62 unqualified-merged-column heuristic
     * (observe-only by ruling).
     */
    private void checkMatchDatasets(java.util.Collection<Expr> roots)
    {
        List<MatchDataset> matches = rule.getMatchDatasets();
        checkMatchedFlags(roots, matches);
        // ⛔ Before the early return, not after: a rule with NO Match_Datasets at all and a dotted
        // operand is the *typical* shape of the authoring error this check exists for.
        checkDottedRefs(roots, matches);
        // Its own call, not a tail of checkDottedRefs: that check returns early when the Check
        // has no dotted operand, and CG0043's shape (bare Check, dotted output) is exactly that.
        checkDottedOutputVariables(matches == null ? List.of() : matches, roots);
        if (matches == null || matches.isEmpty())
        {
            return;
        }
        // (the OD-6 gap lint, checkAggregatesOverRepeatedRows, runs once from check() over the
        // Check roots AND the bindings — not here, which would report a shared operand twice)
        // ⭐ Phase 6b (D110g(iii) — the ambiguity load-error D88b routed to the binding model):
        // the merged view keys its parts' lookups BY NAME (EvaluationContext.joins), so a rule
        // declaring two entries under one Name silently reads only the surviving entry — with the
        // 5b-J `_matched_` flag now one more reader of the survivor. Armed: 0 duplicates across
        // the authored corpus (4 349 rule files, measured 2026-09-16).
        Set<String> seenNames = new HashSet<>();
        for (MatchDataset match : matches)
        {
            String dupName = match.getName();
            if (dupName != null && !dupName.isEmpty() && !seenNames.add(dupName))
            {
                find(StageAErrorKind.DUPLICATE_MATCH_DATASET_NAME,
                        "two Match_Datasets entries share the Name '" + dupName
                                + "'; the join lookup is name-keyed, so only the LAST entry"
                                + " would take effect — merge the entries or rename one");
            }
        }
        for (MatchDataset match : matches)
        {
            checkFilter(match);
            String name = match.getName();
            if (name == null || name.isEmpty()
                    || !name.equals(name.toUpperCase(java.util.Locale.ROOT)) || name.contains("-")
                    || name.contains("*"))
            {
                continue;
            }
            for (String ref : referencedNames)
            {
                if (ref.length() > name.length() && ref.startsWith(name) && !ref.contains(".")
                        && !ref.contains("$"))
                {
                    find(StageAErrorKind.MERGED_COLUMN_UNQUALIFIED,
                            "'" + ref + "' looks like an "
                                    + "unqualified reference to a column of matched dataset '"
                                    + name + "' (D62: a merged column is always qualified)");
                }
            }
        }
    }


    /**
     * {@link StageAErrorKind#AGGREGATE_OVER_REPEATED_ROWS} (observe-only, T2 review lane 3): on a
     * rule whose merged view can repeat a record's row ({@link #repeatingEntry}), a counting
     * operator ({@code GroupReadTable.REAL_ROW_OPERATORS}) whose operands include a {@code $}
     * reference the classifier cannot see through (its binding reads a qualified column, a dynamic
     * read or a pattern — a binding over unqualified primary columns is counted once per record
     * since {@code PLAN-bugfix-engine-define} AG, T4 (ii)), a {@code ${…}} splice or a {@code *} /
     * {@code **} pattern — the operands OD-6 cannot judge primary-only, so the operator counts
     * merged rows. A call carrying {@code domain=} reads another dataset and is not judged; its
     * operands are not this view's. One finding per (operator, operand) over all of {@code roots} —
     * the Check roots, the Precondition and the bindings in one call — so an operand read in both a
     * binding and the Check is reported once ({@code PLAN-merge-followups} item 4).
     */
    private void checkAggregatesOverRepeatedRows(java.util.Collection<Expr> roots)
    {
        String repeating = repeatingEntry(rule.getMatchDatasets());
        if (repeating == null)
        {
            return;
        }
        Set<String> reported = new LinkedHashSet<>();
        java.util.function.Function<String, @Nullable Expr> bindingOf = id ->
        {
            CompiledBinding bound = rule.compiledBinding(id);
            return bound == null ? null : bound.expression();
        };
        for (Expr root : roots)
        {
            collectAggregatesOverRepeatedRows(root, null, reported, bindingOf);
        }
        for (String finding : reported)
        {
            find(StageAErrorKind.AGGREGATE_OVER_REPEATED_ROWS, finding + ", and " + repeating
                    + " can repeat a record's row: the operator counts every merged row, not each"
                    + " record once (OD-6 cannot judge the operand; observe-only)");
        }
    }


    /**
     * Walks {@code e}; {@code operator} is the innermost enclosing counting operator, else
     * {@code null}.
     */
    private static void collectAggregatesOverRepeatedRows(Expr e, @Nullable String operator,
            Set<String> out, java.util.function.Function<String, @Nullable Expr> bindingOf)
    {
        switch (e)
        {
        case Expr.Ref r ->
        {
            String name = r.name();
            if (operator != null && name.startsWith("$"))
            {
                // PLAN-bugfix-engine-define AG (T4 (ii)): a binding whose expression reads only
                // unqualified primary columns is classified by RealRowAggregates at evaluation
                // (counted once per record), so only a binding the walk cannot see through — a
                // qualified column, a dynamic read, a pattern — stays reported
                if (!net.cumba.corej.core.expr.eval.RealRowAggregates.readsOnlyPrimaryColumns(r,
                        bindingOf))
                {
                    out.add(operator + "(…) reads " + name);
                }
            }
            else if (operator != null && (name.contains("*") || name.contains("${")))
            {
                out.add(operator + "(…) reads " + name);
            }
        }
        case Expr.Lit lit ->
        {
            if (lit.kind() == Expr.LitKind.LIST && lit.value() instanceof List<?> items)
            {
                for (Object item : items)
                {
                    if (item instanceof Expr x)
                    {
                        collectAggregatesOverRepeatedRows(x, operator, out, bindingOf);
                    }
                }
            }
        }
        case Expr.Call c ->
        {
            if (c.kwargs().containsKey("domain"))
            {
                return; // another dataset's operands
            }
            String inner = net.cumba.corej.core.exec.GroupReadTable.REAL_ROW_OPERATORS
                    .contains(c.name()) ? c.name() : operator;
            c.args().forEach(a -> collectAggregatesOverRepeatedRows(a, inner, out, bindingOf));
            c.kwargs().values()
                    .forEach(v -> collectAggregatesOverRepeatedRows(v, inner, out, bindingOf));
        }
        case Expr.Binary b ->
        {
            collectAggregatesOverRepeatedRows(b.left(), operator, out, bindingOf);
            collectAggregatesOverRepeatedRows(b.right(), operator, out, bindingOf);
        }
        case Expr.And a -> a.parts()
                .forEach(p -> collectAggregatesOverRepeatedRows(p, operator, out, bindingOf));
        case Expr.Or o -> o.parts()
                .forEach(p -> collectAggregatesOverRepeatedRows(p, operator, out, bindingOf));
        case Expr.Not n -> collectAggregatesOverRepeatedRows(n.inner(), operator, out, bindingOf);
        }
    }


    /**
     * The first entry whose merge can give a record several rows — a {@code Child: true} parent,
     * the forward {@code RELREC} entry, or a keyed entry whose {@code Cardinality} lets the partner
     * repeat ({@code 1:n} / {@code n:m}, or none authored: {@code null} means {@code n:m}) — named
     * for the message, or {@code null}. A {@code SUPP} pivot never repeats a record and is no
     * entry.
     */
    private static @Nullable String repeatingEntry(@Nullable List<MatchDataset> matches)
    {
        if (matches == null)
        {
            return null;
        }
        for (MatchDataset md : matches)
        {
            if (md == null || md.getName() == null)
            {
                continue;
            }
            if (Boolean.TRUE.equals(md.getChild()))
            {
                return "the Child entry " + md.getName();
            }
            if (net.cumba.corej.core.exec.RelrecEntries.isForwardEntry(md))
            {
                return "the RELREC entry";
            }
            if (net.cumba.corej.core.exec.MergedEvaluation.servedAsKeyedPart(md))
            {
                net.cumba.datatable.merge.Cardinality cardinality;
                try
                {
                    cardinality = md.cardinality();
                }
                catch (IllegalArgumentException ex)
                {
                    continue; // an unknown spelling is the loader's error, not this lint's
                }
                if (cardinality == null || !cardinality.rightUnique())
                {
                    return "the keyed entry " + md.getName() + " ("
                            + (cardinality == null ? "n:m" : cardinality.text()) + ")";
                }
            }
        }
        return null;
    }


    /**
     * The {@code Filter} checks of phase 5b-J (spec §3.3 / §9), per {@code Match_Datasets} entry: a
     * filter on an entry the engine cannot pre-filter, unparseable filter text or a wildcard
     * reference ({@link StageAErrorKind#FILTER_INVALID}), and any reference that is not a plain
     * right-side column — dotted, {@code $}, {@code _matched_}
     * ({@link StageAErrorKind#FILTER_LEFT_REFERENCE}). Column <em>resolvability</em> is stage B's
     * (D89 — it needs the joined dataset's inventory); everything here is decidable from the rule
     * text alone.
     */
    private void checkFilter(MatchDataset match)
    {
        String text = match.getFilter();
        if (text == null || text.isBlank())
        {
            return;
        }
        String name = String.valueOf(match.getName());
        if (Boolean.TRUE.equals(match.getChild()) || "RELREC".equalsIgnoreCase(name)
                || match.getKeys() == null || match.getKeys().isEmpty())
        {
            find(StageAErrorKind.FILTER_INVALID, "the Filter on Match_Datasets entry " + name
                    + " can never be applied: filters need a plain keyed join (no Child: true, "
                    + "no RELREC, non-empty Keys)");
            return;
        }
        Expr parsed;
        try
        {
            parsed = match.filterExpr();
        }
        catch (ExpressionException ex)
        {
            find(StageAErrorKind.FILTER_INVALID, "the Filter on Match_Datasets entry " + name
                    + " does not parse: " + ex.getMessage());
            return;
        }
        if (parsed != null)
        {
            checkFilterRefs(parsed, name);
        }
    }


    /** The reference-kind walk of {@link #checkFilter}, per spec §3.3's right-side-only choice. */
    private void checkFilterRefs(Expr e, String entryName)
    {
        switch (e)
        {
        case Expr.And a -> a.parts().forEach(p -> checkFilterRefs(p, entryName));
        case Expr.Or o -> o.parts().forEach(p -> checkFilterRefs(p, entryName));
        case Expr.Not n -> checkFilterRefs(n.inner(), entryName);
        case Expr.Binary b ->
        {
            checkFilterRefs(b.left(), entryName);
            checkFilterRefs(b.right(), entryName);
        }
        case Expr.Lit lit ->
        {
            if (lit.kind() == Expr.LitKind.LIST && lit.value() instanceof List<?> items)
            {
                for (Object item : items)
                {
                    if (item instanceof Expr inner)
                    {
                        checkFilterRefs(inner, entryName);
                    }
                }
            }
        }
        case Expr.Ref r ->
        {
            switch (r.kind())
            {
            case DOTTED_REF, OPERATION_REF, MATCHED_FLAG -> find(
                    StageAErrorKind.FILTER_LEFT_REFERENCE,
                    filterLeftReference(entryName, r.name()));
            case WILDCARD_COLUMN -> find(StageAErrorKind.FILTER_INVALID,
                    "the Filter on Match_Datasets entry " + entryName + " references the "
                            + "wildcard '" + r.name() + "' — filters are never specialised, so "
                            + "wildcards cannot resolve there");
            case COLUMN, BUILTIN ->
            {
                // plain right-side column (stage B checks resolvability, D89); builtins read
                // the joined dataset's own facts and are legitimate
            }
            }
        }
        case Expr.Call c ->
        {
            if ("colref".equals(c.name()) && c.args().size() == 1)
            {
                checkWrittenColrefInFilter(c.args().get(0), entryName);
            }
            if (JoinedRowFold.isQuantifier(c.name()) || JoinedRowFold.JOINED.equals(c.name()))
            {
                // PLAN-cg0218-transition-day-precision P4: a filter runs on the entry's own rows
                // before the join, where there are no joined rows to quantify over
                find(StageAErrorKind.FILTER_INVALID,
                        "the Filter on Match_Datasets entry " + entryName + " calls " + c.name()
                                + "(…) — a filter is evaluated on " + entryName
                                + "'s OWN rows before the join, so there are no joined rows"
                                + " to quantify over");
            }
            c.args().forEach(a -> checkFilterRefs(a, entryName));
            c.kwargs().values().forEach(a -> checkFilterRefs(a, entryName));
        }
        }
    }


    /**
     * The {@link StageAErrorKind#FILTER_LEFT_REFERENCE} sentence — shared with the loader's seam
     * pass, which files it for a {@code $} reference in the Filter of a rule stage A does not walk
     * (W1a fold, R5 review A-L2: {@code MatchFilter.mask} evaluates with no variables, so a
     * {@code $} there would read missing silently).
     *
     * @param entryName
     *            the {@code Match_Datasets} entry
     * @param reference
     *            the reference as written
     * @return the message
     */
    public static String filterLeftReference(String entryName, String reference)
    {
        return "the Filter on Match_Datasets entry " + entryName + " references '" + reference
                + "' — a filter is evaluated on " + entryName
                + "'s OWN rows before the join and may only reference its plain "
                + "columns (spec §3.3: a left-side reference would be a correlated sub-join)";
    }


    /**
     * {@code PLAN-dynamic-column-functions} review round 3: a WRITTEN dotted {@code colref} name in
     * a Filter ({@code colref("DM.SEX")}, or such a member of a list literal) is the same left-side
     * reference as the authored {@code DM.SEX} — the filter runs on the entry's own rows before the
     * join, where no other dataset is joined — so it is the same {@code FILTER_LEFT_REFERENCE} load
     * error rather than a silent all-rows-out default. A computed name is only known per row and
     * stays out.
     */
    private void checkWrittenColrefInFilter(Expr arg, String entryName)
    {
        List<?> items = arg instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST
                && lit.value() instanceof List<?> members ? members : List.of(arg);
        for (Object item : items)
        {
            if (item instanceof Expr.Lit name && name.kind() == Expr.LitKind.STRING
                    && String.valueOf(name.value()).indexOf('.') > 0)
            {
                find(StageAErrorKind.FILTER_LEFT_REFERENCE,
                        "the Filter on Match_Datasets entry " + entryName + " references '"
                                + name.value() + "' through colref — a filter is evaluated on "
                                + entryName + "'s OWN rows before the join and may only reference"
                                + " its plain columns (spec §3.3: a left-side reference would be a"
                                + " correlated sub-join)");
            }
        }
    }


    /**
     * The join-match-flag checks of phase 5b-J (spec §3.3, D88/D88e), per {@code _matched_}
     * reference: value position, no defining entry, a keyless entry, an inner join, or the
     * {@code --} template a {@code Child: true} entry names its own child dataset by. Under a
     * {@code Child} entry a parent domain's flag ({@code AE._matched_}) is served by the merged
     * view's parent part, which keeps every record (P-14, {@code PLAN-merged-evaluation-table} W4).
     * A flag whose qualifier matches no entry is silently deferred when any entry name is still a
     * template ({@code --} / {@code *} / {@code ${} / {@code &}) — this checker also runs at
     * package load, before specialisation binds those names, and the specialised per-dataset pass
     * re-checks with concrete names. ⚠ The qualifier is resolved by {@link #entryFor}, which also
     * matches an instance of a {@code --} template ({@code SUPPAE._matched_} names a {@code SUPP--}
     * entry): a {@code Child: true} entry keeps its template name through specialisation, so an
     * exact comparison let {@code SUPPAE._matched_} slip past the Child arm at both passes and read
     * a SUPPAE self-join at run time (the Stage-A hole of {@code
     * PLAN-hashed-join-arm-absent-columns} §2b, closed 2026-09-25).
     */
    private void checkMatchedFlags(java.util.Collection<Expr> roots,
            @Nullable List<MatchDataset> matches)
    {
        Set<String> flags = new LinkedHashSet<>();
        Set<String> misused = new LinkedHashSet<>();
        for (Expr root : roots)
        {
            collectMatchedFlags(root, true, flags, misused);
        }
        for (String flag : misused)
        {
            find(StageAErrorKind.MATCHED_FLAG_INVALID,
                    flag + " is a boolean condition, not a " + "value (D88b: `not " + flag
                            + "` needs no comparison) — it may only stand "
                            + "where a boolean is expected (bare, or under and/or/not)");
        }
        if (flags.isEmpty())
        {
            return;
        }
        List<MatchDataset> entries = matches == null ? List.of() : matches;
        boolean templates = anyTemplateEntryName(matches);
        for (String flag : flags)
        {
            String qualifier = flag.substring(0, flag.indexOf('.'));
            MatchDataset entry = entryFor(qualifier, entries);
            noteQualifierCase(flag, qualifier, entry);
            if (entry == null)
            {
                if (!templates && !declaredDomainQualifier(qualifier, entries))
                {
                    find(StageAErrorKind.MATCHED_FLAG_INVALID,
                            flag + " references no " + "Match_Datasets entry named " + qualifier
                                    + " — the flag is defined only by a declared join (spec §3.3)");
                }
                continue;
            }
            if (Boolean.TRUE.equals(entry.getChild()))
            {
                if (childSelfTemplate(entry))
                {
                    find(StageAErrorKind.MATCHED_FLAG_INVALID, flag + " names the Child: true"
                            + " entry " + entry.getName() + " by its own template — that is the"
                            + " child dataset, not a parent; a parent's flag is <D>._matched_ of"
                            + " its domain (P-14)");
                }
                continue; // a parent domain's flag: served, and left by construction (P-14)
            }
            // W5 (P-14): a forward RELREC entry's own flag is "the record has any relationship",
            // served by the merged view; like a keyed flag it is constant-true under inner (D88e)
            if (!net.cumba.corej.core.exec.RelrecEntries.isForwardEntry(entry)
                    && (entry.getKeys() == null || entry.getKeys().isEmpty()))
            {
                find(StageAErrorKind.MATCHED_FLAG_INVALID, flag + " names an entry with no Keys "
                        + "— without join keys there is nothing to match");
                continue;
            }
            String joinType = entry.getJoinType();
            if (joinType == null || "inner".equalsIgnoreCase(joinType))
            {
                find(StageAErrorKind.MATCHED_FLAG_INNER_JOIN,
                        flag + " with an inner join is "
                                + "constant-true (D88e): inner drops the unmatched rows — declare "
                                + "Join_Type: \"left\" on the " + qualifier + " entry");
            }
        }
    }


    /**
     * The {@code Match_Datasets} entry a qualifier names: the entry whose {@code Name} equals it,
     * else an entry whose {@code --} template it instantiates ({@code SUPPAE} names
     * {@code SUPP--}). ⭐ ONE resolution, shared by {@link #checkMatchedFlags} and
     * {@link #checkDottedRefs} — a second copy is how the two qualifier checks would drift apart.
     * The template arm exists because a {@code Child: true} entry keeps its template name through
     * specialisation ({@code RuleSpecialiser} leaves a Child name for the per-row pointer, and
     * {@code DatasetIdentity.resolveWildcard} binds it only at run time), so an exact comparison
     * alone found no entry for {@code SUPPAE._matched_} at either pass, deferred it as unbound, and
     * let it read a SUPPAE self-join at run time (closed 2026-09-25,
     * {@code PLAN-hashed-join-arm-absent-columns} §3 follow-up 2). An exact match wins over a
     * template match.
     *
     * @param qualifier
     *            the dotted operand's qualifier — the text before the first {@code .}
     * @param entries
     *            the rule's {@code Match_Datasets}, never {@code null}
     *
     * @return the entry, or {@code null} when none is named
     */
    private static @Nullable MatchDataset entryFor(String qualifier, List<MatchDataset> entries)
    {
        // ⭐ W3d of PLAN-merged-evaluation-table: ONE resolution for every qualifier surface
        // (MatchDataset.declaredFor — Stage A, the template expansion, the D-SRC gate): the
        // Name ignoring letter case (P-19 / MET #6), else a -- template instance; the case-only
        // spelling is the naming lint's (QUALIFIER_CASE, noteQualifierCase).
        return MatchDataset.declaredFor(entries, qualifier);
    }


    /**
     * The naming lint (W3d, P-19): {@code ref}'s qualifier names {@code entry} by letter case only
     * ({@code j.S} against {@code Name: J}) — an observe-only
     * {@link StageAErrorKind#QUALIFIER_CASE} finding. A template entry name ({@code SUPP--}) is
     * instantiated, not compared.
     *
     * @param ref
     *            the reference as written (for the message)
     * @param qualifier
     *            its qualifier
     * @param entry
     *            the entry {@link #entryFor} resolved, or {@code null}
     */
    private void noteQualifierCase(String ref, String qualifier, @Nullable MatchDataset entry)
    {
        String name = entry == null ? null : entry.getName();
        if (name != null && !name.contains("--") && !qualifier.equals(name)
                && qualifier.equalsIgnoreCase(name))
        {
            find(StageAErrorKind.QUALIFIER_CASE, ref + " spells the qualifier " + qualifier
                    + " where the Match_Datasets entry is named " + name
                    + " — a dataset name is matched ignoring case (MET #6), upper case expected:"
                    + " write " + name + "." + ref.substring(ref.indexOf('.') + 1));
        }
    }


    /**
     * Whether {@code qualifier} is an instance of the {@code --} template {@code name}: the same
     * text before and after the {@code --}, with a non-empty domain in its place — exactly the
     * shape {@code DatasetIdentity.resolveWildcard} produces ({@code SUPP--} → {@code SUPPAE}). A
     * name with no {@code --} is not a template of anything.
     *
     * @param name
     *            an entry name, possibly {@code null}
     * @param qualifier
     *            the concrete qualifier
     *
     * @return whether the qualifier instantiates the template
     */
    static boolean instantiatesTemplate(@Nullable String name, String qualifier)
    {
        return MatchDataset.instantiatesTemplate(name, qualifier);
    }


    /**
     * Whether any {@code Match_Datasets} entry name is <b>still a template</b> — {@code null},
     * {@code --}, {@code *}, {@code ${} or {@code &}. This checker also runs at <b>package load,
     * pre-specialisation</b>, where such a name is not yet the dataset it will bind to, so a
     * qualifier that matches nothing may simply be matching a name that does not exist yet; the
     * specialised per-dataset pass re-checks with concrete names. ⭐ ONE mechanism, shared by {@link
     * #checkMatchedFlags} and {@link #checkDottedRefs} — the two qualifier checks must defer on
     * exactly the same rules, and a second copy of this predicate is how they would drift apart.
     *
     * @param matches the rule's {@code Match_Datasets}, possibly {@code null}
     *
     * @return {@code true} when at least one entry name is not yet concrete
     */
    private static boolean anyTemplateEntryName(@Nullable List<MatchDataset> matches)
    {
        return matches != null && matches.stream()
                .anyMatch(m -> m.getName() == null || m.getName().contains("--")
                        || m.getName().contains("*") || m.getName().contains("${")
                        || m.getName().contains("&"));
    }


    /**
     * The <b>value-read</b> sibling of {@link #checkMatchedFlags}' dangling-qualifier arm: a plain
     * {@code DOTTED_REF} operand whose qualifier names no {@code Match_Datasets} entry
     * ({@link StageAErrorKind#DOTTED_REF_UNDECLARED}). Checked over the Check levels and the
     * {@code Bindings} expressions; a {@code Filter} is {@link #checkFilterRefs}' ground, which
     * rejects a dotted reference there outright, so it is deliberately not re-judged here.
     *
     * <p>
     * ⭐ Why this is validation and not an evaluation concern: {@code RuleRunner}'s
     * {@code lookup == null} state has <b>two structurally different causes</b> that one
     * {@code null} conflates — a DECLARED join whose dataset is absent from the run (legitimate; it
     * takes the rule-expected default, {@code ExprCompiler.dottedNotSuppliedDefault}) and a
     * qualifier that was never declared (an authoring error). For the second, no join is ever
     * built, so the operand reads its type default on every row and the check can never fire: a
     * silent {@code PASS} for a rule that never ran. Separating the causes here is what lets the
     * evaluation default stay right for the first (§9c of
     * {@code plans/done/PLAN-null-free-value-channel.md}).
     * </p>
     *
     * <p>
     * ⛔⛔ <b>Only a VALUE read is judged.</b> A dotted name standing as the argument of an
     * exists-family presence call ({@code var_exists(DM.ARM)}) is a pure metadata question,
     * resolved against the named dataset's own inventory with <b>no join and no
     * {@code Match_Datasets} entry required</b> — {@code StudyRuleClassifier} and
     * {@code AbsentDatasetSkip} both have machinery built for exactly that shape. ⚠ The
     * generalisation is not complete: the authoritative name-vs-value signal is a parameter
     * declared {@link ExprType.Primitive#COLUMN_REFERENCE} (which, per §1.2, does <em>not</em>
     * dereference), and binding arguments to parameters here would duplicate {@code ExprCompiler}'s
     * {@code namePosition} analysis. The exists family is the only name-position shape a dotted
     * operand takes in either measured population; any further name-position call is a REPORTED
     * gap, not a handled case.
     * </p>
     *
     * <p>
     * ⚠ A <b>templated</b> dotted name cannot reach this check at all, and that is a property of
     * the classifier rather than an exclusion here: {@code OperandClassifier.isWildcard} is tested
     * <em>first</em>, so any token containing {@code *}, {@code --}, {@code ${} or an ADaM capture
     * letter is a {@code WILDCARD_COLUMN}, and {@code DOTTED}'s own pattern ({@code
     * ^[A-Z][A-Z0-9]*\.[A-Z][A-Z0-9_]*$}) admits no {@code &} either. {@code ADSL.PH${*}SDT} is
     * therefore never a {@code DOTTED_REF}. The template deferral this method does apply is for the
     * other side — a concrete qualifier against an entry name that is not concrete yet.
     * </p>
     *
     * <p>
     * ⭐ Under a {@code Child: true} entry ({@code PLAN-merged-evaluation-table} W4, MQ1, P-14) the
     * parent domains are declared qualifiers: the merged view serves {@code AE.AESMIE} from the
     * parent part of the rows whose {@code RDOMAIN} is {@code AE}. The entry's own {@code Name}
     * labels it, and a qualifier no entry names is a parent domain too ({@link
     * #declaredDomainQualifier} — the data's {@code RDOMAIN} set is unknown here; under a forward
     * RELREC entry (W5) likewise a related domain). The one qualifier a Child entry does not
     * declare is its own {@code --} template ({@code SUPP--.QVAL} / {@code SUPPAE.QVAL}: the child
     * dataset itself) — judged as undeclared. A typo in a parent read is the corpus existence
     * census's to catch ({@code ChildParentExistenceCensusTest}).
     * </p>
     */
    private void checkDottedRefs(java.util.Collection<Expr> roots,
            @Nullable List<MatchDataset> matches)
    {
        Set<String> dotted = new LinkedHashSet<>();
        Set<String> qualifiedWildcards = new LinkedHashSet<>();
        for (Expr root : roots)
        {
            collectDottedRefs(root, dotted, qualifiedWildcards);
        }
        collectBindingDottedRefs(dotted, qualifiedWildcards);
        // PLAN-dynamic-column-functions §2.3 / §3.1 (H2): a colref / find_vars name whose
        // qualifier is statically known (a literal, or a literal prefix) — judged exactly like the
        // authored DS.X (UNIFORMITY): by the undeclared arm (observe-only) and, since QNU N26, by
        // the Child arm (armed) — it used to skip the Child arm, so colref("AE.AESMIE") on a
        // Child: true entry loaded clean and read the not-supplied default on every row.
        // ⭐ PLAN-dynamic-column-corpus-respelling §6.2 (LOW-1): a $-binding handed to colref /
        // find_vars is followed into the expression it holds, so `$p: concat("ADSL.P", …)` read
        // as find_vars($p) is judged exactly as find_vars(concat("ADSL.P", …)) is.
        Map<String, Expr> bound = boundExpressions();
        Set<String> dynamic = new LinkedHashSet<>();
        for (Expr root : roots)
        {
            collectDynamicNames(root, bound, dynamic);
        }
        List<CompiledBinding> compiledBindings = rule.getCompiledBindings();
        if (compiledBindings != null)
        {
            compiledBindings.forEach(b -> collectDynamicNames(b.expression(), bound, dynamic));
        }
        List<MatchDataset> entries = matches == null ? List.of() : matches;
        // ⭐ A WILDCARD_COLUMN operand with a JUDGEABLE qualifier (non-empty, no `${`, no `&`:
        // `AE.**SMIE`, `AE.${X}`, `SUPP--.QVAL`, even `*.X`) is judged by the Child arm, and —
        // since QNU N27 — by the undeclared arm too when its qualifier is CONCRETE. It is not a
        // DOTTED_REF, so the dotted-reference walk below does not see it; but ExprCompiler
        // compiles it to a per-row dotted plan that reads
        // through the joined lookup, and with no lookup built for a Child entry that read is the
        // not-supplied default on every row — SILENT (measured 2026-09-25: `AE.**SMIE != "Y"` on
        // a Child entry EXECUTED and fired every row; `"Y" in AE.**SMIE` EXECUTED with none).
        // Only the `${*}` list-operand shape (`X in AE.AES${*}`) is loud at run time
        // (ValueResolver's SubstitutionException) — and it is judged here all the same.
        boolean templates = anyTemplateEntryName(matches);
        for (String ref : qualifiedWildcards)
        {
            String qualifier = ref.substring(0, ref.indexOf('.'));
            MatchDataset entry = entryFor(qualifier, entries);
            noteQualifierCase(ref, qualifier, entry);
            if (entry != null && Boolean.TRUE.equals(entry.getChild()))
            {
                if (childSelfTemplate(entry))
                {
                    find(StageAErrorKind.DOTTED_REF_UNDECLARED, childSelfMessage(ref, entry));
                }
            }
            else if (net.cumba.corej.core.exec.RelrecEntries.isForwardEntry(entry))
            {
                find(StageAErrorKind.DOTTED_REF_RELREC_ENTRY, relrecEntryMessage(ref, qualifier));
            }
            else if (entry == null && !templates && isConcreteQualifier(qualifier)
                    && !declaredDomainQualifier(qualifier, entries))
            {
                // QNU N27: a qualified TEMPLATE operand (DM.${V}, ADSL.X${*}, AE.**TERM) reads
                // through the join of its CONCRETE qualifier exactly as DM.X does, so an
                // undeclared one is the same authoring error — judged by the same observe-only
                // kind. A `--` / `*` qualifier is resolved later (ExprPrefixResolver) and is not
                // judged here: SUPP--.QVAL against an entry SUPPAE is declared.
                find(StageAErrorKind.DOTTED_REF_UNDECLARED, ref + " references no Match_Datasets"
                        + " entry named " + qualifier + " — a qualified template reads a column"
                        + " of a DECLARED join only; undeclared, no join is ever built for "
                        + qualifier + ", so the operand reads the not-supplied default on every"
                        + " row (or a ${*} list operand fails at run time)");
            }
        }
        if (dotted.isEmpty() && dynamic.isEmpty())
        {
            return;
        }
        for (String name : dynamic)
        {
            String qualifier = name.substring(0, name.indexOf('.'));
            MatchDataset entry = entryFor(qualifier, entries);
            noteQualifierCase(name, qualifier, entry);
            if (entry != null && Boolean.TRUE.equals(entry.getChild()))
            {
                if (childSelfTemplate(entry))
                {
                    find(StageAErrorKind.DOTTED_REF_UNDECLARED, childSelfMessage(
                            "the column name " + name + " (a colref / find_vars argument)", entry));
                }
                continue;
            }
            if (net.cumba.corej.core.exec.RelrecEntries.isForwardEntry(entry))
            {
                find(StageAErrorKind.DOTTED_REF_RELREC_ENTRY, relrecEntryMessage(
                        "the column name " + name + " (a colref / find_vars argument)", qualifier));
                continue;
            }
            if (templates || entry != null || declaredDomainQualifier(qualifier, entries))
            {
                continue;
            }
            find(StageAErrorKind.DOTTED_REF_UNDECLARED,
                    "the column name " + name + " (a colref / find_vars argument) references no"
                            + " Match_Datasets entry named " + qualifier + " — undeclared, no join"
                            + " is ever built for " + qualifier + ", so the name reads the"
                            + " not-supplied default on every row, exactly as an authored "
                            + qualifier + ".<column> would");
        }
        for (String ref : dotted)
        {
            String qualifier = ref.substring(0, ref.indexOf('.'));
            MatchDataset entry = entryFor(qualifier, entries);
            noteQualifierCase(ref, qualifier, entry);
            if (entry != null)
            {
                // W4 (P-14): a Child entry's parent read is served by the merged view; only its
                // own -- template (the child dataset itself) is no parent.
                if (Boolean.TRUE.equals(entry.getChild()) && childSelfTemplate(entry))
                {
                    find(StageAErrorKind.DOTTED_REF_UNDECLARED, childSelfMessage(ref, entry));
                }
                // W5 (§3.6.5): the forward RELREC entry carries no columns of its own — armed
                else if (net.cumba.corej.core.exec.RelrecEntries.isForwardEntry(entry))
                {
                    find(StageAErrorKind.DOTTED_REF_RELREC_ENTRY,
                            relrecEntryMessage(ref, qualifier));
                }
                continue;
            }
            if (templates || declaredDomainQualifier(qualifier, entries))
            {
                continue; // a name not concrete yet, or a Child parent / RELREC related domain
            }
            find(StageAErrorKind.DOTTED_REF_UNDECLARED,
                    ref + " references no Match_Datasets entry named " + qualifier
                            + " — a dotted reference reads a column of a DECLARED join only (spec"
                            + " §3.3); undeclared, no join is ever built for " + qualifier + ", so"
                            + " the operand reads its type default on every row and the check can"
                            + " never fire");
        }
    }


    /**
     * P-14 for {@code Child: true} entries ({@code PLAN-merged-evaluation-table} W4, MQ1) and for
     * the forward RELREC entry (W5, §3.6): a concrete qualifier no entry names is declared when the
     * rule carries a {@code Child} entry — it is a parent domain, which the data's {@code RDOMAIN}
     * decides per row — or a forward RELREC entry — it is a related domain, which the study's
     * RELREC names; this checker cannot know either set. A {@code SUPP} / {@code SQ} dataset is
     * never a parent nor a related domain and stays undeclared.
     *
     * @param qualifier
     *            the qualifier as written
     * @param entries
     *            the rule's {@code Match_Datasets}
     * @return whether the qualifier is a declared Child parent domain or RELREC related domain
     */
    static boolean declaredDomainQualifier(String qualifier, List<MatchDataset> entries)
    {
        String upper = qualifier.toUpperCase(java.util.Locale.ROOT);
        return isConcreteQualifier(qualifier) && !upper.startsWith("SUPP")
                && !upper.startsWith("SQ")
                && (net.cumba.corej.core.exec.ChildEntries.hasChildEntry(entries)
                        || net.cumba.corej.core.exec.RelrecEntries.hasForwardEntry(entries));
    }


    /**
     * The message of {@link StageAErrorKind#DOTTED_REF_RELREC_ENTRY}: {@code what} reads the
     * forward RELREC entry itself, which carries no columns in the one-table model (W5, §3.6.5).
     */
    private static String relrecEntryMessage(String what, String qualifier)
    {
        return what + " reads the forward RELREC entry " + qualifier + " itself, which carries no"
                + " columns of its own: a related record's column is read qualified with its"
                + " domain (PC.PCRFTDTC, CM.CMTRT), guarded by <D>._matched_ where the domain may be"
                + " absent — the per-row RELREC.<column> / RELREC.**<suffix> alias has no single"
                + " answer on a cross-product row (PLAN-merged-evaluation-table W5, MET #17)";
    }


    /**
     * Whether a {@code Child: true} entry is named by a {@code --} template ({@code SUPP--}): its
     * name, and every instance of it, is the child dataset itself — never one of its parents.
     */
    private static boolean childSelfTemplate(MatchDataset entry)
    {
        return entry.getName() != null && entry.getName().contains("--");
    }


    private static String childSelfMessage(String what, MatchDataset entry)
    {
        return what + " names the Child: true entry " + entry.getName() + " by its own template —"
                + " that is the child dataset itself, not a parent: a Child entry declares its"
                + " PARENT domains (P-14, read as <D>.<column>), so no join serves it and it"
                + " reads the not-supplied default on every row";
    }


    /**
     * Whether a wildcard operand name carries a qualifier this checker can judge — the ONE
     * predicate for every surface of the Child arm ({@link #judgeableQualifier}).
     * {@code AE.**SMIE}, {@code AE.${X}} and {@code SUPP--.QVAL} / {@code SUPP--.**X} are judged
     * (the last two because a {@code --} qualifier names its own Child entry exactly, and
     * {@code ExprPrefixResolver} later rewrites it to {@code SUPPAE.QVAL} — a silent not-supplied
     * default on a Child entry, review round 2 M1); {@code ${DS}.X} and {@code &DOM&.X} are not.
     *
     * @param name
     *            the operand name
     *
     * @return whether the text before the first {@code .} is a judgeable qualifier
     */
    private static boolean hasJudgeableQualifier(String name)
    {
        int dot = name.indexOf('.');
        return dot > 0 && judgeableQualifier(name.substring(0, dot));
    }


    /**
     * The one rule, for a Check operand, a {@code Bindings} expression and an
     * {@code Output_Variables} entry alike: a qualifier is judged unless it is itself a
     * {@code ${...}} substitution or an {@code &TOKEN&} — those are bound at run time / expansion
     * and are judged nowhere: on a Child entry the substituted read is silent (the not-supplied
     * default on every row), an accepted gap with zero carriers (review round 2, L6).
     *
     * @param qualifier
     *            the text before the first {@code .}, non-empty
     *
     * @return whether the Child arm judges it
     */
    private static boolean judgeableQualifier(String qualifier)
    {
        return !qualifier.isEmpty() && !qualifier.contains("${") && !qualifier.contains("&");
    }


    /** A qualifier that names one dataset as written — no {@code --}, {@code *}, token. */
    private static boolean isConcreteQualifier(String qualifier)
    {
        return qualifier.matches("[A-Za-z][A-Za-z0-9_]*");
    }


    /**
     * The {@code Outcome.Output_Variables} half of the Child arm ({@code
     * PLAN-hashed-join-arm-absent-columns} review round 1, M2): a dotted output naming a
     * {@code Child: true} entry is refused at load like a dotted operand. Without this,
     * {@code CDISC-CG0043} with {@code Output_Variables: [AE.AESMIE]} loaded clean and
     * {@code RuleRunner}'s violation builder silently dropped the column — no lookup, no value, no
     * message. The authored list is read with its {@code !X} exclusions applied, so an excluded
     * name is not judged. A {@code ${...}} or {@code &TOKEN&} <b>qualifier</b> is bound at run time
     * / expansion and is judged nowhere — silent at run time (the not-supplied default), an
     * accepted gap ({@link #judgeableQualifier}); a judgeable qualifier before such a suffix
     * ({@code AE.${X}}, {@code AE.**TERM}, {@code SUPP--.QVAL}) is judged.
     *
     * @param entries
     *            the rule's {@code Match_Datasets}, never {@code null}
     */
    private void checkDottedOutputVariables(List<MatchDataset> entries,
            java.util.Collection<Expr> roots)
    {
        Outcome outcome = rule.getOutcome();
        boolean templates = anyTemplateEntryName(entries);
        Boolean variableDomain = null;
        for (String name : OutputVariableToken
                .applyExclusions(outcome == null ? null : outcome.getOutputVariables()))
        {
            int dot = name.indexOf('.');
            if (dot <= 0)
            {
                continue;
            }
            String qualifier = name.substring(0, dot);
            if (!judgeableQualifier(qualifier))
            {
                continue; // a ${…} / &TOKEN& qualifier: judged nowhere, silent at run time (L6)
            }
            MatchDataset entry = entryFor(qualifier, entries);
            noteQualifierCase(name, qualifier, entry);
            if (entry != null && Boolean.TRUE.equals(entry.getChild()))
            {
                if (childSelfTemplate(entry))
                {
                    find(StageAErrorKind.DOTTED_REF_UNDECLARED,
                            childSelfMessage("Output_Variables entry " + name, entry));
                }
                continue;
            }
            if (net.cumba.corej.core.exec.RelrecEntries.isForwardEntry(entry))
            {
                find(StageAErrorKind.DOTTED_REF_RELREC_ENTRY,
                        relrecEntryMessage("Output_Variables entry " + name, qualifier));
                continue;
            }
            if (entry != null || templates || !isConcreteQualifier(qualifier)
                    || declaredDomainQualifier(qualifier, entries))
            {
                continue; // declared (ignoring case, P-19; a Child parent / RELREC domain, P-14)
            }
            if (variableDomain == null)
            {
                variableDomain = evaluatesPerVariable(roots);
            }
            if (!variableDomain)
            {
                // QNU N17: the Check side files DOTTED_REF_UNDECLARED for a dotted read of an
                // undeclared dataset, the output side filed nothing — and at run time the entry
                // is omitted from every finding (RuleRunner.extractOutputValues: no join, no
                // value). Same observe-only kind, same reason. ⚠ A rule evaluated per VARIABLE is
                // exempt: there the runner reports the dotted entry as its own identifier (Fix
                // #18's `<DOMAIN>.<KEY>=<VALUE>` filter form; no shipped rule carries one since
                // CDISC-AD0640–0645 dropped their `AE.<X>` entries, T2 r1), so nothing is omitted.
                find(StageAErrorKind.DOTTED_REF_UNDECLARED, "Output_Variables entry " + name
                        + " references no Match_Datasets entry named " + qualifier
                        + " — a dotted output reads a column of a DECLARED join only; undeclared,"
                        + " no join is ever built for " + qualifier + ", so the entry is silently"
                        + " omitted from every finding");
            }
        }
    }


    /**
     * Whether the rule's Check levels evaluate per VARIABLE ({@code DomainScan}'s cursor, joined
     * over the levels as {@code RuleRunner.buildLevelPlans} joins them) — the domain in which
     * {@code RuleRunner.extractOutputValues} reports an undeclared dotted output as its own
     * identifier rather than omitting it.
     */
    private boolean evaluatesPerVariable(java.util.Collection<Expr> roots)
    {
        net.cumba.corej.core.expr.eval.Domain domain = null;
        net.cumba.corej.core.expr.eval.BindingDomains kinds = net.cumba.corej.core.expr.eval.BindingDomains
                .forRule(rule);
        for (Expr root : roots)
        {
            net.cumba.corej.core.expr.eval.Domain level = net.cumba.corej.core.expr.eval.DomainScan
                    .infer(root, kinds);
            domain = domain == null ? level : domain.join(level);
        }
        return net.cumba.corej.core.expr.eval.Domain.VARIABLE.equals(domain);
    }


    /**
     * Adds the dotted references of the rule's compiled bindings to {@code dotted}
     * ({@code PLAN-binding-expressions} R26: a compiled binding's dotted references are qualifiers
     * like the Check's own).
     *
     * @param dotted
     *            the accumulating set of dotted operand names
     */
    private void collectBindingDottedRefs(Set<String> dotted, Set<String> qualifiedWildcards)
    {
        // PLAN-binding-expressions R26: a compiled binding's dotted references are qualifiers
        // like the Check's own.
        List<CompiledBinding> compiled = rule.getCompiledBindings();
        if (compiled != null)
        {
            for (CompiledBinding binding : compiled)
            {
                collectDottedRefs(binding.expression(), dotted, qualifiedWildcards);
            }
        }
    }


    /**
     * Collects every {@link net.cumba.corej.core.expr.OperandKind#DOTTED_REF} reference of
     * {@code e} into {@code dotted}. Deliberately the same walk shape as
     * {@link #collectMatchedFlags}, minus its boolean-position tracking — a value read has no
     * position rule.
     *
     * @param e
     *            the expression to walk
     * @param dotted
     *            the accumulating set of dotted operand names
     */
    private static void collectDottedRefs(Expr e, Set<String> dotted, Set<String> wildcards)
    {
        switch (e)
        {
        case Expr.And a -> a.parts().forEach(p -> collectDottedRefs(p, dotted, wildcards));
        case Expr.Or o -> o.parts().forEach(p -> collectDottedRefs(p, dotted, wildcards));
        case Expr.Not n -> collectDottedRefs(n.inner(), dotted, wildcards);
        case Expr.Binary b ->
        {
            collectDottedRefs(b.left(), dotted, wildcards);
            collectDottedRefs(b.right(), dotted, wildcards);
        }
        case Expr.Lit lit ->
        {
            if (lit.kind() == Expr.LitKind.LIST && lit.value() instanceof List<?> items)
            {
                for (Object item : items)
                {
                    if (item instanceof Expr inner)
                    {
                        collectDottedRefs(inner, dotted, wildcards);
                    }
                }
            }
        }
        case Expr.Ref r ->
        {
            if (r.kind() == net.cumba.corej.core.expr.OperandKind.DOTTED_REF)
            {
                dotted.add(r.name());
            }
            else if (r.kind() == net.cumba.corej.core.expr.OperandKind.WILDCARD_COLUMN
                    && hasJudgeableQualifier(r.name()))
            {
                wildcards.add(r.name());
            }
        }
        case Expr.Call c ->
        {
            // ⛔⛔ An exists-family presence call is a NAME read, not a value read, and a dotted
            // name there is LEGITIMATE WITHOUT ANY Match_Datasets ENTRY — measured, not reasoned:
            // three of this repo's own tests pin exactly that shape, two of them with the reason
            // written out (StudyRuleClassifier: "presence of a named dataset's column is a pure
            // metadata question"; AbsentDatasetSkipTest's F2 case: "a rule that reads the split
            // domain ONLY through a dotted Check reference (no Match_Datasets) is runnable too —
            // the dotted var_exists unions"). No join is built for it and none is needed, so the
            // undeclared-qualifier reasoning does not apply. BroadcastFold.isExistsCall is the
            // single shared source for that shape — ⛔ do not re-spell it here.
            if (BroadcastFold.isExistsCall(c))
            {
                // `return`, not `break`: an arrow-form switch statement admits no break, and this
                // walk is per-node, so returning skips exactly this call's subtree.
                return;
            }
            c.args().forEach(a -> collectDottedRefs(a, dotted, wildcards));
            c.kwargs().values().forEach(a -> collectDottedRefs(a, dotted, wildcards));
        }
        }
    }


    /**
     * The statically-qualified names a {@code colref} / {@code find_vars} call is handed — a string
     * literal argument, or the leading string literal of a {@code concat(…)} argument (a literal
     * prefix, {@code concat("ADSL.AP", …)}) — whose text carries a judgeable qualifier before its
     * first {@code .}. A {@code find_vars} entry that is a whole-entry {@code /regex/} is never
     * split ({@code ScopeVariableEntry.parse}: a regex contains dots by construction), so it names
     * no qualifier here. A computed qualifier cannot be judged and is not collected.
     *
     * <p>
     * A {@code $}-binding argument is followed into the expression it holds ({@code bound}, name →
     * expression; {@link BindingInliner#boundExpression}), so the bound and the inline spelling are
     * judged alike ({@code PLAN-binding-substitutability} G1). ⚠ The exists family is deliberately
     * not collected, bound or inline: a presence probe reads the named dataset's own inventory with
     * no join ({@link #checkDottedRefs}' name-read exemption), so neither the undeclared nor the
     * Child arm applies to {@code var_exists(<name>)}.
     * </p>
     */
    private static void collectDynamicNames(Expr e, Map<String, Expr> bound, Set<String> out)
    {
        switch (e)
        {
        case Expr.And a -> a.parts().forEach(p -> collectDynamicNames(p, bound, out));
        case Expr.Or o -> o.parts().forEach(p -> collectDynamicNames(p, bound, out));
        case Expr.Not n -> collectDynamicNames(n.inner(), bound, out);
        case Expr.Binary b ->
        {
            collectDynamicNames(b.left(), bound, out);
            collectDynamicNames(b.right(), bound, out);
        }
        case Expr.Lit lit ->
        {
            if (lit.kind() == Expr.LitKind.LIST && lit.value() instanceof List<?> items)
            {
                for (Object item : items)
                {
                    if (item instanceof Expr inner)
                    {
                        collectDynamicNames(inner, bound, out);
                    }
                }
            }
        }
        case Expr.Ref _ ->
        {
            // a reference names no dynamic column
        }
        case Expr.Call c ->
        {
            boolean findVars = "find_vars".equals(c.name());
            if (("colref".equals(c.name()) || findVars) && c.args().size() == 1)
            {
                String text = staticNameText(
                        BindingInliner.boundExpression(c.args().get(0), bound));
                if (text != null && !(findVars && text.startsWith("/")))
                {
                    int dot = text.indexOf('.');
                    if (dot > 0 && text.substring(0, dot).matches("[A-Za-z][A-Za-z0-9_]*"))
                    {
                        out.add(text);
                    }
                }
            }
            c.args().forEach(a -> collectDynamicNames(a, bound, out));
            c.kwargs().values().forEach(a -> collectDynamicNames(a, bound, out));
        }
        }
    }


    /** A string literal's text, or the leading string literal of a {@code concat(…)}. */
    private static @Nullable String staticNameText(Expr arg)
    {
        if (arg instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING)
        {
            return String.valueOf(lit.value());
        }
        if (arg instanceof Expr.Call c && "concat".equals(c.name()) && !c.args().isEmpty()
                && c.args().get(0) instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING)
        {
            return String.valueOf(lit.value());
        }
        return null;
    }


    /**
     * Collects every {@link net.cumba.corej.core.expr.OperandKind#MATCHED_FLAG} reference of
     * {@code e} into {@code flags}, and those standing outside boolean position (anything but
     * bare-at-root or under {@code and}/{@code or}/{@code not}) additionally into {@code misused}.
     */
    private static void collectMatchedFlags(Expr e, boolean boolPosition, Set<String> flags,
            Set<String> misused)
    {
        switch (e)
        {
        case Expr.And a -> a.parts().forEach(p -> collectMatchedFlags(p, true, flags, misused));
        case Expr.Or o -> o.parts().forEach(p -> collectMatchedFlags(p, true, flags, misused));
        case Expr.Not n -> collectMatchedFlags(n.inner(), true, flags, misused);
        case Expr.Binary b ->
        {
            collectMatchedFlags(b.left(), false, flags, misused);
            collectMatchedFlags(b.right(), false, flags, misused);
        }
        case Expr.Lit lit ->
        {
            if (lit.kind() == Expr.LitKind.LIST && lit.value() instanceof List<?> items)
            {
                for (Object item : items)
                {
                    if (item instanceof Expr inner)
                    {
                        collectMatchedFlags(inner, false, flags, misused);
                    }
                }
            }
        }
        case Expr.Ref r ->
        {
            if (r.kind() == net.cumba.corej.core.expr.OperandKind.MATCHED_FLAG)
            {
                flags.add(r.name());
                if (!boolPosition)
                {
                    misused.add(r.name());
                }
            }
        }
        case Expr.Call c ->
        {
            // joined(<condition>) takes a boolean by declaration (PLAN-cg0218 P1): its argument
            // is a boolean position, so `any(joined(J._matched_ and …))` is the bare flag
            boolean condition = JoinedRowFold.JOINED.equals(c.name());
            c.args().forEach(a -> collectMatchedFlags(a, condition, flags, misused));
            // CJ-2 C3 (D88b): a keyword that takes a condition — a grouped aggregate's filter=,
            // or any parameter declared BOOLEAN — is a boolean position too
            c.kwargs().forEach((key, a) -> collectMatchedFlags(a, isBooleanKeyword(c.name(), key),
                    flags, misused));
        }
        }
    }


    /**
     * C3: whether keyword {@code key} of call {@code fn} takes a condition — the grouped
     * aggregates' {@code filter=} (compiled as a row condition), or a parameter the registry
     * declares {@link Primitive#BOOLEAN}.
     */
    private static boolean isBooleanKeyword(String fn, String key)
    {
        if (net.cumba.corej.core.exec.GroupedAggregate.FILTER_PARAMETER.equals(key))
        {
            return true;
        }
        FunctionDescriptor d = FunctionRegistry.descriptor(fn);
        Parameter p = d == null ? null : d.parameter(key);
        return p != null && p.type() == Primitive.BOOLEAN;
    }


    private static boolean isCurrentVariableName(Expr e)
    {
        return (e instanceof Expr.Ref ref && "variable_name".equals(ref.name()))
                || (e instanceof Expr.Call c && "varname".equals(c.name()) && c.args().isEmpty()
                        && c.kwargs().isEmpty());
    }

}
