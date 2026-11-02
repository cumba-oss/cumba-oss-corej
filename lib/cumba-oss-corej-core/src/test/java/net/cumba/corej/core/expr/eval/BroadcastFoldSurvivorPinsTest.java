package net.cumba.corej.core.expr.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import net.cumba.corej.core.exec.BindingValue;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.VariableMetadataResult;
import net.cumba.corej.core.expr.CheckExpressionParser;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.expr.eval.BroadcastFold.Verdict;
import net.cumba.corej.core.model.CompiledBinding;
import net.cumba.datatable.testkit.SyntheticDataTable;
import org.junit.jupiter.api.Test;

/**
 * Value-level pins for the {@link BroadcastFold} decision surface that {@code BroadcastFoldTest}
 * exercises only incidentally.
 *
 * <p>
 * <b>Why this matters.</b> {@code BroadcastFold} decides <em>how a verdict broadcasts</em>: whether
 * a leaf collapses to one dataset-level answer or is handed to the row path. A defect here does not
 * change what a rule <em>means</em>, it changes <b>which rows the rule fires on</b> and how many
 * findings it reports — invisible to a rule reviewer, and wrong on real submissions. Every test
 * below therefore asserts the exact {@link Verdict} / boolean / column name, and every branch is
 * pinned with at least one case on each side.
 * </p>
 */
class BroadcastFoldSurvivorPinsTest
{

    private static final Expr.Lit LIT_A = new Expr.Lit(Expr.LitKind.STRING, "a");

    private static final Expr.Lit TRUE_LIT = new Expr.Lit(Expr.LitKind.BOOL, true);

    private static final Expr.Lit FALSE_LIT = new Expr.Lit(Expr.LitKind.BOOL, false);

    /** AE with AETERM / AESEV present and AEXX absent — the standard fixture below. */
    private static EvaluationContext ctx(Map<String, Object> variables)
    {
        return EvaluationContext.builder()
                .table(new SyntheticDataTable("AE", List.of("AETERM", "AESEV"), new String[]
                {
                        "x"
                }, 2)).variables(variables).domainPrefix("AE").build();
    }


    private static EvaluationContext ctx()
    {
        return ctx(Map.of());
    }


    /**
     * A per-row compiled binding's holder — its hand-over is a {@link Vector}, one value per row.
     * (Until runbook W8 these pins used a runtime {@code GroupedResult} for the per-row $-value.)
     */
    private static BindingValue perRowBinding()
    {
        return new BindingValue(new CompiledBinding("$g",
                CheckExpressionParser.parse("upper(AETERM)"), List.of(), Domain.ROW));
    }


    private static Expr.Call call(String name, Expr... args)
    {
        return new Expr.Call(name, List.of(args), Map.of());
    }


    private static Expr.Ref col(String name)
    {
        return new Expr.Ref(name, OperandKind.COLUMN);
    }

    // ------------------------------------------------------------------
    // isFoldableColumnReference — the character-class gate that decides whether a
    // leaf is even eligible for the absent-column fold. Too permissive and engine
    // meta-names ("variable_name") get folded as if they were data columns; too
    // strict and a real absent column never folds.
    // ------------------------------------------------------------------


    @Test
    void foldableColumnReference_acceptsExactlyUpperDigitUnderscoreAfterAnUpperFirstChar()
    {
        // Accepting side — each case sits ON a character-class boundary, so a widened or
        // narrowed comparison ('A'..'Z', '0'..'9') flips it.
        assertTrue(BroadcastFold.isFoldableColumnReference("AETERM"), "plain upper-case column");
        assertTrue(BroadcastFold.isFoldableColumnReference("A"), "first char exactly 'A'");
        assertTrue(BroadcastFold.isFoldableColumnReference("Z"), "first char exactly 'Z'");
        assertTrue(BroadcastFold.isFoldableColumnReference("AA"), "tail char exactly 'A'");
        assertTrue(BroadcastFold.isFoldableColumnReference("AZ"), "tail char exactly 'Z'");
        assertTrue(BroadcastFold.isFoldableColumnReference("A0"), "tail digit exactly '0'");
        assertTrue(BroadcastFold.isFoldableColumnReference("A9"), "tail digit exactly '9'");
        assertTrue(BroadcastFold.isFoldableColumnReference("A_B"), "underscore is allowed in tail");
        assertTrue(BroadcastFold.isFoldableColumnReference("RFSTDTC"), "a real SDTM column");
    }


