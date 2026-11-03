package net.cumba.corej.core.metadata;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.cumba.cdisc.metadata.store.standards.LibraryTemplates;
import org.jspecify.annotations.Nullable;

/**
 * {@code matches_label_template} — how a data label is judged against a resolved label template (D6
 * (b), D7, D11, D13 of {@code PLAN-library-template-label-resolution}): the rule function's
 * semantics, and so the rule engine's. Which published variable a column is, and the template it
 * carries ({@code label_template("LIBRARY")}), is the store's answer ({@link LibraryTemplates},
 * moved to the store's standards API, PLAN-metadata-store-split P4, MS-Q9 (5)); this class reads
 * the template in the grammar that answer is written in ({@value LibraryTemplates#ANY_TEXT},
 * {@code {…}}).
 */
public final class LabelTemplateMatch
{

    private LabelTemplateMatch()
    {
    }


    /**
     * {@code matches_label_template(label, template)} — D6 (b): whether a data label conforms to a
     * resolved label template, the IG's own rule read as a grammar (ADaMIG §3, the same in 1.1 and
     * 1.3):
     * <ul>
     * <li><b>{@code {phrase}}</b> — <i>"labels containing a word or phrase in brackets should be
     * replaced by the producer with appropriate text that contains the bracketed word or phrase
     * somewhere in the text"</i>: every brace phrase must occur in the label; the label is
     * otherwise free. A template with a phrase is judged by this clause alone.</li>
     * <li><b>{@code ...}</b> — any text, including none (D11: the IG's ellipsis, and the
     * descriptive tail a {@code y}/{@code zz} name is allowed, D8); the whitespace beside it is
     * optional, so {@code Analysis Category 1 ...} accepts {@code Analysis Category 1}. ⚠ <b>Where
     * the fixed text beside it ends (or starts) with a letter or digit, the free text is either
     * empty or separated from it by a non-alphanumeric character</b> (T2 review M1/L5): text glued
     * to the fixed text is not free text, it changes the word or the index the fixed text ends in —
     * {@code Analysis Value Category 12} is {@code AVALCAT12}'s label, not {@code AVALCAT1}'s with
     * a tail. The IG's own wording supports exactly this reading: descriptive text is allowed <i>at
     * the end</i> of the label — after it, not inside its last word. Any non-alphanumeric character
     * is a boundary ({@code Analysis Flag 01, Primary}), because the IG prescribes no separator; an
     * inner {@code ...} between two alphanumerics needs one on each side, and the empty free text
     * there collapses them into one ({@code Pooled Site Group Code}).</li>
     * <li><b>fixed text</b> — exactly, letter case included, as the exact-label rules compare.</li>
     * <li><b>{@code Imput.} ≡ {@code Imputation}</b> on both sides (D7): the one abbreviation the
     * IG itself publishes (24 labels; metadata issue {@code #97}). No other.</li>
     * </ul>
     * A missing operand is the caller's business: {@code Primitives.matchesLabelTemplate} answers
     * {@code false} for a genuine missing on either side, as {@code contains} does (D13 / R2-20).
     *
     * @param aLabel
     *            the data label
     * @param aTemplate
     *            the resolved template, as {@code label_template("LIBRARY")} serves it
     * @return whether the label conforms
     */
    public static boolean matches(String aLabel, String aTemplate)
    {
        return matcher(aTemplate).test(aLabel);
    }


    /**
     * {@link #matches} with the template compiled once: the predicate a caller applies to many
     * labels of one template (a column's rows).
     *
     * @param aTemplate
     *            the resolved template
     * @return whether a label conforms to it
     */
    public static Predicate<String> matcher(String aTemplate)
    {
        String template = normaliseImputation(aTemplate);
        List<String> phrases = bracePhrases(template);
        if (!phrases.isEmpty())
        {
            return label ->
            {
                String normalised = normaliseImputation(label);
                return phrases.stream().allMatch(normalised::contains);
            };
        }
        Pattern regex = fixedTextRegex(template);
        return label -> regex.matcher(normaliseImputation(label)).matches();
    }

