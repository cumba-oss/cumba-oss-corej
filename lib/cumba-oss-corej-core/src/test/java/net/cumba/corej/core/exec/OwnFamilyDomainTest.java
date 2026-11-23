package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ExpressionPrinter;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * {@code PLAN-engine-gap-split-domain-family-seq} SDF-T3 / T4 / T5 (EG-P1-1): a grouped reader's
 * {@code domain="--"} names the evaluated dataset's own domain family — SDTMIG <i>Splitting
 * Domains</i> rule 3, <i>"--SEQ must be unique within USUBJID for all records across all the split
 * datasets"</i> — and is the one {@code domain=} spelling under which {@code --} columns are
 * admitted (rule 2: every member uses the value of DOMAIN as its prefix). Real tables, a real
 * inventory resolver, the real loader / specialiser / runner.
 */
class OwnFamilyDomainTest
{

    // -----------------------------------------------------------------------
    // fixtures
    // -----------------------------------------------------------------------

    /** An inventory over named tables, with optional Define declarations and a walk counter. */
    private static final class Inventory implements DatasetResolver.WithInventory
    {

        private final Map<String, IDataTable> tables = new LinkedHashMap<>();

        private final Map<String, String> declared = new LinkedHashMap<>();

        final AtomicInteger walks = new AtomicInteger();

        Inventory(IDataTable... aTables)
        {
            for (IDataTable t : aTables)
            {
                tables.put(t.getMetaData().getName().toUpperCase(java.util.Locale.ROOT), t);
            }
        }


        Inventory declare(String aMember, String aDomain)
        {
            declared.put(aMember, aDomain);
            return this;
        }


        @Override
        public @Nullable IDataTable resolve(String aName)
        {
            return tables.get(aName.toUpperCase(java.util.Locale.ROOT));
        }


        @Override
        public Set<String> availableDatasets()
        {
            walks.incrementAndGet();
            return tables.keySet();
        }


        @Override
        public @Nullable String declaredDomainOf(String aMemberName)
        {
            return declared.get(aMemberName.toUpperCase(java.util.Locale.ROOT));
        }
    }

    private static IDataTable lb(String aName, String aDomain, String aSubject, Long... aSeq)
    {
        String[] domain = new String[aSeq.length];
        String[] subject = new String[aSeq.length];
        String[] testcd = new String[aSeq.length];
        for (int i = 0; i < aSeq.length; i++)
        {
            domain[i] = aDomain;
            subject[i] = aSubject;
            testcd[i] = aName + i;
        }
        return RealTableFixture.of(aName).str("DOMAIN", domain).str("USUBJID", subject)
                .lng("LBSEQ", aSeq).str("LBTESTCD", testcd).build();
    }


    private static long rows(IDataTable aTable)
    {
        return aTable.getMetaData().getRowCount();
    }


    private static IDataTable family(DatasetResolver aResolver, IDataTable aPrimary)
    {
        DomainResolution r = SplitDomainResolution.resolveOwnFamily(aResolver, aPrimary, "T");
        return assertInstanceOf(DomainResolution.Table.class, r, String.valueOf(r)).table();
    }


    private static Rule rule(String aBindings, String aCheck)
    {
        try
        {
            Rule rule = RulePackageLoader
                    .loadFromString("{\"rules\":{\"X-1\":{" + "\"Core\":{\"Id\":\"X-1\"},"
                            + "\"Bindings\":[" + aBindings + "]," + "\"Check\":{\"expression\":\""
                            + aCheck + "\"}," + "\"Outcome\":{\"Message\":\"m\"}}}}")
                    .getRules().get("X-1");
            assertNotNull(rule);
            return rule;
        }
        catch (Exception e)
        {
            throw new IllegalArgumentException(e);
        }
    }


    private static String binding(String aName, String aExpr)
    {
        return "{\"name\":\"" + aName + "\",\"expression\":\"" + aExpr + "\"}";
    }

    private static final String Q = "\\\"";