    @Test
    void foldableColumnReference_rejectsEverythingOutsideThatClass()
    {
        // Rejecting side — the negative case for every accept above.
        assertFalse(BroadcastFold.isFoldableColumnReference(null), "null is not a column");
        assertFalse(BroadcastFold.isFoldableColumnReference(""), "empty is not a column");
        assertFalse(BroadcastFold.isFoldableColumnReference("@X"), "'@' is one below 'A'");
        assertFalse(BroadcastFold.isFoldableColumnReference("[X"), "'[' is one above 'Z'");
        assertFalse(BroadcastFold.isFoldableColumnReference("0AE"), "a digit may not lead");
        assertFalse(BroadcastFold.isFoldableColumnReference("variable_name"),
                "engine meta-names start lower-case and must never fold as data columns");
        assertFalse(BroadcastFold.isFoldableColumnReference("AEterm"), "lower-case tail char");
        assertFalse(BroadcastFold.isFoldableColumnReference("AE@X"), "tail '@' is one below 'A'");
        assertFalse(BroadcastFold.isFoldableColumnReference("AE[X"), "tail '[' is one above 'Z'");
        assertFalse(BroadcastFold.isFoldableColumnReference("AE/X"), "tail '/' is one below '0'");
        assertFalse(BroadcastFold.isFoldableColumnReference("AE:X"), "tail ':' is one above '9'");
        assertFalse(BroadcastFold.isFoldableColumnReference("AE-X"), "'-' is not underscore");
        assertFalse(BroadcastFold.isFoldableColumnReference("$OP"), "a $-operation ref");
        assertFalse(BroadcastFold.isFoldableColumnReference("EX.AETERM"), "a dotted cross-ds name");
        assertFalse(BroadcastFold.isFoldableColumnReference("AE*"), "a wildcard capture");
        assertFalse(BroadcastFold.isFoldableColumnReference("A$B"), "a sigil mid-name");
        assertFalse(BroadcastFold.isFoldableColumnReference("A.B"), "a dot mid-name");
        assertFalse(BroadcastFold.isFoldableColumnReference("A*B"), "a star mid-name");
    }

    // ------------------------------------------------------------------
    // ⭐⭐ RETIRED SECTION, 2026-09-21 — anyJoinedDatasetHasColumn
    //
    // This section pinned the doctrine the owner's ruling ABOLISHED. Its own banner said it
    // verbatim: "a column that is absent from the primary table but surfaceable through a
    // Match_Datasets join must NOT fold to absent". Under `UVC unqualified` plus the uniformity
    // ruling a bare name the primary lacks folds to the absent-column constant no matter what any
    // join carries, and the method it pinned has been REMOVED (zero production callers).
    // ⛔ A survivor pin whose survivor is dead, asserting the negation of the live ruling, is worse
    // than no pin: the next reader takes it for the contract. Review round 1 found it; it was not
    // among the 28 tests the change dispositioned, because nothing made it fail.
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------

    // ⚠ The joinedCtx helper went with it -- it built a join-bearing context for no other test.

    // ------------------------------------------------------------------
    // leafNameColumn / nameSideColumn — which operand is the leaf's NAME side.
    // Pinned through the one observable consequence: the absent-column dataset-level fold of a
    // leaf over a wholly-absent column (one dataset-level verdict; `empty` folds TRUE).
    // ------------------------------------------------------------------


