package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.concurrent.atomic.AtomicReference;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import org.junit.jupiter.api.Test;

/**
 * {@link BareWordAdvice}'s texts (Pack CJ-2 W4): the advice for a list literal holding a bare word
 * says whether the list IS a name list or merely holds a name, in both of its clauses, and a
 * {@code --} member's quoted spelling is its name resolved for the rule's one domain — the domain's
 * own variable prefix, which for a {@code SUPP--} domain is none.
 */
class BareWordAdviceTest
{

    private static Expr.Lit list(String aText)
    {
        return (Expr.Lit) CheckExpressionParser.parse(aText);
    }


    private static Expr.Ref ref(String aText)
    {
        return (Expr.Ref) CheckExpressionParser.parse(aText);
    }


    private static String quotedIn(String aDomain, Expr.Ref aRef)
    {
        AtomicReference<String> out = new AtomicReference<>();
        BareWordAdvice.inDomain(aDomain, () -> out.set(BareWordAdvice.quotedText(aRef)));
        return out.get();
    }


    @Test
    void aNameListAndAListHoldingANameAreAdvisedApart()
    {
        assertEquals(
                " — [A, B] is a list of column names, never text: to compare with the names"
                        + " as text write [\"A\", \"B\"]",
                BareWordAdvice.listAdvice(list("[A, B]"), false));
        assertEquals(
                " — [A, \"b\"] holds a column name, never text: to compare with the name as"
                        + " text write [\"A\", \"b\"]",
                BareWordAdvice.listAdvice(list("[A, \"b\"]"), false));
        assertEquals("", BareWordAdvice.listAdvice(list("[\"a\", \"b\"]"), false),
                "no bare member, no advice");
    }


    /**
     * Review J12: under a fold probe the quoted spelling is the FOLDED text — {@code lower(X) in
     * ["A", "B"]} is itself a load error (CI-Q7: the probe never matches an upper-case literal), so
     * the advice names {@code ["a", "b"]}, and {@code ["A", "B"]} under {@code upper(…)}.
     * Red-first: at {@code ad2ddcaf} the lower probe was advised {@code ["A", "B"]}.
     */
    @Test
    void aFoldProbesQuotedSpellingIsFolded()
    {
        assertEquals(
                " — [A, B] is a list of column names, never text: to compare with the names"
                        + " as text write [\"a\", \"b\"]; to read their values write"
                        + " lower(values([A, B]))",
                BareWordAdvice.listAdvice(list("[A, B]"), true, "lower"));
        assertEquals(
                " — [A, B] is a list of column names, never text: to compare with the names"
                        + " as text write [\"A\", \"B\"]; to read their values write"
                        + " upper(values([A, B]))",
                BareWordAdvice.listAdvice(list("[A, B]"), true, "upper"));
    }


    /**
     * {@code quoteAdvice} without a quoted spelling (Pack CJ-2 W5, the BOOLRET survivors of
     * {@code holdsTemplate}): only a list holding a wildcard name with no single spelling earns the
     * wildcard sentence; a list whose other member is a call, and an operand that is no list, get
     * the bare advice.
     */
    @Test
    void theWildcardSentenceIsAddedOnlyForAListHoldingATemplate()
    {
        String bare = "quote each member as the text it stands for";
        assertEquals(
                bare + " — a quoted value is never prefix-resolved or expanded, so a wildcard"
                        + " name (--X, *X, xx) is quoted as the full column name",
                BareWordAdvice.quoteAdvice(list("[--TERM, \"x\"]"), ""));
        assertEquals(bare, BareWordAdvice.quoteAdvice(list("[A, upper(B)]"), ""),
                "a call has no quoted spelling, but no member is a template");
        assertEquals(bare, BareWordAdvice.quoteAdvice(ref("A"), "keys="), "no list, no template");
    }


    @Test
    void aDomainPrefixMemberIsQuotedAsItsNameInTheRulesDomain()
    {
        Expr.Ref term = ref("--TERM");
        assertEquals("AETERM", quotedIn("AE", term));
        // a SUPP-- domain's variables carry no domain prefix: the domain itself is not one
        assertEquals("TERM", quotedIn("SUPPAE", term));
        assertNull(BareWordAdvice.quotedText(term), "no rule domain, no single spelling");
        assertEquals("AETERM", BareWordAdvice.quotedText(ref("AETERM")));
    }
}
