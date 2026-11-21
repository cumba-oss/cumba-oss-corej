package net.cumba.corej.core.metadata;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-corej-engine-cdash-metadata} P5 (E-7, CE-D14 (ii)): {@link DeclaredDomainTable} is
 * the loaded table plus one metadata entry — every read is the base's, only the metadata carries
 * the declared domain. Its forwarding is checked against the interface itself, so a read the
 * interface gains later is not silently answered by a slow default over this wrapper.
 */
class DeclaredDomainTableTest
{

    private static IDataTable base()
    {
        return MockTable.of().name("AE_EXPORT").col("STUDYID", "S1", "S1")
                .col("AETERM", "HEADACHE", "NAUSEA").build();
    }


    @Test
    void theMetadataCarriesTheDeclaredDomainAndEverythingElseIsTheBases()
    {
        IDataTable base = base();
        DeclaredDomainTable declared = DeclaredDomainTable.declare(base, " ae ");

        assertEquals("AE", declared.declaredDomain());
        assertSame(base, declared.base());
        assertEquals("AE",
                declared.getMetaData().getMetaData(CdiscDomainResolver.DECLARED_DOMAIN_KEY));
        assertNull(base.getMetaData().getMetaData(CdiscDomainResolver.DECLARED_DOMAIN_KEY),
                "the base is never changed");
        assertEquals(base.getMetaData().getName(), declared.getMetaData().getName());
        assertEquals(base.getMetaData().getColumnCount(), declared.getMetaData().getColumnCount());
        assertEquals(base.getRowCount(), declared.getRowCount());
        assertEquals("NAUSEA", declared.getValue(1, "AETERM"));
        assertEquals(base.getDataValue(1, 1), declared.getDataValue(1, 1));
        assertEquals(base.reader(1).kind(), declared.reader(1).kind(),
                "a reader keeps the base's kind");
        assertSame(declared.getMetaData(), declared.getMetaData(), "built once per base metadata");
    }


    @Test
    void reDeclaringReplacesTheDomainInsteadOfWrappingTwice()
    {
        IDataTable base = base();
        DeclaredDomainTable twice = DeclaredDomainTable
                .declare(DeclaredDomainTable.declare(base, "AE"), "CM");
        assertSame(base, twice.base());
        assertEquals("CM",
                twice.getMetaData().getMetaData(CdiscDomainResolver.DECLARED_DOMAIN_KEY));
        assertEquals("CM", CdiscDomainResolver.declaredDomainOf(twice));
    }


    @Test
    void aBlankDomainIsRefused()
    {
        assertThrows(IllegalArgumentException.class,
                () -> DeclaredDomainTable.declare(base(), " "));
    }


    /**
     * Every instance method of {@link IDataTable} is forwarded here, except the display-format
     * reads the engine never makes (internal-only: the OSS twin's interface has none, and this file
     * is shared byte for byte).
     */
    @Test
    void everyReadOfTheInterfaceIsForwarded() throws NoSuchMethodException
    {
        Set<String> displayFormatReads = Set.of("getFormatCatalog", "getFormatAt",
                "getFormattedDataValue", "getCellFormat");
        List<String> notForwarded = new ArrayList<>();
        for (Method m : IDataTable.class.getMethods())
        {
            if (Modifier.isStatic(m.getModifiers()) || displayFormatReads.contains(m.getName())
                    || (m.getName().equals("getDataValue") && m.getParameterCount() == 3))
            {
                continue;
            }
            Method impl = DeclaredDomainTable.class.getMethod(m.getName(), m.getParameterTypes());
            if (impl.getDeclaringClass() != DeclaredDomainTable.class)
            {
                notForwarded.add(m.toGenericString());
            }
        }
        assertEquals(List.of(), notForwarded);
    }
}
