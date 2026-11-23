package net.cumba.corej.core.model;

import com.fasterxml.jackson.annotation.JsonGetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSetter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.SequencedMap;
import java.util.SequencedSet;
import java.util.Set;
import lombok.AccessLevel;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.Setter;
import net.cumba.datatable.report.Severity;
import org.jspecify.annotations.Nullable;

/**
 * One rule of a rule package, as bound from its JSON document: identity ({@code Core}),
 * authorities, scope, requirements, the check (plain or level-keyed) and precondition, bindings,
 * match datasets, grouping, outcome and the expansion settings, plus what the loader derives and
 * records (load key, load error, compiled bindings, native check expression).
 * <p>
 * A Lombok bean with setters for the binding; once a rule has been handed to the engine it must not
 * be mutated (see {@code RuleRunner.execute}'s thread-safety contract).
 * </p>
 */
@Data
@NoArgsConstructor
public class Rule
{

    private @Nullable String id;

    @JsonProperty("Core")
    private @Nullable RuleCore core;

    @JsonProperty("Description")
    private @Nullable String description;

    /**
     * {@code Rule_Type} is <b>gone</b> ({@code PLAN-leaf-scope-domain-inference.md}, owner ruling 6
     * / Q3): the engine routes on the inferred {@link #evaluationDomain}, and the one non-derivable
     * bit the taxonomy carried is the explicit {@link #variableUniverse}. This binding survives
     * <em>solely to reject the key</em> — Jackson would otherwise silently ignore it — by recording
     * it here for {@link net.cumba.corej.core.RulePackageLoader} to turn into a load error carrying
     * the migration guidance. Never serialised.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private @Nullable String rejectedRuleType;

    /**
     * Typed {@code Sensitivity}; {@code null} when the JSON field is absent <em>or</em> carried an
     * unrecognized string. JSON binding goes through the {@code @JsonSetter}/{@code @JsonGetter}
     * pair below; the raw string is kept in {@link #rawSensitivity} so
     * {@link net.cumba.corej.core.RulePackageLoader} can fail loud on present-but-invalid values
     * while an absent field keeps the {@code null} semantics. Both fields carry {@code @JsonIgnore}
     * — without it Jackson would auto-detect the Lombok accessors and emit duplicate properties
     * alongside the title-case key. The Lombok-generated typed accessors stay for programmatic use.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private @Nullable Sensitivity sensitivity;

    /** Raw JSON {@code Sensitivity} string, kept verbatim for load-time validation / round-trip. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private @Nullable String rawSensitivity;

    /** Typed {@code Executability}; see {@link #sensitivity} for the raw/typed binding contract. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Setter(AccessLevel.NONE)
    private @Nullable Executability executability;

    /**
     * Raw JSON {@code Executability} string, kept verbatim for load-time validation / round-trip.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private @Nullable String rawExecutability;

    /**
     * Typed {@code Severity}; see {@link #sensitivity} for the raw/typed binding contract.
     *
     * <p>
     * &#9873;&#9873; <b>{@code null} means "absent", which means {@link Severity#ERROR}</b> — read
     * it through {@link #effectiveSeverity()}, never by testing this field for {@code null} to mean
     * anything else. The field is <b>omitted whenever it equals the default</b> (Plan C ruling 5),
     * so ~3 473 of the 3 804 shipped rules carry no {@code Severity} key at all and
     * {@code Severity: "Error"} is not a legal shipped spelling — {@code RuleCanonicalizer} strips
     * it. That mirrors {@code ConformanceRule.effectiveSeverity()} in
     * {@code corej-define-conformance}, which has shipped the same absent-means-ERROR convention on
     * a sibling corpus.
     * </p>
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private @Nullable Severity severity;

    /** Raw JSON {@code Severity} string, kept verbatim for load-time validation / round-trip. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private @Nullable String rawSeverity;

    /**
     * Typed {@code Variable_Universe} ({@code PLAN-leaf-scope-domain-inference.md} §3.7): which
     * variables the VAR cursor iterates. {@code null} (absent) means {@link VariableUniverse#DATA};
     * see {@link #sensitivity} for the raw/typed binding contract.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private @Nullable VariableUniverse variableUniverse;

    /** Raw JSON {@code Variable_Universe} string, kept verbatim for load-time validation. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private @Nullable String rawVariableUniverse;

    /**
     * Typed programmatic setter (review F5). Hand-written (winning over the Lombok
     * {@code @Data}-generated setter) so the raw JSON string stays in sync: a non-null enum
     * rewrites the raw field to its canonical JSON value, {@code null} clears it. Without the sync,
     * loading a rule with an invalid raw (e.g. {@code "Recodr"}) and later calling
     * {@code setSensitivity(null)} would leave {@link #getSensitivityJson()} resurfacing the stale
     * raw string on serialization.
     *
     * @param sensitivity
     *            the typed value, or {@code null} to clear the field
     */
    public void setSensitivity(@Nullable Sensitivity sensitivity)
    {
        this.sensitivity = sensitivity;
        this.rawSensitivity = sensitivity != null ? sensitivity.getJsonValue() : null;
    }


    /** Typed programmatic setter; see {@link #setSensitivity} for the raw-sync contract (F5). */
    public void setSeverity(@Nullable Severity severity)
    {
        this.severity = severity;
        this.rawSeverity = severity != null ? severity.getJsonValue() : null;
    }


    /**
     * The rule's effective severity: the authored value, or {@link Severity#ERROR} when the field
     * is absent.
     *
     * <p>
     * This is the <b>only</b> correct way to read a rule's severity. An absent {@code Severity} is
     * not "unknown" — it is {@code ERROR}, stated once here so no caller has to remember it.
     * </p>
     *
     * @return the authored severity, or {@link Severity#ERROR} when none was authored
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public Severity effectiveSeverity()
    {
        return severity != null ? severity : Severity.ERROR;
    }


    /**
     * The rule's declared check levels, <b>never {@code null}</b> — the single documented reader of
     * {@link #checkLevels} (Plan C &#167;3.3).
     *
     * <p>
     * Precedence: the authored level map when there is one; otherwise the synthesised one-level map
     * <code>{effectiveSeverity(): (check, null)}</code>, which is what a plain {@code Check:}
     * <em>means</em> — "one level, at the rule's {@code Severity}". A rule with no {@code Check:}
     * at all yields an empty map.
     * </p>
     *
     * <p>
     * &#9888;&#9888; <b>Every walker that validates or collects over a rule's Check must read this,
     * not {@code getCheck()}.</b> {@code getCheck()} is the strictest level alone; a gate that
     * reads it sees nothing of a weaker level, so a malformed operand, an undeclared provider
     * dependency or an unresolved wildcard sitting in an {@code INFO} level would load clean and
     * misbehave at runtime. Structural readers that genuinely want the rule's strongest statement
     * (the {@code --}-expansion seam) keep reading {@code getCheck()} on purpose. ⚑ The other such
     * reader was the retired cohort key ({@code PLAN-retire-cohort-runner.md}).
     * </p>
     *
     * @return the declared levels, strictest first; empty when the rule declares no Check
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public SequencedMap<Severity, LevelCheck> effectiveCheckLevels()
    {
        if (checkLevels != null)
        {
            return checkLevels;
        }
        if (check == null)
        {
            return new LinkedHashMap<>(0);
        }
        return LevelCheck.single(effectiveSeverity(), check);
    }


    /**
     * Every binding of the rule — its compiled bindings ({@code getCompiledBindings()}) — in
     * <b>authored order</b> ({@code PLAN-binding-expressions} §5.0). Never {@code null}; empty when
     * the rule declares none. Since runbook W8 ({@code PLAN-retire-operation-surface}) a binding
     * has exactly one kind: the loader materialises every {@code Bindings:} entry as a
     * {@link CompiledBinding} (the operation kind went with the carrier), so this is the one view
     * every reader that resolves a {@code $}-name, orders bindings or walks them reads.
     *
     * @return the ordered bindings; empty when the rule has none
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public List<CompiledBinding> bindingOrder()
    {
        return compiledBindings == null ? List.of() : List.copyOf(compiledBindings);
    }


    /**
     * The compiled binding named {@code name}, or {@code null} when the rule has none by that name.
     *
     * @param name
     *            the {@code $}-name
     * @return the compiled binding, or {@code null}
     */
    public @Nullable CompiledBinding compiledBinding(@Nullable String name)
    {
        if (name == null || compiledBindings == null)
        {
            return null;
        }
        for (CompiledBinding compiled : compiledBindings)
        {
            if (compiled.name().equals(name))
            {
                return compiled;
            }
        }
        return null;
    }


