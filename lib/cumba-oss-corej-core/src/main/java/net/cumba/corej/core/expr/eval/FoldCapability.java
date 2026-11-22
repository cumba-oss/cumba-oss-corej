package net.cumba.corej.core.expr.eval;

import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.exec.CensusJoins;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.typed.TypeExpectations;
import net.cumba.corej.core.model.CheckCondition;
import net.cumba.corej.core.model.CheckConditionAll;
import net.cumba.corej.core.model.CheckConditionAny;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.CheckConditionNot;
import net.cumba.corej.core.model.LevelCheck;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.corej.core.model.VariableRequirement;
import net.cumba.datatable.IDataTable;
import org.jspecify.annotations.Nullable;

/**
 * The one static classifier of what a rule's Check can fold —
 * {@code PLAN-message-folded-corpus-alignment} row 1 (P2, P5), moved out of
 * {@code EmptyColumnCollapse} (C7 R2) and {@code RulePackageLoader}. Three questions, no data in
 * the first two:
 *
 * <ul>
 * <li>{@link #collapsible(Rule)} — C7 R2: the present-but-empty collapse can apply (a plain
 * {@code empty}-family leaf outside {@code Keep_Row_Findings}, a {@code Record} rule, no variable
 * cursor).</li>
 * <li>{@link #mayAbsentFold(Rule)} — P2: some column the Check reads is not guaranteed present by
 * the rule's own {@code Requirements.Variables} gate ({@code All}, or a one-member {@code Any}
 * group), so the absent-column fold can decide the rule on an absent column at run time.</li>
 * <li>{@link #absentTrueCapable(Rule, EvaluationContext)} — P5, the census: whether the fold can
 * decide the Check <b>TRUE</b> with every ungated column absent — the one evaluation that bounds
 * every run-time absent fold (Kleene monotonicity: a leaf decides only once every column it reads
 * is absent, and refining an undecided leaf never flips a decided result). Dataset-constant leaves
 * (presence facts, dataset facts, {@code $}-references, library gates) are not absent-dependent and
 * are enumerated over both truth values; above {@link #ENUMERATION_CAP} such leaves the rule counts
 * as capable.</li>
 * </ul>
 *
 * <p>
 * {@link #triggers} is the collapse's census (what the collapse can report): per root it names the
 * live leaf columns a blank of which does not make the Check FALSE — and, since
 * {@code PLAN-corej-engine-followups-0e} EF4 (b), only where the Check folded with <b>every</b>
 * live leaf blank is not FALSE for some reachable branch set, because the collapse folds only when
 * every live leaf is decided (D14: the two blank tests on the two columns of one pair never
 * report).
 * </p>
 *
 * <p>
 * {@link #refusals(Rule)} is the load gate: {@code Outcome.Message_Folded} is refused on a rule
 * that can never fold <em>or</em> collapse (P2 widens C7's "never collapse"), on a
 * non-{@code Record} rule (C7 R2 b, P1: a dataset-sensitivity rule keeps {@code Message}) and on a
 * variable-cursor Check (C7 R2 c). The corpus coverage lint reads {@link #absentTrueCapable} and
 * {@link #triggers} to demand the key on every rule that can fold — after the switch (Q6) a rule
 * without the key reports per row on an absent column, with no error anywhere, so that lint is what
 * keeps the corpus folding.
 * </p>
 */
public final class FoldCapability
{

    /**
     * Above this many enumerated (dataset-constant) leaves the census stops enumerating and counts
     * the rule as absent-TRUE-capable — the safe direction (the key is demanded, never withheld).
     * 20 since the J-a fold (2026-10-25; was 10): the census folds one tree per assignment, which
     * stays cheap at 2<sup>20</sup>, and at 10 the two catalog rules with 12 and 18 presence facts
     * ({@code COREJ-SDTM-0039}, {@code COREJ-ADAM-0297}) were "capable" by policy alone — measured
     * with the trigger gate's cap raised first: their triggers fell, their demand stood on this
     * cap.
     */
    public static final int ENUMERATION_CAP = 20;

    /**
     * The trigger gate's own cap ({@link #jointlyReportable}): above this many branch-killing
     * leaves the triggers stand unexamined (the demand side errs toward demanding). Its own
     * constant (J-a fold, 2026-10-25) because the gate enumerates a different leaf set — every
     * branch-killer, not only the absent-decided census leaves — and may be tuned apart; both are
     * 20 today, the value at which the catalog rules {@code COREJ-SDTM-0039} (12 facts) and
     * {@code COREJ-ADAM-0297} (18) are judged on both sides rather than waved through.
     */
    public static final int TRIGGER_ENUMERATION_CAP = 20;

    private FoldCapability()
    {
    }

    // ---- load time (R2 / P2) --------------------------------------------------------------


    /**
     * Whether a rule declaring {@code Message_Folded} can collapse at all (C7 R2 a–c).
     *
     * @param rule
     *            the loaded rule (Sensitivity derived, native expression installed)
     * @return {@code true} when nothing refuses the collapse
     */
    public static boolean collapsible(Rule rule)
    {
        return !collapsibleLeafNames(rule).isEmpty() && rule.getSensitivity() == Sensitivity.RECORD
                && !readsVariableCursor(rule);
    }


    /**
     * P2 — whether the absent-column fold can ever decide this rule on an absent column: some
     * column its Check reads (bare, {@code --}-templated or dotted, as written; the name arguments
     * of the presence and column-status predicates are not reads, nor are a foreign reader's own
     * columns — {@link #readColumnNames}) is outside the columns its own
     * {@code Requirements.Variables} gate guarantees present ({@code All}, and any one-member
     * {@code Any} group), compared as written and case-insensitively, exactly as the Type 1 lint
     * compares.
     *
     * @param rule
     *            the loaded rule
     * @return {@code true} when at least one read column may be absent at run time
     */
    public static boolean mayAbsentFold(Rule rule)
    {
        Set<String> guaranteed = guaranteedPresent(rule, null);
        for (CheckConditionExpression ce : authoredConditions(rule))
        {
            for (String name : readColumnNames(ce.expr()))
            {
                if (!containsIgnoreCase(guaranteed, name))
                {
                    return true;
                }
            }
        }
        return false;
    }


