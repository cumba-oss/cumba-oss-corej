package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import net.cumba.corej.core.expr.CheckToExpr;
import net.cumba.corej.core.model.Rule;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * EC-36 end-to-end: {@code --} in a <em>variable name</em> resolves through Python's
 * {@code wildcard_replacement}, not the CDISC domain code.
 *
 * <p>
 * Before EC-36 an AP dataset resolved {@code --TERM} to {@code APMHTERM} — a column that cannot
 * exist, because an AP dataset carries parent-prefixed variables — so the rule was skipped by the
 * {@code Scope.Variables} gate and reported nothing. A SUPP dataset was worse: the engine disagreed
 * with itself, {@code resolvePrefixes} yielding {@code AEQNAM} and {@code resolveTemplate}
 * {@code SUPPAEQNAM}, where the real column is {@code QNAM}.
 * </p>
 */
@ExtendWith(MockitoExtension.class)
class WildcardPrefixResolutionTest
{

    private static final YAMLMapper MAPPER = (YAMLMapper) YAMLMapper.builder().build()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private static Rule rule(String yaml) throws Exception
    {
        Rule r = MAPPER.readValue(yaml, Rule.class);
        // The legacy evaluator was retired (PLAN-legacy-engine-removal): a rule reaches the row
        // engine only with a compiled native expression, which the package loader normally
        // supplies. Hand-built test rules must compile it themselves.
        r.setCheckExpr(CheckToExpr.toExpr(r.getCheck()));
        return r;
    }


    /** A record-level rule flagging rows whose {@code --TERM} equals "BAD". */
    private static Rule wildcardTermRule() throws Exception
    {
        return rule("""
                Core: {Id: "EC36-TERM"}
                Description: "flag --TERM = BAD"
                Sensitivity: "Record"
                Scope:
                  Domains: {Include: ["ALL"]}
                Requirements:
                  Variables: {All: ["--TERM"]}
                Check:
                  all:
                  - {expression: '--TERM == "BAD"'}
                Outcome:
                  Message: "bad term"
                  Output_Variables: ["--TERM"]
                """);
    }

    // -----------------------------------------------------------------------
    // AP — the defect
    // -----------------------------------------------------------------------


    @Test
    void apDataset_resolvesWildcardToParentPrefixedColumn() throws Exception
    {
        // APMH carries MHTERM. Pre-EC-36 this resolved to APMHTERM, the Scope.Variables gate found
        // no such column, and the rule was SKIPPED — a real finding silently lost.
        IDataTable apmh = MockTable.of().col("DOMAIN", "APMH", "APMH").col("APID", "A1", "A2")
                .col("MHTERM", "BAD", "GOOD").name("APMH").build();

        RuleExecutionResult r = RuleRunnerCalls.execute(wildcardTermRule(), apmh, _ -> null, "APMH",
                null, null);

        assertFalse(r.isSkipped(), "rule must no longer be skipped on an AP dataset");
        assertEquals(1, r.getViolations().size(), "the BAD row must be flagged via MHTERM");
        assertEquals("BAD", r.getViolations().get(0).getValues().get("MHTERM"));
    }


    @Test
    void apDatasetWithoutApid_keepsDomainCodePrefix() throws Exception
    {
        // No APID => Python is_ap is false => wildcard_replacement is the DOMAIN value, so --TERM
        // is APMHTERM and this dataset genuinely has no such column: still skipped, as before.
        IDataTable apmh = MockTable.of().col("DOMAIN", "APMH").col("MHTERM", "BAD").name("APMH")
                .build();

        RuleExecutionResult r = RuleRunnerCalls.execute(wildcardTermRule(), apmh, _ -> null, "APMH",
                null, null);

        assertTrue(r.isSkipped(), "without APID the AP suffix does not apply");
    }

    // -----------------------------------------------------------------------
    // SUPP — Java used to disagree with itself
    // -----------------------------------------------------------------------


    @Test
    void suppDataset_resolvesWildcardToBareColumnName() throws Exception
    {
        // --QNAM must become QNAM, the column that actually exists.
        Rule qnamRule = rule("""
                Core: {Id: "EC36-QNAM"}
                Description: "flag --QNAM = BAD"
                Sensitivity: "Record"
                Scope:
                  Domains: {Include: ["ALL"]}
                Requirements:
                  Variables: {All: ["--QNAM"]}
                Check:
                  all:
                  - {expression: '--QNAM == "BAD"'}
                Outcome:
                  Message: "bad qnam"
                  Output_Variables: ["--QNAM"]
                """);
        IDataTable suppae = MockTable.of().col("RDOMAIN", "AE", "AE").col("QNAM", "BAD", "OK")
                .name("SUPPAE").build();

        RuleExecutionResult r = RuleRunnerCalls.execute(qnamRule, suppae, _ -> null, "SUPPAE", null,
                null);

        assertFalse(r.isSkipped(), "SUPP rule must not be skipped");
        assertEquals(1, r.getViolations().size());
        assertEquals("BAD", r.getViolations().get(0).getValues().get("QNAM"));
    }


