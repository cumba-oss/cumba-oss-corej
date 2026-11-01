package net.cumba.corej.core.expr.typed;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import net.cumba.corej.core.ExprNesting;
import net.cumba.corej.core.NoCheckAssertions;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.TestGrouping;
import net.cumba.corej.core.model.VariableRequirement;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.testkit.SyntheticDataTable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * The stage-B checker (spec §2, phase 4): per-(rule × dataset) findings named per binding (D41),
 * the D76 absent-column default, the D77b unresolved-wildcard assertion with its D92a/D92b/D93b
 * carve-outs, the D89/D89a filter seam, and the phase-4 constraint that only measured-zero kinds
 * are armed while the column-type mismatch stays the {@code ColumnTypeGate}'s to error (D15).
 */
class StageBCheckerTest
{

    @AfterEach
    void clearObserver()
    {
        StageBChecker.setObserver(null);
    }


    /**
     * A hand-built rule for the CHECK scan. Its effective Output_Variables are pinned EMPTY: these
     * fixtures run unspecialised, and since 2026-10-04 a rule without a derived list derives one on
     * first read ({@code Rule#effectiveOutputVariablesOrAuthored}), which would put the Check's own
     * {@code --} operands into the list and report the D92a-exempt {@code variable_count(--DTC)} as
     * an unresolved OUTPUT wildcard — a shape the production path never presents (the specialiser
     * resolves the effective list before Stage B runs). The Output_Variables scan has its own
     * fixtures below.
     */
    private static Rule rule(String expression)
    {
        Rule rule = new Rule();
        rule.setCheckExpr(CheckExpressionParser.parse(expression));
        rule.setEffectiveOutputVariables(List.of());
        rule.setExcludedOutputVariables(Set.of());
        return rule;
    }


    private static StageBReport check(String expression, IDataTable table)
    {
        return StageBChecker.check(rule(expression), table, true, null, Set.of());
    }


    private static List<StageBFinding> of(StageBReport report, StageBErrorKind kind)
    {
        return report.findings().stream().filter(f -> f.kind() == kind).toList();
    }

    // ------------------------------------------------------------------
    // D15 — the column-type mismatch shadow (observe-only; the gate stays armed)
    // ------------------------------------------------------------------


    @Test
    void anOrderComparisonOverACharColumnIsAMismatchNamingTheBinding()
    {
        IDataTable table = MockTable.of().col("AESEQ", "1", "2").build();
        StageBReport report = check("AESEQ > 5", table);
        List<StageBFinding> mismatches = of(report, StageBErrorKind.COLUMN_TYPE_MISMATCH);
        assertEquals(1, mismatches.size());
        assertEquals("AESEQ", mismatches.get(0).binding());
        assertTrue(mismatches.get(0).message().contains("num(AESEQ)"));
        // D15: the mismatch kind must NOT be armed — erroring stays the ColumnTypeGate's.
        assertEquals(List.of(), report.armedFindings());
    }


    /**
     * PACK I E1 (PI-C4): ECT-Q5 ⓐ in the observation channel too — a column that holds no value in
     * any row has no type, so neither a numeric-expected read of a blank Char column nor an
     * equality pair with a blank side is a {@code COLUMN_TYPE_MISMATCH} (the gate itself already
     * exempts it, {@code ColumnTypeGate.requireAgreedEquality}). The valued columns keep the
     * finding.
     */
    @Test
    void aBlankColumnIsNoColumnTypeMismatch()
    {
        IDataTable blank = MockTable.of().col("AESEQ", "", "").colDouble("AEDUR", 1.0, 2.0).build();
        assertEquals(List.of(), of(check("AESEQ > 5", blank), StageBErrorKind.COLUMN_TYPE_MISMATCH),
                "a blank Char column under a numeric read has no type to mismatch");
        assertEquals(List.of(),
                of(check("AESEQ == AEDUR", blank), StageBErrorKind.COLUMN_TYPE_MISMATCH),
                "an equality pair with a blank side has no disagreeing kinds");
        IDataTable valued = MockTable.of().col("AESEQ", "", "3").colDouble("AEDUR", 1.0, 2.0)
                .build();
        assertEquals(1,
                of(check("AESEQ > 5", valued), StageBErrorKind.COLUMN_TYPE_MISMATCH).size());
        assertEquals(1,
                of(check("AESEQ == AEDUR", valued), StageBErrorKind.COLUMN_TYPE_MISMATCH).size());
    }


    @Test
    void aNumConversionSatisfiesTheNumericDirection()
    {
        IDataTable table = MockTable.of().col("AESEQ", "1", "2").build();
        StageBReport report = check("num(AESEQ) > 5", table);
        assertEquals(List.of(), of(report, StageBErrorKind.COLUMN_TYPE_MISMATCH));
    }


    @Test
    void equalityAgainstAStringLiteralOverANumColumnIsAMismatch()
    {
        IDataTable table = MockTable.of().colDouble("AGE", 64.0).build();
        StageBReport report = check("AGE == \"64\"", table);
        List<StageBFinding> mismatches = of(report, StageBErrorKind.COLUMN_TYPE_MISMATCH);
        assertEquals(1, mismatches.size());
        assertEquals("AGE", mismatches.get(0).binding());
    }


    @Test
    void equalityAgainstANumericLiteralOverACharColumnIsAMismatch()
    {
        IDataTable table = MockTable.of().col("RPRFDY", "1", "abc").build();
        StageBReport report = check("RPRFDY == 1", table);
        assertEquals(1, of(report, StageBErrorKind.COLUMN_TYPE_MISMATCH).size());
    }


    @Test
    void columnVsColumnEqualityWithDisagreeingKindsIsAMismatchNamingBoth()
    {
        IDataTable table = MockTable.of().col("AVALC", "1").colDouble("AVAL", 1.0).build();
        StageBReport report = check("AVALC == AVAL", table);
        List<StageBFinding> mismatches = of(report, StageBErrorKind.COLUMN_TYPE_MISMATCH);
        assertEquals(1, mismatches.size());
        assertTrue(mismatches.get(0).message().contains("AVALC"));
        assertTrue(mismatches.get(0).message().contains("AVAL"));
        assertTrue(mismatches.get(0).message().contains("num(AVALC)"));
    }


