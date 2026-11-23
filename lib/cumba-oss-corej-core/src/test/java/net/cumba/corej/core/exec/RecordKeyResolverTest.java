package net.cumba.corej.core.exec;

import static net.cumba.corej.core.exec.ExecCalls.oneArgumentPrefix;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import net.cumba.corej.core.exec.RecordKeyResolver.KeySource;
import net.cumba.corej.core.exec.RecordKeyResolver.RowKeySpec;
import net.cumba.corej.core.metadata.CustomDomainWalkFixture;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.IColumnMetadata;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.testkit.LoggerCapture;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.TestMetadataFixtures;
import net.cumba.datatable.values.DataValueType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Tests for {@link RecordKeyResolver} — the EC-40 record-key tiers, the always-append /
 * always-subtract rules, and the per-row read.
 */
class RecordKeyResolverTest
{

    private static final DatasetResolver NO_RESOLVER = _ -> null;

    private static final String FALLBACK_PROPERTY = LibraryAnswerability.DEGRADED_DEFINE_FALLBACK_PROPERTY;

    /** The key column names in order (the record's own accessor for this was test-only). */
    private static List<String> names(RowKeySpec spec)
    {
        return spec.columns().stream().map(RecordKeyResolver.KeyColumn::name).toList();
    }


    /** A Library provider whose legacy path serves the given variable attribute maps. */
    private static MetadataProvider legacyLibrary(List<Map<String, String>> aVars)
    {
        MetadataProvider p = mock(MetadataProvider.class);
        // null from the detailed resolver => the legacy getDomainVariables fallback path.
        lenient().when(p.getStandardVariablesDetailed(any(), any())).thenReturn(null);
        lenient().when(p.getDomainVariables(anyString())).thenReturn(aVars);
        return p;
    }


    private static MetadataProvider defineWithKeys(String aDataset, List<String> aKeys)
    {
        MetadataProvider p = mock(MetadataProvider.class);
        lenient().when(p.getKeyVariables(anyString())).thenReturn(List.of());
        lenient().when(p.getKeyVariables(aDataset)).thenReturn(aKeys);
        return p;
    }


