package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Rule;
import org.jspecify.annotations.Nullable;

/**
 * Step 3 of {@code plans/done/PLAN-absent-required-dataset-skip.md} (`Fix #222`) — <b>an absent
 * dataset whose absence the run already reports must SILENCE its dependants instead of
 * flooding.</b>
 *
 * <h2>The ruling</h2> A rule that reads a foreign dataset <i>D</i> yields no finding from that
 * reading when <i>D</i> is absent — <b>iff the run already ships a rule whose whole Check is a bare
 * presence test on <i>D</i></b>. Then, and only then, the absence is reported exactly once by the
 * rule that exists to report it, instead of N times by every dependant that could not be evaluated.
 *
 * <h2>The precondition is DERIVED, never listed</h2> {@link #reportedDatasets(Collection)} walks
 * the rules of the run and asks each one <i>"is your entire Check a bare presence test, and on
 * which dataset?"</i> ({@link #barePresenceDataset(Rule)}). A hard-coded dataset table would rot
 * the moment a package changes; this cannot. The presence fact the guarantee rests on is literally
 * the same predicate the presence rule evaluates —
 * {@link OperatorRegistry#existsAsDataset(EvaluationContext, String)} is
 * {@code resolver.resolve(name) != null} — widened by {@code Fix #358} (D7) so a <em>split</em>
 * domain — and, since {@code PLAN-split-supp-resolution}, a split {@code SUPP<domain>} /
 * {@code SQAP<xx>} family — counts as present on <b>both</b> sides
 * ({@code SplitDomainResolution.isPresentAsDomain}; here scoped to the candidates whose readers
 * were widened: {@code Match_Datasets} names, dotted references and the {@code domain=} of a
 * registry call, in the Check and in the compiled bindings) — which is what {@link #decide} tests —
 * so SKIP engages exactly when the presence rule fires, never when it does not. Since runbook W8
 * there is no exception left: the one this paragraph used to state — a candidate referenced only
 * via an {@code Operations[].domain}, whose operation resolved by exact name — went with the
 * operation surface, and every {@code domain=} reader resolves a split family to its union
 * ({@code SplitDomainResolution.resolveTableOrThrow}; an un-unionable family ERRORs the rule —
 * ruling 1, D-W7-17). A future reader that resolves exact must re-open the exception here (mirror,
 * never weaken — {@code PLAN-match-datasets-split-union.md} §9).
 *
 * <h2>⚠ SKIP is scoped to the DEPENDENCY, not to the rule (K5b)</h2> Skipping the whole rule would
 * discard branches that never touched the absent dataset. The worked example is
 * {@code CDISC-CG0007} / {@code FDA-SD1085}:
 *
 * <pre>
 * all[ any[ (--DTC incomplete) , (DM.RFSTDTC incomplete) ] , --DY not empty ]
 * </pre>
 *
 * The first disjunct is entirely local — <i>"--DY is populated but --DTC is an incomplete date"</i>
 * is a real defect with nothing to do with DM — so a rule-granular SKIP would delete a genuine
 * finding. {@link #suppress} therefore rewrites only the boolean leaves that <em>read</em> the
 * absent dataset to {@code false} (<i>"this branch cannot contribute a finding"</i>) and folds the
 * tree:
 * <ul>
 * <li>an {@code and} with a suppressed conjunct collapses to {@code false} — the rule could not be
 * evaluated at all, so it reports {@link RuleExecutionStatus#SKIPPED};</li>
 * <li>an {@code or} simply drops its suppressed disjuncts — surviving siblings still evaluate, and
 * the rule reports normally.</li>
 * </ul>
 * A {@code not} is opaque: if anything under it reads the absent dataset the whole negation is
 * suppressed, because {@code not(unevaluable)} must not be read as {@code true}.
 *
 * <h2>The intent opt-out (K5c)</h2> Four rules declare <i>"this datum must exist somewhere"</i>,
 * where the foreign dataset is a <b>disjunct being tested</b> rather than a precondition — SKIP
 * would destroy the finding. They are excluded wholesale; see {@link #INTENT_OPT_OUT_RULE_IDS}.
 *
 * <h2>{@code Fix #218} — the CROSS-STANDARD arm</h2>
 * {@code plans/done/PLAN-cross-standard-absence-skip.md}. The coverage precondition above is
 * <b>package-scoped</b> and therefore structurally incapable of expressing a dependency on
 * <em>another CDISC standard</em>: no ADaM package reports {@code DM}, and per the owner's
 * invocation ruling (<i>"when ADaM is validated, SDTM is made available for the cross-standard
 * checks ONLY"</i>) none may start to. So an ADaM run without SDTM evaluated {@code CDISC-AD0204}
 * (<code>var_exists(DM.AGE) and AGE != DM.AGE</code>) to <b>no findings</b> and reported
 * <b>PASS</b> — a false assurance, because the truth is <i>"could not check"</i>.
 *
 * <p>
 * {@code crossStandardDatasets} is the run-level fact: the dataset names belonging to a standard
 * this run does <b>not</b> validate (on an ADaM-family run, the companion SDTM domain catalogue —
 * see {@code StudyValidationService}). Two properties are load-bearing:
 * </p>
 * <ul>
 * <li>the absence predicate stays {@code resolver.resolve(D) == null} — <i>"was it loaded at
 * all"</i> (since {@code Fix #358}: "…not even as a split domain", for {@code Match_Datasets} and
 * dotted-Check candidates) — and <b>never</b> a target-ness test. Under {@code --dataset} filtering
 * a co-located SDTM dataset loads as a {@code ReferenceDataset}: visible, resolvable, not
 * validated. A target-ness test would skip precisely the rules this arm exists to run;</li>
 * <li>the cross-standard arm acts <b>only</b> when the rewrite collapses the whole Check. If a
 * branch survives, the rule could still have fired, so it is left completely alone.</li>
 * </ul>
 *
 * <h2>⚠⚠ What the collapse gate does and does <b>not</b> guarantee ({@code W34-C1})</h2> An earlier
 * wording of the bullet above concluded <i>"therefore this arm changes no findings"</i>. ⛔ <b>That
 * is false, and it was refuted by run</b> (wave-34 lane C,
 * {@code plans/done/PLAN-fix218-behavioural-verification.md}): <b>19 findings are removed</b>, all
 * in {@code rules-core-tig-1-0.json}, none in an adamig package. The collapse gate is real, but it
 * bounds the <em>kind</em> of finding removed, not the count.
 *
 * <p>
 * ⚠ {@code rules-core-tig-1-0.json} is a <b>retired package</b> — the CORE family's TIG package, no
 * longer generated since that family was retired on 2026-09-19
 * ({@code plans/done/PLAN-retire-core-family.md}, ruling {@code D1}: the TIG corpus goes, the TIG
 * machinery stays). The figure above is kept as the dated measurement it was; it is <b>not</b> a
 * statement about today's corpus, and the count has not been re-run against it. What survives
 * unchanged is the shape — {@code x not in $op(domain=D)} — which the live rules named below still
 * carry.
 * </p>
 *
 * <p>
 * <b>The theorem the code actually supports:</b> <i>the arm removes only <b>artefacts of
 * absence</b> — it converts a vacuous {@code PASS}, <b>or a flood</b>, into
 * {@link RuleExecutionStatus#SKIPPED}.</i> Because the whole Check must fold to {@code false},
 * every satisfying assignment necessarily required a leaf that <em>reads</em> the absent dataset.
 * All 19 collapse on the shape {@code x not in $op(domain=D)} with {@code D} absent, where <i>"not
 * in the empty set"</i> is vacuously TRUE ⇒ the direction is <b>flood → SKIPPED</b>, never <i>true
 * finding → silence</i>; supply the absent dataset and the findings vanish.
 * </p>
 *
 * <p>
 * ⛔ <b>Do not narrow the arm to "guarded" shapes to make the old sentence true</b> — that would
 * restore the {@code CDISC-CG0031} / {@code CDISC-CG0033} / {@code CDISC-CG0009} flood (each
 * {@code x not in $op(domain=TV|TA)}), un-fixing a real defect.
 * </p>
 */