    @Test
    void suppDataset_variableWildcardGoesBareOnACompiledBinding() throws Exception
    {
        // The variable half of the retired executor's two-prefix pass, on a compiled binding
        // (runbook W8 — until then the vehicle was the operation record): a bare `--QNAM` is a
        // VARIABLE name and must become QNAM on a SUPP primary (EC-36: the empty SUPP prefix).
        // ⚠ The dataset-name half — `domain="SUPP--"` staying SUPPLB (Fix #59/#33) — has NO
        // twin on the function surface: a `--` column under domain= is a load error, and a
        // `SUPP--` dataset name is left unresolved by the specialiser (measured in W8, 0 corpus
        // sites; PLAN-retire-operation-surface §8 F-W8-2), so it is not pinned here.
        Rule template = rule("""
                Core:
                  Id: PREFIX-SUPP-BINDING
                Bindings:
                - name: "$local"
                  expression: 'distinct(--QNAM)'
                Check:
                  expression: 'QNAM in $local'
                """);
        net.cumba.corej.core.RulePackageLoader.materialiseBindings(template);
        assertNull(template.getLoadError(), template.getLoadError());
        IDataTable supplb = MockTable.of().col("RDOMAIN", "LB").col("QNAM", "LBX").name("SUPPLB")
                .build();
        Rule resolved = RuleSpecialiser.specialise(template, supplb, "SUPPLB");
        assertTrue(resolved != null && resolved != template, "the binding needed resolving");
        assertEquals("distinct(QNAM)",
                net.cumba.corej.core.expr.ExpressionPrinter
                        .print(resolved.bindingOrder().get(0).expression()),
                "variable wildcard uses the empty SUPP prefix");
    }


    @Test
    void ordinaryDomain_bothPrefixesAgree() throws Exception
    {
        // Regression guard: for every ordinary domain the split must be a no-op.
        IDataTable ae = MockTable.of().col("DOMAIN", "AE", "AE").col("AETERM", "BAD", "OK")
                .name("AE").build();

        RuleExecutionResult r = RuleRunnerCalls.execute(wildcardTermRule(), ae, _ -> null, "AE",
                null, null);

        assertFalse(r.isSkipped());
        assertEquals(1, r.getViolations().size());
        assertEquals("BAD", r.getViolations().get(0).getValues().get("AETERM"));
    }

    // -----------------------------------------------------------------------
    // Non-AP / non-SUPP datasets resolve on the caller's domain code, unchanged
    // (D2' — the unresolvable-prefix skip — was withdrawn; see the plan's 11.2)
    // -----------------------------------------------------------------------


    @Test
    void nonApNonSuppDataset_resolvesExactlyAsBeforeEc36() throws Exception
    {
        // RELREC is neither AP nor SUPP, so `--TERM` resolves against the caller's domain code —
        // RELRECTERM, identical to pre-EC-36. The rule is skipped by the ordinary
        // Requirements.Variables gate, with its ordinary reason. (An earlier revision returned
        // "unresolvable" here and skipped with a bespoke message; that gate was withdrawn — see
        // plan section 10.4.)
        IDataTable relrec = MockTable.of().col("RDOMAIN", "AE").col("RELID", "1").name("RELREC")
                .build();

        RuleExecutionResult r = RuleRunnerCalls.execute(wildcardTermRule(), relrec, _ -> null,
                "RELREC", null, null);

        assertTrue(r.isSkipped());
        assertTrue(r.getStatusMessage().contains("resolved RELRECTERM"),
                "must resolve against the caller domain code, was: " + r.getStatusMessage());
    }


