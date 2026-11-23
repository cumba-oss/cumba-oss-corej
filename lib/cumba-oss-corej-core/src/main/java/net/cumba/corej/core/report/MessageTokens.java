package net.cumba.corej.core.report;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The message token resolver ({@code PLAN-bugfix-corej-rule-per-domain-copies} MD-12): a finding's
 * message says what the specialised Check read on the dataset in hand.
 *
 * <p>
 * A token is an identifier-shaped {@code --X} — {@code --}, an upper-case letter, then one to six
 * upper-case letters or digits ({@code --STAT}, {@code --TESTCD}) — standing alone: not preceded by
 * a letter, digit or underscore (so {@code SUPP--}, {@code SQ--} and {@code AP--} are dataset
 * names, never tokens) and not followed by one, and not inside a double-quoted span (a quoted
 * {@code "--"} talks about the placeholder itself). A token is substituted <b>only</b> when the
 * rule's specialised Check read exactly that name at a name slot on this dataset
 * ({@code Rule.getNameSlotReads()}), with the name the Check resolved; every other token — one the
 * Check never reads, any token on a SUPP / SQ or relationship dataset (whose reads are empty), any
 * token of an unspecialised rule — stays exactly as written. Never a blanket replace.
 * </p>
 */
final class MessageTokens
{

    private static final int MIN_TAIL = 2;

    private static final int MAX_TAIL = 7;

    private MessageTokens()
    {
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
            int end = quoted || c != '-' || i + 1 >= n || aMessage.charAt(i + 1) != '-'
                    || (i > 0 && isWordChar(aMessage.charAt(i - 1))) ? -1
                            : tokenEnd(aMessage, i + 2);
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
