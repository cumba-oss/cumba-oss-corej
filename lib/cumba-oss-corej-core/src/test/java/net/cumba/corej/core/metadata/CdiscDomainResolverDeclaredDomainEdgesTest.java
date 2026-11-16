package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * {@link CdiscDomainResolver#declaredDomainOf}: a declared domain is read for an ordinary data set,
 * never for a supplemental / relationship one — named {@code SUPP…} or {@code SQ…}, or carrying an
 * {@code RDOMAIN} column wherever it stands, the first column included.
 */
class CdiscDomainResolverDeclaredDomainEdgesTest
{

    private static IDataTable declared(IDataTable aTable)
    {
        return DeclaredDomainTable.declare(aTable, "AE");
    }


    @Test
    void anOrdinaryDataSetsDeclarationIsRead()
    {
        assertEquals("AE", CdiscDomainResolver.declaredDomainOf(
                declared(MockTable.of().name("AE_EXPORT").col("AETERM", "X").build())));
    }


    @Test
    void aSupplementalOrRelationshipDataSetDeclaresNothing()
    {
        assertNull(CdiscDomainResolver.declaredDomainOf(
                declared(MockTable.of().name("SUPPAE").col("QNAM", "X").build())));
        assertNull(CdiscDomainResolver
                .declaredDomainOf(declared(MockTable.of().name("SQAE").col("QNAM", "X").build())));
        assertNull(
                CdiscDomainResolver.declaredDomainOf(declared(MockTable.of().name("AE_SUPP_EXPORT")
                        .col("RDOMAIN", "AE").col("QNAM", "X").build())),
                "RDOMAIN as the FIRST column");
        assertNull(CdiscDomainResolver.declaredDomainOf(declared(
                MockTable.of().name("REL").col("STUDYID", "S1").col("RDOMAIN", "AE").build())));
    }
}
