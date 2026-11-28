package net.cumba.corej.core.expr.eval;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import net.cumba.corej.core.expr.ast.Expr;
import org.jspecify.annotations.Nullable;

/**
 * Static analysis of a compiled-rule {@link Expr} for the metadata accessor functions
 * ({@code var_*} / {@code ds_*}). Used to decide whether a rule must be evaluated natively (which
 * metadata-provider levels it requires, so a rule that reads an absent DEFINE / LIBRARY provider
 * can be reported SKIPPED rather than silently producing no findings).
 */
public final class MetadataExprScan
{

    private MetadataExprScan()
    {
    }

    /** The two current-variable native functions: {@code varname()} (NAME) and {@code value()}. */
    private static final String VARNAME_FN = "varname";

    private static final String VALUE_FN = "value";

    /** {@code true} iff {@code e} contains any {@code var_*} / {@code ds_*} accessor call. */
    public static boolean containsMetadataFunction(Expr e)
    {
        return switch (e)
        {
        case Expr.And a -> anyContains(a.parts());
        case Expr.Or o -> anyContains(o.parts());
        case Expr.Not n -> containsMetadataFunction(n.inner());
        case Expr.Binary b -> containsMetadataFunction(b.left())
                || containsMetadataFunction(b.right());
        case Expr.Call c -> MetadataAttribute.fromFunction(c.name()) != null
                || readsDefinePerRecord(c.name())
                || "library_variable_code_pair_matches".equals(c.name()) || anyContains(c.args())
                || anyContains(c.kwargs().values());
        case Expr.Lit lit when isList(lit) -> anyContains(items(lit));
        case Expr.Ref _,Expr.Lit _ -> false;
        };
    }


    /**
     * {@code true} iff {@code e} contains the {@code varname()} current-variable-name function —
     * the native surface of the standalone {@code variable_name} operand. A rule whose only
     * variable-scope operand is {@code varname()} (no {@code var_*} accessor) is still a
     * per-variable broadcast rule (one verdict / finding per column), so the routing must treat it
     * like a metadata rule.
     */
    public static boolean containsVarname(Expr e)
    {
        return containsZeroArgCall(e, VARNAME_FN);
    }


    /**
     * Whether {@code e} references the {@code variable_name} anchor as a bare operand (P4b — the
     * raised form of a {@code variable_name}-anchored operand rule, e.g.
     * {@code variable_name not in $allowed_variables}). The anchor resolves the same per-column
     * cursor as {@code varname()}, so an anchor-bearing pure-metadata rule is per-variable
     * broadcast-evaluable exactly like a {@code varname()}-only rule.
     */
    public static boolean containsVariableNameAnchor(Expr e)
    {
        return switch (e)
        {
        case Expr.And a -> a.parts().stream()
                .anyMatch(MetadataExprScan::containsVariableNameAnchor);
        case Expr.Or o -> o.parts().stream().anyMatch(MetadataExprScan::containsVariableNameAnchor);
        case Expr.Not n -> containsVariableNameAnchor(n.inner());
        case Expr.Binary b -> containsVariableNameAnchor(b.left())
                || containsVariableNameAnchor(b.right());
        case Expr.Call c -> c.args().stream().anyMatch(MetadataExprScan::containsVariableNameAnchor)
                || c.kwargs().values().stream()
                        .anyMatch(MetadataExprScan::containsVariableNameAnchor);
        case Expr.Ref r -> "variable_name".equals(r.name());
        case Expr.Lit lit when isList(lit) -> items(lit).stream()
                .anyMatch(MetadataExprScan::containsVariableNameAnchor);
        case Expr.Lit _ -> false;
        };
    }


    /**
     * {@code true} iff {@code e} contains the {@code value()} current-variable-value function — the
     * native surface of the standalone per-row {@code variable_value} operand. A rule using
     * {@code value()} reads per-row column data for the current variable, so it is <em>not</em>
     * broadcast-evaluable: it takes the per-variable × row native path instead.
     */
    public static boolean usesCurrentVariableValue(Expr e)
    {
        return containsZeroArgCall(e, VALUE_FN);
    }


