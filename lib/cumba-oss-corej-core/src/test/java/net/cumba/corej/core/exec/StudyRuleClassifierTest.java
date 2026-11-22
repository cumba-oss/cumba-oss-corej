package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.cumba.corej.core.ExprNesting;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RulePackage;
import net.cumba.corej.core.model.Sensitivity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * {@link StudyRuleClassifier} — the gate deciding whether a study rule may run once against the
 * study anchor instead of once per dataset.
 *
 * <p>
 * The positive cases mirror the real migration candidates (anchorless {@code ds_exists} absence
 * assertions scoped {@code [ALL]}). The negative cases are the three shapes that must never take
 * the fast path: a rule gated on a dataset that must be <em>present</em>, a rule already scoped to
 * a domain, and a rule whose check reads the dataset under evaluation.
 * </p>
 */
class StudyRuleClassifierTest
{

    private static Rule rule(String body) throws Exception
    {
        String json = "{\"rules\": {\"TEST-RULE\": {\"Core\": {\"Id\": \"TEST-RULE\"}, " + body
                + "}}}";
        RulePackage pkg = RulePackageLoader.loadFromString(json);
        return pkg.getRules().get("TEST-RULE");
    }


    /**
     * A Study rule with the given Check.
     *
     * <p>
     * Asserts the Check actually compiled. Without that guard a mistyped or type-incompatible
     * expression yields {@code checkExpr == null}, which {@link StudyRuleClassifier} rejects at its
     * conservative null guard — so a test expecting "rejected" would pass for entirely the wrong
     * reason and cover none of the walk it was written to exercise.
     * </p>
     */
    private static Rule studyRule(String check) throws Exception
    {
        Rule r = rule("\"Sensitivity\": \"Study\","
                + " \"Scope\": {\"Domains\": {\"Include\": [\"ALL\"]}},"
                + " \"Check\": {\"expression\": \"" + check + "\"},"
                + " \"Outcome\": {\"Message\": \"m\", \"Output_Variables\": [\"USUBJID\"]}");
        assertNotNull(r.getCheckExpr(),
                "fixture must compile, else the classifier rejects it for the wrong reason: "
                        + check);
        return r;
    }

    // ---- criterion 1: sensitivity ----------------------------------------------------------


    @Test
    void nonStudySensitivityIsNeverAnchorEligible() throws Exception
    {
        Rule r = rule("\"Sensitivity\": \"Dataset\","
                + " \"Scope\": {\"Domains\": {\"Include\": [\"ALL\"]}},"
                + " \"Check\": {\"expression\": \"not ds_exists(\\\"DM\\\")\"},"
                + " \"Outcome\": {\"Message\": \"m\"}");
        assertFalse(StudyRuleClassifier.isAnchorEligible(r),
                "the anchor pass only ever runs Sensitivity=Study rules");
    }

    // ---- the real migration shapes ---------------------------------------------------------


    @Test
    void anchorlessAbsenceAssertionsAreEligible() throws Exception
    {
        assertTrue(StudyRuleClassifier.isAnchorEligible(studyRule("not ds_exists(\\\"DM\\\")")),
                "not ds_exists(DM) — the FDA-SD1020 shape");
        assertTrue(StudyRuleClassifier.isAnchorEligible(studyRule("not ds_exists(\\\"ADSL\\\")")),
                "not ds_exists(ADSL) — the CDISC-AD0001 shape");
        assertTrue(
                StudyRuleClassifier.isAnchorEligible(
                        studyRule("not ds_exists(\\\"TT\\\") or not ds_exists(\\\"TP\\\")"
                                + " or not ds_exists(\\\"SJ\\\")")),
                "or-combined absence — the CDISC-SEND-0400 shape");
    }


    @Test
    void aRuleWithNoScopeBlockAtAllIsEligible() throws Exception
    {
        Rule r = rule("\"Sensitivity\": \"Study\","
                + " \"Check\": {\"expression\": \"not ds_exists(\\\"DM\\\")\"},"
                + " \"Outcome\": {\"Message\": \"m\"}");
        assertTrue(StudyRuleClassifier.isAnchorEligible(r), "no Scope means no restriction");
    }


    /** A {@code Use_Case} facet filters per run, not per dataset, so it must not disqualify. */
    @Test
    void useCaseFacetDoesNotDisqualify() throws Exception
    {
        Rule r = rule("\"Sensitivity\": \"Study\","
                + " \"Scope\": {\"Domains\": {\"Include\": [\"ALL\"]}, \"Use_Case\": \"NONCLIN\"},"
                + " \"Check\": {\"expression\": \"not ds_exists(\\\"TS\\\")\"},"
                + " \"Outcome\": {\"Message\": \"m\"}");
        assertTrue(StudyRuleClassifier.isAnchorEligible(r),
                "Use_Case is a per-run filter, not a dataset filter");
    }

    // ---- criterion 3: scope --------------------------------------------------------------


    /** Group C: already domain-scoped, so its finding belongs to that dataset. */
    @Test
    void domainScopedRuleIsRejected() throws Exception
    {
        Rule r = rule("\"Sensitivity\": \"Study\","
                + " \"Scope\": {\"Domains\": {\"Include\": [\"MS\"]}},"
                + " \"Check\": {\"expression\": \"not ds_exists(\\\"MB\\\")\"},"
                + " \"Outcome\": {\"Message\": \"m\"}");
        assertFalse(StudyRuleClassifier.isAnchorEligible(r),
                "a domain-scoped rule executes on that domain");
    }


