package net.cumba.corej.core.exec;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import net.cumba.corej.core.expr.MetadataOperandMapping;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.MetadataExprScan;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.OutputVariableToken;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.Scope;
import org.jspecify.annotations.Nullable;

/**
 * Derives the effective {@code Outcome.Output_Variables} of a rule from its Check, its Operations
 * and its rule type — the load-time half of PLAN-auto-output-variables (EC-37).
 *
 * <p>
 * Two invariants (plan §1): the authored <em>include</em> entries are kept verbatim and in order —
 * the derivation only <em>appends</em> entries the author omitted (D1) — and no source file is ever
 * rewritten; the result lands on {@link Rule}'s runtime-only {@code effectiveOutputVariables}
 * field, installed by {@code RulePackageLoader#deriveOutputVariables}
 * ({@link net.cumba.corej.core.RulePackageLoader}). The one subtraction D1 admits is the author's
 * own: an {@code !X} entry ({@link OutputVariableToken}, E-2 of
 * {@code PLAN-authoring-grammar-unique-set-and-output-exclusion}) removes {@code X} from the
 * effective list <em>after</em> the derivation and both hoists — so an excluded variable is absent
 * on every projection path — and never creates an entry. The exclusion set is exposed by
 * {@link #excludedOf} and stored on {@code Rule#excludedOutputVariables} for the runtime fallbacks
 * that infer columns outside this class.
 * </p>
 *
 * <p>
 * Derivation is dataset-independent: {@code --} prefixes, {@code ${*}} wildcards and the
 * {@code additional_columns_*} numeric-suffix expansion are resolved by the existing runtime steps
 * in {@link RuleRunner}, not here. For the same reason the legacy-tree fallback (a rule the loader
 * could not raise to a native {@code checkExpr}) skips {@code additional_columns_*} leaves entirely
 * — their expansion needs table metadata, so they stay with the runtime fallback at the
 * {@link RuleRunner} call sites.
 * </p>
 */
public final class OutputVariableDeriver
{

    private OutputVariableDeriver()
    {
    }

    // (§4.1's BULK_RESULT_OPERATIONS — the operations whose result is a bulk list, whose $id is
    // never derived, only honoured when authored (D1, signed off 2026-07-29) — is gone with its
    // last member, distinct, in runbook W7: a LIST-valued compiled binding is bulk through
    // bulkOperationIds' list-typed arm (R15), which now covers every ported list callable.)

    /**
     * Wave 4b ({@code PLAN-scalar-metadata-functions} §2.2): the three dataset-level scalar
     * functions that were members of {@code BULK_RESULT_OPERATIONS} (retired in runbook W7) as
     * operations — a metadata value, the per-variable map, the series verdict — keep their bulk
     * classification as registry functions: a compiled binding whose root is one of them is never
     * derived, only honoured when authored, exactly as before the port. {@code define_version}
     * ({@code PLAN-engine-gap-define-version-accessor}) joined them as the same kind of value.
     */
    private static final Set<String> BULK_RESULT_FUNCTIONS = Set.of(
            ScalarMetadataFunctions.EXTRACT_METADATA,
            ScalarMetadataFunctions.CROSS_DATASET_VARIABLE_METADATA,
            ScalarMetadataFunctions.COLUMN_SERIES_METADATA,
            // PLAN-engine-gap-define-version-accessor (EG-3): the bound define's version, a
            // run-level metadata value like extract_metadata's — a rule binds it to read it
            // without the rule-wide available() gate (a missing version is an answer, EGV-D3),
            // and the study constant is no finding column unless authored
            ScalarMetadataFunctions.DEFINE_VERSION);

    /**
     * D2c — functions whose trailing positional operands / {@code keys=[…]} list are COLUMN
     * references (grouping keys). Everywhere else a trailing positional list holds values, written
     * quoted (a bare word there is a load error since unit BW, owner 2026-10-21: "A bare word
     * should never be treated as text"): {@code contains_all(TSPARMCD, ["ADDON", …])} lists
     * required TS parameter <em>codes</em>, which {@code ExprCompiler#compileNotContainsAll} reads
     * as required values. The {@code within=[…]} / {@code by=[…]} kwargs are always column-valued
     * and are walked normally regardless of this set. Locked against the compiler's reading by
     * {@code OutputVariableDeriverTest}.
     */
    private static final Set<String> COLUMN_KEYS_FUNCTIONS = Set.of("is_unique_set",
            "is_unique_relationship", "is_inconsistent_across_dataset",
            "is_consistent_across_dataset", "has_multiple_values_for");

