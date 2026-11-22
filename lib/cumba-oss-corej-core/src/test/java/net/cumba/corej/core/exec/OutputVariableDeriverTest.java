package net.cumba.corej.core.exec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.cumba.corej.core.ExprNesting;
import net.cumba.corej.core.NoCheckAssertions;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.model.CheckConditionAll;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.corej.core.model.DomainScope;
import net.cumba.corej.core.model.Outcome;
import net.cumba.corej.core.model.Rule;
import net.cumba.corej.core.model.Scope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * {@link OutputVariableDeriver} — one test per decision of PLAN-auto-output-variables §4.
 * Hand-built {@link Expr} trees and {@link Rule} objects only: derivation is load-time and
 * dataset-independent, so no loader and no data tables appear here.
 */
class OutputVariableDeriverTest
{

    private static net.cumba.corej.core.model.CheckConditionExpression expr(String source)
    {
        return new net.cumba.corej.core.model.CheckConditionExpression(
                net.cumba.corej.core.expr.CheckExpressionParser.parse(source), source);
    }

    // ------------------------------------------------------------- builders


    private static Rule rule(Expr check)
    {
        Rule r = new Rule();
        r.setCheckExpr(check);
        return r;
    }


    private static Rule rule(List<String> authored, Expr check)
    {
        Rule r = rule(check);
        Outcome outcome = new Outcome();
        outcome.setOutputVariables(authored);
        r.setOutcome(outcome);
        return r;
    }


    private static Expr col(String name)
    {
        return new Expr.Ref(name, OperandKind.COLUMN);
    }


    private static Expr opRef(String name)
    {
        return new Expr.Ref(name, OperandKind.OPERATION_REF);
    }


    private static Expr builtin(String name)
    {
        return new Expr.Ref(name, OperandKind.BUILTIN);
    }


    private static Expr str(String value)
    {
        return new Expr.Lit(Expr.LitKind.STRING, value);
    }


    private static Expr list(Expr... items)
    {
        return new Expr.Lit(Expr.LitKind.LIST, List.of(items));
    }


    private static Expr call(String name, Expr... args)
    {
        return new Expr.Call(name, List.of(args), Map.of());
    }


    private static Expr callKw(String name, List<Expr> args, String kwarg, Expr value)
    {
        return new Expr.Call(name, args, Map.of(kwarg, value));
    }


    private static Expr eq(Expr left, Expr right)
    {
        return new Expr.Binary(Expr.BinOp.EQ, left, right);
    }


    private static CompiledBinding binding(String name, Expr expression)
    {
        return new CompiledBinding(name, expression, List.of(), null);
    }


    private static Scope domains(String... include)
    {
        Scope scope = new Scope();
        DomainScope ds = new DomainScope();
        ds.setInclude(List.of(include));
        scope.setDomains(ds);
        return scope;
    }

    // ------------------------------------------------------------- D1


    @Test
    void authoredEntriesArePreservedInOrder()
    {
        Rule r = rule(List.of("ZZCUSTOM", "AESTDTC"), eq(col("AESTDTC"), col("AEENDTC")));
        List<String> effective = OutputVariableDeriver.derive(r);
        assertEquals(List.of("ZZCUSTOM", "AESTDTC", "AEENDTC"), effective);
    }


    @Test
    void authoredEntrySurvivesEveryExclusion()
    {
        // authored USUBJID (D5), variable_label on a record path (D6), and a not-exists
        // column (D3): D1 keeps all three verbatim.
        Rule r = rule(List.of("USUBJID", "variable_label", "GONE"),
                new Expr.Not(call("var_exists", col("GONE"))));
        assertEquals(List.of("USUBJID", "variable_label", "GONE"), OutputVariableDeriver.derive(r));
    }

    // ------------------------------------------------------------- D2


    @Test
    void columnWildcardDottedAndOperationRefsAreDerived()
    {
        Rule r = rule(new Expr.And(
                List.of(eq(col("AESTDTC"), new Expr.Ref("--DTC", OperandKind.WILDCARD_COLUMN)),
                        eq(new Expr.Ref("DM.AGE", OperandKind.DOTTED_REF), opRef("$max_age")))));
        assertEquals(List.of("AESTDTC", "--DTC", "DM.AGE", "$max_age"),
                OutputVariableDeriver.derive(r));
    }


    @Test
    void listLiteralElementsAreWalked()
    {
        // A list literal in a column position is walked into its refs (D2); the same list as
        // an IN right-hand side is a value list and contributes nothing (D2c).
        Expr columnsList = callKw("is_unique_set", List.of(col("AEGRPID")), "keys",
                list(col("USUBJID2"), str("N")));
        Expr valuesList = new Expr.Binary(Expr.BinOp.IN, str("Y"), list(col("DTHFL"), str("N")));
        List<String> fromColumns = OutputVariableDeriver.derive(rule(columnsList));
        assertTrue(fromColumns.contains("USUBJID2"));
        assertFalse(fromColumns.contains("N"));
        List<String> fromValues = OutputVariableDeriver.derive(rule(valuesList));
        assertFalse(fromValues.contains("DTHFL"));
        assertFalse(fromValues.contains("Y"));
    }

    // ------------------------------------------------------------- D2b


