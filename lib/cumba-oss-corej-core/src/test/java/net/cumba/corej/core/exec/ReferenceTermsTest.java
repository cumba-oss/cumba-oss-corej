package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.cumba.cdisc.metadata.store.ReferenceListFixtures;
import net.cumba.cdisc.metadata.store.StoredCtPackage;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredReferenceLists;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.study.CdiscLibraryMetadataLibrary;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code reference_terms(list=)} ({@code PLAN-feature-store-iso3166-countries} ISO-D7 / ISO-D8,
 * ISO-T8 / ISO-T9) end to end over the production provider bound to a store's reference lists: the
 * TS FCNTRY sibling's own Check flags a name and a lower-case code in TSVALCD and passes a code; an
 * unservable answer SKIPs the rule with the EXACT reason (never a pass, never a finding per row);
 * the {@code list=} vocabulary is closed and held to a literal.
 */
class ReferenceTermsTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String BINDING = "reference_terms(list=\"ISO3166-1-ALPHA3\")";

    /** The SDTMIG 3.3 TS FCNTRY sibling's Check (ISO-D11). */
    private static final String CHECK = "TSPARMCD == \"FCNTRY\" and not empty(TSVALCD)"
            + " and TSVALCD not in $iso_alpha3";

    private static final StoredCtPackage CT = new StoredCtPackage("sdtmct-2026-03-27", List.of());

    @Test
    void theTsSiblingFlagsANameAndALowerCaseCodeAndPassesACode() throws Exception
    {
        Rule rule = load(BINDING, CHECK);
        assertNull(rule.getLoadError());
        IDataTable ts = RealTables.of("TS")
                .str("TSPARMCD", "FCNTRY", "FCNTRY", "FCNTRY", "FCNTRY", "AGEMIN", "FCNTRY")
                .str("TSVALCD", "USA", "United States", "usa", "", "XYZ", "ANT").build();
        RuleExecutionResult r = RuleRunnerCalls.execute(rule, ts, _ -> null, "TS",
                provider(ReferenceListFixtures.iso("CAN", "MEX", "USA")));
        assertFalse(r.isSkipped(), r.getStatusMessage());
        assertEquals(List.of(2L, 3L, 6L), rows(r),
                "a name, a lower-case code and a withdrawn code; an empty TSVALCD and another"
                        + " parameter are not judged");
    }


    @Test
    void theInlineFormFiresTheSameRows() throws Exception
    {
        Rule rule = load(null, "not empty(COUNTRY) and COUNTRY not in " + BINDING, "COUNTRY");
        assertNull(rule.getLoadError());
        IDataTable dm = RealTables.of("DM").str("COUNTRY", "DEU", "Germany", "DE", "").build();
        RuleExecutionResult r = RuleRunnerCalls.execute(rule, dm, _ -> null, "DM",
                provider(ReferenceListFixtures.iso("DEU", "USA")));
        assertFalse(r.isSkipped(), r.getStatusMessage());
        assertEquals(List.of(2L, 3L), rows(r));
    }


    @Test
    void aStoreWithoutTheListSkipsNamingTheReseed() throws Exception
    {
        RuleExecutionResult r = run(StoredReferenceLists.notSeeded());
        assertTrue(r.isSkipped());
        assertEquals(
                "Rule skipped — reference_terms: the metadata store holds no reference list"
                        + " ISO3166-1-ALPHA3; re-seed the metadata store with this build",
                r.getStatusMessage());
        assertEquals(List.of(), rows(r), "never a finding per row");
        assertEquals(ProviderSkipCause.STORE_UNSERVABLE, r.getProviderSkipCause());
    }


    @Test
    void aNewerBuildsPartSkipsNamingTheUpgrade() throws Exception
    {
        RuleExecutionResult r = run(StoredReferenceLists.fromNewerReader(2));
        assertTrue(r.isSkipped());
        assertEquals(
                "Rule skipped — reference_terms: the metadata store's reference lists were"
                        + " written by a newer build (revision 2): upgrade this tool",
                r.getStatusMessage());
    }


    @Test
    void aProviderWithoutAStoreSkipsAndSoDoesARunWithoutAProvider() throws Exception
    {
        Rule rule = load(BINDING, CHECK);
        IDataTable ts = ts();
        RuleExecutionResult bare = RuleRunnerCalls.execute(rule, ts, _ -> null, "TS",
                bareProvider());
        assertTrue(bare.isSkipped());
        assertEquals("Rule skipped — reference_terms: " + ReferenceTermsAnswer.NO_STORE.reason(),
                bare.getStatusMessage());
        assertTrue(RuleRunnerCalls.execute(rule, ts, _ -> null, "TS").isSkipped(),
                "no library provider at all: SKIPPED, never an empty pass");
        IDataTable empty = RealTables.of("TS").str("TSPARMCD").str("TSVALCD").build();
        assertTrue(
                RuleRunnerCalls.execute(rule, empty, _ -> null, "TS",
                        provider(StoredReferenceLists.notSeeded())).isSkipped(),
                "an empty dataset SKIPs as loudly");
    }


    @Test
    void theListVocabularyIsClosedAndHeldToALiteral() throws Exception
    {
        assertLoadError("reference_terms(list=\"ISO3166-1-ALPHA2\")", "ISO3166-1-ALPHA2",
                "ISO3166-1-ALPHA3");
        assertLoadError("reference_terms(list=TSVALCD)", "list");
        assertLoadError("reference_terms()", "list");
        assertEquals(java.util.Set.of("ISO3166-1-ALPHA3"), LibraryLists.REFERENCE_LISTS);
    }


    private static RuleExecutionResult run(StoredReferenceLists aLists) throws Exception
    {
        return RuleRunnerCalls.execute(load(BINDING, CHECK), ts(), _ -> null, "TS",
                provider(aLists));
    }


    private static IDataTable ts()
    {
        return RealTables.of("TS").str("TSPARMCD", "FCNTRY").str("TSVALCD", "United States")
                .build();
    }


    private static List<Long> rows(RuleExecutionResult aResult)
    {
        List<Long> rows = new ArrayList<>();
        aResult.getViolations().forEach(v -> rows.add(v.getRowNumber()));
        return rows;
    }


    private static MetadataLibraryProvider bareProvider()
    {
        StoredProduct ig = StoredProduct.builder().key("standards/sdtmig/3-3").name("SDTMIG")
                .version("3-3").build();
        CdiscLibraryMetadataLibrary library = CdiscLibraryMetadataLibrary.fromStoredSdtm("sdtmig",
                "3-3", ig, List.of(CT), List.of());
        return MetadataLibraryProvider.forStoredSdtm(library, ig, null, "sdtmig", "3-3", CT.id(),
                CT, null);
    }


    private static MetadataProvider provider(StoredReferenceLists aLists)
    {
        return bareProvider().withReferenceLists(aLists);
    }


    private static Rule load(@Nullable String aBinding, String aCheck) throws Exception
    {
        return load(aBinding, aCheck, "TSVALCD");
    }


    private static Rule load(@Nullable String aBinding, String aCheck, String aOutput)
        throws Exception
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "REFERENCE"));
        if (aBinding != null)
        {
            rule.put("Bindings", List.of(Map.of("name", "$iso_alpha3", "expression", aBinding)));
        }
        rule.put("Check", Map.of("expression", aCheck));
        rule.put("Outcome", Map.of("Message", "m", "Output_Variables", List.of(aOutput)));
        String json = MAPPER.writeValueAsString(Map.of("rules", Map.of("x", rule)));
        return Objects.requireNonNull(RulePackageLoader.loadFromString(json).getRules().get("x"));
    }


    private static void assertLoadError(String aBinding, String... aFragments) throws Exception
    {
        String error = load(aBinding, "TSVALCD not in $iso_alpha3").getLoadError();
        assertNotNull(error, aBinding + " must be a load error");
        for (String fragment : aFragments)
        {
            assertTrue(error.contains(fragment),
                    aBinding + " → " + error + " // missing " + fragment);
        }
    }
}
