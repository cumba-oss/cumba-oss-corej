package net.cumba.corej.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.exec.Distinct;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.model.CheckCondition;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.Rule;

/**
 * ⭐ {@code PLAN-in-cell-member-exact-value} T2 fold M2 (CM-1 (b′), {@code D4-R1}): the load WARNING
 * for a tuple position that compares a numeric {@code --SEQ} with the character {@code IDVARVAL}
 * join token. Since CM-1 (b′) a numeric key component and a character one do not meet, so
 * {@code tuple(USUBJID, AESEQ) in distinct([USUBJID, IDVARVAL], domain="SUPPAE")} never holds and
 * its {@code not in} always does — silently, for a rule written before the change (an OSS user's or
 * a custom one). The remedy is the conversion {@code str(AESEQ)}, which meets the padded and signed
 * tokens as before.
 *
 * <p>
 * Static, so narrow: the right side is a {@code distinct([…])} call written inline or bound to the
 * {@code $} name the membership reads, the position's {@code distinct} column is the bare
 * {@code IDVARVAL} and its tuple component a bare column named {@code …SEQ}. Of the variables
 * {@code IDVAR} names (SDTMIG §8: {@code --SEQ}, {@code --GRPID}, {@code --REFID}, {@code --SPID},
 * {@code --LNKID}, {@code --LNKGRP}) only {@code --SEQ} is numeric, so a bare character identifier
 * facing {@code IDVARVAL} ({@code COREJ-SDTM-2520}: {@code TRLNKGRP}) is not reported.
 * {@code CrossCorpusDerivationTest} holds the shipped corpus to zero load warnings.
 * </p>
 */
final class TupleJoinTokenLint
{

    /** The SUPP-- / RELREC join-token column. */
    private static final String JOIN_TOKEN = "IDVARVAL";

    /** The suffix of the numeric identifier variable {@code IDVAR} names. */
    private static final String SEQ_SUFFIX = "SEQ";

    private TupleJoinTokenLint()
    {
    }


    /**
     * Adds one WARNING per bare {@code --SEQ} column a tuple position compares with
     * {@code IDVARVAL}.
     *
     * @param rule
     *            the rule, its bindings materialised
     * @param warnings
     *            receives the warnings
     */
    static void check(Rule rule, List<String> warnings)
    {
        Map<String, Expr> bound = new HashMap<>();
        List<Expr> roots = new ArrayList<>();
        List<CompiledBinding> compiled = rule.getCompiledBindings();
        if (compiled != null)
        {
            for (CompiledBinding binding : compiled)
            {
                bound.put(binding.name(), binding.expression());
                roots.add(binding.expression());
            }
        }
        for (CheckCondition condition : rule.checkConditions())
        {
            if (condition instanceof CheckConditionExpression expression)
            {
                roots.add(expression.expr());
            }
        }
        Set<String> columns = new LinkedHashSet<>();
        for (Expr root : roots)
        {
            collect(root, bound, columns);
        }
        String id = String
                .valueOf(rule.effectiveId() != null ? rule.effectiveId() : rule.getLoadKey());
        for (String column : columns)
        {
            warnings.add("[" + id + "] tuple(…) compares the numeric column " + column
                    + " with the character join token " + JOIN_TOKEN + " of distinct([…]): a"
                    + " number never meets a character token, so `in` never holds and `not in`"
                    + " always does — write str(" + column + ")");
        }
    }


    private static void collect(Expr e, Map<String, Expr> bound, Set<String> out)
    {
        if (e instanceof Expr.Binary binary
                && (binary.op() == Expr.BinOp.IN || binary.op() == Expr.BinOp.NOT_IN)
                && binary.left() instanceof Expr.Call tuple && "tuple".equals(tuple.name()))
        {
            Expr right = binary.right() instanceof Expr.Ref ref
                    && ref.kind() == OperandKind.OPERATION_REF ? bound.get(ref.name())
                            : binary.right();
            if (right instanceof Expr.Call distinct && Distinct.NAME.equals(distinct.name())
                    && !distinct.args().isEmpty() && distinct.args().get(0) instanceof Expr.Lit lit
                    && lit.kind() == Expr.LitKind.LIST && lit.value() instanceof List<?> targets)
            {
                for (int i = 0; i < Math.min(targets.size(), tuple.args().size()); i++)
                {
                    if (targets.get(i) instanceof Expr.Ref token
                            && JOIN_TOKEN.equalsIgnoreCase(token.name())
                            && tuple.args().get(i) instanceof Expr.Ref probe
                            && probe.kind() == OperandKind.COLUMN
                            && probe.name().toUpperCase(Locale.ROOT).endsWith(SEQ_SUFFIX))
                    {
                        out.add(probe.name());
                    }
                }
            }
        }
        for (Expr child : children(e))
        {
            collect(child, bound, out);
        }
    }


    private static List<Expr> children(Expr e)
    {
        return switch (e)
        {
        case Expr.Call call ->
        {
            List<Expr> out = new ArrayList<>(call.args().size() + call.kwargs().size());
            out.addAll(call.args());
            out.addAll(call.kwargs().values());
            yield out;
        }
        case Expr.Binary b -> List.of(b.left(), b.right());
        case Expr.And and -> and.parts();
        case Expr.Or or -> or.parts();
        case Expr.Not not -> List.of(not.inner());
        case Expr.Lit lit ->
        {
            List<Expr> out = new ArrayList<>();
            if (lit.value() instanceof List<?> items)
            {
                for (Object item : items)
                {
                    if (item instanceof Expr x)
                    {
                        out.add(x);
                    }
                }
            }
            yield out;
        }
        case Expr.Ref _ -> List.of();
        };
    }
}