    /**
     * The column-vs-column pair is judged with either side in the table's FIRST column (Pack CJ-2
     * W7, the found-at-index-0 bound): the testkit table puts its character columns first, so
     * {@code AVALC} is column 0 and the two spellings of the comparison put it on the left and on
     * the right. The pair is named in its authored order, the character side in the hint.
     */
    @Test
    void aColumnPairIsJudgedWithEitherSideInTheFirstColumn()
    {
        IDataTable table = MockTable.of().colDouble("AVAL", 1.0).col("AVALC", "1").build();
        assertEquals(0, table.getColumnIndex("AVALC"), "the fixture's premise");
        assertEquals(
                List.of("AVALC and AVAL compare with disagreeing declared kinds — author"
                        + " num(AVALC) if the rule means a numeric comparison"),
                of(check("AVALC == AVAL", table), StageBErrorKind.COLUMN_TYPE_MISMATCH).stream()
                        .map(StageBFinding::message).toList());
        List<StageBFinding> right = of(check("AVAL == AVALC", table),
                StageBErrorKind.COLUMN_TYPE_MISMATCH);
        assertEquals(
                List.of("AVAL and AVALC compare with disagreeing declared kinds — author"
                        + " num(AVALC) if the rule means a numeric comparison"),
                right.stream().map(StageBFinding::message).toList());
        assertEquals("AVAL", right.get(0).binding());
    }


    @Test
    void membershipProbesFollowTheListLiteralKind()
    {
        IDataTable table = MockTable.of().col("RPRFDY", "0").colDouble("CNSR", 0.0).build();
        assertEquals(1,
                of(check("RPRFDY in [0, 1]", table), StageBErrorKind.COLUMN_TYPE_MISMATCH).size());
        assertEquals(1,
                of(check("CNSR in [\"0\", \"1\"]", table), StageBErrorKind.COLUMN_TYPE_MISMATCH)
                        .size());
        // A matching kind gates nothing.
        assertEquals(List.of(),
                of(check("RPRFDY in [\"0\", \"1\"]", table), StageBErrorKind.COLUMN_TYPE_MISMATCH));
    }


    @Test
    void aRegexSubjectOverANumColumnIsAMismatch()
    {
        IDataTable table = MockTable.of().colDouble("CNSR", 0.0).build();
        StageBReport report = check("CNSR =~ /^\\d+$/", table);
        assertEquals(1, of(report, StageBErrorKind.COLUMN_TYPE_MISMATCH).size());
    }


    @Test
    void aTemporalFamilyComparisonSetsNoPlainExpectation()
    {
        IDataTable table = MockTable.of().col("AESTDTC", "2020").col("AEENDTC", "2021").build();
        StageBReport report = check("date(AESTDTC) < date(AEENDTC)", table);
        assertEquals(List.of(), of(report, StageBErrorKind.COLUMN_TYPE_MISMATCH));
    }


    @Test
    void arithmeticOperandsAreNumericExpected()
    {
        IDataTable table = MockTable.of().col("AVALC", "1").colDouble("AVAL", 2.0).build();
        StageBReport report = check("AVAL != AVALC / 2", table);
        List<StageBFinding> mismatches = of(report, StageBErrorKind.COLUMN_TYPE_MISMATCH);
        assertEquals(1, mismatches.size());
        assertEquals("AVALC", mismatches.get(0).binding());
    }

    // ------------------------------------------------------------------
    // D55 — date(NUM), observe-only
    // ------------------------------------------------------------------


    @Test
    void dateOverANumericColumnIsTheD55ObservationAndNeverArmed()
    {
        IDataTable table = MockTable.of().colDouble("ASTDT", 20000.0).build();
        StageBReport report = check("date(ASTDT) < date(\"2020-01-01\")", table);
        List<StageBFinding> observed = of(report, StageBErrorKind.DATE_CONVERSION_OVER_NUMERIC);
        assertEquals(1, observed.size());
        assertEquals("ASTDT", observed.get(0).binding());
        assertTrue(observed.get(0).message().contains("date_from_sas_days"));
        assertEquals(List.of(), report.armedFindings());
    }


    @Test
    void dateOverACharColumnObservesNothing()
    {
        IDataTable table = MockTable.of().col("AESTDTC", "2020-01-01").build();
        StageBReport report = check("date(AESTDTC) < date(\"2021-01-01\")", table);
        assertEquals(List.of(), of(report, StageBErrorKind.DATE_CONVERSION_OVER_NUMERIC));
    }

    // ------------------------------------------------------------------
    // D76 — the absent-column default from the rule's own expectation
    // ------------------------------------------------------------------


    @Test
    void anAbsentNumericExpectedColumnDefaultsToNumber()
    {
        IDataTable table = MockTable.of().col("USUBJID", "S1").build();
        StageBReport report = check("ECDOSTOT < 5", table);
        List<StageBFinding> absent = of(report, StageBErrorKind.ABSENT_COLUMN);
        assertEquals(1, absent.size());
        assertEquals("ECDOSTOT", absent.get(0).binding());
        assertTrue(absent.get(0).message().contains("MissingValue.MIS"));
        assertEquals(List.of(), report.armedFindings());
    }


    @Test
    void anAbsentColumnWithoutANumericExpectationDefaultsToString()
    {
        IDataTable table = MockTable.of().col("USUBJID", "S1").build();
        // D76a: "otherwise char" absorbs character-expected AND no expectation.
        List<StageBFinding> charExpected = of(check("AEOUT == \"FATAL\"", table),
                StageBErrorKind.ABSENT_COLUMN);
        assertEquals(1, charExpected.size());
        assertTrue(charExpected.get(0).message().contains("string"));
        List<StageBFinding> noExpectation = of(check("empty(AEOUT)", table),
                StageBErrorKind.ABSENT_COLUMN);
        assertEquals(1, noExpectation.size());
        assertTrue(noExpectation.get(0).message().contains("string"));
    }


