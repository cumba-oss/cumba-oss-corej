package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * {@link StandardVariableSelector}'s role predicate ({@code PLAN-bugfix-finding-keys-null-role} T4,
 * FK-2): a variable row without a {@code role} — every ADaM row the store serves — is not a
 * natural-key role. {@code NATURAL_KEY_ROLES} is a {@code Set.of}, whose {@code contains(null)}
 * throws, so the predicate threw instead of answering.
 */
class StandardVariableSelectorTest
{

    @Test
    void aRowWithoutARoleIsNotANaturalKeyRole()
    {
        assertFalse(StandardVariableSelector.isNaturalKeyRole(Map.of("name", "AVAL")));
    }


    @Test
    void aBlankRoleIsNotANaturalKeyRole()
    {
        assertFalse(StandardVariableSelector.isNaturalKeyRole(Map.of("name", "AVAL", "role", "")));
        assertFalse(StandardVariableSelector.isNaturalKeyRole(Map.of("name", "AVAL", "role", " ")));
    }


    @Test
    void theNaturalKeyRolesAreExactlyTheQualifierAndTimingRoles()
    {
        for (String role : List.of("Timing", "Record Qualifier", "Variable Qualifier",
                "Result Qualifier", "Synonym Qualifier", "Grouping Qualifier"))
        {
            assertTrue(StandardVariableSelector.isNaturalKeyRole(Map.of("name", "X", "role", role)),
                    role);
        }
        for (String role : List.of("Topic", "Identifier", "Rule", "timing"))
        {
            assertFalse(
                    StandardVariableSelector.isNaturalKeyRole(Map.of("name", "X", "role", role)),
                    role);
        }
    }


    /**
     * The selector over a role-less row: the row is filtered out, the walk completes, and the
     * role-bearing rows still answer in library order.
     */
    @Test
    void selectingByRoleOverARolelessRowKeepsTheRoleBearingRows()
    {
        IDataTable lb = MockTable.of().col("USUBJID", "S1").col("LBTESTCD", "GLUC")
                .col("VISITNUM", "1").col("LBCAT", "CHEM").col("LBSPEC", "BLOOD").name("LB")
                .build();
        MetadataProvider library = new VariableRowsLibrary(
                List.of(Map.of("name", "LBCAT", "role", "Grouping Qualifier"),
                        Map.of("name", "LBSPEC"), Map.of("name", "VISITNUM", "role", "Timing")));

        assertEquals(List.of("LBCAT", "VISITNUM"), StandardVariableSelector.select(library, lb,
                _ -> null, StandardVariableSelector::isNaturalKeyRole));
    }

}
