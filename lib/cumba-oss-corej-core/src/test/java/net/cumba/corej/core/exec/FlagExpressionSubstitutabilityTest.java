package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.dictionary.house.RuntimeDictionaryProvider;
import net.cumba.datatable.testkit.MockTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-binding-substitutability-e6-gaps} G1 (BF-C4, BF-Q1 ⓐ): a boolean flag parameter
 * listed in {@code ListOperandLevel.PER_CALL_PARAMETERS} — the five dictionary functions'
 * {@code case_sensitive}, {@code referenced_dataset_variables}' {@code qualifiers} — takes a
 * dataset-level boolean <b>expression</b> in place, evaluated once per run exactly as the
 * {@code $}-binding holding it is; the two spellings load and answer alike. Red-first: at the
 * pack's start HEAD the inline {@code case_sensitive=(1 == 2)} / {@code qualifiers=(1 == 1)} were
 * the PACK I E6 load error "unsupported operand Binary" (the flag reached
 * {@code ExprCompiler.operandPlan}, which takes no {@code Binary}) while the bound forms answered
 * (BF P0 step 3).
 */
class FlagExpressionSubstitutabilityTest
{

    private static final RuntimeDictionaryProvider DICTS = loadDictionaries();

    private static RuntimeDictionaryProvider loadDictionaries()
    {
        try
        {
            return RuntimeDictionaryProvider.loadDirectory(Paths.get("dictionaries"));
        }
        catch (Exception e)
        {
            throw new IllegalStateException("dictionaries/ fixture", e);
        }
    }


