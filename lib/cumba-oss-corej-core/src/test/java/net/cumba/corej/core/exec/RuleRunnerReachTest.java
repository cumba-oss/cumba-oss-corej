package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.corej.core.model.TestGrouping;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 W6: {@link RuleRunner} reads the cold baseline left unasserted — the run's Define presence
 * as the convenience entry derives it, and the record key a multi-level and a grouped execution
 * carry.
 */
class RuleRunnerReachTest
{

    private static Rule load(String body) throws IOException
    {
        Rule rule = RulePackageLoader
                .loadFromString("{\"rules\":{\"X\":{\"Core\":{\"Id\":\"W6-RR\"}," + body + "}}}")
                .getRules().get("X");
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    /** SUPPAE-shaped: no sequence variable, so the STRUCTURAL tier keys its records. */
    private static IDataTable suppae()
    {
        return MockTable.of().col("STUDYID", "S", "S").col("RDOMAIN", "AE", "AE")
                .col("USUBJID", "SUBJ-001", "SUBJ-002").col("IDVAR", "AESEQ", "AESEQ")
                .col("IDVARVAL", "3", "7").col("QNAM", "AESOSP", "AESOSP").col("QVAL", "", "Y")
                .name("SUPPAE").build();
    }


    /** Runs {@code body} with {@code corej.findingKeys} set to {@code mode}, then restores it. */
    private static <T> T withKeyMode(String mode, Supplier<T> body)
    {
        String previous = System.getProperty(FindingKeyMode.PROP);
        try
        {
            System.setProperty(FindingKeyMode.PROP, mode);
            return body.get();
        }
        finally
        {
            if (previous != null)
            {
                System.setProperty(FindingKeyMode.PROP, previous);
            }
            else
            {
                System.clearProperty(FindingKeyMode.PROP);
            }
        }
    }


    /**
     * The convenience entry derives the run's Define presence from the provider it is handed:
     * {@code define_available()} answers whether a Define-XML was supplied.
     */
    @Test
    void theDefinePresenceFollowsTheSuppliedDefine() throws IOException
    {
        Rule rule = load("\"Sensitivity\":\"Dataset\","
                + "\"Check\":{\"expression\":\"not define_available()\"},"
                + "\"Outcome\":{\"Message\":\"m\"}");
        IDataTable ae = RealTables.of("AE").str("AETERM", "x").build();
        RuleExecutionResult without = RuleRunnerCalls.execute(rule, ae, _ -> null, "AE", null, null,
                null);
        assertEquals(RuleExecutionStatus.EXECUTED, without.getStatus(), without.getStatusMessage());
        assertEquals(1, without.getViolationCount(), "no Define supplied");
        RuleExecutionResult with = RuleRunnerCalls.execute(rule, ae, _ -> null, "AE", null, null,
                new StubMetadataProvider());
        assertEquals(RuleExecutionStatus.EXECUTED, with.getStatus(), with.getStatusMessage());
        assertEquals(0, with.getViolationCount(), "a Define supplied");
    }


    /**
     * A multi-level rule's result carries the record-key tier its levels resolved — the STRUCTURAL
     * key of a SUPP dataset — never "none".
     */
    @Test
    void aMultiLevelResultCarriesTheResolvedKeySource() throws IOException
    {
        Rule rule = load("\"Sensitivity\":\"Record\",\"Check\":{"
                + "\"ERROR\":{\"expression\":\"empty(QVAL)\"},"
                + "\"INFO\":{\"expression\":\"QVAL == \\\"Y\\\"\",\"Message\":\"w\"}},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"QVAL\"]}");
        RuleExecutionResult result = withKeyMode("define",
                () -> RuleRunnerCalls.execute(rule, suppae(), _ -> null, "SUPPAE", null, null, null,
                        Integer.MAX_VALUE, null, null, null, java.util.Set.of(), java.util.Set.of(),
                        net.cumba.datatable.report.Severity.INFO));
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(2, result.getViolationCount(), result.getViolations()::toString);
        assertEquals(RecordKeyResolver.KeySource.STRUCTURAL, result.getKeySource());
    }


    /** A grouped finding carries the record key of its anchor row (EC-40). */
    @Test
    void aGroupedFindingCarriesItsAnchorsRecordKey() throws IOException
    {
        Rule rule = load("\"Sensitivity\":\"Group\",\"Grouping\":{\"Variables\":[\"USUBJID\"]},"
                + "\"Check\":{\"expression\":\"empty(QVAL)\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}");
        RuleExecutionResult result = withKeyMode("define",
                () -> RuleRunnerCalls.execute(rule, suppae(), _ -> null, "SUPPAE"));
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(1, result.getViolationCount(), result.getViolations()::toString);
        Map<String, String> keys = result.getViolations().get(0).getKeys();
        assertFalse(keys.isEmpty(), "the anchor's structural key");
        assertEquals(Map.of("RDOMAIN", "AE", "IDVAR", "AESEQ", "IDVARVAL", "3", "QNAM", "AESOSP"),
                keys);
        assertEquals(List.of("SUBJ-001"),
                result.getViolations().stream().map(Violation::getUsubjid).toList());
    }


    /**
     * LB's Define: LBSTRESC carries one value-level condition, {@code LBTESTCD EQ GLUC} ⇒ float,
     * length 3, a codelist (the VlmAccessorNativeTest shape).
     */
    private static net.cumba.corej.core.metadata.VlmResolver lbVlm()
    {
        net.cumba.cdisc.define.ItemDef lbtestcd = net.cumba.cdisc.define.ItemDef.builder()
                .oid("IT.LBTESTCD").name("LBTESTCD").dataType("text").build();
        net.cumba.cdisc.define.ItemDef lbstresc = net.cumba.cdisc.define.ItemDef.builder()
                .oid("IT.LBSTRESC").name("LBSTRESC").dataType("text")
                .valueListRef(net.cumba.cdisc.define.ValueListRef.builder()
                        .valueListOID("VL.LBSTRESC").build())
                .build();
        net.cumba.cdisc.define.CodeList cl = net.cumba.cdisc.define.CodeList.builder().oid("CL.U")
                .codeListItems(List.of(
                        net.cumba.cdisc.define.CodeListItem.builder().codedValue("mg/dL").build()))
                .build();
        net.cumba.cdisc.define.ItemDef vlGluc = net.cumba.cdisc.define.ItemDef.builder()
                .oid("IT.LBSTRESC.GLUC").name("SET_GLUC").dataType("float").length(3)
                .codeListRef(
                        net.cumba.cdisc.define.CodeListRef.builder().codeListOID("CL.U").build())
                .build();
        net.cumba.cdisc.define.CheckValue gluc = new net.cumba.cdisc.define.CheckValue();
        gluc.setValue("GLUC");
        net.cumba.cdisc.define.WhereClauseDef wc = net.cumba.cdisc.define.WhereClauseDef.builder()
                .oid("WC.GLUC")
                .rangeChecks(List.of(net.cumba.cdisc.define.RangeCheck.builder().comparator("EQ")
                        .itemOID("IT.LBTESTCD").checkValues(List.of(gluc)).build()))
                .build();
        net.cumba.cdisc.define.ValueListDef vl = net.cumba.cdisc.define.ValueListDef.builder()
                .oid("VL.LBSTRESC")
                .itemRefs(
                        List.of(net.cumba.cdisc.define.ItemRef.builder().itemOID("IT.LBSTRESC.GLUC")
                                .orderNumber(1).mandatory("Yes")
                                .whereClauseRefs(List.of(net.cumba.cdisc.define.WhereClauseRef
                                        .builder().whereClauseOID("WC.GLUC").build()))
                                .build()))
                .build();
        net.cumba.cdisc.define.ItemGroupDef lb = net.cumba.cdisc.define.ItemGroupDef.builder()
                .oid("IG.LB").name("LB").domain("LB")
                .itemRefs(List.of(
                        net.cumba.cdisc.define.ItemRef.builder().itemOID("IT.LBSTRESC").build(),
                        net.cumba.cdisc.define.ItemRef.builder().itemOID("IT.LBTESTCD").build()))
                .build();
        net.cumba.cdisc.define.MetaDataVersion mdv = net.cumba.cdisc.define.MetaDataVersion
                .builder().itemGroupDefs(List.of(lb)).itemDefs(List.of(lbstresc, lbtestcd, vlGluc))
                .valueListDefs(List.of(vl)).whereClauseDefs(List.of(wc)).codeLists(List.of(cl))
                .build();
        return java.util.Objects
                .requireNonNull(net.cumba.corej.core.metadata.VlmResolver.from(mdv));
    }


    /**
     * A per-(variable, row) finding reports a row-varying operand ({@code define_vlm_*}, the VLM of
     * the finding's own record) read AT the finding's row, each in its own rendering — the length
     * as the number 3, the codelist flag as {@code true}, the data type as its text.
     */
    @Test
    void aPerRecordFindingReportsTheRowVaryingVlmOperandsAtItsRow() throws IOException
    {
        Rule rule = load("\"Sensitivity\":\"Record\",\"Check\":{\"expression\":"
                + "\"not empty(vlm_length(varname())) and len(value()) > vlm_length(varname())\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"variable_name\","
                + "\"define_vlm_length\",\"define_vlm_has_codelist\",\"define_vlm_data_type\"]}");
        IDataTable lb = MockTable.of().col("LBTESTCD", "GLUC", "GLUC", "HGB")
                .col("LBSTRESC", "1234", "12", "999999").name("LB").build();
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, lb, _ -> null, "LB", null, null,
                new StubMetadataProvider(), lbVlm());
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(1, result.getViolationCount(), result.getViolations()::toString);
        assertEquals(
                Map.of("variable_name", "LBSTRESC", "variable_value", "1234", "define_vlm_length",
                        "3", "define_vlm_has_codelist", "true", "define_vlm_data_type", "float"),
                result.getViolations().get(0).getValues());
    }


