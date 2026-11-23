package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.NativeExprEvaluator;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.expr.typed.ElementTable;
import net.cumba.corej.core.expr.typed.ExprType;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.view.OverlayDataTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-engine-gap-adam-products-codelists-domain-wildcard} EGA-T3 / T4 (EG-CG-AR8-1, EGA-D1
 * / D2 / D3 / D18): {@code cross_dataset_variable_metadata(…, domain="*")} reads the SDTM originals
 * of an analysis dataset only — no {@code AD…} / {@code AX…} carrier, nothing for a primary that is
 * no ADaM dataset — and its {@code label_values} / {@code data_type_values} keys answer every SDTM
 * carrier's value; the inline {@code var_*(…, dataset="*")} read keeps every dataset. Real tables
 * only.
 */
class CrossDatasetSdtmCarrierTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static IDataTable labelled(String aName, String... aColumnLabelPairs)
    {
        OverlayDataTable t = OverlayDataTable.empty(aName, aName, 1);
        for (int i = 0; i < aColumnLabelPairs.length; i += 2)
        {
            t.addColumn(aColumnLabelPairs[i], DataValueType.STRING, aColumnLabelPairs[i + 1]);
            t.setValue(0, i / 2, "1");
        }
        return t;
    }


    private static @Nullable VariableMetadataResult star(IDataTable aPrimary, String aField,
            IDataTable... aInventory)
    {
        Vector v = ScalarMetadataFunctions.crossDatasetVariableMetadata(
                EvalRun.fullRange(EvaluationContext.builder().table(aPrimary).ruleId("EGA-T3")
                        .datasetResolver(RealTables.inventoryOf(aInventory)).build()),
                List.of(ConstVector.of(aField), ConstVector.of("*")));
        Object value = v.value(0).isMissing() ? null : v.value(0).present();
        return value == null ? null : assertInstanceOf(VariableMetadataResult.class, value);
    }


    @Test
    void anAdamOnlyStudyHasNoSdtmCarrier()
    {
        IDataTable adae = labelled("ADAE", "ASTDT", "Analysis Start Date");
        IDataTable adcm = labelled("ADCM", "ASTDT", "Analysis Start Date (CM)");
        IDataTable axcm = labelled("AXCM", "ASTDT", "Non-ADaM copy");
        VariableMetadataResult vmr = Objects.requireNonNull(star(adae, "label", adae, adcm, axcm));
        assertNull(vmr.getForVariable("ASTDT"),
                "ADCM and AXCM are analysis datasets, no originals");
        assertNull(Objects.requireNonNull(star(adae, "label_values", adae, adcm, axcm))
                .getForVariable("ASTDT"));
    }


    @Test
    void anSdtmCarrierWinsWhateverAnalysisDatasetSortsBeforeIt()
    {
        // ADYY sorts before nothing SDTM here; IE is the only original
        IDataTable adsl = labelled("ADSL", "IETESTCD", "Incl/Excl Criterion Short Name");
        IDataTable adyy = labelled("ADYY", "IETESTCD", "ADaM copy label");
        IDataTable ie = labelled("IE", "IETESTCD", "Inclusion/Exclusion Criterion Short Name");
        VariableMetadataResult vmr = Objects.requireNonNull(star(adsl, "label", adsl, adyy, ie));
        assertEquals("Inclusion/Exclusion Criterion Short Name", vmr.getForVariable("IETESTCD"));
    }


    @Test
    void theValuesKeysAnswerEverySdtmCarrierInVisitingOrder()
    {
        IDataTable adsl = labelled("ADSL", "IETESTCD", "TI label", "AGE", "Age");
        IDataTable ie = labelled("IE", "IETESTCD", "IE label");
        IDataTable ti = labelled("TI", "IETESTCD", "TI label");
        IDataTable dm = labelled("DM", "AGE", "Age");
        VariableMetadataResult labels = Objects
                .requireNonNull(star(adsl, "label_values", adsl, ti, ie, dm));
        assertEquals(List.of("IE label", "TI label"), labels.getForVariable("IETESTCD"),
                "IE before TI (one length, alphabetical), both kept");
        assertEquals(List.of("Age"), labels.getForVariable("AGE"));
        assertEquals(OutputEntryKind.LIST.defaultValue(), labels.defaultValue(),
                "a list field's typed default (the list kind's missing)");
        assertEquals("IE label", Objects.requireNonNull(star(adsl, "label", adsl, ti, ie, dm))
                .getForVariable("IETESTCD"), "the single key keeps the first carrier");
        IDataTable ieDup = labelled("IE", "IETESTCD", "TI label");
        assertEquals(List.of("TI label"),
                Objects.requireNonNull(star(adsl, "label_values", adsl, ti, ieDup))
                        .getForVariable("IETESTCD"),
                "distinct");
        OverlayDataTable ae = OverlayDataTable.empty("AE", "AE", 1);
        ae.addColumn("AESEQ", DataValueType.DOUBLE, "Sequence Number");
        OverlayDataTable adae = OverlayDataTable.empty("ADAE", "ADAE", 1);
        adae.addColumn("AESEQ", DataValueType.STRING, "Sequence Number");
        assertEquals(List.of("Num"), Objects
                .requireNonNull(star(adae, "data_type_values", adae, ae)).getForVariable("AESEQ"));
    }


    /**
     * RV-P52T2 MED-1: a blank carrier value (a loaded label is right-trimmed, so a blank one
     * arrives as {@code ""}) is no value of the list keys, as the single key's {@code ""} was empty
     * (D50) — a blank SDTM label stays silent instead of becoming the one-element list
     * {@code [""]}, which {@code not empty} would count.
     */
    @Test
    void aBlankCarrierValueIsNoListValue() throws Exception
    {
        IDataTable ae = labelled("AE", "AESEQ", "");
        IDataTable adae = labelled("ADAE", "AESEQ", "Sequence Number");
        assertNull(Objects.requireNonNull(star(adae, "label_values", adae, ae))
                .getForVariable("AESEQ"), "the only carrier is blank: no value");
        IDataTable ie = labelled("IE", "IETESTCD", "");
        IDataTable ti = labelled("TI", "IETESTCD", "TI label");
        IDataTable adsl = labelled("ADSL", "IETESTCD", "Other");
        assertEquals(List.of("TI label"),
                Objects.requireNonNull(star(adsl, "label_values", adsl, ie, ti)).getForVariable(
                        "IETESTCD"),
                "a blank carrier is skipped, the other one kept");
        assertNull(
                VariableMetadataResult
                        .build(RealTables.inventoryOf(adae, ae), "AE", "label_values", "ADAE")
                        .getForVariable("AESEQ"),
                "a concrete dataset's blank answers no list either");
        Rule rule = rule("not empty($sdtm_labels) and var_label() not in $sdtm_labels",
                List.of("variable_name", "$sdtm_labels"), "$sdtm_labels",
                "cross_dataset_variable_metadata(\"label_values\", domain=\"*\")");
        assertEquals(0,
                RuleRunnerCalls.execute(rule, adae, RealTables.inventoryOf(adae, ae))
                        .getViolations().size(),
                "a blank SDTM label is silent, as before the list form");
    }


    @Test
    void aPrimaryThatIsNoAnalysisDatasetHasNoOriginal()
    {
        IDataTable ae = labelled("AE", "AESEQ", "Sequence Number");
        IDataTable cm = labelled("CM", "AESEQ", "Other");
        VariableMetadataResult vmr = Objects.requireNonNull(star(ae, "label", ae, cm));
        assertNull(vmr.getForVariable("AESEQ"), "EGA-D2: an SDTM primary compares with nothing");
    }


    @Test
    void aConcreteDatasetIsUnchangedAndAnswersAOneElementList()
    {
        IDataTable adae = labelled("ADAE", "AGE", "Age");
        IDataTable adsl = labelled("ADSL", "AGE", "Age in Years");
        DatasetResolver inv = RealTables.inventoryOf(adae, adsl);
        assertEquals("Age in Years",
                VariableMetadataResult
                        .build(inv, "ADSL", "label", "ADAE",
                                VariableMetadataResult.CarrierScope.SDTM_FOR_ANALYSIS)
                        .getForVariable("AGE"),
                "a concrete ADaM dataset is read as named, whatever the scope");
        assertEquals(List.of("Age in Years"), VariableMetadataResult
                .build(inv, "ADSL", "label_values", "ADAE").getForVariable("AGE"));
    }


    @Test
    void theInlineStarReadKeepsEveryDataset()
    {
        IDataTable adae = labelled("ADAE", "SHARED", "Own");
        IDataTable adcm = labelled("ADCM", "SHARED", "ADCM label");
        EvaluationContext ctx = EvaluationContext.builder().table(adae).ruleId("EGA-D18")
                .datasetResolver(RealTables.inventoryOf(adae, adcm)).build();
        BitSet row0 = new BitSet();
        row0.set(0);
        assertEquals(row0,
                NativeExprEvaluator.evaluate(
                        CheckExpressionParser.parse(
                                "var_label(\"SHARED\", \"DATA\", dataset=\"*\") == \"ADCM label\""),
                        ctx),
                "an ADaM carrier is still read by the inline accessor (EGA-D18)");
        IDataTable qs = labelled("QS", "SHARED", "QS label");
        IDataTable qscg = labelled("QSCG", "SHARED", "Own QSCG label");
        EvaluationContext sdtm = EvaluationContext.builder().table(qscg).domainName("QS")
                .ruleId("EGA-D18").datasetResolver(RealTables.inventoryOf(qscg, qs)).build();
        assertEquals(row0,
                NativeExprEvaluator.evaluate(
                        CheckExpressionParser.parse(
                                "var_label(\"SHARED\", \"DATA\", dataset=\"*\") == \"QS label\""),
                        sdtm),
                "and an SDTM primary still reads its SDTM neighbour");
    }


    @Test
    void theValuesKeysAreTypedAsListsAndAnUnknownKeyStaysALoadError() throws Exception
    {
        assertEquals(new ExprType.ListOf(ExprType.Primitive.STRING), ElementTable.keyedResultTypes()
                .get("cross_dataset_variable_metadata").get("label_values"));
        assertEquals(new ExprType.ListOf(ExprType.Primitive.STRING), ElementTable.keyedResultTypes()
                .get("cross_dataset_variable_metadata").get("data_type_values"));
        assertNull(rule("not empty($v) and var_label() not in $v", List.of("$v"), "$v",
                "cross_dataset_variable_metadata(\"label_values\", domain=\"*\")").getLoadError());
        String error = rule("not empty($v)", List.of("$v"), "$v",
                "cross_dataset_variable_metadata(\"label_valuez\", domain=\"*\")").getLoadError();
        assertNotNull(error, "an unknown key is refused at load");
        assertTrue(error.contains("label_valuez"), error);
    }


    /**
     * The {@code CDISC-AD0002} list form end to end (EGA-D4): a copy matching ANY SDTM carrier
     * passes, a label no carrier has fires once, reporting the carriers' labels.
     */
    @Test
    void theListFormFiresOnlyWhenNoSdtmCarrierMatches() throws Exception
    {
        Rule rule = rule("not empty($sdtm_labels) and var_label() not in $sdtm_labels",
                List.of("variable_name", "$sdtm_labels"), "$sdtm_labels",
                "cross_dataset_variable_metadata(\"label_values\", domain=\"*\")");
        assertNull(rule.getLoadError(), rule.getLoadError());
        IDataTable ie = labelled("IE", "IETESTCD", "IE label", "STUDYID", "Study Identifier");
        IDataTable ti = labelled("TI", "IETESTCD", "TI label");
        IDataTable fromTi = labelled("ADSL", "IETESTCD", "TI label", "STUDYID", "Study Identifier");
        RuleExecutionResult pass = RuleRunnerCalls.execute(rule, fromTi,
                RealTables.inventoryOf(fromTi, ie, ti));
        assertEquals(RuleExecutionStatus.EXECUTED, pass.getStatus(), pass.getStatusMessage());
        assertEquals(0, pass.getViolations().size(), "the copy's label is TI's: it matches");
        IDataTable neither = labelled("ADSL", "IETESTCD", "Neither", "STUDYID", "Study Identifier");
        RuleExecutionResult fire = RuleRunnerCalls.execute(rule, neither,
                RealTables.inventoryOf(neither, ie, ti));
        assertEquals(1, fire.getViolations().size(), fire.getViolations().toString());
        assertEquals("IETESTCD", fire.getViolations().get(0).getValues().get("variable_name"));
        assertEquals("[IE label, TI label]",
                fire.getViolations().get(0).getValues().get("$sdtm_labels"));
        IDataTable adcm = labelled("ADCM", "IETESTCD", "Other");
        assertEquals(0,
                RuleRunnerCalls.execute(rule, neither, RealTables.inventoryOf(neither, adcm))
                        .getViolations().size(),
                "an ADaM-only study: nothing to compare");
    }


    private static Rule rule(String aCheck, List<String> aOutputs, String... aBindings)
        throws Exception
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "EGA-T3"));
        List<Map<String, String>> declared = new ArrayList<>();
        for (int i = 0; i < aBindings.length; i += 2)
        {
            declared.add(Map.of("name", aBindings[i], "expression", aBindings[i + 1]));
        }
        rule.put("Bindings", declared);
        rule.put("Check", Map.of("expression", aCheck));
        rule.put("Outcome", Map.of("Message", "m", "Output_Variables", aOutputs));
        String json = MAPPER.writeValueAsString(Map.of("rules", Map.of("x", rule)));
        return Objects.requireNonNull(RulePackageLoader.loadFromString(json).getRules().get("x"));
    }
}
