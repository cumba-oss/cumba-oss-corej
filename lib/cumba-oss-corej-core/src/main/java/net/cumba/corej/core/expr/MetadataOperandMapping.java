package net.cumba.corej.core.expr;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.MetadataAttribute;
import net.cumba.corej.core.expr.eval.MetadataLevel;
import org.jspecify.annotations.Nullable;

/**
 * The bijective mapping between the engine's metadata <em>operands</em> ({@code variable_*} /
 * {@code library_variable_*} / {@code define_variable_*} and the {@code dataset_*} /
 * {@code library_dataset_*} / {@code define_dataset_*} families) and the {@code var_*} /
 * {@code ds_*} <em>accessor functions</em>.
 *
 * <p>
 * {@link #forwardOperand} maps a bare operand name to its preferred function form (historically how
 * {@code CheckToExpr} raised an operator leaf); {@link #reverseToOperand} maps the
 * {@code variable_name}-anchored / current-dataset function form back to the exact operand name.
 * The arbitrary-literal function form (e.g. {@code var_label("AESTDTC", "DEFINE")}) has no operand
 * and reverses to {@code null} (native-only).
 * </p>
 *
 * <p>
 * Operands with no function equivalent — {@code variable_name} (the anchor itself),
 * {@code variable_value} (a row value), and {@code dataset_metadata} (loadError-tagged, R-P4) — are
 * left as operands ({@link #forwardOperand} returns {@code null}). The former Tier-B exclusions
 * {@code define_variable_ccode} / {@code define_variable_codelist_coded_codes} map to
 * {@code var_ccode} / {@code var_codelist_coded_codes} since R-P3
 * ({@code plans/done/PLAN-native-engine-residuals.md}).
 * </p>
 */
public final class MetadataOperandMapping
{

    private record Prefix(String text, MetadataLevel level, MetadataAttribute.Scope scope)
    {
    }

    /** Operand prefixes, longest-first so {@code library_variable_} wins over {@code variable_}. */
    private static final List<Prefix> PREFIXES = List.of(
            new Prefix("library_variable_", MetadataLevel.LIBRARY,
                    MetadataAttribute.Scope.VARIABLE),
            new Prefix("define_variable_", MetadataLevel.DEFINE, MetadataAttribute.Scope.VARIABLE),
            new Prefix("variable_", MetadataLevel.DATA, MetadataAttribute.Scope.VARIABLE),
            new Prefix("library_dataset_", MetadataLevel.LIBRARY, MetadataAttribute.Scope.DATASET),
            new Prefix("define_dataset_", MetadataLevel.DEFINE, MetadataAttribute.Scope.DATASET),
            new Prefix("dataset_", MetadataLevel.DATA, MetadataAttribute.Scope.DATASET));

    private static final String VARIABLE_NAME = "variable_name";

    /** Fix #123 — the define variable-level paired code/decode match (operand == accessor). */
    private static final String DEFINE_VARIABLE_DECODE_MATCHES = "define_variable_decode_matches";

    /** E9 — the library-level paired code/decode match operand and accessor share this name. */
    private static final String LIBRARY_CODE_PAIR_MATCHES = "library_variable_code_pair_matches";

    /** The resolved library label template operand ({@code label_template(…, "LIBRARY")}). */
    private static final String LIBRARY_LABEL_TEMPLATE = "library_variable_label_template";

