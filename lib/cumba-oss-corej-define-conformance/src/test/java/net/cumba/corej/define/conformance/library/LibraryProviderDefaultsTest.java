package net.cumba.corej.define.conformance.library;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * {@link LibraryProvider}'s default methods over a provider implementing only the abstract ones.
 */
class LibraryProviderDefaultsTest
{

    /** Knows one variable's codelist, and nothing else. */
    private static final LibraryProvider SINGLE = new LibraryProvider()
    {

        @Override
        public Optional<String> datasetLabel(String aStandardName, String aStandardVersion,
                String aDatasetName)
        {
            return Optional.empty();
        }


        @Override
        public Optional<String> variableLabel(String aStandardName, String aStandardVersion,
                String aDatasetName, String aVariableName)
        {
            return Optional.empty();
        }


        @Override
        public Optional<String> variableCodelistCCode(String aStandardName, String aStandardVersion,
                String aDatasetName, String aVariableName)
        {
            return "SEX".equals(aVariableName) ? Optional.of("C66731") : Optional.empty();
        }


        @Override
        public Optional<String> qualifierVariableLabel(String aStandardName,
                String aStandardVersion, String aFragment)
        {
            return Optional.empty();
        }
    };

    @Test
    void aSingleCodelistProviderServesTheListFormAsOneElement()
    {
        assertEquals(List.of("C66731"),
                SINGLE.variableCodelistCCodes("SDTMIG", "3.4", "DM", "SEX"));
        assertEquals(List.of(), SINGLE.variableCodelistCCodes("SDTMIG", "3.4", "DM", "AGE"));
    }
}
