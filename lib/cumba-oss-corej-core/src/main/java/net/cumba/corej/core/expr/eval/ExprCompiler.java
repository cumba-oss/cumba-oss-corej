package net.cumba.corej.core.expr.eval;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.cumba.cdisc.metadata.store.standards.LibraryTemplates;
import net.cumba.corej.core.exec.AdamStructureContext;
import net.cumba.corej.core.exec.ArithmeticSemantics;
import net.cumba.corej.core.exec.BindingValue;
import net.cumba.corej.core.exec.DatasetIdentity;
import net.cumba.corej.core.exec.DatasetResolver;
import net.cumba.corej.core.exec.DefineStandardReference;
import net.cumba.corej.core.exec.EvaluationContext;
import net.cumba.corej.core.exec.ExpressionResultCache;
import net.cumba.corej.core.exec.GroupReadTable;
import net.cumba.corej.core.exec.GroupSemantics;
import net.cumba.corej.core.exec.JoinLookup;
import net.cumba.corej.core.exec.MetadataProvider;
import net.cumba.corej.core.exec.OperandSubstitutor;
import net.cumba.corej.core.exec.OperatorRegistry;
import net.cumba.corej.core.exec.ScalarSemantics;
import net.cumba.corej.core.exec.VariableMetadataResult;
import net.cumba.corej.core.expr.ExpressionException;
import net.cumba.corej.core.expr.ExpressionPrinter;
import net.cumba.corej.core.expr.OperandKind;
import net.cumba.corej.core.expr.RuleDefinitionException;
import net.cumba.corej.core.expr.ast.Expr;
import net.cumba.corej.core.metadata.CdiscDomainResolver;
import net.cumba.corej.core.metadata.DefineMetadataListCodec;
import net.cumba.corej.core.metadata.VlmResolver;
import net.cumba.corej.core.model.NextRecordRelation;
import net.cumba.datatable.ColumnContent;
import net.cumba.datatable.ColumnContentScan;
import net.cumba.datatable.DataTableColumnMeta;
import net.cumba.datatable.DataTableMeta;
import net.cumba.datatable.IDataTable;
import net.cumba.datatable.IDataTableColumn;
import net.cumba.datatable.ValueLevelCell;
import net.cumba.datatable.ValueLevelReader;
import net.cumba.datatable.values.DataValueDouble;
import net.cumba.datatable.values.DataValueSupport;
import net.cumba.datatable.values.DataValueType;
import net.cumba.datatable.values.GroupKeyPolicy;
import net.cumba.datatable.values.IDataValue;
import net.cumba.datatable.values.MissingValue;
import org.jspecify.annotations.Nullable;

/**
 * Compiles a boolean {@link Expr} into an executable {@link ExprProgram} of closures. Historically
 * it mirrored the structural dispatch of the retired {@code ExprLowering} (so the native backend
 * reproduced the lowerable subset bit-for-bit); it emits
 * {@link Primitives}/{@link FunctionRegistry} calls.
 *
 * <p>
 * Operand kinds are resolved against the live table at evaluation time (via the {@link EvalRun}'s
 * {@link EvaluationContext}); the heavy structure — operator dispatch, compiled regex
 * {@link Pattern}s, bound {@link EvalFunction}s, folded literals, comparison families — is built
 * once here. Constructs the native backend does not implement (unqualified-cross-dataset names,
 * grouped-set membership, unknown functions, …) raise an {@link ExpressionException} at compile
 * time; the rule is then reported as having no native expression form
 * ({@code RulePackageLoader.installCompiledLevels}). There is no other evaluator to fall back to.
 * </p>
 */
public final class ExprCompiler
{

    /**
     * A compiled value operand: yields a {@link Vector} — whose every row is a real value or a
     * {@code MissingValue}, never {@code null} ({@code NF §1}, enforced:
     * {@code PLAN-feature-null-free-value-channel-target}).
     *
     * <p>
     * ⭐ It never answers "no vector" either ({@code NV11}, owner 2026-11-02: <i>an operand that
     * does not exist is a LOAD ERROR, never an answer that depends on its position</i>). The three
     * shapes that used to answer no vector are gone:
     * </p>
     * <ul>
     * <li>class (i), a {@code $}-name that is not a key of the context: the loader refuses it on
     * every surface that can name one (Check, Precondition and Bindings through
     * {@code RulePackageLoader.validateOperationReferences}, a {@code Match_Datasets} Filter
     * through stage A's armed {@code FILTER_LEFT_REFERENCE}); a context that still lacks the key
     * ERRORs the rule naming it ({@link #noOperand}). A {@code $} that IS a key with no value is
     * the computed missing (guard-residual D4);</li>
     * <li>class (ii), a name-position word that is no column, no qualifier and not a foldable
     * column reference (EC-43): a built-in no context supplies is refused when the plan is built
     * ({@link #refuseUnsuppliedBuiltin} — a load error); a context-supplied built-in read where no
     * context supplies it, and a mixed-case column word that matches nothing (undecidable
     * statically: {@code getColumnIndex} matches case-insensitively) ERROR the rule;</li>
     * <li>class (iii), a per-call flag over an empty dataset: {@link #datasetLevelFlagPlan} answers
     * the reader's absent-flag default as a real value vector.</li>
     * </ul>
     * <p>
     * So an operator never meets an absent operand, and an operand answers alike in either position
     * ({@link #valueRefPlan} is the one reference plan). A real column name absent from the dataset
     * is no absent operand: it is the absent-column constant of its type (D34 #3/#4). The
     * {@code List<Vector>} argument list a registry function receives holds a {@code null} entry
     * for an ABSENT optional parameter — documented plumbing (the slot was not written), never a
     * value.
     * </p>
     */
    @FunctionalInterface
    interface ValuePlan
    {

        Vector eval(EvalRun run);
    }


    /**
     * The evaluated answer of a registered BOOLEAN predicate call ({@code
     * PLAN-elementwise-boolean-predicates} §3.4 / P7, runbook W1a EB2): a {@link BitSet} over the
     * run (the scalar kernel's verdict), a {@link BoolListVector} (an element-wise predicate over a
     * list) — never {@code null}: an operand that does not exist is the rule's error (NV11). Read
     * by the Check's registry tail (a {@code BitSet} is the condition, a list the P4 rule ERROR),
     * by the quantifiers' element arm (either shape is folded) and by a predicate binding (decided
     * per evaluation).
     */
    interface AnswerPlan
    {

        Object eval(EvalRun run);
    }

    private static final System.Logger LOGGER = System.getLogger(ExprCompiler.class.getName());

    /**
     * Comparison-mode tag markers that select an operator family (not value transforms). ⚠ Phase 3b
     * of {@code PLAN-typed-expression-engine} moved {@code date} out of here into
     * {@link #CONVERSIONS} (SPEC §1.2/§5.1 — {@code date()} is a conversion, D20), which R10's note
     * here used to forbid: R10's objection — a partial date's determinacy cannot be carried as one
     * double — is answered by the conversion compiling to an <b>interpretive</b> identity (the date
     * value's carrier IS the ISO string; see the conversion branch in {@code operandPlan}) rather
     * than to a numeric parse. {@code date_part}/{@code time_part} remain erased mode tags
     * <b>deliberately until the phase-3c corpus rewrite</b>: D98b(ii) — their comparison lowers to
     * {@link Primitives#datePartComparison}, which reads the FULL operands (UTC-normalised part
     * equality / SAS arithmetic / unconditional mixed-pair FIRE), so a real part-extracting
     * function cannot replace the tag without moving shipped verdicts.
     */
    private static final Set<String> TAGS = Set.of("date_part", "time_part");

    /**
     * Value <b>conversions</b> (R10, extended by phase 3b): unlike a mode tag, a conversion is a
     * property of the value — it means the same thing wherever it is written, and it compiles to a
     * real value plan instead of being erased. {@code num} publishes a numeric parse
     * ({@link Primitives#numConversion}); {@code date} and {@code time} (SPEC §1.2 — {@code time}
     * is new, Review 0's E1) are <b>interpretive</b>: the temporal value's carrier is the ISO
     * string verbatim, D25's UTC normalisation being applied by every consumer (the operators'
     * cores, the hull bounds), so the erased-tag spelling and the conversion spelling are
     * verdict-identical by construction. For routing purposes ({@link #family}, the affix-NEQ
     * branch, {@code numTag}) a conversion still reads as its marker name via {@code markerOf}, so
     * every expression that compiled before routes identically.
     */
    private static final Set<String> CONVERSIONS = Set.of("num", "date", "time", "duration");

    /**
     * The hull operand of the {@code duration} family ({@code PLAN-engine-gap-dur-order} §5 Q4,
     * runbook W1b DO; coordinator D6): {@code duration_between(start, end)} answers a duration
     * hull, so a comparison on it routes into the family exactly as a {@code duration(…)} marker
     * routes it — read by {@link #markerOf}, never unwrapped by {@link #untag}. It is a registered
     * VALUE function (its descriptor is in {@code BuiltinFunctions}), not a marker of
     * {@link #comparisonMarkers()}.
     */
    private static final String DURATION_BETWEEN = "duration_between";

    /** The {@code duration(…)} marker's name — the routing key of the duration family. */
    private static final String DURATION = "duration";

    /**
     * The guard on a walk through markers and {@code $} bindings ({@link #isDurationCarrier}): a
     * forward or cyclic binding is a stage-A load error, so a loadable rule never comes near it.
     */
    private static final int BINDING_CHAIN_LIMIT = 64;

    /**
     * The complete compiler-structural comparison-marker vocabulary: {@link #TAGS} (erased mode
     * tags) ∪ {@link #CONVERSIONS} (value conversions) — the names the binary-comparison handling
     * reads to select an operator FAMILY ({@link #family}, the {@code numTag} flag). The two tags
     * have no {@code FunctionRegistry} entry, which is why this roster exists.
     *
     * <p>
     * ⭐ {@code PLAN-dynamic-column-functions} §2.1 (owner Q10, 2026-09-30): {@code num},
     * {@code date} and {@code time} are now ALSO registered functions (descriptors in
     * {@code BuiltinFunctions}), and they stay listed here because they still select a comparison
     * family. {@code str} LEFT this roster: it was the type-insensitive equality marker
     * ({@code STR_MARKER} → {@code compileTypeInsensitiveEquality}); it is now an ordinary
     * registered conversion, {@code str(A) == str(B)} is plain string equality of two converted
     * values, proven identical to the retired marker on its rendering matrix
     * ({@code DynamicColumnFunctionsTest.strEqualityAnswersAsTheRetiredMarkerOnTheMatrix}), and it
     * selects no family.
     * </p>
     *
     * <p>
     * ⛔ <b>Why this is public.</b> {@code ExpressionCheckSpecCensus} in the rules repository
     * transcribes this roster into the expression-check specification, and until 2026-09-17 it
     * transcribed it <b>by hand</b>, with a javadoc telling the reader that "a new marker must be
     * added to this set and to the specification together". It was not: {@code time} joined
     * {@link #CONVERSIONS} in phase 3b and never reached the roster, so the census emitted five
     * markers where the compiler has six — and {@code ExpressionCheckSpecDriftTest} was green over
     * it the whole time, because it compares the document against the generator and the generator
     * against nothing. A derived roster cannot drift; a transcribed one only appears not to.
     * </p>
     *
     * @return the marker names, sorted, immutable
     */
    public static SortedSet<String> comparisonMarkers()
    {
        SortedSet<String> all = new TreeSet<>(TAGS);
        all.addAll(CONVERSIONS);
        return Collections.unmodifiableSortedSet(all);
    }

    /**
     * <b>Fix #370</b> tier 3 — the {@code [domain name]} placeholder in the Library's
     * {@code SUPPQUAL} label template, matched <b>case-insensitively</b> and tolerating internal
     * whitespace.
     *
     * <p>
     * ⚠⚠ Case-insensitive is not defensiveness, it is measured necessity. Across the whole metadata
     * cache (34 product keys, 507 dataset + data-structure labels) exactly <b>seven</b> labels
     * contain a bracket, in <b>two</b> spellings: {@code "Supplemental Qualifiers for
     * [domain name]"} (4 products) and {@code "Supplemental Qualifiers [DOMAIN NAME]"} (3,
     * including {@code sdtmig 3-1-2}). A case-sensitive literal {@code replace} would ship working
     * on 4 products and <b>silently inert</b> on the other 3.
     * </p>
     */
    private static final Pattern DOMAIN_NAME_PLACEHOLDER = Pattern
            .compile("\\[\\s*domain\\s*name\\s*\\]", Pattern.CASE_INSENSITIVE);

    /**
     * Any bracketed token — the drift detector for {@link #DOMAIN_NAME_PLACEHOLDER}. A precise
     * pattern buys precision and costs drift-tolerance: were CDISC to reword the placeholder to,
     * say, {@code [parent domain]}, the substitution would silently stop applying and
     * {@code ds_label("LIBRARY")} would start returning a raw template as if it were a label. A
     * label carrying a bracket the placeholder did NOT match is the one observable signal that tier
     * 3 has gone inert, so it is logged.
     */
    private static final Pattern BRACKETED_TOKEN = Pattern.compile("\\[[^\\]]*\\]");

    /**
     * A decimal number as Define-XML's {@code float} data type spells it: Define-XML's
     * {@code DataType} is ODM's, and ODM 1.3.2 §2.13 defines {@code float} as XML Schema's
     * {@code xs:decimal} (Define-XML 2.0 §4.2.1, 2.1 §4.3.1: "the set of all the decimal numbers").
     * An optional sign, digits with at most one point ({@code 5.} and {@code .5} included); no
     * exponent, ASCII digits only (no {@code UNICODE_CHARACTER_CLASS}), no blanks, no type suffix,
     * no hexadecimal, no {@code NaN} / {@code Infinity}. {@link #vlmTypeConforms}'s {@code float}
     * arm.
     */
    private static final Pattern DECIMAL_NUMBER = Pattern.compile("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)");

    /**
     * A whole number as Define-XML's {@code integer} data type spells it (2.1 §4.3.1: <i>discrete
     * whole values (non-fractional)</i>): an optional sign and ASCII digits, nothing else.
     * {@link #vlmTypeConforms}'s {@code integer} arm, and the values {@link #vlmValueLength}
     * measures under {@code integer} (G-605: the two answer from one predicate, so they cannot
     * drift).
     */
    private static final Pattern INTEGER_NUMBER = Pattern.compile("[+-]?\\d+");

    /**
     * The shape of a complete date as Define-XML's {@code date} data type spells it (2.1 §4.3.1,
     * the date row: <i>complete (YYYY-MM-DD) dates</i>), ASCII digits only. The shape alone is not
     * the date: {@link #isCalendarDate} then requires a real calendar day ({@code 2020-13-45} and
     * {@code 2020-02-30} are no dates). {@link #vlmTypeConforms}'s {@code date} arm.
     */
    private static final Pattern VLM_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    /**
     * The shape {@link #vlmTypeConforms}'s {@code datetime} arm accepts: a complete date, a
     * {@code T}, hours and minutes, optional seconds, then anything (a fraction, a zone). Its date
     * part must be a real calendar day too ({@link #isCalendarDate}); the time part is shape only.
     */
    private static final Pattern VLM_DATETIME = Pattern
            .compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}(:\\d{2})?.*");

    /** Days per month of a common year, January first ({@link #isCalendarDate}). */
    private static final int[] DAYS_IN_MONTH =
    {
            31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31
    };

    /**
     * Labels already reported by {@link #substitutePlaceholder}. These are <b>per-dataset</b>
     * reads, so an unguarded warning would flood the log with one line per dataset per rule;
     * de-duplicating on the literal label collapses that to one line per distinct wording, which is
     * what the signal actually is.
     */
    private static final Set<String> WARNED_TEMPLATE_LABELS = ConcurrentHashMap.newKeySet();

    /**
     * EC-43: the all-missing vector an absent column folds to. Broadcast, type
     * {@link DataValueType#MISSING}, one cached cell for every row — so the fold costs nothing per
     * row. Hoisted to a constant because the fold sits inside a per-evaluation closure.
     */
    private static final ConstVector ALL_MISSING = ConstVector.computedMissing();

    /** The empty membership right-hand side: an absent / unresolvable set contains nothing. */
    private static final Primitives.MemberSet EMPTY_MEMBERS = Primitives.MemberSet
            .ofStrings(Set.of());

    /**
     * EC-43 test hook: when {@code false}, {@link #valueRefPlan}'s absent fold (the D76
     * type-derived default) is bypassed, so an absent column is no operand at all — since NV11 the
     * rule's error ({@link #noOperand}) instead of the type's constant.
     *
     * <p>
     * This exists so the exclusion set stays <b>derivable</b> after the fix ships. The fork derives
     * its own set by monkeypatching {@code _absent_target_as_missing} off and re-classifying; Java
     * needs the same affordance, or {@code AbsentColumnContractTest} degrades into a frozen
     * hand-list — exactly what the design avoids. Package-private and flipped only by that test.
     * </p>
     */
    // Deliberate package-private test seam: AbsentColumnContractTest flips it; nothing else writes.
    @SuppressWarnings("PMD.MutableStaticState")
    static boolean absentFoldEnabled = true;

    /**
     * Phase 7 (D119h): the message fragment of the descriptor↔dispatch drift sentinel —
     * {@link #compileBoolCall}'s registry tail throws it when a call binds cleanly against a
     * {@code fn == null} BOOLEAN descriptor that <b>no cascade arm dispatched</b>. Reaching it
     * means either a descriptor was declared in
     * {@code net.cumba.corej.core.expr.eval.spi.CompilerDispatchedCalls} without a compiled plan
     * (the drift {@code CompilerDispatchDriftGateTest} exists to catch), or a form is only
     * spellable under {@code not} ({@code compileNot}'s Q1 arms). Package-private so the gate can
     * distinguish "dispatched, then declined a bad shape" (any other message) from "never
     * dispatched at all".
     *
     * <p>
     * The retired {@code HARDCODED_BOOLEAN_CALLS} name set used to mirror the cascade by hand
     * ("must mirror compileBoolCall"); the mirror is gone — {@code CompilerDispatchedCalls}
     * declares the names, the registry serves them ({@link #isBooleanCall}), the pre-cascade guard
     * in {@link #compileBoolCall} makes an <em>undeclared</em> cascade arm unreachable by
     * construction, and this sentinel plus the drift gate close the opposite direction. The
     * expression-syntax documentation gate ({@code ExpressionCheckSpecDriftTest} in
     * {@code corej-rules}) reads {@code CompilerDispatchedCalls.booleanCallNames()} now.
     * </p>
     */
    static final String DISPATCH_DRIFT_SENTINEL = "is declared as a compiler-dispatched boolean"
            + " call but no dispatch arm compiled it";

    private ExprCompiler()
    {
    }


    /** Compiles a boolean {@code Expr} to an executable program. */
    public static ExprProgram compile(Expr expr)
    {
        return new ExprProgram(compileBool(expr));
    }


    /**
     * ⭐ Wave 0 ({@code PLAN-binding-expressions} §2): compiles a <b>compiled binding</b>'s
     * expression — any well-typed expression, not only an operation call — on exactly the path the
     * {@code Check} compiles on. A condition compiles through {@link #compileBool} and yields its
     * per-row verdict as Booleans; anything else is a value in <b>value position</b>
     * ({@link #valuePlan}, never {@code null}). Cached per {@code Expr} by
     * {@link NativeExprEvaluator#bindingProgram}.
     *
     * @param e
     *            the binding expression
     * @return the compiled binding plan
     * @throws ExpressionException
     *             for a construct the native backend does not implement — a load error on the
     *             binding
     */
    public static BindingProgram compileBinding(Expr e)
    {
        if (e instanceof Expr.Call c && isElementwisePredicate(c) && !isScalarPredicateCall(c))
        {
            // PLAN-elementwise-boolean-predicates P7 (runbook W1a EB2): `$b: is_valid_date($l)`
            // cannot be a condition OR a list at compile time without carrying one rule's answer
            // into another through the structural cache — the arm evaluates the argument vectors
            // and decides: a scalar is exactly today's condition result, a list a BoolListVector
            return BindingProgram.predicate(predicateAnswerPlan(c));
        }
        if (isConditionExpr(e))
        {
            return BindingProgram.condition(compileBool(e));
        }
        if (e instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST)
        {
            // A list literal is a dataset-level LIST binding (option 2 of §3.1: one list in a
            // ConstVector). It is never a scalar operand in the Check, so valuePlan refuses it;
            // as a binding it is the plain way to name a list.
            ConstVector list = ConstVector.of(listLiteralValues(lit));
            return BindingProgram.value(_ -> list);
        }
        if (e instanceof Expr.Ref ref && ref.kind() == OperandKind.OPERATION_REF)
        {
            // W4 fold (R5 P2-L1): an alias ($c: $b) holds what $b holds — a predicate's
            // BoolListVector included — so it is read unguarded; the EB4 guard judges the alias
            // where IT is read (boolListRefused), and a quantifier reads it as it reads $b
            return BindingProgram.value(valueRefPlan(ref.name()));
        }
        return BindingProgram.value(valuePlan(e));
    }


    /**
     * The members of a list-literal binding: plain string / number / boolean literals only. A
     * nested list, a regex, a column reference or a call ({@code upper("x")}, {@code date("…")})
     * has no dataset-level value to fold into the list — a load error on the binding, never a
     * member rendered as its source text.
     *
     * <p>
     * ⭐ Review round 1, M2: a list-literal binding behaves <b>exactly</b> like the same list
     * written inline. A member is carried as the text the inline literal's member set is built from
     * ({@link #literalText} — a number in its canonical plain form, {@code 1} never {@code "1.0"}),
     * so an operation reading the list ({@code minus}) and the report render it as authored; a list
     * mixing numeric and string members is the inline list's load error
     * ({@link #numericMemberSet}); and membership against the binding is compiled as membership
     * against the literal itself ({@link #compileMembership}), column-type gates included.
     * </p>
     */
    private static List<Object> listLiteralValues(Expr.Lit lit)
    {
        if (NameListBinding.isNameList(lit))
        {
            // ⭐ PLAN-elementwise-list-functions D1-A (runbook W1a E2): a list of bare column
            // references is the NAME-LIST binding — its value is the names as text, exactly what
            // the string list ["STUDYID", "USUBJID"] holds, so the splicing readers (GroupSplice)
            // read it unchanged; where it may be read is stage A's / the loader's judgement
            // (NameListBinding), never the compiler's.
            return List.copyOf(NameListBinding.names(lit));
        }
        @SuppressWarnings("unchecked")
        List<Expr> items = (List<Expr>) lit.value();
        List<Object> values = new ArrayList<>(items.size());
        for (Expr item : items)
        {
            if (NameListBinding.isColumnName(item))
            {
                // review r3 L2: the bound mixed list names the quoted spelling, as the inline
                // membership list does
                throw unsupported("a list binding holds either plain literals or column names,"
                        + " not both: " + ExpressionPrinter.print(lit)
                        + BareWordAdvice.listAdvice(lit, false));
            }
            if (!(item instanceof Expr.Lit member) || member.kind() == Expr.LitKind.LIST
                    || member.kind() == Expr.LitKind.REGEX)
            {
                throw unsupported("a list binding holds plain literals only, not " + item);
            }
            values.add(literalText(member));
        }
        numericMemberSet(lit);
        return List.copyOf(values);
    }


    /**
     * The condition bits of a {@code $}-binding read in condition position (G3): the binding's
     * hand-over vector ({@link #valueRefPlan}; a dataset-level condition is broadcast, a per-row
     * one its bits), {@code TRUE} sets the row, {@code FALSE} or a missing value clears it (D37: a
     * missing boolean in a logical context is {@code false}; unreachable for a condition-shaped
     * binding, whose comparisons are total — D34 #5). A list-valued predicate binding is the EB4
     * hint ({@link #boolListRefused}). A value of any other type cannot reach here through the load
     * gates; it is the rule's ERROR, never a silent verdict.
     */
    private static ExprProgram.BoolPlan boundConditionPlan(String name)
    {
        ValuePlan values = boolListRefused(valueRefPlan(name), name);
        return run ->
        {
            // valueRefPlan never answers null (an absent $x is ConstVector.computedMissing()), and
            // boolListRefused passes its vector through (CJ-2 C39)
            Vector v = Objects.requireNonNull(values.eval(run), "a value reference has a vector");
            BitSet bits = new BitSet();
            for (int r = 0; r < run.rowCount(); r++)
            {
                TypedValue row = v.value(r);
                if (row.missing() != null)
                {
                    continue; // a missing answer holds no condition (D36)
                }
                Object cell = row.present();
                if (Boolean.TRUE.equals(cell))
                {
                    bits.set(r);
                }
                else if (!(cell instanceof Boolean) && !(cell instanceof MissingValue))
                {
                    throw new ExpressionException(
                            "the binding " + name + " is read as a boolean condition but holds "
                                    + cell.getClass().getSimpleName() + " at row " + (r + 1));
                }
            }
            return bits;
        };
    }


    /**
     * The refusal of a {@code $}-binding in condition position whose expression is not a condition
     * (G3, BF-C3) — the inline refusal's own sentence for the shape it holds, so both spellings
     * read alike: a column or any other bare reference "bare reference '$v' is not a boolean
     * condition" (the inline {@code not DTHFL}), a literal "a literal is not a boolean condition"
     * (the inline {@code not true}), a value expression names what the binding holds. Filed by
     * stage A ({@code PARAMETER_TYPE}) and by the loader's seam for the trees stage A does not
     * walk.
     *
     * @param name
     *            the binding
     * @param held
     *            its expression, followed through aliases
     * @return the message
     */
    public static String conditionBindingRefusal(String name, Expr held)
    {
        if (held instanceof Expr.Lit)
        {
            return "a literal is not a boolean condition (the binding " + name + ")";
        }
        if (held instanceof Expr.Ref)
        {
            return "bare reference '" + name + "' is not a boolean condition";
        }
        return "the binding " + name + " is not a boolean condition: it holds the value "
                + ExpressionPrinter.print(held);
    }


    /**
     * Whether {@code e} is a condition — the shapes {@link #compileBool} compiles: a logical
     * connective, a comparison / membership / regex match, the join-match flag, or a boolean call
     * (a registered BOOLEAN function, compiler-dispatched ones included, or an admitted boolean
     * inline operation — {@link #isBooleanCall}). Arithmetic, literals, references and value calls
     * are values.
     *
     * @param e
     *            the expression
     * @return whether it is a condition
     */
    public static boolean isConditionExpr(Expr e)
    {
        return switch (e)
        {
        case Expr.And _ -> true;
        case Expr.Or _ -> true;
        case Expr.Not _ -> true;
        case Expr.Binary b -> !isValueBinary(b.op());
        case Expr.Ref r -> r.kind() == OperandKind.MATCHED_FLAG;
        case Expr.Call c -> isBooleanCall(c);
        case Expr.Lit _ -> false;
        };
    }

    // ---------------------------------------------------------------------
    // Boolean nodes
    // ---------------------------------------------------------------------


    private static ExprProgram.BoolPlan compileBool(Expr e)
    {
        return compileBool(e, false);
    }


    /**
     * Compiles a boolean {@code Expr}, wrapping the result in the per-dataset cache decorator when
     * {@code e} is the <b>maximal</b> pure subtree on its path — pure and not nested inside an
     * already-pure (hence already-wrapped) ancestor (coarse, boolean-only v1; §3.5 / §3.6 of
     * {@code plans/done/PLAN-dataset-expression-cache.md}). {@code parentPure} carries the "an
     * ancestor will wrap me" signal down the boolean tree so only the topmost pure node is keyed.
     */
    private static ExprProgram.BoolPlan compileBool(Expr e, boolean parentPure)
    {
        boolean pure = DatasetExpressionCache.isPure(e);
        ExprProgram.BoolPlan plan = switch (e)
        {
        case Expr.And a -> compileAnd(a, pure);
        case Expr.Or o -> compileOr(o, pure);
        case Expr.Not n -> compileNot(n, pure);
        case Expr.Binary b -> compileBinary(b);
        case Expr.Call c -> compileBoolCall(c);
        case Expr.Ref r ->
        {
            // The join-match flag (spec §3.3, D88) is the ONE bare reference that is a boolean
            // condition: `not AE._matched_` reads directly, no comparison (D88b).
            if (r.kind() == OperandKind.MATCHED_FLAG)
            {
                yield matchedFlagPlan(r.name());
            }
            if (r.kind() == OperandKind.OPERATION_REF)
            {
                // PLAN-binding-substitutability-e6-gaps G3 (BF-C3; BF-Q1 (a), BF-Q3 (a)): a
                // $-binding in condition position is a condition iff its expression is one —
                // judged at LOAD by stage A and the loader's seam (conditionBindingRefusal),
                // which this structural arm cannot see; it reads the admitted binding's value
                yield boundConditionPlan(r.name());
            }
            throw unsupported("bare reference '" + r.name() + "' is not a boolean condition");
        }
        case Expr.Lit _ -> throw unsupported("a literal is not a boolean condition");
        };
        return pure && !parentPure ? cachedBool(e, plan) : plan;
    }


    /**
     * Wraps a compiled pure boolean plan so its violation {@link BitSet} is computed once per
     * {@code (table-instance, canonical-expression, domain-prefix)} and reused across the dataset's
     * rules. The §3.6 gate ({@link DatasetExpressionCache#cacheableAt}) is applied at eval time — a
     * non-cacheable context (joins present, a metadata rule type, a non-local / variable-shadowed
     * ref) or a {@code null} cache falls straight through to {@code inner}, so behaviour is
     * identical to the uncached path. The stored result is <b>cloned on read</b>: the engine
     * mutates a child's {@link BitSet} in place ({@link #invert}), so a shared cache entry must
     * never be handed out directly.
     */
    private static ExprProgram.BoolPlan cachedBool(Expr e, ExprProgram.BoolPlan inner)
    {
        String canon = ExpressionPrinter.print(e);
        boolean merged = DatasetExpressionCache.readsMerged(e);
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            // Phase 6 (typed-expression plan, D8/D92e) — the binding-hoist memo: armed by
            // RuleRunner around a variable-cursor binding loop, where the cross-rule cache below
            // must decline (cacheableAt allows only the {ROW} domain). A pure subtree reads no
            // cursor, and within ONE execution every per-binding context shares the same table,
            // joins, prefix and $-objects, so the first binding's result serves them all. The
            // range is part of the key; the stored BitSet is cloned on read for the same
            // in-place-mutation reason as below.
            ExpressionResultCache hoist = ctx.getBindingHoist();
            if (hoist != null)
            {
                Object hoisted = hoist.computeIfAbsent(
                        DatasetExpressionCache.keyOf(ctx.getTable(),
                                canon + "@" + run.from() + ":" + run.to(), ctx.getDomainPrefix()),
                        () -> inner.eval(run));
                if (!(hoisted instanceof BitSet bits))
                {
                    throw new IllegalStateException(
                            "hoisted boolean plan yielded a non-BitSet: " + canon);
                }
                return (BitSet) bits.clone();
            }
            ExpressionResultCache cache = ctx.getExprCache();
            if (cache == null || !fullRange(run) || !DatasetExpressionCache.cacheableAt(e, ctx))
            {
                return inner.eval(run);
            }
            Object stored = cache.computeIfAbsent(DatasetExpressionCache.keyAt(merged, ctx, canon),
                    () -> inner.eval(run));
            if (!(stored instanceof BitSet bits))
            {
                // Invariant: a BoolPlan always yields a non-null BitSet, so computeIfAbsent always
                // stores one. Fail loud rather than silently re-evaluate if that ever changes.
                throw new IllegalStateException(
                        "cached boolean plan yielded a non-BitSet: " + canon);
            }
            return (BitSet) bits.clone();
        };
    }


    /**
     * The join-match flag {@code <DATASET>._matched_} as a boolean condition (spec §3.3, D88 /
     * {@code PLAN-join-match-flag.md}): a {@link BitSet} with the bit set for every row that found
     * at least one partner in the named {@code Match_Datasets} join. The verdict is a by-product of
     * the join structure the runner already built — {@link JoinLookup#matchedRow} reads the cached
     * per-row join map (an O(1) array read), never a repeated per-row key lookup.
     *
     * <p>
     * ⛔ <b>A missing lookup fails LOUD, never as an empty set.</b> An empty {@code BitSet} here
     * means "no row matched", and under {@code not} that fires every row — exactly the
     * absent-dataset flood the flag exists to remove (the 2026-08 plan's Q1). An unresolvable
     * joined dataset is stage B's business (declared &#8658; the Requirements gate already SKIPPED;
     * suppressed &#8658; {@code AbsentDatasetSkip} already folded the reader; neither &#8658; the
     * armed {@code MATCHED_FLAG_UNRESOLVABLE} bind error) — so a {@code null} lookup reaching this
     * plan is an engine sequencing defect, reported as the rule's ERROR. The one exception is
     * ruled: under a forward RELREC entry ({@code PLAN-merged-evaluation-table} W5, P-14) a
     * qualifier no entry names is a related domain, and one no relationship reaches on this study
     * has no part — its flag ("this row carries a D record") is {@code false} on every row, the
     * not-supplied answer (P-1), never a flood: the flag guards a read of that domain, it is not
     * negated over an absent dataset. The same holds under a {@code Child} entry (T2 M3): a parent
     * domain no row of the primary points at on this study has no part, and its flag is
     * {@code false} on every row.
     * {@link net.cumba.corej.core.exec.MergedEvaluation.Built#relrecDeclared} and
     * {@link net.cumba.corej.core.exec.MergedEvaluation.Built#childDeclared} say which case this
     * is.
     * </p>
     */
    private static ExprProgram.BoolPlan matchedFlagPlan(String flagName)
    {
        String dataset = flagName.substring(0, flagName.indexOf('.'));
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            JoinLookup lookup = ctx.joins().get(dataset);
            int rc = run.rowCount();
            if (lookup == null)
            {
                net.cumba.corej.core.exec.MergedEvaluation.Built view = ctx.getMergedView();
                if (view != null && (view.relrecDeclared() || view.childDeclared()))
                {
                    // a related domain no relationship reaches (W5), a parent domain no row
                    // points at (T2 M3): not supplied
                    return new BitSet(rc);
                }
                throw new IllegalStateException("the join-match flag " + flagName + " has no "
                        + "built join for dataset " + dataset + " — stage B should have skipped "
                        + "or errored this (rule, dataset) before evaluation");
            }
            BitSet matched = new BitSet(rc);
            for (int row = 0; row < rc; row++)
            {
                if (lookup.matchedRow(ctx.getTable(), row))
                {
                    matched.set(row);
                }
            }
            return matched;
        };
    }


    private static ExprProgram.BoolPlan compileAnd(Expr.And a, boolean parentPure)
    {
        List<ExprProgram.BoolPlan> parts = new ArrayList<>(a.parts().size());
        for (Expr p : a.parts())
        {
            parts.add(compileBool(p, parentPure));
        }
        return run ->
        {
            int rc = run.rowCount();
            BitSet result = allSet(rc); // vacuous truth: empty And -> all rows
            for (ExprProgram.BoolPlan part : parts)
            {
                result.and(part.eval(run));
                // Candidate-mask short-circuit (E2): the running intersection can only shrink, so
                // once it is empty no later part can add a violation — skip the rest. Verdict-
                // identical except that a skipped part's ERROR is not raised (a whole part is
                // skipped, never given a partial row view, so group/aggregate operators that need
                // the full dataset are unaffected; a lazy binding read only by a skipped part is
                // never evaluated — and the key of a QK16 domain= grouped call it holds was
                // already decided before any row by GroupKeyPrepass (owner QK19 (b),
                // PLAN-structural-group-key-check), so skipping the part skips no group-key ERROR).
                if (result.isEmpty())
                {
                    break;
                }
            }
            return result;
        };
    }


    private static ExprProgram.BoolPlan compileOr(Expr.Or o, boolean parentPure)
    {
        List<ExprProgram.BoolPlan> parts = new ArrayList<>(o.parts().size());
        for (Expr p : o.parts())
        {
            parts.add(compileBool(p, parentPure));
        }
        return run ->
        {
            int rc = run.rowCount();
            BitSet result = new BitSet(rc);
            for (ExprProgram.BoolPlan part : parts)
            {
                result.or(part.eval(run));
                // Candidate-mask short-circuit (E2): the running union can only grow, so once every
                // row is already a violation no later part can change the result — skip the rest.
                // Verdict-identical and group-operator-safe (whole parts only, never a partial
                // view).
                if (result.nextClearBit(0) >= rc)
                {
                    break;
                }
            }
            return result;
        };
    }


    private static ExprProgram.BoolPlan compileNot(Expr.Not n, boolean parentPure)
    {
        // not equalsIgnoreCase(X, v) is the not_equal_to_case_insensitive surface, NOT a structural
        // negation, mapped straight to the negated case-insensitive equality (parent-plan
        // micro-decision (i) / Q1), as the retired ExprLowering.lowerNot did. CJ-2 C75 (measured):
        // on a both-blank row equalsIgnoreCase answers TRUE and its negation FALSE, so a flip would
        // agree there; the one row a [0,rowCount) flip would get wrong is an operand that resolves
        // to NO vector ($absent) — the native negative decides no row, a flip would fire every one.
        if (isCaseInsensitiveEqualityCall(n.inner()))
        {
            return compileCaseInsensitiveEquality((Expr.Call) n.inner(), true);
        }
        // Q1 negation pairs: the retired offline converter spelled the negative group operators as
        // not <positive>(…), and rules it converted still carry that spelling.
        // Map them straight to the negative group semantics — never a structural [0,rowCount) flip,
        // which would wrongly flag rows in no group (missing/invalid within-key, or the per-group
        // unflagged rows). The retired ExprLowering.lowerNot mapped them the same way (to the
        // negative operator-leaf).
        if (n.inner() instanceof Expr.Call call)
        {
            ExprProgram.BoolPlan negative = compileNegativeGroupOperator(call);
            if (negative != null)
            {
                // OD-6 (W3e): by real row on an expanded table, as compileBoolCall's arms.
                return RealRowAggregates.bool(call, negative);
            }
        }
        return invert(compileBool(n.inner(), parentPure));
    }


    /**
     * The Q1 negation pairs of {@link #compileNot}: the negative group semantics a converted
     * {@code not <positive>(…)} spells, or {@code null} for any other call.
     */
    private static ExprProgram.@Nullable BoolPlan compileNegativeGroupOperator(Expr.Call aCall)
    {
        if (net.cumba.corej.core.exec.DateOrderViolations.NAME.equals(aCall.name()))
        {
            // EL5: the reader binds the AUTHORED call itself (DateOrderViolations.spec, the one
            // ArgumentBinder) — the canonical form would move the keyword-only date= into a
            // positional slot, which the reader refuses (§6b: "positional ⇒ load error")
            return compileIsIncreasingByDate(aCall);
        }
        // Review fold (the H1 class): the negative plans read the same positional / keyword
        // operands as the dispatch arms — the same bound canonical form (canonicalCall).
        Expr.Call call = canonicalCall(aCall);
        if ("present_on_multiple_rows_within".equals(call.name()))
        {
            return compileMultipleRowsWithin(call, false);
        }
        if ("has_next_corresponding_record".equals(call.name()))
        {
            return compileNextCorrespondingRecord(call);
        }
        if ("is_sorted_by".equals(call.name()))
        {
            return compileTargetIsNotSortedBy(call);
        }
        // is_unique_set is the one positive group function that is NOT defined as
        // invert(<negative>) — compileUniqueSet(c, false) computes uniqueCandidates
        // independently of duplicates, so the double-inversion identity a structural flip
        // relies on holds only where the two actually partition the rows.
        //
        // ⚠ SINCE EC-53 / Fix #143 THIS BRANCH IS REDUNDANT, and the comment that used to
        // stand here was wrong about why it was not. It claimed the branch was still needed
        // because GroupSemantics.uniqueSetViolations returns an empty BitSet for both
        // polarities on an absent target. That was the pre-EC-53 behaviour: an absent target
        // is now dropped and the check regroups, so duplicates and uniqueCandidates partition
        // every row and the mapping computes exactly what a flip would. Nor does the ONE
        // surviving early-out rescue the claim: `rowCount <= 0` makes the flip a no-op
        // (flip(0, 0)) anyway. The `nameColName == null` early-out the older text also
        // invoked no longer exists at all — since the collapsed single-list grammar (Plan A,
        // 2026-08-23) uniqueSetViolations takes no name parameter, only a keyCols list, and
        // an absent or null member is dropped inside the key loop rather than short-circuited.
        //
        // It is kept anyway, deliberately: it costs nothing, it states the negative the
        // retired converter actually emitted instead of deriving it, it keeps this path
        // identical to what the retired ExprLowering's POSITIVE_TO_NEGATIVE mapping and the
        // legacy leaf did, and
        // uniqueSetViolations is a public method taking List<? extends @Nullable String> —
        // so the partition invariant this would otherwise depend on is a property of a
        // collaborator, not of a private contract. Removing it would trade a free branch for
        // a dependency on that invariant never regressing; a regression there reintroduces
        // the whole-table over-firing shape the is_unique_set rules (CDISC-CG0536,
        // CDISC-CG0562) are exposed to.
        if ("is_unique_set".equals(call.name()))
        {
            return compileUniqueSet(call, true);
        }
        // PLAN-engine-gap-per-record-list-membership (PRL-Q3 (a)): over a per-record source the
        // positive is NOT the complement of the negative — a record without a value-level list
        // decides neither — so `not contains_all(…)` maps to its own plan, never a flip
        if ("contains_all".equals(call.name()) && readsPerRecordSource(call))
        {
            return compileContainsAllPerRecord(call, true);
        }
        return null;
    }


    /**
     * Inverts a boolean plan over the run's row count. The four positive group functions (change
     * #1) — {@code is_unique_relationship}, {@code contains_all}, {@code shares_elements_with},
     * {@code is_ordered_subset_of} — are the logical complement of their existing negative operator
     * plans, so the {@code not <positive>(…)} the retired offline converter emitted (and converted
     * rules still carry) double-inverts back to the negative bit-for-bit, while a bare
     * {@code <positive>(…)} reads as the natural positive.
     */
    private static ExprProgram.BoolPlan invert(ExprProgram.BoolPlan inner)
    {
        return run ->
        {
            BitSet result = inner.eval(run);
            result.flip(0, run.rowCount());
            return result;
        };
    }


    private static boolean isCaseInsensitiveEqualityCall(Expr e)
    {
        return e instanceof Expr.Call c && "equalsIgnoreCase".equals(c.name())
                && c.args().size() == 2 && c.kwargs().isEmpty();
    }


    /**
     * Native plan for {@code equalsIgnoreCase(X, value)} ({@code negate == false}, the
     * {@code equal_to_case_insensitive} surface) and its negation {@code not equalsIgnoreCase(X,
     * value)} ({@code negate == true}, {@code not_equal_to_case_insensitive}). Routes through the
     * shared {@link Primitives#equality} case-insensitive path so the both-missing / one-missing
     * verdicts match the legacy operator bit-for-bit.
     */
    private static ExprProgram.BoolPlan compileCaseInsensitiveEquality(Expr.Call c, boolean negate)
    {
        // EC-43: fold the target; the value operand keeps its own contract.
        ValuePlan nameP = operandPlan(c.args().get(0), true);
        ValuePlan valueP = valuePlan(c.args().get(1));
        return run ->
        {
            Vector v = nameP.eval(run);
            Vector valueV = valueP.eval(run);
            return Primitives.equality(v, valueV, run.rowCount(), negate, true, false, false);
        };
    }


    private static ExprProgram.BoolPlan compileBinary(Expr.Binary b)
    {
        // Phase 3d (D83): arithmetic is a VALUE, not a condition. The parser cannot normally
        // produce a bare arithmetic root, but a direct API caller could; declining loudly here
        // keeps compileComparison's operator switch total over the comparison operators.
        if (isValueBinary(b.op()))
        {
            throw unsupported(isArith(b.op()) ? "arithmetic is a value, not a boolean condition"
                    : "a substitution (~) is a value, not a boolean condition");
        }
        return switch (b.op())
        {
        case MATCH, NMATCH -> compileRegex(b);
        case IN, NOT_IN -> compileMembership(b);
        default -> compileComparison(b);
        };
    }


    /**
     * Unit BW (owner 2026-10-21: <i>"A bare word should never be treated as text"</i>): the refusal
     * of the first comparison of {@code varname()} with a bare word that was read as TEXT, anywhere
     * in {@code e}, or {@code null}. It used to be rewritten to its quoted text at load
     * ({@code MetadataOperandMapping}'s varname()-literal raise, gone with unit BW); the loader
     * files this as the rule's load error ({@code RulePackageLoader.installNativeExpr}) — at load,
     * never in the compiler, because the bind-time specialiser turns an admitted {@code --TERM}
     * into the plain {@code AETERM} the compiler then sees (review r3 M1).
     *
     * <p>
     * Review r3 M1 (coordinator decision): only the spellings that were TEXT before are refused — a
     * plain {@code AETERM}, and a wildcard name the template expander makes one ({@code TRTxxP}),
     * which the raise rewrote on each expanded copy. A {@code --TERM} (resolved by the specialiser
     * AFTER the raise) and a dotted {@code DM.ARMCD} beside {@code varname()} were never rewritten:
     * they were column reads, and stay ones — the ruling's other half, a bare word is a column. A
     * membership list beside {@code varname()} is the membership refusal's
     * ({@link BareWordAdvice#listAdvice}).
     * </p>
     *
     * @param e
     *            a canonicalised Check level, binding or Filter
     * @return the refusal, or {@code null}
     */
    public static @Nullable String varnameBareWordRefusal(@Nullable Expr e)
    {
        return switch (e)
        {
        case null -> null;
        case Expr.Binary b ->
        {
            String own = varnameComparisonRefusal(b);
            if (own != null)
            {
                yield own;
            }
            String left = varnameBareWordRefusal(b.left());
            yield left != null ? left : varnameBareWordRefusal(b.right());
        }
        case Expr.Call c ->
        {
            String found = null;
            for (Expr arg : c.args())
            {
                found = found != null ? found : varnameBareWordRefusal(arg);
            }
            for (Expr arg : c.kwargs().values())
            {
                found = found != null ? found : varnameBareWordRefusal(arg);
            }
            yield found;
        }
        case Expr.And a -> firstVarnameRefusal(a.parts());
        case Expr.Or o -> firstVarnameRefusal(o.parts());
        case Expr.Not n -> varnameBareWordRefusal(n.inner());
        case Expr.Lit _,Expr.Ref _ -> null;
        };
    }


    private static @Nullable String firstVarnameRefusal(List<Expr> parts)
    {
        for (Expr part : parts)
        {
            String found = varnameBareWordRefusal(part);
            if (found != null)
            {
                return found;
            }
        }
        return null;
    }


    /** {@link #varnameBareWordRefusal} for one comparison. */
    private static @Nullable String varnameComparisonRefusal(Expr.Binary b)
    {
        if (b.op() == Expr.BinOp.IN || b.op() == Expr.BinOp.NOT_IN || b.op() == Expr.BinOp.MATCH
                || b.op() == Expr.BinOp.NMATCH)
        {
            return null;
        }
        boolean leftName = net.cumba.corej.core.expr.MetadataOperandMapping.isVarnameCall(b.left());
        boolean rightName = net.cumba.corej.core.expr.MetadataOperandMapping
                .isVarnameCall(b.right());
        Expr word = leftName ? b.right() : rightName ? b.left() : null;
        if (!(word instanceof Expr.Ref ref) || !readAsTextBesideVarname(ref))
        {
            return null;
        }
        String head = "the comparison " + ExpressionPrinter.print(b)
                + " reads the variable's name as text, and a bare word names a column, never"
                + " text: ";
        if (ref.kind() != OperandKind.COLUMN)
        {
            return head + "quote the full variable name — a quoted value is never expanded";
        }
        Expr quoted = new Expr.Lit(Expr.LitKind.STRING, ref.name());
        return head + "write "
                + ExpressionPrinter.print(leftName ? new Expr.Binary(b.op(), b.left(), quoted)
                        : new Expr.Binary(b.op(), quoted, b.right()));
    }


    /**
     * Whether a bare word beside {@code varname()} was read as text: a plain column name, or a
     * wildcard name other than a {@code --} name (the expander's {@code TRTxxP}, {@code *FL}).
     */
    private static boolean readAsTextBesideVarname(Expr.Ref ref)
    {
        return ref.kind() == OperandKind.COLUMN
                || (ref.kind() == OperandKind.WILDCARD_COLUMN && !ref.name().contains("--"));
    }


    private static boolean isArith(Expr.BinOp op)
    {
        return op == Expr.BinOp.ADD || op == Expr.BinOp.SUB || op == Expr.BinOp.MUL
                || op == Expr.BinOp.DIV;
    }


    /**
     * Whether a binary operator is a VALUE, not a condition: the four arithmetic operators and the
     * substitution {@code ~} ({@code PLAN-engine-gap-string-extract}, runbook W1b SX, coordinator
     * decision D12 — the one helper every value-or-condition decision reads, so a value operator
     * cannot be a condition at one site and a value at another).
     */
    private static boolean isValueBinary(Expr.BinOp op)
    {
        return isArith(op) || op == Expr.BinOp.SUBST;
    }


    /**
     * ⭐ Phase 3d (D83): {@code + - * /} as an ordinary typed value plan — {@code number × number →
     * number}, in any operand position, replacing the three fused {@code not_equal_to_*} shapes
     * (which now compile through this plan and the general {@code !=}). Operands compile like the
     * fused shapes' always did: name position, no absent-column fold — an absent operand column
     * yields a {@code null} plan, so the enclosing predicate makes no decision (the shipped
     * absent-operand verdict).
     *
     * <p>
     * Per row (see {@link ArithmeticSemantics} for the semantics record):
     * </p>
     * <ul>
     * <li>missing operand(s) ⇒ the D85c/D86/D86a identity propagation — one distinct identity
     * carries through (the operand's own cell is handed on verbatim), two distinct collapse to
     * {@code MIS};</li>
     * <li>a present cell whose numeric read fails (unreadable text on an ungated column) ⇒ a
     * computed missing, {@code MIS} (D36 #8 — the same answer {@code num("abc")} gives);</li>
     * <li>a zero divisor ⇒ {@code MIS} directly (D85/D83e), a no-result with no identity;</li>
     * <li>otherwise the exact IEEE result (D83b) — and a result-{@code NaN} (only reachable from
     * infinite operands) is a computed missing, never a value (D85).</li>
     * </ul>
     */
    private static ValuePlan arithmeticPlan(Expr.Binary b)
    {
        ValuePlan leftP = operandPlan(b.left(), true);
        ValuePlan rightP = operandPlan(b.right(), true);
        Expr.BinOp op = b.op();
        return run ->
        {
            Vector lv = leftP.eval(run);
            Vector rv = rightP.eval(run);
            // Phase 3 (R3/R4): arithmetic is numeric per se — a resolved Char operand (the
            // measured `AVAL / AyLO` family) errors instead of yielding all-missing terms.
            ColumnTypeGate.requireNumericRead(lv, "an arithmetic comparison");
            ColumnTypeGate.requireNumericRead(rv, "an arithmetic comparison");
            return ComputedVector.typedOfKind(run.rowCount(), DataValueType.DOUBLE,
                    ColumnTypeGate.Kind.NUMERIC,
                    row -> arithmeticCell(op, lv.value(row), rv.value(row)));
        };
    }


    /**
     * One row of {@link #arithmeticPlan}: the produced cell — a real number, or a
     * {@link net.cumba.datatable.values.MissingValue}, and <b>never {@code null}</b>
     * ({@link ScalarSemantics#computedMissing()} carries the rule). An arithmetic result is an
     * <em>expression result</em>, so the contract binds it: the four no-result cases below
     * (identity collision, an unparseable operand, division by zero, an infinite-operand
     * {@code NaN}) each yield the computed missing {@code MIS} explicitly, where they used to
     * return {@code null} and let {@link TypedValue#typedCell} mint it. A propagated missing hands
     * the identity-bearing operand cell through verbatim (D85c);
     * {@code ArithmeticSemantics.combineIdentities} decides whose — symmetric, so {@code a + b} and
     * {@code b + a} agree by construction (D86). Package-visible so the D86a identity matrix is
     * pinned against the production row function rather than a replica.
     */
    static IDataValue arithmeticCell(Expr.BinOp op, TypedValue l, TypedValue r)
    {
        MissingValue combined = ArithmeticSemantics.combineIdentities(l.missing(), r.missing());
        if (combined != null)
        {
            // Hand the identity-carrying cell through unchanged; a differing pair collapsed to
            // MIS.
            if (l.missing() == combined)
            {
                return l.cell();
            }
            return r.missing() == combined ? r.cell() : ScalarSemantics.computedMissing();
        }
        double a = l.cell().getValueAsDouble();
        double bd = r.cell().getValueAsDouble();
        if (Double.isNaN(a) || Double.isNaN(bd))
        {
            // A present cell whose numeric read fails — a computed missing (D36 #8), like
            // num("abc"); the fused shapes used to skip these rows, phase 3d propagates.
            return ScalarSemantics.computedMissing();
        }
        if (op == Expr.BinOp.DIV && bd == 0.0)
        {
            // D85/D83e: a zero denominator is a NO RESULT — MissingValue.MIS, never NaN.
            return ScalarSemantics.computedMissing();
        }
        double result = switch (op)
        {
        case ADD -> ArithmeticSemantics.add(a, bd);
        case SUB -> ArithmeticSemantics.subtract(a, bd);
        case MUL -> ArithmeticSemantics.multiply(a, bd);
        case DIV -> ArithmeticSemantics.divide(a, bd);
        default -> throw new IllegalStateException("not an arithmetic operator: " + op);
        };
        // D85: no NaN ever denotes a result. Reachable only from infinite operands (∞ - ∞,
        // 0 * ∞); a created non-value is a computed missing (D36 #8).
        return Double.isNaN(result) ? ScalarSemantics.computedMissing()
                : DataValueDouble.builder().value(result).build();
    }


    /**
     * The substitution operator {@code X ~ /pattern/replacement/} as a value plan
     * ({@code PLAN-engine-gap-string-extract} §3, owner-ruled 2026-10-07; runbook W1b SX,
     * coordinator decision D12): the first match of the pattern in the subject's text
     * ({@code find}, as {@code =~}) replaced with {@code Matcher} replacement syntax, a STRING;
     * <b>no match answers missing</b> (never the input — {@code coalesce(X ~ /a/b/, X)} keeps it);
     * a missing subject is that missing (identity kept, D85c); a resolved numeric subject is the
     * {@code =~} column-type error. Over a list subject the kernel is lifted element-wise
     * ({@link ElementwiseLift#lift}); a statically scalar subject calls the kernel directly, as a
     * lifted value call does. Stage A compiles the pattern and checks the replacement's group
     * references at load where it walks; both are re-checked here — the literal shape, the pattern
     * and the replacement ({@link net.cumba.corej.core.expr.SubstitutionReplacement}) — so every
     * path stage A does not walk (the loader's re-run after a {@code CHECKER_FAILURE}, a direct API
     * caller) meets the defect when the plan compiles, as a {@link RuleDefinitionException}, never
     * as {@code Matcher}'s per-row exception (runbook W1b fold, R5 B-L2).
     */
    private static ValuePlan substitutionPlan(Expr.Binary b)
    {
        Pattern pattern = substitutionPattern(b);
        String replacement = ((Expr.Substitution) ((Expr.Lit) b.right()).value()).replacement();
        EvalFunction kernel = (run, args) -> substitute(run.rowCount(), args.get(0), pattern,
                replacement);
        EvalFunction fn = isStaticallyScalar(b.left()) ? kernel : ElementwiseLift.lift("~", kernel);
        ValuePlan subjectP = operandPlan(b.left(), true);
        return run ->
        {
            Vector subject = subjectP.eval(run);
            return (Vector) fn.apply(run, List.of(subject));
        };
    }


    /**
     * The compiled pattern of a substitution {@code X ~ /pattern/replacement/}, its literal shape,
     * pattern and replacement checked — the one check of the compiler and of the loader's seam pass
     * over every tree stage A does not walk (a {@code Match_Datasets} Filter, the re-run after a
     * {@code CHECKER_FAILURE}; runbook W1b fold, R5 B-L2).
     *
     * @param b
     *            the substitution
     * @return the compiled pattern
     * @throws RuleDefinitionException
     *             naming the defect
     */
    public static Pattern substitutionPattern(Expr.Binary b)
    {
        if (!(b.right() instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.SUBSTITUTION)
        {
            throw new RuleDefinitionException(
                    "the right-hand side of ~ must be a /pattern/replacement/ literal");
        }
        Expr.Substitution literal = (Expr.Substitution) lit.value();
        Pattern pattern;
        try
        {
            pattern = Pattern.compile(literal.pattern());
        }
        catch (java.util.regex.PatternSyntaxException bad)
        {
            throw new RuleDefinitionException(
                    "the pattern of ~ is not a valid regular expression: " + bad.getDescription(),
                    bad);
        }
        String problem = net.cumba.corej.core.expr.SubstitutionReplacement.problem(pattern,
                literal.replacement());
        if (problem != null)
        {
            throw new RuleDefinitionException(
                    "in ~ /" + literal.pattern() + "/" + literal.replacement() + "/: " + problem);
        }
        return pattern;
    }


    /**
     * The scalar kernel of {@link #substitutionPlan}: per row the first match replaced, a missing
     * subject handed through as its own cell, no match the computed missing.
     */
    private static Vector substitute(int rowCount, Vector subject, Pattern pattern,
            String replacement)
    {
        // Phase 3 (R9), as compileRegex: a resolved Num subject errors instead of substituting
        // in a formatting decision.
        ColumnTypeGate.requireCharacterRead(subject, "a substitution (~)");
        return new ComputedVector(rowCount, DataValueType.STRING, row ->
        {
            TypedValue tv = subject.value(row);
            if (tv.missing() != null)
            {
                return tv.cell();
            }
            // text() is null only for a Collection payload, and a list-shaped subject is lifted
            // before this kernel (CJ-2 C40)
            String text = Objects.requireNonNull(TextFunctions.text(tv),
                    "a substitution subject is scalar");
            Matcher m = pattern.matcher(text);
            if (!m.find())
            {
                return ScalarSemantics.computedMissing();
            }
            StringBuilder out = new StringBuilder(text.length());
            m.appendReplacement(out, replacement);
            m.appendTail(out);
            return out.toString();
        });
    }


    private static ExprProgram.BoolPlan compileRegex(Expr.Binary b)
    {
        Pattern pattern = compilePattern(b.right());
        boolean negate = b.op() == Expr.BinOp.NMATCH;
        ValuePlan nameP = operandPlan(b.left(), true);
        return run ->
        {
            Vector v = nameP.eval(run);
            // Phase 3 (R9): a regex asserts a property of the TEXT form; a numeric column's text
            // form is a formatting decision (1.2e-10 vs 0.00000000012), so a resolved Num subject
            // errors instead of matching by accident. The measured `CNSR !~ /^\d+$/` family works
            // today only because those variables happen to hold whole numbers.
            ColumnTypeGate.requireCharacterRead(v, "a regex match");
            return Primitives.regexFind(v, pattern, run.rowCount(), negate);
        };
    }

    /**
     * Membership plans compiled for a list-literal binding substituted into its reader
     * ({@link #compileMembership}), keyed by the substituted {@code Binary}.
     */
    private static final Map<Expr, ExprProgram.BoolPlan> LITERAL_BINDING_MEMBERSHIP = new ConcurrentHashMap<>();

    private static ExprProgram.BoolPlan compileMembership(Expr.Binary b)
    {
        if (b.right() instanceof Expr.Ref member)
        {
            // NV11 class (ii): a member source read as a variable is refused as every operand is
            refuseUnsuppliedBuiltin(member.name());
        }
        ExprProgram.BoolPlan asWritten = compileMembershipAsWritten(b);
        if (!(b.right() instanceof Expr.Ref ref) || ref.kind() != OperandKind.OPERATION_REF)
        {
            return asWritten;
        }
        // ⭐ Review round 1, M2: a `$`-name bound to a LIST LITERAL is membership against that
        // literal — the numeric / temporal member classification, the canonical member text and
        // the column-type gates of the inline list — never a textual set of its members. Only the
        // run knows what the name is bound to, so the substituted plan is chosen per run and
        // compiled once per substituted expression.
        return run ->
        {
            Expr.Lit literal = boundListLiteral(run, ref.name());
            if (literal == null)
            {
                return asWritten.eval(run);
            }
            return LITERAL_BINDING_MEMBERSHIP
                    .computeIfAbsent(new Expr.Binary(b.op(), b.left(), literal),
                            e -> compileMembershipAsWritten((Expr.Binary) e))
                    .eval(run);
        };
    }


    /** Whether {@code name} is a registered element-wise (lifted) function. */
    private static boolean isElementwise(String name)
    {
        FunctionDescriptor d = FunctionRegistry.descriptor(name);
        return d != null && d.elementwise() && d.kind() == FunctionKind.VALUE;
    }


    /**
     * Whether {@code c} calls an element-wise BOOLEAN predicate ({@code
     * PLAN-elementwise-boolean-predicates} Q1 / Q5, runbook W1a EB1): a flagged
     * {@link FunctionKind#BOOLEAN} descriptor, whose answer over a list is a
     * {@link BoolListVector}.
     */
    public static boolean isElementwisePredicate(Expr.Call c)
    {
        FunctionDescriptor d = FunctionRegistry.descriptor(c.name());
        return d != null && d.elementwise() && d.kind() == FunctionKind.BOOLEAN;
    }


    /**
     * Whether {@code e} is a call to a registered function whose declared result is a list
     * ({@code ElementTable}), e.g. {@code get_codelist_attributes(…)}.
     */
    private static boolean isListValuedFunctionCall(Expr e)
    {
        if (e instanceof Expr.Call call && COLREF.equals(call.name()) && call.args().size() == 1)
        {
            // PLAN-dynamic-column-functions §2.7 point 3 (phase 0 D1): colref is scalar BY NAME,
            // so ElementTable cannot say this; its LIST form is recognised by a list-valued
            // argument — a list literal or a list-valued call (find_vars) — and then reads as
            // any other list-valued call on the membership and tuple paths (boundMembership).
            Expr arg = call.args().get(0);
            return (arg instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST)
                    || isListValuedFunctionCall(arg);
        }
        if (e instanceof Expr.Call call && !call.args().isEmpty() && isElementwise(call.name()))
        {
            // PLAN-elementwise-list-functions §3.8 (runbook W1a E4): a lifted call over a
            // statically list-shaped value argument — a list literal, a list-valued call, a lift
            // over one — is a list by shape (its ElementTable row is the scalar's); `v in
            // upper(values([X, Y]))` then reads the row's list as its members (boundMembership).
            // A `$` argument is decided on the vector at evaluation and is not routed here.
            Expr arg = call.args().get(0);
            return (arg instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST)
                    || isListValuedFunctionCall(arg);
        }
        return e instanceof Expr.Call call && FunctionRegistry.descriptor(call.name()) != null
                && net.cumba.corej.core.expr.typed.ElementTable.resultType(
                        call.name()) instanceof net.cumba.corej.core.expr.typed.ExprType.ListOf;
    }


    /** Whether {@code e} is a substitution {@code X ~ /pattern/replacement/} (runbook W1b SX). */
    private static boolean isSubstitution(Expr e)
    {
        return e instanceof Expr.Binary b && b.op() == Expr.BinOp.SUBST;
    }


    /** Whether {@code e} is a {@code values(…)} call ({@link #valuesPlan}). */
    private static boolean isValuesCall(Expr e)
    {
        return e instanceof Expr.Call call
                && net.cumba.corej.core.exec.GroupSplice.VALUES_CALL.equals(call.name());
    }


    /** Whether {@code e} is a one-argument {@code colref(…)} call. */
    private static boolean isColrefCall(Expr e)
    {
        return e instanceof Expr.Call call && COLREF.equals(call.name()) && call.args().size() == 1;
    }


    /**
     * Whether {@code e} is {@code colref($x)} — a dynamic read whose first hop is a
     * {@code $}-binding, which may hold a list ({@code $vars: find_vars(…)}) or a name, per row.
     */
    private static boolean isColrefOverBinding(Expr e)
    {
        return isColrefCall(e) && ((Expr.Call) e).args().get(0) instanceof Expr.Ref ref
                && ref.kind() == OperandKind.OPERATION_REF;
    }


    /**
     * Whether {@code e}'s shape is decided only on the vector, so a row may hold a list or a scalar
     * — the membership probe's per-row decision: a {@code $}-binding, a {@code colref($x)}, or a
     * lifted (element-wise) value call over one of these (runbook W2 BS4, coordinator W2-D8). A
     * lift over a statically list-shaped argument ({@code upper(values([A, B]))}) is a list on
     * every row and is not this shape.
     */
    private static boolean isDynamicValue(Expr e)
    {
        if (e instanceof Expr.Ref ref)
        {
            return ref.kind() == OperandKind.OPERATION_REF;
        }
        return isColrefOverBinding(e) || (e instanceof Expr.Call call && !call.args().isEmpty()
                && isElementwise(call.name()) && isDynamicValue(call.args().get(0)));
    }


    /**
     * {@code plan}'s values carried as lists: a row's list as it is, any other value as a
     * one-element list of it — a present value re-carried as its text ({@code DataValues.of}, the
     * member a set keys it by; a number as {@code DataValues.number}, TN-4), a missing one as its
     * own cell (its identity kept, Q4). Review round 1, lane A L1: the probe of
     * {@code colref($x) in …}.
     */
    private static ValuePlan asMemberLists(ValuePlan plan)
    {
        return run ->
        {
            Vector v = plan.eval(run);
            return new ComputedVector(run.rowCount(), DataValueType.STRING, row ->
            {
                TypedValue tv = v.value(row);
                if (tv.missing() != null)
                {
                    // a missing member keeps its identity: its own cell
                    return List.of(tv.cell());
                }
                Object payload = tv.present();
                if (payload instanceof Collection<?>)
                {
                    return payload;
                }
                // TN-4 (PLAN-corej-typed-number-carriers): a present number is re-carried as a
                // typed number member (DataValues.number — keyed by the canonical text a number
                // column renders), a text as its text
                return List.of(payload instanceof Number n ? DataValues.number(n)
                        : DataValues.of(String.valueOf(payload)));
            });
        };
    }


    /**
     * The list literal a {@code $}-name is bound to in {@code run}'s context — directly, or through
     * a chain of bindings that each merely rename another — or {@code null}.
     */
    private static Expr.@Nullable Lit boundListLiteral(EvalRun run, String name)
    {
        Map<String, Object> variables = run.ctx().getVariables();
        String current = name;
        for (int hops = 0; hops <= variables.size(); hops++)
        {
            if (!(variables.get(current) instanceof BindingValue bound))
            {
                return null;
            }
            Expr expression = bound.binding().expression();
            if (expression instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST)
            {
                return lit;
            }
            if (!(expression instanceof Expr.Ref alias)
                    || alias.kind() != OperandKind.OPERATION_REF)
            {
                return null;
            }
            current = alias.name();
        }
        return null;
    }


    /**
     * Unit BW (review r3, speculative, probed): the first member of a membership list literal that
     * {@link #setTerm} would read as a reference's NAME — a reference that is no bare column word
     * ({@link BareWordAdvice#listAdvice} refuses those), such as the engine value
     * {@code variable_name}, or any reference under the case fold or temporal conversion
     * {@code setTerm} unwraps ({@code upper(A)}, {@code date(A)}) — or {@code null}. A {@code $}
     * member is stage A's refusal (HETEROGENEOUS_LIST) and is left to it.
     */
    private static @Nullable String memberReadAsText(Expr right)
    {
        if (!(right instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.LIST
                || !(lit.value() instanceof List<?> items))
        {
            return null;
        }
        for (Object item : items)
        {
            Expr member = (Expr) item;
            Boolean fold = caseFoldOf(member);
            Expr inner = fold != null ? ((Expr.Call) member).args().get(0) : member;
            Expr unwrapped = temporalConversionOf(inner) != null ? ((Expr.Call) inner).args().get(0)
                    : inner;
            if (unwrapped instanceof Expr.Ref ref && ref.kind() != OperandKind.OPERATION_REF)
            {
                return ExpressionPrinter.print(member);
            }
        }
        return null;
    }


    private static ExprProgram.BoolPlan compileMembershipAsWritten(Expr.Binary b)
    {
        if (b.right() instanceof Expr.Lit memberList && memberList.kind() == Expr.LitKind.LIST
                && containsCollectedProducer(memberList))
        {
            // DS-D12: a literal member is converted when the rule is COMPILED, the unknown-part
            // tokens are the RUN's — and setTerm would read the member's collected text as ISO
            throw new RuleDefinitionException("the membership list " + ExpressionPrinter.print(b)
                    + " holds a member read with format=: a member is converted when the rule is"
                    + " compiled, while a collected value is read with the run's unknown-part"
                    + " tokens (DS-D12) — write the member as ISO text, date(\"2020-01-15\")");
        }
        // CI-Q7: a fold probe's values alternative is folded too
        String bareWords = BareWordAdvice.listAdvice(b.right(), true,
                caseFoldOf(b.left()) != null ? ((Expr.Call) b.left()).name() : null);
        if (!bareWords.isEmpty())
        {
            // BW (owner 2026-10-21): "A bare word should never be treated as text" — a bare
            // member of a membership list was read as its name; the name-list binding holding the
            // same list already was a load error (NameListBinding)
            throw new RuleDefinitionException("the membership list " + ExpressionPrinter.print(b)
                    + " reads text" + bareWords);
        }
        String readAsText = memberReadAsText(b.right());
        if (readAsText != null)
        {
            // BW, review r3 (speculative, probed): literalText reads EVERY reference as its name,
            // so an engine value (variable_name) or a bare word inside upper(…) / date(…) was a
            // member's text too
            throw new RuleDefinitionException("the membership list " + ExpressionPrinter.print(b)
                    + " reads text — the member " + readAsText + " is no quoted value, and a bare"
                    + " word is never text: quote each member as the text it stands for");
        }
        Expr probe = b.left();
        if (!isDynamicValue(probe))
        {
            return compileMembershipAsWritten(b, false, null);
        }
        // ⭐ PLAN-dynamic-column-functions review round 2 (engine 2): `colref($x) in …` decides PER
        // ROW. A row whose value is a list (`$x: find_vars(…)`) compares element-wise; any other
        // row is a scalar probe and takes the scalar arms — numeric, temporal, ${*} wildcard,
        // accessor — exactly as the same probe would without the binding. Round 1 carried EVERY
        // row as a list, which sent a scalar binding past all of them (and past Q3's mixed-list
        // load error). The scalar plan is compiled FIRST, so its load errors surface.
        // ⭐ PLAN-binding-substitutability C17, left side (runbook W2 BS4, coordinator W2-D8): so
        // does a lifted call over such a value — `lower($s) in […]`, `upper($n) in […]` — whose
        // shape is known only on the vector; it was read as one scalar probe (the list's text).
        // And so does the bare `$u` that holds that call (lane decision, taken + why: G1 — the
        // binding is the call's twin, so deciding the call per row and its binding by text would
        // re-open the asymmetry BS4 closes; census 0 carriers, the corpus's three bare `$` probes
        // are scalar bindings and no row of theirs holds a list).
        // R5 A-LOW-4: the probe is evaluated ONCE per run and read by the decision and both halves
        RunShared probeP = new RunShared(operandPlan(probe, true));
        ExprProgram.BoolPlan scalar = compileMembershipAsWritten(b, false, probeP);
        ExprProgram.BoolPlan list = compileMembershipAsWritten(b, true, probeP);
        return run ->
        {
            try
            {
                return decidePerRow(run, probeP.eval(run), scalar, list);
            }
            finally
            {
                probeP.release(run);
            }
        };
    }


    /** The per-row decision of a dynamic probe {@code v}: its list rows element-wise. */
    private static BitSet decidePerRow(EvalRun run, @Nullable Vector v, ExprProgram.BoolPlan scalar,
            ExprProgram.BoolPlan list)
    {
        if (v == null)
        {
            return new BitSet();
        }
        if (v instanceof ConstVector constant)
        {
            // one value for every row: one decision, no per-row scan
            TypedValue only = constant.value(0);
            return only.missing() == null && only.present() instanceof Collection<?>
                    ? list.eval(run)
                    : scalar.eval(run);
        }
        BitSet listRows = new BitSet(run.rowCount());
        for (int r = 0; r < run.rowCount(); r++)
        {
            TypedValue value = v.value(r);
            if (value.missing() == null && value.present() instanceof Collection<?>)
            {
                listRows.set(r);
            }
        }
        if (listRows.isEmpty())
        {
            return scalar.eval(run);
        }
        if (listRows.cardinality() == run.rowCount())
        {
            return list.eval(run);
        }
        BitSet out = scalar.eval(run);
        out.andNot(listRows);
        BitSet elementWise = list.eval(run);
        elementWise.and(listRows);
        out.or(elementWise);
        return out;
    }

    /**
     * A value plan evaluated once per {@link EvalRun} (runbook W2 fold, R5 A-LOW-4): the dynamic
     * membership probe is read by the per-row decision and by both compiled halves — before, up to
     * three evaluations of one probe per run. One slot holds the run being evaluated and its vector
     * (immutable, so a concurrent run on another thread only displaces it and is recomputed, never
     * served another run's vector); {@link #release} empties it when the run's decision is taken,
     * so no vector outlives its evaluation.
     */
    private static final class RunShared implements ValuePlan
    {

        private final ValuePlan plan;

        private final java.util.concurrent.atomic.AtomicReference<@Nullable Held> held = new java.util.concurrent.atomic.AtomicReference<>();

        RunShared(ValuePlan aPlan)
        {
            plan = aPlan;
        }


        @Override
        public Vector eval(EvalRun run)
        {
            Held h = held.get();
            if (h != null && h.run() == run)
            {
                return h.vector();
            }
            Vector v = plan.eval(run);
            held.set(new Held(run, v));
            return v;
        }


        void release(EvalRun run)
        {
            Held h = held.get();
            if (h != null && h.run() == run)
            {
                held.compareAndSet(h, null);
            }
        }

        private record Held(EvalRun run, Vector vector)
        {
        }
    }

    /**
     * {@link #compileMembershipAsWritten(Expr.Binary)} for one reading of the probe.
     *
     * @param listProbe
     *            read a {@code colref($x)} probe as a LIST on every row (a scalar cell a
     *            one-element list of its text) — the element-wise half of the per-row decision
     * @param sharedProbe
     *            the probe's plan as the per-row decision evaluates it (once per run, R5 A-LOW-4),
     *            or {@code null} to plan the probe here
     */
    private static ExprProgram.BoolPlan compileMembershipAsWritten(Expr.Binary b, boolean listProbe,
            @Nullable ValuePlan sharedProbe)
    {
        boolean negate = b.op() == Expr.BinOp.NOT_IN;
        // T3 composite membership: `tuple(c1, c2, …) [not] in distinct([c1, c2, …], domain="D")`.
        // The left operand is the per-row composite key (the `tuple` value function's List cell)
        // and
        // the right operand a list-target `distinct` operation resolving to a Set<List<Object>> of
        // the reference dataset's row-tuples (key components: text, a NumberMember — a numeric
        // cell's exact value, P1b — or a MissingMember identity).
        // Detected from the `tuple(...)` LHS and handled as a
        // whole-tuple set membership (NOT the element-wise list-membership of listMembership).
        if (b.left() instanceof Expr.Call tupleCall && "tuple".equals(tupleCall.name()))
        {
            return compileTupleMembership(tupleCall, b.right(), negate);
        }
        // SVY OQ6 / B5-Q1 (a) (owner 2026-10-16): `upper(X) in […]` is NO LONGER a surface of its
        // own. Until then it was the (is_)(not_)contained_by_case_insensitive surface — the probe
        // unwrapped to the bare column, the MEMBERS folded too, every set-builder below threaded a
        // caseInsensitive flag — so `upper(X)` meant two things: a value function everywhere, and
        // a membership mode that also folded the right side. Now upper / lower
        // are plain functions: the probe is the folded VALUE, the members are matched as written,
        // and a rule that wants a case-insensitive membership folds both sides itself —
        // `upper(X) in upper($list)` (the corpus was rewritten to that idiom first, B5 P5). A fold
        // probe compared with a literal not in its case can never match and is a load error
        // (StageAChecker.foldProbeLiteralCase).
        if (!listProbe && sharedProbe == null)
        {
            // ⭐ PLAN-corej-case-insensitive-compare CI-Q1 (a): upper(X) [not] in an in-case list
            // literal / upper(L) runs on X itself, no folded vector (compileFoldMembership)
            ExprProgram.BoolPlan recognised = compileFoldMembership(b, negate);
            if (recognised != null)
            {
                return recognised;
            }
        }
        Expr nameExpr = b.left();
        // typed-number terminal review M3: whether the probe is a COMPUTED operand (no static
        // kind) — the one shape the == form's computed check judges
        boolean computedProbe = staticKind(nameExpr) == null;
        // PLAN-dynamic-column-functions (review round 1 lane A L1, round 2 engine 2): a colref
        // whose argument is a $-binding may yield a list on one row and a name's cell on another;
        // the caller decides per row, and this is its element-wise half. Runbook W2 BS4: so may a
        // $ value and a lifted call over one (isDynamicValue) — the caller asks for this half for
        // exactly those probe shapes.
        boolean dynamicLhs = listProbe;
        // EC-43: fold the probe column. The list/accessor sources below keep their own guards.
        ValuePlan probeP = sharedProbe != null ? sharedProbe
                : admitsCollectedProbe(b, listProbe) ? admittedPlan(nameExpr, true)
                        : operandPlan(nameExpr, true);
        ValuePlan nameP = dynamicLhs ? asMemberLists(probeP) : probeP;
        // List-LHS membership (D4 of PLAN-define-item-metadata-parity-929-1081): a list-valued
        // metadata accessor (var_codelist_coded_codes) compares element-wise, mirroring Python's
        // is_column_of_iterables(target) branch. Detected statically from the accessor function.
        // ⭐ So does colref over a list (review round 1, lane A L1): `colref(find_vars(…)) in
        // [...]` asks whether ANY of the named cells is a member — the list-valued-accessor
        // semantics (D81d), never the list compared as one value.
        // ⭐ And values([X, Y]) (PLAN-elementwise-list-functions Q8, runbook W1a E1): the list-LHS
        // shape (D81d) — any of the named cells a member.
        // ⭐ And a lifted call over a statically list-shaped value — trim(values([X, Y])),
        // date(split_by(X, ",")) (runbook W2 E5): a list on every row, so any element a member
        // (D81d), never the list's rendering as one probe.
        // ⭐ And any list-valued registry call — split_by(AETERM, ",") (CJ-2 C44, D81d: ANY
        // element is a member): it was compared as ONE value, so `in` answered {} on a row whose
        // only element matched and `not in` fired on every row.
        boolean listLhs = isListAccessor(nameExpr) || isListValuedFunctionCall(nameExpr)
                || isValuesCall(nameExpr) || isLiftedListCall(nameExpr) || dynamicLhs;
        Expr right = b.right();
        // RHS is a list-valued metadata accessor (e.g. var_codelist_coded_values("LIBRARY")): under
        // the per-(variable, row) iteration it is a per-column constant list, so resolve it to the
        // membership set and do scalar-in-list membership — mirroring Python's
        // is_(not_)contained_by
        // is_column_of_iterables(comparator) branch (NRI-008, value-check-against-library). Must
        // precede the constant-set paths below, which only accept a list literal or a $-variable.
        // VLM (Value Check against Define XML VLM): a per-record value-level codelist accessor
        // (vlm_codelist_coded_values / _coded_codes). Unlike the library accessor, the codelist
        // varies PER ROW (a different value-level condition may apply to each record), so the set
        // is
        // rebuilt per row rather than read once from row 0. A row whose accessor yields null (no
        // condition matched, or no Define-XML) makes no membership decision — it never fires.
        // ⭐ Whatever the left side is (P3 review LOW-2): once P3 typed the two accessors
        // list<string>, a list-valued left side skipped this branch for the list-valued-call path
        // (boundMembership), where an unmatched row read an EMPTY set and `not in` fired on it.
        // A list probe is decided here too, element-wise (any member, D81d).
        if (isVlmListAccessor(right))
        {
            ValuePlan rightP = operandPlan(right, true);
            return run ->
            {
                Vector v = nameP.eval(run);
                Vector rv = rightP.eval(run);
                return vlmListMembership(v, rv, run.rowCount(), negate, listLhs);
            };
        }
        if (!listLhs && isListAccessor(right))
        {
            ValuePlan rightP = operandPlan(right, true);
            return run ->
            {
                Vector v = nameP.eval(run);
                return Primitives.membership(v, listAccessorSet(rightP, run), run.rowCount(),
                        negate);
            };
        }
        // Phase 9b (decision D2): an ALL-NUMERIC list LITERAL runs membership numerically — the
        // probe is parsed and compared against the numeric members, so "10.0"/"01" both match the
        // member 10. A MIXED list literal (a NUMBER and a STRING member) is a load error. This
        // classification applies ONLY to a static list literal, never to a $-var list, a ${*}
        // wildcard, or a per-row binding (their contents are dynamic / not statically typed)
        // — those stay textual. (The retired legacy membership path ran the same
        // classification on the JSON-array node types, isNumber() vs isTextual(), which agree
        // element-for-element with these Expr.Lit kinds.)
        if (listLhs && isNumberValued(b.left()))
        {
            // runbook W2 E5: a num()-marked list probe (num(values([X, Y])), num($n) over a list)
            // against an all-numeric literal compares each element NUMERICALLY, as the scalar
            // num(X) in [10, 20] does — any element a member (D81d); a mixed literal stays Q3's
            // load error (numericMemberSet throws). W2 fold (R5 B-MED-1): so does ANY lifted call
            // whose scalar result is a NUMBER — abs($n), round(values([X, Y])) — as its scalar
            // form takes the numeric-literal arm below
            Set<Double> numericMembers = numericMemberSet(right);
            if (numericMembers != null)
            {
                return run ->
                {
                    Vector v = nameP.eval(run);
                    return anyElementMembership(v, run.rowCount(), negate,
                            cell -> ScalarSemantics.isNumericMember(cell, numericMembers));
                };
            }
        }
        if (!listLhs)
        {
            Set<Double> numericMembers = numericMemberSet(right);
            if (numericMembers != null)
            {
                return run ->
                {
                    Vector v = nameP.eval(run);
                    // Phase 3 (R3/R4): a numeric list expects a numeric probe. An untagged Char
                    // probe is the dataset-wide-false-positive family (`not in` firing on every
                    // row); it errors — the authoring is num(X) in [10, 20].
                    ColumnTypeGate.requireNumericRead(v, "membership in a numeric list");
                    // typed-number terminal review M3 (D81: `in` is a disjunction of ==): a
                    // computed text probe errors as `probe == 10` does — and only a computed one:
                    // a probe with a static kind (num(), arithmetic, a literal) is checked by no
                    // computed check in the == form either (both sides static)
                    if (computedProbe)
                    {
                        ColumnTypeGate.requireComputedMemberKind(v, ColumnTypeGate.Kind.NUMERIC);
                    }
                    return Primitives.numericMembership(v, numericMembers, run.rowCount(), negate);
                };
            }
        }
        // ⭐ Phase 1a — the TEMPORAL arm, and its POSITION is load-bearing twice over.
        //
        // ⛔ It sits AFTER the numeric-literal block (review round 1, finding 5): returning before
        // `numericMemberSet` took Q3's mixed-list LOAD ERROR with it, so `date(D) in [1, "A"]`
        // silently built {"1","A"} instead of being rejected — a ruled behaviour, lost to branch
        // order. Running the numeric classification first restores it, and costs nothing: a
        // `date("…")` member is a Call, never a NUMBER literal, so an authored temporal list never
        // classifies as numeric.
        //
        // ⛔ It sits BEFORE the wildcard / inline-operation / buildSet tail because membership is
        // selected on the IN/NOT_IN op BEFORE any temporal typing — unless the routing decision is
        // taken here it cannot be taken at all.
        //
        // ⛔⛔ The LIST-LITERAL arm reads the literal's members (narrowed at the terminal review:
        // taken for every right-hand side it was a latent regression in two shapes `buildSet`
        // cannot serve — a `${*}` wildcard and a `$`-ref resolving to a per-row binding).
        // ⭐ PLAN-engine-gap-temporal-membership §5 (owner Q1 2026-10-07 "yes fix"; runbook W2
        // TM1): the stated gap is closed by the temporal counterpart of boundMembership, NOT by a
        // wider literal condition — a `$` binding, and every right-hand call / `~` BS4 reads on
        // its value, is read as a Vector (a ConstVector set once, a per-row set per row, the
        // one-slot cache) and each member compared by the hull rule (temporalBoundMembership), so
        // `date(X) in $s` answers `date(X) == m1 or …` (D81 for every set shape). `${*}` stays
        // textual (Q3).
        //
        // ⭐ `date` and `time` take DIFFERENT comparators (review round 1, finding 1): routing both
        // through the date one made `time(X) in [time("09:15")]` answer false for an exact match
        // and `not in` fire on every row.
        //
        // ⚠ Measured 2026-09-21: ZERO of the corpus's 464 membership occurrences carry a
        // temporally-marked probe, so this arm is LATENT — a capability for future authoring,
        // moving no shipped rule's verdict. It is unit-tested for exactly that reason; a corpus
        // differential has nothing to move and would be a vacuous green.
        // ⛔⛔ Review round 2, finding 1: route on the probe's marker OR the MEMBERS', because
        // `==` does. `compileComparison` reads BOTH operands and `family(lt, rt)` falls back to the
        // right one (`String w = lt != null ? lt : rt`) — so `$min_dtc == date("2020-01-01T09:15")`
        // enters the temporal family through the RIGHT operand alone. Keying membership on the
        // probe only left `$min_dtc in [date("2020-01-01T09:15")]` textual: **false** where the
        // comparison answers **true**, on a binding Stage A types DATE and that carries no marker
        // of its own (`min_date`/`max_date`, `earliest_possible`/`latest_possible`). That is the
        // same D81 divergence as round 1's HIGH, one operand shape over — and it loaded clean,
        // because `compatible(DATE, DATE)` holds and nothing errored.
        // ⚠ The fallback is ORDERED exactly as `family()`'s: a probe marker WINS when present, so a
        // `num()`/`date_part` probe still reaches its own path rather than being pulled temporal by
        // its members.
        // ⭐ Review round 3 recorded this rather than reporting it, and it is written down because
        // the asymmetry is otherwise invisible: the numeric-literal branch above is guarded
        // `!listLhs`, and this arm is not. Round 2's widening to the members' marker therefore
        // lets a list-LHS accessor reach it — type-nonsense that Stage A's membership element
        // check rejects before evaluation (corpus instances: zero). ⛔ If a temporal comparison
        // ever becomes collection-sensitive, this arm needs the guard and the numeric branch is
        // the precedent for how to spell it. (Until SVY OQ6 the guard also named a
        // caseInsensitive flag, the retired upper(X)-membership surface; ISO text is case-neutral.)
        String probeMarker = markerOf(b.left());
        boolean temporalLiteralSet = b.right() instanceof Expr.Lit setLit
                && setLit.kind() == Expr.LitKind.LIST;
        // the members are known only as a value
        boolean temporalValueSet = isValueReadMemberSource(b.right());
        String temporalMarker = probeMarker != null ? probeMarker
                : sharedTemporalMemberMarker(b.right());
        boolean temporal = "date".equals(temporalMarker) || "time".equals(temporalMarker);
        if (listLhs && temporal && (temporalLiteralSet || temporalValueSet))
        {
            // ⭐ runbook W2 E5 (after P-W2a): the LIST half of a temporal probe — date($s) over a
            // per-row list, date(values([X, Y])), a list-valued accessor against date members —
            // compares EACH ELEMENT by the hull rule, exactly as the scalar probe is compared
            // (D81), and the row is a member when any element is (D81d). The textual any-element
            // arm it replaces read 2020-01-01 as no member of {2020-01-01T09:15}.
            return temporalListMembership(nameP, b.right(), temporalLiteralSet, negate,
                    "time".equals(temporalMarker));
        }
        if (temporalLiteralSet && "date".equals(temporalMarker))
        {
            Expr temporalSet = b.right();
            return run ->
            {
                Vector v = nameP.eval(run);
                return Primitives.temporalMembership(v, literalMembers((Expr.Lit) temporalSet),
                        run.rowCount(), negate);
            };
        }
        if (temporalLiteralSet && "time".equals(temporalMarker))
        {
            Expr timeSet = b.right();
            return run ->
            {
                Vector v = nameP.eval(run);
                return Primitives.timeMembership(v, literalMembers((Expr.Lit) timeSet),
                        run.rowCount(), negate);
            };
        }
        if (temporalValueSet && ("date".equals(temporalMarker) || "time".equals(temporalMarker)))
        {
            return temporalValueSetMembership(nameP, b.right(), negate,
                    "time".equals(temporalMarker));
        }
        // `${*}` wildcard list operand (Fix #37 / Epic B1): the membership set is row-dependent —
        // it enumerates foreign/local columns whose names match the anchored pattern and reads the
        // row's values, via ValueResolver.resolveWildcardValues. Build a per-row plan
        // when the RHS is a wildcard substitution; otherwise the constant-set path below applies.
        OperandSubstitutor.Wildcard wild = wildcardOperand(right);
        if (wild != null)
        {
            return wildcardMembershipPlan(nameP, wild, negate);
        }
        // Review round 1, L2 (decided: SUPPORT, not a load error): a list-valued REGISTRY function
        // written inline as the right-hand side reads its Vector exactly as a compiled binding
        // holding the same call does (boundMembership). A binding is only a name for its
        // expression, so writing the call inline must not change the verdict — and static
        // readers (BindingInliner) already treat the two spellings as one.
        // ⭐ Review round 1 (lane A M2): so does colref over a $-binding — `TRTA in colref($vars)`
        // with `$vars: find_vars(…)` — whose list is known only per row; boundMembership reads a
        // row's list as its members and a scalar cell as a one-member set.
        // a `~` substitution on the right (runbook W1b SX) is a value whose shape — a scalar or
        // the element-wise list of a list subject — is read on the vector, as a `$` binding's is
        // ⭐ PLAN-binding-substitutability C17 / C18 (runbook W2 BS4, coordinator W2-D8): EVERY
        // right-hand call the arms above do not claim is read on its vector — routed by the VALUE,
        // never by the function's name. `X in upper($names)` and `X in colref(upper($v))` reached
        // buildSet and were a rule ERROR, while `$u: upper($names)` / `X in $u` answered: the
        // name-keyed predicate (ElementTable's `upper` row is STRING) could not see that a lift
        // over a list is a list. boundMembership folds the vector with the toSet contract — a
        // dataset-level list its set, a per-row list its row's set, a scalar a singleton — so the
        // call and its binding answer alike (G1). A statically scalar right side never gets here:
        // Stage A's armed PARAMETER_TYPE ("must be a list or set").
        ValuePlan listCallP = right instanceof Expr.Call || isSubstitution(right) ? valuePlan(right)
                : null;
        // Phase 3 (R9): only a STATIC all-string list literal states a character expectation the
        // gate can hold a probe to; a $-list, wildcard, accessor or grouped set is dynamic and
        // never gates (mirroring numericMemberSet's literal-only classification). A folded probe
        // (upper(X)) is a ComputedVector without a gated name, so the gate never sees it — the
        // fold is an explicit text reading, as str() is (B5 C13 (6)).
        boolean allStringLiteralList = isAllStringList(right);
        // M3: a list whose every member is "" is a blank comparison and states no kind to a
        // computed probe (TN-3), exactly as `probe == ""` is never checked; a temporal member
        // (date("…")) routes its == to the temporal family, which no computed check reads; and a
        // probe with a static kind is no computed operand — the == disjunction, member by member
        boolean nonBlankStringList = computedProbe && allStringLiteralList
                && isPlainNonBlankStringList(right);
        return run ->
        {
            Vector v = nameP.eval(run);
            if (listCallP != null)
            {
                Vector members = listCallP.eval(run);
                return boundMembership(v, members, run.rowCount(), negate, listLhs);
            }
            if (allStringLiteralList)
            {
                ColumnTypeGate.requireCharacterRead(v, "membership in a string list");
            }
            if (nonBlankStringList)
            {
                // typed-number terminal review M3 (D81): a computed number probe errors as
                // `probe == "A"` does
                ColumnTypeGate.requireComputedMemberKind(v, ColumnTypeGate.Kind.CHARACTER);
            }
            // Wave 0 (PLAN-binding-expressions I4): a COMPILED binding on the right is a Vector —
            // a dataset-level list broadcast as a ConstVector (the set is built once, exactly as
            // buildSet builds it from an operation's list), or a per-row list (one set per row).
            if (right instanceof Expr.Ref boundRef)
            {
                Vector bound = boundVector(run, boundRef.name());
                if (bound != null)
                {
                    return boundMembership(v, bound, run.rowCount(), negate, listLhs);
                }
            }
            Primitives.MemberSet set = buildSet(run, right);
            return listLhs ? Primitives.listMembership(v, set, run.rowCount(), negate)
                    : Primitives.membership(v, set, run.rowCount(), negate);
        };
    }


    /**
     * Native plan for the T3 composite membership {@code tuple(c1, …) [not] in distinct([c1, …],
     * domain="D")}. The left operand evaluates per row to a {@code List<Object>} composite key of
     * key components (the {@code tuple} value function); the right operand is a list-target
     * {@code distinct} operation (or a {@code $}-reference to its result) resolving to a
     * {@code Set<List<Object>>} of the reference dataset's distinct row-tuples. A row fires when
     * its tuple is (for {@code not in}) absent from / (for {@code in}) present in that set —
     * exactly mirroring the single-column {@code Primitives.membership} contract (an empty/absent
     * reference set contains nothing, so {@code not in} fires and {@code in} does not). A row whose
     * tuple cell is not a list (never the case for the {@code tuple} function) makes no membership
     * decision and does not fire.
     */
    private static ExprProgram.BoolPlan compileTupleMembership(Expr.Call tupleCall, Expr right,
            boolean negate)
    {
        ValuePlan lhsPlan = operandPlan(tupleCall, true);
        // Runbook W7 (PLAN-distinct-function): a list-valued registry call written inline on the
        // right — `tuple(A, B) not in distinct([A, B], domain="D")` — reads its dataset-level list
        // exactly as the $-binding holding the same call does (resolveVariable's hand-over form).
        ValuePlan rightCallP = isListValuedFunctionCall(right) ? valuePlan(right) : null;
        return run ->
        {
            Object rhs;
            if (rightCallP != null)
            {
                Vector members = rightCallP.eval(run);
                TypedValue only = members instanceof ConstVector constant ? constant.typed() : null;
                // a missing or a non-list constant is no tuple set (toTupleSet reads a list only)
                rhs = only != null && only.missing() == null ? only.present() : null;
            }
            else if (right instanceof Expr.Ref ref && (ref.name().startsWith("$")
                    || run.ctx().getVariables().containsKey(ref.name())))
            {
                rhs = definedVariable(run.ctx(), ref.name());
            }
            else
            {
                rhs = null;
            }
            Set<List<Object>> tupleSet = toTupleSet(rhs);
            Vector lhs = lhsPlan.eval(run);
            BitSet result = new BitSet(run.rowCount());
            for (int r = 0; r < run.rowCount(); r++)
            {
                TypedValue lhsValue = lhs.value(r);
                // a missing row is no tuple: it never fires
                List<Object> rowTuple = lhsValue.missing() != null ? null
                        : toTupleKey(lhsValue.present());
                if (rowTuple != null && negate != tupleSet.contains(rowTuple))
                {
                    result.set(r);
                }
            }
            return result;
        };
    }


    /**
     * Coerces an operation result into a set of reference row-tuples (T3): a {@link Collection} of
     * {@link List} elements, each normalised by {@link #toTupleKey} (a missing element keeps its
     * identity; no element is {@code null}, register {@code NNL §1}). A {@code null} /
     * non-collection / empty result is the empty set (so {@code not in} fires and {@code in} does
     * not — the single-column contract).
     */
    private static Set<List<Object>> toTupleSet(@Nullable Object result)
    {
        if (!(result instanceof Collection<?> col))
        {
            return Set.of();
        }
        Set<List<Object>> set = LinkedHashSet.newLinkedHashSet(col.size());
        for (Object element : col)
        {
            List<Object> tuple = toTupleKey(element);
            if (tuple != null)
            {
                set.add(tuple);
            }
        }
        return set;
    }


    /**
     * Normalises a tuple cell (the {@code tuple} function's {@code List} cell, or a reference-set
     * {@code List} element) to a list of {@linkplain Primitives#tupleComponent tuple components} —
     * a present numeric element as its {@link Primitives.NumberMember} (its exact {@code GroupKey}
     * identity: {@code 4.9999999999994} and {@code 5} are two keys, {@code -0.0} and {@code 0.0}
     * one, a number never a text — {@code PLAN-in-cell-member-exact-value} P1b, CM-1 (b′)), any
     * other present element as its text, a missing element as its {@link Primitives.MissingMember}
     * identity (D11 / D34 #5-2, never its {@code "."} display string); no element is {@code null}
     * (register {@code NNL §1}) — or {@code null} when the value is not a {@link List}. Still one
     * hash lookup per row: the components hash by their identity.
     */
    static @Nullable List<Object> toTupleKey(@Nullable Object value)
    {
        if (!(value instanceof List<?> list))
        {
            return null;
        }
        List<Object> out = new ArrayList<>(list.size());
        for (Object item : net.cumba.corej.core.exec.ListValueGuard.elements(list))
        {
            out.add(Primitives.tupleComponent(item));
        }
        return out;
    }


    /**
     * Whether {@code e} is a list-valued metadata accessor call (e.g.
     * {@code var_codelist_coded_codes}) — its operand is a {@code List<String>} that membership
     * must compare element-wise (D4).
     */
    static boolean isListAccessor(Expr e)
    {
        if (e instanceof Expr.Call call)
        {
            MetadataAttribute attr = MetadataAttribute.fromFunction(call.name());
            return attr != null && attr.isList();
        }
        return false;
    }


    /**
     * The two whole-column set operators whose operand shapes {@link #setSourceRefusal} judges.
     */
    private static boolean isSetOperator(String fn)
    {
        return "contains_all".equals(fn) || "is_ordered_subset_of".equals(fn);
    }


    /**
     * PACK I E2 (PI-C3): the ONE predicate behind the set operators' fixed operand shapes — the
     * reason {@code c} cannot be compiled because of its operands, or {@code null} when its shape
     * is one the compiler takes. It runs the compile's own operand reading ({@link #containsShape}
     * / {@link #orderedSubsetShape}, on the call's bound positional form {@link #canonicalCall})
     * and reports what that reading refuses, so the compiler and the stage-A gate
     * ({@code StageAErrorKind.COMPUTED_SET_OPERAND}, armed) cannot drift: the shape that is refused
     * here is a load error naming the function <em>as written</em> ({@code c.name()}), never a rule
     * that loads silently and ERRORs at run.
     *
     * <p>
     * Since {@code PLAN-set-operator-computed-operand} (SO-C1 / SO-C3 / SO-C5) the fixed slots —
     * the contains source and required operand, the ordered-subset name and value — admit a
     * {@code $}-binding, a list-valued {@code var_*} accessor <b>and any other dataset-level
     * expression written in place</b> (and, as the contains source only, a column — its distinct
     * values) ({@code upper(get_column_order_from_dataset())}, {@code codelist_terms(…)}, a list
     * literal, {@code minus(…)}), read once per run (per variable under iteration) exactly as the
     * binding holding it would be, so the two spellings answer alike (D3 / D16). What stays refused
     * <b>here</b> are the shape refusals: a quoted name or a scalar literal as a source / name /
     * value (W8 R1), a column reference as the ordered name or value (review r2 M2: a column is no
     * list — it resolved to nothing and the call never fired), a bare word or a scalar literal (a
     * number, a quoted value) as the required operand (F14, owner 2026-10-21), a {@code keys=} that
     * is not a list of values, a list-valued accessor source with {@code keys=} alone (review L6).
     * The <em>level</em> judgement is {@code ListOperandLevel}'s ({@code SET_OPERATOR_LEVEL_SLOTS}:
     * a per-row source / name / value is {@code OPERATION_READS_CURSOR_BINDING}, bound and inline
     * alike — the contains required operand is deliberately not judged, a per-row one being the
     * per-row-tokens branch, and a value-level codelist accessor written in place is admitted as
     * the contains source, read per record: {@link SourceKind#PER_RECORD_ACCESSOR},
     * {@code PLAN-engine-gap-per-record-list-membership}), the <em>type</em> judgement stage A's
     * ({@code PARAMETER_TYPE} for a scalar-typed operand).
     * </p>
     *
     * @param c
     *            the call as the author wrote it (name-slot bindings inlined, nothing else;
     *            positional or keyword spelling — the operands are read in descriptor order)
     * @return the refusal, or {@code null} when the shape compiles
     */
    public static @Nullable String setSourceRefusal(Expr.Call c)
    {
        String fn = c.name();
        if (!isSetOperator(fn))
        {
            return null;
        }
        Expr.Call bound = canonicalCall(c); // a binder failure passes the call through unchanged
        try
        {
            if ("contains_all".equals(fn))
            {
                containsShape(bound);
            }
            else
            {
                orderedSubsetShape(bound);
            }
            return null;
        }
        catch (ExpressionException | RuleDefinitionException e)
        {
            // a RuleDefinitionException: a bare word read as text (unit BW)
            return refusalDetail(e);
        }
    }


    /**
     * A compiler refusal's own text — its message without the {@link #UNSUPPORTED_PREFIX} lead —
     * for the stage-A gate and the loader (PACK I E6: a Check's refusal is the rule's load error).
     */
    public static String refusalDetail(Throwable aThrown)
    {
        String detail = messageOf(aThrown);
        return detail.startsWith(UNSUPPORTED_PREFIX) ? detail.substring(UNSUPPORTED_PREFIX.length())
                : detail;
    }

    /**
     * The descriptor parameters every group compile reads BY NAME from {@code c.kwargs()} —
     * {@code within=}, {@code by=}, {@code keys=}, {@code regex=}, {@code keep_missings=},
     * {@code include_empty=}, {@code nulls=}; the parameters before the first of them are the
     * operands the compile reads positionally from {@code c.args()} ({@link #canonicalCall}).
     */
    private static final Set<String> KEYWORD_PARAMETERS = Set.of("within",
            net.cumba.corej.core.exec.SortKeys.PARAMETER,
            net.cumba.corej.core.exec.GroupSplice.KEYS_PARAMETER, "regex", "keep_missings",
            "include_empty", net.cumba.corej.core.exec.SortKeys.NULLS_PARAMETER);

    /**
     * Review fold H1, widened to every dispatched operator: the call in its BOUND canonical form —
     * the operands in descriptor order however the author spelled them, an absent optional slot
     * dropped: the parameters before the first {@link #KEYWORD_PARAMETERS keyword parameter}
     * positional (the compiles read them from {@code c.args()}), that one and every later one by
     * name (the compiles read them from {@code c.kwargs()}). ONE binding ({@link ArgumentBinder},
     * the one stage A uses) for the gate and the compile. Before, the compiles read the authored
     * call, so {@code contains_all(source=AETERM, required=$y)},
     * {@code has_multiple_values_for(name=X, key=K)} or
     * {@code is_inconsistent_across_dataset(name=X, keys=[K])} loaded clean with no
     * {@code checkExpr} (ERROR every run), the mixed {@code contains_all(AETERM, required=$y)}
     * dropped {@code required=} (a wrong verdict), and {@code empty_within_except_last_row(X,
     * group=K, by=S)} — the guide's own spelling — compiled nothing.
     *
     * <p>
     * The call passes through <b>unchanged</b> — the reader's own diagnostic then speaks, as it did
     * — when: the name has no descriptor, a registry-evaluated function ({@code fn != null}, bound
     * by the generic arm itself) or a collector (the {@code tuple} sugar, positional only); a
     * keyword parameter is given by <em>position</em> (runbook W4 / W8: {@code within=},
     * {@code keep_missings=}, {@code by=} … are read by keyword only, and each reader refuses the
     * positional spelling with its own message — {@code rejectPositionalKeywordOnly}, "takes its
     * sort key by keyword", the one-list grammar of {@code is_unique_set}); or the binder itself
     * refuses the call (an unknown or repeated name, arity — stage A's own finding on a loaded
     * rule, the reader's message on a direct compile).
     * </p>
     */
    private static Expr.Call canonicalCall(Expr.Call c)
    {
        FunctionDescriptor descriptor = FunctionRegistry.descriptor(c.name());
        if (descriptor == null || descriptor.fn() != null || descriptor.parameters().isEmpty()
                || descriptor.parameters().get(descriptor.parameters().size() - 1).collector())
        {
            return c;
        }
        List<Parameter> params = descriptor.parameters();
        int leading = params.size();
        for (int i = 0; i < params.size(); i++)
        {
            if (KEYWORD_PARAMETERS.contains(params.get(i).name()))
            {
                leading = i;
                break;
            }
        }
        if (c.args().size() > leading)
        {
            return c; // a keyword parameter by position: the reader's own refusal (W4 / W8)
        }
        List<@Nullable Expr> slots;
        try
        {
            slots = ArgumentBinder.bind(descriptor, c);
        }
        catch (ExpressionException _)
        {
            return c; // the reader's own diagnostic, as before
        }
        List<Expr> positional = new ArrayList<>();
        Map<String, Expr> kwargs = new LinkedHashMap<>();
        for (int i = 0; i < params.size(); i++)
        {
            Expr slot = slots.get(i);
            if (slot == null)
            {
                continue;
            }
            if (i < leading)
            {
                positional.add(slot);
            }
            else
            {
                kwargs.put(params.get(i).name(), slot);
            }
        }
        return new Expr.Call(c.name(), positional, kwargs);
    }

    /** How the contains family reads its SOURCE operand ({@link #containsShape}). */
    private enum SourceKind
    {
        /** a list-valued accessor as the source with a required operand (CT-004, Fix #329) */
        ACCESSOR,
        /** a {@code $}-binding, handed over by the context (no key ⇒ the rule's error, NV11) */
        BINDING,
        /** a column ({@link #groupOperandName}): its distinct values */
        COLUMN,
        /**
         * a value-level codelist accessor written in place ({@link #isVlmListAccessor}): the list
         * of the value-level definition each record meets, read PER RECORD
         * ({@code PLAN-engine-gap-per-record-list-membership} PRL-Q1 / PRL-Q2 (a), G-630)
         */
        PER_RECORD_ACCESSOR,
        /**
         * any other dataset-level expression, read once per run as the binding holding it would be
         * ({@code PLAN-set-operator-computed-operand} SO-C1 / SO-C2)
         */
        COMPUTED
    }


    /** How the contains family reads its REQUIRED operand ({@link #containsShape}). */
    private enum RequiredKind
    {
        /** a {@code $}-binding, handed over by the context; its branch is chosen by level at run */
        BINDING,
        /** a positional list literal, the list its binding would hold (SO-C3 c, F2) */
        LIST_LITERAL,
        /** any other expression; its branch is chosen by level at run (SO-C3 b) */
        COMPUTED
    }


    /**
     * The compile-time reading of a contains-family call — the operands and how
     * {@link #compileNotContainsAll} reads each — from the {@linkplain #canonicalCall bound
     * positional form}.
     *
     * @param sourceName
     *            {@code BINDING}: the {@code $} name; {@code COLUMN}: the raw column name (resolved
     *            against the run's domain prefix inside the plan); else {@code ""}
     * @param literalMembers
     *            {@code LIST_LITERAL}: the literal's members ({@link #listLiteralValues}); else
     *            empty
     */
    private record ContainsShape(SourceKind sourceKind, Expr source, String sourceName,
            RequiredKind requiredKind, @Nullable Expr required, List<Object> literalMembers)
    {
    }

    /**
     * Review fold M1: ONE classification that both {@link #compileNotContainsAll} and the stage-A
     * gate ({@link #setSourceRefusal}) run — so every operand shape the compile refuses is a load
     * error, never a rule that loads silently and ERRORs at run. There is no second copy of these
     * checks: the compile builds its plans from the shape this returns. Since
     * {@code PLAN-set-operator-computed-operand} (SO-C1 / SO-C3 / SO-C5) the refusals are the
     * <b>shape</b> refusals only: a quoted name or a scalar literal as the source (W8 R1: a quoted
     * name is a string, never a column), a scalar literal as the required operand (a number, a
     * quoted value), a bare word as the required operand (F14, owner 2026-10-21: a bare word names
     * a column, and the required operand is a list), a missing required operand (its {@code keys=}
     * spelling is retired, {@code PLAN-language-retirements} P1), and {@link #groupOperandName}'s
     * strictness on a column source. Any other operand is admitted: its <em>level</em> is
     * {@code ListOperandLevel}'s judgement (a per-row source is the
     * {@code OPERATION_READS_CURSOR_BINDING} load error, bound and inline alike — SO-C4 — but for a
     * value-level codelist accessor written in place, {@link SourceKind#PER_RECORD_ACCESSOR}, read
     * per record by {@link #compileContainsAllPerRecord}), its <em>type</em> stage A's
     * ({@code PARAMETER_TYPE}: a scalar-typed operand at a fixed slot, bound and inline alike —
     * SO-C5).
     *
     * @throws ExpressionException
     *             the refusal, as {@link #unsupported}
     */
    private static ContainsShape containsShape(Expr.Call bound)
    {
        String fn = bound.name();
        List<Expr> args = bound.args();
        if (args.isEmpty())
        {
            throw unsupported(fn + " has no source list operand");
        }
        Expr source = args.get(0);
        Expr required = args.size() >= 2 ? args.get(1) : null;
        SourceKind sourceKind;
        String sourceName = "";
        if (isListAccessor(source))
        {
            sourceKind = SourceKind.ACCESSOR;
        }
        else if (isVlmListAccessor(source))
        {
            sourceKind = SourceKind.PER_RECORD_ACCESSOR;
        }
        else if (source instanceof Expr.Ref ref && ref.name().startsWith("$"))
        {
            sourceKind = SourceKind.BINDING;
            sourceName = ref.name();
        }
        else if (source instanceof Expr.Ref)
        {
            sourceKind = SourceKind.COLUMN;
            sourceName = groupOperandName(source); // plain column / -- shape check
        }
        else if (source instanceof Expr.Lit lit && lit.kind() != Expr.LitKind.LIST)
        {
            throw unsupported(fn + "'s source list must be a column, a $-binding or a list, not "
                    + spelled(source) + quotedNameHint(lit));
        }
        else
        {
            sourceKind = SourceKind.COMPUTED;
        }
        if (required == null)
        {
            // PLAN-language-retirements P1: the keys= spelling of the required values is retired
            // (RetiredSpellings), so the required operand is the one source of them
            throw unsupported(fn + " has no required operand");
        }
        RequiredKind requiredKind;
        List<Object> literalMembers = List.of();
        if (required instanceof Expr.Ref ref && ref.name().startsWith("$"))
        {
            requiredKind = RequiredKind.BINDING;
        }
        else if (required instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST)
        {
            String advice = BareWordAdvice.listAdvice(lit, true);
            if (!advice.isEmpty())
            {
                // BW (owner 2026-10-21): a bare word is never text — the list of names used to be
                // read as the names' texts
                throw new RuleDefinitionException(fn + "'s required operand reads values" + advice);
            }
            requiredKind = RequiredKind.LIST_LITERAL;
            literalMembers = listLiteralValues(lit);
        }
        else if (required instanceof Expr.Ref ref)
        {
            // F14 (owner, 2026-10-21): a bare word names a column, and the required operand is a
            // list — the column is refused as the binding holding it is (ListOperandLevel,
            // review r2 L2); it used to be read as the value text "AETERM"
            // review r3 L3: a definitional refusal (RuleDefinitionException), so it is a load error
            // on every path — a Match_Datasets Filter included, whose load-time compile
            // (NativeExprEvaluator.isSupported) declines an ExpressionException
            throw new RuleDefinitionException(fn
                    + "'s required operand must be a list of values, not the column " + ref.name()
                    + " — " + ListOperandLevel.requiredColumnAdvice(ref.name()));
        }
        else if (required instanceof Expr.Lit lit)
        {
            // a number, a boolean and — F14's "expect a list at this parameter" — a quoted value
            // (it used to be read as its text; held in a binding it is stage A's PARAMETER_TYPE)
            // review r3 L3: definitional, as above
            throw new RuleDefinitionException(
                    fn + "'s required operand must be a list of values, not " + spelled(required)
                            + quotedValueListHint(lit));
        }
        else
        {
            requiredKind = RequiredKind.COMPUTED;
        }
        return new ContainsShape(sourceKind, source, sourceName, requiredKind, required,
                literalMembers);
    }


    /**
     * For a refusal at a slot that takes a LIST (the contains required operand, the ordered-subset
     * name and value): a quoted value is a string, and the list holding it is the spelling — never
     * the bare word, which names a column and is no list either (review r2 M2, F14).
     */
    private static String quotedValueListHint(Expr.Lit lit)
    {
        return lit.kind() == Expr.LitKind.STRING
                ? " — a quoted value is no list: write the list [" + spelled(lit) + "]"
                : "";
    }


    /** W8 R1, for a refusal: a quoted name is a string, never a column. */
    private static String quotedNameHint(Expr.Lit lit)
    {
        return lit.kind() == Expr.LitKind.STRING
                ? " — a quoted name is a string, never a column (write it bare: " + lit.value()
                        + ")"
                : "";
    }

    /** The two operands of the ordered-subset family ({@link #orderedSubsetShape}). */
    private record OrderedSubsetShape(SetOperand name, SetOperand value)
    {
    }

    /**
     * The compile-time reading of an ordered-subset call — the one classification
     * {@link #compileIsNotOrderedSubsetOf} and the stage-A gate ({@link #setSourceRefusal}) run:
     * each operand is a {@code $}-reference (kept on its path) or any other expression, read once
     * per run as the binding holding it would be ({@code PLAN-set-operator-computed-operand} SO-C3
     * a); a scalar literal is the shape refusal (a quoted name is a string, never a column — W8 R1
     * — and no list: the advice is the list holding it, not the bare word), and so is any other
     * reference — a column above all (review r2 M2): the operator compares two LISTS, a column is a
     * per-row cell, and the reference resolved to no list, so the call loaded and answered a
     * constant (never fires negated, always true positive). A {@code $} holding a bare column is
     * written in place at load ({@code StrictColumnSlots}), so it meets the same refusal. A
     * scalar-typed expression is stage A's type refusal (SO-C5), a per-row expression the level
     * refusal (SO-C4).
     *
     * @throws ExpressionException
     *             the refusal, as {@link #unsupported}
     */
    private static OrderedSubsetShape orderedSubsetShape(Expr.Call bound)
    {
        String fn = bound.name();
        List<Expr> args = bound.args();
        if (args.isEmpty())
        {
            throw unsupported(fn + " has no name operand");
        }
        if (args.size() < 2)
        {
            throw unsupported(fn + " has no value operand");
        }
        return new OrderedSubsetShape(orderedOperand(fn, "name", args.get(0)),
                orderedOperand(fn, "value", args.get(1)));
    }


    private static SetOperand orderedOperand(String fn, String slot, Expr operand)
    {
        if (operand instanceof Expr.Lit lit && lit.kind() != Expr.LitKind.LIST)
        {
            throw unsupported(fn + "'s " + slot + " operand must be a list, not " + spelled(operand)
                    + quotedValueListHint(lit));
        }
        if (operand instanceof Expr.Ref ref && ref.kind() != OperandKind.OPERATION_REF)
        {
            throw unsupported(fn + "'s " + slot + " operand must be a list, not "
                    + (NameSlots.isColumnShapedRef(ref) ? "the column " : "the reference ")
                    + ref.name() + " — write a $-binding holding the list, or the list expression"
                    + " in place (a list literal, get_column_order_from_dataset(), …)");
        }
        return SetOperand.of(operand);
    }


    /** An operand as the author wrote it, for a refusal message; never throws. */
    private static String spelled(Expr e)
    {
        try
        {
            return ExpressionPrinter.print(e);
        }
        catch (RuntimeException ex)
        {
            return "a computed expression";
        }
    }


    /**
     * Whether {@code e} is a per-record VLM list-valued accessor ({@code vlm_codelist_coded_values}
     * / {@code vlm_codelist_coded_codes}) — its cell is a {@code List<String>} that varies per row,
     * so membership must rebuild the set for each row.
     */
    static boolean isVlmListAccessor(Expr e)
    {
        return e instanceof Expr.Call call && ("vlm_codelist_coded_values".equals(call.name())
                || "vlm_codelist_coded_codes".equals(call.name()));
    }


    /**
     * Per-row membership against a VLM list accessor: for each row the RHS cell is the value-level
     * codelist {@code List<String>} that applies to that record. A row whose cell is not a list (no
     * matching value-level condition / no Define-XML) or whose probe value is missing makes no
     * decision and never fires — the native analog of Python's VLM builder emitting only rows that
     * have a matched value-level codelist and a populated value. The per-row set is classified
     * through {@link Primitives.MemberSet}, so a present {@code "."} probe never matches a
     * {@code MissingValue} member rendered to {@code "."}; package-private for
     * {@code MemberSetBuilderIdentityTest}. A list-valued probe ({@code listLhs}, P3 review LOW-2)
     * is a member when any of its elements is ({@link Primitives#anyInSet}, D81d) — the same
     * per-row decision {@link #boundMembership} makes for a list left side; a row with no
     * value-level codelist still decides nothing.
     */
    static BitSet vlmListMembership(Vector probe, @Nullable Vector listVec, int rowCount,
            boolean negate, boolean listLhs)
    {
        BitSet out = new BitSet();
        if (listVec == null)
        {
            return out;
        }
        for (int r = 0; r < rowCount; r++)
        {
            TypedValue listValue = listVec.value(r);
            if (listValue.missing() != null || !(listValue.present() instanceof List<?> list)
                    || list.isEmpty())
            {
                // No matched value-level codelist (unmatched row, or a matched ItemDef that
                // declares
                // no codelist) ⇒ no codelist constraint applies ⇒ no decision.
                continue;
            }
            if (listLhs)
            {
                Primitives.MemberSet set = Primitives.MemberSet.of(list);
                TypedValue probeValue = probe.value(r);
                if (negate != (probeValue.missing() == null
                        && Primitives.anyInSet(probeValue.present(), set)))
                {
                    out.set(r);
                }
                continue;
            }
            IDataValue dv = probe.value(r).cell();
            if (dv.isMissingOrInvalid())
            {
                continue;
            }
            // ⭐ PLAN-member-set-identity-hardening: classified, never rendered — a MissingValue
            // member keeps its identity. No element is null: the VLM list is built null-free by
            // VlmResolver (register NNL §1).
            Primitives.MemberSet set = Primitives.MemberSet.of(list);
            // D81 (phase 6b): the probe is =='s own per-member decision tree.
            if (negate != Primitives.isMember(dv, set))
            {
                out.set(r);
            }
        }
        return out;
    }


    /**
     * The membership set for a list-valued metadata accessor on the RHS of
     * {@code in}/{@code not in}. The accessor materialises a {@code ConstVector} whose cell is the
     * variable's codelist {@code List<String>} (constant across the column under the per-(variable,
     * row) iteration), so the set is read from row 0. {@code null} / absent / non-list resolves to
     * the empty set — matching Python's {@code is_column_of_iterables} on an empty per-row list.
     * The members are classified through {@link Primitives.MemberSet}, never rendered, so a
     * {@code MissingValue} element would keep its identity; package-private for
     * {@code MemberSetBuilderIdentityTest}.
     */
    static Primitives.MemberSet listAccessorSet(ValuePlan rightP, EvalRun run)
    {
        Vector rv = rightP.eval(run);
        TypedValue first = run.rowCount() > 0 ? rv.value(0) : null;
        if (first != null && first.missing() == null && first.present() instanceof List<?> list)
        {
            // ⭐ PLAN-member-set-identity-hardening: classified, never rendered — a MissingValue
            // member keeps its identity. No element is null: the accessor's ConstVector passed the
            // ListValueGuard at construction (register NNL §1).
            return Primitives.MemberSet.of(list);
        }
        return EMPTY_MEMBERS;
    }


    /**
     * Membership against a <b>compiled binding</b>'s Vector ({@code PLAN-binding-expressions} §4.1,
     * option 2 — a list travels inside a Vector).
     *
     * <ul>
     * <li><b>Dataset level</b> — a {@link ConstVector}: the one value folds through {@link #toSet}
     * once, and membership runs through exactly the primitives {@code buildSet}'s {@code $}-list
     * branch feeds, so a compiled list binding and an operation's list answer identically
     * ({@code CDISC-CG0288}'s {@code TSVALCD not in $VALID_TERM_CODES}).</li>
     * <li><b>Per row</b> — any other Vector: each row's cell is its own set (a collection its
     * elements, a scalar a singleton, a missing cell the empty set — the {@link #toSet} contract).
     * ⭐ The set of the most recent list <em>instance</em> is kept in ONE slot and reused while
     * consecutive rows carry that same instance, so a run of rows sharing a list folds it once. ⚠
     * One slot, never a map (review round 2, LOW-2): a per-row list callable such as
     * {@code split_by} makes every row's list distinct, and a per-instance map would then hold N
     * sets beside the vector's own N lists. No per-row array is materialised beyond the vector's
     * own memo (D-W0-3).</li>
     * </ul>
     *
     * Package-private for the unit tests.
     */
    static BitSet boundMembership(Vector v, Vector bound, int rowCount, boolean negate,
            boolean listLhs)
    {
        if (bound instanceof ConstVector constant)
        {
            Primitives.MemberSet set = memberSetOf(constant.typed());
            return listLhs ? Primitives.listMembership(v, set, rowCount, negate)
                    : Primitives.membership(v, set, rowCount, negate);
        }
        Object lastList = null;
        Primitives.MemberSet lastSet = null;
        BitSet out = new BitSet(rowCount);
        for (int r = 0; r < rowCount; r++)
        {
            TypedValue row = bound.value(r);
            Primitives.MemberSet set;
            if (row.missing() != null)
            {
                // a missing row is no member set (the empty set)
                set = EMPTY_MEMBERS;
            }
            else if (!listLhs && !(memberItem(row) instanceof Collection<?>))
            {
                // CM-7 (T2 fold L5): a scalar row is the one-member set {row}, and `in` over one
                // member IS `==` (D81) — answered so, without a member set and its numeric view
                // built per row
                if (negate != Primitives.isMemberOfOne(v.value(r).cell(), row))
                {
                    out.set(r);
                }
                continue;
            }
            else
            {
                Object cell = memberItem(row);
                if (cell instanceof Collection<?> && cell == lastList && lastSet != null)
                {
                    set = lastSet;
                }
                else
                {
                    set = toSet(cell);
                    if (cell instanceof Collection<?>)
                    {
                        lastList = cell;
                        lastSet = set;
                    }
                }
            }
            // The same per-row decisions Primitives.listMembership / Primitives.membership make,
            // one row at a time because the set is the row's own.
            TypedValue probe = v.value(r);
            boolean member = listLhs
                    ? probe.missing() == null && Primitives.anyInSet(probe.present(), set)
                    : Primitives.isMember(probe.cell(), set);
            if (negate != member)
            {
                out.set(r);
            }
        }
        return out;
    }


    /**
     * Whether {@code right} is a member source known only as a value: a {@code $}-binding, or a
     * right-hand call / {@code ~} substitution — the sources BS4 reads on their vector (a
     * {@code ${*}} wildcard is a {@code WILDCARD_COLUMN} ref and is not one).
     */
    private static boolean isValueReadMemberSource(Expr right)
    {
        return (right instanceof Expr.Ref ref && ref.kind() == OperandKind.OPERATION_REF)
                || right instanceof Expr.Call || isSubstitution(right);
    }


    /**
     * Whether a membership's probe is a collected-date producer this membership reads through the
     * temporal arms ({@link Primitives.TemporalMembers}, which reads the {@link CollectedDate}
     * before any text) — a scalar probe against a literal list or a value-read member set; never a
     * list-valued accessor, an all-numeric list or the element-wise half (DS-D1).
     */
    private static boolean admitsCollectedProbe(Expr.Binary b, boolean listProbe)
    {
        Expr right = b.right();
        return !listProbe && isCollectedProducer(b.left()) && !isVlmListAccessor(right)
                && !isListAccessor(right) && numericMemberSet(right) == null
                && ((right instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST)
                        || isValueReadMemberSource(right));
    }


    /**
     * The temporal arm of membership against a value-read member source
     * ({@link #isValueReadMemberSource}; {@code PLAN-engine-gap-temporal-membership} §5, runbook W2
     * TM1): a call / {@code ~} through its value plan, a {@code $} through its compiled binding's
     * Vector or — a context variable that is no compiled binding — its resolved value, exactly the
     * sources the textual tail reads.
     */
    private static ExprProgram.BoolPlan temporalValueSetMembership(ValuePlan nameP, Expr right,
            boolean negate, boolean time)
    {
        ValuePlan membersP = right instanceof Expr.Ref ? null : valuePlan(right);
        return run ->
        {
            Vector v = nameP.eval(run);
            Vector members;
            if (membersP != null)
            {
                members = membersP.eval(run);
                if (members == null)
                {
                    return new BitSet();
                }
            }
            else
            {
                String name = ((Expr.Ref) right).name();
                members = boundVector(run, name);
                if (members == null)
                {
                    Primitives.MemberSet set = toSet(definedVariable(run.ctx(), name));
                    return time ? Primitives.timeMembership(v, set, run.rowCount(), negate)
                            : Primitives.temporalMembership(v, set, run.rowCount(), negate);
                }
            }
            return temporalBoundMembership(v, members, run.rowCount(), negate, time);
        };
    }


    /**
     * The temporal counterpart of {@link #boundMembership} ({@code PLAN-engine-gap-temporal-
     * membership} §5): the member Vector folds with the same {@code toSet} contract — a
     * {@link ConstVector} once, any other Vector per row with the one-slot "same list instance"
     * cache — and the probe is compared with every present member by the hull rule
     * ({@link Primitives#isTemporalMember} / {@link Primitives#isTimeMember}, the per-pair
     * comparators the list-literal arm runs), so membership is {@code ==}'s disjunction (D81).
     * Members are compared pairwise — hull equality has no hash — {@code O(k)} per row, each member
     * read once per set ({@link Primitives.TemporalMembers}, R5 A-LOW-2: per {@link ConstVector},
     * per cached row list), never once per row. A missing member matches only a missing probe of
     * the same identity (D34 #5-2: two missings are equal iff they are the same missing; review B
     * LOW-1); a mixed numeric/ISO pair is a member, as its {@code ==} fires (TN-R1), and
     * {@code not in} fires on it too, as its {@code !=} does (review B MED-1,
     * {@link Primitives.TemporalMembers#fires}). Package-private for the unit tests.
     */
    static BitSet temporalBoundMembership(Vector v, Vector bound, int rowCount, boolean negate,
            boolean time)
    {
        if (bound instanceof ConstVector constant)
        {
            Primitives.MemberSet set = memberSetOf(constant.typed());
            return time ? Primitives.timeMembership(v, set, rowCount, negate)
                    : Primitives.temporalMembership(v, set, rowCount, negate);
        }
        RowMembers perRow = new RowMembers(bound, time);
        BitSet out = new BitSet(rowCount);
        for (int r = 0; r < rowCount; r++)
        {
            if (perRow.at(r).fires(v.value(r).cell(), negate))
            {
                out.set(r);
            }
        }
        return out;
    }


    /**
     * The temporal membership of a LIST probe (runbook W2 E5): per row, any element of the probe
     * compared with the members by the hull rule ({@link Primitives#isTemporalMember} /
     * {@link Primitives#isTimeMember}, the comparators the scalar probe's arms run). The members
     * are a list literal's (folded once), a value's — a call or {@code ~} through its value plan, a
     * {@code $} through its compiled binding or its resolved value — folded with the {@code toSet}
     * contract per row ({@link #temporalBoundMembership}'s). A row whose probe is not a list is one
     * element wide; a missing element is a missing by its identity — a member of a set holding the
     * same missing (TN-R1b, D34 #5-2), of nothing else ({@code
     * PLAN-bugfix-datavalues-missing-contract} DM-D4).
     */
    private static ExprProgram.BoolPlan temporalListMembership(ValuePlan nameP, Expr right,
            boolean literal, boolean negate, boolean time)
    {
        Primitives.TemporalMembers literalSet = literal
                ? Primitives.TemporalMembers.of(literalMembers((Expr.Lit) right), time)
                : null;
        ValuePlan membersP = literal || right instanceof Expr.Ref ? null : valuePlan(right);
        return run ->
        {
            Vector v = nameP.eval(run);
            int rows = run.rowCount();
            if (literalSet != null)
            {
                return anyElementMembership(v, rows, negate,
                        cell -> literalSet.contains(cell, !negate));
            }
            Vector members;
            if (membersP != null)
            {
                members = membersP.eval(run);
            }
            else
            {
                String name = ((Expr.Ref) right).name();
                members = boundVector(run, name);
                if (members == null)
                {
                    Primitives.TemporalMembers set = Primitives.TemporalMembers
                            .of(toSet(definedVariable(run.ctx(), name)), time);
                    return anyElementMembership(v, rows, negate,
                            cell -> set.contains(cell, !negate));
                }
            }
            if (members == null)
            {
                return new BitSet();
            }
            Vector bound = members;
            if (bound instanceof ConstVector constant)
            {
                Primitives.TemporalMembers set = Primitives.TemporalMembers
                        .of(memberSetOf(constant.typed()), time);
                return anyElementMembership(v, rows, negate, cell -> set.contains(cell, !negate));
            }
            RowMembers perRow = new RowMembers(bound, time);
            return anyElementMembership(v, rows, negate,
                    (row, cell) -> perRow.at(row).contains(cell, !negate));
        };
    }

    /**
     * A per-row temporal member set, read once per list ({@link Primitives.TemporalMembers}) with a
     * one-slot "same list instance" cache: consecutive rows holding the same list (a grouped
     * {@code distinct()} hands every row of a group one instance) fold and read it once.
     */
    private static final class RowMembers
    {

        private final Vector bound;

        private final boolean time;

        private @Nullable Object lastList;

        private Primitives.@Nullable TemporalMembers lastSet;

        RowMembers(Vector aBound, boolean aTime)
        {
            bound = aBound;
            time = aTime;
        }


        Primitives.TemporalMembers at(int row)
        {
            TypedValue value = bound.value(row);
            if (value.missing() != null)
            {
                // a missing row is no member set (the empty set)
                return Primitives.TemporalMembers.of(EMPTY_MEMBERS, time);
            }
            Object cell = value.present();
            Primitives.TemporalMembers cached = lastSet;
            if (cell instanceof Collection<?> && cell == lastList && cached != null)
            {
                return cached;
            }
            Primitives.TemporalMembers set = Primitives.TemporalMembers.of(toSet(cell), time);
            if (cell instanceof Collection<?>)
            {
                lastList = cell;
                lastSet = set;
            }
            return set;
        }
    }

    /** {@link #anyElementMembership(Vector, int, boolean, RowElementTest)} without the row. */
    private static BitSet anyElementMembership(Vector probes, int rowCount, boolean negate,
            java.util.function.Predicate<IDataValue> member)
    {
        return anyElementMembership(probes, rowCount, negate, (_, cell) -> member.test(cell));
    }

    /** One element of a row's probe tested against that row's members. */
    @FunctionalInterface
    private interface RowElementTest
    {

        boolean holds(int row, IDataValue element);
    }

    /**
     * Per row: whether ANY element of the probe passes {@code member} (D81d's any-of), negated for
     * {@code not in} — a row holding a list reads each element through the element adapter
     * ({@link ElementwiseLift#element}, a missing element as its missing cell, identity kept), any
     * other row is the one value it holds. An empty list has no member, so {@code not in} fires on
     * it, as {@link Primitives#listMembership} answers.
     */
    private static BitSet anyElementMembership(Vector probes, int rowCount, boolean negate,
            RowElementTest member)
    {
        BitSet out = new BitSet(rowCount);
        DataValueType type = probes.declaredType();
        for (int r = 0; r < rowCount; r++)
        {
            TypedValue probe = probes.value(r);
            boolean any = false;
            if (probe.missing() == null && probe.present() instanceof Collection<?> items)
            {
                for (Object item : net.cumba.corej.core.exec.ListValueGuard.elements(items))
                {
                    if (member.holds(r, ElementwiseLift.element(item, type).cell()))
                    {
                        any = true;
                        break;
                    }
                }
            }
            else
            {
                any = member.holds(r, probe.cell());
            }
            if (negate != any)
            {
                out.set(r);
            }
        }
        return out;
    }


    /**
     * Whether the membership probe {@code e} answers NUMBERS (runbook W2 fold, R5 B-MED-1): a
     * {@code num()}-marked probe, or an element-wise (lifted) value call whose scalar
     * {@code ElementTable} result is {@code number} ({@code abs}, {@code round}, {@code len},
     * {@code year}, …) — over a list each element is that number, so the list probe takes the
     * numeric any-element arm its scalar form's numeric-literal arm mirrors.
     */
    private static boolean isNumberValued(Expr e)
    {
        return "num".equals(markerOf(e)) || (e instanceof Expr.Call call
                && isElementwise(call.name())
                && net.cumba.corej.core.expr.typed.ElementTable.resultType(
                        call.name()) == net.cumba.corej.core.expr.typed.ExprType.Primitive.NUMBER);
    }


    /**
     * Whether {@code e} is an element-wise (lifted) value call over a statically list-shaped value
     * ({@link #isListValuedFunctionCall}'s flag arm) — a list on every row (runbook W2 E5).
     */
    private static boolean isLiftedListCall(Expr e)
    {
        return e instanceof Expr.Call call && !call.args().isEmpty() && isElementwise(call.name())
                && isListValuedFunctionCall(e);
    }


    /**
     * Returns the parsed {@link OperandSubstitutor.Wildcard} when {@code right} is a {@code ${*}}
     * wildcard operand-substitution reference, else {@code null} (a scalar {@code ${VAR}}, a plain
     * reference, a literal list, or an unparseable placeholder all return {@code null} so the
     * caller's other membership paths handle them).
     */
    private static OperandSubstitutor.@Nullable Wildcard wildcardOperand(Expr right)
    {
        if (!(right instanceof Expr.Ref ref) || ref.kind() != OperandKind.WILDCARD_COLUMN)
        {
            return null;
        }
        OperandSubstitutor.ParsedOperand parsed = parseScalarSubstitution(ref.name());
        return parsed instanceof OperandSubstitutor.Wildcard w ? w : null;
    }


    /**
     * Per-row {@code ${*}} membership plan. For each row the matching foreign/local column values
     * are collected (via {@code ValueResolver.resolveWildcardValues}) into a set, then the
     * name-side cell is tested for membership — per {@code evalIsContainedBy}: a missing name never
     * fires; a case-insensitive comparison is the author's, written as a fold on both sides
     * ({@code upper(X) in upper($v)}, SVY OQ6), never a mode of this plan.
     *
     * <p>
     * A driver-free wildcard compiles its column-name pattern once (invariant across rows); a
     * driver-bearing wildcard re-derives the pattern per row from the row's driver cells. A
     * {@link OperandSubstitutor.SubstitutionException} on a driver-bearing pattern propagates,
     * matching the legacy {@code resolveStringList} path.
     * </p>
     */
    private static ExprProgram.BoolPlan wildcardMembershipPlan(ValuePlan nameP,
            OperandSubstitutor.Wildcard wild, boolean negate)
    {
        Pattern compiledPattern = wild.hasDrivers() ? null : compileWildcardPattern(wild);
        return run ->
        {
            Vector v = nameP.eval(run);
            EvaluationContext ctx = run.ctx();
            // ⚠ R-P7 review M3 is HISTORY since 2026-09-21: scan is no longer candidate-aware and
            // an unqualified name never reaches a join (formerly foreign LHS → any-match OR).
            return Primitives.scan(v, run.rowCount(), (dv, r) ->
            {
                List<Object> values = net.cumba.corej.core.exec.ValueResolver
                        .resolveWildcardValues(wild, compiledPattern, ctx, r);
                // ⭐ phase 0 + §2a: MemberSet classifies, so a MissingValue member keeps its
                // IDENTITY (the hand-rolled upper-casing loop that stood here could only carry
                // strings; the case fold it served went with the SVY OQ6 surface).
                Primitives.MemberSet set = Primitives.MemberSet.of(values);
                // D81 (phase 6b): the probe is =='s own per-member decision tree.
                return negate != Primitives.isMember(dv, set);
            });
        };
    }


    /**
     * Compiles the anchored column-name {@link Pattern} for a driver-free wildcard once. Mirrors
     * wildcard-pattern caching: {@code toColumnPattern} only consults the context for driver
     * substitution, so a {@code null} context / row 0 is safe here.
     */
    private static Pattern compileWildcardPattern(OperandSubstitutor.Wildcard wild)
    {
        return OperandSubstitutor.toColumnPattern(wild, null, 0L);
    }


    /**
     * The case fold {@code e} applies when it is a one-argument {@code upper(…)} ({@code true}: to
     * upper case) or {@code lower(…)} ({@code false}), else {@code null}. Since {@code SVY OQ6} (B5
     * S6, 2026-10-16) the two are plain value functions — the case-insensitive membership surface
     * that read {@code isUpperCall} at three places (the probe unwrap, the members' fold flag, an
     * {@code upper("…")} member) is gone; the one reader left is {@link #setTerm}, which
     * constant-folds a {@code upper("…")} member to the function's own answer, as the plain
     * function would compute it.
     */
    private static @Nullable Boolean caseFoldOf(Expr e)
    {
        if (!(e instanceof Expr.Call c) || c.args().size() != 1 || !c.kwargs().isEmpty())
        {
            return null;
        }
        return switch (c.name())
        {
        case "upper" -> Boolean.TRUE;
        case "lower" -> Boolean.FALSE;
        default -> null;
        };
    }


    /**
     * {@code e} when it is a fold the compiler RECOGNISES
     * ({@code PLAN-corej-case-insensitive-compare} CI-Q1 (a)): a one-argument {@code upper(…)} /
     * {@code lower(…)} ({@link #caseFoldOf}) whose argument is {@linkplain #isStaticallyScalar
     * statically scalar} — exactly the argument {@link #valueCallPlan} hands the fold's scalar
     * kernel directly, so reading it through {@link #argumentPlan} is the fold's own read. Any
     * other fold (a {@code $} argument, a list) keeps its plan: its shape is decided on the vector.
     */
    private static Expr.@Nullable Call recognisedFold(Expr e)
    {
        return caseFoldOf(e) != null && isStaticallyScalar(((Expr.Call) e).args().get(0))
                ? (Expr.Call) e
                : null;
    }


    /**
     * ⭐ {@code upper(X) ==|!= "LIT"}, {@code upper(X) ==|!= upper(Y)} (either side the probe;
     * {@code lower} alike) compiled on the folds' RAW arguments
     * ({@code PLAN-corej-case-insensitive-compare} CI-Q1 (a), owner 2026-10-24: <i>"This should
     * avoid to generate a new converted instance on compare."</i>): {@link Primitives#foldEquality}
     * compares per cell through {@link CaseFold}, so no folded vector is built and no folded text
     * below the fast limit. Verdict-identical by construction with the plain comparison of the two
     * folded vectors ({@link #compilePlain}): the same operand reads ({@link #argumentPlan}, the
     * fold's own — never {@code operandPlan(X,
     * true)} reached differently), the same evaluation order, no numeric mode and no column-type
     * gate (a fold is a computed STRING vector, which neither reaches). The other side is read as
     * written when it is a string literal (stage A holds it in the fold's case) or a same-fold call
     * the compiler does not recognise ({@code upper($y)}: its folded vector). Any other shape — the
     * opposite fold, a column, a {@code $} binding (stage A's CI-Q7 load error), a number — is
     * {@code null}: today's plan.
     */
    private static ExprProgram.@Nullable BoolPlan compileFoldEquality(Expr.Binary b)
    {
        Expr.Call leftFold = recognisedFold(b.left());
        boolean probeLeft = leftFold != null;
        Expr.Call probe = probeLeft ? leftFold : recognisedFold(b.right());
        if (probe == null)
        {
            return null;
        }
        Expr other = probeLeft ? b.right() : b.left();
        boolean upper = Boolean.TRUE.equals(caseFoldOf(probe));
        ValuePlan otherP;
        boolean otherRaw;
        if (other instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING)
        {
            otherP = valuePlan(other);
            otherRaw = false;
        }
        else if (Boolean.valueOf(upper).equals(caseFoldOf(other)))
        {
            Expr.Call otherFold = recognisedFold(other);
            otherRaw = otherFold != null;
            otherP = otherFold != null ? argumentPlan(otherFold.args().get(0)) : valuePlan(other);
        }
        else
        {
            return null;
        }
        ValuePlan xP = argumentPlan(probe.args().get(0));
        boolean raw = otherRaw;
        boolean negate = b.op() == Expr.BinOp.NEQ;
        return run ->
        {
            Vector xv;
            Vector ov;
            if (probeLeft)
            {
                xv = xP.eval(run);
                ov = otherP.eval(run);
            }
            else
            {
                ov = otherP.eval(run);
                xv = xP.eval(run);
            }
            if (xv == null || ov == null)
            {
                return new BitSet();
            }
            return Primitives.foldEquality(xv, ov, raw, upper, run.rowCount(), negate);
        };
    }


    /**
     * ⭐ {@code upper(X) [not] in ["A", …]} and {@code upper(X) [not] in upper(L)} ({@code lower}
     * alike) compiled on the fold's RAW argument (CI-Q1 (a)): the members as written — a list
     * literal of string literals only (stage A holds each in the fold's case), or the right side's
     * own folded member vector ({@code upper(L)}, folded once per run as before) — probed through
     * {@link CaseFold.Members}, so no folded probe vector is built. Verdict-identical with the
     * membership of the folded probe: the literal arm is {@link #buildSet}'s set for that literal
     * (no numeric, temporal or wildcard arm can claim it, and the character gate stays out of it as
     * it does for a computed fold), the call arm {@link #boundMembership}'s scalar-probe decision.
     * Any other right side is {@code null}: today's plan.
     */
    private static ExprProgram.@Nullable BoolPlan compileFoldMembership(Expr.Binary b,
            boolean negate)
    {
        Expr.Call probe = recognisedFold(b.left());
        if (probe == null)
        {
            return null;
        }
        boolean upper = Boolean.TRUE.equals(caseFoldOf(probe));
        Expr right = b.right();
        List<String> literal = plainStringMembers(right);
        if (literal == null && !Boolean.valueOf(upper).equals(caseFoldOf(right)))
        {
            return null;
        }
        ValuePlan xP = argumentPlan(probe.args().get(0));
        if (literal != null)
        {
            CaseFold.Members members = CaseFold.Members.ofStrings(literal, upper);
            return run ->
            {
                Vector xv = xP.eval(run);
                return Primitives.foldMembership(xv, members, run.rowCount(), negate);
            };
        }
        ValuePlan membersP = valuePlan(right);
        return run ->
        {
            Vector xv = xP.eval(run);
            Vector members = membersP.eval(run);
            return Primitives.foldMembership(xv, members, upper, run.rowCount(), negate);
        };
    }


    /**
     * The members of a non-empty list literal whose every member is a string literal, as written —
     * {@link #literalMembers}' texts for that shape — or {@code null} for any other right side.
     */
    private static @Nullable List<String> plainStringMembers(Expr right)
    {
        if (!(right instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.LIST)
        {
            return null;
        }
        List<Expr> items = listItems(lit);
        if (items.isEmpty())
        {
            return null;
        }
        List<String> out = new ArrayList<>(items.size());
        for (Expr item : items)
        {
            if (!(item instanceof Expr.Lit m) || m.kind() != Expr.LitKind.STRING)
            {
                return null;
            }
            out.add((String) m.value());
        }
        return out;
    }


    private static ExprProgram.BoolPlan compileComparison(Expr.Binary b)
    {
        // ⭐ PLAN-dynamic-column-functions §2.1 (Q10): str(A) ==/!= str(B) is no longer
        // intercepted here. str is a registered conversion (TextFunctions.str) publishing the very
        // text the retired STR_MARKER's type-insensitive fold compared, so the comparison below —
        // two STRING vectors, no family, no numeric mode — answers as the marker did
        // (DynamicColumnFunctionsTest pins it against the marker's own computation).
        String lt = markerOf(b.left());
        String rt = markerOf(b.right());
        Expr li = untag(b.left());
        Expr ri = untag(b.right());

        // Unified boolean surface: a boolean callable compared to true/false (or to another boolean
        // callable) is a boolean condition, not a value comparison. `f() == true` behaves as `f()`,
        // `f() == false` as `not f()` (true = all-1 vector, false = all-0), realised at the
        // BoolPlan level so it works for EVERY boolean callable — registered functions and the
        // hard-coded *exists*/group operators (no boolean OPERATION is left since wave 4b).
        // A value operand (a plain column, a value function) is unaffected.
        if (b.op() == Expr.BinOp.EQ || b.op() == Expr.BinOp.NEQ)
        {
            if (isBoolLiteral(ri) && isBooleanCall(li))
            {
                return boolEqLiteral(compileBool(li), boolLiteralOf(ri), b.op());
            }
            if (isBoolLiteral(li) && isBooleanCall(ri))
            {
                return boolEqLiteral(compileBool(ri), boolLiteralOf(li), b.op());
            }
            if (isBooleanCall(li) && isBooleanCall(ri))
            {
                return boolEqBool(compileBool(li), compileBool(ri), b.op());
            }
        }

        if (b.op() == Expr.BinOp.EQ || b.op() == Expr.BinOp.NEQ)
        {
            // ⭐ PLAN-corej-case-insensitive-compare CI-Q1 (a): upper(X) ==|!= an in-case literal /
            // upper(Y) runs on X (and Y) itself, no folded vector (compileFoldEquality)
            ExprProgram.BoolPlan recognised = compileFoldEquality(b);
            if (recognised != null)
            {
                return recognised;
            }
        }
        String family = family(lt, rt);
        // Phase 8a: a num()-marked operand on either side forces numeric-mode equality. Since R10
        // the marker is a CONVERSION and the operand plan below already publishes DOUBLE cells, so
        // on the plain column route numeric mode would also be entered via isNumericTypedCell.
        // ⚠ R2-4 (review round 2): the old note here justified keeping the flag by
        // `ScalarSemantics.equalsNumericAware`, which D121 DELETED — so the stated reason named a
        // method that no longer exists. The live reason, re-derived: numeric mode in
        // Primitives.equalsTypedAware is `forceNumeric || isNumericTypedCell(dv)
        // || isNumberPayload(target)`, and on the AFFIX route neither of the other two triggers
        // can fire — prefix/suffix are char-in/char-out, so the cut always publishes text, and a
        // per-row column on the right is CELL-BACKED, which is what keeps it out of
        // isNumberPayload; its type is beside the point (`num(TSREF)` publishes DOUBLE and is
        // still not a Number payload). `forceNumeric` is therefore
        // the ONLY way into numeric mode for `num(prefix(X, 2)) != "7"` and for
        // `prefix(X, 2) != num(TSREF)`. Pinned by AbsentColumnFoldTest's num()-tagged affix block
        // (Fix #149), not belt-and-braces.
        boolean numTag = "num".equals(lt) || "num".equals(rt);
        Expr.BinOp op = b.op();

        // EC-43: one shared target plan for EQ/NEQ, all four ORDER ops and the date families.
        // R10: only the MODE tag is stripped for the plans — a num() conversion stays in the
        // operand and compiles (operandPlan's conversion branch) to a per-cell parse publishing
        // DOUBLE, so `num(X) == 10` compares an actual numeric value instead of relying on the
        // erased-tag + forceNumeric mechanism that R1's hard-NaN contract had quietly disarmed.
        Expr lp = stripModeTag(b.left());
        Expr rp = stripModeTag(b.right());
        // DS-D1: only the date / time families read a collected value's object (compareCells /
        // compareTimeCells); the affix != route below compares text, so it admits none
        boolean collectedRoute = ("date".equals(family) || "time".equals(family))
                && !(op == Expr.BinOp.NEQ && isAffixCall(li));
        ValuePlan leftP = collectedRoute ? admittedPlan(lp, true) : operandPlan(lp, true);
        // Affix-compare RHS (Phase 5): both EQ and NEQ resolve the RHS through the generic
        // valuePlan (value position), so `prefix(X,2) == REF` reads REF as a per-row column /
        // $-var identical to the != form and to plain ==. A quoted-literal RHS (`== "FA"`) still
        // folds to a ConstVector via valuePlan, matching the form the retired converter emitted,
        // so rules it converted evaluate as they did.
        ValuePlan rightP = collectedRoute ? admittedPlan(rp, false) : valuePlan(rp);
        // Phase 3 (R4/R9) — the column-type gate's statically-known side kinds: a numeric literal
        // or num() conversion sets a NUMERIC expectation, a string literal a CHARACTER one;
        // everything else stays unknown so a $-ref / computed / absent operand never gates the
        // other side (§10 F9).
        ColumnTypeGate.Kind lStatic = staticKind(lp);
        ColumnTypeGate.Kind rStatic = staticKind(rp);

        // EC-49 (Fix #148): an affix NEQ fires on an empty left operand, exactly like every other
        // negative leaf. The `Primitives.nonEmpty(lv)` mask that used to sit here was the engine's
        // last operator-level exception to the absent-column contract, and both justifications
        // written for it were false — see register §45. `not empty(X)` is the author's opt-out, and
        // it now actually does something for this family.
        //
        // The interception itself SURVIVES the mask: family() falls back to the RIGHT operand's
        // type tag, so without this branch `prefix(X, 4) != date(D)` would route into compileDate.
        // That would be a type-dispatch change, which this is not.
        //
        // Fix #149: the forceNumeric argument is `numTag`, not the hard-coded `false` Fix #148
        // inherited from the masked branch. prefix/suffix are char-in, char-out — a number is
        // coerced to text BEFORE the cut — so `prefix(num(X), 2) != Y` is and stays a STRING
        // comparison (tagOf only matches a ONE-argument tag call, so an affix call carries no tag
        // and numTag is false there). The way an author asks for a numeric verdict is to tag the
        // comparison instead: `num(prefix(X, 2)) != Y` or `prefix(X, 2) != num(Y)`. untag() exposes
        // the inner affix call to isAffixCall, so those are exactly the shapes that reached this
        // branch and had their num() thrown away — the idiom the tag exists for was the one broken.
        // EQ never had the defect (it falls through to the switch below, which already passes
        // numTag), so this also makes the affix EQ/NEQ pair complementary again.
        if (op == Expr.BinOp.NEQ && isAffixCall(li))
        {
            return compilePlain(op, leftP, rightP, numTag, lStatic, rStatic);
        }

        return switch (family)
        {
        case "date" -> compileDate(op, leftP, rightP);
        case "time" -> compileTime(op, leftP, rightP);
        case "duration" -> compileDuration(op, lp, rp, leftP, rightP);
        case "date_part" -> compileDatePart(op, leftP, rightP, false);
        case "time_part" -> compileDatePart(op, leftP, rightP, true);
        default -> compilePlain(op, leftP, rightP, numTag, lStatic, rStatic);
        };
    }


    /**
     * The statically-known {@link ColumnTypeGate.Kind} of a comparison operand: a numeric literal,
     * a {@code num(...)} conversion or an arithmetic expression (phase 3d — {@code number × number
     * → number}, D83) is NUMERIC, a string literal CHARACTER, anything else unknown ({@code null}).
     */
    private static ColumnTypeGate.@Nullable Kind staticKind(Expr e)
    {
        if (e instanceof Expr.Binary bin && isValueBinary(bin.op()))
        {
            // An arithmetic side states the numeric expectation the fused shapes used to state
            // through their own requireNumericRead on the compared column; a substitution side
            // is a STRING (runbook W1b SX).
            return isArith(bin.op()) ? ColumnTypeGate.Kind.NUMERIC : ColumnTypeGate.Kind.CHARACTER;
        }
        if ("num".equals(conversionOf(e)))
        {
            // Only num() declares a static kind: a date()/time() conversion routes to its own
            // comparison family and never reaches the plain gate, and letting it imply a kind
            // here would newly gate the OTHER side of a comparison — a phase-3c question, not
            // a 3b one.
            return ColumnTypeGate.Kind.NUMERIC;
        }
        if (e instanceof Expr.Lit lit)
        {
            return switch (lit.kind())
            {
            case NUMBER -> ColumnTypeGate.Kind.NUMERIC;
            case STRING -> ColumnTypeGate.Kind.CHARACTER;
            default -> null;
            };
        }
        return null;
    }


    /** Whether {@code e} is a {@code true}/{@code false} literal operand. */
    private static boolean isBoolLiteral(Expr e)
    {
        return e instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.BOOL;
    }


    /**
     * The primitive value of a {@code true}/{@code false} literal (caller has checked it is one).
     */
    private static boolean boolLiteralOf(Expr e)
    {
        return (boolean) ((Expr.Lit) e).value();
    }


    /**
     * Whether {@code e} is a boolean-valued call usable as a condition: a registered
     * {@link FunctionKind#BOOLEAN} function — since phase 7 that includes the compiler-dispatched
     * boolean calls, declared with {@code fn == null} by
     * {@code net.cumba.corej.core.expr.eval.spi.CompilerDispatchedCalls}, so the registry is the
     * ONE authority (the hand-mirrored {@code HARDCODED_BOOLEAN_CALLS} set is retired). No inline
     * operation is boolean-valued since wave 4b retired {@code domain_is_custom}, the last one (and
     * the boolean-operation bridge with it). A value operand (column ref, value function) returns
     * {@code false} so its {@code == true/false} comparison keeps the ordinary value-equality
     * semantics.
     */
    private static boolean isBooleanCall(Expr e)
    {
        if (!(e instanceof Expr.Call c))
        {
            return false;
        }
        FunctionDescriptor d = FunctionRegistry.descriptorAccepting(c.name(), c.args().size());
        return d != null && d.kind() == FunctionKind.BOOLEAN;
    }


    /**
     * {@code <bool> == true} / {@code <bool> != false} are the boolean plan itself;
     * {@code <bool> ==
     * false} / {@code <bool> != true} are its complement.
     */
    private static ExprProgram.BoolPlan boolEqLiteral(ExprProgram.BoolPlan bp, boolean literal,
            Expr.BinOp op)
    {
        boolean isEquals = op == Expr.BinOp.EQ;
        // identity for `== true` / `!= false`; complement for `== false` / `!= true`.
        return isEquals == literal ? bp : invert(bp);
    }


    /**
     * {@code <bool> == <bool>} is the per-row XNOR (rows where the two verdicts agree); {@code !=}
     * is the XOR (rows where they differ).
     */
    private static ExprProgram.BoolPlan boolEqBool(ExprProgram.BoolPlan left,
            ExprProgram.BoolPlan right, Expr.BinOp op)
    {
        boolean wantEqual = op == Expr.BinOp.EQ;
        return run ->
        {
            BitSet result = (BitSet) left.eval(run).clone();
            result.xor(right.eval(run));
            if (wantEqual)
            {
                result.flip(0, run.rowCount());
            }
            return result;
        };
    }


    /** A {@code prefix(x, n)} / {@code suffix(x, n)} affix-substring call (two args, no kwargs). */
    private static boolean isAffixCall(Expr e)
    {
        return e instanceof Expr.Call c && c.kwargs().isEmpty() && c.args().size() == 2
                && ("prefix".equals(c.name()) || "suffix".equals(c.name()));
    }


    private static ExprProgram.BoolPlan compileDate(Expr.BinOp op, ValuePlan leftP,
            ValuePlan rightP)
    {
        int direction = dateDirection(op);
        boolean orEqual = dateOrEqual(op);
        boolean negate = op == Expr.BinOp.NEQ;
        return run ->
        {
            Vector lv = leftP.eval(run);
            Vector rv = rightP.eval(run);
            return Primitives.dateComparison(lv, rv, run.rowCount(), direction, orEqual, negate);
        };
    }


    /**
     * The {@code time}-family comparison (phase 3b, SPEC §5.2 for the {@code time} type): reached
     * only through a {@code time()} conversion on either side, so it has zero shipped users until
     * the phase-3c corpus rewrite spells one.
     */
    private static ExprProgram.BoolPlan compileTime(Expr.BinOp op, ValuePlan leftP,
            ValuePlan rightP)
    {
        int direction = dateDirection(op);
        boolean orEqual = dateOrEqual(op);
        boolean negate = op == Expr.BinOp.NEQ;
        return run ->
        {
            Vector lv = leftP.eval(run);
            Vector rv = rightP.eval(run);
            return Primitives.timeComparison(lv, rv, run.rowCount(), direction, orEqual, negate);
        };
    }


    /**
     * The {@code duration}-family comparison (runbook W1b DO, {@code PLAN-engine-gap-dur-order}
     * §5): reached through a {@code duration(…)} marker on either side or a
     * {@code duration_between} hull operand — the family is selected HERE, at compile time, by the
     * written marker, never by a cell's content (§6.1 Q3).
     */
    private static ExprProgram.BoolPlan compileDuration(Expr.BinOp op, Expr left, Expr right,
            ValuePlan leftP, ValuePlan rightP)
    {
        int direction = dateDirection(op);
        boolean orEqual = dateOrEqual(op);
        boolean negate = op == Expr.BinOp.NEQ;
        return run ->
        {
            Vector lv = leftP.eval(run);
            Vector rv = rightP.eval(run);
            return Primitives.durationComparison(lv, rv, run.rowCount(), direction, orEqual, negate,
                    isDurationCarrier(left, run.ctx()), isDurationCarrier(right, run.ctx()));
        };
    }


    /**
     * Whether {@code e} is {@code duration_between}'s own result — the call written in place,
     * inside a {@code duration(…)} marker, or a {@code $} binding holding either — so the family's
     * {@code lower/upper} carrier positions on that side (runbook W1b fold, R5 B-L1: the carrier is
     * never read from a data cell, where it is no duration). Read per run, because only the run's
     * context knows what a {@code $} name is bound to (G1: bound ≡ inline).
     */
    static boolean isDurationCarrier(Expr e, EvaluationContext ctx)
    {
        Expr current = e;
        for (int depth = 0; depth < BINDING_CHAIN_LIMIT; depth++)
        {
            if (current instanceof Expr.Call call && DURATION_BETWEEN.equals(call.name())
                    && call.args().size() == 2 && call.kwargs().isEmpty())
            {
                return true;
            }
            if (isDurationMarker(current))
            {
                current = ((Expr.Call) current).args().get(0);
            }
            else if (current instanceof Expr.Ref ref && ref.kind() == OperandKind.OPERATION_REF
                    && ctx.getVariables().get(ref.name()) instanceof BindingValue bound)
            {
                current = bound.binding().expression();
            }
            else
            {
                return false;
            }
        }
        return false;
    }


    private static ExprProgram.BoolPlan compileDatePart(Expr.BinOp op, ValuePlan leftP,
            ValuePlan rightP, boolean isTimePart)
    {
        if (op != Expr.BinOp.EQ && op != Expr.BinOp.NEQ)
        {
            throw unsupported("date_part/time_part comparisons support only == and !=");
        }
        boolean negate = op == Expr.BinOp.NEQ;
        return run ->
        {
            Vector lv = leftP.eval(run);
            Vector rv = rightP.eval(run);
            return Primitives.datePartComparison(lv, rv, run.rowCount(), isTimePart, negate);
        };
    }


    /**
     * Plain-family comparison. Phase 3 (PLAN-column-type-conformance, R4/R5/R9): both shapes run
     * the column-type gate per evaluation, once the operands have resolved against the concrete
     * table — {@code ==}/{@code !=} require the two sides' kinds to agree wherever both are known
     * ({@link ColumnTypeGate#requireAgreedEquality}); the four order operators are numeric per se,
     * so each side that is a resolved column must be numeric regardless of the other. The gate
     * fires only for named {@link ColumnVector}s (§10 F9) — a {@code num()} conversion compiles to
     * a {@code ComputedVector} and therefore satisfies it structurally.
     *
     * <p>
     * An order operator between two <em>statically</em> non-numeric operands (string, date, time or
     * duration, none of them marked — {@link #isUnmarkedComparison}) never reaches this method: it
     * is the load error {@code StageAErrorKind.UNTAGGED_TEXT_ORDERING} ({@code SVY
     * OQ5}), because this numeric route would answer it silently. A column operand is typed at
     * stage B, where the gate below refuses a non-blank Char column.
     * </p>
     */
    private static ExprProgram.BoolPlan compilePlain(Expr.BinOp op, ValuePlan leftP,
            ValuePlan rightP, boolean forceNumeric, ColumnTypeGate.@Nullable Kind lStatic,
            ColumnTypeGate.@Nullable Kind rStatic)
    {
        if (op == Expr.BinOp.EQ || op == Expr.BinOp.NEQ)
        {
            boolean negate = op == Expr.BinOp.NEQ;
            return run ->
            {
                Vector lv = leftP.eval(run);
                Vector rv = rightP.eval(run);
                ColumnTypeGate.requireAgreedEquality(lv, rv, lStatic, rStatic);
                // C86 (CTC R4, PLAN-corej-typed-number-carriers TN-3): a computed operand judged by
                // its declared definite kind, once per (rule, dataset) — D35. ⚠ Also when num()
                // is the OTHER side (terminal review M1): num() converts its own operand, never
                // the opposite one, so colref("CHARCOL") == num(Y) is the same mismatch as the
                // authored CHARCOL == num(Y)
                ColumnTypeGate.requireAgreedComputedKind(lv, rv, lStatic, rStatic);
                return Primitives.equality(lv, rv, run.rowCount(), negate, false, false,
                        forceNumeric);
            };
        }
        int direction = numDirection(op);
        boolean orEqual = op == Expr.BinOp.GE || op == Expr.BinOp.LE;
        return run ->
        {
            Vector lv = leftP.eval(run);
            Vector rv = rightP.eval(run);
            ColumnTypeGate.requireNumericRead(lv, "an order comparison");
            ColumnTypeGate.requireNumericRead(rv, "an order comparison");
            // TN-3: the same check in the order arm (P0-M measured computed text reaching it
            // un-gated); it fires only with exactly one static side — a num() side included
            // (review M1)
            ColumnTypeGate.requireAgreedComputedKind(lv, rv, lStatic, rStatic);
            return Primitives.comparison(lv, rv, run.rowCount(), direction, orEqual);
        };
    }


    /**
     * The quantifier family {@code any} / {@code all} / {@code none}, dispatched on the argument's
     * shape ({@code PLAN-elementwise-boolean-predicates} §3.4 / §3.8, runbook W1a EB2): C8's
     * {@code joined(<condition>)} keeps its fused real-row plan ({@link #compileJoinedQuantifier},
     * its refusals included); an element-wise predicate call ({@code is_valid_date(values([X,
     * Y]))}) or a {@code $} reference is the <b>element arm</b> — the argument's answer is
     * evaluated ({@link AnswerPlan}, or the binding's {@link Vector}) and folded per row by
     * {@link BoolListVector#reduce}: a {@link BoolListVector} element-wise, a scalar answer as the
     * singleton P6 rules ({@code any(b) = all(b) = b}, {@code none(b) = not b}); a binding whose
     * vector is neither is the P5 rule ERROR (D35). An inline condition ({@link #isConditionExpr})
     * is the singleton its binding is (W1a fold, R5 review B MED-1). Any other argument is refused
     * here as stage A refuses it (P5).
     */
    private static ExprProgram.BoolPlan compileQuantifier(Expr.Call c)
    {
        net.cumba.corej.core.exec.JoinedRowFold.Quantifier quantifier = Objects
                .requireNonNull(net.cumba.corej.core.exec.JoinedRowFold.quantifier(c.name()));
        Expr arg = c.args().size() == 1 && c.kwargs().isEmpty() ? c.args().get(0) : null;
        if (arg instanceof Expr.Call joined
                && net.cumba.corej.core.exec.JoinedRowFold.JOINED.equals(joined.name()))
        {
            return compileJoinedQuantifier(c);
        }
        if (arg instanceof Expr.Call call && isElementwisePredicate(call))
        {
            AnswerPlan answer = predicateAnswerPlan(call);
            return run -> reduceAnswer(quantifier, answer.eval(run), run.rowCount());
        }
        if (arg != null && isConditionExpr(arg))
        {
            // R5 review B MED-1 (coordinator decision: add the arm): an inline condition — a
            // parenthesised comparison, a scalar predicate, not / and / or — is the P6 singleton,
            // exactly as the binding holding it is (reduceBoundAnswer); stage A admits both
            // spellings by shape (isPredicateAnswerShape, D16)
            ExprProgram.BoolPlan condition = compileBool(arg);
            return run -> singleton(quantifier, condition.eval(run), run.rowCount());
        }
        if (arg instanceof Expr.Ref ref && ref.kind() == OperandKind.OPERATION_REF)
        {
            ValuePlan bound = valueRefPlan(ref.name());
            String binding = ref.name();
            String name = c.name();
            return run -> reduceBoundAnswer(quantifier,
                    Objects.requireNonNull(bound.eval(run), "a value reference has a vector"),
                    binding, name, run.rowCount());
        }
        throw unsupported(BoolListVector.quantifierArgumentHint(c.name()));
    }


    /** The element arm's fold of a predicate's answer (a list element-wise, a scalar as P6). */
    private static BitSet reduceAnswer(
            net.cumba.corej.core.exec.JoinedRowFold.Quantifier quantifier, @Nullable Object answer,
            int rowCount)
    {
        if (answer instanceof BoolListVector list)
        {
            return list.reduce(quantifier, rowCount);
        }
        // a scalar verdict (or an unresolved operand: the predicate's answer is false everywhere)
        return singleton(quantifier, answer instanceof BitSet b ? b : new BitSet(), rowCount);
    }


    /**
     * The element arm over a {@code $} binding's vector: a {@link BoolListVector} (a lifted
     * predicate over a list, P7), a per-row condition answer (a {@code BOOLEAN} computed vector of
     * {@link Boolean}s — a condition or scalar-predicate binding, the singleton P6), else the P5
     * rule ERROR — never a guess over cells (D36: a boolean column may be missing).
     */
    private static BitSet reduceBoundAnswer(
            net.cumba.corej.core.exec.JoinedRowFold.Quantifier quantifier, Vector v, String binding,
            String quantifierName, int rowCount)
    {
        if (v instanceof BoolListVector list)
        {
            return list.reduce(quantifier, rowCount);
        }
        if (v instanceof ComputedVector && v.declaredType() == DataValueType.BOOLEAN)
        {
            BitSet verdict = new BitSet(rowCount);
            for (int row = 0; row < rowCount; row++)
            {
                TypedValue answer = v.value(row);
                if (answer.missing() == null && answer.present() instanceof Boolean b)
                {
                    if (b)
                    {
                        verdict.set(row);
                    }
                }
                else
                {
                    throw new RuleDefinitionException(BoolListVector.boundArgumentError(
                            quantifierName, binding, "a missing boolean at row " + (row + 1)));
                }
            }
            return singleton(quantifier, verdict, rowCount);
        }
        throw new RuleDefinitionException(BoolListVector.boundArgumentError(quantifierName, binding,
                "a value of type " + v.declaredType()));
    }


    /**
     * P6: {@code any(b) = all(b) = b}, {@code none(b) = not b} — a new set, never the cached one.
     */
    private static BitSet singleton(net.cumba.corej.core.exec.JoinedRowFold.Quantifier quantifier,
            BitSet verdict, int rowCount)
    {
        BitSet out = (BitSet) verdict.clone();
        if (quantifier == net.cumba.corej.core.exec.JoinedRowFold.Quantifier.NONE)
        {
            out.flip(0, rowCount);
        }
        return out;
    }


    /**
     * The {@link AnswerPlan} of a registered BOOLEAN predicate call outside the Check's registry
     * tail — the quantifiers' element arm and a predicate binding (P7): the same binding, operand
     * compilation and function the tail uses ({@link #registryAnswerPlan}), so the two spellings
     * are one plan.
     */
    static AnswerPlan predicateAnswerPlan(Expr.Call c)
    {
        FunctionDescriptor descriptor = FunctionRegistry.descriptor(c.name());
        if (descriptor == null || descriptor.kind() != FunctionKind.BOOLEAN)
        {
            throw unsupported("'" + c.name() + "' is not a boolean predicate");
        }
        List<@Nullable Expr> bound;
        try
        {
            bound = ArgumentBinder.bind(descriptor, c);
        }
        catch (ExpressionException ex)
        {
            throw unsupported(messageOf(ex));
        }
        // No rejectLiteralColumnArguments here: only the element-wise BOOLEAN descriptors of
        // BuiltinFunctions.predicate(...) reach this plan, and none of their parameters (x,
        // negative) is a column reference the check reads (CJ-2 C24).
        EvalFunction fn = descriptor.fn();
        if (fn == null || bound.isEmpty())
        {
            throw unsupported("'" + c.name() + "' has no value operand to lift");
        }
        return registryAnswerPlan(c, bound, fn);
    }

    /**
     * The two registry length functions and the dispatched one that take {@code unit=} /
     * {@code encoding=} (BL1).
     */
    private static final Set<String> BYTE_LENGTH_FUNCTIONS = Set.of("len", "max_value_length");

    /**
     * Runbook W1b BL1 (coordinator decision, W2 R2): the default encoding of a byte count is
     * resolved by the COMPILER into the {@code encoding} operand — the evaluated table's own
     * {@code Encoding} metadata ({@code extract_metadata("encoding")}), missing when the table
     * declares none or {@code MIXED} — so the registry kernel reads its arguments only and stays
     * pure for the element-wise lift E5 flags {@code len} with in W2. {@code null} for any other
     * absent slot (the implementation's documented default applies).
     */
    private static @Nullable ValuePlan tableEncodingOperand(@Nullable FunctionDescriptor descriptor,
            List<@Nullable Expr> bound, int slot)
    {
        if (descriptor == null || !BYTE_LENGTH_FUNCTIONS.contains(descriptor.name()))
        {
            return null;
        }
        List<Parameter> params = descriptor.parameters();
        if (slot >= params.size()
                || !net.cumba.corej.core.expr.eval.spi.BuiltinFunctions.ENCODING_PARAMETER
                        .equals(params.get(slot).name()))
        {
            return null;
        }
        int unitSlot = -1;
        for (int i = 0; i < params.size(); i++)
        {
            if (net.cumba.corej.core.expr.eval.spi.BuiltinFunctions.UNIT_PARAMETER
                    .equals(params.get(i).name()))
            {
                unitSlot = i;
            }
        }
        if (unitSlot < 0 || unitSlot >= bound.size()
                || !(bound.get(unitSlot) instanceof Expr.Lit unit
                        && unit.kind() == Expr.LitKind.STRING
                        && net.cumba.corej.core.expr.eval.spi.BuiltinFunctions.UNIT_BYTES
                                .equals(unit.value())))
        {
            return null; // characters: no encoding needed
        }
        // PLAN-bugfix-engine-define JB (T14): a bare qualified operand J.X measures J's bytes, so
        // its default charset is J's declared Encoding; a bare primary column or a compound
        // argument (its bytes are no longer one column's cells) keeps the evaluated table's.
        String qualifier = !bound.isEmpty() && bound.get(0) instanceof Expr.Ref measured
                && measured.kind() == OperandKind.DOTTED_REF ? qualifierOf(measured.name()) : null;
        return run ->
        {
            // NF §1: no encoding is the computed missing (the byte count is then unknowable)
            String encoding = encodingFor(run.ctx(), qualifier);
            return encoding == null ? ConstVector.computedMissing() : ConstVector.of(encoding);
        };
    }


    /** The qualifier of a dotted operand name ({@code J.X} → {@code J}), or {@code null}. */
    private static @Nullable String qualifierOf(@Nullable String name)
    {
        if (name == null)
        {
            return null;
        }
        int dot = name.indexOf('.');
        return dot > 0 ? name.substring(0, dot) : null;
    }


    /**
     * The default charset of a byte count: for a qualified operand whose join is present, the
     * joined dataset's declared {@code Encoding} ({@link JoinLookup#declaredEncoding},
     * {@code PLAN-bugfix-engine-define} JB) — {@code null}, a missing byte count, when it declares
     * none (B3 review LOW-1, the coordinator's ruling by precedent D72 / BL1: a column with no
     * declared charset gives a missing byte count; the primary's charset is never borrowed for
     * another file's bytes); a Child parent or RELREC domain answers its own table's declared
     * {@code Encoding} where the view can reach it. For an unqualified operand, or a qualifier that
     * is not a join of the view (a {@code domain=} naming the primary's own domain), the evaluated
     * table's ({@link #tableEncoding}).
     */
    static @Nullable String encodingFor(EvaluationContext ctx, @Nullable String qualifier)
    {
        if (qualifier != null)
        {
            JoinLookup lookup = ctx.joins().get(qualifier);
            if (lookup != null)
            {
                return lookup.declaredEncoding();
            }
        }
        return tableEncoding(ctx);
    }


    /**
     * The evaluated table's declared decode charset ({@code Encoding}, PLAN-provider-encoding-
     * metadata), or {@code null} when it declares none; {@code MIXED} is handed through as the name
     * it is (the kernel reads it as "no single charset").
     */
    static @Nullable String tableEncoding(EvaluationContext ctx)
    {
        Object value = ctx.getTable().getMetaData().getMetaData("Encoding");
        return value == null ? null : value.toString();
    }


    /**
     * Runbook W2 DI1 ({@code PLAN-engine-gap-dict-unsupported} §4.1): a
     * {@code valid_external_dictionary_hierarchy} call reads its dictionary at the levels of the
     * two columns it names — derived HERE, at load, from the columns' names
     * ({@code DictionaryFunctions.hierarchyLevelOf}: {@code --DECOD} is the PT, {@code --SOCCD} the
     * SOC code, …), child and parent alike, and bound into the function once — the function the
     * descriptor publishes ({@code DictionaryFunctions.LevelScoped#atLevels}, R5 PB-L3), never a
     * hard-wired method beside it. A column whose name maps to no level is the rule's load error
     * since runbook W4 DI2 ({@code DictionaryFunctions.checkLevels}, the loader's seam). Every
     * other function is returned as is.
     */
    private static EvalFunction hierarchyLevelsBound(List<@Nullable Expr> bound, EvalFunction fn)
    {
        if (!(fn instanceof net.cumba.corej.core.exec.DictionaryFunctions.LevelScoped scoped)
                || bound.size() < 2)
        {
            return fn;
        }
        String childLevel = net.cumba.corej.core.exec.DictionaryFunctions
                .hierarchyLevelOfArgument(bound.get(0));
        String parentLevel = net.cumba.corej.core.exec.DictionaryFunctions
                .hierarchyLevelOfArgument(bound.get(1));
        return scoped.atLevels(childLevel, parentLevel);
    }


    /**
     * The registry tail's evaluation of a BOOLEAN predicate with at least one parameter: the value
     * operand at parameter 0 ({@code operandPlan}, the availability gate's unusable-answer wrap),
     * the other arguments as values, the function applied per run — the kernel's {@link BitSet} or,
     * for an element-wise predicate over a list, its {@link BoolListVector}. An element-wise
     * predicate over a <b>statically scalar</b> operand is called through its kernel
     * ({@link ElementwiseLift#kernelOf}), as {@link #valueCallPlan} does for a lifted value
     * function: the hot scalar path pays nothing for the lift.
     */
    private static AnswerPlan registryAnswerPlan(Expr.Call c, List<@Nullable Expr> bound,
            EvalFunction registered)
    {
        String name = c.name();
        // every caller binds a value operand (predicateAnswerPlan refuses an empty binding, the
        // Check tail reaches here only with one): an absent one is a defect, named here
        Expr value = Objects.requireNonNull(bound.get(0),
                () -> "'" + name + "' reached the registry tail without a value operand");
        EvalFunction fn = hierarchyLevelsBound(bound,
                allStaticallyScalar(bound) ? ElementwiseLift.kernelOf(registered) : registered);
        // The availability gate's argument is evaluated as is: a provider's "answered but unusable"
        // signal passes through it to the runner, which names the cause (X-1 below).
        // DS-D1: the date predicates read a collected value's object before its text
        boolean collectedReader = COLLECTED_READERS.contains(name);
        ValuePlan arg0 = collectedReader ? admittedPlan(value, true) : operandPlan(value, true);
        if (collectedReader && bound.size() > 1 && bound.get(1) != null)
        {
            // the direct form's format= is a literal of the vocabulary: the load error here
            Expr format = bound.get(1);
            CollectedDates.requireFormat(name,
                    format instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING
                            ? String.valueOf(lit.value())
                            : null);
        }
        List<@Nullable ValuePlan> rest = new ArrayList<>(Math.max(0, bound.size() - 1));
        FunctionDescriptor descriptor = FunctionRegistry.descriptor(name);
        for (int i = 1; i < bound.size(); i++)
        {
            Expr arg = bound.get(i);
            // A null slot is an optional parameter left absent: the implementation receives null
            // at its position and applies its documented default (the retired arity overload).
            rest.add(arg == null ? tableEncodingOperand(descriptor, bound, i)
                    : isFlagExpressionAtPerCallParameter(descriptor, i, arg)
                            ? datasetLevelFlagPlan(arg, perCallFlagDefault(descriptor, i))
                            : isListLiteralAtListParameter(descriptor, i, arg) ? argumentPlan(arg)
                                    : valuePlan(arg));
        }
        return run ->
        {
            Vector v0 = arg0.eval(run);
            List<Vector> args = new ArrayList<>(rest.size() + 1);
            args.add(v0);
            for (ValuePlan p : rest)
            {
                // a null ENTRY is plumbing, never a value: an absent optional parameter (p ==
                // null, the slot was not written) — the implementation applies its default
                args.add(p == null ? null : p.eval(run));
            }
            return fn.apply(run, args, c.kwargs());
        };
    }


    /**
     * {@code any(joined(c))} / {@code all(joined(c))} / {@code none(joined(c))}
     * ({@code PLAN-cg0218-transition-day-precision} C2 / C3): the inner condition is compiled as
     * any boolean, and {@link net.cumba.corej.core.exec.JoinedRowFold#fold} folds its bit set over
     * the evaluation table's real rows per run — one fused plan, no {@code list<boolean>} value.
     * The inner condition may be the maximal pure subtree (then {@link #cachedBool} wraps it and
     * its bit set can be a shared cache entry): the fold reads it and writes a new set. A nested
     * quantifier ({@code any(joined(none(joined(…))))}), or a malformed {@code joined(…)}, is
     * refused here as at stage A (P4, which parks the rule first; the refusal here holds for a rule
     * compiled without it — review C8 L2). Reached from {@link #compileQuantifier} for a
     * {@code joined(…)} argument; the other argument shapes are its element arm (runbook W1a EB2).
     */
    private static ExprProgram.BoolPlan compileJoinedQuantifier(Expr.Call c)
    {
        net.cumba.corej.core.exec.JoinedRowFold.Quantifier quantifier = Objects
                .requireNonNull(net.cumba.corej.core.exec.JoinedRowFold.quantifier(c.name()));
        if (c.args().size() != 1 || !c.kwargs().isEmpty()
                || !(c.args().get(0) instanceof Expr.Call joined)
                || !net.cumba.corej.core.exec.JoinedRowFold.JOINED.equals(joined.name()))
        {
            throw unsupported(c.name() + "(…) takes exactly one argument, joined(<condition>) —"
                    + " the quantifier ranges over the joined rows of the current primary record");
        }
        if (joined.args().size() != 1 || !joined.kwargs().isEmpty())
        {
            throw unsupported("joined(…) takes exactly one boolean condition");
        }
        String nested = nestedQuantifier(joined.args().get(0));
        if (nested != null)
        {
            throw unsupported("a quantifier cannot nest inside joined(…): " + c.name()
                    + "(joined(… " + nested + "(…) …)) — one quantifier folds the record's rows,"
                    + " write the inner condition without " + nested);
        }
        ExprProgram.BoolPlan condition = compileBool(joined.args().get(0));
        return run -> net.cumba.corej.core.exec.JoinedRowFold.fold(quantifier, condition.eval(run),
                run.ctx(), run.rowCount());
    }


    /** The name of the first quantifier call inside {@code e}, or {@code null} for none. */
    private static @Nullable String nestedQuantifier(Expr e)
    {
        return switch (e)
        {
        case Expr.Call call ->
        {
            if (net.cumba.corej.core.exec.JoinedRowFold.isQuantifier(call.name()))
            {
                yield call.name();
            }
            for (Expr arg : call.args())
            {
                String found = nestedQuantifier(arg);
                if (found != null)
                {
                    yield found;
                }
            }
            for (Expr arg : call.kwargs().values())
            {
                String found = nestedQuantifier(arg);
                if (found != null)
                {
                    yield found;
                }
            }
            yield null;
        }
        case Expr.Binary bin ->
        {
            String left = nestedQuantifier(bin.left());
            yield left != null ? left : nestedQuantifier(bin.right());
        }
        case Expr.And and -> nestedQuantifierIn(and.parts());
        case Expr.Or or -> nestedQuantifierIn(or.parts());
        case Expr.Not not -> nestedQuantifier(not.inner());
        case Expr.Lit lit when lit.kind() == Expr.LitKind.LIST
                && lit.value() instanceof List<?> members -> nestedQuantifierInMembers(members);
        default -> null;
        };
    }


    /** The LIST literal case of the walk: {@code [none(joined(…))]} nests exactly like a call. */
    private static @Nullable String nestedQuantifierInMembers(List<?> members)
    {
        for (Object member : members)
        {
            if (member instanceof Expr part)
            {
                String found = nestedQuantifier(part);
                if (found != null)
                {
                    return found;
                }
            }
        }
        return null;
    }


    private static @Nullable String nestedQuantifierIn(List<Expr> parts)
    {
        for (Expr part : parts)
        {
            String found = nestedQuantifier(part);
            if (found != null)
            {
                return found;
            }
        }
        return null;
    }


    private static ExprProgram.BoolPlan compileBoolCall(Expr.Call c)
    {
        ExprProgram.BoolPlan plan = compileBoolCallPlan(c);
        // OD-6 (PLAN-merged-evaluation-table W3e): a grouped / uniqueness operator over primary
        // columns counts each primary record once on an expanded table.
        return RealRowAggregates.BOOLEAN_OPERATORS.contains(c.name())
                ? RealRowAggregates.bool(c, plan)
                : plan;
    }


    private static ExprProgram.BoolPlan compileBoolCallPlan(Expr.Call aCall)
    {
        // Review fold (the H1 class, every operator): the arms below read their operands
        // positionally from c.args() and the keyword parameters from c.kwargs(); the call is
        // normalised ONCE to that canonical form, through the binding stage A uses.
        Expr.Call c = canonicalCall(aCall);
        String name = c.name();
        int arity = c.args().size();
        if (net.cumba.corej.core.expr.eval.spi.CompilerDispatchedCalls
                .negationDispatchedBooleanCallNames().contains(name))
        {
            // PACK I E6 (PI-Q5 ⓐ): the two Q1 group operators are evaluated under `not` only
            // (compileNot's arms — the guide authors them so); the positive form fell through to
            // the dispatch-drift sentinel, and with a Check's refusal swallowed at load it ERRORed
            // at every run. Named for the author; the loader files it as the load error.
            throw unsupported("'" + name + "' is authored under `not` \u2014 write not " + name
                    + "(\u2026); the positive form has no plan");
        }
        if (("exists".equals(name) || "not_exists".equals(name)) && arity == 1)
        {
            // Owner ruling 1 (PLAN-leaf-scope-domain-inference.md): the Rule_Type-dependent generic
            // presence operators are retired. The loader rejects them first
            // (RulePackageLoader.GENERIC_PRESENCE_OPERATORS); this arm is the same verdict for a
            // rule that reaches the compiler by another path (DatasetRuleResolver, a direct API
            // caller).
            throw new RuleDefinitionException("the generic presence operator '" + name
                    + "' was retired — spell the fact the rule means: var_exists(X) /"
                    + " not var_exists(X) for column presence, ds_exists(X) / not ds_exists(X)"
                    + " for dataset presence");
        }
        // Phase 7 (D119h): a name the cascade below dispatches MUST be declared — either a
        // registered function (the compiler-dispatched calls carry fn == null descriptors from
        // CompilerDispatchedCalls) or an inline operation. Guarding here, before any arm, makes a
        // cascade arm for an undeclared name unreachable by construction: the set/cascade drift
        // the retired HARDCODED_BOOLEAN_CALLS mirror invited cannot recur in this direction. (The
        // opposite direction — a declared boolean call no arm compiles — is the registry tail's
        // DISPATCH_DRIFT_SENTINEL, held by CompilerDispatchDriftGateTest.)
        if (FunctionRegistry.descriptor(name) == null)
        {
            // PLAN-language-retirements (first instance var_is_null, D10): a retired name is no
            // alias — a direct caller reads the register's hint, as the loader's seam does
            String retired = net.cumba.corej.core.expr.RetiredSpellings.functionRefusal(name);
            throw unsupported(retired != null ? "no native function '" + name + "' — " + retired
                    : "no native function '" + name + "'");
        }
        String retiredParameter = net.cumba.corej.core.expr.RetiredSpellings.parameterRefusal(c);
        if (retiredParameter != null)
        {
            // PLAN-language-retirements P1-P3, X1: the same refusal as the loader's seam
            throw unsupported(retiredParameter);
        }
        if (net.cumba.corej.core.exec.JoinedRowFold.isQuantifier(name))
        {
            return compileQuantifier(c);
        }
        if ("ds_exists".equals(name) && arity == 1)
        {
            return compileExists(c, ExistsMode.DATASET);
        }
        if ("var_exists".equals(name) && arity == 1)
        {
            return compileExists(c, ExistsMode.VARIABLE);
        }
        if (("var_is_empty".equals(name) || "var_is_single_value".equals(name)
                || "var_is_all_missing".equals(name)) && arity == 1)
        {
            return compileColumnStatus(c, ColumnStatus.of(name));
        }
        if ("does_not_equal_string_part".equals(name))
        {
            return compileStringPart(c);
        }
        if ("has_multiple_values_for".equals(name))
        {
            return compileHasMultipleValuesFor(c);
        }
        if ("present_on_multiple_rows_within".equals(name))
        {
            return compileMultipleRowsWithin(c, true);
        }
        if ("empty_within_except_last_row".equals(name))
        {
            return compileEmptyWithinExceptLastRow(c);
        }
        if ("is_last_in_group".equals(name))
        {
            return compileIsLastInGroup(c);
        }
        if ("has_mixed_emptiness_within_group".equals(name))
        {
            return compileHasMixedEmptiness(c);
        }
        if ("is_unique_set".equals(name))
        {
            return compileUniqueSet(c, false);
        }
        if (net.cumba.corej.core.exec.GroupSplice.NOT_UNIQUE_MEMBER_SET.equals(name))
        {
            return compileNotUniqueMemberSet(c);
        }
        if ("is_inconsistent_across_dataset".equals(name))
        {
            return compileInconsistentAcrossDataset(c);
        }
        if ("inconsistent_enumerated_columns".equals(name))
        {
            return compileInconsistentEnumeratedColumns(c);
        }
        if ("has_same_values".equals(name))
        {
            return compileHasSameValues(c);
        }
        // The four positive group functions (change #1): each is the logical complement of its
        // negative operator plan (operand resolution reused unchanged); since
        // PLAN-language-retirements the negative is spelled only `not <positive>(…)`, which
        // double-inverts back to the negative plan.
        if ("is_unique_relationship".equals(name))
        {
            return invert(compileNotUniqueRelationship(c));
        }
        if ("contains_all".equals(name))
        {
            return readsPerRecordSource(c) ? compileContainsAllPerRecord(c, false)
                    : invert(compileNotContainsAll(c));
        }
        if ("shares_elements_with".equals(name))
        {
            return invert(compileSharesNoElementsWith(c));
        }
        if ("is_ordered_subset_of".equals(name))
        {
            return invert(compileIsNotOrderedSubsetOf(c));
        }
        FunctionDescriptor descriptor = FunctionRegistry.descriptor(name);
        if (descriptor == null)
        {
            throw unsupported("no native function '" + name + "'");
        }
        if (descriptor.kind() != FunctionKind.BOOLEAN)
        {
            throw unsupported("value function '" + name + "' is not a boolean condition");
        }
        // Phase 6b (D19a): bind arguments to the one descriptor's parameter list BEFORE anything
        // else — positional and named alike; the result carries one (possibly null = absent
        // optional) expression per declared parameter, in declaration order.
        List<@Nullable Expr> bound;
        try
        {
            bound = ArgumentBinder.bind(descriptor, c);
        }
        catch (ExpressionException ex)
        {
            throw unsupported(messageOf(ex));
        }
        rejectLiteralColumnArguments(descriptor, bound);
        EvalFunction fn = descriptor.fn();
        if (fn == null)
        {
            // The call bound cleanly against a compiler-dispatched (fn == null) BOOLEAN
            // descriptor, yet no cascade arm above compiled it: descriptor↔dispatch drift, or a
            // form only spellable under `not` (compileNot's Q1 arms). Loud, named, and what
            // CompilerDispatchDriftGateTest probes for.
            throw unsupported("'" + name + "' " + DISPATCH_DRIFT_SENTINEL
                    + " — the form may be spellable only under `not`, or the ExprCompiler dispatch"
                    + " arm for a declared descriptor is missing");
        }
        if (bound.isEmpty())
        {
            // Nullary boolean builtin (e.g. §9.C library_available()): no operand to evaluate.
            return run -> (BitSet) fn.apply(run, List.of(), c.kwargs());
        }
        // EC-43 (T1 reconciliation): every registered BOOLEAN predicate folds an absent operand to
        // all-missing and computes its own verdict over it — is_integer("") is false, contains("")
        // is false, matches_regex "^$" is true, empty("") is true. (The FIRES_ON_ABSENT_COLUMN arm
        // that answered `empty` over an operand with NO vector is gone with NV11: such an operand
        // is the rule's error, never an answer.)
        AnswerPlan answer = registryAnswerPlan(c, bound, fn);
        return run ->
        {
            Object verdict = answer.eval(run);
            if (verdict instanceof BitSet bits)
            {
                return bits;
            }
            // PLAN-elementwise-boolean-predicates P4 (runbook W1a EB2): an element-wise predicate
            // over a list in a CONDITION position answers one boolean per element, which is no
            // verdict — statically list-shaped arguments are stage A's finding, a `$` argument
            // that turns out a list at evaluation is the rule ERROR with the same hint (D35),
            // never today's silent answer on the list's rendering
            throw new RuleDefinitionException(BoolListVector.quantifyHint(name));
        };
    }

    // ⭐ PLAN-corej-engine-cdash-metadata X-1 (after C-8b): the availability gate
    // available(<call>) no longer catches the provider capability's "answered but unusable" signal
    // (UnusableProviderAnswerException) into "not available". Every such signal — a per-call
    // refusal, a degraded or absent Library, a store that answered nothing — passes through the
    // gate to RuleRunner's Check-evaluation arm, which SKIPs the rule with the provider's reason
    // and cause, exactly as for the same call in a binding; the gate's own "precondition not met"
    // is left for a result that is genuinely empty. (Before: refusals only, 25a8d0a5; before that
    // §0.2 a of PLAN-binding-expressions read every signal as "not available".)


    /**
     * Native plan for {@code does_not_equal_string_part(NAME, VALUE, regex="…")}: per row, extracts
     * capture group&nbsp;1 from the resolved {@code VALUE} via the {@code regex=} kwarg and fires
     * where {@code NAME} differs from it. Routes the verdict through
     * {@link net.cumba.corej.core.exec.ScalarSemantics#differsFromStringPart}.
     */
    private static ExprProgram.BoolPlan compileStringPart(Expr.Call c)
    {
        Expr regexExpr = c.kwargs().get("regex");
        if (!(regexExpr instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.STRING)
        {
            throw unsupported("does_not_equal_string_part requires a regex= string literal");
        }
        if (c.args().size() < 2)
        {
            throw unsupported("does_not_equal_string_part requires a value operand");
        }
        Pattern pattern = Pattern.compile((String) lit.value());
        ValuePlan nameP = operandPlan(c.args().get(0), true);
        ValuePlan valueP = valuePlan(c.args().get(1));
        return run ->
        {
            Vector nameV = nameP.eval(run);
            Vector valueV = valueP.eval(run);
            // ⚠ R-P7 review M3 is HISTORY since 2026-09-21: scan is no longer candidate-aware and
            // an unqualified name never reaches a join (formerly foreign LHS → any-match OR).
            return Primitives.scan(nameV, run.rowCount(), (dv, r) ->
            {
                TypedValue targetValue = valueV.value(r);
                if (targetValue.missing() != null)
                {
                    return false;
                }
                Object target = targetValue.present();
                // Literal LHS: a missing cell folds to "" (B.5). The both-empty corner is a
                // deliberate, whitelisted divergence from Python (no gate; see operator-examples.md
                // B.5).
                String lhs = ScalarSemantics.isMissing(dv) ? "" : dv.getValueAsString();
                // D5: a numeric-literal VALUE operand is auto-stringified canonically (100.0 ->
                // "100") before the regex extracts its part — a String operand is unchanged.
                String targetText = target instanceof Number n ? canonicalNumberText(n)
                        : target.toString();
                return ScalarSemantics.differsFromStringPart(lhs, targetText, pattern);
            });
        };
    }


    /**
     * Native plan for {@code has_multiple_values_for(NAME, KEY, within=…, include_empty=…)}:
     * partitions rows by the {@code within} key tuple (or treats the whole dataset as one group
     * when absent) and fires every row whose {@code KEY} value maps to more than one distinct
     * {@code NAME} value within its group. Routes both the partitioning and the per-group
     * functional-dependency check through the shared {@link GroupSemantics}, so the result is
     * bit-for-bit identical to the legacy operator. {@code include_empty=true} (Fix #121,
     * Java-only, default {@code false}) disables the D.13 emptiness-exclusion so a blank key or
     * dependent participates as a real value. Operands that are not plain columns (wildcard /
     * {@code ${…}} / {@code $}-op) are declined (the deferred Phase-N operand-resolution residual).
     * A written empty {@code within=} (or an empty coalesce group in it) declines, as in the
     * partition slots ({@link #rejectEmptyPartition}, the loader's twin); a {@code within=} whose
     * spliced members resolve to no key component, or a coalesce group to no name, is the rule's
     * ERROR at evaluation ({@link #spliceComponents}) — never the whole table as one group.
     */
    private static ExprProgram.BoolPlan compileHasMultipleValuesFor(Expr.Call c)
    {
        if (c.args().size() < 2)
        {
            throw unsupported("has_multiple_values_for requires a name and a key operand");
        }
        String rawName = groupOperandName(c.args().get(0));
        String rawKey = groupOperandName(c.args().get(1));
        try
        {
            rejectKeepMissingsWithoutWithin(c);
            rejectEmptyPartition(c);
        }
        catch (ExpressionException ex)
        {
            throw unsupported(messageOf(ex));
        }
        List<WithinComponent> withinMembers = withinComponents(c.kwargs().get("within"));
        boolean includeEmpty = includeEmptyKwarg(c);
        GroupKeyPolicy policy = groupKeyPolicy(c, GroupKeyPolicy.DROP_MISSING_KEYS);
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            String name = resolveDomainPrefix(rawName, ctx);
            String key = resolveDomainPrefix(rawKey, ctx);
            List<List<String>> withinComps = resolveDomainPrefixComponents(
                    spliceComponents(c.name(), withinMembers, ctx), ctx);
            IDataTable table = groupReadTable(ctx, withinComps, name, key);
            DataTableMeta meta = table.getMetaData();
            int nameIdx = meta.getColumnIndex(name);
            int keyIdx = meta.getColumnIndex(key);
            if (nameIdx < 0 || keyIdx < 0)
            {
                return new BitSet();
            }
            IDataTableColumn nameCol = table.getColumn(nameIdx);
            IDataTableColumn keyCol = table.getColumn(keyIdx);
            int rowCount = run.rowCount();
            if (withinComps.isEmpty())
            {
                return GroupSemantics.hasMultipleValuesForRows(nameCol, keyCol, i -> i, rowCount,
                        includeEmpty);
            }
            List<int[]> groups = GroupSemantics.partitionCoalesced(table, withinComps, policy);
            BitSet result = new BitSet(rowCount);
            for (int[] g : groups)
            {
                BitSet gr = GroupSemantics.hasMultipleValuesForRows(nameCol, keyCol, i -> g[i],
                        g.length, includeEmpty);
                for (int i = gr.nextSetBit(0); i >= 0; i = gr.nextSetBit(i + 1))
                {
                    result.set(g[i]);
                }
            }
            return result;
        };
    }


    /**
     * Native plan for {@code present_on_multiple_rows_within(NAME, within=COL)}
     * ({@code flagMultiple
     * == true}) and the Q1-spelled {@code not present_on_multiple_rows_within(…)}
     * ({@code flagMultiple == false}, the {@code not_present_on_multiple_rows_within} surface).
     * Partitions on the composite {@code (within, NAME)} key and flags rows by group size through
     * the shared {@link GroupSemantics}. {@code within=} is one column or a list — one composite
     * partition key ({@code PLAN-engine-corpus-unowned-gaps} UG-1, UG-D1 = ENG-D27), each member a
     * written column or a {@code $} / computed member spliced at evaluation; an absent member drops
     * out of the key (EC-44).
     */
    private static ExprProgram.BoolPlan compileMultipleRowsWithin(Expr.Call c, boolean flagMultiple)
    {
        if (c.args().isEmpty())
        {
            throw unsupported("present_on_multiple_rows_within requires a name operand");
        }
        String rawName = groupOperandName(c.args().get(0));
        List<net.cumba.corej.core.exec.GroupSplice.Member> within = compositeMembers(c, "within",
                c.kwargs().get("within"), true);
        GroupKeyPolicy policy = groupKeyPolicy(c, GroupKeyPolicy.DROP_MISSING_KEYS);
        return run ->
        {
            String name = resolveDomainPrefix(rawName, run.ctx());
            List<String> withinCols = resolveDomainPrefixes(
                    splicePartition(c.name(), "within", within, run.ctx()), run.ctx());
            List<String> keyCols = new ArrayList<>(withinCols.size() + 1);
            keyCols.addAll(withinCols);
            keyCols.add(name);
            IDataTable table = GroupReadTable.of(run.ctx(), keyCols);
            DataTableMeta meta = table.getMetaData();
            // EC-44 (Fix #134): an absent `within` member is dropped by partition() and the
            // composite key falls back to the members left and NAME (NAME alone when none is left)
            // — "this NAME value appears on more than one row",
            // which is what "within" means once nothing can tell the rows apart.
            //
            // NAME still bails, though it is a partition column too (flagGroupsBySize reads only
            // group SIZES, never a cell). The reason is not "nothing to read" but that NAME is the
            // SUBJECT of the assertion — the value whose repetition is being counted. With NAME
            // absent every row would share the same empty NAME, and the operator would report that
            // a variable the study never collected "is present on multiple rows", which is not a
            // coarser answer to the same question but a different and meaningless one.
            if (meta.getColumnIndex(name) < 0)
            {
                return new BitSet();
            }
            List<int[]> groups = GroupSemantics.group(table, keyCols, policy);
            BitSet result = new BitSet(run.rowCount());
            GroupSemantics.flagGroupsBySize(groups, flagMultiple, result);
            return result;
        };
    }


    /**
     * Wave 1 (D-W1-4) — {@code is_last_in_group(by=, group=[…], keep_missings=)}: a
     * compiler-dispatched plan over column NAMES (EC-44 is defined over names) that groups through
     * {@code GroupSemantics.group} and marks every row whose ordering value is identical to its
     * group's maximum ({@link net.cumba.corej.core.exec.GroupedPredicates#isLastInGroup}). Bound
     * through the descriptor so the positional and keyword forms are one binding (D9); the column
     * operands are read by the STRICT reader ({@link #strictColumnName}), which refuses a quoted
     * name (R1). No target: R6's RETIRE-both verdict.
     */
    private static ExprProgram.BoolPlan compileIsLastInGroup(Expr.Call c)
    {
        rejectRetiredOrdering(c);
        List<@Nullable Expr> bound = bindStrict(c);
        // W1b SK / W4 OR2 (O17): by=, one ascending key — the one sort-key reader; a written key
        // is read strictly (R1), a $ / computed one spliced at evaluation (BS2c)
        net.cumba.corej.core.exec.SortKeys.Key orderKey = sortKeyMember(c.name(), bound.get(0));
        net.cumba.corej.core.exec.GroupSplice.Member orderMember = orderKey.member();
        boolean numericOrder = orderKey.numeric();
        List<net.cumba.corej.core.exec.GroupSplice.Member> groupMembers = strictColumnMembers(
                bound.get(1), c.name(), "group");
        GroupKeyPolicy policy = groupKeyPolicyRequiringGroup(c.name(), bound.get(2),
                !groupMembers.isEmpty(), GroupKeyPolicy.DROP_MISSING_KEYS);
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            List<String> group = resolveDomainPrefixes(
                    spliceMembers(c.name(), "group", groupMembers, ctx), ctx);
            String order = resolveDomainPrefix(
                    spliceSingle(c.name(), "by", List.of(orderMember), ctx), ctx);
            return net.cumba.corej.core.exec.GroupedPredicates.isLastInGroup(
                    groupReadTable(ctx, List.of(group), order), group, order, numericOrder, policy);
        };
    }


    /**
     * Wave 1 (D-W1-4) — {@code has_mixed_emptiness_within_group(name, group=[…],
     * qualifying_any_populated=[…], keep_missings=)}: a compiler-dispatched plan over column NAMES
     * that groups through {@code IndexHelper.groupByPresent} (KEEP_MISSING_KEYS by default) and
     * marks every row of a group whose subject column is populated on some rows and not on others
     * ({@link net.cumba.corej.core.exec.GroupedPredicates#hasMixedEmptiness}). Column operands go
     * through the STRICT reader (R1).
     */
    private static ExprProgram.BoolPlan compileHasMixedEmptiness(Expr.Call c)
    {
        List<@Nullable Expr> bound = bindStrict(c);
        String rawName = strictColumnName(bound.get(0), c.name(), "name");
        List<net.cumba.corej.core.exec.GroupSplice.Member> groupMembers = bound.get(1) == null
                ? List.of()
                : strictColumnMembers(bound.get(1), c.name(), "group");
        List<net.cumba.corej.core.exec.GroupSplice.Member> qualifierMembers = bound.get(2) == null
                ? List.of()
                : strictColumnMembers(bound.get(2), c.name(), "qualifying_any_populated");
        GroupKeyPolicy policy = groupKeyPolicyRequiringGroup(c.name(), bound.get(3),
                !groupMembers.isEmpty(), GroupKeyPolicy.KEEP_MISSING_KEYS);
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            String name = resolveDomainPrefix(rawName, ctx);
            List<String> group = resolveDomainPrefixes(
                    spliceMembers(c.name(), "group", groupMembers, ctx), ctx);
            List<String> qualifiers = resolveDomainPrefixes(
                    spliceMembers(c.name(), "qualifying_any_populated", qualifierMembers, ctx),
                    ctx);
            return net.cumba.corej.core.exec.GroupedPredicates.hasMixedEmptiness(
                    groupReadTable(ctx, List.of(group, qualifiers), name), name, group, qualifiers,
                    policy, c.name());
        };
    }


    /** Binds the call to its descriptor (D9: one binding for positionals and keywords). */
    private static List<@Nullable Expr> bindStrict(Expr.Call c)
    {
        FunctionDescriptor descriptor = FunctionRegistry.descriptor(c.name());
        if (descriptor == null)
        {
            throw unsupported("no native function '" + c.name() + "'");
        }
        try
        {
            return ArgumentBinder.bind(descriptor, c);
        }
        catch (ExpressionException ex)
        {
            throw unsupported(messageOf(ex));
        }
    }


    /**
     * The STRICT column reader of the wave-1 grouped plans (D-W1-4, pre-go review M4): a plain
     * column reference or a {@code --}-prefix wildcard, and nothing else — unlike the shared
     * {@link #groupOperandName}, a {@code STRING} literal is refused, because on the function
     * surface a quoted {@code "SESEQ"} is a string, never a column (R1). The shared reader keeps
     * its leniency for the pre-existing compiler-dispatched callables (runbook §7).
     */
    private static String strictColumnName(@Nullable Expr e, String function, String parameter)
    {
        if (e instanceof Expr.Ref r && (r.kind() == OperandKind.COLUMN
                || (r.kind() == OperandKind.WILDCARD_COLUMN && isDomainPrefixWildcard(r.name()))))
        {
            return r.name();
        }
        if (e instanceof Expr.Lit lit)
        {
            throw unsupported("argument '" + parameter + "' of '" + function
                    + "' takes a column reference, not the literal " + literalSpelling(lit)
                    + " — a quoted name is a string, never a column");
        }
        if (e instanceof Expr.Ref r && r.kind() == OperandKind.DOTTED_REF)
        {
            // ⭐ N5 lifted (MQ8, W3c): a merged column of the one evaluation table, read through
            // GroupReadTable at run time.
            return r.name();
        }
        throw unsupported("argument '" + parameter + "' of '" + function
                + "' must be a plain column or --prefix reference");
    }


    /**
     * The strict reader over a list of column references, as {@code GroupSplice.Member}s (W1a BS2b,
     * {@code PLAN-binding-substitutability} C6 / Q2): a plain member is read strictly
     * ({@link #strictColumnName}), a {@code $} reference or a computed expression
     * ({@code GroupSplice.spliced}) is kept and spliced at evaluation ({@link #spliceMembers}), and
     * the bare {@code group=$names} / {@code group=<expression>} is the one-member list (C5). The
     * level of a spliced member is judged at load for both spellings (stage A's G3 arm, the
     * loader's {@code ListOperandLevel.spliceRefusals}).
     */
    private static List<net.cumba.corej.core.exec.GroupSplice.Member> strictColumnMembers(
            @Nullable Expr e, String function, String parameter)
    {
        if (e instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST)
        {
            @SuppressWarnings("unchecked")
            List<Expr> items = (List<Expr>) lit.value();
            List<net.cumba.corej.core.exec.GroupSplice.Member> out = new ArrayList<>(items.size());
            for (Expr item : items)
            {
                net.cumba.corej.core.exec.GroupSplice.Member spliced = net.cumba.corej.core.exec.GroupSplice
                        .spliced(item);
                out.add(spliced != null ? spliced
                        : new net.cumba.corej.core.exec.GroupSplice.Name(
                                strictColumnName(item, function, parameter)));
            }
            return out;
        }
        if (e != null && !(e instanceof Expr.Lit))
        {
            net.cumba.corej.core.exec.GroupSplice.Member spliced = net.cumba.corej.core.exec.GroupSplice
                    .spliced(e);
            if (spliced != null)
            {
                return List.of(spliced);
            }
        }
        if (e instanceof Expr.Ref)
        {
            return List.of(new net.cumba.corej.core.exec.GroupSplice.Name(
                    strictColumnName(e, function, parameter)));
        }
        throw unsupported("argument '" + parameter + "' of '" + function
                + "' takes a list of column references");
    }


    /**
     * The names a member list reads for this run — the {@code group=} /
     * {@code qualifying_any_populated=} of {@code is_last_in_group} and
     * {@code has_mixed_emptiness_within_group}, the {@code keys=} of the relationship / consistency
     * operators: every {@code $} or computed member spliced on the run's context through the one
     * {@code GroupSplice} (a scalar or unresolved value is the rule's ERROR), a plain name as
     * authored. These readers never name {@code domain=} (the splice is not foreign), so a spliced
     * {@code --} name resolves against the evaluated dataset like a written one
     * ({@link #resolveDomainPrefixes} runs after) and a spliced qualified name is a column of the
     * one evaluation table, as a written one is (W3c).
     */
    private static List<String> spliceMembers(String function, String parameter,
            List<net.cumba.corej.core.exec.GroupSplice.Member> members, EvaluationContext ctx)
    {
        if (!net.cumba.corej.core.exec.GroupSplice.splices(members))
        {
            return net.cumba.corej.core.exec.GroupSplice.names(members);
        }
        return net.cumba.corej.core.exec.GroupSplice.splice(function, parameter + "= member",
                members, ctx, false, "a member of " + function
                        + " is a column of the dataset under evaluation," + " written bare");
    }


    /**
     * W1b BS2c (coordinator D4): the one name a single-reference slot reads for this run — a
     * written name as authored, a spliced member resolved to exactly one name; a spliced list of
     * two or more names is the rule's ERROR (the slot partitions / orders by ONE column).
     */
    private static String spliceSingle(String function, String parameter,
            List<net.cumba.corej.core.exec.GroupSplice.Member> members, EvaluationContext ctx)
    {
        List<String> names = spliceMembers(function, parameter, members, ctx);
        if (names.size() != 1)
        {
            throw new net.cumba.corej.core.exec.GroupSplice.GroupSpliceException("["
                    + ctx.getRuleId() + "] " + function + ": " + parameter + "= takes one column,"
                    + " but the spliced member resolves to " + names + " — a single-reference"
                    + " slot splices a string or a one-element list");
        }
        return names.get(0);
    }


    /**
     * The names a partition slot of the grouped family reads for this run
     * ({@link #compositeMembers}: {@code within=} of {@code present_on_multiple_rows_within},
     * {@code has_next_corresponding_record} and {@code is_sorted_by}, the {@code group} of
     * {@code empty_within_except_last_row}) — {@link #spliceMembers}, with a spliced result of NO
     * name the rule's ERROR ({@code PLAN-engine-corpus-unowned-gaps} T2 review L3). An empty key
     * would make the whole table one group — a duplicate across subjects would fire — where the
     * written empty list is a load error ({@link #rejectEmptyPartition}, UG-D1); before UG-1 the
     * spliced one was {@link #spliceSingle}'s ERROR.
     */
    private static List<String> splicePartition(String function, String parameter,
            List<net.cumba.corej.core.exec.GroupSplice.Member> members, EvaluationContext ctx)
    {
        List<String> names = spliceMembers(function, parameter, members, ctx);
        if (names.isEmpty())
        {
            throw new net.cumba.corej.core.exec.GroupSplice.GroupSpliceException("["
                    + ctx.getRuleId() + "] " + function + ": " + parameter
                    + "= takes at least one column, but the spliced member resolves to [] — an"
                    + " empty partition key would make the whole table one group");
        }
        return names;
    }


    /**
     * {@code PLAN-corej-engine-sdtm-increment-gaps} G-401 and
     * {@code PLAN-engine-corpus-unowned-gaps} UG-1 (ENG-D27, UG-D1): the members of a partition
     * slot of the grouped family — {@code within=} of {@code has_next_corresponding_record},
     * {@code present_on_multiple_rows_within} and {@code is_sorted_by}, the positional
     * {@code group} of {@code empty_within_except_last_row}: one column reference, or a list of one
     * or more (ONE composite partition key), each member a written column or a {@code $} / computed
     * member spliced at evaluation ({@link #splicePartition}). An empty list declines at load
     * ({@link #rejectEmptyPartition} is the loader's twin), a spliced one resolving to no name at
     * evaluation (the rule's ERROR); an absent operand declines too when {@code required}, else
     * answers no member ({@code is_sorted_by}: the whole table one group).
     */
    private static List<net.cumba.corej.core.exec.GroupSplice.Member> compositeMembers(Expr.Call c,
            String parameter, @Nullable Expr e, boolean required)
    {
        if (e == null)
        {
            if (!required)
            {
                return List.of();
            }
            throw unsupported(
                    c.name() + " requires " + parameter + "=, one column or a list of columns");
        }
        List<net.cumba.corej.core.exec.GroupSplice.Member> members = withinColumns(e);
        if (members.isEmpty())
        {
            throw unsupported(c.name() + " requires at least one " + parameter + " column");
        }
        return members;
    }


    /**
     * O17 (W1b SK, W4 OR2): the one ascending sort key of {@code is_last_in_group},
     * {@code has_next_corresponding_record} and {@code empty_within_except_last_row} — {@code by=},
     * read by the one sort-key reader ({@code SortKeys.single}).
     */
    private static net.cumba.corej.core.exec.SortKeys.Key sortKeyMember(String function,
            @Nullable Expr by)
    {
        try
        {
            return net.cumba.corej.core.exec.SortKeys.single(function, by);
        }
        catch (ExpressionException ex)
        {
            throw unsupported(messageOf(ex));
        }
    }


    /**
     * Runbook W4 OR2: the retired {@code ordering=} of the three single-key readers, refused with
     * the loader's hint ({@code SortKeys.rejectRetiredOrdering}) for a call compiled outside the
     * loader's seam pass.
     */
    private static void rejectRetiredOrdering(Expr.Call c)
    {
        try
        {
            net.cumba.corej.core.exec.SortKeys.rejectRetiredOrdering(c);
        }
        catch (ExpressionException ex)
        {
            throw unsupported(messageOf(ex));
        }
    }


    /**
     * The {@code within=} components of a run ({@link #withinComponents}): a spliced top-level
     * member contributes one singleton component per name it holds (as the written
     * {@code within=[A, B]} does) — so one resolving to NO name contributes none, as
     * {@link #splicePartition}'s concatenation reads {@code [A, $k]} as {@code [A]} — and the
     * members of an EC-24 coalesce group (a nested list) splice their names into that one group.
     * {@code PLAN-engine-corpus-unowned-gaps} T2 review: a coalesce group of no name, and a run
     * left with no component although {@code within=} was written, are the rule's ERROR (as
     * {@link #splicePartition}'s empty key is) — an empty component made the whole table one group.
     */
    private static List<List<String>> spliceComponents(String function,
            List<WithinComponent> components, EvaluationContext ctx)
    {
        List<List<String>> out = new ArrayList<>(components.size());
        for (WithinComponent component : components)
        {
            List<String> names = spliceMembers(function, "within", component.members(), ctx);
            if (!component.coalesce())
            {
                for (String name : names)
                {
                    out.add(List.of(name));
                }
            }
            else if (names.isEmpty())
            {
                throw new net.cumba.corej.core.exec.GroupSplice.GroupSpliceException("["
                        + ctx.getRuleId() + "] " + function + ": a within= coalesce group takes at"
                        + " least one column, but the spliced member resolves to [] — an empty"
                        + " coalesce group would make the whole table one group");
            }
            else
            {
                out.add(names);
            }
        }
        if (out.isEmpty() && !components.isEmpty())
        {
            throw new net.cumba.corej.core.exec.GroupSplice.GroupSpliceException("["
                    + ctx.getRuleId() + "] " + function + ": within= takes at least one column,"
                    + " but the spliced member resolves to [] — an empty partition key would make"
                    + " the whole table one group");
        }
        return out;
    }


    /**
     * The {@code keep_missings} disposition of a wave-1 grouped plan, read from the <b>bound</b>
     * slot so that the positional and the keyword spelling are one binding (D9; review round 1 of
     * {@code PLAN-function-surface-wave1}: the kwargs-only reader {@link #groupKeyPolicy} bound a
     * positional {@code keep_missings} and then ignored it). {@code keep_missings} without a
     * non-empty {@code group} is a load error (pre-go review L5), as the retired operation parser's
     * {@code validateKeepMissings} made it for exactly these two operators: with no grouping key
     * the disposition would have no effect. A value that is not a boolean literal is a load error
     * too.
     */
    private static GroupKeyPolicy groupKeyPolicyRequiringGroup(String function,
            @Nullable Expr keepMissings, boolean grouped, GroupKeyPolicy base)
    {
        if (keepMissings == null)
        {
            return base;
        }
        if (!grouped)
        {
            throw unsupported("`keep_missings` on " + function
                    + " requires a non-empty `group`; with no grouping key it would have no effect");
        }
        if (!(keepMissings instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.BOOL)
        {
            throw unsupported(function + " keep_missings= must be a boolean literal");
        }
        return base.withKeepMissings((Boolean) lit.value());
    }


    /**
     * Native plan for {@code empty_within_except_last_row(NAME, GROUP, by=ORDER)}: partitions by
     * {@code GROUP} — one column or a list, one composite key
     * ({@code PLAN-engine-corpus-unowned-gaps} UG-1, UG-D1), orders each group by {@code ORDER}
     * ({@code CellOrder}: a numeric key by value, an ISO key part by part, UTC first —
     * {@code PLAN-by-key-numeric-order}), and fires every row except the last whose {@code NAME} is
     * missing/empty — via the shared {@link GroupSemantics}.
     */
    private static ExprProgram.BoolPlan compileEmptyWithinExceptLastRow(Expr.Call c)
    {
        if (c.args().size() < 2)
        {
            throw unsupported("empty_within_except_last_row requires a name and a group operand");
        }
        String rawName = groupOperandName(c.args().get(0));
        List<net.cumba.corej.core.exec.GroupSplice.Member> groupMembers = compositeMembers(c,
                "group", c.args().get(1), true);
        net.cumba.corej.core.exec.SortKeys.Key orderKey = orderingMember(c);
        net.cumba.corej.core.exec.GroupSplice.Member orderMember = orderKey.member();
        boolean numericOrder = orderKey.numeric();
        GroupKeyPolicy policy = groupKeyPolicy(c, GroupKeyPolicy.DROP_MISSING_KEYS);
        return run ->
        {
            String name = resolveDomainPrefix(rawName, run.ctx());
            List<String> groupCols = resolveDomainPrefixes(
                    splicePartition(c.name(), "group", groupMembers, run.ctx()), run.ctx());
            String order = resolveDomainPrefix(
                    spliceSingle(c.name(), "by", List.of(orderMember), run.ctx()), run.ctx());
            List<@Nullable String> read = new ArrayList<>(groupCols.size() + 2);
            read.add(name);
            read.addAll(groupCols);
            read.add(order);
            IDataTable table = GroupReadTable.of(run.ctx(), read);
            DataTableMeta meta = table.getMetaData();
            int nameIdx = meta.getColumnIndex(name);
            int orderIdx = meta.getColumnIndex(order);
            // EC-44 (Fix #134): the subject (`name`) and ordering columns still bail when absent —
            // there is nothing to read or order by — but an absent `group` member is dropped by
            // partition(), which treats the whole dataset as one group once none is left.
            if (nameIdx < 0 || orderIdx < 0)
            {
                return new BitSet();
            }
            IDataTableColumn nameCol = table.getColumn(nameIdx);
            IDataTableColumn orderCol = table.getColumn(orderIdx);
            List<int[]> groups = GroupSemantics.group(table, groupCols, policy);
            BitSet result = new BitSet(run.rowCount());
            for (int[] rows : groups)
            {
                GroupSemantics.flagEmptyExceptLastRow(nameCol, orderCol, numericOrder, rows,
                        result);
            }
            return result;
        };
    }


    /**
     * Native plan for
     * {@code has_next_corresponding_record(NAME, VALUE, within=COL | [COL, …], by=ORDER[, relation=])}
     * — emitted only under {@code not} (the {@code does_not_have_next_corresponding_record}
     * surface, Q1). Partitions by {@code within} (one column or, since G-401, a composite key of
     * several), orders each group by {@code ORDER} ({@code CellOrder}, as
     * {@code empty_within_except_last_row} — {@code PLAN-by-key-numeric-order}), and fires every
     * row (except the last) whose {@code NAME} does not <em>correspond</em> to the next ordered
     * row's {@code VALUE}, via the shared {@link GroupSemantics}. Correspondence is {@code KeyPart}
     * identity (since {@code W38-A1} / Fix #249 a genuine missing corresponds only to the same
     * missing marker, {@code ""} to {@code ""}), widened by the optional {@code relation=}
     * comparison — see {@link #neighbourRelation}. ⚠ {@code keep_missings=} governs only the
     * {@code within} partition, never the compared cells.
     */
    private static ExprProgram.BoolPlan compileNextCorrespondingRecord(Expr.Call c)
    {
        if (c.args().size() < 2)
        {
            throw unsupported("has_next_corresponding_record requires a name and a value operand");
        }
        // Runbook W1b DO (PLAN-engine-gap-dur-order §5 / §6.1 Q3, ruled explicit): the operands
        // may carry the duration(…) marker — both or neither. Marked, the relation compares the
        // two cells through the duration family's hull (IsoDurationComparison); unmarked, it keeps
        // today's arm (numeric, then the date hull), where no duration positions. The marker
        // routes; a cell's content never does.
        Expr nameArg = c.args().get(0);
        Expr valueArg = c.args().get(1);
        boolean nameMarked = isDurationMarker(nameArg);
        boolean valueMarked = isDurationMarker(valueArg);
        if (nameMarked != valueMarked)
        {
            throw unsupported(c.name() + " compares durations only when both operands carry the"
                    + " duration(…) marker — write duration(…) on both, or on neither");
        }
        String rawName = groupOperandName(
                nameMarked ? ((Expr.Call) nameArg).args().get(0) : nameArg);
        String rawValue = groupOperandName(
                valueMarked ? ((Expr.Call) valueArg).args().get(0) : valueArg);
        // G-401 (ENG-D27): within= is one column or a list — ONE composite partition key
        List<net.cumba.corej.core.exec.GroupSplice.Member> within = compositeMembers(c, "within",
                c.kwargs().get("within"), true);
        net.cumba.corej.core.exec.SortKeys.Key orderKey = orderingMember(c);
        net.cumba.corej.core.exec.GroupSplice.Member orderMember = orderKey.member();
        boolean numericOrder = orderKey.numeric();
        GroupKeyPolicy policy = groupKeyPolicy(c, GroupKeyPolicy.DROP_MISSING_KEYS);
        // SVY OQ9 (B5 S9): the unmarked relation's arm is chosen ONCE per run from the two
        // operands' declared kinds, inside the run lambda once the columns resolve — never per
        // cell pair. The duration marker routes to its own family regardless of the kinds.
        GroupSemantics.NeighbourRelation duration = nameMarked ? durationRelation(c) : null;
        RelationFactory relation = duration != null ? (_, _, _, _, _) -> duration
                : neighbourRelation(c);
        return run ->
        {
            String name = resolveDomainPrefix(rawName, run.ctx());
            String value = resolveDomainPrefix(rawValue, run.ctx());
            List<String> withinCols = resolveDomainPrefixes(
                    splicePartition(c.name(), "within", within, run.ctx()), run.ctx());
            String order = resolveDomainPrefix(
                    spliceSingle(c.name(), "by", List.of(orderMember), run.ctx()), run.ctx());
            List<@Nullable String> read = new ArrayList<>(withinCols.size() + 3);
            read.add(name);
            read.add(value);
            read.addAll(withinCols);
            read.add(order);
            IDataTable table = GroupReadTable.of(run.ctx(), read);
            DataTableMeta meta = table.getMetaData();
            int nameIdx = meta.getColumnIndex(name);
            int valueIdx = meta.getColumnIndex(value);
            int orderIdx = meta.getColumnIndex(order);
            // EC-44 (Fix #134): subject / value / ordering columns still bail when absent; an
            // absent `within` member is dropped by GroupSemantics.group (G-401: generalised to
            // the composite key), and with every member absent the dataset is one group.
            if (nameIdx < 0 || valueIdx < 0 || orderIdx < 0)
            {
                return new BitSet();
            }
            IDataTableColumn nameCol = table.getColumn(nameIdx);
            IDataTableColumn valueCol = table.getColumn(valueIdx);
            IDataTableColumn orderCol = table.getColumn(orderIdx);
            GroupSemantics.NeighbourRelation corresponds = relation.forColumns(table, nameIdx,
                    valueIdx, name, value);
            // the function's GroupKeyPolicy applies to the composite: under DROP_MISSING_KEYS
            // any missing member leaves the row in no group; keep_missings=true keeps each
            // member's marker, distinct markers being distinct key values (D11, GMK §4.4)
            List<int[]> groups = GroupSemantics.group(table, withinCols, policy);
            BitSet result = new BitSet(run.rowCount());
            for (int[] rows : groups)
            {
                GroupSemantics.flagNoNextCorrespondingRecord(nameCol, valueCol, orderCol,
                        numericOrder, rows, result, corresponds);
            }
            return result;
        };
    }


    /**
     * {@code PLAN-corej-engine-sdtm-increment-gaps} G-350 —
     * {@code codetable_terms(codetable=<id>, key=<col> | [<col>, …], role="result" | "unit")}:
     * {@code codetable} a static literal of {@code CodetableIds.KNOWN} (ENG-D19), {@code key} one
     * column or a list read by the STRICT reader (a quoted name is a load error, R1; a {@code $} /
     * computed member is spliced at evaluation), {@code role} a static literal of
     * {@link net.cumba.corej.core.exec.CodetableTerms#ROLES} (ENG-D18). The plan asks the provider
     * once per run and answers one list per row ({@link net.cumba.corej.core.exec.CodetableTerms}).
     */
    private static ValuePlan compileCodetableTerms(Expr.Call c)
    {
        List<@Nullable Expr> bound = bindStrict(c);
        // OD-Q3 (a): codetable=ds_domain() names the evaluated dataset's own codetable, read per
        // run (CodetableTerms.ownDomainId); the loader holds the rule's scope to the closed list
        // (RulePackageLoader.codetableOwnDomainRefusal), so ENG-D19's load-time closure stands
        @Nullable
        String codetable = isOwnDomainCodetableId(bound.get(0)) ? null
                : staticVocabularyWord(c.name(),
                        net.cumba.corej.core.exec.CodetableTerms.CODETABLE_PARAMETER, bound.get(0),
                        Set.copyOf(
                                net.cumba.cdisc.metadata.store.seed.codetable.CodetableIds.KNOWN),
                        null);
        Expr keyArg = Objects.requireNonNull(bound.get(1), "key= is required");
        List<net.cumba.corej.core.exec.GroupSplice.Member> keys = strictColumnMembers(keyArg,
                c.name(), net.cumba.corej.core.exec.CodetableTerms.KEY_PARAMETER);
        if (keys.isEmpty())
        {
            throw unsupported(c.name() + " requires key=, one column or a list of columns");
        }
        net.cumba.cdisc.metadata.store.CodetableRole role = net.cumba.corej.core.exec.CodetableTerms
                .roleOf(staticVocabularyWord(c.name(),
                        net.cumba.corej.core.exec.CodetableTerms.ROLE_PARAMETER, bound.get(2),
                        net.cumba.corej.core.exec.CodetableTerms.ROLES,
                        net.cumba.corej.core.exec.CodetableTerms.ROLE_RESULT));
        return run ->
        {
            List<String> names = resolveDomainPrefixes(spliceMembers(c.name(),
                    net.cumba.corej.core.exec.CodetableTerms.KEY_PARAMETER, keys, run.ctx()),
                    run.ctx());
            return net.cumba.corej.core.exec.CodetableTerms.evaluate(run,
                    codetable != null ? codetable
                            : net.cumba.corej.core.exec.CodetableTerms.ownDomainId(run),
                    names, role);
        };
    }


    /**
     * {@code PLAN-feature-corej-own-domain-in-cross-dataset-filters} OD-Q3 (a): whether
     * {@code aArg} is the one non-literal spelling {@code codetable_terms}' {@code codetable=}
     * admits — {@code ds_domain()}, the evaluated dataset's domain as {@code Scope.Domains}
     * resolves it, nothing computed beyond it. The canonical tree carries the call with its default
     * level ({@code ds_domain("DATA")}, {@code MetadataOperandMapping.fillAccessorDefaults}), which
     * is the same read; a named read ({@code ds_domain("SC", "DATA")}), another accessor or any
     * computation stays a load error ("takes a static string literal").
     *
     * @param aArg
     *            the bound {@code codetable=} argument, or {@code null}
     * @return whether it reads the evaluated dataset's domain
     */
    public static boolean isOwnDomainCodetableId(@Nullable Expr aArg)
    {
        if (!(aArg instanceof Expr.Call call)
                || !MetadataAttribute.DS_DOMAIN.functionName().equals(call.name())
                || !call.kwargs().isEmpty())
        {
            return false;
        }
        return call.args().isEmpty()
                || (call.args().size() == 1 && call.args().get(0) instanceof Expr.Lit level
                        && level.kind() == Expr.LitKind.STRING
                        && MetadataLevel.DATA.name().equals(level.value()));
    }


    /**
     * The non-literal alternatives a closed-vocabulary parameter admits beside its literals, keyed
     * <b>(function, parameter)</b>, as the language surface spells them — today only
     * {@code codetable_terms.codetable}'s {@code ds_domain()} (OD-Q3 (a),
     * {@link #isOwnDomainCodetableId}).
     *
     * @return the read-only table
     */
    public static Map<String, Map<String, String>> staticVocabularyAlternatives()
    {
        return Map.of(net.cumba.corej.core.exec.CodetableTerms.NAME,
                Map.of(net.cumba.corej.core.exec.CodetableTerms.CODETABLE_PARAMETER,
                        MetadataAttribute.DS_DOMAIN.functionName() + "()"));
    }


    /**
     * A static string parameter of a compiler-dispatched call: a string literal spelling a word of
     * {@code aVocabulary}, or {@code aDefault} when the optional parameter is absent.
     */
    private static String staticVocabularyWord(String aFunction, String aParameter,
            @Nullable Expr aArg, Set<String> aVocabulary, @Nullable String aDefault)
    {
        if (aArg == null)
        {
            if (aDefault == null)
            {
                throw unsupported(aFunction + " requires " + aParameter + "=");
            }
            return aDefault;
        }
        if (!(aArg instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING))
        {
            throw unsupported("argument '" + aParameter + "' of '" + aFunction
                    + "' takes a static string literal, not " + describe(aArg));
        }
        String word = (String) lit.value();
        if (!aVocabulary.contains(word))
        {
            throw unsupported("argument '" + aParameter + "' of '" + aFunction + "' must be one of "
                    + new TreeSet<>(aVocabulary) + ", not \"" + word + "\"");
        }
        return word;
    }


    /**
     * EL5 ({@code PLAN-engine-limits-unowned} §6b, owner EL-Q3 (a)) — native plan for
     * {@code is_increasing_by_date(key, date=COL, group=[…], filter=(…), keep_missings=)}, emitted
     * only under {@code not} (Q1, as {@code is_sorted_by}): the slots are read by the one reader
     * the loader's seam also runs ({@link net.cumba.corej.core.exec.DateOrderViolations#spec} —
     * every load error of §6b, the explicit {@code keep_missings=}-without-{@code group=} check
     * included), the key compiled as a per-row VALUE operand and the filter as a boolean plan over
     * the run, and the verdict delegated to
     * {@link net.cumba.corej.core.exec.DateOrderViolations#evaluate}: a row fires when another row
     * of its group with a larger key has a certainly earlier date (D71a), or carries its key too
     * (R6).
     */
    private static ExprProgram.BoolPlan compileIsIncreasingByDate(Expr.Call c)
    {
        net.cumba.corej.core.exec.DateOrderViolations.Spec spec;
        try
        {
            spec = net.cumba.corej.core.exec.DateOrderViolations.spec(c);
        }
        catch (ExpressionException ex)
        {
            throw unsupported(messageOf(ex));
        }
        ValuePlan keyPlan = operandPlan(spec.key(), true);
        Expr filterExpr = spec.filter();
        ExprProgram.BoolPlan filterPlan = filterExpr == null ? null : compileBool(filterExpr);
        return run -> net.cumba.corej.core.exec.DateOrderViolations.evaluate(run.ctx(), spec,
                run.rowCount(), () -> keyPlan.eval(run),
                filterPlan == null ? null : () -> filterPlan.eval(run));
    }

    /**
     * The per-run choice of a {@code has_next_corresponding_record} relation: given the resolved
     * table and the two operand columns, the {@link GroupSemantics.NeighbourRelation} every
     * neighbour pair of the run is judged by ({@code SVY OQ9}: the arm is decided once from the
     * declared kinds, not per cell pair).
     */
    @FunctionalInterface
    private interface RelationFactory
    {

        GroupSemantics.NeighbourRelation forColumns(IDataTable table, int nameIdx, int valueIdx,
                String name, String value);
    }

    /**
     * EC-87 — builds the {@code relation=} kwarg's neighbour relation. Absent (or {@code "=="}) ⇒
     * the shipped identity relation, and nothing else changes (D-2) — no kind is looked at, so a
     * mixed-kind pair under identity is judged by identity alone (B5 T4 / M1: the three corpus
     * rules without {@code relation=} are untouched). {@code "<="} / {@code ">="} ⇒ identity <b>in
     * disjunction with</b> a comparison arm: a relation may only widen what "corresponds", never
     * narrow it (D-1) — so two month-precision {@code 2020-01} cells, which the ∀-hull rule would
     * call not-{@code <=}, still correspond by identity, and a missing or blank cell keeps exactly
     * its identity disposition because the comparison arm answers {@code false} on it (D-3).
     *
     * <p>
     * <b>The comparison arm is chosen ONCE per run from the two operand columns' declared kinds</b>
     * ({@code SVY OQ9}, owner 2026-10-16, <i>"agree to a"</i>; B5 S9 / T4): Num/Num ⇒ the numeric
     * order on the cells' own values; Char/Char ⇒ the ISO date hull
     * ({@link IsoDateComparison#fires}) — numeric-looking text is <em>not</em> sniffed as numbers;
     * a Num/Char pair ⇒ {@link ColumnTypeMismatchException} naming both columns and kinds (the
     * rule's ERROR, the {@code CTC R4} shape {@code RowMax} uses: the two have no common order).
     * Until then the arm was chosen per cell pair by {@link Primitives#compareCells}, and a Num
     * current cell beside a parsing Char next cell compared numerically. ⚠ T5: an operand column
     * that is <b>all-blank</b> ({@link ColumnContent#isBlank()} — every cell missing or {@code ""})
     * takes no part in the kind decision, as {@code RowMax} and the key-kind checks
     * ({@code SVY OQ11}) exempt it: a provider types such a column arbitrarily (CSV Char, XLSX
     * Num), and every comparison arm answers {@code false} on a blank anyway, so the exemption only
     * turns an ERROR into the identity verdict. The scan runs only when the two kinds disagree. A
     * column of no gated kind (BOOLEAN, MISSING) on either side ⇒ identity only.
     * </p>
     * <p>
     * ⚠ The spelling is validated on the inline surface by {@code RulePackageLoader} as a load
     * error; the throw in {@link #relationOf} is the declared-surface backstop and must never be
     * reached by a shipped rule.
     * </p>
     */
    private static RelationFactory neighbourRelation(Expr.Call c)
    {
        NextRecordRelation rel = relationOf(c);
        if (rel == null || rel == NextRecordRelation.IDENTITY)
        {
            return (_, _, _, _, _) -> GroupSemantics::identityCorresponds;
        }
        if (rel.dayWindow())
        {
            return dayWindowRelation(c);
        }
        int direction = rel.direction();
        return (table, nameIdx, valueIdx, name, value) ->
        {
            DataTableMeta meta = table.getMetaData();
            ColumnTypeGate.Kind nameKind = ColumnTypeGate.kindOf(meta.getColumn(nameIdx).getType());
            ColumnTypeGate.Kind valueKind = ColumnTypeGate
                    .kindOf(meta.getColumn(valueIdx).getType());
            if (nameKind == null || valueKind == null)
            {
                // B5 review L1: a kindless side (BOOLEAN, MISSING — D4-R6a) is neither a numeric
                // nor a character pair, so the relation does not widen (T4): identity alone,
                // decided before the blank exemption, which is for two DECLARED kinds
                return GroupSemantics::identityCorresponds;
            }
            if (nameKind != valueKind)
            {
                // T5: the exemption is decided lazily — a scan only when the kinds disagree
                boolean nameBlank = table.getColumnContent(nameIdx).isBlank();
                boolean valueBlank = table.getColumnContent(valueIdx).isBlank();
                if (!nameBlank && !valueBlank)
                {
                    throw new ColumnTypeMismatchException("column-type mismatch: " + name
                            + " is declared " + describeKind(nameKind) + " and " + value
                            + " is declared " + describeKind(valueKind) + ", but " + c.name()
                            + " relation=\"" + rel.spelling()
                            + "\" compares the two columns, which have no common order; a rule"
                            + " compares a numeric pair or a character pair");
                }
                nameKind = nameBlank ? null : nameKind;
                valueKind = valueBlank ? null : valueKind;
            }
            ColumnTypeGate.Kind kind = nameKind != null ? nameKind : valueKind;
            if (kind == null)
            {
                return GroupSemantics::identityCorresponds;
            }
            if (kind == ColumnTypeGate.Kind.NUMERIC)
            {
                return (cur, next) -> GroupSemantics.identityCorresponds(cur, next)
                        || numericCorresponds(cur, next, direction);
            }
            return (cur, next) -> GroupSemantics.identityCorresponds(cur, next)
                    || (!ScalarSemantics.isMissing(cur) && !next.isMissingOrInvalid()
                            && IsoDateComparison.fires(cur.getValueAsString(),
                                    next.getValueAsString(), direction, true, false));
        };
    }


    /**
     * EL4 ({@code PLAN-engine-limits-unowned} §6a, owner EL-Q2 (a)):
     * {@code relation="same_or_next_day"} — identity <b>in disjunction with</b> the calendar-day
     * window on the two date hulls (D71). A pair corresponds when it is identical, or when both
     * cells are positionable and the hulls make neither a certain overlap ({@code cur > next},
     * D71a) nor a certain gap of two or more calendar days
     * ({@link IsoDateComparison#certainGapDays}); a pair the hulls leave open corresponds. A
     * missing, blank or unpositionable cell keeps its identity disposition (EC-87 D-3, SPEC
     * §5.2(4)).
     *
     * <p>
     * Kinds, once per run ({@code SVY OQ9}): a kindless side ⇒ identity alone; an <b>all-blank</b>
     * side takes no part — scanned <b>always</b> for this spelling and <b>before</b> any ERROR (a
     * provider types an empty column arbitrarily, XLSX Num); no kinded side left ⇒ identity alone;
     * Num/Char ⇒ the {@link ColumnTypeMismatchException} the order relations raise; a numeric side
     * ⇒ {@link ColumnTypeMismatchException} too — a number has no calendar day (R7, {@code D35});
     * Char/Char ⇒ the window.
     * </p>
     */
    private static RelationFactory dayWindowRelation(Expr.Call c)
    {
        String spelling = NextRecordRelation.SAME_OR_NEXT_DAY.spelling();
        return (table, nameIdx, valueIdx, name, value) ->
        {
            DataTableMeta meta = table.getMetaData();
            ColumnTypeGate.Kind nameKind = ColumnTypeGate.kindOf(meta.getColumn(nameIdx).getType());
            ColumnTypeGate.Kind valueKind = ColumnTypeGate
                    .kindOf(meta.getColumn(valueIdx).getType());
            if (nameKind == null || valueKind == null)
            {
                return GroupSemantics::identityCorresponds;
            }
            if (table.getColumnContent(nameIdx).isBlank())
            {
                nameKind = null;
            }
            if (table.getColumnContent(valueIdx).isBlank())
            {
                valueKind = null;
            }
            if (nameKind != null && valueKind != null && nameKind != valueKind)
            {
                throw new ColumnTypeMismatchException("column-type mismatch: " + name
                        + " is declared " + describeKind(nameKind) + " and " + value
                        + " is declared " + describeKind(valueKind) + ", but " + c.name()
                        + " relation=\"" + spelling + "\" compares the two columns, which have no"
                        + " common order; a rule compares a numeric pair or a character pair");
            }
            ColumnTypeGate.Kind kind = nameKind != null ? nameKind : valueKind;
            if (kind == null)
            {
                return GroupSemantics::identityCorresponds;
            }
            if (kind == ColumnTypeGate.Kind.NUMERIC)
            {
                throw new ColumnTypeMismatchException("column-type mismatch: " + name + " and "
                        + value + " are declared Num, but " + c.name() + " relation=\"" + spelling
                        + "\" compares ISO 8601 dates — a number has no calendar day; a rule"
                        + " compares two character date columns");
            }
            return (cur, next) -> GroupSemantics.identityCorresponds(cur, next)
                    || sameOrNextDay(cur, next);
        };
    }


    /** The day-window arm of {@link #dayWindowRelation}, on two character cells. */
    private static boolean sameOrNextDay(IDataValue cur, IDataValue next)
    {
        if (ScalarSemantics.isMissing(cur) || next.isMissingOrInvalid())
        {
            return false;
        }
        return IsoDateComparison.withinDayWindow(cur.getValueAsString(), next.getValueAsString());
    }


    /** The Num/Num arm of {@link #neighbourRelation}: the cells' own values, or-equal (D-3). */
    private static boolean numericCorresponds(IDataValue cur, IDataValue next, int direction)
    {
        if (ScalarSemantics.isMissing(cur) || next.isMissingOrInvalid())
        {
            return false;
        }
        double a = cur.getValueAsDouble();
        double b = next.getValueAsDouble();
        return !Double.isNaN(a) && !Double.isNaN(b)
                && ScalarSemantics.matchNumeric(a, b, direction, true);
    }


    private static String describeKind(ColumnTypeGate.Kind kind)
    {
        return kind == ColumnTypeGate.Kind.NUMERIC ? "Num" : "Char";
    }


    /**
     * The relation of a {@code has_next_corresponding_record} call whose operands carry the
     * {@code duration(…)} marker (runbook W1b DO): identity <b>in disjunction with</b> the duration
     * family's hull comparison ({@link IsoDurationComparison}, {@code "<="} / {@code ">="} the
     * or-equal order, the default / {@code "=="} the point equality — so {@code P1W} corresponds to
     * {@code P7D} and {@code P0D, P60W, P120W} is non-decreasing); a missing or blank cell keeps
     * exactly its identity disposition (the comparison arm answers {@code false} on it, as the date
     * arm does — EC-87 D-3).
     */
    private static GroupSemantics.NeighbourRelation durationRelation(Expr.Call c)
    {
        NextRecordRelation rel = relationOf(c);
        if (rel != null && rel.dayWindow())
        {
            // the loader's inline validator refuses this first; the declared-surface backstop
            throw unsupported(c.name() + " " + NextRecordRelation.DAY_WINDOW_DURATION_REFUSAL);
        }
        int direction = rel == null ? 0 : rel.direction();
        return (cur, next) -> GroupSemantics.identityCorresponds(cur, next)
                || (!ScalarSemantics.isMissing(cur) && !next.isMissingOrInvalid()
                        && IsoDurationComparison.fires(cur.getValueAsString(),
                                next.getValueAsString(), direction, true, false));
    }


    /** The validated {@code relation=} spelling of {@code c}, or {@code null} when absent. */
    private static @Nullable NextRecordRelation relationOf(Expr.Call c)
    {
        Expr e = c.kwargs().get("relation");
        if (e == null)
        {
            return null;
        }
        if (!(e instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.STRING)
        {
            throw unsupported(c.name() + " relation= must be a string literal");
        }
        String spelling = (String) lit.value();
        NextRecordRelation rel = NextRecordRelation.fromSpelling(spelling);
        if (rel == null)
        {
            throw unsupported(c.name() + " unknown relation= `" + spelling + "` — expected one of "
                    + NextRecordRelation.SPELLINGS);
        }
        return rel;
    }


    /**
     * Native plan for {@code is_sorted_by(TARGET, by=[asc(COL), desc(COL)…], within=COL)} — emitted
     * only under {@code not} (the {@code target_is_not_sorted_by} surface, Q1). Extracts the
     * target, the ordered sort keys of {@code by=} — each with its direction and its {@code nulls=}
     * placement (runbook W2 SB1; a blank or missing key first unless {@code nulls="last"}) — and
     * the optional {@code within=} — one column or a list, one composite key
     * ({@code PLAN-engine-corpus-unowned-gaps} UG-1, UG-D1) — then delegates to the shared
     * {@link GroupSemantics#targetIsNotSortedByViolations}. {@code keep_missings=} without
     * {@code within=} is refused ({@link #rejectKeepMissingsWithoutWithin},
     * {@code PLAN-w4-parked-engine-refusals} KM-S): the verdict reads the disposition only through
     * the within key.
     */
    private static ExprProgram.BoolPlan compileTargetIsNotSortedBy(Expr.Call c)
    {
        if (c.args().isEmpty())
        {
            throw unsupported("is_sorted_by requires the target column");
        }
        try
        {
            rejectKeepMissingsWithoutWithin(c);
        }
        catch (ExpressionException ex)
        {
            throw unsupported(messageOf(ex));
        }
        String rawTarget = groupOperandName(c.args().get(0));
        Expr by = c.kwargs().get("by");
        if (by == null)
        {
            throw unsupported("is_sorted_by requires a by=[…] sort-key list");
        }
        // W1b SK (O16): the one sort-key reader — a bare column is asc(COL), a descriptor's
        // column or a bare member may be a $ / computed member spliced at evaluation; W2 SB1
        // honours each key's direction and nulls= (D20 retired)
        List<net.cumba.corej.core.exec.SortKeys.Key> keys;
        try
        {
            keys = net.cumba.corej.core.exec.SortKeys.read(c.name(), by);
        }
        catch (ExpressionException ex)
        {
            throw unsupported(messageOf(ex));
        }
        // UG-1: optional — absent, the whole table is one group; a written empty list declines
        List<net.cumba.corej.core.exec.GroupSplice.Member> within = compositeMembers(c, "within",
                c.kwargs().get("within"), false);
        // ⚠ FOLD_BLANK_KEYS is this operator's SHIPPED default, and it is the questionable one for
        // an ordering operator — keeping blank keys chains one subject's last row to another's
        // first within each blank kind ("" its own bucket, each missing marker its own since
        // W38-A1 / Fix #249). It is preserved here so that correcting it stays an authoring
        // decision per rule.
        GroupKeyPolicy policy = groupKeyPolicy(c, GroupKeyPolicy.FOLD_BLANK_KEYS);
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            String target = resolveDomainPrefix(rawTarget, ctx);
            List<net.cumba.corej.core.exec.SortKeys.ResolvedKey> sortKeys = new ArrayList<>();
            List<String> sortVars = new ArrayList<>();
            for (net.cumba.corej.core.exec.SortKeys.ResolvedKey key : net.cumba.corej.core.exec.SortKeys
                    .resolve(c.name(), keys, ctx, false))
            {
                String column = resolveDomainPrefix(key.column(), ctx);
                // engine-language EL1: the rebuilt key keeps its num() flag (dropping it here
                // would silently order a num(COL) key as text)
                sortKeys.add(new net.cumba.corej.core.exec.SortKeys.ResolvedKey(column,
                        key.descending(), key.nulls(), key.numeric()));
                sortVars.add(column);
            }
            List<String> withinCols = within.isEmpty() ? List.of()
                    : resolveDomainPrefixes(splicePartition(c.name(), "within", within, ctx), ctx);
            return GroupSemantics.targetIsNotSortedByViolations(
                    groupReadTable(ctx, List.of(sortVars, withinCols), target), run.rowCount(),
                    target, sortKeys, withinCols, policy);
        };
    }


    /**
     * The one ascending sort key of a keyword-bound single-key reader
     * ({@code empty_within_except_last_row}, {@code has_next_corresponding_record}): {@code by=}
     * (O17, W1b SK), read from the KEYWORDS (a positional key is the loader's refusal,
     * {@code SortKeys.checkSingleKeyCall}, W4 fold R5 P1-M1), through {@link #sortKeyMember}; the
     * retired {@code ordering=} refused with its hint (W4 OR2).
     */
    private static net.cumba.corej.core.exec.SortKeys.Key orderingMember(Expr.Call c)
    {
        rejectRetiredOrdering(c);
        return sortKeyMember(c.name(),
                c.kwargs().get(net.cumba.corej.core.exec.SortKeys.PARAMETER));
    }


    /**
     * Native plan for {@code not is_unique_relationship(NAME, …)} (the positive is its
     * {@link #invert}): flags rows whose NAME/VALUE pair is not a 1:1 mapping, via the shared
     * {@link GroupSemantics}.
     */
    private static ExprProgram.BoolPlan compileNotUniqueRelationship(Expr.Call c)
    {
        if (c.args().isEmpty())
        {
            throw unsupported(c.name() + " requires a name operand");
        }
        String rawName = groupOperandName(c.args().get(0));
        // The comparator side is the keys=[…] list: one member is the single-column relationship,
        // several are a value tuple to GroupSemantics (mirroring Python's list-comparator form).
        // PLAN-language-retirements P4: the positional value is retired (keyMembers refuses it).
        List<net.cumba.corej.core.exec.GroupSplice.Member> keyMembers = keyMembers(c);
        if (keyMembers.isEmpty())
        {
            throw unsupported(c.name() + " requires keys=[…]");
        }
        return run ->
        {
            String name = resolveDomainPrefix(rawName, run.ctx());
            List<String> values = resolveDomainPrefixes(spliceMembers(c.name(),
                    net.cumba.corej.core.exec.GroupSplice.KEYS_PARAMETER, keyMembers, run.ctx()),
                    run.ctx());
            return GroupSemantics.relationshipNotUniqueViolations(
                    groupReadTable(run.ctx(), List.of(values), name), run.rowCount(), name, values);
        };
    }


    /**
     * Native plan for {@code not is_unique_set} ({@code flagDuplicates == true}) / {@code
     * is_unique_set} ({@code false}): the key tuple is the member list ({@link #uniqueSetMembers}),
     * checked for tuple (non-)uniqueness via the shared {@link GroupSemantics}. No member is
     * privileged — an absent or unresolved member is dropped uniformly, wherever it sits (D-4).
     */
    private static ExprProgram.BoolPlan compileUniqueSet(Expr.Call c, boolean flagDuplicates)
    {
        List<net.cumba.corej.core.exec.GroupSplice.Member> rawMembers = uniqueSetMembers(c);
        // Optional regex= kwarg: Python is_unique_set normalizes each matching key column to its
        // first regex match before grouping (e.g. a datetime key grouped at date granularity).
        String regex = optionalRegexLiteral(c);
        // ⚠ FOLD_BLANK_KEYS: is_(not_)unique_set's shipped contract keeps "" and a genuine
        // missing as real key components (operator-examples.md D.1's keep axis) — since W38-A1 /
        // Fix #249 each blank kind is its own KeyPart identity, so an "" tuple and a
        // missing-marker tuple are no longer duplicates of one another.
        GroupKeyPolicy policy = groupKeyPolicy(c, GroupKeyPolicy.FOLD_BLANK_KEYS);
        String fn = c.name();
        String advice = "a member of " + fn + " is a column of the dataset under evaluation,"
                + " written bare";
        return run ->
        {
            // $-ref members (e.g. $natural_key from natural_key_variables()) resolve only against
            // the run context, and a computed member (natural_key_variables() written in place,
            // W1a BS2) is evaluated on it — so splice them to their underlying column lists here,
            // through the ONE splice record_count's group= uses (GroupSplice, QNU N29): a String
            // is one name, a qualified, scalar or unresolved value ERRORs the rule (it used to
            // pass RAW and be dropped silently as an absent member). Runbook W1b UC1
            // (PLAN-engine-gap-unique-computed Q2, coordinator D2 / D3): a member whose LEVEL
            // reads the row cursor — derived over the rule's installed binding domains, never
            // from its content — is a per-row VALUE key component instead: its vector becomes a
            // reserved column of the reader's table (GroupReadTable.withValues), so the key
            // identity and the column path below run unchanged. Members are spliced one by one
            // so the authored order survives the partition.
            EvaluationContext ctx = run.ctx();
            List<String> members = new ArrayList<>(rawMembers.size());
            List<String> valueNames = new ArrayList<>(0);
            List<Vector> valueVectors = new ArrayList<>(0);
            List<Boolean> hullKeyed = new ArrayList<>(0);
            for (int i = 0; i < rawMembers.size(); i++)
            {
                net.cumba.corej.core.exec.GroupSplice.Member member = rawMembers.get(i);
                if (member instanceof net.cumba.corej.core.exec.GroupSplice.Value value
                        && net.cumba.corej.core.exec.GroupSplice.readsRowCursor(value, ctx))
                {
                    if (regex != null)
                    {
                        // the loader and stage A refuse this at load (Q4); the backstop for a
                        // program evaluated outside a loaded rule is the rule's ERROR, never a
                        // silently un-normalised key
                        throw new net.cumba.corej.core.exec.GroupSplice.GroupSpliceException("["
                                + ctx.getRuleId() + "] " + fn
                                + ": regex= applies to column members only and cannot normalise"
                                + " the value member " + value.printed());
                    }
                    String name = GroupReadTable.valueColumnName(ctx.getTable(), i);
                    members.add(name);
                    valueNames.add(name);
                    valueVectors.add(net.cumba.corej.core.exec.GroupSplice.valueVector(value, ctx));
                    hullKeyed.add(net.cumba.corej.core.exec.GroupSplice.hullKeyed(value, ctx));
                    continue;
                }
                members.addAll(net.cumba.corej.core.exec.GroupSplice.splice(fn, "member",
                        List.of(member), ctx, false, advice));
            }
            List<String> resolved = resolveDomainPrefixes(members, ctx);
            IDataTable table = GroupReadTable.withValues(GroupReadTable.of(ctx, resolved),
                    valueNames, valueVectors, hullKeyed);
            return GroupSemantics.uniqueSetViolations(table, run.rowCount(), resolved, regex,
                    flagDuplicates, policy);
        };
    }


    /**
     * Runbook W1b SS1 ({@code PLAN-engine-gap-set-of-sets} §5, Q1–Q5) — {@code
     * is_not_unique_member_set(members=[…], group=[…], keep_missings=)}: every row of a group (by
     * {@code group}) whose set of distinct {@code members} tuples equals another group's
     * ({@link GroupSemantics#notUniqueMemberSetViolations}). Both lists are read by the STRICT
     * reader ({@link #strictColumnMembers}: a quoted name is a string, R1) and splice a {@code $}
     * name list or the expression it holds at evaluation (BS2b); {@code keep_missings} governs the
     * group key and the member tuple alike under the {@code is_unique_set} fold default.
     */
    private static ExprProgram.BoolPlan compileNotUniqueMemberSet(Expr.Call c)
    {
        List<@Nullable Expr> bound = bindStrict(c);
        List<net.cumba.corej.core.exec.GroupSplice.Member> memberMembers = strictColumnMembers(
                bound.get(0), c.name(), net.cumba.corej.core.exec.GroupSplice.MEMBERS_PARAMETER);
        List<net.cumba.corej.core.exec.GroupSplice.Member> groupMembers = strictColumnMembers(
                bound.get(1), c.name(), net.cumba.corej.core.exec.GroupedAggregate.GROUP_PARAMETER);
        GroupKeyPolicy policy = groupKeyPolicyRequiringGroup(c.name(), bound.get(2), true,
                GroupKeyPolicy.FOLD_BLANK_KEYS);
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            List<String> members = resolveDomainPrefixes(spliceMembers(c.name(),
                    net.cumba.corej.core.exec.GroupSplice.MEMBERS_PARAMETER, memberMembers, ctx),
                    ctx);
            List<String> group = resolveDomainPrefixes(spliceMembers(c.name(),
                    net.cumba.corej.core.exec.GroupedAggregate.GROUP_PARAMETER, groupMembers, ctx),
                    ctx);
            return GroupSemantics.notUniqueMemberSetViolations(
                    groupReadTable(ctx, List.of(members, group)), run.rowCount(), members, group,
                    policy);
        };
    }


    /**
     * The member list of a uniqueness call, in authored order.
     *
     * <p>
     * {@code is_(not_)unique_value(X)} — the single operand <em>is</em> the whole tuple
     * ({@code List.of(X)}; D-5: never flattened, a list of one is noise).
     * </p>
     *
     * <p>
     * {@code is_(not_)unique_set([A, B, …])} — the canonical form since 2026-08-23 (owner
     * requirement #1): ONE positional LIST literal, each member a plain name
     * ({@link #groupOperandName}: a column or a {@code --}-wildcard) or a spliced member
     * ({@code GroupSplice.spliced}: a {@code $}-ref, or — W1a BS2,
     * {@code PLAN-binding-substitutability} C4 / Q1 — the expression such a binding holds, written
     * in place), spliced at evaluation by {@code GroupSplice.splice}. ⚠ This legalises a
     * {@code $}-ref in position 0, which {@link #groupOperandName} refused on the old first operand
     * — intended: since QNU N29 a {@code $} member splices through {@code GroupSplice} (a qualified
     * or non-list value is the rule's ERROR, a String is one name); D-4's "drop an unresolved
     * member" is unreachable for a loaded rule, because a dangling {@code $} is a load error.
     * </p>
     *
     * <p>
     * {@code is_(not_)unique_set($keys)} — the bare spliced operand reads as the one-member list
     * {@code f([$keys])} (BS2, C5 / Q2), and so does the expression it holds written bare. The
     * canonical form stays the documented spelling.
     * </p>
     *
     * <p>
     * ⛔ The pre-2026-08-23 spelling {@code f(A, keys=[…])} / {@code f(A, B)} / {@code f(A)} is not
     * accepted here. It is rejected at LOAD
     * ({@code RulePackageLoader.validateInlineUniqueSetShape}) so the author gets an error, not a
     * degraded rule — the {@code unsupported(...)} on this path only degrades.
     * </p>
     */
    private static List<net.cumba.corej.core.exec.GroupSplice.Member> uniqueSetMembers(Expr.Call c)
    {
        if (c.args().isEmpty())
        {
            throw unsupported(c.name() + " requires a member operand");
        }
        if (c.args().size() != 1 || c.kwargs().containsKey("keys"))
        {
            throw unsupported(c.name() + " takes one list operand: " + c.name() + "([A, B, …])");
        }
        Expr operand = c.args().get(0);
        if (!(operand instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.LIST)
        {
            // W1b UC1: a spliced member of this pair is a Value member — spliced as names when
            // dataset-level, a per-row key component when it reads the row cursor
            net.cumba.corej.core.exec.GroupSplice.Member bare = operand instanceof Expr.Lit ? null
                    : net.cumba.corej.core.exec.GroupSplice.Value.of(operand);
            if (bare == null)
            {
                throw unsupported(c.name() + "'s operand must be a list literal");
            }
            return List.of(bare);
        }
        @SuppressWarnings("unchecked")
        List<Expr> items = (List<Expr>) lit.value();
        if (items.isEmpty())
        {
            throw unsupported(c.name() + "([]) has no members");
        }
        List<net.cumba.corej.core.exec.GroupSplice.Member> out = new ArrayList<>(items.size());
        for (Expr item : items)
        {
            net.cumba.corej.core.exec.GroupSplice.Member spliced = net.cumba.corej.core.exec.GroupSplice.Value
                    .of(item);
            out.add(spliced != null ? spliced
                    : new net.cumba.corej.core.exec.GroupSplice.Name(groupOperandName(item)));
        }
        return out;
    }


    /** The {@code regex=} kwarg as a string literal, or {@code null} when absent / non-literal. */
    private static @Nullable String optionalRegexLiteral(Expr.Call c)
    {
        Expr regexExpr = c.kwargs().get("regex");
        if (regexExpr instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING)
        {
            return (String) lit.value();
        }
        return null;
    }


    /**
     * Native plan for {@code is_inconsistent_across_dataset(NAME, keys=[…], include_empty=…)}:
     * flags every row whose group (by the {@code keys} columns) holds more than one distinct NAME
     * value, via the shared {@link GroupSemantics}. {@code include_empty=true} (Fix #121,
     * Java-only, default {@code false}) disables the D.2 emptiness-exception so a blank NAME value
     * participates (folded to the canonical {@code ""}). A {@code keys=} member that reads the row
     * cursor ({@code coalesce(--MODIFY, --TERM)}, or a {@code $} binding holding it) is a per-row
     * VALUE key component ({@code PLAN-engine-per-row-key-expression}, the W1b UC1 path of
     * {@link #compileUniqueSet}); a list without one compiles to the column path unchanged.
     */
    private static ExprProgram.BoolPlan compileInconsistentAcrossDataset(Expr.Call c)
    {
        if (c.args().isEmpty())
        {
            throw unsupported("is_inconsistent_across_dataset requires a name operand");
        }
        String rawName = groupOperandName(c.args().get(0));
        List<net.cumba.corej.core.exec.GroupSplice.Member> keyMembers = keyMembers(c);
        boolean includeEmpty = includeEmptyKwarg(c);
        GroupKeyPolicy policy = groupKeyPolicy(c, GroupKeyPolicy.DROP_MISSING_KEYS);
        if (keyMembers.stream()
                .noneMatch(m -> m instanceof net.cumba.corej.core.exec.GroupSplice.Value))
        {
            // no member can be a per-row value: the column / splice path, as it always was
            return run ->
            {
                String name = resolveDomainPrefix(rawName, run.ctx());
                List<String> keys = resolveDomainPrefixes(spliceMembers(c.name(),
                        net.cumba.corej.core.exec.GroupSplice.KEYS_PARAMETER, keyMembers,
                        run.ctx()), run.ctx());
                return GroupSemantics.inconsistentAcrossDatasetViolations(
                        groupReadTable(run.ctx(), List.of(keys), name), name, keys, run.rowCount(),
                        includeEmpty, policy);
            };
        }
        String fn = c.name();
        return run ->
        {
            // PLAN-engine-per-row-key-expression (rule round 2026-10-15-b, batch 8 #9): a keys=
            // member whose LEVEL reads the row cursor — the coding key coalesce(--MODIFY, --TERM),
            // inline or bound — is a per-row VALUE key component, exactly as at is_unique_set's
            // members (W1b UC1, compileUniqueSet): its vector becomes a reserved column of the
            // reader's table (GroupReadTable.withValues), so the KeyPart identity, the missing-key
            // policy and the minority verdict run unchanged over it. Members are spliced one by
            // one so the authored order survives.
            EvaluationContext ctx = run.ctx();
            String name = resolveDomainPrefix(rawName, ctx);
            List<String> members = new ArrayList<>(keyMembers.size());
            List<String> valueNames = new ArrayList<>(1);
            List<Vector> valueVectors = new ArrayList<>(1);
            List<Boolean> hullKeyed = new ArrayList<>(1);
            for (int i = 0; i < keyMembers.size(); i++)
            {
                net.cumba.corej.core.exec.GroupSplice.Member member = keyMembers.get(i);
                if (member instanceof net.cumba.corej.core.exec.GroupSplice.Value value
                        && net.cumba.corej.core.exec.GroupSplice.readsRowCursor(value, ctx))
                {
                    String reserved = GroupReadTable.valueColumnName(ctx.getTable(), i);
                    members.add(reserved);
                    valueNames.add(reserved);
                    valueVectors.add(net.cumba.corej.core.exec.GroupSplice.valueVector(value, ctx));
                    hullKeyed.add(net.cumba.corej.core.exec.GroupSplice.hullKeyed(value, ctx));
                    continue;
                }
                members.addAll(
                        spliceMembers(fn, net.cumba.corej.core.exec.GroupSplice.KEYS_PARAMETER,
                                List.of(member), ctx));
            }
            List<String> keys = resolveDomainPrefixes(members, ctx);
            IDataTable table = GroupReadTable.withValues(groupReadTable(ctx, List.of(keys), name),
                    valueNames, valueVectors, hullKeyed);
            return GroupSemantics.inconsistentAcrossDatasetViolations(table, name, keys,
                    run.rowCount(), includeEmpty, policy);
        };
    }


    /**
     * The effective {@link GroupKeyPolicy} for a group-aware operator call: the operator family's
     * shipped default, with an authored {@code keep_missings=} kwarg overriding its
     * {@code keepMissings} disposition.
     *
     * <p>
     * ⚠ The {@code base} argument carries the family's <b>default</b>, and those defaults are not
     * uniform — {@code not is_unique_set} and {@code target_is_not_sorted_by} fold a blank key
     * while the {@code within:}-keyed operators and {@code is_inconsistent_across_dataset} discard
     * it. Pass each call site's own default; do not standardise it here, or this phase would move
     * findings.
     * </p>
     *
     * <p>
     * ⚠⚠ This validates the <b>inline</b> (Form A) surface — the one shipped rules actually execute
     * through, since they inline their operations. {@code CheckToExpr} validates the declared
     * surface. A malformed value must be rejected on <em>both</em>; an earlier parameter's
     * validation was bypassed on exactly this path until its own review caught it.
     * </p>
     */
    private static GroupKeyPolicy groupKeyPolicy(Expr.Call c, GroupKeyPolicy base)
    {
        // Unconditionally, before the keep_missings= kwarg is read (combined review of runbook
        // W2–W8, W8 M1): inside the `e == null` arm a keyword keep_missings= skipped the check, so
        // has_multiple_values_for(COHORTN, COHORT, USUBJID, keep_missings=true) loaded and ran
        // UNGROUPED, its positional `within` silently dropped.
        rejectPositionalKeywordOnly(c);
        Expr e = c.kwargs().get("keep_missings");
        if (e == null)
        {
            return base;
        }
        if (!(e instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.BOOL)
        {
            throw unsupported(c.name() + " keep_missings= must be a boolean literal");
        }
        return base.withKeepMissings((Boolean) lit.value());
    }

    /**
     * The parameters the pre-existing compiler-dispatched grouped readers read from the call's
     * <b>keywords only</b>: {@code keep_missings} (W1 review round 2, L-12) and {@code within}
     * (runbook W8, {@code PLAN-retire-operation-surface} D-W8-7). The descriptor Stage A binds the
     * call through ({@code CompilerDispatchedCalls}) declares each as an ordinary optional
     * parameter, so a positional one bound cleanly and was then silently ignored — the rule ran on
     * its default disposition / ungrouped. Wave 1's own grouped callables read the bound slot
     * ({@link #groupKeyPolicyRequiringGroup}); for these older readers a positional spelling is a
     * load error naming the keyword (chosen over reading the slot: a load error changes no
     * verdict). Measured per reader: {@code has_multiple_values_for} is the one whose optional
     * slots are reachable by position — every other reader is loud on its own diagnostic first.
     */
    private static final Set<String> KEYWORD_ONLY_PARAMETERS = Set.of("keep_missings", "within");

    /**
     * Refuses a positional argument bound to a {@link #KEYWORD_ONLY_PARAMETERS keyword-only}
     * parameter, naming the keyword spelling. A call that does not bind is left to the reader's own
     * diagnostics.
     */
    private static void rejectPositionalKeywordOnly(Expr.Call c)
    {
        FunctionDescriptor descriptor = FunctionRegistry.descriptor(c.name());
        if (descriptor == null)
        {
            return;
        }
        List<Parameter> params = descriptor.parameters();
        List<@Nullable Expr> bound;
        try
        {
            bound = ArgumentBinder.bind(descriptor, c);
        }
        catch (RuntimeException _)
        {
            return; // arity is Stage A's and the reader's to report
        }
        List<String> names = new ArrayList<>(2);
        List<String> spellings = new ArrayList<>(2);
        for (int i = 0; i < params.size() && i < bound.size(); i++)
        {
            Expr slot = bound.get(i);
            String name = params.get(i).name();
            if (slot != null && KEYWORD_ONLY_PARAMETERS.contains(name)
                    && !c.kwargs().containsKey(name))
            {
                String value = slot instanceof Expr.Lit lit && lit.kind() != Expr.LitKind.LIST
                        ? String.valueOf(lit.value())
                        : ExpressionPrinter.print(slot);
                names.add("`" + name + "`");
                spellings.add(name + "=" + value);
            }
        }
        if (!names.isEmpty())
        {
            boolean one = names.size() == 1;
            throw unsupported(String.join(", ", names) + " on " + c.name() + (one ? " is" : " are")
                    + " read by keyword only — write " + String.join(", ", spellings)
                    + "; a positional " + String.join(" / ", names).replace("`", "")
                    + (one ? " was" : " were") + " bound and then ignored");
        }
    }


    /**
     * Reads the optional {@code include_empty=} kwarg (Fix #121): absent → {@code false}; otherwise
     * it must be a boolean literal.
     */
    private static boolean includeEmptyKwarg(Expr.Call c)
    {
        Expr e = c.kwargs().get("include_empty");
        if (e == null)
        {
            return false;
        }
        if (!(e instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.BOOL)
        {
            throw unsupported(c.name() + " include_empty= must be a boolean literal");
        }
        return (Boolean) lit.value();
    }


    /**
     * Native plan for {@code inconsistent_enumerated_columns(NAME)}: flags rows with a gap in the
     * {@code NAME, NAME1, NAME2, …} enumerated-column sequence, via the shared
     * {@link GroupSemantics}.
     */
    private static ExprProgram.BoolPlan compileInconsistentEnumeratedColumns(Expr.Call c)
    {
        if (c.args().isEmpty())
        {
            throw unsupported("inconsistent_enumerated_columns requires a name operand");
        }
        String rawName = groupOperandName(c.args().get(0));
        return run ->
        {
            String name = resolveDomainPrefix(rawName, run.ctx());
            return GroupSemantics.inconsistentEnumeratedColumnsViolations(
                    GroupReadTable.ofEnumerated(run.ctx(), name), name, run.rowCount());
        };
    }


    /**
     * Native plan for the negation of the contains family — {@code contains_all(SOURCE, REQUIRED)}
     * is its {@link #invert}, and the {@code $}-operation form {@code contains_all($a, $b)} — via
     * the shared {@link GroupSemantics} / {@link Primitives} verdicts, from the
     * {@linkplain #containsShape one classification} the stage-A gate runs.
     *
     * <p>
     * <b>The source</b> is the allowed set, resolved once per run ({@link SourceKind}; a
     * value-level codelist accessor source is read per record instead, by
     * {@link #compileContainsAllPerRecord}, which the dispatch routes it to): a column's distinct
     * values (absent column ⇒ {@code null}), a {@code $}-operation list (no key of the context ⇒
     * the rule's error naming it, NV11; present-but-non-collection ⇒ the EMPTY set, the
     * distinct-source-value contract), a list-valued accessor's member set (CT-004, Fix #329: a
     * null / no-list answer is the empty set, so any required token fires — rules guard with
     * {@code var_codelist_extensible("LIBRARY") == false}), or — since
     * {@code PLAN-set-operator-computed-operand} — any other dataset-level expression, read once
     * per run (per variable under iteration) exactly as the {@code $}-binding holding it would be
     * (SO-C1 / SO-C2; a per-row expression is refused at load by {@code ListOperandLevel}, bound
     * and inline alike — SO-C4).
     * </p>
     *
     * <p>
     * <b>The required operand's branch is chosen by LEVEL, never by syntax</b> (SO-C3 b): a
     * positional list literal is {@link #listLiteralValues} — the very list its binding would hold,
     * in every branch (confirmation look F2; SO-C3 c, SEND-0112.1's shape); a {@code $}-binding or
     * any other expression is read at run by its level ({@code GroupSplice.readsRowCursor} over the
     * installed binding domains, the UC1 / D2 read — computed once per run, never per row, and
     * never at plan-build time, which would carry one rule's binding domains into another through
     * the structural plan cache): a ROW-cursor operand ({@code split_by(--SPEC, "/")},
     * {@code split_by(value(), ";")} or a {@code $} holding one — the T9 branch) is judged <b>per
     * row</b> through {@link Primitives#notContainsAllTokens} (the row fires when any of its tokens
     * is outside the allowed set; a null / non-list / empty-list cell never fires; an absent source
     * ⇒ no row), every other operand (a {@code $}-list, a per-variable accessor, a computed
     * dataset-level list) is the <b>dataset-level</b> verdict
     * {@link GroupSemantics#notContainsAllVerdict} over its
     * {@link GroupSemantics#operationStringList} (an absent source ⇒ every row, an absent required
     * list ⇒ no row). Before SO-C3 a {@code Call} went per row and a {@code $} went dataset-level
     * by syntax, so {@code $r: upper("a")} and the inline {@code upper("a")} answered differently
     * (P0 M-3). Plans are built at compile time for every required operand (the token vector
     * through {@link #operandPlan}, the dataset-level read through an eager {@link #compileBinding}
     * — review L3), so a shape the compile refuses is a load error.
     * </p>
     */
    private static ExprProgram.BoolPlan compileNotContainsAll(Expr.Call c)
    {
        // PACK I E2, review fold H1 / M1: the call in its bound positional form, read by the one
        // classification the stage-A gate runs (setSourceRefusal → containsShape) — a shape it
        // refuses is a load error upstream and never reaches the branches below.
        Expr.Call bound = canonicalCall(c);
        ContainsShape shape = containsShape(bound);
        // PLAN-corej-case-insensitive-compare CI-Q9 (a): case_sensitive=false folds both member
        // sets under upper — the source's once per run, the required members once (a literal) or
        // once per run, a per-row token on its lookup
        ValuePlan flagP = caseSensitiveFlagPlan(bound, 2);
        java.util.function.Function<EvalRun, @Nullable Set<Object>> allowedOf = foldedWhenAsked(
                allowedSet(shape), flagP);
        String sourceName = shape.sourceName();
        boolean sourceIsBinding = shape.sourceKind() == SourceKind.BINDING;
        return switch (shape.requiredKind())
        {
        case LIST_LITERAL ->
        {
            List<Object> members = GroupSemantics.operationStringList(shape.literalMembers());
            List<Object> foldedMembers = CaseFold.foldComponents(members);
            yield run ->
            {
                EvaluationContext ctx = run.ctx();
                if (sourceIsBinding && !ctx.getVariables().containsKey(sourceName))
                {
                    throw noOperand(sourceName, DOLLAR_NOT_DEFINED); // NV11 class (i)
                }
                return GroupSemantics.notContainsAllVerdict(allowedOf.apply(run),
                        caseInsensitive(flagP, run) ? foldedMembers : members, run.rowCount());
            };
        }
        case BINDING, COMPUTED ->
        {
            Expr required = Objects.requireNonNull(shape.required());
            ValuePlan tokensPlan = operandPlan(required, true);
            java.util.function.Function<EvaluationContext, @Nullable Object> requiredValueOf = datasetLevelRequired(
                    required);
            yield run ->
            {
                EvaluationContext ctx = run.ctx();
                if (sourceIsBinding && !ctx.getVariables().containsKey(sourceName))
                {
                    throw noOperand(sourceName, DOLLAR_NOT_DEFINED); // NV11 class (i)
                }
                boolean fold = caseInsensitive(flagP, run);
                Set<Object> allowed = allowedOf.apply(run);
                if (net.cumba.corej.core.exec.GroupSplice.readsRowCursor(required, ctx))
                {
                    Vector tokens = tokensPlan.eval(run);
                    if (allowed == null)
                    {
                        return new BitSet();
                    }
                    return Primitives.notContainsAllTokens(tokens, allowed, run.rowCount(), fold);
                }
                List<Object> requiredMembers = GroupSemantics
                        .operationStringList(requiredValueOf.apply(ctx));
                return GroupSemantics.notContainsAllVerdict(allowed,
                        fold ? CaseFold.foldComponents(requiredMembers) : requiredMembers,
                        run.rowCount());
            };
        }
        };
    }


    /**
     * The dataset-level reading of a contains-family required operand that is no list literal: a
     * {@code $}-reference through the context ({@link #definedVariable}, the rule's error when the
     * context lacks it), any other expression as the binding holding it would be read
     * ({@code GroupSplice.datasetLevelValue}, compiled eagerly — review L3).
     */
    private static java.util.function.Function<EvaluationContext, @Nullable Object> datasetLevelRequired(
            Expr required)
    {
        if (required instanceof Expr.Ref ref)
        {
            String requiredName = ref.name();
            return ctx -> definedVariable(ctx, requiredName);
        }
        BindingProgram requiredProgram = compileBinding(required);
        return ctx -> net.cumba.corej.core.exec.GroupSplice.datasetLevelValue(requiredProgram, ctx);
    }


    /**
     * Whether a contains-family call reads a value-level codelist accessor written in place as its
     * source ({@link SourceKind#PER_RECORD_ACCESSOR}) — the call in its bound canonical form, as
     * {@link #containsShape} reads it.
     */
    private static boolean readsPerRecordSource(Expr.Call call)
    {
        return containsShape(canonicalCall(call)).sourceKind() == SourceKind.PER_RECORD_ACCESSOR;
    }


    /**
     * {@code PLAN-engine-gap-per-record-list-membership} (engine gap G-630; PRL-Q1 / PRL-Q2 /
     * PRL-Q3 (a), owner 2026-11-27): {@code contains_all} ({@code negate == false}) and
     * {@code not contains_all} ({@code negate == true}) over a value-level codelist accessor
     * written in place as the source ({@code vlm_codelist_coded_values} /
     * {@code vlm_codelist_coded_codes}). The source is read <b>per record</b>: each row's allowed
     * set is the list of the value-level definition that record meets, classified as
     * {@link #vlmListMembership} classifies it ({@link Primitives.MemberSet}, compared as key
     * components). The required operand is read as in every other branch, its branch chosen by
     * LEVEL at run (SO-C3 b): a per-row token list ({@code split_by(value(), ";")}) row by row, a
     * list literal or any dataset-level list once per run.
     *
     * <p>
     * A record whose list is absent (no definition matched), missing or empty (a definition without
     * coded values) decides <b>nothing</b> — neither form is true there, the "no codelist
     * constraint applies" reading {@code in} / {@code not in} give against the same accessor (F7) —
     * and so does a record whose required token list is missing. That is why the negative is its
     * own plan ({@link #compileNegativeGroupOperator}), never the flip of the positive. Every
     * element decided as {@code in} decides it (D81: membership is {@code ==}); under
     * {@code case_sensitive=false} both sides are folded (CI-Q9 (a)). Every other per-row source
     * stays {@code ListOperandLevel}'s level refusal (PRL-Q2 (a)).
     * </p>
     */
    private static ExprProgram.BoolPlan compileContainsAllPerRecord(Expr.Call c, boolean negate)
    {
        Expr.Call bound = canonicalCall(c);
        ContainsShape shape = containsShape(bound);
        ValuePlan flagP = caseSensitiveFlagPlan(bound, 2);
        ValuePlan sourceP = operandPlan(shape.source(), true);
        if (shape.requiredKind() == RequiredKind.LIST_LITERAL)
        {
            List<Object> members = GroupSemantics.operationStringList(shape.literalMembers());
            List<Object> foldedMembers = CaseFold.foldComponents(members);
            return run ->
            {
                boolean fold = caseInsensitive(flagP, run);
                return Primitives.containsAllPerRecord(sourceP.eval(run),
                        fold ? foldedMembers : members, run.rowCount(), fold, negate);
            };
        }
        Expr required = Objects.requireNonNull(shape.required());
        ValuePlan tokensPlan = operandPlan(required, true);
        java.util.function.Function<EvaluationContext, @Nullable Object> requiredValueOf = datasetLevelRequired(
                required);
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            boolean fold = caseInsensitive(flagP, run);
            Vector sources = sourceP.eval(run);
            if (net.cumba.corej.core.exec.GroupSplice.readsRowCursor(required, ctx))
            {
                return Primitives.containsAllPerRecordTokens(sources, tokensPlan.eval(run),
                        run.rowCount(), fold, negate);
            }
            List<Object> requiredMembers = GroupSemantics
                    .operationStringList(requiredValueOf.apply(ctx));
            return Primitives.containsAllPerRecord(sources,
                    fold ? CaseFold.foldComponents(requiredMembers) : requiredMembers,
                    run.rowCount(), fold, negate);
        };
    }


    /**
     * The plan of the {@code case_sensitive=} flag at {@code slot} of a call in its bound canonical
     * form ({@link #canonicalCall}) — {@code null} when the slot is absent (the case-sensitive
     * default); a condition written in place is read once per run as the binding holding it
     * ({@link #datasetLevelFlagPlan}), any other operand as a value (CI-Q9 (a), the registry tail's
     * reading of a per-call flag).
     */
    private static @Nullable ValuePlan caseSensitiveFlagPlan(Expr.Call bound, int slot)
    {
        if (bound.args().size() <= slot)
        {
            return null;
        }
        Expr flag = bound.args().get(slot);
        return isConditionExpr(flag) ? datasetLevelFlagPlan(flag, CaseFold.CASE_SENSITIVE_DEFAULT)
                : valuePlan(flag);
    }


    /** Whether the flag plan asks for a case-insensitive compare in {@code run} (CI-Q9 (a)). */
    private static boolean caseInsensitive(@Nullable ValuePlan flagP, EvalRun run)
    {
        return flagP != null && !CaseFold.caseSensitive(flagP.eval(run), run.rowCount());
    }


    /** {@code allowedOf}, its members folded when the flag asks for it (CI-Q9 (a)). */
    private static java.util.function.Function<EvalRun, @Nullable Set<Object>> foldedWhenAsked(
            java.util.function.Function<EvalRun, @Nullable Set<Object>> allowedOf,
            @Nullable ValuePlan flagP)
    {
        if (flagP == null)
        {
            return allowedOf;
        }
        return run -> caseInsensitive(flagP, run) ? CaseFold.foldComponents(allowedOf.apply(run))
                : allowedOf.apply(run);
    }


    /** The contains family's allowed set — its source, read once per run ({@link SourceKind}). */
    private static java.util.function.Function<EvalRun, @Nullable Set<Object>> allowedSet(
            ContainsShape shape)
    {
        String sourceName = shape.sourceName();
        return switch (shape.sourceKind())
        {
        case ACCESSOR ->
        {
            ValuePlan sourceP = operandPlan(shape.source(), true);
            // Both sides compare as key components (PLAN-member-set-identity-hardening, review
            // rounds 1-2): a missing member is its MissingMember identity, satisfied only by
            // the same missing token and never by a present "." (D34 #5-2, W38-A1 part 4).
            yield run -> listAccessorSet(sourceP, run).asComponents();
        }
        // read per record by compileContainsAllPerRecord, never as one allowed set
        case PER_RECORD_ACCESSOR -> throw new IllegalStateException(
                "a per-record source has no allowed set read once per run");
        case BINDING -> run -> GroupSemantics
                .distinctOperationValues(definedVariable(run.ctx(), sourceName));
        case COLUMN -> run -> distinctSourceValues(run.ctx(),
                resolveDomainPrefix(sourceName, run.ctx()), run.rowCount());
        case COMPUTED ->
        {
            BindingProgram sourceProgram = compileBinding(shape.source());
            yield run -> GroupSemantics
                    .distinctOperationValues(net.cumba.corej.core.exec.GroupSplice
                            .datasetLevelValue(sourceProgram, run.ctx()));
        }
        };
    }


    /**
     * Native plan for {@code has_same_values(NAME)}: flags all rows when every non-missing NAME
     * value is identical, via the shared {@link GroupSemantics}.
     */
    private static ExprProgram.BoolPlan compileHasSameValues(Expr.Call c)
    {
        if (c.args().isEmpty())
        {
            throw unsupported("has_same_values requires a name operand");
        }
        String rawName = groupOperandName(c.args().get(0));
        return run ->
        {
            String name = resolveDomainPrefix(rawName, run.ctx());
            return GroupSemantics.hasSameValuesViolations(GroupReadTable.of(run.ctx(), name), name,
                    run.rowCount());
        };
    }


    /**
     * Native plan for the negation of {@code shares_elements_with(NAME, VALUE)} (the positive is
     * its {@link #invert}) — a broadcast set-intersection verdict over dataset-level lists: the
     * NAME and VALUE operands each resolve as a {@code $}-context variable or a dataset-level
     * expression; either side unresolvable ⇒ every row flagged. The verdict itself is
     * {@link GroupSemantics#sharesNoElementsVerdict}.
     */
    private static ExprProgram.BoolPlan compileSharesNoElementsWith(Expr.Call c)
    {
        if (c.args().isEmpty())
        {
            throw unsupported(c.name() + " requires a name operand");
        }
        // Runbook W1b SH (PLAN-binding-substitutability G1; coordinator D21): a $-reference keeps
        // its path (the context's hand-over value); any other operand is the expression a binding
        // would hold, evaluated once over the rule's dataset as a computed splice member is
        // (GroupSplice.datasetLevelValue) — so the two spellings answer alike. A per-row operand
        // is refused at load (ListOperandLevel), bound and inline alike.
        SetOperand nameOperand = SetOperand.of(c.args().get(0));
        if (c.args().size() < 2)
        {
            // PLAN-language-retirements P2: the keys= spelling of the values is retired
            throw unsupported(c.name() + " requires a value operand");
        }
        SetOperand valueOperand = SetOperand.of(c.args().get(1));
        java.util.function.Function<EvaluationContext, @Nullable Object> valueSetOf = valueOperand::resolve;
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            // CheckEvaluator.evaluateLeaf guard: a $-NAME absent from the context short-circuits
            // to an empty result BEFORE the operator's flag-all null contract can apply.
            if (nameOperand.absent(ctx))
            {
                return new BitSet();
            }
            return GroupSemantics.sharesNoElementsVerdict(nameOperand.resolve(ctx),
                    valueSetOf.apply(ctx), run.rowCount());
        };
    }

    /**
     * One operand of a set operator ({@code shares_(no_)elements_with} since runbook W1b SH; the
     * ordered-subset family since {@code PLAN-set-operator-computed-operand} SO-C3 a): a
     * {@code $}-reference resolved through the context (the shipped path; any other reference is
     * unresolvable, {@code null} — the ordered family refuses one at compile, review r2 M2), or an
     * expression evaluated once per run as a dataset-level value — the binding program the
     * expression would hold as a {@code $}-binding, compiled <b>eagerly</b> (review L3: an operand
     * stage A passes but {@link #compileBinding} refuses is a load error, never a run ERROR) and
     * read as {@code GroupSplice.datasetLevelValue} reads a computed splice member.
     */
    private record SetOperand(@Nullable String ref, @Nullable BindingProgram program)
    {

        static SetOperand of(Expr operand)
        {
            return operand instanceof Expr.Ref r ? new SetOperand(r.name(), null)
                    : new SetOperand(null, compileBinding(operand));
        }


        boolean absent(EvaluationContext ctx)
        {
            return ref != null && ref.startsWith("$") && !ctx.getVariables().containsKey(ref);
        }


        /** A {@code $}-reference's hand-over, any other reference {@code null}, else the value. */
        @Nullable
        Object resolve(EvaluationContext ctx)
        {
            if (ref != null)
            {
                return ref.startsWith("$") ? definedVariable(ctx, ref) : null;
            }
            return value(ctx);
        }


        private @Nullable Object value(EvaluationContext ctx)
        {
            return net.cumba.corej.core.exec.GroupSplice
                    .datasetLevelValue(Objects.requireNonNull(program), ctx);
        }
    }

    /**
     * Native plan for {@code not is_ordered_subset_of(NAME, VALUE)} (the positive is its
     * {@link #invert}) — a broadcast order-preserving subsequence verdict over two dataset-level
     * lists ({@link OrderedSubsetShape}): a {@code $}-reference keeps its path
     * ({@code ctx.resolveVariable}); any other expression is read once per run as the binding
     * holding it would be (SO-C3 a); any other reference — a column — is the shape refusal (review
     * r2 M2). Either side unresolvable (a {@code $} that is present but answers no list) ⇒ NO row
     * flagged. The verdict itself is {@link GroupSemantics#isNotOrderedSubsetVerdict}.
     */
    private static ExprProgram.BoolPlan compileIsNotOrderedSubsetOf(Expr.Call c)
    {
        // PACK I E2, review fold H1 / M1: the bound positional form, read by the one
        // classification the stage-A gate runs (setSourceRefusal → orderedSubsetShape).
        OrderedSubsetShape shape = orderedSubsetShape(canonicalCall(c));
        SetOperand name = shape.name();
        SetOperand value = shape.value();
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            // CheckEvaluator.evaluateLeaf guard (same outcome as the operator's null contract —
            // no rows — but mirrored explicitly so the present-but-null case stays faithful).
            if (name.absent(ctx))
            {
                return new BitSet();
            }
            return GroupSemantics.isNotOrderedSubsetVerdict(name.resolve(ctx), value.resolve(ctx),
                    run.rowCount());
        };
    }

    /**
     * The operators whose {@code keep_missings=} is read only through their {@code within=} key —
     * without one the argument has no effect ({@link #rejectKeepMissingsWithoutWithin}).
     */
    private static final Set<String> KEEP_MISSINGS_NEEDS_WITHIN = Set.of("has_multiple_values_for",
            "is_sorted_by");

    /**
     * Runbook W4 KM (§3 table B, coordinator W4-D4): {@code keep_missings=} on
     * {@code has_multiple_values_for} without {@code within=} — the ungrouped arm never reads the
     * disposition, so it would have no effect; the loader raises it as the rule's load error
     * ({@code RulePackageLoader}), {@link #compileHasMultipleValuesFor} refuses the same call.
     * {@code PLAN-w4-parked-engine-refusals} KM-S: the same on {@code is_sorted_by}, whose ordering
     * verdict reads the disposition only through its {@code within=} key (with none every row is in
     * one group); {@link #compileTargetIsNotSortedBy} refuses the same call.
     *
     * @param c
     *            a call
     * @throws ExpressionException
     *             for {@code has_multiple_values_for(…, keep_missings=…)} or
     *             {@code is_sorted_by(…, keep_missings=…)} without {@code within=}, or with the
     *             empty {@code within=[]} (W4 fold, R5 P1-L2)
     */
    public static void rejectKeepMissingsWithoutWithin(Expr.Call c)
    {
        // Only has_multiple_values_for takes a positional within (its third positional, counted
        // below); on is_sorted_by a positional within is refused on its own, naming the keyword
        // (rejectPositionalKeywordOnly). W4 fold (R5 P1-L2): an empty within=[] groups by nothing
        // (the ungrouped arm), so it counts as no within= — the non-empty check
        // is_last_in_group's group= has. (Since the T2 review of
        // PLAN-engine-corpus-unowned-gaps the empty list is refused on its own too,
        // rejectEmptyPartition; this check runs first, so the message names keep_missings.)
        Expr within = c.kwargs().get("within");
        boolean noWithin = within == null || (within instanceof Expr.Lit lit
                && lit.kind() == Expr.LitKind.LIST && ((List<?>) lit.value()).isEmpty());
        if (KEEP_MISSINGS_NEEDS_WITHIN.contains(c.name()) && c.kwargs().containsKey("keep_missings")
                && noWithin && (!"has_multiple_values_for".equals(c.name()) || c.args().size() < 3))
        {
            throw new ExpressionException("`keep_missings` on " + c.name()
                    + " requires `within=`; with no grouping key it would have no effect");
        }
    }


    /**
     * The load seam of the grouped family's partition slots
     * ({@code PLAN-engine-corpus-unowned-gaps} UG-1, UG-D1; W4 review LOW-1 before it):
     * {@code within=} of {@code is_sorted_by}, {@code present_on_multiple_rows_within} and
     * {@code has_next_corresponding_record}, and {@code empty_within_except_last_row}'s
     * {@code group} (positional, or by keyword), take one column or a list (one composite key);
     * only an EMPTY list is refused, with the compiler's message ({@link #compositeMembers}). The
     * same for {@code has_multiple_values_for}'s {@code within=}
     * ({@code PLAN-engine-corpus-unowned-gaps} T2 review), whose components may nest (EC-24): its
     * empty list, or an empty coalesce group in it, read as no {@code within=} — the whole table
     * one group ({@link #compileHasMultipleValuesFor} refuses the same call). Called by the
     * loader's tailored readers ({@code SortKeys.checkSingleKeyCall},
     * {@code SortKeys.checkSortKeyCall}, {@code RulePackageLoader}), because the compiler's refusal
     * only degrades an INLINE Check — a binding reports it as the load error, an inline Check would
     * not. An absent operand passes: it is the compiler arm's own refusal (or, on
     * {@code is_sorted_by}, one group).
     *
     * @param c
     *            a call
     * @throws ExpressionException
     *             for a written empty list in a partition slot, or an empty coalesce group in
     *             {@code has_multiple_values_for}'s {@code within=}
     */
    public static void rejectEmptyPartition(Expr.Call c)
    {
        Expr within = c.kwargs().get("within");
        if ("has_multiple_values_for".equals(c.name()))
        {
            // its within= components may nest (EC-24 coalesce groups), which withinColumns does
            // not read: the empty list, or an empty group in it, is refused by its literal shape
            if (within instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST)
            {
                List<?> items = (List<?>) lit.value();
                if (items.isEmpty())
                {
                    throw new ExpressionException(
                            c.name() + " requires at least one within column");
                }
                for (Object item : items)
                {
                    if (item instanceof Expr.Lit inner && inner.kind() == Expr.LitKind.LIST
                            && ((List<?>) inner.value()).isEmpty())
                    {
                        throw new ExpressionException(c.name() + " requires at least one column"
                                + " in each within= coalesce group");
                    }
                }
            }
            return;
        }
        if (within != null && withinColumns(within).isEmpty())
        {
            throw new ExpressionException(c.name() + " requires at least one within column");
        }
        if ("empty_within_except_last_row".equals(c.name()))
        {
            // only the written empty list: any other malformed group (a quoted name, R1) stays the
            // compiler arm's refusal, as before UG-1
            Expr group = c.args().size() > 1 ? c.args().get(1) : c.kwargs().get("group");
            if (group instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST
                    && ((List<?>) lit.value()).isEmpty())
            {
                throw new ExpressionException(c.name() + " requires at least one group column");
            }
        }
    }


    /**
     * The key members of a relationship / consistency call: the {@code keys=} list (a positional
     * key / value after the name is retired, {@code PLAN-language-retirements} P3 / P4 — refused
     * here too, as the loader and {@code compileBoolCall} refuse it), whose members splice since
     * W1a BS2b ({@code PLAN-binding-substitutability} C6, ruled Q2): a {@code $} reference or a
     * computed expression ({@code GroupSplice.spliced}) is spliced at evaluation
     * ({@link #spliceMembers}) into the column names it holds, and the bare {@code keys=$names} /
     * {@code keys=<expression>} is the one-member list (C5); a bare column keeps the load error. At
     * a value-admitting slot ({@code GroupSplice.admitsValueMember}: the {@code keys=} of
     * {@code is_inconsistent_across_dataset}) such a member is a {@code GroupSplice.Value}, read
     * per row when its level reads the row cursor ({@code PLAN-engine-per-row-key-expression}).
     */
    private static List<net.cumba.corej.core.exec.GroupSplice.Member> keyMembers(Expr.Call c)
    {
        String retiredPositional = net.cumba.corej.core.expr.RetiredSpellings.parameterRefusal(c);
        if (retiredPositional != null)
        {
            throw unsupported(retiredPositional);
        }
        List<net.cumba.corej.core.exec.GroupSplice.Member> members = new ArrayList<>();
        Expr keys = c.kwargs().get(net.cumba.corej.core.exec.GroupSplice.KEYS_PARAMETER);
        // PLAN-engine-per-row-key-expression: at a value-admitting keys= slot
        // (is_inconsistent_across_dataset) a spliced member is a Value member — spliced as names
        // when dataset-level, a per-row key component when it reads the row cursor (W1b UC1)
        boolean valueMembers = net.cumba.corej.core.exec.GroupSplice.admitsValueMember(c.name(),
                net.cumba.corej.core.exec.GroupSplice.KEYS_PARAMETER);
        if (keys instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST)
        {
            @SuppressWarnings("unchecked")
            List<Expr> items = (List<Expr>) lit.value();
            for (Expr item : items)
            {
                net.cumba.corej.core.exec.GroupSplice.Member spliced = keyMember(item,
                        valueMembers);
                members.add(spliced != null ? spliced
                        : new net.cumba.corej.core.exec.GroupSplice.Name(groupOperandName(item)));
            }
        }
        else if (keys != null)
        {
            net.cumba.corej.core.exec.GroupSplice.Member spliced = keys instanceof Expr.Lit ? null
                    : keyMember(keys, valueMembers);
            if (spliced == null)
            {
                throw unsupported("keys= must be a list of column references");
            }
            members.add(spliced);
        }
        return members;
    }


    /**
     * The spliced form of one {@code keys=} member ({@code GroupSplice.spliced}), as a
     * {@code GroupSplice.Value} member where the slot admits a per-row value key
     * ({@code valueMembers}); {@code null} for a plain name or a literal.
     */
    private static net.cumba.corej.core.exec.GroupSplice.@Nullable Member keyMember(Expr item,
            boolean valueMembers)
    {
        return valueMembers ? net.cumba.corej.core.exec.GroupSplice.Value.of(item)
                : net.cumba.corej.core.exec.GroupSplice.spliced(item);
    }


    /**
     * The raw name of a group-operator operand: a plain column reference, or a {@code --}-prefix
     * domain wildcard — returned RAW and resolved against the run's domain prefix inside the plan
     * closure (via {@link #resolveDomainPrefix}), so the compiled program stays dataset-agnostic
     * and cache-shareable across domains. Any other operand kind declines.
     */
    private static String groupOperandName(Expr e)
    {
        if (e instanceof Expr.Ref r && (r.kind() == OperandKind.COLUMN
                || (r.kind() == OperandKind.WILDCARD_COLUMN && isDomainPrefixWildcard(r.name()))))
        {
            return r.name();
        }
        // Runbook W8 (PLAN-retire-operation-surface D-W8-6, runbook R1): a quoted "X" is a string
        // literal, never a column — the last place on the function surface where a string was
        // still read as a name (the retired operation parser's stringOf was the other). The
        // message names the bare spelling, as the registry functions' strict readers do.
        if (e instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING)
        {
            throw unsupported("group operator operand takes a column reference, not the string"
                    + " literal \"" + lit.value() + "\" — write it bare: " + lit.value()
                    + " (a quoted name is a string, never a column)");
        }
        if (e instanceof Expr.Ref r && r.kind() == OperandKind.DOTTED_REF)
        {
            // ⭐ N5 lifted (MQ8, PLAN-merged-evaluation-table W3c): a qualified J.X is a column of
            // the rule's one evaluation table like any other — the run-time read goes through
            // GroupReadTable (the row's bound J record, the view's cell on the merged arm).
            return r.name();
        }
        throw unsupported("group operator operand must be a plain column or --prefix reference"
                + " (got " + e.getClass().getSimpleName() + ")");
    }


    /**
     * The table a group operator reads its names on ({@link GroupReadTable}, W3c): the evaluated
     * table itself, plus the merged columns (a qualified {@code J.X}, a {@code SUPP--} qualifier)
     * the names need.
     *
     * @param ctx
     *            the evaluation context
     * @param lists
     *            name lists (within components, group lists, key lists)
     * @param names
     *            single names ({@code null} entries ignored)
     * @return the table to read the names on
     */
    private static IDataTable groupReadTable(EvaluationContext ctx,
            List<? extends Collection<?>> lists, @Nullable String... names)
    {
        List<String> all = new ArrayList<>();
        for (String name : names)
        {
            if (name != null)
            {
                all.add(name);
            }
        }
        for (Collection<?> list : lists)
        {
            for (Object item : list)
            {
                // every caller passes name lists (CJ-2 C9: no nested collection reaches here)
                if (item != null)
                {
                    all.add(String.valueOf(item));
                }
            }
        }
        return GroupReadTable.of(ctx, all);
    }


    /**
     * The distinct values of a column-named {@code contains_all} source, read on the rule's one
     * evaluation table (W3c: a qualified or a SUPP-delivered source too).
     */
    private static @Nullable Set<Object> distinctSourceValues(EvaluationContext ctx, String name,
            int rowCount)
    {
        return GroupSemantics.distinctColumnValues(GroupReadTable.of(ctx, name), name, rowCount);
    }


    /**
     * A dot-qualified {@code **} reference ({@code AE.**TERM}): the column part after the first dot
     * starts with {@code **}. It reads through the join of its concrete qualifier like any dotted
     * name (QNU N27 judges an undeclared one); since W5 of {@code PLAN-merged-evaluation-table} no
     * lookup resolves the {@code **} per row — the forward-RELREC alias it served is a load error
     * ({@code DOTTED_REF_RELREC_ENTRY}).
     */
    private static boolean isDottedStarStar(String name)
    {
        int dot = name.indexOf('.');
        return dot > 0 && name.startsWith("**", dot + 1);
    }


    /**
     * Resolves any {@code --}-prefix member of {@code rawNames} against the run's domain prefix.
     */
    private static List<String> resolveDomainPrefixes(List<String> rawNames, EvaluationContext ctx)
    {
        List<String> out = new ArrayList<>(rawNames.size());
        for (String n : rawNames)
        {
            out.add(resolveDomainPrefix(n, ctx));
        }
        return out;
    }


    /** Applies {@link #resolveDomainPrefix} to every column of every EC-24 within component. */
    private static List<List<String>> resolveDomainPrefixComponents(
            List<List<String>> rawComponents, EvaluationContext ctx)
    {
        List<List<String>> out = new ArrayList<>(rawComponents.size());
        for (List<String> comp : rawComponents)
        {
            out.add(resolveDomainPrefixes(comp, ctx));
        }
        return out;
    }


    /**
     * The {@code within=} partitioning columns: a single column reference, a list of column
     * references, or empty when absent. Declines a non-column member (Phase-N residual).
     */
    private static List<net.cumba.corej.core.exec.GroupSplice.Member> withinColumns(
            @Nullable Expr within)
    {
        if (within == null)
        {
            return List.of();
        }
        if (within instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST)
        {
            @SuppressWarnings("unchecked")
            List<Expr> items = (List<Expr>) lit.value();
            List<net.cumba.corej.core.exec.GroupSplice.Member> cols = new ArrayList<>(items.size());
            for (Expr item : items)
            {
                cols.add(withinMember(item));
            }
            return cols;
        }
        return List.of(withinMember(within));
    }


    /**
     * One {@code within=} / single-reference member (W1b BS2c, D4): a {@code $} reference or a
     * computed expression is spliced at evaluation ({@code GroupSplice.spliced}), anything else is
     * read as a name ({@link #groupOperandName}: a string literal is refused, R1).
     */
    private static net.cumba.corej.core.exec.GroupSplice.Member withinMember(Expr item)
    {
        net.cumba.corej.core.exec.GroupSplice.Member spliced = net.cumba.corej.core.exec.GroupSplice
                .spliced(item);
        return spliced != null ? spliced
                : new net.cumba.corej.core.exec.GroupSplice.Name(groupOperandName(item));
    }

    /**
     * One {@code within=} key component of {@code has_multiple_values_for} (EC-24,
     * {@link #withinComponents}): a top-level member ({@code coalesce == false}: each name it
     * splices is its own component) or a nested coalesce group ({@code coalesce == true}: its
     * members' names are one first-populated component, however many it lists).
     *
     * @param members
     *            the component's members, written or spliced
     * @param coalesce
     *            whether the component was written as a nested list
     */
    private record WithinComponent(List<net.cumba.corej.core.exec.GroupSplice.Member> members,
            boolean coalesce)
    {
    }

    /**
     * Normalises the {@code within=} kwarg to a list of key <b>components</b> (EC-24). Each
     * top-level entry is one component: a column reference / string literal is a singleton
     * component, while a nested {@code [C0, C1, …]} list is a coalesce-group (first-populated
     * column). Mirrors the retired leaf model's {@code getWithinComponents()} normalisation, so the
     * partition semantics survived the v1 model's retirement unchanged. The nesting is kept
     * ({@link WithinComponent#coalesce}): a nested group of ONE spliced member is still one
     * coalesce group ({@link #spliceComponents}).
     */
    private static List<WithinComponent> withinComponents(@Nullable Expr within)
    {
        if (within == null)
        {
            return List.of();
        }
        if (within instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST)
        {
            @SuppressWarnings("unchecked")
            List<Expr> items = (List<Expr>) lit.value();
            List<WithinComponent> components = new ArrayList<>(items.size());
            for (Expr item : items)
            {
                if (item instanceof Expr.Lit inner && inner.kind() == Expr.LitKind.LIST)
                {
                    @SuppressWarnings("unchecked")
                    List<Expr> group = (List<Expr>) inner.value();
                    List<net.cumba.corej.core.exec.GroupSplice.Member> comp = new ArrayList<>(
                            group.size());
                    for (Expr g : group)
                    {
                        comp.add(withinMember(g));
                    }
                    components.add(new WithinComponent(comp, true));
                }
                else
                {
                    components.add(new WithinComponent(List.of(withinMember(item)), false));
                }
            }
            return components;
        }
        return List.of(new WithinComponent(List.of(withinMember(within)), false));
    }

    /**
     * Which existence fact an exists-family call reads: each of the {@code ds_}/{@code var_} twins
     * is fixed to one fact — the retired generic {@code exists} was the only member whose fact
     * depended on the rule's type.
     */
    private enum ExistsMode
    {
        /** Dataset presence ({@code ds_exists}). */
        DATASET,
        /**
         * Column presence on the evaluated dataset ({@code var_exists}).
         */
        VARIABLE
    }

    private static ExprProgram.BoolPlan compileExists(Expr.Call c, ExistsMode mode)
    {
        // §3.7 of PLAN-leaf-scope-domain-inference.md: var_exists(varname()) is the universe
        // discriminator — column presence of the CURSOR variable (absent from the data under the
        // Define universe, always present under Data). Resolved per evaluation from the cursor.
        if (mode == ExistsMode.VARIABLE && isCurrentVariableName(c.args().get(0)))
        {
            return run ->
            {
                Object cursor = run.ctx().resolveVariable("variable_name");
                boolean exists = cursor != null
                        && OperatorRegistry.existsAsVariable(run.ctx(), cursor.toString());
                boolean fire = exists;
                BitSet result = new BitSet(run.rowCount());
                if (fire && run.rowCount() > 0)
                {
                    result.set(0, run.rowCount());
                }
                return result;
            };
        }
        // PLAN-dynamic-column-functions §2.5 (S2): var_exists over a COMPUTED
        // string — a per-row name, resolved exactly as the literal form resolves it.
        Expr nameArg = c.args().get(0);
        // A literal is never computed: a number / regex / list literal stays the compile error it
        // always was (ExprCompilerExistsModesTest, a ${…} test kept unmodified — Q8).
        // ⭐ PLAN-dynamic-column-corpus-respelling §6.2 (owner ruling (a), 2026-10-04): a
        // $-binding answers as its expression written inline (PLAN-binding-substitutability G1).
        // One holding a NAME FORM never reaches here — the loader rewrote var_exists($c) with
        // `$c: TRT01P` to var_exists(TRT01P) (BindingInliner.inlineNameSlotBindings, T2 review
        // MEDIUM-2), so it takes the literal path below like the inline spelling. One still here
        // holds a COMPUTED name, and var_exists($n) tests the name $n's value names, per row. (It
        // used to take the literal path: existsAsVariable(ctx, "$n") asked for a column literally
        // named `$n`, never present, so not var_exists($n) fired on every row.) Every other
        // reference — a bare column, DS.X, `variable_name`, a ${…} template — keeps the literal
        // path (BroadcastFold.isExistsCall carries the same split).
        if (mode == ExistsMode.VARIABLE && (BroadcastFold.isBindingReference(nameArg)
                || (!(nameArg instanceof Expr.Ref) && !(nameArg instanceof Expr.Lit))))
        {
            return compileComputedExists(nameArg);
        }
        // The whole exists family accepts a bareword/backtick reference or — equivalent by
        // definition — a string literal carrying the same name.
        String rawName = switch (c.args().get(0))
        {
        case Expr.Ref ref -> ref.name();
        case Expr.Lit lit when lit.kind() == Expr.LitKind.STRING -> (String) lit.value();
        default -> throw unsupported(c.name() + " expects a reference or a string literal");
        };
        if (mode == ExistsMode.DATASET && (rawName.indexOf('.') >= 0 || rawName.indexOf('=') >= 0
                || rawName.contains("${") || rawName.contains("--")))
        {
            // A dataset-presence test has no dotted/filter/substitution/--prefix surface: the
            // argument is a plain dataset name, checked at compile time so the rule fails loudly.
            throw unsupported(c.name() + " expects a plain dataset name");
        }
        if (OperandSubstitutor.hasPlaceholder(rawName))
        {
            // Review F3: a `${...}` operand-template name is a PER-ROW driver substitution on
            // the legacy engine (each row may resolve to a different concrete column — e.g.
            // var_exists("AP${APERIOD}SDT") with APERIOD = 1, 2). Broadcasting the
            // OperatorRegistry-level fact would freeze one row's verdict for the whole dataset,
            // so VARIABLE mode delegates to the shared per-row implementation
            // (OperatorRegistry.existsPerRowBits — the exact code the legacy
            // evalExists/evalVarExists run). resolveDomainPrefix still applies first, exactly as
            // on the broadcast path below; it rewrites only a leading `--` and can neither
            // introduce nor remove a placeholder. DATASET mode never reaches here (rejected
            // above).
            return run -> OperatorRegistry.existsPerRowBits(run.ctx(),
                    resolveDomainPrefix(rawName, run.ctx()), true);
        }
        return run ->
        {
            int rc = run.rowCount();
            // P3b: a --prefix wildcard resolves per run against the domain prefix (the legacy
            // phase-2c rewrite happens before legacy eval; natively it happens here, keeping the
            // compiled program dataset-agnostic) — VARIABLE mode only; a dataset name never
            // carries the prefix. existsAsDataset/existsAsVariable are the two rule-type-
            // independent entry points (the former handles dotted forms). ${...} names never
            // reach this broadcast closure — they took the per-row plan above (review F3).
            boolean exists = switch (mode)
            {
            case DATASET -> OperatorRegistry.existsAsDataset(run.ctx(), rawName);
            case VARIABLE -> OperatorRegistry.existsAsVariable(run.ctx(),
                    resolveDomainPrefix(rawName, run.ctx()));
            };
            boolean fire = exists;
            BitSet result = new BitSet(rc);
            if (fire && rc > 0)
            {
                result.set(0, rc);
            }
            return result;
        };
    }


    /**
     * ⭐ {@code var_exists(<string>)} over a <b>computed</b> name
     * ({@code PLAN-dynamic-column-functions} §2.5, S2): per row, the name the argument yields is
     * tested by {@link OperatorRegistry#existsAsVariable} — the very entry point the literal form
     * uses, so a dotted {@code DS.X} resolves through the {@code DatasetResolver} (split union
     * included) with the SUPP-QNAM pivot, and a bare name sees the primary's SUPP pivot, exactly as
     * {@code var_exists("DS.X")} does. A missing argument — or a present non-string value, which
     * names no column — leaves the row unset, as a missing {@code ${…}} driver does
     * ({@code existsPerRowBits}); its negation {@code not var_exists(…)} therefore fires there (the
     * retired {@code var_not_exists} left it unset too — {@code PLAN-language-retirements}, its
     * hint names the difference). The verdict is memoised by name for the evaluation, so a name
     * shared by many rows is resolved once. A {@code $}-binding argument holding a computed name
     * takes this path too ({@code PLAN-dynamic-column-corpus-respelling} §6.2): its value is read
     * through {@link #valuePlan} like any operand, so {@code var_exists($n)} answers as the
     * expression {@code $n} holds written inline. (A binding holding a name form was rewritten to
     * the inline name at load and takes the literal path.)
     */
    private static ExprProgram.BoolPlan compileComputedExists(Expr nameArg)
    {
        ValuePlan names = valuePlan(nameArg);
        return run ->
        {
            int rc = run.rowCount();
            BitSet result = new BitSet(rc);
            Vector v = names.eval(run);
            EvaluationContext ctx = run.ctx();
            Map<String, Boolean> memo = new java.util.HashMap<>();
            for (int r = 0; r < rc; r++)
            {
                TypedValue tv = v.value(r);
                IDataValue source = tv.sourceCell();
                boolean text = tv.missing() == null
                        && (source != null ? source.getType() == DataValueType.STRING
                                : tv.present() instanceof String);
                if (!text)
                {
                    continue; // names no column: neither polarity fires
                }
                String name = tv.cell().getValueAsString();
                // Review round 1, lane A M1: the argument is COMPUTED, so a `--` name is data, not
                // a specialiser defect (D77b asserts only what the rule spelled) — no column is
                // spelled that way, so it answers as any absent name.
                boolean exists = memo.computeIfAbsent(name, n -> !isDomainPrefixWildcard(n)
                        && OperatorRegistry.existsAsVariable(ctx, n));
                if (exists)
                {
                    result.set(r);
                }
            }
            return result;
        };
    }


    /**
     * The three column-status predicates ({@code PLAN-present-empty-column-fold} D10):
     * {@code var_is_empty(X)} (the rename of {@code var_is_null}: TRUE when the column is absent,
     * or present and blank — {@code ""} / missing — on <em>every</em> record),
     * {@code var_is_single_value(X)} (TRUE when every row holds row 0's value, over at least one
     * row) and {@code var_is_all_missing(X)} (TRUE when every cell is a missing value). {@code X}
     * is a plain column reference / string literal, or the current-variable cursor
     * ({@code varname()} / {@code variable_name}) in a Variable Metadata Check — exactly the three
     * shapes {@code BroadcastFold.isBroadcastColumnPredicate} admits. Broadcast-constant: one
     * verdict off the column's {@link ColumnContent} ({@link OperatorRegistry#columnContent}),
     * painted over the whole row range, so it is well-defined even under
     * {@code evaluateBroadcast}'s 1-row range. A qualified {@code J.X} (reference or string) reads
     * the joined column as the operand {@code J.X} reads it ({@link #joinedColumnOf}, QNU N4) and
     * takes a scan in content terms ({@link #joinedColumnContent}).
     *
     * <p>
     * <b>An absent column</b> (register {@code D34 #3/#4}, {@code D43}): a present column holding
     * its type's default in every row — {@code ""} for char, {@code MissingValue.MIS} for numeric —
     * so {@code var_is_empty} and {@code var_is_single_value} answer TRUE for either type, and
     * {@code var_is_all_missing} answers TRUE only where the column is <b>numeric-expected</b>. The
     * type comes from the RULE ({@code D76}: numeric if the rule expects numeric, otherwise char —
     * {@code TypeExpectations}, read per evaluation from the context, never bound at compile time:
     * compiled plans are shared across rules), so a rule with no numeric expectation for {@code X}
     * reads {@code var_is_all_missing(X)} as FALSE.
     * </p>
     */
    private static ExprProgram.BoolPlan compileColumnStatus(Expr.Call c, ColumnStatus status)
    {
        Expr arg = c.args().get(0);
        boolean fromCursor = isCurrentVariableName(arg);
        String literalName = null;
        if (!fromCursor)
        {
            literalName = switch (arg)
            {
            case Expr.Ref ref -> ref.name();
            case Expr.Lit lit when lit.kind() == Expr.LitKind.STRING -> (String) lit.value();
            default -> throw unsupported(
                    c.name() + " expects a column reference, a string literal, or varname()");
            };
        }
        boolean cursor = fromCursor;
        String captured = literalName;
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            String colName;
            if (cursor)
            {
                Object resolved = ctx.resolveVariable("variable_name");
                colName = resolved == null ? null : resolved.toString();
            }
            else
            {
                colName = captured == null ? null : resolveDomainPrefix(captured, ctx);
            }
            // QNU N4 (D72): a qualified name reads the column THROUGH THE JOIN, like every other
            // J.X — it used to look the whole dotted text up on the primary and answer true.
            Vector joined = joinedColumnOf(ctx, colName);
            boolean verdict;
            if (joined != null)
            {
                verdict = status.test(joinedColumnContent(joined, ctx.rowCount()), ctx.rowCount());
            }
            else
            {
                ColumnContent content = OperatorRegistry.columnContent(ctx, colName);
                verdict = content == null ? status.absent(ctx, colName)
                        : status.test(content, ctx.rowCount());
            }
            int rc = run.rowCount();
            BitSet result = new BitSet(rc);
            if (verdict && rc > 0)
            {
                result.set(0, rc);
            }
            return result;
        };
    }

    /** Which column-status predicate a plan evaluates, and its two answers. */
    private enum ColumnStatus
    {

        /** {@code var_is_empty}: fill is EMPTY or MISSING; an absent column is empty. */
        EMPTY,
        /** {@code var_is_single_value}: SINGLE_VALUE over at least one row; absent is one value. */
        SINGLE_VALUE,
        /** {@code var_is_all_missing}: fill is MISSING; absent iff the rule numeric-expects it. */
        ALL_MISSING;

        static ColumnStatus of(String name)
        {
            return switch (name)
            {
            case "var_is_empty" -> EMPTY;
            case "var_is_single_value" -> SINGLE_VALUE;
            case "var_is_all_missing" -> ALL_MISSING;
            default -> throw new IllegalArgumentException(name);
            };
        }


        boolean test(ColumnContent content, int rowCount)
        {
            return switch (this)
            {
            case EMPTY -> content.isBlank();
            case SINGLE_VALUE -> rowCount > 0
                    && content.uniformity() == ColumnContent.Uniformity.SINGLE_VALUE;
            case ALL_MISSING -> content.fill() == ColumnContent.Fill.MISSING;
            };
        }


        /** The absent-column answer: the type-derived default column, D34 #3/#4 + D76. */
        boolean absent(EvaluationContext ctx, @Nullable String colName)
        {
            return switch (this)
            {
            case EMPTY -> true;
            case SINGLE_VALUE -> ctx.rowCount() > 0;
            case ALL_MISSING -> colName != null
                    && ctx.getNumericExpectedColumns().contains(colName);
            };
        }
    }

    /**
     * Runbook W5 ({@code PLAN-grouped-aggregate-functions} §2.2) — {@code max} / {@code max_date} /
     * {@code min_date}: {@link net.cumba.corej.core.exec.GroupedAggregate#spec} reads the call (its
     * own message is the load error) and the plan broadcasts the per-group cells per run.
     */
    private static ValuePlan compileGroupedAggregate(Expr.Call c)
    {
        net.cumba.corej.core.exec.GroupedAggregate.Spec spec = net.cumba.corej.core.exec.GroupedAggregate
                .spec(c);
        // PLAN-column-typed-function-absent-type A1: the plan closes over its CALL SITE, whose
        // position decides an absent column's default — read per evaluation, never bound here
        // (compiled plans are shared across rules).
        return RealRowAggregates.value(c, run -> spec.evaluate(run, c));
    }


    /**
     * Runbook W6 ({@code PLAN-record-count-function} §2.2) — {@code record_count(domain=, filter=,
     * group=, keep_missings=, regex=)}: {@link net.cumba.corej.core.exec.RecordCount#spec} reads
     * the call (its own message is the load error); the plan counts the target table's kept rows —
     * one dataset-level value, or per group broadcast per run.
     */
    private static ValuePlan compileRecordCount(Expr.Call c)
    {
        // OD-6 (W3e): counts each primary record once on an expanded table.
        return RealRowAggregates.value(c, net.cumba.corej.core.exec.RecordCount.spec(c)::evaluate);
    }


    /**
     * Runbook W7 ({@code PLAN-distinct-function} §2.2) — {@code distinct(name, domain=, filter=,
     * group=, keep_missings=)}: {@link net.cumba.corej.core.exec.Distinct#spec} reads the call (its
     * own message is the load error; the target's shape — a column or a list of columns — decides
     * whether the plan answers a value set or a tuple set); one dataset-level list, or per group
     * broadcast per run.
     */
    private static ValuePlan compileDistinct(Expr.Call c)
    {
        return RealRowAggregates.value(c, net.cumba.corej.core.exec.Distinct.spec(c)::evaluate);
    }


    /**
     * Runbook W2a ({@code PLAN-operation-replacements} §2.2) — {@code read_value(X, domain=D,
     * filter=(…), mode="…")}: the compiler-dispatched read of one value of another dataset. Its
     * arguments are read from the call at load time by
     * {@link net.cumba.corej.core.exec.ReadValue#spec} (they name columns of {@code D}, never of
     * the primary, so none is compiled as a vector here); a malformed call is the rule's load error
     * with the reader's own message. The plan resolves {@code D}, filters its rows and broadcasts
     * the selected cell per run.
     */
    private static ValuePlan compileReadValue(Expr.Call c)
    {
        // ReadValue.spec throws the ExpressionException itself (the reader's own message is the
        // rule's load error), so nothing is caught and rethrown here. The plan closes over its
        // CALL SITE (PLAN-column-typed-function-absent-type A1, as compileGroupedAggregate).
        // Not wrapped for OD-6 (T2 review LOW-2): domain= is required, so the call reads no
        // primary column to count by real row (RealRowAggregates hands a domain= call through).
        net.cumba.corej.core.exec.ReadValue.Spec spec = net.cumba.corej.core.exec.ReadValue.spec(c);
        return run -> spec.evaluate(run, c);
    }


    /**
     * T5b (SD1082) — per-variable max-actual-length cursor value {@code max_value_length(X)}.
     * {@code X} is a plain column reference / string literal, the current-variable cursor
     * ({@code varname()} / {@code variable_name}), or absent (arity-0, defaulting to the current
     * variable). Broadcast-constant: the max codepoint length over the named column's non-missing
     * values (0 when absent / all-missing) is computed once and broadcast to every row, mirroring
     * the {@code variable_max_size} metadata fact and the Python reference engine
     * ({@code dropna().astype(str).str.len().max()}). The scan reads the real dataset rows via
     * {@link OperatorRegistry#maxValueLength}, so the single value is well-defined even under
     * {@code evaluateBroadcast}'s 1-row range. The result is rendered as its numeric string so a
     * comparison against {@code var_length(X,"DATA")} (a numeric string) is numeric-aware. ⭐ Since
     * {@code PLAN-corej-typed-number-carriers} (M1, C86) the result is a {@link Long}, not its
     * text: a {@code ConstVector.of(Number)} cell, numeric-typed and NUMERIC in
     * {@link Vector#definiteKind()}, so the run-time column-type check can judge it. A qualified
     * {@code J.X} (reference or string) scans the joined column as the operand {@code J.X} reads it
     * ({@link #joinedColumnOf}, QNU N4).
     */
    private static ValuePlan compileMaxValueLength(Expr.Call c)
    {
        // runbook W1b BL1 (PLAN-engine-gap-byte-length §5.2): unit= / encoding= — bound through
        // the descriptor so the literal seams judge them exactly as the registry path judges
        // len's (the loader's seam pass ran them at load; a direct compile runs them here)
        FunctionDescriptor descriptor = Objects
                .requireNonNull(FunctionRegistry.descriptor("max_value_length"));
        List<@Nullable Expr> bound = ArgumentBinder.bind(descriptor, c);
        rejectNonLiteralStaticStrings(descriptor, bound, false);
        rejectNonLiteralListArguments(descriptor, bound);
        boolean bytes = bound.size() > 1 && bound.get(1) instanceof Expr.Lit unit
                && net.cumba.corej.core.expr.eval.spi.BuiltinFunctions.UNIT_BYTES
                        .equals(unit.value());
        String writtenCharset = bound.size() > 2 && bound.get(2) instanceof Expr.Lit enc
                ? String.valueOf(enc.value())
                : null;
        // the descriptor declares `name` (optional), so name= is honoured as the positional is
        // (PLAN-string-literal-prefix-rewrite review LOW-5: it was silently ignored)
        Expr arg = NameSlots.nameArgument(c);
        boolean fromCursor = arg == null || isCurrentVariableName(arg);
        String literalName = null;
        if (!fromCursor)
        {
            // arg is non-null in this branch (fromCursor is TRUE when arg == null).
            literalName = switch (Objects.requireNonNull(arg))
            {
            case Expr.Ref ref -> ref.name();
            case Expr.Lit lit when lit.kind() == Expr.LitKind.STRING -> (String) lit.value();
            default -> throw unsupported(
                    "max_value_length expects a column reference, a string literal, or varname()");
            };
        }
        boolean cursor = fromCursor;
        String captured = literalName;
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            String colName;
            if (cursor)
            {
                Object resolved = ctx.resolveVariable("variable_name");
                colName = resolved == null ? null : resolved.toString();
            }
            else
            {
                colName = captured == null ? null : resolveDomainPrefix(captured, ctx);
            }
            // QNU N4 (D72): a qualified name reads the column THROUGH THE JOIN, like every other
            // J.X — it used to look the whole dotted text up on the primary and answer 0.
            Vector joined = joinedColumnOf(ctx, colName);
            if (bytes)
            {
                // BL1: the written charset, else the table's own Encoding; none / MIXED / an
                // unknown name => missing (the byte count is not knowable)
                // (JB, T14: a qualified J.X defaults to J's declared Encoding, encodingFor)
                String charsetName = writtenCharset != null ? writtenCharset
                        : encodingFor(ctx, qualifierOf(colName));
                java.nio.charset.Charset charset = net.cumba.corej.core.expr.eval.spi.BuiltinFunctions
                        .charsetOf(charsetName == null ? ConstVector.computedMissing()
                                : ConstVector.of(charsetName));
                if (charset == null)
                {
                    return ConstVector.computedMissing();
                }
                long maxBytes = joined != null ? maxByteLength(joined, ctx.rowCount(), charset)
                        : OperatorRegistry.maxValueByteLength(ctx, colName, charset);
                return ConstVector.of(maxBytes);
            }
            long max = joined != null ? maxCodePointLength(joined, ctx.rowCount())
                    : OperatorRegistry.maxValueLength(ctx, colName);
            return ConstVector.of(max);
        };
    }


    /**
     * Runbook W1b VA ({@code PLAN-engine-gap-value-addressed} V1): {@code referenced_record_count(
     * dataset, value, key_variable=, keys=[…])} — {@code dataset} and {@code value} are operand
     * plans (a string literal, a column, a binding, a computed value), {@code key_variable} the
     * per-row operand plan or the candidate string list (Q3), {@code keys} the spliced same-named
     * key members ({@link GroupSplice.Member}: a written column, a {@code $} name list or a
     * computed list of names — judged at load through {@code GroupSplice.SPLICE_SLOTS}).
     */
    private static ValuePlan compileReferencedRecordCount(Expr.Call c)
    {
        String fn = net.cumba.corej.core.exec.ReferencedRecordCount.NAME;
        List<@Nullable Expr> bound = bindDispatched(fn, c);
        ValuePlan dataset = operandPlan(Objects.requireNonNull(bound.get(0)), true);
        ValuePlan value = operandPlan(Objects.requireNonNull(bound.get(1)), true);
        KeyVariablePlan keyVariable = keyVariablePlan(fn, Objects.requireNonNull(bound.get(2)));
        List<net.cumba.corej.core.exec.GroupSplice.Member> keys = referencedKeyMembers(fn,
                bound.get(3));
        // G-303: the target-side filter, read in full (the loader's seam ran the same reader at
        // load; here it is the compiler's own refusal for a surface the loader does not cover)
        @Nullable
        Expr filter = net.cumba.corej.core.exec.ReferencedRecordCount.readFilter(c);
        return run ->
        {
            Vector d = dataset.eval(run);
            Vector v = value.eval(run);
            net.cumba.corej.core.exec.ReferencedRecordCount.KeyVariable kv = keyVariable.eval(run);
            return net.cumba.corej.core.exec.ReferencedRecordCount.evaluate(run, d, v, kv, keys,
                    filter);
        };
    }


    /**
     * Runbook W1b VA (V4): {@code referenced_key_is_unique(dataset, key_variable=, keys=[…],
     * keep_missings=)} on the reading of {@link #compileReferencedRecordCount}; the key policy is
     * read once at compile time from the literal-only {@code keep_missings} slot
     * ({@code PLAN-corej-engine-followups-0e} EF1 (b)).
     */
    private static ValuePlan compileReferencedKeyUniqueness(Expr.Call c)
    {
        String fn = net.cumba.corej.core.exec.ReferencedKeyUniqueness.NAME;
        List<@Nullable Expr> bound = bindDispatched(fn, c);
        ValuePlan dataset = operandPlan(Objects.requireNonNull(bound.get(0)), true);
        KeyVariablePlan keyVariable = keyVariablePlan(fn, Objects.requireNonNull(bound.get(1)));
        List<net.cumba.corej.core.exec.GroupSplice.Member> keys = referencedKeyMembers(fn,
                bound.get(2));
        GroupKeyPolicy policy;
        try
        {
            policy = net.cumba.corej.core.exec.ReferencedKeyUniqueness.policy(bound.get(3));
        }
        catch (ExpressionException ex)
        {
            throw unsupported(messageOf(ex));
        }
        return run ->
        {
            Vector d = dataset.eval(run);
            net.cumba.corej.core.exec.ReferencedRecordCount.KeyVariable kv = keyVariable.eval(run);
            return net.cumba.corej.core.exec.ReferencedKeyUniqueness.evaluate(run, d, kv, keys,
                    policy);
        };
    }


    /** A compiler-dispatched call bound to its descriptor; the binder's refusal is a load error. */
    private static List<@Nullable Expr> bindDispatched(String fn, Expr.Call c)
    {
        FunctionDescriptor descriptor = Objects.requireNonNull(FunctionRegistry.descriptor(fn));
        try
        {
            return ArgumentBinder.bind(descriptor, c);
        }
        catch (ExpressionException ex)
        {
            throw unsupported(messageOf(ex));
        }
    }

    /** The compiled {@code key_variable} of the value-addressed readers (W1b VA, Q3). */
    @FunctionalInterface
    private interface KeyVariablePlan
    {

        net.cumba.corej.core.exec.ReferencedRecordCount.KeyVariable eval(EvalRun run);
    }

    /**
     * The {@code key_variable} operand: a string list is the candidate templates resolved against
     * the target ({@code ["--SEQ", "ASEQ"]}), and ONE string literal the one-element list
     * ({@code "--SEQ"} ≡ {@code ["--SEQ"]}, runbook W1b fold R5 P6-M1 — it used to reach run time
     * as the column name {@code --SEQ} itself, so every row counted 0); a bare-name list is refused
     * with the string spelling (the templates are not columns of the dataset in hand); anything
     * else is the per-row operand plan naming the column ({@code IDVAR}).
     */
    private static KeyVariablePlan keyVariablePlan(String fn, Expr e)
    {
        String parameter = net.cumba.corej.core.exec.ReferencedRecordCount.KEY_VARIABLE_PARAMETER;
        if (e instanceof Expr.Lit single && single.kind() == Expr.LitKind.STRING)
        {
            net.cumba.corej.core.exec.ReferencedRecordCount.KeyVariable constant = net.cumba.corej.core.exec.ReferencedRecordCount.KeyVariable
                    .candidates(List.of((String) single.value()));
            return _ -> constant;
        }
        if (e instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST
                && lit.value() instanceof List<?> items)
        {
            if (NameListBinding.isNameList(lit))
            {
                throw unsupported("argument '" + parameter + "' of '" + fn
                        + "' takes the candidate column names as strings resolved against the"
                        + " referenced dataset — write " + parameter + "=[\"--SEQ\", \"ASEQ\"],"
                        + " not the bare names " + describe(e));
            }
            List<String> candidates = new ArrayList<>(items.size());
            for (Object item : items)
            {
                if (!(item instanceof Expr.Lit s) || s.kind() != Expr.LitKind.STRING)
                {
                    throw unsupported("argument '" + parameter + "' of '" + fn
                            + "' takes a column name or a list of candidate names as strings, not "
                            + (item instanceof Expr member ? describe(member)
                                    : String.valueOf(item))
                            + " at a member");
                }
                candidates.add((String) s.value());
            }
            if (candidates.isEmpty())
            {
                throw unsupported(
                        "argument '" + parameter + "' of '" + fn + "' names no candidate column");
            }
            net.cumba.corej.core.exec.ReferencedRecordCount.KeyVariable constant = net.cumba.corej.core.exec.ReferencedRecordCount.KeyVariable
                    .candidates(candidates);
            return _ -> constant;
        }
        ValuePlan perRow = operandPlan(e, true);
        return run ->
        {
            Vector names = perRow.eval(run);
            return net.cumba.corej.core.exec.ReferencedRecordCount.KeyVariable.perRow(names);
        };
    }


    /**
     * The {@code keys=} members of the value-addressed readers: each written column a
     * {@link net.cumba.corej.core.exec.GroupSplice.Name}, a {@code $} or computed member spliced at
     * evaluation (C4 / C5: a bare spliced operand is the one-member list); a quoted name is a
     * string, never a column, and is refused as every column-reference slot refuses it.
     */
    private static List<net.cumba.corej.core.exec.GroupSplice.Member> referencedKeyMembers(
            String fn, @Nullable Expr e)
    {
        String parameter = net.cumba.corej.core.exec.GroupSplice.KEYS_PARAMETER;
        if (e == null)
        {
            return List.of();
        }
        List<Expr> items;
        if (e instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST
                && lit.value() instanceof List<?> written)
        {
            items = written.stream().filter(Expr.class::isInstance).map(Expr.class::cast).toList();
        }
        else if (!(e instanceof Expr.Lit)
                && net.cumba.corej.core.exec.GroupSplice.spliced(e) != null)
        {
            items = List.of(e);
        }
        else
        {
            throw unsupported("argument '" + parameter + "' of '" + fn
                    + "' takes list<column-reference>, not " + describe(e)
                    + " — write the key columns as a list: " + parameter + "=[USUBJID]");
        }
        List<net.cumba.corej.core.exec.GroupSplice.Member> members = new ArrayList<>(items.size());
        for (Expr item : items)
        {
            if (item instanceof Expr.Lit lit)
            {
                throw unsupported("argument '" + parameter + "' of '" + fn
                        + "' takes a column reference, not the literal " + literalSpelling(lit)
                        + " — a quoted name is a string, never a column");
            }
            if (item instanceof Expr.Ref ref && ref.kind() == OperandKind.DOTTED_REF)
            {
                // runbook W1b fold, R5 P6-L1: a key names a column of BOTH the row's dataset and
                // the referenced one, and the referenced side is a raw dataset with no join — a
                // qualified J.X never matched there and the key silently dropped
                throw unsupported(net.cumba.corej.core.exec.ReferencedRecordCount
                        .qualifiedKeyRefusal(fn, ref.name()));
            }
            if (item instanceof Expr.Ref ref && ref.kind() == OperandKind.COLUMN)
            {
                members.add(new net.cumba.corej.core.exec.GroupSplice.Name(ref.name()));
                continue;
            }
            net.cumba.corej.core.exec.GroupSplice.Member spliced = net.cumba.corej.core.exec.GroupSplice
                    .spliced(item);
            if (spliced == null)
            {
                throw unsupported("argument '" + parameter + "' of '" + fn
                        + "' takes list<column-reference>, not " + describe(item)
                        + " at a member — a key is a column of the dataset under evaluation,"
                        + " written bare, or a dataset-level list of names");
            }
            members.add(spliced);
        }
        return List.copyOf(members);
    }


    /**
     * QNU N4 ({@code D72}): the column a qualified {@code var_is_empty} / {@code max_value_length}
     * name reads — the joined column read through the {@code Match_Datasets} join exactly as the
     * operand {@code J.X} reads it ({@link #dottedVector}: an unmatched row reads the type default,
     * an absent column or undeclared join the authored default), over the evaluated dataset's FULL
     * row range so the single verdict is well-defined under {@code evaluateBroadcast}'s 1-row run;
     * {@code null} for an unqualified name, which keeps the primary-table scan.
     */
    private static @Nullable Vector joinedColumnOf(EvaluationContext ctx, @Nullable String name)
    {
        return name != null && name.indexOf('.') > 0 ? dottedVector(ctx, ctx.rowCount(), name)
                : null;
    }


    /**
     * {@link OperatorRegistry#columnContentOf}'s scan over a joined column, in content terms: the
     * fill from each cell's missing / {@code ""} / value class, the uniformity against row 0's
     * cell. The joined cells are not a column of the evaluated table, so they take this scan, never
     * the table's cached status (R5). ⛔ Keep the two in step.
     */
    static ColumnContent joinedColumnContent(Vector column, int rowCount)
    {
        if (rowCount <= 0)
        {
            return ColumnContent.NO_ROWS;
        }
        ColumnContentScan.Accumulator acc = new ColumnContentScan.Accumulator();
        for (int r = 0; r < rowCount && !acc.decided(); r++)
        {
            TypedValue tv = column.value(r);
            IDataValue dv = tv.cell();
            boolean missing = tv.isMissing() || dv.isMissingOrInvalid();
            boolean blank = missing || dv.getValueAsString().isEmpty();
            // a missing cell compares by its marker (the typed read's, else the cell's raw
            // value, which ColumnContentScan.normalise reads as the missing value it stands for)
            Object value = tv.isMissing() ? tv.missing() : dv.getValue();
            acc.add(blank, missing, value);
        }
        return acc.result();
    }


    /**
     * {@link OperatorRegistry#maxValueByteLength}'s scan over a joined column (runbook W1b BL1):
     * the largest byte count of the non-missing cells encoded in {@code charset}, {@code 0} when
     * there is none. ⛔ Keep the two in step.
     */
    private static long maxByteLength(Vector column, int rowCount, java.nio.charset.Charset charset)
    {
        long max = 0L;
        for (int r = 0; r < rowCount; r++)
        {
            TypedValue tv = column.value(r);
            IDataValue dv = tv.cell();
            if (tv.isMissing() || dv.isMissingOrInvalid())
            {
                continue;
            }
            max = Math.max(max, dv.getValueAsString().getBytes(charset).length);
        }
        return max;
    }


    /**
     * {@link OperatorRegistry#maxValueLength}'s scan over a joined column: the largest codepoint
     * count over the non-missing cells, {@code 0} when there is none. ⛔ Keep the two in step.
     */
    private static long maxCodePointLength(Vector column, int rowCount)
    {
        long max = 0L;
        for (int r = 0; r < rowCount; r++)
        {
            TypedValue tv = column.value(r);
            IDataValue dv = tv.cell();
            if (tv.isMissing() || dv.isMissingOrInvalid())
            {
                continue;
            }
            String s = dv.getValueAsString();
            max = Math.max(max, s.codePointCount(0, s.length()));
        }
        return max;
    }


    /**
     * T2/VLM — a per-record Define-XML value-level metadata accessor {@code vlm_data_type(X)} /
     * {@code vlm_length(X)} / {@code vlm_mandatory(X)} / {@code vlm_codelist_coded_values(X)} /
     * {@code vlm_codelist_coded_codes(X)} ({@code Value Check against Define XML VLM} rule type).
     * {@code X} is {@code varname()} / {@code variable_name} / absent (the current variable) or a
     * string literal naming a column. For each row the applicable value-level {@code ItemDef} is
     * selected by evaluating the linked WhereClause predicate against the row
     * ({@link VlmResolver#resolve}); the requested attribute of the matched {@code ItemDef} is
     * returned, or {@code null} when no condition matches (⇒ the enclosing predicate does not fire,
     * the native analog of Python's inner-join-drops-unmatched) — {@code vlm_value_length}, the one
     * accessor reading the target cell, answers the computed {@code MIS} there and hands a missing
     * target's own cell through on a match (runbook W2 VL, D85c). A {@code null}
     * {@code vlmResolver} (no Define-XML) yields {@code null} for every row and the rule SKIPs via
     * the {@link MetadataLevel#DEFINE} provider gate in {@code RuleRunner}. A qualified name is a
     * load error naming the bare spelling (QNU N4): a joined dataset's VLM is not served.
     */
    private static ValuePlan compileVlmAccessor(Expr.Call c)
    {
        String fn = c.name();
        // the descriptor declares `name` (optional), so name= is honoured as the positional is
        // (PLAN-string-literal-prefix-rewrite review LOW-5: it was silently ignored)
        Expr arg = NameSlots.nameArgument(c);
        boolean fromCursor = arg == null || isCurrentVariableName(arg);
        String literalName = null;
        if (!fromCursor)
        {
            literalName = switch (Objects.requireNonNull(arg))
            {
            case Expr.Ref ref -> ref.name();
            case Expr.Lit lit when lit.kind() == Expr.LitKind.STRING -> (String) lit.value();
            default -> throw unsupported(
                    fn + " expects a column reference, a string literal, or varname()");
            };
            if (literalName.indexOf('.') > 0)
            {
                // QNU N4: the value-level metadata is the Define-XML VLM of the EVALUATED
                // dataset's variable, and its WhereClause is evaluated against the evaluated row.
                // A qualified name looked the whole dotted text up there and never matched — a
                // silent never-fires. A joined column's VLM is not served, so it is refused.
                throw new RuleDefinitionException(fn + "(" + literalName + ") reads the value-level"
                        + " metadata of a column of the dataset under evaluation: write it bare ("
                        + literalName.substring(literalName.indexOf('.') + 1)
                        + "), never qualified — a joined dataset's value-level metadata is not"
                        + " served");
            }
        }
        boolean cursor = fromCursor;
        String captured = literalName;
        DataValueType type = switch (fn)
        {
        case "vlm_length", "vlm_value_length" -> DataValueType.LONG;
        case "vlm_type_conforms", "vlm_codelist_extensible", "vlm_has_codelist", "vlm_decode_matches", "vlm_has_method", "vlm_has_comment" -> DataValueType.BOOLEAN;
        default -> DataValueType.STRING;
        };
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            VlmResolver vlm = ctx.getVlmResolver();
            String domain = ctx.getDomainName();
            String var;
            if (cursor)
            {
                Object resolved = ctx.resolveVariable("variable_name");
                var = resolved == null ? null : resolved.toString();
            }
            else
            {
                var = captured == null ? null : resolveDomainPrefix(captured, ctx);
            }
            if (vlm == null || var == null || domain == null)
            {
                return ConstVector.computedMissing();
            }
            IDataTable table = ctx.getTable();
            DataTableMeta meta = table.getMetaData();
            String targetVar = var;
            // Fix #123: the decode partner depends only on the cursor variable and the column set,
            // both row-invariant, so it is resolved ONCE here. Resolving it per row would rescan
            // every column on each record (O(rows x columns)) for an unchanging answer.
            String vlmDecodeVar = "vlm_decode_matches".equals(fn)
                    ? resolvePartner(targetVar, meta, _ -> PartnerVerdict.UNKNOWN)
                    : null;
            // PLAN-vlm-matcher-shared VM-3 (a): the column's compiled value list is row-invariant
            // (domain and target variable are), so it is looked up ONCE here; per row only its
            // where clauses are evaluated
            VlmResolver.CompiledValueList vlmList = vlm.lookup(domain, targetVar);
            // owner ruling 2026-11-21 on BF-C10: ONE where-clause reader per vector, the row an
            // argument, so a resolve allocates nothing (no reader per row, no cell per check)
            VlmCells vlmCells = new VlmCells(table, meta);
            // TN-2: the LONG accessors (vlm_length / vlm_value_length) compute a number
            return ComputedVector.ofKind(run.rowCount(), type,
                    type == DataValueType.LONG ? ColumnTypeGate.Kind.NUMERIC : null, null, row ->
                    {
                        VlmResolver.VlmMatch m = VlmResolver.resolve(vlmList, vlmCells, row);
                        if (m == null)
                        {
                            // runbook W2 VL (F I7): no value-level entry matches — the computed MIS
                            // for every accessor (NF §1: the metadata accessors' former null was
                            // folded to the same MIS by the vector); the one accessor that reads
                            // the target cell keeps a missing target's own cell below, so the two
                            // are told apart
                            return ScalarSemantics.computedMissing();
                        }
                        // NF §1: an attribute the matched entry does not carry (a null field) is
                        // the computed missing — it was a null row, folded to the same MIS
                        Object answer = switch (fn)
                        {
                        case "vlm_data_type" -> m.dataType();
                        case "vlm_length" -> m.length() == null ? null : m.length().longValue();
                        case "vlm_mandatory" -> m.mandatory();
                        case "vlm_codelist_coded_values" -> m.codedValues();
                        case "vlm_codelist_coded_codes" -> m.codedCodes();
                        case "vlm_type_conforms" -> vlmTypeConforms(m.dataType(),
                                cellString(table, meta, targetVar, row));
                        case "vlm_codelist_extensible" -> vlmExtensible(ctx.getLibraryProvider(),
                                m.codelistCCode());
                        case "vlm_value_length" -> vlmValueLengthCell(m.dataType(), table, meta,
                                targetVar, row);
                        case "vlm_has_codelist" -> !m.codedValues().isEmpty();
                        case "vlm_decode_matches" -> vlmDecodeMatches(m, targetVar, vlmDecodeVar,
                                table, meta, row);
                        // runbook W1b DV (PLAN-engine-gap-define-vlm-method §4.1): the matched
                        // entry's ItemRef/@MethodOID, ItemDef/@def:CommentOID and origin type (the
                        // variable-level rule: def:Origin/@Type, else @Origin, else "")
                        case "vlm_has_method" -> m.hasMethod();
                        case "vlm_has_comment" -> m.hasComment();
                        case "vlm_origin_type" -> m.originType();
                        default -> throw unsupported("unknown vlm accessor " + fn);
                        };
                        return answer != null ? answer : ScalarSemantics.computedMissing();
                    });
        };
    }

    /**
     * The value-level where clause's cells of one table (PLAN-bugfix-vlm-matcher-missing-ne 4.1;
     * owner ruling 2026-11-21 on BF-C10, the allocation-free reader): an absent column is
     * {@link ValueLevelCell.State#ABSENT} (it reads its default, owner ruling BF-Q1 (i)); a present
     * character value is {@link ValueLevelCell.State#TEXT}, its text the stored string; a missing
     * or invalid cell is its {@link ValueLevelCell.Missing missing kind}
     * ({@link TypedValue#missingIdentityOf}, a bare NaN being {@code MIS}, BNM E5), never
     * {@code null}; any other value is {@link ValueLevelCell.State#TEXT}, its text its string form.
     * Built once per vector: a resolve allocates nothing on the character path (a numeric
     * where-clause cell formats its text, as the string reader before it did).
     *
     * <p>
     * A one-entry memo keeps the last variable's column: {@link DataTableMeta#getColumnIndex} is a
     * linear, case-insensitive scan, the matcher asks {@link #cell} and then {@link #text} for one
     * variable, and the slices of a value list mostly check the same variable, so the scan leaves
     * the per-row path. The memo is mutable, and safe because the reader is confined to the thread
     * of the {@link ComputedVector} that owns it, which must not be shared across rule threads.
     * </p>
     *
     * <p>
     * A second one-entry memo keeps the value {@link #cell} read (the stored string, or the cell's
     * data value) for its variable and row, and {@link #text} answers from it when asked for the
     * same pair, as the matcher does directly after a present state: a numeric where-clause cell is
     * then read once per check, not twice (each read of a double cell builds a data value). Asked
     * for another pair, {@link #text} reads afresh (the tooltip's {@code ModelCells} precedent).
     * </p>
     */
    private static final class VlmCells implements ValueLevelReader
    {

        private final IDataTable table;

        private final DataTableMeta meta;

        /** The variable {@link #lastIndex} was looked up for; {@code null} before the first. */
        private @Nullable String lastName;

        private int lastIndex = -1;

        /** The variable {@link #lastValue} was read for by {@link #cell}; {@code null} before. */
        private @Nullable String lastCellVariable;

        /** The row {@link #lastValue} was read at. */
        private int lastCellRow = -1;

        /** What {@link #cell} read last: the stored {@link String} or the cell's data value. */
        private @Nullable Object lastValue;

        VlmCells(IDataTable aTable, DataTableMeta aMeta)
        {
            table = aTable;
            meta = aMeta;
        }


        private int index(String aName)
        {
            if (!aName.equals(lastName))
            {
                lastIndex = meta.getColumnIndex(aName);
                lastName = aName;
            }
            return lastIndex;
        }


        @Override
        public ValueLevelCell cell(String aVariable, int aRow)
        {
            int idx = index(aVariable);
            if (idx < 0)
            {
                return ValueLevelCell.State.ABSENT;
            }
            IDataTableColumn column = table.getColumn(idx);
            Object raw = column.getValue(aRow);
            if (raw instanceof String)
            {
                remember(aVariable, aRow, raw);
                return ValueLevelCell.State.TEXT;
            }
            IDataValue value = column.getDataValue(aRow);
            remember(aVariable, aRow, value);
            // missingIdentityOf answers every isMissingOrInvalid() cell (CJ-2 C49): a kind, else
            // MIS; it reads no value of a present cell (PLAN-bugfix-datavalues-missing-contract
            // B4), so a present double cell boxes nothing here (VlmReaderAllocationTest's numeric
            // bound)
            MissingValue kind = TypedValue.missingIdentityOf(value);
            return kind != null ? ValueLevelCell.missing(kind) : ValueLevelCell.State.TEXT;
        }


        private void remember(String aVariable, int aRow, Object aValue)
        {
            lastCellVariable = aVariable;
            lastCellRow = aRow;
            lastValue = aValue;
        }


        @Override
        public String text(String aVariable, int aRow)
        {
            Object value = lastValue;
            if (value == null || aRow != lastCellRow || !aVariable.equals(lastCellVariable))
            {
                // outside the protocol the table is read afresh
                IDataTableColumn column = table.getColumn(index(aVariable));
                Object raw = column.getValue(aRow);
                value = raw instanceof String ? raw : column.getDataValue(aRow);
            }
            // else the protocol: the value cell read directly before, a present one
            return value instanceof String s ? s : ((IDataValue) value).getValueAsString();
        }
    }

    /**
     * Reads the string form of {@code name}'s cell at {@code row}, or {@code null} when
     * absent/missing.
     */
    private static @Nullable String cellString(IDataTable table, DataTableMeta meta, String name,
            int row)
    {
        int idx = meta.getColumnIndex(name);
        if (idx < 0)
        {
            return null;
        }
        // Blank resolves by the column's declared type — see ScalarSemantics.resolvedString.
        return ScalarSemantics.resolvedString(table.getColumn(idx), meta.getColumn(idx).getType(),
                row);
    }


    /**
     * SD1230 — whether {@code value} conforms to the Define-XML value-level {@code dataType}. An
     * empty value or an unknown/text-family type conforms (populated-ness is SD1229's concern; the
     * check enforces {@code integer}/{@code float}/{@code date}/{@code datetime} lexical form).
     * {@code float} is an {@code xs:decimal} ({@link #DECIMAL_NUMBER}: optional sign, digits with
     * at most one point, nothing around it), never an exponent, never the JVM's number literals
     * ({@code NaN}, {@code Infinity}, {@code 1.5f}, {@code 0x1p3}) and never a padded value.
     * {@code date} is a complete {@code YYYY-MM-DD} naming a real calendar day, and so is the date
     * part of {@code datetime} ({@link #isCalendarDate}; RV-P38 LOW-2).
     */
    private static @Nullable Boolean vlmTypeConforms(@Nullable String dataType,
            @Nullable String value)
    {
        if (value == null || value.isEmpty() || dataType == null)
        {
            return Boolean.TRUE;
        }
        return switch (dataType.trim().toLowerCase(Locale.ROOT))
        {
        case "integer" -> INTEGER_NUMBER.matcher(value).matches();
        case "float" -> DECIMAL_NUMBER.matcher(value).matches();
        // RV-P38 LOW-2: the date shape, then a real calendar day (the proleptic Gregorian calendar
        // java.time's ResolverStyle.STRICT reads, year 0000 included), by arithmetic: no parse,
        // no exception on the hot path
        case "date" -> VLM_DATE.matcher(value).matches() && isCalendarDate(value);
        case "datetime" -> VLM_DATETIME.matcher(value).matches() && isCalendarDate(value);
        default -> Boolean.TRUE;
        };
    }


    /**
     * Whether the {@code YYYY-MM-DD} that {@code value} opens (its shape already matched, ASCII
     * digits) names a real day of the proleptic Gregorian calendar: a month 01 to 12 and a day 01
     * to the month's length, 29 February only in a leap year — the days
     * {@code LocalDate.parse(…, ResolverStyle.STRICT)} accepts, without its exception.
     */
    private static boolean isCalendarDate(String value)
    {
        int year = digit(value, 0) * 1000 + digit(value, 1) * 100 + digit(value, 2) * 10
                + digit(value, 3);
        int month = digit(value, 5) * 10 + digit(value, 6);
        int day = digit(value, 8) * 10 + digit(value, 9);
        if (month < 1 || month > 12 || day < 1)
        {
            return false;
        }
        boolean leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0);
        int length = month == 2 && leap ? 29 : DAYS_IN_MONTH[month - 1];
        return day <= length;
    }


    /** The ASCII digit at {@code index} of {@code value}, as a number. */
    private static int digit(String value, int index)
    {
        return value.charAt(index) - '0';
    }


    /**
     * Runbook W2 VL ({@code FINDINGS-unowned-residuals} I7, D85c) — {@code vlm_value_length}'s row
     * value for a MATCHED value-level entry: a missing target cell is handed through as that cell,
     * identity and all ({@code .A} stays {@code .A}), never re-minted as the plain missing; an
     * absent target column, or a type the length is not measured for, is the computed {@code MIS};
     * otherwise the measured length ({@link #vlmValueLength}).
     */
    private static Object vlmValueLengthCell(@Nullable String dataType, IDataTable table,
            DataTableMeta meta, String name, int row)
    {
        int idx = meta.getColumnIndex(name);
        if (idx < 0)
        {
            return ScalarSemantics.computedMissing();
        }
        String value = ScalarSemantics.resolvedString(table.getColumn(idx),
                meta.getColumn(idx).getType(), row);
        if (value == null)
        {
            return table.getColumn(idx).getDataValue(row);
        }
        Long length = vlmValueLength(dataType, value);
        return length == null ? ScalarSemantics.computedMissing() : length;
    }


    /**
     * SD1231 — the value's length for the value-level {@code dataType}, as Define-XML 2.1 defines
     * {@code Length} (owner ruling C18, 2026-10-23; the data-type mapping table): an
     * {@code integer} is its width ({@code 007} is 1, {@code 0} is 1), a {@code float} its whole
     * number's width plus its decimal digits, the point not counted ({@code 0.50} is 3); a minus
     * sign counts in both (the integer note); {@code text} is the raw length, and every other type
     * is {@code null} (unmeasured ⇒ the length compare never fires). A value that does not conform
     * to its {@code integer} / {@code float} type ({@code 72.5} under {@code integer}, {@code <5}
     * or {@code 1e5} under {@code float}) has no width in the table's sense and is not measured
     * either: the data type rule ({@link #vlmTypeConforms}, the same predicate) is its one reporter
     * (G-605). The empty value conforms and measures 0. A missing value never reaches here
     * ({@link #vlmValueLengthCell} hands its cell through). ⚠ Until C18 this mirrored the retired
     * Python parity builder (leading zeros stripped to nothing: {@code 0} → 0, {@code 0.50} → 2).
     */
    private static @Nullable Long vlmValueLength(@Nullable String dataType, String value)
    {
        if (dataType == null)
        {
            return null;
        }
        return switch (dataType.trim().toLowerCase(Locale.ROOT))
        {
        // G-605: a value that breaks its type is unmeasured, never a second report of one defect
        case "integer" -> conforms(INTEGER_NUMBER, value) ? (long) wholeNumberWidth(value) : null;
        case "float" ->
        {
            if (!conforms(DECIMAL_NUMBER, value))
            {
                yield null;
            }
            int point = value.indexOf('.');
            yield point < 0 ? (long) wholeNumberWidth(value)
                    : (long) wholeNumberWidth(value.substring(0, point)) + value.length() - point
                            - 1;
        }
        case "text" -> (long) value.length();
        default -> null;
        };
    }


    /**
     * Whether {@code value} spells {@code type}; the empty value conforms, as in
     * {@link #vlmTypeConforms}.
     */
    private static boolean conforms(Pattern type, String value)
    {
        return value.isEmpty() || type.matcher(value).matches();
    }


    /**
     * The Define-XML width of a whole number's text: its digits with the leading zeros stripped —
     * at least one digit when it has any ({@code 000} is 1) — plus one for a minus sign.
     */
    private static int wholeNumberWidth(String s)
    {
        boolean negative = s.startsWith("-");
        String digits = negative || s.startsWith("+") ? s.substring(1) : s;
        int i = 0;
        while (i < digits.length() - 1 && digits.charAt(i) == '0')
        {
            i++;
        }
        return digits.length() - i + (negative ? 1 : 0);
    }


    /**
     * CT2003/CT2006 — whether the record's paired decode value matches the value-level codelist
     * decode of its code value. The code variable is the cursor ({@code codeVar}); its paired
     * decode variable is told by {@link #resolvePartner} with no metadata confirmation (every
     * candidate {@code UNKNOWN}), so by name alone: the code variable's name without its
     * {@code NUM} / {@code CD} / {@code N} suffix ({@code --TESTCD}→{@code --TEST}), else the
     * closed table of {@link DecodePartnerConventions} ({@code AVAL}→{@code AVALC}, {@code ETCD}→
     * {@code ELEMENT}, …); the unique-match fallback cannot answer here. Returns {@code null} (no
     * decision ⇒ no fire) when the code value is empty, no decode variable can be told, the code
     * value is not a term in the value-level codelist (the latter is SD0037's concern), or the
     * decode variable is blank on the record (P41 EDP-D6: a blank decode is not a mismatch, as the
     * library sibling answers), so the check only fires on a genuine decode <em>mismatch</em>.
     */
    private static @Nullable Object vlmDecodeMatches(VlmResolver.VlmMatch m, String codeVar,
            @Nullable String decodeVar, IDataTable table, DataTableMeta meta, int row)
    {
        String codeVal = cellString(table, meta, codeVar, row);
        if (codeVal == null || codeVal.isEmpty())
        {
            return null;
        }
        if (decodeVar == null)
        {
            return null;
        }
        String expectedDecode = m.codeDecodeMap().get(codeVal);
        if (expectedDecode == null)
        {
            return null;
        }
        String decodeVal = cellString(table, meta, decodeVar, row);
        if (decodeVal == null || decodeVal.isEmpty())
        {
            return null; // P41 EDP-D6: a blank decode variable is not a mismatch
        }
        return expectedDecode.equals(decodeVal);
    }


    /**
     * Fix #123 — per-record {@code define_variable_decode_matches} accessor (rule type
     * {@code Value Check against Define XML Variable}). The cursor variable is treated as the
     * <b>code</b> variable: its Define-XML ItemDef codelist supplies a {@code CodedValue → Decode}
     * map, the decode partner is resolved by {@link #resolveDecodePartner}, and each record's
     * decode value is compared to the Decode of its coded value.
     *
     * <p>
     * Returns {@code null} (no decision ⇒ no fire) when the code value is empty, the variable binds
     * no decode-carrying codelist, no decode partner can be resolved/confirmed, the code value is
     * not a term of the codelist (an out-of-codelist value is SD0037's concern), or the decode
     * variable is blank on the record (P41 EDP-D6) — so the check fires only on a genuine decode
     * <b>mismatch</b>. A {@code null} define provider yields {@code null} for every row and the
     * rule SKIPs via the {@link MetadataLevel#DEFINE} provider gate in {@code RuleRunner}.
     * </p>
     *
     * <p>
     * Everything invariant across rows is resolved once, outside the row lambda:
     * {@code getVariableMetadata} performs a linear scan and rebuilds its key map on every call, so
     * calling it per record would be quadratic.
     * </p>
     */
    private static ValuePlan compileDefineVariableDecodeMatches(Expr.Call c)
    {
        // the descriptor declares `name` (optional), so name= is honoured as the positional is
        // (PLAN-string-literal-prefix-rewrite review LOW-5: it was silently ignored)
        Expr arg = NameSlots.nameArgument(c);
        if (arg != null && !isCurrentVariableName(arg))
        {
            throw unsupported(DEFINE_VARIABLE_DECODE_MATCHES + " expects varname() or no argument");
        }
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            MetadataProvider define = ctx.getDefineProvider();
            String domain = ctx.getDomainName();
            Object resolved = ctx.resolveVariable("variable_name");
            String codeVar = resolved == null ? null : resolved.toString();
            if (define == null || domain == null || codeVar == null)
            {
                return ConstVector.computedMissing();
            }
            IDataTable table = ctx.getTable();
            DataTableMeta meta = table.getMetaData();
            Map<String, String> codeDecode = DefineMetadataListCodec.decodeStringMap(
                    define.getVariableMetadata(domain, codeVar).get("codelist_code_decode"));
            if (codeDecode.isEmpty())
            {
                return ConstVector.computedMissing();
            }
            String decodeVar = resolveDecodePartner(codeVar, codeDecode, define, domain, meta);
            if (decodeVar == null)
            {
                return ConstVector.computedMissing();
            }
            String codeColumn = codeVar;
            String decodeColumn = decodeVar;
            return new ComputedVector(run.rowCount(), DataValueType.BOOLEAN, row ->
            {
                // NF §1: no code, or no decode for it, is the computed missing
                String codeVal = cellString(table, meta, codeColumn, row);
                if (codeVal == null || codeVal.isEmpty())
                {
                    return ScalarSemantics.computedMissing();
                }
                String expected = codeDecode.get(codeVal);
                if (expected == null)
                {
                    return ScalarSemantics.computedMissing();
                }
                // P41 EDP-D6: a blank decode variable is no verdict, as the library sibling answers
                String decodeVal = cellString(table, meta, decodeColumn, row);
                if (decodeVal == null || decodeVal.isEmpty())
                {
                    return ScalarSemantics.computedMissing();
                }
                return expected.equals(decodeVal);
            });
        };
    }


    /**
     * Fix #123 — resolves the decode partner of {@code codeVar}: <b>suffix proposes, metadata
     * confirms</b>.
     *
     * <ol>
     * <li><b>Suffix step.</b> Strip each of {@link #DECODE_PARTNER_SUFFIXES} (longest first). A
     * candidate must exist as a column <i>and</i> be confirmed. This resolves the collisions that
     * decode-set matching alone cannot — {@code TRTPN}→{@code TRTP}, not {@code TRTA}.</li>
     * <li><b>Conventions step.</b> Otherwise the closed table of {@link DecodePartnerConventions}
     * ({@code ETCD}→{@code ELEMENT}, {@code AVAL}→{@code AVALC}, …): the first named candidate that
     * is a column and not rejected.</li>
     * <li><b>Unique-match fallback.</b> If neither step paired, scan the remaining columns and
     * accept only when <b>exactly one</b> confirms; ambiguity yields {@code null}.</li>
     * </ol>
     *
     * <p>
     * <b>Confirmation</b> = the candidate's own define codelist coded-value set equals the code
     * variable's decode set; when the candidate binds no codelist, every distinct observed value of
     * the candidate column must be in the decode set (a column with no populated value is not
     * confirmable and is rejected). The gate is what makes the wide suffix set safe: {@code N} is
     * collision-prone, and without confirmation a coincidental name match would pair.
     * </p>
     *
     * @param codeVar
     *            the code variable (the cursor)
     * @param codeDecode
     *            its {@code CodedValue → Decode} map (non-empty)
     * @param define
     *            the define provider
     * @param domain
     *            the domain name
     * @param meta
     *            the dataset metadata
     * @return the confirmed decode partner column, or {@code null}
     */
    private static @Nullable String resolveDecodePartner(String codeVar,
            Map<String, String> codeDecode, MetadataProvider define, String domain,
            DataTableMeta meta)
    {
        Set<String> decodes = new HashSet<>(codeDecode.values());
        // One snapshot of the domain's define variables — getVariableMetadata rescans per call.
        // Probed with the dataset's column names, so matched by NAME ignoring letter case
        // (register CIT §1). When two ItemDefs differ only in case, an exact spelling wins, and
        // otherwise the FIRST declared spelling — as DefineXmlMetadataProvider.getVariableMetadata
        // and VlmResolver resolve it. (An identically spelled duplicate still replaces the earlier
        // entry, as before.)
        Map<String, String> codedValuesByVar = new LinkedHashMap<>();
        Map<String, String> firstSpelling = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Map<String, String> v : define.getDomainVariables(domain))
        {
            String name = v.get("name");
            if (name != null)
            {
                codedValuesByVar.put(name, v.get("codelist_coded_values"));
                firstSpelling.putIfAbsent(name, name);
            }
        }
        return resolvePartner(codeVar, meta, candidate ->
        {
            String spelling = codedValuesByVar.containsKey(candidate) ? candidate
                    : firstSpelling.get(candidate);
            return defineVerdict(decodes, spelling == null ? null : codedValuesByVar.get(spelling));
        });
    }

    /**
     * Fix #123 — verdict of a candidate decode partner. Deliberately three-valued: metadata can say
     * yes, say no, or have nothing to say. Treating "nothing to say" as a rejection would silently
     * drop the many partners that bind no codelist of their own; treating it as an acceptance in
     * the fallback would pair on no evidence at all.
     */
    enum PartnerVerdict
    {
        /** Metadata positively identifies this as the decode partner. */
        CONFIRMED,
        /** Metadata contradicts the pairing — reject even if the name matches. */
        REJECTED,
        /** No metadata to judge by; the naming convention is the only evidence. */
        UNKNOWN
    }

    /**
     * Fix #123 — the shared <b>suffix proposes, metadata confirms</b> partner resolution used by
     * all three paired code/decode accessors. Only the confirmation differs, so it is supplied as
     * {@code confirm}.
     *
     * <ol>
     * <li><b>Suffix step</b> — strip each of {@link #DECODE_PARTNER_SUFFIXES} (longest first). The
     * candidate must exist as a column and must not be {@link PartnerVerdict#REJECTED}: a
     * CDISC-conventional name is itself evidence, so an {@link PartnerVerdict#UNKNOWN} candidate is
     * accepted here. This resolves collisions no content check can ({@code TRTPN}→{@code TRTP}, not
     * {@code TRTA}).</li>
     * <li><b>Conventions step</b> (P41, G-604) — otherwise the candidates the closed table
     * {@link DecodePartnerConventions#partnersOf} names for the code variable, in order: the first
     * that is a column and is not {@link PartnerVerdict#REJECTED}. The table holds the IG pairs no
     * suffix tells ({@code AVAL}→{@code AVALC}, the BDS shortened names such as
     * {@code AVALCA1N}→{@code AVALCAT1}, {@code ETCD}→{@code ELEMENT}, {@code QNAM}→
     * {@code QLABEL}); it names no {@code xFN}→{@code xFL} pair. Because the suffix step runs
     * first, no pair it resolves moves.</li>
     * <li><b>Unique-match fallback</b> — otherwise accept the single
     * {@link PartnerVerdict#CONFIRMED} column, if there is exactly one. Positive metadata evidence
     * is required here because there is no naming evidence; this is what reaches the non-convention
     * pairs a define confirms. Ambiguity yields {@code null}.</li>
     * </ol>
     *
     * <p>
     * <b>Confirmation never reads the record values being validated.</b> An earlier revision
     * confirmed a candidate by checking that its observed values were all valid decodes, which is
     * self-defeating: the very mismatch the rule exists to report would make the pair fail
     * confirmation and fire nothing. Confirmation is metadata-only.
     * </p>
     *
     * @param codeVar
     *            the code variable (the cursor)
     * @param meta
     *            the dataset metadata
     * @param confirm
     *            metadata verdict for a candidate column name
     * @return the resolved partner column, or {@code null}
     */
    static @Nullable String resolvePartner(String codeVar, DataTableMeta meta,
            java.util.function.Function<String, PartnerVerdict> confirm)
    {
        for (String suffix : DECODE_PARTNER_SUFFIXES)
        {
            // Column names match ignoring letter case (register CIT §1): trtpn proposes trtp.
            if (codeVar.length() <= suffix.length() || !codeVar.regionMatches(true,
                    codeVar.length() - suffix.length(), suffix, 0, suffix.length()))
            {
                continue;
            }
            int idx = meta.getColumnIndex(codeVar.substring(0, codeVar.length() - suffix.length()));
            // The partner is named in the dataset's own spelling, like every column the engine
            // binds.
            String candidate = idx >= 0 ? meta.getColumn(idx).getName() : null;
            if (candidate != null && confirm.apply(candidate) != PartnerVerdict.REJECTED)
            {
                return candidate;
            }
        }
        // P41 (G-604): the closed conventions table, for the pairs no suffix tells (AVAL / AVALC,
        // the BDS shortened names, ETCD / ELEMENT, QNAM / QLABEL); an UNKNOWN candidate is
        // accepted as in the suffix step, a REJECTED one falls through to the fallback
        for (String named : DecodePartnerConventions.partnersOf(codeVar))
        {
            int idx = meta.getColumnIndex(named);
            String candidate = idx >= 0 ? meta.getColumn(idx).getName() : null;
            // (no table row names its own code variable, so the cursor needs no exclusion here)
            if (candidate != null && confirm.apply(candidate) != PartnerVerdict.REJECTED)
            {
                return candidate;
            }
        }
        String only = null;
        for (int i = 0; i < meta.getColumnCount(); i++)
        {
            String candidate = meta.getColumn(i).getName();
            if (candidate.equalsIgnoreCase(codeVar)
                    || confirm.apply(candidate) != PartnerVerdict.CONFIRMED)
            {
                continue;
            }
            if (only != null)
            {
                return null; // ambiguous — give up rather than guess
            }
            only = candidate;
        }
        return only;
    }


    /**
     * Fix #123 — metadata verdict for a define-backed candidate: its own ItemDef codelist coded
     * values equal the code variable's decode set ({@link PartnerVerdict#CONFIRMED}), differ
     * ({@link PartnerVerdict#REJECTED}), or it binds no codelist at all
     * ({@link PartnerVerdict#UNKNOWN}).
     */
    private static PartnerVerdict defineVerdict(Set<String> decodes, @Nullable String codedValues)
    {
        List<String> coded = DefineMetadataListCodec.decode(codedValues);
        if (coded.isEmpty())
        {
            return PartnerVerdict.UNKNOWN;
        }
        return decodes.equals(new HashSet<>(coded)) ? PartnerVerdict.CONFIRMED
                : PartnerVerdict.REJECTED;
    }

    /**
     * E9 — the {@code library_variable_code_pair_matches} accessor name (operand and function share
     * the name; see {@code MetadataOperandMapping} / {@code BuiltinRegistry}).
     */
    static final String LIBRARY_CODE_PAIR_MATCHES = "library_variable_code_pair_matches";

    /**
     * Fix #123 — the {@code define_variable_decode_matches} accessor name (operand and function
     * share the name, like {@link #LIBRARY_CODE_PAIR_MATCHES}).
     */
    static final String DEFINE_VARIABLE_DECODE_MATCHES = "define_variable_decode_matches";

    /** Runbook W1b DV, Q3 (c): the per-record Define-XML codelist decode accessor. */
    static final String CODELIST_DECODE = net.cumba.corej.core.expr.eval.spi.CompilerDispatchedCalls.CODELIST_DECODE;

    /** P5 (EG-FSC-03): the per-record Define-XML codelist term-code accessor. */
    static final String DEFINE_VARIABLE_TERM_CODE = net.cumba.corej.core.expr.eval.spi.CompilerDispatchedCalls.DEFINE_VARIABLE_TERM_CODE;

    /**
     * {@code codelist_decode(X)} ({@code PLAN-engine-gap-define-vlm-method} Q3 (c), runbook W1b DV,
     * coordinator D14): per record, the Define-XML decode of the record's value of {@code X} in the
     * codelist the variable-level {@code ItemDef} binds — the {@code CodedValue → Decode} map
     * {@code define_variable_decode_matches} reads (English / first {@code TranslatedText}).
     * {@code X} is a bare column, a string literal naming one (a name slot), {@code varname()} /
     * absent (the current variable); a qualified name is refused as the {@code vlm_*} accessors
     * refuse it. Missing when the define declares no such variable, the variable binds no codelist
     * or none with decodes, the value is empty, or the value is not a decoded term; a {@code null}
     * define provider yields missing on every row and the rule SKIPs via the DEFINE provider gate
     * ({@code MetadataExprScan.readsDefinePerRecord}).
     */
    private static ValuePlan compileCodelistDecode(Expr.Call c)
    {
        DefineCodelistTarget target = DefineCodelistTarget.of(c, CODELIST_DECODE);
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            MetadataProvider define = ctx.getDefineProvider();
            String domain = ctx.getDomainName();
            String var = target.variable(ctx);
            if (define == null || domain == null || var == null)
            {
                return ConstVector.computedMissing();
            }
            Map<String, String> codeDecode = DefineMetadataListCodec.decodeStringMap(
                    define.getVariableMetadata(domain, var).get("codelist_code_decode"));
            if (codeDecode.isEmpty())
            {
                return ConstVector.computedMissing();
            }
            IDataTable table = ctx.getTable();
            DataTableMeta meta = table.getMetaData();
            String column = var;
            return new ComputedVector(run.rowCount(), DataValueType.STRING, row ->
            {
                // NF §1: an empty cell, or a code with no decode, is the computed missing
                String value = cellString(table, meta, column, row);
                String decoded = value == null || value.isEmpty() ? null : codeDecode.get(value);
                return decoded == null ? ScalarSemantics.computedMissing() : decoded;
            });
        };
    }

    /**
     * The variable a per-record Define-XML codelist read names ({@code codelist_decode},
     * {@code define_variable_term_code}): the cursor ({@code varname()} or no argument), or a bare
     * column / a string literal naming a column of the dataset under evaluation. A qualified name
     * is refused at compile time — a joined dataset's define metadata is not served.
     */
    private record DefineCodelistTarget(boolean cursor, @Nullable String literal)
    {

        static DefineCodelistTarget of(Expr.Call c, String function)
        {
            Expr arg = NameSlots.nameArgument(c);
            if (arg == null || isCurrentVariableName(arg))
            {
                return new DefineCodelistTarget(true, null);
            }
            String literalName = switch (arg)
            {
            case Expr.Ref ref -> ref.name();
            case Expr.Lit lit when lit.kind() == Expr.LitKind.STRING -> (String) lit.value();
            default -> throw unsupported(
                    function + " expects a column reference, a string literal, or varname()");
            };
            if (literalName.indexOf('.') > 0)
            {
                throw new RuleDefinitionException(function + "(" + literalName
                        + ") reads the Define-XML codelist of a column of the dataset under"
                        + " evaluation: write it bare ("
                        + literalName.substring(literalName.indexOf('.') + 1)
                        + "), never qualified — a joined dataset's define metadata is not served");
            }
            return new DefineCodelistTarget(false, literalName);
        }


        @Nullable
        String variable(EvaluationContext ctx)
        {
            if (cursor)
            {
                Object resolved = ctx.resolveVariable("variable_name");
                return resolved == null ? null : resolved.toString();
            }
            return literal == null ? null : resolveDomainPrefix(literal, ctx);
        }
    }

    /**
     * {@code define_variable_term_code(X)} ({@code PLAN-corej-engine-pack-l-gaps} P5, EG-FSC-03,
     * EP-D6): per record, the NCI C-code of the record's value of {@code X} through the codelist
     * the <b>study's define</b> binds to the variable — the term's own {@code nci:ExtCodeID} alias
     * ({@code codelist_term_codes}), else the term's concept id in the bound CT codelist the define
     * codelist's own {@code nci:ExtCodeID} alias ({@code ccode}) names. {@code X} takes the forms
     * {@code codelist_decode} takes ({@link DefineCodelistTarget}). Missing for an empty value, a
     * value that is not a term of the define's codelist (the define governs — an out-of-codelist
     * value is another rule's concern), a variable without a define codelist, and a term neither
     * leg codes. Bound CT only: without a usable library the CT leg is inert, never a
     * newest-package guess. A {@code null} define provider yields missing on every row and the rule
     * SKIPs via the DEFINE provider gate ({@code MetadataExprScan.readsDefinePerRecord}).
     * Everything is resolved once per evaluation (the define's variable map, the CT codelist's term
     * map); a row is a map lookup.
     */
    private static ValuePlan compileDefineVariableTermCode(Expr.Call c)
    {
        DefineCodelistTarget target = DefineCodelistTarget.of(c, DEFINE_VARIABLE_TERM_CODE);
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            MetadataProvider define = ctx.getDefineProvider();
            String domain = ctx.getDomainName();
            String var = target.variable(ctx);
            if (define == null || domain == null || var == null)
            {
                return ConstVector.computedMissing();
            }
            Map<String, String> variable = define.getVariableMetadata(domain, var);
            Set<String> terms = new HashSet<>(
                    DefineMetadataListCodec.decode(variable.get("codelist_coded_values")));
            if (terms.isEmpty())
            {
                return ConstVector.computedMissing();
            }
            Map<String, String> itemCodes = DefineMetadataListCodec
                    .decodeStringMap(variable.get("codelist_term_codes"));
            Map<String, String> ctCodes = boundCtTermCodes(ctx.getLibraryProvider(),
                    variable.get("ccode"));
            IDataTable table = ctx.getTable();
            DataTableMeta meta = table.getMetaData();
            String column = var;
            return new ComputedVector(run.rowCount(), DataValueType.STRING, row ->
            {
                // NF §1: an empty cell, a value outside the define's codelist or an uncoded term
                // is the computed missing
                String value = cellString(table, meta, column, row);
                if (value == null || value.isEmpty() || !terms.contains(value))
                {
                    return ScalarSemantics.computedMissing();
                }
                String code = itemCodes.get(value);
                if (code == null)
                {
                    code = ctCodes.get(value);
                }
                return code == null ? ScalarSemantics.computedMissing() : code;
            });
        };
    }


    /**
     * The bound CT codelist {@code codelistCode} names, as submission value &rarr; term concept id;
     * empty without a library, on a library that cannot be asked, for a blank code and for a
     * codelist the bound CT does not hold.
     */
    private static Map<String, String> boundCtTermCodes(@Nullable MetadataProvider library,
            @Nullable String codelistCode)
    {
        if (library == null || codelistCode == null || codelistCode.isBlank()
                || library.isLibraryUnavailable())
        {
            return Map.of();
        }
        java.util.Optional<net.cumba.datatable.metadata.ICodeList> codelist = library
                .getCodelist(codelistCode.strip());
        if (codelist.isEmpty())
        {
            return Map.of();
        }
        Map<String, String> codes = new java.util.HashMap<>();
        for (net.cumba.datatable.metadata.ICodelistEntry entry : codelist.get().getEntries())
        {
            String concept = entry.getConceptId();
            if (entry.getCodeValue() != null && concept != null && !concept.isBlank())
            {
                codes.putIfAbsent(entry.getCodeValue(), concept);
            }
        }
        return codes;
    }

    /**
     * Fix #123 — candidate suffixes for the decode partner, <b>longest first</b> so
     * {@code VISITNUM} strips to {@code VISIT} and never to {@code VISITNU}. Derived empirically
     * from the shipped defines (see plans/done/PLAN-define-variable-decode-pairing.md §2.5):
     * {@code N} dominates (AVISITN/AVISIT, RACEN/RACE, TRTPN/TRTP), then {@code NUM}
     * (VISITNUM/VISIT), then {@code CD} (PARAMCD/PARAM).
     */
    private static final List<String> DECODE_PARTNER_SUFFIXES = List.of("NUM", "CD", "N");

    /**
     * CT2003 — per-record {@code library_variable_code_pair_matches} accessor (rule type
     * {@code Value Check against Library Metadata}). The current variable is the code variable
     * (e.g. {@code --TESTCD}); its paired decode variable is told by the shared resolver
     * {@link #resolvePartner} — the suffix step ({@code NUM} / {@code CD} / {@code N}), the closed
     * conventions table ({@link DecodePartnerConventions}), then the unique-match fallback — each
     * candidate confirmed by CDISC-CT concept ids. For each row the code value is mapped to its
     * CDISC-CT term concept id (via {@link MetadataProvider#getCodelistCodeMap} for the code
     * variable's bound codelist) and the paired decode value is mapped to its term concept id (the
     * decode variable's codelist map); the accessor returns {@code true} when the two concept ids
     * are equal — paired {@code --TESTCD} / {@code --TEST} terms share their concept id in the
     * CDISC CT. Returns {@code null} (no decision ⇒ no fire) when the code value is empty, the
     * decode variable cannot be derived / is absent, or either value is not a term of its codelist
     * — so the check fires only on a genuine cross-codelist mismatch. A {@code null} library
     * provider yields {@code null} for every row and the rule SKIPs via the
     * {@link MetadataLevel#LIBRARY} provider gate in {@code RuleRunner}.
     */
    private static ValuePlan compileLibraryCodePairMatches(Expr.Call c)
    {
        // the descriptor declares `name` (optional), so name= is honoured as the positional is
        // (PLAN-string-literal-prefix-rewrite review LOW-5: it was silently ignored)
        Expr arg = NameSlots.nameArgument(c);
        if (arg != null && !isCurrentVariableName(arg))
        {
            throw unsupported(LIBRARY_CODE_PAIR_MATCHES + " expects varname() or no argument");
        }
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            MetadataProvider library = ctx.getLibraryProvider();
            String domain = ctx.getDomainName();
            Object resolved = ctx.resolveVariable("variable_name");
            String codeVar = resolved == null ? null : resolved.toString();
            if (library == null || domain == null || codeVar == null)
            {
                return ConstVector.computedMissing();
            }
            IDataTable table = ctx.getTable();
            DataTableMeta meta = table.getMetaData();
            // Fix #373 — getCodelistCodeMap resolves through findColumn ALONE, so it misses a
            // split member exactly as getVariableMetadata's leg 1 does. Resolve the key ONCE and
            // reuse it for all three lookups below: re-probing per variable could pick a different
            // key for the code and decode halves and compare two unrelated codelists.
            // ⚠ The AP/SUPP shapes are NOT resolved here — getCodelistCodeMap now canonicalises
            // them itself (Fix #373, provider side), which is where the canonical name is known.
            String resolvedDomain = domain;
            Map<String, String> resolvedCodeMap = library.getCodelistCodeMap(domain, codeVar);
            if (resolvedCodeMap.isEmpty())
            {
                String byDomain = libraryVariableDomain(table, domain);
                if (!byDomain.equals(domain))
                {
                    resolvedCodeMap = library.getCodelistCodeMap(byDomain, codeVar);
                    resolvedDomain = byDomain;
                }
            }
            if (resolvedCodeMap.isEmpty())
            {
                return ConstVector.computedMissing();
            }
            // Assigned exactly once so both stay effectively final for the row lambda below.
            final Map<String, String> codeMap = resolvedCodeMap;
            final String libDomain = resolvedDomain;
            // Fix #123: widened from the CD-only convention to the shared resolver. Confirmation
            // here is CDISC-CT concept-id alignment — paired codelists (e.g. LBTESTCD / LBTEST)
            // publish the same concept id for every term, which is exactly this operand's premise.
            Set<String> codeConcepts = new HashSet<>(codeMap.values());
            String decodeVar = resolvePartner(codeVar, meta, candidate ->
            {
                Map<String, String> candidateMap = library.getCodelistCodeMap(libDomain, candidate);
                if (candidateMap.isEmpty())
                {
                    return PartnerVerdict.UNKNOWN; // no published codelist to judge by
                }
                return codeConcepts.equals(new HashSet<>(candidateMap.values()))
                        ? PartnerVerdict.CONFIRMED
                        : PartnerVerdict.REJECTED;
            });
            if (decodeVar == null)
            {
                return ConstVector.computedMissing();
            }
            Map<String, String> decodeMap = library.getCodelistCodeMap(libDomain, decodeVar);
            String codeColumn = codeVar;
            String decodeColumn = decodeVar;
            return new ComputedVector(run.rowCount(), DataValueType.BOOLEAN, row ->
            {
                // NF §1: an unanswerable row is the computed missing
                String codeVal = cellString(table, meta, codeColumn, row);
                if (codeVal == null || codeVal.isEmpty())
                {
                    return ScalarSemantics.computedMissing();
                }
                String codeCcode = codeMap.get(codeVal);
                if (codeCcode == null)
                {
                    return ScalarSemantics.computedMissing();
                }
                String decodeVal = cellString(table, meta, decodeColumn, row);
                String decodeCcode = decodeVal == null ? null : decodeMap.get(decodeVal);
                if (decodeCcode == null)
                {
                    return ScalarSemantics.computedMissing();
                }
                return codeCcode.equals(decodeCcode);
            });
        };
    }


    /**
     * CT2004/CT2005 — whether the matched value-level codelist (identified by its NCI C-code) is
     * extensible per the CDISC CT library. Defaults to {@code true} (extensible) when the library
     * or the codelist C-code is unavailable, matching
     * {@code MetadataProvider.isCodelistExtensible}'s unknown-codelist default and the Python VLM
     * builder, so a non-extensible check (CT2004) never false-fires without a library.
     */
    private static Boolean vlmExtensible(@Nullable MetadataProvider library, @Nullable String cCode)
    {
        if (library == null || cCode == null)
        {
            return Boolean.TRUE;
        }
        // The orElse(TRUE) is the documented VLM parity default (see the method javadoc), spelled
        // out here since isCodelistExtensible itself no longer fails open (F-corej-ct-02).
        return library.isCodelistExtensible(cCode).orElse(Boolean.TRUE);
    }

    // ---------------------------------------------------------------------
    // Operand (value) plans
    // ---------------------------------------------------------------------


    private static ValuePlan valuePlan(Expr e)
    {
        return operandPlan(e, false);
    }


    /**
     * {@code PLAN-binding-substitutability-e6-gaps} G1 (BF-C4, BF-Q1 ⓐ): whether {@code arg} is a
     * <b>condition expression</b> written at a BOOLEAN parameter the registry reads once per call
     * ({@code ListOperandLevel.PER_CALL_PARAMETERS}: the five dictionary functions'
     * {@code case_sensitive}, {@code referenced_dataset_variables}' {@code qualifiers}) — the flag
     * spelling a {@code $}-binding would hold, {@code case_sensitive=(1 == 2)}. Keyed on the
     * parameter, never on {@link #operandPlan}'s default arm: a comparison in any other value slot
     * stays "unsupported operand Binary". The level gate for both spellings is BS1's
     * ({@code ListOperandLevel}: a per-row flag is refused at load).
     */
    private static boolean isFlagExpressionAtPerCallParameter(
            @Nullable FunctionDescriptor descriptor, int slot, Expr arg)
    {
        if (descriptor == null || slot >= descriptor.parameters().size())
        {
            return false;
        }
        Parameter parameter = descriptor.parameters().get(slot);
        Set<String> perCall = ListOperandLevel.PER_CALL_PARAMETERS.get(descriptor.name());
        return parameter.type() == net.cumba.corej.core.expr.typed.ExprType.Primitive.BOOLEAN
                && perCall != null && perCall.contains(parameter.name()) && isConditionExpr(arg);
    }


    /**
     * The plan of a flag expression at a per-call BOOLEAN parameter (G1): the binding program the
     * expression would hold as a {@code $}-binding, compiled <b>eagerly</b> (confirmation look F12:
     * a flag {@link #compileBinding} refuses is a load error, never a run ERROR) and read once per
     * run as the binding is handed over ({@code GroupSplice.datasetLevelValue}) — a data-dependent
     * flag ({@code record_count() > 1}) differs per dataset, so it is never folded to a constant.
     * Where the binding's hand-over value is {@code null} — on an empty dataset (review L3: the
     * bound form's {@code firstValue} of an empty vector is the same) and for a MISSING value
     * ({@code BindingValue.firstValue} projects a missing carrier to {@code null} through
     * {@code ConstVector.value} / {@code TypedValue.resolved}, NV10; clean in practice: a flag is a
     * comparison, whose value is a boolean and never missing, null-free terminal review L5) — the
     * plan answers the READER's absent-flag default as a real value ({@code NV11} class (iii),
     * owner 2026-11-02): the same verdict the reader gave the absent operand it used to receive,
     * now a value, never "no vector".
     *
     * @param arg
     *            the flag expression
     * @param absentDefault
     *            the reader's default for an absent flag ({@link #perCallFlagDefault})
     * @return the flag's plan
     */
    static ValuePlan datasetLevelFlagPlan(Expr arg, boolean absentDefault)
    {
        BindingProgram program = compileBinding(arg);
        ConstVector absent = ConstVector.of(absentDefault);
        return run ->
        {
            Object value = net.cumba.corej.core.exec.GroupSplice.datasetLevelValue(program,
                    run.ctx());
            return value == null ? absent : ConstVector.of(value);
        };
    }


    /**
     * The absent-flag default of the per-call BOOLEAN parameter at {@code slot} — the default its
     * reader applies ({@code CaseFold.caseSensitive}: case-sensitive; the {@code qualifiers} flag
     * of {@code referenced_dataset_variables}: no qualifiers). A new per-call BOOLEAN parameter
     * must declare its default here ({@code ListOperandLevel.PER_CALL_PARAMETERS}).
     */
    static boolean perCallFlagDefault(@Nullable FunctionDescriptor descriptor, int slot)
    {
        if (descriptor == null)
        {
            throw new IllegalStateException(
                    "a per-call flag is read only at a registered function");
        }
        String parameter = descriptor.parameters().get(slot).name();
        return switch (parameter)
        {
        case CaseFold.CASE_SENSITIVE_PARAMETER -> CaseFold.CASE_SENSITIVE_DEFAULT;
        case net.cumba.corej.core.exec.ReferencedDatasetVariables.QUALIFIERS_PARAMETER -> net.cumba.corej.core.exec.ReferencedDatasetVariables.QUALIFIERS_DEFAULT;
        case net.cumba.corej.core.expr.eval.spi.BuiltinFunctions.NEGATIVE_PARAMETER -> net.cumba.corej.core.expr.eval.spi.BuiltinFunctions.NEGATIVE_DEFAULT;
        default -> throw new IllegalStateException("the per-call flag parameter " + parameter
                + " of " + descriptor.name() + " declares no absent-flag default");
        };
    }


    /**
     * Whether {@code arg}, bound at parameter {@code slot} of a registered BOOLEAN predicate, is a
     * list literal at a parameter DECLARED a list ({@code contains_any(x, list)}, runbook W1b
     * LE1′): it is then the one constant list its members spell ({@link #argumentPlan}), as the
     * same list bound as a {@code $}-binding is. Gated on the declared type so that a list literal
     * at an untyped parameter ({@code contains(X, ["A"])}) keeps today's refusal instead of
     * reaching the scalar kernel as a rendered text.
     */
    private static boolean isListLiteralAtListParameter(@Nullable FunctionDescriptor descriptor,
            int slot, Expr arg)
    {
        return arg instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST && descriptor != null
                && slot < descriptor.parameters().size()
                && !descriptor.parameters().get(slot).collector()
                && descriptor.parameters().get(slot)
                        .type() instanceof net.cumba.corej.core.expr.typed.ExprType.ListOf;
    }


    /**
     * A registry function's bound argument: a static <b>list literal</b> (wave 4,
     * {@code codelist_terms(codelists=["DOMAIN"], …)}, {@code minus(["AGEU", …], subtract=…)}) is
     * the one constant list its members spell — exactly what the same list bound as a
     * {@code $}-binding is ({@link #compileBinding}), so a list authored inline and one authored as
     * a binding answer alike; everything else is the operand plan.
     */
    private static ValuePlan argumentPlan(Expr arg)
    {
        if (arg instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST)
        {
            if (NameListBinding.isNameList(lit))
            {
                // PLAN-elementwise-list-functions §3.3 (owner Q14 (c); runbook W1a E4): [X, Y] is a
                // list of column NAMES everywhere — at a value parameter it is neither the names'
                // text (what the same literal means as a $keys binding, D1-A) nor the cells. Stage
                // A files the same hint for a Check, the loader's seam (validateRegistryCall) for
                // the paths stage A never walks; here the rule is WRONG, never merely unsupported
                // (runbook W4 E8 residue: an unsupported would only degrade it)
                throw new RuleDefinitionException(bareNameListHint(lit));
            }
            ConstVector list = ConstVector.of(listLiteralValues(lit));
            return _ -> list;
        }
        return operandPlan(arg, true);
    }


    /**
     * The ruled hint for a bare-name list at a value parameter, with the authored names in place:
     * <i>"[X, Y] is a list of column names; to read their values write values([X, Y])"</i>.
     *
     * @param lit
     *            the list literal of column references
     * @return the hint
     */
    public static String bareNameListHint(Expr.Lit lit)
    {
        String names = "[" + String.join(", ", NameListBinding.names(lit)) + "]";
        return names + " is a list of column names; to read their values write values(" + names
                + ")";
    }


    /**
     * ⭐⭐ <b>The {@code foldAbsentColumn} parameter is GONE (2026-09-21).</b> This method used to
     * have a three-argument overload whose flag decided whether a name-position column resolving to
     * nothing materialised as an absent COLUMN or stayed {@code null}. Its own javadoc explained
     * the point: <i>"the fork materialises the COLUMN ({@code patched[target] = ""}) and lets every
     * downstream function see it, so {@code len(X)} over an absent {@code X} must be {@code 0}, not
     * missing."</i>
     *
     * <p>
     * ⛔ Under the UNIFORMITY ruling (owner, 2026-09-21 — <i>"The variable reference should be
     * handled the same way everywhere. It should not depend on the location or surrounding framing
     * (e.g. function name or parameter position or anything else)"</i>) that materialisation is
     * <b>unconditional</b>, so the flag has no behaviour left to carry. It was a per-caller switch
     * on what a bare name MEANS — `empty()` passed {@code !firesOnAbsentColumn}, the list accessors
     * passed {@code !isListAccessor} — which is precisely the surrounding-framing dependence the
     * ruling forbids. Error Prone's {@code [UnusedVariable]} is what proved it dead rather than
     * merely redundant.
     * </p>
     */
    private static ValuePlan operandPlan(Expr e, boolean namePosition)
    {
        return switch (e)
        {
        case Expr.Lit lit ->
        {
            ConstVector cv = ConstVector.of(literalObject(lit));
            yield _ -> cv;
        }
        case Expr.Ref r ->
        {
            if (r.kind() == OperandKind.WILDCARD_COLUMN)
            {
                // `--`-prefix domain wildcard (e.g. `--SEQ`): since D77 the bind-time stage
                // (RuleSpecialiser) rewrites these before execution, so the plan built here is
                // reached only by the load-time support probe (isSupported compiles, never
                // evaluates) — at evaluation resolveDomainPrefix ASSERTS and throws. Of the other
                // wildcards, a scalar `${VAR[:fmt]}` substitution compiles to a per-row
                // substitutedScalarPlan and a dot-qualified RELREC.`**` reference to a per-row
                // dotted plan (both below). What remains — `*`/`**`/ADaM-capture column
                // enumeration (arity-changing, expanded to N rules by WildcardExpander) and the
                // list-valued `${*}` — needs machinery the native backend lacks and is rejected as
                // unsupported, so the rule reports the "no native expression form" ERROR; there is
                // no other evaluator to fall back to.
                if (isDomainPrefixWildcard(r.name()) || isDottedDomainPrefixReference(r.name()))
                {
                    yield valueRefPlan(r.name());
                }
                // `${VAR[:fmt]}` scalar operand-substitution (Fix #37): the concrete column name is
                // a per-row function of the row's driver cells, so it cannot be resolved once at
                // compile time like `--SEQ`. It is, however, a single dynamic column read with no
                // arity change — so we yield a per-row ComputedVector that mirrors
                // substitution in value and name position. A `${*}`
                // wildcard (list-valued) or a parse failure is still rejected as unsupported.
                OperandSubstitutor.ParsedOperand parsed = parseScalarSubstitution(r.name());
                if (parsed instanceof OperandSubstitutor.Scalar scalar && parsed.hasDrivers())
                {
                    yield substitutedScalarPlan(scalar);
                }
                // P5b: a dot-qualified `**` reference (AE.**TERM) routes through the SAME
                // engine-agnostic joined-dataset lookup the legacy ValueResolver consults — a
                // scalar per-row read with no arity change. (Until W5 of
                // PLAN-merged-evaluation-table the forward-RELREC lookup resolved the `**` per
                // bound row; the related domains are parts now and the rules name them.)
                if (isDottedStarStar(r.name()))
                {
                    yield valueRefPlan(r.name());
                }
                throw unsupported("wildcard/prefix operand '" + r.name()
                        + "' is resolved downstream; not native-supported");
            }
            if (r.kind() == OperandKind.OPERATION_REF)
            {
                yield boolListRefused(valueRefPlan(r.name()), r.name());
            }
            yield valueRefPlan(r.name());
        }
        case Expr.Binary bin when isValueBinary(bin.op()) ->
                // Phase 3d (D83): first-class arithmetic in any operand position — comparison
                // side, function argument, nested inside another arithmetic expression; and the
                // substitution operator (runbook W1b SX), a STRING value in the same positions.
                isArith(bin.op()) ? arithmeticPlan(bin) : substitutionPlan(bin);
        case Expr.Call c ->
        {
            if (isCollectedProducer(c))
            {
                // DS-D2 (P0 census): admitted only where the consumer reads the value object
                // (admittedPlan); every other position would read its text
                throw new RuleDefinitionException(collectedPositionRefusal(c));
            }
            String conversion = conversionOf(c);
            if (conversion != null)
            {
                // R10: a conversion is a VALUE, not an erasable marker.
                ValuePlan inner = operandPlan(c.args().get(0), namePosition);
                if ("num".equals(conversion))
                {
                    // num(X) compiles to a per-cell parse publishing DOUBLE
                    // (Primitives.numConversion) — the type the Phase 3 gate interrogates.
                    // ⭐ runbook W2 E5 (PLAN-elementwise-list-functions §7.6, R2 premise 2): this
                    // arm, not the registry's valueCallPlan, compiles num — so the element-wise
                    // lift is applied HERE: an operand that is not statically scalar (a $ value, a
                    // list literal, values(…), a list-valued call) goes through the descriptor's
                    // LIFTED function, which parses each element of a list; a statically scalar
                    // one keeps the direct parse (the hot path pays nothing). Before, num($n) over
                    // ["1", "2"] parsed the list's rendering: missing on every row.
                    EvalFunction lifted = isStaticallyScalar(c.args().get(0)) ? null
                            : liftedConversion(c.name());
                    yield run ->
                    {
                        Vector v = inner.eval(run);
                        return lifted == null ? Primitives.numConversion(v, run.rowCount())
                                : (Vector) lifted.apply(run, List.of(v));
                    };
                }
                // date(X) / time(X) (phase 3b, SPEC §1.2/§5.1): the conversion is INTERPRETIVE —
                // a temporal value's runtime carrier is its ISO-8601 string, verbatim (D25's UTC
                // normalisation is applied by every consumer: the operators' cores, the hull
                // bounds). The plan is therefore the identity, which is what makes the retired
                // erased-tag spelling and this conversion verdict-identical by construction.
                // The type lives in the compiler's routing (family -> compileDate/compileTime)
                // and in the stage-A checker, never in the cells. The D55 date(NUM) bind gate is
                // OBSERVE-ONLY here (see observeIsoConversionRead for the measured E2 reasons).
                if (DURATION.equals(conversion))
                {
                    // duration(X) (runbook W1b DO): interpretive like date()/time() — the carrier
                    // is the ISO text verbatim; the D55 observe is a date's (a SAS numeric day
                    // count), not a duration's, so the plan is the plain identity
                    Expr operand = c.args().get(0);
                    if (operand instanceof Expr.Lit || (operand instanceof Expr.Ref ref
                            && ref.kind() == OperandKind.COLUMN))
                    {
                        yield inner; // one value per row by shape: nothing to guard
                    }
                    // T2 fold (review L2-L5a, coordinator O11): duration is NOT element-wise - a
                    // list whose type the load could not see is the rule's ERROR, never its text
                    // compared per row (which made != fire on every row)
                    yield run ->
                    {
                        Vector v = inner.eval(run);
                        if (ListArgument.holdsList(v, run.rowCount()))
                        {
                            throw new RuleDefinitionException(
                                    ListArgument.notElementwise(DURATION, "x"));
                        }
                        return v;
                    };
                }
                String context = conversion + "()";
                yield run ->
                {
                    Vector v = inner.eval(run);
                    return isoConversion(v, context);
                };
            }
            if (tagOf(c) != null)
            {
                yield operandPlan(untag(c), namePosition);
            }
            if (("earliest_possible".equals(c.name()) || "latest_possible".equals(c.name()))
                    && c.args().size() == 1 && c.kwargs().isEmpty()
                    && isDurationMarker(c.args().get(0)))
            {
                // the hull bounds over a duration(…) operand (PLAN-engine-gap-dur-order §5 Q6):
                // routed HERE by the argument's written marker — the registry function sees only
                // the ISO text and reads a date; nothing at run time may tell a duration from a
                // date by its content (Q3's doctrine). The bound is the hull's end as a point
                // duration (D6), so the outer marker reads it as the date precedent reads a date
                // bound.
                boolean high = "latest_possible".equals(c.name());
                Expr marked = c.args().get(0);
                ValuePlan inner = operandPlan(marked, namePosition);
                yield run ->
                {
                    Vector v = inner.eval(run);
                    return net.cumba.corej.core.expr.eval.spi.BuiltinFunctions.durationHullBound(
                            run.rowCount(), v, high, isDurationCarrier(marked, run.ctx()));
                };
            }
            if (net.cumba.corej.core.exec.JoinedRowFold.JOINED.equals(c.name()))
            {
                // PLAN-cg0218-transition-day-precision P4 / C2: joined(…) is a list<boolean> that
                // exists only as the argument of any / all / none, where compileJoinedQuantifier
                // fuses it into the fold; in any value position it is refused — semantically, so
                // CompilerDispatchDriftGateTest's value probe reads the refusal as dispatch (stage
                // A parks a loaded rule first).
                throw unsupported("joined(…) is legal only as the argument of any / all / none");
            }
            if (COLREF.equals(c.name()))
            {
                // PLAN-dynamic-column-functions §2.3 step 3: a compiler arm, because the plan must
                // close over its CALL SITE to read the site's absent-column kind (Q14 (b)).
                yield colrefPlan(c);
            }
            if (net.cumba.corej.core.exec.GroupSplice.VALUES_CALL.equals(c.name()))
            {
                // PLAN-elementwise-list-functions §3.2 (runbook W1a E1): a compiler arm, because
                // the written elements compile through operandPlan and a spliced member through
                // GroupSplice — neither is a registry argument vector.
                yield valuesPlan(c);
            }
            if (net.cumba.corej.core.exec.FindVars.NAME.equals(c.name()) && c.args().size() == 1
                    && c.kwargs().isEmpty())
            {
                // §2.4: whether the entry is a string LITERAL is a fact of the expression — a
                // /regex/ entry must be one — so it is decided here, not from the vector (a
                // constant-folded concat is a broadcast vector as well).
                Expr entry = c.args().get(0);
                boolean literal = entry instanceof Expr.Lit lit
                        && lit.kind() == Expr.LitKind.STRING;
                ValuePlan entryP = argumentPlan(entry);
                yield cachedValue(c, run ->
                {
                    Vector v = entryP.eval(run);
                    return net.cumba.corej.core.exec.FindVars.evaluate(run, v, literal);
                });
            }
            if (net.cumba.corej.core.exec.ReadValue.NAME.equals(c.name()))
            {
                yield compileReadValue(c);
            }
            if (net.cumba.corej.core.exec.GroupedAggregate.isFunction(c.name()))
            {
                // Runbook W5 (PLAN-grouped-aggregate-functions §2.2): max / max_date / min_date
                // are name-based grouped plans — GroupedAggregate.spec reads the call (the
                // reader's own message is the load error) and broadcasts the per-group cells.
                yield compileGroupedAggregate(c);
            }
            if (net.cumba.corej.core.exec.CodetableTerms.NAME.equals(c.name()))
            {
                // G-350: a compiler arm, because the plan reads the key column NAMES (one or a
                // list) — a registry argument vector would carry their cells only
                yield compileCodetableTerms(c);
            }
            if (net.cumba.corej.core.exec.RecordCount.NAME.equals(c.name()))
            {
                // Runbook W6 (PLAN-record-count-function §2.2): record_count on the same plan —
                // RecordCount.spec reads the call; the ungrouped count is a dataset-level
                // constant, the grouped one is broadcast per row.
                yield compileRecordCount(c);
            }
            if (net.cumba.corej.core.exec.Distinct.NAME.equals(c.name()))
            {
                // Runbook W7 (PLAN-distinct-function §2.2): distinct on the same plan —
                // Distinct.spec reads the call; the ungrouped value / tuple set is a
                // dataset-level constant, the grouped value sets are broadcast per row.
                yield compileDistinct(c);
            }
            if (net.cumba.corej.core.exec.Sequence.NAME.equals(c.name()))
            {
                // Runbook W1b RO (PLAN-engine-gap-row-ordinal R1): sequence on the same plan —
                // Sequence.spec reads the call; the ordered values per group broadcast per row,
                // or one dataset-level list.
                yield RealRowAggregates.value(c,
                        net.cumba.corej.core.exec.Sequence.spec(c)::evaluate);
            }
            MetadataAttribute metaAttr = MetadataAttribute.fromFunction(c.name());
            if (metaAttr != null)
            {
                yield metadataPlan(metaAttr, c);
            }
            if ("max_value_length".equals(c.name()) && c.args().size() <= 3)
            {
                yield compileMaxValueLength(c);
            }
            if (c.name().startsWith("vlm_") && c.args().size() <= 1)
            {
                yield compileVlmAccessor(c);
            }
            if (LIBRARY_CODE_PAIR_MATCHES.equals(c.name()) && c.args().size() <= 1)
            {
                yield compileLibraryCodePairMatches(c);
            }
            if (DEFINE_VARIABLE_DECODE_MATCHES.equals(c.name()) && c.args().size() <= 1)
            {
                yield compileDefineVariableDecodeMatches(c);
            }
            if (CODELIST_DECODE.equals(c.name()) && c.args().size() <= 1)
            {
                yield compileCodelistDecode(c);
            }
            if (DEFINE_VARIABLE_TERM_CODE.equals(c.name()) && c.args().size() <= 1)
            {
                yield compileDefineVariableTermCode(c);
            }
            if (net.cumba.corej.core.exec.ReferencedRecordCount.NAME.equals(c.name()))
            {
                // Runbook W1b VA (PLAN-engine-gap-value-addressed V1): the value-addressed
                // record count — its keys= spliced, its key_variable a per-row name or the
                // candidate templates
                yield compileReferencedRecordCount(c);
            }
            if (net.cumba.corej.core.exec.ReferencedKeyUniqueness.NAME.equals(c.name()))
            {
                // Runbook W1b VA (V4): the value-addressed key verdict on the same reading
                yield compileReferencedKeyUniqueness(c);
            }
            if (net.cumba.corej.core.exec.RowMax.NAME.equals(c.name()))
            {
                // PLAN-column-typed-function-absent-type A1: with no matching column, row_max
                // answers its call site's use-derived default — the plan closes over the CALL
                // (colref's shape), and the site's kind is read once per evaluation.
                ValuePlan plain = valueCallPlan(c);
                yield run -> net.cumba.corej.core.exec.RowMax.atSite(plain.eval(run), run, c);
            }
            if ("value".equals(c.name()) && c.args().isEmpty() && c.kwargs().isEmpty())
            {
                // PLAN-column-typed-function-absent-type A5 (fold): a cursor naming a column the
                // table lacks answers its call site's use-derived default — the plan closes over
                // the CALL (row_max's shape), the site's kind read once per evaluation.
                ValuePlan plain = valueCallPlan(c);
                yield run -> net.cumba.corej.core.exec.ColumnTypedAbsence
                        .cursorValueAtSite(plain.eval(run), run, c);
            }
            yield valueCallPlan(c);
        }
        default -> throw unsupported("unsupported operand " + e.getClass().getSimpleName());
        };
    }


    /**
     * The registered function of the conversion {@code name} — its element-wise lift when the
     * descriptor is flagged (runbook W2 E5), else the scalar implementation; {@code null} when the
     * name has no implementation (the conversion arm then keeps its direct evaluation).
     */
    private static @Nullable EvalFunction liftedConversion(String name)
    {
        FunctionDescriptor d = FunctionRegistry.descriptor(name);
        return d == null ? null : d.fn();
    }


    /**
     * The {@code date(x)} / {@code time(x)} conversion's one evaluation (SPEC §1.2/§5.1): the
     * INTERPRETIVE identity — the temporal value's carrier is its ISO-8601 text, verbatim — plus
     * the observe-only D55 read classification. Shared by the compiler's conversion arm and the
     * registered descriptors ({@code PLAN-dynamic-column-functions} §2.1, owner Q10), so the two
     * cannot drift.
     *
     * @param v
     *            the operand
     * @param context
     *            {@code "date()"} or {@code "time()"}, for the observation
     * @return {@code v} itself
     */
    public static Vector isoConversion(Vector v, String context)
    {
        ColumnTypeGate.observeIsoConversionRead(v, context);
        return v;
    }

    /** The dynamic column read's name ({@link #colrefPlan}). */
    private static final String COLREF = "colref";

    /**
     * ⭐ {@code colref(x)} — the dynamic column read ({@code PLAN-dynamic-column-functions} §2.3):
     * per row, the column {@code x} names, resolved by {@link DynamicColumnRead} exactly as the
     * authored name resolves (a bare name on the evaluation table, {@code DS.X} the merged column
     * of the rule's merged evaluation table), its cell typed, a list of names dereferenced
     * element-wise (§2.7, Q4).
     *
     * <p>
     * ⛔⛔ <b>The site's absent-column kind is read per EVALUATION, never at compile time and never
     * per row.</b> A compiled plan is memoised by structural {@code Expr} across rules
     * ({@code NativeExprEvaluator.CACHE}), so a boolean bound here would carry one rule's
     * expectation into another; a per-row lookup would hash the call expression once per row. The
     * plan therefore closes over the call and asks the run's context once:
     * {@code ctx.getNumericExpectedDynamicSites().contains(call)} (Q14 (b), step 3).
     * </p>
     */
    private static ValuePlan colrefPlan(Expr.Call c)
    {
        if (c.args().size() != 1 || !c.kwargs().isEmpty())
        {
            throw unsupported("colref takes exactly one argument: a column name or a list of"
                    + " column names");
        }
        rejectLiteralMatchFlag(c.args().get(0));
        ValuePlan names = argumentPlan(c.args().get(0));
        // Only a name WRITTEN in the rule (a string or a list literal) can be a D77b specialiser
        // defect when it spells `--`; a data-derived one names no column (review round 1, M1).
        boolean literal = c.args().get(0) instanceof Expr.Lit;
        return run ->
        {
            Vector first = names.eval(run);
            boolean numericDefault = run.ctx().getNumericExpectedDynamicSites().contains(c);
            return DynamicColumnRead.vector(run, first, numericDefault, literal);
        };
    }


    /**
     * ⭐ {@code values([X, Y])} — the per-row list of the named columns' cells
     * ({@code PLAN-elementwise-list-functions} §3.2 / §3.7, owner Q14; runbook W1a E1), the fast
     * form (Q10): K column-wide element vectors held in a {@link ListVector}, a row's list
     * materialised only for a consumer that asks.
     *
     * <p>
     * The one argument is a list of column NAMES, judged member by member as the splicing readers
     * judge theirs ({@code uniqueSetMembers}, {@code RecordCount.spec}): a written column reference
     * — bare, {@code --}, qualified {@code DS.X} (D5) — compiles through {@link #operandPlan} in
     * name position, so {@code --} resolution, the absent-column materialisation ({@code ""} for a
     * character position, {@code MIS} where the rule expects a number — D34 #3/#4, D43) and the
     * join read are the operand's own, not a copy; a {@code $} reference or a computed expression
     * of names ({@link net.cumba.corej.core.exec.GroupSplice#spliced}) is spliced at evaluation
     * through the ONE {@code GroupSplice}, each spliced name then read exactly as the authored name
     * is ({@link #valueRefPlan}) — {@code values($keys)} reads as {@code values([$keys])} (C5). The
     * LEVEL of a spliced member is judged at load (stage A's G3 arm, the loader's seam pass through
     * {@code GroupSplice.spliceSlot}), so a per-row member never reads row 0 here. Anything else —
     * a string literal (a quoted name is a string, never a column), a nested list, a bare column
     * that is not a list — is a load error naming the parameter type: stage A's
     * {@code PARAMETER_TYPE} where it walks, and a {@link RuleDefinitionException} here on every
     * path — never {@code unsupported}, which would only degrade the rule to its run-time ERROR.
     * </p>
     *
     * <p>
     * An element that does not exist (a name that is neither a column nor a foldable absent one) is
     * the rule's error naming it ({@code NV11}); a spliced list that holds no names is
     * {@code GroupSplice}'s rule ERROR (D2).
     * </p>
     */
    private static ValuePlan valuesPlan(Expr.Call c)
    {
        String fn = c.name();
        if (c.args().size() != 1 || !c.kwargs().isEmpty())
        {
            throw new RuleDefinitionException(fn
                    + " takes exactly one argument: a list of column names — " + fn + "([X, Y])");
        }
        Expr operand = c.args().get(0);
        List<Expr> items;
        if (operand instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST
                && lit.value() instanceof List<?> written)
        {
            items = written.stream().filter(Expr.class::isInstance).map(Expr.class::cast).toList();
        }
        else if (!(operand instanceof Expr.Lit)
                && net.cumba.corej.core.exec.GroupSplice.spliced(operand) != null)
        {
            // C5: the bare spliced operand is the one-member list
            items = List.of(operand);
        }
        else
        {
            throw new RuleDefinitionException(
                    "argument '" + net.cumba.corej.core.exec.GroupSplice.VALUES_PARAMETER + "' of '"
                            + fn + "' takes list<column-reference>, not " + describe(operand)
                            + " — write the columns as a list: " + fn + "([X, Y])");
        }
        if (items.isEmpty())
        {
            throw new RuleDefinitionException(fn + "([]) names no columns");
        }
        List<net.cumba.corej.core.exec.GroupSplice.Member> members = new ArrayList<>(items.size());
        List<@Nullable ValuePlan> written = new ArrayList<>(items.size());
        for (Expr item : items)
        {
            net.cumba.corej.core.exec.GroupSplice.Member spliced = item instanceof Expr.Lit ? null
                    : net.cumba.corej.core.exec.GroupSplice.spliced(item);
            if (spliced != null)
            {
                members.add(spliced);
                written.add(null);
                continue;
            }
            if (!(item instanceof Expr.Ref ref)
                    || !(ref.kind() == OperandKind.COLUMN || ref.kind() == OperandKind.DOTTED_REF
                            || (ref.kind() == OperandKind.WILDCARD_COLUMN
                                    && isDomainPrefixWildcard(ref.name()))))
            {
                throw new RuleDefinitionException("argument '"
                        + net.cumba.corej.core.exec.GroupSplice.VALUES_PARAMETER + "' of '" + fn
                        + "' takes list<column-reference>, not " + describe(item)
                        + " at a member — a quoted name is a string, never a column; write the"
                        + " columns bare: " + fn + "([X, Y])");
            }
            members.add(new net.cumba.corej.core.exec.GroupSplice.Name(ref.name()));
            written.add(operandPlan(item, true));
        }
        return run ->
        {
            List<Vector> elements = new ArrayList<>(members.size());
            for (int i = 0; i < members.size(); i++)
            {
                ValuePlan plan = written.get(i);
                if (plan != null)
                {
                    Vector v = plan.eval(run);
                    elements.add(v);
                    continue;
                }
                // a spliced member: its names, each read as the authored name is read
                List<String> names = net.cumba.corej.core.exec.GroupSplice.splice(fn, "member",
                        List.of(members.get(i)), run.ctx(), false, "a member of " + fn
                                + " is a column of the dataset under evaluation, written bare");
                for (String name : names)
                {
                    Vector v = valueRefPlan(name).eval(run);
                    elements.add(v);
                }
            }
            return new ListVector(run.rowCount(), elements);
        };
    }


    /**
     * Review round 2 (engine 3): a WRITTEN {@code colref("DS._matched_")} — a string literal, or a
     * member of a list literal — is refused when the plan is compiled, exactly as the authored
     * {@code DS._matched_} used as a value is ({@code dottedVector}): the join-match flag is a
     * boolean condition (spec §3.3, D88b), never a value. A data-derived name spelling it is data,
     * not a rule defect, and takes the absent default ({@link DynamicColumnRead}).
     */
    private static void rejectLiteralMatchFlag(Expr arg)
    {
        List<Expr> written = arg instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST
                && lit.value() instanceof List<?> items
                        ? items.stream().filter(Expr.class::isInstance).map(Expr.class::cast)
                                .toList()
                        : List.of(arg);
        for (Expr e : written)
        {
            if (e instanceof Expr.Lit name && name.kind() == Expr.LitKind.STRING)
            {
                String text = String.valueOf(name.value());
                int dot = text.indexOf('.');
                if (dot > 0
                        && DynamicColumnRead.MATCHED_FLAG.equalsIgnoreCase(text.substring(dot + 1)))
                {
                    throw new RuleDefinitionException(text + " is a boolean condition, not a value"
                            + " — write it bare (e.g. `not " + text + "`), never through colref");
                }
            }
        }
    }


    /**
     * Whether {@code name} is a {@code --}-prefix domain wildcard (e.g. {@code --SEQ}) the native
     * backend resolves at eval time — as opposed to a {@code *}/{@code **}/ADaM enumeration
     * wildcard or a dot-qualified {@code D.**X} form, which it declines.
     */
    private static boolean isDomainPrefixWildcard(String name)
    {
        return name.startsWith("--") && name.indexOf('.') < 0;
    }


    /**
     * Whether {@code name} is a dot-qualified reference whose dataset half carries the {@code --}
     * domain wildcard ({@code SUPP--.QVAL}, {@code SUPP--.--QVAL}) and whose column half is a plain
     * name or a {@code --}-prefix wildcard — the shape the bind-time specialiser rewrites on both
     * halves ({@code CheckConditionTransformer.resolveTextWildcard}: {@code SUPPAE.QVAL} on
     * {@code AE}, {@code SQAPMH.QVAL} on {@code APMH}), so the support probe admits it like
     * {@code --SEQ} ({@code PLAN-split-supp-resolution} review M1: it used to fall to "wildcard /
     * prefix operand … not native-supported", so a Check could not read a {@code SUPP--} join). A
     * column half carrying {@code *}, {@code **} or {@code ${…}} stays declined.
     */
    private static boolean isDottedDomainPrefixReference(String name)
    {
        int dot = name.indexOf('.');
        if (dot <= 0 || dot == name.length() - 1)
        {
            return false;
        }
        String dataset = name.substring(0, dot);
        String column = name.substring(dot + 1);
        return dataset.contains("--") && column.indexOf('*') < 0 && !column.contains("${")
                && column.indexOf('.') < 0;
    }


    /**
     * Parses a {@code ${...}} operand at compile time, returning the {@link OperandSubstitutor}
     * parsed form, or {@code null} when the name carries no placeholder or fails to parse. A parse
     * failure (malformed placeholder, illegal format spec) returns {@code null}; what that means is
     * the caller's: {@link #operandPlan} rejects the operand as unsupported rather than compiling
     * an invalid one, while {@link #wildcardOperand} falls through to the other membership-set
     * paths.
     */
    private static OperandSubstitutor.@Nullable ParsedOperand parseScalarSubstitution(String name)
    {
        if (!OperandSubstitutor.hasPlaceholder(name))
        {
            return null;
        }
        try
        {
            return OperandSubstitutor.parse(name);
        }
        catch (OperandSubstitutor.OperandParseException _)
        {
            return null;
        }
    }


    /**
     * A per-row plan for a {@code ${VAR[:fmt]}} scalar operand-substitution. The concrete column
     * name is rebuilt from the row's driver cells via
     * {@link OperandSubstitutor#substituteScalar(OperandSubstitutor.Scalar, EvaluationContext, long)}
     * and the named column's value read — exactly the legacy semantics.
     *
     * <p>
     * ⛔ The two positions were DIVERGENT until 2026-09-21 and are now IDENTICAL (the uniformity
     * ruling):
     * </p>
     * <ul>
     * <li><b>Value position</b> (Scalar) → {@code resolveColumnValue}: the resolved name is read as
     * dotted-join / primary-table string / formerly first-non-null across unqualified joins -- that
     * arm is deleted / {@code null}. There is no {@code resolveVariable} probe and no literal
     * fallback (matching {@code resolveColumnValue}).</li>
     * <li><b>Name position</b>: the resolved name is read as dotted-join / primary-table cell /
     * {@code null} — with <em>no</em> unqualified-join fallback.</li>
     * </ul>
     *
     * <p>
     * <b>Fix #269 / EC-84 — an unresolvable substitution is "no value", in BOTH positions.</b> A
     * driver the row cannot resolve (column absent from the dataset, or the row's driver cell
     * missing / rejected by the format spec) leaves the operand with no concrete column to name, so
     * the row resolves to a computed missing — it names NO column, so there is no declared type to
     * derive a constant from (contrast an ABSENT target column one frame below, which does fold to
     * its D76 default now that PLAN-null-free-value-channel's Class A is applied here). The value
     * position used to let {@link OperandSubstitutor.SubstitutionException} propagate; because
     * {@code Primitives.scan} resolves the right-hand operand for <em>every</em> row rather than
     * only the rows still in the enclosing {@code all}'s candidate mask, a single blank driver cell
     * aborted the whole run — no {@code not empty(DRIVER)} conjunct could shield it. Per-row "no
     * value" (never a rule-level ERROR, never a skip) is the ruled disposition; whether the row
     * then reports is left, as always, to the rule's own guards.
     * </p>
     */
    private static ValuePlan substitutedScalarPlan(OperandSubstitutor.Scalar scalar)
    {
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            int rc = run.rowCount();
            // Shape 4 (PLAN-joined-column-typing): the CELLS carry the joined column's real type,
            // so a substituted dotted operand (ADSL.AP${APERIOD:%02d}SDT and friends -- 58 Check
            // tokens, re-measured 2026-09-30, ADaM numeric dates among them) stops having its
            // noise folded on its way through getValueAsString().
            //
            // ⚠ The DECLARED type stays STRING on purpose. This operand resolves its column name
            // PER ROW, so different rows can resolve to different columns with different types and
            // no single declared type is correct. STRING is the honest "not statically known", and
            // it keeps this shape outside the J7 gate -- which is right, because a ${...}
            // substitution is not an authored column name.
            return ComputedVector.typed(rc, DataValueType.STRING,
                    row -> substitutedScalarCell(scalar, ctx, row));
        };
    }


    /**
     * Resolves a {@code ${…}}-substituted scalar operand to a <b>typed</b> cell.
     *
     * <p>
     * A dotted target reads through {@link JoinLookup#lookupValue} so the cell keeps its own type;
     * a primary column hands back its cell for a numeric declared type, consulting
     * {@link ScalarSemantics#resolvedString} first so the blank contract is taken from there rather
     * than re-derived; and an unqualified name absent from the primary folds to its D76 default
     * under {@code valueRefPlan}'s eligibility verbatim, or, when a join carries the name, resolves
     * in value position through {@code firstJoinedCell} (removed 2026-09-21).
     * </p>
     *
     * <p>
     * ⭐ <b>Every arm answers a value, and which non-value it owes is classified per arm</b>
     * ({@link ScalarSemantics#computedMissing()} carries the three-way rule): a present column's
     * missing cell hands <em>that cell</em> through, identity and all; an absent column hands back
     * its rule-expected default; only a substitution that names no column at all is a genuinely
     * computed {@code MIS}.
     * </p>
     */
    private static IDataValue substitutedScalarCell(OperandSubstitutor.Scalar scalar,
            EvaluationContext ctx, long row)
    {
        String name;
        try
        {
            name = OperandSubstitutor.substituteScalar(scalar, ctx, row);
        }
        catch (OperandSubstitutor.SubstitutionException _)
        {
            // Fix #269 / EC-84: an unresolvable substitution names NO column, so there is no
            // declared type to derive a constant from and no cell to be missing — the one case
            // here that is a genuinely COMPUTED non-result, and therefore MIS
            // (ScalarSemantics.computedMissing, D36 #8). Returned explicitly: the null this used
            // to be was never a value.
            return ScalarSemantics.computedMissing();
        }
        int dot = name.indexOf('.');
        if (dot > 0)
        {
            JoinLookup lookup = ctx.joins().get(name.substring(0, dot));
            // ⭐⭐ No such joined dataset is D72a-1's third not-supplied case, and the value is
            // the DOTTED OPERAND'S OWN rule-expected default — see dottedNotSuppliedDefault,
            // which the authored form (dottedVector) reads from the same set. The computed MIS
            // this used to answer UNCONDITIONALLY was the pre-typed-information state: it is
            // right for `${…}DS.AGE > 30` and wrong for a character read, where an absent
            // first-class variable is a present "" (D34 #3).
            // ⛔⛔ The expectation is keyed on the FULL DOTTED name (`DM.AGE`), never the bare
            // column part: that is what TypeExpectations records for a DOTTED_REF, so passing
            // `name.substring(dot + 1)` here would make §9c's dotted-parity fix silently INERT.
            return lookup == null ? dottedNotSuppliedDefault(ctx, name)
                    : lookup.lookupValue(ctx.getTable(), row, name.substring(dot + 1),
                            ctx.getNumericExpectedColumns().contains(name));
        }
        DataTableMeta meta = ctx.getTable().getMetaData();
        int colIdx = meta.getColumnIndex(name);
        if (colIdx >= 0)
        {
            // A PRIMARY column: keep resolvedString's blank contract verbatim rather than
            // re-deriving it here. ⭐ CORRECTED (owner ruling, 2026-09-18): the parenthetical used
            // to read "a blank character cell reads '', a blank numeric cell null". The contract is
            // type-INDEPENDENT — any MISSING cell reads null, char included; only a stored "" reads
            // "".
            String text = ScalarSemantics.resolvedString(ctx.getTable(), colIdx, row);
            if (text == null)
            {
                // ⭐ D11/D12/D85c — the column IS PRESENT and this cell is MISSING, so the
                // value is THAT CELL, handed through identity and all. Minting a fresh MIS here
                // DESTROYED a supplied identity, so `${VAR} == .A` answered false for a cell that
                // IS `.A`; that was the Class-B identity collapse of
                // PLAN-null-free-value-channel and this line is its whole fix.
                //
                // ⚠ The read is type-INDEPENDENT on purpose: resolvedString answers null for
                // ANY missing cell, char included (owner ruling, 2026-09-18), and the cell below
                // carries whichever MissingValue the format actually stored — never a re-minted
                // generic one. Pinned by SubstitutedScalarValueChannelTest.
                return ctx.getTable().getColumn(colIdx).getDataValue(row);
            }
            DataValueType t = meta.getColumn(colIdx).getType();
            return t == DataValueType.LONG || t == DataValueType.DOUBLE
                    ? ctx.getTable().getColumn(colIdx).getDataValue(row)
                    : DataValues.of(text);
        }
        // ⭐ D76 / D96a / D131a — reaching here the column is ABSENT from the primary table, and
        // an absent column is a CONSTANT-VALUE column whose value is known up front for every row
        // (owner, 2026-09-18) — TYPE-DEPENDENT: character ⇒ "" (a present empty string, D34 #3),
        // numeric ⇒ MissingValue.MIS (D34 #4). An absent column has no declared type of its own,
        // so D76 reads the expectation off the RULE (ctx.getNumericExpectedColumns()).
        //
        // ⛔ The eligibility below is valueRefPlan's VERBATIM, and that is the
        // point: the `${…}` form of an operand must not hold a different idea of "an absent
        // column" from the authored form. Same predicate
        // (BroadcastFold.isFoldableColumnReference), same schema probe
        // ⛔ CORRECTED 2026-09-21. This paragraph used to name
        // `BroadcastFold.anyJoinedDatasetHasColumn`
        // and `firstJoinedCell` as the live mechanism and called the `foldAbsentColumn` gate in
        // NAME
        // position "load-bearing", carving `empty`/`is_missing` out of the fold. All three symbols
        // are
        // DELETED and the carve-out was withdrawn by the owner ("include it, agree"), so the gate
        // is
        // gone: `empty(X)` on a bare name the primary lacks takes the absent-column contract like
        // every
        // other position. What remains shared is the predicate (isFoldableColumnReference), the
        // test
        // hook (absentFoldEnabled) and ctx.noteAbsentColumnFold.
        //
        // ⚠ This MOVES VERDICTS for an absent CHARACTER column: `X == ""` flips false → true, and
        // phase 6c's D34 #5 order arm sorts MIS below every value while "" is ordered normally, so
        // any ordering or ranking over such an operand changes too. Intended (owner, 2026-09-18);
        // the numeric arm is unchanged, MIS being the constant it already produced.
        // ⭐⭐ UVC unqualified + the UNIFORMITY ruling (owner, 2026-09-21): a variable reference is
        // handled the same way everywhere, independent of location or surrounding framing. ⇒ BOTH
        // the `(!namePosition || foldAbsentColumn)` gate and the `!anyJoinedDatasetHasColumn` probe
        // are gone, so this predicate is now literally identical to valueRefPlan's (the one
        // reference plan since NV11) -- which is what the paragraph above always said it had to be.
        if (absentFoldEnabled && BroadcastFold.isFoldableColumnReference(name))
        {
            ctx.noteAbsentColumnFold(name);
            return ctx.getNumericExpectedColumns().contains(name)
                    ? ScalarSemantics.computedMissing()
                    : DataValueSupport.defaultForType(DataValueType.STRING);
        }
        // ⚠ This used to be `namePosition ? computedMissing() : firstJoinedCell(...)`.
        // firstJoinedCell answered computedMissing() when no join carried the name, so this IS that
        // method's no-join behaviour, now given in both positions alike.
        return ScalarSemantics.computedMissing();
    }


    /**
     * The value a <b>dotted</b> operand owes when its dataset is <b>not supplied</b> — D72a-1's
     * third not-supplied case, read off the rule's own expectation for the operand's FULL name.
     *
     * <p>
     * ⛔⛔ <b>This answers ONE cause, not the branch it sits on.</b> {@code lookup == null} is a
     * conflation, and only the <em>legitimate</em> cause reaches here as a value question: a
     * <b>DECLARED</b> join whose dataset is simply absent from the run — the study does not contain
     * it, a filtered join left nothing, a sided-key dataset is unavailable. A correctly authored
     * dotted expression meeting a study that lacks the dataset is an <b>absence</b>, and §9c's
     * dotted-parity invariant says an absence takes the type default, exactly as an absent primary
     * column does. That is this method.
     * </p>
     *
     * <p>
     * ⭐ The <b>authoring</b> cause — a qualifier naming no {@code Match_Datasets} entry at all — is
     * <b>no longer this method's business</b>: it is rejected at load by
     * {@link net.cumba.corej.core.expr.typed.StageAErrorKind#DOTTED_REF_UNDECLARED}, the value-read
     * sibling of the {@code _matched_} flag's dangling-qualifier check. Before that guard existed,
     * an author who wrote {@code DM.AGE > 30} and forgot {@code Match_Datasets: DM} got a silently
     * all-default column and a <b>PASS</b> — the default below was <em>masking</em> the error
     * rather than answering a question. ⛔ So do not read this method as sanctioning an undeclared
     * qualifier; a rule that reaches it has declared its join.
     * </p>
     *
     * <p>
     * ⭐⭐ <b>Owner ruling, 2026-09-18:</b> <i>"my expectation stays that a dotted variable should
     * behave like a first-class variable, so if the variable is absent and the expression expects a
     * numeric variable, then use {@code MissingValue.MIS} as default value."</i> That is
     * {@code D72} — <i>"a merged column behaves in EVERY respect like a primary column"</i> —
     * applied to the dotted form, so this is byte-for-byte the rule {@link #valueRefPlan} already
     * applies to a BARE absent column, with the dotted name as the key: numeric-expected ⇒
     * {@link MissingValue#MIS} (D34 #4), otherwise ⇒ {@code ""}, a present empty string (D34 #3,
     * "otherwise char" absorbing character-expected, ISO-text and no-expectation alike, D76a).
     * </p>
     *
     * <p>
     * ⚠ <b>This is not the D96a absent-vs-blank regression returning.</b> D96a was a CHARACTER
     * problem: a {@code MissingValue.MIS} sorts below every value under phase 6c's {@code D34 #5}
     * order arm, which is wrong for a char read and <em>right</em> for a numeric one. The
     * unconditional {@code ""} it installed was a safe fix made with <b>no type information</b>;
     * {@code PLAN-null-free-value-channel} phase 4 supplies the information, and this method is the
     * precise version of the same fix. ⛔ The char arm is unchanged, which is what keeps D96a
     * closed.
     * </p>
     *
     * <p>
     * ⚠ An expectation is recorded only for an operand the STATIC walk could see as a dotted
     * reference. A {@code ${…}}-templated dotted name resolves per row
     * ({@code ADSL.AP${APERIOD:%02d}SDT}), so no such name is in the set and the "otherwise" branch
     * applies — the honest answer for an operand whose identity is not statically known, and the
     * same "otherwise" a first-class variable with no expectation gets.
     * </p>
     *
     * <p>
     * ⭐ <b>The sibling not-supplied arm now applies the SAME rule, by a different channel</b> —
     * {@code MergedViewLookup.lookupValue} (and, until W5 / W6 of
     * {@code PLAN-merged-evaluation-table}, the retired key-join and expanded lookups) reads the
     * expectation through
     * {@link JoinLookup#lookupValue(net.cumba.datatable.IDataTable, long, String, boolean)}, whose
     * {@code numericExpected} flag carries the one fact that seam previously could not see (it
     * landed as a four-argument overload beside a three-argument form; the three-argument form is
     * retired, U14 of {@code PLAN-retire-dead-multi-match-lookup}, so it is now the only one). So
     * an absent JOINED column takes its rule-expected default exactly as this method's absent
     * DOTTED name does — which is the dotted-parity invariant (§9c) holding across both access
     * forms rather than in one of them.
     * </p>
     *
     * <p>
     * ⛔⛔ <b>CORRECTED 2026-09-18. This paragraph used to say the opposite</b> — that those arms
     * "deliberately do NOT route here" and "answer an unconditional {@code ""}", because they are
     * handed {@code (table, row, columnName)} and no {@link EvaluationContext}, so the expectation
     * was "unreachable there without a new channel". Every clause of that became FALSE when the
     * four-argument overload landed, and a reader auditing joined-absent behaviour from this
     * javadoc would have concluded the arms still answer {@code ""} — and "restored consistency" by
     * reverting the three of them to match a comment that was simply stale. ⚠ Recorded rather than
     * silently deleted because it is the recurring failure shape: the change updated the plan's
     * execution log and left the SPEC — here, source — saying the superseded thing.
     * {@code JoinLookup.lookupValue}'s own javadoc was correct at the same commit, so the two files
     * contradicted each other at HEAD.
     * </p>
     *
     * <p>
     * ⚡ What did NOT change: the expectation is still not threaded as an {@link EvaluationContext}
     * — that would hand every implementation and every test double the whole evaluation state, the
     * central-choke-point shape the owner's standing preference rules out. One boolean is the whole
     * of what each implementation needs, and the reason is on the overload.
     * </p>
     */
    private static IDataValue dottedNotSuppliedDefault(EvaluationContext ctx, String dottedName)
    {
        return dottedNotSuppliedDefault(ctx.getNumericExpectedColumns().contains(dottedName));
    }


    /**
     * {@link #dottedNotSuppliedDefault(EvaluationContext, String)} with the expectation already
     * decided — the overload {@link DynamicColumnRead} uses ({@code PLAN-dynamic-column-functions}
     * §2.3 step 4), whose default is {@code numericDefault || contains(resolvedName)}: a dynamic
     * name's call site carries a kind the resolved name alone cannot. One boolean, never the
     * context, for the reason in the javadoc above.
     *
     * @param numericExpected
     *            whether the operand is numeric-expected
     * @return {@link MissingValue#MIS} when numeric-expected, else the present {@code ""}
     */
    static IDataValue dottedNotSuppliedDefault(boolean numericExpected)
    {
        return numericExpected ? ScalarSemantics.computedMissing()
                : DataValueSupport.defaultForType(DataValueType.STRING);
    }


    /**
     * <b>D77b — the engine ASSERTS concreteness here instead of resolving.</b> Until D77 this
     * method substituted a {@code --}-prefix wildcard in a NAME position against the context's
     * variable wildcard prefix (EC-36 / Python's {@code wildcard_replacement}). That substitution
     * now happens once, at bind time, in {@code RuleSpecialiser} — under the very same policy — so
     * a {@code --} name reaching the evaluator means a rule bypassed the specialisation stage (or
     * the stage has a coverage gap). Resolving it silently here is exactly how the D77f divergence
     * survived; erroring loudly is the contract (D35's error-vs-missing line).
     *
     * <p>
     * A non-wildcard name passes through unchanged, so every call site stays a cheap identity for
     * concrete rules.
     * </p>
     */
    static String resolveDomainPrefix(String name, EvaluationContext ctx)
    {
        return resolveDomainPrefixForName(name, ctx);
    }


    /**
     * {@link #resolveDomainPrefix} for a name read outside this package — {@code find_vars}'
     * unqualified entry ({@code exec.FindVars}), so every surface that meets a name at evaluation
     * asserts D77b with one message.
     *
     * @param name
     *            the name
     * @param ctx
     *            the evaluation context (its rule id names the rule in the error)
     * @return {@code name}, unchanged — a {@code --} name throws
     */
    public static String resolveDomainPrefixForName(String name, EvaluationContext ctx)
    {
        if (!isDomainPrefixWildcard(name) && !isDottedDomainPrefixReference(name))
        {
            return name; // a dotted `SUPP--.X` the specialiser did not rewrite throws too
        }
        throw new ExpressionException(
                "[" + (ctx.getRuleId() != null ? ctx.getRuleId() : "?") + "] unresolved '--' name '"
                        + name + "' reached the evaluator — the bind-time specialisation stage"
                        + " (RuleSpecialiser) must resolve every domain-prefix wildcard (D77b)");
    }

    /**
     * ⭐ {@code NV11} (owner, 2026-11-02): <i>an operand that does not exist is a LOAD ERROR, never
     * an answer that depends on its position.</i> The built-in words an evaluation context SUPPLIES
     * as a variable — the current-variable anchor {@code variable_name} (the per-variable and
     * cursor contexts of {@code RuleRunner}) and the R11 carry-over operands (its
     * {@code CARRY_OVER_OPERANDS}, published per variable of a metadata check). Every other
     * registered built-in has no evaluation reader at all — a retired metadata alias or bare
     * operand (refused on the authored tree by the loader's seam pass), the non-executable
     * {@code dataset_metadata} — so a plan reading one is refused when it is BUILT
     * ({@link #refuseUnsuppliedBuiltin}), which through the loader is the rule's load error. The
     * parser admits a lowercase-led word only as a registered built-in ({@code OperandClassifier}:
     * column names are upper-case led), so this set decides class (ii) statically wherever it can
     * be decided.
     */
    public static final Set<String> CONTEXT_SUPPLIED_BUILTINS = Set.of("variable_name",
            "library_variable_label_values", "library_variable_published_label_values",
            "library_variable_data_type_values");

    /** The {@link #noOperand} reason of a {@code $}-name that is no key of the context. */
    private static final String DOLLAR_NOT_DEFINED = "no binding of the rule defines it in this evaluation";

    /**
     * {@code NV11} class (ii), decided statically: a registered built-in no evaluation context
     * supplies ({@link #CONTEXT_SUPPLIED_BUILTINS}) can never resolve, so its plan is refused when
     * built — the compile of a Check, a Precondition or a binding is the loader's, so the refusal
     * is the rule's load error.
     */
    private static void refuseUnsuppliedBuiltin(String rawName)
    {
        if (net.cumba.corej.core.expr.BuiltinRegistry.isBuiltin(rawName)
                && !CONTEXT_SUPPLIED_BUILTINS.contains(rawName))
        {
            throw noOperand(rawName,
                    "it is a built-in word no evaluation context supplies — no column, qualifier or"
                            + " variable can answer it");
        }
    }


    /**
     * The {@link #noOperand} reason of a word that resolved to nothing in this evaluation: a
     * built-in only a per-variable context supplies, read where none does, or a column word that is
     * not a foldable column reference (a mixed-case word — {@code getColumnIndex} matches
     * case-insensitively, so it may be a column of another dataset; undecidable statically).
     */
    private static String unresolvedWordReason(String name)
    {
        return CONTEXT_SUPPLIED_BUILTINS.contains(name)
                ? "only a per-variable evaluation supplies it, and this one does not"
                : "no column, SUPP qualifier or variable of this evaluation matches it, and it is"
                        + " not an upper-case column name that could be absent";
    }


    /**
     * {@code NV11} item 4: the rule's ERROR for an operand that does not exist in this evaluation,
     * naming it — never silent and never dependent on its position. A
     * {@link RuleDefinitionException} at compile time is the loader's load error; at run time
     * {@code LibraryValidator} reports the (rule, dataset) {@code ERROR} with its message, as for
     * every other definitional error found while evaluating ({@link #boolListRefused}).
     */
    static RuleDefinitionException noOperand(String name, String reason)
    {
        return new RuleDefinitionException("the operand " + name + " does not exist: " + reason
                + " (an operand that does not exist is the rule's error, never an answer —"
                + " NV11)");
    }


    /**
     * The hand-over of {@code name} read straight off the context — the membership sources, a
     * {@code required=} operand, a distinct source, a set operand. ⭐ {@code NV11} class (i): a
     * {@code $}-name that is no key of the context is the rule's error naming it (a key with no
     * value hands over {@code null}, the missing value its reader folds); it read as an empty set
     * before, so {@code X not in $absent} fired on every row while {@code X in $absent} fired on
     * none.
     */
    static @Nullable Object definedVariable(EvaluationContext ctx, String name)
    {
        if (name.startsWith("$") && !ctx.getVariables().containsKey(name))
        {
            throw noOperand(name, DOLLAR_NOT_DEFINED);
        }
        return ctx.resolveVariable(name);
    }


    /**
     * A memo slot read back as the vector a value plan stored. The memos store nothing for a
     * {@code null} result, and a value plan never answers one ({@code NV11}), so the slot always
     * holds the vector.
     */
    private static Vector memoVector(@Nullable Object stored)
    {
        if (stored instanceof Vector vector)
        {
            return vector;
        }
        throw new IllegalStateException(
                "a value plan never answers no vector (NV11), the memo held " + stored);
    }


    /**
     * {@code PLAN-elementwise-boolean-predicates} Q3 at run time (runbook W4 EB4 residue): a
     * {@code $} binding read as an operand — compared, a function argument, a membership operand
     * (the comparison reads its left side in name position, so both positions) — that answers a
     * {@link BoolListVector} (an element-wise predicate over a list stage A could not type,
     * {@code $b: is_valid_date($u)}) is the rule's ERROR with stage A's
     * {@link BoolListVector#bindingHint}: the comparison would read the diagnostic list form and
     * answer silently. A quantifier reads the binding through its own arm ({@link #valueRefPlan}
     * directly), and so does an alias binding ({@code $c: $b}, {@link #compileBinding} — the guard
     * then judges {@code $c} where it is read), so only the refused readers meet this guard.
     */
    private static ValuePlan boolListRefused(ValuePlan plan, String binding)
    {
        return run ->
        {
            Vector v = plan.eval(run);
            if (v instanceof BoolListVector)
            {
                throw new RuleDefinitionException(BoolListVector.bindingHint(binding));
            }
            return v;
        };
    }


    /**
     * The reference plan of a bare or dotted name, in EITHER operand position ({@code NV11}, owner
     * 2026-11-02: the name-position twin that answered no vector is gone — an operand answers alike
     * wherever it stands): a dotted cross-dataset read, a compiled binding, a context variable, a
     * column of the primary (case-insensitive), a SUPP qualifier of the record, or the
     * absent-column constant of a foldable column name (EC-43 / D76: {@code ""}, or {@code MIS}
     * where the rule expects a number). Never {@code null}: a {@code $} that is a key with no value
     * is the computed missing (guard-residual D4); an operand that does not exist — a {@code $}
     * that is no key, a built-in no context supplies (refused when the plan is built), a word
     * nothing matches — is the rule's error naming it ({@link #noOperand}).
     */
    private static ValuePlan valueRefPlan(String rawName)
    {
        refuseUnsuppliedBuiltin(rawName);
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            int rc = run.rowCount();
            String name = resolveDomainPrefix(rawName, ctx);
            if (name.indexOf('.') > 0)
            {
                return dottedVector(ctx, rc, name);
            }
            // Wave 0 (PLAN-binding-expressions I4): a COMPILED binding is read as the Vector its
            // plan evaluates to in THIS run — never through the raw hand-over form, which is for
            // the readers outside the compiler.
            Vector bound = boundVector(run, name);
            if (bound != null)
            {
                return bound;
            }
            Object var = ctx.resolveVariable(name);
            if (var != null)
            {
                return ConstVector.of(var, () -> "variable " + name);
            }
            if (name.startsWith("$"))
            {
                // NV11 (owner 2026-11-02): a key with no value is the computed missing (guard-
                // residual D4), a name that is no key is no operand: the rule's ERROR, in either
                // position (the retired name-position plan answered no vector here)
                if (ctx.getVariables().containsKey(name))
                {
                    return ConstVector.computedMissing();
                }
                throw noOperand(name, DOLLAR_NOT_DEFINED);
            }
            DataTableMeta meta = ctx.getTable().getMetaData();
            int idx = meta.getColumnIndex(name);
            if (idx >= 0)
            {
                return new ColumnVector(name, ctx.getTable().getColumn(idx),
                        meta.getColumn(idx).getType());
            }
            // Runbook W2a (PLAN-operation-replacements §2.3, C1 ruled (a)): a bare name the
            // primary does not carry may be a SUPP<domain> qualifier of the record — readable
            // per record through the pivot, never a variable of the dataset (the table's column
            // set is untouched, so the variable-metadata surface does not see it).
            IDataTableColumn qualifier = ctx.suppQualifier(name);
            if (qualifier != null)
            {
                return new ColumnVector(name, qualifier, DataValueType.STRING);
            }
            // EC-43 / D76 / D96a — a column absent from the primary table AND every
            // Match_Datasets join is a PRESENT column carrying its type default in every row
            // (D34 #3/#4), never a computed missing: char ⇒ "", numeric-expected ⇒
            // MissingValue.MIS, with the type read off the RULE's own expectation (D76, carried
            // on the context). Materialising it as a null-producing ComputedVector instead made
            // the carrier's missing() answer MissingValue.MIS, and phase 6c's D34 #5 order arm
            // then sorted the "absent" side below every value — `date(X) > ABSENT` fired on
            // every row while the same comparison over a present-but-blank column correctly
            // reported nothing (the EC43-absent-equals-blank contract, D96a/D96c). Same
            // eligibility as the name-position fold had (isFoldableColumnReference), same test hook
            // (absentFoldEnabled), and the same schema probe the level calculus uses
            // ⛔ `BroadcastFold.anyJoinedDatasetHasColumn` is DELETED (2026-09-21): a name a join
            // carries no longer keeps a per-row joined resolution, because the join is not what a
            // bare
            // name means.
            // ⭐⭐ UVC unqualified (owner): an unqualified name means a variable of the PRIMARY
            // dataset, ALWAYS -- never a Match_Datasets join. And the UNIFORMITY ruling
            // (2026-09-21): "The variable reference should be handled the same way
            // everywhere. It should not depend on the location or surrounding framing (e.g.
            // function name or parameter position or anything else)."
            // ⇒ the `!anyJoinedDatasetHasColumn` probe is GONE: a name a join carries no longer
            // keeps a per-row joined resolution.
            if (absentFoldEnabled && BroadcastFold.isFoldableColumnReference(name))
            {
                ctx.noteAbsentColumnFold(name);
                return ctx.getNumericExpectedColumns().contains(name) ? ALL_MISSING
                        : ConstVector.of("");
            }
            // NV11 (owner 2026-11-02): a word that is no column, no qualifier, no variable and no
            // foldable column reference does not exist — the rule's ERROR, naming it, exactly as
            // in name position (it answered the computed missing here and no vector there, so
            // the operator's answer depended on the operand's position).
            throw noOperand(name, unresolvedWordReason(name));
        };
    }


    /**
     * ⭐ Phase 6b (D3/D14 — the R11 bridge): compiles and evaluates a VALUE expression over the full
     * row range of {@code ctx}'s table — the entry the grouped functions' expression targets use to
     * materialise an operation's computed target ({@code max(num(WEIGHT), …)}) into a synthetic
     * column. Never {@code null} ({@code NV11}): an absent column READ by the target is its type's
     * constant, and an operand that does not exist is the rule's error.
     *
     * @throws ExpressionException
     *             for an expression shape the native value surface does not support — a load-time
     *             error on the operation's own channel, never an evaluation-time one (D35)
     */
    public static Vector evaluateValueExpression(Expr e, EvaluationContext ctx)
    {
        return operandPlan(e, true).eval(EvalRun.fullRange(ctx));
    }


    /**
     * {@link #toSet(Object)} of a carrier ({@code PLAN-retire-untyped-resolved-view} F2): a missing
     * value is no member set (the empty set), a present one folds its payload.
     */
    static Primitives.MemberSet memberSetOf(TypedValue carried)
    {
        return carried.missing() != null ? EMPTY_MEMBERS : toSet(memberItem(carried));
    }


    /**
     * The member a present carrier contributes ({@code PLAN-in-cell-member-exact-value} CM-6): its
     * cell when it is cell-backed — so {@link Primitives.MemberSet} keeps a numeric cell's exact
     * value beside its text (D84: never the text round-trip), and keys any other cell by the very
     * text {@link TypedValue#present()} answers — else its payload.
     */
    private static Object memberItem(TypedValue carried)
    {
        IDataValue cell = carried.sourceCell();
        return cell != null ? cell : carried.present();
    }


    /**
     * Folds a binding's dataset-level value into a membership {@link Set} with the same contract as
     * {@link #buildSet}'s {@code $}-reference branch: a {@link java.util.Collection} contributes
     * its elements, a scalar a singleton, and a {@code null} / unresolvable result the empty set.
     * The members are classified through {@link Primitives.MemberSet} — a {@code MissingValue}
     * keeps its identity instead of rendering to {@code "."} (owner 2026-09-25,
     * {@code PLAN-member-set-identity-hardening}); no element is {@code null} (register
     * {@code NNL §1}: the result passed the {@code ListValueGuard} at its birth site).
     * Package-private for {@code MemberSetBuilderIdentityTest}.
     */
    static Primitives.MemberSet toSet(@Nullable Object result)
    {
        if (result instanceof Collection<?> col)
        {
            return Primitives.MemberSet.of(col);
        }
        if (result != null)
        {
            return Primitives.MemberSet.of(List.of(result));
        }
        return EMPTY_MEMBERS;
    }

    // Package-private (not private) so NativeExprEvaluatorTest can assert the Phase 10 literal-only
    // fold returns a broadcast ConstVector (single compile-time computation) rather than a per-row
    // ComputedVector.


    static ValuePlan valueCallPlan(Expr.Call c)
    {
        FunctionDescriptor descriptor = FunctionRegistry.descriptor(c.name());
        if (descriptor == null)
        {
            throw unsupported("no native function '" + c.name() + "'");
        }
        if (descriptor.kind() != FunctionKind.VALUE)
        {
            if (descriptor.kind() == FunctionKind.BOOLEAN)
            {
                // A BOOLEAN call lands here only when isBooleanCall declined it, which for a
                // registry function means its arity did not fit (descriptorAccepting). Let the
                // binder name the real cause — "accepts at most N argument(s)" — rather than the
                // misleading "not a value function" (review round 1 of
                // PLAN-function-surface-wave1, the grouped ports' arity negative controls).
                try
                {
                    ArgumentBinder.bind(descriptor, c);
                }
                catch (ExpressionException ex)
                {
                    throw unsupported(messageOf(ex));
                }
            }
            throw unsupported("function '" + c.name() + "' is not a value function");
        }
        // Phase 6b (D19a): bind arguments to the one descriptor's parameter list first — one
        // (possibly null = absent optional) expression per declared parameter.
        List<@Nullable Expr> bound;
        try
        {
            bound = ArgumentBinder.bind(descriptor, c);
        }
        catch (ExpressionException ex)
        {
            throw unsupported(messageOf(ex));
        }
        rejectLiteralColumnArguments(descriptor, bound);
        EvalFunction registered = descriptor.fn();
        if (registered != null && descriptor.elementwise() && allStaticallyScalar(bound))
        {
            // PLAN-elementwise-list-functions §3.5 / §3.6 (runbook W1a E4): the descriptor's fn is
            // the element-wise lift (ElementwiseLift), which decides the shape on the vector at
            // evaluation. A value argument that is scalar BY SHAPE — a column, a scalar-typed
            // call, a scalar literal — has nothing to decide, so the kernel is called directly and
            // the hot scalar path pays nothing for the lift. A `$` reference, a list literal, a
            // list-valued call or an unknown-typed call keeps the lifted function. The decision is
            // structural (the plan is memoised across rules, §3.5), never a rule's binding. The
            // OTHER arguments must be scalar by shape too (Q4, runbook W4 E6): a `$` there keeps
            // the lifted function, whose guard makes a list the rule's ERROR (ListArgument).
            registered = ElementwiseLift.kernelOf(registered);
        }
        EvalFunction fn = registered;
        if (fn == null)
        {
            // A compiler-dispatched VALUE call (vlm_* / max_value_length / the decode accessors,
            // fn == null in CompilerDispatchedCalls) is compiled by operandPlan's dedicated arms
            // BEFORE this registry tail, so a well-formed call never lands here. Reaching it
            // means the dedicated arm declined the shape (e.g. a second positional argument the
            // binder happened to accept) or a descriptor was declared without its dispatch arm.
            throw unsupported("'" + c.name() + "' is declared as a compiler-dispatched value call"
                    + " but no dedicated operand plan compiled this form");
        }
        // A null slot (optional parameter left absent) compiles to a null plan and reaches the
        // implementation as a null argument vector (plumbing, never a value).
        List<@Nullable ValuePlan> argPlans = new ArrayList<>(bound.size());
        boolean contextOperand = false;
        for (int i = 0; i < bound.size(); i++)
        {
            Expr arg = bound.get(i);
            // runbook W1b BL1: an absent encoding= of a byte count is resolved by the compiler
            // from the evaluated table (tableEncodingOperand) — a context read, never folded
            ValuePlan resolved = arg == null ? tableEncodingOperand(descriptor, bound, i)
                    : isFlagExpressionAtPerCallParameter(descriptor, i, arg)
                            ? datasetLevelFlagPlan(arg, perCallFlagDefault(descriptor, i))
                            // DS-D16: the hull bounds read a collected value's object first
                            : i == 0 && COLLECTED_READERS.contains(c.name())
                                    ? admittedPlan(arg, true)
                                    : argumentPlan(arg);
            contextOperand |= arg == null && resolved != null;
            argPlans.add(resolved);
        }
        // Constant-fold a pure value function whose arguments are ALL literals: evaluate it once at
        // compile time (against a 1-row context-free run — the allowlisted transforms read only
        // run.rowCount(), never run.ctx()) and broadcast the single result as a ConstVector. The
        // value is row-independent, so this is identical to what the per-row path would yield on
        // every row, with the same missing/empty handling. Context-dependent calls (value/varname/
        // record_count/colref/var_*/ds_*) are excluded by the allowlist.
        if (isPureFoldable(c.name()) && c.kwargs().isEmpty() && !contextOperand
                && bound.stream().allMatch(a -> a == null || a instanceof Expr.Lit))
        {
            List<Vector> litArgs = new ArrayList<>(argPlans.size());
            EvalRun foldRun = EvalRun.ofRowCount(1);
            for (ValuePlan p : argPlans)
            {
                litArgs.add(p == null ? null : p.eval(foldRun));
            }
            Vector folded = (Vector) fn.apply(foldRun, litArgs);
            // NF §1: a fold with no value (or a missing one) is the computed missing — the
            // identity collapses to MIS, as the null fold always did
            TypedValue foldedValue = folded == null ? null : folded.value(0);
            ConstVector cv = foldedValue == null || foldedValue.missing() != null
                    ? ConstVector.computedMissing()
                    : ConstVector.of(foldedValue.present());
            return _ -> cv;
        }
        // ⚠ `pureUnaryTransform(c.name())` was read here to feed the B2 candidate-propagation
        // branch removed above. With JoinedCandidatesVector gone the lookup has no consumer, and
        // Error Prone's [UnusedVariable] is what said so -- the third cascade step of one removal.
        ValuePlan inner = run ->
        {
            List<Vector> args = new ArrayList<>(argPlans.size());
            for (ValuePlan p : argPlans)
            {
                if (p == null)
                {
                    // a null ENTRY is plumbing, never a value (ValuePlan): an absent optional
                    // parameter — the slot was not written; the implementation applies its default
                    args.add(null);
                    continue;
                }
                Vector v = p.eval(run);
                args.add(v);
            }
            // ⭐⭐ REMOVED 2026-09-21 by PLAN-unqualified-name-primary-only's closure sweep. Its only
            // producer was ExprCompiler.joinedColumnVector, which resolved an UNQUALIFIED name out
            // of a
            // Match_Datasets join -- the behaviour the owner's uniformity ruling abolished. With
            // that gone
            // nothing can construct a JoinedCandidatesVector, so this branch was unreachable.
            // ⚠ Found by review round 1, not by the compiler: unreachable code behind an
            // `instanceof`
            // pattern is not a warning, and the class stayed alive only because its own mapped()
            // called
            // its constructor.
            return (Vector) fn.apply(run, args, c.kwargs());
        };
        return cachedValue(c, descriptor.aggregateAt(c) ? aggregatePlan(c, inner) : inner);
    }


    /**
     * ⭐ Review round 2, MED-1 / LOW-1 — an <b>aggregate</b> call folds the whole table, whatever
     * range its reader spans ({@link EvalRun#wholeTable()}, the rule H1 set for a dataset-level
     * binding). Written inline in a dataset-level leaf — the loader's injected
     * {@code available(get_codelist_attributes(…))} gate, or the Check itself — the call used to be
     * evaluated over the fold's single synthetic row, so it answered for row 0 alone and disagreed
     * with the same call held by a binding.
     *
     * <p>
     * Its result is memoised for the execution ({@link EvaluationContext#getAggregateMemo()}, keyed
     * by table identity and the canonical call), so the gate and the Check share one provider
     * round-trip — but ONLY when every argument is a plain column, a dotted column or a literal
     * ({@link #memoisableColumns}) AND, at the reading context, none of those column names is
     * shadowed by a context variable. ⛔ Review round 3, MED-A: a nested call such as
     * {@code varname()} / {@code value()} reads the variable cursor, and a per-variable context
     * binds {@code variable_name}; memoising either served the cursor-less gate's answer to every
     * column. Anything else is recomputed per reader. An unusable provider answer throws before
     * anything is stored.
     * </p>
     */
    private static ValuePlan aggregatePlan(Expr.Call c, ValuePlan inner)
    {
        List<String> memoisable = memoisableColumns(c);
        List<String> columns = memoisable == null ? List.of() : memoisable;
        String canon = memoisable == null ? null : ExpressionPrinter.print(c);
        return run ->
        {
            EvalRun whole = run.wholeTable();
            EvaluationContext ctx = run.ctx();
            if (canon == null || columns.stream().anyMatch(ctx.getVariables()::containsKey))
            {
                return inner.eval(whole);
            }
            return memoVector(ctx.getAggregateMemo()
                    .computeIfAbsent(DatasetExpressionCache.keyOf(ctx.getTable(),
                            canon + "@" + whole.to(), ctx.getDomainPrefix()),
                            () -> inner.eval(whole)));
        };
    }


    /**
     * The column names an aggregate call reads, when every argument is a plain column, a dotted
     * column or a literal (a list of plain literals included) — or {@code null} when any argument
     * is anything else: a nested call (a cursor builtin such as {@code varname()} is a nullary
     * call), a {@code $}-value, a wildcard. {@code null} means "never memoise".
     */
    private static @Nullable List<String> memoisableColumns(Expr.Call c)
    {
        List<String> columns = new ArrayList<>();
        List<Expr> arguments = new ArrayList<>(c.args());
        arguments.addAll(c.kwargs().values());
        for (Expr argument : arguments)
        {
            if (argument instanceof Expr.Ref r
                    && (r.kind() == OperandKind.COLUMN || r.kind() == OperandKind.DOTTED_REF))
            {
                columns.add(r.name());
            }
            else if (!isPlainLiteral(argument)
                    && !(argument instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST
                            && listItems(lit).stream().allMatch(ExprCompiler::isPlainLiteral)))
            {
                return null;
            }
        }
        return columns;
    }


    /** A literal that is not a list — reads nothing. */
    private static boolean isPlainLiteral(Expr e)
    {
        return e instanceof Expr.Lit lit && lit.kind() != Expr.LitKind.LIST;
    }


    @SuppressWarnings("unchecked")
    private static List<Expr> listItems(Expr.Lit lit)
    {
        return (List<Expr>) lit.value();
    }


    /**
     * §3.2 (plan unified-callable-surface): the value twin of {@link #cachedBool} — a pure value
     * call (per the {@link DatasetExpressionCache} VALUE allow-list) is computed once per
     * {@code (table-instance, canonical-expression, domain-prefix)} and reused across the dataset's
     * rules, replacing the legacy {@code $}-var single-execution advantage. The §3.6
     * {@code cacheableAt} gate applies at eval time exactly as for booleans. {@link Vector}s are
     * immutable, so unlike the boolean path no defensive clone is needed; a {@code null} result
     * (missing column) is never stored — it falls through uncached.
     */
    private static ValuePlan cachedValue(Expr e, ValuePlan inner)
    {
        if (!DatasetExpressionCache.isPure(e))
        {
            return inner;
        }
        String canon = ExpressionPrinter.print(e);
        boolean merged = DatasetExpressionCache.readsMerged(e);
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            // Phase 6 — the binding-hoist memo, the value twin of the cachedBool arm above: same
            // arming, same key discipline, same "a null result is never stored" contract, and the
            // same ComputedVector forcing as the cross-rule store below (the memo is shared by
            // every per-binding context of one execution, so the published instance must be
            // complete).
            ExpressionResultCache hoist = ctx.getBindingHoist();
            if (hoist != null)
            {
                Object hoisted = hoist.computeIfAbsent(
                        DatasetExpressionCache.keyOf(ctx.getTable(),
                                canon + "@" + run.from() + ":" + run.to(), ctx.getDomainPrefix()),
                        () -> materialised(inner.eval(run), run));
                return memoVector(hoisted);
            }
            ExpressionResultCache cache = ctx.getExprCache();
            if (cache == null || !fullRange(run) || !DatasetExpressionCache.cacheableAt(e, ctx))
            {
                return inner.eval(run);
            }
            // Lazy. The stored instance is the vector's STORE FORM
            // (PLAN-corej-memory-footprint §2.4): a ComputedVector frozen into its distinct
            // carriers + bit-packed codes (or, high-cardinality, fully materialised), a lifted
            // ListVector rebuilt over its elements' store forms without a row memo — immutable
            // either way, with no producer left to pin the vectors it was computed from, so it is
            // safe to share across the rule threads, and the cache's slot is the happens-before
            // publication point (review finding 2).
            Object stored = cache.computeIfAbsent(DatasetExpressionCache.keyAt(merged, ctx, canon),
                    () -> storedForm(inner.eval(run), cache));
            return memoVector(stored);
        };
    }


    /**
     * Whether {@code run} spans the context's whole table ({@code PLAN-corej-memory-footprint}
     * §2.3, latent defect 1): the cross-rule cache key carries no run range, so only a whole-table
     * run may read or store it. A broadcast fold evaluates one synthetic row
     * ({@code NativeExprEvaluator.evaluateBroadcast}: {@code new EvalRun(ctx, 0, 1)}), whose
     * one-row result used to be stored under the whole-table key and served to the next whole-table
     * reader — a {@code {0}} violation set for a 3-row table, an
     * {@code ArrayIndexOutOfBoundsException} for a value. A 0-row table's synthetic row is excluded
     * the same way.
     */
    private static boolean fullRange(EvalRun run)
    {
        return run.from() == 0 && run.to() == run.ctx().rowCount();
    }


    /**
     * The form the cross-rule cache stores a computed value in ({@link ComputedVector#storeForm}),
     * counted by form for the per-dataset FINE log.
     */
    private static Vector storedForm(Vector v, ExpressionResultCache cache)
    {
        ComputedVector.Stored stored = ComputedVector.storeForm(v, cache.storeLimit());
        cache.noteBuiltForm(stored.form());
        return stored.vector();
    }


    /**
     * Forces a {@link ComputedVector}'s per-row memos before it is published into a shared store
     * (the binding-hoist memo) — the same discipline as the cross-rule store in
     * {@link #cachedValue}.
     */
    private static Vector materialised(Vector v, EvalRun run)
    {
        if (v instanceof ComputedVector)
        {
            for (int row = 0; row < run.rowCount(); row++)
            {
                v.value(row).cell();
            }
        }
        else if (v instanceof ListVector list)
        {
            // a lifted ListVector (runbook W1a E4) publishes K computed element vectors: force
            // each, as the published instance must be complete for every reader of the memo
            for (Vector element : list.elements())
            {
                materialised(element, run);
            }
        }
        return v;
    }

    // ⭐ `pureUnaryTransform` was removed here on 2026-09-21: it existed only to build the
    // candidate-propagation branch of the deleted JoinedCandidatesVector, and became unreachable
    // with it. ⚠ THE CASCADE WAS THREE STEPS DEEP -- delete the class, and Error Prone names the
    // unread local; delete the local, and it names this method. Each step was found by the gate,
    // not
    // by reading, which is the argument for arming Error Prone rather than surveying by eye.


    /**
     * W1a fold (R5 review B-LOW-2): an element-wise predicate whose value operand is
     * {@link #isStaticallyScalar statically scalar} ({@code is_valid_date(AESTDTC)}) can only
     * answer a condition — so its binding compiles as the condition it was before the lift
     * ({@link #compileBool}), keeping {@link #cachedBool}'s per-dataset cache for a pure one,
     * rather than through the per-evaluation predicate arm.
     */
    private static boolean isScalarPredicateCall(Expr.Call c)
    {
        // the one caller ran isElementwisePredicate(c) first, which required the descriptor
        // (CJ-2 C42)
        FunctionDescriptor d = Objects.requireNonNull(FunctionRegistry.descriptor(c.name()),
                "an element-wise predicate is registered");
        try
        {
            Expr value = ArgumentBinder.bind(d, c).get(0);
            return value != null && isStaticallyScalar(value);
        }
        catch (ExpressionException refused)
        {
            return false;
        }
    }


    /**
     * Whether every bound argument of a lifted call is {@link #isStaticallyScalar scalar by shape}
     * (an absent optional counts as scalar; an absent parameter 0 does not) — only then is the bare
     * kernel called: the lift decides a list at parameter 0, and its Q4 guard refuses one at any
     * other parameter (runbook W4 E6), so a call with a {@code $} anywhere keeps the lift.
     */
    private static boolean allStaticallyScalar(List<@Nullable Expr> bound)
    {
        // both callers guarantee argument 0 (a lifted function has no optional parameter 0, and
        // registryAnswerPlan requires it), so the list is never empty here (CJ-2 C1)
        for (Expr arg : bound)
        {
            if (arg != null && !isStaticallyScalar(arg))
            {
                return false;
            }
        }
        return true;
    }


    /**
     * Whether {@code e} is a value that is scalar <b>by shape</b> — never a list on any row — so a
     * lifted call over it needs no element-wise decision: a column reference (a cell is never a
     * list), a scalar literal, arithmetic, a registered call whose {@code ElementTable} row is a
     * scalar primitive (a lifted call recursively by its own value argument). Anything the static
     * type leaves open — a {@code $} reference, a list literal, {@code colref}, an unknown-typed
     * call — answers {@code false} and is decided on the vector. So does a bare builtin operand
     * stage A types a list ({@code library_variable_label_values}: a {@code _values} /
     * {@code _codes} name, {@code StageAChecker.builtinOperandType}) — it survives the load-time
     * canonicalisation as a reference and holds a list (runbook W2 fold, R5 B-LOW-2), so a lifted
     * call over it lifts like its bound {@code $c} twin.
     */
    private static boolean isStaticallyScalar(Expr e)
    {
        return switch (e)
        {
        case Expr.Ref r -> r.kind() != OperandKind.OPERATION_REF && !(r
                .kind() == OperandKind.BUILTIN
                && net.cumba.corej.core.expr.typed.StageAChecker.builtinOperandType(
                        r.name()) instanceof net.cumba.corej.core.expr.typed.ExprType.ListOf);
        case Expr.Lit lit -> lit.kind() != Expr.LitKind.LIST;
        // arithmetic is scalar; a substitution has its subject's shape (a list subject answers a
        // list — the element-wise lift)
        case Expr.Binary b -> isValueBinary(b.op())
                && (b.op() != Expr.BinOp.SUBST || isStaticallyScalar(b.left()));
        case Expr.Call c ->
        {
            if (COLREF.equals(c.name()) || isValuesCall(c))
            {
                yield false;
            }
            FunctionDescriptor d = FunctionRegistry.descriptor(c.name());
            if (d != null && d.elementwise())
            {
                yield !c.args().isEmpty() && isStaticallyScalar(c.args().get(0));
            }
            yield net.cumba.corej.core.expr.typed.ElementTable.resultType(
                    c.name()) instanceof net.cumba.corej.core.expr.typed.ExprType.Primitive;
        }
        default -> false;
        };
    }

    /**
     * Pure value functions that may be constant-folded when every argument is a literal: a
     * context-free transform whose result depends only on its (compile-time-known) arguments, never
     * on the current row / dataset / {@link net.cumba.corej.core.exec.EvaluationContext}. Excludes
     * {@code value}/{@code varname}/{@code record_count}/{@code colref}, the {@code var_*}/
     * {@code ds_*} metadata accessors, and inline operations — all of which read {@code run.ctx()}.
     */
    private static final Set<String> PURE_FOLDABLE = Set.of("lower", "upper", "len", "trim", "abs",
            "round", "floor", "ceil", "year", "month", "day", "concat", "coalesce", "substring",
            "prefix", "suffix");

    /** Whether {@code name} is a pure value function eligible for literal-only constant folding. */
    private static boolean isPureFoldable(String name)
    {
        return PURE_FOLDABLE.contains(name);
    }

    // ---------------------------------------------------------------------
    // Metadata accessor functions (var_* / ds_*) — core-handled value operands
    // ---------------------------------------------------------------------


    /**
     * Compiles a {@code var_<attr>(name, level)} / {@code ds_<attr>([name,] level)} accessor into a
     * broadcast value operand. The {@code (attribute, level)} pair is validated <em>at compile
     * time</em>: an unsupported cell (e.g. {@code var_role(X, "DATA")}), an unknown level literal,
     * or a name operand that is neither a string literal nor the {@code variable_name} operand
     * raise a {@link RuleDefinitionException} (the rule is wrong) — distinct from
     * {@link ExpressionException} so it is filed as a rule definition error rather than a legacy
     * fallback. At evaluation time the value is read from the DATA table / DEFINE / LIBRARY source,
     * normalized to its canonical vocabulary (decision D5), and broadcast. A name / dataset /
     * metadata entry that resolves to nothing at a supported level broadcasts the computed missing
     * (decision D4; NF §1 — a cell, never a {@code null}).
     */
    private static ValuePlan metadataPlan(MetadataAttribute attr, Expr.Call c)
    {
        // §9.D: a variable-scope var_* accessor may carry a `dataset="D"` keyword — read the named
        // variable's DATA-level metadata from another dataset (join-free, via the DatasetResolver),
        // the inline form of cross_dataset_variable_metadata. label_template may carry a
        // `stem="*DT"` keyword instead — the stem-selecting form (PLAN-library-template-label-
        // resolution R2-3): the named stem's published template, when the column's name ends in
        // that stem's suffix and no literal or index template governs the column; a missing
        // otherwise (LibraryTemplates#stemKey). No other keyword is accepted.
        String foreignDataset = null;
        // Runbook W1b VA (PLAN-engine-gap-value-addressed V2, Q8 as amended by O15): a computed
        // dataset= — the per-row value its expression answers — beside the literal; a bare column
        // stays refused with the hint naming the str(...) spelling, as a bare column in the name
        // position is (NameSlots.isColumnShapedRef, the one judgement).
        ValuePlan datasetPlan = null;
        String stem = null;
        for (Map.Entry<String, Expr> kw : c.kwargs().entrySet())
        {
            if ("dataset".equals(kw.getKey()) && attr.scope() == MetadataAttribute.Scope.VARIABLE
                    && kw.getValue() instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING)
            {
                foreignDataset = (String) lit.value();
            }
            else if ("dataset".equals(kw.getKey())
                    && attr.scope() == MetadataAttribute.Scope.VARIABLE
                    && NameSlots.isColumnShapedRef(kw.getValue()))
            {
                String column = ((Expr.Ref) kw.getValue()).name();
                throw new RuleDefinitionException(attr.functionName()
                        + " dataset= takes a string literal or a computed value, not the column "
                        + column + " — a dataset name is a string: write dataset=\"" + column
                        + "\" for the dataset of that name, or dataset=str(" + column
                        + ") for the dataset each row's value names");
            }
            else if ("dataset".equals(kw.getKey())
                    && attr.scope() == MetadataAttribute.Scope.VARIABLE)
            {
                datasetPlan = operandPlan(kw.getValue(), true);
            }
            else if (STEM_KEYWORD.equals(kw.getKey()) && attr == MetadataAttribute.LABEL_TEMPLATE)
            {
                stem = stemLiteral(kw.getValue());
            }
            else
            {
                throw new RuleDefinitionException(attr.functionName()
                        + " does not take keyword argument '" + kw.getKey() + "'");
            }
        }
        // The four forms (PLAN-metadata-accessor-default-level D1 / D3, runbook W1a MA-r1): (),
        // (level), (name) and (name, level). The load-time fill (MetadataOperandMapping) normally
        // hands the compiler the level form; a tree that skipped it is judged the same way — no
        // level means DATA where the attribute has it (D1), else the D2 error naming its levels.
        // var_<attr>(level) defaults the name to the current variable (change #6), exactly like
        // var_<attr>(variable_name, level) — see the name handling below. The name position is
        // NameSlots.accessorNamePosition's, the judgement stage A and the inliner share.
        List<Expr> args = c.args();
        if (args.size() > 2)
        {
            throw new RuleDefinitionException(
                    attr.functionName() + " takes (), (level), (name) or (name, level), not "
                            + args.size() + " argument(s)");
        }
        int namePosition = NameSlots.accessorNamePosition(attr, c);
        Expr nameExpr = namePosition < 0 ? null : args.get(namePosition);
        boolean levelGiven = args.size() == 2 || (args.size() == 1 && namePosition < 0);
        MetadataLevel level = levelGiven ? levelLiteral(attr, args.get(args.size() - 1))
                : defaultLevel(attr, nameExpr);
        if (!attr.supports(level))
        {
            throw new RuleDefinitionException(attr.functionName() + " is not available at the "
                    + level + " level (rule is invalid)");
        }
        if ((foreignDataset != null || datasetPlan != null)
                && (level != MetadataLevel.DATA || crossDatasetField(attr) == null))
        {
            throw new RuleDefinitionException(
                    attr.functionName() + " dataset= is only supported at the DATA level for "
                            + "var_label / var_type / var_length / var_format");
        }

        if (attr == MetadataAttribute.DS_CLASS && level == MetadataLevel.DATA && nameExpr != null)
        {
            // The class of a dataset at DATA level is the evaluated dataset's resolved standard
            // class (EvaluationContext.getClassName); another dataset's is not on the context, so
            // an argument is refused rather than answered about the wrong dataset (QNU aside).
            throw new RuleDefinitionException("ds_class(<dataset>, \"DATA\") is not supported:"
                    + " the DATA-level class is the dataset under evaluation's — write"
                    + " ds_class(\"DATA\"), or read another dataset's class at DEFINE / LIBRARY");
        }
        boolean variableNameRef = false;
        String literalName = null;
        String qualifier = null;
        // V2: a computed name — the per-row value its expression answers (O15)
        ValuePlan namePlan = null;
        if (nameExpr == null)
        {
            // VARIABLE arity-1 (level) defaults the name to the current variable, resolved
            // identically to the variable_name operand; DATASET arity-1 keeps name == null
            // (the current dataset, handled downstream).
            variableNameRef = attr.scope() == MetadataAttribute.Scope.VARIABLE;
        }
        else if (nameExpr instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING)
        {
            literalName = (String) lit.value();
            int dot = literalName.indexOf('.');
            if (attr.scope() == MetadataAttribute.Scope.VARIABLE && dot > 0)
            {
                // W3d of PLAN-merged-evaluation-table (N13 lifted per MQ8; MET #7: a merged
                // column carries its source metadata): a qualified "J.X" names the column X of
                // the DECLARED join J — at DATA the merged schema's metadata of J.X (the source
                // column's label / type / length / format, a SUPP qualifier's QLABEL), at DEFINE
                // / LIBRARY the named dataset's published metadata for X. A qualifier naming no
                // join of the rule (undeclared, or declared and not supplied) answers a missing
                // (decision D4 — the column is absent from the merged schema). The dataset=
                // keyword stays the inventory channel (another dataset, join-free).
                if (foreignDataset != null || datasetPlan != null)
                {
                    throw new RuleDefinitionException(attr.functionName() + "(\"" + literalName
                            + "\") is qualified AND carries dataset= — one dataset channel: the"
                            + " qualifier names the declared join, dataset= the study inventory");
                }
                qualifier = literalName.substring(0, dot);
                literalName = literalName.substring(dot + 1);
            }
        }
        else if (attr.scope() == MetadataAttribute.Scope.VARIABLE
                && isCurrentVariableName(nameExpr))
        {
            // The variable_name operand or a varname() call — both name the current variable.
            variableNameRef = true;
        }
        else if (!NameSlots.isColumnShapedRef(nameExpr))
        {
            // V2 (O15): any other expression is the per-row VALUE that names the variable —
            // `var_label(str(SRCVAR), "DATA", dataset=str(SRCDOM))`, or a `$` binding holding
            // such an expression (G1: the bound and the inline spelling answer alike)
            namePlan = operandPlan(nameExpr, true);
        }
        else
        {
            // A name is a string (owner O15, 2026-10-08: ruling R1 wins over the bare-column form
            // P3) — a column-shaped reference stays refused in both arities, with the hint naming
            // the string spelling (NameSlots.columnNameHint, stage A's text)
            throw new RuleDefinitionException(
                    attr.functionName() + " name must be a string" + " literal"
                            + (attr.scope() == MetadataAttribute.Scope.VARIABLE
                                    ? " or the variable_name operand"
                                    : "")
                            + NameSlots.columnNameHint(attr, c));
        }

        String capturedName = literalName;
        boolean fromVariableName = variableNameRef;
        String foreign = foreignDataset;
        String joinQualifier = qualifier;
        // The provider-map key: the attribute's own, or the named stem's (R2-3).
        String providerKey = stem == null ? attr.providerKey() : LibraryTemplates.stemKey(stem);
        if (namePlan != null || datasetPlan != null)
        {
            // V2: the per-row arm; the literal forms below keep their broadcast plan unchanged
            return computedMetadataPlan(attr, level, namePlan, capturedName, fromVariableName,
                    datasetPlan, foreign, providerKey);
        }
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            String name = capturedName;
            if (fromVariableName)
            {
                Object resolved = ctx.resolveVariable("variable_name");
                if (resolved == null)
                {
                    return ConstVector.computedMissing();
                }
                name = resolved.toString();
            }
            if (joinQualifier != null)
            {
                String raw = readJoinedMetadata(ctx, attr, level, joinQualifier,
                        Objects.requireNonNull(name), providerKey);
                if (attr.isList())
                {
                    return ConstVector.of(DefineMetadataListCodec.decode(raw),
                            () -> "list accessor " + attr.functionName());
                }
                String normalised = attr.normalize(raw);
                return normalised == null ? ConstVector.computedMissing()
                        : ConstVector.of(normalised);
            }
            if (foreign != null)
            {
                // Reuse the operation's own builder so the inline var_*(dataset=) value is
                // byte-identical to cross_dataset_variable_metadata for a concrete dataset (label /
                // data_type / length / format, including the STRING->"Char" / else->"Num"
                // data_type mapping); for "*" the function narrows to the SDTM carriers of an
                // analysis dataset while this read keeps every dataset (CarrierScope.ALL, the
                // 4-argument build; EGA-D18 of PLAN-engine-gap-adam-products-codelists-domain-
                // wildcard: a general accessor with no ADaM purpose). The
                // excluded "self" is the DATASET under evaluation, exactly as the function passes
                // it — not its domain: a split QSCG (domain QS) excluded a dataset named "QS" and
                // so read its own label under dataset="*" (combined review, W3/W4b M4 / F-W4b-2).
                String field = crossDatasetField(attr);
                Object value = name == null ? null
                        : VariableMetadataResult
                                .build(ctx.getDatasetResolver(), foreign, field,
                                        ctx.getTable().getMetaData().getName())
                                .getForVariable(name);
                return value == null ? ConstVector.computedMissing() : ConstVector.of(value);
            }
            String raw = readMetadata(ctx, attr, level, name, providerKey);
            if (attr.isList())
            {
                // A list-valued attribute (e.g. var_codelist_coded_codes) is carried JSON-encoded
                // through the string provider channel; materialise it as a List<String> operand so
                // membership compares it element-wise (mirrors Python's is_column_of_iterables).
                String accessor = attr.functionName();
                return ConstVector.of(DefineMetadataListCodec.decode(raw),
                        () -> "list accessor " + accessor);
            }
            // NF §1: an attribute the source does not answer is the computed missing
            String normalised = attr.normalize(raw);
            return normalised == null ? ConstVector.computedMissing() : ConstVector.of(normalised);
        };
    }

    /** The memo value of a computed accessor read that answered nothing (missing, D4). */
    private static final Object NO_METADATA = new Object();

    /**
     * Runbook W1b VA (V2): the per-row plan of a {@code var_*} accessor whose name and / or
     * {@code dataset=} is computed. Per row the name is the name expression's value (else the
     * literal / the cursor variable) and the dataset the dataset expression's value (else the
     * literal, else the dataset under evaluation); a missing or blank name or dataset answers
     * missing; each distinct (dataset, name) pair is read once — through the
     * {@code cross_dataset_variable_metadata} builder for a named dataset (the literal form's read,
     * so the two agree byte for byte), through the provider channel otherwise — and broadcast to
     * its rows. A value no metadata carries is missing (D4).
     */
    private static ValuePlan computedMetadataPlan(MetadataAttribute attr, MetadataLevel level,
            @Nullable ValuePlan namePlan, @Nullable String literalName, boolean fromVariableName,
            @Nullable ValuePlan datasetPlan, @Nullable String literalDataset, String providerKey)
    {
        String field = crossDatasetField(attr);
        return run ->
        {
            EvaluationContext ctx = run.ctx();
            int rowCount = run.rowCount();
            Vector names = namePlan == null ? null : namePlan.eval(run);
            Vector datasets = datasetPlan == null ? null : datasetPlan.eval(run);
            String fixedName = literalName;
            if (fromVariableName)
            {
                Object resolved = ctx.resolveVariable("variable_name");
                if (resolved == null)
                {
                    return ConstVector.computedMissing();
                }
                fixedName = resolved.toString();
            }
            Map<String, Object> memo = new java.util.HashMap<>();
            Map<String, VariableMetadataResult> foreignReads = new java.util.HashMap<>();
            Object[] cells = new Object[rowCount];
            for (int row = 0; row < rowCount; row++)
            {
                String name = names == null ? fixedName
                        : net.cumba.corej.core.exec.ReferencedRecordCount
                                .text(names.value(row).cell());
                String dataset = datasets == null ? literalDataset
                        : net.cumba.corej.core.exec.ReferencedRecordCount
                                .text(datasets.value(row).cell());
                if (name == null || (datasets != null && dataset == null))
                {
                    cells[row] = NO_METADATA;
                    continue;
                }
                String key = (dataset == null ? "" : dataset) + '\0' + name;
                Object value = memo.get(key);
                if (value == null)
                {
                    value = dataset != null ? foreignRead(ctx, foreignReads, dataset, field, name)
                            : providerRead(ctx, attr, level, name, providerKey);
                    memo.put(key, value);
                }
                cells[row] = value;
            }
            return new ComputedVector(rowCount, DataValueType.STRING,
                    row -> cells[row] == NO_METADATA ? ScalarSemantics.computedMissing()
                            : cells[row]);
        };
    }


    /** The named dataset's DATA-level field of {@code name}, the literal form's read (V2). */
    private static Object foreignRead(EvaluationContext ctx,
            Map<String, VariableMetadataResult> reads, String dataset, @Nullable String field,
            String name)
    {
        VariableMetadataResult read = reads.computeIfAbsent(dataset, d -> VariableMetadataResult
                .build(ctx.getDatasetResolver(), d, field, ctx.getTable().getMetaData().getName()));
        Object value = read.getForVariable(name);
        return value == null ? NO_METADATA : value;
    }


    /** The provider channel's value of {@code name} at {@code level}, normalised (V2). */
    private static Object providerRead(EvaluationContext ctx, MetadataAttribute attr,
            MetadataLevel level, String name, String providerKey)
    {
        String raw = readMetadata(ctx, attr, level, name, providerKey);
        if (attr.isList())
        {
            List<String> decoded = DefineMetadataListCodec.decode(raw);
            // Register NNL §1 — the birth site of a per-row list value.
            net.cumba.corej.core.exec.ListValueGuard.requireNoNullElement(decoded,
                    () -> "list accessor " + attr.functionName());
            return decoded;
        }
        String value = attr.normalize(raw);
        return value == null ? NO_METADATA : value;
    }


    /**
     * The {@code cross_dataset_variable_metadata} field string a variable-scope DATA-level
     * {@link MetadataAttribute} maps to ({@code var_label}&rarr;{@code "label"},
     * {@code var_type}&rarr;{@code "data_type"}, {@code var_length}&rarr;{@code "length"},
     * {@code var_format}&rarr;{@code "format"}), or {@code null} for an attribute with no foreign
     * read (so {@code dataset=} is rejected for it).
     */
    private static @Nullable String crossDatasetField(MetadataAttribute attr)
    {
        return switch (attr)
        {
        case VAR_LABEL -> "label";
        case VAR_TYPE -> "data_type";
        case VAR_LENGTH -> "length";
        case VAR_FORMAT -> "format";
        default -> null;
        };
    }


    /**
     * Whether {@code e} names the current variable in a {@code var_<attr>} name position: the bare
     * {@code variable_name} operand or a zero-arg {@code varname()} call. Both resolve to the
     * current variable's name (the {@code variable_name} context variable), so the level-only
     * overload {@code var_<attr>(level)} and these explicit forms share one resolution path.
     */
    public static boolean isCurrentVariableName(Expr e)
    {
        return (e instanceof Expr.Ref ref && "variable_name".equals(ref.name()))
                || (e instanceof Expr.Call c && "varname".equals(c.name()) && c.args().isEmpty()
                        && c.kwargs().isEmpty());
    }


    /**
     * The level of an accessor call that names none: {@code DATA} where the attribute has it (D1),
     * else the D2 error naming the levels it supports — the same text stage A files.
     */
    private static MetadataLevel defaultLevel(MetadataAttribute attr, @Nullable Expr nameExpr)
    {
        if (attr.supports(MetadataLevel.DATA))
        {
            return MetadataLevel.DATA;
        }
        throw new RuleDefinitionException(
                attr.noDataLevelMessage(nameExpr == null ? null : NameSlots.spelledName(nameExpr)));
    }


    private static MetadataLevel levelLiteral(MetadataAttribute attr, Expr levelExpr)
    {
        if (levelExpr instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING)
        {
            return MetadataLevel.parse((String) lit.value());
        }
        throw new RuleDefinitionException(
                attr.functionName() + " level must be a string literal (DATA, DEFINE, or LIBRARY)");
    }

    /** The keyword of the stem-selecting {@code label_template} form (R2-3). */
    public static final String STEM_KEYWORD = "stem";

    /**
     * The {@code stem=} argument of {@code label_template}: a string literal naming a published
     * {@code *}-stem ({@code "*DT"}) — rooted at {@code *} with at least one suffix character.
     * Anything else is a rule definition error; the typed stage-A checker files the same shape as a
     * {@code PARAMETER_TYPE} finding first.
     */
    private static String stemLiteral(Expr stemExpr)
    {
        if (stemExpr instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING
                && isStemName((String) lit.value()))
        {
            return (String) lit.value();
        }
        throw new RuleDefinitionException(MetadataAttribute.LABEL_TEMPLATE.functionName() + " "
                + STEM_KEYWORD + "= takes a published *-stem as a string literal (\"*DT\")");
    }


    /**
     * Whether {@code value} spells a {@code *}-stem as the Library publishes one: a {@code *} root
     * followed by at least one character.
     */
    public static boolean isStemName(@Nullable String value)
    {
        return value != null && value.length() >= 2 && value.charAt(0) == '*';
    }


    private static @Nullable String readMetadata(EvaluationContext ctx, MetadataAttribute attr,
            MetadataLevel level, @Nullable String name)
    {
        return readMetadata(ctx, attr, level, name, attr.providerKey());
    }


    /**
     * As {@link #readMetadata(EvaluationContext, MetadataAttribute, MetadataLevel, String)}, with
     * the provider-map key made explicit — the attribute's own, or a stem's
     * ({@link LibraryTemplates#stemKey}) for the stem-selecting {@code label_template} form. The
     * DATA level has no provider map and ignores the key.
     */
    private static @Nullable String readMetadata(EvaluationContext ctx, MetadataAttribute attr,
            MetadataLevel level, @Nullable String name, String providerKey)
    {
        return switch (level)
        {
        case DATA -> readDataLevel(ctx, attr, name);
        case DEFINE -> readProviderLevel(ctx.getDefineProvider(), ctx, attr, name,
                MetadataLevel.DEFINE, providerKey, null);
        case LIBRARY -> readProviderLevel(ctx.getLibraryProvider(), ctx, attr, name,
                MetadataLevel.LIBRARY, providerKey, null);
        };
    }


    /**
     * A variable-scope accessor's read of a QUALIFIED name ({@code var_label("J.X", level)}, W3d of
     * {@code PLAN-merged-evaluation-table}, N13 per MQ8): {@code X} of the join the rule declares
     * as {@code J} (matched ignoring case, P-19). DATA: the merged schema's metadata of the column
     * ({@link net.cumba.corej.core.exec.JoinLookup#columnMeta}); DEFINE / LIBRARY: the joined
     * dataset's published metadata for {@code X}. No such join in this execution ⇒ the column is
     * absent from the merged schema ⇒ missing (D4).
     */
    private static @Nullable String readJoinedMetadata(EvaluationContext ctx,
            MetadataAttribute attr, MetadataLevel level, String qualifier, String name,
            String providerKey)
    {
        JoinLookup lookup = ctx.joins().get(qualifier);
        if (lookup == null)
        {
            return null;
        }
        if (level == MetadataLevel.DATA)
        {
            DataTableColumnMeta col = lookup.columnMeta(name);
            return col == null ? null : dataLevelAttribute(attr, col, col.getIndex());
        }
        return readProviderLevel(
                level == MetadataLevel.DEFINE ? ctx.getDefineProvider() : ctx.getLibraryProvider(),
                ctx, attr, name, level, providerKey, lookup.getDatasetName());
    }


    /**
     * Resolves a <b>dataset-scope</b> metadata operand name ({@code dataset_*} /
     * {@code library_dataset_*} / {@code define_dataset_*}) for the current dataset — the
     * finding-projection twin of the {@code ds_*} accessor compilation ({@link #metadataPlan}),
     * reading the SAME sources ({@code readMetadata}) so a reported Output_Variables value always
     * equals the evaluated one (EC-37 Phase 3, {@code PLAN-auto-output-variables}). Returns
     * {@code null} when {@code operand} is not a dataset-scope operand name, names an
     * attribute/level cell that does not exist, or resolves to nothing at its level — callers omit
     * the entry rather than reporting a {@code null} value. A list attribute
     * ({@code define_dataset_subclass}) always answers, in the canonical list form
     * ({@link DefineMetadataListCodec#reported}): its absent value is the empty list {@code []} the
     * Check compares against, a declared one {@code [a, b]}, never the raw JSON of the provider
     * channel ({@code PLAN-corej-engine-cdash-codelist-synonyms} code review M1).
     */
    public static @Nullable String datasetScopeOperandValue(EvaluationContext ctx, String operand)
    {
        MetadataAttribute attr = datasetScopeAttribute(operand);
        if (attr == null)
        {
            return null;
        }
        String raw = readMetadata(ctx, attr, datasetScopeLevel(operand), null);
        return attr.isList() ? DefineMetadataListCodec.reported(raw) : attr.normalize(raw);
    }


    /**
     * Whether {@code operand} is a dataset-scope operand name that names a supported attribute /
     * level cell ({@code dataset_label}, {@code library_dataset_class},
     * {@code define_dataset_name}, …) — one {@link #datasetScopeOperandValue} can resolve, so a
     * {@code null} from it means "resolves to nothing here" rather than "not a dataset virtual",
     * and a finding reports the typed default for it
     * ({@code PLAN-output-variable-null-key-provenance} §2.1 case 3) instead of omitting it.
     */
    public static boolean isDatasetScopeOperand(String operand)
    {
        return datasetScopeAttribute(operand) != null;
    }


    private static MetadataLevel datasetScopeLevel(String operand)
    {
        if (operand.startsWith("library_dataset_"))
        {
            return MetadataLevel.LIBRARY;
        }
        return operand.startsWith("define_dataset_") ? MetadataLevel.DEFINE : MetadataLevel.DATA;
    }


    private static @Nullable MetadataAttribute datasetScopeAttribute(String operand)
    {
        MetadataLevel level;
        String suffix;
        if (operand.startsWith("library_dataset_"))
        {
            level = MetadataLevel.LIBRARY;
            suffix = operand.substring("library_dataset_".length());
        }
        else if (operand.startsWith("define_dataset_"))
        {
            level = MetadataLevel.DEFINE;
            suffix = operand.substring("define_dataset_".length());
        }
        else if (operand.startsWith("dataset_"))
        {
            level = MetadataLevel.DATA;
            suffix = operand.substring("dataset_".length());
        }
        else
        {
            return null;
        }
        MetadataAttribute attr = MetadataAttribute
                .fromFunction("ds_" + ("data_type".equals(suffix) ? "type" : suffix));
        if (attr == null || attr.scope() != MetadataAttribute.Scope.DATASET
                || !attr.supports(level))
        {
            // A LIST attribute (ds_subclass, DEFINE only) is an operand too: the reverse operand
            // mapping names define_dataset_subclass, and datasetScopeOperandValue renders it in
            // the canonical list form (J-a fold R2 LOW removed the alias for printing the raw
            // JSON; G-514 code review M1 restores it without that).
            return null;
        }
        return attr;
    }


    private static @Nullable String readDataLevel(EvaluationContext ctx, MetadataAttribute attr,
            @Nullable String name)
    {
        DataTableMeta meta = ctx.getTable().getMetaData();
        if (attr.scope() == MetadataAttribute.Scope.DATASET)
        {
            // QNU (phase 2 lane 1 aside): ds_name / ds_label / ds_domain("AE", "DATA") read the
            // NAMED dataset through the study inventory, as the DEFINE / LIBRARY levels read the
            // named one — the DATA level ignored the argument and answered about the dataset
            // under evaluation, silently. Absent from the study ⇒ missing (decision D4).
            // ds_class takes no argument at DATA (refused at load, metadataPlan).
            IDataTable table = ctx.getTable();
            if (name != null)
            {
                table = net.cumba.corej.core.exec.SplitDomainResolution
                        .resolveTableOrThrow(ctx.getDatasetResolver(), name, ctx.getRuleId());
                if (table == null)
                {
                    return null;
                }
            }
            return switch (attr)
            {
            case DS_NAME -> table.getMetaData().getName();
            case DS_LABEL -> table.getMetaData().getLabel();
            case DS_CLASS -> ctx.getClassName();
            // ⚠ The one member of this family that is NOT a plain getter: a domain is not a field
            // on DataTableMeta, it is derived from the data. For the evaluated dataset it is
            // DatasetIdentity.scopeBase, the ONE value Scope.Domains matches against (the Define's
            // declaration of a DOMAIN-less member included), so `dataset_domain == "X"` and
            // `Scope.Domains.Include: [X]` agree by construction
            // (PLAN-engine-gap-split-domain-family-seq SDF-D15); the named form
            // ds_domain("X") keeps the data-driven read of X.
            case DS_DOMAIN -> name == null
                    ? DatasetIdentity.scopeBase(table, ctx.getDatasetResolver())
                    : DatasetIdentity.unsplitNameFromData(table);
            default -> null;
            };
        }
        if (name == null)
        {
            return null;
        }
        int idx = meta.getColumnIndex(name);
        if (idx < 0)
        {
            // W3d (MET #7, §3.9): a bare name the primary lacks may be a supplemental qualifier
            // of the record — the merged schema's SUPP column carries the QLABEL as its label and
            // QVAL's type; it is no variable of the dataset (MQ6), so it has no ordinal.
            DataTableColumnMeta qualifier = ctx.suppQualifierMeta(name);
            return qualifier == null || attr == MetadataAttribute.VAR_ORDINAL ? null
                    : dataLevelAttribute(attr, qualifier, -1);
        }
        return dataLevelAttribute(attr, meta.getColumn(idx), idx);
    }


    /** One DATA-level variable attribute of a column; {@code idx} its ordinal in its dataset. */
    private static @Nullable String dataLevelAttribute(MetadataAttribute attr,
            DataTableColumnMeta col, int idx)
    {
        return switch (attr)
        {
        case VAR_NAME -> col.getName();
        case VAR_LABEL -> col.getLabel();
        // var_type is the column's post-load data type (the authoritative DataValueType) mapped to
        // Char/Num. It never consults nativeType — a passive source-format record that must not
        // drive rule logic.
        case VAR_TYPE -> MetadataNormalizer.charOrNum(col.getType());
        // A non-positive declared length is "unspecified" -> missing, matching the provider levels.
        case VAR_LENGTH -> col.getLength() > 0 ? Integer.toString(col.getLength()) : null;
        case VAR_FORMAT -> col.getDisplayFormat();
        case VAR_ORDINAL -> Integer.toString(idx);
        default -> null;
        };
    }


    /**
     * {@code PLAN-corej-engine-pack-l-gaps} P4 (EG-FSC-01, EP-D5):
     * {@code ds_is_nonstandard("DEFINE")} — {@code "true"} / {@code "false"} for the define's own
     * statement, {@code null} (missing) for a dataset it does not declare; every other statement
     * SKIPs the rule with its reason (a 2.0 define, an {@code ItemGroupDef} stating neither
     * attribute, a provider that cannot read them).
     */
    private static @Nullable String defineNonStandard(MetadataProvider provider,
            MetadataAttribute attr, String dataset)
    {
        DefineStandardReference reference = provider.getDefineStandardReference(dataset);
        String reason = reference.unanswerableReason(dataset);
        if (reason != null)
        {
            throw UnusableProviderAnswerException.refusal(attr.functionName(),
                    ProviderNeed.Kind.DEFINE, reason);
        }
        return switch (reference)
        {
        case NON_STANDARD -> "true";
        case STANDARD -> "false";
        default -> null;
        };
    }


    private static @Nullable String readProviderLevel(@Nullable MetadataProvider provider,
            EvaluationContext ctx, MetadataAttribute attr, @Nullable String name,
            MetadataLevel level, String providerKey, @Nullable String joinedDataset)
    {
        // Provider absent ⇒ missing, matching the *_variable_* / *_dataset_* operands this family
        // replaces (those resolve to null when their level's provider is not configured).
        if (provider == null)
        {
            return null;
        }
        Map<String, String> meta;
        if (attr.scope() == MetadataAttribute.Scope.DATASET)
        {
            String dataset = name != null ? name : ctx.getDomainName();
            if (dataset == null)
            {
                return null;
            }
            if (attr == MetadataAttribute.DS_SUBCLASS)
            {
                // PLAN-corej-engine-followups-0e EF5 (a): the define's OWN declared def:SubClass
                // list (no library fallback, no structure precondition), through the list channel
                // — null for a dataset the define does not know (decoded to [] by the list
                // channel, as every list accessor), "[]" for a declared dataset without a
                // subclass. DEFINE only (the level mask).
                List<String> declared = provider.getDefineDeclaredSubClasses(dataset);
                return declared == null ? null : DefineMetadataListCodec.encode(declared);
            }
            if (attr == MetadataAttribute.DS_IS_NONSTANDARD)
            {
                return defineNonStandard(provider, attr, dataset);
            }
            meta = provider.getDatasetMetadata(dataset); // tier 1 — the name
            // Fix #370 — the CDISC Library publishes DOMAINS, never the sponsor's split-member file
            // names, so "unknown here" means "that name is not a standard dataset" and never "this
            // dataset has no metadata": measured, 409 SDTM/SEND library datasets, 0 without a
            // label. Falling back therefore cannot mask a real "the Library says this dataset has
            // no label", because no such case exists.
            //
            // ⚠⚠ LIBRARY ONLY. A Define-XML declares one ItemGroupDef per dataset FILE, split
            // members included, so the member name is the CORRECT key at DEFINE; a fallback there
            // would answer a split member from its PARENT's declaration and make FDA-SD1325 /
            // PMDA-SD1325 (`ds_label("DATA") != ds_label("DEFINE")`) fire on conforming data.
            //
            // ⚠ The level is a PROXY for "this provider is domain-keyed", and the proxy is not
            // exact. StudyValidationService.buildProvider returns a study-backed
            // `MetadataLibraryProvider(studyLib)` — member-name-keyed — for an UNKNOWN standard
            // (pre-P4 the API builder did the same with no access). Those runs are NOT degraded, so
            // `Fix #369`'s `libraryAnswerable` gate (RuleRunner, "LIBRARY-level metadata may not
            // be answered from a non-library source") does not skip them, and tier 2 could answer
            // a split member from the define's parent declaration. It cannot move a finding today
            // (zero corpus rules read this leg), and the exact gate is a provider-provenance
            // capability that does not exist on MetadataProvider. FILED, not fixed here.
            //
            // ⚑ `name == null` guards it: an explicit ds_label("AE", "LIBRARY") names the dataset
            // the author wants, and second-guessing that would be wrong.
            if (unknownDataset(meta) && level == MetadataLevel.LIBRARY && name == null)
            {
                meta = libraryDomainFallback(provider, ctx.getTable(), dataset);
            }
            // ⛔⛔ Fix #376 — `Fix #370` correction 3 ("never hand back a TEMPLATE as though it
            // were a value") was enforced inside tier 3 only, so it did not hold for the one shape
            // that reaches the Library's templated `SUPPQUAL` label WITHOUT going through tier 3:
            // a sponsor's COMBINED supplemental file, literally named `SUPPQUAL`, which tier 1
            // resolves by name. It answered ds_label("LIBRARY") with the literal
            // "Supplemental Qualifiers for [domain name]" — and tier 3's substitution is not the
            // remedy either, because a combined file has MANY parents and row 0's RDOMAIN would
            // name exactly one of them ("…for AE" on a file holding AE + DM + LB qualifiers), a
            // wrong-dataset answer of the kind correction 2 already refused for `SUPP--`.
            // ⇒ the ruling is level-wide, so enforce it level-wide: drop the templated key and let
            // the accessor keep its documented "null = could not resolve". The non-templated keys
            // (className, datasetStructure) still answer, exactly as in tier 3.
            if (level == MetadataLevel.LIBRARY)
            {
                meta = withoutTemplates(meta);
            }
        }
        else
        {
            // Fix #373 — the VARIABLE-scope twin of Fix #370's dataset leg. `ctx.getDomainName()`
            // is
            // the MEMBER name, and `MetadataLibraryProvider.getVariableMetadata` is keyed by it:
            // leg
            // 1 (`findColumn` → `library.getDataTable(member)`) misses for a split member because
            // the CDISC Library publishes DOMAINS, never the sponsor's split-member file names, and
            // leg 2 (`buildResolvedSdtm`) has no split-member tier, so `qsco` / `QS1` / `LB1` reach
            // its step 2 as themselves.
            //
            // ⭐ MEASURED, twice, and it settles what the previous comment here got wrong: the
            // result is NULL, not a plausible-but-wrong value. `CustomDomainClassDetector`
            // prefixes its topic-variable probes with the string it is passed, so for `qsco` it
            // looks for `QSCOTESTCD` while a real QS split member carries `QSTESTCD` — the sniffer
            // misses for the same reason the domain lookup missed. Confirmed on a PRODUCT-BACKED
            // provider (sdtmig 3-4 + sdtmct-2024-09-27), not just a product-less one:
            // `qsco`/`QS1`/`LB1`/`APMH1` return null for var_label/type/role/core.
            // ⇒ the fix is null → value: findings APPEAR. ⚠ They can also DISAPPEAR, because a null
            // read is not silence — it compares as "" (`Primitives.equality` ends
            // `negate != equal`, no null propagation), so an UNGUARDED `!=` against a LIBRARY read
            // fires today and goes quiet once the read resolves. `CDISC-SEND-0005` is exactly that
            // shape.
            //
            // ⭐ PLAN-library-var-custom-domains — the same shape on a dataset whose domain the
            // run's IG does NOT define (a sponsor domain; SENDIG-AR 1.0's and SENDIG-DART 1.1's
            // left-out SEND domains): no domain-keyed tier can answer it, so SEND-0005 reported
            // every Define-declared variable and the type / role rules passed silently. The
            // helper's last tier (libraryVariableMetadata, tier 4) serves the scope class's model
            // row there — name, type and role, never a label.
            //
            // ⚠⚠ LIBRARY ONLY, and enforced by the level check below rather than inside the
            // provider: a Define-XML declares one ItemGroupDef per dataset FILE, split members
            // included, so the member name is the CORRECT key at DEFINE.
            // W3d: a qualified name reads the JOINED dataset's published metadata (N13) — its
            // member name as the key, its own table for the Library's domain fallback.
            String domain = joinedDataset != null ? joinedDataset : ctx.getDomainName();
            if (domain == null || name == null)
            {
                return null;
            }
            IDataTable member = ctx.getTable();
            if (joinedDataset != null && level == MetadataLevel.LIBRARY)
            {
                member = net.cumba.corej.core.exec.SplitDomainResolution.resolveTableOrThrow(
                        ctx.getDatasetResolver(), joinedDataset, ctx.getRuleId());
                if (member == null)
                {
                    return null;
                }
            }
            net.cumba.corej.core.exec.CdashPlacement placed = null;
            String placedDomain = null;
            if (level == MetadataLevel.LIBRARY && member != null)
            {
                // PLAN-corej-engine-cdash-metadata C-8b: a CDASH provider has no field table for a
                // scenario-only domain (or one its IG does not define), so a LIBRARY variable read
                // there SKIPs with the reason instead of reading as "not in the IG" (null).
                // PLAN-corej-engine-cdash-scenarios DS-D14: the member's own placement (its
                // declaration, else its columns) lifts that refusal when it is placed in exactly
                // one of the domain's scenarios — whose field then answers the read
                String cdiscDomain = CdiscDomainResolver.cdiscDomainOf(member);
                // Pack review M3: the placement is memoised per table in the run's cache, and the
                // unplaced refusal is asked only of a dataset placed in a scenario (a placed read
                // that did not refuse with nothing placed is the unplaced read, which answered)
                net.cumba.corej.core.exec.CdashPlacement placement = net.cumba.corej.core.exec.ListFunctionSupport
                        .placementOf(ctx, member, cdiscDomain, provider);
                String refusal = provider.libraryReadRefusal(
                        net.cumba.corej.core.exec.LibraryRead.DOMAIN_FIELDS, cdiscDomain,
                        placement);
                if (refusal != null)
                {
                    throw UnusableProviderAnswerException.refusal(attr.functionName(),
                            ProviderNeed.Kind.LIBRARY, refusal);
                }
                if (!placement.placed().isEmpty() && provider.libraryReadRefusal(
                        net.cumba.corej.core.exec.LibraryRead.DOMAIN_FIELDS, cdiscDomain) != null)
                {
                    placed = placement;
                    placedDomain = cdiscDomain;
                }
            }
            if (placed != null && placedDomain != null)
            {
                meta = provider.getVariableMetadata(placedDomain, name, placed);
            }
            else
            {
                meta = level == MetadataLevel.LIBRARY
                        ? libraryVariableMetadata(provider, ctx.getDefineProvider(), member,
                                ctx.getDatasetResolver(), domain, name)
                        : provider.getVariableMetadata(domain, name);
            }
            // F-corej-ct-02 (define-ct plan P1): a variable WITH a bound library codelist whose
            // extensibility did not resolve must not read as absent — `null == false` is false, so
            // every shipped `var_codelist_extensible("LIBRARY") == false` guard would quietly
            // no-fire and wrong CT would look like a clean run. The provider emits `codelist`
            // unconditionally and `codelist_extensible` only when the codelist resolved, so
            // "codelist present, codelist_extensible absent" is the unresolvable signature.
            // RuleRunner's terminal catch turns this into a rule-level SKIPPED with the reason.
            // (A variable with no codelist at all stays absent → no-fire, correct per D4.)
            if (attr == MetadataAttribute.VAR_CODELIST_EXTENSIBLE && level == MetadataLevel.LIBRARY
                    && meta != null && meta.get(attr.providerKey()) == null
                    && meta.get("codelist") != null)
            {
                throw new UnresolvableCodelistException(domain, name, meta.get("codelist"));
            }
        }
        return meta != null ? meta.get(providerKey) : null;
    }


    /**
     * <b>Fix #373</b> — the VARIABLE-scope twin of {@link #libraryDomainFallback}: ask the CDISC
     * Library about {@code member}, falling back to the member's CDISC domain when it answers
     * nothing.
     *
     * <p>
     * ⚠⚠ <b>LIBRARY ONLY.</b> Call this from LIBRARY-level sites and nowhere else — the DEFINE
     * providers are member-keyed <em>by design</em> (one {@code ItemGroupDef} per dataset FILE), so
     * the same fallback there would answer a split member from its PARENT's declaration.
     * </p>
     *
     * <p>
     * ⭐⭐ <b>The retry predicate is the design, and "empty" is the deliberate choice.</b> A split
     * member returns an EMPTY map (measured: {@code qsco}, {@code QS1}, {@code LB1},
     * {@code APMH1}), so the retry fires for exactly those. A {@code SUPP--}/{@code SQ--}/
     * {@code AP--} member returns a NON-empty map from leg 2, so the retry does <b>not</b> fire for
     * them — which is correct, because their own defect (leg 2 carries no codelist family) is fixed
     * inside {@code MetadataLibraryProvider} instead, where the canonical name is known. Resolving
     * them here would be actively wrong for SUPP: a supplemental dataset has no {@code DOMAIN}
     * column, so {@code cdiscDomainOf} could not answer it correctly anyway.
     * </p>
     *
     * <p>
     * ⚑ A dataset-LEVEL predicate ({@code getDatasetMetadata(member).isEmpty()}) was tried first
     * and measurably fails: the Library knows only canonical names, so it reports {@code SUPPAE},
     * {@code APAE} and {@code qsco} alike as unknown and cannot tell them apart.
     * </p>
     *
     * <p>
     * ⭐⭐ <b>TIER 1 WINNING IS LOAD-BEARING, not an optimisation.</b> Two shapes depend on it: (a)
     * {@code StudyValidationService.buildProvider}'s UNKNOWN-standard branch returns a
     * <em>study-backed</em> {@code MetadataLibraryProvider}, which is member-keyed — tier 1 is the
     * only correct answer there; (b) a {@code SUPPAE} table that happens to carry a {@code DOMAIN}
     * cell would resolve to {@code AE} under tier 2 and lose {@code RDOMAIN} / {@code QEVAL}
     * entirely. Reversing the order compiles and passes most tests, so it is pinned deliberately by
     * {@code tierOneWins_evenWhenATableCouldResolveADomain}.
     * </p>
     *
     * <p>
     * ⚑ {@code cdiscDomainOf} reads the row-0 {@code DOMAIN} cell first, then
     * {@code SplitDatasets.unsplitName}, then the raw name — so {@code APMH1} resolves whether its
     * {@code DOMAIN} cell says {@code MH} or the name has to be unsplit, and no AP strip is
     * involved. {@code APMH1} is the case a naive fix silently misses.
     * </p>
     *
     * <p>
     * ⭐ <b>Tier 4 — {@code PLAN-library-var-custom-domains}.</b> When tiers 1–3 all miss and the
     * dataset is in hand, the provider is asked
     * {@link MetadataProvider#getIgAbsentVariableMetadata} with tier 2's key: for a dataset whose
     * domain the run's IG does not define it serves the model row of the class the scope matcher
     * gives the dataset — {@code name}, {@code simpleDatatype} and {@code role} only; when that
     * walk returns no row, the model's own definition of the dataset ({@code DI}, {@code SV},
     * {@code APRELSUB}, …; {@code PLAN-send-base-ig-view} {@code B-MD}). The SEND domains SENDIG-AR
     * / -DART leave out no longer reach this tier: the base-IG view gives the run's IG those
     * datasets, so tiers 1–3 answer them — unless the store lacks the base SENDIG, which is a
     * WARNING at provider open and the old behaviour (those domains stay on this tier's model
     * answer). It is LAST, so it never pre-empts an answer tiers 1–3 give, and it is not asked at
     * all when one of them answered (a class walk per read would otherwise be spent on every IG
     * variable).
     * </p>
     *
     * @param provider
     *            the LIBRARY provider
     * @param table
     *            the dataset, or {@code null} (then tiers 2 and 4 cannot run)
     * @param resolver
     *            the run's dataset resolver — tier 4 classifies an {@code AP--} dataset by its
     *            parent through it, exactly as the scope matcher does
     * @param member
     *            the dataset's member name
     * @param variable
     *            the variable name
     * @return the answer of the first tier that has one, else an empty map; never {@code null}
     */
    public static Map<String, String> libraryVariableMetadata(MetadataProvider provider,
            @Nullable IDataTable table, DatasetResolver resolver, String member, String variable)
    {
        return libraryVariableMetadata(provider, null, table, resolver, member, variable);
    }


    /**
     * As
     * {@link #libraryVariableMetadata(MetadataProvider, IDataTable, DatasetResolver, String, String)},
     * with the run's DEFINE provider so <b>tier 0</b> — the structure-keyed read of
     * {@code PLAN-library-template-label-resolution} — detects the dataset's ADaM structures the
     * way the {@code Scope.Data_Structures} gate does ({@link AdamStructureContext}: the Define-XML
     * declaration first, then the library's, then the column heuristic). Tier 0 runs only for a
     * structure-keyed provider ({@link MetadataProvider#supportsStructureKeyedVariables()}) with
     * the dataset in hand, and it is FIRST: for an ADaM run the member name reaches the library
     * only when the dataset is named after a structure, so tiers 1–4 are what tier 0 falls back to,
     * never what pre-empts it.
     *
     * @param define
     *            the run's DEFINE provider, or {@code null} when the run has none
     */
    public static Map<String, String> libraryVariableMetadata(MetadataProvider provider,
            @Nullable MetadataProvider define, @Nullable IDataTable table, DatasetResolver resolver,
            String member, String variable)
    {
        if (table != null && provider.supportsStructureKeyedVariables())
        {
            // T2 review M2: memoised for the dataset in hand — this runs once per (rule, column)
            AdamStructureContext.Detected detected = AdamStructureContext
                    .detectMemoised(table.getMetaData(), define, provider);
            Map<String, String> byStructure = provider.getVariableMetadata(table,
                    detected.structures(), detected.subclasses(), member, variable);
            if (byStructure != null && !byStructure.isEmpty())
            {
                return byStructure; // tier 0 — the structure-keyed read
            }
        }
        Map<String, String> byMember = provider.getVariableMetadata(member, variable);
        if (byMember != null && !byMember.isEmpty())
        {
            return byMember; // tier 1 — the member name, and it WINS (see the javadoc)
        }
        String domain = libraryVariableDomain(table, member);
        if (!domain.equals(member))
        {
            Map<String, String> byDomain = provider.getVariableMetadata(domain, variable);
            if (byDomain != null && !byDomain.isEmpty())
            {
                return byDomain; // tier 2 — the CDISC domain, AP prefix preserved
            }
            // ⚑ Tier 3 — the SAME domain with the AP prefix dropped. Tier 2 keeps the prefix so a
            // PRODUCT-BACKED provider can run its AP shim (see libraryVariableDomain), but a
            // product-LESS one — a degraded or Define-only run — has no algorithm-B leg at all, so
            // it can only answer the bare domain that its library actually publishes. Asking the
            // richer key first and the plainer key second serves both without a provider check.
            String bare = withoutApPrefix(domain);
            if (!bare.equals(domain))
            {
                Map<String, String> byBare = provider.getVariableMetadata(bare, variable);
                if (byBare != null && !byBare.isEmpty())
                {
                    return byBare;
                }
            }
        }
        if (table != null)
        {
            // Tier 4 — a domain the run's IG does not define: the scope class's model row
            // (PLAN-library-var-custom-domains; see the javadoc).
            Map<String, String> igAbsent = provider.getIgAbsentVariableMetadata(table, resolver,
                    domain, variable);
            if (igAbsent != null && !igAbsent.isEmpty())
            {
                return igAbsent;
            }
        }
        // ⚑ Never null, although `getVariableMetadata` is contracted to return an empty map and a
        // null answer is tolerated on the way IN (a provider implemented outside this module, or a
        // test double). This method is declared non-null and public; returning the provider's null
        // straight through would break that contract for the next caller.
        return Map.of();
    }


    /** {@code APMH} → {@code MH}; anything not AP-prefixed is returned unchanged. */
    private static String withoutApPrefix(String name)
    {
        return isApPrefixed(name) ? name.substring(2) : name;
    }


    /**
     * <b>Fix #373</b> — the key tier 2 of {@link #libraryVariableMetadata} uses, exposed separately
     * for {@code library_variable_code_pair_matches}, which needs the SAME key for three
     * {@code getCodelistCodeMap} lookups and must not re-probe between them. Returns {@code member}
     * unchanged when nothing better resolves, so callers can compare by identity to detect "no
     * fallback available".
     */
    static String libraryVariableDomain(@Nullable IDataTable table, String member)
    {
        // ⚑ CdiscDomainResolver.cdiscDomainOf documents "may be null (returns empty string)" and
        // its body checks for it, but its parameter is not annotated @Nullable — so NullAway
        // rejects the call. Guarded here rather than widening that signature, which is outside this
        // fix's scope (drift, surfaced in the plan's fix ledger).
        if (table == null)
        {
            return member;
        }
        String domain = CdiscDomainResolver.cdiscDomainOf(table);
        if (domain.isEmpty())
        {
            return member;
        }
        // ⛔⛔ An AP-- member's Library key must KEEP its AP prefix. `cdiscDomainOf` prefers the
        // row-0 DOMAIN cell, which on a conforming AP dataset holds the RELATED domain code (MH for
        // APMH1) — but the AP shim lives on the AP-prefixed key: `buildResolvedSdtm` strips the
        // prefix ITSELF and sets `addAP`, which merges the ASSOCIATED PERSONS identifiers (APID,
        // RSUBJID, SREL). Handing the provider the bare domain code skips that merge, so those
        // three variables resolve to NOTHING on APMH1 while resolving fine on an unsplit APMH —
        // i.e. the better-populated dataset would get the worse answer.
        // ⚑ Re-prefixing is enough because tier 2 only runs after tier 1 missed, and the resolver
        // strips AP again on the way in. Found by the Fix #373 code review; the original fix
        // handled APMH1's parent-domain variables (MHTERM) and silently lost the AP-shim ones.
        if (isApPrefixed(member) && !isApPrefixed(domain))
        {
            return "AP" + domain;
        }
        return domain;
    }


    /** {@code AP} + at least one more character — the shape {@code buildResolvedSdtm} strips. */
    private static boolean isApPrefixed(String name)
    {
        return name.length() > 2 && name.regionMatches(true, 0, "AP", 0, 2);
    }


    /**
     * Whether a {@code getDatasetMetadata} answer means <em>"this provider does not know that
     * dataset"</em>.
     *
     * <p>
     * ⛔⛔ <b>The contract is an EMPTY MAP, not {@code null}</b> —
     * {@link MetadataProvider#getDatasetMetadata} says <em>"or empty map if unknown"</em>, and
     * every shipped implementation honours it: {@code MetadataLibraryProvider} returns
     * {@code Map.of()} for a domain the library has no data table for, as does the rule-test
     * {@code MapBackedLibraryMetadataProvider}. A {@code meta == null} test would therefore make
     * the whole {@code Fix #370} fallback <b>inert in production and in the .cdt suites</b>, while
     * a null-returning unit-test stub kept its tests green — the exact shape of the
     * {@code Fix #369} no-op. {@code null} is still accepted, because the interface is
     * implementable outside this module.
     * </p>
     */
    private static boolean unknownDataset(@Nullable Map<String, String> meta)
    {
        return meta == null || meta.isEmpty();
    }


    /**
     * <b>Fix #376</b> — the metadata map with every <b>templated</b> value dropped, applied to
     * every LIBRARY-level DATASET answer regardless of which tier produced it.
     *
     * <p>
     * {@code Fix #370} correction 3 ruled that a bracketed token is a template and must never be
     * returned as if it were a value, but enforced it inside {@link #suppQualMetadata} (tier 3)
     * alone. A combined {@code SUPPQUAL} file resolves at <b>tier 1</b>, by name, and so bypassed
     * it. The ruling is about what the accessor may return, not about how it got there.
     * </p>
     *
     * <p>
     * ⚑ Tier 3 keeps its own {@code removeIf} — it strips <em>after</em> substituting, so it must
     * run there; this pass is then idempotent for tier 3 and is the only guard for tiers 1 and 2. ⚑
     * The map is copied only when something is actually templated, which is the rare case:
     * {@code SUPPQUAL} is the only templated dataset label the Library is <b>known</b> to publish
     * ({@code Fix #370} measured its two spellings across 7 products). ⚠ That is not an exhaustive
     * placeholder census, and this guard deliberately does not need one — it drops whatever carries
     * a bracketed token, whichever dataset it came from.
     * </p>
     *
     * @param meta
     *            the tier's answer; {@code null} and empty are both "no answer"
     * @return {@code meta} itself when nothing is templated, otherwise an unmodifiable copy without
     *         the templated keys — possibly empty, which {@link #unknownDataset} and the caller's
     *         {@code meta.get(...)} both already read as "no answer"
     */
    private static Map<String, String> withoutTemplates(@Nullable Map<String, String> meta)
    {
        if (meta == null || meta.isEmpty())
        {
            return Map.of();
        }
        boolean templated = false;
        for (String value : meta.values())
        {
            if (value != null && BRACKETED_TOKEN.matcher(value).find())
            {
                templated = true;
                break;
            }
        }
        if (!templated)
        {
            return meta;
        }
        Map<String, String> out = new LinkedHashMap<>(meta);
        out.values().removeIf(v -> v == null || BRACKETED_TOKEN.matcher(v).find());
        return Collections.unmodifiableMap(out);
    }


    /**
     * <b>Fix #370</b> — the LIBRARY-only fallback for a dataset name the CDISC Library does not
     * publish, applied after the name leg (tier 1) has missed.
     *
     * <ol>
     * <li><b>Tier 2 — the CDISC domain</b>, resolved by {@link CdiscDomainResolver#cdiscDomainOf}:
     * <em>exactly</em> the resolution the retired {@code domain_label()} operation used. ⚠
     * Deliberately <b>not</b> {@code DatasetIdentity.unsplitNameFromData} — the two differ for a
     * dataset with no {@code DOMAIN} column or no rows, and identical resolution is what made
     * retiring {@code domain_label()} onto this accessor (<b>Fix #371</b>) a refactor rather than a
     * behaviour change hiding inside a cleanup. ⚑ {@code domain_label()} and its
     * {@code DOMAIN_LABEL} operation arm no longer exist; this accessor is the only dataset-label
     * read left.</li>
     * <li><b>Tier 3 — {@code SUPP--} / {@code SQ--} → {@code SUPPQUAL}</b>, with the label template
     * substituted from {@code RDOMAIN}; see {@link #suppQualMetadata}.</li>
     * </ol>
     *
     * @return the resolved metadata, or an empty map when no tier answers (a genuinely custom
     *         domain, or an {@code AP--} dataset — see the class-level note in the plan: Associated
     *         Persons datasets live in a separate product this rule never declares, so all three
     *         tiers miss by design and the accessor keeps returning {@code null}).
     */
    private static Map<String, String> libraryDomainFallback(MetadataProvider provider,
            IDataTable table, String dataset)
    {
        // ⚠⚠ A supplemental dataset is answered by SUPPQUAL or NOT AT ALL — tier 2 is not tried
        // for it, and not tried after tier 3 declines either.
        //
        // ⭐ The reason is the STANDARD's own variable list, not a preference. Measured against the
        // Library cache: SUPPQUAL publishes STUDYID, RDOMAIN, USUBJID, IDVAR, IDVARVAL, QNAM,
        // QLABEL, QVAL, QORIG, QEVAL (sdtmig 3-1-2; sendig 3-0 adds POOLID) — `RDOMAIN`, and
        // **no `DOMAIN` at all**. Owner-confirmed 2026-08-27: *"The SUPP--/SQ-- should not have a
        // DOMAIN variable, it should have RDOMAIN."*
        // ⇒ `cdiscDomainOf` reads the row-0 `DOMAIN` cell first, so ordering tier 2 ahead of tier 3
        // would resolve a supplemental dataset from a column the standard does not define for it —
        // deriving a label from a variable that should not be there. A `SUPPAE` carrying
        // `DOMAIN=AE` would answer "Adverse Events" instead of "Supplemental Qualifiers for AE".
        // The SUPP/SQ prefix and `RDOMAIN` are the two things that ARE part of a supplemental
        // dataset's published shape, so those — and only those — decide it.
        //
        // ⚠ This is the one point where this accessor and `domain_label()` disagree, so retiring
        // `domain_label()` onto it is a pure refactor everywhere EXCEPT that non-conforming shape.
        if (isSupplementalName(dataset))
        {
            return suppQualMetadata(provider, table);
        }
        String domain = CdiscDomainResolver.cdiscDomainOf(table);
        // ⚑ `!domain.equals(dataset)` is an OPTIMISATION, not a correctness guard: re-asking the
        // provider with the key that just missed returns the same empty map. It reads like a guard,
        // so it is worth saying that nothing depends on it.
        if (!domain.isEmpty() && !domain.equals(dataset))
        {
            Map<String, String> byDomain = provider.getDatasetMetadata(domain);
            if (!unknownDataset(byDomain))
            {
                return byDomain;
            }
        }
        return Map.of();
    }


    /**
     * Whether the dataset name is a supplemental-qualifiers one. The {@code length() > 2} bound is
     * {@code MetadataLibraryProvider.buildResolvedSdtm}'s own step-1 test, reused rather than
     * re-invented so a bare {@code SQ} or a two-character sponsor name is not swept in by the short
     * {@code SQ} prefix.
     */
    private static boolean isSupplementalName(String dataset)
    {
        String upper = dataset.toUpperCase(Locale.ROOT);
        return upper.length() > 2 && (upper.startsWith("SUPP") || upper.startsWith("SQ"));
    }


    /**
     * <b>Fix #370</b> tier 3 — the CDISC Library publishes exactly <b>one</b> supplemental dataset,
     * {@code SUPPQUAL} (SDTMIG 3-4: 63 datasets, one of them supplemental, class
     * {@code Relationship}); there is no {@code SUPPAE}, {@code SUPPLB} or {@code SQAPAE}. Its
     * label is a <b>template</b>, so a {@code SUPP--}/{@code SQ--} dataset is mapped onto it and
     * the placeholder substituted with the parent domain read from {@code RDOMAIN} — yielding
     * {@code "Supplemental Qualifiers for AE"} for {@code SUPPAE}, which is SDTMIG's own convention
     * for the real dataset label.
     *
     * <p>
     * ⚑ {@code SUPPAE} is <em>not</em> a "letter split": {@code SplitDatasets.isSuppLetterSplit}
     * requires length 7–11, so {@code unsplitName("SUPPAE")} (6 chars) returns {@code SUPPAE}
     * unchanged while {@code SUPPLBHM} (8) becomes {@code SUPPLBH}. Neither is in the Library, so
     * this tier keys off the {@code SUPP}/{@code SQ} <b>prefix</b> and both reach it.
     * </p>
     *
     * @return the substituted {@code SUPPQUAL} metadata, or an <b>empty map</b> when the Library
     *         publishes no {@code SUPPQUAL} or nothing survives the template check below — which
     *         {@link #unknownDataset} and the caller's {@code meta.get(...)} both already read as
     *         "no answer", so there is deliberately no separate {@code null} signal to get wrong.
     */
    private static Map<String, String> suppQualMetadata(MetadataProvider provider, IDataTable table)
    {
        Map<String, String> supp = provider.getDatasetMetadata("SUPPQUAL");
        if (unknownDataset(supp))
        {
            return Map.of();
        }
        Map<String, String> out = new LinkedHashMap<>(supp);
        // The contract builds this map with putIfPresent, so an in-repo provider never yields a
        // null value; an out-of-repo one could, and the map is walked wholesale.
        out.values().removeIf(Objects::isNull);
        String parent = DatasetIdentity.firstRowValue(table, "RDOMAIN");
        if (parent != null)
        {
            out.replaceAll((_, v) -> substitutePlaceholder(v, parent));
        }
        // ⛔⛔ NEVER hand back a TEMPLATE as though it were a value: a 0-row or RDOMAIN-less SUPPAE
        // would answer ds_label("LIBRARY") with the literal "Supplemental Qualifiers for [domain
        // name]". The level-wide withoutTemplates drop every LIBRARY answer takes after this
        // removes a still-bracketed value (the key's documented "null = could not resolve"),
        // including a CDISC reword substitutePlaceholder has already WARNED about; a second
        // drop here was redundant (CJ-2 C45).
        return Collections.unmodifiableMap(out);
    }


    /**
     * Test seam — clears the once-per-label ledger behind {@link #substitutePlaceholder}'s WARNING
     * so a second run in the same JVM observes the first warning again. Without it the "warns
     * exactly once" assertion depends on JVM-global state and turns into a confusing flake under
     * surefire reruns or a {@code @RepeatedTest}.
     */
    static void resetPlaceholderWarnings()
    {
        WARNED_TEMPLATE_LABELS.clear();
    }


    /**
     * Substitutes {@link #DOMAIN_NAME_PLACEHOLDER} in one {@code SUPPQUAL} metadata value with the
     * parent domain, and — when the value carries a bracketed token the placeholder did <b>not</b>
     * match — logs the one WARNING that makes a CDISC reword visible instead of silent.
     *
     * <p>
     * ⚑ This is the lesson {@code Fix #369} cost two cycles to learn, applied prophylactically: a
     * lookup that returns something plausible when it has actually stopped working is worse than
     * one that fails. The value is still returned and the run is not failed — the warning is the
     * signal, not the policy.
     * </p>
     */
    private static String substitutePlaceholder(String value, String parent)
    {
        Matcher matcher = DOMAIN_NAME_PLACEHOLDER.matcher(value);
        if (matcher.find())
        {
            return matcher.reset().replaceAll(Matcher.quoteReplacement(parent));
        }
        if (BRACKETED_TOKEN.matcher(value).find() && WARNED_TEMPLATE_LABELS.add(value))
        {
            LOGGER.log(System.Logger.Level.WARNING,
                    "Fix #370: a CDISC Library SUPPQUAL metadata value carries a bracketed token "
                            + "that the [domain name] placeholder does not match: \"{0}\". The "
                            + "SUPP--/SQ-- label tier is INERT for it and ds_label(\"LIBRARY\") "
                            + "returns the raw template. Update DOMAIN_NAME_PLACEHOLDER in "
                            + "ExprCompiler.",
                    value);
        }
        return value;
    }

    // ---------------------------------------------------------------------
    // Eval-time operand resolution helpers (mirror ValueResolver / forEachValue)
    // ---------------------------------------------------------------------


    private static Vector dottedVector(EvaluationContext ctx, int rowCount, String name)
    {
        int dot = name.indexOf('.');
        String ds = name.substring(0, dot);
        String col = name.substring(dot + 1);
        if ("_matched_".equals(col))
        {
            // The join-match flag is a boolean CONDITION (spec §3.3, D88b: `not AE._matched_`
            // needs no comparison) — never a value operand. Without this guard the flag would
            // silently read as an absent joined column and every comparison over it would yield
            // nothing. Fail loud instead; stage A rejects the shape at load for corpus rules.
            throw new RuleDefinitionException(name + " is a boolean condition, not a value — "
                    + "write it bare (e.g. `not " + name + "`), never in a comparison");
        }
        JoinLookup lookup = ctx.joins().get(ds);
        if (lookup == null)
        {
            // ⭐⭐ D72a-1 — "no joined dataset" is one of the three not-supplied cases and takes
            // the same type-derived default as the other two, read off the RULE's expectation for
            // the operand's FULL dotted name. This is the AUTHORED form of the shape
            // substitutedScalarCell handles through dottedNotSuppliedDefault (read its javadoc for
            // the ruling and the D96a reconciliation); the eligibility, the set and the two values
            // are deliberately the same, because the `${…}` form of an operand must not hold a
            // different idea of "the variable is not supplied" from the authored form.
            //
            // ⚠ THIS IS THE OWNER'S OWN EXAMPLE'S SITE: `DM.AGE > 30` with DM not joined lands
            // here, so the all-"" this answered unconditionally was exactly the answer the ruling
            // calls wrong. The char arm is unchanged, which is what keeps D96a closed.
            return ctx.getNumericExpectedColumns().contains(name) ? ALL_MISSING
                    : ConstVector.of("");
        }
        // Shape 1 (PLAN-joined-column-typing): publish the foreign column's real declared type and
        // resolve through the typed accessor. D1: the type comes from the JoinLookup's own foreign
        // metadata, never from re-resolving the table -- SplitDomainResolution.resolveTableOrThrow
        // THROWS on an un-unionable split domain, which would turn today's silent null into a rule
        // ERROR on shipped data, and it is unnecessary because the join map was already built
        // through that resolver.
        // ⭐⭐ §9c dotted parity: the ABSENT-COLUMN arm inside lookupValue owes the same
        // rule-expected default the `lookup == null` arm above answers — a joined variable behaves
        // like a primary one in every respect but the dotted access form, absent ones included.
        // ⛔⛔ Keyed on the FULL DOTTED name, exactly as that arm keys it, and never on `col`: the
        // bare column part is not what TypeExpectations records for a DOTTED_REF, so keying on it
        // would leave the fix silently INERT. Hoisted out of the lambda to read the set once per
        // vector rather than once per row (and to keep it effectively final).
        boolean numericExpected = ctx.getNumericExpectedColumns().contains(name);
        if (lookup.lacksColumnOnEveryRow(col))
        {
            // QNU N12 (D72 / NF §3a): a column the joined dataset does not carry is the AUTHORED
            // absent default, exactly as an absent primary column is (valueRefPlan's fold) and as
            // the `lookup == null` arm above answers — the same constant with the same declared
            // type. The computed vector below would carry the same cells declared MISSING, and
            // date()/time() pass the declared type on: `date(J.X)` and `date(X)` over an absent
            // column were one type apart.
            return numericExpected ? ALL_MISSING : ConstVector.of("");
        }
        // B5 S12 (T14): the gate's blankness exemption asks the SOURCE column through the lookup,
        // never the merged cells (an unmatched row carries the type default, D72a-1).
        // A per-row lookup keeps no memo (PLAN-corej-memory-footprint-followups unit 2): a read
        // costs one lookup of the joined table's own cell, where the memo retained one carrier per
        // row for the whole evaluation. The reader resolves the column once (JoinLookup
        // columnReader: exactly lookupValue's answer for every row).
        java.util.function.LongFunction<IDataValue> read = lookup.columnReader(ctx.getTable(), col,
                numericExpected);
        return ComputedVector.typedLookup(rowCount, lookup.declaredTypeOf(col), read::apply, name,
                () -> lookup.sourceColumnIsBlank(col));
    }


    /**
     * The Vector of the compiled binding {@code name} in {@code run} — {@code null} when the name
     * is not a compiled binding (an operation binding, a builtin, a column). Package-private for
     * the membership arm and the tests.
     */
    static @Nullable Vector boundVector(EvalRun run, String name)
    {
        return run.ctx().getVariables().get(name) instanceof BindingValue binding
                ? binding.vector(run)
                : null;
    }


    /**
     * Whether the string list literal {@code right} ({@link #isAllStringList}) states a character
     * kind to a computed probe exactly as its {@code ==} disjunction does (typed-number terminal
     * review M3, D81): at least one member a plain string literal other than the blank {@code ""}
     * (a blank comparison is never checked, TN-3). A {@code date("…")} / {@code time("…")} member
     * is skipped, not disqualifying (typed-number fold 2, LOW-B): its {@code ==} is the temporal
     * family's, which no computed check reads, but the disjunction's plain {@code == "A"} term
     * still errors — so {@code coalesce(NUMCOL, 0) in ["A", date("2020-01-01")]} errors as
     * {@code … == "A" or … == date("2020-01-01")} does.
     */
    private static boolean isPlainNonBlankStringList(Expr right)
    {
        @SuppressWarnings("unchecked")
        List<Expr> items = (List<Expr>) ((Expr.Lit) right).value();
        for (Expr item : items)
        {
            if (temporalConversionOf(item) == null
                    && (!(item instanceof Expr.Lit lit) || !"".equals(lit.value())))
            {
                return true;
            }
        }
        return false;
    }


    /**
     * Whether {@code right} is a non-empty list literal of string literals only — the shape that
     * states a character expectation for the Phase 3 membership gate.
     */
    private static boolean isAllStringList(Expr right)
    {
        if (!(right instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.LIST)
        {
            return false;
        }
        @SuppressWarnings("unchecked")
        List<Expr> items = (List<Expr>) lit.value();
        if (items.isEmpty())
        {
            return false;
        }
        for (Expr item : items)
        {
            // ⭐ Review round 1, finding 4: a member written `date("2020-01-01")` is a STRING
            // member for gating purposes. `setTerm` strips the temporal conversion when it builds
            // the set, so the two spellings produce the IDENTICAL member text — and before this,
            // only the bare one reached `requireCharacterRead`. A numeric probe therefore errored
            // on `X in ["2020-01-01"]` and silently text-compared on `X in [date("2020-01-01")]`,
            // one spelling apart. The gate must see what the set builder sees.
            Expr member = temporalConversionOf(item) != null ? ((Expr.Call) item).args().get(0)
                    : item;
            if (!(member instanceof Expr.Lit m) || m.kind() != Expr.LitKind.STRING)
            {
                return false;
            }
        }
        return true;
    }


    /**
     * Phase 9b (decision D2): classifies a membership <b>list literal</b> by member type. Returns
     * the parsed {@code Set<Double>} of members when EVERY member is a numeric literal (all-numeric
     * ⇒ numeric membership), {@code null} when no member is numeric (all-string ⇒ textual
     * membership, the existing {@link #buildSet} path), and throws a
     * {@link RuleDefinitionException} when the list MIXES at least one numeric and at least one
     * non-numeric member. Any non-list RHS (a scalar literal, a {@code $}-variable list, a
     * {@code ${*}} wildcard) returns {@code null} so the textual path runs — only a static list
     * literal is numeric-classified.
     *
     * <p>
     * "Numeric member" is exactly an {@code Expr.Lit} of kind {@link Expr.LitKind#NUMBER}; "non-
     * numeric" is any other member (a {@code STRING}/{@code BOOL} literal, or a call such as the
     * {@code upper(...)} of an author-written fold — a plain function since SVY OQ6). This is the
     * same classification the retired legacy fold applied over the source JSON-array nodes
     * ({@code JsonNode.isNumber()} vs not), kept so the shipped corpus's verdicts (15 all-integer
     * lists) did not move when the fold went.
     * </p>
     */
    private static @Nullable Set<Double> numericMemberSet(Expr right)
    {
        if (!(right instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.LIST)
        {
            return null;
        }
        @SuppressWarnings("unchecked")
        List<Expr> items = (List<Expr>) lit.value();
        boolean anyNumeric = false;
        boolean anyNonNumeric = false;
        for (Expr item : items)
        {
            if (item instanceof Expr.Lit m && m.kind() == Expr.LitKind.NUMBER)
            {
                anyNumeric = true;
            }
            else
            {
                anyNonNumeric = true;
            }
        }
        if (anyNumeric && anyNonNumeric)
        {
            throw new RuleDefinitionException("membership list mixes numeric and string members");
        }
        if (!anyNumeric)
        {
            return null; // all-string (or empty) — textual membership
        }
        Set<Double> members = LinkedHashSet.newLinkedHashSet(items.size());
        for (Expr item : items)
        {
            members.add((Double) ((Expr.Lit) item).value());
        }
        return members;
    }


    private static Primitives.MemberSet buildSet(EvalRun run, Expr right)
    {
        if (right instanceof Expr.Lit lit)
        {
            // An authored literal has no spelling for a missing member, so every member is
            // present — stated by the factory rather than left to the reader.
            return Primitives.MemberSet.ofStrings(literalMembers(lit));
        }
        if (right instanceof Expr.Ref ref)
        {
            Object var = definedVariable(run.ctx(), ref.name());
            // Follow the $-reference contract so the
            // membership set matches the legacy operator exactly: a Collection contributes its
            // elements, a non-grouped scalar a singleton, and a null / absent operation result the
            // EMPTY set — never a fatal "unsupported" throw. The empty-set case covers an
            // operation that produced no result, so the $-ref resolves to nothing — e.g.
            // CDISC-CG0370's value_is_reference `distinct` ($rdomain_variables) when the SUPP--
            // table it runs on has no RDOMAIN column.
            // Legacy then runs is_(not_)contained_by against an empty set, and so must the native
            // path. The Collection / scalar / null folding is toSet's.
            return toSet(var);
        }
        throw unsupported("membership right-hand side must be a list literal or a $-variable list");
    }


    /**
     * The members of an authored list literal (or a single literal), as written — the textual
     * member set of {@link #buildSet} and of the temporal arms, which take a list literal only.
     */
    private static Set<String> literalMembers(Expr.Lit lit)
    {
        if (lit.kind() == Expr.LitKind.LIST)
        {
            @SuppressWarnings("unchecked")
            List<Expr> items = (List<Expr>) lit.value();
            Set<String> set = LinkedHashSet.newLinkedHashSet(items.size());
            for (Expr item : items)
            {
                set.add(setTerm(item));
            }
            return set;
        }
        return Set.of(setTerm(lit));
    }


    /**
     * A membership-set term: a {@code upper("…")} / {@code lower("…")} member is constant-folded to
     * the function's own answer over its literal ({@link #caseFoldOf}; the plain function, applied
     * at compile time — not the retired surface's fold of every member), a temporal conversion is
     * unwrapped to its ISO text, any other literal is its text as written.
     */
    private static String setTerm(Expr item)
    {
        Boolean fold = caseFoldOf(item);
        Expr inner = fold != null ? ((Expr.Call) item).args().get(0) : item;
        // Phase 1a: a TEMPORAL member is written `date("2020-01-01")` — the conversion spelling
        // Q2 rules to be the authoring (a bare string member against a date probe is the
        // MIXED_DATE_STRING_COMPARISON type error, never a reinterpretation). The conversion is
        // interpretive: a temporal value's carrier IS the ISO string verbatim, so stripping it
        // here yields exactly the member text the temporal arm compares, and the erased-tag and
        // conversion spellings stay verdict-identical. ⚠ Without this, `literalText` reaches a
        // Call and throws "expected a literal or reference operand" — a date list literal did not
        // merely compare as text, it did not BUILD.
        Expr unwrapped = temporalConversionOf(inner) != null ? ((Expr.Call) inner).args().get(0)
                : inner;
        String text = literalText(unwrapped);
        return fold == null ? text
                : fold ? text.toUpperCase(Locale.ROOT) : text.toLowerCase(Locale.ROOT);
    }


    /**
     * ⭐ Review round 2, finding 1 — the members' shared temporal conversion, or {@code null}. This
     * is membership's half of {@code family()}'s right-operand fallback: a list every one of whose
     * members is written {@code date("…")} states the temporal family just as firmly as a marked
     * probe does, and {@code ==} already honours exactly that.
     *
     * <p>
     * ⛔ <b>ALL members must agree.</b> A list mixing {@code date("…")} with a bare string, or with
     * {@code time("…")}, states nothing coherent and falls through to the textual tail, where Stage
     * A's type check is what reports it. Requiring unanimity is what keeps this from silently
     * picking a family for a list that has not chosen one.
     * </p>
     */
    private static @Nullable String sharedTemporalMemberMarker(Expr right)
    {
        if (!(right instanceof Expr.Lit lit) || lit.kind() != Expr.LitKind.LIST)
        {
            return null;
        }
        @SuppressWarnings("unchecked")
        List<Expr> items = (List<Expr>) lit.value();
        if (items.isEmpty())
        {
            return null;
        }
        String shared = null;
        for (Expr item : items)
        {
            String marker = temporalConversionOf(item);
            if (marker == null || (shared != null && !shared.equals(marker)))
            {
                return null;
            }
            shared = marker;
        }
        return shared;
    }


    /** The {@code date}/{@code time} conversion name of {@code e}, or {@code null}. */
    private static @Nullable String temporalConversionOf(Expr e)
    {
        String marker = markerOf(e);
        return "date".equals(marker) || "time".equals(marker) ? marker : null;
    }

    // ---------------------------------------------------------------------
    // Static helpers
    // ---------------------------------------------------------------------


    private static @Nullable String tagOf(Expr e)
    {
        if (e instanceof Expr.Call c && c.kwargs().isEmpty() && c.args().size() == 1
                && TAGS.contains(c.name()))
        {
            return c.name();
        }
        return null;
    }


    /**
     * The conversion marker of {@code e} ({@code num}), or {@code null} — mirror of tagOf. ⭐ The
     * collected-date keyword form {@code date(x, format=…)} / {@code time(x, format=…)} is a
     * conversion too ({@code PLAN-corej-engine-cdash-dates-scenarios} C-1): it routes every site
     * this marker routes — the comparison family, the membership probe, Stage A's ordering check —
     * and its plan is the collected reader, compiled only where a consumer reads its value object
     * ({@link #collectedPlan}).
     */
    private static @Nullable String conversionOf(Expr e)
    {
        if (e instanceof Expr.Call c && c.args().size() == 1 && CONVERSIONS.contains(c.name())
                && (c.kwargs().isEmpty() || isCollectedConversion(c)))
        {
            return c.name();
        }
        return null;
    }


    /**
     * Whether {@code e} is the collected-date conversion {@code date(x, format=…)} /
     * {@code time(x, format=…)} — one argument and the {@code format} keyword alone.
     */
    static boolean isCollectedConversion(Expr e)
    {
        return e instanceof Expr.Call c && ("date".equals(c.name()) || "time".equals(c.name()))
                && c.args().size() == 1 && c.kwargs().size() == 1
                && c.kwargs().containsKey(CollectedDates.FORMAT_PARAMETER);
    }


    /**
     * Whether {@code e} is a <b>collected-date producer</b> — a value that may be a
     * {@link CollectedDate} object rather than ISO text: the {@code format=} conversions
     * ({@link #isCollectedConversion}) and {@code date_from_parts(…)} (P2). Such a value is
     * compiled only in the positions whose consumer reads the object ({@link #admittedPlan});
     * everywhere else it is the rule's load error ({@link #collectedPositionRefusal}).
     */
    static boolean isCollectedProducer(Expr e)
    {
        return isCollectedConversion(e)
                || (e instanceof Expr.Call c && CollectedDates.DATE_FROM_PARTS.equals(c.name()));
    }


    /** Whether {@code e} holds a collected-date producer anywhere in its tree (DS-D12). */
    private static boolean containsCollectedProducer(Expr e)
    {
        return switch (e)
        {
        case Expr.Call c -> isCollectedProducer(c)
                || c.args().stream().anyMatch(ExprCompiler::containsCollectedProducer)
                || c.kwargs().values().stream().anyMatch(ExprCompiler::containsCollectedProducer);
        case Expr.Binary b -> containsCollectedProducer(b.left())
                || containsCollectedProducer(b.right());
        case Expr.And a -> a.parts().stream().anyMatch(ExprCompiler::containsCollectedProducer);
        case Expr.Or o -> o.parts().stream().anyMatch(ExprCompiler::containsCollectedProducer);
        case Expr.Not n -> containsCollectedProducer(n.inner());
        case Expr.Lit lit -> lit.kind() == Expr.LitKind.LIST && lit.value() instanceof List<?> items
                && items.stream()
                        .anyMatch(i -> i instanceof Expr ie && containsCollectedProducer(ie));
        default -> false;
        };
    }

    /**
     * The functions whose value argument {@code x} reads a {@link CollectedDate} before any text
     * (DS-D1): the three date predicates ({@code CalendarDates}) and the two hull bounds.
     */
    private static final Set<String> COLLECTED_READERS = Set.of("is_valid_date", "is_complete_date",
            "is_partial_date", "earliest_possible", "latest_possible");

    /**
     * The plan of {@code e} in a position whose consumer reads a {@link CollectedDate} — the
     * collected reader for a collected-date producer, {@link #operandPlan} for anything else.
     */
    private static ValuePlan admittedPlan(Expr e, boolean namePosition)
    {
        return e instanceof Expr.Call c && isCollectedProducer(c) ? collectedPlan(c, namePosition)
                : operandPlan(e, namePosition);
    }


    /**
     * ⭐ The collected reader's plan ({@code PLAN-corej-engine-cdash-dates-scenarios} DS-D1): the
     * {@code format=} literal is read here, once, and must be a word of the function's vocabulary
     * (DS-Q1 (a)); a statically list-shaped operand is refused (DS-D17) and a list met at
     * evaluation is refused there; the run's unknown-part tokens are read from the run's context
     * <b>at evaluation</b> (DS-D13) — never compiled in, because this plan is memoised JVM-wide by
     * its expression ({@code NativeExprEvaluator.CACHE}).
     */
    private static ValuePlan collectedPlan(Expr.Call c, boolean namePosition)
    {
        if (CollectedDates.DATE_FROM_PARTS.equals(c.name()))
        {
            // P2: the registry body reads the three parts (CollectedDates.fromParts)
            return valueCallPlan(c);
        }
        Expr formatArg = c.kwargs().get(CollectedDates.FORMAT_PARAMETER);
        CollectedDates.Format format = CollectedDates.requireFormat(c.name(),
                formatArg instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING
                        ? String.valueOf(lit.value())
                        : null);
        Expr operand = c.args().get(0);
        if ((operand instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST)
                || isListValuedFunctionCall(operand) || isValuesCall(operand)
                || isLiftedListCall(operand))
        {
            throw new RuleDefinitionException(CollectedDates.listRefusal(c.name()));
        }
        ValuePlan inner = operandPlan(operand, namePosition);
        String function = c.name();
        return run -> CollectedDates.convert(inner.eval(run), format,
                run.ctx().getCollectedDateTokens(), run.rowCount(), function);
    }


    /**
     * ⭐ The load-time walk of the collected-date positions ({@code PLAN-corej-engine-cdash-dates-
     * scenarios} DS-D2): the refusal of the first collected-date producer of {@code root} that
     * stands outside the positions the compiler admits ({@link #admittedPlan}), or {@code null}.
     * The compiler refuses such a producer wherever it compiles one; this walk makes the refusal a
     * LOAD error also where the compiler runs only at evaluation (a grouped aggregate's target, a
     * {@code sequence} / {@code distinct} target). It mirrors the admitted positions from above — a
     * date / time comparison operand, a temporal membership probe, the {@code x} of
     * {@link #COLLECTED_READERS} — and never admits one the compiler refuses less: a looser walk
     * would only leave the refusal to the compiler.
     *
     * @param root
     *            an expression of the rule
     * @return the refusal, or {@code null}
     */
    public static @Nullable String misplacedCollectedDate(Expr root)
    {
        return misplacedCollectedDate(root, false);
    }


    private static @Nullable String misplacedCollectedDate(Expr e, boolean admitted)
    {
        List<Expr> admittedChildren = new ArrayList<>(2);
        if (e instanceof Expr.Call c && isCollectedProducer(c))
        {
            if (!admitted)
            {
                return collectedPositionRefusal(c);
            }
        }
        else if (e instanceof Expr.Binary b)
        {
            boolean comparison = switch (b.op())
            {
            case EQ, NEQ, LT, GT, LE, GE -> true;
            default -> false;
            };
            if (comparison)
            {
                String family = family(markerOf(b.left()), markerOf(b.right()));
                if (("date".equals(family) || "time".equals(family))
                        && !(b.op() == Expr.BinOp.NEQ && isAffixCall(untag(b.left()))))
                {
                    admittedChildren.add(b.left());
                    admittedChildren.add(b.right());
                }
            }
            else if ((b.op() == Expr.BinOp.IN || b.op() == Expr.BinOp.NOT_IN)
                    && admitsCollectedProbe(b, false))
            {
                admittedChildren.add(b.left());
            }
        }
        else if (e instanceof Expr.Call c && COLLECTED_READERS.contains(c.name()))
        {
            if (!c.args().isEmpty())
            {
                admittedChildren.add(c.args().get(0));
            }
            Expr x = c.kwargs().get("x");
            if (x != null)
            {
                admittedChildren.add(x);
            }
        }
        for (Expr child : childrenOf(e))
        {
            boolean childAdmitted = admittedChildren.stream().anyMatch(a -> a == child);
            String refusal = misplacedCollectedDate(child, childAdmitted);
            if (refusal != null)
            {
                return refusal;
            }
        }
        return null;
    }


    /** The direct sub-expressions of {@code e}, list-literal members included. */
    private static List<Expr> childrenOf(Expr e)
    {
        List<Expr> out = new ArrayList<>();
        switch (e)
        {
        case Expr.Call c ->
        {
            out.addAll(c.args());
            out.addAll(c.kwargs().values());
        }
        case Expr.Binary b ->
        {
            out.add(b.left());
            out.add(b.right());
        }
        case Expr.And a -> out.addAll(a.parts());
        case Expr.Or o -> out.addAll(o.parts());
        case Expr.Not n -> out.add(n.inner());
        case Expr.Lit lit ->
        {
            if (lit.kind() == Expr.LitKind.LIST && lit.value() instanceof List<?> items)
            {
                for (Object item : items)
                {
                    if (item instanceof Expr ie)
                    {
                        out.add(ie);
                    }
                }
            }
        }
        default ->
        {
            // a reference has no sub-expression
        }
        }
        return out;
    }


    /**
     * ⛔ The load error of a collected-date producer outside the positions whose consumer reads its
     * value object (P0's DS-D2 census: every other consumer reads a temporal value's TEXT, and the
     * text of an unreadable value may itself be ISO — {@code 2020-01-15} read with
     * {@code format="DD-MON-YYYY"}, DS-Q4 (i-a)). Refusing the position keeps the object isolated
     * by construction: the owner's condition on DS-Q4 (ii-a).
     */
    static String collectedPositionRefusal(Expr.Call c)
    {
        return ExpressionPrinter.print(c) + ": " + c.name()
                + (isCollectedConversion(c) ? "(…, format=…)" : "(…)") + " is read only as an"
                + " operand of a date / time comparison, as the probe of `in` / `not in` a list or"
                + " set of dates, or as the value of is_valid_date, is_complete_date,"
                + " is_partial_date, earliest_possible or latest_possible — an unreadable or fully"
                + " unknown collected date has no ISO text, and no other consumer reads it";
    }


    /**
     * The routing marker of {@code e} ({@link #markerOf}) — public for the corpus census
     * ({@code AbsentTrueLeafDetector}), which classifies a comparison by the engine's own routing,
     * the {@code duration_between} hull operand included, never by a copied marker list.
     *
     * @param e
     *            an operand
     * @return its marker ({@code num}, {@code date}, {@code time}, {@code duration}, …), or
     *         {@code null} for an unmarked operand
     */
    public static @Nullable String routingMarker(Expr e)
    {
        return markerOf(e);
    }


    /**
     * The routing marker of {@code e}: a mode tag or a conversion name. {@link #family} and the
     * {@code numTag} flag consume this, so {@code num(X) == date(D)} keeps routing {@code "plain"}
     * exactly as it did when {@code num} sat in {@link #TAGS}.
     */
    private static @Nullable String markerOf(Expr e)
    {
        String t = tagOf(e);
        if (t != null)
        {
            return t;
        }
        String c = conversionOf(e);
        if (c != null)
        {
            return c;
        }
        // the duration family's hull operand routes as its marker does (D6) — a two-argument
        // call, so neither tagOf nor conversionOf reads it, and untag leaves it whole
        if (e instanceof Expr.Call call && DURATION_BETWEEN.equals(call.name())
                && call.args().size() == 2 && call.kwargs().isEmpty())
        {
            return DURATION;
        }
        return null;
    }


    /**
     * Whether a comparison between {@code left} and {@code right} carries <b>no</b> routing marker
     * on either side ({@link #markerOf}: {@code num}, {@code date}, {@code time}, {@code duration},
     * {@code date_part}, {@code time_part}, {@code duration_between}), so
     * {@link #compileComparison} routes it to the plain comparison — for an order operator the
     * numeric-only {@code Primitives.comparison}. Stage A reads this, never its own marker list
     * ({@code StageAErrorKind.UNTAGGED_TEXT_ORDERING}, {@code SVY OQ5}): one source, so the load
     * refusal and the compiled route cannot drift.
     *
     * @param left
     *            the comparison's left operand, as written
     * @param right
     *            the comparison's right operand, as written
     * @return whether neither side carries a routing marker
     */
    public static boolean isUnmarkedComparison(Expr left, Expr right)
    {
        return markerOf(left) == null && markerOf(right) == null;
    }


    /** Whether {@code e} is the written {@code duration(<operand>)} marker (one argument). */
    private static boolean isDurationMarker(Expr e)
    {
        return DURATION.equals(conversionOf(e));
    }


    /**
     * Strips a top-level mode tag <b>or</b> conversion. Stripping both is load-bearing for the
     * routing checks that consume the inner operand — {@code isAffixCall} must see the affix inside
     * {@code num(prefix(X, 2))} for the Fix #149 branch to fire. The <em>plans</em> keep the
     * conversion (only the mode tag is stripped there — see {@code compileComparison}), which is
     * what makes {@code num()} a value instead of an erased marker.
     */
    private static Expr untag(Expr e)
    {
        return tagOf(e) != null || conversionOf(e) != null ? ((Expr.Call) e).args().get(0) : e;
    }


    /** Strips only a top-level mode tag, keeping a conversion in place for the value plan. */
    private static Expr stripModeTag(Expr e)
    {
        return tagOf(e) != null ? ((Expr.Call) e).args().get(0) : e;
    }


    private static String family(@Nullable String lt, @Nullable String rt)
    {
        String w = lt != null ? lt : rt;
        if ("date".equals(w))
        {
            return "date";
        }
        if ("date_part".equals(w))
        {
            return "date_part";
        }
        if ("time_part".equals(w))
        {
            return "time_part";
        }
        if ("time".equals(w))
        {
            return "time";
        }
        if (DURATION.equals(w))
        {
            return DURATION;
        }
        return "plain"; // null / num
    }


    private static int dateDirection(Expr.BinOp op)
    {
        return switch (op)
        {
        case GT, GE -> 1;
        case LT, LE -> -1;
        default -> 0; // EQ, NEQ
        };
    }


    private static boolean dateOrEqual(Expr.BinOp op)
    {
        return op == Expr.BinOp.EQ || op == Expr.BinOp.NEQ || op == Expr.BinOp.GE
                || op == Expr.BinOp.LE;
    }


    private static int numDirection(Expr.BinOp op)
    {
        return (op == Expr.BinOp.GT || op == Expr.BinOp.GE) ? 1 : -1;
    }


    private static Pattern compilePattern(Expr e)
    {
        if (e instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.REGEX)
        {
            return Pattern.compile((String) lit.value());
        }
        throw new RuleDefinitionException(
                "the right-hand side of =~ / !~ must be a /regex/ literal");
    }


    private static Object literalObject(Expr.Lit lit)
    {
        return switch (lit.kind())
        {
        case STRING, REGEX -> lit.value();
        case NUMBER -> lit.value(); // Double
        case BOOL -> lit.value();
        case LIST -> throw unsupported("a list literal is not a scalar operand");
        case SUBSTITUTION -> throw unsupported(
                "a /pattern/replacement/ literal is the right operand of ~, not a scalar operand");
        case SIDED -> throw unsupported(
                "a sided key {left: X, right: Y} is a group= member under domain=, not a scalar operand");
        };
    }


    static String literalText(Expr e)
    {
        if (e instanceof Expr.Lit lit)
        {
            return switch (lit.kind())
            {
            case STRING, REGEX -> (String) lit.value();
            case NUMBER -> numberText((Double) lit.value());
            case BOOL -> lit.value().toString();
            case LIST -> throw unsupported("list literal has no scalar text");
            case SUBSTITUTION -> throw unsupported(
                    "a /pattern/replacement/ literal has no scalar text");
            case SIDED -> throw unsupported("a sided key {left: X, right: Y} has no scalar text");
            };
        }
        if (e instanceof Expr.Ref ref)
        {
            if (ref.kind() == OperandKind.OPERATION_REF)
            {
                // BF-Q8 (a), owner 2026-10-24: a $ reference is never a list member outside a
                // splice slot — refused, never read as the text "$x" (stage A refuses the shape
                // first: HETEROGENEOUS_LIST; this closes a stage-A-bypassing seam)
                throw unsupported("a $ binding (" + ref.name() + ") is never a list member — bind"
                        + " the whole list or spell the values in the literal");
            }
            // BW (owner 2026-10-21): "A bare word should never be treated as text" — every
            // membership route refuses a reference member first (BareWordAdvice,
            // memberReadAsText); should one slip past, it is refused here too, never read as its
            // name (UNREACHABLE-AUDIT: this arm answered ref.name())
            throw unsupported("the member " + ref.name() + " is a bare word, and a bare word is"
                    + " never text: quote each member as the text it stands for");
        }
        throw unsupported("expected a literal or reference operand");
    }


    private static String numberText(Double d)
    {
        return canonicalNumberText(d);
    }


    /**
     * A literal as the author wrote it, for a diagnostic: a number through
     * {@link #canonicalNumberText} ({@code 1}, never the parsed {@code Double}'s {@code 1.0} — CJ-2
     * C38 / C2), anything else as its value's text.
     *
     * @param lit
     *            the literal
     * @return its spelling
     */
    public static String literalSpelling(Expr.Lit lit)
    {
        return lit.kind() == Expr.LitKind.NUMBER && lit.value() instanceof Number n
                ? canonicalNumberText(n)
                : String.valueOf(lit.value());
    }


    /**
     * Canonical {@code Number} → {@code String} rendering — the single source of truth used
     * wherever a numeric value is rendered where a {@code String} is expected (a numeric-literal
     * operand in a string position, the {@code numberText} literal path, the D5 substring needle,
     * the reported result of a numeric operation). It is
     * {@link DataValueSupport#toPlainNumberText(double)}: an integral finite value drops its
     * trailing {@code .0} ({@code 100.0 → "100"}, {@code -2.0 → "-2"}); a fractional value renders
     * its shortest round-trip digits in <b>plain</b> notation ({@code 3.5 → "3.5"},
     * {@code 12345678.9 → "12345678.9"}, never {@code "1.23456789E7"}, owner ruling D2); a value
     * beyond {@code 2^63} is not saturated ({@code 1e20 → "100000000000000000000"}); infinities
     * render as {@code "Infinity"}/{@code "-Infinity"}; an integral {@code Number} type
     * ({@code Long}, {@code Integer}, {@code Short}, {@code Byte}, {@code BigInteger}) renders its
     * own digits, never through a {@code double}. This is intentionally NOT
     * {@code DataValueDouble.getValueAsString()} — that cleans noise first, and a literal is what
     * the author wrote — but it shares that text's <em>notation</em>, so a cell and a literal of
     * the same value render alike <b>outside the ruled noise</b>: a noisy cell
     * {@code 4.9999999999994} renders {@code "5"} against a literal {@code "4.9999999999994"} (and
     * against a raw {@code IDVARVAL}/{@code QVAL} text in a text join) — the cleaning is the
     * cell's, by ruling E7, never the literal's.
     */
    public static String canonicalNumberText(Number n)
    {
        // an integral type renders its own digits: through doubleValue() a Long beyond 2^53
        // would lose them (9007199254740993 -> ...992, review L4)
        if (n instanceof Long || n instanceof Integer || n instanceof Short || n instanceof Byte)
        {
            return Long.toString(n.longValue());
        }
        if (n instanceof BigInteger)
        {
            return n.toString();
        }
        return DataValueSupport.toPlainNumberText(n.doubleValue());
    }


    private static BitSet allSet(int rowCount)
    {
        BitSet bs = new BitSet(rowCount);
        if (rowCount > 0)
        {
            bs.set(0, rowCount);
        }
        return bs;
    }


    /**
     * Wave 1's R1 on the function surface: a parameter declared {@link Primitive#COLUMN_REFERENCE}
     * takes a column reference and nothing else, so a bound <b>literal</b> — the quoted
     * {@code "RFSTDTC"} the retired {@code stringOf} used to read as a column name — is refused at
     * compile time, which the loader records as the rule's load error.
     *
     * <p>
     * ⭐ <b>Since {@code PLAN-stage-a-parameter-type-arming} (Q3, C6) the armed stage A judges the
     * same literal</b> ({@code StageAChecker.checkColumnReferenceArgument}, the same wording), so
     * this seam is <b>retired in the loader's seam pass</b> ({@link #validateRegistryCall},
     * {@code stageAJudged}) for every descriptor stage A reaches, and <b>kept at the compile
     * sites</b>: a {@code Match_Datasets} {@code Filter} is compiled at run time
     * ({@code MatchFilter}) and never parameter-checked by stage A, so without the compile-site
     * seam a quoted name there would compile silently as a constant string. The descriptors stage A
     * short-circuits before binding their parameters keep the seam in the pass too
     * ({@link #STAGE_A_SHORT_CIRCUITED_COLUMN_CALLS} — none today, held so by a drift test over the
     * providers).
     * </p>
     *
     * <p>
     * The seam reaches every registry call bound here, not only wave 1's: a trailing
     * <b>collector</b> of column references ({@code tuple(A, B, …)}, §1.5 sugar) is checked element
     * by element, so {@code tuple(A, B, "C")} fails exactly as {@code tuple("A", B)} does (review
     * round 1 of {@code PLAN-function-surface-wave1}: the leading slots alone were read, so the two
     * spellings behaved differently — a tightening with zero corpus sites).
     * </p>
     */
    private static void rejectLiteralColumnArguments(FunctionDescriptor descriptor,
            List<@Nullable Expr> bound)
    {
        rejectLiteralColumnArguments(descriptor, bound, false);
    }

    /**
     * The registry-evaluated functions with a {@code COLUMN_REFERENCE} parameter whose call stage A
     * classifies <em>before</em> binding the descriptor ({@code StageAChecker.call}'s
     * short-circuits), so that the R1 seam must stay in the loader's seam pass for them. Empty: no
     * column-reference-bearing descriptor is short-circuited at all today (every short-circuited
     * arm declares its name slot unknown or dispatches through the compiler).
     * {@code StageAResidueDriftTest} re-derives this set on every run from both providers and from
     * BEHAVIOUR — a string literal planted at each column-reference parameter must be the armed
     * stage A's finding — so a new descriptor cannot widen it silently.
     */
    static final Set<String> STAGE_A_SHORT_CIRCUITED_COLUMN_CALLS = Set.of();

    /**
     * @param stageAJudged
     *            whether the armed stage A type-walks the expression this call sits in —
     *            {@code true} from the loader's seam pass over a rule (its levels, Precondition and
     *            bindings); {@code false} at the compile sites (a Filter never meets stage A) and
     *            for the loader's re-run after a {@code CHECKER_FAILURE}
     */
    private static void rejectLiteralColumnArguments(FunctionDescriptor descriptor,
            List<@Nullable Expr> bound, boolean stageAJudged)
    {
        if (!stageAJudged || STAGE_A_SHORT_CIRCUITED_COLUMN_CALLS.contains(descriptor.name()))
        {
            List<Parameter> params = descriptor.parameters();
            for (int i = 0; i < bound.size(); i++)
            {
                Parameter param = params.get(Math.min(i, params.size() - 1));
                boolean columnSlot = param
                        .type() == net.cumba.corej.core.expr.typed.ExprType.Primitive.COLUMN_REFERENCE
                        || (param.collector() && param
                                .type() instanceof net.cumba.corej.core.expr.typed.ExprType.ListOf list
                                && list.element() == net.cumba.corej.core.expr.typed.ExprType.Primitive.COLUMN_REFERENCE);
                if (columnSlot && bound.get(i) instanceof Expr.Lit lit)
                {
                    throw unsupported("argument '" + param.name() + "' of '" + descriptor.name()
                            + "' takes a column reference, not the literal " + literalSpelling(lit)
                            + " — a quoted name is a string, never a column");
                }
            }
        }
        rejectWrongTypedLiteralsAtPerCallParameters(descriptor, bound, stageAJudged);
        rejectNonLiteralStaticStrings(descriptor, bound, stageAJudged);
        rejectInvalidFormats(descriptor, bound);
        rejectNonLiteralListArguments(descriptor, bound);
        rejectInstrumentWithOtherRole(descriptor, bound);
        rejectScalarFunctionArguments(descriptor, bound);
    }


    /**
     * {@code PLAN-corej-engine-sdtm-increment-gaps} G-351 (ENG-D2, review M6):
     * {@code ct_class_terms(…, instrument=)} serves only the Test Code and Test Name roles — the
     * {@code <synonym>TC} / {@code <synonym>TN} convention measured on the CT. A response-suffix
     * rule misses 4 / 19 Questionnaire and 14 / 67 Clinical Classification response lists, so any
     * other role with {@code instrument=} is a load error, never a silently empty answer. The role
     * is a static literal by then ({@link #rejectNonLiteralListArguments}).
     */
    private static void rejectInstrumentWithOtherRole(FunctionDescriptor descriptor,
            List<@Nullable Expr> bound)
    {
        if (!net.cumba.corej.core.exec.LibraryLists.CT_CLASS_TERMS.equals(descriptor.name())
                || bound.size() < 3 || bound.get(2) == null
                || !(bound.get(1) instanceof Expr.Lit role))
        {
            return;
        }
        String value = String.valueOf(role.value());
        if (!net.cumba.corej.core.exec.LibraryLists.INSTRUMENT_ROLES.contains(value))
        {
            throw unsupported(
                    "argument '" + net.cumba.corej.core.exec.LibraryLists.INSTRUMENT_PARAMETER
                            + "' of '" + descriptor.name()
                            + "' serves only ct_role \"Test Code\" or \"Test Name\", not \"" + value
                            + "\"");
        }
    }


    /**
     * W1a BS1 ({@code PLAN-binding-substitutability} C9–C11, ruled Q4): the parameters read <b>once
     * per call</b> whose value is read at evaluation ({@link ListOperandLevel#PER_CALL_PARAMETERS})
     * take any dataset-level expression of their declared type, bound or inline. The <b>staticness
     * half</b> of the retired seams — the dictionary flag seam
     * ({@code rejectNonLiteralDictionaryFlags}, review round 1 of
     * {@code PLAN-function-surface-wave1}), the open-vocabulary arm of
     * {@link #rejectNonLiteralListArguments} and its static-list arm — was a LEVEL reason ("read
     * once per call, so a column would be read at row 0") spelt as a shape refusal; it is the level
     * judgement now, through the one derivation {@link ListOperandLevel}: stage A's
     * {@code OPERATION_READS_CURSOR_BINDING} where it walks the rule, the loader's seam pass where
     * it does not. What stays here is the <b>type half</b> for the paths stage A does not type
     * ({@code stageAJudged} false — the compile sites, a Filter, the re-run): a literal of another
     * kind than the declared type — a string where a boolean is read, a string where a list is
     * read, a number where a string is read — is a load error, never a silent "case-sensitive", a
     * singleton list or the text {@code 1}. Where stage A walks the rule the same literal is its
     * {@code PARAMETER_TYPE} ({@code PLAN-stage-a-parameter-type-arming} Q3).
     */
    private static void rejectWrongTypedLiteralsAtPerCallParameters(FunctionDescriptor descriptor,
            List<@Nullable Expr> bound, boolean stageAJudged)
    {
        Set<String> perCall = ListOperandLevel.PER_CALL_PARAMETERS.getOrDefault(descriptor.name(),
                Set.of());
        if (perCall.isEmpty() || stageAJudged)
        {
            return;
        }
        List<Parameter> params = descriptor.parameters();
        for (int i = 0; i < params.size() && i < bound.size(); i++)
        {
            Parameter param = params.get(i);
            if (!perCall.contains(param.name()) || !(bound.get(i) instanceof Expr.Lit lit))
            {
                continue;
            }
            String expected = null;
            if (param.type() == net.cumba.corej.core.expr.typed.ExprType.Primitive.BOOLEAN
                    && lit.kind() != Expr.LitKind.BOOL)
            {
                expected = "a boolean (true or false)";
            }
            else if (param.type() == net.cumba.corej.core.expr.typed.ExprType.Primitive.STRING
                    && lit.kind() != Expr.LitKind.STRING)
            {
                expected = "a string";
            }
            else if (param.type() instanceof net.cumba.corej.core.expr.typed.ExprType.ListOf
                    && lit.kind() != Expr.LitKind.LIST)
            {
                expected = "a list of strings";
            }
            if (expected != null)
            {
                throw unsupported("argument '" + param.name() + "' of '" + descriptor.name()
                        + "' takes " + expected + ", not " + describe(lit));
            }
        }
    }


    /**
     * Wave 3 ({@code PLAN-per-row-functions} D-W3-4), a companion of
     * {@code rejectNonLiteralDictionaryFlags} (retired by W1a BS1): the parameters a registry
     * function reads ONCE per call rather than per row — the dictionary level
     * ({@code dictionary_term_type}) of the membership functions and {@code row_max}'s column
     * selector ({@code name_pattern}) — take a static string literal. A column or any other
     * expression bound there would be read at row 0 and silently stand for every row (the
     * FDA-SD1078 silent shape); on the retired operation surface both were string fields, so a
     * non-string was a load error there too. A {@code name_pattern} that does not compile as a
     * regular expression is a load error as well (the operation answered {@code null} and the rule
     * fired nothing, silently).
     *
     * <p>
     * {@code PLAN-stage-a-parameter-type-arming} (Q3): only the <b>wrong-typed literal</b> case — a
     * number or boolean literal at a parameter declared {@code STRING} — is stage A's in the
     * loader's seam pass ({@code stageAJudged}); the staticness half (a column, a computed string)
     * and the regular-expression check stay everywhere, because neither is a type.
     * </p>
     *
     * <p>
     * Keyed by <b>(function, parameter)</b> ({@link #STATIC_STRING_PARAMETERS}), as wave 4's
     * vocabularies are: a parameter that merely shares one of these names on another function — an
     * ordinary per-row operand called {@code name_pattern} — is not held to a literal by accident
     * (combined review of runbook W2–W8, W3/W4b L3: the seam was keyed by the parameter name
     * alone).
     * </p>
     */
    private static void rejectNonLiteralStaticStrings(FunctionDescriptor descriptor,
            List<@Nullable Expr> bound, boolean stageAJudged)
    {
        Set<String> statics = STATIC_STRING_PARAMETERS.getOrDefault(descriptor.name(), Set.of());
        if (statics.isEmpty())
        {
            return;
        }
        List<Parameter> params = descriptor.parameters();
        for (int i = 0; i < params.size() && i < bound.size(); i++)
        {
            Expr e = bound.get(i);
            String name = params.get(i).name();
            if (e == null || !statics.contains(name))
            {
                continue;
            }
            if (!(e instanceof Expr.Lit lit))
            {
                throw unsupported("argument '" + name + "' of '" + descriptor.name()
                        + "' takes a static string literal, not " + describe(e));
            }
            if (lit.kind() != Expr.LitKind.STRING)
            {
                if (stageAJudged && params.get(i)
                        .type() == net.cumba.corej.core.expr.typed.ExprType.Primitive.STRING)
                {
                    continue; // a wrong-typed literal at a STRING parameter: stage A's finding
                }
                throw unsupported("argument '" + name + "' of '" + descriptor.name()
                        + "' takes a static string literal, not " + describe(e));
            }
            if (BYTE_LENGTH_FUNCTIONS.contains(descriptor.name())
                    && net.cumba.corej.core.expr.eval.spi.BuiltinFunctions.ENCODING_PARAMETER
                            .equals(name))
            {
                // runbook W1b BL1: an unknown charset name is a load error
                String charset = String.valueOf(lit.value());
                try
                {
                    java.nio.charset.Charset.forName(charset);
                }
                catch (IllegalArgumentException bad)
                {
                    ExpressionException error = unsupported(
                            "argument '" + name + "' of '" + descriptor.name()
                                    + "' names no charset this runtime knows: " + charset);
                    error.initCause(bad);
                    throw error;
                }
            }
            if (net.cumba.corej.core.exec.RowMax.PATTERN_PARAMETER.equals(name))
            {
                try
                {
                    net.cumba.corej.core.exec.RowMax.compile(String.valueOf(lit.value()));
                }
                catch (java.util.regex.PatternSyntaxException bad)
                {
                    ExpressionException error = unsupported("argument '" + name + "' of '"
                            + descriptor.name() + "' is not a valid regular expression: "
                            + bad.getDescription());
                    error.initCause(bad);
                    throw error;
                }
            }
        }
    }


    /**
     * ⭐ {@code PLAN-dynamic-column-functions} §2.2 / §3.1 — {@code printf}'s static checks, as
     * <b>compiler load errors</b> through this static-string seam (a staticness seam, independent
     * of stage A's {@code PARAMETER_TYPE}): the format is a string literal, its conversions are the
     * supported subset ({@code %s %d %f %e %x %%}, flags {@code 0 - + space}, width, precision),
     * the argument count equals the conversion count, a string literal never stands at a numeric
     * conversion and a non-integral number literal never at {@code %d} / {@code %x}. A format error
     * must fail the rule at load, never per row. {@code lpad}'s literal width and fill
     * ({@code TextFunctions.validateLpadCall}) and {@code find_vars}' malformed literal entries
     * ({@code FindVars.literalEntryError}) are checked here the same way.
     */
    private static void rejectInvalidFormats(FunctionDescriptor descriptor,
            List<@Nullable Expr> bound)
    {
        if (net.cumba.corej.core.exec.FindVars.NAME.equals(descriptor.name()))
        {
            // §2.4 / §3.1 (H2): a MALFORMED literal entry — a type suffix, a qualifier spelled
            // inside a whole-entry regex, a -- in a qualified variable half, an invalid regex —
            // is an armed load error here; an unknown qualifier is Stage A's observe-only
            // DOTTED_REF_UNDECLARED instead, as for the authored DS.X.
            if (!bound.isEmpty() && bound.get(0) instanceof Expr.Lit lit
                    && lit.kind() == Expr.LitKind.STRING)
            {
                String error = net.cumba.corej.core.exec.FindVars
                        .literalEntryError(String.valueOf(lit.value()));
                if (error != null)
                {
                    throw unsupported(error);
                }
            }
            return;
        }
        boolean printf = TextFunctions.PRINTF.equals(descriptor.name());
        // engine-language EL3: put / putn take printf's static checks plus the one-conversion rule
        boolean put = TextFunctions.PUT.equals(descriptor.name())
                || TextFunctions.PUTN.equals(descriptor.name());
        if (!printf && !put && !TextFunctions.LPAD.equals(descriptor.name()))
        {
            return;
        }
        try
        {
            if (printf)
            {
                TextFunctions.validateCall(bound);
            }
            else if (put)
            {
                TextFunctions.validatePutCall(descriptor.name(), bound);
            }
            else
            {
                // Review round 1 (lane C F7, D35 "written wrong"): lpad's literal-argument
                // defects — a width that is not an integral 0..MAX_WIDTH, a fill that is not one
                // character — are load errors, as printf's are; per-row data stays a computed
                // missing.
                TextFunctions.validateLpadCall(bound);
            }
        }
        catch (IllegalArgumentException bad)
        {
            ExpressionException error = unsupported(String.valueOf(bad.getMessage()));
            error.initCause(bad);
            throw error;
        }
    }

    /**
     * The registry parameters {@link #rejectNonLiteralStaticStrings} holds to a string literal,
     * keyed <b>function → parameters</b>: the dictionary level of the two membership functions and
     * the column-selecting {@code name_pattern} of {@code row_max}, {@code variable_count} and
     * {@code column_series_metadata} (each a regular expression, validated as one).
     */
    private static final Map<String, Set<String>> STATIC_STRING_PARAMETERS = Map.of(
            // runbook W1b BL1 (PLAN-engine-gap-byte-length §5.2): the charset name of a byte
            // count is a literal, validated as one (rejectNonLiteralStaticStrings)
            "len", Set.of(net.cumba.corej.core.expr.eval.spi.BuiltinFunctions.ENCODING_PARAMETER),
            "max_value_length",
            Set.of(net.cumba.corej.core.expr.eval.spi.BuiltinFunctions.ENCODING_PARAMETER),
            net.cumba.corej.core.exec.DictionaryFunctions.VALUE,
            Set.of(net.cumba.corej.core.exec.DictionaryFunctions.LEVEL_PARAMETER),
            net.cumba.corej.core.exec.DictionaryFunctions.CODE,
            Set.of(net.cumba.corej.core.exec.DictionaryFunctions.LEVEL_PARAMETER),
            net.cumba.corej.core.exec.RowMax.NAME,
            Set.of(net.cumba.corej.core.exec.RowMax.PATTERN_PARAMETER),
            net.cumba.corej.core.exec.ScalarMetadataFunctions.VARIABLE_COUNT,
            Set.of(net.cumba.corej.core.exec.ScalarMetadataFunctions.PATTERN_PARAMETER),
            net.cumba.corej.core.exec.ScalarMetadataFunctions.COLUMN_SERIES_METADATA,
            Set.of(net.cumba.corej.core.exec.ScalarMetadataFunctions.PATTERN_PARAMETER));

    /**
     * Wave 4 ({@code PLAN-list-functions} D-W4-3), keyed by <b>(function, parameter)</b> so a
     * parameter name shared with another function is not caught by accident: the string parameters
     * held to a literal, each with the closed vocabulary it must spell (a literal type, G2 / Q3 of
     * {@code PLAN-binding-substitutability}), or {@code null} for the two <b>name slots</b> that
     * stay literal by coordinator decision — {@code column_series_metadata}'s base column and
     * {@code cross_dataset_variable_metadata}'s source dataset
     * ({@code RuleClassifier.scalarDomainOf} reads the domain at load). The open-vocabulary strings
     * this table held until W1a BS1 ({@code extract_metadata} / {@code variable_count}
     * {@code name}, {@code key_value}) take any dataset-level string now
     * ({@link ListOperandLevel#PER_CALL_PARAMETERS}). {@code earliest_date} / {@code latest_date}'s
     * {@code ties} ({@code PLAN-date-extreme-precision-tie} T9) is here because the two are plain
     * {@code VALUE} builtins that see only evaluated vectors — this check is their load-time
     * validation ({@code max_date} / {@code min_date} read theirs in the grouped reader).
     */
    private static final Map<String, Map<String, @Nullable Set<String>>> STATIC_STRING_VOCABULARIES = Map
            .ofEntries(
                    // G-350 (ENG-D18 / ENG-D19): codetable_terms' closed vocabularies — read by
                    // the language surface; the compiler arm checks them (compileCodetableTerms)
                    Map.entry(net.cumba.corej.core.exec.CodetableTerms.NAME, map2(
                            net.cumba.corej.core.exec.CodetableTerms.CODETABLE_PARAMETER,
                            Set.copyOf(
                                    net.cumba.cdisc.metadata.store.seed.codetable.CodetableIds.KNOWN),
                            net.cumba.corej.core.exec.CodetableTerms.ROLE_PARAMETER,
                            net.cumba.corej.core.exec.CodetableTerms.ROLES)),
                    // PLAN-corej-engine-cdash-dates-scenarios C-2 (DS-Q1 (a)): the collected-date
                    // reader's format= — a literal of the reader's own vocabulary
                    Map.entry("date",
                            map1(CollectedDates.FORMAT_PARAMETER, CollectedDates.DATE_FORMATS)),
                    Map.entry("time",
                            map1(CollectedDates.FORMAT_PARAMETER, CollectedDates.TIME_FORMATS)),
                    Map.entry("is_valid_date",
                            map1(CollectedDates.FORMAT_PARAMETER, CollectedDates.DATE_FORMATS)),
                    Map.entry("is_complete_date",
                            map1(CollectedDates.FORMAT_PARAMETER, CollectedDates.DATE_FORMATS)),
                    Map.entry("is_partial_date",
                            map1(CollectedDates.FORMAT_PARAMETER, CollectedDates.DATE_FORMATS)),
                    // runbook W1b BL1: unit= of the length functions spells bytes or chars
                    Map.entry("len",
                            map1(net.cumba.corej.core.expr.eval.spi.BuiltinFunctions.UNIT_PARAMETER,
                                    net.cumba.corej.core.expr.eval.spi.BuiltinFunctions.UNITS)),
                    Map.entry("max_value_length",
                            map1(net.cumba.corej.core.expr.eval.spi.BuiltinFunctions.UNIT_PARAMETER,
                                    net.cumba.corej.core.expr.eval.spi.BuiltinFunctions.UNITS)),
                    // PLAN-feature-store-iso3166-countries ISO-D7: the reference list named
                    Map.entry(net.cumba.corej.core.exec.LibraryLists.REFERENCE_TERMS,
                            map1(net.cumba.corej.core.exec.LibraryLists.LIST_PARAMETER,
                                    net.cumba.corej.core.exec.LibraryLists.REFERENCE_LISTS)),
                    Map.entry(net.cumba.corej.core.exec.LibraryLists.CODELIST_TERMS,
                            map2(net.cumba.corej.core.exec.LibraryLists.LEVEL_PARAMETER,
                                    net.cumba.corej.core.exec.LibraryLists.LEVELS,
                                    net.cumba.corej.core.exec.LibraryLists.RETURNTYPE_PARAMETER,
                                    net.cumba.corej.core.exec.LibraryLists.RETURNTYPES)),
                    // PLAN-corej-engine-pack-l-gaps G-513 (EP-D2): the CDASH Model class
                    Map.entry(net.cumba.corej.core.exec.CdashModelReads.ROOTS,
                            map1(net.cumba.corej.core.exec.CdashModelReads.CLASS_PARAMETER,
                                    net.cumba.corej.core.exec.CdashModelReads.CLASSES)),
                    // PLAN-corej-engine-pack-l-gaps U4 (EP-Q2 (a)): the class a PK unit codelist
                    // serves
                    Map.entry(net.cumba.corej.core.exec.PkNormalization.UNIT_TERMS,
                            map1(net.cumba.corej.core.exec.PkNormalization.NORMALIZATION_PARAMETER,
                                    net.cumba.corej.core.exec.PkNormalization.UNIT_CLASSES)),
                    // PLAN-corej-engine-pack-l-gaps P10b (G-511): the part of the declared
                    // collected-date convention
                    Map.entry(net.cumba.corej.core.exec.CollectedDateConvention.NAME,
                            map1(net.cumba.corej.core.exec.CollectedDateConvention.PART_PARAMETER,
                                    net.cumba.corej.core.exec.CollectedDateConvention.PARTS)),
                    // PLAN-ct-class-exemption-data-rules CC1: the QRS class and role
                    Map.entry(net.cumba.corej.core.exec.LibraryLists.CT_CLASS_TERMS,
                            map2(net.cumba.corej.core.exec.LibraryLists.CT_CLASS_PARAMETER,
                                    net.cumba.corej.core.exec.LibraryLists.CT_CLASSES,
                                    net.cumba.corej.core.exec.LibraryLists.CT_ROLE_PARAMETER,
                                    net.cumba.corej.core.exec.LibraryLists.CT_ROLES)),
                    Map.entry(net.cumba.corej.core.exec.LibraryLists.GET_DATASET_FILTERED_VARIABLES,
                            map1(net.cumba.corej.core.exec.LibraryLists.KEY_NAME_PARAMETER,
                                    net.cumba.cdisc.metadata.store.standards.LibraryVariableAttributes.KEYS)),
                    Map.entry(net.cumba.corej.core.exec.LibraryLists.GET_MODEL_FILTERED_VARIABLES,
                            map2(net.cumba.corej.core.exec.LibraryLists.KEY_NAME_PARAMETER,
                                    net.cumba.cdisc.metadata.store.standards.LibraryVariableAttributes.KEYS,
                                    net.cumba.corej.core.exec.LibraryLists.MODEL_CLASS_PARAMETER,
                                    net.cumba.cdisc.metadata.store.standards.SdtmObservationClasses.MODEL_CLASS_NAMES)),
                    // Wave 4b (PLAN-scalar-metadata-functions D-W4b-6): cross_dataset_variable_
                    // metadata's key has a closed vocabulary (the retired operation answered null
                    // for any other key, silently); its source dataset and column_series_
                    // metadata's base column are name slots.
                    Map.entry(
                            net.cumba.corej.core.exec.ScalarMetadataFunctions.CROSS_DATASET_VARIABLE_METADATA,
                            map2(net.cumba.corej.core.exec.ScalarMetadataFunctions.NAME_PARAMETER,
                                    net.cumba.corej.core.exec.ScalarMetadataFunctions.VARIABLE_METADATA_FIELDS,
                                    net.cumba.corej.core.exec.ScalarMetadataFunctions.DOMAIN_PARAMETER,
                                    null)),
                    Map.entry(
                            net.cumba.corej.core.exec.ScalarMetadataFunctions.COLUMN_SERIES_METADATA,
                            map1(net.cumba.corej.core.exec.ScalarMetadataFunctions.NAME_PARAMETER,
                                    null)),
                    // PLAN-date-extreme-precision-tie DT4 (b) / T9: the pair extremes' tie-break
                    // mode (max_date / min_date read theirs in GroupedAggregate.readTies). Eleven
                    // entries: Map.of stops at ten, hence ofEntries.
                    Map.entry(net.cumba.corej.core.exec.ScalarDateExtremes.EARLIEST,
                            map1(net.cumba.corej.core.exec.GroupedAggregate.TIES_PARAMETER,
                                    net.cumba.corej.core.exec.GroupedAggregate.TIES)),
                    Map.entry(net.cumba.corej.core.exec.ScalarDateExtremes.LATEST,
                            map1(net.cumba.corej.core.exec.GroupedAggregate.TIES_PARAMETER,
                                    net.cumba.corej.core.exec.GroupedAggregate.TIES)));

    /**
     * Wave 4: the list functions' <b>list</b> parameters. A list literal bound there must hold
     * string literals only — {@code codelists=[DOMAIN]} would otherwise compile silently, since
     * {@code DOMAIN} is a real column (R1: a bare name is a column, a quoted one a string). Until
     * W1a BS1 {@code codelists} / {@code ct_package_types} had to BE a list literal (read once per
     * call); since BS1 they are any dataset-level list expression, as {@code minus}'s /
     * {@code union}'s operands are ({@code PLAN-union-function} §3.3) — a list literal written at
     * any of them is held to the member rule, every other expression to its level
     * ({@link ListOperandLevel}).
     */
    private static final Map<String, Set<String>> DATASET_LEVEL_LIST_PARAMETERS = Map.of(
            net.cumba.corej.core.exec.LibraryLists.CODELIST_TERMS,
            Set.of(net.cumba.corej.core.exec.LibraryLists.CODELISTS_PARAMETER),
            net.cumba.corej.core.exec.LibraryLists.VALID_CODELIST_DATES,
            Set.of(net.cumba.corej.core.exec.LibraryLists.CT_PACKAGE_TYPES_PARAMETER));

    /**
     * {@code PLAN-corej-engine-cdash-metadata} CE-Q1: list parameters held to a <b>list literal</b>
     * of string literals from a closed vocabulary, read once per call — {@code core=} of
     * {@code get_column_order_from_library}. The compile seam checks the vocabulary every package
     * may use ({@code LibraryLists.CORES}); the package standard's own one is the loader's.
     */
    private static final Map<String, Map<String, Set<String>>> STATIC_LIST_VOCABULARIES = Map.of(
            net.cumba.corej.core.exec.LibraryLists.GET_COLUMN_ORDER_FROM_LIBRARY,
            Map.of(net.cumba.corej.core.exec.LibraryLists.CORE_PARAMETER,
                    net.cumba.corej.core.exec.LibraryLists.CORES),
            // PLAN-corej-engine-pack-l-gaps EG-FSC-02: the same core= on the per-row Library read
            net.cumba.corej.core.exec.ReferencedLibraryVariables.NAME,
            Map.of(net.cumba.corej.core.exec.ReferencedLibraryVariables.CORE_PARAMETER,
                    net.cumba.corej.core.exec.LibraryLists.CORES));

    private static final Map<String, Set<String>> LIST_EXPRESSION_PARAMETERS = Map.of(
            net.cumba.corej.core.exec.Minus.NAME,
            Set.of(net.cumba.corej.core.exec.Minus.VALUE_PARAMETER,
                    net.cumba.corej.core.exec.Minus.SUBTRACT_PARAMETER),
            net.cumba.corej.core.exec.Union.NAME,
            Set.of(net.cumba.corej.core.exec.Union.FIRST_PARAMETER,
                    net.cumba.corej.core.exec.Union.SECOND_PARAMETER,
                    net.cumba.corej.core.exec.Union.MORE_PARAMETER));

    private static Map<String, @Nullable Set<String>> map1(String k1, @Nullable Set<String> v1)
    {
        Map<String, @Nullable Set<String>> m = new java.util.HashMap<>();
        m.put(k1, v1);
        return m;
    }


    /**
     * Wave 4b ({@code PLAN-scalar-metadata-functions} D-W4b-4 / D-W4b-6): the scalar functions'
     * argument rules the (function, parameter) vocabularies cannot state — {@code variable_count}'s
     * template and {@code name_pattern} are mutually exclusive (the retired operation let the
     * pattern win silently), and {@code column_series_metadata}'s {@code min_length} is a
     * non-negative integer literal (read once per call). ⚑ Not retired by the arming of
     * {@code PARAMETER_TYPE} ({@code PLAN-stage-a-parameter-type-arming} S5): these are value
     * rules, not types — stage A sees {@code 20.5} as a number like any other.
     */
    private static void rejectScalarFunctionArguments(FunctionDescriptor descriptor,
            List<@Nullable Expr> bound)
    {
        String function = descriptor.name();
        Expr first = bound.isEmpty() ? null : bound.get(0);
        Expr second = bound.size() < 2 ? null : bound.get(1);
        Expr third = bound.size() < 3 ? null : bound.get(2);
        if (net.cumba.corej.core.exec.ScalarMetadataFunctions.VARIABLE_COUNT.equals(function)
                && first != null && second != null)
        {
            throw unsupported("'" + function + "' takes a template (" + describe(first)
                    + ") or a name_pattern, never both — two counts under one name; give one");
        }
        if (net.cumba.corej.core.exec.ScalarMetadataFunctions.COLUMN_SERIES_METADATA
                .equals(function)
                && third != null
                && !(third instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.NUMBER
                        && lit.value() instanceof Double d && d >= 0
                        && Double.compare(d, Math.rint(d)) == 0))
        {
            throw unsupported("argument '"
                    + net.cumba.corej.core.exec.ScalarMetadataFunctions.MIN_LENGTH_PARAMETER
                    + "' of '" + function + "' takes a non-negative integer literal, not "
                    + describe(third));
        }
    }


    private static Map<String, @Nullable Set<String>> map2(String k1, @Nullable Set<String> v1,
            String k2, @Nullable Set<String> v2)
    {
        Map<String, @Nullable Set<String>> m = new java.util.HashMap<>();
        m.put(k1, v1);
        m.put(k2, v2);
        return m;
    }


    /**
     * Wave 4 ({@code PLAN-list-functions} D-W4-3): the argument seams of a registry call, run at
     * <b>load</b> for a call written inline in a Check or a Precondition — the binder's arity /
     * unknown-parameter errors, the R1 column-vs-literal seam, the static-string and static-list
     * seams and their vocabularies. A binding's call meets the same seams when its program
     * compiles; an inline call is compiled lazily, so the loader runs this for every inline
     * registry call except the compiler-dispatched ones ({@code RulePackageLoader}'s
     * {@code registryCallSeamExemptions}). An unknown name is left to the compiler's own error. The
     * seam cases the armed stage A covers stand down here when the caller says stage A WILL
     * type-walk the expression ({@code stageAJudged} — {@code PLAN-stage-a-parameter-type-arming}
     * Q3): the R1 literal at a column slot, a wrong-typed literal at a BOOLEAN
     * {@code case_sensitive} and a wrong-typed literal at a STRING static parameter. The loader
     * passes {@code true} for a rule's levels, Precondition and bindings (stage A walks every
     * rule), {@code false} for a {@code Match_Datasets} Filter (compiled at run time, never
     * type-walked) and for the re-run after a {@code CHECKER_FAILURE} (review r1 seams M1).
     *
     * @param c
     *            the call
     * @param stageAJudged
     *            whether the armed stage A type-walks the expression this call sits in
     * @throws ExpressionException
     *             when an argument does not bind or a seam refuses it
     */
    public static void validateRegistryCall(Expr.Call c, boolean stageAJudged)
    {
        FunctionDescriptor descriptor = FunctionRegistry.descriptor(c.name());
        if (descriptor == null)
        {
            return;
        }
        List<@Nullable Expr> bound = ArgumentBinder.bind(descriptor, c);
        if (!stageAJudged && descriptor.elementwise() && !bound.isEmpty()
                && bound.get(0) instanceof Expr.Lit lit && NameListBinding.isNameList(lit))
        {
            // §3.3 (owner Q14 (c)), runbook W4 E8 residue: stage A's hint for a bare-name list at
            // the lifted parameter, on the paths it never walks (a Filter, the CHECKER_FAILURE
            // re-run) — before, such a binding loaded
            throw new RuleDefinitionException(bareNameListHint(lit));
        }
        rejectLiteralColumnArguments(descriptor, bound, stageAJudged);
    }


    /**
     * Read-only (W1a fold, R5 review A-L1; owner O15 — {@code keep_missings} is a plan-shape
     * parameter): the parameters held to a LITERAL because their value is consumed when the plan is
     * BUILT, never per call, as {@code "function.parameter"} → the literal form — every declared
     * {@code keep_missings} ({@code boolean}: the group-key policy is read into the plan,
     * {@link #groupKeyPolicyRequiringGroup}, {@code GroupedAggregate.readPolicy}; a computed one
     * stays refused, coordinator decision 8) and {@code column_series_metadata}'s
     * {@code min_length} ({@code non-negative-integer}, {@link #rejectScalarFunctionArguments}).
     * The language surface lists them, so a unit that widens one changes the golden.
     *
     * @return the parameters, sorted
     */
    public static java.util.SortedMap<String, String> planBuildLiteralParameters()
    {
        java.util.SortedMap<String, String> out = new java.util.TreeMap<>();
        for (FunctionDescriptor d : FunctionRegistry.all())
        {
            if (d.parameter(
                    net.cumba.corej.core.exec.GroupedAggregate.KEEP_MISSINGS_PARAMETER) != null)
            {
                out.put(d.name() + "."
                        + net.cumba.corej.core.exec.GroupedAggregate.KEEP_MISSINGS_PARAMETER,
                        "boolean");
            }
        }
        out.put(net.cumba.corej.core.exec.ScalarMetadataFunctions.COLUMN_SERIES_METADATA + "."
                + net.cumba.corej.core.exec.ScalarMetadataFunctions.MIN_LENGTH_PARAMETER,
                "non-negative-integer");
        return Collections.unmodifiableSortedMap(out);
    }


    /**
     * The {@code (function → parameters)} the static-string seam holds to a string literal
     * ({@link #STATIC_STRING_PARAMETERS}) — exposed for the behavioural drift test of
     * {@code PLAN-stage-a-parameter-type-arming}, which plants a NUMBER literal at each and expects
     * the armed stage A to refuse it (the S3 literal case stands down in the seam pass).
     */
    public static Map<String, Set<String>> staticStringParameters()
    {
        return STATIC_STRING_PARAMETERS;
    }


    /**
     * The {@code (function → (parameter → vocabulary))} table of
     * {@link #rejectNonLiteralListArguments} ({@link #STATIC_STRING_VOCABULARIES}), read-only — a
     * {@code null} vocabulary is "any string literal". Exposed for the language surface
     * ({@code RuleLanguage}, {@code PLAN-engine-language-runbook} §6.0 G).
     */
    public static Map<String, Map<String, @Nullable Set<String>>> staticStringVocabularies()
    {
        return Collections.unmodifiableMap(STATIC_STRING_VOCABULARIES);
    }


    /**
     * The list parameters held to a list literal of a closed vocabulary
     * ({@link #STATIC_LIST_VOCABULARIES}), read-only — for the language surface.
     */
    public static Map<String, Map<String, Set<String>>> staticListVocabularies()
    {
        return STATIC_LIST_VOCABULARIES;
    }


    /**
     * Whether a variable-scope accessor takes the {@code dataset=} keyword at the DATA level
     * ({@link #metadataPlan}: the join-free cross-dataset read of {@code var_label} /
     * {@code var_type} / {@code var_length} / {@code var_format}) — for the language surface.
     */
    public static boolean takesDatasetKeyword(MetadataAttribute attr)
    {
        return attr.scope() == MetadataAttribute.Scope.VARIABLE && crossDatasetField(attr) != null;
    }


    /**
     * Wave 4's companion of {@link #rejectNonLiteralStaticStrings} ({@code PLAN-list-functions}
     * D-W4-3): the list functions' static string parameters take a string literal spelling a word
     * of their vocabulary ({@code level}, {@code returntype}, {@code key_name}, {@code model_class}
     * — the retired operation parser's {@code validateKeyName} / {@code validateModelClass}, now a
     * compile seam), and a list literal at their list parameters holds string literals only (a bare
     * {@code [DOMAIN]} is a load error naming the quoted spelling). ⚑ Not retired by the arming of
     * {@code PARAMETER_TYPE} ({@code PLAN-stage-a-parameter-type-arming} S4): a vocabulary is a
     * value check, and {@code [DOMAIN]} types as {@code list<unknown>}, compatible with
     * {@code list<string>}.
     */
    private static void rejectNonLiteralListArguments(FunctionDescriptor descriptor,
            List<@Nullable Expr> bound)
    {
        Map<String, @Nullable Set<String>> vocabularies = STATIC_STRING_VOCABULARIES
                .getOrDefault(descriptor.name(), Map.of());
        Set<String> datasetLists = DATASET_LEVEL_LIST_PARAMETERS.getOrDefault(descriptor.name(),
                Set.of());
        Set<String> listExpressions = LIST_EXPRESSION_PARAMETERS.getOrDefault(descriptor.name(),
                Set.of());
        Map<String, Set<String>> listVocabularies = STATIC_LIST_VOCABULARIES
                .getOrDefault(descriptor.name(), Map.of());
        List<Parameter> params = descriptor.parameters();
        for (int i = 0; i < bound.size(); i++)
        {
            Expr e = bound.get(i);
            // a collector descriptor binds its operands flat, so the 3rd slot on is the collector's
            // (PLAN-union-function §3.3: the 4th operand was never checked while this walked
            // i < params.size()) — the same mapping rejectLiteralColumnArguments uses
            String name = params.get(Math.min(i, params.size() - 1)).name();
            if (e == null)
            {
                continue;
            }
            if (vocabularies.containsKey(name)
                    && !(net.cumba.corej.core.exec.CodetableTerms.NAME.equals(descriptor.name())
                            && net.cumba.corej.core.exec.CodetableTerms.CODETABLE_PARAMETER
                                    .equals(name)
                            && isOwnDomainCodetableId(e)))
            {
                if (!(e instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING))
                {
                    throw unsupported("argument '" + name + "' of '" + descriptor.name()
                            + "' takes a static string literal, not " + describe(e));
                }
                Set<String> vocabulary = vocabularies.get(name);
                String value = String.valueOf(lit.value());
                if (vocabulary != null && !vocabulary.contains(vocabularyWord(name, value)))
                {
                    throw unsupported(
                            vocabularyMessage(descriptor.name(), name, value, vocabulary));
                }
            }
            Set<String> listVocabulary = listVocabularies.get(name);
            if (listVocabulary != null)
            {
                // CE-Q1: a static list of the closed vocabulary — a column or a binding would be
                // read once per call from row 0, and the loader could not check the package
                // standard's vocabulary against it
                if (!(e instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST))
                {
                    throw unsupported("argument '" + name + "' of '" + descriptor.name()
                            + "' takes a static list of string literals, not " + describe(e));
                }
                requireStringLiteralMembers(descriptor.name(), name, lit);
                @SuppressWarnings("unchecked")
                List<Expr> members = (List<Expr>) lit.value();
                if (members.isEmpty())
                {
                    throw unsupported("argument '" + name + "' of '" + descriptor.name()
                            + "' names no value; expected one or more of "
                            + new TreeSet<>(listVocabulary));
                }
                for (Expr member : members)
                {
                    String value = String.valueOf(((Expr.Lit) member).value());
                    if (!listVocabulary.contains(value))
                    {
                        throw unsupported(
                                vocabularyMessage(descriptor.name(), name, value, listVocabulary));
                    }
                }
            }
            if ((datasetLists.contains(name) || listExpressions.contains(name))
                    && e instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.LIST)
            {
                requireStringLiteralMembers(descriptor.name(), name, lit);
                // PLAN-union-function §3.3 (runbook W1a U3, D3 / D16) and
                // PLAN-binding-substitutability C11 (W1a BS1): a list operand that is not a
                // literal is judged by its LEVEL, not its shape — stage A's
                // OPERATION_READS_CURSOR_BINDING where it walks the rule, the loader's seam pass
                // (ListOperandLevel.firstRefusal) where it does not. The shape refusals that stood
                // here ("takes a dataset-level list — a $-binding of one or a list literal";
                // "takes a static list of string literals") sent the author to bind the operand,
                // where the same level finding met it one step later. A non-list literal at
                // codelists / ct_package_types is the type half's
                // (rejectWrongTypedLiteralsAtPerCallParameters, stage A where it walks).
            }
        }
        if (net.cumba.corej.core.exec.LibraryLists.CODELIST_TERMS.equals(descriptor.name()))
        {
            rejectTermLevelExtensible(params, bound);
        }
    }


    /**
     * G-516 ({@code PLAN-corej-engine-pack-l-gaps} EP-D3): {@code returntype="extensible"} is a
     * codelist-level read — a codelist is extensible, a term is not — so with {@code level="term"}
     * it is a load error rather than a silent projection. Both are literals by the vocabulary check
     * above.
     */
    private static void rejectTermLevelExtensible(List<Parameter> params,
            List<@Nullable Expr> bound)
    {
        String level = null;
        String returntype = null;
        for (int i = 0; i < bound.size() && i < params.size(); i++)
        {
            if (bound.get(i) instanceof Expr.Lit lit && lit.kind() == Expr.LitKind.STRING)
            {
                String name = params.get(i).name();
                if (net.cumba.corej.core.exec.LibraryLists.LEVEL_PARAMETER.equals(name))
                {
                    level = String.valueOf(lit.value());
                }
                else if (net.cumba.corej.core.exec.LibraryLists.RETURNTYPE_PARAMETER.equals(name))
                {
                    returntype = String.valueOf(lit.value());
                }
            }
        }
        if (net.cumba.corej.core.exec.LibraryLists.RETURNTYPE_EXTENSIBLE.equals(returntype)
                && !"codelist".equals(level))
        {
            throw unsupported("argument 'returntype' of '"
                    + net.cumba.corej.core.exec.LibraryLists.CODELIST_TERMS
                    + "' is \"extensible\", a codelist-level read: it takes level=\"codelist\","
                    + " not level=\"" + level + "\"");
        }
    }


    /** {@code model_class} is matched after the normalisation the function applies. */
    private static String vocabularyWord(String parameter, String value)
    {
        if (net.cumba.corej.core.exec.LibraryLists.MODEL_CLASS_PARAMETER.equals(parameter))
        {
            String norm = net.cumba.cdisc.metadata.store.standards.SdtmObservationClasses
                    .normalise(value.trim());
            return norm == null ? value : norm;
        }
        return value;
    }


    private static String vocabularyMessage(String function, String parameter, String value,
            Set<String> vocabulary)
    {
        String sorted = new TreeSet<>(vocabulary).toString();
        if (net.cumba.corej.core.exec.LibraryLists.KEY_NAME_PARAMETER.equals(parameter))
        {
            return "`key_name` `" + value + "` on '" + function + "' is not an attribute of a"
                    + " library variable, so the filter can never match; expected one of " + sorted;
        }
        if (net.cumba.corej.core.exec.LibraryLists.MODEL_CLASS_PARAMETER.equals(parameter))
        {
            return "unknown `model_class` value `" + value + "` on '" + function
                    + "'; expected one of " + sorted;
        }
        return "unknown `" + parameter + "` value `" + value + "` on '" + function
                + "'; expected one of " + sorted;
    }


    private static void requireStringLiteralMembers(String function, String parameter,
            Expr.Lit list)
    {
        @SuppressWarnings("unchecked")
        List<Expr> items = (List<Expr>) list.value();
        for (Expr item : items)
        {
            if (!(item instanceof Expr.Lit member) || member.kind() != Expr.LitKind.STRING)
            {
                String spelling = item instanceof Expr.Ref ref ? "\"" + ref.name() + "\""
                        : describe(item);
                throw unsupported("argument '" + parameter + "' of '" + function
                        + "' takes a list of string literals; " + describe(item)
                        + " is not one — a name means a column, a quoted name " + spelling
                        + " a string");
            }
        }
    }


    private static String describe(Expr e)
    {
        return e instanceof Expr.Lit lit ? "the literal " + literalSpelling(lit)
                : e instanceof Expr.Ref ref ? "the reference " + ref.name()
                        : e.getClass().getSimpleName();
    }

    /** The prefix of every {@link #unsupported} message; {@link #setSourceRefusal} strips it. */
    private static final String UNSUPPORTED_PREFIX = "Expression construct not supported by the"
            + " native evaluator: ";

    private static ExpressionException unsupported(String detail)
    {
        return new ExpressionException(UNSUPPORTED_PREFIX + detail);
    }


    /**
     * A caught {@link ExpressionException}'s message, never {@code null}. Both of its constructors
     * require a message, so the fallback is unreachable today; it exists so a future message-less
     * throwable is rethrown with a name instead of with the word {@code null} as its whole
     * diagnosis. (NullAway: {@code Throwable#getMessage} is {@code @Nullable}; the detail this
     * feeds {@link #unsupported} is not.)
     *
     * @param aThrown
     *            the caught throwable
     * @return its message, or its {@code toString()} when it carries none
     */
    private static String messageOf(Throwable aThrown)
    {
        String message = aThrown.getMessage();
        return message != null ? message : aThrown.toString();
    }

}
