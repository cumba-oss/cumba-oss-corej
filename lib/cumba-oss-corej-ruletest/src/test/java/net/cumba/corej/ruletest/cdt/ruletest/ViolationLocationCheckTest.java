package net.cumba.corej.ruletest.cdt.ruletest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import net.cumba.corej.core.exec.RuleExecutionResult;
import net.cumba.corej.core.exec.RuleExecutionStatus;
import net.cumba.corej.core.exec.Violation;
import net.cumba.corej.ruletest.cdt.ruletest.ViolationLocationCheck.Expectations;
import net.cumba.datatable.AbstractDataTable;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.report.Severity;
import net.cumba.datatable.view.OverlayDataTable;
import org.junit.jupiter.api.Test;

/**
 * Unit coverage for {@link ViolationLocationCheck}: exact-set location matching, value
 * normalization, the truncation guard, and the {@link ViolationLocationCheck#toExpectations}
 * emitter (shared by capture and back-fill).
 */
class ViolationLocationCheckTest
{

    /** The sequence column of the {@code AE} fixtures (SRI-D12: the pin key is the column). */
    private static final ViolationLocationCheck.SequenceColumn AESEQ = new ViolationLocationCheck.SequenceColumn(
            "AESEQ");

    // AE: row 1 = (001,1,Y), row 2 = (001,2,N), row 3 = (002,1,Maybe). AESEQ is Num.
    private static final String DATASET = """
            dataset AE
            col USUBJID type=Char
            col AESEQ   type=Num
            col AESER   type=Char
            ---
            001 | 1 | Y
            001 | 2 | N
            002 | 1 | Maybe
            ---
            """;

    /**
     * A dataset that really <em>has</em> a column named {@code $dataset_size}, holding the value a
     * {@code "$dataset_size"} pin declares. Without such a fixture a test cannot tell the
     * payload-only fix from its absence: the pre-fix table fallthrough would look up a column that
     * is not there, miss, and fail for the wrong reason.
     */
    private static final String DOLLAR_COLUMN_DATASET = """
            dataset AE
            col USUBJID      type=Char
            col $dataset_size type=Num
            ---
            001 | 6000000000
            ---
            """;

    private static RuleTestScenario scnWithDollarColumn(String aDirectives)
    {
        return RuleTestCdt.parse("#!RuleTest\n#test CORE-1 expect=violation domain=AE\n"
                + aDirectives + "\n" + DOLLAR_COLUMN_DATASET, "t", null);
    }


    private static RuleTestScenario scn(String aDirectives)
    {
        return RuleTestCdt.parse("#!RuleTest\n#test CORE-1 expect=violation domain=AE\n"
                + aDirectives + "\n" + DATASET, "t", null);
    }


    private static OverlayDataTable primary(RuleTestScenario aScenario)
    {
        OverlayDataTable t = aScenario.primaryTable();
        if (t == null)
        {
            throw new IllegalStateException("no primary table");
        }
        return t;
    }


    private static Violation row(long aRowIndex)
    {
        return new Violation(aRowIndex, Map.of());
    }

    // ---- no directives -------------------------------------------------------------


    @Test
    void noDirectives_passesRegardless()
    {
        RuleTestScenario s = scn("#note plain");
        ViolationLocationCheck.Result r = ViolationLocationCheck.verify(s, List.of(row(0), row(1)),
                2, false, primary(s));
        assertTrue(r.pass(), r.detail());
    }

    // ---- count ---------------------------------------------------------------------


    @Test
    void count_match()
    {
        RuleTestScenario s = scn("#expectViolationCount 2");
        assertTrue(ViolationLocationCheck.verify(s, List.of(row(0), row(2)), 2, false, primary(s))
                .pass());
    }


    @Test
    void count_mismatch()
    {
        RuleTestScenario s = scn("#expectViolationCount 1");
        ViolationLocationCheck.Result r = ViolationLocationCheck.verify(s, List.of(row(0), row(2)),
                2, false, primary(s));
        assertFalse(r.pass());
        assertTrue(r.detail().contains("expected 1") && r.detail().contains("fired 2"), r.detail());
    }

    // ---- single location -----------------------------------------------------------


    @Test
    void positional_hit()
    {
        RuleTestScenario s = scn("#expectViolationAt row=3");
        assertTrue(ViolationLocationCheck.verify(s, List.of(row(2)), 1, false, primary(s)).pass());
    }


    @Test
    void positional_miss()
    {
        RuleTestScenario s = scn("#expectViolationAt row=3");
        ViolationLocationCheck.Result r = ViolationLocationCheck.verify(s, List.of(row(0)), 1,
                false, primary(s));
        assertFalse(r.pass());
        assertTrue(r.detail().contains("missing") && r.detail().contains("unexpected"), r.detail());
    }


    @Test
    void valuePin_hit_withNumericNormalization()
    {
        // AESEQ is Num: stored 1.0 must match the directive pin AESEQ=1.
        RuleTestScenario s = scn("#expectViolationAt USUBJID=002 AESEQ=1");
        assertTrue(ViolationLocationCheck.verify(s, List.of(row(2)), 1, false, primary(s)).pass());
    }


    @Test
    void valuePin_numeric_acceptsTrailingZero()
    {
        RuleTestScenario s = scn("#expectViolationAt AESEQ=1.0");
        assertTrue(ViolationLocationCheck.verify(s, List.of(row(2)), 1, false, primary(s)).pass());
    }