    /** The class-wide 3403 Check of the plan (section 3, proposed YAML). */
    private static Rule seqAcrossSplit()
    {
        return rule(
                binding("$union_n",
                        "record_count(domain=" + Q + "--" + Q + ", group=[USUBJID, --SEQ])") + ","
                        + binding("$own_n", "record_count(group=[USUBJID, --SEQ])"),
                "not empty(USUBJID) and not empty(--SEQ) and $union_n > $own_n");
    }


    private static RuleExecutionResult run(Rule aRule, IDataTable aPrimary,
            DatasetResolver aResolver)
    {
        return RuleRunnerCalls.execute(aRule, aPrimary, aResolver,
                DatasetIdentity.domainPrefix(aPrimary));
    }

    // -----------------------------------------------------------------------
    // SDF-T3: who is in the family
    // -----------------------------------------------------------------------


    @Test
    void aSplitDomainsMembersFormTheFamily()
    {
        IDataTable lbch = lb("LBCH", "LB", "S1", 1L, 2L);
        IDataTable lbhe = lb("LBHE", "LB", "S1", 2L);
        IDataTable ae = RealTableFixture.of("AE").str("DOMAIN", "AE").str("USUBJID", "S1").build();
        Inventory inv = new Inventory(lbch, lbhe, ae);
        assertEquals(3, rows(family(inv, lbch)));
        assertEquals(3, rows(family(inv, lbhe)));
    }


    @Test
    void theExactlyNamedMemberIsOneMemberAmongSeveral()
    {
        // SDF-D5 (planted control (b): the exact-first shape answers LB alone)
        IDataTable lbx = lb("LB", "LB", "S1", 1L);
        IDataTable lbch = lb("LBCH", "LB", "S1", 1L, 2L);
        Inventory inv = new Inventory(lbx, lbch);
        assertEquals(3, rows(family(inv, lbch)));
        assertEquals(3, rows(family(inv, lbx)));
        // SDF-D6: the literal two-character arm stays exact-first
        assertSame(lbx, SplitDomainResolution.resolveTableOrThrow(inv, "LB", "T"));
    }


    @Test
    void aDomainlessMemberTheDefineDeclaresJoinsItsFamily()
    {
        // RV-P57 MED-2: the key is the TWO-argument cdiscDomainOf (red on a one-argument key:
        // LBCH would key LBCH and find no family)
        IDataTable lbch = RealTableFixture.of("LBCH").str("USUBJID", "S1", "S1")
                .lng("LBSEQ", 1L, 2L).build();
        IDataTable lbhe = lb("LBHE", "LB", "S1", 2L);
        Inventory inv = new Inventory(lbch, lbhe).declare("LBCH", "LB");
        assertEquals(3, rows(family(inv, lbch)));
    }


    @Test
    void aFamilyWithoutTheEvaluatedDatasetIsInvalid()
    {
        IDataTable lbhe = lb("LBHE", "LB", "S1", 2L);
        IDataTable outsider = lb("LBCH", "LB", "S1", 1L);
        DomainResolution r = SplitDomainResolution.resolveOwnFamily(new Inventory(lbhe), outsider,
                "T");
        DomainResolution.Invalid invalid = assertInstanceOf(DomainResolution.Invalid.class, r);
        assertTrue(invalid.message().contains("does not contain it"), invalid.message());
        assertTrue(invalid.message().endsWith("; the domain cannot be joined"), invalid.message());
    }


    @Test
    void aLoneDatasetIsItsOwnFamilyAndNoInventoryIsThePrimaryAlone()
    {
        IDataTable ae = RealTableFixture.of("AE").str("DOMAIN", "AE").str("USUBJID", "S1").build();
        IDataTable dm = RealTableFixture.of("DM").str("DOMAIN", "DM").str("USUBJID", "S1").build();
        assertSame(ae, family(new Inventory(ae, dm), ae));
        assertSame(ae, family(name -> null, ae));
    }


