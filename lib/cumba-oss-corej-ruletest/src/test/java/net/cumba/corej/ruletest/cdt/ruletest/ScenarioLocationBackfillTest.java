package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.exec.Violation;
import net.cumba.datatable.report.Severity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Coverage for {@link ScenarioLocationBackfill}'s in-place text insertion: directives land in the
 * canonical position, comments and data rows are preserved verbatim, the skip rules hold, and a
 * re-run replaces rather than appends.
 */
class ScenarioLocationBackfillTest
{

    /**
     * The column the run on {@code aScenario}'s primary reads the sequence from — what the factory
     * hands the back-fill from {@code EvalOutcome.sequenceColumn()} (SRI-D12).
     */
    private static ViolationLocationCheck.SequenceColumn sequenceColumn(RuleTestScenario aScenario)
    {
        return aScenario.primaryTable() == null ? ViolationLocationCheck.SequenceColumn.NONE
                : ScenarioRunner.sequenceColumnOf(aScenario.primaryTable(),
                        ScenarioRunner.engineDomainOf(aScenario));
    }

    private static final String VIOLATION = """
            #!RuleTest
            #test CORE-1 expect=violation domain=AE
            # Rule:Description: keep me verbatim
            #note "a note"
            dataset AE
            col USUBJID type=Char
            col AESEQ   type=Num
            ---
            001 |    1
            002 |    2
            ---
            """;

    private static Path write(Path aDir, String aContent) throws IOException
    {
        Path f = aDir.resolve("scenario.cdt");
        Files.writeString(f, aContent);
        return f;
    }


    @Test
    void valueBased_insertsDirectives_preservingCommentsAndData(@TempDir Path dir)
        throws IOException
    {
        Path f = write(dir, VIOLATION);
        RuleTestScenario s = RuleTestCdt.parse(VIOLATION, f.toString(), null);
        Violation v = new Violation(0, Map.of(), "001", "1", Map.of(), null, null);

        ScenarioLocationBackfill.run(f, s, List.of(v), 1, false, true, sequenceColumn(s));

        String out = Files.readString(f);
        assertTrue(out.contains("#expectViolationCount 1"), out);
        assertTrue(out.contains("#expectViolationAt row=1"), out);
        // Comment and data rows survive verbatim (the round-trip writer would have
        // dropped/reformatted
        // these — text insertion must not).
        assertTrue(out.contains("# Rule:Description: keep me verbatim"), out);
        assertTrue(out.contains("001 |    1"), out);
        // Directives sit between the prelude and the dataset block.
        assertTrue(out.indexOf("#expectViolationCount") < out.indexOf("dataset AE"), out);
        assertTrue(out.indexOf("#note") < out.indexOf("#expectViolationCount"), out);
        // The result re-parses cleanly and verifies against the same violation.
        RuleTestScenario reparsed = RuleTestCdt.parse(out, f.toString(), null);
        assertTrue(ViolationLocationCheck.verify(reparsed, List.of(v), 1, false, s.primaryTable())
                .pass());
    }