    /**
     * The one {@code *}-stem the {@code label_template} reads of {@code e} select
     * ({@code PLAN-library-template-label-resolution} round-2 ruling R2-3), upper-cased as
     * {@code LibraryTemplates.stemKey} keys it: every {@code label_template} call in {@code e}
     * carries {@code stem=} with the same string literal. {@code null} when {@code e} reads no
     * {@code label_template}, reads the plain form anywhere, or names two different stems.
     *
     * <p>
     * {@code RuleRunner} reports the selected stem's template as the finding's
     * {@code library_variable_label_template}, so a finding shows the phrase its rule judged —
     * {@code {Date}} for {@code RANDSDT} under the {@code *DT} rule, where the column's own
     * template (the longest stem it ends in, {@code *SDT}) is {@code {Start Date}}.
     * </p>
     *
     * @param e
     *            the Check expression
     * @return the selected stem ({@code *DT}), or {@code null}
     */
    public static @Nullable String labelTemplateStem(Expr e)
    {
        List<String> reads = new ArrayList<>();
        collectLabelTemplateStems(e, reads);
        Set<String> stems = new LinkedHashSet<>(reads);
        if (stems.size() != 1 || stems.contains(PLAIN_LABEL_TEMPLATE))
        {
            return null;
        }
        return stems.iterator().next();
    }

    /** The {@link #collectLabelTemplateStems} entry of a plain {@code label_template} read. */
    private static final String PLAIN_LABEL_TEMPLATE = "";

    private static void collectLabelTemplateStems(Expr e, List<String> out)
    {
        switch (e)
        {
        case Expr.And a -> a.parts().forEach(p -> collectLabelTemplateStems(p, out));
        case Expr.Or o -> o.parts().forEach(p -> collectLabelTemplateStems(p, out));
        case Expr.Not n -> collectLabelTemplateStems(n.inner(), out);
        case Expr.Binary b ->
        {
            collectLabelTemplateStems(b.left(), out);
            collectLabelTemplateStems(b.right(), out);
        }
        case Expr.Call c ->
        {
            if (MetadataAttribute.LABEL_TEMPLATE.functionName().equals(c.name()))
            {
                Expr stem = c.kwargs().get(ExprCompiler.STEM_KEYWORD);
                out.add(stem instanceof Expr.Lit lit && lit.value() instanceof String text
                        ? text.toUpperCase(Locale.ROOT)
                        : PLAIN_LABEL_TEMPLATE);
            }
            c.args().forEach(p -> collectLabelTemplateStems(p, out));
            c.kwargs().values().forEach(p -> collectLabelTemplateStems(p, out));
        }
        case Expr.Lit lit when isList(lit) -> items(lit)
                .forEach(p -> collectLabelTemplateStems(p, out));
        case Expr.Ref _,Expr.Lit _ ->
        {
            // a leaf reads no label_template
        }
        }
    }


    private static boolean containsZeroArgCall(Expr e, String fn)
    {
        return switch (e)
        {
        case Expr.And a -> a.parts().stream().anyMatch(p -> containsZeroArgCall(p, fn));
        case Expr.Or o -> o.parts().stream().anyMatch(p -> containsZeroArgCall(p, fn));
        case Expr.Not n -> containsZeroArgCall(n.inner(), fn);
        case Expr.Binary b -> containsZeroArgCall(b.left(), fn)
                || containsZeroArgCall(b.right(), fn);
        case Expr.Call c -> (fn.equals(c.name()) && c.args().isEmpty() && c.kwargs().isEmpty())
                || c.args().stream().anyMatch(p -> containsZeroArgCall(p, fn))
                || c.kwargs().values().stream().anyMatch(p -> containsZeroArgCall(p, fn));
        case Expr.Lit lit when isList(lit) -> items(lit).stream()
                .anyMatch(p -> containsZeroArgCall(p, fn));
        case Expr.Ref _,Expr.Lit _ -> false;
        };
    }