    /**
     * VLM operand -&gt; per-record {@code vlm_*} accessor function name. These Define-XML
     * value-level operands have no {@code var_*} cousin (the applicable codelist / type / length is
     * chosen per-record by the value-level WhereClause), so they are mapped explicitly, mirroring
     * the Python VLM frame's {@code define_vlm_*} column names. See
     * {@code ExprCompiler#compileVlmAccessor}.
     */
    private static final Map<String, String> VLM_OPERAND_SUFFIXES = Map.ofEntries(
            Map.entry("variable_value_length", "vlm_value_length"),
            Map.entry("define_vlm_data_type", "vlm_data_type"),
            Map.entry("define_vlm_length", "vlm_length"),
            Map.entry("define_vlm_mandatory", "vlm_mandatory"),
            Map.entry("define_vlm_codelist_coded_values", "vlm_codelist_coded_values"),
            Map.entry("define_vlm_codelist_coded_codes", "vlm_codelist_coded_codes"),
            Map.entry("define_vlm_type_conforms", "vlm_type_conforms"),
            Map.entry("define_vlm_codelist_extensible", "vlm_codelist_extensible"),
            Map.entry("define_vlm_has_codelist", "vlm_has_codelist"),
            Map.entry("define_vlm_decode_matches", "vlm_decode_matches"));

    /**
     * Runbook W4 MA6 ({@code PLAN-metadata-accessor-default-level} §4.3, D4 / D6, V13; coordinator
     * W4-D10): the metadata <b>aliases</b> retired in expressions — the 44 operands that are an
     * accessor at a level baked into the name ({@code dataset_name} is {@code ds_name()},
     * {@code define_variable_codelist_coded_codes} is {@code var_codelist_coded_codes("DEFINE")})
     * and {@code library_variable_label_template} ({@code label_template("LIBRARY")}, the 45th,
     * V13). A reference to one in a Check level, a binding or a {@code Match_Datasets} Filter is
     * the rule's load error ({@code RulePackageLoader}'s seam pass) with
     * {@link #retiredOperandHint} as the remedy; every one stays registered
     * ({@link BuiltinRegistry}) and stays a legal {@code Output_Variables} report column, which
     * {@link #forwardOperand} keeps resolving. The other operands of {@link BuiltinRegistry} have
     * no accessor spelling at a level; seventeen of them are retired in expressions too, by
     * {@code PLAN-language-retirements} O1 ({@link #RETIRED_BARE_OPERANDS}); four stay
     * ({@code dataset_metadata}, {@code library_variable_label_values},
     * {@code library_variable_published_label_values} - the same labels as published, for an exact
     * comparison, rule round 2026-11-SA - and {@code library_variable_data_type_values}).
     */
    private static final Set<String> RETIRED_OPERANDS = Set.of("dataset_class", "dataset_domain",
            "dataset_label", "dataset_name", "define_dataset_class", "define_dataset_label",
            "define_dataset_name", "library_dataset_class", "library_dataset_label",
            "library_dataset_name", "variable_data_type", "variable_format", "variable_label",
            "variable_length", "define_variable_ccode", "define_variable_codelist",
            "define_variable_codelist_coded_codes", "define_variable_codelist_coded_values",
            "define_variable_codelist_extended_values", "define_variable_core",
            "define_variable_data_type", "define_variable_external_dictionary",
            "define_variable_external_dictionary_version", "define_variable_has_codelist",
            "define_variable_has_comment", "define_variable_has_method", "define_variable_label",
            "define_variable_length", "define_variable_name", "define_variable_ordinal",
            "define_variable_origin_type", "define_variable_role", "library_variable_ccode",
            "library_variable_codelist", "library_variable_codelist_coded_codes",
            "library_variable_codelist_coded_values", "library_variable_codelist_extensible",
            "library_variable_core", "library_variable_data_type", "library_variable_label",
            "library_variable_length", "library_variable_name", "library_variable_ordinal",
            "library_variable_role", LIBRARY_LABEL_TEMPLATE);

