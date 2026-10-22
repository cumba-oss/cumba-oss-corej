package net.cumba.corej.core.metadata.store.seed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import net.cumba.corej.core.metadata.store.StoredClass;
import net.cumba.corej.core.metadata.store.StoredDataStructure;
import net.cumba.corej.core.metadata.store.StoredDataset;
import net.cumba.corej.core.metadata.store.StoredDomain;
import net.cumba.corej.core.metadata.store.StoredField;
import net.cumba.corej.core.metadata.store.StoredProduct;
import net.cumba.corej.core.metadata.store.StoredScenario;
import net.cumba.corej.core.metadata.store.StoredVariable;
import net.cumba.corej.core.metadata.store.StoredVariableSet;
import org.junit.jupiter.api.Test;

/**
 * Review F6: {@link LabelFootnoteScan}'s marker rule — what counts as a printed footnote marker at
 * the end of a label, what is a template placeholder or a unit exponent instead — and its reach:
 * every label level (variable, field, dataset, class, CDASH domain, data structure, variable set)
 * and the CDASH prompts. The real corpus's zero hits are asserted by
 * {@link StoreErrataRealCorpusTest}.
 */
class LabelFootnoteScanTest
{

    @Test
    void theMarkersAFootnoteIsPrintedWith()
    {
        for (String marked : List.of("Study Day of Start of Observation*", "Dose Form†",
                "Dose Form ‡", "Category of Event[1]", "Category of Event [12]", "Test Name [i]",
                "Test Name [iv]", "Test Name [ix]", "Test Name [II]", "Test Name [VIII]",
                "Test Name [a]", "Test Name [b]", "Test Name [d]", "Test Name [e]", "Weight¹",
                "Weight ²", "Result in Standard Format¹²", "Height (cm)³"))
        {
            assertTrue(LabelFootnoteScan.endsInFootnote(marked), marked);
        }
    }


    @Test
    void placeholdersUnitsAndInnerMarkersAreNotFootnotes()
    {
        for (String clean : List.of("Planned Treatment for Period [x]",
                "Planned Treatment for Period [xx]", "Analysis Value [c]", "Body Surface Area m²",
                "Dose per Body Surface Area mg/m²", "Volume cm³", "Concentration in µg/mL",
                "[Visit] Date", "Start Date of [Event]", "Test Name [f]", "Test Name [x]",
                "Test Name [L]", "Ratio*Factor Unit", "Body Surface Area (m²)", "Sex"))
        {
            assertFalse(LabelFootnoteScan.endsInFootnote(clean), clean);
        }
    }


    @Test
    void everyLabelLevelAndThePromptsAreScanned()
    {
        StoredVariable v = StoredVariable.builder().name("AESTDY").label("Study Day*").build();
        StoredDataset ae = new StoredDataset("AE", "Adverse Events[1]", "1", null, List.of(v), null,
                null);
        StoredField prompted = StoredField.builder().name("AEYN").label("Any AE")
                .prompt("Any adverse events?[i]").build();
        StoredDomain domain = new StoredDomain("AE", "Adverse Events†", "1", null,
                List.of(prompted));
        StoredClass events = new StoredClass("Events", "Events ‡", "1", List.of(), List.of(ae),
                null, List.of(domain), List.of(), List.of());
        StoredVariableSet set = new StoredVariableSet("Timing", "Timing Variables[a]", "1",
                List.of(), null);
        StoredDataStructure bds = new StoredDataStructure("BDS", "Basic Data Structure²", "1", null,
                null, List.of(set), null);
        StoredProduct product = StoredProduct.builder().key("standards/x/1-0")
                .classes(List.of(events)).dataStructures(List.of(bds)).build();

        List<String> hits = LabelFootnoteScan.scan(Map.of(product.key(), product));

        assertEquals(List.of("standards/x/1-0/classes[Events]: 'Events ‡'",
                "standards/x/1-0/classes[Events]/datasets[AE]: 'Adverse Events[1]'",
                "standards/x/1-0/classes[Events]/datasets[AE]/variables[AESTDY]: 'Study Day*'",
                "standards/x/1-0/classes[Events]/domains[AE]: 'Adverse Events†'",
                "standards/x/1-0/classes[Events]/domains[AE]/fields[AEYN] prompt:"
                        + " 'Any adverse events?[i]'",
                "standards/x/1-0/dataStructures[BDS]: 'Basic Data Structure²'",
                "standards/x/1-0/dataStructures[BDS]/variableSets[Timing]: 'Timing Variables[a]'"),
                hits);
    }


    /**
     * The levels the test above leaves unmarked (Pack CJ-2 W3): a class variable's label, a
     * product-level dataset and domain, a variable of a structure's variable set, and a field's own
     * label — at a domain, a scenario and among the CDASH model fields.
     */
    @Test
    void classVariablesStructureVariablesAndFieldLabelsAreScanned()
    {
        StoredVariable classVar = StoredVariable.builder().name("STUDYID").label("Study*").build();
        StoredField domainField = StoredField.builder().name("AETERM").label("Term†").build();
        StoredField scenarioField = StoredField.builder().name("VSORRES").label("Result‡").build();
        StoredField cdashField = StoredField.builder().name("STUDYID").label("Study[ii]").build();
        StoredClass events = new StoredClass("Events", "Events", "1", List.of(classVar), List.of(),
                null,
                List.of(new StoredDomain("AE", "Adverse Events", "1", null, List.of(domainField))),
                List.of(new StoredScenario("S1", "VS", "Vital Signs", "1", List.of(scenarioField))),
                List.of(cdashField));
        StoredVariable setVar = StoredVariable.builder().name("PARAM").label("Parameter[b]")
                .build();
        StoredDataStructure bds = new StoredDataStructure("BDS", "Basic Data Structure", "1", null,
                null, List.of(new StoredVariableSet("Parameter", "Parameter", "1", List.of(setVar),
                        null)),
                null);
        StoredDataset dm = new StoredDataset("DM", "Demographics*", "1", null, List.of(), null,
                null);
        StoredProduct product = StoredProduct.builder().key("standards/x/1-0")
                .classes(List.of(events)).datasets(List.of(dm)).dataStructures(List.of(bds))
                .domains(List.of(new StoredDomain("LB", "Laboratory†", "1", null, List.of())))
                .build();

        assertEquals(List.of("standards/x/1-0/classes[Events]/classVariables[STUDYID]: 'Study*'",
                "standards/x/1-0/classes[Events]/domains[AE]/fields[AETERM]: 'Term†'",
                "standards/x/1-0/classes[Events]/scenarios[S1]/fields[VSORRES]: 'Result‡'",
                "standards/x/1-0/classes[Events]/cdashModelFields[STUDYID]: 'Study[ii]'",
                "standards/x/1-0/datasets[DM]: 'Demographics*'",
                "standards/x/1-0/dataStructures[BDS]/variableSets[Parameter]/variables[PARAM]:"
                        + " 'Parameter[b]'",
                "standards/x/1-0/domains[LB]: 'Laboratory†'"),
                LabelFootnoteScan.scan(Map.of(product.key(), product)));
    }
}
