package net.cumba.corej.core.exec;

import static net.cumba.datatable.testkit.TestMetadataFixtures.column;
import static net.cumba.datatable.testkit.TestMetadataFixtures.lib;
import static net.cumba.datatable.testkit.TestMetadataFixtures.table;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.List;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.LoggerCapture;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * {@code get_column_order_from_library(core=…)} on a structure-keyed (ADaM) run: the {@code core=}
 * filter is not served there, so the read SKIPs — and says why in the run log.
 */
class LibraryListsStructureKeyedCoreTest
{

    /** An SDTM library for MH, answering every read but claiming structure-keyed variables. */
    private static MetadataProvider structureKeyed()
    {
        var mh = table("MH").label("Medical History").className("Events")
                .column(column("STUDYID", 0, DataValueType.STRING).core("Req").build())
                .column(column("MHCAT", 1, DataValueType.STRING).core("Perm").build()).build();
        MetadataProvider delegate = new MetadataLibraryProvider(
                lib("study").meta(MetadataKeys.STANDARD_NAME, "sdtmig")
                        .meta(MetadataKeys.STANDARD_VERSION, "3-4").table(mh).build());
        return (MetadataProvider) Proxy.newProxyInstance(MetadataProvider.class.getClassLoader(),
                new Class<?>[]
                {
                        MetadataProvider.class
                }, (proxy, method, args) ->
                {
                    if ("supportsStructureKeyedVariables".equals(method.getName()))
                    {
                        return true;
                    }
                    try
                    {
                        return method.invoke(delegate, args);
                    }
                    catch (InvocationTargetException e)
                    {
                        throw e.getCause();
                    }
                });
    }


    /**
     * A {@code core=} read on a structure-keyed run is unusable (the SKIP) and the INFO line names
     * the function and the reason.
     */
    @Test
    void aCoreFilterOnAStructureKeyedRunSkipsAndLogsWhy()
    {
        IDataTable mh = MockTable.of().name("MH").col("STUDYID", "S1").col("MHCAT", "C").build();
        EvalRun run = EvalRun.fullRange(
                EvaluationContext.builder().table(mh).libraryProvider(structureKeyed()).build());
        try (LoggerCapture capture = LoggerCapture.attach(LibraryLists.class.getName()))
        {
            UnusableProviderAnswerException e = assertThrows(UnusableProviderAnswerException.class,
                    () -> LibraryLists.columnOrderFromLibrary(run,
                            List.of(ConstVector.of(List.of("Perm")))));
            assertTrue(e.getMessage().contains("structure-keyed"), e.getMessage());
            List<String> lines = capture.records().stream()
                    .map(r -> java.text.MessageFormat.format(r.getMessage(), r.getParameters()))
                    .filter(l -> l.contains("core= is not served on a structure-keyed (ADaM) run"))
                    .toList();
            assertEquals(1, lines.size(), capture.records()::toString);
        }
    }
}