public final class AbsentDatasetSkip
{

    private AbsentDatasetSkip()
    {
    }

    /**
     * The intent opt-out population — rules for which an absent foreign dataset is one of the
     * things the rule <em>tests</em>, so SKIP must never apply (§5.1 / {@code K5c}).
     *
     * <p>
     * These four encode a <b>disjunctive-availability</b> requirement: SENDIG-DART v1.2 §7.2 lets a
     * variable left out of DM be supplied at a higher level instead, in Trial Sets or Trial
     * Summary. A TS presence rule reports <i>"TS is missing"</i>; it does <b>not</b> report <i>"the
     * species of the study animals is unknown"</i>, and the second is the finding a reviewer needs.
     * </p>
     *
     * <p>
     * ⚠ This is a <b>pinned id set, deliberately not a re-derived predicate</b>. {@code Fix #207}
     * (step 1) ships the derivation as {@code IntentAbsenceOptOut} in {@code corej-rules}'s test
     * sources, with its population landed at
     * {@code documentation/derivation/intent-absence-opt-out.tsv} and asserted by
     * {@code IntentAbsenceOptOutLintTest} on every build. That predicate is <b>structural over the
     * AUTHORED view and is not implementable here</b>: the shipped corpus lowers {@code Check} to
     * an expression string and injects an absent-column guard, so a shipped-view re-implementation
     * silently drops {@code -0105-1} and {@code -0106-1} — half the set, and the half that also
     * depends on TX (step 1's §S1.7). Consuming the derived id set is therefore the correct
     * coupling, not a shortcut.
     * </p>
     */
    public static final Set<String> INTENT_OPT_OUT_RULE_IDS = Set.of("CDISC-SEND-0105",
            "CDISC-SEND-0105.1", "CDISC-SEND-0106", "CDISC-SEND-0106.1");

    /**
     * Calls whose argument names a <em>dataset</em> rather than reading its contents. A dataset
     * presence test is never a "reference" to that dataset — it is the very question the presence
     * rule answers, so suppressing it would make the mechanism silence its own precondition.
     */
    private static final Set<String> PRESENCE_CALLS = Set.of("ds_exists");

    /**
     * Calls whose first argument is a <em>name</em> (bareword or the equivalent string literal)
     * rather than a value — so a dotted argument names a foreign dataset's column. The
     * exists-family predicates minus the dataset-presence pair above. Each is a name slot at
     * argument 0 ({@code NameSlots}; {@code NameSlotRosterTest} holds the set to that). The retired
     * generic {@code exists} / {@code not_exists} pair is gone from it: a load error
     * ({@code RulePackageLoader.GENERIC_PRESENCE_OPERATORS}), so no loaded rule carries one
     * ({@code PLAN-string-literal-prefix-rewrite} phase 0).
     */
    private static final Set<String> NAME_ARG_CALLS = Set.of("var_exists", "var_is_empty",
            "var_is_single_value", "var_is_all_missing");

    // ---------------------------------------------------------------- coverage derivation (K5)

    /**
     * The datasets whose absence <b>this run already reports</b> — derived, per {@code K5}, by
     * asking every rule of the run whether its whole Check is a bare dataset-presence test.
     *
     * <p>
     * Deriving from the run's <em>effective</em> rule list rather than from the package file is
     * deliberate and strictly safer: a run may select several family packages, and
     * {@code --include-rules} / {@code --exclude-rules} can drop the presence rule from a run that
     * still executes its dependants. The plan's precondition is <i>"the run already reports D's
     * absence"</i>; for the default single-family unfiltered run the two readings coincide exactly.
     * </p>
     *
     * @param rules
     *            every rule selected for this run
     * @return the upper-cased dataset names covered by a bare presence rule (never {@code null})
     */
    public static Set<String> reportedDatasets(@Nullable Collection<Rule> rules)
    {
        if (rules == null || rules.isEmpty())
        {
            return Set.of();
        }
        Set<String> out = new TreeSet<>();
        for (Rule rule : rules)
        {
            String dataset = barePresenceDataset(rule);
            if (dataset != null)
            {
                out.add(dataset);
            }
        }
        return out.isEmpty() ? Set.of() : Set.copyOf(out);
    }


