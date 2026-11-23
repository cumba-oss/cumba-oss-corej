package net.cumba.corej.core.report;

import java.util.Map;
import net.cumba.corej.core.model.Rule;
import org.jspecify.annotations.Nullable;

/**
 * The message token resolver ({@code PLAN-bugfix-corej-rule-per-domain-copies} MD-12): a finding's
 * message says what the specialised Check read on the dataset in hand.
 *
 * <p>
 * A token is an identifier-shaped {@code --X} — {@code --}, an upper-case letter, then one to six
 * upper-case letters or digits ({@code --STAT}, {@code --TESTCD}) — standing alone: not preceded by
 * a letter, digit, underscore or hyphen (so {@code SUPP--}, {@code SQ--} and {@code AP--} are
 * dataset names, never tokens) and not followed by one, and not inside a double-quoted span (a
 * quoted {@code "--"} talks about the placeholder itself). A token is substituted <b>only</b> when
 * the rule's specialised Check read exactly that name at a name slot on this dataset
 * ({@code Rule.getNameSlotReads()}), with the name the Check resolved; every other token — one the
 * Check never reads, any token on a SUPP / SQ or relationship dataset (whose reads are empty), any
 * token of an unspecialised rule — stays exactly as written. Never a blanket replace.
 * </p>
 *
 * <p>
 * ⚑ <b>Only the COREJ families</b> ({@link #resolvesTokens}: a {@code Core.Id} starting
 * {@value #COREJ_ID_PREFIX}): the plan's scope is the COREJ families (MD-1), and a publisher rule
 * (CDISC / FDA / PMDA) reports its sheet row's message verbatim — {@code FDA-SD0002-A} keeps
 * <i>"--OBJ is not populated."</i> on every dataset (RV-P51T2a MED-1, coordinator call 2026-11-23;
 * memory <i>CDISC family: sheet rows only</i>).
 * </p>
 */
final class MessageTokens
{

    /** The id prefix of the COREJ families — the only rules whose message tokens resolve. */
    static final String COREJ_ID_PREFIX = "COREJ-";

    private static final int MIN_TAIL = 2;

    private static final int MAX_TAIL = 7;

    private MessageTokens()
    {
    }


    /**
     * The message a finding of {@code aRule} reports: its tokens resolved through the rule's
     * name-slot reads when the rule is of a COREJ family ({@link #resolvesTokens}), else the
     * declared text unchanged.
     *
     * @param aRule
     *            the specialised rule the finding came from
     * @param aMessage
     *            the message as the rule declares it, or {@code null}
     * @return the reported message — {@code aMessage} itself when nothing is substituted
     */
    static @Nullable String resolve(Rule aRule, @Nullable String aMessage)
    {
        return resolvesTokens(aRule.effectiveId()) ? resolve(aMessage, aRule.getNameSlotReads())
                : aMessage;
    }


    /**
     * Whether a rule's message tokens are resolved at all: only a COREJ family's
     * ({@code PLAN-bugfix-corej-rule-per-domain-copies} MD-1, MD-12).
     *
     * @param aRuleId
     *            the rule's {@code Core.Id}, or {@code null}
     * @return {@code true} for an id starting {@value #COREJ_ID_PREFIX}
     */
    static boolean resolvesTokens(@Nullable String aRuleId)
    {
        return aRuleId != null && aRuleId.startsWith(COREJ_ID_PREFIX);
    }