    @Test
    void valuePin_miss()
    {
        RuleTestScenario s = scn("#expectViolationAt USUBJID=999");
        assertFalse(ViolationLocationCheck.verify(s, List.of(row(2)), 1, false, primary(s)).pass());
    }


    @Test
    void valuePin_stringId_notNumericallyCoerced()
    {
        // USUBJID "002" is a Char cell — a numeric pin "2" must NOT match it (exact-set integrity).
        RuleTestScenario s = scn("#expectViolationAt USUBJID=2");
        assertFalse(ViolationLocationCheck.verify(s, List.of(row(2)), 1, false, primary(s)).pass());
    }


    @Test
    void outputVariablePin_hit_keyNotAColumn()
    {
        RuleTestScenario s = scn("#expectViolationAt variable_name=AEFOO");
        Violation v = new Violation(0, Map.of("variable_name", "AEFOO"));
        assertTrue(ViolationLocationCheck.verify(s, List.of(v), 1, false, primary(s)).pass());
    }


    @Test
    void rowPlusPin_hit()
    {
        RuleTestScenario s = scn("#expectViolationAt row=3 AESER=Maybe");
        assertTrue(ViolationLocationCheck.verify(s, List.of(row(2)), 1, false, primary(s)).pass());
    }

    // ---- exact set -----------------------------------------------------------------


    @Test
    void exactSet_extraObserved_fails()
    {
        RuleTestScenario s = scn("#expectViolationAt row=3");
        ViolationLocationCheck.Result r = ViolationLocationCheck.verify(s, List.of(row(2), row(0)),
                2, false, primary(s));
        assertFalse(r.pass());
        assertTrue(r.detail().contains("unexpected"), r.detail());
    }


    @Test
    void exactSet_missingExpected_fails()
    {
        RuleTestScenario s = scn("""
                #expectViolationAt row=1
                #expectViolationAt row=3""");
        ViolationLocationCheck.Result r = ViolationLocationCheck.verify(s, List.of(row(0)), 1,
                false, primary(s));
        assertFalse(r.pass());
        assertTrue(r.detail().contains("missing"), r.detail());
    }


    @Test
    void exactSet_duplicateRow_matchedBijectively()
    {
        RuleTestScenario s = scn("""
                #expectViolationCount 2
                #expectViolationAt row=3
                #expectViolationAt row=3""");
        assertTrue(ViolationLocationCheck.verify(s, List.of(row(2), row(2)), 2, false, primary(s))
                .pass());
    }

    // ---- truncation ----------------------------------------------------------------


    @Test
    void truncation_withAtDirective_fails()
    {
        RuleTestScenario s = scn("#expectViolationAt row=3");
        ViolationLocationCheck.Result r = ViolationLocationCheck.verify(s, List.of(row(2)), 50,
                true, primary(s));
        assertFalse(r.pass());
        assertTrue(r.detail().contains("truncated"), r.detail());
    }

    // ---- RuleExecutionResult overload ----------------------------------------------


    @Test
    void resultOverload_readsViolationsAndCount()
    {
        RuleTestScenario s = scn("#expectViolationAt row=3");
        RuleExecutionResult result = RuleExecutionResult.builder().ruleId("CORE-1")
                .violations(List.of(row(2))).status(RuleExecutionStatus.EXECUTED).build();
        assertTrue(ViolationLocationCheck.verify(s, result, primary(s)).pass());
    }

    // ---- toExpectations ------------------------------------------------------------


    @Test
    void toExpectations_valueBased_emitsRowAndIdentityPins()
    {
        Violation v = new Violation(2, Map.of(), "002", "1", Map.of(), null, null);
        Expectations e = ViolationLocationCheck.toExpectations(List.of(v), 1, false, true, AESEQ);
        assertEquals(1, e.count());
        assertEquals(1, e.ats().size());
        ExpectedViolation ev = e.ats().get(0);
        assertEquals(3, ev.getRow());
        assertEquals("002", ev.getConstraints().get("USUBJID"));
        assertEquals("1", ev.getConstraints().get("AESEQ"));
    }


    /**
     * &#9940; The emitter must carry {@code $}-prefixed operation results. It used to skip them,
     * and this test used to assert that skip &mdash; pinning the bug as if it were the contract.
     * See {@link ViolationLocationCheck#toExpectations} for why skipping them deletes pins.
     */
    @Test
    void toExpectations_nonValueBased_carriesDollarPins()
    {
        Violation v = new Violation(0, Map.of("variable_name", "AEFOO", "$allowed", "[A, B]"));
        Expectations e = ViolationLocationCheck.toExpectations(List.of(v), 1, false, false, AESEQ);
        assertEquals(1, e.ats().size());
        ExpectedViolation ev = e.ats().get(0);
        assertNull(ev.getRow());
        assertEquals("AEFOO", ev.getConstraints().get("variable_name"));
        assertEquals("[A, B]", ev.getConstraints().get("$allowed"),
                "a $ operation result is payload-only — dropping it here ERASES the pin");
    }