    @Test
    void accessorCallsReverseToTheirOperandNames()
    {
        Expr check = new Expr.And(
                List.of(eq(call("var_label", builtin("variable_name"), str("LIBRARY")), str("x")),
                        eq(call("varname"), str("AEDECOD")), eq(call("value"), str("y")),
                        eq(call("record_count"), new Expr.Lit(Expr.LitKind.NUMBER, 0)),
                        eq(call("vlm_length", builtin("variable_name")),
                                new Expr.Lit(Expr.LitKind.NUMBER, 8)),
                        call("library_variable_code_pair_matches")));
        List<String> effective = OutputVariableDeriver.derive(rule(check));
        assertTrue(effective.contains("library_variable_label"));
        assertTrue(effective.contains("variable_value"));
        assertTrue(effective.contains("record_count"));
        assertTrue(effective.contains("define_vlm_length"));
        assertTrue(effective.contains("library_variable_code_pair_matches"));
        // D7/R-9.7 — the per-variable path hoists variable_name to index 0
        assertEquals("variable_name", effective.get(0));
    }


    @Test
    void arbitraryLiteralAnchoredAccessorContributesNothing()
    {
        // var_label("AETERM", "LIBRARY") — no per-variable cursor, no projection key.
        Rule r = rule(eq(call("var_label", str("AETERM"), str("LIBRARY")), str("x")));
        assertFalse(OutputVariableDeriver.derive(r).contains("library_variable_label"));
    }

    // ------------------------------------------------------------- D2c


    @Test
    void uniquenessKeysAreColumnsMembershipKeysAreValues()
    {
        Expr uniqueKeys = callKw("is_unique_set", List.of(col("AEGRPID")), "keys",
                list(col("USUBJID2"), col("AETERM")));
        // contains_all's required list (its keys= spelling is retired, PLAN-language-retirements
        // P1) holds values, never derived
        Expr valueKeys = call("contains_all", col("TSPARMCD"), list(col("ADDON"), col("AGEMAX")));
        assertEquals(List.of("AEGRPID", "USUBJID2", "AETERM"),
                OutputVariableDeriver.derive(rule(uniqueKeys)));
        assertEquals(List.of("TSPARMCD"), OutputVariableDeriver.derive(rule(valueKeys)));
    }


    @Test
    void uniqueSetListOperandDerivesEveryMember()
    {
        // Owner requirement #1 (2026-08-23): is_unique_set([A, B, …]) — ONE positional list
        // operand. walk's Lit/LIST arm recurses it with inValueList=false (arg 0 is never a value
        // list), so every member is a column — the D2c distinction with contains_all's keys=
        // (values, never derived) is unchanged. Both arms asserted so neither can go vacuous.
        Expr flattened = new Expr.Not(
                call("is_unique_set", list(col("AEGRPID"), col("USUBJID2"), col("AETERM"))));
        assertEquals(List.of("AEGRPID", "USUBJID2", "AETERM"),
                OutputVariableDeriver.derive(rule(flattened)));
        Expr withRef = new Expr.Not(call("is_unique_set",
                list(col("USUBJID2"), col("--TESTCD"), opRef("$natural_key"))));
        assertEquals(List.of("USUBJID2", "--TESTCD", "$natural_key"),
                OutputVariableDeriver.derive(rule(withRef)));
        Expr valueKeys = callKw("contains_all", List.of(col("TSPARMCD")), "keys",
                list(col("ADDON"), col("AGEMAX")));
        assertEquals(List.of("TSPARMCD"), OutputVariableDeriver.derive(rule(valueKeys)));
    }


    @Test
    void hasMultipleValuesForComparedColumnIsDerived()
    {
        // has_multiple_values_for(QNAM, QVAL, within=[USUBJID2]) — the 2nd positional is the
        // compared-value COLUMN (ExprCompiler.compileHasMultipleValuesFor reads it as one),
        // and within= entries are grouping columns; none of them are literals.
        Expr check = new Expr.Call("has_multiple_values_for", List.of(col("QNAM"), col("QVAL")),
                Map.of("within", list(col("USUBJID2"))));
        List<String> effective = OutputVariableDeriver.derive(rule(check));
        assertTrue(effective.containsAll(List.of("QNAM", "QVAL", "USUBJID2")), effective::toString);
    }


    @Test
    void operationRefInValueListStillContributes()
    {
        // contains_all(TSPARMCD, keys=[$required_params, ADDON]) — a $-ref names a
        // binding's value, not a literal; the bare token stays a literal.
        Expr check = callKw("contains_all", List.of(col("TSPARMCD")), "keys",
                list(opRef("$required_params"), col("ADDON")));
        List<String> effective = OutputVariableDeriver.derive(rule(check));
        assertTrue(effective.contains("$required_params"));
        assertFalse(effective.contains("ADDON"));
    }

    // ------------------------------------------------------------- D3


    @Test
    void notVarExistsSuppressesTheColumn()
    {
        Rule r = rule(new Expr.And(List.of(new Expr.Not(call("var_exists", col("AESLIFE"))),
                eq(col("AESER"), str("Y")))));
        assertEquals(List.of("AESER"), OutputVariableDeriver.derive(r));
    }


    @Test
    void varNotExistsCallSuppressesTheColumn()
    {
        Rule r = rule(new Expr.And(List.of(new Expr.Not(call("var_exists", col("AESLIFE"))),
                eq(col("AESER"), str("Y")))));
        assertEquals(List.of("AESER"), OutputVariableDeriver.derive(r));
    }


    @Test
    void emptyCheckedColumnIsStillDerived()
    {
        // R-9.6 correction: an empty-checked variable IS present; its blankness is the finding.
        Rule r = rule(call("empty", col("AEDECOD")));
        assertEquals(List.of("AEDECOD"), OutputVariableDeriver.derive(r));
    }


