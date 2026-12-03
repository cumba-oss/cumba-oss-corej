package net.cumba.corej.core.metadata;

import static net.cumba.datatable.testkit.TestMetadataFixtures.codelist;
import static net.cumba.datatable.testkit.TestMetadataFixtures.column;
import static net.cumba.datatable.testkit.TestMetadataFixtures.lib;
import static net.cumba.datatable.testkit.TestMetadataFixtures.table;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.cumba.cdisc.library.api.model.sdtm.SdtmProduct;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleExecutionStatus;
import net.cumba.corej.core.exec.RuleRunnerCalls;
import net.cumba.corej.core.exec.Violation;
import net.cumba.corej.core.expr.eval.CdashCtRuleTexts;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.ICodeList;
import net.cumba.datatable.metadata.ICodelistEntry;
import net.cumba.datatable.metadata.IColumnMetadata;
import net.cumba.datatable.metadata.IDataTableMetadata;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import net.cumba.web.api.dev.MapResource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * G-515 ({@code PLAN-corej-engine-cdash-multi-codelist-fields} section 4, rows 1-15, T1): a field
 * the library binds to several codelists ({@link MetadataKeys#CODELISTS}) is answered from its
 * codelist <b>set</b> by a real {@link MetadataLibraryProvider} over fixture {@code MC} (no
 * Mockito): the values, codes, synonyms and preferred terms are the ordered, de-duplicated union of
 * the members that resolve (MC-D1, MC-D2); a member every value of which is a value of ONE earlier
 * member is that member's subset and takes no part in the flag, which is otherwise any-of (MC-D3);
 * a later unresolved member is left out, an unresolved first member leaves the field unresolved
 * (MC-D4); {@code codelist} / {@code ccode} name the first member (MC-D7); the code map unions
 * first-member-wins (MC-D8). Rows 11, 13, 14 and 14a run the published / section 0 texts verbatim
 * ({@link CdashCtRuleTexts}) through {@code RuleRunner}.
 *
 * <p>
 * Fixture {@code MC}: {@code PAR} ext ({@code A} C1 [Alpha] <i>Alpha</i>; {@code B} C2 <i>Beta</i>;
 * {@code C} C3); {@code SUB} ext, a subset of PAR ({@code B} C2 [Beta] <i>Beta</i>; {@code C} C3);
 * {@code NE1} non-ext ({@code X} C10 [Ex] <i>Ex term</i>); {@code NES} ext, NE1's terms ({@code X}
 * C10); {@code EXT} ext ({@code X} C11; {@code Y} C12); {@code IND} ext ({@code P} C20 [Pi]);
 * {@code NEK} non-ext ({@code K} C30); {@code NEL} non-ext ({@code L} C31); {@code EKL} ext
 * ({@code K} C30; {@code L} C31). {@code ZZZ} names no codelist.
 * </p>
 */
class MetadataLibraryProviderMultiCodelistTest
{

    private static final String VALUES = "codelist_coded_values";

    private static final String CODES = "codelist_coded_codes";

    private static final String EXT = "codelist_extensible";

    private static final String SYN = "codelist_term_synonyms";

    private static final String PT = "codelist_term_pref_terms";

    /** PLAN-bugfix-ct-finding-multi-codelist-names: the resolved members' references. */
    private static final String MEMBERS = "codelist_members";

    /**
     * The codelist family {@code columnToMap} puts (CS-D7); {@link #family} keeps the map's order.
     */
    private static final List<String> FAMILY = List.of("codelist", "ccode", VALUES, CODES, EXT, SYN,
            PT, MEMBERS);

    // ------------------------------------------------------------------
    // Fixture MC
    // ------------------------------------------------------------------

    private static ICodelistEntry term(String aCode, String aConceptId,
            @Nullable String aPreferredTerm, @Nullable List<String> aSynonyms)
    {
        return new ICodelistEntry()
        {

            @Override
            public String getCodeValue()
            {
                return aCode;
            }


            @Override
            public @Nullable String getDecodeValue()
            {
                return aPreferredTerm;
            }


            @Override
            public String getConceptId()
            {
                return aConceptId;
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


    private static ICodeList cl(String aName, boolean aExtensible, ICodelistEntry... aTerms)
    {
        var b = codelist(aName).extensible(aExtensible)
                .meta(MetadataKeys.CODELIST_CONCEPT_ID, "C-" + aName)
                .meta(MetadataKeys.CODELIST_SUBMISSION_VALUE, aName);
        for (ICodelistEntry t : aTerms)
        {
            b.entry(t);
        }
        return b.build();
    }


    private static List<ICodeList> codelists()
    {
        return List.of(
                cl("PAR", true, term("A", "C1", "Alpha", List.of("Alpha")),
                        term("B", "C2", "Beta", null), term("C", "C3", null, null)),
                cl("SUB", true, term("B", "C2", "Beta", List.of("Beta")),
                        term("C", "C3", null, null)),
                cl("NE1", false, term("X", "C10", "Ex term", List.of("Ex"))),
                cl("NES", true, term("X", "C10", null, null)),
                cl("EXT", true, term("X", "C11", null, null), term("Y", "C12", null, null)),
                cl("IND", true, term("P", "C20", null, List.of("Pi"))),
                cl("NEK", false, term("K", "C30", null, null)),
                cl("NEL", false, term("L", "C31", null, null)),
                cl("EKL", true, term("K", "C30", null, null), term("L", "C31", null, null)));
    }


    /** A column bound to {@code aRefs}; {@code CODELISTS} served only for two or more (MC-D5). */
    private static IColumnMetadata col(String aName, int aIndex, String... aRefs)
    {
        var b = column(aName, aIndex, DataValueType.STRING).label(aName).codelist(aRefs[0]);
        if (aRefs.length >= 2)
        {
            b.meta(MetadataKeys.CODELISTS, List.of(aRefs));
        }
        return b.build();
    }


    private static IMetadataLibrary library()
    {
        var t = table("D").label("Fixture").className("Findings").column(col("V1", 0, "PAR"))
                .column(col("V2", 1, "PAR", "SUB")).column(col("V3", 2, "PAR", "IND"))
                .column(col("V4", 3, "NE1", "EXT")).column(col("V5", 4, "NE1", "NE1"))
                .column(col("V6", 5, "PAR", "ZZZ")).column(col("V7", 6, "NE1"))
                .column(col("V8", 7, "NE1", "NES")).column(col("V9", 8, "ZZZ", "PAR"))
                .column(col("V10", 9, "NES", "NE1")).column(col("V11", 10, "NEK", "NEL", "EKL"))
                // a served list whose head is not the column's codelist (no producer does this)
                .column(column("V12", 11, DataValueType.STRING).label("V12").codelist("PAR")
                        .meta(MetadataKeys.CODELISTS, List.of("IND", "PAR")).build())
                .build();
        var l = lib("study").meta(MetadataKeys.STANDARD_NAME, "sdtmig")
                .meta(MetadataKeys.STANDARD_VERSION, "3-4").table(t);
        for (ICodeList c : codelists())
        {
            l.codelist(c);
        }
        return l.build();
    }


    private static MetadataLibraryProvider provider()
    {
        return new MetadataLibraryProvider(library());
    }


    private static Map<String, String> read(String aVariable)
    {
        return provider().getVariableMetadata("D", aVariable);
    }


    private static @Nullable List<String> list(String aVariable, String aKey)
    {
        String json = read(aVariable).get(aKey);
        return json == null ? null : DefineMetadataListCodec.decode(json);
    }


    /** The codelist-family entries of a map, in the map's order. */
    private static List<Map.Entry<String, String>> family(Map<String, String> aMap)
    {
        return aMap.entrySet().stream().filter(e -> FAMILY.contains(e.getKey()))
                .map(e -> Map.entry(e.getKey(), e.getValue())).toList();
    }

    // ------------------------------------------------------------------
    // RuleRunner harness
    // ------------------------------------------------------------------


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


    /** The {@code VARIABLE=value} pairs of the findings, sorted; the run must have EXECUTED. */
    private static List<String> fired(RuleExecutionResult aResult)
    {
        assertEquals(RuleExecutionStatus.EXECUTED, aResult.getStatus(), aResult.getStatusMessage());
        List<String> out = new ArrayList<>();
        for (Violation v : aResult.getViolations())
        {
            out.add(v.getValues().get("variable_name") + "=" + v.getValues().get("variable_value"));
        }
        return out.stream().sorted().toList();
    }

    // ------------------------------------------------------------------
    // Rows 1, 10, 12: the single path and the scalar keys (MC-D5, MC-D7, MC-D9)
    // ------------------------------------------------------------------


    /**
     * Row 1: a one-codelist column (no {@code CODELISTS}) answers exactly the map the single
     * codelist path built at the start HEAD {@code 94482843}, recorded here key for key, in put
     * order. A pin (PC7).
     */
    @Test
    void row1_aOneCodelistColumn_answersTheStartHeadMapKeyForKey()
    {
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("name", "V1");
        expected.put("label", "V1");
        expected.put("simpleDatatype", "Char");
        expected.put("ordinal", "0");
        expected.put("codelist", "PAR");
        expected.put("ccode", "C-PAR");
        expected.put(VALUES, "[\"A\",\"B\",\"C\"]");
        expected.put(CODES, "[\"C1\",\"C2\",\"C3\"]");
        expected.put(EXT, "true");
        expected.put(SYN, "[\"Alpha\"]");
        expected.put(PT, "[\"Alpha\",\"Beta\"]");
        assertEquals(List.copyOf(expected.entrySet()), List.copyOf(read("V1").entrySet()));
    }


    /**
     * Row 10: a later member the CT lacks is left out — V6 = [PAR, ZZZ] answers PAR's family, key
     * for key and in order, as V1; {@code ccode} present (review M3). A pin (PC4).
     */
    @Test
    void row10_aLaterUnresolvedMember_isLeftOut_theFieldAnswersAsItsFirst()
    {
        assertEquals(family(read("V1")), family(read("V6")));
        assertEquals("C-PAR", read("V6").get("ccode"));
        assertEquals(provider().getCodelistCodeMap("D", "V1"),
                provider().getCodelistCodeMap("D", "V6"));
    }


    /**
     * PLAN-bugfix-ct-finding-multi-codelist-names (MCN-Q2 (a)): {@code codelist_members} names the
     * members that resolved, in member order -- what a finding reports -- and is present only when
     * two or more resolve, so a single-codelist field's map stays as row 1 pins it.
     */
    @Test
    void codelistMembers_nameTheResolvedMembersInMemberOrder()
    {
        assertEquals(List.of("PAR", "SUB"), list("V2", MEMBERS));
        assertEquals(List.of("PAR", "IND"), list("V3", MEMBERS));
        assertEquals(List.of("NES", "NE1"), list("V10", MEMBERS));
        assertEquals(List.of("NEK", "NEL", "EKL"), list("V11", MEMBERS));
        assertNull(read("V1").get(MEMBERS), "one codelist: none");
        assertNull(read("V5").get(MEMBERS), "a repeated member is one member: none");
        assertNull(read("V6").get(MEMBERS), "a later member the CT lacks is not named; one left");
        assertNull(read("V9").get(MEMBERS), "an unresolved first member: the field is unresolved");
    }


    @Test
    void row12_codelistAndCcodeNameTheFirstMember()
    {
        for (String v : List.of("V2", "V3", "V6"))
        {
            assertEquals("PAR", read(v).get("codelist"), v);
            assertEquals("C-PAR", read(v).get("ccode"), v);
        }
    }


    /**
     * The engine's guard (MC-D7, CS-D7): a {@code CODELISTS} list whose head is not the column's
     * {@code codelist} is not taken, so {@code codelist} and {@code ccode} never name two different
     * codelists; the column answers as its {@code codelist} alone.
     */
    @Test
    void aServedListWhoseHeadIsNotTheColumnsCodelist_isNotTaken()
    {
        assertEquals(family(read("V1")), family(read("V12")));
    }

    // ------------------------------------------------------------------
    // Rows 2-9: the unions, the flag, the code map (MC-D1 - MC-D3, MC-D8)
    // ------------------------------------------------------------------


    @Test
    void row2_aSubsetAddsNoValue()
    {
        assertEquals(List.of("A", "B", "C"), list("V2", VALUES));
        assertEquals(List.of("C1", "C2", "C3"), list("V2", CODES));
    }


    @Test
    void row3_independentLists_unionInMemberOrder()
    {
        assertEquals(List.of("A", "B", "C", "P"), list("V3", VALUES));
    }


    @Test
    void row4_theTermListsAreUnionsToo()
    {
        assertEquals(List.of("Alpha", "Pi"), list("V3", SYN));
        assertEquals(List.of("Alpha", "Beta"), list("V3", PT));
    }


    @Test
    void row5_memberOrderThenTermOrder()
    {
        assertEquals(List.of("Alpha", "Beta"), list("V2", SYN),
                "SUB's B carries the synonym Beta, PAR's B none");
    }


    @Test
    void row6_independentLists_extensibleIffAny()
    {
        assertEquals("true", read("V4").get(EXT), "NE1 no, EXT yes and independent (it has Y)");
    }


    @Test
    void row6a_aSubsetIsGovernedByItsParent()
    {
        assertEquals("false", read("V8").get(EXT), "NES is NE1's subset: NE1 governs");
        assertEquals("true", read("V10").get(EXT), "NE1 is NES's subset: NES governs");
        assertEquals("true", read("V2").get(EXT), "PAR governs");
    }


    @Test
    void row6b_aSubsetIsInsideOneEarlierMember_notTheirUnion()
    {
        assertEquals("true", read("V11").get(EXT),
                "EKL fits in neither NEK nor NEL alone: independent, and extensible");
        assertEquals(List.of("K", "L"), list("V11", VALUES));
    }


    @Test
    void row7_aRepeatedMemberIsOneMember()
    {
        assertEquals("false", read("V5").get(EXT));
        assertEquals("false", read("V7").get(EXT));
        assertEquals(List.of("X"), list("V5", VALUES));
        assertEquals(List.of("C10"), list("V5", CODES));
    }


    @Test
    void row8_valuesAndCodesAreSeparateUnions()
    {
        assertEquals(List.of("X", "Y"), list("V4", VALUES));
        assertEquals(List.of("C10", "C11", "C12"), list("V4", CODES));
    }


    @Test
    void row9_theCodeMap_firstMemberWinsAValueTwoMembersCarry()
    {
        assertEquals(List.of(Map.entry("X", "C10"), Map.entry("Y", "C12")),
                List.copyOf(provider().getCodelistCodeMap("D", "V4").entrySet()));
    }

    // ------------------------------------------------------------------
    // Row 11: the unresolved first member (MC-D4, F-corej-ct-02)
    // ------------------------------------------------------------------


    @Test
    void row11_anUnresolvedFirstMember_skips_aLaterUnresolvedOneExecutes()
    {
        Map<String, String> v9 = read("V9");
        assertEquals("ZZZ", v9.get("codelist"), v9.toString());
        for (String key : FAMILY.subList(1, FAMILY.size()))
        {
            assertFalse(v9.containsKey(key), key + ": " + v9);
        }
        assertTrue(provider().getCodelistCodeMap("D", "V9").isEmpty());
        IDataTable v9Data = MockTable.of().name("D").col("V9", "A", "Q").build();
        IDataTable v6Data = MockTable.of().name("D").col("V6", "A", "Alpha", "Q").build();
        IDataTable v1Data = MockTable.of().name("D").col("V1", "A", "Alpha", "Q").build();
        for (String check : List.of(CdashCtRuleTexts.RULE_4254, CdashCtRuleTexts.RULE_SDTM_0125))
        {
            RuleExecutionResult skipped = run(check, v9Data);
            assertEquals(RuleExecutionStatus.SKIPPED, skipped.getStatus(), check);
            assertTrue(skipped.getStatusMessage().contains("ZZZ"), skipped.getStatusMessage());
            assertEquals(fired(run(check, v1Data)).stream().map(f -> f.replace("V1=", "")).toList(),
                    fired(run(check, v6Data)).stream().map(f -> f.replace("V6=", "")).toList(),
                    "V6 is judged as V1: " + check);
        }
        assertEquals(List.of("V6=Alpha"), fired(run(CdashCtRuleTexts.RULE_4254, v6Data)),
                "precondition: the V6 verdict is not vacuous");
    }

    // ------------------------------------------------------------------
    // Rows 13, 14, 14a: the verdicts of the exact texts
    // ------------------------------------------------------------------


    @Test
    void row13_theInfoTwin_aMemberOfTheUnionIsATerm()
    {
        IDataTable data = MockTable.of().name("D").col("V3", "P", "A", "Q").build();
        assertEquals(List.of("V3=Q"), fired(run(CdashCtRuleTexts.RULE_TWIN, data)));
    }


    @Test
    void row14_rule4254_aRepresentedSpellingOfAnyMemberIsNoSubmissionValue()
    {
        IDataTable data = MockTable.of().name("D").col("V4", "X", "Y", "Ex", "Ex term", "Z")
                .build();
        assertEquals(List.of("V4=Ex", "V4=Ex term"), fired(run(CdashCtRuleTexts.RULE_4254, data)));
        assertEquals(List.of("V4=Z"), fired(run(CdashCtRuleTexts.RULE_TWIN, data)));
    }


    @Test
    void row14a_rule1050_theNonExtensibleParentGovernsItsSubset()
    {
        IDataTable data = MockTable.of().name("D").col("V8", "X", "Q").build();
        assertEquals(List.of("V8=Q"), fired(run(CdashCtRuleTexts.RULE_CDASH_1050, data)));
    }

    // ------------------------------------------------------------------
    // Row 15: the back-fill leg carries the union (withCanonicalCodelist)
    // ------------------------------------------------------------------


    /** An SDTM product whose Events class contributes {@code --SEV} to AE (leg 2 of APAE). */
    private static SdtmProduct sdtmProduct()
    {
        List<Map<String, Object>> eventsVars = new ArrayList<>();
        for (String[] v : new String[][]
        {
                {
                        "STUDYID", "1"
                },
                {
                        "--SEV", "8"
                }
        })
        {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", v[0]);
            m.put("label", v[0]);
            m.put("ordinal", v[1]);
            m.put("simpleDatatype", "Char");
            m.put("core", "Perm");
            eventsVars.add(m);
        }
        Map<String, Object> ae = new LinkedHashMap<>();
        ae.put("name", "AE");
        ae.put("label", "Adverse Events");
        Map<String, Object> events = new LinkedHashMap<>();
        events.put("name", "Events");
        events.put("classVariables", eventsVars);
        events.put("datasets", List.of(ae));
        Map<String, Object> product = new LinkedHashMap<>();
        product.put("name", "SDTMIG");
        product.put("version", "3-4");
        product.put("classes", List.of(events));
        return MapResource.of(product, SdtmProduct.class);
    }


    @Test
    void row15_anApRead_carriesTheCanonicalColumnsUnionKeys()
    {
        var l = lib("sdtmig").table(table("AE").label("Adverse Events").className("Events")
                .column(column("AESEV", 8, DataValueType.STRING).label("Severity").core("Perm")
                        .codelist("PAR").meta(MetadataKeys.CODELISTS, List.of("PAR", "IND"))
                        .build())
                .build());
        for (ICodeList c : codelists())
        {
            l.codelist(c);
        }
        MetadataLibraryProvider p = ApiModelLibraries.provider(l.build(), sdtmProduct(), "sdtmig",
                "3-4");
        Map<String, String> direct = p.getVariableMetadata("AE", "AESEV");
        assertEquals("[\"A\",\"B\",\"C\",\"P\"]", direct.get(VALUES), direct.toString());
        Map<String, String> ap = p.getVariableMetadata("APAE", "AESEV");
        for (String key : FAMILY)
        {
            assertEquals(direct.get(key), ap.get(key), key + ": " + ap);
        }
        assertEquals(p.getCodelistCodeMap("AE", "AESEV"), p.getCodelistCodeMap("APAE", "AESEV"));
        assertEquals(Set.of("A", "B", "C", "P"), p.getCodelistCodeMap("APAE", "AESEV").keySet());
    }

    // ------------------------------------------------------------------
    // The resolved members are memoised per reference list (code review L2)
    // ------------------------------------------------------------------

    /**
     * The fixture library, counting {@link #getCodelists()}: a reference that names no codelist
     * ({@code ZZZ}) costs {@code findCodelist} two full scans (concept id, then submission value).
     */
    private static final class ScanCountingLibrary implements IMetadataLibrary
    {

        private final IMetadataLibrary delegate;

        private int scans;

        ScanCountingLibrary(IMetadataLibrary aDelegate)
        {
            delegate = aDelegate;
        }


        @Override
        public String getName()
        {
            return delegate.getName();
        }


        @Override
        public String getVersion()
        {
            return delegate.getVersion();
        }


        @Override
        public boolean isColumnNameCaseSensitive()
        {
            return delegate.isColumnNameCaseSensitive();
        }


        @Override
        public List<IDataTableMetadata> getDataTables()
        {
            return delegate.getDataTables();
        }


        @Override
        public Optional<IDataTableMetadata> getDataTable(String aDomainName)
        {
            return delegate.getDataTable(aDomainName);
        }


        @Override
        public List<ICodeList> getCodelists()
        {
            scans++;
            return delegate.getCodelists();
        }


        @Override
        public Optional<ICodeList> getCodelist(String aName)
        {
            return delegate.getCodelist(aName);
        }


        @Override
        public Set<String> getMetaKeys()
        {
            return delegate.getMetaKeys();
        }


        @Override
        public Optional<Object> getMetaValue(String aKey)
        {
            return delegate.getMetaValue(aKey);
        }
    }

    /**
     * Code review L2: a reference the bound CT does not carry — a later member ({@code V6} =
     * {@code [PAR, ZZZ]}) or an unresolved first one ({@code V9} = {@code [ZZZ, PAR]}) — is
     * resolved once per provider, not rescanned over the whole library on every read; the code map
     * shares the memo. The first read must scan (the instrument sees the scans), every later read
     * of the same reference list none, and the answers stay equal.
     */
    @Test
    void anUnresolvableReferenceIsScannedOncePerProvider()
    {
        ScanCountingLibrary counting = new ScanCountingLibrary(library());
        MetadataLibraryProvider p = new MetadataLibraryProvider(counting);
        for (String variable : List.of("V6", "V9"))
        {
            int before = counting.scans;
            Map<String, String> first = p.getVariableMetadata("D", variable);
            int afterFirst = counting.scans;
            assertTrue(afterFirst > before, variable + ": the first read resolves ZZZ by scanning");
            Map<String, String> second = p.getVariableMetadata("D", variable);
            p.getCodelistCodeMap("D", variable);
            assertEquals(afterFirst, counting.scans,
                    variable + ": later reads and the code map rescan the library");
            assertEquals(first, second, variable);
        }
    }
}