    @Test
    void emptyOverAnAbsentColumnBroadcastsTrue_viaTheLeafNameSide()
    {
        // AEXX is absent from AE and from every join ⇒ empty(AEXX) is TRUE for every row: `empty`
        // fires on an absent column (ExprCompiler.FIRES_ON_ABSENT_COLUMN, EC-43), and the D111
        // level calculus folds the leaf once at dataset level.
        assertEquals(Verdict.TRUE, BroadcastFold.fold(call("empty", col("AEXX")), ctx(), false),
                "absent column + empty() ⇒ one dataset-level TRUE");
        // D77: a wildcard spelling never reaches the fold any more — specialisation resolved it
        // at bind time, and one that survives is an error, not a name side to resolve.
        org.junit.jupiter.api.Assertions.assertThrows(
                net.cumba.corej.core.expr.ExpressionException.class,
                () -> BroadcastFold.fold(
                        call("empty", new Expr.Ref("--XX", OperandKind.WILDCARD_COLUMN)), ctx(),
                        false),
                "an unspecialised --prefixed name side is an error (D77b)");
        // is_missing is NOT a second "fires on absent" operator any more: register D50 (owner
        // 2026-10-05, .claude/docs/rulings/value-semantics.md) made it strict — true only for a
        // MissingValue — and took it out of FIRES_ON_ABSENT_COLUMN. The absent column still folds
        // at dataset level (D111), but to its TYPE DEFAULT (D34 #3/#4, D76a), and the fold sees
        // the position through the context's numericExpectedColumns: untyped / character ⇒ "" ⇒
        // FALSE; numeric-expected ⇒ MIS ⇒ TRUE.
        assertEquals(Verdict.FALSE,
                BroadcastFold.fold(call("is_missing", col("AEXX")), ctx(), false),
                "D50: an untyped absent column reads \"\", which is not missing");
        assertEquals(Verdict.TRUE,
                BroadcastFold.fold(call("is_missing", col("AEXX")),
                        ctx().toBuilder().numericExpectedColumns(Set.of("AEXX")).build(), false),
                "D50: a numeric-expected absent column reads MIS, which is missing");
        // Negative 1 — the column is PRESENT, so nothing folds and the row path decides.
        assertEquals(Verdict.UNKNOWN,
                BroadcastFold.fold(call("empty", col("AETERM")), ctx(), false),
                "a present column never takes the absent-column short-circuit");
        // Negative 2 — an exists call is never a name side (it is a presence fact, evaluated).
        assertEquals(Verdict.FALSE,
                BroadcastFold.fold(call("var_exists", col("AEXX")), ctx(), false),
                "var_exists(AEXX) is evaluated as a presence fact, not folded as a name side");
        // Negative 3 — a zero-argument call has no name side at all.
        assertEquals(Verdict.UNKNOWN, BroadcastFold.fold(call("empty"), ctx(), false),
                "no positional argument ⇒ no name side ⇒ no fold");
        // Negative 4 — a non-column name side (an operation ref) is not foldable.
        assertEquals(Verdict.UNKNOWN,
                BroadcastFold.fold(
                        call("is_missing", new Expr.Ref("$op", OperandKind.OPERATION_REF)),
                        ctx(Map.of("$op", perRowBinding())), false),
                "a $-ref name side is not a column-presence question");
    }

    // ------------------------------------------------------------------
    // Bool-literal comparison of a broadcast verdict — `pred == true` / `pred != false`
    // must fold exactly as the bare predicate does, in BOTH operand orders.
    // ------------------------------------------------------------------


