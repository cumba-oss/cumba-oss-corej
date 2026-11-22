package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.cumba.corej.core.KeyedJoinFixtures;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.impl.databuffer.DataBufferFactory;
import net.cumba.datatable.impl.databuffer.IDataBufferNumeric;
import net.cumba.datatable.impl.view.DataTableViewBuffer;
import net.cumba.datatable.impl.view.ViewDataTable;
import net.cumba.datatable.merge.KeyColumn;
import net.cumba.datatable.merge.MergeKind;
import net.cumba.datatable.merge.MergeStandard;
import net.cumba.datatable.report.FindingMerge;
import net.cumba.datatable.report.FindingMergePart;
import net.cumba.datatable.report.FindingMergePart.Selection;
import net.cumba.datatable.report.PartnerRowSlab;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-feature-finding-merge-function-partners} P2 (T4–T7b): a rule that reads its partner
 * through a keyed cross-dataset function records that partner as a part of the finding's merge
 * ({@link FunctionPartners}) — the dataset, the call's keys, what it selects — and, for a call that
 * selects one row per key, the partner's real row on each record-level occurrence.
 *
 * <p>
 * Every expected partner row is the partner's <b>record</b> (its real row), stated by hand from the
 * fixture; the partner tables keep their rows in another order than the primary's, so the primary's
 * row, a position or an off-by-one all read differently.
 * </p>
 */
class FunctionPartnersTest
{

    private static Rule load(String aBody)
    {
        String json = "{\"rules\":{\"X-1\":{\"Core\":{\"Id\":\"X-1\"},\"Sensitivity\":\"Record\","
                + aBody + "}}}";
        try
        {
            Rule rule = RulePackageLoader.loadFromString(KeyedJoinFixtures.declared(json))
                    .getRules().get("X-1");
            assertNotNull(rule);
            assertNull(rule.getLoadError(), "fixture must load: " + rule.getLoadError());
            return rule;
        }
        catch (Exception e)
        {
            throw new IllegalArgumentException("bad test fixture: " + json, e);
        }
    }


    /** {@code "Bindings": [...]} from name / expression pairs (quotes in them escaped). */
    private static String bindings(String... aNameExpression)
    {
        StringBuilder sb = new StringBuilder("\"Bindings\":[");
        for (int i = 0; i < aNameExpression.length; i += 2)
        {
            sb.append(i == 0 ? "" : ",").append("{\"name\":\"").append(aNameExpression[i])
                    .append("\",\"expression\":\"")
                    .append(aNameExpression[i + 1].replace("\"", "\\\"")).append("\"}");
        }
        return sb.append("]").toString();
    }


    private static String check(String aExpression)
    {
        return "\"Check\":{\"expression\":\"" + aExpression.replace("\"", "\\\"") + "\"}";
    }


    private static String outcome(String... aOutputs)
    {
        StringBuilder sb = new StringBuilder(
                "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[");
        for (int i = 0; i < aOutputs.length; i++)
        {
            sb.append(i == 0 ? "" : ",").append('"').append(aOutputs[i]).append('"');
        }
        return sb.append("]}").toString();
    }


    /** CM: subjects 01, 02, 04 — the last has no DM record. */
    private static IDataTable cm()
    {
        return RealTables.of("CM").str("STUDYID", "S1", "S1", "S1").str("DOMAIN", "CM", "CM", "CM")
                .str("USUBJID", "01", "02", "04").lng("CMSEQ", 1L, 1L, 1L)
                .str("CMTRT", "A", "B", "C").build();
    }


    /** DM in another order than CM's subjects: 03, 02, 01 — the records 0, 1, 2. */
    private static IDataTable dm()
    {
        return RealTables.of("DM").str("STUDYID", "S1", "S1", "S1").str("DOMAIN", "DM", "DM", "DM")
                .str("USUBJID", "03", "02", "01").str("COUNTRY", "C3", "C2", "C1")
                .str("RPATHCD", "P3", "P1", "P1").build();
    }