    /**
     * {@code true} iff every operand of {@code e} is row-independent — only metadata accessors,
     * literals, and the {@code variable_name} anchor (no bare column reference). Such an expression
     * has a single broadcast verdict and is safe to evaluate over one synthetic row
     * ({@code evaluateBroadcast}); an expression that reads per-row column data is not.
     */
    public static boolean isPureMetadata(Expr e)
    {
        return switch (e)
        {
        case Expr.And a -> a.parts().stream().allMatch(MetadataExprScan::isPureMetadata);
        case Expr.Or o -> o.parts().stream().allMatch(MetadataExprScan::isPureMetadata);
        case Expr.Not n -> isPureMetadata(n.inner());
        case Expr.Binary b -> isPureMetadata(b.left()) && isPureMetadata(b.right());
        // value() reads the current variable's per-row column cells — a row-dependent operand, so a
        // value()-using expression is NOT broadcast-evaluable. varname() (the current-variable
        // NAME)
        // is broadcast-constant, like the variable_name anchor. Every other call is pure iff its
        // arguments are.
        case Expr.Call c -> !VALUE_FN.equals(c.name())
                && c.args().stream().allMatch(MetadataExprScan::isPureMetadata)
                && c.kwargs().values().stream().allMatch(MetadataExprScan::isPureMetadata);
        case Expr.Lit lit when isList(lit) -> items(lit).stream()
                .allMatch(MetadataExprScan::isPureMetadata);
        case Expr.Lit _ -> true;
        // Row-independent references in a metadata expression: the variable_name anchor and
        // $-operation results (P4 — broadcast-constant per evaluation; a per-variable
        // VariableMetadataResult is projected onto the per-column cursor context by
        // RuleRunner.evaluateMetadataNative, and a per-row binding is excluded at dispatch
        // by RuleRunner's runtime guard, mirroring the removed legacy engine's ROW leaf
        // classification).
        // Any other reference is a per-row column read.
        case Expr.Ref r -> "variable_name".equals(r.name())
                || r.kind() == net.cumba.corej.core.expr.OperandKind.OPERATION_REF;
        };
    }


    /**
     * Whether {@code name} is a per-record Define-XML accessor: the {@code vlm_*} value-level
     * family, {@code codelist_decode} (runbook W1b DV, Q3 (c)) and its sibling
     * {@code define_variable_term_code} ({@code PLAN-corej-engine-pack-l-gaps} P5) — read per
     * (record × variable), served by the DEFINE provider / the VLM resolver, so every reader that
     * keys on the {@code vlm_} prefix (the DEFINE need here, the CELL domain, stage A's
     * VARIABLE_VALUE level, the broadcast fold's ROW leaf) treats them alike.
     */
    public static boolean readsDefinePerRecord(String name)
    {
        return name.startsWith("vlm_")
                || net.cumba.corej.core.expr.eval.spi.CompilerDispatchedCalls.CODELIST_DECODE
                        .equals(name)
                || net.cumba.corej.core.expr.eval.spi.CompilerDispatchedCalls.DEFINE_VARIABLE_TERM_CODE
                        .equals(name);
    }


    /**
     * The provider-backed levels ({@link MetadataLevel#DEFINE} / {@link MetadataLevel#LIBRARY})
     * read by any metadata accessor in {@code e}. {@link MetadataLevel#DATA} is never returned (it
     * needs no provider). An accessor whose level literal is unparseable is skipped (the compiler
     * raises the {@code RuleDefinitionException} for it).
     */
    public static Set<MetadataLevel> providerLevelsUsed(Expr e)
    {
        Set<MetadataLevel> levels = EnumSet.noneOf(MetadataLevel.class);
        collectLevels(e, levels);
        return levels;
    }


    private static void collectLevels(Expr e, Set<MetadataLevel> out)
    {
        switch (e)
        {
        case Expr.And a -> a.parts().forEach(p -> collectLevels(p, out));
        case Expr.Or o -> o.parts().forEach(p -> collectLevels(p, out));
        case Expr.Not n -> collectLevels(n.inner(), out);
        case Expr.Binary b ->
        {
            collectLevels(b.left(), out);
            collectLevels(b.right(), out);
        }
        case Expr.Call c ->
        {
            if (MetadataAttribute.fromFunction(c.name()) != null)
            {
                addLevel(c, out);
            }
            if (readsDefineItself(c))
            {
                out.add(MetadataLevel.DEFINE);
            }
            // E9 — the library-level paired code/decode match reads CDISC Library codelist
            // metadata,
            // so it requires the LIBRARY provider: the rule SKIPs when no Library is supplied.
            if ("library_variable_code_pair_matches".equals(c.name()))
            {
                out.add(MetadataLevel.LIBRARY);
            }
            c.args().forEach(a -> collectLevels(a, out));
            c.kwargs().values().forEach(a -> collectLevels(a, out));
        }
        case Expr.Lit lit when isList(lit) -> items(lit).forEach(a -> collectLevels(a, out));
        case Expr.Ref _,Expr.Lit _ ->
        {
            // ⭐ A BARE operand names its provider. `library_variable_label_values` is not an
            // accessor call, so nothing above sees it — yet it is served by the LIBRARY provider,
            // and a run without one must SKIP rather than read nothing: an absent operand looks
            // exactly like conformant data. Same shape as Fix #369.
            //
            // ⚑ Measured before generalising (Plan 2 Phase 6): the shipped corpus then had exactly
            // TWO rules with a genuinely bare `library_*` operand — DRAFT-900021 and DRAFT-900024 —
            // both already deriving Requirements.Library=true from a sibling accessor
            // (`var_codelist_extensible("LIBRARY")`), so this prefix rule changed no rule's
            // routing. Re-measured at runbook W4 (after W3 MA-r2 respelled the bare aliases as
            // accessor calls): ONE corpus rule still read a bare `library_*` operand,
            // DRAFT-900044 (`library_variable_label_values`), and none a bare `define_*` one.
            // Since rule round 2026-11-SA (lane INT-1c) COREJ-ADAM-0071 and COREJ-ADAM-2057 read
            // `library_variable_label_values` and `library_variable_published_label_values` too;
            // the prefix rule routes them to the LIBRARY provider as well.
            // `library_variables` / `library_order` are `$`-refs and
            // `library_variable_code_pair_matches` is a call handled above.
            if (e instanceof Expr.Ref r)
            {
                if (r.name().startsWith("library_"))
                {
                    out.add(MetadataLevel.LIBRARY);
                }
                else if (readsDefineItself(r))
                {
                    out.add(MetadataLevel.DEFINE);
                }
            }
        }
        }
    }