    /**
     * &#9940; The value-based branch pins by {@code row=} plus record identity and never consults
     * the payload &mdash; so it, too, dropped every {@code $} pin. 16 of the 23 {@code $} pins in
     * the corpus carry {@code row=}, i.e. the majority of them live on this branch.
     */
    @Test
    void toExpectations_valueBased_carriesDollarPinsBesideTheIdentityPins()
    {
        Violation v = new Violation(2, Map.of("$dataset_size", "6000000000"), "002", "1", Map.of(),
                null, null);
        Expectations e = ViolationLocationCheck.toExpectations(List.of(v), 1, false, true, AESEQ);
        assertEquals(1, e.ats().size());
        ExpectedViolation ev = e.ats().get(0);
        assertEquals(3, ev.getRow());
        assertEquals("002", ev.getConstraints().get("USUBJID"));
        assertEquals("1", ev.getConstraints().get("AESEQ"));
        assertEquals("6000000000", ev.getConstraints().get("$dataset_size"),
                "a row= pin does not carry the operation result — only this entry does");
    }


    /**
     * The emitted {@code $} pin is honoured by the checker, and still <em>discriminates</em>: an
     * emitted-but-inert pin would be an erased pin with extra steps.
     */
    @Test
    void toExpectations_dollarPin_roundTripsThroughChecker()
    {
        RuleTestScenario base = scn("#note plain");
        Violation v = new Violation(2, Map.of("$dataset_size", "6000000000"), "002", "1", Map.of(),
                null, null);
        Expectations e = ViolationLocationCheck.toExpectations(List.of(v), 1, false, true, AESEQ);
        RuleTestScenario withExp = base.toBuilder().expectViolationCount(e.count())
                .clearExpectedViolations().expectedViolations(e.ats()).build();
        assertTrue(
                ViolationLocationCheck.verify(withExp, List.of(v), 1, false, primary(base)).pass());

        // The teeth: the same violation without the operation result must NOT satisfy the pin.
        Violation noPayload = new Violation(2, Map.of(), "002", "1", Map.of(), null, null);
        assertFalse(
                ViolationLocationCheck.verify(withExp, List.of(noPayload), 1, false, primary(base))
                        .pass(),
                "an emitted $ pin that matches anything is an erased pin with extra steps");
    }


    @Test
    void toExpectations_truncated_countOnly()
    {
        Expectations e = ViolationLocationCheck.toExpectations(List.of(row(2)), 99, true, true,
                AESEQ);
        assertEquals(99, e.count());
        assertTrue(e.ats().isEmpty());
    }


    @Test
    void toExpectations_countMismatch_fallsBackToCountOnly()
    {
        // Two non-value-based violations but only one yields a pin -> ats can't enumerate the
        // count.
        Violation noPin = new Violation(0, Map.of());
        Violation pinned = new Violation(1, Map.of("variable_name", "X"));
        Expectations e = ViolationLocationCheck.toExpectations(List.of(noPin, pinned), 2, false,
                false, AESEQ);
        assertEquals(2, e.count());
        assertTrue(e.ats().isEmpty());
    }


    @Test
    void toExpectations_roundTripsThroughChecker()
    {
        // Emitter output, fed back as a scenario's expectations, verifies as a pass.
        RuleTestScenario base = scn("#note plain");
        Violation v = new Violation(2, Map.of(), "002", "1", Map.of(), null, null);
        Expectations e = ViolationLocationCheck.toExpectations(List.of(v), 1, false, true, AESEQ);
        RuleTestScenario withExp = base.toBuilder().expectViolationCount(e.count())
                .clearExpectedViolations().expectedViolations(e.ats()).build();
        assertTrue(
                ViolationLocationCheck.verify(withExp, List.of(v), 1, false, primary(base)).pass());
    }

    // ---- $-prefixed pins are payload-only -------------------------------------------


    /**
     * &#9940;&#9940; A {@code $} pin must never be resolved against a table column. The engine's
     * operation results are payload-only; when the engine stops projecting one, the pre-fix
     * fallthrough looked up a <em>column of that name</em> instead and the check passed in silence.
     */
    @Test
    void dollarPin_absentFromPayload_failsLoudly_insteadOfReadingASameNamedColumn()
    {
        RuleTestScenario s = scnWithDollarColumn(
                "#expectViolationAt row=1 \"$dataset_size\"=6000000000");
        // Non-vacuity control: the same-named column must really exist and hold the pinned value,
        // or a red here would prove nothing (a missing column misses for the wrong reason).
        assertTrue(primary(s).getMetaData().getColumnIndex("$dataset_size") >= 0,
                "fixture must HAVE the same-named column");
        assertEquals(6.0e9, primary(s).getDataValue(0, 1).getValue(),
                "fixture column must hold exactly the pinned value");

        // The engine projected nothing: an empty payload.
        ViolationLocationCheck.Result r = ViolationLocationCheck.verify(s,
                List.of(new Violation(0, Map.of())), 1, false, primary(s));

        assertFalse(r.pass(), "a $ pin no violation carries must not be satisfied by a column");
        assertTrue(r.detail().contains("$dataset_size"), r.detail());
        assertTrue(r.detail().contains("payload-only"), r.detail());
    }


    /** The same pin, carried in the payload, still matches — the fix narrows nothing legitimate. */
    @Test
    void dollarPin_presentInPayload_stillMatches()
    {
        RuleTestScenario s = scnWithDollarColumn(
                "#expectViolationAt row=1 \"$dataset_size\"=6000000000");
        Violation v = new Violation(0, Map.of("$dataset_size", "6000000000"));
        assertTrue(ViolationLocationCheck.verify(s, List.of(v), 1, false, primary(s)).pass());
    }


