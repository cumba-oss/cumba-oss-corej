package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.report.ValidationFinding;
import net.cumba.datatable.report.ValidationReport;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * The study-anchor pass's de-duplication ({@code pickRepresentatives}) with more identity-less
 * results than distinct identities: a duplicated id collapses to one representative and every
 * result that has no identity is kept.
 */
class LibraryValidatorReachTest
{

    private static final String STUDY_DM = """
            {"rules": {"STUDY-DM": {
              "Core": { "Id": "STUDY-DM" }, "Sensitivity": "Study",
              "Scope": { "Domains": { "Include": ["ALL"] } },
              "Check": { "expression": "not ds_exists(\\"DM\\")" },
              "Outcome": { "Message": "DM missing" }
            }}}
            """;

    private static MetadataProvider provider()
    {
        IMetadataLibrary lib = TestMetadataFixtures.lib("study")
                .meta(MetadataKeys.STANDARD_NAME, "sdtmig")
                .meta(MetadataKeys.STANDARD_VERSION, "3-4")
                .table(TestMetadataFixtures.table("AE").label("Adverse Events").className("Events")
                        .column(TestMetadataFixtures.column("STUDYID", 0, DataValueType.STRING)
                                .label("Study Identifier").core("Req").role("Identifier").build())
                        .build())
                .build();
        return new MetadataLibraryProvider(lib);
    }


    /**
     * A fresh copy of the anchor-eligible STUDY-DM rule, as a second rule package would hold it.
     */
    private static Rule studyDm() throws Exception
    {
        return RulePackageLoader.loadFromString(STUDY_DM).getRules().get("STUDY-DM");
    }


    /** The same rule with no identity at all: neither a Core.Id nor an id. */
    private static Rule identityLess() throws Exception
    {
        Rule rule = studyDm();
        rule.getCore().setId(null);
        rule.setId(null);
        assertEquals(null, rule.effectiveId(), "control: the copy carries no identity");
        return rule;
    }


    /**
     * {@code [A, A, ⌀, ⌀]}: the two copies of STUDY-DM report once, both identity-less copies
     * report — three study findings.
     */
    @Test
    void aDuplicatedIdCollapsesAndEveryIdentityLessResultIsKept() throws Exception
    {
        List<Rule> rules = new ArrayList<>(
                List.of(studyDm(), studyDm(), identityLess(), identityLess()));

        ValidationReport report = LibraryValidator.builder().provider(provider()).rules(rules)
                .targetDataset("AE", "ae.json",
                        MockTable.of().name("AE").col("STUDYID", "S1").build())
                .validate();

        List<ValidationFinding> study = report.getMembers().stream()
                .filter(m -> "STUDY".equals(m.getDomain())).flatMap(m -> m.getFindings().stream())
                .toList();
        assertEquals(List.of("DM missing", "DM missing", "DM missing"),
                study.stream().map(ValidationFinding::getMessage).toList());
        assertEquals(1, study.stream().filter(f -> "STUDY-DM".equals(f.getRuleId())).count(),
                "the duplicated id reports once");
    }


    /**
     * CJ-2 W7 (lane F): without a duplicated id the anchor pass keeps the caller's order exactly —
     * an identity-less result ahead of an identified one stays ahead.
     */
    @Test
    void withoutADuplicateTheResultsKeepTheirOrder() throws Exception
    {
        Rule anonymous = identityLess();
        anonymous.getOutcome().setMessage("no identity");
        List<Rule> rules = new ArrayList<>(List.of(anonymous, studyDm()));

        ValidationReport report = LibraryValidator.builder().provider(provider()).rules(rules)
                .targetDataset("AE", "ae.json",
                        MockTable.of().name("AE").col("STUDYID", "S1").build())
                .validate();

        assertEquals(List.of("no identity", "DM missing"),
                report.getMembers().stream().filter(m -> "STUDY".equals(m.getDomain()))
                        .flatMap(m -> m.getFindings().stream()).map(ValidationFinding::getMessage)
                        .toList());
    }
}
