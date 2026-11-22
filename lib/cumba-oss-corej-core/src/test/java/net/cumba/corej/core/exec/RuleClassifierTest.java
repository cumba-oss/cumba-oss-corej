package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import net.cumba.corej.core.RulePackageLoader;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.RuleCore;
import net.cumba.corej.core.model.Sensitivity;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.testkit.MockTable;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Unit coverage for {@link RuleClassifier} — the {@code Sensitivity} rules (plan &sect;4.4), the
 * dataset-anchor accessor (&sect;3.9) and the shape-B execution pins. The {@code Rule_Type} cascade
 * it once covered was retired by {@code PLAN-leaf-scope-domain-inference.md} phase 7.
 *
 * <p>
 * Rules are built by binding JSON through the production mapper rather than by hand-constructing
 * model objects, so the tests exercise the same {@code Check} binding the loader uses.
 * </p>
 */
class RuleClassifierTest
{

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static Rule rule(String json)
    {
        try
        {
            Rule bound = MAPPER.readValue(json, Rule.class);
            // An external binder must materialise the Bindings itself (7b) — see
            // RulePackageLoader.materialiseBindings' javadoc.
            RulePackageLoader.materialiseBindings(bound);
            return bound;
        }
        catch (Exception e)
        {
            throw new IllegalArgumentException("bad test fixture: " + json, e);
        }
    }


    private static Sensitivity sensitivity(String json)
    {
        return RuleClassifier.deriveSensitivity(rule(json)).value();
    }


    /**
     * {@code PLAN-corej-engine-sdtm-increment-gaps} unit-1 review (i) L1: a list that answers per
     * row is a RECORD read even when its column operand is the Check's only per-row read; the
     * dataset-level form of the same function stays DATASET.
     */
    @Test
    void aPerRowListBindingIsRecordWhileItsDatasetFormIsDataset()
    {
        String bound = "ct_class_terms(ct_class=\\\"Questionnaire\\\", ct_role=\\\"Test Code\\\","
                + " instrument=QSCAT)";
        String unbound = "ct_class_terms(ct_class=\\\"Questionnaire\\\", ct_role=\\\"Test Code\\\")";
        assertEquals(Sensitivity.RECORD, sensitivity(binding(bound)), "instrument= bound");
        assertEquals(Sensitivity.DATASET, sensitivity(binding(unbound)), "the aggregate form");
        assertEquals(Sensitivity.RECORD,
                sensitivity(binding("get_parent_model_column_order(RDOMAIN)")),
                "the parent model order of each row");
    }


    /**
     * {@code PLAN-engine-gap-define-has-no-data} row 6b (CL-EG2 MED-1): the companion shape — a
     * binding of {@code define_no_data_dataset_names()} read by {@code not empty(…)} — derives
     * {@code STUDY}. Without the name in {@code ListFunctionSupport.FUNCTION_NAMES}
     * {@code callUsage} gave the call no usage and the derivation answered {@code null}.
     */
    @Test
    void theCompanionShapeOverTheNoDataListDerivesStudy()
    {
        assertEquals(Sensitivity.STUDY,
                sensitivity("{\"Bindings\":[{\"name\":\"$no_data_datasets\",\"expression\":"
                        + "\"define_no_data_dataset_names()\"}],"
                        + "\"Check\":{\"expression\":\"not empty($no_data_datasets)\"}}"));
    }


    /**
     * {@code PLAN-engine-gap-define-version-accessor} row 1b (EGV-D12): a rule reading only
     * {@code define_version()} derives {@code STUDY} — the run-level define fact, like
     * {@code define_available()}. Without the name in
     * {@code ScalarMetadataFunctions.FUNCTION_NAMES} {@code callUsage} gave the call no usage.
     */
    @Test
    void aRuleReadingOnlyTheDefineVersionDerivesStudy()
    {
        assertEquals(Sensitivity.STUDY, sensitivity(
                "{\"Check\":{\"expression\":\"starts_with(define_version(), \\\"2.1\\\")\"}}"));
    }


    private static String binding(String aExpression)
    {
        return "{\"Bindings\":[{\"name\":\"$b\",\"expression\":\"" + aExpression + "\"}],"
                + "\"Check\":{\"expression\":\"not empty($b)\"}}";
    }


    /** A Check with a single condition, in the operator's expression spelling. */
    private static String leaf(String name, String operator)
    {
        String expression = switch (operator)
        {
        case "ds_not_exists" -> "not ds_exists(\\\"" + name + "\\\")";
        case "var_not_exists" -> "not var_exists(\\\"" + name + "\\\")";
        case "var_is_empty" -> "var_is_empty(" + name + ")";
        case "var_is_single_value" -> "var_is_single_value(" + name + ")";
        case "var_is_all_missing" -> "var_is_all_missing(" + name + ")";
        case "non_empty" -> "not empty(" + name + ")";
        default -> throw new IllegalArgumentException(operator);
        };
        return "{\"Check\":{\"all\":[{\"expression\":\"" + expression + "\"}]}}";
    }

    /**
     * Shape-B execution pins (EC-77): a top-level {@code ds_exists} guard beside genuine data
     * leaves retains its native expression, infers the {@code {ROW}} domain and executes row-level
     * — nothing type-shaped decides it any more.
     */
    @Nested
    class ShapeBExecution
    {

        @Test
        void aShapeBRuleRetainsItsCheckExprAndExecutes()
        {
            Rule r = executable(rule(shapeB()));
            r.setSensitivity(Sensitivity.RECORD);
            RulePackageLoader.installNativeExpr(r);
            assertNotNull(r.getCheckExpr(), "ds_exists compiles context-independently"
                    + " (ExprCompiler.ExistsMode.DATASET), so the expr is retained");

            RuleExecutionResult result = RuleRunnerCalls.execute(r, sv(), tvResolver(), null, null,
                    null);
            assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(),
                    () -> "shape B must execute, got: " + result.getStatusMessage());
            assertEquals(1, result.getViolations().size(),
                    "ds_exists(TV) holds and row 1 has an empty VISIT");
            assertEquals(1, result.getViolations().get(0).getRow());
        }