    /**
     * D5 — identity columns the engine attaches to every record-level finding out-of-band (R-9.6b,
     * {@code RuleRunner#readRowIdentity}). An explicit set, never a regex — SRCSEQ, IDVARVAL and
     * other {@code …SEQ}-suffixed non-identity variables must not match. The out-of-band
     * {@code --SEQ} is the run's {@code --SEQ} ({@code RecordKeyResolver.sequenceColumn}:
     * {@code QSSEQ} on a split {@code QSCG}, {@code MHSEQ} on {@code APMH}), so removing it here
     * never drops the sequence from both channels ({@code PLAN-bugfix-split-member-row-identity}
     * SRI-D1).
     */
    private static final Set<String> LOCATION_VARIABLES = Set.of("USUBJID", "ASEQ", "--SEQ");

    /**
     * Binding calls whose quoted first argument names a primary column — the target D4b derives
     * (runbook W2a: {@code var_exists("X")} where {@code variable_exists(X)} stood).
     */
    private static final Set<String> NAME_LITERAL_TARGET_CALLS = Set.of("var_exists");

    /**
     * The only quoted literal {@link #NAME_LITERAL_TARGET_CALLS} derive: a plain column name,
     * optionally {@code --}-prefixed (resolved per domain at run time, as a {@code --} column
     * reference is). A dotted or template literal derives nothing (combined review W2 L4).
     */
    private static final Pattern PLAIN_COLUMN_NAME = Pattern
            .compile("(?:--)?[A-Za-z_][A-Za-z0-9_]*");

    /**
     * The dataset-reading aggregates whose non-target arguments are parameters, never reported
     * columns: {@code domain=} names a dataset, {@code filter=} / {@code group=} read columns of
     * that dataset (or the partition keys of the primary). An inline Check call of one of them
     * derives exactly what the binding form ({@link #contributeTarget}) derives — its target alone,
     * and nothing at all when {@code domain=} is present (combined review W5/W6 M3: the inline walk
     * used to derive the {@code filter=} / {@code group=} columns and the bare {@code domain=DS}
     * reference as output variables; round 2 M1 added {@code read_value}, whose {@code domain=} is
     * required, so an inline call derives nothing).
     */
    private static final Set<String> TARGET_ONLY_CALLS = Set.of(GroupedAggregate.MAX,
            GroupedAggregate.MAX_DATE, GroupedAggregate.MIN_DATE, RecordCount.NAME, Distinct.NAME,
            Sequence.NAME, ReadValue.NAME);

    /**
     * {@code true} for a D5 location variable — the names an {@code !X} may not exclude (E-3.4).
     */
    public static boolean isLocationVariable(String name)
    {
        return LOCATION_VARIABLES.contains(name);
    }


    /**
     * {@code true} when {@code name} is a D5 location variable <em>for {@code rule}</em>: either a
     * member of the set verbatim, or the per-domain resolution of a wildcard member ({@code --SEQ})
     * against a domain the rule pins.
     *
     * <p>
     * ⚠ E-3.4 rejects {@code !--SEQ}, but the per-domain expansion
     * ({@code DatasetRuleResolver#specialiseStaticRules}) re-validates the <em>substituted</em>
     * rule, where the same authored token now reads {@code !LBSEQ} — not a member of the set, so
     * the verbatim test alone lets it through on the way out ({@code Fix #356}; latent, 0
     * carriers). Resolving the wildcard members here against {@link #pinnedDomains} — the identical
     * population D5's own {@code <D>SEQ} removal walks in {@link #derivedSet} — makes the token a
     * load error on both sides of the expansion, with the same message. Both the full domain code
     * and the two-character prefix the expansion actually substitutes are matched, so a longer
     * pinned domain cannot slip past.
     * </p>
     */
    public static boolean isLocationVariable(@Nullable Rule rule, String name)
    {
        if (isLocationVariable(name))
        {
            return true;
        }
        if (rule == null)
        {
            return false;
        }
        for (String domain : pinnedDomains(rule))
        {
            String code = domain.toUpperCase(Locale.ROOT);
            for (String member : LOCATION_VARIABLES)
            {
                if (!member.startsWith("--"))
                {
                    continue;
                }
                String suffix = member.substring(2);
                if (name.equals(code + suffix)
                        || (code.length() >= 2 && name.equals(code.substring(0, 2) + suffix)))
                {
                    return true;
                }
            }
        }
        return false;
    }


