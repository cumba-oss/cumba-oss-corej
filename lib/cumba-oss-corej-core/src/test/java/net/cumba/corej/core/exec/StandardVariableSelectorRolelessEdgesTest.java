package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * {@link StandardVariableSelector#rolelessDatasetColumns}: a role-less library variable written
 * with the {@code --} prefix is the dataset's column under the dataset's prefix, the dataset's
 * FIRST column included; a variable with a role is not role-less.
 */
class StandardVariableSelectorRolelessEdgesTest
{

    @Test
    void aPrefixedRolelessVariableIsTheDatasetsColumnTheFirstIncluded()
    {
        IDataTable ae = MockTable.of().name("AE").col("AETERM", "x").col("DOMAIN", "AE")
                .col("AESEV", "MILD").col("STUDYID", "S1").build();
        List<Map<String, String>> library = List.of(Map.of("name", "--TERM", "role", ""),
                Map.of("name", "STUDYID", "role", ""), Map.of("name", "--SEV", "role", "Record"),
                Map.of("name", "--OUT", "role", ""));
        assertEquals(List.of("AETERM", "STUDYID"),
                StandardVariableSelector.rolelessDatasetColumns(library, ae));
    }
}