    /**
     * The load-time refusals of {@code Outcome.Message_Folded}, each as one error text without the
     * rule-id prefix; empty when the key is accepted. Read <b>after</b> Sensitivity derivation and
     * after the native expression (and its evaluation domain) is installed.
     *
     * @param rule
     *            the loaded rule
     * @return the refusals, in order: (a) can never fold or collapse, (b) Sensitivity, (c) variable
     *         cursor
     */
    public static List<String> refusals(Rule rule)
    {
        List<String> out = new ArrayList<>();
        Set<String> keep = keepRowFindingsAsWritten(rule.getOutcome());
        if (collapsibleLeafNames(rule).isEmpty() && !mayAbsentFold(rule))
        {
            out.add("Outcome.Message_Folded is declared but the rule can never fold or collapse:"
                    + " the Check holds no empty-family leaf (empty / is_missing / not empty)"
                    + " over a plain column reference"
                    + (keep.isEmpty() ? "" : " outside Keep_Row_Findings")
                    + ", and every column it reads is required present by"
                    + " Requirements.Variables, so no absent column can decide it (D6, P2) —"
                    + " remove the key, or write the check on the column");
        }
        Sensitivity sensitivity = rule.getSensitivity();
        if (sensitivity != Sensitivity.RECORD)
        {
            out.add("Outcome.Message_Folded is the message of a RECORD-level rule folded to one"
                    + " dataset finding (D7); this rule's Sensitivity is "
                    + (sensitivity == null ? "undeclared and underived"
                            : sensitivity.getJsonValue())
                    + ", which never reaches the fold or the collapse — remove the key");
        }
        if (readsVariableCursor(rule))
        {
            out.add("Outcome.Message_Folded is declared but the Check reads the variable cursor"
                    + " (varname() / value() / a variable-metadata binding), so it is evaluated"
                    + " per variable, where neither fold runs — remove the key");
        }
        return out;
    }


    /**
     * The {@code Keep_Row_Findings} entries the Check does not read, compared as written
     * ({@code --} templates included, names case-insensitive) against every column reference of
     * every authored level; and the blank entries.
     *
     * @param rule
     *            the loaded rule
     * @return one error text per offending entry, without the rule-id prefix
     */
    public static List<String> keepRowFindingsErrors(Rule rule)
    {
        List<String> out = new ArrayList<>();
        Outcome outcome = rule.getOutcome();
        if (outcome == null || outcome.getKeepRowFindings() == null)
        {
            return out;
        }
        Set<String> read = new LinkedHashSet<>();
        for (CheckConditionExpression ce : authoredConditions(rule))
        {
            read.addAll(referencedColumnNames(ce.expr()));
        }
        for (String entry : outcome.getKeepRowFindings())
        {
            if (entry == null || entry.isBlank())
            {
                out.add("Outcome.Keep_Row_Findings contains an empty entry");
            }
            else if (!containsIgnoreCase(read, entry.trim()))
            {
                out.add("Outcome.Keep_Row_Findings names '" + entry.trim()
                        + "', which the Check does not read (compared as written, --"
                        + " included) — a column the rule never tests cannot keep its row"
                        + " findings");
            }
        }
        return out;
    }


    /**
     * The columns the rule's {@code Requirements.Variables} gate guarantees present before the
     * Check runs: every {@code All} entry and every one-member {@code Any} group, as written, with
     * a leading {@code --} resolved against {@code prefix} when one is given (the gate's own
     * resolution, {@code ScopeMatcher.resolveScopeVariable}).
     *
     * <p>
     * ⚠ The entry's trailing type tag ({@code AVAL:N}, {@code AETERM:C}) is not part of the column
     * name: the gate demands {@code AVAL} present <em>and</em> numeric, so the guaranteed column is
     * {@code AVAL}. The tag is stripped by the gate's own parser
     * ({@link net.cumba.corej.core.exec.ScopeVariableEntry#withoutTypeTag}), never a copy of it —
     * until {@code PLAN-bugfix-engine-leftovers} EB3 (G-25) the tag was kept, so a column read
     * under a typed gate counted as possibly absent ({@link #mayAbsentFold} answered {@code true}
     * for a rule whose every read column the gate guarantees) and the corpus fold census added a
     * mock column literally named {@code AVAL:N}.
     * </p>
     *
     * @param rule
     *            the loaded rule
     * @param prefix
     *            the variable wildcard prefix to resolve {@code --} with, or {@code null} to keep
     *            the entries as written
     * @return the guaranteed names, in declaration order
     */
    public static Set<String> guaranteedPresent(Rule rule, @Nullable String prefix)
    {
        Set<String> out = new LinkedHashSet<>();
        VariableRequirement required = rule.effectiveVariableRequirement();
        if (required == null)
        {
            return out;
        }
        if (required.getAll() != null)
        {
            for (String entry : required.getAll())
            {
                out.add(resolvePrefix(gateColumn(entry), prefix));
            }
        }
        if (required.getAnyGroups() != null)
        {
            for (List<String> group : required.getAnyGroups())
            {
                if (group != null && group.size() == 1)
                {
                    out.add(resolvePrefix(gateColumn(group.getFirst()), prefix));
                }
            }
        }
        return out;
    }

    // ---- the census (P5) ---------------------------------------------------------------------

    /**
     * The outcome of {@link #absentTrueCapable} with every ungated column absent:
     * <ul>
     * <li>{@code capable} — some assignment of the enumerated leaves makes the fold TRUE <b>with an
     * absent column deciding it</b> (the same assignment is not TRUE absent-blind, P4): the
     * absent-column fold can report this rule, under {@code Message_Folded};</li>
     * <li>{@code absentLeafColumns} — the ungated columns the decided leaves read, as the Check
     * names them (what a folded message names);</li>
     * <li>{@code enumeratedLeaves} / {@code capped} — how many dataset-constant leaves were
     * enumerated, and whether the enumeration was cut off at {@link #ENUMERATION_CAP} (then
     * {@code capable} is {@code true} by policy, not by evaluation — provided some leaf is decided
     * by an absent column at all).</li>
     * </ul>
     *
     * @param capable
     *            whether the absent fold can decide the rule TRUE through an absent column
     * @param absentLeafColumns
     *            the absent columns the decided leaves read
     * @param enumeratedLeaves
     *            the number of dataset-constant leaves enumerated
     * @param capped
     *            whether the enumeration was skipped for exceeding the cap
     */
    public record AbsentFoldCensus(boolean capable, Set<String> absentLeafColumns,
            int enumeratedLeaves, boolean capped)
    {

        /** Defensive, unmodifiable copy of the column set (SpotBugs EI_EXPOSE_REP). */
        public AbsentFoldCensus
        {
            absentLeafColumns = java.util.Collections
                    .unmodifiableSet(new LinkedHashSet<>(absentLeafColumns));
        }
    }