    @Test
    void anApFamilyUnionsByItsDomainCells()
    {
        // SDF-D10: no length bound - an AP family (APMH1 + APMH2, DOMAIN = APMH) unions
        IDataTable apmh1 = RealTableFixture.of("APMH1").str("DOMAIN", "APMH").str("APID", "P1")
                .build();
        IDataTable apmh2 = RealTableFixture.of("APMH2").str("DOMAIN", "APMH", "APMH")
                .str("APID", "P1", "P2").build();
        assertEquals(3, rows(family(new Inventory(apmh1, apmh2), apmh1)));
    }


    @Test
    void aSuppPrimaryReadsItsSupplementalFamilyAndAKeylessOneIsKeyedApart()
    {
        IDataTable suppae1 = RealTableFixture.of("SUPPAE1").str("RDOMAIN", "AE")
                .str("USUBJID", "S1").build();
        IDataTable suppae2 = RealTableFixture.of("SUPPAE2").str("RDOMAIN", "AE", "AE")
                .str("USUBJID", "S1", "S2").build();
        // RV-P57 LOW-8: a SUPP member without RDOMAIN has no family key - the dom: arm
        IDataTable keyless = RealTableFixture.of("SUPPAE3").str("USUBJID", "S9").build();
        Inventory inv = new Inventory(suppae1, suppae2, keyless);
        // the keyless member first: its dom: walk (by cdiscDomainOf) must not answer the supp:
        // family read after it (one key namespace would hand SUPPAE1 the dom: memo)
        IDataTable domArm = family(inv, keyless);
        // RV-P57T2 LOW-4: the exact count. dom:SUPPAE walks the members whose cdiscDomainOf is
        // SUPPAE - no DOMAIN cell, so the name rule (SUPPAE1 / SUPPAE2 / SUPPAE3 -> SUPPAE): all
        // three, 1 + 2 + 1 rows. supp:SUPPAE keys by RDOMAIN: SUPPAE1 + SUPPAE2 only, 3 rows. One
        // shared namespace would hand the second read the first one's 4.
        assertEquals(4, rows(domArm), "dom:SUPPAE: SUPPAE1 + SUPPAE2 + SUPPAE3 by their names");
        assertEquals(3, rows(family(inv, suppae1)), "SUPPAE1 + SUPPAE2 by RDOMAIN");
    }


    @Test
    void aTypeClashAcrossMembersIsInvalid()
    {
        IDataTable lbch = lb("LBCH", "LB", "S1", 1L);
        IDataTable lbhe = RealTableFixture.of("LBHE").str("DOMAIN", "LB").str("USUBJID", "S1")
                .str("LBSEQ", "1").str("LBTESTCD", "X").build();
        DomainResolution r = SplitDomainResolution.resolveOwnFamily(new Inventory(lbch, lbhe), lbch,
                "T");
        DomainResolution.Invalid invalid = assertInstanceOf(DomainResolution.Invalid.class, r);
        assertTrue(invalid.message().endsWith("; the domain cannot be joined"), invalid.message());
    }


    @Test
    void oneWalkPerFamilyPerRun()
    {
        // RV-P57 LOW-7: memoised per (resolver, dom:/supp: key)
        IDataTable lbch = lb("LBCH", "LB", "S1", 1L);
        IDataTable lbhe = lb("LBHE", "LB", "S1", 2L);
        Inventory inv = new Inventory(lbch, lbhe);
        family(inv, lbch);
        int afterFirst = inv.walks.get();
        family(inv, lbch);
        family(inv, lbhe);
        assertEquals(afterFirst, inv.walks.get(), "the family is walked once per run");
    }

    // -----------------------------------------------------------------------
    // SDF-T4: the grouped readers load and answer the family
    // -----------------------------------------------------------------------


