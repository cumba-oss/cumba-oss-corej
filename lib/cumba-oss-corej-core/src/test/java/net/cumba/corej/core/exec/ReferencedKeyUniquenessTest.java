package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.eval.ExprCompiler;
import net.cumba.corej.core.expr.eval.Vector;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RulePackage;
import net.cumba.datatable.IDataTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code referenced_key_is_unique(dataset, key_variable=, keys=[…], keep_missings=)} (runbook W1b
 * VA, {@code PLAN-engine-gap-value-addressed} V4, Q5; {@code PLAN-corej-engine-followups-0e} EF1
 * (b), catalog Q158 / Q165): per row, whether the dataset the row's {@code dataset} value names has
 * at most one record per ({@code keys}, the column {@code key_variable} names). The default,
 * {@code keep_missings=true}, is the {@code is_unique_set} policy (Q5): {@code ""} and a missing
 * are real, distinct key components. {@code keep_missings=false} — the literal-only switch the
 * grouped functions take — drops every record whose key tuple has a blank component, pointer column
 * or key alike (all-or-none, {@code GMK §4} point 5): SDTMIG 3.4 RELREC relates the records that
 * carry a value of {@code IDVAR}, a record without one takes part in no relationship, and a pooled
 * SEND record (blank {@code USUBJID}) takes part in none either. An absent column is dropped from
 * the tuple (a stated answer); an absent dataset, a blank dataset or a blank column name answer
 * missing; a {@code keep_missings} that is not a boolean literal is a load error.
 */
class ReferencedKeyUniquenessTest
{

    private static final String CALL = "referenced_key_is_unique(RDOMAIN, key_variable=IDVAR,"
            + " keys=[USUBJID])";

    private static Rule load(String check)
    {
        try
        {
            RulePackage pkg = RulePackageLoader.loadFromString("{\"rules\":{\"X-1\":{"
                    + "\"Core\":{\"Id\":\"X-1\"}," + "\"Check\":{\"expression\":\"" + check + "\"},"
                    + "\"Outcome\":{\"Message\":\"m\",\"Output_Variables\":[\"RELID\"]}}}}");
            return pkg.getRules().get("X-1");
        }
        catch (Exception e)
        {
            throw new IllegalArgumentException("bad test fixture: " + check, e);
        }
    }


    private static IDataTable ae()
    {
        return RealTableFixture.of("AE").str("DOMAIN", "AE", "AE", "AE")
                .str("USUBJID", "A", "A", "B").str("AESPID", "1", "1", "2")
                .str("AEGRPID", "G1", "G2", "G3").build();
    }


    private static IDataTable dm()
    {
        return RealTableFixture.of("DM").str("DOMAIN", "DM", "DM").str("USUBJID", "A", "B").build();
    }


    /** RELREC's dataset-level rows: a blank USUBJID, the declaration per (RDOMAIN, IDVAR). */
    private static IDataTable relrec()
    {
        return RealTableFixture.of("RELREC").str("RELID", "1", "2", "3", "4", "5", "6", "7")
                .str("RDOMAIN", "AE", "DM", "AE", "ZZ", "AE", "", "AE")
                .str("USUBJID", "", "", "", "", "", "", "")
                .str("IDVAR", "AESPID", "USUBJID", "AEGRPID", "USUBJID", "", "USUBJID", "NOPE")
                .str("RELTYPE", "ONE", "ONE", "ONE", "ONE", "ONE", "ONE", "ONE").build();
    }


    private static List<@Nullable Boolean> rows(String call, IDataTable primary,
            IDataTable... others)
    {
        List<IDataTable> all = new ArrayList<>();
        all.add(primary);
        all.addAll(List.of(others));
        EvaluationContext ctx = EvaluationContext.builder().table(primary)
                .datasetResolver(
                        new ReferencedRecordCountTest.Inventory(all.toArray(IDataTable[]::new)))
                .build();
        Vector v = ExprCompiler.evaluateValueExpression(CheckExpressionParser.parse(call), ctx);
        assertNotNull(v);
        List<@Nullable Boolean> out = new ArrayList<>();
        for (int row = 0; row < ctx.rowCount(); row++)
        {
            out.add(v.value(row).cell().isMissingOrInvalid() ? null
                    : (Boolean) v.value(row).resolved());
        }
        return out;
    }


