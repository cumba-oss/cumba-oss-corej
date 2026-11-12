package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import net.cumba.cdisc.metadata.store.MetadataStoreWriter;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredDataStructure;
import net.cumba.cdisc.metadata.store.StoredDataset;
import net.cumba.cdisc.metadata.store.StoredDomain;
import net.cumba.cdisc.metadata.store.StoredField;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredVariable;
import net.cumba.cdisc.metadata.store.StoredVariableSet;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.ruletest.cdt.ruletest.RunEnvironment.StoreAvailability;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.Outcome;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.ScenarioRunResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-engine-tig-standard-runs} P4 (TX-D9; rows X-23 … X-25, X-41 … X-43) — the
 * {@code .cdt} harness tests a TIG rule against its leg's metadata, as a validation run of that
 * leg's package reads it: {@code #library-ref standard=tig version=1-0 substandard=<leg>} binds the
 * leg's own product {@code standards/tig/1-0/<leg>} through the leg family's binding (the SDTM and
 * SEND legs as SDTM, the CDASH leg as CDASH, the ADaM leg as ADaM with the companion its
 * {@code TIG-ADAM} package declares), and {@code #use-case <CODE>} gives the scenario a run use
 * case judged first, as production judges it.
 *
 * <p>
 * Before P4 {@code standard=tig} fell into the SDTM arm with the bare version {@code 1-0} (product
 * {@code standards/tig/1-0}, which cannot exist: every TIG scenario aborted PRODUCT_NOT_SERVED),
 * {@code substandard=} was parsed and ignored, and {@code #use-case} was an unknown directive.
 * Driven through {@link RuleTestCdt#parse} and {@link ScenarioRunner#run} only, over a ZIP store
 * built here, each leg holding a dataset no other product holds.
 * </p>
 */
class TigLibraryRefTest
{

    @TempDir
    Path tempDir;

    // ------------------------------------------------------------------
    // Fixture: the store
    // ------------------------------------------------------------------

    private static StoredVariable req(String aName, String aOrdinal)
    {
        return StoredVariable.builder().name(aName).label(aName).ordinal(aOrdinal).core("Req")
                .simpleDatatype("Char").build();
    }


    private static StoredProduct sdtmShaped(String aLeg, String aOwn, String aOwnVariable)
    {
        StoredDataset own = new StoredDataset(aOwn, aOwn, "1", null,
                List.of(req("STUDYID", "1"), req("USUBJID", "2"), req(aOwnVariable, "3")), null,
                null);
        return StoredProduct.builder().key("standards/tig/1-0/" + aLeg).name(aLeg + " for TIG")
                .version("1-0").classes(List.of(new StoredClass("Findings", "Findings", "1",
                        List.of(), List.of(own), null, List.of(), List.of(), List.of())))
                .build();
    }


    private static StoredProduct cdashLeg()
    {
        StoredDomain em = new StoredDomain("EM", "EM", "1", null,
                List.of(StoredField.builder().name("STUDYID").label("STUDYID").ordinal("1")
                        .core("HR").simpleDatatype("Char").build(),
                        StoredField.builder().name("EMTERM").label("EMTERM").ordinal("2").core("HR")
                                .simpleDatatype("Char").build()));
        return StoredProduct.builder().key("standards/tig/1-0/cdash").name("CDASH for TIG v1.0")
                .version("1-0").classes(List.of(new StoredClass("Interventions", "Interventions",
                        "1", List.of(), List.of(), null, List.of(em), List.of(), List.of())))
                .build();
    }


    private static StoredProduct adamLeg()
    {
        return StoredProduct
                .builder().key("standards/tig/1-0/adam").name("ADaM for TIG v1.0").version(
                        "1-0")
                .dataStructures(List.of(new StoredDataStructure("ADSL",
                        "Subject-Level Analysis Dataset", "1", "SUBJECT LEVEL ANALYSIS DATASET",
                        null, List.of(new StoredVariableSet("Identifier", "Identifier", "1",
                                List.of(req("USUBJID", "1")), null)),
                        null)))
                .build();
    }


    private StoreMetadataProviderFactory store() throws IOException
    {
        Path file = tempDir.resolve("store-" + System.nanoTime() + ".zip");
        List<String> keys = List.of("standards/tig/1-0/sdtm", "standards/tig/1-0/send",
                "standards/tig/1-0/cdash", "standards/tig/1-0/adam");
        new MetadataStoreWriter().addProduct(sdtmShaped("sdtm", "IN", "INTESTCD"))
                .addProduct(sdtmShaped("send", "GT", "GTTESTCD")).addProduct(cdashLeg())
                .addProduct(adamLeg()).publishedCtPackages(List.of()).productCatalogue(keys)
                .write(file);
        return StoreMetadataProviderFactory.open(file);
    }

    // ------------------------------------------------------------------
    // Running
    // ------------------------------------------------------------------


    private static Rule rule(String aDomain, String aBinding, String aCheck, String aUseCase)
        throws IOException
    {
        String json = """
                {"rules":{"TIG-REF-1":{"Core":{"Id":"TIG-REF-1","Status":"Published",
                "Version":"1"},"Executability":"Fully Executable",
                "Scope":{"Domains":{"Include":["%s"]}%s},
                %s
                "Check":{"expression":"%s"},
                "Outcome":{"Message":"m"}}}}
                """.formatted(aDomain,
                aUseCase.isEmpty() ? "" : ",\"Use_Case\":\"" + aUseCase + "\"",
                aBinding.isEmpty() ? ""
                        : "\"Bindings\":[{\"name\":\"$list\",\"expression\":\""
                                + aBinding.replace("\"", "\\\"") + "\"}],",
                aCheck.replace("\"", "\\\""));
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("TIG-REF-1");
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private static String dataset(String aName, String... aColumns)
    {
        StringBuilder sb = new StringBuilder("dataset ").append(aName).append('\n');
        for (String c : aColumns)
        {
            sb.append("col ").append(c).append(" type=Char\n");
        }
        sb.append("---\n")
                .append(String.join(" | ", List.of(aColumns).stream().map(c -> "X").toList()))
                .append("\n---\n");
        return sb.toString();
    }


    private ScenarioRunResult run(Rule aRule, String aDirectives, String aData,
            CompanionProducts aCompanions)
        throws IOException
    {
        RuleTestScenario scenario = RuleTestCdt.parse("#!RuleTest\n" + aDirectives + aData, "s.cdt",
                null);
        return ScenarioRunner.run(aRule, scenario, null, new RunEnvironment(
                StoreAvailability.of(store(), "the test store"), null, null, aCompanions), null);
    }


    private static void assertPass(ScenarioRunResult aResult)
    {
        assertEquals(Outcome.PASS, aResult.outcome(), aResult.code() + " " + aResult.detail());
    }

    /** The host's packaging: the TIG-ADAM package declares the SDTM leg as its companion. */
    private static final CompanionProducts TIG_PACKAGING = (standard,
            version) -> "tig-adam".equals(standard.toLowerCase(Locale.ROOT))
                    ? List.of("standards/tig/1-0/sdtm")
                    : List.of();

    // ------------------------------------------------------------------
    // Each leg binds its own product
    // ------------------------------------------------------------------

    @Test
    void theSdtmLegBindsItsOwnProduct() throws IOException
    {
        Rule r = rule("IN", "required_variables()",
                "contains_all($list, [\"STUDYID\", \"USUBJID\", \"INTESTCD\"]) and"
                        + " not empty(INTESTCD)",
                "");
        assertPass(run(r,
                "#test TIG-REF-1 expect=violation domain=IN\n"
                        + "#library-ref standard=tig version=1-0 substandard=sdtm\n",
                dataset("IN", "STUDYID", "USUBJID", "INTESTCD"), TIG_PACKAGING));
    }


    @Test
    void theSendLegBindsItsOwnProduct() throws IOException
    {
        Rule r = rule("GT", "required_variables()",
                "contains_all($list, [\"GTTESTCD\"]) and not empty(GTTESTCD)", "");
        assertPass(run(r,
                "#test TIG-REF-1 expect=violation domain=GT\n"
                        + "#library-ref standard=tig version=1-0 substandard=send\n",
                dataset("GT", "STUDYID", "USUBJID", "GTTESTCD"), TIG_PACKAGING));
    }


    @Test
    void theCdashLegBindsItsOwnProduct_inTheCdashSlot() throws IOException
    {
        Rule order = rule("EM", "get_column_order_from_library()",
                "contains_all($list, [\"STUDYID\", \"EMTERM\"]) and not empty(EMTERM)", "");
        assertPass(run(order,
                "#test TIG-REF-1 expect=violation domain=EM\n"
                        + "#library-ref standard=tig version=1-0 substandard=CDASH\n",
                dataset("EM", "STUDYID", "EMTERM"), TIG_PACKAGING));
        // the CDASH slot refuses the core obligations, naming the leg's product
        Rule required = rule("EM", "required_variables()", "count($list) > 0", "");
        assertPass(run(required,
                "#test TIG-REF-1 expect=skipped domain=EM\n"
                        + "#library-ref standard=tig version=1-0 substandard=cdash\n"
                        + "#expect-skip-reason \"CDASH for TIG v1.0 states no Req / Exp core\"\n",
                dataset("EM", "STUDYID", "EMTERM"), TIG_PACKAGING));
    }


    @Test
    void theAdamLegBindsItsOwnProduct_withTheCompanionItsPackageDeclares() throws IOException
    {
        Rule r = rule("ADSL", "standard_domains()", "\"IN\" in $list and not empty(USUBJID)", "");
        assertPass(run(r,
                "#test TIG-REF-1 expect=violation domain=ADSL\n"
                        + "#library-ref standard=tig version=1-0 substandard=adam\n",
                dataset("ADSL", "STUDYID", "USUBJID"), TIG_PACKAGING));
        // companion=none keeps the bare leg: standard_domains SKIPs (R10)
        assertPass(run(r,
                "#test TIG-REF-1 expect=skipped domain=ADSL\n"
                        + "#library-ref standard=tig version=1-0 substandard=adam companion=none\n",
                dataset("ADSL", "STUDYID", "USUBJID"), TIG_PACKAGING));
    }

    // ------------------------------------------------------------------
    // #use-case
    // ------------------------------------------------------------------


    @Test
    void aUseCaseOutsideTheRulesScope_isTheSkipReason_judgedFirst() throws IOException
    {
        Rule nonclin = rule("IN", "", "not empty(INTESTCD)", "NONCLIN");
        String data = dataset("IN", "STUDYID", "USUBJID", "INTESTCD");
        String ref = "#library-ref standard=tig version=1-0 substandard=sdtm\n";
        assertPass(run(nonclin,
                "#test TIG-REF-1 expect=skipped domain=IN\n" + ref + "#use-case INDH\n"
                        + "#expect-skip-reason \"use case INDH not in Scope.Use_Case [NONCLIN]\"\n",
                data, TIG_PACKAGING));
        // the rule's own use case, or none named, runs it
        assertPass(run(nonclin,
                "#test TIG-REF-1 expect=violation domain=IN\n" + ref + "#use-case NONCLIN\n", data,
                TIG_PACKAGING));
        assertPass(run(nonclin, "#test TIG-REF-1 expect=violation domain=IN\n" + ref, data,
                TIG_PACKAGING));
    }

    // ------------------------------------------------------------------
    // Parse rules and the round trip
    // ------------------------------------------------------------------


    private static RuleTestScenario parse(String aDirectives)
    {
        return RuleTestCdt.parse("#!RuleTest\n#test TIG-REF-1 expect=violation domain=IN\n"
                + aDirectives + dataset("IN", "STUDYID"), "p.cdt", null);
    }


    private static void assertParseError(String aDirectives, String aMessage)
    {
        RuleTestCdtException e = assertThrows(RuleTestCdtException.class, () -> parse(aDirectives));
        assertTrue(e.getMessage().contains(aMessage), e.getMessage());
    }


    @Test
    void substandardIsRequiredOnTigAndRefusedElsewhere()
    {
        assertParseError("#library-ref standard=tig version=1-0\n",
                "standard=tig needs substandard=<leg>");
        assertParseError("#library-ref standard=tig version=1-0 substandard=pk\n",
                "standard=tig needs substandard=<leg>");
        assertParseError("#library-ref standard=sdtmig version=3-4 substandard=sdtm\n",
                "substandard=sdtm is only meaningful on a standard=tig ref");
    }


    @Test
    void anExtraProductNeedsTheAdamLeg()
    {
        assertEquals(List.of("adam/adamig-1-3"),
                parse("#library-ref standard=tig version=1-0 substandard=adam"
                        + " product=adam/adamig-1-3\n").getLibraryRef().getProducts());
        assertParseError("#library-ref standard=tig version=1-0 substandard=sdtm"
                + " product=adam/adamig-1-3\n", "needs an ADaM ref");
        assertParseError("#library-ref standard=tig version=1-0 substandard=adam"
                + " product=tig/1-0/adam\n", "is the primary product");
    }


    @Test
    void runProductAndLibraryRefMustNameTheSameLeg()
    {
        assertParseError("#library-ref standard=tig version=1-0 substandard=sdtm\n"
                + "#run-product tig/1-0/send\n", "name different TIG legs");
        assertEquals("tig/1-0/sdtm",
                parse("#library-ref standard=tig version=1-0 substandard=sdtm\n"
                        + "#run-product tig/1-0/sdtm\n").getRunProduct());
    }


    @Test
    void aRunProductOnTigWithoutALegSaysSoAndNeverCallsTheVersionALeg()
    {
        // R-TX TX-R2: a two-part tig key passed the run-product parser and its version was read
        // as the leg ("... tig/1-0 name different TIG legs")
        assertParseError("#library-ref standard=tig version=1-0 substandard=sdtm\n"
                + "#run-product tig/1-0\n", "#run-product on tig must name a leg");
        assertParseError(
                "#library-ref standard=tig version=1-0 substandard=sdtm\n"
                        + "#run-product standards/tig/1-0\n",
                "#run-product on tig must name a leg");
    }


    @Test
    void useCaseTakesOneWellFormedCode()
    {
        assertParseError("#use-case\n", "#use-case expects exactly one use case code");
        assertParseError("#use-case INDH,PROD\n", "#use-case expects exactly one use case code");
        assertParseError("#use-case INDH\n#use-case PROD\n", "duplicate #use-case directive");
    }


    @Test
    void theTigLibraryRefAndTheUseCaseRoundTripThroughTheWriter()
    {
        RuleTestScenario s = parse(
                "#library-ref standard=tig version=1-0 substandard=send\n#use-case INDH\n");
        String written = RuleTestCdt.toString(s);
        assertTrue(written.contains("#library-ref standard=tig version=1-0 substandard=send"),
                written);
        assertTrue(written.contains("#use-case INDH"), written);
        RuleTestScenario back = RuleTestCdt.parse(written, "roundtrip", null);
        assertEquals(s.getLibraryRef(), back.getLibraryRef());
        assertEquals(written, RuleTestCdt.toString(back), "the round trip is stable");
    }
}