    @Test
    void theSeqAcrossSplitCheckFiresOnTheCrossFilePairOnly()
    {
        // red before the fix: load ERROR "does not resolve `--` ... under domain="
        Rule rule = seqAcrossSplit();
        assertNull(rule.getLoadError(), rule.getLoadError());
        IDataTable lbch = lb("LBCH", "LB", "S1", 1L, 2L, 3L);
        IDataTable lbhe = lb("LBHE", "LB", "S1", 2L, 4L);
        Inventory inv = new Inventory(lbch, lbhe);
        RuleExecutionResult onLbch = run(rule, lbch, inv);
        assertEquals(RuleExecutionStatus.EXECUTED, onLbch.getStatus(), onLbch.getStatusMessage());
        assertEquals(1, onLbch.getViolations().size(), "LBCH row 2 shares LBSEQ 2 with LBHE");
        assertEquals(2, onLbch.getViolations().get(0).getRowNumber(), "1-based");
        RuleExecutionResult onLbhe = run(rule, lbhe, inv);
        assertEquals(1, onLbhe.getViolations().size());
        assertEquals(1, onLbhe.getViolations().get(0).getRowNumber());
        // a within-file duplicate alone stays silent here ($union_n = $own_n): COREJ-SDTM-1501's
        IDataTable ae = RealTableFixture.of("AE").str("DOMAIN", "AE", "AE")
                .str("USUBJID", "S1", "S1").lng("AESEQ", 1L, 1L).build();
        assertEquals(0, run(rule, ae, new Inventory(ae)).getViolations().size());
    }


    @Test
    void theOtherGroupedReadersLoadAndReadTheFamily()
    {
        IDataTable lbch = lb("LBCH", "LB", "S1", 1L, 2L);
        IDataTable lbhe = lb("LBHE", "LB", "S1", 7L);
        Inventory inv = new Inventory(lbch, lbhe);
        Rule max = rule(binding("$m", "max(--SEQ, domain=" + Q + "--" + Q + ", group=[USUBJID])"),
                "$m == 7");
        assertNull(max.getLoadError(), max.getLoadError());
        assertEquals(2, run(max, lbch, inv).getViolations().size(), "the family's max is 7");
        Rule distinct = rule(
                binding("$d", "distinct(--TESTCD, domain=" + Q + "--" + Q + ", group=[USUBJID])"),
                Q + "LBHE0" + Q + " in $d");
        assertNull(distinct.getLoadError(), distinct.getLoadError());
        assertEquals(2, run(distinct, lbch, inv).getViolations().size(), "LBHE's test code");
        Rule readValue = rule(
                binding("$r",
                        "read_value(--TESTCD, domain=" + Q + "--" + Q
                                + ", filter=(LBSEQ == 7), mode=" + Q + "FIRST" + Q + ")"),
                "$r == " + Q + "LBHE0" + Q);
        assertNull(readValue.getLoadError(), readValue.getLoadError());
        // a dataset-level Check reports once; it fires only if the value came from LBHE
        assertEquals(1, run(readValue, lbch, inv).getViolations().size(), "read from LBHE");
    }


    /** LBCH (CHEMISTRY) + LBHE (HEMATOLOGY), one subject, both DOMAIN = LB. */
    private static IDataTable[] categorised()
    {
        IDataTable lbch = RealTableFixture.of("LBCH").str("DOMAIN", "LB", "LB")
                .str("USUBJID", "S1", "S1").lng("LBSEQ", 1L, 2L).str("LBTESTCD", "ALT", "AST")
                .str("LBCAT", "CHEMISTRY", "CHEMISTRY").build();
        IDataTable lbhe = RealTableFixture.of("LBHE").str("DOMAIN", "LB").str("USUBJID", "S1")
                .lng("LBSEQ", 3L).str("LBTESTCD", "HGB").str("LBCAT", "HEMATOLOGY").build();
        return new IDataTable[]
        {
                lbch, lbhe
        };
    }


