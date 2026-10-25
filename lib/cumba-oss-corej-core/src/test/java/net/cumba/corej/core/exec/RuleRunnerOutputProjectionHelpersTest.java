package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.cumba.corej.core.model.MatchDataset;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import net.cumba.datatable.values.IDataValue;
import org.junit.jupiter.api.Test;

/**
 * Outcome-level pins for the {@code RuleRunner} output-projection helpers — the code that decides
 * <b>what a finding says</b>: {@code extractOutputValues} (which columns / $-results / joined
 * values a violation reports), {@code scalarToString} / {@code renderCollection} (how an
 * Operation-resolved value is rendered into the report), {@code readRowIdentity} (the USUBJID/--SEQ
 * identity attached to a row finding), {@code buildJoinedDatasets} (which key a joined lookup is
 * registered under) and the Output_Variables inference over {@code any} / {@code not} Check trees.
 * A mutant in any of these changes the content of a reported finding while the rule still "fires" —
 * the invisible-harm case — so every test asserts exact rendered values, including the negative
 * side of each guard.
 */
class RuleRunnerOutputProjectionHelpersTest
{

    private static net.cumba.corej.core.model.CheckConditionExpression expr(String source)
    {
        return new net.cumba.corej.core.model.CheckConditionExpression(
                net.cumba.corej.core.expr.CheckExpressionParser.parse(source), source);
    }


    private static EvaluationContext ctx(IDataTable table)
    {
        return EvaluationContext.builder().table(table).build();
    }


    private static Map<String, String> extract(IDataTable table, EvaluationContext ctx,
            List<String> ovs, long row)
    {
        return RuleRunner.extractOutputValues(table, ctx, ovs, row);
    }

    // -----------------------------------------------------------------------
    // scalarToString via the $-variable branch of extractOutputValues
    // -----------------------------------------------------------------------


    /** Renders one $-variable through extractOutputValues and returns the reported string. */
    private static String render(Object value)
    {
        IDataTable t = MockTable.of().name("AE").col("AETERM", "x").build();
        EvaluationContext ctx = EvaluationContext.builder().table(t).variables(Map.of("$v", value))
                .build();
        Map<String, String> out = extract(t, ctx, List.of("$v"), 0);
        assertTrue(out.containsKey("$v"), "the $-variable must be reported");
        return out.get("$v");
    }


    /**
     * A numeric operation result renders like a numeric cell ("10", never "10.0") — EC-39: a
     * finding whose {@code max} disagrees with the cell it summarises is incoherent.
     */
    @Test
    void numericOperationResultRendersCanonically()
    {
        assertEquals("10", render(10.0d));
    }


    /**
     * A long String renders in full through the CharSequence branch — the 1024-char opaque-type
     * truncation must NOT apply to genuine strings (a truncated codelist term would misreport the
     * offending value).
     */
    @Test
    void longStringRendersUntruncated()
    {
        String s = "s".repeat(2000);
        assertEquals(s, render(s));
    }


    /**
     * Collection rendering: exact bracket/comma form, and a 100-char element is truncated at 64
     * with an ellipsis — but ONLY beyond 64 (an exactly-64-char element stays intact). Pins the
     * {@code rendered.length() > 64} boundary and the per-element separator increment; a mutant in
     * either garbles every list-valued finding.
     */
    @Test
    void collectionElementsAreCommaSeparatedAndCappedAt64Chars()
    {
        assertEquals("[a, b]", render(List.of("a", "b")));
        String at64 = "e".repeat(64);
        assertEquals("[" + at64 + "]", render(List.of(at64)));
        String over = "f".repeat(100);
        assertEquals("[" + "f".repeat(64) + "…]", render(List.of(over)));
    }


    /** An empty collection renders as the literal {@code []}, never as an empty string. */
    @Test
    void emptyCollectionRendersAsBrackets()
    {
        assertEquals("[]", render(List.of()));
    }


    /** A Map renders through its entry set. */
    @Test
    void mapRendersThroughTheCollectionPath()
    {
        assertEquals("[k=v]", render(Map.of("k", "v")));
    }


