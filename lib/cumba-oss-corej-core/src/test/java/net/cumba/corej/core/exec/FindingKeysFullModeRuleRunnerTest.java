package net.cumba.corej.core.exec;

import static net.cumba.datatable.testkit.TestMetadataFixtures.column;
import static net.cumba.datatable.testkit.TestMetadataFixtures.lib;
import static net.cumba.datatable.testkit.TestMetadataFixtures.table;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-bugfix-finding-keys-null-role} T3: with finding keys {@code FULL}, a firing row-based
 * rule keeps its findings on the two inputs that ended it as an ERROR — a run without a metadata
 * store (a degraded provider over a data-derived study, whose columns declare no role) and an
 * ADaM-shaped store answer (no {@code role} on any row). Both the unified and the grouped execution
 * paths resolve the record key ({@code RuleRunner.keySpecFor}), so both are pinned.
 *
 * <p>
 * EC-40: key resolution is report enrichment and never changes a verdict — each case also runs with
 * keys {@code OFF} and must report the same findings.
 * </p>
 *
 * <p>
 * ⚠ No single planted control reds the degraded case alone: FK-1 (the answerability gate) keeps a
 * degraded provider out of the NATURAL tier, so FK-2's null check is not reached there, and FK-2
 * alone would let the walk complete without a key. The ADaM-shaped case reaches the tier with an
 * answerable provider, so it reds when FK-2's check at
 * {@code RecordKeyResolver.isNaturalKeyOrTopic} is removed.
 * </p>
 */
class FindingKeysFullModeRuleRunnerTest
{

    private @Nullable String previousMode;

    @BeforeEach
    void rememberMode()
    {
        previousMode = System.getProperty(FindingKeyMode.PROP);
    }


    @AfterEach
    void restoreMode()
    {
        if (previousMode == null)
        {
            System.clearProperty(FindingKeyMode.PROP);
        }
        else
        {
            System.setProperty(FindingKeyMode.PROP, previousMode);
        }
    }


    private static Rule load(String aRuleJson) throws Exception
    {
        Rule rule = RulePackageLoader.loadFromString("{\"rules\":{\"R1\":" + aRuleJson + "}}")
                .getRules().get("R1");
        assertNull(rule.getLoadError(), "rule must load cleanly: " + rule.getLoadError());
        return rule;
    }


    /** Row-based, unified path: one finding per SEVERE row. */
    private static Rule unifiedRule() throws Exception
    {
        return load("""
                {"Core":{"Id":"R1"},
                 "Check":{"expression":"AESEV == \\"SEVERE\\""},
                 "Outcome":{"Message":"m","Output_Variables":["AESEV"]}}""");
    }


    /** Grouped path: one finding per subject with a SEVERE row. */
    private static Rule groupedRule() throws Exception
    {
        return load("""
                {"Core":{"Id":"R1"},"Sensitivity":"Group",
                 "Grouping":{"Variables":["USUBJID"]},
                 "Check":{"expression":"AESEV == \\"SEVERE\\""},
                 "Outcome":{"Message":"m","Output_Variables":["AESEV"]}}""");
    }


    private static IDataTable ae(String aName, String aSeq)
    {
        return MockTable.of().col("USUBJID", "S1", "S1", "S2").col(aSeq, "1", "2", "1")
                .col("AETERM", "A", "B", "C").col("AESEV", "SEVERE", "MILD", "SEVERE").name(aName)
                .build();
    }


    /** The study library of an XPT / Dataset-JSON study: columns, but no role on any. */
    private static IMetadataLibrary dataDerivedStudy()
    {
        return lib("study")
                .table(table("AE").column(column("USUBJID", 0, DataValueType.STRING).build())
                        .column(column("AESEQ", 1, DataValueType.STRING).build())
                        .column(column("AETERM", 2, DataValueType.STRING).build())
                        .column(column("AESEV", 3, DataValueType.STRING).build()).build())
                .build();
    }


    /** The no-store run's provider (non-null, degraded). */
    private static MetadataProvider noStore()
    {
        return MetadataLibraryProvider.degraded(dataDerivedStudy(), new IOException("no store"),
                LibraryAnswerability.NO_STORE_CONFIGURED);
    }


    /** A store's answer for an ADaM dataset: the variables, none carrying a role. */
    private static MetadataProvider adamStore()
    {
        return new VariableRowsLibrary(List.of(Map.of("name", "USUBJID"), Map.of("name", "ASEQ"),
                Map.of("name", "AESEV")));
    }


    private static RuleExecutionResult run(Rule aRule, IDataTable aTable, MetadataProvider aLibrary,
            String aMode)
    {
        System.setProperty(FindingKeyMode.PROP, aMode);
        return RuleRunnerCalls.execute(aRule, aTable,
                name -> aTable.getMetaData().getName().equals(name) ? aTable : null, null,
                aLibrary);
    }


    private static void assertFindingsKept(Rule aRule, IDataTable aTable, MetadataProvider aLibrary,
            int aExpected)
    {
        RuleExecutionResult full = run(aRule, aTable, aLibrary, "full");
        assertEquals(RuleExecutionStatus.EXECUTED, full.getStatus(),
                () -> "FULL keys must not turn a firing rule into an error: "
                        + full.getStatusMessage());
        assertEquals(aExpected, full.getViolations().size());
        for (Violation v : full.getViolations())
        {
            assertTrue(v.getKeys().isEmpty(),
                    "no tier answers here: no Define, no structural shape, no NATURAL key");
        }
        RuleExecutionResult off = run(aRule, aTable, aLibrary, "off");
        assertEquals(RuleExecutionStatus.EXECUTED, off.getStatus());
        assertEquals(off.getViolations().size(), full.getViolations().size(),
                "EC-40: key resolution never changes a verdict");
    }


    @Test
    void unifiedRuleWithoutAStoreKeepsItsFindings() throws Exception
    {
        assertFindingsKept(unifiedRule(), ae("AE", "AESEQ"), noStore(), 2);
    }


    @Test
    void groupedRuleWithoutAStoreKeepsItsFindings() throws Exception
    {
        assertFindingsKept(groupedRule(), ae("AE", "AESEQ"), noStore(), 2);
    }


    @Test
    void unifiedRuleOnRolelessAdamLibraryRowsKeepsItsFindings() throws Exception
    {
        assertFindingsKept(unifiedRule(), ae("ADAE", "ASEQ"), adamStore(), 2);
    }


    @Test
    void groupedRuleOnRolelessAdamLibraryRowsKeepsItsFindings() throws Exception
    {
        assertFindingsKept(groupedRule(), ae("ADAE", "ASEQ"), adamStore(), 2);
    }

}
