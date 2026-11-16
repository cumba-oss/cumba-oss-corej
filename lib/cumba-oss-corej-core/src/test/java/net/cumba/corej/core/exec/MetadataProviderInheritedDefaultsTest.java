package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.cdisc.metadata.store.CodetableRole;
import org.junit.jupiter.api.Test;

/**
 * The answers {@link MetadataProvider}'s defaults give a provider that overrides none of them (a
 * {@link StubMetadataProvider}): "not available" stays {@code null} (never an empty value a caller
 * would read as an answer), the unbound CDASH Model and the no-lookup codetable answer are the
 * documented sentinels, and the core-filtered column order keeps exactly the fields of the cores
 * asked for, in column order — with or without a placement.
 */
class MetadataProviderInheritedDefaultsTest
{

    private static StubMetadataProvider provider()
    {
        return new StubMetadataProvider().variable("AE", Map.of("name", "STUDYID", "core", "Req"))
                .variable("AE", Map.of("name", "AESEQ", "core", "Req"))
                .variable("AE", Map.of("name", "AETERM", "core", "Exp"))
                .variable("AE", Map.of("name", "AENOCORE"))
                .variable("AE", Map.of("name", "AESPID", "core", "Perm"));
    }


    /** The "not available" defaults are {@code null}, the sentinels are the documented ones. */
    @Test
    void theNotAvailableDefaultsAreNullAndTheSentinelsDocumented()
    {
        MetadataProvider p = provider();
        assertNull(p.getVersion(), "no version configured");
        assertNull(p.getDeclaredDatasetDomain("FACE"), "not declared");
        assertNull(p.getStandardVariableNames(), "no product: variable_names() SKIPs");
        assertSame(CdashModel.NONE, p.cdashModel());
        assertSame(CodetableAnswer.NO_LOOKUP,
                p.getCodetableTerms("CT", "LB", List.of("LBTESTCD"), CodetableRole.RESULT));
    }


    /**
     * The core filter keeps the fields of the cores asked for, in column order; a field with no
     * core is never kept; the placement-keyed forms answer as the plain ones.
     */
    @Test
    void theCoreFilterKeepsTheAskedCoresInColumnOrder()
    {
        MetadataProvider p = provider();
        assertEquals(List.of("STUDYID", "AESEQ", "AESPID"),
                p.getColumnOrderOfCores("AE", Set.of("Req", "Perm")));
        assertEquals(List.of("AETERM"), p.getColumnOrderOfCores("AE", Set.of("Exp")));
        assertEquals(List.of(), p.getColumnOrderOfCores("AE", Set.of("Cond")));
        CdashPlacement placement = CdashPlacement.undeclared("AE");
        assertEquals(List.of("AETERM"), p.getColumnOrderOfCores("AE", Set.of("Exp"), placement));
        assertEquals(Map.of("name", "AETERM", "core", "Exp"),
                p.getVariableMetadata("AE", "AETERM", placement));
    }

}