    @Test
    void theVerdictPerPointerRowAndTheRuledAbsentShapes()
    {
        List<@Nullable Boolean> unique = rows(CALL, relrec(), ae(), dm());
        assertEquals(false, unique.get(0), "A carries AESPID 1 twice");
        assertEquals(true, unique.get(1));
        assertEquals(true, unique.get(2), "AEGRPID is unique per subject");
        assertNull(unique.get(3), "an unknown dataset answers missing");
        assertNull(unique.get(4), "a blank column name answers missing");
        assertNull(unique.get(5), "a blank dataset value answers missing");
        assertEquals(false, unique.get(6),
                "the default policy: an absent pointer column is the constant \"\" on every record "
                        + "(D34 #3), one real component shared by every tuple, so USUBJID alone "
                        + "decides and A is not unique on AE");
    }


    /**
     * J-a fold, review R2 MED (taken by precedent D34 #3 + EF1 (b) point 5): a pointer column the
     * referenced dataset does not carry is the constant {@code ""} in every record. Under
     * {@code keep_missings=false} every record therefore carries a blank component and drops —
     * nothing is judged, nothing is a duplicate: {@code true}. Under the default the {@code ""} is
     * a real component of every tuple (Q5), which partitions exactly as dropping the column did.
     * Before the fold the dropping policy, too, dropped the COLUMN rather than the records and
     * judged {@code USUBJID} alone — a duplicate the data does not have.
     */
    @Test
    void anAbsentPointerColumnIsTheConstantBlankOnEveryRecord()
    {
        IDataTable pointer = RealTableFixture.of("RELREC").str("RDOMAIN", "AE").str("USUBJID", "")
                .str("IDVAR", "NOPE").build();
        IDataTable ae = RealTableFixture.of("AE").str("DOMAIN", "AE", "AE", "AE")
                .str("USUBJID", "A", "A", "B").str("AESPID", "1", "2", "3").build();
        assertEquals(List.of(false), rows(CALL, pointer, ae),
                "the default: the constant blank is one shared component, A twice (unchanged)");
        assertEquals(List.of(true), rows(DROP, pointer, ae),
                "keep_missings=false: every record carries the blank pointer component and drops");
        // the unresolved candidate-list form takes the same reading
        IDataTable candidates = RealTableFixture.of("RELREC").str("RDOMAIN", "AE")
                .str("USUBJID", "").str("IDVAR", "--SPID").build();
        IDataTable noSpid = RealTableFixture.of("AE").str("DOMAIN", "AE", "AE")
                .str("USUBJID", "A", "A").build();
        assertEquals(List.of(false), rows(CALL, candidates, noSpid));
        assertEquals(List.of(true), rows(DROP, candidates, noSpid));
    }


    /**
     * J-a fold 2 (LOW): an absent KEY column takes the same D34 #3 reading as the absent pointer —
     * the constant {@code ""} on every record, so under {@code keep_missings=false} every record
     * carries a blank component and drops (all-or-none, functions.md); under the default it is one
     * shared component and the pointer alone partitions, as dropping the column did.
     */
    @Test
    void anAbsentKeyColumnDropsEveryRecordUnderTheDroppingPolicy()
    {
        IDataTable pointer = RealTableFixture.of("RELREC").str("RDOMAIN", "AE").str("USUBJID", "")
                .str("IDVAR", "AELNKID").build();
        IDataTable noUsubjid = RealTableFixture.of("AE").str("DOMAIN", "AE", "AE")
                .str("AESEQ", "1", "2").str("AELNKID", "A1", "A1").build();
        assertEquals(List.of(false), rows(CALL, pointer, noUsubjid),
                "the default: the shared constant leaves AELNKID to decide — A1 twice (unchanged)");
        assertEquals(List.of(true), rows(DROP, pointer, noUsubjid),
                "keep_missings=false: every record carries the blank USUBJID component and drops");
    }


    @Test
    void withoutKeysTheNamedColumnAloneIsTheTuple()
    {
        List<@Nullable Boolean> unique = rows(
                "referenced_key_is_unique(RDOMAIN, key_variable=IDVAR)", relrec(), ae(), dm());
        assertEquals(false, unique.get(0));
        assertEquals(true, unique.get(2));
    }


