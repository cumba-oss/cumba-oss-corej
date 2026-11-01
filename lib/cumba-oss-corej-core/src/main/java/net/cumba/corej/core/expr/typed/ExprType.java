package net.cumba.corej.core.expr.typed;

/**
 * The static type of an expression node — the base-type table of the typed-expression specification
 * ({@code .claude/docs/specs/SPEC-typed-expression-engine.md} §1.1, D91a).
 *
 * <p>
 * {@code missing} is deliberately <b>not</b> a type: it is a bottom element inhabiting every type
 * (D11/D12), so it never appears in a static type. {@link Unknown#UNKNOWN} is different — it is the
 * stage-A checker's <em>"not statically known"</em>, used for values whose type only stage B (the
 * per-dataset bind) can decide, such as a dereferenced column. Unknown is compatible with
 * everything: stage A reports only known-vs-known conflicts (D10 — per-dataset typing is stage B's
 * job).
 * </p>
 */
public sealed interface ExprType permits ExprType.Primitive, ExprType.ListOf, ExprType.Unknown
{

    /** The scalar base types of spec §1.1, plus the two parameter-only types. */
    enum Primitive implements ExprType
    {

        STRING,
        NUMBER,
        BOOLEAN,
        /** ISO-8601 calendar value, partial precision retained (§1.1; not modellable as string). */
        DATE,
        /** Time-of-day, partial precision retained (§1.1). */
        TIME,
        /**
         * An ISO-8601 duration read through the {@code duration(…)} marker, months and years as
         * ranges (runbook W1b DO, {@code PLAN-engine-gap-dur-order} §5). Its carrier is the ISO
         * text verbatim, as a date's is.
         */
        DURATION,
        /** Literal-only, never computed, never stored in a column (§1.1). */
        REGEX,
        /**
         * ⭐ A name is not a string (§1.1) — {@code varname()}, a bare column operand, a quoted
         * name. Dereferences implicitly in value position to {@link Unknown#UNKNOWN}, because the
         * cell type is a stage-B fact (§1.2, D10).
         */
        COLUMN_REFERENCE,
        /**
         * ⭐ A dataset name is not a string either (owner D10, 2026-09-22; built by runbook W2a for
         * {@code read_value(…, domain=D)}): the bare reference {@code TS} or the quoted
         * {@code "TS"} both name the dataset, never a column and never a value. Parameter-only.
         */
        DATASET_REFERENCE,
        /** The closed parameter-only enum {@code {DATA, DEFINE, LIBRARY}} (§1.1). */
        METADATA_LEVEL,
        /**
         * A sort key ({@code PLAN-feature-engine-language} EL1, owner EL1-Q2 (a)): a column
         * reference, a descriptor of one ({@code asc(X)} / {@code desc(X)}), or {@code num(column)}
         * — the numeric order of a text column. Parameter-only: the element type of the five
         * {@code by=} slots and of no other; a {@link #COLUMN_REFERENCE} is assignable to it
         * ({@link ExprType#compatible}), so every shipped spelling of a key loads as before.
         */
        SORT_KEY;

        @Override
        public String describe()
        {
            return name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
        }
    }


    /** {@code list<T>} — ordered, with duplicates (§1.5). */
    record ListOf(ExprType element) implements ExprType
    {

        @Override
        public String describe()
        {
            return "list<" + element.describe() + ">";
        }
    }


    /**
     * Not statically known at stage A — a dereferenced column, a {@code $}-operation result, an
     * element the table does not yet specify. Compatible with every type by definition.
     */
    enum Unknown implements ExprType
    {

        UNKNOWN;

        @Override
        public String describe()
        {
            return "unknown";
        }
    }

    /** A short human-readable spelling for error messages. */
    String describe();


    /**
     * The type this node contributes in <b>value</b> position: a {@link Primitive#COLUMN_REFERENCE}
     * dereferences implicitly to {@link Unknown#UNKNOWN} (spec §1.2 — the cell type is stage B's),
     * every other type is itself.
     */
    default ExprType dereference()
    {
        return this == Primitive.COLUMN_REFERENCE ? Unknown.UNKNOWN : this;
    }


    /**
     * Whether this is a {@code list<T>} (the one collection type; {@code set<T>} was retired
     * 2026-09-25, U3 / B1).
     */
    default boolean isCollection()
    {
        return this instanceof ListOf;
    }


    /**
     * Stage-A compatibility of two types, after any dereference the caller intends: unknown is
     * compatible with everything; collections are compatible when their element types are; two
     * known scalars are compatible only when equal. This is deliberately a <em>known-vs-known</em>
     * conflict test — stage A must never reject what only stage B can decide (D10).
     */
    static boolean compatible(ExprType a, ExprType b)
    {
        if (a == Unknown.UNKNOWN || b == Unknown.UNKNOWN)
        {
            return true;
        }
        if (a instanceof ListOf la)
        {
            return b.isCollection() && compatible(la.element(), elementOf(b));
        }
        return !b.isCollection() && (a == b || isSortKeyPair(a, b));
    }


    /** A column reference and a sort key are assignable to each other (EL1-Q2 (a)). */
    private static boolean isSortKeyPair(ExprType a, ExprType b)
    {
        return (a == Primitive.SORT_KEY && b == Primitive.COLUMN_REFERENCE)
                || (a == Primitive.COLUMN_REFERENCE && b == Primitive.SORT_KEY);
    }


    /**
     * Whether a parameter of type {@code t} names columns — {@code column-reference},
     * {@code list<column-reference>} or {@code list<sort-key>}: the one predicate the column-slot
     * tests share (stage A's column-list arms, the classifier's declared operands, the compiler's
     * literal check — {@code PLAN-feature-engine-language} EL1-P2).
     *
     * @param t
     *            a declared parameter type
     * @return {@code true} for a column-naming slot
     */
    static boolean namesColumns(ExprType t)
    {
        return t == Primitive.COLUMN_REFERENCE || t.equals(new ListOf(Primitive.COLUMN_REFERENCE))
                || t.equals(new ListOf(Primitive.SORT_KEY));
    }


    /**
     * Whether {@code t} is a sort-key slot type, {@code list<sort-key>} (EL1).
     *
     * @param t
     *            a declared parameter type
     * @return {@code true} for a {@code by=} slot
     */
    static boolean isSortKeySlot(ExprType t)
    {
        return t.equals(new ListOf(Primitive.SORT_KEY));
    }


    /** The element type of a collection type; {@link Unknown#UNKNOWN} for anything else. */
    static ExprType elementOf(ExprType t)
    {
        return switch (t)
        {
        case ListOf l -> l.element();
        default -> Unknown.UNKNOWN;
        };
    }

}