    @Test
    void classStructureSubclassAndVariableFacetsAllDisqualify() throws Exception
    {
        String check = " \"Check\": {\"expression\": \"not ds_exists(\\\"DM\\\")\"},"
                + " \"Outcome\": {\"Message\": \"m\"}";
        String head = "\"Sensitivity\": \"Study\",";

        assertFalse(
                StudyRuleClassifier.isAnchorEligible(rule(
                        head + " \"Scope\": {\"Classes\": {\"Include\": [\"EVENTS\"]}}," + check)),
                "Classes facet");
        assertFalse(StudyRuleClassifier.isAnchorEligible(
                rule(head + " \"Scope\": {\"Data_Structures\": {\"Include\": [\"BASIC DATA"
                        + " STRUCTURE\"]}}," + check)),
                "Data_Structures facet");
        assertFalse(StudyRuleClassifier.isAnchorEligible(rule(head
                + " \"Scope\": {\"Subclasses\": {\"Include\": [\"TIME-TO-EVENT\"]}}," + check)),
                "Subclasses facet");
        assertFalse(
                StudyRuleClassifier.isAnchorEligible(rule(head
                        + " \"Requirements\": {\"Variables\": {\"All\": [\"USUBJID\"]}}," + check)),
                "Requirements.Variables facet");
        assertFalse(StudyRuleClassifier.isAnchorEligible(rule(
                head + " \"Scope\": {\"Domains\": {\"Include\": [\"ALL\"], \"Exclude\": [\"DM\"]}},"
                        + check)),
                "Domains.Exclude");
    }

    // ---- criterion 2: does the check read the dataset under evaluation? ---------------------


    /** Group B: gated on a dataset that must be present — the finding belongs to that dataset. */
    @Test
    void positiveAnchorShapeIsStillEligibleOnScopeButPinnedByAuthoring() throws Exception
    {
        // ds_exists(TA) and not ds_exists(EX) reads no column, so criterion 2 passes; it is the
        // authoring scope that must pin such a rule to TA. Documented explicitly so the gate's
        // division of labour is not mistaken for an oversight.
        Rule r = studyRule("ds_exists(\\\"TA\\\") and not ds_exists(\\\"EX\\\")");
        assertTrue(StudyRuleClassifier.isAnchorEligible(r),
                "criterion 2 concerns dataset reads; attachment is enforced by Scope authoring");
    }


    @Test
    void aCheckReadingALocalColumnIsRejected() throws Exception
    {
        assertFalse(StudyRuleClassifier.isAnchorEligible(studyRule("empty(USUBJID)")),
                "a bare column names the dataset under evaluation");
    }


    @Test
    void aBareVarExistsIsRejectedButADottedOneIsNot() throws Exception
    {
        assertFalse(StudyRuleClassifier.isAnchorEligible(studyRule("var_exists(AESEQ)")),
                "a bare var_exists asks about the dataset under evaluation");
        assertTrue(StudyRuleClassifier.isAnchorEligible(studyRule("var_exists(DM.ARM)")),
                "a dotted var_exists names its own dataset");
    }


    @Test
    void aBuiltinMetadataRefIsRejected() throws Exception
    {
        assertFalse(StudyRuleClassifier.isAnchorEligible(studyRule("varname() == \\\"USUBJID\\\"")),
                "every variable_/dataset_ fact is relative to the dataset under evaluation");
    }

    // ---- code-review findings: shapes that must NOT reach the 0-column anchor ---------------


    /**
     * A dotted ref in <em>value</em> position is a per-primary-row join lookup, not a metadata
     * question. Evaluated against the 0-column anchor every such lookup would silently resolve to
     * {@code null} and the rule would quietly pass.
     */
    @Test
    void aDottedRefInValuePositionIsRejected() throws Exception
    {
        assertFalse(StudyRuleClassifier.isAnchorEligible(studyRule("DM.DTHDTC != \\\"\\\"")),
                "a dotted ref is resolved per primary row when used as a value");
    }


    /** …while the same ref inside a presence call stays study-safe. */
    @Test
    void aDottedRefInsideAPresenceCallIsStillSafe() throws Exception
    {
        assertTrue(StudyRuleClassifier.isAnchorEligible(studyRule("var_exists(DM.ARM)")),
                "presence of a named dataset's column is a pure metadata question");
    }


    /**
     * A grouped aggregate is resolved per primary row (the broadcast reads the evaluation table's
     * group columns — {@code GroupedResult.getForRow} until runbook W8), so a pinned {@code domain}
     * does not make it study-safe.
     */
    @Test
    void aGroupedOperationIsRejectedEvenWithAPinnedDomain() throws Exception
    {
        Rule r = ruleWithOperation("record_count(domain=\\\"TS\\\", group=[USUBJID])");
        assertFalse(StudyRuleClassifier.isAnchorEligible(r),
                "a grouped aggregate resolves per primary row");
    }


    /**
     * CJ-2 W3: on a domain-pinned call an EMPTY {@code group=} list groups nothing, so the call
     * stays a fact about the pinned dataset — any member, even one, makes it resolve per primary
     * row.
     */
    @Test
    void anEmptyGroupListOnAPinnedCallGroupsNothing()
    {
        assertFalse(StudyRuleClassifier
                .readsPrimaryDataset(nativeCheck("record_count(domain=\"TS\", group=[]) > 0")));
        assertFalse(StudyRuleClassifier
                .readsPrimaryDataset(nativeCheck("record_count(domain=\"TS\") > 0")));
        assertTrue(StudyRuleClassifier.readsPrimaryDataset(
                nativeCheck("record_count(domain=\"TS\", group=[USUBJID]) > 0")));
    }


