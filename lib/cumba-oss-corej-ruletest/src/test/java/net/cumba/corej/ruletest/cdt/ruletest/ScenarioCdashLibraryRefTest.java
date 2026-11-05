package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import net.cumba.cdisc.metadata.store.MetadataStoreWriter;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredDomain;
import net.cumba.cdisc.metadata.store.StoredField;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.ruletest.cdt.ruletest.RunEnvironment.StoreAvailability;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.Outcome;
import net.cumba.corej.ruletest.cdt.ruletest.ScenarioRunner.ScenarioRunResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code PLAN-corej-engine-cdash-metadata} C-12 (CE-D7) — a {@code #library-ref standard=cdashig}
 * scenario is served from the store's CDASH view, as a validation run serves it. Before P2 the
 * harness routed every non-ADaM ref to {@code forSdtm}, whose binding served the CDASH product as
 * if it were an SDTMIG: {@code get_column_order_from_library()} walked it as an SDTM IG and probe
 * 9907-ref ({@code expected_variables()}) answered — and FIRED — instead of being refused. Over a
 * ZIP store whose CDASHIG 2.3 is built here from the store's records (the start HEAD's API).
 */
class ScenarioCdashLibraryRefTest
{

    private static final String REF = "#library-ref standard=cdashig version=2-3\n";

    /** AE without SITEID, an HR field of the IG. */
    private static final String AE = """
            dataset AE
            col STUDYID type=Char
            col SUBJID type=Char
            col AEYN type=Char
            col AETERM type=Char
            ---
            S1 | 001 | Y | HEADACHE
            S1 | 002 | N | ""
            ---
            """;

    @TempDir
    Path tempDir;

    private static StoredField field(String aName, String aOrdinal, String aCore)
    {
        return StoredField.builder().name(aName).label(aName).ordinal(aOrdinal).core(aCore)
                .simpleDatatype("Char").build();
    }


    private StoreMetadataProviderFactory store() throws IOException
    {
        StoredField aeyn = StoredField.builder().name("AEYN").label("Any Adverse Event")
                .ordinal("3").core("O").simpleDatatype("Char")
                .codelistSubmissionValues(List.of("NY")).codelistIds(List.of("C66742")).build();
        StoredDomain ae = new StoredDomain("AE", "Adverse Events", "1", null,
                List.of(field("AETERM", "4", "HR"), aeyn, field("SITEID", "2", "HR"),
                        field("STUDYID", "1", "HR")));
        StoredProduct cdashig = StoredProduct
                .builder().key("standards/cdashig/2-3").name("CDASHIG v2.3").version("2-3")
                .modelHref("/mdr/cdash/1-3").classes(List.of(new StoredClass("Events", "Events",
                        "2", List.of(), List.of(), null, List.of(ae), List.of(), List.of())))
                .build();
        Path file = tempDir.resolve("store.zip");
        new MetadataStoreWriter().addProduct(cdashig).publishedCtPackages(List.of())
                .productCatalogue(List.of("standards/cdashig/2-3")).write(file);
        return StoreMetadataProviderFactory.open(file);
    }


    private static Rule rule(String aBinding, String aCheck) throws IOException
    {
        String json = """
                {"rules":{"CDASH-REF-1":{"Core":{"Id":"CDASH-REF-1","Status":"Published",
                "Version":"1"},"Executability":"Fully Executable",
                "Scope":{"Domains":{"Include":["AE"]}},
                %s
                "Check":{"expression":"%s"},
                "Outcome":{"Message":"m"}}}}
                """.formatted(
                aBinding.isEmpty() ? ""
                        : "\"Bindings\":[{\"name\":\"$list\",\"expression\":\""
                                + aBinding.replace("\"", "\\\"") + "\"}],",
                aCheck.replace("\"", "\\\""));
        Rule rule = RulePackageLoader.loadFromString(json).getRules().get("CDASH-REF-1");
        assertNotNull(rule);
        assertNull(rule.getLoadError(), rule.getLoadError());
        return rule;
    }


    private ScenarioRunResult run(Rule aRule, String aDirectives) throws IOException
    {
        RuleTestScenario scenario = RuleTestCdt.parse("#!RuleTest\n" + aDirectives + AE, "s.cdt",
                null);
        return ScenarioRunner.run(aRule, scenario, null,
                new RunEnvironment(StoreAvailability.of(store(), "the test store"), null, null),
                null);
    }


    @Test
    void theFieldOrderIsTheCdashIgs_anAbsentHrFieldListed() throws IOException
    {
        // SITEID is an HR field of the IG the dataset lacks: listed, in ordinal order
        Rule order = rule("get_column_order_from_library()",
                "contains_all($list, [\"STUDYID\", \"SITEID\", \"AEYN\", \"AETERM\"])"
                        + " and not empty(AETERM)");
        ScenarioRunResult r = run(order, "#test CDASH-REF-1 expect=violation domain=AE\n" + REF);
        assertEquals(Outcome.PASS, r.outcome(), r.code() + " " + r.detail());
        Rule hr = rule("get_column_order_from_library(core=[\"HR\"])",
                "contains_all($list, [\"STUDYID\", \"SITEID\", \"AETERM\"]) and \"AEYN\" not in"
                        + " $list and not empty(AETERM)");
        ScenarioRunResult h = run(hr, "#test CDASH-REF-1 expect=violation domain=AE\n" + REF);
        assertEquals(Outcome.PASS, h.outcome(), h.code() + " " + h.detail());
    }


    @Test
    void theLibraryCodelistIsTheCdashIgsShortName() throws IOException
    {
        Rule codelist = rule("", "var_name() == \"AEYN\" and var_codelist(\"LIBRARY\") == \"NY\"");
        ScenarioRunResult r = run(codelist, "#test CDASH-REF-1 expect=violation domain=AE\n" + REF);
        assertEquals(Outcome.PASS, r.outcome(), r.code() + " " + r.detail());
    }


    @Test
    void probe9907Ref_theExpectedVariablesAreRefusedOnCdash() throws IOException
    {
        // FIRED before P2: the SDTM-bound route answered expected_variables() from the CDASH
        // product read as an SDTM IG (no Exp core there, so STUDYID was missing from the list)
        Rule probe = rule("expected_variables()", "not contains_all(upper($list), [\"STUDYID\"])");
        ScenarioRunResult r = run(probe, "#test CDASH-REF-1 expect=skipped domain=AE\n" + REF
                + "#expect-skip-reason \"states no Req / Exp core\"\n");
        assertEquals(Outcome.PASS, r.outcome(), r.code() + " " + r.detail());
    }
}