    /**
     * An array is NOT a list value (register {@code NNL §1}; {@code PLAN-no-null-list-elements}
     * review round 1, LOW-2, and round 2, LOW): no operation result or variable is one, so
     * {@code scalarToString}'s array arm — which this test once pinned as {@code "[x, y]"} — was
     * dead and was deleted in round 1. Round 1 then let an array fall through to the opaque
     * {@code toString} fallback, which put {@code "[Ljava.lang.Object;@…"} into a finding. Round 2
     * makes it fail loud instead: an array reaching the report path is a producer defect, never a
     * value to render. Red before: both arrays rendered as {@code "[I@…"} /
     * {@code "[Ljava.lang.Object;@…"}.
     */
    @Test
    void anArrayIsNotAListValueAndThrows()
    {
        int[] primitive =
        {
                1, 2
        };
        IllegalStateException p = assertThrows(IllegalStateException.class, () -> render(primitive),
                "a primitive array is refused, not rendered as [I@…");
        assertEquals("an array is not a list value (NNL §1)", p.getMessage());
        Object[] objects =
        {
                "x", "y"
        };
        IllegalStateException o = assertThrows(IllegalStateException.class, () -> render(objects),
                "an Object[] is refused too, neither rendered as the list \"[x, y]\" nor as"
                        + " [Ljava.lang.Object;@…");
        assertEquals("an array is not a list value (NNL §1)", o.getMessage());
    }


    /**
     * The MO3 (b) cap (owner 2026-10-21, {@code PLAN-corej-memory-footprint} §1.2: <i>"I would even
     * cap at 20 elements max."</i>): rendering stops at exactly 20 elements and reports the true
     * remainder count ({@code size - i}). A mutant flipping the subtraction would report a
     * fabricated remainder in the finding; one moving the cut by one would print 19 or 21.
     */
    @Test
    void aCollectionIsCappedAtTwentyElementsWithTheTrueRemainder()
    {
        List<String> big = new ArrayList<>(1_000_002);
        for (int i = 0; i < 1_000_002; i++)
        {
            big.add("e" + (i + 1));
        }
        String rendered = render(big);
        StringBuilder expected = new StringBuilder("[");
        for (int i = 1; i <= 20; i++)
        {
            expected.append(i > 1 ? ", " : "").append('e').append(i);
        }
        expected.append(", … (999982 more)]");
        assertEquals(expected.toString(), rendered);
        assertEquals(
                "[e1, e2, e3, e4, e5, e6, e7, e8, e9, e10, e11, e12, e13, e14, e15, e16, e17,"
                        + " e18, e19, e20]",
                render(big.subList(0, 20)), "exactly 20 elements print whole");
        assertTrue(render(big.subList(0, 21)).endsWith(", e20, … (1 more)]"));
    }


    /**
     * Opaque (non-String, non-Collection) values fall back to {@code toString()} bounded at 1024
     * chars — 1024 exactly stays intact (boundary), 1025 truncates with an ellipsis.
     */
    @Test
    void opaqueToStringIsBoundedAt1024()
    {
        Object at1024 = new Object()
        {

            @Override
            public String toString()
            {
                return "o".repeat(1024);
            }
        };
        assertEquals("o".repeat(1024), render(at1024));
        Object over = new Object()
        {

            @Override
            public String toString()
            {
                return "p".repeat(1025);
            }
        };
        assertEquals("p".repeat(1024) + "…", render(over));
    }

    // -----------------------------------------------------------------------
    // extractOutputValues — joined-dataset and virtual-name resolution
    // -----------------------------------------------------------------------


    private static JoinLookup lookupReturning(String columnName, String value, boolean hasColumn)
    {
        return new JoinLookup()
        {

            @Override
            public IDataValue lookupValue(IDataTable primaryTable, long row, String col,
                    boolean numericExpected)
            {
                return TextJoinLookups.cell(columnName.equals(col) ? value : null);
            }


            @Override
            public boolean hasColumn(IDataTable primaryTable, long row, String col)
            {
                return hasColumn && columnName.equals(col);
            }


            @Override
            public String getDatasetName()
            {
                return "DM";
            }
        };
    }