    /**
     * {@code PLAN-language-retirements} O1 (owner 2026-10-24, re-opening MA6's "stay" list, Q5):
     * the second roster of bare operands retired in expressions — the current-variable anchor
     * {@code variable_name} ({@code varname()}) and the row value {@code variable_value}
     * ({@code value()}), both live BUILTIN operands with their own readers, and the fifteen the
     * loader lowered to a call ({@code variable_size} {@code var_length()},
     * {@code variable_max_size} {@code max_value_length()}, the {@code define_vlm_*} family and
     * {@code variable_value_length} {@code vlm_<x>()}, bare {@code record_count}
     * {@code record_count()}, {@code library_variable_code_pair_matches} /
     * {@code define_variable_decode_matches} written as the call of the same name). The same
     * refusal as {@link #RETIRED_OPERANDS} (the loader's per-rule seam on the RAW tree, so the
     * {@code variable_name} anchor {@link #forwardOperand} synthesises stays legal internally), and
     * the same {@code Output_Variables} legality: they stay registered report columns.
     * {@code BuiltinRegistry} and the operand readers are kept (MA6's precedent: once the refusal
     * lands no authored expression reaches them; the engine's own trees still build the anchor).
     */
    private static final Set<String> RETIRED_BARE_OPERANDS = Set.of(VARIABLE_NAME, "variable_value",
            "variable_size", "variable_max_size", "variable_value_length", "record_count",
            "define_vlm_data_type", "define_vlm_length", "define_vlm_mandatory",
            "define_vlm_codelist_coded_values", "define_vlm_codelist_coded_codes",
            "define_vlm_type_conforms", "define_vlm_codelist_extensible", "define_vlm_has_codelist",
            "define_vlm_decode_matches", LIBRARY_CODE_PAIR_MATCHES, DEFINE_VARIABLE_DECODE_MATCHES);

    private MetadataOperandMapping()
    {
    }


    /**
     * The metadata aliases retired in expressions ({@link #RETIRED_OPERANDS}, runbook W4 MA6),
     * read-only — the loader's refusal and the language surface ({@code RuleLanguage}'s
     * {@code retired-operands:} section) read the one roster.
     *
     * @return the 45 retired operand names (unmodifiable)
     */
    public static Set<String> retiredOperands()
    {
        return RETIRED_OPERANDS;
    }


    /**
     * The second roster of bare operands retired in expressions ({@link #RETIRED_BARE_OPERANDS},
     * {@code PLAN-language-retirements} O1), read-only.
     *
     * @return the 17 retired operand names (unmodifiable)
     */
    public static Set<String> retiredBareOperands()
    {
        return RETIRED_BARE_OPERANDS;
    }


    /**
     * Whether {@code operand} is retired in expressions — a member of either roster (MA6's metadata
     * aliases, {@link #retiredOperands}; O1's bare operands, {@link #retiredBareOperands}).
     *
     * @param operand
     *            an operand name
     * @return {@code true} when a reference to it in an expression is a load error
     */
    public static boolean isRetiredInExpressions(String operand)
    {
        return RETIRED_OPERANDS.contains(operand) || RETIRED_BARE_OPERANDS.contains(operand);
    }


