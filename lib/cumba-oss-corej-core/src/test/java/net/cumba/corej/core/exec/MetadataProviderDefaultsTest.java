package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import net.cumba.datatable.IDataTable;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 W5 (RETVAL): {@link MetadataProvider}'s structure-keyed variable read defaults to the
 * domain-keyed one — the whole answer of a domain-keyed (SDTM) provider.
 */
class MetadataProviderDefaultsTest
{

    @Test
    void theStructureKeyedReadDefaultsToTheDomainKeyedOne()
    {
        Map<String, String> aeterm = Map.of("name", "AETERM", "label", "Reported Term");
        MetadataProvider provider = new StubMetadataProvider().variable("AE", aeterm);
        IDataTable ae = RealTables.of("AE").str("AETERM", "x").build();
        assertEquals(aeterm, provider.getVariableMetadata(ae, List.of("OCCURRENCE DATA STRUCTURE"),
                List.of(), "AE", "AETERM"));
    }
}