    /** The default ({@code keep_missings=true}, Q5): blanks are real, distinct key components. */
    @Test
    void blankKeyComponentsAreRealAndDistinctByDefault()
    {
        IDataTable blanks = RealTableFixture.of("AE").str("DOMAIN", "AE", "AE")
                .str("USUBJID", "A", "A").str("AESPID", "", "").build();
        IDataTable blankAndMissing = RealTableFixture.of("AE").str("DOMAIN", "AE", "AE")
                .str("USUBJID", "A", "A").str("AESPID", "", null).build();
        IDataTable pointer = RealTableFixture.of("RELREC").str("RDOMAIN", "AE").str("USUBJID", "")
                .str("IDVAR", "AESPID").build();
        assertEquals(List.of(false), rows(CALL, pointer, blanks), "\"\" twice is a duplicate");
        assertEquals(List.of(true), rows(CALL, pointer, blankAndMissing),
                "\"\" and a missing are distinct components (Fix #249)");
        assertEquals(List.of(false), rows(KEEP, pointer, blanks),
                "keep_missings=true spells the default");
    }

    private static final String KEEP = "referenced_key_is_unique(RDOMAIN, key_variable=IDVAR,"
            + " keys=[USUBJID], keep_missings=true)";

    private static final String DROP = "referenced_key_is_unique(RDOMAIN, key_variable=IDVAR,"
            + " keys=[USUBJID], keep_missings=false)";

    /**
     * {@code PLAN-corej-engine-followups-0e} EF1 (b) (catalog Q158 / Q165): under
     * {@code keep_missings=false} a record whose key tuple has a blank component — the pointer
     * column ({@code AELNKID}) or a key ({@code USUBJID}), {@code ""} or a missing — takes part in
     * no relationship and is dropped before the uniqueness is judged (SDTMIG 3.4 RELREC p. 431: the
     * ONE declaration is over the records that carry a value of {@code IDVAR}). A populated
     * duplicate beside the blanks is still a duplicate.
     */
    @Test
    void keepMissingsFalseDropsARecordWhoseKeyHasABlankComponent()
    {
        IDataTable pointer = RealTableFixture.of("RELREC").str("RDOMAIN", "AE").str("USUBJID", "")
                .str("IDVAR", "AELNKID").build();
        // the 1153 pin's AE: A1 once, two records without a link id
        IDataTable blankLinks = RealTableFixture.of("AE").str("DOMAIN", "AE", "AE", "AE")
                .str("USUBJID", "001", "001", "001").str("AELNKID", "A1", "", "").build();
        assertEquals(List.of(false), rows(CALL, pointer, blankLinks),
                "the default: the two blank link ids form one key (Q5)");
        assertEquals(List.of(true), rows(DROP, pointer, blankLinks),
                "keep_missings=false: a record without a link id takes part in no relationship");
        IDataTable blankAndMissingLinks = RealTableFixture.of("AE").str("DOMAIN", "AE", "AE", "AE")
                .str("USUBJID", "001", "001", "001").str("AELNKID", "A1", "", null).build();
        assertEquals(List.of(true), rows(CALL, pointer, blankAndMissingLinks),
                "the default: \"\" and a missing are distinct components (Fix #249)");
        assertEquals(List.of(true), rows(DROP, pointer, blankAndMissingLinks),
                "keep_missings=false: both are blank (MISSING_OR_EMPTY) and dropped");
        IDataTable duplicateBesideBlanks = RealTableFixture.of("AE").str("DOMAIN", "AE", "AE", "AE")
                .str("USUBJID", "001", "001", "001").str("AELNKID", "A1", "A1", "").build();
        assertEquals(List.of(false), rows(DROP, pointer, duplicateBesideBlanks),
                "a populated duplicate beside the blanks is a duplicate under either policy");
        assertEquals(List.of(false), rows(CALL, pointer, duplicateBesideBlanks));
        // all-or-none (GMK §4 point 5): a blank USUBJID — a pooled SEND record (SENDIG 3.1.1 p.
        // 225, pooled records take no part in domain-to-domain relationships) — drops the record
        IDataTable pooled = RealTableFixture.of("AE").str("DOMAIN", "AE", "AE", "AE")
                .str("USUBJID", "", "", "001").str("AELNKID", "A1", "A1", "A1").build();
        assertEquals(List.of(false), rows(CALL, pointer, pooled),
                "the default: the two pooled records share the key (\"\", A1)");
        assertEquals(List.of(true), rows(DROP, pointer, pooled),
                "keep_missings=false: the pooled records are dropped, 001/A1 is unique");
        IDataTable pooledMissing = RealTableFixture.of("AE").str("DOMAIN", "AE", "AE")
                .str("USUBJID", null, null).str("AELNKID", "A1", "A1").build();
        assertEquals(List.of(true), rows(DROP, pointer, pooledMissing),
                "a missing key part is blank too (MISSING_OR_EMPTY)");
        // the drop never invents a duplicate: every record blank ⇒ nothing judged ⇒ unique
        IDataTable allBlank = RealTableFixture.of("AE").str("DOMAIN", "AE", "AE")
                .str("USUBJID", "001", "001").str("AELNKID", "", "").build();
        assertEquals(List.of(true), rows(DROP, pointer, allBlank));
    }