    /**
     * The accessor spelling that replaces a retired alias (runbook W4 MA6) — rendered from
     * {@link #forwardOperand}, the one table the alias lowered through, with the current-variable
     * anchor ({@code variable_name}) and the default level ({@code "DATA"}, P1) elided:
     * {@code dataset_name} &rarr; {@code ds_name()}, {@code variable_label} &rarr;
     * {@code var_label()}, {@code define_variable_codelist_coded_codes} &rarr;
     * {@code var_codelist_coded_codes("DEFINE")} (the one-argument level form, O15 / V12),
     * {@code library_variable_label_template} &rarr; {@code label_template("LIBRARY")}. The
     * respelling W3 MA-r2 applied to the corpus is exactly this form. O1's roster
     * ({@code PLAN-language-retirements}) renders the same way ({@code variable_size} &rarr;
     * {@code var_length()}, {@code define_vlm_length} &rarr; {@code vlm_length()}); the three with
     * no lowering are written out: {@code variable_name} &rarr; {@code varname()},
     * {@code variable_value} &rarr; {@code value()}, {@code record_count} &rarr;
     * {@code record_count()}.
     *
     * @param operand
     *            an operand name
     * @return the replacement expression text, or {@code null} when {@code operand} is not retired
     */
    public static @Nullable String retiredOperandHint(String operand)
    {
        String written = switch (operand)
        {
        case VARIABLE_NAME -> "varname()";
        case "variable_value" -> "value()";
        case "record_count" -> "record_count()";
        default -> null;
        };
        if (written != null)
        {
            return written;
        }
        if (!isRetiredInExpressions(operand)
                || !(forwardOperand(operand) instanceof Expr.Call call))
        {
            return null;
        }
        List<Expr> args = new ArrayList<>(call.args());
        if (!args.isEmpty() && args.get(0) instanceof Expr.Ref anchor
                && VARIABLE_NAME.equals(anchor.name()))
        {
            args.remove(0);
        }
        if (!args.isEmpty() && args.get(args.size() - 1) instanceof Expr.Lit level
                && level.kind() == Expr.LitKind.STRING
                && MetadataLevel.DATA.name().equals(level.value()))
        {
            args.remove(args.size() - 1);
        }
        return ExpressionPrinter.print(new Expr.Call(call.name(), args, call.kwargs()));
    }


    /**
     * What the hint's spelling means against the retired operand, for the load error's parenthesis:
     * {@code same value} for every retired operand but {@code variable_value}, which read a MISSING
     * value in an expression on every row (it was never bound as the row value there; measured,
     * {@code RetiredBareOperandDifferentialTest}) — {@code value()} reads the row value, so the
     * respelling changes such a rule's meaning.
     *
     * @param operand
     *            a retired operand name
     * @return the remark, without parentheses
     */
    public static String retiredOperandMeaning(String operand)
    {
        return "variable_value".equals(operand)
                ? "the current variable's row value \u2014 the bare operand read a missing value in"
                        + " an expression, on every row"
                : "same value";
    }


