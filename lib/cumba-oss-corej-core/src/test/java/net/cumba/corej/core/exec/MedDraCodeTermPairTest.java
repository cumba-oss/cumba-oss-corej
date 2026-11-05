package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.dictionary.house.RuntimeDictionaryProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-meddra-code-term-pairs} (engine gap G-28; owner rulings 2026-10-24 MP-Q1 (a′), MP-Q2
 * (b), MP-Q3 (a)): {@code valid_external_dictionary_code_term_pair(AEPTCD, AEDECOD,
 * external_dictionary_type="meddra")} — the {@code COREJ-SDTM-0108} shape — end to end through the
 * loader and the runner, over a house file the real {@code MedDraConverter} wrote from a synthetic
 * distribution ({@link MedDraMiniDistribution}), loaded the production way (the ENGINE profile of
 * {@code loadDirectory}, which holds the {@code decodes} of the five code levels since
 * {@code PLAN-corej-engine-cdash-metadata} E-11, CE-Q5 (a); {@code PTCD} alone before it).
 *
 * <p>
 * The levels are bound at load from the two column names ({@code --PTCD} is {@code PTCD},
 * {@code --DECOD} is {@code PT}); the lookup reads the code column's level only
 * ({@code decodes.PTCD} for {@code --PTCD}), so an LLT code with its LLT name — or an HLT code with
 * its HLT name — fires as a PT pair even where that name is also a PT name, though the engine's
 * load now holds the LLT and HLT {@code decodes} too (the cross-level hazard stays a fail). Before
 * the plan the converter wrote no {@code pairs} and the engine scanned {@code pairs} /
 * {@code attributes} only: every non-blank MedDRA row fired. A house-format-1 install (no
 * {@code decodes}) SKIPs the rule with the re-install reason; any other column pairing is the
 * rule's load error.
 * </p>
 */
class MedDraCodeTermPairTest
{

    private static final String SKIP_REASON = "Rule skipped — external dictionary meddra"
            + " cannot answer the PTCD ↔ PT code↔term pair: its house file has no"
            + " decodes.PTCD section — it was converted before house format 2; re-install"
            + " meddra to re-convert it (the rule needs this external dictionary)";

    @TempDir
    private Path tmp;

    private ObjectNode houseFile;

    @BeforeEach
    void convert() throws IOException
    {
        houseFile = MedDraMiniDistribution.convert(tmp.resolve("raw"));
    }


    /**
     * The fixture's hazard rows are real pairs of OTHER levels in the converted file — the shapes
     * an unscoped read of every {@code decodes} level would pass (non-vacuity of rows 3–5 below).
     */
    @Test
    void theCrossLevelRowsArePairsOfAnotherLevelInTheConvertedFile()
    {
        assertEquals("Gamma", houseFile.at("/decodes/LLTCD/50000003").asText());
        assertEquals("Epsilon", houseFile.at("/decodes/LLTCD/50000005").asText());
        assertEquals("Beta", houseFile.at("/decodes/HLTCD/20000003").asText());
        assertEquals("Gamma", houseFile.at("/decodes/PTCD/10000003").asText(),
                "Gamma is also a PT name");
        assertTrue(houseFile.at("/decodes/PTCD/50000003").isMissingNode(),
                "an LLT code is no PT code");
    }


    /**
     * A PT code with its own PT name passes; another PT's name, an LLT code with its LLT name (a PT
     * name too: row 3), an LLT-only pair (row 5), an HLT code with its HLT name (a PT name too: row
     * 4), an unknown code and a case-mismatched term fire; a blank code or term is valid (H1).
     */
    @Test
    void aPtCodeAndItsOwnTermPairAndEveryOtherLevelFires() throws IOException
    {
        IDataTable ae = ae();
        RuntimeDictionaryProvider dicts = MedDraMiniDistribution.install(tmp.resolve("d"),
                houseFile);
        assertEquals(List.of(2L, 3L, 4L, 5L, 8L, 9L), fired(binding("AEPTCD, AEDECOD"), ae, dicts));
        assertEquals(List.of(2L, 3L, 4L, 5L, 8L),
                fired(binding("AEPTCD, AEDECOD, case_sensitive=false"), ae, dicts),
                "case_sensitive=false folds the term (row 9)");
        assertEquals(List.of(2L, 3L, 4L, 5L, 8L, 9L), fired(inline("AEPTCD, AEDECOD"), ae, dicts),
                "inline in the Check");
    }


