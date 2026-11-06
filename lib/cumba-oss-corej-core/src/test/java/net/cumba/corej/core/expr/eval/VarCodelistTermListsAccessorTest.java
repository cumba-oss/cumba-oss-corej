package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleExecutionStatus;
import net.cumba.corej.core.exec.RuleRunnerCalls;
import net.cumba.corej.core.exec.Violation;
import net.cumba.corej.core.metadata.DefineMetadataListCodec;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.ICodeList;
import net.cumba.datatable.metadata.ICodelistEntry;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import net.cumba.datatable.values.DataValueType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * G-514 ({@code PLAN-corej-engine-cdash-codelist-synonyms} section 4, rows 1-10): the two
 * LIBRARY-level list accessors {@code var_codelist_term_synonyms} and
 * {@code var_codelist_term_pref_terms} read the CDISC synonyms and the NCI preferred terms of the
 * codelist the Library binds to the variable — the same resolution as
 * {@code var_codelist_coded_values} — over a real {@link MetadataLibraryProvider} (fixture
 * {@code CL}, no Mockito) and through {@code RuleRunner}. Rows 6, 8 and 9 run the plan's section 0
 * texts of {@code COREJ-CDASH-4254} and its Info twin <b>verbatim</b> ({@link CdashCtRuleTexts}),
 * with the extensibility flag leading (review H1); row 6b pins the documented hazard of the
 * flag-last order.
 *
 * <p>
 * Fixture {@code CL}: {@code XCL} non-extensible — {@code A} (synonyms {@code [Alpha, ""]},
 * preferred term <i>Alpha</i>), {@code B} ({@code [Beta, A, Alpha]}, preferred term {@code ""}),
 * {@code C} (no synonyms, <i>Gamma</i>), {@code D} (no synonyms, <i>Gamma</i> again); the
 * codelist's own synonym <i>X Codelist</i>. {@code YCL} extensible — {@code P} ({@code [Pi]}, <i>Pi
 * Term</i>). {@code ZCL} is bound but not in the CT. Columns {@code D.V1 → XCL}, {@code V2 → YCL},
 * {@code V3} no codelist, {@code V4 → ZCL}.
 * </p>
 */
class VarCodelistTermListsAccessorTest
{

    private static final String RULE_4254 = CdashCtRuleTexts.RULE_4254;

    private static final String RULE_TWIN = CdashCtRuleTexts.RULE_TWIN;

    private static final String RULE_4254_FLAG_LAST = CdashCtRuleTexts.RULE_4254_FLAG_LAST;

    // ------------------------------------------------------------------
    // Fixture CL
    // ------------------------------------------------------------------

    /** A term carrying its stored synonyms as the {@code TERM_SYNONYMS} meta value. */
    private static ICodelistEntry term(String aCode, String aPreferredTerm,
            @Nullable List<String> aSynonyms)
    {
        return new ICodelistEntry()
        {

            @Override
            public String getCodeValue()
            {
                return aCode;
            }


            @Override
            public String getDecodeValue()
            {
                return aPreferredTerm;
            }


            @Override
            public String getConceptId()
            {
                return "C" + aCode;
            }


            @Override
            public Set<String> getMetaKeys()
            {
                return aSynonyms == null ? Set.of() : Set.of(MetadataKeys.TERM_SYNONYMS);
            }


            @Override
            public Optional<Object> getMetaValue(String aKey)
            {
                return MetadataKeys.TERM_SYNONYMS.equals(aKey) ? Optional.ofNullable(aSynonyms)
                        : Optional.empty();
            }
        };
    }


    private static List<String> list(String... aItems)
    {
        // List.of refuses no element here, but "" must be representable in the fixture
        return new ArrayList<>(List.of(aItems));
    }