    /**
     * The {@code var_*} / {@code ds_*} call for a metadata operand name, or {@code null} when the
     * operand has no function equivalent (so the caller keeps it as an operand reference).
     */
    public static @Nullable Expr forwardOperand(String operand)
    {
        // The anchor itself and the row value are never migrated.
        if (VARIABLE_NAME.equals(operand) || "variable_value".equals(operand))
        {
            return null;
        }
        // T5b — the two length facts the Python reference engine exposes on a Variable Metadata
        // Check's variables-metadata frame have no `var_<suffix>` cousin (their suffixes `size` /
        // `max_size` are not the accessor names `length` / a max reader), so they are mapped
        // explicitly. `variable_size` (declared length) reads the DATA-level `var_length` accessor
        // that already ships; `variable_max_size` (max stored value length) reads the new
        // `max_value_length` cursor value function. Both anchor on the current variable
        // (variable_name), mirroring every other variable-scope operand.
        if ("variable_size".equals(operand))
        {
            Expr nameRef = new Expr.Ref(VARIABLE_NAME, OperandKind.BUILTIN);
            Expr levelLit = new Expr.Lit(Expr.LitKind.STRING, MetadataLevel.DATA.name());
            return new Expr.Call("var_length", List.of(nameRef, levelLit), Map.of());
        }
        if ("variable_max_size".equals(operand))
        {
            Expr nameRef = new Expr.Ref(VARIABLE_NAME, OperandKind.BUILTIN);
            return new Expr.Call("max_value_length", List.of(nameRef), Map.of());
        }
        // VLM (Value Check against Define XML VLM): each define value-level fact — and the value's
        // type-aware stored length (variable_value_length ⇒ vlm_value_length, mirroring the Python
        // VLM builder's type-aware calculate_variable_value_length) — maps to a per-record vlm_*
        // accessor anchored on the current variable. See ExprCompiler#compileVlmAccessor.
        if (VLM_OPERAND_SUFFIXES.containsKey(operand))
        {
            Expr nameRef = new Expr.Ref(VARIABLE_NAME, OperandKind.BUILTIN);
            return new Expr.Call(VLM_OPERAND_SUFFIXES.get(operand), List.of(nameRef), Map.of());
        }
        // E9 (Value Check against Library Metadata): the library-level paired code/decode match has
        // no var_* cousin (it correlates two variables' CDISC-CT concept ids), so it is mapped
        // explicitly to the per-record library_variable_code_pair_matches accessor anchored on the
        // current (code) variable. See ExprCompiler#compileLibraryCodePairMatches.
        if (LIBRARY_CODE_PAIR_MATCHES.equals(operand))
        {
            Expr nameRef = new Expr.Ref(VARIABLE_NAME, OperandKind.BUILTIN);
            return new Expr.Call(LIBRARY_CODE_PAIR_MATCHES, List.of(nameRef), Map.of());
        }
        // Fix #123 (Value Check against Define XML Variable): the variable-level paired
        // code/decode match correlates two variables, so like its VLM and library cousins it has
        // no var_* form and is mapped explicitly to a varname()-anchored call of the same name.
        // Must stay AHEAD of the PREFIXES loop, which would otherwise rewrite the
        // define_variable_ prefix to var_decode_matches(variable_name, "DEFINE").
        if (DEFINE_VARIABLE_DECODE_MATCHES.equals(operand))
        {
            Expr nameRef = new Expr.Ref(VARIABLE_NAME, OperandKind.BUILTIN);
            return new Expr.Call(DEFINE_VARIABLE_DECODE_MATCHES, List.of(nameRef), Map.of());
        }
        // PLAN-library-template-label-resolution D6 (b): the resolved label template is read by
        // label_template(variable_name, "LIBRARY") — an accessor with no var_ prefix, so the
        // library_variable_ prefix rule below (var_<suffix>) cannot derive it.
        if (LIBRARY_LABEL_TEMPLATE.equals(operand))
        {
            Expr nameRef = new Expr.Ref(VARIABLE_NAME, OperandKind.BUILTIN);
            Expr levelLit = new Expr.Lit(Expr.LitKind.STRING, MetadataLevel.LIBRARY.name());
            return new Expr.Call(MetadataAttribute.LABEL_TEMPLATE.functionName(),
                    List.of(nameRef, levelLit), Map.of());
        }
        Prefix match = null;
        for (Prefix p : PREFIXES)
        {
            if (operand.startsWith(p.text()))
            {
                match = p;
                break;
            }
        }
        if (match == null)
        {
            return null;
        }
        String fn = functionName(match.scope(), operand.substring(match.text().length()));
        MetadataAttribute attr = MetadataAttribute.fromFunction(fn);
        if (attr == null || attr.scope() != match.scope() || !attr.supports(match.level()))
        {
            return null; // e.g. dataset_metadata — no accessor
        }
        Expr levelLit = new Expr.Lit(Expr.LitKind.STRING, match.level().name());
        if (match.scope() == MetadataAttribute.Scope.VARIABLE)
        {
            Expr nameRef = new Expr.Ref(VARIABLE_NAME, OperandKind.BUILTIN);
            return new Expr.Call(fn, List.of(nameRef, levelLit), Map.of());
        }
        return new Expr.Call(fn, List.of(levelLit), Map.of());
    }