    /**
     * An operator outside the allowlist must be assumed to read the record under evaluation.
     *
     * <p>
     * ⚠ Combined review W7 MEDIUM-1: the fixture used to be
     * {@code cross_dataset_variable_metadata(domain="TS")} — a load error (its {@code name}
     * parameter is required, and its map result cannot be compared with {@code > 0}), so the rule
     * reached the classifier with no compiled Check and was rejected at the conservative null
     * guard, never by the allowlist. {@code variable_count()} loads cleanly and is outside the
     * allowlist.
     * </p>
     */
    @Test
    void anOperatorOutsideTheAllowlistIsRejected() throws Exception
    {
        Rule r = ruleWithOperation("variable_count()");
        assertFalse(StudyRuleClassifier.isAnchorEligible(r),
                "the operation gate is an allowlist, not a denylist");
    }


    /** A pinned, allowlisted aggregate remains eligible. */
    @Test
    void aPinnedAllowlistedOperationIsAccepted() throws Exception
    {
        Rule r = ruleWithOperation("record_count(domain=\\\"TS\\\")");
        assertTrue(StudyRuleClassifier.isAnchorEligible(r),
                "record_count pinned to a concrete domain is a study-level fact");
    }


    /**
     * {@code --} is resolved against the dataset under evaluation in several operation fields, not
     * just {@code domain}. The anchor pass runs with no domain prefix, so an unresolved token would
     * reach the executor as a non-existent column.
     */
    @Test
    void anOperationWithAWildcardOutsideDomainIsRejected() throws Exception
    {
        // ⚠ Combined review W7 MEDIUM-1: this test used to classify the loaded rule and pass
        // VACUOUSLY — the fixture is a load error (a `--` name under domain= is refused by the
        // reader), so the rule reached the classifier with no compiled Check. The load error IS
        // the real behaviour, so it is asserted as such ...
        Rule loaded = rule("\"Sensitivity\": \"Study\","
                + " \"Scope\": {\"Domains\": {\"Include\": [\"ALL\"]}},"
                + " \"Bindings\": [{\"name\": \"$op\", \"expression\":"
                + " \"distinct(--TESTCD, domain=\\\"TS\\\")\"}],"
                + " \"Check\": {\"expression\": \"\\\"X\\\" in $op\"},"
                + " \"Outcome\": {\"Message\": \"m\"}");
        assertNotNull(loaded.getLoadError(), "a `--` name under domain= is refused at load");
        assertTrue(loaded.getLoadError().contains("--TESTCD"), loaded.getLoadError());
        // ... and the classifier refuses the same shape on its own (defence in depth): `--`
        // resolves against the dataset under evaluation, so it is a primary read even under a
        // pinned domain.
        Expr.Call distinct = new Expr.Call(Distinct.NAME,
                List.of(new Expr.Ref("--TESTCD", OperandKind.WILDCARD_COLUMN)),
                Map.of("domain", new Expr.Lit(Expr.LitKind.STRING, "TS")));
        Rule r = new Rule();
        r.setSensitivity(Sensitivity.STUDY);
        r.setCheckExpr(
                new Expr.Binary(Expr.BinOp.IN, new Expr.Lit(Expr.LitKind.STRING, "X"), distinct));
        assertTrue(StudyRuleClassifier.readsPrimaryDataset(r),
                "an unresolved -- token in `name` still reads the primary dataset");
        // the control: the same call over a bare column is study-safe
        Rule bare = new Rule();
        bare.setSensitivity(Sensitivity.STUDY);
        bare.setCheckExpr(new Expr.Binary(Expr.BinOp.IN, new Expr.Lit(Expr.LitKind.STRING, "X"),
                new Expr.Call(Distinct.NAME, List.of(new Expr.Ref("TSPARMCD", OperandKind.COLUMN)),
                        Map.of("domain", new Expr.Lit(Expr.LitKind.STRING, "TS")))));
        assertFalse(StudyRuleClassifier.readsPrimaryDataset(bare),
                "a bare column under a pinned domain is the pinned dataset's");
    }


    /**
     * Combined review W7 MEDIUM-2: {@code filter=(…)} of a domain-pinned call is a boolean over the
     * PINNED dataset's own columns ({@code GroupedAggregate.readFilter}), so a bare column inside
     * it is no read of the dataset under evaluation — as the retired operation's filter keys were
     * not. It used to be walked as a primary read, keeping the rule off the anchor.
     */
    @Test
    void aBareColumnInsideAPinnedFilterReadsThePinnedDataset() throws Exception
    {
        Rule r = ruleWithOperation(
                "record_count(domain=\\\"DS\\\"," + " filter=(DSDECOD == \\\"DEATH\\\"))");
        assertTrue(StudyRuleClassifier.isAnchorEligible(r),
                "DSDECOD is DS's column, not the dataset under evaluation's");
        // the control: a dotted reference inside the filter is a per-primary-row lookup
        Rule dotted = new Rule();
        dotted.setSensitivity(Sensitivity.STUDY);
        dotted.setCheckExpr(new Expr.Binary(Expr.BinOp.GT,
                new Expr.Call(RecordCount.NAME, List.of(),
                        Map.of("domain", new Expr.Lit(Expr.LitKind.STRING, "DS"), "filter",
                                new Expr.Binary(Expr.BinOp.EQ,
                                        new Expr.Ref("DM.DTHFL", OperandKind.DOTTED_REF),
                                        new Expr.Lit(Expr.LitKind.STRING, "Y")))),
                new Expr.Lit(Expr.LitKind.NUMBER, 0)));
        assertTrue(StudyRuleClassifier.readsPrimaryDataset(dotted),
                "a dotted reference still reads the dataset under evaluation");
    }


