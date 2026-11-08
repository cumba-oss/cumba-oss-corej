package net.cumba.corej.core.metadata;

import static net.cumba.datatable.testkit.TestMetadataFixtures.codelist;
import static net.cumba.datatable.testkit.TestMetadataFixtures.column;
import static net.cumba.datatable.testkit.TestMetadataFixtures.lib;
import static net.cumba.datatable.testkit.TestMetadataFixtures.table;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.LibraryLists;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleExecutionStatus;
import net.cumba.corej.core.exec.RuleRunnerCalls;
import net.cumba.corej.core.expr.eval.ConstVector;
import net.cumba.corej.core.expr.eval.EvalRun;
import net.cumba.corej.core.expr.eval.UnusableProviderAnswerException;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.metadata.ICodeList;
import net.cumba.datatable.metadata.IMetadataLibrary;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.DataValueType;
import org.junit.jupiter.api.Test;

/**
 * G-516 ({@code PLAN-corej-engine-pack-l-gaps} P1, EP-D3, §10.1 M-b / L-a): the by-name
 * extensibility read
 * {@code codelist_terms(codelists=[…], level="codelist", returntype="extensible")} over a real
 * {@link MetadataLibraryProvider} (no Mockito).
 *
 * <ul>
 * <li>the answer is a one-element list holding the <b>string</b> {@code "true"} / {@code "false"}
 * (L-a: {@code codelist_terms} types as {@code list<string>});</li>
 * <li>several codelists answer the flag of their union exactly as {@code var_codelist_extensible}
 * answers a field bound to several codelists (G-515 MC-D3: a member that is a subset of ONE earlier
 * member takes no part; otherwise any-of; an unspecified flag reads extensible);</li>
 * <li>a codelist the bound CT does not hold SKIPs the read (fail-closed), never contributes nothing
 * to the union;</li>
 * <li>{@code level="term"} with {@code returntype="extensible"} is a load error.</li>
 * </ul>
 *
 * <p>
 * Fixture: {@code PAR} ext ({@code A}, {@code B}, {@code C}); {@code SUB} ext, a subset of PAR
 * ({@code B}, {@code C}); {@code NE1} non-ext ({@code X}); {@code NES} ext, NE1's terms
 * ({@code X}); {@code EXT} ext ({@code X}, {@code Y}); {@code NEK} non-ext ({@code K}); {@code NEL}
 * non-ext ({@code L}); {@code EKL} ext ({@code K}, {@code L}); {@code UNF} with no published flag
 * ({@code U}). {@code ZZZ} names no codelist.
 * </p>
 */
class CodelistTermsExtensibleTest
{

    private static ICodeList cl(String aName, @org.jspecify.annotations.Nullable Boolean aExt,
            String... aValues)
    {
        var b = codelist(aName).meta(MetadataKeys.CODELIST_SUBMISSION_VALUE, aName);
        if (aExt != null)
        {
            b.extensible(aExt);
        }
        for (int i = 0; i < aValues.length; i++)
        {
            b.entry(aValues[i], aValues[i] + " decode", "C" + aName + i);
        }
        return b.build();
    }


    private static IMetadataLibrary library()
    {
        var l = lib("study").meta(MetadataKeys.STANDARD_NAME, "sdtmig")
                .meta(MetadataKeys.STANDARD_VERSION, "3-4")
                .table(table("D").label("Fixture").className("Findings")
                        .column(column("V1", 0, DataValueType.STRING).label("V1").build()).build());
        for (ICodeList c : List.of(cl("PAR", true, "A", "B", "C"), cl("SUB", true, "B", "C"),
                cl("NE1", false, "X"), cl("NES", true, "X"), cl("EXT", true, "X", "Y"),
                cl("NEK", false, "K"), cl("NEL", false, "L"), cl("EKL", true, "K", "L"),
                cl("UNF", null, "U")))
        {
            l.codelist(c);
        }
        return l.build();
    }


    private static MetadataProvider provider()
    {
        return new MetadataLibraryProvider(library());
    }


    /** Runs {@code codelist_terms(codelists=aNames, level=aLevel, returntype="extensible")}. */
    private static Object read(MetadataProvider aProvider, String aLevel, String... aNames)
    {
        IDataTable t = MockTable.of().col("V1", "x").name("D").build();
        return LibraryLists.codelistTerms(
                EvalRun.fullRange(
                        EvaluationContext.builder().table(t).libraryProvider(aProvider).build()),
                Arrays.asList(ConstVector.of(List.of(aNames)), ConstVector.of(aLevel),
                        ConstVector.of("extensible")))
                .value(0).present();
    }


    private static Object read(String... aNames)
    {
        return read(provider(), "codelist", aNames);
    }

    // ------------------------------------------------------------------
    // One codelist
    // ------------------------------------------------------------------


    @Test
    void oneCodelistAnswersItsFlagAsAOneElementStringList()
    {
        assertEquals(List.of("false"), read("NE1"));
        assertEquals(List.of("true"), read("EXT"));
        // the value is the STRING "true", never a Boolean (L-a)
        assertTrue(((List<?>) read("EXT")).get(0) instanceof String);
    }


    @Test
    void anUnpublishedFlagReadsExtensible()
    {
        assertEquals(List.of("true"), read("UNF"));
    }

    // ------------------------------------------------------------------
    // Several codelists: G-515 MC-D3, the semantics of var_codelist_extensible
    // ------------------------------------------------------------------


