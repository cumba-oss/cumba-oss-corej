package net.cumba.corej.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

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

            **Values** `Error`, `Warning` or `Info`, in any case.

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
        assertEquals(List.of("Values", "Example"), List.copyOf(e.sections().keySet()));
        assertEquals("`Error`, `Warning` or `Info`, in any case.", e.sections().get("Values"));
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
}