    /**
     * The effective Output_Variables for {@code rule}: the authored include entries verbatim and in
     * order, followed by every entry derivable from the rule's Check, Operations and rule type that
     * the author omitted (D1/D10), minus every name the author excluded with {@code !X}
     * ({@link OutputVariableToken}). {@code variable_name} is hoisted to index 0 and a derived
     * {@code variable_value} to index 1 on the per-variable path (D7/R-9.7) — the two reorders the
     * derivation performs; the exclusion is subtracted <em>last</em>, after both hoists, so
     * {@code !variable_name} removes the hoisted lead where {@code variable_name} is derived. The
     * result is deduplicated (R-9.10) and immutable.
     */
    public static List<String> derive(@Nullable Rule rule)
    {
        LinkedHashSet<String> effective = new LinkedHashSet<>(authoredOf(rule));
        effective.addAll(derivedSet(rule));
        List<String> out = new ArrayList<>(effective);
        boolean vlm = readsVlm(rule);
        if (vlm || perVariablePath(rule))
        {
            // D7 / R-9.7: variable_name leads; a derived variable_value follows it directly.
            boolean valueDerived = out.contains("variable_value")
                    && !authoredOf(rule).contains("variable_value");
            out.remove("variable_name");
            out.add(0, "variable_name");
            if (valueDerived)
            {
                out.remove("variable_value");
                out.add(1, "variable_value");
            }
        }
        // E-2: the author's exclusions come off LAST — after the union and after both hoists —
        // so nothing downstream can re-introduce an excluded name from this list.
        out.removeAll(excludedOf(rule));
        return List.copyOf(out);
    }


    /**
     * The names {@code rule}'s author excluded with {@code !X} entries (E-2), in authored order;
     * empty when there are none. Computed from the authored list alone — it is the same set whether
     * or not the derivation runs, which is what lets the runtime fallbacks
     * ({@code Rule#effectiveOutputVariablesOrAuthored}, {@code RuleRunner}'s Fix #15 inference)
     * honour it without a derived list.
     */
    public static Set<String> excludedOf(@Nullable Rule rule)
    {
        Outcome outcome = rule == null ? null : rule.getOutcome();
        return OutputVariableToken
                .exclusions(outcome == null ? null : outcome.getOutputVariables());
    }


    /**
     * The authored <em>include</em> entries, verbatim and in order — every {@code !X} exclusion
     * token stripped ({@link OutputVariableToken#includes}): an author writing {@code !X} is not
     * asking for {@code X}, so an exclusion never creates an entry.
     */
    private static List<String> authoredOf(@Nullable Rule rule)
    {
        Outcome outcome = rule == null ? null : rule.getOutcome();
        return OutputVariableToken.includes(outcome == null ? null : outcome.getOutputVariables());
    }


    /**
     * DERIVED after every derivation-side exclusion (D2–D8), in walk order — before the D1 merge
     * and before the author's {@code !X} subtraction. Public because it is the set E-3.1 judges an
     * exclusion against: {@code !X} is valid iff {@code X} is in here
     * ({@code RulePackageLoader#validateOutputVariableExclusions}). Contains {@code variable_name}
     * (and a value-read {@code variable_value}) on the per-variable / VLM path, so those are
     * excludable exactly where they are derived.
     */
    public static Set<String> derivedSet(@Nullable Rule rule)
    {
        Walk walk = new Walk();
        if (rule == null)
        {
            return Collections.unmodifiableSet(walk.derived);
        }
        // ⚑ Plan C §3.3: Outcome.Output_Variables is SHARED across a rule's check levels, so the
        // derivation is the join over every level — a name a weaker level reports must be in the
        // projection whichever level ends up claiming the row. One entry (and it IS getCheckExpr()
        // / getCheck()) for every rule that authors a plain Check:.
        // Phase 7d (D121): a rule with no compiled expression contributes nothing from its
        // Check — the retired leaf fallback walked the v1 operator-leaf tree, a shape that no
        // longer exists (an uncompilable Check is a load error, and a Check-less rule has nothing
        // to walk either way).
        List<Expr> exprs = checkExprsOf(rule);
        for (Expr expr : exprs)
        {
            walk.walk(expr, false, false);
        }
        contributeOperations(rule, walk);

        // D3 — a name seen ONLY under negated existence contributes nothing; a name that also
        // occurs positively is kept, and the suppression extends to operation-input entries.
        walk.suppressed.removeAll(walk.checkPositive);
        walk.derived.removeAll(walk.suppressed);

        // §4.1 — global post-filter on $-ids, wherever they entered the derived set.
        walk.derived.removeAll(bulkOperationIds(rule));

        // D5 — location variables; <D>SEQ for every concretely pinned scope domain.
        walk.derived.removeAll(LOCATION_VARIABLES);
        for (String domain : pinnedDomains(rule))
        {
            walk.derived.remove(domain.toUpperCase(Locale.ROOT) + "SEQ");
        }

        // PLAN-bugfix-engine-define OV (T13): a driver template (ADSL.PH${APHASEN:%d}SDT) is
        // resolved per row and can never name a report column — it was derived from a Check read
        // (Walk.contribute) and from a compiled binding's target (contributeTarget) and dropped
        // at run time, silently. Filtered once here, for both routes; an authored one is refused
        // at load (RulePackageLoader.validateOutputVariableDriverTemplates).
        walk.derived.removeIf(OutputVariableDeriver::isDriverTemplate);

        // D6 — variable-scope virtuals only where a per-variable path can resolve them
        // (dataset-scope virtuals derive unconditionally; Phase 3 resolves them).
        if (!perVariablePath(rule))
        {
            walk.derived.removeIf(OutputVariableDeriver::isVariableScopeName);
        }
        walk.derived.remove("dataset_metadata");

        // D7 — the per-variable / VLM guarantees (D10 ordering is applied in derive()).
        boolean vlm = readsVlm(rule);
        if (vlm || perVariablePath(rule))
        {
            walk.derived.add("variable_name");
            if (vlm || exprs.stream().anyMatch(MetadataExprScan::usesCurrentVariableValue))
            {
                walk.derived.add("variable_value");
            }
        }
        return Collections.unmodifiableSet(walk.derived);
    }