    /**
     * M8 ({@code PLAN-merged-evaluation-table} W3d): against the MERGED SCHEMA a supplemental
     * qualifier is a column (no absent-column finding, its {@code QVAL} type judged), and a dotted
     * reference is probed like a bare one — absent from the schema (the join lacks it, or is not
     * supplied) ⇒ ABSENT_COLUMN, a declared kind that disagrees ⇒ COLUMN_TYPE_MISMATCH. Without a
     * schema (the legacy arm) the primary's metadata decides as before.
     */
    @Test
    void theMergedSchemaDecidesAbsenceAndTypeOfQualifiersAndDottedReferences()
    {
        IDataTable primary = MockTable.of().col("USUBJID", "S1").build();
        IDataTable schema = MockTable.of().col("USUBJID", "S1").col("AETRTEM", "Y")
                .col("DM.AGE", "54").build();
        String expression = "AETRTEM == \"Y\" and DM.AGE > 50 and DM.SEX == \"F\"";
        StageBReport legacy = StageBChecker.check(rule(expression), primary, true, null, Set.of());
        assertEquals(List.of("AETRTEM"),
                of(legacy, StageBErrorKind.ABSENT_COLUMN).stream().map(StageBFinding::binding)
                        .toList(),
                "without a schema the qualifier is absent and the dotted names are not probed");
        StageBReport merged = StageBChecker.check(rule(expression), primary, true, null, Set.of(),
                schema.getMetaData());
        assertEquals(List.of("DM.SEX"),
                of(merged, StageBErrorKind.ABSENT_COLUMN).stream().map(StageBFinding::binding)
                        .toList(),
                "the schema has AETRTEM and DM.AGE; DM.SEX is absent from the merged schema");
        assertTrue(of(merged, StageBErrorKind.ABSENT_COLUMN).get(0).message()
                .contains("merged schema"));
        assertEquals(List.of("DM.AGE"),
                of(merged, StageBErrorKind.COLUMN_TYPE_MISMATCH).stream()
                        .map(StageBFinding::binding).toList(),
                "DM.AGE is a Char column of the schema read at a numeric position");
        assertEquals(List.of(), merged.armedFindings(), "observe-only, every kind");
    }


    @Test
    void aPresenceProbeArgumentIsNotAnAbsentColumnRead()
    {
        IDataTable table = MockTable.of().col("USUBJID", "S1").build();
        StageBReport report = check("var_exists(\"AEOUT\") and not var_exists(AESMIE)", table);
        assertEquals(List.of(), of(report, StageBErrorKind.ABSENT_COLUMN));
    }


    @Test
    void aDottedReferenceFilesNoStageBFindingAlthoughItNowRecordsAnExpectation()
    {
        // NF §1 (enforced since PLAN-feature-null-free-value-channel-target),
        // PLAN-null-free-value-channel phase 4's BLAST-RADIUS PIN. TypeExpectations now records the
        // dotted form's expectation (owner
        // ruling 2026-09-18 — a dotted variable is a first-class variable), and that recording
        // feeds THIS gate. It must file nothing: a dotted name is resolved through the
        // Match_Datasets join map at evaluation time, and this seam holds only the PRIMARY
        // dataset's metadata, in which "DM.AGE" is never a column. Were the dotted name admitted
        // to valueReadColumns(), every dotted reference in every rule would be reported ABSENT
        // from the primary dataset — false positives, not defects.
        Rule rule = rule("DM.AGE > 30 and DM.ARM == \"PLACEBO\"");
        MatchDataset match = new MatchDataset();
        match.setName("DM");
        rule.setMatchDatasets(List.of(match));
        IDataTable table = MockTable.of().col("USUBJID", "S1").build();
        StageBReport report = StageBChecker.check(rule, table, true, null, Set.of());
        assertEquals(List.of(), of(report, StageBErrorKind.ABSENT_COLUMN),
                "a dotted reference is not an absent PRIMARY column");
        assertEquals(List.of(), of(report, StageBErrorKind.COLUMN_TYPE_MISMATCH),
                "nor can its declared kind be judged here — the joined metadata is not in hand");
        assertEquals(List.of(), of(report, StageBErrorKind.DATE_CONVERSION_OVER_NUMERIC));
        assertEquals(List.of(), report.armedFindings());
        // ⭐ CONTROL: the very same gate, over the very same table, DOES file for the bare form of
        // the same names — so the four emptinesses above are the dotted exclusion, not a checker
        // that has stopped checking.
        assertEquals(1, of(StageBChecker.check(rule("AGE > 30"), table, true, null, Set.of()),
                StageBErrorKind.ABSENT_COLUMN).size());
    }


    @Test
    void aKeyedJoinNeverSuppliesAnAbsentBareColumnSoTheRecordDoesNotHedge()
    {
        // UVC (PLAN-unqualified-joined-column-gate S11): a bare name means the PRIMARY's column,
        // so an ordinary Match_Datasets entry cannot supply it and the record claims no way out.
        // A real table, not a mock (owner: Mockito-free tests); the whole message is pinned, so
        // both its prefix (which dataset lacks the column) and its tail (no hedge) are held.
        Rule rule = rule("DMAGE < 5");
        MatchDataset match = new MatchDataset();
        match.setName("DM");
        match.setKeys(List.of("USUBJID"));
        rule.setMatchDatasets(List.of(match));
        StageBReport report = StageBChecker.check(rule, table("AE", "USUBJID"), true, null,
                Set.of());
        List<StageBFinding> absent = of(report, StageBErrorKind.ABSENT_COLUMN);
        assertEquals(1, absent.size());
        assertEquals("DMAGE", absent.get(0).binding());
        assertEquals("absent from AE; D76 default type number (missing = MissingValue.MIS)",
                absent.get(0).message());
    }