    /**
     * ⛔⛔ <b>F6 — a back-fill run must not erase a {@code severity=} pin, and must not lose
     * {@code #runLevel}.</b>
     *
     * <p>
     * {@link ScenarioLocationBackfill} <em>strips</em> every {@code #expectViolationAt} line and
     * re-emits from {@link ViolationLocationCheck#toExpectations}, which did not carry the
     * violation's level — so one opt-in run would have deleted every {@code severity=} pin in the
     * corpus. Nothing would have gone red: a {@code null} expected severity means "not pinned", so
     * the weakened fixture still passes. This test is the pin on the pin.
     * </p>
     */
    @Test
    void backfillRoundTripsTheSeverityPinAndTheRunLevel(@TempDir Path dir) throws IOException
    {
        String pinned = """
                #!RuleTest
                #test CORE-1 expect=violation domain=AE
                #runLevel Info
                #expectViolationCount 2
                #expectViolationAt row=1 severity=ERROR
                #expectViolationAt row=2 severity=INFO
                dataset AE
                col USUBJID type=Char
                col AESEQ   type=Num
                ---
                001 |    1
                002 |    2
                ---
                """;
        Path f = write(dir, pinned);
        RuleTestScenario s = RuleTestCdt.parse(pinned, f.toString(), null);
        assertEquals(Severity.INFO, s.getRunLevel(), "fixture must carry the run level");

        List<Violation> observed = List.of(
                new Violation(0, Map.of(), "001", "1", Map.of(), Severity.ERROR, null),
                new Violation(1, Map.of(), "002", "2", Map.of(), Severity.INFO, null));
        ScenarioLocationBackfill.run(f, s, observed, 2, false, true, sequenceColumn(s));

        String out = Files.readString(f);
        assertEquals(2, out.split("severity=", -1).length - 1,
                () -> "both severity pins must survive the back-fill:\n" + out);
        assertTrue(out.contains("#runLevel Info"),
                () -> "#runLevel is not an #expectViolation* line and must survive verbatim:\n"
                        + out);

        // ...and the rewritten fixture still verifies against the very violations it was written
        // from — a pin that no longer discriminates would pass this too, which is why the count of
        // `severity=` tokens above is asserted separately.
        RuleTestScenario reparsed = RuleTestCdt.parse(out, f.toString(), null);
        assertTrue(ViolationLocationCheck.verify(reparsed, observed, 2, false, s.primaryTable())
                .pass(), out);

        // The teeth: the re-emitted pins still REJECT the wrong level.
        List<Violation> swapped = List.of(
                new Violation(0, Map.of(), "001", "1", Map.of(), Severity.INFO, null),
                new Violation(1, Map.of(), "002", "2", Map.of(), Severity.ERROR, null));
        assertFalse(
                ViolationLocationCheck.verify(reparsed, swapped, 2, false, s.primaryTable()).pass(),
                "a back-filled severity= pin that matches anything is an erased pin with extra"
                        + " steps");
    }


    /** A single-level rule stamps no level, so no {@code severity=} is invented for it. */
    @Test
    void backfillInventsNoSeverityForAnUnstampedViolation(@TempDir Path dir) throws IOException
    {
        Path f = write(dir, VIOLATION);
        RuleTestScenario s = RuleTestCdt.parse(VIOLATION, f.toString(), null);

        ScenarioLocationBackfill.run(f, s,
                List.of(new Violation(0, Map.of(), "001", "1", Map.of(), null, null)), 1, false,
                true, sequenceColumn(s));

        String out = Files.readString(f);
        assertFalse(out.contains("severity="),
                () -> "the ~8 800 single-level fixtures must be byte-unaffected:\n" + out);
    }


    @Test
    void rerun_isIdempotent(@TempDir Path dir) throws IOException
    {
        Path f = write(dir, VIOLATION);
        RuleTestScenario s = RuleTestCdt.parse(VIOLATION, f.toString(), null);
        Violation v = new Violation(0, Map.of(), "001", "1", Map.of(), null, null);

        ScenarioLocationBackfill.run(f, s, List.of(v), 1, false, true, sequenceColumn(s));
        String first = Files.readString(f);
        // Re-parse and re-run: a second pass must replace, not append.
        RuleTestScenario s2 = RuleTestCdt.parse(first, f.toString(), null);
        ScenarioLocationBackfill.run(f, s2, List.of(v), 1, false, true, sequenceColumn(s2));
        String second = Files.readString(f);

        assertEquals(first, second);
        assertEquals(1, second.split("#expectViolationCount", -1).length - 1);
    }


    @Test
    void noViolationScenario_isUnchanged(@TempDir Path dir) throws IOException
    {
        String content = VIOLATION.replace("expect=violation", "expect=noViolation");
        Path f = write(dir, content);
        RuleTestScenario s = RuleTestCdt.parse(content, f.toString(), null);

        ScenarioLocationBackfill.run(f, s, List.of(), 0, false, true, sequenceColumn(s));

        assertEquals(content, Files.readString(f));
    }