    /**
     * The engine routes a single-level rule on the rule's own evaluation domain — the loader's
     * stored inference ({@code Rule#getEvaluationDomain}), not a re-inference per execution: the
     * same rule after its stored domain is set to the dataset shape reports ONE finding where the
     * row shape reported one per firing row.
     */
    @Test
    void theRunRoutesOnTheRulesStoredEvaluationDomain() throws IOException
    {
        Rule rule = load("\"Sensitivity\":\"Record\",\"Check\":{\"expression\":\"A == \\\"a\\\"\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"A\"]}");
        IDataTable ae = RealTables.of("AE").str("A", "a", "b", "a").build();
        assertEquals(net.cumba.corej.core.expr.eval.Domain.ROW, rule.getEvaluationDomain());
        assertEquals(List.of(0L, 2L), RuleRunnerCalls.execute(rule, ae).getViolations().stream()
                .map(Violation::getRow).toList());
        rule.setEvaluationDomain(net.cumba.corej.core.expr.eval.Domain.DATASET);
        // one finding, and a {} verdict names no row (D-ROW0, FOLD-CORE second fold)
        assertEquals(
                List.of(Violation.NO_ROW), RuleRunnerCalls.execute(rule, ae).getViolations()
                        .stream().map(Violation::getRow).toList(),
                "the second answer follows the stored domain");
    }