    @Test
    void boolLiteralComparisonsFoldAsTheBarePredicate_inBothOrdersAndBothPolarities()
    {
        Expr present = call("var_exists", col("AETERM"));
        Expr absent = call("var_exists", col("AEXX"));
        // literal on the RIGHT
        assertEquals(Verdict.TRUE,
                BroadcastFold.fold(new Expr.Binary(Expr.BinOp.EQ, present, TRUE_LIT), ctx(), false),
                "var_exists(AETERM) == true is the verdict's identity");
        assertEquals(Verdict.FALSE,
                BroadcastFold.fold(new Expr.Binary(Expr.BinOp.EQ, absent, TRUE_LIT), ctx(), false),
                "var_exists(AEXX) == true is FALSE, not merely undecided");
        // literal on the LEFT — the mirrored disjunct
        assertEquals(Verdict.TRUE,
                BroadcastFold.fold(new Expr.Binary(Expr.BinOp.EQ, TRUE_LIT, present), ctx(), false),
                "true == var_exists(AETERM) folds identically");
        assertEquals(Verdict.FALSE,
                BroadcastFold.fold(new Expr.Binary(Expr.BinOp.EQ, TRUE_LIT, absent), ctx(), false));
        // NEQ is the other accepted comparison operator
        assertEquals(
                Verdict.TRUE, BroadcastFold
                        .fold(new Expr.Binary(Expr.BinOp.NEQ, present, FALSE_LIT), ctx(), false),
                "var_exists(AETERM) != false is the same verdict");
        assertEquals(Verdict.FALSE, BroadcastFold
                .fold(new Expr.Binary(Expr.BinOp.NEQ, present, TRUE_LIT), ctx(), false));
        // Negative — an ORDERING comparison against a bool literal is NOT the verdict identity,
        // so it must not take this arm.
        assertEquals(Verdict.UNKNOWN,
                BroadcastFold.fold(new Expr.Binary(Expr.BinOp.LT, present, TRUE_LIT), ctx(), false),
                "only == / != reduce a predicate against a bool literal");
        // Negative — a STRING literal is not a bool literal, so no verdict identity.
        assertEquals(Verdict.UNKNOWN,
                BroadcastFold.fold(new Expr.Binary(Expr.BinOp.EQ, present, LIT_A), ctx(), false),
                "\"a\" is not a bool literal");
        // Negative — the non-literal side must itself be dataset-constant.
        assertEquals(Verdict.UNKNOWN,
                BroadcastFold.fold(
                        new Expr.Binary(Expr.BinOp.EQ, call("empty", col("AETERM")), TRUE_LIT),
                        ctx(), false),
                "empty(<data column>) is not dataset-constant, so == true stays undecided");
    }

    // ------------------------------------------------------------------
    // Bare leaves: a $-boolean verdict and a bare bool literal.
    // ------------------------------------------------------------------


    @Test
    void bareOperationRefAndBareBoolLiteralAreDatasetConstantLeaves()
    {
        // Asserted on the classifier rather than on fold(): a BARE leaf of either shape is
        // classified dataset-constant here and then declined by the native compiler, so fold()
        // cannot distinguish the two answers — the classification is the observable contract that
        // the per-variable arm and RulePackageLoader's broadcast flag both read.
        EvaluationContext c = ctx(Map.of("$b", true, "$f", false));
        assertTrue(BroadcastFold
                .isDatasetConstantLeaf(new Expr.Ref("$b", OperandKind.OPERATION_REF), c, false),
                "a bare $-boolean verdict is a dataset constant");
        assertTrue(BroadcastFold
                .isDatasetConstantLeaf(new Expr.Ref("$f", OperandKind.OPERATION_REF), c, false),
                "... regardless of the value it carries");
        assertTrue(BroadcastFold.isDatasetConstantLeaf(TRUE_LIT, c, false), "bare `true` literal");
        assertTrue(BroadcastFold.isDatasetConstantLeaf(FALSE_LIT, c, false), "bare `false`");
        // Negative — a bare data-column reference is per-row, never a dataset constant.
        assertFalse(BroadcastFold.isDatasetConstantLeaf(col("AETERM"), c, false),
                "a bare column reference reads rows");
        // Negative — a bare WILDCARD column reference likewise.
        assertFalse(
                BroadcastFold.isDatasetConstantLeaf(
                        new Expr.Ref("--TERM", OperandKind.WILDCARD_COLUMN), c, false),
                "a bare wildcard column reference reads rows");
        // Negative — a bare STRING literal is not a boolean verdict.
        assertFalse(BroadcastFold.isDatasetConstantLeaf(LIT_A, c, false),
                "a bare string literal is not a broadcast verdict");
    }

    // ------------------------------------------------------------------
    // providersAvailable — a LIBRARY-level accessor with no Library provider must stay
    // UNKNOWN so the rule reports SKIPPED, never a verdict computed over a null read.
    // ------------------------------------------------------------------


