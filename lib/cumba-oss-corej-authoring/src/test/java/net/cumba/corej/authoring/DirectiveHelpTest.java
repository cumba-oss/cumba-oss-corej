package net.cumba.corej.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import net.cumba.corej.authoring.DirectiveHelp.Entry;
import org.junit.jupiter.api.Test;

/** {@link DirectiveHelp}: the rule guide's directive reference read section by section. */
class DirectiveHelpTest
{

    private static final String PAGE = """
            # Scenario directives

            ## How to read this page

            Every directive starts a line with `#` and its keyword.

            ### #first

            ## The file

            ### #!RuleTest

            `#!RuleTest`

            The first non-empty line of every scenario.

            ### #runLevel

            `#runLevel <LEVEL>`

            Sets the run's severity threshold —
            the weakest check level the scenario evaluates.

            A second paragraph that is not the summary.

            **Constraints** `Error`, `Warning` or `Info`, in any case.

            **Example**

            ```
            #runLevel Info
            **not a title**
            ## not a heading
            ```

            ### #note

            No syntax line here, only a summary.

            ```
            #note "a"
            ```

            ## Other
            """;

    @Test
    void anEntryHasItsSyntaxSummaryAndSections()
    {
        Entry e = DirectiveHelp.parse(PAGE).entry("#runLevel");
        assertNotNull(e);
        assertEquals("#runLevel", e.name());
        assertEquals("#runLevel <LEVEL>", e.syntax());
        assertEquals("Sets the run's severity threshold — the weakest check level the scenario"
                + " evaluates.", e.summary());
        assertEquals(List.of("Constraints", "Example"), List.copyOf(e.sections().keySet()));
        assertEquals("`Error`, `Warning` or `Info`, in any case.", e.sections().get("Constraints"));
        assertEquals("```\n#runLevel Info\n**not a title**\n## not a heading\n```",
                e.sections().get("Example"), "a fence is kept whole inside a sub-section");
    }


    @Test
    void theNameIsFoundWithOrWithoutItsHash()
    {
        DirectiveHelp help = DirectiveHelp.parse(PAGE);
        assertSame(help.entry("#runLevel"), help.entry("runLevel"));
        assertNotNull(help.entry("#!RuleTest"));
        assertEquals("#!RuleTest", help.entry("#!RuleTest").syntax());
        assertNull(help.entry("#test"), "no section, no entry");
    }


    @Test
    void theEntriesAreTheDirectiveSectionsInPageOrder()
    {
        Map<String, Entry> entries = DirectiveHelp.parse(PAGE).entries();
        assertEquals(List.of("#first", "#!RuleTest", "#runLevel", "#note"),
                List.copyOf(entries.keySet()));
    }


    @Test
    void aSectionWithoutASyntaxLineStillHasItsSummary()
    {
        Entry note = DirectiveHelp.parse(PAGE).entry("note");
        assertNotNull(note);
        assertEquals("", note.syntax());
        assertEquals("No syntax line here, only a summary.", note.summary());
        assertEquals(Map.of(), note.sections(), "a fence outside a sub-section is dropped");
    }


    @Test
    void aPageWithoutSectionsHasNoEntries()
    {
        assertEquals(Map.of(), DirectiveHelp.parse("# Title\n\nText only.\n").entries());
        assertEquals(Map.of(), DirectiveHelp.parse("").entries());
    }


    /**
     * RV-O12-M-A M2: a wrapped summary line that starts with bold text is text, not a sub-section;
     * a title opens one only at a paragraph start and only from {@code DirectiveHelp.TITLES}.
     */
    @Test
    void aSubSectionOpensOnlyAtAParagraphStartFromTheKnownTitles()
    {
        Entry e = DirectiveHelp.parse("""
                ### #expectViolationAt

                `#expectViolationAt [row=<N>]`

                Pins one place the rule fires; the fired places must be
                **exactly** the declared ones.

                **Notes** not a known title: this paragraph is dropped, not a section.

                **Constraints** Requires `expect=violation`.
                **Example** inside the paragraph: stays Constraints text.
                """).entry("#expectViolationAt");
        assertNotNull(e);
        assertEquals("Pins one place the rule fires; the fired places must be **exactly** the"
                + " declared ones.", e.summary());
        assertEquals(List.of("Constraints"), List.copyOf(e.sections().keySet()));
        assertEquals("Requires `expect=violation`.\n**Example** inside the paragraph: stays"
                + " Constraints text.", e.sections().get("Constraints"));
    }


    /** RV-O12-M-A L1: a thematic break closes the entry, so a page footer joins no section. */
    @Test
    void aThematicBreakClosesTheEntry()
    {
        Entry e = DirectiveHelp.parse("""
                ### #runLevel

                `#runLevel <LEVEL>`

                The threshold.

                **Example**

                ```
                #runLevel Info
                ---
                ```

                ---

                **Back to:** the scenarios page.
                """).entry("runLevel");
        assertNotNull(e);
        assertEquals("```\n#runLevel Info\n---\n```", e.sections().get("Example"),
                "a --- inside a fence is no break; the footer after the real one is dropped");
    }


    /** RV-O12-M-A L4: a heading given twice is refused rather than silently replaced. */
    @Test
    void aRepeatedHeadingIsRefused()
    {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> DirectiveHelp.parse("### #test\n\nOne.\n\n### #note\n\n### #test\n\nTwo.\n"));
        assertEquals("the directive reference has two sections #test: the second would silently"
                + " replace the first", e.getMessage());
    }


    /**
     * A fence is opaque: a known title inside it, even at a paragraph start within the fence, opens
     * no sub-section.
     */
    @Test
    void aTitleInsideAFenceOpensNoSubSection()
    {
        Entry e = DirectiveHelp.parse("""
                ### #x

                `#x`

                The summary.

                **Example**

                ```
                #x one

                **Constraints** inside the fence
                ```
                """).entry("x");
        assertNotNull(e);
        assertEquals(List.of("Example"), List.copyOf(e.sections().keySet()));
        assertEquals("```\n#x one\n\n**Constraints** inside the fence\n```",
                e.sections().get("Example"));
    }


    /**
     * Outside a sub-section a fence ends a summary that precedes it, but not one that has not
     * started: the summary is the first paragraph of text, never code.
     */
    @Test
    void aFenceEndsTheSummaryOnlyOnceItHasStarted()
    {
        Entry after = DirectiveHelp.parse("""
                ### #x

                The summary.
                ```
                code
                ```
                More text.
                """).entry("x");
        assertNotNull(after);
        assertEquals("The summary.", after.summary());
        Entry before = DirectiveHelp.parse("""
                ### #x

                ```
                code
                ```
                The summary.
                """).entry("x");
        assertNotNull(before);
        assertEquals("The summary.", before.summary());
        assertEquals(Map.of(), before.sections());
    }
}
