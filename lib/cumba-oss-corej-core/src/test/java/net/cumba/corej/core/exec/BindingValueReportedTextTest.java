package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RulePackage;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * Sink A of {@code PLAN-corej-memory-footprint} (§2.1): a dataset-level list binding reported by
 * every finding of an execution — the CDISC-CG0029 / CG0147 shape, {@code Output_Variables:
 * [$dm_usubjid]} with {@code $dm_usubjid = distinct(USUBJID, domain="DM")} — is rendered once per
 * (rule × dataset) execution, and every finding holds the <em>same</em> {@code String} instance. On
 * a big study that list was ~150 KB per finding, kept for the whole run (1.47 GB at the OOM). The
 * text is unchanged except for the MO3 (b) cap: at most 20 elements, then {@code , … (n more)}.
 */
class BindingValueReportedTextTest
{

    private static final String BINDING = "$dm_usubjid";

    @Test
    void everyFindingOfAnExecutionSharesOneRenderingOfTheSubjectList()
    {
        RuleExecutionResult result = run(dm(5), ae("X1", "X2", "X3"));
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        List<Violation> violations = result.getViolations();
        assertEquals(3, violations.size(), "each AE subject outside DM fires");
        String first = violations.get(0).getValues().get(BINDING);
        assertEquals("[S01, S02, S03, S04, S05]", first, "the text is the list's rendering");
        for (Violation v : violations)
        {
            assertSame(first, v.getValues().get(BINDING),
                    "one String instance for the whole execution, not one copy per finding");
        }
        // the per-row column next to it is still each finding's own cell
        assertEquals(List.of("X1", "X2", "X3"),
                violations.stream().map(v -> v.getValues().get("USUBJID")).toList());
    }


    @Test
    void aSecondExecutionRendersAgain()
    {
        String a = run(dm(3), ae("X1")).getViolations().get(0).getValues().get(BINDING);
        String b = run(dm(3), ae("X1")).getViolations().get(0).getValues().get(BINDING);
        assertEquals(a, b);
        assertNotSame(a, b, "the rendering lives in the execution's binding value, not globally");
    }


    @Test
    void aListLongerThanTwentyElementsPrintsTwentyAndTheRemainder()
    {
        RuleExecutionResult result = run(dm(25), ae("X1", "X2"));
        StringJoiner first20 = new StringJoiner(", ", "[", ", … (5 more)]");
        for (int i = 1; i <= 20; i++)
        {
            first20.add(String.format(java.util.Locale.ROOT, "S%02d", i));
        }
        List<String> texts = new ArrayList<>();
        for (Violation v : result.getViolations())
        {
            texts.add(v.getValues().get(BINDING));
        }
        assertEquals(List.of(first20.toString(), first20.toString()), texts);
        assertSame(texts.get(0), texts.get(1));
    }

    // -----------------------------------------------------------------------
    // fixtures
    // -----------------------------------------------------------------------


    private static RuleExecutionResult run(IDataTable dm, IDataTable ae)
    {
        return RuleRunnerCalls.execute(rule(), ae, name ->
        {
            for (IDataTable t : List.of(dm, ae))
            {
                if (t.getMetaData().getName().equalsIgnoreCase(name))
                {
                    return t;
                }
            }
            return null;
        });
    }


    private static Rule rule()
    {
        try
        {
            RulePackage pkg = RulePackageLoader.loadFromString("{\"rules\":{\"X-1\":{"
                    + "\"Core\":{\"Id\":\"X-1\"}," + "\"Bindings\":[{\"name\":\"" + BINDING
                    + "\",\"expression\":" + "\"distinct(USUBJID, domain=\\\"DM\\\")\"}],"
                    + "\"Check\":{\"expression\":\"USUBJID not in " + BINDING + "\"},"
                    + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"" + BINDING
                    + "\",\"USUBJID\"]}}}}");
            Rule rule = pkg.getRules().get("X-1");
            assertNull(rule.getLoadError(), () -> "fixture rule loads: " + rule.getLoadError());
            return rule;
        }
        catch (Exception e)
        {
            throw new IllegalArgumentException("bad test fixture", e);
        }
    }


    private static IDataTable dm(int subjects)
    {
        String[] domain = new String[subjects];
        String[] ids = new String[subjects];
        for (int i = 0; i < subjects; i++)
        {
            domain[i] = "DM";
            ids[i] = String.format(java.util.Locale.ROOT, "S%02d", i + 1);
        }
        return RealTableFixture.of("DM").str("DOMAIN", domain).str("USUBJID", ids).build();
    }


    private static IDataTable ae(String... subjects)
    {
        String[] domain = new String[subjects.length];
        java.util.Arrays.fill(domain, "AE");
        return RealTableFixture.of("AE").str("DOMAIN", domain).str("USUBJID", subjects).build();
    }

}