    /**
     * Combined review XCUT L2: the readers accept {@code domain=DS} and {@code domain="DS"} alike
     * (D10), so the classifier must too — a bare {@code domain=DS} reference used to count as a
     * primary read. And {@code read_value} is domain-pinned like the aggregates: ungrouped, its
     * answer is one value of the pinned dataset broadcast to every row.
     */
    @Test
    void bothDomainSpellingsPinAndReadValueIsDomainPinned() throws Exception
    {
        assertTrue(
                StudyRuleClassifier.isAnchorEligible(ruleWithOperation("record_count(domain=DS)")),
                "the bare dataset reference names the pinned dataset");
        assertTrue(
                StudyRuleClassifier
                        .isAnchorEligible(ruleWithOperation("record_count(domain=\\\"DS\\\")")),
                "control: the quoted spelling");
        assertTrue(
                StudyRuleClassifier.isAnchorEligible(ruleWithBinding(
                        "read_value(TSVAL, domain=TS, filter=(TSPARMCD == \\\"SPECIES\\\"),"
                                + " mode=\\\"FIRST\\\")",
                        "$op == \\\"RAT\\\"")),
                "an ungrouped pinned read_value is a study-level fact");
        assertFalse(
                StudyRuleClassifier
                        .isAnchorEligible(ruleWithBinding(
                                "read_value(TSVAL, domain=TS, filter=(TSPARMCD == \\\"SPECIES\\\"),"
                                        + " mode=\\\"FIRST\\\", group=[STUDYID])",
                                "$op == \\\"RAT\\\"")),
                "a grouped read_value resolves per primary row");
    }


    /**
     * A list literal can hold column refs, which the operand walk must descend into. (A bare word
     * in a membership list is a load error since unit BW, owner 2026-10-21 — a bare word is never
     * text — so the list of column names is the argument of values(…), which reads their cells.)
     */
    @Test
    void aColumnRefInsideAListLiteralIsRejected() throws Exception
    {
        assertFalse(
                StudyRuleClassifier.isAnchorEligible(
                        studyRule("not ds_exists(\\\"DM\\\") or \\\"Y\\\" in values([DTHFL])")),
                "a column ref hidden in a list literal still reads the dataset");
    }


    /**
     * Builds a Study rule whose Check is a single `$op` comparison, with that binding attached.
     */
    private static Rule ruleWithOperation(String operationExpression) throws Exception
    {
        return ruleWithBinding(operationExpression, "$op > 0");
    }


    /**
     * Builds a Study rule with one {@code $op} binding and the given Check.
     *
     * <p>
     * ⚠ Asserts a clean load (combined review W7 MEDIUM-1): a fixture with a load error reaches the
     * classifier with no compiled Check and is rejected at the conservative null guard, so a test
     * expecting "rejected" would pass for the wrong reason — the vacuity that hid two tests here.
     * </p>
     */
    private static Rule ruleWithBinding(String operationExpression, String check) throws Exception
    {
        Rule r = rule("\"Sensitivity\": \"Study\","
                + " \"Scope\": {\"Domains\": {\"Include\": [\"ALL\"]}},"
                + " \"Bindings\": [{\"name\": \"$op\", \"expression\": \"" + operationExpression
                + "\"}]," + " \"Check\": {\"expression\": \"" + check + "\"},"
                + " \"Outcome\": {\"Message\": \"m\"}");
        assertNull(r.getLoadError(),
                "fixture must load cleanly: " + operationExpression + " — " + r.getLoadError());
        assertNotNull(r.getCheckExpr(), "fixture must compile: " + operationExpression);
        return r;
    }

    // ---- remaining branches of the gate ----------------------------------------------------


    /**
     * A <em>raised</em> Precondition that reads the dataset disqualifies even when the Check is
     * study-safe.
     *
     * <p>
     * Only a fold-equivalent (broadcast) Precondition is compiled into {@code preconditionExpr};
     * the engine evaluates nothing else, so a row-level Precondition is a runtime no-op and is
     * correctly ignored here. `var_exists` on a bare column is such a broadcast fact <em>and</em>
     * reads the dataset under evaluation, which is exactly the shape that must disqualify.
     * </p>
     */
    @Test
    void aDatasetReadingPreconditionIsRejected() throws Exception
    {
        Rule r = rule("\"Sensitivity\": \"Study\","
                + " \"Scope\": {\"Domains\": {\"Include\": [\"ALL\"]}},"
                + " \"Check\": {\"expression\": \"not ds_exists(\\\"DM\\\")\"},"
                + " \"Outcome\": {\"Message\": \"m\"}");
        // ⚠ Installed on the engine-internal tier, not authored: gate R8 closed the authoring
        // surface (owner ruling Q3). The raise is the loader's own, so the state under test is
        // identical to what an authored Precondition produced before.
        RulePackageLoader.installEngineInternalPrecondition(r,
                new com.fasterxml.jackson.databind.ObjectMapper().readValue(
                        "{\"expression\": \"var_exists(AESEQ)\"}",
                        net.cumba.corej.core.model.CheckCondition.class));
        assertNotNull(r.getPreconditionExpr(), "precondition: the engine raised it");
        assertFalse(StudyRuleClassifier.isAnchorEligible(r),
                "the Precondition is evaluated against the same dataset as the Check");
    }


    /**
     * An {@code Output_Variables} entry naming a dataset-reading operation disqualifies: it is
     * executed and rendered into the finding, so on the anchor it would emit an empty value.
     */
    @Test
    void aDatasetReadingOutputVariableIsRejected() throws Exception
    {
        Rule r = rule("\"Sensitivity\": \"Study\","
                + " \"Scope\": {\"Domains\": {\"Include\": [\"ALL\"]}},"
                + " \"Bindings\": [{\"name\": \"$rows\", \"expression\": \"record_count()\"}],"
                + " \"Check\": {\"expression\": \"not ds_exists(\\\"DM\\\")\"},"
                + " \"Outcome\": {\"Message\": \"m\"," + " \"Output_Variables\": [\"$rows\"]}");
        assertFalse(StudyRuleClassifier.isAnchorEligible(r),
                "an unpinned record_count output variable reads the dataset under evaluation");
    }