    /**
     * Every declared level's condition, strictest first — the walk surface for a gate or a
     * collector that must see the <b>whole</b> rule rather than only its strongest statement.
     *
     * <p>
     * Shorthand for {@code effectiveCheckLevels().values()} mapped to conditions; a one-element
     * list holding exactly {@code getCheck()} for every rule that authors a plain {@code Check:},
     * so widening a walker to it cannot change what that walker does on the shipped corpus.
     * </p>
     *
     * @return the conditions of every declared level; empty when the rule declares no Check
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public List<CheckCondition> checkConditions()
    {
        if (checkLevels == null)
        {
            return check == null ? List.of() : List.of(check);
        }
        List<CheckCondition> out = new ArrayList<>(checkLevels.size());
        for (LevelCheck level : checkLevels.values())
        {
            out.add(level.condition());
        }
        return out;
    }


    /**
     * Sets the strictest level's condition, keeping the {@link #checkLevels} invariant.
     *
     * <p>
     * Hand-written (winning over the Lombok {@code @Data} setter) because {@link #check}
     * <em>is</em> the first entry of {@link #checkLevels} when a level map is present: the loader's
     * raising and canonicalisation seams ({@code RulePackageLoader.installNativeExpr}) and the
     * generators rewrite the Check through this setter, and a level map left holding the
     * pre-rewrite condition would evaluate the un-inlined tree at its own level.
     * </p>
     *
     * @param check
     *            the strictest level's condition, or {@code null} to clear the whole Check
     */
    public void setCheck(@Nullable CheckCondition check)
    {
        this.check = check;
        if (check == null)
        {
            // No Check at all — a level map would have nothing to be the strictest entry of.
            this.checkLevels = null;
            return;
        }
        if (checkLevels != null && !checkLevels.isEmpty())
        {
            // Rebuild rather than mutate in place: setCheckLevels stores the map wrapped
            // unmodifiable, so a put() here would throw UnsupportedOperationException on every
            // setCheck-after-setCheckLevels call.
            Map.Entry<Severity, LevelCheck> strictest = checkLevels.firstEntry();
            LinkedHashMap<Severity, LevelCheck> rebuilt = new LinkedHashMap<>(checkLevels);
            rebuilt.put(strictest.getKey(), new LevelCheck(check, strictest.getValue().message()));
            this.checkLevels = java.util.Collections.unmodifiableSequencedMap(rebuilt);
        }
    }


    /**
     * Sets the level map, keeping the {@link #check} invariant.
     *
     * <p>
     * Hand-written for the same reason {@link #setCheck} is, from the other side: the three
     * {@code new Rule()} clone sites in {@code net.cumba.corej.core.gen} rewrite a template's Check
     * <em>and</em> its levels, and the two must not disagree about the strictest condition.
     * </p>
     *
     * @param levels
     *            the level map, strictest first, or {@code null} for a plain single-level Check
     */
    public void setCheckLevels(@Nullable SequencedMap<Severity, LevelCheck> levels)
    {
        // LevelCheck.byLadder both re-orders strictest-first (§3.4 step 3 — the deserialiser
        // already sorts, but a map handed in programmatically may arrive in any order, and an
        // unsorted map would let the WEAKEST rung claim first with nothing noticing) and takes the
        // defensive copy: the map is handed in by the loader, the Jackson binding and the three
        // gen/ clone sites, and is then read on the per-rule-execution path. Copying here — a
        // cold, load-time path — lets effectiveCheckLevels() share the map with no allocation.
        this.checkLevels = levels == null ? null
                : java.util.Collections.unmodifiableSequencedMap(LevelCheck.byLadder(levels));
        if (this.checkLevels != null && !this.checkLevels.isEmpty())
        {
            // Read the strictest entry off the LADDER-ORDERED map, never off the caller's map,
            // whose first entry may be any rung.
            this.check = this.checkLevels.firstEntry().getValue().condition();
        }
    }


    /**
     * Jackson binding for {@code Check}: dispatches &#167;3.3's grammar (plain condition / level
     * map / grammar violation) and lands each in its own field.
     *
     * <p>
     * &#9873; Like {@link #setSeverityJson}, a malformed value is <b>kept, not thrown</b>: the
     * violation goes to {@link #rawCheckLevels} so {@code RulePackageLoader.validateEnumFields} can
     * report it as a per-rule load error naming the rule, instead of aborting the package load with
     * a Jackson exception that names none.
     * </p>
     *
     * @param binding
     *            the bound {@code Check:} value
     */
    @JsonSetter("Check")
    public void setCheckJson(@Nullable RuleCheck binding)
    {
        if (binding == null)
        {
            this.check = null;
            this.checkLevels = null;
            this.rawCheckLevels = null;
            return;
        }
        this.rawCheckLevels = binding.grammarError();
        if (binding.levels() != null)
        {
            setCheckLevels(binding.levels());
        }
        else
        {
            this.checkLevels = null;
            this.check = binding.single();
        }
    }


