package net.cumba.corej.core.metadata.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.cumba.cdisc.metadata.store.MetadataStore;
import net.cumba.cdisc.metadata.store.RealCorpusLocator;
import net.cumba.cdisc.metadata.store.pickle.LocalPickleSource;
import net.cumba.cdisc.metadata.store.seed.PickleStoreSeeder;
import net.cumba.cdisc.metadata.store.seed.StoreSeedOptions;
import net.cumba.cdisc.metadata.store.standards.LibraryVariableAttributes;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.LibraryLists;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleExecutionStatus;
import net.cumba.corej.core.exec.RuleRunnerCalls;
import net.cumba.corej.core.expr.eval.CdashCtRuleTexts;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.metadata.DefineMetadataListCodec;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * G-514 ({@code PLAN-corej-engine-cdash-codelist-synonyms} section 4 rows 13-15, 17-21) on OUR
 * metadata store seeded from the real corpus's standards pickles and five CT packages: the
 * {@code codelist_term_synonyms} / {@code codelist_term_pref_terms} rosters of the fields the plan
 * names, pinned as {@code List.of} rosters (memory {@code count-pin-blind-to-rekey}); the agreement
 * of the field-bound answer with the by-name {@code codelist_terms(…, level="term",
 * returntype="synonym" | "pref_term")} form, and of all six codelist-family keys with ONE
 * resolution, over every column of SDTMIG 3.4 AE / CM / DM / EX and CDASHIG 2.3 AE / CM / PR (CS-D5
 * / CS-D7); the SUPP / AP back-fill and the ADaM stem leg carrying both keys (CS-D16, the
 * {@code cumba-cdisc} roster); the CDASH extensibility flag, the retired-codelist SKIP under the
 * section 0 texts, and RS.RSCAT judged against both of its codelists (G-515 closed by
 * {@code PLAN-corej-engine-cdash-multi-codelist-fields}, which replaced this class's limitation
 * pin).
 *
 * <p>
 * Skipped, with the named reason, only where the corpus is absent everywhere; where it exists the
 * test runs and fails on any drift.
 * </p>
 */
class CodelistTermListsRealStoreTest
{

    private static final String SDTMCT_2025 = "sdtmct-2025-03-28";

    private static final String CDASHCT_2025 = "cdashct-2025-03-28";

    private static final String ADAMCT_2025 = "adamct-2025-03-28";

    private static final String SDTMCT_2026 = "sdtmct-2026-03-27";

    private static final String CDASHCT_2026 = "cdashct-2026-03-27";

    private static final String SYN = "codelist_term_synonyms";

    private static final String PT = "codelist_term_pref_terms";

    private static final DatasetResolver NO_RESOLVER = _ -> null;

    @TempDir
    private static Path sharedTemp;

    private static @Nullable MetadataStore store;

    private static @Nullable StoreMetadataProviderFactory factory;