    /**
     * The payload lookup is case-SENSITIVE while {@code DataTableMeta.getColumnIndex} is
     * case-INsensitive by default — so a mis-cased key used to change channel silently. It must now
     * fail loudly instead.
     */
    @Test
    void dollarPin_misCasedKey_failsLoudly_ratherThanChangingChannel()
    {
        RuleTestScenario s = scnWithDollarColumn(
                "#expectViolationAt row=1 \"$DATASET_SIZE\"=6000000000");
        Violation v = new Violation(0, Map.of("$dataset_size", "6000000000"));
        ViolationLocationCheck.Result r = ViolationLocationCheck.verify(s, List.of(v), 1, false,
                primary(s));
        assertFalse(r.pass(), r.detail());
        assertTrue(r.detail().contains("$DATASET_SIZE"), r.detail());
    }


    /**
     * &#9940; The non-{@code $} fallback to the table cell is RELIED ON and must be untouched: a
     * key absent from the payload is still resolved against the column of that name.
     */
    @Test
    void nonDollarPin_absentFromPayload_stillFallsBackToTheTableCell()
    {
        RuleTestScenario s = scn("#expectViolationAt row=3 AESER=Maybe");
        // A non-empty payload that does NOT contain AESER, so the table arm is the one under test.
        Violation v = new Violation(2, Map.of("variable_name", "AEFOO"));
        assertTrue(ViolationLocationCheck.verify(s, List.of(v), 1, false, primary(s)).pass(),
                "AESER must still resolve from the primary table at the fired row");
    }


    /**
     * {@code PLAN-member-set-identity-hardening} (review round 1, R1): the engine reports a missing
     * identity cell as its marker, so a back-filled pin for such a row carries {@code "."}. The
     * table arm matches a missing cell by that marker as well as by the empty pin every existing
     * fixture uses — and by no other marker.
     */
    @Test
    void tablePin_matchesAMissingCellByItsMarkerOrByEmpty()
    {
        String data = """
                dataset AE
                col USUBJID type=Char
                col AESEQ   type=Num
                ---
                001 | .
                ---
                """;
        java.util.function.Function<String, Boolean> verify = pin ->
        {
            RuleTestScenario s = RuleTestCdt.parse(
                    "#!RuleTest\n#test CORE-1 expect=violation"
                            + " domain=AE\n#expectViolationAt row=1 AESEQ=" + pin + "\n" + data,
                    "t", null);
            return ViolationLocationCheck.verify(s, List.of(row(0)), 1, false, primary(s)).pass();
        };
        assertTrue(verify.apply("."), "the marker the engine now prints matches the missing cell");
        assertTrue(verify.apply(""), "the empty pin of every existing fixture still matches");
        assertFalse(verify.apply(".A"), "a different marker does not match (D34 #5-2)");
        assertFalse(verify.apply("1"), "control: a present value does not match a missing cell");
    }

    // ---- name-only columns (PLAN-finding-values-record-level-only V8 (b)) -----------------


    /** A dataset verdict at row 1 listing AESER by name — AESER's row-1 cell is "Y". */
    private static Violation nameOnly(String... aNames)
    {
        return new Violation(0, Map.of(), null, null, Map.of(), null, null, null, List.of(aNames));
    }


    @Test
    void nameOnlyPin_hit()
    {
        RuleTestScenario s = scn("#expectViolationAt nameOnly=AESER");
        assertTrue(ViolationLocationCheck
                .verify(s, List.of(nameOnly("AESER")), 1, false, primary(s)).pass());
    }


    @Test
    void nameOnlyPin_missing_failsNamingTheKey()
    {
        RuleTestScenario s = scn("#expectViolationAt nameOnly=AESER");
        ViolationLocationCheck.Result r = ViolationLocationCheck.verify(s,
                List.of(new Violation(0, Map.of("AESER", "Y"))), 1, false, primary(s));
        assertFalse(r.pass());
        assertTrue(r.detail().contains("[AESER]") && r.detail().contains("nameOnly="), r.detail());
    }


    /**
     * ⛔⛔ THE PLANTED SENSITIVITY TEST (review H2). The table cell AESER at row 1 IS "Y", and before
     * this plan a {@code AESER=Y} pin on a violation whose payload lacked AESER fell back to that
     * cell and PASSED — which is how ~185 corpus pins would have stayed green while the engine
     * stopped printing the value. A name-only key is never read from the table.
     */
    @Test
    void valuePin_onANameOnlyKey_failsAndNeverReadsTheTableCell()
    {
        RuleTestScenario s = scn("#expectViolationAt AESER=Y");
        ViolationLocationCheck.Result r = ViolationLocationCheck.verify(s,
                List.of(nameOnly("AESER")), 1, false, primary(s));
        assertFalse(r.pass(), "a value pin on a name-only column must fail");
        assertTrue(r.detail().contains("pins a VALUE for [AESER]")
                && r.detail().contains("nameOnly=COL"), r.detail());

        // Control — the identical pin against a violation that still VALUES the column passes
        // through the payload, and against one that carries nothing passes through the table
        // fallback (the documented, unchanged hazard for excluded columns).
        assertTrue(ViolationLocationCheck
                .verify(s, List.of(new Violation(0, Map.of("AESER", "Y"))), 1, false, primary(s))
                .pass());
        assertTrue(ViolationLocationCheck.verify(s, List.of(row(0)), 1, false, primary(s)).pass());
    }


