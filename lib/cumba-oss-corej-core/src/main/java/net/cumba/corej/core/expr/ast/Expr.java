package net.cumba.corej.core.expr.ast;

import java.util.List;
import java.util.Map;
import net.cumba.corej.core.expr.OperandKind;

/**
 * The expression intermediate representation. The parser produces an {@code Expr} tree from
 * expression text, and the native backend ({@code ExprCompiler}) compiles and evaluates it
 * directly. ⚑ History: until phase 7 of {@code PLAN-typed-expression-engine} a v1 lowering pass
 * ({@code ExprLowering}, deleted with the operator-leaf model) compiled a boolean-typed
 * {@code Expr} into the operator-leaf {@link net.cumba.corej.core.model.CheckCondition} AST for the
 * then-current engine; {@code Expr} was always richer than that AST, and it is now the only
 * evaluated form.
 *
 * <p>
 * Nodes are immutable records. Value-typed nodes ({@link Lit}, {@link Ref}, value {@link Call}s)
 * appear as operands; boolean-typed nodes ({@link Binary}, boolean {@link Call}s, {@link And},
 * {@link Or}, {@link Not}) form the condition tree. The distinction is contextual, resolved during
 * lowering rather than encoded in the type.
 * </p>
 */
public sealed interface Expr
        permits
        Expr.Lit,
        Expr.Ref,
        Expr.Call,
        Expr.Binary,
        Expr.And,
        Expr.Or,
        Expr.Not
{

    /**
     * Infix comparison / membership operators, the arithmetic operators and the substitution
     * operator {@link #SUBST} ({@code X ~ /pattern/replacement/}, a STRING value —
     * {@code PLAN-engine-gap-string-extract}, runbook W1b SX).
     */
    enum BinOp
    {
        EQ, NEQ, LT, GT, LE, GE, MATCH, NMATCH, IN, NOT_IN, ADD, SUB, MUL, DIV, SUBST
    }


    /**
     * Lexical category of a literal. {@link #SIDED} is the sided group member {@code {left: X,
     * right: Y}} of a {@code domain=} grouped call ({@code PLAN-engine-gap-row-ordinal} R3, runbook
     * W1b RO) — a literal form, legal only there.
     */
    enum LitKind
    {
        STRING, NUMBER, BOOL, REGEX, LIST, SUBSTITUTION, SIDED
    }


    /**
     * A literal value. {@code value} is a {@link String} (STRING/REGEX), {@link Double} (NUMBER),
     * {@link Boolean} (BOOL), {@code List<Expr>} of {@link Lit} (LIST), a {@link Substitution}
     * (SUBSTITUTION — only ever the right operand of {@link BinOp#SUBST}), or a {@link SidedKey}
     * (SIDED — only ever a {@code group=} member under {@code domain=}).
     */
    record Lit(LitKind kind, Object value) implements Expr
    {

    }


    /**
     * The sided group member {@code {left: X, right: Y}}: this row's {@code left} column keys the
     * {@code domain=} table's {@code right} groups (runbook W1b RO, R3 — the {@code {left, right}}
     * shape of {@code Match_Datasets.Keys}, carried onto {@code group=}). Both sides are column
     * references; the reader ({@code GroupedAggregate.readGroup}) holds the right side to a plain
     * column, the left to a plain column or a qualified {@code J.X} of a declared
     * {@code Match_Datasets} entry ({@code PLAN-engine-two-hop-sided-group-key}).
     */
    record SidedKey(Expr left, Expr right)
    {

    }


    /**
     * The {@code /pattern/replacement/} literal of the substitution operator: a Java regular
     * expression (passed to {@code Pattern.compile} unchanged) and a
     * {@code java.util.regex.Matcher} replacement ({@code $n}, {@code ${name}}, {@code \\}
     * escapes).
     */
    record Substitution(String pattern, String replacement)
    {

    }


    /** A bare reference operand (column / wildcard / {@code $}-op / dotted / built-in). */
    record Ref(String name, OperandKind kind) implements Expr
    {

    }


    /** A function application, e.g. {@code exists(AEOCCUR)}, {@code date(MHSTDTC)}. */
    record Call(String name, List<Expr> args, Map<String, Expr> kwargs) implements Expr
    {

        public Call
        {
            args = List.copyOf(args);
            // Insertion-ordered on purpose (T2 review M7): Map.copyOf iterates under a
            // per-JVM-run salt, which made the REST overlay's kwarg rendering
            // (filter=filter(A=…, B=…)) differ from the shipped text nondeterministically.
            kwargs = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(kwargs));
        }
    }


    /** An infix comparison / membership expression. */
    record Binary(BinOp op, Expr left, Expr right) implements Expr
    {

    }


    /** Conjunction (lowers to {@code all}). */
    record And(List<Expr> parts) implements Expr
    {

        public And
        {
            parts = List.copyOf(parts);
        }
    }


    /** Disjunction (lowers to {@code any}). */
    record Or(List<Expr> parts) implements Expr
    {

        public Or
        {
            parts = List.copyOf(parts);
        }
    }


    /** Negation (lowers to {@code not}). */
    record Not(Expr inner) implements Expr
    {

    }

}