    /**
     * P5 — the census verdict for one rule, evaluated against a context on which <b>exactly</b> the
     * columns the rule's gate guarantees ({@link #guaranteedPresent}) are present — the bare ones
     * in its table, the qualified ones of a declared join through that join's presence-only part
     * ({@link #censusContext}) — so that every other column the Check reads is absent. The rule
     * must be the specialised one (names concrete, {@code RuleSpecialiser.specialise} with the same
     * prefix the context carries) and the context is built by {@link #censusContext}.
     *
     * <p>
     * Leaf classes: a leaf the level calculus classifies {@code DATASET_WITH_ABSENT} on this
     * context (every column it reads absent, every other operand a literal or a pure function of
     * those) is <b>evaluated</b> exactly as the run-time fold evaluates it; a leaf that reads a
     * present column, a wildcard capture, the cursor or the joined rows is <b>undecided</b>; every
     * other leaf — a presence fact, a dataset fact, a {@code $}-reference, a library gate, a
     * column-status predicate over an absent column — is <b>enumerated</b> over both truth values,
     * which over-approximates every run-time context (the safe direction: a key demanded, never
     * withheld).
     * </p>
     *
     * @param specialised
     *            the specialised rule
     * @param ctx
     *            the census context ({@link #censusContext})
     * @return the census verdict
     */
    public static AbsentFoldCensus absentTrueCapable(Rule specialised, EvaluationContext ctx)
    {
        List<Expr> roots = compiledRoots(specialised);
        boolean capable = false;
        Set<String> columns = new LinkedHashSet<>();
        int enumerated = 0;
        boolean capped = false;
        for (Expr root : roots)
        {
            Census census = new Census(ctx);
            census.classify(root);
            enumerated = Math.max(enumerated, census.enumerated.size());
            for (Map.Entry<Expr, Census.LeafClass> e : census.classes.entrySet())
            {
                if (e.getValue() == Census.LeafClass.EVALUATED
                        || e.getValue() == Census.LeafClass.ENUMERATED_ABSENT)
                {
                    columns.addAll(census.absentColumnsOf(e.getKey()));
                }
            }
            if (census.enumerated.size() > ENUMERATION_CAP)
            {
                // Capped: capable by policy — but only where an absent column can decide a leaf
                // at all; a Check of presence facts and per-row reads never absent-folds.
                capped = true;
                capable |= census.anyAbsentLeaf();
                continue;
            }
            capable |= census.absentTrue(root);
        }
        return new AbsentFoldCensus(capable, Set.copyOf(columns), enumerated, capped);
    }

    /**
     * The per-column trigger analysis — what the collapse can actually <b>report</b> for this rule
     * (the message generator's and the coverage lint's population; C7 R2's {@code collapsible} is
     * the loader's weaker "has a leaf" shape):
     * <ul>
     * <li>{@code blank}: a plain {@code empty}-family leaf column X (outside
     * {@code keepRowFindings}) whose leaves, folded to their truth-table constant for a column
     * blank on every record ({@code empty} / {@code is_missing} TRUE, so {@code not empty} FALSE;
     * every other leaf undecided), leave the Check TRUE (every record fires: one finding, no
     * residual) or UNKNOWN (a residual some record must meet). A column whose blankness makes the
     * Check FALSE — the {@code not empty(X)} guard — never reports and is not a trigger: only a
     * polarity-live leaf (its constant, negated once per enclosing {@code Not}, TRUE) triggers,
     * exactly as at data time ({@code EmptyColumnCollapse.collectLive}).</li>
     * </ul>
     * An ABSENT column triggers exactly like a blank one when its leaf is polarity-live (owner
     * 2026-10-07); on the census context every ungated column is absent, so {@code blank} covers
     * both: the generator phrases an ungated trigger "absent or not populated".
     *
     * @param blank
     *            trigger column → TRUE (no residual) or UNKNOWN (a residual remains)
     */
    public record Triggers(Map<String, BroadcastFold.Verdict> blank)
    {

        /** Defensive, unmodifiable copy (SpotBugs EI_EXPOSE_REP). */
        public Triggers
        {
            blank = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(blank));
        }