    /** A study-level output variable is fine. */
    @Test
    void aStudyLevelOutputVariableIsAccepted() throws Exception
    {
        Rule r = rule("\"Sensitivity\": \"Study\","
                + " \"Scope\": {\"Domains\": {\"Include\": [\"ALL\"]}},"
                + " \"Bindings\": [{\"name\": \"$names\", \"expression\": \"dataset_names()\"}],"
                + " \"Check\": {\"expression\": \"not ds_exists(\\\"DM\\\")\"},"
                + " \"Outcome\": {\"Message\": \"m\"," + " \"Output_Variables\": [\"$names\"]}");
        assertTrue(StudyRuleClassifier.isAnchorEligible(r), "dataset_names is a study-level fact");
    }


    /**
     * {@code PLAN-engine-gap-define-has-no-data} row 9: the companion shape (COREJ-SDTM-4813 /
     * COREJ-SEND-4507) reads {@code define_no_data_dataset_names()} alone — a study-level fact, so
     * one finding per study; and the subtracting shape of COREJ-SDTM-4807 stays study-level.
     */
    @Test
    void defineNoDataDatasetNamesIsAStudyLevelFact() throws Exception
    {
        Rule companion = ruleWithOperations("{\"name\": \"$no_data_datasets\", \"expression\":"
                + " \"define_no_data_dataset_names()\"}", "$no_data_datasets");
        assertNull(companion.getLoadError(), companion.getLoadError());
        assertTrue(StudyRuleClassifier.isAnchorEligible(companion),
                "define_no_data_dataset_names reads the Define, never the dataset under evaluation");

        Rule subtracting = ruleWithOperations(
                "{\"name\": \"$no\", \"expression\": \"define_no_data_dataset_names()\"},"
                        + " {\"name\": \"$def\", \"expression\":"
                        + " \"minus(define_dataset_names(), subtract=$no)\"}",
                "$def");
        assertNull(subtracting.getLoadError(), subtracting.getLoadError());
        assertTrue(StudyRuleClassifier.isAnchorEligible(subtracting),
                "minus over the two define lists stays study-level");
    }


    /**
     * {@code PLAN-engine-gap-define-version-accessor} row 4 (EGV-M2): {@code define_version()} is a
     * run-level fact of the bound Define, like {@code define_available()} — a rule reading only it
     * (through a binding, the COREJ rules' shape) is anchor-eligible: one finding per study; read
     * beside a column it is not. (Inline, the loader's {@code available(<call>)} gate in the
     * Precondition is itself read as a primary read, as for every provider-backed call.)
     */
    @Test
    void defineVersionIsAStudyLevelFact() throws Exception
    {
        assertTrue(StudyRuleClassifier.isAnchorEligible(versionRule("$v == \\\"2.1.0\\\"")),
                "define_version reads the Define, never the dataset under evaluation");
        assertFalse(
                StudyRuleClassifier.isAnchorEligible(
                        versionRule("$v == \\\"2.1.0\\\" and USUBJID == \\\"X\\\"")),
                "beside a column the rule reads the dataset under evaluation");
    }


    private static Rule versionRule(String check) throws Exception
    {
        Rule r = rule("\"Sensitivity\": \"Study\","
                + " \"Scope\": {\"Domains\": {\"Include\": [\"ALL\"]}},"
                + " \"Bindings\": [{\"name\": \"$v\", \"expression\": \"define_version()\"}],"
                + " \"Check\": {\"expression\": \"" + check
                + "\"}, \"Outcome\": {\"Message\": \"m\"}");
        assertNull(r.getLoadError(), r.getLoadError());
        return r;
    }


    /** `minus` composes two operands; both must themselves be study-level. */
    @Test
    void minusIsStudySafeOnlyWhenBothOperandsAre() throws Exception
    {
        Rule safe = ruleWithOperations(
                "{\"name\": \"$all\", \"expression\": \"dataset_names()\"},"
                        + " {\"name\": \"$def\", \"expression\": \"define_dataset_names()\"},"
                        + " {\"name\": \"$gap\", \"expression\": \"minus($all, subtract=$def)\"}",
                "$gap");
        assertTrue(StudyRuleClassifier.isAnchorEligible(safe),
                "minus over two study-level operands stays study-level");

        // Combined review of runbook W2–W8 (W4 M3): a bare column operand of minus is a LOAD
        // error now, so the unsafe half composes a dataset-level list READ FROM THE PRIMARY
        // (an ungrouped distinct over its column) — the fixture must load, or the assertion
        // below would hold for the wrong reason.
        Rule unsafe = ruleWithOperations(
                "{\"name\": \"$all\", \"expression\": \"distinct(USUBJID)\"},"
                        + " {\"name\": \"$def\", \"expression\": \"define_dataset_names()\"},"
                        + " {\"name\": \"$gap\", \"expression\": \"minus($all, subtract=$def)\"}",
                "$gap");
        assertNull(unsafe.getLoadError(), unsafe.getLoadError());
        assertFalse(StudyRuleClassifier.isAnchorEligible(unsafe),
                "a minuend read from the dataset under evaluation names it");
    }