    /**
     * The dataset this rule asserts the presence of, or {@code null} when it is not a <b>bare</b>
     * presence rule.
     *
     * <p>
     * "Bare" means the rule's <em>entire</em> Check is the single assertion <i>"dataset D is
     * absent"</i> — {@code not ds_exists("D")} in the shipped expression form. Three neighbouring
     * shapes are deliberately rejected, each of which a naive walker would accept:
     * </p>
     * <ul>
     * <li>⚠ <b>polarity</b> — a bare {@code ds_exists("TT")} ({@code CDISC-CG0647}, …) is a
     * <i>prohibition</i>: it fires when the dataset IS present. It reports nothing about absence
     * and must never satisfy the precondition;</li>
     * <li>⚠ <b>conditional</b> presence rules ({@code CG0407} — EX, but only when TA exists) do not
     * guarantee the run reports D's absence, so they cannot satisfy it either;</li>
     * <li>⚠ a <b>scoped</b> presence rule, which would only run on the datasets its scope names —
     * so its verdict is not a study-wide guarantee.
     * {@link StudyRuleClassifier#hasUnrestrictedScope} is the same predicate the study-anchor pass
     * uses.</li>
     * </ul>
     *
     * @param rule
     *            the candidate rule
     * @return the upper-cased dataset name, or {@code null}
     */
    public static @Nullable String barePresenceDataset(@Nullable Rule rule)
    {
        if (rule == null || rule.getLoadError() != null
                || !StudyRuleClassifier.hasUnrestrictedScope(rule))
        {
            return null;
        }
        // Plan C §3.3: a rule DECLARING A LEVEL MAP is never a bare presence rule — a one-entry
        // map included, for consistency with RulePackageLoader.installCompiledLevels (a declared
        // map always takes the per-level machinery: level stamping, the level's own Message). ⚑ A
        // third site used to share this test, RuleCohortGrouper, and is retired
        // (PLAN-retire-cohort-runner.md). With two levels the exclusion is also semantic: the
        // strictest
        // level could read `not ds_exists(D)` while a weaker level says something else entirely,
        // so the rule does not report D's absence unconditionally — and this method's whole
        // contract is that it does. ⚑ Vacuous on the shipped corpus.
        if (rule.getCheckLevels() != null && !rule.getCheckLevels().isEmpty())
        {
            return null;
        }
        // Phase 7d (D121): no leaf fallback — a rule that never acquired a native form has no
        // evaluatable Check at all, so it cannot be relied on to report any dataset's absence.
        // Returning null keeps the precondition strict, which errs towards MORE findings.
        Expr expr = rule.getCheckExpr();
        return expr == null ? null : barePresenceDataset(expr);
    }


    /**
     * {@code PLAN-feature-engine-language} EL7-ADS (owner G7.1: <i>"agreed, add it"</i>) — the
     * dataset a CONDITIONAL presence rule reports absent, or {@code null}: a rule whose Check is a
     * conjunction of exactly one {@code not ds_exists("D")} and one or more conjuncts that do not
     * read the dataset under evaluation — decided by the walk the study-anchor classification runs
     * ({@code StudyRuleClassifier.readsPrimaryDataset}: dataset presence tests, a {@code $} binding
     * of a domain-pinned read such as {@code record_count(domain="TS", filter=…)}, literals; a
     * DOMAIN-LESS {@code record_count} / {@code distinct} / {@code max} / {@code read_value} reads
     * the evaluated dataset and disqualifies, which the former own walk exempted as a read of
     * "another table" — engine-language terminal review A L1) — {@code CDISC-CG0407}'s
     * {@code ds_exists("TA") and not ds_exists("EX") and $STYPE_INTERVENTIONAL >= 1}. Unlike a bare
     * presence rule it does not report D's absence unconditionally, so it covers D only for a run
     * on which its condition holds — the run layer asks it ({@code LibraryValidator}: the rule
     * executed once, D covered iff it fires); a run on which the condition does not hold leaves D's
     * dependants un-skipped (they run and judge the absence themselves) — never a skip without a
     * finding. A scoped conditional rule is admitted (its scope is honoured where it runs); a level
     * map is admitted when every level is such an absence of one dataset (a LADDER,
     * {@link #ladderPresenceDataset}, owner 2026-11-02).
     *
     * @param rule
     *            the candidate rule
     * @return the upper-cased dataset name, or {@code null}
     */
    public static @Nullable String conditionalPresenceDataset(@Nullable Rule rule)
    {
        if (rule == null || rule.getLoadError() != null)
        {
            return null;
        }
        if (rule.getCheckLevels() != null && !rule.getCheckLevels().isEmpty())
        {
            return ladderPresenceDataset(rule);
        }
        return conjunctionPresenceDataset(rule.getCheckExpr(), rule);
    }


    /**
     * Owner ruling 2026-11-02 ({@code FDA-SD1109} / {@code PMDA-SD1109}, {@code FDA-SD0058}'s
     * level-map shape): the dataset a LADDER reports absent — a level map in which EVERY level is a
     * conditional presence conjunction ({@link #conjunctionPresenceDataset}) or a bare
     * {@code not ds_exists("D")} on the SAME dataset D — or {@code null}. Its coverage follows the
     * conditional rule: executed once, the ladder covers D iff it fires, i.e. on a study where any
     * level's condition holds (and that level is inside the run's severity threshold). A ladder
     * mixing datasets, or with a level that asserts no absence, is no reporter. ⚑ It is never the
     * bare, unconditional reporter ({@link #barePresenceDataset(Rule)} keeps refusing every level
     * map), even when every level is bare: only its run can say whether a rung inside the threshold
     * fired.
     */
    private static @Nullable String ladderPresenceDataset(Rule rule)
    {
        Map<net.cumba.datatable.report.Severity, Expr> levels = rule.getCheckLevelExprs();
        Collection<Expr> expressions = levels != null ? levels.values()
                : java.util.Collections.singletonList(rule.getCheckExpr());
        String dataset = null;
        for (Expr level : expressions)
        {
            String reported = level instanceof Expr.And ? conjunctionPresenceDataset(level, rule)
                    : level == null ? null : barePresenceDataset(level);
            if (reported == null || (dataset != null && !dataset.equals(reported)))
            {
                return null;
            }
            dataset = reported;
        }
        return dataset;
    }