    /**
     * The compiled bindings of {@code rule} that the derivation does <b>not</b> derive, in
     * declaration order: a bulk-result binding ({@link #bulkOperationIds} — an
     * {@code extract_metadata} / {@code cross_dataset_variable_metadata} /
     * {@code column_series_metadata} root or a list-valued one, honoured only when authored) and a
     * binding the Check reads only under negated existence (D3). Every other binding is in
     * {@link #derivedSet} (D4a contributes every binding id).
     *
     * <p>
     * ⭐ {@code PLAN-output-variable-null-key-provenance} confirmation look MED-1, decision (b):
     * {@code RuleRunner}'s {@code Fix #15} inference — the projection of a rule whose effective
     * list is empty — subtracts exactly this set, so the two projections agree on which bindings a
     * finding may report, and the load gate
     * ({@code RulePackageLoader#validateReportedBindingTypes}, which judges the effective list)
     * covers every binding any path projects. The inference used to add every {@code $}-reference
     * in a leaf's subject slot, so {@code $c: extract_metadata("Compression")} read only in the
     * Check reached the run-time throw of {@code BindingValue#reportedDefault} on a reader that
     * does not publish the key, past the gate. This is the deriver's own decision read back, not a
     * copy of its predicate.
     * </p>
     *
     * @param rule
     *            the rule
     * @return the underived binding ids; empty when every binding is derived or there is none
     */
    static Set<String> underivedBindingIds(Rule rule)
    {
        List<net.cumba.corej.core.model.CompiledBinding> order = rule.bindingOrder();
        if (order.isEmpty())
        {
            return Set.of();
        }
        Set<String> derived = derivedSet(rule);
        Set<String> underived = new LinkedHashSet<>();
        for (net.cumba.corej.core.model.CompiledBinding binding : order)
        {
            if (!derived.contains(binding.name()))
            {
                underived.add(binding.name());
            }
        }
        return Collections.unmodifiableSet(underived);
    }


    /**
     * Whether the Check reads the Define-XML value-level metadata — a {@code vlm_*} accessor or a
     * bare {@code define_vlm_*} operand — the CERTAIN content signal that used to be the
     * {@code Value Check against Define XML VLM} type (leaf-scope phase 7: the VLM output-variable
     * ordering is re-keyed on the operand, never on a type).
     */
    private static boolean readsVlm(@Nullable Rule rule)
    {
        return rule != null
                && checkExprsOf(rule).stream().anyMatch(OutputVariableDeriver::readsVlm);
    }