    /**
     * An operation ref that resolves to nothing gets the conservative answer.
     *
     * <p>
     * ⚠ <b>The fixture must reach the classifier with a compiled {@code checkExpr} and no
     * {@code loadError}</b>, or {@link StudyRuleClassifier} rejects it at its conservative null
     * guard and the operand walk this test exercises is never reached — the exact wrong-reason pass
     * {@link #studyRule(String)}'s guard exists to prevent. Since
     * {@code PLAN-dangling-operation-reference-load-check} a Check referencing a {@code $}-operand
     * that no {@code Operations} entry defines is a {@code loadError}, and
     * {@code RulePackageLoader.installNativeExpr} installs no {@code checkExpr} on a rule carrying
     * one. So the fixture is loaded <em>with</em> the operation declared — a clean load — and the
     * {@code Operations} block is dropped afterwards, leaving exactly the state the walk must
     * handle: a compiled {@code $}-ref with nothing to resolve it against.
     * </p>
     *
     * <p>
     * ⚠⚠ The former workaround — declaring {@code Executability: "Not Executable"} to buy the
     * warning channel — no longer exists: since {@code Fix #159} that declaration <em>parks</em>
     * the rule, so {@code loadFromString} would return an empty package and the fixture would be
     * {@code null}.
     * </p>
     */
    @Test
    void anUnresolvableOperationRefIsRejected() throws Exception
    {
        Rule r = rule("\"Sensitivity\": \"Study\","
                + " \"Scope\": {\"Domains\": {\"Include\": [\"ALL\"]}},"
                + " \"Bindings\": [{\"name\": \"$nosuchop\", \"expression\": \"distinct(USUBJID, domain=\\\"DM\\\")\"}],"
                + " \"Check\": {\"expression\": \"\\\"S1\\\" in $nosuchop\"},"
                + " \"Outcome\": {\"Message\": \"m\", \"Output_Variables\": [\"USUBJID\"]}");
        assertNull(r.getLoadError(), "fixture must load cleanly: " + r.getLoadError());
        assertNotNull(r.getCheckExpr(),
                "fixture must compile, else the classifier rejects it for the wrong reason");
        // ⚠⚠ THE CONTROL IS THE WHOLE TEST. `distinct` is a DOMAIN_PINNED call (a registry
        // function since runbook W7 — its bare positional names the pinned dataset's column, D13
        // Q4), so a call with NO `domain` already reads the primary dataset and the rule is
        // rejected while its binding is still present — deleting the setCompiledBindings(null)
        // below would leave the assertion green and pin nothing. Pinning `domain: DM` makes the
        // rule genuinely eligible first, so the flip below can only come from the unresolvable ref.
        assertTrue(StudyRuleClassifier.isAnchorEligible(r),
                "control: a domain-pinned distinct is study-safe while the ref resolves");
        r.setCompiledBindings(null);
        assertFalse(StudyRuleClassifier.isAnchorEligible(r),
                "a rule whose $-reference resolves to no binding cannot be inspected");
    }


    /** A Domains block with an empty or absent Include places no restriction. */
    @Test
    void anEmptyDomainsIncludeIsUnrestricted() throws Exception
    {
        Rule r = rule("\"Sensitivity\": \"Study\","
                + " \"Scope\": {\"Domains\": {\"include_split_datasets\": true}},"
                + " \"Check\": {\"expression\": \"not ds_exists(\\\"DM\\\")\"},"
                + " \"Outcome\": {\"Message\": \"m\"}");
        assertTrue(StudyRuleClassifier.hasUnrestrictedScope(r),
                "a Domains block with no Include restricts nothing");
    }


    /** Builds a Study rule with the given Operations and a `$ref`-driven Check. */
    private static Rule ruleWithOperations(String operations, String ref) throws Exception
    {
        return rule("\"Sensitivity\": \"Study\","
                + " \"Scope\": {\"Domains\": {\"Include\": [\"ALL\"]}}," + " \"Bindings\": ["
                + operations + "]," + " \"Check\": {\"expression\": \"\\\"DM\\\" in " + ref + "\"},"
                + " \"Outcome\": {\"Message\": \"m\"}");
    }

    // ---- Q12: the loader rejects the contradiction outright ---------------------------------


    /**
     * {@code Sensitivity: Study} plus a restricted {@code Scope} is an authoring contradiction: the
     * finding claims to belong to the study while the scope claims it only applies to some
     * datasets. The loader must fail loud rather than let the rule slip onto the per-dataset
     * fallback, where the contradiction would never surface.
     */
    @Test
    void loaderRejectsStudySensitivityWithARestrictedScope() throws Exception
    {
        Rule scoped = rule("\"Sensitivity\": \"Study\","
                + " \"Scope\": {\"Domains\": {\"Include\": [\"MS\"]}},"
                + " \"Check\": {\"expression\": \"not ds_exists(\\\"MB\\\")\"},"
                + " \"Outcome\": {\"Message\": \"m\"}");

        assertTrue(scoped.getLoadError() != null && scoped.getLoadError().contains("Sensitivity"),
                "a scoped study rule carries a load error, was: " + scoped.getLoadError());
    }


    @Test
    void loaderAcceptsStudySensitivityWithAnUnrestrictedScope() throws Exception
    {
        assertTrue(studyRule("not ds_exists(\\\"DM\\\")").getLoadError() == null,
                "an unrestricted study rule loads cleanly");
    }


    @Test
    void aRuleWithNoCompiledExpressionIsRejected()
    {
        Rule r = new Rule();
        r.setSensitivity(Sensitivity.STUDY);
        assertTrue(StudyRuleClassifier.readsPrimaryDataset(r),
                "an uninspectable rule gets the conservative answer");
        assertFalse(StudyRuleClassifier.isAnchorEligible(r), "and is therefore not eligible");
    }

    // ---- PLAN-scope-requirements-split — the two NEW restricting facets ---------------------