    @Test
    void crlfFile_keepsCrlf_noMixedEndings(@TempDir Path dir) throws IOException
    {
        String crlf = VIOLATION.replace("\n", "\r\n");
        Path f = write(dir, crlf);
        RuleTestScenario s = RuleTestCdt.parse(crlf, f.toString(), null);
        Violation v = new Violation(0, Map.of(), "001", "1", Map.of(), null, null);

        ScenarioLocationBackfill.run(f, s, List.of(v), 1, false, true, sequenceColumn(s));

        String out = Files.readString(f);
        assertTrue(out.contains("#expectViolationCount 1"), out);
        // Every newline is CRLF — no lone "\n" introduced by the inserted directives.
        assertFalse(out.replace("\r\n", "").contains("\n"), "found a bare LF: " + out);
    }


    @Test
    void zeroFire_isSkipped(@TempDir Path dir) throws IOException
    {
        Path f = write(dir, VIOLATION);
        RuleTestScenario s = RuleTestCdt.parse(VIOLATION, f.toString(), null);

        // expect=violation but the rule fired nothing — writing count 0 would be invalid, so skip.
        ScenarioLocationBackfill.run(f, s, List.of(), 0, false, true, sequenceColumn(s));

        String out = Files.readString(f);
        assertEquals(VIOLATION, out);
        assertFalse(out.contains("#expectViolation"), out);
    }


    /**
     * &#9940;&#9940; <b>A back-fill run must not erase a {@code $} pin.</b> Exactly the {@code F6}
     * failure the {@code severity=} test above pins, one {@code startsWith} away and still live:
     * {@link ScenarioLocationBackfill} strips every {@code #expectViolationAt} line and re-emits
     * from {@link ViolationLocationCheck#toExpectations}, which skipped {@code $}-prefixed
     * operation results — so one opt-in {@code -Dbackfill.locations=true} run deleted all 23
     * {@code $} pins in the corpus. Before the payload-only fix nothing went red either: the
     * weakened pin fell through to a table lookup.
     */
    @Test
    void backfillRoundTripsADollarPin(@TempDir Path dir) throws IOException
    {
        String pinned = """
                #!RuleTest
                #test CORE-1 expect=violation domain=AE
                #expectViolationCount 1
                #expectViolationAt row=1 "$dataset_size"=6000000000
                dataset AE
                col USUBJID type=Char
                col AESEQ   type=Num
                ---
                001 |    1
                002 |    2
                ---
                """;
        Path f = write(dir, pinned);
        RuleTestScenario s = RuleTestCdt.parse(pinned, f.toString(), null);
        assertEquals("6000000000",
                s.getExpectedViolations().get(0).getConstraints().get("$dataset_size"),
                "fixture must carry the $ pin before the run");

        Violation v = new Violation(0, Map.of("$dataset_size", "6000000000"));
        ScenarioLocationBackfill.run(f, s, List.of(v), 1, false, true, sequenceColumn(s));

        String out = Files.readString(f);
        assertEquals(1, count(out, "$dataset_size"),
                () -> "the $ pin must survive the back-fill exactly once:\n" + out);

        // ...and it re-parses and is honoured by the checker — an emitted pin that cannot be read
        // back is worse than one that was dropped.
        RuleTestScenario reparsed = RuleTestCdt.parse(out, f.toString(), null);
        assertEquals("6000000000",
                reparsed.getExpectedViolations().get(0).getConstraints().get("$dataset_size"), out);
        assertTrue(ViolationLocationCheck.verify(reparsed, List.of(v), 1, false, s.primaryTable())
                .pass(), out);

        // The teeth: the re-emitted pin still REJECTS a violation that carries no such result.
        assertFalse(
                ViolationLocationCheck.verify(reparsed, List.of(new Violation(0, Map.of())), 1,
                        false, s.primaryTable()).pass(),
                "a back-filled $ pin that matches anything is an erased pin with extra steps");
    }


