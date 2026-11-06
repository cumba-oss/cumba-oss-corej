package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.cumba.cdisc.metadata.store.MetadataStoreFixtures;
import net.cumba.cdisc.metadata.store.StoredClass;
import net.cumba.cdisc.metadata.store.StoredCtPackage;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredVariable;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.eval.ColumnVector;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.metadata.store.StoreMetadataProviderFactory;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.study.CdiscLibraryMetadataLibrary;
import net.cumba.datatable.values.IDataValue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code model_qualifier_label(<fragment>)} — {@code PLAN-corej-engine-sdtm-increment-gaps} G-400
 * (ENG-D7, ENG-D8). The provider is the production one over a synthetic SDTM model product: the
 * engine's own walk of the Events and Interventions class roots, filtered as the FA domain may
 * borrow them.
 *
 * <p>
 * Truth table, every arm a value or a SKIP, never {@code null}: a qualifier ⇒ its label; a fragment
 * of two disagreeing roots, a domain-restricted root, a Findings root, an unknown fragment or a
 * blank one ⇒ the computed missing; a missing argument ⇒ that missing; no model product, no lookup,
 * no provider ⇒ SKIPPED.
 * </p>
 */
class ModelQualifierLabelTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final StoredProduct MODEL = StoredProduct.builder().key("sdtm/2-0").name("SDTM")
            .version("2-0")
            .classes(List.of(
                    modelClass("Interventions", var("--DOSE", "Dose", null),
                            var("--DECOD", "Standardized Medication Name", null),
                            var("--LOC", "Location", null),
                            var("--METHOD", "Method of Administration", "EX domain only")),
                    modelClass("Events", var("--SEV", "Severity/Intensity", null),
                            var("--DECOD", "Dictionary-Derived Term", null),
                            var("--LOC", "Location", null), var("--BLANK", " ", null)),
                    modelClass("Findings",
                            var("--ORRES", "Result or Finding in Original Units", null)),
                    // a class without a name is never walked: its --SEV would make SEV ambiguous
                    modelClass(null, var("--SEV", "Not The Model's Severity", null))))
            .build();

    // -----------------------------------------------------------------------
    // the provider walk (ENG-D7 / ENG-D8)
    // -----------------------------------------------------------------------

    @Test
    void aQualifierOfEitherClassAnswersItsLabel()
    {
        MetadataProvider p = provider(MODEL);
        assertEquals(new QualifierLabel.Label("Severity/Intensity"),
                p.getModelQualifierLabel("SEV"));
        assertEquals(new QualifierLabel.Label("Dose"), p.getModelQualifierLabel("DOSE"));
        assertEquals(new QualifierLabel.Label("Location"), p.getModelQualifierLabel("LOC"),
                "two roots with the SAME label answer it");
    }


    @Test
    void twoDisagreeingRootsAreNotAQualifier()
    {
        // review M1: the store's first-match would answer the Interventions label
        assertSame(QualifierLabel.NOT_A_QUALIFIER, provider(MODEL).getModelQualifierLabel("DECOD"));
    }


    @Test
    void everyOtherFragmentIsNotAQualifier()
    {
        MetadataProvider p = provider(MODEL);
        assertSame(QualifierLabel.NOT_A_QUALIFIER, p.getModelQualifierLabel("METHOD"),
                "an EX-only root is no qualifier FA can borrow");
        assertSame(QualifierLabel.NOT_A_QUALIFIER, p.getModelQualifierLabel("ORRES"),
                "a Findings root is not walked");
        assertSame(QualifierLabel.NOT_A_QUALIFIER, p.getModelQualifierLabel("XYZ"));
        assertSame(QualifierLabel.NOT_A_QUALIFIER, p.getModelQualifierLabel("BLANK"),
                "a blank label is no label");
        assertSame(QualifierLabel.NOT_A_QUALIFIER, p.getModelQualifierLabel(""));
        assertSame(QualifierLabel.NOT_A_QUALIFIER, p.getModelQualifierLabel("sev"),
                "compared exactly");
    }


    /**
     * {@code PLAN-engine-model-qualifier-fragment} FQ-D16 (T6 (b), red at the start HEAD): the
     * Topic variables {@code --TERM} / {@code --TRT} are no qualifiers — the IG's "qualifier
     * variable" does not cover them — while a role-less variable, as this class's {@link #MODEL},
     * is kept.
     */
    @Test
    void theTopicVariablesAreNoQualifiers()
    {
        StoredProduct model = StoredProduct.builder().key("sdtm/2-0").name("SDTM").version("2-0")
                .classes(List.of(
                        modelClass("Events", var("--TERM", "Reported Term", null, "Topic"),
                                var("--SEV", "Severity/Intensity", null, "Record Qualifier")),
                        modelClass("Interventions",
                                var("--TRT", "Name of Treatment", null, "topic"),
                                var("--DOSE", "Dose", null, "Record Qualifier"))))
                .build();
        MetadataProvider p = provider(model);
        assertSame(QualifierLabel.NOT_A_QUALIFIER, p.getModelQualifierLabel("TERM"),
                "--TERM is the Events Topic, no qualifier");
        assertSame(QualifierLabel.NOT_A_QUALIFIER, p.getModelQualifierLabel("TRT"),
                "--TRT is the Interventions Topic, compared case-insensitively");
        assertEquals(new QualifierLabel.Label("Severity/Intensity"),
                p.getModelQualifierLabel("SEV"));
        assertEquals(new QualifierLabel.Label("Dose"), p.getModelQualifierLabel("DOSE"));
    }


    /**
     * {@code PLAN-engine-model-qualifier-fragment} FQ-D6 (T6 (a), red at the start HEAD): a CDASH
     * run binds no SDTM model, and the rule SKIPs with the provider's own reason — the per-call
     * refusal {@link LibraryRead#MODEL} — not the generic "cannot be served" text.
     */
    @Test
    void aCdashRunSkipsWithTheCdashRefusal(@TempDir Path aTemp) throws Exception
    {
        Path file = aTemp.resolve("store.zip");
        MetadataStoreFixtures.populatedWriterWithCdash().write(file);
        StoreMetadataProviderFactory factory = StoreMetadataProviderFactory.open(file);
        MetadataProvider cdash = factory.forCdash("cdashig", "2-3",
                List.of(MetadataStoreFixtures.PKG_CDASH), List.of(MetadataStoreFixtures.PKG_SDTM_1))
                .orElseThrow();
        Rule rule = load("not empty(model_qualifier_label(FATESTCD))"
                + " and FATEST != model_qualifier_label(FATESTCD)");
        IDataTable fa = RealTables.of("FA").str("FATESTCD", "SEV")
                .str("FATEST", "Severity/Intensity").build();
        RuleExecutionResult r = RuleRunnerCalls.execute(rule, fa, _ -> null, "FA", cdash);
        assertTrue(r.isSkipped(), r.getStatusMessage());
        assertTrue(String.valueOf(r.getStatusMessage()).contains("binds no SDTM model"),
                r.getStatusMessage());
    }


    @Test
    void noModelProductOrNoLookupCannotServe()
    {
        assertSame(QualifierLabel.UNSERVABLE, provider(null).getModelQualifierLabel("SEV"));
        assertSame(QualifierLabel.UNSERVABLE,
                new StubMetadataProvider().getModelQualifierLabel("SEV"), "the default");
    }


    @Test
    void aBlankLabelIsRefusedAtConstruction()
    {
        assertThrows(IllegalArgumentException.class, () -> new QualifierLabel.Label(" "));
        assertThrows(NullPointerException.class, () -> new QualifierLabel.Label(nullString()));
    }

    // -----------------------------------------------------------------------
    // the function
    // -----------------------------------------------------------------------


    @Test
    void eachRowAnswersItsOwnFragmentAndAMissingValueOtherwiseNeverNull()
    {
        IDataTable fa = RealTables.of("FA").str("FATESTCD", "SEV", "DECOD", "XYZ", "", "DOSE")
                .build();
        Vector v = ModelQualifierLabel.evaluate(run(fa, provider(MODEL)),
                List.of(column(fa, "FATESTCD")));
        assertEquals("Severity/Intensity", v.value(0).cell().getValueAsString());
        for (int row : new int[]
        {
                1, 2, 3
        })
        {
            IDataValue cell = v.value(row).cell();
            assertTrue(cell.isMissingOrInvalid(), "row " + row + " is a MissingValue");
        }
        assertEquals("Dose", v.value(4).cell().getValueAsString());
    }


    @Test
    void aMissingArgumentAnswersThatMissing()
    {
        IDataTable fa = RealTables.of("FA").str("FATESTCD", "SEV", "SEV").build();
        Vector arg = ConstVector.computedMissing();
        Vector v = ModelQualifierLabel.evaluate(run(fa, provider(MODEL)), List.of(arg));
        for (int row = 0; row < 2; row++)
        {
            IDataValue cell = v.value(row).cell();
            assertTrue(cell.isMissingOrInvalid(), "row " + row);
            assertSame(arg.value(row).cell(), cell, "the argument's own missing cell, D36");
        }
    }


    /** Review (ii) L1: the SKIP does not wait for a row to ask. */
    @Test
    void anUnservableModelSkipsEvenWithoutARowToAsk()
    {
        IDataTable empty = RealTables.of("FA").str("FATESTCD").build();
        assertThrows(UnusableProviderAnswerException.class, () -> ModelQualifierLabel
                .evaluate(run(empty, provider(null)), List.of(column(empty, "FATESTCD"))));
        IDataTable missingOnly = RealTables.of("FA").str("FATESTCD", "SEV").build();
        assertThrows(UnusableProviderAnswerException.class,
                () -> ModelQualifierLabel.evaluate(run(missingOnly, provider(null)),
                        List.of(ConstVector.computedMissing())));
    }


    @Test
    void anUnservableModelSkipsAndSoDoesNoProvider()
    {
        IDataTable fa = RealTables.of("FA").str("FATESTCD", "SEV").build();
        assertThrows(UnusableProviderAnswerException.class, () -> ModelQualifierLabel
                .evaluate(run(fa, provider(null)), List.of(column(fa, "FATESTCD"))));
        assertThrows(UnusableProviderAnswerException.class,
                () -> ModelQualifierLabel.evaluate(run(fa, null), List.of(column(fa, "FATESTCD"))));
    }


    @Test
    void theAuthoringFormOfFaR013FindsOnlyAWrongLabel() throws Exception
    {
        Rule rule = load("not empty(model_qualifier_label(FATESTCD))"
                + " and FATEST != model_qualifier_label(FATESTCD)");
        assertNull(rule.getLoadError());
        IDataTable fa = RealTables.of("FA").str("FATESTCD", "SEV", "SEV", "DECOD", "XYZ")
                .str("FATEST", "Severity/Intensity", "Severity", "Anything", "Whatever").build();
        RuleExecutionResult r = RuleRunnerCalls.execute(rule, fa, _ -> null, "FA", provider(MODEL));
        assertFalse(r.isSkipped());
        List<Long> rows = new ArrayList<>();
        r.getViolations().forEach(v -> rows.add(v.getRowNumber()));
        assertEquals(List.of(2L), rows, "only the SEV record with the wrong label");
        // no model bound: SKIPPED, never an empty pass
        assertTrue(RuleRunnerCalls.execute(rule, fa, _ -> null, "FA", provider(null)).isSkipped());
    }


    @Test
    void aFirstRecordNamingNoQualifierDoesNotSkipTheRule() throws Exception
    {
        // G-415 (ENG-D31), red first: the first record names no qualifier (XYZ) and the second
        // one a two-class fragment (DECOD) — both answer a MissingValue for their own row only;
        // the third, a SEV with the wrong label, fires. Before the fix the loader's injected
        // available(model_qualifier_label(FATESTCD)) read row 0's missing answer as "the library
        // cannot serve" and the whole rule SKIPped ("precondition not met").
        Rule rule = load("not empty(model_qualifier_label(FATESTCD))"
                + " and FATEST != model_qualifier_label(FATESTCD)");
        assertNull(rule.getLoadError());
        IDataTable fa = RealTables.of("FA").str("FATESTCD", "XYZ", "DECOD", "SEV", "SEV")
                .str("FATEST", "Whatever", "Anything", "Severity", "Severity/Intensity").build();
        RuleExecutionResult r = RuleRunnerCalls.execute(rule, fa, _ -> null, "FA", provider(MODEL));
        assertFalse(r.isSkipped(), r.getStatusMessage());
        List<Long> rows = new ArrayList<>();
        r.getViolations().forEach(v -> rows.add(v.getRowNumber()));
        assertEquals(List.of(3L), rows, "only the SEV record with the wrong label");
        // only Unservable is a rule-level SKIP, decided before any row is read
        RuleExecutionResult unservable = RuleRunnerCalls.execute(rule, fa, _ -> null, "FA",
                provider(null));
        assertTrue(unservable.isSkipped());
        assertTrue(String.valueOf(unservable.getStatusMessage()).contains("model_qualifier_label"),
                unservable.getStatusMessage());
        IDataTable empty = RealTables.of("FA").str("FATESTCD").str("FATEST").build();
        assertTrue(
                RuleRunnerCalls.execute(rule, empty, _ -> null, "FA", provider(null)).isSkipped(),
                "an empty FA dataset SKIPs as loudly when no model is served");
    }


    @Test
    void theIgExampleShapesExecuteAndStaySilentWhateverTheFirstRecordNames() throws Exception
    {
        // G-415, the coordinator's red-first pair (SDTMIG 3.4 FA Examples 2 and 5): Example 2's
        // records all name no qualifier (LDIAM, *RNG) — the rule must EXECUTE and find nothing
        // (red before the fix: SKIPPED, because its first record answers a MissingValue);
        // Example 5's first record names a qualifier with its right label (the green control,
        // which executed before the fix too). The trigger was never the fragment as such, only
        // what row 0 answered.
        Rule rule = load("not empty(model_qualifier_label(FATESTCD))"
                + " and FATEST != model_qualifier_label(FATESTCD)");
        IDataTable ex2 = RealTables
                .of("FA").str("FATESTCD", "LDIAM", "MACRNG", "PAPRNG").str("FATEST",
                        "Longest Diameter", "Number of Macules Range", "Number of Papules Range")
                .build();
        RuleExecutionResult r2 = RuleRunnerCalls.execute(rule, ex2, _ -> null, "FA",
                provider(MODEL));
        assertFalse(r2.isSkipped(), r2.getStatusMessage());
        assertEquals(0, r2.getViolationCount());
        IDataTable ex5 = RealTables.of("FA").str("FATESTCD", "SEV", "VOL", "NUMEPISD")
                .str("FATEST", "Severity/Intensity", "Volume", "Number of Episodes").build();
        RuleExecutionResult r5 = RuleRunnerCalls.execute(rule, ex5, _ -> null, "FA",
                provider(MODEL));
        assertFalse(r5.isSkipped(), r5.getStatusMessage());
        assertEquals(0, r5.getViolationCount());
    }

    // -----------------------------------------------------------------------
    // helpers
    // -----------------------------------------------------------------------


    @SuppressWarnings("NullAway")
    private static String nullString()
    {
        return null;
    }


    private static EvalRun run(IDataTable aTable, @Nullable MetadataProvider aProvider)
    {
        return EvalRun.fullRange(
                EvaluationContext.builder().table(aTable).libraryProvider(aProvider).build());
    }


    private static Vector column(IDataTable aTable, String aName)
    {
        int idx = aTable.getMetaData().getColumnIndex(aName);
        return new ColumnVector(aName, aTable.getColumn(idx),
                aTable.getMetaData().getColumn(idx).getType());
    }


    private static Rule load(String aCheck) throws Exception
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "FA-QUALIFIER"));
        rule.put("Check", Map.of("expression", aCheck));
        rule.put("Outcome", Map.of("Message", "m", "Output_Variables", List.of("FATESTCD")));
        String json = MAPPER.writeValueAsString(Map.of("rules", Map.of("x", rule)));
        return Objects.requireNonNull(RulePackageLoader.loadFromString(json).getRules().get("x"));
    }


    private static MetadataProvider provider(@Nullable StoredProduct aModel)
    {
        StoredProduct ig = StoredProduct.builder().key("standards/sdtmig/3-4").name("SDTMIG")
                .version("3-4").build();
        StoredCtPackage ct = new StoredCtPackage("sdtmct-2026-03-27", List.of());
        CdiscLibraryMetadataLibrary library = CdiscLibraryMetadataLibrary.fromStoredSdtm("sdtmig",
                "3-4", ig, List.of(ct), List.of());
        return MetadataLibraryProvider.forStoredSdtm(library, ig, aModel, "sdtmig", "3-4", ct.id(),
                ct, null);
    }


    private static StoredClass modelClass(@Nullable String aName, StoredVariable... aVariables)
    {
        return new StoredClass(aName, aName, null, List.of(aVariables), List.of(), null, List.of(),
                List.of(), List.of());
    }


    private static StoredVariable var(String aName, String aLabel, @Nullable String aRestriction)
    {
        return StoredVariable.builder().name(aName).label(aLabel).usageRestrictions(aRestriction)
                .build();
    }


    private static StoredVariable var(String aName, String aLabel, @Nullable String aRestriction,
            String aRole)
    {
        return StoredVariable.builder().name(aName).label(aLabel).usageRestrictions(aRestriction)
                .role(aRole).build();
    }
}
