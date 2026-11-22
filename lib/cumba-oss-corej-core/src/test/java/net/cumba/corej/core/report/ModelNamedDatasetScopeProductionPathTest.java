package net.cumba.corej.core.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.RealTables;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.DomainScope;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.corej.core.model.Scope;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.corej.core.run.DatasetExecutionSummary;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-engine-gap-model-column-order-supp-relrec} MCO-T4b through the production scope path
 * ({@link LibraryValidator} → {@code DatasetRuleResolver} → {@code ScopeMatcher}, the sibling of
 * {@link SplitScopeProductionPathTest}): a RELREC carrying a stray {@code DOMAIN=AE} column is no
 * split of AE — the SDTM Model names RELREC and gives it no {@code DOMAIN} variable — so an AE-only
 * rule no longer reaches it (RV-P50 HIGH-2: {@code COREJ-SDTM-0033} judged its columns against AE),
 * while a rule scoped to RELREC still does.
 */
class ModelNamedDatasetScopeProductionPathTest
{

    private static final String AE_ONLY = "TEST-MCO-AE-ONLY";

    private static final String RELREC_ONLY = "TEST-MCO-RELREC-ONLY";

    private static final String AE_SPLITS_ONLY = "TEST-MCO-AE-SPLITS-ONLY";

    private static IDataTable relrec(String aDomainCell)
    {
        return RealTables.of("RELREC").str("STUDYID", "S1", "S1")
                .str("DOMAIN", aDomainCell, aDomainCell).str("RDOMAIN", "AE", "AE")
                .str("USUBJID", "S1-001", "S1-002").str("IDVAR", "AESEQ", "AESEQ")
                .str("IDVARVAL", "1", "2").str("RELTYPE", "", "").str("RELID", "R1", "R1").build();
    }


    private static MetadataProvider provider()
    {
        IMetadataLibrary lib = TestMetadataFixtures.lib("study")
                .meta(MetadataKeys.STANDARD_NAME, "sdtmig")
                .meta(MetadataKeys.STANDARD_VERSION, "3-4")
                .table(TestMetadataFixtures.table("RELREC").label("Related Records")
                        .className("Relationship").structure("One record per related record")
                        .column(TestMetadataFixtures.column("STUDYID", 0, DataValueType.STRING)
                                .label("Study Identifier").core("Req").role("Identifier").build())
                        .build())
                .build();
        return new MetadataLibraryProvider(lib);
    }


    private static Rule scopedRule(String aCoreId, List<String> aInclude,
            @org.jspecify.annotations.Nullable Boolean aSplitsOnly)
    {
        Rule rule = new Rule();
        rule.setId("uuid-" + aCoreId);
        RuleCore core = new RuleCore();
        core.setId(aCoreId);
        rule.setCore(core);
        rule.setDescription(aCoreId);
        rule.setSensitivity(Sensitivity.RECORD);
        rule.setCheck(new CheckConditionExpression(
                CheckExpressionParser.parse("not empty(STUDYID)"), "not empty(STUDYID)"));
        Outcome outcome = new Outcome();
        outcome.setMessage("MCO scope probe");
        rule.setOutcome(outcome);
        Scope scope = new Scope();
        DomainScope domains = new DomainScope();
        domains.setInclude(aInclude);
        if (aSplitsOnly != null)
        {
            domains.setIncludeSplitDatasets(aSplitsOnly);
        }
        scope.setDomains(domains);
        rule.setScope(scope);
        return rule;
    }


    private static Map<String, String> validate(IDataTable aTable)
    {
        LibraryValidator validator = LibraryValidator.builder().provider(provider())
                .rules(List.of(scopedRule(AE_ONLY, List.of("AE"), null),
                        scopedRule(AE_SPLITS_ONLY, List.of("AE"), Boolean.TRUE),
                        scopedRule(RELREC_ONLY, List.of("RELREC"), null)))
                .targetDataset("RELREC", "relrec.xpt", aTable).build();
        validator.validate();
        List<DatasetExecutionSummary> summaries = validator.getExecutionSummaries();
        assertEquals(1, summaries.size(), "one target dataset was validated");
        Map<String, String> byCoreId = new LinkedHashMap<>();
        for (DatasetExecutionSummary.RuleExecution rx : summaries.get(0).ruleExecutions())
        {
            byCoreId.put(rx.coreId(), rx.status());
        }
        return byCoreId;
    }


    @Test
    void aRelrecWithADomainCellIsNoSplitOfThatDomain()
    {
        Map<String, String> outcomes = validate(relrec("AE"));
        assertEquals("EXECUTED", outcomes.get(RELREC_ONLY), "RELREC-scoped: " + outcomes);
        String aeOnly = outcomes.get(AE_ONLY);
        assertNotNull(aeOnly, "every selected rule is accounted for: " + outcomes);
        assertEquals("SKIPPED", aeOnly, "AE-only: " + outcomes);
        assertEquals("SKIPPED", outcomes.get(AE_SPLITS_ONLY), "AE splits-only: " + outcomes);
    }
}