    static MetadataLibraryProvider provider()
    {
        ICodeList xcl = TestMetadataFixtures.codelist("XCL").extensible(Boolean.FALSE)
                .meta(MetadataKeys.CODELIST_SUBMISSION_VALUE, "XCL")
                .meta(MetadataKeys.CODELIST_SYNONYMS, List.of("X Codelist"))
                .entry(term("A", "Alpha", list("Alpha", "")))
                .entry(term("B", "", list("Beta", "A", "Alpha"))).entry(term("C", "Gamma", null))
                .entry(term("D", "Gamma", List.of())).build();
        ICodeList ycl = TestMetadataFixtures.codelist("YCL").extensible(Boolean.TRUE)
                .meta(MetadataKeys.CODELIST_SUBMISSION_VALUE, "YCL")
                .entry(term("P", "Pi Term", List.of("Pi"))).build();
        return new MetadataLibraryProvider(TestMetadataFixtures.lib("study")
                .meta(MetadataKeys.STANDARD_NAME, "sdtmig")
                .meta(MetadataKeys.STANDARD_VERSION, "3-4").codelist(xcl).codelist(ycl)
                .table(TestMetadataFixtures.table("D").label("Fixture").className("Findings")
                        .column(TestMetadataFixtures.column("V1", 0, DataValueType.STRING)
                                .label("V1").codelist("XCL").build())
                        .column(TestMetadataFixtures.column("V2", 1, DataValueType.STRING)
                                .label("V2").codelist("YCL").build())
                        .column(TestMetadataFixtures.column("V3", 2, DataValueType.STRING)
                                .label("V3").build())
                        .column(TestMetadataFixtures.column("V4", 3, DataValueType.STRING)
                                .label("V4").codelist("ZCL").build())
                        .build())
                .build());
    }


