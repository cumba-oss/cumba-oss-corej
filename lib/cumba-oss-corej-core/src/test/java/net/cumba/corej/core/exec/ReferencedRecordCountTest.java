package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RulePackage;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.values.GroupKeyPolicy;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code referenced_record_count(dataset, value, key_variable=, keys=[…])} (runbook W1b VA,
 * {@code PLAN-engine-gap-value-addressed} V1, Q3 / Q4 / Q9): per row, how many records of the
 * dataset the row's {@code dataset} value names carry the row's {@code value} in the column
 * {@code key_variable} names and this row's {@code keys} — every matching record counts (the merged
 * evaluation table's {@code n:m}, never first-wins), a split family sums its members, an absent
 * dataset and a blank pointer answer missing (Q4), an absent pointer column answers 0, the pointer
 * compares as a join token (a numeric target column canonicalises the text,
 * {@code NumericKeyText}), {@code key_variable} is the row's own column name or a candidate list
 * resolved against the <b>target</b> ({@code ["--SEQ", "ASEQ"]}, Q3), and {@code keys=} splices a
 * bound name list exactly as the written one.
 */
class ReferencedRecordCountTest
{

    private static final String CALL = "referenced_record_count(RDOMAIN, IDVARVAL,"
            + " key_variable=IDVAR, keys=[USUBJID])";

    /** A WithInventory resolver keyed by member name, answering a domain's members by DOMAIN. */
    static final class Inventory implements DatasetResolver.WithInventory
    {

        private final Map<String, IDataTable> byName = new LinkedHashMap<>();

        Inventory(IDataTable... tables)
        {
            for (IDataTable t : tables)
            {
                byName.put(t.getMetaData().getName().toUpperCase(Locale.ROOT), t);
            }
        }


        @Override
        public @Nullable IDataTable resolve(String name)
        {
            return name == null ? null : byName.get(name.toUpperCase(Locale.ROOT));
        }


        @Override
        public Set<String> availableDatasets()
        {
            return byName.keySet();
        }
    }

    private static Rule load(String bindings, String check, String outputVariable)
    {
        try
        {
            RulePackage pkg = RulePackageLoader.loadFromString(
                    "{\"rules\":{\"X-1\":{" + "\"Core\":{\"Id\":\"X-1\"}," + "\"Bindings\":["
                            + bindings + "]," + "\"Check\":{\"expression\":\"" + check + "\"},"
                            + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\""
                            + outputVariable + "\"]}}}}");
            return pkg.getRules().get("X-1");
        }
        catch (Exception e)
        {
            throw new IllegalArgumentException("bad test fixture: " + check, e);
        }
    }


    private static IDataTable dv()
    {
        return RealTableFixture.of("DV").str("DOMAIN", "DV", "DV", "DV", "DV")
                .str("USUBJID", "A", "A", "B", "C").str("DVSPID", "1", "1", "2", "3")
                .lng("DVSEQ", 1L, 2L, 3L, 4L).build();
    }


    /**
     * The pointer rows: two DV records for A / DVSPID 1; one for B / 2; none for B / 9; DVREFID is
     * no DV column; DVSEQ is numeric ({@code "04"} is the token of 4); a blank and an unknown
     * dataset.
     */
    private static IDataTable suppdv()
    {
        return RealTableFixture.of("SUPPDV").str("SUPPSEQ", "1", "2", "3", "4", "5", "6", "7", "8")
                .str("RDOMAIN", "DV", "DV", "DV", "DV", "DV", "", "ZZ", "DV")
                .str("USUBJID", "A", "B", "B", "A", "C", "A", "A", "A").str("IDVAR", "DVSPID",
                        "DVSPID", "DVSPID", "DVREFID", "DVSEQ", "DVSPID", "DVSPID", "DVSPID")
                .str("IDVARVAL", "1", "2", "9", "x", "04", "1", "1", "").build();
    }


