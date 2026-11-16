package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.Sensitivity;
import org.junit.jupiter.api.Test;

/**
 * A list that answers PER ROW is a RECORD read whatever its column operand is — even a
 * dataset-constant one ({@code DOMAIN}, {@code STUDYID}) that would on its own make the Check a
 * DATASET one ({@code PLAN-corej-engine-sdtm-increment-gaps} unit-1 review (i) L1): the per-row
 * usage, not the operand, decides.
 */
class RuleClassifierPerRowListTest
{

    private static Sensitivity sensitivity(String aBinding) throws Exception
    {
        Rule bound = new ObjectMapper()
                .readValue(
                        "{\"Bindings\":[{\"name\":\"$b\"," + "\"expression\":\"" + aBinding
                                + "\"}]," + "\"Check\":{\"expression\":\"not empty($b)\"}}",
                        Rule.class);
        RulePackageLoader.materialiseBindings(bound);
        return RuleClassifier.deriveSensitivity(bound).value();
    }


    /** The parent model order of each row, over a dataset-constant column. */
    @Test
    void aPerRowListOverADatasetConstantColumnIsRecord() throws Exception
    {
        assertEquals(Sensitivity.RECORD, sensitivity("get_parent_model_column_order(DOMAIN)"));
        assertEquals(Sensitivity.RECORD, sensitivity("get_parent_model_column_order(STUDYID)"));
        assertEquals(Sensitivity.RECORD,
                sensitivity("ct_class_terms(ct_class=\\\"Questionnaire\\\","
                        + " ct_role=\\\"Test Code\\\", instrument=STUDYID)"));
    }

}
