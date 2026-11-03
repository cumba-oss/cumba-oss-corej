package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * The {@code key_name} vocabulary leg of the store's field-manifest guard, kept in the engine while
 * {@link LibraryVariableAttributes} is engine code (PLAN-metadata-store-split P3; the rest of
 * {@code StoreFieldManifestTest} moved with the store to {@code cumba-cdisc-metadata-store}, and
 * this leg rejoins it in P4, when the class moves there too). The manifest resource is read from
 * the store module's jar, at its unchanged classpath path.
 */
class LibraryVariableAttributesManifestTest
{

    private static final String RESOURCE = "/metadata/store/field-manifest.json";

    /**
     * The manifest's variable scalars are the {@code key_name} vocabulary — one statement of the
     * set, not two. A key served but not stored empties the filter silently; a field stored but not
     * served makes the rule a load error.
     */
    @Test
    void theKeyNameVocabularyIsExactlyTheManifestsScalarVariableFields() throws IOException
    {
        JsonNode manifest;
        try (InputStream in = getClass().getResourceAsStream(RESOURCE))
        {
            assertNotNull(in, RESOURCE + " is not on the classpath");
            manifest = new ObjectMapper().readTree(in);
        }
        JsonNode variable = null;
        for (JsonNode level : manifest.get("levels"))
        {
            if ("variable".equals(level.get("level").asText()))
            {
                variable = level;
            }
        }
        assertNotNull(variable, "the manifest has no variable level");
        Set<String> declared = new TreeSet<>();
        for (JsonNode field : variable.get("fields"))
        {
            if ("scalar".equals(field.get("type").asText()))
            {
                declared.add(field.get("field").asText());
            }
        }
        assertEquals(declared, new TreeSet<>(LibraryVariableAttributes.KEYS),
                () -> "LibraryVariableAttributes.KEYS and the field manifest's scalar variable"
                        + " fields have drifted apart: if the store's field set really is meant to"
                        + " change, amend the audit table and " + RESOURCE
                        + " in the same commit.");
    }
}
