package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.eval.spi.CompilerDispatchedCalls;
import net.cumba.corej.core.expr.typed.ExprType.Unknown;
import org.junit.jupiter.api.Test;

/**
 * ⭐ Phase 7 (D119h / D91g's descriptor↔dispatch half): the drift gate holding
 * {@code CompilerDispatchedCalls}' declarations and {@code ExprCompiler}'s dispatch together, in
 * <b>both</b> directions — the two-authorities-drifting-apart defect the retired
 * {@code HARDCODED_BOOLEAN_CALLS} mirror ("must mirror compileBoolCall") invited.
 *
 * <ul>
 * <li><b>Declared ⇒ dispatched</b>: every {@code fn == null} BOOLEAN descriptor must compile
 * through a real cascade arm. Probed <em>behaviorally</em> — one representative corpus spelling per
 * name — because D91g forbids deriving the dispatch set by scanning {@code ExprCompiler}'s source
 * (a source scanner can silently stop matching). A declared name no arm compiles lands in the
 * registry tail's {@link ExprCompiler#DISPATCH_DRIFT_SENTINEL}, which this gate rejects by
 * message.</li>
 * <li><b>Dispatched ⇒ declared</b>: closed by construction — {@code compileBoolCall}'s pre-cascade
 * guard throws {@code no native function} for any name without a descriptor before any arm can run.
 * The negative control below <em>proves the guard bites</em> by unregistering a real descriptor and
 * watching its arm become unreachable.</li>
 * </ul>
 *
 * <p>
 * ⚠ <b>Non-vacuity is asserted explicitly</b> (the phase-7 lesson, D122b — five silent vacuities,
 * none caught by an assertion): the descriptor counts are pinned (31 + 2 + 20, total parameter
 * count 128), the probe map's key set must equal the declared name sets (a new descriptor without a
 * dispatch-proving probe fails the gate), and the registry-derived sets must be non-empty and
 * exactly equal to the declarations — so losing the SPI registration line, or emptying either side,
 * reds instead of passing over nothing.
 * </p>
 */
class CompilerDispatchDriftGateTest
{

    /** One representative corpus spelling per compileBoolCall-dispatched boolean call. */
    private static final Map<String, String> BOOL_CALL_PROBES = boolCallProbes();

    /** The two Q1 group operators are dispatched only under {@code not} (compileNot's arms). */
    private static final Map<String, String> NEGATION_PROBES = Map.of(
            "has_next_corresponding_record",
            "not has_next_corresponding_record(AESEQ, AEDECOD, within=USUBJID, by=AESEQ)",
            "is_sorted_by", "not is_sorted_by(TSSEQ, by=[asc(TSGRPID)], within=USUBJID)",
            // PLAN-engine-limits-unowned EL5
            "is_increasing_by_date",
            "not is_increasing_by_date(AESEQ, date=AESTDTC, group=[USUBJID])");

    private static Map<String, String> boolCallProbes()
    {
        Map<String, String> probes = new LinkedHashMap<>();
        probes.put("ds_exists", "ds_exists(DM)");
        probes.put("var_exists", "var_exists(AEDECOD)");
        probes.put("var_is_empty", "var_is_empty(AEDECOD)");
        probes.put("var_is_single_value", "var_is_single_value(AEDECOD)");
        probes.put("var_is_all_missing", "var_is_all_missing(AEDECOD)");
        probes.put("does_not_equal_string_part",
                "does_not_equal_string_part(NAME, VALUE, regex=\"^AB\")");
        probes.put("has_multiple_values_for", "has_multiple_values_for(AEREL, AERELN)");
        probes.put("present_on_multiple_rows_within",
                "present_on_multiple_rows_within(AESEQ, within=USUBJID)");
        probes.put("empty_within_except_last_row",
                "empty_within_except_last_row(TSVAL, TSPARMCD, by=TSSEQ)");
        // Wave 1 (D-W1-4): the two grouped callables ported from the Operation surface.
        probes.put("is_last_in_group", "is_last_in_group(by=TSSEQ, group=[TSPARMCD])");
        probes.put("has_mixed_emptiness_within_group",
                "has_mixed_emptiness_within_group(TSVAL, group=[TSPARMCD])");
        probes.put("is_unique_relationship", "is_unique_relationship(AEDECOD, keys=[USUBJID])");
        probes.put("is_unique_set", "is_unique_set([USUBJID, DOMAIN])");
        // runbook W1b SS1 (PLAN-engine-gap-set-of-sets): group-against-group member sets
        probes.put("is_not_unique_member_set",
                "is_not_unique_member_set(members=[USUBJID], group=[POOLID])");
        probes.put("is_inconsistent_across_dataset",
                "is_inconsistent_across_dataset(STRESU, keys=[TESTCD])");
        probes.put("inconsistent_enumerated_columns", "inconsistent_enumerated_columns(TSVAL)");
        probes.put("contains_all", "contains_all($source_list, $required_list)");
        probes.put("has_same_values", "has_same_values(MHCAT)");
        probes.put("shares_elements_with", "shares_elements_with($source_list, $required_list)");
        probes.put("is_ordered_subset_of", "is_ordered_subset_of($source_list, $required_list)");
        // PLAN-cg0218-transition-day-precision C8: the quantifiers over joined(…), compiled by
        // compileJoinedQuantifier (joined itself is a VALUE descriptor, proven below through its
        // refusing operandPlan arm).
        probes.put("any", "any(joined(EPOCH == \"X\"))");
        probes.put("all", "all(joined(EPOCH == \"X\"))");
        probes.put("none", "none(joined(EPOCH == \"X\"))");
        return probes;
    }