    /**
     * {@code keep_missings} is literal-only, as on every grouped function: a load error otherwise.
     */
    @Test
    void keepMissingsMustBeABooleanLiteral()
    {
        Rule column = load("referenced_key_is_unique(RDOMAIN, key_variable=IDVAR, keys=[USUBJID],"
                + " keep_missings=RELTYPE) == false");
        assertNotNull(column.getLoadError());
        assertTrue(
                column.getLoadError().contains("keep_missings")
                        && column.getLoadError().contains("boolean literal"),
                column.getLoadError());
        Rule quoted = load("referenced_key_is_unique(RDOMAIN, key_variable=IDVAR, keys=[USUBJID],"
                + " keep_missings=\\\"false\\\") == false");
        assertNotNull(quoted.getLoadError());
        assertTrue(quoted.getLoadError().contains("keep_missings"), quoted.getLoadError());
        Rule fine = load(DROP.replace("\"", "\\\"") + " == false");
        assertNull(fine.getLoadError(), fine.getLoadError());
        // J-a fold R2 LOW: the loader reads the BOUND slot, so a positional keep_missings is
        // judged like the keyword one — a column there is a load error, a literal works
        Rule positionalColumn = load(
                "referenced_key_is_unique(RDOMAIN, IDVAR, [USUBJID], RELTYPE) == false");
        assertNotNull(positionalColumn.getLoadError(), "a positional non-literal must not load");
        assertTrue(positionalColumn.getLoadError().contains("keep_missings"),
                positionalColumn.getLoadError());
        Rule positionalFalse = load(
                "referenced_key_is_unique(RDOMAIN, IDVAR, [USUBJID], false) == false");
        assertNull(positionalFalse.getLoadError(), positionalFalse.getLoadError());
        IDataTable pointer = RealTableFixture.of("RELREC").str("RDOMAIN", "AE").str("USUBJID", "")
                .str("IDVAR", "AELNKID").build();
        IDataTable blankLinks = RealTableFixture.of("AE").str("DOMAIN", "AE", "AE", "AE")
                .str("USUBJID", "001", "001", "001").str("AELNKID", "A1", "", "").build();
        assertEquals(List.of(true),
                rows("referenced_key_is_unique(RDOMAIN, IDVAR, [USUBJID], false)", pointer,
                        blankLinks),
                "positional false is the dropping policy");
    }