    /**
     * A record rule with {@code Message_Folded} over a dataset with NO rows never collapses: the
     * all-blank fold needs a record to read, so the result keeps the rule's own message and no
     * finding (C5).
     */
    @Test
    void aZeroRowDatasetNeverCollapsesUnderMessageFolded() throws IOException
    {
        Rule rule = load(
                "\"Sensitivity\":\"Record\",\"Check\":{\"expression\":\"empty(AEBDSYCD)\"},"
                        + "\"Outcome\":{\"Message\":\"per-row\",\"Message_Folded\":\"folded\","
                        + "\"Output_Variables\":[\"AEBDSYCD\"]}");
        IDataTable empty = RealTables.of("AE").str("USUBJID").str("AEBDSYCD").build();
        assertEquals(0L, empty.getRowCount());
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, empty, _ -> null, "AE");
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(0, result.getViolationCount());
        assertEquals("per-row", result.getMessage());
    }


    /**
     * On the per-(variable, row) path a VAR-only binding reports its value for the finding's
     * column, or — where the column answers none — its typed default: MIS for a length, "" for a
     * label.
     */
    @Test
    void aVariableCursorBindingReportsItsValueOrItsTypedDefaultPerColumn() throws IOException
    {
        IDataTable ae = MockTable.of().col("AETERM", "x", "a").col("AEDECOD", "q", "x").name("AE")
                .colMeta("AEDECOD", "Decod", 0, null).build();
        Rule length = load("\"Sensitivity\":\"Record\",\"Bindings\":[{\"name\":\"$n\","
                + "\"expression\":\"var_length(varname(), \\\"DATA\\\")\"}],"
                + "\"Check\":{\"expression\":\"value() == \\\"x\\\"\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"variable_name\",\"$n\"]}");
        assertEquals(List.of(".", "."), RuleRunnerCalls.execute(length, ae, _ -> null, "AE")
                .getViolations().stream().map(v -> v.getValues().get("$n")).toList());
        Rule label = load("\"Sensitivity\":\"Record\",\"Bindings\":[{\"name\":\"$l\","
                + "\"expression\":\"var_label(varname(), \\\"DATA\\\")\"}],"
                + "\"Check\":{\"expression\":\"value() == \\\"x\\\"\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"variable_name\",\"$l\"]}");
        assertEquals(List.of("", "Decod"), RuleRunnerCalls.execute(label, ae, _ -> null, "AE")
                .getViolations().stream().map(v -> v.getValues().get("$l")).toList());
    }


    /**
     * A per-(variable, row) finding whose every derived Output_Variables entry is excluded falls
     * back to the metadata default — the variable's label and its cell value — minus the exclusions
     * (E-2).
     */
    @Test
    void aFullyExcludedPerRecordFindingReportsTheMetadataDefault() throws IOException
    {
        Rule rule = load("\"Sensitivity\":\"Record\",\"Check\":{\"expression\":"
                + "\"AETERM == \\\"x\\\" and varname() == \\\"AEDECOD\\\"\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"!AETERM\",\"!variable_name\"]}");
        assertEquals(List.of(), rule.effectiveOutputVariablesOrAuthored());
        IDataTable ae = MockTable.of().col("AETERM", "x", "a").col("AEDECOD", "q", "x").name("AE")
                .colMeta("AEDECOD", "Decod", 0, null).build();
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, ae, _ -> null, "AE");
        assertEquals(List.of(Map.of("variable_label", "Decod", "variable_value", "q")),
                result.getViolations().stream().map(Violation::getValues).toList());
    }


    /**
     * The statically read names a rule's flagged-column gate checks include its {@code Grouping}
     * block's variables, upper-cased.
     */
    @Test
    void theReferencedNamesIncludeTheGroupingBlocksVariables()
    {
        Rule rule = new Rule();
        net.cumba.corej.core.model.GroupingSpec grouping = new net.cumba.corej.core.model.GroupingSpec();
        grouping.setVariables(List.of("dm.arm", "AESEV"));
        rule.setGrouping(grouping);
        assertEquals(java.util.Set.of("DM.ARM", "AESEV"), RuleRunner.referencedNames(rule));
    }


    /**
     * The Fix #15 leaf walk reads a comparison's subject under a one-argument conversion or affix
     * wrapper ({@code len(X)}, {@code date(X)}) as the bare column; a wrapper carrying keywords is
     * no plain wrapper and contributes nothing.
     */
    @Test
    void theLeafWalkUnwrapsAOneArgumentWrapperOnly()
    {
        IDataTable ae = RealTables.of("AE").str("AETERM", "x").str("AESTDTC", "2020").build();
        assertEquals(List.of("AETERM"), List.copyOf(RuleRunner
                .collectCheckLeafColumns(condition("len(AETERM) > 5"), ae.getMetaData())));
        assertEquals(List.of(),
                List.copyOf(RuleRunner.collectCheckLeafColumns(
                        condition("max_value_length(AETERM, unit=\"bytes\") > 5"),
                        ae.getMetaData())));
    }


    private static net.cumba.corej.core.model.CheckCondition condition(String source)
    {
        return new CheckConditionExpression(CheckExpressionParser.parse(source), source);
    }


    /**
     * CJ-2 W7 (IDX): the per-(variable, row) metadata default reads the cell of the table's FIRST
     * column (index 0) like any other — its {@code variable_value} is reported, never dropped.
     */
    @Test
    void aPerRecordFindingOnTheFirstColumnReportsItsValue() throws IOException
    {
        Rule rule = load("\"Sensitivity\":\"Record\",\"Check\":{\"expression\":"
                + "\"AETERM == \\\"x\\\" and varname() == \\\"AEDECOD\\\"\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"!AETERM\",\"!variable_name\"]}");
        IDataTable ae = MockTable.of().col("AEDECOD", "q", "x").col("AETERM", "x", "a").name("AE")
                .colMeta("AEDECOD", "Decod", 0, null).build();
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, ae, _ -> null, "AE");
        assertEquals(List.of(Map.of("variable_label", "Decod", "variable_value", "q")),
                result.getViolations().stream().map(Violation::getValues).toList());
    }


    /**
     * CJ-2 W7 (IDX): a group finding's output entry that is the table's FIRST column takes D94c's
     * distinct set over the block's flagged rows like any other column — never the anchor row's
     * value alone.
     */
    @Test
    void aGroupFindingsFirstColumnOutputIsTheDistinctSet()
    {
        Rule rule = new Rule();
        rule.setId("TEST-W7-G");
        rule.setSensitivity(Sensitivity.GROUP);
        rule.setGrouping(TestGrouping.of(List.of("USUBJID")));
        rule.setCheckExpr(CheckExpressionParser.parse("AEOUT == \"FATAL\""));
        rule.setCheck(new CheckConditionExpression(
                CheckExpressionParser.parse("AEOUT == \"FATAL\""), "AEOUT == \"FATAL\""));
        Outcome outcome = new Outcome();
        outcome.setOutputVariables(List.of("AEDECOD"));
        rule.setOutcome(outcome);
        IDataTable ae = MockTable.of().col("AEDECOD", "HEADACHE", "NAUSEA", "X")
                .col("USUBJID", "A", "A", "A").col("AEOUT", "FATAL", "FATAL", "OTHER").name("AE")
                .build();
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, ae);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(List.of("[HEADACHE, NAUSEA]"),
                result.getViolations().stream().map(v -> v.getValues().get("AEDECOD")).toList());
    }
}
