package net.cumba.corej.core.exec;

import static net.cumba.datatable.testkit.TestMetadataFixtures.codelist;
import static net.cumba.datatable.testkit.TestMetadataFixtures.column;
import static net.cumba.datatable.testkit.TestMetadataFixtures.lib;
import static net.cumba.datatable.testkit.TestMetadataFixtures.table;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.metadata.MetadataKeys;
import net.cumba.corej.core.metadata.MetadataLibraryProvider;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * Edges of {@link LibraryLists} the run-level tests leave open: the column-order read called with
 * the {@code core} argument only, the SKIP text naming the NAMED domain, the INFO line each SKIP
 * path writes (the operator's only trace of why a rule skipped), and the cause of an empty model
 * walk on a dataset with no domain.
 */
class LibraryListsEdgesTest
{

    /** An SDTM-shaped library with MH (Req, Perm) and one extensible codelist. */
    private static MetadataProvider provider()
    {
        var mh = table("MH").label("Medical History").className("Events")
                .column(column("STUDYID", 0, DataValueType.STRING).core("Req").build())
                .column(column("MHCAT", 1, DataValueType.STRING).core("Perm").build()).build();
        var cl = codelist("EXT").meta(MetadataKeys.CODELIST_SUBMISSION_VALUE, "EXT")
                .extensible(true).entry("X", "X decode", "CX0").build();
        return new MetadataLibraryProvider(lib("study").meta(MetadataKeys.STANDARD_NAME, "sdtmig")
                .meta(MetadataKeys.STANDARD_VERSION, "3-4").table(mh).codelist(cl).build());
    }


    private static EvalRun run(IDataTable aTable)
    {
        return EvalRun.fullRange(
                EvaluationContext.builder().table(aTable).libraryProvider(provider()).build());
    }


    private static IDataTable mh()
    {
        return MockTable.of().name("MH").col("STUDYID", "S1").col("MHCAT", "C").build();
    }


    /** The INFO records {@link LibraryLists} writes while {@code aCall} runs. */
    private static List<String> infoLines(Runnable aCall)
    {
        List<String> lines = new ArrayList<>();
        Handler handler = new Handler()
        {

            @Override
            public void publish(LogRecord aRecord)
            {
                if (aRecord.getLevel().intValue() >= Level.INFO.intValue())
                {
                    lines.add(java.text.MessageFormat.format(aRecord.getMessage(),
                            aRecord.getParameters()));
                }
            }


            @Override
            public void flush()
            {
                // nothing buffered
            }


            @Override
            public void close()
            {
                // nothing held
            }
        };
        Logger juli = Logger.getLogger(LibraryLists.class.getName());
        Level previous = juli.getLevel();
        juli.addHandler(handler);
        juli.setLevel(Level.ALL);
        try
        {
            aCall.run();
        }
        finally
        {
            juli.removeHandler(handler);
            juli.setLevel(previous);
        }
        return lines;
    }


    private static void assertSkips(Supplier<Vector> aCall)
    {
        assertThrows(UnusableProviderAnswerException.class, aCall::get);
    }


    /**
     * Called with the {@code core} argument alone (no {@code library_domain} slot), the read is the
     * dataset's own domain's, filtered by core.
     */
    @Test
    void aCoreOnlyCallReadsTheDatasetsOwnDomain()
    {
        Vector v = LibraryLists.columnOrderFromLibrary(run(mh()),
                List.of(ConstVector.of(List.of("Perm"))));
        assertEquals(List.of("MHCAT"), v.value(0).present());
    }


    /** A named domain the library lacks SKIPs naming THAT domain, not the dataset. */
    @Test
    void theSkipNamesTheNamedDomain()
    {
        UnusableProviderAnswerException e = assertThrows(UnusableProviderAnswerException.class,
                () -> LibraryLists.columnOrderFromLibrary(run(mh()),
                        Arrays.asList(null, ConstVector.of("ZZ"))));
        assertTrue(e.getMessage().contains("domain ZZ"), e.getMessage());
    }


    /** A blank {@code library_domain=} SKIPs and says so in the log. */
    @Test
    void aBlankLibraryDomainIsLoggedAsTheSkipsReason()
    {
        List<String> lines = infoLines(() -> assertSkips(() -> LibraryLists
                .columnOrderFromLibrary(run(mh()), Arrays.asList(null, ConstVector.of("")))));
        assertTrue(lines.stream().anyMatch(l -> l.contains("library_domain= names no domain")),
                lines::toString);
    }


    /** An extensibility the library cannot resolve SKIPs and says so in the log. */
    @Test
    void anUnresolvedExtensibilityIsLoggedAsTheSkipsReason()
    {
        List<String> lines = infoLines(() -> assertSkips(() -> LibraryLists.codelistTerms(run(mh()),
                Arrays.asList(ConstVector.of(List.of("ZZZ")), ConstVector.of("codelist"),
                        ConstVector.of("extensible")))));
        assertTrue(lines.stream().anyMatch(l -> l.contains("resolved no extensibility")),
                lines::toString);
    }


    /**
     * A dataset whose domain resolves to nothing has no library column order, and when the library
     * names its standard datasets the SKIP blames the INPUT: no library defines a blank domain.
     */
    @Test
    void aBlankDomainsEmptyOrderIsUnresolvedInput()
    {
        IDataTable nameless = MockTable.of().name("").col("X", "1").build();
        MetadataProvider namesDatasets = new NamingProvider();
        UnusableProviderAnswerException e = assertThrows(UnusableProviderAnswerException.class,
                () -> LibraryLists.columnOrderFromLibrary(EvalRun.fullRange(EvaluationContext
                        .builder().table(nameless).libraryProvider(namesDatasets).build()),
                        List.of()));
        assertEquals(ProviderSkipCause.INPUT_UNRESOLVED, e.skipCause(), e.getMessage());
    }

    /** A library that names its standard datasets (MH) and holds no column order. */
    private static final class NamingProvider implements MetadataProvider
    {

        @Override
        public List<String> getStandardDatasetNames()
        {
            return List.of("MH");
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
        public List<String> getCodelistTerms(String codelistCode)
        {
            return List.of();
        }


        @Override
        public java.util.Map<String, String> getVariableMetadata(String domain, String variable)
        {
            return java.util.Map.of();
        }


        @Override
        public List<java.util.Map<String, String>> getDomainVariables(String domain)
        {
            return List.of();
        }


        @Override
        public java.util.Map<String, String> getDatasetMetadata(String domain)
        {
            return java.util.Map.of();
        }


        @Override
        public java.util.Optional<Boolean> isCodelistExtensible(String codelistName)
        {
            return java.util.Optional.empty();
        }


        @Override
        public String getStandard()
        {
            return "sdtmig";
        }
    }

    /** A dataset whose domain resolves to nothing: the empty model walk's cause is the input. */
    @Test
    void anEmptyModelWalkWithoutADomainIsUnresolvedInput()
    {
        IDataTable nameless = MockTable.of().name("").col("X", "1").build();
        assertEquals(ProviderSkipCause.INPUT_UNRESOLVED,
                LibraryLists.emptyModelWalkCause(provider(), nameless, _ -> null));
    }

}
