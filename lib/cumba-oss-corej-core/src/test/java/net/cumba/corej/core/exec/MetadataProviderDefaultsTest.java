package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.gen.TokenExpander;
import net.cumba.corej.core.gen.WildcardExpander;
import net.cumba.corej.core.metadata.ScopeClassLadder;
import net.cumba.corej.core.model.CheckConditionExpression;
import net.cumba.corej.core.model.ExpansionDirective;
import net.cumba.corej.core.model.ExpansionSource;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * CJ-2 W5 (RETVAL): {@link MetadataProvider}'s structure-keyed variable read defaults to the
 * domain-keyed one — the whole answer of a domain-keyed (SDTM) provider.
 *
 * <p>
 * CJ-2 W6 (NC-SPI / NULLEMPTY): each default a provider inherits is read at the engine seam that
 * tells its {@code null} ("not available") apart from an empty answer, or follows its delegation —
 * a provider that overrides only the neighbouring accessor is the fixture, so the default is the
 * one answer in play.
 * </p>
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


    /**
     * A structure-keyed provider that publishes nothing per structure ({@code null}, the default)
     * makes {@code required_variables()} / {@code expected_variables()} SKIP — "no structure
     * resolves" is not an empty published list, which would be a green pass. The control: the same
     * provider answering the token is read.
     */
    @Test
    void theStructureKeyedRequiredAndExpectedDefaultsAreUnavailableNotEmpty()
    {
        IDataTable adsl = adsl();
        MetadataProvider defaults = new StructureKeyed();
        assertUnusable(LibraryLists.REQUIRED_VARIABLES,
                () -> LibraryLists.requiredVariables(run(adsl, defaults), List.of()));
        assertUnusable(LibraryLists.EXPECTED_VARIABLES,
                () -> LibraryLists.expectedVariables(run(adsl, defaults), List.of()));
        MetadataProvider answering = new StructureKeyed()
        {

            @Override
            public @Nullable List<String> getRequiredVariablesForStructure(String token,
                    List<String> subclasses)
            {
                return List.of("STUDYID");
            }


            @Override
            public @Nullable List<String> getExpectedVariablesForStructure(String token,
                    List<String> subclasses)
            {
                return List.of("USUBJID");
            }
        };
        assertEquals(List.of("STUDYID"),
                list(LibraryLists.requiredVariables(run(adsl, answering), List.of())));
        assertEquals(List.of("USUBJID"),
                list(LibraryLists.expectedVariables(run(adsl, answering), List.of())));
    }


    /**
     * The structure-keyed column order defaults to the domain-keyed one: a structure-keyed provider
     * that serves only {@code getColumnOrder(domain)} still answers
     * {@code get_column_order_from_library()}.
     */
    @Test
    void theStructureKeyedColumnOrderDefaultsToTheDomainKeyedOne()
    {
        MetadataProvider provider = new StructureKeyed()
        {

            @Override
            public List<String> getColumnOrder(String domain)
            {
                return "ADSL".equals(domain) ? List.of("STUDYID", "USUBJID") : List.of();
            }
        };
        assertEquals(List.of("STUDYID", "USUBJID"),
                list(LibraryLists.columnOrderFromLibrary(run(adsl(), provider), List.of())));
    }


    /**
     * {@code get_parent_model_column_order} tells "no product" ({@code null}, the default of
     * {@code getStandardModelVariables}) from an empty walk: the former SKIPs naming the parent
     * domain, the latter only once no parent domain resolved at all.
     */
    @Test
    void theModelOrderDefaultIsNoProductAndTheParentOrderSkipsNamingTheParent()
    {
        IDataTable supp = RealTables.of("SUPPAE").str("RDOMAIN", "AE").build();
        IDataTable ae = RealTables.of("AE").str("AESEQ", "1").build();
        DatasetResolver resolver = name -> "AE".equalsIgnoreCase(name) ? ae : null;
        EvalRun run = EvalRun.fullRange(
                EvaluationContext.builder().table(supp).ruleId("W6").libraryProvider(new Defaults()
                {
                }).datasetResolver(resolver).build());
        UnusableProviderAnswerException ex = assertThrows(UnusableProviderAnswerException.class,
                () -> ParentModelColumnOrder.evaluate(run, List.of(ConstVector.of("AE"))));
        assertEquals(ParentModelColumnOrder.NAME + ": no model column order for parent domain AE",
                ex.getMessage());
    }


    /**
     * {@code getStandardModelVariablesDetailed}'s default ({@code null}) sends
     * {@code get_model_filtered_variables()} to the domain-keyed model walk, its {@code --} names
     * substituted with the dataset's prefix — never an empty answer.
     */
    @Test
    void theDetailedModelWalkDefaultFallsBackToTheDomainKeyedWalk()
    {
        MetadataProvider provider = new Defaults()
        {

            @Override
            public List<Map<String, String>> getModelVariables(String domain)
            {
                return "AE".equals(domain) ? List.of(Map.of("name", "--SEQ", "role", "Identifier"),
                        Map.of("name", "--TERM", "role", "Topic")) : List.of();
            }
        };
        IDataTable ae = MockTable.of().col("STUDYID", "S").col("DOMAIN", "AE").col("AESEQ", "1")
                .name("AE").build();
        assertEquals(List.of("AESEQ", "AETERM"),
                list(LibraryLists.modelFilteredVariables(run(ae, provider),
                        Arrays.asList((Vector) null, null, null))));
    }


    /**
     * {@code getDatasetClass}'s default ({@code null}, "cannot resolve") lets the class ladder go
     * on to the Associated Persons inheritance: an {@code APLB} dataset takes its parent's class.
     */
    @Test
    void theDatasetClassDefaultLeavesTheApInheritanceOpen()
    {
        MetadataProvider provider = new Defaults()
        {

            @Override
            public @Nullable String getDatasetClass(@Nullable String member, String domain)
            {
                return "LB".equals(domain) ? "FINDINGS" : super.getDatasetClass(member, domain);
            }
        };
        IDataTable aplb = MockTable.of().col("STUDYID", "S").col("DOMAIN", "APLB").col("APID", "P1")
                .name("APLB").build();
        IDataTable lb = MockTable.of().col("STUDYID", "S").col("DOMAIN", "LB").name("LB").build();
        DatasetResolver resolver = name -> "LB".equalsIgnoreCase(name) ? lb : null;
        assertEquals("FINDINGS",
                ScopeClassLadder.classOf(provider, "APLB", "APLB", aplb, resolver));
        assertNull(
                ScopeClassLadder.classOf(provider, "XX", "XX",
                        MockTable.of().col("X", "1").name("XX").build(), resolver),
                "neither the provider nor an AP parent decides it");
    }


    /**
     * {@code getDeclaredDatasetClass}'s default ({@code null}, undeclared) lets a Define that
     * declares nothing fall back to the library's declaration.
     */
    @Test
    void anUndeclaringDefineFallsBackToTheLibrarysDeclaredClass()
    {
        MetadataProvider library = new Defaults()
        {

            @Override
            public @Nullable String getDeclaredDatasetClass(String datasetName)
            {
                return "ADX".equals(datasetName) ? "BASIC DATA STRUCTURE" : null;
            }
        };
        assertEquals("BASIC DATA STRUCTURE",
                AdamStructureContext.declaredClassOf("ADX", new Defaults()
                {
                }, library));
    }


    /**
     * {@code getStandardDatasetNames}'s default ({@code null}) is "the library serves no standard
     * dataset list": a {@code known_domain_only} expansion then skips with that reason, never as
     * though every captured prefix were unknown.
     */
    @Test
    void knownDomainOnlyOverAProviderWithoutADatasetListSkipsWithItsReason()
    {
        IDataTable adae = MockTable.of().name("ADAE").col("USUBJID", "U").col("AESEQ", "1").build();
        IDataTable ae = MockTable.of().name("AE").col("USUBJID", "U").col("AESEQ", "1").build();
        DatasetResolver.WithInventory inventory = new DatasetResolver.WithInventory()
        {

            @Override
            public @Nullable IDataTable resolve(String name)
            {
                return "AE".equals(name) ? ae : null;
            }


            @Override
            public Set<String> availableDatasets()
            {
                return Set.of("AE");
            }
        };
        WildcardExpander.ExpansionResult result = TokenExpander.tryExpand(seqTemplate(),
                adae.getMetaData(),
                new TokenExpander.Context(ScopeVariableSource.of(inventory, adae), new Defaults()
                {
                }, "ADAE"));
        String reason = assertInstanceOf(WildcardExpander.ExpansionResult.NoMatch.class, result)
                .reason();
        assertTrue(
                reason.contains(
                        "known_domain_only is set but the library serves no standard dataset list"),
                reason);
    }

    // ------------------------------------------------------------------ helpers

    /** A provider that inherits every default; its abstract reads answer nothing. */
    private static class Defaults implements MetadataProvider
    {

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
            return List.of();
        }


        @Override
        public boolean isDomainCustom(String domain)
        {
            return false;
        }


        @Override
        public List<String> getCodelistTerms(String codelist)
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
        public java.util.Optional<Boolean> isCodelistExtensible(String codelist)
        {
            return java.util.Optional.empty();
        }


        @Override
        public @Nullable String getStandard()
        {
            return null;
        }
    }


    /** A structure-keyed provider that inherits every structure-keyed read. */
    private static class StructureKeyed extends Defaults
    {

        @Override
        public boolean supportsStructureKeyedVariables()
        {
            return true;
        }
    }

    private static IDataTable adsl()
    {
        return MockTable.of().col("STUDYID", "S").col("USUBJID", "1").name("ADSL").build();
    }


    private static EvalRun run(IDataTable table, MetadataProvider library)
    {
        return EvalRun.fullRange(EvaluationContext.builder().table(table).ruleId("W6")
                .libraryProvider(library).build());
    }


    @SuppressWarnings("unchecked")
    private static List<Object> list(Vector v)
    {
        assertInstanceOf(ConstVector.class, v, "a dataset-level list is one broadcast constant");
        return (List<Object>) Objects.requireNonNull(v.value(0).resolved());
    }


    private static void assertUnusable(String function, Runnable body)
    {
        UnusableProviderAnswerException ex = assertThrows(UnusableProviderAnswerException.class,
                body::run, function);
        assertEquals(function, ex.function());
    }


    /** {@code var_exists(&DOM&.&DOM&SEQ)} over {@code domain_from_variable}, known domains only. */
    private static Rule seqTemplate()
    {
        Rule rule = new Rule();
        RuleCore core = new RuleCore();
        core.setId("W6-KD");
        rule.setCore(core);
        String source = "var_exists(&DOM&.&DOM&SEQ)";
        rule.setCheck(new CheckConditionExpression(CheckExpressionParser.parse(source), source));
        MatchDataset md = new MatchDataset();
        md.setName("&DOM&");
        md.setKeys(List.of("USUBJID", "&DOM&SEQ"));
        md.setJoinType("left");
        rule.setMatchDatasets(List.of(md));
        ExpansionDirective d = new ExpansionDirective();
        d.setToken("&DOM&");
        d.setOverJson(ExpansionSource.DOMAIN_FROM_VARIABLE.getJsonValue());
        d.setPattern("&DOM&SEQ");
        d.setKnownDomainOnly(true);
        rule.setExpansion(List.of(d));
        return rule;
    }
}