    /**
     * Jackson serialization of {@code Check}: the level map when the rule declares one, else the
     * plain condition — which is what every shipped rule emits, byte-identically to the binding
     * this pair replaced.
     *
     * @return the {@code Check} payload, or {@code null} when the rule declares none
     */
    @JsonGetter("Check")
    @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = RuleCheckSerializer.class)
    public @Nullable Object getCheckJson()
    {
        return checkLevels != null ? checkLevels : check;
    }


    /** Typed programmatic setter; see {@link #setSensitivity} for the raw-sync contract (F5). */
    public void setVariableUniverse(@Nullable VariableUniverse variableUniverse)
    {
        this.variableUniverse = variableUniverse;
        this.rawVariableUniverse = variableUniverse != null ? variableUniverse.getJsonValue()
                : null;
    }


    /**
     * The Output_Variables list every execution-side consumer reads (EC-37): the derived
     * {@link #effectiveOutputVariables} installed by
     * {@code RulePackageLoader#deriveOutputVariables}. Never {@code null}.
     *
     * <p>
     * ⚠ No lossy fallback (2026-10-04, {@code PLAN-redundant-output-variables-sweep} Q6 / M1).
     * Until then this fell back to the authored {@code Outcome.Output_Variables} — the shape the
     * retired {@code -Dcorej.autoOutputVariables=false} kill switch presented. Since that plan
     * swept the corpus of every authored entry the derivation produces, the authored list is a
     * <em>lossy</em> stand-in (2 029 rules author none at all), so a rule whose derivation never
     * ran — one an embedder or a test built by hand, which the loader and the three generation
     * sites never produce — is <b>derived here, on first read</b>, exactly as the loader would have
     * ({@code OutputVariableDeriver.derive} / {@code excludedOf}, memoised on the rule). Measured
     * before choosing this over failing loud: 45 engine test classes project hand-built rules
     * through the report builder, the Stage B gate and the classifier, and {@code StageBChecker}
     * turns a throw into a soft {@code CHECKER_FAILURE} finding — so a throw would not have been
     * loud where it mattered. The one list that stays authored is a rule that <b>failed to
     * load</b>: the loader derives nothing for it, its ERROR sentinel still projects, and the
     * authored list with every {@code !X} exclusion token stripped <em>and</em> applied
     * ({@link OutputVariableToken#applyExclusions}) is the most faithful answer there — never a raw
     * token or an excluded name.
     * </p>
     *
     * <p>
     * The first-read derivation is idempotent and memoised: {@code derive} and {@code excludedOf}
     * are pure functions of this rule's authored fields, so every call returns an equal list. Two
     * threads racing on an underived rule may both derive and both store, which is benign — each
     * stores an equal value, and since the stored list is immutable ({@code List.copyOf}) a reader
     * sees either {@code null} (and derives again) or a complete list. Like
     * {@link #excludedOutputVariables}, the memo is runtime state and takes no part in
     * {@code equals} / {@code hashCode} / {@code toString}.
     * </p>
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public List<String> effectiveOutputVariablesOrAuthored()
    {
        if (effectiveOutputVariables != null)
        {
            return effectiveOutputVariables;
        }
        if (loadError != null)
        {
            return OutputVariableToken
                    .applyExclusions(outcome != null ? outcome.getOutputVariables() : null);
        }
        List<String> derived = net.cumba.corej.core.exec.OutputVariableDeriver.derive(this);
        excludedOutputVariables = net.cumba.corej.core.exec.OutputVariableDeriver.excludedOf(this);
        effectiveOutputVariables = derived;
        return derived;
    }


    /**
     * The names the author excluded from this rule's findings with {@code !X} entries
     * ({@link OutputVariableToken}): the set {@code RulePackageLoader#deriveOutputVariables} stored
     * next to {@link #effectiveOutputVariables}, else — when the derivation did not run — the same
     * set read straight off the authored list. Runtime fallbacks that infer output columns outside
     * the derivation ({@code RuleRunner}'s Fix #15 Check-leaf inference, the builders' "no
     * Output_Variables" defaults) filter by it, so an excluded variable is absent on every
     * projection path. Never {@code null}.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public Set<String> excludedOutputVariablesOrAuthored()
    {
        if (excludedOutputVariables != null)
        {
            return excludedOutputVariables;
        }
        return OutputVariableToken
                .exclusions(outcome != null ? outcome.getOutputVariables() : null);
    }


    /**
     * The rule's own keyword-bearing form of each operand-backed accessor call, by operand name
     * ({@code OutputVariableDeriver#operandFormsOf}; {@code PLAN-stopped-rule-engine-fixes} SR6
     * (a)): the finding projection evaluates {@code max_value_length(variable_name,
     * unit="bytes")} for {@code variable_max_size} where the Check wrote it, the plain form
     * elsewhere. A pure function of the compiled Check, derived on first read and memoised like
     * {@link #staticBindingTypes()}: the memo is keyed on the identity of the compiled Check
     * ({@link #checkExpr} and {@link #checkLevelExprs}), so a copy whose Check was replaced —
     * {@code RuleSpecialiser}'s copy-on-write, which carries every field across reflectively —
     * re-derives instead of reading its template's {@code --} forms. A racing second derivation
     * stores an equal map. Never {@code null}; empty for a rule without such a call.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public Map<String, net.cumba.corej.core.expr.ast.Expr> operandForms()
    {
        OperandForms memo = operandForms;
        net.cumba.corej.core.expr.ast.Expr expr = checkExpr;
        Map<Severity, net.cumba.corej.core.expr.ast.Expr> levelExprs = checkLevelExprs;
        if (memo != null && memo.checkExpr() == expr && memo.levelExprs() == levelExprs)
        {
            return memo.forms();
        }
        Map<String, net.cumba.corej.core.expr.ast.Expr> forms = net.cumba.corej.core.exec.OutputVariableDeriver
                .operandFormsOf(this);
        operandForms = new OperandForms(expr, levelExprs, forms);
        return forms;
    }


    /**
     * Every call of this rule that names both a {@code domain=} and a {@code group=} keyword — the
     * grouped calls over another dataset whose key {@code GroupKeyPrepass} decides before any row
     * ({@code PLAN-structural-group-key-check}, {@code REG-Q4} QK16 / QK19) — in its compiled
     * bindings, its Check, its level expressions and its Precondition, nested calls included, in
     * walk order, duplicates kept. A pure function of the compiled expressions, derived on first
     * read and memoised like {@link #operandForms()}: keyed on the identity of the compiled Check,
     * its level expressions and the bindings list, so a {@code RuleSpecialiser} copy re-derives.
     * Never {@code null}; empty for a rule without such a call (most rules).
     *
     * @return the grouped calls over another dataset
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public List<net.cumba.corej.core.expr.ast.Expr.Call> groupKeyCalls()
    {
        GroupKeyCalls memo = groupKeyCalls;
        net.cumba.corej.core.expr.ast.Expr expr = checkExpr;
        Map<Severity, net.cumba.corej.core.expr.ast.Expr> levelExprs = checkLevelExprs;
        List<CompiledBinding> bindings = compiledBindings;
        if (memo != null && memo.checkExpr() == expr && memo.levelExprs() == levelExprs
                && memo.bindings() == bindings)
        {
            return memo.calls();
        }
        List<net.cumba.corej.core.expr.ast.Expr.Call> calls = new ArrayList<>(0);
        if (bindings != null)
        {
            for (CompiledBinding binding : bindings)
            {
                collectGroupKeyCalls(binding.expression(), calls);
            }
        }
        if (expr != null)
        {
            collectGroupKeyCalls(expr, calls);
        }
        if (levelExprs != null)
        {
            for (net.cumba.corej.core.expr.ast.Expr level : levelExprs.values())
            {
                collectGroupKeyCalls(level, calls);
            }
        }
        if (preconditionExpr != null)
        {
            collectGroupKeyCalls(preconditionExpr, calls);
        }
        List<net.cumba.corej.core.expr.ast.Expr.Call> out = List.copyOf(calls);
        groupKeyCalls = new GroupKeyCalls(expr, levelExprs, bindings, out);
        return out;
    }


    /** The walker of {@link #groupKeyCalls()}: every node of the public AST. */
    private static void collectGroupKeyCalls(net.cumba.corej.core.expr.ast.Expr e,
            List<net.cumba.corej.core.expr.ast.Expr.Call> out)
    {
        switch (e)
        {
        case net.cumba.corej.core.expr.ast.Expr.Call call ->
        {
            if (call.kwargs().containsKey("domain") && call.kwargs().containsKey("group"))
            {
                out.add(call);
            }
            for (net.cumba.corej.core.expr.ast.Expr arg : call.args())
            {
                collectGroupKeyCalls(arg, out);
            }
            for (net.cumba.corej.core.expr.ast.Expr arg : call.kwargs().values())
            {
                collectGroupKeyCalls(arg, out);
            }
        }
        case net.cumba.corej.core.expr.ast.Expr.Binary b ->
        {
            collectGroupKeyCalls(b.left(), out);
            collectGroupKeyCalls(b.right(), out);
        }
        case net.cumba.corej.core.expr.ast.Expr.And and ->
        {
            for (net.cumba.corej.core.expr.ast.Expr part : and.parts())
            {
                collectGroupKeyCalls(part, out);
            }
        }
        case net.cumba.corej.core.expr.ast.Expr.Or or ->
        {
            for (net.cumba.corej.core.expr.ast.Expr part : or.parts())
            {
                collectGroupKeyCalls(part, out);
            }
        }
        case net.cumba.corej.core.expr.ast.Expr.Not not -> collectGroupKeyCalls(not.inner(), out);
        case net.cumba.corej.core.expr.ast.Expr.Lit lit ->
        {
            if (lit.value() instanceof List<?> items)
            {
                for (Object item : items)
                {
                    if (item instanceof net.cumba.corej.core.expr.ast.Expr x)
                    {
                        collectGroupKeyCalls(x, out);
                    }
                }
            }
        }
        case net.cumba.corej.core.expr.ast.Expr.Ref _ ->
        {
            // a leaf: a column or a $-reference (its binding is walked on its own)
        }
        }
    }


    /**
     * The stage-A static type of each of this rule's bindings ({@code StageAChecker.bindingTypes})
     * — the finding's type source for a binding that answers no value
     * ({@code PLAN-output-variable-null-key-provenance} H3). A pure function of the rule's compiled
     * bindings, computed on first read and memoised (T2 LOW-4: it was re-derived on every (rule ×
     * dataset) execution); the memo is keyed on the bindings list's identity, so replacing the
     * bindings re-derives. Two threads racing on the first read may both derive and both store,
     * which is benign — each stores an equal, immutable map.
     *
     * @return the types by {@code $}-name; empty when the rule has no bindings or the walk failed
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public Map<String, net.cumba.corej.core.expr.typed.ExprType> staticBindingTypes()
    {
        StaticBindingTypes memo = staticBindingTypes;
        List<CompiledBinding> source = compiledBindings;
        if (memo != null && memo.source() == source)
        {
            return memo.types();
        }
        Map<String, net.cumba.corej.core.expr.typed.ExprType> types = net.cumba.corej.core.expr.typed.StageAChecker
                .bindingTypes(this);
        staticBindingTypes = new StaticBindingTypes(source, types);
        return types;
    }


    /**
     * The rule-level grouping key every execution-side consumer reads: {@code Grouping.Variables}.
     * {@code null} when the rule declares no {@code Grouping:} block (or one without
     * {@code Variables}) — which is the "not a grouped rule" signal, so callers must keep
     * distinguishing {@code null} from an empty list. (The flat {@code Grouping_Variables:} key is
     * retired, a load error naming the block, {@code PLAN-language-retirements} R1.)
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public @Nullable List<String> effectiveGroupingVariables()
    {
        return grouping != null ? grouping.getVariables() : null;
    }


    /**
     * The rule's variable requirements — {@code Requirements.Variables}.
     *
     * <p>
     * This was the dual-read shim that carried the corpus across the {@code Scope.Variables} →
     * {@code Requirements.Variables} migration ({@code plans/done/PLAN-scope-requirements-split.md}
     * phase 1). Phase 5 dropped the legacy binding, so there is exactly one spelling left and this
     * is now a plain accessor. It is kept — rather than inlined at its ~20 call sites — for the
     * same reason {@link #effectiveGroupingVariables()} is: it is the single documented reader, and
     * a future second spelling resolves here or nowhere.
     * </p>
     *
     * <p>
     * ⛔ {@code getScope().getVariables()} no longer exists: {@link Scope} has no {@code Variables}
     * property, and a surviving {@code Scope: {Variables: …}} in a corpus rule is a load error
     * (gate R1), not a silently-unscoped rule.
     * </p>
     *
     * @return the effective variable requirement, or {@code null} when the rule declares none
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public @Nullable VariableRequirement effectiveVariableRequirement()
    {
        return requirements == null ? null : requirements.getVariables();
    }


    /**
     * The authored rule-level {@code keep_missings}, or {@code null} when the rule is silent (every
     * shipped rule today). The {@code Grouping:} block carries it (the retired flat
     * {@code Grouping_Variables:} form had nowhere to put it, which was the point of the
     * restructuring).
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public @Nullable Boolean groupingKeepMissings()
    {
        return grouping != null ? grouping.getKeepMissings() : null;
    }


    /**
     * Jackson binding for the retired {@code Rule_Type} key: records the offending value so the
     * loader rejects the rule with the migration guidance (owner ruling 6). There is no getter —
     * the key is never written back.
     */
    @JsonSetter("Rule_Type")
    public void setRuleTypeJson(@Nullable String raw)
    {
        // Key presence is what is rejected: an explicit JSON null reaches this setter too, and
        // "Rule_Type": null is still a rule carrying the retired field.
        this.rejectedRuleType = raw != null ? raw : "null";
    }


    /** Jackson binding for {@code Sensitivity}: stores the raw string and the parsed enum. */
    @JsonSetter("Sensitivity")
    public void setSensitivityJson(@Nullable String raw)
    {
        this.rawSensitivity = raw;
        this.sensitivity = Sensitivity.fromJson(raw);
    }


    /**
     * Jackson serialization of {@code Sensitivity}: the canonical enum value when valid, otherwise
     * the raw string verbatim.
     *
     * @return the JSON value for {@code Sensitivity}, or {@code null} when absent
     */
    @JsonGetter("Sensitivity")
    public @Nullable String getSensitivityJson()
    {
        return sensitivity != null ? sensitivity.getJsonValue() : rawSensitivity;
    }


    /**
     * Jackson binding for {@code Severity}: stores the raw string and the leniently-parsed enum.
     *
     * <p>
     * &#9873; It parses through {@link Severity#parseOrNull}, <b>not</b> the strict
     * {@link Severity#fromJson}, precisely so an invalid authored value survives to
     * {@code RulePackageLoader.validateEnumFields} and is reported as a per-rule load error naming
     * the rule — rather than aborting deserialisation with a Jackson exception that names none. The
     * strict door stays strict for <em>report</em> deserialisation, where nothing revalidates.
     * </p>
     *
     * @param raw
     *            the authored spelling, kept verbatim
     */
    @JsonSetter("Severity")
    public void setSeverityJson(@Nullable String raw)
    {
        this.rawSeverity = raw;
        this.severity = Severity.parseOrNull(raw);
    }


    /**
     * Jackson serialization of {@code Severity}: the canonical enum value when valid, otherwise the
     * raw string verbatim.
     *
     * @return the JSON value for {@code Severity}, or {@code null} when absent
     */
    @JsonGetter("Severity")
    public @Nullable String getSeverityJson()
    {
        return severity != null ? severity.getJsonValue() : rawSeverity;
    }


    /** Jackson binding for {@code Executability}: stores the raw string and the parsed enum. */
    @JsonSetter("Executability")
    public void setExecutabilityJson(@Nullable String raw)
    {
        this.rawExecutability = raw;
        this.executability = Executability.fromJson(raw);
    }


    /**
     * Jackson serialization of {@code Executability}: the canonical enum value when valid,
     * otherwise the raw string verbatim.
     *
     * @return the JSON value for {@code Executability}, or {@code null} when absent
     */
    @JsonGetter("Executability")
    public @Nullable String getExecutabilityJson()
    {
        return executability != null ? executability.getJsonValue() : rawExecutability;
    }


    /** Jackson binding for {@code Variable_Universe}: stores the raw string and the parsed enum. */
    @JsonSetter("Variable_Universe")
    public void setVariableUniverseJson(@Nullable String raw)
    {
        this.rawVariableUniverse = raw;
        this.variableUniverse = VariableUniverse.fromJson(raw);
    }


    /**
     * Serialises the typed value when set, else the raw string (so an invalid value round-trips).
     */
    @JsonGetter("Variable_Universe")
    public @Nullable String getVariableUniverseJson()
    {
        return variableUniverse != null ? variableUniverse.getJsonValue() : rawVariableUniverse;
    }

    /**
     * Project-specific enrichment recording, for a rule that is not directly executable, what the
     * engine must do to run it (wildcard expansion / template generation) or why it cannot run. See
     * {@link ExecutabilityHint}. Absent on directly-executable rules.
     */
    @JsonProperty("ExecutabilityHint")
    private @Nullable ExecutabilityHint executabilityHint;

    @JsonProperty("Authorities")
    private @Nullable List<Authority> authorities;

    @JsonProperty("Scope")
    private @Nullable Scope scope;

    /**
     * What the rule needs in order to answer at all, as opposed to which datasets it is about
     * ({@link Requirements}; {@code plans/done/PLAN-scope-requirements-split.md}).
     */
    @JsonProperty("Requirements")
    private @Nullable Requirements requirements;

    /**
     * The <b>strictest declared level's</b> condition — and, for every rule that authors a plain
     * {@code Check:}, simply that condition.
     *
     * <p>
     * &#9873;&#9873; <b>The meaning of this field did not change when level-keyed Checks landed
     * (Plan C &#167;3.3).</b> A rule with no level map declares exactly one level, at
     * {@link #effectiveSeverity()}, and this holds its condition; a rule with a level map holds the
     * <em>first</em> (strictest) level's condition here, which the load gate pins to equal the
     * rule's {@code Severity}. That is why the ~30 structural {@code getCheck()} readers stayed
     * correct and untouched: they all want "the rule's Check" in the sense of its strongest
     * statement. A reader that must see <em>every</em> level — a validation walker, the
     * output-variable derivation, the provider-requirement scan — reads
     * {@link #effectiveCheckLevels()} instead.
     * </p>
     *
     * <p>
     * The JSON binding goes through the {@code @JsonSetter}/{@code @JsonGetter} pair below (the
     * same shape {@code Sensitivity} and {@code Severity} use), because the {@code Check:} key can
     * bind to either this field or {@link #checkLevels} and a Jackson field binding cannot
     * dispatch.
     * </p>
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private @Nullable CheckCondition check;

    /**
     * The rule's level-keyed {@code Check} (Plan C &#167;3.3), ordered <b>strictest first</b>
     * ({@code REJECT} &rarr; {@code ERROR} &rarr; {@code WARNING} &rarr; {@code INFO}), or
     * {@code null} when the rule authored a plain {@code Check:} — which is every shipped rule.
     *
     * <p>
     * &#9873; <b>Read {@link #effectiveCheckLevels()}, not this field.</b> {@code null} here does
     * not mean "no levels": it means "one level, at {@link #effectiveSeverity()}, whose condition
     * is {@link #check}", and the accessor states that once so no caller has to.
     * </p>
     *
     * <p>
     * The invariant {@code checkLevels.firstEntry().getValue().condition() == check} is maintained
     * by {@link #setCheck} and {@link #setCheckLevels}; the load gate additionally pins
     * {@code checkLevels.firstKey() == effectiveSeverity()}.
     * </p>
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private @Nullable SequencedMap<Severity, LevelCheck> checkLevels;

    /**
     * A &#167;3.3 grammar violation in the authored {@code Check:} — a mixed level map, an unknown
     * level name — kept verbatim for load-time validation, exactly as {@link #rawSeverity} is.
     *
     * <p>
     * A Jackson deserialiser cannot name the offending rule, so the violation rides here until
     * {@code RulePackageLoader.validateEnumFields} turns it into a per-rule {@link #loadError} that
     * does. When it is non-null, {@link #check} is {@code null}: nothing binds, so nothing
     * evaluates.
     * </p>
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private @Nullable String rawCheckLevels;

    @JsonProperty("Outcome")
    private @Nullable Outcome outcome;

    /**
     * The authored {@code Bindings:} block — each entry {@code name:} + {@code expression:}
     * ({@link Binding}). The 7b authoring surface (owner rulings 2026-09-17) replacing the retired
     * {@code Operations:} block; {@code RulePackageLoader.materialiseBindings} parses it into
     * {@link #compiledBindings}.
     */
    @JsonProperty("Bindings")
    private @Nullable List<Binding> bindings;

    /**
     * The rule's <b>compiled</b> bindings — every {@code Bindings:} entry, parsed once and compiled
     * like the {@code Check} ({@code PLAN-binding-expressions}, wave 0 of
     * {@code RUNBOOK-operations-to-functions}; since runbook W8 the ONLY kind of binding — the
     * operation record that used to sit beside it went with the retired carrier). Materialised by
     * {@code RulePackageLoader.materialiseBindings}; runtime-only, never serialised.
     *
     * <p>
     * ⛔ A reader that must see every binding reads {@link #bindingOrder()}, never this list alone.
     * </p>
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private @Nullable List<CompiledBinding> compiledBindings;

    /**
     * ⛔ Phase 7b (owner ruling 2026-09-17, "no legacy engine forms"): the pre-rename
     * {@code Operations:} block fails LOUD at binding, naming the replacement — the same contract
     * phase 7d gave the retired operator-leaf Check ({@link CheckConditionDeserializer}). Without
     * this setter the lenient mapper ({@code FAIL_ON_UNKNOWN_PROPERTIES=false}) would drop the
     * whole block in silence and every {@code $}-reference would dangle.
     *
     * @param ignored
     *            the retired block's value, never bound
     * @throws net.cumba.corej.core.expr.RuleDefinitionException
     *             always
     */
    // Package-private, not private: invoked reflectively by Jackson, and both PMD and SpotBugs
    // flag an uncalled private method.
    @JsonProperty("Operations")
    void rejectRetiredOperationsKey(com.fasterxml.jackson.databind.@Nullable JsonNode ignored)
    {
        throw new net.cumba.corej.core.expr.RuleDefinitionException(
                "the `Operations:` block is retired — declare the bindings under `Bindings:`"
                        + " (each entry `name:` + `expression:`)");
    }

    @JsonProperty("Match_Datasets")
    private @Nullable List<MatchDataset> matchDatasets;

    /**
     * The rule-level {@code Grouping:} block — the grouping key plus its {@code keep_missings}
     * disposition; {@link #effectiveGroupingVariables()} reads its key.
     */
    @JsonProperty("Grouping")
    private @Nullable GroupingSpec grouping;

    /**
     * Fix #13: study-level precondition. When non-null, the engine evaluates this Check tree
     * against the dataset-level context before the main Check. If the precondition is false, the
     * rule is skipped (returns {@link net.cumba.corej.core.exec.RuleExecutionStatus#SKIPPED}) and
     * the main Check is never evaluated.
     * <p>
     * Engine extension beyond the upstream rule format — specified in
     * {@code corej-rules/documentation/CORE-RULES-SPECIFICATION.md}. When absent (all
     * currently-shipped rules), behaviour is unchanged.
     * </p>
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private @Nullable CheckCondition precondition;

    /**
     * A grammar violation in the authored {@code Precondition:} — a stray key beside the condition
     * keyword, no keyword at all — carried like {@link #rawCheckLevels} until the loader reports it
     * per rule ({@code PLAN-rule-unknown-keys-gate}, review E6 / E7). Non-null means
     * {@link #precondition} is {@code null}: nothing bound, nothing evaluates.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private @Nullable String rawPreconditionError;

    /**
     * Jackson binding for {@code Precondition}: the condition, or the carried grammar error — the
     * same shape as {@link #setCheckJson}, so a typo in a precondition costs one rule, not the
     * package, and a parked rule's typo is dropped with the rule.
     *
     * @param binding
     *            the bound {@code Precondition:} value
     */
    @JsonSetter("Precondition")
    @com.fasterxml.jackson.databind.annotation.JsonDeserialize(
            using = PreconditionDeserializer.class)
    public void setPreconditionJson(@Nullable RuleCheck binding)
    {
        if (binding == null)
        {
            this.precondition = null;
            this.rawPreconditionError = null;
            return;
        }
        this.rawPreconditionError = binding.grammarError();
        this.precondition = binding.single();
    }


    /**
     * Jackson serialization of {@code Precondition}: the condition as before.
     *
     * @return the precondition, or {@code null} when the rule declares none
     */
    @JsonGetter("Precondition")
    public @Nullable CheckCondition getPreconditionJson()
    {
        return precondition;
    }

    /**
     * The rule's {@code Expansion:} block — declared-token template expansion (see
     * {@link ExpansionDirective}). When non-empty the rule is a <b>template</b>: it never executes
     * itself; {@code net.cumba.corej.core.gen.WildcardExpander#tryExpand} replaces it with one
     * concrete rule per token binding, or skips it with a stated reason when the binding source
     * cannot be read.
     * <p>
     * Distinct from the engine-owned {@code xx}/{@code y}/{@code zz}/{@code w} markers, which need
     * no declaration; the two mechanisms are mutually exclusive on one rule (enforced at load).
     * </p>
     * <p>
     * Engine extension beyond the upstream rule format; specified in
     * {@code corej-rules/documentation/CORE-RULES-SPECIFICATION.md}, Engine Fields &#167;
     * {@code Expansion}.
     * </p>
     */
    @JsonProperty("Expansion")
    private @Nullable List<ExpansionDirective> expansion;

    /**
     * When {@code true}, the expansions of a wildcard template are skipped for variables that have
     * CDISC Library definitions (since Library-driven checks are more precise) —
     * {@code DatasetRuleResolver.applyTemplatePostFilters}. Honoured only on a template
     * ({@code WildcardExpander.isTemplate}); on any other rule it is read by nothing and
     * {@code true} is a load error ({@code PLAN-silently-ignored-authoring-inputs} E3).
     */
    @JsonProperty("skipIfLibraryDefined")
    private @Nullable Boolean skipIfLibraryDefined;

    /**
     * The declared SUPP merge (owner P-Q1, 2026-09-28; {@code PLAN-operation-replacements} §2.3):
     * {@code true} (the default when absent) lets a bare name the parent dataset does not carry
     * resolve to its {@code SUPP<domain>} qualifier per record — the SDTM supplemental-qualifier
     * merge every validator performs, here a pivot by reference — the merged view's SUPP part,
     * {@link net.cumba.corej.core.exec.EvaluationContext#suppQualifier}: readable by value and by
     * existence, never a variable of the parent for the variable-metadata surface (C1 ruled (a),
     * 2026-09-29) — and keeps the dotted existence pivot ({@code var_exists("AE.AETRTEM")} true
     * when SUPPAE carries the QNAM). {@code false} evaluates the raw dataset and answers both
     * pivots false. JSON key {@code "Supp_Merge"}.
     */
    @JsonProperty("Supp_Merge")
    private @Nullable Boolean suppMerge;

    /**
     * Whether the SUPP merge applies to this rule: {@code Supp_Merge} absent or {@code true}.
     *
     * @return {@code true} unless the rule declares {@code Supp_Merge: false}
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public boolean isSuppMergeEnabled()
    {
        return !Boolean.FALSE.equals(suppMerge);
    }

    /**
     * The key of the SUPP merge ({@code PLAN-merged-evaluation-table} §3.5.1, MET #13 / MET #18):
     * flat and optional next to {@link #suppMerge}, in the {@code Match_Datasets.Keys} shape — a
     * bare column name both sides carry, or a sided {@code {left: <evaluated>, right: <SUPP>}}
     * element ({@code {left: DOMAIN, right: RDOMAIN}}). {@code IDVAR} / {@code IDVARVAL} is the
     * indirect pair ("the column IDVAR names equals IDVARVAL") and is named whole or not at all.
     *
     * <p>
     * ⭐ <b>Absent means the IG's key</b> — {@code STUDYID}, {@code {left: DOMAIN, right: RDOMAIN}},
     * the subject keys {@code USUBJID} / {@code POOLID} / {@code APID} / {@code SPDEVID}, and the
     * pair (SDTMIG 3.4 §8.4.1, SENDIG 3.1.1 §8.3; {@code SuppMergeSpec.DEFAULT_KEYS}) — so the key
     * is named, never hidden magic (owner 2026-10-04). A component present on both sides is used,
     * on one side only ignored with a log WARNING, on neither ignored (MET #19). It keys the
     * evaluated dataset's qualifiers and a joined dataset's ({@code <Name>.<QNAM>}, MQ5) alike. The
     * SUPP side's cardinality is {@code n:1} per (key, QNAM) by construction and is not authorable
     * (OD-8).
     * </p>
     *
     * <p>
     * Held raw, like {@code MatchDataset}'s keys, so both element shapes round-trip and a malformed
     * element can be named; the loader's gates ({@code RulePackageLoader.checkSuppKeys}) refuse a
     * {@code Supp_Keys} under {@code Supp_Merge: false}, half of the pair, an empty list, a
     * qualified name and a malformed element. Read through {@link #suppKeyColumns()}. JSON key
     * {@code "Supp_Keys"}.
     * </p>
     */
    @JsonProperty("Supp_Keys")
    private com.fasterxml.jackson.databind.@Nullable JsonNode suppKeys;

    /**
     * The authored {@code Supp_Keys} in sided form, or {@code null} when the rule authors none (the
     * IG's default key applies). A bare element names the same column on both sides.
     *
     * @return the key components in authored order, or {@code null}
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public @Nullable List<net.cumba.datatable.merge.KeyColumn> suppKeyColumns()
    {
        if (suppKeys == null || suppKeys.isNull() || !suppKeys.isArray())
        {
            return null;
        }
        List<net.cumba.datatable.merge.KeyColumn> out = new ArrayList<>();
        for (com.fasterxml.jackson.databind.JsonNode n : suppKeys)
        {
            if (n.isTextual())
            {
                out.add(net.cumba.datatable.merge.KeyColumn.of(n.asText()));
            }
            else if (n.isObject() && n.path("left").isTextual() && n.path("right").isTextual())
            {
                out.add(net.cumba.datatable.merge.KeyColumn.sided(n.get("left").asText(),
                        n.get("right").asText()));
            }
        }
        return List.copyOf(out);
    }

    /**
     * Fix #24: numeric range filters applied to wildcard capture groups during expansion. Map key
     * is the capture-group token ({@code xx}, {@code zz}, {@code y}, {@code w}); value is a
     * {@link WildcardFilter} carrying inclusive {@code min} / {@code max} bounds.
     * <p>
     * The {@code WildcardExpander} drops candidate tuples whose captured group values fall outside
     * any configured filter. Group keys that don't appear in any leaf wildcard raise a load-time
     * error via {@link #loadError}.
     * </p>
     * <p>
     * Engine extension beyond the upstream rule format; specified in
     * {@code corej-rules/documentation/CORE-RULES-SPECIFICATION.md}, Engine Fields &#167;
     * {@code wildcards}. Used by CDISC-AD0078 / CDISC-AD0079 ({@code "xx > 01"}).
     * </p>
     */
    @JsonProperty("wildcards")
    private @Nullable Map<String, WildcardFilter> wildcards;

    /**
     * Fix #84 (Group B / B4): root-name exclusion list for empty-suffix wildcard pairing. Each
     * entry is a variable-name pattern (literal such as {@code TRTPN}, or wildcard such as
     * {@code *DTC} / {@code *FN}) that must NOT be treated as a pairing secondary during expansion
     * of a template. Applied by {@code WildcardExpander.expand} on <b>any</b> template, not only a
     * bare-{@code *} / {@code *N} / {@code *C} pairing one: every column a non-bare-{@code *}
     * wildcard matches is tested, and one matching an exclusion is dropped (on a pairing template,
     * so its pair never seeds a tuple). Populated from the PMDA ADaM sheet's verbatim "Exceptions:"
     * lists (e.g. AD0376 / AD1011). On a rule that is not a template
     * ({@code WildcardExpander.isTemplate}) it is read by nothing and a non-empty list is a load
     * error ({@code PLAN-silently-ignored-authoring-inputs} E2).
     * <p>
     * Engine extension beyond the upstream rule format; specified in
     * {@code corej-rules/documentation/CORE-RULES-SPECIFICATION.md}, Engine Fields &#167;
     * {@code wildcardExclude}.
     * </p>
     */
    @JsonProperty("wildcardExclude")
    private @Nullable List<String> wildcardExclude;

    /**
     * Fix #84 (Group B / B4): when {@code true}, an empty-suffix wildcard pairing template (bare
     * {@code *} primary co-anchored by a {@code *N} / {@code *C} secondary) only emits expansions
     * for secondary columns that appear in the curated CDISC-standard pair catalogue
     * ({@link net.cumba.corej.core.gen.WildcardPairCatalogue}). This implements the AD1012A
     * requirement to look only at the variable pairs the CDISC standards define.
     * <p>
     * Engine extension beyond the upstream rule format; specified in
     * {@code corej-rules/documentation/CORE-RULES-SPECIFICATION.md}, Engine Fields &#167;
     * {@code wildcardPairCatalogue}.
     * </p>
     */
    @JsonProperty("wildcardPairCatalogue")
    private @Nullable Boolean wildcardPairCatalogue;

    /**
     * Every JSON key that bound to no modelled property, in encounter order.
     *
     * <p>
     * The loader's mapper runs with {@code FAIL_ON_UNKNOWN_PROPERTIES} disabled, so an unknown key
     * would otherwise vanish without trace. This set only <em>records</em> them, it does not reject
     * anything. What rejects is the loader: {@code validateRetiredUnderscoreKeys} turns a
     * <em>retired</em> spelling (the {@code _}-prefixed field names this engine used before
     * {@code PLAN-underscore-field-retirement.md}) into a per-rule {@link #loadError} naming the
     * replacement, and since {@code PLAN-rule-unknown-keys-gate} (owner, 2026-09-25: "unknown keys
     * in a rule should always result in a load error") {@code validateUnknownKeys} reports
     * <b>every</b> other key here — and every collector of every nested block — as a load error
     * naming the key and its path. Until then a genuinely unknown key stayed silently dropped.
     * </p>
     *
     * <p>
     * Populated only at parse time, never serialised, and excluded from {@code equals} /
     * {@code hashCode} / {@code toString} so two rules that differ only in discarded keys still
     * compare equal (round-trip and fixture-comparison tests rely on that).
     * </p>
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @lombok.EqualsAndHashCode.Exclude
    @lombok.ToString.Exclude
    private final SequencedSet<String> unknownKeys = new LinkedHashSet<>();

    /**
     * Jackson's catch-all for unbound JSON keys; records the key name and drops the value.
     *
     * @param name
     *            the unbound JSON key
     * @param value
     *            its value — deliberately unread; only the key's presence is diagnostic
     */
    @com.fasterxml.jackson.annotation.JsonAnySetter
    void recordUnknownKey(String name, @Nullable Object value)
    {
        unknownKeys.add(name);
    }


    /**
     * The JSON keys of this rule that bound to no modelled property, in encounter order.
     *
     * @return an unmodifiable view of the collected unknown keys (empty when the rule was not
     *         parsed from JSON, or carried none)
     */
    public SequencedSet<String> getUnknownKeys()
    {
        return java.util.Collections.unmodifiableSequencedSet(unknownKeys);
    }

    /**
     * The key this rule was loaded under in its package's {@code rules} map — stamped by the loader
     * so a load error can name the rule even when its {@code Core.Id} is the thing that is misspelt
     * (review E5, {@code PLAN-rule-unknown-keys-gate}). Never authored, never serialised, never
     * part of identity; read only as the last resort of the loader's messages.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @lombok.EqualsAndHashCode.Exclude
    @lombok.ToString.Exclude
    private @Nullable String loadKey;

    /**
     * The other variants of this rule a run loaded from further packages, when they differ from
     * this one in {@code Scope} only ({@code PLAN-bugfix-corej-rule-per-domain-copies} MD-22: one
     * rule per {@code Core.Id} per run). A run that selects two packages carrying one id — a
     * combined SENDIG 3.1.1 + DART run, whose two packages may give a merged rule a different
     * {@code Scope} per version — runs the id ONCE, its scope the union of the variants: a dataset
     * no variant's scope admits is skipped under this rule's reason, a dataset another variant
     * admits runs that variant ({@code DatasetRuleResolver}). Each variant is a fully loaded rule
     * (its derived fields are its own). Set by the run's rule loading only; empty for every rule of
     * a single package. Never authored, never serialised, never part of identity.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @lombok.EqualsAndHashCode.Exclude
    @lombok.ToString.Exclude
    private List<Rule> scopeVariants = List.of();

    /**
     * The {@code --} names the specialisation of this rule resolved at a NAME slot of its Check
     * (the Check, its level map, its Precondition and its bindings), as {@code --STAT} →
     * {@code LBSTAT}: exactly the names the specialised Check reads on the dataset in hand
     * ({@code PLAN-bugfix-corej-rule-per-domain-copies} MD-12). Read by the report's message token
     * resolver, which substitutes a message's {@code --X} token only when this map holds it. Empty
     * for an unspecialised rule, for a SUPP / SQ dataset (empty variable prefix) and for a
     * relationship dataset the SDTM Model names (RELREC and its kin: their {@code --SEQ} names
     * another dataset's variable). Set by {@code RuleSpecialiser} only; never serialised, never
     * part of identity.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @lombok.EqualsAndHashCode.Exclude
    @lombok.ToString.Exclude
    private Map<String, String> nameSlotReads = Map.of();

    /**
     * The ids the run's rule-id map merged into this rule, each with the removed rule's own
     * {@code Scope} ({@code PLAN-bugfix-corej-rule-per-domain-copies} B2, decision D1 of B1: the
     * map row's {@code scope}). The dataset resolver decides each former's scope on every dataset
     * this rule runs on, with the same matcher as the rule's own, and the report names the datasets
     * per former ({@code Rules_Report former_rule_ids}), so a review rating written under a removed
     * id follows its finding to this rule on exactly those datasets. Set by the run's rule loading
     * only; empty without a map. Never authored, never serialised, never part of identity.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @lombok.EqualsAndHashCode.Exclude
    @lombok.ToString.Exclude
    private List<FormerScope> formerScopes = List.of();

    /**
     * Sets {@code getFormerScopes()}, as an unmodifiable copy.
     *
     * @param aFormers
     *            the merged ids with their scopes, in id order
     */
    public void setFormerScopes(List<FormerScope> aFormers)
    {
        formerScopes = List.copyOf(aFormers);
    }


    /**
     * Sets {@code getScopeVariants()}, as an unmodifiable copy.
     *
     * @param aVariants
     *            the other variants, never this rule itself
     */
    public void setScopeVariants(List<Rule> aVariants)
    {
        scopeVariants = List.copyOf(aVariants);
    }


    /**
     * Sets {@code getNameSlotReads()}, as an unmodifiable copy.
     *
     * @param aReads
     *            the resolved name-slot names, template → concrete
     */
    public void setNameSlotReads(Map<String, String> aReads)
    {
        nameSlotReads = Map.copyOf(aReads);
    }

    /**
     * Fix #37: transient flag set by {@link net.cumba.corej.core.RulePackageLoader} when the rule's
     * Check tree contains malformed operand-substitution syntax (Fix #37 {@code ${VAR[:fmt]}} /
     * {@code ${*}}) or an off-diagonal operator combination.
     *
     * <p>
     * Populated only at runtime by the loader; never serialised. When non-null,
     * {@link net.cumba.corej.core.exec.RuleRunner#execute} returns a single sentinel
     * {@link net.cumba.corej.core.exec.Violation} carrying the message instead of evaluating the
     * rule, so invalid rules surface loudly without blocking the rest of the package.
     * </p>
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Setter(AccessLevel.NONE)
    private @Nullable String loadError;

    /**
     * {@link #loadError}'s entries one by one, in filing order — the same facts, unjoined (pack-2
     * review 8a-A F3: a consumer that split the joined string on {@code "; "} cut every message
     * that itself contains {@code "; "} in two). Runtime state like the joined form: no part of
     * {@code equals} / {@code hashCode} / {@code toString}, never serialised.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @lombok.Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    @lombok.EqualsAndHashCode.Exclude
    @lombok.ToString.Exclude
    private @Nullable List<String> loadErrorEntries;

    /**
     * A non-fatal load finding ({@code PLAN-derive-rule-type-sensitivity} open question 2, resolved
     * 2026-07-30): the frame-compatibility gate reports here instead of failing the load. The rule
     * still executes — Java evaluates cross-frame Checks correctly (its frame is always the data
     * table with metadata accessors); the hazard the gate describes only materialises if the same
     * rule is fed to the Python reference engine. A hard {@link #loadError} would reject
     * externally-supplied ({@code --rules-dir}) rules that run fine here, so the gate warns; the
     * shipped corpus is held to zero warnings by a committed corpus test instead.
     *
     * <p>
     * Populated only at runtime by the loader; never serialised. Also logged at {@code WARNING}.
     * </p>
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Setter(AccessLevel.NONE)
    private @Nullable String loadWarning;

    /** {@link #loadWarning}'s entries one by one, as {@link #loadErrorEntries}. */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @lombok.Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    @lombok.EqualsAndHashCode.Exclude
    @lombok.ToString.Exclude
    private @Nullable List<String> loadWarningEntries;

    /**
     * Loader gate <b>R7</b>'s channel: a {@code Match_Datasets[].Name} this rule joins against but
     * does not declare in {@code Requirements.Datasets}
     * ({@code plans/done/PLAN-scope-requirements-split.md} &#167;4.4, owner ruling Q5). Advisory
     * only — a missing secondary stays a DEBUG no-op at runtime and no promotion lane is scheduled.
     *
     * <p>
     * ⚠⚠ <b>Deliberately not {@link #loadWarning}.</b> R7 is loud by design — 251 authored rules
     * carry {@code Match_Datasets} and none declares {@code Requirements.Datasets} yet — while
     * {@code CrossCorpusDerivationTest} holds the shipped corpus to <em>zero</em>
     * {@code loadWarning}s. Routing R7 there would have forced that assertion to be weakened to
     * accommodate a warning it was built to catch; the plan's own instruction is the opposite ("R7
     * needs its own warning channel rather than a weakened assertion"). So the gap gets a channel
     * of its own: visible, countable, and unable to drown the channel that means "something is
     * wrong with this rule".
     * </p>
     *
     * <p>
     * Populated only at runtime by the loader; never serialised. Logged at {@code DEBUG} — at
     * {@code WARNING} it would emit hundreds of lines on every corpus load.
     * </p>
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private @Nullable String requirementsGapWarning;

    /**
     * The availability-gate terms {@link net.cumba.corej.core.RulePackageLoader} injected into this
     * rule's {@code Precondition} at load, or {@code null} when none were needed
     * (PLAN-classifier-redesign Phase-0 filed hazard): a hand-authored native rule that inlines a
     * library/define/dictionary-dependent operation call <em>without</em> the
     * {@code library_available() and available(<op>)} gate used to silently PASS where the legacy
     * contract demands SKIPPED (the ungated call broadcast {@code null}). Since the null-free value
     * channel the ungated call is not answered at all: a library / define call raises
     * {@code UnusableProviderAnswerException} at evaluation and the rule is SKIPPED with the
     * provider's reason, a dictionary function raises {@code UngatedProviderReachException} and the
     * rule is ERROR (a tripwire for a gate hole; review B LOW-2). The loader still injects the gate
     * shape the retired offline converter {@code OperationInliner} once baked into the corpus, so
     * the SKIP is a declared precondition decided before any row is read. The shipped corpus never
     * needs the injection (held to zero by a committed corpus test).
     *
     * <p>
     * Populated only at runtime by the loader; never serialised. Also logged at {@code INFO}.
     * </p>
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private @Nullable String injectedPreconditionGates;

    /**
     * Why {@link #sensitivity} holds a <em>derived</em> value rather than an authored one
     * ({@code PLAN-derive-rule-type-sensitivity} phase 6), keyed by field name.
     *
     * <p>
     * Populated only at runtime by {@link net.cumba.corej.core.RulePackageLoader} when the source
     * omitted the field; never serialised. Reports and the rule editor read it to label the value
     * "derived" and explain the basis, so an author can see what the engine concluded instead of
     * having to guess why a rule routed the way it did. Absent from the map ⇒ the value was
     * authored explicitly and wins over any derivation.
     * </p>
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private @Nullable Map<String, String> derivationRationale;

    /**
     * The effective Output_Variables — the authored {@code Outcome.Output_Variables} plus every
     * entry {@link net.cumba.corej.core.exec.OutputVariableDeriver} could derive from the Check,
     * the bindings and the rule type (EC-37, {@code PLAN-auto-output-variables}). Populated only at
     * runtime by {@code RulePackageLoader#deriveOutputVariables}; never serialised, so a serialised
     * rule — including the packaged release corpus ({@code rules-*.json}), which stays
     * authored-only by design because the engine derives at load — shows the authored list (which,
     * since the 2026-10-04 sweep, is only what the engine cannot derive); surfaces that show a
     * rule's outputs read {@link OutputVariableListing}. {@code null} until the derivation ran, and
     * permanently for a rule that failed to load — consumers read
     * {@link #effectiveOutputVariablesOrAuthored()}, which derives on first read for the former and
     * falls back to the authored list only for the latter.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @lombok.EqualsAndHashCode.Exclude
    @lombok.ToString.Exclude
    private @Nullable List<String> effectiveOutputVariables;

    /**
     * The names the authored {@code Outcome.Output_Variables} excludes with {@code !X} entries (E-2
     * of {@code PLAN-authoring-grammar-unique-set-and-output-exclusion}), computed once by
     * {@code OutputVariableDeriver#excludedOf} and installed next to
     * {@link #effectiveOutputVariables}. Runtime-only, never serialised; {@code null} when the
     * derivation did not run — read through {@link #excludedOutputVariablesOrAuthored()}.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @lombok.EqualsAndHashCode.Exclude
    @lombok.ToString.Exclude
    private @Nullable Set<String> excludedOutputVariables;

    /**
     * The memo of {@link #operandForms()}: the rule's own keyword-bearing form of each
     * operand-backed accessor call ({@code OutputVariableDeriver#operandFormsOf},
     * {@code PLAN-stopped-rule-engine-fixes} SR6 (a)), which the finding projection evaluates in
     * place of the plain form, beside the compiled Check instances it was derived from.
     * Runtime-only, never serialised, no part of {@code equals} / {@code hashCode} /
     * {@code toString}, and no Lombok accessors; {@code null} until first read. Keyed on the
     * Check's <em>identity</em>, so a specialised copy re-derives (PACK G fold, G8 LOW1).
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @lombok.EqualsAndHashCode.Exclude
    @lombok.ToString.Exclude
    @lombok.Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private volatile @Nullable OperandForms operandForms;

    /** {@link #operandForms}: the forms and the compiled Check instances they were derived from. */
    private record OperandForms(net.cumba.corej.core.expr.ast.@Nullable Expr checkExpr,
            @Nullable Map<Severity, net.cumba.corej.core.expr.ast.Expr> levelExprs,
            Map<String, net.cumba.corej.core.expr.ast.Expr> forms)
    {
    }

    /**
     * The memo of {@link #staticBindingTypes()}: the stage-A static types of this rule's bindings,
     * beside the {@link #compiledBindings} list instance they were derived from. Runtime-only,
     * never serialised, no part of {@code equals} / {@code hashCode} / {@code toString}, and no
     * Lombok accessors. Keyed on the list's <em>identity</em>, so a copy whose bindings were
     * replaced ({@code RuleSpecialiser}'s copy-on-write, which carries every field across
     * reflectively) re-derives instead of reading its source's types.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @lombok.EqualsAndHashCode.Exclude
    @lombok.ToString.Exclude
    @lombok.Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private volatile @Nullable StaticBindingTypes staticBindingTypes;

    /**
     * The memo of {@link #groupKeyCalls()}, beside the compiled instances it was derived from.
     * Runtime-only, never serialised, no part of {@code equals} / {@code hashCode} /
     * {@code toString}, no Lombok accessors; {@code null} until first read.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    @lombok.EqualsAndHashCode.Exclude
    @lombok.ToString.Exclude
    @lombok.Getter(AccessLevel.NONE)
    @Setter(AccessLevel.NONE)
    private volatile @Nullable GroupKeyCalls groupKeyCalls;

    /** {@link #groupKeyCalls}: the calls and the compiled instances they were derived from. */
    private record GroupKeyCalls(net.cumba.corej.core.expr.ast.@Nullable Expr checkExpr,
            @Nullable Map<Severity, net.cumba.corej.core.expr.ast.Expr> levelExprs,
            @Nullable List<CompiledBinding> bindings,
            List<net.cumba.corej.core.expr.ast.Expr.Call> calls)
    {
    }


    /** {@link #staticBindingTypes}: the types and the bindings list they were derived from. */
    private record StaticBindingTypes(@Nullable List<CompiledBinding> source,
            Map<String, net.cumba.corej.core.expr.typed.ExprType> types)
    {
    }

    /**
     * Native-evaluator backing expression, installed by
     * {@link net.cumba.corej.core.RulePackageLoader} from the rule's compiled {@link #check}.
     * Populated only at runtime; never serialised. When non-null,
     * {@link net.cumba.corej.core.exec.RuleRunner} evaluates this {@code Expr} directly via
     * {@code NativeExprEvaluator}; a rule with no compiled expression does not evaluate (D121 — the
     * pre-expression leaf engine is retired, and an uncompilable Check is a load error).
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private net.cumba.corej.core.expr.ast.@Nullable Expr checkExpr;

    /**
     * The native form of <b>every</b> declared check level, keyed by level (Plan C &#167;3.3 step
     * 2) — {@code null} for a single-level rule, whose one compiled form is {@link #checkExpr}.
     *
     * <p>
     * The strictest level's entry is the very same {@code Expr} instance as {@link #checkExpr}, so
     * the single-level execution path is unchanged and a reference comparison against
     * {@code checkExpr} still identifies "the rule's own, unsuppressed expression".
     * </p>
     *
     * <p>
     * Populated only at runtime by {@code RulePackageLoader#installNativeExpr}; never serialised.
     * </p>
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private @Nullable Map<Severity, net.cumba.corej.core.expr.ast.Expr> checkLevelExprs;

    /**
     * The rule's <b>evaluation domain</b> — the join of the cursor demands of {@link #checkExpr}'s
     * leaves ({@code PLAN-leaf-scope-domain-inference.md} §3.2), computed by {@code DomainScan} at
     * {@code installNativeExpr} time alongside {@code checkExpr}. A memoised result of the
     * inference, never an input to it and never serialised: {@code RuleRunner} dispatches on it
     * ({@code {}} broadcast, {@code {VAR}} per variable, {@code {ROW}} per row, {@code {VAR,ROW}}
     * per variable × row) and {@code ValidationReportBuilder} projects the {@code FindingScope}
     * from it. {@code null} exactly when {@link #checkExpr} is {@code null}.
     *
     * <p>
     * &#9873; On a multi-level rule this is the <b>join</b> of the levels' domains (Plan C
     * &#167;3.3 step 2), not the strictest level's own: the finding unit a level claims must be the
     * same shape at every level, or first-claim would be comparing rows against cells. For the
     * single-level corpus the join is the one level's domain, i.e. exactly today's value.
     * </p>
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private net.cumba.corej.core.expr.eval.@Nullable Domain evaluationDomain;

    /**
     * Native form of {@link #precondition} (P6b of
     * {@code plans/done/PLAN-native-engine-full-coverage.md}), raised by the loader when the
     * precondition is a fold-equivalent broadcast verdict (exists/not_exists facts and
     * {@code $}-operation comparisons — the exact class the legacy {@code partialEvaluateDataset}
     * fold can decide). When non-null and native is on, {@code RuleRunner} makes the skip-on-false
     * decision via {@code NativeExprEvaluator.evaluateBroadcast}; {@code null} mirrors the legacy
     * "not fully resolvable ⇒ continue" behaviour. Runtime-only; never serialised.
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private net.cumba.corej.core.expr.ast.@Nullable Expr preconditionExpr;

    /**
     * The stable identity of this rule for cross-dataset grouping, audit sets and report keys: the
     * {@code Core.Id} when present, else the JSON {@code id}.
     *
     * <p>
     * File-loaded rules carry <em>no</em> {@code id} — the rule-package map key <em>is</em> the
     * {@code Core.Id} — while generated ({@link net.cumba.corej.core.exec.DatasetRuleResolver}) and
     * CDISC-Library-sourced rules carry a synthetic {@code id} and may carry no {@code Core}.
     * Neither field alone identifies every rule, so callers that need "which rule is this, across
     * datasets" must use this method and never {@code getId()} directly.
     * </p>
     *
     * @return the rule's stable identity, or {@code null} when it carries neither a {@code Core.Id}
     *         nor an {@code id}
     */
    public @Nullable String effectiveId()
    {
        RuleCore c = getCore();
        String coreId = c != null ? c.getId() : null;
        return coreId != null ? coreId : getId();
    }


    /**
     * Replace the load error with one entry ({@code null} clears it). The loader files through
     * {@link #addLoadError}; this setter is for a caller that states the whole channel.
     *
     * @param aLoadError
     *            the error, or {@code null}
     */
    public void setLoadError(@Nullable String aLoadError)
    {
        loadError = aLoadError;
        loadErrorEntries = aLoadError == null ? null : new ArrayList<>(List.of(aLoadError));
    }


    /**
     * File one more load error: appended to the joined {@code getLoadError()} with {@code "; "} —
     * byte for byte what every loader site used to concatenate — and kept as its own entry in
     * {@link #getLoadErrors()}. A {@code null} (an exception without a message) is spelled as the
     * concatenation always spelled it: nothing on an empty channel, {@code "null"} after an earlier
     * entry.
     *
     * @param aError
     *            the error
     */
    public void addLoadError(@Nullable String aError)
    {
        if (aError == null && loadError == null)
        {
            return;
        }
        String entry = String.valueOf(aError);
        loadError = loadError == null ? entry : loadError + "; " + entry;
        if (loadErrorEntries == null)
        {
            loadErrorEntries = new ArrayList<>();
        }
        loadErrorEntries.add(entry);
    }


    /**
     * The load errors one by one, in filing order; empty for a rule that loaded cleanly.
     *
     * @return an unmodifiable list
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public List<String> getLoadErrors()
    {
        return loadErrorEntries == null ? List.of() : List.copyOf(loadErrorEntries);
    }


    /**
     * File one more load warning. (Unlike {@link #addLoadError} there is no {@code null} spelling:
     * both callers pass a built message, CJ-2 C118; the replacing {@code setLoadWarning} had no
     * production caller and is gone, C117.)
     *
     * @param aWarning
     *            the warning
     */
    public void addLoadWarning(String aWarning)
    {
        String entry = aWarning;
        loadWarning = loadWarning == null ? entry : loadWarning + "; " + entry;
        if (loadWarningEntries == null)
        {
            loadWarningEntries = new ArrayList<>();
        }
        loadWarningEntries.add(entry);
    }


    /**
     * The load warnings one by one, in filing order.
     *
     * @return an unmodifiable list
     */
    @com.fasterxml.jackson.annotation.JsonIgnore
    public List<String> getLoadWarnings()
    {
        return loadWarningEntries == null ? List.of() : List.copyOf(loadWarningEntries);
    }
}