    /**
     * The rule's own form of each operand-backed accessor call that carries a keyword argument
     * ({@code PLAN-stopped-rule-engine-fixes} SR6 (a)): {@code max_value_length(variable_name,
     * unit="bytes")} maps to {@code variable_max_size} like the plain call, but its projection must
     * count what the Check counted — the plain form ({@link MetadataOperandMapping#forwardOperand})
     * counts characters, so FDA-SD1082 fired on a 5-byte {@code µmol} in a width-4 column and
     * reported {@code 4}. The finding projection ({@code RuleRunner#operandVector}) evaluates the
     * recorded call instead of the plain form; an operand without a keyword-bearing call keeps the
     * plain form. Two different keyword forms of one operand in one Check: the first in walk order
     * wins (no corpus rule has two). Same walk as {@link #derive}, Check levels joined.
     */
    public static Map<String, Expr> operandFormsOf(@Nullable Rule rule)
    {
        Map<String, Expr> forms = new java.util.LinkedHashMap<>();
        for (Expr expr : checkExprsOf(rule))
        {
            collectOperandForms(expr, forms);
        }
        return Map.copyOf(forms);
    }


    private static void collectOperandForms(Expr e, Map<String, Expr> forms)
    {
        switch (e)
        {
        case Expr.And a -> a.parts().forEach(p -> collectOperandForms(p, forms));
        case Expr.Or o -> o.parts().forEach(p -> collectOperandForms(p, forms));
        case Expr.Not n -> collectOperandForms(n.inner(), forms);
        case Expr.Binary b ->
        {
            collectOperandForms(b.left(), forms);
            collectOperandForms(b.right(), forms);
        }
        case Expr.Lit l ->
        {
            if (l.kind() == Expr.LitKind.LIST && l.value() instanceof List<?> items)
            {
                for (Object item : items)
                {
                    if (item instanceof Expr inner)
                    {
                        collectOperandForms(inner, forms);
                    }
                }
            }
        }
        case Expr.Ref _ ->
        {
            // a reference carries no call
        }
        case Expr.Call c ->
        {
            String operand = MetadataOperandMapping.reverseAnyAccessor(c);
            if (operand != null && !c.kwargs().isEmpty())
            {
                forms.putIfAbsent(operand, c);
            }
            c.args().forEach(arg -> collectOperandForms(arg, forms));
            c.kwargs().values().forEach(arg -> collectOperandForms(arg, forms));
        }
        }
    }


    /**
     * Every declared check level's compiled expression, strictest first (Plan C &#167;3.3) — a
     * one-element list holding exactly {@code rule.getCheckExpr()} for every single-level rule, and
     * empty when nothing compiled.
     */
    private static List<Expr> checkExprsOf(@Nullable Rule rule)
    {
        if (rule == null)
        {
            return List.of();
        }
        Map<net.cumba.datatable.report.Severity, Expr> levels = rule.getCheckLevelExprs();
        if (levels != null && !levels.isEmpty())
        {
            return List.copyOf(levels.values());
        }
        Expr expr = rule.getCheckExpr();
        return expr == null ? List.of() : List.of(expr);
    }


    private static boolean readsVlm(Expr e)
    {
        return switch (e)
        {
        case Expr.Call c -> c.name().startsWith("vlm_")
                || c.args().stream().anyMatch(OutputVariableDeriver::readsVlm)
                || c.kwargs().values().stream().anyMatch(OutputVariableDeriver::readsVlm);
        case Expr.And a -> a.parts().stream().anyMatch(OutputVariableDeriver::readsVlm);
        case Expr.Or o -> o.parts().stream().anyMatch(OutputVariableDeriver::readsVlm);
        case Expr.Not n -> readsVlm(n.inner());
        case Expr.Binary b -> readsVlm(b.left()) || readsVlm(b.right());
        case Expr.Ref r -> r.name().startsWith("define_vlm_");
        case Expr.Lit _ -> false;
        };
    }


    /** D6/D7 — the finding will be built by a per-variable projection path (plan §2.2). */
    private static boolean perVariablePath(@Nullable Rule rule)
    {
        // ⚑ Plan C §3.3: the per-variable projection is a property of the RULE — every level
        // shares one evaluation domain (the join) — so any level demanding the VAR cursor puts the
        // whole rule on the per-variable path.
        return checkExprsOf(rule).stream()
                .anyMatch(expr -> MetadataExprScan.containsMetadataFunction(expr)
                        || MetadataExprScan.containsVarname(expr)
                        || MetadataExprScan.containsVariableNameAnchor(expr)
                        || MetadataExprScan.usesCurrentVariableValue(expr));
    }


    private static boolean isVariableScopeName(String name)
    {
        return name.startsWith("variable_") || name.startsWith("library_variable_")
                || name.startsWith("define_variable_") || name.startsWith("define_vlm_");
    }