    /**
     * The dataset one conjunction reports absent (EL7-ADS): exactly one {@code not ds_exists("D")}
     * and one or more conjuncts that do not read the dataset under evaluation; {@code null}
     * otherwise.
     */
    private static @Nullable String conjunctionPresenceDataset(@Nullable Expr check, Rule rule)
    {
        if (!(check instanceof Expr.And and) || and.parts().size() < 2)
        {
            return null;
        }
        String dataset = null;
        for (Expr part : and.parts())
        {
            String reported = barePresenceDataset(part);
            if (reported != null)
            {
                if (dataset != null)
                {
                    return null; // two absences asserted: no single dataset is reported
                }
                dataset = reported;
            }
            else if (StudyRuleClassifier.readsPrimaryDataset(part, rule))
            {
                return null; // a row-level condition: its finding is no report of D's absence
            }
        }
        return dataset;
    }


    private static @Nullable String barePresenceDataset(Expr expr)
    {
        Expr.Call call;
        boolean negated;
        if (expr instanceof Expr.Not not && not.inner() instanceof Expr.Call inner)
        {
            call = inner;
            negated = true;
        }
        else if (expr instanceof Expr.Call bare)
        {
            call = bare;
            negated = false;
        }
        else
        {
            return null;
        }
        if (!PRESENCE_CALLS.contains(call.name()) || call.args().size() != 1
                || !call.kwargs().isEmpty())
        {
            return null;
        }
        // Assert-absence iff a `not` wraps the presence test (its negative twin not ds_exists is
        // retired, PLAN-language-retirements F7).
        if (!negated)
        {
            return null;
        }
        return upper(nameOfArg(call.args().get(0)));
    }

    // ------------------------------------------------------------------- the per-rule decision

    /**
     * What step 3 decided for one (rule, dataset) execution.
     *
     * @param effectiveCheckExpr
     *            the Check expression to evaluate — the rule's own when nothing was suppressed,
     *            otherwise the dependency-scoped rewrite
     * @param suppressedDatasets
     *            the absent-and-reported datasets whose readings were suppressed, in stable order
     *            ({@code Fix #222} — <i>the run already reports this dataset's absence</i>)
     * @param unsuppliedDatasets
     *            the absent <b>cross-standard</b> datasets, in stable order ({@code Fix #218} —
     *            <i>this dataset belongs to a standard the run did not receive</i>). Kept apart
     *            from {@code suppressedDatasets} because the two are different facts about the run:
     *            one is a property of the <b>data</b>, the other of the <b>invocation</b>, and a
     *            reviewer needs to tell them apart.
     * @param collapsed
     *            {@code true} when the whole Check collapsed, i.e. the rule could not be evaluated
     *            at all and must report {@link RuleExecutionStatus#SKIPPED}
     */
    public record Decision(@Nullable Expr effectiveCheckExpr, List<String> suppressedDatasets,
            List<String> unsuppliedDatasets, boolean collapsed)
    {

        public Decision
        {
            // Defensive copy: the record is handed out of the engine and its accessors are public.
            suppressedDatasets = List.copyOf(suppressedDatasets);
            unsuppliedDatasets = List.copyOf(unsuppliedDatasets);
        }

        /** Nothing was suppressed — the rule runs exactly as it did before step 3. */
        public static final Decision NONE = new Decision(null, List.of(), List.of(), false);

        /** Whether this decision changes anything about the execution. */
        public boolean applies()
        {
            return !suppressedDatasets.isEmpty() || !unsuppliedDatasets.isEmpty();
        }


        /**
         * The {@code statusMessage} for a collapsed rule — names every responsible dataset, and
         * says <em>why</em> each one is responsible. {@code Fix #222}'s clause is reproduced
         * verbatim so no consumer reading that wording breaks.
         *
         * @return the human-readable skip reason
         */
        public String skipReason()
        {
            StringBuilder out = new StringBuilder("Rule skipped — ");
            if (!suppressedDatasets.isEmpty())
            {
                out.append(String.join(", ", suppressedDatasets))
                        .append(suppressedDatasets.size() == 1 ? " is" : " are")
                        .append(" not present in the study and reported by a dataset-presence rule");
            }
            if (!unsuppliedDatasets.isEmpty())
            {
                if (!suppressedDatasets.isEmpty())
                {
                    out.append("; ");
                }
                out.append(String.join(", ", unsuppliedDatasets))
                        .append(unsuppliedDatasets.size() == 1 ? " was" : " were")
                        .append(" not supplied to this run (a dependency on another CDISC "
                                + "standard)");
            }
            return out.toString();
        }
    }

    /**
     * Decides whether — and how far — this rule must be silenced on {@code table}, against the
     * rule's strictest check expression; carries the run's presence-rule coverage and
     * ({@code Fix #218}) its <b>cross-standard</b> coverage.
     *
     * @param rule
     *            the rule about to be executed
     * @param resolver
     *            the run's dataset resolver; {@code resolve(D) == null} <em>is</em> the "not
     *            supplied to this run" fact. ⚠ Never a target-ness test — a reference dataset
     *            resolves through exactly this call, which is the point.
     * @param reportedDatasets
     *            the run's presence-rule coverage, from {@link #reportedDatasets(Collection)}
     * @param crossStandardDatasets
     *            upper-cased dataset names belonging to a CDISC standard this run does <b>not</b>
     *            validate. Empty ⇒ behaviour identical to {@code Fix #222} alone.
     * @param primaryDataset
     *            the name of the dataset under evaluation, so a rule can never suppress readings of
     *            the very table it is running against
     * @param domainPrefix
     *            the dataset's CDISC domain code, used to reject an unresolved {@code --} domain
     * @return the decision, never {@code null}
     */
    public static Decision decide(Rule rule, DatasetResolver resolver, Set<String> reportedDatasets,
            Set<String> crossStandardDatasets, @Nullable String primaryDataset,
            @Nullable String domainPrefix)
    {
        return decide(rule, rule.getCheckExpr(), resolver, reportedDatasets, crossStandardDatasets,
                primaryDataset, domainPrefix);
    }


