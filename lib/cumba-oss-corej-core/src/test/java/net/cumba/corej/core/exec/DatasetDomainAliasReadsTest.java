package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import net.cumba.cdisc.define.DefineXmlParser;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.metadata.CdiscDomainResolver;
import net.cumba.corej.core.metadata.DeclaredDomainTable;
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
 * {@code PLAN-corej-engine-cdash-metadata} P5 (E-7, CE-Q3 (a), CE-D14 (ii)): a data set that
 * declares its domain ({@link DeclaredDomainTable}, what the run's dataset → domain alias map makes
 * of a member it names) is that domain for every domain reader — the one-argument
 * {@link CdiscDomainResolver#cdiscDomainOf(IDataTable)} the library lists read
 * ({@code get_column_order_from_library()}), {@link DatasetIdentity#domainPrefix} ({@code --}),
 * {@link DatasetIdentity#unsplitNameFromData} (scope matching) and the two-argument read with the
 * run's resolver. Precedence: the row-0 {@code DOMAIN} cell, then the Define-XML's declaration,
 * then the alias, then the name. Review B-H4 / look N4: an alias read only in {@code domainPrefix}
 * would resolve {@code --} but never select a {@code Scope.Domains} rule nor reach the 19
 * one-argument reads.
 */
class DatasetDomainAliasReadsTest
{

    /** A CDASH collection export: its name is not a domain code and it has no DOMAIN column. */
    private static IDataTable aeExport()
    {
        return MockTable.of().name("AE_EXPORT").col("STUDYID", "S1", "S1", "S1")
                .col("SUBJID", "001", "002", "003").col("AETERM", "HEADACHE", "NAUSEA", "FEVER")
                .build();
    }


    @Test
    void anAliasedDatasetIsItsDeclaredDomainForEveryDomainRead()
    {
        IDataTable plain = aeExport();
        assertEquals("AE_EXPORT", CdiscDomainResolver.cdiscDomainOf(plain), "control: the name");
        assertEquals("AE_EXPORT", DatasetIdentity.domainPrefix(plain));
        assertEquals("AE_EXPORT", DatasetIdentity.unsplitNameFromData(plain));

        IDataTable aliased = DeclaredDomainTable.declare(plain, "ae");
        assertEquals("AE", CdiscDomainResolver.declaredDomainOf(aliased));
        assertEquals("AE", CdiscDomainResolver.cdiscDomainOf(aliased));
        assertEquals("AE", CdiscDomainResolver.cdiscDomainOf(aliased, null));
        assertEquals("AE", CdiscDomainResolver.cdiscDomainOf(aliased, inventory(aliased)));
        assertEquals("AE", DatasetIdentity.domainPrefix(aliased), "-- resolves to AE");
        assertEquals("AE", DatasetIdentity.variableWildcardPrefix(aliased,
                DatasetIdentity.domainPrefix(aliased)));
        assertEquals("AE", DatasetIdentity.unsplitNameFromData(aliased), "scope matching");
        // presence: ds_exists("AE") / study_domains() find the aliased member
        DatasetResolver.WithInventory inv = inventory(aliased);
        assertTrue(SplitDomainResolution.isPresentAsDomain(inv, "AE"));
        assertEquals(Set.of("AE"), inv.availableDomains());
    }


    @Test
    void theRowZeroDomainCellWinsOverTheAlias()
    {
        IDataTable withCell = DeclaredDomainTable.declare(MockTable.of().name("AE_EXPORT")
                .col("STUDYID", "S1").col("DOMAIN", "CM").col("AETERM", "NAUSEA").build(), "AE");
        assertEquals("CM", CdiscDomainResolver.cdiscDomainOf(withCell));
        assertEquals("CM", CdiscDomainResolver.cdiscDomainOf(withCell, inventory(withCell)));
        assertEquals("CM", DatasetIdentity.domainPrefix(withCell));
        assertEquals("CM", DatasetIdentity.unsplitNameFromData(withCell));
        // a blank cell says nothing: the alias answers
        IDataTable blankCell = DeclaredDomainTable.declare(
                MockTable.of().name("AE_EXPORT").col("STUDYID", "S1").col("DOMAIN", "").build(),
                "AE");
        assertEquals("AE", CdiscDomainResolver.cdiscDomainOf(blankCell));
        assertEquals("AE", DatasetIdentity.unsplitNameFromData(blankCell));
    }


    @Test
    void theDefineDeclarationWinsOverTheAlias() throws IOException
    {
        // the Define declares FACE under FA; the alias says AE
        IDataTable face = DeclaredDomainTable
                .declare(MockTable.of().name("FACE").col("STUDYID", "S1", "S1").build(), "AE");
        DatasetResolver.WithInventory declared = DatasetResolver.WithInventory
                .withDeclaredDomains(inventory(face), define());
        assertEquals("FA", CdiscDomainResolver.cdiscDomainOf(face, declared));
        assertTrue(SplitDomainResolution.isPresentAsDomain(declared, "FA"));
        assertEquals(Set.of("FA"), declared.availableDomains());
        // without the run's Define the alias is what the data set says
        assertEquals("AE", CdiscDomainResolver.cdiscDomainOf(face, inventory(face)));
    }


    @Test
    void aSupplementalDatasetNeverDeclaresADomain()
    {
        IDataTable suppae = DeclaredDomainTable.declare(
                MockTable.of().name("SUPPAE").col("STUDYID").col("RDOMAIN").col("QNAM").build(),
                "AE");
        assertNull(CdiscDomainResolver.declaredDomainOf(suppae));
        assertEquals("SUPPAE", CdiscDomainResolver.cdiscDomainOf(suppae));
        IDataTable relrec = DeclaredDomainTable
                .declare(MockTable.of().name("RELX").col("STUDYID").col("RDOMAIN").build(), "AE");
        assertNull(CdiscDomainResolver.declaredDomainOf(relrec),
                "an RDOMAIN column marks a relationship data set whatever its name");
    }

    // ---- a one-argument library read: get_column_order_from_library() ------------------------


    @Test
    void columnOrderFromLibraryOnTheAliasedDatasetAnswersAesOrder()
    {
        DomainKeyedLibrary lib = new DomainKeyedLibrary();
        lib.columnOrders.put("AE", List.of("STUDYID", "DOMAIN", "USUBJID", "AESEQ", "AETERM"));
        IDataTable aliased = DeclaredDomainTable.declare(aeExport(), "AE");
        assertEquals(List.of("STUDYID", "DOMAIN", "USUBJID", "AESEQ", "AETERM"),
                list(LibraryLists.columnOrderFromLibrary(run(aliased, lib), List.of())));
        assertEquals(List.of("AE"), lib.asked, "the library was asked for AE, nothing else");
    }

    // ---- the production wiring: scope selection through the validator ------------------------


    private static List<Rule> scopedRules() throws Exception
    {
        String json = """
                {
                  "rules": {
                    "P5-AE": {
                      "Core": { "Id": "P5-AE" },
                      "Scope": { "Domains": { "Include": ["AE"] } },
                      "Check": { "expression": "STUDYID == \\"S1\\"" },
                      "Outcome": { "Message": "AE row" }
                    },
                    "P5-FA": {
                      "Core": { "Id": "P5-FA" },
                      "Scope": { "Domains": { "Include": ["FA"] } },
                      "Check": { "expression": "STUDYID == \\"S1\\"" },
                      "Outcome": { "Message": "FA row" }
                    }
                  }
                }
                """;
        return List.copyOf(RulePackageLoader.loadFromString(json).getRules().values());
    }


    @Test
    void theExecutionScopeFollowsTheAliasAndTheDefineOutranksIt() throws Exception
    {
        IDataTable face = MockTable.of().name("FACE").col("STUDYID", "S1", "S1").build();
        IDataTable aliased = DeclaredDomainTable.declare(face, "AE");

        ValidationReport noDefine = LibraryValidator.builder().provider(library())
                .rules(scopedRules()).targetDataset("FACE", "face.json", aliased).validate();
        assertEquals(2, rows(noDefine, "AE row"), "the alias selects the AE-scoped rule");
        assertEquals(0, rows(noDefine, "FA row"));

        ValidationReport withDefine = LibraryValidator.builder().provider(library())
                .defineProvider(define()).rules(scopedRules())
                .targetDataset("FACE", "face.json", aliased).validate();
        assertEquals(0, rows(withDefine, "AE row"), "the Define's declaration wins");
        assertEquals(2, rows(withDefine, "FA row"));

        ValidationReport plain = LibraryValidator.builder().provider(library()).rules(scopedRules())
                .targetDataset("FACE", "face.json", face).validate();
        assertEquals(0, rows(plain, "AE row"), "control: no alias, FACE is no AE member");
    }

    // ---- fixtures ----------------------------------------------------------------------------


    private static long rows(ValidationReport report, String message)
    {
        return report.getMembers().stream().flatMap(m -> m.getFindings().stream())
                .filter(f -> message.equals(f.getMessage()))
                .mapToLong(ValidationFinding::getRowCount).sum();
    }


    private static MetadataProvider define() throws IOException
    {
        try (InputStream in = DatasetDomainAliasReadsTest.class
                .getResourceAsStream("/define/define-split-member-domain.xml"))
        {
            return new DefineXmlMetadataProvider(
                    new OdmDefineXMLProvider(new DefineXmlParser().parse(in)), null);
        }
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
                .table(TestMetadataFixtures.table("AE").label("Adverse Events").className("Events")
                        .column(TestMetadataFixtures.column("STUDYID", 0, DataValueType.STRING)
                                .label("Study Identifier").core("Req").role("Identifier").build())
                        .build())
                .build());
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


    private static EvalRun run(IDataTable table, MetadataProvider library)
    {
        return EvalRun.fullRange(EvaluationContext.builder().table(table).ruleId("P5-ORDER")
                .libraryProvider(library).datasetResolver(inventory(table)).build());
    }


    @SuppressWarnings("unchecked")
    private static List<Object> list(Vector v)
    {
        assertTrue(v instanceof ConstVector, "a dataset-level list is one broadcast constant");
        return (List<Object>) Objects.requireNonNull(v.value(0).present());
    }

    /** A library that knows column orders by CDISC domain code, and records what it was asked. */
    private static final class DomainKeyedLibrary implements MetadataProvider
    {

        final Map<String, List<String>> columnOrders = new LinkedHashMap<>();

        final List<String> asked = new java.util.ArrayList<>();

        @Override
        public List<String> getRequiredVariables(String domain)
        {
            return List.of();
        }


        @Override
        public List<String> getExpectedVariables(String domain)
        {
            return List.of();
        }


        @Override
        public List<String> getColumnOrder(String domain)
        {
            asked.add(domain);
            return columnOrders.getOrDefault(domain, List.of());
        }


        @Override
        public boolean isDomainCustom(String domain)
        {
            return false;
        }


        @Override
        public List<String> getCodelistTerms(String codelistCode)
        {
            return List.of();
        }


        @Override
        public Map<String, String> getVariableMetadata(String domain, String variable)
        {
            return Map.of();
        }


        @Override
        public List<Map<String, String>> getDomainVariables(String domain)
        {
            return List.of();
        }


        @Override
        public Map<String, String> getDatasetMetadata(String domain)
        {
            return Map.of();
        }


        @Override
        public Optional<Boolean> isCodelistExtensible(String codelistName)
        {
            return Optional.empty();
        }


        @Override
        public String getStandard()
        {
            return "sdtmig";
        }
    }
}
