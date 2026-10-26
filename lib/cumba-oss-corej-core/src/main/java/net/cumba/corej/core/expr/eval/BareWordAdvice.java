package net.cumba.corej.core.expr.eval;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.exec.DatasetIdentity;
import net.cumba.corej.core.exec.ExprPrefixResolver;
import net.cumba.corej.core.expr.ExpressionPrinter;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import org.jspecify.annotations.Nullable;

/**
 * Unit BW (owner 2026-10-21: <i>"A bare word should never be treated as text. A text literal should
 * always be in quotation marks."</i>): the advice a load error gives where a bare word stands at a
 * position that reads text — a membership list, a {@code keys=} list, a set operator's list
 * operand, a list binding read as values.
 *
 * <p>
 * ⭐ <b>Every spelling the advice names after the word "write" loads</b> (review r3 L1). A rewritten
 * list is offered only when every member has one quoted spelling that reads the text the bare word
 * used to stand for, and every other member is already a quoted value — so a mixed {@code [A, 1]}
 * or {@code [A, $c]} gets the generic advice, never a spelling that is itself a load error
 * ({@code ["A", 1]} is a mixed list, a {@code $} is never a list member).
 * </p>
 *
 * <p>
 * ⭐ <b>A quoted value is never prefix-resolved</b> (review r3 M1; {@link ExprPrefixResolver}: a
 * STRING literal outside a name slot is never rewritten). A bare {@code --TERM} in a value list was
 * resolved at bind time and read as {@code "AETERM"} on AE, so {@code "--TERM"} is never its
 * spelling. Where the rule names exactly one domain ({@link #inDomain}) the advice names the
 * resolved spelling ({@code "AETERM"}); elsewhere it says to quote the full column name. The other
 * wildcard markers ({@code *}, {@code xx}) have no single spelling either. A dotted {@code DS.X}
 * without {@code --} was read as its own text and keeps it.
 * </p>
 */
public final class BareWordAdvice
{

    /**
     * The one domain the rule under load is scoped to, for the resolved spelling of a {@code --}
     * member; unbound outside a load, and for a rule scoped to no single domain.
     */
    private static final ScopedValue<String> DOMAIN = ScopedValue.newInstance();

    /** A plain {@code --} name ({@code --TERM}): the prefix and an upper-case remainder. */
    private static final java.util.regex.Pattern PLAIN_PREFIX_NAME = java.util.regex.Pattern
            .compile("--[A-Z0-9]+");

    /** The generic advice: no single quoted spelling exists for the list as written. */
    private static final String QUOTE_EACH = "quote each member as the text it stands for";

    private BareWordAdvice()
    {
    }


    /**
     * Runs {@code action} with {@code domain} as the domain a {@code --} member's quoted spelling
     * is resolved for (the rule's one scoped domain), or as it stands when {@code domain} is
     * {@code null}. The domain changes the advice's wording only, never what loads.
     *
     * @param domain
     *            the rule's one scoped domain, or {@code null}
     * @param action
     *            the load step
     */
    public static void inDomain(@Nullable String domain, Runnable action)
    {
        if (domain == null || domain.isBlank())
        {
            action.run();
            return;
        }
        ScopedValue.where(DOMAIN, domain).run(action);
    }