    @Test
    void columnSuppressedInOneBranchSurvivesAnother()
    {
        // not var_exists(ARM) or ACTARM == ARM — ARM also occurs positively, so it is kept.
        Rule r = rule(new Expr.Or(List.of(new Expr.Not(call("var_exists", col("ARM"))),
                eq(col("ACTARM"), col("ARM")))));
        List<String> effective = OutputVariableDeriver.derive(r);
        assertTrue(effective.contains("ARM"));
        assertTrue(effective.contains("ACTARM"));
    }


    @Test
    void aVarExistsBindingDerivesItsQuotedTarget()
    {
        // Runbook W2a: `$exvamt_exists: var_exists("EXVAMT")` stands where the operation
        // `variable_exists(EXVAMT)` stood, whose target EXVAMT was derived (D4b). The quoted
        // name is that same target, so the finding keeps reporting EXVAMT (CDISC-CG0105's
        // rulespec pins the reported set).
        Rule r = rule(List.of("$exvamt_exists"), eq(opRef("$exvamt_exists"), str("true")));
        r.setCompiledBindings(List.of(new CompiledBinding("$exvamt_exists",
                call("var_exists", str("EXVAMT")), List.of(), null)));
        assertEquals(List.of("$exvamt_exists", "EXVAMT"), OutputVariableDeriver.derive(r));
        // The control: a quoted argument of any other call is a string, never a column.
        Rule other = rule(List.of("$n"), eq(opRef("$n"), str("x")));
        other.setCompiledBindings(
                List.of(new CompiledBinding("$n", call("upper", str("EXVAMT")), List.of(), null)));
        assertEquals(List.of("$n"), OutputVariableDeriver.derive(other));
    }


    @Test
    void suppressionExtendsToBindingInputs()
    {
        // The check asserts TSGRPID absent; a binding's target naming it must not re-add it.
        // (An operation input made this claim until runbook W8.)
        Rule r = rule(new Expr.Not(call("var_exists", col("TSGRPID"))));
        r.setCompiledBindings(List.of(binding("$grp", call("upper", col("TSGRPID")))));
        List<String> effective = OutputVariableDeriver.derive(r);
        assertTrue(effective.contains("$grp"), effective.toString());
        assertFalse(effective.contains("TSGRPID"), effective.toString());
    }

    // ------------------------------------------------------------- D4


    @Test
    void everyBindingIdIsDerived()
    {
        // D4a: referenced by the check or not, every binding's name is derived.
        Rule r = rule(eq(col("AESTDY"), opRef("$dy")));
        r.setCompiledBindings(List.of(binding("$dy", call(GroupedAggregate.MAX, col("AESTDY"))),
                binding("$count", call("record_count"))));
        List<String> effective = OutputVariableDeriver.derive(r);
        assertTrue(effective.contains("$dy"));
        assertTrue(effective.contains("$count"));
    }


    @Test
    void bulkResultOperationIdIsNotDerived()
    {
        // §4.1 as a GLOBAL post-filter: $terms enters via the Check walk, not D4a.
        Rule r = rule(new Expr.Binary(Expr.BinOp.NOT_IN, col("AEDECOD"), opRef("$terms")));
        // (codelist_terms, the vehicle until wave 4, and distinct, the vehicle until runbook W7,
        // are registry functions whose bindings are bulk through the list-typed compiled arm —
        // R15; the operation-era BULK_RESULT_OPERATIONS set went with its last member.)
        r.setCompiledBindings(List.of(
                new CompiledBinding("$terms", call("distinct", col("AEDECOD")), List.of(), null)));
        List<String> effective = OutputVariableDeriver.derive(r);
        assertTrue(effective.contains("AEDECOD"));
        assertFalse(effective.contains("$terms"));
    }


    @Test
    void minusResultIsDerived()
    {
        // §4.1's one list-valued DERIVE: the minus result IS the finding.
        Rule r = rule(new Expr.Binary(Expr.BinOp.GT, call("record_count"),
                new Expr.Lit(Expr.LitKind.NUMBER, 0)));
        r.setCompiledBindings(List.of(
                binding("$missing", call(Minus.NAME, list(str("A"), str("B")), list(str("A"))))));
        assertTrue(OutputVariableDeriver.derive(r).contains("$missing"));
        // the control: another list-valued root is bulk and not derived
        Rule other = rule(new Expr.Binary(Expr.BinOp.GT, call("record_count"),
                new Expr.Lit(Expr.LitKind.NUMBER, 0)));
        other.setCompiledBindings(List.of(binding("$list", list(str("A")))));
        assertFalse(OutputVariableDeriver.derive(other).contains("$list"));
    }


    /**
     * {@code PLAN-engine-gap-define-version-accessor} (EG-3): a binding of {@code define_version()}
     * — how a rule reads the version without the rule-wide {@code available()} gate — is bulk like
     * {@code extract_metadata}'s: the study constant is no derived finding column, but an authored
     * one is kept.
     */
    @Test
    void aDefineVersionBindingIsNotDerivedUnlessAuthored()
    {
        Expr check = new Expr.And(List.of(eq(col("AETERM"), str("X")),
                call("starts_with", opRef("$define_version"), str("2.1"))));
        Rule r = rule(check);
        r.setCompiledBindings(List.of(binding("$define_version", call("define_version"))));
        List<String> effective = OutputVariableDeriver.derive(r);
        assertTrue(effective.contains("AETERM"), effective::toString);
        assertFalse(effective.contains("$define_version"), effective::toString);

        Rule authored = rule(List.of("$define_version"), check);
        authored.setCompiledBindings(List.of(binding("$define_version", call("define_version"))));
        assertTrue(OutputVariableDeriver.derive(authored).contains("$define_version"));
    }


