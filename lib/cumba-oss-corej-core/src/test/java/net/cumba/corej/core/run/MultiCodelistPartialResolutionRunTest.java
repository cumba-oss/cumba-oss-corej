package net.cumba.corej.core.run;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.cumba.cdisc.metadata.store.MetadataStore;
import net.cumba.cdisc.metadata.store.RealCorpusLocator;
import net.cumba.cdisc.metadata.store.pickle.LocalPickleSource;
import net.cumba.cdisc.metadata.store.seed.PickleStoreSeeder;
import net.cumba.cdisc.metadata.store.seed.StoreSeedOptions;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleExecutionStatus;
import net.cumba.corej.core.exec.RuleRunnerCalls;
import net.cumba.corej.core.exec.Violation;
import net.cumba.corej.core.expr.eval.CdashCtRuleTexts;
import net.cumba.corej.core.metadata.DefineMetadataListCodec;
import net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * G-515 ({@code PLAN-corej-engine-cdash-multi-codelist-fields} section 4 rows 23-24, T5; review
 * H1): a field whose later codelist the bound CT does not carry is judged against the members the
 * CT carries, as today (MC-D4, <i>never worse than today</i>), so the published rules keep
 * <b>EXECUTING</b> on the whole dataset. Under an all-or-nothing reading the one partial field
 * would raise the unresolved-codelist signature, and {@code RuleRunner} turns that into a
 * rule-level SKIP that silences every variable of the dataset.
 *
 * <p>
 * Each row is green at the start HEAD on its verdict (today's first-only answer equals the
 * first-member answer); its sensitivity is planted control PC4 (all-or-nothing), recorded by the
 * lane. Skipped, with the named reason, only where the corpus is absent everywhere.
 * </p>
 */
class MultiCodelistPartialResolutionRunTest
{

    private static final String SDTMCT_2025 = "sdtmct-2025-03-28";

    /** No ISBDAGT yet (first published in {@code sdtmct-2021-09-24}). */
    private static final String SDTMCT_2021_06 = "sdtmct-2021-06-25";

    @TempDir
    private static Path sharedTemp;

    private static @Nullable MetadataStore store;

    private static @Nullable StoreMetadataProviderFactory factory;

    @BeforeAll
    static void seedTheProductsAndTwoSdtmCtPackages() throws IOException
    {
        assumeTrue(RealCorpusLocator.locate().isPresent(), RealCorpusLocator.ABSENT_MESSAGE);
        Path corpus = RealCorpusLocator.locate().orElseThrow();
        Path source = Files.createDirectories(sharedTemp.resolve("products-and-ct"));
        for (String file : List.of("standards_details.pkl", "standards_models.pkl",
                SDTMCT_2025 + ".pkl", SDTMCT_2021_06 + ".pkl"))
        {
            Files.copy(corpus.resolve(file), source.resolve(file));
        }
        Path target = sharedTemp.resolve("store.zip");
        new PickleStoreSeeder(new LocalPickleSource(source)).seed(StoreSeedOptions.of(target));
        store = MetadataStore.open(target);
        factory = new StoreMetadataProviderFactory(store);
    }


    @AfterAll
    static void closeStore()
    {
        if (store != null)
        {
            store.close();
        }
    }


    private static StoreMetadataProviderFactory factory()
    {
        return Objects.requireNonNull(factory);
    }


    private static Rule rule(String aCheck)
    {
        String json = "{\"rules\":{\"R1\":{\"Core\":{\"Id\":\"R1\"},\"Sensitivity\":\"Record\","
                + "\"Check\":{\"expression\":\"" + aCheck.replace("\"", "\\\"") + "\"},"
                + "\"Outcome\":{\"Message\":\"m\","
                + "\"Output_Variables\":[\"variable_name\",\"variable_value\"]}}}}";
        try
        {
            Rule r = RulePackageLoader.loadFromString(json).getRules().get("R1");
            assertNull(r.getLoadError(), r.getLoadError());
            assertNotNull(r.getCheckExpr(), "must compile to a native checkExpr");
            return r;
        }
        catch (Exception e)
        {
            throw new AssertionError(e);
        }
    }


    /** The run's findings as {@code VARIABLE=value}, sorted; it must have EXECUTED, not SKIPPED. */
    private static List<String> executedFindings(String aCheck, IDataTable aData, String aDomain,
            MetadataProvider aProvider)
    {
        RuleExecutionResult r = RuleRunnerCalls.execute(rule(aCheck), aData, _ -> null, aDomain,
                aProvider, null, null);
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
        List<String> out = new ArrayList<>();
        for (Violation v : r.getViolations())
        {
            out.add(v.getValues().get("variable_name") + "=" + v.getValues().get("variable_value"));
        }
        return out.stream().sorted().toList();
    }


    /**
     * Row 23: SDTMIG 3.4 under {@code sdtmct-2021-06-25}. IS.ISBDAGNT binds [MICROORG, ISBDAGT],
     * and this CT has no ISBDAGT. The published {@code COREJ-SDTM-0125} still EXECUTES on IS and
     * reports the non-term of ISSTAT (ND, non-extensible).
     */
    @Test
    void row23_sdtmig34_anOldCtWithoutIsbdagt_rule0125ExecutesOnIs()
    {
        MetadataProvider p = factory().forSdtm("sdtmig", "3-4", List.of(SDTMCT_2021_06))
                .orElseThrow();
        assertEquals("false", p.getVariableMetadata("IS", "ISSTAT").get("codelist_extensible"),
                "precondition: ISSTAT binds a non-extensible codelist");
        List<String> microorg = DefineMetadataListCodec
                .decode(p.getVariableMetadata("IS", "ISBDAGNT").get("codelist_coded_values"));
        assertTrue(!microorg.isEmpty(), "precondition: ISBDAGNT is resolved (over MICROORG)");
        IDataTable is = MockTable.of().name("IS").col("ISBDAGNT", microorg.get(0))
                .col("ISSTAT", "MISSED").build();
        assertEquals(List.of("ISSTAT=MISSED"),
                executedFindings(CdashCtRuleTexts.RULE_SDTM_0125, is, "IS", p));
    }


    /**
     * Row 24: CDASHIG 2.3 with {@code sdtmct-2025-03-28} only (no {@code cdashct}): CM.CMDOSU binds
     * [UNIT, CMDOSU] and SU.SUNCF [NCF, SUNCF], and no CDASH subset resolves. 4254 EXECUTES on CM
     * (a UNIT term is a term), and the published 1050 EXECUTES on SU and reports a sponsor SUNCF
     * value (NCF alone, non-extensible).
     */
    @Test
    void row24_cdashig23_noCdashct_rules4254And1050Execute()
    {
        MetadataProvider p = factory().forCdash("cdashig", "2-3", List.of(), List.of(SDTMCT_2025))
                .orElseThrow();
        assertTrue(DefineMetadataListCodec
                .decode(p.getVariableMetadata("CM", "CMDOSU").get("codelist_coded_values"))
                .contains("mg"), "precondition: mg is a term of the field (UNIT)");
        IDataTable cm = MockTable.of().name("CM").col("CMDOSU", "mg").build();
        assertEquals(List.of(), executedFindings(CdashCtRuleTexts.RULE_4254, cm, "CM", p));
        IDataTable su = MockTable.of().name("SU").col("SUNCF", "SPONSOR VALUE").build();
        assertEquals(List.of("SUNCF=SPONSOR VALUE"),
                executedFindings(CdashCtRuleTexts.RULE_CDASH_1050, su, "SU", p));
    }
}