    /**
     * The {@code CDISC-CG9702} / {@code COREJ-SDTM-1153} Check with {@code keep_missings=false} on
     * the {@code COREJ-SDTM-1153-valid_empty_key-RELREC} pin's tables: AE declared ONE on
     * {@code AELNKID}, A1 once, two AE records of the same subject without a link id — no finding
     * (the IG-true pin); the default policy reports the ONE row (the Q158 defect).
     */
    @Test
    void theCorpusShapeWithKeepMissingsFalseIsSilentOnThePinsTables()
    {
        IDataTable relrec = RealTableFixture.of("RELREC").str("STUDYID", "S1", "S1")
                .str("RDOMAIN", "AE", "FA").str("USUBJID", "", "")
                .str("IDVAR", "AELNKID", "FALNKGRP").str("IDVARVAL", "", "")
                .str("RELTYPE", "ONE", "MANY").str("RELID", "R1", "R1").build();
        IDataTable ae = RealTableFixture.of("AE").str("STUDYID", "S1", "S1", "S1")
                .str("DOMAIN", "AE", "AE", "AE").str("USUBJID", "001", "001", "001")
                .lng("AESEQ", 1L, 2L, 3L).str("AETERM", "RASH", "HEADACHE", "NAUSEA")
                .str("AELNKID", "A1", "", "").build();
        IDataTable fa = RealTableFixture.of("FA").str("STUDYID", "S1", "S1")
                .str("DOMAIN", "FA", "FA").str("USUBJID", "001", "001").lng("FASEQ", 1L, 2L)
                .str("FALNKGRP", "A1", "A1").build();
        ReferencedRecordCountTest.Inventory inventory = new ReferencedRecordCountTest.Inventory(
                relrec, ae, fa);
        Rule fixed = load("RELTYPE == \\\"ONE\\\" and " + DROP.replace("\"", "\\\"") + " == false");
        assertNull(fixed.getLoadError(), fixed.getLoadError());
        RuleExecutionResult silent = RuleRunnerCalls.execute(fixed, relrec, inventory);
        assertEquals(RuleExecutionStatus.EXECUTED, silent.getStatus(), silent.getStatusMessage());
        assertEquals(List.of(), silent.getViolations(), "the IG-true pin: no finding");
        Rule shipped = load(
                "RELTYPE == \\\"ONE\\\" and " + CALL.replace("\"", "\\\"") + " == false");
        RuleExecutionResult reported = RuleRunnerCalls.execute(shipped, relrec, inventory);
        assertEquals(List.of("R1"),
                reported.getViolations().stream().map(f -> f.getValues().get("RELID")).toList(),
                "the default policy (Q5) reports the ONE row — the Q158 defect the switch fixes");
    }


    @Test
    void aSplitFamilyIsJudgedAsTheOneDomainItIs()
    {
        // R5 P6-M2 (SDTMIG: a split domain is ONE domain — --SEQ / --SPID uniqueness spans its
        // split datasets; referenced_record_count already sums across them): the family's keys
        // are folded across every member
        IDataTable lbch = RealTableFixture.of("lbch").str("DOMAIN", "LB", "LB")
                .str("USUBJID", "A", "A").str("LBSPID", "1", "2").build();
        IDataTable lbhe = RealTableFixture.of("lbhe").str("DOMAIN", "LB", "LB")
                .str("USUBJID", "A", "A").str("LBSPID", "3", "3").build();
        IDataTable pointer = RealTableFixture.of("RELREC").str("RDOMAIN", "LB").str("USUBJID", "")
                .str("IDVAR", "LBSPID").build();
        assertEquals(List.of(false), rows(CALL, pointer, lbch, lbhe),
                "a duplicate inside one member of the family");
        IDataTable lbchSeq = RealTableFixture.of("lbch").str("DOMAIN", "LB").str("USUBJID", "A")
                .lng("LBSEQ", 1L).build();
        IDataTable lbheSeq = RealTableFixture.of("lbhe").str("DOMAIN", "LB").str("USUBJID", "A")
                .lng("LBSEQ", 1L).build();
        IDataTable seqPointer = RealTableFixture.of("RELREC").str("RDOMAIN", "LB")
                .str("USUBJID", "").str("IDVAR", "LBSEQ").build();
        assertEquals(List.of(false), rows(CALL, seqPointer, lbchSeq, lbheSeq),
                "LBSEQ 1 of subject A in two members: not unique in the domain");
        IDataTable lbheOther = RealTableFixture.of("lbhe").str("DOMAIN", "LB").str("USUBJID", "A")
                .lng("LBSEQ", 2L).build();
        assertEquals(List.of(true), rows(CALL, seqPointer, lbchSeq, lbheOther));
    }