    /**
     * A dot-qualified joined output variable: present-with-value reports the value;
     * present-but-missing (lookup null, column exists) reports the missing's MARKER (owner
     * 2026-09-25, {@code PLAN-member-set-identity-hardening} §7 Q1); a column absent from the
     * merged frame is omitted entirely (§2c of {@code PLAN-joined-value-accessor}). A negation of
     * the existence test swaps "omitted" and "reported", silently changing what the sponsor sees.
     */
    @Test
    void dotQualifiedJoinedValuePresentMissingAndAbsent()
    {
        IDataTable t = MockTable.of().name("AE").col("AETERM", "x").build();
        EvaluationContext present = EvaluationContext.builder().table(t)
                .mergedView(
                        ExecCalls.joinsView(Map.of("DM", lookupReturning("ARM", "PLACEBO", true))))
                .build();
        assertEquals(Map.of("DM.ARM", "PLACEBO"), extract(t, present, List.of("DM.ARM"), 0));

        // The lookup only knows OTHER, so ARM is absent from the merged frame entirely.
        EvaluationContext missingValue = EvaluationContext.builder().table(t)
                .mergedView(ExecCalls.joinsView(Map.of("DM", lookupReturning("OTHER", "v", true))))
                .build();
        assertEquals(Map.of(), extract(t, missingValue, List.of("DM.ARM"), 0),
                "a column absent from the merged frame is omitted");

        JoinLookup nullValueButPresent = new JoinLookup()
        {

            @Override
            public IDataValue lookupValue(IDataTable primaryTable, long row, String col,
                    boolean numericExpected)
            {
                return TextJoinLookups.cell(null);
            }


            @Override
            public String getDatasetName()
            {
                return "DM";
            }
        };
        EvaluationContext presentButMissing = EvaluationContext.builder().table(t)
                .mergedView(ExecCalls.joinsView(Map.of("DM", nullValueButPresent))).build();
        // ⚠ This stub answers no text, which TextJoinLookups.cell reads as
        // ScalarSemantics.computedMissing(), i.e. MIS.
        assertEquals(Map.of("DM.ARM", "."), extract(t, presentButMissing, List.of("DM.ARM"), 0),
                "present-but-missing keeps the key and prints the MARKER (Q1) — it printed \"\""
                        + " until 2026-09-25");
    }


    private static JoinLookup lookupValueReturning(net.cumba.datatable.values.IDataValue value)
    {
        return new JoinLookup()
        {

            @Override
            public net.cumba.datatable.values.IDataValue lookupValue(IDataTable primaryTable,
                    long row, String columnName, boolean numericExpected)
            {
                return value;
            }


            @Override
            public String getDatasetName()
            {
                return "DM";
            }
        };
    }


    private static String reportedAs(net.cumba.datatable.values.IDataValue value)
    {
        IDataTable t = MockTable.of().name("AE").col("AETERM", "x").build();
        EvaluationContext ctx = EvaluationContext.builder().table(t)
                .mergedView(ExecCalls.joinsView(Map.of("DM", lookupValueReturning(value)))).build();
        Map<String, String> out = extract(t, ctx, List.of("DM.X"), 0);
        assertTrue(out.containsKey("DM.X"), "an existing joined column is always reported");
        return out.get("DM.X");
    }


    /**
     * ⭐⭐ {@code PLAN-member-set-identity-hardening} §7 Q1, owner 2026-09-25: <i>"print the marker.
     * Accepted that this might look like a literal."</i> A missing joined output prints the
     * missing's own marker, and each marker its own — a blank stays {@code ""}, so the report keeps
     * "there and blank" apart from "there and missing".
     */
    @Test
    void aMissingJoinedOutputPrintsItsMarkerAndABlankStaysEmpty()
    {
        assertEquals(".",
                reportedAs(new net.cumba.datatable.values.DataValueMissing(
                        net.cumba.datatable.values.MissingValue.MIS)),
                "the generic missing prints '.'");
        assertEquals(".A",
                reportedAs(new net.cumba.datatable.values.DataValueMissing(
                        net.cumba.datatable.values.MissingValue.MIS_A)),
                "a special missing prints ITS marker, not the generic one");
        assertEquals("", reportedAs(net.cumba.corej.core.expr.eval.DataValues.of("")),
                "a present blank is still reported as \"\" — the distinction Q1 exists for");
        assertEquals("PLACEBO", reportedAs(net.cumba.corej.core.expr.eval.DataValues.of("PLACEBO")),
                "a present value is reported verbatim");
    }


