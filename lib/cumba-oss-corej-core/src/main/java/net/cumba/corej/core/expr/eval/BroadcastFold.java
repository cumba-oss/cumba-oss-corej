package net.cumba.corej.core.expr.eval;

import java.util.List;
import java.util.Set;

import net.cumba.corej.core.exec.BindingValue;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.GroupReadTable;
import net.cumba.corej.core.exec.VariableMetadataResult;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import org.jspecify.annotations.Nullable;

/**
 * Three-valued (Kleene) native fold of a boolean {@link Expr} at dataset level — the native
 * successor of the retired {@code CheckConditionOptimizer.partialEvaluateDataset} +
 * {@code simplify} pass (see {@code plans/done/PLAN-native-runtime-guard-residual.md}).
 *
 * <p>
 * A leaf is evaluated once via {@link NativeExprEvaluator#evaluateBroadcast} when it is
 * <b>dataset-constant</b> — an {@code exists}/{@code not_exists} presence fact, a comparison of
 * dataset facts ({@code ds_*} accessors, {@code record_count()}, literals, {@code $}-operation
 * results that are runtime-scalar), or a bare {@code $}-boolean verdict. A leaf carrying a runtime
 * per-row {@link Vector} (a per-row binding) or — unless {@code allowVariableMetadata} — a
 * {@link VariableMetadataResult} (per-variable values) is {@link Verdict#UNKNOWN}, exactly where
 * the removed legacy leaf classifier classified the leaf ROW / VARIABLE and the legacy fold left it
 * undecided.
 * </p>
 *
 * <p>
 * &#9888;&#9888; <b>The absent-column fold is a DATASET-LEVEL fold for every operator — D111,
 * 2026-09-17.</b> A leaf all of whose column reads bind at dataset level, at least one by
 * <b>absence</b> ({@link #bindColumnLevel}: an absent column is a dataset-level constant, D34
 * #3/#4), evaluates once and folds — {@code foldLeaf}'s {@code absentColumnLeafLevel} arm. The
 * verdict is not per-operator: the compiled program folds the absent read to all-missing (EC-43)
 * and the operator computes its own polarity, so a negative leaf such as {@code --OCCUR != "N"}
 * folds {@link Verdict#TRUE} (one dataset-level finding) while {@code X == "A"} folds
 * {@link Verdict#FALSE}. Two superseded shapes of this arm, kept for archaeology: pre-EC-43 the
 * fold made every such leaf uniformly FALSE (Fix #40); from EC-43 until D111 only
 * {@code empty}/{@code is_missing} short-circuited (the D38 allowlist) and every other leaf fell
 * through to the row path, so an absent column reported <b>per row</b> exactly like a
 * present-but-all-blank one — that reporting equivalence was EC-43's contract, and <b>D111
 * knowingly retires it</b>: absence is a schema fact decidable before a row is read, blankness a
 * data fact that needs the rows (the epistemic split of D111), and the per-dataset report is the
 * corpus' gate-plus-sister-rule idiom collapsed into the engine (D111a). A present-but-all-blank
 * column still reports per row; the specs {@code EC43-not-equal-absent-operator} /
 * {@code EC43-absent-equals-blank-control} pin the pair (1 dataset finding vs 2 row findings).
 * </p>
 *
 * <p>
 * The combinators are exact Kleene logic, mirroring the legacy {@code simplify} collapse rules:
 * {@code all[…, FALSE, …] → FALSE}, all-TRUE → TRUE, {@code any[…, TRUE, …] → TRUE}, all-FALSE →
 * FALSE, {@code not} flips, anything containing an undecided part stays UNKNOWN. The fold therefore
 * decides exactly when the legacy fold decides, with the same verdict.
 * {@code library_dataset_*}/{@code define_dataset_*} operands outside Dataset Metadata Check —
 * formerly the one documented exception (the legacy fold compared them against the empty string) —
 * are now a LOAD ERROR ({@code RulePackageLoader.validateDatasetProviderOperands}, user decision
 * 2026-06-12); such refs staying UNKNOWN here is defense-in-depth for synthetic expressions only.
 * </p>
 *
 * <p>
 * This class is also the single home of the broadcast <b>shape</b> predicates shared with
 * {@code RulePackageLoader.isBroadcastVerdictExpr} (load-time flagging) and of the runtime
 * {@code $}-operand safety walk previously private to {@code RuleRunner}, so the load-time flag,
 * the runtime guard, and the fold can never drift apart.
 * </p>
 *
 * <p>
 * ⭐ <b>Phase 5 (typed-expression plan) measured this fold against the STATIC level of the typed
 * tree</b> ({@code exec.LevelInstrument} compares them at both {@code RuleRunner} fold sites) and
 * the runtime probes here are <b>load-bearing, not redundant with the static level</b> — each
 * decides cases the typed level cannot: {@code providersAvailable} (provider presence is a runtime
 * fact the D7 SKIPPED contract depends on), {@code operationRefsSafe} and its mirror image (a
 * {@code $}-binding's materialised kind is dataset-dependent — a cross-dataset operation over an
 * absent domain degenerates to a scalar the static binding level calls per-row/group), and the
 * Kleene combinators (a decided operand's <em>value</em> short-circuits around row-level operands,
 * which no static level predicts — measured: every such decision was {@code FALSE}, where the fold
 * and the row path are observationally identical). The one deliberate fold-vs-level disagreement
 * phase 5 measured — EC-43's absent-column fall-through — was <b>closed by D111</b> (phase 7): the
 * absent-column leaf now folds through the same bind-time level classification the typed walk reads
 * ({@link #bindColumnLevel}), so that population reports {@code AGREE_DECIDED}.
 * </p>
 */
public final class BroadcastFold
{

    /** Three-valued fold verdict. */
    public enum Verdict
    {
        /** Decided: the condition holds for the dataset (one dataset-level violation). */
        TRUE,
        /** Decided: the condition does not hold (no violations). */
        FALSE,
        /** Not dataset-decidable — continue with the regular (row / per-variable) dispatch. */
        UNKNOWN
    }

    private BroadcastFold()
    {
    }


    /**
     * Folds {@code expr} against the runtime context. {@code allowVariableMetadata} permits
     * {@link VariableMetadataResult}-valued {@code $}-refs to count as constants — only valid on
     * the per-variable loop, which projects them onto the column cursor.
     */
    public static Verdict fold(Expr expr, EvaluationContext ctx, boolean allowVariableMetadata)
    {
        return fold(expr, ctx, allowVariableMetadata, false);
    }


    /**
     * Folds {@code expr} against the runtime context, optionally <b>absent-blind</b>
     * ({@code PLAN-message-folded-corpus-alignment} P4, row 4): with {@code absentBlind} the D111
     * arm of {@link #foldLeaf} is skipped — a leaf dataset-level only by an absent column answers
     * {@link Verdict#UNKNOWN} and goes to the row path, where the absent column reads as its type
     * default (D34 #3/#4, D43) — while dataset-constant leaves (presence facts, dataset facts,
     * runtime-scalar {@code $}-comparisons) still decide. The runner folds a rule without
     * {@code Outcome.Message_Folded} absent-blind (Q6: the absent-column fold is opt-in), and
     * re-folds an opted-in rule's TRUE absent-blind to learn whether an absent column decided it
     * (then the finding reports under {@code Message_Folded}, else under {@code Message}).
     *
     * @param expr
     *            the boolean expression
     * @param ctx
     *            the runtime context
     * @param allowVariableMetadata
     *            whether {@link VariableMetadataResult}-valued {@code $}-refs count as constants
     * @param absentBlind
     *            whether the absent-column arm is disabled
     * @return the verdict
     */
    public static Verdict fold(Expr expr, EvaluationContext ctx, boolean allowVariableMetadata,
            boolean absentBlind)
    {
        return fold(expr, ctx, allowVariableMetadata, absentBlind, null);
    }