    /**
     * CJ-2 W4 (LOG), D7: the key is emitted however wide, but never silently — one INFO record
     * naming the rule ({@code ?} without one), the tier, the dataset and the key columns.
     */
    @Test
    void aResolvedKeyIsLoggedWithItsRuleTierDatasetAndColumns()
    {
        IDataTable table = MockTable.of().col("USUBJID", "S1").col("VISITNUM", "1")
                .col("LBTESTCD", "GLUC").col("LBSEQ", "3").name("LB").build();
        MetadataProvider define = defineWithKeys("LB", List.of("USUBJID", "LBTESTCD", "VISITNUM"));
        for (String ruleId : java.util.Arrays.asList("R1", null))
        {
            try (LoggerCapture log = LoggerCapture.attach(RecordKeyResolver.class.getName()))
            {
                RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "LB",
                        FindingKeyMode.DEFINE, define, null, NO_RESOLVER, ruleId);
                List<LogRecord> records = log.records();
                assertEquals(1, records.size(), () -> String.valueOf(log.messages()));
                assertEquals(Level.INFO, records.get(0).getLevel());
                assertEquals(
                        java.util.Arrays.asList(ruleId == null ? "?" : ruleId, KeySource.DEFINE_KEY,
                                "LB", List.of("LBTESTCD", "VISITNUM")),
                        java.util.Arrays.asList(records.get(0).getParameters()));
            }
        }
    }


    @Test
    void offMode_resolvesNothingAtAll()
    {
        IDataTable table = MockTable.of().col("USUBJID", "S1").col("AESEQ", "1").col("AESPID", "X")
                .name("AE").build();
        MetadataProvider define = defineWithKeys("AE", List.of("USUBJID", "AESEQ", "AESPID"));

        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "AE",
                FindingKeyMode.OFF, define, null, NO_RESOLVER, "R1");

        assertSame(RowKeySpec.NONE, spec);
        assertTrue(spec.isEmpty());
        assertEquals(KeySource.NONE, spec.source());
    }


    @Test
    void defineKeyTier_usesSponsorKeyIntersectedWithColumns()
    {
        IDataTable table = MockTable.of().col("USUBJID", "S1").col("VISITNUM", "1")
                .col("LBTESTCD", "GLUC").col("LBSEQ", "3").name("LB").build();
        // The sponsor declares a key that includes a variable the data does not carry (LBCAT).
        MetadataProvider define = defineWithKeys("LB",
                List.of("USUBJID", "LBTESTCD", "VISITNUM", "LBCAT"));

        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "LB",
                FindingKeyMode.DEFINE, define, null, NO_RESOLVER, "R1");

        assertEquals(KeySource.DEFINE_KEY, spec.source());
        // KeySequence order preserved; USUBJID subtracted (carried on its own field); LBCAT
        // dropped because the dataset has no such column.
        assertEquals(List.of("LBTESTCD", "VISITNUM"), names(spec));
    }


    @Test
    void defineKeyTier_fallsBackToTheCdiscDomainCodeForASplitDataset()
    {
        // Split dataset: member name LBHE, DOMAIN=LB. The sponsor declares the key under LB.
        IDataTable table = MockTable.of().col("DOMAIN", "LB").col("USUBJID", "S1")
                .col("LBTESTCD", "GLUC").col("LBSEQ", "1").name("LBHE").build();
        MetadataProvider define = defineWithKeys("LB", List.of("USUBJID", "LBTESTCD"));

        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "LBHE",
                FindingKeyMode.DEFINE, define, null, NO_RESOLVER, "R1");

        assertEquals(KeySource.DEFINE_KEY, spec.source());
        assertEquals(List.of("LBTESTCD"), names(spec));
    }


    @Test
    void structuralTier_suppDatasetKeyedByRdomainIdvarIdvarvalQnam()
    {
        // The case the whole tier exists for: SUPP-- has no sequence variable, so before EC-40
        // such a finding was located by USUBJID alone.
        IDataTable table = MockTable.of().col("STUDYID", "S").col("RDOMAIN", "AE")
                .col("USUBJID", "S1").col("IDVAR", "AESEQ").col("IDVARVAL", "3")
                .col("QNAM", "AESOSP").col("QVAL", "Y").name("SUPPAE").build();

        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "SUPPAE",
                FindingKeyMode.DEFINE, null, null, NO_RESOLVER, "R1");

        assertEquals(KeySource.STRUCTURAL, spec.source());
        assertEquals(List.of("RDOMAIN", "IDVAR", "IDVARVAL", "QNAM"), names(spec));
    }


    @Test
    void structuralTier_relrecKeyedByRelid()
    {
        IDataTable table = MockTable.of().col("RDOMAIN", "AE").col("USUBJID", "S1")
                .col("IDVAR", "AESEQ").col("IDVARVAL", "3").col("RELID", "R01").name("RELREC")
                .build();

        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "RELREC",
                FindingKeyMode.DEFINE, null, null, NO_RESOLVER, "R1");

        assertEquals(KeySource.STRUCTURAL, spec.source());
        assertEquals(List.of("RDOMAIN", "IDVAR", "IDVARVAL", "RELID"), names(spec));
    }


    @Test
    void structuralTier_commentsDataset()
    {
        IDataTable table = MockTable.of().col("DOMAIN", "CO").col("RDOMAIN", "AE")
                .col("USUBJID", "S1").col("IDVAR", "AESEQ").col("IDVARVAL", "3").col("COSEQ", "1")
                .name("CO").build();

        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "CO",
                FindingKeyMode.DEFINE, null, null, NO_RESOLVER, "R1");

        assertEquals(KeySource.STRUCTURAL, spec.source());
        // COSEQ is the dataset's own sequence variable and is carried on the Violation's seq
        // field, so it must not be repeated in the key.
        assertEquals(List.of("RDOMAIN", "IDVAR", "IDVARVAL"), names(spec));
    }


    @Test
    void naturalTier_addsTopicAndNaturalKeyRolesInFullMode()
    {
        IDataTable table = MockTable.of().col("STUDYID", "S").col("USUBJID", "S1")
                .col("LBTESTCD", "GLUC").col("VISITNUM", "1").col("LBSPEC", "BLOOD")
                .col("LBMETHOD", "M").col("LBSCAT", "C").col("LBSEQ", "1").name("LB").build();
        MetadataProvider library = legacyLibrary(
                List.of(Map.of("name", "USUBJID", "role", "Identifier"),
                        Map.of("name", "LBTESTCD", "role", "Topic"),
                        Map.of("name", "VISITNUM", "role", "Timing"),
                        Map.of("name", "LBSPEC", "role", "Grouping Qualifier"),
                        Map.of("name", "LBMETHOD", "role", "Record Qualifier"),
                        Map.of("name", "--SCAT", "role", "Variable Qualifier")));

        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "LB",
                FindingKeyMode.FULL, null, library, NO_RESOLVER, "R1");

        assertEquals(KeySource.NATURAL, spec.source());
        // Topic is included (unlike natural_key_variables, whose consuming rule adds --TESTCD
        // itself); Identifier USUBJID is not; the `--` wildcard resolves to the LB prefix.
        assertEquals(List.of("LBTESTCD", "VISITNUM", "LBSPEC", "LBMETHOD", "LBSCAT"), names(spec));
    }


    @Test
    void naturalTier_resolvesForASponsorDomainOverTheIgView()
    {
        // PLAN-custom-domain-model-walk §1: the NATURAL tier reads the same walk (algorithm B via
        // StandardVariableSelector) as natural_key_variables. Over the IG product's own table view
        // — the production provider — a sponsor Findings domain resolved [] there, so its key was
        // only the always-appended columns. It now walks the scope class.
        IDataTable xx = MockTable.of().name("XX").col("STUDYID", "S").col("DOMAIN", "XX")
                .col("USUBJID", "U1").col("XXSEQ", "1").col("XXTESTCD", "T").col("XXCAT", "C")
                .col("XXORRES", "1").col("VISITNUM", "1").col("XXDTC", "2020").build();
        MetadataProvider library = CustomDomainWalkFixture.igViewProvider();

        RowKeySpec spec = RecordKeyResolver.resolve(xx, oneArgumentPrefix(xx), "XX",
                FindingKeyMode.FULL, null, library, NO_RESOLVER, "R1");

        assertEquals(KeySource.NATURAL, spec.source());
        assertEquals(List.of("XXTESTCD", "XXCAT", "XXORRES", "VISITNUM", "XXDTC"), names(spec));
        // One definition of the natural-key set: the key is the topic plus exactly what the
        // natural_key_variables operation answers on the same dataset.
        List<Object> expected = new ArrayList<>();
        expected.add("XXTESTCD");
        expected.addAll((List<?>) java.util.Objects.requireNonNull(LibraryLists.naturalKeyVariables(
                net.cumba.corej.core.expr.eval.EvalRun.fullRange(EvaluationContext.builder()
                        .table(xx).libraryProvider(library).datasetResolver(NO_RESOLVER).build()),
                List.of()).value(0).present()));
        assertEquals(expected, names(spec));
    }


    @Test
    void naturalTier_isNotReachedInDefineMode()
    {
        IDataTable table = MockTable.of().col("USUBJID", "S1").col("LBTESTCD", "GLUC")
                .col("VISITNUM", "1").col("LBSEQ", "1").name("LB").build();
        MetadataProvider library = legacyLibrary(
                List.of(Map.of("name", "LBTESTCD", "role", "Topic"),
                        Map.of("name", "VISITNUM", "role", "Timing")));

        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "LB",
                FindingKeyMode.DEFINE, null, library, NO_RESOLVER, "R1");

        assertSame(RowKeySpec.NONE, spec);
    }


    @Test
    void naturalTier_isNotReachedWithoutALibraryProvider()
    {
        IDataTable table = MockTable.of().col("USUBJID", "S1").col("LBTESTCD", "GLUC")
                .col("LBSEQ", "1").name("LB").build();

        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "LB",
                FindingKeyMode.FULL, null, null, NO_RESOLVER, "R1");

        assertSame(RowKeySpec.NONE, spec);
    }


    /**
     * {@code PLAN-bugfix-finding-keys-null-role} T1 (FK-2): a library row without a {@code role} —
     * every ADaM row the store serves — or with a blank one is simply not part of the natural key.
     * It threw a {@code NullPointerException} from {@code Set.contains(null)}, which ended the
     * firing rule as an ERROR and dropped every finding it had.
     */
    @Test
    void naturalTier_skipsALibraryRowWithoutARole()
    {
        IDataTable table = MockTable.of().col("USUBJID", "S1").col("AETERM", "HEADACHE")
                .col("AESTDTC", "2020-01-01").col("AEDECOD", "Headache").col("AESEQ", "1")
                .name("AE").build();
        MetadataProvider library = new VariableRowsLibrary(
                List.of(Map.of("name", "AETERM", "role", "Topic"), Map.of("name", "AESTDTC"),
                        Map.of("name", "AEDECOD", "role", " ")));

        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "AE",
                FindingKeyMode.FULL, null, library, NO_RESOLVER, "R1");

        assertEquals(KeySource.NATURAL, spec.source());
        assertEquals(List.of("AETERM"), names(spec));
    }


    /**
     * A study library whose {@code LB} columns carry SDTM roles — what a Define-XML declares, and
     * what a degraded provider's {@code getDomainVariables} fallback answers from.
     */
    private static IMetadataLibrary studyWithRoles(boolean aDefineBacked)
    {
        TestMetadataFixtures.LibBuilder lib = TestMetadataFixtures.lib("study");
        if (aDefineBacked)
        {
            lib.meta(IMetadataLibrary.META_KEY_DEFINE_VERSION, "2.1.0");
        }
        return lib.table(
                TestMetadataFixtures.table("LB").column(roleColumn("USUBJID", 0, "Identifier"))
                        .column(roleColumn("LBTESTCD", 1, "Topic"))
                        .column(roleColumn("VISITNUM", 2, "Timing"))
                        .column(roleColumn("LBSEQ", 3, "Identifier")).build())
                .build();
    }


    private static IColumnMetadata roleColumn(String aName, int aIndex, String aRole)
    {
        return TestMetadataFixtures.column(aName, aIndex, DataValueType.STRING).role(aRole).build();
    }


    private static IDataTable lbTable()
    {
        return MockTable.of().col("USUBJID", "S1").col("LBTESTCD", "GLUC").col("VISITNUM", "1")
                .col("LBSEQ", "1").name("LB").build();
    }


    private static MetadataProvider degradedOver(IMetadataLibrary aStudy)
    {
        return MetadataLibraryProvider.degraded(aStudy, new IOException("no store"),
                LibraryAnswerability.NO_STORE_CONFIGURED);
    }


    /**
     * {@code PLAN-bugfix-finding-keys-null-role} T2 (FK-1): a run without a metadata store has a
     * non-null but DEGRADED provider, which answered the NATURAL tier from the study's own column
     * metadata — a "natural key resolved from the CDISC Library" that the Library never served. The
     * tier now fires only when the library is answerable, the test every list function uses.
     */
    @Test
    void naturalTier_isNotReachedThroughADegradedProvider()
    {
        String previous = System.getProperty(FALLBACK_PROPERTY);
        System.clearProperty(FALLBACK_PROPERTY);
        try
        {
            RowKeySpec spec = RecordKeyResolver.resolve(lbTable(), oneArgumentPrefix(lbTable()),
                    "LB", FindingKeyMode.FULL, null, degradedOver(studyWithRoles(true)),
                    NO_RESOLVER, "R1");

            assertNotEquals(KeySource.NATURAL, spec.source());
            assertSame(RowKeySpec.NONE, spec);
        }
        finally
        {
            restoreFallbackProperty(previous);
        }
    }


    /**
     * {@code PLAN-bugfix-finding-keys-null-role} T2b (FK-1, §3a L1): under the
     * {@code corej.degradedDefineFallback} opt-in a degraded provider over a Define-XML IS
     * answerable — the list functions answer from the Define then, and so does the NATURAL tier,
     * from the Define's own roles. A data-derived study stays unanswerable under the opt-in.
     */
    @Test
    void naturalTier_answersFromTheDefineUnderTheDegradedDefineFallback()
    {
        String previous = System.getProperty(FALLBACK_PROPERTY);
        System.setProperty(FALLBACK_PROPERTY, "true");
        try
        {
            RowKeySpec spec = RecordKeyResolver.resolve(lbTable(), oneArgumentPrefix(lbTable()),
                    "LB", FindingKeyMode.FULL, null, degradedOver(studyWithRoles(true)),
                    NO_RESOLVER, "R1");

            assertEquals(KeySource.NATURAL, spec.source());
            assertEquals(List.of("LBTESTCD", "VISITNUM"), names(spec));

            assertSame(RowKeySpec.NONE,
                    RecordKeyResolver.resolve(lbTable(), oneArgumentPrefix(lbTable()), "LB",
                            FindingKeyMode.FULL, null, degradedOver(studyWithRoles(false)),
                            NO_RESOLVER, "R1"));
        }
        finally
        {
            restoreFallbackProperty(previous);
        }
    }


    /**
     * Restores the process-wide {@code corej.degradedDefineFallback} property (set by several other
     * test classes too), so no test here leaks its setting into the next.
     */
    private static void restoreFallbackProperty(@Nullable String aPrevious)
    {
        if (aPrevious == null)
        {
            System.clearProperty(FALLBACK_PROPERTY);
        }
        else
        {
            System.setProperty(FALLBACK_PROPERTY, aPrevious);
        }
    }


    @Test
    void alwaysAppend_addsSpidAndRefidOnTopOfTheWinningTier()
    {
        IDataTable table = MockTable.of().col("USUBJID", "S1").col("LBTESTCD", "GLUC")
                .col("LBSPID", "SP1").col("LBREFID", "RF1").col("LBSEQ", "1").name("LB").build();
        MetadataProvider define = defineWithKeys("LB", List.of("USUBJID", "LBTESTCD"));

        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "LB",
                FindingKeyMode.DEFINE, define, null, NO_RESOLVER, "R1");

        assertEquals(KeySource.DEFINE_KEY, spec.source());
        // The `--`-prefixed sponsor identifiers resolve against the LB prefix and land after the
        // tier's own columns.
        assertEquals(List.of("LBTESTCD", "LBSPID", "LBREFID"), names(spec));
    }


    @Test
    void alwaysAppend_keepsPoolIdForPooledSendDataWhereUsubjidIsBlank()
    {
        // Pooled SEND: USUBJID is blank and POOLID carries subject identity, so POOLID has to
        // survive regardless of which tier won.
        IDataTable table = MockTable.of().col("USUBJID", "").col("POOLID", "P1")
                .col("LBTESTCD", "GLUC").col("LBSEQ", "1").name("LB").build();
        MetadataProvider define = defineWithKeys("LB", List.of("LBTESTCD"));

        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "LB",
                FindingKeyMode.DEFINE, define, null, NO_RESOLVER, "R1");

        assertEquals(List.of("LBTESTCD", "POOLID"), names(spec));
    }


    @Test
    void usubjidAndTheDomainSequenceAreNeverPartOfTheKey()
    {
        IDataTable table = MockTable.of().col("USUBJID", "S1").col("AESEQ", "1").col("AETERM", "X")
                .name("AE").build();
        // A sponsor key consisting only of the two columns the engine already carries.
        MetadataProvider define = defineWithKeys("AE", List.of("USUBJID", "AESEQ"));

        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "AE",
                FindingKeyMode.DEFINE, define, null, NO_RESOLVER, "R1");

        // Everything subtracted => nothing left to add beyond USUBJID/SEQ.
        assertSame(RowKeySpec.NONE, spec);
    }


    @Test
    void aseqIsSubtractedOnAnAdamDataset()
    {
        // ADaM: the sequence variable is ASEQ, not <DOMAIN>SEQ (EC-37 D5b).
        IDataTable table = MockTable.of().col("USUBJID", "S1").col("ASEQ", "1")
                .col("PARAMCD", "GLUC").col("AVISITN", "1").name("ADLB").build();
        MetadataProvider define = defineWithKeys("ADLB",
                List.of("USUBJID", "PARAMCD", "AVISITN", "ASEQ"));

        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "ADLB",
                FindingKeyMode.DEFINE, define, null, NO_RESOLVER, "R1");

        assertEquals(List.of("PARAMCD", "AVISITN"), names(spec));
        assertFalse(names(spec).contains("ASEQ"));
    }


    @Test
    void noProvidersAtAll_resolvesNone()
    {
        IDataTable table = MockTable.of().col("USUBJID", "S1").col("AESEQ", "1").col("AETERM", "X")
                .name("AE").build();

        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "AE",
                FindingKeyMode.FULL, null, null, NO_RESOLVER, "R1");

        assertSame(RowKeySpec.NONE, spec);
    }


    @Test
    void nullTable_resolvesNone()
    {
        assertSame(RowKeySpec.NONE, RecordKeyResolver.resolve(null, oneArgumentPrefix(null), "AE",
                FindingKeyMode.FULL, null, null, NO_RESOLVER, "R1"));
    }


    @Test
    void readRowKeys_readsTheResolvedColumnsAndPrintsAMissingCellsMarker()
    {
        IDataTable table = MockTable.of().col("RDOMAIN", "AE", "AE").col("USUBJID", "S1", "S2")
                .col("IDVAR", "AESEQ", null).col("IDVARVAL", "3", "4").col("QNAM", "Q1", "Q2")
                .name("SUPPAE").build();
        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "SUPPAE",
                FindingKeyMode.DEFINE, null, null, NO_RESOLVER, "R1");

        assertEquals(Map.of("RDOMAIN", "AE", "IDVAR", "AESEQ", "IDVARVAL", "3", "QNAM", "Q1"),
                RecordKeyResolver.readRowKeys(table, spec, 0));
        // A missing cell prints its marker, exactly as readRowIdentity handles USUBJID / SEQ
        // (PLAN-member-set-identity-hardening review round 1, R1). It read "" until 2026-09-26.
        Map<String, String> row1 = RecordKeyResolver.readRowKeys(table, spec, 1);
        assertEquals(".", row1.get("IDVAR"));
        assertEquals("4", row1.get("IDVARVAL"));
    }


    @Test
    void readRowKeys_emptySpecOrNegativeRowYieldsAnEmptyMap()
    {
        IDataTable table = MockTable.of().col("USUBJID", "S1").name("AE").build();

        assertTrue(RecordKeyResolver.readRowKeys(table, RowKeySpec.NONE, 0).isEmpty());

        MetadataProvider define = defineWithKeys("AE", List.of("USUBJID"));
        RowKeySpec none = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "AE",
                FindingKeyMode.DEFINE, define, null, NO_RESOLVER, "R1");
        assertTrue(RecordKeyResolver.readRowKeys(table, none, -1).isEmpty());
    }


    @Test
    void alwaysAppendOnly_isLabelledSponsorIdNotNone()
    {
        // Review finding #1: no tier fires (no Define, not a structural shape, DEFINE mode blocks
        // NATURAL) but --SPID resolves. The key must not claim the "nothing resolved" source.
        IDataTable table = MockTable.of().col("USUBJID", "S1").col("AESEQ", "1")
                .col("AESPID", "SP1").col("AETERM", "X").name("AE").build();

        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "AE",
                FindingKeyMode.DEFINE, null, null, NO_RESOLVER, "R1");

        assertEquals(List.of("AESPID"), names(spec));
        assertEquals(KeySource.SPONSOR_ID, spec.source());
    }


    @Test
    void constantColumnsAreNeverPartOfTheKey()
    {
        // Review finding #6: a Define key conventionally starts with STUDYID. STUDYID and DOMAIN
        // are constant within a data set, so keeping them would emit an "authoritative"
        // DEFINE_KEY whose every value is identical on every row.
        IDataTable table = MockTable.of().col("STUDYID", "S").col("DOMAIN", "AE")
                .col("USUBJID", "S1").col("AESEQ", "1").col("AETERM", "X").name("AE").build();
        MetadataProvider define = defineWithKeys("AE", List.of("STUDYID", "USUBJID", "AESEQ"));

        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "AE",
                FindingKeyMode.DEFINE, define, null, NO_RESOLVER, "R1");

        // Everything in the declared key is either constant or already carried => no key at all.
        assertSame(RowKeySpec.NONE, spec);
    }


    @Test
    void columnMatchingFollowsTheTablesCaseSensitivitySetting()
    {
        // Review finding #3: DataTableMeta.getColumnIndex is case-insensitive by default, which is
        // how RuleRunner.readRowIdentity finds the sequence column. If the key used a
        // case-sensitive name set instead, the always-subtract would miss and the sequence value
        // would be emitted twice — once as SEQ, once inside the key.
        IDataTable table = MockTable.of().col("usubjid", "S1").col("aeseq", "1")
                .col("aespid", "SP1").col("aeterm", "X").name("AE").caseInsensitiveColumnNames()
                .build();
        MetadataProvider define = defineWithKeys("AE", List.of("USUBJID", "AESEQ", "AETERM"));

        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "AE",
                FindingKeyMode.DEFINE, define, null, NO_RESOLVER, "R1");

        // USUBJID and AESEQ subtracted despite the case difference; names come back in the data
        // set's own spelling so the per-row read resolves.
        assertEquals(List.of("aeterm", "aespid"), names(spec));
        assertFalse(names(spec).contains("aeseq"));
        assertEquals(Map.of("aeterm", "X", "aespid", "SP1"),
                RecordKeyResolver.readRowKeys(table, spec, 0));
    }


    @Test
    void keyOrderIsStableAndDeduplicated()
    {
        IDataTable table = MockTable.of().col("USUBJID", "S1").col("LBTESTCD", "GLUC")
                .col("LBSPID", "SP").col("LBSEQ", "1").name("LB").build();
        MetadataProvider define = mock(MetadataProvider.class);
        // A sponsor key that repeats a column and already contains the always-append LBSPID.
        when(define.getKeyVariables("LB")).thenReturn(List.of("LBTESTCD", "LBSPID", "LBTESTCD"));

        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "LB",
                FindingKeyMode.DEFINE, define, null, NO_RESOLVER, "R1");

        assertEquals(List.of("LBTESTCD", "LBSPID"), names(spec));
    }

    // ---- CJ-2 W5 ----


    /**
     * CJ-2 W5 (BOOLRET): the NATURAL tier keeps Topic and the natural-key roles only — an
     * Identifier the dataset carries ({@code LBGRPID}) is no part of the natural key.
     */
    @Test
    void naturalTier_leavesOutAnIdentifierRole()
    {
        IDataTable table = RealTables.of("LB").str("USUBJID", "S1").str("LBGRPID", "G1")
                .str("LBTESTCD", "GLUC").str("VISITNUM", "1").str("LBSEQ", "1").build();
        MetadataProvider library = new StubMetadataProvider()
                .variable("LB", Map.of("name", "LBGRPID", "role", "Identifier"))
                .variable("LB", Map.of("name", "LBTESTCD", "role", "Topic"))
                .variable("LB", Map.of("name", "VISITNUM", "role", "Timing"));

        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "LB",
                FindingKeyMode.FULL, null, library, NO_RESOLVER, "R1");

        assertEquals(KeySource.NATURAL, spec.source());
        assertEquals(List.of("LBTESTCD", "VISITNUM"), names(spec));
    }


    /** CJ-2 W5 (RETVAL): a table with no columns resolves no key. */
    @Test
    void aTableWithoutColumns_resolvesNone()
    {
        IDataTable empty = RealTables.of("AE").build();
        assertSame(RowKeySpec.NONE,
                RecordKeyResolver.resolve(empty, oneArgumentPrefix(empty), "AE",
                        FindingKeyMode.FULL, defineWithKeys("AE", List.of("USUBJID")), null,
                        NO_RESOLVER, "R1"));
    }


    /**
     * CJ-2 W5 (BOOLRET / EQ): a read record key answers {@code containsKey} for its own keys only —
     * a name it does not carry is unpopulated — and compares by its rendered entries: the same
     * entries are equal (hash included), a differing value is not.
     */
    @Test
    void aReadRecordKeyIsTheMapOfItsRenderedEntries()
    {
        IDataTable table = RealTables.of("SUPPAE").str("RDOMAIN", "AE", "AE", "AE")
                .str("IDVAR", "AESEQ", "AESEQ", "AESEQ").str("IDVARVAL", "3", "4", "3")
                .str("QNAM", "Q1", "Q1", "Q1").build();
        RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "SUPPAE",
                FindingKeyMode.DEFINE, null, null, NO_RESOLVER, "R1");
        Map<String, String> row0 = RecordKeyResolver.readRowKeys(table, spec, 0);
        Map<String, String> row1 = RecordKeyResolver.readRowKeys(table, spec, 1);
        Map<String, String> row2 = RecordKeyResolver.readRowKeys(table, spec, 2);

        assertTrue(row0.containsKey("IDVARVAL"));
        assertFalse(row0.containsKey("USUBJID"), "not a key of this spec");
        assertFalse(RecordKeyResolver.isUnpopulated(row0, "IDVARVAL"));
        assertTrue(RecordKeyResolver.isUnpopulated(row0, "USUBJID"),
                "a name the key does not carry is unpopulated");

        assertEquals(row0, row2);
        assertEquals(row0.hashCode(), row2.hashCode());
        assertEquals(Map.of("RDOMAIN", "AE", "IDVAR", "AESEQ", "IDVARVAL", "3", "QNAM", "Q1"), row0,
                "equal to any map of the same entries");
        assertNotEquals(row0, row1, "IDVARVAL 3 against 4");
        assertNotEquals(row1, row0);
    }

    // ------------------------------------------------------------------ CJ-2 W6


    /**
     * CJ-2 W6 (LOGIC, {@code structuralKey}): a dataset that merely carries the pointer columns is
     * not keyed structurally — only {@code SUPP--} / {@code SQ--}, {@code RELREC} and {@code CO}
     * are; and a {@code CO} dataset is recognised by its {@code DOMAIN} as well as by its name.
     */
    @Test
    void structuralTier_isDecidedByTheDatasetNotByItsPointerColumns()
    {
        IDataTable sponsor = MockTable.of().col("DOMAIN", "XR").col("RDOMAIN", "AE")
                .col("IDVAR", "AESEQ").col("IDVARVAL", "3").name("XR").build();
        RowKeySpec none = RecordKeyResolver.resolve(sponsor, oneArgumentPrefix(sponsor), "XR",
                FindingKeyMode.DEFINE, null, null, NO_RESOLVER, "R1");
        assertEquals(KeySource.NONE, none.source());
        assertEquals(List.of(), names(none));
        IDataTable renamed = MockTable.of().col("DOMAIN", "CO").col("RDOMAIN", "AE")
                .col("IDVAR", "AESEQ").col("IDVARVAL", "3").name("COX").build();
        RowKeySpec co = RecordKeyResolver.resolve(renamed, oneArgumentPrefix(renamed), "CO",
                FindingKeyMode.DEFINE, null, null, NO_RESOLVER, "R1");
        assertEquals(KeySource.STRUCTURAL, co.source());
        assertEquals(List.of("RDOMAIN", "IDVAR", "IDVARVAL"), names(co));
    }


    /**
     * CJ-2 W6 (NULL, {@code structuralKey}): a table with no name, or an empty one, is classified
     * by its {@code DOMAIN} — never by the missing name.
     */
    @Test
    void structuralTier_aNamelessTableIsClassifiedByItsDomain()
    {
        for (String name : new String[]
        {
                null, ""
        })
        {
            MockTable t = MockTable.of().col("DOMAIN", "CO").col("RDOMAIN", "AE")
                    .col("IDVAR", "AESEQ").col("IDVARVAL", "3");
            IDataTable table = (name == null ? t : t.name(name)).build();
            RowKeySpec spec = RecordKeyResolver.resolve(table, oneArgumentPrefix(table), "CO",
                    FindingKeyMode.DEFINE, null, null, NO_RESOLVER, "R1");
            assertEquals(KeySource.STRUCTURAL, spec.source(), String.valueOf(name));
            assertEquals(List.of("RDOMAIN", "IDVAR", "IDVARVAL"), names(spec));
        }
    }


    /**
     * CJ-2 W6 (NULL, {@code resolve}): the NATURAL tier hands the run's resolver to the Library
     * provider (a class-aware walk may read another dataset through it); only an absent resolver is
     * replaced by one that resolves nothing.
     */
    @Test
    void naturalTier_handsTheRunsResolverToTheLibrary()
    {
        IDataTable xx = MockTable.of().col("XXTESTCD", "T1").col("XXSEQ", "1").name("XX").build();
        IDataTable parent = MockTable.of().col("USUBJID", "S1").name("DM").build();
        MetadataProvider library = new ResolverReadingLibrary();
        RowKeySpec spec = RecordKeyResolver.resolve(xx, oneArgumentPrefix(xx), "XX",
                FindingKeyMode.FULL, null, library, name -> "DM".equals(name) ? parent : null,
                "R1");
        assertEquals(KeySource.NATURAL, spec.source());
        assertEquals(List.of("XXTESTCD"), names(spec));
        RowKeySpec without = RecordKeyResolver.resolve(xx, oneArgumentPrefix(xx), "XX",
                FindingKeyMode.FULL, null, library, null, "R1");
        assertEquals(List.of(), names(without), "no resolver: the walk sees no DM");
    }

    /**
     * Serves its class-aware walk only when the resolver it is handed resolves {@code DM} (local W6
     * fake; no Mockito).
     */
    private static final class ResolverReadingLibrary implements MetadataProvider
    {

        @Override
        public @Nullable List<Map<String, String>> getStandardVariablesDetailed(IDataTable aTable,
                DatasetResolver aResolver)
        {
            return aResolver.resolve("DM") != null
                    ? List.of(Map.of("name", "XXTESTCD", "role", "Topic"))
                    : null;
        }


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

    /**
     * {@code PLAN-bugfix-split-member-row-identity} SRI-T2: on a split {@code QSCG} the subtracted
     * sequence column is the run's {@code --SEQ} ({@code QSSEQ}), the column the finding carries as
     * {@code SEQ} — so it is never also a key column. Before the fix the key looked for
     * {@code QSCGSEQ} and kept {@code QSSEQ}.
     */
    @Test
    void aSplitMembersDashDashSeqIsSubtractedFromItsKey()
    {
        IDataTable table = MockTable.of().col("DOMAIN", "QS").col("USUBJID", "S1")
                .col("QSTESTCD", "Q1").col("QSSEQ", "1").name("QSCG").build();
        MetadataProvider define = defineWithKeys("QSCG", List.of("USUBJID", "QSTESTCD", "QSSEQ"));

        RowKeySpec spec = RecordKeyResolver.resolve(table, "QS", "QSCG", FindingKeyMode.DEFINE,
                define, null, NO_RESOLVER, "R1");

        assertEquals(List.of("QSTESTCD"), names(spec));
    }


    /**
     * SRI-T2 (SRI-D3): the {@code --SPID} always-append reads the run's prefix, so a
     * {@code DOMAIN}-less {@code LBCH} the Define declares {@code LB} appends {@code LBSPID}; the
     * one-argument re-derivation named it by its file and appended nothing.
     */
    @Test
    void theAlwaysAppendReadsTheRunsPrefix()
    {
        IDataTable table = MockTable.of().col("USUBJID", "S1").col("LBSPID", "X-1")
                .col("LBSEQ", "1").name("LBCH").build();

        RowKeySpec spec = RecordKeyResolver.resolve(table, "LB", "LBCH", FindingKeyMode.DEFINE,
                null, null, NO_RESOLVER, "R1");

        assertEquals(List.of("LBSPID"), names(spec));
    }


    /**
     * SRI-D2: one definition — {@link RecordKeyResolver#sequenceColumn} is the column
     * {@code RuleRunner.readRowIdentity} reads, on every SRI-T1 shape.
     */
    @Test
    void theSequenceColumnIsTheOneTheRowIdentityReads()
    {
        record Shape(IDataTable table, String prefix, String name, String column, String value)
        {
        }
        List<Shape> shapes = List.of(
                new Shape(MockTable.of().name("QSCG").col("DOMAIN", "QS").col("QSSEQ", "7").build(),
                        "QS", "QSCG", "QSSEQ", "7"),
                new Shape(MockTable.of().name("APMH").col("APID", "A").col("MHSEQ", "3").build(),
                        "MH", "APMH", "MHSEQ", "3"),
                new Shape(
                        MockTable.of().name("QSCG").col("QSCGSEQ", "99").col("QSSEQ", "5").build(),
                        "QS", "QSCG", "QSSEQ", "5"),
                new Shape(MockTable.of().name("LB").col("DOMAIN", "VS").col("LBSEQ", "4").build(),
                        "VS", "LB", "LBSEQ", "4"),
                new Shape(MockTable.of().name("ADAE").col("DOMAIN", "AE").col("AESEQ", "11")
                        .col("ASEQ", "1").build(), "AE", "ADAE", "ASEQ", "1"),
                new Shape(MockTable.of().name("SUPPAE").col("QNAM", "X").build(), "", "SUPPAE",
                        null, null),
                new Shape(MockTable.of().name("DM").col("AGE", "1").build(), "DM", "DM", null,
                        null));
        for (Shape sh : shapes)
        {
            assertEquals(sh.column(), RecordKeyResolver.sequenceColumn(sh.table().getMetaData(),
                    sh.prefix(), sh.name()), sh.name());
            assertEquals(sh.value(),
                    RuleRunner.readRowIdentity(sh.table(), sh.prefix(), sh.name(), 0).seq(),
                    "readRowIdentity reads sequenceColumn's column on " + sh.name());
        }
        assertEquals("ASEQ", RecordKeyResolver
                .sequenceColumn(MockTable.of().col("ASEQ", "1").build().getMetaData(), null, null));
    }
}