    @Test
    void libraryLevelAccessorWithoutProviderStaysUnknown_butADataOnlyLeafStillDecides()
    {
        Expr libraryCmp = new Expr.Binary(Expr.BinOp.EQ,
                call("ds_label", new Expr.Lit(Expr.LitKind.STRING, "DATA")),
                call("ds_label", new Expr.Lit(Expr.LitKind.STRING, "LIBRARY")));
        assertEquals(Verdict.UNKNOWN, BroadcastFold.fold(libraryCmp, ctx(), false),
                "no Library provider ⇒ the leaf must not be decided");
        // Negative: the identical shape over DATA only carries no provider requirement and
        // decides — so the veto is scoped to the provider levels actually read.
        Expr dataCmp = new Expr.Binary(Expr.BinOp.EQ,
                call("ds_name", new Expr.Lit(Expr.LitKind.STRING, "DATA")),
                new Expr.Lit(Expr.LitKind.STRING, "AE"));
        assertEquals(Verdict.TRUE, BroadcastFold.fold(dataCmp, ctx(), false),
                "a DATA-level leaf needs no provider and still decides");
    }

    // ------------------------------------------------------------------
    // isLibraryGateCall — the §9.C skip gates, which fold even with no provider.
    // Arity is load-bearing: `available()` with no operand is not a gate.
    // ------------------------------------------------------------------


    @Test
    void libraryGateCallsAreRecognisedByNameAndArity()
    {
        assertTrue(BroadcastFold.isLibraryGateCall(call("library_available")));
        assertTrue(BroadcastFold.isLibraryGateCall(call("available", LIT_A)));
        assertTrue(BroadcastFold.isLibraryGateCall(call("dictionary_available", LIT_A)));
        // Negative — wrong arity on each of the three.
        assertFalse(BroadcastFold.isLibraryGateCall(call("library_available", LIT_A)),
                "library_available takes no operand");
        assertFalse(BroadcastFold.isLibraryGateCall(call("available")),
                "available() with no operand is not the gate");
        assertFalse(BroadcastFold.isLibraryGateCall(call("available", LIT_A, LIT_A)),
                "available/2 is not the gate");
        assertFalse(BroadcastFold.isLibraryGateCall(call("dictionary_available")),
                "dictionary_available() with no type is not the gate");
        // Negative — an unrelated name.
        assertFalse(BroadcastFold.isLibraryGateCall(call("empty", LIT_A)));
    }

    // ------------------------------------------------------------------
    // isDatasetFactCall / isDatasetFactBoolCall — the operand shape gates.
    // ------------------------------------------------------------------


    @Test
    void datasetFactCallRequiresLiteralArgumentsAndNoKwargs()
    {
        Expr.Lit dataLevel = new Expr.Lit(Expr.LitKind.STRING, "DATA");
        assertTrue(BroadcastFold.isDatasetFactCall(call("ds_name", dataLevel)),
                "a DATASET-scope accessor over a literal level is a dataset fact");
        assertTrue(BroadcastFold.isDatasetFactCall(call("record_count")));
        // Negative — a non-literal argument makes the accessor row-dependent in shape.
        assertFalse(BroadcastFold.isDatasetFactCall(call("ds_name", col("AETERM"))),
                "a column argument is not a literal level");
        // Negative — record_count with an argument is not the zero-arity dataset fact.
        assertFalse(BroadcastFold.isDatasetFactCall(call("record_count", dataLevel)));
        // Negative — kwargs disqualify outright.
        assertFalse(
                BroadcastFold.isDatasetFactCall(
                        new Expr.Call("ds_name", List.of(dataLevel), Map.of("k", LIT_A))),
                "kwargs are never part of a dataset-fact accessor");
        // A pure wrapper over facts stays a fact; over a data column it does not.
        assertTrue(BroadcastFold.isDatasetFactCall(call("upper", dataLevel)));
        assertFalse(BroadcastFold.isDatasetFactCall(call("upper", col("AETERM"))));
        assertFalse(BroadcastFold.isDatasetFactCall(call("upper")), "no argument to wrap");
    }