    /**
     * W4 of {@code PLAN-merged-evaluation-table} (MQ1) retired the Child hedge: a Child parent's
     * columns are qualified ({@code AE.AESMIE}), never merged under their bare names, so an absent
     * bare column is absent whatever the rule's entries — {@code Match_Datasets: [null]} included
     * (the loader tolerates it; never an NPE).
     */
    @Test
    void aChildEntrysParentSuppliesNoBareColumnSoTheRecordDoesNotHedge()
    {
        Rule rule = rule("AESMIE != \"Y\"");
        List<MatchDataset> matches = new ArrayList<>();
        matches.add(null);
        rule.setMatchDatasets(matches);
        MatchDataset child = new MatchDataset();
        child.setName("AE");
        child.setChild(Boolean.TRUE);
        child.setKeys(List.of("USUBJID", "IDVAR", "IDVARVAL"));
        matches.add(child);
        StageBReport report = StageBChecker.check(rule, table("SUPPAE", "QNAM"), true, null,
                Set.of());
        List<StageBFinding> absent = of(report, StageBErrorKind.ABSENT_COLUMN);
        assertEquals(1, absent.size());
        assertEquals("AESMIE", absent.get(0).binding());
        assertEquals("absent from SUPPAE; D76 default type string (missing = \"\")",
                absent.get(0).message(),
                "the hedge \"(unless its Child: true parent supplies it)\"" + " retired with W4");
        assertEquals(List.of(), report.armedFindings());
    }


    /** A one-row, all-character real table (the testkit's {@link SyntheticDataTable}). */
    private static IDataTable table(String name, String... columns)
    {
        return new SyntheticDataTable(name, List.of(columns), new String[]
        {
                "S1"
        }, 1);
    }

    // ------------------------------------------------------------------
    // D77b — no `--` survives specialisation
    // ------------------------------------------------------------------


    @Test
    void aSurvivingWildcardReferenceIsAnArmedSpecialiserDefect()
    {
        IDataTable table = MockTable.of().col("AEOCCUR", "N").build();
        StageBReport report = check("--OCCUR != \"N\"", table);
        List<StageBFinding> wildcards = of(report, StageBErrorKind.UNRESOLVED_WILDCARD);
        assertEquals(1, wildcards.size());
        assertEquals("--OCCUR", wildcards.get(0).binding());
        assertTrue(report.armedFindings().contains(wildcards.get(0)));
    }


    @Test
    void withoutAConcreteContractTheWildcardAssertionDoesNotApply()
    {
        // A degraded / synthetic context resolves nothing on purpose (RuleSpecialiser returns
        // the rule unchanged when no domain code is available) — D77b's contract does not hold
        // there and the checker must not pretend it does.
        IDataTable table = MockTable.of().col("AEOCCUR", "N").build();
        StageBReport report = StageBChecker.check(rule("--OCCUR != \"N\""), table, false, null,
                Set.of());
        assertEquals(List.of(), of(report, StageBErrorKind.UNRESOLVED_WILDCARD));
    }


    @Test
    void aSurvivingExistsLiteralWildcardIsCaught()
    {
        // D93c: var_exists("--X") IS specialised (309 corpus sites), so one surviving is the
        // same specialiser defect as a surviving wildcard reference.
        IDataTable table = MockTable.of().col("AEOCCUR", "N").build();
        List<StageBFinding> wildcards = of(check("var_exists(\"--OCCUR\")", table),
                StageBErrorKind.UNRESOLVED_WILDCARD);
        assertEquals(1, wildcards.size());
        assertEquals("--OCCUR", wildcards.get(0).binding());
    }


    @Test
    void theWildcardCarveOutsAreExempt()
    {
        IDataTable table = MockTable.of().col("QNAM", "X").build();
        // D92a: the variable_count family's first argument is the pre-resolution template —
        // exempt both as a quoted literal (not an exists probe) and as a bare operand.
        assertEquals(List.of(), of(check("variable_count(\"--DTC\") > 0", table),
                StageBErrorKind.UNRESOLVED_WILDCARD));
        assertEquals(List.of(),
                of(check("variable_count(--DTC) > 0", table), StageBErrorKind.UNRESOLVED_WILDCARD));
        // D92b: name_pattern= contents are a regex, not a wildcard.
        assertEquals(List.of(), of(check("row_max(QNAM, name_pattern=\"--STDTC\") == \"X\"", table),
                StageBErrorKind.UNRESOLVED_WILDCARD));
        // D93b: a Child:true Match_Datasets name is a pattern, not a reference.
        Rule childRule = rule("QNAM == \"X\"");
        MatchDataset child = new MatchDataset();
        child.setName("SUPP--");
        child.setChild(Boolean.TRUE);
        childRule.setMatchDatasets(List.of(child));
        assertEquals(List.of(), of(StageBChecker.check(childRule, table, true, null, Set.of()),
                StageBErrorKind.UNRESOLVED_WILDCARD));
        // ... while the same name on a non-Child entry is the defect.
        Rule plainRule = rule("QNAM == \"X\"");
        MatchDataset plain = new MatchDataset();
        plain.setName("SUPP--");
        plainRule.setMatchDatasets(List.of(plain));
        assertEquals(1, of(StageBChecker.check(plainRule, table, true, null, Set.of()),
                StageBErrorKind.UNRESOLVED_WILDCARD).size());
    }


    /**
     * A {@code --} surviving in a binding's expression is caught like one in the Check. (Until
     * runbook W8 the vehicle was a declared {@code max} operation record; the binding is a compiled
     * one now, and its expression is a stage-B root.)
     */
    @Test
    void aSurvivingBindingWildcardIsCaught()
    {
        Rule rule = rule("$max_dy > 0");
        rule.setCompiledBindings(List.of(new CompiledBinding("$max_dy",
                CheckExpressionParser.parse("max(--DY)"), List.of(), null)));
        StageBReport report = StageBChecker.check(rule, MockTable.of().col("AEDY", "1").build(),
                true, null, Set.of());
        List<StageBFinding> wildcards = of(report, StageBErrorKind.UNRESOLVED_WILDCARD);
        assertEquals(1, wildcards.size());
        assertEquals("--DY", wildcards.get(0).binding());
    }

    // ------------------------------------------------------------------
    // D89 / D89a — the filter seam (future-armed; MatchDataset has no Filter yet)
    // ------------------------------------------------------------------