        @Test
        void theInferredDomainIsRowAndRoutesShapeBRowLevel()
        {
            // The inverted control of the pre-leaf-scope days: forcing Domain Presence Check onto
            // the identical rule made RulePackageLoader.retainsExpr decline the row-level expr
            // and execution hard-ERROR ("no native expression form") — the defect EC-77 closed.
            // Since PLAN-leaf-scope-domain-inference.md no type exists: the inferred {ROW} domain
            // routes the rule row-level.
            Rule r = executable(rule(shapeB()));
            r.setSensitivity(Sensitivity.RECORD);
            RulePackageLoader.installNativeExpr(r);
            assertNotNull(r.getCheckExpr(), "retention no longer consults the type");
            assertEquals(net.cumba.corej.core.expr.eval.Domain.ROW, r.getEvaluationDomain());

            RuleExecutionResult result = RuleRunnerCalls.execute(r, sv(), tvResolver(), null, null,
                    null);
            assertEquals(RuleExecutionStatus.EXECUTED, result.getStatus(),
                    () -> "shape B must execute whatever the type says: "
                            + result.getStatusMessage());
            assertEquals(1, result.getViolations().size());
            assertEquals(1, result.getViolations().get(0).getRow());
        }


        /** Shape B: a top-level {@code ds_exists} guard conjunct plus real data-column leaves. */
        private static String shapeB()
        {
            return "{\"Check\":{\"all\":[{\"expression\": \"ds_exists(\\\"TV\\\")\"},"
                    + "{\"expression\": \"empty(VISIT)\"}]}}";
        }


        /** The dataset under evaluation: SV with one empty VISIT at row 1. */
        private static IDataTable sv()
        {
            return MockTable.of().col("VISIT", "WEEK 1", "", "WEEK 2").build();
        }


        /** A submission where TV is present, so the guard holds. */
        private static DatasetResolver tvResolver()
        {
            IDataTable tv = MockTable.of().col("VISIT", "WEEK 1", "WEEK 2").build();
            return name -> "TV".equals(name) ? tv : null;
        }