    /**
     * ⚠⚠ {@link StudyRuleClassifier#hasUnrestrictedScope} is a <b>negative</b> predicate feeding a
     * <b>load error</b>. If it stops seeing a restriction nothing goes red: rules start
     * <em>passing</em> a gate they should fail, which is the silent-weakening shape
     * {@code [[merged-gate-catches-cross-lane-conflicts]]} names. The migration moved the variable
     * restriction out of {@code Scope} and added a dataset-name axis, so both must be pinned here
     * or the gate quietly loses two thirds of its reach.
     */
    @Test
    void aRequirementsVariablesFacetRestrictsTheScope() throws Exception
    {
        for (String facet : List.of("\"All\": [\"USUBJID\"]", "\"Any\": [\"USUBJID\", \"STUDYID\"]",
                "\"None\": [\"POOLID\"]"))
        {
            Rule r = rule("\"Sensitivity\": \"Study\","
                    + " \"Scope\": {\"Domains\": {\"Include\": [\"ALL\"]}},"
                    + " \"Requirements\": {\"Variables\": {" + facet + "}},"
                    + " \"Check\": {\"expression\": \"not ds_exists(\\\"DM\\\")\"},"
                    + " \"Outcome\": {\"Message\": \"m\"}");
            assertFalse(StudyRuleClassifier.hasUnrestrictedScope(r),
                    facet + " restricts which datasets the rule runs on");
            assertNotNull(r.getLoadError(),
                    facet + " must make the Study declaration a load error");
            assertTrue(r.getLoadError().contains("Sensitivity"), r.getLoadError());
        }
    }


    /**
     * ⛔ <b>Re-armed, not deleted.</b> This used to pin that the legacy {@code Scope.Variables}
     * spelling reached {@link StudyRuleClassifier#hasUnrestrictedScope} through the dual-read shim.
     * Phase 5 deleted the binding and the shim, so the retired spelling now binds to
     * <em>nothing</em> and the classifier correctly reports "unrestricted" — there is no
     * restriction left to see.
     *
     * <p>
     * That is not a hole in the classifier: it is the exact premise loader gate R1 exists on, and
     * pinning both halves here is what keeps the pair honest. If R1 were ever relaxed, a
     * {@code Sensitivity: Study} rule carrying the old spelling would sail through this classifier
     * — so the load error is asserted, by message, alongside the classifier's blindness. The
     * <em>live</em> spelling's rejection is pinned by
     * {@link #aRequirementsVariablesFacetRestrictsTheScope()}, which is unchanged.
     * </p>
     */
    @Test
    void theRetiredScopeVariablesSpellingIsCaughtByTheLoaderNotTheClassifier() throws Exception
    {
        Rule r = rule("\"Sensitivity\": \"Study\","
                + " \"Scope\": {\"Domains\": {\"Include\": [\"ALL\"]},"
                + " \"Variables\": {\"Include\": [\"USUBJID\"]}},"
                + " \"Check\": {\"expression\": \"not ds_exists(\\\"DM\\\")\"},"
                + " \"Outcome\": {\"Message\": \"m\"}");
        assertNull(r.effectiveVariableRequirement(),
                "fixture precondition: the retired spelling must bind to nothing, or this test is"
                        + " asserting the shim it was written to retire");
        assertTrue(StudyRuleClassifier.hasUnrestrictedScope(r),
                "⛔ the classifier is blind to the retired spelling — the hole loader gate R1"
                        + " exists to close, pinned here so relaxing R1 goes red");
        assertNotNull(r.getLoadError(), "gate R1 must reject the rule outright");
        assertTrue(r.getLoadError().contains("Scope.Variables"), r.getLoadError());
        assertTrue(r.getLoadError().contains("Requirements.Variables"), r.getLoadError());
    }


    @Test
    void aScopeDatasetsFacetRestrictsTheScope() throws Exception
    {
        Rule include = rule("\"Sensitivity\": \"Study\","
                + " \"Scope\": {\"Domains\": {\"Include\": [\"ALL\"]},"
                + " \"Datasets\": {\"Include\": [\"ADSL\"]}},"
                + " \"Check\": {\"expression\": \"not ds_exists(\\\"DM\\\")\"},"
                + " \"Outcome\": {\"Message\": \"m\"}");
        assertFalse(StudyRuleClassifier.hasUnrestrictedScope(include),
                "Scope.Datasets names the file the rule runs on — a dataset restriction");
        assertNotNull(include.getLoadError());

        Rule exclude = rule("\"Sensitivity\": \"Study\","
                + " \"Scope\": {\"Domains\": {\"Include\": [\"ALL\"]},"
                + " \"Datasets\": {\"Exclude\": [\"ADSL\"]}},"
                + " \"Check\": {\"expression\": \"not ds_exists(\\\"DM\\\")\"},"
                + " \"Outcome\": {\"Message\": \"m\"}");
        assertFalse(StudyRuleClassifier.hasUnrestrictedScope(exclude));
    }


    /**
     * CJ-2 W6 (NC-BRANCH): an {@code Exclude}-only Classes, Data_Structures or Subclasses facet
     * restricts the scope as an {@code Include} does — each can keep the rule off a dataset.
     */
    @Test
    void anExcludeOnlyClassStructureOrSubclassFacetRestrictsTheScope() throws Exception
    {
        for (String facet : List.of("\"Classes\": {\"Exclude\": [\"EVENTS\"]}",
                "\"Data_Structures\": {\"Exclude\": [\"BASIC DATA STRUCTURE\"]}",
                "\"Subclasses\": {\"Exclude\": [\"TIME-TO-EVENT\"]}"))
        {
            Rule r = rule("\"Sensitivity\": \"Study\","
                    + " \"Scope\": {\"Domains\": {\"Include\": [\"ALL\"]}, " + facet + "},"
                    + " \"Check\": {\"expression\": \"not ds_exists(\\\"DM\\\")\"},"
                    + " \"Outcome\": {\"Message\": \"m\"}");
            assertFalse(StudyRuleClassifier.hasUnrestrictedScope(r), facet);
        }
    }


