package net.cumba.corej.core.exec;

import static net.cumba.datatable.testkit.TestMetadataFixtures.column;
import static net.cumba.datatable.testkit.TestMetadataFixtures.lib;
import static net.cumba.datatable.testkit.TestMetadataFixtures.table;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * EG-FSC-02 ({@code PLAN-corej-engine-pack-l-gaps} P2 (2), EP-D4 (2)):
 * {@code referenced_library_variables(name, core=[…])} answers, per row, the bound IG's variable
 * list (filtered by core) of the dataset the row's {@code name} value names — the SUPP-- sub-case
 * "a QNAM equal to a Permissible variable of the RDOMAIN parent" of SEND11 / CG0015. On the W7
 * shape of {@code referenced_dataset_variables}: one library question per distinct value, the empty
 * list for a missing / blank value or one the IG does not hold, a SKIP without a library.
 */
class ReferencedLibraryVariablesTest
{

    /** AE: STUDYID Req, AETERM Req, AESPID Perm, AEGRPID Perm; DM: STUDYID Req, ETHNIC Perm. */
    private static MetadataProvider provider()
    {
        var ae = table("AE").label("Adverse Events").className("Events")
                .column(column("STUDYID", 0, DataValueType.STRING).core("Req").build())
                .column(column("AETERM", 1, DataValueType.STRING).core("Req").build())
                .column(column("AESPID", 2, DataValueType.STRING).core("Perm").build())
                .column(column("AEGRPID", 3, DataValueType.STRING).core("Perm").build()).build();
        var dm = table("DM").label("Demographics").className("Special-Purpose")
                .column(column("STUDYID", 0, DataValueType.STRING).core("Req").build())
                .column(column("ETHNIC", 1, DataValueType.STRING).core("Perm").build()).build();
        return new MetadataLibraryProvider(lib("study").meta(MetadataKeys.STANDARD_NAME, "sdtmig")
                .meta(MetadataKeys.STANDARD_VERSION, "3-4").table(ae).table(dm).build());
    }


    /** A SUPP-- table: AE twice, DM, a blank, an unknown domain and lower case. */
    private static IDataTable supp()
    {
        return MockTable.of().name("SUPPQUAL").col("RDOMAIN", "AE", "AE", "DM", "", "ZZ", "ae")
                .col("QNAM", "AESPID", "AEXTRA", "ETHNIC", "AESPID", "AESPID", "AEGRPID").build();
    }


    private static List<Object> perRow(MetadataProvider aProvider, @Nullable List<String> aCore)
    {
        IDataTable t = supp();
        EvalRun run = EvalRun
                .fullRange(EvaluationContext.builder().table(t).libraryProvider(aProvider).build());
        Vector rdomain = rdomainOf(t);
        Vector out = ReferencedLibraryVariables.evaluate(run,
                Arrays.asList(rdomain, aCore == null ? null : ConstVector.of(aCore)));
        return java.util.stream.IntStream.range(0, (int) t.getRowCount())
                .mapToObj(r -> out.value(r).present()).toList();
    }


    private static Vector rdomainOf(IDataTable aTable)
    {
        return new net.cumba.corej.core.expr.eval.ColumnVector("RDOMAIN",
                aTable.getColumn("RDOMAIN"), DataValueType.STRING);
    }


    @Test
    void eachRowAnswersItsOwnParentsVariablesOfThoseCores()
    {
        List<Object> rows = perRow(provider(), List.of("Perm"));
        assertEquals(List.of("AESPID", "AEGRPID"), rows.get(0));
        assertEquals(List.of("AESPID", "AEGRPID"), rows.get(1));
        assertEquals(List.of("ETHNIC"), rows.get(2));
        // a blank value and a domain the IG does not hold: the empty list, never a SKIP
        assertEquals(List.of(), rows.get(3));
        assertEquals(List.of(), rows.get(4));
        // the value names a domain, case-folded as a dataset's own domain is
        assertEquals(List.of("AESPID", "AEGRPID"), rows.get(5));
        // rows naming the same parent share one answer
        assertSame(rows.get(0), rows.get(1));
    }


    @Test
    void withoutCoreEveryVariableOfTheParent()
    {
        assertEquals(List.of("STUDYID", "AETERM", "AESPID", "AEGRPID"),
                perRow(provider(), null).get(0));
    }


    @Test
    void oneLibraryQuestionPerDistinctValue()
    {
        AtomicInteger asked = new AtomicInteger();
        MetadataProvider base = provider();
        MetadataProvider counting = (MetadataProvider) Proxy
                .newProxyInstance(getClass().getClassLoader(), new Class<?>[]
                {
                        MetadataProvider.class
                }, (p, m, a) ->
                {
                    if (m.getName().startsWith("getColumnOrder"))
                    {
                        asked.incrementAndGet();
                    }
                    try
                    {
                        return m.invoke(base, a);
                    }
                    catch (InvocationTargetException e)
                    {
                        throw e.getCause();
                    }
                });
        perRow(counting, List.of("Perm"));
        // AE (twice, and once as "ae"), DM and ZZ: three distinct domains, the blank none
        assertEquals(3, asked.get());
    }


    @Test
    void noLibrarySkips()
    {
        IDataTable t = supp();
        EvalRun run = EvalRun.fullRange(EvaluationContext.builder().table(t).build());
        Vector rdomain = rdomainOf(t);
        assertThrows(UnusableProviderAnswerException.class,
                () -> ReferencedLibraryVariables.evaluate(run, Arrays.asList(rdomain, null)));
    }

    // ------------------------------------------------------------------ through a rule


    private static Rule rule(String aCheck)
    {
        String json = """
                {"rules": {"R-1": {
                  "Core": {"Id": "R-1", "Status": "Published", "Version": "1"},
                  "Executability": "Fully Executable",
                  "Sensitivity": "Record",
                  "Scope": {"Domains": {"Include": ["ALL"]}},
                  "Check": {"expression": "%s"},
                  "Outcome": {"Message": "m", "Output_Variables": ["RDOMAIN", "QNAM"]}}}}
                """.formatted(aCheck.replace("\"", "\\\""));
        try
        {
            return RulePackageLoader.loadFromString(json).getRules().get("R-1");
        }
        catch (IOException e)
        {
            throw new AssertionError(e);
        }
    }


    @Test
    void theSuppSubCase_aQnamNamingAPermissibleVariableOfItsParent()
    {
        Rule r = rule("QNAM in referenced_library_variables(RDOMAIN, core=[\"Perm\"])");
        assertNull(r.getLoadError(), r.getLoadError());
        RuleExecutionResult res = RuleRunnerCalls.execute(r, supp(), _ -> null, "SUPPQUAL",
                provider(), null, null);
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(), res.getStatusMessage());
        // rows 0 (AE AESPID), 2 (DM ETHNIC), 5 (ae AEGRPID); not the blank / ZZ / AEXTRA rows
        assertEquals(3, res.getViolations().size());
    }


    @Test
    void coreIsAStaticListOfTheCoreVocabulary()
    {
        Rule bad = rule("QNAM in referenced_library_variables(RDOMAIN, core=[\"XX\"])");
        assertNotNull(bad.getLoadError());
        assertTrue(bad.getLoadError().contains("core"), bad.getLoadError());
        Rule literalName = rule("QNAM in referenced_library_variables(\"AE\")");
        assertNotNull(literalName.getLoadError(), "name is a column reference");
    }
}
