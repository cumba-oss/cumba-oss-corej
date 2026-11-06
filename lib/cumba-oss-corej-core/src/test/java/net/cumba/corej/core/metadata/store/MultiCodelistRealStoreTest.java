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
import net.cumba.cdisc.metadata.store.StoredCtPackage;
import net.cumba.cdisc.metadata.store.pickle.LocalPickleSource;
import net.cumba.cdisc.metadata.store.seed.PickleStoreSeeder;
import net.cumba.cdisc.metadata.store.seed.StoreSeedOptions;
import net.cumba.cdisc.metadata.store.standards.StandardsMetadata;
import net.cumba.cdisc.metadata.store.standards.StandardsRequest;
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
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.metadata.DefineMetadataListCodec;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.IColumnMetadata;
import net.cumba.datatable.metadata.IDataTableMetadata;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.study.CdiscLibraryMetadataLibrary;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * G-515 ({@code PLAN-corej-engine-cdash-multi-codelist-fields} section 4 rows 16-19, 21-25; T2 and
 * T3's real-store rows) on OUR metadata store seeded from the real corpus's standards pickles and
 * eight CT packages: the library serves every codelist a CDASH field / SDTM / SEND / ADaM variable
 * binds ({@code Codelists}, pinned as {@code List.of} rosters with their members, memory
 * {@code count-pin-blind-to-rekey}), and the engine answers each from that member set: the lists
 * equal the by-name {@code codelist_terms(codelists=[members…], level="term", …)} element for
 * element (MC-D1, MC-D2); a CDASH subset takes its parent's flag, RSCAT the any-of (MC-D3); a later
 * member the bound CT lacks is left out (MC-D4). The rosters are also the <b>run-time guard</b>
 * against a stale study jar (review L1): an old jar serves no {@code Codelists}, so they go red.
 *
 * <p>
 * Skipped, with the named reason, only where the corpus is absent everywhere; where it exists the
 * test runs and fails on any drift.
 * </p>
 */
class MultiCodelistRealStoreTest
{

    private static final String SDTMCT_2025 = "sdtmct-2025-03-28";

    private static final String CDASHCT_2025 = "cdashct-2025-03-28";

    private static final String SDTMCT_2021 = "sdtmct-2021-03-26";

    private static final String CDASHCT_2021 = "cdashct-2021-03-26";

    /** No ISBDAGT yet (first published 2021-09-24): IS.ISBDAGNT is partial here. */
    private static final String SDTMCT_2021_06 = "sdtmct-2021-06-25";

    /** No SEVRS yet (first published 2019-12-20): ADaM {@code --SEV} is AESEV alone here. */
    private static final String SDTMCT_2019_09 = "sdtmct-2019-09-27";

    private static final String SENDCT_2025 = "sendct-2025-03-28";

    private static final String ADAMCT_2025 = "adamct-2025-03-28";

    private static final String VALUES = "codelist_coded_values";

    private static final String EXT = "codelist_extensible";

    private static final String SYN = "codelist_term_synonyms";

    private static final String PT = "codelist_term_pref_terms";

    private static final DatasetResolver NO_RESOLVER = _ -> null;

    @TempDir
    private static Path sharedTemp;

    private static @Nullable MetadataStore store;

    private static @Nullable StoreMetadataProviderFactory factory;

    @BeforeAll
    static void seedTheProductsAndEightCtPackages() throws IOException
    {
        assumeTrue(RealCorpusLocator.locate().isPresent(), RealCorpusLocator.ABSENT_MESSAGE);
        Path corpus = RealCorpusLocator.locate().orElseThrow();
        Path source = Files.createDirectories(sharedTemp.resolve("products-and-ct"));
        for (String file : List.of("standards_details.pkl", "standards_models.pkl",
                SDTMCT_2025 + ".pkl", CDASHCT_2025 + ".pkl", SDTMCT_2021 + ".pkl",
                CDASHCT_2021 + ".pkl", SDTMCT_2021_06 + ".pkl", SDTMCT_2019_09 + ".pkl",
                SENDCT_2025 + ".pkl", ADAMCT_2025 + ".pkl"))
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


    private static MetadataStore store()
    {
        return Objects.requireNonNull(store);
    }


    private static StoreMetadataProviderFactory factory()
    {
        return Objects.requireNonNull(factory);
    }


    private static MetadataProvider cdash(String aVersion, List<String> aCdashCt, String aSdtmCt)
    {
        return factory().forCdash("cdashig", aVersion, aCdashCt, List.of(aSdtmCt)).orElseThrow();
    }


    private static MetadataProvider sdtm(String aStandard, String aVersion, String aCt)
    {
        return factory().forSdtm(aStandard, aVersion, List.of(aCt)).orElseThrow();
    }

    // ------------------------------------------------------------------
    // The library side: the served Codelists, read from the study library the factory builds
    // ------------------------------------------------------------------


    private static IMetadataLibrary cdashLibrary(String aVersion, List<String> aCdashCt,
            String aSdtmCt)
    {
        StandardsMetadata.Binding bound = StandardsMetadata
                .bind(store(),
                        StandardsRequest.cdash("cdashig", aVersion, aCdashCt, List.of(aSdtmCt)))
                .orElseThrow();
        return CdiscLibraryMetadataLibrary.fromStoredCdash("cdashig", aVersion,
                bound.view().cdashDomains(), bound.ctPackages(), bound.sdtmCtPackages(),
                bound.publishedCtPackages());
    }


    private static IMetadataLibrary sdtmLibrary(String aStandard, String aVersion, String aCt)
    {
        StandardsMetadata.Binding bound = StandardsMetadata
                .bind(store(), StandardsRequest.sdtm(aStandard, aVersion, List.of(aCt)))
                .orElseThrow();
        List<StoredCtPackage> cts = bound.ctPackages();
        return CdiscLibraryMetadataLibrary.fromStoredSdtm(aStandard, aVersion,
                Objects.requireNonNull(bound.view().sdtmProduct()), cts,
                bound.publishedCtPackages());
    }


    /** Every column serving {@code Codelists}, as {@code DOMAIN.NAME=[members]}, table order. */
    private static List<String> served(IMetadataLibrary aLibrary)
    {
        List<String> out = new ArrayList<>();
        for (IDataTableMetadata t : aLibrary.getDataTables())
        {
            for (IColumnMetadata c : t.getColumns())
            {
                c.getMetaValue(MetadataKeys.CODELISTS)
                        .ifPresent(v -> out.add(t.getName() + "." + c.getName() + "=" + v));
            }
        }
        return out;
    }


    /** The members of a roster entry {@code D.F=[A, B]}. */
    private static List<String> members(String aEntry)
    {
        String list = aEntry.substring(aEntry.indexOf("=[") + 2, aEntry.length() - 1);
        return List.of(list.split(", "));
    }

    // ------------------------------------------------------------------
    // The by-name form and the engine reads
    // ------------------------------------------------------------------


    @SuppressWarnings("unchecked")
    static List<String> byName(MetadataProvider aProvider, List<String> aCodelists,
            String aReturntype)
    {
        IDataTable one = MockTable.of().name("X").col("X", "x").build();
        EvalRun run = EvalRun.fullRange(EvaluationContext.builder().table(one).ruleId("T2")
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


    static @Nullable List<String> list(Map<String, String> aMap, String aKey)
    {
        String json = aMap.get(aKey);
        return json == null ? null : DefineMetadataListCodec.decode(json);
    }


    private static Map<String, String> read(MetadataProvider aProvider, String aEntry)
    {
        String field = aEntry.substring(0, aEntry.indexOf('='));
        int dot = field.indexOf('.');
        return aProvider.getVariableMetadata(field.substring(0, dot), field.substring(dot + 1));
    }


    private static boolean flagOf(MetadataProvider aProvider, String aCodelist)
    {
        return aProvider.isCodelistExtensible(aCodelist).orElseThrow();
    }


    /** The field's lists equal the by-name union of its members, element for element (MC-D1). */
    private static void assertUnionOfMembers(MetadataProvider aProvider, String aEntry)
    {
        Map<String, String> m = read(aProvider, aEntry);
        List<String> members = members(aEntry);
        assertEquals(members.get(0), m.get("codelist"), aEntry + " " + m);
        assertEquals(byName(aProvider, members, "value"), list(m, VALUES), aEntry);
        assertEquals(byName(aProvider, members, "synonym"), list(m, SYN), aEntry);
        assertEquals(byName(aProvider, members, "pref_term"), list(m, PT), aEntry);
        for (String member : members)
        {
            assertTrue(list(m, VALUES).containsAll(byName(aProvider, List.of(member), "value")),
                    aEntry + ": every value of " + member);
        }
    }

    // ------------------------------------------------------------------
    // Row 16: CDASHIG 2.1 / 2.2 / 2.3, the two-codelist fields (MC-D1, MC-D3)
    // ------------------------------------------------------------------


    @Test
    void row16_cdash_theTwoCodelistFields_rosterUnionAndFlag()
    {
        for (Map.Entry<String, List<String>> e : Map
                .of("2-1", CDASH_21_ROSTER, "2-2", CDASH_22_ROSTER, "2-3", CDASH_23_ROSTER)
                .entrySet())
        {
            String version = e.getKey();
            assertEquals(e.getValue(),
                    served(cdashLibrary(version, List.of(CDASHCT_2025), SDTMCT_2025)),
                    "CDASHIG " + version + ": the fields serving Codelists");
            MetadataProvider p = cdash(version, List.of(CDASHCT_2025), SDTMCT_2025);
            for (String entry : e.getValue())
            {
                assertUnionOfMembers(p, entry);
                List<String> members = members(entry);
                Map<String, String> m = read(p, entry);
                if (entry.startsWith("RS.RSCAT="))
                {
                    // independent lists: any-of
                    assertEquals(
                            String.valueOf(flagOf(p, members.get(0)) || flagOf(p, members.get(1))),
                            m.get(EXT), entry);
                    continue;
                }
                // a parent and its CDASH subset: the union is the parent, the parent's flag
                assertEquals(byName(p, members.subList(0, 1), "value"), list(m, VALUES), entry);
                assertEquals(String.valueOf(flagOf(p, members.get(0))), m.get(EXT), entry);
            }
        }
    }

    // ------------------------------------------------------------------
    // Rows 17, 18: RS.RSCAT and SU.SUNCF
    // ------------------------------------------------------------------


    @Test
    void row17_rsRscat_servesBothLists()
    {
        for (String version : List.of("2-1", "2-2", "2-3"))
        {
            MetadataProvider p = cdash(version, List.of(CDASHCT_2025), SDTMCT_2025);
            Map<String, String> rscat = p.getVariableMetadata("RS", "RSCAT");
            List<String> values = list(rscat, VALUES);
            assertTrue(values.contains("RECIST 1.0"), "an ONCRSCAT-only term: " + values);
            List<String> ccOnly = new ArrayList<>(byName(p, List.of("CCCAT"), "value"));
            ccOnly.removeAll(byName(p, List.of("ONCRSCAT"), "value"));
            assertFalse(ccOnly.isEmpty(), "precondition: CCCAT has terms ONCRSCAT lacks");
            assertTrue(values.containsAll(ccOnly), "every CCCAT-only term");
            assertEquals("true", rscat.get(EXT), version);
        }
    }


    @Test
    void row18_suSuncf_theParentNcfGoverns_asFirstOnlyToday()
    {
        assertEquals(
                "false", cdash("2-3", List.of(CDASHCT_2025), SDTMCT_2025)
                        .getVariableMetadata("SU", "SUNCF").get(EXT),
                "NCF non-extensible from 2022-06-24");
        assertEquals("true", cdash("2-3", List.of(CDASHCT_2021), SDTMCT_2021)
                .getVariableMetadata("SU", "SUNCF").get(EXT), "NCF extensible before");
    }

    // ------------------------------------------------------------------
    // Row 19: SDTMIG / SENDIG (MC-D6)
    // ------------------------------------------------------------------


    @Test
    void row19_sdtmAndSend_theMultiCodelistVariables()
    {
        assertEquals(SDTMIG_33_ROSTER, served(sdtmLibrary("sdtmig", "3-3", SDTMCT_2025)));
        assertEquals(SDTMIG_34_ROSTER, served(sdtmLibrary("sdtmig", "3-4", SDTMCT_2025)));
        MetadataProvider p34 = sdtm("sdtmig", "3-4", SDTMCT_2025);
        for (String entry : SDTMIG_34_ROSTER)
        {
            assertUnionOfMembers(p34, entry);
            assertEquals("true", read(p34, entry).get(EXT), entry);
        }
        assertTrue(list(p34.getVariableMetadata("DS", "DSDECOD"), VALUES)
                .contains("INFORMED CONSENT OBTAINED"), "a PROTMLST term in DSDECOD");
        assertTrue(list(p34.getVariableMetadata("RS", "RSCAT"), VALUES)
                .containsAll(byName(p34, List.of("CCCAT"), "value")), "CCCAT terms in 3.4 RSCAT");
        MetadataProvider send = sdtm("sendig", "3-1", SENDCT_2025);
        assertEquals(List.of("MI.MISTRESC=[NONNEO, NEOPLASM]"),
                served(sdtmLibrary("sendig", "3-1", SENDCT_2025)));
        assertUnionOfMembers(send, "MI.MISTRESC=[NONNEO, NEOPLASM]");
        assertFalse(byName(send, List.of("NEOPLASM"), "value").isEmpty());
    }

    // ------------------------------------------------------------------
    // Rows 21, 22 (T3): CDASHIG 2.3 under the published 1050, and CM.CMDOSU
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


    private static long fires(String aCheck, IDataTable aData, String aDomain,
            MetadataProvider aProvider)
    {
        RuleExecutionResult r = RuleRunnerCalls.execute(rule(aCheck), aData, NO_RESOLVER, aDomain,
                aProvider, null, null);
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
        return r.getViolationCount();
    }


    /**
     * Row 21: SU.SUNCF holds a sponsor value. Under the 2025 pair NCF (non-extensible since
     * 2022-06-24) governs its CDASH subset SUNCF, so the published 1050 fires; under the 2021 pair
     * NCF is extensible and 1050 is silent. Today's verdict, pinned (review H2; PC9).
     */
    @Test
    void row21_rule1050_suSuncf_firesUnder2025_silentUnder2021()
    {
        IDataTable su = MockTable.of().name("SU").col("SUNCF", "SPONSOR VALUE").build();
        assertEquals(1L, fires(CdashCtRuleTexts.RULE_CDASH_1050, su, "SU",
                cdash("2-3", List.of(CDASHCT_2025), SDTMCT_2025)));
        assertEquals(0L, fires(CdashCtRuleTexts.RULE_CDASH_1050, su, "SU",
                cdash("2-3", List.of(CDASHCT_2021), SDTMCT_2021)));
    }


    /**
     * Row 22: CM.CMDOSU binds [UNIT, CMDOSU]; a UNIT term that is no CMDOSU term is a term of the
     * field (the union is the parent). A pin: UNIT is the head, so first-only served it too (PC11).
     */
    @Test
    void row22_cmCmdosu_aUnitTermOutsideTheSubsetIsATerm()
    {
        MetadataProvider p = cdash("2-3", List.of(CDASHCT_2025), SDTMCT_2025);
        List<String> unitOnly = new ArrayList<>(byName(p, List.of("UNIT"), "value"));
        unitOnly.removeAll(byName(p, List.of("CMDOSU"), "value"));
        assertFalse(unitOnly.isEmpty(), "precondition: UNIT has terms CMDOSU lacks");
        assertTrue(list(p.getVariableMetadata("CM", "CMDOSU"), VALUES).containsAll(unitOnly));
    }

    // ------------------------------------------------------------------
    // Rows 23, 24: the library halves of the partial-resolution runs (MC-D4)
    // ------------------------------------------------------------------


    /**
     * Row 23: SDTMIG 3.4 under {@code sdtmct-2021-06-25} (no ISBDAGT): the library serves the
     * unresolved C-code raw, and the engine answers IS.ISBDAGNT over MICROORG alone.
     */
    @Test
    void row23_isIsbdagnt_aLaterMemberTheCtLacks_isLeftOut()
    {
        assertTrue(served(sdtmLibrary("sdtmig", "3-4", SDTMCT_2021_06))
                .contains("IS.ISBDAGNT=[MICROORG, C181169]"));
        MetadataProvider p = sdtm("sdtmig", "3-4", SDTMCT_2021_06);
        Map<String, String> m = p.getVariableMetadata("IS", "ISBDAGNT");
        assertEquals(byName(p, List.of("MICROORG"), "value"), list(m, VALUES), m.toString());
        assertEquals(String.valueOf(flagOf(p, "MICROORG")), m.get(EXT));
    }


    /**
     * Row 24: CDASHIG 2.3 with no {@code cdashct} bound: CM.CMDOSU serves [UNIT, CMDOSU], CMDOSU
     * does not resolve, and the engine answers UNIT's lists and flag.
     */
    @Test
    void row24_cdashWithoutCdashct_theParentAnswers()
    {
        assertTrue(served(cdashLibrary("2-3", List.of(), SDTMCT_2025))
                .contains("CM.CMDOSU=[UNIT, CMDOSU]"));
        MetadataProvider p = cdash("2-3", List.of(), SDTMCT_2025);
        Map<String, String> m = p.getVariableMetadata("CM", "CMDOSU");
        assertEquals(byName(p, List.of("UNIT"), "value"), list(m, VALUES), m.toString());
        assertEquals(String.valueOf(flagOf(p, "UNIT")), m.get(EXT));
        assertEquals("false", p.getVariableMetadata("SU", "SUNCF").get(EXT), "NCF alone");
    }

    // ------------------------------------------------------------------
    // Row 25: ADaM --SEV (AESEV + SEVRS, independent; review M4 (a))
    // ------------------------------------------------------------------


    /**
     * The library view's {@code OCCDS.--SEV} column ({@code columnToMap}): the first declared
     * product's structures are the library tables (plan section 2.2), so this is the answer a TIG
     * ADaM run and an OCCDS-first ADaM run read.
     */
    private static Map<String, String> adamSev(List<String> aProducts, String aSdtmCt)
    {
        MetadataProvider p = factory()
                .forAdam("adamig", "1-3", aProducts, List.of(ADAMCT_2025), List.of(aSdtmCt))
                .orElseThrow();
        Map<String, String> r = p.getVariableMetadata("OCCDS", "--SEV");
        assertNotNull(r.get("codelist"), "precondition: the read reaches --SEV's codelist: " + r);
        return r;
    }


    @Test
    void row25_adamSev_extensibleThroughSevrs_aesevAloneBeforeSevrs()
    {
        for (List<String> products : List.of(List.of("standards/tig/1-0/adam"),
                List.of("standards/adam/adam-occds-1-1", "standards/adam/adamig-1-3")))
        {
            Map<String, String> both = adamSev(products, SDTMCT_2025);
            assertEquals("AESEV", both.get("codelist"), products + " " + both);
            assertEquals("true", both.get(EXT), products + ": AESEV + SEVRS, independent");
            Map<String, String> aesevOnly = adamSev(products, SDTMCT_2019_09);
            assertEquals("false", aesevOnly.get(EXT), products + ": AESEV alone, today's answer");
        }
    }

    // ------------------------------------------------------------------
    // The measured rosters (P0, from the seeded store; the members as the library serves them)
    // ------------------------------------------------------------------

    private static final List<String> CDASH_21_ROSTER = List.of("CM.CMDOSU=[UNIT, CMDOSU]",
            "CM.CMDOSFRM=[FRM, CMDOSFRM]", "CM.CMDOSFRQ=[FREQ, CMDOSFRQ]",
            "CM.CMROUTE=[ROUTE, CMROUTE]", "EC.ECDOSFRM=[FRM, EXDOSFRM]",
            "EC.ECDOSU=[UNIT, EXDOSU]", "EC.ECDOSFRQ=[FREQ, EXDOSFRQ]",
            "EC.ECROUTE=[ROUTE, EXROUTE]", "EC.ECFLRTU=[UNIT, EXFLRTU]",
            "EX.EXDOSFRM=[FRM, EXDOSFRM]", "EX.EXROUTE=[ROUTE, EXROUTE]",
            "EX.EXVAMTU=[UNIT, EXVOLTU]", "EX.EXFLRTU=[UNIT, EXFLRTU]", "SU.SUNCF=[NCF, SUNCF]",
            "DA.DAORRESU=[UNIT, DAORRESU]", "RS.RSCAT=[CCCAT, ONCRSCAT]",
            "VS.VSPOS=[POSITION, VSPOS]");

    private static final List<String> CDASH_22_ROSTER = List.of("AG.AGDOSU=[UNIT, CMDOSU]",
            "AG.AGDOSFRM=[FRM, CMDOSFRM]", "AG.AGDOSFRQ=[FREQ, CMDOSFRQ]",
            "AG.AGROUTE=[ROUTE, CMROUTE]", "CM.CMDOSU=[UNIT, CMDOSU]",
            "CM.CMDOSFRM=[FRM, CMDOSFRM]", "CM.CMDOSFRQ=[FREQ, CMDOSFRQ]",
            "CM.CMROUTE=[ROUTE, CMROUTE]", "EC.ECDOSFRM=[FRM, EXDOSFRM]",
            "EC.ECDOSU=[UNIT, EXDOSU]", "EC.ECDOSFRQ=[FREQ, EXDOSFRQ]",
            "EC.ECROUTE=[ROUTE, EXROUTE]", "EC.ECFLRTU=[UNIT, EXFLRTU]",
            "EX.EXDOSFRM=[FRM, EXDOSFRM]", "EX.EXROUTE=[ROUTE, EXROUTE]",
            "EX.EXVAMTU=[UNIT, EXVOLTU]", "EX.EXFLRTU=[UNIT, EXFLRTU]", "ML.MLDOSU=[UNIT, CMDOSU]",
            "SU.SUNCF=[NCF, SUNCF]", "DA.DAORRESU=[UNIT, DAORRESU]", "RS.RSCAT=[CCCAT, ONCRSCAT]",
            "VS.VSPOS=[POSITION, VSPOS]");

    private static final List<String> CDASH_23_ROSTER = List.of("AG.AGDOSU=[UNIT, CMDOSU]",
            "AG.AGDOSFRM=[FRM, CMDOSFRM]", "AG.AGDOSFRQ=[FREQ, CMDOSFRQ]",
            "AG.AGROUTE=[ROUTE, CMROUTE]", "CM.CMDOSU=[UNIT, CMDOSU]",
            "CM.CMDOSFRM=[FRM, CMDOSFRM]", "CM.CMDOSFRQ=[FREQ, CMDOSFRQ]",
            "CM.CMROUTE=[ROUTE, CMROUTE]", "EC.ECDOSFRM=[FRM, EXDOSFRM]",
            "EC.ECDOSU=[UNIT, EXDOSU]", "EC.ECDOSFRQ=[FREQ, EXDOSFRQ]",
            "EC.ECROUTE=[ROUTE, EXROUTE]", "EC.ECCINTDU=[UNIT, EXINTPU]",
            "EC.ECFLRTU=[UNIT, EXFLRTU]", "EX.EXDOSFRM=[FRM, EXDOSFRM]",
            "EX.EXROUTE=[ROUTE, EXROUTE]", "EX.EXCINTDU=[UNIT, EXINTPU]",
            "EX.EXVAMTU=[UNIT, EXVOLTU]", "EX.EXFLRTU=[UNIT, EXFLRTU]", "ML.MLDOSU=[UNIT, CMDOSU]",
            "SU.SUNCF=[NCF, SUNCF]", "DA.DAORRESU=[UNIT, DAORRESU]", "RS.RSCAT=[CCCAT, ONCRSCAT]",
            "VS.VSPOS=[POSITION, VSPOS]");

    private static final List<String> SDTMIG_33_ROSTER = List.of("DS.DSDECOD=[PROTMLST, NCOMPLT]",
            "EG.EGTESTCD=[EGTESTCD, HETESTCD]", "EG.EGTEST=[EGTEST, HETEST]",
            "EG.EGSTRESC=[HESTRESC, EGSTRESC]",
            "PP.PPORRESU=[PKUNIT, PKUDUG, PKUWKG, PKUDMG, PKUWG]",
            "PP.PPSTRESU=[PKUNIT, PKUDUG, PKUWKG, PKUDMG, PKUWG]", "RS.RSCAT=[CCCAT, ONCRSCAT]");

    private static final List<String> SDTMIG_34_ROSTER = List.of(
            "DS.DSDECOD=[NCOMPLT, PROTMLST, OTHEVENT]", "BS.BSSPEC=[SPECTYPE, GENSMP]",
            "EG.EGTESTCD=[EGTESTCD, HETESTCD]", "EG.EGTEST=[EGTEST, HETEST]",
            "EG.EGSTRESC=[EGSTRESC, HESTRESC, NORMABNM]", "IS.ISBDAGNT=[MICROORG, ISBDAGT]",
            "PP.PPORRESU=[PKUNIT, PKUWG, PKUWKG, PKUDMG, PKUDUG]",
            "PP.PPSTRESU=[PKUNIT, PKUWG, PKUWKG, PKUDMG, PKUDUG]", "RS.RSCAT=[ONCRSCAT, CCCAT]",
            "RELSPEC.SPEC=[SPECTYPE, GENSMP]");
}