    @Test
    void anUndeclaredUnresolvableFilterColumnIsAnArmedBindError()
    {
        List<StageBFinding> findings = new ArrayList<>();
        List<String> skips = new ArrayList<>();
        StageBChecker.checkFilterBinding("AE", List.of("AEOUT"), Set.of("USUBJID", "AESEQ"), null,
                findings, skips);
        assertEquals(1, findings.size());
        assertEquals(StageBErrorKind.FILTER_UNRESOLVABLE, findings.get(0).kind());
        assertEquals("AE.AEOUT", findings.get(0).binding());
        assertTrue(findings.get(0).kind().armed());
        assertEquals(List.of(), skips);
    }


    /**
     * A filter column binds to the joined dataset's column ignoring letter case (owner ruling
     * 2026-09-28, register {@code CIT §1}): {@code AEOUT} against a lowercase {@code aeout} is
     * resolvable, exactly as the filter's own evaluation reads it. Compared case-sensitively it was
     * an armed {@code FILTER_UNRESOLVABLE} error.
     */
    @Test
    void aFilterColumnResolvesAgainstALowercaseJoinedColumn()
    {
        List<StageBFinding> findings = new ArrayList<>();
        List<String> skips = new ArrayList<>();
        StageBChecker.checkFilterBinding("AE", List.of("AEOUT"), Set.of("usubjid", "aeout"), null,
                findings, skips);
        assertEquals(List.of(), findings);
        assertEquals(List.of(), skips);
    }


    @Test
    void aDeclaredUnresolvableFilterColumnSkipsWithAReason()
    {
        VariableRequirement declared = new VariableRequirement();
        declared.setAll(List.of("AE.AEOUT"));
        List<StageBFinding> findings = new ArrayList<>();
        List<String> skips = new ArrayList<>();
        StageBChecker.checkFilterBinding("AE", List.of("AEOUT"), Set.of("USUBJID"), declared,
                findings, skips);
        assertEquals(List.of(), findings);
        assertEquals(1, skips.size());
        assertTrue(skips.get(0).contains("AE.AEOUT"));
    }


    /**
     * ⛔ {@code All_Or_None} is <b>not</b> a declaration in D89a's sense (review round 1, M2 of
     * {@code PLAN-join-key-pairing}): D89a's premise is that the declaring facet skips the rule
     * before the bind is reached, and an {@code All_Or_None} group is satisfied — the rule runs —
     * when both sides are absent. So a filter column declared only there keeps the armed
     * {@code FILTER_UNRESOLVABLE} finding; reading the facet as a declaration would turn that
     * study's error into a silent skip.
     */
    @Test
    void aFilterColumnDeclaredOnlyInAllOrNoneStaysAnArmedError()
    {
        VariableRequirement declared = new VariableRequirement();
        declared.setAllOrNoneGroups(
                List.of(List.of("DM.ARM", "DM.ARMCD"), List.of("AEOUT", "AE.AEOUT")));
        List<StageBFinding> findings = new ArrayList<>();
        List<String> skips = new ArrayList<>();
        StageBChecker.checkFilterBinding("AE", List.of("AEOUT"), Set.of("USUBJID"), declared,
                findings, skips);
        assertEquals(List.of(), skips,
                "an All_Or_None entry must not read as a D89a declaration — the group runs when"
                        + " both sides are absent, so there is no skip for it to stand in for");
        assertEquals(1, findings.size(), findings.toString());
        assertEquals(StageBErrorKind.FILTER_UNRESOLVABLE, findings.get(0).kind());
        assertTrue(findings.get(0).message().contains("AE.AEOUT"), findings.get(0).message());
    }


    /**
     * D89a reads the {@code Any} facet through {@code anyUnion()} since {@code Any} became groups
     * ({@code plans/done/PLAN-any-variable-sets.md} phase 4): the declaration is about which
     * qualified names the rule owns up to, not about the disjunction, so an entry in group TWO must
     * count exactly like one in group one — or like one in {@code All}.
     */
    @Test
    void aFilterColumnDeclaredInAnySecondGroupSkipsWithAReason()
    {
        VariableRequirement declared = new VariableRequirement();
        declared.setAnyGroups(
                List.of(List.of("DM.ARM", "DM.ARMCD"), List.of("AE.AEOUT", "AE.AESEV")));
        List<StageBFinding> findings = new ArrayList<>();
        List<String> skips = new ArrayList<>();
        StageBChecker.checkFilterBinding("AE", List.of("AEOUT"), Set.of("USUBJID"), declared,
                findings, skips);
        assertEquals(List.of(), findings,
                "a qualified entry in group 2 must reach declaresVariable through anyUnion()");
        assertEquals(1, skips.size());
        assertTrue(skips.get(0).contains("AE.AEOUT"));
    }


    /**
     * ⛔⛔ Review finding <b>H1</b> of {@code PLAN-variable-type-requirements}: a TYPE-TAGGED
     * declaration must still count as declaring the column.
     *
     * <p>
     * {@code declaresVariable} compared raw entry text with {@code List.contains}, so
     * {@code All: ["AE.AESEV:C"]} stopped being recognised as declaring {@code AE.AESEV} and D89's
     * <i>"declare ⇒ skip"</i> contract broke the wrong way — the rule emitted an armed
     * {@code FILTER_UNRESOLVABLE} finding where the author had asked for a clean skip. Nothing
     * failed; only the disposition changed. That is the exact ERROR-instead-of-SKIP outcome the
     * type-requirement feature exists to remove, so shipping it from this plan would have been the
     * plan defeating its own purpose.
     * </p>
     */
    @Test
    void aTypeTaggedDeclarationStillDeclaresTheFilterColumn()
    {
        for (String entry : List.of("AE.AESEV:C", "AE.AESEV:Char", "AE.AESEV:n", "AE.AESEV"))
        {
            VariableRequirement declared = new VariableRequirement();
            declared.setAll(List.of(entry));
            List<StageBFinding> findings = new ArrayList<>();
            List<String> skips = new ArrayList<>();
            StageBChecker.checkFilterBinding("AE", List.of("AESEV"), Set.of("USUBJID"), declared,
                    findings, skips);
            assertEquals(List.of(), findings,
                    entry + " must declare AE.AESEV, so no armed finding");
            assertEquals(1, skips.size(), entry + " must skip instead");
        }
    }


