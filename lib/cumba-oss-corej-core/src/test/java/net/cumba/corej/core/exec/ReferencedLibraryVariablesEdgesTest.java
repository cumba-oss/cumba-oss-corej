package net.cumba.corej.core.exec;

import static net.cumba.datatable.testkit.TestMetadataFixtures.column;
import static net.cumba.datatable.testkit.TestMetadataFixtures.lib;
import static net.cumba.datatable.testkit.TestMetadataFixtures.table;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * {@link ReferencedLibraryVariables} edges: a MISSING name cell asks the library nothing (as a
 * blank one does), and every empty answer — a blank value, a domain the IG does not hold, a domain
 * whose field list the provider refuses — is the one shared empty instance the class keeps, so a
 * run of such rows folds to one set.
 */
class ReferencedLibraryVariablesEdgesTest
{

    /** AE: STUDYID Req, AETERM Req; DM: STUDYID Req, ETHNIC Perm. */
    private static MetadataProvider library()
    {
        var ae = table("AE").label("Adverse Events").className("Events")
                .column(column("STUDYID", 0, DataValueType.STRING).core("Req").build())
                .column(column("AETERM", 1, DataValueType.STRING).core("Req").build()).build();
        var dm = table("DM").label("Demographics").className("Special-Purpose")
                .column(column("STUDYID", 0, DataValueType.STRING).core("Req").build())
                .column(column("ETHNIC", 1, DataValueType.STRING).core("Perm").build()).build();
        return new MetadataLibraryProvider(lib("study").meta(MetadataKeys.STANDARD_NAME, "sdtmig")
                .meta(MetadataKeys.STANDARD_VERSION, "3-4").table(ae).table(dm).build());
    }


    /**
     * The library, counting the variable-list questions into {@code aAsked} and refusing DM's field
     * list (a CDASH IG's scenario-only domain answers so).
     */
    private static MetadataProvider observed(List<String> aAsked)
    {
        MetadataProvider base = library();
        return (MetadataProvider) Proxy.newProxyInstance(
                ReferencedLibraryVariablesEdgesTest.class.getClassLoader(), new Class<?>[]
                {
                        MetadataProvider.class
                }, (p, m, a) ->
                {
                    if (m.getName().startsWith("getColumnOrder"))
                    {
                        aAsked.add(String.valueOf(a[0]));
                    }
                    if ("libraryReadRefusal".equals(m.getName()) && "DM".equals(a[1]))
                    {
                        return "DM's fields are not served";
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
    }


    private static List<Object> perRow(MetadataProvider aProvider, String... aDomains)
    {
        IDataTable t = MockTable.of().name("SUPPQUAL").col("RDOMAIN", aDomains).build();
        EvalRun run = EvalRun
                .fullRange(EvaluationContext.builder().table(t).libraryProvider(aProvider).build());
        Vector rdomain = new net.cumba.corej.core.expr.eval.ColumnVector("RDOMAIN",
                t.getColumn("RDOMAIN"), DataValueType.STRING);
        Vector out = ReferencedLibraryVariables.evaluate(run, Arrays.asList(rdomain, null));
        List<Object> rows = new ArrayList<>();
        for (int r = 0; r < t.getRowCount(); r++)
        {
            rows.add(out.value(r).present());
        }
        return rows;
    }


    /** A missing name cell answers the empty list without a library question. */
    @Test
    void aMissingNameCellAsksTheLibraryNothing()
    {
        List<String> asked = new ArrayList<>();
        List<Object> rows = perRow(observed(asked), null, "AE");
        assertEquals(List.of(), rows.get(0));
        assertEquals(List.of("STUDYID", "AETERM"), rows.get(1));
        assertEquals(List.of("AE"), asked, "one question, for AE only");
    }


    /**
     * A blank value, a domain the IG does not hold and a refused domain all answer the ONE empty
     * instance.
     */
    @Test
    void everyEmptyAnswerIsTheOneSharedInstance()
    {
        List<String> asked = new ArrayList<>();
        List<Object> rows = perRow(observed(asked), "", "ZZ", "DM", null);
        assertEquals(List.of(), rows.get(0));
        assertSame(rows.get(0), rows.get(1), "a domain the IG does not hold");
        assertSame(rows.get(0), rows.get(2), "a domain whose field list is refused");
        assertSame(rows.get(0), rows.get(3), "a missing value");
        assertEquals(List.of("ZZ"), asked, "the refused DM is never asked for its variables");
    }
}