    /**
     * ⛔⛔ PLANTED SENSITIVITY TEST (P1 review L-3). A dataset verdict at row 1 lists USUBJID by
     * name; the table cell AESER at row 1 IS "Y". Before L-3 the {@code AESER=Y} pin — a column the
     * finding neither values nor lists — fell back to that cell and PASSED: a fixture's row, not a
     * fact of the finding (CDISC-AD0661's {@code DOSEDURU=HOURS}). On a finding that lists columns
     * by name it is a named failure; the row anchors (USUBJID, --SEQ) still locate the row.
     */
    @Test
    void tableFallbackPin_onANonRecordFinding_failsButRowAnchorsStillLocate()
    {
        RuleTestScenario s = scn("#expectViolationAt nameOnly=USUBJID AESER=Y");
        ViolationLocationCheck.Result r = ViolationLocationCheck.verify(s,
                List.of(nameOnly("USUBJID")), 1, false, primary(s));
        assertFalse(r.pass(), "a table-fallback value pin on a non-record finding must fail");
        assertTrue(r.detail().contains("pins a VALUE for [AESER]")
                && r.detail().contains("no observed violation carries"), r.detail());

        // The anchors: AESEQ=1 is row 1's --SEQ cell, still read from the table.
        RuleTestScenario anchored = scn("#expectViolationAt nameOnly=AESER AESEQ=1");
        assertTrue(ViolationLocationCheck
                .verify(anchored, List.of(nameOnly("AESER")), 1, false, primary(anchored)).pass());
        RuleTestScenario subject = scn("#expectViolationAt nameOnly=AESER USUBJID=001");
        assertTrue(ViolationLocationCheck
                .verify(subject, List.of(nameOnly("AESER")), 1, false, primary(subject)).pass());

        // Control — the same AESER=Y pin on a RECORD finding (nothing listed by name) still falls
        // back to the table cell: the documented, unchanged path for an excluded column.
        RuleTestScenario record = scn("#expectViolationAt AESER=Y");
        assertTrue(ViolationLocationCheck.verify(record, List.of(row(0)), 1, false, primary(record))
                .pass());
    }


    @Test
    void tableFallbackPin_isPerViolation_inTheBijection()
    {
        // Pre-check silent (one observed violation is a record finding); the per-violation
        // non-match in matches() decides: the AESER=Y pin may claim only the record finding.
        RuleTestScenario s = scn("#expectViolationAt AESER=Y\n#expectViolationAt nameOnly=USUBJID");
        Violation dataset = nameOnly("USUBJID");
        assertTrue(ViolationLocationCheck.verify(s, List.of(dataset, row(0)), 2, false, primary(s))
                .pass());
        RuleTestScenario both = scn(
                "#expectViolationAt nameOnly=USUBJID AESER=Y\n#expectViolationAt AESER=Y");
        assertFalse(
                ViolationLocationCheck
                        .verify(both, List.of(dataset, row(0)), 2, false, primary(both)).pass(),
                "the dataset verdict cannot be matched through the table cell at its row");
    }


    @Test
    void emptyValuePin_onANameOnlyKey_failsToo()
    {
        // `AESER=` means "an empty or missing cell" — a value state. "No value" is not one of
        // them (V6): the fixture must say nameOnly=AESER.
        RuleTestScenario s = scn("#expectViolationAt AESER=");
        assertFalse(ViolationLocationCheck
                .verify(s, List.of(nameOnly("AESER")), 1, false, primary(s)).pass());
    }


    @Test
    void nameOnlyPin_isPerViolation_inTheBijection()
    {
        // Two observed violations: one lists AESER by name, one values it. The two pins must
        // each claim the right one — the pre-checks pass (AESER is name-only on SOME, not every,
        // violation) and the bijection decides.
        RuleTestScenario s = scn("#expectViolationAt nameOnly=AESER\n#expectViolationAt AESER=N");
        Violation listed = nameOnly("AESER");
        Violation valued = new Violation(1, Map.of("AESER", "N"));
        assertTrue(ViolationLocationCheck.verify(s, List.of(valued, listed), 2, false, primary(s))
                .pass());
        assertFalse(ViolationLocationCheck.verify(s, List.of(listed, listed), 2, false, primary(s))
                .pass(), "a second name-only violation does not satisfy the value pin");
    }


    @Test
    void toExpectations_nonValueBased_emitsNameOnlyAndRoundTrips()
    {
        Violation v = new Violation(0, Map.of("variable_name", "AEFOO"), null, null, Map.of(), null,
                null, null, List.of("AESER", "USUBJID"));
        Expectations e = ViolationLocationCheck.toExpectations(List.of(v), 1, false, false, AESEQ);

        assertEquals(1, e.ats().size());
        ExpectedViolation at = e.ats().get(0);
        assertEquals(List.of("AESER", "USUBJID"), at.getNameOnly());
        assertEquals(Map.of("variable_name", "AEFOO"), at.getConstraints());

        RuleTestScenario s = scn(
                "#expectViolationAt nameOnly=AESER nameOnly=USUBJID variable_name=AEFOO");
        assertTrue(ViolationLocationCheck.verify(s, List.of(v), 1, false, primary(s)).pass());
        // The teeth: the emitted pin rejects a violation that values the column again.
        assertFalse(ViolationLocationCheck.verify(s,
                List.of(new Violation(0,
                        Map.of("variable_name", "AEFOO", "AESER", "Y", "USUBJID", "001"))),
                1, false, primary(s)).pass());
    }