    @BeforeAll
    static void seedTheProductsAndFiveCtPackages() throws IOException
    {
        assumeTrue(RealCorpusLocator.locate().isPresent(), RealCorpusLocator.ABSENT_MESSAGE);
        Path corpus = RealCorpusLocator.locate().orElseThrow();
        Path source = Files.createDirectories(sharedTemp.resolve("products-and-ct"));
        for (String file : List.of("standards_details.pkl", "standards_models.pkl",
                SDTMCT_2025 + ".pkl", CDASHCT_2025 + ".pkl", ADAMCT_2025 + ".pkl",
                SDTMCT_2026 + ".pkl", CDASHCT_2026 + ".pkl"))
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


    private static MetadataProvider sdtm34()
    {
        return factory().forSdtm("sdtmig", "3-4", List.of(SDTMCT_2025)).orElseThrow();
    }


    private static MetadataProvider cdash(String aVersion, String aCdashCt, String aSdtmCt)
    {
        return factory().forCdash("cdashig", aVersion, List.of(aCdashCt), List.of(aSdtmCt))
                .orElseThrow();
    }


    private static @Nullable List<String> list(Map<String, String> aMap, String aKey)
    {
        String json = aMap.get(aKey);
        return json == null ? null : DefineMetadataListCodec.decode(json);
    }


    /**
     * The by-name form {@code codelist_terms(codelists=[name], level="term", returntype=…)}; its
     * empty-union SKIP reads {@code []} here (the field-bound form never SKIPs, CS-D6).
     */
    private static List<String> byName(MetadataProvider aProvider, String aCodelist,
            String aReturntype)
    {
        return byName(aProvider, List.of(aCodelist), aReturntype);
    }


    /**
     * The by-name form over a field's whole member list
     * ({@code codelist_terms(codelists=[members…],
     * …)}, G-515 T4).
     */
    @SuppressWarnings("unchecked")
    private static List<String> byName(MetadataProvider aProvider, List<String> aCodelists,
            String aReturntype)
    {
        IDataTable one = MockTable.of().name("X").col("X", "x").build();
        EvalRun run = EvalRun.fullRange(EvaluationContext.builder().table(one).ruleId("T5")
                .libraryProvider(aProvider).datasetResolver(NO_RESOLVER).build());
        try
        {
            Vector v = LibraryLists.codelistTerms(run, List.of(ConstVector.of(aCodelists),
                    ConstVector.of("term"), ConstVector.of(aReturntype)));
            return ((List<Object>) v.value(0).present()).stream().map(Object::toString).toList();
        }
        catch (UnusableProviderAnswerException e)
        {
            return List.of();
        }
    }

    // ------------------------------------------------------------------
    // Rows 13 / 14: the rosters
    // ------------------------------------------------------------------


    @Test
    void row13_sdtmig34_aesevAndSex_rosters()
    {
        Map<String, String> sex = sdtm34().getVariableMetadata("DM", "SEX");
        assertEquals(SEX_SYNONYMS, list(sex, SYN), sex.toString());
        assertEquals(SEX_PREF_TERMS, list(sex, PT), sex.toString());
        Map<String, String> aesev = sdtm34().getVariableMetadata("AE", "AESEV");
        assertEquals(AESEV_SYNONYMS, list(aesev, SYN), aesev.toString());
        assertEquals(AESEV_PREF_TERMS, list(aesev, PT), aesev.toString());
    }


    @Test
    void row14_cdashig23_aeser_ny_rosters()
    {
        Map<String, String> aeser = cdash("2-3", CDASHCT_2025, SDTMCT_2025)
                .getVariableMetadata("AE", "AESER");
        assertEquals("NY", aeser.get("codelist"), aeser.toString());
        assertEquals(List.of("No", "NA", "Not Applicable", "U", "UNK", "Unknown", "Yes"),
                list(aeser, SYN), aeser.toString());
        assertEquals(List.of("No", "Not Applicable", "Unknown", "Yes"), list(aeser, PT),
                aeser.toString());
    }

    // ------------------------------------------------------------------
    // Row 15: the two forms and one resolution agree, over every column
    // ------------------------------------------------------------------


    @Test
    void row15_everyColumn_agreesWithTheByNameFormAndOneResolution()
    {
        int judged = 0;
        judged += agreement(sdtm34(), List.of("AE", "CM", "DM", "EX"), Map.of());
        judged += agreement(cdash("2-3", CDASHCT_2025, SDTMCT_2025), List.of("AE", "CM", "PR"),
                CDASH_23_CM_MEMBERS);
        assertTrue(judged >= 30, "codelist-bound columns judged: " + judged);
    }

    /**
     * G-515 (T4): the CDASHIG 2.3 CM fields bound to a parent and its CDASH subset, with their
     * members (P0); every other column reads binds one codelist.
     */
    private static final Map<String, List<String>> CDASH_23_CM_MEMBERS = Map.of("CM.CMDOSU",
            List.of("UNIT", "CMDOSU"), "CM.CMDOSFRM", List.of("FRM", "CMDOSFRM"), "CM.CMDOSFRQ",
            List.of("FREQ", "CMDOSFRQ"), "CM.CMROUTE", List.of("ROUTE", "CMROUTE"));

    private static int agreement(MetadataProvider aProvider, List<String> aDomains,
            Map<String, List<String>> aMembers)
    {
        int judged = 0;
        for (String domain : aDomains)
        {
            List<Map<String, String>> columns = aProvider.getDomainVariables(domain);
            assertFalse(columns.isEmpty(), domain + ": no columns, vacuous");
            for (Map<String, String> column : columns)
            {
                String name = column.get("name");
                Map<String, String> m = aProvider.getVariableMetadata(domain, name);
                String codelist = m.get("codelist");
                String where = domain + "." + name + " → " + codelist;
                if (codelist == null || !m.containsKey("codelist_coded_values"))
                {
                    assertNull(m.get(SYN), where);
                    assertNull(m.get(PT), where);
                    continue;
                }
                judged++;
                // G-515 (T4): the by-name form names the column's member list
                List<String> members = aMembers.getOrDefault(domain + "." + name,
                        List.of(codelist));
                assertEquals(byName(aProvider, members, "synonym"), list(m, SYN), where);
                assertEquals(byName(aProvider, members, "pref_term"), list(m, PT), where);
                assertEquals(byName(aProvider, members, "value"), list(m, "codelist_coded_values"),
                        where);
                assertEquals(byName(aProvider, members, "code"),
                        Objects.requireNonNullElse(list(m, "codelist_coded_codes"), List.of()),
                        where);
                assertEquals(String.valueOf(aProvider.isCodelistExtensible(codelist).orElseThrow()),
                        m.get("codelist_extensible"), where);
            }
        }
        return judged;
    }

    // ------------------------------------------------------------------
    // Rows 19 / 20: the back-fill legs carry both keys (CS-D16, the cumba-cdisc roster)
    // ------------------------------------------------------------------


    @Test
    void row19_theApAndSuppBackFill_equalsTheDirectReadOfTheCanonicalColumn()
    {
        MetadataProvider p = sdtm34();
        for (String[] pair : new String[][]
        {
                {
                        "APAE", "AE", "AESEV"
                },
                {
                        "SUPPAE", "SUPPQUAL", "QEVAL"
                }
        })
        {
            Map<String, String> direct = p.getVariableMetadata(pair[1], pair[2]);
            assertNotNull(direct.get(SYN), "precondition: the canonical column binds a codelist: "
                    + pair[1] + "." + pair[2] + " " + direct);
            Map<String, String> backFilled = p.getVariableMetadata(pair[0], pair[2]);
            assertTrue(backFilled.containsKey("description"),
                    "precondition: the read takes algorithm B's leg, not a direct column: "
                            + backFilled);
            // ⚠ a literal family, never LibraryVariableAttributes.CODELIST_ATTRIBUTES: iterating
            // the roster under test would check only the keys a stale roster still lists (PC9
            // measured that blind spot)
            for (String key : FAMILY)
            {
                assertEquals(direct.get(key), backFilled.get(key),
                        pair[0] + "." + pair[2] + " " + key + ": " + backFilled);
            }
        }
    }

    /** The codelist family {@code columnToMap} puts, beside {@code codelist} (CS-D7). */
    private static final List<String> FAMILY = List.of("codelist", "ccode", "codelist_coded_values",
            "codelist_coded_codes", "codelist_extensible", SYN, PT);

    @Test
    void row19_theRosterListsTheWholeFamily()
    {
        assertEquals(FAMILY, LibraryVariableAttributes.CODELIST_ATTRIBUTES,
                "the cumba-cdisc roster both back-fill legs copy (CS-D16)");
    }


    @Test
    void row20_anAdamStemHit_carriesTheStemCodelistsTermLists()
    {
        MetadataProvider p = factory().forAdam("adamig", "1-3",
                List.of("standards/adam/adamig-1-3"), List.of(ADAMCT_2025), List.of(SDTMCT_2025))
                .orElseThrow();
        IDataTable adlb = MockTable.of().col("PARAMCD", "ALB").col("AVAL", "1").col("XXSDTF", "D")
                .name("ADLB").build();
        Map<String, String> r = ExprCompiler.libraryVariableMetadata(p, adlb, NO_RESOLVER, "ADLB",
                "XXSDTF");
        assertEquals("*SDTF", r.get("name"), r.toString());
        assertEquals("DATEFL", r.get("codelist"), r.toString());
        assertEquals(DATEFL_SYNONYMS, list(r, SYN), r.toString());
        assertEquals(DATEFL_PREF_TERMS, list(r, PT), r.toString());
        assertEquals(byName(p, "DATEFL", "pref_term"), list(r, PT));
        assertEquals(byName(p, "DATEFL", "synonym"), list(r, SYN));
    }

    // ------------------------------------------------------------------
    // Rows 17, 18, 21: CDASH arms under the section 0 texts
    // ------------------------------------------------------------------


    private static Rule rule(String aCheck)
    {
        String json = "{\"rules\":{\"R1\":{\"Core\":{\"Id\":\"R1\"},\"Sensitivity\":\"Record\","
                + "\"Check\":{\"expression\":\"" + aCheck.replace("\"", "\\\"") + "\"},"
                + "\"Outcome\":{\"Message\":\"m\"}}}}";
        try
        {
            Rule r = RulePackageLoader.loadFromString(json).getRules().get("R1");
            assertNull(r.getLoadError(), r.getLoadError());
            return r;
        }
        catch (Exception e)
        {
            throw new AssertionError(e);
        }
    }


    @Test
    void row18_cdashig23_theExtensibilityFlagIsServed_bothArms()
    {
        MetadataProvider p = cdash("2-3", CDASHCT_2025, SDTMCT_2025);
        assertEquals("false", p.getVariableMetadata("AE", "AESER").get("codelist_extensible"));
        assertEquals("true", p.getVariableMetadata("AE", "AELOC").get("codelist_extensible"));
    }


    @Test
    void row17_cdashig21_newestPair_theRetiredRaceCodelistSkipsBothRules()
    {
        MetadataProvider p = cdash("2-1", CDASHCT_2026, SDTMCT_2026);
        Map<String, String> race = p.getVariableMetadata("DM", "RACE");
        assertNotNull(race.get("codelist"), "precondition: RACE binds a codelist: " + race);
        assertFalse(race.containsKey("codelist_extensible"), "unresolved: " + race);
        IDataTable dm = MockTable.of().name("DM").col("RACE", "WHITE").build();
        for (String check : List.of(CdashCtRuleTexts.RULE_4254, CdashCtRuleTexts.RULE_TWIN))
        {
            RuleExecutionResult r = RuleRunnerCalls.execute(rule(check), dm, NO_RESOLVER, "DM", p,
                    null, null);
            assertEquals(RuleExecutionStatus.SKIPPED, r.getStatus(), check);
        }
    }


    /**
     * Row 21 (G-515 closed, {@code PLAN-corej-engine-cdash-multi-codelist-fields} section 4 row
     * 20): RS.RSCAT binds {@code [CCCAT, ONCRSCAT]} and is answered from both. <i>RECIST 1.0</i> is
     * an ONCRSCAT term, so it is a term of the field: 4254 and its Info twin are both silent. (This
     * replaces E12's limitation pin, under which only CCCAT was served and the twin fired.)
     */
    @Test
    void row21_rsRscat_bothBoundCodelistsAreServed_bothRulesSilent()
    {
        MetadataProvider p = cdash("2-3", CDASHCT_2025, SDTMCT_2025);
        Map<String, String> rscat = p.getVariableMetadata("RS", "RSCAT");
        assertEquals("CCCAT", rscat.get("codelist"), rscat.toString());
        List<String> members = List.of("CCCAT", "ONCRSCAT");
        assertEquals(byName(p, members, "value"), list(rscat, "codelist_coded_values"));
        assertEquals(byName(p, members, "synonym"), list(rscat, SYN));
        assertEquals(byName(p, members, "pref_term"), list(rscat, PT));
        assertTrue(byName(p, "ONCRSCAT", "value").contains("RECIST 1.0"),
                "precondition: RECIST 1.0 is an ONCRSCAT term");
        assertFalse(byName(p, "CCCAT", "value").contains("RECIST 1.0"),
                "precondition: RECIST 1.0 is no CCCAT term (the first-only reading missed it)");
        IDataTable rs = MockTable.of().name("RS").col("RSCAT", "RECIST 1.0").build();
        List<Long> fired = new ArrayList<>();
        for (String check : List.of(CdashCtRuleTexts.RULE_4254, CdashCtRuleTexts.RULE_TWIN))
        {
            RuleExecutionResult r = RuleRunnerCalls.execute(rule(check), rs, NO_RESOLVER, "RS", p,
                    null, null);
            assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
            fired.add((long) r.getViolationCount());
        }
        assertEquals(List.of(0L, 0L), fired, "4254 and the Info twin both silent (G-515 closed)");
    }

    // ------------------------------------------------------------------
    // The measured rosters (P0, read from the seeded store)
    // ------------------------------------------------------------------

    /** {@code SEX} at {@code sdtmct-2025-03-28}: rule 4b's own example, Female / Male. */
    private static final List<String> SEX_SYNONYMS = List.of("Female", "Male", "U", "UNK",
            "Unknown");

    private static final List<String> SEX_PREF_TERMS = List.of("Female", "Intersex", "Male",
            "Unknown");

    private static final List<String> AESEV_SYNONYMS = List.of("1", "Grade 1", "2", "Grade 2", "3",
            "Grade 3");

    private static final List<String> AESEV_PREF_TERMS = List.of("Mild Adverse Event",
            "Moderate Adverse Event", "Severe Adverse Event");

    /** {@code DATEFL} at {@code adamct-2025-03-28}: no term synonym is published. */
    private static final List<String> DATEFL_SYNONYMS = List.of();

    private static final List<String> DATEFL_PREF_TERMS = List.of("Day Imputed",
            "Month Day Imputed", "Year Month Day Imputed");
}
