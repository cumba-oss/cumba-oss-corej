package net.cumba.corej.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.cumba.corej.authoring.RuleDiagnostic.Severity;
import net.cumba.corej.core.model.StandardRef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@link RuleTemplates}: the general template of a new rule (every field named, only the id and the
 * family's organization filled), the family grammars, and the strip of the fields left empty
 * ({@code PLAN-feature-rule-editor-add-rule-action} section 6, test 1). That the template names
 * exactly the schema's fields is the corpus's {@code RuleTemplateSchemaTest}: the schema lives
 * there.
 */
class RuleTemplatesTest
{

    /**
     * A corpus licence of no real corpus: the template's header is the corpus's input
     * (PLAN-feature-rule-editor-packaging PK-C2), never a text of this jar.
     */
    static final CorpusLicenseText LICENSE = new CorpusLicenseText("Copyright (C) 2030 Example",
            "MIT");

    /** {@link #LICENSE}'s rule-file header. */
    static final String HEADER = "# Copyright (C) 2030 Example\n# SPDX-License-Identifier: MIT\n";

    /** One fixture id per family (row 2 of the plan). */
    static final List<String> FIXTURE_IDS = List.of("COREJ-SDTM-0001", "CDISC-CG0001", "FDA-SD0001",
            "PMDA-AD0001", "DRAFT-000001");

    /**
     * The diagnostics an unfilled template raises, as {@code code @ path}, sorted (measured
     * 2026-11-24, FX-TPL): the per-field load errors of the empty fields, and Sensitivity has no
     * Check to be derived from. The leg's empty per-version {@code Scope} is absent, as every empty
     * template field, so it raises nothing and hides nothing (RV-SYNC3 item 5: before, its shape
     * problem stopped the assembly in front of these six {@code LOAD_ERROR}s).
     * {@link RuleTemplates#strip} removes the empty leaves before use.
     */
    static final List<String> UNFILLED_DIAGNOSTICS = List.of("LOAD_ERROR @ -", "LOAD_ERROR @ -",
            "LOAD_ERROR @ /Check", "LOAD_ERROR @ /Expansion", "LOAD_ERROR @ /Match_Datasets",
            "LOAD_ERROR @ /Supp_Keys", "SENSITIVITY_UNDERIVABLE @ /Sensitivity");

    /** The leaves of the check template under rule R (92 since the per-version leg Scope). */
    static final int LEAVES = 92;

    @Test
    void theTemplateParsesAndOnlyTheIdAndTheOrganizationAreFilled() throws Exception
    {
        for (String id : FIXTURE_IDS)
        {
            String check = RuleTemplates.general(id, LICENSE);
            assertTrue(check.startsWith(HEADER), id);
            JsonNode tree = AuthoredRuleAssembler.readYamlTree(check);
            Map<String, String> filled = new TreeMap<>();
            List<String> empty = new ArrayList<>();
            leaves(tree, "", filled, empty);
            Map<String, String> expected = new TreeMap<>();
            expected.put("Core.Id", id);
            if (!id.startsWith("DRAFT-"))
            {
                expected.put("Standards[].Organization", RuleFamily.of(id));
            }
            assertEquals(expected, filled, id);
            assertEquals(LEAVES, empty.size() + filled.size(), id + ": " + empty);
            assertTrue(empty.contains("Check.expression") && empty.contains("Check.ERROR.Message")
                    && empty.contains("Standards[].Standards[].References[].Rule_Identifier.Id")
                    && empty.contains("Supp_Keys[].left") && empty.contains("Source_Proposed"), id);
            // the per-version leg Scope the check schema declares (P51 A1.1), a leaf: its content
            // is the rule Scope's, written only where a version's reach differs
            assertTrue(empty.contains("Standards[].Standards[].Scope"), id + ": " + empty);

            String docs = RuleTemplates.generalDocs(id, LICENSE);
            JsonNode doc = AuthoredRuleAssembler.readYamlTree(docs);
            assertTrue(docs.startsWith(HEADER), id);
            assertEquals(id, doc.path("Core").asText());
            assertTrue(doc.has("Citations") && doc.get("Citations").isNull(), id);
            assertEquals(List.of("Core", "Citations"), names(doc));
        }
    }


    @Test
    void theTemplateIsWrittenInTheCorpusBlockStyle()
    {
        String check = RuleTemplates.general("COREJ-SDTM-0001", LICENSE);
        String body = check.substring(HEADER.length());
        assertTrue(body.startsWith(
                "Core:\n  Id: \"COREJ-SDTM-0001\"\n  Status:\n  Version:\n" + "Description:\n"),
                body);
        // sequences at their key's column, as the corpus writes them
        assertTrue(body.contains("Standards:\n- Organization: \"COREJ\"\n  Standards:\n"
                + "  - Name:\n    Version:\n    Scope:\n    Substandard:\n    References:\n"
                + "    - Origin:\n      Version:\n      Rule_Identifier:\n        Id:\n"
                + "        Version:\n      Citations:\n"), body);
        assertTrue(body.endsWith("      Citations:\n"), body);
        assertTrue(body.lines().noneMatch(l -> l.strip().startsWith("#")), "no comments");
        assertEquals("Organization:",
                RuleTemplates.general("DRAFT-000001", LICENSE).lines()
                        .filter(l -> l.contains("Organization")).findFirst().orElseThrow().strip()
                        .substring(2));
    }


    @Test
    void theTopLevelKeysAreInTheCanonicalOrder() throws Exception
    {
        JsonNode tree = AuthoredRuleAssembler
                .readYamlTree(RuleTemplates.general("FDA-SD0001", LICENSE));
        assertEquals(List.of("Core", "Description", "Severity", "Sensitivity", "Executability",
                "ExecutabilityHint", "Scope", "Requirements", "Match_Datasets", "Grouping",
                "Variable_Universe", "Bindings", "Check", "Outcome", "Expansion", "wildcards",
                "wildcardExclude", "wildcardPairCatalogue", "skipIfLibraryDefined",
                "Source_Proposed", "Supp_Merge", "Supp_Keys", "Source", "Standards"), names(tree));
    }


    @Test
    void anUnfilledTemplateRaisesExactlyTheMeasuredDiagnostics()
    {
        for (String id : FIXTURE_IDS)
        {
            AssembledRule r = AuthoredRuleAssembler.assemble(RuleTemplates.general(id, LICENSE),
                    RuleTemplates.generalDocs(id, LICENSE), List.of());
            List<String> seen = new ArrayList<>();
            for (RuleDiagnostic d : r.diagnostics())
            {
                assertEquals(Severity.ERROR, d.severity(), d.toString());
                seen.add(d.code() + " @ " + (d.path() == null ? "-" : d.path().toString()));
            }
            seen.sort(null);
            assertEquals(UNFILLED_DIAGNOSTICS, seen, id + ": " + r.diagnostics());
            assertEquals(id, r.coreId());
        }
    }


    /**
     * The minimal COREJ fill of test 1: Description, Scope, Check, Message, a standard, a citation.
     */
    static String filled()
    {
        return RuleTemplates.general("COREJ-SDTM-0001", LICENSE)
                .replace("Description:\n",
                        "Description: \"Raise an error when the submission has no DM dataset.\"\n")
                .replace("Executability:\n", "Executability: \"Fully Executable\"\n")
                .replace("  Domains:\n", "  Domains:\n    Include:\n    - \"ALL\"\n")
                .replace("  expression:\nOutcome:",
                        "  expression: >-\n    not ds_exists(\"DM\")\nOutcome:")
                .replace("  Message:\n  Output_Variables:",
                        "  Message: \"The submission has no DM dataset.\"\n  Output_Variables:")
                .replace("  - Name:\n    Version:\n",
                        "  - Name: \"SDTMIG\"\n    Version: \"3.4\"\n")
                .replace(
                        "    - Origin:\n      Version:\n      Rule_Identifier:\n        Id:\n"
                                + "        Version:\n",
                        "    - Origin: \"COREJ Conformance Rules\"\n      Version: \"1.0\"\n"
                                + "      Rule_Identifier:\n        Id: \"COREJ-SDTM-0001\"\n"
                                + "        Version: \"1\"\n");
    }

    static final String FILLED_DOCS = HEADER + """
            Core: "COREJ-SDTM-0001"
            Citations:
              COREJ|SDTMIG|3.4||COREJ-SDTM-0001|1:
              - Cited_Guidance: "the cited text"
                Document: "SDTMIG v3.4"
                Section: "5.2"
            """;

    @Test
    void theFilledTemplateStripsToAnExactCleanRule()
    {
        String filled = filled();
        assertTrue(filled.contains("    - \"ALL\"\n") && filled.contains("    not ds_exists("),
                "every replacement applied");
        RuleTemplates.Stripped stripped = RuleTemplates.strip(filled);
        assertEquals(HEADER + """
                Core:
                  Id: "COREJ-SDTM-0001"
                Description: "Raise an error when the submission has no DM dataset."
                Executability: "Fully Executable"
                Scope:
                  Domains:
                    Include:
                    - "ALL"
                Check:
                  expression: >-
                    not ds_exists("DM")
                Outcome:
                  Message: "The submission has no DM dataset."
                Standards:
                - Organization: "COREJ"
                  Standards:
                  - Name: "SDTMIG"
                    Version: "3.4"
                    References:
                    - Origin: "COREJ Conformance Rules"
                      Version: "1.0"
                      Rule_Identifier:
                        Id: "COREJ-SDTM-0001"
                        Version: "1"
                """, stripped.text());
        assertEquals(emptyLeaves(filled), stripped.removed());

        AssembledRule r = AuthoredRuleAssembler.assemble(stripped.text(), FILLED_DOCS,
                List.of(new StandardRef("sdtmig-3-4", StandardRef.Role.PRIMARY)));
        assertEquals(List.of(), r.diagnostics());
        assertNotNull(r.rule());
    }


    /**
     * The editor's live analysis of a template-born rule mid-edit (RV-SYNC3 item 5, FX-TPL): the
     * leg's per-version {@code Scope} is still the empty leaf and the {@code Check} is broken. The
     * empty leg {@code Scope} is absent, so it blocks nothing: the Check's load error is reported
     * at the Check. (Before, a shape error on the empty leg Scope stopped the assembly and was the
     * only error the author saw.)
     */
    @Test
    void anEmptyLegScopeHidesNoLoadErrorOfTheCheck()
    {
        // the stripped fill of test 1 with the leg's Scope leaf left in, and a broken Check
        String clean = RuleTemplates.strip(filled()).text();
        String broken = clean
                .replace("    Version: \"3.4\"\n", "    Version: \"3.4\"\n    Scope:\n")
                .replace("    not ds_exists(\"DM\")\n", "    not ds_exists(\"DM\"\n");
        assertTrue(
                broken.contains("    Version: \"3.4\"\n    Scope:\n    References:\n")
                        && broken.contains("    not ds_exists(\"DM\"\n"),
                "both mutations must land");
        AssembledRule r = AuthoredRuleAssembler.assemble(broken, FILLED_DOCS,
                List.of(new StandardRef("sdtmig-3-4", StandardRef.Role.PRIMARY)));
        List<String> seen = new ArrayList<>();
        for (RuleDiagnostic d : r.diagnostics())
        {
            seen.add(d.code() + " @ " + (d.path() == null ? "-" : d.path().toString()));
        }
        // measured 2026-11-24 (FX-TPL); before, the only diagnostic was the leg Scope's
        // "STANDARDS_SHAPE @ /Standards/0/Standards/0/Scope"
        assertEquals(List.of(AuthoredRuleAssembler.EXPRESSION_SYNTAX + " @ /Check"), seen);
        assertTrue(r.errors().getFirst().message().contains("Expected ')'"),
                r.diagnostics().toString());
        // the same rule without the broken Check is clean: the empty leg Scope raises nothing
        AssembledRule fixed = AuthoredRuleAssembler.assemble(
                broken.replace("    not ds_exists(\"DM\"\n", "    not ds_exists(\"DM\")\n"),
                FILLED_DOCS, List.of(new StandardRef("sdtmig-3-4", StandardRef.Role.PRIMARY)));
        assertEquals(List.of(), fixed.diagnostics());
        assertNotNull(fixed.rule());
    }


    @Test
    void anItemWhoseFirstKeyIsStrippedKeepsItsDash()
    {
        String text = HEADER + """
                Bindings:
                - name:
                  expression: "1"
                Standards:
                - Organization:
                  Standards:
                  - Name: "SDTMIG"
                    Version:
                Scope:
                  Domains:
                    Include:
                    -
                    - "AE"
                    - ~
                """;
        RuleTemplates.Stripped s = RuleTemplates.strip(text);
        assertEquals(HEADER + """
                Bindings:
                - expression: "1"
                Standards:
                - Standards:
                  - Name: "SDTMIG"
                Scope:
                  Domains:
                    Include:
                    - "AE"
                """, s.text());
        assertEquals(5, s.removed());
    }


    @Test
    void aLayoutTheLineEditDoesNotFollowIsWrittenFromTheStrippedTree() throws Exception
    {
        String text = "Core: {Id: \"X\", Status: null}\nScope: {Domains: {Include: [\"AE\", null]}}\n";
        RuleTemplates.Stripped s = RuleTemplates.strip(text);
        assertEquals(2, s.removed());
        assertEquals(
                AuthoredRuleAssembler.readYamlTree(
                        "Core:\n  Id: \"X\"\nScope:\n  Domains:\n    Include:\n    - \"AE\"\n"),
                AuthoredRuleAssembler.readYamlTree(s.text()));
    }


    /**
     * The tree fallback keeps the file's licence lines whatever corpus they name: the header is the
     * corpus's input, never a text this jar knows (PK-C2).
     */
    @Test
    void theTreeFallbackKeepsTheFilesOwnLicenceLines() throws Exception
    {
        String header = "# Copyright (C) 2030 Example\n# SPDX-License-Identifier: MIT\n";
        RuleTemplates.Stripped s = RuleTemplates
                .strip(header + "Core: {Id: \"X\", Status: null}\n");
        assertEquals(1, s.removed());
        assertTrue(s.text().startsWith(header), s.text());
        assertEquals(AuthoredRuleAssembler.readYamlTree("Core:\n  Id: \"X\"\n"),
                AuthoredRuleAssembler.readYamlTree(s.text()));
    }


    /** The fallback keeps any leading comment lines with their own line ends (CRLF too). */
    @Test
    void theTreeFallbackKeepsALeadingCommentAndACrlfHeader() throws Exception
    {
        RuleTemplates.Stripped note = RuleTemplates
                .strip("# a note\nCore: {Id: \"X\", Status: null}\n");
        assertTrue(note.text().startsWith("# a note\nCore:\n"), note.text());
        String crlf = "# C\r\n# S\r\n";
        RuleTemplates.Stripped s = RuleTemplates
                .strip(crlf + "Core: {Id: \"X\", Status: null}\r\n");
        assertEquals(1, s.removed());
        assertTrue(s.text().startsWith(crlf), s.text());
        assertEquals(AuthoredRuleAssembler.readYamlTree("Core:\n  Id: \"X\"\n"),
                AuthoredRuleAssembler.readYamlTree(s.text()));
    }


    @Test
    void commentsAndExplicitEmptiesAreHandled() throws JsonProcessingException
    {
        String text = "Core:\n  Id: \"X\" # kept\n  Status: # gone\n  Version: []\nGrouping: {}\n";
        RuleTemplates.Stripped s = RuleTemplates.strip(text);
        assertEquals("Core:\n  Id: \"X\" # kept\n", s.text());
        assertEquals(3, s.removed());
    }


    @Test
    void aTextWithNothingEmptyOrNoMappingComesBackUnchanged()
    {
        String clean = "Core:\n  Id: \"X\"\n";
        assertEquals(new RuleTemplates.Stripped(clean, 0), RuleTemplates.strip(clean));
        String broken = "Core: [\n";
        assertEquals(new RuleTemplates.Stripped(broken, 0), RuleTemplates.strip(broken));
        assertEquals(new RuleTemplates.Stripped("- a\n", 0), RuleTemplates.strip("- a\n"));
        assertEquals("", RuleTemplates.stripEmpty("Core:\n"));
        assertEquals(HEADER, RuleTemplates.stripEmpty(HEADER + "Core:\n  Id:\n"));
    }


    @ParameterizedTest
    @ValueSource(strings =
    {
            "COREJ-SDTM-0001", "COREJ-SEND-9999", "COREJ-CDASH-0010", "COREJ-ADAM-0002",
            "CDISC-CG0001", "CDISC-AD0001-A", "CDISC-SEND-0002.1", "CDISC-SEND-0002.1-A",
            "FDA-SD0001", "FDA-SD0002A", "FDA-SD0002-A", "FDA-CT0001", "PMDA-AD0001B",
            "PMDA-SD0001-C", "DRAFT-000001", "DRAFT-900045"
    })
    void wellFormedIdsAreAccepted(String aId)
    {
        assertNull(RuleTemplates.idProblem(aId));
    }


    @Test
    void malformedIdsAreRefusedWithTheirReason()
    {
        assertEquals("COREJ ids have no suffix", RuleTemplates.idProblem("COREJ-SDTM-0001-A"));
        assertEquals("COREJ ids have no suffix", RuleTemplates.idProblem("COREJ-SDTM-0001B"));
        for (String id : List.of("COREJ-SDTM-001", "COREJ-DEFINE-0001", "COREJ-SDTM-00001",
                "DRAFT-00001", "DRAFT-X00001", "CDISC-0001", "CDISC-CG001", "FDA-SD0001-AB",
                "PMDA-SD0001.12", "CORE-000001", "cdisc-CG0001", "CDISC", "", "CDISCCG0001"))
        {
            assertNotNull(RuleTemplates.idProblem(id), id);
        }
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> RuleTemplates.general("COREJ-SDTM-0001-A", LICENSE));
        assertTrue(e.getMessage().contains("no suffix"), e.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> RuleTemplates.generalDocs("X-1", LICENSE));
    }


    @Test
    void aForeignFamilyCodeIsAWarningNeverARefusal()
    {
        for (String id : List.of("CDISC-SD0001", "FDA-AD0001", "PMDA-SE0001", "CDISC-XY0001-A"))
        {
            assertNull(RuleTemplates.idProblem(id), id);
            String code = id.substring(id.indexOf('-') + 1, id.indexOf('-') + 3);
            String family = id.substring(0, id.indexOf('-'));
            assertEquals(
                    List.of(family + " ids use the codes "
                            + String.join(", ", RuleTemplates.FAMILY_CODES.get(family)) + "; "
                            + code + " is none of them."),
                    RuleTemplates.idWarnings(id, List.of()), id);
        }
        for (String id : List.of("CDISC-AD0001", "CDISC-CG0001", "CDISC-SEND-0001", "FDA-SD0001",
                "FDA-SE0001", "FDA-CT0001", "PMDA-AD0001", "PMDA-SD0001", "PMDA-CT0001",
                "COREJ-SDTM-0001", "DRAFT-000001"))
        {
            assertEquals(List.of(), RuleTemplates.idWarnings(id, List.of()), id);
        }
        assertEquals(Map.of("CDISC", List.of("AD", "CG", "SEND"), "FDA", List.of("SD", "SE", "CT"),
                "PMDA", List.of("AD", "SD", "CT")), RuleTemplates.FAMILY_CODES);
    }


    @Test
    void anIdThatDiffersFromAnExistingOneOnlyByDashesIsWarned()
    {
        List<String> existing = List.of("FDA-SD0002-A", "CDISC-SEND-0001", "CDISC-AD0010");
        assertEquals(
                List.of("FDA-SD0002A differs from the existing FDA-SD0002-A only by dashes: "
                        + "it may be the same rule written another way."),
                RuleTemplates.idWarnings("FDA-SD0002A", existing));
        assertEquals(
                List.of("CDISC-SEND0001 differs from the existing CDISC-SEND-0001 only by "
                        + "dashes: it may be the same rule written another way."),
                RuleTemplates.idWarnings("CDISC-SEND0001", existing));
        assertEquals(
                List.of("CDISC-AD-0010 differs from the existing CDISC-AD0010 only by "
                        + "dashes: it may be the same rule written another way."),
                RuleTemplates.idWarnings("CDISC-AD-0010", existing));
        // the id itself, another number, another sibling: nothing
        assertEquals(List.of(), RuleTemplates.idWarnings("FDA-SD0002-A", existing));
        assertEquals(List.of(), RuleTemplates.idWarnings("FDA-SD0002", existing));
        assertEquals(List.of(), RuleTemplates.idWarnings("FDA-SD0002B", existing));
        assertEquals(List.of(), RuleTemplates.idWarnings("CDISC-SEND-0001.1", existing));
        // both warnings, the code first
        assertEquals(2, RuleTemplates.idWarnings("CDISC-SD-0003", List.of("CDISC-SD0003")).size());
        assertThrows(IllegalArgumentException.class,
                () -> RuleTemplates.idWarnings("COREJ-SDTM-0001-A", existing));
    }


    @Test
    void theFamiliesAreTheCorpusDirectories()
    {
        assertEquals(List.of("CDISC", "COREJ", "DRAFT", "FDA", "PMDA"), RuleTemplates.FAMILIES);
    }


    @Test
    void theHeaderIsTheGivenLicencesAndNoneWithoutOne()
    {
        assertEquals(HEADER, LICENSE.ruleFileHeader());
        assertTrue(RuleTemplates.general("COREJ-SDTM-0001", LICENSE).startsWith(HEADER));
        assertTrue(RuleTemplates.general("COREJ-SDTM-0001", null).startsWith("Core:\n"));
        assertEquals(RuleTemplates.general("COREJ-SDTM-0001", LICENSE),
                HEADER + RuleTemplates.general("COREJ-SDTM-0001", null));
        assertEquals(HEADER + "Core: \"FDA-SD0001\"\nCitations:\n",
                RuleTemplates.generalDocs("FDA-SD0001", LICENSE));
        assertEquals("Core: \"FDA-SD0001\"\nCitations:\n",
                RuleTemplates.generalDocs("FDA-SD0001", null));
    }

    // ---- helpers ---------------------------------------------------------------------------


    private static List<String> names(JsonNode aNode)
    {
        List<String> out = new ArrayList<>();
        aNode.fieldNames().forEachRemaining(out::add);
        return out;
    }


    private static void leaves(JsonNode aNode, String aPath, Map<String, String> aFilled,
            List<String> aEmpty)
    {
        if (aNode.isObject())
        {
            for (Map.Entry<String, JsonNode> e : aNode.properties())
            {
                leaves(e.getValue(), aPath.isEmpty() ? e.getKey() : aPath + "." + e.getKey(),
                        aFilled, aEmpty);
            }
        }
        else if (aNode.isArray())
        {
            assertEquals(1, aNode.size(), aPath + " is a one-element list");
            leaves(aNode.get(0), aPath + "[]", aFilled, aEmpty);
        }
        else if (aNode.isNull())
        {
            aEmpty.add(aPath);
        }
        else
        {
            aFilled.put(aPath, aNode.asText());
        }
    }


    private static int emptyLeaves(String aText)
    {
        try
        {
            Map<String, String> filled = new TreeMap<>();
            List<String> empty = new ArrayList<>();
            leaves(AuthoredRuleAssembler.readYamlTree(aText), "", filled, empty);
            return empty.size();
        }
        catch (JsonProcessingException e)
        {
            throw new IllegalStateException(e);
        }
    }
}
