package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.RulePackage;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.report.ValidationReport;
import net.cumba.datatable.report.ValidationReportMember;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import org.junit.jupiter.api.Test;

/**
 * Sink E of {@code PLAN-corej-memory-footprint} (§2.2): the target datasets run — and the report
 * lists them — in <b>insertion order</b>, and the resolver's inventory ({@code availableDatasets()}
 * — what {@code dataset_names()}, {@code study_domains()} and the split-sibling lists iterate)
 * keeps insertion order too: targets first, then the references. Both used to go through
 * {@code Map.copyOf}, whose iteration order is randomised per JVM, so the run order, the report's
 * member order, the study representative and every inventory-ordered value varied from run to run.
 * Twelve datasets make a random order equal to the insertion order with probability 1 / 12!.
 */
class LibraryValidatorDatasetOrderTest
{

    private static final List<String> TARGETS = List.of("TS", "DM", "AE", "LB", "VS", "EX", "CM",
            "MH", "DS", "SV", "QS", "FA");

    private static final List<String> REFERENCES = List.of("SE", "TA", "TE");

    @Test
    void datasetsRunAndReportInInsertionOrder()
    {
        ValidationReport report = validator().validate();
        List<String> members = new ArrayList<>();
        for (ValidationReportMember m : report.getMembers())
        {
            members.add(m.getDomain());
        }
        assertEquals(TARGETS, members);
    }


    @Test
    void theInventoryKeepsInsertionOrderTargetsThenReferences()
    {
        List<String> expected = new ArrayList<>(TARGETS);
        expected.addAll(REFERENCES);
        DatasetResolver resolver = validator().build().buildResolver();
        assertEquals(expected,
                List.copyOf(((DatasetResolver.WithInventory) resolver).availableDatasets()));
    }


    private static LibraryValidator.Builder validator()
    {
        LibraryValidator.Builder b = LibraryValidator.builder().provider(provider())
                .rules(firingRule()).sequential(true);
        for (String domain : TARGETS)
        {
            b.targetDataset(domain, domain.toLowerCase(java.util.Locale.ROOT) + ".xpt",
                    table(domain));
        }
        for (String domain : REFERENCES)
        {
            b.referenceDataset(domain, table(domain));
        }
        return b;
    }


    private static IDataTable table(String domain)
    {
        return MockTable.of().name(domain).col("STUDYID", "S1").col("DOMAIN", domain)
                .col("USUBJID", "S1-001").build();
    }


    private static MetadataProvider provider()
    {
        return new MetadataLibraryProvider(TestMetadataFixtures.lib("study")
                .meta(net.cumba.corej.core.metadata.MetadataKeys.STANDARD_NAME, "sdtmig")
                .meta(net.cumba.corej.core.metadata.MetadataKeys.STANDARD_VERSION, "3-4").build());
    }


    /** One rule that fires on every row of every dataset, so every dataset is a report member. */
    private static RulePackage firingRule()
    {
        try
        {
            return net.cumba.corej.core.RulePackageLoader.loadFromString("{\"rules\":{\"X-1\":{"
                    + "\"Core\":{\"Id\":\"X-1\"},"
                    + "\"Check\":{\"expression\":\"STUDYID == \\\"S1\\\"\"},"
                    + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"USUBJID\"]}}}}");
        }
        catch (Exception e)
        {
            throw new IllegalArgumentException("bad test fixture", e);
        }
    }

}