    /**
     * A house-format-1 install (no {@code decodes}) stays loaded — a sibling membership rule on it
     * still EXECUTES — but cannot answer the pair: the rule SKIPs with the re-install reason,
     * binding and inline alike, before any row is read. Before the plan it EXECUTED and fired on
     * every non-blank row.
     */
    @Test
    void aHouseFormat1InstallSkipsThePairRuleWithTheReinstallReason() throws IOException
    {
        RuntimeDictionaryProvider legacy = MedDraMiniDistribution.install(tmp.resolve("legacy"),
                MedDraMiniDistribution.houseFormat1(houseFile));
        assertTrue(legacy.isAvailable("meddra"), "a format-1 file is NOT dropped");
        RuleExecutionResult bound = execute(binding("AEPTCD, AEDECOD"), ae(), legacy);
        assertEquals(RuleExecutionStatus.SKIPPED, bound.getStatus(), bound.getStatusMessage());
        assertEquals(SKIP_REASON, bound.getStatusMessage());
        RuleExecutionResult inlined = execute(inline("AEPTCD, AEDECOD"), ae(), legacy);
        assertEquals(RuleExecutionStatus.SKIPPED, inlined.getStatus(), inlined.getStatusMessage());
        assertEquals(SKIP_REASON, inlined.getStatusMessage());
        String value = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"MP\"},\"Sensitivity\":\"Record\","
                + "\"Bindings\":[{\"name\":\"$v\",\"expression\":"
                + "\"valid_external_dictionary_code(AEPTCD, external_dictionary_type=\\\"meddra\\\","
                + " dictionary_term_type=\\\"PTCD\\\")\"}],"
                + "\"Check\":{\"expression\":\"$v == false\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        RuleExecutionResult member = execute(value, ae(), legacy);
        assertEquals(RuleExecutionStatus.EXECUTED, member.getStatus(), member.getStatusMessage());
        assertEquals(List.of(3L, 4L, 5L, 8L), rows(member),
                "the format-1 file still answers membership: 50000003, 20000003, 50000005 and"
                        + " 99999999 are no PT codes");
        RuleExecutionResult fresh = execute(binding("AEPTCD, AEDECOD"), ae(),
                MedDraMiniDistribution.install(tmp.resolve("fresh"), houseFile));
        assertEquals(RuleExecutionStatus.EXECUTED, fresh.getStatus(),
                "the re-installed file answers (control)");
    }


    /**
     * Every pairing but a code level with its own term level is the rule's load error: a column
     * naming no level, the two swapped, a term of another level, and a computed or {@code $}
     * operand. The {@code COREJ-SDTM-0108} shape and its authored spelling load (control).
     */
    @Test
    void anyOtherPairingIsALoadError() throws IOException
    {
        String noLevel = "valid_external_dictionary_code_term_pair reads the dictionary at the levels"
                + " its two columns name — %s names no MedDRA level (write the --PTCD code"
                + " column and its --DECOD term column)";
        assertEquals(noLevel.formatted("AETERM"), loadError(binding("AEPTCD, AETERM")));
        assertEquals(noLevel.formatted("AEBDSYCD"), loadError(binding("AEBDSYCD, AEBODSYS")));
        assertEquals(noLevel.formatted("upper(AEDECOD)"),
                loadError(binding("AEPTCD, upper(AEDECOD)")));
        assertEquals(noLevel.formatted("$c"), loadError(dollar()));
        String mismatch = "valid_external_dictionary_code_term_pair pairs a code with a term of"
                + " another level (%s) — the first column is the code of the second column's"
                + " term (--PTCD with --DECOD)";
        assertEquals(mismatch.formatted("AEDECOD is PT, AEPTCD is PTCD"),
                loadError(binding("AEDECOD, AEPTCD")));
        assertEquals(mismatch.formatted("AEPTCD is PTCD, AELLT is LLT"),
                loadError(binding("AEPTCD, AELLT")));
        assertEquals(mismatch.formatted("AELLTCD is LLTCD, AEDECOD is PT"),
                loadError(binding("AELLTCD, AEDECOD")));
        assertEquals(mismatch.formatted("AEDECOD is PT, AEDECOD is PT"),
                loadError(binding("AEDECOD, AEDECOD")));
        assertEquals(mismatch.formatted("AEPTCD is PTCD, AEPTCD is PTCD"),
                loadError(inline("AEPTCD, AEPTCD")));
        assertNull(load(binding("AEPTCD, AEDECOD")).getLoadError(), "the 0108 shape loads");
        assertNull(load(binding("--PTCD, --DECOD")).getLoadError(), "the authored spelling loads");
    }