    private static Set<String> bulkOperationIds(Rule rule)
    {
        Set<String> ids = new HashSet<>();
        // PLAN-binding-expressions R15: a LIST-valued compiled binding is bulk too — option 2 of
        // §3.1 carries a list inside a Vector, so "list-valued" is the result type of its root
        // call (ElementTable, the table the stage-A checker types the binding with), or a list
        // literal root.
        List<net.cumba.corej.core.model.CompiledBinding> compiled = rule.getCompiledBindings();
        if (compiled != null)
        {
            for (net.cumba.corej.core.model.CompiledBinding binding : compiled)
            {
                if (isListValued(binding.expression())
                        || (binding.expression() instanceof Expr.Call call
                                && BULK_RESULT_FUNCTIONS.contains(call.name()))
                        || isBooleanList(rule, binding))
                {
                    ids.add(binding.name());
                }
            }
        }
        return ids;
    }


    /**
     * PLAN-elementwise-boolean-predicates Q3 (runbook W1a EB5): a binding whose static type is
     * {@code list<boolean>} — an element-wise predicate over a list, {@code $ok:
     * is_valid_date(values([X, Y]))}, read by {@code any($ok)} — is bulk too: one answer per
     * element is no reported value (the loader refuses it when AUTHORED in Output_Variables). The
     * root's {@code ElementTable} row is the scalar predicate's, so the stage-A type (memoised per
     * rule, {@code Rule.staticBindingTypes}) is what tells the lifted form apart.
     */
    private static boolean isBooleanList(Rule rule,
            net.cumba.corej.core.model.CompiledBinding binding)
    {
        return rule.staticBindingTypes()
                .get(binding.name()) instanceof net.cumba.corej.core.expr.typed.ExprType.ListOf list
                && list.element()
                        .dereference() == net.cumba.corej.core.expr.typed.ExprType.Primitive.BOOLEAN;
    }


    private static boolean isListValued(Expr expression)
    {
        if (expression instanceof Expr.Lit lit)
        {
            return lit.kind() == Expr.LitKind.LIST;
        }
        // The one list-valued exception is minus (wave 4, D-W4-13): its result IS the finding —
        // the missing members — so it derives normally, exactly as the MINUS operation did.
        return expression instanceof Expr.Call call && !Minus.NAME.equals(call.name())
                && net.cumba.corej.core.expr.typed.ElementTable.resultType(
                        call.name()) instanceof net.cumba.corej.core.expr.typed.ExprType.ListOf;
    }


    private static List<String> pinnedDomains(Rule rule)
    {
        Scope scope = rule.getScope();
        if (scope == null || scope.getDomains() == null || scope.getDomains().getInclude() == null)
        {
            return List.of();
        }
        List<String> pinned = new ArrayList<>();
        for (String domain : scope.getDomains().getInclude())
        {
            if (domain != null && !domain.isBlank() && !"ALL".equalsIgnoreCase(domain))
            {
                pinned.add(domain);
            }
        }
        return pinned;
    }

    // ------------------------------------------------------------------ D4 operations


    private static void contributeOperations(Rule rule, Walk walk)
    {
        // PLAN-binding-expressions R16: a COMPILED binding contributes its id (D4a) and the
        // primary columns it reads as its TARGET (D4b) — see contributeTarget.
        List<net.cumba.corej.core.model.CompiledBinding> compiled = rule.getCompiledBindings();
        if (compiled != null)
        {
            for (net.cumba.corej.core.model.CompiledBinding binding : compiled)
            {
                walk.derived.add(binding.name());
                contributeTarget(walk, binding.expression());
            }
        }
    }


