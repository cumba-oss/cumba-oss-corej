package net.cumba.corej.core.expr.convert;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.NameSlots;
import net.cumba.corej.core.expr.eval.StrictColumnSlots;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.Rule;
import org.jspecify.annotations.Nullable;

/**
 * Reads <b>through</b> a rule's compiled bindings ({@code PLAN-binding-expressions}, wave 0): every
 * {@code $}-reference that names a compiled binding is replaced by that binding's expression,
 * recursively, so a static reader — a classifier, a dataset-reference walk, a corpus lint — sees
 * the rule exactly as if the binding had been written inline.
 *
 * <p>
 * ⭐ This is what "resolve a compiled binding by walking its expression like a Check leaf" means for
 * the static readers ({@code RuleClassifier}, {@code StudyRuleClassifier}, the corpus test tree's
 * C2–C5): a compiled binding IS a named sub-expression, so reading it inline is exact, not an
 * approximation. Since runbook W8 ({@code PLAN-retire-operation-surface}) every binding is a
 * compiled binding ({@code Rule.bindingOrder()} is the one view), so every {@code $}-reference to a
 * binding of the rule is inlined; a {@code $}-reference naming no binding of the rule is left in
 * place.
 * </p>
 *
 * <p>
 * ⚠ For <b>static</b> readers only. Evaluation never inlines: the runner evaluates a compiled
 * binding once per context ({@code BindingValue}), and the inlined tree would evaluate it once per
 * occurrence. A forward or cyclic reference is a stage-A load error, so the recursion terminates on
 * every loadable rule; a guard stops it on a hand-built one (the reference is then left in place).
 * The one rewrite evaluation shares is {@link #inlineNameSlotBindings}: it moves a NAME into a name
 * slot, never a value, so nothing is evaluated twice.
 * </p>
 */
public final class BindingInliner
{

    private BindingInliner()
    {
    }


    /**
     * The rule's compiled bindings by name, in authored order.
     *
     * @param rule
     *            the rule
     * @return name → expression; empty when the rule has none
     */
    public static Map<String, Expr> compiledExpressions(Rule rule)
    {
        List<CompiledBinding> compiled = rule.getCompiledBindings();
        if (compiled == null || compiled.isEmpty())
        {
            return Map.of();
        }
        Map<String, Expr> byName = new LinkedHashMap<>();
        for (CompiledBinding binding : compiled)
        {
            byName.put(binding.name(), binding.expression());
        }
        return byName;
    }


    /**
     * {@code expr} with every reference to one of the rule's compiled bindings replaced by that
     * binding's (recursively inlined) expression; the very same instance when nothing is replaced.
     *
     * @param expr
     *            the expression to read through, may be {@code null}
     * @param rule
     *            the rule the references resolve against
     * @return the inlined expression, or {@code null} for a {@code null} input
     */
    public static @Nullable Expr inline(@Nullable Expr expr, Rule rule)
    {
        if (expr == null)
        {
            return null;
        }
        Map<String, Expr> compiled = compiledExpressions(rule);
        return compiled.isEmpty() ? expr : inline(expr, compiled, new HashSet<>());
    }


    /**
     * {@link #inline(Expr, Rule)} against an explicit name → expression map — for a caller that
     * holds the bindings without a {@link Rule} (the corpus test tree reads raw YAML).
     *
     * @param expr
     *            the expression to read through
     * @param compiled
     *            compiled binding name → expression
     * @return the inlined expression
     */
    public static Expr inline(Expr expr, Map<String, Expr> compiled)
    {
        return compiled.isEmpty() ? expr : inline(expr, compiled, new HashSet<>());
    }