    /**
     * ⭐ {@code D72} / {@code NF §9c} — a merged column behaves in EVERY respect like a primary one,
     * so the primary output column prints a missing exactly as the joined output does, and a
     * present blank stays {@code ""} on both.
     */
    @Test
    void aMissingPrimaryOutputPrintsItsMarkerLikeAJoinedOne()
    {
        IDataTable t = MockTable.of().name("AE").colSasMissing("AEPTCD", "10003041", null)
                .col("AETERM", "x", "").build();
        assertEquals(Map.of("AEPTCD", ".", "AETERM", ""),
                extract(t, EvaluationContext.builder().table(t).build(),
                        List.of("AEPTCD", "AETERM"), 1),
                "row 1: the missing code prints '.', the blank term stays \"\"");
        assertEquals(Map.of("AEPTCD", "10003041", "AETERM", "x"), extract(t,
                EvaluationContext.builder().table(t).build(), List.of("AEPTCD", "AETERM"), 0),
                "row 0: present values are unchanged");
    }


    /** The one rendering every output site shares, pinned directly. */
    @Test
    void reportedValueRendersAMissingAsItsMarkerAndAPresentValueVerbatim()
    {
        assertEquals(".A", RuleRunner.reportedValue(new net.cumba.datatable.values.DataValueMissing(
                net.cumba.datatable.values.MissingValue.MIS_A)));
        assertEquals("",
                RuleRunner.reportedValue(net.cumba.corej.core.expr.eval.DataValues.of("")));
        assertEquals("abc",
                RuleRunner.reportedValue(net.cumba.corej.core.expr.eval.DataValues.of("abc")));
    }


    /**
     * ⚠ A missing carried as a NaN inside a {@code DataValueDouble} prints its marker, never the
     * double's {@code "NaN"} rendering — why the site reads {@code TypedValue.missingIdentityOf}
     * and renders the IDENTITY (the accessor plan's terminal review MED-2).
     */
    @Test
    void aNanCarriedMissingPrintsItsMarkerNotNaN()
    {
        assertEquals(".B",
                reportedAs(new net.cumba.datatable.values.DataValueDouble(
                        net.cumba.datatable.values.MissingValue.MIS_B.asDouble())),
                "the NaN payload names .B, so .B is printed — never \"NaN\"");
    }


    /**
     * An UNqualified name that only exists in a joined dataset resolves through the joined-lookup
     * fallback (e.g. RFSTDTC referenced without the DM. prefix); an unresolvable name is omitted,
     * never emitted as a null-valued key.
     */
    @Test
    void anUnqualifiedNameIsNEVERResolvedFromAJoinedDatasetInTheReportedValues()
    {
        IDataTable t = MockTable.of().name("AE").col("AETERM", "x").build();
        EvaluationContext ctx = EvaluationContext.builder().table(t)
                .mergedView(ExecCalls
                        .joinsView(Map.of("DM", lookupReturning("RFSTDTC", "2020-01-01", true))))
                .build();
        // ⭐⭐ INVERTED 2026-09-21 -- this is site S5 of PLAN-unqualified-name-primary-only, and
        // the one a USER sees. RFSTDTC is absent from the primary AE table and present on the
        // joined
        // DM. This used to assert out.get("RFSTDTC") == "2020-01-01": the evaluator resolved the
        // bare name as a primary-absent column while the violation row printed the JOINED dataset's
        // value for it. Two different ideas of one name, in the reported output.
        // ⇒ Under the uniformity ruling an unqualified Output_Variables entry the primary lacks is
        // simply unresolved, and unresolved entries are omitted -- which is what the second half of
        // this test always asserted for NOSUCH. Both now take the same path.
        Map<String, String> out = extract(t, ctx, List.of("RFSTDTC", "NOSUCH"), 0);
        assertFalse(out.containsKey("RFSTDTC"),
                "a bare name is never read from a join, not even for the reported values");
        assertFalse(out.containsKey("NOSUCH"), "unresolved entries are omitted");
        assertEquals(0, out.size());
    }