    private static @Nullable List<String> read(String aVariable, String aKey)
    {
        String json = provider().getVariableMetadata("D", aVariable).get(aKey);
        return json == null ? null : DefineMetadataListCodec.decode(json);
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


    private static RuleExecutionResult run(String aCheck, IDataTable aTable)
    {
        return RuleRunnerCalls.execute(rule(aCheck), aTable, _ -> null, "D", provider(), null,
                null);
    }


    /** The {@code VARIABLE=value} pairs of the findings, in report order. */
    private static List<String> fired(RuleExecutionResult aResult)
    {
        assertEquals(RuleExecutionStatus.EXECUTED, aResult.getStatus(), aResult.getStatusMessage());
        List<String> out = new ArrayList<>();
        for (Violation v : aResult.getViolations())
        {
            out.add(v.getValues().get("variable_name") + "=" + v.getValues().get("variable_value"));
        }
        return out;
    }


    /** V1 / V2 / V3 over five rows: the verdict table of rows 8-10. */
    private static IDataTable verdictTable()
    {
        return MockTable.of().name("D").col("V1", "A", "Alpha", "Z", "", "alpha")
                .col("V2", "P", "Pi", "Pi Term", "Q", "")
                .col("V3", "anything", "Alpha", "Pi", "", "Q").build();
    }

    // ------------------------------------------------------------------
    // Rows 1-5: the answer (CS-D5, CS-D6)
    // ------------------------------------------------------------------


    @Test
    void row1_storedOrderBlankDroppedAndASynonymEqualToAValueKept()
    {
        assertEquals(List.of("Alpha", "Beta", "A"), read("V1", "codelist_term_synonyms"));
        assertEquals(List.of("Alpha", "Gamma"), read("V1", "codelist_term_pref_terms"),
                "B's blank preferred term is absent, never \"\"");
    }


    @Test
    void row2_aSpellingRepeatedAcrossTermsIsListedOnce()
    {
        // Alpha is A's and B's synonym; Gamma is C's and D's preferred term
        List<String> synonyms = read("V1", "codelist_term_synonyms");
        assertEquals(1, synonyms.stream().filter("Alpha"::equals).count(), synonyms.toString());
        List<String> prefTerms = read("V1", "codelist_term_pref_terms");
        assertEquals(1, prefTerms.stream().filter("Gamma"::equals).count(), prefTerms.toString());
    }


    @Test
    void row3_termLevelOnly_theCodelistsOwnSynonymIsNotListed()
    {
        assertFalse(read("V1", "codelist_term_synonyms").contains("X Codelist"));
    }


    @Test
    void row4_extensibilityNeutral()
    {
        assertEquals(List.of("Pi"), read("V2", "codelist_term_synonyms"));
        assertEquals(List.of("Pi Term"), read("V2", "codelist_term_pref_terms"));
    }


    @Test
    void row5_noCodelistOrAnUnresolvedOne_leavesTheKeysAbsent_whichReadsEmpty()
    {
        for (String variable : List.of("V3", "V4"))
        {
            Map<String, String> map = provider().getVariableMetadata("D", variable);
            assertFalse(map.containsKey("codelist_term_synonyms"), variable + ": " + map);
            assertFalse(map.containsKey("codelist_term_pref_terms"), variable + ": " + map);
        }
        // through the engine an absent list key reads [] (empty, never a SKIP of its own)
        IDataTable v3 = MockTable.of().name("D").col("V3", "x").build();
        assertEquals(List.of("V3=x"),
                fired(run("value() == \"x\" and empty(var_codelist_term_synonyms(\"LIBRARY\"))"
                        + " and empty(var_codelist_term_pref_terms(\"LIBRARY\"))", v3)));
    }


    @Test
    void theListsDecodeAsListsInTheEngine_membershipIsElementwise()
    {
        IDataTable v1 = MockTable.of().name("D").col("V1", "Beta", "Bet", "Gamma").build();
        assertEquals(List.of("V1=Beta"),
                fired(run("value() in var_codelist_term_synonyms(\"LIBRARY\")", v1)));
        assertEquals(List.of("V1=Gamma"),
                fired(run("value() in var_codelist_term_pref_terms(\"LIBRARY\")", v1)));
    }

    // ------------------------------------------------------------------
    // Row 6 / 6b: the unresolved codelist (CS-D6, F-corej-ct-02, H1)
    // ------------------------------------------------------------------


    @Test
    void row6_unresolvedCodelist_flagLeading_skipsBothRules_overAValueAndAnAllEmptyColumn()
    {
        for (IDataTable table : List.of(MockTable.of().name("D").col("V4", "Z").build(),
                MockTable.of().name("D").col("V4", "", "").build()))
        {
            for (String check : List.of(RULE_4254, RULE_TWIN))
            {
                RuleExecutionResult r = run(check, table);
                assertEquals(RuleExecutionStatus.SKIPPED, r.getStatus(),
                        () -> "the flag leads, so the unresolved codelist SKIPs: " + check);
                assertFalse(r.hasViolations());
                assertTrue(r.getStatusMessage().contains("ZCL"), r.getStatusMessage());
            }
        }
    }


    @Test
    void row6b_unresolvedCodelist_flagLast_isSilentNotSkipped_theDocumentedHazard()
    {
        RuleExecutionResult r = run(RULE_4254_FLAG_LAST,
                MockTable.of().name("D").col("V4", "Z").build());
        assertEquals(List.of(), fired(r),
                "compileAnd stops at not empty(coded_values) before the flag: silent, not SKIPPED");
    }

    // ------------------------------------------------------------------
    // Row 7: the levels (D2 / D3, CS-D4)
    // ------------------------------------------------------------------


    @Test
    void row7_noLevelAndTheDefineLevelAreLoadErrors() throws Exception
    {
        for (String fn : List.of("var_codelist_term_synonyms", "var_codelist_term_pref_terms"))
        {
            for (String level : List.of("", "DEFINE"))
            {
                String call = level.isEmpty() ? fn + "()" : fn + "(\\\"" + level + "\\\")";
                String json = "{\"rules\":{\"R1\":{\"Core\":{\"Id\":\"R1\"},"
                        + "\"Sensitivity\":\"Record\",\"Check\":{\"expression\":" + "\"value() in "
                        + call + "\"},\"Outcome\":{\"Message\":\"m\"}}}}";
                Rule r = RulePackageLoader.loadFromString(json).getRules().get("R1");
                assertNotNull(r.getLoadError(), call + " must not load");
                // D2: no level names the supported one; D3: an unsupported level is refused as an
                // illegal (attribute, level) pair
                assertTrue(
                        r.getLoadError().contains(fn) && r.getLoadError()
                                .contains(level.isEmpty() ? "LIBRARY" : "DEFINE"),
                        call + ": " + r.getLoadError());
            }
        }
    }

    // ------------------------------------------------------------------
    // Rows 8-10: the verdicts of section 0's texts (CS-D1, CS-D3, CS-D5)
    // ------------------------------------------------------------------


    @Test
    void row8_and_row10_rule4254_firesOnNonTermsAndOnRepresentedButNotSubmissionValues()
    {
        // V1 (non-extensible): Alpha (a synonym and a preferred term), Z (nothing), alpha (exact
        // compare: not represented, not a term). V2 (extensible): Pi (a synonym), Pi Term (a
        // preferred term) — Q is represented nowhere, the twin's. V3 binds no codelist.
        assertEquals(List.of("V1=Alpha", "V1=Z", "V1=alpha", "V2=Pi", "V2=Pi Term"),
                fired(run(RULE_4254, verdictTable())).stream().sorted().toList());
    }


    @Test
    void row9_theInfoTwin_firesOnlyOnTheExtensibleValueRepresentedNowhere()
    {
        assertEquals(List.of("V2=Q"), fired(run(RULE_TWIN, verdictTable())));
    }
}