    @Test
    void authoredBulkResultOperationIdIsKept()
    {
        Rule r = rule(List.of("$terms"),
                new Expr.Binary(Expr.BinOp.NOT_IN, col("AEDECOD"), opRef("$terms")));
        r.setCompiledBindings(List.of(
                new CompiledBinding("$terms", call("distinct", col("AEDECOD")), List.of(), null)));
        assertTrue(OutputVariableDeriver.derive(r).contains("$terms"));
    }


    @Test
    void localBindingInputsAreDerivedForeignOnesAreNot()
    {
        Rule r = rule(eq(opRef("$local_max"), opRef("$ti_codes")));
        r.setScope(domains("AE"));
        // (The local vehicle was an operation until runbook W8, distinct, the foreign one, until
        // W7: a compiled binding under domain= derives no column of the evaluated dataset —
        // contributeTarget.)
        r.setCompiledBindings(
                List.of(binding("$local_max", call(GroupedAggregate.MAX, col("AESEV"))),
                        binding("$ti_codes", new Expr.Call("distinct", List.of(col("IETESTCD")),
                                Map.of("domain", str("TI"))))));
        List<String> effective = OutputVariableDeriver.derive(r);
        assertTrue(effective.contains("$local_max"));
        assertTrue(effective.contains("AESEV"));
        assertFalse(effective.contains("IETESTCD"));
        // $ti_codes is a list-valued binding → §4.1-ignored on top of being foreign
        assertFalse(effective.contains("$ti_codes"));
    }

    // ------------------------------------------------------------- D5


    @Test
    void locationVariablesAreNeverDerived()
    {
        Rule r = rule(new Expr.And(List.of(eq(col("USUBJID"), str("X")), eq(col("ASEQ"), str("1")),
                eq(col("--SEQ"), str("2")), eq(col("AETERM"), str("t")))));
        assertEquals(List.of("AETERM"), OutputVariableDeriver.derive(r));
    }


    @Test
    void scopePinnedDomainSeqIsExcluded()
    {
        Rule r = rule(new Expr.And(
                List.of(eq(col("LBSEQ"), str("1")), eq(col("LBTESTCD"), str("GLUC")))));
        r.setScope(domains("LB", "AE"));
        List<String> effective = OutputVariableDeriver.derive(r);
        assertFalse(effective.contains("LBSEQ"));
        assertTrue(effective.contains("LBTESTCD"));
    }


    @Test
    void unpinnedDomainSeqSurvives()
    {
        // Scope ALL — the accepted D5 residual: a literal LBSEQ cannot be resolved at load time.
        Rule r = rule(eq(col("LBSEQ"), str("1")));
        r.setScope(domains("ALL"));
        assertTrue(OutputVariableDeriver.derive(r).contains("LBSEQ"));
    }


    @Test
    void srcseqIsNotTreatedAsALocationVariable()
    {
        Rule r = rule(eq(col("SRCSEQ"), str("1")));
        assertTrue(OutputVariableDeriver.derive(r).contains("SRCSEQ"));
    }

    // ------------------------------------------------------------- D6


    @Test
    void variableScopeBuiltinsOnlyOnPerVariablePath()
    {
        // Record-path rule referencing a variable-scope builtin by name: dropped (it would be
        // an unresolvable key). The same name on a per-variable path is kept.
        Rule record = rule(eq(builtin("variable_label"), str("x")));
        assertFalse(OutputVariableDeriver.derive(record).contains("variable_label"));
        Rule perVar = rule(new Expr.And(List.of(eq(builtin("variable_label"), str("x")),
                eq(call("varname"), str("AETERM")))));
        assertTrue(OutputVariableDeriver.derive(perVar).contains("variable_label"));
    }


    @Test
    void datasetScopeBuiltinsAlwaysDerived()
    {
        Rule r = rule(new Expr.And(List.of(eq(builtin("dataset_label"), str("Adverse Events")),
                eq(col("DOMAIN"), str("AE")))));
        assertTrue(OutputVariableDeriver.derive(r).contains("dataset_label"));
    }


    @Test
    void datasetMetadataOperandIsNeverDerived()
    {
        Rule r = rule(eq(builtin("dataset_metadata"), str("x")));
        assertFalse(OutputVariableDeriver.derive(r).contains("dataset_metadata"));
    }

    // ------------------------------------------------------------- D7


    @Test
    void vlmRuleAlwaysEmitsVariableNameFirst()
    {
        // A vlm_* read guarantees the pair regardless of what else the Check mentions (the
        // retired VLM Rule_Type used to carry this; the Check itself does now).
        Rule r = rule(List.of("LBORRES"), eq(col("LBORRES"), call("vlm_codelist")));
        assertEquals(List.of("variable_name", "variable_value", "LBORRES"),
                OutputVariableDeriver.derive(r));
    }


    @Test
    void vlmcRuleAlsoEmitsVariableValue()
    {
        // Per-variable path + value() cursor ⇒ variable_name, variable_value lead the list.
        Rule r = rule(new Expr.And(
                List.of(eq(call("varname"), str("AETERM")), eq(call("value"), str("")))));
        assertEquals(List.of("variable_name", "variable_value"), OutputVariableDeriver.derive(r));
    }


    @Test
    void perVariablePathWithoutValueCursorOmitsVariableValue()
    {
        Rule r = rule(eq(call("varname"), str("AETERM")));
        assertEquals(List.of("variable_name"), OutputVariableDeriver.derive(r));
    }