        /** Adds the identity and outcome fields execution requires. */
        private static Rule executable(Rule r)
        {
            RuleCore core = new RuleCore();
            core.setId("CORE-EC77-B");
            r.setCore(core);
            Outcome outcome = new Outcome();
            outcome.setMessage("shape-B guard test");
            r.setOutcome(outcome);
            return r;
        }

    }


    /**
     * Inlined operation calls: {@code RuleClassifier.deriveSensitivity} reads a bare call by the
     * same operation-expression parser as a declared operation, honouring {@code group=} and
     * {@code domain=} keyword arguments.
     */
    @Nested
    class InlinedOperationCalls
    {

        @Test
        void aGroupKwargMakesTheUsageRecordScoped()
        {
            assertEquals(Sensitivity.RECORD, sensitivity("{\"Check\":{\"expression\":"
                    + "\"max_date(DSSTDTC, domain=\\\"DS\\\", group=[USUBJID]) > date(RFSTDTC)\"}}"));
        }


        @Test
        void aSignalFreeCheckDerivesNothingInsteadOfGuessing()
        {
            // No data column and an empty operation-usage view (plan PLAN-classifier-redesign
            // §2.2): an absent signal is not evidence of a record-data rule — the derivation
            // must refuse rather than answer confidently from nothing.
            Rule r = rule("{\"Check\":{\"expression\":\"1 == 1\"}}");
            RuleClassifier.Derived<Sensitivity> s = RuleClassifier.deriveSensitivity(r);
            assertNull(s.value());
            assertEquals(RuleClassifier.Confidence.NONE, s.confidence());
        }


        @Test
        void aPlainColumnsOnlyCheckIsRecord()
        {
            // Positive evidence, not absence of evidence (Q2): with operation calls visible as
            // usages, a plain column genuinely demands the contents frame. Record stays LIKELY
            // rather than CERTAIN: a per-record leaf is a necessary, not a sufficient, sign.
            RuleClassifier.Derived<Sensitivity> s = RuleClassifier.deriveSensitivity(
                    rule("{\"Check\":{\"all\":[{\"expression\": \"AESEV == \\\"MILD\\\"\"}]}}"));
            assertEquals(Sensitivity.RECORD, s.value());
            assertEquals(RuleClassifier.Confidence.LIKELY, s.confidence());
        }


        @Test
        void aStudyLevelOperationCallDoesNotCountAsReadingTheDataset()
        {
            // The call-form twin of studyLevelOperationsDoNotCountAsReadingTheDataset: an inline
            // dataset_names() interrogates the study inventory, so nothing reads the dataset
            // under evaluation and the finding has no dataset to attach to.
            assertEquals(Sensitivity.STUDY, sensitivity("{\"Check\":{\"expression\":"
                    + "\"not contains_all(dataset_names(), dataset_names())\"}}"));
        }

    }


    @Nested
    class SensitivityRules
    {

        @Test
        void groupingVariablesMakeItGroup()
        {
            assertEquals(Sensitivity.GROUP,
                    sensitivity("{\"Grouping\":{\"Variables\":[\"USUBJID\"]},\"Check\":{\"all\":[{"
                            + "\"expression\":\"not empty(AVAL)\"}]}}"));
        }


        @Test
        void aMissingDatasetWithNoAnchorIsStudy()
        {
            assertEquals(Sensitivity.STUDY, sensitivity(leaf("DM", "ds_not_exists")));
        }


        @Test
        void anEntailedPositiveAnchorMakesItDatasetNotStudy()
        {
            assertEquals(Sensitivity.DATASET,
                    sensitivity("{\"Check\":{\"all\":[{\"expression\": \"ds_exists(\\\"MS\\\")\"},"
                            + "{\"expression\": \"not ds_exists(\\\"MB\\\")\"}]}}"));
        }


        @Test
        void aSingleBranchAnyStillEntailsItsAnchor()
        {
            assertEquals(Sensitivity.DATASET, sensitivity(
                    "{\"Check\":{\"any\":[{\"expression\": \"ds_exists(\\\"TT\\\")\"}]}}"));
        }


        @Test
        void aMissingVariableIsNotStudyBecauseItAttachesToTheDataset()
        {
            // §3.3 refinement: only a missing DATASET has nowhere to attach; a missing variable
            // attaches to the dataset under evaluation, which by definition exists.
            assertEquals(Sensitivity.DATASET, sensitivity(leaf("STUDYID", "var_not_exists")));
        }


        @Test
        void presenceOnlyChecksAreDatasetLevel()
        {
            assertEquals(Sensitivity.DATASET,
                    sensitivity(
                            "{\"Check\":{\"all\":[{\"expression\": \"var_exists(\\\"TRTPGy\\\")\"},"
                                    + "{\"expression\": \"not var_exists(\\\"TRTPGyN\\\")\"}]}}"));
        }


        /**
         * The DATASET rationale lists the leaves it judged, capped at four so it stays readable: a
         * fifth leaf is counted, not printed.
         */
        @Test
        void theDatasetRationaleCapsTheLeafListAtFour()
        {
            StringBuilder leaves = new StringBuilder();
            for (int i = 1; i <= 5; i++)
            {
                leaves.append(i == 1 ? "" : ",").append("{\"expression\": \"var_exists(\\\"A")
                        .append(i).append("\\\")\"}");
            }
            RuleClassifier.Derived<Sensitivity> s = RuleClassifier
                    .deriveSensitivity(rule("{\"Check\":{\"all\":[" + leaves + "]}}"));
            assertEquals(Sensitivity.DATASET, s.value());
            assertTrue(s.rationale().contains(", … +1)"), s.rationale());
            assertTrue(s.rationale().contains("A4"), s.rationale());
            assertFalse(s.rationale().contains("A5"), s.rationale());
        }


        @Test
        void aPerRecordLeafMakesItRecord()
        {
            assertEquals(Sensitivity.RECORD, sensitivity(
                    "{\"Check\":{\"all\":[{\"expression\": \"AESEV not in [\\\"MILD\\\"]\"}]}}"));
        }


        @Test
        void aDatasetConstantColumnStaysDatasetLevel()
        {
            // §3.4: DOMAIN is constant within a dataset, so a regex on it is one verdict per
            // dataset — and the regex operand must not be misread as a column reference.
            assertEquals(Sensitivity.DATASET, sensitivity(
                    "{\"Check\":{\"all\":[{\"expression\": \"DOMAIN =~ /^[^A-Z]/\"}]}}"));
        }


        @Test
        void aRecordScopedOperationMakesItRecord()
        {
            // `row_max` is a per-row registry function (a GroupedResult from the operation
            // executor before wave 3 ported it).
            assertEquals(Sensitivity.RECORD, sensitivity(
                    "{\"Bindings\":[{\"name\": \"$last\", \"expression\": \"row_max(name_pattern=\\\"^SE.*DTC$\\\")\"}],\"Check\":{\"all\":[{\"expression\": \"$last == true\"}]}}"));
        }


        @Test
        void aGroupedOperationIsRecordScopedWhateverItsOperator()
        {
            assertEquals(Sensitivity.RECORD, sensitivity(
                    "{\"Bindings\":[{\"name\": \"$n\", \"expression\": \"record_count(group=[USUBJID])\"}],\"Check\":{\"all\":[{\"expression\": \"$n > 1\"}]}}"));
        }


        @Test
        void studyLevelOperationsDoNotCountAsReadingTheDataset()
        {
            assertEquals(Sensitivity.STUDY, sensitivity(
                    "{\"Bindings\":[{\"name\": \"$ds\", \"expression\": \"dataset_names()\"}],"
                            + "\"Check\":{\"all\":[{\"expression\":"
                            + "\"not contains_all($ds, $ds)\"}]}}"));
        }


        /**
         * The {@code FDA-SD9714} / {@code PMDA-SD9714} regression.
         *
         * <p>
         * &#9940; Both leaves are dataset-wide facts, so the conjunction is one verdict per
         * dataset. Deriving {@code Record} here means the rule emits <b>one finding per record</b>
         * on every Findings dataset that omits {@code --ORRESU} and carries a non-empty
         * {@code --ORRES} — and the rule was minted (2026-08-27, {@code Fix #330}) precisely to
         * <em>replace</em> such a flood with a single "the units variable is missing" finding.
         * </p>
         *
         * <p>
         * Measured {@code Record}/{@code LIKELY} before {@code var_is_empty} was registered in
         * {@code BroadcastFold.BROADCAST_COLUMN_PREDICATES}, with the rationale
         * <i>"var_is_empty(--ORRES) — --ORRES is a per-record column"</i>: the compiled plan paints
         * one boolean over every row, but no vocabulary told the classifier so.
         * </p>
         */
        @Test
        void aBroadcastColumnPredicateBesideAPresenceLeafIsDatasetNotAPerRecordFlood()
        {
            RuleClassifier.Derived<Sensitivity> s = RuleClassifier.deriveSensitivity(
                    rule("{\"Check\":{\"expression\":\"not var_is_empty(--ORRES) and not"
                            + " var_exists(\\\"--ORRESU\\\")\"}}"));
            assertEquals(Sensitivity.DATASET, s.value(),
                    () -> "Record here is one finding per record: " + s.rationale());
            assertEquals(RuleClassifier.Confidence.CERTAIN, s.confidence());
            assertEquals(Sensitivity.DATASET, sensitivity(leaf("AEORRES", "var_is_empty")));
        }


        @Test
        void theTwoNewColumnStatusPredicatesDeriveDatasetLikeVarIsEmpty()
        {
            // PLAN-present-empty-column-fold: all three share BROADCAST_COLUMN_PREDICATES (the
            // single source), so a rule built only on them is one dataset fact (SD9714 precedent).
            assertEquals(Sensitivity.DATASET, sensitivity(leaf("AEORRES", "var_is_single_value")));
            assertEquals(Sensitivity.DATASET, sensitivity(leaf("AEORRES", "var_is_all_missing")));
            RuleClassifier.Derived<Sensitivity> s = RuleClassifier.deriveSensitivity(
                    rule("{\"Check\":{\"expression\":\"var_is_single_value(AESEV) and not"
                            + " var_is_all_missing(--STDTC)\"}}"));
            assertEquals(Sensitivity.DATASET, s.value(), s.rationale());
        }


        /**
         * The three cursor-form {@code var_is_empty} rules ({@code FDA-SD1078},
         * {@code PMDA-SD1078}, {@code FDA-SD1149}) must <b>not</b> move: one finding per variable
         * is exactly right for <i>"every Permissible variable that is entirely null"</i>.
         *
         * <p>
         * {@code nonDatasetReason} keys on the operator name alone, so the new short-circuit
         * silences the {@code var_is_empty} leaf for these rules too — but
         * {@link RuleClassifier#deriveSensitivity} scans <em>every</em> leaf, and the sibling
         * {@code varname() in $…} leaf lowers to {@code is_contained_by(variable_name)}, which
         * classifies {@code VARIABLE_META} and yields a reason on its own. That leaf is first in
         * document order, so even the rationale string is unchanged — pinned verbatim below against
         * the value measured before the change.
         * </p>
         */
        @Test
        void theCursorFormVarIsEmptyRulesKeepTheirRecordDerivationAndRationale()
        {
            RuleClassifier.Derived<Sensitivity> s = RuleClassifier
                    .deriveSensitivity(rule("{\"Bindings\":[{\"name\":\"$permissible_variables\","
                            + "\"expression\":\"get_dataset_filtered_variables(key_name=\\\"core\\\","
                            + " key_value=\\\"Perm\\\")\"}],\"Check\":{\"expression\":\"varname() in"
                            + " $permissible_variables and var_is_empty(varname())\"}}"));
            assertEquals(Sensitivity.RECORD, s.value());
            assertEquals(RuleClassifier.Confidence.LIKELY, s.confidence());
            assertEquals(
                    "is_contained_by(variable_name) — variable_name is variable-level metadata,"
                            + " evaluated once per variable rather than yielding a single dataset verdict",
                    s.rationale());
        }

    }


    @Nested
    class Anchors
    {

        @Test
        void reportsTheNamedAnchorDatasets()
        {
            Rule r = rule("{\"Check\":{\"all\":[{\"expression\": \"ds_exists(\\\"TA\\\")\"},"
                    + "{\"expression\": \"not ds_exists(\\\"EX\\\")\"}]}}");
            assertEquals(List.of("TA"), RuleClassifier.datasetAnchors(r));
        }


        @Test
        void onlyTheExplicitDatasetPresenceSpellingAnchors()
        {
            // The retired generic `exists` (rejected at load) anchors nothing; the column form
            // anchors nothing; only ds_exists names a dataset.
            Rule generic = rule("{\"Check\":{\"all\":[{\"expression\": \"exists(TA)\"}]}}");
            assertTrue(RuleClassifier.datasetAnchors(generic).isEmpty());
            Rule column = rule(
                    "{\"Check\":{\"all\":[{\"expression\": \"var_exists(\\\"TA\\\")\"}]}}");
            assertTrue(RuleClassifier.datasetAnchors(column).isEmpty());
            Rule dataset = rule(
                    "{\"Check\":{\"all\":[{\"expression\": \"ds_exists(\\\"TA\\\")\"}]}}");
            assertEquals(List.of("TA"), RuleClassifier.datasetAnchors(dataset));
        }


        @Test
        void aNegatedAnchorDoesNotCount()
        {
            Rule r = rule(
                    "{\"Check\":{\"all\":[{\"not\":{\"expression\": \"ds_exists(\\\"TA\\\")\"}}]}}");
            assertTrue(RuleClassifier.datasetAnchors(r).isEmpty());
        }


        @Test
        void anUnentailedAnchorUnderAMultiBranchAnyDoesNotCount()
        {
            Rule r = rule("{\"Check\":{\"any\":[{\"expression\": \"ds_exists(\\\"TA\\\")\"},"
                    + "{\"expression\": \"ds_exists(\\\"TE\\\")\"}]}}");
            assertTrue(RuleClassifier.datasetAnchors(r).isEmpty());
        }

    }


    @Nested
    class Degenerate
    {

        @Test
        void anAbsentCheckDerivesNothing()
        {
            RuleClassifier.Derived<Sensitivity> s = RuleClassifier.deriveSensitivity(rule("{}"));
            assertNull(s.value());
            assertEquals(RuleClassifier.Confidence.NONE, s.confidence());
            assertFalse(s.rationale().isEmpty());
        }


        @Test
        void everyDerivationCarriesARationale()
        {
            Rule r = rule(leaf("AESEQ", "non_empty"));
            assertFalse(RuleClassifier.deriveSensitivity(r).rationale().isBlank());
        }


        @Test
        void aLiteralValueIsNeverReadAsAnOperand()
        {
            // `equal_to` with value_is_literal must not contribute "variable_label" as a
            // metadata operand — the rule stays a per-record column check.
            assertEquals(Sensitivity.RECORD, sensitivity(
                    "{\"Check\":{\"all\":[{\"expression\": \"AEACN == \\\"variable_label\\\"\"}]}}"));
        }


        @Test
        void aColumnValuedOperatorContributesItsValueAsAnOperand()
        {
            // is_not_unique_set's value names key COLUMNS, so the rule reads per-record data.
            assertEquals(Sensitivity.RECORD, sensitivity("{\"Check\":{\"all\":[{\"expression\":"
                    + "\"not is_unique_set([DSCAT, USUBJID, EPOCH])\"}]}}"));
        }


        /**
         * Owner requirement #1 (2026-08-23): {@code is_unique_set([A, B, …])} carries its key tuple
         * as ONE list operand, and {@code atom(Expr)} reads operands off the positional slots —
         * without a LIST arm every flattened rule would classify with NO operands. The
         * classification must be identical between the old and the new spelling for every §2.3
         * shape (verdict AND rationale).
         */
        @Test
        void theSingleListSpellingClassifiesExactlyAsTheOldSpelling()
        {
            String[][] pairs =
            {
                    {
                            "not is_unique_set(USUBJID, keys=[DOMAIN])",
                            "not is_unique_set([USUBJID, DOMAIN])"
                    },
                    {
                            "not is_unique_set(IETESTCD, DOMAIN)",
                            "not is_unique_set([IETESTCD, DOMAIN])"
                    },
                    {
                            "not is_unique_set(ETCD)", "not is_unique_set([ETCD])"
                    },
                    {
                            "not is_unique_set(USUBJID, keys=[--TESTCD, $natural_key])",
                            "not is_unique_set([USUBJID, --TESTCD, $natural_key])"
                    },
                    {
                            "not is_unique_set(STUDYID, keys=[$define_key_variables])",
                            "not is_unique_set([STUDYID, $define_key_variables])"
                    },
                    {
                            "var_exists(TAETORD) and not is_unique_set(TAETORD, keys=[ARMCD])",
                            "var_exists(TAETORD) and not is_unique_set([TAETORD, ARMCD])"
                    },
                    {
                            // CJ-2 W1: a leading $ member — the LIST arm reads the members as
                            // the positionals were read (operand 0 a usage, no name); a reading
                            // through the declared column parameters would name USUBJID instead
                            "not is_unique_set($natural_key, USUBJID)",
                            "not is_unique_set([$natural_key, USUBJID])"
                    },
            };
            for (String[] pair : pairs)
            {
                // The OLD shape, held as a native expression so the classifier reads the authored
                // positional/keys= operands (the pre-2026-08-23 atom arm) — the deserializer
                // would otherwise lower it to a leaf and re-raise it in the NEW shape.
                RuleClassifier.Derived<Sensitivity> before = RuleClassifier
                        .deriveSensitivity(nativeRule(pair[0]));
                // The NEW shape on the production path (deserialize → leaf → CheckToExpr raise,
                // which is where every shipped rule now arrives as a single LIST operand)…
                RuleClassifier.Derived<Sensitivity> after = RuleClassifier
                        .deriveSensitivity(boundRule(pair[1]));
                // …and held native, so the LIST arm is exercised on the authored Expr too.
                RuleClassifier.Derived<Sensitivity> afterNative = RuleClassifier
                        .deriveSensitivity(nativeRule(pair[1]));
                assertNotNull(before.value(), pair[0] + " must classify to a verdict");
                for (RuleClassifier.Derived<Sensitivity> d : List.of(after, afterNative))
                {
                    assertEquals(before.value(), d.value(), pair[1]);
                    assertEquals(before.confidence(), d.confidence(), pair[1]);
                    assertEquals(before.rationale(), d.rationale(), pair[1]);
                }
                assertEquals(RuleClassifier.datasetAnchors(nativeRule(pair[0])),
                        RuleClassifier.datasetAnchors(boundRule(pair[1])), pair[1]);
            }
        }


        /** The rule bound through the production mapper (lowered to a leaf where possible). */
        private static Rule boundRule(String expression)
        {
            return rule(
                    "{\"Check\":{\"expression\":\"" + expression.replace("\"", "\\\"") + "\"}}");
        }


        /** The rule holding the parsed expression natively — the classifier reads it as is. */
        private static Rule nativeRule(String expression)
        {
            Rule r = new Rule();
            r.setCheck(new net.cumba.corej.core.model.CheckConditionExpression(
                    net.cumba.corej.core.expr.CheckExpressionParser.parse(expression), expression));
            return r;
        }

    }


    /**
     * A call whose columns arrive through its <em>declared</em> column parameters rather than its
     * first two positionals (review round 1 M3 of {@code PLAN-function-surface-wave1}, generalised
     * by review round 2 L-1). Before round 2 the descriptor was read only when the call had no
     * positional at all; a non-column positional (a numeric literal here) left the leaf without an
     * operand, the Check signal-free, and no {@code Sensitivity} derived — the runner then
     * collapses a per-row BitSet to ONE finding. These drive the classifier directly, so both arms
     * are reached: the predicate arm ({@code atom}) and the operand-position arm
     * ({@code operandText}), which a {@code $p == true} binding never reaches because
     * {@code BindingInliner} folds it.
     */
    @Nested
    class KeywordColumnOperands
    {

        @Test
        void aNonColumnPositionalInPredicatePositionReadsTheKeywordColumns()
        {
            RuleClassifier.Derived<Sensitivity> s = RuleClassifier.deriveSensitivity(
                    rule("{\"Check\":{\"expression\":\"is_last_in_group(by=1, group=[G])\"}}"));
            assertEquals(Sensitivity.RECORD, s.value(), s.rationale());
            assertTrue(s.rationale().contains("G is a per-record column"), s.rationale());
        }


        @Test
        void aNonColumnPositionalInOperandPositionReadsTheKeywordColumns()
        {
            RuleClassifier.Derived<Sensitivity> s = RuleClassifier.deriveSensitivity(rule(
                    "{\"Check\":{\"expression\":\"is_last_in_group(by=1, group=[G]) == true\"}}"));
            assertEquals(Sensitivity.RECORD, s.value(), s.rationale());
            assertTrue(s.rationale().contains("G is a per-record column"), s.rationale());
        }


        @Test
        void aKeywordOnlyCallInOperandPositionReadsTheKeywordColumns()
        {
            // The operand-position arm with no positional at all (round 1's own case, which its
            // test reached only in predicate position).
            RuleClassifier.Derived<Sensitivity> s = RuleClassifier
                    .deriveSensitivity(rule("{\"Check\":{\"expression\":"
                            + "\"is_last_in_group(by=ORD, group=[G]) == true\"}}"));
            assertEquals(Sensitivity.RECORD, s.value(), s.rationale());
            assertTrue(s.rationale().contains("ORD is a per-record column"), s.rationale());
        }


        /**
         * CJ-2 W1: a sort-key descriptor at a column parameter names the column it wraps (W1b SK),
         * so {@code by=[desc(ORD)]} classifies exactly as {@code by=[ORD]} — verdict and rationale.
         */
        @Test
        void aSortKeyDescriptorReadsTheColumnItWraps()
        {
            RuleClassifier.Derived<Sensitivity> bare = RuleClassifier.deriveSensitivity(rule(
                    "{\"Check\":{\"expression\":\"is_last_in_group(by=[ORD], group=[G]) == true\"}}"));
            RuleClassifier.Derived<Sensitivity> wrapped = RuleClassifier
                    .deriveSensitivity(rule("{\"Check\":{\"expression\":"
                            + "\"is_last_in_group(by=[desc(ORD)], group=[G]) == true\"}}"));
            assertTrue(bare.rationale().contains("ORD is a per-record column"), bare.rationale());
            assertEquals(bare.value(), wrapped.value(), wrapped.rationale());
            assertEquals(bare.rationale(), wrapped.rationale());
        }


        /**
         * {@code PLAN-feature-engine-language} EL1-P2: a {@code num(COL)} sort key names the column
         * it converts, so {@code by=num(ORD)} classifies exactly as {@code by=ORD} — before EL1 it
         * was a computed member, an UNRESOLVED usage.
         */
        @Test
        void aNumericSortKeyReadsTheColumnItConverts()
        {
            RuleClassifier.Derived<Sensitivity> bare = RuleClassifier.deriveSensitivity(rule(
                    "{\"Check\":{\"expression\":\"is_last_in_group(by=[ORD], group=[G]) == true\"}}"));
            for (String key : List.of("num(ORD)", "[asc(num(ORD))]"))
            {
                RuleClassifier.Derived<Sensitivity> numeric = RuleClassifier
                        .deriveSensitivity(rule("{\"Check\":{\"expression\":"
                                + "\"is_last_in_group(by=" + key + ", group=[G]) == true\"}}"));
                assertEquals(bare.value(), numeric.value(), numeric.rationale());
                assertEquals(bare.rationale(), numeric.rationale(), key);
            }
        }


        @Test
        void anOperationReferenceAtAColumnParameterIsAUsageNotAColumnName()
        {
            // Aligned with operandText: a $-reference is an operation usage, never an operand
            // name, whichever slot it is bound to. Before round 2 the descriptor walk named
            // "$x" as the leaf's first column.
            RuleClassifier.Derived<Sensitivity> s = RuleClassifier.deriveSensitivity(rule(
                    "{\"Check\":{\"expression\":" + "\"is_last_in_group(by=$x, group=[G])\"}}"));
            assertEquals(Sensitivity.RECORD, s.value(), s.rationale());
            assertTrue(s.rationale().contains("G is a per-record column"), s.rationale());
            assertFalse(s.rationale().contains("$x (unresolved)"), s.rationale());
        }


        @Test
        void aColumnPositionalKeepsThePositionalReading()
        {
            // No existing classification moves: a call whose first positional IS a column keeps
            // naming it, and its keyword columns are not consulted.
            RuleClassifier.Derived<Sensitivity> s = RuleClassifier.deriveSensitivity(
                    rule("{\"Check\":{\"expression\":\"is_last_in_group(by=ORD, group=[G])\"}}"));
            assertEquals(Sensitivity.RECORD, s.value(), s.rationale());
            assertTrue(s.rationale().contains("ORD is a per-record column"), s.rationale());
        }

    }

    /**
     * W5 ({@code PLAN-grouped-aggregate-functions} D-W5-7): a grouped aggregate call in a compiled
     * binding denotes the usage its operation denoted — a grouped aggregate resolves per primary
     * row (RECORD), whatever its domain; its foreign columns name no operand of the primary.
     */
    @Test
    void aGroupedAggregateFunctionBindingIsRecordSensitive()
    {
        assertEquals(Sensitivity.RECORD, sensitivity("{\"Bindings\":[{\"name\":\"$v\","
                + "\"expression\":\"max_date(DSSTDTC, domain=\\\"DS\\\", group=[USUBJID])\"}],"
                + "\"Check\":{\"expression\":\"date(RFXENDTC) != $v\"}}"));
        assertEquals(Sensitivity.RECORD, sensitivity("{\"Bindings\":[{\"name\":\"$v\","
                + "\"expression\":\"max(AVAL, group=[USUBJID, PARAMCD], filter=(ABLFL == \\\"Y\\\"))\"}],"
                + "\"Check\":{\"expression\":\"AVAL != $v\"}}"));
    }


    /**
     * R5 B-L4: {@code codelist_decode} reads the Define-XML value-level metadata per record, as the
     * {@code vlm_*} accessors do — its operand is {@code define_vlm_codelist_decode}, a per-record
     * read, so a Check that reads only it classifies RECORD, never signal-free.
     */
    @Test
    void codelistDecodeIsAValueLevelMetadataRead()
    {
        RuleClassifier.Derived<Sensitivity> bare = RuleClassifier.deriveSensitivity(
                rule("{\"Check\":{\"expression\":\"empty(codelist_decode())\"}}"));
        assertEquals(Sensitivity.RECORD, bare.value(), bare.rationale());
        assertTrue(bare.rationale().contains("define_vlm_codelist_decode"), bare.rationale());
        RuleClassifier.Derived<Sensitivity> named = RuleClassifier.deriveSensitivity(
                rule("{\"Check\":{\"expression\":\"codelist_decode(DTYPE) == \\\"x\\\"\"}}"));
        assertEquals(Sensitivity.RECORD, named.value(), named.rationale());
    }


    /**
     * R5 A-L3: the computed-member arm of the declared-column walk is the SPLICE member's (a
     * dataset-level list of names resolved at evaluation, W1b SS1) — a computed value at a column
     * parameter that does not splice is no such usage, so it adds no unresolved usage.
     */
    @Test
    void aComputedValueAtANonSplicingColumnParameterIsNoUnresolvedUsage()
    {
        RuleClassifier.Derived<Sensitivity> value = RuleClassifier.deriveSensitivity(
                rule("{\"Check\":{\"expression\":\"dy(1, upper(RFSTDTC)) > 3\"}}"));
        assertFalse(value.rationale().contains("(unresolved)"), value.rationale());
        // the splicing slot keeps it (bound ≡ inline, SS1)
        RuleClassifier.Derived<Sensitivity> spliced = RuleClassifier.deriveSensitivity(rule(
                "{\"Check\":{\"expression\":\"is_not_unique_member_set(members=minus([\\\"USUBJID\\\","
                        + " \\\"X\\\"], subtract=[\\\"X\\\"]), group=minus([\\\"POOLID\\\","
                        + " \\\"X\\\"], subtract=[\\\"X\\\"]))\"}}"));
        assertEquals(Sensitivity.RECORD, spliced.value(), spliced.rationale());
    }

    /**
     * Runbook W3 MA-r2 ({@code PLAN-metadata-accessor-default-level} P1 and its §8 fallback): the
     * classifier reads the rule's <b>raw</b> Check ({@code rule.checkConditions()}), not the
     * load-time canonicalised tree, so a level-less accessor call must be named at the {@code DATA}
     * level exactly as the loader fills it — else {@code ds_name()} reads as an unknown per-record
     * column and a dataset-level rule derives {@code Record} (31 corpus rules moved when the corpus
     * dropped its written {@code "DATA"}). Each short form must derive what its written twin
     * derives, value and rationale alike.
     */
    @Nested
    class DefaultLevelAccessors
    {

        private RuleClassifier.Derived<Sensitivity> derive(String expression)
        {
            return RuleClassifier
                    .deriveSensitivity(rule("{\"Check\":{\"expression\":\"" + expression + "\"}}"));
        }


        private void assertSameAsWritten(String shortForm, String written)
        {
            RuleClassifier.Derived<Sensitivity> s = derive(shortForm);
            RuleClassifier.Derived<Sensitivity> w = derive(written);
            assertEquals(w.value(), s.value(), shortForm + " vs " + written);
            assertEquals(w.rationale(), s.rationale(), shortForm + " vs " + written);
        }


        @Test
        void aLevelLessDatasetAccessorIsADatasetFact()
        {
            assertEquals(Sensitivity.DATASET, derive("prefix(ds_name(), 2) != DOMAIN").value(),
                    "ds_name() is the dataset name at DATA — one verdict per dataset");
            assertSameAsWritten("prefix(ds_name(), 2) != DOMAIN",
                    "prefix(ds_name(\\\"DATA\\\"), 2) != DOMAIN");
            assertSameAsWritten("ds_label() != \\\"x\\\"", "ds_label(\\\"DATA\\\") != \\\"x\\\"");
        }


        @Test
        void aLevelLessVariableAccessorIsVariableMetadata()
        {
            assertSameAsWritten("len(var_label()) > 40", "len(var_label(\\\"DATA\\\")) > 40");
            assertSameAsWritten("var_type() != \\\"Char\\\"",
                    "var_type(\\\"DATA\\\") != \\\"Char\\\"");
            assertSameAsWritten("len(var_label(\\\"AETERM\\\")) > 40",
                    "len(var_label(\\\"AETERM\\\", \\\"DATA\\\")) > 40");
        }
    }


    /**
     * CJ-2 W3: sibling tables for the classifier's gates — each gate's target beside its nearest
     * siblings, asserting the whole derivation (value, confidence and rationale). The expressions
     * are held natively, as authored, so the classifier reads exactly the shape written.
     */
    @Nested
    class SiblingTables
    {

        private static final String VARIABLE_LEVEL = " is variable-level metadata, evaluated once"
                + " per variable rather than yielding a single dataset verdict";

        private static final String NAMED_PER_ROW = " — a column named per row (a computed"
                + " var_exists name, or a colref over a list)";

        private static void assertDerives(String expression, Sensitivity value,
                RuleClassifier.Confidence confidence, String rationale)
        {
            Rule r = new Rule();
            r.setCheck(new net.cumba.corej.core.model.CheckConditionExpression(
                    net.cumba.corej.core.expr.CheckExpressionParser.parse(expression), expression));
            RuleClassifier.Derived<Sensitivity> d = RuleClassifier.deriveSensitivity(r);
            assertEquals(value, d.value(), expression + ": " + d.rationale());
            assertEquals(confidence, d.confidence(), expression);
            assertEquals(rationale, d.rationale(), expression);
        }


        private static void assertRecord(String expression, String rationale)
        {
            assertDerives(expression, Sensitivity.RECORD, RuleClassifier.Confidence.LIKELY,
                    rationale);
        }


        private static void assertDataset(String expression, String leaves)
        {
            assertDerives(expression, Sensitivity.DATASET, RuleClassifier.Confidence.CERTAIN,
                    "every Check leaf is a dataset-level fact (" + leaves
                            + ") — one verdict per dataset");
        }


        /**
         * A call's usage resolves per variable when its descriptor says its result is a
         * per-variable map, per record when it groups by a key that varies within the dataset — a
         * column or a quoted member by its name, a nested list by its own members — and once per
         * dataset otherwise: no group, a dataset-constant key, or a member that names no key.
         */
        @Test
        void anOperationResolvesAtTheScopeItsDescriptorAndGroupGiveIt()
        {
            assertRecord("cross_dataset_variable_metadata(\"label\", domain=\"DM\") == \"x\"",
                    "equal_to(cross_dataset_variable_metadata()) — operation"
                            + " cross_dataset_variable_metadata resolves per variable");
            assertDataset("extract_metadata(\"dataset_size\") > 5",
                    "greater_than(extract_metadata())");
            String perRecord = "greater_than(max()) — operation max resolves per record";
            assertRecord("max(AVAL, group=[USUBJID]) > 1", perRecord);
            assertRecord("max(AVAL, group=[\"USUBJID\"]) > 1", perRecord);
            assertRecord("max(AVAL, group=[[USUBJID]]) > 1", perRecord);
            assertDataset("max(AVAL, group=[STUDYID]) > 1", "greater_than(max())");
            assertDataset("max(AVAL, group=[\"STUDYID\"]) > 1", "greater_than(max())");
            assertDataset("max(AVAL, group=[[STUDYID]]) > 1", "greater_than(max())");
            assertDataset("max(AVAL, group=[5]) > 1", "greater_than(max())");
        }


        /**
         * A metadata accessor names its operand by scope and level — standing alone as a predicate
         * as well as compared, and when the call is not reversible to an authorable operand (a
         * quoted target, a {@code dataset=} keyword), where the class is rebuilt from the scope and
         * the level literal: {@code var_} / {@code ds_} stripped, {@code type} read as
         * {@code data_type}.
         */
        @Test
        void anAccessorNamesItsOperandByScopeAndLevel()
        {
            assertDataset("ds_label()", "dataset_label");
            assertRecord("var_label()", "variable_label — variable_label" + VARIABLE_LEVEL);
            assertRecord("var_label(\"AESEV\", \"DATA\") != \"x\"",
                    "not_equal_to(variable_label) — variable_label" + VARIABLE_LEVEL);
            assertRecord("var_type(\"AESEV\", \"LIBRARY\") != \"Char\"",
                    "not_equal_to(library_variable_data_type) — library_variable_data_type"
                            + VARIABLE_LEVEL);
            assertRecord("var_label(\"AESEV\", \"DEFINE\") != \"x\"",
                    "not_equal_to(define_variable_label) — define_variable_label" + VARIABLE_LEVEL);
            assertDataset("ds_label(dataset=\"DM\") != \"x\"", "not_equal_to(dataset_label)");
            assertDataset("ds_name(\"LIBRARY\", dataset=\"DM\") != \"x\"",
                    "not_equal_to(library_dataset_name)");
            assertDataset("ds_label(\"DEFINE\", dataset=\"DM\") != \"x\"",
                    "not_equal_to(define_dataset_label)");
        }


        /**
         * A reference standing alone as a predicate: a {@code $} name no binding inlined is an
         * unresolved usage (worst case, per record), a column is an operand.
         */
        @Test
        void aBareReferencePredicateIsAUsageOrAnOperandByItsKind()
        {
            assertRecord("$flag", "(unresolved)() — operation (unresolved) resolves per record");
            assertRecord("AEFLAG", "AEFLAG — AEFLAG is a per-record column");
        }


        /** A {@code colref} over a list literal or a {@code $} list names its column per row. */
        @Test
        void aColrefOverAListFormArgumentNamesItsColumnPerRow()
        {
            assertRecord("colref([\"AESEV\", \"AETERM\"]) == \"x\"",
                    "equal_to(colref())" + NAMED_PER_ROW);
            assertRecord("colref($names) == \"x\"", "equal_to((unresolved)())" + NAMED_PER_ROW);
        }


        /**
         * CJ-2 W7 (MATH, the {@code |=} folds): a column named per row inside ANY argument or
         * keyword value of an enclosing call still names it per row — under a wrapper's positional
         * and under a keyword the positionals do not share.
         */
        @Test
        void aColumnNamedPerRowInsideAnArgumentOrAKeywordIsSeen()
        {
            assertRecord("upper(colref([\"AESEV\", \"AETERM\"])) == \"x\"",
                    "equal_to(colref())" + NAMED_PER_ROW);
            assertRecord("lpad(AESEV, 3, fill=colref([\"A\", \"B\"])) == \"x\"",
                    "equal_to(AESEV)" + NAMED_PER_ROW);
        }


        /**
         * CJ-2 W7 (BOUND): the declared column parameters of a COLLECTOR call are read only as far
         * as the call binds them — {@code tuple} with exactly its two leading arguments has no
         * collector element to read, and with more elements than parameters the walk stops at the
         * collector, never past the descriptor.
         */
        @Test
        void aCollectorCallsDeclaredColumnsAreReadWithinTheBinding()
        {
            RuleClassifier.Derived<Sensitivity> none = RuleClassifier
                    .deriveSensitivity(nativeCheck("tuple(1, 2) == \"x\""));
            assertNull(none.value(), none.rationale());
            assertEquals("the Check reads no column and uses no operation — nothing to attach a"
                    + " sensitivity to; the field must be authored", none.rationale());
            assertRecord("tuple(1, 2, C, D) == \"x\"", "equal_to(C) — C is a per-record column");
        }


        /**
         * CJ-2 C57: {@code referenced_dataset_variables(RDOMAIN)} reads its dataset name per row,
         * so a membership against it answers per record — it was classified as one verdict per
         * dataset (DATASET CERTAIN), the surviving mutant's RECORD being the right answer.
         */
        @Test
        void aReferencedDatasetVariablesListResolvesPerRecord()
        {
            RuleClassifier.Derived<Sensitivity> d = RuleClassifier.deriveSensitivity(
                    nativeCheck("DOMAIN in referenced_dataset_variables(RDOMAIN)"));
            assertEquals(Sensitivity.RECORD, d.value(), d.rationale());
            assertTrue(
                    d.rationale()
                            .contains("operation referenced_dataset_variables resolves per record"),
                    d.rationale());
        }


        private static Rule nativeCheck(String expression)
        {
            Rule r = new Rule();
            r.setCheck(new net.cumba.corej.core.model.CheckConditionExpression(
                    net.cumba.corej.core.expr.CheckExpressionParser.parse(expression), expression));
            return r;
        }


        /** Each of the four arithmetic operators reads its operands. */
        @Test
        void everyArithmeticOperatorReadsItsOperand()
        {
            for (String op : List.of("+", "-", "*", "/"))
            {
                assertRecord("AVAL " + op + " 2 > 3",
                        "greater_than(AVAL) — AVAL is a per-record column");
            }
        }


        /**
         * The declared column parameters of a call whose positionals name no column: a plain
         * {@code column-reference} parameter and a {@code list<column-reference>} one each
         * contribute their columns (the second one becoming the value when the positionals gave
         * none), and a {@code $} reference there is ONE unresolved usage, never a column.
         */
        @Test
        void theDeclaredColumnParametersSupplyTheOperands()
        {
            assertRecord("dy(1, reference=RFSTDTC) > 3",
                    "greater_than(RFSTDTC) — RFSTDTC is a per-record column");
            assertRecord("is_last_in_group(by=[DOMAIN], group=[G])",
                    "is_last_in_group(DOMAIN) — G is a per-record column");
            assertRecord("is_last_in_group(by=$x, group=[$y])",
                    "is_last_in_group((unresolved)()) — operation (unresolved) resolves per record");
        }


        /**
         * A comparison's value side is an operand when it is a reference — always for a
         * column-valued operator ({@code is_unique_set}'s second member) — and never when it is a
         * literal: {@code DOMAIN == "AE"} stays one verdict per dataset.
         */
        @Test
        void aValueSideIsAnOperandOnlyWhenItIsAReference()
        {
            assertDataset("DOMAIN == \"AE\"", "equal_to(DOMAIN)");
            // CJ-2 C25: the commutative mirror reads alike — a STRING literal on the LEFT is a
            // value, never a column named by its text (R1: a quoted name is a string)
            assertDataset("\"AE\" == DOMAIN", "equal_to(DOMAIN)");
            assertRecord("\"x\" == AETERM", "equal_to(AETERM) — AETERM is a per-record column");
            assertRecord("DOMAIN == AETERM", "equal_to(DOMAIN) — AETERM is a per-record column");
            assertRecord("is_unique_set([DOMAIN, USUBJID])",
                    "is_unique_set(DOMAIN) — USUBJID is a per-record column");
        }


        /**
         * CJ-2 W4 (MSG): a call whose own name is a classified operand names itself — it is never
         * read through its first positional, which would name the operand that call takes
         * ({@code varname()}'s {@code variable_name}) instead of the define fact it answers.
         */
        @Test
        void aCallNamedAsAClassifiedOperandNamesItselfNotItsPositional()
        {
            assertRecord("define_variable_decode_matches(varname()) == false",
                    "equal_to(define_variable_decode_matches) — define_variable_decode_matches"
                            + VARIABLE_LEVEL);
        }


        /**
         * CJ-2 W5 (BOOLRET): a scalar {@code colref} over a column or a literal keeps the column
         * reading ({@code PER_ROW_NAME}'s contract) — only a list-form argument names its column
         * per row.
         */
        @Test
        void aScalarColrefKeepsTheColumnReading()
        {
            assertRecord("colref(AESEV) == \"x\"",
                    "equal_to(AESEV) — AESEV is a per-record column");
            assertRecord("colref(\"AESEV\") == \"x\"",
                    "equal_to(AESEV) — AESEV is a per-record column");
        }


        /**
         * CJ-2 W5 (BOOLRET), W2a: a call carrying {@code domain=} reads another dataset, so it
         * names no column of the dataset under evaluation — a Check reading only such a call is
         * signal-free (its sensitivity must be authored), in operand and in predicate position.
         */
        @Test
        void aDomainPinnedReadNamesNoColumnOfThePrimary()
        {
            for (String expression : List.of(
                    "read_value(TSVAL, domain=TS, filter=(TSPARMCD == \"SPECIES\"),"
                            + " mode=\"FIRST\") == \"RAT\"",
                    "read_value(TSVAL, domain=\"TS\", mode=\"FIRST\") == \"RAT\"",
                    "not empty(read_value(TSVAL, domain=TS, mode=\"FIRST\"))"))
            {
                assertDerives(expression, null, RuleClassifier.Confidence.NONE,
                        "the Check reads no column and uses no operation — nothing to attach a"
                                + " sensitivity to; the field must be authored");
            }
        }


        /**
         * CJ-2 W5 (RETVAL): the per-record built-in {@code value()} and a {@code vlm_*} accessor
         * name their operands ({@code variable_value}, {@code define_vlm_<attribute>}). CJ-2 C56:
         * the explanation the rationale appends says what they are — per-record reads — no longer
         * "variable-level metadata, evaluated once per variable".
         */
        @Test
        void theValueBuiltinAndAVlmAccessorNameTheirOperands()
        {
            for (String[] c : List.of(new String[]
            {
                    "value() == \"x\"", "equal_to(variable_value) — variable_value "
            }, new String[]
            {
                    "vlm_label() == \"x\"", "equal_to(define_vlm_label) — define_vlm_label "
            }))
            {
                Rule r = new Rule();
                r.setCheck(new net.cumba.corej.core.model.CheckConditionExpression(
                        net.cumba.corej.core.expr.CheckExpressionParser.parse(c[0]), c[0]));
                RuleClassifier.Derived<Sensitivity> d = RuleClassifier.deriveSensitivity(r);
                assertEquals(Sensitivity.RECORD, d.value(), c[0]);
                assertEquals(c[1] + "is read per record, so it yields no single dataset verdict",
                        d.rationale(), c[0]);
            }
        }


        /**
         * CJ-2 W4 (MSG), SO-X1: a contains-family call whose required operand reads the row is
         * judged per record, and the rationale says why.
         */
        @Test
        void aPerRowRequiredOperandOfTheContainsFamilyIsJudgedPerRecord()
        {
            assertRecord("contains_all([\"A\", \"B\"], split_by(AETERM, \";\"))",
                    "contains_all(split_by()) — the required operand reads the row (a per-row"
                            + " token list is judged per record)");
        }
    }
}