    private static Rule load(String domain, String check, @Nullable String precondition,
            String... bindings)
        throws Exception
    {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i + 1 < bindings.length; i += 2)
        {
            if (b.length() > 0)
            {
                b.append(',');
            }
            b.append("{\"name\":\"").append(bindings[i]).append("\",\"expression\":\"")
                    .append(bindings[i + 1].replace("\"", "\\\"")).append("\"}");
        }
        String body = "{\"Core\":{\"Id\":\"BF1-1\"},\"Sensitivity\":\"Record\","
                + "\"Scope\":{\"Domains\":{\"Include\":[\"" + domain + "\"]}},\"Bindings\":[" + b
                + "],\"Check\":{\"expression\":\"" + check.replace("\"", "\\\"") + "\"},"
                + "\"Outcome\":{\"Message\":\"m\"}}";
        Rule rule = RulePackageLoader.loadFromString("{\"rules\":{\"BF1-1\":" + body + "}}")
                .getRules().get("BF1-1");
        if (precondition != null && rule != null)
        {
            // the availability gate is engine-written (gate R8 refuses an authored one, review
            // RB3 M2): installed through the engine's own door
            RulePackageLoader.installEngineInternalPrecondition(rule,
                    new net.cumba.corej.core.model.CheckConditionExpression(
                            net.cumba.corej.core.expr.CheckExpressionParser.parse(precondition),
                            precondition));
        }
        return rule;
    }


    private static Set<Long> rows(Rule r, IDataTable t, DatasetResolver resolver)
    {
        assertNull(r.getLoadError(), r.getLoadError());
        assertNotNull(r.getCheckExpr(), "a checkExpr must compile");
        RuleExecutionResult result = RuleRunnerCalls.execute(r, t, resolver, null, null, null, null,
                Integer.MAX_VALUE, null, DICTS);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        Set<Long> rows = new TreeSet<>();
        result.getViolations().forEach(v -> rows.add(v.getRowNumber()));
        return rows;
    }

    /** The dictionary calls with {@code ‹flag›} at {@code case_sensitive}, each over its table. */
    private static final Map<String, IDataTable> DICTIONARY_CALLS = new LinkedHashMap<>();

    static
    {
        // "Headache" is MedDRA's preferred case; "HEADACHE" the wrong case (fires when sensitive)
        DICTIONARY_CALLS.put(
                "valid_external_dictionary_value(AEDECOD, case_sensitive=‹flag›, dictionary_term_type=\"PT\", external_dictionary_type=\"meddra\") == false",
                MockTable.of().name("AE").col("USUBJID", "S1", "S2")
                        .col("AEDECOD", "Headache", "HEADACHE").build());
        DICTIONARY_CALLS.put(
                "valid_external_dictionary_code(TSVALCD, case_sensitive=‹flag›, dictionary_term_type=\"UNII\", external_dictionary_type=\"unii\") == false",
                MockTable.of().name("TS").col("TSPARMCD", "TRT", "TRT")
                        .col("TSVALCD", "R16CO5Y76E", "r16co5y76e").build());
        DICTIONARY_CALLS.put(
                "valid_external_dictionary_code_term_pair(TSVALCD, TSVAL, case_sensitive=‹flag›, external_dictionary_type=\"unii\") == false",
                MockTable.of().name("TS").col("TSPARMCD", "TRT", "TRT")
                        .col("TSVALCD", "R16CO5Y76E", "R16CO5Y76E")
                        .col("TSVAL", "ASPIRIN", "aspirin").build());
        DICTIONARY_CALLS.put(
                "valid_external_dictionary_hierarchy(AEHLT, AESOC, case_sensitive=‹flag›, external_dictionary_type=\"meddra\") == false",
                MockTable.of().name("AE").col("USUBJID", "S1", "S2")
                        .col("AEHLT", "Headaches NEC", "HEADACHES NEC")
                        .col("AESOC", "Nervous system disorders", "Nervous system disorders")
                        .build());
        DICTIONARY_CALLS.put(
                "dictionary_has_decode(CMTRT, case_sensitive=‹flag›, external_dictionary_type=\"whodrug\") == false",
                MockTable.of().name("CM").col("USUBJID", "S1", "S2")
                        .col("CMTRT", "ASPIRIN TABLETS", "aspirin tablets").build());
    }

    private static String typeOf(String call)
    {
        int at = call.indexOf("external_dictionary_type=\"")
                + "external_dictionary_type=\"".length();
        return call.substring(at, call.indexOf('"', at));
    }

    /** The bound-vs-inline comparisons made so far (each matrix test asserts its count). */
    private int comparisons;

    /** Inline flag vs bound flag over {@code table}: the same rows; {@code expected} the rows. */
    private void alike(String call, String flag, IDataTable table, Set<Long> expected)
        throws Exception
    {
        comparisons++;
        String domain = table.getMetaData().getName().toUpperCase(Locale.ROOT);
        String gate = "dictionary_available(\"" + typeOf(call) + "\")";
        Set<Long> bound = rows(load(domain, call.replace("‹flag›", "$f"), gate, "$f", flag), table,
                _ -> null);
        Set<Long> inline = rows(load(domain, call.replace("‹flag›", flag), gate), table, _ -> null);
        assertEquals(bound, inline, call + " with " + flag + ": bound == inline");
        assertEquals(expected, bound, call + " with " + flag);
    }


    @Test
    @DisplayName("T1 case_sensitive: a boolean expression in place answers as its binding, on all five dictionary functions")
    void aFlagExpressionAnswersAsItsBindingOnTheFiveDictionaryFunctions() throws Exception
    {
        for (Map.Entry<String, IDataTable> e : DICTIONARY_CALLS.entrySet())
        {
            alike(e.getKey(), "(1 == 1)", e.getValue(), Set.of(2L));
            alike(e.getKey(), "(1 == 2)", e.getValue(), Set.of());
            alike(e.getKey(), "(1 != 1)", e.getValue(), Set.of());
        }
        assertEquals(15, comparisons, "every row of the matrix was compared, bound and inline");
    }


    @Test
    @DisplayName("T1 case_sensitive: a data-dependent dataset-level flag follows the dataset")
    void aDataDependentFlagFollowsTheDataset() throws Exception
    {
        String call = "valid_external_dictionary_value(AEDECOD, case_sensitive=‹flag›, dictionary_term_type=\"PT\", external_dictionary_type=\"meddra\") == false";
        IDataTable two = MockTable.of().name("AE").col("USUBJID", "S1", "S2")
                .col("AEDECOD", "Headache", "HEADACHE").build();
        IDataTable one = MockTable.of().name("AE").col("USUBJID", "S2").col("AEDECOD", "HEADACHE")
                .build();
        // two rows ⇒ record_count() > 1 ⇒ case-sensitive ⇒ the wrong case fires
        alike(call, "(record_count() > 1)", two, Set.of(2L));
        // one row ⇒ false ⇒ folds ⇒ nothing fires, although the term is in the wrong case
        alike(call, "(record_count() > 1)", one, Set.of());
        assertEquals(2, comparisons, "every row of the matrix was compared, bound and inline");
    }


    @Test
    @DisplayName("T1 case_sensitive: a per-row flag is the same level finding bound and inline")
    void aPerRowFlagIsTheSameLevelFindingBoundAndInline() throws Exception
    {
        String call = "valid_external_dictionary_value(AEDECOD, case_sensitive=‹flag›, dictionary_term_type=\"PT\", external_dictionary_type=\"meddra\") == false";
        Rule bound = load("AE", call.replace("‹flag›", "$f"), null, "$f", "(AETERM == \"X\")");
        Rule inline = load("AE", call.replace("‹flag›", "(AETERM == \"X\")"), null);
        assertNotNull(bound.getLoadError(), "a per-row flag is refused bound");
        assertNotNull(inline.getLoadError(), "a per-row flag is refused inline");
        for (String error : List.of(bound.getLoadError(), inline.getLoadError()))
        {
            assertTrue(error.contains("OPERATION_READS_CURSOR_BINDING"), error);
            assertTrue(
                    error.contains("argument 'case_sensitive' of 'valid_external_dictionary_value'"
                            + " in the Check (ERROR) is read once per call and cannot take the per-row or"
                            + " per-variable value"),
                    error);
        }
    }

    // ------------------------------------------------------------------ qualifiers


    private static IDataTable adae()
    {
        return RealTableFixture.of("ADAE").str("USUBJID", "A", "B", "C")
                .str("SRCDOM", "AE", "DM", "ZZ").str("SRCVAR", "AETRTEM", "USUBJID", "X").build();
    }


    private static DatasetResolver inventory()
    {
        IDataTable ae = RealTableFixture.of("AE").str("STUDYID", "S").str("DOMAIN", "AE")
                .str("USUBJID", "A").lng("AESEQ", 1L).str("AETERM", "x").build();
        IDataTable suppae = RealTableFixture.of("SUPPAE").str("STUDYID", "S", "S")
                .str("RDOMAIN", "AE", "AE").str("USUBJID", "A", "A").str("IDVAR", "AESEQ", "AESEQ")
                .str("IDVARVAL", "1", "1").str("QNAM", "AETRTEM", "AESER2")
                .str("QLABEL", "Treatment Emergent", "Serious 2").str("QVAL", "Y", "N")
                .str("QORIG", "CRF", "CRF").build();
        IDataTable dm = RealTableFixture.of("DM").str("DOMAIN", "DM").str("USUBJID", "A").build();
        Map<String, IDataTable> byName = new LinkedHashMap<>();
        for (IDataTable t : List.of(adae(), ae, suppae, dm))
        {
            byName.put(t.getMetaData().getName().toUpperCase(Locale.ROOT), t);
        }
        return new DatasetResolver.WithInventory()
        {

            @Override
            public @Nullable IDataTable resolve(String name)
            {
                return name == null ? null : byName.get(name.toUpperCase(Locale.ROOT));
            }


            @Override
            public Set<String> availableDatasets()
            {
                return byName.keySet();
            }
        };
    }


    @Test
    @DisplayName("T1 qualifiers: a boolean expression in place answers as its binding")
    void aQualifiersExpressionAnswersAsItsBinding() throws Exception
    {
        String check = "not empty(SRCVAR) and upper(SRCVAR) not in upper(referenced_dataset_variables(SRCDOM, qualifiers=‹flag›))";
        Map<String, Set<Long>> expected = new LinkedHashMap<>();
        expected.put("(1 == 1)", Set.of(3L)); // C: ZZ is no dataset; A's AETRTEM is a SUPPAE QNAM
        expected.put("(1 == 2)", Set.of(1L, 3L)); // without the qualifiers A's AETRTEM fires too
        expected.put("(1 != 1)", Set.of(1L, 3L));
        for (Map.Entry<String, Set<Long>> row : expected.entrySet())
        {
            String flag = row.getKey();
            Set<Long> bound = rows(load("ADAE", check.replace("‹flag›", "$q"), null, "$q", flag),
                    adae(), inventory());
            Set<Long> inline = rows(load("ADAE", check.replace("‹flag›", flag), null), adae(),
                    inventory());
            assertEquals(bound, inline, "qualifiers=" + flag);
            assertEquals(row.getValue(), bound, "qualifiers=" + flag);
        }
    }


    @Test
    @DisplayName("T1 an empty dataset: the inline flag and the bound flag agree")
    void anEmptyDatasetAgreesForBothSpellings() throws Exception
    {
        String call = "valid_external_dictionary_value(AEDECOD, case_sensitive=‹flag›, dictionary_term_type=\"PT\", external_dictionary_type=\"meddra\") == false";
        IDataTable empty = MockTable.of().name("AE").col("USUBJID").col("AEDECOD").build();
        assertEquals(0L, empty.getRowCount());
        alike(call, "(1 == 1)", empty, Set.of());
        alike(call, "(record_count() > 1)", empty, Set.of());
    }
}