    /** {@code aBase}'s rows in reverse order: a sorted view, whose position is not its record. */
    private static IDataTable reversed(IDataTable aBase)
    {
        int n = Math.toIntExact(aBase.getRowCount());
        IDataBufferNumeric map = DataBufferFactory.get().createForRange(0, Math.max(0, n - 1L));
        map.setExpectedSize(n);
        for (int i = n - 1; i >= 0; i--)
        {
            map.addValue(i);
        }
        return new ViewDataTable(aBase, new DataTableViewBuffer(map), null);
    }


    private static RuleExecutionResult run(Rule aRule, IDataTable aPrimary, String aPrefix,
            IDataTable... aOthers)
    {
        IDataTable[] all = new IDataTable[aOthers.length + 1];
        all[0] = aPrimary;
        System.arraycopy(aOthers, 0, all, 1, aOthers.length);
        RuleExecutionResult result = RuleRunnerCalls.execute(aRule, aPrimary,
                RealTables.inventoryOf(all), aPrefix);
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), String.valueOf(result));
        return result;
    }


    /** Each violation as {@code primary row -> partner row of every part}, in list order. */
    private static List<String> occurrences(RuleExecutionResult aResult)
    {
        ViolationPartners partners = aResult.getPartnerRows();
        assertNotNull(partners, "a record-level finding records its partner rows");
        assertEquals(aResult.getViolations().size(), partners.size(),
                "one entry per materialised violation");
        FindingMerge merge = Objects.requireNonNull(aResult.getMerge(), "the partner rows ride it");
        assertEquals(merge.partCount(), partners.partCount(), "one entry per part of the merge");
        List<String> out = new ArrayList<>();
        for (int i = 0; i < partners.size(); i++)
        {
            StringBuilder sb = new StringBuilder().append(aResult.getViolations().get(i).getRow())
                    .append("->");
            for (int p = 0; p < partners.partCount(); p++)
            {
                sb.append(p == 0 ? "" : ",").append(partners.rowAt(i, p));
            }
            assertTrue(partners.isRecorded(i), "violation " + i + " is a record-level occurrence");
            out.add(sb.toString());
        }
        return out;
    }

    private static final String COUNTRY = "read_value(COUNTRY, domain=DM, group=[USUBJID], "
            + "mode=\"FIRST\")";

    // ------------------------------------------------------------------------------ T4

    @Test
    @DisplayName("T4: a keyed read_value is a RECORD part read_value:DM; each finding records the "
            + "subject's DM record")
    void aKeyedReadValueRecordsTheSubjectsRecord()
    {
        Rule rule = load(bindings("$country", COUNTRY) + "," + check("not empty($country)") + ","
                + outcome("USUBJID", "$country"));
        RuleExecutionResult result = run(rule, cm(), "CM", dm());

        FindingMergePart part = FindingMergePart.function("read_value", "read_value:DM", "DM", "DM",
                List.of("DM"), List.of(KeyColumn.of("USUBJID")), Selection.RECORD, false, "COUNTRY",
                List.of("$country"), true);
        assertEquals(
                FindingMerge.builder().stage(List.of(part)).standard(MergeStandard.UNKNOWN)
                        .primaryDomain("CM").build(),
                result.getMerge(),
                "no Match_Datasets: the merge is the function stage alone (FP-D7)");
        assertEquals(MergeKind.KEYED, part.getKind(), "a keyed part (FP-D2)");
        // CM's subjects 01 and 02 have DM records 2 and 1; 04 has none, so its row does not fire
        assertEquals(List.of("0->2", "1->1"), occurrences(result));
    }


    @Test
    @DisplayName("T4: the recorded row is the partner's RECORD, not its position in a sorted view")
    void theRecordedRowIsTheRealRow()
    {
        Rule rule = load(bindings("$country", COUNTRY) + "," + check("not empty($country)") + ","
                + outcome("USUBJID", "$country"));
        IDataTable sorted = reversed(dm());
        assertEquals("01", String.valueOf(
                sorted.getDataValue(0, sorted.getMetaData().getColumnIndex("USUBJID")).getValue()),
                "the view's first row is DM's last record");
        RuleExecutionResult result = run(rule, cm(), "CM", sorted);
        assertEquals(List.of("0->2", "1->1"), occurrences(result),
                "subject 01 sits at view position 0 and is DM record 2");
    }


    @Test
    @DisplayName("T4: a two-level rule records one merge across its levels")
    void aTwoLevelRuleRecordsOneMerge()
    {
        Rule rule = load(bindings("$country", COUNTRY) + ",\"Check\":{"
                + "\"ERROR\":{\"expression\":\"not empty($country) and USUBJID == \\\"02\\\"\","
                + "\"Message\":\"e\"},"
                + "\"WARNING\":{\"expression\":\"not empty($country)\",\"Message\":\"w\"}},"
                + outcome("USUBJID", "$country"));
        RuleExecutionResult result = run(rule, cm(), "CM", dm());
        assertNotNull(result.getMerge());
        assertTrue(result.getMerge().hasFunctionPart());
        List<String> occurrences = occurrences(result);
        assertEquals(2, occurrences.size(), "row 1 at ERROR, row 0 at WARNING: " + occurrences);
        assertTrue(occurrences.containsAll(List.of("0->2", "1->1")), String.valueOf(occurrences));
    }


    @Test
    @DisplayName("a site whose dataset is absent is not reached: no part, and its slab column is "
            + "dropped from the partner rows")
    void anUnreachedSiteIsDropped()
    {
        Rule rule = load(
                bindings("$qs", "read_value(QSORRES, domain=QS, group=[USUBJID], mode=\"FIRST\")",
                        "$country", COUNTRY) + "," + check("not empty($country)") + ","
                        + outcome("USUBJID", "$country"));
        assertEquals(2, FunctionPartners.sitesOf(rule).size(), "two sites, QS first");
        RuleExecutionResult result = run(rule, cm(), "CM", dm());
        assertEquals(
                List.of("read_value:DM"), Objects.requireNonNull(result.getMerge()).getParts()
                        .stream().map(FindingMergePart::getQualifier).toList(),
                "the absent QS names none");
        assertEquals(List.of("0->2", "1->1"), occurrences(result),
                "one entry per kept part: the QS column is gone");
    }

    // ------------------------------------------------------------------------------ T5


    /** EX: 01 has a single latest start (row 2) and a single top dose (row 0); 02 ties on both. */
    private static IDataTable ex()
    {
        return RealTables.of("EX").str("STUDYID", "S1", "S1", "S1", "S1", "S1")
                .str("DOMAIN", "EX", "EX", "EX", "EX", "EX")
                .str("USUBJID", "01", "02", "01", "02", "03")
                .str("EXSTDTC", "2020-01-02", "2020-02-01", "2020-01-05", "2020-02-01",
                        "2020-03-01")
                .str("EXENDTC", "2020-01-03", "2020-02-02", "2020-01-04", "2020-02-03",
                        "2020-03-02")
                .lng("EXDOSE", 9L, 3L, 7L, 3L, 1L).build();
    }


    /** DM as the primary: subjects 01, 02, 03 in order. */
    private static IDataTable dmPrimary()
    {
        return RealTables.of("DM").str("STUDYID", "S1", "S1", "S1").str("DOMAIN", "DM", "DM", "DM")
                .str("USUBJID", "01", "02", "03").build();
    }


    @Test
    @DisplayName("T5: an extreme records its single row and NONE for a tie; a second call of a "
            + "function on one dataset is numbered #2 (FP-D3, FP-D4)")
    void extremesRecordTheirSingleRowAndNoneForATie()
    {
        Rule rule = load(bindings("$last", "max_date(EXSTDTC, domain=EX, group=[USUBJID])", "$top",
                "max(EXDOSE, domain=EX, group=[USUBJID])", "$end",
                "max_date(EXENDTC, domain=EX, group=[USUBJID])") + ","
                + check("not empty($last) and not empty($top) and not empty($end)") + ","
                + outcome("USUBJID", "$last"));
        RuleExecutionResult result = run(rule, dmPrimary(), "DM", ex());

        FindingMerge merge = Objects.requireNonNull(result.getMerge());
        assertEquals(1, merge.getStages().size(), "one function stage");
        List<FindingMergePart> parts = merge.getParts();
        assertEquals(List.of("max_date:EX", "max:EX", "max_date:EX#2"),
                parts.stream().map(FindingMergePart::getQualifier).toList());
        assertEquals(List.of("EXSTDTC", "EXDOSE", "EXENDTC"),
                parts.stream().map(FindingMergePart::getTarget).toList());
        assertEquals(List.of(List.of("$last"), List.of("$top"), List.of("$end")),
                parts.stream().map(FindingMergePart::getVia).toList());
        assertTrue(parts.stream().allMatch(p -> p.getSelects() == Selection.RECORD
                && p.isPartnerRecorded() && !p.isFiltered()), String.valueOf(parts));
        // 01: latest start row 2, top dose row 0, latest end row 2; 02: both starts and both doses
        // tie (NONE), its latest end is row 3; 03: its one row 4 everywhere
        assertEquals(List.of("0->2,0,2", "1->-1,-1,3", "2->4,4,4"), occurrences(result));
    }


    @Test
    @DisplayName("RV-P24a L4: read_value MIN / MAX records NONE on a tie, as the extremes do; "
            + "FIRST records its row; the answers are unchanged")
    void readValueExtremeModesRecordNoneForATie()
    {
        Rule rule = load(
                bindings("$top", "read_value(EXDOSE, domain=EX, group=[USUBJID], mode=\"MAX\")",
                        "$low", "read_value(EXDOSE, domain=EX, group=[USUBJID], mode=\"MIN\")",
                        "$first", "read_value(EXDOSE, domain=EX, group=[USUBJID], mode=\"FIRST\")")
                        + "," + check("not empty($top) and not empty($low) and not empty($first)")
                        + "," + outcome("USUBJID", "$top", "$low", "$first"));
        RuleExecutionResult result = run(rule, dmPrimary(), "DM", ex());

        assertEquals(List.of("read_value:EX", "read_value:EX#2", "read_value:EX#3"),
                Objects.requireNonNull(result.getMerge()).getParts().stream()
                        .map(FindingMergePart::getQualifier).toList());
        // 01: top dose row 0, lowest row 2, first row 0; 02: its two doses tie at 3 (NONE for
        // MAX and MIN), its first row is 1; 03: its one row 4 everywhere
        assertEquals(List.of("0->0,2,0", "1->-1,-1,1", "2->4,4,4"), occurrences(result));
        // the answer of a tie is unchanged: the first of the tied rows' cell
        IDataTable dm = dmPrimary();
        Vector top = vector("read_value(EXDOSE, domain=EX, group=[USUBJID], mode=\"MAX\")",
                EvaluationContext.builder().table(dm)
                        .datasetResolver(RealTables.inventoryOf(dm, ex())).domainPrefix("DM")
                        .build());
        assertEquals(List.of("9", "3", "1"), values(top, 3));
    }


    @Test
    @DisplayName("RV-P24a L2: a function part carries its call's keep_missings into the replay")
    void aFunctionPartCarriesTheCallsKeepMissings()
    {
        Rule dropping = load(bindings("$country",
                "read_value(COUNTRY, domain=DM, group=[USUBJID], mode=\"FIRST\", "
                        + "keep_missings=false)",
                "$n", "record_count(domain=DM, group=[USUBJID], keep_missings=false)") + ","
                + check("not empty($country) and $n > 0") + "," + outcome("USUBJID", "$country"));
        List<FindingMergePart> parts = Objects
                .requireNonNull(run(dropping, cm(), "CM", dm()).getMerge()).getParts();
        assertEquals(List.of("read_value:DM", "record_count:DM"),
                parts.stream().map(FindingMergePart::getQualifier).toList());
        assertTrue(parts.stream().noneMatch(FindingMergePart::isKeepMissings),
                "keep_missings=false on both calls: " + parts);
        assertTrue(parts.stream().allMatch(FindingMergePart::isTypeChecked),
                "a keyed call refuses a numeric / character key pair, so its replay does");

        Rule keeping = load(bindings("$country", COUNTRY) + "," + check("not empty($country)") + ","
                + outcome("USUBJID", "$country"));
        assertTrue(Objects.requireNonNull(run(keeping, cm(), "CM", dm()).getMerge()).getParts()
                .get(0).isKeepMissings(), "the call's default keeps blank keys");
    }


    @Test
    @DisplayName("RV-P24a L5: an unreferenced binding is evaluated and records its row; a site "
            + "whose key was decided but whose grouping never ran is listed as not recorded")
    void aReachedSiteThatNeverRanClaimsNoRow()
    {
        // the loader accepts a binding no expression reads, and the engine evaluates it: its
        // site records the row it read (CM row 1 is subject 02, DM record 1)
        Rule unreferenced = load(bindings("$country", COUNTRY) + "," + check("CMTRT == \"B\"") + ","
                + outcome("USUBJID"));
        RuleExecutionResult result = run(unreferenced, cm(), "CM", dm());
        assertTrue(Objects.requireNonNull(result.getMerge()).getParts().get(0).isPartnerRecorded());
        assertEquals(List.of("1->1"), occurrences(result));

        // a key decided on the execution's rows (the prepass's step) with no grouping after it,
        // as when the binding's value is served without evaluating the call
        IDataTable cm = cm();
        IDataTable dm = dm();
        FunctionPartners.Execution partners = FunctionPartners.forExecution(unreferenced, cm,
                () -> null, MergeStandard.UNKNOWN, "CM");
        assertNotNull(partners);
        EvaluationContext ctx = EvaluationContext.builder().table(cm)
                .datasetResolver(RealTables.inventoryOf(cm, dm)).domainPrefix("CM")
                .functionPartners(partners).build();
        GroupedAggregate.decidedSidedKey(ctx, ReadValue.NAME, dm, List.of("USUBJID"),
                partners.sites().get(0).canonical(), _ ->
                {
                });
        assertTrue(partners.isReached(0), "the site's key was decided");
        assertEquals(0, partners.recordingsHandedIn(), "and its grouping never ran");
        FindingMergePart part = Objects.requireNonNull(partners.merge()).getParts().get(0);
        assertEquals("read_value:DM", part.getQualifier(), "the part is still the merge's");
        assertFalse(part.isPartnerRecorded(), "it read no row, so it claims none");
        assertNull(partners.compact(new ViolationPartners(1, new int[]
        {
                PartnerRowSlab.NONE
        })), "no kept part records a row: no partner rows");
    }

    // ------------------------------------------------------------------------------ T5b


    @Test
    @DisplayName("T5b: a read of a split domain (a union) names its members and records no row")
    void aSplitDomainRecordsNoRow()
    {
        IDataTable qs1 = RealTables.of("qs1").str("STUDYID", "S1").str("DOMAIN", "QS")
                .str("USUBJID", "02").str("QSORRES", "b").build();
        IDataTable qs2 = RealTables.of("qs2").str("STUDYID", "S1").str("DOMAIN", "QS")
                .str("USUBJID", "01").str("QSORRES", "a").build();
        Rule rule = load(
                bindings("$r", "read_value(QSORRES, domain=QS, group=[USUBJID], mode=\"FIRST\")")
                        + "," + check("not empty($r)") + "," + outcome("USUBJID", "$r"));
        RuleExecutionResult result = run(rule, dmPrimary(), "DM", qs1, qs2);

        FindingMergePart part = Objects.requireNonNull(result.getMerge()).getParts().get(0);
        assertEquals("read_value:QS", part.getQualifier());
        assertEquals(List.of("qs1", "qs2"), part.getMembers(), "every member of the union");
        assertFalse(part.isPartnerRecorded(), "a union position is no member record (FP-D4)");
        assertEquals(2, result.getViolations().size(), "01 and 02 fire");
        assertNull(result.getPartnerRows(),
                "no part records a row: no partner rows, as for a union view (FMV-D16)");

        // the allocation gate: the union site is reached, but its grouping builds no recording
        IDataTable dm = dmPrimary();
        FunctionPartners.Execution partners = FunctionPartners.forExecution(rule, dm, () -> null,
                MergeStandard.UNKNOWN, "DM");
        assertNotNull(partners);
        vector("read_value(QSORRES, domain=QS, group=[USUBJID], mode=\"FIRST\")",
                EvaluationContext.builder().table(dm)
                        .datasetResolver(RealTables.inventoryOf(dm, qs1, qs2)).domainPrefix("DM")
                        .functionPartners(partners).build());
        assertTrue(partners.isReached(0), "the union read's key was decided");
        assertEquals(0, partners.recordingsHandedIn(), "and nothing was recorded for it");
    }

    // ------------------------------------------------------------------------------ T6


    /** XS: two records of subjects 01 and 02, at stages S1 and S9. */
    private static IDataTable xs()
    {
        return RealTables.of("XS").str("STUDYID", "S1", "S1").str("DOMAIN", "XS", "XS")
                .str("USUBJID", "01", "02").lng("XSSEQ", 1L, 1L).str("RSTGCD", "S1", "S9").build();
    }


    /** TP: path P1's stages S1 and S2. */
    private static IDataTable tp()
    {
        return RealTables.of("TP").str("STUDYID", "S1", "S1").str("DOMAIN", "TP", "TP")
                .str("RPATHCD", "P1", "P1").str("RSTGCD", "S1", "S2").build();
    }


    @Test
    @DisplayName("T6: Match_Datasets DM + record_count(domain=TP, group=[DM.RPATHCD, RSTGCD]): "
            + "stage 1 the DM part, stage 2 the TP group part, no row recorded for it")
    void aGroupPartOnAMergedKeyIsALaterStage()
    {
        Rule rule = load(
                "\"Match_Datasets\":[{\"Name\":\"DM\",\"Keys\":[\"STUDYID\",\"USUBJID\"]}],"
                        + bindings("$n", "record_count(domain=TP, group=[DM.RPATHCD, RSTGCD])")
                        + "," + check("$n < 5") + "," + outcome("USUBJID", "$n"));
        RuleExecutionResult result = run(rule, xs(), "XS", dm(), tp());

        FindingMerge merge = Objects.requireNonNull(result.getMerge());
        assertEquals(2, merge.getStages().size(), "the Match_Datasets stage, then the function's");
        assertEquals(List.of("DM"),
                merge.getStages().get(0).stream().map(FindingMergePart::getQualifier).toList());
        assertFalse(merge.getStages().get(0).get(0).isFunctionPart());
        FindingMergePart group = FindingMergePart.function("record_count", "record_count:TP", "TP",
                "TP", List.of("TP"),
                List.of(KeyColumn.sided("DM.RPATHCD", "RPATHCD"), KeyColumn.of("RSTGCD")),
                Selection.GROUP, false, null, List.of("$n"), false);
        assertEquals(List.of(group), merge.getStages().get(1));
        // XS 01 -> DM record 2 (subject 01), XS 02 -> DM record 1; the group part records none
        assertEquals(List.of("0->2,-1", "1->1,-1"), occurrences(result));
    }

    // ------------------------------------------------------------------------------ T7


    @Test
    @DisplayName("T7: an unkeyed dataset read and a rule with no domain= call carry no merge")
    void unkeyedReadsCarryNoMerge()
    {
        Rule unkeyed = load(bindings("$ids", "distinct(USUBJID, domain=DM)") + ","
                + check("USUBJID not in $ids") + "," + outcome("USUBJID"));
        assertEquals(List.of(), FunctionPartners.sitesOf(unkeyed), "no key, no partner (FP-G1)");
        RuleExecutionResult result = run(unkeyed, cm(), "CM", dm());
        assertEquals(1, result.getViolations().size(), "04 has no DM record");
        assertNull(result.getMerge());
        assertNull(result.getPartnerRows());

        // beside a keyed call (so the rule is walked at all), the unkeyed read is still no site
        Rule mixed = load(bindings("$ids", "distinct(USUBJID, domain=DM)", "$country", COUNTRY)
                + "," + check("USUBJID in $ids and not empty($country)") + ","
                + outcome("USUBJID"));
        assertEquals(List.of("read_value"), FunctionPartners.sitesOf(mixed).stream()
                .map(FunctionPartners.Site::function).toList(), "only the keyed call");
        assertEquals(List.of("read_value:DM"),
                Objects.requireNonNull(run(mixed, cm(), "CM", dm()).getMerge()).getParts().stream()
                        .map(FindingMergePart::getQualifier).toList());

        Rule plain = load(check("CMTRT == \"B\"") + "," + outcome("USUBJID"));
        assertEquals(List.of(), FunctionPartners.sitesOf(plain));
        RuleExecutionResult none = run(plain, cm(), "CM");
        assertEquals(1, none.getViolations().size());
        assertNull(none.getMerge());
        assertNull(none.getPartnerRows());
    }


    @Test
    @DisplayName("FP-G6: a keyed call inside another grouped call's argument is no site; the outer "
            + "one is, with no target column")
    void aNestedCallIsNoSite()
    {
        Rule rule = load(bindings("$first",
                "min_date(min_date(EXSTDTC, domain=EX, group=[POOLID]), domain=POOLDEF, "
                        + "group=[USUBJID])")
                + "," + check("not empty($first)") + "," + outcome("USUBJID"));
        List<FunctionPartners.Site> sites = FunctionPartners.sitesOf(rule);
        assertEquals(1, sites.size(), String.valueOf(sites));
        FunctionPartners.Site outer = sites.get(0);
        assertEquals("min_date", outer.function());
        assertEquals("POOLDEF", outer.dataset());
        assertNull(outer.target(), "a computed target names no column");
        assertEquals(List.of("$first"), outer.via());
    }

    // ------------------------------------------------------------------------------ T7b


    private static Vector vector(String aCall, EvaluationContext aCtx)
    {
        Vector v = ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse(aCall), aCtx);
        assertNotNull(v);
        return v;
    }


    private static List<Object> values(Vector aVector, int aRows)
    {
        List<Object> out = new ArrayList<>();
        for (int r = 0; r < aRows; r++)
        {
            out.add(String.valueOf(aVector.value(r).cell().getValue()));
        }
        return out;
    }


    @Test
    @DisplayName("T7b: only a reached RECORD site builds a recording, sized to its blocks; no call's "
            + "answer changes")
    void onlyARecordSiteAllocates()
    {
        String group = "record_count(domain=DM, group=[USUBJID])";
        String own = "max(CMSEQ, group=[USUBJID])";
        String other = "max_date(EXSTDTC, domain=EX, group=[USUBJID])";
        Rule rule = load(bindings("$country", COUNTRY, "$n", group, "$m", own) + ","
                + check("not empty($country) and $n >= 0 and $m >= 0") + "," + outcome("USUBJID"));
        IDataTable cm = cm();
        DatasetResolver resolver = RealTables.inventoryOf(cm, dm(), ex());
        FunctionPartners.Execution partners = FunctionPartners.forExecution(rule, cm, () -> null,
                MergeStandard.UNKNOWN, "CM");
        assertNotNull(partners);
        assertEquals(List.of("read_value", "record_count"),
                partners.sites().stream().map(FunctionPartners.Site::function).toList(),
                "the no-domain max is no site");
        EvaluationContext recording = EvaluationContext.builder().table(cm)
                .datasetResolver(resolver).domainPrefix("CM").functionPartners(partners).build();
        EvaluationContext plain = EvaluationContext.builder().table(cm).datasetResolver(resolver)
                .domainPrefix("CM").build();
        for (String call : List.of(COUNTRY, group, own, other))
        {
            assertEquals(values(vector(call, plain), 3), values(vector(call, recording), 3),
                    "the answer of " + call + " is the same with partners recorded");
        }
        assertEquals(1, partners.recordingsHandedIn(),
                "one recording: the read_value site's — none for the group read, the no-domain "
                        + "max or a keyed call that is no site of the rule");
        FunctionPartners.Recording record = partners.recordingOf(0);
        assertNotNull(record);
        assertEquals(3, record.rows().size(), "one entry per DM subject block");
        assertTrue(partners.isReached(1), "the group read's key was decided");
        assertNull(partners.recordingOf(1), "a group read keeps no rows (FP-D4)");
        assertEquals(2, record.rowOf(cm, 0), "CM row 0 is subject 01, DM record 2");
        assertEquals(PartnerRowSlab.NONE, record.rowOf(cm, 2), "subject 04 has no DM record");
    }
}
