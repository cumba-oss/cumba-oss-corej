package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import net.cumba.corej.core.exec.QualifierName;
import net.cumba.datatable.metadata.ICodeList;
import org.junit.jupiter.api.Test;

/**
 * {@link MapBackedLibraryMetadataProvider#getCodelistsOfInstrument} (G-351, ENG-D2): the scenario
 * provider's production convention — the {@code --CAT} value is a term of the class's category
 * codelist, its synonyms suffixed {@code TC} / {@code TN} name the instrument's codelists among
 * {@link MapBackedLibraryMetadataProvider#getCodelistsOfClass}'s — and the fluent
 * {@code model-qualifier-label} builder method.
 */
class MapBackedInstrumentCodelistsTest
{

    /** The {@code pref=} of a Clinical Classification instrument's codelist of one role. */
    private static Map<String, String> ccPref(String aInstrument, String aRole)
    {
        return Map.of("pref",
                "CDISC Clinical Classification " + aInstrument + " " + aRole + " Terminology");
    }


    /**
     * CCCAT carries the category value {@code HAMD 17} with the synonym {@code HAMD1}; HAMD1TC /
     * HAMD1TN are its Clinical Classification test-code / test-name codelists, HAMD2TC is another
     * instrument's test-code codelist of the same class.
     */
    private static MapBackedLibraryMetadataProvider provider()
    {
        return MapBackedLibraryMetadataProvider.builder() //
                .codelistTerms("CCCAT", "HAMD 17", "CGI") //
                .codelistTermSynonyms("CCCAT", "HAMD 17", List.of("HAMD1")) //
                .codelistTerms("HAMD1TC", "HAMD101", "HAMD102") //
                .codelistMeta("HAMD1TC", ccPref("HAMD 17", "Test Code")) //
                .codelistTerms("HAMD1TN", "HAMD1-Depressed Mood") //
                .codelistMeta("HAMD1TN", ccPref("HAMD 17", "Test Name")) //
                .codelistTerms("HAMD2TC", "HAMD201") //
                .codelistMeta("HAMD2TC", ccPref("HAMD 21", "Test Code")) //
                .build();
    }


    private static List<String> names(List<ICodeList> aCodelists)
    {
        return aCodelists.stream().map(ICodeList::getName).toList();
    }


    /** The category value's synonym plus the role's suffix names exactly one codelist per role. */
    @Test
    void theCategorySynonymPlusTheRoleSuffixNamesTheInstrumentsCodelist()
    {
        MapBackedLibraryMetadataProvider p = provider();
        assertEquals(List.of("HAMD1TC", "HAMD2TC"),
                names(p.getCodelistsOfClass("Clinical Classification", "Test Code")),
                "both test-code codelists are of the class; only one is the instrument's");
        assertEquals(List.of("HAMD1TC"), names(
                p.getCodelistsOfInstrument("Clinical Classification", "Test Code", "HAMD 17")));
        assertEquals(List.of("HAMD1TN"), names(
                p.getCodelistsOfInstrument("Clinical Classification", "Test Name", "HAMD 17")));
    }


    /**
     * Empty for a class with no category codelist, a role with no suffix, an empty value, a value
     * that is no term of the category codelist, and a term without synonyms.
     */
    @Test
    void anythingOutsideTheConventionAnswersNothing()
    {
        MapBackedLibraryMetadataProvider p = provider();
        assertEquals(List.of(),
                p.getCodelistsOfInstrument("Findings About", "Test Code", "HAMD 17"));
        assertEquals(List.of(),
                p.getCodelistsOfInstrument("Clinical Classification", "Category", "HAMD 17"));
        assertEquals(List.of(),
                p.getCodelistsOfInstrument("Clinical Classification", "Test Code", ""));
        assertEquals(List.of(),
                p.getCodelistsOfInstrument("Clinical Classification", "Test Code", "HAMD1"));
        assertEquals(List.of(),
                p.getCodelistsOfInstrument("Clinical Classification", "Test Code", "CGI"));
        // the class's category codelist is CCCAT; a Questionnaire reads QSCAT, undeclared here
        assertEquals(List.of(),
                p.getCodelistsOfInstrument("Questionnaire", "Test Code", "HAMD 17"));
    }


    /** {@code modelQualifierLabel} returns its builder, so declarations chain. */
    @Test
    void modelQualifierLabelChains()
    {
        MapBackedLibraryMetadataProvider p = MapBackedLibraryMetadataProvider.builder()
                .modelQualifierLabel("TERM", "Reported Term")
                .modelQualifierLabel("DECOD", "Dictionary-Derived Term").build();
        assertEquals(new QualifierName.Name("TERM"), p.getModelQualifierName("Reported Term"));
        assertEquals(new QualifierName.Name("DECOD"),
                p.getModelQualifierName("Dictionary-Derived Term"));
    }

}