    @Test
    void toExpectations_nonValueBased_aViolationListingNamesOnlyIsStillAnAtLine()
    {
        // A presence-class dataset verdict projects nothing but names: before V8 (b) such a
        // violation had no pin at all and the emitter fell back to count-only.
        Violation v = nameOnly("AESER");
        Expectations e = ViolationLocationCheck.toExpectations(List.of(v), 1, false, false, AESEQ);
        assertEquals(1, e.ats().size(), e.toString());
        assertEquals(List.of("AESER"), e.ats().get(0).getNameOnly());
    }


    @Test
    void toExpectations_valueBased_carriesNameOnlyBesideTheIdentityPins()
    {
        Violation v = new Violation(2, Map.of(), "002", "1", Map.of(), null, null, null,
                List.of("AESER"));
        Expectations e = ViolationLocationCheck.toExpectations(List.of(v), 1, false, true, AESEQ);
        ExpectedViolation at = e.ats().get(0);
        assertEquals(3, at.getRow());
        assertEquals(List.of("AESER"), at.getNameOnly());
        assertEquals("002", at.getConstraints().get("USUBJID"));
    }

    // ---- CJ-2 ruletest: exact messages, value canonicalisation, ordering ---------------


    private static ViolationLocationCheck.Result verify(RuleTestScenario aScenario,
            Violation... aObserved)
    {
        return ViolationLocationCheck.verify(aScenario, List.of(aObserved), aObserved.length, false,
                primary(aScenario));
    }


    private static Violation valuedAndNamed(Map<String, String> aValues, String... aNames)
    {
        return new Violation(0, aValues, null, null, Map.of(), null, null, null, List.of(aNames));
    }


    @Test
    void nameOnlyPin_eachExpectedEntryNeedsItsOwnListingViolation()
    {
        // Both entries pin nameOnly=AESER; only one observed violation lists it. The second entry
        // must not be satisfied by the violation that lists nothing.
        RuleTestScenario s = scn(
                "#expectViolationAt nameOnly=AESER\n#expectViolationAt nameOnly=AESER");
        assertFalse(verify(s, nameOnly("AESER"), row(0)).pass());
        assertTrue(verify(s, nameOnly("AESER"), nameOnly("AESER", "USUBJID")).pass());
    }


    @Test
    void valuePinnedNameOnlyKey_namesTheCauseInFull()
    {
        RuleTestScenario s = scn("#expectViolationAt AESER=Y");
        assertEquals(new ViolationLocationCheck.Result(false, "CORE-1: #expectViolationAt pins a"
                + " VALUE for [AESER], which every observed violation lists by name without a"
                + " value — a raw column on a non-record finding prints no value"
                + " (PLAN-finding-values-record-level-only V1) and is never read from the table"
                + " cell; pin it as nameOnly=COL. Name-only on every violation: [AESER]"),
                verify(s, nameOnly("AESER", "AETERM"), nameOnly("AESER")));
    }


    @Test
    void unbackedNameOnlyPin_namesTheCauseInFull()
    {
        RuleTestScenario s = scn("#expectViolationAt nameOnly=AESER");
        assertEquals(new ViolationLocationCheck.Result(false, "CORE-1: #expectViolationAt pins"
                + " [AESER] as nameOnly=, which NO observed violation lists by name — the engine"
                + " prints a value for it (then pin COL=value), or omits it (an absent column is in"
                + " neither channel). Listed by name: [USUBJID]; valued: [AESER]"),
                verify(s, valuedAndNamed(Map.of("AESER", "Y"), "USUBJID")));
    }


    @Test
    void tableArm_missingMarkerMatchesInTheFirstColumnToo()
    {
        RuleTestScenario s = RuleTestCdt.parse("""
                #!RuleTest
                #test CORE-1 expect=violation domain=AE
                #expectViolationAt row=1 AESEQ=.
                dataset AE
                col AESEQ   type=Num
                col USUBJID type=Char
                ---
                . | 001
                ---
                """, "t", null);
        assertTrue(verify(s, row(0)).pass());
    }


    @Test
    void tableArm_anUnknownColumnOrARowPastTheEndMatchesNoValue()
    {
        assertEquals(new ViolationLocationCheck.Result(false,
                "CORE-1: violation locations differ — missing [{NOSUCH=X}], unexpected [row=1 vars={}]"),
                verify(scn("#expectViolationAt NOSUCH=X"), row(0)));
        assertEquals(new ViolationLocationCheck.Result(false,
                "CORE-1: violation locations differ — missing [{NOSUCH=.}], unexpected [row=1 vars={}]"),
                verify(scn("#expectViolationAt NOSUCH=."), row(0)));
        // A violation row equal to the row count is past the last row: no cell, no marker.
        RuleTestScenario pastEnd = scn("#expectViolationAt AESER=Maybe");
        assertEquals(new ViolationLocationCheck.Result(false,
                "CORE-1: violation locations differ — missing [{AESER=Maybe}], unexpected [row=4 vars={}]"),
                verify(pastEnd, new Violation(3, Map.of())));
        assertTrue(verify(pastEnd, row(2)).pass(), "control: the last row's cell matches");
        assertEquals(new ViolationLocationCheck.Result(false,
                "CORE-1: violation locations differ — missing [{AESEQ=.}], unexpected [row=4 vars={}]"),
                verify(scn("#expectViolationAt AESEQ=."), new Violation(3, Map.of())));
    }