    /**
     * Canonicalizes every <em>bare metadata-operand reference</em> in {@code e} to its
     * {@code var_*} / {@code ds_*} accessor call, leaving the rest of the tree intact. A bare
     * {@link Expr.Ref} of kind {@link OperandKind#BUILTIN} whose name maps via
     * {@link #forwardOperand} (e.g. {@code variable_label}, {@code library_variable_data_type},
     * {@code define_variable_format}) becomes the equivalent {@code var_<attr>(variable_name,
     * LEVEL)} accessor; the {@code variable_name} anchor and {@code variable_value} (which both
     * reverse to {@code null} from {@link #forwardOperand}) and every non-metadata reference are
     * preserved verbatim.
     *
     * <p>
     * This is the load-time bridge (Epic B4) that lets an operand-based Variable-Metadata-Check
     * rule whose operands were raised to bare references in non-comparison positions — inside
     * {@code len(variable_label)}, a regex match on {@code variable_label}, a {@code not empty}
     * predicate, a membership LHS, etc., where the retired {@code CheckToExpr} raise emitted a
     * plain {@code ref(name)} rather than the metadata-preferring {@code migratingRef} — still
     * route to the native metadata-broadcast path, exactly as a rule whose operand sat in a plain
     * comparison position already does. The rewrite is semantics-preserving: the bare operand and
     * the accessor resolve to the same per-variable metadata cell (see {@code RuleRunner}'s
     * {@code buildVariableMetadata} vs {@code ExprCompiler}'s {@code metadataPlan}).
     * </p>
     */
    public static Expr canonicalizeMetadataOperands(Expr e)
    {
        return switch (e)
        {
        case Expr.Ref r ->
        {
            if (r.kind() == OperandKind.BUILTIN)
            {
                // R-P2: the row-count fact has no var_*/ds_* accessor family — it maps to the
                // dedicated record_count() builtin (the native mirror of the legacy dataset
                // fold's "record_count" read).
                if ("record_count".equals(r.name()))
                {
                    yield new Expr.Call("record_count", List.of(), Map.of());
                }
                Expr migrated = forwardOperand(r.name());
                if (migrated != null)
                {
                    yield migrated;
                }
            }
            yield r;
        }
        case Expr.Call c ->
        {
            // A var_*/ds_* accessor's own arguments (the variable_name anchor, level literal) must
            // not be rewritten — forwardOperand already returns null for variable_name, so the
            // generic recursion below is safe, but recursing is still required for value calls such
            // as len(variable_label) whose argument is the operand to migrate. The tree is rebuilt
            // unconditionally (records are cheap; this runs once at load), keeping the recursion
            // free of reference-equality short-circuits.
            yield fillAccessorDefaults(
                    new Expr.Call(c.name(), mapList(c.args()), mapMap(c.kwargs())));
        }
        case Expr.Binary b ->
        {
            Expr left = canonicalizeMetadataOperands(b.left());
            Expr right = canonicalizeMetadataOperands(b.right());
            // (The varname()-literal raise that stood here — a bare word beside varname() rewritten
            // to its quoted text — is gone with unit BW, owner 2026-10-21: "A bare word should
            // never be treated as text. A text literal should always be in quotation marks." The
            // loader refuses the bare word there, naming the quoted spelling:
            // ExprCompiler.varnameBareWordRefusal, filed by RulePackageLoader.installNativeExpr.)
            yield new Expr.Binary(b.op(), left, right);
        }
        case Expr.And a -> new Expr.And(mapList(a.parts()));
        case Expr.Or o -> new Expr.Or(mapList(o.parts()));
        case Expr.Not n -> new Expr.Not(canonicalizeMetadataOperands(n.inner()));
        case Expr.Lit lit ->
        {
            if (lit.kind() == Expr.LitKind.LIST)
            {
                @SuppressWarnings("unchecked")
                List<Expr> items = (List<Expr>) lit.value();
                yield new Expr.Lit(Expr.LitKind.LIST, mapList(items));
            }
            yield lit;
        }
        };
    }