    private static Expr inline(Expr e, Map<String, Expr> compiled, Set<String> expanding)
    {
        return switch (e)
        {
        case Expr.Ref ref ->
        {
            Expr body = ref.kind() == OperandKind.OPERATION_REF ? compiled.get(ref.name()) : null;
            if (body == null || !expanding.add(ref.name()))
            {
                yield ref;
            }
            Expr inlined = inline(body, compiled, expanding);
            expanding.remove(ref.name());
            yield inlined;
        }
        case Expr.Lit lit ->
        {
            if (lit.kind() != Expr.LitKind.LIST)
            {
                yield lit;
            }
            @SuppressWarnings("unchecked")
            List<Expr> items = (List<Expr>) lit.value();
            List<Expr> out = inlineAll(items, compiled, expanding);
            yield out == items ? lit : new Expr.Lit(Expr.LitKind.LIST, out);
        }
        case Expr.Call call ->
        {
            List<Expr> args = inlineAll(call.args(), compiled, expanding);
            Map<String, Expr> kwargs = new LinkedHashMap<>();
            boolean changed = args != call.args();
            for (Map.Entry<String, Expr> kw : call.kwargs().entrySet())
            {
                Expr value = inline(kw.getValue(), compiled, expanding);
                changed |= value != kw.getValue();
                kwargs.put(kw.getKey(), value);
            }
            yield changed ? new Expr.Call(call.name(), args, kwargs) : call;
        }
        case Expr.Binary binary ->
        {
            Expr condition = conditionAgainstLiteral(binary, compiled, expanding);
            if (condition != null)
            {
                yield condition;
            }
            Expr left = inline(binary.left(), compiled, expanding);
            Expr right = inline(binary.right(), compiled, expanding);
            yield left == binary.left() && right == binary.right() ? binary
                    : new Expr.Binary(binary.op(), left, right);
        }
        case Expr.And and ->
        {
            List<Expr> parts = inlineAll(and.parts(), compiled, expanding);
            yield parts == and.parts() ? and : new Expr.And(parts);
        }
        case Expr.Or or ->
        {
            List<Expr> parts = inlineAll(or.parts(), compiled, expanding);
            yield parts == or.parts() ? or : new Expr.Or(parts);
        }
        case Expr.Not not ->
        {
            Expr inner = inline(not.inner(), compiled, expanding);
            yield inner == not.inner() ? not : new Expr.Not(inner);
        }
        };
    }