    @Test
    void datasetFactBoolCallRequiresAtLeastOneArgumentAndNoKwargs()
    {
        assertTrue(BroadcastFold.isDatasetFactBoolCall(call("empty", LIT_A)),
                "empty(<literal>) is a BOOLEAN predicate over a dataset fact");
        // Negative — zero arity: the early guard must reject, not fall through.
        assertFalse(BroadcastFold.isDatasetFactBoolCall(call("empty")),
                "a zero-argument call has no fact operands to be constant over");
        // Negative — kwargs present.
        assertFalse(
                BroadcastFold.isDatasetFactBoolCall(
                        new Expr.Call("empty", List.of(LIT_A), Map.of("k", LIT_A))),
                "kwargs disqualify the bool-call shape");
        // Negative — a per-row operand.
        assertFalse(BroadcastFold.isDatasetFactBoolCall(call("empty", col("AETERM"))));
        // Negative — not a registered BOOLEAN function.
        assertFalse(BroadcastFold.isDatasetFactBoolCall(call("upper", LIT_A)),
                "upper() is a VALUE function, not a boolean predicate");
    }

    // ------------------------------------------------------------------
    // isRowIndependentOperation (through isDatasetFactOperand) — an inlined operation
    // is a dataset fact only when it resolves to ONE value for the whole dataset.
    // Getting this wrong broadcasts a per-row answer to every row.
    // ------------------------------------------------------------------


    @Test
    void inlineOperationIsADatasetFactOnlyWhenItResolvesRowIndependently()
    {
        assertTrue(BroadcastFold.isDatasetFactOperand(call("distinct", col("AEDECOD"))),
                "distinct(VAR) yields one whole-dataset set");
        // Negative — an explicit group keyword makes it per-row.
        assertFalse(
                BroadcastFold.isDatasetFactOperand(new Expr.Call("distinct",
                        List.of(col("AEDECOD")), Map.of("group", col("USUBJID")))),
                "a `group` keyword resolves per row");
        // Negative — the retired value_is_reference form is the per-row registry function
        // referenced_dataset_variables(RDOMAIN) since runbook W7 (a column read, never a fact).
        assertFalse(
                BroadcastFold
                        .isDatasetFactOperand(call("referenced_dataset_variables", col("RDOMAIN"))),
                "referenced_dataset_variables(RDOMAIN) is per row");
        // ... and a distinct under domain= is still one whole-dataset set.
        assertTrue(
                BroadcastFold
                        .isDatasetFactOperand(new Expr.Call("distinct", List.of(col("AEDECOD")),
                                Map.of("domain", new Expr.Lit(Expr.LitKind.STRING, "AE")))),
                "distinct(VAR, domain=\"AE\") yields one whole-dataset set");
        // Negative — a registry function (dy since wave 1) and the always-grouped operations.
        assertFalse(BroadcastFold.isDatasetFactOperand(call("dy", col("AESTDTC"))),
                "dy is a per-row registry function, not an inline operation");
        assertFalse(
                BroadcastFold.isDatasetFactOperand(
                        call("has_mixed_emptiness_within_group", col("AETERM"))),
                "has_mixed_emptiness_within_group is a registry function since wave 1, not an inline"
                        + " operation");
        // Negative — a plain data column is never a dataset fact.
        assertFalse(BroadcastFold.isDatasetFactOperand(col("AETERM")));
        // Positive controls for the other operand shapes.
        assertTrue(BroadcastFold.isDatasetFactOperand(LIT_A));
        assertTrue(
                BroadcastFold.isDatasetFactOperand(new Expr.Ref("$op", OperandKind.OPERATION_REF)));
    }

    // ------------------------------------------------------------------
    // operationRefsSafe — the runtime $-operand safety walk. It must reach EVERY
    // position of the tree: a per-row $-ref hidden in an OR branch or in a call's
    // KEYWORD argument is just as unsafe as one in the obvious place.
    // ------------------------------------------------------------------