    /** The mirror control: an unrelated tagged entry must NOT be read as declaring the column. */
    @Test
    void aTaggedDeclarationOfAnotherColumnDoesNotCount()
    {
        VariableRequirement declared = new VariableRequirement();
        declared.setAll(List.of("AE.AEOUT:C"));
        List<StageBFinding> findings = new ArrayList<>();
        List<String> skips = new ArrayList<>();
        StageBChecker.checkFilterBinding("AE", List.of("AESEV"), Set.of("USUBJID"), declared,
                findings, skips);
        assertEquals(1, findings.size(), "AE.AEOUT:C says nothing about AE.AESEV");
        assertEquals(StageBErrorKind.FILTER_UNRESOLVABLE, findings.get(0).kind());
    }


    @Test
    void aResolvableFilterColumnPassesSilently()
    {
        List<StageBFinding> findings = new ArrayList<>();
        List<String> skips = new ArrayList<>();
        StageBChecker.checkFilterBinding("AE", List.of("AEOUT"), Set.of("AEOUT"), null, findings,
                skips);
        assertEquals(List.of(), findings);
        assertEquals(List.of(), skips);
    }

    // ------------------------------------------------------------------
    // 5b-J — the widened seam (D104d): Filter wiring and the _matched_ binding
    // ------------------------------------------------------------------


    private static Rule ruleWithFilteredJoin(String expression, String filter)
    {
        Rule rule = rule(expression);
        MatchDataset match = new MatchDataset();
        match.setName("AE");
        match.setKeys(List.of("USUBJID"));
        match.setJoinType("left");
        match.setFilter(filter);
        rule.setMatchDatasets(List.of(match));
        return rule;
    }


    @Test
    void theWiredFilterCheckResolvesTheRightInventory()
    {
        Rule rule = ruleWithFilteredJoin("not AE._matched_", "AEOUT == \"FATAL\"");
        IDataTable primary = MockTable.of().col("USUBJID", "P1").build();
        // AE carries AEOUT -> clean; carries only AESEQ -> armed FILTER_UNRESOLVABLE naming it
        StageBReport clean = StageBChecker.check(rule, primary, true,
                ds -> "AE".equals(ds) ? Set.of("USUBJID", "AEOUT") : null, Set.of());
        assertEquals(List.of(), clean.findings());
        StageBReport missing = StageBChecker.check(rule, primary, true,
                ds -> "AE".equals(ds) ? Set.of("USUBJID", "AESEQ") : null, Set.of());
        List<StageBFinding> armed = of(missing, StageBErrorKind.FILTER_UNRESOLVABLE);
        assertEquals(1, armed.size());
        assertEquals("AE.AEOUT", armed.get(0).binding());
    }


    @Test
    void anUnresolvableFilterDatasetMakesEveryFilterColumnUnresolvable()
    {
        // D89a: "one declaration covers both absences" — the absent DATASET flows through the
        // same per-column decision as the absent column.
        Rule rule = ruleWithFilteredJoin("not AE._matched_", "AEOUT == \"FATAL\"");
        IDataTable primary = MockTable.of().col("USUBJID", "P1").build();
        StageBReport report = StageBChecker.check(rule, primary, true, ds -> null, Set.of());
        assertEquals(1, of(report, StageBErrorKind.FILTER_UNRESOLVABLE).size());
        // and the flag over the same unresolvable dataset files its own armed error
        assertEquals(1, of(report, StageBErrorKind.MATCHED_FLAG_UNRESOLVABLE).size());
    }


    @Test
    void theNullInventoryOverloadKeepsTheChecksOff()
    {
        // The 3-arg overload has no inventory: the Filter/_matched_ checks must stay OFF, not
        // misreport every foreign dataset as unresolvable.
        Rule rule = ruleWithFilteredJoin("not AE._matched_", "AEOUT == \"FATAL\"");
        IDataTable primary = MockTable.of().col("USUBJID", "P1").build();
        StageBReport report = StageBChecker.check(rule, primary, true, null, Set.of());
        assertEquals(List.of(), of(report, StageBErrorKind.FILTER_UNRESOLVABLE));
        assertEquals(List.of(), of(report, StageBErrorKind.MATCHED_FLAG_UNRESOLVABLE));
    }


    @Test
    void anUnresolvableFlagDatasetIsAnArmedBindError()
    {
        Rule rule = rule("not AE._matched_");
        MatchDataset match = new MatchDataset();
        match.setName("AE");
        match.setKeys(List.of("USUBJID"));
        match.setJoinType("left");
        rule.setMatchDatasets(List.of(match));
        IDataTable primary = MockTable.of().col("USUBJID", "P1").build();
        StageBReport report = StageBChecker.check(rule, primary, true, ds -> null, Set.of());
        List<StageBFinding> armed = of(report, StageBErrorKind.MATCHED_FLAG_UNRESOLVABLE);
        assertEquals(1, armed.size());
        assertEquals("AE._matched_", armed.get(0).binding());
        assertTrue(armed.get(0).kind().armed());
    }


    /**
     * W5 of {@code PLAN-merged-evaluation-table} (P-14, P-1): under a forward RELREC entry a
     * related domain's flag ({@code AE._matched_} — "this row carries an AE record") is the view's
     * to answer, false on every row when the study has no AE or no relationship names it — never
     * {@code MATCHED_FLAG_UNRESOLVABLE}. The entry's own flag ({@code RELREC._matched_}) is judged
     * on the RELREC dataset as before.
     */
    @Test
    void aRelatedDomainFlagUnderAForwardRelrecEntryIsTheViewsToAnswer()
    {
        Rule rule = rule("not AE._matched_");
        MatchDataset match = new MatchDataset();
        match.setName("RELREC");
        match.setJoinType("left");
        rule.setMatchDatasets(List.of(match));
        IDataTable primary = MockTable.of().col("USUBJID", "P1").build();
        StageBReport report = StageBChecker.check(rule, primary, true, ds -> null, Set.of());
        assertEquals(List.of(), of(report, StageBErrorKind.MATCHED_FLAG_UNRESOLVABLE));
        // the entry's own flag still needs the RELREC dataset
        Rule own = rule("not RELREC._matched_");
        own.setMatchDatasets(List.of(match));
        StageBReport ownReport = StageBChecker.check(own, primary, true, ds -> null, Set.of());
        assertEquals(1, of(ownReport, StageBErrorKind.MATCHED_FLAG_UNRESOLVABLE).size());
        // control: the same flag on a keyed entry named otherwise stays an armed bind error
        MatchDataset keyed = new MatchDataset();
        keyed.setName("DM");
        keyed.setKeys(List.of("USUBJID"));
        keyed.setJoinType("left");
        Rule control = rule("not AE._matched_");
        control.setMatchDatasets(List.of(keyed));
        StageBReport controlReport = StageBChecker.check(control, primary, true, ds -> null,
                Set.of());
        assertEquals(1, of(controlReport, StageBErrorKind.MATCHED_FLAG_UNRESOLVABLE).size());
    }