    /**
     * Plan C &#167;3.4 — {@link #decide} against <b>one declared check level's</b> expression
     * instead of the rule's strictest.
     *
     * <p>
     * &#9873; <b>What the suppression means per level, and why.</b> Which datasets are absent is a
     * property of the <em>run's data</em>, so it is the same fact at every level. The
     * <em>rewrite</em>, though, is a property of the level's own tree: dependency-scoped
     * suppression (K5b) folds exactly the boolean leaves that read the absent dataset, and only
     * this level's leaves are in this level's tree. So each level is decided on its own expression,
     * and:
     * </p>
     * <ul>
     * <li>a level whose Check <b>collapses</b> is constant-{@code false} — it can claim nothing, so
     * it is not evaluated;</li>
     * <li>the <b>rule</b> reports {@code SKIPPED} only when <em>every</em> runnable level collapsed
     * — which, for a single-level rule, is exactly the pre-Plan-C condition and the pre-Plan-C skip
     * reason;</li>
     * <li>a level that survives evaluates its own rewritten expression, so a rule can legitimately
     * lose its {@code ERROR} rung to an absent dataset and still report at {@code INFO}.</li>
     * </ul>
     *
     * <p>
     * The dataset candidates ({@code Match_Datasets} names, dotted references and registry calls'
     * {@code domain=}) are read from the rule <em>and</em> from {@code checkExpr}, exactly as the
     * single-expression form does — a candidate the level never dereferences is dropped from the
     * reported set by the same {@code readsAny} filter.
     * </p>
     *
     * @param rule
     *            the rule about to be executed
     * @param checkExpr
     *            the level's compiled expression; {@code null} yields {@link Decision#NONE}
     * @param resolver
     *            the run's dataset resolver
     * @param reportedDatasets
     *            the run's presence-rule coverage
     * @param crossStandardDatasets
     *            dataset names belonging to a standard this run does not validate
     * @param primaryDataset
     *            the dataset under evaluation
     * @param domainPrefix
     *            the dataset's CDISC domain code
     * @return the decision for this level, never {@code null}
     */
    public static Decision decide(Rule rule, @Nullable Expr checkExpr, DatasetResolver resolver,
            Set<String> reportedDatasets, Set<String> crossStandardDatasets,
            @Nullable String primaryDataset, @Nullable String domainPrefix)
    {
        if (reportedDatasets.isEmpty() && crossStandardDatasets.isEmpty())
        {
            return Decision.NONE;
        }
        String ruleId = rule.effectiveId();
        if (ruleId != null && INTENT_OPT_OUT_RULE_IDS.contains(ruleId))
        {
            return Decision.NONE;
        }
        Expr check = checkExpr;
        if (check == null)
        {
            return Decision.NONE;
        }
        Set<String> candidates = referencedDatasets(rule, check);
        if (candidates.isEmpty())
        {
            return Decision.NONE;
        }
        String primary = upper(primaryDataset);
        String prefix = upper(domainPrefix);
        Set<String> splitWidened = splitWidenedCandidates(rule, check);
        Set<String> reportedAbsent = new LinkedHashSet<>();
        Set<String> unsupplied = new LinkedHashSet<>();
        for (String candidate : candidates)
        {
            if (candidate.equals(primary) || candidate.equals(prefix))
            {
                continue;
            }
            boolean covered = reportedDatasets.contains(candidate);
            // A dataset the run already reports stays on the Fix #222 arm even when it is also
            // named by the cross-standard catalogue: its absence IS reported, so the more specific
            // (and more informative) reason wins.
            if (!covered && !crossStandardDatasets.contains(candidate))
            {
                continue;
            }
            if (resolver.resolve(candidate) != null)
            {
                continue;
            }
            // Fix #358 (D7): a split domain (lbch/lbhe/lbur with no standalone LB) counts as
            // PRESENT — every reader whose resolution was widened to the union can genuinely run,
            // so the dependency must not be silenced. Scoped to the candidates whose readers WERE
            // widened: Match_Datasets names (the join sites), dotted references (the
            // OperatorRegistry/ValueResolver sites) and registry calls' domain= (the grouped
            // readers resolve through SplitDomainResolution) — since W8 that is every surface a
            // candidate comes from. Bounded inside SplitDomainResolution to two-character domain
            // codes and the two supplemental-family shapes SUPP<xx> / SQAP<xx> (a split SUPPAE1 +
            // SUPPAE2 makes "SUPPAE" present, PLAN-split-supp-resolution D2 / D3; an `adsl` member
            // carrying DOMAIN=ADSL must never make "ADSL" present — no inventory walk happens for
            // any other name shape).
            if (splitWidened.contains(candidate)
                    && SplitDomainResolution.isPresentAsDomain(resolver, candidate))
            {
                continue;
            }
            (covered ? reportedAbsent : unsupplied).add(candidate);
        }
        // A Match_Datasets join / a registry call's domain= only makes a dataset a CANDIDATE; the
        // reported set must name what was actually silenced, so drop the candidates the Check
        // never dereferences before the message is built.
        reportedAbsent.removeIf(dataset -> !readsAny(check, rule, Set.of(dataset)));
        unsupplied.removeIf(dataset -> !readsAny(check, rule, Set.of(dataset)));

        if (!unsupplied.isEmpty())
        {
            // Fix #218's self-limiting gate: suppressing the whole set must collapse the Check; if
            // any branch survives, the rule could still have fired, so the cross-standard half is
            // dropped entirely and we fall back to the Fix #222 decision below. ⚠ That bounds the
            // KIND of finding removed — an artefact of absence, i.e. a vacuous PASS or a flood —
            // NOT the count: measured, 19 findings go (W34-C1; see the class javadoc).
            Set<String> both = new LinkedHashSet<>(reportedAbsent);
            both.addAll(unsupplied);
            Expr collapsedExpr = suppress(check, rule, both);
            if (isFalse(collapsedExpr))
            {
                return new Decision(collapsedExpr, sorted(reportedAbsent), sorted(unsupplied),
                        true);
            }
        }
        if (reportedAbsent.isEmpty())
        {
            return Decision.NONE;
        }
        Expr rewritten = suppress(check, rule, reportedAbsent);
        return new Decision(rewritten, sorted(reportedAbsent), List.of(), isFalse(rewritten));
    }


    private static List<String> sorted(Set<String> names)
    {
        return names.isEmpty() ? List.of() : List.copyOf(new TreeSet<>(names));
    }

