package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.cdisc.define.ODM;
import net.cumba.corej.core.metadata.OdmDefineXMLProvider;
import net.cumba.corej.core.metadata.VlmResolver;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.MissingValue;
import org.junit.jupiter.api.Test;

/**
 * M3 of {@code PLAN-output-variable-null-key-provenance}: a column-level finding (a per-variable
 * finding, which names no row) reports a ROW-varying operand as its typed default — the numeric
 * {@code variable_value_length} (the per-record {@code vlm_value_length} accessor once the run has
 * value-level metadata) as {@link MissingValue#MIS}, never the char default {@code ""}.
 */
class RuleRunnerColumnFindingOperandTest
{

    private static VlmResolver vlm() throws IOException
    {
        ODM odm;
        try (InputStream in = RuleRunnerColumnFindingOperandTest.class
                .getResourceAsStream("/define/define-vlm-e2e.xml"))
        {
            odm = new DefineXmlParser().parse(in);
        }
        VlmResolver vlm = VlmResolver.from(new OdmDefineXMLProvider(odm).metaDataVersion());
        assertNotNull(vlm, "the fixture carries value-level metadata");
        return vlm;
    }


    /**
     * {@code var_label("DATA") == "Result"} fires for LBSTRESC alone; its finding has no row, so
     * the per-record {@code variable_value_length} has no cell and reports the numeric default,
     * while the column-constant {@code variable_size} reports its value.
     */
    @Test
    void aRowVaryingNumericOperandOfAColumnFindingIsTheNumericDefault() throws IOException
    {
        Rule rule = RuleRunnerEdgesTest.rule("COL-OPERAND", "var_label(\"DATA\") == \"Result\"",
                List.of("variable_name", "variable_value_length", "variable_size"));
        IDataTable lb = MockTable.of().name("LB").col("LBTESTCD", "GLUC", "PH")
                .col("LBSPEC", "", "URINE").col("LBSTRESC", "1234", "ABCDEFGH")
                .colMeta("LBTESTCD", "Code", 8, "").colMeta("LBSPEC", "Specimen", 40, "")
                .colMeta("LBSTRESC", "Result", 200, "").build();
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, lb, _ -> null, "LB", null, null,
                null, vlm());
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(1, result.getViolationCount(), result.getViolations()::toString);
        Violation v = result.getViolations().getFirst();
        assertEquals(Violation.NO_ROW, v.getRow());
        assertEquals("LBSTRESC", v.getValues().get("variable_name"));
        assertEquals(MissingValue.MIS.toString(), v.getValues().get("variable_value_length"));
        assertEquals("200", v.getValues().get("variable_size"));
    }
}