    /**
     * {@code PLAN-corej-engine-cdash-metadata} E-11 (CE-Q5 (a)): the four other code levels are
     * pair levels — {@code (--LLTCD, --LLT)}, {@code (--HLTCD, --HLT)}, {@code (--HLGTCD, --HLGT)}
     * and {@code (--SOCCD, --SOC)} load (each was the rule's load error, MP-Q2 (b)), in a binding
     * and inline.
     */
    @Test
    void theFourOtherCodeLevelsLoad() throws IOException
    {
        for (String pairing : List.of("AELLTCD, AELLT", "AEHLTCD, AEHLT", "AEHLGTCD, AEHLGT",
                "AESOCCD, AESOC", "--LLTCD, --LLT", "--SOCCD, --SOC"))
        {
            assertNull(load(binding(pairing)).getLoadError(), pairing);
            assertNull(load(inline(pairing)).getLoadError(), pairing + " inline");
        }
    }


    /**
     * E-11: {@code (AELLTCD, AELLT)} answers at the LLT level, from {@code decodes.LLTCD} only — an
     * LLT code with its own name passes (row 1, the LLT {@code Gamma}; row 2, a PT's
     * self-referencing LLT), a mis-coded LLT fires (row 3, another LLT's name; row 4, the LLT's PT
     * name), and so do a PT code without a self-referencing LLT (row 5, the PT {@code Gamma}: a PT
     * pair, no LLT pair), an HLT code whose name is an LLT name (row 6), and a code no level holds
     * (row 7); blank sides are valid (H1).
     */
    @Test
    void anLltCodeAndItsOwnTermPairAndAMisCodedLltFires() throws IOException
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "1", "2", "3", "4", "5", "6", "7", "8")
                .str("AELLTCD", "50000003", "10000002", "50000003", "50000005", "10000003",
                        "20000003", "99999999", "")
                .str("AELLT", "Gamma", "Beta", "Epsilon", "Alpha", "Gamma", "Beta", "Gamma",
                        "Alpha")
                .build();
        RuntimeDictionaryProvider dicts = MedDraMiniDistribution.install(tmp.resolve("d"),
                houseFile);
        assertEquals(List.of(3L, 4L, 5L, 6L, 7L), fired(binding("AELLTCD, AELLT"), ae, dicts));
        assertEquals(List.of(3L, 4L, 5L, 6L, 7L), fired(inline("AELLTCD, AELLT"), ae, dicts),
                "inline in the Check");
    }


    /**
     * E-11: the HLT level reads {@code decodes.HLTCD} only — the HLT {@code 20000003 Beta} pairs,
     * the PT {@code 10000002 Beta} (a PT code whose name is that HLT's name) fires.
     */
    @Test
    void anHltCodeAndItsOwnTermPairAndAPtCodeIsNoHltCode() throws IOException
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "1", "2", "3")
                .str("AEHLTCD", "20000003", "10000002", "20000001")
                .str("AEHLT", "Beta", "Beta", "Hlt One").build();
        RuntimeDictionaryProvider dicts = MedDraMiniDistribution.install(tmp.resolve("d"),
                houseFile);
        assertEquals(List.of(2L), fired(binding("AEHLTCD, AEHLT"), ae, dicts));
    }


    /**
     * Another dictionary type is untouched: a code column naming no MedDRA level loads and answers
     * from the {@code pairs} scan as before.
     */
    @Test
    void anotherTypeReadsItsPairsAtAnyColumnAsBefore() throws IOException
    {
        ObjectNode unii = (ObjectNode) new com.fasterxml.jackson.databind.ObjectMapper().readTree(
                "{\"type\":\"unii\",\"levels\":{\"UNII\":{\"R16CO5Y76E\":\"R16CO5Y76E\"}},"
                        + "\"pairs\":{\"unii\":{\"R16CO5Y76E\":\"ASPIRIN\"}}}");
        IDataTable ts = RealTables.of("TS").str("USUBJID", "1", "2")
                .str("TSVALCD", "R16CO5Y76E", "R16CO5Y76E").str("TSVAL", "ASPIRIN", "OTHER")
                .build();
        String pkg = binding("TSVALCD, TSVAL").replace("\\\"meddra\\\"", "\\\"unii\\\"");
        RuntimeDictionaryProvider dicts = new RuntimeDictionaryProvider(java.util.Map.of("unii",
                net.cumba.datatable.dictionary.house.ValueMapDictionary.parse(unii)));
        assertEquals(List.of(2L), fired(pkg, ts, dicts));
    }

    // ------------------------------------------------------------------ helpers


    static IDataTable ae()
    {
        return RealTables.of("AE").str("USUBJID", "1", "2", "3", "4", "5", "6", "7", "8", "9", "10")
                .str("AEPTCD", "10000001", "10000001", "50000003", "20000003", "50000005", "",
                        "10000004", "99999999", "10000002", "10000003")
                .str("AEDECOD", "Alpha", "Beta", "Gamma", "Beta", "Epsilon", "Alpha", "", "Alpha",
                        "BETA", "Gamma")
                .build();
    }


    /** The {@code COREJ-SDTM-0108}-shaped package: the call in a binding, {@code $p == false}. */
    static String binding(String aArguments)
    {
        return "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"MP\"},\"Sensitivity\":\"Record\","
                + "\"Bindings\":[{\"name\":\"$p\",\"expression\":"
                + "\"valid_external_dictionary_code_term_pair(" + aArguments
                + ", external_dictionary_type=\\\"meddra\\\")\"}],"
                + "\"Check\":{\"expression\":\"$p == false\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
    }


    private static String inline(String aArguments)
    {
        return "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"MP\"},\"Sensitivity\":\"Record\","
                + "\"Check\":{\"expression\":\"not valid_external_dictionary_code_term_pair("
                + aArguments + ", external_dictionary_type=\\\"meddra\\\")\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
    }


    private static String dollar()
    {
        return "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"MP\"},\"Sensitivity\":\"Record\","
                + "\"Bindings\":[{\"name\":\"$c\",\"expression\":\"upper(AEPTCD)\"},"
                + "{\"name\":\"$p\",\"expression\":\"valid_external_dictionary_code_term_pair($c,"
                + " AEDECOD, external_dictionary_type=\\\"meddra\\\")\"}],"
                + "\"Check\":{\"expression\":\"$p == false\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
    }


    /** The 1-based rows on which the rule fires; the rule must EXECUTE. */
    static List<Long> fired(String aPackage, IDataTable aTable, RuntimeDictionaryProvider aDicts)
        throws IOException
    {
        RuleExecutionResult result = execute(aPackage, aTable, aDicts);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        return rows(result);
    }


    private static List<Long> rows(RuleExecutionResult aResult)
    {
        List<Long> rows = new ArrayList<>();
        aResult.getViolations().forEach(v -> rows.add(v.getRowNumber()));
        return rows;
    }


    static RuleExecutionResult execute(String aPackage, IDataTable aTable,
            RuntimeDictionaryProvider aDicts)
        throws IOException
    {
        Rule rule = load(aPackage);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return RuleRunnerCalls.execute(rule, aTable,
                name -> name.equals(aTable.getMetaData().getName()) ? aTable : null, null, null,
                null, null, Integer.MAX_VALUE, null, aDicts);
    }


    private static Rule load(String aPackage) throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString(aPackage).getRules().get("x");
        assertNotNull(rule, "the rule binds");
        return rule;
    }


    private static String loadError(String aPackage) throws IOException
    {
        return String.valueOf(load(aPackage).getLoadError());
    }
}
