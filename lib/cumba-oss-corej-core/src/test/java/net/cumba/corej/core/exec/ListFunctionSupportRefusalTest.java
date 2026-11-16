package net.cumba.corej.core.exec;

import static net.cumba.datatable.testkit.TestMetadataFixtures.column;
import static net.cumba.datatable.testkit.TestMetadataFixtures.lib;
import static net.cumba.datatable.testkit.TestMetadataFixtures.table;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.LogRecord;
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
 * {@link ListFunctionSupport}: a library read the provider refuses for the dataset's placement is
 * logged at {@code INFO} — the rule id, the function and the refusal, "rule will be skipped" —
 * before the skip is thrown; and the context-free {@code placementOf} of a provider binding no
 * CDASH IG is the undeclared placement of the domain.
 */
class ListFunctionSupportRefusalTest
{

    private static MetadataProvider library()
    {
        var ae = table("AE").label("Adverse Events").className("Events")
                .column(column("STUDYID", 0, DataValueType.STRING).core("Req").build()).build();
        return new MetadataLibraryProvider(lib("study").meta(MetadataKeys.STANDARD_NAME, "sdtmig")
                .meta(MetadataKeys.STANDARD_VERSION, "3-4").table(ae).build());
    }


    /** The library, refusing every read. */
    private static MetadataProvider refusing()
    {
        MetadataProvider base = library();
        return (MetadataProvider) Proxy.newProxyInstance(
                ListFunctionSupportRefusalTest.class.getClassLoader(), new Class<?>[]
                {
                        MetadataProvider.class
                }, (p, m, a) ->
                {
                    if ("libraryReadRefusal".equals(m.getName()))
                    {
                        return "AE is not served";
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


    @Test
    void aRefusedReadIsLoggedBeforeTheSkip()
    {
        IDataTable ae = MockTable.of().name("AE").col("STUDYID", "S1").build();
        EvalRun run = EvalRun
                .fullRange(EvaluationContext.builder().table(ae).ruleId("R-LOG").build());
        try (LoggerCapture log = LoggerCapture.attach(ListFunctionSupport.class.getName()))
        {
            assertThrows(UnusableProviderAnswerException.class,
                    () -> ListFunctionSupport.refuseOrAnswer(run, "library_variables", refusing(),
                            LibraryRead.DOMAIN_FIELDS, "AE", CdashPlacement.undeclared("AE")));
            List<LogRecord> info = log.records().stream().filter(r -> r.getLevel() == Level.INFO)
                    .toList();
            assertEquals(1, info.size(), info::toString);
            assertEquals("[{0}] {1}: {2} — rule will be skipped", info.get(0).getMessage());
            assertEquals(List.of("R-LOG", "library_variables", "AE is not served"),
                    Arrays.stream(info.get(0).getParameters()).map(String::valueOf).toList());
        }
    }


    @Test
    void theContextFreePlacementOfAnUnboundProviderIsTheUndeclaredDomain()
    {
        IDataTable ae = MockTable.of().name("AE").col("STUDYID", "S1").build();
        CdashPlacement placement = ListFunctionSupport.placementOf(ae, " ae ", library());
        assertEquals("AE", placement.domain());
        assertFalse(placement.roster().isBound());
    }
}