    /**
     * Whether {@code e} is a list literal holding a bare word
     * ({@link NameListBinding#isColumnName}).
     *
     * @param e
     *            the operand
     * @return {@code true} for a list literal with a bare member
     */
    public static boolean holdsBareWord(@Nullable Expr e)
    {
        if (!(e instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.LIST
                || !(lit.value() instanceof List<?> items))
        {
            return false;
        }
        for (Object item : items)
        {
            if (NameListBinding.isColumnName(item))
            {
                return true;
            }
        }
        return false;
    }


    /**
     * The quoted text a bare word stood for where text was read, or {@code null} when it has no
     * single one: a plain {@code AETERM} is {@code AETERM}; a {@code --} name is its resolved name
     * for the rule's one domain ({@link #inDomain}), else none; another wildcard marker none; a
     * dotted {@code DS.X} its own text.
     *
     * @param ref
     *            the bare word
     * @return the text, or {@code null}
     */
    public static @Nullable String quotedText(Expr.Ref ref)
    {
        String name = ref.name();
        if (name.contains("--"))
        {
            if (!DOMAIN.isBound())
            {
                return null;
            }
            String domain = DOMAIN.get();
            String variablePrefix = DatasetIdentity.variableWildcardPrefix(null, domain);
            Expr resolved = ExprPrefixResolver.resolve(ref,
                    variablePrefix == null ? domain : variablePrefix, domain);
            return resolved instanceof Expr.Ref r && !r.name().contains("--") ? r.name() : null;
        }
        if (ref.kind() == OperandKind.WILDCARD_COLUMN)
        {
            return null;
        }
        return name;
    }


    /**
     * The spelling of a list literal holding a bare word with every member written as its quoted
     * value, or {@code null} when there is none: no bare member, a bare member without a single
     * quoted text ({@link #quotedText}), or another member that is no quoted value (a number, a
     * {@code $}, a call) — the rewritten list would itself fail to load.
     *
     * @param e
     *            the operand
     * @return the quoted spelling, or {@code null}
     */
    public static @Nullable String quotedListSpelling(@Nullable Expr e)
    {
        return quotedListSpelling(e, null);
    }


    /**
     * {@link #quotedListSpelling(Expr)} with every member under the probe's fold ({@code upper} /
     * {@code lower}), or as written for {@code null}: a {@code lower(X)} probe compared with an
     * upper-case literal is itself a load error (CI-Q7), so the advice spells the folded text
     * (review J12: it named {@code ["A", "B"]} to a {@code lower(…)} probe).
     */
    private static @Nullable String quotedListSpelling(@Nullable Expr e, @Nullable String fold)
    {
        if (!holdsBareWord(e) || !(e instanceof Expr.Lit lit))
        {
            return null;
        }
        List<?> items = (List<?>) lit.value();
        List<String> members = new ArrayList<>(items.size());
        for (Object item : items)
        {
            String text = item instanceof Expr.Ref ref && NameListBinding.isColumnName(ref)
                    ? quotedText(ref)
                    : item instanceof Expr.Lit l && l.kind() == Expr.LitKind.STRING
                            ? (String) l.value()
                            : null;
            if (text == null)
            {
                return null;
            }
            String spelled = "upper".equals(fold) ? text.toUpperCase(java.util.Locale.ROOT)
                    : "lower".equals(fold) ? text.toLowerCase(java.util.Locale.ROOT) : text;
            members.add(ExpressionPrinter.print(new Expr.Lit(Expr.LitKind.STRING, spelled)));
        }
        return "[" + String.join(", ", members) + "]";
    }


    /**
     * What to do with a list holding a bare word: {@code "write ["A", "B"]"} when the list has a
     * quoted spelling, else the generic advice (with why a {@code --} member has none).
     *
     * @param e
     *            the list literal holding a bare word
     * @param prefix
     *            what precedes the spelling ({@code "keys="}, or {@code ""})
     * @return the advice
     */
    public static String quoteAdvice(Expr e, String prefix)
    {
        String quoted = quotedListSpelling(e);
        if (quoted != null)
        {
            return "write " + prefix + quoted;
        }
        return QUOTE_EACH + (holdsTemplate(e)
                ? " — a quoted value is never prefix-resolved or expanded, so a wildcard name"
                        + " (--X, *X, xx) is quoted as the full column name"
                : "");
    }


    /**
     * The refusal's advice for a list literal holding a bare word at a position that reads text —
     * {@code " — [A, B] is a list of column names, never text: to compare with the names as text
     * write ["A", "B"]"}, plus {@code values([A, B])} where a per-row list is read there and every
     * member is a bare word — or {@code ""} when no member is a bare word.
     *
     * @param e
     *            the operand
     * @param valuesAlternative
     *            whether the position reads a per-row list ({@code values(…)})
     * @return the advice, or {@code ""}
     */
    public static String listAdvice(@Nullable Expr e, boolean valuesAlternative)
    {
        return listAdvice(e, valuesAlternative, null);
    }


    /**
     * {@link #listAdvice(Expr, boolean)} for a membership whose probe is the fold {@code fold}
     * ({@code upper} / {@code lower}): the values alternative is folded too —
     * {@code upper(values([A, B]))} — since a fold probe against an unfolded side is a load error
     * ({@code PLAN-corej-case-insensitive-compare} CI-Q7; review r3 L1: an advice never names a
     * spelling that fails to load).
     *
     * @param e
     *            the list operand
     * @param valuesAlternative
     *            whether a per-row list is read there
     * @param fold
     *            the probe's fold, or {@code null}
     * @return the advice, or {@code ""}
     */
    public static String listAdvice(@Nullable Expr e, boolean valuesAlternative,
            @Nullable String fold)
    {
        if (!holdsBareWord(e))
        {
            return "";
        }
        Expr.Lit lit = (Expr.Lit) java.util.Objects.requireNonNull(e);
        boolean names = NameListBinding.isNameList(lit);
        String quoted = quotedListSpelling(lit, fold);
        return " — " + ExpressionPrinter.print(lit)
                + (names ? " is a list of column names" : " holds a column name") + ", never text: "
                + (quoted != null
                        ? "to compare with the " + (names ? "names" : "name") + " as text write "
                                + quoted
                        : quoteAdvice(lit, ""))
                + (valuesAlternative && names && valuesReadable(lit)
                        ? "; to read their values write "
                                + (fold == null ? "values(" + ExpressionPrinter.print(lit) + ")"
                                        : fold + "(values(" + ExpressionPrinter.print(lit) + "))")
                        : "");
    }


    /**
     * Whether {@code values(…)} takes every member of the name list — a plain column, a plain
     * {@code --} name, a dotted name without {@code --}; never another wildcard marker
     * ({@code *FL}) or a dotted {@code --} name ({@code SUPP--.QVAL}), which its {@code columns}
     * parameter refuses (review r3 L1: an advice never names a spelling that fails to load).
     */
    private static boolean valuesReadable(Expr.Lit names)
    {
        for (Object item : (List<?>) names.value())
        {
            Expr.Ref ref = (Expr.Ref) item;
            boolean readable = switch (ref.kind())
            {
            case COLUMN -> true;
            case DOTTED_REF -> !ref.name().contains("--");
            case WILDCARD_COLUMN -> PLAIN_PREFIX_NAME.matcher(ref.name()).matches();
            default -> false;
            };
            if (!readable)
            {
                return false;
            }
        }
        return true;
    }


    private static boolean holdsTemplate(Expr e)
    {
        if (!(e instanceof Expr.Lit lit) || !(lit.value() instanceof List<?> items))
        {
            return false;
        }
        for (Object item : items)
        {
            if (item instanceof Expr.Ref ref && NameListBinding.isColumnName(ref)
                    && ref.kind() != OperandKind.COLUMN && quotedText(ref) == null)
            {
                return true;
            }
        }
        return false;
    }
}