    /**
     * The {@code declaresDataset} half of M2 (review round 2, T-L1): a {@code TV.} entry that lives
     * only in an {@code All_Or_None} group does not declare TV for a {@code _matched_} flag — the
     * group is satisfied when both sides are absent, so the rule runs and the flag over the missing
     * dataset is the armed error, not a skip.
     */
    @Test
    void aFlagDatasetNamedOnlyInAllOrNoneStaysAnArmedBindError()
    {
        Rule rule = rule("not TV._matched_");
        MatchDataset match = new MatchDataset();
        match.setName("TV");
        match.setKeys(List.of("VISITNUM"));
        match.setJoinType("left");
        rule.setMatchDatasets(List.of(match));
        net.cumba.corej.core.model.Requirements requirements = new net.cumba.corej.core.model.Requirements();
        VariableRequirement variables = new VariableRequirement();
        variables.setAllOrNoneGroups(List.of(List.of("VISITDY", "TV.VISITDY")));
        requirements.setVariables(variables);
        rule.setRequirements(requirements);
        IDataTable primary = MockTable.of().col("USUBJID", "P1").col("VISITNUM", "1").build();
        StageBReport report = StageBChecker.check(rule, primary, true, ds -> null, Set.of());
        assertEquals(List.of(), report.skips(),
                "an All_Or_None entry must not declare the dataset — the group runs when both"
                        + " sides are absent, so there is no skip for it to stand in for");
        List<StageBFinding> armed = of(report, StageBErrorKind.MATCHED_FLAG_UNRESOLVABLE);
        assertEquals(1, armed.size(), report.findings().toString());
        assertEquals("TV._matched_", armed.get(0).binding());
    }


    @Test
    void aDeclaredFlagDatasetSkipsInsteadOfErroring()
    {
        // D89a — Requirements.Datasets naming the dataset, or any qualified Variables entry on
        // it, is the author's declared intent: skip, never error.
        Rule rule = rule("not AE._matched_");
        net.cumba.corej.core.model.Requirements requirements = new net.cumba.corej.core.model.Requirements();
        requirements.setDatasets(List.of("AE"));
        rule.setRequirements(requirements);
        IDataTable primary = MockTable.of().col("USUBJID", "P1").build();
        StageBReport report = StageBChecker.check(rule, primary, true, ds -> null, Set.of());
        assertEquals(List.of(), report.findings());
        assertEquals(1, report.skips().size());
        assertTrue(report.skips().get(0).contains("AE._matched_"));
    }


    @Test
    void aQualifiedVariablesEntryAlsoCountsAsDeclared()
    {
        Rule rule = rule("not AE._matched_");
        net.cumba.corej.core.model.Requirements requirements = new net.cumba.corej.core.model.Requirements();
        VariableRequirement variables = new VariableRequirement();
        variables.setAll(List.of("AE.AESEQ"));
        requirements.setVariables(variables);
        rule.setRequirements(requirements);
        IDataTable primary = MockTable.of().col("USUBJID", "P1").build();
        StageBReport report = StageBChecker.check(rule, primary, true, ds -> null, Set.of());
        assertEquals(List.of(), report.findings());
        assertEquals(1, report.skips().size());
    }


    @Test
    void aSuppressedFlagDatasetNeedsNothingHere()
    {
        // AbsentDatasetSkip already folded the reader and the absence is reported once by the
        // presence rule (K5b) — stage B must neither error nor skip.
        Rule rule = rule("not AE._matched_");
        IDataTable primary = MockTable.of().col("USUBJID", "P1").build();
        StageBReport report = StageBChecker.check(rule, primary, true, ds -> null, Set.of("AE"));
        assertEquals(List.of(), report.findings());
        assertEquals(List.of(), report.skips());
    }


    @Test
    void aResolvableFlagDatasetPassesSilently()
    {
        Rule rule = rule("not AE._matched_");
        IDataTable primary = MockTable.of().col("USUBJID", "P1").build();
        StageBReport report = StageBChecker.check(rule, primary, true,
                ds -> Set.of("USUBJID", "AESEQ"), Set.of());
        assertEquals(List.of(), report.findings());
        assertEquals(List.of(), report.skips());
    }

    // ------------------------------------------------------------------
    // Harness
    // ------------------------------------------------------------------


    @Test
    void runAndApplyOffersTheReportToTheObserver()
    {
        AtomicReference<StageBReport> seen = new AtomicReference<>();
        StageBChecker.setObserver((rule, report) -> seen.set(report));
        StageBReport returned = StageBChecker.runAndApply(rule("AESEQ > 5"),
                MockTable.of().col("AESEQ", "1").build(), true, null, Set.of());
        assertNotNull(seen.get());
        assertEquals(1, seen.get().observedFindings().size());
        assertEquals(seen.get(), returned, "the caller gets the report the observer saw");
        assertEquals(List.of(StageBErrorKind.COLUMN_TYPE_MISMATCH),
                returned.findings().stream().map(StageBFinding::kind).toList());
        assertEquals("AESEQ", returned.findings().get(0).binding());
    }