    /**
     * {@code PLAN-metadata-accessor-default-level} P1 (runbook W1a MA-r1): a metadata accessor call
     * written without a level reads the {@code DATA} level — the {@code "DATA"} literal is appended
     * here, once at load, so every downstream reader (stage A, the compiler, the domain scan,
     * {@link #reverseToOperand}) sees the form it already handles: {@code ds_name()} →
     * {@code ds_name("DATA")}, {@code var_label()} → {@code var_label("DATA")},
     * {@code var_label("AETERM")} → {@code var_label("AETERM", "DATA")}. An attribute with no
     * {@code DATA} level is left unfilled for stage A's finding naming its levels (P2); a
     * one-argument {@code ds_*} call is left alone — its argument is the level or, when it is not
     * one, stage A's refusal with a hint (P4, D3). A name is a <b>string</b> (owner ruling O15,
     * 2026-10-08: ruling R1 wins over P3): a bare column in the name position is not lowered and
     * not filled, so stage A's refusal names the string spelling the author meant. The name
     * position is {@link net.cumba.corej.core.expr.eval.NameSlots#accessorNamePosition}'s, the
     * judgement the name-slot inliner shares (V12).
     */
    private static Expr fillAccessorDefaults(Expr.Call c)
    {
        MetadataAttribute attr = MetadataAttribute.fromFunction(c.name());
        if (attr == null || c.args().size() > 1 || !attr.supports(MetadataLevel.DATA))
        {
            return c;
        }
        int namePosition = net.cumba.corej.core.expr.eval.NameSlots.accessorNamePosition(attr, c);
        boolean levelGiven = c.args().size() == 1 && namePosition < 0;
        if (levelGiven || (namePosition == 0
                && net.cumba.corej.core.expr.eval.NameSlots.isColumnShapedRef(c.args().get(0))))
        {
            return c;
        }
        List<Expr> args = new ArrayList<>(c.args());
        args.add(new Expr.Lit(Expr.LitKind.STRING, MetadataLevel.DATA.name()));
        return new Expr.Call(c.name(), args, c.kwargs());
    }


    /**
     * The zero-arg {@code varname()} current-variable-name call.
     *
     * @param e
     *            the expression
     * @return whether {@code e} is {@code varname()}
     */
    public static boolean isVarnameCall(@Nullable Expr e)
    {
        return e instanceof Expr.Call c && "varname".equals(c.name()) && c.args().isEmpty()
                && c.kwargs().isEmpty();
    }


    /**
     * Whether {@code e} anchors a {@code var_<attr>} call on the current variable: the bare
     * {@code variable_name} operand or a {@code varname()} call. Both reverse to the same metadata
     * operand as the level-only overload (change #6).
     */
    private static boolean isVariableNameAnchor(Expr e)
    {
        return (e instanceof Expr.Ref r && VARIABLE_NAME.equals(r.name())) || isVarnameCall(e);
    }


    /** Maps {@link #canonicalizeMetadataOperands} over a list of operands. */
    private static List<Expr> mapList(List<Expr> items)
    {
        List<Expr> out = new ArrayList<>(items.size());
        for (Expr in : items)
        {
            out.add(canonicalizeMetadataOperands(in));
        }
        return out;
    }


    /** Maps {@link #canonicalizeMetadataOperands} over a kwargs map's values, keys preserved. */
    private static Map<String, Expr> mapMap(Map<String, Expr> kwargs)
    {
        Map<String, Expr> out = LinkedHashMap.newLinkedHashMap(kwargs.size());
        for (Map.Entry<String, Expr> en : kwargs.entrySet())
        {
            out.put(en.getKey(), canonicalizeMetadataOperands(en.getValue()));
        }
        return out;
    }