    /**
     * The {@code Fix #18} arm: a dot-qualified name with NO joined dataset reports its own
     * identifier — but only for a per-variable ({VAR}) evaluation domain; a row-domain rule keeps
     * the pre-leaf-scope omission. Negating the domain test swaps the two, fabricating an output on
     * every row rule that joins nothing.
     */
    @Test
    void dotQualifiedWithoutJoinReportsIdentifierOnlyOnVariableDomain()
    {
        IDataTable t = MockTable.of().name("AE").col("AETERM", "x").build();
        EvaluationContext varDomain = EvaluationContext.builder().table(t)
                .evaluationDomain(net.cumba.corej.core.expr.eval.Domain.VARIABLE).build();
        assertEquals(Map.of("SUPPAE.QNAM", "SUPPAE.QNAM"),
                extract(t, varDomain, List.of("SUPPAE.QNAM"), 0));

        EvaluationContext rowDomain = EvaluationContext.builder().table(t)
                .evaluationDomain(net.cumba.corej.core.expr.eval.Domain.ROW).build();
        assertEquals(Map.of(), extract(t, rowDomain, List.of("SUPPAE.QNAM"), 0));
    }


    /**
     * Plain column projection: on the record-level projection a present cell reports its value and
     * a blank cell reports empty; a row beyond the row count is a programming error there (every
     * record-level site iterates real rows), while the non-record projection lists the column by
     * name whatever the row ({@code PLAN-finding-values-record-level-only} V1 / V8 (b) — it printed
     * {@code ""} beyond the row count until then, N20).
     */
    @Test
    void plainColumnPresentMissingAndBeyondRowCount()
    {
        IDataTable t = MockTable.of().name("AE").col("AESEV", "MILD", "").build();
        assertEquals(Map.of("AESEV", "MILD"), extract(t, ctx(t), List.of("AESEV"), 0));
        assertEquals(Map.of("AESEV", ""), extract(t, ctx(t), List.of("AESEV"), 1));
        IllegalStateException beyond = assertThrows(IllegalStateException.class,
                () -> extract(t, ctx(t), List.of("AESEV"), 2),
                "a record-level read beyond the row count is a programming error, not \"\"");
        assertTrue(beyond.getMessage().contains("name-only projection"), beyond.getMessage());
        RuleRunner.NameOnlyProjection named = RuleRunner.extractNameOnlyOutputValues(t, ctx(t),
                List.of("AESEV"), 2);
        assertEquals(Map.of(), named.values());
        assertEquals(List.of("AESEV"), named.namedColumns(),
                "the non-record projection lists the column by name, row or no row");
        assertEquals(
                List.of("AESEV"), RuleRunner
                        .extractNameOnlyOutputValues(t, ctx(t), List.of("AESEV"), 0).namedColumns(),
                "…and never reads the cell even where a row exists");
    }


    /**
     * EC-36 wildcard resolution of Output_Variables: an unqualified {@code --} entry takes the
     * VARIABLE prefix, and a dot-qualified entry splits — dataset half on the domain code, variable
     * half on the variable prefix. The AP family is where the two differ (APMH holds MHTERM), so a
     * mutant collapsing the split names a different dataset or column than the Check actually read.
     */
    @Test
    void wildcardOutputVariablesSplitDatasetAndVariablePrefixes()
    {
        IDataTable t = MockTable.of().name("APMH").col("MHTERM", "v").build();
        JoinLookup supp = new JoinLookup()
        {

            @Override
            public IDataValue lookupValue(IDataTable primaryTable, long row, String col,
                    boolean numericExpected)
            {
                return TextJoinLookups.cell("QVAL".equals(col) ? "joined" : null);
            }


            @Override
            public String getDatasetName()
            {
                return "SQAPMH";
            }
        };
        // ⚑ SQAPMH, not SUPPAPMH, since PLAN-split-supp-resolution D10: the dataset half SUPP--
        // is the IG's supplemental family of the domain code (SDTMIG-AP)
        EvaluationContext ctx = EvaluationContext.builder().table(t).variableWildcardPrefix("MH")
                .domainPrefix("APMH").mergedView(ExecCalls.joinsView(Map.of("SQAPMH", supp)))
                .build();

        Map<String, String> out = extract(t, ctx, List.of("--TERM", "SUPP--.QVAL"), 0);
        assertEquals("v", out.get("MHTERM"), "unqualified -- takes the variable prefix");
        assertEquals("joined", out.get("SQAPMH.QVAL"),
                "the dataset half of a dotted entry takes the domain code's supplemental family");
        assertEquals(2, out.size());
    }