    /**
     * The control for the two tests above: an <em>empty</em> block of either kind restricts
     * nothing, so the predicate must not answer "restricted" merely because the key is present.
     * Without this a gate that rejected every rule carrying the block at all would pass them.
     */
    @Test
    void emptyNewFacetsRestrictNothing() throws Exception
    {
        Rule r = rule("\"Sensitivity\": \"Study\","
                + " \"Scope\": {\"Domains\": {\"Include\": [\"ALL\"]}, \"Datasets\": {}},"
                + " \"Requirements\": {\"Variables\": {}, \"Datasets\": [\"DM\"]},"
                + " \"Check\": {\"expression\": \"not ds_exists(\\\"DM\\\")\"},"
                + " \"Outcome\": {\"Message\": \"m\"}");
        assertTrue(StudyRuleClassifier.hasUnrestrictedScope(r),
                "an empty facet — and Requirements.Datasets, which is a capability statement and"
                        + " not a dataset selection — restrict nothing");
        assertNull(r.getLoadError(), "and the rule loads cleanly: " + r.getLoadError());
    }

    // ------------------------------------------------- CJ-2 W1: the walkers at every position

    /** A study-safe condition: a presence question reads no row of the dataset under evaluation. */
    private static final String STUDY_SAFE = "ds_exists(\"DM\")";

    /**
     * The operand positions only. A call outside the allowlist reads the primary whatever its
     * arguments ({@code callReadsPrimaryDataset}'s last arm), so a call placement could not tell a
     * walker that descends from one that does not — the call-argument placements are left out.
     */
    static Stream<ExprNesting.Placed> operandPlacements()
    {
        return ExprNesting.operand("HIT", "\"x\"", STUDY_SAFE).stream();
    }


    private static Rule nativeCheck(String expression)
    {
        Rule r = new Rule();
        r.setSensitivity(Sensitivity.STUDY);
        r.setCheckExpr(CheckExpressionParser.parse(expression));
        return r;
    }


    /**
     * CJ-2 W1: the primary-read walk descends into every operand position — a list item included —
     * so a bare column there reads the dataset under evaluation, and a literal in its place does
     * not (the half a list walk that answered "reads" for every member would get wrong).
     */
    @ParameterizedTest
    @MethodSource("operandPlacements")
    void aPrimaryReadIsSeenAtEveryOperandPosition(ExprNesting.Placed placed)
    {
        String reads = placed.text().replace("HIT", "AETERM");
        assertTrue(StudyRuleClassifier.readsPrimaryDataset(nativeCheck(reads)), reads);
        String readsNothing = placed.text().replace("HIT", "\"y\"");
        assertFalse(StudyRuleClassifier.readsPrimaryDataset(nativeCheck(readsNothing)),
                readsNothing);
    }


    /**
     * CJ-2 W1: inside a domain-pinned call's {@code filter=} a bare column is the pinned dataset's,
     * and a dotted reference is a per-primary-row lookup — at every operand position of the filter,
     * a list item included.
     */
    @ParameterizedTest
    @MethodSource("operandPlacements")
    void aPinnedFilterIsWalkedWithPinnedSemanticsAtEveryOperandPosition(ExprNesting.Placed placed)
    {
        String dotted = "record_count(domain=\"DS\", filter=("
                + placed.text().replace("HIT", "DM.DTHFL") + ")) > 0";
        assertTrue(StudyRuleClassifier.readsPrimaryDataset(nativeCheck(dotted)), dotted);
        String bare = "record_count(domain=\"DS\", filter=("
                + placed.text().replace("HIT", "DSDECOD") + ")) > 0";
        assertFalse(StudyRuleClassifier.readsPrimaryDataset(nativeCheck(bare)), bare);
    }

    // ------------------------------------------------- CJ-2 W5


    /** CJ-2 W5 (BOOLRET): the domain-pinned calls, and a call outside the set. */
    @Test
    void isDomainPinnedCallTruthTable()
    {
        for (String pinned : List.of("record_count", "distinct", "sequence", "max", "max_date",
                "min_date", "read_value"))
        {
            assertTrue(StudyRuleClassifier.isDomainPinnedCall(pinned), pinned);
        }
        for (String other : List.of("ds_exists", "upper", "sequence_of", ""))
        {
            assertFalse(StudyRuleClassifier.isDomainPinnedCall(other), other);
        }
    }


    /**
     * CJ-2 W5 (BOOLRET): a {@code Scope} block that carries no facet restricting datasets — here
     * only the per-run {@code Use_Case}, no {@code Domains} at all — leaves the rule unrestricted.
     */
    @Test
    void aScopeWithoutADomainsBlockIsUnrestricted() throws Exception
    {
        Rule r = rule("\"Sensitivity\": \"Study\", \"Scope\": {\"Use_Case\": \"NONCLIN\"},"
                + " \"Check\": {\"expression\": \"not ds_exists(\\\"TS\\\")\"},"
                + " \"Outcome\": {\"Message\": \"m\"}");
        assertNull(java.util.Objects.requireNonNull(r.getScope(), "the Scope block is present")
                .getDomains(), "and carries no Domains facet");
        assertTrue(StudyRuleClassifier.hasUnrestrictedScope(r));
        assertTrue(StudyRuleClassifier.isAnchorEligible(r));
    }

}