    /**
     * A violation row equal to the row count is past the end. The harness tables answer such a cell
     * as missing, so this needs a table that enforces {@link IDataTable}'s documented bounds
     * ({@code IndexOutOfBoundsException} outside {@code 0 <= row < rowCount}): the check must not
     * read the cell at all.
     */
    @Test
    void tableArm_neverReadsPastTheLastRowOfABoundsCheckedTable()
    {
        RuleTestScenario s = scn("#expectViolationAt AESER=Maybe");
        OverlayDataTable rows = primary(s);
        IDataTable boundsChecked = new AbstractDataTable()
        {

            @Override
            public long getRowCount()
            {
                return rows.getRowCount();
            }


            @Override
            public Object getValue(long aRow, int aColumn)
            {
                if (aRow < 0 || aRow >= rows.getRowCount())
                {
                    throw new IndexOutOfBoundsException("row " + aRow);
                }
                return rows.getValue(aRow, aColumn);
            }


            @Override
            public DataTableMeta getMetaData()
            {
                return rows.getMetaData();
            }
        };
        assertTrue(ViolationLocationCheck
                .verify(s, List.of(new Violation(2, Map.of())), 1, false, boundsChecked).pass(),
                "control: the last row is read");
        assertFalse(ViolationLocationCheck
                .verify(s, List.of(new Violation(3, Map.of())), 1, false, boundsChecked).pass());
    }


    @Test
    void tableArm_aNumericCellRejectsADifferentOrNonNumericPin()
    {
        assertEquals(new ViolationLocationCheck.Result(false,
                "CORE-1: violation locations differ — missing [{AESEQ=5}], unexpected [row=3 vars={}]"),
                verify(scn("#expectViolationAt AESEQ=5"), row(2)));
        assertEquals(new ViolationLocationCheck.Result(false,
                "CORE-1: violation locations differ — missing [{AESEQ=one}], unexpected [row=3 vars={}]"),
                verify(scn("#expectViolationAt AESEQ=one"), row(2)));
        assertTrue(verify(scn("#expectViolationAt AESEQ=1"), row(2)).pass(),
                "control: the cell's own value matches");
    }


    @Test
    void outputVariable_exactOrNumericMatch()
    {
        Violation v = new Violation(0, Map.of("count", "1.0", "blank", "", "word", "abc"));
        assertTrue(verify(scn("#expectViolationAt count=1"), v).pass());
        assertTrue(verify(scn("#expectViolationAt count=1.00"), v).pass());
        assertFalse(verify(scn("#expectViolationAt count=2"), v).pass());
        assertFalse(verify(scn("#expectViolationAt count=one"), v).pass());
        assertTrue(verify(scn("#expectViolationAt word=abc"), v).pass());
        assertFalse(verify(scn("#expectViolationAt word=1"), v).pass());
        assertFalse(verify(scn("#expectViolationAt word=abd"), v).pass());
        assertFalse(verify(scn("#expectViolationAt word="), v).pass());
        assertFalse(verify(scn("#expectViolationAt blank=abc"), v).pass());
        assertTrue(verify(scn("#expectViolationAt blank="), v).pass());
    }


    @Test
    void canon_byRuntimeType()
    {
        assertNull(ViolationLocationCheck.canon(null));
        assertNull(ViolationLocationCheck.canon(""));
        assertEquals("abc", ViolationLocationCheck.canon("abc"));
        assertEquals("1", ViolationLocationCheck.canon(1.0));
        assertEquals("10", ViolationLocationCheck.canon(10.0));
        assertEquals("-3", ViolationLocationCheck.canon(-3.0));
        assertEquals("1.5", ViolationLocationCheck.canon(1.5));
        assertEquals("0.3", ViolationLocationCheck.canon(0.1 + 0.2));
        assertEquals("2.25", ViolationLocationCheck.canon(2.25f));
        assertEquals("4", ViolationLocationCheck.canon(4.0f));
        assertNull(ViolationLocationCheck.canon(Double.NaN));
        assertNull(ViolationLocationCheck.canon(Double.POSITIVE_INFINITY));
        assertNull(ViolationLocationCheck.canon(Float.NEGATIVE_INFINITY));
        assertEquals("7", ViolationLocationCheck.canon(7L), "a non-floating number is its string");
    }


    @Test
    void diff_listsExactlyTheUnclaimedEntriesOnBothSides()
    {
        RuleTestScenario s = scn("#expectViolationAt row=1\n#expectViolationAt row=3");
        assertEquals(
                new ViolationLocationCheck.Result(false,
                        "CORE-1: violation locations differ"
                                + " — missing [row=3], unexpected [row=2 vars={}]"),
                verify(s, row(0), row(1)));

        // Greedy claim: the second row=3 entry finds its candidate already claimed.
        RuleTestScenario twice = scn("#expectViolationAt row=3\n#expectViolationAt row=3");
        assertEquals(
                new ViolationLocationCheck.Result(false,
                        "CORE-1: violation locations differ"
                                + " — missing [row=3], unexpected [row=1 vars={}]"),
                verify(twice, row(2), row(0)));
    }


