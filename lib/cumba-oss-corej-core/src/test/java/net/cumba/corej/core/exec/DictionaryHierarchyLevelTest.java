package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.dictionary.convert.MedDraConverter;
import net.cumba.datatable.dictionary.house.RuntimeDictionaryProvider;
import net.cumba.datatable.dictionary.house.ValueMapDictionary;
import net.cumba.datatable.report.Severity;
import net.cumba.datatable.testkit.LoggerCapture;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runbook W2 DI1 ({@code PLAN-engine-gap-dict-unsupported} §4.1, §5.1 Q1/Q2, §6b):
 * {@code valid_external_dictionary_hierarchy} keyed by the <b>level of the variable read</b>, child
 * and parent alike, end to end through the loader and the runner over a house file the real
 * {@link MedDraConverter} wrote from a synthetic distribution (MedDRA is licensed). Owner facts
 * (2026-10-08): a PT name can also be an HLT and an LLT name, so a bare-name lookup would admit a
 * wrong SOC; codes are code-like identifiers, never words.
 *
 * <p>
 * Runbook W4 DI2 ({@code PLAN-engine-gap-dict-unsupported} Q3, coordinator W4-D11): the bare-name
 * legacy arm is gone. A house file without the level-scoped section (every file converted before
 * DI1), or whose section lacks the level the child column reads (LLT / LLTCD on a MedDRA file
 * installed before house format 3), cannot answer: the hierarchy rule SKIPs with the reason,
 * binding or inline, while the file stays loaded for the other MedDRA functions. A column whose
 * name maps to no MedDRA level is the rule's load error (F2) — there is no bare map left to read it
 * through.
 * </p>
 */
class DictionaryHierarchyLevelTest
{

    @TempDir
    private Path raw;

    private ObjectNode converted;

    @BeforeEach
    void convert() throws IOException
    {
        write("llt.asc", "10000001$Alpha$10000001$", "10000002$Beta$10000002$",
                "50000003$Gamma$10000001$", "10000004$Delta$10000004$");
        write("pt.asc", "10000001$Alpha$$40000001$", "10000002$Beta$$40000001$",
                "10000003$Gamma$$40000002$", "10000004$Delta$$40000002$");
        write("hlt.asc", "20000001$Hlt One$", "20000002$Hlt Two$", "20000003$Beta$");
        write("hlgt.asc", "30000001$Hlgt One$", "30000002$Hlgt Two$");
        write("soc.asc", "40000001$Soc One$S1$", "40000002$Soc Two$S2$");
        write("mdhier.asc",
                "10000001$20000001$30000001$40000001$Alpha$Hlt One$Hlgt One$Soc One$S1$$40000001$Y$",
                "10000001$20000002$30000002$40000002$Alpha$Hlt Two$Hlgt Two$Soc Two$S2$$40000001$N$",
                "10000002$20000001$30000001$40000001$Beta$Hlt One$Hlgt One$Soc One$S1$$40000001$Y$",
                "10000003$20000002$30000002$40000002$Gamma$Hlt Two$Hlgt Two$Soc Two$S2$$40000002$Y$",
                "10000004$20000003$30000002$40000002$Delta$Beta$Hlgt Two$Soc Two$S2$$40000002$Y$");
        write("meddra_release.asc", "27.0$English$$");
        converted = new MedDraConverter().convert(raw);
        converted.put("type", "meddra");
    }

    // ------------------------------------------------------------------ the level-scoped file