    @Test
    void aSubsetOfOneEarlierMemberTakesNoPartInTheFlag()
    {
        // NES (ext) holds only NE1's terms: NE1 governs, the union is non-extensible
        assertEquals(List.of("false"), read("NE1", "NES"));
        // reversed, NES is first and governs: extensible
        assertEquals(List.of("true"), read("NES", "NE1"));
    }


    @Test
    void anIndependentExtensibleMemberMakesTheUnionExtensible()
    {
        assertEquals(List.of("true"), read("NE1", "EXT"));
        // EKL is a subset of the UNION of NEK and NEL, but of neither alone: it counts
        assertEquals(List.of("true"), read("NEK", "NEL", "EKL"));
        assertEquals(List.of("false"), read("NEK", "NEL"));
    }


    @Test
    void aRepeatedNameIsOneMember()
    {
        assertEquals(List.of("false"), read("NE1", "NE1"));
        assertEquals(List.of("true"), read("PAR", "SUB", "PAR"));
    }

    // ------------------------------------------------------------------
    // Fail-closed: an unknown codelist SKIPs
    // ------------------------------------------------------------------


    @Test
    void aCodelistTheBoundCtDoesNotHoldSkipsTheRead()
    {
        assertThrows(UnusableProviderAnswerException.class, () -> read("ZZZ"));
        // not "the union of the members that resolve": one unknown member SKIPs the read
        assertThrows(UnusableProviderAnswerException.class, () -> read("NE1", "ZZZ"));
        assertThrows(UnusableProviderAnswerException.class, () -> read("ZZZ", "EXT"));
    }


    @Test
    void theProviderAnswersEmptyForAnUnknownMemberAndTheFlagOtherwise()
    {
        MetadataProvider p = provider();
        assertEquals(Optional.of(false), p.isCodelistListExtensible(List.of("NE1", "NES")));
        assertEquals(Optional.of(true), p.isCodelistListExtensible(List.of("NE1", "EXT")));
        assertEquals(Optional.empty(), p.isCodelistListExtensible(List.of("NE1", "ZZZ")));
        assertEquals(Optional.empty(), p.isCodelistListExtensible(List.of()));
    }


    /**
     * §10.1 M-b: the new accessor has no silent default — a provider that does not implement it
     * throws, so a decorator that forgot to forward it is loud, never a silent SKIP.
     */
    @Test
    void theInterfaceDefaultRefusesInsteadOfAnswering()
    {
        MetadataProvider leaf = new net.cumba.corej.core.exec.StubMetadataProvider();
        assertThrows(UnsupportedOperationException.class,
                () -> leaf.isCodelistListExtensible(List.of("NE1")));
    }

    // ------------------------------------------------------------------
    // Through a rule: load-time vocabulary and the end-to-end verdict
    // ------------------------------------------------------------------


    private static Rule rule(String aCheck)
    {
        String json = "{\"rules\":{\"R1\":{\"Core\":{\"Id\":\"R1\"},\"Sensitivity\":\"Record\","
                + "\"Check\":{\"expression\":\"" + aCheck.replace("\"", "\\\"") + "\"},"
                + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"V1\"]}}}}";
        try
        {
            return RulePackageLoader.loadFromString(json).getRules().get("R1");
        }
        catch (Exception e)
        {
            throw new AssertionError(e);
        }
    }


    @Test
    void termLevelWithExtensibleIsALoadError()
    {
        Rule r = rule("\"true\" in codelist_terms(codelists=[\"NE1\"], level=\"term\","
                + " returntype=\"extensible\")");
        assertNotNull(r.getLoadError(), "level=term + returntype=extensible must not load");
        assertTrue(r.getLoadError().contains("extensible"), r.getLoadError());
    }


    @Test
    void codelistLevelWithExtensibleLoadsAndRunsTheFlagFirstForm()
    {
        // the flag-first form of the CT entries (owner EQ-1 (a)): report a value outside a
        // NON-extensible codelist; an extensible one is silent
        String nonExt = "\"false\" in codelist_terms(codelists=[\"NE1\"], level=\"codelist\","
                + " returntype=\"extensible\") and V1 not in codelist_terms(codelists=[\"NE1\"],"
                + " level=\"term\", returntype=\"value\")";
        Rule r = rule(nonExt);
        assertNull(r.getLoadError(), r.getLoadError());
        IDataTable t = MockTable.of().col("V1", "X", "Q").name("D").build();
        RuleExecutionResult res = RuleRunnerCalls.execute(r, t, _ -> null, "D", provider(), null,
                null);
        assertEquals(RuleExecutionStatus.EXECUTED, res.getStatus(), res.getStatusMessage());
        assertEquals(1, res.getViolations().size(), "only Q is outside the non-extensible NE1");

        Rule ext = rule(nonExt.replace("NE1", "EXT"));
        RuleExecutionResult silent = RuleRunnerCalls.execute(ext, t, _ -> null, "D", provider(),
                null, null);
        assertEquals(RuleExecutionStatus.EXECUTED, silent.getStatus(), silent.getStatusMessage());
        assertEquals(0, silent.getViolations().size(), "EXT is extensible: no finding");

        Rule unknown = rule(
                nonExt.replace("[\"NE1\"], level=\"codelist\"", "[\"ZZZ\"], level=\"codelist\""));
        RuleExecutionResult skipped = RuleRunnerCalls.execute(unknown, t, _ -> null, "D",
                provider(), null, null);
        assertEquals(RuleExecutionStatus.SKIPPED, skipped.getStatus(),
                "an unknown codelist SKIPs the extensible read: " + skipped.getStatusMessage());
    }
}