    /**
     * {@link #fold(Expr, EvaluationContext, boolean, boolean)} with the <b>single-value arm</b>
     * ({@code PLAN-feature-engine-language} EL2, {@code PECF D11} "later step"; owner EL2-Q1 (a) /
     * EL2-Q2 (a)): with {@code singleValueKeep} non-null a leaf whose every column is present and
     * {@code SINGLE_VALUE} on the evaluation table ({@code ColumnContent}: every cell equal to row
     * 0's under value equality — {@code ""} is not a missing, {@code .A} is not {@code ._}),
     * absent, a dataset fact or a literal — with at least one single-valued column — evaluates
     * ONCE, on row 0, as the D111 absent arm does. Never decided by it: a 0-row table (C5), a
     * dotted or a SUPP-qualifier column (R5), a column named in {@code Keep_Row_Findings} (D9,
     * {@code singleValueKeep}), any call the level walk declines (grouped / whole-column / cursor /
     * metadata / foreign reads, EL2-pre). Only the runner's Check fold passes it (both data arms
     * on); the Precondition fold and the blind callers do not (EL2-P5, EL2-P3).
     *
     * @param expr
     *            the boolean expression
     * @param ctx
     *            the runtime context
     * @param allowVariableMetadata
     *            whether {@link VariableMetadataResult}-valued {@code $}-refs count as constants
     * @param absentBlind
     *            whether the absent-column arm is disabled
     * @param singleValueKeep
     *            the resolved {@code Keep_Row_Findings} names with the single-value arm on, or
     *            {@code null} for the arm off
     * @return the verdict
     */
    public static Verdict fold(Expr expr, EvaluationContext ctx, boolean allowVariableMetadata,
            boolean absentBlind, @Nullable Set<String> singleValueKeep)
    {
        return switch (expr)
        {
        case Expr.And a -> foldAnd(a.parts(), ctx, allowVariableMetadata, absentBlind,
                singleValueKeep);
        case Expr.Or o -> foldOr(o.parts(), ctx, allowVariableMetadata, absentBlind,
                singleValueKeep);
        case Expr.Not n -> negate(
                fold(n.inner(), ctx, allowVariableMetadata, absentBlind, singleValueKeep));
        default -> foldLeaf(expr, ctx, allowVariableMetadata, absentBlind, singleValueKeep);
        };
    }


    private static Verdict foldAnd(List<Expr> parts, EvaluationContext ctx,
            boolean allowVariableMetadata, boolean absentBlind,
            @Nullable Set<String> singleValueKeep)
    {
        boolean unknown = false;
        for (Expr p : parts)
        {
            Verdict v = fold(p, ctx, allowVariableMetadata, absentBlind, singleValueKeep);
            if (v == Verdict.FALSE)
            {
                return Verdict.FALSE; // all[…, FALSE, …] → FALSE, regardless of undecided parts
            }
            unknown |= v == Verdict.UNKNOWN;
        }
        return unknown ? Verdict.UNKNOWN : Verdict.TRUE; // empty all[] is vacuously TRUE
    }


    private static Verdict foldOr(List<Expr> parts, EvaluationContext ctx,
            boolean allowVariableMetadata, boolean absentBlind,
            @Nullable Set<String> singleValueKeep)
    {
        boolean unknown = false;
        for (Expr p : parts)
        {
            Verdict v = fold(p, ctx, allowVariableMetadata, absentBlind, singleValueKeep);
            if (v == Verdict.TRUE)
            {
                return Verdict.TRUE; // any[…, TRUE, …] → TRUE, regardless of undecided parts
            }
            unknown |= v == Verdict.UNKNOWN;
        }
        return unknown ? Verdict.UNKNOWN : Verdict.FALSE; // empty any[] is FALSE
    }


    private static Verdict negate(Verdict v)
    {
        return switch (v)
        {
        case TRUE -> Verdict.FALSE;
        case FALSE -> Verdict.TRUE;
        case UNKNOWN -> Verdict.UNKNOWN;
        };
    }


    private static Verdict foldLeaf(Expr leaf, EvaluationContext ctx, boolean allowVariableMetadata,
            boolean absentBlind, @Nullable Set<String> singleValueKeep)
    {
        if (isDatasetConstantLeaf(leaf, ctx, allowVariableMetadata)
                && NativeExprEvaluator.isSupported(leaf))
        {
            return NativeExprEvaluator.evaluateBroadcast(leaf, ctx) ? Verdict.TRUE : Verdict.FALSE;
        }
        if (!absentBlind)
        {
            Verdict absentKeys = absentKeyUniqueSet(leaf, ctx);
            if (absentKeys != Verdict.UNKNOWN)
            {
                return absentKeys;
            }
        }
        if (!absentBlind && absentColumnLeafLevel(leaf, ctx) == AbsentLeafLevel.DATASET_WITH_ABSENT
                && NativeExprEvaluator.isSupported(leaf))
        {
            // D111 / D39 / D39a — the absent-column dataset-level fold, by the LEVEL CALCULUS.
            // Every column this leaf reads binds at dataset level (bindColumnLevel: an absent
            // column is a dataset-level constant per D34 #3/#4; a context scalar is a dataset
            // fact), at least one of them by ABSENCE, and every other operand is a literal or a
            // runtime-scalar $-ref — so the leaf's verdict is row-independent and evaluates once.
            // The compiled program folds the absent read to ALL_MISSING (EC-43) and the operator
            // computes its own polarity, exactly as the row path would on every row; what changes
            // is REPORTING: one dataset-level finding instead of one per row.
            //
            // This deliberately breaks EC-43's absent == present-but-all-blank REPORTING
            // equivalence (the verdicts still agree): D111 rules the difference epistemic, not
            // semantic — absence is a schema fact decidable before a row is read, blankness is a
            // data fact that needs the rows. A present-but-all-blank column never reaches this
            // arm (bindColumnLevel says ROW) and keeps reporting per row. The former shape of
            // this arm — a D38 allowlist short-circuiting only `empty`/`is_missing` — is retired:
            // the level classification decides for every operator, which is D39a's "the mechanism
            // is the level calculus, not a special fold rule".
            return NativeExprEvaluator.evaluateBroadcast(leaf, ctx) ? Verdict.TRUE : Verdict.FALSE;
        }
        if (singleValueKeep != null && !absentBlind
                && absentColumnLeafLevel(leaf, ctx,
                        singleValueKeep) == AbsentLeafLevel.DATASET_WITH_SINGLE_VALUE
                && NativeExprEvaluator.isSupported(leaf))
        {
            // EL2 — the single-value arm: every column the leaf reads is a dataset fact, absent or
            // SINGLE_VALUE on this table, so row 0 answers for every row; the verdict is the row
            // path's on every row, evaluated once
            return NativeExprEvaluator.evaluateBroadcast(leaf, ctx) ? Verdict.TRUE : Verdict.FALSE;
        }
        return Verdict.UNKNOWN;
    }


