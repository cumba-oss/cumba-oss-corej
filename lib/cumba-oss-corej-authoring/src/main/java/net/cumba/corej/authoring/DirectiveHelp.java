package net.cumba.corej.authoring;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Scenario-directive help, read from the rule guide's directive reference
 * ({@code rule-guide/reference/scenario-directives.md} in the corpus repository): one {@link Entry}
 * per {@code ### #name} section — the syntax line, the summary paragraph and the named sub-sections
 * — so the rule editor's completion and tooltips for a {@code .cdt} scenario say what the guide
 * says ({@code PLAN-feature-rule-editor-extras} C1, after {@link FunctionHelp} and owner RE-Q7).
 * The directive <em>names</em> come from the engine ({@code RuleTestCdt.DIRECTIVES} and
 * {@code RuleTestCdt.SHEBANG}); the corpus's {@code ScenarioDirectiveReferenceTest} holds the
 * page's headings to them.
 *
 * <p>
 * The parse is deliberately plain, as {@link FunctionHelp}'s: a {@code ### #name} heading opens an
 * entry (a {@code ## } heading or a thematic break closes it, so a page footer joins no entry); the
 * first line that is a single code span is the syntax; the first paragraph after it is the summary;
 * a paragraph starting with {@code **Title**}, a title of {@link #TITLES}, opens a named
 * sub-section. A fenced code block is never read as a heading, a syntax line, a summary or a title;
 * inside a sub-section it is kept as its text. A heading given twice is refused
 * ({@link IllegalArgumentException}): the second would silently replace the first.
 * </p>
 */
public final class DirectiveHelp
{

    /**
     * One directive's help.
     *
     * @param name
     *            the section heading, with its {@code #}: {@code #test}, {@code #!RuleTest}
     * @param syntax
     *            the syntax line's code span, e.g. {@code #runLevel <LEVEL>}; empty when the
     *            section has none
     * @param summary
     *            the first paragraph after the syntax line, as one line
     * @param sections
     *            the named sub-sections in order, each the markdown text that follows its title
     */
    public record Entry(String name, String syntax, String summary, Map<String, String> sections)
    {

        public Entry
        {
            sections = Collections.unmodifiableMap(new LinkedHashMap<>(sections));
        }
    }

    private static final Pattern HEADING = Pattern.compile("^### (#\\S+)\\s*$");

    private static final Pattern SYNTAX = Pattern.compile("^`([^`]+)`$");

    private static final Pattern SUBSECTION = Pattern.compile("^\\*\\*([^*]+)\\*\\*\\s*(.*)$");

    /**
     * The sub-section titles the page uses. A {@code **Title**} opens a sub-section only at the
     * start of a paragraph and only from this set: a wrapped line that happens to start with bold
     * text ({@code **exactly**}) stays text (RV-O12-M-A M2).
     */
    public static final Set<String> TITLES = Set.of("Constraints", "Example", "Kinds");

    /** A Markdown thematic break ({@code ---}, {@code ***}, {@code ___}): it closes an entry. */
    private static final Pattern THEMATIC_BREAK = Pattern
            .compile("^ {0,3}([-*_])(?:\\s*\\1){2,}\\s*$");

    private final Map<String, Entry> entries;

    private DirectiveHelp(Map<String, Entry> aEntries)
    {
        entries = Collections.unmodifiableMap(new LinkedHashMap<>(aEntries));
    }


    /**
     * Parse the directive reference.
     *
     * @param aMarkdown
     *            the page's text
     * @return the help
     * @throws IllegalArgumentException
     *             when the page has two sections of one directive
     */
    public static DirectiveHelp parse(String aMarkdown)
    {
        Map<String, Entry> entries = new LinkedHashMap<>();
        String current = null;
        List<String> body = new ArrayList<>();
        boolean inFence = false;
        for (String line : aMarkdown.split("\\R", -1))
        {
            if (line.strip().startsWith("```"))
            {
                inFence = !inFence;
            }
            Matcher h = HEADING.matcher(line);
            boolean closes = !inFence && (h.matches() || line.startsWith("## ")
                    || THEMATIC_BREAK.matcher(line).matches());
            if (closes)
            {
                if (current != null)
                {
                    entries.put(current, build(current, body));
                }
                current = h.matches() ? h.group(1) : null;
                if (current != null && entries.containsKey(current))
                {
                    throw new IllegalArgumentException("the directive reference has two sections "
                            + current + ": the second would silently replace the first");
                }
                body = new ArrayList<>();
            }
            else
            {
                body.add(line);
            }
        }
        if (current != null)
        {
            entries.put(current, build(current, body));
        }
        return new DirectiveHelp(entries);
    }


    private static Entry build(String aName, List<String> aBody)
    {
        String syntax = "";
        StringBuilder summary = new StringBuilder();
        Map<String, String> sections = new LinkedHashMap<>();
        String currentSection = null;
        StringBuilder sectionText = new StringBuilder();
        boolean summaryDone = false;
        boolean inFence = false;
        boolean paragraphStart = true;
        for (String line : aBody)
        {
            String stripped = line.strip();
            boolean fenceLine = stripped.startsWith("```");
            if (fenceLine || inFence)
            {
                // a code block is never a syntax line, a summary or a sub-section title
                inFence = fenceLine != inFence;
                if (currentSection != null)
                {
                    sectionText.append('\n').append(line);
                }
                else
                {
                    summaryDone = summaryDone || !summary.isEmpty();
                }
                paragraphStart = false;
                continue;
            }
            boolean atParagraphStart = paragraphStart;
            paragraphStart = stripped.isEmpty();
            if (syntax.isEmpty() && summary.isEmpty() && currentSection == null)
            {
                Matcher syn = SYNTAX.matcher(stripped);
                if (syn.matches())
                {
                    syntax = syn.group(1).strip();
                    continue;
                }
            }
            Matcher sub = SUBSECTION.matcher(stripped);
            if (atParagraphStart && sub.matches() && TITLES.contains(sub.group(1).strip()))
            {
                if (currentSection != null)
                {
                    sections.put(currentSection, sectionText.toString().strip());
                }
                currentSection = sub.group(1).strip();
                sectionText = new StringBuilder(sub.group(2).strip());
                summaryDone = true;
            }
            else if (currentSection != null)
            {
                sectionText.append('\n').append(line);
            }
            else if (!summaryDone)
            {
                if (stripped.isEmpty())
                {
                    summaryDone = !summary.isEmpty();
                }
                else
                {
                    if (!summary.isEmpty())
                    {
                        summary.append(' ');
                    }
                    summary.append(stripped);
                }
            }
        }
        if (currentSection != null)
        {
            sections.put(currentSection, sectionText.toString().strip());
        }
        return new Entry(aName, syntax, summary.toString(), sections);
    }


    /**
     * The entry of a directive, or {@code null} when the guide has no section for it.
     *
     * @param aName
     *            the directive with or without its {@code #} ({@code test}, {@code #test}); the
     *            shebang as {@code #!RuleTest}
     * @return the entry, or {@code null}
     */
    public @Nullable Entry entry(String aName)
    {
        return entries.get(aName.startsWith("#") ? aName : "#" + aName);
    }


    /**
     * Every entry, in page order, keyed by its heading.
     *
     * @return the entries
     */
    public Map<String, Entry> entries()
    {
        return entries;
    }
}