    // ------------------------------------------------------------------------ the rewrite (K5b)


    /**
     * Rewrites {@code expr} so that every boolean leaf reading one of {@code datasets} yields
     * {@code false} ("this branch cannot contribute a finding"), folding {@code and}/{@code or} as
     * it goes. Only {@code and} / {@code or} are descended into; everything else — including
     * {@code not} — is atomic, so {@code not(<reads D>)} suppresses as a whole rather than
     * inverting to a spurious {@code true}.
     *
     * @param expr
     *            the rule's Check expression
     * @param rule
     *            the owning rule, for {@code $}-operation domain resolution
     * @param datasets
     *            the upper-cased absent-and-reported dataset names
     * @return the rewritten expression; {@code Lit(BOOL,false)} when the whole Check collapsed
     */
    // RefactorSwitch (new in Error Prone 2.50.0) suggests reshaping this pattern-matching
    // switch for readability. It is a style-only suggestion over load-bearing rewrite logic,
    // and the arm-per-Expr-kind shape is deliberate and mirrored by its siblings.
    @SuppressWarnings("RefactorSwitch")
    static Expr suppress(Expr expr, Rule rule, Set<String> datasets)
    {
        switch (expr)
        {
        case Expr.And and ->
        {
            List<Expr> parts = new ArrayList<>(and.parts().size());
            for (Expr part : and.parts())
            {
                Expr rewritten = suppress(part, rule, datasets);
                if (isFalse(rewritten))
                {
                    return FALSE;
                }
                parts.add(rewritten);
            }
            return parts.equals(and.parts()) ? and
                    : parts.size() == 1 ? parts.get(0) : new Expr.And(parts);
        }
        case Expr.Or or ->
        {
            List<Expr> parts = new ArrayList<>(or.parts().size());
            for (Expr part : or.parts())
            {
                Expr rewritten = suppress(part, rule, datasets);
                if (!isFalse(rewritten))
                {
                    parts.add(rewritten);
                }
            }
            if (parts.isEmpty())
            {
                return FALSE;
            }
            return parts.equals(or.parts()) ? or
                    : parts.size() == 1 ? parts.get(0) : new Expr.Or(parts);
        }
        default ->
        {
            return readsAny(expr, rule, datasets) ? FALSE : expr;
        }
        }
    }

    /**
     * The suppression marker: <i>"this branch cannot contribute a finding"</i>. It only ever
     * survives at the <b>root</b> — an {@code and} holding it collapses to it and an {@code or}
     * drops it — and a root {@code false} is exactly the collapse that returns {@code SKIPPED}
     * before any evaluation. So the native compiler never sees a bare boolean literal from here.
     */
    private static final Expr FALSE = new Expr.Lit(Expr.LitKind.BOOL, false);

    private static boolean isFalse(Expr expr)
    {
        return expr instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.BOOL
                && Boolean.FALSE.equals(lit.value());
    }

    // ------------------------------------------------------------------- foreign-dataset reading


    /**
     * The candidates whose presence test is widened to split domains (Fix #358, D7): the
     * upper-cased {@code Match_Datasets} names (the join sites resolve a split domain to its union)
     * and the dotted Check references (the {@code OperatorRegistry} / {@code ValueResolver} dotted
     * forms union too — review F2), so a rule that reads {@code LB} through either surface is
     * genuinely runnable on a split submission and must not be silenced — and the {@code domain=}
     * of every registry call in the Check and in the compiled bindings (the grouped readers resolve
     * a split family to its union too). Since runbook W8 this is every surface
     * {@link #referencedDatasets} draws from, so for a rule with a Check the two sets coincide and
     * the skip-predicate/{@code ds_exists} lockstep has no exception (see the class Javadoc).
     */
    private static Set<String> splitWidenedCandidates(Rule rule, Expr check)
    {
        Set<String> out = new LinkedHashSet<>();
        List<MatchDataset> matches = rule.getMatchDatasets();
        if (matches != null)
        {
            for (MatchDataset match : matches)
            {
                addDataset(out, match.getName());
            }
        }
        collectDotted(check, out);
        // A compiled binding's reads resolve on the Check's own path (the same joins, the same
        // inline-call dispatch), so they are widened exactly as the Check's are.
        collectCompiledBindingDatasets(rule, out);
        return out;
    }


    /**
     * Whether this rule reaches {@code name} <b>only</b> through a surface that still resolves by
     * <em>exact</em> name downstream — in which case a {@code Requirements.Datasets} declaration on
     * it must use the exact-name predicate, not the widened {@code isPresentAsDomain}.
     *
     * <p>
     * ⚠⚠ <b>Why this exists rather than one unconditional predicate.</b>
     * {@code Requirements.Datasets} is checked <em>before</em> {@link #decide}, so a declared
     * requirement bypasses this class entirely. If the requirement gated on the <b>widened</b> fact
     * while the rule's actual reader still resolved <b>exact</b>, the rule would un-skip on a split
     * submission and then evaluate against an empty operand — the {@code W34-C1} flood shape, which
     * is what the exact-name partition exists to prevent. Its one historical member was a rule that
     * declared {@code Requirements.Datasets: [D]} while reaching {@code D} <em>only</em> through an
     * {@code Operations[].domain} whose operation resolved {@code D} exactly; the operation surface
     * is gone since runbook W8, every {@code domain=} reader resolves a split family to its union,
     * and for a rule with a Check the two sets this method compares are the same set — so the
     * partition is empty by construction there. It stays non-empty only for a rule with no native
     * Check ({@link #splitWidenedCandidatesWithoutCheck} sees the joins alone, the conservative
     * direction). Keep it: it is derived, not authored (see below).
     * </p>
     *
     * <p>
     * ⭐ The partition is <b>recomputed from this class's own two sets</b> rather than authored, so
     * it cannot drift: a new surface enters both sets or neither. "Mirror, never weaken"
     * ({@code PLAN-match-datasets-split-union.md} &#167;9).
     * </p>
     *
     * <p>
     * A name the rule does not reach through <em>any</em> of the three surfaces answers
     * {@code false} — the widened predicate. That is the right answer, and for a reason the surface
     * dichotomy cannot express: the ten {@code ds_exists}-guarded migration candidates name their
     * dataset only inside the presence call, which {@link #collectDotted} steps over by design
     * ({@code PRESENCE_CALLS}). For them {@code Requirements.Datasets} evaluates
     * {@code SplitDomainResolution.isPresentAsDomain} and {@code ds_exists} evaluates
     * {@code OperatorRegistry.existsAsDataset}, which <em>is</em> that same method since
     * {@code Fix #358} — so the move is predicate-identical by construction, on split and unsplit
     * submissions alike.
     * </p>
     *
     * @param rule
     *            the declaring rule
     * @param name
     *            the declared dataset name, already upper-cased
     * @return {@code true} when the exact-name predicate must be used for this entry
     */
    static boolean resolvesExactOnly(Rule rule, String name)
    {
        Expr check = rule.getCheckExpr();
        Set<String> referenced = check == null ? referencedDatasetsWithoutCheck(rule)
                : referencedDatasets(rule, check);
        if (!referenced.contains(name))
        {
            return false;
        }
        Set<String> widened = check == null ? splitWidenedCandidatesWithoutCheck(rule)
                : splitWidenedCandidates(rule, check);
        return !widened.contains(name);
    }


