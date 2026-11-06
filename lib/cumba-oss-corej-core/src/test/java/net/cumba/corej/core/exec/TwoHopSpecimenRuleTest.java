package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-engine-two-hop-sided-group-key} section 4 rows 3, 3v and 4 through
 * {@code RuleRunner}: the BE-hosted check a sided qualified left makes possible (SK-D8, G-413)
 * beside the RELSPEC-hosted text {@code COREJ-SDTM-3707} / {@code 3708} ship today, on real BE and
 * RELSPEC tables in SDTMIG 3.4 BE Example 2's shape (specimen {@code S1} collected, then
 * {@code S1 → S2 → S3 → S4}).
 *
 * <p>
 * SDTMIG 3.4 BE Assumption 6b (p. 144): <i>"BEDTC values for extracted or otherwise derived
 * specimens are copied from that of the parent specimen."</i> The BE-hosted form names the BE
 * record of each derived specimen whose own value differs from its parent's; the RELSPEC-hosted
 * form names the RELSPEC record that links the two. ⚑ The visit arm is pinned only on data where
 * the direct parent and the originally collected specimen agree (round 1 M3 (a)): which of the two
 * the visit arms compare against is rule round R's (E10-R1-Q1), not the engine's.
 * </p>
 */
class TwoHopSpecimenRuleTest
{

    private static final String COLLECTED = "2005-03-19";

    private static final String LATER = "2005-03-25";

    private static String esc(String s)
    {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }


    private static Rule load(String scope, String head, String check, String output,
            String... bindings)
    {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < bindings.length; i += 2)
        {
            b.append(i == 0 ? "" : ",").append("{\"name\":\"").append(bindings[i])
                    .append("\",\"expression\":\"").append(esc(bindings[i + 1])).append("\"}");
        }
        String json = "{\"rules\":{\"T\":{\"Core\":{\"Id\":\"T-2H\"},\"Sensitivity\":\"Record\","
                + "\"Scope\":{\"Domains\":{\"Include\":[\"" + scope + "\"]}}," + head
                + ",\"Bindings\":[" + b + "],\"Check\":{\"expression\":\"" + esc(check)
                + "\"},\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\",\"" + output
                + "\"]}}}}";
        try
        {
            Rule rule = RulePackageLoader.loadFromString(json).getRules().get("T");
            assertNull(rule.getLoadError(), rule.getLoadError());
            return rule;
        }
        catch (java.io.IOException e)
        {
            throw new IllegalArgumentException(e);
        }
    }


    /** SK-D8: hosted on BE, the parent read through the joined RELSPEC record. */
    private static Rule beHosted(String variable)
    {
        String parent = "$parent_" + variable.toLowerCase(java.util.Locale.ROOT);
        return load("BE", "\"Requirements\":{\"Variables\":{\"All\":[\"USUBJID\",\"BEREFID\",\""
                + variable + "\",\"RELSPEC.PARENT\"],\"All_Or_None\":[[\"USUBJID\","
                + "\"RELSPEC.USUBJID\"],[\"BEREFID\",\"RELSPEC.REFID\"]]},\"Datasets\":"
                + "[\"RELSPEC\"]},\"Match_Datasets\":[{\"Name\":\"RELSPEC\",\"Keys\":[\"USUBJID\","
                + "{\"left\":\"BEREFID\",\"right\":\"REFID\"}]}]",
                "not empty(RELSPEC.PARENT) and not empty(" + variable + ") and not empty(" + parent
                        + ") and " + variable + " != " + parent,
                "BEREFID", parent,
                "read_value(" + variable + ", domain=\"BE\", group=[USUBJID, {left: RELSPEC.PARENT,"
                        + " right: BEREFID}], mode=\"MAX\")");
    }


    /** The shipped {@code COREJ-SDTM-3707} / {@code 3708} text, hosted on RELSPEC. */
    private static Rule relspecHosted(String variable)
    {
        String x = variable.toLowerCase(java.util.Locale.ROOT);
        return load("RELSPEC", "\"Requirements\":{\"Variables\":{\"All\":[\"USUBJID\",\"REFID\","
                + "\"PARENT\",\"BE.BEREFID\",\"BE." + variable + "\"]},\"Datasets\":[\"BE\"]}",
                "not empty(PARENT) and not empty($child_" + x + ") and not empty($parent_" + x
                        + ") and $child_" + x + " != $parent_" + x,
                "REFID", "$child_" + x,
                "read_value(" + variable + ", domain=\"BE\", group=[USUBJID, {left: REFID, right:"
                        + " BEREFID}], mode=\"MAX\")",
                "$parent_" + x, "read_value(" + variable + ", domain=\"BE\", group=[USUBJID, {left:"
                        + " PARENT, right: BEREFID}], mode=\"MAX\")");
    }


    private static IDataTable be(String s3Bedtc, double s4Visit)
    {
        return RealTables.of("BE").str("USUBJID", "P1", "P1", "P1", "P1")
                .str("BEREFID", "S1", "S2", "S3", "S4")
                .str("BEDTC", COLLECTED, COLLECTED, s3Bedtc, COLLECTED)
                .dbl("VISITNUM", 1.0, 1.0, 1.0, s4Visit).build();
    }


    private static IDataTable relspec()
    {
        return RealTables.of("RELSPEC").str("USUBJID", "P1", "P1", "P1", "P1")
                .str("REFID", "S1", "S2", "S3", "S4").str("PARENT", "", "S1", "S2", "S3").build();
    }


    /** The named records ({@code column}) of the findings, sorted. */
    private static List<String> named(Rule rule, IDataTable primary, IDataTable other,
            String column)
    {
        RuleExecutionResult res = RuleRunnerCalls.execute(rule, primary,
                RealTables.inventoryOf(primary, other));
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(), res.getStatusMessage());
        List<String> out = new ArrayList<>();
        res.getViolations().forEach(v -> out.add(v.getValues().get(column)));
        out.sort(null);
        return out;
    }


    /**
     * Row 3: {@code S3}'s BEDTC differs from its parent {@code S2}'s, and {@code S4}'s from its
     * parent {@code S3}'s — 6b copies BEDTC from the PARENT, so the cascade is the IG's own
     * wording. The findings name the BE records; corrected, the check is silent.
     */
    @Test
    void theBeHostedCheckNamesTheDerivedSpecimensBeRecords()
    {
        assertEquals(List.of("S3", "S4"),
                named(beHosted("BEDTC"), be(LATER, 1.0), relspec(), "BEREFID"));
        assertEquals(List.of(), named(beHosted("BEDTC"), be(COLLECTED, 1.0), relspec(), "BEREFID"));
    }


    /**
     * Row 3v: a numeric MAX, on data where only the last generation differs ({@code S1}–{@code S3}
     * VISITNUM 1, {@code S4} 2) — direct parent and root agree, so nothing about the visit arms'
     * cascade is pinned here.
     */
    @Test
    void theBeHostedVisitCheckNamesTheLastGenerationOnly()
    {
        assertEquals(List.of("S4"),
                named(beHosted("VISITNUM"), be(COLLECTED, 2.0), relspec(), "BEREFID"));
        assertEquals(List.of(),
                named(beHosted("VISITNUM"), be(COLLECTED, 1.0), relspec(), "BEREFID"));
    }


    /**
     * Row 4: the shipped RELSPEC-hosted text on the same data fires on the RELSPEC records that
     * link the specimens — the placement the re-host of rule round R changes (a pin of today's).
     */
    @Test
    void theShippedRelspecHostedTextNamesTheLinkingRelspecRecords()
    {
        assertEquals(List.of("S3", "S4"),
                named(relspecHosted("BEDTC"), relspec(), be(LATER, 1.0), "REFID"));
        assertEquals(List.of("S4"),
                named(relspecHosted("VISITNUM"), relspec(), be(COLLECTED, 2.0), "REFID"));
    }
}