    /**
     * The operand name for a reversible {@code var_*} / {@code ds_*} call — the
     * {@code variable_name}-anchored variable form or the current-dataset ({@code ds_*(level)})
     * form — or {@code null} when {@code e} is not such a call (an arbitrary-literal name, a named
     * dataset, kwargs, etc., which are native-only and have no operand).
     */
    public static @Nullable String reverseToOperand(Expr e)
    {
        if (!(e instanceof Expr.Call c) || !c.kwargs().isEmpty())
        {
            return null;
        }
        MetadataAttribute attr = MetadataAttribute.fromFunction(c.name());
        if (attr == null)
        {
            return null;
        }
        List<Expr> args = c.args();
        Expr levelArg;
        if (attr.scope() == MetadataAttribute.Scope.VARIABLE)
        {
            if (args.size() == 1)
            {
                // var_<attr>(level): the level-only overload defaults to the current variable, so
                // it reverses to the same operand as the variable_name-anchored form (change #6).
                levelArg = args.get(0);
            }
            else if (args.size() == 2 && isVariableNameAnchor(args.get(0)))
            {
                levelArg = args.get(1);
            }
            else
            {
                return null;
            }
        }
        else
        {
            if (args.size() != 1)
            {
                return null;
            }
            levelArg = args.get(0);
        }
        if (!(levelArg instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.STRING)
        {
            return null;
        }
        MetadataLevel level = MetadataLevel.tryParse((String) lit.value());
        if (level == null)
        {
            return null;
        }
        return operandPrefix(attr.scope(), level) + operandSuffix(c.name());
    }


    /**
     * The operand name for <em>any</em> per-record accessor call the finding projection can resolve
     * — the reversible {@code var_*}/{@code ds_*} forms of {@link #reverseToOperand} plus the
     * cursor accessors ({@code varname()}, {@code value()}), {@code record_count()},
     * {@code max_value_length(…)}, the value-level {@code vlm_*} family and the paired code/decode
     * matchers — or {@code null} when the call has no operand equivalent (an arbitrary-literal
     * anchor, a named dataset, a plain computation call). Keeps the forward/reverse mapping in one
     * place for the Output_Variables derivation (EC-37); the cursor and VLM branches deliberately
     * mirror {@code ExprCompiler}'s accessor dispatch.
     */
    public static @Nullable String reverseAnyAccessor(Expr.Call c)
    {
        String operand = reverseToOperand(c);
        if (operand != null)
        {
            return operand;
        }
        if (c.args().isEmpty() && c.kwargs().isEmpty())
        {
            String cursor = switch (c.name())
            {
            case "varname" -> VARIABLE_NAME;
            case "value" -> "variable_value";
            case "record_count" -> "record_count";
            default -> null;
            };
            if (cursor != null)
            {
                return cursor;
            }
        }
        for (Map.Entry<String, String> en : VLM_OPERAND_SUFFIXES.entrySet())
        {
            if (en.getValue().equals(c.name()))
            {
                return en.getKey();
            }
        }
        if ("max_value_length".equals(c.name()))
        {
            return "variable_max_size";
        }
        if (LIBRARY_CODE_PAIR_MATCHES.equals(c.name())
                || DEFINE_VARIABLE_DECODE_MATCHES.equals(c.name()))
        {
            return c.name();
        }
        return null;
    }


    private static String functionName(MetadataAttribute.Scope scope, String operandSuffix)
    {
        String suffix = "data_type".equals(operandSuffix) ? "type" : operandSuffix;
        return (scope == MetadataAttribute.Scope.VARIABLE ? "var_" : "ds_") + suffix;
    }


    /**
     * The operand suffix for a function name: strips {@code var_}/{@code ds_},
     * {@code type→data_type}.
     */
    private static String operandSuffix(String functionName)
    {
        // An accessor without the var_/ds_ prefix (label_template) IS its own suffix: stripping
        // three characters of it produced an operand no classifier could place, and a rule
        // reading it silently stopped being a per-variable check.
        String suffix = functionName.startsWith("var_") ? functionName.substring(4)
                : functionName.startsWith("ds_") ? functionName.substring(3) : functionName;
        return "type".equals(suffix) ? "data_type" : suffix;
    }


    private static String operandPrefix(MetadataAttribute.Scope scope, MetadataLevel level)
    {
        for (Prefix p : PREFIXES)
        {
            if (p.scope() == scope && p.level() == level)
            {
                return p.text();
            }
        }
        throw new IllegalStateException("no operand prefix for " + scope + "/" + level);
    }

}