        /** Whether the collapse can report this rule at all. */
        public boolean any()
        {
            return !blank.isEmpty();
        }
    }

    /**
     * The per-column trigger analysis of {@link Triggers}, on the census context
     * ({@link #censusContext}: the gated columns present, every other column absent).
     *
     * @param specialised
     *            the specialised rule
     * @param ctx
     *            the census context
     * @param keepRowFindings
     *            the resolved {@code Keep_Row_Findings} names
     * @return the triggers
     */
    public static Triggers triggers(Rule specialised, EvaluationContext ctx,
            Set<String> keepRowFindings)
    {
        Map<String, BroadcastFold.Verdict> blank = new java.util.LinkedHashMap<>();
        List<Expr> roots = compiledRoots(specialised);
        for (Expr root : roots)
        {
            // the same polarity-aware walk the runtime takes (EmptyColumnCollapse.collectLive),
            // every plain empty-family leaf column assumed blank on every record: every live leaf
            // is decided, and the columns named are ALL the live leaves — the refinement (owner
            // 2026-10-07) folds only when every one of them is decided at data time
            EmptyColumnCollapse.LiveLeaves acc = liveLeaves(root, keepRowFindings,
                    leaf -> gatedPresenceFact(leaf, ctx));
            if (!jointlyReportable(root, ctx, keepRowFindings))
            {
                // PLAN-corej-engine-followups-0e EF4 (b) (D14 / D18): the collapse folds only
                // when EVERY live leaf is decided — a Check that is FALSE with all of them blank
                // can never report, whatever one column alone leaves varying (the two blank tests
                // on the two columns of one pair). No trigger from this root.
                continue;
            }
            for (String x : acc.columns)
            {
                if (blank.containsKey(x))
                {
                    continue;
                }
                BroadcastFold.Verdict v = foldWith(root, leaf -> blankLeafVerdict(leaf, x));
                if (v != BroadcastFold.Verdict.FALSE)
                {
                    blank.put(x, v);
                }
            }
        }
        return new Triggers(blank);
    }


    /**
     * The live leaves of {@code root} on the census (every plain empty-family leaf column blank on
     * every record), with {@code presence} deciding which branches are dead.
     */
    private static EmptyColumnCollapse.LiveLeaves liveLeaves(Expr root, Set<String> keepRowFindings,
            java.util.function.Function<Expr, BroadcastFold.Verdict> presence)
    {
        EmptyColumnCollapse.LiveLeaves acc = new EmptyColumnCollapse.LiveLeaves();
        EmptyColumnCollapse.collectLive(root, false, keepRowFindings,
                // an empty-family leaf (empty / is_missing) is TRUE over a blank column
                (c, name) -> BroadcastFold.Verdict.TRUE,
                // MED-1: a branch is dead for the census only where it is dead in EVERY
                // dataset the rule runs on — a presence fact about a gated column
                branch -> foldWith(branch, presence), acc);
        return acc;
    }


    /**
     * EF4 (b)'s joint-fold gate: whether the collapse can report {@code root} at all — the Check
     * folded with <b>every</b> live leaf's column blank is not FALSE for <b>some</b> reachable
     * live-leaf set. ⚠ Conservative: the census holds a presence fact about an UNGATED column
     * {@code UNKNOWN} ({@link #gatedPresenceFact}), yet at run time that fact kills a branch and a
     * dead branch shrinks the live set — fewer columns to decide, so a collapse may become
     * possible. The branch-killing leaves are therefore enumerated both ways (as
     * {@link #absentTrueCapable} enumerates, under the gate's own
     * {@link #TRIGGER_ENUMERATION_CAP}); over the cap the triggers stand (the demand side errs
     * toward demanding); otherwise the triggers are dropped only when EVERY assignment folds FALSE
     * (or leaves nothing live — the collapse needs a live leaf).
     *
     * <p>
     * &#9873; <b>Every branch-killer, not only the {@code var_*} presence facts</b> (J-a fold,
     * review R3 MED, 2026-10-25). The runtime fold ({@code BroadcastFold.foldLeaf}) decides every
     * dataset-constant leaf — {@code ds_exists}, a dataset-fact comparison or boolean call, a
     * scalar {@code $}-reference, a library gate — and each of them kills a branch exactly as a
     * presence fact does. The gate enumerated the presence facts alone, so a trigger live only once
     * a {@code ds_exists} arm dies was dropped (the joint fold read the killer as UNKNOWN and both
     * arms blank FALSE). The leaves to enumerate are the census's own {@code ENUMERATED} class
     * ({@link Census#classify}: reads no present column, no cursor, no absent column), minus the
     * presence facts the gate itself decides ({@link #gatedPresenceFact}) — one classification,
     * shared with {@link #absentTrueCapable}, never a second list of function names.
     * </p>
     */
    private static boolean jointlyReportable(Expr root, EvaluationContext ctx,
            Set<String> keepRowFindings)
    {
        Map<String, Expr> facts = new java.util.LinkedHashMap<>();
        collectBranchKillers(root, ctx, facts);
        if (facts.size() > TRIGGER_ENUMERATION_CAP)
        {
            return true;
        }
        List<String> keys = List.copyOf(facts.keySet());
        for (int bits = 0; bits < 1 << keys.size(); bits++)
        {
            final int assignment = bits;
            java.util.function.Function<Expr, BroadcastFold.Verdict> presence = leaf ->
            {
                int i = keys.indexOf(net.cumba.corej.core.expr.ExpressionPrinter.print(leaf));
                if (i >= 0 && facts.get(keys.get(i)) != null)
                {
                    return (assignment & 1 << i) != 0 ? BroadcastFold.Verdict.TRUE
                            : BroadcastFold.Verdict.FALSE;
                }
                return gatedPresenceFact(leaf, ctx);
            };
            Set<String> live = liveLeaves(root, keepRowFindings, presence).columns;
            if (live.isEmpty())
            {
                continue;
            }
            BroadcastFold.Verdict joint = foldWith(root, leaf ->
            {
                BroadcastFold.Verdict v = blankLeafVerdict(leaf, live);
                return v != BroadcastFold.Verdict.UNKNOWN ? v : presence.apply(leaf);
            });
            if (joint != BroadcastFold.Verdict.FALSE)
            {
                return true;
            }
        }
        return false;
    }


    /**
     * The branch-killing leaves of {@code root} the census cannot decide — every leaf the
     * {@link Census} classifies {@code ENUMERATED} (dataset-constant at run time: a presence fact,
     * {@code ds_exists}, a dataset fact, a {@code $}-reference, a library gate) except a presence
     * fact about a GATED column, which {@link #gatedPresenceFact} decides for the census — keyed by
     * their printed form so one leaf written in two branches is one bit. A leaf reading an absent
     * column ({@code ENUMERATED_ABSENT}) is not a killer here: the blank fold reads its column, and
     * a non-{@code empty}-family leaf over it stays UNKNOWN as before.
     */
    private static void collectBranchKillers(Expr root, EvaluationContext ctx,
            Map<String, Expr> out)
    {
        Census census = new Census(ctx);
        census.classify(root);
        for (Expr leaf : census.enumerated)
        {
            if (census.classes.get(leaf) != Census.LeafClass.ENUMERATED)
            {
                continue;
            }
            if (leaf instanceof Expr.Call c && BroadcastFold.isExistsCall(c)
                    && c.name().startsWith("var_")
                    && gatedPresenceFact(c, ctx) != BroadcastFold.Verdict.UNKNOWN)
            {
                continue; // decided by the gate, not enumerated
            }
            out.putIfAbsent(net.cumba.corej.core.expr.ExpressionPrinter.print(leaf), leaf);
        }
    }


    /**
     * The compiled roots the census and the trigger analysis fold: the per-level expressions where
     * the rule declares check levels, else the single compiled Check. Always the compiled form
     * (PACK 4 review LOW-2): a nested {@code all} / {@code any} / {@code not} authored Check keeps
     * its combinators and its negation here, which the flattened {@link #authoredConditions name
     * walk} loses — that walk serves name collection only.
     */
    static List<Expr> compiledRoots(Rule specialised)
    {
        List<Expr> roots = new ArrayList<>();
        if (specialised.getCheckLevelExprs() != null)
        {
            roots.addAll(specialised.getCheckLevelExprs().values());
        }
        else if (specialised.getCheckExpr() != null)
        {
            roots.add(specialised.getCheckExpr());
        }
        if (roots.isEmpty())
        {
            // no compiled Check (a rule the native compiler declined, e.g. the shipped ADaM
            // template rules CDISC-AD0304, CDISC-AD0377 and PMDA-AD0133B): the authored leaves
            for (CheckConditionExpression ce : authoredConditions(specialised))
            {
                roots.add(ce.expr());
            }
        }
        return roots;
    }


    /**
     * The verdict of a {@code var_exists} leaf over a column the rule GATES (present on the census
     * context, so present in every dataset the rule runs on), else {@code UNKNOWN}: a presence fact
     * about an ungated column differs from dataset to dataset and must not kill a branch for the
     * census (PACK 4 confirmation MED-1).
     */
    private static BroadcastFold.Verdict gatedPresenceFact(Expr leaf, EvaluationContext ctx)
    {
        if (!(leaf instanceof Expr.Call c) || !BroadcastFold.isExistsCall(c)
                || !c.name().startsWith("var_"))
        {
            return BroadcastFold.Verdict.UNKNOWN;
        }
        String name = switch (c.args().get(0))
        {
        case Expr.Ref r -> r.name();
        case Expr.Lit lit when lit.value() instanceof String str -> str;
        default -> null;
        };
        if (name == null || name.contains("${") || name.indexOf('*') >= 0
                || BroadcastFold.bindColumnLevel(name, ctx) != BroadcastFold.BindColumnLevel.ROW)
        {
            return BroadcastFold.Verdict.UNKNOWN;
        }
        return BroadcastFold.fold(c, ctx, false, true);
    }


    /** A plain empty-family leaf over {@code x}: its truth-table constant for a blank column. */
    private static BroadcastFold.Verdict blankLeafVerdict(Expr leaf, String x)
    {
        return blankLeafVerdict(leaf, Set.of(x));
    }


    /**
     * A plain empty-family leaf over one of {@code columns}: its truth-table constant for a column
     * blank on every record ({@code empty} / {@code is_missing} TRUE, the rest FALSE), whatever its
     * polarity; {@code UNKNOWN} for every other leaf.
     */
    private static BroadcastFold.Verdict blankLeafVerdict(Expr leaf, Set<String> columns)
    {
        if (leaf instanceof Expr.Call c)
        {
            String name = EmptyColumnCollapse.plainColumnLeaf(c);
            if (name != null && containsIgnoreCase(columns, name))
            {
                return BroadcastFold.Verdict.TRUE; // empty / is_missing over a blank column
            }
        }
        return BroadcastFold.Verdict.UNKNOWN;
    }


    /** Kleene fold of a tree with a leaf oracle. */
    private static BroadcastFold.Verdict foldWith(Expr e,
            java.util.function.Function<Expr, BroadcastFold.Verdict> leaf)
    {
        return switch (e)
        {
        case Expr.And and ->
        {
            boolean unknown = false;
            for (Expr p : and.parts())
            {
                BroadcastFold.Verdict v = foldWith(p, leaf);
                if (v == BroadcastFold.Verdict.FALSE)
                {
                    yield BroadcastFold.Verdict.FALSE;
                }
                unknown |= v == BroadcastFold.Verdict.UNKNOWN;
            }
            yield unknown ? BroadcastFold.Verdict.UNKNOWN : BroadcastFold.Verdict.TRUE;
        }
        case Expr.Or or ->
        {
            boolean unknown = false;
            for (Expr p : or.parts())
            {
                BroadcastFold.Verdict v = foldWith(p, leaf);
                if (v == BroadcastFold.Verdict.TRUE)
                {
                    yield BroadcastFold.Verdict.TRUE;
                }
                unknown |= v == BroadcastFold.Verdict.UNKNOWN;
            }
            yield unknown ? BroadcastFold.Verdict.UNKNOWN : BroadcastFold.Verdict.FALSE;
        }
        case Expr.Not not -> switch (foldWith(not.inner(), leaf))
        {
        case TRUE -> BroadcastFold.Verdict.FALSE;
        case FALSE -> BroadcastFold.Verdict.TRUE;
        case UNKNOWN -> BroadcastFold.Verdict.UNKNOWN;
        };
        default -> leaf.apply(e);
        };
    }


    /**
     * The evaluation context the census runs in: {@code table} (the gated columns only, any row
     * count), the rule's own type expectations (so an absent numeric-expected column reads
     * {@code MIS}, D76), the wildcard prefixes, no variables — and, per dataset whose qualified
     * columns the gate guarantees ({@code Variables.All: DS.DSUSCHFL}) and which a
     * non-{@code Child} {@code Match_Datasets} entry declares, one presence-only join carrying
     * exactly those columns ({@link CensusJoins}), every other column of it absent. No other join.
     *
     * <p>
     * ⚠ Why the joins (engine gap EG-CG-W5R-2): the level calculus answers a qualified name from
     * the join map alone ({@link BroadcastFold#bindColumnLevel}), so with no join a gated
     * {@code DS.DSUSCHFL} read ABSENT here while {@link #mayAbsentFold} and {@link #refusals} count
     * it present ({@link #guaranteedPresent}) — the census demanded a key the loader refuses
     * ({@code COREJ-SEND-0962} once its {@code not empty(DS.DSDECOD)} guard went). The census's
     * presence is now the gate's presence, for bare and qualified columns alike; the caller's
     * {@code table} still carries the bare ones only.
     * </p>
     *
     * @param specialised
     *            the specialised rule
     * @param table
     *            a table carrying exactly {@link #guaranteedPresent}'s bare columns
     * @param prefix
     *            the variable wildcard prefix the rule was specialised with
     * @return the context
     */
    public static EvaluationContext censusContext(Rule specialised, IDataTable table, String prefix)
    {
        TypeExpectations expectations = TypeExpectations.forRule(specialised);
        return EvaluationContext.builder().table(table)
                .numericExpectedColumns(expectations.numericDefaultColumns())
                .numericExpectedDynamicSites(expectations.numericDynamicSites())
                .domainPrefix(prefix).variableWildcardPrefix(prefix)
                .domainName(table.getMetaData().getName())
                .evaluationDomain(specialised.getEvaluationDomain())
                .mergedView(CensusJoins.view(table, gatedQualifiedColumns(specialised, prefix)))
                .build();
    }


    /**
     * The gate's qualified columns ({@link #guaranteedPresent} entries {@code J.X}) by qualifier
     * {@code J}, both matched ignoring letter case as the gate compares — the parts the census
     * stands for ({@link #censusContext}). Only a qualifier a non-{@code Child}
     * {@code Match_Datasets} entry names (ignoring case) gets a part (RV-FOLD MED-1): at run time
     * an undeclared qualifier has no join, so its columns read the not-supplied marker whatever the
     * gate says, and a {@code Child} parent has a part only where a row points at it — those stay
     * absent here, the direction that demands the key rather than withholding it.
     */
    private static Map<String, Set<String>> gatedQualifiedColumns(Rule specialised,
            @Nullable String prefix)
    {
        Set<String> declared = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        if (specialised.getMatchDatasets() != null)
        {
            for (MatchDataset m : specialised.getMatchDatasets())
            {
                if (m != null && m.getName() != null && !Boolean.TRUE.equals(m.getChild()))
                {
                    declared.add(m.getName());
                }
            }
        }
        Map<String, Set<String>> out = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (String gated : guaranteedPresent(specialised, prefix))
        {
            int dot = gated.indexOf('.');
            if (dot > 0 && dot < gated.length() - 1 && declared.contains(gated.substring(0, dot)))
            {
                out.computeIfAbsent(gated.substring(0, dot),
                        _ -> new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER))
                        .add(gated.substring(dot + 1));
            }
        }
        return out;
    }

    /** One census evaluation over one root: leaf classification, memoised leaf verdicts. */
    private static final class Census
    {

        enum LeafClass
        {
            /** Decided by absent columns alone: evaluated as the runtime fold evaluates it. */
            EVALUATED,
            /** Reads a present column, a capture or a cursor: never decided here. */
            UNDECIDED,
            /** A dataset fact reading no column: enumerated, and decided absent-blind too. */
            ENUMERATED,
            /**
             * Enumerated, but reads an absent column beside a {@code $}-reference or a fact: at run
             * time it is the absent arm's leaf (a scalar binding makes it dataset-level by
             * absence), so absent-blind it is UNKNOWN.
             */
            ENUMERATED_ABSENT
        }

        private final EvaluationContext ctx;

        private final IdentityHashMap<Expr, LeafClass> classes = new IdentityHashMap<>();

        private final IdentityHashMap<Expr, Boolean> evaluated = new IdentityHashMap<>();

        /** The enumerated leaves in encounter order — the bit positions of an assignment. */
        private final List<Expr> enumerated = new ArrayList<>();

        Census(EvaluationContext ctx)
        {
            this.ctx = ctx;
        }


        void classify(Expr e)
        {
            switch (e)
            {
            case Expr.And and -> and.parts().forEach(this::classify);
            case Expr.Or or -> or.parts().forEach(this::classify);
            case Expr.Not not -> classify(not.inner());
            default ->
            {
                LeafClass c = classifyLeaf(e);
                classes.put(e, c);
                if (c == LeafClass.ENUMERATED || c == LeafClass.ENUMERATED_ABSENT)
                {
                    enumerated.add(e);
                }
            }
            }
        }


        private LeafClass classifyLeaf(Expr leaf)
        {
            if (enumeratesAPart(leaf))
            {
                return LeafClass.UNDECIDED;
            }
            if (BroadcastFold.absentColumnLeafLevel(leaf,
                    ctx) == BroadcastFold.AbsentLeafLevel.DATASET_WITH_ABSENT
                    && NativeExprEvaluator.isSupported(leaf))
            {
                evaluated.put(leaf, NativeExprEvaluator.evaluateBroadcast(leaf, ctx));
                return LeafClass.EVALUATED;
            }
            if (readsPresentOrCursor(leaf))
            {
                return LeafClass.UNDECIDED;
            }
            return absentColumnsOf(leaf).isEmpty() ? LeafClass.ENUMERATED
                    : LeafClass.ENUMERATED_ABSENT;
        }


        /**
         * Whether the leaf holds a {@code find_vars} call that may enumerate the columns of a
         * presence-only part ({@link CensusJoins}): a literal qualified entry whose qualifier has a
         * part, or a computed entry while any part exists (it may name one). A part knows only the
         * gated columns — the joined dataset's other columns differ from study to study — so the
         * enumeration is data, never decided here (RV-FOLD LOW-1); an entry naming a dataset with
         * no part enumerates nothing, as at run time, and stays evaluable.
         */
        private boolean enumeratesAPart(Expr e)
        {
            return switch (e)
            {
            case Expr.Call c ->
            {
                if (net.cumba.corej.core.exec.FindVars.NAME.equals(c.name()) && !c.args().isEmpty())
                {
                    Expr entry = c.args().getFirst();
                    if (!(entry instanceof Expr.Lit lit && lit.value() instanceof String text))
                    {
                        if (!ctx.joins().isEmpty())
                        {
                            yield true;
                        }
                    }
                    else
                    {
                        // the entry as find_vars itself parses it (FindVars.names)
                        String qualifier = net.cumba.corej.core.exec.ScopeVariableEntry.parse(text)
                                .qualifier();
                        if (qualifier != null && ctx.joins().containsKey(qualifier))
                        {
                            yield true;
                        }
                    }
                }
                yield c.args().stream().anyMatch(this::enumeratesAPart)
                        || c.kwargs().values().stream().anyMatch(this::enumeratesAPart);
            }
            case Expr.Not not -> enumeratesAPart(not.inner());
            case Expr.And and -> and.parts().stream().anyMatch(this::enumeratesAPart);
            case Expr.Or or -> or.parts().stream().anyMatch(this::enumeratesAPart);
            case Expr.Binary b -> enumeratesAPart(b.left()) || enumeratesAPart(b.right());
            case Expr.Lit lit -> lit.kind() == Expr.LitKind.LIST
                    && lit.value() instanceof List<?> items
                    && items.stream().anyMatch(i -> i instanceof Expr x && enumeratesAPart(x));
            case Expr.Ref _ -> false;
            };
        }


        /** The columns the leaf reads that are absent on this context. */
        Set<String> absentColumnsOf(Expr leaf)
        {
            Set<String> out = new LinkedHashSet<>();
            for (String name : readColumnNames(leaf))
            {
                if (name.indexOf('*') < 0 && BroadcastFold.bindColumnLevel(name,
                        ctx) == BroadcastFold.BindColumnLevel.DATASET_ABSENT)
                {
                    out.add(name);
                }
            }
            return out;
        }


        /**
         * Whether some leaf is decided by an absent column here (evaluated or absent-enumerated).
         */
        boolean anyAbsentLeaf()
        {
            for (LeafClass c : classes.values())
            {
                if (c == LeafClass.EVALUATED || c == LeafClass.ENUMERATED_ABSENT)
                {
                    return true;
                }
            }
            return false;
        }


        /**
         * Whether the leaf reads something that is per row (or per variable) on this context: a
         * bare column the table carries (or a name the level calculus leaves at row level), a
         * wildcard capture, the cursor, the joined rows, a call that reads the row beyond its
         * operands ({@code BroadcastFold.readsTheRow}), or a column-status / whole-column verdict
         * over a present column. A presence predicate's argument is a name, not a read.
         */
        private boolean readsPresentOrCursor(Expr e)
        {
            return switch (e)
            {
            case Expr.Ref r -> switch (r.kind())
            {
            case COLUMN, DOTTED_REF -> BroadcastFold.bindColumnLevel(r.name(),
                    ctx) == BroadcastFold.BindColumnLevel.ROW;
            case OPERATION_REF -> false; // a $-binding: a scalar at run time, enumerated
            // a wildcard capture, the matched flag, a builtin cursor: per row (or per variable)
            case WILDCARD_COLUMN, MATCHED_FLAG, BUILTIN -> true;
            };
            case Expr.Lit lit -> lit.kind() == Expr.LitKind.LIST
                    && lit.value() instanceof List<?> items
                    && items.stream().anyMatch(i -> i instanceof Expr x && readsPresentOrCursor(x));
            case Expr.Not not -> readsPresentOrCursor(not.inner());
            case Expr.And and -> and.parts().stream().anyMatch(this::readsPresentOrCursor);
            case Expr.Or or -> or.parts().stream().anyMatch(this::readsPresentOrCursor);
            case Expr.Binary b -> readsPresentOrCursor(b.left()) || readsPresentOrCursor(b.right());
            case Expr.Call c ->
            {
                String name = c.name();
                boolean cursorNullary = ("value".equals(name) || "varname".equals(name))
                        && c.args().isEmpty() && c.kwargs().isEmpty();
                if (cursorNullary || net.cumba.corej.core.exec.JoinedRowFold.isQuantifier(name)
                        || BroadcastFold.readsTheRow(c))
                {
                    // (a call that reads the row beyond its operands is per row whatever they
                    // hold — the run-time fold's own predicate since LE13 review A MED-1, so the
                    // census never enumerates CDISC-CG0262's inconsistent_enumerated_columns(TSVAL)
                    // as absent-TRUE-capable)
                    yield true;
                }
                if (BroadcastFold.isExistsCall(c))
                {
                    yield false; // a name argument, decided by presence — enumerated
                }
                if (BroadcastFold.isBroadcastColumnPredicate(c)
                        || BroadcastFold.isWholeColumnVerdictCall(c))
                {
                    // one dataset-wide fact about a column: per row only when the column is there
                    yield c.args().stream().anyMatch(this::readsPresentOrCursor);
                }
                yield c.args().stream().anyMatch(this::readsPresentOrCursor)
                        || c.kwargs().values().stream().anyMatch(this::readsPresentOrCursor);
            }
            };
        }


        /**
         * Over every assignment of the enumerated leaves: whether some assignment is TRUE with the
         * evaluated (absent-decided) leaves counted and not TRUE with them blind — an absent column
         * decided it (P4's discriminator).
         */
        boolean absentTrue(Expr root)
        {
            boolean[] found = new boolean[1];
            assign(root, 0, 0L, found);
            return found[0];
        }


        /**
         * Folds {@code root} under every assignment of the enumerated leaves from {@code leaf} on,
         * the leaves below it fixed by {@code bits}: both truth values of one leaf per level, so
         * the walk is exactly as deep as there are enumerated leaves.
         */
        private void assign(Expr root, int leaf, long bits, boolean[] found)
        {
            if (leaf == enumerated.size())
            {
                BroadcastFold.Verdict full = fold(root, bits, false);
                if (full == BroadcastFold.Verdict.TRUE
                        && fold(root, bits, true) != BroadcastFold.Verdict.TRUE)
                {
                    found[0] = true;
                }
                return;
            }
            assign(root, leaf + 1, bits, found);
            assign(root, leaf + 1, bits | (1L << leaf), found);
        }


        private BroadcastFold.Verdict fold(Expr e, long bits, boolean blind)
        {
            return switch (e)
            {
            case Expr.And and ->
            {
                boolean unknown = false;
                for (Expr p : and.parts())
                {
                    BroadcastFold.Verdict v = fold(p, bits, blind);
                    if (v == BroadcastFold.Verdict.FALSE)
                    {
                        yield BroadcastFold.Verdict.FALSE;
                    }
                    unknown |= v == BroadcastFold.Verdict.UNKNOWN;
                }
                yield unknown ? BroadcastFold.Verdict.UNKNOWN : BroadcastFold.Verdict.TRUE;
            }
            case Expr.Or or ->
            {
                boolean unknown = false;
                for (Expr p : or.parts())
                {
                    BroadcastFold.Verdict v = fold(p, bits, blind);
                    if (v == BroadcastFold.Verdict.TRUE)
                    {
                        yield BroadcastFold.Verdict.TRUE;
                    }
                    unknown |= v == BroadcastFold.Verdict.UNKNOWN;
                }
                yield unknown ? BroadcastFold.Verdict.UNKNOWN : BroadcastFold.Verdict.FALSE;
            }
            case Expr.Not not -> switch (fold(not.inner(), bits, blind))
            {
            case TRUE -> BroadcastFold.Verdict.FALSE;
            case FALSE -> BroadcastFold.Verdict.TRUE;
            case UNKNOWN -> BroadcastFold.Verdict.UNKNOWN;
            };
            default -> switch (java.util.Objects.requireNonNull(classes.get(e),
                    "unclassified leaf"))
            {
            case EVALUATED -> blind ? BroadcastFold.Verdict.UNKNOWN
                    : Boolean.TRUE.equals(evaluated.get(e)) ? BroadcastFold.Verdict.TRUE
                            : BroadcastFold.Verdict.FALSE;
            case ENUMERATED -> ((bits >> enumerated.indexOf(e)) & 1L) == 1L
                    ? BroadcastFold.Verdict.TRUE
                    : BroadcastFold.Verdict.FALSE;
            case ENUMERATED_ABSENT -> blind ? BroadcastFold.Verdict.UNKNOWN
                    : ((bits >> enumerated.indexOf(e)) & 1L) == 1L ? BroadcastFold.Verdict.TRUE
                            : BroadcastFold.Verdict.FALSE;
            case UNDECIDED -> BroadcastFold.Verdict.UNKNOWN;
            };
            };
        }
    }

    // ---- expression walks (shared with EmptyColumnCollapse) ---------------------------------

    /**
     * The {@code empty}-family leaves over a plain column reference (bare or {@code --}-templated,
     * never dotted, never a {@code $}-binding) of every authored level, minus the columns
     * {@code Keep_Row_Findings} names as written — the collapse triggers C7 R2 (a) asks for.
     */
    private static Set<String> collapsibleLeafNames(Rule rule)
    {
        Set<String> keep = keepRowFindingsAsWritten(rule.getOutcome());
        Set<String> leaves = new LinkedHashSet<>();
        for (CheckConditionExpression ce : authoredConditions(rule))
        {
            for (String name : plainColumnLeafNames(ce.expr()))
            {
                if (!containsIgnoreCase(keep, name))
                {
                    leaves.add(name);
                }
            }
        }
        return leaves;
    }


    private static boolean readsVariableCursor(Rule rule)
    {
        Domain domain = rule.getEvaluationDomain();
        return domain != null && domain.varCursor();
    }


    /**
     * The column names (as written) of every {@code empty}-family leaf whose argument is a plain
     * column reference — bare or {@code --}-templated, never dotted, never a {@code $}-binding.
     *
     * @param e
     *            the expression
     * @return the names, in encounter order
     */
    public static Set<String> plainColumnLeafNames(Expr e)
    {
        Set<String> out = new LinkedHashSet<>();
        collectLeafNames(e, out);
        return out;
    }


    private static void collectLeafNames(Expr e, Set<String> out)
    {
        switch (e)
        {
        case Expr.Not not -> collectLeafNames(not.inner(), out);
        case Expr.And and -> and.parts().forEach(p -> collectLeafNames(p, out));
        case Expr.Or or -> or.parts().forEach(p -> collectLeafNames(p, out));
        case Expr.Binary b ->
        {
            collectLeafNames(b.left(), out);
            collectLeafNames(b.right(), out);
        }
        case Expr.Call c ->
        {
            if (net.cumba.corej.core.exec.JoinedRowFold.isQuantifier(c.name())
                    || EmptyColumnCollapse.readsAnotherTable(c))
            {
                // the same exclusions as the data-time walk (EmptyColumnCollapse): a quantifier
                // body, and a target-table reader's arguments (MED-2)
                return;
            }
            String name = EmptyColumnCollapse.plainColumnLeaf(c);
            if (name != null)
            {
                out.add(name);
            }
            c.args().forEach(a -> collectLeafNames(a, out));
            c.kwargs().values().forEach(a -> collectLeafNames(a, out));
        }
        // a list literal's items, like any other position (CJ-2 C10, BF-Q1 (a))
        case Expr.Lit lit when lit.kind() == Expr.LitKind.LIST -> ((List<?>) lit.value())
                .forEach(item -> collectLeafNames((Expr) item, out));
        default ->
        {
            // a reference or a scalar literal
        }
        }
    }


    /**
     * Every column reference an expression reads, as written: bare, {@code --}-templated and dotted
     * names alike, the name arguments of the presence predicates included (for the
     * {@code Keep_Row_Findings} read check, which compares against everything the Check names).
     *
     * @param e
     *            the expression
     * @return the names, in encounter order
     */
    public static Set<String> referencedColumnNames(Expr e)
    {
        Set<String> out = new LinkedHashSet<>();
        collectReferences(e, out, false);
        return out;
    }


    /**
     * Every column the expression <b>reads</b>, as written — {@link #referencedColumnNames} minus
     * the name arguments of the presence and column-status predicates, which test a name rather
     * than read a column (P2's "every column its Check reads"), and minus a foreign reader's own
     * columns, which are not reads of the evaluated dataset ({@code domain=} calls but their
     * {@code group=}, {@code referenced_record_count}'s {@code filter=},
     * {@code referenced_key_is_unique}'s keys; {@code PLAN-fold-lint-foreign-filter-columns} D-F1).
     *
     * @param e
     *            the expression
     * @return the names, in encounter order
     */
    public static Set<String> readColumnNames(Expr e)
    {
        Set<String> out = new LinkedHashSet<>();
        collectReferences(e, out, true);
        return out;
    }


    private static void collectReferences(Expr e, Set<String> out, boolean readsOnly)
    {
        switch (e)
        {
        case Expr.Ref r ->
        {
            if (r.kind() == OperandKind.COLUMN || r.kind() == OperandKind.WILDCARD_COLUMN
                    || r.kind() == OperandKind.DOTTED_REF)
            {
                out.add(r.name());
            }
        }
        case Expr.Not not -> collectReferences(not.inner(), out, readsOnly);
        case Expr.And and -> and.parts().forEach(p -> collectReferences(p, out, readsOnly));
        case Expr.Or or -> or.parts().forEach(p -> collectReferences(p, out, readsOnly));
        case Expr.Binary b ->
        {
            collectReferences(b.left(), out, readsOnly);
            collectReferences(b.right(), out, readsOnly);
        }
        case Expr.Call c ->
        {
            if (readsOnly && (BroadcastFold.isExistsCall(c)
                    || BroadcastFold.isBroadcastColumnPredicate(c)))
            {
                return;
            }
            if (readsOnly)
            {
                primaryParts(c).forEach(a -> collectReferences(a, out, true));
                return;
            }
            c.args().forEach(a -> collectReferences(a, out, false));
            c.kwargs().values().forEach(a -> collectReferences(a, out, false));
        }
        // a list literal's items: a column inside a list, a group=[…] / keys=[…] member, is
        // read like any other (CJ-2 C10, BF-Q1 (a); e.g. keys=[coalesce(--MODIFY, --TERM)])
        case Expr.Lit lit when lit.kind() == Expr.LitKind.LIST -> ((List<?>) lit.value())
                .forEach(item -> collectReferences((Expr) item, out, readsOnly));
        // a sided group= member {left: X, right: Y} (legal only under a domain= call's group=):
        // the left side is read on the evaluated dataset, the right side is the grouped dataset's
        // own column — a read only "as written" (review LOW 2026-10-31: it read as no column)
        case Expr.Lit lit when lit.kind() == Expr.LitKind.SIDED ->
        {
            Expr.SidedKey key = (Expr.SidedKey) lit.value();
            collectReferences(key.left(), out, readsOnly);
            if (!readsOnly)
            {
                collectReferences(key.right(), out, false);
            }
        }
        case Expr.Lit _ ->
        {
            // a scalar literal reads no column
        }
        }
    }


    /**
     * The parts of a call that read the EVALUATED dataset, in argument then keyword order
     * ({@code PLAN-fold-lint-foreign-filter-columns} D-F1). A foreign reader's own columns are
     * skipped: (i) of a call carrying {@code domain=}, every part but {@code group=} (its key is
     * read on the evaluated dataset too) — the {@code domain=} value included; (ii)
     * {@code referenced_record_count}'s {@code filter=} (read on the referenced dataset; keyword
     * only, a positional filter is refused at load); (iii) {@code referenced_key_is_unique}'s keys,
     * keyword or positional
     * ({@link net.cumba.corej.core.exec.ReferencedKeyUniqueness#withoutKeys}). Everything else is a
     * primary read: {@code record_count(filter=…)} without {@code domain=} counts the evaluated
     * dataset.
     */
    private static List<Expr> primaryParts(Expr.Call c)
    {
        Map<String, Expr> kwargs = c.kwargs();
        if (kwargs.containsKey(net.cumba.corej.core.exec.GroupedAggregate.DOMAIN_PARAMETER))
        {
            Expr group = kwargs.get(net.cumba.corej.core.exec.GroupedAggregate.GROUP_PARAMETER);
            return group == null ? List.of() : List.of(group);
        }
        List<Expr> parts = new ArrayList<>(c.args());
        if (net.cumba.corej.core.exec.ReferencedRecordCount.NAME.equals(c.name()))
        {
            kwargs.forEach((name, value) ->
            {
                if (!net.cumba.corej.core.exec.ReferencedRecordCount.FILTER_PARAMETER.equals(name))
                {
                    parts.add(value);
                }
            });
            return parts;
        }
        parts.addAll(kwargs.values());
        return net.cumba.corej.core.exec.ReferencedKeyUniqueness.NAME.equals(c.name())
                ? net.cumba.corej.core.exec.ReferencedKeyUniqueness.withoutKeys(c, parts)
                : parts;
    }


    /**
     * The authored expression leaves, nested forms flattened — for NAME collection only
     * ({@link #mayAbsentFold}, {@link #keepRowFindingsErrors}); anything that folds reads
     * {@link #compiledRoots} (PACK 4 review LOW-2).
     */
    static List<CheckConditionExpression> authoredConditions(Rule rule)
    {
        List<CheckConditionExpression> out = new ArrayList<>();
        for (LevelCheck level : rule.effectiveCheckLevels().values())
        {
            collectExpressions(level.condition(), out);
        }
        return out;
    }


    /**
     * Every expression leaf of an authored condition, the nested {@code all} / {@code any} /
     * {@code not} forms walked (the shipped corpus is expression-only since typed-expression phase
     * 7, but a fixture or a custom package may still nest, and a nested Check read as "reads no
     * column" refused {@code Message_Folded} on a rule that folds — measured 2026-10-07,
     * {@code NativeGuardFallthroughParityTest}).
     */
    private static void collectExpressions(@Nullable CheckCondition condition,
            List<CheckConditionExpression> out)
    {
        switch (condition)
        {
        case CheckConditionExpression ce -> out.add(ce);
        case CheckConditionAll all -> all.getConditions().forEach(c -> collectExpressions(c, out));
        case CheckConditionAny any -> any.getConditions().forEach(c -> collectExpressions(c, out));
        case CheckConditionNot not -> collectExpressions(not.getCondition(), out);
        case null ->
                {
                }
        }
    }


    static Set<String> keepRowFindingsAsWritten(@Nullable Outcome outcome)
    {
        Set<String> out = new LinkedHashSet<>();
        if (outcome != null && outcome.getKeepRowFindings() != null)
        {
            for (String entry : outcome.getKeepRowFindings())
            {
                if (entry != null && !entry.isBlank())
                {
                    out.add(entry.trim());
                }
            }
        }
        return out;
    }


    static boolean containsIgnoreCase(Collection<String> names, String name)
    {
        for (String n : names)
        {
            if (n.equalsIgnoreCase(name))
            {
                return true;
            }
        }
        return false;
    }


    /** A gate entry's column as the gate reads it: trimmed, without its valid type tag (EB3). */
    private static String gateColumn(String entry)
    {
        return net.cumba.corej.core.exec.ScopeVariableEntry.withoutTypeTag(entry.trim());
    }


    private static String resolvePrefix(String entry, @Nullable String prefix)
    {
        return prefix != null && entry.startsWith("--") ? prefix + entry.substring(2) : entry;
    }
}
