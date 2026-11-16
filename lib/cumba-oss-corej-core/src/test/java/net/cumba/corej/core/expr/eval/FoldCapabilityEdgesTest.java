package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.RuleSpecialiser;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * {@link FoldCapability#triggers} — the edges of EF4 (b)'s joint-fold gate the shape tests of
 * {@code FoldCapabilityTest} leave open: the enumeration at exactly the trigger cap, a killer that
 * is not the first bit of the assignment, and a presence fact about a GATED column, which the gate
 * decides and never enumerates.
 */
class FoldCapabilityEdgesTest
{

    private static final String PAIR = "(not empty(AETERM) and empty(AEBDSYCD)"
            + " or empty(AETERM) and not empty(AEBDSYCD))";

    private static Rule record(String check, String requirements) throws IOException
    {
        String json = "{\"rules\":{\"x\":{\"Core\":{\"Id\":\"T-FCE\"},"
                + "\"Sensitivity\":\"Record\",\"Scope\":{\"Domains\":{\"Include\":[\"AE\"]}},"
                + (requirements.isEmpty() ? ""
                        : "\"Requirements\":{\"Variables\":" + requirements + "},")
                + "\"Check\":{\"expression\":\"" + check + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"AETERM\"]}}}}";
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("x");
        assertNotNull(rule, "the fixture must bind");
        return rule;
    }


    /** The census triggers of {@code rule} on AE: the gated columns present, every other absent. */
    private static FoldCapability.Triggers triggers(Rule rule)
    {
        Rule spec = Objects.requireNonNull(RuleSpecialiser.specialise(rule, null, "AE"));
        MockTable table = MockTable.of().name("AE").col("ZZZCENSUS", "v");
        for (String gated : FoldCapability.guaranteedPresent(spec, "AE"))
        {
            table.col(gated, "v");
        }
        EvaluationContext ctx = FoldCapability.censusContext(spec, table.build(), "AE");
        return FoldCapability.triggers(spec, ctx,
                EmptyColumnCollapse.resolveKeepRowFindings(spec.getOutcome(), ctx));
    }


    private static String killers(int aCount)
    {
        StringBuilder facts = new StringBuilder();
        for (int i = 1; i <= aCount; i++)
        {
            facts.append(i > 1 ? " or " : "").append("var_exists(\\\"Z").append(i).append("\\\")");
        }
        return facts.toString();
    }


    /**
     * At exactly {@link FoldCapability#TRIGGER_ENUMERATION_CAP} branch-killers the gate still
     * enumerates ({@code size > cap} stands the triggers only ABOVE it): the pair whose joint blank
     * fold is FALSE under every assignment keeps no trigger. Bounded: 2^cap assignments.
     */
    @Test
    void atExactlyTheTriggerCapTheGateStillEnumerates() throws IOException
    {
        Rule rule = record("(" + killers(FoldCapability.TRIGGER_ENUMERATION_CAP) + ") and " + PAIR,
                "");
        FoldCapability.Triggers judged = assertTimeoutPreemptively(Duration.ofSeconds(60),
                () -> triggers(rule));
        assertFalse(judged.any(), "at the cap the pair is judged, and judged FALSE: " + judged);
    }


    /**
     * Each branch-killer reads its OWN bit of the assignment: the second killer ({@code Z2}, bit 1)
     * is the only one that makes the trigger arm live, so an assignment space where bit 1 never
     * reads TRUE would drop the trigger. The first killer is a tautology, enumerated but deciding
     * nothing.
     */
    @Test
    void aKillerAtBitOneIsEnumeratedTrue() throws IOException
    {
        String z1 = "var_exists(\\\"Z1\\\")";
        String z2 = "var_exists(\\\"Z2\\\")";
        String check = "(" + z1 + " or not " + z1 + ") and (" + z2 + " and empty(AEBDSYCD) or not "
                + z2 + " and " + PAIR + ")";
        FoldCapability.Triggers t = triggers(record(check, ""));
        assertTrue(t.blank().containsKey("AEBDSYCD"),
                "with Z2 present the lone empty(AEBDSYCD) arm reports: " + t);
        // the control: the same rule without the Z2 arm has no trigger
        assertFalse(triggers(record("(" + z1 + " or not " + z1 + ") and " + PAIR, "")).any());
    }


    /**
     * A presence fact about a GATED column ({@code Requirements.Variables} All) is TRUE in every
     * dataset the rule runs on: the gate decides it and never enumerates it FALSE. Here only its
     * FALSE side would leave the lone {@code empty(AEDECOD)} arm live; with it TRUE the live arm is
     * the pair, FALSE with both its columns blank — so no trigger at all.
     */
    @Test
    void aGatedPresenceFactIsDecidedNotEnumerated() throws IOException
    {
        String fact = "var_exists(\\\"AESEV\\\")";
        FoldCapability.Triggers t = triggers(
                record(fact + " and " + PAIR + " or not " + fact + " and empty(AEDECOD)",
                        "{\"All\":[\"AESEV\"]}"));
        assertEquals(Map.of(), t.blank(), "the gated fact kills the empty(AEDECOD) arm: " + t);
        // the control: ungated, the fact is enumerated and its FALSE side keeps the triggers
        FoldCapability.Triggers ungated = triggers(
                record(fact + " and " + PAIR + " or not " + fact + " and empty(AEDECOD)", ""));
        assertEquals(Set.of("AETERM", "AEBDSYCD", "AEDECOD"), ungated.blank().keySet(),
                ungated.toString());
    }
}