    /**
     * ⭐ {@code is_unique_set([…])} whose EVERY key member is an absent column — written, or spliced
     * from a dataset-level {@code $} name list (an empty splice contributes none): an absent column
     * is a constant column of its default (TR §E, D34 #3/#4), so every row carries the one key and
     * the verdict is a dataset fact — unique exactly when the dataset holds at most one row.
     * Decided here, once, at dataset level (PACK J J-b, TAKEN by precedent: a declared
     * {@code Message_Folded} that never folds at run time is a silent guard), so {@code FDA-SD1117}
     * / {@code PMDA-SD1117} / {@code PMDA-SD1152} report one folded finding on a dataset without
     * their key columns instead of one per record. (The D111 arm would answer a WRITTEN absent
     * member alike — its one-row broadcast still groups the whole table through
     * {@code IndexHelper}, so row 0 answers for every row: measured 2026-11-02,
     * {@code is_unique_set([NOSUCH])} broadcasts {@code false} on a three-row table, the stale
     * claim here was "its one synthetic row is always unique"; review A MED-1 — but the level
     * calculus does not classify a spliced {@code $} name list as absent, so this arm decides both,
     * once, without evaluating.) Declined (UNKNOWN) for any keyword argument (a discarding
     * {@code keep_missings} takes the blank-keyed rows out of the question), a member that is
     * present or not a plain / spliced name, and a splice that does not hold names.
     */
    private static Verdict absentKeyUniqueSet(Expr leaf, EvaluationContext ctx)
    {
        if (!(leaf instanceof Expr.Call c) || !"is_unique_set".equals(c.name())
                || c.args().size() != 1 || !c.kwargs().isEmpty()
                || !(c.args().get(0) instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.LIST
                || !(lit.value() instanceof List<?> items) || items.isEmpty())
        {
            return Verdict.UNKNOWN;
        }
        for (Object item : items)
        {
            if (!absentKeyMember(item, ctx))
            {
                return Verdict.UNKNOWN;
            }
        }
        return ctx.rowCount() <= 1 ? Verdict.TRUE : Verdict.FALSE;
    }


    /** Whether a key member of {@link #absentKeyUniqueSet} names only absent columns. */
    private static boolean absentKeyMember(Object item, EvaluationContext ctx)
    {
        if (!(item instanceof Expr.Ref ref))
        {
            return false;
        }
        if (ref.kind() == OperandKind.COLUMN || ref.kind() == OperandKind.DOTTED_REF)
        {
            return bindColumnLevel(ref.name(), ctx) == BindColumnLevel.DATASET_ABSENT;
        }
        if (ref.kind() != OperandKind.OPERATION_REF || readsVariableCursor(ctx, ref.name()))
        {
            return false;
        }
        if (!(ctx.resolveVariable(ref.name()) instanceof List<?> names))
        {
            return false;
        }
        for (Object name : names)
        {
            if (!(name instanceof String column)
                    || bindColumnLevel(column, ctx) != BindColumnLevel.DATASET_ABSENT)
            {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------
    // D111 / D39a — the absent-column dataset-level leaf, classified by the
    // same bind-time level calculus the typed walk uses (bindColumnLevel).
    // ------------------------------------------------------------------

    /**
     * The D39a level class of one leaf's operand tree; see {@link #absentColumnLeafLevel}.
     * Package-private since {@code PLAN-message-folded-corpus-alignment} (row 4): read by
     * {@link EmptyColumnCollapse} (P3) and {@link FoldCapability} (P5), never written.
     */
    enum AbsentLeafLevel
    {
        /** Some operand is row/variable-level (or an unclassifiable shape) — not foldable here. */
        ROW,
        /** All operands are dataset-level facts, but none by absence — left to the other arms. */
        DATASET,
        /**
         * All operands are dataset-level facts and at least one is an ABSENT column
         * ({@link BindColumnLevel#DATASET_ABSENT}) — the D39 population; the leaf folds.
         */
        DATASET_WITH_ABSENT,
        /**
         * All operands are dataset-level facts, absent columns or literals, and at least one is a
         * PRESENT column that is {@code SINGLE_VALUE} on the evaluation table — read only with the
         * single-value arm on ({@code PLAN-feature-engine-language} EL2); the leaf folds on row 0.
         */
        DATASET_WITH_SINGLE_VALUE
    }

    /**
     * Classifies {@code e}'s operand tree for the D39a absent-column fold: dataset-level iff every
     * column reference binds at dataset level ({@link #bindColumnLevel} — absent, or a context
     * scalar), every {@code $}-reference materialised as a runtime scalar, and every call is a pure
     * value function / predicate of such operands.
     *
     * <p>
     * The call cascade mirrors {@link DomainScan}'s: the families that read the table or the cursor
     * rather than their operands — the exists family, broadcast column predicates, whole-column
     * verdicts, library gates, metadata accessors, {@code vlm_*}, the varname-anchored calls,
     * {@code value()}/{@code varname()}, and inline operations — decline
     * ({@link AbsentLeafLevel#ROW}), leaving them to the arms that own them. Everything else is,
     * per {@code DomainScan.call}'s fall-through, the join of its operands.
     * </p>
     *
     * <p>
     * ⚠ {@code DATASET} (dataset-level with <b>no</b> absence) deliberately does NOT fold in
     * {@code foldLeaf}: D111 rules exactly the absent-column population, and the shapes the fold
     * historically declines (the {@code UNSUPPORTED_SHAPE} instrument class) stay declined.
     * </p>
     */
    static AbsentLeafLevel absentColumnLeafLevel(Expr e, EvaluationContext ctx)
    {
        return absentColumnLeafLevel(e, ctx, null);
    }


    /**
     * {@link #absentColumnLeafLevel(Expr, EvaluationContext)} with the single-value column level
     * (EL2): {@code singleValueKeep} non-null classifies a present {@code SINGLE_VALUE} column not
     * named in it as {@link AbsentLeafLevel#DATASET_WITH_SINGLE_VALUE}; {@code null} keeps every
     * present column {@code ROW}, so the readers of the absent level (the collapse, the load-time
     * judge) keep their meaning.
     */
    static AbsentLeafLevel absentColumnLeafLevel(Expr e, EvaluationContext ctx,
            @Nullable Set<String> singleValueKeep)
    {
        return switch (e)
        {
        case Expr.Lit lit -> lit.kind() == Expr.LitKind.LIST ? listLevel(lit, ctx, singleValueKeep)
                : AbsentLeafLevel.DATASET;
        case Expr.Ref r -> refLevel(r, ctx, singleValueKeep);
        case Expr.Binary b -> joinLevels(absentColumnLeafLevel(b.left(), ctx, singleValueKeep),
                absentColumnLeafLevel(b.right(), ctx, singleValueKeep));
        case Expr.Call c -> callLevel(c, ctx, singleValueKeep);
        // combinators are fold()'s business at leaf top level; nested in operand position
        // they are not a shape this classification claims to understand.
        default -> AbsentLeafLevel.ROW;
        };
    }


    private static AbsentLeafLevel listLevel(Expr.Lit lit, EvaluationContext ctx,
            @Nullable Set<String> singleValueKeep)
    {
        // Parser-produced LIST literals hold Exprs; a synthetic literal may hold anything else —
        // classify only what is provably understood and decline the rest (ROW = "not foldable
        // here"), never cast blind: this walk runs on arbitrary runtime expressions.
        if (!(lit.value() instanceof List<?> items))
        {
            return AbsentLeafLevel.ROW;
        }
        AbsentLeafLevel level = AbsentLeafLevel.DATASET;
        for (Object item : items)
        {
            if (!(item instanceof Expr itemExpr))
            {
                return AbsentLeafLevel.ROW;
            }
            level = joinLevels(level, absentColumnLeafLevel(itemExpr, ctx, singleValueKeep));
        }
        return level;
    }


    private static AbsentLeafLevel refLevel(Expr.Ref r, EvaluationContext ctx,
            @Nullable Set<String> singleValueKeep)
    {
        return switch (r.kind())
        {
        // N24 (PLAN-merged-evaluation-table W3a): a dotted reference is classified by the same
        // primitive — an absent column of a served join is an absent column of the merged schema.
        case COLUMN, DOTTED_REF -> switch (bindColumnLevel(r.name(), ctx))
        {
        case ROW -> r.kind() == OperandKind.COLUMN
                && isSingleValueColumn(r.name(), ctx, singleValueKeep)
                        ? AbsentLeafLevel.DATASET_WITH_SINGLE_VALUE
                        : AbsentLeafLevel.ROW;
        case DATASET_CONTEXT_SCALAR -> AbsentLeafLevel.DATASET;
        case DATASET_ABSENT -> AbsentLeafLevel.DATASET_WITH_ABSENT;
        };
        case WILDCARD_COLUMN ->
        {
            // D77b: an unresolved `--` name reaching the evaluator is a specialisation failure and
            // errors loudly (the retired missing-column fold asserted the same); a `*` capture
            // passes through and stays row/variable-level.
            ExprCompiler.resolveDomainPrefix(r.name(), ctx);
            yield AbsentLeafLevel.ROW;
        }
        // Mirrors operationRefsSafe's materialised-kind probe: only a runtime scalar is a
        // dataset fact; per-row / VariableMetadataResult refs decline.
        case OPERATION_REF ->
        {
            if (readsVariableCursor(ctx, r.name()))
            {
                yield AbsentLeafLevel.ROW; // one value per VARIABLE: never a dataset fact
            }
            Object v = ctx.resolveVariable(r.name());
            yield v instanceof String || v instanceof Number || v instanceof Boolean
                    ? AbsentLeafLevel.DATASET
                    : AbsentLeafLevel.ROW;
        }
        default -> AbsentLeafLevel.ROW;
        };
    }


    /**
     * EL2: whether the bare name {@code name} is a column PRESENT in the evaluation table (never a
     * SUPP qualifier, which binds per record through the pivot — R5; never a dotted name, the
     * caller's) that is {@code SINGLE_VALUE} there, on a table with at least one row (C5), and not
     * named in {@code Keep_Row_Findings} (D9); {@code false} with the arm off.
     */
    private static boolean isSingleValueColumn(String name, EvaluationContext ctx,
            @Nullable Set<String> singleValueKeep)
    {
        if (singleValueKeep == null || ctx.rowCount() <= 0)
        {
            return false;
        }
        int idx = ctx.getTable().getMetaData().getColumnIndex(name);
        if (idx < 0 || singleValueKeep.stream().anyMatch(name::equalsIgnoreCase))
        {
            return false;
        }
        net.cumba.datatable.ColumnContent content = ctx.getTable().getColumnContent(idx);
        return content != null && content
                .uniformity() == net.cumba.datatable.ColumnContent.Uniformity.SINGLE_VALUE;
    }


    private static AbsentLeafLevel callLevel(Expr.Call c, EvaluationContext ctx,
            @Nullable Set<String> singleValueKeep)
    {
        String name = c.name();
        if (singleValueKeep != null && !isOperandPure(c))
        {
            // EL2: under the single-value arm only a call whose answer is a function of its
            // operands joins their levels — a compiler-dispatched call (fn == null: grouped,
            // enumerated-column, sequence readers — inconsistent_enumerated_columns(TSVAL) reads
            // TSVAL1… per row whatever TSVAL holds), an aggregate, a row or per-variable reader
            // and a provider read are ROW, found by the CDISC-CG0262 rulespec in the L2
            return AbsentLeafLevel.ROW;
        }
        if (readsTheRow(c))
        {
            // engine-language terminal review A MED-1: a call that reads the row beyond its
            // operands is ROW under BOTH arms — the absent arm (D111) folding it evaluated row 0
            // only and handed row 0's answer to every row: CDISC-CG0262's
            // inconsistent_enumerated_columns(TSVAL) with TSVAL absent read TSVAL1, TSVAL2… of row
            // 0 (FALSE) for a dataset whose row 1 has the gap; colref / values / row_max inline
            // disagreed with their bound spelling, which the binding level already declines
            return AbsentLeafLevel.ROW;
        }
        boolean cursorNullary = ("value".equals(name) || "varname".equals(name))
                && c.args().isEmpty() && c.kwargs().isEmpty();
        if (cursorNullary || isExistsCall(c) || isBroadcastColumnPredicate(c)
                || isWholeColumnVerdictCall(c) || isLibraryGateCall(c)
                || MetadataAttribute.fromFunction(name) != null
                || MetadataExprScan.readsDefinePerRecord(name)
                || DomainScan.VARNAME_ANCHORED_CALLS.contains(name)
                // PLAN-feature-engine-language EL2-pre (EL2-P0): EVERY call that reads another
                // table — the one predicate the collapse uses (record_count, distinct, sequence,
                // referenced_record_count as before, and read_value, max / max_date / min_date and
                // any domain= call, which used to join their arguments' levels); ⚠ a same-table
                // max(X, group=[G]) is ROW too now, so it no longer absent-folds
                || EmptyColumnCollapse.readsAnotherTable(c)
                || net.cumba.corej.core.exec.JoinedRowFold.isQuantifier(name))
        {
            // (record_count, distinct and sequence keep the level their inline operations had —
            // and every other reader of another table since EL2-pre;
            // runbook W6 D-W6-9 / W7 D-W7-12 / W1b RO: their arguments are parameters, not reads.
            // A quantifier — any / all / none over joined(…) — is never a dataset fact: all / none
            // over a record with no joined rows answer TRUE, over a matched record the condition,
            // so a condition reading an absent column must not fold the quantifier to one constant
            // (PLAN-bugfix-engine-define QL, T6 — the exclusion EmptyColumnCollapse.collectLive
            // already made).)
            return AbsentLeafLevel.ROW;
        }
        AbsentLeafLevel level = AbsentLeafLevel.DATASET;
        for (Expr arg : c.args())
        {
            level = joinLevels(level, absentColumnLeafLevel(arg, ctx, singleValueKeep));
        }
        for (Expr kwarg : c.kwargs().values())
        {
            level = joinLevels(level, absentColumnLeafLevel(kwarg, ctx, singleValueKeep));
        }
        return level;
    }


    /**
     * Whether {@code c} reads the evaluated table's row beyond its written operands (review A
     * MED-1): a registered row reader ({@link FunctionDescriptor#readingRows()} — {@code colref},
     * {@code values}, {@code row_max}, {@code referenced_record_count}) or the one group operator
     * that judges each row on its own over a column family beyond its operand
     * ({@code inconsistent_enumerated_columns}: {@link GroupReadTable#GROUP_OPERATORS} minus the
     * {@link GroupReadTable#REAL_ROW_OPERATORS} that count records). ⚠ The whole-table group
     * operators are NOT row readers here: the one-row broadcast still groups the whole table
     * through {@code IndexHelper}, so its row 0 answers for every row of an absent key.
     * Package-private for {@code FoldCapability}'s census, which classifies such a call per row.
     */
    static boolean readsTheRow(Expr.Call c)
    {
        FunctionDescriptor d = FunctionRegistry.descriptor(c.name());
        return (d != null && d.perRow()) || (GroupReadTable.GROUP_OPERATORS.contains(c.name())
                && !GroupReadTable.REAL_ROW_OPERATORS.contains(c.name()));
    }


    /**
     * EL2: whether {@code c}'s answer is a function of its operands alone — a registered function
     * with its own implementation that is no aggregate, reads no row or variable cursor and needs
     * no provider. Anything else (a compiler-dispatched call, an unregistered name) is not.
     */
    private static boolean isOperandPure(Expr.Call c)
    {
        FunctionDescriptor d = FunctionRegistry.descriptor(c.name());
        return d != null && d.fn() != null && !d.aggregateAt(c) && !d.perRow()
                && !d.perVariableMap() && d.provider() == null;
    }


    private static AbsentLeafLevel joinLevels(AbsentLeafLevel a, AbsentLeafLevel b)
    {
        if (a == AbsentLeafLevel.ROW || b == AbsentLeafLevel.ROW)
        {
            return AbsentLeafLevel.ROW;
        }
        if (a == AbsentLeafLevel.DATASET_WITH_SINGLE_VALUE
                || b == AbsentLeafLevel.DATASET_WITH_SINGLE_VALUE)
        {
            // EL2: a single-valued column with absent columns or dataset facts beside it — the
            // leaf is decidable at dataset level only with the single-value arm on
            return AbsentLeafLevel.DATASET_WITH_SINGLE_VALUE;
        }
        return a == AbsentLeafLevel.DATASET_WITH_ABSENT || b == AbsentLeafLevel.DATASET_WITH_ABSENT
                ? AbsentLeafLevel.DATASET_WITH_ABSENT
                : AbsentLeafLevel.DATASET;
    }


    /**
     * Whether a non-combinator {@code leaf} is dataset-constant against the RUNTIME context: its
     * shape reads no per-row data AND every {@code $}-operation reference resolves to a
     * row-independent scalar (no per-row Vector; {@link VariableMetadataResult} only when
     * {@code allowVariableMetadata}).
     */
    static boolean isDatasetConstantLeaf(Expr e, EvaluationContext ctx,
            boolean allowVariableMetadata)
    {
        // §9.C: library_available() / available(<op>) are dataset-constant by design and must fold
        // even when the Library provider is absent (that is exactly what they report) — so they
        // bypass the providersAvailable veto that would otherwise leave them UNKNOWN.
        if (e instanceof Expr.Call gate && isLibraryGateCall(gate))
        {
            return true;
        }
        boolean shape = switch (e)
        {
        // The VALUE side may additionally be a bare reference resolved from the dataset-level
        // context variables (a scalar held in the rule's variables): the compiled native operand
        // plans
        // resolve variables before columns (as the retired legacy fold did, via
        // metadata.containsKey before its literal fallback), so the leaf reads the VARIABLE and is
        // dataset-constant when the resolved value is a scalar. ⚑ The example this named, the
        // Fix #10 DOMAIN injection (CDISC-CG0413's `prefix(dataset_name, 2) != DOMAIN`), is gone
        // (leaf-scope phase 6): nothing injects DOMAIN any more, so that DOMAIN reads the DOMAIN
        // column. The NAME side stays strict: the legacy classifier folds only DATASET-classified
        // names.
        case Expr.Binary b ->
        {
            boolean factPair = isDatasetFactOperand(b.left())
                    && (isDatasetFactOperand(b.right()) || isScalarContextVarRef(b.right(), ctx));
            // A broadcast-verdict predicate compared to a BOOL literal (e.g.
            // `var_exists(X) == true`) is itself dataset-level: `== true` / `!= false` is the
            // identity of the verdict, `== false` / `!= true` its negation. The compiled plan
            // already reduces `boolExpr == lit` to the (possibly inverted) verdict, so the
            // comparison folds exactly as the bare predicate does. Mirror: the load-time
            // RulePackageLoader.isBroadcastVerdictExpr Binary case.
            boolean eq = b.op() == Expr.BinOp.EQ || b.op() == Expr.BinOp.NEQ;
            boolean boolEqVerdict = eq && ((isBoolLiteral(b.left())
                    && isDatasetConstantLeaf(b.right(), ctx, allowVariableMetadata))
                    || (isBoolLiteral(b.right())
                            && isDatasetConstantLeaf(b.left(), ctx, allowVariableMetadata)));
            yield factPair || boolEqVerdict;
        }
        // ⭐ D121/D121a (terminal review L1): the FOLD_EQUIVALENT_BOOL_CALLS roster is gone. It
        // mirrored CheckConditionOptimizer.SUPPORTED_METADATA_OPERATORS so the fold would agree
        // with the retired engine's Step-1; 7d deleted that reference copy, so the roster was a
        // hand-written list with no authority and no drift gate — the shape D121a rules out. A
        // BOOLEAN call whose every argument is a dataset fact HAS one value for the whole dataset,
        // whichever function it is, so isDatasetFactBoolCall is the whole condition. ⚑ Measured
        // free: no non-roster BOOLEAN call over dataset-fact-only arguments exists in rules-src.
        case Expr.Call c -> isEvaluableExistsCall(c) || isDatasetFactBoolCall(c);
        case Expr.Ref r -> r.kind() == OperandKind.OPERATION_REF;
        case Expr.Lit lit -> lit.kind() == Expr.LitKind.BOOL;
        default -> false; // combinators are handled by fold(), never here
        };
        return shape && providersAvailable(e, ctx)
                && operationRefsSafe(e, ctx, allowVariableMetadata);
    }


    /**
     * Whether every DEFINE / LIBRARY metadata level read by {@code e} has its provider configured
     * (P6 review finding B1): a {@code ds_*} accessor over an absent provider must stay UNKNOWN so
     * the dispatch's documented SKIPPED contract (D7) applies — never a fold verdict computed over
     * a {@code null} provider read.
     */
    private static boolean providersAvailable(Expr e, EvaluationContext ctx)
    {
        var levels = MetadataExprScan.providerLevelsUsed(e);
        if (levels.contains(MetadataLevel.DEFINE) && ctx.getDefineProvider() == null)
        {
            return false;
        }
        return !(levels.contains(MetadataLevel.LIBRARY) && ctx.getLibraryProvider() == null);
    }


    /**
     * A bare COLUMN-kind reference whose name resolves to a SCALAR dataset-level context variable
     * at runtime. Lists and per-row/per-variable results decline (stay UNKNOWN — neither is a
     * dataset-level scalar, so the leaf cannot be proved constant for those).
     */
    private static boolean isScalarContextVarRef(Expr e, EvaluationContext ctx)
    {
        if (!(e instanceof Expr.Ref r) || r.kind() != OperandKind.COLUMN)
        {
            return false;
        }
        Object v = ctx.resolveVariable(r.name());
        return v instanceof String || v instanceof Number || v instanceof Boolean;
    }


    /**
     * An {@code exists} call the fold may evaluate: the legacy classifier marks the exists family
     * DATASET <em>except</em> for {@code ${...}} operand-template names, which are per-row driver
     * substitutions (Fix #37) and classify ROW.
     */
    private static boolean isEvaluableExistsCall(Expr.Call c)
    {
        return isExistsCall(c) && !existsArgName(c).contains("${");
    }

    // ------------------------------------------------------------------
    // Broadcast SHAPE predicates — single source shared with
    // RulePackageLoader.isBroadcastVerdictExpr (load-time flag).
    // ------------------------------------------------------------------

    /**
     * The exists-family call names — {@code ds_exists} / {@code var_exists}. Both are dataset-level
     * presence facts broadcast to every row, so they participate in the dataset-level folds
     * identically. (The generic {@code exists}/{@code not_exists} pair and the negative twins
     * {@code ds_not_exists} / {@code var_not_exists} are retired and rejected at load.)
     */
    private static final Set<String> EXISTS_CALLS = Set.of("ds_exists", "var_exists");

    /**
     * An exists-family call on a single bare reference or string-literal name (the two argument
     * forms are equivalent by definition).
     *
     * <p>
     * ⭐ A {@code $}-binding handed to {@code var_exists} answers as its expression written inline
     * ({@code PLAN-binding-substitutability} G1; D3 / D16). A binding holding a NAME FORM (a bare
     * column, {@code DS.X}, a {@code ${…}} template, a string literal, {@code varname()}) never
     * reaches this predicate as a {@code $}-reference: the loader rewrites the call to
     * {@code var_exists(<name>)} first ({@code BindingInliner.inlineNameSlotBindings}, T2 review
     * MEDIUM-2), so it is an exists call here like the inline one. A {@code $}-reference that is
     * still here holds a COMPUTED name ({@code PLAN-dynamic-column-corpus-respelling} §6.2, owner
     * ruling (a), 2026-10-04): exactly like {@code var_exists(<computed string>)} it is an ordinary
     * registered BOOLEAN call for every consumer of this predicate — the broadcast verdicts, the
     * absent-leaf fold, the dotted-reference walk, {@code TypeExpectations}, {@code DomainScan} and
     * stage A's level — and {@code ExprCompiler.compileExists} evaluates it per row through the
     * computed-name path. ({@code ds_exists($x)} is not covered by the ruling: a name-form binding
     * is written inline there too — every name slot, {@code PLAN-string-literal-prefix-rewrite} S8
     * — and a computed one keeps the name reading.)
     * </p>
     */
    public static boolean isExistsCall(Expr.Call c)
    {
        if (!EXISTS_CALLS.contains(c.name()) || c.args().size() != 1 || !c.kwargs().isEmpty())
        {
            return false;
        }
        Expr arg = c.args().get(0);
        if (arg instanceof Expr.Ref r)
        {
            return !(isBindingReference(r) && c.name().startsWith("var_"));
        }
        return arg instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING;
    }


    /**
     * Whether {@code e} is a {@code $}-binding reference ({@link OperandKind#OPERATION_REF}: the
     * parser's kind for a {@code $name}; a {@code ${…}} template is a
     * {@link OperandKind#WILDCARD_COLUMN} and never one).
     *
     * @param e
     *            the expression to test
     * @return whether it is a {@code $}-binding reference
     */
    public static boolean isBindingReference(Expr e)
    {
        return e instanceof Expr.Ref r && r.kind() == OperandKind.OPERATION_REF;
    }

    /**
     * Operators whose verdict is one <b>whole-column</b> fact broadcast to every row, even though
     * their operands are spelled as ordinary column references. They are evaluated over the source
     * column's <em>distinct values</em> and broadcast a single boolean.
     *
     * <p>
     * The negation is {@code Not(contains_all(…))} (the negative twins are retired,
     * {@code PLAN-language-retirements}).
     * </p>
     *
     * <p>
     * <b>Single source.</b> {@code RuleClassifier.BROADCAST_OPERATORS} is this set — the derivation
     * (operator-leaf view) and the {@link Expr}-level consumers must not drift apart about which
     * operators broadcast. Adding an operator here is the only place it needs adding.
     * </p>
     */
    public static final Set<String> WHOLE_COLUMN_VERDICT_OPERATORS = Set.of("has_same_values",
            "shares_elements_with", "is_ordered_subset_of", "contains_all");

    /**
     * Whether {@code c} is a {@linkplain #WHOLE_COLUMN_VERDICT_OPERATORS whole-column} verdict
     * call. Unlike {@link #isDatasetFactCall} this does <em>not</em> require dataset-fact operands:
     * the whole point of these operators is that they consume a per-row column and still yield one
     * broadcast verdict.
     */
    public static boolean isWholeColumnVerdictCall(Expr.Call c)
    {
        return WHOLE_COLUMN_VERDICT_OPERATORS.contains(c.name());
    }

    /** The contains family — the one whole-column operator with a per-row branch. */
    private static final Set<String> CONTAINS_FAMILY = Set.of("contains_all");

    /**
     * Whether {@code c} is a contains-family call judged <b>per row</b>, so its row demand must NOT
     * be absorbed as a whole-column verdict's is — {@code DomainScan.call}, the stage-A level and
     * {@code RuleClassifier}'s dataset-fact exemption all ask this one predicate. Two shapes:
     *
     * <ul>
     * <li>{@code PLAN-set-operator-computed-operand} SO-X1 (review L4, traced): the <b>required</b>
     * operand (positional 1 or {@code required=}) reads the ROW cursor under {@code kinds} —
     * {@code split_by(COL, ";")}, {@code split_by(value(), ";")}, a {@code $} holding one
     * ({@code ExprCompiler.compileNotContainsAll}'s per-row-tokens branch, the T9 contract: the
     * record fires when one of its tokens is outside the source), the very reading the compile
     * chooses its branch by ({@code GroupSplice.readsRowCursor}). The fold absorbed it until SO-X1:
     * an unguarded rule reported ONE dataset finding at row 0, the {@code value()} form evaluated
     * row 0 only, and the bound form of a per-row condition handed over row 0's boolean.
     * {@code keys=} lists values and never reads a row.</li>
     * <li>{@code PLAN-engine-gap-per-record-list-membership} (G-630; T2 review HIGH-1): the
     * <b>source</b> (positional 0 or {@code source=}) is a value-level codelist accessor written in
     * place ({@code ExprCompiler.isVlmListAccessor}), which
     * {@code ExprCompiler.compileContainsAllPerRecord} reads per record whatever the required
     * operand is. Without this arm a list-literal or dataset-level required operand left only the
     * source's VAR cursor in the call's level: the rule ran with no per-row context and the bound
     * form handed row 0's answer to every row.</li>
     * </ul>
     *
     * Any other source's demand stays absorbed. ⚠ The name predates the second arm and is kept on
     * purpose: the corpora's {@code MixedGranularityLint} calls it to share this one vocabulary, so
     * a rename would be a cross-repo API change.
     *
     * @param c
     *            the call
     * @param kinds
     *            the {@code $}-reference domains (a rule's binding domains, or
     *            {@link BindingDomains#NONE} once the bindings are inlined)
     * @return {@code true} for a contains-family call judged per row
     */
    public static boolean perRowRequiredOperand(Expr.Call c, BindingDomains kinds)
    {
        if (!CONTAINS_FAMILY.contains(c.name()))
        {
            return false;
        }
        Expr source = c.args().isEmpty() ? c.kwargs().get("source") : c.args().get(0);
        if (source != null && ExprCompiler.isVlmListAccessor(source))
        {
            return true;
        }
        Expr required = c.args().size() >= 2 ? c.args().get(1) : c.kwargs().get("required");
        return required != null && DomainScan.infer(required, kinds).rowCursor();
    }

    /**
     * Predicates whose verdict is one dataset-wide fact about a <b>named column</b>, even though
     * the operand is spelled as an ordinary column reference.
     *
     * <p>
     * Deliberately <em>distinct</em> from {@link #WHOLE_COLUMN_VERDICT_OPERATORS}: those reduce
     * over the column's distinct <em>values</em> and that is what their javadoc promises, while
     * these answer a question about the column <em>itself</em>. Widening that set instead would
     * have made its own documentation false, and a set whose documentation has stopped describing
     * its members is how the next omission happens.
     * </p>
     *
     * <p>
     * Grounded in {@code ExprCompiler.compileColumnStatus}, which is documented <em>and
     * implemented</em> as broadcast-constant: it computes one boolean off the column's
     * {@code ColumnContent} and paints it over the whole row range.
     * </p>
     *
     * <p>
     * ⚠ The present-but-empty <b>collapse</b> ({@code PLAN-present-empty-column-fold},
     * {@code EmptyColumnCollapse}) is NOT this fold: it is a separate data-time reporting step on
     * the row path, opt-in per rule, and it reads the column content, never
     * {@link #bindColumnLevel} — a present column, whatever it holds, stays {@code ROW} here.
     * </p>
     *
     * <p>
     * <b>Single source</b> with the operator-leaf view in {@code RuleClassifier.nonDatasetReason}
     * and the raised-expression views in {@link DomainScan} and the corpus mixed-granularity lint,
     * exactly as {@link #WHOLE_COLUMN_VERDICT_OPERATORS} is: adding an operator here is the only
     * place it needs adding. {@code var_is_null} (now {@code var_is_empty}) being registered in
     * <em>none</em> of these sets is what routed {@code FDA-SD9714} / {@code PMDA-SD9714} per
     * record — one finding per row from a rule minted to report a dataset-wide absence once.
     * </p>
     * <p>
     * ⛔ <b>Every member must accept exactly the three argument shapes
     * {@link #isBroadcastColumnPredicate} tests for</b> — the {@code varname()} cursor, an
     * {@code Expr.Ref}, or a string {@code Expr.Lit}. That guard is written for the three
     * column-status predicates specifically, including their arity of 1. A member with a different
     * surface (an arity-0 form, say) would be rejected by the guard in {@link DomainScan} and the
     * corpus lint while still short-circuiting {@code RuleClassifier.nonDatasetReason}, which keys
     * on the NAME alone — i.e. half-registered and split-brained, the exact failure this set exists
     * to prevent. Such a member needs its own guard, not an entry here.
     * </p>
     */
    public static final Set<String> BROADCAST_COLUMN_PREDICATES = Set.of("var_is_empty",
            "var_is_single_value", "var_is_all_missing");

    /**
     * Whether {@code c} is a {@linkplain #BROADCAST_COLUMN_PREDICATES broadcast column predicate}
     * in one of the argument shapes that actually compiles.
     *
     * <p>
     * &#9888; The shape check is <b>not</b> decoration. Callers hand an accepted call to
     * {@code DomainScan.existsCall}, which ends in {@code (String) ((Expr.Lit) arg).value()} and
     * casts blind; a name-and-arity-only guard would therefore hand it
     * {@code var_is_empty(upper(X))} or {@code var_is_empty(3)} and throw
     * {@link ClassCastException} on a path {@code DomainScan.infer} runs at <em>load</em>, for
     * every rule. The accepted set is exactly {@code ExprCompiler.compileColumnStatus}'s, for all
     * three predicates: the current-variable cursor, a plain column reference, or a string literal.
     * Anything else keeps falling through to the generic operand scan, which answers without
     * throwing.
     * </p>
     *
     * <p>
     * {@link #isExistsCall}'s guard cannot be reused here: it rejects the {@code varname()}
     * {@link Expr.Call} form, which {@code compileColumnStatus} accepts and {@code FDA-SD1078}
     * uses.
     * </p>
     *
     * @param c
     *            the call to test
     * @return whether it is a broadcast column predicate in a compilable argument shape
     */
    public static boolean isBroadcastColumnPredicate(Expr.Call c)
    {
        if (!BROADCAST_COLUMN_PREDICATES.contains(c.name()) || c.args().size() != 1
                || !c.kwargs().isEmpty())
        {
            return false;
        }
        Expr arg = c.args().get(0);
        return ExprCompiler.isCurrentVariableName(arg) || arg instanceof Expr.Ref
                || (arg instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING);
    }


    /**
     * Whether {@code c} is a §9.C library skip-gate call — {@code library_available()} (arity 0) or
     * {@code available(<op>)} (arity 1). Such a call is a dataset-constant broadcast verdict that
     * remains valid with no Library provider, so both the load-time broadcast flag
     * ({@code RulePackageLoader.isBroadcastVerdictExpr}) and the runtime fold treat it as one.
     */
    public static boolean isLibraryGateCall(Expr.Call c)
    {
        return ("library_available".equals(c.name()) && c.args().isEmpty())
                // runbook W1b DP1a: define_available() is a run constant too — the presence of
                // a supplied Define-XML — and must fold valid with no define provider (that
                // absence is exactly what it reports). Authorable, unlike its three siblings.
                || ("define_available".equals(c.name()) && c.args().isEmpty())
                || ("available".equals(c.name()) && c.args().size() == 1)
                // T1: dictionary_available(<type>) is the external-dictionary skip-gate — a
                // dataset-constant broadcast verdict that folds valid even with no dictionary
                // provider (that absence is exactly what it reports), so both the load-time
                // broadcast flag and the runtime fold treat it as a gate call.
                || ("dictionary_available".equals(c.name()) && c.args().size() == 1);
    }


    /** The checked name of an exists-family call (only valid when {@link #isExistsCall}). */
    private static String existsArgName(Expr.Call c)
    {
        return switch (c.args().get(0))
        {
        case Expr.Ref r -> r.name();
        case Expr.Lit lit -> (String) lit.value();
        default -> throw new IllegalArgumentException("not an exists-family call: " + c);
        };
    }

    /** Pure value-function wrappers that preserve broadcast-constancy of their fact operands. */
    private static final Set<String> PURE_FACT_WRAPPERS = Set.of("str", "len", "upper", "lower",
            "trim", "prefix", "suffix");

    /**
     * A broadcast-safe <b>dataset-fact</b> operand by shape: a literal, a {@code $}-operation
     * reference, or a dataset-fact call. A bare data-column / dotted / wildcard reference reads
     * per-row data and declines.
     */
    public static boolean isDatasetFactOperand(Expr e)
    {
        return switch (e)
        {
        case Expr.Lit _ -> true;
        case Expr.Ref r -> r.kind() == OperandKind.OPERATION_REF;
        case Expr.Call c -> isDatasetFactCall(c) || isRowIndependentOperation(c);
        default -> false;
        };
    }


    /**
     * Whether {@code c} is a <b>row-independent</b> inline operation call (Form A) — the
     * dataset-fact operand equivalent of a {@code $}-operation reference, so an inlined
     * {@code op(...) == lit} comparison stays a broadcast-verdict exactly as the pre-inline
     * {@code $op == lit} form did. Grouped operations (a {@code group} keyword) resolve per row and
     * are excluded. ({@code dy} and {@code has_mixed_emptiness_within_group} since wave 1, and the
     * per-row {@code valid_external_dictionary_*} / {@code dictionary_has_decode} /
     * {@code interval_uncertainty_precision_mismatch} / {@code referenced_domain_class} /
     * {@code row_max} since wave 3, are registry functions, so they are not inline operations at
     * all — the name-keyed exclusion set wave 3 retired is gone with them.)
     */
    private static boolean isRowIndependentOperation(Expr.Call c)
    {
        // Runbook W6 (PLAN-record-count-function D-W6-9) / W7 (PLAN-distinct-function D-W7-12): an
        // ungrouped record_count / distinct is the dataset-fact operand its inline operation was
        // (distinct's value_is_reference form is the per-row referenced_dataset_variables now).
        String name = c.name();
        if (net.cumba.corej.core.exec.RecordCount.NAME.equals(name))
        {
            return !net.cumba.corej.core.exec.RecordCount.isGrouped(c);
        }
        if (net.cumba.corej.core.exec.Distinct.NAME.equals(name))
        {
            return !net.cumba.corej.core.exec.Distinct.isGrouped(c);
        }
        if (net.cumba.corej.core.exec.Sequence.NAME.equals(name))
        {
            return !net.cumba.corej.core.exec.Sequence.isGrouped(c);
        }
        // Combined review of runbook W2–W8, XCUT L1: every other dataset-level VALUE function is
        // read from its DESCRIPTOR, not a name list — an aggregate (the W4 lists, the W4b scalars:
        // one value for the table, SPEC §1.4) whose own operands are dataset facts, and an
        // ungrouped read_value carrying domain= (one value for the run, D10). A declared row
        // reader is never one.
        FunctionDescriptor descriptor = FunctionRegistry.descriptor(name);
        if (descriptor == null || descriptor.kind() != FunctionKind.VALUE || descriptor.perRow())
        {
            return false;
        }
        if (net.cumba.corej.core.exec.ReadValue.NAME.equals(name))
        {
            return !c.kwargs().containsKey("group") && c.kwargs().containsKey("domain");
        }
        return descriptor.aggregateAt(c)
                && c.args().stream().allMatch(BroadcastFold::isDatasetFactOperand)
                && c.kwargs().values().stream().allMatch(BroadcastFold::isDatasetFactOperand);
    }


    /** Whether {@code e} is a BOOL literal ({@code true} or {@code false}). */
    private static boolean isBoolLiteral(@Nullable Expr e)
    {
        return e instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.BOOL;
    }


    /**
     * A broadcast-constant dataset-fact call: a DATASET-scope {@code ds_*} accessor with literal
     * arguments (level / name), {@code record_count()}, or a pure wrapper over fact operands.
     */
    public static boolean isDatasetFactCall(Expr.Call c)
    {
        if (!c.kwargs().isEmpty())
        {
            return false;
        }
        if ("record_count".equals(c.name()) && c.args().isEmpty())
        {
            return true;
        }
        MetadataAttribute attr = MetadataAttribute.fromFunction(c.name());
        if (attr != null)
        {
            return attr.scope() == MetadataAttribute.Scope.DATASET
                    && c.args().stream().allMatch(a -> a instanceof Expr.Lit);
        }
        return PURE_FACT_WRAPPERS.contains(c.name()) && !c.args().isEmpty()
                && c.args().stream().allMatch(BroadcastFold::isDatasetFactOperand);
    }


    /**
     * A boolean predicate call over dataset facts only (e.g. {@code matches(ds_name("DATA"), …)}):
     * every argument is broadcast-constant, so the verdict is fold-equivalent regardless of which
     * registered BOOL function it is.
     *
     * <p>
     * Invariant (R-P7 review; <b>restated</b> round 3): every registered BOOLEAN function <em>with
     * an implementation</em> is <b>row-independent given broadcast-constant arguments</b> — its
     * verdict is a function of the argument values alone and cannot vary from row to row. A future
     * BOOLEAN registration that reads the table <em>per row</em> (the way the VALUE functions
     * {@code value()}/{@code varname()}/{@code colref} do) must be excluded here, or it would be
     * silently broadcast-flagged.
     * </p>
     *
     * <p>
     * ⚠⚠ The invariant was written as "a pure per-value predicate … reads neither the table nor the
     * evaluation context", and <b>that spelling is already false</b> for two shipped builtins:
     * {@code library_available} and {@code dictionary_available} both carry an {@code fn()} and
     * both reach {@code run.ctx().getLibraryProvider()} / {@code getDictionaryProvider()}. They are
     * admitted by the test below and folding them is <b>correct</b> — a provider is a property of
     * the run, not of the row. The property that licenses the fold is row-independence, not
     * context-freedom. ⛔ Do not un-fold them on the strength of the old wording. ⛔ The
     * {@code fn() == null} check below is that exclusion for the phase-7 compiler-dispatched
     * boolean calls ({@code CompilerDispatchedCalls}): the group and presence operators are
     * registered for their <em>signatures</em>, but every one of them reads the table or context,
     * so admitting them here would silently broadcast-flag e.g. {@code contains_all($a, $b)} —
     * exactly the hazard this invariant names.
     * </p>
     *
     * <p>
     * ⛔ <b>That invariant is a GATE, not prose</b> (R2-8, review round 2). {@code L1} replaced a
     * hand-written roster of admissible names with the descriptor test above, which closed a real
     * mirror mismatch — {@code RulePackageLoader.isBroadcastVerdictExpr} already asked this
     * question with no roster, so the load-time flag and the runtime fold disagreed for every
     * non-roster BOOL call — but it also made the default <b>fail-open</b>: an unknown BOOLEAN
     * registration is now admitted where the roster left it {@code UNKNOWN}.
     * {@code BroadcastBoolFunctionInvariantTest} narrows that: it enumerates every BOOLEAN
     * descriptor <em>with</em> an implementation contributed by any SPI {@link FunctionProvider} on
     * <b>this module's test classpath</b>, asserts every one of them comes from
     * {@code BuiltinFunctions}, and re-asserts that every compiler-dispatched boolean has
     * {@code fn() == null} — the exclusion the paragraph above relies on.
     * </p>
     *
     * <p>
     * ⚠⚠ <b>Be exact about what that gate does</b> (round 3): it gates <b>provenance</b>, not
     * row-independence. No assertion in it inspects an {@code fn()}. A new BOOLEAN added to
     * {@code BuiltinFunctions} whose implementation reads per-row table state passes it untouched —
     * the only thing that reds is {@code BuiltinFunctionsRegistrationTest}'s name/arity roster,
     * which the same edit updates <em>by construction</em>. This paragraph used to say "adding one
     * is a reviewed edit that asserts purity"; the first half is true and the second half has no
     * mechanism behind it. Row-independence is upheld by <b>review</b>, at the two doors the
     * provenance gate names: a new {@code BuiltinFunctions} entry, and a foreign provider reaching
     * this classpath.
     * </p>
     *
     * <p>
     * ⚑ <b>Residual, the classpath one</b>: the enumeration runs in this module, so it sees that
     * module's test classpath only. A {@link FunctionProvider} shipped by a <em>downstream</em>
     * module (the define-conformance module, or an embedder's jar) contributing an implemented
     * BOOLEAN that reads the table per row would be picked up by {@link FunctionRegistry} at
     * runtime and admitted here, with the gate green one module upstream. No such provider exists
     * anywhere in the stack today (verified round 3). The hazard, when one appears, is
     * <b>multiplicity, not value</b>: a leaf that folds {@code TRUE} yields one dataset-level
     * finding where the row path yielded N, and the {@code FALSE} direction is observationally
     * identical either way. (A second residual — an embedder registering such a function at run
     * time — went with the public registration API, K3, 2026-09-25: registration is a
     * package-private test seam now.)
     * </p>
     */
    public static boolean isDatasetFactBoolCall(Expr.Call c)
    {
        if (!c.kwargs().isEmpty() || c.args().isEmpty())
        {
            return false;
        }
        FunctionDescriptor d = FunctionRegistry.descriptorAccepting(c.name(), c.args().size());
        return d != null && d.kind() == FunctionKind.BOOLEAN && d.fn() != null
                && c.args().stream().allMatch(BroadcastFold::isDatasetFactOperand);
    }

    // ------------------------------------------------------------------
    // Runtime $-operand safety — moved verbatim from RuleRunner (P7-era
    // broadcastSafeAtRuntime/operationRefsSafe), so the fold, the metadata
    // dispatch gate, and the per-variable loop share ONE definition.
    // ------------------------------------------------------------------


    /**
     * Walks every {@code $}-operation reference of {@code expr} and checks its RUNTIME value type:
     * a per-row {@link Vector} (a per-row binding) is never broadcast-safe; a
     * {@link VariableMetadataResult} (per-variable values) is safe only when
     * {@code allowVariableMetadata} (the per-variable loop projects it onto the column cursor). a
     * binding is handed over by {@link EvaluationContext#resolveVariable}, exactly like the removed
     * legacy leaf classifier's type check.
     */
    public static boolean operationRefsSafe(Expr expr, EvaluationContext ctx,
            boolean allowVariableMetadata)
    {
        return switch (expr)
        {
        case Expr.And a -> a.parts().stream()
                .allMatch(p -> operationRefsSafe(p, ctx, allowVariableMetadata));
        case Expr.Or o -> o.parts().stream()
                .allMatch(p -> operationRefsSafe(p, ctx, allowVariableMetadata));
        case Expr.Not n -> operationRefsSafe(n.inner(), ctx, allowVariableMetadata);
        case Expr.Binary b -> operationRefsSafe(b.left(), ctx, allowVariableMetadata)
                && operationRefsSafe(b.right(), ctx, allowVariableMetadata);
        case Expr.Call c -> c.args().stream()
                .allMatch(p -> operationRefsSafe(p, ctx, allowVariableMetadata))
                && c.kwargs().values().stream()
                        .allMatch(p -> operationRefsSafe(p, ctx, allowVariableMetadata));
        case Expr.Ref r ->
        {
            if (r.kind() != OperandKind.OPERATION_REF)
            {
                yield true;
            }
            if (readsVariableCursor(ctx, r.name()))
            {
                // ⛔ A compiled binding whose derived domain carries the VARIABLE cursor is one
                // value PER VARIABLE, whatever its hand-over against this (cursor-less) context
                // looks like — `$adsl_label: var_label("DATA", dataset="ADSL")` handed over a
                // scalar (null, in fact) here, folded as a dataset fact and passed silently
                // (combined review of runbook W2–W8, W3+W4b H1). Round 2 L6: the per-variable
                // map arm (`allowVariableMetadata && … instanceof VariableMetadataResult`) was
                // dead — every production caller folds with allowVariableMetadata=false — and is
                // gone; such a binding never folds.
                yield false;
            }
            Object val = ctx.resolveVariable(r.name());
            // A per-row COMPILED binding (PLAN-binding-expressions §5.0) hands over its Vector:
            // per-row values — never broadcast-safe.
            if (val instanceof Vector)
            {
                yield false;
            }
            yield allowVariableMetadata || !(val instanceof VariableMetadataResult);
        }
        case Expr.Lit _ -> true;
        };
    }


    /**
     * Whether {@code name} is bound to a compiled binding whose derived domain carries the VARIABLE
     * cursor ({@code CompiledBinding.domain().varCursor()}) — read from the binding itself, before
     * any hand-over, because the hand-over against a cursor-less context is exactly what misled the
     * fold.
     */
    private static boolean readsVariableCursor(EvaluationContext ctx, String name)
    {
        return ctx.getVariables().get(name) instanceof BindingValue compiled
                && compiled.binding().domain() != null && compiled.binding().domain().varCursor();
    }

    // ------------------------------------------------------------------
    // Column-name eligibility and bind-time level classification — the
    // level-calculus primitives shared with the typed walk (LevelInstrument's
    // resolver delegates to bindColumnLevel) and with absentColumnLeafLevel.
    // ------------------------------------------------------------------


    /**
     * Returns {@code true} if {@code name} is a regular CDISC variable reference eligible for
     * column-presence folding. Conservative — only folds names that look like authored dataset
     * columns. Single source for column-presence eligibility ({@link #bindColumnLevel} and the
     * typed walk's {@code TypeExpectations} delegate here).
     * <p>
     * Excludes: null / empty; names starting with anything but {@code A–Z} (engine meta such as
     * {@code variable_name} / {@code library_variable_*} starts lowercase); {@code $}-prefixed
     * operation refs; dotted cross-dataset names; {@code ${...}} substitution templates; and any
     * wildcard / ADaM-capture name (contains {@code *} or a lowercase letter beyond the first
     * character).
     */
    public static boolean isFoldableColumnReference(@Nullable String name)
    {
        if (name == null || name.isEmpty())
        {
            return false;
        }
        if (name.indexOf('$') >= 0 || name.indexOf('.') >= 0 || name.indexOf('*') >= 0)
        {
            return false;
        }
        char first = name.charAt(0);
        if (first < 'A' || first > 'Z')
        {
            return false;
        }
        for (int i = 1; i < name.length(); i++)
        {
            char c = name.charAt(i);
            boolean upper = c >= 'A' && c <= 'Z';
            boolean digit = c >= '0' && c <= '9';
            boolean underscore = c == '_';
            if (!(upper || digit || underscore))
            {
                return false;
            }
        }
        return true;
    }

    /**
     * The bind-time level class of a bare column-reference NAME (phase 5 of
     * {@code PLAN-typed-expression-engine.md}) — the static counterpart of what this fold's leaf
     * probes read off materialised values at run time.
     */
    public enum BindColumnLevel
    {
        /** An ordinary per-row column read. */
        ROW,
        /**
         * The name resolves to a scalar CONTEXT VARIABLE (a scalar held in the rule's variables):
         * variables resolve before columns, so the read is a dataset-level fact — the name-based
         * sibling of {@code isScalarContextVarRef}. (The Fix #10 {@code DOMAIN} injection this used
         * to name as its example is gone; a bare {@code DOMAIN} is an ordinary column now.)
         */
        DATASET_CONTEXT_SCALAR,
        /**
         * The name is a foldable column reference absent from the primary table (joins are NOT
         * consulted for a bare name since 2026-09-21; the phrase 'and every joined dataset' was
         * true only of the retired fallback) — a dataset-level constant by D39a (D34 #3/#4: an
         * absent column is a present column holding its type's default).
         */
        DATASET_ABSENT
    }

    /**
     * Classifies a bare column-reference name against the RUNTIME context — the bind-time
     * column-level primitive of the level calculus, read by the typed walk
     * ({@code LevelInstrument}'s resolver) and by the D111 absent-column fold arm alike: context
     * variables first (resolution order), then {@link #isFoldableColumnReference} eligibility, then
     * primary-table presence ONLY. ⛔ This said "primary-table <b>and joined-dataset</b> presence"
     * until 2026-09-21; joined presence is no longer consulted, which is the change
     * {@code BindColumnLevelTest.aBareNameTheJoinCarriesIsStillDatasetAbsent} pins. A
     * {@code --}-template or otherwise non-foldable name stays {@link BindColumnLevel#ROW} — never
     * resolved here (D77b makes an unresolved {@code --} the evaluator's assertion, not this
     * probe's).
     */
    public static BindColumnLevel bindColumnLevel(String name, EvaluationContext ctx)
    {
        int dot = name.indexOf('.');
        if (dot > 0)
        {
            return dottedColumnLevel(name.substring(0, dot), name.substring(dot + 1), ctx);
        }
        Object v = ctx.resolveVariable(name);
        if (v instanceof String || v instanceof Number || v instanceof Boolean)
        {
            return BindColumnLevel.DATASET_CONTEXT_SCALAR;
        }
        if (!isFoldableColumnReference(name))
        {
            return BindColumnLevel.ROW;
        }
        if (ctx.getTable().getMetaData().getColumnIndex(name) >= 0)
        {
            return BindColumnLevel.ROW;
        }
        // Runbook W2a (PLAN-operation-replacements §2.3, C1 ruled (a)): a bare name the primary
        // lacks but SUPP<domain> delivers as a qualifier is READ PER RECORD through the pivot, so
        // it binds at row level like a present column — never as the dataset-level absent
        // constant, which would evaluate the leaf once (row 0) and broadcast it. The table's
        // column set is untouched: this is a binding-scope answer, not a metadata one.
        if (ctx.suppQualifier(name) != null)
        {
            return BindColumnLevel.ROW;
        }
        // ⭐⭐ UVC unqualified + the UNIFORMITY ruling (owner, 2026-09-21). This used to answer
        // `anyJoinedDatasetHasColumn(name, ctx) ? ROW : DATASET_ABSENT` -- i.e. a bare name absent
        // from the primary was ROW-level purely because some JOIN carried a column of that name.
        // That is the name's meaning varying with its surroundings, in the one place that decides
        // BINDING SCOPE rather than a value: it changes how many findings a rule emits (via
        // absentColumnLeafLevel -> foldLeaf -> DATASET_WITH_ABSENT), not just what a leaf reads.
        // ⇒ A bare name the primary lacks is a DATASET-LEVEL ABSENT column, full stop.
        return BindColumnLevel.DATASET_ABSENT;
    }


    /**
     * N24 ({@code PLAN-merged-evaluation-table} §3.3, W3a): the level of a dotted reference
     * {@code J.X}. A column the served join {@code J} does not carry is an absent column of the
     * merged schema and binds at dataset level exactly as a bare absent column does — one
     * dataset-level answer instead of one finding per row (the owner's example:
     * {@code DM.ARMNRS == "SCREEN FAILURE"} on a DM without ARMNRS). ⭐ W3d (P-1, the absent-column
     * doctrine): a join that is not served ({@code lookup == null} — declared and not supplied, or
     * not declared) reads the not-supplied marker on EVERY row ({@code D72a-1}), so the column is
     * absent from the merged schema and folds to dataset level exactly like an absent bare column —
     * one dataset-level answer, never one finding per row; the rule SKIPs only when the author
     * declares the dataset in {@code Requirements}. The {@code _matched_} flag and a non-column
     * shape are never folded here.
     */
    private static BindColumnLevel dottedColumnLevel(String dataset, String column,
            EvaluationContext ctx)
    {
        if (!isFoldableColumnReference(column))
        {
            return BindColumnLevel.ROW;
        }
        net.cumba.corej.core.exec.JoinLookup lookup = ctx.joins().get(dataset);
        return lookup == null || lookup.lacksColumnOnEveryRow(column)
                ? BindColumnLevel.DATASET_ABSENT
                : BindColumnLevel.ROW;
    }

}