    @Test
    void aDashDashFilterUnderTheOwnFamilyIsAdmittedByEveryReader()
    {
        // RV-P57T2 MED-1: filter= resolves -- as the target and group= do under domain="--"
        // (SDF-D8 "exactly as without domain="). read_value refused it at load (red first);
        // record_count admitted it already (GroupedAggregate.columnName), now pinned.
        IDataTable[] t = categorised();
        Inventory inv = new Inventory(t);
        Rule readValue = rule(
                binding("$r",
                        "read_value(--TESTCD, domain=" + Q + "--" + Q + ", filter=(--CAT == " + Q
                                + "HEMATOLOGY" + Q + "), mode=" + Q + "FIRST" + Q + ")"),
                "$r == " + Q + "HGB" + Q);
        assertNull(readValue.getLoadError(), readValue.getLoadError());
        RuleExecutionResult onLbch = run(readValue, t[0], inv);
        assertEquals(RuleExecutionStatus.EXECUTED, onLbch.getStatus(), onLbch.getStatusMessage());
        assertEquals(1, onLbch.getViolations().size(), "LBCH reads LBHE's HGB through the family");
        Rule count = rule(
                binding("$n", "record_count(domain=" + Q + "--" + Q
                        + ", group=[USUBJID], filter=(--CAT == " + Q + "HEMATOLOGY" + Q + "))"),
                "$n == 1");
        assertNull(count.getLoadError(), count.getLoadError());
        RuleExecutionResult counted = run(count, t[0], inv);
        assertEquals(RuleExecutionStatus.EXECUTED, counted.getStatus(), counted.getStatusMessage());
        assertEquals(2, counted.getViolations().size(),
                "both LBCH rows: S1 has one HEMATOLOGY row");
        // a literal domain keeps the refusal in filter= for both readers (controls)
        for (String expr : List.of(
                "read_value(--TESTCD, domain=" + Q + "LB" + Q + ", filter=(--CAT == " + Q + "X" + Q
                        + "), mode=" + Q + "FIRST" + Q + ")",
                "read_value(LBTESTCD, domain=" + Q + "LB" + Q + ", filter=(--CAT == " + Q + "X" + Q
                        + "), mode=" + Q + "FIRST" + Q + ")",
                "record_count(domain=" + Q + "LB" + Q + ", group=[USUBJID], filter=(--CAT == " + Q
                        + "X" + Q + "))"))
        {
            assertNotNull(rule(binding("$v", expr), "$v == 1").getLoadError(),
                    "expected a load error for " + expr);
        }
    }


    @Test
    void aSplicedSortKeyUnderTheOwnFamilyIsAdmittedAsInGroup()
    {
        // RV-P57T2 LOW-1: sequence's by= run-time splice passes the own-family flag as group=
        // does (red first: GroupSplice.splicedName refused --DTC "under domain=", the rule
        // ERRORed). The key is a run-time value (a cell, as SequenceQualifiedSpliceTest), so no
        // load-time reader or the specialiser sees a written --DTC.
        IDataTable lbch = RealTableFixture.of("LBCH").str("DOMAIN", "LB", "LB")
                .str("USUBJID", "S1", "S1").lng("LBSEQ", 1L, 2L)
                .str("LBDTC", "2020-01-01", "2020-01-03").str("KEYNAME", "--DTC", "--DTC").build();
        IDataTable lbhe = RealTableFixture.of("LBHE").str("DOMAIN", "LB").str("USUBJID", "S1")
                .lng("LBSEQ", 3L).str("LBDTC", "2020-01-02").str("KEYNAME", "--DTC").build();
        Inventory inv = new Inventory(lbch, lbhe);
        // by LBDTC across the family the sequence is 1, 3, 2: not increasing on every S1 row
        Rule premise = rule(binding("$x", "1"), "not is_increasing(sequence(--SEQ, domain=" + Q
                + "--" + Q + ", group=[USUBJID], by=[--DTC]))");
        assertNull(premise.getLoadError(), premise.getLoadError());
        RuleExecutionResult byWritten = run(premise, lbch, inv);
        assertEquals(RuleExecutionStatus.EXECUTED, byWritten.getStatus(),
                byWritten.getStatusMessage());
        assertEquals(2, byWritten.getViolations().size(), "premise: the written by=[--DTC]");
        Rule spliced = rule(binding("$k", "distinct(KEYNAME)"),
                "not is_increasing(sequence(--SEQ, domain=" + Q + "--" + Q
                        + ", group=[USUBJID], by=$k))");
        assertNull(spliced.getLoadError(), spliced.getLoadError());
        RuleExecutionResult bySplice = run(spliced, lbch, inv);
        assertEquals(RuleExecutionStatus.EXECUTED, bySplice.getStatus(),
                bySplice.getStatusMessage());
        assertEquals(2, bySplice.getViolations().size(), "by=$k sorts as by=[--DTC]");
        // the group= splice of the same value was admitted already (spliceGroup): the control
        Rule group = rule(binding("$k", "distinct(KEYNAME)"),
                "record_count(domain=" + Q + "--" + Q + ", group=[USUBJID, $k]) == 1");
        assertNull(group.getLoadError(), group.getLoadError());
        RuleExecutionResult grouped = run(group, lbch, inv);
        assertEquals(RuleExecutionStatus.EXECUTED, grouped.getStatus(), grouped.getStatusMessage());
        assertEquals(2, grouped.getViolations().size(), "each LBDTC is one record of the family");
    }


