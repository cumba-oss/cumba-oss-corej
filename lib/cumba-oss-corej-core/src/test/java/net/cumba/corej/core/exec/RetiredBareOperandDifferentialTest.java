package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.cdisc.define.ODM;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.metadata.DefineXmlMetadataProvider;
import net.cumba.corej.core.metadata.OdmDefineXMLProvider;
import net.cumba.corej.core.metadata.VlmResolver;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-language-retirements} O1 — the replacement spelling of every bare metadata operand
 * retired in expressions ({@code MetadataOperandMapping.retiredBareOperands()}), run as a whole
 * rule on a fixture that makes it fire, pinned to the findings the BARE spelling gave (rows and the
 * reported values, i.e. the output derivation too). The pins were recorded on the engine before the
 * refusal landed, where both spellings loaded and this class compared them (the record is the
 * lane's scratch log); the hint's anchor-elided form ({@code vlm_length()}) and the explicit-anchor
 * form ({@code vlm_length(varname())}) are pinned alike. One measured difference is pinned on its
 * own: bare {@code variable_value} read a missing value in an expression, on every row.
 */
class RetiredBareOperandDifferentialTest
{

    private static MetadataProvider vlmDefine;

    private static VlmResolver vlm;

    private static MetadataProvider decodeDefine;

    private static final IDataTable LB_VLM = MockTable.of().name("LB")
            .col("LBTESTCD", "GLUC", "GLUC", "PH", "PH", "PH", "HGB")
            .col("LBSPEC", "", "", "URINE", "URINE", "BLOOD", "")
            .col("LBSTRESC", "1234", "abc", "ACIDIC", "PURPLEPURPLE", "PURPLE", "999").build();

    private static final IDataTable QS = MockTable.of().name("QS")
            .col("QSCAT", "FUNC", "FUNC", "OTHER", "FUNC")
            .col("QSTESTCD", "WALK", "WALK", "WALK", "XYZ")
            .col("QSTEST", "Walk Test", "Wrong", "Wrong", "x").build();

    private static final IDataTable XX = MockTable.of().name("XX").col("PARAMCD", "ALB", "BILI")
            .col("PARAM", "Albumin", "Albumin").build();

    private static final IDataTable LB_LIB = MockTable.of().name("LB")
            .col("LBTESTCD", "ALB", "ALB", "GLUC").col("LBTEST", "Albumin", "Glucose", "Glucose")
            .build();

    private static final IDataTable AE = MockTable.of().name("AE")
            .col("AETERM", "HEADACHE", "X", "").col("AESEV", "MILD", "MODERATE", "SEVERE")
            .colMeta("AETERM", "Term", 10, null).build();

    @BeforeAll
    static void load() throws IOException
    {
        ODM odm = parse("/define/define-vlm-e2e.xml");
        OdmDefineXMLProvider provider = new OdmDefineXMLProvider(odm);
        vlmDefine = new DefineXmlMetadataProvider(provider, null);
        vlm = VlmResolver.from(provider.metaDataVersion());
        decodeDefine = new DefineXmlMetadataProvider(
                new OdmDefineXMLProvider(parse("/define/define-vardecode-e2e.xml")), null);
    }


    private static ODM parse(String resource) throws IOException
    {
        try (InputStream in = RetiredBareOperandDifferentialTest.class
                .getResourceAsStream(resource))
        {
            return new DefineXmlParser().parse(in);
        }
    }

    private enum Fixture
    {
        AE, VLM, VLM_LIBRARY, QS_VLM, DECODE, LIBRARY
    }

    private static String findings(String check, Fixture fixture) throws IOException
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "T-O1"));
        rule.put("Sensitivity", "Record");
        rule.put("Check", Map.of("expression", check));
        rule.put("Outcome", Map.of("Message", "m"));
        Rule loaded = RulePackageLoader
                .loadFromString(new ObjectMapper()
                        .writeValueAsString(Map.of("rules", Map.of("T-O1", rule))))
                .getRules().get("T-O1");
        assertNotNull(loaded);
        if (loaded.getLoadError() != null)
        {
            throw new IllegalStateException(loaded.getLoadError());
        }
        RuleExecutionResult result = switch (fixture)
        {
        case AE -> RuleRunnerCalls.execute(loaded, AE);
        case VLM -> RuleRunnerCalls.execute(loaded, LB_VLM, _ -> null, "LB", null, null, vlmDefine,
                vlm);
        case VLM_LIBRARY -> RuleRunnerCalls.execute(loaded, LB_VLM, _ -> null, "LB",
                new StubMetadataProvider().extensible("C99999", false), null, vlmDefine, vlm);
        case QS_VLM -> RuleRunnerCalls.execute(loaded, QS, _ -> null, "QS", null, null, vlmDefine,
                vlm);
        case DECODE -> RuleRunnerCalls.execute(loaded, XX, _ -> null, "XX", null, null,
                decodeDefine, null);
        case LIBRARY -> RuleRunnerCalls.execute(loaded, LB_LIB, _ -> null, "LB",
                new StubMetadataProvider()
                        .codeMap("LB", "LBTESTCD", Map.of("ALB", "C64431", "GLUC", "C105585"))
                        .codeMap("LB", "LBTEST", Map.of("Albumin", "C64431", "Glucose", "C105585")),
                null, null, null);
        };
        return result.getStatus() + " "
                + result.getViolations().stream()
                        .map(v -> v.getRowNumber() + new TreeMap<>(v.getValues()).toString())
                        .collect(Collectors.joining(" "));
    }

    /**
     * {@code {hint check, explicit-anchor check, the retired bare check, fixture, pinned findings,
     * the bare check's own findings where they differ}} — measured on the engine before the refusal
     * (the bare check is the spelling the pin was taken from).
     */
    private static final List<Object[]> ROWS = List.of(pin(
            "varname() == \"AETERM\" and not empty(value())", null,
            "variable_name == \"AETERM\" and not empty(value())", Fixture.AE,
            "EXECUTED 1{variable_name=AETERM, variable_value=HEADACHE} 2{variable_name=AETERM, variable_value=X}"),
            pin("varname() == \"AETERM\" and value() == \"X\"", null,
                    "varname() == \"AETERM\" and variable_value == \"X\"", Fixture.AE,
                    "EXECUTED 2{variable_name=AETERM, variable_value=X}", "EXECUTED "),
            pin("value() == \"X\"", null, "variable_value == \"X\"", Fixture.AE,
                    "EXECUTED 2{variable_name=AETERM, variable_value=X}", "EXECUTED "),
            pin("not empty(value()) and value() == \"X\"", null,
                    "not empty(value()) and variable_value == \"X\"", Fixture.AE,
                    "EXECUTED 2{variable_name=AETERM, variable_value=X}", "EXECUTED "),
            pin("varname() == \"AETERM\" and empty(value())", null,
                    "varname() == \"AETERM\" and empty(variable_value)", Fixture.AE,
                    "EXECUTED 3{variable_name=AETERM, variable_value=}",
                    "EXECUTED 1{variable_name=AETERM, variable_value=HEADACHE} 2{variable_name=AETERM, variable_value=X} 3{variable_name=AETERM, variable_value=}"),
            pin("var_length() > 3 and varname() == \"AETERM\"",
                    "var_length(varname()) > 3 and varname() == \"AETERM\"",
                    "variable_size > 3 and varname() == \"AETERM\"", Fixture.AE,
                    // a per-variable finding names no row (D-ROW0, review REV-A M3): number 0
                    "EXECUTED 0{variable_length=10, variable_name=AETERM}"),
            pin("var_length() > max_value_length() and not empty(value())",
                    "var_length(varname()) > max_value_length() and not empty(value())",
                    "variable_size > max_value_length() and not empty(value())", Fixture.AE,
                    "EXECUTED 1{variable_length=10, variable_max_size=8, variable_name=AETERM, variable_value=HEADACHE} 2{variable_length=10, variable_max_size=8, variable_name=AETERM, variable_value=X}"),
            pin("max_value_length() > 4 and varname() == \"AETERM\"",
                    "max_value_length(varname()) > 4 and varname() == \"AETERM\"",
                    "variable_max_size > 4 and varname() == \"AETERM\"", Fixture.AE,
                    "EXECUTED 0{variable_max_size=8, variable_name=AETERM}"),
            pin("record_count() > 2", null, "record_count > 2", Fixture.AE,
                    "EXECUTED 0{record_count=3}"),
            pin("not empty(value()) and vlm_value_length() > vlm_length()",
                    "not empty(value()) and vlm_value_length(varname()) > vlm_length(varname())",
                    "not empty(value()) and variable_value_length > define_vlm_length", Fixture.VLM,
                    "EXECUTED 1{define_vlm_length=3, variable_name=LBSTRESC, variable_value=1234, variable_value_length=4} 4{define_vlm_length=7, variable_name=LBSTRESC, variable_value=PURPLEPURPLE, variable_value_length=12}"),
            pin("not empty(value()) and vlm_type_conforms() == false",
                    "not empty(value()) and vlm_type_conforms(varname()) == false",
                    "not empty(value()) and define_vlm_type_conforms == false", Fixture.VLM,
                    "EXECUTED 2{define_vlm_type_conforms=false, variable_name=LBSTRESC, variable_value=abc}"),
            pin("not empty(value()) and vlm_has_codelist() == true and value() not in vlm_codelist_coded_values()",
                    "not empty(value()) and vlm_has_codelist(varname()) == true and value() not in vlm_codelist_coded_values(varname())",
                    "not empty(value()) and define_vlm_has_codelist == true and value() not in define_vlm_codelist_coded_values",
                    Fixture.VLM,
                    "EXECUTED 4{define_vlm_codelist_coded_values=[ACIDIC, NEUTRAL, BASIC], define_vlm_has_codelist=true, variable_name=LBSTRESC, variable_value=PURPLEPURPLE}"),
            pin("not empty(value()) and vlm_codelist_extensible() == false",
                    "not empty(value()) and vlm_codelist_extensible(varname()) == false",
                    "not empty(value()) and define_vlm_codelist_extensible == false",
                    Fixture.VLM_LIBRARY,
                    "EXECUTED 3{define_vlm_codelist_extensible=false, variable_name=LBSTRESC, variable_value=ACIDIC} 4{define_vlm_codelist_extensible=false, variable_name=LBSTRESC, variable_value=PURPLEPURPLE}"),
            pin("not empty(value()) and not empty(vlm_data_type())",
                    "not empty(value()) and not empty(vlm_data_type(varname()))",
                    "not empty(value()) and not empty(define_vlm_data_type)", Fixture.VLM,
                    "EXECUTED 1{define_vlm_data_type=float, variable_name=LBSTRESC, variable_value=1234} 2{define_vlm_data_type=float, variable_name=LBSTRESC, variable_value=abc} 3{define_vlm_data_type=text, variable_name=LBSTRESC, variable_value=ACIDIC} 4{define_vlm_data_type=text, variable_name=LBSTRESC, variable_value=PURPLEPURPLE}"),
            pin("not empty(value()) and not empty(vlm_mandatory())",
                    "not empty(value()) and not empty(vlm_mandatory(varname()))",
                    "not empty(value()) and not empty(define_vlm_mandatory)", Fixture.VLM,
                    "EXECUTED 1{define_vlm_mandatory=Yes, variable_name=LBSTRESC, variable_value=1234} 2{define_vlm_mandatory=Yes, variable_name=LBSTRESC, variable_value=abc} 3{define_vlm_mandatory=No, variable_name=LBSTRESC, variable_value=ACIDIC} 4{define_vlm_mandatory=No, variable_name=LBSTRESC, variable_value=PURPLEPURPLE}"),
            pin("not empty(value()) and value() not in vlm_codelist_coded_codes()",
                    "not empty(value()) and value() not in vlm_codelist_coded_codes(varname())",
                    "not empty(value()) and value() not in define_vlm_codelist_coded_codes",
                    Fixture.VLM,
                    "EXECUTED 3{define_vlm_codelist_coded_codes=[C001, C002, C003], variable_name=LBSTRESC, variable_value=ACIDIC} 4{define_vlm_codelist_coded_codes=[C001, C002, C003], variable_name=LBSTRESC, variable_value=PURPLEPURPLE}"),
            pin("not empty(value()) and vlm_decode_matches() == false",
                    "not empty(value()) and vlm_decode_matches(varname()) == false",
                    "not empty(value()) and define_vlm_decode_matches == false", Fixture.QS_VLM,
                    "EXECUTED 2{define_vlm_decode_matches=false, variable_name=QSTESTCD, variable_value=WALK}"),
            pin("not empty(value()) and define_variable_decode_matches() == false",
                    "not empty(value()) and define_variable_decode_matches(varname()) == false",
                    "not empty(value()) and define_variable_decode_matches == false",
                    Fixture.DECODE,
                    "EXECUTED 2{define_variable_decode_matches=false, variable_name=PARAMCD, variable_value=BILI}"),
            pin("not empty(value()) and library_variable_code_pair_matches() == false",
                    "not empty(value()) and library_variable_code_pair_matches(varname()) == false",
                    "not empty(value()) and library_variable_code_pair_matches == false",
                    Fixture.LIBRARY,
                    "EXECUTED 2{library_variable_code_pair_matches=false, variable_name=LBTESTCD, variable_value=ALB} 2{library_variable_code_pair_matches=false, variable_name=LBTEST, variable_value=Glucose}"));

    private static Object[] pin(String hint, @Nullable String anchored, String bare,
            Fixture fixture, String pinned)
    {
        return pin(hint, anchored, bare, fixture, pinned, pinned);
    }


    private static Object[] pin(String hint, @Nullable String anchored, String bare,
            Fixture fixture, String pinned, String bareAnswer)
    {
        return new Object[]
        {
                hint, anchored, bare, fixture, pinned, bareAnswer
        };
    }


    /**
     * The hint and the explicit anchor answer what the bare operand answered — every row but the
     * four {@code variable_value} ones, where the bare operand read a MISSING value on every row
     * (it was never bound as the row value in an expression: {@code variable_value == "X"} fired
     * nowhere, {@code empty(variable_value)} everywhere) and {@code value()} reads the row value;
     * the hint names that difference.
     */
    @Test
    void theReplacementAnswersAsTheBareOperandDid() throws IOException
    {
        int differing = 0;
        for (Object[] r : ROWS)
        {
            Fixture fixture = (Fixture) r[3];
            assertEquals(r[4], findings((String) r[0], fixture), (String) r[0]);
            if (r[1] != null)
            {
                assertEquals(r[4], findings((String) r[1], fixture), (String) r[1]);
            }
            if (!r[4].equals(r[5]))
            {
                differing++;
                assertTrue(((String) r[2]).contains("variable_value"), (String) r[2]);
            }
            // sensitivity: every pinned row fires (the fixture reaches the reader)
            assertTrue(((String) r[4]).length() > "EXECUTED ".length(), (String) r[0]);
        }
        assertEquals(4, differing, "exactly the variable_value rows differ");
    }


    @Test
    void theBareSpellingsAreTheLoadError()
    {
        for (Object[] r : ROWS)
        {
            IllegalStateException e = assertThrows(IllegalStateException.class,
                    () -> findings((String) r[2], (Fixture) r[3]), (String) r[2]);
            assertTrue(e.getMessage().contains("retired operand '"), e.getMessage());
        }
    }
}