    /**
     * {@code $b == true} / {@code $b != false} over a <b>condition</b> binding reads as the
     * condition itself, {@code $b == false} / {@code $b != true} as its negation — the identity
     * {@code ExprCompiler}'s unified boolean surface applies to a boolean call compared to a
     * literal ({@code boolEqLiteral}). Without it the reader would see a comparison whose operand
     * is a whole condition, a shape no Check ever authors, and classify it as having no operand at
     * all. {@code null} when the node is not that shape.
     */
    private static @Nullable Expr conditionAgainstLiteral(Expr.Binary binary,
            Map<String, Expr> compiled, Set<String> expanding)
    {
        if (binary.op() != Expr.BinOp.EQ && binary.op() != Expr.BinOp.NEQ)
        {
            return null;
        }
        Expr ref = binary.left() instanceof Expr.Lit ? binary.right() : binary.left();
        Expr literal = ref == binary.left() ? binary.right() : binary.left();
        if (!(ref instanceof Expr.Ref r) || r.kind() != OperandKind.OPERATION_REF
                || !(literal instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.BOOL)
        {
            return null;
        }
        Expr body = compiled.get(r.name());
        if (body == null || !net.cumba.corej.core.expr.eval.ExprCompiler.isConditionExpr(body))
        {
            return null;
        }
        Expr condition = inline(ref, compiled, expanding);
        boolean isEquality = binary.op() == Expr.BinOp.EQ;
        boolean literalTrue = Boolean.TRUE.equals(lit.value());
        boolean positive = isEquality == literalTrue;
        return positive ? condition : new Expr.Not(condition);
    }


    /**
     * ⭐ {@code expr} with every {@code $}-binding argument at a <b>name slot</b>
     * ({@link NameSlots}) whose binding holds a <b>name form</b> ({@link #isNameForm}, or a list
     * literal of string literals) replaced by that name, written inline — {@code var_exists($x)}
     * becomes {@code var_exists(<the name>)}, {@code colref($c)} with {@code $c: "--SEQ"} becomes
     * {@code colref("--SEQ")}; the very same instance when nothing is rewritten.
     *
     * <p>
     * D3 / D16 ({@code PLAN-binding-substitutability} G1): a {@code $}-binding answers as its
     * expression written in place. A name slot reads its argument as a NAME when it is one — a bare
     * column, a dotted {@code DS.X}, a {@code ${…}} template, a string literal, the
     * {@code varname()} cursor — so {@code $c: TRT01P} then {@code var_exists($c)} is
     * {@code var_exists(TRT01P)} — the column's presence, one dataset fact — never TRT01P's cells
     * read as names; {@code $n: concat(…)} stays a binding reference and is evaluated per row
     * ({@code PLAN-dynamic-column-corpus-respelling} §6.2, T2 review MEDIUM-2). Since
     * {@code PLAN-string-literal-prefix-rewrite} (S8) this is every marked name slot, not the
     * {@code var_exists} / {@code not var_exists} pair alone: a binding's STRING literal is a value
     * where it is written (S3), so a name it holds reaches the bind-time {@code --} specialiser
     * only by being moved, here, to the name slot that reads it.
     * </p>
     *
     * <p>
     * Unlike {@link #inline(Expr, Rule)} this rewrite is <b>for evaluation as well</b>: the loader
     * applies it before stage A, the compiler, the domain scan and the specialiser see the tree
     * ({@code RulePackageLoader.installNativeExpr}), and stage A applies it to what it walks, so no
     * reader can tell the two spellings apart. It moves a name, never a value: nothing is evaluated
     * twice. The binding itself stays declared (an {@code Output_Variables} entry may read it).
     * </p>
     *
     * @param expr
     *            the expression to rewrite
     * @param bound
     *            the bindings the expression may read, name → expression
     * @return the rewritten expression
     */
    public static Expr inlineNameSlotBindings(Expr expr, Map<String, Expr> bound)
    {
        return bound.isEmpty() ? expr : nameSlotBindings(expr, bound);
    }


    /**
     * {@link #inlineNameSlotBindings} for ONE call, not its nested calls: {@code call} with each
     * name-slot argument that is a name-form binding written inline, else the very same instance —
     * for a walker that visits every call itself (stage A).
     *
     * @param call
     *            the call
     * @param bound
     *            binding name → expression
     * @return the inline spelling, or {@code call}
     */
    public static Expr.Call inlineNameSlotBinding(Expr.Call call, Map<String, Expr> bound)
    {
        List<Expr> args = null;
        for (int i = 0; i < call.args().size(); i++)
        {
            Expr arg = call.args().get(i);
            // EL4 (engine-language terminal review A L3): a POSITIONAL by takes its sort-key-list
            // binding as the keyword does — is_last_in_group($order, group=[…]) used to keep the
            // reference and load with the error "read outside by=", naming the slot it stood in
            String parameter = StrictColumnSlots.parameterName(call, i);
            Expr sortKeys = parameter != null && isSortKeySlot(call, parameter)
                    ? sortKeyListInline(arg, bound)
                    : null;
            Expr value = sortKeys != null ? sortKeys : arg;
            Expr name = NameSlots.isNameSlot(call, i) ? boundName(value, bound)
                    : StrictColumnSlots.isStrictColumnSlot(call, i)
                            ? boundColumn(value, bound, isListSlot(call, i))
                            : null;
            if (name == null)
            {
                name = sortKeys;
            }
            if (name != null)
            {
                List<Expr> changed = args == null ? new ArrayList<>(call.args()) : args;
                changed.set(i, name);
                args = changed;
            }
        }
        Map<String, Expr> kwargs = null;
        for (Map.Entry<String, Expr> kw : call.kwargs().entrySet())
        {
            // EL4: a sort-key-list binding first (by=$order / a member of a by= list); the
            // strict-column arm then reads what is left, so by=[$order, asc($c)] moves both
            Expr sortKeys = isSortKeySlot(call, kw.getKey())
                    ? sortKeyListInline(kw.getValue(), bound)
                    : null;
            Expr value = sortKeys != null ? sortKeys : kw.getValue();
            Expr name = NameSlots.isNameSlot(call,
                    kw.getKey())
                            ? boundName(value, bound)
                            : StrictColumnSlots.isStrictColumnSlot(call, kw.getKey()) ? boundColumn(
                                    value, bound, StrictColumnSlots.isListSlot(call, kw.getKey()))
                                    : null;
            if (name == null)
            {
                name = sortKeys;
            }
            if (name != null)
            {
                Map<String, Expr> changed = kwargs == null ? new LinkedHashMap<>(call.kwargs())
                        : kwargs;
                changed.put(kw.getKey(), name);
                kwargs = changed;
            }
        }
        return args == null && kwargs == null ? call
                : new Expr.Call(call.name(), args == null ? call.args() : args,
                        kwargs == null ? call.kwargs() : kwargs);
    }


    /** Whether {@code parameter} of {@code call} is a {@code by=} sort-key slot (EL4). */
    private static boolean isSortKeySlot(Expr.Call call, String parameter)
    {
        if (!net.cumba.corej.core.exec.SortKeys.isSortKeyParameter(parameter))
        {
            return false;
        }
        net.cumba.corej.core.expr.eval.FunctionDescriptor d = net.cumba.corej.core.expr.eval.FunctionRegistry
                .descriptor(call.name());
        return d != null && d.parameters().stream().anyMatch(p -> parameter.equals(p.name())
                && net.cumba.corej.core.expr.typed.ExprType.isSortKeySlot(p.type()));
    }


    /**
     * {@code PLAN-feature-engine-language} EL4: a {@code by=} argument with every sort-key-list
     * binding ({@code SortKeys.isSortKeyList}) written in place — {@code by=$order} becomes the
     * list, {@code by=[$order, asc(C)]} the list's members flattened before {@code asc(C)} — or
     * {@code null} when nothing moves. It moves static text, never a value, so the readers see
     * written keys and every shipped rule about keys applies unchanged; a binding that is no
     * sort-key list falls through to the strict-column arm. Package-private for
     * {@code BindingInlinerTest} (review A L3: a list member that is no expression is declined).
     */
    static @Nullable Expr sortKeyListInline(Expr arg, Map<String, Expr> bound)
    {
        if (isBindingReference(arg))
        {
            Expr held = boundExpression(arg, bound);
            return held != arg && net.cumba.corej.core.exec.SortKeys.isSortKeyList(held) ? held
                    : null;
        }
        if (!(arg instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.LIST
                || !(lit.value() instanceof List<?> items))
        {
            return null;
        }
        List<Expr> out = new ArrayList<>(items.size());
        boolean changed = false;
        for (Object item : items)
        {
            if (!(item instanceof Expr member))
            {
                // review A L3: a synthetic list may hold anything — decline, never cast blind
                return null;
            }
            Expr held = isBindingReference(member) ? boundExpression(member, bound) : member;
            if (held != member && net.cumba.corej.core.exec.SortKeys.isSortKeyList(held))
            {
                out.addAll(net.cumba.corej.core.exec.SortKeys.members(held));
                changed = true;
            }
            else
            {
                out.add(member);
            }
        }
        return changed ? new Expr.Lit(Expr.LitKind.LIST, out) : null;
    }


    private static boolean isListSlot(Expr.Call call, int position)
    {
        String parameter = StrictColumnSlots.parameterName(call, position);
        return parameter != null && StrictColumnSlots.isListSlot(call, parameter);
    }


    /**
     * {@code PLAN-binding-substitutability-e6-gaps} G2 (BF-C2): the column a strict column slot's
     * argument stands for, written in place, or {@code null} when nothing moves. A whole-argument
     * {@code $x} whose (alias-followed) expression is a bare column reference becomes that
     * reference ({@code [X]} at a list slot); inside a list literal each such {@code $} member is
     * written in place, and inside an {@code asc(…)} / {@code desc(…)} sort descriptor its key; a
     * string, a list, a call ({@code upper(X)}) or an undeclared name is not moved — the reader's
     * own refusal then speaks (W8 R1, W4-D3). The reference keeps its {@code OperandKind}: a
     * {@code --} column stays a wildcard column, a dotted reference a dotted reference.
     */
    private static @Nullable Expr boundColumn(Expr arg, Map<String, Expr> bound, boolean listSlot)
    {
        if (isBindingReference(arg))
        {
            Expr column = boundColumnReference(arg, bound);
            if (column == null)
            {
                return null;
            }
            return listSlot ? new Expr.Lit(Expr.LitKind.LIST, List.of(column)) : column;
        }
        if (arg instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST
                && lit.value() instanceof List<?> items)
        {
            List<Expr> out = null;
            for (int i = 0; i < items.size(); i++)
            {
                if (!(items.get(i) instanceof Expr member))
                {
                    return null;
                }
                Expr moved = isBindingReference(member) ? boundColumnReference(member, bound)
                        : boundSortKey(member, bound);
                if (moved != null && out == null)
                {
                    out = new ArrayList<>();
                    for (int j = 0; j < i; j++)
                    {
                        out.add((Expr) items.get(j));
                    }
                }
                if (out != null)
                {
                    out.add(moved == null ? member : moved);
                }
            }
            return out == null ? null : new Expr.Lit(Expr.LitKind.LIST, out);
        }
        return boundSortKey(arg, bound);
    }


    /** A sort descriptor {@code asc($c)} / {@code desc($c)} with its bound column written in. */
    private static @Nullable Expr boundSortKey(Expr e, Map<String, Expr> bound)
    {
        if (!(e instanceof Expr.Call descriptor)
                || !net.cumba.corej.core.exec.SortKeys.isDescriptor(descriptor)
                || descriptor.args().size() != 1 || !isBindingReference(descriptor.args().get(0)))
        {
            return null;
        }
        Expr column = boundColumnReference(descriptor.args().get(0), bound);
        return column == null ? null
                : new Expr.Call(descriptor.name(), List.of(column), descriptor.kwargs());
    }


    /** The bare column reference a {@code $} stands for (through aliases), or {@code null}. */
    private static @Nullable Expr boundColumnReference(Expr ref, Map<String, Expr> bound)
    {
        Expr held = boundExpression(ref, bound);
        return held != ref && NameSlots.isColumnShapedRef(held) ? held : null;
    }


    /** The name a binding-reference argument stands for, or {@code null} (not one, or computed). */
    private static @Nullable Expr boundName(Expr arg, Map<String, Expr> bound)
    {
        if (!isBindingReference(arg))
        {
            return null;
        }
        Expr name = boundExpression(arg, bound);
        return name != arg && (isNameForm(name) || isNameList(name)) ? name : null;
    }


    /** A list literal of string literals — the list form of a name slot (S4: colref([…])). */
    private static boolean isNameList(Expr e)
    {
        return e instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST
                && lit.value() instanceof List<?> items && !items.isEmpty()
                && items.stream().allMatch(item -> item instanceof Expr.Lit member
                        && member.kind() == Expr.LitKind.STRING);
    }


    /**
     * {@code arg}, or — when it is a {@code $}-binding reference — the expression that binding
     * holds, followed through a binding of a binding. Bindings reference only earlier ones (a
     * forward or cyclic reference is an armed stage-A error); the walk is bounded by the binding
     * count all the same, so a cycle that reached here could not loop. A reference naming no
     * binding of {@code bound} is returned as it is.
     *
     * @param arg
     *            the argument
     * @param bound
     *            binding name → expression
     * @return the expression {@code arg} stands for
     */
    public static Expr boundExpression(Expr arg, Map<String, Expr> bound)
    {
        Expr e = arg;
        for (int hops = 0; hops <= bound.size() && isBindingReference(e); hops++)
        {
            Expr next = bound.get(((Expr.Ref) e).name());
            if (next == null)
            {
                break;
            }
            e = next;
        }
        return e;
    }


    /**
     * Whether {@code e} is an argument a name slot reads as a NAME — the forms
     * {@code ExprCompiler.compileExists}' literal path handles: a reference that is not a
     * {@code $}-binding (a bare column, a dotted {@code DS.X}, a {@code ${…}} template,
     * {@code variable_name}), a string literal, or the {@code varname()} cursor. Anything else — a
     * call, a number, a list — is a computed value.
     *
     * @param e
     *            the expression
     * @return whether it is a name form
     */
    public static boolean isNameForm(Expr e)
    {
        return (e instanceof Expr.Ref && !isBindingReference(e))
                || (e instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING)
                || net.cumba.corej.core.expr.eval.ExprCompiler.isCurrentVariableName(e);
    }


    private static boolean isBindingReference(Expr e)
    {
        return e instanceof Expr.Ref r && r.kind() == OperandKind.OPERATION_REF;
    }


    private static Expr nameSlotBindings(Expr e, Map<String, Expr> bound)
    {
        return switch (e)
        {
        case Expr.Ref ref -> ref;
        case Expr.Lit lit ->
        {
            if (lit.kind() != Expr.LitKind.LIST)
            {
                yield lit;
            }
            @SuppressWarnings("unchecked")
            List<Expr> items = (List<Expr>) lit.value();
            List<Expr> out = nameSlotBindingsAll(items, bound);
            yield out == items ? lit : new Expr.Lit(Expr.LitKind.LIST, out);
        }
        case Expr.Call call ->
        {
            Expr.Call inlined = inlineNameSlotBinding(call, bound);
            List<Expr> args = nameSlotBindingsAll(inlined.args(), bound);
            Map<String, Expr> kwargs = new LinkedHashMap<>();
            boolean changed = inlined != call || args != inlined.args();
            for (Map.Entry<String, Expr> kw : inlined.kwargs().entrySet())
            {
                Expr value = nameSlotBindings(kw.getValue(), bound);
                changed |= value != kw.getValue();
                kwargs.put(kw.getKey(), value);
            }
            yield changed ? new Expr.Call(call.name(), args, kwargs) : call;
        }
        case Expr.Binary binary ->
        {
            Expr left = nameSlotBindings(binary.left(), bound);
            Expr right = nameSlotBindings(binary.right(), bound);
            yield left == binary.left() && right == binary.right() ? binary
                    : new Expr.Binary(binary.op(), left, right);
        }
        case Expr.And and ->
        {
            List<Expr> parts = nameSlotBindingsAll(and.parts(), bound);
            yield parts == and.parts() ? and : new Expr.And(parts);
        }
        case Expr.Or or ->
        {
            List<Expr> parts = nameSlotBindingsAll(or.parts(), bound);
            yield parts == or.parts() ? or : new Expr.Or(parts);
        }
        case Expr.Not not ->
        {
            Expr inner = nameSlotBindings(not.inner(), bound);
            yield inner == not.inner() ? not : new Expr.Not(inner);
        }
        };
    }


    /** {@link #nameSlotBindings} element-wise; the same instance when no element changed. */
    private static List<Expr> nameSlotBindingsAll(List<Expr> items, Map<String, Expr> bound)
    {
        List<Expr> out = null;
        for (int i = 0; i < items.size(); i++)
        {
            Expr item = items.get(i);
            Expr rewritten = nameSlotBindings(item, bound);
            if (rewritten != item && out == null)
            {
                out = new ArrayList<>(items.subList(0, i));
            }
            if (out != null)
            {
                out.add(rewritten);
            }
        }
        return out == null ? items : out;
    }


    /** The list inlined element-wise; the same instance when no element changed. */
    private static List<Expr> inlineAll(List<Expr> items, Map<String, Expr> compiled,
            Set<String> expanding)
    {
        List<Expr> out = null;
        for (int i = 0; i < items.size(); i++)
        {
            Expr item = items.get(i);
            Expr inlined = inline(item, compiled, expanding);
            if (inlined != item && out == null)
            {
                out = new ArrayList<>(items.subList(0, i));
            }
            if (out != null)
            {
                out.add(inlined);
            }
        }
        return out == null ? items : out;
    }

}
