package net.cumba.corej.core.run;

import static net.cumba.corej.core.run.ProxyFakes.fake;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.function.Supplier;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.metadata.CdiscDomainResolver;
import net.cumba.corej.core.metadata.DeclaredDomainTable;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-bugfix-define-declared-domain-reads} (P70) DDR-T4 / DDR-T6 at
 * {@link StudyValidationService.DomainAliases}: the Define's declaration enters the per-dataset
 * slot only where the one-argument domain read differs from the two-argument one, every other table
 * is the object the loader returned, and a supplier invoked before the Define is bound throws
 * (DDR-D4's tripwire).
 */
class StudyValidationServiceDomainAliasesTest
{

    /** A Define provider declaring {@code aDomains} by data set name, nothing else. */
    private static MetadataProvider define(Map<String, String> aDomains)
    {
        return fake(MetadataProvider.class,
                (m, a) -> "getDeclaredDatasetDomain".equals(m.getName())
                        ? aDomains.get(String.valueOf(a[0]))
                        : ProxyFakes.emptyAnswer(m.getReturnType()));
    }


    private static IDataTable faceBlank()
    {
        return MockTable.of().name("FACE").col("STUDYID", "S1", "S1").col("DOMAIN", "", "")
                .col("FATESTCD", "SEV", "OCCUR").build();
    }


    /** DDR-T6: a supplier invoked before {@code bindDefine} throws; after it, it loads. */
    @Test
    void aSupplierLoadedBeforeTheDefineIsBoundThrows()
    {
        IDataTable table = faceBlank();
        StudyValidationService.DomainAliases aliases = new StudyValidationService.DomainAliases(
                Map.of());
        Supplier<IDataTable> supplier = aliases.declaring("FACE", () -> table);
        IllegalStateException e = assertThrows(IllegalStateException.class, supplier::get);
        assertTrue(e.getMessage().contains("FACE"), e.getMessage());

        aliases.bindDefine(null);
        assertSame(table, supplier.get(), "no Define: the loaded table itself");
        assertThrows(IllegalStateException.class, () -> aliases.bindDefine(null), "bound once");
    }


    /** DDR-T2 / T3 at the slot: a blank-DOMAIN member the Define declares carries the domain. */
    @Test
    void aMemberWithoutACellDeclaresTheDefinesDomain()
    {
        IDataTable table = faceBlank();
        IDataTable declared = StudyValidationService.DomainAliases.declaredByDefine(table,
                define(Map.of("FACE", "FA")));
        DeclaredDomainTable slot = assertInstanceOf(DeclaredDomainTable.class, declared);
        assertSame(table, slot.base());
        assertEquals("FA", CdiscDomainResolver.cdiscDomainOf(declared));
        assertEquals("FACE", CdiscDomainResolver.cdiscDomainOf(table), "the base is untouched");
    }


    /** DDR-T4: every table whose two reads agree is returned as the same object. */
    @Test
    void aTableWhoseReadsAgreeIsTheSameObject()
    {
        MetadataProvider define = define(Map.of("DM", "DM", "SUPPFA", "FA", "LBCH", "VS"));
        IDataTable dm = MockTable.of().name("DM").col("DOMAIN", "DM").col("USUBJID", "1").build();
        IDataTable suppfa = MockTable.of().name("SUPPFA").col("RDOMAIN", "FA").col("QNAM", "X")
                .build();
        IDataTable lbch = MockTable.of().name("LBCH").col("DOMAIN", "LB").col("LBTESTCD", "A")
                .build();
        IDataTable undeclared = faceBlank();
        assertSame(dm, StudyValidationService.DomainAliases.declaredByDefine(dm, define));
        assertSame(suppfa, StudyValidationService.DomainAliases.declaredByDefine(suppfa, define),
                "a supplemental data set never declares a domain");
        assertSame(lbch, StudyValidationService.DomainAliases.declaredByDefine(lbch, define),
                "the DOMAIN cell wins over the Define");
        assertSame(undeclared,
                StudyValidationService.DomainAliases.declaredByDefine(undeclared, define),
                "the Define does not declare FACE");
        assertSame(undeclared,
                StudyValidationService.DomainAliases.declaredByDefine(undeclared, null),
                "no Define");
    }


    /**
     * DDR-T5 at the slot: an aliased member the Define declares otherwise is re-declared from its
     * base, and a declared scenario is kept.
     */
    @Test
    void theDefineReDeclaresAnAliasedMemberAndKeepsItsScenario()
    {
        IDataTable demog = MockTable.of().name("DEMOG").col("STUDYID", "S1").build();
        StudyValidationService.DomainAliases aliases = new StudyValidationService.DomainAliases(
                Map.of("DEMOG", "LB"));
        Supplier<IDataTable> supplier = aliases.declaring("DEMOG", () -> demog);
        aliases.bindDefine(define(Map.of("DEMOG", "DM")));
        IDataTable loaded = supplier.get();
        DeclaredDomainTable slot = assertInstanceOf(DeclaredDomainTable.class, loaded);
        assertSame(demog, slot.base(), "never wrapped twice");
        assertEquals("DM", CdiscDomainResolver.cdiscDomainOf(loaded));

        DeclaredDomainTable scenario = DeclaredDomainTable.declareScenario(loaded, "THREE");
        IDataTable again = StudyValidationService.DomainAliases.declaredByDefine(
                DeclaredDomainTable.declare(scenario, "LB"), define(Map.of("DEMOG", "DM")));
        DeclaredDomainTable redeclared = assertInstanceOf(DeclaredDomainTable.class, again);
        assertEquals("DM", redeclared.declaredDomain());
        assertEquals("THREE", redeclared.getMetaData()
                .getMetaData(net.cumba.corej.core.exec.CdashPlacement.DECLARED_SCENARIO_KEY));
    }
}