    // ------------------------------------------------------------------
    // Non-vacuity pins — an edit that empties either authority reds here.
    // ------------------------------------------------------------------


    @Test
    void declaredCountsArePinned()
    {
        assertEquals(23, CompilerDispatchedCalls.booleanCallNames().size(),
                "compileBoolCall-dispatched boolean calls (30 + the three quantifiers any / all /"
                        + " none of PLAN-cg0218-transition-day-precision; +2 column-status"
                        + " predicates of PLAN-present-empty-column-fold; +1"
                        + " is_not_unique_member_set of runbook W1b SS1; -11 of"
                        + " PLAN-language-retirements: the nine negative twins, is_unique_value and"
                        + " the has_(not_)equal_length pair)");
        assertEquals(3, CompilerDispatchedCalls.negationDispatchedBooleanCallNames().size(),
                "negation-dispatched boolean calls (compileNot's Q1 arms; +1 is_increasing_by_date,"
                        + " PLAN-engine-limits-unowned EL5)");
        assertEquals(29, CompilerDispatchedCalls.valueCallNames().size(),
                "compiler-dispatched value calls (vlm_* family, max_value_length, the decode"
                        + " accessors, read_value, W5's max / max_date / min_date, W6's"
                        + " record_count, W7's distinct, PLAN-cg0218's joined; +3 vlm_ and"
                        + " codelist_decode of runbook W1b DV; +2 referenced_record_count and"
                        + " referenced_key_is_unique of runbook W1b VA; +1 codetable_terms of"
                        + " PLAN-corej-engine-sdtm-increment-gaps G-350; +1"
                        + " define_variable_term_code of PLAN-corej-engine-pack-l-gaps EG-FSC-03)");
        int parameters = new CompilerDispatchedCalls().functions().stream()
                .mapToInt(d -> d.parameters().size()).sum();
        assertEquals(140, parameters, "declared parameter surfaces across the 55 descriptors (+2"
                + " column-status predicates, PLAN-present-empty-column-fold;"
                + " PLAN-corej-case-insensitive-compare CI-Q9 (a): +1 case_sensitive= on"
                + " contains_all;" + " PLAN-corej-engine-followups-0e EF1 (b): +1 keep_missings= on"
                + " referenced_key_is_unique; PLAN-corej-landing-engine-gaps G-303: +1 filter= on"
                + " referenced_record_count) —"
                + " update deliberately when a signature legitimately changes (W2a: read_value's"
                + " four; W5: read_value's group / keep_missings, max's five, the two date"
                + " extremes' six each; W6: record_count's five; W7: distinct's five;"
                + " PLAN-cg0218: one each for any / all / none / joined; W1b SS1:"
                + " is_not_unique_member_set's three; runbook W4 OR2: -3, ordering= renamed in"
                + " place to by= on the three single-key readers; PLAN-date-extreme-precision-tie"
                + " DT4 (b): +1 ties= on each of max_date / min_date; PLAN-language-retirements:"
                + " -22 with the eleven retired descriptors, -3 for the retired keys= of"
                + " contains_all / shares_elements_with and the positional key of"
                + " is_inconsistent_across_dataset; phase 3b: -1, the positional value of"
                + " is_unique_relationship; PLAN-engine-limits-unowned EL5: +5,"
                + " is_increasing_by_date's key / date / group / filter / keep_missings;"
                + " PLAN-corej-engine-sdtm-increment-gaps G-350: +3, codetable_terms' codetable /"
                + " key / role; PLAN-corej-engine-pack-l-gaps EG-FSC-03: +1,"
                + " define_variable_term_code's name)");
    }


    @Test
    void registryServesExactlyTheDeclaredCompilerDispatchedDescriptors()
    {
        Set<String> boolFnNull = new TreeSet<>();
        Set<String> valueFnNull = new TreeSet<>();
        for (FunctionDescriptor d : FunctionRegistry.all())
        {
            if (d.fn() == null)
            {
                (d.kind() == FunctionKind.BOOLEAN ? boolFnNull : valueFnNull).add(d.name());
            }
        }
        Set<String> declaredBool = new TreeSet<>(CompilerDispatchedCalls.booleanCallNames());
        declaredBool.addAll(CompilerDispatchedCalls.negationDispatchedBooleanCallNames());
        // Equality, not containment: if the SPI line is lost the registry side is EMPTY and this
        // fails; if another provider starts contributing fn-null descriptors, that new dispatch
        // obligation must land in this gate.
        assertEquals(declaredBool, boolFnNull,
                "fn == null BOOLEAN descriptors in the registry == the declared boolean calls");
        assertEquals(new TreeSet<>(CompilerDispatchedCalls.valueCallNames()), valueFnNull,
                "fn == null VALUE descriptors in the registry == the declared value calls");
    }