    @Test
    void diff_rendersEveryPartOfAnObservedViolation()
    {
        RuleTestScenario s = scn("#expectViolationAt row=9");
        Violation full = new Violation(1, Map.of("b", "1.0", "a", ""), null, null, Map.of(),
                Severity.ERROR, null, null, List.of("AESER", "AEDECOD"));
        assertEquals(new ViolationLocationCheck.Result(false, "CORE-1: violation locations differ"
                + " — missing [row=9], unexpected [row=2 severity=ERROR nameOnly=[AEDECOD, AESER]"
                + " vars={a=, b=1.0}]"), verify(s, full));
        Violation bare = new Violation(1, Map.of("x", "Y"));
        assertEquals(
                new ViolationLocationCheck.Result(false,
                        "CORE-1: violation locations differ"
                                + " — missing [row=9], unexpected [row=2 vars={x=Y}]"),
                verify(s, bare));
    }


    @Test
    void diff_rendersEveryPartOfAnExpectedEntry()
    {
        // Two observed violations past the last row, each listing other names, neither with a
        // level: no entry below can claim either, and every pre-check stays silent.
        List<Violation> observed = List.of(
                new Violation(5, Map.of(), null, null, Map.of(), null, null, null,
                        List.of("AESER", "AETERM")),
                new Violation(5, Map.of(), null, null, Map.of(), null, null, null,
                        List.of("AEDECOD")));
        assertEquals("row=3", missingEntry(observed, ExpectedViolation.builder().row(3)));
        assertEquals("severity=ERROR",
                missingEntry(observed, ExpectedViolation.builder().severity(Severity.ERROR)));
        assertEquals("nameOnly=[AEDECOD, AESER]", missingEntry(observed,
                ExpectedViolation.builder().nameOnly(List.of("AESER", "AEDECOD"))));
        assertEquals("{AESEQ=1, USUBJID=001}", missingEntry(observed,
                ExpectedViolation.builder().constraints(Map.of("USUBJID", "001", "AESEQ", "1"))));
        assertEquals("row=3 severity=WARNING nameOnly=[AETERM]{USUBJID=001}",
                missingEntry(observed, ExpectedViolation.builder().row(3).severity(Severity.WARNING)
                        .nameOnly(List.of("AETERM")).constraints(Map.of("USUBJID", "001"))));
        assertEquals("severity=ERROR nameOnly=[AETERM]", missingEntry(observed,
                ExpectedViolation.builder().severity(Severity.ERROR).nameOnly(List.of("AETERM"))));
        // An entry with no pin at all matches any violation, so it is missing only when nothing
        // was observed.
        assertEquals("{}", missingEntry(List.of(), ExpectedViolation.builder()));
    }


    /**
     * The single entry of the diff's "missing" list for {@code aEntry} against {@code aObserved}.
     */
    private static String missingEntry(List<Violation> aObserved,
            ExpectedViolation.ExpectedViolationBuilder aEntry)
    {
        ExpectedViolation e = aEntry.build();
        if (e.getConstraints() == null)
        {
            e = aEntry.constraints(Map.of()).build();
        }
        RuleTestScenario base = scn("#note plain");
        RuleTestScenario s = base.toBuilder().clearExpectedViolations()
                .expectedViolations(List.of(e)).build();
        String detail = ViolationLocationCheck
                .verify(s, aObserved, aObserved.size(), false, primary(base)).detail();
        String head = "CORE-1: violation locations differ — missing [";
        assertTrue(detail.startsWith(head), detail);
        return detail.substring(head.length(), detail.indexOf("], unexpected ["));
    }


    @Test
    void toExpectations_countIsTheTotalWhenKnownElseTheListSize()
    {
        assertEquals(0, ViolationLocationCheck.toExpectations(List.of(row(2)), 0, true, true, AESEQ)
                .count());
        assertEquals(1, ViolationLocationCheck
                .toExpectations(List.of(row(2)), -1, true, true, AESEQ).count());
    }


    @Test
    void toExpectations_ordersByRowThenPinsThenNameOnly()
    {
        Violation third = new Violation(2, Map.of(), "001", "1", Map.of(), null, null);
        Violation first = new Violation(0, Map.of(), "002", "1", Map.of(), null, null);
        Expectations byRow = ViolationLocationCheck.toExpectations(List.of(third, first), 2, false,
                true, AESEQ);
        assertEquals(List.of(1, 3), byRow.ats().stream().map(ExpectedViolation::getRow).toList());

        Expectations byPins = ViolationLocationCheck
                .toExpectations(
                        List.of(new Violation(0, Map.of("variable_name", "B")),
                                new Violation(0, Map.of("variable_name", "A"))),
                        2, false, false, AESEQ);
        assertEquals(List.of(Map.of("variable_name", "A"), Map.of("variable_name", "B")),
                byPins.ats().stream().map(ExpectedViolation::getConstraints).toList());

        Expectations byNames = ViolationLocationCheck.toExpectations(
                List.of(nameOnly("AESER"), nameOnly("AEDECOD")), 2, false, false, AESEQ);
        assertEquals(List.of(List.of("AEDECOD"), List.of("AESER")),
                byNames.ats().stream().map(ExpectedViolation::getNameOnly).toList());
    }
}