    /**
     * {@link #referencedDatasets} for a rule with no native {@code checkExpr} (an externally
     * supplied or legacy-only rule): the declared surfaces only, since the dotted walk needs a
     * raised expression. Conservative in the safe direction — a name reached by a dotted read this
     * cannot see falls back to the widened predicate, matching what that read resolves.
     */
    private static Set<String> referencedDatasetsWithoutCheck(Rule rule)
    {
        Set<String> out = new LinkedHashSet<>();
        List<MatchDataset> matches = rule.getMatchDatasets();
        if (matches != null)
        {
            for (MatchDataset match : matches)
            {
                addDataset(out, match.getName());
            }
        }
        collectCompiledBindingDatasets(rule, out);
        return out;
    }


    /**
     * PLAN-binding-expressions R12 / R13: a <b>compiled</b> binding is a fourth surface a foreign
     * dataset is read through — its dotted references and its nested calls' {@code domain=}, walked
     * exactly as the Check's.
     */
    private static void collectCompiledBindingDatasets(Rule rule, Set<String> out)
    {
        List<net.cumba.corej.core.model.CompiledBinding> compiled = rule.getCompiledBindings();
        if (compiled != null)
        {
            compiled.forEach(binding -> collectDotted(binding.expression(), out));
        }
    }


    /** {@link #splitWidenedCandidates} for a rule with no native {@code checkExpr}. */
    private static Set<String> splitWidenedCandidatesWithoutCheck(Rule rule)
    {
        Set<String> out = new LinkedHashSet<>();
        List<MatchDataset> matches = rule.getMatchDatasets();
        if (matches != null)
        {
            for (MatchDataset match : matches)
            {
                addDataset(out, match.getName());
            }
        }
        return out;
    }


    /**
     * Every foreign dataset this rule could read, across the surfaces the corpus uses: a
     * {@code Match_Datasets} join, a dotted reference and a registry call's {@code domain=} — in
     * the Check and in the compiled bindings. Declared surfaces are included so a
     * Match_Datasets/Operations name is a <em>candidate</em>; whether the Check actually
     * dereferences it is settled by {@link #suppress}.
     */
    static Set<String> referencedDatasets(Rule rule, Expr check)
    {
        Set<String> out = new LinkedHashSet<>();
        List<MatchDataset> matches = rule.getMatchDatasets();
        if (matches != null)
        {
            for (MatchDataset match : matches)
            {
                addDataset(out, match.getName());
            }
        }
        collectCompiledBindingDatasets(rule, out);
        collectDotted(check, out);
        return out;
    }


    private static void collectDotted(Expr expr, Set<String> out)
    {
        switch (expr)
        {
        case Expr.Lit lit ->
        {
            if (lit.value() instanceof List<?> elements)
            {
                for (Object element : elements)
                {
                    if (element instanceof Expr nested)
                    {
                        collectDotted(nested, out);
                    }
                }
            }
            else if (lit.value() instanceof Expr.SidedKey key)
            {
                // a sided group= member's left side is read on this row's table: a qualified
                // J.X there reads J (PLAN-engine-two-hop-sided-group-key E6); the right side is
                // the domain= table's own column
                collectDotted(key.left(), out);
            }
        }
        case Expr.Ref ref ->
        {
            // MATCHED_FLAG counts as a dotted read of its dataset — see refReads.
            if (ref.kind() == OperandKind.DOTTED_REF || ref.kind() == OperandKind.MATCHED_FLAG)
            {
                addDataset(out, qualifierOf(ref.name()));
            }
        }
        case Expr.Not not -> collectDotted(not.inner(), out);
        case Expr.And and -> and.parts().forEach(p -> collectDotted(p, out));
        case Expr.Or or -> or.parts().forEach(p -> collectDotted(p, out));
        case Expr.Binary binary ->
        {
            collectDotted(binary.left(), out);
            collectDotted(binary.right(), out);
        }
        case Expr.Call call ->
        {
            if (!PRESENCE_CALLS.contains(call.name()))
            {
                if (NAME_ARG_CALLS.contains(call.name()) && !call.args().isEmpty())
                {
                    addDataset(out, qualifierOf(nameOfArg(call.args().get(0))));
                }
                if (call.kwargs().get("domain") instanceof Expr.Lit lit
                        && lit.kind() == Expr.LitKind.STRING)
                {
                    addDataset(out, String.valueOf(lit.value()));
                }
                else if (call.kwargs().get("domain") instanceof Expr.Ref ref
                        && ref.kind() == OperandKind.COLUMN)
                {
                    // D10 (runbook W2a): `domain=TS` is the bare dataset reference, the same
                    // dataset the quoted spelling names — read_value's authored form. The reader
                    // arm (callReads) takes the same two spellings (OQ10, 2026-10-16).
                    addDataset(out, ref.name());
                }
                call.args().forEach(a -> collectDotted(a, out));
                call.kwargs().values().forEach(a -> collectDotted(a, out));
            }
        }
        }
    }


