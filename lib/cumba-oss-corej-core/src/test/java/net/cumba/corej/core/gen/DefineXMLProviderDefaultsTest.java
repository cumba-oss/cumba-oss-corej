package net.cumba.corej.core.gen;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import net.cumba.corej.core.exec.DefineStandardReference;
import org.junit.jupiter.api.Test;

/**
 * The defaults of {@link DefineXMLProvider} — what a provider that declares nothing more answers:
 * no class, no domain, a standard reference it does not serve, and a data set declared exactly when
 * its dataset metadata is non-empty.
 */
class DefineXMLProviderDefaultsTest
{

    /** A provider with only its required reads: dataset AE has metadata, nothing else does. */
    private static DefineXMLProvider minimal()
    {
        return new DefineXMLProvider()
        {

            @Override
            public Map<String, String> getDatasetMetadata(String datasetName)
            {
                return "AE".equals(datasetName) ? Map.of("name", "AE") : Map.of();
            }


            @Override
            public List<Map<String, String>> getVariables(String datasetName)
            {
                return List.of();
            }


            @Override
            public List<Map<String, String>> getCodelistTerms(String codelistOID)
            {
                return List.of();
            }


            @Override
            public List<String> getDatasetNames()
            {
                return List.of("AE");
            }


            @Override
            public List<String> getKeyVariables(String datasetName)
            {
                return List.of();
            }
        };
    }


    @Test
    void aDataSetIsDeclaredExactlyWhenItHasDatasetMetadata()
    {
        assertTrue(minimal().declaresDataset("AE"));
        assertFalse(minimal().declaresDataset("CM"));
    }


    @Test
    void theOtherDefaultsDeclareNothing()
    {
        assertNull(minimal().getDeclaredClass("AE"));
        assertNull(minimal().getDeclaredDomain("AE"));
        assertSame(DefineStandardReference.NOT_SERVED, minimal().getStandardReference("AE"));
    }
}