    /**
     * D4b for a compiled binding ({@code PLAN-binding-expressions} R16, a phase-0 decision): the
     * undotted column references its expression reads as a <b>target</b> — every column outside a
     * call, and at a call only its first positional argument (the one target a ported callable
     * declares, runbook R6), which is exactly the input an operation's D4b always derived as
     * {@code name}. A call's other arguments are parameters and are not derived — the operation's
     * D4b never derived {@code get_codelist_attributes}' {@code version} column, so deriving
     * {@code TSVCDVER} now would add an {@code Output_Variables} key to {@code CDISC-CG0288}'s
     * findings that wave 0 must not move. A call carrying a {@code domain=} keyword reads another
     * dataset, so its target is not a column of the evaluation dataset; a dotted reference is
     * foreign by construction; a {@code $}-reference is another binding, covered by its own D4a.
     */
    private static void contributeTarget(Walk walk, Expr expr)
    {
        switch (expr)
        {
        case Expr.Ref ref ->
        {
            if (ref.kind() == OperandKind.COLUMN || ref.kind() == OperandKind.WILDCARD_COLUMN)
            {
                addName(walk, ref.name());
            }
        }
        case Expr.Call call ->
        {
            Expr target = targetArgument(call);
            if (target != null && !call.kwargs().containsKey("domain"))
            {
                if (target instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING
                        && NAME_LITERAL_TARGET_CALLS.contains(call.name()))
                {
                    // Runbook W2a: var_exists("X") stands where a variable_exists(X) operation
                    // stood, and that operation's target X was derived (D4b). The quoted name IS
                    // the target — the string names the primary column whose existence the
                    // binding reports — so the re-spelling keeps the reported column. Only a
                    // PLAIN column name, though (combined review W2 L4): a dotted "DM.ARMCD"
                    // names a foreign column and a "${…}" template is not a name at all, and
                    // neither is a column of the evaluation dataset to report.
                    String name = (String) lit.value();
                    if (name != null && PLAIN_COLUMN_NAME.matcher(name).matches())
                    {
                        addName(walk, name);
                    }
                }
                else
                {
                    contributeTarget(walk, target);
                }
            }
        }
        case Expr.Binary binary ->
        {
            contributeTarget(walk, binary.left());
            contributeTarget(walk, binary.right());
        }
        case Expr.And and -> and.parts().forEach(part -> contributeTarget(walk, part));
        case Expr.Or or -> or.parts().forEach(part -> contributeTarget(walk, part));
        case Expr.Not not -> contributeTarget(walk, not.inner());
        case Expr.Lit lit ->
        {
            if (lit.kind() == Expr.LitKind.LIST)
            {
                @SuppressWarnings("unchecked")
                List<Expr> items = (List<Expr>) lit.value();
                items.forEach(item -> contributeTarget(walk, item));
            }
        }
        }
    }


    /**
     * A call's TARGET argument (runbook R6) in either spelling (review round 1, L3): the first
     * positional argument, else the keyword naming the target parameter — the registered function's
     * first parameter, or an inline operation's {@code name} — so {@code f(TSVCDREF, …)} and
     * {@code f(name=TSVCDREF, …)} derive the same columns.
     */
    private static @Nullable Expr targetArgument(Expr.Call call)
    {
        if (!call.args().isEmpty())
        {
            return call.args().get(0);
        }
        net.cumba.corej.core.expr.eval.FunctionDescriptor descriptor = net.cumba.corej.core.expr.eval.FunctionRegistry
                .descriptor(call.name());
        String targetParameter = descriptor == null ? "name"
                : descriptor.parameters().isEmpty() ? null : descriptor.parameters().get(0).name();
        return targetParameter == null ? null : call.kwargs().get(targetParameter);
    }


    private static void addName(Walk walk, @Nullable String name)
    {
        if (name != null && !name.isBlank())
        {
            walk.derived.add(name);
        }
    }


    /**
     * Whether an operand text is a <b>driver template</b> — a {@code ${VAR[:fmt]}} scalar
     * substitution ({@code ADSL.PH${APHASEN:%d}SDT}) or a {@code ${*}} wildcard that also carries a
     * driver — whose concrete column is resolved per row ({@code OperandSubstitutor}). Such a name
     * can never name a report column: an authored {@code Output_Variables} entry of that shape is a
     * load error ({@code RulePackageLoader}, {@code PLAN-bugfix-engine-define} BD1 (a)) and the
     * derivation never derives one (T13). A driver-free {@code ${*}} wildcard is not one: the
     * runner expands it to the matching columns. An unparseable text is not one either — the
     * operand's own parse reports that.
     *
     * @param name
     *            an operand text, may be {@code null}
     * @return whether it carries a {@code ${VAR}} driver
     */
    public static boolean isDriverTemplate(@Nullable String name)
    {
        if (!OperandSubstitutor.hasPlaceholder(name))
        {
            return false;
        }
        try
        {
            return OperandSubstitutor.parse(name).hasDrivers();
        }
        catch (OperandSubstitutor.OperandParseException e)
        {
            return false;
        }
    }

    // ------------------------------------------------------------------ D2 native walk

    private static final class Walk
    {

        /** Everything contributed so far, in first-encounter order. */
        final LinkedHashSet<String> derived = new LinkedHashSet<>();

        /** Names seen positively in the Check — immune to D3 suppression. */
        final Set<String> checkPositive = new HashSet<>();