    @Test
    void aFunctionPartOfTheOwnFamilyIsLabelledWithTheFamilysDomainCode()
    {
        // RV-P57T2 LOW-2: a DOMAIN-less LBCH the Define declares LB, beside LBHE. The family is
        // keyed on the two-argument cdiscDomainOf (LB); the merge part named it by the
        // one-argument code (LBCH, the name rule) while its source was the union LB.
        IDataTable lbch = RealTableFixture.of("LBCH").str("USUBJID", "S1", "S1")
                .lng("LBSEQ", 1L, 2L).build();
        IDataTable lbhe = lb("LBHE", "LB", "S1", 2L);
        Inventory inv = new Inventory(lbch, lbhe).declare("LBCH", "LB");
        RuleExecutionResult r = RuleRunnerCalls.execute(seqAcrossSplit(), lbch, inv,
                net.cumba.corej.core.metadata.CdiscDomainResolver.cdiscDomainOf(lbch, inv));
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
        assertEquals(1, r.getViolations().size(), "LBCH row 2 shares LBSEQ 2 with LBHE");
        net.cumba.datatable.report.FindingMerge merge = Objects.requireNonNull(r.getMerge(),
                "a keyed record_count is a function part");
        net.cumba.datatable.report.FindingMergePart part = merge.getParts().stream()
                .filter(p -> p.getQualifier().startsWith("record_count:")).findFirst()
                .orElseThrow();
        assertEquals("record_count:LB", part.getQualifier());
        assertEquals("LB", part.getDataset());
        assertEquals(List.of("LBCH", "LBHE"), part.getMembers(), "the union's members");
    }


    @Test
    void aSplicedDashDashNameUnderTheOwnFamilyIsAdmitted()
    {
        // a $k: "--SEQ" written name, inlined by the specialiser under domain="--" (red first:
        // refused / not inlined under domain=)
        Rule rule = rule(
                binding("$k", Q + "--SEQ" + Q) + ","
                        + binding("$union_n",
                                "record_count(domain=" + Q + "--" + Q + ", group=[USUBJID, $k])")
                        + "," + binding("$own_n", "record_count(group=[USUBJID, $k])"),
                "$union_n > $own_n");
        assertNull(rule.getLoadError(), rule.getLoadError());
        IDataTable lbch = lb("LBCH", "LB", "S1", 1L, 2L);
        IDataTable lbhe = lb("LBHE", "LB", "S1", 2L);
        RuleExecutionResult r = run(rule, lbch, new Inventory(lbch, lbhe));
        assertEquals(RuleExecutionStatus.EXECUTED, r.getStatus(), r.getStatusMessage());
        assertEquals(1, r.getViolations().size());
    }