    @Test
    void corruptDomainCell_doesNotChangeResolution() throws Exception
    {
        // Regression guard for the defect that sank the first attempt. Row-0 DOMAIN says "GRP1"
        // while the caller supplies "AE" (SdtmAllRuleTest.CORE_000544_invalid's exact shape).
        // Re-deriving from the cell gave GRP1TERM and the rule silently no-fired.
        IDataTable ae = MockTable.of().col("DOMAIN", "GRP1", "GRP1").col("AETERM", "BAD", "OK")
                .name("AE").build();

        RuleExecutionResult r = RuleRunnerCalls.execute(wildcardTermRule(), ae, _ -> null, "AE",
                null, null);

        assertFalse(r.isSkipped(), "a corrupt DOMAIN cell must not suppress the rule");
        assertEquals(1, r.getViolations().size());
        assertEquals("BAD", r.getViolations().get(0).getValues().get("AETERM"));
    }


    @Test
    void unresolvableDataset_runsNormallyWhenRuleUsesNoWildcard() throws Exception
    {
        // A rule naming concrete columns is unaffected by anything EC-36 changed.
        Rule concrete = rule("""
                Core: {Id: "EC36-CONCRETE"}
                Description: "flag RELID = 1"
                Sensitivity: "Record"
                Scope:
                  Domains: {Include: ["ALL"]}
                Check:
                  all:
                  - {expression: 'RELID == "1"'}
                Outcome:
                  Message: "relid"
                  Output_Variables: ["RELID"]
                """);
        IDataTable relrec = MockTable.of().col("RDOMAIN", "AE").col("RELID", "1").name("RELREC")
                .build();

        RuleExecutionResult r = RuleRunnerCalls.execute(concrete, relrec, _ -> null, "RELREC", null,
                null);

        assertFalse(r.isSkipped(), "a rule without -- must not be skipped");
        assertEquals(1, r.getViolations().size());
    }


    @Test
    void zeroRowDatasetNamedAsDomain_stillResolvesFromItsName() throws Exception
    {
        // A metadata-only dataset still gets the caller's domain code, so --TERM -> AETERM.
        IDataTable emptyAe = MockTable.of().col("DOMAIN").col("AETERM").name("AE").build();

        RuleExecutionResult r = RuleRunnerCalls.execute(wildcardTermRule(), emptyAe, _ -> null,
                "AE", null, null);

        assertFalse(r.isSkipped(), "a zero-row dataset named AE resolves --TERM to AETERM");
        assertEquals(0, r.getViolations().size());
    }


    @Test
    void dotQualifiedDatasetName_keepsTheFullDomainCode()
    {
        // `SUPP--.QVAL` names a DATASET, not a column. On an APMH primary the supplemental dataset
        // is the IG's SQAPMH (SDTMIG-AP; SDTMIG v3.4 sec. 8.4.2 — re-pinned from SUPPAPMH by
        // PLAN-split-supp-resolution D10: SUPP-- is the supplemental family of the domain code);
        // substituting the variable prefix would give SUPPMH — a DIFFERENT dataset that can
        // genuinely exist in a study carrying both MH and APMH.
        assertEquals("MHTERM", resolveValue("--TERM", "MH", "APMH"),
                "a column name takes the variable prefix");
        assertEquals("SQAPMH.QVAL", resolveValue("SUPP--.QVAL", "MH", "APMH"),
                "the dataset half is the IG's supplemental name of the domain code (D10)");
        assertEquals("SQAPMH.QVAL", resolveValue("SQAP--.QVAL", "MH", "APMH"), "the synonym");
        assertEquals("SUPPAE.QVAL", resolveValue("SQAP--.QVAL", "AE", "AE"),
                "SQAP-- on a non-AP primary is SUPP-- (D10), never an error");
        assertEquals("SUPPLB.QVAL", resolveValue("SUPP--.QVAL", "LB", "LB"),
                "on a split member the code is the domain's: the family");
    }


    @Test
    void dotQualifiedColumnName_takesTheVariablePrefix()
    {
        // Mirror image: the wildcard sits AFTER the dot, so it names a column on another dataset.
        assertEquals("DM.MHSEQ", resolveValue("DM.--SEQ", "MH", "APMH"));
    }

    // -----------------------------------------------------------------------
    // Dot-qualified references: each half resolves on its own prefix
    // -----------------------------------------------------------------------


    private static String resolveValue(String value, String varPrefix, String domainCode)
    {
        // The one shared text policy (phase 7d: the leaf-tree transformer is retired; every
        // caller — ExprPrefixResolver, RuleSpecialiser — resolves through this method).
        String resolved = CheckConditionTransformer.resolveTextWildcard(value, varPrefix,
                domainCode);
        return resolved == null ? value : resolved;
    }