    /**
     * Whether this call <b>itself</b> — not its arguments — reads the DEFINE level: a {@code var_*}
     * / {@code ds_*} accessor whose level literal is {@code "DEFINE"}, a per-record Define accessor
     * ({@link #readsDefinePerRecord}: {@code vlm_*}, {@code codelist_decode}), or
     * {@code define_variable_decode_matches} (Fix #123). The DEFINE half of
     * {@link #providerLevelsUsed}'s vocabulary, node by node, so a reader that must know WHERE in
     * the tree a Define read sits ({@code DefineNeed}, the {@code define_available()} guard
     * analysis of {@code PLAN-bugfix-engine-leftovers} EB4) asks the same predicate the level scan
     * does. A registry function's DEFINE capability ({@code define_variable_names()}, …) is
     * {@code ProviderNeeds}' surface, not this one.
     *
     * @param call
     *            the call node
     * @return {@code true} when the node reads the Define-XML
     */
    public static boolean readsDefineItself(Expr.Call call)
    {
        if (MetadataAttribute.fromFunction(call.name()) != null)
        {
            Set<MetadataLevel> level = EnumSet.noneOf(MetadataLevel.class);
            addLevel(call, level);
            if (level.contains(MetadataLevel.DEFINE))
            {
                return true;
            }
        }
        // VLM accessors (vlm_*, Value Check against Define XML VLM) read the Define-XML
        // value-level metadata, so they require the DEFINE provider; Fix #123 — the
        // variable-level paired code/decode match reads the Define-XML ItemDef codelist.
        return readsDefinePerRecord(call.name())
                || "define_variable_decode_matches".equals(call.name());
    }


    /**
     * Whether this reference is a bare {@code define_*} operand — served by the DEFINE provider
     * (the reference half of {@link #readsDefineItself(Expr.Call)}).
     *
     * @param ref
     *            the reference node
     * @return {@code true} for a {@code define_*} operand
     */
    public static boolean readsDefineItself(Expr.Ref ref)
    {
        return ref.name().startsWith("define_");
    }


    private static void addLevel(Expr.Call call, Set<MetadataLevel> out)
    {
        List<Expr> args = call.args();
        if (args.isEmpty())
        {
            return;
        }
        Expr levelArg = args.get(args.size() - 1);
        if (levelArg instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING)
        {
            // An unparseable level yields null here; the compiler fails that rule separately.
            MetadataLevel level = MetadataLevel.tryParse((String) lit.value());
            if (level != null && level != MetadataLevel.DATA)
            {
                out.add(level);
            }
        }
    }


    /**
     * Whether {@code lit} is a list literal — whose items every scan here reads like any other
     * position (CJ-2 C10, BF-Q1 (a)): a call or a column inside a list, or a {@code group=[…]} /
     * {@code keys=[…]} value, is still a read.
     */
    private static boolean isList(Expr.Lit lit)
    {
        return lit.kind() == Expr.LitKind.LIST;
    }


    /** A list literal's items (every producer builds a {@code List<Expr>}). */
    @SuppressWarnings("unchecked")
    private static List<Expr> items(Expr.Lit lit)
    {
        return (List<Expr>) lit.value();
    }


    private static boolean anyContains(java.util.Collection<Expr> exprs)
    {
        for (Expr e : exprs)
        {
            if (containsMetadataFunction(e))
            {
                return true;
            }
        }
        return false;
    }

}