    private static List<@Nullable Object> rows(String call, EvaluationContext ctx)
    {
        Vector v = ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse(call), ctx);
        assertNotNull(v);
        List<@Nullable Object> out = new ArrayList<>();
        for (int row = 0; row < ctx.rowCount(); row++)
        {
            out.add(v.value(row).cell().isMissingOrInvalid() ? null
                    : ((Number) v.value(row).resolved()).longValue());
        }
        return out;
    }


    private static EvaluationContext ctx(IDataTable primary, IDataTable... others)
    {
        List<IDataTable> all = new ArrayList<>();
        all.add(primary);
        all.addAll(List.of(others));
        return EvaluationContext.builder().table(primary)
                .datasetResolver(new Inventory(all.toArray(IDataTable[]::new))).build();
    }


    /**
     * CJ-2 W4 (MSG): the shared reading of a value that names a dataset or a column — a missing or
     * blank cell names nothing ({@code null}, never an empty name), a populated one its stripped
     * text.
     */
    @Test
    void theNameReadingOfACellIsItsStrippedTextOrNothing()
    {
        IDataTable t = RealTableFixture.of("T").str("X", " LB ", "   ", null).build();
        assertEquals("LB", ReferencedRecordCount.text(t.getColumn(0).getDataValue(0)));
        assertNull(ReferencedRecordCount.text(t.getColumn(0).getDataValue(1)), "blank");
        assertNull(ReferencedRecordCount.text(t.getColumn(0).getDataValue(2)), "missing");
    }


    @Test
    void everyMatchingRecordCountsAndTheAbsentShapesAnswerAsRuled()
    {
        List<@Nullable Object> counts = rows(CALL, ctx(suppdv(), dv()));
        assertEquals(2L, counts.get(0), "two DV records carry DVSPID 1 for A — never first-wins");
        assertEquals(1L, counts.get(1));
        assertEquals(0L, counts.get(2), "no DV record carries DVSPID 9");
        assertEquals(0L, counts.get(3), "DVREFID is no column of DV: nothing can match");
        assertEquals(1L, counts.get(4), "\"04\" is the join token of the numeric DVSEQ 4");
        assertNull(counts.get(5), "a blank dataset value answers missing");
        assertNull(counts.get(6), "an unknown dataset answers missing (Q4)");
        assertNull(counts.get(7), "a blank pointer value answers missing");
    }


    /**
     * CJ-2 W6 (NC-LAMBDA, {@code probesOf}): with the run's shared index cache the pointer index is
     * built through the cache — once, and the counts are the uncached ones.
     */
    @Test
    void theSharedIndexCacheServesThePointerIndexWithTheSameCounts()
    {
        EvaluationContext plain = ctx(suppdv(), dv());
        EvaluationContext cached = plain.toBuilder()
                .sharedIndexCache(new JoinCache.SharedIndexCache()).build();
        List<@Nullable Object> expected = rows(CALL, plain);
        assertEquals(expected, rows(CALL, cached));
        assertEquals(expected, rows(CALL, cached), "a second read through the warm cache");
        assertEquals(2L, expected.get(0));
    }


    @Test
    void theKeysMustAgreeToo()
    {
        // B's pointer 1 names A's records only: the keys narrow the match
        IDataTable supp = RealTableFixture.of("SUPPDV").str("RDOMAIN", "DV").str("USUBJID", "B")
                .str("IDVAR", "DVSPID").str("IDVARVAL", "1").build();
        assertEquals(List.of(0L), rows(CALL, ctx(supp, dv())));
        // and without keys= the pointer alone is matched
        assertEquals(List.of(2L), rows(
                "referenced_record_count(RDOMAIN, IDVARVAL, key_variable=IDVAR)", ctx(supp, dv())));
    }


    @Test
    void aNumericTargetColumnComparesTheJoinTokenATextOneTheStrippedText()
    {
        IDataTable target = RealTableFixture.of("DV").str("DOMAIN", "DV", "DV")
                .str("USUBJID", "A", "A").dbl("DVNUM", 1.0, 2.5).str("DVTXT", "01", "2").build();
        IDataTable supp = RealTableFixture.of("SUPPDV").str("RDOMAIN", "DV", "DV", "DV", "DV", "DV")
                .str("USUBJID", "A", "A", "A", "A", "A")
                .str("IDVAR", "DVNUM", "DVNUM", "DVNUM", "DVTXT", "DVTXT")
                .str("IDVARVAL", "1.0", " 1E0 ", "1.5", "1", " 01 ").build();
        assertEquals(List.of(1L, 1L, 0L, 0L, 1L), rows(CALL, ctx(supp, target)),
                "numeric: 1.0 / 1E0 are the token 1, 1.5 is not; text: exact after stripping");
    }


    @Test
    void theCandidateListResolvesAgainstTheTargetAndTheFirstPresentWins()
    {
        IDataTable ae = RealTableFixture.of("AE").str("DOMAIN", "AE", "AE").str("USUBJID", "A", "A")
                .lng("AESEQ", 1L, 2L).build();
        IDataTable adlb = RealTableFixture.of("ADLB").str("USUBJID", "A").lng("ASEQ", 7L).build();
        IDataTable adae = RealTableFixture.of("ADAE").str("ASEQ", "1", "2", "3", "4")
                .str("USUBJID", "A", "A", "A", "A").str("SRCDOM", "AE", "AE", "ADLB", "AE")
                .str("SRCSEQ", "2", "3", "7", "").build();
        List<@Nullable Object> counts = rows(
                "referenced_record_count(SRCDOM, SRCSEQ,"
                        + " key_variable=[\"--SEQ\", \"ASEQ\"], keys=[USUBJID])",
                ctx(adae, ae, adlb));
        assertEquals(1L, counts.get(0), "--SEQ is AESEQ on AE");
        assertEquals(0L, counts.get(1));
        assertEquals(1L, counts.get(2), "ADLB has no --SEQ: ASEQ wins");
        assertNull(counts.get(3));
        // the sketch of row A: the broken pointer fires, the blank one does not
        Rule rule = load("",
                "not empty(SRCSEQ) and referenced_record_count(SRCDOM, SRCSEQ,"
                        + " key_variable=[\\\"--SEQ\\\", \\\"ASEQ\\\"], keys=[USUBJID]) == 0",
                "ASEQ");
        assertNull(rule.getLoadError(), rule.getLoadError());
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, adae,
                new Inventory(adae, ae, adlb));
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(List.of("2"),
                result.getViolations().stream().map(f -> f.getValues().get("ASEQ")).toList());
    }


    @Test
    void aSingleStringKeyVariableIsTheOneCandidateList()
    {
        // R5 P6-M1: key_variable="--SEQ" as ONE string literal is the one-element candidate list,
        // resolved against the TARGET as the list form is — it used to reach run time as the
        // column name "--SEQ" itself, so every row counted 0
        IDataTable ae = RealTableFixture.of("AE").str("DOMAIN", "AE", "AE").str("USUBJID", "A", "A")
                .lng("AESEQ", 1L, 2L).build();
        IDataTable adae = RealTableFixture.of("ADAE").str("USUBJID", "A", "A", "A")
                .str("SRCDOM", "AE", "AE", "AE").str("SRCSEQ", "2", "3", "").build();
        List<@Nullable Object> list = rows("referenced_record_count(SRCDOM, SRCSEQ,"
                + " key_variable=[\"--SEQ\"], keys=[USUBJID])", ctx(adae, ae));
        assertEquals(1L, list.get(0), "premise: the list form finds AESEQ 2");
        assertEquals(list, rows("referenced_record_count(SRCDOM, SRCSEQ,"
                + " key_variable=\"--SEQ\", keys=[USUBJID])", ctx(adae, ae)));
        assertEquals(list,
                rows("referenced_record_count(SRCDOM, SRCSEQ,"
                        + " key_variable=\"AESEQ\", keys=[USUBJID])", ctx(adae, ae)),
                "a plain name is its own one candidate");
    }


    @Test
    void aQualifiedKeyIsALoadError()
    {
        // R5 P6-L1: keys= names a column of BOTH the row's dataset and the referenced one; the
        // referenced side is a raw dataset with no join, so `J.USUBJID` never matched and the key
        // silently dropped
        Rule dotted = load("", "referenced_record_count(RDOMAIN, IDVARVAL, key_variable=IDVAR,"
                + " keys=[DM.USUBJID]) != 1", "SUPPSEQ");
        assertNotNull(dotted.getLoadError(), "a qualified key");
        assertTrue(dotted.getLoadError().contains("qualified"), dotted.getLoadError());
    }


    @Test
    void aSplitFamilySumsItsMembers()
    {
        IDataTable lbch = RealTableFixture.of("lbch").str("DOMAIN", "LB").str("USUBJID", "A")
                .lng("LBSEQ", 1L).build();
        IDataTable lbhe = RealTableFixture.of("lbhe").str("DOMAIN", "LB").str("USUBJID", "A")
                .lng("LBSEQ", 1L).build();
        IDataTable adlb = RealTableFixture.of("ADLB").str("USUBJID", "A", "A")
                .str("SRCDOM", "LB", "LB").str("SRCSEQ", "1", "2").build();
        assertEquals(List.of(2L, 0L),
                rows("referenced_record_count(SRCDOM, SRCSEQ, key_variable=[\"--SEQ\"],"
                        + " keys=[USUBJID])", ctx(adlb, lbch, lbhe)),
                "LBSEQ 1 is carried by both members of LB");
    }


    @Test
    void theCorpusShapeOfRowFFiresPerPointerRow()
    {
        Rule rule = load("", "IDVAR in [\\\"DVREFID\\\", \\\"DVSPID\\\"] and "
                + CALL.replace("\"", "\\\"") + " != 1", "SUPPSEQ");
        assertNull(rule.getLoadError(), rule.getLoadError());
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, suppdv(),
                new Inventory(suppdv(), dv()));
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        List<String> fired = result.getViolations().stream().map(f -> f.getValues().get("SUPPSEQ"))
                .toList();
        // register: `X != "Y"` on a missing value fires — the three missing answers (a blank
        // dataset, an unknown dataset, a blank pointer) fire too; a rule that must not report
        // them guards with not empty(...) (the row-A sketch's `== 0` is silent on a missing)
        assertEquals(List.of("1", "3", "4", "6", "7", "8"), fired,
                "two matches, none, an absent column and the missing answers fire; one match"
                        + " does not");
    }


    @Test
    void aBoundNameListAtKeysSplicesAsTheWrittenOne()
    {
        String inline = CALL.replace("\"", "\\\"") + " != 1";
        Rule written = load("", inline, "SUPPSEQ");
        Rule bound = load("{\"name\":\"$k\",\"expression\":\"[USUBJID]\"}",
                "referenced_record_count(RDOMAIN, IDVARVAL, key_variable=IDVAR, keys=$k) != 1",
                "SUPPSEQ");
        assertNull(bound.getLoadError(), bound.getLoadError());
        Inventory inventory = new Inventory(suppdv(), dv());
        List<String> a = RuleRunnerCalls.execute(written, suppdv(), inventory).getViolations()
                .stream().map(f -> f.getValues().get("SUPPSEQ")).toList();
        List<String> b = RuleRunnerCalls.execute(bound, suppdv(), inventory).getViolations()
                .stream().map(f -> f.getValues().get("SUPPSEQ")).toList();
        assertEquals(a, b);
        assertEquals(List.of("1", "3", "4", "6", "7", "8"), a);
    }


    private static List<String> firedSuppseq(Rule rule)
    {
        assertNull(rule.getLoadError(), rule.getLoadError());
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, suppdv(),
                new Inventory(suppdv(), dv()));
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        return result.getViolations().stream().map(f -> f.getValues().get("SUPPSEQ")).toList();
    }


    /**
     * T2 fold (review L1-M2, coordinator "taken + why"): referenced_record_count counts the
     * referenced records PER POINTER ROW - its keys= are this row's values - so it is per-row
     * whatever its operands' level (a declared row reader). With dataset-level operands and a
     * {@code $} name list at keys= it used to read DATASET and a binding folded to row 0's count;
     * bound and inline now answer alike.
     */
    @Test
    void theCountIsPerPointerRowWhateverItsOperandsLevel()
    {
        String k = "{\"name\":\"$k\",\"expression\":\"[USUBJID]\"}";
        String call = "referenced_record_count(\\\"DV\\\", \\\"1\\\","
                + " key_variable=\\\"DVSPID\\\", keys=";
        Rule inlineBinding = load("{\"name\":\"$n\",\"expression\":\"" + call + "[USUBJID])\"}",
                "$n == 2", "SUPPSEQ");
        Rule boundBinding = load(k + ",{\"name\":\"$n\",\"expression\":\"" + call + "$k)\"}",
                "$n == 2", "SUPPSEQ");
        Rule boundCheck = load(k, call + "$k) == 2", "SUPPSEQ");
        List<String> expected = List.of("1", "4", "6", "7", "8");
        assertEquals(expected, firedSuppseq(inlineBinding), "subject A has two DVSPID 1 records");
        assertEquals(expected, firedSuppseq(boundBinding), "bound keys= reads this row too");
        assertEquals(expected, firedSuppseq(boundCheck));
    }


    /**
     * T2 fold (review L1-M2): referenced_key_is_unique's keys= name columns of the TARGET - its
     * verdict is per (dataset, column) - so a written key is no read of the evaluated row: with
     * dataset-level operands the verdict is one dataset-level fact, written keys and a bound name
     * list alike (it used to be per row inline and dataset-level bound).
     */
    @Test
    void theUniquenessKeysAreTargetColumnsNotReadsOfTheRow()
    {
        String call = "referenced_key_is_unique(\\\"DV\\\", key_variable=\\\"DVSPID\\\","
                + " keys=";
        List<String> inline = firedSuppseq(load("", call + "[USUBJID]) == false", "SUPPSEQ"));
        List<String> bound = firedSuppseq(load("{\"name\":\"$k\",\"expression\":\"[USUBJID]\"}",
                call + "$k) == false", "SUPPSEQ"));
        assertEquals(bound, inline, "bound = inline");
        assertEquals(1, inline.size(), "one dataset-level finding: " + inline);
    }


    /**
     * T2 fold (review L2-L5b, memory first): the index keys on a hash of the key text, not the text
     * - so each candidate row of a hit is verified. With 1 or 2 hash bits nearly every key
     * collides; the counts must equal the full-width index's, never count a foreign record.
     */
    @Test
    void aHashCollisionNeverCountsAForeignRecord()
    {
        IDataTable target = dv();
        IDataTable primary = suppdv();
        int pointer = target.getMetaData().getColumnIndex("DVSPID");
        int[] targetKeys =
        {
                target.getMetaData().getColumnIndex("USUBJID")
        };
        int[] primaryKeys =
        {
                primary.getMetaData().getColumnIndex("USUBJID")
        };
        int value = primary.getMetaData().getColumnIndex("IDVARVAL");
        List<List<Long>> byBits = new ArrayList<>();
        for (int bits : new int[]
        {
                1, 2, ReferencedRecordCount.HASH_BITS
        })
        {
            net.cumba.datatable.impl.merge.KeyMatchIndex index = ReferencedRecordCount.index(target,
                    pointer, false, targetKeys, bits);
            if (bits == 1)
            {
                assertTrue(index.keyCount() <= 2, "premise: the keys collide");
            }
            ReferencedRecordCount.Probe probe = new ReferencedRecordCount.Probe(index, target,
                    primaryKeys, targetKeys, pointer, false, bits);
            List<Long> counts = new ArrayList<>();
            for (int row = 0; row < primary.getRowCount(); row++)
            {
                String text = primary.getColumn(value).getDataValue(row).getValueAsString();
                counts.add(text == null ? -1L : probe.count(primary, row, text));
            }
            byBits.add(counts);
        }
        assertEquals(List.of(2L, 1L, 0L, 0L, 0L, 2L, 2L, 0L), byBits.get(2),
                "A/1 twice, B/2 once, the rest none");
        assertEquals(byBits.get(2), byBits.get(0), "1 bit: every key collides");
        assertEquals(byBits.get(2), byBits.get(1), "2 bits");
    }


    /**
     * CJ-2 W2 (SCAN) — {@code mix}: every character of every component folds into the key hash, so
     * at full width 120 distinct (key, pointer) texts that differ in one character are 120 index
     * keys — and each probe still counts its one record. A fold that kept only some bits of a
     * character would merge them into a handful.
     */
    @Test
    void distinctKeysAreDistinctIndexKeysAtFullWidth()
    {
        int distinct = 120;
        String[] subjects = new String[distinct];
        String[] pointers = new String[distinct];
        for (int i = 0; i < distinct; i++)
        {
            subjects[i] = "S" + (char) ('A' + i % 26) + (char) ('a' + i / 26);
            pointers[i] = String.valueOf((char) ('1' + i % 3));
        }
        IDataTable target = RealTableFixture.of("DV").str("USUBJID", subjects)
                .str("DVSPID", pointers).build();
        int pointer = target.getMetaData().getColumnIndex("DVSPID");
        int[] keys =
        {
                target.getMetaData().getColumnIndex("USUBJID")
        };
        net.cumba.datatable.impl.merge.KeyMatchIndex index = ReferencedRecordCount.index(target,
                pointer, false, keys, ReferencedRecordCount.HASH_BITS);
        assertEquals(distinct, index.keyCount());
        ReferencedRecordCount.Probe probe = new ReferencedRecordCount.Probe(index, target, keys,
                keys, pointer, false, ReferencedRecordCount.HASH_BITS);
        for (int row = 0; row < distinct; row++)
        {
            assertEquals(1L, probe.count(target, row, pointers[row]), subjects[row]);
        }
    }


    /**
     * {@code PLAN-key-match-index-identity-rekey}: the pointer index keys on each hash's canonical
     * {@code Double} key identity - no {@code KeyPart} wrapper per distinct key.
     */
    @Test
    void thePointerIndexKeysOnTheHashsDoubleIdentity()
    {
        IDataTable target = dv();
        net.cumba.datatable.impl.merge.KeyMatchIndex index = ReferencedRecordCount.index(target,
                target.getMetaData().getColumnIndex("DVSPID"), false, new int[]
                {
                        target.getMetaData().getColumnIndex("USUBJID")
                }, ReferencedRecordCount.HASH_BITS);
        assertTrue(index.keyCount() > 1, "premise: more than one key");
        for (int id = 0; id < index.keyCount(); id++)
        {
            Object key = index.key(id);
            assertEquals(Double.class, key.getClass(), () -> "key " + key);
            // a valid identity of the KeyPart bijection: canonical, never -0.0 or a NaN
            assertEquals(key, GroupKeyPolicy.KeyPart.ofIdentity(key).identity());
        }
    }


    @Test
    void theRefusedShapesAreLoadErrors()
    {
        Rule quoted = load("", "referenced_record_count(RDOMAIN, IDVARVAL, key_variable=IDVAR,"
                + " keys=[\\\"USUBJID\\\"]) != 1", "SUPPSEQ");
        assertNotNull(quoted.getLoadError(), "a quoted key is a string, never a column");
        assertTrue(quoted.getLoadError().contains("column"), quoted.getLoadError());
        Rule bareCandidates = load("", "referenced_record_count(RDOMAIN, IDVARVAL,"
                + " key_variable=[AESEQ, ASEQ], keys=[USUBJID]) != 1", "SUPPSEQ");
        assertNotNull(bareCandidates.getLoadError(),
                "the candidate templates are strings resolved against the target");
        assertTrue(bareCandidates.getLoadError().contains("string"), bareCandidates.getLoadError());
        Rule perRow = load("{\"name\":\"$p\",\"expression\":\"upper(IDVAR)\"}",
                "referenced_record_count(RDOMAIN, IDVARVAL, key_variable=IDVAR, keys=[$p]) != 1",
                "SUPPSEQ");
        assertNotNull(perRow.getLoadError(), "a per-row member cannot splice");
        assertTrue(perRow.getLoadError().contains("per-row"), perRow.getLoadError());
        Rule missingValue = load("", "referenced_record_count(RDOMAIN) != 1", "SUPPSEQ");
        assertNotNull(missingValue.getLoadError(), "value and key_variable are required");
    }


    /**
     * CJ-2 W1: the loader's seam ({@link ReferencedRecordCount#checkKeys}) itself reads the
     * {@code keys=} list — first and last member, positional and keyword spelling — and refuses a
     * qualified member with the one sentence. Observed at the seam: through the loader the compiler
     * raises the same sentence, so a seam that stopped reading the list would hide behind it.
     */
    @Test
    void theSeamRefusesAQualifiedKeyAtEveryMemberOfTheList()
    {
        String refusal = ReferencedRecordCount.qualifiedKeyRefusal(ReferencedRecordCount.NAME,
                "DM.USUBJID");
        for (String keys : List.of("keys=[DM.USUBJID]", "keys=[STUDYID, DM.USUBJID]",
                "keys=[DM.USUBJID, STUDYID]"))
        {
            Expr.Call call = (Expr.Call) CheckExpressionParser.parse(
                    "referenced_record_count(RDOMAIN, IDVARVAL, key_variable=IDVAR, " + keys + ")");
            assertEquals(refusal, assertThrows(ExpressionException.class,
                    () -> ReferencedRecordCount.checkKeys(call), keys).getMessage(), keys);
        }
        ReferencedRecordCount.checkKeys((Expr.Call) CheckExpressionParser
                .parse("referenced_record_count(RDOMAIN, IDVARVAL, key_variable=IDVAR,"
                        + " keys=[STUDYID, USUBJID])"));
    }

    // ------------------------------------------------------------- G-303: filter= (LG3 (a))

    /**
     * The IG's shape (ADaMIG-MD 1.0 §4.3.2, p. 20): a device row pointing at a subject-level
     * record.
     */
    private static final String SUBJECT_LEVEL_CALL = "referenced_record_count(SRCDOM, SRCSEQ,"
            + " key_variable=[\"--SEQ\", \"ASEQ\"], keys=[USUBJID], filter=(empty(SPDEVID)))";

    private static final String DEVICE_LEVEL_CALL = "referenced_record_count(SRCDOM, SRCSEQ,"
            + " key_variable=[\"--SEQ\", \"ASEQ\"], keys=[USUBJID, SPDEVID])";

    /**
     * The reporter pin's ADDEV: D1 points at ASEQ 3 (its own record) and at ASEQ 9 (subject-level).
     */
    private static IDataTable addev()
    {
        return RealTableFixture.of("ADDEV").str("USUBJID", "S1-001", "S1-001")
                .str("SPDEVID", "D1", "D1").str("SRCDOM", "ADDEVS", "ADDEVS").lng("SRCSEQ", 3L, 9L)
                .build();
    }


    /** ADDEVS: ASEQ 3 is D1's record, ASEQ 9 the subject-level one (blank SPDEVID). */
    private static IDataTable addevs()
    {
        return RealTableFixture.of("ADDEVS").str("USUBJID", "S1-001", "S1-001")
                .str("SPDEVID", "D1", null).lng("ASEQ", 3L, 9L).build();
    }


    /**
     * G-303 ({@code PLAN-corej-landing-engine-gaps}, owner ruling LG3 (a), 2026-10-27): an optional
     * {@code filter=(…)} over the referenced dataset's own columns, applied when the target index
     * is built — a row the filter rejects is not a record of the referenced dataset. The two
     * reporter shapes of {@code COREJ-ADAM-0656}: the IG's device row pointing at a subject-level
     * record (blank {@code SPDEVID}, "applies to all devices"), and an SDTM source carrying
     * {@code SPDEVID} only on its device-linked records; each answers 1 with
     * {@code keys=[USUBJID], filter=(empty(SPDEVID))}, and the device-keyed leg still answers 0
     * there. Red-first: at {@code c9cabda0} {@code filter=} was an unknown parameter.
     */
    @Test
    void theSubjectLevelLegReachesABlankDeviceRecordThroughTheFilter()
    {
        assertEquals(List.of(0L, 1L), rows(SUBJECT_LEVEL_CALL, ctx(addev(), addevs())),
                "ASEQ 3 is a device record (filtered out), ASEQ 9 the subject-level one");
        assertEquals(List.of(1L, 0L), rows(DEVICE_LEVEL_CALL, ctx(addev(), addevs())),
                "the device-keyed leg is unchanged: a blank key component matches nothing");
        // the SDTM shape: LB carries SPDEVID on its device-linked record only
        IDataTable pointer = RealTableFixture.of("ADDEV").str("USUBJID", "S1-001", "S1-001")
                .str("SPDEVID", "D1", "D1").str("SRCDOM", "LB", "LB").lng("SRCSEQ", 5L, 6L).build();
        IDataTable lb = RealTableFixture.of("LB").str("DOMAIN", "LB", "LB")
                .str("USUBJID", "S1-001", "S1-001").str("SPDEVID", "", "D1").lng("LBSEQ", 5L, 6L)
                .build();
        assertEquals(List.of(1L, 0L), rows(SUBJECT_LEVEL_CALL, ctx(pointer, lb)),
                "LBSEQ 5 has a blank SPDEVID (the subject-level record), LBSEQ 6 is D1's");
        assertEquals(List.of(0L, 1L), rows(DEVICE_LEVEL_CALL, ctx(pointer, lb)));
    }


    /**
     * G-303 (§1.1, "absent filter column"): a filter column the referenced member lacks reads as
     * the absent-column constant (never-null doctrine), so {@code empty(SPDEVID)} keeps every row
     * of an {@code SPDEVID}-less source — the "absent key dropped" reading, on both sides.
     */
    @Test
    void aFilterColumnAbsentOnTheMemberKeepsEveryRow()
    {
        IDataTable noDevice = RealTableFixture.of("ADDEVS").str("USUBJID", "S1-001", "S1-001")
                .lng("ASEQ", 3L, 9L).build();
        assertEquals(List.of(1L, 1L), rows(SUBJECT_LEVEL_CALL, ctx(addev(), noDevice)),
                "empty(SPDEVID) is true on every row of a table without SPDEVID");
        assertEquals(List.of(0L, 0L),
                rows("referenced_record_count(SRCDOM, SRCSEQ,"
                        + " key_variable=[\"--SEQ\", \"ASEQ\"], keys=[USUBJID],"
                        + " filter=(not empty(SPDEVID)))", ctx(addev(), noDevice)),
                "and its negation keeps none");
        // fold 1 (review R-ENG L5): a split family — one member carries SPDEVID (blank on its
        // record), the other has no SPDEVID at all — each member is masked on its own columns
        IDataTable lbch = RealTableFixture.of("lbch").str("DOMAIN", "LB").str("USUBJID", "S1-001")
                .str("SPDEVID", "D1").lng("LBSEQ", 5L).build();
        IDataTable lbhe = RealTableFixture.of("lbhe").str("DOMAIN", "LB").str("USUBJID", "S1-001")
                .lng("LBSEQ", 5L).build();
        IDataTable pointer = RealTableFixture.of("ADDEV").str("USUBJID", "S1-001")
                .str("SPDEVID", "D1").str("SRCDOM", "LB").lng("SRCSEQ", 5L).build();
        assertEquals(List.of(1L), rows(SUBJECT_LEVEL_CALL, ctx(pointer, lbch, lbhe)),
                "lbhe has no SPDEVID (kept), lbch's record is D1's (rejected)");
        assertEquals(List.of(2L),
                rows("referenced_record_count(SRCDOM, SRCSEQ,"
                        + " key_variable=[\"--SEQ\", \"ASEQ\"], keys=[USUBJID])",
                        ctx(pointer, lbch, lbhe)),
                "unfiltered, both members count");
    }


    /**
     * G-303, review fold F1: the filter's printed text is part of the shared index's shape key, so
     * one {@link JoinCache.SharedIndexCache} never serves a filtered count to an unfiltered call,
     * nor one filter's index to another's — unfiltered, {@code empty(SPDEVID)} and
     * {@code not empty(SPDEVID)} over the same target table give three different counts through one
     * warm cache.
     */
    @Test
    void theSharedIndexIsKeyedOnTheFilterText()
    {
        EvaluationContext cached = ctx(addev(), addevs()).toBuilder()
                .sharedIndexCache(new JoinCache.SharedIndexCache()).build();
        String unfiltered = "referenced_record_count(SRCDOM, SRCSEQ,"
                + " key_variable=[\"--SEQ\", \"ASEQ\"], keys=[USUBJID])";
        String negated = "referenced_record_count(SRCDOM, SRCSEQ,"
                + " key_variable=[\"--SEQ\", \"ASEQ\"], keys=[USUBJID],"
                + " filter=(not empty(SPDEVID)))";
        assertEquals(List.of(1L, 1L), rows(unfiltered, cached), "unfiltered, first");
        assertEquals(List.of(0L, 1L), rows(SUBJECT_LEVEL_CALL, cached),
                "the filtered call builds its own index");
        assertEquals(List.of(1L, 0L), rows(negated, cached), "and so does another filter text");
        assertEquals(List.of(1L, 1L), rows(unfiltered, cached), "the unfiltered index is intact");
        assertEquals(List.of(0L, 1L), rows(SUBJECT_LEVEL_CALL, cached), "warm, second read");
    }


    /**
     * G-303, review fold F1 / F3: a {@code $}-binding inside the filter would make its printed text
     * an unsound index key (the mask depends on the resolved value), so it is refused at LOAD with
     * the function's own message — a dataset-level and a per-row binding alike; the loader meets
     * the filter through the tailored reader ({@link ReferencedRecordCount#checkKeys}).
     */
    @Test
    void aBindingInTheFilterIsALoadError()
    {
        Rule datasetLevel = load("{\"name\":\"$d\",\"expression\":\"upper(\\\"D1\\\")\"}",
                "referenced_record_count(SRCDOM, SRCSEQ, key_variable=[\\\"ASEQ\\\"],"
                        + " keys=[USUBJID], filter=(SPDEVID == $d)) == 0",
                "SRCSEQ");
        assertNotNull(datasetLevel.getLoadError(), "a dataset-level binding in the filter");
        assertTrue(datasetLevel.getLoadError().contains("filter=")
                && datasetLevel.getLoadError().contains("$d"), datasetLevel.getLoadError());
        Rule perRow = load("{\"name\":\"$p\",\"expression\":\"upper(SPDEVID)\"}",
                "referenced_record_count(SRCDOM, SRCSEQ, key_variable=[\\\"ASEQ\\\"],"
                        + " keys=[USUBJID], filter=(SPDEVID == $p)) == 0",
                "SRCSEQ");
        assertNotNull(perRow.getLoadError(), "a per-row binding in the filter");
        assertTrue(
                perRow.getLoadError().contains("filter=") && perRow.getLoadError().contains("$p"),
                perRow.getLoadError());
    }


    /**
     * G-303, review fold F3 / F5 and fold 1 (M1, L2): the loader's seam reads the whole filter from
     * the raw call — the retired {@code filter(K="v")} spelling, a non-boolean operand, any
     * wildcard (a {@code --} template, an ADaM capture template {@code AyIND}, a {@code *} glob, a
     * dotted name holding {@code --}: the referenced dataset is only known per row, so each would
     * be expanded or resolved against the record's own dataset — the wrong one), a qualified name,
     * a {@code $}-binding and a positional filter are each refused with a message of this
     * function's own (never "under domain="); a boolean over bare columns passes.
     */
    @Test
    void theSeamReadsTheFilterInFull()
    {
        String head = "referenced_record_count(SRCDOM, SRCSEQ, key_variable=[\"ASEQ\"],"
                + " keys=[USUBJID], ";
        Map<String, String> refused = new LinkedHashMap<>();
        refused.put("filter=filter(SPDEVID=\"D1\"))", "filter=(");
        refused.put("filter=SPDEVID)", "boolean");
        refused.put("filter=(--SEQ == 1))", "--SEQ");
        refused.put("filter=(ADDEVS.SPDEVID == \"D1\"))", "ADDEVS.SPDEVID");
        refused.put("filter=(empty(SPDEVID) and SRCDOM == $d))", "$d");
        // fold 1 (review R-ENG M1): EVERY wildcard is refused — an ADaM capture template, a
        // dotted name with a `--`, a `*` glob — each would be expanded or resolved against the
        // record's own dataset (WildcardExpander / ExprPrefixResolver), never the referenced one
        refused.put("filter=(AyIND == \"Y\"))", "AyIND");
        refused.put("filter=(ADDEVS.--SEQ == 1))", "ADDEVS.--SEQ");
        refused.put("filter=(*FL == \"Y\"))", "*FL");
        for (Map.Entry<String, String> e : refused.entrySet())
        {
            Expr.Call call = (Expr.Call) CheckExpressionParser.parse(head + e.getKey());
            String message = assertThrows(ExpressionException.class,
                    () -> ReferencedRecordCount.checkKeys(call), e.getKey()).getMessage();
            assertTrue(message.contains(e.getValue()), e.getKey() + " -> " + message);
            assertTrue(message.contains("referenced_record_count"), message);
            assertFalse(message.contains("domain="), "its own message: " + message);
        }
        ReferencedRecordCount.checkKeys((Expr.Call) CheckExpressionParser
                .parse(head + "filter=(empty(SPDEVID) or SPDEVID == \"ALL\"))"));
        // fold 1 (review R-ENG L2): the filter is given by keyword only — a fifth positional
        // would bypass the keyword-keyed readers (OutputVariableDeriver, ListOperandLevel)
        Expr.Call positional = (Expr.Call) CheckExpressionParser.parse(
                "referenced_record_count(SRCDOM, SRCSEQ, [\"ASEQ\"], [USUBJID], (empty(SPDEVID)))");
        String message = assertThrows(ExpressionException.class,
                () -> ReferencedRecordCount.checkKeys(positional)).getMessage();
        assertTrue(message.contains("keyword") && message.contains("filter="), message);
        // through the loader: the same refusal is the rule's load error
        Rule retired = load("", "referenced_record_count(SRCDOM, SRCSEQ,"
                + " key_variable=[\\\"ASEQ\\\"], keys=[USUBJID], filter=filter(SPDEVID=\\\"D1\\\")) == 0",
                "SRCSEQ");
        assertNotNull(retired.getLoadError());
        assertTrue(retired.getLoadError().contains("filter=("), retired.getLoadError());
        Rule good = load("", "referenced_record_count(SRCDOM, SRCSEQ,"
                + " key_variable=[\\\"ASEQ\\\"], keys=[USUBJID], filter=(empty(SPDEVID))) == 0",
                "SRCSEQ");
        assertNull(good.getLoadError(), good.getLoadError());
    }


    /**
     * CJ-2 W7 (IDX): every column is found at index 0 too — a key that is the FIRST column of both
     * the pointer table and the target still narrows the match, a pointer column that is the
     * target's first column is read, and a candidate template resolving to the target's first
     * column wins.
     */
    @Test
    void theFirstColumnOfEitherTableIsFoundLikeAnyOther()
    {
        IDataTable supp = RealTableFixture.of("SUPPDV").str("USUBJID", "B").str("RDOMAIN", "DV")
                .str("IDVAR", "DVSPID").str("IDVARVAL", "1").build();
        IDataTable dvKeyFirst = RealTableFixture.of("DV").str("USUBJID", "A", "A", "B")
                .str("DOMAIN", "DV", "DV", "DV").str("DVSPID", "1", "1", "2").build();
        assertEquals(List.of(0L), rows(CALL, ctx(supp, dvKeyFirst)),
                "B's pointer 1 names A's records only: the key in column 0 narrows the match");
        IDataTable dvPointerFirst = RealTableFixture.of("DV").str("DVSPID", "1", "1", "2")
                .str("DOMAIN", "DV", "DV", "DV").str("USUBJID", "A", "A", "B").build();
        IDataTable suppA = RealTableFixture.of("SUPPDV").str("RDOMAIN", "DV").str("USUBJID", "A")
                .str("IDVAR", "DVSPID").str("IDVARVAL", "1").build();
        assertEquals(List.of(2L), rows(CALL, ctx(suppA, dvPointerFirst)),
                "the pointer column DVSPID is column 0 of DV");
        IDataTable ae = RealTableFixture.of("AE").lng("AESEQ", 1L, 2L).str("DOMAIN", "AE", "AE")
                .str("USUBJID", "A", "A").build();
        IDataTable adae = RealTableFixture.of("ADAE").str("USUBJID", "A", "A")
                .str("SRCDOM", "AE", "AE").str("SRCSEQ", "2", "3").build();
        assertEquals(List.of(1L, 0L),
                rows("referenced_record_count(SRCDOM, SRCSEQ,"
                        + " key_variable=[\"--SEQ\"], keys=[USUBJID])", ctx(adae, ae)),
                "--SEQ resolves to AESEQ, column 0 of AE");
    }
}
