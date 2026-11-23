package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.cumba.corej.core.exec.MetadataProvider.PublishedVariable;
import net.cumba.datatable.DataTableColumnMeta;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-engine-gap-occds-domain-templates} OT-D14 — the SDTM carry-over lane stays open for a
 * library read the store's domain-template tier answered ({@code name} starts with {@code --}), at
 * BOTH gates: the verdict's {@link RuleRunner#putCarryOverIfUndefined} (K1) and the finding copy's
 * {@code buildVariableMetadata} (K1b), one predicate ({@link RuleRunner#carryOverApplies}). Such a
 * hit carries no label (OT-D13: the IG's {@code --} labels are generic, ADaMIG-OCCDS 1.1 §3), so
 * the label of an {@code AETERM} is still judged against SDTM {@code AE.AETERM} by
 * {@code COREJ-ADAM-0071}. Before, the gate read "the library has a definition" and shut: a richer
 * read disarmed the check (HIGH-1). K2 is the control: a literal hit keeps the lane shut at both
 * gates.
 *
 * <p>
 * Mockito-free: {@link Fake} answers one library read and one name-keyed SDTM publication.
 * </p>
 */
class DomainTemplateCarryOverTest
{

    private static final String LABEL_VALUES = "library_variable_label_values";

    private static final String TYPE_VALUES = "library_variable_data_type_values";

    private static final PublishedVariable SDTM_AETERM = new PublishedVariable(
            "Reported Term for the Adverse Event", "Char");

    /** The read the domain-template tier serves for {@code AETERM} (OCCDS 1.1 {@code --TERM}). */
    private static final Map<String, String> TERM_TEMPLATE = Map.of("name", "--TERM",
            "simpleDatatype", "Char", "core", "Req");

    /** A literal library hit ({@code ADSL.SEX}). */
    private static final Map<String, String> LITERAL = Map.of("name", "SEX", "label", "Sex",
            "simpleDatatype", "Char", "core", "Req");

    /** One library read for every variable, one SDTM publication for every name. */
    private static final class Fake implements MetadataProvider
    {

        private final Map<String, String> read;

        private final List<PublishedVariable> published;

        Fake(Map<String, String> aRead, PublishedVariable... aPublished)
        {
            read = aRead;
            published = List.of(aPublished);
        }


        @Override
        public List<PublishedVariable> getPublishedVariablesByName(String aVariableName)
        {
            return published;
        }


        @Override
        public Map<String, String> getVariableMetadata(String aDomain, String aVariable)
        {
            return read;
        }


        @Override
        public List<String> getRequiredVariables(String aDomain)
        {
            return List.of();
        }


        @Override
        public List<String> getExpectedVariables(String aDomain)
        {
            return List.of();
        }


        @Override
        public List<String> getColumnOrder(String aDomain)
        {
            return List.of();
        }


        @Override
        public boolean isDomainCustom(String aDomain)
        {
            return false;
        }


        @Override
        public List<String> getCodelistTerms(String aCodelistCode)
        {
            return List.of();
        }


        @Override
        public List<Map<String, String>> getDomainVariables(String aDomain)
        {
            return List.of();
        }


        @Override
        public Map<String, String> getDatasetMetadata(String aDomain)
        {
            return Map.of();
        }


        @Override
        public Optional<Boolean> isCodelistExtensible(String aCodelistName)
        {
            return Optional.empty();
        }


        @Override
        public String getStandard()
        {
            return "adamig";
        }
    }

    private static DataTableColumnMeta column(String aName, String aLabel)
    {
        return DataTableColumnMeta.builder().index(0).name(aName).label(aLabel)
                .type(DataValueType.STRING).build();
    }


    private static Map<String, Object> verdict(MetadataProvider aProvider, String aVariable)
    {
        Map<String, Object> perColVars = new LinkedHashMap<>();
        RuleRunner.putCarryOverIfUndefined(perColVars, aProvider, null, _ -> null, "ADAE",
                aVariable);
        return perColVars;
    }


    private static Map<String, Object> finding(MetadataProvider aProvider, String aVariable)
    {
        return RuleRunner.buildVariableMetadata(column(aVariable, "Reported Term"), true, aProvider,
                null, "ADAE", null, _ -> null);
    }


    /** The shared predicate: empty, or a {@code --} name; nothing else. */
    @Test
    void thePredicateOpensForAnEmptyReadAndADomainTemplateOnly()
    {
        assertTrue(RuleRunner.carryOverApplies(null));
        assertTrue(RuleRunner.carryOverApplies(Map.of()));
        assertTrue(RuleRunner.carryOverApplies(TERM_TEMPLATE));
        assertFalse(RuleRunner.carryOverApplies(LITERAL));
        assertFalse(RuleRunner.carryOverApplies(Map.of("name", "TRTxxP", "label", "x")),
                "an index-template hit carries the published label: it governs");
        assertFalse(RuleRunner.carryOverApplies(Map.of("label", "no name")));
    }


    /**
     * K1 — the verdict gate: {@code AETERM} resolved to {@code --TERM} still receives the SDTM
     * {@code AE.AETERM} label as its carry-over candidate, so 0071 compares the data label with it.
     */
    @Test
    void k1_theVerdictGateOpensForADomainTemplateHit()
    {
        Map<String, Object> perColVars = verdict(new Fake(TERM_TEMPLATE, SDTM_AETERM), "AETERM");
        assertEquals(List.of("REPORTED TERM FOR THE ADVERSE EVENT"), perColVars.get(LABEL_VALUES));
        assertEquals(List.of("Char"), perColVars.get(TYPE_VALUES));
    }


    /**
     * K1b — the finding gate: the finding copy publishes the {@code library_variable_*} keys of the
     * {@code --} hit AND the same carry-over candidates the verdict read (the two must stay in
     * step).
     */
    @Test
    void k1b_theFindingGateOpensForADomainTemplateHitAndKeepsTheLibraryKeys()
    {
        Map<String, Object> varMeta = finding(new Fake(TERM_TEMPLATE, SDTM_AETERM), "AETERM");
        assertEquals("--TERM", varMeta.get("library_variable_name"));
        assertEquals("Req", varMeta.get("library_variable_core"));
        assertEquals("Char", varMeta.get("library_variable_data_type"));
        assertEquals(List.of("REPORTED TERM FOR THE ADVERSE EVENT"), varMeta.get(LABEL_VALUES));
        assertEquals(List.of("Char"), varMeta.get(TYPE_VALUES));
    }


    /** K2 — control: a literal hit governs; neither gate consults the SDTM companion. */
    @Test
    void k2_aLiteralHitKeepsBothGatesShut()
    {
        Fake literal = new Fake(LITERAL, new PublishedVariable("Sex", "Char"));
        assertTrue(verdict(literal, "SEX").isEmpty());
        Map<String, Object> varMeta = finding(literal, "SEX");
        assertEquals("SEX", varMeta.get("library_variable_name"));
        assertFalse(varMeta.containsKey(LABEL_VALUES));
        assertFalse(varMeta.containsKey(TYPE_VALUES));
    }


    /** The undefined case is unchanged: both gates open, the finding carries no library key. */
    @Test
    void anUndefinedVariableOpensBothGatesAsBefore()
    {
        Fake none = new Fake(Map.of(), SDTM_AETERM);
        assertEquals(List.of("REPORTED TERM FOR THE ADVERSE EVENT"),
                verdict(none, "AETERM").get(LABEL_VALUES));
        Map<String, Object> varMeta = finding(none, "AETERM");
        assertFalse(varMeta.containsKey("library_variable_name"));
        assertEquals(List.of("REPORTED TERM FOR THE ADVERSE EVENT"), varMeta.get(LABEL_VALUES));
    }
}