    /**
     * {@code PLAN-finding-values-record-level-only} V8 (b): the {@code nameOnly=} pin is the third
     * pin the back-fill cannot recover from the table — it must survive a run exactly as the
     * {@code $} pin does, re-parse, and keep its teeth.
     */
    @Test
    void backfillRoundTripsANameOnlyPin() throws IOException
    {
        Path dir = Files.createTempDirectory("backfill-nameonly");
        String pinned = """
                #!RuleTest
                #test CORE-1 expect=violation domain=AE
                #expectViolationCount 1
                #expectViolationAt nameOnly=AESEQ variable_name=USUBJID
                dataset AE
                col USUBJID type=Char
                col AESEQ   type=Num
                ---
                001 |    1
                002 |    2
                ---
                """;
        Path f = write(dir, pinned);
        RuleTestScenario s = RuleTestCdt.parse(pinned, f.toString(), null);
        assertEquals(List.of("AESEQ"), s.getExpectedViolations().get(0).getNameOnly());

        Violation v = new Violation(0, Map.of("variable_name", "USUBJID"), null, null, Map.of(),
                null, null, null, List.of("AESEQ"));
        ScenarioLocationBackfill.run(f, s, List.of(v), 1, false, false, sequenceColumn(s));

        String out = Files.readString(f);
        assertEquals(1, count(out, "nameOnly=AESEQ"),
                () -> "the nameOnly pin must survive the back-fill exactly once:\n" + out);
        RuleTestScenario reparsed = RuleTestCdt.parse(out, f.toString(), null);
        assertEquals(List.of("AESEQ"), reparsed.getExpectedViolations().get(0).getNameOnly(), out);
        assertTrue(ViolationLocationCheck.verify(reparsed, List.of(v), 1, false, s.primaryTable())
                .pass(), out);
        // The teeth: a violation that VALUES AESEQ again (the table cell is 1) is rejected.
        assertFalse(
                ViolationLocationCheck.verify(reparsed,
                        List.of(new Violation(0, Map.of("variable_name", "USUBJID", "AESEQ", "1"))),
                        1, false, s.primaryTable()).pass(),
                "a back-filled nameOnly pin that matches a valued column is an erased pin");
    }


    /** Occurrence count for a needle that is not a safe regex ({@code $} is a metacharacter). */
    private static int count(String aHaystack, String aNeedle)
    {
        int n = 0;
        for (int i = aHaystack.indexOf(aNeedle); i >= 0; i = aHaystack.indexOf(aNeedle,
                i + aNeedle.length()))
        {
            n++;
        }
        return n;
    }

    // ---- CJ-2 ruletest: the flag, the report lines, and the insertion point ------------------

    private static final Violation FIRST_ROW = new Violation(0, Map.of(), "001", "1", Map.of(),
            null, null);

    /** Runs {@code aRun} with {@code System.out} captured, and returns what it printed. */
    private static String stdout(IoRun aRun) throws IOException
    {
        // The JVM's own stdout, put back afterwards; this test must never close it.
        @SuppressWarnings("PMD.CloseResource")
        java.io.PrintStream original = System.out;
        java.io.ByteArrayOutputStream buffer = new java.io.ByteArrayOutputStream();
        try (java.io.PrintStream capture = new java.io.PrintStream(buffer, true,
                java.nio.charset.StandardCharsets.UTF_8))
        {
            System.setOut(capture);
            aRun.run();
        }
        finally
        {
            System.setOut(original);
        }
        return buffer.toString(java.nio.charset.StandardCharsets.UTF_8);
    }

    @FunctionalInterface
    private interface IoRun
    {

        void run() throws IOException;
    }

    @Test
    void isEnabledFollowsTheFlag()
    {
        String old = System.getProperty(ScenarioLocationBackfill.FLAG);
        try
        {
            System.setProperty(ScenarioLocationBackfill.FLAG, "true");
            assertTrue(ScenarioLocationBackfill.isEnabled());
            System.clearProperty(ScenarioLocationBackfill.FLAG);
            assertFalse(ScenarioLocationBackfill.isEnabled());
        }
        finally
        {
            if (old == null)
            {
                System.clearProperty(ScenarioLocationBackfill.FLAG);
            }
            else
            {
                System.setProperty(ScenarioLocationBackfill.FLAG, old);
            }
        }
    }