    /**
     * Whether {@code aMessage} is what {@link #resolve(String, Map)} makes of {@code aTemplate}
     * under SOME name-slot reads: the two agree character for character except that a token of the
     * template ({@code --X}, found exactly as {@code resolve} finds it) may stand in the message as
     * a resolved name — an identifier ending in {@code X}, longer than it, standing alone. The
     * {@code Issue_Summary} reads it to group a finding under the message its rule DECLARES
     * (RV-P51T2a MED-2: a {@code --} expansion firing on CM and MH stays one row).
     *
     * @param aTemplate
     *            a declared message
     * @param aMessage
     *            a reported message
     * @return {@code true} when the message is the template, resolved or not
     */
    static boolean resolvesTo(String aTemplate, String aMessage)
    {
        int n = aTemplate.length();
        int m = aMessage.length();
        boolean quoted = false;
        int i = 0;
        int j = 0;
        while (i < n)
        {
            char c = aTemplate.charAt(i);
            int end = tokenAt(aTemplate, i, quoted);
            if (end >= 0 && !aMessage.startsWith(aTemplate.substring(i, end), j))
            {
                int k = j;
                while (k < m && (isUpper(aMessage.charAt(k)) || isDigit(aMessage.charAt(k))))
                {
                    k++;
                }
                String tail = aTemplate.substring(i + 2, end);
                if (k - j <= tail.length() || (k < m && isWordChar(aMessage.charAt(k)))
                        || !aMessage.startsWith(tail, k - tail.length()))
                {
                    return false;
                }
                i = end;
                j = k;
                continue;
            }
            if (j >= m || aMessage.charAt(j) != c)
            {
                return false;
            }
            if (c == '"')
            {
                quoted = !quoted;
            }
            i++;
            j++;
        }
        return j == m;
    }


    /**
     * The message with its tokens resolved.
     *
     * @param aMessage
     *            the message as the rule declares it, or {@code null}
     * @param aReads
     *            the specialised Check's name-slot reads, template → concrete
     * @return the resolved message — {@code aMessage} itself when nothing is substituted
     */
    static @Nullable String resolve(@Nullable String aMessage, Map<String, String> aReads)
    {
        if (aMessage == null || aReads.isEmpty() || aMessage.indexOf("--") < 0)
        {
            return aMessage;
        }
        StringBuilder out = null;
        boolean quoted = false;
        int copied = 0;
        int n = aMessage.length();
        int i = 0;
        while (i < n)
        {
            char c = aMessage.charAt(i);
            if (c == '"')
            {
                quoted = !quoted;
                i++;
                continue;
            }
            int end = tokenAt(aMessage, i, quoted);
            if (end < 0)
            {
                i++;
                continue;
            }
            String concrete = aReads.get(aMessage.substring(i, end));
            if (concrete != null)
            {
                if (out == null)
                {
                    out = new StringBuilder(n + 8);
                }
                out.append(aMessage, copied, i).append(concrete);
                copied = end;
            }
            i = end;
        }
        if (out == null)
        {
            return aMessage;
        }
        return out.append(aMessage, copied, n).toString();
    }


    /**
     * The end (exclusive) of the token starting at {@code aAt}, or {@code -1} when none starts
     * there: outside a quoted span, {@code --} not glued to a preceding word character or hyphen (a
     * {@code ---X} is no token, as the P0-B classifier reads it — RV-P51T2a NIT), then an
     * identifier tail ({@link #tokenEnd}).
     */
    private static int tokenAt(String aText, int aAt, boolean aQuoted)
    {
        if (aQuoted || aText.charAt(aAt) != '-' || aAt + 1 >= aText.length()
                || aText.charAt(aAt + 1) != '-'
                || (aAt > 0 && (isWordChar(aText.charAt(aAt - 1)) || aText.charAt(aAt - 1) == '-')))
        {
            return -1;
        }
        return tokenEnd(aText, aAt + 2);
    }


    /**
     * The end (exclusive) of the identifier tail starting at {@code aFrom} — an upper-case letter,
     * then upper-case letters or digits, {@value #MIN_TAIL} to {@value #MAX_TAIL} characters in
     * all, followed by no word character — or {@code -1} when there is none.
     */
    private static int tokenEnd(String aText, int aFrom)
    {
        int n = aText.length();
        if (aFrom >= n || !isUpper(aText.charAt(aFrom)))
        {
            return -1;
        }
        int end = aFrom + 1;
        while (end < n && (isUpper(aText.charAt(end)) || isDigit(aText.charAt(end))))
        {
            end++;
        }
        int length = end - aFrom;
        if (length < MIN_TAIL || length > MAX_TAIL || (end < n && isWordChar(aText.charAt(end))))
        {
            return -1;
        }
        return end;
    }


    private static boolean isUpper(char c)
    {
        return c >= 'A' && c <= 'Z';
    }


    private static boolean isDigit(char c)
    {
        return c >= '0' && c <= '9';
    }


    private static boolean isWordChar(char c)
    {
        return Character.isLetterOrDigit(c) || c == '_';
    }
}