    // -----------------------------------------------------------------------
    // readRowIdentity — column-index-zero boundaries
    // -----------------------------------------------------------------------


    /**
     * The identity columns are honoured at column index 0. All three index comparisons are
     * boundary-sensitive ({@code < 0} / {@code >= 0}); a mutant turns a first-column AESEQ or a
     * first-column USUBJID into "absent" and strips the identity off every finding of that dataset.
     */
    @Test
    void identityColumnsAtIndexZeroAreRead()
    {
        IDataTable seqFirst = MockTable.of().name("AE").col("AESEQ", "7").col("USUBJID", "S1")
                .build();
        RuleRunner.RowIdentity ri = RuleRunner.readRowIdentity(seqFirst, "AE", 0);
        assertEquals("S1", ri.usubjid());
        assertEquals("7", ri.seq(), "AESEQ at column 0 must be read, not re-probed as ASEQ");

        IDataTable seqOnlyFirst = MockTable.of().name("TS").col("TSSEQ", "3").col("TSPARMCD", "X")
                .build();
        RuleRunner.RowIdentity seqOnly = RuleRunner.readRowIdentity(seqOnlyFirst, "TS", 0);
        assertNull(seqOnly.usubjid());
        assertEquals("3", seqOnly.seq(), "a seq column at index 0 alone is still an identity");
    }

    // -----------------------------------------------------------------------
    // the merged view's joins — result keying
    // -----------------------------------------------------------------------


    /**
     * A wildcard Match_Datasets name is registered under its RESOLVED name (SUPP-- on an AE primary
     * → SUPPAE) so the Check's dotted reads find it; a keyless entry builds nothing. (Until W6 of
     * {@code PLAN-merged-evaluation-table} this asked the retired {@code buildJoinedDatasets}; the
     * keying is the merged view's now.)
     */
    @Test
    void joinedDatasetsAreKeyedByResolvedWildcardName()
    {
        IDataTable ae = MockTable.of().name("AE").col("USUBJID", "S1").build();
        IDataTable suppae = MockTable.of().name("SUPPAE").col("USUBJID", "S1").col("QVAL", "yes")
                .build();
        MatchDataset md = new MatchDataset();
        md.setName("SUPP--");
        md.setKeys(List.of("USUBJID"));

        Map<String, JoinLookup> joins = joinsOf(List.of(md), ae,
                name -> "SUPPAE".equals(name) ? suppae : null);
        assertEquals(List.of("SUPPAE"), List.copyOf(joins.keySet()),
                "wildcard names register under the resolved dataset name");
        assertEquals("yes",
                joins.get("SUPPAE").lookupValue(ae, 0, "QVAL", false).getValueAsString());

        MatchDataset nonWildcard = new MatchDataset();
        nonWildcard.setName("SUPPAE");
        nonWildcard.setKeys(List.of("USUBJID"));
        Map<String, JoinLookup> plain = joinsOf(List.of(nonWildcard), ae,
                name -> "SUPPAE".equals(name) ? suppae : null);
        assertEquals(List.of("SUPPAE"), List.copyOf(plain.keySet()));

        MatchDataset keyless = new MatchDataset();
        keyless.setName("SUPPAE");
        Map<String, JoinLookup> none = joinsOf(List.of(keyless), ae,
                name -> "SUPPAE".equals(name) ? suppae : null);
        assertTrue(none.isEmpty(), "a keyless Match_Dataset has no usable join");
    }


    /** The joins of the merged view over {@code primary} — empty when nothing is merged. */
    private static Map<String, JoinLookup> joinsOf(List<MatchDataset> entries, IDataTable primary,
            DatasetResolver resolver)
    {
        MergedEvaluation.Built built = ExecCalls.expand(primary, entries, resolver, null);
        return built == null ? Map.of() : built.lookups();
    }

