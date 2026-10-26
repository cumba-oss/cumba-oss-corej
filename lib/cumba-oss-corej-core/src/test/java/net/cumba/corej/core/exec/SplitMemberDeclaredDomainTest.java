package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.metadata.CdiscDomainResolver;
import net.cumba.corej.core.metadata.DefineXmlMetadataProvider;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.metadata.OdmDefineXMLProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.report.LibraryValidator;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.report.ValidationFinding;
import net.cumba.datatable.report.ValidationReport;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import net.cumba.datatable.values.DataValueType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-bugfix-engine-leftovers} EB2 (G-2), ruling EB-Q2 (c), 2026-10-24: a split member that
 * cannot name its domain itself — zero rows, or no / a blank {@code DOMAIN} column — resolves
 * through the attached Define-XML's {@code ItemGroupDef/@Domain}; without a Define it stays
 * unresolved (the "else (a)" half: no name guessing, {@code SplitDomainResolution}'s class
 * contract). Until EB2 a zero-row {@code FACE} made {@code ds_exists("FA")} false even with a
 * Define that declares {@code FACE} under {@code FA}, so every FA reader SKIPPED as absent.
 */
class SplitMemberDeclaredDomainTest
{

    private static MetadataProvider define() throws IOException
    {
        try (InputStream in = SplitMemberDeclaredDomainTest.class
                .getResourceAsStream("/define/define-split-member-domain.xml"))
        {
            return new DefineXmlMetadataProvider(
                    new OdmDefineXMLProvider(new DefineXmlParser().parse(in)), null);
        }
    }


    private static DatasetResolver.WithInventory inventory(IDataTable... tables)
    {
        Map<String, IDataTable> byName = new LinkedHashMap<>();
        for (IDataTable t : tables)
        {
            byName.put(t.getMetaData().getName(), t);
        }
        return new DatasetResolver.WithInventory()
        {

            @Override
            public @Nullable IDataTable resolve(String domainName)
            {
                return byName.get(domainName);
            }


            @Override
            public Set<String> availableDatasets()
            {
                return byName.keySet();
            }
        };
    }


    /** A zero-row FACE that carries the DOMAIN column (no row to read it from). */
    private static IDataTable zeroRowFace()
    {
        return MockTable.of().name("FACE").col("STUDYID").col("DOMAIN").build();
    }


    @Test
    void theDefineDeclaresTheDomainOfAZeroRowMember() throws IOException
    {
        IDataTable face = zeroRowFace();
        DatasetResolver.WithInventory declared = DatasetResolver.WithInventory
                .withDeclaredDomains(inventory(face), define());
        assertEquals("FA", declared.declaredDomainOf("FACE"));
        assertEquals("FA", CdiscDomainResolver.cdiscDomainOf(face, declared));
        assertTrue(SplitDomainResolution.isPresentAsDomain(declared, "FA"),
                "a Define declaring FACE under FA makes FA present");
        assertSame(face, SplitDomainResolution.resolveTableOrNull(declared, "FA", null),
                "the one member is the domain");
        // the sibling readers of a member's domain read the same declaration
        assertEquals(List.of(face), SplitDomainResolution.membersOf(declared, "FA", null));
        assertEquals(Set.of("FA"), declared.availableDomains());
    }


    @Test
    void withoutADefineTheMemberStaysUnresolved() throws IOException
    {
        IDataTable face = zeroRowFace();
        DatasetResolver.WithInventory plain = inventory(face);
        assertSame(plain, DatasetResolver.WithInventory.withDeclaredDomains(plain, null));
        assertNull(plain.declaredDomainOf("FACE"));
        assertFalse(SplitDomainResolution.isPresentAsDomain(plain, "FA"),
                "no Define, no declaration — never a guess from the name");
        assertEquals("FACE", CdiscDomainResolver.cdiscDomainOf(face, plain));
        // the forbidden name prefix: a zero-row ADSL never answers AD, Define or not
        IDataTable adsl = MockTable.of().name("ADSL").col("STUDYID").build();
        assertFalse(SplitDomainResolution.isPresentAsDomain(inventory(adsl), "AD"));
        assertFalse(SplitDomainResolution.isPresentAsDomain(
                DatasetResolver.WithInventory.withDeclaredDomains(inventory(adsl), define()),
                "AD"));
    }


    @Test
    void aDomainLessOrBlankDomainMemberReadsTheDeclarationToo() throws IOException
    {
        IDataTable noDomainColumn = MockTable.of().name("FACE").col("STUDYID", "S1", "S1").build();
        assertTrue(SplitDomainResolution.isPresentAsDomain(DatasetResolver.WithInventory
                .withDeclaredDomains(inventory(noDomainColumn), define()), "FA"));
        IDataTable blankDomain = MockTable.of().name("FACE").col("STUDYID", "S1").col("DOMAIN", "")
                .build();
        assertTrue(SplitDomainResolution.isPresentAsDomain(
                DatasetResolver.WithInventory.withDeclaredDomains(inventory(blankDomain), define()),
                "FA"));
    }