    // ------------------------------------------------------------- D8


    @Test
    void domainPresenceCheckDoesNotDeriveDatasetNames()
    {
        Rule r = rule(new Expr.Not(call("ds_exists", str("AE"))));
        assertEquals(List.of(), OutputVariableDeriver.derive(r));
    }


    @Test
    void dsExistsOperandNeverContributesRegardlessOfRuleType()
    {
        Rule r = rule(new Expr.And(
                List.of(call("ds_exists", str("SUPPAE")), eq(col("AETERM"), str("t")))));
        assertEquals(List.of("AETERM"), OutputVariableDeriver.derive(r));
    }

    // ------------------------------------------------------------- D9


    @Test
    void preconditionContributesNothing()
    {
        Rule r = rule(eq(col("AESTDTC"), str("2020")));
        r.setPreconditionExpr(eq(col("AEENDTC"), str("2021")));
        assertEquals(List.of("AESTDTC"), OutputVariableDeriver.derive(r));
    }

    // ------------------------------------------------------------- D2 fallback retired (7d)


    /**
     * Phase 7d (D121): the D2 legacy-tree fallback walked the v1 operator-leaf Check of a rule with
     * no compiled expression; the shape no longer exists (an uncompilable Check is a load error),
     * so a rule that never acquired a {@code checkExpr} derives NOTHING from its Check — pinned so
     * the retirement cannot silently turn back into a partial derivation.
     */
    @Test
    void noCompiledExpressionDerivesNothingFromTheCheck()
    {
        Rule r = new Rule();
        r.setCheck(new CheckConditionAll(List.of(expr("empty(AETERM)"),
                expr("not var_exists(\"AESLIFE\")"), expr("additional_columns_empty(TSVAL)"))));
        assertEquals(List.of(), OutputVariableDeriver.derive(r));
    }

    // ------------------------------------------------------------- D10


    @Test
    void resultIsImmutableAndDeduplicated()
    {
        Rule r = rule(List.of("AETERM"),
                new Expr.And(List.of(eq(col("AETERM"), str("t")), eq(col("AETERM"), str("u")))));
        List<String> effective = OutputVariableDeriver.derive(r);
        assertEquals(List.of("AETERM"), effective);
        assertThrows(UnsupportedOperationException.class, () -> effective.add("X"));
    }

    // ------------------------------------------------------------- E-2 (Fix #354) exclusions


    @Test
    void exclusionSubtractsADerivedEntryAndNeverCreatesOne()
    {
        // AEDECOD is derived from the Check; `!AEDECOD` removes it. `!AEZZZ` names nothing the
        // rule reads and must not surface anywhere — an exclusion never creates an entry.
        Rule r = rule(List.of("AETERM", "!AEDECOD", "!AEZZZ"),
                new Expr.And(List.of(eq(col("AETERM"), str("t")), eq(col("AEDECOD"), str("d")))));
        assertEquals(List.of("AETERM"), OutputVariableDeriver.derive(r));
        assertEquals(List.of("AEDECOD", "AEZZZ"), List.copyOf(OutputVariableDeriver.excludedOf(r)));
        assertTrue(OutputVariableDeriver.derivedSet(r).contains("AEDECOD"));
        assertFalse(OutputVariableDeriver.derivedSet(r).contains("AEZZZ"));
    }


    @Test
    void exclusionIsSubtractedAfterTheVariableNameHoist()
    {
        // Per-variable path: variable_name is hoisted to index 0, variable_value to index 1 —
        // and `!variable_name` removes the hoisted lead, leaving variable_value in front.
        Rule r = rule(List.of("!variable_name"), new Expr.And(
                List.of(eq(call("varname"), str("AETERM")), eq(call("value"), str("")))));
        assertEquals(List.of("variable_value"), OutputVariableDeriver.derive(r));
        // the control: without the token the hoisted lead is there
        Rule control = rule(List.of(), new Expr.And(
                List.of(eq(call("varname"), str("AETERM")), eq(call("value"), str("")))));
        assertEquals(List.of("variable_name", "variable_value"),
                OutputVariableDeriver.derive(control));
    }


    @Test
    void exclusionIsSubtractedAfterTheVariableValueHoist()
    {
        Rule r = rule(List.of("LBORRES", "!variable_value"),
                eq(col("LBORRES"), call("vlm_codelist")));
        assertEquals(List.of("variable_name", "LBORRES"), OutputVariableDeriver.derive(r));
    }


    @Test
    void theMatchedFlagIsNeverADerivedOutputVariable()
    {
        // 5b-J (spec §3.3): the flag names a join verdict, not a reportable variable — same
        // disposition as ds_exists' operand. `not AE._matched_ and empty(DTHFL)` derives only
        // DTHFL.
        Expr flag = new Expr.Ref("AE._matched_", OperandKind.MATCHED_FLAG);
        Expr check = new Expr.And(List.of(new Expr.Not(flag),
                new Expr.Call("empty", List.of(col("DTHFL")), Map.of())));
        assertEquals(List.of("DTHFL"), OutputVariableDeriver.derive(rule(check)));
    }


    @Test
    void wildcardIncludeIsNeverReadAsAnExclusion()
    {
        Rule r = rule(List.of("--DTC"), eq(col("--STDTC"), str("x")));
        assertEquals(List.of("--DTC", "--STDTC"), OutputVariableDeriver.derive(r));
        assertEquals(List.of(), List.copyOf(OutputVariableDeriver.excludedOf(r)));
        // and `!--X` excludes the wildcard variable --X
        Rule ex = rule(List.of("--DTC", "!--STDTC"), eq(col("--STDTC"), str("x")));
        assertEquals(List.of("--DTC"), OutputVariableDeriver.derive(ex));
    }