    @Test
    void operationRefSafetyWalkReachesCombinatorsAndKeywordArguments()
    {
        EvaluationContext c = ctx(Map.of("$g", perRowBinding(), "$s", "scalar"));
        Expr perRow = new Expr.Ref("$g", OperandKind.OPERATION_REF);
        Expr scalar = new Expr.Ref("$s", OperandKind.OPERATION_REF);
        Expr safeBinary = new Expr.Binary(Expr.BinOp.EQ, scalar, LIT_A);
        Expr unsafeBinary = new Expr.Binary(Expr.BinOp.EQ, perRow, LIT_A);

        assertTrue(BroadcastFold.operationRefsSafe(new Expr.And(List.of(safeBinary, safeBinary)), c,
                false), "an all-scalar AND is safe");
        assertFalse(BroadcastFold.operationRefsSafe(new Expr.And(List.of(safeBinary, unsafeBinary)),
                c, false), "one per-row ref anywhere in an AND makes it unsafe");
        assertTrue(BroadcastFold.operationRefsSafe(new Expr.Or(List.of(safeBinary, safeBinary)), c,
                false), "an all-scalar OR is safe");
        assertFalse(BroadcastFold.operationRefsSafe(new Expr.Or(List.of(safeBinary, unsafeBinary)),
                c, false), "one per-row ref anywhere in an OR makes it unsafe");
        assertFalse(BroadcastFold.operationRefsSafe(new Expr.Not(unsafeBinary), c, false),
                "negation does not launder a per-row ref");
        // Keyword-argument position — the arm a walk that only visits positional args misses.
        assertTrue(
                BroadcastFold.operationRefsSafe(
                        new Expr.Call("f", List.of(scalar), Map.of("k", scalar)), c, false),
                "scalar refs in both positions are safe");
        assertFalse(
                BroadcastFold.operationRefsSafe(
                        new Expr.Call("f", List.of(scalar), Map.of("k", perRow)), c, false),
                "a per-row ref in a KEYWORD argument is unsafe");
        // VariableMetadataResult is safe only on the per-variable arm.
        EvaluationContext vmrCtx = ctx(
                Map.of("$v", new VariableMetadataResult(Map.of("AETERM", "Term"))));
        Expr vmr = new Expr.Ref("$v", OperandKind.OPERATION_REF);
        assertFalse(BroadcastFold.operationRefsSafe(vmr, vmrCtx, false));
        assertTrue(BroadcastFold.operationRefsSafe(vmr, vmrCtx, true));
    }


    /**
     * {@code absentColumnLeafLevel} over a list literal and over the cursor calls (Pack CJ-2 W3,
     * the KIND survivors of {@code listLevel} and {@code callLevel}): a list of literals is a
     * dataset fact, a list naming a present column is per row and one naming only an absent column
     * folds; a synthetic list holding a non-expression is declined. The nullary {@code value()} and
     * {@code varname()} read the cursor — per row — while any other nullary call is the join of no
     * operands, a dataset fact.
     */
    @Test
    void theLeafLevelOfAListLiteralAndOfTheCursorCalls()
    {
        assertEquals(BroadcastFold.AbsentLeafLevel.DATASET, BroadcastFold
                .absentColumnLeafLevel(CheckExpressionParser.parse("[\"a\", \"b\"]"), ctx()));
        assertEquals(BroadcastFold.AbsentLeafLevel.ROW, BroadcastFold.absentColumnLeafLevel(
                new Expr.Lit(Expr.LitKind.LIST, List.of(LIT_A, col("AETERM"))), ctx()));
        assertEquals(BroadcastFold.AbsentLeafLevel.DATASET_WITH_ABSENT,
                BroadcastFold.absentColumnLeafLevel(
                        new Expr.Lit(Expr.LitKind.LIST, List.of(LIT_A, col("AEXX"))), ctx()));
        assertEquals(BroadcastFold.AbsentLeafLevel.ROW, BroadcastFold
                .absentColumnLeafLevel(new Expr.Lit(Expr.LitKind.LIST, List.of("raw")), ctx()),
                "a synthetic list of a non-expression is declined");
        assertEquals(BroadcastFold.AbsentLeafLevel.ROW,
                BroadcastFold.absentColumnLeafLevel(new Expr.Lit(Expr.LitKind.LIST, "raw"), ctx()),
                "a synthetic LIST literal whose value is no list is declined (Pack CJ-2 W5)");
        assertEquals(BroadcastFold.AbsentLeafLevel.ROW,
                BroadcastFold.absentColumnLeafLevel(call("value"), ctx()));
        assertEquals(BroadcastFold.AbsentLeafLevel.ROW,
                BroadcastFold.absentColumnLeafLevel(call("varname"), ctx()));
        assertEquals(BroadcastFold.AbsentLeafLevel.DATASET,
                BroadcastFold.absentColumnLeafLevel(call("today"), ctx()),
                "a nullary call that is no cursor reads nothing");
    }