    /**
     * Whether this (sub-)expression reads any of {@code datasets}. Mirrors {@link #collectDotted}'s
     * surfaces and additionally resolves {@code $}-operation references back to their
     * {@code Operations} entry's {@code domain:} — the arm ~80 % of the dependent population lives
     * on, and the one a dotted-only walker cannot see.
     */
    static boolean readsAny(Expr expr, Rule rule, Set<String> datasets)
    {
        return readsAny(expr, rule, datasets, new ArrayList<>());
    }


    /**
     * {@link #readsAny(Expr, Rule, Set)} carrying the binding names already visited, so a compiled
     * binding read through another one cannot recurse forever on a hand-built cyclic rule (a
     * loadable rule has none — a cycle is a stage-A error).
     */
    private static boolean readsAny(Expr expr, Rule rule, Set<String> datasets, List<String> seen)
    {
        return switch (expr)
        {
        case Expr.Lit lit -> lit.value() instanceof List<?> elements
                ? elements.stream().anyMatch(
                        e -> e instanceof Expr nested && readsAny(nested, rule, datasets, seen))
                // a sided member's left side, as collectDotted reads it (E6)
                : lit.value() instanceof Expr.SidedKey key
                        && readsAny(key.left(), rule, datasets, seen);
        case Expr.Ref ref -> refReads(ref, rule, datasets, seen);
        case Expr.Not not -> readsAny(not.inner(), rule, datasets, seen);
        case Expr.And and -> and.parts().stream().anyMatch(p -> readsAny(p, rule, datasets, seen));
        case Expr.Or or -> or.parts().stream().anyMatch(p -> readsAny(p, rule, datasets, seen));
        case Expr.Binary binary -> readsAny(binary.left(), rule, datasets, seen)
                || readsAny(binary.right(), rule, datasets, seen);
        case Expr.Call call -> callReads(call, rule, datasets, seen);
        };
    }


    private static boolean callReads(Expr.Call call, Rule rule, Set<String> datasets,
            List<String> seen)
    {
        if (PRESENCE_CALLS.contains(call.name()))
        {
            // The dataset-presence question itself — never a "reading" of the dataset, and
            // suppressing it would silence the very rule that reports the absence.
            return false;
        }
        if (NAME_ARG_CALLS.contains(call.name()) && !call.args().isEmpty()
                && matches(datasets, qualifierOf(nameOfArg(call.args().get(0)))))
        {
            return true;
        }
        if (call.kwargs().get("domain") instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING
                && matches(datasets, String.valueOf(lit.value())))
        {
            return true;
        }
        if (call.kwargs().get("domain") instanceof Expr.Ref ref && ref.kind() == OperandKind.COLUMN
                && matches(datasets, ref.name()))
        {
            // OQ10 (owner 2026-10-16, ⓐ): the bare `domain=TS` is the quoted "TS" (D10) — the
            // collector above took both spellings, this arm took only the quoted one, so
            // FDA-SE1148–SE1151 (`read_value(TSVAL, domain=TS, …)`) passed silently on an
            // unpositionable date("") where TS was absent and reported instead of SKIPPING
            // (Fix #222). A `domain=$x` (OPERATION_REF) keeps the operation route below.
            return true;
        }
        return call.args().stream().anyMatch(a -> readsAny(a, rule, datasets, seen))
                || call.kwargs().values().stream().anyMatch(a -> readsAny(a, rule, datasets, seen));
    }


    /**
     * @param seen
     *            operation ids already visited, so a cyclic {@code minus} chain cannot recurse
     *            forever (same guard as {@code StudyRuleClassifier})
     */
    private static boolean refReads(Expr.Ref ref, Rule rule, Set<String> datasets,
            List<String> seen)
    {
        return switch (ref.kind())
        {
        // MATCHED_FLAG: the join-match flag (spec §3.3, D88) reads the joined dataset exactly as a
        // dotted column reference does — `not AE._matched_` on an absent-and-reported AE must be
        // suppressed like `empty(AE.AESEQ)` (K5b: `not` is atomic over a suppressed reader), or the
        // inverted flag would fire on every row of every dependant.
        case DOTTED_REF, MATCHED_FLAG -> matches(datasets, qualifierOf(ref.name()));
        case OPERATION_REF -> operationReads(ref.name(), rule, datasets, seen);
        case COLUMN, WILDCARD_COLUMN, BUILTIN -> false;
        };
    }


    private static boolean operationReads(String opRef, Rule rule, Set<String> datasets,
            List<String> seen)
    {
        if (seen.contains(opRef))
        {
            return false;
        }
        seen.add(opRef);
        // PLAN-binding-expressions R14: a COMPILED binding reads a dataset exactly when its
        // expression does — dotted refs, nested calls' domain=, and the bindings it reads in turn.
        // Runbook W8: every binding is a compiled binding; a `$`-name no binding defines is the
        // dangling-reference load error's and reads nothing here.
        net.cumba.corej.core.model.CompiledBinding compiled = rule.compiledBinding(opRef);
        return compiled != null && readsAny(compiled.expression(), rule, datasets, seen);
    }

    // --------------------------------------------------------------------------------- helpers


    private static boolean matches(Set<String> datasets, @Nullable String name)
    {
        String upper = upper(name);
        // An unresolved `--` domain names no concrete dataset; never suppress on a guess.
        return upper != null && !upper.contains("--") && datasets.contains(upper);
    }


    private static void addDataset(Set<String> out, @Nullable String name)
    {
        String upper = upper(name);
        if (upper != null && !upper.isEmpty() && !upper.contains("--") && !upper.startsWith("$")
                && !"*".equals(upper))
        {
            out.add(upper);
        }
    }


    private static @Nullable String qualifierOf(@Nullable String name)
    {
        if (name == null || name.startsWith("$"))
        {
            return null;
        }
        int dot = name.indexOf('.');
        return dot <= 0 ? null : name.substring(0, dot);
    }


    private static @Nullable String nameOfArg(Expr arg)
    {
        return switch (arg)
        {
        case Expr.Ref ref -> ref.name();
        case Expr.Lit lit when lit.kind() == Expr.LitKind.STRING -> String.valueOf(lit.value());
        default -> null;
        };
    }


    private static @Nullable String upper(@Nullable String value)
    {
        return value == null ? null : value.trim().toUpperCase(Locale.ROOT);
    }

}