    @Test
    void excludedOfIsEmptyForNullRuleAndNullOutcome()
    {
        assertEquals(List.of(), List.copyOf(OutputVariableDeriver.excludedOf(null)));
        assertEquals(List.of(), List.copyOf(OutputVariableDeriver.excludedOf(new Rule())));
        assertTrue(OutputVariableDeriver.derivedSet(null).isEmpty());
    }


    /**
     * {@code Fix #356} — the rule-aware D5 test. The verbatim set is matched with or without a
     * rule; the wildcard member {@code --SEQ} additionally matches its per-domain resolution, but
     * only for a domain the rule actually pins.
     */
    @Test
    void isLocationVariableResolvesTheWildcardMemberAgainstThePinnedDomains()
    {
        Rule pinned = new Rule();
        Scope scope = new Scope();
        DomainScope domains = new DomainScope();
        domains.setInclude(List.of("LB"));
        scope.setDomains(domains);
        pinned.setScope(scope);

        assertTrue(OutputVariableDeriver.isLocationVariable(pinned, "LBSEQ"));
        assertTrue(OutputVariableDeriver.isLocationVariable(pinned, "--SEQ"));
        assertTrue(OutputVariableDeriver.isLocationVariable(pinned, "USUBJID"));
        // near misses: a different domain's SEQ, and a name that merely starts the same way
        assertFalse(OutputVariableDeriver.isLocationVariable(pinned, "AESEQ"));
        assertFalse(OutputVariableDeriver.isLocationVariable(pinned, "LBSEQUENCE"));
        assertFalse(OutputVariableDeriver.isLocationVariable(pinned, "LBORRES"));

        // no pinned domain ⇒ only the verbatim members
        assertFalse(OutputVariableDeriver.isLocationVariable(new Rule(), "LBSEQ"));
        assertTrue(OutputVariableDeriver.isLocationVariable(new Rule(), "ASEQ"));

        // null rule ⇒ the verbatim test alone, never an NPE
        assertFalse(OutputVariableDeriver.isLocationVariable(null, "LBSEQ"));
        assertTrue(OutputVariableDeriver.isLocationVariable(null, "--SEQ"));
    }


    /**
     * CJ-2 W6 (LOGIC): a pinned domain longer than its two-character prefix ({@code LBCH}) still
     * resolves {@code --SEQ} to the prefix the expansion substitutes ({@code LBSEQ}) as well as to
     * the full code ({@code LBCHSEQ}).
     */
    @Test
    void aLongerPinnedDomainResolvesTheWildcardMemberByItsTwoCharacterPrefix()
    {
        Rule pinned = new Rule();
        pinned.setScope(domains("LBCH"));
        assertTrue(OutputVariableDeriver.isLocationVariable(pinned, "LBSEQ"));
        assertTrue(OutputVariableDeriver.isLocationVariable(pinned, "LBCHSEQ"));
        assertFalse(OutputVariableDeriver.isLocationVariable(pinned, "LBCSEQ"));
        assertFalse(OutputVariableDeriver.isLocationVariable(pinned, "AESEQ"));
    }


    /**
     * CJ-2 W6 (NULL, {@code targetArgument}): a registered call whose target is passed by keyword
     * is read under the descriptor's own first parameter name — never under {@code name}, which
     * only an unregistered inline operation uses.
     */
    @Test
    void aKeywordTargetIsReadUnderTheDescriptorsFirstParameterName()
    {
        String first = net.cumba.corej.core.expr.eval.FunctionRegistry.descriptor("upper")
                .parameters().get(0).name();
        assertFalse("name".equals(first), "the fixture needs a first parameter not named name");
        Rule r = rule(List.of("$u"), eq(opRef("$u"), str("X")));
        r.setCompiledBindings(
                List.of(binding("$u", callKw("upper", List.of(), first, col("AETERM")))));
        assertEquals(List.of("$u", "AETERM"), OutputVariableDeriver.derive(r));
    }

    // ------------------------------------------------------------- inline aggregates (W5/W6 M3)


    /**
     * Combined review W5/W6 M3: an INLINE Check call of a dataset-reading aggregate derives what
     * the binding form derives ({@code contributeTarget}) — its target alone, nothing under
     * {@code domain=}. The walk used to visit every keyword, deriving the {@code filter=} and
     * {@code group=} columns and the bare {@code domain=DS} reference as output variables.
     */
    @Test
    void anInlineForeignAggregateDerivesNoneOfItsArguments()
    {
        Expr maxDate = new Expr.Call(GroupedAggregate.MAX_DATE, List.of(col("DSSTDTC")),
                Map.of("domain", col("DS"), "filter", eq(col("DSDECOD"), str("X")), "group",
                        list(col("STUDYID"))));
        Rule r = rule(new Expr.Binary(Expr.BinOp.NEQ, maxDate, col("DMDTC")));
        assertEquals(List.of("DMDTC"), OutputVariableDeriver.derive(r));

        Expr distinct = new Expr.Call(Distinct.NAME, List.of(col("MHDECOD")),
                Map.of("domain", col("MH")));
        Rule d = rule(new Expr.Binary(Expr.BinOp.IN, col("AEDECOD"), distinct));
        assertEquals(List.of("AEDECOD"), OutputVariableDeriver.derive(d));

        Expr count = new Expr.Call(RecordCount.NAME, List.of(),
                Map.of("domain", col("DM"), "group", list(col("STUDYID"))));
        Rule c = rule(new Expr.Binary(Expr.BinOp.NEQ, count, col("AECOUNT")));
        assertEquals(List.of("AECOUNT"), OutputVariableDeriver.derive(c));

        // Round 2 M1: read_value reads another dataset too (domain= is required) — an inline call
        // derived TSVAL, the bare TS and the filter's TSPARMCD as reported variables.
        Expr read = new Expr.Call(ReadValue.NAME, List.of(col("TSVAL")),
                Map.of("domain", col("TS"), "filter", eq(col("TSPARMCD"), str("SSTDTC"))));
        Rule v = rule(new Expr.Binary(Expr.BinOp.NEQ, read, col("RFSTDTC")));
        assertEquals(List.of("RFSTDTC"), OutputVariableDeriver.derive(v));
    }