    @Test
    void aCheckerFailureIsAFindingNeverAThrowAndNeverArmed()
    {
        Rule broken = new Rule()
        {

            @Override
            public List<MatchDataset> getMatchDatasets()
            {
                throw new IllegalStateException("boom");
            }
        };
        broken.setCheckExpr(CheckExpressionParser.parse("AESEQ > 5"));
        StageBReport report = StageBChecker.check(broken, MockTable.of().col("AESEQ", "1").build(),
                true, null, Set.of());
        List<StageBFinding> failures = of(report, StageBErrorKind.CHECKER_FAILURE);
        assertEquals(1, failures.size());
        assertEquals(List.of(), report.armedFindings());
    }


    @Test
    void aRuleWithoutANativeExpressionReportsNothing()
    {
        StageBReport report = StageBChecker.check(new Rule(),
                MockTable.of().col("AESEQ", "1").build(), true, null, Set.of());
        assertEquals(List.of(), report.findings());
        assertEquals(List.of(), report.skips());
    }

    // ------------------------------------------------------------------
    // Pack CJ-2 W1: every walker finds its hit at every composite position (ExprNesting) — the
    // walkers were tested with the hit at the top level only.
    // ------------------------------------------------------------------


    /**
     * {@link ExprNesting#operand} plus the hit inside a keyword argument
     * ({@code record_count(filter=(H == P)) > 0}), a position it does not place.
     */
    private static List<ExprNesting.Placed> operandAndKwargPlacements(String hit, String partner,
            String neutral)
    {
        List<ExprNesting.Placed> placed = new ArrayList<>(
                ExprNesting.operand(hit, partner, neutral));
        placed.add(new ExprNesting.Placed("kwarg",
                "record_count(filter=((" + hit + ") == " + partner + ")) > 0"));
        return placed;
    }


    static List<ExprNesting.Placed> survivingWildcardPlacements()
    {
        return operandAndKwargPlacements("--OCCUR", "\"N\"", NoCheckAssertions.NEUTRAL_CHECK);
    }


    /** {@code collectExprWildcards}: a surviving {@code --} anywhere in the Check. */
    @ParameterizedTest
    @MethodSource("survivingWildcardPlacements")
    void aSurvivingWildcardIsCaughtWhereverItStands(ExprNesting.Placed placed)
    {
        IDataTable table = MockTable.of().col("USUBJID", "x").col("AEOCCUR", "N").build();
        List<StageBFinding> wildcards = of(check(placed.text(), table),
                StageBErrorKind.UNRESOLVED_WILDCARD);
        assertEquals(List.of("--OCCUR"), wildcards.stream().map(StageBFinding::binding).toList(),
                placed.text());
    }


    /** {@code addWildcards}: a {@code --} surviving in the Grouping / Output_Variables lists. */
    @Test
    void aSurvivingWildcardInTheVariableListsIsCaught()
    {
        IDataTable table = MockTable.of().col("USUBJID", "x").col("AESEQ", "1").build();
        Rule rule = rule(NoCheckAssertions.NEUTRAL_CHECK);
        rule.setGrouping(TestGrouping.of(List.of("USUBJID", "--GRPID")));
        rule.setEffectiveOutputVariables(List.of("USUBJID", "--SEQ"));
        assertEquals(List.of("--GRPID", "--SEQ"),
                of(StageBChecker.check(rule, table, true, null, Set.of()),
                        StageBErrorKind.UNRESOLVED_WILDCARD).stream().map(StageBFinding::binding)
                                .toList());
    }


    static List<ExprNesting.Placed> unresolvableFilterColumnPlacements()
    {
        return operandAndKwargPlacements("AEOUT", "\"FATAL\"", "AESEQ == 1");
    }


    /** {@code collectPlainColumns}: an unresolvable filter column anywhere in the Filter. */
    @ParameterizedTest
    @MethodSource("unresolvableFilterColumnPlacements")
    void anUnresolvableFilterColumnIsFoundWhereverItStands(ExprNesting.Placed placed)
    {
        Rule rule = ruleWithFilteredJoin("not AE._matched_", placed.text());
        IDataTable primary = MockTable.of().col("USUBJID", "P1").build();
        StageBReport report = StageBChecker.check(rule, primary, true,
                ds -> "AE".equals(ds) ? Set.of("USUBJID", "AESEQ") : null, Set.of());
        assertEquals(List.of("AE.AEOUT"), of(report, StageBErrorKind.FILTER_UNRESOLVABLE).stream()
                .map(StageBFinding::binding).toList(), placed.text());
    }


    static List<ExprNesting.Placed> unresolvableFlagPlacements()
    {
        String neutral = NoCheckAssertions.NEUTRAL_CHECK;
        List<ExprNesting.Placed> placed = new ArrayList<>(
                ExprNesting.condition("AE._matched_", neutral));
        placed.add(new ExprNesting.Placed("joined-arg", "any(joined(AE._matched_))"));
        placed.add(new ExprNesting.Placed("kwarg", "record_count(filter=(AE._matched_)) > 0"));
        // value positions are stage A's MATCHED_FLAG_INVALID at load; stage B still binds the
        // flag wherever it reads it (the right operand, a list item)
        placed.addAll(ExprNesting.operand("AE._matched_", "\"Y\"", neutral));
        return placed;
    }


    /** {@code collectMatchedFlagRefs}: an unresolvable flag dataset wherever the flag stands. */
    @ParameterizedTest
    @MethodSource("unresolvableFlagPlacements")
    void anUnresolvableFlagDatasetIsFoundWhereverTheFlagStands(ExprNesting.Placed placed)
    {
        Rule rule = rule(placed.text());
        MatchDataset match = new MatchDataset();
        match.setName("AE");
        match.setKeys(List.of("USUBJID"));
        match.setJoinType("left");
        rule.setMatchDatasets(List.of(match));
        IDataTable primary = MockTable.of().col("USUBJID", "P1").build();
        StageBReport report = StageBChecker.check(rule, primary, true, ds -> null, Set.of());
        assertEquals(List.of("AE._matched_"), of(report, StageBErrorKind.MATCHED_FLAG_UNRESOLVABLE)
                .stream().map(StageBFinding::binding).toList(), placed.text());
    }
}