    @Test
    void theCorpusShapeOfRowGFiresOnTheDeclarationRowsOnly()
    {
        Rule rule = load("RELTYPE == \\\"ONE\\\" and " + CALL.replace("\"", "\\\"") + " == false");
        assertNull(rule.getLoadError(), rule.getLoadError());
        RuleExecutionResult result = RuleRunnerCalls.execute(rule, relrec(),
                new ReferencedRecordCountTest.Inventory(relrec(), ae(), dm()));
        assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(), result.getStatusMessage());
        assertEquals(List.of("1", "7"),
                result.getViolations().stream().map(f -> f.getValues().get("RELID")).toList());
    }


    @Test
    void aQuotedKeyIsALoadError()
    {
        Rule quoted = load(
                "referenced_key_is_unique(RDOMAIN, key_variable=IDVAR, keys=[\\\"USUBJID\\\"]) == false");
        assertNotNull(quoted.getLoadError());
    }


    /**
     * CJ-2 W5 (RETVAL): the row-read parts of a call are every argument but the {@code keys} slot —
     * positional 2 or the keyword — in order, the keyword values after the arguments.
     */
    @Test
    void withoutKeysDropsExactlyTheKeysSlot()
    {
        net.cumba.corej.core.expr.ast.Expr.Call positional = (net.cumba.corej.core.expr.ast.Expr.Call) CheckExpressionParser
                .parse("referenced_key_is_unique(RDOMAIN, IDVAR, [USUBJID])");
        assertEquals(List.of("dataset", "key_variable"), ReferencedKeyUniqueness
                .withoutKeys(positional, List.of("dataset", "key_variable", "keys")));
        net.cumba.corej.core.expr.ast.Expr.Call keyword = (net.cumba.corej.core.expr.ast.Expr.Call) CheckExpressionParser
                .parse("referenced_key_is_unique(RDOMAIN, IDVAR, keys=[USUBJID])");
        assertEquals(List.of("dataset", "key_variable"), ReferencedKeyUniqueness
                .withoutKeys(keyword, List.of("dataset", "key_variable", "keys")));
    }


    /**
     * CJ-2 W6 (LOGIC, {@code withoutKeys}): a {@code key_variable} written as a keyword is a read
     * of the row like any argument — only the {@code keys} slot is dropped.
     */
    @Test
    void withoutKeysKeepsAKeywordKeyVariable()
    {
        net.cumba.corej.core.expr.ast.Expr.Call call = (net.cumba.corej.core.expr.ast.Expr.Call) CheckExpressionParser
                .parse("referenced_key_is_unique(RDOMAIN, key_variable=IDVAR, keys=[USUBJID])");
        assertEquals(List.of("dataset", "key_variable"), ReferencedKeyUniqueness.withoutKeys(call,
                List.of("dataset", "key_variable", "keys")));
    }


    /**
     * CJ-2 W6 (NULL, {@code verdict}): the candidate form of {@code key_variable} resolves its
     * template against the referenced dataset ({@code --SEQ} is {@code AESEQ} on AE), and that
     * column joins the tuple — subject A's two records are unique by their sequence.
     */
    @Test
    void aCandidateKeyVariableIsResolvedAgainstTheReferencedDataset()
    {
        IDataTable ae = RealTableFixture.of("AE").str("DOMAIN", "AE", "AE", "AE")
                .str("USUBJID", "A", "A", "B").lng("AESEQ", 1L, 2L, 1L).build();
        IDataTable pointer = RealTableFixture.of("RELREC").str("RDOMAIN", "AE").str("USUBJID", "")
                .build();
        assertEquals(List.of(true),
                rows("referenced_key_is_unique(RDOMAIN, key_variable=[\"--SEQ\"], keys=[USUBJID])",
                        pointer, ae));
        assertEquals(List.of(false),
                rows("referenced_key_is_unique(RDOMAIN, key_variable=[\"--NOPE\"], keys=[USUBJID])",
                        pointer, ae),
                "no candidate carried: USUBJID alone repeats");
    }


    /**
     * CJ-2 W7 (IDX): the parts index advances by one per keyword whatever its name — with
     * {@code keys=} written BEFORE {@code key_variable=}, the kept keyword value is the third part,
     * never an earlier one.
     */
    @Test
    void withoutKeysAdvancesPastAKeysKeywordWrittenFirst()
    {
        net.cumba.corej.core.expr.ast.Expr.Call call = (net.cumba.corej.core.expr.ast.Expr.Call) CheckExpressionParser
                .parse("referenced_key_is_unique(RDOMAIN, keys=[USUBJID], key_variable=IDVAR)");
        assertEquals(List.of("keys", "key_variable"), List.copyOf(call.kwargs().keySet()),
                "premise: the keywords in the written order");
        assertEquals(List.of("dataset", "key_variable"), ReferencedKeyUniqueness.withoutKeys(call,
                List.of("dataset", "keys", "key_variable")));
    }
}