        /** Names seen under a negated-existence position (D3). */
        final Set<String> suppressed = new LinkedHashSet<>();

        /**
         * @param negatedExistence
         *            inside {@code not var_exists(…)} — D3.
         * @param inValueList
         *            inside a list position whose members are VALUES, not columns — D2c; bare refs
         *            contribute nothing there, {@code $}-refs still do.
         */
        void walk(Expr e, boolean negatedExistence, boolean inValueList)
        {
            switch (e)
            {
            case Expr.And a ->
            {
                for (Expr part : a.parts())
                {
                    walk(part, negatedExistence, false);
                }
            }
            case Expr.Or o ->
            {
                for (Expr part : o.parts())
                {
                    walk(part, negatedExistence, false);
                }
            }
            case Expr.Not n -> walk(n.inner(), negatedExistence || isExistenceCall(n.inner()),
                    false);
            case Expr.Binary b ->
            {
                walk(b.left(), negatedExistence, false);
                // D2c — the RHS of an in / not in comparison is a value list
                boolean rhsValues = b.op() == Expr.BinOp.IN || b.op() == Expr.BinOp.NOT_IN;
                walk(b.right(), negatedExistence, rhsValues);
            }
            case Expr.Lit l ->
            {
                // D2 — a list literal can hold refs; other literals are not variable
                // references (R-9.8).
                if (l.kind() == Expr.LitKind.LIST && l.value() instanceof List<?> items)
                {
                    for (Object item : items)
                    {
                        if (item instanceof Expr inner)
                        {
                            walk(inner, negatedExistence, inValueList);
                        }
                    }
                }
            }
            case Expr.Ref r ->
            {
                // D2c — a bare token in a value list is a literal, not a column; a $-ref
                // still names a materialised operation result. The join-match flag names a join
                // verdict, never a reportable variable (spec §3.3) — same disposition as
                // ds_exists' operand (D8); rules consuming it author Output_Variables explicitly.
                if (r.kind() != OperandKind.MATCHED_FLAG
                        && (!inValueList || r.kind() == OperandKind.OPERATION_REF))
                {
                    contribute(r.name(), negatedExistence);
                }
            }
            case Expr.Call c -> walkCall(c, negatedExistence);
            }
        }


        private void walkCall(Expr.Call c, boolean negatedExistence)
        {
            if ("ds_exists".equals(c.name()))
            {
                return; // D8 — the operand names a dataset, never a reportable variable
            }
            boolean neg = negatedExistence;
            String operand = MetadataOperandMapping.reverseAnyAccessor(c);
            if (operand != null)
            {
                contribute(operand, neg);
            }
            if (TARGET_ONLY_CALLS.contains(c.name()))
            {
                // As contributeTarget: the target argument only, and nothing when domain=
                // points the call at another dataset (its target is not a primary column).
                Expr target = targetArgument(c);
                if (target != null && !c.kwargs().containsKey(GroupedAggregate.DOMAIN_PARAMETER))
                {
                    walk(target, neg, false);
                }
                return;
            }
            boolean columnKeys = COLUMN_KEYS_FUNCTIONS.contains(c.name());
            List<Expr> args = c.args();
            for (int i = 0; i < args.size(); i++)
            {
                // arg 0 is always the subject reference; later positionals follow the D2c role
                walk(args.get(i), neg, i > 0 && !columnKeys);
            }
            boolean referencedCount = ReferencedRecordCount.NAME.equals(c.name());
            for (Map.Entry<String, Expr> kwarg : c.kwargs().entrySet())
            {
                if (referencedCount
                        && ReferencedRecordCount.FILTER_PARAMETER.equals(kwarg.getKey()))
                {
                    // G-303 (review fold F4): the filter= of referenced_record_count reads
                    // columns of the REFERENCED dataset, never of the primary — skipped, as the
                    // foreign aggregates' filter= is above
                    continue;
                }
                walk(kwarg.getValue(), neg, "keys".equals(kwarg.getKey()) && !columnKeys);
            }
        }


        void contribute(@Nullable String name, boolean negatedExistence)
        {
            if (name == null || name.isBlank())
            {
                return;
            }
            if (negatedExistence)
            {
                suppressed.add(name);
            }
            else
            {
                checkPositive.add(name);
                derived.add(name);
            }
        }


        private static boolean isExistenceCall(Expr e)
        {
            return e instanceof Expr.Call c
                    && ("var_exists".equals(c.name()) || "ds_exists".equals(c.name()));
        }
    }

}
