package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.cumba.cdisc.metadata.store.StoredCodelist;
import net.cumba.cdisc.metadata.store.StoredCtPackage;
import net.cumba.cdisc.metadata.store.StoredProduct;
import net.cumba.cdisc.metadata.store.StoredTerm;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.ColumnVector;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.FunctionDescriptor;
import net.cumba.corej.core.expr.eval.FunctionRegistry;
import net.cumba.corej.core.expr.eval.NativeExprEvaluator;
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.study.CdiscLibraryMetadataLibrary;
import org.junit.jupiter.api.Test;

/**
 * {@code ct_class_terms(ct_class=, ct_role=, instrument=)} — {@code PLAN-corej-engine-sdtm-
 * increment-gaps} G-351 (ENG-D2, ENG-D4, ENG-D11). The provider is the production one
 * ({@link MetadataLibraryProvider} over {@link CdiscLibraryMetadataLibrary#fromStoredSdtm}), so the
 * {@code --CAT} term → synonym → {@code <synonym>TC} / {@code TN} walk is proven over the codelist
 * set a run really binds.
 *
 * <p>
 * ⭐ The red-first control (review H1): a <b>two-instrument</b> dataset whose rows must get
 * <b>different</b> answers. While {@code ct_class_terms} was registered as a plain aggregate the
 * column operand's ROW demand was absorbed: measured 2026-11-03 with the descriptor carrying
 * {@code perRowWhenBound} but the six readers still asking {@code aggregate()},
 * {@link #aBindingIsPerRowAndFindsOnlyTheMismatchedRows} failed with {@code BindingValue}'s
 * backstop <i>"binding $tc is classified dataset-level but answers a different value at row 1 than
 * at row 0"</i>, and passed once the readers asked {@code aggregateAt(call)} (ENG-D11). The inline
 * form ({@link #eachRowIsJudgedAgainstItsOwnInstrumentInline}) evaluates the vector over the whole
 * range either way; it pins the per-row answer, not the classification.
 * </p>
 */
class CtClassTermsInstrumentTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String QS = "Questionnaire";

    private static final StoredCtPackage CT = new StoredCtPackage("sdtmct-2026-03-27",
            List.of(codelist("QSCAT", "C100129", "CDISC Questionnaire Category Terminology",
                    term("PHQ-9", "C1001", "PHQ01"), term("GAD-7", "C1002", "GAD01"),
                    // a term with two synonyms, the second naming the lists
                    term("TWO NAMES", "C1003", "NOLIST", "TWO01"),
                    // the FACT-ICM V4 shape (ENG-D3): its synonym names no list of the convention
                    term("FACT-ICM V4", "C1004", "FAC104"),
                    // a category term without any synonym
                    term("NO SYNONYM", "C1005")),
                    codelist("PHQ01TC", "C2001", "CDISC Questionnaire PHQ-9 Test Code Terminology",
                            term("PHQ0101", "C2002"), term("PHQ0102", "C2003")),
                    codelist("PHQ01TN", "C2101", "CDISC Questionnaire PHQ-9 Test Name Terminology",
                            term("PHQ01-Little Interest", "C2102")),
                    codelist("GAD01TC", "C3001", "CDISC Questionnaire GAD-7 Test Code Terminology",
                            term("GAD0101", "C3002")),
                    codelist("TWO01TC", "C3101", "CDISC Questionnaire TWO Test Code Terminology",
                            term("TWO0101", "C3102")),
                    codelist("FACT104TC", "C4001",
                            "CDISC Questionnaire FACT-ICM Test Code Terminology",
                            term("FAC10401", "C4002")),
                    // a Clinical Classification list named like a Questionnaire one: never a QS
                    // answer
                    codelist("GAD01TN", "C5001",
                            "CDISC Clinical Classification GAD-7 Test Name Terminology",
                            term("GAD01-Feeling Nervous", "C5002"))));

    // -----------------------------------------------------------------------
    // the red-first control: per row, never row 0's instrument
    // -----------------------------------------------------------------------

    @Test
    void eachRowIsJudgedAgainstItsOwnInstrumentInline() throws Exception
    {
        IDataTable qs = twoInstruments();
        EvaluationContext ctx = EvaluationContext.builder().table(qs).libraryProvider(provider())
                .build();
        BitSet in = NativeExprEvaluator.evaluate(CheckExpressionParser.parse(
                "QSTESTCD in ct_class_terms(ct_class=\"Questionnaire\", ct_role=\"Test Code\","
                        + " instrument=QSCAT)"),
                ctx);
        BitSet expected = new BitSet();
        expected.set(0); // PHQ-9 / PHQ0101
        expected.set(1); // GAD-7 / GAD0101 — row 0's PHQ list would refuse it
        assertEquals(expected, in);
    }


    @Test
    void aBindingIsPerRowAndFindsOnlyTheMismatchedRows() throws Exception
    {
        // the §3.5 authoring form of QS:R-QS-006
        Rule rule = load("ct_class_terms(ct_class=\"Questionnaire\", ct_role=\"Test Code\","
                + " instrument=QSCAT)", "not empty($tc) and QSTESTCD not in $tc");
        assertNull(rule.getLoadError());
        List<Long> rows = new ArrayList<>();
        for (Violation v : RuleRunnerCalls
                .execute(rule, twoInstruments(), _ -> null, "QS", provider()).getViolations())
        {
            rows.add(v.getRowNumber());
        }
        // rows 2 (GAD-7 carrying a PHQ code) and 3 (PHQ-9 carrying a GAD code); rows 4 and 5 are
        // a sponsor instrument and a missing QSCAT: an empty list, so no finding
        assertEquals(List.of(3L, 4L), rows.stream().sorted().toList(),
                "1-based rows of the two mismatches");
    }


    /**
     * Review (i) L2: the compiler's own switch ({@code ExprCompiler}: {@code aggregateAt} decides
     * whether {@code aggregatePlan} wraps the call). Over a whole-table run both forms answer the
     * same rows, so the observable is the per-execution aggregate memo, which only
     * {@code aggregatePlan} fills: the bound form must leave it empty, the unbound control fills
     * it.
     */
    @Test
    void theBoundFormNeverEntersTheAggregatePlan() throws Exception
    {
        EvaluationContext bound = EvaluationContext.builder().table(twoInstruments())
                .libraryProvider(provider()).build();
        NativeExprEvaluator.evaluate(CheckExpressionParser.parse(
                "QSTESTCD in ct_class_terms(ct_class=\"Questionnaire\", ct_role=\"Test Code\","
                        + " instrument=QSCAT)"),
                bound);
        assertEquals(0, bound.getAggregateMemo().size(), "per row: no whole-table memo");
        EvaluationContext unbound = EvaluationContext.builder().table(twoInstruments())
                .libraryProvider(provider()).build();
        NativeExprEvaluator.evaluate(CheckExpressionParser.parse(
                "QSTESTCD in ct_class_terms(ct_class=\"Questionnaire\", ct_role=\"Test Code\")"),
                unbound);
        assertEquals(1, unbound.getAggregateMemo().size(), "control: the aggregate is memoised");
    }


    @Test
    void theDescriptorIsAnAggregateOnlyWhileInstrumentIsUnbound() throws Exception
    {
        FunctionDescriptor d = Objects
                .requireNonNull(FunctionRegistry.descriptor(LibraryLists.CT_CLASS_TERMS));
        assertTrue(d.aggregate(), "the registration is the aggregate");
        assertTrue(d.aggregateAt(call("ct_class_terms(\"Questionnaire\", \"Test Code\")")));
        assertFalse(d.aggregateAt(
                call("ct_class_terms(\"Questionnaire\", \"Test Code\"," + " instrument=QSCAT)")));
        assertFalse(d.aggregateAt(call("ct_class_terms(\"Questionnaire\", \"Test Code\", QSCAT)")),
                "bound by position counts too");
    }

    // -----------------------------------------------------------------------
    // the lookup (ENG-D2)
    // -----------------------------------------------------------------------


    @Test
    void theCategoryTermsSynonymNamesTheInstrumentsTestCodeAndTestNameLists()
    {
        MetadataProvider p = provider();
        assertEquals(List.of("PHQ0101", "PHQ0102"), terms(p, "Test Code", "PHQ-9"));
        assertEquals(List.of("PHQ01-Little Interest"), terms(p, "Test Name", "PHQ-9"));
        assertEquals(List.of("GAD0101"), terms(p, "Test Code", "GAD-7"));
        assertEquals(List.of("TWO0101"), terms(p, "Test Code", "TWO NAMES"),
                "every synonym is tried; one without a list contributes nothing");
    }


    @Test
    void anotherClassesListOfTheSameNameIsNeverAnAnswer()
    {
        // GAD01TN is a Clinical Classification list: the class-and-role filter refuses it
        assertEquals(List.of(), terms(provider(), "Test Name", "GAD-7"));
    }


    @Test
    void everyMissIsAnEmptyAnswerNeverASkip()
    {
        MetadataProvider p = provider();
        assertEquals(List.of(), terms(p, "Test Code", "SPONSOR SCALE"), "a sponsor instrument");
        assertEquals(List.of(), terms(p, "Test Code", "FACT-ICM V4"), "ENG-D3: the named gap");
        assertEquals(List.of(), terms(p, "Test Code", "NO SYNONYM"));
        assertEquals(List.of(), terms(p, "Test Code", "phq-9"), "compared exactly");
        assertEquals(List.of(), p.getCodelistsOfInstrument(QS, "Original Response", "PHQ-9"),
                "only Test Code / Test Name are served");
        assertEquals(List.of(), p.getCodelistsOfInstrument(QS, "Test Code", ""));
        assertEquals(List.of(),
                new StubMetadataProvider().getCodelistsOfInstrument(QS, "Test Code", "PHQ-9"),
                "the default: no lookup, an empty answer");
        // no CT bound
        assertEquals(List.of(), provider(new StoredCtPackage(null, List.of()))
                .getCodelistsOfInstrument(QS, "Test Code", "PHQ-9"));
    }


    @Test
    void aMissingOrBlankCategoryIsAnEmptyListPerRow()
    {
        IDataTable qs = RealTables.of("QS").str("QSCAT", "PHQ-9", "", "SPONSOR SCALE")
                .str("QSTESTCD", "PHQ0101", "PHQ0101", "PHQ0101").build();
        EvalRun run = EvalRun.fullRange(
                EvaluationContext.builder().table(qs).libraryProvider(provider()).build());
        Vector v = LibraryLists.ctClassTerms(run,
                List.of(ConstVector.of(QS), ConstVector.of("Test Code"), column(qs, "QSCAT")));
        assertEquals(List.of("PHQ0101", "PHQ0102"), v.value(0).cell().getValue());
        assertEquals(List.of(), v.value(1).cell().getValue());
        assertEquals(List.of(), v.value(2).cell().getValue());
    }


    @Test
    void noLibraryProviderSkipsAsEveryLibraryFunction()
    {
        IDataTable qs = twoInstruments();
        EvalRun run = EvalRun.fullRange(EvaluationContext.builder().table(qs).build());
        assertThrows(UnusableProviderAnswerException.class, () -> LibraryLists.ctClassTerms(run,
                List.of(ConstVector.of(QS), ConstVector.of("Test Code"), column(qs, "QSCAT"))));
    }

    // -----------------------------------------------------------------------
    // the load surface
    // -----------------------------------------------------------------------


    @Test
    void instrumentIsAdmittedOnlyWithTestCodeOrTestName() throws Exception
    {
        assertNull(load("ct_class_terms(ct_class=\"Questionnaire\", ct_role=\"Test Name\","
                + " instrument=QSCAT)", "QSTEST not in $tc").getLoadError());
        for (String role : List.of("Original Response", "Character Response", "Category"))
        {
            String error = load("ct_class_terms(ct_class=\"Questionnaire\", ct_role=\"" + role
                    + "\", instrument=QSCAT)", "QSORRES not in $tc").getLoadError();
            assertNotNull(error, role);
            assertTrue(error.contains("serves only ct_role \"Test Code\" or \"Test Name\""), error);
        }
        // the role stays a closed vocabulary, the instrument a column
        assertNotNull(load("ct_class_terms(ct_class=\"Questionnaire\", ct_role=\"Test Code\","
                + " instrument=\"QSCAT\")", "QSTESTCD not in $tc").getLoadError());
        // ENG-D9: the two-argument form is unchanged
        assertNull(load("ct_class_terms(ct_class=\"Questionnaire\", ct_role=\"Original Response\")",
                "QSORRES not in $tc").getLoadError());
    }

    // -----------------------------------------------------------------------
    // helpers
    // -----------------------------------------------------------------------


    /** Six rows: two instruments matched, two crossed, a sponsor one and a missing QSCAT. */
    private static IDataTable twoInstruments()
    {
        return RealTables.of("QS")
                .str("QSCAT", "PHQ-9", "GAD-7", "GAD-7", "PHQ-9", "SPONSOR SCALE", "")
                .str("QSTESTCD", "PHQ0101", "GAD0101", "PHQ0101", "GAD0101", "SP01", "X").build();
    }


    private static Vector column(IDataTable aTable, String aName)
    {
        int idx = aTable.getMetaData().getColumnIndex(aName);
        return new ColumnVector(aName, aTable.getColumn(idx),
                aTable.getMetaData().getColumn(idx).getType());
    }


    private static Expr.Call call(String aText) throws Exception
    {
        return (Expr.Call) CheckExpressionParser.parse(aText);
    }


    private static List<String> terms(MetadataProvider aProvider, String aRole, String aCategory)
    {
        List<String> out = new ArrayList<>();
        for (var cl : aProvider.getCodelistsOfInstrument(QS, aRole, aCategory))
        {
            cl.getEntries().forEach(e -> out.add(e.getCodeValue()));
        }
        return out;
    }


    private static Rule load(String aBinding, String aCheck) throws Exception
    {
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("Core", Map.of("Id", "CT-INSTRUMENT"));
        rule.put("Bindings", List.of(Map.of("name", "$tc", "expression", aBinding)));
        rule.put("Check", Map.of("expression", aCheck));
        rule.put("Outcome", Map.of("Message", "m", "Output_Variables", List.of("QSTESTCD")));
        String json = MAPPER.writeValueAsString(Map.of("rules", Map.of("x", rule)));
        return Objects.requireNonNull(RulePackageLoader.loadFromString(json).getRules().get("x"));
    }


    private static MetadataProvider provider()
    {
        return provider(CT);
    }


    private static MetadataProvider provider(StoredCtPackage aPackage)
    {
        StoredProduct ig = StoredProduct.builder().key("standards/sdtmig/3-4").name("SDTMIG")
                .version("3-4").build();
        CdiscLibraryMetadataLibrary library = CdiscLibraryMetadataLibrary.fromStoredSdtm("sdtmig",
                "3-4", ig, List.of(aPackage), List.of());
        return MetadataLibraryProvider.forStoredSdtm(library, ig, null, "sdtmig", "3-4",
                aPackage.id(), aPackage, null);
    }


    private static StoredCodelist codelist(String aSubmissionValue, String aConceptId,
            String aPreferredTerm, StoredTerm... aTerms)
    {
        return new StoredCodelist(aSubmissionValue, aConceptId, aSubmissionValue, aPreferredTerm,
                null, null, Boolean.FALSE, List.of(aTerms));
    }


    private static StoredTerm term(String aSubmissionValue, String aConceptId, String... aSynonyms)
    {
        return new StoredTerm(aSubmissionValue, aConceptId, aSubmissionValue + " (preferred)", null,
                aSynonyms.length == 0 ? null : List.of(aSynonyms));
    }
}