    /**
     * G-303 ({@code PLAN-corej-landing-engine-gaps}, review fold F4): the {@code filter=} of
     * {@code referenced_record_count} reads columns of the REFERENCED dataset, so the walk skips
     * that slot — the pointer's own operands are still derived. Red-first: at {@code c9cabda0} the
     * walk derived {@code SPDEVID}, the filter's target column, as an output variable of the
     * primary.
     */
    @Test
    void theFilterOfAReferencedRecordCountDerivesNoColumn()
    {
        Expr count = new Expr.Call(ReferencedRecordCount.NAME,
                List.of(col("SRCDOM"), col("SRCSEQ")),
                Map.of("key_variable", list(str("--SEQ"), str("ASEQ")), "keys",
                        list(col("USUBJID")), "filter", call("empty", col("SPDEVID"))));
        Rule r = rule(new Expr.Binary(Expr.BinOp.EQ, count, new Expr.Lit(Expr.LitKind.NUMBER, 0)));
        List<String> derived = OutputVariableDeriver.derive(r);
        assertFalse(derived.contains("SPDEVID"), "the filter's column is the target's: " + derived);
        // the pointer's dataset operand is derived as before (SRCSEQ sits in the value role, D2c)
        assertEquals(List.of("SRCDOM"), derived);
    }


    @Test
    void anInlineLocalAggregateDerivesItsTargetButNotItsParameters()
    {
        // No domain=: the target is a primary column (as the binding form's D4b), the filter=
        // and group= columns are parameters, never reported.
        Expr maxDate = new Expr.Call(GroupedAggregate.MAX_DATE, List.of(col("AESTDTC")),
                Map.of("filter", eq(col("AESER"), str("Y")), "group", list(col("STUDYID"))));
        Rule r = rule(new Expr.Binary(Expr.BinOp.NEQ, maxDate, col("AEENDTC")));
        assertEquals(List.of("AESTDTC", "AEENDTC"), OutputVariableDeriver.derive(r));
        // ... and the binding form agrees
        Rule b = rule(List.of("$max"), eq(opRef("$max"), col("AEENDTC")));
        b.setCompiledBindings(List.of(binding("$max", maxDate)));
        assertEquals(List.of("$max", "AEENDTC", "AESTDTC"), OutputVariableDeriver.derive(b));
    }

    // ------------------------------------------------------------- var_exists literal (W2 L4)


    /**
     * Combined review W2 L4: D-W2-12 derives a quoted {@code var_exists} literal as a reported name
     * only when it is a plain column name — a dotted {@code "DM.ARMCD"} is a foreign column and a
     * {@code "${VAR}"} template is not a name.
     */
    @Test
    void aVarExistsBindingDerivesOnlyAPlainQuotedName()
    {
        for (String literal : List.of("DM.ARMCD", "${VAR}"))
        {
            Rule r = rule(List.of("$probe"), eq(opRef("$probe"), str("true")));
            r.setCompiledBindings(List.of(new CompiledBinding("$probe",
                    call("var_exists", str(literal)), List.of(), null)));
            assertEquals(List.of("$probe"), OutputVariableDeriver.derive(r), literal);
        }
        // the control: a --prefixed plain name is still derived (resolved per domain later)
        Rule wildcard = rule(List.of("$probe"), eq(opRef("$probe"), str("true")));
        wildcard.setCompiledBindings(List.of(new CompiledBinding("$probe",
                call("var_exists", str("--TRTEM")), List.of(), null)));
        assertEquals(List.of("$probe", "--TRTEM"), OutputVariableDeriver.derive(wildcard));
    }

    // ------------------------------------------------- CJ-2 W1: the walkers at every position

    private static final String KEYWORD_ACCESSOR = "max_value_length(variable_name, unit=\"bytes\")";

    static Stream<ExprNesting.Placed> keywordAccessorPlacements()
    {
        return ExprNesting.operandAndCall(KEYWORD_ACCESSOR, "4", NoCheckAssertions.NEUTRAL_CHECK);
    }


    /**
     * The target column as a binding's value at every operand position, and as a call's first
     * positional argument (its target). A call's other arguments are parameters and derive nothing
     * (contributeTarget's javadoc), so the last-argument and keyword placements are left out. The
     * neutral parts read no column: a column there would be a target of its own.
     */
    static Stream<ExprNesting.Placed> bindingTargetPlacements()
    {
        return Stream.concat(ExprNesting.operand("AESTDY", "\"x\"", "1 == 1").stream(),
                Stream.of(ExprNesting.call("AESTDY", "\"x\"").get(0)));
    }


