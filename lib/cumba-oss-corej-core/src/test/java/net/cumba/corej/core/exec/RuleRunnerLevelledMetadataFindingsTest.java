package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.report.Severity;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * A multi-level rule takes its first-claim decision on every finding's unit stamp
 * ({@code RuleRunner.FindingUnit.of}): the metadata paths — the broadcast dataset verdict, the
 * per-variable finding over the data columns and over the Define ItemDefs, with and without an
 * {@code Output_Variables} projection — must stamp their findings, and a unit the stricter level
 * claimed is not reported again by the weaker one.
 */
class RuleRunnerLevelledMetadataFindingsTest
{

    /** Loads one rule whose Check declares an ERROR and an INFO level. */
    private static Rule levelled(String aId, String aError, String aInfo, String aExtra)
    {
        return levelled(aId, aError, aInfo, aExtra, "");
    }


    /** As above, {@code aOutcome} appended to the Outcome object (a leading comma included). */
    private static Rule levelled(String aId, String aError, String aInfo, String aExtra,
            String aOutcome)
    {
        String body = "{\"Core\":{\"Id\":\"" + aId + "\"}," + aExtra
                + "\"Scope\":{\"Domains\":{\"Include\":[\"EX\"]}},\"Check\":{\"ERROR\":"
                + "{\"expression\":\"" + aError.replace("\"", "\\\"") + "\"},\"INFO\":"
                + "{\"expression\":\"" + aInfo.replace("\"", "\\\"") + "\"}},"
                + "\"Outcome\":{\"Message\":\"m\"" + aOutcome + "}}";
        Rule rule;
        try
        {
            rule = RulePackageLoader.loadFromString("{\"rules\":{\"" + aId + "\":" + body + "}}")
                    .getRules().get(aId);
        }
        catch (java.io.IOException e)
        {
            throw new IllegalArgumentException(e);
        }
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private static IDataTable ex()
    {
        return MockTable.of().name("EX").col("EXDOSE", "1", "0").col("EXTRT", "A", "")
                .colMeta("EXDOSE", "Dose", 8, "").colMeta("EXTRT", "Treatment", 40, "").build();
    }


    private static DatasetResolver with(IDataTable aTable)
    {
        return name -> aTable.getMetaData().getName().equals(name) ? aTable : null;
    }


    /** Runs {@code aRule} with every level at or above INFO runnable. */
    private static RuleExecutionResult run(Rule aRule, @Nullable MetadataProvider aDefine)
    {
        return RuleRunnerCalls.execute(aRule, ex(), with(ex()), "EX", null, null, aDefine,
                Integer.MAX_VALUE, null, null, null, Set.of(), Set.of(), Severity.INFO);
    }


    private static List<String> levelsOf(RuleExecutionResult aResult)
    {
        return aResult.getViolations().stream().map(v -> String.valueOf(v.getLevel())).toList();
    }


    /**
     * The dataset verdict of a levelled rule — the fold's and the broadcast metadata Check's (a
     * Define read the fold leaves undecided) — is stamped with the dataset unit: both levels hold,
     * the ERROR level claims the dataset, the INFO level adds nothing.
     */
    @Test
    void aLevelledDatasetVerdictIsClaimedOnceByTheStricterLevel()
    {
        MetadataProvider define = new StubMetadataProvider().variable("EX",
                Map.of("name", "EXDOSE", "label", "Dose"));
        for (String[] levels : List.of(new String[]
        {
                "ds_exists(\"EX\")", "record_count() > 0"
        }, new String[]
        {
                "var_label(\"EXDOSE\", \"DEFINE\") == \"Dose\"",
                "var_label(\"EXDOSE\", \"DEFINE\") != \"\""
        }))
        {
            Rule rule = levelled("LV-DS", levels[0], levels[1], "");
            RuleExecutionResult result = run(rule, define);
            assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(),
                    result.getStatusMessage());
            assertEquals(List.of(String.valueOf(Severity.ERROR)), levelsOf(result), levels[0]);
            assertEquals(Violation.NO_ROW, result.getViolations().getFirst().getRow());
        }
    }


    /**
     * Per-variable findings of a levelled rule (with and without an Output_Variables projection)
     * are stamped per column: the ERROR level claims EXDOSE, the INFO level adds only EXTRT.
     */
    @Test
    void aLevelledPerVariableFindingIsClaimedPerColumn()
    {
        for (boolean projected : new boolean[]
        {
                true, false
        })
        {
            Rule rule = levelled("LV-VAR", "var_label(\"DATA\") == \"Dose\"",
                    "var_label(\"DATA\") != \"\"", "\"Sensitivity\":\"Record\",");
            if (!projected)
            {
                // no Output_Variables at all: the metadata default projection
                rule.setEffectiveOutputVariables(List.of());
            }
            RuleExecutionResult result = run(rule, null);
            assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(),
                    result.getStatusMessage());
            assertEquals(List.of(String.valueOf(Severity.ERROR), String.valueOf(Severity.INFO)),
                    levelsOf(result), "projected " + projected);
            assertEquals(List.of("EXDOSE", "EXTRT"), result.getViolations().stream()
                    .map(v -> v.getValues().get("variable_name")).toList());
        }
    }


    /**
     * The Define-universe per-variable findings of a levelled rule are stamped per ItemDef, with
     * and without an Output_Variables projection: the ERROR level claims EXDOSU, the INFO level
     * adds only EXDOSE.
     */
    @Test
    void aLevelledDefineUniverseFindingIsClaimedPerItemDef()
    {
        MetadataProvider define = new StubMetadataProvider()
                .variable("EX", Map.of("name", "EXDOSE", "label", "Dose"))
                .variable("EX", Map.of("name", "EXDOSU", "label", "Dose Units"));
        for (String outputs : List.of("", ",\"Output_Variables\":[\"variable_name\"]"))
        {
            Rule rule = levelled("LV-DEF" + outputs.length(), "not var_exists(varname())",
                    "varname() != \"\"",
                    "\"Sensitivity\":\"Record\",\"Variable_Universe\":\"Define\",", outputs);
            if (outputs.isEmpty())
            {
                // no Output_Variables at all: the Define-with-Library default projection
                rule.setEffectiveOutputVariables(List.of());
            }
            RuleExecutionResult result = run(rule, define);
            assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(),
                    result.getStatusMessage());
            assertEquals(2, result.getViolationCount(), result.getViolations()::toString);
            assertEquals(List.of(String.valueOf(Severity.ERROR), String.valueOf(Severity.INFO)),
                    levelsOf(result), outputs);
            assertEquals(List.of("EXDOSU", "EXDOSE"), result.getViolations().stream()
                    .map(v -> v.getValues().get("variable_name")).toList(), outputs);
        }
    }
}