    /**
     * {@code AEDECOD} reads the PT entry, {@code AESOC} its SOC: a secondary SOC fires (row 2), the
     * HLT {@code Beta}'s SOC does not satisfy the PT {@code Beta} (row 4), the LLT {@code Gamma}'s
     * path does not satisfy the PT {@code Gamma} (row 6), and an HLT name in {@code AESOC} is no
     * SOC even though it lies on the PT's path (row 7 — the parent level is scoped too).
     */
    @Test
    void thePtEntryAnswersAtItsOwnLevelAndTheParentIsScopedToo() throws IOException
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "1", "2", "3", "4", "5", "6", "7")
                .str("AEDECOD", "Alpha", "Alpha", "Beta", "Beta", "Gamma", "Gamma", "Alpha")
                .str("AESOC", "Soc One", "Soc Two", "Soc One", "Soc Two", "Soc Two", "Soc One",
                        "Hlt One")
                .build();
        assertEquals(List.of(2L, 4L, 6L, 7L), fired(ae, "AEDECOD, AESOC", converted));
    }


    /** {@code AEHLT} reads the HLT entry: {@code Beta} as an HLT sits under Soc Two only. */
    @Test
    void theHltEntryAnswersAtItsOwnLevel() throws IOException
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "1", "2", "3", "4")
                .str("AEHLT", "Beta", "Beta", "Hlt One", "Hlt Two")
                .str("AESOC", "Soc Two", "Soc One", "Soc One", "Soc One").build();
        assertEquals(List.of(2L, 4L), fired(ae, "AEHLT, AESOC", converted));
        IDataTable hlgt = RealTables.of("AE").str("USUBJID", "1", "2").str("AEHLT", "Beta", "Beta")
                .str("AEHLGT", "Hlgt Two", "Hlgt One").build();
        assertEquals(List.of(2L), fired(hlgt, "AEHLT, AEHLGT", converted));
    }


    /**
     * UG-5 (house format 3): the converter writes the LLT level, each LLT under its one PT, so an
     * {@code AELLT} child is answered through the chain — the LLT {@code Gamma} (under the PT
     * {@code Alpha}) sits under Soc One, not under the PT {@code Gamma}'s Soc Two. A MedDRA file
     * below house format 3 (a format-2 copy without the level) SKIPs with UG-D3's reason, the
     * re-install remedy. Until DI2 the bare-name map, keyed by HLT and HLGT names, fired on every
     * row (PB-L1).
     */
    @Test
    void anLltReadAnswersOnFormat3AndSkipsWithTheRemedyBelowIt() throws IOException
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "1", "2", "3")
                .str("AELLT", "Gamma", "Gamma", "Alpha")
                .str("AESOC", "Soc One", "Soc Two", "Soc One").build();
        assertEquals(List.of(2L), fired(ae, "AELLT, AESOC", converted));
        ObjectNode formatTwo = converted.deepCopy();
        ObjectNode byLevel = (ObjectNode) formatTwo.path(ValueMapDictionary.HIERARCHY_BY_LEVEL);
        byLevel.remove("LLT");
        byLevel.remove("LLTCD");
        formatTwo.put(ValueMapDictionary.HOUSE_FORMAT, ValueMapDictionary.HOUSE_FORMAT_2);
        RuleExecutionResult result = run(ae, "AELLT, AESOC", formatTwo);
        assertEquals(RuleExecutionStatus.SKIPPED, result.getStatus(), result.getStatusMessage());
        assertEquals(
                "Rule skipped \u2014 external dictionary meddra cannot answer the LLT \u2192 SOC"
                        + " hierarchy: its house file was installed before house format 3 \u2014"
                        + " re-install the MedDRA dictionary (the rule needs this external"
                        + " dictionary)",
                result.getStatusMessage());
    }


    /** {@code AEDECOD} against {@code AEHLT}: the PT's own primary HLT, never a same-named PT. */
    @Test
    void aPtAgainstItsHltReadsThePrimaryHlt() throws IOException
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "1", "2", "3")
                .str("AEDECOD", "Alpha", "Alpha", "Beta").str("AEHLT", "Hlt One", "Hlt Two", "Beta")
                .build();
        assertEquals(List.of(2L, 3L), fired(ae, "AEDECOD, AEHLT", converted));
    }


    /**
     * Q2: the code variables read the code levels (PT code → primary SOC code). An LLT code child
     * reads the LLTCD level house format 3 writes (UG-5: the LLT code under its PT code, the SOC
     * code by the chain); on a format-2 copy of the same file (no LLT / LLTCD level, house_format 2
     * set explicitly — the converter's output carries no header) it SKIPs with UG-D3's reason, the
     * re-install remedy.
     */
    @Test
    void theCodeVariablesReadTheCodeLevels() throws IOException
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "1", "2", "3")
                .str("AEPTCD", "10000001", "10000001", "10000002")
                .str("AESOCCD", "40000001", "40000002", "40000001").build();
        assertEquals(List.of(2L), fired(ae, "AEPTCD, AESOCCD", converted));
        IDataTable llt = RealTables.of("AE").str("USUBJID", "1", "2")
                .str("AELLTCD", "50000003", "50000003").str("AESOCCD", "40000001", "40000002")
                .build();
        ObjectNode formatThree = converted.deepCopy();
        formatThree.put(ValueMapDictionary.HOUSE_FORMAT, ValueMapDictionary.HOUSE_FORMAT_3);
        assertEquals(List.of(2L), fired(llt, "AELLTCD, AESOCCD", formatThree),
                "50000003 is the LLT of the PT 10000001, under Soc One (40000001)");
        ObjectNode formatTwo = converted.deepCopy();
        ObjectNode byLevel = (ObjectNode) formatTwo.path(ValueMapDictionary.HIERARCHY_BY_LEVEL);
        byLevel.remove("LLT");
        byLevel.remove("LLTCD");
        formatTwo.put(ValueMapDictionary.HOUSE_FORMAT, ValueMapDictionary.HOUSE_FORMAT_2);
        RuleExecutionResult skipped = run(llt, "AELLTCD, AESOCCD", formatTwo);
        assertEquals(RuleExecutionStatus.SKIPPED, skipped.getStatus(), skipped.getStatusMessage());
        assertTrue(skipped.getStatusMessage()
                .contains("cannot answer the LLTCD \u2192 SOCCD"
                        + " hierarchy: its house file was installed before house format 3 \u2014"
                        + " re-install the MedDRA dictionary"),
                skipped.getStatusMessage());
    }


    /**
     * UG-5 on {@link MedDraMiniDistribution}'s non-self LLTs ({@code 50000003 Gamma} and
     * {@code 50000005 Epsilon}, both under the PT {@code 10000001 Alpha}), converted by the real
     * converter: LLT → PT, LLTCD → PTCD, and LLT → SOC by the chain. {@code Gamma} is also a PT
     * name (under Soc Two): the LLT {@code Gamma} answers at the LLT level only, so its PT is
     * {@code Alpha}, never {@code Gamma}, and its SOC is Soc One. A converter writing each LLT
     * under itself fails rows 1, 2 and 4 here.
     */
    @Test
    void anLltReadsItsOnePtAndChainsToTheSoc() throws IOException
    {
        ObjectNode mini = MedDraMiniDistribution.convert(raw.resolve("mini"));
        IDataTable pt = RealTables.of("AE").str("USUBJID", "1", "2", "3", "4")
                .str("AELLT", "Gamma", "Epsilon", "Gamma", "Epsilon")
                .str("AEDECOD", "Alpha", "Alpha", "Gamma", "Epsilon").build();
        assertEquals(List.of(3L, 4L), fired(pt, "AELLT, AEDECOD", mini),
                "an LLT whose --DECOD is not its PT fires, the cross-level name included");
        IDataTable code = RealTables.of("AE").str("USUBJID", "1", "2", "3")
                .str("AELLTCD", "50000003", "50000005", "50000003")
                .str("AEPTCD", "10000001", "10000001", "10000003").build();
        assertEquals(List.of(3L), fired(code, "AELLTCD, AEPTCD", mini));
        IDataTable soc = RealTables.of("AE").str("USUBJID", "1", "2", "3")
                .str("AELLT", "Gamma", "Gamma", "Epsilon")
                .str("AESOC", "Soc One", "Soc Two", "Soc One").build();
        assertEquals(List.of(2L), fired(soc, "AELLT, AESOC", mini),
                "Soc Two is the PT Gamma's SOC, not the LLT Gamma's");
    }


    /**
     * Runbook W2 fold (R5 PB-L2): the {@code CDISC-CG0460} shape — {@code --HLT, --SOC}, here as
     * the specialised {@code AEHLT, AESOC} the runner evaluates (the authored {@code --HLT} maps to
     * the same level, {@link #hierarchyLevelOfMapsEachMedDraVariableToItsLevel}) — on the
     * level-scoped arm, over a name that is both an HLT and an HLGT: the HLT {@code Hlgt Two}
     * (primary under Hlgt One / Soc One, through the PT {@code Epsilon}) beside the HLGT
     * {@code Hlgt Two} (Soc Two). The bare-name map merges the two under one key and admits both
     * SOCs; the HLT entry admits its own only (row 2 fires). The same file without the section
     * SKIPs since DI2 (until then the bare-name map admitted both and nothing fired).
     */
    @Test
    void theAuthoredCg0460ShapeReadsTheHltEntryOverAnHltHlgtNameCollision() throws IOException
    {
        write("llt.asc", "10000001$Alpha$10000001$", "10000002$Beta$10000002$",
                "50000003$Gamma$10000001$", "10000004$Delta$10000004$",
                "10000005$Epsilon$10000005$");
        write("pt.asc", "10000001$Alpha$$40000001$", "10000002$Beta$$40000001$",
                "10000003$Gamma$$40000002$", "10000004$Delta$$40000002$",
                "10000005$Epsilon$$40000001$");
        write("hlt.asc", "20000001$Hlt One$", "20000002$Hlt Two$", "20000003$Beta$",
                "20000004$Hlgt Two$");
        write("mdhier.asc",
                "10000001$20000001$30000001$40000001$Alpha$Hlt One$Hlgt One$Soc One$S1$$40000001$Y$",
                "10000002$20000001$30000001$40000001$Beta$Hlt One$Hlgt One$Soc One$S1$$40000001$Y$",
                "10000003$20000002$30000002$40000002$Gamma$Hlt Two$Hlgt Two$Soc Two$S2$$40000002$Y$",
                "10000004$20000003$30000002$40000002$Delta$Beta$Hlgt Two$Soc Two$S2$$40000002$Y$",
                "10000005$20000004$30000001$40000001$Epsilon$Hlgt Two$Hlgt One$Soc One$S1$$40000001$Y$");
        ObjectNode collided = new MedDraConverter().convert(raw);
        collided.put("type", "meddra");
        IDataTable ae = RealTables.of("AE").str("USUBJID", "1", "2")
                .str("AEHLT", "Hlgt Two", "Hlgt Two").str("AESOC", "Soc One", "Soc Two").build();
        assertEquals(List.of(2L), fired(ae, "AEHLT, AESOC", collided));
        ObjectNode legacy = collided.deepCopy();
        legacy.remove("hierarchy_by_level");
        assertEquals(RuleExecutionStatus.SKIPPED, run(ae, "AEHLT, AESOC", legacy).getStatus(),
                "no bare-name map answers any more");
    }


    /** Runbook W2 fold (R5 PB-L2): the level each column name reads. */
    @Test
    void hierarchyLevelOfMapsEachMedDraVariableToItsLevel()
    {
        Map<String, String> table = new java.util.LinkedHashMap<>();
        table.put("AEDECOD", "PT");
        table.put("--DECOD", "PT");
        table.put("AEPTCD", "PTCD");
        table.put("AELLT", "LLT");
        table.put("AELLTCD", "LLTCD");
        table.put("--HLT", "HLT");
        table.put("AEHLTCD", "HLTCD");
        table.put("AEHLGT", "HLGT");
        table.put("AEHLGTCD", "HLGTCD");
        table.put("AESOC", "SOC");
        table.put("AESOCCD", "SOCCD");
        table.put("AE.AEHLT", "HLT");
        table.put("aehlgt", "HLGT");
        for (Map.Entry<String, String> e : table.entrySet())
        {
            assertEquals(e.getValue(), DictionaryFunctions.hierarchyLevelOf(e.getKey()),
                    e.getKey());
        }
        for (String unmapped : new String[]
        {
                "AEBODSYS", "AEBDSYCD", "AETERM", "$hlt", "MHDECODX"
        })
        {
            assertNull(DictionaryFunctions.hierarchyLevelOf(unmapped), unmapped);
        }
        assertNull(DictionaryFunctions.hierarchyLevelOf(null));
    }


    /** {@code case_sensitive=false} folds both operands on the level-scoped lookup too. */
    @Test
    void caseInsensitiveFoldsTheScopedLookup() throws IOException
    {
        IDataTable ae = RealTables.of("AE").str("USUBJID", "1", "2")
                .str("AEDECOD", "ALPHA", "alpha").str("AESOC", "SOC ONE", "soc two").build();
        assertEquals(List.of(2L), fired(ae, "AEDECOD, AESOC, case_sensitive=false", converted));
    }


    /**
     * Runbook W4 DI2 F2: a column whose name maps to no MedDRA level ({@code --BODSYS} may carry a
     * secondary SOC, so it is deliberately not mapped; a {@code $} binding; a computed operand) is
     * the rule's load error — in a binding, inline in a Check, in a Check-less rule — naming the
     * operand and the columns that do name a level. Until DI2 it read the bare-name map.
     */
    @Test
    void aColumnThatNamesNoMedDraLevelIsALoadError() throws IOException
    {
        String hint = " names no MedDRA level (write a --DECOD/--PTCD, --HLT/--HLTCD,"
                + " --HLGT/--HLGTCD or --SOC/--SOCCD column)";
        String head = "valid_external_dictionary_hierarchy reads the dictionary at the levels its two"
                + " columns name \u2014 ";
        assertEquals(head + "AEBODSYS" + hint, loadError(binding("AEHLT, AEBODSYS")));
        assertEquals(head + "AEBODSYS" + hint, loadError(binding("AEBODSYS, AESOC")));
        assertEquals(head + "upper(AEHLT)" + hint, loadError(binding("upper(AEHLT), AESOC")));
        String dollar = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"DI2\"},\"Sensitivity\":\"Record\","
                + "\"Bindings\":[{\"name\":\"$c\",\"expression\":\"upper(AEHLT)\"},"
                + "{\"name\":\"$p\",\"expression\":\"valid_external_dictionary_hierarchy($c,"
                + " AESOC, external_dictionary_type=\\\"meddra\\\")\"}],"
                + "\"Check\":{\"expression\":\"$p == false\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        assertEquals(head + "$c" + hint, loadError(dollar));
        String inline = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"DI2\"},\"Sensitivity\":\"Record\","
                + "\"Check\":{\"expression\":\"not valid_external_dictionary_hierarchy(AEHLT,"
                + " AEBODSYS, external_dictionary_type=\\\"meddra\\\")\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        assertEquals(head + "AEBODSYS" + hint, loadError(inline));
        // a binding beside a Check that reads none of it (a rule without a Check is a load error
        // of its own since unit NC, owner 2026-10-21)
        String neutral = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"DI2\"},"
                + "\"Bindings\":[{\"name\":\"$p\",\"expression\":"
                + "\"valid_external_dictionary_hierarchy(AEHLT, AEBODSYS,"
                + " external_dictionary_type=\\\"meddra\\\")\"}],"
                + "\"Check\":{\"expression\":\"USUBJID == \\\"x\\\"\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        assertEquals(head + "AEBODSYS" + hint, loadError(neutral));
        assertNull(RulePackageLoader.loadFromString(binding("--HLT, --SOC")).getRules().get("x")
                .getLoadError(), "the CG0460 shape names two levels and loads");
    }


    /**
     * {@code PLAN-w4-parked-engine-refusals} F1 (RF2 (a)): a name level paired with a code level is
     * off-path on every row — the level-scoped sections key names to names and codes to codes — so
     * it is the rule's load error, in a binding and inline in a Check.
     */
    @Test
    void aNameLevelPairedWithACodeLevelIsALoadError() throws IOException
    {
        String head = "valid_external_dictionary_hierarchy pairs a name level with a code level (";
        String tail = ") \u2014 it is off-path on every row; read names with names, codes with codes";
        assertEquals(head + "AEDECOD is PT, AESOCCD is SOCCD" + tail,
                loadError(binding("AEDECOD, AESOCCD")));
        assertEquals(head + "AEPTCD is PTCD, AESOC is SOC" + tail,
                loadError(binding("AEPTCD, AESOC")));
        String inline = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"F1\"},\"Sensitivity\":\"Record\","
                + "\"Check\":{\"expression\":\"not valid_external_dictionary_hierarchy(AEHLT,"
                + " dictionary_parent=AESOCCD, external_dictionary_type=\\\"meddra\\\")\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        assertEquals(head + "AEHLT is HLT, AESOCCD is SOCCD" + tail, loadError(inline));
    }


    /**
     * {@code PLAN-w4-parked-engine-refusals} F3 (RF2 (a)): a parent not strictly above its child
     * (LLT &lt; PT &lt; HLT &lt; HLGT &lt; SOC; a code level shares its name's rank) is off-path on
     * every row — below it and at the same level alike — so it is the rule's load error.
     */
    @Test
    void aParentNotAboveItsChildIsALoadError() throws IOException
    {
        String head = "valid_external_dictionary_hierarchy reads a parent that is not above its child (";
        String tail = ") \u2014 the MedDRA order is LLT < PT < HLT < HLGT < SOC";
        assertEquals(head + "AESOC is SOC \u2192 AEHLT is HLT" + tail,
                loadError(binding("AESOC, AEHLT")));
        assertEquals(head + "AEHLT is HLT \u2192 AEHLT is HLT" + tail,
                loadError(binding("AEHLT, AEHLT")));
        assertEquals(head + "AEPTCD is PTCD \u2192 AEPTCD is PTCD" + tail,
                loadError(binding("AEPTCD, AEPTCD")));
        assertEquals(head + "AEHLGTCD is HLGTCD \u2192 AELLTCD is LLTCD" + tail,
                loadError(binding("AEHLGTCD, AELLTCD")));
    }


    /**
     * F1 / F3 controls: a name pair and a code pair with the parent above the child load (the
     * {@code (AEDECOD, AESOC)} control is what an {@code endsWith("C")} F1 test would refuse —
     * {@code SOC} ends in {@code C}); on any other dictionary type every pair loads as before (the
     * level scoping is MedDRA's only).
     */
    @Test
    void aSameKindPairWithTheParentAboveLoads() throws IOException
    {
        for (String arguments : List.of("AEDECOD, AESOC", "AEPTCD, AESOCCD", "AEHLT, AEHLGT",
                "AELLT, AEDECOD", "--HLGT, --SOC", "AELLTCD, AEHLGTCD"))
        {
            assertEquals("null", loadError(binding(arguments)), arguments);
        }
        for (String arguments : List.of("AESOC, AEHLT", "AEDECOD, AESOCCD", "AEHLT, AEHLT"))
        {
            String pkg = binding(arguments).replace("\\\"meddra\\\"", "\\\"whodrug\\\"");
            assertTrue(pkg.contains("whodrug"), pkg);
            assertEquals("null", loadError(pkg), arguments);
        }
    }


    /**
     * F3's rank table cannot disarm itself (T2, review M2): the levels come from the shared
     * {@code dictionary-levels.properties}, the ranks are engine-local — the two must name exactly
     * the same base levels, so a level added there without a rank reds here (and fails closed at
     * load).
     */
    @Test
    void everyHierarchyLevelHasARank()
    {
        Set<String> bases = new java.util.TreeSet<>();
        DictionaryFunctions.hierarchyLevels()
                .forEach(l -> bases.add(DictionaryFunctions.baseLevel(l)));
        assertEquals(Set.of("LLT", "PT", "HLT", "HLGT", "SOC"), bases,
                "the shared MedDRA levels (not vacuous)");
        assertEquals(bases, DictionaryFunctions.rankedLevels());
        assertTrue(DictionaryFunctions.hierarchyLevels().contains("SOCCD"),
                DictionaryFunctions.hierarchyLevels().toString());
    }

    // ------------------------------------------------------------------ the stale house file


    /**
     * Runbook W4 DI2 (Q3): the same distribution WITHOUT {@code hierarchy_by_level} — the shape of
     * every file converted before DI1 — answers no hierarchy: the rule SKIPs with the reason, the
     * {@code CDISC-CG0460} binding shape and the same call inline in the Check alike, while a
     * sibling {@code valid_external_dictionary_value} rule on the same file still EXECUTES (the
     * file stays loaded). Until DI2 the bare-name map answered (and admitted any SOC a same-named
     * HLT carried).
     */
    @Test
    void aFileWithoutTheLevelScopedSectionSkipsTheHierarchyRuleWithTheReason() throws IOException
    {
        ObjectNode legacy = converted.deepCopy();
        legacy.remove("hierarchy_by_level");
        IDataTable hlt = RealTables.of("AE").str("USUBJID", "1", "2", "3", "4")
                .str("AEHLT", "Beta", "Beta", "Hlt One", "Hlt Two")
                .str("AEDECOD", "Alpha", "Beta", "Gamma", "Nope")
                .str("AESOC", "Soc Two", "Soc One", "Soc One", "Soc One").build();
        String reason = "Rule skipped \u2014 external dictionary meddra cannot answer the HLT \u2192 SOC"
                + " hierarchy: its house file has no level-scoped hierarchy (hierarchy_by_level)"
                + " \u2014 it was converted before this release; re-install meddra to re-convert it"
                + " (the rule needs this external dictionary)";
        RuleExecutionResult bound = run(hlt, "AEHLT, AESOC", legacy);
        assertEquals(RuleExecutionStatus.SKIPPED, bound.getStatus(), bound.getStatusMessage());
        assertEquals(reason, bound.getStatusMessage());
        String inline = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"DI2\"},\"Sensitivity\":\"Record\","
                + "\"Check\":{\"expression\":\"not valid_external_dictionary_hierarchy(AEHLT,"
                + " AESOC, external_dictionary_type=\\\"meddra\\\")\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        RuleExecutionResult inlined = execute(inline, hlt, legacy);
        assertEquals(RuleExecutionStatus.SKIPPED, inlined.getStatus(), inlined.getStatusMessage());
        assertEquals(reason, inlined.getStatusMessage());
        String value = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"DI2\"},\"Sensitivity\":\"Record\","
                + "\"Bindings\":[{\"name\":\"$v\",\"expression\":"
                + "\"valid_external_dictionary_value(AEDECOD, external_dictionary_type=\\\"meddra\\\","
                + " dictionary_term_type=\\\"PT\\\")\"}],"
                + "\"Check\":{\"expression\":\"$v == false\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        RuleExecutionResult member = execute(value, hlt, legacy);
        assertEquals(RuleExecutionStatus.EXECUTED, member.getStatus(), member.getStatusMessage());
        assertEquals(1, member.getViolations().size(), "Nope is no PT; the file still answers");
        assertEquals(RuleExecutionStatus.EXECUTED, run(hlt, "AEHLT, AESOC", converted).getStatus(),
                "the re-converted file answers (control)");
    }


    /**
     * W4 fold (R5 P3-L3, coordinator: the level scoping was only ever MedDRA's): a hierarchy call
     * on any OTHER dictionary type answers from the bare-name {@code hierarchy} map exactly as
     * before W4 — no F2 load error for a column that names no MedDRA level ({@code CMCLAS}), and no
     * "re-install" SKIP for a file without {@code hierarchy_by_level} (no converter but MedDRA's
     * writes one). Before the fold the first shape failed to load, the second SKIPPED.
     */
    @Test
    void aNonMeddraHierarchyCallAnswersFromTheBareMapAsBefore() throws IOException
    {
        ObjectNode whodrug = (ObjectNode) new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree("{\"type\":\"whodrug\",\"levels\":{\"PT\":{\"ASPIRIN\":\"Aspirin\"},"
                        + "\"ATC\":{\"ANALGESICS\":\"Analgesics\"}},"
                        + "\"hierarchy\":{\"Aspirin\":[\"Analgesics\"]}}");
        IDataTable cm = RealTables.of("CM").str("USUBJID", "1", "2")
                .str("CMDECOD", "Aspirin", "Aspirin").str("CMCLAS", "Analgesics", "Other")
                .str("CMSOC", "Analgesics", "Other").build();
        for (String arguments : List.of("CMDECOD, CMCLAS", "CMDECOD, CMSOC"))
        {
            String pkg = binding(arguments).replace("\\\"meddra\\\"", "\\\"whodrug\\\"");
            assertTrue(pkg.contains("whodrug"), pkg);
            RuleExecutionResult result = execute(pkg, cm, "whodrug", whodrug);
            assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(),
                    arguments + ": " + result.getStatusMessage());
            List<Long> rows = new ArrayList<>();
            result.getViolations().forEach(v -> rows.add(v.getRowNumber()));
            assertEquals(List.of(2L), rows, arguments + ": Other is no ancestor of Aspirin");
        }
    }


    /**
     * CJ-2 W4: a hierarchy read of a dictionary that is NOT loaded is no capability gap — the
     * capability arm leaves it to the unavailability arm, which answers first and names that state
     * (here: the provider carries WHODrug only). Were the capability arm to claim it, the rule
     * would skip with an empty or wrong reason.
     */
    @Test
    void aDictionaryThatIsNotLoadedIsLeftToTheUnavailabilityArm() throws IOException
    {
        ObjectNode whodrug = (ObjectNode) new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree("{\"type\":\"whodrug\",\"levels\":{\"PT\":{\"ASPIRIN\":\"Aspirin\"}},"
                        + "\"hierarchy\":{\"Aspirin\":[\"Analgesics\"]}}");
        IDataTable ae = RealTables.of("AE").str("USUBJID", "1").str("AEHLT", "Beta")
                .str("AESOC", "Soc Two").build();
        RuleExecutionResult result = execute(binding("AEHLT, AESOC"), ae, "whodrug", whodrug);
        assertEquals(RuleExecutionStatus.SKIPPED, result.getStatus(), result.getStatusMessage());
        assertEquals(
                "Rule skipped \u2014 external dictionary meddra is not installed \u2014 install it"
                        + " into the dictionaries directory (the rule needs this external dictionary)",
                result.getStatusMessage());
    }

    // ------------------------------------------------------------------ helpers


    /** The 1-based rows on which {@code valid_external_dictionary_hierarchy(args) == false}. */
    private static List<Long> fired(IDataTable aTable, String aArguments, ObjectNode aDictionary)
        throws IOException
    {
        RuleExecutionResult result = run(aTable, aArguments, aDictionary);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        List<Long> rows = new ArrayList<>();
        result.getViolations().forEach(v -> rows.add(v.getRowNumber()));
        return rows;
    }


    /** The {@code CDISC-CG0460}-shaped package: the call in a binding, {@code $p == false}. */
    private static String binding(String aArguments)
    {
        return "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"DI1\"},\"Sensitivity\":\"Record\","
                + "\"Bindings\":[{\"name\":\"$p\",\"expression\":"
                + "\"valid_external_dictionary_hierarchy(" + aArguments
                + ", external_dictionary_type=\\\"meddra\\\")\"}],"
                + "\"Check\":{\"expression\":\"$p == false\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
    }


    private static RuleExecutionResult run(IDataTable aTable, String aArguments,
            ObjectNode aDictionary)
        throws IOException
    {
        return execute(binding(aArguments), aTable, aDictionary);
    }


    private static RuleExecutionResult execute(String aPackage, IDataTable aTable,
            ObjectNode aDictionary)
        throws IOException
    {
        return execute(aPackage, aTable, "meddra", aDictionary);
    }


    private static RuleExecutionResult execute(String aPackage, IDataTable aTable, String aType,
            ObjectNode aDictionary)
        throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString(aPackage).getRules().get("x");
        assertNotNull(rule, "the rule loads");
        assertNull(rule.getLoadError(), rule.getLoadError());
        RuntimeDictionaryProvider dicts = new RuntimeDictionaryProvider(
                Map.of(aType, ValueMapDictionary.parse(aDictionary)));
        return RuleRunnerCalls.execute(rule, aTable,
                name -> name.equals(aTable.getMetaData().getName()) ? aTable : null, null, null,
                null, null, Integer.MAX_VALUE, null, dicts);
    }


    private static String loadError(String aPackage) throws IOException
    {
        Rule rule = RulePackageLoader.loadFromString(aPackage).getRules().get("x");
        assertNotNull(rule, "the rule binds");
        return String.valueOf(rule.getLoadError());
    }


    private void write(String aFileName, String... aLines) throws IOException
    {
        Files.writeString(raw.resolve(aFileName), String.join("\n", aLines) + "\n",
                StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ per-level hierarchy skip
    // (PACK I E4)

    /**
     * PACK I E4 (PI-C13): the hierarchy capability gap is judged per <b>runnable level</b>. A
     * multi-level rule whose WARNING level alone reads a hierarchy the file cannot answer keeps its
     * ERROR level: the level is skipped (silently when another level evaluates, as
     * {@code executeLevels} already treats a SKIPPED level), the rule EXECUTES. Every runnable
     * level gapped, or the call in a binding (read by any level — named gap), keeps today's
     * whole-rule SKIP with the union reason; a level below the run threshold is not asked.
     */
    @Nested
    class PerLevelHierarchySkip
    {

        private static final String HIERARCHY = "not valid_external_dictionary_hierarchy(AEHLT,"
                + " AESOC, external_dictionary_type=\\\"meddra\\\")";

        private static final String REASON = "Rule skipped \u2014 external dictionary meddra cannot"
                + " answer the HLT \u2192 SOC hierarchy: its house file has no level-scoped hierarchy"
                + " (hierarchy_by_level) \u2014 it was converted before this release; re-install"
                + " meddra to re-convert it (the rule needs this external dictionary)";

        private ObjectNode stale()
        {
            ObjectNode legacy = converted.deepCopy();
            legacy.remove("hierarchy_by_level");
            return legacy;
        }


        private IDataTable ae()
        {
            return RealTables.of("AE").str("USUBJID", "1", "2", "3", "4")
                    .str("A", "x", "y", "y", "y").str("AGE", "31", "32", "33", "34")
                    .str("AEHLT", "Beta", "Beta", "Hlt One", "Hlt Two")
                    .str("AEDECOD", "Alpha", "Beta", "Gamma", "Nope")
                    .str("AESOC", "Soc Two", "Soc One", "Soc One", "Soc One").build();
        }


        /** A two-level rule; {@code aBindings} is the JSON array text or {@code null}. */
        private String twoLevels(String aError, String aWarning, @Nullable String aBindings)
        {
            return "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"E4\"},\"Sensitivity\":\"Record\","
                    + "\"Scope\":{\"Domains\":{\"Include\":[\"ALL\"]}},"
                    + (aBindings == null ? "" : "\"Bindings\":" + aBindings + ",")
                    + "\"Check\":{\"ERROR\":{\"expression\":\"" + aError + "\"},"
                    + "\"WARNING\":{\"expression\":\"" + aWarning + "\"}},"
                    + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}";
        }


        private RuleExecutionResult run(String aPackage, IDataTable aTable, ObjectNode aDictionary,
                Set<String> aReported, Severity aThreshold)
            throws IOException
        {
            Rule rule = RulePackageLoader
                    .loadFromString(net.cumba.corej.core.KeyedJoinFixtures.declared(aPackage))
                    .getRules().get("x");
            assertNotNull(rule, "the rule loads");
            assertNull(rule.getLoadError(), rule.getLoadError());
            RuntimeDictionaryProvider dicts = new RuntimeDictionaryProvider(
                    Map.of("meddra", ValueMapDictionary.parse(aDictionary)));
            return RuleRunnerCalls.execute(rule, aTable,
                    name -> name.equals(aTable.getMetaData().getName()) ? aTable : null, null, null,
                    null, null, Integer.MAX_VALUE, null, dicts, null, aReported, Set.of(),
                    aThreshold);
        }


        private List<Long> rows(RuleExecutionResult aResult)
        {
            List<Long> rows = new ArrayList<>();
            aResult.getViolations().forEach(v -> rows.add(v.getRowNumber()));
            return rows;
        }


        /** (1) The stale file: the ERROR level evaluates, the WARNING level is skipped. */
        @Test
        void aGappedWarningLevelLeavesTheErrorLevelEvaluating() throws IOException
        {
            RuleExecutionResult r;
            try (LoggerCapture log = RuleRunnerLogLines.capture())
            {
                r = run(twoLevels("A == \\\"x\\\"", HIERARCHY, null), ae(), stale(), Set.of(),
                        Severity.WARNING);
                // CJ-2 W4: the skipped level is announced on the run log (INFO), naming the rule
                assertEquals(List.of(List.of("E4", SKIPPED_WARNING_LEVEL)),
                        RuleRunnerLogLines.at(log, Level.INFO), log.messages()::toString);
            }
            assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
            assertEquals(List.of(1L), rows(r),
                    "the ERROR finding only — the WARNING level cannot be answered and is skipped");
            // review fold M1 (E4): the skip leaves a trace on the EXECUTED result — its status
            // message names the skipped level and the reason (no silent false assurance)
            assertEquals(SKIPPED_WARNING_LEVEL, r.getStatusMessage());
        }

        /** The EXECUTED result's status message when the WARNING level alone was skipped. */
        private static final String SKIPPED_WARNING_LEVEL = "Rule executed; check level WARNING"
                + " skipped — " + REASON.substring("Rule skipped — ".length());

        /**
         * (1b) Review fold M1 (E4): the levels swapped — the ERROR level reads the hierarchy, the
         * WARNING level is {@code A == "x"} — used to report EXECUTED with the WARNING finding and
         * no trace that the ERROR-worthy check never ran (first-claim then reports the record at
         * WARNING). The result stays EXECUTED (the WARNING level did evaluate) and its status
         * message names the skipped ERROR level and its reason.
         */
        @Test
        void aGappedErrorLevelIsNamedOnTheExecutedResult() throws IOException
        {
            RuleExecutionResult r = run(twoLevels(HIERARCHY, "A == \\\"x\\\"", null), ae(), stale(),
                    Set.of(), Severity.WARNING);
            assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
            assertEquals(List.of(1L), rows(r), "the WARNING level's finding");
            assertEquals(Severity.WARNING, r.getViolations().getFirst().getLevel());
            assertEquals("Rule executed; check level ERROR skipped — "
                    + REASON.substring("Rule skipped — ".length()), r.getStatusMessage());
        }


        /** (2) The call in every level: every runnable level gapped ⇒ SKIPPED, the exact reason. */
        @Test
        void everyLevelGappedSkipsTheRuleWithTheReason() throws IOException
        {
            RuleExecutionResult r = run(twoLevels(HIERARCHY, HIERARCHY, null), ae(), stale(),
                    Set.of(), Severity.WARNING);
            assertEquals(RuleExecutionStatus.SKIPPED, r.getStatus(), r.getStatusMessage());
            assertEquals(REASON, r.getStatusMessage());
        }


        /** (3) The call in a binding: a binding is read by any level — the whole rule skips. */
        @Test
        void aGappedBindingSkipsTheWholeRule() throws IOException
        {
            String bindings = "[{\"name\":\"$p\",\"expression\":"
                    + "\"valid_external_dictionary_hierarchy(AEHLT, AESOC,"
                    + " external_dictionary_type=\\\"meddra\\\")\"}]";
            RuleExecutionResult r = run(twoLevels("A == \\\"x\\\"", "$p == false", bindings), ae(),
                    stale(), Set.of(), Severity.WARNING);
            assertEquals(RuleExecutionStatus.SKIPPED, r.getStatus(), r.getStatusMessage());
            assertEquals(REASON, r.getStatusMessage());
        }


        /** (4) The healthy file: both levels evaluate; the union of their rows is reported. */
        @Test
        void aHealthyFileEvaluatesBothLevels() throws IOException
        {
            List<Long> hierarchyRows = fired(ae(), "AEHLT, AESOC", converted);
            assertFalse(hierarchyRows.isEmpty(), "the fixture's WARNING level has findings");
            RuleExecutionResult r = run(twoLevels("A == \\\"x\\\"", HIERARCHY, null), ae(),
                    converted, Set.of(), Severity.WARNING);
            assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
            Set<Long> expected = new java.util.TreeSet<>(hierarchyRows);
            expected.add(1L); // the ERROR level's row (A == "x"), 1-based like getRowNumber()
            assertEquals(expected, new java.util.TreeSet<>(rows(r)));
        }


        /** (5) The WARNING level below the run threshold is not asked: no gap, no SKIP. */
        @Test
        void aLevelBelowTheRunThresholdIsNotAsked() throws IOException
        {
            RuleExecutionResult r;
            try (LoggerCapture log = RuleRunnerLogLines.capture())
            {
                r = run(twoLevels("A == \\\"x\\\"", HIERARCHY, null), ae(), stale(), Set.of(),
                        Severity.ERROR);
                // CJ-2 W4: and nothing is announced either
                assertEquals(List.of(), RuleRunnerLogLines.at(log, Level.INFO),
                        log.messages()::toString);
            }
            assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
            assertEquals(List.of(1L), rows(r));
            // a level not asked is not a skipped level: nothing to report (review fold M1)
            assertNull(r.getStatusMessage(), r.getStatusMessage());
        }


        /**
         * (6) The ERROR level collapsed by an absent, reported dataset (Fix #222) and the WARNING
         * level gapped: nothing evaluates ⇒ SKIPPED, and the reason is the hierarchy gap.
         */
        @Test
        void aCollapsedErrorLevelAndAGappedWarningLevelSkipWithTheHierarchyReason()
            throws IOException
        {
            RuleExecutionResult r = run(
                    twoLevels("not empty(AGE) and AGE != DM.AGE", HIERARCHY, null), ae(), stale(),
                    Set.of("DM"), Severity.WARNING);
            assertEquals(RuleExecutionStatus.SKIPPED, r.getStatus(), r.getStatusMessage());
            assertEquals(REASON, r.getStatusMessage());
        }
    }

}