    /**
     * CJ-2 W1: the keyword-bearing accessor form is recorded wherever it stands in the Check — a
     * comparison's right operand, a list item, a call's positional or keyword argument, under
     * {@code not} / {@code and} / {@code or}.
     */
    @ParameterizedTest
    @MethodSource("keywordAccessorPlacements")
    void aKeywordAccessorFormIsRecordedAtEveryPosition(ExprNesting.Placed placed)
    {
        Rule r = rule(net.cumba.corej.core.expr.CheckExpressionParser.parse(placed.text()));
        assertEquals(
                Map.of("variable_max_size",
                        net.cumba.corej.core.expr.CheckExpressionParser.parse(KEYWORD_ACCESSOR)),
                OutputVariableDeriver.operandFormsOf(r), placed.text());
    }


    /**
     * CJ-2 W1: D4b reads a compiled binding's target column wherever it stands in the binding's
     * expression — the right operand, a list item, under {@code not} / {@code and} / {@code or}.
     */
    @ParameterizedTest
    @MethodSource("bindingTargetPlacements")
    void aBindingTargetIsDerivedAtEveryPosition(ExprNesting.Placed placed)
    {
        Rule r = rule(eq(opRef("$b"), str("x")));
        r.setCompiledBindings(List.of(binding("$b",
                net.cumba.corej.core.expr.CheckExpressionParser.parse(placed.text()))));
        assertEquals(List.of("$b", "AESTDY"), OutputVariableDeriver.derive(r), placed.text());
    }


    /**
     * CJ-2 W3: a binding's target derives a reported column for exactly the two reference kinds
     * that name a column of the evaluation dataset — a bare column and a {@code --} / ADaM template
     * (expanded per dataset later) — and for no sibling kind: a dotted column and a join-match flag
     * are foreign, a {@code $} reference is another binding (its own D4a), a built-in is no column.
     */
    @Test
    void aBindingTargetDerivesOnlyAColumnOrATemplateReference()
    {
        Map<Expr, List<String>> expected = new java.util.LinkedHashMap<>();
        expected.put(col("AETERM"), List.of("$b", "AETERM"));
        expected.put(new Expr.Ref("--TERM", OperandKind.WILDCARD_COLUMN), List.of("$b", "--TERM"));
        expected.put(new Expr.Ref("DM.ARMCD", OperandKind.DOTTED_REF), List.of("$b"));
        expected.put(new Expr.Ref("DM._matched_", OperandKind.MATCHED_FLAG), List.of("$b"));
        expected.put(opRef("$a"), List.of("$b"));
        expected.put(builtin("varname"), List.of("$b"));
        expected.forEach((target, derived) ->
        {
            Rule r = rule(eq(opRef("$b"), str("x")));
            r.setCompiledBindings(List.of(binding("$b", call("upper", target))));
            assertEquals(derived, OutputVariableDeriver.derive(r), target.toString());
        });
    }

    // ------------------------------------------------------------- CJ-2 W5


    /**
     * CJ-2 W5 (RETVAL): a rule with check levels derives from EVERY level's expression (Plan C
     * §3.3) — a column only a weaker level reads is derived too.
     */
    @Test
    void everyCheckLevelContributes()
    {
        Rule r = new Rule();
        Map<net.cumba.datatable.report.Severity, Expr> levels = new java.util.LinkedHashMap<>();
        levels.put(net.cumba.datatable.report.Severity.ERROR, eq(col("AETERM"), str("t")));
        levels.put(net.cumba.datatable.report.Severity.WARNING, eq(col("AEDECOD"), str("d")));
        r.setCheckLevelExprs(levels);
        assertEquals(List.of("AETERM", "AEDECOD"), OutputVariableDeriver.derive(r));
    }


    /**
     * CJ-2 W5 (BOOLRET): only a LIST literal root makes a binding bulk; a scalar literal root is an
     * ordinary reported value and its id is derived.
     */
    @Test
    void aScalarLiteralBindingIsNotBulk()
    {
        Rule r = rule(eq(col("AETERM"), opRef("$term")));
        r.setCompiledBindings(List.of(binding("$term", str("HEADACHE")),
                binding("$n", new Expr.Lit(Expr.LitKind.NUMBER, 3)),
                binding("$list", list(str("A")))));
        List<String> effective = OutputVariableDeriver.derive(r);
        assertTrue(effective.contains("$term"), effective::toString);
        assertTrue(effective.contains("$n"), effective::toString);
        assertFalse(effective.contains("$list"), effective::toString);
    }


    /**
     * CJ-2 W5 (BOOLRET): a driver template is a {@code ${VAR}} substitution; a driver-free
     * wildcard, a plain name and a text that does not parse as an operand are none.
     */
    @Test
    void isDriverTemplateTruthTable()
    {
        assertTrue(OutputVariableDeriver.isDriverTemplate("ADSL.PH${APHASEN:%d}SDT"));
        assertTrue(OutputVariableDeriver.isDriverTemplate("TRT${*}${APERIOD}"));
        assertFalse(OutputVariableDeriver.isDriverTemplate("TRT${*}PN"), "driver-free wildcard");
        assertFalse(OutputVariableDeriver.isDriverTemplate("AETERM"), "no placeholder");
        assertFalse(OutputVariableDeriver.isDriverTemplate(null), "no name");
        assertFalse(OutputVariableDeriver.isDriverTemplate("AP${APERIOD"),
                "an unterminated placeholder does not parse, so it is no template");
        assertFalse(OutputVariableDeriver.isDriverTemplate("TRT${*:%d}PN"),
                "a refused wildcard format does not parse either");
    }

}
