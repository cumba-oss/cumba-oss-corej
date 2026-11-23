package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.List;
import java.util.Map;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.view.OverlayDataTable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-engine-gap-occds-domain-templates} OT-D9 (H1 / H2) — the {@code .cdt} harness runs
 * the store's domain-template tier exactly as the product does: a scenario's {@code #library} row
 * {@code --SEV} resolves the {@code AESEV} of a dataset whose occurrence columns name {@code AE}
 * through the structure-keyed (five-argument) read, which passes the dataset's source domains; the
 * domain-keyed (two-argument) read has no dataset and so no domain. Without the override every
 * {@code --} scenario would read nothing where the product reads the template (review H5 of
 * {@code PLAN-library-template-label-resolution}: the harness must execute the leg it tests).
 */
class MapBackedDomainTemplateTest
{

    private static final Map<String, String> SEV = Map.of("name", "--SEV", "label",
            "Severity/Intensity", "simpleDatatype", "Char", "core", "Perm", "codelist", "AESEV");

    private static MapBackedLibraryMetadataProvider provider()
    {
        return MapBackedLibraryMetadataProvider.builder().standard("adamig")
                .variableMetadata("ADAE", "--SEV", SEV).build();
    }


    private static IDataTable table(String aName, String... aColumns)
    {
        OverlayDataTable t = OverlayDataTable.empty(aName, aName, 1);
        for (String column : aColumns)
        {
            t.addColumn(column);
            t.setValue(0, column, "x");
        }
        return t;
    }


    /** H1 — the structure-keyed read expands {@code --SEV} for an AE dataset, no label served. */
    @Test
    void h1_theStructureKeyedReadExpandsTheDomainTemplate()
    {
        Map<String, String> r = provider().getVariableMetadata(
                table("ADAE", "USUBJID", "AETERM", "AESEV"), List.of("OCCURRENCE DATA STRUCTURE"),
                List.of(), "ADAE", "AESEV");
        assertEquals(Map.of("name", "--SEV", "simpleDatatype", "Char", "core", "Perm", "codelist",
                "AESEV"), r);
        assertFalse(r.containsKey("label"));
    }


    /**
     * H2 — controls: the two-argument read stays empty (no dataset, no domain), and a dataset whose
     * occurrence columns name another domain reads nothing either (OT-D1).
     */
    @Test
    void h2_theDomainKeyedReadAndAnotherDomainStayEmpty()
    {
        assertEquals(Map.of(), provider().getVariableMetadata("ADAE", "AESEV"));
        assertEquals(Map.of(),
                provider().getVariableMetadata(table("ADAE", "USUBJID", "MHTERM", "AESEV"),
                        List.of("OCCURRENCE DATA STRUCTURE"), List.of(), "ADAE", "AESEV"));
    }
}