    @Test
    void dotQualified_bothHalvesWildcarded_resolveIndependently()
    {
        // The defect the split-and-resolve rewrite fixes: picking ONE prefix via indexOf and then
        // String.replace-ing every occurrence gave SUPPAPMH.APMHQVAL — the dataset prefix leaked
        // into the column half. (The dataset half is SQAPMH since PLAN-split-supp-resolution D10.)
        assertEquals("SQAPMH.MHQVAL", resolveValue("SUPP--.--QVAL", "MH", "APMH"));
        assertEquals("SUPPSUPPAE.QNAM", resolveValue("SUPP--.--QNAM", "", "SUPPAE"),
                "a SUPP primary's code: unchanged by D6 (Fix #33 territory)");
    }


    @Test
    void dotQualified_datasetHalfResolvesEvenWhenColumnHalfIsDoubleWildcard()
    {
        // Fix #5 preserves the column-side `**` for per-row RELREC resolution, but the dataset half
        // must still resolve — previously the whole value was returned untouched. (SQAPMH: D10.)
        assertEquals("SQAPMH.**DECOD", resolveValue("SUPP--.**DECOD", "MH", "APMH"));
    }


    @Test
    void dotQualified_bareDatasetWildcardUsesTheDomainCode()
    {
        // "--.X" is a dataset position; it used to be caught by the startsWith branch and given the
        // VARIABLE prefix.
        assertEquals("APMH.SEQ", resolveValue("--.SEQ", "MH", "APMH"));
    }


    @Test
    void relrecDoubleWildcard_stillPreservedUntouched()
    {
        // Regression guard for Fix #5 proper.
        assertEquals("RELREC.**DECOD", resolveValue("RELREC.**DECOD", "MH", "APMH"));
    }

    // -----------------------------------------------------------------------
    // Grouping_Variables must resolve identically to the Check
    // -----------------------------------------------------------------------


    @Test
    void groupingVariablesResolveOnTheVariablePrefix_apDataset() throws Exception
    {
        // Reproduced defect: the runner's grouping resolution (resolveGroupingPrefixes, since
        // replaced by RuleSpecialiser's bind-time resolution) kept a `length() == 2` gate fed from
        // the
        // domain code, so on an AP dataset (4-char code) --CAT stayed raw, the grouping index
        // collapsed to ONE group and the rule under-reported by half — while the Check resolved
        // --TERM correctly. That is the split-brain the plan forbids.
        Rule grouped = rule("""
                Core: {Id: "EC36-GROUP"}
                Description: "flag --TERM = BAD per --CAT group"
                Sensitivity: "Group"
                Grouping: {Variables: ["--CAT"]}
                Scope:
                  Domains: {Include: ["ALL"]}
                Check:
                  all:
                  - {expression: '--TERM == "BAD"'}
                Outcome:
                  Message: "bad term"
                  Output_Variables: ["--CAT", "--TERM"]
                """);
        IDataTable apmh = MockTable.of().col("DOMAIN", "APMH", "APMH", "APMH", "APMH")
                .col("APID", "A1", "A1", "A2", "A2").col("MHCAT", "C1", "C1", "C2", "C2")
                .col("MHTERM", "BAD", "BAD", "BAD", "BAD").name("APMH").build();

        RuleExecutionResult r = RuleRunnerCalls.execute(grouped, apmh, _ -> null, "APMH", null,
                null);

        assertFalse(r.isSkipped());
        assertEquals(2, r.getViolations().size(),
                "one violation per --CAT group; a collapsed index would report 1");
    }


    @Test
    void groupingVariablesResolveOnTheVariablePrefix_suppDataset() throws Exception
    {
        // SUPP twin: the empty prefix must reach the grouping index too, so --NAM becomes NAM.
        Rule grouped = rule("""
                Core: {Id: "EC36-GROUP-SUPP"}
                Description: "flag --VAL = BAD per --NAM group"
                Sensitivity: "Group"
                Grouping: {Variables: ["--NAM"]}
                Scope:
                  Domains: {Include: ["ALL"]}
                Check:
                  all:
                  - {expression: '--VAL == "BAD"'}
                Outcome:
                  Message: "bad qval"
                  Output_Variables: ["--NAM", "--VAL"]
                """);
        IDataTable suppae = MockTable.of().col("RDOMAIN", "AE", "AE", "AE", "AE")
                .col("NAM", "N1", "N1", "N2", "N2").col("VAL", "BAD", "BAD", "BAD", "BAD")
                .name("SUPPAE").build();

        RuleExecutionResult r = RuleRunnerCalls.execute(grouped, suppae, _ -> null, "SUPPAE", null,
                null);

        assertFalse(r.isSkipped());
        assertEquals(2, r.getViolations().size(), "one violation per NAM group");
    }
}