    @Test
    void theDomainCellWinsOverTheDeclaration() throws IOException
    {
        IDataTable face = MockTable.of().name("FACE").col("STUDYID", "S1").col("DOMAIN", "XX")
                .build();
        DatasetResolver.WithInventory declared = DatasetResolver.WithInventory
                .withDeclaredDomains(inventory(face), define());
        assertEquals("XX", CdiscDomainResolver.cdiscDomainOf(face, declared));
        assertFalse(SplitDomainResolution.isPresentAsDomain(declared, "FA"));
    }


    @Test
    void aSupplementalDatasetNeverJoinsItsParentDomain() throws IOException
    {
        // Define-XML 2.1: a SUPP-- ItemGroupDef's Domain is its PARENT's — reading it would make
        // SUPPFA a member of FA
        IDataTable suppfa = MockTable.of().name("SUPPFA").col("STUDYID").col("RDOMAIN").col("QNAM")
                .build();
        DatasetResolver.WithInventory declared = DatasetResolver.WithInventory
                .withDeclaredDomains(inventory(suppfa), define());
        assertEquals("FA", declared.declaredDomainOf("SUPPFA"), "the Define does say FA");
        assertEquals("SUPPFA", CdiscDomainResolver.cdiscDomainOf(suppfa, declared));
        assertFalse(SplitDomainResolution.isPresentAsDomain(declared, "FA"));
    }

    // ---- the production wiring -----------------------------------------------------------------


    private static List<Rule> faExistsRule() throws Exception
    {
        String json = """
                {
                  "rules": {
                    "EB2-FA": {
                      "Core": { "Id": "EB2-FA" },
                      "Sensitivity": "Study",
                      "Scope": { "Domains": { "Include": ["ALL"] } },
                      "Check": { "expression": "not ds_exists(\\"FA\\")" },
                      "Outcome": { "Message": "FA missing" }
                    }
                  }
                }
                """;
        return List.copyOf(RulePackageLoader.loadFromString(json).getRules().values());
    }


    private static MetadataProvider library()
    {
        return new MetadataLibraryProvider(TestMetadataFixtures.lib("study")
                .meta(MetadataKeys.STANDARD_NAME, "sdtmig")
                .meta(MetadataKeys.STANDARD_VERSION, "3-4")
                .table(TestMetadataFixtures.table("FA").label("Findings About")
                        .className("Findings")
                        .column(TestMetadataFixtures.column("STUDYID", 0, DataValueType.STRING)
                                .label("Study Identifier").core("Req").role("Identifier").build())
                        .build())
                .build());
    }


    private static List<String> faMissing(ValidationReport report)
    {
        return report.getMembers().stream().flatMap(m -> m.getFindings().stream())
                .map(ValidationFinding::getMessage).filter("FA missing"::equals).toList();
    }


    @Test
    void theRunsResolverReadsTheAttachedDefine() throws Exception
    {
        ValidationReport withDefine = LibraryValidator.builder().provider(library())
                .defineProvider(define()).rules(faExistsRule())
                .targetDataset("FACE", "face.json", zeroRowFace()).validate();
        assertEquals(List.of(), faMissing(withDefine),
                "the attached Define declares FACE under FA: FA is part of the submission");
        ValidationReport withoutDefine = LibraryValidator.builder().provider(library())
                .rules(faExistsRule()).targetDataset("FACE", "face.json", zeroRowFace()).validate();
        assertEquals(List.of("FA missing"), faMissing(withoutDefine),
                "no Define: the zero-row FACE names no domain, so FA is absent (no guessing)");
    }


    /**
     * Review RB2 L4 (TAKEN): the EXECUTION scope reads the declaration too — a {@code FACE} with
     * rows and no {@code DOMAIN} column, which the attached Define declares under {@code FA}, runs
     * the rules scoped to {@code FA}, as {@code ds_exists("FA")} already said it is part of
     * {@code FA}. Red-first: at {@code ad2ddcaf} the validator named the member's domain without
     * the resolver ({@code FACE}), so the FA-scoped rule never ran on it.
     */
    @Test
    void theExecutionScopeReadsTheDeclarationToo() throws Exception
    {
        String json = """
                {
                  "rules": {
                    "EB2-FA-SCOPE": {
                      "Core": { "Id": "EB2-FA-SCOPE" },
                      "Scope": { "Domains": { "Include": ["FA"] } },
                      "Check": { "expression": "STUDYID == \\"S1\\"" },
                      "Outcome": { "Message": "FA row" }
                    }
                  }
                }
                """;
        List<Rule> rules = List.copyOf(RulePackageLoader.loadFromString(json).getRules().values());
        IDataTable face = MockTable.of().name("FACE").col("STUDYID", "S1", "S1").build();
        ValidationReport withDefine = LibraryValidator.builder().provider(library())
                .defineProvider(define()).rules(rules).targetDataset("FACE", "face.json", face)
                .validate();
        assertEquals(2, faRows(withDefine), "the Define declares FACE under FA: the rule runs");
        ValidationReport withoutDefine = LibraryValidator.builder().provider(library()).rules(rules)
                .targetDataset("FACE", "face.json", face).validate();
        assertEquals(0, faRows(withoutDefine), "no Define: FACE names no domain, FA is not run");
    }


    private static long faRows(ValidationReport report)
    {
        return report.getMembers().stream().flatMap(m -> m.getFindings().stream())
                .filter(f -> "FA row".equals(f.getMessage()))
                .mapToLong(ValidationFinding::getRowCount).sum();
    }
}
