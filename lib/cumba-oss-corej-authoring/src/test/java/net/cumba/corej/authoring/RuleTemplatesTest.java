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

    /** One fixture id per family (row 2 of the plan). */
    static final List<String> FIXTURE_IDS = List.of("COREJ-SDTM-0001", "CDISC-CG0001", "FDA-SD0001",
            "PMDA-AD0001", "DRAFT-000001");

    /**
     * The diagnostics an unfilled template raises, as {@code code @ path}, sorted (measured at P0,
     * 2026-11-20): the Check names both a condition and the levels, the one-element lists hold
     * empty entries (a binding without an expression and a Scenarios entry without a Domain, both
     * without a path; Expansion; the Keys of Match_Datasets and Supp_Keys), and Sensitivity has no
     * Check to be derived from — so nothing loads.
     */
    static final List<String> UNFILLED_DIAGNOSTICS = List.of("LOAD_ERROR @ -", "LOAD_ERROR @ -",
            "LOAD_ERROR @ /Check", "LOAD_ERROR @ /Expansion", "LOAD_ERROR @ /Match_Datasets",
            "LOAD_ERROR @ /Supp_Keys", "SENSITIVITY_UNDERIVABLE @ /Sensitivity");

    /** The leaves of the check template under rule R. */
    static final int LEAVES = 91;

    @Test
    void theTemplateParsesAndOnlyTheIdAndTheOrganizationAreFilled() throws Exception
    {
        for (String id : FIXTURE_IDS)
        {
            String check = RuleTemplates.general(id);
            assertTrue(check.startsWith(RuleTemplates.HEADER), id);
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

            String docs = RuleTemplates.generalDocs(id);
            JsonNode doc = AuthoredRuleAssembler.readYamlTree(docs);
            assertTrue(docs.startsWith(RuleTemplates.HEADER), id);
            assertEquals(id, doc.path("Core").asText());
            assertTrue(doc.has("Citations") && doc.get("Citations").isNull(), id);
            assertEquals(List.of("Core", "Citations"), names(doc));
        }
    }


    @Test
    void theTemplateIsWrittenInTheCorpusBlockStyle()
    {
        String check = RuleTemplates.general("COREJ-SDTM-0001");
        String body = check.substring(RuleTemplates.HEADER.length());
        assertTrue(body.startsWith(
                "Core:\n  Id: \"COREJ-SDTM-0001\"\n  Status:\n  Version:\n" + "Description:\n"),
                body);
        // sequences at their key's column, as the corpus writes them
        assertTrue(body.contains("Standards:\n- Organization: \"COREJ\"\n  Standards:\n"
                + "  - Name:\n    Version:\n    Substandard:\n    References:\n"
                + "    - Origin:\n      Version:\n      Rule_Identifier:\n        Id:\n"
                + "        Version:\n      Citations:\n"), body);
        assertTrue(body.endsWith("      Citations:\n"), body);
        assertTrue(body.lines().noneMatch(l -> l.strip().startsWith("#")), "no comments");
        assertEquals("Organization:",
                RuleTemplates.general("DRAFT-000001").lines()
                        .filter(l -> l.contains("Organization")).findFirst().orElseThrow().strip()
                        .substring(2));
    }


    @Test
    void theTopLevelKeysAreInTheCanonicalOrder() throws Exception
    {
        JsonNode tree = AuthoredRuleAssembler.readYamlTree(RuleTemplates.general("FDA-SD0001"));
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
            AssembledRule r = AuthoredRuleAssembler.assemble(RuleTemplates.general(id),
                    RuleTemplates.generalDocs(id), List.of());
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
        return RuleTemplates.general("COREJ-SDTM-0001")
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

    static final String FILLED_DOCS = RuleTemplates.HEADER + """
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
        assertEquals(RuleTemplates.HEADER + """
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


    @Test
    void anItemWhoseFirstKeyIsStrippedKeepsItsDash()
    {
        String text = RuleTemplates.HEADER + """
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
        assertEquals(RuleTemplates.HEADER + """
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
        assertEquals(RuleTemplates.HEADER,
                RuleTemplates.stripEmpty(RuleTemplates.HEADER + "Core:\n  Id:\n"));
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
        assertEquals("COREJ ids have no suffix (catalog id allocation)",
                RuleTemplates.idProblem("COREJ-SDTM-0001-A"));
        assertEquals("COREJ ids have no suffix (catalog id allocation)",
                RuleTemplates.idProblem("COREJ-SDTM-0001B"));
        for (String id : List.of("COREJ-SDTM-001", "COREJ-DEFINE-0001", "COREJ-SDTM-00001",
                "DRAFT-00001", "DRAFT-X00001", "CDISC-0001", "CDISC-CG001", "FDA-SD0001-AB",
                "PMDA-SD0001.12", "CORE-000001", "cdisc-CG0001", "CDISC", "", "CDISCCG0001"))
        {
            assertNotNull(RuleTemplates.idProblem(id), id);
        }
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> RuleTemplates.general("COREJ-SDTM-0001-A"));
        assertTrue(e.getMessage().contains("no suffix"), e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> RuleTemplates.generalDocs("X-1"));
    }


    @Test
    void theFamiliesAreTheCorpusDirectories()
    {
        assertEquals(List.of("CDISC", "COREJ", "DRAFT", "FDA", "PMDA"), RuleTemplates.FAMILIES);
        assertEquals(
                "# Copyright (C) 2025-2026 P-300.com\n# SPDX-License-Identifier: AGPL-3.0-only\n",
                RuleTemplates.HEADER);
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