    // ------------------------------------------------------------------ CJ-2 W6


    /**
     * A {@code $}-reference's leaf level is its RUNTIME value's (Pack CJ-2 W6, the LOGIC rows of
     * {@code refLevel}): a text, a number and a boolean scalar are each a dataset fact; a per-row
     * binding and a per-variable one read per row, whatever they would resolve to.
     */
    @Test
    void aDollarReferenceIsADatasetFactOnlyAsARuntimeScalar()
    {
        // a per-variable binding over the cursor word a per-variable context supplies
        // (variable_label, which no context supplies, is a load error since NV11)
        BindingValue perVariable = new BindingValue(new CompiledBinding("$v",
                CheckExpressionParser.parse("variable_name"), List.of(), Domain.VARIABLE));
        EvaluationContext c = ctx(
                Map.of("$s", "x", "$n", 3L, "$b", true, "$g", perRowBinding(), "$v", perVariable));
        for (String scalar : List.of("$s", "$n", "$b"))
        {
            assertEquals(BroadcastFold.AbsentLeafLevel.DATASET, BroadcastFold.absentColumnLeafLevel(
                    new Expr.Ref(scalar, OperandKind.OPERATION_REF), c), scalar);
        }
        assertEquals(BroadcastFold.AbsentLeafLevel.ROW, BroadcastFold
                .absentColumnLeafLevel(new Expr.Ref("$g", OperandKind.OPERATION_REF), c));
        assertEquals(BroadcastFold.AbsentLeafLevel.ROW, BroadcastFold
                .absentColumnLeafLevel(new Expr.Ref("$v", OperandKind.OPERATION_REF), c));
    }


    /**
     * A dataset-level VALUE function read from its descriptor (Pack CJ-2 W6, the LOGIC / NULL rows
     * of {@code isRowIndependentOperation}): an aggregate over dataset facts — positional and
     * keyword — is a dataset fact, one reading a column in either position is not; an ungrouped
     * {@code read_value} under {@code domain=} is one value for the run, without {@code domain=} or
     * with {@code group=} it is per row; a predicate, a per-row VALUE function and an unknown name
     * are never.
     */
    @Test
    void aDescriptorReadValueFunctionIsADatasetFactOnlyOverDatasetFacts()
    {
        Expr.Lit label = new Expr.Lit(Expr.LitKind.STRING, "label");
        Expr.Lit adsl = new Expr.Lit(Expr.LitKind.STRING, "ADSL");
        assertTrue(BroadcastFold.isDatasetFactOperand(new Expr.Call(
                "cross_dataset_variable_metadata", List.of(label), Map.of("domain", adsl))));
        assertFalse(
                BroadcastFold.isDatasetFactOperand(new Expr.Call("cross_dataset_variable_metadata",
                        List.of(label), Map.of("domain", col("RDOMAIN")))),
                "a keyword reading a column");
        assertFalse(
                BroadcastFold.isDatasetFactOperand(new Expr.Call("cross_dataset_variable_metadata",
                        List.of(col("AETERM")), Map.of("domain", adsl))),
                "a positional reading a column");
        assertTrue(BroadcastFold.isDatasetFactOperand(
                new Expr.Call("read_value", List.of(col("AGE")), Map.of("domain", adsl))));
        assertFalse(BroadcastFold
                .isDatasetFactOperand(new Expr.Call("read_value", List.of(col("AGE")), Map.of())));
        assertFalse(BroadcastFold.isDatasetFactOperand(new Expr.Call("read_value",
                List.of(col("AGE")), Map.of("domain", adsl, "group", col("USUBJID")))));
        assertFalse(BroadcastFold.isDatasetFactOperand(call("is_numeric", LIT_A)), "a predicate");
        assertFalse(BroadcastFold.isDatasetFactOperand(call("no_such_function", LIT_A)));
    }
}