    @Test
    void eachOutcomeIsReportedOnStdout(@TempDir Path dir) throws IOException
    {
        Path f = write(dir, VIOLATION);
        RuleTestScenario s = RuleTestCdt.parse(VIOLATION, f.toString(), null);
        String nl = System.lineSeparator();

        assertEquals("backfill SKIP (zero fires but expect=violation): " + f + nl,
                stdout(() -> ScenarioLocationBackfill.run(f, s, List.of(), 0, false, true,
                        sequenceColumn(s))));

        String oldDry = System.getProperty(ScenarioLocationBackfill.DRY_RUN);
        try
        {
            System.setProperty(ScenarioLocationBackfill.DRY_RUN, "true");
            assertEquals("backfill DRY " + f + " -> count=1 ats=1" + nl,
                    stdout(() -> ScenarioLocationBackfill.run(f, s, List.of(FIRST_ROW), 1, false,
                            true, sequenceColumn(s))));
            assertEquals(VIOLATION, Files.readString(f), "a dry run writes nothing");
        }
        finally
        {
            if (oldDry == null)
            {
                System.clearProperty(ScenarioLocationBackfill.DRY_RUN);
            }
            else
            {
                System.setProperty(ScenarioLocationBackfill.DRY_RUN, oldDry);
            }
        }

        assertEquals("backfill WROTE " + f + " -> count=1 ats=1" + nl,
                stdout(() -> ScenarioLocationBackfill.run(f, s, List.of(FIRST_ROW), 1, false, true,
                        sequenceColumn(s))));
        assertTrue(Files.readString(f).contains("#expectViolationCount 1"));
    }


    @Test
    void directivesGoRightBeforeTheFirstLibraryLine(@TempDir Path dir) throws IOException
    {
        String withLibrary = VIOLATION.replace("#note \"a note\"\n",
                "#note \"a note\"\n#library standard=sdtmig version=3-4\n");
        Path f = write(dir, withLibrary);
        RuleTestScenario s = RuleTestCdt.parse(withLibrary, f.toString(), null);

        ScenarioLocationBackfill.run(f, s, List.of(FIRST_ROW), 1, false, true, sequenceColumn(s));

        assertEquals(
                withLibrary.replace("#library",
                        "#expectViolationCount 1\n"
                                + "#expectViolationAt row=1 AESEQ=1 USUBJID=001\n#library"),
                Files.readString(f));
    }


    @Test
    void aFileWithoutADatasetLineGetsTheDirectivesAtTheEnd(@TempDir Path dir) throws IOException
    {
        // The text is edited as text: a file holding only the prelude (the scenario itself was
        // parsed elsewhere) has no dataset line to insert before.
        String prelude = "#!RuleTest\n#test CORE-1 expect=violation domain=AE\n# just comments";
        Path f = write(dir, prelude);
        RuleTestScenario s = RuleTestCdt.parse(VIOLATION, f.toString(), null);

        ScenarioLocationBackfill.run(f, s, List.of(FIRST_ROW), 1, false, true, sequenceColumn(s));

        assertEquals(prelude + "\n#expectViolationCount 1\n#expectViolationAt row=1 AESEQ=1"
                + " USUBJID=001", Files.readString(f));
    }


    @Test
    void aCrlfFileStartingWithABlankLineStaysCrlf(@TempDir Path dir) throws IOException
    {
        String crlf = ("\n" + VIOLATION).replace("\n", "\r\n");
        Path f = write(dir, crlf);
        RuleTestScenario s = RuleTestCdt.parse(crlf, f.toString(), null);

        ScenarioLocationBackfill.run(f, s, List.of(FIRST_ROW), 1, false, true, sequenceColumn(s));

        String out = Files.readString(f);
        assertTrue(out.contains("#expectViolationCount 1\r\n"), out);
        assertFalse(out.replace("\r\n", "").contains("\n"), "found a bare LF: " + out);
    }
}