    // -----------------------------------------------------------------------
    // collectCheckLeafColumns — any / not recursion
    // -----------------------------------------------------------------------


    /**
     * The Output_Variables inference must descend {@code any} and {@code not} branches, not just
     * {@code all} — a rule with no authored Output_Variables whose Check is a disjunction would
     * otherwise report findings with NO values at all.
     */
    @Test
    void inferenceDescendsAnyAndNotBranches()
    {
        var anyCheck = new net.cumba.corej.core.model.CheckConditionAny(
                List.of(expr("not empty(AESEV)")));
        var meta = MockTable.of().name("AE").col("AESEV", "x").build().getMetaData();
        assertEquals(List.of("AESEV"),
                List.copyOf(RuleRunner.collectCheckLeafColumns(anyCheck, meta)));

        var notCheck = new net.cumba.corej.core.model.CheckConditionNot(expr("not empty(AESEV)"));
        assertEquals(List.of("AESEV"),
                List.copyOf(RuleRunner.collectCheckLeafColumns(notCheck, meta)));
    }


    /**
     * CJ-2 W3: the record-level projection reads a real row at every value channel — a per-row
     * binding, a joined column and a SUPP-delivered qualifier each refuse a row beyond the table as
     * the programming error it is (PLAN-finding-values-record-level-only V1: a finding with no row
     * takes the name-only projection), never reading a value for a record that is not there. Each
     * channel answers at row 0 (the control).
     */
    @Test
    void everyRecordLevelValueChannelRefusesARowBeyondTheTable()
    {
        IDataTable t = MockTable.of().name("AE").col("AETERM", "x").build();
        EvaluationContext perRow = EvaluationContext.builder().table(t)
                .variables(Map.of("$b", net.cumba.corej.core.expr.eval.ConstVector.of("v")))
                .build();
        EvaluationContext joined = EvaluationContext.builder().table(t)
                .mergedView(
                        ExecCalls.joinsView(Map.of("DM", lookupReturning("ARM", "PLACEBO", true))))
                .build();
        assertEquals(Map.of("$b", "v"), extract(t, perRow, List.of("$b"), 0));
        assertEquals(Map.of("DM.ARM", "PLACEBO"), extract(t, joined, List.of("DM.ARM"), 0));
        assertBeyondTheTable("$b", () -> extract(t, perRow, List.of("$b"), 1));
        assertBeyondTheTable("DM.ARM", () -> extract(t, joined, List.of("DM.ARM"), 1));

        IDataTable ae = RealTables.of("AE").str("USUBJID", "S1").lng("AESEQ", 1L).build();
        IDataTable supp = RealTables.of("SUPPAE").str("USUBJID", "S1").str("RDOMAIN", "AE")
                .str("IDVAR", "AESEQ").str("IDVARVAL", "1").str("QNAM", "AETRTEM").str("QVAL", "Y")
                .build();
        DatasetResolver resolver = d -> "SUPPAE".equals(d) ? supp : null;
        MergedEvaluation.Built view = MergedEvaluation.build(new net.cumba.corej.core.model.Rule(),
                ae, ae, resolver, null, "R", "AE");
        assertTrue(view != null, "SUPPAE is merged");
        EvaluationContext qualified = EvaluationContext.builder().table(view.table())
                .datasetResolver(resolver).mergedView(view).build();
        assertEquals(Map.of("AETRTEM", "Y"),
                extract(view.table(), qualified, List.of("AETRTEM"), 0));
        assertBeyondTheTable("AETRTEM",
                () -> extract(view.table(), qualified, List.of("AETRTEM"), 1));
    }


    private static void assertBeyondTheTable(String varName,
            org.junit.jupiter.api.function.Executable projection)
    {
        IllegalStateException refused = assertThrows(IllegalStateException.class, projection,
                varName);
        assertEquals("record-level projection of " + varName + " at row 1 of a 1-row table — a"
                + " finding with no row takes the name-only projection"
                + " (PLAN-finding-values-record-level-only V1)", refused.getMessage());
    }
}