    @Test
    void aLiteralDomainAndAQualifiedDashDashStayRefused()
    {
        // controls (SDF-D4 / D8): a literal domain= with --SEQ, a qualified DM.--SEQ - with or
        // without domain="--" - keep their load errors
        for (String expr : List.of(
                "record_count(domain=" + Q + "LB" + Q + ", group=[USUBJID, --SEQ])",
                "record_count(domain=" + Q + "--" + Q + ", group=[DM.--SEQ])",
                "record_count(domain=DM, group=[DM.--SEQ])"))
        {
            Rule rule = rule(binding("$v", expr), "$v > 1");
            assertNotNull(rule.getLoadError(), "expected a load error for " + expr);
        }
    }

    // -----------------------------------------------------------------------
    // SDF-T5: bind time
    // -----------------------------------------------------------------------


    private static String specialised(String aCheck, IDataTable aPrimary)
    {
        Rule rule = rule(binding("$x", "1"), aCheck);
        assertNull(rule.getLoadError(), rule.getLoadError());
        Rule s = Objects.requireNonNull(
                RuleSpecialiser.specialise(rule, aPrimary, DatasetIdentity.domainPrefix(aPrimary)));
        return ExpressionPrinter.print(Objects.requireNonNull(s.getCheckExpr()));
    }


    @Test
    void theSpecialiserKeepsABareDashDashAtTheGroupedReadersDomainSlot()
    {
        // red before the fix: LB / MH / "" after specialisation
        IDataTable lbch = lb("LBCH", "LB", "S1", 1L);
        IDataTable apmh = RealTableFixture.of("APMH").str("DOMAIN", "APMH").str("APID", "P1")
                .build();
        IDataTable suppae = RealTableFixture.of("SUPPAE").str("RDOMAIN", "AE").str("USUBJID", "S1")
                .build();
        for (IDataTable t : List.of(lbch, apmh, suppae))
        {
            String out = specialised("record_count(domain=" + Q + "--" + Q + ") > 1", t);
            assertTrue(out.contains("domain=\"--\""), t.getMetaData().getName() + ": " + out);
        }
        // every other value of the slot is handled as before: SUPP-- is resolved at run time
        // (GroupedAggregate.datasetName), the specialiser leaves it
        String supp = specialised("record_count(domain=" + Q + "SUPP--" + Q + ") > 1", lbch);
        assertTrue(supp.contains("domain=\"SUPP--\""), supp);
        // a plain STRING name slot keeps the variable prefix (SDF-D7, documented): MH on APMH
        String cdvm = ExpressionPrinter.print(ExprPrefixResolver.resolve(
                CheckExpressionParser
                        .parse("cross_dataset_variable_metadata(\"label\", domain=\"--\")"),
                "MH", "APMH"));
        assertTrue(cdvm.contains("domain=\"MH\""), cdvm);
        // the same value check at the resolver: the grouped reader's slot keeps it
        String rc = ExpressionPrinter.print(ExprPrefixResolver.resolve(
                CheckExpressionParser.parse("record_count(domain=\"--\", group=[USUBJID])"), "MH",
                "APMH"));
        assertTrue(rc.contains("domain=\"--\""), rc);
    }


    @Test
    void aBareDashDashAtAnUnspecialisedDatasetPositionIsTheDomainCode()
    {
        // red before the fix: the table name LBCH (resolveWildcard)
        assertEquals("LB",
                DatasetIdentity.resolveDatasetWildcard("--", lb("LBCH", "LB", "S1", 1L)));
        IDataTable suppae1 = RealTableFixture.of("SUPPAE1").str("RDOMAIN", "AE")
                .str("USUBJID", "S1").build();
        assertEquals("SUPPAE", DatasetIdentity.resolveDatasetWildcard("--", suppae1));
        List<String> unchanged = new ArrayList<>();
        unchanged.add(DatasetIdentity.resolveDatasetWildcard("SUPP--", lb("LBCH", "LB", "S1", 1L)));
        assertEquals(List.of("SUPPLB"), unchanged);
    }
}