    /**
     * A one-entry memo of {@link #matcher}: the last template and its compiled predicate. Made for
     * a scan over one column, whose template is the same on every row (T2 review M2: the matcher
     * compiled its regex once per ROW). Not thread-safe — one per scan.
     */
    public static final class TemplateMatcher
    {

        private @Nullable String lastTemplate;

        // null until the first matches() call compiles one (CJ-2 C124: a placeholder lambda
        // that could never be invoked stood here)
        private @Nullable Predicate<String> lastMatcher;

        /**
         * As {@link LabelTemplateMatch#matches}.
         *
         * @param aLabel
         *            the data label
         * @param aTemplate
         *            the resolved template
         * @return whether the label conforms
         */
        public boolean matches(String aLabel, String aTemplate)
        {
            Predicate<String> current = lastMatcher;
            if (current == null || !aTemplate.equals(lastTemplate))
            {
                current = matcher(aTemplate);
                lastMatcher = current;
                lastTemplate = aTemplate;
            }
            return current.test(aLabel);
        }
    }

    private static final Pattern BRACE_PHRASE = Pattern.compile("\\{([^}]*)\\}");

    private static final String IMPUT_ABBREVIATION = "Imput.";

    private static final String IMPUTATION = "Imputation";

    static String normaliseImputation(String aText)
    {
        return aText.replace(IMPUT_ABBREVIATION, IMPUTATION);
    }


    static List<String> bracePhrases(String aTemplate)
    {
        List<String> out = new ArrayList<>();
        Matcher m = BRACE_PHRASE.matcher(aTemplate);
        while (m.find())
        {
            String phrase = m.group(1).strip();
            if (!phrase.isEmpty())
            {
                out.add(phrase);
            }
        }
        return out;
    }


    /**
     * The template's fixed text as an anchored regex: each {@code ...} becomes free text (see
     * {@link #freeText}) with the whitespace beside it optional, everything else is quoted.
     */
    static Pattern fixedTextRegex(String aTemplate)
    {
        String[] fixed = aTemplate.split(Pattern.quote(LibraryTemplates.ANY_TEXT), -1);
        StringBuilder regex = new StringBuilder("^");
        String previous = "";
        for (int i = 0; i < fixed.length; i++)
        {
            String part = fixed[i];
            if (i > 0)
            {
                part = part.stripLeading();
            }
            if (i < fixed.length - 1)
            {
                part = part.stripTrailing();
            }
            if (i > 0)
            {
                regex.append(freeText(previous, part));
            }
            if (!part.isEmpty())
            {
                regex.append(Pattern.quote(part));
            }
            previous = part;
        }
        return Pattern.compile(regex.append('$').toString(), Pattern.DOTALL);
    }


    /**
     * The regex of one {@code ...} between the fixed text {@code aBefore} and {@code aAfter} (each
     * stripped of the whitespace beside the ellipsis): any text — but where a side ends (or starts)
     * with a letter or digit, the free text is empty or begins (ends) with a non-alphanumeric
     * character, and between two such sides it is a non-empty run bounded so on both ends.
     */
    private static String freeText(String aBefore, String aAfter)
    {
        boolean left = !aBefore.isEmpty() && isAsciiAlnum(aBefore.charAt(aBefore.length() - 1));
        boolean right = !aAfter.isEmpty() && isAsciiAlnum(aAfter.charAt(0));
        if (left && right)
        {
            return "[^\\p{Alnum}](?:.*[^\\p{Alnum}])?";
        }
        if (left)
        {
            return "(?:[^\\p{Alnum}].*)?";
        }
        if (right)
        {
            return "(?:.*[^\\p{Alnum}])?";
        }
        return ".*";
    }


    /** {@code \p{Alnum}}'s character set: ASCII letters and digits. */
    private static boolean isAsciiAlnum(char aChar)
    {
        return aChar < 128 && Character.isLetterOrDigit(aChar);
    }
}
