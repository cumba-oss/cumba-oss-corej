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
 * {@code model_qualifier_name(<label>)} — {@code PLAN-engine-model-qualifier-fragment} G-414, the
 * reverse of {@code model_qualifier_label} (section 4 of the plan, rows 1–17; row 18 is
 * {@code ModelQualifierAmbiguityRealStoreTest}). The provider is the production one over a
 * synthetic SDTM model product: the forward's fixture plus two names carrying one label and the two
 * Topic variables.
 *
 * <p>
 * Truth table, every arm a value or a SKIP, never {@code null}: a label exactly one qualifier
 * carries ⇒ its name (a two-class name for each of its labels); a label two names carry, a
 * domain-restricted root's, a Findings root's, an unnamed class's, a Topic variable's, an inexact
 * spelling, {@code ""} ⇒ the computed missing; a missing argument ⇒ that missing; no model product,
 * no lookup, no provider, a degraded or unserved library, a CDASH run ⇒ SKIPPED.
 * </p>
 */
class ModelQualifierNameTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** The converse arm of FA:R-FA-013, as round R authors it. */
    private static final String CONVERSE = "not empty(model_qualifier_name(FATEST))"
            + " and FATESTCD != model_qualifier_name(FATEST)";

    /** {@code ModelQualifierLabelTest}'s fixture, plus the plan's four rows (section 4). */
    private static final StoredProduct MODEL_R = StoredProduct.builder().key("sdtm/2-0")
            .name("SDTM").version("2-0")
            .classes(List.of(
                    modelClass("Interventions", var("--DOSE", "Dose", null),
                            var("--DECOD", "Standardized Medication Name", null),
                            var("--LOC", "Location", null),
                            var("--METHOD", "Method of Administration", "EX domain only"),
                            var("--TOXGR", "Shared Label", null),
                            var("--TRT", "Name of Treatment", null, "Topic")),
                    modelClass("Events", var("--SEV", "Severity/Intensity", null),
                            var("--DECOD", "Dictionary-Derived Term", null),
                            var("--LOC", "Location", null), var("--BLANK", " ", null),
                            var("--OCCUR", "Shared Label", null),
                            var("--TERM", "Reported Term", null, "Topic")),
                    modelClass("Findings",
                            var("--ORRES", "Result or Finding in Original Units", null)),
                    // a class without a name is never walked
                    modelClass(null, var("--SEV", "Not The Model's Severity", null))))
            .build();

    // -----------------------------------------------------------------------
    // the provider walk (rows 1–10, 17)
    // -----------------------------------------------------------------------

    @Test
    void aLabelOneQualifierCarriesAnswersItsName()
    {
        MetadataProvider p = provider(MODEL_R);
        assertEquals(new QualifierName.Name("SEV"), p.getModelQualifierName("Severity/Intensity"),
                "row 1, Events only");
        assertEquals(new QualifierName.Name("DOSE"), p.getModelQualifierName("Dose"),
                "row 2, Interventions only");
        assertEquals(new QualifierName.Name("LOC"), p.getModelQualifierName("Location"),
                "row 3, both roots with one label name one qualifier");
    }


    /** Row 4, FQ-D3: each class label of a two-class name names that one qualifier. */
    @Test
    void eachClassLabelOfATwoClassNameAnswersThatName()
    {
        MetadataProvider p = provider(MODEL_R);
        assertEquals(new QualifierName.Name("DECOD"),
                p.getModelQualifierName("Dictionary-Derived Term"));
        assertEquals(new QualifierName.Name("DECOD"),
                p.getModelQualifierName("Standardized Medication Name"));
        assertSame(QualifierLabel.NOT_A_QUALIFIER, p.getModelQualifierLabel("DECOD"),
                "while the forward has no one label to give");
    }


    @Test
    void everyOtherValueIsNotAQualifierLabel()
    {
        MetadataProvider p = provider(MODEL_R);
        assertSame(QualifierName.NOT_A_QUALIFIER_LABEL, p.getModelQualifierName("Shared Label"),
                "row 5, FQ-D3: two names carry it, so it names neither");
        assertSame(QualifierName.NOT_A_QUALIFIER_LABEL,
                p.getModelQualifierName("Method of Administration"),
                "row 6, an EX-only root is no qualifier FA can borrow");
        assertSame(QualifierName.NOT_A_QUALIFIER_LABEL,
                p.getModelQualifierName("Result or Finding in Original Units"),
                "row 7, a Findings root is not walked");
        assertSame(QualifierName.NOT_A_QUALIFIER_LABEL,
                p.getModelQualifierName("Not The Model's Severity"),
                "row 8, a class without a name is not walked");
        assertSame(QualifierName.NOT_A_QUALIFIER_LABEL,
                p.getModelQualifierName("severity/intensity"), "row 9, compared exactly");
        assertSame(QualifierName.NOT_A_QUALIFIER_LABEL,
                p.getModelQualifierName("Severity/Intensity "), "row 9, not trimmed");
        assertSame(QualifierName.NOT_A_QUALIFIER_LABEL, p.getModelQualifierName(""), "row 10");
        assertSame(QualifierName.NOT_A_QUALIFIER_LABEL, p.getModelQualifierName(" "),
                "row 10, a blank label never matches the blank-labelled --BLANK");
    }


    /** Row 17, FQ-D16: the Topic variables are no qualifiers, in either direction. */
    @Test
    void theTopicLabelsNameNoQualifier()
    {
        MetadataProvider p = provider(MODEL_R);
        assertSame(QualifierName.NOT_A_QUALIFIER_LABEL, p.getModelQualifierName("Reported Term"));
        assertSame(QualifierName.NOT_A_QUALIFIER_LABEL,
                p.getModelQualifierName("Name of Treatment"));
        assertSame(QualifierLabel.NOT_A_QUALIFIER, p.getModelQualifierLabel("TERM"));
        assertSame(QualifierLabel.NOT_A_QUALIFIER, p.getModelQualifierLabel("TRT"));
    }


    /** FQ-D3's stated consequence: the round trip holds for every label but the two-class ones. */
    @Test
    void theForwardOfTheReverseIsTheLabelExceptForATwoClassName()
    {
        MetadataProvider p = provider(MODEL_R);
        for (String label : List.of("Severity/Intensity", "Dose", "Location"))
        {
            QualifierName.Name name = (QualifierName.Name) p.getModelQualifierName(label);
            assertEquals(new QualifierLabel.Label(label), p.getModelQualifierLabel(name.name()),
                    label);
        }
    }


    @Test
    void noModelProductOrNoLookupCannotServe()
    {
        assertSame(QualifierName.UNSERVABLE,
                provider(null).getModelQualifierName("Severity/Intensity"));
        assertSame(QualifierName.UNSERVABLE, provider(null).getModelQualifierName(""));
        assertSame(QualifierName.UNSERVABLE,
                new StubMetadataProvider().getModelQualifierName("Severity/Intensity"),
                "the default");
    }


    @Test
    void aBlankNameIsRefusedAtConstruction()
    {
        assertThrows(IllegalArgumentException.class, () -> new QualifierName.Name(" "));
        assertThrows(IllegalArgumentException.class, () -> new QualifierName.Name(""));
        assertThrows(NullPointerException.class, () -> new QualifierName.Name(nullString()));
    }

    // -----------------------------------------------------------------------
    // the function (rows 11–16)
    // -----------------------------------------------------------------------


    @Test
    void eachRowAnswersItsOwnLabelAndAMissingValueOtherwiseNeverNull()
    {
        IDataTable fa = RealTables.of("FA").str("FATEST", "Severity/Intensity", "Shared Label",
                "Longest Diameter", "", "Dictionary-Derived Term", "Reported Term").build();
        Vector v = ModelQualifierName.evaluate(run(fa, provider(MODEL_R)),
                List.of(column(fa, "FATEST")));
        assertEquals("SEV", v.value(0).cell().getValueAsString());
        for (int row : new int[]
        {
                1, 2, 3, 5
        })
        {
            IDataValue cell = v.value(row).cell();
            assertTrue(cell.isMissingOrInvalid(), "row " + row + " is a MissingValue");
        }
        assertEquals("DECOD", v.value(4).cell().getValueAsString());
    }


    /** Row 11: a missing argument answers that missing, its own cell (D36). */
    @Test
    void aMissingArgumentAnswersThatMissing()
    {
        IDataTable fa = RealTables.of("FA").str("FATEST", "Dose", "Dose").build();
        Vector arg = ConstVector.computedMissing();
        Vector v = ModelQualifierName.evaluate(run(fa, provider(MODEL_R)), List.of(arg));
        for (int row = 0; row < 2; row++)
        {
            IDataValue cell = v.value(row).cell();
            assertTrue(cell.isMissingOrInvalid(), "row " + row);
            assertSame(arg.value(row).cell(), cell, "the argument's own missing cell, D36");
        }
    }


    /** Row 12: the SKIP is decided before any row is read. */
    @Test
    void anUnservableModelSkipsEvenWithoutARowToAsk()
    {
        IDataTable empty = RealTables.of("FA").str("FATEST").build();
        assertThrows(UnusableProviderAnswerException.class, () -> ModelQualifierName
                .evaluate(run(empty, provider(null)), List.of(column(empty, "FATEST"))));
        IDataTable missingOnly = RealTables.of("FA").str("FATEST", "Dose").build();
        assertThrows(UnusableProviderAnswerException.class,
                () -> ModelQualifierName.evaluate(run(missingOnly, provider(null)),
                        List.of(ConstVector.computedMissing())));
    }


    /** Row 12: no model, no provider, a Library that could not be consulted. */
    @Test
    void anUnservableModelSkipsAndSoDoNoProviderAndADegradedLibrary() throws Exception
    {
        IDataTable fa = RealTables.of("FA").str("FATEST", "Dose").build();
        assertThrows(UnusableProviderAnswerException.class, () -> ModelQualifierName
                .evaluate(run(fa, provider(null)), List.of(column(fa, "FATEST"))));
        assertThrows(UnusableProviderAnswerException.class,
                () -> ModelQualifierName.evaluate(run(fa, null), List.of(column(fa, "FATEST"))));
        RuleExecutionResult degraded = execute(CONVERSE, fa(),
                MetadataLibraryProvider.degraded(library(), new IllegalStateException("probe")));
        assertSkippedNaming(degraded, LibraryAnswerability.LIBRARY_NOT_CONSULTED);
        RuleExecutionResult noModel = execute(CONVERSE, fa(), provider(null));
        assertSkippedNaming(noModel, ModelQualifierName.NAME);
    }


    /** Row 13: an unserved standard SKIPs with its named cause. */
    @Test
    void anUnservedStandardSkipsNamingIt() throws Exception
    {
        RuleExecutionResult r = execute(CONVERSE, fa(),
                MetadataLibraryProvider.notServed(library(), "sdtmig", "9-9"));
        assertSkippedNaming(r, "is not served by the metadata store");
    }


    /** Row 14, FQ-D6: a CDASH run SKIPs with the CDASH refusal, as the forward does. */
    @Test
    void aCdashRunSkipsWithTheCdashRefusal(@TempDir Path aTemp) throws Exception
    {
        Path file = aTemp.resolve("store.zip");
        MetadataStoreFixtures.populatedWriterWithCdash().write(file);
        MetadataProvider cdash = StoreMetadataProviderFactory.open(file).forCdash("cdashig", "2-3",
                List.of(MetadataStoreFixtures.PKG_CDASH), List.of(MetadataStoreFixtures.PKG_SDTM_1))
                .orElseThrow();
        assertSkippedNaming(execute(CONVERSE, fa(), cdash), "binds no SDTM model");
        IDataTable empty = RealTables.of("FA").str("FATESTCD").str("FATEST").build();
        assertSkippedNaming(execute(CONVERSE, empty, cdash), "binds no SDTM model");
    }


    /** Row 15, G-415's lesson: a first record naming no label answers for its own row only. */
    @Test
    void aMixedDatasetAnswersPerRowAndTheRuleRuns() throws Exception
    {
        IDataTable fa = RealTables.of("FA").str("FATESTCD", "SEV", "LDIAM")
                .str("FATEST", "Severity/Intensity", "Longest Diameter").build();
        Vector v = ModelQualifierName.evaluate(run(fa, provider(MODEL_R)),
                List.of(column(fa, "FATEST")));
        assertEquals("SEV", v.value(0).cell().getValueAsString());
        assertTrue(v.value(1).cell().isMissingOrInvalid());
        IDataTable firstNamesNone = RealTables.of("FA").str("FATESTCD", "LDIAM", "SEVR")
                .str("FATEST", "Longest Diameter", "Severity/Intensity").build();
        RuleExecutionResult r = execute(CONVERSE, firstNamesNone, provider(MODEL_R));
        assertFalse(r.isSkipped(), r.getStatusMessage());
        assertEquals(List.of(2L), rows(r), "the second record, a sponsor code for SEV");
    }


    /** Row 16: the FA-013 converse form, through the loader and the runner. */
    @Test
    void theConverseFormOfFaR013FindsOnlyAWrongName() throws Exception
    {
        RuleExecutionResult r = execute(CONVERSE, fa(), provider(MODEL_R));
        assertFalse(r.isSkipped(), r.getStatusMessage());
        assertEquals(List.of(1L, 5L), rows(r),
                "SEVR for Severity/Intensity, XYZ for a two-class label; never a Topic label");
    }

    // -----------------------------------------------------------------------
    // helpers
    // -----------------------------------------------------------------------


    /** Row 16's records. */
    private static IDataTable fa()
    {
        return RealTables.of("FA").str("FATESTCD", "SEVR", "SEV", "LDIAM", "DECOD", "XYZ", "XTERM")
                .str("FATEST", "Severity/Intensity", "Severity/Intensity", "Longest Diameter",
                        "Dictionary-Derived Term", "Dictionary-Derived Term", "Reported Term")
                .build();
    }


    private static RuleExecutionResult execute(String aCheck, IDataTable aTable,
            MetadataProvider aProvider)
        throws Exception
    {
        Rule rule = load(aCheck);
        assertNull(rule.getLoadError());
        return RuleRunnerCalls.execute(rule, aTable, _ -> null, "FA", aProvider);
    }


    private static void assertSkippedNaming(RuleExecutionResult aResult, String aReason)
    {
        assertTrue(aResult.isSkipped(), aResult.getStatusMessage());
        String message = String.valueOf(aResult.getStatusMessage());
        assertTrue(message.contains(aReason), message);
    }


    private static List<Long> rows(RuleExecutionResult aResult)
    {
        List<Long> rows = new ArrayList<>();
        aResult.getViolations().forEach(v -> rows.add(v.getRowNumber()));
        return rows;
    }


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
        rule.put("Core", Map.of("Id", "FA-QUALIFIER-NAME"));
        rule.put("Check", Map.of("expression", aCheck));
        rule.put("Outcome", Map.of("Message", "m", "Output_Variables", List.of("FATESTCD")));
        String json = MAPPER.writeValueAsString(Map.of("rules", Map.of("x", rule)));
        return Objects.requireNonNull(RulePackageLoader.loadFromString(json).getRules().get("x"));
    }


    private static CdiscLibraryMetadataLibrary library()
    {
        StoredProduct ig = StoredProduct.builder().key("standards/sdtmig/3-4").name("SDTMIG")
                .version("3-4").build();
        StoredCtPackage ct = new StoredCtPackage("sdtmct-2026-03-27", List.of());
        return CdiscLibraryMetadataLibrary.fromStoredSdtm("sdtmig", "3-4", ig, List.of(ct),
                List.of());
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