    // ------------------------------------------------------------------
    // Declared ⇒ dispatched, per name (behavioral — no source scanning, D91g).
    // ------------------------------------------------------------------


    @Test
    void everyDeclaredBooleanCallIsCompiledByADispatchArm()
    {
        assertEquals(CompilerDispatchedCalls.booleanCallNames(), BOOL_CALL_PROBES.keySet(),
                "every compileBoolCall-dispatched declaration needs a probe proving its arm");
        assertEquals(CompilerDispatchedCalls.negationDispatchedBooleanCallNames(),
                NEGATION_PROBES.keySet(),
                "every negation-dispatched declaration needs a probe proving its arm");
        List<String> drifted = new ArrayList<>();
        Map<String, String> probes = new LinkedHashMap<>(BOOL_CALL_PROBES);
        probes.putAll(NEGATION_PROBES);
        for (Map.Entry<String, String> probe : probes.entrySet())
        {
            try
            {
                assertNotNull(ExprCompiler.compile(CheckExpressionParser.parse(probe.getValue())));
            }
            catch (RuntimeException e)
            {
                // A semantic refusal from inside the arm still proves dispatch; only the two
                // never-dispatched shapes are drift.
                String message = String.valueOf(e.getMessage());
                if (message.contains(ExprCompiler.DISPATCH_DRIFT_SENTINEL)
                        || message.contains("no native function"))
                {
                    drifted.add(probe.getKey() + " -> " + message);
                }
            }
        }
        assertTrue(drifted.isEmpty(), "declared boolean calls without a compiled dispatch arm:\n  "
                + String.join("\n  ", drifted));
    }


    @Test
    void everyDeclaredValueCallIsCompiledByADedicatedOperandPlan()
    {
        // The value calls are dispatched by operandPlan's dedicated arms; the registry tail
        // (valueCallPlan) refuses their fn == null descriptors loudly. Probe through a value
        // comparison, whose left side compiles via operandPlan. (joined's arm refuses every value
        // position semantically — PLAN-cg0218 P4 — which the filter below reads as dispatch.)
        List<String> drifted = new ArrayList<>();
        for (String name : CompilerDispatchedCalls.valueCallNames())
        {
            try
            {
                assertNotNull(
                        ExprCompiler.compile(CheckExpressionParser.parse(name + "(AEDECOD) == 1")));
            }
            catch (RuntimeException e)
            {
                String message = String.valueOf(e.getMessage());
                if (message.contains("no native function")
                        || message.contains("no dedicated operand plan"))
                {
                    drifted.add(name + " -> " + message);
                }
            }
        }
        assertTrue(drifted.isEmpty(), "declared value calls without a dedicated operand plan:\n  "
                + String.join("\n  ", drifted));
    }

    // ------------------------------------------------------------------
    // Negative controls — the gate proves its own teeth on every run.
    // ------------------------------------------------------------------


    @Test
    void aDescriptorWithoutADispatchArmHitsTheSentinel()
    {
        // Direction "declared ⇒ dispatched": register a boolean call NO cascade arm knows.
        String probe = "drift_probe_boolean_call";
        FunctionRegistry.register(new FunctionDescriptor(probe,
                List.of(Parameter.required("name", Unknown.UNKNOWN)), FunctionKind.BOOLEAN, null));
        try
        {
            ExpressionException ex = assertThrows(ExpressionException.class,
                    () -> ExprCompiler.compile(CheckExpressionParser.parse(probe + "(AEDECOD)")));
            assertTrue(ex.getMessage().contains(ExprCompiler.DISPATCH_DRIFT_SENTINEL),
                    "expected the dispatch-drift sentinel, got: " + ex.getMessage());
            assertTrue(ex.getMessage().contains(probe),
                    "the sentinel must name the drifted call: " + ex.getMessage());
        }
        finally
        {
            FunctionRegistry.unregister(probe);
        }
    }


    @Test
    void aDispatchArmWithoutADescriptorIsUnreachable()
    {
        // Direction "dispatched ⇒ declared": with ds_exists' descriptor gone, its cascade arm —
        // still present and unchanged — must be unreachable (the pre-cascade registry guard).
        FunctionDescriptor saved = FunctionRegistry.descriptor("ds_exists");
        assertNotNull(saved, "ds_exists must be declared");
        FunctionRegistry.unregister("ds_exists");
        try
        {
            ExpressionException ex = assertThrows(ExpressionException.class,
                    () -> ExprCompiler.compile(CheckExpressionParser.parse("ds_exists(DM)")));
            assertTrue(ex.getMessage().contains("no native function 'ds_exists'"),
                    "expected the pre-cascade guard to name the undeclared call, got: "
                            + ex.getMessage());
        }
        finally
        {
            FunctionRegistry.register(saved);
        }
    }
}
